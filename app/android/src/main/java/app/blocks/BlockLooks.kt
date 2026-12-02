package app.blocks

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.json.JSONObject

internal data class BlockTheme(
    val colors: Map<String, Color>, val lightColors: Map<String, Color>? = null, val tokens: ThemeTokens = ThemeTokens(),
) {
    fun scheme(light: Boolean = false): androidx.compose.material3.ColorScheme {
        val palette = lightColors?.takeIf { light } ?: colors
        val base = if (light && lightColors != null) lightColorScheme() else darkColorScheme()
        return base.copy(
            primary = palette["accent"] ?: Color(0xFFF4BAA8),
            onPrimary = palette["onAccent"] ?: Color(0xFF281714),
            primaryContainer = palette["accentSurface"] ?: Color(0xFF45322D),
            onPrimaryContainer = palette["text"] ?: Color(0xFFF7EEEA),
            secondary = palette["accent"] ?: Color(0xFFF4BAA8),
            onSecondary = palette["onAccent"] ?: Color(0xFF281714),
            secondaryContainer = palette["accentSurface"] ?: Color(0xFF45322D),
            onSecondaryContainer = palette["text"] ?: Color(0xFFF7EEEA),
            background = palette["background"] ?: Color(0xFF141415),
            surface = palette["surface"] ?: Color(0xFF1D1D20),
            surfaceContainerLow = palette["surface"] ?: Color(0xFF1D1D20),
            surfaceContainer = palette["surface"] ?: Color(0xFF1D1D20),
            surfaceContainerHigh = palette["raised"] ?: Color(0xFF2C2B2F),
            surfaceContainerHighest = palette["raised"] ?: Color(0xFF2C2B2F),
            surfaceVariant = palette["raised"] ?: Color(0xFF2C2B2F),
            onSurface = palette["text"] ?: Color(0xFFF7EEEA),
            onBackground = palette["text"] ?: Color(0xFFF7EEEA),
            onSurfaceVariant = palette["muted"] ?: Color(0xFFC9BCB8),
            outline = (palette["muted"] ?: Color(0xFFC9BCB8)).copy(alpha = 0.70f),
            outlineVariant = (palette["muted"] ?: Color(0xFFC9BCB8)).copy(alpha = 0.23f),
        )
    }

    companion object {
        private val roles = setOf("accent", "onAccent", "accentSurface", "background", "surface", "raised", "text", "muted")

        fun read(value: JSONObject): BlockTheme {
            require(value.get("schema") == 1 && value.keys().asSequence().all { it in setOf("schema", "colors", "lightColors", "tokens") })
            fun palette(name: String): Map<String, Color> {
                val document = value.getJSONObject(name)
                return document.keys().asSequence().associateWith { role ->
                    val color = document.get(role) as String
                    require(role in roles && color.matches(Regex("#[a-fA-F0-9]{6}")))
                    Color(0xFF000000 or color.substring(1).toLong(16))
                }
            }
            val colors = palette("colors")
            require(colors.isNotEmpty())
            val light = if (value.has("lightColors")) palette("lightColors").also { require(it.keys == roles) } else null
            val tokens = if (value.has("tokens")) ThemeTokens.read(value.getJSONObject("tokens")) else ThemeTokens()
            return BlockTheme(colors, light, tokens).also { theme ->
                for (scheme in listOf(theme.scheme(), theme.scheme(light = true))) {
                    for (background in listOf(scheme.background, scheme.surface, scheme.surfaceVariant, scheme.primaryContainer)) {
                        for (foreground in listOf(scheme.onSurface, scheme.onSurfaceVariant)) {
                            require(contrast(foreground, background) >= 4.5f) { "The theme makes text hard to read." }
                        }
                    }
                    require(contrast(scheme.primary, scheme.background) >= 4.5f) { "The accent is too close to the background." }
                    require(contrast(scheme.onPrimary, scheme.primary) >= 4.5f) { "The theme makes controls hard to read." }
                }
            }
        }

        private fun contrast(first: Color, second: Color): Float {
            val a = first.luminance()
            val b = second.luminance()
            return (maxOf(a, b) + 0.05f) / (minOf(a, b) + 0.05f)
        }
    }
}

