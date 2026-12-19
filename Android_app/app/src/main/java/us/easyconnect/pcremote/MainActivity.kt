package us.easyconnect.pcremote

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.os.Bundle
import android.widget.Toast
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import us.easyconnect.pcremote.browser.BrowserScreen
import us.easyconnect.pcremote.controller.LayoutRepository
import us.easyconnect.pcremote.controller.model.ControllerLayout
import us.easyconnect.pcremote.controller.ui.ControllerScreen
import us.easyconnect.pcremote.controller.ui.LayoutListScreen
import us.easyconnect.pcremote.net.ConnState
import us.easyconnect.pcremote.net.PairInfo
import us.easyconnect.pcremote.net.Protocol
import us.easyconnect.pcremote.net.RemoteClient
import us.easyconnect.pcremote.settings.Settings
import us.easyconnect.pcremote.settings.SettingsRepository
import us.easyconnect.pcremote.settings.TrustedPcRepository
import us.easyconnect.pcremote.ui.PcRemoteTheme

class MainActivity : ComponentActivity() {

    private val client: RemoteClient by lazy { (application as PcRemoteApp).client }
    private val settings: SettingsRepository by lazy { (application as PcRemoteApp).settings }
    private val trustedPc: TrustedPcRepository by lazy { (application as PcRemoteApp).trustedPc }
    private val layouts: LayoutRepository by lazy { (application as PcRemoteApp).layouts }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // On Android 13+ the keep-alive notification needs this permission to be
        // visible. The service still runs without it, so this is best-effort.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 0)
        }

        setContent {
            PcRemoteTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    RootScreen(client, settings, trustedPc, layouts)
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        // The connection is app-scoped and kept alive by ConnectionService; only
        // tear it down if the user isn't actually connected (e.g. still pairing).
        if (client.state.value !is ConnState.Connected) client.shutdown()
    }
}

// NOTE the `L`: with plain Int literals this silently overflows and yields a
// nonsense cap. The upload streams in chunks, so this is just a sanity guard —
// the real limits are disk space and time, not the app's heap.
private const val MAX_FILE_BYTES = 5500L * 1024 * 1024

// Two-finger scroll: pixels of vertical travel per wheel tick. Direction
// (invertScroll) and pointer speed (sensitivity) are user settings now.
private const val SCROLL_STEP = 32f

