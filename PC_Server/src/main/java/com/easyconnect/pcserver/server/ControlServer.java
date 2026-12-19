package com.easyconnect.pcserver.server;

import com.easyconnect.pcserver.browse.FileBrowser;
import com.easyconnect.pcserver.browse.FileBrowser.BrowseException;
import com.easyconnect.pcserver.input.InputController;
import com.easyconnect.pcserver.input.InputSession;
import com.easyconnect.pcserver.net.Protocol;
import com.easyconnect.pcserver.pairing.TrustedDevices;
import com.easyconnect.pcserver.transfer.FileReceiver;
import com.easyconnect.pcserver.transfer.ReceiveLimit;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.BindException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Accepts phone connections, enforces token auth, then dispatches input and
 * file-transfer commands. One handler thread per connection.
 */
public final class ControlServer {

    private final String token;
    private final InputController input;
    private final FileReceiver files;
    private final ServerListener listener;
    private final TrustedDevices trusted;
    private final ReceiveLimit receiveLimit;
    private final FileBrowser browser;
    private final String computerName = computerName();

    private static final boolean DEBUG = Boolean.getBoolean("pcremote.debug");
    private long moveLogCount;

    /**
     * A client holding something down that has said nothing for this long is
     * presumed gone, and its inputs are released. The phone pings every 5 s, so
     * this spans two missed heartbeats.
     */
    private static final long STALE_HOLD_NANOS = 12_000_000_000L;

    private final Set<ClientLink> links = ConcurrentHashMap.newKeySet();

    // The currently-connected phone we can push files to (PC -> phone). Assumes a
    // single controlling phone; a newer connection replaces the older one.
    private volatile ClientLink active;
    // Trusted-device id and socket of that phone, so revoking it can cut it off.
    private volatile String activeDeviceId;
    private volatile Socket activeSocket;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private volatile ServerSocket serverSocket;
    private volatile int port = -1;

    public ControlServer(String token, InputController input, FileReceiver files,
                         ServerListener listener, TrustedDevices trusted,
                         ReceiveLimit receiveLimit, FileBrowser browser) {
        this.token = token;
        this.browser = browser;
        this.receiveLimit = receiveLimit;
        this.trusted = trusted;
        this.input = input;
        this.files = files;
        this.listener = listener;
    }

    /**
     * Binds {@code preferredPort} (falling back to an ephemeral port if taken)
     * and starts the accept loop on a background thread.
     *
     * @return the port actually bound.
     */
    public int start(int preferredPort) throws IOException {
        ServerSocket ss;
        try {
            ss = new ServerSocket();
            ss.setReuseAddress(true);
            ss.bind(new InetSocketAddress(preferredPort));
        } catch (BindException be) {
            ss = new ServerSocket();
            ss.setReuseAddress(true);
            ss.bind(new InetSocketAddress(0));
        }
        this.serverSocket = ss;
        this.port = ss.getLocalPort();
        running.set(true);
        listener.onListening(port);

        Thread accept = new Thread(this::acceptLoop, "control-accept");
        accept.setDaemon(true);
        accept.start();

        Thread watchdog = new Thread(this::watchHeldInputs, "input-watchdog");
        watchdog.setDaemon(true);
        watchdog.start();
        return port;
    }

    public int port() {
        return port;
    }

    public void stop() {
        running.set(false);
        links.forEach(l -> l.session.close()); // never exit with keys held down
        ServerSocket ss = serverSocket;
        if (ss != null) {
            try {
                ss.close();
            } catch (IOException ignored) {
                // closing anyway
            }
        }
    }

    private void acceptLoop() {
        while (running.get()) {
            try {
                Socket client = serverSocket.accept();
                Thread t = new Thread(() -> handle(client), "control-client");
                t.setDaemon(true);
                t.start();
            } catch (IOException e) {
                if (running.get()) {
                    listener.onError("accept failed: " + e.getMessage());
                }
            }
        }
    }

    /**
     * A socket whose peer vanished can sit "open" indefinitely, so disconnect
     * cleanup alone can't be relied on to un-stick a held key.
     */
    private void watchHeldInputs() {
        while (running.get()) {
            try {
                Thread.sleep(1000);
            } catch (InterruptedException e) {
                return;
            }
            long now = System.nanoTime();
            for (ClientLink link : links) {
                if (now - link.lastHeardNanos > STALE_HOLD_NANOS && link.session.isHolding()) {
                    System.out.println("[input] client went silent — releasing held inputs.");
                    link.session.releaseAll();
                }
            }
        }
    }

