package de.marcely.notifsyncer.ui.components.settings

import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.marcely.notifsyncer.overlay.SpeechEngineType
import de.marcely.notifsyncer.overlay.WhisperModelSize
import de.marcely.notifsyncer.overlay.stt.ModelState
import de.marcely.notifsyncer.overlay.stt.SpeechModel
import de.marcely.notifsyncer.ui.MainViewModel

private data class EngineInfo(val title: String, val summary: String, val pros: List<String>, val cons: List<String>)

private fun engineInfo(engine: SpeechEngineType): EngineInfo = when (engine) {
    SpeechEngineType.GOOGLE -> EngineInfo(
        title = "Google",
        summary = "Android's built-in speech recognition (Google's service, as used by Assistant and Gboard).",
        pros = listOf("No download", "Shows your words live while you speak", "Understands yes/no instantly"),
        cons = listOf("Needs internet and the Google app", "Weaker with loud road noise or a poor microphone")
    )
    SpeechEngineType.WHISPER -> EngineInfo(
        title = "Whisper (on device)",
        summary = "OpenAI's Whisper, running offline on this device. Trained on huge amounts of real-world, noisy audio.",
        pros = listOf("Copes well with road noise and weak microphones", "Works offline, nothing leaves the device", "About 100 languages"),
        cons = listOf("One-time download", "Text appears after you finish speaking", "Small is more accurate but slower on weak hardware")
    )
    SpeechEngineType.PARAKEET -> EngineInfo(
        title = "Parakeet (on device)",
        summary = "NVIDIA Parakeet TDT v3, running offline on this device. Among the most accurate open speech models.",
        pros = listOf("Most accurate, even in loud cars", "Fast for its accuracy", "Works offline, nothing leaves the device"),
        cons = listOf("25 European languages only (including English and German)", "670 MB download; needs a 64-bit device with about 2 GB of free memory")
    )
}

private fun formatMb(bytes: Long): String = "${(bytes + 500_000) / 1_000_000} MB"

