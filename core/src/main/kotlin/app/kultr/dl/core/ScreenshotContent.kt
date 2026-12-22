package app.kultr.dl.core

import app.kultr.dl.core.discover.ArtistRef
import app.kultr.dl.core.model.SearchResults
import app.kultr.dl.core.model.Track
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * For CI's screenshots only: the debug build's screenshot receiver sets
 * [artists] (all of them share their music under Creative Commons
 * Attribution), and search results and the charts then keep only their
 * music. Release builds never set it, so nothing changes there.
 */
object ScreenshotContent {
    private val only = MutableStateFlow<List<String>?>(null)

    /** The artists, for screens that load before CI sets them. */
    val artistsFlow: StateFlow<List<String>?> = only

    var artists: List<String>?
        get() = only.value
        set(value) { only.value = value }

    private fun allows(name: String?): Boolean {
        val only = artists ?: return true
        val lower = name?.lowercase() ?: return false
        return only.any { lower.contains(it.lowercase()) }
    }

    fun filter(results: SearchResults): SearchResults {
        if (artists == null) return results
        return SearchResults(results.tracks.filter { allows(it.artist) }, results.collections.filter { allows(it.subtitle) })
    }

    fun filterArtists(artists: List<ArtistRef>): List<ArtistRef> = artists.filter { allows(it.name) }

    fun filter(tracks: List<Track>): List<Track> =
        if (artists == null) tracks else tracks.filter { allows(it.artist) }
}
