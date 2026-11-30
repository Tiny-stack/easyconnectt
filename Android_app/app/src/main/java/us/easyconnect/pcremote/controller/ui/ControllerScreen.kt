package us.easyconnect.pcremote.controller.ui

import android.app.Activity
import android.app.ActivityManager
import android.content.pm.ActivityInfo
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import us.easyconnect.pcremote.controller.ActionOutput
import us.easyconnect.pcremote.controller.ControllerEngine
import us.easyconnect.pcremote.controller.LayoutRepository
import us.easyconnect.pcremote.controller.model.ControllerLayout
import us.easyconnect.pcremote.controller.model.Orientation
import us.easyconnect.pcremote.controller.model.Screen
import us.easyconnect.pcremote.net.ConnState
import us.easyconnect.pcremote.net.Protocol
import us.easyconnect.pcremote.net.RemoteClient
import us.easyconnect.pcremote.settings.SettingsRepository
import java.io.IOException

/**
 * A layout opened full screen: play it, or edit it.
 *
 * @param initial the layout to open; it need not be saved yet (new or copied).
 */
@Composable
fun ControllerScreen(
    client: RemoteClient,
    settings: SettingsRepository,
    repo: LayoutRepository,
    initial: ControllerLayout,
    startEditing: Boolean,
    onExit: () -> Unit,
) {
    val context = LocalContext.current
    var layout by remember { mutableStateOf(initial) }
    // What's on disk (or shipped); null until a new layout is first saved.
    var saved by remember { mutableStateOf(repo.find(initial.id)) }
    var editing by remember { mutableStateOf(startEditing) }

    FullScreen(layout.orientation)

    MaterialTheme(colorScheme = darkColorScheme(primary = MaterialTheme.colorScheme.primary)) {
        if (editing) {
            LayoutEditor(
                layout = layout,
                dirty = layout != saved,
                onChange = { layout = it },
                onSave = {
                    try {
                        repo.save(layout)
                        saved = layout
                        Toast.makeText(context, "Saved “${layout.name}”", Toast.LENGTH_SHORT).show()
                        true
                    } catch (e: IOException) {
                        Toast.makeText(context, "Couldn't save: ${e.message}", Toast.LENGTH_LONG).show()
                        false
                    }
                },
                // Also reached after "Discard". Opened for editing: leave. Came
                // from play: go back to the saved version, or to what was being
                // played if the edited copy was never saved.
                onClose = {
                    if (startEditing) {
                        onExit()
                    } else {
                        layout = saved ?: initial
                        saved = repo.find(layout.id)
                        editing = false
                    }
                },
            )
        } else {
            PlayScreen(
                client = client,
                settings = settings,
                layout = layout,
                onEdit = {
                    // Built-ins are read only: edit a copy instead.
                    if (layout.builtIn) {
                        layout = repo.copyOf(layout)
                        saved = null
                    }
                    editing = true
                },
                onExit = onExit,
            )
        }
    }
}

