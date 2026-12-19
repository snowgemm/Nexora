package com.snowgemm.nexora.saf

import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Validates one SAF display name using the same portable rules as Rust SafeArchivePath.
 * A document-provider name is a single path segment, never a path.
 */
object PortableDocumentName {
    private const val MAX_SEGMENT_BYTES = 255
    private const val MAX_PATH_BYTES = 4_096

    @JvmStatic
    fun validateSegment(value: String): String {
        require(value.isNotEmpty()) { "Document name cannot be empty" }
        require(!containsUnpairedSurrogate(value)) {
            "Document name must contain valid Unicode text"
        }
        require(value != "." && value != "..") { "Dot path segments are not allowed" }
        require('/' !in value && '\\' !in value) { "Document name must be one path segment" }
        require(value.toByteArray(StandardCharsets.UTF_8).size <= MAX_SEGMENT_BYTES) {
            "Document name exceeds $MAX_SEGMENT_BYTES UTF-8 bytes"
        }
        require(!value.endsWith('.') && !value.endsWith(' ')) {
            "Document names cannot end in a dot or space"
        }
        require(value.none(::isInvalidCharacter)) {
            "Document name contains a character unsupported on all target platforms"
        }
        require(!isReservedDeviceName(value)) {
            "Document name is a reserved Windows device name"
        }
        return value
    }

    @JvmStatic
    fun validateRelativePath(segments: List<String>): String {
        require(segments.isNotEmpty()) { "Relative path cannot be empty" }
        require(!segments.first().equals("__nexora__", ignoreCase = true)) {
            "Nexora's reserved metadata namespace cannot be imported as user content"
        }
        val normalized = segments.joinToString("/") { validateSegment(it) }
        require(normalized.toByteArray(StandardCharsets.UTF_8).size <= MAX_PATH_BYTES) {
            "Relative path exceeds $MAX_PATH_BYTES UTF-8 bytes"
        }
        return normalized
    }

    private fun isInvalidCharacter(character: Char): Boolean {
        return character.code < 0x20 ||
            character.code in 0x7f..0x9f ||
            character in "<>:\"|?*"
    }

    private fun containsUnpairedSurrogate(value: String): Boolean {
        var index = 0
        while (index < value.length) {
            val character = value[index]
            when {
                Character.isHighSurrogate(character) -> {
                    if (index + 1 >= value.length ||
                        !Character.isLowSurrogate(value[index + 1])
                    ) {
                        return true
                    }
                    index += 2
                }
                Character.isLowSurrogate(character) -> return true
                else -> index += 1
            }
        }
        return false
    }

    private fun isReservedDeviceName(value: String): Boolean {
        val stem = value.substringBefore('.')
            .trimEnd(' ', '.')
            .uppercase(Locale.ROOT)

        if (stem in setOf("CON", "PRN", "AUX", "NUL", "CONIN$", "CONOUT$")) {
            return true
        }

        return listOf("COM", "LPT").any { prefix ->
            val suffix = stem.removePrefix(prefix)
            stem.startsWith(prefix) && suffix in setOf(
                "1", "2", "3", "4", "5", "6", "7", "8", "9", "¹", "²", "³"
            )
        }
    }
}
