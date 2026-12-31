package uk.plexpoint.dotcha

import android.content.Context
import android.media.AudioFormat
import android.media.MediaRecorder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONObject
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.Logging
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.audio.JavaAudioDeviceModule
import java.nio.ByteBuffer
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

interface VoiceMedia {
    val connected: Boolean
    val failed: Boolean
    suspend fun offer(): String
    suspend fun accept(answer: String)
    fun live(muted: Boolean)
    fun mute(value: Boolean)
    fun sample(complete: (VoiceLevels) -> Unit)
    fun close()
}

class VoicePeer(
    private val app: Context,
    private val input: (ByteArray, Int) -> Unit,
    private val outputBegan: () -> Unit,
    private val audioFailed: () -> Unit
) : VoiceMedia {
    companion object {
        private var initialized = false
        @Synchronized internal fun initialize(context: Context) {
            if (initialized) return
            PeerConnectionFactory.initialize(
                PeerConnectionFactory.InitializationOptions.builder(context).setEnableInternalTracer(false).createInitializationOptions()
            )
            Logging.enableLogToDebugOutput(Logging.Severity.LS_NONE)
            initialized = true
        }
        fun isOutput(data: ByteBuffer): Boolean {
            if (data.remaining() !in 1..4096) return false
            val bytes = ByteArray(data.remaining())
            data.duplicate().get(bytes)
            return runCatching { JSONObject(String(bytes, Charsets.UTF_8)).optString("type") == "output_audio_buffer.started" }
                .getOrDefault(false)
        }
    }

    @Volatile private var closed = false
    @Volatile private var sending = false
    private var audio: JavaAudioDeviceModule? = null
    private var factory: PeerConnectionFactory? = null
    private var source: AudioSource? = null
    private var track: AudioTrack? = null
    private var channel: DataChannel? = null
    private var connection: PeerConnection? = null
    private val pc get() = connection ?: throw CancellationException()
    private var previousMic: AudioEnergy? = null
    private var previousOutput: AudioEnergy? = null
    override val connected get() = !closed && pc.connectionState() == PeerConnection.PeerConnectionState.CONNECTED
    override val failed get() = closed || pc.connectionState() in setOf(
        PeerConnection.PeerConnectionState.FAILED, PeerConnection.PeerConnectionState.CLOSED
    )
    private val constraints = MediaConstraints()

    init {
        try {
            initialize(app)
            val module = JavaAudioDeviceModule.builder(app)
                .setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
                .setAudioFormat(AudioFormat.ENCODING_PCM_16BIT)
                .setUseStereoInput(false)
                .setEnableVolumeLogger(false)
                .setSamplesReadyCallback { samples ->
                    if (sending && !closed && samples.channelCount == 1 && samples.audioFormat == AudioFormat.ENCODING_PCM_16BIT)
                        input(samples.data, samples.sampleRate)
                }
                .setAudioRecordErrorCallback(object : JavaAudioDeviceModule.AudioRecordErrorCallback {
                    override fun onWebRtcAudioRecordInitError(message: String) { if (!closed) audioFailed() }
                    override fun onWebRtcAudioRecordError(message: String) { if (!closed) audioFailed() }
                    override fun onWebRtcAudioRecordStartError(code: JavaAudioDeviceModule.AudioRecordStartErrorCode, message: String) {
                        if (!closed) audioFailed()
                    }
                }).createAudioDeviceModule()
            audio = module
            module.setMicrophoneMute(true)
            val fac = PeerConnectionFactory.builder().setAudioDeviceModule(module).createPeerConnectionFactory()
            factory = fac
            val config = PeerConnection.RTCConfiguration(emptyList()).apply {
                sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
                bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
            }
            connection = fac.createPeerConnection(config, object : PeerConnection.Observer {
                override fun onSignalingChange(state: PeerConnection.SignalingState) = Unit
                override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) = Unit
                override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
                override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) = Unit
                override fun onIceCandidate(candidate: IceCandidate) = Unit
                override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>) = Unit
                override fun onAddStream(stream: MediaStream) = Unit
                override fun onRemoveStream(stream: MediaStream) = Unit
                override fun onDataChannel(dc: DataChannel) = Unit
                override fun onRenegotiationNeeded() = Unit
            }) ?: throw Failure("Couldn’t prepare voice connection.")
            pc.setAudioRecording(false)
            pc.setAudioPlayout(false)
            val src = fac.createAudioSource(constraints)
            source = src
            val mic = fac.createAudioTrack("microphone", src)
            track = mic
            mic.setEnabled(false)
            pc.addTrack(mic, listOf("dotglasses"))
            val events = pc.createDataChannel("oai-events", DataChannel.Init())
                ?: throw Failure("Couldn’t open the audio channel.")
            channel = events
            events.registerObserver(object : DataChannel.Observer {
                override fun onBufferedAmountChange(previousAmount: Long) = Unit
                override fun onStateChange() = Unit
                override fun onMessage(buffer: DataChannel.Buffer) {
                    if (!closed && !buffer.binary && isOutput(buffer.data)) outputBegan()
                }
            })
        } catch (error: Exception) {
            close()
            throw Failure("Couldn’t prepare voice connection.")
        }
    }

    private suspend fun sdpStep(block: (SdpObserver) -> Unit): SessionDescription? =
        suspendCancellableCoroutine { continuation ->
            block(object : SdpObserver {
                override fun onCreateSuccess(sdp: SessionDescription) {
                    if (continuation.isActive) continuation.resume(sdp)
                }
                override fun onSetSuccess() {
                    if (continuation.isActive) continuation.resume(null)
                }
                override fun onCreateFailure(error: String) = fail()
                override fun onSetFailure(error: String) = fail()
                private fun fail() {
                    if (continuation.isActive) continuation.resumeWithException(Failure("Couldn’t prepare voice connection."))
                }
            })
        }

    override suspend fun offer(): String {
        val local = sdpStep { pc.createOffer(it, constraints) } ?: throw Failure("Couldn’t prepare voice connection.")
        sdpStep { pc.setLocalDescription(it, local) }
        return local.description
    }

    override suspend fun accept(answer: String) {
        if (!validSdp(answer)) throw Failure("Unknown Dot audio response format.")
        sdpStep { pc.setRemoteDescription(it, SessionDescription(SessionDescription.Type.ANSWER, answer)) }
    }

    override fun live(muted: Boolean) {
        if (!connected) throw Failure("Audio disconnected.")
        pc.setAudioPlayout(true)
        pc.setAudioRecording(true)
        mute(muted)
    }

    override fun mute(value: Boolean) {
        if (closed) return
        sending = !value
        audio?.setMicrophoneMute(value)
        track?.setEnabled(!value)
    }

    override fun sample(complete: (VoiceLevels) -> Unit) {
        if (closed) return
        pc.getStats { report ->
            if (closed) return@getStats
            var mic = 0.0
            var remote = 0.0
            for (stat in report.statsMap.values) {
                val inbound = stat.type == "inbound-rtp"
                if (!inbound && (stat.type != "media-source" || !sending)) continue
                val values = stat.members
                if ((values["kind"] ?: values["mediaType"]) != "audio") continue
                fun number(key: String) = (values[key] as? Number)?.toDouble()
                val energy = number("totalAudioEnergy")
                val duration = number("totalSamplesDuration")
                val sample = if (energy != null && duration != null) AudioEnergy(stat.id, energy, duration) else null
                val amplitude = number("audioLevel")?.takeIf { it in 0.0..1.0 }
                    ?: sample?.rms(if (inbound) previousOutput else previousMic) ?: 0.0
                if (inbound) { previousOutput = sample; remote = maxOf(remote, amplitude) }
                else { previousMic = sample; mic = maxOf(mic, amplitude) }
            }
            if (!closed) complete(VoiceLevels(remote, mic))
        }
    }

    /** Cut both directions before handing the device back to Android. Native
     * WebRTC thread joins can block, so a live call drains them off the UI thread. */
    private fun silence() {
        closed = true
        sending = false
        audio?.setMicrophoneMute(true)
        audio?.setSpeakerMute(true)
        track?.setEnabled(false)
    }

    internal fun finish(scope: CoroutineScope): Job {
        silence()
        return scope.launch(Dispatchers.IO) { runCatching { dispose() } }
    }

    override fun close() {
        if (closed) return
        silence()
        dispose()
    }

    private fun dispose() {
        channel?.unregisterObserver()
        channel?.close()
        channel?.dispose()
        channel = null
        connection?.close()
        connection?.dispose()
        connection = null
        track?.dispose()
        track = null
        source?.dispose()
        source = null
        factory?.dispose()
        factory = null
        audio?.release()
        audio = null
    }
}

/** Convert a WebRTC mono PCM16 callback to 16kHz for the local recognizer. */
fun to16k(data: ByteArray, rate: Int): ByteArray {
    if (rate == 16000) return data.copyOf()
    if (rate !in 8000..96000 || data.size < 2) return byteArrayOf()
    val frames = data.size / 2
    val count = (frames * 16000L / rate).toInt()
    if (count > Int.MAX_VALUE / 2) return byteArrayOf()
    val out = ByteArray(count * 2)
    // Carry the fractional frame so the source index stays floor(i * rate / 16000)
    // without multiplying a growing index or wrapping the PCM buffers.
    var start = 0
    var remainder = 0
    for (i in 0 until count) {
        remainder += rate
        val next = start + remainder / 16000
        remainder %= 16000
        val end = maxOf(start + 1, next)
        var sum = 0
        for (j in start until end) {
            val low = data[j * 2].toInt() and 0xff
            val high = data[j * 2 + 1].toInt()
            sum += low or (high shl 8)
        }
        val sample = sum / (end - start)
        out[i * 2] = sample.toByte()
        out[i * 2 + 1] = (sample shr 8).toByte()
        start = next
    }
    return out
}
