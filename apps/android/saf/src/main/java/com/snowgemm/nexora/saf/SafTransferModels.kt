package com.snowgemm.nexora.saf

import android.net.Uri
import java.io.Closeable
import java.io.File
import java.io.IOException

data class SafDocument(
    val uri: Uri,
    val documentId: String,
    val displayName: String,
    val mimeType: String,
    val sizeBytes: Long?,
    val flags: Int
) {
    val isDirectory: Boolean
        get() = mimeType == android.provider.DocumentsContract.Document.MIME_TYPE_DIR

    val isVirtualDocument: Boolean
        get() = (flags and android.provider.DocumentsContract.Document.FLAG_VIRTUAL_DOCUMENT) != 0
}

data class SafImportLimits(
    val maxEntries: Int = 50_000,
    val maxFiles: Int = 50_000,
    val maxFileBytes: Long = 1024L * 1024 * 1024,
    val maxTotalBytes: Long = 3L * 1024 * 1024 * 1024,
    val maxDepth: Int = 128,
    val minFreeSpaceBytes: Long = 64L * 1024 * 1024
) {
    fun validate() {
        require(maxEntries in 1..50_000) { "maxEntries must be between 1 and 50,000" }
        require(maxFiles in 1..maxEntries) { "maxFiles must be between 1 and maxEntries" }
        require(maxFileBytes in 1..(1024L * 1024 * 1024)) {
            "maxFileBytes exceeds the supported 1 GiB limit"
        }
        require(maxTotalBytes in 1..(3L * 1024 * 1024 * 1024)) {
            "maxTotalBytes exceeds the supported 3 GiB limit"
        }
        require(maxDepth in 1..128) { "maxDepth must be between 1 and 128" }
        require(minFreeSpaceBytes in 0..(1024L * 1024 * 1024)) {
            "minFreeSpaceBytes must be between 0 and 1 GiB"
        }
    }
}

data class SafTransferProgress(
    val filesCompleted: Int,
    val totalBytesCopied: Long,
    val currentRelativePath: String
)

data class SafImportReport(
    val fileCount: Int,
    val totalBytes: Long
)

data class SafExportReport(
    val documentUri: Uri,
    val displayName: String,
    val bytesWritten: Long
)

/** Private temporary directory. Close it when the Rust operation using it has finished. */
class SafWorkspaceSnapshot internal constructor(
    val directory: File,
    val report: SafImportReport
) : Closeable {
    override fun close() {
        directory.deleteRecursively()
    }
}

/** Private temporary file copied from one SAF document. */
class SafWorkspaceFile internal constructor(
    val file: File,
    val displayName: String,
    val bytesCopied: Long
) : Closeable {
    override fun close() {
        file.parentFile?.deleteRecursively()
    }
}

class SafTransferLimitException(
    val path: String,
    val limitBytes: Long
) : IOException("SAF document '$path' exceeded the $limitBytes-byte transfer limit")

class SafTransferEntryLimitException(
    val path: String,
    val maxEntries: Int
) : IOException("SAF entry '$path' exceeded the $maxEntries-entry limit")

class SafInsufficientStorageException(
    val requiredBytes: Long,
    val availableBytes: Long
) : IOException(
    "Not enough free storage: need at least $requiredBytes bytes, have $availableBytes bytes"
)

class SafPartialExportException(
    val documentUri: Uri,
    val partialDocumentDeleted: Boolean,
    cause: Exception
) : IOException(
    if (partialDocumentDeleted) {
        "SAF export failed; the incomplete destination document was deleted"
    } else {
        "SAF export failed; an incomplete destination document may remain"
    },
    cause
)

data class SafTreeExportReport(
    val documentUri: Uri,
    val displayName: String,
    val fileCount: Int,
    val totalBytesWritten: Long
)

class SafPartialTreeExportException(
    val documentUri: Uri?,
    val displayName: String,
    val cleanupComplete: Boolean,
    val remainingDocuments: Int,
    cause: Exception
) : IOException(
    if (cleanupComplete) {
        "SAF restore failed; all documents created by the operation were removed"
    } else {
        "SAF restore failed; $remainingDocuments incomplete document(s) may remain under '$displayName'"
    },
    cause
)
