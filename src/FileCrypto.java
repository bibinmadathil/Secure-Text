import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PushbackInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.List;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/**
 * FileCrypto - streaming file encryption for text, image, video or any other file.
 *
 * Files are processed in fixed-size chunks (default 1 MB), so memory use stays small
 * no matter how large the file is. Every chunk is sealed with AES-256-GCM.
 *
 * <pre>
 * File format "STXT" v2 (big-endian; v1 files, which lack the flags byte, can still be read)
 *   magic        4 bytes  "STXT"
 *   version      1 byte   2
 *   flags        1 byte   1 = key file needed, 2 = folder archive (zip), 4 = no password (key file only)
 *   kdfIterations 4 bytes PBKDF2 iterations used for this file
 *   chunkSize    4 bytes  plaintext bytes per chunk
 *   salt        16 bytes  random per file
 *   noncePrefix  8 bytes  random per file
 *   extLength    1 byte
 *   extension    N bytes  original file extension (ASCII, may be empty)
 *   then repeated:  [4-byte ciphertext length][ciphertext + 16-byte GCM tag]
 * </pre>
 *
 * Security properties:
 * <ul>
 *   <li>Nonce for chunk i = noncePrefix || i (4 bytes). The key is unique per file (random
 *       salt), so a (key, nonce) pair is never reused.</li>
 *   <li>The whole header is authenticated as GCM associated data on every chunk, so editing
 *       the extension, chunk size or salt makes decryption fail.</li>
 *   <li>A "final chunk" flag is also authenticated. Cutting chunks off the end, appending
 *       data, or reordering chunks is detected.</li>
 *   <li>Output is written to a temporary ".part" file and only moved into place after every
 *       chunk has been verified, so a failed decryption never leaves plaintext behind.</li>
 * </ul>
 */
public class FileCrypto extends EncryptionManager {

    public static final String FILE_EXTENSION = "stxt";
    public static final int VERSION = 2;
    public static final int FLAG_KEYFILE = 1;
    public static final int FLAG_FOLDER = 2;
    public static final int FLAG_NO_PASSWORD = 4;
    private static final int KNOWN_FLAGS = 7;
    public static final int DEFAULT_CHUNK_SIZE = 1 << 20;        // 1 MB
    public static final int MIN_CHUNK_SIZE = 4 * 1024;
    public static final int MAX_CHUNK_SIZE = 16 * 1024 * 1024;
    public static final int MIN_ITERATIONS = 100_000;
    public static final int MAX_ITERATIONS = 10_000_000;

    private static final byte[] MAGIC = {'S', 'T', 'X', 'T'};
    private static final int NONCE_PREFIX_LENGTH = 8;
    private static final int TAG_BYTES = TAG_LENGTH_BITS / 8;
    private static final int MAX_EXTENSION_LENGTH = 10;
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";

    private final KeyManager keyManager;

    public FileCrypto(KeyManager keyManager) {
        super("File Crypto (chunked " + ALGORITHM_NAME + ")");
        this.keyManager = keyManager;
    }

    @Override
    public void initialize() throws GeneralSecurityException {
        Cipher.getInstance(TRANSFORMATION);
        keyManager.initialize();
        ready = true;
    }

    // ------------------------------------------------------------------
    // Small supporting types
    // ------------------------------------------------------------------

    /** Progress callback: bytes of the input file handled so far, and the input size. */
    @FunctionalInterface
    public interface Progress {
        void update(long done, long total);
    }

    /** Thrown when a file is not a valid / supported SecureText file. */
    public static class FormatException extends IOException {
        public FormatException(String message) { super(message); }
    }

    /** What protects a file: a password, a key file, or both. */
    public record Credentials(char[] password, Path keyFile) {
        public static Credentials ofPassword(char[] pw) { return new Credentials(pw, null); }
        boolean hasPassword() { return password != null && password.length > 0; }
    }

