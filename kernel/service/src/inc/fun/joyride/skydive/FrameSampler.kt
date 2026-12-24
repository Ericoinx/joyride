package inc.`fun`.joyride.skydive

import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Base64
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt

/** Change-triggered JPEG frame sampler for WebSocket/REST providers.
 *  Operates independently of SkydiveVideo.MAX_FPS = 30 local WebRTC capture. */
internal class FrameSampler(
    private val minIntervalMs: Long = 1_100L,
    private val maxEdgePx: Int = 900,
    private val jpegQuality: Int = 58,
    private val maxBytes: Int = 440_000
) {
    private var lastEmitMs: Long = 0L
    private var lastHash: Int = 0

    fun reset() {
        lastEmitMs = 0L
        lastHash = 0
    }

    /** Returns Base64 JPEG if interval elapsed, privacy allows, and content changed. */
    fun sample(bitmap: Bitmap, allowImage: Boolean, nowMs: Long = SystemClock.elapsedRealtime()): String? {
        if (!allowImage) return null
        if (lastEmitMs != 0L && nowMs - lastEmitMs < minIntervalMs) return null
        val scale = minOf(1f, maxEdgePx.toFloat() / maxOf(bitmap.width, bitmap.height))
        val w = (bitmap.width * scale).roundToInt().coerceAtLeast(1)
        val h = (bitmap.height * scale).roundToInt().coerceAtLeast(1)
        val scaled = if (scale < 1f) Bitmap.createScaledBitmap(bitmap, w, h, true) else bitmap
        try {
            val out = ByteArrayOutputStream()
            if (!scaled.compress(Bitmap.CompressFormat.JPEG, jpegQuality, out)) return null
            val bytes = out.toByteArray()
            if (bytes.isEmpty() || bytes.size > maxBytes) return null
            val hash = bytes.contentHashCode()
            if (hash == lastHash) return null
            lastHash = hash
            lastEmitMs = nowMs
            return Base64.encodeToString(bytes, Base64.NO_WRAP)
        } finally {
            if (scaled !== bitmap) scaled.recycle()
        }
    }
}
