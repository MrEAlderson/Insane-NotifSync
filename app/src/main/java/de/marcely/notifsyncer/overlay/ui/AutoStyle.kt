package de.marcely.notifsyncer.overlay.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Dark, high-contrast palette modeled on the Android Auto notification/messaging surfaces. */
internal object AutoColors {
    val PanelBg = Color(0xFF0B0C0E)
    val PanelBorder = Color(0xFF24262B)
    val Card = Color(0xFF1C1D21)
    val ButtonBg = Color(0xFF2E3035)
    val ButtonBgActive = Color(0xFF3C3F46)
    val Accent = Color(0xFF8AB4F8)
    val AccentContainer = Color(0xFF243447)
    val Danger = Color(0xFFC62828)
    val TextPrimary = Color(0xFFF1F3F4)
    val TextBody = Color(0xFFDADCE0)
    val TextSecondary = Color(0xFF9AA0A6)
}

/** Large, glanceable pill button with icon + label, as used for Play / Reply in Android Auto. */
@Composable
internal fun AutoActionButton(
    text: String,
    icon: ImageVector,
    containerColor: Color,
    contentColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Button(
        onClick = onClick,
        colors = ButtonDefaults.buttonColors(containerColor = containerColor, contentColor = contentColor),
        shape = RoundedCornerShape(26.dp),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
        modifier = modifier.height(52.dp)
    ) {
        Icon(imageVector = icon, contentDescription = null, modifier = Modifier.size(22.dp))
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = text,
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/** "now", "5 min", "14:32" or "3 Mar, 14:32" — short like Android Auto's timestamps. */
internal fun formatRelativeTime(timestamp: Long, now: Long): String {
    val diffMin = (now - timestamp).coerceAtLeast(0L) / 60_000L
    if (diffMin < 1) return "now"
    if (diffMin < 60) return "$diffMin min"

    val then = Calendar.getInstance().apply { timeInMillis = timestamp }
    val today = Calendar.getInstance().apply { timeInMillis = now }
    val sameDay = then.get(Calendar.YEAR) == today.get(Calendar.YEAR) &&
            then.get(Calendar.DAY_OF_YEAR) == today.get(Calendar.DAY_OF_YEAR)
    val pattern = if (sameDay) "HH:mm" else "d MMM, HH:mm"
    return SimpleDateFormat(pattern, Locale.getDefault()).format(Date(timestamp))
}
