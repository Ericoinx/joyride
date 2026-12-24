package inc.`fun`.joyride

internal enum class CapabilitySource {
    STATIC_REGISTRY,
    LIVE_PROBE,
    USER_OVERRIDE
}

internal data class ModelCapabilities(
    val vision: Boolean,
    val realtimeAudioIn: Boolean,
    val realtimeAudioOut: Boolean,
    val realtimeVideoWebRtc: Boolean,
    val toolCalling: Boolean,
    val streamingText: Boolean,
    val maxImageEdgePx: Int?,
    val requiresStimeV3: Boolean = false,
    val source: CapabilitySource = CapabilitySource.STATIC_REGISTRY,
    val note: String = ""
) {
    fun summary(): String {
        val parts = mutableListOf<String>()
        parts += if (realtimeVideoWebRtc) "WebRTC Video" else if (vision) "Vision (REST/Turn)" else "Text-only"
        parts += if (realtimeAudioIn && realtimeAudioOut) "Realtime Audio" else "External STT/TTS"
        parts += if (toolCalling) "Tool Calling" else "No Tool Calling"
        if (maxImageEdgePx != null) parts += "Max ${maxImageEdgePx}px"
        val base = parts.joinToString(" • ")
        return if (note.isBlank()) "$base [${source.name}]" else "$base [${source.name}] — $note"
    }
}

/** Honest capability detection matching the Hybrid Provider Protocol Matrix.
 *  Never silently claims realtime A/V or WebRTC for REST-only providers. */
internal object ModelCapabilityDetector {
    fun detect(config: ProviderConfig): ModelCapabilities {
        val provider = config.provider.trim()
        val model = config.model.trim().lowercase()
        val url = config.baseUrl.trim().lowercase()

        if (provider.equals("Gemini", ignoreCase = true) || url.contains("generativelanguage.googleapis.com")) {
            val isLive = model.contains("live") || model.contains("duplex")
            return if (isLive) {
                ModelCapabilities(
                    vision = true,
                    realtimeAudioIn = true,
                    realtimeAudioOut = true,
                    realtimeVideoWebRtc = false,
                    toolCalling = true,
                    streamingText = true,
                    maxImageEdgePx = 900,
                    requiresStimeV3 = false,
                    source = CapabilitySource.STATIC_REGISTRY,
                    note = "WebSocket Live (video capped ~1 FPS; verify quota)"
                )
            } else {
                ModelCapabilities(
                    vision = true,
                    realtimeAudioIn = false,
                    realtimeAudioOut = false,
                    realtimeVideoWebRtc = false,
                    toolCalling = true,
                    streamingText = true,
                    maxImageEdgePx = 900,
                    requiresStimeV3 = false,
                    source = CapabilitySource.STATIC_REGISTRY,
                    note = "REST/turn-based"
                )
            }
        }

        if (provider.equals("Anthropic", ignoreCase = true) || url.contains("api.anthropic.com")) {
            return ModelCapabilities(
                vision = true,
                realtimeAudioIn = false,
                realtimeAudioOut = false,
                realtimeVideoWebRtc = false,
                toolCalling = true,
                streamingText = true,
                maxImageEdgePx = 900,
                requiresStimeV3 = false,
                source = CapabilitySource.STATIC_REGISTRY,
                note = "REST Messages API (/v1/messages)"
            )
        }

        // OpenAI-compatible (DeepSeek, Mistral, Ollama, OpenRouter, Kaggle direct, etc.)
        val looksVision = listOf("vision", "vl", "4o", "4.1", "gemini", "claude", "gemma-3", "pixtral", "llava", "qwen2.5-vl")
            .any { model.contains(it) }
        return ModelCapabilities(
            vision = looksVision,
            realtimeAudioIn = false,
            realtimeAudioOut = false,
            realtimeVideoWebRtc = false,
            toolCalling = true,
            streamingText = true,
            maxImageEdgePx = if (looksVision) 900 else null,
            requiresStimeV3 = false,
            source = CapabilitySource.STATIC_REGISTRY,
            note = if (looksVision) "REST OpenAI-compatible" else "REST (vision unverified for model ID)"
        )
    }
}
