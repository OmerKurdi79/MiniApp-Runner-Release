package com.example

import com.example.storage.MiniAppExportRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MiniAppExportRulesTest {

    @Test
    fun `static web app files and fonts are pre-checked by default`() {
        val allowedPaths = listOf(
            "index.html",
            "app.htm",
            "styles.css",
            "main.js",
            "mod.mjs",
            "engine.wasm",
            "logo.svg",
            "icon.png",
            "icon.webp",
            "fonts/inter.woff2",
            "fonts/mono.woff",
            "fonts/ui.ttf",
            "fonts/display.otf",
            "fonts/legacy.eot",
            "miniapp.json",
            "manifest.json"
        )

        allowedPaths.forEach { path ->
            val result = MiniAppExportRules.evaluateFile(path, sizeBytes = 128L)
            assertTrue("Expected defaultSelected=true for $path", result.defaultSelected)
            assertFalse("Expected isSensitive=false for $path", result.isSensitive)
        }
    }

    @Test
    fun `private and runtime files and directories are unchecked and flagged`() {
        val sensitivePaths = listOf(
            ".env",
            ".env.local",
            "certs/server.pem",
            "app.key",
            "release.jks",
            "data.db",
            "cache.sqlite3",
            "cache.sqlite-wal",
            "debug.log",
            "bot.py",
            "run.sh",
            "config.json",
            "user_chats.json",
            "nested/miniapp.json",
            "attachments/icon.svg",
            "responses/reply.html",
            "data/state.json",
            "cache/a.js",
            "logs/out.txt",
            "backups/b.zip",
            "uploads/photo.png",
            "auth_token.js",
            "secret.html",
            "cookies.txt",
            "credentials.json",
            "chat_history.json"
        )

        sensitivePaths.forEach { path ->
            val result = MiniAppExportRules.evaluateFile(path, sizeBytes = 256L)
            assertFalse("Expected defaultSelected=false for $path", result.defaultSelected)
            assertTrue("Expected isSensitive=true for $path", result.isSensitive)
        }

        // Non-sensitive non-allowlisted asset: unchecked, not flagged sensitive
        val optionalPng = MiniAppExportRules.evaluateFile("photo.png", sizeBytes = 512L)
        assertFalse(optionalPng.defaultSelected)
        assertFalse(optionalPng.isSensitive)
    }

    @Test
    fun `manifest exportInclude and exportExclude override defaults with exclude winning`() {
        val includedAsset = MiniAppExportRules.evaluateFile(
            relativePath = "assets/banner.png",
            sizeBytes = 100L,
            exportInclude = listOf("assets/*.png")
        )
        assertTrue(includedAsset.defaultSelected)
        assertFalse(includedAsset.isSensitive)

        val includedFolder = MiniAppExportRules.evaluateFile(
            relativePath = "docs/guide.md",
            sizeBytes = 100L,
            exportInclude = listOf("docs/")
        )
        assertTrue(includedFolder.defaultSelected)

        val excludedStatic = MiniAppExportRules.evaluateFile(
            relativePath = "internal.js",
            sizeBytes = 100L,
            exportExclude = listOf("internal.js")
        )
        assertFalse(excludedStatic.defaultSelected)
        assertTrue(excludedStatic.isSensitive)

        val conflict = MiniAppExportRules.evaluateFile(
            relativePath = "assets/secret_banner.png",
            sizeBytes = 100L,
            exportInclude = listOf("assets/*.png"),
            exportExclude = listOf("*secret*")
        )
        assertFalse(conflict.defaultSelected)
        assertTrue(conflict.isSensitive)
    }

    @Test
    fun `buildGroupRows groups nested files and sorts selected groups first`() {
        val files = listOf(
            MiniAppExportRules.evaluateFile("attachments/a.png", 10L),
            MiniAppExportRules.evaluateFile("attachments/b.png", 20L),
            MiniAppExportRules.evaluateFile("assets/app.css", 30L),
            MiniAppExportRules.evaluateFile("assets/extra.png", 40L),
            MiniAppExportRules.evaluateFile("index.html", 50L),
            MiniAppExportRules.evaluateFile(".env", 5L)
        )

        val rows = MiniAppExportRules.buildGroupRows(files)
        assertEquals(listOf("assets/", "index.html", "attachments/", ".env"), rows.map { it.displayName })

        val assets = rows[0]
        assertTrue(assets.isDirectory)
        assertEquals(2, assets.files.size)
        assertEquals(1, assets.defaultSelectedCount)
        assertEquals(70L, assets.totalBytes)
        assertEquals("1 skipped by default", assets.warningReason)
    }

    @Test
    fun `matchesManifestPattern handles exact, prefix, and glob patterns`() {
        assertTrue(MiniAppExportRules.matchesManifestPattern("docs/readme.md", "docs/"))
        assertTrue(MiniAppExportRules.matchesManifestPattern("docs/sub/a.md", "docs"))
        assertFalse(MiniAppExportRules.matchesManifestPattern("docs_backup/a.md", "docs/"))
        assertTrue(MiniAppExportRules.matchesManifestPattern("deep/path/script.py", "*.py"))
        assertTrue(MiniAppExportRules.matchesManifestPattern("a/b/c.js", "a/*/c.js"))
        assertTrue(MiniAppExportRules.matchesManifestPattern("v1.js", "v?.js"))
        assertFalse(MiniAppExportRules.matchesManifestPattern("v10.js", "v?.js"))
        assertTrue(MiniAppExportRules.matchesManifestPattern("./assets/logo.png", "assets/*.png"))
    }
}
