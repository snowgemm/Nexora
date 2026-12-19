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
        val context = InstrumentationRegistry.getInstrumentation().context
        val documentId = UUID.randomUUID().toString()
        SafCleanupTestProvider.addDocument(context, documentId)
        val selection = SafPickerSelection(
            uri = DocumentsContract.buildDocumentUri(AUTHORITY, documentId),
            grantFlags = Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        )

        assertTrue(SafCleanupTestProvider.containsDocument(context, documentId))
        assertTrue(SafDocumentGateway(context).deleteUnstartedExportDocument(selection))
        assertFalse(SafCleanupTestProvider.containsDocument(context, documentId))
    }

    private companion object {
        const val AUTHORITY = "com.snowgemm.nexora.test.saf"
    }
}
