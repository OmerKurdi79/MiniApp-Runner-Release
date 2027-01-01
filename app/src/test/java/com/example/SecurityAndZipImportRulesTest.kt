package com.example

import com.example.bridge.BridgeAccessResult
import com.example.bridge.BridgePermissionDecision
import com.example.bridge.BridgePermissionGroup
import com.example.bridge.BridgeSecurityPolicy
import com.example.storage.MiniAppZipImportRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SecurityAndZipImportRulesTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    // =========================================================================
    // 1. BridgeSecurityPolicy — Origin Guard
    // =========================================================================

    @Test
    fun `isLocalBridgeOrigin allows only local file paths and active virtual origin`() {
        assertTrue(BridgeSecurityPolicy.isLocalBridgeOrigin("file:///storage/emulated/0/MiniApps/app/index.html"))
        assertTrue(BridgeSecurityPolicy.isLocalBridgeOrigin("file:///data/user/0/pkg/files/index.html?tab=1#top"))
        assertTrue(
            BridgeSecurityPolicy.isLocalBridgeOrigin(
                "https://miniapp.local/my_app/index.html",
                hasActiveVirtualOriginMapping = true
            )
        )

        // Virtual origin must fail closed when no active mapping exists
        assertFalse(
            BridgeSecurityPolicy.isLocalBridgeOrigin(
                "https://miniapp.local/my_app/index.html",
                hasActiveVirtualOriginMapping = false
            )
        )

        // Spoofed/non-standard virtual origin variants must be rejected even with mapping
        assertFalse(
            BridgeSecurityPolicy.isLocalBridgeOrigin(
                "https://miniapp.local:8443/my_app/index.html",
                hasActiveVirtualOriginMapping = true
            )
        )
        assertFalse(
            BridgeSecurityPolicy.isLocalBridgeOrigin(
                "https://user@miniapp.local/my_app/index.html",
                hasActiveVirtualOriginMapping = true
            )
        )

        // Remote, UNC-like file, and special schemes must always be rejected
        assertFalse(BridgeSecurityPolicy.isLocalBridgeOrigin("file://evil.com/share/index.html"))
        assertFalse(BridgeSecurityPolicy.isLocalBridgeOrigin("file:////evil.com/share/index.html"))
        assertFalse(BridgeSecurityPolicy.isLocalBridgeOrigin("file:///"))
        assertFalse(BridgeSecurityPolicy.isLocalBridgeOrigin("http://miniapp.local/app/index.html", true))
        assertFalse(BridgeSecurityPolicy.isLocalBridgeOrigin("http://127.0.0.1:8080/index.html", true))
        assertFalse(BridgeSecurityPolicy.isLocalBridgeOrigin("https://example.com/index.html", true))
        assertFalse(BridgeSecurityPolicy.isLocalBridgeOrigin("about:blank", true))
        assertFalse(BridgeSecurityPolicy.isLocalBridgeOrigin("data:text/html,<h1>hi</h1>", true))
        assertFalse(BridgeSecurityPolicy.isLocalBridgeOrigin("blob:https://miniapp.local/123", true))
        assertFalse(BridgeSecurityPolicy.isLocalBridgeOrigin("javascript:alert(1)", true))
        assertFalse(BridgeSecurityPolicy.isLocalBridgeOrigin("content://com.example.provider/index.html", true))
        assertFalse(BridgeSecurityPolicy.isLocalBridgeOrigin(null, true))
        assertFalse(BridgeSecurityPolicy.isLocalBridgeOrigin("   ", true))
    }

    // =========================================================================
    // 2. BridgeSecurityPolicy — Permission Evaluation & Labels
    // =========================================================================

    @Test
    fun `evaluatePermission always blocks remote origins and honors explicit deny`() {
        // Remote origin is blocked even when explicitly allowed AND global trust is ON
        assertEquals(
            BridgeAccessResult.DENY_REMOTE_ORIGIN,
            BridgeSecurityPolicy.evaluatePermission(
                isLocalOrigin = false,
                storedDecision = BridgePermissionDecision.ALLOW,
                trustLocalByDefault = true
            )
        )

        // Local UNSET with trust OFF -> prompt required
        assertEquals(
            BridgeAccessResult.PROMPT_REQUIRED,
            BridgeSecurityPolicy.evaluatePermission(
                isLocalOrigin = true,
                storedDecision = BridgePermissionDecision.UNSET,
                trustLocalByDefault = false
            )
        )

        // Local UNSET with trust ON -> allowed
        assertEquals(
            BridgeAccessResult.ALLOW,
            BridgeSecurityPolicy.evaluatePermission(
                isLocalOrigin = true,
                storedDecision = BridgePermissionDecision.UNSET,
                trustLocalByDefault = true
            )
        )

        // Explicit DENY overrides global trust ON
        assertEquals(
            BridgeAccessResult.DENY_EXPLICIT,
            BridgeSecurityPolicy.evaluatePermission(
                isLocalOrigin = true,
                storedDecision = BridgePermissionDecision.DENY,
                trustLocalByDefault = true
            )
        )

        // Explicit ALLOW overrides global trust OFF
        assertEquals(
            BridgeAccessResult.ALLOW,
            BridgeSecurityPolicy.evaluatePermission(
                isLocalOrigin = true,
                storedDecision = BridgePermissionDecision.ALLOW,
                trustLocalByDefault = false
            )
        )
    }

    @Test
    fun `permission keys, labels, and effective state match policy`() {
        assertEquals(
            "bridge_perm_app_123_shizuku",
            BridgeSecurityPolicy.decisionPrefKey("app_123", BridgePermissionGroup.SHIZUKU)
        )
        assertEquals(
            "bridge_perm_app_123_media",
            BridgeSecurityPolicy.decisionPrefKey("app_123", BridgePermissionGroup.MEDIA)
        )
        assertEquals(
            "bridge_perm_app_123_clipboard",
            BridgeSecurityPolicy.decisionPrefKey("app_123", BridgePermissionGroup.CLIPBOARD)
        )
        assertEquals("Media Library", BridgePermissionGroup.MEDIA.displayName)
        assertEquals("Clipboard", BridgePermissionGroup.CLIPBOARD.displayName)
        assertEquals(BridgePermissionGroup.MEDIA, BridgePermissionGroup.fromPrefSuffix("media"))
        assertEquals(BridgePermissionGroup.CLIPBOARD, BridgePermissionGroup.fromPrefSuffix("clipboard"))
        assertEquals(BridgePermissionGroup.CAMERA, BridgePermissionGroup.fromPrefSuffix("camera"))
        assertEquals(BridgePermissionGroup.MICROPHONE, BridgePermissionGroup.fromPrefSuffix("microphone"))
        assertEquals(BridgePermissionGroup.LOCATION, BridgePermissionGroup.fromPrefSuffix("location"))
        assertEquals(BridgePermissionGroup.NETWORK, BridgePermissionGroup.fromPrefSuffix("network"))
        assertEquals(BridgePermissionGroup.PLUGINS, BridgePermissionGroup.fromPrefSuffix("plugins"))
        assertEquals(
            "bridge_perm_app_123_plugins",
            BridgeSecurityPolicy.decisionPrefKey("app_123", BridgePermissionGroup.PLUGINS)
        )
        assertEquals("Plugins", BridgePermissionGroup.PLUGINS.displayName)
        assertFalse(BridgePermissionGroup.PLUGINS.defaultAllowWhenUnset)
        assertEquals(BridgePermissionGroup.APPS, BridgePermissionGroup.fromPrefSuffix("apps"))
        assertEquals(
            "bridge_perm_app_123_apps",
            BridgeSecurityPolicy.decisionPrefKey("app_123", BridgePermissionGroup.APPS)
        )
        assertEquals("Installed Apps", BridgePermissionGroup.APPS.displayName)
        assertFalse(BridgePermissionGroup.APPS.defaultAllowWhenUnset)
        assertTrue(BridgePermissionGroup.TERMUX.shortDescription.contains("daemon", ignoreCase = true))
        assertEquals(11, BridgePermissionGroup.entries.size)

        // WebView resource mapping
        assertEquals(
            BridgePermissionGroup.CAMERA,
            BridgeSecurityPolicy.mapWebPermissionResource(BridgeSecurityPolicy.WEB_RESOURCE_VIDEO_CAPTURE)
        )
        assertEquals(
            BridgePermissionGroup.MICROPHONE,
            BridgeSecurityPolicy.mapWebPermissionResource(BridgeSecurityPolicy.WEB_RESOURCE_AUDIO_CAPTURE)
        )
        assertNull(BridgeSecurityPolicy.mapWebPermissionResource("android.webkit.resource.PROTECTED_MEDIA_ID"))

        // NETWORK defaults to allow when UNSET, and blocks external http(s) when DENY
        assertTrue(BridgePermissionGroup.NETWORK.defaultAllowWhenUnset)
        assertEquals(
            BridgeAccessResult.ALLOW,
            BridgeSecurityPolicy.evaluatePermission(
                isLocalOrigin = true,
                storedDecision = BridgePermissionDecision.UNSET,
                trustLocalByDefault = false,
                defaultAllowWhenUnset = BridgePermissionGroup.NETWORK.defaultAllowWhenUnset
            )
        )
        assertEquals(
            "Offline only (blocked)",
            BridgeSecurityPolicy.formatPermissionStatusLabel(
                BridgePermissionDecision.DENY,
                trustLocalByDefault = true,
                group = BridgePermissionGroup.NETWORK
            )
        )
        assertTrue(
            BridgeSecurityPolicy.isEffectivelyAllowed(
                BridgePermissionDecision.UNSET,
                trustLocalByDefault = false,
                group = BridgePermissionGroup.NETWORK
            )
        )
        assertFalse(
            BridgeSecurityPolicy.isEffectivelyAllowed(
                BridgePermissionDecision.DENY,
                trustLocalByDefault = true,
                group = BridgePermissionGroup.NETWORK
            )
        )
        assertTrue(
            BridgeSecurityPolicy.shouldBlockExternalNetworkRequest(
                scheme = "https",
                host = "example.com",
                networkDecision = BridgePermissionDecision.DENY
            )
        )
        assertFalse(
            BridgeSecurityPolicy.shouldBlockExternalNetworkRequest(
                scheme = "https",
                host = BridgeSecurityPolicy.VIRTUAL_ORIGIN_HOST,
                networkDecision = BridgePermissionDecision.DENY
            )
        )
        assertFalse(
            BridgeSecurityPolicy.shouldBlockExternalNetworkRequest(
                scheme = "file",
                host = "",
                networkDecision = BridgePermissionDecision.DENY
            )
        )
        assertFalse(
            BridgeSecurityPolicy.shouldBlockExternalNetworkRequest(
                scheme = "https",
                host = "example.com",
                networkDecision = BridgePermissionDecision.UNSET
            )
        )
        assertEquals(
            "Ask on first use",
            BridgeSecurityPolicy.formatPermissionStatusLabel(BridgePermissionDecision.UNSET, false)
        )
        assertEquals(
            "Allowed by default",
            BridgeSecurityPolicy.formatPermissionStatusLabel(BridgePermissionDecision.UNSET, true)
        )
        assertEquals(
            "Blocked for this app",
            BridgeSecurityPolicy.formatPermissionStatusLabel(BridgePermissionDecision.DENY, true)
        )
        assertTrue(BridgeSecurityPolicy.isEffectivelyAllowed(BridgePermissionDecision.ALLOW, false))
        assertFalse(BridgeSecurityPolicy.isEffectivelyAllowed(BridgePermissionDecision.DENY, true))
        assertTrue(BridgeSecurityPolicy.isEffectivelyAllowed(BridgePermissionDecision.UNSET, true))
        assertFalse(BridgeSecurityPolicy.isEffectivelyAllowed(BridgePermissionDecision.UNSET, false))
    }

    // =========================================================================
    // 3. MiniAppZipImportRules — Zip-Slip, Metadata, Unwrap, & Naming
    // =========================================================================

    @Test
    fun `normalizeZipEntryPath blocks traversal, absolute paths, drive letters, null bytes, and macOS junk`() {
        // Unsafe paths rejected
        assertNull(MiniAppZipImportRules.normalizeZipEntryPath("../evil.sh"))
        assertNull(MiniAppZipImportRules.normalizeZipEntryPath("app/../../evil.sh"))
        assertNull(MiniAppZipImportRules.normalizeZipEntryPath("..\\evil.sh"))
        assertNull(MiniAppZipImportRules.normalizeZipEntryPath("/etc/passwd"))
        assertNull(MiniAppZipImportRules.normalizeZipEntryPath("C:/Windows/System32/cmd.exe"))
        assertNull(MiniAppZipImportRules.normalizeZipEntryPath("index.html\u0000.txt"))

        // macOS junk skipped
        assertNull(MiniAppZipImportRules.normalizeZipEntryPath("__MACOSX/._index.html"))
        assertNull(MiniAppZipImportRules.normalizeZipEntryPath("my_app/.DS_Store"))
        assertNull(MiniAppZipImportRules.normalizeZipEntryPath("my_app/._icon.png"))

        // Valid relative paths normalized
        assertEquals("index.html", MiniAppZipImportRules.normalizeZipEntryPath("./index.html"))
        assertEquals("app/js/main.js", MiniAppZipImportRules.normalizeZipEntryPath("app\\js\\main.js"))
        assertEquals("app/assets/", MiniAppZipImportRules.normalizeZipEntryPath("app/assets/"))
    }

    @Test
    fun `isSafeChildPath enforces strict canonical directory boundary`() {
        val root = tempFolder.newFolder("import_root")
        val sibling = tempFolder.newFolder("import_root2")

        assertTrue(MiniAppZipImportRules.isSafeChildPath(root, File(root, "index.html")))
        assertTrue(MiniAppZipImportRules.isSafeChildPath(root, File(root, "sub/app.js")))
        assertFalse(MiniAppZipImportRules.isSafeChildPath(root, root))
        assertFalse(MiniAppZipImportRules.isSafeChildPath(root, File(sibling, "evil.txt")))
        assertFalse(MiniAppZipImportRules.isSafeChildPath(root, File(root, "../import_root2/evil.txt")))
    }

    @Test
    fun `detectSingleTopLevelFolder and hasRootIndexHtml handle wrapped and flat packages`() {
        val wrapped = listOf("demo_app/", "demo_app/index.html", "demo_app/js/app.js")
        assertEquals("demo_app", MiniAppZipImportRules.detectSingleTopLevelFolder(wrapped))
        assertTrue(MiniAppZipImportRules.hasRootIndexHtml(wrapped, "demo_app"))
        assertFalse(MiniAppZipImportRules.hasRootIndexHtml(wrapped, null))

        val flat = listOf("index.html", "assets/logo.png")
        assertNull(MiniAppZipImportRules.detectSingleTopLevelFolder(flat))
        assertTrue(MiniAppZipImportRules.hasRootIndexHtml(flat, null))

        val multiTop = listOf("app_a/index.html", "app_b/index.html")
        assertNull(MiniAppZipImportRules.detectSingleTopLevelFolder(multiTop))
        assertFalse(MiniAppZipImportRules.hasRootIndexHtml(multiTop, null))
    }

    @Test
    fun `sanitizeFolderName, resolveUniqueDestinationDir, and shouldHandleViewIntent behave cleanly`() {
        assertEquals("My Weather App", MiniAppZipImportRules.sanitizeFolderName("My Weather App.miniapp"))
        assertEquals("Tool_1", MiniAppZipImportRules.sanitizeFolderName("Tool:1?.zip").replace(" ", "_"))
        assertEquals("miniapp", MiniAppZipImportRules.sanitizeFolderName("...zip"))

        val root = tempFolder.newFolder("apps")
        assertEquals("Demo", MiniAppZipImportRules.resolveUniqueDestinationDir(root, "Demo.zip").name)
        File(root, "Demo").mkdirs()
        assertEquals("Demo_2", MiniAppZipImportRules.resolveUniqueDestinationDir(root, "Demo.zip").name)
        File(root, "Demo_2").mkdirs()
        assertEquals("Demo_3", MiniAppZipImportRules.resolveUniqueDestinationDir(root, "Demo").name)

        assertTrue(MiniAppZipImportRules.shouldHandleViewIntent("application/zip", null))
        assertTrue(MiniAppZipImportRules.shouldHandleViewIntent("application/x-zip-compressed", null))
        assertTrue(MiniAppZipImportRules.shouldHandleViewIntent("application/octet-stream", "notes.miniapp"))
        assertTrue(MiniAppZipImportRules.shouldHandleViewIntent(null, "file:///tmp/app.zip?v=1"))
        assertFalse(MiniAppZipImportRules.shouldHandleViewIntent("application/pdf", "doc.pdf"))
        assertFalse(MiniAppZipImportRules.shouldHandleViewIntent("text/plain", "readme.txt"))
    }
}
