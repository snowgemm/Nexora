package com.snowgemm.nexora.saf

import android.database.Cursor
import android.database.MatrixCursor
import android.content.Context
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsProvider
import java.io.FileNotFoundException
import java.util.UUID

/** Minimal exported test provider for exercising ContentResolver document cleanup. */
class SafCleanupTestProvider : DocumentsProvider() {
    override fun onCreate(): Boolean = true

    override fun queryRoots(projection: Array<out String>): Cursor = MatrixCursor(projection)

    override fun queryDocument(documentId: String, projection: Array<out String>): Cursor =
        MatrixCursor(projection)

    override fun queryChildDocuments(
        parentDocumentId: String,
        projection: Array<out String>,
        sortOrder: String?
    ): Cursor = MatrixCursor(projection)

    override fun openDocument(
        documentId: String,
        mode: String,
        signal: CancellationSignal?
    ): ParcelFileDescriptor = throw FileNotFoundException("Test provider does not expose file data")

    override fun deleteDocument(documentId: String) {
        if (!requireNotNull(context).deleteFile(documentFileName(documentId))) {
            throw FileNotFoundException("Test document does not exist")
        }
    }

    companion object {
        fun addDocument(context: Context, documentId: String) {
            context.openFileOutput(documentFileName(documentId), Context.MODE_PRIVATE).use { }
        }

        fun containsDocument(context: Context, documentId: String): Boolean =
            context.getFileStreamPath(documentFileName(documentId)).isFile

        private fun documentFileName(documentId: String) =
            "saf-test-${canonicalDocumentId(documentId)}.doc"

        private fun canonicalDocumentId(documentId: String): String = try {
            UUID.fromString(documentId).toString()
        } catch (_: IllegalArgumentException) {
            throw FileNotFoundException("Invalid test document ID")
        }
    }
}
