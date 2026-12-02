package app.blocks

import android.content.Context
import android.media.audiofx.AudioEffect
import android.media.audiofx.Equalizer
import android.os.Bundle
import androidx.media3.common.PlaybackParameters

internal enum class GainMode(val label: String) {
    Off("Off"), Track("Track"), Album("Album"),
}

internal class PlaybackEffects(context: Context) {
    private val prefs = context.getSharedPreferences("audio-effects", Context.MODE_PRIVATE)
    var bypass = prefs.getBoolean("bypass", false)
        private set
    var gainMode = GainMode.entries.firstOrNull { it.name == prefs.getString("replay-gain", null) } ?: GainMode.Off
        private set
    private var preset = prefs.getInt("preset", -1)
    private var sessionId = 0
    private var equalizer: Equalizer? = null

    fun tuning(): PlaybackParameters {
        if (bypass) return PlaybackParameters.DEFAULT
        val speed = prefs.getFloat("speed", 1f).takeIf { it in 0.5f..2f } ?: 1f
        val pitch = prefs.getFloat("pitch", 1f).takeIf { it in 0.707f..1.415f } ?: 1f
        return PlaybackParameters(speed, pitch)
    }

    fun rememberTuning(tuning: PlaybackParameters) {
        if (bypass || tuning.speed !in 0.5f..2f || tuning.pitch !in 0.707f..1.415f) return
        prefs.edit().putFloat("speed", tuning.speed).putFloat("pitch", tuning.pitch).apply()
    }

    fun attach(id: Int) {
        if (id == sessionId) return
        close()
        sessionId = id
        equalizer = if (id > 0) runCatching { Equalizer(0, id) }.getOrNull() else null
        applyPreset()
    }

    fun choose(index: Int): Boolean {
        if (bypass || index < -1 || index >= presetNames().size) return false
        val previous = preset
        preset = index
        if (!applyPreset()) {
            preset = previous
            applyPreset()
            return false
        }
        prefs.edit().putInt("preset", preset).apply()
        return true
    }

    fun bypass(value: Boolean): Boolean {
        val previous = bypass
        bypass = value
        if (!applyPreset()) {
            bypass = previous
            applyPreset()
            return false
        }
        prefs.edit().putBoolean("bypass", bypass).apply()
        return true
    }

    fun selectGain(mode: GainMode) {
        gainMode = mode
        prefs.edit().putString("replay-gain", mode.name).apply()
    }

    fun writeTo(bundle: Bundle) {
        bundle.putBoolean("blocks.effects.bypass", bypass)
        bundle.putString("blocks.effects.replay-gain", gainMode.name)
        bundle.putInt("blocks.effects.preset", preset)
        bundle.putStringArrayList("blocks.effects.presets", ArrayList(presetNames()))
        val active = runCatching { equalizer?.enabled == true }.getOrDefault(false)
        bundle.putBoolean("blocks.effects.active", active)
    }

    fun close() {
        runCatching { equalizer?.release() }
        equalizer = null
        sessionId = 0
    }

    private fun presetNames(): List<String> = runCatching {
        val effect = equalizer ?: return emptyList()
        List(effect.numberOfPresets.toInt().coerceIn(0, 40)) {
            effect.getPresetName(it.toShort()).take(50)
        }
    }.getOrDefault(emptyList())

    private fun applyPreset(): Boolean = runCatching {
        val effect = equalizer ?: return true
        val enabled = !bypass && preset in 0 until effect.numberOfPresets
        if (enabled) effect.usePreset(preset.toShort())
        effect.setEnabled(enabled) == AudioEffect.SUCCESS
    }.getOrDefault(false)
}
