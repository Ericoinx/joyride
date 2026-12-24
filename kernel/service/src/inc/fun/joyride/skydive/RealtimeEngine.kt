package inc.`fun`.joyride.skydive

/** Vendor-neutral realtime session interface (audio PCM, sampled JPEG, tool calls). */
internal interface RealtimeEngine : AutoCloseable {
    interface Listener {
        fun onReady() {}
        fun onAudioPcm(pcm24kMono: ByteArray) {}
        fun onTranscript(text: String, fromUser: Boolean, isFinal: Boolean) {}
        fun onToolCall(callId: String, name: String, action: UnifiedAction) {}
        fun onGoAway(resumeHandle: String?) {}
        fun onReconnecting(attempt: Int) {}
        fun onError(message: String, fatal: Boolean) {}
    }

    fun start(listener: Listener)
    fun sendAudioPcm(pcm16kMono: ByteArray)
    fun sendFrameJpeg(base64Jpeg: String, frameId: Long)
    fun sendText(text: String)
    fun sendToolResponse(callId: String, name: String, ok: Boolean, detail: String = "")
    fun stop()
    override fun close() = stop()
}
