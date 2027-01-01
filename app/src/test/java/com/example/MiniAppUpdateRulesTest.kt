package com.example

import com.example.update.DiffOptions
import com.example.update.ManifestSafetySnapshot
import com.example.update.MiniAppUpdateRules
import com.example.update.MiniAppUpdateSpec
import com.example.update.ReleaseAsset
import com.example.update.ReleaseInfo
import com.example.update.UpdateSafetyWarningType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class MiniAppUpdateRulesTest {

    @Test
    fun normalizeAndValidateRepo_strictOwnerRepoFormat() {
        assertEquals("owner/repo", MiniAppUpdateRules.normalizeRepo("  owner/repo  "))
        assertEquals("My-Org/app.v2_test", MiniAppUpdateRules.normalizeRepo("My-Org/app.v2_test"))
        assertTrue(MiniAppUpdateRules.isValidRepo("user/miniapp"))

        assertNull(MiniAppUpdateRules.normalizeRepo(null))
        assertNull(MiniAppUpdateRules.normalizeRepo(""))
        assertNull(MiniAppUpdateRules.normalizeRepo("https://github.com/owner/repo"))
        assertNull(MiniAppUpdateRules.normalizeRepo("owner/repo/extra"))
        assertNull(MiniAppUpdateRules.normalizeRepo("-bad/repo"))
        assertNull(MiniAppUpdateRules.normalizeRepo("owner/.."))
        assertNull(MiniAppUpdateRules.normalizeRepo("owner/bad..repo"))
        assertFalse(MiniAppUpdateRules.isValidRepo("just-one-segment"))
    }

    @Test
    fun isAllowedGitHubUrl_enforcesHttpsAndHostAllowlist() {
        assertTrue(MiniAppUpdateRules.isAllowedGitHubUrl("https://api.github.com/repos/a/b/releases", allowApiHost = true))
        assertFalse(MiniAppUpdateRules.isAllowedGitHubUrl("https://api.github.com/repos/a/b/releases", allowApiHost = false))

        assertTrue(MiniAppUpdateRules.isAllowedGitHubUrl("https://github.com/a/b/releases/download/v1/app.miniapp", allowApiHost = false))
        assertTrue(MiniAppUpdateRules.isAllowedGitHubUrl("https://objects.githubusercontent.com/github-production-release-asset/123", allowApiHost = false))
        assertTrue(MiniAppUpdateRules.isAllowedGitHubUrl("https://release-assets.githubusercontent.com:443/file.zip", allowApiHost = false))

        assertFalse(MiniAppUpdateRules.isAllowedGitHubUrl("http://github.com/a/b", allowApiHost = true))
        assertFalse(MiniAppUpdateRules.isAllowedGitHubUrl("https://evil.com/github.com", allowApiHost = true))
        assertFalse(MiniAppUpdateRules.isAllowedGitHubUrl("https://notgithubusercontent.com/file.zip", allowApiHost = true))
        assertFalse(MiniAppUpdateRules.isAllowedGitHubUrl("https://user:pass@github.com/a/b", allowApiHost = true))
        assertFalse(MiniAppUpdateRules.isAllowedGitHubUrl("https://github.com:8443/a/b", allowApiHost = true))
    }

    @Test
    fun versionExtractionComparisonAndUpdateAvailability() {
        assertEquals("1.2.3", MiniAppUpdateRules.extractVersionFromTag("v1.2.3", null))
        assertEquals("2.0.1", MiniAppUpdateRules.extractVersionFromTag("calc-v2.0.1", "calc-v"))
        assertEquals("0.9.0", MiniAppUpdateRules.extractVersionFromTag("notes-0.9.0", "notes-"))

        assertTrue(MiniAppUpdateRules.compareVersions("1.2.2", "1.2.10") < 0)
        assertTrue(MiniAppUpdateRules.compareVersions("1.0.0-rc.1", "1.0.0") < 0)
        assertEquals(0, MiniAppUpdateRules.compareVersions("v1.4.0", "1.4"))

        assertTrue(MiniAppUpdateRules.isUpdateAvailable("1.0.0", "1.0.1"))
        assertTrue(MiniAppUpdateRules.isUpdateAvailable(null, "1.0.0"))
        assertFalse(MiniAppUpdateRules.isUpdateAvailable("1.2.0", "1.2.0"))
        assertFalse(MiniAppUpdateRules.isUpdateAvailable("2.0.0", "1.9.9"))
        assertFalse(MiniAppUpdateRules.isUpdateAvailable("1.0.0", ""))
    }

    @Test
    fun selectBestRelease_handlesSingleAndMultiAppAndSkipsDraftPrerelease() {
        val releases = listOf(
            ReleaseInfo(
                tagName = "calc-v2.0.0",
                htmlUrl = "https://github.com/acme/apps/releases/tag/calc-v2.0.0",
                isDraft = true,
                isPrerelease = false,
                publishedAt = "2027-01-01T00:00:00Z",
                assets = listOf(ReleaseAsset("calc.miniapp", "https://github.com/acme/apps/releases/download/calc-v2.0.0/calc.miniapp", 1000))
            ),
            ReleaseInfo(
                tagName = "calc-v1.9.0-beta.1",
                htmlUrl = "https://github.com/acme/apps/releases/tag/calc-v1.9.0-beta.1",
                isDraft = false,
                isPrerelease = true,
                publishedAt = "2027-01-01T00:00:00Z",
                assets = listOf(ReleaseAsset("calc.miniapp", "https://github.com/acme/apps/releases/download/calc-v1.9.0-beta.1/calc.miniapp", 1000))
            ),
            ReleaseInfo(
                tagName = "calc-v1.2.0",
                htmlUrl = "https://github.com/acme/apps/releases/tag/calc-v1.2.0",
                isDraft = false,
                isPrerelease = false,
                publishedAt = "2026-12-01T00:00:00Z",
                assets = listOf(
                    ReleaseAsset("other.miniapp", "https://github.com/acme/apps/releases/download/calc-v1.2.0/other.miniapp", 500),
                    ReleaseAsset("calc.miniapp", "https://github.com/acme/apps/releases/download/calc-v1.2.0/calc.miniapp", 1234)
                )
            ),
            ReleaseInfo(
                tagName = "notes-v3.0.0",
                htmlUrl = "https://github.com/acme/apps/releases/tag/notes-v3.0.0",
                isDraft = false,
                isPrerelease = false,
                publishedAt = "2026-12-15T00:00:00Z",
                assets = listOf(ReleaseAsset("notes.zip", "https://github.com/acme/apps/releases/download/notes-v3.0.0/notes.zip", 2000))
            )
        )

        val multiMatch = MiniAppUpdateRules.selectBestRelease(
            releases,
            MiniAppUpdateSpec(repo = "acme/apps", version = "1.0.0", tagPrefix = "calc-v", asset = "calc.miniapp")
        )
        assertNotNull(multiMatch)
        assertEquals("1.2.0", multiMatch!!.version)
        assertEquals("calc.miniapp", multiMatch.asset.name)

        // Single-app repo fallback picks .miniapp/.zip asset on highest stable tag
        val singleMatch = MiniAppUpdateRules.selectBestRelease(
            listOf(
                ReleaseInfo(
                    tagName = "v1.1.0",
                    htmlUrl = "https://github.com/acme/single/releases/tag/v1.1.0",
                    isDraft = false,
                    isPrerelease = false,
                    publishedAt = "2026-12-20T00:00:00Z",
                    assets = listOf(ReleaseAsset("app.zip", "http://insecure.example/app.zip", 999))
                ),
                ReleaseInfo(
                    tagName = "v1.0.0",
                    htmlUrl = "https://github.com/acme/single/releases/tag/v1.0.0",
                    isDraft = false,
                    isPrerelease = false,
                    publishedAt = "2026-11-20T00:00:00Z",
                    assets = listOf(ReleaseAsset("app.miniapp", "https://objects.githubusercontent.com/app.miniapp", 888))
                )
            ),
            MiniAppUpdateSpec(repo = "acme/single", version = "0.9.0")
        )
        assertNotNull(singleMatch)
        assertEquals("1.0.0", singleMatch!!.version)
    }

    @Test
    fun validateStagedManifest_checksCaseInsensitiveRepoLockAndVirtualOrigin() {
        val installed = ManifestSafetySnapshot(repo = "Acme/Calculator", version = "1.0.0", virtualOrigin = false)

        // Same repo different case = clean
        val sameCaseInsensitive = ManifestSafetySnapshot(repo = "acme/calculator", version = "1.1.0", virtualOrigin = false)
        assertFalse(MiniAppUpdateRules.validateStagedManifest(installed, sameCaseInsensitive).hasWarnings)

        // Changed repo = REPO_CHANGED warning
        val changedRepo = MiniAppUpdateRules.validateStagedManifest(
            installed,
            ManifestSafetySnapshot(repo = "evil/fork", version = "1.1.0", virtualOrigin = false)
        )
        assertTrue(changedRepo.hasRepoLockIssue)
        assertTrue(changedRepo.warnings.any { it.type == UpdateSafetyWarningType.REPO_CHANGED })

        // Removed repo = REPO_REMOVED warning
        val removedRepo = MiniAppUpdateRules.validateStagedManifest(
            installed,
            ManifestSafetySnapshot(repo = null, version = "1.1.0", virtualOrigin = false)
        )
        assertTrue(removedRepo.hasRepoLockIssue)
        assertTrue(removedRepo.warnings.any { it.type == UpdateSafetyWarningType.REPO_REMOVED })

        // Flipped virtualOrigin = VIRTUAL_ORIGIN_CHANGED warning
        val flippedOrigin = MiniAppUpdateRules.validateStagedManifest(
            installed,
            ManifestSafetySnapshot(repo = "acme/calculator", version = "1.1.0", virtualOrigin = true)
        )
        assertFalse(flippedOrigin.hasRepoLockIssue)
        assertTrue(flippedOrigin.warnings.any { it.type == UpdateSafetyWarningType.VIRTUAL_ORIGIN_CHANGED })
    }

    @Test
    fun generateBoundedDiff_includesHeaderPermissionsLineDiffAndSkipsBinaryOrMinified() {
        val oldDir = Files.createTempDirectory("miniapp_diff_old").toFile()
        val newDir = Files.createTempDirectory("miniapp_diff_new").toFile()
        try {
            File(oldDir, "index.html").writeText("<html>\n<body>Old</body>\n</html>\n")
            File(newDir, "index.html").writeText("<html>\n<body>New</body>\n</html>\n")

            File(newDir, "added.js").writeText("console.log('hi');\n")
            File(oldDir, "removed.txt").writeText("bye\n")

            val minified = "var a=1;".repeat(200) // > 1024 chars single line
            File(newDir, "bundle.js").writeText(minified)

            File(newDir, "icon.png").writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x00, 0x01))

            val diff = MiniAppUpdateRules.generateBoundedDiff(
                oldDir = oldDir,
                newDir = newDir,
                appName = "DemoApp",
                oldVersion = "1.0.0",
                newVersion = "1.1.0",
                activePermissions = listOf("Files", "Network"),
                options = DiffOptions(maxTotalDiffBytes = 1024 * 1024)
            )

            assertTrue(diff.contains("App: DemoApp"))
            assertTrue(diff.contains("Version: 1.0.0 -> 1.1.0"))
            assertTrue(diff.contains("Active Permissions: Files, Network"))
            assertTrue(diff.contains("Review Instruction:"))
            assertTrue(diff.contains("Added (3):"))
            assertTrue(diff.contains("Removed (1): removed.txt"))
            assertTrue(diff.contains("Modified (1): index.html"))
            assertTrue(diff.contains("-<body>Old</body>"))
            assertTrue(diff.contains("+<body>New</body>"))
            assertTrue(diff.contains("+console.log('hi');"))
            assertTrue(diff.contains("bundle.js (minified/long line"))
            assertTrue(diff.contains("icon.png (binary file"))
            assertTrue(diff.contains("sha256="))
        } finally {
            oldDir.deleteRecursively()
            newDir.deleteRecursively()
        }
    }

    @Test
    fun generateBoundedDiff_respectsTotalSizeCap() {
        val oldDir = Files.createTempDirectory("miniapp_cap_old").toFile()
        val newDir = Files.createTempDirectory("miniapp_cap_new").toFile()
        try {
            val bigSafeText = (1..40).joinToString("\n") { "line_$it = 'hello world';" }
            File(newDir, "a.js").writeText(bigSafeText)
            File(newDir, "b.js").writeText(bigSafeText)
            val diff = MiniAppUpdateRules.generateBoundedDiff(
                oldDir = oldDir,
                newDir = newDir,
                appName = "CapTest",
                oldVersion = "1.0",
                newVersion = "2.0",
                activePermissions = emptyList(),
                options = DiffOptions(maxTotalDiffBytes = 600)
            )
            assertTrue(diff.contains("Diff output capped"))
        } finally {
            oldDir.deleteRecursively()
            newDir.deleteRecursively()
        }
    }
}
