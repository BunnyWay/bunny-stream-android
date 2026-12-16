package net.bunny.android.demo.settings

import android.content.SharedPreferences
import net.bunny.android.demo.BuildConfig
import net.bunny.api.CmcdConfig

class LocalPrefs(private val prefs: SharedPreferences) {

    companion object {
        private const val ACCESS_KEY = "accessKey"
        private const val LIBRARY_ID = "libraryId"
        private const val TOKEN_AUTH_KEY = "tokenAuthKey"
        private const val VAST_TAG_OVERRIDE = "vastTagOverride"
        private const val CMCD_EVENT_MODE = "cmcdEventMode"
        private const val CMCD_EVENT_ENDPOINT = "cmcdEventEndpoint"

        // Sourced from BuildConfig: dev convenience values in debug/staging,
        // empty in release so no API key is shipped. Set them in local.properties
        // (bunny.demo.accessKey / bunny.demo.libraryId / bunny.demo.tokenAuthKey)
        // or via env vars.
        val DEFAULT_LIBRARY_ID: Long = BuildConfig.DEMO_LIBRARY_ID
        val DEFAULT_ACCESS_KEY: String = BuildConfig.DEMO_ACCESS_KEY
        val DEFAULT_TOKEN_AUTH_KEY: String = BuildConfig.DEMO_TOKEN_AUTH_KEY
    }

    var accessKey: String
        set(value) {
            prefs.edit().putString(ACCESS_KEY, value).apply()
        }
        get() = prefs.getString(ACCESS_KEY, DEFAULT_ACCESS_KEY) ?: DEFAULT_ACCESS_KEY

    var libraryId: Long
        set(value) {
            prefs.edit().putLong(LIBRARY_ID, value).apply()
        }
        get() = prefs.getLong(LIBRARY_ID, DEFAULT_LIBRARY_ID)

    /**
     * Library "Token authentication key" used by the demo to sign playback tokens when token auth
     * is enabled. Debug convenience only — blank means token auth is off / no token is sent.
     */
    var tokenAuthKey: String
        set(value) {
            prefs.edit().putString(TOKEN_AUTH_KEY, value).apply()
        }
        get() = prefs.getString(TOKEN_AUTH_KEY, DEFAULT_TOKEN_AUTH_KEY) ?: DEFAULT_TOKEN_AUTH_KEY

    /**
     * Ad tag the demo's video player uses instead of the library's dashboard setting, for trying
     * VAST / VMAP tags without touching the library. Blank means "use the dashboard's tag".
     */
    var vastTagOverride: String
        set(value) {
            prefs.edit().putString(VAST_TAG_OVERRIDE, value).apply()
        }
        get() = prefs.getString(VAST_TAG_OVERRIDE, "").orEmpty()

    /** Sends CMCD v2 event-mode beacons, so QA can check them without a custom build. */
    var cmcdEventMode: Boolean
        set(value) {
            prefs.edit().putBoolean(CMCD_EVENT_MODE, value).apply()
        }
        get() = prefs.getBoolean(CMCD_EVENT_MODE, false)

    /** Collector the beacons go to, e.g. a staging one. Blank means Bunny's production collector. */
    var cmcdEventEndpoint: String
        set(value) {
            prefs.edit().putString(CMCD_EVENT_ENDPOINT, value).apply()
        }
        get() = prefs.getString(CMCD_EVENT_ENDPOINT, "").orEmpty()

    /** The SDK's CMCD settings for the values above. */
    fun cmcdConfig(): CmcdConfig = CmcdConfig(
        eventMode = cmcdEventMode,
        eventEndpoint = cmcdEventEndpoint.ifBlank { CmcdConfig.DEFAULT_EVENT_ENDPOINT },
    )
}
