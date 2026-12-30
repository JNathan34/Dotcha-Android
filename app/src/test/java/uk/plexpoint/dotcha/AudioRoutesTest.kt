package uk.plexpoint.dotcha

import android.Manifest
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.SoundPool
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.test.core.app.ApplicationProvider
import com.google.common.collect.ImmutableList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.AudioDeviceInfoBuilder
import org.robolectric.shadows.ShadowSoundPool
import org.robolectric.util.ReflectionHelpers
import java.time.Duration

/** Android simulation of both output profiles. Playback requests are observable
 * here, while the final acoustic check still requires paired glasses. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34, 35, 36], qualifiers = "en-rGB")
class AudioRoutesTest {
    private val app get() = ApplicationProvider.getApplicationContext<DotchaApp>()
    private val manager get() = app.getSystemService(AudioManager::class.java)
    private val audio get() = app.model.audio
    private val media = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
    private lateinit var pair: Binding
    private lateinit var glasses: GlassesInfo
    private lateinit var call: ShadowSoundPool
    private lateinit var music: ShadowSoundPool

    private fun pool(field: String): ShadowSoundPool {
        val cues = ReflectionHelpers.getField<CuePool>(audio, field)
        return shadowOf(ReflectionHelpers.getField<SoundPool>(cues, "pool"))
    }

    private fun tick(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    @Before fun setUp() {
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.RECORD_AUDIO)
        val a2dp = AudioDeviceInfoBuilder.newBuilder().setType(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP).build()
        val sco = AudioDeviceInfoBuilder.newBuilder().setType(AudioDeviceInfo.TYPE_BLUETOOTH_SCO).build()
        shadowOf(manager).setAudioDevicesForAttributes(media, ImmutableList.of(a2dp))
        shadowOf(manager).setAvailableCommunicationDevices(listOf(sco))
        val route = requireNotNull(audio.mediaRoute())
        glasses = GlassesInfo("example", route.name, true, true)
        pair = requireNotNull(audio.binding(glasses, route))
        music = pool("mediaCues")
        call = pool("voiceCues")
    }

    private fun load() {
        for (cue in Cue.entries) {
            music.notifyResourceLoaded(cue.resource, true)
            call.notifyResourceLoaded(cue.resource, true)
        }
    }

    private fun counts(pool: ShadowSoundPool, cue: Cue) = pool.getResourcePlaybacks(cue.resource).size

    @Test fun preloadedSamplesFollowTheVerifiedRouteAndStandbyCannotMaskHangup() {
        load()
        val options = Options(volume = 1, quiet = true)
        audio.startSounds(glasses, pair, options)
        assertEquals(1, counts(music, Cue.Connecting))
        runBlocking { audio.begin(glasses, pair, pair.key) }
        assertTrue(audio.route?.bluetooth == true)
        tick(1550)
        assertTrue(counts(call, Cue.Connecting) > 0)
        audio.connected()
        val tone = call.getResourcePlaybacks(Cue.Connected.resource).single()
        assertEquals(options.gain, tone.leftVolume)
        assertEquals(tone.leftVolume, tone.rightVolume)
        assertEquals(0, tone.loop)
        tick(650)
        audio.cue(Cue.Capture, options)
        assertEquals(1, counts(call, Cue.Capture))
        audio.end()
        assertEquals(1, counts(call, Cue.Ended))
        tick(270)
        assertEquals(AudioManager.MODE_NORMAL, manager.mode)
        audio.cue(Cue.Remote, options)
        assertFalse(music.wasResourcePlayed(Cue.Remote.resource))
        tick(1800)
        audio.cue(Cue.Remote, options)
        assertEquals(.12f, music.getResourcePlaybacks(Cue.Remote.resource).single().leftVolume)
        assertEquals(0, counts(music, Cue.Connected) + counts(music, Cue.Ended))
    }

    @Test fun switchingOutputsCannotSendGlassesSoundsToThePhone() {
        load()
        shadowOf(manager).setAudioDevicesForAttributes(media, ImmutableList.of())
        audio.startSounds(glasses, pair, Options())
        tick(250)
        audio.end()
        tick(850)
        assertTrue(Cue.entries.none { music.wasResourcePlayed(it.resource) || call.wasResourcePlayed(it.resource) })
        val different = AudioDeviceInfoBuilder.newBuilder().setType(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP).build()
        shadowOf(manager).setAudioDevicesForAttributes(media, ImmutableList.of(different))
        audio.startSounds(glasses, pair.copy(audio = "another device"), Options())
        tick(1500)
        audio.end()
        tick(700)
        assertEquals(0, counts(music, Cue.Connecting) + counts(music, Cue.Ended))
    }

    @Test fun cancelFromRemoteDuringServiceStartupProducesOneEndWithoutConnectedOrMorePulses() {
        load()
        val model = app.model
        val info = ReflectionHelpers.getField<MutableState<GlassesInfo>>(model.glasses, "info\$delegate")
        info.value = glasses
        ReflectionHelpers.setField(model, "serviceRequested", true)
        model.call.start(Dot("space", "one", "thread", "Test"), Trigger.Remote, pair)
        tick(1600)
        assertEquals(CallPhase.Starting, model.call.phase)
        assertEquals(2, counts(music, Cue.Connecting))
        model.remote.handle(RemoteKey.Next)
        tick(10)
        assertFalse(model.call.busy)
        assertEquals(1, counts(music, Cue.Ended))
        tick(4000)
        assertEquals(0, counts(music, Cue.Connected) + counts(call, Cue.Connected))
        assertEquals(2, counts(music, Cue.Connecting))
        assertEquals(1, counts(music, Cue.Ended))
    }

    @Test fun unpairedRemoteCannotSendFeedbackToAnUnrelatedBluetoothOutput() {
        load()
        audio.startSounds(GlassesInfo(), pair, Options())
        tick(1700)
        audio.end()
        tick(800)
        assertTrue(Cue.entries.none { music.wasResourcePlayed(it.resource) || call.wasResourcePlayed(it.resource) })
    }

    @Test fun focusLossCancelsPlaybackAndLateCallbacksCannotInterruptRedial() {
        load()
        audio.startSounds(glasses, pair, Options())
        runBlocking { audio.begin(glasses, pair, pair.key) }
        val oldFocus = shadowOf(manager).lastAudioFocusRequest.listener
        oldFocus.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        tick(1800)
        assertEquals(AudioManager.MODE_NORMAL, manager.mode)
        assertFalse(call.wasResourcePlayed(Cue.Connecting.resource))
        assertFalse(call.wasResourcePlayed(Cue.Ended.resource))
        audio.startSounds(glasses, pair, Options())
        runBlocking { audio.begin(glasses, pair, pair.key) }
        oldFocus.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        tick(800)
        assertEquals(AudioManager.MODE_IN_COMMUNICATION, manager.mode)
        assertTrue(call.wasResourcePlayed(Cue.Connecting.resource))
        audio.end()
        tick(400)
        assertEquals(AudioManager.MODE_NORMAL, manager.mode)
    }

    @Test fun lateLoadsAndCanceledPreviewsDoNotPlayStalePulses() {
        val options = Options(callSounds = false)
        audio.preview(Cue.Connecting, options)
        audio.preview(Cue.Connected, options)
        load()
        tick(100)
        assertEquals(1, counts(music, Cue.Connected))
        audio.preview(Cue.Connecting, options)
        audio.stopPreview()
        tick(2000)
        assertEquals(1, counts(music, Cue.Connecting))
        audio.startSounds(glasses, pair, options)
        audio.connected()
        audio.end()
        tick(1800)
        assertEquals(1, counts(music, Cue.Connecting))
        assertEquals(1, counts(music, Cue.Connected))
        assertEquals(0, counts(music, Cue.Ended))
    }
}
