package com.snowgemm.nexora

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.OperationCanceledException
import android.os.CancellationSignal
import android.os.StatFs
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import com.snowgemm.nexora.core.NexoraNative
import com.snowgemm.nexora.packages.ApkPackageInspector
import com.snowgemm.nexora.packages.ApkPackageInstaller
import com.snowgemm.nexora.packages.ApkInstallPlanner
import com.snowgemm.nexora.packages.InstalledPackageSigner
import com.snowgemm.nexora.packages.AndroidInstalledBedrockSourceProvider
import com.snowgemm.nexora.packages.BedrockInstalledSourceInspector
import com.snowgemm.nexora.packages.ApkSplitArtifact
import com.snowgemm.nexora.packages.ApkSplitSetValidator
import com.snowgemm.nexora.packages.BedrockInstallationDetector
import com.snowgemm.nexora.packages.BedrockInstallationStatus
import com.snowgemm.nexora.packages.BedrockPackageMetadata
import com.snowgemm.nexora.packages.BedrockWorldArchive
import com.snowgemm.nexora.packages.BedrockWorldChild
import com.snowgemm.nexora.packages.BedrockWorldScanReport
import com.snowgemm.nexora.packages.BedrockWorldScanner
import com.snowgemm.nexora.packages.BedrockWorldSummary
import com.snowgemm.nexora.runtime.BedrockRuntimeDeviceProfile
import com.snowgemm.nexora.runtime.BedrockRuntimePreflight
import com.snowgemm.nexora.saf.SafDocument
import com.snowgemm.nexora.saf.SafDocumentGateway
import com.snowgemm.nexora.saf.PortableDocumentName
import com.snowgemm.nexora.saf.SafImportLimits
import com.snowgemm.nexora.saf.SafPersistedGrant
import com.snowgemm.nexora.saf.SafPickerSelection
import com.snowgemm.nexora.saf.SafPartialExportException
import com.snowgemm.nexora.saf.SafWorkspaceSnapshot
import com.snowgemm.nexora.saf.SafTreeGateway
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * Coordinates SAF staging and path-based Rust Core operations.
 *
 * Invoke only from a blocking worker. Temporary private workspaces are always
 * removed after success or failure.
 */
internal class NexoraOperations(context: Context) {
    private val applicationContext = context.applicationContext

    fun createBackupFromTree(
        sourceGrant: SafPersistedGrant,
        destination: SafPickerSelection,
        onStatus: (String) -> Unit,
        onTransferProgress: (Int, Long, String) -> Unit,
        cancellationSignal: CancellationSignal
    ): String {
        var snapshot: SafWorkspaceSnapshot? = null
        var archive: File? = null
        var exportAttempted = false

        try {
            cancellationSignal.throwIfCanceled()
            val treeProgress = ProgressThrottle()
            val staged = SafTreeGateway(applicationContext, sourceGrant).importTreeToWorkspace(
                limits = SafImportLimits(),
                cancellationSignal = cancellationSignal,
                onProgress = { progress ->
                    if (treeProgress.shouldReport(progress.totalBytesCopied, progress.filesCompleted)) {
                        onTransferProgress(
                            progress.filesCompleted,
                            progress.totalBytesCopied,
                            progress.currentRelativePath
                        )
                    }
                }
            )
            snapshot = staged
            cancellationSignal.throwIfCanceled()

            val archiveParent = staged.directory.parentFile
                ?: throw IOException("Private staging parent is missing")
            val archiveFile = File(archiveParent, "backup-${UUID.randomUUID()}.nexora.zip")
            archive = archiveFile

            requireAdditionalSpace(archiveParent, staged.report.totalBytes)
            onStatus("Creating and verifying the backup with Rust Core…")
            val receipt = NexoraNative.createBackup(staged.directory, archiveFile)
            cancellationSignal.throwIfCanceled()
            onStatus("Exporting the verified backup through Android Storage Access Framework…")

            exportAttempted = true
            val exportProgress = ProgressThrottle()
            SafDocumentGateway(applicationContext).exportFileToDocument(
                sourceFile = archiveFile,
                selection = destination,
                displayName = "nexora-backup.nexora.zip",
                maxBytes = 3L * 1024 * 1024 * 1024,
                cancellationSignal = cancellationSignal,
                onProgress = { bytes ->
                    if (exportProgress.shouldReport(bytes)) {
                        onStatus("Exported ${formatBytes(bytes)} of ${formatBytes(receipt.archiveSizeBytes)}")
                    }
                }
            )
            return "Backup created: ${receipt.fileCount} files, ${formatBytes(receipt.totalSizeBytes)}. Exported to the selected destination."
        } catch (failure: Exception) {
            val gatewayOwnsCleanup = failure is SafPartialExportException ||
                failure is OperationCanceledException
            val deleted = SafCreatedDocumentCleanup.deleteIfNeeded(
                exportAttempted = exportAttempted,
                gatewayOwnsCleanup = gatewayOwnsCleanup
            ) {
                SafDocumentGateway(applicationContext).deleteUnstartedExportDocument(destination)
            }
            if (!deleted) {
                throw IOException(
                    "Backup did not complete; the selected destination document may remain.",
                    failure
                )
            }
            throw failure
        } finally {
            archive?.delete()
            snapshot?.close()
        }
    }

