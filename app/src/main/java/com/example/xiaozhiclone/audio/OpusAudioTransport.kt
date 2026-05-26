package com.example.xiaozhiclone.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import com.theeasiestway.opus.Constants
import com.theeasiestway.opus.Opus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Raw PCM16 16k mono <-> Opus packet transport for XiaoZhi websocket binary frames. */
class OpusAudioTransport(private val scope: CoroutineScope) : AudioTransport {
    override val advertisedFormat: String = "opus"
    override var onLevel: (Float) -> Unit = {}

    private val sampleRate = 16_000
    private val channels = 1
    private val inputSource = MediaRecorder.AudioSource.MIC
    private val captureFrameDurationMs = 20
    private val playbackFrameDurationMs = 60
    private val opusBitrate = 32_000
    private val captureFrameSamples = sampleRate * captureFrameDurationMs / 1000
    private val playbackFrameSamples = sampleRate * playbackFrameDurationMs / 1000
    private val frameBytes = captureFrameSamples * channels * 2
    private val captureFrameSize = Constants.FrameSize.Companion._custom(captureFrameSamples)
    private val playbackFrameSize = Constants.FrameSize.Companion._custom(playbackFrameSamples)

    private val codec = Opus().apply {
        encoderInit(Constants.SampleRate.Companion._16000(), Constants.Channels.Companion.mono(), Constants.Application.Companion.voip())
        encoderSetBitrate(Constants.Bitrate.Companion.instance(opusBitrate))
        encoderSetComplexity(Constants.Complexity.Companion.instance(5))
        decoderInit(Constants.SampleRate.Companion._16000(), Constants.Channels.Companion.mono())
    }

    private var record: AudioRecord? = null
    private var track: AudioTrack? = null
    private var job: Job? = null

    override fun startCapture(onFrame: (ByteArray) -> Unit) {
        if (job != null) return
        val min = AudioRecord.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val bufferSize = maxOf(min, frameBytes * 4)
        @Suppress("MissingPermission")
        val audioRecord = AudioRecord(
            inputSource,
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
                var offset = 0
                while (isActive && offset < buffer.size) {
                    val read = audioRecord.read(buffer, offset, buffer.size - offset)
                    if (read <= 0) break
                    offset += read
                }
                if (offset == buffer.size) {
                    onLevel(calculateLevel(buffer, buffer.size))
                    val encoded = codec.encode(buffer, captureFrameSize)
                    if (encoded != null && encoded.isNotEmpty()) onFrame(encoded)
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
        val pcm = codec.decode(frame, playbackFrameSize) ?: return
        val audioTrack = track ?: createTrack().also {
            track = it
            it.play()
        }
        audioTrack.write(pcm, 0, pcm.size)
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
        runCatching { codec.encoderRelease() }
        runCatching { codec.decoderRelease() }
    }
}
