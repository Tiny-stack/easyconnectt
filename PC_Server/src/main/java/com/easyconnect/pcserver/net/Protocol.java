package com.easyconnect.pcserver.net;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * Wire protocol shared with the Android client.
 *
 * <p>Transport: plain TCP. All control messages are UTF-8 text lines terminated
 * by {@code '\n'}. File transfer switches to raw bytes for exactly the declared
 * length, then returns to line mode.
 *
 * <pre>
 * Handshake (version-negotiated):
 *   client -> "HELLO &lt;tokenHex&gt; [v&lt;n&gt;] [data] [caps=a,b,...]"  extra fields optional
 *   server -> "OK v&lt;n&gt; caps=a,b,..."  | "DENIED"
 *
 * A HELLO carrying the bare word "data" marks a short-lived <em>data channel</em>:
 * a second connection used only for a bulk file upload. It is authenticated the
 * same way, but the server does not treat it as "the phone" — it never becomes
 * the push target and raises no connected/disconnected events. This keeps the
 * control connection free to carry mouse/keyboard while a big file uploads.
 *
 * The server always answers a good token with an "OK " line that carries its
 * protocol version and a comma-separated capability list. Clients must treat any
 * reply starting with "OK" as success and parse the caps that follow, so a newer
 * server advertising extra capabilities never breaks an older client.
 *
 * Input commands (client -> server):
 *   M  &lt;dx&gt; &lt;dy&gt;      relative mouse move
 *   MA &lt;x&gt; &lt;y&gt;        absolute mouse move
 *   C  &lt;btn&gt;          click            (btn = L | R | M)
 *   DC &lt;btn&gt;          double click
 *   DN &lt;btn&gt;          button press     (drag start)
 *   UP &lt;btn&gt;          button release   (drag end)
 *   SC &lt;amount&gt;       scroll wheel     (negative = up)
 *   SCH &lt;amount&gt;      horizontal scroll (negative = left; needs "hscroll" cap)
 *   K  &lt;text...&gt;      type unicode text
 *   KD &lt;key&gt;          key press        (needs "keys" cap; names in KeyCodes)
 *   KU &lt;key&gt;          key release
 *   PAD &lt;0|1&gt;         unplug / plug the virtual gamepad (needs "gamepad" cap)
 *   GB &lt;button&gt; &lt;0|1&gt; gamepad button release / press
 *   GS &lt;L|R&gt; &lt;x&gt; &lt;y&gt; gamepad stick    (-32767..32767, positive y = down)
 *   GT &lt;L|R&gt; &lt;value&gt;  gamepad trigger  (0..255)
 *   RESET            release everything this connection is holding
 *   MAXFILE &lt;bytes&gt;  largest file the phone accepts (needs "maxfile" cap)
 *   PING             -> server replies "PONG"
 *
 * File transfer (client -> server):
 *   "FILE &lt;sizeBytes&gt; &lt;nameUrlEncoded&gt;" then &lt;sizeBytes&gt; raw bytes
 *   server -> "FILEOK &lt;savedName&gt;" | "FILEERR &lt;reason&gt;"
 *
 * File transfer (server -> client, i.e. PC -&gt; phone):
 *   "PUSH &lt;sizeBytes&gt; &lt;nameUrlEncoded&gt;" then &lt;sizeBytes&gt; raw bytes
 *   client -> "PUSHOK &lt;savedName&gt;" | "PUSHERR &lt;reason&gt;"
 * The phone saves the file to its Downloads folder. Same framing as FILE, just
 * the other direction, so both peers reuse the read-N-bytes logic.
 *
 * File browsing (client -> server, on a data channel only; needs "browse"):
 *   "LS &lt;path&gt;"     server -> "LSOK &lt;count&gt; [more]" then &lt;count&gt; lines
 *                      "&lt;d|f&gt; &lt;size&gt; &lt;mtimeSeconds&gt; &lt;nameUrlEncoded&gt;"  | "LSERR &lt;why&gt;"
 *   "GET &lt;path&gt;"    server -> "GETOK &lt;size&gt; &lt;nameUrlEncoded&gt;" then &lt;size&gt; raw bytes | "GETERR &lt;why&gt;"
 *   "GETZIP &lt;path&gt;" the same for a folder, sent as a zip
 * A path is "/" or "/"-separated URL-encoded names, relative to the one folder
 * the user shares on the PC. Browsing is off until the user turns it on.
 * </pre>
 */
