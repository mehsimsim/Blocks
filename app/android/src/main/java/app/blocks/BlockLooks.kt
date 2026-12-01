package app.blocks

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.json.JSONObject

internal data class BlockTheme(val colors: Map<String, Color>) {
    fun scheme() = darkColorScheme(
        primary = colors["accent"] ?: Color(0xFFF4BAA8),
        onPrimary = colors["onAccent"] ?: Color(0xFF281714),
        primaryContainer = colors["accentSurface"] ?: Color(0xFF45322D),
        onPrimaryContainer = colors["text"] ?: Color(0xFFF7EEEA),
        secondaryContainer = colors["accentSurface"] ?: Color(0xFF45322D),
        onSecondaryContainer = colors["text"] ?: Color(0xFFF7EEEA),
        background = colors["background"] ?: Color(0xFF141415),
        surface = colors["surface"] ?: Color(0xFF1D1D20),
        surfaceVariant = colors["raised"] ?: Color(0xFF2C2B2F),
        onSurface = colors["text"] ?: Color(0xFFF7EEEA),
        onBackground = colors["text"] ?: Color(0xFFF7EEEA),
        onSurfaceVariant = colors["muted"] ?: Color(0xFFC9BCB8),
    )

    companion object {
        private val roles = setOf("accent", "onAccent", "accentSurface", "background", "surface", "raised", "text", "muted")

        fun read(value: JSONObject): BlockTheme {
            require(value.get("schema") == 1 && value.keys().asSequence().all { it in setOf("schema", "colors") })
            val palette = value.getJSONObject("colors")
            val colors = palette.keys().asSequence().associateWith { role ->
                val color = palette.get(role) as String
                require(role in roles && color.matches(Regex("#[a-fA-F0-9]{6}")))
                Color(0xFF000000 or color.substring(1).toLong(16))
            }
            require(colors.isNotEmpty())
            return BlockTheme(colors).also { theme ->
                val scheme = theme.scheme()
                for (background in listOf(scheme.background, scheme.surface, scheme.surfaceVariant, scheme.primaryContainer)) {
                    for (foreground in listOf(scheme.onSurface, scheme.onSurfaceVariant)) {
                        require(contrast(foreground, background) >= 4.5f) { "The theme makes text hard to read." }
                    }
                }
                require(contrast(scheme.primary, scheme.background) >= 4.5f) { "The accent is too close to the background." }
                require(contrast(scheme.onPrimary, scheme.primary) >= 4.5f) { "The theme makes controls hard to read." }
            }
        }

        private fun contrast(first: Color, second: Color): Float {
            val a = first.luminance()
            val b = second.luminance()
            return (maxOf(a, b) + 0.05f) / (minOf(a, b) + 0.05f)
        }
    }
}

internal data class LookNode(val type: String, val key: String, val value: String, val children: List<LookNode>) {
    companion object {
        private val keyPattern = Regex("[a-z0-9_-]{1,60}")

        fun read(recipe: JSONObject, surface: String): LookNode {
            require(recipe.get("schema") == 1)
            var size = 0
            fun parse(node: JSONObject, depth: Int): LookNode {
                require(depth <= 12 && ++size <= 128)
                val type = node.get("type") as String
                val key = node.get("key") as String
                require(key.matches(keyPattern))
                val container = type in setOf("row", "column", "stack")
                val fields = when (type) {
                    "heading" -> setOf("text")
                    "song-list" -> setOf("data", "onSelect")
                    "cover" -> setOf("data")
                    "row", "column", "stack" -> setOf("children")
                    "spacer", "track-title", "transport", "progress", "lyrics" -> emptySet()
                    else -> error("Unknown look component.")
                }
                require(node.keys().asSequence().all { it == "type" || it == "key" || it in fields })
                val value = when (type) {
                    "heading" -> (node.get("text") as String).also { require(it.length in 1..120) }
                    "song-list" -> (node.get("data") as String).also {
                        require(surface == "home" && it in setOf("library.tracks", "recent") && depth == 1)
                        val select = node.getJSONObject("onSelect")
                        require(select.length() == 2 && select.get("action") == "play" && select.get("track") == "{item.ref}")
                    }
                    "cover" -> (node.get("data") as String).also {
                        require(it == "player.current")
                    }
                    "track-title", "transport", "progress", "lyrics" -> {
                        require(surface == "player")
                        ""
                    }
                    else -> ""
                }
                val children = if (container) {
                    val values = node.getJSONArray("children")
                    require(values.length() in 1..32)
                    List(values.length()) { parse(values.getJSONObject(it), depth + 1) }
                        .also { list -> require(list.distinctBy(LookNode::key).size == list.size) }
                } else emptyList()
                return LookNode(type, key, value, children)
            }
            return parse(recipe.getJSONObject("root"), 0).also {
                require(it.type == "column")
                if (surface == "player") {
                    require(it.children.count { child -> child.type == "transport" } == 1)
                    require(it.children.count { child -> child.type == "track-title" } == 1)
                }
            }
        }
    }
}

@Composable
internal fun RenderLook(
    recipe: LookNode,
    library: List<Song>,
    recent: List<Song>,
    current: Song?,
    play: (List<Song>, Int) -> Unit,
    playerPiece: @Composable (String) -> Unit = {},
) {
    val nodeContent: @Composable (LookNode) -> Unit = { node ->
        RenderLookNode(node, current, playerPiece)
    }
    LazyColumn(
        verticalArrangement = Arrangement.spacedBy(16.dp),
        contentPadding = PaddingValues(vertical = 12.dp),
    ) {
        for (node in recipe.children) {
            if (node.type == "song-list") {
                val tracks = if (node.value == "recent") recent else library
                itemsIndexed(tracks, key = { _, song -> "${node.key}:${song.uri}" }) { index, song ->
                    SongLabel(song, Modifier.fillMaxWidth().clickable { play(tracks, index) }.padding(vertical = 8.dp))
                }
            } else {
                item(key = node.key, contentType = node.type) { nodeContent(node) }
            }
        }
    }
}

@Composable
private fun RenderLookNode(node: LookNode, current: Song?, playerPiece: @Composable (String) -> Unit) {
    when (node.type) {
        "column" -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            node.children.forEach { RenderLookNode(it, current, playerPiece) }
        }
        "row" -> Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            node.children.forEach {
                Box(Modifier.weight(1f)) { RenderLookNode(it, current, playerPiece) }
            }
        }
        "stack" -> Box {
            node.children.forEach { RenderLookNode(it, current, playerPiece) }
        }
        "heading" -> Text(node.value, style = MaterialTheme.typography.headlineSmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
        "cover" -> if (current != null) {
            TrackArtwork(current, Modifier.fillMaxWidth().aspectRatio(1f), 960)
        } else Unit
        "spacer" -> Spacer(Modifier.height(12.dp))
        "track-title", "transport", "progress", "lyrics" -> playerPiece(node.type)
    }
}
