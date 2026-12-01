package app.blocks

import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioMixerAttributes
import android.os.Build

internal fun AudioDeviceInfo.routeLabel() = when (type) {
    AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_ACCESSORY -> "USB"
    AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_LINE_ANALOG -> "Wired"
    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
    AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER, AudioDeviceInfo.TYPE_BLE_BROADCAST -> "Bluetooth"
    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE -> "Built-in speaker"
    else -> "Android output"
}

internal fun AudioManager.usbMixerFormats(device: AudioDeviceInfo): List<String> {
    if (Build.VERSION.SDK_INT < 34 || device.routeLabel() != "USB") return emptyList()
    return getSupportedMixerAttributes(device)
        .asSequence()
        .filter { it.mixerBehavior == AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT }
        .map { it.format }
        .map { format ->
            val encoding = when (format.encoding) {
                AudioFormat.ENCODING_PCM_16BIT -> "16-bit"
                AudioFormat.ENCODING_PCM_24BIT_PACKED -> "24-bit packed"
                AudioFormat.ENCODING_PCM_32BIT -> "32-bit"
                AudioFormat.ENCODING_PCM_FLOAT -> "float"
                else -> "encoding ${format.encoding}"
            }
            "${format.sampleRate} Hz · $encoding · ${format.channelCount} ch"
        }
        .distinct()
        .take(20)
        .toList()
}