    fun detectBedrockInstallation(): BedrockInstallationStatus {
        val packageManager = applicationContext.packageManager
        val detector = BedrockInstallationDetector { requestedPackage ->
            val packageInfo = try {
                packageManager.getPackageInfoCompat(requestedPackage)
            } catch (_: PackageManager.NameNotFoundException) {
                null
            }
            packageInfo?.let {
                BedrockPackageMetadata(
                    packageName = it.packageName,
                    versionName = it.versionName,
                    versionCode = it.compatLongVersionCode()
                )
            }
        }
        return detector.detect()
    }

    fun inspectInstalledBedrockSource(
        cancellationSignal: CancellationSignal
    ): String {
        cancellationSignal.throwIfCanceled()
        val inspection = BedrockInstalledSourceInspector(
            AndroidInstalledBedrockSourceProvider(applicationContext.packageManager)
        ).inspect()
        cancellationSignal.throwIfCanceled()
        val preflight = BedrockRuntimePreflight.evaluate(
            inspection = inspection,
            device = BedrockRuntimeDeviceProfile(
                sdkInt = Build.VERSION.SDK_INT,
                supportedAbis = Build.SUPPORTED_ABIS.toList(),
                pageSizeBytes = runCatching {
                    Os.sysconf(OsConstants._SC_PAGESIZE).takeIf { it > 0L }
                }.getOrNull()
            )
        )
        cancellationSignal.throwIfCanceled()
        return inspection.formatSummary() + "\n\n" + preflight.formatSummary()
    }

