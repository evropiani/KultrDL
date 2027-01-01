package app.kultr.dl.engine

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import app.kultr.dl.core.Catalog
import app.kultr.dl.core.ScreenshotContent
import app.kultr.dl.core.discover.ArtistRef
import app.kultr.dl.core.discover.CatalogDirectory
import app.kultr.dl.core.discover.FollowedArtist
import app.kultr.dl.core.discover.Following
import app.kultr.dl.core.discover.Pick
import app.kultr.dl.core.discover.ReleaseCheck
import app.kultr.dl.core.discover.Rules
import app.kultr.dl.core.model.Collection
import app.kultr.dl.core.model.Track
import app.kultr.dl.core.taste.Credits
import app.kultr.dl.core.util.LenientJson
import app.kultr.dl.data.Library
import app.kultr.dl.data.Messages
import app.kultr.dl.data.SettingsRepository
import app.kultr.dl.data.TasteStore
import app.kultr.dl.data.db.DownloadState
import app.kultr.dl.data.describe
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

/** How far the one-tap download of a release is. */
sealed interface ReleaseDownload {
    data object None : ReleaseDownload

    /** Its songs are being looked up. */
    data object Looking : ReleaseDownload

    /** Waiting or downloading, 0 to 1. */
    data class Going(val fraction: Float) : ReleaseDownload
    data object Done : ReleaseDownload
}

/**
 * The artists the user follows and what they released lately. Asked for a
 * few times a day while the app is used and once a day in the background,
 * whether suggestions are on or not. Releases download with one tap.
 */