@Composable
private fun RootScreen(
    client: RemoteClient,
    settingsRepo: SettingsRepository,
    trustedRepo: TrustedPcRepository,
    layouts: LayoutRepository
) {
    val saved by trustedRepo.pc.collectAsStateWithLifecycle()
    val state by client.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    // Settings are reachable both before and after pairing, so this lives above
    // the pair/touchpad split.
    var showSettings by remember { mutableStateOf(false) }
    // Virtual controller: the layout list, and the layout open on top of it.
    // Also usable unconnected, to build layouts.
    var showLayouts by remember { mutableStateOf(false) }
    var openLayout by remember { mutableStateOf<OpenLayout?>(null) }
    // The PC's files; only meaningful while connected.
    var showBrowser by remember { mutableStateOf(false) }

    // Run the keep-alive foreground service exactly while connected.
    val connected = state is ConnState.Connected
    LaunchedEffect(connected) {
        if (connected) ConnectionService.start(context) else ConnectionService.stop(context)
    }

    // Reconnect to the remembered PC on app open (once per process). If the PC
    // answers DENIED it no longer trusts us (forgot devices) — drop the stale key.
    LaunchedEffect(Unit) {
        val pc = saved
        if (pc != null && state is ConnState.Disconnected && trustedRepo.takeAutoConnect()) {
            client.connect(pc)
            if (client.state.value is ConnState.Denied) trustedRepo.forget()
        }
    }

    // Keep the PC told of our receive limit: on each connect and when it changes.
    val prefs by settingsRepo.settings.collectAsStateWithLifecycle()
    LaunchedEffect(connected, prefs.maxReceiveMb) {
        if (connected) client.announceReceiveLimit()
    }

    // The saved PC picks up its computer name (or a renamed one) when it connects.
    LaunchedEffect(state) {
        val info = (state as? ConnState.Connected)?.info ?: return@LaunchedEffect
        val pc = saved ?: return@LaunchedEffect
        if (info.token == pc.token && info.name != pc.name) trustedRepo.save(pc.copy(name = info.name))
    }

    LaunchedEffect(Unit) {
        client.rejected.collect { name ->
            Toast.makeText(context, "Refused “$name”: over your size limit", Toast.LENGTH_LONG).show()
        }
    }

    // Toast when the PC pushes a file to us (it's saved to Downloads).
    LaunchedEffect(Unit) {
        client.received.collect { name ->
            Toast.makeText(context, "Saved to Downloads: $name", Toast.LENGTH_LONG).show()
        }
    }

    if (showSettings) {
        SettingsScreen(settingsRepo, onBack = { showSettings = false })
        return
    }

    openLayout?.let { open ->
        ControllerScreen(
            client = client,
            settings = settingsRepo,
            repo = layouts,
            initial = open.layout,
            startEditing = open.editing,
            onExit = { openLayout = null }
        )
        return
    }

    val connectedInfo = (state as? ConnState.Connected)?.info
    if (showBrowser && connectedInfo != null) {
        BrowserScreen(client = client, pcName = connectedInfo.name, onBack = { showBrowser = false })
        return
    }

    if (showLayouts) {
        LayoutListScreen(
            repo = layouts,
            onOpen = { layout, edit -> openLayout = OpenLayout(layout, edit) },
            onBack = { showLayouts = false }
        )
        return
    }

    when (val s = state) {
        is ConnState.Connected -> TouchpadScreen(
            client = client,
            pc = s.info,
            settingsRepo = settingsRepo,
            onOpenSettings = { showSettings = true },
            onOpenController = { showLayouts = true },
            onOpenBrowser = { showBrowser = true }
        )
        else -> PairScreen(
            state = s,
            saved = saved,
            onPaired = { info ->
                scope.launch {
                    // Ask the PC to remember us; keep the device key it returns.
                    client.connect(info, trust = true)
                    val key = client.server.key
                    if (client.state.value is ConnState.Connected && key != null) {
                        trustedRepo.save(
                            PairInfo(info.host, info.port, key, client.server.name.orEmpty())
                        )
                    }
                }
            },
            onReconnect = { pc ->
                scope.launch {
                    client.connect(pc)
                    if (client.state.value is ConnState.Denied) trustedRepo.forget()
                }
            },
            onForget = { trustedRepo.forget() },
            onOpenSettings = { showSettings = true },
            onOpenController = { showLayouts = true }
        )
    }
}

/** A controller layout shown full screen. */
private data class OpenLayout(val layout: ControllerLayout, val editing: Boolean)

/** Touchpad preferences. Reachable before pairing and while connected. */
@Composable
private fun SettingsScreen(repo: SettingsRepository, onBack: () -> Unit) {
    val s by repo.settings.collectAsStateWithLifecycle()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(20.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Settings", fontSize = 22.sp, color = MaterialTheme.colorScheme.primary)
            OutlinedButton(onClick = onBack) { Text("Done") }
        }

        Spacer(Modifier.height(24.dp))

        Text("Pointer speed", fontSize = 16.sp)
        Text(
            String.format("%.1f×", s.sensitivity),
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Slider(
            value = s.sensitivity,
            onValueChange = { repo.setSensitivity(it) },
            valueRange = Settings.MIN_SENSITIVITY..Settings.MAX_SENSITIVITY
        )

        SettingSwitch(
            title = "Invert scrolling",
            subtitle = "Content follows your fingers, phone-style",
            checked = s.invertScroll,
            onChange = { repo.setInvertScroll(it) }
        )

        SettingSwitch(
            title = "Hold to right-click",
            subtitle = "Press and hold one finger still to right-click",
            checked = s.holdRightClick,
            onChange = { repo.setHoldRightClick(it) }
        )

        SettingSwitch(
            title = "Tap-and-drag",
            subtitle = "Tap, then touch and move to drag windows. A single tap clicks a moment later",
            checked = s.tapAndDrag,
            onChange = { repo.setTapAndDrag(it) }
        )

        SettingSwitch(
            title = "Two-finger tap = right-click",
            subtitle = "Extra option — holding one finger still right-clicks too",
            checked = s.twoFingerRightClick,
            onChange = { repo.setTwoFingerRightClick(it) }
        )

        ReceiveLimitSetting(s.maxReceiveMb, onChange = { repo.setMaxReceiveMb(it) })

        Spacer(Modifier.height(20.dp))
        TextButton(onClick = { repo.reset() }) { Text("Reset to defaults") }
    }
}