    fun importBedrockWorld(
        selection: SafPickerSelection,
        destinationGrant: SafPersistedGrant,
        onStatus: (String) -> Unit,
        cancellationSignal: CancellationSignal
    ): String {
        cancellationSignal.throwIfCanceled()
        val transferProgress = ProgressThrottle()
        val workspaceFile = SafDocumentGateway(applicationContext).importDocumentToWorkspace(
            selection = selection,
            displayName = "world.mcworld",
            maxBytes = BedrockWorldArchive.MAX_ARCHIVE_BYTES,
            cancellationSignal = cancellationSignal,
            onProgress = { bytes ->
                if (transferProgress.shouldReport(bytes)) {
                    onStatus("Importing .mcworld archive: ${formatBytes(bytes)}")
                }
            }
        )
        val stagingParent = workspaceFile.file.parentFile ?: run {
            workspaceFile.close()
            throw IOException("Private world staging directory is missing.")
        }
        val extractedWorld = File(stagingParent, "extracted-world-${UUID.randomUUID()}")
        try {
            onStatus("Inspecting .mcworld structure with Rust Core…")
            cancellationSignal.throwIfCanceled()
            val inspection = NexoraNative.inspectWorldArchive(workspaceFile.file)
            if (!inspection.hasLevelDat || !inspection.hasDatabaseFiles) {
                throw IOException("This archive is not a Bedrock world. Root level.dat and db/ files are required.")
            }
            requireAdditionalSpace(stagingParent, inspection.totalSizeBytes)
            cancellationSignal.throwIfCanceled()

            onStatus("Extracting ${inspection.fileCount} validated file(s)…")
            val extraction = NexoraNative.extractWorldArchive(workspaceFile.file, extractedWorld)
            if (extraction.fileCount != inspection.fileCount ||
                extraction.directoryCount != inspection.directoryCount ||
                extraction.totalSizeBytes != inspection.totalSizeBytes
            ) {
                throw IOException("The extracted world does not match its inspected archive metadata.")
            }
            BedrockWorldArchive.validateWorldDirectory(extractedWorld)

            val worldName = BedrockWorldArchive.readWorldDisplayName(extractedWorld, "Imported World")
            val destinationGateway = SafTreeGateway(applicationContext, destinationGrant)
            val existingChildren = destinationGateway.listChildren(
                maxChildren = BedrockWorldScanner.MAX_ROOT_ENTRIES
            )
            val destinationName = BedrockWorldArchive.uniqueFolderName(
                worldName,
                existingChildren.filter { it.isDirectory }.map { it.displayName }
            )

            onStatus("Copying the world into the selected Minecraft worlds folder…")
            val exportProgress = ProgressThrottle()
            val exported = destinationGateway.exportWorkspaceToNewChild(
                sourceDirectory = extractedWorld,
                displayName = destinationName,
                limits = SafImportLimits(),
                cancellationSignal = cancellationSignal,
                onProgress = { progress ->
                    if (exportProgress.shouldReport(progress.totalBytesCopied, progress.filesCompleted)) {
                        onStatus(
                            "Importing world: ${progress.filesCompleted} files • " +
                                "${formatBytes(progress.totalBytesCopied)} • ${progress.currentRelativePath}"
                        )
                    }
                }
            )
            return "Imported '$worldName' into '${exported.displayName}': " +
                "${extraction.fileCount} files, ${formatBytes(extraction.totalSizeBytes)}."
        } finally {
            extractedWorld.deleteRecursively()
            workspaceFile.close()
        }
    }

