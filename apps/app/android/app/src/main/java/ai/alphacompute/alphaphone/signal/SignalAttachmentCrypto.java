package ai.alphacompute.alphaphone.signal;

import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.regex.Pattern;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Standard Signal attachment end-to-end encryption and authenticated decryption.
 *
 * <p>Wire format matches Signal's {@code AttachmentCipherOutputStream} / {@code AttachmentCipherInputStream}:
 * {@code IV (16B) || AES-256-CBC-PKCS5Padding(plaintext, key[0..32], IV) || HMAC-SHA256(key[32..64], IV || aesCiphertext) (32B)},
 * with {@code digest = SHA-256(IV || aesCiphertext || mac)} verified in constant time before any CBC decryption.
 */
public final class SignalAttachmentCrypto {
    public static final int KEY_BYTES = 64;
    public static final int AES_KEY_BYTES = 32;
    public static final int MAC_KEY_BYTES = 32;
    public static final int IV_BYTES = 16;
    public static final int MAC_BYTES = 32;
    public static final int DIGEST_BYTES = 32;
    public static final int AES_BLOCK_BYTES = 16;
    public static final int PROFILE_KEY_BYTES = 32;
    public static final int PROFILE_AVATAR_IV_BYTES = 12;
    public static final int PROFILE_AVATAR_TAG_BYTES = 16;
    public static final int PROFILE_AVATAR_TAG_BITS = PROFILE_AVATAR_TAG_BYTES * 8;
    public static final int MAX_PROFILE_AVATAR_PLAINTEXT_BYTES = 2 * 1024 * 1024;
    public static final int MAX_PROFILE_AVATAR_CIPHERTEXT_BYTES =
        PROFILE_AVATAR_IV_BYTES + MAX_PROFILE_AVATAR_PLAINTEXT_BYTES + PROFILE_AVATAR_TAG_BYTES;

    /** Maximum raw plaintext bytes of all attachments together in one outbound message. */
    public static final int MAX_MESSAGE_UPLOAD_PLAINTEXT_BYTES = 4 * 1024 * 1024;
    /** Maximum raw plaintext bytes accepted when downloading and decrypting an inbound attachment. */
    public static final int MAX_DOWNLOAD_PLAINTEXT_BYTES = 8 * 1024 * 1024;
    /** Maximum encrypted Signal CDN attachment payload size accepted during download (accounts for Signal exponential zero-padding). */
    public static final int MAX_CIPHERTEXT_BYTES =
        getPaddedSize(MAX_DOWNLOAD_PLAINTEXT_BYTES) + IV_BYTES + AES_BLOCK_BYTES + MAC_BYTES;

    private static final double EXPONENTIAL_PADDING_BASE = 1.05;
    private static final int MIN_PADDED_ATTACHMENT_BYTES = 541;

    private static final Pattern SAFE_ATTACHMENT_ID = Pattern.compile("^[A-Za-z0-9_-]{1,128}$");
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private SignalAttachmentCrypto() {}

    /** Result of encrypting an outbound Signal attachment for CDN upload. */
    public record EncryptedAttachment(
        byte[] ciphertext,
        byte[] key,
        byte[] digest,
        int plaintextSize
    ) {}

    /** Validates that {@code id} is a safe attachment identifier with no path traversal or special characters. */
    public static String requireValidAttachmentId(String id) {
        if (id == null) {
            throw new IllegalArgumentException("Attachment id is required");
        }
        String trimmed = id.trim();
        if (!SAFE_ATTACHMENT_ID.matcher(trimmed).matches()) {
            throw new IllegalArgumentException("Invalid attachment id");
        }
        return trimmed;
    }

    /** Returns true when {@code id} is a syntactically safe attachment identifier. */
    public static boolean isValidAttachmentId(String id) {
        return id != null && SAFE_ATTACHMENT_ID.matcher(id.trim()).matches();
    }

    /** Encrypts {@code plaintext} using a freshly generated 64-byte AES+HMAC key and 16-byte IV. */
    public static EncryptedAttachment encrypt(byte[] plaintext) throws GeneralSecurityException {
        byte[] key64 = new byte[KEY_BYTES];
        byte[] iv16 = new byte[IV_BYTES];
        SECURE_RANDOM.nextBytes(key64);
        SECURE_RANDOM.nextBytes(iv16);
        return encrypt(plaintext, key64, iv16, MAX_MESSAGE_UPLOAD_PLAINTEXT_BYTES);
    }

