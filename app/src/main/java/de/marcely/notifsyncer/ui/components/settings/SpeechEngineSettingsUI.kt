package de.marcely.notifsyncer.ui.components.settings

import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.marcely.notifsyncer.R
import de.marcely.notifsyncer.overlay.SpeechEngineType
import de.marcely.notifsyncer.overlay.WhisperModelSize
import de.marcely.notifsyncer.overlay.stt.ModelState
import de.marcely.notifsyncer.overlay.stt.SpeechModel
import de.marcely.notifsyncer.ui.MainViewModel

private data class EngineInfo(val title: String, val summary: String, val pros: List<String>, val cons: List<String>)

@Composable
private fun engineInfo(engine: SpeechEngineType): EngineInfo = when (engine) {
    SpeechEngineType.GOOGLE -> EngineInfo(
        title = "Google",
        summary = stringResource(R.string.speech_google_text),
        pros = listOf(stringResource(R.string.speech_google_pro_1), stringResource(R.string.speech_google_pro_2), stringResource(R.string.speech_google_pro_3)),
        cons = listOf(stringResource(R.string.speech_google_con_1), stringResource(R.string.speech_google_con_2))
    )
    SpeechEngineType.WHISPER -> EngineInfo(
        title = stringResource(R.string.speech_on_device, "Whisper"),
        summary = stringResource(R.string.speech_whisper_text),
        pros = listOf(stringResource(R.string.speech_whisper_pro_1), stringResource(R.string.speech_offline_pro), stringResource(R.string.speech_whisper_pro_3)),
        cons = listOf(stringResource(R.string.speech_whisper_con_1), stringResource(R.string.speech_whisper_con_2), stringResource(R.string.speech_whisper_con_3))
    )
    SpeechEngineType.PARAKEET -> EngineInfo(
        title = stringResource(R.string.speech_on_device, "Parakeet"),
        summary = stringResource(R.string.speech_parakeet_text),
        pros = listOf(stringResource(R.string.speech_parakeet_pro_1), stringResource(R.string.speech_parakeet_pro_2), stringResource(R.string.speech_offline_pro)),
        cons = listOf(stringResource(R.string.speech_parakeet_con_1), stringResource(R.string.speech_parakeet_con_2))
    )
}

@Composable
private fun formatMb(bytes: Long): String = stringResource(R.string.size_mb, (bytes + 500_000) / 1_000_000)

/** Choice of the speech recognizer for voice replies, with downloads for the on-device models. */
@Composable
fun SpeechEngineSettings(viewModel: MainViewModel, enabled: Boolean) {
    val selected by viewModel.overlaySpeechEngine.collectAsStateWithLifecycle()
    val whisperSize by viewModel.overlayWhisperModel.collectAsStateWithLifecycle()
    val states by viewModel.speechModelStates.collectAsStateWithLifecycle()

    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(stringResource(R.string.speech_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            stringResource(R.string.speech_text),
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
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
                                    stringResource(R.string.speech_parakeet_32bit),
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
                Text(stringResource(R.string.speech_detection), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(
                    stringResource(R.string.speech_detection_text),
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
                pendingHint = stringResource(R.string.speech_detection_hint)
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
    pendingHint: String = stringResource(R.string.speech_model_hint)
) {
    when (state) {
        is ModelState.Downloading -> Column {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(
                    stringResource(R.string.speech_downloading, formatMb(state.downloadedBytes), formatMb(state.totalBytes)),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = onCancel) { Text(stringResource(R.string.cancel)) }
            }
            LinearProgressIndicator(progress = { state.progress }, modifier = Modifier.fillMaxWidth())
        }
        ModelState.Ready -> Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(
                if (vadReady) stringResource(R.string.speech_ready) else stringResource(R.string.speech_detector_missing),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f)
            )
            if (!vadReady) TextButton(onClick = onDownload, enabled = enabled) { Text(stringResource(R.string.speech_download)) }
            TextButton(onClick = onDelete, enabled = enabled) { Text(stringResource(R.string.delete)) }
        }
        else -> Column {
            if (state is ModelState.Failed) {
                Text(stringResource(R.string.speech_download_failed, state.message), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                Spacer(modifier = Modifier.height(4.dp))
            }
            val size = model.totalBytes + if (vadReady) 0L else SpeechModel.SILERO_VAD.totalBytes
            OutlinedButton(onClick = onDownload, enabled = enabled) {
                Text(stringResource(R.string.speech_download_size, formatMb(size)))
            }
            Text(
                pendingHint,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
