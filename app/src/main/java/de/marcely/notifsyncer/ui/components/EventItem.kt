package de.marcely.notifsyncer.ui.components

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Send
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.marcely.notifsyncer.SyncEvent
import de.marcely.notifsyncer.network.notification.SerializedNotificationAction

@Composable
fun EventItem(event: SyncEvent, onAction: (actionIndex: Int, replyText: String?) -> Unit) {
    Card(modifier = Modifier.padding(vertical = 4.dp).fillMaxWidth()) {
        Column(modifier = Modifier.padding(8.dp)) {
            if (event is SyncEvent.NotificationAbsolute) {
                NotificationAbsoluteUI(event, onAction)
            } else if (event is SyncEvent.NotificationDelta) {
                NotificationDeltaUI(event)
            } else if (event is SyncEvent.NotificationRemoved) {
                Text("Removed: ${event.notificationId}...", style = MaterialTheme.typography.bodySmall)
            } else if (event is SyncEvent.NotificationActionRequest) {
                Text(text = "Action Requested: ${event.replyText ?: "Click"}", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun NotificationDeltaUI(event: SyncEvent.NotificationDelta) {
    Text(text = "Updated: ${event.notificationId}...", style = MaterialTheme.typography.labelSmall)
    event.changes.forEach { prop ->
        Text(text = "• ${prop.type.id}", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun NotificationAbsoluteUI(event: SyncEvent.NotificationAbsolute, onAction: (actionIndex: Int, replyText: String?) -> Unit) {
    /*Row(verticalAlignment = Alignment.CenterVertically) {
        event.branding.iconBinary?.let {
            val bitmap = bytesToBitmap(it)
            Image(bitmap = bitmap.asImageBitmap(), contentDescription = null, modifier = Modifier.size(24.dp))
            Spacer(modifier = Modifier.width(8.dp))
        }
        Text(event.appName, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
    }

    val title = event.title ?: "No Title"
    val text = event.text

    Text(text = title, style = MaterialTheme.typography.bodyLarge)
    text?.let { Text(text = it, style = MaterialTheme.typography.bodyMedium) }

    val actions = event.actions ?: emptyArray()
    if (actions.isNotEmpty()) {
        Row(modifier = Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            actions.forEachIndexed { index, action ->
                if (action.remoteInputs.isNullOrEmpty()) {
                    Button(onClick = { onAction(index, null) }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
                        Text(action.title, fontSize = 10.sp)
                    }
                }
            }
        }

        actions.forEachIndexed { index, action ->
            if (!action.remoteInputs.isNullOrEmpty()) {
                ActionUI(index, action, onAction)
            }
        }
    }*/
}

@Composable
private fun ActionUI(actionIndex: Int, action: SerializedNotificationAction, onAction: (actionIndex: Int, replyText: String?) -> Unit) {
    var replyText by remember { mutableStateOf("") }

    Column(modifier = Modifier.padding(top = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextField(
                value = replyText,
                onValueChange = { replyText = it },
                label = { Text(action.title, fontSize = 10.sp) },
                modifier = Modifier.weight(1f),
                textStyle = MaterialTheme.typography.bodySmall
            )
            IconButton(onClick = { onAction(actionIndex, replyText); replyText = "" }) {
                Icon(Icons.Default.Send, contentDescription = "Send")
            }
        }
    }
}

private fun bytesToBitmap(bytes: ByteArray): Bitmap {
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
}
