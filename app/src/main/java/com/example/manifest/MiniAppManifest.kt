package com.example.manifest

import android.content.Context
import android.net.Uri
import android.util.Log
import com.example.storage.MiniAppStorageManager
import com.example.update.MiniAppUpdateRules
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
    val requireAuth: Boolean? = null,
    val keepScreenOn: Boolean? = null,
    val torrServer: Boolean? = null,
    val torrServerOptionsJson: String? = null,
    val exportInclude: List<String> = emptyList(),
    val exportExclude: List<String> = emptyList(),
    val version: String? = null,
    val repo: String? = null,
    val tagPrefix: String? = null,
    val asset: String? = null
)

object MiniAppManifestLoader {
    private const val TAG = "MiniAppManifestLoader"
    private const val MAX_MANIFEST_BYTES = 256L * 1024L
    private const val UTF8_BOM = "\uFEFF"

    private fun canonicalOrAbsolute(file: File): File = try {
        file.canonicalFile
    } catch (_: Exception) {
        file.absoluteFile
    }

    private fun resolveParentDir(localPathOrFileUrl: String): File? {
        val decoded = Uri.decode(
            localPathOrFileUrl.removePrefix("file://").substringBefore("?").substringBefore("#")
        ).trim()
        if (decoded.isBlank()) return null
        val target = canonicalOrAbsolute(File(decoded))
        val dir = if (target.isDirectory) target else target.parentFile ?: return null
        return dir.takeIf { it.exists() && it.isDirectory }
    }

    private fun parseOptionalStringList(json: JSONObject, key: String): List<String> {
        val array = json.optJSONArray(key) ?: return emptyList()
        val result = ArrayList<String>(array.length())
        for (i in 0 until array.length()) {
            val item = array.optString(i, "").trim()
            if (item.isNotEmpty()) {
                result.add(item)
            }
        }
        return result
    }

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
        val appDir = if (identity.isFolderApp && identity.appRootPath.isNotBlank()) {
            canonicalOrAbsolute(File(identity.appRootPath)).takeIf { it.exists() && it.isDirectory }
        } else {
            null
        } ?: resolveParentDir(trimmed) ?: return null

        return parseManifestFromDir(appDir)
    }

    fun parseManifestFromDir(appDir: File): MiniAppManifestConfig? {
        if (!appDir.exists() || !appDir.isDirectory) return null
        val manifestFile = File(appDir, "miniapp.json")
        if (!manifestFile.exists() || !manifestFile.isFile) return null
        if (!manifestFile.canRead()) {
            Log.w(TAG, "miniapp.json exists but cannot be read: ${manifestFile.path}")
            return null
        }
        if (manifestFile.length() > MAX_MANIFEST_BYTES) {
            Log.w(TAG, "Ignoring oversized miniapp.json (${manifestFile.length()} bytes): ${manifestFile.path}")
            return null
        }

        return try {
            val rawText = manifestFile.readText(Charsets.UTF_8).removePrefix(UTF8_BOM)
            val json = JSONObject(rawText)
            val torrObj = json.optJSONObject("torrServer")
            val torrEnabled = when {
                torrObj != null -> torrObj.optBoolean("enabled", true)
                json.has("torrServer") -> json.optBoolean("torrServer", false)
                else -> null
            }
            val normalizedRepo = MiniAppUpdateRules.normalizeRepo(json.optString("repo", "").takeIf { json.has("repo") })
            val version = json.optString("version", "").trim().takeIf { json.has("version") && it.isNotEmpty() }
            val tagPrefix = json.optString("tagPrefix", "").trim().takeIf { json.has("tagPrefix") && it.isNotEmpty() }
            val asset = json.optString("asset", "").trim().takeIf { json.has("asset") && it.isNotEmpty() }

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
                requireAuth = if (json.has("requireAuth")) json.optBoolean("requireAuth", false) else null,
                keepScreenOn = if (json.has("keepScreenOn")) json.optBoolean("keepScreenOn", false) else null,
                torrServer = torrEnabled,
                torrServerOptionsJson = torrObj?.toString(),
                exportInclude = parseOptionalStringList(json, "exportInclude"),
                exportExclude = parseOptionalStringList(json, "exportExclude"),
                version = version,
                repo = normalizedRepo,
                tagPrefix = tagPrefix,
                asset = asset
            )
        } catch (e: Exception) {
            Log.w(TAG, "Ignoring invalid miniapp.json in ${appDir.path}", e)
            null
        }
    }
}
