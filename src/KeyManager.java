import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.Base64;

/**
 * Class 5 - KeyManager
 *
 * Creates and derives AES-256 keys. Passwords are NEVER stored. A 256-bit key is
 * derived with PBKDF2-HMAC-SHA256 from the password plus a random per-record salt.
 * The salt is saved with the record (it is not secret); the key and password are not.
 */
public class KeyManager extends EncryptionManager {

    private static final String KDF_ALGORITHM = "PBKDF2WithHmacSHA256";
    public static final int ITERATIONS = 600_000;      // OWASP guidance for PBKDF2-HMAC-SHA256
    public static final int SALT_LENGTH_BYTES = 16;
    public static final int MIN_PASSWORD_LENGTH = 8;

    private SecretKey currentKey;   // most recently generated / derived key (in memory only)

    public KeyManager() {
        super("Key Manager (PBKDF2-HMAC-SHA256)");
    }

    @Override
    public void initialize() throws GeneralSecurityException {
        SecretKeyFactory.getInstance(KDF_ALGORITHM);   // verify availability
        KeyGenerator.getInstance("AES");
        ready = true;
    }

    /** Generate a completely random AES-256 key (not password based). */
    public SecretKey generateKey() throws GeneralSecurityException {
        KeyGenerator generator = KeyGenerator.getInstance("AES");
        generator.init(256, getSecureRandom());
        currentKey = generator.generateKey();
        return currentKey;
    }

    /** New random salt - generate one for every new record. */
    public byte[] generateSalt() {
        byte[] salt = new byte[SALT_LENGTH_BYTES];
        getSecureRandom().nextBytes(salt);
        return salt;
    }

    /** Derive a 256-bit AES key from a password and salt (default iteration count). */
    public SecretKey deriveKey(char[] password, byte[] salt) throws GeneralSecurityException {
        return deriveKey(password, salt, ITERATIONS);
    }

    /**
     * Overload with an explicit iteration count. File headers store the count that was used,
     * so the strength can be raised later without breaking files encrypted earlier.
     */
    public SecretKey deriveKey(char[] password, byte[] salt, int iterations) throws GeneralSecurityException {
        validateKey(password);
        if (salt == null || salt.length < SALT_LENGTH_BYTES) {
            throw new IllegalArgumentException("Salt is missing or too short.");
        }
        PBEKeySpec spec = new PBEKeySpec(password, salt, iterations, KEY_LENGTH_BYTES * 8);
        try {
            byte[] keyBytes = SecretKeyFactory.getInstance(KDF_ALGORITHM).generateSecret(spec).getEncoded();
            currentKey = new SecretKeySpec(keyBytes, "AES");
            Arrays.fill(keyBytes, (byte) 0);
            return currentKey;
        } finally {
            spec.clearPassword();
        }
    }

    /** Overload: salt supplied as Base64 text (as stored in a record). */
    public SecretKey deriveKey(char[] password, String saltBase64) throws GeneralSecurityException {
        try {
            return deriveKey(password, Base64.getDecoder().decode(saltBase64));
        } catch (IllegalArgumentException e) {
            throw new GeneralSecurityException("Stored salt is not valid Base64.", e);
        }
    }

    /** Validate password input; throws IllegalArgumentException with a clear message. */
    public void validateKey(char[] password) {
        if (password == null || password.length == 0) {
            throw new IllegalArgumentException("Password cannot be empty.");
        }
        if (password.length < MIN_PASSWORD_LENGTH) {
            throw new IllegalArgumentException(
                    "Password must be at least " + MIN_PASSWORD_LENGTH + " characters long.");
        }
    }

    /** Return the last generated / derived key. */
    public SecretKey getSecretKey() {
        if (currentKey == null) {
            throw new IllegalStateException("No key has been generated or derived yet.");
        }
        return currentKey;
    }

    /** Drop the in-memory reference to the key once it is no longer needed. */
    public void clearKey() {
        currentKey = null;
    }
}
