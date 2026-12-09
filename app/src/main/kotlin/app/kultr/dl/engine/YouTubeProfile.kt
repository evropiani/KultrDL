package app.kultr.dl.engine

import kotlinx.serialization.Serializable

/**
 * Ways of asking YouTube for a stream: the player clients yt-dlp knows,
 * in the order KultrDL tries them, as yt-dlp lists them (2026.12). YouTube
 * refuses some clients on some networks (HTTP 403 on the stream itself),
 * so when one is refused KultrDL tries the next and remembers the one
 * that works.
 *
 * The Vision Pro app comes first: it needs none of YouTube's JavaScript,
 * so yt-dlp doesn't have to fetch the player and solve its challenge
 * before the song can start, and it gives AAC files. Then YouTube's iPhone
 * app for creators (also without JavaScript), then yt-dlp's own choice
 * (the Samsung TV and Vision Pro clients, with the challenge solver), then
 * the TV and embedded players. The Android VR and iPhone YouTube clients
 * are left out: YouTube refuses their file links without a proof-of-origin
 * token. A yt-dlp too old to know a client uses its own choice instead.
 *
 * Settings keep a profile by name; a name that's gone reads as [VISIONOS].
 */
@Serializable
enum class YouTubeProfile(val label: String, val args: List<String>) {
    VISIONOS("visionOS client", client("visionos", files = true)),
    IOS_PRODUCER("YouTube Create client", client("ios_producer", files = true)),
    DEFAULT("Automatic", emptyList()),
    TV("TV client", client("tv")),
    TV_DOWNGRADED("Older TV client", client("tv_downgraded")),
    EMBEDDED("Embedded player", client("web_embedded")),
    DEFAULT_IPV4("Automatic, IPv4 only", listOf("--force-ipv4")),
    TV_IPV4("TV client, IPv4 only", listOf("--force-ipv4") + client("tv")),
    ;

    /** The profiles to try, starting with [first]. */
    fun order(): List<YouTubeProfile> = listOf(this) + entries.filter { it != this }

    companion object {
        /**
         * yt-dlp's options for one player client. [files]: the client gives
         * plain files, so the HLS and DASH manifests (only needed for live
         * streams) aren't fetched at all.
         */
        private fun client(name: String, files: Boolean = false): List<String> =
            listOf("--extractor-args", "youtube:player_client=$name" + if (files) ";skip=hls,dash" else "")

        fun isYouTube(url: String): Boolean {
            val host = runCatching { java.net.URI(url).host.orEmpty().lowercase() }.getOrDefault("")
            return host.endsWith("youtube.com") || host == "youtu.be" || host.endsWith("youtube-nocookie.com")
        }

        /** YouTube refused the stream (rather than the video being gone or the network down). */
        fun isForbidden(error: Throwable?): Boolean {
            var e = error
            while (e != null) {
                val message = e.message.orEmpty()
                if ("HTTP Error 403" in message || "403: Forbidden" in message || "Response code: 403" in message) return true
                if (e is androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException && e.responseCode == 403) return true
                e = e.cause.takeIf { it !== e }
            }
            return false
        }

        /**
         * This client got no usable stream from YouTube, where another one
         * might: refused (403), asked to sign in, or no audio among its
         * formats. Not when the video itself is gone, private or blocked.
         */
        fun clientFailed(error: Throwable?): Boolean {
            if (isForbidden(error)) return true
            if (isGone(error)) return false
            return mentions(error, CLIENT)
        }

        /** The video itself is gone, private or blocked: no client will get it. */
        fun isGone(error: Throwable?): Boolean = mentions(error, GONE)

        private fun mentions(error: Throwable?, phrases: List<String>): Boolean {
            var e = error
            while (e != null) {
                val message = e.message.orEmpty()
                if (phrases.any { it in message }) return true
                e = e.cause.takeIf { it !== e }
            }
            return false
        }

        private val CLIENT = listOf(
            "Requested format is not available",
            "No video formats found",
            "Only images are available",
            "Sign in to confirm",
            "Failed to extract any player response",
            "This video is not available on this app",
            "No audio stream found",
        )

        private val GONE = listOf(
            "Private video",
            "This video has been removed",
            "account associated with this video has been terminated",
            "not available in your country",
            "who has blocked it",
            "copyright",
        )
    }
}
