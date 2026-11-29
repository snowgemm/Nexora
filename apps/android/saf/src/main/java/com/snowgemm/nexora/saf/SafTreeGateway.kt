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
            !DocumentsContract.isTreeUri(grant.uri)
        ) {
            throw IllegalArgumentException("A persisted SAF tree grant is required")
        }
        grant.requirePersistedAccess(resolver, requireRead = true)
        knownDocumentIds.add(DocumentsContract.getTreeDocumentId(grant.uri))
    }

    fun listChildren(
        parentDocumentUri: Uri? = null,
        cancellationSignal: CancellationSignal? = null
    ): List<SafDocument> {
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
            maxChildren = MAX_QUERY_ENTRIES
        )
        synchronized(knownDocumentIdsLock) {
            children.forEach { child -> knownDocumentIds.add(child.documentId) }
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
        val workspace = createWorkspace()
        val state = ImportState(limits, cancellationSignal, onProgress)

        try {
            ensureFreeSpace(workspace, limits.minFreeSpaceBytes)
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
            return SafWorkspaceSnapshot(
                directory = workspace,
                report = SafImportReport(state.filesCompleted, state.totalBytesCopied)
            )
        } catch (failure: Exception) {
            workspace.deleteRecursively()
            throw failure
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

            val input = resolver.openInputStream(document.uri)
                ?: throw IOException("The provider did not open " + relativePath)
            val actualSize = input.use { source ->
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

            if (declaredSize != null && actualSize != declaredSize) {
                throw IOException("Document size changed while reading " + relativePath)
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
            val flagsIndex = result.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_FLAGS)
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
            !DocumentsContract.isTreeUri(uri) ||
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
