package us.easyconnect.pcremote.controller

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import us.easyconnect.pcremote.controller.model.ControllerLayout
import us.easyconnect.pcremote.controller.model.LayoutFormatException
import us.easyconnect.pcremote.controller.model.LayoutJson
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * The layouts available to the user: the built-in ones shipped as JSON assets
 * (read only) and the user's own, one `<id>.json` file each in [dir].
 *
 * @param builtInSources the JSON text of each built-in layout, in display order.
 */
class LayoutRepository(
    private val dir: File,
    builtInSources: () -> List<String>,
) {
    val builtIns: List<ControllerLayout> by lazy {
        builtInSources().map { LayoutJson.decode(it, builtIn = true) }
    }

    private val _userLayouts = MutableStateFlow(load())

    /** The user's layouts, sorted by name. */
    val userLayouts: StateFlow<List<ControllerLayout>> = _userLayouts

    fun find(id: String): ControllerLayout? =
        _userLayouts.value.firstOrNull { it.id == id } ?: builtIns.firstOrNull { it.id == id }

    /** Writes a user layout, replacing any with the same id. */
    @Throws(IOException::class)
    fun save(layout: ControllerLayout) {
        require(!layout.builtIn) { "built-in layouts are read only" }
        require(SAFE_ID.matches(layout.id)) { "unsafe layout id" }
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("can't create $dir")
        // Write beside, then rename: a crash can't leave a half-written layout.
        val temp = File(dir, "${layout.id}.json.tmp")
        temp.writeText(LayoutJson.encode(layout))
        if (!temp.renameTo(file(layout.id))) {
            temp.delete()
            throw IOException("can't save the layout")
        }
        _userLayouts.value = sorted(_userLayouts.value.filter { it.id != layout.id } + layout)
    }

    fun delete(id: String) {
        if (_userLayouts.value.none { it.id == id }) return
        file(id).delete()
        _userLayouts.value = _userLayouts.value.filter { it.id != id }
    }

    /** An unsaved, editable copy under a fresh id and an unused name. */
    fun copyOf(source: ControllerLayout, name: String = "${source.name} (copy)"): ControllerLayout =
        source.copy(id = newId(), name = unusedName(name), builtIn = false)

    /** A new empty layout, not yet saved. */
    fun blank(name: String = "My layout") = ControllerLayout(id = newId(), name = unusedName(name))

    /**
     * Adds a layout from an external file's text. It always gets a new id, so an
     * import can never overwrite an existing layout.
     */
    @Throws(LayoutFormatException::class, IOException::class)
    fun import(text: String): ControllerLayout {
        val layout = LayoutJson.decode(text)
        val copy = copyOf(layout, layout.name)
        save(copy)
        return copy
    }

    private fun unusedName(wanted: String): String {
        val taken = (_userLayouts.value + builtIns).map { it.name }.toSet()
        if (wanted !in taken) return wanted
        return generateSequence(2) { it + 1 }.map { "$wanted $it" }.first { it !in taken }
    }

    private fun load(): List<ControllerLayout> = sorted(
        dir.listFiles { f -> f.isFile && f.name.endsWith(".json") }.orEmpty().mapNotNull { f ->
            try {
                // The file name is authoritative for the id.
                val id = f.name.removeSuffix(".json")
                LayoutJson.decode(f.readText()).copy(id = id).takeIf { SAFE_ID.matches(id) }
            } catch (_: Exception) {
                null // a damaged file shouldn't take the whole list down
            }
        },
    )

    private fun sorted(list: List<ControllerLayout>) = list.sortedBy { it.name.lowercase() }

    private fun file(id: String) = File(dir, "$id.json")

    private fun newId() = UUID.randomUUID().toString()

    private companion object {
        val SAFE_ID = Regex("[A-Za-z0-9_-]{1,60}")
    }
}
