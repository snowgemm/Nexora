package com.snowgemm.nexora.saf;

import android.database.Cursor;
import android.database.MatrixCursor;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsProvider;

import java.io.FileNotFoundException;

/**
 * Minimal exported test provider for exercising ContentResolver document cleanup.
 *
 * <p>Deliberately written in Java: this provider runs in the test package's own
 * process, whose classpath is only the test APK — AGP does not package
 * kotlin-stdlib there, so Kotlin runtime calls would crash with
 * NoClassDefFoundError.
 */
public class SafCleanupTestProvider extends DocumentsProvider {
    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Cursor queryRoots(String[] projection) {
        return new MatrixCursor(projection);
    }

    @Override
    public Cursor queryDocument(String documentId, String[] projection) {
        return new MatrixCursor(projection);
    }

    @Override
    public Cursor queryChildDocuments(String parentDocumentId, String[] projection, String sortOrder) {
        return new MatrixCursor(projection);
    }

    @Override
    public ParcelFileDescriptor openDocument(String documentId, String mode, CancellationSignal signal)
            throws FileNotFoundException {
        throw new FileNotFoundException("Test provider does not expose file data");
    }

    // The test observes the framework dispatch and its URI-grant revocation.
    @Override
    public void deleteDocument(String documentId) throws FileNotFoundException {
        if (documentId == null || documentId.trim().isEmpty()) {
            throw new FileNotFoundException("Missing test document ID");
        }
        revokeDocumentPermission(documentId);
    }
}
