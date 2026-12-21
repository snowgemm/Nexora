package com.snowgemm.nexora.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.content.Context
import android.os.CancellationSignal
import android.os.OperationCanceledException
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.snowgemm.nexora.BuildConfig
import com.snowgemm.nexora.NexoraOperations
import com.snowgemm.nexora.R
import com.snowgemm.nexora.runtime.BedrockInstanceStorage
import com.snowgemm.nexora.runtime.BedrockRuntimeActivity
import com.snowgemm.nexora.packages.ApkInstallPermissionRequiredException
import com.snowgemm.nexora.packages.ApkInstallStatusContract
import com.snowgemm.nexora.packages.ApkInstallUiResult
import com.snowgemm.nexora.packages.BedrockAppLauncher
import com.snowgemm.nexora.packages.BedrockInstallationDetector
import com.snowgemm.nexora.packages.BedrockInstallationStatus
import com.snowgemm.nexora.packages.BedrockWorldArchive
import com.snowgemm.nexora.packages.BedrockWorldScanner
import com.snowgemm.nexora.packages.BedrockWorldSummary
import com.snowgemm.nexora.core.NexoraNative
import com.snowgemm.nexora.diagnostics.CrashReporter
import com.snowgemm.nexora.diagnostics.DiagnosticsAppInfo
import com.snowgemm.nexora.diagnostics.DiagnosticsCrashSummary
import com.snowgemm.nexora.diagnostics.DiagnosticsDeviceInfo
import com.snowgemm.nexora.diagnostics.DiagnosticsInput
import com.snowgemm.nexora.diagnostics.DiagnosticsReport
import com.snowgemm.nexora.diagnostics.DiagnosticsStorageInfo
import com.snowgemm.nexora.formatBytes
import com.snowgemm.nexora.saf.CreateDocumentContract
import com.snowgemm.nexora.saf.CreateDocumentRequest
import com.snowgemm.nexora.saf.PickDocumentContract
import com.snowgemm.nexora.saf.PickDocumentsContract
import com.snowgemm.nexora.saf.PickTreeContract
import com.snowgemm.nexora.saf.SafDocumentGateway
import com.snowgemm.nexora.saf.SafPersistedGrant
import com.snowgemm.nexora.saf.SafPickerSelection
import com.snowgemm.nexora.saf.SafTreeGateway
import com.snowgemm.nexora.ui.components.BedrockCard
import com.snowgemm.nexora.ui.components.BedrockWorldsCard
import com.snowgemm.nexora.ui.components.CoreCard
import com.snowgemm.nexora.ui.components.DiagnosticsSection
import com.snowgemm.nexora.ui.components.Header
import com.snowgemm.nexora.ui.components.HeroCard
import com.snowgemm.nexora.ui.components.FirstRunSetupCard
import com.snowgemm.nexora.ui.components.OperationsCard
import com.snowgemm.nexora.ui.components.RuntimePrototypeCard
import com.snowgemm.nexora.ui.components.SectionLabel
import com.snowgemm.nexora.ui.components.StorageAccessSection
import com.snowgemm.nexora.ui.components.StorageCard
import com.snowgemm.nexora.ui.components.UpdateSettingsCard
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class NexoraTab(val label: String, val iconRes: Int) {
    Home("Home", R.drawable.ic_nav_home),
    Library("Library", R.drawable.ic_nav_library),
    Tools("Tools", R.drawable.ic_nav_tools),
    Settings("Settings", R.drawable.ic_nav_settings)
}

private const val STORAGE_PREFS = "nexora_storage"
private const val TREE_URI_KEY = "tree_uri"
private const val TREE_FLAGS_KEY = "tree_flags"
private const val WORLDS_TREE_URI_KEY = "bedrock_worlds_tree_uri"
private const val WORLDS_TREE_FLAGS_KEY = "bedrock_worlds_tree_flags"
private const val SETUP_GUIDE_DISMISSED_KEY = "setup_guide_dismissed"

