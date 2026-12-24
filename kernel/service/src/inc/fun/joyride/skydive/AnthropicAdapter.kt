package inc.`fun`.joyride.skydive

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.Executors

/** Turn-based REST adapter for Anthropic Messages API (/v1/messages).
 *  Keeps only the single newest JPEG image block. */
internal class AnthropicAdapter(
    private val baseUrl: String,
    private val apiKey: String,
    private val model: String,
    private val maxTokens: Int = 1024,
    private val client: OkHttpClient = OpenAiCompatAdapter.defaultClient()
) : RealtimeEngine {
    companion object {
        private val JSON_TYPE = "application/json; charset=utf-8".toMediaType()
        private const val ANTHROPIC_VERSION = "2023-06-01"
        private const val MAX_RETRIES = 2
    }

    private val worker = Executors.newSingleThreadExecutor { Thread(it, "Joyride-Anthropic") }
    @Volatile private var listener: RealtimeEngine.Listener? = null
    @Volatile private var stopped = false
    @Volatile private var latestFrame: String? = null
    private val messages = mutableListOf<JSONObject>()

    override fun start(listener: RealtimeEngine.Listener) {
        if (apiKey.isBlank() || model.isBlank()) {
            listener.onError("Anthropic API key and model are required.", fatal = true)
            return
        }
        this.listener = listener
        this.stopped = false
        listener.onReady()
    }

    override fun sendAudioPcm(pcm16kMono: ByteArray) {
        // Anthropic Messages API is turn-based REST; use external STT/TTS.
    }

    override fun sendFrameJpeg(base64Jpeg: String, frameId: Long) {
        if (base64Jpeg.isNotBlank()) latestFrame = base64Jpeg
    }

    override fun sendText(text: String) {
        if (stopped || text.isBlank()) return
        worker.execute {
            val content = JSONArray()
            val frame = latestFrame
            if (frame != null) {
                latestFrame = null
                content.put(JSONObject()
                    .put("type", "image")
                    .put("source", JSONObject()
                        .put("type", "base64")
                        .put("media_type", "image/jpeg")
                        .put("data", frame)))
            }
            content.put(JSONObject().put("type", "text").put("text", text))
            messages += JSONObject().put("role", "user").put("content", content)
            executeTurn()
        }
    }

    override fun sendToolResponse(callId: String, name: String, ok: Boolean, detail: String) {
        if (stopped) return
        worker.execute {
            val result = JSONObject().put("ok", ok).apply { if (detail.isNotBlank()) put("detail", detail) }
            val block = JSONObject()
                .put("type", "tool_result")
                .put("tool_use_id", callId)
                .put("content", result.toString())
            messages += JSONObject().put("role", "user").put("content", JSONArray().put(block))
            executeTurn()
        }
    }

    private fun executeTurn() {
        val cb = listener ?: return
        val endpoint = baseUrl.trim().trimEnd('/') + "/messages"
        val payload = JSONObject()
            .put("model", model)
            .put("max_tokens", maxTokens)
            .put("messages", JSONArray(messages))
            .put("tools", JSONArray().put(UnifiedActionBridge.toolDefinitionJson(ProviderToolFormat.ANTHROPIC)))
            .toString()

        var attempt = 0
        while (!stopped) {
            try {
                val req = Request.Builder()
                    .url(endpoint)
                    .post(payload.toRequestBody(JSON_TYPE))
                    .header("Accept", "application/json")
                    .header("x-api-key", apiKey)
                    .header("anthropic-version", ANTHROPIC_VERSION)
                    .build()
                client.newCall(req).execute().use { resp ->
                    val code = resp.code
                    if ((code == 429 || code in 500..599) && attempt < MAX_RETRIES) {
                        attempt++
                        Thread.sleep(1_000L shl (attempt - 1))
                        return@use
                    }
                    if (!resp.isSuccessful) {
                        cb.onError("Anthropic HTTP $code", fatal = code in 400..499 && code != 429)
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
        val content = json.optJSONArray("content") ?: return
        messages += JSONObject().put("role", "assistant").put("content", content)
        for (i in 0 until content.length()) {
            val block = content.optJSONObject(i) ?: continue
            when (block.optString("type")) {
                "text" -> block.optString("text").takeIf(String::isNotBlank)?.let {
                    cb.onTranscript(it, fromUser = false, isFinal = true)
                }
                "tool_use" -> {
                    val id = block.optString("id").ifBlank { "tool_$i" }
                    val name = block.optString("name").ifBlank { UnifiedActionBridge.TOOL_NAME }
                    val action = UnifiedActionBridge.parseProviderCall(ProviderToolFormat.ANTHROPIC, block)
                    if (action != null) cb.onToolCall(id, name, action)
                    else sendToolResponse(id, name, ok = false, detail = "Invalid action schema")
                }
            }
        }
    }

    override fun stop() {
        stopped = true
        latestFrame = null
        worker.shutdownNow()
    }
}
