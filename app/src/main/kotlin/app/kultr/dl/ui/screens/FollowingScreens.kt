package app.kultr.dl.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.kultr.dl.core.discover.ArtistRef
import app.kultr.dl.core.discover.Discography
import app.kultr.dl.core.discover.Following
import app.kultr.dl.core.discover.Pick
import app.kultr.dl.core.model.Collection
import app.kultr.dl.core.util.Format
import app.kultr.dl.data.describe
import app.kultr.dl.engine.ReleaseDownload
import app.kultr.dl.ui.ArtistCache
import app.kultr.dl.ui.LocalActions
import app.kultr.dl.ui.Routes
import app.kultr.dl.ui.chromePadding
import app.kultr.dl.ui.components.ArtistRow
import app.kultr.dl.ui.components.ArtworkFill
import app.kultr.dl.ui.components.EmptyState
import app.kultr.dl.ui.components.Eyebrow
import app.kultr.dl.ui.components.FollowButton
import app.kultr.dl.ui.components.Loading
import app.kultr.dl.ui.components.LocalReleaseDownloads
import app.kultr.dl.ui.components.PickCard
import app.kultr.dl.ui.components.Pill
import app.kultr.dl.ui.components.ReleaseRow
import app.kultr.dl.ui.components.SectionHeader
import app.kultr.dl.ui.components.Shelf
import app.kultr.dl.ui.components.fansLine
import app.kultr.dl.ui.components.page
import app.kultr.dl.ui.theme.Kultr
import kotlinx.coroutines.CancellationException

/** "From artists you follow" on Home, above the suggestions: only there when they released something lately. */
@Composable
fun FollowedReleases(releases: List<Pick>) {
    val actions = LocalActions.current
    Column(Modifier.fillMaxWidth()) {
        SectionHeader("From artists you follow", action = {
            TextButton(onClick = { actions.navigate(Routes.library(LibraryTab.FOLLOWING.name)) }) { Text("See all") }
        })
        Shelf(releases.take(30), key = { it.key }) { _, pick, modifier ->
            PickCard(pick, onClick = { actions.openCollection(pick.page()) }, modifier = modifier, showDate = true, download = true)
        }
    }
}

