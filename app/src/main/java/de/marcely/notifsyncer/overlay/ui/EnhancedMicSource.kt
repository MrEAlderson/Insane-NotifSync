package de.marcely.notifsyncer.overlay.ui

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AudioEffect
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.ParcelFileDescriptor
import kotlin.math.abs
import kotlin.math.sqrt

/** Lets the voice UI put the overlay service into microphone-foreground mode while dictating. */
object OverlayMicHost {
    interface Host {
        fun enterMicForeground(): Boolean
        fun exitMicForeground()
    }

    @Volatile
    var host: Host? = null

    fun enter(): Boolean = host?.enterMicForeground() ?: false
    fun exit() { host?.exitMicForeground() }
}

/**
 * Records the microphone for the speech recognizer with everything that helps in a noisy car with
 * a weak microphone, and hands the audio to the recognizer through a pipe
 * (RecognizerIntent.EXTRA_AUDIO_SOURCE, Android 13+):
 *
 * - the VOICE_COMMUNICATION source, which phones tune for speech in noise (noise suppression,
 *   echo cancellation in the audio hardware),
 * - the platform's noise suppressor / gain control / echo canceller effects where available,
 * - an adaptive boost for quiet speech, with a soft limiter instead of hard clipping.
 */
internal class EnhancedMicSource(
    private val onLevel: (Float) -> Unit,
    /** The capture delivers only silence: the app isn't allowed to record right now. */
    private val onBlocked: () -> Unit
) {
    companion object {
        const val SAMPLE_RATE = 16_000
        private const val FRAME = 320 // 20 ms
        private const val TARGET_RMS = 3_500f
        private const val MAX_GAIN = 8f
        private const val LIMIT_KNEE = 24_000f
    }

    private var record: AudioRecord? = null
    private var thread: Thread? = null
    @Volatile private var running = false
    private var readFd: ParcelFileDescriptor? = null
    private var writeFd: ParcelFileDescriptor? = null
    private val effects = mutableListOf<AudioEffect>()

    /** Frames that looked like speech (well above the noise floor). */
    @Volatile var speechFrames = 0
        private set

    /** Starts recording; returns the pipe end for the recognizer, or null if recording isn't possible. */
    @SuppressLint("MissingPermission") // checked by the caller (VoiceReplyController.canListen)
    fun start(): ParcelFileDescriptor? {
        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuf <= 0) return null
        val rec = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuf, FRAME * 2) * 4
            )
        } catch (_: Exception) {
            return null
        }
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            return null
        }

        val session = rec.audioSessionId
        try { if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(session)?.also { it.enabled = true; effects.add(it) } } catch (_: Exception) {}
        try { if (AutomaticGainControl.isAvailable()) AutomaticGainControl.create(session)?.also { it.enabled = true; effects.add(it) } } catch (_: Exception) {}
        try { if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(session)?.also { it.enabled = true; effects.add(it) } } catch (_: Exception) {}

        val pipe = try { ParcelFileDescriptor.createPipe() } catch (_: Exception) {
            releaseRecorder(rec)
            return null
        }
        readFd = pipe[0]
        writeFd = pipe[1]

        try {
            rec.startRecording()
        } catch (_: Exception) {}
        if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            releaseRecorder(rec)
            closeFds()
            return null
        }

        record = rec
        running = true
        val out = writeFd!!
        thread = Thread({ pump(rec, out) }, "overlay-voice-mic").apply { start() }
        return readFd
    }

    private fun pump(rec: AudioRecord, fd: ParcelFileDescriptor) {
        val frame = ShortArray(FRAME)
        val bytes = ByteArray(FRAME * 2)
        var gain = 2f
        var noiseFloor = 300f
        var samples = 0
        var silentSamples = 0
        var blockedChecked = false
        var levelCountdown = 0

        try {
            ParcelFileDescriptor.AutoCloseOutputStream(fd).use { out ->
                while (running) {
                    val n = rec.read(frame, 0, frame.size)
                    if (n < 0) break
                    if (n == 0) continue

                    var sumSq = 0.0
                    var allZero = true
                    for (i in 0 until n) {
                        val v = frame[i].toInt()
                        if (v != 0) allZero = false
                        sumSq += (v * v).toDouble()
                    }
                    val rms = sqrt(sumSq / n).toFloat()

                    // Without permission to record (no foreground), Android delivers pure zeros.
                    if (!blockedChecked) {
                        samples += n
                        if (allZero) silentSamples += n
                        if (samples >= SAMPLE_RATE * 8 / 10) {
                            blockedChecked = true
                            if (silentSamples >= samples) {
                                onBlocked()
                                break
                            }
                        }
                    }

                    // Noise floor: follows quiet parts quickly, loud parts only slowly.
                    noiseFloor = if (rms < noiseFloor) noiseFloor * 0.9f + rms * 0.1f else noiseFloor * 0.998f + rms * 0.002f
                    val isSpeech = rms > noiseFloor * 2.2f && rms > 60f
                    if (isSpeech) {
                        speechFrames++
                        val desired = (TARGET_RMS / rms).coerceIn(1f, MAX_GAIN)
                        // Turn down at once (no clipping), turn up gently (no pumping).
                        gain = if (desired < gain) desired else gain + (desired - gain) * 0.05f
                    }

                    var outSumSq = 0.0
                    for (i in 0 until n) {
                        var v = frame[i] * gain
                        val a = abs(v)
                        if (a > LIMIT_KNEE) {
                            v = (if (v > 0) 1 else -1) * (LIMIT_KNEE + (a - LIMIT_KNEE) * 0.15f)
                        }
                        val sample = v.coerceIn(-32767f, 32767f).toInt()
                        outSumSq += (sample * sample).toDouble()
                        bytes[2 * i] = (sample and 0xFF).toByte()
                        bytes[2 * i + 1] = ((sample shr 8) and 0xFF).toByte()
                    }
                    out.write(bytes, 0, n * 2)

                    if (--levelCountdown <= 0) {
                        levelCountdown = 3
                        onLevel((sqrt(outSumSq / n).toFloat() / 9_000f).coerceIn(0f, 1f))
                    }
                }
            }
        } catch (_: Exception) {
            // The recognizer closed its end: recognition is over.
        }
    }

    fun stop() {
        running = false
        try { thread?.join(300) } catch (_: Exception) {}
        thread = null
        record?.let { releaseRecorder(it) }
        record = null
        closeFds()
    }

    private fun releaseRecorder(rec: AudioRecord) {
        effects.forEach { try { it.release() } catch (_: Exception) {} }
        effects.clear()
        try { rec.stop() } catch (_: Exception) {}
        try { rec.release() } catch (_: Exception) {}
    }

    private fun closeFds() {
        try { readFd?.close() } catch (_: Exception) {}
        try { writeFd?.close() } catch (_: Exception) {}
        readFd = null
        writeFd = null
    }
}
