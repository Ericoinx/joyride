package inc.`fun`.joyride.skydive

import org.json.JSONArray
import org.json.JSONObject

internal enum class ProviderToolFormat {
    GEMINI_LIVE,
    ANTHROPIC,
    OPENAI_COMPAT,
    SKYDIVE_LEGACY
}

internal data class UnifiedAction(
    val action: String,
    val frameId: Long? = null,
    val x: Int? = null,
    val y: Int? = null,
    val toX: Int? = null,
    val toY: Int? = null,
    val text: String? = null,
    val key: String? = null,
    val points: List<String> = emptyList(),
    val color: String? = null,
    val size: Double? = null,
    val sensitive: Boolean = false
)

/** Vendor-neutral action bridge translating any provider's tool call into
 *  Joyride's existing SkydiveForeground.dispatch / QuickJS contract. */
internal object UnifiedActionBridge {
    const val TOOL_NAME = "android_action"
    const val MAX_PICTURES = 64

    val SUPPORTED_ACTIONS = listOf(
        "tap", "long_press", "drag", "type_text", "press_key",
        "scroll", "skydive_label", "skydive_ink", "annotations_clear",
        "back", "home", "recents", "launch", "wait"
    )

    private val COORDINATE_ACTIONS = setOf("tap", "long_press", "drag", "skydive_ink")

    fun schema(): JSONObject {
        fun field(type: String, desc: String) = JSONObject().put("type", type).put("description", desc)
        val props = JSONObject()
            .put("action", field("string", "Action to execute").put("enum", JSONArray(SUPPORTED_ACTIONS)))
            .put("frame_id", field("integer", "Observed picture NTP/frame ID for coordinate actions"))
            .put("x", field("integer", "X coordinate in picture pixels"))
            .put("y", field("integer", "Y coordinate in picture pixels"))
            .put("to_x", field("integer", "End X coordinate for drag/scroll"))
            .put("to_y", field("integer", "End Y coordinate for drag/scroll"))
            .put("text", field("string", "Text for type_text, skydive_label, launch, or ink text1"))
            .put("key", field("string", "Key/shortcut (e.g. BackSpace, Delete, Enter, ctrl+c, back, spotlight)"))
            .put("points", JSONObject().put("type", "array").put("items", JSONObject().put("type", "string")))
            .put("color", field("string", "Ink color name or #RRGGBB"))
            .put("size", field("number", "Stroke or text size"))
            .put("sensitive", field("boolean", "True if action needs user confirmation"))
        return JSONObject()
            .put("type", "object")
            .put("properties", props)
            .put("required", JSONArray(listOf("action")))
            .put("additionalProperties", false)
    }

    fun toolDefinitionJson(format: ProviderToolFormat): JSONObject {
        val desc = "Control the Android screen using Joyride's verified gesture, editor, and overlay engine."
        return when (format) {
            ProviderToolFormat.GEMINI_LIVE -> JSONObject()
                .put("name", TOOL_NAME)
                .put("description", desc)
                .put("parameters", schema())
            ProviderToolFormat.ANTHROPIC -> JSONObject()
                .put("name", TOOL_NAME)
                .put("description", desc)
                .put("input_schema", schema())
            ProviderToolFormat.OPENAI_COMPAT -> JSONObject()
                .put("type", "function")
                .put("function", JSONObject()
                    .put("name", TOOL_NAME)
                    .put("description", desc)
                    .put("parameters", schema()))
            ProviderToolFormat.SKYDIVE_LEGACY -> JSONObject()
                .put("name", TOOL_NAME)
                .put("schema", schema())
        }
    }

