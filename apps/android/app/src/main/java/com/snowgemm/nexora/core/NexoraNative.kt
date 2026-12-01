package com.snowgemm.nexora.core

import org.json.JSONObject
import java.io.File
import java.io.IOException

data class NativeBackupReceipt(
    val archiveSizeBytes: Long,
    val fileCount: Int,
    val totalSizeBytes: Long,
    val createdAtMs: Long
)

data class NativeBackupVerification(
    val archiveSizeBytes: Long,
    val fileCount: Int,
    val totalSizeBytes: Long,
    val createdAtMs: Long,
    val formatVersion: Int
)

data class NativeRestorePlan(
    val canRestoreAtomically: Boolean,
    val destinationRootExists: Boolean,
    val fileCount: Int,
    val filesToCreate: Int,
    val conflictCount: Int,
    val totalSizeBytes: Long,
    val createdAtMs: Long
)

data class NativeRestoreReceipt(
    val fileCount: Int,
    val totalSizeBytes: Long,
    val createdAtMs: Long
)

internal data class NativeWorldArchiveInspection(
    val archiveSizeBytes: Long,
    val fileCount: Int,
    val directoryCount: Int,
    val totalSizeBytes: Long,
    val hasLevelDat: Boolean,
    val hasDatabaseFiles: Boolean
)

internal data class NativeWorldArchiveExtraction(
    val fileCount: Int,
    val directoryCount: Int,
    val totalSizeBytes: Long
)

/**
 * Synchronous JNI facade. Every file operation must be called from Dispatchers.IO.
 * Core backup/restore is not interruptible while a native call is running.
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

    fun createBackup(sourceDirectory: File, archiveDestination: File): NativeBackupReceipt {
        val data = invokeNative {
            nativeCreateBackup(sourceDirectory.absolutePath, archiveDestination.absolutePath)
        }
        return NativeBackupReceipt(
            archiveSizeBytes = data.getLong("archiveSizeBytes"),
            fileCount = data.getInt("fileCount"),
            totalSizeBytes = data.getLong("totalSizeBytes"),
            createdAtMs = data.getLong("createdAtMs")
        )
    }

    fun verifyBackup(archive: File): NativeBackupVerification {
        val data = invokeNative { nativeVerifyBackup(archive.absolutePath) }
        return NativeBackupVerification(
            archiveSizeBytes = data.getLong("archiveSizeBytes"),
            fileCount = data.getInt("fileCount"),
            totalSizeBytes = data.getLong("totalSizeBytes"),
            createdAtMs = data.getLong("createdAtMs"),
            formatVersion = data.getInt("formatVersion")
        )
    }

    fun planRestore(archive: File, destination: File): NativeRestorePlan {
        val data = invokeNative {
            nativePlanRestore(archive.absolutePath, destination.absolutePath)
        }
        return NativeRestorePlan(
            canRestoreAtomically = data.getBoolean("canRestoreAtomically"),
            destinationRootExists = data.getBoolean("destinationRootExists"),
            fileCount = data.getInt("fileCount"),
            filesToCreate = data.getInt("filesToCreate"),
            conflictCount = data.getInt("conflictCount"),
            totalSizeBytes = data.getLong("totalSizeBytes"),
            createdAtMs = data.getLong("createdAtMs")
        )
    }

    fun restoreBackup(archive: File, destination: File): NativeRestoreReceipt {
        val data = invokeNative {
            nativeRestoreBackup(archive.absolutePath, destination.absolutePath)
        }
        return NativeRestoreReceipt(
            fileCount = data.getInt("fileCount"),
            totalSizeBytes = data.getLong("totalSizeBytes"),
            createdAtMs = data.getLong("createdAtMs")
        )
    }

    fun inspectWorldArchive(archive: File): NativeWorldArchiveInspection {
        val data = invokeNative { nativeInspectWorldArchive(archive.absolutePath) }
        return NativeWorldArchiveInspection(
            archiveSizeBytes = data.getLong("archiveSizeBytes"),
            fileCount = data.getInt("fileCount"),
            directoryCount = data.getInt("directoryCount"),
            totalSizeBytes = data.getLong("totalSizeBytes"),
            hasLevelDat = data.getBoolean("hasLevelDat"),
            hasDatabaseFiles = data.getBoolean("hasDatabaseFiles")
        )
    }

    fun extractWorldArchive(archive: File, destination: File): NativeWorldArchiveExtraction {
        val data = invokeNative {
            nativeExtractWorldArchive(archive.absolutePath, destination.absolutePath)
        }
        return NativeWorldArchiveExtraction(
            fileCount = data.getInt("fileCount"),
            directoryCount = data.getInt("directoryCount"),
            totalSizeBytes = data.getLong("totalSizeBytes")
        )
    }

    private fun requireNativeLibrary() {
        val failure = libraryLoad.exceptionOrNull()
        if (failure != null) {
            throw IOException("Nexora Rust Core is unavailable", failure)
        }
    }

    private fun invokeNative(operation: () -> String): JSONObject {
        requireNativeLibrary()
        val response = try {
            operation()
        } catch (failure: LinkageError) {
            throw IOException("The installed Rust Core library does not provide this operation", failure)
        }
        return decodeOperation(response)
    }

    private fun decodeOperation(response: String): JSONObject {
        val envelope = try {
            JSONObject(response)
        } catch (failure: Exception) {
            throw IOException("Rust Core returned an invalid operation response", failure)
        }

        if (!envelope.optBoolean("ok", false)) {
            throw IOException(envelope.optString("error").ifBlank {
                "Rust Core operation failed without an error message"
            })
        }
        return envelope.optJSONObject("data")
            ?: throw IOException("Rust Core operation returned no result data")
    }

    private external fun nativeCoreVersion(): String
    private external fun nativeValidateArchivePath(path: String): String
    private external fun nativeCreateBackup(sourceDirectory: String, archiveDestination: String): String
    private external fun nativeVerifyBackup(archivePath: String): String
    private external fun nativePlanRestore(archivePath: String, destinationDirectory: String): String
    private external fun nativeRestoreBackup(archivePath: String, destinationDirectory: String): String
    private external fun nativeInspectWorldArchive(archivePath: String): String
    private external fun nativeExtractWorldArchive(archivePath: String, destinationDirectory: String): String
}
