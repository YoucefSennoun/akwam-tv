package tv.akwam.client.player

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.SystemClock
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import tv.akwam.client.App
import tv.akwam.client.data.Diag
import tv.akwam.client.data.Filter
import tv.akwam.client.data.FilterConfig
import tv.akwam.client.data.Http
import tv.akwam.client.data.NavPolicy
import tv.akwam.client.data.Parsers
import tv.akwam.client.data.Playback
import tv.akwam.client.data.VideoSource
import tv.akwam.client.data.WatchOption
import tv.akwam.client.ui.Theme
import tv.akwam.client.ui.Ui
import java.io.ByteArrayInputStream

/**
 * Fullscreen playback of akwam.ss.
 *
 * Two engines, chosen in Settings:
 *
 * * **Web (default).** The site's own `/watch/...` page is loaded in a WebView.
 *   The page already contains a working player, its servers and its cookies.
 *   CSS is injected to make the video fill the screen and hide the page chrome;
 *   no stream URL is extracted.
 * * **Native.** The watch page is fetched with the shared cookie jar and the
 *   direct MP4 `<source>` elements are played by the native TextureView player. Useful when the
 *   embedded player is heavy or broken on the 1 GB box.
 *
 * The D-pad always has a native control bar: play/pause, ±10 s, quality,
 * another server and exit. Media keys work while the bar is hidden. BACK peels
 * one layer at a time (quality panel → controls → activity).
 */
class PlayerActivity : Activity() {

    companion object {
        const val EXTRA_PAGE = "page_url"
        const val EXTRA_TITLE = "title"
        const val EXTRA_SERIES = "series_url"

        /** Resume point in milliseconds; 0 means "from the beginning". */
        const val EXTRA_START_MS = "start_ms"

        /** 0 = site WebView, 1 = native player (default). */
        const val EXTRA_MODE = "player_mode"
        const val EXTRA_WATCH = "watch_url"
        const val EXTRA_QUALITY = "quality"

        private const val MODE_WEB = 0
        private const val MODE_NATIVE = 1
        private const val PERSIST_INTERVAL_MS = 10_000L
        private const val SEEK_STEP_SECONDS = 10
        private const val NATIVE_PREPARE_TIMEOUT_MS = 30_000L

        private const val JS_STATE =
            "(function(){try{var vs=document.querySelectorAll('video');" +
                "for(var i=0;i<vs.length;i++){var v=vs[i];" +
                "if(v&&(v.duration>0||!v.paused)){return [(v.currentTime||0)," +
                "(v.duration||0),(v.paused?'paused':'playing')].join('|');}}}" +
                "catch(e){}return '0|0|none';})()"

        private const val JS_PLAY_PAUSE =
            "(function(){try{var vs=document.querySelectorAll('video');" +
                "for(var i=0;i<vs.length;i++){var v=vs[i];" +
                "if(v&&(v.duration>0||!v.paused||v.readyState>0)){" +
                "if(v.paused){v.play();return 'playing';}v.pause();return 'paused';}}}" +
                "catch(e){}return 'none';})()"

        private const val JS_PAUSE =
            "(function(){try{var vs=document.querySelectorAll('video');" +
                "for(var i=0;i<vs.length;i++){try{vs[i].pause();}catch(e){}}}" +
                "catch(e){}})()"

        /**
         * Deterministic fullscreen for the site player.
         *
         * `requestFullscreen()` needs a real gesture inside the page; a press
         * on one of our native buttons does not count, so Chromium silently
         * refuses it. Instead the video and its ancestor chain are pinned to
         * the viewport with inline styles (surviving transforms/clipping and
         * the site's own containers), the page chrome is hidden, and the
         * original inline styles are restored on exit.
         *
         * mode: 1 enter, 0 exit, -1 toggle.
         */
        private fun jsFullscreen(mode: Int): String =
            "(function(mode){try{" +
                "var fn=window.__akwamFs;" +
                "if(!fn){fn=window.__akwamFs=function(mode){try{" +
                "var v=document.querySelector('video');if(!v)return 'none';" +
                "var root=document.documentElement;" +
                "var want=mode<0?!root.classList.contains('akwam-tv-fs'):mode>0;" +
                "if(!want){" +
                "root.classList.remove('akwam-tv-fs');" +
                "var all=document.querySelectorAll('[data-akwam-fs],[data-akwam-fs-hide]');" +
                "for(var i=0;i<all.length;i++){var el=all[i];" +
                "el.style.cssText=el.getAttribute('data-akwam-fs')||el.getAttribute('data-akwam-fs-hide')||'';" +
                "el.removeAttribute('data-akwam-fs');el.removeAttribute('data-akwam-fs-hide');}" +
                "return 'off';}" +
                "root.classList.add('akwam-tv-fs');" +
                "var el=v,guard=0;" +
                "while(el&&el!==document.body&&guard++<50){" +
                "if(!el.hasAttribute('data-akwam-fs')){el.setAttribute('data-akwam-fs',el.style.cssText||'');}" +
                "el.style.setProperty('position','fixed','important');" +
                "el.style.setProperty('inset','0','important');" +
                "el.style.setProperty('width','100vw','important');" +
                "el.style.setProperty('height','100vh','important');" +
                "el.style.setProperty('max-width','none','important');" +
                "el.style.setProperty('max-height','none','important');" +
                "el.style.setProperty('margin','0','important');" +
                "el.style.setProperty('padding','0','important');" +
                "el.style.setProperty('border','0','important');" +
                "el.style.setProperty('transform','none','important');" +
                "el.style.setProperty('filter','none','important');" +
                "el.style.setProperty('overflow','hidden','important');" +
                "el.style.setProperty('background','#000','important');" +
                "el.style.setProperty('z-index','2147483647','important');" +
                "var p=el.parentElement;" +
                "if(p){var kids=p.children;for(var j=0;j<kids.length;j++){var k=kids[j];" +
                "if(k!==el){" +
                "if(!k.hasAttribute('data-akwam-fs-hide')){k.setAttribute('data-akwam-fs-hide',k.style.cssText||'');}" +
                "k.style.setProperty('display','none','important');}}}" +
                "el=p;}" +
                "v.style.setProperty('object-fit','contain','important');" +
                "return 'on';}catch(e){return 'none';}};}" +
                "return fn(mode);}catch(e){return 'none';}})($mode)"

        private fun jsSeekTo(ms: Long): String =
            "(function(t){try{var vs=document.querySelectorAll('video');" +
                "for(var i=0;i<vs.length;i++){var v=vs[i];" +
                "if(v&&v.duration>0){v.currentTime=Math.min(t,v.duration-1);return 'true';}}}" +
                "catch(e){}return 'false';})(${ms.coerceAtLeast(0L)})"

        /**
         * Makes the site's player page usable on a TV: the video owns the whole
         * viewport and the page chrome is hidden. Selectors are deliberately
         * narrow so the player's own controls are never hidden.
         */
        private const val CSS =
            "html,body{margin:0!important;padding:0!important;background:#000!important;" +
                "overflow:hidden!important;min-height:100%!important;}" +
                "body>header,body>footer,.site-header,.site-footer,.navbar,.main-header," +
                ".entry-header,.breadcrumb,.comments,#comments,.widget,.sidebar," +
                ".social,.share,.ads,.ad,.adsbygoogle{display:none!important;}" +
                "video{background:#000!important;}" +
                "html.akwam-tv-fs,html.akwam-tv-fs body{overflow:hidden!important;" +
                "background:#000!important;margin:0!important;padding:0!important;}" +
                "*{scrollbar-width:none!important;}"
    }

