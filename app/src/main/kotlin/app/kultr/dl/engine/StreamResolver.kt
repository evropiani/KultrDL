package app.kultr.dl.engine

import android.net.Uri
import android.util.Log
import app.kultr.dl.core.Catalog
import app.kultr.dl.core.model.Source
import app.kultr.dl.core.sources.Subsonic
import app.kultr.dl.core.model.Track
import app.kultr.dl.core.util.at
import app.kultr.dl.core.util.list
import app.kultr.dl.core.util.long
import app.kultr.dl.core.util.parseJson
import app.kultr.dl.core.util.str
import app.kultr.dl.data.Library
import app.kultr.dl.data.SettingsRepository
import app.kultr.dl.data.StreamQuality
import app.kultr.dl.data.describe
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import okhttp3.Headers.Companion.toHeaders
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Turns a track into something the player can open: its downloaded file
 * if there is one, otherwise the audio stream of its recording, found by
 * matching for catalogue tracks (Spotify, Apple Music…) and read with
 * yt-dlp. Streams are cached until shortly before their links expire.
 */
class StreamResolver(
    private val library: Library,
    private val catalog: Catalog,
    private val ytDlp: YtDlp,
    private val settings: SettingsRepository,
    private val scope: CoroutineScope,
    /** The user's Navidrome server, for its songs. */
    private val navidrome: () -> Subsonic? = { null },
    /** Whether a saved download is still on the phone. */
    private val onPhone: (uri: String) -> Boolean,
    /** The player's HTTP client: getting a stream ready opens the connection it will then reuse. */
    private val http: OkHttpClient? = null,
) {
    sealed interface Resolved {
        data class Local(val uri: Uri) : Resolved
        /**
         * [availableAt]: when YouTube says the stream may be held back until
         * (epoch seconds), for as long as its pre-roll ads would have played.
         */
        data class Remote(val url: String, val headers: Map<String, String>, val hls: Boolean, val availableAt: Long? = null) : Resolved
    }

    /** [checked]: its first bytes came back, so it will start at once. */
    private data class Cached(val value: Resolved.Remote, val expiresAt: Long, val checked: Boolean = false)

    private val cache = ConcurrentHashMap<String, Cached>()
    private val inFlight = ConcurrentHashMap<String, Deferred<Resolved>>()
    private val preparing: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** YouTube profiles already refused for a track, and the one it is on now. */
    private val tried = ConcurrentHashMap<String, MutableSet<YouTubeProfile>>()
    private val current = ConcurrentHashMap<String, YouTubeProfile>()

    /** Songs that play with yt-dlp's own choice only because of something about them, not the network. */
    private val unlearned: MutableSet<String> = ConcurrentHashMap.newKeySet()

    private val preferred: YouTubeProfile get() = settings.settings.value.youtubeProfile

    /**
     * YouTube refused [trackId]'s stream: move it to the next profile.
     * False when it isn't a YouTube stream or every profile has been tried.
     */
    fun tryNextProfile(trackId: String): Boolean {
        val profile = current[trackId] ?: return false
        val refused = tried.getOrPut(trackId) { mutableSetOf() }.apply { add(profile) }
        val next = preferred.order().firstOrNull { it !in refused } ?: return false
        current[trackId] = next
        invalidate(trackId)
        return true
    }

    /** [trackId] is playing: its profile works, so start with it from now on. */
    fun onPlaying(trackId: String) {
        tried.remove(trackId)
        if (unlearned.remove(trackId)) return
        val profile = current[trackId] ?: return
        if (profile != preferred) settings.update { it.copy(youtubeProfile = profile) }
    }

    fun remember(profile: YouTubeProfile) {
        if (profile != preferred) settings.update { it.copy(youtubeProfile = profile) }
    }

    fun invalidate(trackId: String) {
        cache.remove(trackId)
    }

    /**
     * Gets a song that's coming up ready in the background, so it starts the
     * moment the one before it ends: its stream found and, for a stream from
     * YouTube, its first bytes fetched. That also opens the connection the
     * player then reuses, and a refusal is answered with another YouTube
     * client now, not with a pause when the song is due.
     */
    fun prefetch(trackId: String) {
        if (cache[trackId]?.let { it.checked && it.expiresAt > System.currentTimeMillis() } == true) return
        if (!preparing.add(trackId)) return
        scope.launch {
            try {
                Log.i(TAG, "Ready ahead: $trackId (${ready(trackId)})")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Couldn't get $trackId ready ahead: ${describe(e)}")
            } finally {
                preparing.remove(trackId)
            }
        }
    }

    /** Resolves [trackId] and checks its stream; says how it will play. */
    private suspend fun ready(trackId: String): String = when (prepare(trackId)) {
        is Resolved.Local -> "on this phone"
        is Resolved.Remote -> if (cache[trackId]?.checked == true) "stream checked" else "stream found"
    }

    /**
     * What the player opens for [trackId]: resolved and, for a stream from
     * YouTube, its first bytes fetched before the player gets it. A stream
     * YouTube refuses (403), or a client that gets no stream at all, is
     * answered at once with the next client, instead of after the player
     * has given up on it.
     *
     * YouTube says how long a video's pre-roll ads would have played, and
     * may hold its stream back until then. Most streams aren't held back,
     * so the stream is asked for at once; only when it's refused while the
     * ads would still be playing is it asked for again once they're over.
     */
    suspend fun prepare(trackId: String): Resolved {
        var fellBack = false
        repeat(YouTubeProfile.entries.size + 1) {
            val resolved = try {
                resolve(trackId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val profile = current[trackId] ?: throw e
                when {
                    YouTubeProfile.clientFailed(e) && tryNextProfile(trackId) -> {
                        Log.i(TAG, "The ${profile.label} got no stream for $trackId (${describe(e)}); trying another")
                        return@repeat
                    }
                    // An error the client may have caused: let yt-dlp choose once before giving up.
                    !fellBack && !YouTubeProfile.isGone(e) && profile != YouTubeProfile.DEFAULT &&
                        YouTubeProfile.DEFAULT !in tried[trackId].orEmpty() -> {
                        fellBack = true
                        unlearned += trackId
                        tried.getOrPut(trackId) { mutableSetOf() }.add(profile)
                        current[trackId] = YouTubeProfile.DEFAULT
                        invalidate(trackId)
                        Log.i(TAG, "The ${profile.label} failed for $trackId (${describe(e)}); letting yt-dlp choose")
                        return@repeat
                    }
                    else -> throw e
                }
            }
            val remote = resolved as? Resolved.Remote ?: return resolved
            val youTube = current[trackId] != null
            if (!youTube || remote.hls || http == null) return remote
            if (cache[trackId]?.let { it.value == remote && it.checked } == true) return remote
            val code = try {
                withContext(Dispatchers.IO) { firstBytes(http, remote) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                // Not a refusal: the player asks again itself.
                return remote
            }
            if (code in 200..299) {
                cache.computeIfPresent(trackId) { _, c -> if (c.value == remote) c.copy(checked = true) else c }
                return remote
            }
            if (code in REFUSED && tryNextProfile(trackId)) {
                Log.i(TAG, "YouTube refused the stream of $trackId (HTTP $code); trying another client")
                return@repeat
            }
            throw IOException("its stream answered HTTP $code")
        }
        throw IOException("YouTube refused every way of playing this song on this network. Try Settings → Engine → Test YouTube.")
    }

    /**
     * The answer to a request for the stream's first kilobyte (read, so the
     * connection stays open for the player). A stream refused while its
     * pre-roll ads would still be playing is asked for again once they're
     * over (at most half a minute on).
     */
    private suspend fun firstBytes(client: OkHttpClient, remote: Resolved.Remote): Int {
        val code = headCode(client, remote)
        val wait = remote.availableAt?.let { it * 1000 - System.currentTimeMillis() } ?: 0
        if (code !in REFUSED || wait <= 0) return code
        Log.i(TAG, "Stream held back for its pre-roll ads; asking again in ${wait / 1000} s")
        delay(wait.coerceAtMost(30_000) + 500)
        return headCode(client, remote)
    }

    private fun headCode(client: OkHttpClient, remote: Resolved.Remote): Int {
        val request = Request.Builder().url(remote.url).headers(remote.headers.toHeaders()).header("Range", "bytes=0-1023").build()
        return client.newCall(request).execute().use { response ->
            response.body.bytes()
            response.code
        }
    }

    suspend fun resolve(trackId: String): Resolved {
        local(trackId)?.let { return it }
        own(trackId)?.let { return it }
        cache[trackId]?.let { if (it.expiresAt > System.currentTimeMillis()) return it.value }
        val job = inFlight.getOrPut(trackId) { scope.async { fetch(trackId) } }
        return try {
            job.await()
        } finally {
            inFlight.remove(trackId, job)
        }
    }

    /**
     * The user's own songs play from where they are: a file on the phone,
     * or a stream from their Navidrome (the login is added to the request
     * by the app's HTTP client).
     */
    private suspend fun own(trackId: String): Resolved? {
        val track = library.track(trackId) ?: return null
        return when (track.source) {
            Source.PHONE -> track.streamUrl?.let { Resolved.Local(Uri.parse(it)) }
            // Always from the server signed in to now, whatever address the song was saved with.
            Source.NAVIDROME -> Resolved.Remote(server().streamUrl(songId(track)), emptyMap(), hls = false)
            else -> null
        }
    }

    private fun server(): Subsonic =
        navidrome() ?: throw IOException("Navidrome isn't connected any more (Settings → Recommendations → Navidrome).")

    private fun songId(track: Track): String = Subsonic.songId(track) ?: throw IOException("Unknown Navidrome song.")

    /** The downloaded file. One deleted outside the app is forgotten, so the song streams and can be downloaded again. */
    private suspend fun local(trackId: String): Resolved? {
        val uri = library.entity(trackId)?.localUri ?: return null
        if (withContext(Dispatchers.IO) { onPhone(uri) }) return Resolved.Local(Uri.parse(uri))
        Log.i(TAG, "The file of $trackId is gone from the phone")
        library.setLocal(trackId, null, null, null)
        return null
    }

    private suspend fun fetch(trackId: String): Resolved {
        val track = library.track(trackId) ?: throw IOException("Unknown track")
        if (track.source == Source.BANDCAMP) bandcamp(track)?.let { return it }
        val source = sourceUrl(track)
        val profile = if (YouTubeProfile.isYouTube(source)) current.getOrPut(trackId) { preferred } else null
        val format = when (settings.settings.value.streamQuality) {
            StreamQuality.HIGH -> "bestaudio[protocol^=http][ext=m4a]/bestaudio[protocol^=http]/bestaudio/best"
            StreamQuality.SAVER -> "worstaudio[abr>=64][protocol^=http]/bestaudio[abr<=96]/worstaudio/bestaudio/best"
        }
        val json = parseJson(ytDlp.describe(source, "-f", format, *profile?.args.orEmpty().toTypedArray()))
        val remote = pickStream(json) ?: throw IOException("No audio stream found for “${track.title}”.")
        StreamDns.pin(remote.url)
        cache[trackId] = Cached(remote, expiry(remote.url))
        return remote
    }

    /**
     * A Bandcamp track's stream, read from its page (yt-dlp can't read Bandcamp
     * any more: it needs to pass for a browser). Null when the page couldn't be
     * read, and yt-dlp gets to try.
     */
    private suspend fun bandcamp(track: Track): Resolved.Remote? {
        val page = track.streamUrl ?: track.pageUrl ?: return null
        val url = try {
            catalog.bandcamp.stream(page, track.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't read the Bandcamp page of ${track.id}: ${describe(e)}")
            null
        } ?: return null
        val remote = Resolved.Remote(url, emptyMap(), hls = false)
        cache[track.id] = Cached(remote, expiry(url))
        return remote
    }

    /** What yt-dlp should download for [track]: for Bandcamp the stream itself, otherwise the page [sourceUrl] finds. */
    suspend fun downloadSource(track: Track): String {
        if (track.source == Source.BANDCAMP) {
            (cache[track.id]?.takeIf { it.expiresAt > System.currentTimeMillis() }?.value ?: bandcamp(track))?.let { return it.url }
        }
        return sourceUrl(track)
    }

    /**
     * The page yt-dlp should read for [track]: its own stream, or for a
     * catalogue track the recording it was matched to (found once, then
     * remembered).
     */
    suspend fun sourceUrl(track: Track): String {
        when (track.source) {
            // The original file, with the login (yt-dlp makes its own requests).
            Source.NAVIDROME -> return server().let { it.authenticate(it.downloadUrl(songId(track))) }
            Source.PHONE -> throw IOException("“${track.title}” is already on this phone.")
            else -> Unit
        }
        track.streamUrl?.let { return it }
        library.entity(track.id)?.matchedUrl?.let { return it }
        track.matchUrl?.let {
            library.setMatchedUrl(track.id, it)
            return it
        }
        val match = catalog.match(track)?.streamUrl
            ?: throw IOException("Couldn't find “${track.title}” by ${track.artist} on YouTube Music.")
        library.setMatchedUrl(track.id, match)
        return match
    }

    /** Forget the recording a catalogue track was matched to, to search again. */
    suspend fun rematch(trackId: String) {
        library.setMatchedUrl(trackId, null)
        invalidate(trackId)
    }

    companion object {
        private const val TAG = "KultrDL"

        /** How YouTube answers a stream link it won't serve. */
        private val REFUSED = setOf(401, 403, 410)

        fun pickStream(json: JsonElement): Resolved.Remote? {
            val chosen: JsonElement = json.at("requested_formats").list
                .firstOrNull { it.at("vcodec").str == "none" || it.at("acodec").str.let { a -> a != null && a != "none" } }
                ?: json
            val url = chosen.at("url").str ?: json.at("url").str ?: return null
            val headers = (chosen.at("http_headers") as? JsonObject ?: json.at("http_headers") as? JsonObject)
                ?.mapNotNull { (k, v) -> v.str?.let { k to it } }
                ?.toMap()
                .orEmpty()
            val protocol = (chosen.at("protocol").str ?: json.at("protocol").str).orEmpty()
            val availableAt = (chosen.at("available_at").long ?: json.at("available_at").long)?.takeIf { it > 0 }
            return Resolved.Remote(url, headers, hls = protocol.startsWith("m3u8") || url.contains(".m3u8"), availableAt = availableAt)
        }

        /** Stream links carry their expiry; stop using them ten minutes before. */
        fun expiry(url: String): Long {
            val now = System.currentTimeMillis()
            val expire = Regex("[?&/]expire[=/](\\d+)").find(url)?.groupValues?.get(1)?.toLongOrNull()
                // Bandcamp's streams say when they expire in "ts".
                ?: Regex("[?&]ts=(\\d{10})").find(url)?.takeIf { "bcbits.com" in url }?.groupValues?.get(1)?.toLongOrNull()
            return if (expire != null) {
                minOf(expire * 1000 - 10 * 60_000, now + 4 * 3600_000L).coerceAtLeast(now + 60_000)
            } else {
                now + 20 * 60_000
            }
        }
    }
}