@Composable
internal fun NexoraApp(
    installResult: ApkInstallUiResult? = null,
    onDismissInstallResult: () -> Unit = {}
) {
    val activityContext = LocalContext.current
    val context = activityContext.applicationContext
    val scope = rememberCoroutineScope()

    val operations = remember(context) { NexoraOperations(context) }
    var selectedTab by remember { mutableStateOf(NexoraTab.Home) }
    var showSetupGuide by remember(context) {
        mutableStateOf(
            !isSetupGuideDismissed(context) &&
                readGrant(context) == null &&
                readWorldsGrant(context) == null
        )
    }

    var isLoading by remember { mutableStateOf(false) }
    var isConnected by remember { mutableStateOf(false) }
    var rootEntryCount by remember { mutableIntStateOf(0) }
    var storageMessage by remember { mutableStateOf<String?>(null) }
    var coreVersion by remember { mutableStateOf<String?>(null) }
    var isOperationRunning by remember { mutableStateOf(false) }
    var operationStatus by remember { mutableStateOf("No operations yet") }
    var operationResult by remember { mutableStateOf<String?>(null) }
    var operationError by remember { mutableStateOf<String?>(null) }
    var activeCancellation by remember { mutableStateOf<CancellationSignal?>(null) }
    var installPermissionRequired by remember { mutableStateOf(false) }
    var pendingRestoreSelection by remember { mutableStateOf<SafPickerSelection?>(null) }
    var pendingRestoreGrant by remember { mutableStateOf<SafPersistedGrant?>(null) }
    var bedrockStatus by remember { mutableStateOf<BedrockInstallationStatus?>(null) }
    var isCheckingBedrock by remember { mutableStateOf(false) }
    var bedrockCheckError by remember { mutableStateOf<String?>(null) }
    var bedrockLaunchError by remember { mutableStateOf<String?>(null) }
    var isInspectingBedrockSource by remember { mutableStateOf(false) }
    var bedrockSourceStatus by remember { mutableStateOf<String?>(null) }
    var bedrockSourceError by remember { mutableStateOf<String?>(null) }
    var runtimeLabError by remember { mutableStateOf<String?>(null) }
    var activeBedrockInspectionCancellation by remember { mutableStateOf<CancellationSignal?>(null) }
    var worldsFolderConnected by remember { mutableStateOf(false) }
    var isConnectingWorldsFolder by remember { mutableStateOf(false) }
    var isDisconnectingWorldsFolder by remember { mutableStateOf(false) }
    var worldsFolderError by remember { mutableStateOf<String?>(null) }
    var bedrockWorlds by remember { mutableStateOf<List<BedrockWorldSummary>>(emptyList()) }
    var pendingWorldExport by remember { mutableStateOf<BedrockWorldSummary?>(null) }
    var isScanningWorlds by remember { mutableStateOf(false) }
    var worldScanStatus by remember { mutableStateOf<String?>(null) }
    var worldScanError by remember { mutableStateOf<String?>(null) }
    var activeWorldScanCancellation by remember { mutableStateOf<CancellationSignal?>(null) }
    var diagnosticsStatus by remember { mutableStateOf<String?>(null) }
    var diagnosticsError by remember { mutableStateOf<String?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            activeCancellation?.cancel()
            activeWorldScanCancellation?.cancel()
            activeBedrockInspectionCancellation?.cancel()
        }
    }

    fun startOperation(
        initialStatus: String,
        onCompleted: ((String) -> Unit)? = null,
        action: (onStatus: (String) -> Unit, cancellationSignal: CancellationSignal) -> String
    ): Boolean {
        if (isOperationRunning || isScanningWorlds || isInspectingBedrockSource ||
            isConnectingWorldsFolder || isDisconnectingWorldsFolder
        ) return false
        val cancellationSignal = CancellationSignal()
        isOperationRunning = true
        activeCancellation = cancellationSignal
        scope.launch {
            operationStatus = initialStatus
            operationResult = null
            operationError = null
            var completedSummary: String? = null
            try {
                val summary = withContext(Dispatchers.IO) {
                    action(
                        { nextStatus -> scope.launch { operationStatus = nextStatus } },
                        cancellationSignal
                    )
                }
                operationResult = summary
                operationStatus = "Completed"
                completedSummary = summary
            } catch (_: OperationCanceledException) {
                operationStatus = "Operation cancelled"
            } catch (cancelled: CancellationException) {
                operationStatus = "Operation cancelled"
                throw cancelled
            } catch (failure: ApkInstallPermissionRequiredException) {
                installPermissionRequired = true
                operationStatus = "Installation permission required"
                operationError = failure.message
            } catch (failure: Exception) {
                operationStatus = "Operation failed"
                operationError = failure.message ?: "The operation failed."
            } finally {
                activeCancellation = null
                isOperationRunning = false
            }
            completedSummary?.let { summary -> onCompleted?.invoke(summary) }
        }
        return true
    }

    fun discardUnstartedExport(
        selection: SafPickerSelection,
        reportCleanupFailure: () -> Unit
    ) {
        scope.launch {
            val deleted = withContext(Dispatchers.IO) {
                runCatching {
                    SafDocumentGateway(context).deleteUnstartedExportDocument(selection)
                }.getOrDefault(false)
            }
            if (!deleted) reportCleanupFailure()
        }
    }

    val folderPicker = rememberLauncherForActivityResult(PickTreeContract()) { selection ->
        if (selection != null) {
            scope.launch {
                isLoading = true
                storageMessage = null
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        val previous = readGrant(context)
                        val grant = SafPersistedGrant.persist(
                            resolver = context.contentResolver,
                            selection = selection,
                            requireRead = true,
                            requireTree = true
                        )
                        var accepted = false
                        try {
                            val entryCount = SafTreeGateway(context, grant).listChildren().size
                            saveGrant(context, grant.uriString, grant.modeFlags)
                            accepted = true
                            previous?.takeIf { it.first != grant.uriString }?.let { old ->
                                runCatching {
                                    context.contentResolver.releasePersistableUriPermission(
                                        android.net.Uri.parse(old.first),
                                        old.second
                                    )
                                }
                            }
                            entryCount
                        } finally {
                            // Keep an existing grant when the user reselects the same folder
                            // but the provider temporarily fails validation.
                            if (!accepted && previous?.first != grant.uriString) {
                                runCatching { grant.release(context.contentResolver) }
                            }
                        }
                    }
                }
                result.onSuccess { count ->
                    isConnected = true
                    rootEntryCount = count
                    storageMessage = null
                }.onFailure { failure ->
                    storageMessage = failure.message ?: "Could not read the selected folder."
                }
                isLoading = false
            }
        }
    }

    val worldsFolderPicker = rememberLauncherForActivityResult(PickTreeContract()) { selection ->
        if (selection != null &&
            !isConnectingWorldsFolder &&
            !isDisconnectingWorldsFolder &&
            !isScanningWorlds &&
            !isOperationRunning &&
            !isInspectingBedrockSource
        ) {
            isConnectingWorldsFolder = true
            worldsFolderError = null
            scope.launch {
                try {
                    val previous = readWorldsGrant(context)
                    val count = withContext(Dispatchers.IO) {
                        val grant = SafPersistedGrant.persist(
                            resolver = context.contentResolver,
                            selection = selection,
                            requireRead = true,
                            requireWrite = true,
                            requireTree = true
                        )
                        var accepted = false
                        try {
                            val entryCount = SafTreeGateway(context, grant).listChildren(
                                maxChildren = BedrockWorldScanner.MAX_ROOT_ENTRIES
                            ).size
                            saveWorldsGrant(context, grant.uriString, grant.modeFlags)
                            accepted = true
                            previous?.takeIf { it.first != grant.uriString }?.let { old ->
                                runCatching {
                                    context.contentResolver.releasePersistableUriPermission(
                                        android.net.Uri.parse(old.first),
                                        old.second
                                    )
                                }
                            }
                            entryCount
                        } finally {
                            // Do not revoke the active grant if this was a failed revalidation
                            // of the same tree URI.
                            if (!accepted && previous?.first != grant.uriString) {
                                runCatching { grant.release(context.contentResolver) }
                            }
                        }
                    }
                    worldsFolderConnected = true
                    worldsFolderError = null
                    bedrockWorlds = emptyList()
                    worldScanError = null
                    worldScanStatus = "Folder connected • $count direct entries available."
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    worldsFolderError = failure.message ?: "Could not access the selected worlds folder."
                } finally {
                    isConnectingWorldsFolder = false
                }
            }
        }
    }

    val backupPicker = rememberLauncherForActivityResult(CreateDocumentContract()) { destination ->
        if (destination != null) {
            val saved = readGrant(context)
            if (saved == null) {
                operationError = "Choose a source folder before creating a backup."
                discardUnstartedExport(destination) {
                    operationError = "The backup could not start; an empty destination file may remain."
                }
            } else {
                val sourceGrant = SafPersistedGrant(saved.first, saved.second, isTree = true)
                val started = startOperation("Preparing backup…") { onStatus, cancellationSignal ->
                    operations.createBackupFromTree(
                        sourceGrant,
                        destination,
                        onStatus = onStatus,
                        onTransferProgress = { files, bytes, path ->
                            onStatus("Staging $files files • ${formatBytes(bytes)} • $path")
                        },
                        cancellationSignal = cancellationSignal
                    )
                }
                if (!started) {
                    operationError = "Another operation is already running."
                    discardUnstartedExport(destination) {
                        operationError = "The backup could not start; an empty destination file may remain."
                    }
                }
            }
        }
    }

    val verifyPicker = rememberLauncherForActivityResult(
        PickDocumentContract()
    ) { selection ->
        if (selection != null) {
            val started = startOperation("Preparing backup verification…") { onStatus, cancellationSignal ->
                operations.verifyBackup(selection, onStatus, cancellationSignal)
            }
            if (!started) operationError = "Another operation is already running."
        }
    }

    val apkPicker = rememberLauncherForActivityResult(
        PickDocumentsContract()
    ) { selections ->
        if (!selections.isNullOrEmpty()) {
            val started = startOperation("Preparing APK set inspection…") { onStatus, cancellationSignal ->
                operations.inspectApkSet(selections, onStatus, cancellationSignal)
            }
            if (!started) operationError = "Another operation is already running."
        }
    }

    val installApkPicker = rememberLauncherForActivityResult(
        PickDocumentsContract()
    ) { selections ->
        if (!selections.isNullOrEmpty()) {
            installPermissionRequired = false
            val started = startOperation("Preparing Android package installation…") { onStatus, cancellationSignal ->
                operations.installApkSet(selections, onStatus, cancellationSignal)
            }
            if (!started) operationError = "Another operation is already running."
        }
    }

    val restoreDestinationPicker = rememberLauncherForActivityResult(PickTreeContract()) { destination ->
        val sourceSelection = pendingRestoreSelection
        val sourceGrant = pendingRestoreGrant
        pendingRestoreSelection = null
        pendingRestoreGrant = null

        if (sourceSelection != null && sourceGrant != null) {
            if (destination == null) {
                scope.launch(Dispatchers.IO) {
                    runCatching { sourceGrant.release(context.contentResolver) }
                }
                operationStatus = "Restore cancelled before writing"
            } else {
                scope.launch {
                    val destinationResult = withContext(Dispatchers.IO) {
                        runCatching {
                            SafPersistedGrant.persist(
                                resolver = context.contentResolver,
                                selection = destination,
                                requireRead = true,
                                requireWrite = true,
                                requireTree = true
                            )
                        }
                    }
                    destinationResult.onSuccess { destinationGrant ->
                        val savedTree = readGrant(context)
                        val destinationIsSavedTree =
                            savedTree?.first == destinationGrant.uriString
                        savedTree?.takeIf { it.first == destinationGrant.uriString }?.let { saved ->
                            saveGrant(
                                context,
                                destinationGrant.uriString,
                                saved.second or destinationGrant.modeFlags
                            )
                        }

                        val started = startOperation("Preparing restore…") { onStatus, cancellationSignal ->
                            try {
                                operations.restoreBackup(
                                    sourceSelection,
                                    destinationGrant,
                                    onStatus = onStatus,
                                    onTransferProgress = { files, bytes, path ->
                                        onStatus("Restoring $files files • ${formatBytes(bytes)} • $path")
                                    },
                                    cancellationSignal = cancellationSignal
                                )
                            } finally {
                                runCatching { sourceGrant.release(context.contentResolver) }
                                if (!destinationIsSavedTree) {
                                    runCatching { destinationGrant.release(context.contentResolver) }
                                }
                            }
                        }
                        if (!started) {
                            runCatching { sourceGrant.release(context.contentResolver) }
                            if (!destinationIsSavedTree) {
                                runCatching { destinationGrant.release(context.contentResolver) }
                            }
                            operationError = "Another operation is already running."
                        }
                    }.onFailure { failure ->
                        withContext(Dispatchers.IO) {
                            runCatching { sourceGrant.release(context.contentResolver) }
                        }
                        operationError = failure.message ?: "Could not access the restore destination."
                    }
                }
            }
        }
    }

    val restorePicker = rememberLauncherForActivityResult(
        PickDocumentContract()
    ) { selection ->
        if (selection != null) {
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        SafPersistedGrant.persist(
                            resolver = context.contentResolver,
                            selection = selection,
                            requireRead = true
                        )
                    }
                }
                result.onSuccess { grant ->
                    pendingRestoreGrant = grant
                    pendingRestoreSelection = SafPickerSelection(grant.uri, grant.modeFlags)
                    operationStatus = "Choose where the restored files should be placed."
                    restoreDestinationPicker.launch(null)
                }.onFailure { failure ->
                    operationError = failure.message ?: "Could not read the selected backup."
                }
            }
        }
    }

    val diagnosticsPicker = rememberLauncherForActivityResult(CreateDocumentContract()) { selection ->
        if (selection != null) {
            diagnosticsStatus = null
            diagnosticsError = null
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        val input = DiagnosticsInput(
                            generatedAtMs = System.currentTimeMillis(),
                            app = DiagnosticsAppInfo(
                                versionName = BuildConfig.VERSION_NAME,
                                versionCode = BuildConfig.VERSION_CODE.toLong(),
                                flavor = BuildConfig.FLAVOR,
                                debug = BuildConfig.DEBUG
                            ),
                            device = DiagnosticsDeviceInfo(
                                sdkInt = Build.VERSION.SDK_INT,
                                release = Build.VERSION.RELEASE ?: "",
                                manufacturer = Build.MANUFACTURER ?: "",
                                model = Build.MODEL ?: "",
                                abis = Build.SUPPORTED_ABIS?.toList() ?: emptyList()
                            ),
                            coreVersion = NexoraNative.coreVersionOrNull(),
                            storage = DiagnosticsStorageInfo(
                                libraryGrantPresent = readGrant(context) != null,
                                worldsGrantPresent = readWorldsGrant(context) != null,
                                setupGuideDismissed = isSetupGuideDismissed(context)
                            ),
                            lastOperationStatus = operationStatus,
                            lastOperationError = operationError,
                            crashReports = CrashReporter.reports(context).map { report ->
                                DiagnosticsCrashSummary(
                                    name = report.name,
                                    sizeBytes = report.length(),
                                    tail = CrashReporter.newestTail(report)
                                )
                            }
                        )
                        val json = DiagnosticsReport.build(input)
                        val output = context.contentResolver
                            .openOutputStream(selection.uri, "wt")
                            ?: context.contentResolver.openOutputStream(selection.uri)
                            ?: error("Could not open the selected file.")
                        output.use { stream -> stream.write(json.toByteArray(Charsets.UTF_8)) }
                    }
                }
                result.onSuccess {
                    diagnosticsStatus = "Diagnostics report saved to the selected file."
                }.onFailure { failure ->
                    diagnosticsError = failure.message
                        ?: "Could not write the diagnostics report."
                }
            }
        }
    }

    fun scanBedrockWorlds() {
        if (isScanningWorlds || isOperationRunning || isInspectingBedrockSource ||
            isConnectingWorldsFolder || isDisconnectingWorldsFolder
        ) return
        val saved = readWorldsGrant(context)
        if (saved == null) {
            worldsFolderError = "Choose an accessible folder that directly contains Bedrock world folders."
            return
        }

        val cancellationSignal = CancellationSignal()
        activeWorldScanCancellation = cancellationSignal
        isScanningWorlds = true
        scope.launch {
            worldsFolderError = null
            worldScanError = null
            worldScanStatus = "Preparing world scan…"
            try {
                val report = withContext(Dispatchers.IO) {
                    operations.scanBedrockWorlds(
                        grant = SafPersistedGrant(
                            uriString = saved.first,
                            modeFlags = saved.second,
                            isTree = true
                        ),
                        cancellationSignal = cancellationSignal,
                        onStatus = { message ->
                            scope.launch { worldScanStatus = message }
                        }
                    )
                }
                bedrockWorlds = report.worlds
                val limitNote = if (report.skippedFolders > 0) {
                    " • ${report.skippedFolders} folder(s) skipped by the scan limit"
                } else {
                    ""
                }
                worldScanStatus = if (report.worlds.isEmpty()) {
                    "Scanned ${report.scannedFolders} folder(s); no Bedrock world candidates found$limitNote."
                } else {
                    "Found ${report.worlds.size} world candidate(s) in ${report.scannedFolders} folder(s)$limitNote."
                }
            } catch (_: OperationCanceledException) {
                worldScanStatus = "World scan cancelled."
            } catch (cancelled: CancellationException) {
                worldScanStatus = "World scan cancelled."
                throw cancelled
            } catch (failure: Exception) {
                worldScanError = failure.message ?: "Could not scan the selected worlds folder."
            } finally {
                activeWorldScanCancellation = null
                isScanningWorlds = false
            }
        }
    }

    val worldImportPicker = rememberLauncherForActivityResult(PickDocumentContract()) { selection ->
        if (selection != null) {
            val saved = readWorldsGrant(context)
            if (saved == null) {
                worldsFolderError = "Connect a writable Minecraft worlds folder before importing."
            } else {
                val destinationGrant = SafPersistedGrant(
                    uriString = saved.first,
                    modeFlags = saved.second,
                    isTree = true
                )
                val started = startOperation(
                    initialStatus = "Importing Bedrock world…",
                    onCompleted = { scanBedrockWorlds() }
                ) { onStatus, cancellationSignal ->
                    operations.importBedrockWorld(
                        selection = selection,
                        destinationGrant = destinationGrant,
                        onStatus = onStatus,
                        cancellationSignal = cancellationSignal
                    )
                }
                if (!started) operationError = "Another operation is already running."
            }
        }
    }

    val worldExportPicker = rememberLauncherForActivityResult(CreateDocumentContract()) { destination ->
        val world = pendingWorldExport
        pendingWorldExport = null
        if (destination != null && world == null) {
            worldsFolderError = "The world selection expired; choose the world again to export it."
            discardUnstartedExport(destination) {
                worldsFolderError = "The world selection expired; an empty destination file may remain."
            }
        } else if (destination != null && world != null) {
            val saved = readWorldsGrant(context)
            if (saved == null) {
                worldsFolderError = "The Minecraft worlds folder is no longer connected."
                discardUnstartedExport(destination) {
                    worldsFolderError = "The worlds folder is unavailable; an empty destination file may remain."
                }
            } else {
                val worldsGrant = SafPersistedGrant(
                    uriString = saved.first,
                    modeFlags = saved.second,
                    isTree = true
                )
                val started = startOperation("Exporting ${world.displayName}…") { onStatus, cancellationSignal ->
                    operations.exportBedrockWorld(
                        worldsGrant = worldsGrant,
                        folderName = world.folderName,
                        destination = destination,
                        onStatus = onStatus,
                        cancellationSignal = cancellationSignal
                    )
                }
                if (!started) {
                    operationError = "Another operation is already running."
                    discardUnstartedExport(destination) {
                        worldsFolderError = "The export could not start; an empty destination file may remain."
                    }
                }
            }
        }
    }

    fun disconnectWorldsFolder() {
        if (isOperationRunning || isScanningWorlds || isInspectingBedrockSource ||
            isConnectingWorldsFolder || isDisconnectingWorldsFolder
        ) return
        isDisconnectingWorldsFolder = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    readWorldsGrant(context)?.let { (uri, flags) ->
                        runCatching {
                            context.contentResolver.releasePersistableUriPermission(
                                android.net.Uri.parse(uri),
                                flags
                            )
                        }
                    }
                    clearWorldsGrant(context)
                }
                worldsFolderConnected = false
                bedrockWorlds = emptyList()
                worldScanStatus = null
                worldScanError = null
                worldsFolderError = null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                worldsFolderError = failure.message ?: "Could not disconnect the selected worlds folder."
            } finally {
                isDisconnectingWorldsFolder = false
            }
        }
    }

    fun launchBedrock() {
        bedrockLaunchError = null
        val launchIntent = BedrockAppLauncher.resolveLaunchIntent(activityContext.packageManager)
        if (launchIntent == null) {
            bedrockLaunchError = "Minecraft is installed, but Android did not provide an enabled, exported launcher activity."
            return
        }
        try {
            activityContext.startActivity(launchIntent)
        } catch (failure: android.content.ActivityNotFoundException) {
            bedrockLaunchError = failure.message
                ?: "Android could not find Minecraft's launcher activity."
        } catch (failure: SecurityException) {
            bedrockLaunchError = failure.message
                ?: "Android blocked the request to open Minecraft."
        }
    }

    suspend fun refreshBedrockStatus() {
        isCheckingBedrock = true
        bedrockCheckError = null
        bedrockLaunchError = null
        try {
            bedrockStatus = withContext(Dispatchers.IO) {
                operations.detectBedrockInstallation()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            bedrockCheckError = failure.message ?: "Could not inspect the installed package."
        } finally {
            isCheckingBedrock = false
        }
    }

    fun inspectBedrockSource() {
        if (isInspectingBedrockSource || isOperationRunning || isScanningWorlds ||
            isConnectingWorldsFolder || isDisconnectingWorldsFolder
        ) return

        val cancellationSignal = CancellationSignal()
        activeBedrockInspectionCancellation = cancellationSignal
        isInspectingBedrockSource = true
        bedrockSourceStatus = "Inspecting installed Minecraft files in place — no copy or download…"
        bedrockSourceError = null
        scope.launch {
            try {
                val summary = withContext(Dispatchers.IO) {
                    operations.inspectInstalledBedrockSource(cancellationSignal)
                }
                bedrockSourceStatus = summary
                bedrockSourceError = null
            } catch (cancelled: OperationCanceledException) {
                bedrockSourceStatus = "Source inspection cancelled."
            } catch (cancelled: CancellationException) {
                bedrockSourceStatus = "Source inspection cancelled."
                throw cancelled
            } catch (failure: Exception) {
                bedrockSourceError = failure.message
                    ?: "Could not inspect the installed Minecraft source."
            } finally {
                activeBedrockInspectionCancellation = null
                isInspectingBedrockSource = false
            }
        }
    }

    LaunchedEffect(Unit) {
        refreshBedrockStatus()
        coreVersion = withContext(Dispatchers.IO) {
            NexoraNative.coreVersionOrNull()
        }

        val savedWorlds = readWorldsGrant(context)
        if (savedWorlds != null) {
            val grant = SafPersistedGrant(
                uriString = savedWorlds.first,
                modeFlags = savedWorlds.second,
                isTree = true
            )
            val hasPersistedGrant = withContext(Dispatchers.IO) {
                grant.hasPersistedAccess(
                    context.contentResolver,
                    requireRead = true,
                    requireWrite = true
                )
            }
            if (!hasPersistedGrant) {
                clearWorldsGrant(context)
                worldsFolderConnected = false
                worldsFolderError = "World folder permission was revoked. Select the folder again."
            } else {
                val restoredWorldsFolder = withContext(Dispatchers.IO) {
                    runCatching {
                        SafTreeGateway(context, grant).listChildren(
                            maxChildren = BedrockWorldScanner.MAX_ROOT_ENTRIES
                        ).size
                    }
                }
                restoredWorldsFolder.onSuccess { count ->
                    worldsFolderConnected = true
                    worldsFolderError = null
                    worldScanStatus = "Saved worlds folder restored • $count direct entries available."
                }.onFailure {
                    // Keep a valid persisted grant when the document provider is temporarily unavailable.
                    worldsFolderConnected = false
                    worldsFolderError = "The saved permission is still present, but Android could not list this folder. Try again or reconnect it."
                }
            }
        }

        val saved = readGrant(context)
        if (saved != null) {
            val grant = SafPersistedGrant(
                uriString = saved.first,
                modeFlags = saved.second,
                isTree = true
            )
            val hasPersistedGrant = withContext(Dispatchers.IO) {
                grant.hasPersistedAccess(context.contentResolver, requireRead = true)
            }
            if (!hasPersistedGrant) {
                clearGrant(context)
                isConnected = false
                storageMessage = "Folder permission was revoked. Select the folder again."
            } else {
                val restored = withContext(Dispatchers.IO) {
                    runCatching { SafTreeGateway(context, grant).listChildren().size }
                }
                restored.onSuccess { count ->
                    isConnected = true
                    rootEntryCount = count
                    storageMessage = null
                }.onFailure {
                    // Do not discard a valid user grant because a provider failed one listing request.
                    isConnected = false
                    storageMessage = "The saved permission is still present, but Android could not list this folder. Try again or reconnect it."
                }
            }
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            NavigationBar {
                NexoraTab.values().forEach { tab ->
                    NavigationBarItem(
                        selected = selectedTab == tab,
                        onClick = { selectedTab = tab },
                        icon = {
                            val iconScale by animateFloatAsState(
                                targetValue = if (selectedTab == tab) 1.08f else 1f,
                                animationSpec = spring(
                                    dampingRatio = Spring.DampingRatioNoBouncy,
                                    stiffness = Spring.StiffnessMediumLow
                                )
                            )
                            Icon(
                                painter = painterResource(tab.iconRes),
                                contentDescription = null,
                                modifier = Modifier.graphicsLayer {
                                    scaleX = iconScale
                                    scaleY = iconScale
                                }
                            )
                        },
                        label = { Text(tab.label) }
                    )
                }
            }
        }
    ) { contentPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(contentPadding)
                .padding(horizontal = 22.dp, vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            Header()
            when (selectedTab) {
                NexoraTab.Home -> {
                    HeroCard()
                    SectionLabel("GAME DETECTION")
                    BedrockCard(
                        status = bedrockStatus,
                        isChecking = isCheckingBedrock,
                        isBusy = isOperationRunning || isScanningWorlds ||
                            isConnectingWorldsFolder || isDisconnectingWorldsFolder,
                        error = bedrockCheckError,
                        isInspectingSource = isInspectingBedrockSource,
                        sourceStatus = bedrockSourceStatus,
                        sourceError = bedrockSourceError,
                        launchError = bedrockLaunchError,
                        onLaunchMinecraft = ::launchBedrock,
                        onInspectSource = ::inspectBedrockSource,
                        onCheckAgain = { scope.launch { refreshBedrockStatus() } }
                    )
                    if (BuildConfig.DEBUG) {
                        SectionLabel("NATIVE RUNTIME LAB")
                        RuntimePrototypeCard(
                            onOpen = {
                                val instanceId = BedrockInstanceStorage
                                    .getOrCreatePrototypeInstanceId(context)
                                try {
                                    activityContext.startActivity(
                                        BedrockRuntimeActivity.createIntent(activityContext, instanceId)
                                    )
                                } catch (failure: Exception) {
                                    runtimeLabError = failure.message
                                        ?: "Could not open the runtime test host."
                                }
                            }
                        )
                        runtimeLabError?.let { message ->
                            Text(
                                text = message,
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                    if (showSetupGuide) {
                        val installedBedrock = bedrockStatus as? BedrockInstallationStatus.Installed
                        FirstRunSetupCard(
                            progress = SetupGuideProgress(
                                gameDetectionChecked = bedrockStatus != null,
                                worldsFolderConnected = worldsFolderConnected,
                                backupSourceConnected = isConnected
                            ),
                            minecraftStatus = when {
                                isCheckingBedrock -> "Checking Minecraft…"
                                installedBedrock != null -> {
                                    "Installed · v${installedBedrock.metadata.versionName ?: "unknown"}"
                                }
                                bedrockStatus == BedrockInstallationStatus.NotDetected -> "Not detected on this device"
                                bedrockCheckError != null -> "Could not check"
                                else -> "Not checked yet"
                            },
                            isCheckingMinecraft = isCheckingBedrock,
                            isBusy = isLoading || isConnectingWorldsFolder ||
                                isDisconnectingWorldsFolder || isScanningWorlds || isOperationRunning ||
                                isInspectingBedrockSource,
                            onCheckMinecraft = { scope.launch { refreshBedrockStatus() } },
                            onChooseWorldsFolder = { worldsFolderPicker.launch(null) },
                            onChooseBackupSource = { folderPicker.launch(null) },
                            onCreateFirstBackup = {
                                backupPicker.launch(
                                    CreateDocumentRequest(
                                        displayName = "nexora-first-backup-${System.currentTimeMillis()}.zip"
                                    )
                                )
                            },
                            onDismiss = {
                                setSetupGuideDismissed(context, true)
                                showSetupGuide = false
                            }
                        )
                    }
                }
                NexoraTab.Library -> {
                    SectionLabel("WORLD LIBRARY")
                    BedrockWorldsCard(
                        isConnected = worldsFolderConnected,
                        isConnecting = isConnectingWorldsFolder,
                        isDisconnecting = isDisconnectingWorldsFolder,
                        isScanning = isScanningWorlds,
                        isBusy = isOperationRunning || isInspectingBedrockSource,
                        worlds = bedrockWorlds,
                        status = worldScanStatus,
                        folderError = worldsFolderError,
                        scanError = worldScanError,
                        onChooseFolder = { worldsFolderPicker.launch(null) },
                        onDisconnect = ::disconnectWorldsFolder,
                        onScan = ::scanBedrockWorlds,
                        onImportWorld = {
                            worldImportPicker.launch(
                                arrayOf("application/octet-stream", "application/zip", "application/x-zip-compressed")
                            )
                        },
                        onExportWorld = { world ->
                            pendingWorldExport = world
                            worldExportPicker.launch(
                                CreateDocumentRequest(
                                    displayName = BedrockWorldArchive.suggestedFileName(world.displayName),
                                    mimeType = "application/octet-stream"
                                )
                            )
                        },
                        onCancel = { activeWorldScanCancellation?.cancel() }
                    )
                    SectionLabel("YOUR LIBRARY STORAGE")
                    StorageCard(
                        isConnected = isConnected,
                        isLoading = isLoading,
                        isBusy = isOperationRunning || isInspectingBedrockSource,
                        rootEntryCount = rootEntryCount,
                        message = storageMessage,
                        onChooseFolder = { folderPicker.launch(null) },
                        onDisconnect = {
                            scope.launch {
                                isLoading = true
                                withContext(Dispatchers.IO) {
                                    readGrant(context)?.let { (uri, flags) ->
                                        runCatching {
                                            context.contentResolver.releasePersistableUriPermission(
                                                android.net.Uri.parse(uri),
                                                flags
                                            )
                                        }
                                    }
                                    clearGrant(context)
                                }
                                isConnected = false
                                rootEntryCount = 0
                                storageMessage = null
                                isLoading = false
                            }
                        }
                    )
                }
                NexoraTab.Tools -> {
                    SectionLabel("PLATFORM CORE")
                    CoreCard(coreVersion)
                    SectionLabel("BACKUP & PACKAGE TOOLS")
                    OperationsCard(
                        isConnected = isConnected,
                        isBusy = isOperationRunning || isInspectingBedrockSource,
                        installPermissionRequired = installPermissionRequired,
                        status = operationStatus,
                        result = operationResult,
                        error = operationError,
                        onCancel = {
                            activeCancellation?.cancel()
                            operationStatus = "Stopping after the current operation boundary…"
                        },
                        onInspectApk = {
                            apkPicker.launch(
                                arrayOf("application/vnd.android.package-archive", "application/octet-stream")
                            )
                        },
                        onInstallApkSet = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                                !activityContext.packageManager.canRequestPackageInstalls()
                            ) {
                                installPermissionRequired = true
                                operationError = "Allow Nexora to install apps from this source in Android settings, then try again."
                            } else {
                                installPermissionRequired = false
                                installApkPicker.launch(
                                    arrayOf("application/vnd.android.package-archive", "application/octet-stream")
                                )
                            }
                        },
                        onRequestInstallPermission = {
                            try {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                    activityContext.startActivity(
                                        Intent(
                                            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                            Uri.parse("package:${activityContext.packageName}")
                                        )
                                    )
                                } else {
                                    installPermissionRequired = false
                                }
                            } catch (failure: Exception) {
                                operationError = failure.message
                                    ?: "Android could not open the install permission settings."
                            }
                        },
                        onCreateBackup = {
                            backupPicker.launch(
                                CreateDocumentRequest(
                                    displayName = "nexora-backup-${System.currentTimeMillis()}.zip"
                                )
                            )
                        },
                        onVerifyBackup = {
                            verifyPicker.launch(arrayOf("application/zip", "application/octet-stream"))
                        },
                        onRestoreBackup = {
                            restorePicker.launch(arrayOf("application/zip", "application/octet-stream"))
                        }
                    )
                }
                NexoraTab.Settings -> {
                    StorageAccessSection(
                        libraryFolderGranted = readGrant(context) != null,
                        worldsFolderGranted = readWorldsGrant(context) != null
                    )
                    DiagnosticsSection(
                        status = diagnosticsStatus,
                        error = diagnosticsError,
                        onExport = {
                            diagnosticsPicker.launch(
                                CreateDocumentRequest(
                                    displayName = "nexora-diagnostics-${System.currentTimeMillis()}.json",
                                    mimeType = "application/json"
                                )
                            )
                        }
                    )
                    SectionLabel("FIRST-RUN SETUP")
                    Text(
                        text = "Review Minecraft detection, SAF folder access and your first backup setup.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    TextButton(onClick = {
                        selectedTab = NexoraTab.Home
                        showSetupGuide = true
                    }) {
                        Text("Open setup guide")
                    }
                    SectionLabel("UPDATE CHANNEL")
                    Text(
                        text = "Offline-first foundation • Minecraft files remain under your control.",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp, bottom = 12.dp)
                    )
                }
            }
            UpdateSettingsCard(
                activityContext = activityContext,
                showSettingsCard = selectedTab == NexoraTab.Settings
            )
        }
    }

    installResult?.let { result ->
        AlertDialog(
            onDismissRequest = onDismissInstallResult,
            title = {
                Text(if (result.succeeded) "Installation complete" else "Installation not completed")
            },
            text = { Text(result.message) },
            confirmButton = {
                TextButton(onClick = onDismissInstallResult) { Text("Done") }
            }
        )
    }
}

