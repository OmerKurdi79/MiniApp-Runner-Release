package com.example.plugin

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale

enum class PluginTrustStatus(val wireValue: String) {
    VERIFIED("verified"),
    APPROVED("approved"),
    APPROVAL_REQUIRED("approval_required"),
    SIGNATURE_CHANGED("signature_changed")
}

class PluginTrustException(
    val errorCode: String,
    val pluginPackage: String,
    val certSha256: String,
    message: String
) : SecurityException(message)

data class PluginInfo(
    val packageName: String,
    val id: String,
    val name: String,
    val version: String,
    val binaryName: String,
    val defaultPort: Int?,
    val nativeLibraryDir: String,
    val binaryPath: String,
    val certSha256: String,
    val binaryExists: Boolean
)

/**
 * Discovery, SHA-256 trust pinning, and launch helper for headless arm64-v8a plugin APKs
 * advertising [ACTION_PLUGIN] and bundling `assets/plugin_manifest.json`.
 */
object PluginManager {
    private const val TAG = "PluginManager"
    const val ACTION_PLUGIN = "com.omerkurdi.miniapprunner.PLUGIN"
    private const val MANIFEST_ASSET_PATH = "plugin_manifest.json"
    private const val MAX_MANIFEST_BYTES = 64 * 1024

    private const val PREFS_NAME = "miniapp_runner_plugins_prefs"
    private const val KEY_APPROVED_PREFIX = "approved_cert_"
    private const val KEY_ACTIVE_PREFIX = "active_pkg_"

    /**
     * Optional allowlist of lowercase 64-character SHA-256 signing certificate fingerprints
     * for official signed plugin APKs. Plugins matching this list show a "Verified" badge
     * and can launch without manual user approval.
     */
    val OFFICIAL_CERT_SHA256_ALLOWLIST: Set<String> = emptySet()

    private val SAFE_BINARY_NAME_REGEX = Regex("^[A-Za-z0-9][A-Za-z0-9._-]*\\.so$")

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun discoverPlugins(context: Context): List<PluginInfo> {
        val pm = context.packageManager
        val intent = Intent(ACTION_PLUGIN)
        val packages = LinkedHashSet<String>()

        queryServicesCompat(pm, intent).forEach { info ->
            info.serviceInfo?.packageName?.let { packages.add(it) }
        }
        queryActivitiesCompat(pm, intent).forEach { info ->
            info.activityInfo?.packageName?.let { packages.add(it) }
        }
        queryReceiversCompat(pm, intent).forEach { info ->
            info.activityInfo?.packageName?.let { packages.add(it) }
        }

        packages.remove(context.packageName)

        val discovered = mutableListOf<PluginInfo>()
        for (pkg in packages) {
            inspectPackage(pm, pkg)?.let { discovered.add(it) }
        }
        return discovered.sortedWith(compareBy({ it.id.lowercase(Locale.US) }, { it.name.lowercase(Locale.US) }, { it.packageName }))
    }

    fun evaluateTrust(context: Context, plugin: PluginInfo): PluginTrustStatus {
        val current = normalizeSha256(plugin.certSha256)
        if (current.isNotEmpty() && OFFICIAL_CERT_SHA256_ALLOWLIST.any { normalizeSha256(it) == current }) {
            return PluginTrustStatus.VERIFIED
        }
        val approved = prefs(context).getString("$KEY_APPROVED_PREFIX${plugin.packageName}", null)
            ?.let(::normalizeSha256)
        if (approved.isNullOrEmpty()) {
            return PluginTrustStatus.APPROVAL_REQUIRED
        }
        return if (current.isNotEmpty() && approved == current) {
            PluginTrustStatus.APPROVED
        } else {
            PluginTrustStatus.SIGNATURE_CHANGED
        }
    }

    fun approvePlugin(context: Context, plugin: PluginInfo): Boolean {
        val normalized = normalizeSha256(plugin.certSha256)
        if (normalized.isEmpty()) return false
        prefs(context).edit()
            .putString("$KEY_APPROVED_PREFIX${plugin.packageName}", normalized)
            .apply()
        return true
    }

    fun revokePlugin(context: Context, packageName: String) {
        if (packageName.isBlank()) return
        prefs(context).edit()
            .remove("$KEY_APPROVED_PREFIX$packageName")
            .apply()
    }

    fun getActivePackageForId(context: Context, id: String): String? {
        val key = id.trim().lowercase(Locale.US)
        if (key.isEmpty()) return null
        return prefs(context).getString("$KEY_ACTIVE_PREFIX$key", null)?.takeIf { it.isNotBlank() }
    }

    fun setActivePlugin(context: Context, id: String, packageName: String) {
        val key = id.trim().lowercase(Locale.US)
        if (key.isEmpty() || packageName.isBlank()) return
        prefs(context).edit()
            .putString("$KEY_ACTIVE_PREFIX$key", packageName)
            .apply()
    }

