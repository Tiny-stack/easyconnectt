package com.easyconnect.pcserver.pairing;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Persistent set of phones that scanned the QR once and asked to be remembered.
 * Each gets its own random 128-bit device key; only the SHA-256 <em>hash</em> is
 * stored, so a leaked file can't be replayed as a login. A trusted phone presents
 * its key in the normal HELLO line and reconnects without rescanning, even after
 * the per-launch session token has changed.
 */
public final class TrustedDevices {

    private final Path file;
    private final Set<String> hashes = ConcurrentHashMap.newKeySet();

    public TrustedDevices(Path file) {
        this.file = file;
        try {
            if (Files.isRegularFile(file)) {
                for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                    String h = line.strip();
                    if (!h.isEmpty()) {
                        hashes.add(h);
                    }
                }
            }
        } catch (IOException e) {
            System.err.println("[trust] couldn't read " + file + ": " + e.getMessage());
        }
    }

    /** {@code $XDG_CONFIG_HOME|~/.config|%APPDATA%} / pcremote / trusted_devices. */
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

    public boolean isTrusted(String key) {
        return key != null && hashes.contains(hash(key));
    }

    /** Mints and persists a new device key; returns the key (shown once, never stored). */
    public String trust() {
        String key = Pairing.randomToken();
        hashes.add(hash(key));
        save();
        return key;
    }

    /** Forgets every trusted phone. */
    public void clear() {
        hashes.clear();
        save();
    }

    public int count() {
        return hashes.size();
    }

    private synchronized void save() {
        try {
            Files.createDirectories(file.getParent());
            List<String> lines = new ArrayList<>(hashes);
            Files.write(file, lines, StandardCharsets.UTF_8);
            try {
                Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
            } catch (UnsupportedOperationException ignored) {
                // non-POSIX filesystem (Windows): per-user profile dir already private
            }
        } catch (IOException e) {
            System.err.println("[trust] couldn't save " + file + ": " + e.getMessage());
        }
    }

    private static String hash(String key) {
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
}
