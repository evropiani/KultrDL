package app.kultr.dl.core.links

import app.kultr.dl.core.model.Source
import app.kultr.dl.core.model.Track
import app.kultr.dl.core.sources.Subsonic

/**
 * The links in a backup file. A backup may come from anyone, and is passed
 * around: on the way out it doesn't say where the user's Navidrome is, and
 * on the way in only ordinary web links are taken.
 */
object BackupLinks {
    private const val PHONE = "content://media/"

    /** [track] as it is written into a backup: a song on Navidrome without the server's address. */
    fun outgoing(track: Track): Track = if (track.source != Source.NAVIDROME) {
        track
    } else {
        track.copy(artworkUrl = outgoingCover(track.artworkUrl), pageUrl = null, streamUrl = Subsonic.withoutServer(track.streamUrl), matchUrl = null)
    }

    fun outgoingCover(url: String?): String? = if (Subsonic.isCover(url)) Subsonic.withoutServer(url) else url

    /** [track] from a backup, with every link that isn't one left out. */
    fun incoming(track: Track): Track {
        val clean = track.copy(artworkUrl = cover(track.artworkUrl), pageUrl = web(track.pageUrl), streamUrl = web(track.streamUrl), matchUrl = web(track.matchUrl))
        return when (track.source) {
            Source.NAVIDROME -> outgoing(clean)
            Source.PHONE -> clean.copy(streamUrl = phone(track.streamUrl))
            else -> clean
        }
    }

    fun web(url: String?): String? = url?.takeIf(Links::isWeb)

    fun cover(url: String?): String? = web(url)?.let(::outgoingCover) ?: phone(url)

    private fun phone(url: String?): String? = url?.takeIf { it.startsWith(PHONE) && ".." !in it }
}
