package de.marcely.notifsyncer.ui.components.settings

import android.content.Context
import android.os.Build
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.marcely.notifsyncer.R
import de.marcely.notifsyncer.overlay.BubblePosition
import de.marcely.notifsyncer.overlay.FloatingIconForm
import de.marcely.notifsyncer.ui.MainViewModel
import kotlin.math.roundToInt

/**
 * Places the floating bubble: drag it on a miniature of the screen, or set each axis on its own.
 * Every change is saved at once, and a running bubble follows along.
 */
@Composable
internal fun BubblePositionSetting(
    viewModel: MainViewModel,
    enabled: Boolean,
    iconSizeDp: Int,
    bgColorHex: String,
    form: FloatingIconForm,
    hideBackground: Boolean
) {
    val stored by viewModel.overlayIconPosition.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val density = LocalDensity.current.density
    // Asked again after a rotation.
    val configuration = LocalConfiguration.current
    val (screenWidth, screenHeight) = remember(configuration) { screenSize(context) }

    val windowPx = BubblePosition.windowSizePx(iconSizeDp, density)
    val overhang = BubblePosition.overhangPx(density)
    val xAxis = BubblePosition.axis(screenWidth, windowPx, overhang)
    val yAxis = BubblePosition.axis(screenHeight, windowPx, overhang)

    val (storedX, storedY) = stored
    val isDefault = storedX == BubblePosition.UNSET && storedY == BubblePosition.UNSET
    val x = xAxis.clamp(
        if (storedX != BubblePosition.UNSET) storedX else BubblePosition.defaultX(screenWidth, windowPx, overhang)
    )
    val y = yAxis.clamp(
        if (storedY != BubblePosition.UNSET) storedY else BubblePosition.defaultY(screenHeight, windowPx, overhang)
    )

    SettingsHeader(stringResource(R.string.bubble_position))

    Text(
        stringResource(R.string.bubble_position_text),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp)
    )

    ScreenPreview(
        screenWidth = screenWidth,
        screenHeight = screenHeight,
        bubbleShare = windowPx / screenWidth.toFloat(),
        fractionX = xAxis.fractionOf(x),
        fractionY = yAxis.fractionOf(y),
        bgColorHex = bgColorHex,
        form = form,
        hideBackground = hideBackground,
        enabled = enabled,
        onMove = { fx, fy -> viewModel.setOverlayIconPosition(xAxis.pxAt(fx), yAxis.pxAt(fy)) }
    )

    AxisSetting(
        title = stringResource(R.string.bubble_horizontal),
        axis = xAxis,
        px = x,
        presets = listOf(stringResource(R.string.bubble_left) to 0f, stringResource(R.string.bubble_center) to 0.5f, stringResource(R.string.bubble_right) to 1f),
        enabled = enabled,
        onChange = { viewModel.setOverlayIconPosition(it, y) }
    )

    AxisSetting(
        title = stringResource(R.string.bubble_vertical),
        axis = yAxis,
        px = y,
        presets = listOf(stringResource(R.string.bubble_top) to 0f, stringResource(R.string.bubble_middle) to 0.5f, stringResource(R.string.bubble_bottom) to 1f),
        enabled = enabled,
        onChange = { viewModel.setOverlayIconPosition(x, it) }
    )

    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.End
    ) {
        TextButton(enabled = enabled && !isDefault, onClick = { viewModel.resetOverlayIconPosition() }) {
            Icon(Icons.Default.RestartAlt, contentDescription = null, modifier = Modifier.size(18.dp))
            Text(stringResource(R.string.bubble_reset), modifier = Modifier.padding(start = 6.dp))
        }
    }
}

