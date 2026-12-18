package com.giber.mediasystem

import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.graphics.YuvImage
import android.hardware.Camera
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicInteger

/** One camera at a time; all hardware operations serialized on a dedicated thread. */
@Suppress("DEPRECATION")
internal class GiberCamera {
    companion object {
        fun availableFacings(): Set<String> = runCatching {
            (0 until Camera.getNumberOfCameras()).mapNotNull { id ->
                runCatching {
                    val info = Camera.CameraInfo(); Camera.getCameraInfo(id,info)
                    when (info.facing) {
                        Camera.CameraInfo.CAMERA_FACING_FRONT -> "front"
                        Camera.CameraInfo.CAMERA_FACING_BACK -> "rear"
                        else -> null
                    }
                }.getOrNull()
            }.toSet()
        }.getOrDefault(emptySet())
    }
    private val worker = HandlerThread("giber-camera").apply { start() }
    private val h = Handler(worker.looper)
    private val epoch = AtomicInteger()
    @Volatile var state = "off"
        private set
    @Volatile var facing = "front"
        private set
    @Volatile var detail = ""
        private set
    @Volatile var rotation = 0
        private set
    @Volatile var resolution = ""
        private set
    @Volatile private var lease = 0L
    private data class Frame(val epoch: Int, val time: Long, val jpeg: ByteArray)
    @Volatile private var latest: Frame? = null
    private var camera: Camera? = null // worker only
    private var texture: SurfaceTexture? = null
    private var lastEncoded = 0L

    @Synchronized fun start(which: String, displayDegrees: Int) {
        val gen = epoch.incrementAndGet()
        latest = null; facing = which; detail = ""; resolution = ""; state = "starting"
        lease = SystemClock.elapsedRealtime()
        h.post {
            release()
            if (gen != epoch.get()) return@post
            try {
                val wanted = if (which == "front") Camera.CameraInfo.CAMERA_FACING_FRONT else Camera.CameraInfo.CAMERA_FACING_BACK
                val info = Camera.CameraInfo()
                val id = (0 until Camera.getNumberOfCameras()).firstOrNull { Camera.getCameraInfo(it, info); info.facing == wanted }
                    ?: error("Camera not found")
                Camera.getCameraInfo(id, info)
                val c = Camera.open(id); camera = c
                c.setErrorCallback { code, _ -> fail(gen, "Camera error $code") }
                val p = c.parameters
                check(p.supportedPreviewFormats.contains(ImageFormat.NV21)) { "NV21 unavailable" }
                val sizes = p.supportedPreviewSizes.orEmpty().filter {
                    it.width in 2..1280 && it.height in 2..1280 && it.width % 2 == 0 && it.height % 2 == 0 &&
                        it.width.toLong() * it.height <= 1280L * 720
                }
                val size = sizes.firstOrNull { it.width == 640 && it.height == 480 }
                    ?: sizes.filter { it.width * it.height <= 640 * 480 }.maxByOrNull { it.width * it.height }
                    ?: sizes.minByOrNull { it.width * it.height } ?: error("No bounded NV21 preview size")
                p.setPreviewSize(size.width, size.height); p.previewFormat = ImageFormat.NV21
                val ranges = p.supportedPreviewFpsRange.orEmpty().filter { it[0] <= 15000 && it[1] >= 15000 }
                ranges.minWithOrNull(compareBy<IntArray> { kotlin.math.abs(it[1] - 15000) }.thenBy { it[1] - it[0] })?.let { p.setPreviewFpsRange(it[0], it[1]) }
                c.parameters = p
                val actual = c.parameters.previewSize; val w = actual.width; val ht = actual.height
                val angle = if (which == "front") (info.orientation + displayDegrees) % 360 else (info.orientation - displayDegrees + 360) % 360
                if (gen != epoch.get()) { release(); return@post }
                rotation = angle; resolution = "${w}x${ht}"
                val t = SurfaceTexture(false); texture = t; t.setDefaultBufferSize(w, ht)
                // Offscreen preview target; the vendor HAL must support async buffer dropping.
                c.setPreviewTexture(t)
                val length = w * ht * ImageFormat.getBitsPerPixel(ImageFormat.NV21) / 8
                lastEncoded = 0L
                c.setPreviewCallbackWithBuffer { data, source ->
                    try {
                        if (gen == epoch.get() && data != null) {
                            val now = SystemClock.elapsedRealtime()
                            if (now - lastEncoded >= 200) {
                                lastEncoded = now
                                val out = ByteArrayOutputStream(64 * 1024)
                                if (YuvImage(data, ImageFormat.NV21, w, ht, null).compressToJpeg(Rect(0,0,w,ht), 65, out) && gen == epoch.get()) {
                                    synchronized(this@GiberCamera) { if (gen == epoch.get()) { latest = Frame(gen, now, out.toByteArray()); state = "live" } }
                                }
                            }
                        }
                    } catch (e: Exception) { fail(gen, "JPEG: ${e.javaClass.simpleName}") }
                    finally { if (camera === source && data != null) runCatching { source.addCallbackBuffer(data) } }
                }
                repeat(3) { c.addCallbackBuffer(ByteArray(length)) }
                c.startPreview()
                h.postDelayed({ if (gen == epoch.get() && state == "starting") fail(gen, "No preview frames") }, 8000)
            } catch (e: Exception) { fail(gen, e.message ?: e.javaClass.simpleName) }
        }
    }
    private fun fail(gen: Int, message: String) {
        synchronized(this) {
            if (gen != epoch.get()) return
            latest = null; detail = message.take(160); state = "error"
        }
        release()
    }
    private fun release() {
        val old = camera; camera = null
        if (old != null) {
            runCatching { old.setPreviewCallbackWithBuffer(null) }
            runCatching { old.stopPreview() }; runCatching { old.release() }
        }
        texture?.let { runCatching { it.release() } }; texture = null
    }
    @Synchronized fun stop() {
        epoch.incrementAndGet(); latest = null; state = "off"; detail = ""; resolution = ""
        h.post { release() }
    }
    fun expired() = state in setOf("starting", "live") && (SystemClock.elapsedRealtime() - lease > 10000L || (state == "live" && latest?.let { SystemClock.elapsedRealtime() - it.time > 8000L } == true))
    @Synchronized fun frame(): ByteArray? {
        if (state !in setOf("starting", "live")) return null
        lease = SystemClock.elapsedRealtime()
        val f = latest ?: return null
        return if (f.epoch == epoch.get() && state == "live" && SystemClock.elapsedRealtime() - f.time <= 1500) f.jpeg else null
    }
    fun close() { stop(); h.post { worker.quitSafely() } }
}

