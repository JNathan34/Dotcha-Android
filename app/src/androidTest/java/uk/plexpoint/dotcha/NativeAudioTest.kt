package uk.plexpoint.dotcha

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.webrtc.*
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicInteger

/** Real WebRTC, in-process answerer, no microphone, audio playback, API account or external ICE service. */
@RunWith(AndroidJUnit4::class)
class NativeAudioTest {
    private class Answerer : PeerConnection.Observer {
        val events = CompletableDeferred<DataChannel>()
        override fun onSignalingChange(state: PeerConnection.SignalingState) = Unit
        override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) = Unit
        override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
        override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) = Unit
        override fun onIceCandidate(candidate: IceCandidate) = Unit
        override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>) = Unit
        override fun onAddStream(stream: MediaStream) = Unit
        override fun onRemoveStream(stream: MediaStream) = Unit
        override fun onDataChannel(dc: DataChannel) { events.complete(dc) }
        override fun onRenegotiationNeeded() = Unit
    }

    private suspend fun step(apply: (SdpObserver) -> Unit): SessionDescription? {
        val result = CompletableDeferred<SessionDescription?>()
        apply(object : SdpObserver {
            override fun onCreateSuccess(description: SessionDescription) { result.complete(description) }
            override fun onSetSuccess() { result.complete(null) }
            override fun onCreateFailure(error: String) { result.completeExceptionally(AssertionError(error)) }
            override fun onSetFailure(error: String) { result.completeExceptionally(AssertionError(error)) }
        })
        return result.await()
    }

    @Test fun aSilentNativePeerNegotiatesVoiceAndReceivesTheOutputSignal() = runBlocking {
        withTimeout(30000L) {
            val callbacks = AtomicInteger()
            val output = CompletableDeferred<Unit>()
            val client = VoicePeer(ApplicationProvider.getApplicationContext<DotchaApp>(),
                { _, _ -> callbacks.incrementAndGet() }, { output.complete(Unit) }, { callbacks.incrementAndGet() })
            var factory: PeerConnectionFactory? = null
            var remote: PeerConnection? = null
            var events: DataChannel? = null
            try {
                val sdp = client.offer()
                assertTrue(validSdp(sdp))
                assertTrue(sdp.contains("m=application "))
                assertFalse(sdp.contains("m=video "))
                val observer = Answerer()
                val config = PeerConnection.RTCConfiguration(emptyList()).apply {
                    sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
                    bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
                }
                factory = PeerConnectionFactory.builder().createPeerConnectionFactory()
                val pc = checkNotNull(factory.createPeerConnection(config, observer))
                remote = pc
                pc.setAudioRecording(false)
                pc.setAudioPlayout(false)
                step { pc.setRemoteDescription(it, SessionDescription(SessionDescription.Type.OFFER, sdp)) }
                val answer = checkNotNull(step { pc.createAnswer(it, MediaConstraints()) })
                step { pc.setLocalDescription(it, answer) }
                while (pc.iceGatheringState() != PeerConnection.IceGatheringState.COMPLETE) delay(50)
                client.accept(pc.localDescription.description)
                while (!client.connected) { assertFalse(client.failed); delay(50) }
                val channel = observer.events.await()
                events = channel
                assertEquals("oai-events", channel.label())
                while (channel.state() != DataChannel.State.OPEN) delay(30)
                val payload = """{"type":"output_audio_buffer.started"}""".toByteArray()
                assertTrue(channel.send(DataChannel.Buffer(ByteBuffer.wrap(payload), false)))
                output.await()
                val stats = CompletableDeferred<VoiceLevels>()
                client.sample { stats.complete(it) }
                assertEquals(0.0, stats.await().mic, 0.0)
                assertEquals(0, callbacks.get())
                client.close()
                client.close()
                assertFalse(client.connected)
            } finally {
                events?.dispose()
                client.close()
                remote?.dispose()
                factory?.dispose()
            }
        }
    }
}