/** Number field for the largest file to accept from the PC; empty or 0 = no limit. */
@Composable
private fun ReceiveLimitSetting(megabytes: Int, onChange: (Int) -> Unit) {
    fun asText(mb: Int) = if (mb > 0) mb.toString() else ""
    var text by remember { mutableStateOf(asText(megabytes)) }
    // Follow outside changes (Reset to defaults, clamping) without fighting typing.
    LaunchedEffect(megabytes) {
        if ((text.toIntOrNull() ?: 0) != megabytes) text = asText(megabytes)
    }

    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
        Text("Max file size to receive", fontSize = 16.sp)
        Text(
            if (megabytes > 0) "Files from the PC over $megabytes MB are refused"
            else "No limit — every file from the PC is accepted",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        OutlinedTextField(
            value = text,
            onValueChange = { typed ->
                text = typed.filter { it in '0'..'9' }.take(7)
                onChange(text.toIntOrNull() ?: 0)
            },
            label = { Text("Limit in MB (empty = no limit)") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp)
        )
    }
}

@Composable
private fun SettingSwitch(
    title: String,
    subtitle: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, fontSize = 16.sp)
            Text(subtitle, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.height(0.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun PairScreen(
    state: ConnState,
    saved: PairInfo?,
    onPaired: (PairInfo) -> Unit,
    onReconnect: (PairInfo) -> Unit,
    onForget: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenController: () -> Unit
) {
    val context = LocalContext.current

    val scanLauncher = rememberLauncherForActivityResult(ScanContract()) { result ->
        val contents = result.contents ?: return@rememberLauncherForActivityResult
        val info = PairInfo.parse(contents)
        if (info == null) {
            Toast.makeText(context, "Not a PC Remote code", Toast.LENGTH_SHORT).show()
        } else {
            onPaired(info)
        }
    }

    fun launchScan() {
        val options = ScanOptions()
            .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
            .setPrompt("Point at the PC's QR code")
            .setBeepEnabled(false)
            // Let our portrait-locked activity's manifest orientation win instead
            // of the library forcing the sensor (landscape) orientation.
            .setOrientationLocked(false)
            .setCaptureActivity(PortraitCaptureActivity::class.java)
        scanLauncher.launch(options)
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) launchScan()
        else Toast.makeText(context, "Camera permission is required to scan", Toast.LENGTH_LONG).show()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .padding(28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text("PC Remote", fontSize = 30.sp, color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(10.dp))
        Text(
            "Scan the QR code shown on your PC to connect. Only your phone can control the PC — others on the network can't.",
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(28.dp))

        when (state) {
            is ConnState.Connecting -> {
                CircularProgressIndicator()
                Spacer(Modifier.height(12.dp))
                Text("Connecting…")
            }

            is ConnState.Denied -> StatusLine("PC rejected this phone — scan a fresh QR from the PC.", true)
            is ConnState.Failed -> StatusLine("Couldn't connect: ${state.reason}", true)
            else -> {}
        }

        Spacer(Modifier.height(20.dp))
        if (saved != null && state !is ConnState.Connecting) {
            Button(
                onClick = { onReconnect(saved) },
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        "Reconnect to ${saved.name.ifBlank { saved.host }}",
                        fontSize = 16.sp,
                        textAlign = TextAlign.Center
                    )
                    if (saved.name.isNotBlank()) Text(saved.host, fontSize = 12.sp)
                }
            }
            TextButton(onClick = onForget) { Text("Forget this PC") }
            Spacer(Modifier.height(8.dp))
        }
        val onScanClick = {
            val granted = ContextCompat.checkSelfPermission(
                context, Manifest.permission.CAMERA
            ) == PackageManager.PERMISSION_GRANTED
            if (granted) launchScan() else permissionLauncher.launch(Manifest.permission.CAMERA)
        }
        val scanModifier = Modifier.fillMaxWidth().height(52.dp)
        // Reconnect is the primary action when a PC is remembered; scanning pairs a new one.
        if (saved == null) {
            Button(onClick = onScanClick, modifier = scanModifier) {
                Text("Scan QR to connect", fontSize = 16.sp)
            }
        } else {
            OutlinedButton(onClick = onScanClick, modifier = scanModifier) {
                Text("Scan a different PC", fontSize = 16.sp)
            }
        }

        Spacer(Modifier.height(12.dp))
        TextButton(onClick = onOpenController) { Text("🎮  Controller layouts") }
        TextButton(onClick = onOpenSettings) { Text("⚙  Settings") }
    }
}

