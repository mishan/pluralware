package org.foggyden.pluralware.mobile.following

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import java.text.BreakIterator
import org.foggyden.pluralware.mobile.ui.theme.parseColor
import org.foggyden.pluralware.shared.notify.Front
import org.foggyden.pluralware.shared.notify.Fronter

private const val MOST_SMALL_FACES = 3

/** Everyone a followed system named, a row each. */
@Composable
internal fun FrontRows(front: Front) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        front.named.forEach { FronterRow(it) }
        if (front.more) {
            FaceRow(face = { NoFace(44.dp) }) { Text("Someone else", style = MaterialTheme.typography.titleMedium) }
        }
    }
}

@Composable
private fun FronterRow(fronter: Fronter) = FaceRow(face = { Face(fronter, 44.dp) }) {
    Column(modifier = Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
        Text(fronter.name, style = MaterialTheme.typography.titleMedium)
        fronter.pronouns?.let {
            Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    fronter.profile?.let { ProfileLink(it, "PluralKit", "${fronter.name} in PluralKit") }
}

@Composable
private fun FaceRow(face: @Composable () -> Unit, content: @Composable RowScope.() -> Unit) = Row(
    modifier = Modifier.fillMaxWidth(),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(12.dp),
) {
    face()
    content()
}

@Composable
internal fun ProfileLink(url: String, label: String, description: String = label) {
    val browser = LocalUriHandler.current
    // Nothing to open it with: there's nothing to do about that here.
    TextButton(onClick = { runCatching { browser.openUri(url) } }) {
        Text(label, modifier = Modifier.semantics { contentDescription = description })
    }
}

/** The first few faces, overlapping. Silent for screen readers: the words are beside them. */
@Composable
internal fun SmallFaces(front: Front, modifier: Modifier = Modifier) {
    val named = front.named.take(MOST_SMALL_FACES)
    Row(modifier = modifier.clearAndSetSemantics {}, horizontalArrangement = Arrangement.spacedBy((-8).dp)) {
        named.forEach { Face(it, 32.dp) }
        if (front.more && named.size < MOST_SMALL_FACES) NoFace(32.dp)
    }
}

/** Their avatar, ringed in their color; their initial until it loads, or if it won't. */
@Composable
private fun Face(fronter: Fronter, size: Dp) {
    val color = parseColor(fronter.color) ?: MaterialTheme.colorScheme.outline
    var loaded by remember(fronter.avatar) { mutableStateOf(false) }
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(color.copy(alpha = 0.28f).compositeOver(MaterialTheme.colorScheme.surface))
            .border(2.dp, color, CircleShape)
            .clearAndSetSemantics {},
        contentAlignment = Alignment.Center,
    ) {
        // Sized by the circle, not the font setting, which could push it outside.
        val textSize = with(LocalDensity.current) { (size * 0.45f).toSp() }
        if (!loaded) Text(initial(fronter.name), fontSize = textSize, lineHeight = textSize, fontWeight = FontWeight.Medium)
        fronter.avatar?.let {
            AsyncImage(
                // The disk cache isn't encrypted, and would outlive an unfollow.
                model = ImageRequest.Builder(LocalContext.current).data(it).diskCachePolicy(CachePolicy.DISABLED).build(),
                contentDescription = null,
                onSuccess = { loaded = true },
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().padding(3.dp).clip(CircleShape),
            )
        }
    }
}

@Composable
private fun NoFace(size: Dp) = Box(
    modifier = Modifier.size(size).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant),
    contentAlignment = Alignment.Center,
) {
    Icon(Icons.Filled.Person, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** The first character as a person counts them: an emoji or an accented letter is one. */
private fun initial(name: String): String {
    val text = name.trim()
    val end = BreakIterator.getCharacterInstance().apply { setText(text) }.next()
    return if (end > 0) text.substring(0, end).uppercase() else ""
}
