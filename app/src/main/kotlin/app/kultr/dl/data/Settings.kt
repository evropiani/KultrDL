package app.kultr.dl.data

import android.content.Context
import androidx.core.content.edit
import app.kultr.dl.core.model.Source
import app.kultr.dl.core.util.LenientJson
import app.kultr.dl.engine.DownloadPreset
import app.kultr.dl.engine.YouTubeProfile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable

@Serializable
enum class ThemeMode(val label: String) { SYSTEM("System"), DARK("Dark"), LIGHT("Light") }

@Serializable
enum class StreamQuality(val label: String) { HIGH("Best"), SAVER("Data saver") }

@Serializable
enum class ReleaseAlerts(val label: String) { OFF("Off"), WEEKLY("Weekly summary"), AS_THEY_COME("As they come out") }

@Serializable
data class Settings(
    val theme: ThemeMode = ThemeMode.SYSTEM,
    /** Kultr's look: one orange, and the artwork kept to itself. Either can be switched back on. */
    val accentFromArtwork: Boolean = false,
    val accent: String = "#ff7a3d",
    val reduceMotion: Boolean = false,
    val backdropArtwork: Boolean = false,
    val searchSource: Source = Source.YOUTUBE_MUSIC,
    val country: String = "",
    val spotifyClientId: String = "",
    val spotifyClientSecret: String = "",
    val download: DownloadPreset = DownloadPreset(),
    val askEachTime: Boolean = false,
    /** Where downloads go; null is this phone. */
    val destination: Destination? = null,
    val saveToMusic: Boolean = true,
    val wifiOnly: Boolean = false,
    val embedArtwork: Boolean = true,
    val streamQuality: StreamQuality = StreamQuality.HIGH,
    /** Karousel: when the queue runs out, similar music keeps playing (the shuffle button's third state). */
    val karousel: Boolean = false,
    val youtubeProfile: YouTubeProfile = YouTubeProfile.VISIONOS,
    val autoUpdateEngine: Boolean = true,
    val lastEngineCheck: Long = 0,
    // Recommendations
    val suggestions: Boolean = true,
    /** 0 = mostly what you know, 1 = mostly new to you. */
    val discoverLevel: Float = 0.5f,
    val excludedGenres: List<String> = emptyList(),
    val releaseAlerts: ReleaseAlerts = ReleaseAlerts.AS_THEY_COME,
    /** How recent a release must be to count as new. */
    val releaseWindowDays: Int = 30,
    val usePhoneMusic: Boolean = false,
    val useDeezer: Boolean = true,
    val useYouTubeRadio: Boolean = true,
    val lastFmUser: String = "",
    val lastFmApiKey: String = "",
    val listenBrainzUser: String = "",
    val suggestionsOnWifiOnly: Boolean = false,
    val suggestionsWhileCharging: Boolean = false,
)

/**
 * Settings in one JSON document, so they back up and restore as a whole.
 * The Spotify secret and the Last.fm key are kept beside it, sealed by
 * [SecretBox].
 */
class SettingsRepository(context: Context) {
    private val prefs = context.getSharedPreferences("kultrdl.settings", Context.MODE_PRIVATE)

    /** What is sealed in the preferences now, so an ordinary change doesn't seal it again. */
    private val sealed = HashMap<String, String>()
    private val state = MutableStateFlow(load())
    val settings: StateFlow<Settings> = state.asStateFlow()

    private fun load(): Settings {
        val s = prefs.getString(KEY, null)
            ?.let { runCatching { LenientJson.decodeFromString(Settings.serializer(), it) }.getOrNull() }
            ?: Settings()
        val loaded = s.copy(
            spotifyClientSecret = s.spotifyClientSecret.ifEmpty { open(SPOTIFY) },
            lastFmApiKey = s.lastFmApiKey.ifEmpty { open(LASTFM) },
        )
        // Up to 1.7.0 both were in the document itself.
        if (s.spotifyClientSecret.isNotEmpty() || s.lastFmApiKey.isNotEmpty()) write(loaded)
        return loaded
    }

    private fun open(key: String): String = SecretBox.decrypt(prefs.getString(key, null).orEmpty()).orEmpty().also { sealed[key] = it }

    fun update(transform: (Settings) -> Settings) {
        state.update(transform)
        write(state.value)
    }

    @Synchronized
    private fun write(s: Settings) {
        // If the phone's key store fails, the secret stays readable in the document rather than being lost.
        val spotify = seal(SPOTIFY, s.spotifyClientSecret)
        val lastFm = seal(LASTFM, s.lastFmApiKey)
        val document = s.copy(
            spotifyClientSecret = if (spotify) "" else s.spotifyClientSecret,
            lastFmApiKey = if (lastFm) "" else s.lastFmApiKey,
        )
        prefs.edit { putString(KEY, LenientJson.encodeToString(Settings.serializer(), document)) }
    }

    /** Whether [plain] is now kept sealed under [key]. */
    private fun seal(key: String, plain: String): Boolean {
        if (sealed[key] == plain) return true
        val box = runCatching { SecretBox.encrypt(plain) }.getOrNull() ?: return false
        prefs.edit { if (plain.isEmpty()) remove(key) else putString(key, box) }
        sealed[key] = plain
        return true
    }

    private companion object {
        const val KEY = "settings"
        const val SPOTIFY = "spotifySecret"
        const val LASTFM = "lastFmKey"
    }
}
