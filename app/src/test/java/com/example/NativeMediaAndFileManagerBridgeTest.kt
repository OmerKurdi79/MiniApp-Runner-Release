package com.example

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.bridge.BridgePermissionDecision
import com.example.bridge.BridgePermissionGroup
import com.example.bridge.BridgePermissionManager
import com.example.bridge.MiniAppWebScripts
import com.example.bridge.NativeFileManagerBridge
import com.example.bridge.NativeJsBridge
import com.example.bridge.NativeMediaStoreBridge
import com.example.storage.MiniAppStorageManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NativeMediaAndFileManagerBridgeTest {

    private lateinit var context: Context
    private lateinit var tempRoot: File
    private lateinit var scope: CoroutineScope
    private lateinit var bridge: NativeJsBridge

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        tempRoot = File(context.cacheDir, "media_fm_test_${System.nanoTime()}").apply { mkdirs() }
        val appDir = File(tempRoot, "gallery_app").apply { mkdirs() }
        val indexFile = File(appDir, "index.html").apply { writeText("<html></html>") }
        val appUrl = "file://${indexFile.absolutePath}"
        val identity = MiniAppStorageManager.resolveIdentity(context, appUrl, "Gallery")
        BridgePermissionManager.setDecision(
            context,
            identity.storageId,
            BridgePermissionGroup.FILES,
            BridgePermissionDecision.ALLOW
        )
        BridgePermissionManager.setDecision(
            context,
            identity.storageId,
            BridgePermissionGroup.MEDIA,
            BridgePermissionDecision.ALLOW
        )
        bridge = NativeJsBridge(
            context = context,
            webViewProvider = { null },
            coroutineScope = scope,
            currentAppPathProvider = { appUrl },
            currentAppTitleProvider = { "Gallery" },
            currentWebViewUrlProvider = { appUrl }
        )
        NativeMediaStoreBridge.clearThumbnailCache(context)
    }

    @After
    fun tearDown() {
        NativeMediaStoreBridge.clearThumbnailCache(context)
        scope.cancel()
        tempRoot.deleteRecursively()
    }

    // =========================================================================
    // 1. MediaStore Options, Version Check, & Instant Thumbnail Pipeline
    // =========================================================================

    @Test
    fun `MediaStore query options normalize types, filters, sort, and bounds`() {
        val opts = NativeMediaStoreBridge.parseQueryOptions(
            """{"type":"photo","limit":5000,"offset":-5,"bucketName":"Screenshots","query":"IMG_","sort":"size_desc","thumbSize":16}"""
        )
        assertEquals("images", opts.type)
        assertEquals(2000, opts.limit)
        assertEquals(0, opts.offset)
        assertEquals("Screenshots", opts.bucketName)
        assertEquals("IMG_", opts.query)
        assertEquals("size_desc", opts.sort)
        assertEquals(64, opts.thumbSize)

        val defaultOpts = NativeMediaStoreBridge.parseQueryOptions(null)
        assertEquals("all", defaultOpts.type)
        assertEquals(100, defaultOpts.limit)
        assertEquals("date_desc", defaultOpts.sort)
    }

    @Test
    fun `getMediaStoreVersion and queryMedia return valid structured JSON without crashing`() {
        val ver = JSONObject(bridge.getMediaStoreVersion("images"))
        assertTrue(ver.has("version"))
        assertEquals("images", ver.optString("type"))
        assertTrue(ver.optString("version").startsWith("images:"))

        val res = JSONObject(bridge.queryMedia("all", 25, 0))
        assertTrue(res.has("items"))
        assertTrue(res.has("totalCount"))
        assertTrue(res.has("hasMore"))
    }

    @Test
    fun `thumbnail engine generates, caches, and serves JPEG thumbnails over virtual route`() {
        val imgFile = File(tempRoot, "sample_photo.png")
        val bmp = Bitmap.createBitmap(640, 480, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.rgb(40, 160, 220))
        FileOutputStream(imgFile).use { fos ->
            bmp.compress(Bitmap.CompressFormat.PNG, 100, fos)
        }
        bmp.recycle()

        val thumbUrl = bridge.getThumbnailUrl(imgFile.absolutePath, 160, "image", imgFile.lastModified())
        assertTrue(thumbUrl.startsWith("https://miniapp.local/__thumb__?"))
        assertTrue(thumbUrl.contains("size=160"))

        val response = NativeMediaStoreBridge.handleThumbnailRequest(context, Uri.parse(thumbUrl))
        assertEquals(200, response.statusCode)
        assertEquals("image/jpeg", response.mimeType)
        assertEquals("*", response.responseHeaders["Access-Control-Allow-Origin"])
        val servedBytes = response.data.readBytes()
        assertTrue(servedBytes.isNotEmpty())

        // Base64 data URL helper also works
        val dataUrl = bridge.getThumbnailBase64(imgFile.absolutePath, 160)
        assertTrue(dataUrl.startsWith("data:image/jpeg;base64,"))

        // Missing file returns 404 cleanly
        val missingUri = Uri.parse(bridge.getThumbnailUrl(File(tempRoot, "nope.jpg").absolutePath, 160))
        val notFound = NativeMediaStoreBridge.handleThumbnailRequest(context, missingUri)
        assertEquals(404, notFound.statusCode)
    }

    // =========================================================================
    // 2. Complete Native File Manager Bridge & StatFs
    // =========================================================================

    @Test
    fun `native file manager supports mkdir, listDirectory sorting and filtering, copy, rename, move, delete, and StatFs`() {
        val workDir = File(tempRoot, "fm_workspace")
        assertTrue(bridge.mkdir(workDir.absolutePath))
        assertTrue(workDir.exists() && workDir.isDirectory)

        val subDir = File(workDir, "alpha_folder")
        assertTrue(bridge.mkdir(subDir.absolutePath))
        File(workDir, ".hidden_file").writeText("secret")
        File(workDir, "beta.txt").writeText("hello world")
        File(workDir, "aardvark.jpg").writeText("12345678901234567890")

        // Backward-compatible listFiles keeps existing keys + additive metadata
        val legacyArr = JSONArray(bridge.listFiles(workDir.absolutePath))
        assertEquals(4, legacyArr.length())
        val firstObj = legacyArr.getJSONObject(0)
        assertTrue(firstObj.has("name"))
        assertTrue(firstObj.has("path"))
        assertTrue(firstObj.has("isDirectory"))
        assertTrue(firstObj.has("size"))
        assertTrue(firstObj.has("lastModified"))
        assertTrue(firstObj.has("mimeType"))

        // Rich listDirectory: hide hidden files, folders first, sort by size desc
        val listed = JSONObject(
            bridge.listDirectory(
                workDir.absolutePath,
                """{"showHidden":false,"foldersFirst":true,"sortBy":"size","sortOrder":"desc"}"""
            )
        )
        assertTrue(listed.getBoolean("ok"))
        assertEquals(3, listed.getInt("totalCount"))
        val entries = listed.getJSONArray("entries")
        assertEquals("alpha_folder", entries.getJSONObject(0).getString("name"))
        assertEquals("aardvark.jpg", entries.getJSONObject(1).getString("name"))
        assertEquals("image/jpeg", entries.getJSONObject(1).getString("mimeType"))
        assertEquals("beta.txt", entries.getJSONObject(2).getString("name"))

        // Copy file into subfolder
        val srcFile = File(workDir, "beta.txt")
        assertTrue(bridge.copyFile(srcFile.absolutePath, subDir.absolutePath))
        val copiedFile = File(subDir, "beta.txt")
        assertTrue(copiedFile.exists())
        assertEquals("hello world", copiedFile.readText())

        // Rename file using short new name (same parent directory)
        assertTrue(bridge.renameFile(copiedFile.absolutePath, "gamma.txt"))
        val renamedFile = File(subDir, "gamma.txt")
        assertFalse(copiedFile.exists())
        assertTrue(renamedFile.exists())

        // Move file into another folder
        val destDir = File(workDir, "moved_dir")
        assertTrue(bridge.mkdir(destDir.absolutePath))
        assertTrue(bridge.moveFile(renamedFile.absolutePath, destDir.absolutePath))
        assertFalse(renamedFile.exists())
        assertTrue(File(destDir, "gamma.txt").exists())

        // Refuse copying directory into itself
        assertFalse(bridge.copyFile(workDir.absolutePath, File(workDir, "nested_copy").absolutePath))

        // Delete single file and delete recursive folder
        assertTrue(bridge.deleteFile(srcFile.absolutePath))
        assertFalse(srcFile.exists())
        assertTrue(bridge.deleteRecursive(destDir.absolutePath))
        assertFalse(destDir.exists())

        // Safety guard refuses deleting protected root paths
        assertFalse(bridge.deleteRecursive("/"))
        assertFalse(bridge.deleteRecursive("/storage/emulated/0"))

        // StatFs storage stats
        val stats = JSONObject(bridge.getStorageStats(workDir.absolutePath))
        assertTrue(stats.getBoolean("ok"))
        assertTrue(stats.getLong("totalBytes") >= 0L)
        assertTrue(stats.has("freeBytes"))
        assertTrue(stats.has("availableBytes"))
    }

    // =========================================================================
    // 3. FileProvider Open & Share Intents (content:// URIs)
    // =========================================================================

    @Test
    fun `FileProvider builds safe content URI intents for openFile, shareFile, and shareFiles`() {
        val docFile = File(tempRoot, "report.pdf").apply { writeText("%PDF-1.4 mock") }
        val photo1 = File(tempRoot, "img1.jpg").apply { writeText("jpg1") }
        val photo2 = File(tempRoot, "img2.png").apply { writeText("png2") }

        val openIntent = NativeFileManagerBridge.buildOpenFileIntent(
            context = context,
            fileOrUriPath = docFile.absolutePath,
            mimeTypeOverride = null,
            fileResolver = { File(it) }
        )
        assertNotNull(openIntent)
        openIntent!!
        assertEquals(Intent.ACTION_VIEW, openIntent.action)
        assertEquals("content", openIntent.data?.scheme)
        assertEquals("${context.packageName}.fileprovider", openIntent.data?.authority)
        assertEquals("application/pdf", openIntent.type)
        assertTrue((openIntent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)

        val shareChooser = NativeFileManagerBridge.buildShareFileIntent(
            context = context,
            fileOrUriPath = photo1.absolutePath,
            mimeTypeOverride = null,
            chooserTitle = "Share Photo",
            fileResolver = { File(it) }
        )
        assertNotNull(shareChooser)
        shareChooser!!
        assertEquals(Intent.ACTION_CHOOSER, shareChooser.action)
        @Suppress("DEPRECATION")
        val targetSend = shareChooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
        assertNotNull(targetSend)
        assertEquals(Intent.ACTION_SEND, targetSend!!.action)
        assertEquals("image/jpeg", targetSend.type)
        @Suppress("DEPRECATION")
        val streamUri = targetSend.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
        assertEquals("content", streamUri?.scheme)

        val multiChooser = NativeFileManagerBridge.buildShareMultipleFilesIntent(
            context = context,
            paths = listOf(photo1.absolutePath, photo2.absolutePath),
            mimeTypeOverride = null,
            chooserTitle = "Share Photos",
            fileResolver = { File(it) }
        )
        assertNotNull(multiChooser)
        @Suppress("DEPRECATION")
        val multiTarget = multiChooser!!.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
        assertEquals(Intent.ACTION_SEND_MULTIPLE, multiTarget?.action)
        assertEquals("image/*", multiTarget?.type)
    }

    // =========================================================================
    // 4. Async Promise Helpers Injected into MiniApps
    // =========================================================================

    @Test
    fun `injected JS bridge script exposes all MediaStore and File Manager Promise helpers`() {
        val script = MiniAppWebScripts.buildInjectionScript()
        val expectedHelpers = listOf(
            "window.Android.queryMediaAsync",
            "window.Android.getMediaFoldersAsync",
            "window.Android.getMediaStoreVersionAsync",
            "window.Android.getThumbnailAsync",
            "window.Android.listDirectoryAsync",
            "window.Android.getStorageStatsAsync",
            "window.Android.getFileInfoAsync",
            "window.Android.mkdirAsync",
            "window.Android.deleteFileAsync",
            "window.Android.deleteRecursiveAsync",
            "window.Android.renameFileAsync",
            "window.Android.moveFileAsync",
            "window.Android.copyFileAsync"
        )
        for (helper in expectedHelpers) {
            assertTrue("Missing JS helper: $helper", script.contains(helper))
        }
    }
}
