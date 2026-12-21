package app.kultr.dl.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.kultr.dl.core.util.ReleaseNotes
import app.kultr.dl.data.VersionNotes
import app.kultr.dl.ui.components.WideButton
import app.kultr.dl.ui.theme.Kultr

/** The first start after an update: what changed, in every version since the one last opened. */
@Composable
fun WhatsNewDialog(versions: List<VersionNotes>, onDone: () -> Unit) {
    val colors = Kultr.colors
    Dialog(onDismissRequest = onDone, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(colors.background).statusBarsPadding().navigationBarsPadding()) {
            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                item {
                    Spacer(Modifier.height(16.dp))
                    Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = colors.accent, modifier = Modifier.size(36.dp))
                    Spacer(Modifier.height(8.dp))
                    Text(
                        if (versions.size == 1) "What's new in KultrDL ${versions[0].version}" else "What's new since you last opened KultrDL",
                        style = MaterialTheme.typography.headlineSmall,
                        color = colors.ink,
                    )
                }
                items(versions, key = { it.version }) { notes ->
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (versions.size > 1) Text("KultrDL ${notes.version}", style = MaterialTheme.typography.titleLarge, color = colors.accent)
                        Notes(notes.markdown)
                    }
                }
            }
            WideButton("Continue", Icons.Rounded.AutoAwesome, onClick = onDone, modifier = Modifier.fillMaxWidth().padding(16.dp), accent = true)
        }
    }
}

/** The release notes, laid out from their Markdown. */
@Composable
private fun Notes(markdown: String) {
    val colors = Kultr.colors
    val blocks = remember(markdown) { ReleaseNotes.parse(markdown) }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (blocks.isEmpty()) {
            Text("No notes came with this version.", color = colors.ink3)
        }
        blocks.forEachIndexed { index, block ->
            when (block) {
                is ReleaseNotes.Block.Heading -> Text(
                    styled(block.text),
                    style = if (block.level <= 2) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleSmall,
                    color = colors.ink,
                    modifier = Modifier.padding(top = if (index == 0) 0.dp else 8.dp),
                )
                is ReleaseNotes.Block.Bullet -> Row {
                    Text("•", color = colors.accent, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.width(16.dp))
                    Text(styled(block.text), style = MaterialTheme.typography.bodyMedium, color = colors.ink2)
                }
                is ReleaseNotes.Block.Paragraph -> Text(styled(block.text), style = MaterialTheme.typography.bodyMedium, color = colors.ink2)
            }
        }
    }
}

@Composable
private fun styled(spans: List<ReleaseNotes.Span>): AnnotatedString {
    val colors = Kultr.colors
    return remember(spans, colors) {
        buildAnnotatedString {
            spans.forEach { span ->
                val style = SpanStyle(
                    color = if (span.bold) colors.ink else Color.Unspecified,
                    fontWeight = if (span.bold) FontWeight.SemiBold else null,
                    fontFamily = if (span.code) FontFamily.Monospace else null,
                    background = if (span.code) colors.glass else Color.Unspecified,
                )
                val link = span.link
                if (link == null) {
                    withStyle(style) { append(span.text) }
                } else {
                    val linkStyle = TextLinkStyles(SpanStyle(color = colors.accent, textDecoration = TextDecoration.Underline))
                    withLink(LinkAnnotation.Url(link, linkStyle)) { withStyle(style) { append(span.text) } }
                }
            }
        }
    }
}
