package com.snowgemm.nexora.packages

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

/**
 * Copies the exact APK bytes into an installer session and verifies them against
 * the SHA-256 captured during preflight before the session can be committed.
 */
internal object ApkInstallContentTransfer {
    private const val BUFFER_SIZE = 64 * 1024
    private val SHA256_PATTERN = Regex("[A-Fa-f0-9]{64}")

    fun copyAndVerify(
        input: InputStream,
        output: OutputStream,
        expectedSizeBytes: Long,
        expectedSha256: String,
        ensureActive: () -> Unit = {}
    ): Long {
        if (expectedSizeBytes <= 0L) {
            throw IOException("The expected APK size is invalid.")
        }
        if (!SHA256_PATTERN.matches(expectedSha256)) {
            throw IOException("The expected APK SHA-256 value is invalid.")
        }

        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(BUFFER_SIZE)
        var copied = 0L
        while (true) {
            ensureActive()
            val count = input.read(buffer)
            if (count < 0) break
            if (count == 0) continue
            if (count.toLong() > expectedSizeBytes - copied) {
                throw IOException("An APK grew while it was copied to Android installer.")
            }

            digest.update(buffer, 0, count)
            output.write(buffer, 0, count)
            copied += count.toLong()
        }

        if (copied != expectedSizeBytes) {
            throw IOException("An APK changed while it was copied to Android installer.")
        }

        val actualSha256 = digest.digest().toHex()
        if (!actualSha256.equals(expectedSha256, ignoreCase = true)) {
            throw IOException("An APK's content changed after preflight SHA-256 verification.")
        }
        return copied
    }

    private fun ByteArray.toHex(): String = joinToString("") { byte ->
        "%02X".format(byte.toInt() and 0xFF)
    }
}
