package us.easyconnect.pcremote.controller.model

/**
 * The keyboard keys a layout can use. [Key.name] goes on the wire (`KD W`) and
 * into layout files, so it must match the server's KeyCodes.java.
 */
object KeyCatalog {

    data class Key(val name: String, val label: String, val short: String = label)

    data class Group(val title: String, val keys: List<Key>)

    private fun chars(s: String) = s.map { Key(it.toString(), it.toString()) }

    val modifiers = listOf(
        Key("LCTRL", "Ctrl", "Ctrl"),
        Key("LSHIFT", "Shift", "Shift"),
        Key("LALT", "Alt", "Alt"),
        Key("LMETA", "Win / Super", "Win"),
        Key("RCTRL", "Right Ctrl", "RCtrl"),
        Key("RSHIFT", "Right Shift", "RShift"),
        Key("RALT", "Right Alt", "RAlt"),
        Key("RMETA", "Right Win", "RWin"),
    )

    val groups = listOf(
        Group(
            "Common",
            listOf(
                Key("SPACE", "Space"), Key("ENTER", "Enter"), Key("ESC", "Esc"),
                Key("TAB", "Tab"), Key("BACKSPACE", "Backspace", "Bksp"),
                Key("UP", "Up arrow", "↑"), Key("DOWN", "Down arrow", "↓"),
                Key("LEFT", "Left arrow", "←"), Key("RIGHT", "Right arrow", "→"),
            ),
        ),
        Group("Letters", chars("ABCDEFGHIJKLMNOPQRSTUVWXYZ")),
        Group("Numbers", chars("1234567890")),
        Group("Function", (1..12).map { Key("F$it", "F$it") }),
        Group("Modifiers", modifiers),
        Group(
            "Symbols",
            listOf(
                Key("MINUS", "-"), Key("EQUALS", "="), Key("LBRACKET", "["), Key("RBRACKET", "]"),
                Key("BACKSLASH", "\\"), Key("SEMICOLON", ";"), Key("APOSTROPHE", "'"),
                Key("GRAVE", "`"), Key("COMMA", ","), Key("PERIOD", "."), Key("SLASH", "/"),
            ),
        ),
        Group(
            "Navigation",
            listOf(
                Key("INSERT", "Insert", "Ins"), Key("DELETE", "Delete", "Del"),
                Key("HOME", "Home"), Key("END", "End"),
                Key("PAGEUP", "Page Up", "PgUp"), Key("PAGEDOWN", "Page Down", "PgDn"),
                Key("CAPSLOCK", "Caps Lock", "Caps"), Key("MENU", "Menu"),
                Key("PRINTSCREEN", "Print Screen", "PrtSc"),
                Key("SCROLLLOCK", "Scroll Lock", "ScrLk"), Key("PAUSE", "Pause"),
            ),
        ),
        Group(
            "Numpad",
            (0..9).map { Key("NUM$it", "Num $it") } + listOf(
                Key("NUMADD", "Num +"), Key("NUMSUB", "Num -"), Key("NUMMUL", "Num *"),
                Key("NUMDIV", "Num /"), Key("NUMDOT", "Num ."), Key("NUMENTER", "Num Enter"),
                Key("NUMLOCK", "Num Lock"),
            ),
        ),
        Group(
            "Media (Linux PC only)",
            listOf(
                Key("PLAYPAUSE", "Play / Pause", "⏯"), Key("PREVTRACK", "Previous track", "⏮"),
                Key("NEXTTRACK", "Next track", "⏭"), Key("VOLUMEDOWN", "Volume down", "Vol-"),
                Key("VOLUMEUP", "Volume up", "Vol+"), Key("MUTE", "Mute"),
            ),
        ),
    )

    private val byName: Map<String, Key> = groups.flatMap { it.keys }.associateBy { it.name }

    val names: Set<String> get() = byName.keys

    fun isKnown(name: String) = name in byName
    fun isModifier(name: String) = modifiers.any { it.name == name }
    fun label(name: String) = byName[name]?.label ?: name
    fun short(name: String) = byName[name]?.short ?: name
}
