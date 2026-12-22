package app.kultr.dl.engine

import android.content.Context
import android.util.Log
import androidx.core.content.edit
import app.kultr.dl.BuildConfig
import app.kultr.dl.data.describe as reason
import app.kultr.dl.core.links.LinkTarget
import app.kultr.dl.core.links.Links
import app.kultr.dl.core.links.YtDlpJson
import app.kultr.dl.core.model.LinkResult
import app.kultr.dl.core.model.MediaExtractor
import app.kultr.dl.core.model.Track
import app.kultr.dl.core.sources.Subsonic
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLException
import com.yausername.youtubedl_android.YoutubeDLRequest
import com.yausername.youtubedl_android.YoutubeDLResponse
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * yt-dlp with its own Python, QuickJS and ffmpeg (youtubedl-android).
 * Everything that reads a streaming site goes through here: finding the
 * audio stream to play, downloading and converting, and reading links.
 * yt-dlp can update itself, so a site change is fixed without a new app.
 */
class YtDlp(private val context: Context, private val scope: CoroutineScope) : MediaExtractor {
    sealed interface Status {
        data object Starting : Status
        data class Ready(val version: String?) : Status
        data class Failed(val message: String) : Status
    }

    private val permits = Semaphore(PARALLEL)
    private val updateLock = Mutex()
    private val initLock = Mutex()
    @Volatile private var initialised = false
    private val state = MutableStateFlow<Status>(Status.Starting)
    val status: StateFlow<Status> = state

    /** Unpack Python, yt-dlp and ffmpeg in the background (the first launch takes a while). */
    fun start() {
        scope.launch(Dispatchers.IO) {
            runCatching { ensureReady() }
            if (initialised) selfCheck()
        }
    }

    /**
     * Initialise once; after a failure the next call tries again, so a
     * problem that has gone away (storage was full, say) doesn't need a restart.
     */
    private suspend fun ensureReady() {
        if (initialised) return
        initLock.withLock {
            if (initialised) return
            try {
                state.value = Status.Starting
                YoutubeDL.getInstance().init(context)
                FFmpeg.getInstance().init(context)
                initialised = true
                state.value = Status.Ready(version())
                Log.i(TAG, "yt-dlp unpacked, version ${version()}")
            } catch (e: Throwable) {
                Log.e(TAG, "yt-dlp failed to start", e)
                state.value = Status.Failed(reason(e))
                throw IOException("The download engine couldn't start: ${reason(e)}", e)
            }
        }
    }

    /**
     * Runs yt-dlp once as the app opens. After an install or update that
     * shows a broken engine in Settings (and in the log) straight away
     * rather than at the first song; on any other launch it reads Python
     * and yt-dlp from storage once, so the first song doesn't wait for that.
     */
    private suspend fun selfCheck() {
        val prefs = context.getSharedPreferences("kultrdl.engine", Context.MODE_PRIVATE)
        val build = BuildConfig.VERSION_CODE
        val checked = prefs.getInt("checkedBuild", -1) == build
        try {
            val out = execute(listOf("--version")).out.trim()
            if (!checked) Log.i(TAG, "yt-dlp runs: $out")
            prefs.edit { putInt("checkedBuild", build) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (checked) return
            Log.e(TAG, "yt-dlp doesn't run", e)
            state.value = Status.Failed(reason(e))
        }
    }

    fun version(): String? = runCatching {
        YoutubeDL.getInstance().versionName(context) ?: YoutubeDL.getInstance().version(context)
    }.getOrNull()

    private val cacheDir: File get() = File(context.cacheDir, "yt-dlp").apply { mkdirs() }

    /**
     * Run yt-dlp with these [options] for [target], a web link. It goes behind
     * "--", and anything that isn't a link is refused: a saved song's link can
     * come from someone else's backup, and yt-dlp would follow one that is
     * really an option. Cancelling the coroutine stops the process.
     */
    suspend fun run(
        options: List<String>,
        target: String,
        processId: String = UUID.randomUUID().toString(),
        warnings: Boolean = false,
        progress: ((Float, Long, String) -> Unit)? = null,
    ): YoutubeDLResponse {
        if (!Links.isWeb(target)) throw IOException("That isn't a web link, so it can't be opened.")
        return execute(options + "--" + target, processId, warnings, progress)
    }

    private suspend fun execute(
        args: List<String>,
        processId: String = UUID.randomUUID().toString(),
        warnings: Boolean = false,
        progress: ((Float, Long, String) -> Unit)? = null,
    ): YoutubeDLResponse = withContext(Dispatchers.IO) {
        ensureReady()
        permits.withPermit {
            val request = YoutubeDLRequest(emptyList<String>())
            val quiet = if (warnings) emptyList() else listOf("--no-warnings")
            request.addCommands(listOf("--cache-dir", cacheDir.absolutePath, "--socket-timeout", "20") + quiet + args)
            try {
                runInterruptible { YoutubeDL.getInstance().execute(request, processId, progress) }
            } catch (e: YoutubeDLException) {
                // The login in a Navidrome address belongs neither in the log nor in a message.
                val message = Subsonic.redact(e.message.orEmpty())
                Log.w(TAG, "yt-dlp failed: ${Subsonic.redact(args.dropWhile { it != "--" }.drop(1).joinToString(" "))}")
                message.lines().filter { it.isNotBlank() }.takeLast(60).forEach { Log.w(TAG, "  $it") }
                throw if (message == e.message) e else YoutubeDLException(message)
            } catch (e: CancellationException) {
                cancel(processId)
                throw e
            } catch (e: InterruptedException) {
                cancel(processId)
                throw CancellationException("Stopped")
            }
        }
    }

    fun cancel(processId: String) {
        runCatching { YoutubeDL.getInstance().destroyProcessById(processId) }
    }

    /** yt-dlp's JSON description of one link. */
    suspend fun describe(url: String, vararg options: String): String =
        run(listOf("-J", "--no-playlist", *options), url).out

    override suspend fun search(prefix: String, query: String, limit: Int): List<Track> {
        val out = execute(listOf("-J", "--flat-playlist", "--", "$prefix$limit:$query")).out
        return YtDlpJson.parseSearch(out)
    }

    override suspend fun extract(url: String): LinkResult? {
        // A video opened from inside a playlist or mix is just that video.
        val single = Links.classify(url).kind == LinkTarget.Kind.TRACK
        val mode = if (single) listOf("--no-playlist") else listOf("--flat-playlist", "--playlist-end", "500")
        val out = run(listOf("-J") + mode, url).out
        return YtDlpJson.parse(out)
    }

    /** Fetch the newest yt-dlp release. Returns the version now installed. */
    suspend fun update(): String? = withContext(Dispatchers.IO) {
        ensureReady()
        updateLock.withLock {
            // The update rewrites yt-dlp in place: a process still reading it would fail
            // ("bad local file header"). Take every permit, so it runs alone.
            var held = 0
            try {
                repeat(PARALLEL) {
                    permits.acquire()
                    held++
                }
                YoutubeDL.getInstance().updateYoutubeDL(context, YoutubeDL.UpdateChannel._STABLE)
            } finally {
                repeat(held) { permits.release() }
            }
        }
        version().also { state.value = Status.Ready(it) }
    }

    private companion object {
        const val TAG = "KultrDL"
        const val PARALLEL = 3
    }
}