    private val app: App get() = application as App
    private val job = SupervisorJob()
    private val scope = CoroutineScope(job + Dispatchers.Main.immediate)
    private val main = Handler(Looper.getMainLooper())

    private lateinit var root: FrameLayout
    private lateinit var stage: FrameLayout
    private lateinit var overlay: FrameLayout
    private lateinit var loadingBox: LinearLayout
    private lateinit var loadingText: TextView
    private lateinit var errorBox: LinearLayout
    private lateinit var errorText: TextView
    private lateinit var errorRetry: TextView
    private lateinit var errorQuality: TextView
    private lateinit var hint: TextView
    private lateinit var qualityPanel: FrameLayout
    private lateinit var qualityList: LinearLayout
    private lateinit var qualityTitle: TextView

    private lateinit var controls: LinearLayout
    private lateinit var playPause: TextView
    private lateinit var positionLabel: TextView
    private lateinit var progress: ProgressBar
    private var controlsShown = false
    private var qualityShown = false

    private var web: WebView? = null
    private var video: NativeVideoView? = null
    private var customView: View? = null
    private var customCallback: WebChromeClient.CustomViewCallback? = null

    /** Whether the site page is currently pinned to the viewport (see jsFullscreen). */
    private var webFullscreen = false

    /** Loopback relay feeding the native player via chain-completing TLS (see MediaRelay). */
    private val relay = MediaRelay()

    /** Direct MP4 URLs in watch-page HTML (source elements, JSON-LD, share intents). */
    private val mediaUrlRegex = Regex("https://[A-Za-z0-9.-]+/download/[^\"'\\s<>]*\\.mp4")

    private var mode = MODE_WEB
    private var pageUrl = ""
    private var watchUrl: String? = null
    private var title = ""
    private var seriesUrl: String? = null
    private var preferredQuality = "auto"
    private var options: List<WatchOption> = emptyList()
    private var sources: List<VideoSource> = emptyList()
    private var optionIndex = 0
    private var sourceIndex = 0

    private var startMs = 0L
    private var lastPosMs = -1L
    private var lastDurMs = -1L
    private var lastPersistAt = 0L
    private var resumeSettled = false
    private var resumeTries = 0
    private var playbackState = "paused"
    private var heartbeatStarted = false
    private var inError = false
    private var destroyed = false
    private var rendererGone = false
    private var triedNativeFallback = false

    /** Watch pages (servers) tried by the native engine during this playback. */
    private var triedServers = 0

    private var filterActive = false
    private var filterRules = Filter.Config()
    private var blockedThisLoad = 0
    private var filterRelaxed = false
    private var autoOffPersisted = false

    // -------------------------------------------------------------- lifecycle
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pageUrl = intent.getStringExtra(EXTRA_PAGE).orEmpty()
        title = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        seriesUrl = intent.getStringExtra(EXTRA_SERIES)
        startMs = intent.getLongExtra(EXTRA_START_MS, 0L).coerceAtLeast(0L)
        mode = if (intent.getIntExtra(EXTRA_MODE, MODE_NATIVE) == MODE_NATIVE) MODE_NATIVE else MODE_WEB
        watchUrl = intent.getStringExtra(EXTRA_WATCH)
        preferredQuality = intent.getStringExtra(EXTRA_QUALITY) ?: app.prefs.preferredQuality
        if (preferredQuality.isBlank()) preferredQuality = "auto"
        if (pageUrl.isEmpty()) {
            finish()
            return
        }

        Diag.setVerbose(app.prefs.verboseLogging)
        Diag.count("player.open")
        Diag.log("player", "open ${Diag.safeUrl(pageUrl)} mode=$mode")

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        Theme.immersive(this)

        root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        stage = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        root.addView(stage, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        hint = buildHint()
        root.addView(
            hint,
            FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.TOP)
        )