    fun exportBedrockWorld(
        worldsGrant: SafPersistedGrant,
        folderName: String,
        destination: SafPickerSelection,
        onStatus: (String) -> Unit,
        cancellationSignal: CancellationSignal
    ): String {
        var snapshot: SafWorkspaceSnapshot? = null
        var archiveFile: File? = null
        var exportAttempted = false
        try {
            cancellationSignal.throwIfCanceled()
            val safeFolderName = PortableDocumentName.validateSegment(folderName)
            val gateway = SafTreeGateway(applicationContext, worldsGrant)
            val children = gateway.listChildren(maxChildren = BedrockWorldScanner.MAX_ROOT_ENTRIES)
            val child = children.firstOrNull {
                it.isDirectory && !it.isVirtualDocument && it.displayName == safeFolderName
            } ?: throw IOException("The selected world folder is no longer available.")

            val importProgress = ProgressThrottle()
            snapshot = gateway.importChildDirectoryToWorkspace(
                child = child,
                limits = SafImportLimits(),
                cancellationSignal = cancellationSignal,
                onProgress = { progress ->
                    if (importProgress.shouldReport(progress.totalBytesCopied, progress.filesCompleted)) {
                        onStatus(
                            "Staging world: ${progress.filesCompleted} files • " +
                                "${formatBytes(progress.totalBytesCopied)} • ${progress.currentRelativePath}"
                        )
                    }
                }
            )
            val stagedSnapshot = snapshot
                ?: throw IOException("Private world staging directory is missing.")
            val archiveParent = stagedSnapshot.directory.parentFile
                ?: throw IOException("Private archive staging directory is missing.")
            val outputArchive = File(archiveParent, "world-${UUID.randomUUID()}.mcworld")
            archiveFile = outputArchive

            BedrockWorldArchive.validateWorldDirectory(stagedSnapshot.directory)
            requireAdditionalSpace(
                archiveParent,
                BedrockWorldArchive.estimateArchiveBytes(
                    uncompressedBytes = stagedSnapshot.report.totalBytes,
                    fileCount = stagedSnapshot.report.fileCount
                )
            )
            onStatus("Building a portable .mcworld archive…")
            val packProgress = ProgressThrottle()
            val archive = BedrockWorldArchive.createArchive(
                sourceDirectory = stagedSnapshot.directory,
                destination = outputArchive,
                cancellationSignal = cancellationSignal,
                onProgress = { files, bytes, path ->
                    if (packProgress.shouldReport(bytes, files)) {
                        onStatus("Packing world: $files files • ${formatBytes(bytes)} • $path")
                    }
                }
            )
            cancellationSignal.throwIfCanceled()
            onStatus("Verifying the generated .mcworld archive…")
            val verification = NexoraNative.inspectWorldArchive(outputArchive)
            if (!verification.hasLevelDat ||
                !verification.hasDatabaseFiles ||
                verification.fileCount != archive.fileCount ||
                verification.directoryCount != archive.directoryCount ||
                verification.totalSizeBytes != archive.totalSizeBytes ||
                verification.archiveSizeBytes != archive.archiveSizeBytes
            ) {
                throw IOException("The generated .mcworld archive failed its integrity check.")
            }

            onStatus("Writing .mcworld file to the selected destination…")
            val exportProgress = ProgressThrottle()
            val documentGateway = SafDocumentGateway(applicationContext)
            exportAttempted = true
            val exported = documentGateway.exportFileToDocument(
                sourceFile = outputArchive,
                selection = destination,
                displayName = BedrockWorldArchive.suggestedFileName(safeFolderName),
                maxBytes = BedrockWorldArchive.MAX_ARCHIVE_BYTES,
                cancellationSignal = cancellationSignal,
                onProgress = { bytes ->
                    if (exportProgress.shouldReport(bytes)) {
                        onStatus("Writing .mcworld: ${formatBytes(bytes)}")
                    }
                }
            )
            return "Exported '${exported.displayName}': ${archive.fileCount} files, " +
                "${formatBytes(archive.totalSizeBytes)} uncompressed, " +
                "${formatBytes(archive.archiveSizeBytes)} archive."
        } catch (failure: Exception) {
            val gatewayOwnsCleanup = failure is SafPartialExportException ||
                failure is OperationCanceledException
            val deleted = SafCreatedDocumentCleanup.deleteIfNeeded(
                exportAttempted = exportAttempted,
                gatewayOwnsCleanup = gatewayOwnsCleanup
            ) {
                SafDocumentGateway(applicationContext).deleteUnstartedExportDocument(destination)
            }
            if (!deleted) {
                throw IOException(
                    "World export did not complete; the selected destination document may remain.",
                    failure
                )
            }
            throw failure
        } finally {
            archiveFile?.delete()
            snapshot?.close()
        }
    }