    /** Parsed file header. */
    public record Header(int version, int flags, int kdfIterations, int chunkSize,
                         byte[] salt, byte[] noncePrefix, String extension) {

        public boolean needsKeyFile() { return (flags & FLAG_KEYFILE) != 0; }
        public boolean isFolder() { return (flags & FLAG_FOLDER) != 0; }
        public boolean needsPassword() { return (flags & FLAG_NO_PASSWORD) == 0; }

        byte[] toBytes() {
            byte[] ext = extension.getBytes(StandardCharsets.US_ASCII);
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (DataOutputStream out = new DataOutputStream(bytes)) {
                out.write(MAGIC);
                out.writeByte(version);
                if (version >= 2) out.writeByte(flags);
                out.writeInt(kdfIterations);
                out.writeInt(chunkSize);
                out.write(salt);
                out.write(noncePrefix);
                out.writeByte(ext.length);
                out.write(ext);
            } catch (IOException e) {
                throw new IllegalStateException(e);   // cannot happen with a byte array
            }
            return bytes.toByteArray();
        }

        static Header read(InputStream in) throws IOException {
            byte[] fixed = in.readNBytes(MAGIC.length + 1);
            if (fixed.length < MAGIC.length + 1 || !Arrays.equals(Arrays.copyOf(fixed, MAGIC.length), MAGIC)) {
                throw new FormatException("This is not a SecureText encrypted file.");
            }
            int version = fixed[MAGIC.length] & 0xFF;
            if (version < 1 || version > VERSION) {
                throw new FormatException("This file was made by a newer version of SecureText (format " + version + ").");
            }
            int flags = version >= 2 ? readExactly(in, 1)[0] & 0xFF : 0;
            if ((flags & ~KNOWN_FLAGS) != 0) {
                throw new FormatException("This file uses features from a newer version of SecureText.");
            }
            int iterations = readInt(in);
            int chunkSize = readInt(in);
            if (iterations < MIN_ITERATIONS || iterations > MAX_ITERATIONS) {
                throw new FormatException("The file header is damaged (invalid key settings).");
            }
            if (chunkSize < MIN_CHUNK_SIZE || chunkSize > MAX_CHUNK_SIZE) {
                throw new FormatException("The file header is damaged (invalid chunk size).");
            }
            byte[] salt = readExactly(in, KeyManager.SALT_LENGTH_BYTES);
            byte[] prefix = readExactly(in, NONCE_PREFIX_LENGTH);
            int extLen = readExactly(in, 1)[0] & 0xFF;
            if (extLen > MAX_EXTENSION_LENGTH) {
                throw new FormatException("The file header is damaged (invalid extension).");
            }
            String ext = new String(readExactly(in, extLen), StandardCharsets.US_ASCII);
            if (!ext.matches("[a-z0-9]*")) {
                throw new FormatException("The file header is damaged (invalid extension).");
            }
            return new Header(version, flags, iterations, chunkSize, salt, prefix, ext);
        }
    }

    // ------------------------------------------------------------------
    // Public API
    // ------------------------------------------------------------------

    /** Drop the in-memory reference to the last derived key (call after each job). */
    public void clearKey() {
        keyManager.clearKey();
    }

    /** Read and validate only the header of an encrypted file (no password needed). */
    public static Header readHeader(Path encryptedFile) throws IOException {
        try (InputStream in = new BufferedInputStream(Files.newInputStream(encryptedFile))) {
            return Header.read(in);
        }
    }

    /** Lower-case alphanumeric extension of a file name, or "" if it has none / looks odd. */
    public static String sanitizeExtension(String fileName) {
        int dot = fileName.lastIndexOf('.');
        if (dot < 0 || dot == fileName.length() - 1) return "";
        String ext = fileName.substring(dot + 1).toLowerCase();
        return ext.matches("[a-z0-9]{1," + MAX_EXTENSION_LENGTH + "}") ? ext : "";
    }

    // ---- encryption ----

    public Header encrypt(Path input, Path output, char[] password,
                          Progress progress, BooleanSupplier cancelled)
            throws IOException, GeneralSecurityException {
        return encryptInternal(input, output, Credentials.ofPassword(password), DEFAULT_CHUNK_SIZE, false, progress, cancelled);
    }

    public Header encrypt(Path input, Path output, char[] password, int chunkSize,
                          Progress progress, BooleanSupplier cancelled)
            throws IOException, GeneralSecurityException {
        return encryptInternal(input, output, Credentials.ofPassword(password), chunkSize, false, progress, cancelled);
    }

    /** Encrypt one file protected by a password, a key file, or both. */
    public Header encrypt(Path input, Path output, Credentials credentials,
                          Progress progress, BooleanSupplier cancelled)
            throws IOException, GeneralSecurityException {
        return encryptInternal(input, output, credentials, DEFAULT_CHUNK_SIZE, false, progress, cancelled);
    }