    /**
     * Selects the preferred plugin for [id]:
     * 1) User-selected active package (if still installed)
     * 2) Verified (official allowlist)
     * 3) User-approved
     * 4) First discovered
     *
     * Always prefers candidates whose native binary exists on disk when available.
     */
    fun selectPluginForId(
        context: Context,
        id: String,
        allPlugins: List<PluginInfo>
    ): PluginInfo? {
        val target = id.trim()
        if (target.isEmpty()) return null
        val matches = allPlugins.filter { it.id.equals(target, ignoreCase = true) }
        if (matches.isEmpty()) return null

        val pool = matches.filter { it.binaryExists }.ifEmpty { matches }
        val activePkg = getActivePackageForId(context, target)
        if (activePkg != null) {
            pool.firstOrNull { it.packageName == activePkg }?.let { return it }
        }
        pool.firstOrNull { evaluateTrust(context, it) == PluginTrustStatus.VERIFIED }?.let { return it }
        pool.firstOrNull { evaluateTrust(context, it) == PluginTrustStatus.APPROVED }?.let { return it }
        return pool.firstOrNull()
    }

    fun findPluginForId(context: Context, id: String): PluginInfo? {
        return selectPluginForId(context, id, discoverPlugins(context))
    }

    fun formatShortSha256(sha256: String): String {
        val clean = normalizeSha256(sha256)
        if (clean.isEmpty()) return "unavailable"
        if (clean.length <= 16) return clean
        return "${clean.take(8)}…${clean.takeLast(8)}"
    }

    fun normalizeSha256(raw: String): String {
        return raw.trim().replace(":", "").lowercase(Locale.US)
    }

    fun isSafeBinaryName(name: String): Boolean {
        if (name.isBlank() || name.contains("..") || name.contains('/') || name.contains('\\')) {
            return false
        }
        return SAFE_BINARY_NAME_REGEX.matches(name)
    }

    fun resolveSafeBinaryFile(nativeLibraryDir: String, binaryName: String): File? {
        if (nativeLibraryDir.isBlank() || !isSafeBinaryName(binaryName)) return null
        return try {
            val baseDir = File(nativeLibraryDir).canonicalFile
            val candidate = File(baseDir, binaryName).canonicalFile
            val prefix = baseDir.path.trimEnd(File.separatorChar) + File.separator
            if (!candidate.path.startsWith(prefix)) {
                Log.w(TAG, "Rejected plugin binary outside nativeLibraryDir: $binaryName")
                null
            } else {
                candidate
            }
        } catch (e: IOException) {
            Log.w(TAG, "Failed to canonicalize plugin binary path: $binaryName", e)
            null
        }
    }

    /**
     * Launches a trusted plugin binary directly from its APK `nativeLibraryDir` using
     * `ProcessBuilder` without calling `setExecutable(...)` or invoking a shell.
     *
     * Throws [PluginTrustException] if the plugin is unapproved or its signing certificate
     * changed since approval. Lets [IOException] / [SecurityException] propagate verbatim.
     */
    @Throws(IOException::class, SecurityException::class)
    fun launchPluginProcess(
        context: Context,
        plugin: PluginInfo,
        args: List<String>,
        workDir: File? = null
    ): Process {
        val trust = evaluateTrust(context, plugin)
        when (trust) {
            PluginTrustStatus.APPROVAL_REQUIRED -> {
                throw PluginTrustException(
                    errorCode = "plugin_approval_required",
                    pluginPackage = plugin.packageName,
                    certSha256 = plugin.certSha256,
                    message = "Plugin approval required for ${plugin.packageName} (sha256=${plugin.certSha256}). Approve it in Settings → Plugins."
                )
            }
            PluginTrustStatus.SIGNATURE_CHANGED -> {
                throw PluginTrustException(
                    errorCode = "plugin_signature_changed",
                    pluginPackage = plugin.packageName,
                    certSha256 = plugin.certSha256,
                    message = "Plugin signature changed for ${plugin.packageName} (sha256=${plugin.certSha256}). Re-approve it in Settings → Plugins."
                )
            }
            PluginTrustStatus.VERIFIED,
            PluginTrustStatus.APPROVED -> Unit
        }

        val safeBinary = resolveSafeBinaryFile(plugin.nativeLibraryDir, plugin.binaryName)
            ?: throw SecurityException("Invalid plugin binary path for ${plugin.packageName}: ${plugin.binaryName}")
        if (!safeBinary.exists() || !safeBinary.isFile) {
            throw IOException("Plugin binary not found at ${safeBinary.absolutePath}")
        }
        Log.i(
            TAG,
            "Launching ${trust.wireValue} plugin '${plugin.id}' (${plugin.packageName}, sha256=${plugin.certSha256}) from ${safeBinary.absolutePath}"
        )
        val command = ArrayList<String>(1 + args.size).apply {
            add(safeBinary.absolutePath)
            addAll(args)
        }
        val pb = ProcessBuilder(command).apply {
            if (workDir != null) {
                directory(workDir)
            }
            redirectErrorStream(true)
        }
        return pb.start()
    }

