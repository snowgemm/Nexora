package com.snowgemm.nexora.saf

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.OperationCanceledException
import android.os.SystemClock
import android.provider.DocumentsContract
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.fail
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SafTreeGatewayDocumentsProviderTest {
    private companion object {
        const val PROOF_CONTENT = "nexora-persisted-grant-proof"
        const val PROCESS_DEATH_MARKER = "process-death-proof.marker"
    }

    private val instrumentation
        get() = InstrumentationRegistry.getInstrumentation()

    /** Context of the DocumentsProvider APK. */
    private val providerContext: Context
        get() = instrumentation.context

    /** The launcher app that consumes the persisted URI grant. */
    private val context: Context
        get() = instrumentation.targetContext

    @Test
    fun importsNestedDocumentsAndPreservesEmptyDirectories() {
        withTreeGrant(Intent.FLAG_GRANT_READ_URI_PERMISSION) { grant ->
            val gateway = SafTreeGateway(context, grant)
            val rootChildren = gateway.listChildren()
            val worldsFolder = rootChildren.single { it.displayName == "minecraftWorlds" }
            val worlds = gateway.listChildren(worldsFolder.uri)
            assertEquals(listOf("World One"), worlds.map { it.displayName })

            val progress = mutableListOf<SafTransferProgress>()
            gateway.importTreeToWorkspace(
                limits = SafImportLimits(minFreeSpaceBytes = 0),
                onProgress = { progress.add(it) }
            ).use { snapshot ->
                assertEquals(2, snapshot.report.fileCount)
                assertEquals(14L, snapshot.report.totalBytes)
                assertEquals(
                    "level-data",
                    File(snapshot.directory, "minecraftWorlds/World One/level.dat").readText()
                )
                assertTrue(
                    File(snapshot.directory, "minecraftWorlds/World One/db/000001.ldb").isFile
                )
                assertTrue(
                    File(snapshot.directory, "minecraftWorlds/World One/empty-folder").isDirectory
                )
                assertTrue(progress.isNotEmpty())
                assertTrue(progress.last().totalBytesCopied >= snapshot.report.totalBytes)
            }
        }
    }

    @Test
    fun exportsWorkspaceIntoNewProviderDirectoryAndReadsItBack() {
        withTreeGrant(
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        ) { grant ->
            val workspace = newWorkspace("provider-export-fixture")
            val destinationName = "Nexora Backup-${UUID.randomUUID()}"
            File(workspace, "world/db").apply { mkdirs() }
            File(workspace, "world/empty").mkdirs()
            File(workspace, "world/level.dat").writeText("exported-level")
            File(workspace, "world/db/000001.ldb").writeBytes(byteArrayOf(9, 8, 7))
            try {
                val gateway = SafTreeGateway(context, grant)
                val report = gateway.exportWorkspaceToNewChild(
                    sourceDirectory = workspace,
                    displayName = destinationName,
                    limits = SafImportLimits(minFreeSpaceBytes = 0)
                )
                assertEquals(destinationName, report.displayName)
                assertEquals(2, report.fileCount)
                assertEquals(17L, report.totalBytesWritten)
                assertEquals(
                    destinationName,
                    DocumentsContract.getDocumentId(report.documentUri).substringAfterLast('/')
                )

                val backup = gateway.listChildren().single { it.displayName == destinationName }
                val world = gateway.listChildren(backup.uri).single { it.displayName == "world" }
                val children = gateway.listChildren(world.uri)
                assertTrue(children.any { it.isDirectory && it.displayName == "empty" })
                val level = children.single { it.displayName == "level.dat" }
                val content = context.contentResolver.openInputStream(level.uri)
                    ?.bufferedReader()
                    ?.use { it.readText() }
                assertEquals("exported-level", content)

                val db = gateway.listChildren(children.single { it.displayName == "db" }.uri)
                    .single { it.displayName == "000001.ldb" }
                val dbBytes = context.contentResolver.openInputStream(db.uri)
                    ?.use { it.readBytes() }
                assertTrue(dbBytes.contentEquals(byteArrayOf(9, 8, 7)))
            } finally {
                workspace.deleteRecursively()
            }
        }
    }

    @Test
    fun removesEveryCreatedDocumentAfterProviderWriteFailure() {
        withTreeGrant(
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        ) { grant ->
            val workspace = newWorkspace("provider-failure-fixture")
            val destinationName = "Nexora Failed-${UUID.randomUUID()}"
            File(workspace, "world").mkdirs()
            File(workspace, "world/level.dat").writeText("partial-write")
            try {
                val gateway = SafTreeGateway(context, grant)
                val failure = runCatching {
                    gateway.exportWorkspaceToNewChild(
                        sourceDirectory = workspace,
                        displayName = destinationName,
                        limits = SafImportLimits(minFreeSpaceBytes = 0)
                    )
                }.exceptionOrNull()
                val partial = failure as? SafPartialTreeExportException
                assertTrue("Expected a structured partial-export failure, got " + failure, partial != null)
                assertTrue(partial!!.cleanupComplete)
                assertEquals(0, partial.remainingDocuments)
                assertFalse(gateway.listChildren().any { it.displayName == destinationName })
            } finally {
                workspace.deleteRecursively()
            }
        }
    }

    @Test
    fun rejectsARevokedPersistedTreeGrantBeforeQueryingProvider() {
        val uri = FixtureDocumentsProvider.grantTree(
            providerContext,
            context,
            Intent.FLAG_GRANT_READ_URI_PERMISSION
        )
        val grant = SafPersistedGrant(
            uriString = uri.toString(),
            modeFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION,
            isTree = true
        )
        val gateway = SafTreeGateway(context, grant)
        try {
            grant.release(context.contentResolver)
            val failure = runCatching { gateway.listChildren() }.exceptionOrNull()
            assertTrue(failure is IOException)
            assertTrue(failure?.message.orEmpty().contains("permission"))
        } finally {
            providerContext.revokeUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    @Test
    fun observesCancellationBeforeStartingTreeImport() {
        withTreeGrant(Intent.FLAG_GRANT_READ_URI_PERMISSION) { grant ->
            val workspaceBase = File(context.cacheDir, "nexora-saf")
            val before = workspaceBase.listFiles().orEmpty().map { it.name }.toSet()
            val signal = android.os.CancellationSignal().apply { cancel() }
            val failure = runCatching {
                SafTreeGateway(context, grant).importTreeToWorkspace(
                    limits = SafImportLimits(minFreeSpaceBytes = 0),
                    cancellationSignal = signal
                )
            }.exceptionOrNull()
            assertTrue(failure is OperationCanceledException)
            val after = workspaceBase.listFiles().orEmpty().map { it.name }.toSet()
            assertEquals(before, after)
        }
    }

    @Test
    fun movingADocumentInvalidatesTheOldUriWhileTheTreeKeepsWorking() {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.N) return
        withTreeGrant(
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        ) { grant ->
            val resolver = context.contentResolver
            val treeUri = Uri.parse(grant.uriString)
            val rootDocumentUri = DocumentsContract.buildDocumentUriUsingTree(
                treeUri, DocumentsContract.getTreeDocumentId(treeUri)
            )
            val fileUri = DocumentsContract.buildDocumentUriUsingTree(
                treeUri,
                DocumentsContract.getDocumentId(
                    requireNotNull(
                        DocumentsContract.createDocument(
                            resolver, rootDocumentUri, "text/plain", "move-me.txt"
                        )
                    )
                )
            )
            val targetUri = DocumentsContract.buildDocumentUriUsingTree(
                treeUri,
                DocumentsContract.getDocumentId(
                    requireNotNull(
                        DocumentsContract.createDocument(
                            resolver,
                            rootDocumentUri,
                            DocumentsContract.Document.MIME_TYPE_DIR,
                            "archive"
                        )
                    )
                )
            )
            resolver.openOutputStream(fileUri, "w")!!.use { it.write("payload".toByteArray()) }
            assertEquals(
                "payload",
                resolver.openInputStream(fileUri)!!.use { it.readBytes().decodeToString() }
            )

            val movedId = DocumentsContract.moveDocument(resolver, fileUri, rootDocumentUri, targetUri)
            if (movedId == null) {
                val events = runCatching {
                    context.contentResolver.call(
                        FixtureDocumentsProvider.AUTHORITY, "dump-events", null, null
                    )?.getString("events")
                }.getOrNull()
                fail("moveDocument returned null; fixture events: $events")
            }

            // The pre-move document URI must stop resolving.
            val stale = runCatching {
                resolver.query(
                    fileUri, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID), null, null, null
                )?.use { it.count }
            }.getOrNull()
            assertTrue("The pre-move URI must stop resolving.", stale == null || stale == 0)

            // The moved document is reachable (with its content) under the new parent.
            val gateway = SafTreeGateway(context, grant)
            val top = gateway.listChildren()
            val archive = top.single { it.displayName == "archive" }
            val moved = gateway.listChildren(archive.uri)
                .single { it.displayName == "move-me.txt" }
            val content = resolver.openInputStream(moved.uri)
                ?.use { it.readBytes().decodeToString() }
            assertEquals("payload", content)
        }
    }

    @Test
    fun recordsTreeGrantForProcessDeathProof() {
        // Phase A (runs in the full suite): create a tree, persist a grant, drop a
        // proof file and a marker. The grant and marker are deliberately NOT
        // released here; the CI force-stops the app between this phase and phase B
        // so the next assertion observes a genuinely dead provider process.
        val modeFlags =
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        val uri = FixtureDocumentsProvider.grantTree(providerContext, context, modeFlags)
        val grant = SafPersistedGrant(uriString = uri.toString(), modeFlags = modeFlags, isTree = true)
        assertTrue(
            "The persisted grant must be visible before the process death proof.",
            grant.hasPersistedAccess(context.contentResolver, requireRead = true, requireWrite = true)
        )

        val gateway = SafTreeGateway(context, grant)
        val root = DocumentsContract.buildDocumentUriUsingTree(
            uri, DocumentsContract.getTreeDocumentId(uri)
        )
        val created = requireNotNull(
            DocumentsContract.createDocument(
                context.contentResolver, root, "text/plain", "proof.txt"
            )
        ) { "Fixture must create the proof document." }
        val proofId = DocumentsContract.getDocumentId(created)
        val proofUri = DocumentsContract.buildDocumentUriUsingTree(uri, proofId)
        context.contentResolver.openOutputStream(proofUri, "wt")!!.use { out ->
            out.write(PROOF_CONTENT.toByteArray())
        }

        val marker = File(context.filesDir, PROCESS_DEATH_MARKER)
        marker.writeText(
            listOf(
                uri.toString(),
                proofId,
                PROOF_CONTENT,
                android.os.Process.myPid().toString()
            ).joinToString("\n")
        )

        val readBack = context.contentResolver.openInputStream(proofUri)!!
            .use { it.readBytes().decodeToString() }
        assertEquals("The proof document must be readable through the grant.", PROOF_CONTENT, readBack)
    }

    @Test
    fun readsTreeGrantAfterFullProcessDeath() {
        // Phase B (CI runs this alone after force-stopping the app): the marker was
        // written by phase A in a previous process, so any assertion here proves the
        // grant survived a full process death of both the app and the provider.
        val marker = File(context.filesDir, PROCESS_DEATH_MARKER)
        org.junit.Assume.assumeTrue(
            "Phase A marker is missing; nothing to prove yet.",
            marker.isFile
        )
        val lines = marker.readText().split('\n')
        require(lines.size >= 4) { "Malformed phase A marker: $marker" }
        val uri = Uri.parse(lines[0])
        val proofId = lines[1]
        val proofContent = lines[2]
        val pidAtCreation = lines[3]
        org.junit.Assume.assumeTrue(
            "No process death happened yet in this run (marker pid=$pidAtCreation).",
            pidAtCreation != android.os.Process.myPid().toString()
        )

        val modeFlags =
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        val grant = SafPersistedGrant(uriString = uri.toString(), modeFlags = modeFlags, isTree = true)
        grant.requirePersistedAccess(context.contentResolver, requireRead = true, requireWrite = true)

        val gateway = SafTreeGateway(context, grant)
        assertTrue(
            "The persisted grant still grants tree access after full process death.",
            gateway.listChildren().isNotEmpty()
        )
        val proofUri = DocumentsContract.buildDocumentUriUsingTree(uri, proofId)
        val readBack = context.contentResolver.openInputStream(proofUri)!!
            .use { it.readBytes().decodeToString() }
        assertEquals(
            "The proof document content survives provider process death.",
            proofContent,
            readBack
        )

        runCatching { grant.release(context.contentResolver) }
        runCatching { providerContext.revokeUriPermission(uri, modeFlags) }
        marker.delete()
    }

    @Test
    fun storesPartialContentAfterATruncatedWriteAndRecoversOnFullRewrite() {
        withTreeGrant(
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        ) { grant ->
            val resolver = context.contentResolver
            val treeUri = Uri.parse(grant.uriString)
            val rootDocumentUri = DocumentsContract.buildDocumentUriUsingTree(
                treeUri, DocumentsContract.getTreeDocumentId(treeUri)
            )
            val fileUri = DocumentsContract.buildDocumentUriUsingTree(
                treeUri,
                DocumentsContract.getDocumentId(
                    requireNotNull(
                        DocumentsContract.createDocument(
                            resolver, rootDocumentUri, "text/plain", "partial.txt"
                        )
                    )
                )
            )
            val full = "nexora-partial-write-payload-0123456789"
            val half = full.substring(0, full.length / 2)

            // A writer that stops early must leave the bytes it did write readable.
            resolver.openOutputStream(fileUri, "w")!!.use { it.write(half.toByteArray()) }
            assertEquals(
                half,
                resolver.openInputStream(fileUri)!!.use { it.readBytes().decodeToString() }
            )

            // A complete rewrite replaces the partial content.
            resolver.openOutputStream(fileUri, "w")!!.use { it.write(full.toByteArray()) }
            assertEquals(
                full,
                resolver.openInputStream(fileUri)!!.use { it.readBytes().decodeToString() }
            )
            DocumentsContract.deleteDocument(resolver, fileUri)
        }
    }

    private fun newWorkspace(name: String): File =
        File(context.cacheDir, "nexora-saf/$name").apply {
            deleteRecursively()
            if (!mkdirs()) throw IOException("Could not create SAF test workspace")
        }

    private inline fun withTreeGrant(
        modeFlags: Int,
        block: (SafPersistedGrant) -> Unit
    ) {
        val uri = FixtureDocumentsProvider.grantTree(providerContext, context, modeFlags)
        val grant = SafPersistedGrant(
            uriString = uri.toString(),
            modeFlags = modeFlags,
            isTree = true
        )
        try {
            assertTrue(
                grant.hasPersistedAccess(
                    context.contentResolver,
                    requireRead = (modeFlags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0,
                    requireWrite = (modeFlags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION) != 0
                )
            )
            block(grant)
        } finally {
            grant.release(context.contentResolver)
            providerContext.revokeUriPermission(uri, modeFlags)
        }
    }
}
