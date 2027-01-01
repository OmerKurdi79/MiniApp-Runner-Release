package com.example.bridge

import java.net.URI
import java.util.Locale

/**
 * Capability groups exposed to local MiniApps behind explicit permissions.
 * Remote/non-local origins are always blocked regardless of these settings.
 */
enum class BridgePermissionGroup(
    val prefSuffix: String,
    val displayName: String,
    val shortDescription: String,
    val defaultAllowWhenUnset: Boolean = false
) {
    FILES(
        prefSuffix = "files",
        displayName = "Files",
        shortDescription = "Read, write, list, move, and delete device files"
    ),
    MEDIA(
        prefSuffix = "media",
        displayName = "Media Library",
        shortDescription = "Read photos, videos, audio folders, and thumbnails"
    ),
    CLIPBOARD(
        prefSuffix = "clipboard",
        displayName = "Clipboard",
        shortDescription = "Read text copied to your device clipboard"
    ),
    CAMERA(
        prefSuffix = "camera",
        displayName = "Camera",
        shortDescription = "Use the device camera inside this MiniApp"
    ),
    MICROPHONE(
        prefSuffix = "microphone",
        displayName = "Microphone",
        shortDescription = "Use the device microphone inside this MiniApp"
    ),
    LOCATION(
        prefSuffix = "location",
        displayName = "Location",
        shortDescription = "Access your device location inside this MiniApp"
    ),
    NETWORK(
        prefSuffix = "network",
        displayName = "Network",
        shortDescription = "Allow internet requests (turn off for offline-only)",
        defaultAllowWhenUnset = true
    ),
    TERMUX(
        prefSuffix = "termux",
        displayName = "Termux",
        shortDescription = "Run silent shell commands and connect to the persistent Termux daemon"
    ),
    SHIZUKU(
        prefSuffix = "shizuku",
        displayName = "Shizuku",
        shortDescription = "Run elevated commands through Shizuku"
    ),
    PLUGINS(
        prefSuffix = "plugins",
        displayName = "Plugins",
        shortDescription = "Use installed headless plugins (e.g., TorrServer)"
    ),
    APPS(
        prefSuffix = "apps",
        displayName = "Installed Apps",
        shortDescription = "Read installed app names, icons, metadata, and open apps"
    );

    companion object {
        fun fromPrefSuffix(raw: String?): BridgePermissionGroup? =
            entries.firstOrNull { it.prefSuffix.equals(raw, ignoreCase = true) }
    }
}

enum class BridgePermissionDecision {
    UNSET,
    ALLOW,
    DENY;

    companion object {
        fun fromStored(raw: String?): BridgePermissionDecision = when (raw?.lowercase(Locale.US)) {
            "allow" -> ALLOW
            "deny" -> DENY
            else -> UNSET
        }
    }

    fun toStoredValue(): String? = when (this) {
        ALLOW -> "allow"
        DENY -> "deny"
        UNSET -> null
    }
}

enum class BridgeAccessResult {
    ALLOW,
    DENY_REMOTE_ORIGIN,
    DENY_EXPLICIT,
    PROMPT_REQUIRED
}

/**
 * Pure, framework-free origin classification and permission decision rules.
 * Kept isolated from Android APIs so every edge case is trivial to audit and unit-test.
 */
object BridgeSecurityPolicy {
    const val VIRTUAL_ORIGIN_HOST = "miniapp.local"

    /**
     * Returns true ONLY for genuinely local MiniApp origins:
     * - `file://` URLs with no remote host (or `localhost`? No: fail closed on any non-empty host)
     * - `https://miniapp.local/...` ONLY when [hasActiveVirtualOriginMapping] is true
     *
     * Always returns false for `http://`, arbitrary `https://`, `about:`, `data:`, `blob:`,
     * `javascript:`, `content:`, blank, or malformed URLs.
     */
    fun isLocalBridgeOrigin(
        rawWebViewUrl: String?,
        hasActiveVirtualOriginMapping: Boolean = false
    ): Boolean {
        val trimmed = rawWebViewUrl?.trim().orEmpty()
        if (trimmed.isEmpty()) return false

        val lower = trimmed.lowercase(Locale.US)
        if (lower.startsWith("about:") ||
            lower.startsWith("data:") ||
            lower.startsWith("blob:") ||
            lower.startsWith("javascript:") ||
            lower.startsWith("content:")
        ) {
            return false
        }

        val schemeSep = trimmed.indexOf("://")
        if (schemeSep <= 0) return false
        val scheme = trimmed.substring(0, schemeSep).lowercase(Locale.US)

        return when (scheme) {
            "file" -> {
                val afterScheme = trimmed.substring(schemeSep + 3)
                val beforeQueryOrHash = afterScheme.substringBefore('?').substringBefore('#')
                // Must start with a single '/' (local path) so file://host/share and file:////host/share are rejected
                beforeQueryOrHash.startsWith("/") &&
                    !beforeQueryOrHash.startsWith("//") &&
                    beforeQueryOrHash.length > 1
            }
            "https" -> {
                if (!hasActiveVirtualOriginMapping) return false
                val host = extractHost(trimmed) ?: return false
                host.equals(VIRTUAL_ORIGIN_HOST, ignoreCase = true)
            }
            else -> false
        }
    }