    fun scanBedrockWorlds(
        grant: SafPersistedGrant,
        cancellationSignal: CancellationSignal,
        onStatus: (String) -> Unit
    ): BedrockWorldScanReport {
        val gateway = SafTreeGateway(applicationContext, grant)
        onStatus("Reading the selected worlds folder…")
        val rootChildren = gateway.listChildren(
            cancellationSignal = cancellationSignal,
            maxChildren = BedrockWorldScanner.MAX_ROOT_ENTRIES
        )
        val directories = rootChildren.filter { it.isDirectory && !it.isVirtualDocument }
        val foldersToScan = directories.take(BedrockWorldScanner.MAX_WORLD_FOLDERS_TO_SCAN)
        val worlds = ArrayList<BedrockWorldSummary>()

        foldersToScan.forEachIndexed { index, folder ->
            cancellationSignal.throwIfCanceled()
            onStatus("Checking world folder ${index + 1} of ${foldersToScan.size}…")
            val children = gateway.listChildren(
                parentDocumentUri = folder.uri,
                cancellationSignal = cancellationSignal,
                maxChildren = BedrockWorldScanner.MAX_CHILD_ENTRIES_PER_WORLD,
                trackChildrenForTraversal = false
            )
            val candidate = BedrockWorldScanner.identify(
                folderName = folder.displayName,
                children = children.map { BedrockWorldChild(it.displayName, it.isDirectory, it.isVirtualDocument) }
            ) ?: return@forEachIndexed

            val nameDocument = children.firstOrNull {
                !it.isDirectory && !it.isVirtualDocument && it.displayName.equals("levelname.txt", ignoreCase = true)
            }
            val displayName = nameDocument?.let {
                readBedrockWorldName(it, candidate.folderName, cancellationSignal)
            } ?: candidate.folderName
            worlds += candidate.copy(displayName = displayName)
        }

        cancellationSignal.throwIfCanceled()
        return BedrockWorldScanReport(
            worlds = worlds.sortedBy { it.displayName.lowercase(java.util.Locale.ROOT) },
            scannedFolders = foldersToScan.size,
            skippedFolders = directories.size - foldersToScan.size
        )
    }

    private fun readBedrockWorldName(
        document: SafDocument,
        fallback: String,
        cancellationSignal: CancellationSignal
    ): String {
        if (document.sizeBytes != null &&
            document.sizeBytes !in 0..BedrockWorldScanner.MAX_LEVEL_NAME_BYTES.toLong()
        ) {
            return fallback
        }

        return try {
            val input = applicationContext.contentResolver.openInputStream(document.uri)
                ?: return fallback
            input.use { source ->
                val buffer = ByteArray(BedrockWorldScanner.MAX_LEVEL_NAME_BYTES + 1)
                var count = 0
                while (count < buffer.size) {
                    cancellationSignal.throwIfCanceled()
                    val read = source.read(buffer, count, buffer.size - count)
                    if (read < 0) break
                    if (read == 0) {
                        val single = source.read()
                        if (single < 0) break
                        buffer[count++] = single.toByte()
                    } else {
                        count += read
                    }
                }
                if (count > BedrockWorldScanner.MAX_LEVEL_NAME_BYTES) {
                    fallback
                } else {
                    BedrockWorldScanner.readDisplayName(buffer.copyOf(count), fallback)
                }
            }
        } catch (cancelled: OperationCanceledException) {
            throw cancelled
        } catch (_: Exception) {
            fallback
        }
    }

    fun inspectApk(
        selection: SafPickerSelection,
        onStatus: (String) -> Unit,
        cancellationSignal: CancellationSignal
    ): String {
        cancellationSignal.throwIfCanceled()
        onStatus("Copying the selected APK into private staging…")
        val stagedApk = SafDocumentGateway(applicationContext).importDocumentToWorkspace(
            selection = selection,
            displayName = "selected-package.apk",
            maxBytes = 1024L * 1024 * 1024,
            cancellationSignal = cancellationSignal
        )
        try {
            cancellationSignal.throwIfCanceled()
            onStatus("Reading package manifest, native ABI entries and signing metadata…")
            val report = ApkPackageInspector(applicationContext.packageManager)
                .inspect(stagedApk.file, cancellationSignal)
            cancellationSignal.throwIfCanceled()
            return report.formatSummary(stagedApk.bytesCopied)
        } finally {
            stagedApk.close()
        }
    }

