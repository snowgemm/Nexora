package com.snowgemm.nexora.saf

import java.io.InputStream
import java.io.OutputStream

/** Shared bounded streaming primitive. It never closes caller-owned streams. */
internal object BoundedStreamCopier {
    private const val BUFFER_SIZE = 64 * 1024

    fun copy(
        input: InputStream,
        output: OutputStream,
        path: String,
        maxFileBytes: Long,
        remainingTotalBytes: Long,
        checkCancelled: () -> Unit = {},
        onBytesCopied: (Int) -> Unit = {}
    ): Long {
        require(maxFileBytes >= 0) { "maxFileBytes cannot be negative" }
        require(remainingTotalBytes >= 0) { "remainingTotalBytes cannot be negative" }

        val buffer = ByteArray(BUFFER_SIZE)
        var copied = 0L
        while (true) {
            checkCancelled()
            val remainingForFile = (maxFileBytes - copied).coerceAtLeast(0L)
            val remainingTotal = (remainingTotalBytes - copied).coerceAtLeast(0L)
            val allowed = minOf(remainingForFile, remainingTotal)
            val requestSize = minOf(buffer.size.toLong(), allowed + 1L).toInt()
            val bytesRead = input.read(buffer, 0, requestSize)

            if (bytesRead < 0) break
            if (bytesRead == 0) {
                val singleByte = input.read()
                if (singleByte < 0) break
                if (allowed == 0L) {
                    throw SafTransferLimitException(path, minOf(maxFileBytes, remainingTotalBytes))
                }
                output.write(singleByte)
                copied += 1L
                onBytesCopied(1)
                continue
            }
            if (bytesRead.toLong() > allowed) {
                throw SafTransferLimitException(path, minOf(maxFileBytes, remainingTotalBytes))
            }

            output.write(buffer, 0, bytesRead)
            copied += bytesRead.toLong()
            onBytesCopied(bytesRead)
        }
        return copied
    }
}