/** Library → Following: new releases to download with one tap, and the artists followed. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FollowingTab() {
    val actions = LocalActions.current
    val follows = actions.graph.follows
    val artists by follows.artists.collectAsStateWithLifecycle()
    val releases by follows.releases.collectAsStateWithLifecycle()
    val checking by follows.checking.collectAsStateWithLifecycle()
    val failed by follows.failed.collectAsStateWithLifecycle()
    val feed by actions.graph.recommender.feed.collectAsStateWithLifecycle()
    val settings by actions.graph.settings.settings.collectAsStateWithLifecycle()
    val downloads = LocalReleaseDownloads.current
    val suggested = remember(feed, artists) { actions.graph.recommender.artistsToFollow().take(12) }
    var pulled by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { follows.checkIfStale() }

    PullToRefreshBox(
        isRefreshing = pulled,
        onRefresh = {
            pulled = true
            actions.launch {
                try {
                    follows.check(force = true)
                } finally {
                    pulled = false
                }
            }
        },
        modifier = Modifier.fillMaxSize(),
    ) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = chromePadding())) {
            if (artists.isEmpty()) {
                item(key = "none") {
                    EmptyState(
                        Icons.Rounded.PersonAdd,
                        "No one followed yet",
                        body = "Follow artists and their new releases show up here and on Home, ready to download with one tap. " +
                            "Search for an artist, or choose “Follow artist” in any song's menu.",
                    ) { Pill("Find artists", icon = Icons.Rounded.Search, accent = true, onClick = { actions.search("") }) }
                }
            } else {
                item(key = "new") {
                    SectionHeader("New releases", action = {
                        if (checking) {
                            CircularProgressIndicator(color = Kultr.colors.accent, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                        } else if (releases.any { (downloads[it.collection.id] ?: ReleaseDownload.None) == ReleaseDownload.None }) {
                            TextButton(onClick = { actions.downloadReleases(releases.map { it.page() }) }) { Text("Download all") }
                        }
                    })
                    if (failed && !checking) {
                        Note("Couldn't look for new releases. Pull down to try again.")
                    } else if (releases.isEmpty() && !checking) {
                        Note("Nothing new in the last ${window(settings.releaseWindowDays)}.")
                    }
                }
                items(releases, key = { "release:" + it.key }) { ReleaseRow(it) }
                item(key = "artists") {
                    SectionHeader("Artists", action = { Text("${artists.size}", style = MaterialTheme.typography.labelLarge, color = Kultr.colors.ink3) })
                }
                items(artists, key = { "artist:" + it.id }) { artist ->
                    ArtistRow(artist.ref, line = if (artist.at > 0) "Since ${Format.date(artist.at)}" else null)
                }
            }
            if (suggested.isNotEmpty()) {
                item(key = "played") { SectionHeader("Artists you play") }
                items(suggested, key = { "played:" + it.id }) { ArtistRow(it) }
            }
        }
    }
}

@Composable
private fun Note(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = Kultr.colors.ink3, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
}

private fun window(days: Int): String = when {
    days <= 14 -> "2 weeks"
    days <= 31 -> "month"
    else -> "3 months"
}

private sealed interface ArtistPage {
    data object Loading : ArtistPage
    data class Ready(val releases: Discography) : ArtistPage
    data class Failed(val message: String) : ArtistPage
}

/** An artist: follow them, and everything they released, each with its download button. */
@Composable
fun ArtistScreen(id: String) {
    val actions = LocalActions.current
    val artist = ArtistCache.get(id)
    val page by produceState<ArtistPage>(ArtistPage.Loading, id) {
        value = if (artist == null) {
            ArtistPage.Failed("This page was closed by the system. Open it again from search.")
        } else {
            try {
                ArtistPage.Ready(Following.discography(actions.graph.follows.discography(artist)))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ArtistPage.Failed(describe(e))
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = chromePadding())) {
            item(key = "back") {
                IconButton(onClick = { actions.back() }, modifier = Modifier.statusBarsPadding().padding(start = 4.dp)) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                }
            }
            if (artist != null) item(key = "header") { ArtistHeader(artist) }
            when (val p = page) {
                ArtistPage.Loading -> item(key = "loading") { Loading() }
                is ArtistPage.Failed -> item(key = "failed") { EmptyState(Icons.Rounded.CloudOff, "Couldn't open this", body = p.message) }
                is ArtistPage.Ready -> if (p.releases.isEmpty) {
                    item(key = "none") { EmptyState(Icons.Rounded.Album, "No releases found") }
                } else {
                    val name = artist?.name.orEmpty()
                    releases("Albums", p.releases.albums, name)
                    releases("Singles and EPs", p.releases.singles, name)
                    releases("Compilations", p.releases.compilations, name)
                }
            }
        }
    }
}

private fun LazyListScope.releases(title: String, releases: List<Collection>, artist: String) {
    if (releases.isEmpty()) return
    item(key = title) { SectionHeader(title) }
    items(releases, key = { it.id }) { ReleaseRow(Following.pick(it, artist), showArtist = false) }
}

@Composable
private fun ArtistHeader(artist: ArtistRef) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        ArtworkFill(artist.pictureUrl, Modifier.size(180.dp).shadow(20.dp, CircleShape), shape = CircleShape, label = artist.name)
        Spacer(Modifier.height(16.dp))
        Eyebrow("Artist")
        Spacer(Modifier.height(4.dp))
        Text(artist.name, style = MaterialTheme.typography.headlineSmall, color = Kultr.colors.ink, textAlign = TextAlign.Center, maxLines = 3, overflow = TextOverflow.Ellipsis)
        artist.fansLine()?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = Kultr.colors.ink2) }
        Spacer(Modifier.height(8.dp))
        FollowButton(artist)
        Spacer(Modifier.height(8.dp))
    }
}
