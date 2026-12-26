package ai.daylight.assistant.voice

import android.annotation.SuppressLint
import android.media.*
import android.media.audiofx.AcousticEchoCanceler
import kotlin.math.abs
import kotlinx.coroutines.*
import okhttp3.*
import okio.ByteString

/** Single-owner queue. The socket reader can invalidate even a partially written chunk. */
internal class LivePlayback {
    private val chunks = ArrayDeque<ByteArray>()
    private var offset = 0
    private var size = 0
    private var flush = false

    @Synchronized fun enqueue(bytes: ByteArray) {
        if (size + bytes.size > GeminiLive.RATE * 2 * 12) throw LiveFailure("Live audio fell behind. Reconnect to retry.")
        chunks.addLast(bytes)
        size += bytes.size
    }

    @Synchronized fun interrupt() {
        chunks.clear()
        size = 0
        offset = 0
        flush = true
    }

    @Synchronized fun pump(reset: () -> Unit, write: (ByteArray, Int) -> Int) {
        if (flush) {
            reset()
            flush = false
        }
        val head = chunks.firstOrNull() ?: return
        val n = write(head, offset)
        check(n in 0..(head.size - offset))
        offset += n
        size -= n
        if (offset == head.size) {
            chunks.removeFirst()
            offset = 0
        }
    }
}

internal class LiveSession(
    private val voice: String,
    private val captions: Boolean,
    private val phase: (VoicePhase) -> Unit,
    private val level: (Float) -> Unit,
    private val transcript: (String) -> Unit,
    private val sockets: WebSocket.Factory = GeminiLive.client
) {
    @Volatile var muted = false
    private val queue = LivePlayback()

    suspend fun run(key: String): Unit = withContext(Dispatchers.IO) {
        val ready = CompletableDeferred<Unit>()
        val ended = CompletableDeferred<LiveFailure>()
        val events = LiveEvents({ ready.complete(Unit) }, queue::enqueue, queue::interrupt) {
            if (captions && isActive) transcript(it)
        }
        fun fail(reason: String) {
            val failure = LiveFailure(reason)
            ready.completeExceptionally(failure)
            ended.complete(failure)
        }
        val socket = sockets.newWebSocket(GeminiLive.request(key), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (!webSocket.send(GeminiLive.setup(voice, captions))) fail(liveError(null))
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (!isActive || ended.isCompleted) return
                try {
                    events.receive(text)
                } catch (e: Exception) {
                    fail((e as? LiveFailure)?.hint ?: "Invalid Gemini Live audio or event. Reconnect to retry.")
                }
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) = fail("Unexpected Gemini Live data.")
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) = fail("Live session ended. Tap Voice to reconnect.")
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = fail(liveError(response?.code))
        })
        try {
            withTimeoutOrNull(20_000) { ready.await() } ?: throw LiveFailure("Gemini Live connection timed out.")
            ensureActive()
            if (!ended.isCompleted) {
                launch { capture(socket) }
                launch { playback() }
            }
            throw ended.await()
        } finally {
            // Cancel drops unsent microphone frames instead of draining them after exit.
            socket.cancel()
            queue.interrupt()
        }
    }

    @SuppressLint("MissingPermission") // ChatScreen requests RECORD_AUDIO before beginVoice.
    private suspend fun capture(socket: WebSocket) {
        val rate = GeminiLive.RATE
        val channel = AudioFormat.CHANNEL_IN_MONO
        val format = AudioFormat.ENCODING_PCM_16BIT
        val min = AudioRecord.getMinBufferSize(rate, channel, format)
        check(min > 0)
        val frame = ByteArray(rate * 2 / 50) // 20 ms, PCM16 LE, no WAV header
        val mic = AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, rate, channel, format,
            maxOf(min * 2, frame.size * 4))
        var echo: AcousticEchoCanceler? = null
        try {
            check(mic.state == AudioRecord.STATE_INITIALIZED)
            runCatching {
                echo = AcousticEchoCanceler.create(mic.audioSessionId)
                echo?.enabled = true
            }
            currentCoroutineContext().ensureActive()
            mic.startRecording()
            check(mic.recordingState == AudioRecord.RECORDSTATE_RECORDING)
            phase(VoicePhase.LISTENING)
            while (currentCoroutineContext().isActive) {
                val silence = muted
                val n = mic.read(frame, 0, frame.size)
                currentCoroutineContext().ensureActive()
                check(n > 0)
                if (silence || muted) frame.fill(0)
                level((1 until n step 2).maxOfOrNull { abs(frame[it].toInt()) }?.div(64f)?.coerceAtMost(1f) ?: 0f)
                if (socket.queueSize() > 128_000 || !socket.send(GeminiLive.append(if (n == frame.size) frame else frame.copyOf(n)))) {
                    throw LiveFailure("Gemini Live lost connection or fell behind. Reconnect to retry.")
                }
            }
        } finally {
            runCatching { mic.stop() }
            echo?.release()
            mic.release()
        }
    }

    private suspend fun playback() {
        val rate = GeminiLive.RATE
        val channel = AudioFormat.CHANNEL_OUT_MONO
        val encoding = AudioFormat.ENCODING_PCM_16BIT
        val output = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setChannelMask(channel).setEncoding(encoding).build())
            .setBufferSizeInBytes(maxOf(rate / 4, AudioTrack.getMinBufferSize(rate, channel, encoding)))
            .setTransferMode(AudioTrack.MODE_STREAM).build()
        try {
            output.play()
            var frames = 0L
            var speaking = false
            while (currentCoroutineContext().isActive) {
                queue.pump({
                    output.pause()
                    output.flush()
                    output.play()
                    frames = 0
                }) { bytes, offset ->
                    val n = output.write(bytes, offset, bytes.size - offset, AudioTrack.WRITE_NON_BLOCKING)
                    frames += n / 2
                    n
                }
                val audible = frames > output.playbackHeadPosition
                if (speaking != audible) {
                    speaking = audible
                    phase(if (audible) VoicePhase.SPEAKING else VoicePhase.LISTENING)
                }
                delay(if (speaking) 8L else 20L)
            }
        } finally {
            runCatching { output.pause(); output.flush() }
            output.release()
        }
    }
}
