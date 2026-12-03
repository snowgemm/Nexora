package com.snowgemm.nexora.saf

import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsProvider
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

/**
 * Deterministic local DocumentsProvider used only by connected instrumentation tests.
 * Its manifest entry lives in src/androidTest and is never packaged in release APKs.
 */
class FixtureDocumentsProvider : DocumentsProvider() {
    override fun onCreate(): Boolean = true

    override fun queryRoots(projection: Array<out String>?): Cursor {
        val columns = projectionOrDefault(projection, ROOT_COLUMNS)
        return MatrixCursor(columns).apply {
            addProjectedRow(
                this,
                mapOf(
                    DocumentsContract.Root.COLUMN_ROOT_ID to ROOT_ID,
                    DocumentsContract.Root.COLUMN_FLAGS to (
                        DocumentsContract.Root.FLAG_SUPPORTS_CREATE or
                            DocumentsContract.Root.FLAG_SUPPORTS_IS_CHILD
                        ),
                    DocumentsContract.Root.COLUMN_TITLE to "Nexora SAF Test",
                    DocumentsContract.Root.COLUMN_DOCUMENT_ID to ROOT_ID,
                    DocumentsContract.Root.COLUMN_MIME_TYPES to "*/*",
                    DocumentsContract.Root.COLUMN_AVAILABLE_BYTES to rootDirectory().usableSpace
                )
            )
        }
    }

    override fun queryDocument(
        documentId: String,
        projection: Array<out String>?
    ): Cursor {
        val file = resolveDocument(documentId)
        if (!file.exists()) throw FileNotFoundException("Fixture document does not exist")
        val columns = projectionOrDefault(projection, DOCUMENT_COLUMNS)
        return MatrixCursor(columns).apply {
            addProjectedRow(this, documentValues(documentId, file))
        }
    }

    override fun queryChildDocuments(
        parentDocumentId: String,
        projection: Array<out String>?,
        sortOrder: String?
    ): Cursor {
        val parent = resolveDocument(parentDocumentId)
        if (!parent.isDirectory) throw FileNotFoundException("Parent is not a directory")
        val children = parent.listFiles()
            ?: throw IOException("Could not enumerate fixture directory")
        val columns = projectionOrDefault(projection, DOCUMENT_COLUMNS)
        return MatrixCursor(columns).apply {
            children.sortedBy { it.name }.forEach { child ->
                addProjectedRow(this, documentValues(documentIdFor(child), child))
            }
        }
    }

    override fun queryChildDocuments(
        parentDocumentId: String,
        projection: Array<out String>?,
        queryArgs: Bundle?
    ): Cursor = queryChildDocuments(parentDocumentId, projection, null as String?)

    override fun openDocument(
        documentId: String,
        mode: String,
        signal: CancellationSignal?
    ): ParcelFileDescriptor {
        signal?.throwIfCanceled()
        val file = resolveDocument(documentId)
        if (!file.isFile) throw FileNotFoundException("Fixture document is not a file")
        if (mode.contains('w') && documentId == failedWriteDocumentId) {
            throw FileNotFoundException("Injected fixture write failure")
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(mode))
    }

    override fun createDocument(
        parentDocumentId: String,
        mimeType: String,
        displayName: String
    ): String {
        requireSafeName(displayName)
        val parent = resolveDocument(parentDocumentId)
        if (!parent.isDirectory) throw FileNotFoundException("Destination parent is not a directory")
        val destination = File(parent, displayName)
        if (destination.canonicalFile.parentFile != parent.canonicalFile) {
            throw FileNotFoundException("Destination escaped its parent")
        }
        val created = when (mimeType) {
            DocumentsContract.Document.MIME_TYPE_DIR -> destination.mkdir()
            else -> destination.createNewFile()
        }
        if (!created) throw FileNotFoundException("Fixture document already exists or could not be created")
        return documentIdFor(destination)
    }

    override fun deleteDocument(documentId: String) {
        if (documentId == ROOT_ID) throw FileNotFoundException("The fixture root cannot be deleted")
        val target = resolveDocument(documentId)
        if (!target.exists() || !target.deleteRecursively()) {
            throw FileNotFoundException("Could not delete fixture document")
        }
    }

    override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean {
        if (parentDocumentId == documentId) return false
        if (parentDocumentId == ROOT_ID) return documentId != ROOT_ID
        return documentId.startsWith(parentDocumentId + "/")
    }

