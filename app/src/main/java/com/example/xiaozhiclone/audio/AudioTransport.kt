package com.example.xiaozhiclone.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

interface AudioTransport {
    val advertisedFormat: String
    var onLevel: (Float) -> Unit
    fun startCapture(onFrame: (ByteArray) -> Unit)
    fun stopCapture()
    fun play(frame: ByteArray)
    fun release()
}

/**
 * Dev transport: records PCM16 16k mono and plays PCM16.
 * XiaoZhi production audio frame is Opus. This class keeps same streaming shape
 * so APK can run while Opus path is deferred.
 */
class PcmDevAudioTransport(private val scope: CoroutineScope) : AudioTransport {
    override val advertisedFormat: String = "pcm16"
    override var onLevel: (Float) -> Unit = {}

    private var record: AudioRecord? = null
    private var track: AudioTrack? = null
    private var job: Job? = null
    private val sampleRate = 16_000
    private val frameBytes = sampleRate * 2 * 60 / 1000

    override fun startCapture(onFrame: (ByteArray) -> Unit) {
        if (job != null) return
        val min = AudioRecord.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val bufferSize = maxOf(min, frameBytes * 4)
        @Suppress("MissingPermission")
        val audioRecord = AudioRecord(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            bufferSize
        )
        record = audioRecord
        audioRecord.startRecording()
        job = scope.launch(Dispatchers.IO) {
            val buffer = ByteArray(frameBytes)
            while (isActive) {
                val read = audioRecord.read(buffer, 0, buffer.size)
                if (read > 0) {
                    onLevel(calculateLevel(buffer, read))
                    onFrame(buffer.copyOf(read))
                }
            }
        }
    }

    override fun stopCapture() {
        job?.cancel()
        job = null
        runCatching { record?.stop() }
        record?.release()
        record = null
    }

    override fun play(frame: ByteArray) {
        val audioTrack = track ?: createTrack().also {
            track = it
            it.play()
        }
        audioTrack.write(frame, 0, frame.size)
    }

    private fun createTrack(): AudioTrack {
        val min = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        return AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(sampleRate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            .setBufferSizeInBytes(maxOf(min, frameBytes * 4))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
    }

    override fun release() {
        stopCapture()
        runCatching { track?.stop() }
        runCatching { track?.release() }
        track = null
    }
}

private var smoothedLevel = 0f

fun calculateLevel(bytes: ByteArray, length: Int): Float {
    if (length < 2) {
        smoothedLevel = 0f
        return 0f
    }
    var sum = 0.0
    var peak = 0
    var count = 0
    var i = 0
    while (i + 1 < length) {
        val sample = ((bytes[i + 1].toInt() shl 8) or (bytes[i].toInt() and 0xff)).toShort().toInt()
        val absSample = kotlin.math.abs(sample)
        if (absSample > peak) peak = absSample
        val normalized = sample / 32768.0
        sum += normalized * normalized
        count++
        i += 2
    }
    if (count == 0) {
        smoothedLevel = 0f
        return 0f
    }
    val rms = kotlin.math.sqrt(sum / count).toFloat()
    val peakNorm = peak / 32768f
    val boosted = ((rms * 6.5f) + (peakNorm * 1.8f)).coerceIn(0f, 1f)
    val target = kotlin.math.sqrt(boosted).coerceIn(0f, 1f)
    smoothedLevel = if (target > smoothedLevel) {
        smoothedLevel * 0.35f + target * 0.65f
    } else {
        smoothedLevel * 0.82f + target * 0.18f
    }
    return smoothedLevel.coerceIn(0f, 1f)
}
