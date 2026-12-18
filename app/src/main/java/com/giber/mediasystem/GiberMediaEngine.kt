package com.giber.mediasystem

import android.content.Context
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log
import android.view.Surface
import android.view.TextureView
import java.util.concurrent.atomic.AtomicInteger

/** GIBER_ASYNC_PLAYER_0723. All MediaPlayer calls and SAF I/O run on one Looper. */
internal class GiberMediaEngine(private val context: Context) {
    private val ui = Handler(Looper.getMainLooper())
    private val thread = HandlerThread("GiberMediaWorker").apply { start() }
    private val worker = Handler(thread.looper)
    private val slots = AtomicInteger(0)
    private var closed = false // UI only

    // One active and at most one replacement. A stuck Binder call cannot spawn unlimited workers.
    fun create(viewContext: Context, uri: Uri, notify: (Session, String, String) -> Unit): Session? {
        if (closed || slots.get() >= 2) return null
        slots.incrementAndGet()
        return try { Session(viewContext, uri, notify) }
        catch (e: Exception) { slots.decrementAndGet(); throw e }
    }
    fun close() { closed = true; thread.quitSafely() }

    internal inner class Session(
        viewContext: Context, private val uri: Uri,
        private val notify: (Session, String, String) -> Unit
    ) {
        val view = TextureView(viewContext)
        @Volatile private var cancelled = false
        @Volatile var duration = 0; private set
        @Volatile var currentPosition = 0; private set
        private var handedOff = false // UI only
        private var mp: MediaPlayer? = null // worker only
        private var surface: Surface? = null // worker only
        private var ready = false // worker only
        private var focus: AudioFocusRequest? = null // worker only
        private val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        private var disposed = false // worker only
        private var videoWidth = 0 // UI only
        private var videoHeight = 0
        private val loadTimeout = Runnable {
            if (!cancelled) {
                Log.w("GiberLab", "[MEDIA] Load timeout; worker may still be waiting for provider")
                notify(this, "error", "Video open/prepare timed out (20 s)")
            }
        }
        private val tick = object : Runnable {
            override fun run() {
                val p = mp ?: return
                if (cancelled || !ready) return
                try {
                    currentPosition = p.currentPosition.coerceAtLeast(0)
                    worker.postDelayed(this, 500L)
                } catch (e: Exception) { fail("Position query failed", e) }
            }
        }
        init {
            view.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
                    if (cancelled || handedOff) return
                    handedOff = true
                    worker.post { open(texture) }
                }
                override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) { fit() }
                override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
                override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
                    if (!handedOff) return true
                    if (!cancelled) ui.post { notify(this@Session, "error", "Video surface lost") }
                    stopPlayback()
                    // The worker owns the producer until MediaPlayer has been released.
                    if (!worker.post { texture.release() }) texture.release()
                    return false
                }
            }
            ui.postDelayed(loadTimeout, 20_000L)
        }
        private fun fit() {
            val w = view.width.toFloat(); val h = view.height.toFloat()
            if (w <= 0f || h <= 0f || videoWidth <= 0 || videoHeight <= 0) return
            val scale = minOf(w / videoWidth, h / videoHeight)
            view.setTransform(Matrix().apply {
                setScale(videoWidth * scale / w, videoHeight * scale / h, w / 2f, h / 2f)
            })
        }
        private fun event(state: String, error: String = "") {
            ui.post {
                if (!cancelled) {
                    if (state == "playing" || state == "error" || state == "completed") ui.removeCallbacks(loadTimeout)
                    notify(this, state, error)
                }
            }
        }
        private fun fail(stage: String, e: Exception? = null) {
            val detail = if (e == null) stage else "$stage: ${e.javaClass.simpleName}"
            Log.w("GiberLab", "[MEDIA] $detail")
            event("error", detail)
            releasePlayer()
        }
        private fun open(texture: SurfaceTexture) {
            if (cancelled) return
            try {
                surface = Surface(texture)
                val p = MediaPlayer(); mp = p
                p.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
                p.setSurface(surface)
                p.setOnVideoSizeChangedListener { _, w, h ->
                    ui.post { if (!cancelled) { videoWidth = w; videoHeight = h; fit() } }
                }
                p.setOnPreparedListener { prepared ->
                    if (cancelled || mp !== prepared) return@setOnPreparedListener
                    try {
                        duration = prepared.duration.coerceAtLeast(0)
                        prepared.isLooping = false
                        if (cancelled) return@setOnPreparedListener
                        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
                            .setOnAudioFocusChangeListener({ change ->
                                if (!cancelled && change < 0) fail("Audio focus lost")
                            }, worker).build()
                        focus = request
                        check(audio.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) { "Audio focus unavailable" }
                        if (cancelled) return@setOnPreparedListener
                        prepared.start()
                        ready = true
                        if (!cancelled) {
                            Log.i("GiberLab", "[MEDIA] Player prepared and started (worker)")
                            event("playing")
                            worker.post(tick)
                        }
                    } catch (e: Exception) { fail("Start failed", e) }
                }
                p.setOnCompletionListener { if (!cancelled) { event("completed"); releasePlayer() } }
                p.setOnErrorListener { _, what, extra ->
                    if (!cancelled) fail("Playback error $what/$extra")
                    true
                }
                Log.i("GiberLab", "[MEDIA] Opening SAF descriptor (worker)")
                val afd = context.contentResolver.openAssetFileDescriptor(uri, "r")
                    ?: error("Provider returned no descriptor")
                afd.use {
                    if (cancelled) return
                    Log.i("GiberLab", "[MEDIA] SAF descriptor opened (worker)")
                    if (it.declaredLength < 0L) p.setDataSource(it.fileDescriptor)
                    else p.setDataSource(it.fileDescriptor, it.startOffset, it.declaredLength)
                }
                if (cancelled) return
                Log.i("GiberLab", "[MEDIA] Data source assigned; preparing asynchronously")
                p.prepareAsync()
            } catch (e: Exception) { if (!cancelled) fail("Open/prepare failed", e) }
        }
        private fun command(action: (MediaPlayer) -> Unit) {
            if (cancelled) return
            worker.post {
                val p = mp
                if (!cancelled && ready && p != null) {
                    try { action(p) } catch (e: Exception) { fail("Playback command failed", e) }
                }
            }
        }
        fun pause() = command { it.pause() }
        fun start() = command { it.start() }
        fun seekTo(ms: Int) = command { it.seekTo(ms.toLong(), MediaPlayer.SEEK_CLOSEST_SYNC) }
        private fun releasePlayer() {
            ready = false
            worker.removeCallbacks(tick)
            val f = focus; focus = null
            if (f != null) runCatching { audio.abandonAudioFocusRequest(f) }
            val p = mp; mp = null
            runCatching { p?.release() }
            val s = surface; surface = null
            runCatching { s?.release() }
        }
        fun stopPlayback() {
            if (cancelled) return
            cancelled = true
            ui.removeCallbacks(loadTimeout)
            worker.post {
                if (!disposed) {
                    disposed = true
                    releasePlayer()
                    slots.decrementAndGet()
                }
            }
        }
    }
}