    fun parseProviderCall(format: ProviderToolFormat, raw: JSONObject): UnifiedAction? {
        val args: JSONObject = when (format) {
            ProviderToolFormat.GEMINI_LIVE -> raw.optJSONObject("args") ?: return null
            ProviderToolFormat.ANTHROPIC -> raw.optJSONObject("input") ?: return null
            ProviderToolFormat.OPENAI_COMPAT -> {
                val fn = raw.optJSONObject("function") ?: raw
                val argRaw = fn.opt("arguments") ?: return null
                when (argRaw) {
                    is JSONObject -> argRaw
                    is String -> runCatching { JSONObject(argRaw) }.getOrNull() ?: return null
                    else -> return null
                }
            }
            ProviderToolFormat.SKYDIVE_LEGACY -> raw
        }
        val act = args.optString("action").trim().lowercase()
        if (act !in SUPPORTED_ACTIONS) return null
        val ptsArr = args.optJSONArray("points")
        val pts = if (ptsArr != null) {
            (0 until minOf(ptsArr.length(), 4096)).mapNotNull { ptsArr.optString(it).takeIf(String::isNotBlank) }
        } else emptyList()
        return UnifiedAction(
            action = act,
            frameId = if (args.has("frame_id") && !args.isNull("frame_id")) args.optLong("frame_id") else null,
            x = if (args.has("x") && !args.isNull("x")) args.optInt("x") else null,
            y = if (args.has("y") && !args.isNull("y")) args.optInt("y") else null,
            toX = if (args.has("to_x") && !args.isNull("to_x")) args.optInt("to_x") else null,
            toY = if (args.has("to_y") && !args.isNull("to_y")) args.optInt("to_y") else null,
            text = args.optString("text").takeIf { args.has("text") && !args.isNull("text") },
            key = args.optString("key").takeIf { args.has("key") && !args.isNull("key") },
            points = pts,
            color = args.optString("color").takeIf { args.has("color") && !args.isNull("color") },
            size = if (args.has("size") && !args.isNull("size")) args.optDouble("size") else null,
            sensitive = args.optBoolean("sensitive", false)
        )
    }

    /** Translates a UnifiedAction into the exact (method, JSONObject) contract
     *  expected by SkydiveForeground.dispatch, keeping input_window guards intact. */
    fun toDispatchPayload(action: UnifiedAction, inputWindow: Long): Pair<String, JSONObject>? {
        val p = JSONObject().put("input_window", inputWindow)
        action.frameId?.let { p.put("frame_id", it) }
        return when (action.action) {
            "skydive_label" -> {
                val t = action.text?.takeIf(String::isNotBlank) ?: return null
                "skydive_label" to p.put("text", t)
            }
            "skydive_ink" -> {
                if (action.points.isEmpty()) return null
                p.put("points", JSONArray(action.points))
                action.text?.let { p.put("text", it) }
                action.color?.let { p.put("color", it) }
                action.size?.let { p.put("size", it) }
                "skydive_ink" to p
            }
            "annotations_clear" -> "skydive_ink" to p.put("clear", true)
            "type_text" -> {
                val t = action.text ?: return null
                "type_text" to p.put("text", t)
            }
            "press_key" -> {
                val k = action.key?.takeIf(String::isNotBlank) ?: return null
                "press_key" to p.put("key", k)
            }
            "back" -> "press_key" to p.put("key", "back")
            "tap", "long_press" -> {
                val x = action.x ?: return null
                val y = action.y ?: return null
                if (x < 0 || y < 0) return null
                action.action to p.put("x", x).put("y", y)
            }
            "drag", "scroll" -> {
                val x = action.x ?: return null
                val y = action.y ?: return null
                val tx = action.toX ?: return null
                val ty = action.toY ?: return null
                if (x < 0 || y < 0 || tx < 0 || ty < 0) return null
                "drag" to p.put("x", x).put("y", y).put("to_x", tx).put("to_y", ty)
            }
            else -> null
        }
    }

    /** Rejects stale coordinate frames before dispatching into SkydiveForeground. */
    fun dispatch(
        action: UnifiedAction,
        inputWindow: Long,
        activeFrameIds: Set<Long>,
        target: SkydiveForeground,
        done: (Boolean) -> Unit
    ) {
        if (action.action in COORDINATE_ACTIONS && action.frameId != null && action.frameId !in activeFrameIds) {
            return done(false)
        }
        val (method, payload) = toDispatchPayload(action, inputWindow) ?: return done(false)
        target.dispatch(method, payload, done)
    }

    fun forwardToQuickJs(calls: SkydiveCalls, eventJson: String) {
        calls.postWireEvent(eventJson)
    }
}
