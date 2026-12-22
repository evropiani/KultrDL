package app.kultr.dl.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.kultr.dl.core.discover.ArtistRef
import app.kultr.dl.core.discover.FollowedArtist
import app.kultr.dl.core.discover.Pick
import app.kultr.dl.core.model.Collection
import app.kultr.dl.core.model.Track
import app.kultr.dl.core.taste.Credits
import app.kultr.dl.core.util.Format
import app.kultr.dl.data.describe
import app.kultr.dl.engine.Follows
import app.kultr.dl.engine.ReleaseDownload
import app.kultr.dl.ui.LocalActions
import app.kultr.dl.ui.theme.Kultr
import kotlinx.coroutines.CancellationException

/** The artists followed. */
val LocalFollowing = compositionLocalOf<List<FollowedArtist>> { emptyList() }

/** How far each release downloaded with its button is, by collection id. */
val LocalReleaseDownloads = compositionLocalOf<Map<String, ReleaseDownload>> { emptyMap() }

/** What a song's or album's menu offers about following its artist. */
enum class FollowChoice { NONE, FOLLOW, UNFOLLOW, PICK }

@Composable
fun followChoice(track: Track): FollowChoice {
    val people = Credits.people(track.artist, track.title)
    return when {
        people.isEmpty() -> FollowChoice.NONE
        people.size > 1 -> FollowChoice.PICK
        Follows.isFollowing(LocalFollowing.current, people[0]) -> FollowChoice.UNFOLLOW
        else -> FollowChoice.FOLLOW
    }
}

/** "Follow" in orange, or "Following" with a tick; tap to change it. */
@Composable
fun FollowButton(artist: ArtistRef, modifier: Modifier = Modifier) {
    val actions = LocalActions.current
    val on = LocalFollowing.current.any { it.isSame(artist) }
    val colors = Kultr.colors
    val content = if (on) colors.accent else colors.onAccent
    Row(
        modifier
            .padding(vertical = 6.dp)
            .clip(CircleShape)
            .background(if (on) colors.sand else colors.accent)
            .clickable(onClickLabel = if (on) "Unfollow ${artist.name}" else "Follow ${artist.name}") { actions.toggleFollow(artist) }
            .height(34.dp)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Icon(if (on) Icons.Rounded.Check else Icons.Rounded.Add, contentDescription = null, tint = content, modifier = Modifier.size(16.dp))
        Text(if (on) "Following" else "Follow", style = MaterialTheme.typography.labelLarge, color = content, maxLines = 1)
    }
}

/** "1.2M fans on Deezer", when it says how many. */
fun ArtistRef.fansLine(): String? = if (fans > 0) "${Format.short(fans)} ${if (fans == 1L) "fan" else "fans"} on Deezer" else null