    private fun inspectPackage(pm: PackageManager, packageName: String): PluginInfo? {
        val appInfo = runCatching { getApplicationInfoCompat(pm, packageName) }.getOrNull() ?: return null
        val manifestRaw = runCatching {
            val assets = pm.getResourcesForApplication(appInfo).assets
            assets.open(MANIFEST_ASSET_PATH).use { stream ->
                val buf = ByteArray(MAX_MANIFEST_BYTES + 1)
                var total = 0
                while (total < buf.size) {
                    val read = stream.read(buf, total, buf.size - total)
                    if (read <= 0) break
                    total += read
                }
                if (total > MAX_MANIFEST_BYTES) {
                    throw IOException("Manifest exceeds $MAX_MANIFEST_BYTES bytes")
                }
                String(buf, 0, total, Charsets.UTF_8)
            }
        }.onFailure {
            Log.w(TAG, "Skipping $packageName: failed reading $MANIFEST_ASSET_PATH: ${it.message}")
        }.getOrNull() ?: return null

        val json = runCatching { JSONObject(manifestRaw) }.getOrNull() ?: run {
            Log.w(TAG, "Skipping $packageName: invalid JSON in $MANIFEST_ASSET_PATH")
            return null
        }

        val id = json.optString("id", "").trim()
        val binaryName = json.optString("binary", "").trim()
        if (id.isEmpty() || !isSafeBinaryName(binaryName)) {
            Log.w(TAG, "Skipping $packageName: missing id or unsafe binary name '$binaryName'")
            return null
        }

        val name = json.optString("name", id).trim().ifEmpty { id }
        val version = json.optString("version", "").trim()
        val defaultPort = if (json.has("defaultPort")) {
            json.optInt("defaultPort", -1).takeIf { it in 1024..65535 }
        } else {
            null
        }

        val nativeLibDir = appInfo.nativeLibraryDir.orEmpty()
        val safeBinary = resolveSafeBinaryFile(nativeLibDir, binaryName) ?: return null
        val binaryExists = safeBinary.exists() && safeBinary.isFile
        val certSha256 = computeSigningCertSha256(pm, packageName)

        return PluginInfo(
            packageName = packageName,
            id = id,
            name = name,
            version = version,
            binaryName = binaryName,
            defaultPort = defaultPort,
            nativeLibraryDir = nativeLibDir,
            binaryPath = safeBinary.absolutePath,
            certSha256 = certSha256,
            binaryExists = binaryExists
        )
    }

    private fun computeSigningCertSha256(pm: PackageManager, packageName: String): String {
        return try {
            val signatures: Array<out Signature>? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val pkgInfo = getPackageInfoSigningCompat(pm, packageName)
                val signingInfo = pkgInfo.signingInfo
                if (signingInfo != null) {
                    if (signingInfo.hasMultipleSigners()) {
                        signingInfo.apkContentsSigners
                    } else {
                        signingInfo.signingCertificateHistory
                    }
                } else {
                    null
                }
            } else {
                @Suppress("DEPRECATION")
                val pkgInfo = pm.getPackageInfo(packageName, PackageManager.GET_SIGNATURES)
                @Suppress("DEPRECATION")
                pkgInfo.signatures
            }
            val certBytes = signatures?.firstOrNull()?.toByteArray() ?: return ""
            val digest = MessageDigest.getInstance("SHA-256").digest(certBytes)
            buildString(digest.size * 2) {
                for (b in digest) {
                    append(String.format(Locale.US, "%02x", b))
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Unable to compute cert SHA-256 for $packageName", e)
            ""
        }
    }

    private fun queryServicesCompat(pm: PackageManager, intent: Intent) =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentServices(intent, PackageManager.ResolveInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentServices(intent, 0)
        }

    private fun queryActivitiesCompat(pm: PackageManager, intent: Intent) =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(intent, 0)
        }

    private fun queryReceiversCompat(pm: PackageManager, intent: Intent) =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryBroadcastReceivers(intent, PackageManager.ResolveInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.queryBroadcastReceivers(intent, 0)
        }

    private fun getApplicationInfoCompat(pm: PackageManager, packageName: String) =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.getApplicationInfo(packageName, 0)
        }

    private fun getPackageInfoSigningCompat(pm: PackageManager, packageName: String): PackageInfo =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(
                packageName,
                PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
            )
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        }
}