    private fun documentValues(documentId: String, file: File): Map<String, Any?> {
        val directory = file.isDirectory
        val flags = if (directory) {
            DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE or
                DocumentsContract.Document.FLAG_SUPPORTS_DELETE
        } else {
            DocumentsContract.Document.FLAG_SUPPORTS_WRITE or
                DocumentsContract.Document.FLAG_SUPPORTS_DELETE
        }
        return mapOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID to documentId,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME to
                if (documentId == ROOT_ID) "Fixture Root" else file.name,
            DocumentsContract.Document.COLUMN_MIME_TYPE to
                if (directory) DocumentsContract.Document.MIME_TYPE_DIR else "application/octet-stream",
            DocumentsContract.Document.COLUMN_SIZE to if (directory) 0L else file.length(),
            DocumentsContract.Document.COLUMN_LAST_MODIFIED to file.lastModified(),
            DocumentsContract.Document.COLUMN_FLAGS to flags
        )
    }

    private fun rootDirectory(): File {
        val providerContext = requireNotNull(context)
        val storageBase = providerContext.externalCacheDir
            ?: providerContext.getExternalFilesDir(null)
            ?: throw IOException("External app-specific storage is unavailable for the provider fixture")
        if (!storageBase.exists() && !storageBase.mkdirs()) {
            throw IOException("Could not create provider fixture storage")
        }
        val root = File(storageBase, ROOT_DIRECTORY_NAME).canonicalFile
        if (!root.exists() && !root.mkdirs()) {
            throw IOException("Could not create the DocumentsProvider fixture root")
        }
        if (!root.isDirectory) throw IOException("Fixture root is not a directory")
        return root
    }

    private fun resolveDocument(documentId: String): File {
        val root = rootDirectory()
        if (documentId == ROOT_ID) return root
        val segments = documentId.split('/')
        if (segments.isEmpty() || segments.any { it.isBlank() || it == "." || it == ".." || File(it).name != it }) {
            throw FileNotFoundException("Invalid fixture document ID")
        }
        val target = segments.fold(root) { parent, segment -> File(parent, segment) }.canonicalFile
        if (!target.path.startsWith(root.path + File.separator)) {
            throw FileNotFoundException("Fixture document escaped the provider root")
        }
        return target
    }

    private fun documentIdFor(file: File): String {
        val root = rootDirectory()
        val target = file.canonicalFile
        if (!target.path.startsWith(root.path + File.separator)) {
            throw FileNotFoundException("Fixture document escaped the provider root")
        }
        return target.relativeTo(root).invariantSeparatorsPath
    }

    private fun requireSafeName(name: String) {
        if (name.isBlank() || name == "." || name == ".." ||
            name.contains('/') || name.contains('\\') || File(name).name != name
        ) {
            throw FileNotFoundException("Invalid fixture document name")
        }
    }

    companion object {
        const val AUTHORITY = "com.snowgemm.nexora.test.saf"
        const val ROOT_ID = "root"
        private const val ROOT_DIRECTORY_NAME = "nexora-documents-provider-fixture"

        @Volatile
        private var failedWriteDocumentId: String? = null

        private val ROOT_COLUMNS = arrayOf(
            DocumentsContract.Root.COLUMN_ROOT_ID,
            DocumentsContract.Root.COLUMN_FLAGS,
            DocumentsContract.Root.COLUMN_TITLE,
            DocumentsContract.Root.COLUMN_DOCUMENT_ID,
            DocumentsContract.Root.COLUMN_MIME_TYPES,
            DocumentsContract.Root.COLUMN_AVAILABLE_BYTES
        )

        private val DOCUMENT_COLUMNS = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            DocumentsContract.Document.COLUMN_FLAGS
        )

        fun reset(context: Context): File {
            failedWriteDocumentId = null
            val storageBase = context.externalCacheDir
                ?: context.getExternalFilesDir(null)
                ?: throw IOException("External app-specific storage is unavailable for the provider fixture")
            if (!storageBase.exists() && !storageBase.mkdirs()) {
                throw IOException("Could not create provider fixture storage")
            }
            val root = File(storageBase, ROOT_DIRECTORY_NAME)
            if (root.exists() && !root.deleteRecursively()) {
                throw IOException("Could not clear the DocumentsProvider fixture")
            }
            if (!root.mkdirs() && !root.isDirectory) {
                throw IOException("Could not reset the DocumentsProvider fixture")
            }
            return root
        }

        fun grantTree(
            providerContext: Context,
            targetContext: Context,
            modeFlags: Int
        ): Uri {
            require(
                modeFlags == Intent.FLAG_GRANT_READ_URI_PERMISSION ||
                    modeFlags == Intent.FLAG_GRANT_WRITE_URI_PERMISSION ||
                    modeFlags == (
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or
                            Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                        )
            )
            val treeUri = DocumentsContract.buildTreeDocumentUri(AUTHORITY, ROOT_ID)
            providerContext.grantUriPermission(
                targetContext.packageName,
                treeUri,
                modeFlags or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
            )
            targetContext.contentResolver.takePersistableUriPermission(treeUri, modeFlags)
            return treeUri
        }

        fun injectWriteFailure(documentId: String?) {
            failedWriteDocumentId = documentId
        }

        fun projectionOrDefault(
            projection: Array<out String>?,
            defaults: Array<String>
        ): Array<String> = projection?.map { it }?.toTypedArray() ?: defaults

        private fun addProjectedRow(cursor: MatrixCursor, values: Map<String, Any?>) {
            cursor.addRow(cursor.columnNames.map { column -> values[column] }.toTypedArray())
        }
    }
}