class Follows(
    context: Context,
    private val catalog: Catalog,
    private val library: Library,
    private val settings: SettingsRepository,
    private val taste: TasteStore,
    private val downloads: Downloads,
    private val messages: Messages,
    private val scope: CoroutineScope,
) {
    /** The songs a release was downloaded as, to show how far along it is; [sent] went to a server, which leaves no file on the phone to go by. */
    @Serializable
    data class FetchedRelease(val songs: List<String> = emptyList(), val sent: List<String> = emptyList(), val at: Long = 0)

    @Serializable
    data class FollowsData(
        val artists: List<FollowedArtist> = emptyList(),
        val checked: Map<String, ReleaseCheck> = emptyMap(),
        val fetched: Map<String, FetchedRelease> = emptyMap(),
    )

    /** Alerts and the daily schedule are its job; set right after both are made. */
    lateinit var recommender: Recommender

    /** Written to a new file that then takes the old one's place, so a save that is cut off loses nothing. */
    private val file = AtomicFile(File(context.filesDir, "following.json"))
    private val saving = Mutex()
    private val mutex = Mutex()
    private val data = MutableStateFlow(load())
    private val directory = CatalogDirectory(catalog.deezer, catalog.apple) { settings.settings.value.useDeezer }

    /** Discographies opened since the app started, by artist id. */
    private val pages = ConcurrentHashMap<String, List<Collection>>()

    private val busy = MutableStateFlow(false)

    /** Asking the catalogue about the artists now. */
    val checking: StateFlow<Boolean> = busy
    private val offline = MutableStateFlow(false)

    /** Nobody could be asked about last time (offline, mostly). */
    val failed: StateFlow<Boolean> = offline

    /** Releases whose songs are being looked up for a download, by collection id. */
    private val looking = MutableStateFlow<Set<String>>(emptySet())

    private fun load(): FollowsData =
        runCatching { LenientJson.decodeFromString(FollowsData.serializer(), file.readFully().decodeToString()) }.getOrDefault(FollowsData())

    private fun change(transform: (FollowsData) -> FollowsData) {
        data.update(transform)
        scope.launch(Dispatchers.IO) {
            saving.withLock { runCatching { save(LenientJson.encodeToString(FollowsData.serializer(), data.value)) }.onFailure { Log.w(TAG, "Couldn't save the artists followed", it) } }
        }
    }

    private fun save(json: String) {
        val out = file.startWrite()
        try {
            out.write(json.toByteArray())
            file.finishWrite(out)
        } catch (e: Throwable) {
            file.failWrite(out)
            throw e
        }
    }

    // ------------------------------------------------------------- artists --

    /** The artists followed, by name. */
    val artists: StateFlow<List<FollowedArtist>> = data.map { sorted(it.artists) }.distinctUntilChanged()
        .stateIn(scope, SharingStarted.Eagerly, sorted(data.value.artists))

    private fun sorted(artists: List<FollowedArtist>) = artists.sortedBy { it.name.lowercase() }

    val isEmpty: Boolean get() = data.value.artists.isEmpty()

    /** For backups: in the order they were followed. */
    val forBackup: List<FollowedArtist> get() = data.value.artists

    fun isFollowing(artist: ArtistRef): Boolean = data.value.artists.any { it.isSame(artist) }

    /** For a name from a song or an album, which doesn't say which catalogue artist it is. */
    fun isFollowing(name: String): Boolean = isFollowing(data.value.artists, name)

    fun follow(artist: ArtistRef) {
        if (isFollowing(artist)) return
        // Following someone is the opposite of never wanting to hear them.
        if (taste.isBlocked(artist.name)) taste.unblock(artist.name)
        change { it.copy(artists = it.artists + FollowedArtist(artist, System.currentTimeMillis())) }
        recommender.schedule()
        checkInBackground()
    }

    fun unfollow(artist: ArtistRef) = remove { it.isSame(artist) }

    fun unfollow(names: List<String>) {
        val keys = names.map(Credits::key).toSet()
        remove { Credits.key(it.name) in keys }
    }

    private fun remove(which: (FollowedArtist) -> Boolean) {
        val gone = data.value.artists.filter(which).map { it.id }.toSet()
        if (gone.isEmpty()) return
        change { d -> d.copy(artists = d.artists.filterNot { it.id in gone }, checked = d.checked - gone) }
        recommender.schedule()
    }

    /** From a backup: added to the artists followed here. */
    fun restore(from: List<FollowedArtist>) {
        val new = from.filter { it.id.isNotEmpty() && !isFollowing(it.ref) && !taste.isBlocked(it.name) }.distinctBy { it.id }
        if (new.isEmpty()) return
        change { it.copy(artists = it.artists + new) }
        recommender.schedule()
        checkInBackground()
    }

    /** Which artist a name is, or null when neither Deezer nor Apple Music knows them. */
    suspend fun find(name: String): ArtistRef? =
        data.value.artists.firstOrNull { Credits.key(it.name) == Credits.key(name) }?.ref ?: withContext(Dispatchers.IO) { directory.find(name) }

    suspend fun search(query: String): List<ArtistRef> = withContext(Dispatchers.IO) {
        ScreenshotContent.filterArtists(Following.matching(directory.searchArtists(query), query))
    }

    /** Everything an artist released, newest first. */
    suspend fun discography(artist: ArtistRef): List<Collection> =
        pages[artist.id] ?: withContext(Dispatchers.IO) { directory.discography(artist) }.also { pages[artist.id] = it }

    // ------------------------------------------------------------ releases --

    /** What the artists followed released lately ("Counts as new for" in Settings), newest first. */
    val releases: StateFlow<List<Pick>> = combine(data, taste.data, settings.settings.map { it.releaseWindowDays }.distinctUntilChanged()) { d, _, days -> newReleases(d, days) }
        .distinctUntilChanged()
        .stateIn(scope, SharingStarted.Eagerly, newReleases(data.value, settings.settings.value.releaseWindowDays))

    private fun newReleases(d: FollowsData, days: Int = settings.settings.value.releaseWindowDays): List<Pick> =
        Following.newReleases(d.artists, d.checked, days, Rules(taste.blocks.value, taste.dismissedKeys()))

    fun checkIfStale() {
        if (!isEmpty) checkInBackground()
    }

    private fun checkInBackground() {
        scope.launch { check() }
    }

    /** Asks about every artist not asked about in the last hours, or ([force]) about all of them. */
    suspend fun check(force: Boolean = false) = mutex.withLock {
        val now = System.currentTimeMillis()
        val before = data.value
        // Longest ago first, so that everyone gets their turn when a check is cut short.
        val due = before.artists
            .filter { force || now - (before.checked[it.id]?.at ?: 0) >= CHECK_EVERY }
            .sortedBy { before.checked[it.id]?.at ?: 0 }
        if (due.isEmpty()) return@withLock
        busy.value = true
        try {
            val answers = withContext(Dispatchers.IO) {
                Following.check(due, now, log = { Log.i(TAG, "Following: $it") }) { directory.discography(it) }
            }
            offline.value = answers.isEmpty()
            // Someone unfollowed in the meantime stays unfollowed.
            change { d -> d.copy(checked = d.checked + answers.filterKeys { id -> d.artists.any { it.id == id } }) }
            val after = data.value
            val asked = after.artists.filter { it.id in answers }
            val names = asked.filter { before.checked[it.id] != null }.map { it.name }.toSet()
            val new = newReleases(after)
            recommender.announce(new.filter { pick -> pick.artists.any { it in names } }, known = Following.newReleases(asked, after.checked, Following.KEEP_DAYS))
            Log.i(TAG, "Following: asked about ${answers.size} of ${due.size} artists; ${new.size} new releases")
        } finally {
            busy.value = false
        }
    }

    // ------------------------------------------------------------ download --

    /** How far each release downloaded with its button is, by collection id. */
    val progress: StateFlow<Map<String, ReleaseDownload>> =
        combine(data.map { it.fetched }.distinctUntilChanged(), looking, downloads.all, downloads.progress, library.flags) { fetched, looking, rows, live, flags ->
            val states = rows.associate { it.trackId to it.state }
            val out = HashMap<String, ReleaseDownload>()
            for ((id, release) in fetched) {
                if (release.songs.isEmpty()) continue
                var there = 0f
                var active = false
                for (song in release.songs) {
                    when {
                        states[song] == DownloadState.QUEUED.name || states[song] == DownloadState.RUNNING.name -> {
                            active = true
                            if (live?.trackId == song) there += live.fraction
                        }
                        flags[song]?.localUri != null || song in release.sent -> there += 1f
                    }
                }
                if (active) out[id] = ReleaseDownload.Going((there / release.songs.size).coerceIn(0f, 1f))
                else if (there >= release.songs.size) out[id] = ReleaseDownload.Done
            }
            looking.forEach { out[it] = ReleaseDownload.Looking }
            out.toMap()
        }
            .distinctUntilChanged()
            .stateIn(scope, SharingStarted.Eagerly, emptyMap())

    fun state(id: String): ReleaseDownload = progress.value[id] ?: ReleaseDownload.None

    /** The songs of [releases] not downloaded yet, looked up one release after another; what can't be opened is said. */
    suspend fun songs(releases: List<Collection>): List<Track> {
        val wanted = releases.filter { state(it.id) == ReleaseDownload.None }.distinctBy { it.id }
        looking.update { it + wanted.map { r -> r.id } }
        var problem: String? = null
        try {
            return wanted.flatMap { release ->
                val tracks = try {
                    taste.blocks.value.tracks(withContext(Dispatchers.IO) { catalog.load(release) }.tracks)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    problem = "Couldn't open “${release.title}”: ${describe(e)}"
                    emptyList()
                }
                Log.i(TAG, "Following: ${tracks.size} songs of ${release.title}")
                if (tracks.isNotEmpty()) remember(release.id, tracks) else problem = problem ?: "“${release.title}” has no songs yet."
                tracks
            }
        } finally {
            looking.update { it - wanted.map { r -> r.id }.toSet() }
            problem?.let(messages::error)
        }
    }

    private fun remember(id: String, tracks: List<Track>) = change { d ->
        val all = d.fetched + (id to FetchedRelease(tracks.map { it.id }.distinct(), at = System.currentTimeMillis()))
        d.copy(fetched = if (all.size <= MAX_FETCHED) all else all - all.minBy { it.value.at }.key)
    }

    /** From the downloads queue: a song arrived on a server. */
    fun noteSent(trackId: String) {
        if (data.value.fetched.values.none { trackId in it.songs && trackId !in it.sent }) return
        change { d ->
            d.copy(fetched = d.fetched.mapValues { (_, r) -> if (trackId in r.songs && trackId !in r.sent) r.copy(sent = r.sent + trackId) else r })
        }
    }

    companion object {
        private const val TAG = "KultrDL"
        private const val CHECK_EVERY = 6 * 3_600_000L
        private const val MAX_FETCHED = 500

        fun isFollowing(artists: List<FollowedArtist>, name: String): Boolean {
            val key = Credits.key(name)
            return key.isNotEmpty() && artists.any { Credits.key(it.name) == key }
        }
    }
}
