package de.marcely.notifsyncer.overlay.ui

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.TextUnit
import de.marcely.notifsyncer.MessengerApp
import de.marcely.notifsyncer.R
import de.marcely.notifsyncer.settings.SettingsManager
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date

/** Colors of the Android Auto style surfaces, in a night (dark) and a day (light) variant. */
@Immutable
internal data class AutoPalette(
    val PanelBg: Color,
    val PanelBorder: Color,
    val Card: Color,
    /** The heads-up banner, which floats over other apps. */
    val Banner: Color,
    val ButtonBg: Color,
    val ButtonBgActive: Color,
    val Accent: Color,
    val OnAccent: Color,
    val AccentContainer: Color,
    val Danger: Color,
    val TextPrimary: Color,
    val TextBody: Color,
    val TextSecondary: Color,
    val Scrim: Color
)

internal val AutoNightPalette = AutoPalette(
    PanelBg = Color(0xFF0B0C0E),
    PanelBorder = Color(0xFF24262B),
    Card = Color(0xFF1C1D21),
    Banner = Color(0xFF1C1D21),
    ButtonBg = Color(0xFF2E3035),
    ButtonBgActive = Color(0xFF3C3F46),
    Accent = Color(0xFF8AB4F8),
    OnAccent = Color(0xFF0B0C0E),
    AccentContainer = Color(0xFF243447),
    Danger = Color(0xFFC62828),
    TextPrimary = Color(0xFFF1F3F4),
    TextBody = Color(0xFFDADCE0),
    TextSecondary = Color(0xFF9AA0A6),
    Scrim = Color(0xFF303134)
)

internal val AutoDayPalette = AutoPalette(
    PanelBg = Color(0xFFFFFFFF),
    PanelBorder = Color(0xFFDADCE0),
    Card = Color(0xFFF1F3F4),
    Banner = Color(0xFFFFFFFF),
    ButtonBg = Color(0xFFE2E5E9),
    ButtonBgActive = Color(0xFFD1D5DA),
    Accent = Color(0xFF1A73E8),
    OnAccent = Color(0xFFFFFFFF),
    AccentContainer = Color(0xFFD2E3FC),
    Danger = Color(0xFFD93025),
    TextPrimary = Color(0xFF202124),
    TextBody = Color(0xFF3C4043),
    TextSecondary = Color(0xFF5F6368),
    Scrim = Color(0xFF3C4043)
)

internal val LocalAutoPalette = staticCompositionLocalOf { AutoNightPalette }

/** The current palette; use inside composables, e.g. `AutoColors.Card`. */
internal val AutoColors: AutoPalette
    @Composable
    @ReadOnlyComposable
    get() = LocalAutoPalette.current

/**
 * Light or dark as chosen for the app; "System" follows the system's night mode, like Android Auto
 * follows the car's day/night mode.
 */
@Composable
internal fun AutoTheme(content: @Composable () -> Unit) {
    val settings = remember { runCatching { MessengerApp.instance.settingsManager }.getOrNull() }
    val chosen = settings?.appThemeFlow?.collectAsState()?.value ?: SettingsManager.AppTheme.SYSTEM
    val dark = when (chosen) {
        SettingsManager.AppTheme.SYSTEM -> isSystemInDarkTheme()
        SettingsManager.AppTheme.DARK -> true
        SettingsManager.AppTheme.LIGHT -> false
    }
    val palette = if (dark) AutoNightPalette else AutoDayPalette
    CompositionLocalProvider(LocalAutoPalette provides palette, content = content)
}

