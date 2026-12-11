package ai.alphacompute.alphaphone.signal;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.signal.libsignal.protocol.IdentityKey;
import org.signal.libsignal.protocol.IdentityKeyPair;
import org.signal.libsignal.protocol.InvalidKeyException;
import org.signal.libsignal.protocol.InvalidKeyIdException;
import org.signal.libsignal.protocol.InvalidMessageException;
import org.signal.libsignal.protocol.NoSessionException;
import org.signal.libsignal.protocol.ReusedBaseKeyException;
import org.signal.libsignal.protocol.SignalProtocolAddress;
import org.signal.libsignal.protocol.ecc.ECPublicKey;
import org.signal.libsignal.protocol.groups.state.SenderKeyRecord;
import org.signal.libsignal.protocol.state.IdentityKeyStore;
import org.signal.libsignal.protocol.state.KyberPreKeyRecord;
import org.signal.libsignal.protocol.state.PreKeyRecord;
import org.signal.libsignal.protocol.state.SessionRecord;
import org.signal.libsignal.protocol.state.SignalProtocolStore;
import org.signal.libsignal.protocol.state.SignedPreKeyRecord;

/**
 * Android Keystore AES-256-GCM encrypted persistent store backing Alpha's {@code libsignal 0.109.1}
 * protocol state (identity keys, Double Ratchet sessions, EC + ML-KEM-1024 Kyber prekeys, sender keys),
 * linked account credentials, and synchronized chat/message history.
 */
public final class SignalEncryptedStore implements SignalProtocolStore {
    private static final String KEYSTORE_PROVIDER = "AndroidKeyStore";
    private static final String KEY_ALIAS = "alpha_signal_store_v1";
    private static final String CIPHER_TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int GCM_IV_BYTES = 12;
    private static final int GCM_TAG_BITS = 128;
    private static final int MAX_MESSAGES_PER_CHAT = 500;
    private static final Set<PosixFilePermission> DIR_PRIVATE = PosixFilePermissions.fromString("rwx------");
    private static final Set<PosixFilePermission> FILE_PRIVATE = PosixFilePermissions.fromString("rw-------");

    /** Authenticated encryption seam (Android Keystore AES-256-GCM in production; injectable for JVM tests). */
    public interface CipherEngine {
        byte[] encrypt(byte[] plaintext) throws GeneralSecurityException;
        byte[] decrypt(byte[] ciphertext) throws GeneralSecurityException;
    }

    /** Linked Signal account metadata persisted inside the encrypted store. */
    public record AccountState(
        String aci,
        String pni,
        String number,
        int deviceId,
        String deviceName,
        String password,
        String profileKeyBase64,
        int aciRegistrationId,
        int pniRegistrationId,
        String aciIdentityKeyPairBase64,
        String pniIdentityKeyPairBase64,
        long lastSyncAt
    ) {
        public boolean isLinked() {
            return aci != null && !aci.isBlank()
                && password != null && !password.isBlank()
                && deviceId > 0
                && aciIdentityKeyPairBase64 != null && !aciIdentityKeyPairBase64.isBlank();
        }
    }

    /** Persisted Signal conversation summary. */
    public record ChatRecord(
        String id,
        String type,
        String title,
        String number,
        String aci,
        String lastMessage,
        long lastMessageAt,
        int unreadCount
    ) {
        public JSONObject toJson() throws JSONException {
            return new JSONObject()
                .put("id", id)
                .put("type", type)
                .put("title", title)
                .put("number", number == null ? JSONObject.NULL : number)
                .put("aci", aci == null ? JSONObject.NULL : aci)
                .put("lastMessage", lastMessage == null ? JSONObject.NULL : lastMessage)
                .put("lastMessageAt", lastMessageAt > 0L ? lastMessageAt : JSONObject.NULL)
                .put("unreadCount", unreadCount);
        }
    }

    /** Persisted encrypted Signal attachment metadata (key and digest stay inside {@code store.enc}). */
    public record AttachmentRecord(
        String id,
        String contentType,
        String fileName,
        int size,
        int width,
        int height,
        String caption,
        int cdnNumber,
        String cdnKey,
        long cdnId,
        String keyBase64,
        String digestBase64,
        long uploadTimestamp
    ) {
        /** Public JSON exposed across bridge and agent APIs; never exposes raw E2EE key or CDN secrets. */
        public JSONObject toPublicJson(boolean cached) throws JSONException {
            return new JSONObject()
                .put("id", id)
                .put("contentType", contentType == null || contentType.isBlank() ? "application/octet-stream" : contentType)
                .put("fileName", fileName == null ? JSONObject.NULL : fileName)
                .put("size", Math.max(0, size))
                .put("width", Math.max(0, width))
                .put("height", Math.max(0, height))
                .put("caption", caption == null ? JSONObject.NULL : caption)
                .put("cdnNumber", cdnNumber)
                .put("cached", cached);
        }

        JSONObject toStorageJson() throws JSONException {
            return new JSONObject()
                .put("id", id)
                .put("contentType", contentType == null ? "application/octet-stream" : contentType)
                .put("fileName", fileName == null ? JSONObject.NULL : fileName)
                .put("size", Math.max(0, size))
                .put("width", Math.max(0, width))
                .put("height", Math.max(0, height))
                .put("caption", caption == null ? JSONObject.NULL : caption)
                .put("cdnNumber", cdnNumber)
                .put("cdnKey", cdnKey == null ? JSONObject.NULL : cdnKey)
                .put("cdnId", cdnId)
                .put("keyBase64", keyBase64 == null ? JSONObject.NULL : keyBase64)
                .put("digestBase64", digestBase64 == null ? JSONObject.NULL : digestBase64)
                .put("uploadTimestamp", uploadTimestamp);
        }

        static AttachmentRecord fromStorageJson(JSONObject obj) {
            if (obj == null) return null;
            String id = obj.optString("id", "").trim();
            if (!SignalAttachmentCrypto.isValidAttachmentId(id)) return null;
            return new AttachmentRecord(
                id,
                obj.optString("contentType", "application/octet-stream"),
                optNullableString(obj, "fileName"),
                Math.max(0, obj.optInt("size", 0)),
                Math.max(0, obj.optInt("width", 0)),
                Math.max(0, obj.optInt("height", 0)),
                optNullableString(obj, "caption"),
                obj.optInt("cdnNumber", 0),
                optNullableString(obj, "cdnKey"),
                obj.optLong("cdnId", 0L),
                optNullableString(obj, "keyBase64"),
                optNullableString(obj, "digestBase64"),
                obj.optLong("uploadTimestamp", 0L)
            );
        }
    }