    /** Encrypts {@code plaintext} using caller-supplied 64-byte key and 16-byte IV (for deterministic verification). */
    public static EncryptedAttachment encrypt(byte[] plaintext, byte[] key64, byte[] iv16)
        throws GeneralSecurityException {
        return encrypt(plaintext, key64, iv16, MAX_MESSAGE_UPLOAD_PLAINTEXT_BYTES);
    }

    /**
     * Computes Signal's standard exponential padded attachment length (matching Signal-Android's
     * {@code PaddingInputStream.getPaddedSize}) so ciphertext length does not leak exact file size.
     */
    public static int getPaddedSize(int plaintextSize) {
        if (plaintextSize <= 0) {
            return MIN_PADDED_ATTACHMENT_BYTES;
        }
        int bucket = (int) Math.floor(
            Math.pow(EXPONENTIAL_PADDING_BASE, Math.ceil(Math.log(plaintextSize) / Math.log(EXPONENTIAL_PADDING_BASE)))
        );
        return Math.max(MIN_PADDED_ATTACHMENT_BYTES, Math.max(plaintextSize, bucket));
    }

    static EncryptedAttachment encrypt(byte[] plaintext, byte[] key64, byte[] iv16, int maxPlaintextBytes)
        throws GeneralSecurityException {
        if (plaintext == null || plaintext.length == 0) {
            throw new IllegalArgumentException("Attachment plaintext must not be empty");
        }
        if (plaintext.length > maxPlaintextBytes) {
            throw new IllegalArgumentException("Attachment exceeds maximum upload size of " + maxPlaintextBytes + " bytes");
        }
        if (key64 == null || key64.length != KEY_BYTES) {
            throw new IllegalArgumentException("Attachment key must be exactly 64 bytes");
        }
        if (iv16 == null || iv16.length != IV_BYTES) {
            throw new IllegalArgumentException("Attachment IV must be exactly 16 bytes");
        }

        byte[] aesKey = Arrays.copyOfRange(key64, 0, AES_KEY_BYTES);
        byte[] macKey = Arrays.copyOfRange(key64, AES_KEY_BYTES, KEY_BYTES);

        int paddedLen = getPaddedSize(plaintext.length);
        byte[] paddedPlaintext = paddedLen == plaintext.length ? plaintext : Arrays.copyOf(plaintext, paddedLen);

        Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(aesKey, "AES"), new IvParameterSpec(iv16));
        byte[] aesCiphertext = cipher.doFinal(paddedPlaintext);

        Mac hmac = Mac.getInstance("HmacSHA256");
        hmac.init(new SecretKeySpec(macKey, "HmacSHA256"));
        hmac.update(iv16);
        hmac.update(aesCiphertext);
        byte[] mac = hmac.doFinal();

        byte[] payload = new byte[IV_BYTES + aesCiphertext.length + MAC_BYTES];
        System.arraycopy(iv16, 0, payload, 0, IV_BYTES);
        System.arraycopy(aesCiphertext, 0, payload, IV_BYTES, aesCiphertext.length);
        System.arraycopy(mac, 0, payload, IV_BYTES + aesCiphertext.length, MAC_BYTES);