        controls = buildControls()
        root.addView(
            controls,
            FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM)
        )

        qualityPanel = buildQualityPanel()
        root.addView(qualityPanel, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        overlay = buildOverlay()
        root.addView(overlay, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        setContentView(root)
        runCatching { relay.start() }

        CookieManager.getInstance().apply {
            setAcceptCookie(true)
        }

        if (mode == MODE_NATIVE) ensureNative() else ensureWeb()
        resolve()
    }

    override fun onResume() {
        super.onResume()
        Theme.hideSystemUi(this)
        web?.onResume()
    }

    override fun onPause() {
        persistProgress()
        pausePlayback()
        hideControls()
        web?.onPause()
        CookieManager.getInstance().flush()
        super.onPause()
    }

    override fun onDestroy() {
        destroyed = true
        job.cancel()
        main.removeCallbacksAndMessages(null)
        hideCustomView()
        video?.let {
            runCatching {
                it.stopPlayback()
                stage.removeView(it)
                it.release()
            }
        }
        web?.let {
            runCatching {
                it.stopLoading()
                it.clearHistory()
                it.loadUrl("about:blank")
                stage.removeView(it)
                it.destroy()
            }
        }
        relay.stop()
        Diag.count("player.close")
        super.onDestroy()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        Diag.count("player.trim")
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) Theme.hideSystemUi(this)
    }

    // ---------------------------------------------------------------- engines
    @Suppress("SetJavaScriptEnabled")
    private fun ensureWeb(): WebView {
        web?.let { return it }
        val view = WebView(this).apply {
            setBackgroundColor(Color.BLACK)
            isFocusable = true
            isFocusableInTouchMode = true
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(view, true)
        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = false
            mediaPlaybackRequiresUserGesture = false
            javaScriptCanOpenWindowsAutomatically = false
            setSupportZoom(false)
            builtInZoomControls = false
            displayZoomControls = false
            loadWithOverviewMode = true
            useWideViewPort = true
            cacheMode = WebSettings.LOAD_DEFAULT
            setOffscreenPreRaster(false)
            setSaveFormData(false)
            setSavePassword(false)
            setSupportMultipleWindows(false)
            // Loopback relay media on an https page needs mixed-content
            // compatibility; everything else on the page is https anyway.
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            setGeolocationEnabled(false)
            allowFileAccess = false
            allowContentAccess = false
            userAgentString = Http.UA
        }
        view.webViewClient = client
        view.webChromeClient = chrome
        view.setOnLongClickListener { true }
        // A touch is the phone's way of summoning the D-pad control bar; the
        // event still reaches the page so the site's own player keeps working.
        view.setOnTouchListener { _, event ->
            if (event.action == MotionEvent.ACTION_DOWN && !controlsShown && !qualityShown) {
                showControls(takeFocus = false)
            }
            false
        }
        stage.removeAllViews()
        stage.addView(view, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        web = view
        return view
    }

    private fun ensureNative(): NativeVideoView {
        video?.let { return it }
        val view = NativeVideoView(this)
        view.setBackgroundColor(Color.BLACK)
        view.isFocusable = false
        view.isFocusableInTouchMode = false
        view.setOnPreparedListener { player ->
            main.removeCallbacks(prepareTimeout)
            Diag.count("player.native.prepared")
            Diag.log(
                "player",
                "native prepared ${player.videoWidth}x${player.videoHeight} " +
                    "dur=${player.duration}"
            )
            player.setScreenOnWhilePlaying(true)
            val target = if (startMs >= Playback.MIN_RESUME_MS) startMs else 0L
            if (target > 0) {
                view.seekTo(target.toInt())
                toast("متابعة من ${Playback.clock(target)}")
            }
            view.start()
            playbackState = "playing"
            if (controlsShown) updatePlayLabel()
            hideOverlay()
            startHeartbeat()
        }
        view.setOnCompletionListener { player ->
            playbackState = "paused"
            lastPosMs = player.duration.toLong()
            lastDurMs = player.duration.toLong()
            updatePlayLabel()
            persistProgress()
        }
        view.setOnErrorListener { _, what, extra ->
            main.removeCallbacks(prepareTimeout)
            Diag.count("player.native.error")
            Diag.important("player", "native error what=$what extra=$extra")
            handleNativeFailure()
            true
        }
        stage.removeAllViews()
        stage.addView(view, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        video = view
        return view
    }

    private fun switchToWeb(reason: String?) {
        if (destroyed) return
        main.removeCallbacks(prepareTimeout)
        mode = MODE_WEB
        video?.let {
            runCatching { it.stopPlayback() }
            stage.removeView(it)
            runCatching { it.release() }
        }
        video = null
        ensureWeb()
        reason?.let { toast(it) }
        if (watchUrl != null) loadWeb() else resolve()
    }

    // ---------------------------------------------------------------- resolve
    private fun resolve() {
        inError = false
        blockedThisLoad = 0
        filterRelaxed = false
        rendererGone = false
        triedServers = 0
        triedNativeFallback = false
        showLoading("جارٍ تجهيز المشغّل…")
        hint.text = title
        filterRules = Filter.build(
            app.prefs.filterUserBlock,
            app.prefs.filterUserAllow,
            FilterConfig.read(this)
        )
        scope.launch {
            // The watch URL is already known when the user picked a server or
            // an episode: start the page immediately and discover the other
            // servers in the background. Waiting for the detail page here used
            // to add a full round-trip (and a Cloudflare risk) before playback.
            if (mode == MODE_WEB && !watchUrl.isNullOrBlank()) {
                if (options.isEmpty()) prefetchOptions()
                loadWeb()
                return@launch
            }
            var loadedOptions = emptyList<WatchOption>()
            val pageHtml = runCatching { app.repo.watchHtml(pageUrl) }.getOrNull()
            if (pageHtml != null) {
                loadedOptions = runCatching { Parsers.watchOptions(pageHtml, pageUrl) }
                    .getOrDefault(emptyList())
            }
            if (destroyed) return@launch

            options = loadedOptions
            if (watchUrl.isNullOrBlank()) {
                val chosen = chooseOption(loadedOptions)
                watchUrl = chosen?.url
                if (chosen != null) {
                    preferredQuality = chosen.quality
                    optionIndex = loadedOptions.indexOf(chosen).coerceAtLeast(0)
                }
            } else {
                optionIndex = loadedOptions.indexOfFirst {
                    it.url.trimEnd('/').equals(watchUrl!!.trimEnd('/'), true)
                }.coerceAtLeast(0)
            }

            val target = watchUrl
            if (target.isNullOrBlank()) {
                showError("لا يوجد رابط مشاهدة على هذه الصفحة.")
                return@launch
            }
            Diag.log("player", "target ${Diag.safeUrl(target)} options=${options.size}")
            if (mode == MODE_NATIVE) loadNative(target) else loadWeb()
        }
    }

    private fun prefetchOptions() {
        scope.launch {
            val html = runCatching { app.repo.watchHtml(pageUrl) }.getOrNull() ?: return@launch
            val list = runCatching { Parsers.watchOptions(html, pageUrl) }
                .getOrDefault(emptyList())
            if (destroyed || list.isEmpty()) return@launch
            options = list
            if (watchUrl.isNullOrBlank()) watchUrl = chooseOption(list)?.url
            Diag.log("player", "options prefetched=${list.size}")
        }
    }

    private fun chooseOption(list: List<WatchOption>): WatchOption? {
        if (list.isEmpty()) return null
        if (preferredQuality != "auto") {
            list.firstOrNull { it.quality.equals(preferredQuality, true) }?.let { return it }
        }
        return list.first()
    }

    private fun loadWeb() {
        val view = ensureWeb()
        val target = watchUrl ?: return
        mode = MODE_WEB
        currentLoadStarted()
        showLoading("جارٍ تحميل المشغّل…")
        web?.requestFocus()
        view.loadUrl(target, mapOf("Referer" to pageUrl))
    }

    private fun loadNative(target: String) {
        mode = MODE_NATIVE
        ensureNative()
        showLoading("جارٍ تجهيز المشغّل المدمج…")
        val startOption = optionIndex
        scope.launch {
            var found: List<VideoSource> = emptyList()
            var foundUrl = target
            var foundIndex = startOption
            val attempts = if (options.isEmpty()) 1 else minOf(options.size, 4)
            for (i in 0 until attempts) {
                if (destroyed) return@launch
                val candidate = if (options.isEmpty()) target else options[(startOption + i) % options.size].url
                // Always refetch: the site's media URLs are time-limited, so a
                // cached watch page can contain tokens that already expired.
                val html = runCatching { app.repo.watchHtml(candidate, force = true) }.getOrNull()
                if (html == null) {
                    Diag.important("player", "watch fetch failed ${Diag.safeUrl(candidate)}")
                    continue
                }
                val list = runCatching { Parsers.videoSources(html) }.getOrDefault(emptyList())
                if (list.isNotEmpty()) {
                    found = list
                    foundUrl = candidate
                    foundIndex = if (options.isEmpty()) 0 else (startOption + i) % options.size
                    break
                }
                Diag.important("player", "no sources in ${Diag.safeUrl(candidate)}")
            }
            if (destroyed) return@launch
            sources = found
            sourceIndex = 0
            if (found.isEmpty()) {
                triedNativeFallback = true
                switchToWeb("لم نجد مصدرًا مباشرًا، جرّبنا مشغّل الموقع")
                return@launch
            }
            watchUrl = foundUrl
            optionIndex = foundIndex
            sourceIndex = chooseSource(found, preferredQuality)
            Diag.count("player.native.sources", found.size.toLong())
            Diag.log("player", "native sources=${found.size} pick=${found[sourceIndex].quality}")
            playSource(found[sourceIndex])
        }
    }

    private fun chooseSource(list: List<VideoSource>, preferred: String): Int {
        if (list.isEmpty()) return 0
        if (preferred != "auto") {
            val i = list.indexOfFirst { it.quality.equals(preferred, true) }
            if (i >= 0) return i
        }
        return 0
    }

    private fun playSource(source: VideoSource) {
        val view = ensureNative()
        val target = watchUrl
        if (target == null) {
            showError("لا يوجد رابط مشاهدة صالح.")
            return
        }
        sourceIndex = sources.indexOf(source).coerceAtLeast(0)
        currentLoadStarted()
        startMs = if (startMs >= Playback.MIN_RESUME_MS) startMs else 0L
        playSourceInternal(view, source, target)
    }

    private fun playSourceInternal(view: NativeVideoView, source: VideoSource, referer: String) {
        showLoading("جارٍ تحميل الفيديو… (${source.label})")
        main.removeCallbacks(prepareTimeout)
        view.stopPlayback()
        // The relay is started in onCreate; restart it if the socket was lost.
        if (!relay.isRunning) runCatching { relay.start() }
        val headers = mapOf(
            "Referer" to referer,
            "User-Agent" to Http.UA,
            "Accept" to "*/*"
        )
        try {
            // The platform media stack refuses the download hosts' incomplete
            // TLS chains, so feed the player from the loopback relay (which
            // completes the chain upstream) whenever it is available.
            val relayUrl = if (relay.isRunning) {
                runCatching { relay.urlFor(source.url, headers) }.getOrNull()
            } else null
            if (relayUrl != null) {
                Diag.count("player.relay.native")
                view.setVideoURI(Uri.parse(relayUrl))
            } else {
                Diag.important("player", "relay unavailable, trying direct uri")
                view.setVideoURI(Uri.parse(source.url), headers)
            }
            view.requestFocus()
            view.start()
            armPrepareTimeout()
        } catch (e: Exception) {
            Diag.important("player", "native uri failed: ${e.javaClass.simpleName}: ${e.message}")
            handleNativeFailure()
        }
    }

    /** Gives a slow box time to open and prepare the stream before retrying. */
    private fun armPrepareTimeout() {
        main.removeCallbacks(prepareTimeout)
        main.postDelayed(prepareTimeout, NATIVE_PREPARE_TIMEOUT_MS)
    }

    private val prepareTimeout = Runnable {
        if (destroyed || inError || mode != MODE_NATIVE) return@Runnable
        Diag.count("player.native.timeout")
        Diag.important("player", "native prepare timeout ${sourceIndex + 1}/${sources.size}")
        handleNativeFailure()
    }

    /**
     * Intercepts the main-frame load of the site's /watch/ page, rewrites
     * every direct MP4 URL in the HTML to a loopback [MediaRelay] URL, and
     * hands the modified page back. The browser then fetches media from the
     * relay (chain-completing TLS upstream) instead of asking its own
     * network stack to validate the download hosts' incomplete chains —
     * which Android Chromium, like MediaPlayer, refuses to do, leaving the
     * player buffering forever. Subresource requests themselves are never
     * intercepted (that broke range playback on old WebViews).
     */
    private fun interceptWatchPage(request: WebResourceRequest): WebResourceResponse? {
        val url = request.url ?: return null
        if (!url.scheme.equals("https", ignoreCase = true)) return null
        val host = url.host?.lowercase() ?: return null
        if (host != "akwam.ss" && host != "www.akwam.ss") return null
        if (!url.path?.lowercase().orEmpty().startsWith("/watch/")) return null
        if (!relay.isRunning) return null
        val target = url.toString()
        val html = runCatching { Http.get(target) }.getOrNull() ?: run {
            Diag.important("player", "watch html fetch failed ${Diag.safeUrl(target)}")
            return null
        }
        val urls = mediaUrlRegex.findAll(html).map { it.value }.toSet()
        if (urls.isEmpty()) return null
        var rewritten = html
        for (source in urls) {
            val loop = relay.urlFor(
                source,
                mapOf(
                    "Referer" to target,
                    "User-Agent" to Http.UA,
                    "Accept" to "*/*"
                )
            )
            rewritten = rewritten.replace(source, loop)
        }
        Diag.count("player.htmlRewrite")
        Diag.log("player", "watch html rewritten urls=${urls.size} ${Diag.safeUrl(target)}")
        return WebResourceResponse(
            "text/html",
            "utf-8",
            200,
            "OK",
            mapOf("Content-Type" to "text/html; charset=utf-8"),
            ByteArrayInputStream(rewritten.toByteArray(Charsets.UTF_8))
        )
    }

    private fun currentLoadStarted() {
        inError = false
        webFullscreen = false
        blockedThisLoad = 0
        filterActive = app.prefs.adFilterEnabled &&
            !app.prefs.adFilterAutoDisabled &&
            filterRules.hasBlocks
        Diag.count("player.load")
    }

    // ------------------------------------------------------------- web client
    private val client = object : WebViewClient() {

        override fun shouldOverrideUrlLoading(
            view: WebView,
            request: WebResourceRequest
        ): Boolean {
            val url = request.url?.toString().orEmpty()
            if (!request.isForMainFrame) return false
            if (NavPolicy.mainFrameAllowed(url)) return false
            Diag.count("popup.block")
            Diag.log("player", "blocked navigation ${NavPolicy.hostOf(url) ?: "?"}")
            if (NavPolicy.shareAllowed(url, request.hasGesture())) {
                Diag.count("popup.external")
                openExternal(url)
            }
            return true
        }

        override fun shouldInterceptRequest(
            view: WebView,
            request: WebResourceRequest
        ): WebResourceResponse? {
            if (destroyed) return null
            if (request.isForMainFrame) return interceptWatchPage(request)
            // Subresource media requests are deliberately NOT intercepted
            // here: serving streams through a WebResourceResponse broke
            // range playback on old WebViews. Instead the watch page HTML
            // itself is rewritten (see interceptWatchPage) so the browser
            // fetches media from the loopback relay like any other URL.
            if (!filterActive) return null
            val host = request.url?.host?.lowercase() ?: return null
            val rule = Filter.match(host, filterRules) ?: return null
            blockedThisLoad++
            Diag.count("filter.block")
            if (app.prefs.lastBlockedHost != host) app.prefs.lastBlockedHost = host
            Diag.log("filter", "blocked $host (rule $rule)")
            return WebResourceResponse(
                "text/plain",
                "utf-8",
                ByteArrayInputStream(ByteArray(0))
            )
        }

        override fun onRenderProcessGone(
            view: WebView,
            detail: RenderProcessGoneDetail
        ): Boolean {
            if (destroyed) return true
            rendererGone = true
            Diag.count("player.rendererGone")
            Diag.important("player", "renderer gone (didCrash=${detail.didCrash()})")
            showError("توقّف محرّك العرض (غالبًا بسبب ضغط الذاكرة).")
            return true
        }

        override fun onPageFinished(view: WebView, url: String) {
            if (destroyed || inError) return
            Diag.count("player.ready")
            Diag.log("player", "ready ${Diag.safeUrl(url)} blocked=$blockedThisLoad")
            if (filterRelaxed && !autoOffPersisted) {
                filterRelaxed = false
                autoOffPersisted = true
                app.prefs.adFilterAutoDisabled = true
                Diag.count("filter.autodisabled")
            }
            injectPlayerCss(view)
            val pageTitle = view.title.orEmpty().lowercase()
            if (pageTitle.contains("just a moment") || pageTitle.contains("attention required")) {
                handleFailure("الموقع يطلب تحقق المتصفح. أعد المحاولة بعد لحظات.")
                return
            }
            hideOverlay()
            view.requestFocus()
            hint.text = "$title   •   INFO: أدوات التحكم   •   MENU: الجودة"
            scheduleHintFade()
            maybeResume()
            startHeartbeat()
        }

        override fun onReceivedError(
            view: WebView,
            request: WebResourceRequest,
            error: WebResourceError
        ) {
            if (destroyed || !request.isForMainFrame) return
            Diag.count("player.error")
            Diag.log("player", "error ${error.description}")
            handleFailure("تعذّر تحميل المشغّل (${error.description}).")
        }

        override fun onReceivedHttpError(
            view: WebView,
            request: WebResourceRequest,
            errorResponse: WebResourceResponse
        ) {
            if (destroyed || !request.isForMainFrame) return
            if (errorResponse.statusCode >= 400) {
                Diag.count("player.httpError")
                handleFailure("رفض الموقع الطلب (${errorResponse.statusCode}).")
            }
        }
    }

    private val chrome = object : WebChromeClient() {
        override fun onCreateWindow(
            view: WebView,
            isDialog: Boolean,
            isUserGesture: Boolean,
            resultMsg: Message
        ): Boolean {
            Diag.count("popup.window")
            return false
        }

        override fun onShowCustomView(view: View, callback: CustomViewCallback) {
            if (customView != null) {
                callback.onCustomViewHidden()
                return
            }
            customView = view
            customCallback = callback
            root.addView(view, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            hint.visibility = View.GONE
            Theme.hideSystemUi(this@PlayerActivity)
        }

        override fun onHideCustomView() = hideCustomView()
    }

    private fun hideCustomView() {
        val view = customView ?: return
        customView = null
        root.removeView(view)
        val callback = customCallback
        customCallback = null
        callback?.onCustomViewHidden()
        Theme.hideSystemUi(this)
    }

    private fun injectPlayerCss(view: WebView) {
        val css = CSS.replace("'", "\\'").replace("\n", "")
        view.evaluateJavascript(
            "(function(){try{if(!document.getElementById('akwam-tv-style')){" +
                "var s=document.createElement('style');s.id='akwam-tv-style';" +
                "s.textContent='$css';document.head.appendChild(s);" +
                "var v=document.querySelector('video');if(v){v.setAttribute('playsinline','');" +
                "v.controls=true;try{v.play();}catch(e){}" +
                "if(v.readyState<2){v.addEventListener('canplay',function(){" +
                "try{v.play();}catch(e){}},{once:true});}}" +
                "document.documentElement.style.background='#000';}" +
                "}catch(e){}})()",
            null
        )
        // The site's layout settles a moment after load (Plyr wraps the video,
        // ads reserve space); pin the video to the viewport again afterwards.
        applyWebFullscreen(view)
        view.postDelayed(
            { if (!destroyed) runCatching { applyWebFullscreen(view) } },
            1_200
        )
    }

    private fun applyWebFullscreen(view: WebView) {
        view.evaluateJavascript(jsFullscreen(1)) { raw ->
            if (!destroyed) webFullscreen = raw?.trim()?.trim('"') == "on"
        }
    }

    private fun exitWebFullscreen() {
        webFullscreen = false
        web?.evaluateJavascript(jsFullscreen(0), null)
    }

    // --------------------------------------------------------------- failures
    private fun handleFailure(message: String) {
        if (destroyed) return
        if (filterActive && blockedThisLoad > 0) {
            filterActive = false
            filterRelaxed = true
            Diag.count("filter.relaxed")
            toast("قد تكون التصفية سبّبت المشكلة، أُعيدت المحاولة بدونها")
            loadWeb()
            return
        }
        if (filterRelaxed) {
            filterRelaxed = false
            Diag.count("filter.innocent")
        }
        showError(message)
    }

    private fun handleNativeFailure() {
        if (destroyed) return
        main.removeCallbacks(prepareTimeout)
        // 1) Try the other quality/source on the same watch page (720p → 480p).
        if (sourceIndex + 1 < sources.size) {
            sourceIndex++
            Diag.count("player.native.nextSource")
            Diag.log("player", "native next source ${sources[sourceIndex].quality}")
            playSourceInternal(video ?: ensureNative(), sources[sourceIndex], watchUrl ?: pageUrl)
            return
        }
        // 2) Try another watch server/quality, refetching its sources.
        if (options.size > 1 && triedServers + 1 < options.size) {
            triedServers++
            optionIndex = (optionIndex + 1) % options.size
            Diag.count("player.native.nextServer")
            Diag.log("player", "native next server ${Diag.safeUrl(options[optionIndex].url)}")
            sources = emptyList()
            sourceIndex = 0
            loadNative(options[optionIndex].url)
            return
        }
        // 3) Fall back to the site's own player once, then show an error.
        if (!triedNativeFallback) {
            triedNativeFallback = true
            Diag.count("player.native.fallback")
            switchToWeb("تعذّر التشغيل المدمج، جرّب مشغّل الموقع")
            return
        }
        showError("تعذّر تشغيل هذا المصدر المباشر. جرّب جودة أخرى.")
    }

    private fun retry() {
        if (destroyed) return
        if (rendererGone) {
            restartPlayer()
            return
        }
        stopHeartbeat()
        resumeSettled = false
        resumeTries = 0
        triedNativeFallback = false
        filterRules = Filter.build(
            app.prefs.filterUserBlock,
            app.prefs.filterUserAllow,
            FilterConfig.read(this)
        )
        resolve()
    }

    private fun restartPlayer() {
        val position = if (lastPosMs > startMs) lastPosMs else startMs
        val again = Intent(intent).putExtra(EXTRA_START_MS, position)
        finish()
        startActivity(again)
    }

    // ---------------------------------------------------------------- quality
    private fun buildQualityPanel(): FrameLayout {
        val frame = FrameLayout(this).apply {
            setBackgroundColor(0xE6070709.toInt())
            visibility = View.GONE
            isClickable = true
            isFocusable = false
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(
                Theme.dp(this@PlayerActivity, 40), Theme.dp(this@PlayerActivity, 26),
                Theme.dp(this@PlayerActivity, 40), Theme.dp(this@PlayerActivity, 26)
            )
            background = Theme.outline(
                Theme.SURFACE,
                18f,
                1f,
                Theme.STROKE,
                this@PlayerActivity
            )
        }
        qualityTitle = Ui.text(this, "الجودة والسيرفر", Theme.H2, Theme.TEXT, maxLines = 1).apply {
            typeface = Theme.medium
        }
        box.addView(qualityTitle)
        qualityList = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        box.addView(
            qualityList,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = Theme.dp(this@PlayerActivity, 14) }
        )
        frame.addView(
            box,
            FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER)
        )
        return frame
    }

    private fun showQualityPanel() {
        if (destroyed) return
        qualityList.removeAllViews()
        when {
            sources.isNotEmpty() -> {
                qualityTitle.text = "الجودة"
                sources.forEachIndexed { index, source ->
                    val label = buildString {
                        append(source.quality)
                        if (index == sourceIndex) append("  ✓")
                    }
                    val button = qualityButton(label) {
                        sourceIndex = index
                        startMs = if (lastPosMs > 0) lastPosMs else startMs
                        playSource(source)
                        hideQualityPanel()
                    }
                    qualityList.addView(button)
                }
            }
            options.isNotEmpty() -> {
                qualityTitle.text = "السيرفر"
                options.forEachIndexed { index, option ->
                    val label = buildString {
                        append(option.quality)
                        option.size?.let { append("  ·  ").append(it) }
                        if (option.url.trimEnd('/').equals(watchUrl?.trimEnd('/'), true)) append("  ✓")
                    }
                    val button = qualityButton(label) {
                        optionIndex = index
                        watchUrl = option.url
                        preferredQuality = option.quality
                        startMs = if (lastPosMs > 0) lastPosMs else startMs
                        triedServers = 0
                        triedNativeFallback = false
                        hideQualityPanel()
                        if (mode == MODE_NATIVE) loadNative(option.url) else loadWeb()
                    }
                    qualityList.addView(button)
                }
            }
            else -> {
                qualityTitle.text = "لا توجد خيارات إضافية"
            }
        }
        qualityShown = true
        qualityPanel.visibility = View.VISIBLE
        hideControls()
        val first = qualityList.getChildAt(0)
        first?.post { if (first.isShown) first.requestFocus() else qualityPanel.requestFocus() }
    }

    private fun hideQualityPanel() {
        qualityShown = false
        qualityPanel.visibility = View.GONE
        if (mode == MODE_NATIVE) video?.requestFocus() else web?.requestFocus()
    }

    private fun qualityButton(label: String, action: () -> Unit): TextView {
        val button = Ui.actionButton(this, label, accent = false)
        button.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = Theme.dp(this@PlayerActivity, 8) }
        button.setOnClickListener { action() }
        return button
    }

    // ------------------------------------------------------------------ input
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                KeyEvent.KEYCODE_MEDIA_PLAY,
                KeyEvent.KEYCODE_MEDIA_PAUSE,
                KeyEvent.KEYCODE_HEADSETHOOK -> {
                    togglePlay()
                    if (!controlsShown) showControls(takeFocus = false) else updatePlayLabel()
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                    seekBy(SEEK_STEP_SECONDS)
                    if (!controlsShown) showControls(takeFocus = false)
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_REWIND -> {
                    seekBy(-SEEK_STEP_SECONDS)
                    if (!controlsShown) showControls(takeFocus = false)
                    return true
                }
                KeyEvent.KEYCODE_MENU -> {
                    showQualityPanel()
                    return true
                }
                KeyEvent.KEYCODE_INFO -> {
                    toggleControls()
                    return true
                }
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (!controlsShown && !qualityShown) {
                        seekBy(if (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) -SEEK_STEP_SECONDS else SEEK_STEP_SECONDS)
                        return true
                    }
                }
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (!controlsShown && !qualityShown) {
                        showControls(takeFocus = true)
                        return true
                    }
                }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                    if (!controlsShown && !qualityShown && mode == MODE_NATIVE) {
                        togglePlay()
                        return true
                    }
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        when {
            customView != null -> hideCustomView()
            qualityShown -> hideQualityPanel()
            controlsShown -> hideControls()
            webFullscreen && mode == MODE_WEB -> exitWebFullscreen()
            else -> {
                persistProgress()
                pausePlayback()
                finish()
            }
        }
    }

    private fun togglePlay() {
        if (mode == MODE_NATIVE) {
            val view = video ?: return
            if (view.isPlaying) {
                view.pause()
                playbackState = "paused"
            } else {
                view.start()
                playbackState = "playing"
            }
            updatePlayLabel()
            syncState()
            return
        }
        web?.evaluateJavascript(JS_PLAY_PAUSE) { raw ->
            if (destroyed) return@evaluateJavascript
            val state = raw?.trim()?.trim('"')
            if (state == "playing" || state == "paused") {
                playbackState = state
                updatePlayLabel()
            }
        }
    }

    private fun seekBy(seconds: Int) {
        if (mode == MODE_NATIVE) {
            val view = video ?: return
            val duration = view.duration
            if (duration <= 0) return
            val target = (view.currentPosition + seconds * 1000).coerceIn(0, duration - 1)
            view.seekTo(target)
            syncState()
            return
        }
        web?.evaluateJavascript(
            "(function(){var d=$seconds;try{var vs=document.querySelectorAll('video');" +
                "for(var i=0;i<vs.length;i++){var v=vs[i];if(v&&v.duration>0){" +
                "v.currentTime=Math.max(0,Math.min(v.duration-1,v.currentTime+d));return;}}}" +
                "catch(e){}})()",
            null
        )
    }

    private fun pausePlayback() {
        if (mode == MODE_NATIVE) {
            runCatching { video?.pause() }
            return
        }
        web?.evaluateJavascript(JS_PAUSE, null)
    }

    private fun toggleFullscreen() {
        if (customView != null) {
            hideCustomView()
            return
        }
        if (mode == MODE_NATIVE) {
            toast("المشغّل المدمج يعرض الفيديو بملء الشاشة دائمًا")
            return
        }
        // The page is already pinned to the viewport on load; the button is
        // idempotent so a stray press can never shrink the video. BACK leaves
        // the pinned view and returns to the page.
        web?.evaluateJavascript(jsFullscreen(1)) { raw ->
            if (destroyed) return@evaluateJavascript
            val state = raw?.trim()?.trim('"')
            when (state) {
                "on" -> {
                    webFullscreen = true
                    toast("ملء الشاشة (BACK للخروج)")
                }
                else -> toast("لم نجد الفيديو على الصفحة")
            }
        }
    }

    private fun openExternal(url: String) {
        if (!url.startsWith("https://") && !url.startsWith("http://")) return
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: ActivityNotFoundException) {
            toast("لا يوجد متصفح على هذا الجهاز")
        }
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    // -------------------------------------------------------------------- ui
    private fun buildHint(): TextView = TextView(this).apply {
        text = title
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setTextColor(Theme.TEXT)
        typeface = Theme.medium
        includeFontPadding = false
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        setPadding(
            Theme.dp(this@PlayerActivity, 32), Theme.dp(this@PlayerActivity, 20),
            Theme.dp(this@PlayerActivity, 32), Theme.dp(this@PlayerActivity, 20)
        )
        background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(0xCC000000.toInt(), 0x00000000)
        )
        visibility = View.VISIBLE
    }

    private fun scheduleHintFade() {
        hint.removeCallbacks(fadeHint)
        hint.alpha = 1f
        hint.visibility = View.VISIBLE
        hint.postDelayed(fadeHint, 5000)
    }

    private val fadeHint = Runnable {
        hint.animate().alpha(0f).setDuration(400).withEndAction {
            if (!inError) hint.visibility = View.GONE
        }.start()
    }

    private fun buildControls(): LinearLayout {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            gravity = Gravity.CENTER_HORIZONTAL
            visibility = View.GONE
            setPadding(
                Theme.dp(this@PlayerActivity, 40), Theme.dp(this@PlayerActivity, 18),
                Theme.dp(this@PlayerActivity, 40), Theme.dp(this@PlayerActivity, 26)
            )
            background = GradientDrawable(
                GradientDrawable.Orientation.BOTTOM_TOP,
                intArrayOf(0xF2070709.toInt(), 0x00000000)
            )
        }

        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progressTintList = ColorStateList.valueOf(Theme.ACCENT)
            progressBackgroundTintList = ColorStateList.valueOf(0x44FFFFFF)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                Theme.dp(this@PlayerActivity, 4)
            )
        }
        bar.addView(progress)

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, Theme.dp(this@PlayerActivity, 14), 0, 0)
        }

        fun add(view: TextView, endMargin: Int = 10) {
            row.addView(
                view,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = Theme.dp(this@PlayerActivity, endMargin) }
            )
        }

        playPause = Ui.actionButton(this, "تشغيل", accent = true)
        playPause.setOnClickListener {
            togglePlay()
            main.postDelayed({ if (!destroyed) syncState() }, 350)
        }
        add(playPause, 14)

        val back10 = Ui.actionButton(this, "−10 ث", accent = false)
        back10.setOnClickListener { seekBy(-SEEK_STEP_SECONDS) }
        add(back10)

        val forward10 = Ui.actionButton(this, "+10 ث", accent = false)
        forward10.setOnClickListener { seekBy(SEEK_STEP_SECONDS) }
        add(forward10, 22)

        positionLabel = Ui.text(this, "0:00 / 0:00", Theme.SMALL, Theme.TEXT_DIM, maxLines = 1).apply {
            typeface = Theme.medium
            gravity = Gravity.CENTER_VERTICAL
        }
        add(positionLabel, 22)

        val quality = Ui.actionButton(this, "الجودة", accent = false)
        quality.setOnClickListener { showQualityPanel() }
        add(quality)

        val fullscreen = Ui.actionButton(this, "ملء الشاشة", accent = false)
        fullscreen.setOnClickListener { toggleFullscreen() }
        add(fullscreen)

        val exit = Ui.actionButton(this, "خروج", accent = false)
        exit.setOnClickListener {
            persistProgress()
            pausePlayback()
            finish()
        }
        add(exit, 0)

        bar.addView(
            row,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
        bar.isFocusable = false
        return bar
    }

    private fun showControls(takeFocus: Boolean = true) {
        if (destroyed) return
        controlsShown = true
        controls.visibility = View.VISIBLE
        hint.visibility = View.GONE
        updatePlayLabel()
        syncState()
        main.removeCallbacks(pollControls)
        main.post(pollControls)
        main.removeCallbacks(autoHideControls)
        if (takeFocus) playPause.requestFocus() else main.postDelayed(autoHideControls, 4000)
    }

    private fun hideControls() {
        if (!controlsShown) return
        controlsShown = false
        controls.visibility = View.GONE
        main.removeCallbacks(pollControls)
        main.removeCallbacks(autoHideControls)
        if (!destroyed && customView == null) {
            if (mode == MODE_NATIVE) video?.requestFocus() else web?.requestFocus()
        }
    }

    private fun toggleControls() {
        if (controlsShown) hideControls() else showControls(takeFocus = true)
    }

    private fun updatePlayLabel() {
        playPause.text = if (playbackState == "playing") "إيقاف" else "تشغيل"
    }

    private val autoHideControls = Runnable {
        if (controlsShown && !playPause.hasFocus() && !controls.hasFocus()) hideControls()
    }

    private fun syncState() {
        if (destroyed || inError) return
        if (mode == MODE_NATIVE) {
            val view = video ?: return
            val dur = view.duration
            val pos = view.currentPosition
            playbackState = if (view.isPlaying) "playing" else "paused"
            updatePlayLabel()
            positionLabel.text = if (dur > 0) {
                "${Playback.clock(pos.toLong())} / ${Playback.clock(dur.toLong())}"
            } else "—"
            progress.progress = if (dur > 0) ((pos.toDouble() / dur) * 1000).toInt().coerceIn(0, 1000) else 0
            if (dur > 0) {
                lastPosMs = pos.toLong()
                lastDurMs = dur.toLong()
                maybePersist()
            }
            return
        }
        web?.evaluateJavascript(JS_STATE) { raw: String? ->
            if (destroyed) return@evaluateJavascript
            val value = raw?.trim()?.trim('"') ?: return@evaluateJavascript
            val parts = value.split('|')
            if (parts.size < 3) return@evaluateJavascript
            val pos = parts[0].toDoubleOrNull() ?: 0.0
            val dur = parts[1].toDoubleOrNull() ?: 0.0
            val state = parts[2]
            playbackState = state
            updatePlayLabel()
            positionLabel.text = if (dur > 0) {
                "${Playback.clock((pos * 1000).toLong())} / ${Playback.clock((dur * 1000).toLong())}"
            } else if (state == "none") "لا يوجد مشغّل" else "—"
            progress.progress = if (dur > 0) {
                ((pos / dur) * 1000).toInt().coerceIn(0, 1000)
            } else 0
            if (dur > 0) {
                lastPosMs = (pos * 1000).toLong()
                lastDurMs = (dur * 1000).toLong()
                maybePersist()
            }
        }
    }

    private fun maybePersist() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastPersistAt >= PERSIST_INTERVAL_MS) {
            lastPersistAt = now
            persistProgress()
        }
    }

    private fun persistProgress() {
        val pos = lastPosMs
        val dur = lastDurMs
        if (pos < 0L || dur <= 0L) return
        runCatching { app.store.updatePosition(pageUrl, pos, dur) }
    }

    private fun maybeResume() {
        if (mode == MODE_NATIVE || destroyed || resumeSettled) return
        if (startMs < Playback.MIN_RESUME_MS) {
            resumeSettled = true
            return
        }
        resumeTries++
        web?.evaluateJavascript(jsSeekTo(startMs)) { raw: String? ->
            if (destroyed) return@evaluateJavascript
            if (raw?.contains("true") == true) {
                resumeSettled = true
                toast("متابعة من ${Playback.clock(startMs)}")
                scheduleHintFade()
            } else if (resumeTries < 4) {
                main.postDelayed({ maybeResume() }, 2_500)
            } else {
                resumeSettled = true
            }
        }
    }

    private fun startHeartbeat() {
        if (heartbeatStarted || destroyed) return
        heartbeatStarted = true
        main.postDelayed(heartbeat, 2_000)
    }

    private fun stopHeartbeat() {
        heartbeatStarted = false
        main.removeCallbacks(heartbeat)
    }

    private val heartbeat = object : Runnable {
        override fun run() {
            if (destroyed) return
            syncState()
            main.postDelayed(this, 2_000)
        }
    }

    private val pollControls = object : Runnable {
        override fun run() {
            if (destroyed || !controlsShown) return
            syncState()
            main.postDelayed(this, 1000)
        }
    }

    private fun buildOverlay(): FrameLayout {
        val frame = FrameLayout(this).apply {
            visibility = View.GONE
            setBackgroundColor(0xE6070709.toInt())
            isClickable = true
            isFocusable = false
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }

        loadingBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        val spinner = ProgressBar(this).apply {
            indeterminateTintList = ColorStateList.valueOf(Theme.ACCENT)
        }
        loadingBox.addView(
            spinner,
            LinearLayout.LayoutParams(Theme.dp(this, 46), Theme.dp(this, 46))
                .apply { gravity = Gravity.CENTER_HORIZONTAL }
        )
        loadingText = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            setTextColor(Theme.TEXT_DIM)
            typeface = Theme.regular
            includeFontPadding = false
            gravity = Gravity.CENTER
        }
        loadingBox.addView(
            loadingText,
            LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)
                .apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    topMargin = Theme.dp(this@PlayerActivity, 20)
                }
        )
        frame.addView(
            loadingBox,
            FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER)
        )

        errorBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            visibility = View.GONE
        }
        errorText = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            setTextColor(Theme.TEXT)
            typeface = Theme.regular
            includeFontPadding = false
            gravity = Gravity.CENTER
            maxLines = 5
        }
        errorBox.addView(
            errorText,
            LinearLayout.LayoutParams(Theme.dp(this@PlayerActivity, 620), WRAP_CONTENT)
                .apply { gravity = Gravity.CENTER_HORIZONTAL }
        )

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            gravity = Gravity.CENTER
        }
        errorRetry = Ui.actionButton(this, "إعادة المحاولة")
        errorRetry.setOnClickListener { retry() }
        errorQuality = Ui.actionButton(this, "الجودة", accent = false)
        errorQuality.setOnClickListener { showQualityPanel() }
        actions.addView(
            errorRetry,
            LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)
                .apply { marginEnd = Theme.dp(this@PlayerActivity, 12) }
        )
        actions.addView(
            errorQuality,
            LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)
                .apply { marginEnd = Theme.dp(this@PlayerActivity, 12) }
        )
        errorBox.addView(
            actions,
            LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)
                .apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    topMargin = Theme.dp(this@PlayerActivity, 24)
                }
        )
        frame.addView(
            errorBox,
            FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER)
        )
        return frame
    }

    private fun showLoading(message: String) {
        if (destroyed) return
        inError = false
        overlay.visibility = View.VISIBLE
        loadingBox.visibility = View.VISIBLE
        errorBox.visibility = View.GONE
        loadingText.text = message
        hint.visibility = View.VISIBLE
        hint.alpha = 1f
    }

    private fun hideOverlay() {
        overlay.visibility = View.GONE
        loadingBox.visibility = View.GONE
        errorBox.visibility = View.GONE
    }

    private fun showError(message: String) {
        if (destroyed) return
        inError = true
        overlay.visibility = View.VISIBLE
        loadingBox.visibility = View.GONE
        errorBox.visibility = View.VISIBLE
        errorText.text = message
        hint.visibility = View.GONE
        if (sources.isNotEmpty() || options.isNotEmpty()) errorQuality.visibility = View.VISIBLE
        errorRetry.post {
            if (!destroyed && errorBox.isShown) errorRetry.requestFocus()
        }
    }
}
