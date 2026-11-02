package com.easyconnect.pcserver.pairing;

import java.io.IOException;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Persistent set of phones that scanned the QR once and asked to be remembered.
 * Each gets its own random 128-bit device key; only the SHA-256 <em>hash</em> is
 * stored, so a leaked file can't be replayed as a login. A trusted phone presents
 * its key in the normal HELLO line and reconnects without rescanning, even after
 * the per-launch session token has changed.
 *
 * <p>The server daemon and the GUI window are separate processes sharing one
 * file, so every read re-checks the file's timestamp/size and reloads when the
 * other process changed it. File format, one device per line:
 * {@code <hash>\t<addedEpochMillis>\t<urlEncodedName>}.
 */
public final class TrustedDevices {

    /** A remembered phone. {@code id} is the key's hash — safe to show and to revoke by. */
    public record Device(String id, String name, long addedMillis) {
    }

    private static final int MAX_NAME = 40;

    private final Path file;
    private final Map<String, Device> devices = new LinkedHashMap<>();
    private long loadedStamp = Long.MIN_VALUE; // never loaded

    public TrustedDevices(Path file) {
        this.file = file;
    }

    /** {@code %APPDATA%|$XDG_CONFIG_HOME|~/.config} / pcremote / trusted_devices. */
    public static Path defaultFile() {
        String base = System.getenv("APPDATA");
        if (base == null || base.isBlank()) {
            base = System.getenv("XDG_CONFIG_HOME");
        }
        if (base == null || base.isBlank()) {
            base = System.getProperty("user.home") + "/.config";
        }
        return Path.of(base, "pcremote", "trusted_devices");
    }

    /** The id a device key is stored under (its SHA-256 hash). */
    public static String idOf(String key) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(d.length * 2);
            for (byte b : d) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e); // SHA-256 is mandatory in every JRE
        }
    }

    public synchronized boolean isTrusted(String key) {
        return key != null && contains(idOf(key));
    }

    public synchronized boolean contains(String id) {
        refresh();
        return devices.containsKey(id);
    }

    public synchronized List<Device> list() {
        refresh();
        return new ArrayList<>(devices.values());
    }

    /** Mints and persists a device key for a phone called {@code name}; returns the key. */
    public synchronized String trust(String name) {
        refresh();
        String key = Pairing.randomToken();
        String id = idOf(key);
        devices.put(id, new Device(id, cleanName(name), System.currentTimeMillis()));
        save();
        return key;
    }

    /** Forgets one phone. @return true if it was known. */
    public synchronized boolean revoke(String id) {
        refresh();
        boolean removed = devices.remove(id) != null;
        if (removed) {
            save();
        }
        return removed;
    }

    /** Forgets every trusted phone. */
    public synchronized void clear() {
        devices.clear();
        save();
    }

    private static String cleanName(String name) {
        String n = name == null ? "" : name.replaceAll("[\\p{Cntrl}]", "").strip();
        if (n.isEmpty()) {
            return "Unknown phone";
        }
        return n.length() > MAX_NAME ? n.substring(0, MAX_NAME) : n;
    }

    /** Reloads from disk if another process (or the user) changed the file. */
    private void refresh() {
        long stamp = stamp();
        if (stamp == loadedStamp) {
            return;
        }
        devices.clear();
        try {
            if (Files.isRegularFile(file)) {
                for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                    parseLine(line);
                }
            }
        } catch (IOException e) {
            System.err.println("[trust] couldn't read " + file + ": " + e.getMessage());
        }
        loadedStamp = stamp;
    }

    private void parseLine(String line) {
        String[] f = line.strip().split("\t", 3);
        if (f[0].isEmpty()) {
            return;
        }
        long added = 0;
        String name = "Unknown phone";
        try {
            if (f.length > 1) {
                added = Long.parseLong(f[1]);
            }
            if (f.length > 2) {
                name = cleanName(URLDecoder.decode(f[2], StandardCharsets.UTF_8));
            }
        } catch (IllegalArgumentException ignored) {
            // keep the defaults for a malformed line rather than dropping the trust
        }
        devices.put(f[0], new Device(f[0], name, added));
    }

    private long stamp() {
        try {
            return Files.getLastModifiedTime(file).toMillis() * 31 + Files.size(file);
        } catch (IOException e) {
            return -1; // missing file == empty set
        }
    }

    private void save() {
        try {
            Files.createDirectories(file.getParent());
            List<String> lines = new ArrayList<>();
            for (Device d : devices.values()) {
                lines.add(d.id() + "\t" + d.addedMillis() + "\t"
                        + URLEncoder.encode(d.name(), StandardCharsets.UTF_8));
            }
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.write(tmp, lines, StandardCharsets.UTF_8);
            try {
                Files.setPosixFilePermissions(tmp, PosixFilePermissions.fromString("rw-------"));
            } catch (UnsupportedOperationException ignored) {
                // non-POSIX filesystem (Windows): per-user profile dir already private
            }
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            loadedStamp = stamp();
        } catch (IOException e) {
            System.err.println("[trust] couldn't save " + file + ": " + e.getMessage());
        }
    }
}
