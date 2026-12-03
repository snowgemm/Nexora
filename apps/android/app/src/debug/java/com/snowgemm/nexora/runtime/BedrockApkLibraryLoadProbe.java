package com.snowgemm.nexora.runtime;

import androidx.annotation.Keep;

/** Debug-only test bridge for Android's APK file-descriptor native-loader API. */
@Keep
public final class BedrockApkLibraryLoadProbe {
    static {
        System.loadLibrary("nexora_runtime");
    }

    private BedrockApkLibraryLoadProbe() {}

    public static native long load(
        String apkPath,
        long dependencyOffset,
        long libraryOffset
    );
}
