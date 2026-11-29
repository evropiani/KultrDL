package app.kultr.dl.engine

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import app.kultr.dl.core.sources.BandcampBrowser
import java.io.ByteArrayInputStream
import java.io.IOException
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive

/**
 * Reads Bandcamp in a WebView that is never shown. Bandcamp answers requests
 * that don't come from a browser (yt-dlp's included) with a challenge page,
 * and lets a WebView through: it connects the way Chrome does. Only the page
 * itself loads; its pictures, styles and scripts from elsewhere are left out.
 */
class BandcampWeb(context: Context) : BandcampBrowser {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val mutex = Mutex()
    private var view: WebView? = null

    private var loadError: String? = null

    private val dispose = Runnable {
        view?.destroy()
        view = null
    }

    override suspend fun page(url: String): BandcampBrowser.Page? = use(PAGE_TIMEOUT) { web ->
        val start = System.currentTimeMillis()
        readPage(web, url).also { Log.i(TAG, "Bandcamp: read $url in ${System.currentTimeMillis() - start} ms${if (it == null) ", no music on it" else ""}") }
    }

    override suspend fun search(bodies: List<String>): List<String> = use(SEARCH_TIMEOUT) { web ->
        val start = System.currentTimeMillis()
        askSearch(web, bodies).also { Log.i(TAG, "Bandcamp: searched in ${System.currentTimeMillis() - start} ms") }
    }

    private suspend fun readPage(web: WebView, url: String): BandcampBrowser.Page? {
        open(web, url)
        var settled = 0
        while (true) {
            val state = current(web, READ_PAGE)
            val tralbum = state?.get("tralbum")?.jsonPrimitive?.contentOrNull
            if (tralbum != null) {
                return BandcampBrowser.Page(
                    state["url"]?.jsonPrimitive?.contentOrNull ?: url,
                    tralbum,
                    state["embed"]?.jsonPrimitive?.contentOrNull,
                )
            }
            loadError?.let { throw IOException("Bandcamp didn't load: $it") }
            // A page that has finished loading, isn't a challenge and still has no music has none.
            settled = if (state?.get("settled")?.jsonPrimitive?.contentOrNull == "true") settled + 1 else 0
            if (settled >= 6) return null
            delay(POLL_MS)
        }
    }

    private suspend fun askSearch(web: WebView, bodies: List<String>): List<String> {
        // Asked from bandcamp.com itself, as Bandcamp's own search box asks.
        val here = current(web, READ_HOST)?.get("host")?.jsonPrimitive?.contentOrNull
        if (here != "bandcamp.com") open(web, SEARCH_PAGE)
        while (current(web, READ_HOST)?.get("ready")?.jsonPrimitive?.contentOrNull != "true") {
            loadError?.let { throw IOException("Bandcamp didn't load: $it") }
            delay(POLL_MS)
        }
        evaluate(web, startSearch(bodies))
        while (true) {
            val answer = evaluate(web, "window.__kultrSearch || null") as? JsonObject
            if (answer != null) {
                answer["error"]?.jsonPrimitive?.contentOrNull?.let { throw IOException("Bandcamp's search failed: $it") }
                return answer["bodies"]?.jsonArray?.map { it.jsonPrimitive.content } ?: throw IOException("Bandcamp's search sent nothing back.")
            }
            delay(POLL_MS)
        }
    }

