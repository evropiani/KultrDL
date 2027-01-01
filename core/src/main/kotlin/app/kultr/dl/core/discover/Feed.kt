package app.kultr.dl.core.discover

import app.kultr.dl.core.model.Collection
import app.kultr.dl.core.model.CollectionKind
import app.kultr.dl.core.model.Source
import app.kultr.dl.core.model.Track
import app.kultr.dl.core.taste.ArtistBlocks
import app.kultr.dl.core.taste.Credits
import app.kultr.dl.core.taste.Taste
import app.kultr.dl.core.util.Text
import kotlinx.serialization.Serializable

/** An album or single suggested, and why. */
@Serializable
data class Pick(
    val collection: Collection,
    val artist: String,
    val reason: String,
    val key: String,
    /** Other artists it was found under: Deezer lists a release under everyone on it. */
    val others: List<String> = emptyList(),
) {
    val artists: List<String> get() = listOf(artist) + others

    /** Who to show it by: "David Guetta, Martin Garrix". */
    val credit: String get() = artists.joinToString(", ")

    /** What tells it apart from other releases: its place in the catalogue, and its key under each of its artists. */
    val marks: Set<String> get() = setOf(key, collection.id) + others.map { Keys.album(it, collection.title) }

    private fun with(other: Pick): Pick {
        // "Daft Punk" and "Daft Punk, Julian Casablancas" are one name here.
        fun name(artist: String) = Credits.key(Keys.primary(artist))
        val known = artists.map(::name).toSet()
        return copy(others = others + other.artists.filter { name(it) !in known })
    }

    companion object {
        /**
         * Each release once, where it first stands. One by three artists is
         * in the lists of all three, with nothing but its id to tell; the
         * first is kept and names the others. What is [hidden] under any of
         * its artists is left out altogether.
         */
        fun once(picks: List<Pick>, hidden: (Pick) -> Boolean = { false }): List<Pick> {
            // Two that share a mark are one release, also when only a third tells (an explicit and a clean version).
            val group = IntArray(picks.size) { it }
            val first = HashMap<String, Int>()
            picks.forEachIndexed { i, pick ->
                for (mark in pick.marks) {
                    val a = group[first.getOrPut(mark) { i }]
                    val b = group[i]
                    if (a != b) for (k in 0..i) if (group[k] == maxOf(a, b)) group[k] = minOf(a, b)
                }
            }
            val out = LinkedHashMap<Int, Pick>()
            val gone = HashSet<Int>()
            picks.forEachIndexed { i, pick ->
                if (hidden(pick)) gone += group[i]
                out[group[i]] = out[group[i]]?.with(pick) ?: pick
            }
            return out.filterKeys { it !in gone }.values.toList()
        }
    }
}

/** The ones that aren't [shown] already, not even under another of their artists. */
fun List<Pick>.without(shown: List<Pick>): List<Pick> {
    val marks = shown.flatMap { it.marks }.toSet()
    return filter { pick -> pick.marks.none { it in marks } }
}

/** A playlist made for the user; [id] stays the same from day to day, so it can be followed. */
@Serializable
data class Mix(
    val id: String,
    val title: String,
    val subtitle: String,
    val tracks: List<Track>,
) {
    val artworkUrls: List<String> get() = tracks.mapNotNull { it.artworkUrl }.distinct().take(4)

    fun asCollection(): Collection = Collection(
        id = "mix:$id",
        source = Source.WEB,
        kind = CollectionKind.PLAYLIST,
        title = title,
        subtitle = subtitle,
        artworkUrl = artworkUrls.firstOrNull(),
        trackCount = tracks.size,
        tracks = tracks,
    )
}

/** Everything on the "For you" page, as last worked out. */
@Serializable
data class Feed(
    val builtAt: Long = 0,
    val releases: List<Pick> = emptyList(),
    /** New releases by artists like the user's. */
    val similarReleases: List<Pick> = emptyList(),
    val mixes: List<Mix> = emptyList(),
    val albums: List<Pick> = emptyList(),
    val missing: List<Pick> = emptyList(),
    val rediscover: List<Track> = emptyList(),
    /** The artists the suggestions grew from, most liked first. */
    val seeds: List<String> = emptyList(),
    /** Nothing could be fetched; only suggestions from what is on the phone. */
    val offline: Boolean = false,
) {
    val isEmpty: Boolean get() = releases.isEmpty() && similarReleases.isEmpty() && mixes.isEmpty() && albums.isEmpty() && missing.isEmpty() && rediscover.isEmpty()

    /** The same feed with anything now blocked or dismissed left out (and each release once: pages saved before 1.7.3 have one per artist). */
    fun filtered(rules: Rules): Feed = copy(
        releases = Pick.once(releases, rules::hides).filter { rules.allows(it) },
        similarReleases = Pick.once(similarReleases, rules::hides).filter { rules.allows(it) },
        albums = albums.filter { rules.allows(it) },
        missing = missing.filter { rules.allows(it) },
        mixes = mixes.map { m -> m.copy(tracks = m.tracks.filter(rules::allows)) }.filter { it.tracks.isNotEmpty() },
        rediscover = rediscover.filter(rules::allows),
    )
}

