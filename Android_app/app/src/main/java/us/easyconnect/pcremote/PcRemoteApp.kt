package us.easyconnect.pcremote

import android.app.Application
import us.easyconnect.pcremote.controller.LayoutRepository
import us.easyconnect.pcremote.net.RemoteClient
import us.easyconnect.pcremote.settings.SettingsRepository
import us.easyconnect.pcremote.settings.TrustedPcRepository
import java.io.File

/**
 * Holds the single app-scoped [RemoteClient] so the connection outlives any one
 * Activity instance and is shared with [ConnectionService], which keeps the
 * process alive (and its socket connected) while the app is minimized.
 */
class PcRemoteApp : Application() {
    // Application context lets the client save pushed files to Downloads.
    val client: RemoteClient by lazy {
        RemoteClient(this) { settings.settings.value.maxReceiveMb * 1024L * 1024L }
    }

    /** Touchpad preferences, app-scoped so they survive Activity recreation. */
    val settings: SettingsRepository by lazy { SettingsRepository(this) }

    /** The remembered PC, for reconnecting on launch without rescanning. */
    val trustedPc: TrustedPcRepository by lazy { TrustedPcRepository(this) }

    /** Virtual-controller layouts: built-ins from assets, the user's from files. */
    val layouts: LayoutRepository by lazy {
        LayoutRepository(File(filesDir, "layouts")) {
            BUILT_IN_LAYOUTS.map { name ->
                assets.open("layouts/$name.json").bufferedReader().use { it.readText() }
            }
        }
    }

    private companion object {
        val BUILT_IN_LAYOUTS = listOf("ps3", "xbox", "fps_keyboard_mouse")
    }
}
