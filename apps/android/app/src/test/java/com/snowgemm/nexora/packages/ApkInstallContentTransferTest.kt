package com.snowgemm.nexora.packages

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.MessageDigest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ApkInstallContentTransferTest {
    @Test
    fun copiesBytesOnlyWhenSizeAndSha256Match() {
        val payload = "verified Minecraft package bytes".toByteArray()
        val expectedSha256 = payload.sha256()
        val output = ByteArrayOutputStream()

        val copied = ApkInstallContentTransfer.copyAndVerify(
            input = ByteArrayInputStream(payload),
            output = output,
            expectedSizeBytes = payload.size.toLong(),
            expectedSha256 = expectedSha256,
        )

        assertEquals(payload.size.toLong(), copied)
        assertArrayEquals(payload, output.toByteArray())
    }

    @Test
    fun rejectsSameSizeContentWithDifferentDigest() {
        val expected = "original APK".toByteArray()
        val changed = "modified APK".toByteArray()
        assertEquals(expected.size, changed.size)

        assertThrows(IOException::class.java) {
            ApkInstallContentTransfer.copyAndVerify(
                input = ByteArrayInputStream(changed),
                output = ByteArrayOutputStream(),
                expectedSizeBytes = expected.size.toLong(),
                expectedSha256 = expected.sha256(),
            )
        }
    }

    @Test
    fun rejectsTruncatedAndOversizedContent() {
        val payload = "complete APK payload".toByteArray()
        val digest = payload.sha256()

        assertThrows(IOException::class.java) {
            ApkInstallContentTransfer.copyAndVerify(
                input = ByteArrayInputStream(payload.copyOf(payload.size - 1)),
                output = ByteArrayOutputStream(),
                expectedSizeBytes = payload.size.toLong(),
                expectedSha256 = digest,
            )
        }

        assertThrows(IOException::class.java) {
            ApkInstallContentTransfer.copyAndVerify(
                input = ByteArrayInputStream(payload + byteArrayOf(1)),
                output = ByteArrayOutputStream(),
                expectedSizeBytes = payload.size.toLong(),
                expectedSha256 = digest,
            )
        }
    }

    @Test
    fun rejectsMalformedExpectedDigest() {
        val payload = byteArrayOf(1, 2, 3)
        assertThrows(IOException::class.java) {
            ApkInstallContentTransfer.copyAndVerify(
                input = ByteArrayInputStream(payload),
                output = ByteArrayOutputStream(),
                expectedSizeBytes = payload.size.toLong(),
                expectedSha256 = "bad",
            )
        }
    }

    private fun ByteArray.sha256(): String = MessageDigest.getInstance("SHA-256")
        .digest(this)
        .joinToString("") { "%02X".format(it.toInt() and 0xFF) }
}
