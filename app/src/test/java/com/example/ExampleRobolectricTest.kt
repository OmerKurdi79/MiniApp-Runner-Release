package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.scanner.DirectoryScanner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExampleRobolectricTest {

    @Test
    fun `read string from context`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appName = context.getString(R.string.app_name)
        assertEquals("MiniApp Runner", appName)
    }

    @Test
    fun `verify default directory configuration`() {
        val defaultDir = DirectoryScanner.DEFAULT_DIR
        assertEquals("APPs", defaultDir.name)
        assertEquals("MiniApps", defaultDir.parentFile?.name)
        assertNotNull(defaultDir.parentFile)
    }

    @Test
    fun `verify format file size helper`() {
        assertEquals("0 B", formatFileSize(0))
        assertEquals("1.0 KB", formatFileSize(1024))
        assertEquals("1.5 MB", formatFileSize((1.5 * 1024 * 1024).toLong()))
    }
}