    private void handle(Socket socket) {
        String remote = socket.getRemoteSocketAddress().toString();
        ClientLink link = null;
        boolean dataChannel = false;
        try (socket) {
            socket.setTcpNoDelay(true);
            InputStream in = socket.getInputStream();
            OutputStream out = socket.getOutputStream();

            String hello = Protocol.readLine(in);
            if (hello == null || !authorized(hello)) {
                reply(out, Protocol.DENIED);
                listener.onClientRejected(remote);
                return;
            }
            // A data channel is a throwaway second connection carrying one bulk
            // upload. It must not become the push target, and it must not look
            // like the phone connecting/disconnecting to the UI.
            dataChannel = isDataChannel(hello);
            link = new ClientLink(out, new InputSession(input));
            links.add(link);
            // First-time pairing (session token from the QR) + the phone asked to be
            // remembered -> mint a device key. A trusted-key login can't mint more.
            String deviceKey = null;
            if (!dataChannel && presentsSessionToken(hello) && asksToBeTrusted(hello)) {
                deviceKey = trusted.trust(fieldValue(hello, Protocol.NAME_FIELD));
            }
            if (!dataChannel) {
                this.active = link; // this phone can now receive PC -> phone pushes
                this.activeSocket = socket;
                // Which trusted device (if any) this session belongs to.
                String[] parts = hello.split("\\s+");
                this.activeDeviceId = deviceKey != null ? TrustedDevices.idOf(deviceKey)
                        : (!presentsSessionToken(hello) ? TrustedDevices.idOf(parts[1]) : null);
            }
            long maxFile = receiveLimit.bytes();
            link.send(Protocol.okLine(capabilities())
                    + " " + Protocol.NAME_FIELD + URLEncoder.encode(computerName, StandardCharsets.UTF_8)
                    + (maxFile > 0 ? " " + Protocol.MAXFILE_FIELD + maxFile : "")
                    + (deviceKey != null ? " " + Protocol.KEY_FIELD + deviceKey : ""));
            if (!dataChannel) {
                listener.onClientConnected(remote);
            }

            String line;
            while (running.get() && (line = Protocol.readLine(in)) != null) {
                link.lastHeardNanos = System.nanoTime();
                dispatch(line, in, link, dataChannel);
            }
        } catch (IOException e) {
            // client dropped
        } finally {
            if (link != null) {
                links.remove(link);
                link.session.close();
            }
            if (!dataChannel) {
                if (active == link) {
                    active = null; // only clear if a newer client hasn't replaced us
                    activeDeviceId = null;
                    activeSocket = null;
                }
                listener.onClientDisconnected(remote);
            }
        }
    }

    /**
     * Called when the trusted-device list was edited (by the GUI process). Drops
     * the current phone if its device was just forgotten, so "forget" takes
     * effect immediately instead of at its next reconnect.
     */
    public void onTrustChanged() {
        String id = activeDeviceId;
        Socket s = activeSocket;
        if (id != null && s != null && !trusted.contains(id)) {
            try {
                s.close();
            } catch (IOException ignored) {
                // closing anyway
            }
        }
    }

    /** Value of a {@code name=value} HELLO field (URL-decoded), or null. */
    private static String fieldValue(String hello, String prefix) {
        for (String field : hello.split("\\s+")) {
            if (field.startsWith(prefix)) {
                try {
                    return URLDecoder.decode(field.substring(prefix.length()), StandardCharsets.UTF_8);
                } catch (IllegalArgumentException e) {
                    return null;
                }
            }
        }
        return null;
    }

    private boolean presentsSessionToken(String hello) {
        String[] parts = hello.split("\\s+");
        return parts.length >= 2 && constantTimeEquals(token, parts[1]);
    }

    private static boolean asksToBeTrusted(String hello) {
        for (String field : hello.split("\\s+")) {
            if (Protocol.TRUST.equals(field)) {
                return true;
            }
        }
        return false;
    }

