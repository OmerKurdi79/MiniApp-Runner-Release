package com.example.ui

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.formatFileSize
import com.example.model.MiniAppItem
import com.example.storage.StorageOverview
import com.example.ui.theme.BurntAmber
import com.example.ui.theme.CraftBorder
import com.example.ui.theme.CraftBorderSubtle
import com.example.ui.theme.CraftDeepWell
import com.example.ui.theme.CraftDividerMid
import com.example.ui.theme.CraftSurfaceBottom
import com.example.ui.theme.CraftSurfaceElevated
import com.example.ui.theme.CraftSurfaceTop
import com.example.ui.theme.CraftTextMuted
import com.example.ui.theme.CraftTextPrimary
import com.example.ui.theme.CraftTextSecondary
import com.example.ui.theme.CraftTopSheen
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.MutedSage
import com.example.ui.theme.MutedSageInk
import com.example.ui.theme.MutedSageSatinBottom
import com.example.ui.theme.MutedSageSatinTop
import com.example.ui.theme.PitchBlack
import com.example.ui.theme.StealthBlue
import com.example.ui.theme.StealthBlueSatinBottom
import com.example.ui.theme.StealthBlueSatinTop
import com.example.util.LocalIsAndroidTv
import com.example.util.tvFocusHighlight
import kotlin.math.max
import kotlin.math.roundToInt

private val TactilePressEasing = CubicBezierEasing(0.2f, 0.8f, 0.2f, 1f)
private val FadingDividerBrush = Brush.horizontalGradient(
    listOf(Color.Transparent, CraftDividerMid, Color.Transparent)
)
private val SelectedModePillBrush = Brush.verticalGradient(listOf(CraftSurfaceTop, CraftSurfaceBottom))
private val ModePillShape = RoundedCornerShape(12.dp)
private val CraftIconActionShape = RoundedCornerShape(12.dp)

/**
 * UI Craft matte top-lit carbon surface with locked 25dp squircle default,
 * 19% crisp border, 22% top-edge sheen, and optional 3.5dp left accent bar selection.
 */
fun Modifier.craftSurface(
    cornerRadius: Dp = 25.dp,
    topColor: Color = CraftSurfaceTop,
    bottomColor: Color = CraftSurfaceBottom,
    borderColor: Color = CraftBorder,
    topSheenColor: Color = CraftTopSheen,
    leftAccentColor: Color? = null
): Modifier = composed {
    val isTv = LocalIsAndroidTv.current
    val effectiveTop = if (isTv && topColor == CraftSurfaceTop) Color(0xFF202634) else topColor
    val effectiveBottom = if (isTv && bottomColor == CraftSurfaceBottom) Color(0xFF161B25) else bottomColor
    val effectiveBorder = if (isTv && borderColor == CraftBorder) Color(0x45FFFFFF) else borderColor
    val shape = remember(cornerRadius) { RoundedCornerShape(cornerRadius) }
    val bgBrush = remember(effectiveTop, effectiveBottom) {
        Brush.verticalGradient(listOf(effectiveTop, effectiveBottom))
    }
    this
        .clip(shape)
        .background(bgBrush, shape)
        .drawWithCache {
            val strokePx = 1.dp.toPx()
            val sheenStrokePx = 1.25.dp.toPx()
            val radiusPx = cornerRadius.toPx()
            val corner = CornerRadius(radiusPx, radiusPx)
            val borderStroke = Stroke(width = strokePx)
            val borderTopLeft = Offset(strokePx / 2f, strokePx / 2f)
            val borderSize = Size(
                (size.width - strokePx).coerceAtLeast(0f),
                (size.height - strokePx).coerceAtLeast(0f)
            )
            val inset = (radiusPx * 0.65f).coerceAtMost(size.width * 0.28f)
            val sheenStartX = inset
            val sheenEndX = (size.width - inset).coerceAtLeast(sheenStartX + 1f)
            val sheenBrush = Brush.horizontalGradient(
                colors = listOf(Color.Transparent, topSheenColor, Color.Transparent),
                startX = sheenStartX,
                endX = sheenEndX
            )
            val barWidth = 3.5.dp.toPx()
            val verticalMargin = 14.dp.toPx().coerceAtMost(size.height * 0.22f)
            val barHeight = (size.height - verticalMargin * 2f).coerceAtLeast(12.dp.toPx())
            val barCorner = CornerRadius(barWidth, barWidth)

            onDrawWithContent {
                drawContent()
                // Crisp perimeter border (~19% white on phone, slightly brighter on TV)
                drawRoundRect(
                    color = effectiveBorder,
                    topLeft = borderTopLeft,
                    size = borderSize,
                    cornerRadius = corner,
                    style = borderStroke
                )
                // Subtle 22% top-edge sheen along the top rim
                drawLine(
                    brush = sheenBrush,
                    start = Offset(sheenStartX, strokePx),
                    end = Offset(sheenEndX, strokePx),
                    strokeWidth = sheenStrokePx,
                    cap = StrokeCap.Round
                )
                // Locked 3.5dp Left Accent Bar Selection (no full-perimeter neon glow)
                if (leftAccentColor != null) {
                    drawRoundRect(
                        color = leftAccentColor,
                        topLeft = Offset(0f, verticalMargin),
                        size = Size(barWidth, barHeight),
                        cornerRadius = barCorner
                    )
                }
            }
        }
}

