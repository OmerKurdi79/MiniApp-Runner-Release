package com.example.update

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.core.content.FileProvider
import com.example.bridge.BridgePermissionDecision
import com.example.bridge.BridgePermissionGroup
import com.example.bridge.BridgePermissionManager
import com.example.bridge.BridgeSecurityPolicy
import com.example.manifest.MiniAppManifestConfig
import com.example.manifest.MiniAppManifestLoader
import com.example.model.MiniAppItem
import com.example.storage.MiniAppZipImporter
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.URI
import java.util.Locale
import java.util.concurrent.TimeUnit

data class UpdateCandidate(
    val app: MiniAppItem,
    val spec: MiniAppUpdateSpec,
    val match: MatchedRelease,
    val installedVersion: String?,
    val isStaged: Boolean = false,
    val stagedVersion: String? = null
)

data class UpdateCheckSummary(
    val updatableAppCount: Int = 0,
    val updates: List<UpdateCandidate> = emptyList(),
    val errors: List<String> = emptyList()
)

data class StageUpdateResult(
    val success: Boolean,
    val stagedRootDir: File? = null,
    val message: String = "",
    val safetyReport: StagedSafetyReport = StagedSafetyReport()
)

data class DiffShareResult(
    val success: Boolean,
    val shareIntent: Intent? = null,
    val diffFile: File? = null,
    val message: String = ""
)

data class ApplyUpdateResult(
    val success: Boolean,
    val message: String = "",
    val safetyReport: StagedSafetyReport = StagedSafetyReport(),
    val needsConfirmation: Boolean = false
)

/**
 * Lightweight, serverless GitHub Releases updater for optional third-party MiniApps.
 * - Zero new dependencies (reuses bundled OkHttp, ZipInputStream, and FileProvider).
 * - Zero network overhead when no installed MiniApp declares a valid `repo` in `miniapp.json`.
 * - Caches both `ETag` and compact parsed release JSON per repo so `304 Not Modified` works seamlessly.
 * - Enforces HTTPS-only requests with manual redirect verification (max 5 hops).
 */
object MiniAppUpdater {
    private const val TAG = "MiniAppUpdater"
    const val PREFS_NAME = "miniapp_updates_prefs"
    private const val DIFF_CACHE_DIR = "miniapp_diffs"
    private const val STAGED_META_FILE = ".staged_meta.json"
    private const val MAX_DOWNLOAD_BYTES = 150L * 1024L * 1024L
    private const val MAX_DIFF_AGE_MS = 24L * 3600_000L
    private const val STREAM_BUFFER_BYTES = 32 * 1024
    private const val USER_AGENT = "MiniAppRunner-Updater"

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .callTimeout(90, TimeUnit.SECONDS)
            .build()
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun repoCacheKey(repo: String): String =
        repo.trim().lowercase(Locale.US).replace(Regex("[^a-z0-9._-]"), "_")

