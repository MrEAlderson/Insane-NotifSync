package de.marcely.notifsyncer.overlay.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import de.marcely.notifsyncer.carapps.LauncherApp

/** Experimental car apps: what the notification center shows instead of its list. */
sealed interface OverlayPanelPage {
    data object Notifications : OverlayPanelPage
    data object Apps : OverlayPanelPage
    data class App(val packageName: String) : OverlayPanelPage
}

/** The header of the Apps view and of one app's page: back (on an app page), title, close. */
@Composable
fun AndroidAutoAppsHeader(
    title: String,
    icon: ImageBitmap?,
    reversed: Boolean,
    onBack: () -> Unit,
    onCloseClick: () -> Unit
) {
    val direction = if (reversed) LayoutDirection.Rtl else LayoutDirection.Ltr
    CompositionLocalProvider(LocalLayoutDirection provides direction) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 8.dp, end = 10.dp, top = 12.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack, modifier = Modifier.size(44.dp)) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back",
                    tint = AutoColors.TextPrimary,
                    modifier = Modifier.size(26.dp)
                )
            }
            Spacer(modifier = Modifier.width(4.dp))
            if (icon != null) {
                Image(
                    bitmap = icon,
                    contentDescription = null,
                    modifier = Modifier.size(30.dp).clip(CircleShape)
                )
                Spacer(modifier = Modifier.width(10.dp))
            }
            Text(
                text = title,
                color = AutoColors.TextPrimary,
                fontSize = 22.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            IconButton(onClick = onCloseClick, modifier = Modifier.size(44.dp)) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Close",
                    tint = AutoColors.TextPrimary,
                    modifier = Modifier.size(26.dp)
                )
            }
        }
    }
}

/** The app grid, like Android Auto's launcher: big round icons, a badge with the notification count. */
@Composable
fun AndroidAutoAppsGrid(
    apps: List<LauncherApp>,
    emptyText: String,
    onAppClick: (LauncherApp) -> Unit,
    /** A line above the grid (e.g. that the other device doesn't share). */
    notice: String? = null,
    /** Label each tile with its device: both devices' apps can be in the grid. */
    showDevices: Boolean = false,
    otherDeviceName: String = "Other device"
) {
    if (apps.isEmpty()) {
        Column(
            modifier = Modifier.fillMaxSize().padding(32.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(
                imageVector = Icons.Default.Apps,
                contentDescription = null,
                tint = AutoColors.TextSecondary,
                modifier = Modifier.size(48.dp)
            )
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = emptyText,
                color = AutoColors.TextSecondary,
                fontSize = 16.sp,
                textAlign = TextAlign.Center
            )
        }
        return
    }

    Column(modifier = Modifier.fillMaxSize()) {
        if (notice != null) {
            Text(
                text = notice,
                color = AutoColors.TextSecondary,
                fontSize = 14.sp,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
            )
        }
        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 96.dp),
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 10.dp, end = 10.dp, top = 4.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            items(apps, key = { it.packageName }) { app ->
                val deviceLabel = when {
                    !showDevices -> null
                    app.onBothDevices -> "Both devices"
                    app.onThisDevice -> "This device"
                    else -> otherDeviceName
                }
                AppTile(app = app, deviceLabel = deviceLabel, onClick = { onAppClick(app) })
            }
        }
    }
}

@Composable
private fun AppTile(app: LauncherApp, deviceLabel: String?, onClick: () -> Unit) {
    val icon = rememberLauncherIcon(app)
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            // Not usable here (needs a real Android Auto host): shown, but dimmed.
            .alpha(if (app.unsupported) 0.45f else 1f)
            .padding(vertical = 8.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box {
            Box(
                modifier = Modifier
                    .size(64.dp)
                    .clip(CircleShape)
                    .background(AutoColors.ButtonBg),
                contentAlignment = Alignment.Center
            ) {
                if (icon != null) {
                    Image(bitmap = icon, contentDescription = null, modifier = Modifier.size(64.dp).clip(CircleShape))
                } else {
                    Text(
                        text = app.name.take(1).uppercase(),
                        color = AutoColors.TextPrimary,
                        fontSize = 26.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
            if (app.notificationCount > 0) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .offset(x = 6.dp, y = (-4).dp)
                        .clip(CircleShape)
                        .background(AutoColors.Accent)
                        .padding(horizontal = 7.dp, vertical = 1.dp)
                ) {
                    Text(
                        text = if (app.notificationCount > 99) "99+" else "${app.notificationCount}",
                        color = AutoColors.OnAccent,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
            if (app.isPlaying) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .offset(x = 4.dp, y = 2.dp)
                        .size(24.dp)
                        .clip(CircleShape)
                        .background(AutoColors.Accent),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.GraphicEq,
                        contentDescription = "Playing",
                        tint = AutoColors.OnAccent,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = app.name,
            color = AutoColors.TextPrimary,
            fontSize = 14.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )
        val secondLine = if (app.unsupported) "Not available" else deviceLabel
        if (secondLine != null) {
            Text(
                text = secondLine,
                color = AutoColors.TextSecondary,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
fun rememberLauncherIcon(app: LauncherApp?): ImageBitmap? = remember(app?.iconBitmap, app?.iconDrawable) {
    when {
        app == null -> null
        app.iconBitmap != null -> app.iconBitmap.asImageBitmap()
        app.iconDrawable != null -> runCatching { app.iconDrawable.toBitmap(width = 128, height = 128).asImageBitmap() }.getOrNull()
        else -> null
    }
}

/** The header's button that opens the Apps view. */
@Composable
fun AndroidAutoAppsButton(onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.size(44.dp)) {
        Icon(
            imageVector = Icons.Default.Apps,
            contentDescription = "Apps",
            tint = AutoColors.TextPrimary,
            modifier = Modifier.size(26.dp)
        )
    }
}
