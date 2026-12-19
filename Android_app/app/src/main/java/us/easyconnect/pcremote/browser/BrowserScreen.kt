package us.easyconnect.pcremote.browser

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import us.easyconnect.pcremote.formatBytes
import us.easyconnect.pcremote.net.BrowseException
import us.easyconnect.pcremote.net.Protocol
import us.easyconnect.pcremote.net.RemoteClient
import us.easyconnect.pcremote.net.RemoteEntry
import java.io.IOException
import java.text.DateFormat
import java.util.Date

private sealed interface Load {
    data object Loading : Load
    data class Ready(val entries: List<RemoteEntry>, val truncated: Boolean) : Load
    data class Failed(val message: String) : Load
}

/** What is being downloaded; a null [fraction] means the PC is still preparing it. */
private data class Transfer(val name: String, val fraction: Float?)

/** A download waiting for a yes. */
private data class Ask(val entry: RemoteEntry, val zip: Boolean)

/**
 * Browse the folder the PC shares and download from it into this phone's
 * Downloads folder. Back goes up a folder, and leaves from the top.
 */
@Composable
fun BrowserScreen(client: RemoteClient, pcName: String, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var path by remember { mutableStateOf(emptyList<String>()) }
    var load by remember { mutableStateOf<Load>(Load.Loading) }
    var refresh by remember { mutableIntStateOf(0) }
    var transfer by remember { mutableStateOf<Transfer?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    var asking by remember { mutableStateOf<Ask?>(null) }
    var confirmLeave by remember { mutableStateOf(false) }

    // Restarts when the folder changes, and cancels a listing still in flight.
    LaunchedEffect(path, refresh) {
        load = Load.Loading
        load = try {
            val listing = client.list(Protocol.browsePath(path)).sorted()
            Load.Ready(listing.entries, listing.truncated)
        } catch (e: CancellationException) {
            throw e
        } catch (e: BrowseException) {
            Load.Failed(explain(e.code))
        } catch (e: IOException) {
            Load.Failed("Couldn't reach the PC: ${e.message ?: "connection problem"}")
        }
    }

    fun download(entry: RemoteEntry, zip: Boolean) {
        val label = if (zip) "${entry.name}.zip" else entry.name
        transfer = Transfer(label, null)
        job = scope.launch {
            try {
                client.download(Protocol.browsePath(path + entry.name), zip) { saved, total ->
                    transfer = Transfer(label, if (total > 0) saved.toFloat() / total else 1f)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: BrowseException) {
                Toast.makeText(context, explain(e.code), Toast.LENGTH_LONG).show()
            } catch (e: IOException) {
                Toast.makeText(context, "Download failed: ${e.message}", Toast.LENGTH_LONG).show()
            } finally {
                transfer = null
                job = null
            }
        }
    }

    BackHandler {
        when {
            transfer != null -> confirmLeave = true
            path.isNotEmpty() -> path = path.dropLast(1)
            else -> onBack()
        }
    }

    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 12.dp, vertical = 8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 8.dp)) {
                Text(
                    pcName.ifBlank { "PC" } + " files",
                    fontSize = 18.sp,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "/" + path.joinToString("/"),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            TextButton(onClick = { refresh++ }) { Text("↻") }
            OutlinedButton(onClick = { if (transfer != null) confirmLeave = true else onBack() }) {
                Text("Done")
            }
        }
        if (path.isNotEmpty()) {
            TextButton(onClick = { path = path.dropLast(1) }) { Text("‹  Up") }
        }
        HorizontalDivider()

        Box(Modifier.weight(1f).fillMaxWidth()) {
            when (val l = load) {
                Load.Loading -> Text(
                    "Loading…",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.align(Alignment.Center),
                )

                is Load.Failed -> Column(
                    Modifier.align(Alignment.Center).padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(l.message, color = MaterialTheme.colorScheme.error)
                    OutlinedButton(onClick = { refresh++ }) { Text("Try again") }
                }

                is Load.Ready -> if (l.entries.isEmpty()) {
                    Text(
                        "This folder is empty.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.align(Alignment.Center),
                    )
                } else {
                    LazyColumn(Modifier.fillMaxSize()) {
                        items(l.entries, key = { it.name }) { entry ->
                            EntryRow(
                                entry = entry,
                                onOpen = {
                                    when {
                                        entry.isDir -> path = path + entry.name
                                        transfer != null -> busy(context)
                                        else -> asking = Ask(entry, zip = false)
                                    }
                                },
                                onZip = {
                                    if (transfer != null) busy(context) else asking = Ask(entry, zip = true)
                                },
                            )
                        }
                        if (l.truncated) {
                            item {
                                Text(
                                    "Only the first ${l.entries.size} items are shown.",
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(12.dp),
                                )
                            }
                        }
                    }
                }
            }
        }

        transfer?.let { t ->
            HorizontalDivider()
            Row(
                Modifier.fillMaxWidth().padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(
                        if (t.fraction == null) "Preparing ${t.name}…" else "Downloading ${t.name}",
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (t.fraction == null) {
                        LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 6.dp))
                    } else {
                        LinearProgressIndicator(
                            progress = { t.fraction },
                            modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                        )
                    }
                }
                TextButton(onClick = { job?.cancel() }) { Text("Cancel") }
            }
        }
    }

    asking?.let { ask ->
        AlertDialog(
            onDismissRequest = { asking = null },
            title = { Text(if (ask.zip) "Download folder?" else "Download file?") },
            text = {
                Text(
                    if (ask.zip) {
                        "“${ask.entry.name}” will be zipped on the PC and saved to this phone's Downloads."
                    } else {
                        "“${ask.entry.name}” (${formatBytes(ask.entry.size)}) will be saved to this phone's Downloads."
                    },
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    asking = null
                    download(ask.entry, ask.zip)
                }) { Text("Download") }
            },
            dismissButton = { TextButton(onClick = { asking = null }) { Text("Cancel") } },
        )
    }

    if (confirmLeave) {
        AlertDialog(
            onDismissRequest = { confirmLeave = false },
            title = { Text("Stop the download?") },
            text = { Text("Leaving cancels “${transfer?.name.orEmpty()}”.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmLeave = false
                    job?.cancel()
                    onBack()
                }) { Text("Stop and leave") }
            },
            dismissButton = { TextButton(onClick = { confirmLeave = false }) { Text("Keep downloading") } },
        )
    }
}

