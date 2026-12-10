package app.hihu

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import app.hihu.state.AudioOutput
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Where the music most likely comes out now: Bluetooth before USB before a wired headset before
 * the phone's speaker, which is how Android usually routes media when several are connected. Follows
 * devices as they come and go for as long as the app runs.
 */
class AudioOutputs(context: Context) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val _current = MutableStateFlow(pick())

    /** The output the music plays through now. */
    val current: StateFlow<AudioOutput> = _current.asStateFlow()

    init {
        audio.registerAudioDeviceCallback(
            object : AudioDeviceCallback() {
                override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) {
                    _current.value = pick()
                }

                override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) {
                    _current.value = pick()
                }
            },
            Handler(Looper.getMainLooper()),
        )
    }

    private fun pick(): AudioOutput {
        val outputs = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        for ((kind, types) in RANKED) {
            // Of two of a kind, like a pair of hearing aids, the same one is picked every time.
            val device = outputs.filter { it.type in types }.minByOrNull { it.address } ?: continue
            val name = device.productName?.toString()?.trim().orEmpty()
            // A Bluetooth device is told apart by its address, so two pairs of earbuds keep their own.
            val id = device.address.takeIf { it.isNotBlank() } ?: name
            return when (kind) {
                AudioOutput.Kind.Bluetooth -> AudioOutput("bt:$id", kind, name.ifEmpty { null })
                else -> AudioOutput(kind.name.lowercase(), kind, null)
            }
        }
        return AudioOutput.SPEAKER
    }

    private companion object {
        val RANKED = listOf(
            AudioOutput.Kind.Bluetooth to setOf(
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                AudioDeviceInfo.TYPE_BLE_HEADSET,
                AudioDeviceInfo.TYPE_BLE_SPEAKER,
                AudioDeviceInfo.TYPE_HEARING_AID,
            ),
            AudioOutput.Kind.Usb to setOf(AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE),
            AudioOutput.Kind.Wired to setOf(AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES),
        )
    }
}
