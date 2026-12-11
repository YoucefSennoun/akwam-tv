package tv.akwam.client

import android.app.Application
import android.content.ComponentCallbacks2
import android.util.Log
import android.webkit.CookieManager
import tv.akwam.client.data.ChainTls
import tv.akwam.client.data.Diag
import tv.akwam.client.data.Filter
import tv.akwam.client.data.Http
import tv.akwam.client.data.Prefs
import tv.akwam.client.data.Repo
import tv.akwam.client.data.Store
import tv.akwam.client.ui.ImageLoader
import tv.akwam.client.ui.Theme

/**
 * Process-wide singletons. The app owns exactly one HTTP cache, one SQLite
 * helper and one image loader, which is what keeps the memory footprint low
 * enough for a 1 GB Android TV box.
 */
class App : Application() {

    lateinit var prefs: Prefs
        private set
    lateinit var store: Store
        private set
    lateinit var repo: Repo
        private set
    lateinit var images: ImageLoader
        private set

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        // The site's WebView player cannot play the download hosts' streams on
        // Android 10 devices (incomplete TLS chains), so the native engine is
        // the default. Force it once for installs that still stored the old
        // WebView choice; a later manual change in Settings is preserved.
        if (prefs.engineRev < Prefs.ENGINE_REV) {
            prefs.playerMode = Prefs.MODE_NATIVE
            prefs.engineRev = Prefs.ENGINE_REV
        }
        store = Store(this)
        repo = Repo(store)
        images = ImageLoader(this)
        Theme.animationsEnabled = !prefs.reducedMotion
        images.quality = prefs.imageQuality
        Diag.setVerbose(prefs.verboseLogging)
        Diag.sink = { line -> Log.d("AkwamTV", line) }
        ChainTls.logger = { line ->
            // Failures are always recorded; successes only under verbose
            // logging, so the bounded diag ring is not flooded by every
            // successful handshake.
            if (line.contains("fail") || line.contains("does not")) {
                Diag.important("tls", line)
            } else {
                Diag.log("tls", line)
            }
        }

        // Share the WebView cookie jar with the small HTTP client. Cloudflare
        // puts its clearance cookie there after the player page loads; without
        // this the native list pages would be challenged after playback.
        runCatching {
            CookieManager.getInstance().setAcceptCookie(true)
            Http.cookieProvider = { url ->
                CookieManager.getInstance().getCookie(url)
            }
        }

        if (prefs.filterRev != Filter.REVISION) {
            if (prefs.adFilterAutoDisabled) {
                prefs.adFilterAutoDisabled = false
                Diag.count("filter.revived")
            }
            prefs.filterRev = Filter.REVISION
        }
        Diag.important("app", "started")
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        Diag.count("mem.trim")
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            val full = level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE
            images.trimMemory(full)
            repo.trim(full)
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        Diag.count("mem.low")
        images.trimMemory(true)
        repo.trim(true)
    }
}
