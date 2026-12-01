package com.snowgemm.nexora.storage.shizuku

import android.os.Environment
import android.os.Process
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Shizuku UserService with a deliberately read-only, fixed-scope Minecraft world probe.
 * It never accepts arbitrary paths and never creates, changes, or deletes files.
 */
class NexoraShizukuUserService : INexoraStorageProbe.Stub() {

    override fun destroy() {
        System.exit(0)
    }

    override fun inspectMinecraftWorlds(): String {
        val externalRoot = Environment.getExternalStorageDirectory()
        val appSpecificWorlds = File(
            externalRoot,
            "Android/data/com.mojang.minecraftpe/files/games/com.mojang/minecraftWorlds"
        )
        val legacyWorlds = File(
            externalRoot,
            "games/com.mojang/minecraftWorlds"
        )

        val locations = JSONArray()
            .put(inspectLocation("minecraft_app_external", appSpecificWorlds))
            .put(inspectLocation("minecraft_legacy_external", legacyWorlds))

        return JSONObject()
            .put("uid", Process.myUid())
            .put("locations", locations)
            .put("readOnly", true)
            .toString()
    }

    private fun inspectLocation(id: String, directory: File): JSONObject {
        val exists = runCatching { directory.exists() }.getOrDefault(false)
        val isDirectory = runCatching { directory.isDirectory }.getOrDefault(false)
        val canRead = isDirectory && runCatching { directory.canRead() }.getOrDefault(false)
        val entries = if (canRead) {
            runCatching { directory.listFiles() }.getOrNull()
        } else {
            null
        }

        var worldCandidates = 0
        val examined = minOf(entries?.size ?: 0, MAX_ROOT_ENTRIES)
        if (entries != null) {
            for (index in 0 until examined) {
                val child = entries[index]
                if (
                    child.isDirectory &&
                    File(child, "level.dat").isFile &&
                    File(child, "db").isDirectory
                ) {
                    worldCandidates++
                }
            }
        }

        return JSONObject()
            .put("id", id)
            .put("exists", exists)
            .put("directory", isDirectory)
            .put("readable", canRead)
            .put("listable", entries != null)
            .put("entryCount", entries?.size ?: 0)
            .put("worldCandidates", worldCandidates)
            .put("truncated", (entries?.size ?: 0) > MAX_ROOT_ENTRIES)
    }

    private companion object {
        const val MAX_ROOT_ENTRIES = 512
    }
}
