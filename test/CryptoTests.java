import javax.crypto.AEADBadTagException;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;

/** Plain-Java test runner (no JUnit needed). Run with ./test.sh */
public class CryptoTests {

    private static final char[] PW = "correct horse battery".toCharArray();
    private static final int SMALL_CHUNK = FileCrypto.MIN_CHUNK_SIZE;   // 4 KB -> many chunks in tests
    private static int passed = 0, failed = 0;
    private static FileCrypto crypto;
    private static Path dir;

    interface Body { void run() throws Exception; }

    static void test(String name, Body body) {
        try { body.run(); passed++; System.out.println("  PASS  " + name); }
        catch (Throwable t) { failed++; System.out.println("  FAIL  " + name + "  -> " + t); }
    }

    static void check(boolean cond, String msg) { if (!cond) throw new AssertionError(msg); }

    static <T extends Throwable> void expect(Class<T> type, Body body) throws Exception {
        try { body.run(); }
        catch (Throwable t) {
            if (type.isInstance(t)) return;
            throw new AssertionError("expected " + type.getSimpleName() + " but got " + t);
        }
        throw new AssertionError("expected " + type.getSimpleName() + " but nothing was thrown");
    }

    static byte[] random(int n) { byte[] b = new byte[n]; new SecureRandom().nextBytes(b); return b; }

    static Path file(String name, byte[] data) throws IOException {
        Path p = dir.resolve(name);
        Files.write(p, data);
        return p;
    }

    static void roundTrip(String label, int size, int chunk) throws Exception {
        byte[] data = random(size);
        Path in = file(label + ".bin", data);
        Path enc = dir.resolve(label + ".stxt");
        Path dec = dir.resolve(label + ".out");
        crypto.encrypt(in, enc, PW, chunk, null, null);
        crypto.decrypt(enc, dec, PW, null, null);
        check(Arrays.equals(data, Files.readAllBytes(dec)), "round trip mismatch for " + label);
        if (size > 0) check(!Arrays.equals(data, Arrays.copyOf(Files.readAllBytes(enc), size)), "not encrypted");
    }

    static Path encryptSample(String name, int size) throws Exception {
        Path in = file(name + ".txt", random(size));
        Path enc = dir.resolve(name + ".stxt");
        crypto.encrypt(in, enc, PW, SMALL_CHUNK, null, null);
        return enc;
    }

    static void flipByte(Path p, long pos) throws IOException {
        try (RandomAccessFile f = new RandomAccessFile(p.toFile(), "rw")) {
            f.seek(pos);
            int b = f.read();
            f.seek(pos);
            f.write(b ^ 0x01);
        }
    }

