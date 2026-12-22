package app.kultr.dl.core.discover

import app.kultr.dl.core.model.Collection
import app.kultr.dl.core.taste.Credits
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.Serializable

/**
 * An artist the user follows: which artist the catalogue means ("deezer:27",
 * so two artists of the same name stay apart) and since when. The same JSON
 * as KultrDL for iOS, so it moves with backups.
 */
@Serializable
data class FollowedArtist(
    val id: String,
    val name: String,
    val pictureUrl: String? = null,
    /** Followed since, in milliseconds since 1970. */
    val at: Long = 0,
) {
    constructor(artist: ArtistRef, at: Long) : this(artist.id, artist.name, artist.pictureUrl, at)

    val ref: ArtistRef get() = ArtistRef(id, name, pictureUrl = pictureUrl)

    /** The same artist: the same entry in a catalogue, or the same name in the other one (Deezer and Apple Music). */
    fun isSame(artist: ArtistRef): Boolean = id == artist.id ||
        (Following.catalogue(id) != Following.catalogue(artist.id) && Credits.key(name) == Credits.key(artist.name))
}

/** A followed artist's recent releases, and when they were last asked for (milliseconds since 1970). */
@Serializable
data class ReleaseCheck(val at: Long = 0, val releases: List<Collection> = emptyList())

/** An artist's page: everything they released, by kind, newest first. */
data class Discography(val albums: List<Collection>, val singles: List<Collection>, val compilations: List<Collection>) {
    val isEmpty: Boolean get() = albums.isEmpty() && singles.isEmpty() && compilations.isEmpty()
}

/** What artists the user follows have released. */
object Following {
    /** Releases are kept this long: the longest "Counts as new for" (3 months), and a little more. */
    const val KEEP_DAYS = 100

    /** "deezer" or "apple". */
    fun catalogue(id: String): String = id.substringBefore(':')

    /** The day a release came out, when it is known. */
    fun day(release: Collection): LocalDate? = release.releaseDate?.let { runCatching { LocalDate.parse(it.take(10)) }.getOrNull() }

    /**
     * Asks for the releases of every artist, a few at a time. Artists that
     * couldn't be asked about are missing from the answer, so what was known
     * about them stays and they are tried again next time.
     */
    suspend fun check(
        artists: List<FollowedArtist>,
        now: Long,
        today: LocalDate = LocalDate.now(),
        log: (String) -> Unit = {},
        releases: suspend (ArtistRef) -> List<Collection>,
    ): Map<String, ReleaseCheck> = coroutineScope {
        val from = today.minusDays(KEEP_DAYS.toLong())
        val gate = Semaphore(4)
        artists.map { artist ->
            async {
                gate.withPermit {
                    try {
                        artist.id to ReleaseCheck(now, releases(artist.ref).filter { c -> day(c)?.let { it >= from } == true })
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        log("${artist.name}: ${e.message}")
                        null
                    }
                }
            }
        }.awaitAll().filterNotNull().toMap()
    }

    /**
     * The new releases of the artists followed, newest first, each once (a
     * deluxe edition out the same day is the same album). Albums marked "not
     * interested" and artists blocked are left out.
     */
    fun newReleases(
        artists: List<FollowedArtist>,
        checked: Map<String, ReleaseCheck>,
        windowDays: Int,
        rules: Rules = Rules(),
        today: LocalDate = LocalDate.now(),
    ): List<Pick> {
        val from = today.minusDays(windowDays.toLong())
        val until = today.plusDays(1)
        return artists.flatMap { artist ->
            checked[artist.id]?.releases.orEmpty().mapNotNull { c ->
                val date = day(c) ?: return@mapNotNull null
                if (date < from || date > until) return@mapNotNull null
                val pick = pick(c, artist.name)
                if (pick.key in rules.dismissed || rules.blocks.blocks(pick.collection)) null else date to pick
            }
        }
            .sortedByDescending { it.first }
            .map { it.second }
            .distinctBy { it.key }
    }

    /** A release as a pick: "Album", "EP" or "Single" by its artist. */
    fun pick(release: Collection, artist: String): Pick {
        val c = release.copy(subtitle = release.subtitle ?: artist)
        return Pick(c, artist, Discovery.kindLabel(c.recordType), Keys.album(c.subtitle, c.title))
    }

    /** Everything an artist released, for their page: the same album listed twice (explicit and clean) shows once. */
    fun discography(releases: List<Collection>): Discography {
        val all = releases
            .sortedByDescending { it.releaseDate.orEmpty() }
            .distinctBy { Triple(it.recordType ?: "album", it.title.lowercase(), it.releaseDate) }
        return Discography(
            albums = all.filter { (it.recordType ?: "album") == "album" },
            singles = all.filter { it.recordType == "single" || it.recordType == "ep" },
            compilations = all.filter { it.recordType == "compile" },
        )
    }

    /**
     * The artists worth showing for a search: named like it ("daft p"), or
     * named in it ("daft punk one more time") when enough people know them —
     * otherwise every song title turns up a band of that name.
     */
    fun matching(artists: List<ArtistRef>, query: String, limit: Int = 8): List<ArtistRef> {
        val q = Credits.key(query)
        if (q.isEmpty()) return emptyList()
        return artists.filter { artist ->
            val name = Credits.key(artist.name)
            val known = catalogue(artist.id) != "deezer" || artist.fans >= 1000
            when {
                name.isEmpty() -> false
                name == q -> true
                " $name".contains(" $q") -> known || artist.fans >= 50
                else -> known && " $q ".contains(" $name ")
            }
        }.distinctBy { it.id }.take(limit)
    }
}
