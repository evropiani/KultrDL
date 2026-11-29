package app.kultr.dl.core.sources

import app.kultr.dl.core.model.Collection
import app.kultr.dl.core.model.CollectionKind
import app.kultr.dl.core.model.LinkResult
import app.kultr.dl.core.model.Source
import app.kultr.dl.core.model.Track
import app.kultr.dl.core.net.Http
import app.kultr.dl.core.util.at
import app.kultr.dl.core.util.list
import app.kultr.dl.core.util.parseJson
import app.kultr.dl.core.util.str
import app.kultr.dl.core.util.walk
import java.net.URI
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Reads bandcamp.com the way a browser does. Bandcamp answers other clients
 * (yt-dlp's own requests included) with a challenge page and lets a real
 * browser's connection through; on the phone this is a WebView.
 */
interface BandcampBrowser {
    /** A track or album page's data (its `data-tralbum` and `data-embed` JSON), or null when it has none. */
    suspend fun page(url: String): Page?

    /** Bandcamp's search API, asked from bandcamp.com itself: one answer per request body, in order. */
    suspend fun search(bodies: List<String>): List<String>

    data class Page(val url: String, val tralbum: String, val embed: String?)
}

/**
 * Bandcamp: its search box, and its track and album pages, read through
 * [browser] when there is one. A track streams as the 128 kbps MP3 its page
 * offers, the same stream Bandcamp's own player uses.
 */
class Bandcamp(private val http: Http, private val browser: BandcampBrowser? = null) {
    suspend fun search(query: String): Pair<List<Track>, List<Collection>> {
        val bodies = listOf(searchBody(query, "t"), searchBody(query, "a"))
        val answers = browser?.let { b ->
            try {
                b.search(bodies)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
        }
        if (answers != null && answers.size == 2) {
            return parse(parseJson(answers[0])).first to runCatching { parse(parseJson(answers[1])).second }.getOrDefault(emptyList())
        }
        val tracks = parse(request(bodies[0])).first
        val albums = runCatching { parse(request(bodies[1])).second }.getOrDefault(emptyList())
        return tracks to albums
    }

    private fun searchBody(query: String, filter: String): String = buildJsonObject {
        put("search_text", query)
        put("search_filter", filter)
        put("full_page", false)
        put("fan_id", JsonNull)
    }.toString()

    private suspend fun request(body: String): JsonElement = parseJson(
        http.postJson(
            "https://bandcamp.com/api/bcsearch_public_api/1/autocomplete_elastic",
            body,
            mapOf("Origin" to "https://bandcamp.com", "Referer" to "https://bandcamp.com/"),
        ),
    )

    /** What a track or album link is, with its tracks; null without a browser or when the page has no music. */
    suspend fun open(url: String): LinkResult? {
        val page = browser?.page(url) ?: return null
        return when (val item = item(page)) {
            is Track -> LinkResult.Single(item)
            is Collection -> LinkResult.Many(item)
            else -> null
        }
    }

    /** Where the track on [pageUrl] (the one with [trackId], or the page's first playable one) streams from. */
    suspend fun stream(pageUrl: String, trackId: String?): String? {
        val page = browser?.page(pageUrl) ?: return null
        return streamIn(page.tralbum, trackId)
    }

    companion object {
        fun parse(root: JsonElement): Pair<List<Track>, List<Collection>> {
            val results = root.at("auto").at("results").list.ifEmpty {
                root.walk().firstNotNullOfOrNull { (it as? JsonObject)?.get("results") as? JsonArray }.list
            }
            val tracks = mutableListOf<Track>()
            val albums = mutableListOf<Collection>()
            for (r in results) {
                val url = r.at("item_url_path").str ?: r.at("item_url_root").str ?: continue
                val name = r.at("name").str ?: continue
                val artist = r.at("band_name").str ?: "Unknown artist"
                val art = r.at("img").str?.replace(Regex("_\\d+\\.jpg$"), "_10.jpg")
                when (r.at("type").str) {
                    "t" -> tracks += Track(
                        id = "bandcamp:${r.at("id").str ?: url}",
                        source = Source.BANDCAMP,
                        title = name,
                        artist = artist,
                        album = r.at("album_name").str,
                        artworkUrl = art,
                        pageUrl = url,
                        streamUrl = url,
                    )
                    "a" -> albums += Collection(
                        id = "bandcamp:album:${r.at("id").str ?: url}",
                        source = Source.BANDCAMP,
                        kind = CollectionKind.ALBUM,
                        title = name,
                        subtitle = artist,
                        artworkUrl = art,
                        pageUrl = url,
                    )
                }
            }
            return tracks to albums
        }

        /** A track page's track, or an album page's album with its tracks; null when the page has none. */
        fun item(page: BandcampBrowser.Page): Any? {
            val t = runCatching { parseJson(page.tralbum) }.getOrNull() ?: return null
            val embed = page.embed?.let { runCatching { parseJson(it) }.getOrNull() }
            val base = origin(t.at("url").str ?: page.url) ?: origin(page.url) ?: return null
            val artist = embed?.at("artist")?.str?.trim()?.ifEmpty { null } ?: t.at("artist").str ?: "Unknown artist"
            val art = (t.at("art_id").str ?: t.at("current").at("art_id").str)?.let { "https://f4.bcbits.com/img/a${it}_10.jpg" }
            val year = (t.at("album_release_date").str ?: t.at("current").at("release_date").str)
                ?.let { Regex("\\b(19|20)\\d\\d\\b").find(it)?.value?.toIntOrNull() }
            val title = t.at("current").at("title").str
            val infos = t.at("trackinfo").list
            return when (t.at("item_type").str) {
                "track" -> {
                    val info = infos.firstOrNull() ?: return null
                    track(info, base, artist, embed?.at("album_title")?.str, art, year, title = title, fallbackUrl = page.url)
                }
                "album" -> {
                    val album = title ?: return null
                    val tracks = infos.mapIndexedNotNull { i, info -> track(info, base, artist, album, art, year, number = i + 1) }
                    Collection(
                        id = "bandcamp:album:${t.at("id").str ?: page.url}",
                        source = Source.BANDCAMP,
                        kind = CollectionKind.ALBUM,
                        title = album,
                        subtitle = artist,
                        artworkUrl = art,
                        pageUrl = page.url,
                        year = year,
                        trackCount = tracks.size,
                        tracks = tracks,
                    )
                }
                else -> null
            }
        }

        private fun track(
            info: JsonElement,
            base: String,
            artist: String,
            album: String?,
            art: String?,
            year: Int?,
            title: String? = null,
            number: Int? = null,
            fallbackUrl: String? = null,
        ): Track? {
            val id = info.at("id").str ?: return null
            val url = info.at("title_link").str?.let { if (it.startsWith("http")) it else base + it } ?: fallbackUrl ?: return null
            return Track(
                id = "bandcamp:$id",
                source = Source.BANDCAMP,
                title = title?.trim()?.ifEmpty { null } ?: info.at("title").str ?: return null,
                // Compilations name each track's own artist.
                artist = info.at("artist").str?.trim()?.ifEmpty { null } ?: artist,
                album = album,
                albumArtist = artist,
                durationMs = info.at("duration").str?.toDoubleOrNull()?.let { (it * 1000).toLong() }?.takeIf { it > 0 },
                artworkUrl = art,
                pageUrl = url,
                streamUrl = url,
                year = year,
                trackNumber = number ?: info.at("track_num").str?.toIntOrNull(),
            )
        }

        /** The stream of the track with [trackId] ("bandcamp:123" or "123"), or of the first playable track. */
        fun streamIn(tralbum: String, trackId: String?): String? {
            val infos = runCatching { parseJson(tralbum) }.getOrNull()?.at("trackinfo")?.list ?: return null
            val id = trackId?.removePrefix("bandcamp:")
            val wanted = infos.firstOrNull { id != null && it.at("id").str == id } ?: infos.firstOrNull { it.at("file").at("mp3-128").str != null }
            return wanted?.at("file")?.at("mp3-128")?.str?.let { if (it.startsWith("//")) "https:$it" else it }
        }

        private fun origin(url: String): String? = runCatching {
            val u = URI(url)
            if (u.scheme == null || u.host == null) null else "${u.scheme}://${u.host}"
        }.getOrNull()
    }
}