private fun saveGrant(context: Context, uriString: String, modeFlags: Int) {
    context.getSharedPreferences(STORAGE_PREFS, Context.MODE_PRIVATE)
        .edit()
        .putString(TREE_URI_KEY, uriString)
        .putInt(TREE_FLAGS_KEY, modeFlags)
        .apply()
}

private fun readGrant(context: Context): Pair<String, Int>? {
    val preferences = context.getSharedPreferences(STORAGE_PREFS, Context.MODE_PRIVATE)
    val uri = preferences.getString(TREE_URI_KEY, null) ?: return null
    return uri to preferences.getInt(TREE_FLAGS_KEY, 0)
}

private fun clearGrant(context: Context) {
    context.getSharedPreferences(STORAGE_PREFS, Context.MODE_PRIVATE)
        .edit()
        .remove(TREE_URI_KEY)
        .remove(TREE_FLAGS_KEY)
        .apply()
}

private fun saveWorldsGrant(context: Context, uriString: String, modeFlags: Int) {
    context.getSharedPreferences(STORAGE_PREFS, Context.MODE_PRIVATE)
        .edit()
        .putString(WORLDS_TREE_URI_KEY, uriString)
        .putInt(WORLDS_TREE_FLAGS_KEY, modeFlags)
        .apply()
}

private fun readWorldsGrant(context: Context): Pair<String, Int>? {
    val preferences = context.getSharedPreferences(STORAGE_PREFS, Context.MODE_PRIVATE)
    val uri = preferences.getString(WORLDS_TREE_URI_KEY, null) ?: return null
    return uri to preferences.getInt(WORLDS_TREE_FLAGS_KEY, 0)
}

private fun clearWorldsGrant(context: Context) {
    context.getSharedPreferences(STORAGE_PREFS, Context.MODE_PRIVATE)
        .edit()
        .remove(WORLDS_TREE_URI_KEY)
        .remove(WORLDS_TREE_FLAGS_KEY)
        .apply()
}

private fun isSetupGuideDismissed(context: Context): Boolean =
    context.getSharedPreferences(STORAGE_PREFS, Context.MODE_PRIVATE)
        .getBoolean(SETUP_GUIDE_DISMISSED_KEY, false)

private fun setSetupGuideDismissed(context: Context, dismissed: Boolean) {
    context.getSharedPreferences(STORAGE_PREFS, Context.MODE_PRIVATE)
        .edit()
        .putBoolean(SETUP_GUIDE_DISMISSED_KEY, dismissed)
        .apply()
}
