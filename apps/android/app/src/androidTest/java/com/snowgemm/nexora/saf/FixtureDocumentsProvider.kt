package com.snowgemm.nexora.saf

import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.DocumentsProvider
import java.io.FileNotFoundException
import java.io.IOException
import java.util.LinkedHashMap
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * In-memory DocumentsProvider used only by connected instrumentation tests.
 * It deliberately does not depend on app-private or shared-storage directories.
 */
class FixtureDocumentsProvider : DocumentsProvider() {
    private data class Node(
        val id: String,
        val parentId: String?,
        val name: String,
        val mimeType: String,
        var content: ByteArray = byteArrayOf()
    ) {
        val isDirectory: Boolean
            get() = mimeType == DocumentsContract.Document.MIME_TYPE_DIR
    }

    private val lock = Any()
    private val nodes = LinkedHashMap<String, Node>()
    private val pendingWrites = ConcurrentHashMap<String, CountDownLatch>()
    private val writeFailures = ConcurrentHashMap<String, Throwable>()

    override fun onCreate(): Boolean = true

    override fun queryRoots(projection: Array<out String>?): Cursor {
        val roots = synchronized(lock) {
            nodes.values.filter { it.parentId == null }
        }
        val columns = projectionOrDefault(projection, ROOT_COLUMNS)
        return MatrixCursor(columns).apply {
            roots.forEach { root ->
                addProjectedRow(
                    this,
                    mapOf(
                        DocumentsContract.Root.COLUMN_ROOT_ID to root.id,
                        DocumentsContract.Root.COLUMN_FLAGS to (
                            DocumentsContract.Root.FLAG_SUPPORTS_CREATE or
                                DocumentsContract.Root.FLAG_SUPPORTS_IS_CHILD
                            ),
                        DocumentsContract.Root.COLUMN_TITLE to "Nexora SAF Test",
                        DocumentsContract.Root.COLUMN_DOCUMENT_ID to root.id,
                        DocumentsContract.Root.COLUMN_MIME_TYPES to "*/*",
                        DocumentsContract.Root.COLUMN_AVAILABLE_BYTES to AVAILABLE_BYTES
                    )
                )
            }
        }
    }

    override fun queryDocument(
        documentId: String,
        projection: Array<out String>?
    ): Cursor {
        val node = requireNode(documentId)
        val columns = projectionOrDefault(projection, DOCUMENT_COLUMNS)
        return MatrixCursor(columns).apply {
            addProjectedRow(this, documentValues(node))
        }
    }

    override fun queryChildDocuments(
        parentDocumentId: String,
        projection: Array<out String>?,
        sortOrder: String?
    ): Cursor {
        val parent = requireNode(parentDocumentId)
        if (!parent.isDirectory) throw FileNotFoundException("Parent is not a directory")
        val children = synchronized(lock) {
            nodes.values.filter { it.parentId == parentDocumentId }.sortedBy { it.name }
        }
        val columns = projectionOrDefault(projection, DOCUMENT_COLUMNS)
        return MatrixCursor(columns).apply {
            children.forEach { child -> addProjectedRow(this, documentValues(child)) }
        }
    }

    override fun queryChildDocuments(
        parentDocumentId: String,
        projection: Array<out String>?,
        queryArgs: android.os.Bundle?
    ): Cursor = queryChildDocuments(parentDocumentId, projection, null as String?)

    override fun openDocument(
        documentId: String,
        mode: String,
        signal: CancellationSignal?
    ): ParcelFileDescriptor {
        signal?.throwIfCanceled()
        val node = requireNode(documentId)
        if (node.isDirectory) throw FileNotFoundException("Fixture document is a directory")

        if (mode.contains('w')) {
            if (documentId.split('/').any { it.startsWith(FAILED_WRITE_DIRECTORY_PREFIX) }) {
                throw FileNotFoundException("Injected fixture write failure")
            }
            return openForWrite(node)
        }
        awaitPendingWrite(documentId)
        val snapshot = synchronized(lock) {
            requireNodeLocked(documentId).content.copyOf()
        }
        return openForRead(snapshot)
    }

