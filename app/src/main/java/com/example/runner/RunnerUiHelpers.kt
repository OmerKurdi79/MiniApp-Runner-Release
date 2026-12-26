package com.example.runner

import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.example.R
import com.example.util.ShortcutHelper
import com.example.widget.MiniAppWidgetProvider

/**
 * Reusable programmatic View builders and dialogs extracted from [com.example.WebAppActivity].
 */
object RunnerUiHelpers {
    data class TopBarViews(
        val card: LinearLayout,
        val backButton: ImageButton,
        val forwardButton: ImageButton,
        val orientationButton: ImageButton,
        val titleTextView: TextView,
        val subtitleTextView: TextView
    )

    fun dpToPx(context: Context, dp: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            dp.toFloat(),
            context.resources.displayMetrics
        ).toInt()
    }

    fun buildTopBar(
        context: Context,
        initialTitle: String,
        isTvDevice: Boolean,
        onBack: () -> Unit,
        onForward: () -> Unit,
        onReload: () -> Unit,
        onToggleKeepAlive: () -> Unit,
        onPin: () -> Unit,
        onToggleOrientation: () -> Unit,
        onFullscreen: () -> Unit,
        onClose: () -> Unit
    ): TopBarViews {
        lateinit var backBtn: ImageButton
        lateinit var forwardBtn: ImageButton
        lateinit var orientationBtn: ImageButton
        lateinit var titleTv: TextView
        lateinit var subtitleTv: TextView

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dpToPx(context, 48)
            ).apply {
                leftMargin = dpToPx(context, 8)
                rightMargin = dpToPx(context, 8)
                topMargin = dpToPx(context, 2)
                bottomMargin = dpToPx(context, 4)
            }
            setPadding(dpToPx(context, 6), 0, dpToPx(context, 6), 0)
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.parseColor("#10131C"), Color.parseColor("#04050A"))
            ).apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpToPx(context, 16).toFloat()
                setStroke(dpToPx(context, 1), Color.parseColor("#30FFFFFF"))
            }
            elevation = 0f

            backBtn = createNavButton(context, R.drawable.ic_nav_back, "Back", isTvDevice, onBack)
            addView(backBtn)

            forwardBtn = createNavButton(context, R.drawable.ic_nav_forward, "Forward", isTvDevice, onForward)
            addView(forwardBtn)

            addView(createNavButton(context, R.drawable.ic_nav_refresh, "Reload", isTvDevice, onReload))

            val textLayout = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    leftMargin = dpToPx(context, 6)
                    rightMargin = dpToPx(context, 6)
                }
                setOnClickListener { onToggleKeepAlive() }
            }

            titleTv = TextView(context).apply {
                text = initialTitle
                setTextColor(Color.parseColor("#F5F7FA"))
                textSize = 13.5f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTypeface(typeface, Typeface.BOLD)
            }
            textLayout.addView(titleTv)

            subtitleTv = TextView(context).apply {
                textSize = 10.5f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            textLayout.addView(subtitleTv)
            addView(textLayout)

            val pinHomeButton = createNavButton(
                context,
                R.drawable.ic_add_to_home,
                "Add to Home screen or Quick Settings",
                isTvDevice,
                onPin
            ).apply {
                imageTintList = ColorStateList.valueOf(Color.parseColor("#6FCF97"))
            }
            addView(pinHomeButton)

            orientationBtn = createNavButton(
                context,
                R.drawable.ic_nav_landscape,
                context.getString(R.string.switch_to_landscape),
                isTvDevice,
                onToggleOrientation
            )
            addView(orientationBtn)

            addView(createNavButton(context, R.drawable.ic_nav_fullscreen, "Fullscreen", isTvDevice, onFullscreen))
            addView(createNavButton(context, R.drawable.ic_nav_close, "Close", isTvDevice, onClose))
        }

        return TopBarViews(
            card = card,
            backButton = backBtn,
            forwardButton = forwardBtn,
            orientationButton = orientationBtn,
            titleTextView = titleTv,
            subtitleTextView = subtitleTv
        )
    }

    fun createNavButton(
        context: Context,
        drawableRes: Int,
        desc: String,
        isTvDevice: Boolean,
        onClick: () -> Unit
    ): ImageButton {
        val widthPx = dpToPx(context, 32)
        val heightPx = dpToPx(context, 44)
        return ImageButton(context).apply {
            layoutParams = LinearLayout.LayoutParams(widthPx, heightPx).apply {
                setMargins(dpToPx(context, 1), 0, dpToPx(context, 1), 0)
            }
            setPadding(dpToPx(context, 4), dpToPx(context, 4), dpToPx(context, 4), dpToPx(context, 4))
            setImageResource(drawableRes)
            imageTintList = ColorStateList.valueOf(Color.parseColor("#E2E8F0"))
            val rippleMask = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.WHITE)
            }
            val rippleBg = RippleDrawable(
                ColorStateList.valueOf(Color.argb(48, 255, 255, 255)),
                null,
                rippleMask
            )
            background = if (isTvDevice) {
                val focusedRing = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dpToPx(context, 10).toFloat()
                    setColor(Color.argb(42, 111, 207, 151))
                    setStroke(dpToPx(context, 2), Color.parseColor("#6FCF97"))
                }
                StateListDrawable().apply {
                    addState(intArrayOf(android.R.attr.state_focused), focusedRing)
                    addState(intArrayOf(), rippleBg)
                }
            } else {
                rippleBg
            }
            isFocusable = true
            contentDescription = desc
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setOnClickListener { onClick() }
        }
    }

    fun buildCrashRecoveryView(
        context: Context,
        title: String,
        subtitle: String,
        onReload: () -> Unit
    ): LinearLayout {
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dpToPx(context, 24), dpToPx(context, 24), dpToPx(context, 24), dpToPx(context, 24))
            setBackgroundColor(Color.parseColor("#000000"))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )

            addView(ImageView(context).apply {
                layoutParams = LinearLayout.LayoutParams(dpToPx(context, 48), dpToPx(context, 48))
                setImageResource(R.drawable.ic_nav_refresh)
                imageTintList = ColorStateList.valueOf(Color.parseColor("#6FCF97"))
            })

            addView(TextView(context).apply {
                text = title
                setTextColor(Color.parseColor("#F5F7FA"))
                textSize = 17f
                setTypeface(typeface, Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding(0, dpToPx(context, 12), 0, dpToPx(context, 4))
            })

            addView(TextView(context).apply {
                text = subtitle
                setTextColor(Color.parseColor("#BEC6D4"))
                textSize = 13f
                gravity = Gravity.CENTER
                setPadding(0, 0, 0, dpToPx(context, 16))
            })

            addView(Button(context).apply {
                text = "Reload"
                setTextColor(Color.parseColor("#6FCF97"))
                background = GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(Color.parseColor("#214034"), Color.parseColor("#10211A"))
                ).apply {
                    cornerRadius = dpToPx(context, 12).toFloat()
                    setStroke(dpToPx(context, 1), Color.parseColor("#7A6FCF97"))
                }
                setOnClickListener { onReload() }
            })
        }
    }

    /**
     * Shows a dialog allowing the user to customize/rename the shortcut label before pinning
     * to the Home screen or requesting a Live Widget pin.
     */
    fun showRenameAndPinDialog(
        context: Context,
        currentTitle: String,
        currentUrl: String,
        trackAndShowDialog: (AlertDialog) -> AlertDialog
    ) {
        val defaultIconFile = ShortcutHelper.findDefaultIconFile(currentUrl)

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpToPx(context, 20), dpToPx(context, 12), dpToPx(context, 20), dpToPx(context, 4))
        }

        val nameInput = EditText(context).apply {
            setText(currentTitle)
            setSelection(text.length)
            hint = "Shortcut / Tile Name"
            setSingleLine(true)
        }
        container.addView(nameInput)

        val iconNote = TextView(context).apply {
            text = if (defaultIconFile != null) {
                "Custom icon detected: ${defaultIconFile.name}"
            } else {
                "Auto-generated icon (or place icon.png in folder)"
            }
            textSize = 12f
            setTextColor(Color.parseColor("#64748B"))
            setPadding(dpToPx(context, 4), dpToPx(context, 6), 0, 0)
        }
        container.addView(iconNote)

        AlertDialog.Builder(context)
            .setTitle("Pin MiniApp")
            .setMessage("Choose how to add this MiniApp to your Home screen:")
            .setView(container)
            .setPositiveButton("Home Shortcut") { _, _ ->
                val customName = nameInput.text?.toString()?.trim().orEmpty().ifBlank { currentTitle }
                val success = ShortcutHelper.pinShortcut(
                    context = context,
                    name = customName,
                    appPath = currentUrl,
                    iconPath = defaultIconFile?.absolutePath,
                    currentAppUrl = currentUrl
                )
                if (success) {
                    Toast.makeText(
                        context,
                        "Added '$customName' to Home screen",
                        Toast.LENGTH_SHORT
                    ).show()
                } else {
                    Toast.makeText(
                        context,
                        context.getString(R.string.shortcut_unsupported),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
            .setNeutralButton("Live Widget") { _, _ ->
                val pinned = MiniAppWidgetProvider.pinAppWidget(context, currentUrl)
                if (pinned) {
                    Toast.makeText(context, "Live Widget pin requested!", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(context, "Widget pinning not supported by your launcher", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Cancel", null)
            .create()
            .also { trackAndShowDialog(it) }
    }
}
