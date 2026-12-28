package com.example.runner

import android.content.Context
import android.content.SharedPreferences
import android.webkit.ConsoleMessage
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

enum class DevConsoleLevel(val shortTag: String) {
    LOG("LOG"),
    INFO("INF"),
    WARN("WRN"),
    ERROR("ERR"),
    DEBUG("DBG");

    val isError: Boolean
        get() = this == ERROR

    companion object {
        fun fromWebKit(level: ConsoleMessage.MessageLevel?): DevConsoleLevel = when (level) {
            ConsoleMessage.MessageLevel.ERROR -> ERROR
            ConsoleMessage.MessageLevel.WARNING -> WARN
            ConsoleMessage.MessageLevel.TIP -> INFO
            ConsoleMessage.MessageLevel.DEBUG -> DEBUG
            else -> LOG
        }
    }
}

data class DevConsoleEntry(
    val id: Long,
    val timestampMs: Long,
    val level: DevConsoleLevel,
    val message: String,
    val source: String,
    val lineNumber: Int
)

/**
 * Bounded, thread-safe in-memory buffer for the optional local DevTools console.
 * Zero allocations happen when the Developer Console toggle is disabled.
 */
class DevToolsConsoleBuffer(
    val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val maxMessageChars: Int = DEFAULT_MAX_MESSAGE_CHARS
) {
    private val lock = Any()
    private val entries = ArrayDeque<DevConsoleEntry>(maxEntries)
    private var nextId = 1L
    private var errorCount = 0

    fun add(
        level: DevConsoleLevel,
        message: String?,
        source: String?,
        lineNumber: Int,
        timestampMs: Long = System.currentTimeMillis()
    ): DevConsoleEntry {
        val safeMsg = truncateMessage(message.orEmpty(), maxMessageChars)
        val safeSource = source?.trim().orEmpty()
        val entry = DevConsoleEntry(
            id = synchronized(lock) { nextId++ },
            timestampMs = timestampMs,
            level = level,
            message = safeMsg,
            source = safeSource,
            lineNumber = lineNumber
        )
        synchronized(lock) {
            while (entries.size >= maxEntries) {
                val dropped = entries.pollFirst()
                if (dropped?.level?.isError == true && errorCount > 0) {
                    errorCount--
                }
            }
            entries.addLast(entry)
            if (entry.level.isError) {
                errorCount++
            }
        }
        return entry
    }

    fun snapshot(errorsOnly: Boolean = false): List<DevConsoleEntry> {
        synchronized(lock) {
            return if (errorsOnly) {
                entries.filter { it.level.isError }
            } else {
                entries.toList()
            }
        }
    }

    fun totalCount(): Int = synchronized(lock) { entries.size }

    fun errorCount(): Int = synchronized(lock) { errorCount }

    fun clear() {
        synchronized(lock) {
            entries.clear()
            errorCount = 0
        }
    }

    companion object {
        const val PREFS_NAME = "miniapp_runner_prefs"
        const val KEY_DEVELOPER_CONSOLE_ENABLED = "developer_console_enabled"
        const val DEFAULT_MAX_ENTRIES = 200
        const val DEFAULT_MAX_MESSAGE_CHARS = 2_000

        fun isEnabled(context: Context): Boolean =
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_DEVELOPER_CONSOLE_ENABLED, false)

        fun isEnabled(prefs: SharedPreferences): Boolean =
            prefs.getBoolean(KEY_DEVELOPER_CONSOLE_ENABLED, false)

        fun setEnabled(context: Context, enabled: Boolean) {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_DEVELOPER_CONSOLE_ENABLED, enabled)
                .apply()
        }

        fun truncateMessage(raw: String, maxChars: Int = DEFAULT_MAX_MESSAGE_CHARS): String {
            if (raw.length <= maxChars) return raw
            return raw.substring(0, maxChars) + "… [truncated]"
        }

        fun shortSourceLabel(source: String?, lineNumber: Int): String {
            val cleaned = source?.substringBefore('?')?.substringBefore('#')?.trim().orEmpty()
            val filePart = cleaned.substringAfterLast('/').trim()
            return when {
                filePart.isNotEmpty() && lineNumber > 0 -> "$filePart:$lineNumber"
                filePart.isNotEmpty() -> filePart
                lineNumber > 0 -> "line $lineNumber"
                else -> ""
            }
        }

        fun formatForCopy(entries: List<DevConsoleEntry>): String {
            if (entries.isEmpty()) return ""
            val formatter = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
            return entries.joinToString("\n") { entry ->
                val time = formatter.format(Date(entry.timestampMs))
                val loc = shortSourceLabel(entry.source, entry.lineNumber)
                if (loc.isNotEmpty()) {
                    "[$time] [${entry.level.shortTag}] ${entry.message} ($loc)"
                } else {
                    "[$time] [${entry.level.shortTag}] ${entry.message}"
                }
            }
        }
    }
}
