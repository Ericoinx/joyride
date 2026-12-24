package inc.`fun`.joyride

import inc.`fun`.joyride.skydive.AnthropicAdapter
import inc.`fun`.joyride.skydive.GeminiLiveAdapter
import inc.`fun`.joyride.skydive.GenericWebRtcSignaling
import inc.`fun`.joyride.skydive.OpenAiCompatAdapter
import inc.`fun`.joyride.skydive.RealtimeEngine
import inc.`fun`.joyride.skydive.SignalingTransport

internal enum class SelectedTrack {
    REALTIME_GEMINI_LIVE,
    REALTIME_WEBRTC,
    REST_ANTHROPIC,
    REST_OPENAI_COMPAT
}

internal data class ProviderBinding(
    val track: SelectedTrack,
    val capabilities: ModelCapabilities,
    val realtimeEngine: RealtimeEngine? = null,
    val webrtcSignaling: SignalingTransport? = null
)

/** Routes a saved ProviderConfig + verified ModelCapabilities to the exact
 *  matching adapter without silently downgrading or guessing capabilities. */
internal object ProviderRegistry {
    fun resolveTrack(config: ProviderConfig, caps: ModelCapabilities = ModelCapabilityDetector.detect(config)): SelectedTrack {
        val provider = config.provider.trim()
        val url = config.baseUrl.trim().lowercase()
        return when {
            caps.realtimeVideoWebRtc -> SelectedTrack.REALTIME_WEBRTC
            caps.realtimeAudioIn && caps.realtimeAudioOut &&
                (provider.equals("Gemini", ignoreCase = true) || url.contains("generativelanguage.googleapis.com")) ->
                SelectedTrack.REALTIME_GEMINI_LIVE
            provider.equals("Anthropic", ignoreCase = true) || url.contains("api.anthropic.com") ->
                SelectedTrack.REST_ANTHROPIC
            else -> SelectedTrack.REST_OPENAI_COMPAT
        }
    }

    fun build(config: ProviderConfig, caps: ModelCapabilities = ModelCapabilityDetector.detect(config)): ProviderBinding {
        val track = resolveTrack(config, caps)
        return when (track) {
            SelectedTrack.REALTIME_WEBRTC -> ProviderBinding(
                track = track,
                capabilities = caps,
                webrtcSignaling = GenericWebRtcSignaling(
                    endpoint = config.baseUrl.trim().trimEnd('/'),
                    apiKey = config.apiKey
                )
            )
            SelectedTrack.REALTIME_GEMINI_LIVE -> ProviderBinding(
                track = track,
                capabilities = caps,
                realtimeEngine = GeminiLiveAdapter(
                    apiKey = config.apiKey,
                    model = config.model
                )
            )
            SelectedTrack.REST_ANTHROPIC -> ProviderBinding(
                track = track,
                capabilities = caps,
                realtimeEngine = AnthropicAdapter(
                    baseUrl = config.baseUrl,
                    apiKey = config.apiKey,
                    model = config.model
                )
            )
            SelectedTrack.REST_OPENAI_COMPAT -> ProviderBinding(
                track = track,
                capabilities = caps,
                realtimeEngine = OpenAiCompatAdapter(
                    baseUrl = config.baseUrl,
                    apiKey = config.apiKey,
                    model = config.model,
                    supportsVision = caps.vision
                )
            )
        }
    }
}