    private fun safeStorageKey(storageId: String): String =
        storageId.trim().replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "app" }.take(64)

    fun readUpdateSpec(app: MiniAppItem): MiniAppUpdateSpec? {
        if (!app.isFolderApp || app.appRootPath.isBlank()) return null
        val appDir = File(app.appRootPath)
        val manifest = MiniAppManifestLoader.parseManifestFromDir(appDir) ?: return null
        val repo = MiniAppUpdateRules.normalizeRepo(manifest.repo) ?: return null
        return MiniAppUpdateSpec(
            repo = repo,
            version = manifest.version,
            tagPrefix = manifest.tagPrefix,
            asset = manifest.asset
        )
    }

    fun countUpdatableApps(apps: List<MiniAppItem>): Int {
        var count = 0
        for (app in apps) {
            if (readUpdateSpec(app) != null) count++
        }
        return count
    }

    fun checkUpdatesForApps(
        context: Context,
        apps: List<MiniAppItem>,
        forceFresh: Boolean = false
    ): UpdateCheckSummary {
        val targets = apps.mapNotNull { app ->
            readUpdateSpec(app)?.let { spec -> app to spec }
        }
        if (targets.isEmpty()) {
            return UpdateCheckSummary(updatableAppCount = 0, updates = emptyList(), errors = emptyList())
        }

        val releasesByRepo = mutableMapOf<String, List<ReleaseInfo>>()
        val errors = mutableListOf<String>()
        val updates = mutableListOf<UpdateCandidate>()

        for ((app, spec) in targets) {
            val repoLower = spec.repo.lowercase(Locale.US)
            val releases = releasesByRepo.getOrPut(repoLower) {
                try {
                    fetchReleasesForRepo(context, spec.repo, forceFresh = forceFresh)
                } catch (e: Exception) {
                    Log.w(TAG, "Failed checking releases for ${spec.repo}: ${e.message}")
                    errors.add("${app.title}: ${e.message ?: "Network error"}")
                    emptyList()
                }
            }
            if (releases.isEmpty()) continue

            val matched = MiniAppUpdateRules.selectBestRelease(releases, spec) ?: continue
            if (MiniAppUpdateRules.isUpdateAvailable(spec.version, matched.version)) {
                val stagedMeta = readStagedMeta(app)
                val isStaged = stagedMeta != null &&
                    stagedMeta.repo.equals(spec.repo, ignoreCase = true) &&
                    MiniAppUpdateRules.compareVersions(stagedMeta.version, matched.version) == 0 &&
                    stagedMeta.rootDir.isDirectory
                updates.add(
                    UpdateCandidate(
                        app = app,
                        spec = spec,
                        match = matched,
                        installedVersion = spec.version,
                        isStaged = isStaged,
                        stagedVersion = if (isStaged) stagedMeta?.version else null
                    )
                )
            }
        }

        return UpdateCheckSummary(
            updatableAppCount = targets.size,
            updates = updates.sortedBy { it.app.title.lowercase(Locale.US) },
            errors = errors
        )
    }

    fun checkSingleAppUpdate(
        context: Context,
        app: MiniAppItem,
        forceFresh: Boolean = true
    ): Result<UpdateCandidate?> {
        val spec = readUpdateSpec(app)
            ?: return Result.success(null)
        return try {
            val releases = fetchReleasesForRepo(context, spec.repo, forceFresh = forceFresh)
            val matched = MiniAppUpdateRules.selectBestRelease(releases, spec)
            if (matched != null && MiniAppUpdateRules.isUpdateAvailable(spec.version, matched.version)) {
                val stagedMeta = readStagedMeta(app)
                val isStaged = stagedMeta != null &&
                    stagedMeta.repo.equals(spec.repo, ignoreCase = true) &&
                    MiniAppUpdateRules.compareVersions(stagedMeta.version, matched.version) == 0 &&
                    stagedMeta.rootDir.isDirectory
                Result.success(
                    UpdateCandidate(
                        app = app,
                        spec = spec,
                        match = matched,
                        installedVersion = spec.version,
                        isStaged = isStaged,
                        stagedVersion = if (isStaged) stagedMeta?.version else null
                    )
                )
            } else {
                Result.success(null)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun stageUpdate(context: Context, candidate: UpdateCandidate): StageUpdateResult {
        val appDir = File(candidate.app.appRootPath)
        if (!appDir.exists() || !appDir.isDirectory) {
            return StageUpdateResult(false, message = "Installed app folder not found.")
        }

        // Reuse existing valid staged extraction without re-downloading
        val existing = readStagedMeta(candidate.app)
        if (existing != null &&
            existing.repo.equals(candidate.spec.repo, ignoreCase = true) &&
            MiniAppUpdateRules.compareVersions(existing.version, candidate.match.version) == 0 &&
            existing.rootDir.isDirectory
        ) {
            val safety = buildSafetyReport(appDir, existing.rootDir)
            return StageUpdateResult(
                success = true,
                stagedRootDir = existing.rootDir,
                message = "Update already downloaded",
                safetyReport = safety
            )
        }

        val stageContainer = getStageContainerDir(appDir, candidate.app.storageId)
        runCatching { stageContainer.deleteRecursively() }
        if (!stageContainer.mkdirs()) {
            return StageUpdateResult(false, message = "Could not create staging folder.")
        }

        val archiveFile = File(stageContainer, "download.zip")
        val extractDir = File(stageContainer, "extracted").apply { mkdirs() }

        return try {
            val downloadUrl = candidate.match.asset.downloadUrl
            executeGitHubGet(
                initialUrl = downloadUrl,
                allowApiHost = false,
                extraHeaders = mapOf("Accept" to "application/octet-stream")
            ).use { response ->
                if (!response.isSuccessful) {
                    runCatching { stageContainer.deleteRecursively() }
                    return StageUpdateResult(false, message = "Download failed (HTTP ${response.code}).")
                }
                val body = response.body ?: run {
                    runCatching { stageContainer.deleteRecursively() }
                    return StageUpdateResult(false, message = "Empty download response.")
                }
                val declaredLen = body.contentLength()
                if (declaredLen > MAX_DOWNLOAD_BYTES) {
                    runCatching { stageContainer.deleteRecursively() }
                    return StageUpdateResult(false, message = "Release asset exceeds 150 MB safety limit.")
                }
                val buffer = ByteArray(STREAM_BUFFER_BYTES)
                var downloaded = 0L
                body.byteStream().use { input ->
                    FileOutputStream(archiveFile).use { output ->
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            downloaded += read
                            if (downloaded > MAX_DOWNLOAD_BYTES) {
                                throw IllegalStateException("Release asset exceeds 150 MB safety limit.")
                            }
                            output.write(buffer, 0, read)
                        }
                    }
                }
            }

            val extracted = FileInputStream(archiveFile).use { fis ->
                MiniAppZipImporter.extractArchiveStreamToDir(
                    inputStream = fis,
                    extractRootDir = extractDir,
                    archiveNameHint = candidate.match.asset.name
                )
            }
            runCatching { archiveFile.delete() }

            if (!extracted.success || extracted.appRootDir == null) {
                runCatching { stageContainer.deleteRecursively() }
                return StageUpdateResult(false, message = extracted.errorMessage.ifBlank { "Invalid update archive." })
            }

            val relativeRoot = extracted.appRootDir.relativeTo(stageContainer).path.replace(File.separatorChar, '/')
            val meta = JSONObject().apply {
                put("repo", candidate.spec.repo)
                put("tagName", candidate.match.tagName)
                put("version", candidate.match.version)
                put("relativeRoot", relativeRoot)
                put("stagedAtMs", System.currentTimeMillis())
            }
            File(stageContainer, STAGED_META_FILE).writeText(meta.toString(), Charsets.UTF_8)

            val safety = buildSafetyReport(appDir, extracted.appRootDir)
            StageUpdateResult(
                success = true,
                stagedRootDir = extracted.appRootDir,
                message = "Downloaded ${candidate.match.version}",
                safetyReport = safety
            )
        } catch (e: Exception) {
            Log.w(TAG, "Failed staging update for ${candidate.app.title}", e)
            runCatching { stageContainer.deleteRecursively() }
            StageUpdateResult(false, message = e.message ?: "Download failed.")
        }
    }

    fun buildAndShareDiff(context: Context, candidate: UpdateCandidate): DiffShareResult {
        val stageResult = stageUpdate(context, candidate)
        val stagedRoot = stageResult.stagedRootDir
        if (!stageResult.success || stagedRoot == null) {
            return DiffShareResult(false, message = stageResult.message.ifBlank { "Could not prepare diff." })
        }

        return try {
            val appDir = File(candidate.app.appRootPath)
            val trustLocalByDefault = BridgePermissionManager.isTrustLocalByDefault(context)
            val decisions = BridgePermissionManager.getAllDecisions(context, candidate.app.storageId)
            val activePermissions = BridgePermissionGroup.entries
                .filter { group ->
                    val decision = decisions[group] ?: BridgePermissionDecision.UNSET
                    BridgeSecurityPolicy.isEffectivelyAllowed(decision, trustLocalByDefault, group)
                }
                .map { it.displayName }

            val diffText = MiniAppUpdateRules.generateBoundedDiff(
                oldDir = appDir,
                newDir = stagedRoot,
                appName = candidate.app.title,
                oldVersion = candidate.installedVersion,
                newVersion = candidate.match.version,
                activePermissions = activePermissions
            )

            cleanupOldDiffFiles(context)
            val diffDir = File(context.cacheDir, DIFF_CACHE_DIR).apply { mkdirs() }
            val safeApp = candidate.app.title.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "miniapp" }.take(32)
            val oldVer = (candidate.installedVersion ?: "old").replace(Regex("[^A-Za-z0-9._-]"), "_")
            val newVer = candidate.match.version.replace(Regex("[^A-Za-z0-9._-]"), "_")
            val diffFile = File(diffDir, "${safeApp}_${oldVer}_to_${newVer}.diff.txt")
            diffFile.writeText(diffText, Charsets.UTF_8)

            val uri: Uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                diffFile
            )
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, "MiniApp Update Diff: ${candidate.app.title} ($oldVer -> $newVer)")
                clipData = ClipData.newRawUri("MiniApp Diff", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(sendIntent, "Share Update Diff").apply {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            DiffShareResult(
                success = true,
                shareIntent = chooser,
                diffFile = diffFile,
                message = "Diff ready to share"
            )
        } catch (e: Exception) {
            Log.w(TAG, "Failed generating diff for ${candidate.app.title}", e)
            DiffShareResult(false, message = e.message ?: "Could not generate diff.")
        }
    }

    fun applyUpdate(
        context: Context,
        candidate: UpdateCandidate,
        allowRepoWarning: Boolean = false,
        allowOriginWarning: Boolean = false
    ): ApplyUpdateResult {
        val stageResult = stageUpdate(context, candidate)
        val stagedRoot = stageResult.stagedRootDir
        if (!stageResult.success || stagedRoot == null) {
            return ApplyUpdateResult(false, message = stageResult.message.ifBlank { "Update staging failed." })
        }

        val appDir = File(candidate.app.appRootPath)
        val safety = buildSafetyReport(appDir, stagedRoot)
        val hasOriginWarning = safety.warnings.any { it.type == UpdateSafetyWarningType.VIRTUAL_ORIGIN_CHANGED }
        if ((safety.hasRepoLockIssue && !allowRepoWarning) || (hasOriginWarning && !allowOriginWarning)) {
            return ApplyUpdateResult(
                success = false,
                message = "Review update warnings before applying.",
                safetyReport = safety,
                needsConfirmation = true
            )
        }

        val stageContainer = getStageContainerDir(appDir, candidate.app.storageId)
        val metaFile = File(stageContainer, STAGED_META_FILE)
        val swapped = MiniAppZipImporter.applyStagedUpdate(appDir, stagedRoot)
        if (!swapped) {
            return ApplyUpdateResult(
                success = false,
                message = "Update failed. Previous version restored.",
                safetyReport = safety
            )
        }

        runCatching { metaFile.delete() }
        runCatching { stageContainer.deleteRecursively() }
        return ApplyUpdateResult(
            success = true,
            message = "Updated ${candidate.app.title} to ${candidate.match.version}",
            safetyReport = safety
        )
    }

    fun openReleaseNotes(context: Context, rawUrl: String?): Boolean {
        if (!MiniAppUpdateRules.isAllowedGitHubUrl(rawUrl, allowApiHost = false)) return false
        return try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(rawUrl)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun cleanupStaleArtifacts(context: Context, rootDirPath: String) {
        MiniAppZipImporter.cleanupStaleTempDirs(rootDirPath)
        cleanupOldDiffFiles(context)
    }

    private fun cleanupOldDiffFiles(context: Context) {
        try {
            val diffDir = File(context.cacheDir, DIFF_CACHE_DIR)
            if (!diffDir.exists() || !diffDir.isDirectory) return
            val cutoff = System.currentTimeMillis() - MAX_DIFF_AGE_MS
            diffDir.listFiles()?.forEach { file ->
                if (file.isFile && file.lastModified() < cutoff) {
                    runCatching { file.delete() }
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun getStageContainerDir(appDir: File, storageId: String): File {
        val parent = appDir.parentFile ?: appDir
        return File(parent, "${MiniAppZipImporter.STAGING_PREFIX}upd_${safeStorageKey(storageId)}")
    }

    private data class StagedMeta(
        val repo: String,
        val version: String,
        val rootDir: File
    )

    private fun readStagedMeta(app: MiniAppItem): StagedMeta? {
        if (!app.isFolderApp || app.appRootPath.isBlank()) return null
        val appDir = File(app.appRootPath)
        val stageContainer = getStageContainerDir(appDir, app.storageId)
        val metaFile = File(stageContainer, STAGED_META_FILE)
        if (!metaFile.isFile) return null
        return try {
            val json = JSONObject(metaFile.readText(Charsets.UTF_8))
            val repo = json.optString("repo", "").trim()
            val version = json.optString("version", "").trim()
            val rel = json.optString("relativeRoot", "").trim()
            if (repo.isEmpty() || version.isEmpty() || rel.isEmpty()) return null
            val rootDir = File(stageContainer, rel).canonicalFile
            val containerCanon = stageContainer.canonicalFile
            if (!rootDir.path.startsWith(containerCanon.path + File.separator) || !rootDir.isDirectory) {
                return null
            }
            StagedMeta(repo = repo, version = version, rootDir = rootDir)
        } catch (_: Exception) {
            null
        }
    }

    private fun buildSafetyReport(installedDir: File, stagedDir: File): StagedSafetyReport {
        val installed = MiniAppManifestLoader.parseManifestFromDir(installedDir).toSnapshot()
        val staged = MiniAppManifestLoader.parseManifestFromDir(stagedDir).toSnapshot()
        return MiniAppUpdateRules.validateStagedManifest(installed, staged)
    }

    private fun MiniAppManifestConfig?.toSnapshot(): ManifestSafetySnapshot = ManifestSafetySnapshot(
        repo = this?.repo,
        version = this?.version,
        virtualOrigin = this?.virtualOrigin == true
    )

    private fun fetchReleasesForRepo(
        context: Context,
        normalizedRepo: String,
        forceFresh: Boolean
    ): List<ReleaseInfo> {
        val sp = prefs(context)
        val keySuffix = repoCacheKey(normalizedRepo)
        val etagKey = "etag_$keySuffix"
        val cacheKey = "releases_json_$keySuffix"
        val fetchedAtKey = "fetched_at_$keySuffix"

        val cachedEtag = if (forceFresh) null else sp.getString(etagKey, null)?.takeIf { it.isNotBlank() }
        val cachedJson = sp.getString(cacheKey, null)?.takeIf { it.isNotBlank() }
        val apiUrl = "https://api.github.com/repos/$normalizedRepo/releases?per_page=20"

        val headers = mutableMapOf(
            "Accept" to "application/vnd.github+json",
            "X-GitHub-Api-Version" to "2022-11-28"
        )
        if (cachedEtag != null && cachedJson != null) {
            headers["If-None-Match"] = cachedEtag
        }

        val response = executeGitHubGet(
            initialUrl = apiUrl,
            allowApiHost = true,
            extraHeaders = headers
        )

        response.use { res ->
            if (res.code == 304) {
                if (cachedJson != null) {
                    return parseCompactReleasesJson(cachedJson)
                }
                // Fallback if cache was evicted between ETag save and 304
                return fetchReleasesForRepo(context, normalizedRepo, forceFresh = true)
            }
            if (!res.isSuccessful) {
                throw IllegalStateException("GitHub returned HTTP ${res.code}")
            }
            val bodyText = res.body?.string().orEmpty()
            val releases = parseGitHubReleasesResponse(bodyText)
            val newEtag = res.header("ETag")?.trim().orEmpty()
            val compactJson = serializeCompactReleasesJson(releases)
            sp.edit()
                .apply {
                    if (newEtag.isNotEmpty()) putString(etagKey, newEtag) else remove(etagKey)
                    putString(cacheKey, compactJson)
                    putLong(fetchedAtKey, System.currentTimeMillis())
                }
                .apply()
            return releases
        }
    }

    private fun executeGitHubGet(
        initialUrl: String,
        allowApiHost: Boolean,
        extraHeaders: Map<String, String>
    ): Response {
        var currentUrl = initialUrl
        var sendConditionalHeaders = true

        for (hop in 0..MiniAppUpdateRules.MAX_REDIRECT_HOPS) {
            if (!MiniAppUpdateRules.isAllowedGitHubUrl(currentUrl, allowApiHost = allowApiHost)) {
                throw SecurityException("Blocked non-GitHub or insecure redirect URL.")
            }

            val reqBuilder = Request.Builder()
                .url(currentUrl)
                .get()
                .header("User-Agent", USER_AGENT)
            for ((k, v) in extraHeaders) {
                if (!sendConditionalHeaders && k.equals("If-None-Match", ignoreCase = true)) continue
                reqBuilder.header(k, v)
            }

            val response = client.newCall(reqBuilder.build()).execute()
            if (response.code in listOf(301, 302, 303, 307, 308)) {
                val location = response.header("Location")?.trim().orEmpty()
                response.close()
                if (location.isEmpty()) {
                    throw IllegalStateException("Redirect missing Location header.")
                }
                if (hop == MiniAppUpdateRules.MAX_REDIRECT_HOPS) {
                    throw IllegalStateException("Too many redirects (max ${MiniAppUpdateRules.MAX_REDIRECT_HOPS}).")
                }
                val resolved = try {
                    URI(currentUrl).resolve(location).toString()
                } catch (_: Exception) {
                    throw SecurityException("Malformed redirect URL.")
                }
                if (!MiniAppUpdateRules.isAllowedGitHubUrl(resolved, allowApiHost = allowApiHost)) {
                    throw SecurityException("Blocked redirect to disallowed host.")
                }
                sendConditionalHeaders = false
                currentUrl = resolved
                continue
            }
            return response
        }

        throw IllegalStateException("Too many redirects.")
    }

    private fun parseGitHubReleasesResponse(rawJson: String): List<ReleaseInfo> {
        val arr = JSONArray(rawJson)
        val out = mutableListOf<ReleaseInfo>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val assetsArr = obj.optJSONArray("assets") ?: JSONArray()
            val assets = mutableListOf<ReleaseAsset>()
            for (j in 0 until assetsArr.length()) {
                val a = assetsArr.optJSONObject(j) ?: continue
                val name = a.optString("name", "").trim()
                val dl = a.optString("browser_download_url", "").trim()
                if (name.isEmpty() || dl.isEmpty()) continue
                assets.add(
                    ReleaseAsset(
                        name = name,
                        downloadUrl = dl,
                        sizeBytes = a.optLong("size", 0L).coerceAtLeast(0L)
                    )
                )
            }
            out.add(
                ReleaseInfo(
                    tagName = obj.optString("tag_name", "").trim(),
                    htmlUrl = obj.optString("html_url", "").trim(),
                    isDraft = obj.optBoolean("draft", false),
                    isPrerelease = obj.optBoolean("prerelease", false),
                    publishedAt = obj.optString("published_at", "").trim(),
                    assets = assets
                )
            )
        }
        return out
    }

    private fun serializeCompactReleasesJson(releases: List<ReleaseInfo>): String {
        val arr = JSONArray()
        for (r in releases) {
            val assetsArr = JSONArray()
            for (a in r.assets) {
                assetsArr.put(
                    JSONObject().apply {
                        put("name", a.name)
                        put("url", a.downloadUrl)
                        put("size", a.sizeBytes)
                    }
                )
            }
            arr.put(
                JSONObject().apply {
                    put("tag", r.tagName)
                    put("html", r.htmlUrl)
                    put("draft", r.isDraft)
                    put("pre", r.isPrerelease)
                    put("pub", r.publishedAt)
                    put("assets", assetsArr)
                }
            )
        }
        return arr.toString()
    }

    private fun parseCompactReleasesJson(rawJson: String): List<ReleaseInfo> {
        val arr = JSONArray(rawJson)
        val out = mutableListOf<ReleaseInfo>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val assetsArr = obj.optJSONArray("assets") ?: JSONArray()
            val assets = mutableListOf<ReleaseAsset>()
            for (j in 0 until assetsArr.length()) {
                val a = assetsArr.optJSONObject(j) ?: continue
                val name = a.optString("name", "").trim()
                val dl = a.optString("url", "").trim()
                if (name.isEmpty() || dl.isEmpty()) continue
                assets.add(
                    ReleaseAsset(
                        name = name,
                        downloadUrl = dl,
                        sizeBytes = a.optLong("size", 0L).coerceAtLeast(0L)
                    )
                )
            }
            out.add(
                ReleaseInfo(
                    tagName = obj.optString("tag", "").trim(),
                    htmlUrl = obj.optString("html", "").trim(),
                    isDraft = obj.optBoolean("draft", false),
                    isPrerelease = obj.optBoolean("pre", false),
                    publishedAt = obj.optString("pub", "").trim(),
                    assets = assets
                )
            )
        }
        return out
    }
}
