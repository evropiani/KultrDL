package app.kultr.dl

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import app.kultr.dl.core.ScreenshotContent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File

/**
 * CI's screenshots (.github/screenshots/run.sh), started with adb, one step
 * at a time: "only" keeps search results to the given artists (all of them
 * Creative Commons Attribution), "play" searches and plays the first track.
 * Each step writes files/kultrdl-shot-done ("ok" or what went wrong).
 */
class ScreenshotDriver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val step = intent.getStringExtra("step") ?: return
        val arg = intent.getStringExtra("arg").orEmpty()
        val graph = KultrDLApp.graph
        val waiting = goAsync()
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
                    else -> "unknown step $step"
                }
            }.getOrElse { it.toString() } ?: "ok"
            Log.i("KultrDLShots", "$step $arg: $note")
            File(context.filesDir, "kultrdl-shot-done").writeText(note)
            waiting.finish()
        }
    }
}
