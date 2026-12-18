package com.example

import com.example.storage.MiniAppStorageManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExampleUnitTest {
    @Test
    fun addition_isCorrect() {
        assertEquals(4, 2 + 2)
    }

    @Test
    fun updateHtmlTitle_replacesExistingTitleAndEscapesSpecialChars() {
        val html = "<!doctype html><html><head><title>Old Name</title></head><body>Hi</body></html>"
        val updated = MiniAppStorageManager.updateHtmlTitle(html, "Budget & Goals <2026>")
        assertTrue(updated.contains("<title>Budget &amp; Goals &lt;2026&gt;</title>"))
    }

    @Test
    fun updateHtmlTitle_insertsTitleInsideHeadWhenMissing() {
        val html = "<html><head><meta charset=\"utf-8\"></head><body>Hi</body></html>"
        val updated = MiniAppStorageManager.updateHtmlTitle(html, "Focus Timer")
        assertTrue(updated.contains("<head>\n  <title>Focus Timer</title><meta"))
    }

    @Test
    fun suggestSourceName_sanitizesFolderAndPreservesHtmlExtension() {
        assertEquals(
            "Daily_Focus_2026",
            MiniAppStorageManager.suggestSourceName("Daily: Focus / 2026", isFolderApp = true)
        )
        assertEquals(
            "Quick_Notes.html",
            MiniAppStorageManager.suggestSourceName("Quick Notes", isFolderApp = false, originalSourceName = "old.html")
        )
        assertEquals(
            "Quick_Notes.htm",
            MiniAppStorageManager.suggestSourceName("Quick Notes", isFolderApp = false, originalSourceName = "old.htm")
        )
    }
}
