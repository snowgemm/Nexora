package com.snowgemm.nexora.saf

import android.app.Activity
import android.net.Uri
import android.os.Bundle

/** Test-only provider-owned process for issuing SAF-style URI grants. */
class SafUriGrantActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val targetPackage = intent.getStringExtra(EXTRA_TARGET_PACKAGE)
        val documentUri = intent.getStringExtra(EXTRA_DOCUMENT_URI)?.let(Uri::parse)
        val grantFlags = intent.getIntExtra(EXTRA_GRANT_FLAGS, 0)
        if (targetPackage != null && documentUri != null && grantFlags != 0) {
            grantUriPermission(targetPackage, documentUri, grantFlags)
        }
        finish()
    }

    companion object {
        const val EXTRA_TARGET_PACKAGE = "target_package"
        const val EXTRA_DOCUMENT_URI = "document_uri"
        const val EXTRA_GRANT_FLAGS = "grant_flags"
    }
}
