package com.example

import android.content.Intent
import android.provider.AlarmClock
import com.example.util.ExternalIntentHelper
import com.example.widget.WidgetCanvasEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExternalIntentAndHotspotTest {

    @Test
    fun `buildExternalIntent blocks unsafe schemes and strips component selector and clipData`() {
        assertNull(ExternalIntentHelper.buildExternalIntent("file:///storage/emulated/0/secret.txt"))
        assertNull(ExternalIntentHelper.buildExternalIntent("javascript:alert(1)"))
        assertNull(ExternalIntentHelper.buildExternalIntent("data:text/html,<h1>x</h1>"))
        assertNull(ExternalIntentHelper.buildExternalIntent("blob:https://example.com/123"))
        assertNull(ExternalIntentHelper.buildExternalIntent("intent:///etc/passwd#Intent;scheme=file;end"))

        val parsed = ExternalIntentHelper.buildExternalIntent(
            "intent://example.com/page#Intent;scheme=https;component=com.evil/.Hidden;SEL;action=android.intent.action.VIEW;end"
        )
        assertNotNull(parsed)
        assertNull(parsed!!.component)
        assertNull(parsed.selector)
        assertNull(parsed.clipData)
        assertTrue(parsed.categories?.contains(Intent.CATEGORY_BROWSABLE) == true)
        assertTrue((parsed.flags and Intent.FLAG_ACTIVITY_NEW_TASK) != 0)
        assertEquals(0, parsed.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    @Test
    fun `buildExternalIntent skips CATEGORY_BROWSABLE only for allowlisted AlarmClock actions without data`() {
        val showAlarms = ExternalIntentHelper.buildExternalIntent(
            "intent:#Intent;action=${AlarmClock.ACTION_SHOW_ALARMS};end"
        )
        assertNotNull(showAlarms)
        assertEquals(AlarmClock.ACTION_SHOW_ALARMS, showAlarms!!.action)
        assertNull(showAlarms.component)
        assertNull(showAlarms.selector)
        assertFalse(showAlarms.categories?.contains(Intent.CATEGORY_BROWSABLE) == true)

        assertTrue(ExternalIntentHelper.shouldAddBrowsableCategory(AlarmClock.ACTION_SHOW_ALARMS, "https"))
        assertTrue(ExternalIntentHelper.shouldAddBrowsableCategory("android.intent.action.DIAL", null))
        assertFalse(ExternalIntentHelper.shouldAddBrowsableCategory(AlarmClock.ACTION_SET_ALARM, null))

        // Standard android.settings.* actions skip CATEGORY_BROWSABLE only when dataScheme is blank
        assertFalse(ExternalIntentHelper.shouldAddBrowsableCategory("android.settings.WIFI_SETTINGS", null))
        assertFalse(ExternalIntentHelper.shouldAddBrowsableCategory("android.settings.BLUETOOTH_SETTINGS", ""))
        assertTrue(ExternalIntentHelper.shouldAddBrowsableCategory("android.settings.WIFI_SETTINGS", "package"))

        val wifiIntent = ExternalIntentHelper.buildExternalIntent(
            "intent:#Intent;action=android.settings.WIFI_SETTINGS;end"
        )
        assertNotNull(wifiIntent)
        assertEquals("android.settings.WIFI_SETTINGS", wifiIntent!!.action)
        assertNull(wifiIntent.component)
        assertNull(wifiIntent.selector)
        assertNull(wifiIntent.clipData)
        assertFalse(wifiIntent.categories?.contains(Intent.CATEGORY_BROWSABLE) == true)
    }

    @Test
    fun `parseHotspots supports explicit intent url modes and infers intent mode`() {
        val json = """
            [
              {"id":"clock","x":0,"y":0,"w":50,"h":50,"mode":"intent","intent":"intent:#Intent;action=android.intent.action.SHOW_ALARMS;end"},
              {"id":"docs","x":50,"y":0,"w":50,"h":50,"url":"https://example.com"}
            ]
        """.trimIndent()
        val hotspots = WidgetCanvasEngine.parseHotspots(json)
        assertEquals(2, hotspots.size)
        assertEquals("intent", hotspots[0].mode)
        assertEquals("intent:#Intent;action=android.intent.action.SHOW_ALARMS;end", hotspots[0].intentUri)
        assertEquals("intent", hotspots[1].mode)
        assertEquals("https://example.com", hotspots[1].intentUri)
    }
}
