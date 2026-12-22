package com.snowgemm.nexora.saf

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.os.StatFs
import android.provider.DocumentsContract
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.HashSet
import java.util.Locale
import java.util.UUID

/**
 * Imports a user-granted SAF tree into an app-private staging directory.
 *
 * Run every operation from a blocking worker. Never pass a content URI to the
 * path-based Rust API; only the returned private workspace path is a filesystem path.
 */
class SafTreeGateway(
    context: Context,
    private val grant: SafPersistedGrant
) {
    private val applicationContext = context.applicationContext
    private val resolver: ContentResolver = applicationContext.contentResolver
    private val workspaceBase = File(applicationContext.cacheDir, "nexora-saf")
    private val knownDocumentIds = HashSet<String>()
    private val knownDocumentIdsLock = Any()

    init {
        if (grant.uri.scheme != "content" ||
            !grant.isTree ||
            !grant.uri.isTreeDocumentUri()
        ) {
            throw IllegalArgumentException("A persisted SAF tree grant is required")
        }
        grant.requirePersistedAccess(resolver, requireRead = true)
        knownDocumentIds.add(DocumentsContract.getTreeDocumentId(grant.uri))
    }

    fun listChildren(
        parentDocumentUri: Uri? = null,
        cancellationSignal: CancellationSignal? = null,
        maxChildren: Int = MAX_QUERY_ENTRIES,
        trackChildrenForTraversal: Boolean = true
    ): List<SafDocument> {
        require(maxChildren in 1..MAX_QUERY_ENTRIES) {
            "maxChildren must be between 1 and $MAX_QUERY_ENTRIES"
        }
        requireReadAccess()
        val parentId = if (parentDocumentUri == null) {
            DocumentsContract.getTreeDocumentId(grant.uri)
        } else {
            requireSameTree(parentDocumentUri)
            DocumentsContract.getDocumentId(parentDocumentUri)
        }
        val isKnownDocument = synchronized(knownDocumentIdsLock) {
            parentId in knownDocumentIds
        }
        if (!isKnownDocument) {
            throw IllegalArgumentException("Parent document was not discovered through this SAF tree")
        }
        val children = queryChildren(
            parentDocumentId = parentId,
            cancellationSignal = cancellationSignal,
            maxChildren = maxChildren
        )
        if (trackChildrenForTraversal) {
            synchronized(knownDocumentIdsLock) {
                children.forEach { child -> knownDocumentIds.add(child.documentId) }
            }
        }
        return children
    }

    /**
     * Copies the selected tree to a unique cache directory.
     * Empty directories are preserved. SAF does not expose a portable symlink model.
     */
    fun importTreeToWorkspace(
        limits: SafImportLimits = SafImportLimits(),
        cancellationSignal: CancellationSignal? = null,
        onProgress: ((SafTransferProgress) -> Unit)? = null
    ): SafWorkspaceSnapshot {
        requireReadAccess()
        limits.validate()
        cancellationSignal?.throwIfCanceled()
        val workspace = createWorkspace()
        val state = ImportState(limits, cancellationSignal, onProgress)

        try {
            ensureFreeSpace(workspace, limits.minFreeSpaceBytes)
            cancellationSignal?.throwIfCanceled()
            val rootId = DocumentsContract.getTreeDocumentId(grant.uri)
            copyDirectory(
                parentDocumentId = rootId,
                destinationDirectory = workspace,
                rootDirectory = workspace,
                pathSegments = emptyList(),
                ancestorIds = setOf(rootId),
                depth = 0,
                state = state
            )
            cancellationSignal?.throwIfCanceled()
            return SafWorkspaceSnapshot(
                directory = workspace,
                report = SafImportReport(state.filesCompleted, state.totalBytesCopied)
            )
        } catch (failure: Exception) {
            workspace.deleteRecursively()
            throw failure
        }
    }


    /**
     * Copies one previously discovered direct child directory into a private workspace.
     * The caller must obtain the child from this gateway's listChildren() result.
     */
    fun importChildDirectoryToWorkspace(
        child: SafDocument,
        limits: SafImportLimits = SafImportLimits(),
        cancellationSignal: CancellationSignal? = null,
        onProgress: ((SafTransferProgress) -> Unit)? = null
    ): SafWorkspaceSnapshot {
        requireReadAccess()
        limits.validate()
        cancellationSignal?.throwIfCanceled()
        if (!child.isDirectory || child.isVirtualDocument) {
            throw IOException("The selected Bedrock world is not a readable directory.")
        }
        requireSameTree(child.uri)
        val childId = DocumentsContract.getDocumentId(child.uri)
        if (child.documentId != childId) {
            throw IllegalArgumentException("The selected SAF document identity changed.")
        }
        val known = synchronized(knownDocumentIdsLock) { childId in knownDocumentIds }
        if (!known) {
            throw IllegalArgumentException("The selected directory was not discovered in this SAF tree.")
        }

        val workspace = createWorkspace()
        val state = ImportState(limits, cancellationSignal, onProgress)
        val rootId = DocumentsContract.getTreeDocumentId(grant.uri)
        try {
            ensureFreeSpace(workspace, limits.minFreeSpaceBytes)
            cancellationSignal?.throwIfCanceled()
            copyDirectory(
                parentDocumentId = childId,
                destinationDirectory = workspace,
                rootDirectory = workspace,
                pathSegments = emptyList(),
                ancestorIds = setOf(rootId, childId),
                depth = 0,
                state = state
            )
            cancellationSignal?.throwIfCanceled()
            return SafWorkspaceSnapshot(
                directory = workspace,
                report = SafImportReport(state.filesCompleted, state.totalBytesCopied)
            )
        } catch (failure: Exception) {
            workspace.deleteRecursively()
            throw failure
        }
    }

    /**
     * Restores a private workspace into a newly-created child directory in this SAF tree.
     *
     * SAF providers do not offer a transaction across multiple documents. If a write fails,
     * this method attempts to delete every document created by this operation and reports
     * whether cleanup was complete.
     */
    fun exportWorkspaceToNewChild(
        sourceDirectory: File,
        displayName: String,
        limits: SafImportLimits = SafImportLimits(),
        cancellationSignal: CancellationSignal? = null,
        onProgress: ((SafTransferProgress) -> Unit)? = null
    ): SafTreeExportReport {
        grant.requirePersistedAccess(resolver, requireRead = false, requireWrite = true)
        limits.validate()
        cancellationSignal?.throwIfCanceled()
        val safeRootName = PortableDocumentName.validateSegment(displayName)
        val workspaceTree = SafWorkspaceTreeScanner.scan(
            sourceDirectory = sourceDirectory,
            workspaceBase = workspaceBase,
            limits = limits,
            cancellationSignal = cancellationSignal
        )
        cancellationSignal?.throwIfCanceled()
        val rootDocumentId = DocumentsContract.getTreeDocumentId(grant.uri)
        val rootUri = DocumentsContract.buildDocumentUriUsingTree(grant.uri, rootDocumentId)
        requireDirectorySupportsCreate(rootUri)

        val createdDocuments = ArrayList<Uri>(workspaceTree.entries.size + 1)
        val directoryUris = HashMap<String, Uri>()
        var filesCompleted = 0
        var totalBytesWritten = 0L

        try {
            cancellationSignal?.throwIfCanceled()
            val destinationRoot = DocumentsContract.createDocument(
                resolver,
                rootUri,
                DocumentsContract.Document.MIME_TYPE_DIR,
                safeRootName
            ) ?: throw IOException("The document provider could not create the restore directory")
            createdDocuments += destinationRoot
            directoryUris[""] = destinationRoot
            cancellationSignal?.throwIfCanceled()

            for (entry in workspaceTree.entries) {
                cancellationSignal?.throwIfCanceled()
                val segments = entry.relativePath.split('/')
                val parentPath = segments.dropLast(1).joinToString("/")
                val parentUri = directoryUris[parentPath]
                    ?: throw IOException("A restore parent directory was not created: " + parentPath)
                val name = segments.last()

                if (entry.isDirectory) {
                    val directory = DocumentsContract.createDocument(
                        resolver,
                        parentUri,
                        DocumentsContract.Document.MIME_TYPE_DIR,
                        name
                    ) ?: throw IOException("The document provider could not create " + entry.relativePath)
                    createdDocuments += directory
                    directoryUris[entry.relativePath] = directory
                    continue
                }

                val document = DocumentsContract.createDocument(
                    resolver,
                    parentUri,
                    "application/octet-stream",
                    name
                ) ?: throw IOException("The document provider could not create " + entry.relativePath)
                createdDocuments += document

                val output = resolver.openOutputStream(document, "w")
                    ?: throw IOException("The document provider did not open " + entry.relativePath)
                val copied = entry.file.inputStream().use { input ->
                    output.use { target ->
                        BoundedStreamCopier.copy(
                            input = input,
                            output = target,
                            path = entry.relativePath,
                            maxFileBytes = limits.maxFileBytes,
                            remainingTotalBytes = limits.maxTotalBytes - totalBytesWritten,
                            checkCancelled = { cancellationSignal?.throwIfCanceled() },
                            onBytesCopied = { count ->
                                totalBytesWritten += count.toLong()
                                onProgress?.invoke(
                                    SafTransferProgress(
                                        filesCompleted = filesCompleted,
                                        totalBytesCopied = totalBytesWritten,
                                        currentRelativePath = entry.relativePath
                                    )
                                )
                            }
                        ).also { target.flush() }
                    }
                }
                if (copied != entry.sizeBytes || entry.file.length() != entry.sizeBytes) {
                    throw IOException("A restored source file changed during SAF export: " + entry.relativePath)
                }
                filesCompleted += 1
                onProgress?.invoke(
                    SafTransferProgress(
                        filesCompleted = filesCompleted,
                        totalBytesCopied = totalBytesWritten,
                        currentRelativePath = entry.relativePath
                    )
                )
            }

            cancellationSignal?.throwIfCanceled()
            if (filesCompleted != workspaceTree.fileCount ||
                totalBytesWritten != workspaceTree.totalBytes
            ) {
                throw IOException("SAF restore output does not match the preflighted workspace")
            }
            return SafTreeExportReport(
                documentUri = destinationRoot,
                displayName = safeRootName,
                fileCount = filesCompleted,
                totalBytesWritten = totalBytesWritten
            )
        } catch (failure: Exception) {
            var remainingDocuments = 0
            for (document in createdDocuments.asReversed()) {
                val deleted = try {
                    DocumentsContract.deleteDocument(resolver, document)
                } catch (_: Exception) {
                    false
                }
                if (!deleted) remainingDocuments += 1
            }
            if (failure is android.os.OperationCanceledException && remainingDocuments == 0) {
                throw failure
            }
            throw SafPartialTreeExportException(
                documentUri = createdDocuments.firstOrNull(),
                displayName = safeRootName,
                cleanupComplete = remainingDocuments == 0,
                remainingDocuments = remainingDocuments,
                cause = failure
            )
        }
    }

    private fun requireDirectorySupportsCreate(directoryUri: Uri) {
        val cursor = resolver.query(
            directoryUri,
            arrayOf(
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_FLAGS
            ),
            null,
            null,
            null
        ) ?: throw IOException("The document provider could not inspect the destination folder")

        cursor.use { result ->
            val mimeIndex = result.getColumnIndexOrThrow(
                DocumentsContract.Document.COLUMN_MIME_TYPE
            )
            val flagsIndex = result.getColumnIndexOrThrow(
                DocumentsContract.Document.COLUMN_FLAGS
            )
            if (!result.moveToFirst() || result.isNull(mimeIndex) || result.isNull(flagsIndex)) {
                throw IOException("The document provider returned incomplete destination metadata")
            }
            if (result.getString(mimeIndex) != DocumentsContract.Document.MIME_TYPE_DIR) {
                throw IOException("The selected SAF destination is not a directory")
            }
            val flags = result.getInt(flagsIndex)
            if ((flags and DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE) == 0) {
                throw IOException("The selected SAF destination does not support creating documents")
            }
        }
    }

    private fun copyDirectory(
        parentDocumentId: String,
        destinationDirectory: File,
        rootDirectory: File,
        pathSegments: List<String>,
        ancestorIds: Set<String>,
        depth: Int,
        state: ImportState
    ) {
        state.cancellationSignal?.throwIfCanceled()
        if (depth > state.limits.maxDepth) {
            throw IOException("SAF directory tree exceeded the configured depth limit")
        }

        val remainingEntries = state.limits.maxEntries - state.entriesVisited
        val children = queryChildren(
            parentDocumentId = parentDocumentId,
            cancellationSignal = state.cancellationSignal,
            maxChildren = remainingEntries
        )

        for (document in children) {
            state.cancellationSignal?.throwIfCanceled()
            val safeName = PortableDocumentName.validateSegment(document.displayName)
            val segments = pathSegments + safeName
            val relativePath = PortableDocumentName.validateRelativePath(segments)

            if (state.entriesVisited >= state.limits.maxEntries) {
                throw SafTransferEntryLimitException(relativePath, state.limits.maxEntries)
            }
            state.entriesVisited += 1

            val normalizedKey = relativePath.lowercase(Locale.ROOT)
            if (!state.seenPaths.add(normalizedKey)) {
                throw IOException("SAF tree contains a duplicate or case-colliding path: " + relativePath)
            }
            if (document.documentId in ancestorIds) {
                throw IOException("SAF provider returned a directory cycle at " + relativePath)
            }

            val target = File(destinationDirectory, safeName)
            ensureInsideWorkspace(rootDirectory, target)

            if (document.isDirectory) {
                if (!target.mkdir()) {
                    throw IOException("Could not create workspace directory " + relativePath)
                }
                copyDirectory(
                    parentDocumentId = document.documentId,
                    destinationDirectory = target,
                    rootDirectory = rootDirectory,
                    pathSegments = segments,
                    ancestorIds = ancestorIds + document.documentId,
                    depth = depth + 1,
                    state = state
                )
                continue
            }

            if (document.isVirtualDocument) {
                throw IOException("Virtual documents are not supported: " + relativePath)
            }
            if (state.filesCompleted >= state.limits.maxFiles) {
                throw SafTransferEntryLimitException(relativePath, state.limits.maxFiles)
            }

            val declaredSize = document.sizeBytes
            if (declaredSize != null && declaredSize < 0) {
                throw IOException("The document provider returned a negative file size")
            }
            if (declaredSize != null && declaredSize > state.limits.maxFileBytes) {
                throw SafTransferLimitException(relativePath, state.limits.maxFileBytes)
            }

            val totalRemaining = state.limits.maxTotalBytes - state.totalBytesCopied
            if (declaredSize != null && declaredSize > totalRemaining) {
                throw SafTransferLimitException(relativePath, state.limits.maxTotalBytes)
            }
            ensureFreeSpace(workspace = rootDirectory, requiredBytes = (declaredSize ?: 0L) + state.limits.minFreeSpaceBytes)

            if (!target.createNewFile()) {
                throw IOException("Could not create workspace file " + relativePath)
            }

            var actualSize: Long
            var copyAttempt = 0
            while (true) {
                copyAttempt += 1
                val bytesBeforeAttempt = state.totalBytesCopied
                val input = resolver.openInputStream(document.uri)
                    ?: throw IOException("The provider did not open " + relativePath)
                actualSize = input.use { source ->
                    FileOutputStream(target).use { output ->
                        BoundedStreamCopier.copy(
                            input = source,
                            output = output,
                            path = relativePath,
                            maxFileBytes = state.limits.maxFileBytes,
                            remainingTotalBytes = totalRemaining,
                            checkCancelled = { state.cancellationSignal?.throwIfCanceled() },
                            onBytesCopied = { count ->
                                state.totalBytesCopied += count.toLong()
                                if (state.totalBytesCopied >= state.nextStorageCheckBytes) {
                                    ensureFreeSpace(rootDirectory, state.limits.minFreeSpaceBytes)
                                    state.nextStorageCheckBytes =
                                        state.totalBytesCopied + STORAGE_CHECK_INTERVAL
                                }
                                state.onProgress?.invoke(
                                    SafTransferProgress(
                                        filesCompleted = state.filesCompleted,
                                        totalBytesCopied = state.totalBytesCopied,
                                        currentRelativePath = relativePath
                                    )
                                )
                            }
                        ).also {
                            output.fd.sync()
                        }
                    }
                }
                if (declaredSize == null || actualSize == declaredSize) {
                    break
                }
                // A provider process can die mid-stream (trim/restart); the stream then
                // ends early. Roll back progress and re-open once before failing.
                state.totalBytesCopied = bytesBeforeAttempt
                if (copyAttempt >= 2) {
                    throw IOException(
                        "Document size changed while reading " + relativePath +
                            " (declared=" + declaredSize + " actual=" + actualSize +
                            " attempts=" + copyAttempt + ")"
                    )
                }
            }
            state.filesCompleted += 1
            state.onProgress?.invoke(
                SafTransferProgress(
                    filesCompleted = state.filesCompleted,
                    totalBytesCopied = state.totalBytesCopied,
                    currentRelativePath = relativePath
                )
            )
        }
    }

    private fun queryChildren(
        parentDocumentId: String,
        cancellationSignal: CancellationSignal?,
        maxChildren: Int
    ): List<SafDocument> {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(
            grant.uri,
            parentDocumentId
        )
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_FLAGS
        )
        val cursor = resolver.query(
            childrenUri,
            projection,
            null,
            null,
            null,
            cancellationSignal
        ) ?: throw IOException("The document provider returned no directory listing")

        return cursor.use { result ->
            val idIndex = result.getColumnIndexOrThrow(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID
            )
            val nameIndex = result.getColumnIndexOrThrow(
                DocumentsContract.Document.COLUMN_DISPLAY_NAME
            )
            val mimeIndex = result.getColumnIndexOrThrow(
                DocumentsContract.Document.COLUMN_MIME_TYPE
            )
            val sizeIndex = result.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
            val flagsIndex = result.getColumnIndexOrThrow(
                DocumentsContract.Document.COLUMN_FLAGS
            )
            val documents = ArrayList<SafDocument>(minOf(result.count, maxChildren))

            while (result.moveToNext()) {
                cancellationSignal?.throwIfCanceled()
                if (documents.size >= maxChildren) {
                    throw SafTransferEntryLimitException(
                        path = "directory",
                        maxEntries = maxChildren
                    )
                }

                val documentId = result.getString(idIndex)
                    ?: throw IOException("Document provider returned a row without an ID")
                val name = result.getString(nameIndex)
                    ?: throw IOException("Document provider returned a row without a display name")
                val mime = result.getString(mimeIndex)
                    ?: throw IOException("Document provider returned a row without a MIME type")
                val size = if (sizeIndex >= 0 && !result.isNull(sizeIndex)) {
                    result.getLong(sizeIndex)
                } else {
                    null
                }
                if (result.isNull(flagsIndex)) {
                    throw IOException("Document provider returned no document flags")
                }
                val flags = result.getInt(flagsIndex)
                documents += SafDocument(
                    uri = DocumentsContract.buildDocumentUriUsingTree(grant.uri, documentId),
                    documentId = documentId,
                    displayName = name,
                    mimeType = mime,
                    sizeBytes = size,
                    flags = flags
                )
            }
            documents
        }
    }

    private fun requireSameTree(uri: Uri) {
        if (uri.scheme != "content" ||
            uri.authority != grant.uri.authority ||
            !uri.isTreeDocumentUri() ||
            DocumentsContract.getTreeDocumentId(uri) != DocumentsContract.getTreeDocumentId(grant.uri)
        ) {
            throw IllegalArgumentException("Document URI is outside the selected SAF tree")
        }
    }

    private fun requireReadAccess() {
        grant.requirePersistedAccess(resolver, requireRead = true)
    }

    private fun createWorkspace(): File {
        if (!workspaceBase.exists() && !workspaceBase.mkdirs()) {
            throw IOException("Could not create private SAF workspace")
        }
        if (!workspaceBase.isDirectory) {
            throw IOException("Private SAF workspace is not a directory")
        }
        val workspace = File(workspaceBase, "tree-" + UUID.randomUUID().toString())
        if (!workspace.mkdir()) {
            throw IOException("Could not allocate a private SAF workspace")
        }
        return workspace
    }

    private fun ensureInsideWorkspace(root: File, target: File) {
        val canonicalRoot = root.canonicalFile
        val canonicalTarget = target.canonicalFile
        val rootPrefix = canonicalRoot.path + File.separator
        if (!canonicalTarget.path.startsWith(rootPrefix)) {
            throw IOException("SAF document name escaped the private workspace")
        }
    }

    private fun ensureFreeSpace(workspace: File, requiredBytes: Long = 0L) {
        val availableBytes = StatFs(workspace.absolutePath).availableBytes
        val minimumAvailable = requiredBytes.coerceAtLeast(0L)
        if (availableBytes < minimumAvailable) {
            throw SafInsufficientStorageException(
                requiredBytes = minimumAvailable,
                availableBytes = availableBytes
            )
        }
    }

    private data class ImportState(
        val limits: SafImportLimits,
        val cancellationSignal: CancellationSignal?,
        val onProgress: ((SafTransferProgress) -> Unit)?,
        val seenPaths: MutableSet<String> = HashSet(),
        var entriesVisited: Int = 0,
        var filesCompleted: Int = 0,
        var totalBytesCopied: Long = 0,
        var nextStorageCheckBytes: Long = STORAGE_CHECK_INTERVAL
    )

    private companion object {
        private const val MAX_QUERY_ENTRIES = 50_000
        private const val STORAGE_CHECK_INTERVAL = 4L * 1024 * 1024
    }
}
