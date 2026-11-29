package com.snowgemm.nexora.core

/**
 * Small, synchronous JNI surface. Heavy file operations stay off the UI thread.
 * The app can still open when the native library is missing; Core-dependent
 * actions remain unavailable and the UI reports the missing bridge.
 */
internal object NexoraNative {
    private val libraryLoad = runCatching {
        System.loadLibrary("nexora_android_ffi")
    }

    fun coreVersionOrNull(): String? {
        if (libraryLoad.isFailure) return null
        return runCatching { nativeCoreVersion() }.getOrNull()
    }

    fun validateArchivePath(path: String): Result<String> {
        val loadFailure = libraryLoad.exceptionOrNull()
        if (loadFailure != null) return Result.failure(loadFailure)
        return runCatching { nativeValidateArchivePath(path) }
    }

    private external fun nativeCoreVersion(): String

    private external fun nativeValidateArchivePath(path: String): String
}