    public static void main(String[] args) throws Exception {
        KeyManager km = new KeyManager();
        crypto = new FileCrypto(km);
        crypto.initialize();
        dir = Files.createTempDirectory("stxt-test");
        System.out.println("FileCrypto tests (max heap " + Runtime.getRuntime().maxMemory() / (1024 * 1024) + " MB)");

        test("round trip: empty file", () -> roundTrip("empty", 0, SMALL_CHUNK));
        test("round trip: 1 byte", () -> roundTrip("one", 1, SMALL_CHUNK));
        test("round trip: smaller than a chunk", () -> roundTrip("small", 1000, SMALL_CHUNK));
        test("round trip: exactly one chunk", () -> roundTrip("exact1", SMALL_CHUNK, SMALL_CHUNK));
        test("round trip: exact multiple of chunk", () -> roundTrip("exact3", SMALL_CHUNK * 3, SMALL_CHUNK));
        test("round trip: many chunks + remainder", () -> roundTrip("many", SMALL_CHUNK * 10 + 123, SMALL_CHUNK));
        test("round trip: default 1 MB chunk, 3.5 MB", () -> roundTrip("big", 3_500_000, FileCrypto.DEFAULT_CHUNK_SIZE));

        test("wrong password fails, no output file left", () -> {
            Path enc = encryptSample("wrongpw", 9000);
            Path out = dir.resolve("wrongpw.out");
            expect(AEADBadTagException.class,
                    () -> crypto.decrypt(enc, out, "another password".toCharArray(), null, null));
            check(!Files.exists(out), "output must not exist");
            check(!Files.exists(dir.resolve("wrongpw.out.part")), "part file must be cleaned up");
        });

        test("tampered ciphertext byte is detected", () -> {
            Path enc = encryptSample("tamper", SMALL_CHUNK * 4);
            flipByte(enc, Files.size(enc) / 2);
            expect(GeneralSecurityException.class,
                    () -> crypto.decrypt(enc, dir.resolve("tamper.out"), PW, null, null));
            check(!Files.exists(dir.resolve("tamper.out")), "output must not exist");
        });

        test("tampered header (salt) is detected", () -> {
            Path enc = encryptSample("hdr", 5000);
            flipByte(enc, 15);   // inside the salt
            expect(GeneralSecurityException.class,
                    () -> crypto.decrypt(enc, dir.resolve("hdr.out"), PW, null, null));
        });

        test("tampered header (extension) is detected", () -> {
            Path enc = encryptSample("ext", 5000);
            flipByte(enc, FileCrypto.readHeader(enc).toBytes().length - 3);   // first char of "txt": t -> u
            expect(GeneralSecurityException.class,
                    () -> crypto.decrypt(enc, dir.resolve("ext.out"), PW, null, null));
        });

        test("truncation at a chunk boundary is detected", () -> {
            Path enc = encryptSample("trunc", SMALL_CHUNK * 3);
            long chunkOnDisk = 4 + SMALL_CHUNK + 16;
            long headerLen = FileCrypto.readHeader(enc).toBytes().length;
            Path cut = dir.resolve("trunc-cut.stxt");
            Files.write(cut, Arrays.copyOf(Files.readAllBytes(enc), (int) (headerLen + chunkOnDisk * 2)));
            expect(GeneralSecurityException.class,
                    () -> crypto.decrypt(cut, dir.resolve("trunc.out"), PW, null, null));
            check(!Files.exists(dir.resolve("trunc.out")), "output must not exist");
        });

        test("truncation mid-chunk is detected", () -> {
            Path enc = encryptSample("trunc2", SMALL_CHUNK * 2);
            Path cut = dir.resolve("trunc2-cut.stxt");
            Files.write(cut, Arrays.copyOf(Files.readAllBytes(enc), (int) Files.size(enc) - 100));
            expect(IOException.class, () -> crypto.decrypt(cut, dir.resolve("trunc2.out"), PW, null, null));
        });

        test("appended data is detected", () -> {
            Path enc = encryptSample("append", SMALL_CHUNK * 2);
            Path longer = dir.resolve("append-long.stxt");
            byte[] orig = Files.readAllBytes(enc);
            byte[] more = Arrays.copyOf(orig, orig.length + 64);
            Files.write(longer, more);
            expect(GeneralSecurityException.class,
                    () -> crypto.decrypt(longer, dir.resolve("append.out"), PW, null, null));
            check(!Files.exists(dir.resolve("append.out")), "output must not exist");
        });

        test("chunk reordering is detected", () -> {
            Path enc = encryptSample("reorder", SMALL_CHUNK * 3);
            byte[] all = Files.readAllBytes(enc);
            int headerLen = FileCrypto.readHeader(enc).toBytes().length;
            int c = 4 + SMALL_CHUNK + 16;
            byte[] swapped = all.clone();
            System.arraycopy(all, headerLen + c, swapped, headerLen, c);       // chunk 1 -> slot 0
            System.arraycopy(all, headerLen, swapped, headerLen + c, c);       // chunk 0 -> slot 1
            Path p = dir.resolve("reorder-swapped.stxt");
            Files.write(p, swapped);
            expect(GeneralSecurityException.class,
                    () -> crypto.decrypt(p, dir.resolve("reorder.out"), PW, null, null));
        });

        test("non-SecureText file is rejected with FormatException", () -> {
            Path junk = file("junk.stxt", random(500));
            expect(FileCrypto.FormatException.class, () -> FileCrypto.readHeader(junk));
            expect(FileCrypto.FormatException.class,
                    () -> crypto.decrypt(junk, dir.resolve("junk.out"), PW, null, null));
        });

        test("empty file is rejected as not SecureText", () -> {
            Path empty = file("zero.stxt", new byte[0]);
            expect(FileCrypto.FormatException.class, () -> FileCrypto.readHeader(empty));
        });

        test("header reports original extension", () -> {
            Path in = file("holiday.PNG", random(100));
            Path enc = dir.resolve("holiday.stxt");
            crypto.encrypt(in, enc, PW, null, null);
            check("png".equals(FileCrypto.readHeader(enc).extension()), "extension should be png");
        });

        test("sanitizeExtension edge cases", () -> {
            check("".equals(FileCrypto.sanitizeExtension("noext")), "noext");
            check("".equals(FileCrypto.sanitizeExtension("trailing.")), "trailing dot");
            check("gz".equals(FileCrypto.sanitizeExtension("a.tar.gz")), "tar.gz");
            check("".equals(FileCrypto.sanitizeExtension("bad.ex t")), "space");
            check("".equals(FileCrypto.sanitizeExtension("x.waytoolongextension")), "too long");
        });

        test("same plaintext twice gives different ciphertext", () -> {
            Path in = file("same.txt", "hello hello hello".getBytes());
            Path a = dir.resolve("same-a.stxt"), b = dir.resolve("same-b.stxt");
            crypto.encrypt(in, a, PW, null, null);
            crypto.encrypt(in, b, PW, null, null);
            check(!Arrays.equals(Files.readAllBytes(a), Files.readAllBytes(b)), "must differ (random salt/nonce)");
        });

        test("short password is rejected", () -> {
            Path in = file("shortpw.txt", random(10));
            expect(IllegalArgumentException.class,
                    () -> crypto.encrypt(in, dir.resolve("shortpw.stxt"), "short".toCharArray(), null, null));
            check(!Files.exists(dir.resolve("shortpw.stxt.part")), "no part file");
        });

        test("cancel stops work and cleans up", () -> {
            Path in = file("cancel.bin", random(SMALL_CHUNK * 20));
            Path enc = dir.resolve("cancel.stxt");
            AtomicInteger calls = new AtomicInteger();
            expect(CancellationException.class, () -> crypto.encrypt(in, enc, PW, SMALL_CHUNK,
                    (d, t) -> {}, () -> calls.incrementAndGet() > 3));
            check(!Files.exists(enc), "no output");
            check(!Files.exists(dir.resolve("cancel.stxt.part")), "no part file");
        });

        test("progress reaches 100% on encrypt and decrypt", () -> {
            Path in = file("prog.bin", random(SMALL_CHUNK * 5 + 7));
            Path enc = dir.resolve("prog.stxt"), dec = dir.resolve("prog.out");
            long[] last = new long[2];
            crypto.encrypt(in, enc, PW, SMALL_CHUNK, (d, t) -> { last[0] = d; last[1] = t; }, null);
            check(last[0] == last[1] && last[1] == Files.size(in), "encrypt progress " + Arrays.toString(last));
            crypto.decrypt(enc, dec, PW, (d, t) -> { last[0] = d; last[1] = t; }, null);
            check(last[0] == last[1] && last[1] == Files.size(enc), "decrypt progress " + Arrays.toString(last));
        });


        // ---------------- key files ----------------
        Path keyA = file("a.key", "first key file contents".getBytes());
        Path keyB = file("b.key", "second key file contents".getBytes());

        test("password + key file round trip, flags set", () -> {
            Path in = file("kf1.bin", random(10_000));
            Path enc = dir.resolve("kf1.stxt"), dec = dir.resolve("kf1.out");
            FileCrypto.Header h = crypto.encrypt(in, enc, new FileCrypto.Credentials(PW, keyA), null, null);
            check(h.needsKeyFile() && h.needsPassword() && !h.isFolder(), "flags");
            check(FileCrypto.readHeader(enc).needsKeyFile(), "header readable without password");
            crypto.decrypt(enc, dec, new FileCrypto.Credentials(PW, keyA), null, null);
            check(Files.mismatch(in, dec) == -1, "content differs");
        });

        test("key file only (no password) round trip", () -> {
            Path in = file("kf2.bin", random(5_000));
            Path enc = dir.resolve("kf2.stxt"), dec = dir.resolve("kf2.out");
            FileCrypto.Header h = crypto.encrypt(in, enc, new FileCrypto.Credentials(new char[0], keyA), null, null);
            check(h.needsKeyFile() && !h.needsPassword(), "flags");
            crypto.decrypt(enc, dec, new FileCrypto.Credentials(new char[0], keyA), null, null);
            check(Files.mismatch(in, dec) == -1, "content differs");
        });

        test("wrong key file is rejected (even with right password)", () -> {
            Path in = file("kf3.bin", random(3_000));
            Path enc = dir.resolve("kf3.stxt");
            crypto.encrypt(in, enc, new FileCrypto.Credentials(PW, keyA), null, null);
            expect(AEADBadTagException.class,
                    () -> crypto.decrypt(enc, dir.resolve("kf3.out"), new FileCrypto.Credentials(PW, keyB), null, null));
            check(!Files.exists(dir.resolve("kf3.out")), "no output");
        });

        test("right key file but wrong password is rejected", () -> {
            Path in = file("kf4.bin", random(3_000));
            Path enc = dir.resolve("kf4.stxt");
            crypto.encrypt(in, enc, new FileCrypto.Credentials(PW, keyA), null, null);
            expect(AEADBadTagException.class, () -> crypto.decrypt(enc, dir.resolve("kf4.out"),
                    new FileCrypto.Credentials("another password".toCharArray(), keyA), null, null));
        });

        test("missing key file gives a clear error", () -> {
            Path in = file("kf5.bin", random(100));
            Path enc = dir.resolve("kf5.stxt");
            crypto.encrypt(in, enc, new FileCrypto.Credentials(PW, keyA), null, null);
            expect(IllegalArgumentException.class,
                    () -> crypto.decrypt(enc, dir.resolve("kf5.out"), PW, null, null));
        });

        test("key file is ignored when the file never needed one", () -> {
            Path in = file("kf6.bin", random(100));
            Path enc = dir.resolve("kf6.stxt"), dec = dir.resolve("kf6.out");
            crypto.encrypt(in, enc, PW, null, null);
            crypto.decrypt(enc, dec, new FileCrypto.Credentials(PW, keyA), null, null);
            check(Files.mismatch(in, dec) == -1, "content differs");
        });

        test("empty key file is rejected", () -> {
            Path empty = file("empty.key", new byte[0]);
            Path in = file("kf7.bin", random(100));
            expect(IllegalArgumentException.class, () -> crypto.encrypt(in, dir.resolve("kf7.stxt"),
                    new FileCrypto.Credentials(PW, empty), null, null));
        });

        test("no password and no key file is rejected", () -> {
            Path in = file("kf8.bin", random(100));
            expect(IllegalArgumentException.class, () -> crypto.encrypt(in, dir.resolve("kf8.stxt"),
                    new FileCrypto.Credentials(new char[0], null), null, null));
        });

        test("generated key file works and is never overwritten", () -> {
            Path key = dir.resolve("generated.stxkey");
            FileCrypto.generateKeyFile(key);
            check(Files.size(key) > 60, "key file too small");
            expect(java.nio.file.FileAlreadyExistsException.class, () -> FileCrypto.generateKeyFile(key));
            Path in = file("kf9.bin", random(2000));
            Path enc = dir.resolve("kf9.stxt"), dec = dir.resolve("kf9.out");
            crypto.encrypt(in, enc, new FileCrypto.Credentials(new char[0], key), null, null);
            crypto.decrypt(enc, dec, new FileCrypto.Credentials(new char[0], key), null, null);
            check(Files.mismatch(in, dec) == -1, "content differs");
        });

        test("older v1 files can still be decrypted", () -> {
            byte[] data = random(SMALL_CHUNK * 2 + 77);
            Path in = file("v1.bin", data);
            Path enc = dir.resolve("v1.stxt"), dec = dir.resolve("v1.out");
            byte[] salt = km.generateSalt(), prefix = random(8);
            FileCrypto.Header v1 = new FileCrypto.Header(1, 0, KeyManager.ITERATIONS, SMALL_CHUNK, salt, prefix, "bin");
            crypto.writeEncrypted(in, enc, km.deriveKey(PW, salt, KeyManager.ITERATIONS), v1, null, null);
            check(FileCrypto.readHeader(enc).version() == 1, "should be a v1 header");
            crypto.decrypt(enc, dec, PW, null, null);
            check(Files.mismatch(in, dec) == -1, "v1 content differs");
        });

        test("header from a future version is refused politely", () -> {
            Path enc = encryptSample("future", 500);
            byte[] all = Files.readAllBytes(enc);
            all[4] = 9;
            Path p = dir.resolve("future-edit.stxt");
            Files.write(p, all);
            expect(FileCrypto.FormatException.class, () -> FileCrypto.readHeader(p));
        });

        // ---------------- folders ----------------
        test("folder round trip: nested dirs, empty dir, unicode names, binary data", () -> {
            // Use a non-ASCII file name when this JVM's file-system encoding can represent it.
            String wanted = "r\u00e9sum\u00e9 \u65e5\u672c.pdf";
            boolean unicodeOk = java.nio.charset.Charset.forName(System.getProperty("sun.jnu.encoding", "UTF-8"))
                    .newEncoder().canEncode(wanted);
            String uni = unicodeOk ? wanted : "resume.pdf";
            if (!unicodeOk) System.out.println("        (note: file-system encoding is ASCII here; unicode name not exercised)");
            Path src = dir.resolve("My Folder");
            Files.createDirectories(src.resolve("sub/deeper"));
            Files.createDirectories(src.resolve("empty-dir"));
            Files.write(src.resolve("a.txt"), "hello".getBytes());
            Files.write(src.resolve("sub/b.bin"), random(100_000));
            Files.write(src.resolve("sub/deeper/" + uni), random(5_000));
            Path enc = dir.resolve("folder.stxt"), zip = dir.resolve("folder.zip");
            FileCrypto.Header h = crypto.encryptFolder(java.util.List.of(src), "My Folder", enc,
                    FileCrypto.Credentials.ofPassword(PW), null, null);
            check(h.isFolder() && "zip".equals(h.extension()), "folder flag + zip ext");
            crypto.decrypt(enc, zip, PW, null, null);
            Path out = dir.resolve("restored");
            Path root = Archiver.unzip(zip, out, null, null);
            check(root.getFileName().toString().equals("My Folder"), "root name: " + root.getFileName());
            check(Files.isDirectory(root.resolve("empty-dir")), "empty dir preserved");
            check(Files.mismatch(src.resolve("sub/b.bin"), root.resolve("sub/b.bin")) == -1, "b.bin");
            check(Files.mismatch(src.resolve("sub/deeper/" + uni),
                    root.resolve("sub/deeper/" + uni)) == -1, "unicode file");
            check("hello".equals(Files.readString(root.resolve("a.txt"))), "a.txt");
        });

        test("several files + folder bundle, duplicate names kept apart", () -> {
            Path d1 = Files.createDirectories(dir.resolve("b1")), d2 = Files.createDirectories(dir.resolve("b2"));
            Path f1 = Files.write(d1.resolve("same.txt"), "one".getBytes());
            Path f2 = Files.write(d2.resolve("same.txt"), "two".getBytes());
            Path folder = Files.createDirectories(dir.resolve("bundle-folder"));
            Files.write(folder.resolve("inner.txt"), "inner".getBytes());
            Path enc = dir.resolve("bundle.stxt"), zip = dir.resolve("bundle.zip");
            crypto.encryptFolder(java.util.List.of(f1, f2, folder), Archiver.BUNDLE_NAME, enc,
                    FileCrypto.Credentials.ofPassword(PW), null, null);
            crypto.decrypt(enc, zip, PW, null, null);
            Path root = Archiver.unzip(zip, dir.resolve("bundle-out"), null, null);
            check("one".equals(Files.readString(root.resolve("same.txt"))), "first same.txt");
            check("two".equals(Files.readString(root.resolve("same.txt (2)"))), "second same.txt renamed");
            check("inner".equals(Files.readString(root.resolve("bundle-folder/inner.txt"))), "folder contents");
        });

        test("unpacking twice never overwrites: name (2)", () -> {
            Path src = Files.createDirectories(dir.resolve("twice"));
            Files.write(src.resolve("x.txt"), "x".getBytes());
            Path zip = dir.resolve("twice.zip");
            Archiver.zip(java.util.List.of(src), "twice", zip, null, null);
            Path out = dir.resolve("twice-out");
            Path r1 = Archiver.unzip(zip, out, null, null);
            Path r2 = Archiver.unzip(zip, out, null, null);
            check(r1.getFileName().toString().equals("twice") && r2.getFileName().toString().equals("twice (2)"),
                    r1.getFileName() + " / " + r2.getFileName());
        });

        test("zip-slip: malicious archive cannot write outside the destination", () -> {
            Path evil = dir.resolve("evil.zip");
            try (var zos = new java.util.zip.ZipOutputStream(Files.newOutputStream(evil))) {
                zos.putNextEntry(new java.util.zip.ZipEntry("root/"));
                zos.closeEntry();
                zos.putNextEntry(new java.util.zip.ZipEntry("root/../../escaped.txt"));
                zos.write("pwned".getBytes());
                zos.closeEntry();
            }
            Path out = Files.createDirectories(dir.resolve("slip-out/inner"));
            expect(IOException.class, () -> Archiver.unzip(evil, out, null, null));
            check(!Files.exists(dir.resolve("slip-out/escaped.txt")) && !Files.exists(dir.resolve("escaped.txt")),
                    "file escaped!");
            check(!Files.exists(out.resolve("root")), "half-extracted folder must be cleaned up");
        });

        test("folder: wrong password and cancel leave no files", () -> {
            Path src = Files.createDirectories(dir.resolve("fc"));
            Files.write(src.resolve("f.bin"), random(300_000));
            Path enc = dir.resolve("fc.stxt");
            crypto.encryptFolder(java.util.List.of(src), "fc", enc, FileCrypto.Credentials.ofPassword(PW), null, null);
            expect(AEADBadTagException.class, () -> crypto.decrypt(enc, dir.resolve("fc.zip"), "nope nope nope".toCharArray(), null, null));
            check(!Files.exists(dir.resolve("fc.zip")), "no zip");
            Path enc2 = dir.resolve("fc2.stxt");
            expect(CancellationException.class, () -> crypto.encryptFolder(java.util.List.of(src), "fc", enc2,
                    FileCrypto.Credentials.ofPassword(PW), null, () -> true));
            check(!Files.exists(enc2), "no encrypted output after cancel");
        });

        test("folder progress runs 0..1000", () -> {
            Path src = Files.createDirectories(dir.resolve("fp"));
            Files.write(src.resolve("f.bin"), random(500_000));
            long[] last = new long[2];
            crypto.encryptFolder(java.util.List.of(src), "fp", dir.resolve("fp.stxt"),
                    FileCrypto.Credentials.ofPassword(PW), (d, t) -> { last[0] = d; last[1] = t; }, null);
            check(last[1] == 1000 && last[0] == 1000, "progress " + Arrays.toString(last));
        });

        test("symbolic links inside a folder are skipped, not followed", () -> {
            Path src = Files.createDirectories(dir.resolve("sym"));
            Path secret = Files.write(dir.resolve("outside-secret.txt"), "secret".getBytes());
            Files.write(src.resolve("real.txt"), "real".getBytes());
            try { Files.createSymbolicLink(src.resolve("link.txt"), secret); }
            catch (UnsupportedOperationException | IOException e) { return; }   // platform without symlinks
            Path zip = dir.resolve("sym.zip");
            Archiver.zip(java.util.List.of(src), "sym", zip, null, null);
            Path root = Archiver.unzip(zip, dir.resolve("sym-out"), null, null);
            check(Files.exists(root.resolve("real.txt")) && !Files.exists(root.resolve("link.txt")), "link should be skipped");
        });

        // ---------------- history log ----------------
        test("history log: persists, reloads, escapes tabs/newlines, clears", () -> {
            Path log = dir.resolve("hist/history.tsv");
            HistoryLog h = new HistoryLog(log);
            h.add(new HistoryLog.Entry(java.time.Instant.now(), "ENCRYPT", "Image", "pho\tto\n.png", 1234,
                    HistoryLog.SUCCESS, 87, "ok\tdetail"));
            h.add(new HistoryLog.Entry(java.time.Instant.now(), "DECRYPT", "Image", "photo.png.stxt", 999,
                    HistoryLog.FAILED, 12, "Wrong password"));
            check(h.entries().size() == 2, "2 entries in memory");
            HistoryLog reloaded = new HistoryLog(log);
            check(reloaded.entries().size() == 2, "2 entries after reload: " + reloaded.entries().size());
            check(reloaded.entries().get(0).name().equals("pho to .png"), "escaped name: " + reloaded.entries().get(0).name());
            check(reloaded.entries().get(1).result().equals("FAILED"), "result kept");
            h.clear();
            check(h.entries().isEmpty() && !Files.exists(log), "cleared");
        });

        test("history log: keeps only the newest 5000 entries on load", () -> {
            Path log = dir.resolve("hist2/history.tsv");
            Files.createDirectories(log.getParent());
            StringBuilder sb = new StringBuilder("time\taction\tkind\tname\tsize\tresult\tmillis\tdetail\n");
            for (int i = 0; i < 5100; i++) {
                sb.append(java.time.Instant.now()).append("\tENCRYPT\tText\tfile").append(i).append(".txt\t1\tSUCCESS\t1\t\n");
            }
            sb.append("garbage line without tabs\n");
            Files.writeString(log, sb);
            HistoryLog h = new HistoryLog(log);
            check(h.entries().size() == 5000, "size " + h.entries().size());
            check(h.entries().get(4999).name().equals("file5099.txt"), "newest kept");
            check(new HistoryLog(log).entries().size() == 5000, "trim persisted");
        });

        test("streaming: 40 MB file round-trips within a small heap", () -> {
            Path in = dir.resolve("huge.bin");
            byte[] block = random(1 << 20);
            try (var out = Files.newOutputStream(in)) { for (int i = 0; i < 40; i++) out.write(block); }
            Path enc = dir.resolve("huge.stxt"), dec = dir.resolve("huge.out");
            crypto.encrypt(in, enc, PW, null, null);
            crypto.decrypt(enc, dec, PW, null, null);
            check(Files.mismatch(in, dec) == -1, "40 MB file differs after round trip");
        });

        System.out.println("\n" + passed + " passed, " + failed + " failed");
        try (var s = Files.walk(dir)) { s.sorted((a, b) -> b.compareTo(a)).forEach(p -> p.toFile().delete()); }
        System.exit(failed == 0 ? 0 : 1);
    }
}
