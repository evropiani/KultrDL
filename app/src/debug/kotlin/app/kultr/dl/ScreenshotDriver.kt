package app.kultr.dl

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import app.kultr.dl.core.ScreenshotContent
import app.kultr.dl.engine.ReleaseDownload
import app.kultr.dl.ui.components.page
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/**
 * CI's screenshots (.github/screenshots/run.sh), started with adb, one step
 * at a time: "only" keeps search results to the given artists (all of them
 * Creative Commons Attribution), "play" searches and plays the first track,
 * "follow" follows the given artists and asks for their releases, "fetch"
 * downloads the newest one with its button and waits for it.
 * Each step writes files/kultrdl-shot-done ("ok" or what went wrong).
 */
class ScreenshotDriver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val step = intent.getStringExtra("step") ?: return
        val arg = intent.getStringExtra("arg").orEmpty()
        val graph = KultrDLApp.graph
        CoroutineScope(Dispatchers.Main).launch {
            val note = runCatching {
                when (step) {
                    "only" -> {
                        ScreenshotContent.artists = arg.split("|").map { it.trim() }.filter { it.isNotEmpty() }
                        null
                    }
                    "play" -> {
                        val tracks = graph.catalog.search(graph.settings.settings.value.searchSource, arg).tracks
                        if (tracks.isEmpty()) "nothing found for $arg" else {
                            graph.player.play(tracks, 0)
                            null
                        }
                    }
                    "follow" -> {
                        // Three months, so that there is something to show whenever this runs.
                        graph.settings.update { it.copy(releaseWindowDays = 90) }
                        val found = arg.split("|").mapNotNull { graph.follows.find(it.trim()) }
                        found.forEach(graph.follows::follow)
                        graph.follows.check(force = true)
                        val releases = graph.follows.releases.value
                        "ok, following ${found.size}, ${releases.size} new releases: " + releases.take(5).joinToString { "${it.artist} – ${it.collection.title} (${it.collection.releaseDate})" }
                    }
                    "fetch" -> {
                        val follows = graph.follows
                        val release = follows.releases.first { it.isNotEmpty() }.let { all -> (all.firstOrNull { it.reason != "Album" } ?: all.first()).page() }
                        val songs = follows.songs(listOf(release))
                        graph.downloads.enqueue(songs, graph.settings.settings.value.download, null)
                        val state = withTimeoutOrNull(150_000) { follows.progress.first { it[release.id] == ReleaseDownload.Done } }
                        "ok, ${release.title}: ${songs.size} songs, " + if (state != null) "downloaded" else "still ${follows.state(release.id)}"
                    }
                    else -> "unknown step $step"
                }
            }.getOrElse { it.toString() } ?: "ok"
            Log.i("KultrDLShots", "$step $arg: $note")
            File(context.filesDir, "kultrdl-shot-done").writeText(note)
        }
    }
}