/** Locks the orientation, hides the system bars and keeps the screen awake. */
@Composable
private fun FullScreen(orientation: Orientation) {
    val activity = LocalActivity.current ?: return
    val view = LocalView.current

    DisposableEffect(orientation) {
        activity.requestedOrientation = when (orientation) {
            Orientation.LANDSCAPE -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            Orientation.PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        }
        onDispose { activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
    }
    DisposableEffect(Unit) {
        val bars = WindowCompat.getInsetsController(activity.window, view)
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars.hide(WindowInsetsCompat.Type.systemBars())
        view.keepScreenOn = true
        onDispose {
            bars.show(WindowInsetsCompat.Type.systemBars())
            view.keepScreenOn = false
        }
    }
}

@Composable
private fun PlayScreen(
    client: RemoteClient,
    settings: SettingsRepository,
    layout: ControllerLayout,
    onEdit: () -> Unit,
    onExit: () -> Unit,
) {
    val state by client.state.collectAsStateWithLifecycle()
    val connected = state is ConnState.Connected
    val caps = if (connected) client.server.caps else emptySet()
    val view = LocalView.current
    val slop = LocalViewConfiguration.current.touchSlop
    val textMeasurer = rememberTextMeasurer()
    var size by remember { mutableStateOf(IntSize.Zero) }
    // The engine is plain Kotlin; bumping this redraws the canvas after it changes.
    var frame by remember { mutableIntStateOf(0) }

    val engine = remember {
        ControllerEngine(
            output = ActionOutput(
                // send() while disconnected would report a failure, so don't.
                send = { if (client.state.value is ConnState.Connected) client.send(it) },
                caps = {
                    if (client.state.value is ConnState.Connected) client.server.caps else emptySet()
                },
            ),
            touchSlop = slop,
            invertScroll = { settings.settings.value.invertScroll },
        )
    }
    // Read the size here, during composition, so a change recomposes and the
    // effect below runs again.
    val screen = Screen(size.width.toFloat(), size.height.toFloat())
    SideEffect {
        if (screen.unit > 0f) engine.configure(layout.controls, screen)
    }

    // Plug the virtual gamepad in while a layout that needs it is on screen.
    DisposableEffect(connected, layout.usesGamepad) {
        engine.reset()
        val plug = connected && layout.usesGamepad && Protocol.CAP_GAMEPAD in client.server.caps
        if (plug) client.send(Protocol.pad(true))
        onDispose {
            engine.releaseAll()
            if (plug && client.state.value is ConnState.Connected) client.send(Protocol.pad(false))
        }
    }

    // Leaving the app must not leave keys held on the PC.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) {
                engine.releaseAll()
                frame++
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(engine) {
        while (true) {
            delay(TICK_MS)
            if (engine.needsTick) {
                engine.tick(SystemClock.uptimeMillis())
                frame++
            }
        }
    }

    // Lock mode is Android's screen pinning: the one way an ordinary app can keep
    // the notification shade (and Home / Recents) from opening mid-game.
    val activity = LocalActivity.current
    var locked by remember { mutableStateOf(false) }
    LaunchedEffect(activity) {
        val host = activity ?: return@LaunchedEffect
        // Polled because there is no callback: the user accepts or declines pinning
        // in a system dialog, and can also unpin with a system gesture.
        while (true) {
            locked = host.isPinned()
            delay(LOCK_POLL_MS)
        }
    }
    // Leaving this screen must never leave the phone pinned.
    DisposableEffect(activity) { onDispose { activity?.unpin() } }

    // A thumb sliding in from the edge can register as Back mid-game, so ask.
    var confirmExit by remember { mutableStateOf(false) }
    BackHandler {
        engine.releaseAll()
        frame++
        confirmExit = !locked // locked: unlock first, so Back does nothing
    }
    LaunchedEffect(locked) {
        if (locked && activity != null) {
            confirmExit = false
            // The pinning dialog can bring the system bars back.
            WindowCompat.getInsetsController(activity.window, view)
                .hide(WindowInsetsCompat.Type.systemBars())
        }
    }
    if (confirmExit) {
        AlertDialog(
            onDismissRequest = { confirmExit = false },
            title = { Text("Leave the controller?") },
            confirmButton = { TextButton(onClick = onExit) { Text("Leave") } },
            dismissButton = { TextButton(onClick = { confirmExit = false }) { Text("Stay") } },
        )
    }

    ControllerSurface(layout.background) {
        Canvas(
            Modifier
                .fillMaxSize()
                .onSizeChanged { size = it }
                // Keep edge touches for the controls, not the back gesture.
                .systemGestureExclusion()
                .pointerInput(engine) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent()
                            for (c in event.changes) {
                                val id = c.id.value
                                val p = c.position
                                if (c.changedToDownIgnoreConsumed()) {
                                    if (engine.pointerDown(id, p.x, p.y, c.uptimeMillis)) {
                                        view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                                    }
                                } else if (c.changedToUpIgnoreConsumed()) {
                                    engine.pointerUp(id, c.uptimeMillis)
                                } else if (c.pressed) {
                                    engine.pointerMove(id, p.x, p.y, c.uptimeMillis)
                                }
                                c.consume()
                            }
                            frame++
                        }
                    }
                },
        ) {
            frame // read so a change redraws
            val s = Screen(this.size.width, this.size.height)
            layout.controls.forEach { c ->
                drawControl(
                    control = c,
                    bounds = s.bounds(c),
                    text = textMeasurer,
                    active = engine.isActive(c.id),
                    knob = engine.knob(c.id),
                    level = engine.level(c.id),
                )
            }
        }

        Column(
            Modifier.align(Alignment.TopCenter),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(
                Modifier.background(Color.White.copy(alpha = 0.06f), RoundedCornerShape(20.dp)),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (locked) {
                    // Exit and Edit are hidden too, so a stray thumb can't leave.
                    UnlockButton(onUnlock = { activity?.unpin() })
                } else {
                    TextButton(onClick = onExit) { Text("✕ Exit", fontSize = 13.sp) }
                    TextButton(onClick = onEdit) { Text("✎ Edit", fontSize = 13.sp) }
                    TextButton(
                        onClick = {
                            engine.releaseAll()
                            frame++
                            activity?.startLockTask()
                        },
                    ) { Text("🔒 Lock", fontSize = 13.sp) }
                }
            }
            val warning = when {
                !connected -> "Not connected — preview only"
                layout.usesGamepad && Protocol.CAP_GAMEPAD !in caps ->
                    "This PC can't emulate a gamepad (needs an up-to-date Linux server)"
                layout.usesKeys && Protocol.CAP_KEYS !in caps ->
                    "Update the PC server to use keyboard controls"
                else -> null
            }
            if (warning != null) {
                Text(
                    warning,
                    color = Color(0xFFFFC542),
                    fontSize = 11.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                )
            }
        }
    }
}

/** Press and hold to leave lock mode; a plain tap only says so. */
@Composable
private fun UnlockButton(onUnlock: () -> Unit) {
    val context = LocalContext.current
    val unlock by rememberUpdatedState(onUnlock)
    Text(
        "🔒 Hold to unlock",
        color = Color.White.copy(alpha = 0.6f),
        fontSize = 12.sp,
        modifier = Modifier
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = {
                        Toast.makeText(context, "Press and hold to unlock", Toast.LENGTH_SHORT).show()
                    },
                    onLongPress = { unlock() },
                )
            }
            .padding(horizontal = 14.dp, vertical = 8.dp),
    )
}

private fun Activity.isPinned(): Boolean =
    getSystemService(ActivityManager::class.java).lockTaskModeState !=
        ActivityManager.LOCK_TASK_MODE_NONE

private fun Activity.unpin() {
    if (!isPinned()) return
    try {
        stopLockTask()
    } catch (_: SecurityException) {
        // Pinned by the user from Recents, not by us: only they can undo it.
    }
}

private const val TICK_MS = 16L
private const val LOCK_POLL_MS = 400L