    /** Runs [block] with the WebView, one request at a time, on the main thread it lives on. */
    private suspend fun <T> use(timeoutMs: Long, block: suspend (WebView) -> T): T = mutex.withLock {
        withContext(Dispatchers.Main) {
            main.removeCallbacks(dispose)
            try {
                // A timeout is an ordinary failure here, not the caller being cancelled.
                val result = withTimeoutOrNull(timeoutMs) { Result.success(block(webView())) }
                    ?: throw IOException("Bandcamp took too long to answer.")
                result.getOrThrow()
            } finally {
                // Freed again after a while unused.
                main.postDelayed(dispose, IDLE_MS)
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun webView(): WebView = view ?: try {
        WebView(app).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.loadsImagesAutomatically = false
            settings.blockNetworkImage = true
            settings.cacheMode = WebSettings.LOAD_NO_CACHE
            // The phone's Chrome, without the "this is an app" mark.
            settings.userAgentString = WebSettings.getDefaultUserAgent(app).replace("; wv)", ")")
            webViewClient = Client()
        }.also { view = it }
    } catch (e: Exception) {
        // A phone without a working WebView (it can be switched off, or be updating).
        throw IOException("Android's WebView isn't available: ${e.message}", e)
    }

    /** Loads [url], marking the page before it, so nothing is read from that one by mistake. */
    private suspend fun open(web: WebView, url: String) {
        evaluate(web, "window.__kultrStale = true; null")
        loadError = null
        web.loadUrl(url)
    }

    private inner class Client : WebViewClient() {
        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (request.isForMainFrame) loadError = error.description?.toString() ?: "error ${error.errorCode}"
        }

        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            if (request.isForMainFrame) return null
            val host = request.url.host.orEmpty()
            // Bandcamp's own host (its challenge, its search) loads; everything else on the page doesn't.
            return if (host == "bandcamp.com" || host.endsWith(".bandcamp.com")) null else empty()
        }
    }

    /** [script]'s answer (a JSON object) from the page asked for; null while the page before it is still there. */
    private suspend fun current(web: WebView, script: String): JsonObject? =
        (evaluate(web, script) as? JsonObject)?.takeIf { it["stale"]?.jsonPrimitive?.contentOrNull != "true" }

    /** The value of [script] in the page, as JSON. */
    private suspend fun evaluate(web: WebView, script: String): JsonElement? {
        val raw = suspendCancellableCoroutine { cont -> web.evaluateJavascript(script) { cont.resume(it) } }
        val value = runCatching { Json.parseToJsonElement(raw ?: "null") }.getOrNull() ?: return null
        // Objects come back as JSON text inside a string.
        val text = (value as? JsonPrimitive)?.takeIf { it.isString }?.content
        return if (text != null && (text.startsWith("{") || text.startsWith("["))) runCatching { Json.parseToJsonElement(text) }.getOrDefault(value) else value
    }

    private fun startSearch(bodies: List<String>): String {
        val list = JsonArray(bodies.map(::JsonPrimitive)).toString()
        return """
            window.__kultrSearch = null;
            Promise.all($list.map(function (body) {
                return fetch('/api/bcsearch_public_api/1/autocomplete_elastic', {
                    method: 'POST', headers: { 'Content-Type': 'application/json' }, body: body
                }).then(function (r) {
                    if (!r.ok) throw new Error('HTTP ' + r.status);
                    return r.text();
                });
            })).then(function (b) { window.__kultrSearch = JSON.stringify({ bodies: b }); })
              .catch(function (e) { window.__kultrSearch = JSON.stringify({ error: String(e) }); });
            null;
        """.trimIndent()
    }

    companion object {
        private const val TAG = "KultrDL"
        private const val POLL_MS = 300L
        private const val PAGE_TIMEOUT = 30_000L
        private const val SEARCH_TIMEOUT = 25_000L
        private const val IDLE_MS = 120_000L

        /** A tiny page on bandcamp.com to search from. */
        private const val SEARCH_PAGE = "https://bandcamp.com/robots.txt"

        private val READ_PAGE = """
            (function () {
                var t = document.querySelector('[data-tralbum]');
                var e = document.querySelector('[data-embed]');
                return JSON.stringify({
                    url: location.href,
                    tralbum: t ? t.getAttribute('data-tralbum') : null,
                    embed: e ? e.getAttribute('data-embed') : null,
                    settled: document.readyState === 'complete' && !t && !/challenge/i.test(document.title),
                    stale: window.__kultrStale === true
                });
            })()
        """.trimIndent()

        private val READ_HOST = """
            JSON.stringify({ host: location.host, ready: document.readyState === 'complete', stale: window.__kultrStale === true })
        """.trimIndent()

        private fun empty() = WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
    }
}
