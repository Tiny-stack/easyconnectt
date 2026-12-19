package com.easyconnect.pcserver.browse;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Lets the phone look at and download files, inside one folder chosen on the PC.
 *
 * <p>The phone names things with a path relative to that folder ({@code /Photos/2024}).
 * That path is untrusted, so {@link #resolve} is the single gate everything goes
 * through: it rejects anything that isn't plain names, then resolves the result
 * to its real location (following symlinks) and refuses it unless that is still
 * inside the folder and, unless allowed, not hidden. Listing, downloading and
 * zipping only ever touch a path that came back from there.
 */
public final class FileBrowser {

    /** Entries sent for one folder; the phone is told when there were more. */
    public static final int MAX_ENTRIES = 5000;
    /** Most uncompressed bytes a folder may hold to be zipped. */
    public static final long MAX_ZIP_BYTES = 4L << 30;
    /** Most files a folder may hold to be zipped. */
    public static final int MAX_ZIP_ENTRIES = 50_000;

    private static final int MAX_SEGMENTS = 128;
    private static final int MAX_PATH_CHARS = 4096;
    private static final boolean WINDOWS = java.io.File.separatorChar == '\\';

    /** A folder entry as the phone sees it. */
    public record Entry(boolean dir, long size, long modifiedSeconds, String name) {
    }

    public record Listing(List<Entry> entries, boolean truncated) {
    }

    /**
     * A location that passed {@link #resolve}.
     *
     * @param real the real path on disk, inside {@code root}.
     */
    public record Target(Path real, Path root, boolean showHidden) {
        /** What to call it: the folder's own name, or "files" for a whole drive. */
        public String displayName() {
            Path n = real.getFileName();
            return n == null ? "files" : n.toString();
        }
    }

    /**
     * A request that was refused. The code is one word the phone turns into a
     * message: disabled, bad-path, not-found, denied, unavailable, not-a-folder,
     * not-a-file, too-large, error.
     */
    public static final class BrowseException extends IOException {
        private final String code;

        public BrowseException(String code) {
            super(code);
            this.code = code;
        }

        public String code() {
            return code;
        }
    }

    private final BrowseSettings settings;
    private final Path tempDir;

    public FileBrowser(BrowseSettings settings, Path tempDir) {
        this.settings = settings;
        this.tempDir = tempDir;
        purgeTemp();
    }

    /** Zips left behind by a crash are never wanted again. */
    private void purgeTemp() {
        try (DirectoryStream<Path> stale = Files.newDirectoryStream(tempDir, "*.zip.part")) {
            for (Path p : stale) {
                Files.deleteIfExists(p);
            }
        } catch (IOException e) {
            // nothing there, or nothing we can do
        }
    }

    // --- resolving -----------------------------------------------------------

    /** @param wirePath {@code "/"}, or {@code "/"}-separated URL-encoded names. */
    public Target resolve(String wirePath) throws BrowseException {
        BrowseSettings.Snapshot s = settings.read();
        if (!s.enabled()) {
            throw new BrowseException("disabled");
        }
        List<String> names = parse(wirePath);
        Path root;
        try {
            root = s.root().toRealPath();
        } catch (IOException e) {
            throw new BrowseException("unavailable");
        }
        if (!Files.isDirectory(root)) {
            throw new BrowseException("unavailable");
        }
        Path wanted = root;
        for (String name : names) {
            wanted = wanted.resolve(name);
        }
        Path real;
        try {
            real = wanted.toRealPath();
        } catch (NoSuchFileException e) {
            throw new BrowseException("not-found");
        } catch (AccessDeniedException e) {
            throw new BrowseException("denied");
        } catch (IOException e) {
            throw new BrowseException("error");
        }
        if (!real.startsWith(root)) {
            throw new BrowseException("denied"); // e.g. a symlink pointing out
        }
        // Hidden-ness is checked on the path as asked for AND where it really
        // is, so a link can't reach a hidden folder under an innocent name.
        if (!s.showHidden() && (hidden(root, wanted) || hidden(root, real))) {
            throw new BrowseException("denied");
        }
        return new Target(real, root, s.showHidden());
    }

    /** Splits and validates a wire path; every name must be a plain file name. */
    static List<String> parse(String wire) throws BrowseException {
        if (wire == null || wire.isEmpty() || wire.length() > MAX_PATH_CHARS || wire.charAt(0) != '/') {
            throw new BrowseException("bad-path");
        }
        List<String> names = new ArrayList<>();
        if (wire.length() == 1) {
            return names;
        }
        for (String part : wire.substring(1).split("/", -1)) {
            String name;
            try {
                name = URLDecoder.decode(part, StandardCharsets.UTF_8);
            } catch (IllegalArgumentException e) {
                throw new BrowseException("bad-path");
            }
            if (!plainName(name) || names.size() >= MAX_SEGMENTS) {
                throw new BrowseException("bad-path");
            }
            names.add(name);
        }
        return names;
    }

    private static boolean plainName(String n) {
        if (n.isEmpty() || n.equals(".") || n.equals("..")) {
            return false;
        }
        for (int i = 0; i < n.length(); i++) {
            char c = n.charAt(i);
            if (c == '/' || c == '\\' || c < 0x20 || (WINDOWS && c == ':')) {
                return false;
            }
        }
        return true;
    }

    /** True if any part of {@code path} below {@code root} is hidden. */
    private static boolean hidden(Path root, Path path) {
        Path rel = root.relativize(path);
        Path walk = root;
        for (Path part : rel) {
            String name = part.toString();
            if (name.isEmpty()) {
                continue;
            }
            walk = walk.resolve(name);
            if (isHidden(walk)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isHidden(Path p) {
        Path n = p.getFileName();
        if (n != null && n.toString().startsWith(".")) {
            return true;
        }
        try {
            return Files.isHidden(p);
        } catch (IOException e) {
            return false;
        }
    }

    // --- listing -------------------------------------------------------------

    public Listing list(Target dir) throws BrowseException {
        if (!Files.isDirectory(dir.real())) {
            throw new BrowseException("not-a-folder");
        }
        List<Entry> entries = new ArrayList<>();
        boolean truncated = false;
        try (DirectoryStream<Path> children = Files.newDirectoryStream(dir.real())) {
            for (Path child : children) {
                if (!dir.showHidden() && isHidden(child)) {
                    continue;
                }
                Path real;
                BasicFileAttributes attrs;
                try {
                    real = child.toRealPath();
                    attrs = Files.readAttributes(real, BasicFileAttributes.class);
                } catch (IOException e) {
                    continue; // broken link, or one we can't read
                }
                // A link out of the folder isn't shown, so it can't be followed.
                if (!real.startsWith(dir.root())) {
                    continue;
                }
                if (!dir.showHidden() && hidden(dir.root(), real)) {
                    continue;
                }
                boolean isDir = attrs.isDirectory();
                if (!isDir && !attrs.isRegularFile()) {
                    continue; // sockets, devices and the like
                }
                if (entries.size() >= MAX_ENTRIES) {
                    truncated = true;
                    break;
                }
                entries.add(new Entry(isDir, isDir ? 0 : attrs.size(),
                        attrs.lastModifiedTime().toMillis() / 1000,
                        child.getFileName().toString()));
            }
        } catch (AccessDeniedException e) {
            throw new BrowseException("denied");
        } catch (IOException e) {
            throw new BrowseException("error");
        }
        return new Listing(entries, truncated);
    }

    // --- downloading ---------------------------------------------------------

    /** Opens a file that came from {@link #resolve}, refusing to follow a link at the last step. */
    public static InputStream open(Path real) throws IOException {
        return Files.newInputStream(real, LinkOption.NOFOLLOW_LINKS);
    }

    /**
     * Zips a folder into a temporary file the caller must delete.
     *
     * <p>Links are skipped rather than followed, so nothing outside the folder
     * can end up inside the zip. A folder too big to zip is refused before any
     * of it is written.
     */
    public Path zip(Target dir) throws BrowseException {
        if (!Files.isDirectory(dir.real())) {
            throw new BrowseException("not-a-folder");
        }
        Path start = dir.real();
        long[] total = new long[2]; // bytes, files
        walk(start, dir.showHidden(), new Visitor() {
            @Override
            public void directory(Path d, String zipName) {
            }

            @Override
            public void file(Path f, String zipName, BasicFileAttributes a) throws BrowseException {
                total[0] += a.size();
                if (total[0] > MAX_ZIP_BYTES || ++total[1] > MAX_ZIP_ENTRIES) {
                    throw new BrowseException("too-large");
                }
            }
        }, dir.displayName());

        Path out = null;
        try {
            Files.createDirectories(tempDir);
            out = Files.createTempFile(tempDir, "pc-", ".zip.part");
            Path target = out;
            try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(target))) {
                zip.setLevel(Deflater.BEST_SPEED); // photos and videos barely shrink; be quick
                long[] written = new long[1];
                walk(start, dir.showHidden(), new Visitor() {
                    @Override
                    public void directory(Path d, String zipName) throws IOException {
                        ZipEntry e = new ZipEntry(zipName + "/");
                        zip.putNextEntry(e);
                        zip.closeEntry();
                    }

                    @Override
                    public void file(Path f, String zipName, BasicFileAttributes a) throws IOException {
                        InputStream in;
                        try {
                            in = open(f);
                        } catch (IOException e) {
                            return; // unreadable: leave it out rather than fail the folder
                        }
                        try (in) {
                            ZipEntry e = new ZipEntry(zipName);
                            e.setTime(a.lastModifiedTime().toMillis());
                            zip.putNextEntry(e);
                            byte[] buf = new byte[64 * 1024];
                            int n;
                            while ((n = in.read(buf)) > 0) {
                                written[0] += n;
                                if (written[0] > MAX_ZIP_BYTES) {
                                    throw new BrowseException("too-large");
                                }
                                zip.write(buf, 0, n);
                            }
                            zip.closeEntry();
                        }
                    }
                }, dir.displayName());
            }
            return out;
        } catch (BrowseException e) {
            deleteQuietly(out);
            throw e;
        } catch (IOException e) {
            deleteQuietly(out);
            throw new BrowseException("error");
        }
    }

    /** The name the phone saves a zipped folder under. */
    public static String zipName(Target dir) {
        return dir.displayName() + ".zip";
    }

    private interface Visitor {
        void directory(Path dir, String zipName) throws IOException;

        void file(Path file, String zipName, BasicFileAttributes attrs) throws IOException;
    }

    /** Walks a folder without following links, skipping hidden things unless allowed. */
    private static void walk(Path start, boolean showHidden, Visitor v, String topName)
            throws BrowseException {
        try {
            Files.walkFileTree(start, EnumSet.noneOf(FileVisitOption.class), MAX_SEGMENTS,
                    new SimpleFileVisitor<>() {
                        @Override
                        public FileVisitResult preVisitDirectory(Path d, BasicFileAttributes a)
                                throws IOException {
                            if (!d.equals(start) && !showHidden && isHidden(d)) {
                                return FileVisitResult.SKIP_SUBTREE;
                            }
                            v.directory(d, name(d));
                            return FileVisitResult.CONTINUE;
                        }

                        @Override
                        public FileVisitResult visitFile(Path f, BasicFileAttributes a) throws IOException {
                            // Links and special files are left out.
                            if (a.isRegularFile() && (showHidden || !isHidden(f))) {
                                v.file(f, name(f), a);
                            }
                            return FileVisitResult.CONTINUE;
                        }

                        @Override
                        public FileVisitResult visitFileFailed(Path f, IOException e) {
                            return FileVisitResult.CONTINUE; // can't read it: skip it
                        }

                        private String name(Path p) {
                            Path rel = start.relativize(p);
                            StringBuilder b = new StringBuilder(topName);
                            for (Path part : rel) {
                                if (!part.toString().isEmpty()) {
                                    b.append('/').append(part);
                                }
                            }
                            return b.toString();
                        }
                    });
        } catch (BrowseException e) {
            throw e;
        } catch (IOException e) {
            throw new BrowseException("error");
        }
    }

    private static void deleteQuietly(Path p) {
        if (p != null) {
            try {
                Files.deleteIfExists(p);
            } catch (IOException ignored) {
                // nothing more to do
            }
        }
    }

    /** Copies exactly {@code size} bytes; fails if the file turns out shorter. */
    public static void copyExactly(InputStream in, OutputStream out, long size) throws IOException {
        byte[] buf = new byte[64 * 1024];
        long left = size;
        while (left > 0) {
            int n = in.read(buf, 0, (int) Math.min(buf.length, left));
            if (n < 0) {
                throw new IOException("file changed while sending");
            }
            out.write(buf, 0, n);
            left -= n;
        }
    }
}