    /**
     * Encrypt a folder (or several files and folders) as ONE encrypted archive. The sources are
     * zipped into a temporary file first (first half of the progress), then encrypted (second half).
     * Progress is reported out of 1000.
     */
    public Header encryptFolder(List<Path> sources, String rootName, Path output, Credentials credentials,
                                Progress progress, BooleanSupplier cancelled)
            throws IOException, GeneralSecurityException {
        Path tmp = Files.createTempFile("securetext-zip-", ".tmp");
        try {
            Archiver.zip(sources, rootName, tmp,
                    (d, t) -> { if (progress != null) progress.update(d * 500 / Math.max(1, t), 1000); }, cancelled);
            return encryptInternal(tmp, output, credentials, DEFAULT_CHUNK_SIZE, true,
                    (d, t) -> { if (progress != null) progress.update(500 + d * 500 / Math.max(1, t), 1000); }, cancelled);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private Header encryptInternal(Path input, Path output, Credentials creds, int chunkSize, boolean folder,
                                   Progress progress, BooleanSupplier cancelled)
            throws IOException, GeneralSecurityException {
        requireReady();
        if (chunkSize < MIN_CHUNK_SIZE || chunkSize > MAX_CHUNK_SIZE) {
            throw new IllegalArgumentException("Invalid chunk size.");
        }
        boolean usesKeyFile = creds.keyFile() != null;
        int flags = (usesKeyFile ? FLAG_KEYFILE : 0)
                | (usesKeyFile && !creds.hasPassword() ? FLAG_NO_PASSWORD : 0)
                | (folder ? FLAG_FOLDER : 0);
        byte[] prefix = new byte[NONCE_PREFIX_LENGTH];
        getSecureRandom().nextBytes(prefix);
        Header header = new Header(VERSION, flags, KeyManager.ITERATIONS, chunkSize, keyManager.generateSalt(),
                prefix, folder ? "zip" : sanitizeExtension(input.getFileName().toString()));
        SecretKey key = deriveKeyFor(creds, header);
        writeEncrypted(input, output, key, header, progress, cancelled);
        return header;
    }

    /** Core chunk loop (package-private so tests can also produce older-format files). */
    void writeEncrypted(Path input, Path output, SecretKey key, Header header,
                        Progress progress, BooleanSupplier cancelled) throws IOException, GeneralSecurityException {
        long total = Files.size(input);
        int chunkSize = header.chunkSize();
        byte[] headerBytes = header.toBytes();
        Path part = partFile(output);
        boolean success = false;
        try (InputStream in = new BufferedInputStream(Files.newInputStream(input), 1 << 16);
             OutputStream out = new BufferedOutputStream(Files.newOutputStream(part), 1 << 16)) {
            out.write(headerBytes);
            byte[] current = in.readNBytes(chunkSize);
            long counter = 0;
            long done = 0;
            while (true) {
                checkCancelled(cancelled);
                // Read ahead so we know whether 'current' is the final chunk.
                byte[] next = current.length == chunkSize ? in.readNBytes(chunkSize) : new byte[0];
                boolean last = next.length == 0;
                byte[] sealed = crypt(Cipher.ENCRYPT_MODE, key, header, headerBytes, counter, last, current);
                writeInt(out, sealed.length);
                out.write(sealed);
                done += current.length;
                if (progress != null) progress.update(done, total);
                Arrays.fill(current, (byte) 0);
                if (last) break;
                current = next;
                counter++;
            }
            out.flush();
            success = true;
        } finally {
            if (!success) Files.deleteIfExists(part);
        }
        moveIntoPlace(part, output);
    }

    // ---- decryption ----

    public Header decrypt(Path input, Path output, char[] password,
                          Progress progress, BooleanSupplier cancelled)
            throws IOException, GeneralSecurityException {
        return decrypt(input, output, Credentials.ofPassword(password), progress, cancelled);
    }

    /**
     * Decrypt {@code input} into {@code output}. Every chunk is authenticated; any failure
     * throws and leaves no output file. Throws CancellationException if cancelled.
     */
    public Header decrypt(Path input, Path output, Credentials creds,
                          Progress progress, BooleanSupplier cancelled)
            throws IOException, GeneralSecurityException {
        requireReady();
        long total = Files.size(input);
        Path part = partFile(output);
        boolean success = false;
        Header header;
        try (PushbackInputStream in = new PushbackInputStream(
                new BufferedInputStream(Files.newInputStream(input), 1 << 16), 1);
             OutputStream out = new BufferedOutputStream(Files.newOutputStream(part), 1 << 16)) {
            header = Header.read(in);
            byte[] headerBytes = header.toBytes();
            SecretKey key = deriveKeyFor(creds, header);
            long consumed = headerBytes.length;
            long counter = 0;
            while (true) {
                checkCancelled(cancelled);
                int length = readInt(in);
                if (length < TAG_BYTES || length > header.chunkSize() + TAG_BYTES) {
                    throw new FormatException("The file is damaged (invalid chunk length).");
                }
                byte[] sealed = readExactly(in, length);
                int peek = in.read();
                boolean last = peek == -1;
                if (!last) in.unread(peek);
                byte[] plain;
                try {
                    plain = crypt(Cipher.DECRYPT_MODE, key, header, headerBytes, counter, last, sealed);
                } catch (AEADBadTagException e) {
                    throw new AEADBadTagException(counter == 0
                            ? "Wrong password" + (header.needsKeyFile() ? " or key file" : "")
                              + ", or the file is damaged or has been modified."
                            : "The file is damaged, truncated or has been modified (failed at part "
                              + (counter + 1) + ").");
                }
                out.write(plain);
                Arrays.fill(plain, (byte) 0);
                consumed += 4L + length;
                if (progress != null) progress.update(consumed, total);
                if (last) break;
                counter++;
            }
            out.flush();
            success = true;
        } finally {
            if (!success) Files.deleteIfExists(part);
        }
        moveIntoPlace(part, output);
        return header;
    }

    // ---- key files ----

    /** Create a new random key file (refuses to overwrite an existing file). */
    public static void generateKeyFile(Path target) throws IOException {
        byte[] random = new byte[64];
        new java.security.SecureRandom().nextBytes(random);
        Files.write(target, Base64.getEncoder().encode(random), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
    }

    private SecretKey deriveKeyFor(Credentials creds, Header header) throws IOException, GeneralSecurityException {
        char[] pw = header.needsPassword() && creds.password() != null ? creds.password() : new char[0];
        if (!header.needsKeyFile()) {
            return keyManager.deriveKey(pw, header.salt(), header.kdfIterations());
        }
        if (creds.keyFile() == null) {
            throw new IllegalArgumentException("This file is protected by a key file. Please choose that key file.");
        }
        char[] hash = hashKeyFile(creds.keyFile());
        char[] secret = new char[pw.length + hash.length];
        System.arraycopy(pw, 0, secret, 0, pw.length);
        System.arraycopy(hash, 0, secret, pw.length, hash.length);
        Arrays.fill(hash, '\0');
        try {
            return keyManager.deriveKey(secret, header.salt(), header.kdfIterations());
        } finally {
            Arrays.fill(secret, '\0');
        }
    }

    /** SHA-256 of the key file contents as 64 hex characters. */
    private static char[] hashKeyFile(Path keyFile) throws IOException, GeneralSecurityException {
        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        long size = 0;
        try (InputStream in = new BufferedInputStream(Files.newInputStream(keyFile))) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                sha.update(buf, 0, n);
                size += n;
            }
        }
        if (size == 0) throw new IllegalArgumentException("The key file is empty.");
        char[] hex = new char[64];
        byte[] digest = sha.digest();
        for (int i = 0; i < 32; i++) {
            hex[2 * i] = Character.forDigit((digest[i] >> 4) & 0xF, 16);
            hex[2 * i + 1] = Character.forDigit(digest[i] & 0xF, 16);
        }
        return hex;
    }

    // ------------------------------------------------------------------
    // Internals
    // ------------------------------------------------------------------

    private byte[] crypt(int mode, SecretKey key, Header header, byte[] headerBytes,
                         long counter, boolean last, byte[] data) throws GeneralSecurityException {
        if (counter > 0xFFFFFFFFL) {
            throw new GeneralSecurityException("File too large for this format.");
        }
        byte[] nonce = new byte[NONCE_LENGTH_BYTES];
        System.arraycopy(header.noncePrefix(), 0, nonce, 0, NONCE_PREFIX_LENGTH);
        nonce[8] = (byte) (counter >>> 24);
        nonce[9] = (byte) (counter >>> 16);
        nonce[10] = (byte) (counter >>> 8);
        nonce[11] = (byte) counter;
        Cipher cipher = Cipher.getInstance(TRANSFORMATION);
        cipher.init(mode, key, new GCMParameterSpec(TAG_LENGTH_BITS, nonce));
        cipher.updateAAD(headerBytes);
        cipher.updateAAD(new byte[] {(byte) (last ? 1 : 0)});
        return cipher.doFinal(data);
    }

    private void requireReady() {
        if (!ready) throw new IllegalStateException("FileCrypto has not been initialized.");
    }

    private static void checkCancelled(BooleanSupplier cancelled) {
        if (cancelled != null && cancelled.getAsBoolean()) throw new CancellationException("Cancelled");
    }

    private static Path partFile(Path output) {
        return output.resolveSibling(output.getFileName() + ".part");
    }

    private static void moveIntoPlace(Path part, Path output) throws IOException {
        try {
            Files.move(part, output, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(part, output, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void writeInt(OutputStream out, int v) throws IOException {
        out.write(v >>> 24);
        out.write(v >>> 16);
        out.write(v >>> 8);
        out.write(v);
    }

    private static int readInt(InputStream in) throws IOException {
        byte[] b = readExactly(in, 4);
        return ((b[0] & 0xFF) << 24) | ((b[1] & 0xFF) << 16) | ((b[2] & 0xFF) << 8) | (b[3] & 0xFF);
    }

    private static byte[] readExactly(InputStream in, int n) throws IOException {
        byte[] b = in.readNBytes(n);
        if (b.length != n) throw new FormatException("The file is incomplete or truncated.");
        return b;
    }
}
