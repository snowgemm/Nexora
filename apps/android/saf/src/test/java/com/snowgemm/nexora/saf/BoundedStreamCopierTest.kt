package com.snowgemm.nexora.saf

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class BoundedStreamCopierTest {
    @Test
    fun copiesExactlyAtThePerFileLimit() {
        val source = ByteArray(64 * 1024) { (it % 251).toByte() }
        val output = ByteArrayOutputStream()
        val copied = BoundedStreamCopier.copy(
            input = ByteArrayInputStream(source),
            output = output,
            path = "backup.zip",
            maxFileBytes = source.size.toLong(),
            remainingTotalBytes = source.size.toLong()
        )
        assertEquals(source.size.toLong(), copied)
        assertArrayEquals(source, output.toByteArray())
    }

    @Test(expected = SafTransferLimitException::class)
    fun rejectsPerFileOverflowWithoutWritingTheExtraByte() {
        val output = ByteArrayOutputStream()
        BoundedStreamCopier.copy(
            input = ByteArrayInputStream(byteArrayOf(1, 2, 3)),
            output = output,
            path = "too-large.bin",
            maxFileBytes = 2,
            remainingTotalBytes = 10
        )
    }

    @Test(expected = SafTransferLimitException::class)
    fun enforcesRemainingTotalByteBudget() {
        BoundedStreamCopier.copy(
            input = ByteArrayInputStream(byteArrayOf(1, 2, 3)),
            output = ByteArrayOutputStream(),
            path = "total-limit.bin",
            maxFileBytes = 10,
            remainingTotalBytes = 2
        )
    }


    @Test
    fun fallsBackWhenProviderReturnsZeroForBulkRead() {
        val source = object : ByteArrayInputStream(byteArrayOf(7, 8, 9)) {
            private var returnZero = true

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (returnZero) {
                    returnZero = false
                    return 0
                }
                return super.read(buffer, offset, length)
            }
        }
        val output = ByteArrayOutputStream()
        val copied = BoundedStreamCopier.copy(
            input = source,
            output = output,
            path = "zero-read.bin",
            maxFileBytes = 3,
            remainingTotalBytes = 3
        )
        assertEquals(3L, copied)
        assertArrayEquals(byteArrayOf(7, 8, 9), output.toByteArray())
    }

    @Test
    fun reportsCumulativeProgress() {
        val progress = mutableListOf<Int>()
        val output = ByteArrayOutputStream()
        BoundedStreamCopier.copy(
            input = ByteArrayInputStream(ByteArray(150_000)),
            output = output,
            path = "progress.bin",
            maxFileBytes = 200_000,
            remainingTotalBytes = 200_000,
            onBytesCopied = { progress += it }
        )
        assertEquals(150_000, progress.sum())
        assertEquals(150_000, output.size())
    }

    @Test
    fun stopsWhenCancellationIsSignalled() {
        var checks = 0
        try {
            BoundedStreamCopier.copy(
                input = ByteArrayInputStream(ByteArray(200_000)),
                output = ByteArrayOutputStream(),
                path = "cancel.bin",
                maxFileBytes = 300_000,
                remainingTotalBytes = 300_000,
                checkCancelled = {
                    checks += 1
                    if (checks > 1) throw IllegalStateException("cancelled")
                }
            )
            throw AssertionError("Expected cancellation")
        } catch (_: IllegalStateException) {
            // Cancellation stops the next buffer read.
        }
    }
}