/** An artist in a list: picture, name, a line under it and the Follow button. Tap for their page. */
@Composable
fun ArtistRow(artist: ArtistRef, modifier: Modifier = Modifier, line: String? = null, inset: Dp = 16.dp, onOpen: () -> Unit = {}) {
    val actions = LocalActions.current
    Row(
        modifier
            .fillMaxWidth()
            .clickable {
                onOpen()
                actions.openArtist(artist)
            }
            .padding(horizontal = inset, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Artwork(artist.pictureUrl, size = 52.dp, shape = CircleShape, label = artist.name)
        Column(Modifier.weight(1f)) {
            Text(artist.name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, color = Kultr.colors.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            (line ?: artist.fansLine())?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = Kultr.colors.ink3, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        FollowButton(artist)
    }
}

/** An artist as a card on a shelf (search results): a round picture, the name and the Follow button. */
@Composable
fun ArtistCard(artist: ArtistRef, modifier: Modifier = Modifier) {
    val actions = LocalActions.current
    Column(modifier.clickable { actions.openArtist(artist) }.padding(6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        ArtworkFill(artist.pictureUrl, Modifier.fillMaxWidth().padding(horizontal = 10.dp).aspectRatio(1f), shape = CircleShape, label = artist.name)
        Spacer(Modifier.height(8.dp))
        Text(
            artist.name,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            color = Kultr.colors.ink,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        FollowButton(artist)
    }
}

/**
 * Downloads a whole release with one tap, the way Settings → Downloads
 * says: an arrow, then how far along it is, then a tick. [onCover]: a disc
 * of its own, to stand out from the picture.
 */
@Composable
fun ReleaseDownloadButton(release: Collection, modifier: Modifier = Modifier, onCover: Boolean = false) {
    val actions = LocalActions.current
    val colors = Kultr.colors
    val state = LocalReleaseDownloads.current[release.id] ?: ReleaseDownload.None
    val label = when (state) {
        ReleaseDownload.None -> "Download ${release.title}"
        ReleaseDownload.Looking -> "Looking up the songs of ${release.title}"
        is ReleaseDownload.Going -> "Downloading ${release.title}, ${(state.fraction * 100).toInt()} percent"
        ReleaseDownload.Done -> "${release.title} is downloaded"
    }
    val done = state == ReleaseDownload.Done
    Box(
        modifier
            .size(48.dp)
            .clip(CircleShape)
            .clickable(enabled = state == ReleaseDownload.None) { actions.downloadReleases(listOf(release)) }
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        val disc = if (onCover) Modifier.shadow(4.dp, CircleShape).background(if (done) colors.accent else colors.elevated, CircleShape) else Modifier
        Box(disc.size(34.dp), contentAlignment = Alignment.Center) {
            when (state) {
                ReleaseDownload.None -> Icon(Icons.Rounded.Download, contentDescription = null, tint = colors.accent, modifier = Modifier.size(if (onCover) 20.dp else 24.dp))
                ReleaseDownload.Looking -> CircularProgressIndicator(color = colors.accent, strokeWidth = 2.5.dp, modifier = Modifier.size(20.dp))
                is ReleaseDownload.Going -> CircularProgressIndicator(
                    progress = { state.fraction.coerceAtLeast(0.03f) },
                    color = colors.accent,
                    trackColor = colors.ink4,
                    strokeWidth = 2.5.dp,
                    modifier = Modifier.size(20.dp),
                )
                ReleaseDownload.Done -> Icon(
                    if (onCover) Icons.Rounded.Check else Icons.Rounded.CheckCircle,
                    contentDescription = null,
                    tint = if (onCover) colors.onAccent else colors.accent,
                    modifier = Modifier.size(if (onCover) 20.dp else 24.dp),
                )
            }
        }
    }
}

/** A release in a list: cover, title, what it is and when it came out, and the download button. Long-press for more. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ReleaseRow(pick: Pick, modifier: Modifier = Modifier, showArtist: Boolean = true) {
    val actions = LocalActions.current
    val release = pick.page()
    var menu by remember { mutableStateOf(false) }
    Box(modifier) {
        Row(
            Modifier
                .fillMaxWidth()
                .combinedClickable(onClick = { actions.openCollection(release) }, onLongClick = { menu = true })
                .padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Artwork(release.artworkUrl, size = 56.dp, label = release.title)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(release.title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, color = Kultr.colors.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (showArtist) Text(pick.artist, style = MaterialTheme.typography.bodySmall, color = Kultr.colors.ink2, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    listOfNotNull(pick.reason, Format.released(release.releaseDate)).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = Kultr.colors.ink3,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            ReleaseDownloadButton(release)
        }
        ReleaseMenu(menu, { menu = false }, release)
    }
}

/** What else can be done with a release: download it another way or to Navidrome. */
@Composable
private fun ReleaseMenu(expanded: Boolean, onDismiss: () -> Unit, release: Collection) {
    val actions = LocalActions.current
    fun with(use: (List<Track>) -> Unit) = actions.launch { use(actions.graph.catalog.load(release).tracks) }

    @Composable
    fun Item(label: String, icon: ImageVector, action: () -> Unit) = DropdownMenuItem(
        text = { Text(label) },
        leadingIcon = { Icon(icon, contentDescription = null) },
        onClick = {
            onDismiss()
            action()
        },
    )
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        Item("Open", Icons.Rounded.Album) { actions.openCollection(release) }
        Item("Play", Icons.Rounded.PlayArrow) { with { actions.play(it) } }
        HorizontalDivider()
        Item("Download as…", Icons.Rounded.Tune) { with { actions.downloadAs(it) } }
        if (actions.canDownloadToNavidrome()) {
            Item("Download to Navidrome", Icons.Rounded.CloudDownload) { with { actions.downloadToNavidrome(it) } }
        }
    }
}

/** "Follow artist…" for a song or album by more than one: who they are, each with a Follow button. */
@Composable
fun FollowArtistDialog(track: Track, onDismiss: () -> Unit) {
    val actions = LocalActions.current
    var problem by remember(track) { mutableStateOf<String?>(null) }
    val found by produceState<List<ArtistRef>?>(null, track) {
        val artists = Credits.people(track.artist, track.title).mapNotNull { name ->
            try {
                actions.graph.follows.find(name)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                problem = describe(e)
                null
            }
        }
        // The best known first: a shared credit is sometimes one band ("Mumford & Sons").
        value = artists.distinctBy { it.id }.sortedByDescending { it.fans }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Kultr.colors.elevated,
        title = { Text("Follow which artist?") },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                Text(
                    "Their new releases show on Home and in Library → Following, ready to download.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Kultr.colors.ink3,
                )
                Spacer(Modifier.height(8.dp))
                val artists = found
                when {
                    artists == null -> Loading()
                    artists.isEmpty() -> Text(problem ?: "Neither Deezer nor Apple Music knows them.", style = MaterialTheme.typography.bodyMedium, color = Kultr.colors.ink2)
                    else -> artists.forEach { ArtistRow(it, inset = 0.dp, onOpen = onDismiss) }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
    )
}
