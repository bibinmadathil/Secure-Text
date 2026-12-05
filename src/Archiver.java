import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * Archiver - packs folders / several files into one zip (so they can be encrypted as a single
 * unit) and unpacks such a zip again.
 *
 * Every entry sits under one root folder name, so unpacking always produces exactly one new
 * top-level folder. Symbolic links are skipped (never followed). When unpacking, every entry path
 * is checked so a hostile archive cannot write outside the chosen destination ("zip-slip").
 */
final class Archiver {

    static final String BUNDLE_NAME = "SecureText Bundle";

    private Archiver() { }

    /** Summary of what a set of sources contains. */
    record Summary(long files, long folders, long bytes) { }

    static Summary summarize(List<Path> sources) throws IOException {
        long[] c = new long[3];
        for (Path source : sources) {
            if (Files.isSymbolicLink(source)) continue;
            if (Files.isDirectory(source)) {
                Files.walkFileTree(source, new SimpleFileVisitor<>() {
                    @Override
                    public FileVisitResult preVisitDirectory(Path d, BasicFileAttributes a) {
                        c[1]++;
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFile(Path f, BasicFileAttributes a) {
                        if (a.isRegularFile()) { c[0]++; c[2] += a.size(); }
                        return FileVisitResult.CONTINUE;
                    }
                });
            } else if (Files.isRegularFile(source)) {
                c[0]++;
                c[2] += Files.size(source);
            }
        }
        return new Summary(c[0], c[1], c[2]);
    }

    /**
     * Zip {@code sources} into {@code zipFile}. A single folder is stored as {@code rootName/<its contents>};
     * several sources are stored as {@code rootName/<each source's name>/...}.
     */
    static void zip(List<Path> sources, String rootName, Path zipFile,
                    FileCrypto.Progress progress, BooleanSupplier cancelled) throws IOException {
        if (sources.isEmpty()) throw new IllegalArgumentException("Nothing to encrypt.");
        long total = Math.max(1, summarize(sources).bytes());
        long[] done = {0};
        String root = safeName(rootName);
        boolean singleFolder = sources.size() == 1 && Files.isDirectory(sources.get(0));
        Set<String> usedTopNames = new HashSet<>();

        try (ZipOutputStream zos = new ZipOutputStream(new BufferedOutputStream(Files.newOutputStream(zipFile), 1 << 16))) {
            zos.setLevel(Deflater.BEST_SPEED);
            addDirEntry(zos, root + "/", null);
            for (Path source : sources) {
                if (Files.isSymbolicLink(source)) continue;
                if (singleFolder) {
                    addTree(zos, source, root, total, done, progress, cancelled);
                } else {
                    String top = uniqueName(safeName(source.getFileName().toString()), usedTopNames);
                    if (Files.isDirectory(source)) {
                        addDirEntry(zos, root + "/" + top + "/", source);
                        addTree(zos, source, root + "/" + top, total, done, progress, cancelled);
                    } else if (Files.isRegularFile(source)) {
                        addFile(zos, source, root + "/" + top, total, done, progress, cancelled);
                    }
                }
            }
        } catch (IOException | RuntimeException e) {
            Files.deleteIfExists(zipFile);
            throw e;
        }
    }

    private static void addTree(ZipOutputStream zos, Path dir, String prefix, long total, long[] done,
                                FileCrypto.Progress progress, BooleanSupplier cancelled) throws IOException {
        Files.walkFileTree(dir, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path d, BasicFileAttributes a) throws IOException {
                if (!d.equals(dir)) {
                    if (Files.isSymbolicLink(d)) return FileVisitResult.SKIP_SUBTREE;
                    addDirEntry(zos, prefix + "/" + relative(dir, d) + "/", d);
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path f, BasicFileAttributes a) throws IOException {
                if (a.isRegularFile() && !a.isSymbolicLink()) {
                    addFile(zos, f, prefix + "/" + relative(dir, f), total, done, progress, cancelled);
                }
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private static void addDirEntry(ZipOutputStream zos, String name, Path source) throws IOException {
        ZipEntry e = new ZipEntry(name);
        if (source != null) e.setTime(Files.getLastModifiedTime(source).toMillis());
        zos.putNextEntry(e);
        zos.closeEntry();
    }

    private static void addFile(ZipOutputStream zos, Path file, String entryName, long total, long[] done,
                                FileCrypto.Progress progress, BooleanSupplier cancelled) throws IOException {
        ZipEntry e = new ZipEntry(entryName);
        e.setTime(Files.getLastModifiedTime(file).toMillis());
        zos.putNextEntry(e);
        try (InputStream in = new BufferedInputStream(Files.newInputStream(file), 1 << 16)) {
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) {
                if (cancelled != null && cancelled.getAsBoolean()) throw new CancellationException("Cancelled");
                zos.write(buf, 0, n);
                done[0] += n;
                if (progress != null) progress.update(Math.min(done[0], total), total);
            }
        }
        zos.closeEntry();
    }

    /**
     * Unpack {@code zipFile} into a NEW folder inside {@code destParent} and return that folder.
     * If a folder with the archive's name already exists, " (2)", " (3)"... is appended, so
     * nothing existing is ever overwritten.
     */
    static Path unzip(Path zipFile, Path destParent, FileCrypto.Progress progress,
                      BooleanSupplier cancelled) throws IOException {
        Files.createDirectories(destParent);
        try (ZipFile zf = new ZipFile(zipFile.toFile())) {
            List<ZipEntry> entries = new ArrayList<>();
            long total = 0;
            for (Enumeration<? extends ZipEntry> en = zf.entries(); en.hasMoreElements(); ) {
                ZipEntry e = en.nextElement();
                entries.add(e);
                total += Math.max(0, e.getSize());
            }
            if (entries.isEmpty()) throw new IOException("The archive is empty.");
            String top = entries.get(0).getName().split("/", 2)[0];
            if (top.isEmpty() || top.equals("..") || top.contains("\\") || top.contains(":")) {
                throw new IOException("The archive has an unsafe folder name.");
            }
            Path destRoot = uniquePath(destParent, top);
            Files.createDirectories(destRoot);
            Path normalizedRoot = destRoot.toAbsolutePath().normalize();
            long done = 0;
            total = Math.max(1, total);
            try {
                for (ZipEntry e : entries) {
                    if (cancelled != null && cancelled.getAsBoolean()) throw new CancellationException("Cancelled");
                    String[] parts = e.getName().split("/", 2);
                    String rel = parts.length > 1 ? parts[1] : "";
                    if (rel.isEmpty()) continue;               // the root folder itself
                    Path target = normalizedRoot.resolve(rel).normalize();
                    if (!target.startsWith(normalizedRoot)) {
                        throw new IOException("The archive contains an unsafe path and was not extracted.");
                    }
                    if (e.isDirectory()) {
                        Files.createDirectories(target);
                        continue;
                    }
                    Files.createDirectories(target.getParent());
                    try (InputStream in = zf.getInputStream(e);
                         OutputStream out = new BufferedOutputStream(Files.newOutputStream(target), 1 << 16)) {
                        byte[] buf = new byte[1 << 16];
                        int n;
                        while ((n = in.read(buf)) > 0) {
                            if (cancelled != null && cancelled.getAsBoolean()) throw new CancellationException("Cancelled");
                            out.write(buf, 0, n);
                            done += n;
                            if (progress != null) progress.update(Math.min(done, total), total);
                        }
                    }
                }
            } catch (IOException | RuntimeException ex) {
                deleteTree(destRoot);                           // never leave half-extracted data behind
                throw ex;
            }
            return destRoot;
        }
    }

    static void deleteTree(Path root) {
        try {
            if (!Files.exists(root)) return;
            Files.walkFileTree(root, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult visitFile(Path f, BasicFileAttributes a) throws IOException {
                    Files.deleteIfExists(f);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult postVisitDirectory(Path d, IOException e) throws IOException {
                    Files.deleteIfExists(d);
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException ignored) {
            // best effort
        }
    }

    // ------------------------------------------------------------------

    private static String relative(Path base, Path p) {
        return base.relativize(p).toString().replace('\\', '/');
    }

    private static String safeName(String name) {
        String n = name.replace('\\', '_').replace('/', '_').replace(':', '_').trim();
        return n.isEmpty() || n.equals(".") || n.equals("..") ? "folder" : n;
    }

    private static String uniqueName(String name, Set<String> used) {
        String candidate = name;
        for (int i = 2; !used.add(candidate); i++) candidate = name + " (" + i + ")";
        return candidate;
    }

    private static Path uniquePath(Path parent, String name) {
        Path candidate = parent.resolve(name);
        for (int i = 2; Files.exists(candidate); i++) candidate = parent.resolve(name + " (" + i + ")");
        return candidate;
    }
}
