package com.snowgemm.nexora.saf;

import android.app.Activity;
import android.net.Uri;
import android.os.Bundle;

/**
 * Test-only provider-owned process for issuing SAF-style URI grants.
 *
 * <p>Deliberately written in Java: this activity runs in the test package's own
 * process, whose classpath is only the test APK — AGP does not package
 * kotlin-stdlib there, so Kotlin runtime calls would crash with
 * NoClassDefFoundError.
 */
public class SafUriGrantActivity extends Activity {
    public static final String EXTRA_TARGET_PACKAGE = "target_package";
    public static final String EXTRA_DOCUMENT_URI = "document_uri";
    public static final String EXTRA_GRANT_FLAGS = "grant_flags";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        String targetPackage = getIntent().getStringExtra(EXTRA_TARGET_PACKAGE);
        String documentUri = getIntent().getStringExtra(EXTRA_DOCUMENT_URI);
        int grantFlags = getIntent().getIntExtra(EXTRA_GRANT_FLAGS, 0);
        if (targetPackage != null && documentUri != null && grantFlags != 0) {
            grantUriPermission(targetPackage, Uri.parse(documentUri), grantFlags);
        }
        finish();
    }
}
