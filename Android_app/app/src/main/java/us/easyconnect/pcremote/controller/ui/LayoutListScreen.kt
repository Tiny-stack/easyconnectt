package us.easyconnect.pcremote.controller.ui

import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import us.easyconnect.pcremote.controller.LayoutRepository
import us.easyconnect.pcremote.controller.model.ControllerLayout
import us.easyconnect.pcremote.controller.model.LayoutJson
import java.io.ByteArrayOutputStream
import java.io.IOException

/** Room for a background image plus controls; stops an accidental huge file being read. */
private const val MAX_IMPORT_BYTES = LayoutJson.MAX_BACKGROUND_CHARS + 512 * 1024

/**
 * Pick, create, import, export and delete controller layouts.
 *
 * @param onOpen opens a layout; the flag starts it in edit mode.
 */
@Composable
fun LayoutListScreen(
    repo: LayoutRepository,
    onOpen: (ControllerLayout, edit: Boolean) -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val mine by repo.userLayouts.collectAsStateWithLifecycle()
    var deleting by remember { mutableStateOf<ControllerLayout?>(null) }
    // Survives the trip to the system file picker.
    var exportingId by rememberSaveable { mutableStateOf<String?>(null) }

    fun toast(message: String) = Toast.makeText(context, message, Toast.LENGTH_LONG).show()

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            try {
                val text = withContext(Dispatchers.IO) { readText(context, uri) }
                toast("Imported “${repo.import(text).name}”")
            } catch (e: Exception) {
                toast("Import failed: ${e.message}")
            }
        }
    }

    val exporter = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        val layout = exportingId?.let(repo::find)
        exportingId = null
        if (uri == null || layout == null) return@rememberLauncherForActivityResult
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val out = context.contentResolver.openOutputStream(uri, "wt")
                        ?: throw IOException("can't open the file")
                    out.use { it.write(LayoutJson.encode(layout).toByteArray()) }
                }
                toast("Exported “${layout.name}”")
            } catch (e: Exception) {
                toast("Export failed: ${e.message}")
            }
        }
    }

    BackHandler(onBack = onBack)

    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Controller layouts",
                fontSize = 22.sp,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f),
            )
            OutlinedButton(onClick = onBack) { Text("Done") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 8.dp)) {
            Button(onClick = { onOpen(repo.blank(), true) }) { Text("＋ New layout") }
            // Many file managers don't label .json files, so accept anything.
            OutlinedButton(onClick = { importer.launch(arrayOf("*/*")) }) { Text("Import .json") }
        }

        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item { SectionTitle("My layouts") }
            if (mine.isEmpty()) {
                item {
                    Text(
                        "None yet. Create one, or customise a built-in.",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            val card: @Composable (ControllerLayout) -> Unit = { layout ->
                LayoutCard(
                    layout = layout,
                    onPlay = { onOpen(layout, false) },
                    onEdit = { onOpen(if (layout.builtIn) repo.copyOf(layout) else layout, true) },
                    onDuplicate = {
                        try {
                            repo.save(repo.copyOf(layout))
                        } catch (e: IOException) {
                            toast("Couldn't copy: ${e.message}")
                        }
                    },
                    onExport = {
                        exportingId = layout.id
                        exporter.launch(fileName(layout.name))
                    },
                    onDelete = { deleting = layout },
                )
            }
            items(mine, key = { it.id }) { card(it) }
            item { SectionTitle("Built-in") }
            items(repo.builtIns, key = { it.id }) { card(it) }
        }
    }

    deleting?.let { layout ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete layout?") },
            text = { Text("“${layout.name}” will be removed from this phone.") },
            confirmButton = {
                TextButton(onClick = {
                    repo.delete(layout.id)
                    deleting = null
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, fontSize = 15.sp, modifier = Modifier.padding(top = 6.dp))
}

@Composable
private fun LayoutCard(
    layout: ControllerLayout,
    onPlay: () -> Unit,
    onEdit: () -> Unit,
    onDuplicate: () -> Unit,
    onExport: () -> Unit,
    onDelete: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 4.dp)) {
            Text(layout.name, fontSize = 16.sp)
            Text(
                "${layout.controls.size} controls · ${layout.orientation.name.lowercase()}" +
                    if (layout.usesGamepad) " · gamepad" else "",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onPlay) { Text("▶ Play") }
                TextButton(onClick = onEdit) { Text(if (layout.builtIn) "Customise" else "Edit") }
                Box {
                    TextButton(onClick = { menu = true }) { Text("⋮") }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text("Duplicate") }, onClick = { menu = false; onDuplicate() })
                        DropdownMenuItem(text = { Text("Export .json") }, onClick = { menu = false; onExport() })
                        if (!layout.builtIn) {
                            DropdownMenuItem(text = { Text("Delete") }, onClick = { menu = false; onDelete() })
                        }
                    }
                }
            }
        }
    }
}

private fun fileName(layoutName: String): String =
    layoutName.replace(Regex("""[^\p{L}\p{N} _-]"""), "").trim().ifEmpty { "layout" } + ".json"

private fun readText(context: Context, uri: Uri): String {
    val input = context.contentResolver.openInputStream(uri) ?: throw IOException("can't open the file")
    input.use {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        while (true) {
            val n = it.read(buffer)
            if (n < 0) break
            out.write(buffer, 0, n)
            if (out.size() > MAX_IMPORT_BYTES) throw IOException("file is too large to be a layout")
        }
        return out.toString("UTF-8")
    }
}