/** Choice of the speech recognizer for voice replies, with downloads for the on-device models. */
@Composable
fun SpeechEngineSettings(viewModel: MainViewModel, enabled: Boolean) {
    val selected by viewModel.overlaySpeechEngine.collectAsStateWithLifecycle()
    val whisperSize by viewModel.overlayWhisperModel.collectAsStateWithLifecycle()
    val states by viewModel.speechModelStates.collectAsStateWithLifecycle()

    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text("Speech Recognition Engine", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            "Turns your spoken replies into text. On-device engines are downloaded once; until then, Google is used.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(8.dp))

        SpeechEngineType.entries.forEach { engine ->
            val isSelected = engine == selected
            val info = engineInfo(engine)
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp)
                    .clickable(enabled = enabled) { viewModel.setOverlaySpeechEngine(engine) },
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(
                    containerColor = if (isSelected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainer
                ),
                border = if (isSelected) BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary) else null
            ) {
                Column(modifier = Modifier.padding(start = 4.dp, end = 14.dp, top = 4.dp, bottom = 12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = isSelected, enabled = enabled, onClick = { viewModel.setOverlaySpeechEngine(engine) })
                        Text(info.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    }
                    Column(modifier = Modifier.padding(start = 12.dp)) {
                        Text(info.summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        // Pros and cons only for the chosen engine, so the list stays short.
                        if (isSelected) {
                            Spacer(modifier = Modifier.height(6.dp))
                            info.pros.forEach { BulletLine("+", it, MaterialTheme.colorScheme.primary) }
                            info.cons.forEach { BulletLine("–", it, MaterialTheme.colorScheme.onSurfaceVariant) }
                        }

                        if (isSelected && engine != SpeechEngineType.GOOGLE) {
                            Spacer(modifier = Modifier.height(10.dp))
                            if (engine == SpeechEngineType.WHISPER) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    WhisperModelSize.entries.forEach { size ->
                                        val model = SpeechModel.forEngine(SpeechEngineType.WHISPER, size)!!
                                        val label = when (size) {
                                            WhisperModelSize.BASE -> "Base · ${formatMb(model.totalBytes)}"
                                            WhisperModelSize.SMALL -> "Small · ${formatMb(model.totalBytes)}"
                                        }
                                        FilterChip(
                                            selected = whisperSize == size,
                                            enabled = enabled,
                                            onClick = { viewModel.setOverlayWhisperModel(size) },
                                            label = { Text(label) }
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.height(6.dp))
                            }
                            if (engine == SpeechEngineType.PARAKEET && Build.SUPPORTED_64_BIT_ABIS.isEmpty()) {
                                Text(
                                    "This device runs 32-bit apps only; Parakeet will likely not fit in memory. Whisper is the safer choice here.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                            }
                            val model = SpeechModel.forEngine(engine, whisperSize)!!
                            ModelDownloadRow(
                                model = model,
                                state = states[model] ?: ModelState.NotDownloaded,
                                vadReady = states[SpeechModel.SILERO_VAD] == ModelState.Ready,
                                enabled = enabled,
                                onDownload = { viewModel.downloadSpeechModel(model) },
                                onCancel = { viewModel.cancelSpeechModelDownload(model) },
                                onDelete = { viewModel.deleteSpeechModel(model) }
                            )
                        }
                    }
                }
            }
        }
        LanguageDetectionSetting(viewModel, states, enabled)
    }
}

/** Experimental: a model of its own that tells which of the chosen languages is spoken. */
@Composable
private fun LanguageDetectionSetting(viewModel: MainViewModel, states: Map<SpeechModel, ModelState>, enabled: Boolean) {
    val on by viewModel.experimentalLanguageDetection.collectAsStateWithLifecycle()
    val model = SpeechModel.LANGUAGE_ID
    Column(modifier = Modifier.padding(vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Language detection (Experimental)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(
                    "With two or more speech languages, a separate on-device model tells which one you speak. " +
                        "Works with Google (Android 13 and newer) and Whisper, not with Parakeet.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Switch(checked = on, enabled = enabled, onCheckedChange = { viewModel.setExperimentalLanguageDetection(it) })
        }
        if (on) {
            Spacer(modifier = Modifier.height(8.dp))
            ModelDownloadRow(
                model = model,
                state = states[model] ?: ModelState.NotDownloaded,
                vadReady = states[SpeechModel.SILERO_VAD] == ModelState.Ready,
                enabled = enabled,
                onDownload = { viewModel.downloadSpeechModel(model) },
                onCancel = { viewModel.cancelSpeechModelDownload(model) },
                onDelete = { viewModel.deleteSpeechModel(model) },
                pendingHint = "Best over Wi-Fi. Until it's downloaded, nothing changes."
            )
        }
    }
}

@Composable
private fun BulletLine(mark: String, text: String, markColor: androidx.compose.ui.graphics.Color) {
    Row(modifier = Modifier.padding(vertical = 1.dp)) {
        Text(mark, style = MaterialTheme.typography.bodySmall, color = markColor, fontWeight = FontWeight.Bold, modifier = Modifier.width(14.dp))
        Text(text, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun ModelDownloadRow(
    model: SpeechModel,
    state: ModelState,
    vadReady: Boolean,
    enabled: Boolean,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit,
    pendingHint: String = "Best over Wi-Fi. Until it's downloaded, Google is used."
) {
    when (state) {
        is ModelState.Downloading -> Column {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(
                    "Downloading… ${formatMb(state.downloadedBytes)} of ${formatMb(state.totalBytes)}",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = onCancel) { Text("Cancel") }
            }
            LinearProgressIndicator(progress = { state.progress }, modifier = Modifier.fillMaxWidth())
        }
        ModelState.Ready -> Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(
                if (vadReady) "Downloaded · ready to use" else "Voice detector missing",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f)
            )
            if (!vadReady) TextButton(onClick = onDownload, enabled = enabled) { Text("Download") }
            TextButton(onClick = onDelete, enabled = enabled) { Text("Delete") }
        }
        else -> Column {
            if (state is ModelState.Failed) {
                Text("Download failed: ${state.message}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                Spacer(modifier = Modifier.height(4.dp))
            }
            val size = model.totalBytes + if (vadReady) 0L else SpeechModel.SILERO_VAD.totalBytes
            OutlinedButton(onClick = onDownload, enabled = enabled) {
                Text("Download (${formatMb(size)})")
            }
            Text(
                pendingHint,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
