package ai.daylight.assistant.voice

import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.Request

internal class LiveFailure(val hint: String) : Exception(hint)

internal fun liveError(code: Int?) = when (code) {
    401 -> "Check your OpenRouter key in Settings."
    402 -> "Insufficient OpenRouter balance for the realtime session hold."
    403 -> "Gemini Live requires an eligible global OpenRouter key with realtime access."
    429 -> "OpenRouter quota reached. Try again later."
    else -> "Gemini Live unavailable. Check your network and voice selection, then retry."
}

internal object GeminiLive {
    const val MODEL = "google/gemini-4-live"
    const val RATE = 24000
    private const val HOST = "openrouter.ai/api/alpha/realtime"
    val client = OkHttpClient.Builder().followRedirects(false).retryOnConnectionFailure(false)
        .pingInterval(15, TimeUnit.SECONDS).callTimeout(20, TimeUnit.SECONDS).build()

    fun request(key: String, catalog: Boolean = false): Request {
        if (key.isBlank()) throw LiveFailure(liveError(401))
        return Request.Builder().url(if (catalog) "https://$HOST/models/$MODEL" else "wss://$HOST?model=$MODEL")
            .header("Authorization", "Bearer ${key.trim()}").build()
    }

    suspend fun voices(key: String) = withContext(Dispatchers.IO) {
        client.newCall(request(key, catalog = true)).execute().use { response ->
            if (!response.isSuccessful) throw LiveFailure(liveError(response.code))
            catalog(requireNotNull(response.body).string())
        }
    }

    // Prefer a mix of Google presets, retaining the exact identifiers advertised by this key.
    // https://docs.cloud.google.com/gemini/platform/models/live-api/configure-language-voice
    val presets = mapOf(
        "Kore" to "Firm", "Zephyr" to "Bright", "Puck" to "Upbeat", "Charon" to "Informative",
        "Aoede" to "Breezy", "Fenrir" to "Excitable", "Leda" to "Youthful", "Orus" to "Firm",
        "Sulafat" to "Warm", "Achird" to "Friendly", "Gacrux" to "Mature", "Enceladus" to "Breathy"
    )

    fun catalog(body: String): List<String> {
        val data = Json.parseToJsonElement(body).jsonObject.getValue("data")
        val model = (data as? JsonArray)?.first { it.jsonObject["id"]?.jsonPrimitive?.content == MODEL }
            ?.jsonObject ?: data.jsonObject
        require(model["id"]?.jsonPrimitive?.content == MODEL)
        val audio = model.getValue("output_modalities").jsonArray.first {
            it.jsonObject["type"]?.jsonPrimitive?.content == "audio"
        }.jsonObject
        val endpoints = model["endpoints"] as? JsonArray
        val schemas = endpoints.orEmpty().mapNotNull { it.jsonObject["event_schema"]?.jsonPrimitive?.content }
        require(schemas.isEmpty() || "openai_realtime" in schemas)
        val ids = linkedSetOf<String>()
        fun read(value: JsonElement, inVoice: Boolean = false) {
            when (value) {
                is JsonObject -> value.forEach { (name, child) ->
                    read(child, name.substringAfterLast('.') in setOf("voice", "voices", "voice_id") ||
                        (inVoice && name in setOf("values", "enum", "options", "items")))
                }
                is JsonArray -> value.forEach { item ->
                    if (inVoice) {
                        val id = if (item is JsonObject) item["id"] ?: item["value"] ?: item["name"] else item
                        (id as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() && it.length <= 128 }
                            ?.let(ids::add)
                    } else if (item is JsonObject) read(item)
                }
                else -> Unit
            }
        }
        read(audio)
        model["supported_parameters"]?.let { read(it) }
        endpoints?.let { read(it) }
        // An open string schema supplies no enum. Use documented Google Live presets.
        if (ids.isEmpty()) return presets.keys.toList()
        return (presets.keys.mapNotNull { name -> ids.firstOrNull { name.equals(it, true) } } + ids.sorted())
            .distinct().take(12)
    }

    fun setup(voice: String, captions: Boolean) = buildJsonObject {
        put("type", "session.update")
        putJsonObject("session") {
            put("type", "realtime")
            putJsonArray("output_modalities") { add("audio") }
            putJsonObject("audio") {
                putJsonObject("input") {
                    putJsonObject("format") { put("type", "audio/pcm"); put("rate", RATE) }
                    putJsonObject("turn_detection") { put("type", "server_vad") }
                    if (captions) putJsonObject("transcription") {}
                }
                putJsonObject("output") { put("voice", voice) }
            }
        }
    }.toString()

    fun append(pcm: ByteArray): String {
        require(pcm.isNotEmpty() && pcm.size % 2 == 0)
        return """{"type":"input_audio_buffer.append","audio":"${Base64.getEncoder().encodeToString(pcm)}"}"""
    }
}

internal class LiveEvents(
    private val ready: () -> Unit,
    private val play: (ByteArray) -> Unit,
    private val interrupt: () -> Unit,
    private val transcript: (String) -> Unit
) {
    private var started = false
    private var interrupted = false

    fun receive(text: String) {
        val event = Json.parseToJsonElement(text).jsonObject
        when (event.getValue("type").jsonPrimitive.content) {
            "session.updated" -> if (!started) {
                started = true
                ready()
            }
            "input_audio_buffer.speech_started", "response.cancelled" -> {
                interrupted = true
                interrupt()
            }
            "input_audio_buffer.speech_stopped", "response.created" -> interrupted = false
            "response.output_audio.delta", "response.audio.delta" -> if (started && !interrupted) {
                val bytes = Base64.getDecoder().decode(event.getValue("delta").jsonPrimitive.content)
                require(bytes.isNotEmpty() && bytes.size % 2 == 0)
                play(bytes)
            }
            "conversation.item.input_audio_transcription.completed" ->
                transcript(event.getValue("transcript").jsonPrimitive.content.take(200))
            "response.done" -> when (event["response"]?.jsonObject?.get("status")?.jsonPrimitive?.content) {
                "cancelled", "interrupted" -> interrupt()
                "failed" -> throw LiveFailure(liveError(null))
            }
            "error" -> throw LiveFailure(liveError(event["error"]?.jsonObject?.get("code")?.jsonPrimitive?.intOrNull))
        }
    }
}