public final class Protocol {

    public static final String HELLO   = "HELLO";
    public static final String OK      = "OK";
    public static final String DENIED  = "DENIED";
    public static final String PONG    = "PONG";
    public static final String FILE    = "FILE";
    public static final String FILE_OK = "FILEOK";
    public static final String FILE_ERR = "FILEERR";
    public static final String PUSH     = "PUSH";     // PC -> phone file transfer
    public static final String PUSH_OK  = "PUSHOK";
    public static final String PUSH_ERR = "PUSHERR";

    // File browsing (data channel only). See the class docs.
    public static final String LS = "LS";
    public static final String LS_OK = "LSOK";
    public static final String LS_ERR = "LSERR";
    public static final String GET = "GET";
    public static final String GET_ZIP = "GETZIP";
    public static final String GET_OK = "GETOK";
    public static final String GET_ERR = "GETERR";

    /** Client -> server: "MAXFILE <bytes>", the largest push the phone accepts (0 = no limit). */
    public static final String MAXFILE = "MAXFILE";
    /** Prefix of the server's own receive limit, in bytes, in the OK reply (absent = no limit). */
    public static final String MAXFILE_FIELD = "maxfile=";

    /** HELLO marker for a bulk-upload data channel (see the class docs). */
    public static final String DATA = "data";

    /** HELLO field: "remember this phone" — server answers with {@code key=<deviceKey>}. */
    public static final String TRUST = "trust";
    /** HELLO field prefix carrying the phone's URL-encoded display name (with {@code trust}). */
    public static final String NAME_FIELD = "name=";
    /** Prefix of the device key in the OK reply. */
    public static final String KEY_FIELD = "key=";

    /** Current wire-protocol version, advertised in the handshake. */
    public static final int VERSION = 5;

    // Capability tokens advertised in the handshake. Add new ones here as
    // features land (e.g. "video"); older peers simply ignore
    // capabilities they don't recognise.
    public static final String CAP_INPUT   = "input";
    public static final String CAP_FILE    = "file";
    public static final String CAP_HSCROLL = "hscroll";
    public static final String CAP_PUSH    = "push";  // server can send files to the phone
    public static final String CAP_KEYS    = "keys";  // KD / KU / RESET and X1/X2 mouse buttons
    public static final String CAP_GAMEPAD = "gamepad"; // PAD / GB / GS / GT
    public static final String CAP_MAXFILE = "maxfile"; // MAXFILE, and maxfile= in the OK reply
    public static final String CAP_BROWSE = "browse";   // LS / GET / GETZIP (the PC may still have it switched off)

    /** URI scheme encoded into the pairing QR: {@code tcr://host:port/tokenHex}. */
    public static final String QR_SCHEME = "tcr";

    private Protocol() {
    }

    /** Builds the success handshake line, e.g. {@code "OK v1 caps=input,file"}. */
    public static String okLine(String... caps) {
        return OK + " v" + VERSION + " caps=" + String.join(",", caps);
    }

    /**
     * Reads a single UTF-8 line (up to and excluding {@code '\n'}) directly from
     * the raw stream, leaving the stream positioned right after the newline.
     * We avoid {@link java.io.BufferedReader} on purpose so that raw file bytes
     * following a header line are not swallowed by a reader's buffer.
     *
     * @return the line, or {@code null} at end of stream.
     */
    public static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream(64);
        int b;
        boolean any = false;
        while ((b = in.read()) != -1) {
            any = true;
            if (b == '\n') {
                break;
            }
            if (b != '\r') {
                buf.write(b);
            }
        }
        if (!any && buf.size() == 0) {
            return null;
        }
        return buf.toString(StandardCharsets.UTF_8);
    }
}
