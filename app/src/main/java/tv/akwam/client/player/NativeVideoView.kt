package tv.akwam.client.player

import android.content.Context
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.widget.FrameLayout
import tv.akwam.client.data.Diag

/**
 * Native video surface backed by [TextureView] + [MediaPlayer].
 *
 * `VideoView` sits on a `SurfaceView`, whose surface is composited behind the
 * activity window. Several Android 10 TV boxes decode the audio track fine but
 * show a black video plane in that setup. A TextureView renders the frames
 * inside the normal view hierarchy, so the picture follows the same
 * composition path as the controls and works on those boxes, while keeping the
 * same small API the player already uses.
 */
class NativeVideoView(context: Context) : FrameLayout(context) {

    private val texture = TextureView(context)
    private var player: MediaPlayer? = null
    private var surface: Surface? = null

    private var overlay: SurfaceView? = null
    private var usingOverlay = false
    private var textureFrames = 0L
    private val handler = Handler(Looper.getMainLooper())
    private var watchdogRunning = false

    private var pendingUri: Uri? = null
    private var pendingHeaders: Map<String, String>? = null

    private var preparedCallback: ((MediaPlayer) -> Unit)? = null
    private var completionCallback: ((MediaPlayer) -> Unit)? = null
    private var errorCallback: ((MediaPlayer, Int, Int) -> Boolean)? = null

