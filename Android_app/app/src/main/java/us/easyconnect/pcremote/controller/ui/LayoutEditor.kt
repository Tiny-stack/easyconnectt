package us.easyconnect.pcremote.controller.ui

import android.graphics.Bitmap
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import us.easyconnect.pcremote.controller.model.Anchor
import us.easyconnect.pcremote.controller.model.Control
import us.easyconnect.pcremote.controller.model.ControlSpec
import us.easyconnect.pcremote.controller.model.ControllerLayout
import us.easyconnect.pcremote.controller.model.LayoutJson
import us.easyconnect.pcremote.controller.model.Orientation
import us.easyconnect.pcremote.controller.model.Screen
import us.easyconnect.pcremote.controller.model.Shape
import java.util.UUID
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

/** Grid step used by "Snap", in layout units / screen-height fractions. */
private const val GRID = 0.02f

/**
 * Edit mode: tap to select, drag to move, drag the corner handle to resize.
 * Changes are only written to disk by "Save".
 */
@Composable
fun LayoutEditor(
    layout: ControllerLayout,
    dirty: Boolean,
    onChange: (ControllerLayout) -> Unit,
    onSave: () -> Boolean,
    onClose: () -> Unit,
) {
    var selectedId by remember { mutableStateOf<String?>(null) }
    var snap by remember { mutableStateOf(true) }
    var toolbarAtBottom by remember { mutableStateOf(false) }
    var showAddMenu by remember { mutableStateOf(false) }
    var showProperties by remember { mutableStateOf(false) }
    var pickingNewAction by remember { mutableStateOf(false) }
    var showLayoutDialog by remember { mutableStateOf(false) }
    var confirmDiscard by remember { mutableStateOf(false) }
    val textMeasurer = rememberTextMeasurer()
    var showBackgroundMenu by remember { mutableStateOf(false) }
    // A picked photo waiting to be cropped.
    var cropping by remember { mutableStateOf<Bitmap?>(null) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val selected = layout.controls.firstOrNull { it.id == selectedId }
    // The gesture loop outlives recompositions, so it reads through these.
    val currentLayout by rememberUpdatedState(layout)
    val change by rememberUpdatedState(onChange)
    val snapping by rememberUpdatedState(snap)

    fun replace(control: Control) {
        val latest = currentLayout
        change(latest.copy(controls = latest.controls.map { if (it.id == control.id) control else it }))
    }

    fun add(control: Control) {
        onChange(layout.copy(controls = layout.controls + control))
        selectedId = control.id
        // A new button asks straight away what it should do.
        if (control.spec is ControlSpec.Button) pickingNewAction = true else showProperties = true
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            try {
                cropping = withContext(Dispatchers.IO) { loadImage(context, uri) }
            } catch (e: Exception) { // unreadable, unsupported or no longer accessible
                Toast.makeText(context, "Couldn't open the image: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    fun pickImage() =
        picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))

    BackHandler { if (dirty) confirmDiscard = true else onClose() }

    ControllerSurface(layout.background) {
        Canvas(
            Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    val handleRadius = 28.dp.toPx()
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        val screen = Screen(size.width.toFloat(), size.height.toFloat())
                        val at = down.position
                        // The selected control's resize handle wins over anything under it.
                        val current = currentLayout.controls.firstOrNull { it.id == selectedId }
                        val resizing = current != null && screen.bounds(current).let {
                            hypot(at.x - it.right, at.y - it.bottom) <= handleRadius
                        }
                        val target = if (resizing) {
                            current
                        } else {
                            currentLayout.controls.lastOrNull {
                                screen.bounds(it).contains(at.x, at.y, Shape.ROUNDED)
                            }
                        }
                        selectedId = target?.id
                        if (target == null) return@awaitEachGesture
                        val start = screen.bounds(target)
                        var dragging = false
                        while (true) {
                            val event = awaitPointerEvent()
                            val c = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!c.pressed) break
                            val delta = c.position - at
                            if (!dragging && delta.getDistance() < viewConfiguration.touchSlop) continue
                            dragging = true
                            c.consume()
                            if (resizing) {
                                replace(resized(screen, target, delta, snapping))
                            } else {
                                var cx = start.centerX + delta.x
                                var cy = start.centerY + delta.y
                                if (snapping) {
                                    cx = snapTo(cx - size.width / 2f, GRID * screen.unit) + size.width / 2f
                                    cy = snapTo(cy, GRID * size.height)
                                }
                                replace(screen.moved(target, cx, cy))
                            }
                        }
                    }
                },
        ) {
            val screen = Screen(size.width, size.height)
            layout.controls.forEach { c ->
                drawControl(c, screen.bounds(c), textMeasurer, hint = c.bindingHint())
            }
            val s = layout.controls.firstOrNull { it.id == selectedId } ?: return@Canvas
            val b = screen.bounds(s)
            drawRect(
                Color.White,
                Offset(b.left, b.top),
                Size(b.width, b.height),
                style = Stroke(2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 10f))),
            )
            val handle = Offset(b.right, b.bottom)
            drawCircle(Color.White, 11.dp.toPx(), handle)
            drawCircle(Color(0xFF3D5AFE), 8.dp.toPx(), handle)
        }

        Surface(
            modifier = Modifier
                .align(if (toolbarAtBottom) Alignment.BottomCenter else Alignment.TopCenter)
                .padding(6.dp),
            shape = RoundedCornerShape(24.dp),
            color = Color(0xF2222532),
        ) {
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box {
                    ToolButton("＋ Add", enabled = layout.controls.size < LayoutJson.MAX_CONTROLS) {
                        showAddMenu = true
                    }
                    DropdownMenu(expanded = showAddMenu, onDismissRequest = { showAddMenu = false }) {
                        NewControl.entries.forEach { type ->
                            DropdownMenuItem(
                                text = { Text(type.title) },
                                onClick = {
                                    showAddMenu = false
                                    add(type.create())
                                },
                            )
                        }
                    }
                }
                ToolButton("Properties", enabled = selected != null) { showProperties = true }
                ToolButton("Copy", enabled = selected != null && layout.controls.size < LayoutJson.MAX_CONTROLS) {
                    selected?.let {
                        val copy = it.copy(id = newControlId(), y = (it.y + 0.08f).coerceAtMost(1f))
                        onChange(layout.copy(controls = layout.controls + copy))
                        selectedId = copy.id
                    }
                }
                ToolButton("Delete", enabled = selected != null) {
                    onChange(layout.copy(controls = layout.controls.filter { it.id != selectedId }))
                    selectedId = null
                }
                FilterChip(selected = snap, onClick = { snap = !snap }, label = { Text("Snap", fontSize = 12.sp) })
                Box {
                    ToolButton("Background") {
                        if (layout.background == null) pickImage() else showBackgroundMenu = true
                    }
                    DropdownMenu(
                        expanded = showBackgroundMenu,
                        onDismissRequest = { showBackgroundMenu = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text("Change image") },
                            onClick = {
                                showBackgroundMenu = false
                                pickImage()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Remove image") },
                            onClick = {
                                showBackgroundMenu = false
                                onChange(layout.copy(background = null))
                            },
                        )
                    }
                }
                ToolButton("Layout…") { showLayoutDialog = true }
                ToolButton("⇅") { toolbarAtBottom = !toolbarAtBottom }
                ToolButton(if (dirty) "Save •" else "Saved", enabled = dirty) { onSave() }
                ToolButton("Close") { if (dirty) confirmDiscard = true else onClose() }
            }
        }

        if (layout.controls.isEmpty()) {
            Text(
                "Empty layout — tap “＋ Add” to place a button, joystick, touchpad or trigger.",
                color = Color.Gray,
                modifier = Modifier.align(Alignment.Center).padding(24.dp),
            )
        }
    }

    // Last, so it covers the editor.
    cropping?.let { source ->
        CropScreen(
            source = source,
            onDone = {
                change(currentLayout.copy(background = it))
                cropping = null
            },
            onCancel = { cropping = null },
        )
    }

    if (pickingNewAction && selected != null) {
        val spec = selected.spec
        if (spec is ControlSpec.Button) {
            ActionPicker(
                title = "What should this button do?",
                onPick = {
                    replace(selected.copy(spec = spec.copy(action = it)))
                    pickingNewAction = false
                },
                onDismiss = { pickingNewAction = false },
            )
        }
    }

    if (showProperties && selected != null) {
        ControlProperties(
            control = selected,
            onChange = ::replace,
            onToFront = {
                onChange(layout.copy(controls = layout.controls.filter { it.id != selected.id } + selected))
            },
            onToBack = {
                onChange(layout.copy(controls = listOf(selected) + layout.controls.filter { it.id != selected.id }))
            },
            onDismiss = { showProperties = false },
        )
    }

    if (showLayoutDialog) {
        LayoutSettingsDialog(layout, onChange, onDismiss = { showLayoutDialog = false })
    }

    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text("Unsaved changes") },
            text = { Text("Save your changes to “${layout.name}” before closing?") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDiscard = false
                    if (onSave()) onClose()
                }) { Text("Save") }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { confirmDiscard = false }) { Text("Cancel") }
                    TextButton(onClick = {
                        confirmDiscard = false
                        onClose()
                    }) { Text("Discard") }
                }
            },
        )
    }
}

