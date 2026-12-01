package app.blocks

import org.json.JSONObject

internal enum class MiniPlayerPiece(val key: String) {
    TrackTitle("track-title"),
    TrackDetails("track-details"),
    PlayPause("play-pause"),
    Next("next"),
}

internal data class MiniPlayerLook(val pieces: List<MiniPlayerPiece>) {
    companion object {
        fun read(recipe: JSONObject): MiniPlayerLook {
            require(recipe.get("schema") == 1 && recipe.length() == 2)
            val root = recipe.getJSONObject("root")
            require(root.length() == 3 && root.get("type") == "row" && keyPattern.matches(root.get("key") as String))
            val children = root.getJSONArray("children")
            require(children.length() in 2..3)
            val keys = HashSet<String>()
            val pieces = List(children.length()) { index ->
                val node = children.getJSONObject(index)
                val key = node.get("key") as String
                require(node.length() == 2 && keyPattern.matches(key) && keys.add(key))
                MiniPlayerPiece.entries.firstOrNull { it.key == node.get("type") }
                    ?: throw IllegalArgumentException("Unknown mini-player component.")
            }
            require(pieces.distinct().size == pieces.size && MiniPlayerPiece.PlayPause in pieces)
            require(pieces.count { it == MiniPlayerPiece.TrackDetails || it == MiniPlayerPiece.TrackTitle } == 1) {
                "The mini-player requires track information and play/pause."
            }
            return MiniPlayerLook(pieces)
        }

        private val keyPattern = Regex("[a-z0-9_-]{1,60}")
    }
}
