package ai.daylight.assistant.voice

import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.*
import kotlinx.coroutines.runBlocking
import okhttp3.*
import okio.ByteString
import org.junit.Assert.assertThrows
import org.junit.Test

class GeminiLiveTest {
    @Test fun synchronousSocketFailureSendsOnlySetupAndCloses() {
        val sent = mutableListOf<String>()
        var cancelled = false
        val factory = object : WebSocket.Factory {
            override fun newWebSocket(request: Request, listener: WebSocketListener): WebSocket {
                val socket = object : WebSocket {
                    override fun request() = request
                    override fun queueSize() = 0L
                    override fun send(text: String) = sent.add(text)
                    override fun send(bytes: ByteString) = error("binary")
                    override fun close(code: Int, reason: String?) = true
                    override fun cancel() { cancelled = true }
                }
                listener.onOpen(socket, Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                    .code(101).message("Switching Protocols").build())
                listener.onMessage(socket, """{"type":"error","error":{"code":403}}""")
                return socket
            }
        }
        val failure = assertThrows(LiveFailure::class.java) {
            runBlocking { LiveSession("Kore", false, {}, {}, {}, factory).run("fixture") }
        }
        assertThat(failure.hint).contains("global")
        assertThat(sent).containsExactly(GeminiLive.setup("Kore", false))
        assertThat(cancelled).isTrue()
    }

    @Test fun nativeHandshakeUsesOnlyTheHeaderAndOptInCaptions() {
        val request = GeminiLive.request("fixture")
        assertThat(request.url.toString()).isEqualTo("https://openrouter.ai/api/alpha/realtime?model=google/gemini-4-live")
        assertThat(request.header("Authorization")).isEqualTo("Bearer fixture")
        assertThat(GeminiLive.request("fixture", true).url.encodedPath)
            .isEqualTo("/api/alpha/realtime/models/google/gemini-4-live")
        assertThrows(LiveFailure::class.java) { GeminiLive.request("") }
        val event = Json.parseToJsonElement(GeminiLive.setup("Puck", true)).jsonObject
        assertThat(event["type"]?.jsonPrimitive?.content).isEqualTo("session.update")
        val session = event.getValue("session").jsonObject
        assertThat(session["type"]?.jsonPrimitive?.content).isEqualTo("realtime")
        assertThat(session["output_modalities"].toString()).isEqualTo("""["audio"]""")
        val audio = session.getValue("audio").jsonObject
        val input = audio.getValue("input").jsonObject
        assertThat(input["transcription"].toString()).isEqualTo("{}")
        assertThat(input.getValue("format").jsonObject["rate"]?.jsonPrimitive?.int).isEqualTo(24000)
        assertThat(audio.getValue("output").jsonObject["voice"]?.jsonPrimitive?.content).isEqualTo("Puck")
        assertThat(GeminiLive.setup("Kore", false)).doesNotContain("transcription")
    }

    @Test fun onlyCatalogPresetsAreOfferedWhenConstrained() {
        fun catalog(options: String) = GeminiLive.catalog("""{"data":{"id":"google/gemini-4-live",
            "output_modalities":[{"type":"audio","supported_parameters":{"voice":$options}}],
            "endpoints":[{"event_schema":"openai_realtime"}]}}""")
        assertThat(catalog("""{"type":"enum","values":["Puck","Kore","Kore",{"id":"Other"}]}"""))
            .containsExactly("Kore","Puck","Other").inOrder()
        assertThat(catalog("""{"type":"string"}""")).hasSize(12)
        assertThrows(Exception::class.java) { GeminiLive.catalog("{}") }
    }

    @Test fun rawLittleEndianAudioAndNoWavHeader() {
        assertThat(GeminiLive.append(byteArrayOf(1,0,-1,-1)))
            .isEqualTo("""{"type":"input_audio_buffer.append","audio":"AQD//w=="}""")
        assertThrows(IllegalArgumentException::class.java) { GeminiLive.append(byteArrayOf(1)) }
    }

    @Test fun singleStartAndInterruptionDiscardPartialPlaybackAndLateDelta() {
        var starts = 0
        var words = ""
        val queue = LivePlayback()
        val events = LiveEvents({ starts++ }, queue::enqueue, queue::interrupt, { words = it })
        val audio = """{"type":"response.output_audio.delta","delta":"AQD//w=="}"""
        events.receive(audio)
        repeat(2) { events.receive("""{"type":"session.updated"}""") }
        assertThat(starts).isEqualTo(1)
        events.receive(audio)
        queue.pump({ error("early reset") }) { data, offset ->
            assertThat(offset).isEqualTo(0)
            assertThat(data).isEqualTo(byteArrayOf(1,0,-1,-1))
            2
        }
        events.receive("""{"type":"input_audio_buffer.speech_started"}""")
        events.receive(audio)
        var resets = 0
        queue.pump({ resets++ }) { _, _ -> error("stale audio") }
        assertThat(resets).isEqualTo(1)
        events.receive("""{"type":"conversation.item.input_audio_transcription.completed","item_id":null,"transcript":"Hello"}""")
        assertThat(words).isEqualTo("Hello")
        events.receive("""{"type":"response.created"}""")
        events.receive(audio)
        var played = false
        queue.pump({ error("extra reset") }) { data, _ -> played = true; data.size }
        assertThat(played).isTrue()
        assertThrows(Exception::class.java) { events.receive("bad") }
        val error = assertThrows(LiveFailure::class.java) {
            events.receive("""{"type":"error","error":{"code":402,"message":"secret"}}""")
        }
        assertThat(error.hint).contains("balance")
        assertThat(error.hint).doesNotContain("secret")
    }
}
