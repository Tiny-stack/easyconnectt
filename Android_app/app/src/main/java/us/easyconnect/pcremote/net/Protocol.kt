package us.easyconnect.pcremote.net

import java.io.InputStream
import java.net.URLDecoder
import java.net.URLEncoder

/** Connection coordinates decoded from the pairing QR: {@code tcr://host:port/token}. */
data class PairInfo(
    val host: String,
    val port: Int,
    val token: String,
    /** The PC's computer name, once it has told us (the QR doesn't carry it). */
    val name: String = ""
) {
    companion object {
        /** Parses a scanned QR payload, or returns null if it isn't a valid pairing URI. */
        fun parse(raw: String): PairInfo? {
            val s = raw.trim()
            if (!s.startsWith("tcr://")) return null
            val rest = s.removePrefix("tcr://")
            val slash = rest.indexOf('/')
            if (slash <= 0 || slash == rest.length - 1) return null
            val hostPort = rest.substring(0, slash)
            val token = rest.substring(slash + 1)
            val colon = hostPort.lastIndexOf(':')
            if (colon <= 0) return null
            val host = hostPort.substring(0, colon)
            val port = hostPort.substring(colon + 1).toIntOrNull() ?: return null
            if (token.isBlank()) return null
            return PairInfo(host, port, token)
        }
    }
}

/** Parsed result of the server's handshake reply: its protocol version + capabilities. */
data class ServerHello(
    val version: Int,
    val caps: Set<String>,
    /** Long-lived device key, present only when we asked to be trusted and the PC agreed. */
    val key: String? = null,
    /** The PC's computer name; null from older servers. */
    val name: String? = null,
    /** Largest file the PC accepts, in bytes; 0 = no limit. */
    val maxFileBytes: Long = 0
)

/** Builds the newline-terminated command lines understood by the PC server. */
object Protocol {
    const val LEFT = "L"
    const val RIGHT = "R"
    const val MIDDLE = "M"

    /** Wire-protocol version this client speaks. */
    const val VERSION = 5

    // Capability tokens the server may advertise; check membership before using
    // a feature so this client stays compatible with older/newer servers.
    const val CAP_INPUT = "input"
    const val CAP_FILE = "file"
    const val CAP_MAXFILE = "maxfile"    // server honours MAXFILE and reports its own limit
    const val CAP_HSCROLL = "hscroll"
    const val CAP_PUSH = "push"          // server can send files to this phone
    const val CAP_KEYS = "keys"          // key down/up, extra mouse buttons, RESET
    const val CAP_GAMEPAD = "gamepad"    // virtual gamepad (Linux server)
    const val CAP_BROWSE = "browse"      // LS / GET / GETZIP (the PC may still have it switched off)

    /** Tells the PC the largest file we accept, in bytes (0 = no limit). */
    fun maxFile(bytes: Long) = "MAXFILE $bytes"

    /** Liveness probe; the server answers "PONG". Used by the heartbeat. */
    const val PING = "PING"

    // PC -> phone file transfer: the server sends "PUSH <size> <nameUrlEncoded>"
    // followed by raw bytes; we save to Downloads and reply with one of these.
    const val PUSH = "PUSH"
    fun pushOk(name: String) = "PUSHOK $name"
    fun pushErr(reason: String) = "PUSHERR $reason"

    /** [token] is the QR session token or a saved device key; [trust] asks the PC to remember us. */
    fun hello(token: String, trust: Boolean = false, deviceName: String = "") =
        "HELLO $token v$VERSION" + if (trust) {
            " trust" + if (deviceName.isNotBlank()) " name=" + URLEncoder.encode(deviceName, "UTF-8") else ""
        } else ""

    /**
     * Handshake for a short-lived second connection used only to upload a file.
     * The "data" marker tells the server not to treat it as the phone itself, so
     * a big upload never blocks the control connection's mouse/keyboard traffic.
     */
    fun helloData(token: String) = "HELLO $token v$VERSION data"

