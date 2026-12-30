package app.lucy.audio

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper

data class Output(val profileId: String, val name: String)

/** Notices when headphones come and go and names the profile that fits. */
class OutputWatcher(context: Context, private val onChange: (Output) -> Unit) {
    private val audio = context.getSystemService(AudioManager::class.java)
    var current = read()
        private set

    init {
        audio.registerAudioDeviceCallback(object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) = refresh()
            override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) = refresh()
        }, Handler(Looper.getMainLooper()))
    }

    private fun refresh() {
        val now = read()
        if (now != current) { current = now; onChange(now) }
    }

    private fun read(): Output {
        val devices = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        fun first(vararg types: Int) = devices.firstOrNull { it.type in types }
        first(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, 26 /* BLE headset */, 27 /* BLE speaker */)?.let {
            val name = it.productName.toString()
            return Output(profileForBluetooth(name), name)
        }
        first(AudioDeviceInfo.TYPE_USB_HEADSET)?.let { return Output("iem", it.productName.toString()) }
        first(AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_ACCESSORY)?.let { return Output("dac", it.productName.toString()) }
        first(AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_LINE_ANALOG)?.let { return Output("iem", "Wired headphones") }
        return Output("speaker", "Phone speaker")
    }

    companion object {
        /** Unknown Bluetooth gear uses the Sony profile, the closest match for over-ear delay. */
        fun profileForBluetooth(name: String) = if (name.contains("airpods", true) || name.contains("buds", true) || name.contains("pods", true)) "airpods" else "sony"
    }
}
