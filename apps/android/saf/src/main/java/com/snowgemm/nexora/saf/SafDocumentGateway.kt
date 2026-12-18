package com.snowgemm.nexora.saf

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.CancellationSignal
import android.os.StatFs
import android.provider.DocumentsContract
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID

private const val MAX_SINGLE_DOCUMENT_BYTES = 1024L * 1024 * 1024
private const val MAX_BACKUP_DOCUMENT_BYTES = 3L * 1024 * 1024 * 1024
private const val MIN_FREE_SPACE_RESERVE_BYTES = 64L * 1024 * 1024
private const val STORAGE_CHECK_INTERVAL_BYTES = 4L * 1024 * 1024

/** Imports a picked document and exports a backup through ACTION_CREATE_DOCUMENT. */
class SafDocumentGateway(context: Context) {
    private val applicationContext = context.applicationContext
    private val resolver: ContentResolver = applicationContext.contentResolver
    private val workspaceBase = File(applicationContext.cacheDir, "nexora-saf")

    /**
     * Copies one picked archive into a temporary private file.
     * Persist the read grant first only when this URI must survive a restart.
     */
    fun importDocumentToWorkspace(
        selection: SafPickerSelection,
        displayName: String,
        maxBytes: Long = MAX_SINGLE_DOCUMENT_BYTES,
        cancellationSignal: CancellationSignal? = null,
        onProgress: ((Long) -> Unit)? = null
    ): SafWorkspaceFile {
        requireDocumentUri(selection.uri)
        require((selection.grantFlags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0) {
            "The document picker did not grant read access"
        }
        require(maxBytes in 1..MAX_BACKUP_DOCUMENT_BYTES) {
            "maxBytes must be between 1 byte and 3 GiB"
        }
        val safeName = PortableDocumentName.validateSegment(displayName)
        if (isVirtualDocument(selection.uri)) {
            throw IOException("Virtual documents are not supported: " + safeName)
        }

        cancellationSignal?.throwIfCanceled()
        val workspace = createWorkspace("document")
        val destination = File(workspace, "payload")
        try {
            ensureFreeSpace(workspace, MIN_FREE_SPACE_RESERVE_BYTES)
            cancellationSignal?.throwIfCanceled()
            val input = resolver.openInputStream(selection.uri)
                ?: throw IOException("The document provider did not open an input stream")
            var progressBytes = 0L
            val copied = input.use { source ->
                FileOutputStream(destination).use { output ->
                    BoundedStreamCopier.copy(
                        input = source,
                        output = output,
                        path = safeName,
                        maxFileBytes = maxBytes,
                        remainingTotalBytes = maxBytes,
                        checkCancelled = { cancellationSignal?.throwIfCanceled() },
                        onBytesCopied = { count ->
                            progressBytes += count.toLong()
                            onProgress?.invoke(progressBytes)
                            if (progressBytes > 0 &&
                                progressBytes % STORAGE_CHECK_INTERVAL_BYTES < count
                            ) {
                                ensureFreeSpace(workspace, MIN_FREE_SPACE_RESERVE_BYTES)
                            }
                        }
                    ).also {
                        output.fd.sync()
                    }
                }
            }
            cancellationSignal?.throwIfCanceled()
            return SafWorkspaceFile(destination, safeName, copied)
        } catch (failure: Exception) {
            workspace.deleteRecursively()
            throw failure
        }
    }

    /**
     * Writes a completed backup to a URI returned by ACTION_CREATE_DOCUMENT.
     * This never accepts an arbitrary local path: source files must be inside
     * Nexora's private SAF staging workspace and must be regular non-symlink files.
     */
    fun exportFileToDocument(
        sourceFile: File,
        selection: SafPickerSelection,
        displayName: String,
        maxBytes: Long = MAX_BACKUP_DOCUMENT_BYTES,
        cancellationSignal: CancellationSignal? = null,
        onProgress: ((Long) -> Unit)? = null
    ): SafExportReport {
        requireDocumentUri(selection.uri)
        require((selection.grantFlags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION) != 0) {
            "The document picker did not grant write access"
        }
        require(maxBytes in 1..MAX_BACKUP_DOCUMENT_BYTES) {
            "maxBytes must be between 1 byte and 3 GiB"
        }
        val safeName = PortableDocumentName.validateSegment(displayName)
        ensureRegularSourceFile(sourceFile)
        val expectedSize = sourceFile.length()
        if (expectedSize > maxBytes) {
            throw SafTransferLimitException(safeName, maxBytes)
        }

        try {
            cancellationSignal?.throwIfCanceled()
            val output = resolver.openOutputStream(selection.uri, "w")
                ?: throw IOException("The document provider did not open an output stream")
            var progressBytes = 0L
            val copied = output.use { target ->
                sourceFile.inputStream().use { source ->
                    BoundedStreamCopier.copy(
                        input = source,
                        output = target,
                        path = safeName,
                        maxFileBytes = maxBytes,
                        remainingTotalBytes = maxBytes,
                        checkCancelled = { cancellationSignal?.throwIfCanceled() },
                        onBytesCopied = { count ->
                            progressBytes += count.toLong()
                            onProgress?.invoke(progressBytes)
                        }
                    )
                }.also { target.flush() }
            }
            if (copied != expectedSize || sourceFile.length() != expectedSize) {
                throw IOException("Source file changed during SAF export")
            }
            cancellationSignal?.throwIfCanceled()
            return SafExportReport(selection.uri, safeName, copied)
        } catch (failure: Exception) {
            val deleted = try {
                DocumentsContract.deleteDocument(resolver, selection.uri)
            } catch (_: Exception) {
                false
            }
            if (failure is android.os.OperationCanceledException && deleted) {
                throw failure
            }
            throw SafPartialExportException(selection.uri, deleted, failure)
        }
    }

    /**
     * Removes the empty document created by ACTION_CREATE_DOCUMENT when an
     * operation fails before exportFileToDocument takes ownership of cleanup.
     */
    fun deleteUnstartedExportDocument(selection: SafPickerSelection): Boolean {
        requireDocumentUri(selection.uri)
        require((selection.grantFlags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION) != 0) {
            "The document picker did not grant write access"
        }
        return try {
            DocumentsContract.deleteDocument(resolver, selection.uri)
        } catch (_: Exception) {
            false
        }
    }

    private fun isVirtualDocument(uri: Uri): Boolean {
        val cursor = resolver.query(
            uri,
            arrayOf(DocumentsContract.Document.COLUMN_FLAGS),
            null,
            null,
            null
        ) ?: throw IOException("The document provider could not return document flags")
        return cursor.use { result ->
            val flagsIndex = result.getColumnIndex(DocumentsContract.Document.COLUMN_FLAGS)
            if (flagsIndex < 0 || !result.moveToFirst() || result.isNull(flagsIndex)) {
                throw IOException("The document provider returned incomplete document flags")
            }
            (result.getInt(flagsIndex) and DocumentsContract.Document.FLAG_VIRTUAL_DOCUMENT) != 0
        }
    }

    private fun createWorkspace(prefix: String): File {
        if (!workspaceBase.exists() && !workspaceBase.mkdirs()) {
            throw IOException("Could not create private SAF workspace")
        }
        if (!workspaceBase.isDirectory) {
            throw IOException("Private SAF workspace is not a directory")
        }
        val workspace = File(workspaceBase, prefix + "-" + UUID.randomUUID().toString())
        if (!workspace.mkdir()) {
            throw IOException("Could not allocate a private SAF workspace")
        }
        return workspace
    }

    private fun ensureRegularSourceFile(file: File) {
        val canonicalBase = workspaceBase.canonicalFile
        val absoluteFile = file.absoluteFile
        val canonicalFile = file.canonicalFile
        val basePrefix = canonicalBase.path + File.separator
        if (canonicalFile.path == canonicalBase.path ||
            !canonicalFile.path.startsWith(basePrefix) ||
            canonicalFile.path != absoluteFile.path
        ) {
            throw IOException("SAF export source must be a real file inside Nexora's private workspace")
        }

        val stat = try {
            android.system.Os.lstat(absoluteFile.path)
        } catch (error: Exception) {
            throw IOException("Could not inspect the local export file", error)
        }
        if ((stat.st_mode and android.system.OsConstants.S_IFMT) != android.system.OsConstants.S_IFREG) {
            throw IOException("SAF export source must be a regular, non-symlink file")
        }
        if (!file.isFile) {
            throw IOException("SAF export source is not a file")
        }
    }

    private fun ensureFreeSpace(workspace: File, requiredBytes: Long) {
        val availableBytes = StatFs(workspace.absolutePath).availableBytes
        if (availableBytes < requiredBytes) {
            throw SafInsufficientStorageException(requiredBytes, availableBytes)
        }
    }

    private fun requireDocumentUri(uri: Uri) {
        if (uri.scheme != "content" || !DocumentsContract.isDocumentUri(applicationContext, uri)) {
            throw IllegalArgumentException("A SAF content:// document URI is required")
        }
    }
}