    init {
        setBackgroundColor(Color.BLACK)
        keepScreenOn = true
        addView(
            texture,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.CENTER)
        )
        texture.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                if (usingOverlay) return
                Diag.count("player.native.surface")
                attachSurface(st)
                val uri = pendingUri ?: return
                val headers = pendingHeaders
                pendingUri = null
                pendingHeaders = null
                open(uri, headers)
            }

            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {}

            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                Diag.count("player.native.surfaceLost")
                if (!usingOverlay) player?.setSurface(null)
                surface?.release()
                surface = null
                return true
            }

            override fun onSurfaceTextureUpdated(st: SurfaceTexture) {
                textureFrames++
            }
        }
        player = MediaPlayer().apply {
            runCatching {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                        .build()
                )
            }
            setOnPreparedListener { mp ->
                runCatching {
                    mp.setVideoScalingMode(MediaPlayer.VIDEO_SCALING_MODE_SCALE_TO_FIT)
                }
                fitToVideo(mp.videoWidth, mp.videoHeight)
                preparedCallback?.invoke(mp)
                armSurfaceWatchdog()
            }
            setOnCompletionListener { mp -> completionCallback?.invoke(mp) }
            setOnErrorListener { mp, what, extra ->
                errorCallback?.invoke(mp, what, extra) ?: false
            }
        }
    }

    private fun attachSurface(st: SurfaceTexture) {
        surface?.release()
        surface = Surface(st)
        player?.setSurface(surface)
    }

    /** The surface the player should use right now (texture or overlay fallback). */
    private fun currentSurface(): Surface? =
        if (usingOverlay) overlay?.holder?.surface?.takeIf { it.isValid } else surface

    /**
     * Some Android 10 TV boxes accept frames from the decoder into a
     * TextureView but never composite them, leaving a black picture. When no
     * texture frame has arrived shortly after playback starts, fall back to a
     * SurfaceView in the media-overlay layer, which is the other compositing
     * path such boxes use successfully for browser video.
     */
    private fun armSurfaceWatchdog() {
        if (usingOverlay || watchdogRunning) return
        watchdogRunning = true
        handler.removeCallbacks(surfaceWatchdog)
        handler.postDelayed(surfaceWatchdog, 6_000)
    }

    private val surfaceWatchdog = Runnable {
        watchdogRunning = false
        val mp = player ?: return@Runnable
        if (usingOverlay) return@Runnable
        val playing = runCatching { mp.isPlaying }.getOrDefault(false)
        val hasVideo = runCatching { mp.videoWidth > 0 }.getOrDefault(false)
        if (!playing || !hasVideo || textureFrames > 0) return@Runnable
        switchToOverlay(mp)
    }

    private fun switchToOverlay(mp: MediaPlayer) {
        if (usingOverlay) return
        usingOverlay = true
        Diag.count("player.native.overlay")
        Diag.log("player", "no texture frames after 6s, switching to surface overlay")
        val view = SurfaceView(context).apply {
            setBackgroundColor(Color.BLACK)
            runCatching { setZOrderMediaOverlay(true) }
        }
        overlay = view
        addView(view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.CENTER))
        view.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                val s = holder.surface ?: return
                if (!s.isValid) return
                runCatching { mp.setSurface(s) }
                texture.visibility = View.GONE
                Diag.count("player.native.overlaySurface")
                val uri = pendingUri
                if (uri != null) {
                    val headers = pendingHeaders
                    pendingUri = null
                    pendingHeaders = null
                    open(uri, headers)
                }
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                runCatching { mp.setSurface(null) }
            }
        })
    }

    /** Letterboxes the texture inside this view, preserving the video aspect. */
    private fun fitToVideo(videoWidth: Int, videoHeight: Int) {
        if (videoWidth <= 0 || videoHeight <= 0) return
        val parentWidth = width.takeIf { it > 0 } ?: return
        val parentHeight = height.takeIf { it > 0 } ?: return
        val scale = minOf(
            parentWidth.toFloat() / videoWidth,
            parentHeight.toFloat() / videoHeight
        )
        texture.layoutParams = LayoutParams(
            (videoWidth * scale).toInt().coerceAtLeast(1),
            (videoHeight * scale).toInt().coerceAtLeast(1),
            Gravity.CENTER
        )
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val mp = player ?: return
        if (mp.videoWidth > 0) fitToVideo(mp.videoWidth, mp.videoHeight)
    }

    fun setVideoURI(uri: Uri) = setVideoURI(uri, null)

    fun setVideoURI(uri: Uri, headers: Map<String, String>?) {
        if (currentSurface() == null) {
            pendingUri = uri
            pendingHeaders = headers
            return
        }
        open(uri, headers)
    }

    private fun open(uri: Uri, headers: Map<String, String>?) {
        val mp = player ?: return
        val s = currentSurface()
        handler.removeCallbacks(surfaceWatchdog)
        watchdogRunning = false
        textureFrames = 0
        val started = runCatching {
            mp.reset()
            if (s != null) mp.setSurface(s)
            if (!headers.isNullOrEmpty()) {
                mp.setDataSource(context, uri, headers)
            } else {
                mp.setDataSource(context, uri)
            }
            mp.prepareAsync()
        }
        if (started.isFailure) {
            errorCallback?.invoke(mp, 1, 0)
        }
    }

    fun start() {
        runCatching { player?.start() }
        armSurfaceWatchdog()
    }

    fun pause() {
        runCatching { player?.pause() }
    }

    fun stopPlayback() {
        pendingUri = null
        pendingHeaders = null
        handler.removeCallbacks(surfaceWatchdog)
        watchdogRunning = false
        val mp = player ?: return
        val s = currentSurface()
        runCatching {
            mp.reset()
            if (s != null) mp.setSurface(s)
        }
    }

    fun seekTo(ms: Int) {
        runCatching { player?.seekTo(ms) }
    }

    val duration: Int
        get() = runCatching { player?.duration ?: 0 }.getOrDefault(0)

    val currentPosition: Int
        get() = runCatching { player?.currentPosition ?: 0 }.getOrDefault(0)

    val isPlaying: Boolean
        get() = runCatching { player?.isPlaying == true }.getOrDefault(false)

    fun setOnPreparedListener(listener: (MediaPlayer) -> Unit) {
        preparedCallback = listener
    }

    fun setOnCompletionListener(listener: (MediaPlayer) -> Unit) {
        completionCallback = listener
    }

    fun setOnErrorListener(listener: (MediaPlayer, Int, Int) -> Boolean) {
        errorCallback = listener
    }

    fun release() {
        pendingUri = null
        pendingHeaders = null
        handler.removeCallbacks(surfaceWatchdog)
        watchdogRunning = false
        runCatching { player?.setSurface(null) }
        runCatching { player?.release() }
        player = null
        surface?.release()
        surface = null
        overlay = null
    }
}