@Composable
private fun TouchpadScreen(
    client: RemoteClient,
    pc: PairInfo,
    settingsRepo: SettingsRepository,
    onOpenSettings: () -> Unit,
    onOpenController: () -> Unit,
    onOpenBrowser: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var typed by remember { mutableStateOf("") }
    // Held as a State (not unwrapped with `by`) so the long-lived pointerInput
    // loop below reads fresh values live, instead of capturing them once and
    // needing a restart whenever a setting changes.
    val settingsState = settingsRepo.settings.collectAsStateWithLifecycle()
    // Non-null while an upload is in flight; drives the progress bar.
    var upload by remember { mutableStateOf<Upload?>(null) }

    val fileLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val (name, size) = queryNameAndSize(context, uri)
            when {
                // The wire format is length-prefixed, so an exact size is required.
                size < 0 -> toast(context, "Couldn't read the file's size")
                size > MAX_FILE_BYTES ->
                    toast(context, "File too large (max ${MAX_FILE_BYTES / 1024 / 1024} MB)")
                else -> {
                    upload = Upload(name, 0f, 0L, size)
                    // Streamed: only the file's size limits us, not the app's heap.
                    val error = client.sendFile(
                        name = name,
                        size = size,
                        open = { context.contentResolver.openInputStream(uri) },
                        onProgress = { sent, total ->
                            // Compose snapshot state is safe to write off the main
                            // thread; this callback runs on the IO dispatcher.
                            upload = Upload(name, sent.toFloat() / total, sent, total)
                        }
                    )
                    upload = null
                    toast(context, error ?: "Sent: $name")
                }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .padding(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                Text("Connected", color = MaterialTheme.colorScheme.primary, fontSize = 18.sp)
                Text(
                    if (pc.name.isBlank()) pc.host else "${pc.name}  ·  ${pc.host}",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onOpenSettings) { Text("⚙") }
                OutlinedButton(onClick = { client.disconnect() }) { Text("Disconnect") }
            }
        }

        OutlinedButton(
            onClick = onOpenController,
            enabled = upload == null, // leaving this screen would cancel the upload
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("🎮  Game controller & custom layouts")
        }

        // Older PC servers don't have this; the PC itself can still have it switched off.
        if (Protocol.CAP_BROWSE in client.server.caps) {
            OutlinedButton(
                onClick = onOpenBrowser,
                enabled = upload == null,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("📁  Browse PC files")
            }
        }

        Spacer(Modifier.height(10.dp))

        // Trackpad surface.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(16.dp))
                // Single detector for move + tap + double-tap + long-press. Two
                // separate pointerInput blocks conflict (the tap detector eats the
                // down event so drag never fires), so we hand-roll one gesture loop.
                .pointerInput(Unit) {
                    val slop = viewConfiguration.touchSlop
                    val longPressMs = viewConfiguration.longPressTimeoutMillis
                    val doubleTapMs = viewConfiguration.doubleTapTimeoutMillis
                    // Carry sub-pixel remainder so slow drags aren't truncated to 0.
                    var accX = 0f
                    var accY = 0f
                    fun emit(dx: Float, dy: Float) {
                        // Last line of defence: a non-finite sensitivity would make
                        // every delta round to 0 and silently freeze the pointer
                        // (see SettingsRepository.sanitizeSensitivity).
                        val raw = settingsState.value.sensitivity // live, per-event
                        val sens = if (raw.isFinite() && raw > 0f) raw else Settings.DEFAULT_SENSITIVITY
                        accX += dx * sens
                        accY += dy * sens
                        val mx = accX.toInt()
                        val my = accY.toInt()
                        if (mx != 0 || my != 0) {
                            client.move(mx, my)
                            accX -= mx
                            accY -= my
                        }
                    }
                    // Tap-and-drag: a lone tap does NOT click right away. Its click
                    // waits doubleTapMs; if a second touch lands first, that touch
                    // becomes a double-click or a press-and-drag instead. Clicking
                    // eagerly and then pressing for the drag made the OS see a
                    // double-click (maximizing the window under the cursor).
                    var pendingClick: Job? = null
                    var lastTapTime = 0L // only for the tap-and-drag-off path
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        accX = 0f; accY = 0f
                        val cfg = settingsState.value
                        // A previous tap's click is still waiting -> this touch may be
                        // the second half of a double-tap or the start of a drag.
                        val heldClick = pendingClick?.isActive == true
                        pendingClick?.cancel()
                        pendingClick = null
                        // Release the held click when this touch turns out to be
                        // something else (scroll, right-click, ...).
                        fun flushHeldClick() {
                            if (heldClick) client.click(Protocol.LEFT)
                        }
                        fun registerTap() {
                            when {
                                heldClick -> client.doubleClick(Protocol.LEFT)
                                cfg.tapAndDrag -> pendingClick = scope.launch {
                                    delay(doubleTapMs)
                                    client.click(Protocol.LEFT)
                                }
                                down.uptimeMillis - lastTapTime <= doubleTapMs -> {
                                    client.doubleClick(Protocol.LEFT)
                                    lastTapTime = 0L
                                }
                                else -> {
                                    client.click(Protocol.LEFT)
                                    lastTapTime = down.uptimeMillis
                                }
                            }
                        }

                        var travel = 0f
                        var dragDx = 0f
                        var dragDy = 0f
                        // After a tap, holding still must not turn into a right-click:
                        // it's the "tap-and-hold" half of tap-and-drag, so wait for it.
                        val outcome = withTimeoutOrNull(longPressMs) {
                            while (true) {
                                val ev = awaitPointerEvent()
                                // A second finger touching down turns this into a
                                // two-finger scroll instead of a move/tap.
                                if (ev.changes.count { it.pressed } >= 2) {
                                    return@withTimeoutOrNull "scroll"
                                }
                                val c = ev.changes.firstOrNull { it.id == down.id } ?: ev.changes.first()
                                if (!c.pressed) return@withTimeoutOrNull "tap"
                                val d = c.positionChange()
                                travel += abs(d.x) + abs(d.y)
                                if (travel > slop) {
                                    c.consume()
                                    if (heldClick) {
                                        dragDx = d.x; dragDy = d.y
                                        return@withTimeoutOrNull "hold-drag"
                                    }
                                    emit(d.x, d.y)
                                    return@withTimeoutOrNull "drag"
                                }
                            }
                            @Suppress("UNREACHABLE_CODE") "tap"
                        }
                        when {
                            outcome == "scroll" -> { // two fingers down -> trackpad scroll (or two-finger tap)
                                flushHeldClick()
                                val hScroll = Protocol.CAP_HSCROLL in client.server.caps
                                var scrollAccY = 0f
                                var scrollAccX = 0f
                                // Total finger travel, so we can tell a two-finger TAP
                                // (barely moves) from a two-finger scroll (moves).
                                var twoFingerTravel = 0f
                                do {
                                    val ev = awaitPointerEvent()
                                    val pressed = ev.changes.filter { it.pressed }
                                    if (pressed.size >= 2) {
                                        // Average the fingers' travel on each axis so the
                                        // gesture is steady even if they move unevenly.
                                        val dy = pressed.sumOf { it.positionChange().y.toDouble() }
                                            .toFloat() / pressed.size
                                        val dx = pressed.sumOf { it.positionChange().x.toDouble() }
                                            .toFloat() / pressed.size
                                        twoFingerTravel += abs(dx) + abs(dy)
                                        val invert = settingsState.value.invertScroll
                                        scrollAccY += dy
                                        val ticksY = (scrollAccY / SCROLL_STEP).toInt()
                                        if (ticksY != 0) {
                                            client.scroll(if (invert) -ticksY else ticksY)
                                            scrollAccY -= ticksY * SCROLL_STEP
                                        }
                                        // Horizontal only when the server can inject it.
                                        if (hScroll) {
                                            scrollAccX += dx
                                            val ticksX = (scrollAccX / SCROLL_STEP).toInt()
                                            if (ticksX != 0) {
                                                client.scrollH(if (invert) -ticksX else ticksX)
                                                scrollAccX -= ticksX * SCROLL_STEP
                                            }
                                        }
                                    }
                                    ev.changes.forEach { it.consume() }
                                } while (ev.changes.any { it.pressed })

                                // Fingers lifted without really moving = two-finger tap.
                                // Opt-in; hold-to-right-click keeps working regardless.
                                if (settingsState.value.twoFingerRightClick && twoFingerTravel < slop) {
                                    client.click(Protocol.RIGHT)
                                }
                            }
                            outcome == "tap" -> registerTap()
                            outcome == "hold-drag" || (outcome == null && heldClick) -> {
                                // tap, then touch + move (or touch + hold) = drag with left held.
                                // The tap's own click was never sent, so the OS sees one press.
                                client.down(Protocol.LEFT)
                                try {
                                    emit(dragDx, dragDy)
                                    while (true) {
                                        val ev = awaitPointerEvent()
                                        val c = ev.changes.firstOrNull { it.id == down.id } ?: ev.changes.first()
                                        if (!c.pressed) break
                                        emit(c.positionChange().x, c.positionChange().y)
                                        c.consume()
                                    }
                                } finally {
                                    // Never leave the button stuck down, even if cancelled.
                                    client.up(Protocol.LEFT)
                                }
                            }
                            outcome == null && cfg.holdRightClick -> { // held without moving -> right click
                                client.click(Protocol.RIGHT)
                                do {
                                    val e = awaitPointerEvent()
                                    e.changes.forEach { it.consume() }
                                } while (e.changes.any { it.pressed })
                            }
                            outcome == null -> {
                                // Hold-to-right-click is off: a long press is just a slow
                                // touch — moving drags the pointer, lifting still taps.
                                var moved = false
                                while (true) {
                                    val ev = awaitPointerEvent()
                                    val c = ev.changes.firstOrNull { it.id == down.id } ?: ev.changes.first()
                                    if (!c.pressed) {
                                        if (!moved) registerTap()
                                        break
                                    }
                                    val d = c.positionChange()
                                    travel += abs(d.x) + abs(d.y)
                                    if (travel > slop) moved = true
                                    if (moved) emit(d.x, d.y)
                                    c.consume()
                                }
                            }
                            else -> { // "drag"
                                while (true) {
                                    val ev = awaitPointerEvent()
                                    val c = ev.changes.firstOrNull { it.id == down.id } ?: ev.changes.first()
                                    if (!c.pressed) break
                                    emit(c.positionChange().x, c.positionChange().y)
                                    c.consume()
                                }
                            }
                        }
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            Text(
                buildList {
                    add("Drag to move  ·  tap = click  ·  double-tap = double-click")
                    if (settingsState.value.tapAndDrag) add("tap, then drag = hold & drag")
                    if (settingsState.value.holdRightClick) add("hold = right-click")
                    add("two fingers = scroll")
                    if (settingsState.value.twoFingerRightClick) add("two-finger tap = right-click")
                }.joinToString("\n"),
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = typed,
                onValueChange = { typed = it },
                modifier = Modifier.weight(1f),
                label = { Text("Type on PC") },
                singleLine = true
            )
            Button(
                onClick = {
                    if (typed.isNotEmpty()) {
                        client.type(typed)
                        typed = ""
                    }
                }
            ) { Text("Send") }
        }

        Spacer(Modifier.height(8.dp))
        val up = upload
        if (up != null) {
            Text(
                "Sending ${up.name} — ${(up.fraction * 100).toInt()}%  " +
                    "(${formatBytes(up.sent)} / ${formatBytes(up.total)})",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(4.dp))
            LinearProgressIndicator(
                progress = { up.fraction },
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(8.dp))
        }
        Button(
            onClick = { fileLauncher.launch("*/*") },
            enabled = up == null, // one transfer at a time
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(if (up == null) "Send file to PC" else "Sending…")
        }
    }
}