    private fun decodeExact(encoded: String): String? = try {
        URLDecoder.decode(encoded, "UTF-8").ifEmpty { null }
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun decodeName(encoded: String): String? = try {
        URLDecoder.decode(encoded, "UTF-8").trim().ifEmpty { null }
    } catch (_: IllegalArgumentException) {
        null
    }

    /**
     * Parses a handshake reply like {@code "OK v1 caps=input,file"}. Any reply
     * beginning with "OK" is a success; missing version/caps default sensibly so
     * an older server that just says "OK" still connects.
     */
    fun parseServerHello(reply: String): ServerHello {
        var version = 0
        var caps = emptySet<String>()
        var key: String? = null
        var name: String? = null
        var maxFileBytes = 0L
        for (tok in reply.split(' ')) {
            when {
                tok.startsWith("v") -> tok.drop(1).toIntOrNull()?.let { version = it }
                tok.startsWith("caps=") -> caps = tok.removePrefix("caps=")
                    .split(',').filter { it.isNotBlank() }.toSet()
                tok.startsWith("key=") -> key = tok.removePrefix("key=").ifBlank { null }
                tok.startsWith("name=") -> name = decodeName(tok.removePrefix("name="))
                tok.startsWith("maxfile=") ->
                    maxFileBytes = tok.removePrefix("maxfile=").toLongOrNull()?.coerceAtLeast(0) ?: 0
            }
        }
        return ServerHello(version, caps, key, name, maxFileBytes)
    }
    fun move(dx: Int, dy: Int) = "M $dx $dy"
    fun click(button: String) = "C $button"
    fun doubleClick(button: String) = "DC $button"
    fun down(button: String) = "DN $button"
    fun up(button: String) = "UP $button"
    fun scroll(amount: Int) = "SC $amount"
    fun scrollH(amount: Int) = "SCH $amount"
    fun type(text: String) = "K $text"

    // Virtual controller (see PROTOCOL.md). Needs CAP_KEYS / CAP_GAMEPAD.
    fun keyDown(key: String) = "KD $key"
    fun keyUp(key: String) = "KU $key"
    fun pad(plugged: Boolean) = "PAD ${if (plugged) 1 else 0}"
    fun padButton(button: String, down: Boolean) = "GB $button ${if (down) 1 else 0}"
    fun padStick(side: String, x: Int, y: Int) = "GS $side $x $y"
    fun padTrigger(side: String, value: Int) = "GT $side $value"
    const val RESET = "RESET"

    // File browsing, on a data connection (see PROTOCOL.md). Paths are relative to
    // the one folder the user shares on the PC.
    fun list(path: String) = "LS $path"
    fun get(path: String) = "GET $path"
    fun getZip(path: String) = "GETZIP $path"

    /** "/" for the top, else "/" before each URL-encoded name. */
    fun browsePath(names: List<String>): String =
        if (names.isEmpty()) "/" else names.joinToString("") { "/" + URLEncoder.encode(it, "UTF-8") }

    /**
     * Parses one line of an LSOK reply, "<d|f> <size> <mtimeSeconds> <nameEncoded>".
     * @return null if the line is malformed, or names something that isn't a plain name.
     */
    fun parseEntry(line: String): RemoteEntry? {
        val p = line.split(' ', limit = 4)
        if (p.size != 4) return null
        val isDir = when (p[0]) {
            "d" -> true
            "f" -> false
            else -> return null
        }
        val size = p[1].toLongOrNull()?.takeIf { it >= 0 } ?: return null
        val modified = p[2].toLongOrNull() ?: return null
        val name = decodeExact(p[3]) ?: return null
        if ('/' in name || '\\' in name || name == "." || name == "..") return null
        return RemoteEntry(name, isDir, size, modified)
    }

    /** Reads one UTF-8 line (up to '\n') straight from the socket stream. */
    fun readLine(input: InputStream): String? {
        val buf = StringBuilder()
        var any = false
        while (true) {
            val b = input.read()
            if (b == -1) break
            any = true
            if (b == '\n'.code) break
            if (b != '\r'.code) buf.append(b.toChar())
        }
        return if (!any && buf.isEmpty()) null else buf.toString()
    }
}
