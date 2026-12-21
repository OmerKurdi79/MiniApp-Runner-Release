package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.storage.AppStorageIdentity
import com.example.storage.MiniAppStorageManager
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MiniAppStorageDebounceTest {

    private lateinit var context: Context
    private lateinit var identity: AppStorageIdentity

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        identity = AppStorageIdentity(
            storageId = "debounce_test_app_01",
            displayName = "Debounce Test",
            folderName = "DebounceTest",
            appRootPath = "/tmp/DebounceTest",
            isFolderApp = true
        )
        MiniAppStorageManager.deleteOrphanedStorage(context, identity.storageId)
    }

    @Test
    fun `setItem updates memory immediately and flushes cleanly on demand`() {
        MiniAppStorageManager.setItem(context, identity, "pos_1", "12345")
        MiniAppStorageManager.setItem(context, identity, "pos_1", "67890")
        MiniAppStorageManager.setItem(context, identity, "volume", "0.8")

        // Immediately readable from memory without waiting for disk flush
        assertEquals("67890", MiniAppStorageManager.getItem(context, identity.storageId, "pos_1"))
        assertEquals("0.8", MiniAppStorageManager.getItem(context, identity.storageId, "volume"))
        val jsonImmediate = JSONObject(MiniAppStorageManager.loadLocalStorageJson(context, identity.storageId))
        assertEquals("67890", jsonImmediate.getString("pos_1"))

        val file = MiniAppStorageManager.getLocalStorageFile(context, identity.storageId)
        assertFalse("Expected debounced write to defer disk I/O before flush", file.exists())

        MiniAppStorageManager.flushStorage(identity.storageId)
        assertTrue(file.exists())
        val diskJson = JSONObject(file.readText(Charsets.UTF_8))
        assertEquals("67890", diskJson.getString("pos_1"))
        assertEquals("0.8", diskJson.getString("volume"))
    }

    @Test
    fun `removeItem updates memory and persists on flush`() {
        MiniAppStorageManager.setItem(context, identity, "a", "1")
        MiniAppStorageManager.setItem(context, identity, "b", "2")
        MiniAppStorageManager.flushStorage(identity.storageId)

        assertTrue(MiniAppStorageManager.removeItem(context, identity.storageId, "a"))
        assertNull(MiniAppStorageManager.getItem(context, identity.storageId, "a"))
        assertEquals("2", MiniAppStorageManager.getItem(context, identity.storageId, "b"))

        MiniAppStorageManager.flushStorage(identity.storageId)
        val file = MiniAppStorageManager.getLocalStorageFile(context, identity.storageId)
        val diskJson = JSONObject(file.readText(Charsets.UTF_8))
        assertFalse(diskJson.has("a"))
        assertEquals("2", diskJson.getString("b"))
    }

    @Test
    fun `clearAppData cancels pending flush so old values cannot resurrect`() {
        MiniAppStorageManager.setItem(context, identity, "secret", "stale")
        MiniAppStorageManager.clearAppData(context, identity.storageId, identity.displayName, identity.folderName)
        MiniAppStorageManager.flushAllPending()

        val file = MiniAppStorageManager.getLocalStorageFile(context, identity.storageId)
        assertFalse(file.exists())
        assertNull(MiniAppStorageManager.getItem(context, identity.storageId, "secret"))
    }
}