    /** Persisted decrypted Signal message entry. */
    public record MessageRecord(
        String id,
        String chatId,
        String senderId,
        String senderName,
        String direction,
        String text,
        long timestamp,
        boolean read,
        List<AttachmentRecord> attachments
    ) {
        public MessageRecord {
            attachments = attachments == null ? List.of() : List.copyOf(attachments);
        }

        public MessageRecord(
            String id,
            String chatId,
            String senderId,
            String senderName,
            String direction,
            String text,
            long timestamp,
            boolean read
        ) {
            this(id, chatId, senderId, senderName, direction, text, timestamp, read, List.of());
        }

        public JSONObject toJson() throws JSONException {
            return toPublicJson(null);
        }

        JSONObject toPublicJson(SignalEncryptedStore ownerStore) throws JSONException {
            JSONObject obj = new JSONObject()
                .put("id", id)
                .put("chatId", chatId)
                .put("senderId", senderId)
                .put("senderName", senderName)
                .put("direction", direction)
                .put("text", text)
                .put("timestamp", timestamp)
                .put("read", read);
            if (!attachments.isEmpty()) {
                JSONArray arr = new JSONArray();
                for (AttachmentRecord att : attachments) {
                    boolean cached = ownerStore != null && ownerStore.hasAttachmentBlob(att.id());
                    arr.put(att.toPublicJson(cached));
                }
                obj.put("attachments", arr);
            }
            return obj;
        }

        JSONObject toStorageJson() throws JSONException {
            JSONObject obj = new JSONObject()
                .put("id", id)
                .put("chatId", chatId)
                .put("senderId", senderId)
                .put("senderName", senderName)
                .put("direction", direction)
                .put("text", text)
                .put("timestamp", timestamp)
                .put("read", read);
            if (!attachments.isEmpty()) {
                JSONArray arr = new JSONArray();
                for (AttachmentRecord att : attachments) {
                    arr.put(att.toStorageJson());
                }
                obj.put("attachments", arr);
            }
            return obj;
        }
    }

    private final Path storeFile;
    private final Path fallbackKeyFile;
    private final Object lock = new Object();
    private volatile CipherEngine cipherEngine;

    private AccountState account;
    private final Map<String, String> remoteIdentities = new LinkedHashMap<>();
    private final Map<String, String> sessions = new LinkedHashMap<>();
    private final Map<Integer, String> preKeys = new LinkedHashMap<>();
    private final Map<Integer, String> signedPreKeys = new LinkedHashMap<>();
    private final Map<Integer, String> kyberPreKeys = new LinkedHashMap<>();
    private final Map<String, String> kyberUsedBaseKeys = new LinkedHashMap<>();
    private final Map<String, String> senderKeys = new LinkedHashMap<>();
    private final Map<String, ChatRecord> chats = new LinkedHashMap<>();
    private final Map<String, List<MessageRecord>> messagesByChat = new LinkedHashMap<>();
    private final Map<String, AttachmentRecord> attachmentsById = new LinkedHashMap<>();

    /** Opens or creates the Keystore-encrypted Signal store under {@code noBackupFilesDir/signal/store.enc}. */
    public static SignalEncryptedStore open(Context context) {
        Context appContext = Objects.requireNonNull(context, "context").getApplicationContext();
        Path file = appContext.getNoBackupFilesDir().toPath().resolve("signal").resolve("store.enc");
        CipherEngine keystoreCipher = tryCreateKeystoreCipherEngine();
        if (keystoreCipher != null) {
            return new SignalEncryptedStore(file, null, keystoreCipher);
        }
        Path fallbackKey = file.getParent().resolve("store.key");
        return new SignalEncryptedStore(file, fallbackKey, createFileBackedAesKey(fallbackKey));
    }

    /** Opens an encrypted Signal store at {@code storeFile} using {@code cipherEngine}. */
    public SignalEncryptedStore(Path storeFile, CipherEngine cipherEngine) {
        this(storeFile, null, cipherEngine);
    }

    SignalEncryptedStore(Path storeFile, Path fallbackKeyFile, CipherEngine cipherEngine) {
        this.storeFile = Objects.requireNonNull(storeFile, "storeFile");
        this.fallbackKeyFile = fallbackKeyFile;
        this.cipherEngine = Objects.requireNonNull(cipherEngine, "cipherEngine");
        loadFromDiskQuietly();
    }

    /** Creates an AES-256-GCM cipher backed by a fixed 256-bit key with caller-supplied IV (software key path). */
    public static CipherEngine aesGcmCipher(byte[] key32Bytes) {
        return createSoftwareAesGcmCipher(key32Bytes, false);
    }

    /** Creates an AES-256-GCM cipher using provider-generated IVs ({@code cipher.init(ENCRYPT_MODE, key)} + {@code cipher.getIV()}). */
    public static CipherEngine aesGcmCipherWithProviderIv(byte[] key32Bytes) {
        return createSoftwareAesGcmCipher(key32Bytes, true);
    }

    private static CipherEngine createSoftwareAesGcmCipher(byte[] key32Bytes, boolean providerGeneratesIv) {
        if (key32Bytes == null || key32Bytes.length != 32) {
            throw new IllegalArgumentException("AES-256 key must be exactly 32 bytes");
        }
        SecretKey key = new SecretKeySpec(key32Bytes.clone(), "AES");
        return new AesGcmCipherEngine(key, new SecureRandom(), providerGeneratesIv);
    }

