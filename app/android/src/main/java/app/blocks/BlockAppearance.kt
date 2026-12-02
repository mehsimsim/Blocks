package app.blocks

import android.content.res.AssetManager
import org.json.JSONObject

internal const val bundledLookId = "app.blocks.studio"
internal const val bundledLookName = "Blocks Studio"

internal enum class PageStyle(val key: String) {
    Editorial("editorial"), Compact("compact"), Gallery("gallery"),
}

internal data class PageLook(val style: PageStyle, val heading: String?) {
    companion object {
        fun read(value: JSONObject): PageLook {
            require(value.get("schema") == 1 && value.keys().asSequence().all { it in setOf("schema", "style", "heading") })
            val style = PageStyle.entries.firstOrNull { it.key == value.getString("style") }
                ?: throw IllegalArgumentException("Unknown page style.")
            val title = if (value.has("heading")) (value.get("heading") as String).trim().also {
                require(it.isNotEmpty() && it.length <= 40 && it.none(Char::isISOControl))
            } else null
            return PageLook(style, title)
        }
    }
}

internal data class NavigationLook(val tabs: List<String>, val showIcons: Boolean) {
    companion object {
        val destinations = listOf("home", "library", "queue", "downloads")
        fun read(value: JSONObject): NavigationLook {
            require(value.get("schema") == 1 && value.length() == 3)
            val values = value.getJSONArray("order")
            require(values.length() == destinations.size)
            val tabs = List(values.length()) { values.get(it) as String }
            require(tabs.toSet() == destinations.toSet()) { "Navigation must include every core destination once." }
            val style = value.getString("style")
            require(style in setOf("icons-and-labels", "labels"))
            return NavigationLook(tabs, style == "icons-and-labels")
        }
    }
}

internal data class BlockAppearance(
    val home: LookNode? = null,
    val player: LookNode? = null,
    val miniPlayer: MiniPlayerLook? = null,
    val theme: BlockTheme? = null,
    val navigation: NavigationLook? = null,
    val pages: Map<BlockChoice, PageLook> = emptyMap(),
) {
    val choices: Set<BlockChoice> = buildSet {
        if (home != null) add(BlockChoice.Home)
        if (player != null) add(BlockChoice.Player)
        if (miniPlayer != null) add(BlockChoice.MiniPlayer)
        if (theme != null) add(BlockChoice.Theme)
        if (navigation != null) add(BlockChoice.Navigation)
        addAll(pages.keys)
    }

    companion object {
        private val pageStyles = setOf(BlockChoice.Library, BlockChoice.Queue, BlockChoice.Downloads)
        private val allowed = (pageStyles + setOf(BlockChoice.Home, BlockChoice.Player, BlockChoice.MiniPlayer,
            BlockChoice.Navigation)).map(BlockChoice::key).toSet()

        fun read(parts: JSONObject, json: (String) -> JSONObject): BlockAppearance {
            val look = parts.optJSONObject("look")?.getJSONObject("pages")
            require(!parts.has("look") || look != null)
            require(look == null || (look.length() in 1..allowed.size && look.keys().asSequence().all { it in allowed })) {
                "This add-on includes an unsupported or protected look surface."
            }
            val theme = parts.optJSONObject("theme")?.let { BlockTheme.read(json(it.getString("entry"))) }
            require(!parts.has("theme") || theme != null)
            fun page(name: String) = look?.takeIf { it.has(name) }?.let { json(it.get(name) as String) }
            return BlockAppearance(
                home = page("home")?.let { LookNode.read(it, "home") },
                player = page("player")?.let { LookNode.read(it, "player") },
                miniPlayer = page("mini-player")?.let(MiniPlayerLook::read),
                theme = theme,
                navigation = page("navigation")?.let(NavigationLook::read),
                pages = pageStyles.mapNotNull { choice -> page(choice.key)?.let { choice to PageLook.read(it) } }.toMap(),
            )
        }

        fun bundled(assets: AssetManager): BlockAppearance {
            fun json(path: String) = assets.open("studio/$path").use { BlockPackage.strictObject(it.readBytes()) }
            val manifest = json("manifest.json")
            require(manifest.get("format") == 1 && manifest.getString("id") == bundledLookId &&
                manifest.getString("name") == bundledLookName)
            val parts = manifest.getJSONObject("parts")
            require(parts.keys().asSequence().toSet() == setOf("look", "theme"))
            return read(parts, ::json).also { require(it.choices == BlockChoice.entries.toSet()) }
        }
    }
}