/** A small phone (or tablet) screen in the real screen's proportions, with the bubble on it. */
@Composable
private fun ScreenPreview(
    screenWidth: Int,
    screenHeight: Int,
    bubbleShare: Float,
    fractionX: Float,
    fractionY: Float,
    bgColorHex: String,
    form: FloatingIconForm,
    hideBackground: Boolean,
    enabled: Boolean,
    onMove: (Float, Float) -> Unit
) {
    val currentOnMove by rememberUpdatedState(onMove)
    val previewDescription = stringResource(R.string.bubble_preview)

    BoxWithConstraints(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center
    ) {
        val aspect = screenWidth / screenHeight.toFloat()
        // As tall as 300 dp, unless that gets too wide (landscape, tablets).
        val height = min(300.dp, maxWidth / aspect)
        val width = height * aspect
        // Drawn to scale, but never too small to grab.
        val bubble = (width * bubbleShare).coerceAtLeast(24.dp)

        val density = LocalDensity.current
        val widthPx = with(density) { width.toPx() }
        val heightPx = with(density) { height.toPx() }
        val bubblePx = with(density) { bubble.toPx() }

        // The bubble's center follows the finger.
        fun moveTo(touch: Offset) {
            currentOnMove(
                ((touch.x - bubblePx / 2) / (widthPx - bubblePx).coerceAtLeast(1f)).coerceIn(0f, 1f),
                ((touch.y - bubblePx / 2) / (heightPx - bubblePx).coerceAtLeast(1f)).coerceIn(0f, 1f)
            )
        }

        val frame = RoundedCornerShape(24.dp)
        Box(
            modifier = Modifier
                .size(width, height)
                .clip(frame)
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .border(3.dp, MaterialTheme.colorScheme.outlineVariant, frame)
                .semantics { contentDescription = previewDescription }
                // The lambdas capture the sizes and axes, so they restart when those change.
                .pointerInput(enabled, widthPx, heightPx, bubblePx, screenWidth, screenHeight) {
                    if (enabled) detectTapGestures { moveTo(it) }
                }
                .pointerInput(enabled, widthPx, heightPx, bubblePx, screenWidth, screenHeight) {
                    if (enabled) detectDragGestures(onDragStart = { moveTo(it) }) { change, _ ->
                        change.consume()
                        moveTo(change.position)
                    }
                }
        ) {
            // A hint of a status bar, so it reads as a screen.
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 8.dp)
                    .width(width * 0.28f)
                    .height(5.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.outlineVariant)
            )

            val plate = try {
                Color(android.graphics.Color.parseColor(bgColorHex))
            } catch (_: Exception) {
                Color(0xFF1C1E26)
            }
            val shape = if (form == FloatingIconForm.SQUARE) RoundedCornerShape(35) else CircleShape
            val glyphColor = when {
                hideBackground -> MaterialTheme.colorScheme.onSurfaceVariant
                0.299f * plate.red + 0.587f * plate.green + 0.114f * plate.blue > 0.6f -> Color.Black
                else -> Color(0xFFE2E2E8)
            }
            Box(
                modifier = Modifier
                    .offset {
                        IntOffset(
                            (fractionX * (widthPx - bubblePx)).roundToInt(),
                            (fractionY * (heightPx - bubblePx)).roundToInt()
                        )
                    }
                    .size(bubble)
                    .padding(1.dp)
                    .clip(shape)
                    .background(if (hideBackground) Color.Transparent else plate)
                    .border(2.dp, MaterialTheme.colorScheme.primary, shape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Default.Notifications,
                    contentDescription = null,
                    tint = glyphColor,
                    modifier = Modifier.size(bubble * 0.55f)
                )
            }
        }
    }
}

/** One coordinate: a slider with single-pixel-precise nudge buttons and the three usual spots. */
@Composable
private fun AxisSetting(
    title: String,
    axis: BubblePosition.Axis,
    px: Int,
    presets: List<Pair<String, Float>>,
    enabled: Boolean,
    onChange: (Int) -> Unit
) {
    val fraction = axis.fractionOf(px)
    // One tap on - or + moves by 1 dp.
    val nudge = LocalDensity.current.density.roundToInt().coerceAtLeast(1)

    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f).padding(end = 12.dp)
            )
            Text(
                "${(fraction * 100).roundToInt()} % · $px px",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(enabled = enabled && px > axis.min, onClick = { onChange(axis.clamp(px - nudge)) }) {
                Icon(Icons.Default.Remove, contentDescription = stringResource(R.string.bubble_move_back, title))
            }
            Slider(
                value = fraction,
                enabled = enabled,
                onValueChange = { onChange(axis.pxAt(it)) },
                modifier = Modifier.weight(1f)
            )
            IconButton(enabled = enabled && px < axis.max, onClick = { onChange(axis.clamp(px + nudge)) }) {
                Icon(Icons.Default.Add, contentDescription = stringResource(R.string.bubble_move_forward, title))
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            presets.forEach { (label, target) ->
                FilterChip(
                    selected = px == axis.pxAt(target),
                    enabled = enabled,
                    onClick = { onChange(axis.pxAt(target)) },
                    label = { Text(label) }
                )
            }
        }
    }
}

/** The whole display, in the pixels the overlay window is positioned in. */
private fun screenSize(context: Context): Pair<Int, Int> {
    val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        val bounds = windowManager.maximumWindowMetrics.bounds
        return bounds.width() to bounds.height()
    }
    val metrics = android.util.DisplayMetrics()
    @Suppress("DEPRECATION")
    windowManager.defaultDisplay.getRealMetrics(metrics)
    return metrics.widthPixels to metrics.heightPixels
}
