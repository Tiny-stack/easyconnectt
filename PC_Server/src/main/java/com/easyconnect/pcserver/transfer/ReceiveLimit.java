package com.easyconnect.pcserver.transfer;

import com.easyconnect.pcserver.pairing.TrustedDevices;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * The largest file this PC accepts from the phone, set by the user in the PC
 * window. The window and the server daemon are separate processes, so the value
 * lives in a small file and is re-read on every use.
 */
public final class ReceiveLimit {

    private static final long MB = 1024L * 1024;
    /** Upper bound for the setting (about 1 TB); keeps the byte count well in range. */
    public static final long MAX_MEGABYTES = 1_000_000;

    private final Path file;

    public ReceiveLimit(Path file) {
        this.file = file;
    }

    /** Beside the trusted-device list, in the per-user config directory. */
    public static Path defaultFile() {
        return TrustedDevices.defaultFile().resolveSibling("max_receive_mb");
    }

    /** The limit in MB, or 0 for no limit (also the default). */
    public long megabytes() {
        try {
            long mb = Long.parseLong(Files.readString(file, StandardCharsets.UTF_8).strip());
            return Math.max(0, Math.min(mb, MAX_MEGABYTES));
        } catch (NoSuchFileException e) {
            return 0;
        } catch (IOException | NumberFormatException e) {
            System.err.println("[file] ignoring unreadable size limit " + file + ": " + e.getMessage());
            return 0;
        }
    }

    /** The limit in bytes, or 0 for no limit. */
    public long bytes() {
        return megabytes() * MB;
    }

    public void setMegabytes(long mb) throws IOException {
        Files.createDirectories(file.getParent());
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(tmp, Long.toString(Math.max(0, Math.min(mb, MAX_MEGABYTES))), StandardCharsets.UTF_8);
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }
}