    fun inspectApkSet(
        selections: List<SafPickerSelection>,
        onStatus: (String) -> Unit,
        cancellationSignal: CancellationSignal
    ): String {
        if (selections.isEmpty()) throw IOException("Select at least one APK.")
        if (selections.size > ApkSplitSetValidator.MAX_APK_COUNT) {
            throw IOException(
                "Select no more than ${ApkSplitSetValidator.MAX_APK_COUNT} APK files at once."
            )
        }

        val stagedFiles = ArrayList<com.snowgemm.nexora.saf.SafWorkspaceFile>(selections.size)
        val artifacts = ArrayList<ApkSplitArtifact>(selections.size)
        var totalBytes = 0L

        try {
            selections.forEachIndexed { index, selection ->
                cancellationSignal.throwIfCanceled()
                onStatus("Staging APK ${index + 1} of ${selections.size}…")
                val staged = SafDocumentGateway(applicationContext).importDocumentToWorkspace(
                    selection = selection,
                    displayName = "selected-apk-${index + 1}.apk",
                    maxBytes = 1024L * 1024 * 1024,
                    cancellationSignal = cancellationSignal
                )
                stagedFiles += staged

                if (staged.bytesCopied > ApkSplitSetValidator.MAX_TOTAL_BYTES - totalBytes) {
                    throw IOException("The selected APK set exceeds the 3 GiB total staging limit.")
                }
                totalBytes += staged.bytesCopied

                onStatus("Reading manifest, package identity, signer metadata and ABI for APK ${index + 1}…")
                val report = ApkPackageInspector(applicationContext.packageManager)
                    .inspect(staged.file, cancellationSignal)
                artifacts += ApkSplitArtifact(
                    displayName = "APK ${index + 1}",
                    packageName = report.packageName,
                    versionCode = report.versionCode,
                    splitName = report.manifestSplitName,
                    configForSplit = report.configForSplit,
                    isFeatureSplit = report.isFeatureSplit,
                    currentSignerSha256 = report.currentSignerSha256,
                    fileSha256 = report.apkSha256,
                    fileSizeBytes = staged.bytesCopied,
                    nativeAbis = report.nativeAbis,
                    signatureVerification = report.signatureVerification
                )
            }

            cancellationSignal.throwIfCanceled()
            onStatus("Checking base/split structure and cross-file consistency…")
            val result = ApkSplitSetValidator.validate(
                artifacts = artifacts,
                deviceAbis = android.os.Build.SUPPORTED_ABIS.toSet()
            )
            return result.formatSummary()
        } finally {
            stagedFiles.asReversed().forEach { it.close() }
        }
    }

    fun installApkSet(
        selections: List<SafPickerSelection>,
        onStatus: (String) -> Unit,
        cancellationSignal: CancellationSignal
    ): String {
        if (selections.isEmpty()) throw IOException("Select at least one APK.")
        if (selections.size > ApkSplitSetValidator.MAX_APK_COUNT) {
            throw IOException(
                "Select no more than ${ApkSplitSetValidator.MAX_APK_COUNT} APK files at once."
            )
        }

        val stagedFiles = ArrayList<com.snowgemm.nexora.saf.SafWorkspaceFile>(selections.size)
        val artifacts = ArrayList<ApkSplitArtifact>(selections.size)
        var totalBytes = 0L

        try {
            selections.forEachIndexed { index, selection ->
                cancellationSignal.throwIfCanceled()
                onStatus("Staging Minecraft update APK ${index + 1} of ${selections.size}…")
                val staged = SafDocumentGateway(applicationContext).importDocumentToWorkspace(
                    selection = selection,
                    displayName = "install-candidate-${index + 1}.apk",
                    maxBytes = 1024L * 1024 * 1024,
                    cancellationSignal = cancellationSignal
                )
                stagedFiles += staged

                if (staged.bytesCopied > ApkSplitSetValidator.MAX_TOTAL_BYTES - totalBytes) {
                    throw IOException("The selected APK set exceeds the 3 GiB total staging limit.")
                }
                totalBytes += staged.bytesCopied

                onStatus("Checking package, split metadata and current signer for APK ${index + 1}…")
                val report = ApkPackageInspector(applicationContext.packageManager)
                    .inspect(staged.file, cancellationSignal)
                artifacts += ApkSplitArtifact(
                    displayName = "APK ${index + 1}",
                    packageName = report.packageName,
                    versionCode = report.versionCode,
                    splitName = report.manifestSplitName,
                    configForSplit = report.configForSplit,
                    isFeatureSplit = report.isFeatureSplit,
                    currentSignerSha256 = report.currentSignerSha256,
                    fileSha256 = report.apkSha256,
                    fileSizeBytes = staged.bytesCopied,
                    nativeAbis = report.nativeAbis,
                    signatureVerification = report.signatureVerification
                )
            }

            cancellationSignal.throwIfCanceled()
            onStatus("Validating the Minecraft Bedrock update APK set…")
            val preflight = ApkSplitSetValidator.validate(
                artifacts = artifacts,
                deviceAbis = android.os.Build.SUPPORTED_ABIS.toSet()
            )
            if (!preflight.isConsistent) {
                throw IOException(preflight.formatSummary())
            }
            onStatus("Checking the installed Minecraft Bedrock signing certificate…")
            val installedSignerSha256 = InstalledPackageSigner.currentSignerSha256(
                packageManager = applicationContext.packageManager,
                packageName = BedrockInstallationDetector.PACKAGE_NAME
            )
            val plan = ApkInstallPlanner.create(
                report = preflight,
                installedCurrentSignerSha256 = installedSignerSha256
            )
            onStatus("Preparing a user-confirmed Minecraft update session…")
            val handoff = ApkPackageInstaller(applicationContext).install(
                plan = plan,
                stagedFiles = stagedFiles.map { it.file },
                cancellationSignal = cancellationSignal,
                onStatus = onStatus
            )
            return preflight.formatSummary() + "\n\n" + handoff
        } finally {
            stagedFiles.asReversed().forEach { it.close() }
        }
    }

