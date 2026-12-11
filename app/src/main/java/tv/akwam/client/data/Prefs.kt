package tv.akwam.client.data

import android.content.Context

/** User preferences (framework SharedPreferences; no extra dependency). */
class Prefs(context: Context) {

    private val sp = context.applicationContext.getSharedPreferences("akwam_prefs", Context.MODE_PRIVATE)

    var adFilterEnabled: Boolean
        get() = sp.getBoolean(KEY_AD_FILTER, true)
        set(value) = sp.edit().putBoolean(KEY_AD_FILTER, value).apply()

    var adFilterAutoDisabled: Boolean
        get() = sp.getBoolean(KEY_AD_FILTER_AUTO_OFF, false)
        set(value) = sp.edit().putBoolean(KEY_AD_FILTER_AUTO_OFF, value).apply()

    var filterRev: Int
        get() = sp.getInt(KEY_FILTER_REV, 0)
        set(value) = sp.edit().putInt(KEY_FILTER_REV, value).apply()

    var filterUserBlock: String
        get() = sp.getString(KEY_FILTER_BLOCK, "").orEmpty()
        set(value) = sp.edit().putString(KEY_FILTER_BLOCK, value).apply()

    var filterUserAllow: String
        get() = sp.getString(KEY_FILTER_ALLOW, "").orEmpty()
        set(value) = sp.edit().putString(KEY_FILTER_ALLOW, value).apply()

    var lastBlockedHost: String
        get() = sp.getString(KEY_LAST_BLOCKED, "").orEmpty()
        set(value) = sp.edit().putString(KEY_LAST_BLOCKED, value).apply()

    var verboseLogging: Boolean
        get() = sp.getBoolean(KEY_VERBOSE_LOG, false)
        set(value) = sp.edit().putBoolean(KEY_VERBOSE_LOG, value).apply()

    var reducedMotion: Boolean
        get() = sp.getBoolean(KEY_REDUCED_MOTION, false)
        set(value) = sp.edit().putBoolean(KEY_REDUCED_MOTION, value).apply()

    /** 0 = small thumbnails (fast on 1 GB RAM), 1 = sharper. */
    var imageQuality: Int
        get() = sp.getInt(KEY_IMAGE_QUALITY, 0)
        set(value) = sp.edit().putInt(KEY_IMAGE_QUALITY, value.coerceIn(0, 1)).apply()

    /**
     * Playback engine. The native engine is the default: it is the only path
     * that works on Android 10 boxes whose media/WebView stacks reject the
     * download hosts' incomplete TLS chains, because it feeds the player from
     * the loopback relay. The site's own player remains available as an
     * option in Settings.
     */
    var playerMode: Int
        get() = sp.getInt(KEY_PLAYER_MODE, MODE_NATIVE)
        set(value) = sp.edit().putInt(KEY_PLAYER_MODE, value.coerceIn(0, 1)).apply()

    /**
     * One-shot migration marker. Installations that stored the old WebView
     * default are switched to the native engine once on upgrade; a later
     * manual choice is respected because this rev never changes again.
     */
    var engineRev: Int
        get() = sp.getInt(KEY_ENGINE_REV, 0)
        set(value) = sp.edit().putInt(KEY_ENGINE_REV, value).apply()

    /** "720p" / "480p" / "auto" — passed to the player's quality picker. */
    var preferredQuality: String
        get() = sp.getString(KEY_QUALITY, "auto").orEmpty()
        set(value) = sp.edit().putString(KEY_QUALITY, value).apply()

    var lastSearch: String
        get() = sp.getString(KEY_LAST_SEARCH, "").orEmpty()
        set(value) = sp.edit().putString(KEY_LAST_SEARCH, value).apply()

    companion object {
        const val MODE_WEB = 0
        const val MODE_NATIVE = 1

        /** Bump only when the engine default must be re-applied to everyone. */
        const val ENGINE_REV = 1

        private const val KEY_ENGINE_REV = "engine_rev"
        private const val KEY_AD_FILTER = "ad_filter"
        private const val KEY_AD_FILTER_AUTO_OFF = "ad_filter_auto_off"
        private const val KEY_FILTER_REV = "filter_rev"
        private const val KEY_FILTER_BLOCK = "filter_block"
        private const val KEY_FILTER_ALLOW = "filter_allow"
        private const val KEY_LAST_BLOCKED = "last_blocked_host"
        private const val KEY_VERBOSE_LOG = "verbose_log"
        private const val KEY_REDUCED_MOTION = "reduced_motion"
        private const val KEY_IMAGE_QUALITY = "image_quality"
        private const val KEY_PLAYER_MODE = "player_mode"
        private const val KEY_QUALITY = "preferred_quality"
        private const val KEY_LAST_SEARCH = "last_search"
    }
}
