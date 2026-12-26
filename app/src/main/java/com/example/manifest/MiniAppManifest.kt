package com.example.manifest

import android.content.Context
import android.util.Log
import com.example.storage.MiniAppStorageManager
import org.json.JSONObject
import java.io.File

/**
 * Parsed optional `miniapp.json` configuration for a folder-based MiniApp.
 * Extracted from [com.example.WebAppActivity] so manifest parsing and thread-safe caching
 * stay self-contained and easy to maintain.
 */
data class MiniAppManifestConfig(
    val keepAlive: Boolean? = null,
    val fullscreen: Boolean? = null,
    val landscape: Boolean? = null,
    val autoPip: Boolean? = null,
    val virtualOrigin: Boolean? = null,
    val disableToolbar: Boolean? = null,
    val torrServer: Boolean? = null,
    val torrServerOptionsJson: String? = null
)

object MiniAppManifestLoader {
    private const val TAG = "MiniAppManifestLoader"
    private const val MAX_MANIFEST_BYTES = 256L * 1024L

    fun parseOptionalManifestForApp(
        context: Context,
        appPathOrUrl: String
    ): MiniAppManifestConfig? {
        val trimmed = appPathOrUrl.trim()
        if (trimmed.isBlank() ||
            trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            return null
        }
        val identity = MiniAppStorageManager.resolveIdentity(context, trimmed)
        if (!identity.isFolderApp || identity.appRootPath.isBlank()) return null

        val appDir = try {
            File(identity.appRootPath).canonicalFile
        } catch (_: Exception) {
            File(identity.appRootPath).absoluteFile
        }
        if (!appDir.exists() || !appDir.isDirectory) return null

        val manifestFile = File(appDir, "miniapp.json")
        if (!manifestFile.exists() || !manifestFile.isFile || !manifestFile.canRead()) return null
        if (manifestFile.length() > MAX_MANIFEST_BYTES) return null

        return try {
            val json = JSONObject(manifestFile.readText(Charsets.UTF_8))
            val torrObj = json.optJSONObject("torrServer")
            val torrEnabled = when {
                torrObj != null -> torrObj.optBoolean("enabled", true)
                json.has("torrServer") -> json.optBoolean("torrServer", false)
                else -> null
            }
            MiniAppManifestConfig(
                keepAlive = if (json.has("keepAlive")) json.optBoolean("keepAlive", false) else null,
                fullscreen = if (json.has("fullscreen")) json.optBoolean("fullscreen", false) else null,
                landscape = if (json.has("landscape")) json.optBoolean("landscape", false) else null,
                autoPip = when {
                    json.has("autoPip") -> json.optBoolean("autoPip", false)
                    json.has("autoPiP") -> json.optBoolean("autoPiP", false)
                    else -> null
                },
                virtualOrigin = when {
                    json.has("virtualOrigin") -> json.optBoolean("virtualOrigin", false)
                    json.has("esModules") -> json.optBoolean("esModules", false)
                    else -> null
                },
                disableToolbar = if (json.has("disableToolbar")) json.optBoolean("disableToolbar", false) else null,
                torrServer = torrEnabled,
                torrServerOptionsJson = torrObj?.toString()
            )
        } catch (e: Exception) {
            Log.w(TAG, "Ignoring invalid miniapp.json in ${appDir.path}", e)
            null
        }
    }
}
