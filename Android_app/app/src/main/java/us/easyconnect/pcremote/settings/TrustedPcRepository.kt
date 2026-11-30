package us.easyconnect.pcremote.settings

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import us.easyconnect.pcremote.net.PairInfo

/**
 * The one PC this phone has been "remembered" by. After a first QR scan the PC
 * hands back a long-lived device key; we keep it (with the PC's address) so the
 * app can reconnect on launch without rescanning. [PairInfo.token] here is that
 * device key, not the PC's per-launch session token.
 *
 * Stored in app-private SharedPreferences; the PC only keeps a hash of the key.
 */
class TrustedPcRepository(context: Context) {

    private val prefs = context.getSharedPreferences("pcremote_trusted", Context.MODE_PRIVATE)

    private val _pc = MutableStateFlow(load())
    val pc: StateFlow<PairInfo?> = _pc

    // Auto-connect happens once per process, so an explicit Disconnect isn't
    // immediately undone when the activity is recreated (e.g. rotation).
    private var autoConnectDone = false

    /** True the first time it's called in this process, false afterwards. */
    fun takeAutoConnect(): Boolean {
        if (autoConnectDone) return false
        autoConnectDone = true
        return true
    }

    private fun load(): PairInfo? {
        val host = prefs.getString(KEY_HOST, null) ?: return null
        val key = prefs.getString(KEY_DEVICE_KEY, null) ?: return null
        val port = prefs.getInt(KEY_PORT, -1)
        if (host.isBlank() || key.isBlank() || port !in 1..65535) return null
        return PairInfo(host, port, key, prefs.getString(KEY_NAME, null).orEmpty())
    }

    fun save(info: PairInfo) {
        prefs.edit()
            .putString(KEY_HOST, info.host)
            .putInt(KEY_PORT, info.port)
            .putString(KEY_DEVICE_KEY, info.token)
            .putString(KEY_NAME, info.name)
            .apply()
        _pc.value = info
    }

    fun forget() {
        prefs.edit().clear().apply()
        _pc.value = null
    }

    private companion object {
        const val KEY_HOST = "host"
        const val KEY_PORT = "port"
        const val KEY_DEVICE_KEY = "device_key"
        const val KEY_NAME = "name"
    }
}
