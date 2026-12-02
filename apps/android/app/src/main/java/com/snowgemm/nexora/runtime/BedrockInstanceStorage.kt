package com.snowgemm.nexora.runtime

import android.content.Context
import java.io.File
import java.io.IOException
import java.util.UUID

data class BedrockInstanceLayout(
    val root: File,
    val gameData: File,
    val worlds: File,
    val resourcePacks: File,
    val behaviorPacks: File,
    val skinPacks: File,
    val cache: File,
    val logs: File
)

object BedrockInstanceStorage {
    private const val PROTOTYPE_PREFS = "bedrock_runtime_prototype"
    private const val PROTOTYPE_INSTANCE_KEY = "instance_id"

    fun newInstanceId(): String = UUID.randomUUID().toString()

    fun getOrCreatePrototypeInstanceId(context: Context): String {
        val preferences = context.getSharedPreferences(PROTOTYPE_PREFS, Context.MODE_PRIVATE)
        val existing = preferences.getString(PROTOTYPE_INSTANCE_KEY, null)
        if (existing != null && isValidInstanceId(existing)) {
            return existing
        }

        return newInstanceId().also { generated ->
            preferences.edit().putString(PROTOTYPE_INSTANCE_KEY, generated).apply()
        }
    }

    fun isValidInstanceId(instanceId: String): Boolean {
        return try {
            UUID.fromString(instanceId).toString() == instanceId
        } catch (_: IllegalArgumentException) {
            false
        }
    }

    fun createLayout(filesDir: File, instanceId: String): BedrockInstanceLayout {
        require(isValidInstanceId(instanceId)) { "Invalid Bedrock instance ID." }

        val canonicalFilesRoot = filesDir.canonicalFile
        val bedrockRoot = File(canonicalFilesRoot, "bedrock")
        ensureDirectory(bedrockRoot)
        val canonicalBedrockRoot = bedrockRoot.canonicalFile
        require(canonicalBedrockRoot.parentFile == canonicalFilesRoot) {
            "Bedrock storage escaped the app-private files directory."
        }

        val rootContainer = File(canonicalBedrockRoot, "instances")
        ensureDirectory(rootContainer)
        val canonicalContainer = rootContainer.canonicalFile
        require(canonicalContainer.parentFile == canonicalBedrockRoot) {
            "Instance registry escaped the Bedrock storage root."
        }

        val root = File(canonicalContainer, instanceId).canonicalFile
        require(root.parentFile == canonicalContainer) {
            "Instance directory escaped the Bedrock storage root."
        }
        ensureDirectory(root)

        val gameData = childDirectory(root, "game-data")
        val worlds = childDirectory(gameData, "minecraftWorlds")
        val resourcePacks = childDirectory(gameData, "resource_packs")
        val behaviorPacks = childDirectory(gameData, "behavior_packs")
        val skinPacks = childDirectory(gameData, "skin_packs")
        val cache = childDirectory(root, "cache")
        val logs = childDirectory(root, "logs")

        return BedrockInstanceLayout(
            root = root,
            gameData = gameData,
            worlds = worlds,
            resourcePacks = resourcePacks,
            behaviorPacks = behaviorPacks,
            skinPacks = skinPacks,
            cache = cache,
            logs = logs
        )
    }

    private fun childDirectory(parent: File, name: String): File {
        require(name.isNotBlank() && File(name).name == name && name != "." && name != "..") {
            "Invalid instance directory name."
        }
        val canonicalParent = parent.canonicalFile
        val child = File(canonicalParent, name).canonicalFile
        require(child.parentFile == canonicalParent) {
            "Instance directory escaped its parent."
        }
        ensureDirectory(child)
        return child
    }

    private fun ensureDirectory(directory: File) {
        if (!directory.exists() && !directory.mkdirs()) {
            throw IOException("Could not create runtime directory: ${directory.name}")
        }
        if (!directory.isDirectory) {
            throw IOException("Runtime path is not a directory: ${directory.name}")
        }
    }
}
