package com.snowgemm.nexora.saf

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Temporary diagnostic test: forces a failure whose message carries each
 * stage of the fixture-provider query path, so CI annotations show exactly
 * where resolution or querying breaks. Delete once the import test is green.
 */
@RunWith(AndroidJUnit4::class)
class FixtureQueryProbeTest {
    private val instrumentation
        get() = InstrumentationRegistry.getInstrumentation()

    private val providerContext: Context
        get() = instrumentation.context

    private val context: Context
        get() = instrumentation.targetContext

    @Test
    fun probeFixtureQueryStages() {
        val steps = mutableListOf<String>()
        steps += "targetPkg=${context.packageName}"
        steps += "providerPkg=${providerContext.packageName}"

        val treeUri = FixtureDocumentsProvider.grantTree(
            providerContext,
            context,
            Intent.FLAG_GRANT_READ_URI_PERMISSION
        )
        val authority = FixtureDocumentsProvider.AUTHORITY
        steps += "authority=$authority"
        steps += "targetResolve=" + resolve(context, authority)
        steps += "providerResolve=" + resolve(providerContext, authority)
        steps += "targetResolveSaf=" + resolve(context, "com.snowgemm.nexora.test.saf")

        val treeId = DocumentsContract.getTreeDocumentId(treeUri)
        steps += "treeId=$treeId"

        val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, treeId)
        steps += "docUri=$docUri"
        steps += "targetDocQuery=" + queryStage(context, docUri)
        steps += "providerDocQuery=" + queryStage(providerContext, docUri)

        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, treeId)
        steps += "childrenUri=$childrenUri"
        steps += "targetChildrenQuery=" + queryStage(context, childrenUri)
        steps += "providerChildrenQuery=" + queryStage(providerContext, childrenUri)

        val persisted = context.contentResolver.persistedUriPermissions
            .map { it.uri.toString() }
        steps += "persisted=$persisted"

        assertEquals("PROBE_FAIL | " + steps.joinToString(" || "), 0, 1)
    }

    private fun resolve(context: Context, authority: String): String = runCatching {
        context.packageManager.resolveContentProvider(authority, 0)?.packageName ?: "NULL"
    }.getOrElse { "throw:${it.javaClass.simpleName}" }

    private fun queryStage(context: Context, uri: Uri): String = runCatching {
        val cursor = context.contentResolver.query(
            uri,
            arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE
            ),
            null,
            null,
            null
        )
        if (cursor == null) {
            "null"
        } else {
            cursor.use {
                val rows = if (it.moveToFirst()) {
                    buildString {
                        append("count=").append(it.count).append(" first=")
                        append(it.getString(0)).append("/").append(it.getString(1))
                    }
                } else {
                    "count=${it.count} empty"
                }
                rows
            }
        }
    }.getOrElse { "throw:${it.javaClass.simpleName}:${(it.message ?: "").take(140)}" }
}