    /** True if the HELLO marks this connection as a bulk-upload data channel. */
    private static boolean isDataChannel(String hello) {
        for (String field : hello.split("\\s+")) {
            if (Protocol.DATA.equals(field)) {
                return true;
            }
        }
        return false;
    }

    /** Capabilities this server advertises, gated by what the input backend can do. */
    private String[] capabilities() {
        java.util.List<String> caps = new java.util.ArrayList<>();
        caps.add(Protocol.CAP_INPUT);
        caps.add(Protocol.CAP_FILE);
        caps.add(Protocol.CAP_PUSH); // this server can send files to the phone
        caps.add(Protocol.CAP_KEYS);
        caps.add(Protocol.CAP_MAXFILE);
        // Always offered; the PC's own switch decides whether a request is answered,
        // so turning browsing on needs no reconnect.
        caps.add(Protocol.CAP_BROWSE);
        if (input.supportsHorizontalScroll()) {
            caps.add(Protocol.CAP_HSCROLL);
        }
        if (input.supportsGamepad()) {
            caps.add(Protocol.CAP_GAMEPAD);
        }
        return caps.toArray(new String[0]);
    }

    private boolean authorized(String hello) {
        // "HELLO <token> [v<n>] [caps=...]" — the token is the second field; any
        // trailing version/capability fields are optional and ignored here, so
        // future clients can announce more without breaking auth.
        String[] parts = hello.split("\\s+");
        return parts.length >= 2
                && Protocol.HELLO.equals(parts[0])
                && (constantTimeEquals(token, parts[1]) || trusted.isTrusted(parts[1]));
    }

    private void dispatch(String line, InputStream in, ClientLink link, boolean dataChannel)
            throws IOException {
        if (line.isEmpty()) {
            return;
        }
        String[] p = line.split("\\s+");
        if (DEBUG && ("M".equals(p[0]) || "MA".equals(p[0]))) {
            if (moveLogCount < 15 || moveLogCount % 60 == 0) {
                System.out.println("[recv] " + line + "   (#" + moveLogCount + ")");
            }
            moveLogCount++;
        }
        switch (p[0]) {
            case "M"  -> input.moveRelative(intAt(p, 1), intAt(p, 2));
            case "MA" -> input.moveAbsolute(intAt(p, 1), intAt(p, 2));
            case "C"  -> input.click(argAt(p, 1, "L"));
            case "DC" -> input.doubleClick(argAt(p, 1, "L"));
            case "DN" -> link.session.mouseButton(argAt(p, 1, "L"), true);
            case "UP" -> link.session.mouseButton(argAt(p, 1, "L"), false);
            case "KD" -> link.session.key(argAt(p, 1, ""), true);
            case "KU" -> link.session.key(argAt(p, 1, ""), false);
            case "PAD" -> link.session.plugGamepad(intAt(p, 1) == 1);
            case "GB" -> link.session.gamepadButton(argAt(p, 1, ""), intAt(p, 2) == 1);
            case "GS" -> link.session.gamepadStick("R".equals(argAt(p, 1, "L")), intAt(p, 2), intAt(p, 3));
            case "GT" -> link.session.gamepadTrigger("R".equals(argAt(p, 1, "L")), intAt(p, 2));
            case "RESET" -> link.session.releaseAll();
            case "SC" -> input.scroll(intAt(p, 1));
            case "SCH" -> input.scrollHorizontal(intAt(p, 1));
            case "K"  -> input.type(line.length() > 2 ? line.substring(2) : "");
            case "PING" -> link.trySend(Protocol.PONG); // droppable; skipped during a push
            case Protocol.FILE -> receiveFile(p, in, link);
            // Browsing runs on data channels only, so a long download never holds up input.
            case Protocol.LS -> { if (dataChannel) browseList(p, link); }
            case Protocol.GET -> { if (dataChannel) browseGet(p, link, false); }
            case Protocol.GET_ZIP -> { if (dataChannel) browseGet(p, link, true); }
            case Protocol.MAXFILE -> link.maxReceiveBytes = Math.max(0, longAt(p, 1));
            // Acknowledgements for a PC -> phone push (see pushFile).
            case Protocol.PUSH_OK -> System.out.println("[push] phone saved: " + argAt(p, 1, "?"));
            case Protocol.PUSH_ERR -> listener.onError("phone couldn't save the file: " + argAt(p, 1, "?"));
            default -> { /* ignore unknown */ }
        }
    }