@Composable
private fun ToolButton(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    TextButton(onClick = onClick, enabled = enabled) { Text(label, fontSize = 13.sp) }
}

@Composable
private fun LayoutSettingsDialog(
    layout: ControllerLayout,
    onChange: (ControllerLayout) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember { mutableStateOf(layout.name) }
    var orientation by remember { mutableStateOf(layout.orientation) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Layout") },
        text = {
            Column {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(60) },
                    label = { Text("Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Orientation.entries.forEach { o ->
                        FilterChip(
                            selected = o == orientation,
                            onClick = { orientation = o },
                            label = { Text(o.name.lowercase().replaceFirstChar { it.uppercase() }) },
                        )
                    }
                }
                Text(
                    "Check positions after switching orientation.",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onChange(layout.copy(name = name.trim().ifEmpty { layout.name }, orientation = orientation))
                onDismiss()
            }) { Text("OK") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** The control types offered by "＋ Add", dropped in the middle of the screen. */
private enum class NewControl(val title: String) {
    BUTTON("Button"),
    JOYSTICK("Joystick"),
    TOUCHPAD("Touchpad"),
    TRIGGER("Trigger");

    fun create(): Control {
        val base = Control(
            id = newControlId(),
            anchor = Anchor.CENTER,
            x = 0f,
            y = 0.5f,
            width = 0.15f,
            height = 0.15f,
            spec = ControlSpec.Button(),
        )
        return when (this) {
            BUTTON -> base
            JOYSTICK -> base.copy(width = 0.36f, height = 0.36f, spec = ControlSpec.Joystick())
            TOUCHPAD -> base.copy(width = 0.8f, height = 0.5f, shape = Shape.ROUNDED, spec = ControlSpec.Touchpad())
            TRIGGER -> base.copy(width = 0.24f, height = 0.18f, shape = Shape.ROUNDED, spec = ControlSpec.Trigger())
        }
    }
}

private fun newControlId() = UUID.randomUUID().toString().take(8)

private fun snapTo(value: Float, step: Float) = (value / step).roundToInt() * step

/** Joysticks and round controls keep their proportions when resized. */
val Control.aspectLocked: Boolean
    get() = spec is ControlSpec.Joystick || shape == Shape.CIRCLE

/** Resizes by dragging the bottom-right corner; the top-left corner stays put. */
private fun resized(screen: Screen, control: Control, delta: Offset, snap: Boolean): Control {
    val start = screen.bounds(control)
    var width = control.width + delta.x / screen.unit
    var height = control.height + delta.y / screen.unit
    if (control.aspectLocked) {
        val ratio = control.height / control.width
        width = (width + height / ratio) / 2
        if (snap) width = snapTo(width, GRID)
        // Rounding can put this a hair under MIN_SIZE, and coerceIn rejects an empty range.
        val maxWidth = min(Control.MAX_WIDTH, Control.MAX_HEIGHT / ratio).coerceAtLeast(Control.MIN_SIZE)
        width = width.coerceIn(Control.MIN_SIZE, maxWidth)
        height = (width * ratio).coerceAtLeast(Control.MIN_SIZE)
    } else {
        if (snap) {
            width = snapTo(width, GRID)
            height = snapTo(height, GRID)
        }
        width = width.coerceIn(Control.MIN_SIZE, Control.MAX_WIDTH)
        height = height.coerceIn(Control.MIN_SIZE, Control.MAX_HEIGHT)
    }
    return screen.moved(
        control.copy(width = width, height = height),
        start.left + width * screen.unit / 2,
        start.top + height * screen.unit / 2,
    )
}
