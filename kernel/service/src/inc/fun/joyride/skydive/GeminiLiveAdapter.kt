package inc.`fun`.joyride.skydive

import android.os.Handler
import android.os.Looper
import android.util.Base64
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** Direct Gemini Live WebSocket adapter (zero OpenAI/Skydive dependency). */
internal class GeminiLiveAdapter(
    private val apiKey: String,
    private val model: String = "gemini-live-1",
    private val endpoint: String = DEFAULT_ENDPOINT,
    private val client: OkHttpClient = defaultClient()
) : RealtimeEngine {
    companion object {
        const val DEFAULT_ENDPOINT =
            "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
        private const val MIN_FRAME_INTERVAL_NS = 1_000_000_000L // ~1 FPS cap for WS Live
        private const val MAX_QUEUE_BYTES = 64 * 1024L
        private const val MAX_RECONNECTS = 3

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .pingInterval(15, TimeUnit.SECONDS)
            .build()
    }

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var socket: WebSocket? = null
    @Volatile private var listener: RealtimeEngine.Listener? = null
    @Volatile private var stopped = false
    @Volatile private var lastFrameNs = 0L
    @Volatile private var resumeHandle: String? = null
    @Volatile private var reconnects = 0

    override fun start(listener: RealtimeEngine.Listener) {
        if (apiKey.isBlank()) {
            listener.onError("Gemini API key is required.", fatal = true)
            return
        }
        this.listener = listener
        this.stopped = false
        this.reconnects = 0
        connect()
    }

    private fun connect() {
        if (stopped) return
        val req = Request.Builder()
            .url(endpoint)
            .header("x-goog-api-key", apiKey)
            .build()
        socket = client.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (stopped) { webSocket.close(1000, "stopped"); return }
                webSocket.send(buildSetupPayload().toString())
            }

            override fun onMessage(webSocket: WebSocket, text: String) = handleMessage(text)
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) = handleMessage(bytes.utf8())

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (stopped) return
                scheduleReconnect("Gemini Live connection failed: ${t.javaClass.simpleName}")
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (stopped || code == 1000) return
                scheduleReconnect("Gemini Live closed ($code)")
            }
        })
    }

    private fun buildSetupPayload(): JSONObject {
        val modelPath = if (model.startsWith("models/")) model else "models/$model"
        val toolDecl = JSONObject().put(
            "functionDeclarations",
            JSONArray().put(UnifiedActionBridge.toolDefinitionJson(ProviderToolFormat.GEMINI_LIVE))
        )
        return JSONObject().put("setup", JSONObject().apply {
            put("model", modelPath)
            put("generationConfig", JSONObject().put("responseModalities", JSONArray().put("AUDIO")))
            put("contextWindowCompression", JSONObject().put("slidingWindow", JSONObject()))
            put("sessionResumption", JSONObject().apply {
                resumeHandle?.let { put("handle", it) }
            })
            put("inputAudioTranscription", JSONObject())
            put("outputAudioTranscription", JSONObject())
            put("tools", JSONArray().put(toolDecl))
        })
    }

    private fun handleMessage(raw: String) {
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return
        val cb = listener ?: return

        if (json.has("setupComplete")) {
            reconnects = 0
            cb.onReady()
            return
        }
        json.optJSONObject("sessionResumptionUpdate")?.optString("newHandle")
            ?.takeIf(String::isNotBlank)?.let { resumeHandle = it }

        if (json.has("goAway")) {
            cb.onGoAway(resumeHandle)
            scheduleReconnect("Server GoAway")
            return
        }

        json.optJSONObject("toolCall")?.optJSONArray("functionCalls")?.let { calls ->
            for (i in 0 until calls.length()) {
                val call = calls.optJSONObject(i) ?: continue
                val id = call.optString("id").ifBlank { continue }
                val name = call.optString("name").ifBlank { continue }
                val action = UnifiedActionBridge.parseProviderCall(ProviderToolFormat.GEMINI_LIVE, call)
                if (action != null) {
                    cb.onToolCall(id, name, action)
                } else {
                    sendToolResponse(id, name, ok = false, detail = "Invalid action schema")
                }
            }
        }

        json.optJSONObject("serverContent")?.let { sc ->
            sc.optJSONObject("inputTranscription")?.optString("text")?.takeIf(String::isNotEmpty)?.let {
                cb.onTranscript(it, fromUser = true, isFinal = sc.optJSONObject("inputTranscription")?.optBoolean("finished", false) == true)
            }
            sc.optJSONObject("outputTranscription")?.optString("text")?.takeIf(String::isNotEmpty)?.let {
                cb.onTranscript(it, fromUser = false, isFinal = sc.optBoolean("turnComplete", false))
            }
            sc.optJSONObject("modelTurn")?.optJSONArray("parts")?.let { parts ->
                for (i in 0 until parts.length()) {
                    val data = parts.optJSONObject(i)?.optJSONObject("inlineData") ?: continue
                    if (data.optString("mimeType").startsWith("audio/pcm")) {
                        val b64 = data.optString("data").ifBlank { continue }
                        runCatching { Base64.decode(b64, Base64.DEFAULT) }.getOrNull()?.let(cb::onAudioPcm)
                    }
                }
            }
        }
    }

    private fun scheduleReconnect(reason: String) {
        if (stopped) return
        val cb = listener ?: return
        if (reconnects >= MAX_RECONNECTS) {
            cb.onError(reason, fatal = true)
            return
        }
        reconnects++
        val delayMs = (1_000L shl (reconnects - 1)) // 1s, 2s, 4s
        cb.onReconnecting(reconnects)
        socket?.cancel()
        socket = null
        main.postDelayed({ if (!stopped) connect() }, delayMs)
    }

    override fun sendAudioPcm(pcm16kMono: ByteArray) {
        val ws = socket ?: return
        if (stopped || pcm16kMono.isEmpty() || pcm16kMono.size > 32_000 || pcm16kMono.size % 2 != 0) return
        val b64 = Base64.encodeToString(pcm16kMono, Base64.NO_WRAP)
        ws.send(JSONObject().put("realtimeInput",
            JSONObject().put("audio", JSONObject().put("mimeType", "audio/pcm;rate=16000").put("data", b64))
        ).toString())
    }

    override fun sendFrameJpeg(base64Jpeg: String, frameId: Long) {
        val ws = socket ?: return
        if (stopped || base64Jpeg.isBlank() || ws.queueSize() > MAX_QUEUE_BYTES) return
        val now = System.nanoTime()
        if (lastFrameNs != 0L && now - lastFrameNs < MIN_FRAME_INTERVAL_NS) return
        lastFrameNs = now
        ws.send(JSONObject().put("realtimeInput",
            JSONObject().put("video", JSONObject().put("mimeType", "image/jpeg").put("data", base64Jpeg))
        ).toString())
    }

    override fun sendText(text: String) {
        val ws = socket ?: return
        if (stopped || text.isBlank()) return
        val turn = JSONObject().put("role", "user")
            .put("parts", JSONArray().put(JSONObject().put("text", text)))
        ws.send(JSONObject().put("clientContent",
            JSONObject().put("turns", JSONArray().put(turn)).put("turnComplete", true)
        ).toString())
    }

    override fun sendToolResponse(callId: String, name: String, ok: Boolean, detail: String) {
        val ws = socket ?: return
        if (stopped) return
        val resObj = JSONObject().put("ok", ok).apply { if (detail.isNotBlank()) put("detail", detail) }
        val fnRes = JSONObject().put("id", callId).put("name", name).put("response", resObj)
        ws.send(JSONObject().put("toolResponse",
            JSONObject().put("functionResponses", JSONArray().put(fnRes))
        ).toString())
    }

    /** Convenience helper dispatching through UnifiedActionBridge with frame_id & input_window guards. */
    fun handleAndDispatch(
        callId: String,
        name: String,
        action: UnifiedAction,
        inputWindow: Long,
        activeFrameIds: Set<Long>,
        target: SkydiveForeground
    ) {
        UnifiedActionBridge.dispatch(action, inputWindow, activeFrameIds, target) { ok ->
            sendToolResponse(callId, name, ok)
        }
    }

    override fun stop() {
        stopped = true
        main.removeCallbacksAndMessages(null)
        socket?.close(1000, "stopped")
        socket = null
    }
}