/** An upload in flight: what's being sent and how far along it is. */
private data class Upload(
    val name: String,
    val fraction: Float,
    val sent: Long,
    val total: Long
)

/** 1.2 KB / 3.4 MB / 1.1 GB — keeps the progress line readable. */
internal fun formatBytes(n: Long): String = when {
    n >= 1_000_000_000 -> String.format("%.1f GB", n / 1_000_000_000.0)
    n >= 1_000_000 -> String.format("%.1f MB", n / 1_000_000.0)
    n >= 1_000 -> String.format("%.1f KB", n / 1_000.0)
    else -> "$n B"
}

@Composable
private fun StatusLine(text: String, error: Boolean) {
    Text(
        text,
        color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth()
    )
}

/**
 * Resolves a picked file's display name and exact byte count. The size frames
 * the length-prefixed upload, so a provider that doesn't report one yields -1
 * and the caller refuses the send rather than desyncing the stream.
 */
private fun queryNameAndSize(context: android.content.Context, uri: Uri): Pair<String, Long> {
    var name = "file.bin"
    var size = -1L
    context.contentResolver.query(
        uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null
    )?.use { c ->
        if (c.moveToFirst()) {
            val nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (nameIdx >= 0) c.getString(nameIdx)?.let { name = it }
            val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
            if (sizeIdx >= 0 && !c.isNull(sizeIdx)) size = c.getLong(sizeIdx)
        }
    }
    return Pair(name, size)
}

private fun toast(context: android.content.Context, msg: String) {
    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
}
