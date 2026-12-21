package app.kultr.dl.ui

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExperimentalAnimationApi
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.kultr.dl.core.util.Announcement
import app.kultr.dl.ui.theme.Kultr
import app.kultr.dl.ui.theme.LocalReduceMotion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

/**
 * Reads the announcements (evropiani.com/announcements.json, or kultr.cc's
 * copy when that can't answer) when the app opens and whenever it comes back,
 * at most every ten minutes, and puts the first one for this app that hasn't
 * been closed on screen. Closing it, or following its link, keeps its id on
 * the phone so it never shows again; the next one follows. Offline, or with a
 * broken file, nothing happens. Debug builds (the CI emulator screenshots)
 * don't ask.
 */
class AnnouncementCenter(context: Context, private val app: String) {
    private val context = context.applicationContext
    private val prefs = this.context.getSharedPreferences("announcements", Context.MODE_PRIVATE)
    private val shown = MutableStateFlow<Announcement?>(null)

    /** The one on screen. */
    val current: StateFlow<Announcement?> = shown.asStateFlow()
    private var waiting = emptyList<Announcement>()
    private var checkedAt = 0L
    private var checking = false

    private val enabled = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) == 0

    private val version: String =
        runCatching { this.context.packageManager.getPackageInfo(this.context.packageName, 0).versionName }.getOrNull() ?: "0"

    private var closed: Set<String>
        get() = prefs.getStringSet(KEY_CLOSED, null).orEmpty()
        set(value) = prefs.edit { putStringSet(KEY_CLOSED, value) }

    /** Called on the main thread. */
    suspend fun check() {
        if (!enabled || checking) return
        if (checkedAt != 0L && System.currentTimeMillis() - checkedAt < 10 * 60_000L) return
        checking = true
        try {
            val all = withContext(Dispatchers.IO) { Announcement.load(get = ::download) } ?: return
            checkedAt = System.currentTimeMillis()
            waiting = Announcement.waiting(all, closed, app, "android", version)
            // The one on screen stays (with any new wording) while it is still in the file.
            val now = shown.value
            shown.value = waiting.firstOrNull { it.id == now?.id } ?: waiting.firstOrNull()
        } finally {
            checking = false
        }
    }

    /** The file at [address], or null when it can't be reached or answers with an error. */
    private fun download(address: String): String? = runCatching {
        val connection = URL(address).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 15_000
            connection.readTimeout = 15_000
            connection.useCaches = false
            if (connection.responseCode != 200) null else connection.inputStream.use { it.readBytes().decodeToString() }
        } finally {
            connection.disconnect()
        }
    }.getOrNull()

    /** Closes the one on screen for good; the next one follows once it has faded out. */
    suspend fun close() {
        val item = shown.value ?: return
        closed = closed + item.id
        waiting = waiting.filter { it.id != item.id }
        shown.value = null
        if (waiting.isEmpty()) return
        delay(450)
        if (shown.value == null) shown.value = waiting.firstOrNull()
    }

    fun openLink(item: Announcement) {
        val link = item.link ?: return
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, link.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    private companion object {
        const val KEY_CLOSED = "closed"
    }
}

/** Announcements for [app], as a card over everything, in the app's colours with a quick fade. */
@OptIn(ExperimentalAnimationApi::class)
@Composable
fun AnnouncementLayer(app: String) {
    val context = LocalContext.current
    val center = remember { AnnouncementCenter(context, app) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { center.check() }
    }
    val current by center.current.collectAsState()
    // Keeps the card's text while it fades out.
    var last by remember { mutableStateOf<Announcement?>(null) }
    LaunchedEffect(current) { current?.let { last = it } }
    val item = current ?: last
    val scope = rememberCoroutineScope()
    val close: () -> Unit = { scope.launch { center.close() } }
    val reduceMotion = LocalReduceMotion.current
    val fade = tween<Float>(250)

    BackHandler(enabled = current != null, onBack = close)
    AnimatedVisibility(
        visible = current != null,
        enter = fadeIn(fade),
        exit = fadeOut(fade),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.4f))
                // Nothing behind the card reacts while it is up.
                .pointerInput(Unit) { detectTapGestures { } },
            contentAlignment = Alignment.Center,
        ) {
            if (item != null) {
                AnnouncementCard(
                    item = item,
                    modifier = if (reduceMotion) Modifier else Modifier.animateEnterExit(
                        enter = scaleIn(tween(250), initialScale = 0.96f),
                        exit = scaleOut(tween(250), targetScale = 0.96f),
                    ),
                    open = {
                        center.openLink(item)
                        close()
                    },
                    close = close,
                )
            }
        }
    }
}

@Composable
private fun AnnouncementCard(item: Announcement, modifier: Modifier, open: () -> Unit, close: () -> Unit) {
    val colors = Kultr.colors
    val shape = RoundedCornerShape(Kultr.radii.lg)
    Column(
        modifier
            .padding(horizontal = 24.dp, vertical = 48.dp)
            .widthIn(max = 400.dp)
            .fillMaxWidth()
            .shadow(24.dp, shape)
            .clip(shape)
            .background(colors.elevated)
            .padding(22.dp),
    ) {
        // A long text scrolls inside the card instead of pushing the buttons away.
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
            Text(item.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = colors.ink)
            if (item.body.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text(item.body, style = MaterialTheme.typography.bodyMedium, color = colors.ink2)
            }
        }
        Spacer(Modifier.height(20.dp))
        if (item.link != null) {
            FilledButton(item.button ?: "Open", colors.accent, colors.onAccent, open)
            Text(
                "Close",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = colors.ink2,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .padding(top = 4.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(50))
                    .clickable(onClick = close)
                    .heightIn(min = 44.dp)
                    .padding(vertical = 12.dp),
            )
        } else {
            FilledButton("OK", colors.accent, colors.onAccent, close)
        }
    }
}

@Composable
private fun FilledButton(label: String, background: Color, content: Color, onClick: () -> Unit) {
    Box(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 50.dp)
            .clip(RoundedCornerShape(50))
            .background(background)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = content, textAlign = TextAlign.Center)
    }
}