internal data class LookNode(
    val type: String, val key: String, val value: String, val children: List<LookNode>,
    val title: String = "", val wideSplit: Boolean = false,
) {
    companion object {
        private val keyPattern = Regex("[a-z0-9_-]{1,60}")

        fun read(recipe: JSONObject, surface: String): LookNode {
            require(recipe.get("schema") == 1)
            require(recipe.keys().asSequence().all { it in setOf("schema", "root", "wide") })
            val split = if (recipe.has("wide")) {
                require(surface == "player" && recipe.get("wide") == "split")
                true
            } else false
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
                    "music-shelf" -> setOf("data", "text")
                    "cover" -> setOf("data")
                    "row", "column", "stack" -> setOf("children")
                    "spacer", "track-title", "transport", "progress", "lyrics", "up-next", "now-playing", "library-empty" -> emptySet()
                    else -> throw IllegalArgumentException("Unknown look component.")
                }
                require(node.keys().asSequence().all { it == "type" || it == "key" || it in fields })
                val value = when (type) {
                    "heading" -> (node.get("text") as String).also { require(it.length in 1..120) }
                    "song-list" -> (node.get("data") as String).also {
                        require(surface == "home" && it in setOf("library.tracks", "recent") && depth == 1)
                        val select = node.getJSONObject("onSelect")
                        require(select.length() == 2 && select.get("action") == "play" && select.get("track") == "{item.ref}")
                    }
                    "music-shelf" -> (node.get("data") as String).also {
                        require(surface == "home" && depth == 1 && it in setOf("library.tracks", "recent", "favorites", "albums"))
                    }
                    "now-playing", "library-empty" -> {
                        require(surface == "home" && depth == 1)
                        ""
                    }
                    "cover" -> (node.get("data") as String).also {
                        require(it == "player.current")
                    }
                    "track-title", "transport", "progress", "lyrics", "up-next" -> {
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
                val title = if (type == "music-shelf") (node.get("text") as String).trim().also {
                    require(it.length in 1..60 && it.none(Char::isISOControl))
                } else ""
                return LookNode(type, key, value, children, title)
            }
            return parse(recipe.getJSONObject("root"), 0).also {
                require(it.type == "column")
                if (surface == "player") {
                    require(it.children.count { child -> child.type == "transport" } == 1)
                    require(it.children.count { child -> child.type == "track-title" } == 1)
                    if (split) require(it.children.count { child -> child.type == "cover" } == 1)
                }
            }.copy(wideSplit = split)
        }
    }
}

internal data class HomeLookData(
    val library: List<Song>,
    val recent: List<Song>,
    val favorites: Set<String>,
    val connected: Boolean,
    val openPlayer: () -> Unit,
    val openLibrary: () -> Unit,
    val play: (List<Song>, Int) -> Unit,
)

@Composable
internal fun RenderLook(
    recipe: LookNode,
    current: Song?,
    home: HomeLookData? = null,
    playerCover: (@Composable () -> Unit)? = null,
    playerPiece: @Composable (String) -> Unit = {},
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val split = recipe.wideSplit && maxWidth >= 580.dp && LocalDensity.current.fontScale <= 1.5f
        val nodeContent: @Composable (LookNode) -> Unit = { node ->
            if (home != null && node.type in setOf("now-playing", "library-empty", "music-shelf")) {
                RenderHomeLookNode(node, current, home)
            } else RenderLookNode(node, current, playerCover, playerPiece)
        }
        LazyColumn(
            verticalArrangement = Arrangement.spacedBy(18.dp),
            contentPadding = PaddingValues(top = 6.dp, bottom = 20.dp),
        ) {
            if (split) item(key = "split-player") {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(28.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { nodeContent(recipe.children.first { it.type == "cover" }) }
                    Column(Modifier.weight(1.07f), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        for (node in recipe.children.filterNot { it.type == "cover" }) nodeContent(node)
                    }
                }
            } else for (node in recipe.children) {
                when (node.type) {
                    "song-list" -> if (home != null) {
                        val tracks = if (node.value == "recent") home.recent else home.library
                        itemsIndexed(tracks, key = { _, song -> "${node.key}:${song.key}" }) { index, song ->
                            SongLabel(song, Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                .clickable(enabled = home.connected, role = Role.Button) { home.play(tracks, index) }
                                .padding(vertical = 8.dp))
                        }
                    }
                    "now-playing" -> if (current != null) item(node.key, node.type) { nodeContent(node) }
                    "library-empty" -> if (home?.library?.isEmpty() == true) item(node.key, node.type) { nodeContent(node) }
                    "music-shelf" -> if (home != null && home.hasContent(node.value)) item(node.key, node.type) { nodeContent(node) }
                    else -> item(node.key, node.type) { nodeContent(node) }
                }
            }
        }
    }
}

@Composable
private fun RenderLookNode(
    node: LookNode, current: Song?, playerCover: (@Composable () -> Unit)?, playerPiece: @Composable (String) -> Unit,
) {
    when (node.type) {
        "column" -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            node.children.forEach { RenderLookNode(it, current, playerCover, playerPiece) }
        }
        "row" -> Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            node.children.forEach {
                Box(Modifier.weight(1f)) { RenderLookNode(it, current, playerCover, playerPiece) }
            }
        }
        "stack" -> Box {
            node.children.forEach { RenderLookNode(it, current, playerCover, playerPiece) }
        }
        "heading" -> Text(node.value, Modifier.semantics { heading() },
            style = MaterialTheme.typography.headlineSmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
        "cover" -> if (current != null) {
            if (playerCover != null) playerCover()
            else TrackArtwork(current, Modifier.fillMaxWidth().aspectRatio(1f), 960)
        } else Unit
        "spacer" -> Spacer(Modifier.height(12.dp))
        "track-title", "transport", "progress", "lyrics", "up-next" -> playerPiece(node.type)
    }
}