/** Large, glanceable pill button with icon + label, as used for Play / Reply in Android Auto. */
@Composable
internal fun AutoActionButton(
    text: String,
    icon: ImageVector?,
    containerColor: Color,
    contentColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leading: (@Composable () -> Unit)? = null,
    /**
     * Show only the text, and switch to only the [icon] when the text doesn't fit (narrow
     * banners), instead of an icon plus a cut-off text.
     */
    textOrIcon: Boolean = false
) {
    if (textOrIcon && icon != null && leading == null) {
        Button(
            onClick = onClick,
            colors = ButtonDefaults.buttonColors(containerColor = containerColor, contentColor = contentColor),
            shape = RoundedCornerShape(26.dp),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
            modifier = modifier.height(52.dp)
        ) {
            BoxWithConstraints(contentAlignment = androidx.compose.ui.Alignment.Center) {
                val style = androidx.compose.ui.text.TextStyle(fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                val measurer = androidx.compose.ui.text.rememberTextMeasurer()
                val textWidth = remember(text, measurer) { measurer.measure(text, style, maxLines = 1).size.width }
                if (textWidth <= constraints.maxWidth) {
                    Text(text = text, style = style, maxLines = 1)
                } else {
                    Icon(imageVector = icon, contentDescription = text, modifier = Modifier.size(22.dp))
                }
            }
        }
        return
    }
    Button(
        onClick = onClick,
        colors = ButtonDefaults.buttonColors(containerColor = containerColor, contentColor = contentColor),
        shape = RoundedCornerShape(26.dp),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
        modifier = modifier.height(52.dp)
    ) {
        BoxWithConstraints(contentAlignment = Alignment.Center) {
            val textWidth = rememberTextWidth(text, 16.sp, FontWeight.SemiBold)
            val textFits = textWidth <= maxWidth
            // Long words on a narrow card: without the icon there is room for the text, and where
            // even that isn't enough, the icon says more than a cut-off word.
            val showsPicture = (leading != null || icon != null) && (textWidth + 30.dp <= maxWidth || !textFits)
            val showsText = textFits || !showsPicture || leading != null
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (showsPicture) {
                    if (leading != null) leading()
                    else if (icon != null) Icon(imageVector = icon, contentDescription = text.takeIf { !showsText }, modifier = Modifier.size(22.dp))
                    if (showsText) Spacer(modifier = Modifier.width(8.dp))
                }
                if (showsText) {
                    Text(
                        text = text,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

/** How wide [text] is on one line. */
@Composable
internal fun rememberTextWidth(text: String, fontSize: TextUnit, fontWeight: FontWeight): Dp {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    return remember(text, fontSize, fontWeight, measurer, density) {
        // Rounded up, as the layout does.
        with(density) { (measurer.measure(text, TextStyle(fontSize = fontSize, fontWeight = fontWeight), maxLines = 1).size.width + 1).toDp() }
    }
}

/** The "Clear all" of a header; only its symbol where the words would take the title's room. */
@Composable
internal fun AutoClearAllButton(
    text: String,
    showText: Boolean,
    containerColor: Color,
    contentColor: Color,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .height(40.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(containerColor)
            .clickable(onClick = onClick)
            .padding(horizontal = if (showText) 16.dp else 10.dp),
        contentAlignment = Alignment.Center
    ) {
        if (showText) Text(text = text, color = contentColor, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1)
        else Icon(Icons.Default.DeleteSweep, contentDescription = text, tint = contentColor, modifier = Modifier.size(24.dp))
    }
}

private val avatarColors = listOf(
    Color(0xFF1A73E8), Color(0xFFD93025), Color(0xFF188038), Color(0xFFE37400),
    Color(0xFF9334E6), Color(0xFF007B83), Color(0xFFC5221F), Color(0xFF3949AB)
)

/** Stable color for a contact without a photo, like Android's letter avatars. */
internal fun avatarColorFor(name: String): Color =
    avatarColors[(name.trim().lowercase().hashCode() and Int.MAX_VALUE) % avatarColors.size]

/** A contact photo, or a colored circle with the contact's initial. */
@Composable
internal fun AutoAvatar(
    bitmap: ImageBitmap?,
    name: String,
    size: Dp,
    modifier: Modifier = Modifier
) {
    if (bitmap != null) {
        Image(
            bitmap = bitmap,
            contentDescription = name,
            contentScale = ContentScale.Crop,
            modifier = modifier.size(size).clip(CircleShape)
        )
    } else {
        val initial = name.trim().firstOrNull { it.isLetterOrDigit() }?.uppercase() ?: "?"
        Box(
            modifier = modifier
                .size(size)
                .clip(CircleShape)
                .background(avatarColorFor(name)),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = initial,
                color = Color.White,
                fontSize = (size.value * 0.42f).sp,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

/** Animated bars shown while a message is being read aloud. */
@Composable
internal fun SpeakingWaveform(color: Color, modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "waveform")
    val phases = remember { listOf(0, 120, 240, 360) }
    Row(
        modifier = modifier.size(width = 22.dp, height = 18.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        phases.forEach { offset ->
            val fraction by transition.animateFloat(
                initialValue = 0.25f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 420, delayMillis = offset),
                    repeatMode = RepeatMode.Reverse
                ),
                label = "bar$offset"
            )
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .fillMaxHeight(fraction)
                    .clip(RoundedCornerShape(2.dp))
                    .background(color)
            )
        }
    }
}

/** Large mic that pulses while listening, scaled further by the input level. */
@Composable
internal fun ListeningMic(
    active: Boolean,
    level: Float,
    icon: ImageVector,
    color: Color,
    onColor: Color,
    modifier: Modifier = Modifier,
    size: Dp = 56.dp
) {
    val transition = rememberInfiniteTransition(label = "mic")
    val pulse by transition.animateFloat(
        initialValue = 1f,
        targetValue = 1.18f,
        animationSpec = infiniteRepeatable(tween(700), RepeatMode.Reverse),
        label = "pulse"
    )
    val ringScale = if (active) pulse + level.coerceIn(0f, 1f) * 0.25f else 1f
    // Laid out at the mic's own size; the pulsing ring is drawn beyond it, so it needs no margin.
    Box(modifier = modifier.size(size), contentAlignment = Alignment.Center) {
        Box(
            modifier = Modifier
                .size(size)
                .scale(ringScale)
                .clip(CircleShape)
                .background(color.copy(alpha = if (active) 0.25f else 0f))
        )
        Box(
            modifier = Modifier
                .size(size)
                .clip(CircleShape)
                .background(color),
            contentAlignment = Alignment.Center
        ) {
            Icon(imageVector = icon, contentDescription = null, tint = onColor, modifier = Modifier.size(size * 0.5f))
        }
    }
}

/** stringResource(R.string.time_now), "5 min", "14:32" or "3 Mar, 14:32" — short like Android Auto's timestamps. */
@Composable
internal fun formatRelativeTime(timestamp: Long, now: Long): String {
    val diffMin = ((now - timestamp).coerceAtLeast(0L) / 60_000L).toInt()
    if (diffMin < 1) return stringResource(R.string.time_now)
    if (diffMin < 60) return stringResource(R.string.duration_minutes, diffMin)

    val then = Calendar.getInstance().apply { timeInMillis = timestamp }
    val today = Calendar.getInstance().apply { timeInMillis = now }
    val sameDay = then.get(Calendar.YEAR) == today.get(Calendar.YEAR) &&
            then.get(Calendar.DAY_OF_YEAR) == today.get(Calendar.DAY_OF_YEAR)
    val pattern = if (sameDay) "HH:mm" else stringResource(R.string.pattern_day_time)
    return SimpleDateFormat(pattern, LocalConfiguration.current.locales[0]).format(Date(timestamp))
}