    private fun extractHost(url: String): String? {
        return try {
            val uri = URI(url)
            if (uri.userInfo != null) return null
            if (uri.port != -1 && uri.port != 443) return null
            uri.host?.takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            // Fallback for unescaped query/fragment chars after path
            val authority = url.substringAfter("://")
                .substringBefore('/')
                .substringBefore('?')
                .substringBefore('#')
            if (authority.contains('@') || authority.contains(':')) return null
            authority.takeIf { it.isNotBlank() }
        }
    }

    const val WEB_RESOURCE_VIDEO_CAPTURE = "android.webkit.resource.VIDEO_CAPTURE"
    const val WEB_RESOURCE_AUDIO_CAPTURE = "android.webkit.resource.AUDIO_CAPTURE"

    fun mapWebPermissionResource(resource: String?): BridgePermissionGroup? = when (resource) {
        WEB_RESOURCE_VIDEO_CAPTURE -> BridgePermissionGroup.CAMERA
        WEB_RESOURCE_AUDIO_CAPTURE -> BridgePermissionGroup.MICROPHONE
        else -> null
    }

    /**
     * Evaluates whether an external `http://` or `https://` request should be blocked
     * because the MiniApp's `NETWORK` permission is explicitly set to `DENY`.
     * Local virtual origin (`miniapp.local`) and non-http(s) local schemes are never blocked.
     */
    fun shouldBlockExternalNetworkRequest(
        scheme: String?,
        host: String?,
        networkDecision: BridgePermissionDecision,
        localVirtualHost: String = VIRTUAL_ORIGIN_HOST
    ): Boolean {
        if (networkDecision != BridgePermissionDecision.DENY) return false
        val normScheme = scheme?.trim()?.lowercase(Locale.US).orEmpty()
        if (normScheme != "http" && normScheme != "https") return false
        val normHost = host?.trim()?.lowercase(Locale.US).orEmpty()
        if (normScheme == "https" && normHost == localVirtualHost.lowercase(Locale.US)) {
            return false
        }
        return true
    }

    /**
     * Evaluates whether a sensitive bridge call may proceed.
     * Remote origins are ALWAYS denied regardless of [trustLocalByDefault] or [storedDecision].
     */
    fun evaluatePermission(
        isLocalOrigin: Boolean,
        storedDecision: BridgePermissionDecision,
        trustLocalByDefault: Boolean,
        defaultAllowWhenUnset: Boolean = false
    ): BridgeAccessResult {
        if (!isLocalOrigin) return BridgeAccessResult.DENY_REMOTE_ORIGIN
        return when (storedDecision) {
            BridgePermissionDecision.ALLOW -> BridgeAccessResult.ALLOW
            BridgePermissionDecision.DENY -> BridgeAccessResult.DENY_EXPLICIT
            BridgePermissionDecision.UNSET -> {
                if (trustLocalByDefault || defaultAllowWhenUnset) BridgeAccessResult.ALLOW
                else BridgeAccessResult.PROMPT_REQUIRED
            }
        }
    }

    fun decisionPrefKey(storageId: String, group: BridgePermissionGroup): String {
        val safeId = storageId.trim().ifBlank { "default_app" }
        return "bridge_perm_${safeId}_${group.prefSuffix}"
    }

    fun formatPermissionStatusLabel(
        decision: BridgePermissionDecision,
        trustLocalByDefault: Boolean,
        group: BridgePermissionGroup? = null
    ): String = when (decision) {
        BridgePermissionDecision.ALLOW -> "Allowed for this app"
        BridgePermissionDecision.DENY -> {
            if (group == BridgePermissionGroup.NETWORK) "Offline only (blocked)"
            else "Blocked for this app"
        }
        BridgePermissionDecision.UNSET -> {
            if (trustLocalByDefault || group?.defaultAllowWhenUnset == true) "Allowed by default"
            else "Ask on first use"
        }
    }

    fun isEffectivelyAllowed(
        decision: BridgePermissionDecision,
        trustLocalByDefault: Boolean,
        group: BridgePermissionGroup? = null
    ): Boolean = when (decision) {
        BridgePermissionDecision.ALLOW -> true
        BridgePermissionDecision.DENY -> false
        BridgePermissionDecision.UNSET -> trustLocalByDefault || (group?.defaultAllowWhenUnset == true)
    }
}
