package inc.`fun`.joyride.skydive

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Turn-based REST adapter for any OpenAI-compatible /chat/completions endpoint.
 *  Keeps only the single newest JPEG frame (no stale image accumulation in history). */
internal class OpenAiCompatAdapter(
    private val baseUrl: String,
    private val apiKey: String,
    private val model: String,
    private val supportsVision: Boolean = false,
    private val client: OkHttpClient = defaultClient()
) : RealtimeEngine {
    companion object {
        private val JSON_TYPE = "application/json; charset=utf-8".toMediaType()
        private const val MAX_RETRIES = 2

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .build()
    }

    private val worker = Executors.newSingleThreadExecutor { Thread(it, "Joyride-OpenAiCompat") }
    @Volatile private var listener: RealtimeEngine.Listener? = null
    @Volatile private var stopped = false
    @Volatile private var latestFrame: String? = null
    private val messages = mutableListOf<JSONObject>()

    override fun start(listener: RealtimeEngine.Listener) {
        if (baseUrl.isBlank() || model.isBlank()) {
            listener.onError("Base URL and model are required.", fatal = true)
            return
        }
        this.listener = listener
        this.stopped = false
        listener.onReady()
    }

    override fun sendAudioPcm(pcm16kMono: ByteArray) {
        // REST chat/completions does not accept native streaming PCM; use external STT/TTS.
    }

    override fun sendFrameJpeg(base64Jpeg: String, frameId: Long) {
        if (base64Jpeg.isNotBlank()) latestFrame = base64Jpeg
    }

    override fun sendText(text: String) {
        if (stopped || text.isBlank()) return
        worker.execute {
            val content = if (supportsVision && latestFrame != null) {
                val frame = latestFrame
                latestFrame = null
                JSONArray()
                    .put(JSONObject().put("type", "text").put("text", text))
                    .put(JSONObject().put("type", "image_url")
                        .put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$frame")))
            } else text
            messages += JSONObject().put("role", "user").put("content", content)
            executeTurn()
        }
    }

    override fun sendToolResponse(callId: String, name: String, ok: Boolean, detail: String) {
        if (stopped) return
        worker.execute {
            val result = JSONObject().put("ok", ok).apply { if (detail.isNotBlank()) put("detail", detail) }
            messages += JSONObject()
                .put("role", "tool")
                .put("tool_call_id", callId)
                .put("content", result.toString())
            executeTurn()
        }
    }

    private fun executeTurn() {
        val cb = listener ?: return
        val endpoint = baseUrl.trim().trimEnd('/') + "/chat/completions"
        val payload = JSONObject()
            .put("model", model)
            .put("messages", JSONArray(messages))
            .put("tools", JSONArray().put(UnifiedActionBridge.toolDefinitionJson(ProviderToolFormat.OPENAI_COMPAT)))
            .toString()

        var attempt = 0
        while (!stopped) {
            try {
                val reqBuilder = Request.Builder()
                    .url(endpoint)
                    .post(payload.toRequestBody(JSON_TYPE))
                    .header("Accept", "application/json")
                if (apiKey.isNotBlank()) reqBuilder.header("Authorization", "Bearer $apiKey")
                client.newCall(reqBuilder.build()).execute().use { resp ->
                    val code = resp.code
                    if ((code == 429 || code in 500..599) && attempt < MAX_RETRIES) {
                        attempt++
                        Thread.sleep(1_000L shl (attempt - 1))
                        return@use
                    }
                    if (!resp.isSuccessful) {
                        cb.onError("Provider HTTP $code", fatal = code in 400..499 && code != 429)
                        return
                    }
                    val body = resp.body?.string().orEmpty()
                    handleResponse(JSONObject(body), cb)
                    return
                }
            } catch (e: IOException) {
                if (attempt >= MAX_RETRIES || stopped) {
                    cb.onError("Network error: ${e.javaClass.simpleName}", fatal = false)
                    return
                }
                attempt++
                runCatching { Thread.sleep(1_000L shl (attempt - 1)) }
            } catch (e: Exception) {
                cb.onError("Adapter error: ${e.javaClass.simpleName}", fatal = false)
                return
            }
        }
    }

    private fun handleResponse(json: JSONObject, cb: RealtimeEngine.Listener) {
        val msg = json.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message") ?: return
        messages += JSONObject(msg.toString())
        val text = msg.optString("content").takeIf { it.isNotBlank() && it != "null" }
        if (text != null) cb.onTranscript(text, fromUser = false, isFinal = true)
        val calls = msg.optJSONArray("tool_calls") ?: return
        for (i in 0 until calls.length()) {
            val call = calls.optJSONObject(i) ?: continue
            val id = call.optString("id").ifBlank { "call_$i" }
            val name = call.optJSONObject("function")?.optString("name").orEmpty().ifBlank { UnifiedActionBridge.TOOL_NAME }
            val action = UnifiedActionBridge.parseProviderCall(ProviderToolFormat.OPENAI_COMPAT, call)
            if (action != null) cb.onToolCall(id, name, action)
            else sendToolResponse(id, name, ok = false, detail = "Invalid action schema")
        }
    }

    override fun stop() {
        stopped = true
        latestFrame = null
        worker.shutdownNow()
    }
}
