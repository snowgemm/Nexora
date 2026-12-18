package com.snowgemm.nexora.saf

import org.junit.Assert.assertEquals
import org.junit.Test

class PortableDocumentNameTest {
    @Test
    fun acceptsPortableMinecraftNames() {
        assertEquals("world_1.20.1", PortableDocumentName.validateSegment("world_1.20.1"))
        assertEquals("My World", PortableDocumentName.validateSegment("My World"))
        assertEquals("level.dat", PortableDocumentName.validateSegment("level.dat"))
        assertEquals("世界", PortableDocumentName.validateSegment("世界"))
        assertEquals("world-🌍", PortableDocumentName.validateSegment("world-🌍"))
        assertEquals(
            "worlds/My World/level.dat",
            PortableDocumentName.validateRelativePath(listOf("worlds", "My World", "level.dat"))
        )
    }

    @Test
    fun rejectsUnpairedUtf16Surrogates() {
        val unpairedHigh = charArrayOf('w', 0xD800.toChar()).concatToString()
        val unpairedLow = charArrayOf('w', 0xDC00.toChar()).concatToString()

        expectInvalid { PortableDocumentName.validateSegment(unpairedHigh) }
        expectInvalid { PortableDocumentName.validateSegment(unpairedLow) }
    }

    @Test
    fun rejectsPathSeparatorsAndTraversal() {
        listOf("", ".", "..", "a/b", "a\\b").forEach { name ->
            expectInvalid { PortableDocumentName.validateSegment(name) }
        }
    }

    @Test
    fun rejectsCharactersNotPortableAcrossTargets() {
        listOf("bad:name", "bad?name", "bad*name", "bad|name", "bad<name", "bad>name", "bad\"name")
            .forEach { name -> expectInvalid { PortableDocumentName.validateSegment(name) } }
        expectInvalid { PortableDocumentName.validateSegment("line\nbreak") }
        expectInvalid { PortableDocumentName.validateSegment("null\u0000byte") }
    }

    @Test
    fun rejectsTrailingDotSpaceAndReservedDeviceNames() {
        listOf("name.", "name ", "CON", "CON.txt", "Lpt9", "COM¹.log")
            .forEach { name -> expectInvalid { PortableDocumentName.validateSegment(name) } }
    }

    @Test
    fun rejectsNexoraReservedMetadataNamespace() {
        expectInvalid {
            PortableDocumentName.validateRelativePath(listOf("__nexora__", "manifest.json"))
        }
        expectInvalid {
            PortableDocumentName.validateRelativePath(listOf("__NEXORA__", "payload.bin"))
        }
    }

    @Test
    fun rejectsNamesLongerThan255Utf8Bytes() {
        expectInvalid {
            PortableDocumentName.validateSegment("a".repeat(256))
        }
    }

    @Test
    fun rejectsRelativePathsLongerThan4096Utf8Bytes() {
        val segments = List(18) { "a".repeat(240) }
        expectInvalid {
            PortableDocumentName.validateRelativePath(segments)
        }
    }

    private fun expectInvalid(block: () -> Unit) {
        try {
            block()
            throw AssertionError("Expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
            // Expected validation failure.
        }
    }
}