    override fun createDocument(
        parentDocumentId: String,
        mimeType: String,
        displayName: String
    ): String {
        requireSafeName(displayName)
        val parent = requireNode(parentDocumentId)
        if (!parent.isDirectory) throw FileNotFoundException("Destination parent is not a directory")

        return synchronized(lock) {
            val id = "${parentDocumentId}/${displayName}"
            if (nodes.containsKey(id)) {
                throw FileNotFoundException("Fixture document already exists")
            }
            nodes[id] = Node(
                id = id,
                parentId = parentDocumentId,
                name = displayName,
                mimeType = if (mimeType == DocumentsContract.Document.MIME_TYPE_DIR) {
                    DocumentsContract.Document.MIME_TYPE_DIR
                } else {
                    "application/octet-stream"
                }
            )
            id
        }
    }

    override fun deleteDocument(documentId: String) {
        synchronized(lock) {
            val node = requireNodeLocked(documentId)
            if (node.parentId == null) {
                throw FileNotFoundException("The fixture root cannot be deleted")
            }
            nodes.keys
                .filter { it == documentId || it.startsWith(documentId + "/") }
                .forEach(nodes::remove)
        }
    }

    override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean =
        parentDocumentId != documentId && documentId.startsWith(parentDocumentId + "/")

    private fun openForWrite(node: Node): ParcelFileDescriptor {
        val pipe = ParcelFileDescriptor.createPipe()
        val latch = CountDownLatch(1)
        pendingWrites[node.id] = latch
        Thread(
            {
                try {
                    val bytes = ParcelFileDescriptor.AutoCloseInputStream(pipe[0]).use {
                        it.readBytes()
                    }
                    synchronized(lock) {
                        nodes[node.id]?.content = bytes
                    }
                } catch (failure: Throwable) {
                    writeFailures[node.id] = failure
                } finally {
                    pendingWrites.remove(node.id, latch)
                    latch.countDown()
                }
            },
            "nexora-saf-fixture-write"
        ).apply {
            isDaemon = true
            start()
        }
        return pipe[1]
    }