    fun verifyBackup(
        selection: SafPickerSelection,
        onStatus: (String) -> Unit,
        cancellationSignal: CancellationSignal
    ): String {
        cancellationSignal.throwIfCanceled()
        val importProgress = ProgressThrottle()
        val workspaceFile = SafDocumentGateway(applicationContext).importDocumentToWorkspace(
            selection = selection,
            displayName = "backup.nexora.zip",
            maxBytes = 3L * 1024 * 1024 * 1024,
            cancellationSignal = cancellationSignal,
            onProgress = { bytes ->
                if (importProgress.shouldReport(bytes)) {
                    onStatus("Importing backup: ${formatBytes(bytes)}")
                }
            }
        )
        try {
            onStatus("Verifying archive manifest, file sizes and SHA-256 hashes with Rust Core…")
            cancellationSignal.throwIfCanceled()
            val report = NexoraNative.verifyBackup(workspaceFile.file)
            cancellationSignal.throwIfCanceled()
            return "Backup verified: ${report.fileCount} files, ${formatBytes(report.totalSizeBytes)}. Format v${report.formatVersion}."
        } finally {
            workspaceFile.close()
        }
    }

    fun restoreBackup(
        selection: SafPickerSelection,
        destinationGrant: SafPersistedGrant,
        onStatus: (String) -> Unit,
        onTransferProgress: (Int, Long, String) -> Unit,
        cancellationSignal: CancellationSignal
    ): String {
        cancellationSignal.throwIfCanceled()
        val importProgress = ProgressThrottle()
        val workspaceFile = SafDocumentGateway(applicationContext).importDocumentToWorkspace(
            selection = selection,
            displayName = "backup.nexora.zip",
            maxBytes = 3L * 1024 * 1024 * 1024,
            cancellationSignal = cancellationSignal,
            onProgress = { bytes ->
                if (importProgress.shouldReport(bytes)) {
                    onStatus("Importing backup: ${formatBytes(bytes)}")
                }
            }
        )
        val restoreParent = workspaceFile.file.parentFile ?: run {
            workspaceFile.close()
            throw IOException("Private staging parent is missing")
        }
        val restoredDirectory = File(restoreParent, "restored-${UUID.randomUUID()}")

        try {
            onStatus("Verifying backup before restore…")
            cancellationSignal.throwIfCanceled()
            val plan = NexoraNative.planRestore(workspaceFile.file, restoredDirectory)
            cancellationSignal.throwIfCanceled()
            requireAdditionalSpace(restoreParent, plan.totalSizeBytes)
            if (!plan.canRestoreAtomically || plan.destinationRootExists || plan.conflictCount != 0) {
                throw IOException("Restore preview found an unexpected destination conflict")
            }
            cancellationSignal.throwIfCanceled()

            onStatus("Restoring ${plan.fileCount} files into private staging…")
            val restored = NexoraNative.restoreBackup(workspaceFile.file, restoredDirectory)
            cancellationSignal.throwIfCanceled()
            if (restored.fileCount != plan.fileCount ||
                restored.totalSizeBytes != plan.totalSizeBytes
            ) {
                throw IOException("Restore result does not match the verified backup manifest")
            }

            onStatus("Writing restored files into a new folder in the selected SAF destination…")
            val restoreProgress = ProgressThrottle()
            val exported = SafTreeGateway(applicationContext, destinationGrant).exportWorkspaceToNewChild(
                sourceDirectory = restoredDirectory,
                displayName = "Restored-${UUID.randomUUID().toString().take(8)}",
                limits = SafImportLimits(),
                cancellationSignal = cancellationSignal,
                onProgress = { progress ->
                    if (restoreProgress.shouldReport(progress.totalBytesCopied, progress.filesCompleted)) {
                        onTransferProgress(
                            progress.filesCompleted,
                            progress.totalBytesCopied,
                            progress.currentRelativePath
                        )
                    }
                }
            )
            return "Restore completed: ${restored.fileCount} files in '${exported.displayName}'. ${formatBytes(restored.totalSizeBytes)} restored."
        } finally {
            restoredDirectory.deleteRecursively()
            workspaceFile.close()
        }
    }
}