/** Stable keys for "not interested": the same song or album from any source gets the same key. */
object Keys {
    private val EDITION = Regex("(?i)\\s*[(\\[][^)\\]]*(deluxe|edition|expanded|anniversary|bonus|explicit|clean|version|remaster)[^)\\]]*[)\\]]")

    fun primary(artist: String?): String = artist.orEmpty().let { a -> Text.splitArtists(a).firstOrNull() ?: a }

    fun albumTitle(title: String): String = Text.coreTitle(EDITION.replace(title, ""))

    fun artist(name: String): String = "artist:" + Credits.key(name)

    fun album(artist: String?, title: String): String = "album:" + Credits.key(primary(artist)) + "|" + albumTitle(title)

    fun track(artist: String, title: String): String = "track:" + Credits.key(primary(artist)) + "|" + Text.coreTitle(title)
}

/** What the user already has: files on the phone, Navidrome, and the KultrDL library. */
class Owned private constructor(
    private val albums: Set<String>,
    private val songs: Set<String>,
    private val artists: Set<String>,
) {
    val isEmpty: Boolean get() = songs.isEmpty() && albums.isEmpty()

    fun hasAlbum(artist: String?, title: String): Boolean = Keys.album(artist, title) in albums

    fun hasSong(artist: String, title: String): Boolean = Keys.track(artist, title) in songs

    fun hasArtist(name: String): Boolean = Credits.key(name) in artists || Credits.key(Keys.primary(name)) in artists

    class Builder {
        private val albums = HashSet<String>()
        private val songs = HashSet<String>()
        private val artists = HashSet<String>()

        fun add(artist: String, title: String, album: String? = null, albumArtist: String? = null): Builder {
            if (title.isNotBlank()) songs += Keys.track(artist, title)
            if (!album.isNullOrBlank()) albums += Keys.album(albumArtist?.takeIf { it.isNotBlank() } ?: artist, album)
            Credits.main(artist).forEach { artists += Credits.key(it) }
            albumArtist?.let { aa -> Credits.main(aa).forEach { artists += Credits.key(it) } }
            return this
        }

        fun build() = Owned(albums, songs, artists)
    }

    companion object {
        val NONE = Builder().build()
    }
}

/**
 * What must never be suggested: blocked artists (and songs they are on),
 * anything marked "not interested", and genres left out.
 */
class Rules(
    val blocks: ArtistBlocks = ArtistBlocks.NONE,
    val dismissed: Set<String> = emptySet(),
    excludedGenres: Iterable<String> = emptyList(),
    /** Each artist's genres (by [Credits.key]), as far as they are known. */
    val artistGenres: Map<String, List<String>> = emptyMap(),
) {
    private val excluded: Set<String> = excludedGenres.map { Taste.genreName(it).lowercase() }.toSet()

    fun withGenres(more: Map<String, List<String>>) = Rules(blocks, dismissed, excluded, artistGenres + more)

    private fun excludedGenre(genre: String?): Boolean = genre != null && Taste.genreName(genre).lowercase() in excluded

    private fun excludedArtist(name: String): Boolean {
        if (excluded.isEmpty()) return false
        val genres = artistGenres[Credits.key(name)] ?: artistGenres[Credits.key(Keys.primary(name))] ?: return false
        return genres.firstOrNull()?.let(::excludedGenre) == true
    }

    fun allowsArtist(name: String): Boolean = !blocks.blocksArtist(name) && Keys.artist(name) !in dismissed && !excludedArtist(name)

    fun allows(track: Track): Boolean = !blocks.blocks(track) &&
        Keys.track(track.artist, track.title) !in dismissed &&
        Keys.artist(Keys.primary(track.artist)) !in dismissed &&
        !excludedGenre(track.genre) && !excludedArtist(track.artist)

    fun allows(collection: Collection): Boolean {
        val artist = collection.subtitle.orEmpty()
        return !blocks.blocks(collection) &&
            Keys.album(artist, collection.title) !in dismissed &&
            (artist.isEmpty() || allowsArtist(artist)) &&
            !excludedGenre(collection.genre)
    }

    /** Marked "not interested", under any of its artists, or by someone blocked. */
    fun hides(pick: Pick): Boolean =
        pick.marks.any { it in dismissed } || blocks.blocks(pick.collection) || pick.artists.any(blocks::blocksArtist)

    fun allows(pick: Pick): Boolean = !hides(pick) && allows(pick.collection)
}
