package com.snowgemm.nexora.saf

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Process
import android.os.SystemClock
import android.provider.DocumentsContract
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class SafDocumentGatewayInstrumentedTest {
    @Test
    fun deletesAnUnstartedCreateDocumentOutput() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val providerContext = instrumentation.context
        val appContext = instrumentation.targetContext
        val documentId = UUID.randomUUID().toString()
        val documentUri = DocumentsContract.buildDocumentUri(AUTHORITY, documentId)
        val selection = SafPickerSelection(
            uri = documentUri,
            grantFlags = Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        )

        grantFromProviderProcess(
            providerContext,
            appContext,
            documentUri,
            Intent.FLAG_GRANT_READ_URI_PERMISSION
        )
        assertEquals(
            PackageManager.PERMISSION_DENIED,
            appContext.checkUriPermission(
                documentUri,
                Process.myPid(),
                Process.myUid(),
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        )
        assertFalse(SafDocumentGateway(appContext).deleteUnstartedExportDocument(selection))
        assertEquals(
            PackageManager.PERMISSION_GRANTED,
            appContext.checkUriPermission(
                documentUri,
                Process.myPid(),
                Process.myUid(),
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        )

        grantFromProviderProcess(
            providerContext,
            appContext,
            documentUri,
            Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        )
        assertEquals(
            PackageManager.PERMISSION_GRANTED,
            appContext.checkUriPermission(
                documentUri,
                Process.myPid(),
                Process.myUid(),
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        )
        assertTrue(SafDocumentGateway(appContext).deleteUnstartedExportDocument(selection))
        assertEquals(
            PackageManager.PERMISSION_DENIED,
            appContext.checkUriPermission(
                documentUri,
                Process.myPid(),
                Process.myUid(),
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        )
    }

    private fun grantFromProviderProcess(
        providerContext: Context,
        appContext: Context,
        documentUri: Uri,
        grantFlags: Int
    ) {
        providerContext.startActivity(
            Intent(providerContext, SafUriGrantActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra(SafUriGrantActivity.EXTRA_TARGET_PACKAGE, appContext.packageName)
                putExtra(SafUriGrantActivity.EXTRA_DOCUMENT_URI, documentUri.toString())
                putExtra(SafUriGrantActivity.EXTRA_GRANT_FLAGS, grantFlags)
            }
        )

        val deadline = SystemClock.elapsedRealtime() + 5_000
        while (appContext.checkUriPermission(
                documentUri,
                Process.myPid(),
                Process.myUid(),
                grantFlags
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            check(SystemClock.elapsedRealtime() < deadline) {
                "Provider process did not grant URI access to the app"
            }
            SystemClock.sleep(50)
        }
    }

    private companion object {
        const val AUTHORITY = "com.snowgemm.nexora.test.saf"
    }
}