    private void browseList(String[] p, ClientLink link) throws IOException {
        try {
            FileBrowser.Listing listing = browser.list(browser.resolve(argAt(p, 1, "")));
            StringBuilder reply = new StringBuilder(Protocol.LS_OK).append(' ')
                    .append(listing.entries().size()).append(listing.truncated() ? " more" : "");
            for (FileBrowser.Entry e : listing.entries()) {
                reply.append('\n').append(e.dir() ? 'd' : 'f').append(' ').append(e.size()).append(' ')
                        .append(e.modifiedSeconds()).append(' ')
                        .append(URLEncoder.encode(e.name(), StandardCharsets.UTF_8));
            }
            link.send(reply.toString());
        } catch (BrowseException e) {
            link.send(Protocol.LS_ERR + " " + e.code());
        }
    }

    /** Sends a file, or a folder as a zip, to a phone that asked for it. */
    private void browseGet(String[] p, ClientLink link, boolean zip) throws IOException {
        Path temp = null;
        try {
            FileBrowser.Target target = browser.resolve(argAt(p, 1, ""));
            Path file;
            String name;
            if (zip) {
                temp = browser.zip(target);
                file = temp;
                name = FileBrowser.zipName(target);
            } else {
                file = target.real();
                if (!Files.isRegularFile(file)) {
                    throw new BrowseException("not-a-file");
                }
                name = file.getFileName().toString();
            }
            long size = Files.size(file);
            link.sendFile(Protocol.GET_OK + " " + size + " " + URLEncoder.encode(name, StandardCharsets.UTF_8),
                    file, size);
            listener.onFileSent(zip ? target.real() : file);
        } catch (BrowseException e) {
            link.send(Protocol.GET_ERR + " " + e.code());
        } finally {
            if (temp != null) {
                Files.deleteIfExists(temp);
            }
        }
    }

    private void receiveFile(String[] p, InputStream in, ClientLink link) throws IOException {
        if (p.length < 3) {
            link.send(Protocol.FILE_ERR + " bad-header");
            return;
        }
        long size;
        try {
            size = Long.parseLong(p[1]);
        } catch (NumberFormatException e) {
            link.send(Protocol.FILE_ERR + " bad-size");
            return;
        }
        if (size < 0) {
            link.send(Protocol.FILE_ERR + " bad-size");
            return;
        }
        String name = URLDecoder.decode(p[2], StandardCharsets.UTF_8);
        long limit = receiveLimit.bytes();
        if (limit > 0 && size > limit) {
            // Current apps check the limit before sending. One that didn't is still
            // writing, so read the payload away and the reply can reach it.
            in.skipNBytes(size);
            listener.onError("Refused " + name + ": " + overLimit(size, limit));
            link.send(Protocol.FILE_ERR + " too-large");
            return;
        }
        try {
            Path saved = files.receive(in, name, size);
            listener.onFileReceived(saved);
            link.send(Protocol.FILE_OK + " " + saved.getFileName());
        } catch (IOException e) {
            link.send(Protocol.FILE_ERR + " " + e.getMessage());
            throw e; // stream position is now unreliable — drop the connection
        }
    }

    /**
     * Sends a file from the PC to the currently-connected phone (PC -> phone).
     * Returns false (and notifies the UI) if no phone is connected.
     */
    public boolean pushFile(Path file) {
        ClientLink link = active;
        if (link == null) {
            listener.onError("No phone connected — can't send the file.");
            return false;
        }
        try {
            long size = Files.size(file);
            long limit = link.maxReceiveBytes;
            if (limit > 0 && size > limit) {
                listener.onError("Not sent, the phone's limit: " + overLimit(size, limit));
                return false;
            }
            link.pushFile(file);
            System.out.println("[push] sent " + file.getFileName() + " to phone");
            return true;
        } catch (IOException e) {
            listener.onError("Send to phone failed: " + e.getMessage());
            return false;
        }
    }

