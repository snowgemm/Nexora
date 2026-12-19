package com.snowgemm.nexora.saf

import android.database.Cursor
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsProvider
import java.io.FileNotFoundException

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

    // The test observes the framework dispatch and its URI-grant revocation.
    override fun deleteDocument(documentId: String) {
        if (documentId.isBlank()) throw FileNotFoundException("Missing test document ID")
        revokeDocumentPermission(documentId)
    }
}
