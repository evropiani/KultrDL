package app.kultr.dl.core

import app.kultr.dl.core.model.SearchResults

/**
 * For CI's screenshots only: the debug build's screenshot receiver sets
 * [artists] (all of them share their music under Creative Commons
 * Attribution), and search results then keep only their music. Release
 * builds never set it, so nothing changes there.
 */
object ScreenshotContent {
    @Volatile
    var artists: List<String>? = null

    private fun allows(name: String?): Boolean {
        val only = artists ?: return true
        val lower = name?.lowercase() ?: return false
        return only.any { lower.contains(it.lowercase()) }
    }

    fun filter(results: SearchResults): SearchResults {
        if (artists == null) return results
        return SearchResults(results.tracks.filter { allows(it.artist) }, results.collections.filter { allows(it.subtitle) })
    }
}