/**
 * Sunken Deep Well surface (#040507 on phones, subtly lifted on Android TV) for inputs, badges, and metric wells.
 */
fun Modifier.craftDeepWell(
    cornerRadius: Dp = 14.dp,
    borderColor: Color = CraftBorderSubtle
): Modifier = composed {
    val isTv = LocalIsAndroidTv.current
    val effectiveBg = if (isTv) Color(0xFF141923) else CraftDeepWell
    val effectiveBorder = when {
        !isTv -> borderColor
        borderColor == CraftBorderSubtle -> Color(0x33FFFFFF)
        borderColor == CraftBorder -> Color(0x45FFFFFF)
        else -> borderColor
    }
    val shape = remember(cornerRadius) { RoundedCornerShape(cornerRadius) }
    this
        .clip(shape)
        .background(effectiveBg, shape)
        .border(1.dp, effectiveBorder, shape)
}

/**
 * Tactile Spring Press (scale 0.95f over 140ms cubic-bezier(0.2, 0.8, 0.2, 1)).
 */
fun Modifier.tactilePress(
    interactionSource: MutableInteractionSource,
    pressedScale: Float = 0.95f
): Modifier = composed {
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) pressedScale else 1f,
        animationSpec = tween(durationMillis = 140, easing = TactilePressEasing),
        label = "tactile_press_scale"
    )
    this.graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

/**
 * Calm matte satin button with tactile 0.95x press and zero neon glow.
 */
@Composable
fun CraftSatinButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    cornerRadius: Dp = 12.dp,
    topColor: Color = MutedSageSatinTop,
    bottomColor: Color = MutedSageSatinBottom,
    borderColor: Color = MutedSage.copy(alpha = 0.48f),
    content: @Composable () -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    val shape = remember(cornerRadius) { RoundedCornerShape(cornerRadius) }
    val backgroundBrush = remember(enabled, topColor, bottomColor) {
        Brush.verticalGradient(
            if (enabled) listOf(topColor, bottomColor)
            else listOf(CraftSurfaceElevated.copy(alpha = 0.5f), CraftDeepWell)
        )
    }
    Box(
        modifier = modifier
            .tactilePress(interactionSource)
            .clip(shape)
            .background(brush = backgroundBrush, shape = shape)
            .border(
                width = 1.dp,
                color = if (enabled) borderColor else CraftBorderSubtle,
                shape = shape
            )
            .tvFocusHighlight(cornerRadius = cornerRadius)
            .clickable(
                enabled = enabled,
                interactionSource = interactionSource,
                indication = androidx.compose.material3.ripple(color = MutedSage.copy(alpha = 0.22f)),
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        content()
    }
}

/**
 * Fading Edge Hairline Divider — transparent -> 17% white -> transparent.
 */
@Composable
fun FadingEdgeDivider(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(FadingDividerBrush)
    )
}

