package dev.roxy.kryptonplayer.core.model

/**
 * App-wide switches for features that are kept in the code but not shown yet.
 */
object FeatureFlags {
    /**
     * Telegram Cloud needs a linking bot and a backend server (ARCH_API_URL) that
     * Villan Player does not run yet, so its entry points are hidden. Set to true
     * once an own bot and backend exist.
     */
    const val TELEGRAM_CLOUD_ENABLED: Boolean = false

    /**
     * Explore and the movie/show info it uses (TMDB) need an API key or a backend
     * that Villan Player does not have yet, so the Explore tab and the X-Ray cast
     * tool are hidden. Set to true once a TMDB key or backend is set up.
     */
    const val EXPLORE_ENABLED: Boolean = false
}