internal object SafCreatedDocumentCleanup {
    fun deleteIfNeeded(
        exportAttempted: Boolean,
        gatewayOwnsCleanup: Boolean,
        deleteDocument: () -> Boolean
    ): Boolean {
        if (exportAttempted && gatewayOwnsCleanup) return true
        return try {
            deleteDocument()
        } catch (_: Exception) {
            false
        }
    }
}

@Suppress("DEPRECATION")
private fun PackageManager.getPackageInfoCompat(packageName: String): PackageInfo =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0L))
    } else {
        getPackageInfo(packageName, 0)
    }

@Suppress("DEPRECATION")
private fun PackageInfo.compatLongVersionCode(): Long =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) longVersionCode else versionCode.toLong()

private class ProgressThrottle(
    private val minByteDelta: Long = 1024L * 1024,
    private val minFileDelta: Int = 8,
    private val minIntervalMs: Long = 250L
) {
    private var lastBytes = 0L
    private var lastFiles = 0
    private var lastUpdateMs = 0L

    fun shouldReport(bytes: Long, files: Int? = null): Boolean {
        val now = SystemClock.elapsedRealtime()
        val bytesChanged = bytes >= lastBytes && bytes - lastBytes >= minByteDelta
        val filesChanged = files != null && files >= lastFiles && files - lastFiles >= minFileDelta
        val timeElapsed = now - lastUpdateMs >= minIntervalMs
        if (!timeElapsed || (!bytesChanged && !filesChanged)) return false

        lastBytes = bytes
        if (files != null) lastFiles = files
        lastUpdateMs = now
        return true
    }
}

private fun requireAdditionalSpace(directory: File, additionalBytes: Long) {
    val reserveBytes = 64L * 1024 * 1024
    if (additionalBytes < 0L || additionalBytes > Long.MAX_VALUE - reserveBytes) {
        throw IOException("The requested operation exceeds the supported storage budget")
    }
    val requiredBytes = additionalBytes + reserveBytes
    val availableBytes = StatFs(directory.absolutePath).availableBytes
    if (availableBytes < requiredBytes) {
        throw IOException(
            "Not enough private storage: need ${formatBytes(requiredBytes)}, " +
                "have ${formatBytes(availableBytes)} available."
        )
    }
}

internal fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = arrayOf("KiB", "MiB", "GiB")
    var value = bytes.toDouble()
    var unit = units[0]
    for (index in units.indices) {
        value /= 1024.0
        unit = units[index]
        if (value < 1024.0 || index == units.lastIndex) break
    }
    return String.format(java.util.Locale.ROOT, "%.1f %s", value, unit)
}
