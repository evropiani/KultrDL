package app.kultr.dl

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.util.Log
import app.kultr.dl.engine.DownloadWorker
import app.kultr.dl.engine.Recommender
import app.kultr.dl.engine.YtDlp
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class KultrDLApp : Application(), SingletonImageLoader.Factory {
    override fun onCreate() {
        super.onCreate()
        graph = AppGraph(this)
        createChannels()
        graph.ytDlp.start()
        graph.downloads.recover()
        keepEngineFresh()
        graph.recommender.schedule()
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .components { add(OkHttpNetworkFetcherFactory(callFactory = { graph.okHttp })) }
            .crossfade(true)
            .build()

    private fun createChannels() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(
            NotificationChannel(DownloadWorker.CHANNEL, getString(R.string.channel_downloads), NotificationManager.IMPORTANCE_LOW),
        )
        manager.createNotificationChannel(
            NotificationChannel(Recommender.CHANNEL, getString(R.string.channel_releases), NotificationManager.IMPORTANCE_DEFAULT),
        )
    }

    /**
     * YouTube changes often; a day-old yt-dlp is checked against the newest
     * release, for as long as the app runs. A check that failed (offline,
     * mostly) doesn't count: it is tried again before the day is over.
     */
    private fun keepEngineFresh() {
        graph.scope.launch {
            graph.ytDlp.status.first { it !is YtDlp.Status.Starting }
            delay(8_000)
            while (true) {
                val settings = graph.settings.settings.value
                val now = System.currentTimeMillis()
                if (settings.autoUpdateEngine && now - settings.lastEngineCheck >= 24 * 3600_000L) {
                    try {
                        Log.i("KultrDL", "yt-dlp is now ${graph.ytDlp.update()}")
                        graph.settings.update { it.copy(lastEngineCheck = now) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w("KultrDL", "yt-dlp update failed", e)
                    }
                }
                delay(30 * 60_000L)
            }
        }
    }

    companion object {
        lateinit var graph: AppGraph
            private set
    }
}
