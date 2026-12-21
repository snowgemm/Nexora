package com.snowgemm.nexora.diagnostics

/**
 * Builds the offline diagnostics report as a bounded JSON document.
 *
 * Privacy rules enforced here (see docs/security-review.md, finding F-4):
 * - absolute filesystem paths and `content://` URIs are redacted;
 * - every string is length-bounded before it is emitted;
 * - crash tails are capped and redacted;
 * - the report is written only to a file the user picks; nothing is uploaded.
 */
internal data class DiagnosticsAppInfo(
    val versionName: String,
    val versionCode: Long,
    val flavor: String,
    val debug: Boolean,
)

internal data class DiagnosticsDeviceInfo(
    val sdkInt: Int,
    val release: String,
    val manufacturer: String,
    val model: String,
    val abis: List<String>,
)

internal data class DiagnosticsStorageInfo(
    val libraryGrantPresent: Boolean,
    val worldsGrantPresent: Boolean,
    val setupGuideDismissed: Boolean,
)

internal data class DiagnosticsCrashSummary(
    val name: String,
    val sizeBytes: Long,
    val tail: String,
)

internal data class DiagnosticsInput(
    val generatedAtMs: Long,
    val app: DiagnosticsAppInfo,
    val device: DiagnosticsDeviceInfo,
    val coreVersion: String?,
    val storage: DiagnosticsStorageInfo,
    val lastOperationStatus: String? = null,
    val lastOperationError: String? = null,
    val crashReports: List<DiagnosticsCrashSummary> = emptyList(),
)

internal object DiagnosticsReport {
    const val SCHEMA_VERSION: Int = 1

    private const val MAX_STRING_CHARS = 512
    private const val MAX_CRASH_TAIL_CHARS = 4_096
    private const val MAX_CRASH_REPORTS = 5
    private const val MAX_ABIS = 8

    private val URI_PATTERN = Regex("""[a-zA-Z][a-zA-Z0-9+.-]*://\S+""")
    private val WINDOWS_PATH_PATTERN = Regex("""[A-Za-z]:\\[^\s"']+""")
    private val UNIX_PATH_PATTERN = Regex("""(?:/[\w.@+-]+){2,}""")

    /** Replaces URIs and absolute paths with stable placeholders. */
    fun redactPaths(text: String): String =
        text.replace(URI_PATTERN, "<uri>")
            .replace(WINDOWS_PATH_PATTERN, "<path>")
            .replace(UNIX_PATH_PATTERN, "<path>")

    fun build(input: DiagnosticsInput): String {
        val out = StringBuilder(2_048)
        out.append('{')
        out.append("\"schemaVersion\":").append(SCHEMA_VERSION)
        out.append(",\"generatedAtMs\":").append(input.generatedAtMs.coerceAtLeast(0L))

        out.append(",\"app\":{")
        out.append("\"versionName\":\"").append(escape(bounded(input.app.versionName))).append('"')
        out.append(",\"versionCode\":").append(input.app.versionCode)
        out.append(",\"flavor\":\"").append(escape(bounded(input.app.flavor))).append('"')
        out.append(",\"debug\":").append(input.app.debug)
        out.append('}')

        out.append(",\"device\":{")
        out.append("\"sdkInt\":").append(input.device.sdkInt.coerceIn(0, 10_000))
        out.append(",\"release\":\"").append(escape(bounded(input.device.release))).append('"')
        out.append(",\"manufacturer\":\"").append(escape(bounded(input.device.manufacturer))).append('"')
        out.append(",\"model\":\"").append(escape(bounded(input.device.model))).append('"')
        out.append(",\"abis\":[")
        input.device.abis.take(MAX_ABIS).forEachIndexed { index, abi ->
            if (index > 0) out.append(',')
            out.append('"').append(escape(bounded(abi))).append('"')
        }
        out.append("]}")

        out.append(",\"core\":{")
        out.append("\"version\":").append(optionalString(input.coreVersion))
        out.append('}')

        out.append(",\"storage\":{")
        out.append("\"libraryGrantPresent\":").append(input.storage.libraryGrantPresent)
        out.append(",\"worldsGrantPresent\":").append(input.storage.worldsGrantPresent)
        out.append(",\"setupGuideDismissed\":").append(input.storage.setupGuideDismissed)
        out.append('}')

        out.append(",\"lastOperation\":{")
        out.append("\"status\":").append(optionalString(input.lastOperationStatus, ::cleanText))
        out.append(",\"error\":").append(optionalString(input.lastOperationError, ::cleanText))
        out.append('}')

        out.append(",\"crashReports\":[")
        input.crashReports.take(MAX_CRASH_REPORTS).forEachIndexed { index, report ->
            if (index > 0) out.append(',')
            out.append("{\"name\":\"").append(escape(bounded(report.name))).append('"')
            out.append(",\"sizeBytes\":").append(report.sizeBytes.coerceAtLeast(0L))
            out.append(",\"tail\":\"").append(escape(cleanCrashTail(report.tail))).append("\"}")
        }
        out.append("]}")

        out.append('}')
        return out.toString()
    }

    private fun cleanText(value: String): String = bounded(redactPaths(value))

    private fun cleanCrashTail(value: String): String =
        redactPaths(value).let { if (it.length <= MAX_CRASH_TAIL_CHARS) it else it.take(MAX_CRASH_TAIL_CHARS) }

    private fun bounded(value: String): String =
        if (value.length <= MAX_STRING_CHARS) value else value.take(MAX_STRING_CHARS)

    private fun optionalString(value: String?, clean: (String) -> String = ::bounded): String {
        val trimmed = value?.trim()
        return if (trimmed.isNullOrEmpty()) {
            "null"
        } else {
            "\"${escape(clean(trimmed))}\""
        }
    }

    private fun escape(value: String): String {
        val out = StringBuilder(value.length + 8)
        for (character in value) {
            when {
                character == '"' -> out.append("\\\"")
                character == '\\' -> out.append("\\\\")
                character == '\n' -> out.append("\\n")
                character == '\r' -> out.append("\\r")
                character == '\t' -> out.append("\\t")
                character.code < 0x20 ->
                    out.append("\\u").append(character.code.toString(16).padStart(4, '0'))
                else -> out.append(character)
            }
        }
        return out.toString()
    }
}
