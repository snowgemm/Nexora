package com.snowgemm.nexora.runtime

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BedrockInstanceStorageTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun createsPersistentGameDataDirectoriesInsideTheInstance() {
        val filesDir = temporaryFolder.newFolder("files")
        val instanceId = "94fb5da0-8f2f-4edc-9d98-c51ba4a038bf"

        val layout = BedrockInstanceStorage.createLayout(filesDir, instanceId)

        assertEquals(
            File(filesDir, "bedrock/instances/$instanceId").canonicalFile,
            layout.root
        )
        assertTrue(layout.gameData.isDirectory)
        assertTrue(layout.worlds.isDirectory)
        assertTrue(layout.resourcePacks.isDirectory)
        assertTrue(layout.behaviorPacks.isDirectory)
        assertTrue(layout.skinPacks.isDirectory)
        assertTrue(layout.cache.isDirectory)
        assertTrue(layout.logs.isDirectory)
        assertFalse(layout.worlds.path.contains("/cache/"))
    }

    @Test
    fun keepsTwoInstancesInSeparateDirectories() {
        val filesDir = temporaryFolder.newFolder("files")
        val firstId = "94fb5da0-8f2f-4edc-9d98-c51ba4a038bf"
        val secondId = "94fb5da0-8f2f-4edc-9d98-c51ba4a038c0"

        val first = BedrockInstanceStorage.createLayout(filesDir, firstId)
        val second = BedrockInstanceStorage.createLayout(filesDir, secondId)

        assertNotEquals(first.root, second.root)
        assertNotEquals(first.worlds, second.worlds)
        assertTrue(first.worlds.canonicalPath.startsWith(first.root.canonicalPath))
        assertTrue(second.worlds.canonicalPath.startsWith(second.root.canonicalPath))
    }

    @Test
    fun rejectsPathLikeInstanceIds() {
        val filesDir = temporaryFolder.newFolder("files")

        val failure = runCatching {
            BedrockInstanceStorage.createLayout(filesDir, "../outside")
        }.exceptionOrNull()

        assertTrue(failure is IllegalArgumentException)
    }

    @Test
    fun acceptsOnlyCanonicalUuidInstanceIds() {
        assertTrue(BedrockInstanceStorage.isValidInstanceId("94fb5da0-8f2f-4edc-9d98-c51ba4a038bf"))
        assertFalse(BedrockInstanceStorage.isValidInstanceId("94FB5DA0-8F2F-4EDC-9D98-C51BA4A038BF"))
        assertFalse(BedrockInstanceStorage.isValidInstanceId("not-an-instance"))
    }
}