/**
 * Subtle living breathing dot — ONLY animated when `isActive` is genuinely true.
 */
@Composable
fun BreathingStatusDot(
    isActive: Boolean,
    activeColor: Color = MutedSage,
    idleColor: Color = CraftTextMuted,
    size: Dp = 7.dp
) {
    val alpha = if (isActive) {
        val transition = rememberInfiniteTransition(label = "status_breath")
        val anim by transition.animateFloat(
            initialValue = 0.35f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 900, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "status_dot_alpha"
        )
        anim
    } else {
        0.75f
    }

    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background((if (isActive) activeColor else idleColor).copy(alpha = alpha))
    )
}

enum class RunnerTopMode {
    APPS,
    REORDER,
    STORAGE
}

/**
 * Locked Top Mode Pills navigation with crisp 2.5dp matte Muted Sage bottom underline bar.
 */
@Composable
fun TopModePills(
    selectedMode: RunnerTopMode,
    appCount: Int,
    onSelectMode: (RunnerTopMode) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .craftDeepWell(cornerRadius = 16.dp, borderColor = CraftBorder)
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        ModePillItem(
            label = "Apps",
            badge = appCount.toString(),
            selected = selectedMode == RunnerTopMode.APPS,
            onClick = { onSelectMode(RunnerTopMode.APPS) },
            testTag = "mode_pill_apps",
            modifier = Modifier.weight(1f)
        )
        ModePillItem(
            label = "Reorder",
            badge = null,
            selected = selectedMode == RunnerTopMode.REORDER,
            onClick = { onSelectMode(RunnerTopMode.REORDER) },
            testTag = "mode_pill_reorder",
            modifier = Modifier.weight(1f)
        )
        ModePillItem(
            label = "Storage",
            badge = null,
            selected = selectedMode == RunnerTopMode.STORAGE,
            onClick = { onSelectMode(RunnerTopMode.STORAGE) },
            testTag = "mode_pill_storage",
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun ModePillItem(
    label: String,
    badge: String?,
    selected: Boolean,
    onClick: () -> Unit,
    testTag: String,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .height(44.dp)
            .clip(ModePillShape)
            .then(
                if (selected) {
                    Modifier
                        .background(SelectedModePillBrush, ModePillShape)
                        .border(width = 1.dp, color = CraftBorder, shape = ModePillShape)
                } else {
                    Modifier
                }
            )
            .tvFocusHighlight(cornerRadius = 12.dp)
            .clickable(onClick = onClick)
            .testTag(testTag)
    ) {
        Row(
            modifier = Modifier
                .align(Alignment.Center)
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge.copy(
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                ),
                color = if (selected) CraftTextPrimary else CraftTextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (badge != null) {
                Text(
                    text = badge,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.Bold
                    ),
                    color = if (selected) MutedSage else CraftTextMuted
                )
            }
        }

        // Locked 2.5dp matte accent underline bar at the bottom edge of the active pill
        if (selected) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 18.dp)
                    .fillMaxWidth()
                    .height(2.5.dp)
                    .clip(RoundedCornerShape(topStart = 2.dp, topEnd = 2.dp))
                    .background(MutedSage)
            )
        }
    }
}

/**
 * Locked 2-Card Hero Sub-Metrics:
 * - Left sunken card: Saved Data + real linear progress bar (% of total runner footprint)
 * - Right sunken card: Installed MiniApps + real mini vertical bar-chart meter of relative sizes
 */