    /**
     * A connected client we can write to — replies AND server-initiated pushes.
     * All writes are serialised on one lock so a push and a reply (which run on
     * different threads) never interleave on the socket.
     *
     * The lock is a {@link ReentrantLock} rather than a monitor so a low-priority
     * reply (PONG) can be attempted with {@code tryLock} and skipped when a push
     * is streaming — otherwise the client handler thread would block for the whole
     * transfer waiting to answer a heartbeat, and stop reading/injecting mouse.
     */
    private static final class ClientLink {
        private final OutputStream out;
        private final java.util.concurrent.locks.ReentrantLock writeLock =
                new java.util.concurrent.locks.ReentrantLock();
        /** What this client is holding down; released when it goes away. */
        final InputSession session;
        volatile long lastHeardNanos = System.nanoTime();
        /** Largest file this phone accepts from us; 0 = no limit. */
        volatile long maxReceiveBytes;

        ClientLink(OutputStream out, InputSession session) {
            this.out = out;
            this.session = session;
        }

        void send(String lineText) throws IOException {
            writeLock.lock();
            try {
                out.write((lineText + "\n").getBytes(StandardCharsets.UTF_8));
                out.flush();
            } finally {
                writeLock.unlock();
            }
        }

        /**
         * Sends only if the lock is free right now — used for PONG so a heartbeat
         * during a push is silently skipped instead of blocking the reader. The
         * phone treats the push bytes it's receiving as proof of life anyway.
         */
        void trySend(String lineText) {
            if (!writeLock.tryLock()) {
                return; // a push is streaming; skip this heartbeat reply
            }
            try {
                out.write((lineText + "\n").getBytes(StandardCharsets.UTF_8));
                out.flush();
            } catch (IOException ignored) {
                // best effort
            } finally {
                writeLock.unlock();
            }
        }

        /** A header line, then exactly {@code size} bytes of {@code file}, as one unbroken write. */
        void sendFile(String header, Path file, long size) throws IOException {
            writeLock.lock();
            try (InputStream in = FileBrowser.open(file)) {
                out.write((header + "\n").getBytes(StandardCharsets.UTF_8));
                FileBrowser.copyExactly(in, out, size);
                out.flush();
            } finally {
                writeLock.unlock();
            }
        }

        void pushFile(Path file) throws IOException {
            long size = Files.size(file);
            String name = URLEncoder.encode(file.getFileName().toString(), StandardCharsets.UTF_8);
            writeLock.lock();
            try {
                out.write((Protocol.PUSH + " " + size + " " + name + "\n").getBytes(StandardCharsets.UTF_8));
                try (InputStream fin = Files.newInputStream(file)) {
                    fin.transferTo(out); // stream, don't buffer the whole file
                }
                out.flush();
            } finally {
                writeLock.unlock();
            }
        }
    }

    private static void reply(OutputStream out, String msg) throws IOException {
        out.write((msg + "\n").getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    private static int intAt(String[] a, int i) {
        try {
            return i < a.length ? Integer.parseInt(a[i]) : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static long longAt(String[] a, int i) {
        try {
            return i < a.length ? Long.parseLong(a[i]) : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static String overLimit(long size, long limit) {
        long mb = 1024L * 1024;
        // Round the size up so a file just over the limit never reads as equal to it.
        return Math.ceilDiv(size, mb) + " MB is over " + (limit / mb) + " MB";
    }

    /** What the phone shows next to this PC's address. */
    private static String computerName() {
        String name = System.getenv("COMPUTERNAME"); // Windows
        try {
            if (name == null || name.isBlank()) {
                Path file = Path.of("/etc/hostname");
                name = Files.isReadable(file) ? Files.readString(file).strip() : null;
            }
            if (name == null || name.isBlank()) {
                name = InetAddress.getLocalHost().getHostName();
            }
        } catch (IOException e) {
            System.err.println("[server] couldn't read the computer name: " + e.getMessage());
        }
        if (name == null || name.isBlank()) {
            return "PC";
        }
        return name.length() > 40 ? name.substring(0, 40) : name;
    }

    private static String argAt(String[] a, int i, String def) {
        return i < a.length ? a[i] : def;
    }

    private static boolean constantTimeEquals(String a, String b) {
        byte[] x = a.getBytes(StandardCharsets.UTF_8);
        byte[] y = b.getBytes(StandardCharsets.UTF_8);
        int diff = x.length ^ y.length;
        for (int i = 0; i < x.length && i < y.length; i++) {
            diff |= x[i] ^ y[i];
        }
        return diff == 0;
    }
}
