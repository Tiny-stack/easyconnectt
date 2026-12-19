package com.easyconnect.pcserver.browse;

import com.easyconnect.pcserver.pairing.TrustedDevices;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Properties;

/**
 * What the phone may browse, chosen by the user in the PC window. The window
 * and the server daemon are separate processes, so the choice lives in a small
 * file that the daemon re-reads on every request: a change applies at once, and
 * a missing or unreadable file means browsing is off.
 */
public final class BrowseSettings {

    /**
     * @param enabled    whether the phone may browse at all (off by default).
     * @param root       the one folder it may see; nothing outside it is reachable.
     * @param showHidden whether hidden files and folders (dotfiles) are reachable.
     */
    public record Snapshot(boolean enabled, Path root, boolean showHidden) {
        public static Snapshot off() {
            return new Snapshot(false, Path.of(System.getProperty("user.home")), false);
        }
    }

    private final Path file;

    public BrowseSettings(Path file) {
        this.file = file;
    }

    /** Beside the trusted-device list, in the per-user config directory. */
    public static Path defaultFile() {
        return TrustedDevices.defaultFile().resolveSibling("browse.properties");
    }

    /** Where temporary zip files are built, away from the system temp dir (often RAM). */
    public static Path defaultTempDir() {
        return TrustedDevices.defaultFile().resolveSibling("zip-temp");
    }

    public Snapshot read() {
        Properties p = new Properties();
        try (Reader in = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            p.load(in);
        } catch (NoSuchFileException e) {
            return Snapshot.off();
        } catch (IOException | IllegalArgumentException e) {
            System.err.println("[browse] ignoring unreadable settings " + file + ": " + e.getMessage());
            return Snapshot.off();
        }
        Snapshot off = Snapshot.off();
        String root = p.getProperty("root", "").strip();
        Path path = off.root();
        if (!root.isEmpty()) {
            try {
                path = Path.of(root);
            } catch (RuntimeException e) {
                System.err.println("[browse] ignoring invalid folder: " + root);
            }
        }
        return new Snapshot(
                Boolean.parseBoolean(p.getProperty("enabled", "false").strip()),
                path,
                Boolean.parseBoolean(p.getProperty("hidden", "false").strip()));
    }

    public void write(Snapshot s) throws IOException {
        Properties p = new Properties();
        p.setProperty("enabled", Boolean.toString(s.enabled()));
        p.setProperty("root", s.root().toString());
        p.setProperty("hidden", Boolean.toString(s.showHidden()));
        Files.createDirectories(file.getParent());
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        try (Writer out = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
            p.store(out, "PC Remote file browsing");
        }
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }
}
