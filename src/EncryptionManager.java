import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;

/**
 * EncryptionManager (abstract parent class)
 *
 * Holds the AES-256-GCM constants and the secure random source, and is the common base for
 * FileCrypto (file encryption) and KeyManager (key derivation).
 *
 * Design note: in a production system encryption and key management would be independent
 * services. Here they share a base class to keep the cryptographic constants in one place.
 */
public abstract class EncryptionManager {

    public static final String ALGORITHM_NAME = "AES-256-GCM";
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    public static final int NONCE_LENGTH_BYTES = 12;   // recommended GCM nonce size
    public static final int TAG_LENGTH_BITS = 128;     // GCM authentication tag
    public static final int KEY_LENGTH_BYTES = 32;     // 256-bit key

    private final SecureRandom secureRandom = new SecureRandom();
    private final String managerName;
    protected boolean ready = false;

    protected EncryptionManager(String managerName) {
        this.managerName = managerName;
    }

    // ------------------------------------------------------------------
    // Shared behaviour that subclasses override (inheritance / polymorphism)
    // ------------------------------------------------------------------

    /** Prepare the manager for use. Each subclass provides its own version. */
    public abstract void initialize() throws IOException, GeneralSecurityException;

    /** Human-readable status line. Subclasses may override (method overriding). */
    public String describe() {
        return managerName + " [" + (ready ? "ready" : "not initialized") + "]";
    }

    public String getManagerName() { return managerName; }
    public boolean isReady()       { return ready; }

    /** Subclasses use the same SecureRandom (e.g. KeyManager for salts). */
    protected SecureRandom getSecureRandom() { return secureRandom; }

    // ------------------------------------------------------------------
    // Cryptographic operations
    // ------------------------------------------------------------------

    /** Generate a fresh random 12-byte nonce. Called once for EVERY encryption. */
    public byte[] generateNonce() {
        byte[] nonce = new byte[NONCE_LENGTH_BYTES];
        secureRandom.nextBytes(nonce);
        return nonce;
    }

    /**
     * Encrypt plaintext with AES-256-GCM.
     *
     * @return String[2]: {Base64 nonce, Base64 ciphertext+tag}
     */
    public String[] encryptText(String plaintext, SecretKey key) throws GeneralSecurityException {
        return encryptText(plaintext, key, null);
    }

    /**
     * Overloaded version that also binds "associated data" (we pass the record ID).
     * The data is not encrypted but is authenticated, so a ciphertext cannot be
     * silently moved to a different record ID.
     */
    public String[] encryptText(String plaintext, SecretKey key, String associatedData)
            throws GeneralSecurityException {
        checkKey(key);
        byte[] nonce = generateNonce();
        byte[] plainBytes = plaintext.getBytes(StandardCharsets.UTF_8);
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_LENGTH_BITS, nonce));
            if (associatedData != null) {
                cipher.updateAAD(associatedData.getBytes(StandardCharsets.UTF_8));
            }
            byte[] cipherBytes = cipher.doFinal(plainBytes);   // ciphertext || 16-byte tag
            return new String[] {
                    Base64.getEncoder().encodeToString(nonce),
                    Base64.getEncoder().encodeToString(cipherBytes)
            };
        } finally {
            Arrays.fill(plainBytes, (byte) 0);
        }
    }

    public String decryptText(String nonceBase64, String ciphertextBase64, SecretKey key)
            throws GeneralSecurityException {
        return decryptText(nonceBase64, ciphertextBase64, key, null);
    }

    /**
     * Decrypt and AUTHENTICATE. With a wrong key (or modified data) GCM throws
     * AEADBadTagException and no plaintext is ever returned.
     */
    public String decryptText(String nonceBase64, String ciphertextBase64, SecretKey key,
                              String associatedData) throws GeneralSecurityException {
        checkKey(key);
        if (!validateCiphertext(nonceBase64, ciphertextBase64)) {
            throw new GeneralSecurityException("Stored record has an invalid structure.");
        }
        byte[] nonce = Base64.getDecoder().decode(nonceBase64);
        byte[] cipherBytes = Base64.getDecoder().decode(ciphertextBase64);
        byte[] plainBytes = null;
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_LENGTH_BITS, nonce));
            if (associatedData != null) {
                cipher.updateAAD(associatedData.getBytes(StandardCharsets.UTF_8));
            }
            plainBytes = cipher.doFinal(cipherBytes);   // throws AEADBadTagException on failure
            return new String(plainBytes, StandardCharsets.UTF_8);
        } catch (AEADBadTagException e) {
            throw new AEADBadTagException(
                    "Authentication failed: wrong password, or the record was modified.");
        } finally {
            if (plainBytes != null) Arrays.fill(plainBytes, (byte) 0);
        }
    }

    /** Check that nonce/ciphertext are valid Base64 and have plausible sizes. */
    public boolean validateCiphertext(String nonceBase64, String ciphertextBase64) {
        if (nonceBase64 == null || ciphertextBase64 == null) return false;
        try {
            byte[] nonce = Base64.getDecoder().decode(nonceBase64);
            byte[] cipherBytes = Base64.getDecoder().decode(ciphertextBase64);
            // ciphertext must at least contain the 16-byte authentication tag
            return nonce.length == NONCE_LENGTH_BYTES && cipherBytes.length >= TAG_LENGTH_BITS / 8;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private void checkKey(SecretKey key) {
        if (key == null || key.getEncoded() == null || key.getEncoded().length != KEY_LENGTH_BYTES) {
            throw new IllegalArgumentException("A 256-bit AES key is required.");
        }
    }

    // ------------------------------------------------------------------
    // Concrete engine for plain text (a nested class keeps the top-level
    // class count at exactly five).
    // ------------------------------------------------------------------
    public static final class Standard extends EncryptionManager {
        public Standard() { super("Encryption Engine (" + ALGORITHM_NAME + ")"); }

        @Override
        public void initialize() throws GeneralSecurityException {
            Cipher.getInstance(TRANSFORMATION);   // fail early if AES-GCM is unavailable
            ready = true;
        }
    }
}
