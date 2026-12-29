package uk.plexpoint.dotcha

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.vosk.LibVosk
import org.vosk.LogLevel
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.util.zip.ZipInputStream

/** The only audio input is the existing WebRTC mic. There is no second AudioRecord.
 * No PCM, recognized conversation or partial hypothesis is logged or written to disk. */
class LocalSpeech(private val app: Context, private val scope: CoroutineScope) {
    private data class Frame(val pcm: ByteArray, val rate: Int, val at: Long)
    private class Input {
        val channel = Channel<Frame>(64)
        @Volatile var overflow = false
    }
    @Volatile private var source: Input? = null
    private var worker: Job? = null
    private var generation = 0L
    private val loading = Mutex()
    private var english: Model? = null

    fun feed(pcm: ByteArray, rate: Int) {
        val listener = source ?: return
        if (!listener.channel.trySend(Frame(pcm.copyOf(), rate, nowMs())).isSuccess) listener.overflow = true
    }

    fun stop() {
        generation++
        source?.channel?.cancel()
        source = null
        worker?.cancel()
        worker = null
    }

    fun start(onReady: () -> Unit, onPhrase: (String) -> Unit, onFailure: (String) -> Unit) {
        stop()
        val token = generation
        worker = scope.launch {
            try {
                val phrase = if (Language.locale.language == "en") englishPhrase(token, onReady)
                else devicePhrase(token, onReady)
                if (token == generation) {
                    source = null
                    onPhrase(phrase)
                }
            } catch (c: CancellationException) { throw c }
            catch (_: LinkageError) {
                if (token == generation) onFailure(tr("On-device English recognition is unavailable. Use the camera button."))
            } catch (e: Exception) {
                if (token == generation) onFailure(tr((e as? Failure)?.reason ?: "Can’t share the call microphone. Use the camera button."))
            } finally {
                if (token == generation) {
                    source?.channel?.cancel()
                    source = null
                }
            }
        }
    }

    private suspend fun model() = loading.withLock {
        english ?: withContext(Dispatchers.IO) {
            val root = app.noBackupFilesDir
            val directory = File(root, "vosk-model-small-en-us-0.15")
            val marker = File(directory, "installed")
            if (!marker.isFile) {
                val prefix = directory.canonicalPath + File.separator
                ZipInputStream(app.assets.open("commands-en.zip").buffered()).use { zip ->
                    while (true) {
                        val entry = zip.nextEntry ?: break
                        if (entry.isDirectory) continue
                        val destination = File(root, entry.name)
                        check(destination.canonicalPath.startsWith(prefix))
                        destination.parentFile?.mkdirs()
                        destination.outputStream().buffered().use { zip.copyTo(it) }
                    }
                }
                marker.writeText("0.15")
            }
            LibVosk.setLogLevel(LogLevel.WARNINGS)
            Model(directory.absolutePath).also { english = it }
        }
    }

    private suspend fun englishPhrase(token: Long, onReady: () -> Unit): String {
        val model = model()
        val mic = Input()
        // Use an open vocabulary. A restricted grammar could turn "don't check..." into a request.
        return withContext(Dispatchers.Default) {
            val decoder = Recognizer(model, 16000f)
            try {
                decoder.setWords(true)
                withContext(Dispatchers.Main.immediate) {
                    if (generation != token) throw CancellationException()
                    source = mic
                }
                var active = false
                var opened = nowMs()
                while (isActive) {
                    val frame = withTimeoutOrNull(3500) { mic.channel.receive() }
                        ?: throw Failure("Can’t share the call microphone. Use the camera button.")
                    if (mic.overflow || nowMs() - frame.at > 1200L) {
                        // A truncated negation must not become a valid command.
                        throw Failure("Speech recognition stopped")
                    }
                    if (!active) {
                        active = true
                        opened = nowMs()
                        withContext(Dispatchers.Main.immediate) { if (generation == token) onReady() }
                    }
                    val bytes = to16k(frame.pcm, frame.rate)
                    if (decoder.acceptWaveForm(bytes, bytes.size)) {
                        val result = JSONObject(decoder.result)
                        val text = result.optString("text").trim()
                        val words = result.optJSONArray("result")
                        if (text.isNotBlank()) {
                            if (words == null || words.length() == 0 || nowMs() - frame.at >= 1500) return@withContext ""
                            val minimum = if (words.length() == 1) .90 else .70
                            for (index in 0 until words.length()) {
                                if (words.getJSONObject(index).optDouble("conf", 0.0) < minimum) return@withContext ""
                            }
                            return@withContext text
                        }
                    }
                    if (nowMs() - opened >= 45000L) return@withContext ""
                }
                throw CancellationException()
            } finally {
                mic.channel.cancel()
                decoder.close()
            }
        }
    }

    private suspend fun devicePhrase(token: Long, onReady: () -> Unit): String = coroutineScope {
        if (!SpeechRecognizer.isOnDeviceRecognitionAvailable(app)) throw Failure("Allow speech recognition in Settings or use the camera button.")
        val recognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(app)
        val (read, write) = ParcelFileDescriptor.createPipe()
        val result = CompletableDeferred<String>()
        val mic = Input()
        val opened = nowMs()
        var lastPartial: Long? = null
        val ready = CompletableDeferred<Unit>()
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Language.tag)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, read)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, 16000)
            putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, Commands(Language.tag).phrases.hints)
        }
        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { ready.complete(Unit) }
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
            override fun onPartialResults(partialResults: Bundle?) { lastPartial = nowMs() }
            override fun onError(error: Int) {
                ready.complete(Unit)
                if (error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT || error == SpeechRecognizer.ERROR_NO_MATCH)
                    result.complete("")
                else result.completeExceptionally(Failure("Speech recognition is restricted during calls. Use the camera button."))
            }
            override fun onResults(results: Bundle?) {
                ready.complete(Unit)
                val recent = nowMs() - opened < 49000 && nowMs() - (lastPartial ?: nowMs()) < 4000
                result.complete(if (!recent || mic.overflow) "" else
                    results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty())
            }
        })
        val writer = launch(Dispatchers.IO) {
            try {
                ParcelFileDescriptor.AutoCloseOutputStream(write).use { output ->
                    for (frame in mic.channel) {
                        if (!currentCoroutineContext().isActive) break
                        if (nowMs() - frame.at > 1500L || mic.overflow) {
                            result.completeExceptionally(Failure("Speech recognition stopped"))
                            break
                        }
                        output.write(to16k(frame.pcm, frame.rate))
                    }
                }
            } catch (_: java.io.IOException) { /* The system recognizer closes the read side at end-of-speech. */ }
        }
        try {
            source = mic
            recognizer.startListening(intent)
            if (withTimeoutOrNull(5000L) { ready.await() } == null) throw Failure("Can’t share the call microphone. Use the camera button.")
            if (generation == token && !result.isCompleted) onReady()
            withTimeoutOrNull(45000L) { result.await() } ?: ""
        } finally {
            if (source === mic) source = null
            mic.channel.cancel()
            recognizer.cancel()
            recognizer.destroy()
            runCatching { read.close() }
            runCatching { write.close() }
            writer.cancel()
        }
    }
}
