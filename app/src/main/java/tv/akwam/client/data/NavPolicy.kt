package tv.akwam.client.data

/**
 * Navigation policy for the player WebView.
 *
 * The watch page carries ad scripts (aarems.org, llvpn.com, tab-under popups).
 * WebView reports their `location.href` / `window.open` as a normal main-frame
 * navigation, so the old client would forward every ad to the system browser.
 * This policy keeps the main frame on akwam.ss and its own media hosts and
 * cancels everything else. Only a deliberate user gesture on a share link may
 * leave the app.
 */
object NavPolicy {

    private const val MAX_URL = 8192

    private val SHARE_HOSTS = listOf(
        "youtube.com", "youtu.be", "facebook.com", "fb.watch",
        "instagram.com", "twitter.com", "x.com", "t.me",
        "telegram.me", "wa.me", "whatsapp.com"
    )

    fun mainFrameAllowed(url: String): Boolean {
        val t = url.trim()
        if (t == "about:blank" || t.startsWith("about:")) return true
        if (t.length > MAX_URL) return false
        val host = hostOf(t) ?: return false
        return Http.isTrustedHost(host)
    }

    /** True only for a user-gesture navigation to a known share host. */
    fun shareAllowed(url: String, hasGesture: Boolean): Boolean {
        if (!hasGesture) return false
        val host = hostOf(url) ?: return false
        return SHARE_HOSTS.any { Filter.matches(host, it) }
    }

    fun hostOf(url: String): String? = try {
        java.net.URL(url).host?.lowercase()
    } catch (e: Exception) {
        null
    }
}
