package com.snowgemm.nexora.packages

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BedrockWorldScannerTest {
    @Test
    fun identifiesWorldUsingLevelDataAndDatabaseDirectory() {
        val result = BedrockWorldScanner.identify(
            folderName = "world-folder",
            children = listOf(
                BedrockWorldChild("level.dat", false),
                BedrockWorldChild("db", true),
                BedrockWorldChild("levelname.txt", false),
                BedrockWorldChild("world_icon.jpeg", false),
                BedrockWorldChild("behavior_packs", true),
                BedrockWorldChild("resource_packs", true)
            )
        )

        assertNotNull(result)
        assertEquals("world-folder", result?.folderName)
        assertTrue(result?.hasWorldIcon == true)
        assertTrue(result?.hasBehaviorPacks == true)
        assertTrue(result?.hasResourcePacks == true)
    }

    @Test
    fun ignoresVirtualDocumentsAsWorldMarkers() {
        val result = BedrockWorldScanner.identify(
            "virtual-only",
            listOf(
                BedrockWorldChild("level.dat", false, isVirtualDocument = true),
                BedrockWorldChild("db", true)
            )
        )

        assertNull(result)
    }

    @Test
    fun ignoresVirtualDatabaseDirectoryAsWorldMarker() {
        val result = BedrockWorldScanner.identify(
            "virtual-db",
            listOf(
                BedrockWorldChild("level.dat", false),
                BedrockWorldChild("db", true, isVirtualDocument = true)
            )
        )

        assertNull(result)
    }

    @Test
    fun ignoresFoldersMissingEitherRequiredMarker() {
        val noDatabase = BedrockWorldScanner.identify(
            "not-a-world",
            listOf(BedrockWorldChild("level.dat", false))
        )
        val noLevelData = BedrockWorldScanner.identify(
            "also-not-a-world",
            listOf(BedrockWorldChild("db", true))
        )

        assertNull(noDatabase)
        assertNull(noLevelData)
    }

    @Test
    fun markerNamesAreCaseInsensitive() {
        val result = BedrockWorldScanner.identify(
            "world",
            listOf(
                BedrockWorldChild("LEVEL.DAT", false),
                BedrockWorldChild("DB", true),
                BedrockWorldChild("WORLD_ICON.JPEG", false)
            )
        )

        assertTrue(result?.hasWorldIcon == true)
    }

    @Test
    fun optionalMarkersRemainOptional() {
        val result = BedrockWorldScanner.identify(
            "world",
            listOf(
                BedrockWorldChild("level.dat", false),
                BedrockWorldChild("db", true)
            )
        )

        assertNotNull(result)
        assertFalse(result?.hasWorldIcon == true)
        assertFalse(result?.hasBehaviorPacks == true)
        assertFalse(result?.hasResourcePacks == true)
    }

    @Test
    fun readsBoundedWorldNameAndFallsBackForBlankContent() {
        assertEquals(
            "My World",
            BedrockWorldScanner.readDisplayName("My World\n".toByteArray(), "fallback")
        )
        assertEquals(
            "folder-id",
            BedrockWorldScanner.readDisplayName(byteArrayOf(0, 10), "folder-id")
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsOversizedWorldNameMetadata() {
        BedrockWorldScanner.readDisplayName(
            ByteArray(BedrockWorldScanner.MAX_LEVEL_NAME_BYTES + 1),
            "fallback"
        )
    }
}