@Composable
private fun EntryRow(entry: RemoteEntry, onOpen: () -> Unit, onZip: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(vertical = 6.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(if (entry.isDir) "📁" else "📄", fontSize = 22.sp, modifier = Modifier.padding(end = 12.dp))
        Column(Modifier.weight(1f)) {
            Text(entry.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val date = DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(entry.modifiedSeconds * 1000))
            Text(
                if (entry.isDir) date else "${formatBytes(entry.size)}  ·  $date",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (entry.isDir) TextButton(onClick = onZip) { Text("ZIP") }
    }
}

private fun busy(context: android.content.Context) {
    Toast.makeText(context, "Wait for the current download to finish", Toast.LENGTH_SHORT).show()
}

/** What a refusal from the PC means, in words. */
private fun explain(code: String) = when (code) {
    "disabled" -> "File browsing is turned off on the PC. Turn it on in the PC window, under “File browsing…”."
    "unavailable" -> "The folder the PC shares isn't available right now."
    "not-found" -> "That no longer exists on the PC."
    "denied" -> "The PC doesn't allow access to that."
    "not-a-folder" -> "That isn't a folder."
    "not-a-file" -> "That isn't a file."
    "too-large" -> "That folder is too big to zip. Open it and download files one at a time."
    "over-limit" -> "That's larger than the receive limit in this app's settings."
    "bad-path" -> "The PC didn't understand that location."
    else -> "The PC couldn't do that ($code)."
}