        byte[] digest = sha256(payload);
        return new EncryptedAttachment(payload, Arrays.copyOf(key64, KEY_BYTES), digest, plaintext.length);
    }

    /**
     * Verifies the 32-byte SHA-256 ciphertext digest and 32-byte HMAC-SHA256 in constant time,
     * then decrypts the Signal CDN attachment payload.
     */
    public static byte[] decrypt(
        byte[] ciphertext,
        byte[] key64,
        byte[] expectedDigest,
        int expectedPlaintextSize
    ) throws GeneralSecurityException {
        return decrypt(ciphertext, key64, expectedDigest, expectedPlaintextSize, MAX_DOWNLOAD_PLAINTEXT_BYTES);
    }

    /**
     * Verifies digest and MAC in constant time and decrypts {@code ciphertext}, enforcing {@code maxPlaintextBytes}.
     */
    public static byte[] decrypt(
        byte[] ciphertext,
        byte[] key64,
        byte[] expectedDigest,
        int expectedPlaintextSize,
        int maxPlaintextBytes
    ) throws GeneralSecurityException {
        if (maxPlaintextBytes <= 0 || maxPlaintextBytes > MAX_DOWNLOAD_PLAINTEXT_BYTES) {
            throw new IllegalArgumentException("Invalid attachment size cap");
        }
        if (key64 == null || key64.length != KEY_BYTES) {
            throw new GeneralSecurityException("Attachment key must be exactly 64 bytes");
        }
        if (expectedDigest == null || expectedDigest.length != DIGEST_BYTES) {
            throw new GeneralSecurityException("Attachment SHA-256 digest must be exactly 32 bytes");
        }
        if (expectedPlaintextSize < 0 || expectedPlaintextSize > maxPlaintextBytes) {
            throw new GeneralSecurityException("Declared attachment size exceeds limit");
        }
        int maxPaddedPlaintextBytes = getPaddedSize(maxPlaintextBytes);
        int minCiphertextBytes = IV_BYTES + AES_BLOCK_BYTES + MAC_BYTES;
        int maxCiphertextBytes = maxPaddedPlaintextBytes + IV_BYTES + AES_BLOCK_BYTES + MAC_BYTES;
        if (ciphertext == null || ciphertext.length < minCiphertextBytes) {
            throw new GeneralSecurityException("Encrypted attachment payload is truncated");
        }
        if (ciphertext.length > maxCiphertextBytes) {
            throw new GeneralSecurityException("Encrypted attachment payload exceeds size cap");
        }
        int macOffset = ciphertext.length - MAC_BYTES;
        int aesLen = macOffset - IV_BYTES;
        if (aesLen <= 0 || (aesLen % AES_BLOCK_BYTES) != 0) {
            throw new GeneralSecurityException("Encrypted attachment ciphertext is not block-aligned");
        }

        byte[] actualDigest = sha256(ciphertext);
        if (!MessageDigest.isEqual(expectedDigest, actualDigest)) {
            throw new GeneralSecurityException("Attachment SHA-256 digest verification failed");
        }

        byte[] macKey = Arrays.copyOfRange(key64, AES_KEY_BYTES, KEY_BYTES);
        Mac hmac = Mac.getInstance("HmacSHA256");
        hmac.init(new SecretKeySpec(macKey, "HmacSHA256"));
        hmac.update(ciphertext, 0, macOffset);
        byte[] actualMac = hmac.doFinal();
        byte[] expectedMac = Arrays.copyOfRange(ciphertext, macOffset, ciphertext.length);
        if (!MessageDigest.isEqual(expectedMac, actualMac)) {
            throw new GeneralSecurityException("Attachment HMAC-SHA256 verification failed");
        }

        byte[] aesKey = Arrays.copyOfRange(key64, 0, AES_KEY_BYTES);
        byte[] iv = Arrays.copyOfRange(ciphertext, 0, IV_BYTES);
        Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(aesKey, "AES"), new IvParameterSpec(iv));
        byte[] decrypted = cipher.doFinal(ciphertext, IV_BYTES, aesLen);

        if (decrypted.length > maxPaddedPlaintextBytes) {
            throw new GeneralSecurityException("Decrypted attachment exceeds maximum allowed size");
        }
        if (expectedPlaintextSize > 0) {
            if (decrypted.length < expectedPlaintextSize) {
                throw new GeneralSecurityException("Decrypted attachment is shorter than declared size");
            }
            if (decrypted.length > expectedPlaintextSize) {
                for (int i = expectedPlaintextSize; i < decrypted.length; i++) {
                    if (decrypted[i] != 0) {
                        throw new GeneralSecurityException("Decrypted attachment trailing bytes are non-zero");
                    }
                }
                return Arrays.copyOf(decrypted, expectedPlaintextSize);
            }
        } else if (decrypted.length > maxPlaintextBytes) {
            throw new GeneralSecurityException("Decrypted attachment exceeds maximum allowed size");
        }
        return decrypted;
    }

    /**
     * Encrypts a Signal profile avatar using Signal's {@code ProfileCipherOutputStream} wire format:
     * {@code IV (12B) || AES-256-GCM(plaintext, key=profileKey[32], iv=IV[12], aad=empty) || GCM-Tag (16B)}.
     */
    public static byte[] encryptProfileAvatar(byte[] plaintext, byte[] profileKey32, byte[] iv12)
        throws GeneralSecurityException {
        if (plaintext == null || plaintext.length == 0) {
            throw new IllegalArgumentException("Profile avatar plaintext must not be empty");
        }
        if (plaintext.length > MAX_PROFILE_AVATAR_PLAINTEXT_BYTES) {
            throw new IllegalArgumentException("Profile avatar exceeds maximum size");
        }
        if (profileKey32 == null || profileKey32.length != PROFILE_KEY_BYTES) {
            throw new IllegalArgumentException("Profile key must be exactly 32 bytes");
        }
        if (iv12 == null || iv12.length != PROFILE_AVATAR_IV_BYTES) {
            throw new IllegalArgumentException("Profile avatar IV must be exactly 12 bytes");
        }
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(profileKey32, "AES"), new GCMParameterSpec(PROFILE_AVATAR_TAG_BITS, iv12));
        byte[] encryptedAndTag = cipher.doFinal(plaintext);
        byte[] out = new byte[PROFILE_AVATAR_IV_BYTES + encryptedAndTag.length];
        System.arraycopy(iv12, 0, out, 0, PROFILE_AVATAR_IV_BYTES);
        System.arraycopy(encryptedAndTag, 0, out, PROFILE_AVATAR_IV_BYTES, encryptedAndTag.length);
        return out;
    }

    /**
     * Authenticates and decrypts a Signal CDN profile avatar encrypted with Signal's
     * {@code ProfileCipherOutputStream} ({@code 12-byte IV || ciphertext || 16-byte GCM tag}, key = 32-byte {@code profileKey}).
     */
    public static byte[] decryptProfileAvatar(byte[] ciphertext, byte[] profileKey32)
        throws GeneralSecurityException {
        return decryptProfileAvatar(ciphertext, profileKey32, MAX_PROFILE_AVATAR_PLAINTEXT_BYTES);
    }

    /**
     * Authenticates and decrypts a Signal CDN profile avatar, failing closed on invalid key length,
     * truncated/oversized payloads, or GCM authentication tag failure.
     */
    public static byte[] decryptProfileAvatar(byte[] ciphertext, byte[] profileKey32, int maxPlaintextBytes)
        throws GeneralSecurityException {
        if (maxPlaintextBytes <= 0 || maxPlaintextBytes > MAX_PROFILE_AVATAR_PLAINTEXT_BYTES) {
            throw new IllegalArgumentException("Invalid profile avatar size cap");
        }
        if (profileKey32 == null || profileKey32.length != PROFILE_KEY_BYTES) {
            throw new GeneralSecurityException("Profile key must be exactly 32 bytes");
        }
        int minLen = PROFILE_AVATAR_IV_BYTES + PROFILE_AVATAR_TAG_BYTES + 1;
        int maxLen = PROFILE_AVATAR_IV_BYTES + maxPlaintextBytes + PROFILE_AVATAR_TAG_BYTES;
        if (ciphertext == null || ciphertext.length < minLen) {
            throw new GeneralSecurityException("Encrypted profile avatar payload is truncated");
        }
        if (ciphertext.length > maxLen) {
            throw new GeneralSecurityException("Encrypted profile avatar payload exceeds size cap");
        }
        byte[] iv = Arrays.copyOfRange(ciphertext, 0, PROFILE_AVATAR_IV_BYTES);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(profileKey32, "AES"), new GCMParameterSpec(PROFILE_AVATAR_TAG_BITS, iv));
        byte[] plaintext = cipher.doFinal(ciphertext, PROFILE_AVATAR_IV_BYTES, ciphertext.length - PROFILE_AVATAR_IV_BYTES);
        if (plaintext.length == 0 || plaintext.length > maxPlaintextBytes) {
            throw new GeneralSecurityException("Decrypted profile avatar length out of bounds");
        }
        return plaintext;
    }

    /** Computes SHA-256 digest of {@code data}. */
    public static byte[] sha256(byte[] data) throws GeneralSecurityException {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        return digest.digest(data);
    }
}
