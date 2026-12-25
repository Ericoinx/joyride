package inc.`fun`.joyride.skydive

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.ImageReader
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Runs any vendor-neutral [RealtimeEngine] (Gemini Live WebSocket, OpenAI-compatible REST,
 * Anthropic Messages REST) on top of Joyride's existing MediaProjection + Accessibility
 * overlay/gesture/editor engine without any OpenAI/Skydive WebRTC signaling dependency.
 */
internal class RealtimeSessionBridge(
    private val owner: SkydiveForeground,
    private val engine: RealtimeEngine,
    private val permission: Intent,
    private var size: Pair<Int, Int>,
    private val voice: Boolean,
    private val streamAudio: Boolean,
    private val sendVisionFrames: Boolean,
    private val onConnected: (Boolean) -> Unit,
    private val onEnd: (String?) -> Unit
) : AutoCloseable {
    private val main = Handler(Looper.getMainLooper())
    private val closed = AtomicBoolean(false)
    private val sampler = FrameSampler()
    private val activeFrames = Collections.synchronizedSet(LinkedHashSet<Long>())

    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null
    private var projection: MediaProjection? = null
    private var imageReader: ImageReader? = null
    private var virtualDisplay: VirtualDisplay? = null

    private var audioRecord: AudioRecord? = null
    private var audioTrack: AudioTrack? = null
    private val audioExec = Executors.newSingleThreadExecutor { Thread(it, "Joyride-AudioIn") }

    @Volatile private var lastFrameId = 0L
    @Volatile private var ready = false

    fun start() {
        if (closed.get()) return
        try {
            startProjection()
        } catch (e: Exception) {
            Log.w("Joyride", "Projection failed: ${e.javaClass.simpleName}")
            finish("Could not start screen capture.")
            return
        }

        engine.start(object : RealtimeEngine.Listener {
            override fun onReady() {
                if (closed.get()) return
                ready = true
                if (voice && streamAudio) startAudioLoop()
                main.post { if (!closed.get()) onConnected(voice && streamAudio) }
            }

            override fun onAudioPcm(pcm24kMono: ByteArray) {
                if (closed.get() || pcm24kMono.isEmpty()) return
                playAudio(pcm24kMono)
            }

            override fun onTranscript(text: String, fromUser: Boolean, isFinal: Boolean) {
                if (closed.get() || fromUser || !isFinal || text.isBlank()) return
                main.post {
                    if (!closed.get()) owner.showTranscript(text)
                }
            }

            override fun onToolCall(callId: String, name: String, action: UnifiedAction) {
                if (closed.get()) return
                main.post {
                    if (closed.get()) return@post
                    dispatchAction(callId, name, action)
                }
            }

            override fun onReconnecting(attempt: Int) {
                Log.i("Joyride", "Provider reconnecting (attempt $attempt)")
            }

            override fun onError(message: String, fatal: Boolean) {
                Log.w("Joyride", "Provider error (fatal=$fatal): $message")
                if (fatal) finish(message)
            }
        })
    }

    private fun startProjection() {
        val manager = owner.getSystemService(MediaProjectionManager::class.java)
            ?: error("MediaProjectionManager unavailable")
        val proj = manager.getMediaProjection(android.app.Activity.RESULT_OK, permission)
            ?: error("MediaProjection denied")
        projection = proj

        val thread = HandlerThread("Joyride-ScreenCap").also { it.start() }
        captureThread = thread
        val handler = Handler(thread.looper)
        captureHandler = handler

        proj.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() = finish(null)
        }, handler)

        val reader = ImageReader.newInstance(size.first, size.second, PixelFormat.RGBA_8888, 2)
        imageReader = reader
        attachReaderListener(reader, handler)

        val density = owner.resources.displayMetrics.densityDpi
        virtualDisplay = proj.createVirtualDisplay(
            "Joyride-screen",
            size.first,
            size.second,
            density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            handler
        )
    }

    private fun attachReaderListener(reader: ImageReader, handler: Handler) {
        reader.setOnImageAvailableListener({ ir ->
            val img = try { ir.acquireLatestImage() } catch (_: Exception) { null } ?: return@setOnImageAvailableListener
            try {
                if (closed.get()) return@setOnImageAvailableListener
                val width = img.width
                val height = img.height
                val stamp = SystemClock.elapsedRealtime()
                val epoch = owner.generation
                val accepted = owner.frame(epoch, stamp, width, height)
                if (!accepted || !ready || !sendVisionFrames) return@setOnImageAvailableListener

                val plane = img.planes[0]
                val buffer = plane.buffer
                val pixelStride = plane.pixelStride
                val rowStride = plane.rowStride
                val rowPadding = rowStride - pixelStride * width
                val paddedW = width + rowPadding / pixelStride
                val bitmap = Bitmap.createBitmap(paddedW, height, Bitmap.Config.ARGB_8888)
                try {
                    bitmap.copyPixelsFromBuffer(buffer)
                    val frameBitmap = if (paddedW != width) {
                        Bitmap.createBitmap(bitmap, 0, 0, width, height)
                    } else bitmap
                    try {
                        val b64 = sampler.sample(frameBitmap, allowImage = true, nowMs = stamp) ?: return@setOnImageAvailableListener
                        lastFrameId = stamp
                        synchronized(activeFrames) {
                            activeFrames.add(stamp)
                            while (activeFrames.size > UnifiedActionBridge.MAX_PICTURES) {
                                val first = activeFrames.iterator().next()
                                activeFrames.remove(first)
                            }
                        }
                        engine.sendFrameJpeg(b64, stamp)
                    } finally {
                        if (frameBitmap !== bitmap) frameBitmap.recycle()
                    }
                } finally {
                    bitmap.recycle()
                }
            } catch (e: Exception) {
                Log.w("Joyride", "Frame sample error: ${e.javaClass.simpleName}")
            } finally {
                img.close()
            }
        }, handler)
    }

    fun resize(next: Pair<Int, Int>) {
        if (closed.get() || next == size) return
        size = next
        val handler = captureHandler ?: return
        handler.post {
            if (closed.get()) return@post
            try {
                val oldReader = imageReader
                val newReader = ImageReader.newInstance(next.first, next.second, PixelFormat.RGBA_8888, 2)
                attachReaderListener(newReader, handler)
                virtualDisplay?.resize(next.first, next.second, owner.resources.displayMetrics.densityDpi)
                virtualDisplay?.surface = newReader.surface
                imageReader = newReader
                oldReader?.close()
                sampler.reset()
            } catch (e: Exception) {
                Log.w("Joyride", "Resize error: ${e.javaClass.simpleName}")
            }
        }
    }

    fun interrupt() {
        sampler.reset()
        activeFrames.clear()
    }

    private fun dispatchAction(callId: String, name: String, action: UnifiedAction) {
        when (action.action) {
            "home" -> {
                val ok = owner.performGlobal(AccessibilityService.GLOBAL_ACTION_HOME)
                engine.sendToolResponse(callId, name, ok)
            }
            "recents" -> {
                val ok = owner.performGlobal(AccessibilityService.GLOBAL_ACTION_RECENTS)
                engine.sendToolResponse(callId, name, ok)
            }
            "wait" -> {
                main.postDelayed({
                    if (!closed.get()) engine.sendToolResponse(callId, name, true)
                }, 400L)
            }
            "launch" -> {
                val query = action.text?.trim().orEmpty()
                val ok = query.isNotBlank() && owner.launchApp(query)
                engine.sendToolResponse(callId, name, ok, if (ok) "" else "App not found")
            }
            else -> {
                val snapshot = synchronized(activeFrames) { activeFrames.toSet() }
                val effectiveAction = if (action.frameId == null && lastFrameId > 0L) {
                    action.copy(frameId = lastFrameId)
                } else action
                UnifiedActionBridge.dispatch(effectiveAction, owner.generation, snapshot, owner) { ok ->
                    engine.sendToolResponse(callId, name, ok)
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun startAudioLoop() {
        audioExec.execute {
            try {
                val sampleRate = 16_000
                val minBuf = AudioRecord.getMinBufferSize(
                    sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
                ).coerceAtLeast(3200)
                val record = AudioRecord(
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf * 2
                )
                if (record.state != AudioRecord.STATE_INITIALIZED) {
                    record.release()
                    return@execute
                }
                audioRecord = record
                record.startRecording()
                val chunk = ByteArray(3200) // 100ms at 16kHz 16-bit mono
                while (!closed.get()) {
                    val read = record.read(chunk, 0, chunk.size)
                    if (read > 0 && read % 2 == 0) {
                        engine.sendAudioPcm(chunk.copyOf(read))
                    }
                }
            } catch (e: Exception) {
                Log.w("Joyride", "AudioRecord stopped: ${e.javaClass.simpleName}")
            }
        }
    }

    @Synchronized
    private fun playAudio(pcm24kMono: ByteArray) {
        if (closed.get()) return
        try {
            var track = audioTrack
            if (track == null) {
                val rate = 24_000
                val minBuf = AudioTrack.getMinBufferSize(
                    rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT
                ).coerceAtLeast(4800)
                track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANT)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(rate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(minBuf * 2)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
                track.play()
                audioTrack = track
            }
            track.write(pcm24kMono, 0, pcm24kMono.size)
        } catch (e: Exception) {
            Log.w("Joyride", "AudioTrack error: ${e.javaClass.simpleName}")
        }
    }

    private fun finish(reason: String?) {
        if (!closed.get()) {
            main.post { onEnd(reason) }
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        ready = false
        runCatching { engine.stop() }
        runCatching { audioRecord?.stop() }
        runCatching { audioRecord?.release() }
        audioRecord = null
        audioExec.shutdownNow()
        runCatching { audioTrack?.stop() }
        runCatching { audioTrack?.release() }
        audioTrack = null
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        runCatching { imageReader?.close() }
        imageReader = null
        runCatching { projection?.stop() }
        projection = null
        captureThread?.quitSafely()
        captureThread = null
        captureHandler = null
        activeFrames.clear()
    }
}
