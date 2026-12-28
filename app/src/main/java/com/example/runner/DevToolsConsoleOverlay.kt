package com.example.runner

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Lightweight native floating button + collapsible drawer for inspecting MiniApp JS console logs.
 * Allocated lazily and only mounted when the "Developer Console" toggle is ON.
 */
class DevToolsConsoleOverlay(
    private val activity: Activity,
    private val parentContainer: FrameLayout,
    private val onReloadRequested: () -> Unit
) {
    private val buffer = DevToolsConsoleBuffer()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)

    private var fabButton: TextView? = null
    private var drawerCard: LinearLayout? = null
    private var headerTitleView: TextView? = null
    private var filterChipView: TextView? = null
    private var logsContainer: LinearLayout? = null
    private var logsScrollView: ScrollView? = null
    private var emptyStateView: TextView? = null

    private var isDrawerOpen = false
    private var errorsOnly = false
    private var isChromeHidden = false
    private var renderScheduled = false
    private var isDestroyed = false

    private val renderRunnable = Runnable {
        renderScheduled = false
        if (!isDestroyed) {
            updateFabBadge()
            if (isDrawerOpen) {
                renderLogs()
            }
        }
    }

    fun attach() {
        if (fabButton != null || isDestroyed) return

        val fab = TextView(activity).apply {
            text = ">_"
            typeface = Typeface.MONOSPACE
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(Color.parseColor("#9BB8A6"))
            gravity = Gravity.CENTER
            minWidth = dp(48)
            minHeight = dp(48)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            contentDescription = "Open Developer Console"
            background = roundedShape(
                fillColor = Color.parseColor("#E6161B26"),
                strokeColor = Color.parseColor("#669BB8A6"),
                radiusDp = 24
            )
            elevation = dp(8).toFloat()
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                dp(48)
            ).apply {
                gravity = Gravity.BOTTOM or Gravity.END
                setMargins(0, 0, dp(12), dp(12))
            }
            setOnClickListener { toggleDrawer(true) }
        }
        fabButton = fab
        parentContainer.addView(fab)

        val drawer = buildDrawer()
        drawerCard = drawer
        parentContainer.addView(drawer)
        updateVisibility()
    }

    private fun buildDrawer(): LinearLayout {
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            isClickable = true
            isFocusable = true
            elevation = dp(12).toFloat()
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F50E1117"))
                setStroke(dp(1), Color.parseColor("#FF2A3242"))
                cornerRadii = floatArrayOf(
                    dp(16).toFloat(), dp(16).toFloat(),
                    dp(16).toFloat(), dp(16).toFloat(),
                    0f, 0f, 0f, 0f
                )
            }
            val heightPx = (activity.resources.displayMetrics.heightPixels * 0.44f).toInt()
                .coerceIn(dp(240), dp(420))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                heightPx
            ).apply {
                gravity = Gravity.BOTTOM
            }
        }

        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(6), dp(8), dp(6))
            setBackgroundColor(Color.parseColor("#FF161B26"))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        val title = TextView(activity).apply {
            text = "CONSOLE (0)"
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(Color.parseColor("#FFE4E8EE"))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        headerTitleView = title
        header.addView(title)

        val filterChip = buildHeaderButton("All", "#FF9BB8A6", "Toggle errors-only filter") {
            errorsOnly = !errorsOnly
            updateFilterChipStyle()
            renderLogs()
        }
        filterChipView = filterChip
        header.addView(filterChip)

        header.addView(buildHeaderButton("Copy", "#FF9EB4CC", "Copy console logs") { copyLogs() })
        header.addView(buildHeaderButton("Clear", "#FFC9955C", "Clear console logs") {
            buffer.clear()
            updateFabBadge()
            renderLogs()
        })
        header.addView(buildHeaderButton("Reload", "#FF9BB8A6", "Reload MiniApp") {
            onReloadRequested()
        })
        header.addView(buildHeaderButton("×", "#FFAEB6C4", "Close Developer Console") {
            toggleDrawer(false)
        })

        card.addView(header)

        val divider = View(activity).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1))
            setBackgroundColor(Color.parseColor("#FF2A3242"))
        }
        card.addView(divider)

        val emptyView = TextView(activity).apply {
            text = "No console messages yet."
            typeface = Typeface.MONOSPACE
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(Color.parseColor("#FF7C8698"))
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(24), dp(16), dp(24))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        emptyStateView = emptyView
        card.addView(emptyView)

        val list = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(12))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        logsContainer = list

        val scroll = ScrollView(activity).apply {
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
            addView(list)
        }
        logsScrollView = scroll
        card.addView(scroll)

        return card
    }

    private fun buildHeaderButton(
        label: String,
        colorHex: String,
        description: String,
        onClick: () -> Unit
    ): TextView {
        return TextView(activity).apply {
            text = label
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            setTextColor(Color.parseColor(colorHex))
            gravity = Gravity.CENTER
            minHeight = dp(40)
            minWidth = dp(40)
            setPadding(dp(7), dp(4), dp(7), dp(4))
            contentDescription = description
            setOnClickListener { onClick() }
        }
    }

    private fun updateFilterChipStyle() {
        filterChipView?.apply {
            text = if (errorsOnly) "Errors" else "All"
            setTextColor(Color.parseColor(if (errorsOnly) "#FFD46A6A" else "#FF9BB8A6"))
        }
    }

    fun record(
        level: ConsoleMessage.MessageLevel?,
        message: String?,
        sourceId: String?,
        lineNumber: Int
    ) {
        if (isDestroyed) return
        buffer.add(
            level = DevConsoleLevel.fromWebKit(level),
            message = message,
            source = sourceId,
            lineNumber = lineNumber
        )
        scheduleRender()
    }

    fun setChromeHidden(hidden: Boolean) {
        if (isChromeHidden == hidden) return
        isChromeHidden = hidden
        updateVisibility()
    }

    private fun updateVisibility() {
        if (isChromeHidden) {
            fabButton?.visibility = View.GONE
            drawerCard?.visibility = View.GONE
        } else {
            fabButton?.visibility = if (isDrawerOpen) View.GONE else View.VISIBLE
            drawerCard?.visibility = if (isDrawerOpen) View.VISIBLE else View.GONE
        }
    }

    private fun toggleDrawer(open: Boolean) {
        isDrawerOpen = open
        updateVisibility()
        if (open) {
            updateFilterChipStyle()
            renderLogs()
        }
    }

    private fun scheduleRender() {
        if (renderScheduled) return
        renderScheduled = true
        mainHandler.postDelayed(renderRunnable, 80L)
    }

    private fun updateFabBadge() {
        val fab = fabButton ?: return
        val errs = buffer.errorCount()
        if (errs > 0) {
            fab.text = ">_ $errs"
            fab.setTextColor(Color.parseColor("#FFD46A6A"))
            fab.background = roundedShape(
                fillColor = Color.parseColor("#EB2A1417"),
                strokeColor = Color.parseColor("#FFD46A6A"),
                radiusDp = 24
            )
        } else {
            fab.text = ">_"
            fab.setTextColor(Color.parseColor("#FF9BB8A6"))
            fab.background = roundedShape(
                fillColor = Color.parseColor("#E6161B26"),
                strokeColor = Color.parseColor("#669BB8A6"),
                radiusDp = 24
            )
        }
    }

    private fun renderLogs() {
        val list = logsContainer ?: return
        val scroll = logsScrollView ?: return
        val empty = emptyStateView ?: return

        val entries = buffer.snapshot(errorsOnly = errorsOnly)
        val total = buffer.totalCount()
        val errs = buffer.errorCount()
        headerTitleView?.text = if (errorsOnly) {
            "ERRORS (${entries.size}/$total)"
        } else if (errs > 0) {
            "CONSOLE ($total • $errs err)"
        } else {
            "CONSOLE ($total)"
        }

        list.removeAllViews()
        if (entries.isEmpty()) {
            scroll.visibility = View.GONE
            empty.visibility = View.VISIBLE
            empty.text = if (errorsOnly) "No errors captured." else "No console messages yet."
            return
        }

        empty.visibility = View.GONE
        scroll.visibility = View.VISIBLE

        for (entry in entries) {
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(8), dp(6), dp(8), dp(6))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = dp(4)
                }
                background = roundedShape(
                    fillColor = when (entry.level) {
                        DevConsoleLevel.ERROR -> Color.parseColor("#FF211316")
                        DevConsoleLevel.WARN -> Color.parseColor("#FF211A12")
                        else -> Color.parseColor("#FF141923")
                    },
                    strokeColor = Color.parseColor("#FF232A38"),
                    radiusDp = 8
                )
            }

            val metaLine = TextView(activity).apply {
                val time = timeFormat.format(Date(entry.timestampMs))
                val loc = DevToolsConsoleBuffer.shortSourceLabel(entry.source, entry.lineNumber)
                text = if (loc.isNotEmpty()) "${entry.level.shortTag}  $time  $loc" else "${entry.level.shortTag}  $time"
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
                setTextColor(levelColor(entry.level))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.MIDDLE
            }
            row.addView(metaLine)

            val msgLine = TextView(activity).apply {
                text = entry.message
                typeface = Typeface.MONOSPACE
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                setTextColor(
                    if (entry.level == DevConsoleLevel.ERROR) Color.parseColor("#FFFFC8C8")
                    else Color.parseColor("#FFE4E8EE")
                )
                setPadding(0, dp(2), 0, 0)
            }
            row.addView(msgLine)

            list.addView(row)
        }

        scroll.post {
            if (!isDestroyed) {
                scroll.fullScroll(View.FOCUS_DOWN)
            }
        }
    }

    private fun copyLogs() {
        val text = DevToolsConsoleBuffer.formatForCopy(buffer.snapshot(errorsOnly = errorsOnly))
        if (text.isEmpty()) {
            Toast.makeText(activity, "No logs to copy", Toast.LENGTH_SHORT).show()
            return
        }
        val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText("MiniApp Console Logs", text))
        Toast.makeText(activity, "Copied ${buffer.snapshot(errorsOnly).size} log entries", Toast.LENGTH_SHORT).show()
    }

    fun destroy() {
        if (isDestroyed) return
        isDestroyed = true
        mainHandler.removeCallbacksAndMessages(null)
        buffer.clear()
        fabButton?.let { parentContainer.removeView(it) }
        drawerCard?.let { parentContainer.removeView(it) }
        fabButton = null
        drawerCard = null
        headerTitleView = null
        filterChipView = null
        logsContainer = null
        logsScrollView = null
        emptyStateView = null
    }

    private fun levelColor(level: DevConsoleLevel): Int = when (level) {
        DevConsoleLevel.ERROR -> Color.parseColor("#FFD46A6A")
        DevConsoleLevel.WARN -> Color.parseColor("#FFC9955C")
        DevConsoleLevel.INFO -> Color.parseColor("#FF88AED1")
        DevConsoleLevel.DEBUG -> Color.parseColor("#FF9E86D8")
        DevConsoleLevel.LOG -> Color.parseColor("#FF9BB8A6")
    }

    private fun roundedShape(fillColor: Int, strokeColor: Int, radiusDp: Int): GradientDrawable {
        return GradientDrawable().apply {
            setColor(fillColor)
            setStroke(dp(1), strokeColor)
            cornerRadius = dp(radiusDp).toFloat()
        }
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            activity.resources.displayMetrics
        ).toInt()
}