    private fun openForRead(content: ByteArray): ParcelFileDescriptor {
        val pipe = ParcelFileDescriptor.createPipe()
        Thread(
            {
                ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).use { output ->
                    output.write(content)
                    output.flush()
                }
            },
            "nexora-saf-fixture-read"
        ).apply {
            isDaemon = true
            start()
        }
        return pipe[0]
    }

    private fun awaitPendingWrite(documentId: String) {
        val latch = pendingWrites[documentId] ?: return
        if (!latch.await(10, TimeUnit.SECONDS)) {
            throw IOException("Timed out waiting for the fixture document write to finish")
        }
        writeFailures.remove(documentId)?.let { failure ->
            throw IOException("Fixture document write failed", failure)
        }
    }

    private fun requireNode(documentId: String): Node = synchronized(lock) {
        requireNodeLocked(documentId)
    }

    private fun requireNodeLocked(documentId: String): Node {
        val rootId = documentId.substringBefore('/')
        ensureRootLocked(rootId)
        return nodes[documentId] ?: throw FileNotFoundException("Fixture document does not exist")
    }

    private fun ensureRootLocked(rootId: String) {
        if (!rootId.startsWith(ROOT_ID_PREFIX)) {
            throw FileNotFoundException("Invalid fixture root ID")
        }
        if (nodes.containsKey(rootId)) return

        nodes[rootId] = Node(
            id = rootId,
            parentId = null,
            name = "Fixture Root",
            mimeType = DocumentsContract.Document.MIME_TYPE_DIR
        )
        addDirectory(rootId, "minecraftWorlds")
        addDirectory("${rootId}/minecraftWorlds", "World One")
        addDirectory("${rootId}/minecraftWorlds/World One", "db")
        addDirectory("${rootId}/minecraftWorlds/World One", "empty-folder")
        addFile("${rootId}/minecraftWorlds/World One", "level.dat", "level-data".toByteArray())
        addFile("${rootId}/minecraftWorlds/World One/db", "000001.ldb", byteArrayOf(1, 2, 3, 4))
    }

    private fun addDirectory(parentId: String, name: String) {
        val id = "${parentId}/${name}"
        nodes[id] = Node(
            id = id,
            parentId = parentId,
            name = name,
            mimeType = DocumentsContract.Document.MIME_TYPE_DIR
        )
    }

    private fun addFile(parentId: String, name: String, content: ByteArray) {
        val id = "${parentId}/${name}"
        nodes[id] = Node(
            id = id,
            parentId = parentId,
            name = name,
            mimeType = "application/octet-stream",
            content = content
        )
    }

    private fun documentValues(node: Node): Map<String, Any?> = mapOf(
        DocumentsContract.Document.COLUMN_DOCUMENT_ID to node.id,
        DocumentsContract.Document.COLUMN_DISPLAY_NAME to node.name,
        DocumentsContract.Document.COLUMN_MIME_TYPE to node.mimeType,
        DocumentsContract.Document.COLUMN_SIZE to if (node.isDirectory) 0L else node.content.size.toLong(),
        DocumentsContract.Document.COLUMN_LAST_MODIFIED to 0L,
        DocumentsContract.Document.COLUMN_FLAGS to if (node.isDirectory) {
            DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE or
                DocumentsContract.Document.FLAG_SUPPORTS_DELETE
        } else {
            DocumentsContract.Document.FLAG_SUPPORTS_WRITE or
                DocumentsContract.Document.FLAG_SUPPORTS_DELETE
        }
    )

    private fun requireSafeName(name: String) {
        if (name.isBlank() || name == "." || name == ".." ||
            name.contains('/') || name.contains('\\')
        ) {
            throw FileNotFoundException("Invalid fixture document name")
        }
    }

    companion object {
        const val AUTHORITY = "com.snowgemm.nexora.test.saf.fixture"
        private const val ROOT_ID_PREFIX = "root-"
        private const val FAILED_WRITE_DIRECTORY_PREFIX = "Nexora Failed-"
        private const val AVAILABLE_BYTES = 128L * 1024 * 1024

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
            val rootId = ROOT_ID_PREFIX + UUID.randomUUID().toString()
            val treeUri = DocumentsContract.buildTreeDocumentUri(AUTHORITY, rootId)
            // UriGrantsManagerService only lets the *provider-owning* package grant access to
            // a MANAGE_DOCUMENTS-protected provider. A Context from the instrumented target
            // process carries the target's UID, so its grantUriPermission call is rejected
            // ("UID ... does not have permission to content://..."). Issue the grant from a
            // component that runs in the test APK's own process — the same pattern
            // SafDocumentGatewayInstrumentedTest uses for the cleanup authority — then wait
            // until the grant lands before persisting it on the target side.
            val grantFlags = modeFlags or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
            providerContext.startActivity(
                Intent(providerContext, SafUriGrantActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    putExtra(SafUriGrantActivity.EXTRA_TARGET_PACKAGE, targetContext.packageName)
                    putExtra(SafUriGrantActivity.EXTRA_DOCUMENT_URI, treeUri.toString())
                    putExtra(SafUriGrantActivity.EXTRA_GRANT_FLAGS, grantFlags)
                }
            )
            val pid = Process.myPid()
            val uid = Process.myUid()
            val deadline = SystemClock.elapsedRealtime() + 5_000L
            while (
                targetContext.checkUriPermission(treeUri, pid, uid, modeFlags) !=
                    android.content.pm.PackageManager.PERMISSION_GRANTED
            ) {
                if (SystemClock.elapsedRealtime() >= deadline) {
                    throw IllegalStateException("fixture tree grant did not complete for $treeUri")
                }
                Thread.sleep(50)
            }
            targetContext.contentResolver.takePersistableUriPermission(treeUri, modeFlags)
            return treeUri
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
