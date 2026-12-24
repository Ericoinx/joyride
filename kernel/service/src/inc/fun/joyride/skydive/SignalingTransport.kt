package inc.`fun`.joyride.skydive

import org.json.JSONArray
import org.json.JSONObject
import org.webrtc.PeerConnection
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

/** Vendor-neutral WebRTC signaling contract.
 *  Replaces direct coupling to SkydiveSignaling inside SkydivePeer. */
internal interface SignalingTransport : AutoCloseable {
    data class Answer(val id: String, val sdp: String)

    val iceServers: List<PeerConnection.IceServer> get() = emptyList()
    val requiresStimeV3: Boolean get() = false

    @Throws(Exception::class)
    fun exchangeOffer(offerSdp: String, ink: Boolean): Answer

    fun sendIceCandidate(sessionId: String, sdpMid: String, sdpMLineIndex: Int, candidate: String) {}
    fun onRemoteIceCandidate(listener: (String, Int, String) -> Unit) {}
}

/** Legacy adapter preserving 100% of existing Skydive behavior until Phase 6 removes it. */
internal class SkydiveSignalingAdapter(
    private val delegate: SkydiveSignaling,
    private val onRefreshToken: () -> Unit = {}
) : SignalingTransport {
    override val requiresStimeV3: Boolean = true

    override fun exchangeOffer(offerSdp: String, ink: Boolean): SignalingTransport.Answer {
        val raw = try {
            delegate.answer(offerSdp, ink)
        } catch (e: SkydiveSignaling.Status) {
            if (e.code != 401) throw e
            onRefreshToken()
            delegate.answer(offerSdp, ink)
        }
        return SignalingTransport.Answer(raw.id(), raw.sdp())
    }

    override fun close() = delegate.close()
}

/** Standard HTTP POST WebRTC signaling for independent API-key gateways.
 *  Expects JSON response with { "id": "...", "sdp": "v=0...", optional "iceServers": [...] }. */
internal class GenericWebRtcSignaling(
    private val endpoint: String,
    private val apiKey: String,
    private val timeoutMs: Int = 15_000,
    private val customHeaders: Map<String, String> = emptyMap()
) : SignalingTransport {
    override val requiresStimeV3: Boolean = false
    @Volatile private var closed = false
    @Volatile private var pending: HttpURLConnection? = null
    @Volatile private var parsedIceServers: List<PeerConnection.IceServer> = emptyList()

    override val iceServers: List<PeerConnection.IceServer> get() = parsedIceServers

    override fun exchangeOffer(offerSdp: String, ink: Boolean): SignalingTransport.Answer {
        if (closed) throw IOException("Signaling closed")
        val payload = JSONObject()
            .put("type", "offer")
            .put("sdp", offerSdp)
            .put("ink", ink)
            .toString()
            .toByteArray(StandardCharsets.UTF_8)
        val conn = (URL(endpoint).openConnection() as HttpURLConnection).also { pending = it }
        try {
            conn.requestMethod = "POST"
            conn.instanceFollowRedirects = false
            conn.useCaches = false
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("Accept", "application/json")
            if (apiKey.isNotBlank()) conn.setRequestProperty("Authorization", "Bearer $apiKey")
            customHeaders.forEach { (k, v) -> conn.setRequestProperty(k, v) }
            conn.outputStream.use { it.write(payload) }
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("Signaling HTTP $code")
            val body = conn.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
            val json = JSONObject(body)
            val id = json.optString("id").ifBlank { throw IOException("Missing session id") }
            val sdp = json.optString("sdp").takeIf { it.startsWith("v=0") }
                ?: throw IOException("Invalid answer SDP")
            parsedIceServers = parseIceServers(json.optJSONArray("iceServers"))
            return SignalingTransport.Answer(id, sdp)
        } finally {
            pending = null
            conn.disconnect()
        }
    }

    private fun parseIceServers(arr: JSONArray?): List<PeerConnection.IceServer> {
        if (arr == null) return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val urlsArr = obj.optJSONArray("urls")
                val urls = if (urlsArr != null) {
                    (0 until urlsArr.length()).mapNotNull { urlsArr.optString(it).takeIf(String::isNotBlank) }
                } else listOfNotNull(obj.optString("url").takeIf(String::isNotBlank))
                if (urls.isEmpty()) continue
                val builder = PeerConnection.IceServer.builder(urls)
                obj.optString("username").takeIf(String::isNotBlank)?.let(builder::setUsername)
                obj.optString("credential").takeIf(String::isNotBlank)?.let(builder::setPassword)
                add(builder.createIceServer())
            }
        }
    }

    override fun close() {
        closed = true
        pending?.disconnect()
    }
}
