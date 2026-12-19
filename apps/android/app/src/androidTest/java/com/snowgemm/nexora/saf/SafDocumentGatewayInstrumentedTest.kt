package com.snowgemm.nexora.saf

import android.content.Intent
import android.provider.DocumentsContract
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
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
        SafCleanupTestProvider.addDocument(providerContext, documentId)
        val documentUri = DocumentsContract.buildDocumentUri(AUTHORITY, documentId)
        val selection = SafPickerSelection(
            uri = documentUri,
            grantFlags = Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        )

        assertTrue(SafCleanupTestProvider.containsDocument(providerContext, documentId))
        assertFalse(SafDocumentGateway(appContext).deleteUnstartedExportDocument(selection))
        assertTrue(SafCleanupTestProvider.containsDocument(providerContext, documentId))

        providerContext.grantUriPermission(
            appContext.packageName,
            documentUri,
            Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        )
        assertTrue(SafDocumentGateway(appContext).deleteUnstartedExportDocument(selection))
        assertFalse(SafCleanupTestProvider.containsDocument(providerContext, documentId))
    }

    private companion object {
        const val AUTHORITY = "com.snowgemm.nexora.test.saf"
    }
}
