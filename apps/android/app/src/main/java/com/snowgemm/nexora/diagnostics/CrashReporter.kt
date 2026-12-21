package com.snowgemm.nexora.diagnostics

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Records uncaught exceptions into app-private storage so users can export
 * crash information offline from Settings. Reports never leave the device on
 * their own; exporting is always a separate, explicit user action.
 */
internal object CrashReporter {
    private const val CRASH_DIR_NAME = "crash-reports"
    private const val MAX_REPORT_CHARS = 32 * 1024
    private const val MAX_REPORT_FILES = 10
    const val MAX_TAIL_CHARS: Int = 8 * 1024

    fun install(context: Context) {
        val current = Thread.getDefaultUncaughtExceptionHandler()
        if (current is ReportingHandler) return
        Thread.setDefaultUncaughtExceptionHandler(
            ReportingHandler(context.applicationContext, current)
        )
    }

    /** Newest-first list of crash report files, bounded by [MAX_REPORT_FILES]. */
    fun reports(context: Context): List<File> = listReports(File(context.filesDir, CRASH_DIR_NAME))

    /** Redacted, size-bounded tail of one report for inclusion in a diagnostics export. */
    fun newestTail(file: File, maxChars: Int = MAX_TAIL_CHARS): String = readTail(file, maxChars)

    internal fun listReports(directory: File): List<File> =
        directory.listFiles { entry -> entry.isFile && entry.name.startsWith("crash-") }
            ?.sortedWith(
                compareByDescending<File> { it.lastModified() }.thenByDescending { it.name }
            )
            ?: emptyList()

    internal fun readTail(file: File, maxChars: Int): String {
        val text = runCatching { file.readText() }.getOrDefault("")
        val redacted = DiagnosticsReport.redactPaths(text)
        // Keep the head: it contains the report header and the exception line.
        return if (redacted.length <= maxChars) redacted else redacted.take(maxChars)
    }

    internal fun prune(directory: File, maxFiles: Int = MAX_REPORT_FILES) {
        listReports(directory).drop(maxFiles.coerceAtLeast(0)).forEach { stale ->
            try {
                stale.delete()
            } catch (_: SecurityException) {
                // Best effort: a file we cannot delete is retried on the next crash.
            }
        }
    }

    internal fun writeReport(directory: File, thread: Thread, throwable: Throwable) {
        directory.mkdirs()
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        var target = File(directory, "crash-$stamp.txt")
        var suffix = 1
        while (target.exists() && suffix < 1_000) {
            target = File(directory, "crash-$stamp-$suffix.txt")
            suffix += 1
        }
        val body = buildString {
            appendLine("time=$stamp")
            appendLine("thread=${thread.name.take(64)}")
            append(throwable.stackTraceToString())
        }
        target.writeText(body.take(MAX_REPORT_CHARS))
        prune(directory)
    }

    private class ReportingHandler(
        private val context: Context,
        private val delegate: Thread.UncaughtExceptionHandler?,
    ) : Thread.UncaughtExceptionHandler {
        override fun uncaughtException(thread: Thread, throwable: Throwable) {
            try {
                CrashReporter.writeReport(File(context.filesDir, CRASH_DIR_NAME), thread, throwable)
            } catch (_: Exception) {
                // Never let report writing prevent the delegate from handling the crash.
            }
            delegate?.uncaughtException(thread, throwable)
        }
    }
}