    private static CipherEngine tryCreateKeystoreCipherEngine() {
        try {
            KeyStore ks = KeyStore.getInstance(KEYSTORE_PROVIDER);
            ks.load(null);
            SecretKey key = (SecretKey) ks.getKey(KEY_ALIAS, null);
            if (key == null) {
                KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER);
                KeyGenParameterSpec spec = new KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .setRandomizedEncryptionRequired(true)
                    .build();
                generator.init(spec);
                key = generator.generateKey();
            }
            return new AesGcmCipherEngine(key, new SecureRandom(), true);
        } catch (GeneralSecurityException | IOException | RuntimeException keystoreUnavailable) {
            return null;
        }
    }

    private static CipherEngine createFileBackedAesKey(Path keyFile) {
        try {
            ensurePrivateDir(keyFile.getParent());
            byte[] keyBytes;
            if (Files.isRegularFile(keyFile)) {
                keyBytes = Files.readAllBytes(keyFile);
            } else {
                keyBytes = new byte[32];
                new SecureRandom().nextBytes(keyBytes);
                writePrivateBytes(keyFile, keyBytes);
            }
            if (keyBytes.length != 32) {
                keyBytes = new byte[32];
                new SecureRandom().nextBytes(keyBytes);
                writePrivateBytes(keyFile, keyBytes);
            }
            return aesGcmCipher(keyBytes);
        } catch (IOException failed) {
            throw new IllegalStateException("Unable to initialize Signal store cipher", failed);
        }
    }

    /** Returns the persisted Signal account state, or null when unlinked. */
    public AccountState account() {
        synchronized (lock) {
            return account;
        }
    }

    /** Persists linked Signal account credentials and identity keys atomically to encrypted disk. */
    public void saveAccount(AccountState next) {
        synchronized (lock) {
            account = next;
            persistLocked();
        }
    }

    /** Updates the last successful sync timestamp on the linked account. */
    public void touchLastSync(long epochMs) {
        synchronized (lock) {
            if (account == null) return;
            account = new AccountState(
                account.aci(),
                account.pni(),
                account.number(),
                account.deviceId(),
                account.deviceName(),
                account.password(),
                account.profileKeyBase64(),
                account.aciRegistrationId(),
                account.pniRegistrationId(),
                account.aciIdentityKeyPairBase64(),
                account.pniIdentityKeyPairBase64(),
                epochMs
            );
            persistLocked();
        }
    }

    /** Records an inbound or outbound message, updating or creating the corresponding conversation entry. */
    public MessageRecord recordMessage(
        String chatId,
        String chatType,
        String chatTitle,
        String chatNumber,
        String chatAci,
        String messageId,
        String senderId,
        String senderName,
        String direction,
        String text,
        long timestamp,
        boolean read
    ) {
        return recordMessage(
            chatId,
            chatType,
            chatTitle,
            chatNumber,
            chatAci,
            messageId,
            senderId,
            senderName,
            direction,
            text,
            timestamp,
            read,
            List.of()
        );
    }

    /** Records an inbound or outbound message with optional encrypted attachment metadata. */
    public MessageRecord recordMessage(
        String chatId,
        String chatType,
        String chatTitle,
        String chatNumber,
        String chatAci,
        String messageId,
        String senderId,
        String senderName,
        String direction,
        String text,
        long timestamp,
        boolean read,
        List<AttachmentRecord> attachments
    ) {
        synchronized (lock) {
            String resolvedChatId = chatId.trim();
            String resolvedMsgId = (messageId == null || messageId.isBlank())
                ? "msg-" + UUID.randomUUID()
                : messageId.trim();
            long resolvedTs = timestamp > 0L ? timestamp : System.currentTimeMillis();
            List<MessageRecord> list = messagesByChat.computeIfAbsent(resolvedChatId, k -> new ArrayList<>());
            for (MessageRecord existing : list) {
                if (existing.id().equals(resolvedMsgId)) {
                    return existing;
                }
            }
            List<AttachmentRecord> safeAttachments = attachments == null ? List.of() : List.copyOf(attachments);
            MessageRecord record = new MessageRecord(
                resolvedMsgId,
                resolvedChatId,
                senderId == null ? "" : senderId,
                senderName == null || senderName.isBlank() ? resolvedChatId : senderName,
                direction,
                text == null ? "" : text,
                resolvedTs,
                read,
                safeAttachments
            );
            list.add(record);
            for (AttachmentRecord att : safeAttachments) {
                attachmentsById.put(att.id(), att);
            }
            list.sort(Comparator.comparingLong(MessageRecord::timestamp));
            if (list.size() > MAX_MESSAGES_PER_CHAT) {
                List<MessageRecord> evicted = new ArrayList<>(list.subList(0, list.size() - MAX_MESSAGES_PER_CHAT));
                list.subList(0, list.size() - MAX_MESSAGES_PER_CHAT).clear();
                for (MessageRecord oldMsg : evicted) {
                    for (AttachmentRecord oldAtt : oldMsg.attachments()) {
                        attachmentsById.remove(oldAtt.id());
                        deleteAttachmentBlobQuietly(oldAtt.id());
                    }
                }
            }

            ChatRecord prior = chats.get(resolvedChatId);
            int unread = prior == null ? 0 : prior.unreadCount();
            if ("inbound".equals(direction) && !read) {
                unread += 1;
            }
            String finalTitle = (chatTitle != null && !chatTitle.isBlank())
                ? chatTitle
                : (prior != null && !prior.title().isBlank() ? prior.title() : resolvedChatId);
            String finalNumber = (chatNumber != null && !chatNumber.isBlank())
                ? chatNumber
                : (prior != null ? prior.number() : null);
            String finalAci = (chatAci != null && !chatAci.isBlank())
                ? chatAci
                : (prior != null ? prior.aci() : null);
            String finalType = (chatType != null && !chatType.isBlank())
                ? chatType
                : (prior != null ? prior.type() : "direct");
            long lastTs = prior == null ? resolvedTs : Math.max(prior.lastMessageAt(), resolvedTs);
            String previewText = formatMessagePreview(record);
            String lastText = (prior == null || resolvedTs >= prior.lastMessageAt()) ? previewText : prior.lastMessage();

            chats.put(
                resolvedChatId,
                new ChatRecord(resolvedChatId, finalType, finalTitle, finalNumber, finalAci, lastText, lastTs, unread)
            );
            persistLocked();
            return record;
        }
    }

    /** Formats a public JSON representation of {@code msg} with live attachment cache status. */
    public JSONObject toPublicMessageJson(MessageRecord msg) throws JSONException {
        return msg.toPublicJson(this);
    }

    /** Looks up stored attachment metadata by its validated attachment identifier, or null when absent. */
    public AttachmentRecord findAttachment(String attachmentId) {
        if (!SignalAttachmentCrypto.isValidAttachmentId(attachmentId)) return null;
        synchronized (lock) {
            return attachmentsById.get(attachmentId.trim());
        }
    }

    /** Encrypts and persists decrypted attachment bytes at rest under {@code attachments/<id>.enc}. */
    public void putAttachmentBlob(String attachmentId, byte[] plaintextBytes) {
        String safeId = SignalAttachmentCrypto.requireValidAttachmentId(attachmentId);
        if (plaintextBytes == null || plaintextBytes.length == 0) {
            throw new IllegalArgumentException("Attachment bytes must not be empty");
        }
        synchronized (lock) {
            try {
                CipherEngine activeCipher = ensureCipherLocked();
                byte[] encrypted = activeCipher.encrypt(plaintextBytes);
                writePrivateBytes(attachmentBlobPath(safeId), encrypted);
            } catch (GeneralSecurityException | IOException failed) {
                throw new IllegalStateException("Failed to persist encrypted Signal attachment blob", failed);
            }
        }
    }

    /** Reads and decrypts a locally cached attachment blob, or returns null when not cached. */
    public byte[] getAttachmentBlob(String attachmentId) {
        if (!SignalAttachmentCrypto.isValidAttachmentId(attachmentId)) return null;
        String safeId = attachmentId.trim();
        synchronized (lock) {
            Path blobPath = attachmentBlobPath(safeId);
            if (!Files.isRegularFile(blobPath)) return null;
            try {
                byte[] encrypted = Files.readAllBytes(blobPath);
                if (encrypted.length == 0) return null;
                return ensureCipherLocked().decrypt(encrypted);
            } catch (GeneralSecurityException | IOException failed) {
                return null;
            }
        }
    }

    /** Returns true when an encrypted local cache file exists for {@code attachmentId}. */
    public boolean hasAttachmentBlob(String attachmentId) {
        if (!SignalAttachmentCrypto.isValidAttachmentId(attachmentId)) return false;
        return Files.isRegularFile(attachmentBlobPath(attachmentId.trim()));
    }

    private Path attachmentsDir() {
        Path parent = storeFile.getParent();
        return parent == null ? Path.of("attachments") : parent.resolve("attachments");
    }

    private Path attachmentBlobPath(String safeAttachmentId) {
        return attachmentsDir().resolve(safeAttachmentId + ".enc");
    }

    private void deleteAttachmentBlobQuietly(String attachmentId) {
        if (!SignalAttachmentCrypto.isValidAttachmentId(attachmentId)) return;
        try {
            Files.deleteIfExists(attachmentBlobPath(attachmentId.trim()));
        } catch (IOException ignored) {
        }
    }

    private static String formatMessagePreview(MessageRecord record) {
        if (record.text() != null && !record.text().isBlank()) {
            return record.text();
        }
        if (record.attachments().isEmpty()) {
            return "";
        }
        AttachmentRecord first = record.attachments().get(0);
        String ct = first.contentType() == null ? "" : first.contentType().toLowerCase(Locale.ROOT);
        if (ct.startsWith("image/")) {
            return record.attachments().size() > 1 ? "[Photos]" : "[Photo]";
        }
        if (first.fileName() != null && !first.fileName().isBlank()) {
            return "[File: " + first.fileName() + "]";
        }
        return "[File]";
    }

    /** Returns chats sorted by most recent message descending, capped at {@code limit}. */
    public List<ChatRecord> listChats(int limit) {
        synchronized (lock) {
            int max = Math.max(1, Math.min(limit, 200));
            List<ChatRecord> sorted = new ArrayList<>(chats.values());
            sorted.sort((a, b) -> Long.compare(b.lastMessageAt(), a.lastMessageAt()));
            if (sorted.size() > max) {
                return new ArrayList<>(sorted.subList(0, max));
            }
            return sorted;
        }
    }

    /** Finds a stored chat by exact chat id, ACI, or E.164 phone number. */
    public ChatRecord findChat(String chatIdOrAddress) {
        if (chatIdOrAddress == null || chatIdOrAddress.isBlank()) return null;
        String needle = chatIdOrAddress.trim();
        synchronized (lock) {
            ChatRecord exact = chats.get(needle);
            if (exact != null) return exact;
            for (ChatRecord candidate : chats.values()) {
                if (needle.equalsIgnoreCase(candidate.aci()) || needle.equals(candidate.number())) {
                    return candidate;
                }
            }
            return null;
        }
    }

    /** Returns messages for {@code chatId} strictly older than {@code beforeMs} (when > 0), newest last, capped at {@code limit}. */
    public List<MessageRecord> listMessages(String chatId, int limit, long beforeMs) {
        synchronized (lock) {
            List<MessageRecord> list = messagesByChat.get(chatId);
            if (list == null || list.isEmpty()) return List.of();
            int max = Math.max(1, Math.min(limit, 200));
            List<MessageRecord> filtered = new ArrayList<>();
            for (MessageRecord item : list) {
                if (beforeMs > 0L && item.timestamp() >= beforeMs) continue;
                filtered.add(item);
            }
            if (filtered.size() > max) {
                return new ArrayList<>(filtered.subList(filtered.size() - max, filtered.size()));
            }
            return filtered;
        }
    }

    /** Searches decrypted messages across all chats case-insensitively, newest first. */
    public List<JSONObject> searchMessages(String query, int limit) throws JSONException {
        String needle = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        if (needle.isEmpty()) return List.of();
        int max = Math.max(1, Math.min(limit, 100));
        List<MessageRecord> hits = new ArrayList<>();
        Map<String, String> titles = new LinkedHashMap<>();
        synchronized (lock) {
            for (Map.Entry<String, List<MessageRecord>> entry : messagesByChat.entrySet()) {
                ChatRecord chat = chats.get(entry.getKey());
                String title = chat != null ? chat.title() : entry.getKey();
                titles.put(entry.getKey(), title);
                for (MessageRecord msg : entry.getValue()) {
                    if (matchesSearchQuery(msg, needle)) {
                        hits.add(msg);
                    }
                }
            }
        }
        hits.sort((a, b) -> Long.compare(b.timestamp(), a.timestamp()));
        int count = Math.min(hits.size(), max);
        List<JSONObject> results = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            MessageRecord hit = hits.get(i);
            results.add(
                new JSONObject()
                    .put("chatId", hit.chatId())
                    .put("chatTitle", titles.getOrDefault(hit.chatId(), hit.chatId()))
                    .put("messageId", hit.id())
                    .put("senderId", hit.senderId())
                    .put("senderName", hit.senderName())
                    .put("text", formatMessagePreview(hit))
                    .put("timestamp", hit.timestamp())
            );
        }
        return results;
    }

    private static boolean matchesSearchQuery(MessageRecord msg, String needle) {
        if (msg.text().toLowerCase(Locale.ROOT).contains(needle)
            || msg.senderName().toLowerCase(Locale.ROOT).contains(needle)) {
            return true;
        }
        for (AttachmentRecord att : msg.attachments()) {
            if (att.fileName() != null && att.fileName().toLowerCase(Locale.ROOT).contains(needle)) {
                return true;
            }
            if (att.caption() != null && att.caption().toLowerCase(Locale.ROOT).contains(needle)) {
                return true;
            }
        }
        return false;
    }

    /** Returns the number of stored conversations. */
    public int chatCount() {
        synchronized (lock) {
            return chats.size();
        }
    }

    /** Returns total unread messages across all stored conversations. */
    public int totalUnreadCount() {
        synchronized (lock) {
            int total = 0;
            for (ChatRecord chat : chats.values()) {
                total += Math.max(0, chat.unreadCount());
            }
            return total;
        }
    }

    /** Persists a serialized session blob directly (for tests and low-level migration). */
    public void putRawSession(String addressKey, byte[] serializedSession) {
        synchronized (lock) {
            sessions.put(addressKey, Base64.getEncoder().encodeToString(serializedSession));
            persistLocked();
        }
    }

    /** Reads a raw serialized session blob directly (or null when absent). */
    public byte[] getRawSession(String addressKey) {
        synchronized (lock) {
            String encoded = sessions.get(addressKey);
            return encoded == null ? null : Base64.getDecoder().decode(encoded);
        }
    }

    /** Permanently wipes all Signal credentials, protocol keys, sessions, chats, and encrypted store files. */
    public void wipe() {
        synchronized (lock) {
            account = null;
            remoteIdentities.clear();
            sessions.clear();
            preKeys.clear();
            signedPreKeys.clear();
            kyberPreKeys.clear();
            kyberUsedBaseKeys.clear();
            senderKeys.clear();
            chats.clear();
            messagesByChat.clear();
            attachmentsById.clear();
            Path blobsDir = attachmentsDir();
            if (Files.isDirectory(blobsDir)) {
                try (var stream = Files.walk(blobsDir)) {
                    stream.sorted(Comparator.reverseOrder()).forEach(path -> {
                        try {
                            Files.deleteIfExists(path);
                        } catch (IOException ignored) {
                        }
                    });
                } catch (IOException ignored) {
                }
            }
            try {
                Files.deleteIfExists(storeFile);
            } catch (IOException ignored) {
            }
            if (fallbackKeyFile != null) {
                try {
                    Files.deleteIfExists(fallbackKeyFile);
                } catch (IOException ignored) {
                }
                cipherEngine = null;
            }
        }
    }

    // ---- SignalProtocolStore implementation ----

    @Override public IdentityKeyPair getIdentityKeyPair() {
        synchronized (lock) {
            if (account == null || account.aciIdentityKeyPairBase64() == null) {
                throw new IllegalStateException("Signal account identity key pair is not initialized");
            }
            try {
                return new IdentityKeyPair(Base64.getDecoder().decode(account.aciIdentityKeyPairBase64()));
            } catch (InvalidKeyException invalid) {
                throw new IllegalStateException("Stored Signal identity key pair is corrupt", invalid);
            }
        }
    }

    @Override public int getLocalRegistrationId() {
        synchronized (lock) {
            return account == null ? 0 : account.aciRegistrationId();
        }
    }

    @Override public IdentityKeyStore.IdentityChange saveIdentity(SignalProtocolAddress address, IdentityKey identityKey) {
        synchronized (lock) {
            String key = addressKey(address);
            String encoded = Base64.getEncoder().encodeToString(identityKey.serialize());
            String prior = remoteIdentities.put(key, encoded);
            persistLocked();
            if (prior == null || prior.equals(encoded)) {
                return IdentityKeyStore.IdentityChange.NEW_OR_UNCHANGED;
            }
            return IdentityKeyStore.IdentityChange.REPLACED_EXISTING;
        }
    }

    @Override public boolean isTrustedIdentity(
        SignalProtocolAddress address,
        IdentityKey identityKey,
        IdentityKeyStore.Direction direction
    ) {
        synchronized (lock) {
            String stored = remoteIdentities.get(addressKey(address));
            if (stored == null) return true;
            String encoded = Base64.getEncoder().encodeToString(identityKey.serialize());
            return stored.equals(encoded);
        }
    }

    @Override public IdentityKey getIdentity(SignalProtocolAddress address) {
        synchronized (lock) {
            String encoded = remoteIdentities.get(addressKey(address));
            if (encoded == null) return null;
            try {
                return new IdentityKey(Base64.getDecoder().decode(encoded));
            } catch (InvalidKeyException invalid) {
                return null;
            }
        }
    }

    @Override public SessionRecord loadSession(SignalProtocolAddress address) {
        synchronized (lock) {
            String encoded = sessions.get(addressKey(address));
            if (encoded == null) return new SessionRecord();
            try {
                return new SessionRecord(Base64.getDecoder().decode(encoded));
            } catch (InvalidMessageException invalid) {
                return new SessionRecord();
            }
        }
    }

    @Override public List<SessionRecord> loadExistingSessions(List<SignalProtocolAddress> addresses) throws NoSessionException {
        synchronized (lock) {
            List<SessionRecord> out = new ArrayList<>(addresses.size());
            for (SignalProtocolAddress address : addresses) {
                String encoded = sessions.get(addressKey(address));
                if (encoded == null) {
                    throw new NoSessionException("No session for " + address);
                }
                try {
                    out.add(new SessionRecord(Base64.getDecoder().decode(encoded)));
                } catch (InvalidMessageException invalid) {
                    throw new NoSessionException("Corrupt session for " + address);
                }
            }
            return out;
        }
    }

    @Override public List<Integer> getSubDeviceSessions(String name) {
        synchronized (lock) {
            String prefix = name + ".";
            List<Integer> devices = new ArrayList<>();
            for (String key : sessions.keySet()) {
                if (key.startsWith(prefix)) {
                    try {
                        int dev = Integer.parseInt(key.substring(prefix.length()));
                        if (dev != 1) {
                            devices.add(dev);
                        }
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
            return devices;
        }
    }

    /** Returns all known device ids (including device 1) that have an active Signal session for {@code name}. */
    public List<Integer> getAllDeviceSessionIds(String name) {
        synchronized (lock) {
            String prefix = name + ".";
            List<Integer> devices = new ArrayList<>();
            for (String key : sessions.keySet()) {
                if (key.startsWith(prefix)) {
                    try {
                        devices.add(Integer.parseInt(key.substring(prefix.length())));
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
            return devices;
        }
    }

    @Override public void storeSession(SignalProtocolAddress address, SessionRecord record) {
        synchronized (lock) {
            sessions.put(addressKey(address), Base64.getEncoder().encodeToString(record.serialize()));
            persistLocked();
        }
    }

    @Override public boolean containsSession(SignalProtocolAddress address) {
        synchronized (lock) {
            return sessions.containsKey(addressKey(address));
        }
    }

    @Override public void deleteSession(SignalProtocolAddress address) {
        synchronized (lock) {
            if (sessions.remove(addressKey(address)) != null) {
                persistLocked();
            }
        }
    }

    @Override public void deleteAllSessions(String name) {
        synchronized (lock) {
            String prefix = name + ".";
            boolean removed = sessions.keySet().removeIf(k -> k.startsWith(prefix));
            if (removed) persistLocked();
        }
    }

    @Override public PreKeyRecord loadPreKey(int preKeyId) throws InvalidKeyIdException {
        synchronized (lock) {
            String encoded = preKeys.get(preKeyId);
            if (encoded == null) throw new InvalidKeyIdException("Missing prekey " + preKeyId);
            try {
                return new PreKeyRecord(Base64.getDecoder().decode(encoded));
            } catch (InvalidMessageException invalid) {
                throw new InvalidKeyIdException("Corrupt prekey " + preKeyId);
            }
        }
    }

    @Override public void storePreKey(int preKeyId, PreKeyRecord record) {
        synchronized (lock) {
            preKeys.put(preKeyId, Base64.getEncoder().encodeToString(record.serialize()));
            persistLocked();
        }
    }

    @Override public boolean containsPreKey(int preKeyId) {
        synchronized (lock) {
            return preKeys.containsKey(preKeyId);
        }
    }

    @Override public void removePreKey(int preKeyId) {
        synchronized (lock) {
            if (preKeys.remove(preKeyId) != null) persistLocked();
        }
    }

    @Override public SignedPreKeyRecord loadSignedPreKey(int signedPreKeyId) throws InvalidKeyIdException {
        synchronized (lock) {
            String encoded = signedPreKeys.get(signedPreKeyId);
            if (encoded == null) throw new InvalidKeyIdException("Missing signed prekey " + signedPreKeyId);
            try {
                return new SignedPreKeyRecord(Base64.getDecoder().decode(encoded));
            } catch (InvalidMessageException invalid) {
                throw new InvalidKeyIdException("Corrupt signed prekey " + signedPreKeyId);
            }
        }
    }

    @Override public List<SignedPreKeyRecord> loadSignedPreKeys() {
        synchronized (lock) {
            List<SignedPreKeyRecord> out = new ArrayList<>();
            for (String encoded : signedPreKeys.values()) {
                try {
                    out.add(new SignedPreKeyRecord(Base64.getDecoder().decode(encoded)));
                } catch (InvalidMessageException ignored) {
                }
            }
            return out;
        }
    }

    @Override public void storeSignedPreKey(int signedPreKeyId, SignedPreKeyRecord record) {
        synchronized (lock) {
            signedPreKeys.put(signedPreKeyId, Base64.getEncoder().encodeToString(record.serialize()));
            persistLocked();
        }
    }

    @Override public boolean containsSignedPreKey(int signedPreKeyId) {
        synchronized (lock) {
            return signedPreKeys.containsKey(signedPreKeyId);
        }
    }

    @Override public void removeSignedPreKey(int signedPreKeyId) {
        synchronized (lock) {
            if (signedPreKeys.remove(signedPreKeyId) != null) persistLocked();
        }
    }

    @Override public KyberPreKeyRecord loadKyberPreKey(int kyberPreKeyId) throws InvalidKeyIdException {
        synchronized (lock) {
            String encoded = kyberPreKeys.get(kyberPreKeyId);
            if (encoded == null) throw new InvalidKeyIdException("Missing Kyber prekey " + kyberPreKeyId);
            try {
                return new KyberPreKeyRecord(Base64.getDecoder().decode(encoded));
            } catch (InvalidMessageException invalid) {
                throw new InvalidKeyIdException("Corrupt Kyber prekey " + kyberPreKeyId);
            }
        }
    }

    @Override public List<KyberPreKeyRecord> loadKyberPreKeys() {
        synchronized (lock) {
            List<KyberPreKeyRecord> out = new ArrayList<>();
            for (String encoded : kyberPreKeys.values()) {
                try {
                    out.add(new KyberPreKeyRecord(Base64.getDecoder().decode(encoded)));
                } catch (InvalidMessageException ignored) {
                }
            }
            return out;
        }
    }

    @Override public void storeKyberPreKey(int kyberPreKeyId, KyberPreKeyRecord record) {
        synchronized (lock) {
            kyberPreKeys.put(kyberPreKeyId, Base64.getEncoder().encodeToString(record.serialize()));
            persistLocked();
        }
    }

    @Override public boolean containsKyberPreKey(int kyberPreKeyId) {
        synchronized (lock) {
            return kyberPreKeys.containsKey(kyberPreKeyId);
        }
    }

    @Override public void markKyberPreKeyUsed(int kyberPreKeyId, int signedPreKeyId, ECPublicKey baseKey)
        throws ReusedBaseKeyException {
        synchronized (lock) {
            String usageKey = kyberPreKeyId + ":" + signedPreKeyId + ":" + Base64.getEncoder().encodeToString(baseKey.serialize());
            if (kyberUsedBaseKeys.containsKey(usageKey)) {
                throw new ReusedBaseKeyException("Kyber prekey base key already used");
            }
            kyberUsedBaseKeys.put(usageKey, "1");
            persistLocked();
        }
    }

    @Override public void storeSenderKey(SignalProtocolAddress sender, UUID distributionId, SenderKeyRecord record) {
        synchronized (lock) {
            String key = addressKey(sender) + "::" + distributionId;
            senderKeys.put(key, Base64.getEncoder().encodeToString(record.serialize()));
            persistLocked();
        }
    }

    @Override public SenderKeyRecord loadSenderKey(SignalProtocolAddress sender, UUID distributionId) {
        synchronized (lock) {
            String encoded = senderKeys.get(addressKey(sender) + "::" + distributionId);
            if (encoded == null) return null;
            try {
                return new SenderKeyRecord(Base64.getDecoder().decode(encoded));
            } catch (InvalidMessageException invalid) {
                return null;
            }
        }
    }

    private static String addressKey(SignalProtocolAddress address) {
        return address.getName() + "." + address.getDeviceId();
    }

    private void loadFromDiskQuietly() {
        synchronized (lock) {
            if (!Files.isRegularFile(storeFile)) return;
            try {
                byte[] encrypted = Files.readAllBytes(storeFile);
                if (encrypted.length == 0) return;
                byte[] plaintext = cipherEngine.decrypt(encrypted);
                JSONObject root = new JSONObject(new String(plaintext, StandardCharsets.UTF_8));
                readAccount(root.optJSONObject("account"));
                readStringMap(root.optJSONObject("remoteIdentities"), remoteIdentities);
                readStringMap(root.optJSONObject("sessions"), sessions);
                readIntMap(root.optJSONObject("preKeys"), preKeys);
                readIntMap(root.optJSONObject("signedPreKeys"), signedPreKeys);
                readIntMap(root.optJSONObject("kyberPreKeys"), kyberPreKeys);
                readStringMap(root.optJSONObject("kyberUsedBaseKeys"), kyberUsedBaseKeys);
                readStringMap(root.optJSONObject("senderKeys"), senderKeys);
                readChats(root.optJSONArray("chats"));
                readMessages(root.optJSONObject("messagesByChat"));
            } catch (Exception ignored) {
            }
        }
    }

    private void persistLocked() {
        try {
            JSONObject root = new JSONObject();
            if (account != null) {
                root.put("account", writeAccount(account));
            }
            root.put("remoteIdentities", new JSONObject(remoteIdentities));
            root.put("sessions", new JSONObject(sessions));
            root.put("preKeys", writeIntMap(preKeys));
            root.put("signedPreKeys", writeIntMap(signedPreKeys));
            root.put("kyberPreKeys", writeIntMap(kyberPreKeys));
            root.put("kyberUsedBaseKeys", new JSONObject(kyberUsedBaseKeys));
            root.put("senderKeys", new JSONObject(senderKeys));
            JSONArray chatsArr = new JSONArray();
            for (ChatRecord chat : chats.values()) {
                chatsArr.put(chat.toJson());
            }
            root.put("chats", chatsArr);
            JSONObject msgRoot = new JSONObject();
            for (Map.Entry<String, List<MessageRecord>> entry : messagesByChat.entrySet()) {
                JSONArray arr = new JSONArray();
                for (MessageRecord msg : entry.getValue()) {
                    arr.put(msg.toStorageJson());
                }
                msgRoot.put(entry.getKey(), arr);
            }
            root.put("messagesByChat", msgRoot);
            CipherEngine activeCipher = ensureCipherLocked();
            byte[] encrypted = activeCipher.encrypt(root.toString().getBytes(StandardCharsets.UTF_8));
            writePrivateBytes(storeFile, encrypted);
        } catch (JSONException | GeneralSecurityException | IOException failed) {
            throw new IllegalStateException("Failed to persist encrypted Signal store", failed);
        }
    }

    private CipherEngine ensureCipherLocked() {
        if (cipherEngine != null) return cipherEngine;
        if (fallbackKeyFile != null) {
            cipherEngine = createFileBackedAesKey(fallbackKeyFile);
            return cipherEngine;
        }
        throw new IllegalStateException("Signal store cipher is not available");
    }

    private void readAccount(JSONObject obj) {
        if (obj == null) return;
        account = new AccountState(
            optNullableString(obj, "aci"),
            optNullableString(obj, "pni"),
            optNullableString(obj, "number"),
            obj.optInt("deviceId", 0),
            optNullableString(obj, "deviceName"),
            optNullableString(obj, "password"),
            optNullableString(obj, "profileKeyBase64"),
            obj.optInt("aciRegistrationId", 0),
            obj.optInt("pniRegistrationId", 0),
            optNullableString(obj, "aciIdentityKeyPairBase64"),
            optNullableString(obj, "pniIdentityKeyPairBase64"),
            obj.optLong("lastSyncAt", 0L)
        );
    }

    private static JSONObject writeAccount(AccountState state) throws JSONException {
        return new JSONObject()
            .put("aci", state.aci() == null ? JSONObject.NULL : state.aci())
            .put("pni", state.pni() == null ? JSONObject.NULL : state.pni())
            .put("number", state.number() == null ? JSONObject.NULL : state.number())
            .put("deviceId", state.deviceId())
            .put("deviceName", state.deviceName() == null ? JSONObject.NULL : state.deviceName())
            .put("password", state.password() == null ? JSONObject.NULL : state.password())
            .put("profileKeyBase64", state.profileKeyBase64() == null ? JSONObject.NULL : state.profileKeyBase64())
            .put("aciRegistrationId", state.aciRegistrationId())
            .put("pniRegistrationId", state.pniRegistrationId())
            .put("aciIdentityKeyPairBase64", state.aciIdentityKeyPairBase64() == null ? JSONObject.NULL : state.aciIdentityKeyPairBase64())
            .put("pniIdentityKeyPairBase64", state.pniIdentityKeyPairBase64() == null ? JSONObject.NULL : state.pniIdentityKeyPairBase64())
            .put("lastSyncAt", state.lastSyncAt());
    }

    private static void readStringMap(JSONObject obj, Map<String, String> target) {
        if (obj == null) return;
        for (Iterator<String> keys = obj.keys(); keys.hasNext(); ) {
            String key = keys.next();
            String val = obj.optString(key, null);
            if (val != null) target.put(key, val);
        }
    }

    private static void readIntMap(JSONObject obj, Map<Integer, String> target) {
        if (obj == null) return;
        for (Iterator<String> keys = obj.keys(); keys.hasNext(); ) {
            String key = keys.next();
            String val = obj.optString(key, null);
            if (val == null) continue;
            try {
                target.put(Integer.parseInt(key), val);
            } catch (NumberFormatException ignored) {
            }
        }
    }

    private static JSONObject writeIntMap(Map<Integer, String> source) throws JSONException {
        JSONObject obj = new JSONObject();
        for (Map.Entry<Integer, String> entry : source.entrySet()) {
            obj.put(String.valueOf(entry.getKey()), entry.getValue());
        }
        return obj;
    }

    private void readChats(JSONArray arr) {
        if (arr == null) return;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject obj = arr.optJSONObject(i);
            if (obj == null) continue;
            String id = obj.optString("id", "");
            if (id.isEmpty()) continue;
            chats.put(
                id,
                new ChatRecord(
                    id,
                    obj.optString("type", "direct"),
                    obj.optString("title", id),
                    optNullableString(obj, "number"),
                    optNullableString(obj, "aci"),
                    optNullableString(obj, "lastMessage"),
                    obj.optLong("lastMessageAt", 0L),
                    obj.optInt("unreadCount", 0)
                )
            );
        }
    }

    private void readMessages(JSONObject obj) {
        if (obj == null) return;
        for (Iterator<String> keys = obj.keys(); keys.hasNext(); ) {
            String chatId = keys.next();
            JSONArray arr = obj.optJSONArray(chatId);
            if (arr == null) continue;
            List<MessageRecord> list = new ArrayList<>(arr.length());
            for (int i = 0; i < arr.length(); i++) {
                JSONObject item = arr.optJSONObject(i);
                if (item == null) continue;
                List<AttachmentRecord> attachments = new ArrayList<>();
                JSONArray attArr = item.optJSONArray("attachments");
                if (attArr != null) {
                    for (int j = 0; j < attArr.length(); j++) {
                        AttachmentRecord parsedAtt = AttachmentRecord.fromStorageJson(attArr.optJSONObject(j));
                        if (parsedAtt != null) {
                            attachments.add(parsedAtt);
                            attachmentsById.put(parsedAtt.id(), parsedAtt);
                        }
                    }
                }
                list.add(
                    new MessageRecord(
                        item.optString("id", ""),
                        item.optString("chatId", chatId),
                        item.optString("senderId", ""),
                        item.optString("senderName", ""),
                        item.optString("direction", "inbound"),
                        item.optString("text", ""),
                        item.optLong("timestamp", 0L),
                        item.optBoolean("read", false),
                        attachments
                    )
                );
            }
            messagesByChat.put(chatId, list);
        }
    }

    private static String optNullableString(JSONObject obj, String key) {
        if (obj == null || obj.isNull(key)) return null;
        String value = obj.optString(key, "");
        return value.isEmpty() ? null : value;
    }

    private static void ensurePrivateDir(Path dir) throws IOException {
        if (dir == null) return;
        Files.createDirectories(dir);
        try {
            Files.setPosixFilePermissions(dir, DIR_PRIVATE);
        } catch (UnsupportedOperationException | IOException ignored) {
        }
    }

    private static void writePrivateBytes(Path target, byte[] bytes) throws IOException {
        Path parent = target.getParent();
        ensurePrivateDir(parent);
        Path tmp = parent.resolve(target.getFileName().toString() + ".tmp." + UUID.randomUUID());
        Files.write(tmp, bytes);
        try {
            Files.setPosixFilePermissions(tmp, FILE_PRIVATE);
        } catch (UnsupportedOperationException | IOException ignored) {
        }
        Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    private static final class AesGcmCipherEngine implements CipherEngine {
        private final SecretKey key;
        private final SecureRandom random;
        private final boolean providerGeneratesIv;

        AesGcmCipherEngine(SecretKey key, SecureRandom random, boolean providerGeneratesIv) {
            this.key = key;
            this.random = random;
            this.providerGeneratesIv = providerGeneratesIv;
        }

        @Override public byte[] encrypt(byte[] plaintext) throws GeneralSecurityException {
            Cipher cipher = Cipher.getInstance(CIPHER_TRANSFORMATION);
            byte[] iv;
            if (providerGeneratesIv) {
                cipher.init(Cipher.ENCRYPT_MODE, key);
                iv = cipher.getIV();
                if (iv == null || iv.length != GCM_IV_BYTES) {
                    throw new GeneralSecurityException("Cipher provider returned invalid GCM IV length");
                }
            } else {
                iv = new byte[GCM_IV_BYTES];
                random.nextBytes(iv);
                cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_BITS, iv));
            }
            byte[] encrypted = cipher.doFinal(plaintext);
            byte[] out = new byte[GCM_IV_BYTES + encrypted.length];
            System.arraycopy(iv, 0, out, 0, GCM_IV_BYTES);
            System.arraycopy(encrypted, 0, out, GCM_IV_BYTES, encrypted.length);
            return out;
        }

        @Override public byte[] decrypt(byte[] ciphertext) throws GeneralSecurityException {
            if (ciphertext == null || ciphertext.length <= GCM_IV_BYTES + 16) {
                throw new GeneralSecurityException("Encrypted store payload too short");
            }
            byte[] iv = new byte[GCM_IV_BYTES];
            System.arraycopy(ciphertext, 0, iv, 0, GCM_IV_BYTES);
            Cipher cipher = Cipher.getInstance(CIPHER_TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_BITS, iv));
            return cipher.doFinal(ciphertext, GCM_IV_BYTES, ciphertext.length - GCM_IV_BYTES);
        }
    }
}