@Composable
fun HeroSubMetricsRow(
    apps: List<MiniAppItem>,
    overview: StorageOverview,
    onOpenStorage: () -> Unit,
    onOpenReorder: () -> Unit,
    modifier: Modifier = Modifier
) {
    val totalSaved = overview.totalSavedDataBytes + overview.totalOrphanedDataBytes
    val grandTotal = overview.grandTotalBytes.coerceAtLeast(1L)
    val savedFraction = if (overview.grandTotalBytes > 0L) {
        (totalSaved.toFloat() / grandTotal.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }
    val savedPct = (savedFraction * 100f).roundToInt()
    val hasOrphans = overview.orphanedApps.isNotEmpty()

    // Real relative sizes for up to 7 mini-apps for the vertical bar-chart meter
    val barRatios = remember(apps, overview) {
        if (apps.isEmpty()) {
            emptyList()
        } else {
            val weights = apps.take(7).map { app ->
                val dataBytes = overview.perAppUsage[app.storageId]?.totalSavedDataBytes ?: 0L
                (app.folderTotalBytes + dataBytes).coerceAtLeast(1L)
            }
            val peak = weights.maxOrNull()?.coerceAtLeast(1L) ?: 1L
            weights.map { (it.toFloat() / peak.toFloat()).coerceIn(0.18f, 1f) }
        }
    }

    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Card 1: Saved Data + Clean Linear Progress Bar
        Column(
            modifier = Modifier
                .weight(1f)
                .craftDeepWell(cornerRadius = 20.dp, borderColor = CraftBorder)
                .tvFocusHighlight(cornerRadius = 20.dp)
                .clickable(onClick = onOpenStorage)
                .padding(14.dp)
                .testTag("storage_summary_banner"),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "SAVED DATA",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = JetBrainsMonoFontFamily,
                        letterSpacing = 0.8.sp
                    ),
                    color = CraftTextSecondary
                )
                Text(
                    text = if (hasOrphans) "${overview.orphanedApps.size} OLD" else "$savedPct%",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.Bold
                    ),
                    color = if (hasOrphans) BurntAmber else MutedSage
                )
            }

            Text(
                text = formatFileSize(totalSaved),
                style = MaterialTheme.typography.displaySmall.copy(
                    fontSize = 21.sp,
                    lineHeight = 25.sp,
                    fontWeight = FontWeight.Bold
                ),
                color = CraftTextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            // Clean matte linear progress bar (zero glow)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(5.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(CraftSurfaceElevated)
            ) {
                if (savedFraction > 0f) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(savedFraction.coerceAtLeast(0.06f))
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(3.dp))
                            .background(MutedSage)
                    )
                }
            }

            Text(
                text = "Total ${formatFileSize(overview.grandTotalBytes)}",
                style = MaterialTheme.typography.labelSmall,
                color = CraftTextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        // Card 2: Installed Apps + Real Mini Vertical Bar-Chart Meter
        Column(
            modifier = Modifier
                .weight(1f)
                .craftDeepWell(cornerRadius = 20.dp, borderColor = CraftBorder)
                .tvFocusHighlight(cornerRadius = 20.dp)
                .clickable(onClick = onOpenReorder)
                .padding(14.dp)
                .testTag("hero_apps_metric_card"),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "MINI-APPS",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = JetBrainsMonoFontFamily,
                        letterSpacing = 0.8.sp
                    ),
                    color = CraftTextSecondary
                )
                Text(
                    text = formatFileSize(overview.totalAppFoldersBytes),
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.Bold
                    ),
                    color = StealthBlue,
                    maxLines = 1
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Bottom
            ) {
                Text(
                    text = apps.size.toString(),
                    style = MaterialTheme.typography.displaySmall.copy(
                        fontSize = 22.sp,
                        lineHeight = 25.sp,
                        fontWeight = FontWeight.Bold
                    ),
                    color = CraftTextPrimary
                )

                // Real mini vertical bar-chart meter representing installed app footprints
                Row(
                    modifier = Modifier.height(22.dp),
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                    verticalAlignment = Alignment.Bottom
                ) {
                    val slots = 7
                    for (i in 0 until slots) {
                        val ratio = barRatios.getOrNull(i)
                        val isReal = ratio != null
                        val heightFrac = ratio ?: 0.14f
                        Box(
                            modifier = Modifier
                                .width(5.dp)
                                .fillMaxHeight(heightFrac)
                                .clip(RoundedCornerShape(2.dp))
                                .background(
                                    if (isReal) {
                                        if (i == 0) MutedSage else StealthBlue.copy(alpha = 0.72f)
                                    } else {
                                        CraftSurfaceElevated
                                    }
                                )
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(1.dp))

            Text(
                text = if (apps.size > 1) "Tap to reorder list" else "Local HTML/JS runtime",
                style = MaterialTheme.typography.labelSmall,
                color = CraftTextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * Clean matte Circular Progress Ring (`prob-ring`) for percentage readouts in list rows.
 * Strictly zero outer glow.
 */
@Composable
fun CircularShareRing(
    fraction: Float,
    ringColor: Color = MutedSage,
    trackColor: Color = CraftSurfaceElevated,
    size: Dp = 40.dp,
    strokeWidth: Dp = 3.5.dp,
    label: String? = null,
    modifier: Modifier = Modifier
) {
    val clamped = fraction.coerceIn(0f, 1f)
    val displayLabel = label ?: "${(clamped * 100f).roundToInt()}%"

    Box(
        modifier = modifier.size(size),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.matchParentSize()) {
            val strokePx = strokeWidth.toPx()
            val inset = strokePx / 2f
            val arcSize = Size(this.size.width - strokePx, this.size.height - strokePx)
            val arcStroke = Stroke(width = strokePx, cap = StrokeCap.Round)
            val topLeft = Offset(inset, inset)
            drawArc(
                color = trackColor,
                startAngle = 0f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = arcStroke
            )
            if (clamped > 0f) {
                drawArc(
                    color = ringColor,
                    startAngle = -90f,
                    sweepAngle = max(8f, clamped * 360f),
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = arcStroke
                )
            }
        }
        Text(
            text = displayLabel,
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = JetBrainsMonoFontFamily,
                fontSize = 9.5.sp,
                fontWeight = FontWeight.Bold
            ),
            color = if (clamped > 0f) CraftTextPrimary else CraftTextMuted,
            maxLines = 1
        )
    }
}

/**
 * Compact icon button with crisp dark glass well and 48dp accessible hit area.
 */
@Composable
fun CraftIconAction(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tintBackground: Color = CraftDeepWell,
    borderColor: Color = CraftBorder,
    iconSize: Dp = 38.dp,
    content: @Composable () -> Unit
) {
    Box(
        modifier = modifier
            .minimumInteractiveComponentSize()
            .size(iconSize)
            .clip(CraftIconActionShape)
            .background(tintBackground, CraftIconActionShape)
            .border(1.dp, borderColor, CraftIconActionShape)
            .tvFocusHighlight(cornerRadius = 12.dp)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        content()
    }
}

/**
 * Inline Ask confirmation strip (`Keep` / `Delete`) — replaces disruptive modal popups for quick actions.
 */
@Composable
fun InlineAskConfirmBar(
    prompt: String,
    confirmLabel: String = "Delete",
    confirmColor: Color = BurntAmber,
    onKeep: () -> Unit,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .craftDeepWell(cornerRadius = 14.dp, borderColor = confirmColor.copy(alpha = 0.5f))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = prompt,
            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
            color = CraftTextPrimary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(9.dp))
                .background(CraftSurfaceElevated)
                .border(1.dp, CraftBorder, RoundedCornerShape(9.dp))
                .tvFocusHighlight(cornerRadius = 9.dp)
                .clickable(onClick = onKeep)
                .padding(horizontal = 12.dp, vertical = 8.dp)
        ) {
            Text(
                text = "Keep",
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = CraftTextSecondary
            )
        }
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(9.dp))
                .background(confirmColor.copy(alpha = 0.2f))
                .border(1.dp, confirmColor.copy(alpha = 0.65f), RoundedCornerShape(9.dp))
                .tvFocusHighlight(cornerRadius = 9.dp)
                .clickable(onClick = onConfirm)
                .padding(horizontal = 12.dp, vertical = 8.dp)
        ) {
            Text(
                text = confirmLabel,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                color = confirmColor
            )
        }
    }
}

/**
 * Helper to create a stealth blue satin button (for rename / utility secondary CTA).
 */
@Composable
fun CraftUtilityButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    cornerRadius: Dp = 12.dp,
    content: @Composable () -> Unit
) {
    CraftSatinButton(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        cornerRadius = cornerRadius,
        topColor = StealthBlueSatinTop,
        bottomColor = StealthBlueSatinBottom,
        borderColor = StealthBlue.copy(alpha = 0.45f),
        content = content
    )
}
