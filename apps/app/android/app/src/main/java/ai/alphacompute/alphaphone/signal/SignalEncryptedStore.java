package ai.alphacompute.alphaphone.signal;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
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
    static final int GROUP_MASTER_KEY_BYTES = 32;
    private static final String KEYSTORE_PROVIDER = "AndroidKeyStore";
    private static final String KEY_ALIAS_PREFIX = "alpha_signal_store_v2_";
    private static final String CIPHER_TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int GCM_IV_BYTES = 12;
    private static final int GCM_TAG_BITS = 128;
    private static final int MAX_MESSAGES_PER_CHAT = 500;
    private static final int MAX_KYBER_USED_BASE_KEYS = 512;
    private static final int MAX_LIVE_EVENTS = 500;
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
        long lastSyncAt,
        String storageKeyBase64,
        long storageManifestVersion
    ) {
        public AccountState(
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
            this(
                aci, pni, number, deviceId, deviceName, password, profileKeyBase64,
                aciRegistrationId, pniRegistrationId, aciIdentityKeyPairBase64,
                pniIdentityKeyPairBase64, lastSyncAt, null, 0L
            );
        }

        public boolean isLinked() {
            return aci != null && !aci.isBlank()
                && password != null && !password.isBlank()
                && deviceId > 0
                && aciIdentityKeyPairBase64 != null && !aciIdentityKeyPairBase64.isBlank();
        }
    }

    private enum NameSource { PROFILE, CONTACT_SYNC, SYSTEM, NICKNAME }

    private record DirectoryName(String text, NameSource source) {
        private static final DirectoryName EMPTY = new DirectoryName(null, NameSource.PROFILE);

        static DirectoryName from(ContactDirectoryEntry entry) {
            return entry == null ? EMPTY : entry.name();
        }

        static DirectoryName read(JSONObject obj) {
            String text = sanitizeDisplayName(optNullableString(obj, "displayName"));
            if (text == null) return EMPTY;
            NameSource source = switch (obj.optString("nameSource", "")) {
                case "PROFILE" -> NameSource.PROFILE;
                case "CONTACT_SYNC" -> NameSource.CONTACT_SYNC;
                case "NICKNAME" -> NameSource.NICKNAME;
                default -> NameSource.SYSTEM;
            };
            return new DirectoryName(text, source);
        }

        DirectoryName withContact(String name) {
            return name == null || source == NameSource.NICKNAME ? this : new DirectoryName(name, NameSource.CONTACT_SYNC);
        }

        DirectoryName withStorage(SignalStorageService.StorageContact contact) {
            String candidate = contact.bestDisplayName();
            // The owner can delete a nickname even when the peer has no other name.
            if (candidate == null && source == NameSource.NICKNAME) return EMPTY;
            String name = sanitizeDisplayName(candidate);
            if (name == null) return this;
            if (contact.nickname() != null) return new DirectoryName(name, NameSource.NICKNAME);
            if (contact.systemName() != null) return new DirectoryName(name, NameSource.SYSTEM);
            return source == NameSource.CONTACT_SYNC ? this : new DirectoryName(name, NameSource.PROFILE);
        }

        DirectoryName withProfile(String name) {
            return name == null || source != NameSource.PROFILE ? this : new DirectoryName(name, NameSource.PROFILE);
        }
    }

    /** Encrypted contact directory cache entry (keyed by normalized lowercase bare ACI). */
    record ContactDirectoryEntry(
        String aci,
        String number,
        DirectoryName name,
        String profileKeyBase64,
        SignalThumbnail thumbnail,
        String thumbnailSource,
        long profileFetchedAt
    ) {
        String displayName() { return name.text(); }
    }

    /** The primary phone's choices for a chat when the Storage Service was last merged, apart from this phone's own. */
    private record StorageFlags(boolean blocked, boolean archived) {
        private static final StorageFlags NONE = new StorageFlags(false, false);
    }

    /** Candidate peer whose Signal profile/avatar should be fetched via {@code AuthProfilesService}. */
    record ProfileRefreshCandidate(
        String aci,
        byte[] profileKey,
        long lastFetchedAt
    ) {}

    /** Persisted Signal conversation summary and settings. */
    public record ChatRecord(
        String id,
        String type,
        String title,
        String number,
        String aci,
        String lastMessage,
        long lastMessageAt,
        int unreadCount,
        boolean pinned,
        boolean muted,
        boolean archived,
        boolean blocked,
        int disappearingSeconds,
        String safetyState,
        List<String> memberIds,
        List<String> adminIds,
        boolean adminOnly,
        String description,
        int inboxPosition,
        boolean hasInboxPosition
    ) {
        public ChatRecord {
            if ("group".equals(type) && (title == null || title.isBlank() || title.equals(id) ||
                (id != null && id.startsWith("group:") && title.equals(id.substring(6))))) title = "Signal Group";
            safetyState = safetyWireState(safetyState).toLowerCase(Locale.ROOT);
            memberIds = memberIds == null ? List.of() : List.copyOf(memberIds);
            adminIds = adminIds == null ? List.of() : List.copyOf(adminIds);
            hasInboxPosition = inboxPosition > 0 || (inboxPosition == 0 && hasInboxPosition && "direct".equals(type));
            inboxPosition = Math.max(0, inboxPosition);
        }

        public ChatRecord(
            String id, String type, String title, String number, String aci, String lastMessage,
            long lastMessageAt, int unreadCount, boolean pinned, boolean muted, boolean archived, boolean blocked,
            int disappearingSeconds, String safetyState, List<String> memberIds, List<String> adminIds,
            boolean adminOnly, String description, int inboxPosition
        ) {
            this(id, type, title, number, aci, lastMessage, lastMessageAt, unreadCount, pinned, muted, archived,
                blocked, disappearingSeconds, safetyState, memberIds, adminIds, adminOnly, description, inboxPosition,
                inboxPosition > 0);
        }

        public ChatRecord(
            String id,
            String type,
            String title,
            String number,
            String aci,
            String lastMessage,
            long lastMessageAt,
            int unreadCount,
            boolean pinned,
            boolean muted,
            boolean archived,
            boolean blocked,
            int disappearingSeconds,
            String safetyState,
            List<String> memberIds,
            List<String> adminIds,
            boolean adminOnly,
            String description
        ) {
            this(
                id, type, title, number, aci, lastMessage, lastMessageAt, unreadCount,
                pinned, muted, archived, blocked, disappearingSeconds, safetyState,
                memberIds, adminIds, adminOnly, description, 0
            );
        }

        public ChatRecord(
            String id,
            String type,
            String title,
            String number,
            String aci,
            String lastMessage,
            long lastMessageAt,
            int unreadCount
        ) {
            this(
                id, type, title, number, aci, lastMessage, lastMessageAt, unreadCount,
                false, false, false, false, 0, "unverified", List.of(), List.of(), false, null, 0
            );
        }

        public JSONObject toJson() throws JSONException {
            JSONArray membersArr = new JSONArray();
            for (String member : memberIds) membersArr.put(member);
            JSONArray adminsArr = new JSONArray();
            for (String admin : adminIds) adminsArr.put(admin);
            return new JSONObject()
                .put("id", id)
                .put("type", type)
                .put("title", title)
                .put("number", number == null ? JSONObject.NULL : number)
                .put("aci", aci == null ? JSONObject.NULL : aci)
                .put("lastMessage", lastMessage == null ? JSONObject.NULL : lastMessage)
                .put("lastMessageAt", lastMessageAt > 0L ? lastMessageAt : JSONObject.NULL)
                .put("unreadCount", unreadCount)
                .put("pinned", pinned)
                .put("muted", muted)
                .put("archived", archived)
                .put("blocked", blocked)
                .put("disappearingSeconds", Math.max(0, disappearingSeconds))
                .put("safetyState", safetyWireState(safetyState))
                .put("memberCount", memberIds.size())
                .put("members", membersArr)
                .put("admins", adminsArr)
                .put("adminOnly", adminOnly)
                .put("description", description == null ? JSONObject.NULL : description)
                .put("inboxPosition", Math.max(0, inboxPosition));
        }
    }

    /** Persisted local Signal profile preferences. */
    public record ProfileState(
        String displayName,
        String about,
        String aboutEmoji,
        String username
    ) {
        public JSONObject toJson() throws JSONException {
            return new JSONObject()
                .put("displayName", displayName == null ? JSONObject.NULL : displayName)
                .put("about", about == null ? JSONObject.NULL : about)
                .put("aboutEmoji", aboutEmoji == null ? JSONObject.NULL : aboutEmoji)
                .put("username", username == null ? JSONObject.NULL : username);
        }
    }

    /** Persisted Signal privacy preferences. */
    public record PrivacyState(
        boolean readReceipts,
        boolean typingIndicators,
        boolean linkPreviews,
        boolean sealedSender,
        int defaultDisappearingSeconds,
        String phoneNumberSharing
    ) {
        public static PrivacyState defaults() {
            return new PrivacyState(true, true, false, true, 0, "contacts");
        }

        public JSONObject toJson() throws JSONException {
            return new JSONObject()
                .put("readReceipts", readReceipts)
                .put("typingIndicators", typingIndicators)
                .put("linkPreviews", linkPreviews)
                .put("sealedSender", sealedSender)
                .put("defaultDisappearingSeconds", Math.max(0, defaultDisappearingSeconds))
                .put("phoneNumberSharing", phoneNumberSharing == null || phoneNumberSharing.isBlank() ? "contacts" : phoneNumberSharing);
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
        long uploadTimestamp,
        boolean voiceNote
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
                .put("voiceNote", voiceNote)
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
                .put("voiceNote", voiceNote)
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
                obj.optLong("uploadTimestamp", 0L),
                Boolean.TRUE.equals(obj.opt("voiceNote"))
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
        List<AttachmentRecord> attachments,
        long replyToTimestamp,
        String quoteText,
        String quoteAuthor,
        long editedAt,
        int editCount,
        boolean deletedForEveryone,
        boolean deletedForMe,
        String receiptStatus,
        Map<String, String> reactions,
        int expiresInSeconds
    ) {
        public MessageRecord {
            attachments = attachments == null ? List.of() : List.copyOf(attachments);
            reactions = reactions == null ? Map.of() : Map.copyOf(reactions);
            receiptStatus = (receiptStatus == null || receiptStatus.isBlank())
                ? ("outbound".equals(direction) ? "sent" : "received")
                : receiptStatus;
        }

        /** The time Signal clients name this message by: its last edit, or its sending when it was never edited. */
        long latestRevision() {
            return editedAt > 0L ? editedAt : timestamp;
        }

        public MessageRecord(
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
            this(
                id, chatId, senderId, senderName, direction, text, timestamp, read, attachments,
                0L, null, null, 0L, 0, false, false,
                null,
                Map.of(),
                0
            );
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
            // The plugin sends numeric IDs back as Signal target timestamps. Preserve the
            // opaque server GUID separately for deduplication and existing readers.
            String resolvedSenderName = senderName;
            if (ownerStore != null && "inbound".equals(direction)
                && isRawIdentifierTitle(resolvedSenderName, chatId, null, null, senderId, null, senderId)) {
                String lookedUp = ownerStore.resolveContactDisplayName(senderId);
                if (lookedUp != null) resolvedSenderName = lookedUp;
            }
            String resolvedQuoteAuthor = quoteAuthor;
            if (ownerStore != null && resolvedQuoteAuthor != null && !resolvedQuoteAuthor.isBlank()
                && isRawIdentifierTitle(resolvedQuoteAuthor, null, null, null, resolvedQuoteAuthor, null, null)) {
                String lookedUpQuoteAuthor = ownerStore.resolveAuthorLabel(resolvedQuoteAuthor);
                if (lookedUpQuoteAuthor != null) resolvedQuoteAuthor = lookedUpQuoteAuthor;
            }
            JSONObject obj = new JSONObject()
                .put("id", timestamp)
                .put("messageId", id)
                .put("chatId", chatId)
                .put("senderId", senderId)
                .put("senderName", resolvedSenderName)
                .put("direction", direction)
                .put("text", text)
                .put("timestamp", timestamp)
                .put("read", read)
                .put("receiptStatus", receiptStatus)
                .put("editedAt", editedAt > 0L ? editedAt : JSONObject.NULL)
                .put("editCount", editCount)
                .put("deletedForEveryone", deletedForEveryone)
                .put("deletedForMe", deletedForMe)
                .put("expiresInSeconds", Math.max(0, expiresInSeconds));
            if (replyToTimestamp > 0L) {
                obj.put("replyTo", replyToTimestamp);
                obj.put("quote", new JSONObject()
                    .put("id", replyToTimestamp)
                    .put("author", resolvedQuoteAuthor == null ? JSONObject.NULL : resolvedQuoteAuthor)
                    .put("text", quoteText == null ? "" : quoteText));
            }
            if (!reactions.isEmpty()) {
                AccountState owner = ownerStore == null ? null : ownerStore.account();
                String ownerAci = owner == null ? null : contactAci(owner.aci());
                Map<String, JSONObject> byEmoji = new LinkedHashMap<>();
                for (Map.Entry<String, String> entry : reactions.entrySet()) {
                    JSONObject shown = byEmoji.get(entry.getValue());
                    if (shown == null) {
                        shown = new JSONObject().put("emoji", entry.getValue()).put("count", 0).put("chosen", false);
                        byEmoji.put(entry.getValue(), shown);
                    }
                    shown.put("count", shown.getInt("count") + 1);
                    if (ownerAci != null && ownerAci.equals(contactAci(entry.getKey()))) shown.put("chosen", true);
                }
                obj.put("reactions", new JSONArray(byEmoji.values()));
            }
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
                .put("read", read)
                .put("replyToTimestamp", replyToTimestamp)
                .put("quoteText", quoteText == null ? JSONObject.NULL : quoteText)
                .put("quoteAuthor", quoteAuthor == null ? JSONObject.NULL : quoteAuthor)
                .put("editedAt", editedAt)
                .put("editCount", editCount)
                .put("deletedForEveryone", deletedForEveryone)
                .put("deletedForMe", deletedForMe)
                .put("receiptStatus", receiptStatus)
                .put("reactions", new JSONObject(reactions))
                .put("expiresInSeconds", Math.max(0, expiresInSeconds));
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
    private final Object lock = new Object();
    private final String keyAlias;
    private CipherEngine cipherEngine;
    private boolean retired;
    private String storeLockError;

    private AccountState account;
    private ProfileState profile = new ProfileState(null, null, null, null);
    private PrivacyState privacy = PrivacyState.defaults();
    private int nextPreKeyId = 1;
    private long nextEventSeq = 1L;
    private final Map<String, String> remoteIdentities = new LinkedHashMap<>();
    private final Map<String, String> identityTrustStates = new LinkedHashMap<>();
    private final Map<String, String> sessions = new LinkedHashMap<>();
    private final Map<Integer, String> preKeys = new LinkedHashMap<>();
    private final Map<Integer, String> signedPreKeys = new LinkedHashMap<>();
    private final Map<Integer, String> kyberPreKeys = new LinkedHashMap<>();
    private final Set<Integer> lastResortKyberPreKeyIds = new LinkedHashSet<>();
    private final Map<String, String> kyberUsedBaseKeys = new LinkedHashMap<>();
    private final Map<String, String> senderKeys = new LinkedHashMap<>();
    private final Map<String, ChatRecord> chats = new LinkedHashMap<>();
    private final Map<String, SignalThumbnail> thumbnails = new LinkedHashMap<>();
    private final Map<String, String> thumbnailSources = new LinkedHashMap<>();
    private final Map<String, StorageFlags> storageFlags = new LinkedHashMap<>();
    private final Map<String, ContactDirectoryEntry> contactDirectory = new LinkedHashMap<>();
    private static final int MAX_THUMBNAILS = 256;
    private static final int MAX_CONTACT_DIRECTORY = 1000;
    private static final int MAX_DIRECTORY_THUMBNAILS = 256;
    private static final int NATIVE_THUMBNAIL_BUDGET_BYTES = 192 * 1024;
    private static final String THUMBNAIL_SOURCE_SYNC = "sync";
    private static final String THUMBNAIL_SOURCE_PROFILE = "profile";
    private final Map<String, List<MessageRecord>> messagesByChat = new LinkedHashMap<>();
    private final Map<String, AttachmentRecord> attachmentsById = new LinkedHashMap<>();
    private final List<JSONObject> liveEvents = new ArrayList<>();

    /** An unscoped store cannot prove its owner. Leave it untouched and require a new link. */
    static Path storePath(Context context, String scope) {
        if (scope == null || !scope.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("Missing Signal owner");
        }
        return context.getNoBackupFilesDir().toPath().resolve("signal").resolve(scope).resolve("store.enc");
    }

    static SignalEncryptedStore open(Context context, String scope) {
        Path file = storePath(context, scope);
        String alias = KEY_ALIAS_PREFIX + scope;
        return new SignalEncryptedStore(file, keystoreCipher(alias, Files.notExists(file)), alias);
    }

    /** True when an existing {@code store.enc} failed to decrypt at startup; writes fail closed to prevent data loss. */
    public boolean isStoreLocked() {
        return storeLockError != null;
    }

    /** Diagnostic reason when {@link #isStoreLocked()} is true, or null otherwise. */
    public String storeLockError() {
        return storeLockError;
    }

    /** Allocates and persists the next monotonically increasing prekey ID (1..0x00ffffff). */
    public int allocatePreKeyId() {
        synchronized (lock) {
            requireCurrent();
            int allocated = nextPreKeyId > 0x00ff_ffff ? 1 : nextPreKeyId;
            while (preKeys.containsKey(allocated) || signedPreKeys.containsKey(allocated) || kyberPreKeys.containsKey(allocated)) {
                if (++allocated > 0x00ff_ffff) throw new IllegalStateException("Signal prekey IDs exhausted");
            }
            nextPreKeyId = allocated + 1;
            persistLocked();
            return allocated;
        }
    }

    /** Returns count of locally stored one-time EC prekeys. */
    public int oneTimePreKeyCount() {
        synchronized (lock) {
            return preKeys.size();
        }
    }

    /** Stores a last-resort ML-KEM-1024 Kyber prekey (retained across uses, unlike one-time Kyber prekeys). */
    public void storeLastResortKyberPreKey(int kyberPreKeyId, KyberPreKeyRecord record) {
        synchronized (lock) {
            kyberPreKeys.put(kyberPreKeyId, Base64.getEncoder().encodeToString(record.serialize()));
            lastResortKyberPreKeyIds.add(kyberPreKeyId);
            persistLocked();
        }
    }

    /** Returns a {@link SignalProtocolStore} view bound to the PNI identity key pair for PNI-addressed PreKey decryption. */
    public SignalProtocolStore pniProtocolStore() {
        return new PniProtocolStoreView(this);
    }

    /** Opens an encrypted Signal store at {@code storeFile} using {@code cipherEngine}. */
    public SignalEncryptedStore(Path storeFile, CipherEngine cipherEngine) {
        this(storeFile, cipherEngine, null);
    }

    private SignalEncryptedStore(Path storeFile, CipherEngine cipherEngine, String keyAlias) {
        this.keyAlias = keyAlias;
        this.storeFile = Objects.requireNonNull(storeFile, "storeFile");
        this.cipherEngine = Objects.requireNonNull(cipherEngine, "cipherEngine");
        loadFromDisk();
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

    private static CipherEngine keystoreCipher(String alias, boolean createIfMissing) {
        try {
            KeyStore ks = KeyStore.getInstance(KEYSTORE_PROVIDER);
            ks.load(null);
            SecretKey key = (SecretKey) ks.getKey(alias, null);
            if (key == null) {
                if (!createIfMissing) throw new IllegalStateException("Missing Signal owner key");
                KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER);
                KeyGenParameterSpec spec = new KeyGenParameterSpec.Builder(
                    alias,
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
            throw new IllegalStateException("Signal owner key unavailable", keystoreUnavailable);
        }
    }

    // Wiping a link destroys only its owner key. A new link may start on the same bridge.
    private CipherEngine cipherLocked() {
        if (cipherEngine == null) cipherEngine = keystoreCipher(keyAlias, true);
        return cipherEngine;
    }

    /** Returns the persisted Signal account state, or null when unlinked. */
    public AccountState account() {
        synchronized (lock) {
            requireCurrent();
            return account;
        }
    }

    /** Persists linked Signal account credentials and identity keys atomically to encrypted disk. */
    public void saveAccount(AccountState next) {
        synchronized (lock) {
            requireCurrent();
            AccountState prior = account;
            var previousImages = new LinkedHashMap<>(thumbnails);
            var previousSources = new LinkedHashMap<>(thumbnailSources);
            var previousDirectory = new LinkedHashMap<>(contactDirectory);
            if (!matchesLinkedDevice(next)) {
                thumbnails.clear();
                thumbnailSources.clear();
                contactDirectory.clear();
            }
            account = next;
            try {
                persistLocked();
            } catch (RuntimeException failed) {
                thumbnails.putAll(previousImages);
                thumbnailSources.putAll(previousSources);
                contactDirectory.putAll(previousDirectory);
                account = prior;
                throw failed;
            }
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
                epochMs,
                account.storageKeyBase64(),
                account.storageManifestVersion()
            );
            persistLocked();
        }
    }

    /** Persists derived Storage Service key and/or manifest version on the current linked account. */
    boolean updateAccountStorageState(AccountState expected, String storageKeyBase64, Long manifestVersion) {
        synchronized (lock) {
            if (!matchesLinkedDevice(expected)) return false;
            String nextKey = (storageKeyBase64 != null && !storageKeyBase64.isBlank())
                ? storageKeyBase64.trim()
                : account.storageKeyBase64();
            long nextVer = (manifestVersion != null && manifestVersion > account.storageManifestVersion())
                ? manifestVersion
                : account.storageManifestVersion();
            if (Objects.equals(nextKey, account.storageKeyBase64()) && nextVer == account.storageManifestVersion()) {
                return false;
            }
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
                account.lastSyncAt(),
                nextKey,
                nextVer
            );
            persistLocked();
            return true;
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
        return recordMessage(
            chatId, chatType, chatTitle, chatNumber, chatAci, messageId, senderId, senderName,
            direction, text, timestamp, read, attachments, 0L, null, null, 0
        );
    }

    /** Records an inbound or outbound message with optional attachments, quote metadata, and disappearing timer. */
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
        List<AttachmentRecord> attachments,
        long replyToTimestamp,
        String quoteText,
        String quoteAuthor,
        int expiresInSeconds
    ) {
        synchronized (lock) {
            String resolvedChatId = chatId.trim();
            String aci = contactAci(chatAci);
            if ("direct".equals(chatType) && aci != null && aci.equals(contactAci(resolvedChatId))) {
                resolvedChatId = directThread(resolvedChatId, chatNumber);
            }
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
            String initialReceipt = "outbound".equals(direction) ? "sent" : "received";
            String resolvedSenderName = (senderName == null || senderName.isBlank()) ? resolvedChatId : senderName;
            if ("inbound".equals(direction)
                && isRawIdentifierTitle(resolvedSenderName, resolvedChatId, null, null, senderId, chatNumber, senderId)) {
                String knownSender = resolveContactDisplayNameLocked(senderId);
                if (knownSender != null) resolvedSenderName = knownSender;
            }
            MessageRecord record = new MessageRecord(
                resolvedMsgId,
                resolvedChatId,
                senderId == null ? "" : senderId,
                resolvedSenderName,
                direction,
                text == null ? "" : text,
                resolvedTs,
                read,
                safeAttachments,
                Math.max(0L, replyToTimestamp),
                quoteText,
                quoteAuthor,
                0L,
                0,
                false,
                false,
                initialReceipt,
                Map.of(),
                Math.max(0, expiresInSeconds)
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
            String finalType = (chatType != null && !chatType.isBlank())
                ? chatType
                : (prior != null ? prior.type() : (resolvedChatId.startsWith("group:") ? "group" : "direct"));
            boolean priorHasDisplayName = prior != null
                && prior.title() != null
                && !prior.title().isBlank()
                && !isRawIdentifierTitle(
                    prior.title(),
                    resolvedChatId,
                    prior.aci(),
                    prior.number(),
                    chatAci,
                    chatNumber,
                    senderId
                );
            boolean incomingIsRawId = chatTitle == null
                || chatTitle.isBlank()
                || isRawIdentifierTitle(
                    chatTitle,
                    resolvedChatId,
                    prior != null ? prior.aci() : null,
                    prior != null ? prior.number() : null,
                    chatAci,
                    chatNumber,
                    senderId
                );
            String finalNumber = "group".equals(finalType)
                ? null
                : ((chatNumber != null && !chatNumber.isBlank()) ? chatNumber : (prior != null ? prior.number() : null));
            String finalAci = "group".equals(finalType)
                ? null
                : ((chatAci != null && !chatAci.isBlank()) ? chatAci : (prior != null ? prior.aci() : null));
            String normalizedFinalAci = "group".equals(finalType) ? null : contactAci(finalAci != null ? finalAci : resolvedChatId);
            if ("direct".equals(finalType) && finalNumber == null && normalizedFinalAci != null) {
                ContactDirectoryEntry dirEntry = contactDirectory.get(normalizedFinalAci);
                if (dirEntry != null && dirEntry.number() != null) {
                    finalNumber = dirEntry.number();
                }
            }
            String cleanSelfAci = account != null ? contactAci(account.aci()) : null;
            boolean isSelfDirect = "direct".equals(finalType) && cleanSelfAci != null
                && normalizedFinalAci != null && cleanSelfAci.equals(normalizedFinalAci);
            String finalTitle;
            if (priorHasDisplayName && incomingIsRawId) {
                finalTitle = prior.title();
            } else if (!incomingIsRawId && chatTitle != null && !chatTitle.isBlank()) {
                finalTitle = chatTitle;
            } else if (isSelfDirect) {
                finalTitle = "Note to Self";
            } else if ("direct".equals(finalType) && normalizedFinalAci != null
                && resolveContactDisplayNameLocked(normalizedFinalAci) != null) {
                finalTitle = resolveContactDisplayNameLocked(normalizedFinalAci);
            } else if (chatTitle != null && !chatTitle.isBlank()) {
                finalTitle = chatTitle;
            } else if (prior != null && prior.title() != null && !prior.title().isBlank()) {
                finalTitle = prior.title();
            } else {
                finalTitle = resolvedChatId;
            }
            if ("direct".equals(finalType) && normalizedFinalAci != null && !thumbnails.containsKey(resolvedChatId)) {
                ContactDirectoryEntry dirEntry = contactDirectory.get(normalizedFinalAci);
                if (dirEntry != null && dirEntry.thumbnail() != null && thumbnails.size() < MAX_THUMBNAILS) {
                    thumbnails.put(resolvedChatId, dirEntry.thumbnail());
                    thumbnailSources.put(
                        resolvedChatId,
                        dirEntry.thumbnailSource() != null ? dirEntry.thumbnailSource() : THUMBNAIL_SOURCE_PROFILE
                    );
                }
            }
            long lastTs = prior == null ? resolvedTs : Math.max(prior.lastMessageAt(), resolvedTs);
            String previewText = formatMessagePreview(record);
            String lastText = (prior == null || resolvedTs >= prior.lastMessageAt()) ? previewText : prior.lastMessage();

            List<String> nextMembers = prior == null ? new ArrayList<>() : new ArrayList<>(prior.memberIds());
            if ("group".equals(finalType) && senderId != null && !senderId.isBlank() && !nextMembers.contains(senderId)) {
                nextMembers.add(senderId);
            }
            int nextDisappearing = expiresInSeconds > 0
                ? expiresInSeconds
                : (prior != null ? prior.disappearingSeconds() : 0);
            String safetyKey = finalAci != null ? finalAci : resolvedChatId;
            String safety = identityTrustStates.getOrDefault(
                safetyKey,
                prior != null ? prior.safetyState() : "unverified"
            );

            chats.put(
                resolvedChatId,
                new ChatRecord(
                    resolvedChatId,
                    finalType,
                    finalTitle,
                    finalNumber,
                    finalAci,
                    lastText,
                    lastTs,
                    unread,
                    prior != null && prior.pinned(),
                    prior != null && prior.muted(),
                    prior != null && prior.archived(),
                    prior != null && prior.blocked(),
                    nextDisappearing,
                    safety,
                    nextMembers,
                    prior != null ? prior.adminIds() : List.of(),
                    prior != null && prior.adminOnly(),
                    prior != null ? prior.description() : null,
                    prior != null ? prior.inboxPosition() : 0,
                    prior != null && prior.hasInboxPosition()
                )
            );
            persistLocked();
            try {
                appendEventLocked("message", resolvedChatId, record.id(), resolvedTs,
                    new JSONObject().put("message", record.toPublicJson(this)));
            } catch (JSONException ignored) {
            }
            return record;
        }
    }

    /** Formats a public JSON representation of {@code msg} with live attachment cache status. */
    public JSONObject toPublicMessageJson(MessageRecord msg) throws JSONException {
        return msg.toPublicJson(this);
    }

    /** Formats {@code chat} for the agent, naming each group member's role and whether the owner is an admin. */
    public JSONObject toPublicChatJson(ChatRecord chat) throws JSONException {
        JSONObject json = chat.toJson();
        if (!"group".equals(chat.type())) return json;
        synchronized (lock) {
            String owner = account == null ? null : contactAci(account.aci());
            JSONArray members = new JSONArray();
            for (String member : chat.memberIds()) {
                String name = resolveDirectoryDisplayNameLocked(contactAci(member));
                members.put(new JSONObject()
                    .put("aci", member)
                    .put("name", name == null ? JSONObject.NULL : name)
                    .put("role", chat.adminIds().contains(member) ? "admin" : "member"));
            }
            return json.put("members", members).put("isAdmin", owner != null && chat.adminIds().contains(owner));
        }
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
                requireCurrent();
                byte[] encrypted = cipherLocked().encrypt(plaintextBytes);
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
            requireCurrent();
            Path blobPath = attachmentBlobPath(safeId);
            if (!Files.isRegularFile(blobPath)) return null;
            try {
                byte[] encrypted = Files.readAllBytes(blobPath);
                if (encrypted.length == 0) return null;
                return cipherLocked().decrypt(encrypted);
            } catch (GeneralSecurityException | IOException failed) {
                return null;
            }
        }
    }

    /** Returns true when an encrypted local cache file exists for {@code attachmentId}. */
    public boolean hasAttachmentBlob(String attachmentId) {
        if (!SignalAttachmentCrypto.isValidAttachmentId(attachmentId)) return false;
        synchronized (lock) {
            requireCurrent();
            return Files.isRegularFile(attachmentBlobPath(attachmentId.trim()));
        }
    }

    record ReadReceipt(List<Long> markedTimestamps, int unread) {
        int marked() { return markedTimestamps.size(); }
    }

    void applySyncedReads(AccountState expected, List<SignalProtoWire.SyncReadReceipt> reads) {
        if (reads == null || reads.isEmpty()) return;
        // A linked-device receipt identifies an author and instant, never a conversation.
        // Each match starts unset. An empty value permanently disqualifies an ambiguous pair.
        Map<Long, Map<String, String>> targets = new LinkedHashMap<>();
        for (var read : reads) {
            if (read == null) continue;
            String sender = contactAci(read.senderAci());
            if (sender == null || read.timestamp() <= 0L) continue;
            targets.computeIfAbsent(read.timestamp(), at -> new LinkedHashMap<>()).put(sender, null);
        }
        if (targets.isEmpty()) return;
        synchronized (lock) {
            if (!matchesLinkedDevice(expected)) return;
            for (var entry : messagesByChat.entrySet()) {
                String id = entry.getKey();
                ChatRecord chat = chats.get(id);
                for (var message : entry.getValue()) {
                    var authors = targets.get(message.timestamp());
                    if (authors == null || !"inbound".equals(message.direction())) continue;
                    String sender = contactAci(message.senderId());
                    if (!authors.containsKey(sender)) continue;
                    boolean usable = chat != null && id.equals(message.chatId()) && id.equals(chat.id())
                        && ("group".equals(chat.type()) || ("direct".equals(chat.type())
                            && (chat.aci() == null || sender.equals(contactAci(chat.aci())))))
                        && !message.deletedForMe() && !message.deletedForEveryone();
                    authors.put(sender, usable && authors.get(sender) == null ? id : "");
                }
            }
            Map<String, Long> through = new LinkedHashMap<>();
            targets.forEach((at, authors) -> authors.values().forEach(id -> {
                if (id != null && !id.isEmpty()) through.merge(id, at, Math::max);
            }));
            through.forEach(this::markChatRead);
        }
    }

    public int markChatRead(String chatId, long upToTimestamp) {
        return markChatReadWithReceipt(chatId, upToTimestamp).marked();
    }

    ReadReceipt markChatReadWithReceipt(String chatId, long upToTimestamp) {
        if (chatId == null || chatId.isBlank()) return new ReadReceipt(List.of(), 0);
        synchronized (lock) {
            String key = chatId.trim();
            if (upToTimestamp <= 0L) {
                ChatRecord chat = chats.get(key);
                return new ReadReceipt(List.of(), chat == null ? 0 : chat.unreadCount());
            }
            List<MessageRecord> list = messagesByChat.get(key);
            List<Long> marked = new ArrayList<>();
            int remainingUnread = 0;
            if (list != null) {
                for (int i = 0; i < list.size(); i++) {
                    MessageRecord m = list.get(i);
                    if ("inbound".equals(m.direction()) && !m.read()) {
                        if (m.timestamp() <= upToTimestamp) {
                            list.set(i, new MessageRecord(
                                m.id(), m.chatId(), m.senderId(), m.senderName(), m.direction(),
                                m.text(), m.timestamp(), true, m.attachments(),
                                m.replyToTimestamp(), m.quoteText(), m.quoteAuthor(),
                                m.editedAt(), m.editCount(), m.deletedForEveryone(), m.deletedForMe(),
                                "read", m.reactions(), m.expiresInSeconds()
                            ));
                            marked.add(m.timestamp());
                        } else {
                            remainingUnread += 1;
                        }
                    }
                }
            }
            ChatRecord prior = chats.get(key);
            if (prior != null && (!marked.isEmpty() || prior.unreadCount() != remainingUnread)) {
                chats.put(key, copyChatWith(
                    prior, null, null, null, null, null, null, remainingUnread, null, null, null, null, null
                ));
                persistLocked();
                appendEventLocked("read", key, null, upToTimestamp, new JSONObject(Map.of("unread", remainingUnread)));
            }
            return new ReadReceipt(marked, remainingUnread);
        }
    }

    /** Updates chat flags (pin/mute/archive/block/disappearingSeconds); null parameters leave existing values unchanged. */
    public ChatRecord updateChatSettings(
        String chatId,
        Boolean pinned,
        Boolean muted,
        Boolean archived,
        Boolean blocked,
        Integer disappearingSeconds
    ) {
        if (chatId == null || chatId.isBlank()) return null;
        synchronized (lock) {
            String key = chatId.trim();
            ChatRecord prior = chats.get(key);
            if (prior == null) {
                prior = new ChatRecord(
                    key,
                    key.startsWith("group:") ? "group" : "direct",
                    key,
                    null,
                    key.startsWith("group:") ? null : key,
                    null,
                    0L,
                    0
                );
            }
            ChatRecord updated = copyChatWith(
                prior, null, pinned, muted, archived, blocked, disappearingSeconds, null, null, null, null, null, null
            );
            chats.put(key, updated);
            persistLocked();
            appendEventLocked("chat_updated", key, null, System.currentTimeMillis());
            return updated;
        }
    }

    /** Clears message history in {@code chatId} while keeping the conversation record. */
    public void clearChatMessages(String chatId) {
        if (chatId == null || chatId.isBlank()) return;
        synchronized (lock) {
            String key = chatId.trim();
            List<MessageRecord> removed = messagesByChat.remove(key);
            if (removed != null) {
                for (MessageRecord m : removed) {
                    for (AttachmentRecord att : m.attachments()) {
                        attachmentsById.remove(att.id());
                        deleteAttachmentBlobQuietly(att.id());
                    }
                }
            }
            ChatRecord prior = chats.get(key);
            if (prior != null) {
                chats.put(key, new ChatRecord(
                    prior.id(), prior.type(), prior.title(), prior.number(), prior.aci(),
                    null, prior.lastMessageAt(), 0,
                    prior.pinned(), prior.muted(), prior.archived(), prior.blocked(),
                    prior.disappearingSeconds(), prior.safetyState(), prior.memberIds(),
                    prior.adminIds(), prior.adminOnly(), prior.description(), prior.inboxPosition(), prior.hasInboxPosition()
                ));
            }
            persistLocked();
            appendEventLocked("chat_cleared", key, null, System.currentTimeMillis());
        }
    }

    /** Deletes {@code chatId} and its locally cached messages/attachments. */
    public boolean deleteChat(String chatId) {
        if (chatId == null || chatId.isBlank()) return false;
        synchronized (lock) {
            String key = chatId.trim();
            List<MessageRecord> removed = messagesByChat.remove(key);
            if (removed != null) {
                for (MessageRecord m : removed) {
                    for (AttachmentRecord att : m.attachments()) {
                        attachmentsById.remove(att.id());
                        deleteAttachmentBlobQuietly(att.id());
                    }
                }
            }
            thumbnails.remove(key);
            thumbnailSources.remove(key);
            storageFlags.remove(key);
            boolean existed = chats.remove(key) != null || removed != null;
            if (existed) {
                persistLocked();
                appendEventLocked("chat_deleted", key, null, System.currentTimeMillis());
            }
            return existed;
        }
    }

    /** Creates or updates a Group V2 record with members, admins, title, description, and disappearing timer. */
    public ChatRecord upsertGroup(
        String groupId,
        String title,
        List<String> members,
        List<String> admins,
        Integer disappearingSeconds,
        Boolean adminOnly,
        String description
    ) {
        synchronized (lock) {
            String key = groupId.trim();
            ChatRecord prior = chats.get(key);
            String finalTitle = (title != null && !title.isBlank())
                ? title.trim()
                : (prior != null ? prior.title() : key);
            List<String> finalMembers = members != null
                ? new ArrayList<>(new LinkedHashSet<>(members))
                : (prior != null ? prior.memberIds() : List.of());
            List<String> finalAdmins = admins != null
                ? new ArrayList<>(new LinkedHashSet<>(admins))
                : (prior != null ? prior.adminIds() : List.of());
            ChatRecord next = new ChatRecord(
                key,
                "group",
                finalTitle,
                null,
                null,
                prior != null ? prior.lastMessage() : null,
                prior != null && prior.lastMessageAt() > 0L ? prior.lastMessageAt() : System.currentTimeMillis(),
                prior != null ? prior.unreadCount() : 0,
                prior != null && prior.pinned(),
                prior != null && prior.muted(),
                prior != null && prior.archived(),
                prior != null && prior.blocked(),
                disappearingSeconds != null ? Math.max(0, disappearingSeconds) : (prior != null ? prior.disappearingSeconds() : 0),
                prior != null ? prior.safetyState() : "unverified",
                finalMembers,
                finalAdmins,
                adminOnly != null ? adminOnly : (prior != null && prior.adminOnly()),
                description != null ? description : (prior != null ? prior.description() : null),
                prior != null ? prior.inboxPosition() : 0
            );
            chats.put(key, next);
            persistLocked();
            appendEventLocked("group_updated", key, null, System.currentTimeMillis());
            return next;
        }
    }

    private MessageRecord mutableTarget(String chatId, long timestamp, String author) {
        MessageRecord target = findMessage(chatId, timestamp);
        if (target == null || author == null || author.isBlank()
            || target.deletedForMe() || target.deletedForEveryone()) return null;
        if (author.equalsIgnoreCase(target.senderId())) return target;
        String aci = contactAci(author);
        return aci != null && aci.equals(contactAci(target.senderId())) ? target : null;
    }

    boolean matchesLinkedDevice(AccountState expected) {
        synchronized (lock) {
            requireCurrent();
            return expected != null && expected.isLinked() && account != null && account.isLinked()
                && account.deviceId() == expected.deviceId()
                && account.aciRegistrationId() == expected.aciRegistrationId()
                && account.aci().equalsIgnoreCase(expected.aci())
                && account.password().equals(expected.password())
                && account.aciIdentityKeyPairBase64().equals(expected.aciIdentityKeyPairBase64());
        }
    }

    private static final Pattern BARE_ACI = Pattern.compile(
        "(?i)[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}");
    // Placeholder labels can contain other namespaces and the nil UUID. They are never contact bindings.
    private static final Pattern SERVICE_LABEL = Pattern.compile(
        "(?i)(?:(?:aci|pni|uuid):\\s*)?" + BARE_ACI.pattern());
    private static final Pattern E164 = Pattern.compile("[+][1-9][0-9]{6,14}");

    private static String contactAci(String value) {
        String bare = normalizeBareAci(value);
        if (bare == null || !BARE_ACI.matcher(bare).matches() ||
            "00000000-0000-0000-0000-000000000000".equals(bare)) return null;
        return bare.toLowerCase(Locale.ROOT);
    }

    /** Empty means conflicting owners. Never choose the first row, a display name or a phone suffix. */
    private static void bindAddress(Map<String, String> index, String address, String owner) {
        if (address != null) index.merge(address, owner, (first, next) -> first.equals(next) ? first : "");
    }

    private static void indexChat(Map<String, String> index, ChatRecord chat) {
        bindAddress(index, contactAci(chat.id()), chat.id());
        bindAddress(index, contactAci(chat.aci()), chat.id());
        if (E164.matcher(chat.id()).matches()) bindAddress(index, chat.id(), chat.id());
        if (chat.number() != null && E164.matcher(chat.number()).matches()) bindAddress(index, chat.number(), chat.id());
    }

    /** Resolve the local thread key, never the authenticated sender or message author. */
    String directThread(String serviceId, String number) {
        if (serviceId == null || serviceId.isBlank()) return number;
        String id = serviceId.trim();
        String aci = contactAci(id);
        if (aci == null) return id;
        synchronized (lock) {
            requireCurrent();
            if (chats.containsKey(id)) return id;
            Map<String, String> addresses = new LinkedHashMap<>();
            for (ChatRecord row : chats.values()) indexChat(addresses, row);
            String key = contactChatId(addresses, aci, number == null || number.isBlank() ? null : number);
            // Never borrow another thread based on the number alone, including after number reassignment.
            return key != null && key.equals(addresses.get(aci)) ? key : aci;
        }
    }

    private String contactChatId(Map<String, String> index, String aci, String number) {
        String byAci = aci == null ? null : index.get(aci);
        String byNumber = number == null ? null : index.get(number);
        if ("".equals(byAci) || "".equals(byNumber) ||
            (byAci != null && byNumber != null && !byAci.equals(byNumber))) return null;
        String key = byAci != null ? byAci : byNumber;
        if (key == null) return aci != null ? aci : number;
        ChatRecord prior = chats.get(key);
        if (prior == null || !"direct".equals(prior.type())) return null;
        if (prior.aci() != null && !prior.aci().isBlank() &&
            (aci == null || !aci.equals(contactAci(prior.aci())))) return null;
        String idAci = contactAci(key);
        if (idAci != null && !idAci.equals(aci)) return null;
        if (number != null && prior.number() != null && !prior.number().isBlank() && !number.equals(prior.number())) return null;
        if (number != null && E164.matcher(key).matches() && !number.equals(key)) return null;
        // Only upgrade an unbound row stored under that exact phone number.
        if (byAci == null && !key.equals(number)) return null;
        return key;
    }

    /** Combine sparse entries only within this sync and only for one unambiguous account ID. */
    private static SignalProtoWire.ContactDetails combineContact(
        String aci, String number, List<SignalProtoWire.ContactDetails> rows
    ) {
        Set<String> names = new LinkedHashSet<>();
        Map<String, SignalThumbnail> photos = new LinkedHashMap<>();
        Map<String, byte[]> profileKeys = new LinkedHashMap<>();
        int timer = 0;
        boolean archived = false;
        boolean blocked = false;
        Integer position = null;
        for (var row : rows) {
            if (!isRawIdentifierTitle(row.name(), aci, null, null, aci, number, null)) names.add(row.name().trim());
            if (row.thumbnail() != null) photos.put(row.thumbnail().encoded, row.thumbnail());
            byte[] pk = row.profileKey();
            if (pk != null && pk.length == SignalProtoWire.PROFILE_KEY_BYTES) {
                profileKeys.put(Base64.getEncoder().encodeToString(pk), pk);
            }
            if (row.hasInboxPosition() && (position == null || row.inboxPosition() < position)) {
                position = row.inboxPosition();
            }
            if (row.expireTimer() > 0 && (timer == 0 || row.expireTimer() < timer)) timer = row.expireTimer();
            archived |= row.archived();
            blocked |= row.blocked();
        }
        return new SignalProtoWire.ContactDetails(aci, number, names.size() == 1 ? names.iterator().next() : null,
            timer, blocked, position == null ? 0 : position, archived, position != null,
            photos.size() == 1 ? photos.values().iterator().next() : null,
            profileKeys.size() == 1 ? profileKeys.values().iterator().next() : null);
    }

    private static List<SignalProtoWire.ContactDetails> contactBatch(
        List<SignalProtoWire.ContactDetails> contacts, int count
    ) {
        Map<String, String> pairs = new LinkedHashMap<>();
        Map<String, List<SignalProtoWire.ContactDetails>> byAccount = new LinkedHashMap<>();
        List<SignalProtoWire.ContactDetails> phones = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            var contact = contacts.get(i);
            if (contact == null) continue;
            String aci = contactAci(contact.aci());
            if (aci == null && contact.aci() != null && !contact.aci().isBlank()) continue;
            String number = contact.number() == null || contact.number().isBlank() ? null : contact.number().trim();
            if (number != null && !E164.matcher(number).matches()) continue;
            if (aci == null) {
                if (number != null) phones.add(contact);
                continue;
            }
            if (number != null) {
                bindAddress(pairs, number, aci);
                bindAddress(pairs, aci, number);
            }
            byAccount.computeIfAbsent(aci, ignored -> new ArrayList<>()).add(contact);
        }
        List<SignalProtoWire.ContactDetails> batch = new ArrayList<>();
        byAccount.forEach((aci, rows) -> {
            String number = pairs.get(aci);
            if (number == null || (!number.isEmpty() && aci.equals(pairs.get(number)))) {
                batch.add(combineContact(aci, number, rows));
            }
        });
        // A number-only row cannot supply fields for an account that claims the same number.
        for (var phone : phones) if (!pairs.containsKey(phone.number().trim())) batch.add(phone);
        return batch;
    }

    /**
     * Upserts a bounded batch of contacts received from a {@code SyncMessage.Contacts} stream in a single
     * atomic encrypted-store write, enriching existing direct chats and inserting only contacts the primary
     * lists in its inbox (an explicit inbox position or archived), while preserving message history and
     * conversation flags.
     */
    int upsertSyncedContacts(AccountState expected, List<SignalProtoWire.ContactDetails> contacts, int maxContacts) {
        if (contacts == null || contacts.isEmpty() || maxContacts <= 0) return 0;
        synchronized (lock) {
            if (!matchesLinkedDevice(expected)) return 0;
            String cleanSelfAci = contactAci(expected.aci());
            Map<String, String> addresses = new LinkedHashMap<>();
            for (ChatRecord row : chats.values()) indexChat(addresses, row);
            Map<String, ChatRecord> originals = new LinkedHashMap<>();
            Map<String, SignalThumbnail> images = new LinkedHashMap<>();
            var previousDirectory = new LinkedHashMap<>(contactDirectory);
            boolean directoryChanged = false;
            for (var contact : contactBatch(contacts, Math.min(maxContacts, contacts.size()))) {
                String cleanAci = contactAci(contact.aci());
                String cleanNumber = contact.number() == null ? null : contact.number().trim();
                String sanitizedName = sanitizeDisplayName(contact.name());
                byte[] pkBytes = contact.profileKey();
                String pkB64 = (pkBytes != null && pkBytes.length == SignalProtoWire.PROFILE_KEY_BYTES)
                    ? Base64.getEncoder().encodeToString(pkBytes)
                    : null;

                // Always cache unambiguous contacts (even without inboxPosition) in the encrypted directory
                // so incoming DMs and group senders immediately resolve to real names/keys without cluttering the inbox.
                if (cleanAci != null) {
                    directoryChanged |= upsertDirectoryFromSyncLocked(
                        cleanAci,
                        cleanNumber,
                        sanitizedName,
                        pkB64,
                        contact.thumbnail()
                    );
                }

                String chatId = contactChatId(addresses, cleanAci, cleanNumber);
                if (chatId == null || originals.containsKey(chatId)) continue;
                ChatRecord prior = chats.get(chatId);
                if (prior == null && !contact.hasInboxPosition() && !contact.archived()) continue;
                String cleanName = sanitizedName != null && cleanAci != null
                    ? resolveDirectoryDisplayNameLocked(cleanAci) : sanitizedName;
                if (isRawIdentifierTitle(cleanName, chatId, prior == null ? null : prior.aci(),
                    prior == null ? null : prior.number(), cleanAci, cleanNumber, null)) cleanName = null;

                boolean isSelf = cleanSelfAci != null && cleanAci != null && cleanSelfAci.equalsIgnoreCase(cleanAci);
                String finalNumber = cleanNumber != null ? cleanNumber : (prior != null ? prior.number() : null);
                String finalAci = cleanAci != null ? cleanAci : (prior != null ? prior.aci() : null);
                String dirName = cleanAci != null ? resolveDirectoryDisplayNameLocked(cleanAci) : null;
                String finalTitle;
                if (cleanName != null) {
                    finalTitle = cleanName;
                } else if (isSelf) {
                    finalTitle = "Note to Self";
                } else if (prior != null && prior.title() != null && !prior.title().isBlank()
                    && !isRawIdentifierTitle(prior.title(), chatId, prior.aci(), prior.number(), cleanAci, cleanNumber, null)) {
                    finalTitle = prior.title();
                } else if (dirName != null) {
                    finalTitle = dirName;
                } else if (finalNumber != null) {
                    finalTitle = finalNumber;
                } else {
                    finalTitle = chatId;
                }
                int finalExpire = contact.expireTimer() > 0
                    ? contact.expireTimer()
                    : (prior != null ? prior.disappearingSeconds() : 0);
                boolean finalBlocked = contact.blocked() || (prior != null && prior.blocked());
                boolean finalArchived = contact.archived() || (prior != null && prior.archived());
                int finalInboxPosition = contact.hasInboxPosition()
                    ? contact.inboxPosition()
                    : (prior != null ? prior.inboxPosition() : 0);

                ChatRecord next = new ChatRecord(
                    chatId,
                    "direct",
                    finalTitle,
                    finalNumber,
                    finalAci,
                    prior != null ? prior.lastMessage() : null,
                    prior != null ? prior.lastMessageAt() : 0L,
                    prior != null ? prior.unreadCount() : 0,
                    prior != null && prior.pinned(),
                    prior != null && prior.muted(),
                    finalArchived,
                    finalBlocked,
                    Math.max(0, finalExpire),
                    prior != null ? prior.safetyState() : "unverified",
                    prior != null ? prior.memberIds() : List.of(),
                    prior != null ? prior.adminIds() : List.of(),
                    prior != null && prior.adminOnly(),
                    prior != null ? prior.description() : null,
                    finalInboxPosition,
                    contact.hasInboxPosition() || (prior != null && prior.hasInboxPosition())
                );
                originals.put(chatId, prior);
                chats.put(chatId, next);
                indexChat(addresses, next);
                images.put(chatId, contact.thumbnail());
            }
            if (originals.isEmpty()) {
                if (directoryChanged) {
                    try {
                        persistLocked();
                    } catch (RuntimeException failed) {
                        contactDirectory.clear();
                        contactDirectory.putAll(previousDirectory);
                        throw failed;
                    }
                }
                return 0;
            }
            try {
                return commitSyncedChats(originals, images, "contacts_synced");
            } catch (RuntimeException failed) {
                contactDirectory.clear();
                contactDirectory.putAll(previousDirectory);
                throw failed;
            }
        }
    }

    private int commitSyncedChats(Map<String, ChatRecord> originals, Map<String, SignalThumbnail> images, String event) {
        if (originals.isEmpty()) return 0;
        var previousImages = new LinkedHashMap<>(thumbnails);
        var previousSources = new LinkedHashMap<>(thumbnailSources);
        for (var entry : images.entrySet()) {
            String key = entry.getKey();
            SignalThumbnail nextThumb = entry.getValue();
            if (nextThumb != null) {
                if (thumbnails.containsKey(key) || thumbnails.size() < MAX_THUMBNAILS) {
                    thumbnails.put(key, nextThumb);
                    thumbnailSources.put(key, THUMBNAIL_SOURCE_SYNC);
                }
            } else if (!THUMBNAIL_SOURCE_PROFILE.equals(thumbnailSources.get(key))) {
                // Only clear sync-sourced thumbnails when a subsequent contact sync omits them;
                // never erase real CDN-fetched Signal profile avatars.
                thumbnails.remove(key);
                thumbnailSources.remove(key);
            }
        }
        try {
            persistLocked();
        } catch (RuntimeException failed) {
            thumbnails.clear();
            thumbnails.putAll(previousImages);
            thumbnailSources.clear();
            thumbnailSources.putAll(previousSources);
            originals.forEach((id, previous) -> {
                if (previous == null) chats.remove(id);
                else chats.put(id, previous);
            });
            throw failed;
        }
        appendEventLocked(event, null, null, System.currentTimeMillis());
        return originals.size();
    }

    /**
     * Upserts a bounded batch of groups received from a {@code SyncMessage.Groups} stream in a single
     * atomic encrypted-store write, preserving existing message history and conversation flags.
     */
    int upsertSyncedGroups(AccountState expected, List<SignalProtoWire.GroupDetails> groups, int maxGroups) {
        if (groups == null || groups.isEmpty() || maxGroups <= 0) return 0;
        synchronized (lock) {
            if (!matchesLinkedDevice(expected)) return 0;
            Map<String, ChatRecord> originals = new LinkedHashMap<>();
            Map<String, SignalThumbnail> images = new LinkedHashMap<>();
            for (int i = 0; i < Math.min(groups.size(), maxGroups); i++) {
                SignalProtoWire.GroupDetails group = groups.get(i);
                if (group == null || group.id() == null || group.id().length != GROUP_MASTER_KEY_BYTES) continue;
                String chatId = "group:" + Base64.getUrlEncoder().withoutPadding().encodeToString(group.id());
                ChatRecord prior = chats.get(chatId);
                if (originals.containsKey(chatId) || (prior != null && !"group".equals(prior.type()))) continue;
                if (!group.active() && prior == null) {
                    continue;
                }
                String cleanName = group.name() == null ? null : group.name().trim();
                if (cleanName != null && cleanName.isEmpty()) cleanName = null;
                String finalTitle;
                if (cleanName != null) {
                    finalTitle = cleanName;
                } else if (prior != null && prior.title() != null && !prior.title().isBlank()
                    && !prior.title().equals(chatId)) {
                    finalTitle = prior.title();
                } else {
                    finalTitle = "Signal Group";
                }
                List<String> finalMembers = (group.members() != null && !group.members().isEmpty())
                    ? new ArrayList<>(new LinkedHashSet<>(group.members()))
                    : (prior != null ? prior.memberIds() : List.of());
                int finalExpire = group.expireTimer() > 0
                    ? group.expireTimer()
                    : (prior != null ? prior.disappearingSeconds() : 0);
                boolean finalBlocked = group.blocked() || (prior != null && prior.blocked());
                boolean finalArchived = group.archived() || (prior != null && prior.archived());
                int finalInboxPosition = group.inboxPosition() > 0
                    ? group.inboxPosition()
                    : (prior != null ? prior.inboxPosition() : 0);

                ChatRecord next = new ChatRecord(
                    chatId,
                    "group",
                    finalTitle,
                    null,
                    null,
                    prior != null ? prior.lastMessage() : null,
                    prior != null ? prior.lastMessageAt() : 0L,
                    prior != null ? prior.unreadCount() : 0,
                    prior != null && prior.pinned(),
                    prior != null && prior.muted(),
                    finalArchived,
                    finalBlocked,
                    Math.max(0, finalExpire),
                    prior != null ? prior.safetyState() : "unverified",
                    finalMembers,
                    prior != null ? prior.adminIds() : List.of(),
                    prior != null && prior.adminOnly(),
                    prior != null ? prior.description() : null,
                    finalInboxPosition
                );
                originals.put(chatId, prior);
                chats.put(chatId, next);
                images.put(chatId, group.thumbnail());
            }
            return commitSyncedChats(originals, images, "groups_synced");
        }
    }

    // ---- Encrypted Contact Directory, Peer Profiles & Groups V2 Metadata ----

    /** Sanitizes a peer or contact display name, rejecting blank, control chars, oversized strings, UUIDs, and E.164s. */
    static String sanitizeDisplayName(String raw) {
        if (raw == null) return null;
        StringBuilder cleaned = new StringBuilder(Math.min(raw.length(), 129));
        boolean prevSpace = false;
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            if (Character.isISOControl(ch)) return null;
            if (Character.isWhitespace(ch)) {
                if (!prevSpace && cleaned.length() > 0) {
                    cleaned.append(' ');
                    prevSpace = true;
                }
            } else {
                cleaned.append(ch);
                prevSpace = false;
            }
            if (cleaned.length() > 128) return null;
        }
        String result = cleaned.toString().trim();
        if (result.isEmpty() || result.length() > 128) return null;
        if (SERVICE_LABEL.matcher(result).matches() || E164.matcher(result).matches()) return null;
        if ("Signal contact".equalsIgnoreCase(result)) return null;
        return result;
    }

    static String combineProfileName(String givenName, String familyName) {
        String g = givenName == null ? "" : givenName.trim();
        String f = familyName == null ? "" : familyName.trim();
        if (!g.isEmpty() && !f.isEmpty()) return sanitizeDisplayName(g + " " + f);
        if (!g.isEmpty()) return sanitizeDisplayName(g);
        if (!f.isEmpty()) return sanitizeDisplayName(f);
        return null;
    }

    private static String sanitizeGroupTitle(String raw) {
        if (raw == null) return null;
        String trimmed = raw.trim();
        if (trimmed.isEmpty() || trimmed.length() > 128) return null;
        for (int i = 0; i < trimmed.length(); i++) {
            if (Character.isISOControl(trimmed.charAt(i))) return null;
        }
        return trimmed;
    }

    ContactDirectoryEntry lookupContactDirectory(String aciOrServiceId) {
        String aci = contactAci(aciOrServiceId);
        if (aci == null) return null;
        synchronized (lock) {
            return contactDirectory.get(aci);
        }
    }

    /** Resolves a verified human display name for an ACI from the encrypted directory or an unambiguous direct chat. */
    String resolveContactDisplayName(String aciOrServiceId) {
        synchronized (lock) {
            return resolveContactDisplayNameLocked(aciOrServiceId);
        }
    }

    /** Resolves an author ACI to {@code "You"} for the linked self account or to a real contact display name. */
    String resolveAuthorLabel(String aciOrServiceId) {
        synchronized (lock) {
            String aci = contactAci(aciOrServiceId);
            if (aci == null) return null;
            if (account != null && aci.equals(contactAci(account.aci()))) return "You";
            return resolveContactDisplayNameLocked(aci);
        }
    }

    private String resolveDirectoryDisplayNameLocked(String normalizedAci) {
        ContactDirectoryEntry entry = contactDirectory.get(normalizedAci);
        return entry == null ? null : sanitizeDisplayName(entry.displayName());
    }

    private String resolveContactDisplayNameLocked(String aciOrServiceId) {
        String aci = contactAci(aciOrServiceId);
        if (aci == null) return null;
        String fromDir = resolveDirectoryDisplayNameLocked(aci);
        if (fromDir != null) return fromDir;
        Map<String, String> addresses = new LinkedHashMap<>();
        for (ChatRecord row : chats.values()) indexChat(addresses, row);
        String key = addresses.get(aci);
        if (key == null || key.isEmpty()) return null;
        ChatRecord chat = chats.get(key);
        if (chat == null || !"direct".equals(chat.type()) || chat.blocked()) return null;
        if (chat.aci() != null && !aci.equals(contactAci(chat.aci()))) return null;
        return sanitizeDisplayName(chat.title());
    }

    private int directoryThumbnailCountLocked() {
        int count = 0;
        for (ContactDirectoryEntry entry : contactDirectory.values()) {
            if (entry.thumbnail() != null) count += 1;
        }
        return count;
    }

    private void putDirectoryEntryLocked(ContactDirectoryEntry entry) {
        if (!contactDirectory.containsKey(entry.aci()) && contactDirectory.size() >= MAX_CONTACT_DIRECTORY) {
            String victim = null;
            for (String candidateAci : contactDirectory.keySet()) {
                if (findDirectChatKeyForAciLocked(candidateAci) == null) {
                    victim = candidateAci;
                    break;
                }
            }
            if (victim == null) {
                Iterator<String> it = contactDirectory.keySet().iterator();
                if (it.hasNext()) victim = it.next();
            }
            if (victim != null) contactDirectory.remove(victim);
        }
        contactDirectory.put(entry.aci(), entry);
    }

    private String findDirectChatKeyForAciLocked(String normalizedAci) {
        if (normalizedAci == null) return null;
        Map<String, String> addresses = new LinkedHashMap<>();
        for (ChatRecord row : chats.values()) indexChat(addresses, row);
        String key = addresses.get(normalizedAci);
        if (key == null || key.isEmpty()) return null;
        ChatRecord chat = chats.get(key);
        if (chat == null || !"direct".equals(chat.type())) return null;
        if (chat.aci() != null && !normalizedAci.equals(contactAci(chat.aci()))) return null;
        return key;
    }

    private boolean upsertDirectoryFromSyncLocked(
        String cleanAci,
        String cleanNumber,
        String cleanName,
        String pkB64,
        SignalThumbnail syncThumb
    ) {
        ContactDirectoryEntry prior = contactDirectory.get(cleanAci);
        String nextNumber = (cleanNumber != null && E164.matcher(cleanNumber).matches())
            ? cleanNumber
            : (prior != null ? prior.number() : null);
        DirectoryName nextName = DirectoryName.from(prior).withContact(cleanName);
        boolean keyChanged = pkB64 != null && (prior == null || !pkB64.equals(prior.profileKeyBase64()));
        String nextPk = pkB64 != null ? pkB64 : (prior != null ? prior.profileKeyBase64() : null);
        SignalThumbnail nextThumb;
        String nextThumbSource;
        if (syncThumb != null) {
            boolean canStore = (prior != null && prior.thumbnail() != null)
                || directoryThumbnailCountLocked() < MAX_DIRECTORY_THUMBNAILS;
            nextThumb = canStore ? syncThumb : (prior != null ? prior.thumbnail() : null);
            nextThumbSource = canStore ? THUMBNAIL_SOURCE_SYNC : (prior != null ? prior.thumbnailSource() : null);
        } else if (prior != null && THUMBNAIL_SOURCE_PROFILE.equals(prior.thumbnailSource())) {
            nextThumb = prior.thumbnail();
            nextThumbSource = THUMBNAIL_SOURCE_PROFILE;
        } else {
            nextThumb = null;
            nextThumbSource = null;
        }
        long nextFetchedAt = keyChanged ? 0L : (prior != null ? prior.profileFetchedAt() : 0L);
        if (nextNumber == null && nextName.text() == null && nextPk == null && nextThumb == null && prior == null) {
            return false;
        }
        ContactDirectoryEntry updated = new ContactDirectoryEntry(
            cleanAci, nextNumber, nextName, nextPk, nextThumb, nextThumbSource, nextFetchedAt
        );
        if (updated.equals(prior)) return false;
        putDirectoryEntryLocked(updated);
        return true;
    }

    /** Records a peer's 32-byte profile key (from DataMessage, ContactDetails, or Groups V2) in the encrypted directory. */
    boolean recordPeerProfileKey(AccountState expected, String rawAci, byte[] profileKey32, String optionalE164) {
        if (profileKey32 == null || profileKey32.length != SignalProtoWire.PROFILE_KEY_BYTES) return false;
        String aci = contactAci(rawAci);
        if (aci == null) return false;
        String pkB64 = Base64.getEncoder().encodeToString(profileKey32);
        String cleanNumber = (optionalE164 != null && E164.matcher(optionalE164.trim()).matches())
            ? optionalE164.trim()
            : null;
        synchronized (lock) {
            if (!matchesLinkedDevice(expected)) return false;
            ContactDirectoryEntry prior = contactDirectory.get(aci);
            boolean keyChanged = prior == null || !pkB64.equals(prior.profileKeyBase64());
            String nextNumber = cleanNumber != null ? cleanNumber : (prior != null ? prior.number() : null);
            if (!keyChanged && Objects.equals(nextNumber, prior.number())) return false;
            ContactDirectoryEntry updated = new ContactDirectoryEntry(
                aci,
                nextNumber,
                DirectoryName.from(prior),
                pkB64,
                prior != null ? prior.thumbnail() : null,
                prior != null ? prior.thumbnailSource() : null,
                keyChanged ? 0L : prior.profileFetchedAt()
            );
            putDirectoryEntryLocked(updated);
            persistLocked();
            return true;
        }
    }

    /**
     * Persists a fetched Signal peer profile name and/or CDN-decrypted avatar thumbnail into the encrypted
     * contact directory and upgrades any unambiguous direct chat for that ACI.
     */
    boolean applyPeerProfile(
        AccountState expected,
        String rawAci,
        String displayName,
        SignalThumbnail avatarThumbnail,
        long fetchedAtMs
    ) {
        String aci = contactAci(rawAci);
        if (aci == null) return false;
        String cleanName = sanitizeDisplayName(displayName);
        long timestamp = fetchedAtMs > 0L ? fetchedAtMs : System.currentTimeMillis();
        synchronized (lock) {
            if (!matchesLinkedDevice(expected)) return false;
            String selfAci = contactAci(expected.aci());
            ContactDirectoryEntry prior = contactDirectory.get(aci);
            String priorDirName = prior != null ? prior.displayName() : null;
            DirectoryName nextName = DirectoryName.from(prior).withProfile(cleanName);
            SignalThumbnail nextThumb = prior != null ? prior.thumbnail() : null;
            String nextThumbSource = prior != null ? prior.thumbnailSource() : null;
            if (avatarThumbnail != null) {
                boolean canStore = (prior != null && prior.thumbnail() != null)
                    || directoryThumbnailCountLocked() < MAX_DIRECTORY_THUMBNAILS;
                if (canStore) {
                    nextThumb = avatarThumbnail;
                    nextThumbSource = THUMBNAIL_SOURCE_PROFILE;
                }
            }
            ContactDirectoryEntry updatedEntry = new ContactDirectoryEntry(
                aci,
                prior != null ? prior.number() : null,
                nextName,
                prior != null ? prior.profileKeyBase64() : null,
                nextThumb,
                nextThumbSource,
                timestamp
            );
            boolean changed = !updatedEntry.equals(prior);
            putDirectoryEntryLocked(updatedEntry);

            String updatedChatId = null;
            if (!aci.equals(selfAci)) {
                String chatKey = findDirectChatKeyForAciLocked(aci);
                if (chatKey != null) {
                    ChatRecord chat = chats.get(chatKey);
                    if (chat != null) {
                        boolean titleWasRaw = isRawIdentifierTitle(
                            chat.title(), chatKey, chat.aci(), chat.number(), aci, updatedEntry.number(), null
                        );
                        boolean titleMatchesPriorName = priorDirName != null && priorDirName.equals(chat.title());
                        String nextChatTitle = (nextName.text() != null && (titleWasRaw || titleMatchesPriorName))
                            ? nextName.text()
                            : chat.title();
                        if (!Objects.equals(nextChatTitle, chat.title())) {
                            chats.put(chatKey, copyChatWith(
                                chat, nextChatTitle, null, null, null, null, null, null, null, null, null, null, null
                            ));
                            updatedChatId = chatKey;
                            changed = true;
                        }
                        if (avatarThumbnail != null && (thumbnails.containsKey(chatKey) || thumbnails.size() < MAX_THUMBNAILS)) {
                            SignalThumbnail existingThumb = thumbnails.get(chatKey);
                            if (existingThumb == null || !existingThumb.encoded.equals(avatarThumbnail.encoded)
                                || !THUMBNAIL_SOURCE_PROFILE.equals(thumbnailSources.get(chatKey))) {
                                thumbnails.put(chatKey, avatarThumbnail);
                                thumbnailSources.put(chatKey, THUMBNAIL_SOURCE_PROFILE);
                                updatedChatId = chatKey;
                                changed = true;
                            }
                        }
                    }
                }
            }
            if (changed) {
                persistLocked();
                if (updatedChatId != null) {
                    appendEventLocked("chat_updated", updatedChatId, null, timestamp);
                }
            }
            return changed;
        }
    }

    /**
     * Merges decrypted Storage Service contacts and group records into the encrypted directory and enriches
     * existing conversations without cluttering the inbox with unmessaged address-book entries.
     */
    int upsertStorageContactsAndGroups(
        AccountState expected,
        List<SignalStorageService.StorageContact> contacts,
        List<SignalStorageService.StorageGroup> groups,
        long manifestVersion
    ) {
        synchronized (lock) {
            if (!matchesLinkedDevice(expected)) return 0;
            String selfAci = contactAci(expected.aci());
            Map<String, String> addresses = new LinkedHashMap<>();
            for (ChatRecord row : chats.values()) indexChat(addresses, row);
            int enrichedCount = 0;
            boolean dirty = false;

            if (contacts != null) {
                for (SignalStorageService.StorageContact c : contacts) {
                    if (c == null) continue;
                    String aci = contactAci(c.aci());
                    String e164 = (c.e164() != null && E164.matcher(c.e164().trim()).matches())
                        ? c.e164().trim()
                        : null;
                    byte[] pk = c.profileKey();
                    String pkB64 = (pk != null && pk.length == SignalProtoWire.PROFILE_KEY_BYTES)
                        ? Base64.getEncoder().encodeToString(pk)
                        : null;
                    if (aci != null) {
                        ContactDirectoryEntry prior = contactDirectory.get(aci);
                        boolean keyChanged = pkB64 != null && (prior == null || !pkB64.equals(prior.profileKeyBase64()));
                        String nextNumber = e164 != null ? e164 : (prior != null ? prior.number() : null);
                        DirectoryName nextName = DirectoryName.from(prior).withStorage(c);
                        String nextPk = pkB64 != null ? pkB64 : (prior != null ? prior.profileKeyBase64() : null);
                        ContactDirectoryEntry nextEntry = new ContactDirectoryEntry(
                            aci,
                            nextNumber,
                            nextName,
                            nextPk,
                            prior != null ? prior.thumbnail() : null,
                            prior != null ? prior.thumbnailSource() : null,
                            keyChanged ? 0L : (prior != null ? prior.profileFetchedAt() : 0L)
                        );
                        if (!nextEntry.equals(prior)
                            && (prior != null || nextNumber != null || nextName.text() != null || nextPk != null)) {
                            putDirectoryEntryLocked(nextEntry);
                            dirty = true;
                            enrichedCount += 1;
                        }
                        String chatKey = contactChatId(addresses, aci, e164);
                        ChatRecord chat = chatKey == null ? null : chats.get(chatKey);
                        if (chat != null && "direct".equals(chat.type())) {
                            boolean isSelf = aci.equals(selfAci);
                            boolean rawTitle = isRawIdentifierTitle(
                                chat.title(), chatKey, chat.aci(), chat.number(), aci, e164, null
                            );
                            boolean matchesPriorDir = prior != null && prior.displayName() != null
                                && prior.displayName().equals(chat.title());
                            String nextChatNum = e164 != null ? e164 : chat.number();
                            String nextTitle = chat.title();
                            if (isSelf && rawTitle) {
                                nextTitle = "Note to Self";
                            } else if (!isSelf && nextName.text() != null && (rawTitle || matchesPriorDir)) {
                                nextTitle = nextName.text();
                            } else if (!isSelf && matchesPriorDir && nextName.text() == null) {
                                nextTitle = nextChatNum != null ? nextChatNum : chatKey;
                            }
                            String nextChatAci = chat.aci() != null ? chat.aci() : aci;
                            StorageFlags seen = storageFlags.getOrDefault(chatKey, StorageFlags.NONE);
                            boolean nextBlocked = c.blocked() != seen.blocked() ? c.blocked() : chat.blocked();
                            boolean nextArchived = c.archived() != seen.archived() ? c.archived() : chat.archived();
                            if (c.blocked() != seen.blocked() || c.archived() != seen.archived()) {
                                storageFlags.put(chatKey, new StorageFlags(c.blocked(), c.archived()));
                                dirty = true;
                            }
                            if (!Objects.equals(nextTitle, chat.title())
                                || !Objects.equals(nextChatNum, chat.number())
                                || !Objects.equals(nextChatAci, chat.aci())
                                || nextBlocked != chat.blocked()
                                || nextArchived != chat.archived()) {
                                ChatRecord updatedChat = new ChatRecord(
                                    chat.id(), chat.type(), nextTitle, nextChatNum, nextChatAci,
                                    chat.lastMessage(), chat.lastMessageAt(), chat.unreadCount(),
                                    chat.pinned(), chat.muted(), nextArchived, nextBlocked,
                                    chat.disappearingSeconds(), chat.safetyState(), chat.memberIds(),
                                    chat.adminIds(), chat.adminOnly(), chat.description(),
                                    chat.inboxPosition(), chat.hasInboxPosition()
                                );
                                chats.put(chatKey, updatedChat);
                                indexChat(addresses, updatedChat);
                                dirty = true;
                            }
                        }
                    }
                }
            }

            if (groups != null) {
                for (SignalStorageService.StorageGroup g : groups) {
                    if (g == null || g.masterKey() == null || g.masterKey().length != GROUP_MASTER_KEY_BYTES) continue;
                    String chatId = "group:" + Base64.getUrlEncoder().withoutPadding().encodeToString(g.masterKey());
                    ChatRecord prior = chats.get(chatId);
                    if (prior != null && "group".equals(prior.type())) {
                        StorageFlags seen = storageFlags.getOrDefault(chatId, StorageFlags.NONE);
                        if (g.blocked() != seen.blocked() || g.archived() != seen.archived()) {
                            storageFlags.put(chatId, new StorageFlags(g.blocked(), g.archived()));
                            chats.put(chatId, copyChatWith(
                                prior, null, null, null,
                                g.archived() != seen.archived() ? g.archived() : null,
                                g.blocked() != seen.blocked() ? g.blocked() : null,
                                null, null, null, null, null, null, null
                            ));
                            dirty = true;
                        }
                    }
                }
            }

            if (manifestVersion > account.storageManifestVersion()) {
                account = new AccountState(
                    account.aci(), account.pni(), account.number(), account.deviceId(), account.deviceName(),
                    account.password(), account.profileKeyBase64(), account.aciRegistrationId(),
                    account.pniRegistrationId(), account.aciIdentityKeyPairBase64(),
                    account.pniIdentityKeyPairBase64(), account.lastSyncAt(),
                    account.storageKeyBase64(), manifestVersion
                );
                dirty = true;
            }
            if (dirty) {
                persistLocked();
                if (enrichedCount > 0) {
                    appendEventLocked("contacts_synced", null, null, System.currentTimeMillis());
                }
            }
            return enrichedCount;
        }
    }

    /**
     * Applies decrypted Groups V2 metadata (title, description, disappearing timer, members/admins, avatar)
     * and records every group member's {@code profileKey} into the encrypted contact directory.
     */
    boolean applyGroupV2Metadata(
        AccountState expected,
        SignalStorageService.GroupV2Details details,
        SignalThumbnail avatarThumbnail,
        boolean createIfMissing
    ) {
        if (details == null || details.masterKey() == null || details.masterKey().length != GROUP_MASTER_KEY_BYTES) {
            return false;
        }
        String chatId = "group:" + Base64.getUrlEncoder().withoutPadding().encodeToString(details.masterKey());
        synchronized (lock) {
            if (!matchesLinkedDevice(expected)) return false;
            String selfAci = contactAci(expected.aci());
            boolean dirty = false;
            boolean selfIsMember = false;
            List<String> memberIds = new ArrayList<>();
            List<String> adminIds = new ArrayList<>();
            for (SignalStorageService.GroupMemberInfo m : details.members()) {
                String memberAci = contactAci(m.aci());
                if (memberAci == null) continue;
                if (memberAci.equals(selfAci)) selfIsMember = true;
                if (!memberIds.contains(memberAci)) memberIds.add(memberAci);
                if (m.admin() && !adminIds.contains(memberAci)) adminIds.add(memberAci);
                byte[] pk = m.profileKey();
                if (pk != null && pk.length == SignalProtoWire.PROFILE_KEY_BYTES) {
                    String pkB64 = Base64.getEncoder().encodeToString(pk);
                    ContactDirectoryEntry priorDir = contactDirectory.get(memberAci);
                    boolean keyChanged = priorDir == null || !pkB64.equals(priorDir.profileKeyBase64());
                    if (keyChanged) {
                        putDirectoryEntryLocked(new ContactDirectoryEntry(
                            memberAci,
                            priorDir != null ? priorDir.number() : null,
                            DirectoryName.from(priorDir),
                            pkB64,
                            priorDir != null ? priorDir.thumbnail() : null,
                            priorDir != null ? priorDir.thumbnailSource() : null,
                            0L
                        ));
                        dirty = true;
                    }
                }
            }

            ChatRecord prior = chats.get(chatId);
            if (prior == null && (!createIfMissing || details.terminated() || !selfIsMember)) {
                if (dirty) persistLocked();
                return dirty;
            }
            if (prior != null && !"group".equals(prior.type())) {
                if (dirty) persistLocked();
                return dirty;
            }

            String cleanTitle = sanitizeGroupTitle(details.title());
            String finalTitle = cleanTitle != null
                ? cleanTitle
                : (prior != null && prior.title() != null && !prior.title().isBlank() ? prior.title() : "Signal Group");
            String finalDesc = details.description() == null
                ? (prior != null ? prior.description() : null)
                : (details.description().isEmpty() ? null : details.description());
            List<String> finalMembers = !memberIds.isEmpty()
                ? memberIds
                : (prior != null ? prior.memberIds() : List.of());
            List<String> finalAdmins = !adminIds.isEmpty()
                ? adminIds
                : (prior != null ? prior.adminIds() : List.of());

            ChatRecord next = new ChatRecord(
                chatId,
                "group",
                finalTitle,
                null,
                null,
                prior != null ? prior.lastMessage() : null,
                prior != null ? prior.lastMessageAt() : 0L,
                prior != null ? prior.unreadCount() : 0,
                prior != null && prior.pinned(),
                prior != null && prior.muted(),
                prior != null && prior.archived(),
                prior != null && prior.blocked(),
                Math.max(0, details.disappearingSeconds()),
                prior != null ? prior.safetyState() : "unverified",
                finalMembers,
                finalAdmins,
                details.announcementsOnly(),
                finalDesc,
                prior != null ? prior.inboxPosition() : 0,
                prior != null && prior.hasInboxPosition()
            );
            boolean chatChanged = !next.equals(prior);
            if (chatChanged) {
                chats.put(chatId, next);
                dirty = true;
            }
            if (avatarThumbnail != null && (thumbnails.containsKey(chatId) || thumbnails.size() < MAX_THUMBNAILS)) {
                SignalThumbnail existingThumb = thumbnails.get(chatId);
                if (existingThumb == null || !existingThumb.encoded.equals(avatarThumbnail.encoded)
                    || !THUMBNAIL_SOURCE_PROFILE.equals(thumbnailSources.get(chatId))) {
                    thumbnails.put(chatId, avatarThumbnail);
                    thumbnailSources.put(chatId, THUMBNAIL_SOURCE_PROFILE);
                    chatChanged = true;
                    dirty = true;
                }
            }
            if (dirty) {
                persistLocked();
                if (chatChanged) {
                    appendEventLocked("group_updated", chatId, null, System.currentTimeMillis());
                }
            }
            return dirty;
        }
    }

    /** Lists peer ACIs with stored 32-byte profile keys whose profile was never read, or not within {@code refreshTtlMs}. */
    List<ProfileRefreshCandidate> listProfileRefreshCandidates(
        AccountState expected,
        int maxCount,
        long refreshTtlMs,
        long nowMs
    ) {
        if (maxCount <= 0) return List.of();
        synchronized (lock) {
            if (!matchesLinkedDevice(expected)) return List.of();
            String selfAci = contactAci(expected.aci());
            Set<String> prioritizedAcis = new LinkedHashSet<>();
            for (ChatRecord chat : listChats(200)) {
                if ("direct".equals(chat.type())) {
                    String aci = contactAci(chat.aci() != null ? chat.aci() : chat.id());
                    if (aci != null && !aci.equals(selfAci)) prioritizedAcis.add(aci);
                } else if ("group".equals(chat.type())) {
                    for (String member : chat.memberIds()) {
                        String aci = contactAci(member);
                        if (aci != null && !aci.equals(selfAci)) prioritizedAcis.add(aci);
                    }
                }
            }
            for (String aci : contactDirectory.keySet()) {
                if (!aci.equals(selfAci)) prioritizedAcis.add(aci);
            }
            List<ProfileRefreshCandidate> out = new ArrayList<>();
            for (String aci : prioritizedAcis) {
                if (out.size() >= maxCount) break;
                ContactDirectoryEntry entry = contactDirectory.get(aci);
                if (entry == null || entry.profileKeyBase64() == null || entry.profileKeyBase64().isBlank()) continue;
                byte[] pk;
                try {
                    pk = Base64.getDecoder().decode(entry.profileKeyBase64());
                } catch (IllegalArgumentException invalid) {
                    continue;
                }
                if (pk.length != SignalProtoWire.PROFILE_KEY_BYTES) continue;
                boolean stale = entry.profileFetchedAt() <= 0L || (nowMs - entry.profileFetchedAt()) >= refreshTtlMs;
                if (stale) out.add(new ProfileRefreshCandidate(aci, pk, entry.profileFetchedAt()));
            }
            return out;
        }
    }

    /** Lists stored group master keys needing Groups V2 metadata (unnamed, sparse members, or missing avatar). */
    List<byte[]> listGroupRefreshCandidates(AccountState expected, int maxCount) {
        if (maxCount <= 0) return List.of();
        synchronized (lock) {
            if (!matchesLinkedDevice(expected)) return List.of();
            List<byte[]> urgent = new ArrayList<>();
            List<byte[]> secondary = new ArrayList<>();
            for (ChatRecord chat : listChats(200)) {
                if (!"group".equals(chat.type()) || chat.id() == null || !chat.id().startsWith("group:")) continue;
                byte[] masterKey;
                try {
                    masterKey = Base64.getUrlDecoder().decode(chat.id().substring("group:".length()));
                } catch (IllegalArgumentException invalid) {
                    continue;
                }
                if (masterKey.length != GROUP_MASTER_KEY_BYTES) continue;
                boolean unnamed = chat.title() == null || chat.title().isBlank() || "Signal Group".equals(chat.title());
                boolean sparseMembers = chat.memberIds().size() <= 1;
                boolean missingThumb = !thumbnails.containsKey(chat.id());
                if (unnamed || sparseMembers) {
                    urgent.add(masterKey);
                } else if (missingThumb) {
                    secondary.add(masterKey);
                }
            }
            List<byte[]> out = new ArrayList<>(Math.min(maxCount, urgent.size() + secondary.size()));
            for (byte[] key : urgent) {
                if (out.size() >= maxCount) break;
                out.add(key);
            }
            for (byte[] key : secondary) {
                if (out.size() >= maxCount) break;
                out.add(key);
            }
            return out;
        }
    }

    private static String normalizeBareAci(String rawAci) {
        if (rawAci == null) return null;
        String trimmed = rawAci.trim();
        if (trimmed.regionMatches(true, 0, "aci:", 0, 4)) {
            trimmed = trimmed.substring(4).trim();
        }
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static boolean isRawIdentifierTitle(
        String candidate,
        String chatId,
        String priorAci,
        String priorNumber,
        String incomingAci,
        String incomingNumber,
        String senderId
    ) {
        if (candidate == null) return true;
        String trimmed = candidate.trim();
        if (trimmed.isEmpty()) return true;
        if (SERVICE_LABEL.matcher(trimmed).matches() || E164.matcher(trimmed).matches()) return true;
        if (chatId != null && trimmed.equalsIgnoreCase(chatId.trim())) return true;
        if (priorAci != null && trimmed.equalsIgnoreCase(priorAci.trim())) return true;
        if (priorNumber != null && trimmed.equals(priorNumber.trim())) return true;
        if (incomingAci != null && trimmed.equalsIgnoreCase(incomingAci.trim())) return true;
        if (incomingNumber != null && trimmed.equals(incomingNumber.trim())) return true;
        if (senderId != null && trimmed.equalsIgnoreCase(senderId.trim())) return true;
        return false;
    }

    /** Refresh the persisted conversation list in the same write as an edit or removal. */
    private void updateSummaryLocked(MessageRecord before, MessageRecord after) {
        ChatRecord chat = chats.get(before.chatId());
        if (chat == null) return;
        boolean latest = chat.lastMessageAt() == before.timestamp();
        boolean retiredUnread = "inbound".equals(before.direction()) && !before.read() && after.read();
        if (!latest && !retiredUnread) return;
        chats.put(chat.id(), new ChatRecord(
            chat.id(), chat.type(), chat.title(), chat.number(), chat.aci(),
            latest ? formatMessagePreview(after) : chat.lastMessage(), chat.lastMessageAt(),
            retiredUnread ? Math.max(0, chat.unreadCount() - 1) : chat.unreadCount(),
            chat.pinned(), chat.muted(), chat.archived(), chat.blocked(), chat.disappearingSeconds(),
            chat.safetyState(), chat.memberIds(), chat.adminIds(), chat.adminOnly(), chat.description(),
            chat.inboxPosition(), chat.hasInboxPosition()
        ));
    }

    /** Applies an inbound or outbound emoji reaction to a stored message matching {@code targetTimestamp}. */
    public MessageRecord applyReaction(String chatId, long targetTimestamp, String author, String senderId, String emoji, boolean remove) {
        if (chatId == null || targetTimestamp <= 0L || senderId == null || senderId.isBlank()) return null;
        synchronized (lock) {
            MessageRecord target = mutableTarget(chatId, targetTimestamp, author);
            if (target == null) return null;
            List<MessageRecord> list = messagesByChat.get(chatId.trim());
            for (int i = 0; i < list.size(); i++) {
                MessageRecord m = list.get(i);
                if (m == target) {
                    Map<String, String> nextReactions = new LinkedHashMap<>(m.reactions());
                    if (remove || emoji == null || emoji.isBlank()) {
                        nextReactions.remove(senderId);
                    } else {
                        nextReactions.put(senderId, emoji);
                    }
                    MessageRecord updated = new MessageRecord(
                        m.id(), m.chatId(), m.senderId(), m.senderName(), m.direction(),
                        m.text(), m.timestamp(), m.read(), m.attachments(),
                        m.replyToTimestamp(), m.quoteText(), m.quoteAuthor(),
                        m.editedAt(), m.editCount(), m.deletedForEveryone(), m.deletedForMe(),
                        m.receiptStatus(), nextReactions, m.expiresInSeconds()
                    );
                    list.set(i, updated);
                    persistLocked();
                    appendEventLocked("reaction", chatId.trim(), m.id(), System.currentTimeMillis());
                    return updated;
                }
            }
            return null;
        }
    }

    /** Applies an edit to a stored message matching {@code targetTimestamp}. */
    public MessageRecord applyEdit(String chatId, long targetTimestamp, String author, String newText, long editedAt) {
        if (chatId == null || targetTimestamp <= 0L || newText == null) return null;
        synchronized (lock) {
            MessageRecord target = mutableTarget(chatId, targetTimestamp, author);
            if (target == null) return null;
            List<MessageRecord> list = messagesByChat.get(chatId.trim());
            for (int i = 0; i < list.size(); i++) {
                MessageRecord m = list.get(i);
                if (m == target) {
                    MessageRecord updated = new MessageRecord(
                        m.id(), m.chatId(), m.senderId(), m.senderName(), m.direction(),
                        newText, m.timestamp(), m.read(), m.attachments(),
                        m.replyToTimestamp(), m.quoteText(), m.quoteAuthor(),
                        editedAt > 0L ? editedAt : System.currentTimeMillis(),
                        m.editCount() + 1,
                        m.deletedForEveryone(), m.deletedForMe(),
                        m.receiptStatus(), m.reactions(), m.expiresInSeconds()
                    );
                    list.set(i, updated);
                    updateSummaryLocked(m, updated);
                    persistLocked();
                    appendEventLocked("edit", chatId.trim(), m.id(), updated.editedAt());
                    return updated;
                }
            }
            return null;
        }
    }

    /** Applies a local or remote delete to a stored message matching {@code targetTimestamp}. */
    public MessageRecord applyDelete(String chatId, long targetTimestamp, String author, boolean forEveryone) {
        if (chatId == null || targetTimestamp <= 0L) return null;
        synchronized (lock) {
            MessageRecord target = mutableTarget(chatId, targetTimestamp, author);
            if (target == null) return null;
            List<MessageRecord> list = messagesByChat.get(chatId.trim());
            for (int i = 0; i < list.size(); i++) {
                MessageRecord m = list.get(i);
                if (m == target) {
                    for (AttachmentRecord att : m.attachments()) {
                        attachmentsById.remove(att.id());
                        deleteAttachmentBlobQuietly(att.id());
                    }
                    MessageRecord updated = new MessageRecord(
                        m.id(), m.chatId(), m.senderId(), m.senderName(), m.direction(),
                        "", m.timestamp(), true, List.of(),
                        0L, null, null,
                        m.editedAt(), m.editCount(),
                        forEveryone || m.deletedForEveryone(),
                        !forEveryone || m.deletedForMe(),
                        m.receiptStatus(), Map.of(), m.expiresInSeconds()
                    );
                    list.set(i, updated);
                    updateSummaryLocked(m, updated);
                    persistLocked();
                    appendEventLocked("delete", chatId.trim(), m.id(), System.currentTimeMillis());
                    return updated;
                }
            }
            return null;
        }
    }

    /** Updates delivery/read receipt status on outbound messages sent to {@code chatId}. */
    public void applyReceipt(String chatId, List<Long> timestamps, String status) {
        if (chatId == null || timestamps == null || timestamps.isEmpty()) return;
        synchronized (lock) {
            List<MessageRecord> list = messagesByChat.get(chatId.trim());
            if (list == null) return;
            boolean changed = false;
            Set<Long> targetSet = new LinkedHashSet<>(timestamps);
            for (int i = 0; i < list.size(); i++) {
                MessageRecord m = list.get(i);
                if ("outbound".equals(m.direction())
                    && (targetSet.contains(m.timestamp()) || targetSet.contains(m.latestRevision()))) {
                    boolean nextRead = m.read() || "read".equals(status);
                    String nextStatus = "read".equals(m.receiptStatus()) ? "read" : status;
                    list.set(i, new MessageRecord(
                        m.id(), m.chatId(), m.senderId(), m.senderName(), m.direction(),
                        m.text(), m.timestamp(), nextRead, m.attachments(),
                        m.replyToTimestamp(), m.quoteText(), m.quoteAuthor(),
                        m.editedAt(), m.editCount(), m.deletedForEveryone(), m.deletedForMe(),
                        nextStatus, m.reactions(), m.expiresInSeconds()
                    ));
                    changed = true;
                }
            }
            if (changed) {
                persistLocked();
                appendEventLocked("receipt", chatId.trim(), null, System.currentTimeMillis());
            }
        }
    }

    /** A timestamp shared by two messages cannot safely identify a mutation target. */
    public MessageRecord findMessage(String chatId, long timestamp) {
        if (chatId == null || timestamp <= 0L) return null;
        synchronized (lock) {
            List<MessageRecord> list = messagesByChat.get(chatId.trim());
            if (list == null) return null;
            MessageRecord found = null;
            for (MessageRecord m : list) {
                if (m.timestamp() != timestamp && m.latestRevision() != timestamp) continue;
                if (found != null) return null;
                found = m;
            }
            return found;
        }
    }

    /** Returns the safety number verification state for {@code addressOrChatId} ({@code unverified|verified|changed}). */
    public String getSafetyState(String addressOrChatId) {
        if (addressOrChatId == null || addressOrChatId.isBlank()) return "unverified";
        synchronized (lock) {
            String key = addressOrChatId.trim();
            String direct = identityTrustStates.get(key);
            if (direct != null) return direct;
            ChatRecord chat = findChat(key);
            if (chat != null && chat.aci() != null && identityTrustStates.containsKey(chat.aci())) {
                return identityTrustStates.get(chat.aci());
            }
            return chat != null ? chat.safetyState() : "unverified";
        }
    }

    static String safetyWireState(String state) {
        if ("verified".equalsIgnoreCase(state)) return "Verified";
        if ("changed".equalsIgnoreCase(state)) return "Changed";
        return "Unverified";
    }

    /** Verification must still refer to the same linked account, chat and key that were displayed. */
    boolean markSafetyVerified(String chatId, String expectedPeer, IdentityKey reviewedKey) {
        synchronized (lock) {
            requireCurrent();
            ChatRecord chat = findChat(chatId);
            if (account == null || !account.isLinked() || chat == null || !"direct".equals(chat.type())) return false;
            String identityName = chat.aci() == null ? chatId : chat.aci();
            if (!identityName.equals(expectedPeer) || reviewedKey == null ||
                !Base64.getEncoder().encodeToString(reviewedKey.serialize()).equals(remoteIdentities.get(identityName))) {
                return false;
            }
            String prior = identityTrustStates.put(identityName, "verified");
            chats.put(chat.id(), copyChatWith(
                chat, null, null, null, null, null, null, null, "verified", null, null, null, null
            ));
            try {
                persistLocked();
            } catch (RuntimeException failed) {
                if (prior == null) identityTrustStates.remove(identityName);
                else identityTrustStates.put(identityName, prior);
                chats.put(chat.id(), chat);
                throw failed;
            }
            appendEventLocked("safety_verified", chat.id(), null, System.currentTimeMillis());
            return true;
        }
    }

    /** Returns persisted local profile settings. */
    public ProfileState profile() {
        synchronized (lock) {
            return profile;
        }
    }

    /** Updates persisted local profile settings. */
    public ProfileState saveProfile(String displayName, String about, String aboutEmoji, String username) {
        synchronized (lock) {
            profile = new ProfileState(
                displayName != null ? displayName : profile.displayName(),
                about != null ? about : profile.about(),
                aboutEmoji != null ? aboutEmoji : profile.aboutEmoji(),
                username != null ? username : profile.username()
            );
            persistLocked();
            return profile;
        }
    }

    /** Returns persisted privacy preferences. */
    public PrivacyState privacy() {
        synchronized (lock) {
            return privacy;
        }
    }

    /** Updates persisted privacy preferences. */
    public PrivacyState savePrivacy(
        Boolean readReceipts,
        Boolean typingIndicators,
        Boolean linkPreviews,
        Boolean sealedSender,
        Integer defaultDisappearingSeconds,
        String phoneNumberSharing
    ) {
        synchronized (lock) {
            privacy = new PrivacyState(
                readReceipts != null ? readReceipts : privacy.readReceipts(),
                typingIndicators != null ? typingIndicators : privacy.typingIndicators(),
                linkPreviews != null ? linkPreviews : privacy.linkPreviews(),
                sealedSender != null ? sealedSender : privacy.sealedSender(),
                defaultDisappearingSeconds != null ? Math.max(0, defaultDisappearingSeconds) : privacy.defaultDisappearingSeconds(),
                phoneNumberSharing != null && !phoneNumberSharing.isBlank() ? phoneNumberSharing : privacy.phoneNumberSharing()
            );
            persistLocked();
            return privacy;
        }
    }

    /** Appends a live inbound/state event to the in-memory ring buffer for {@code GET /events?after=<seq>}. */
    public void recordLiveEvent(String type, String chatId, String messageId, long timestamp, JSONObject extra) {
        synchronized (lock) {
            requireCurrent();
            appendEventLocked(type, chatId, messageId, timestamp, extra);
        }
    }

    /** Returns live events strictly after {@code afterSeq}, capped at {@code limit}, along with the latest sequence. */
    public JSONObject pollEvents(long afterSeq, int limit) throws JSONException {
        int max = Math.max(1, Math.min(limit, 200));
        JSONArray out = new JSONArray();
        long latestSeq;
        synchronized (lock) {
            requireCurrent();
            latestSeq = nextEventSeq - 1L;
            for (JSONObject ev : liveEvents) {
                if (ev.optLong("seq", 0L) > afterSeq) {
                    out.put(new JSONObject(ev.toString()));
                    if (out.length() >= max) break;
                }
            }
        }
        return new JSONObject()
            .put("ok", true)
            .put("after", afterSeq)
            .put("latestSeq", Math.max(0L, latestSeq))
            .put("events", out);
    }

    private void appendEventLocked(String type, String chatId, String messageId, long timestamp) {
        appendEventLocked(type, chatId, messageId, timestamp, null);
    }

    private void appendEventLocked(String type, String chatId, String messageId, long timestamp, JSONObject extra) {
        try {
            long seq = nextEventSeq++;
            JSONObject ev = new JSONObject()
                .put("seq", seq)
                .put("type", type)
                .put("chatId", chatId == null ? JSONObject.NULL : chatId)
                .put("messageId", messageId == null ? JSONObject.NULL : messageId)
                .put("timestamp", timestamp > 0L ? timestamp : System.currentTimeMillis());
            if ("safety_verified".equals(type) || "safety_changed".equals(type)) {
                ev.put("type", "safety").put("state", "safety_verified".equals(type) ? "Verified" : "Changed");
            }
            if (extra != null) {
                for (Iterator<String> it = extra.keys(); it.hasNext(); ) {
                    String k = it.next();
                    ev.put(k, extra.get(k));
                }
            }
            liveEvents.add(ev);
            if (liveEvents.size() > MAX_LIVE_EVENTS) {
                liveEvents.subList(0, liveEvents.size() - MAX_LIVE_EVENTS).clear();
            }
        } catch (JSONException ignored) {
        }
    }

    private static ChatRecord copyChatWith(
        ChatRecord prior,
        String title,
        Boolean pinned,
        Boolean muted,
        Boolean archived,
        Boolean blocked,
        Integer disappearingSeconds,
        Integer unreadCount,
        String safetyState,
        List<String> members,
        List<String> admins,
        Boolean adminOnly,
        String description
    ) {
        return new ChatRecord(
            prior.id(),
            prior.type(),
            title != null ? title : prior.title(),
            prior.number(),
            prior.aci(),
            prior.lastMessage(),
            prior.lastMessageAt(),
            unreadCount != null ? Math.max(0, unreadCount) : prior.unreadCount(),
            pinned != null ? pinned : prior.pinned(),
            muted != null ? muted : prior.muted(),
            archived != null ? archived : prior.archived(),
            blocked != null ? blocked : prior.blocked(),
            disappearingSeconds != null ? Math.max(0, disappearingSeconds) : prior.disappearingSeconds(),
            safetyState != null ? safetyState : prior.safetyState(),
            members != null ? members : prior.memberIds(),
            admins != null ? admins : prior.adminIds(),
            adminOnly != null ? adminOnly : prior.adminOnly(),
            description != null ? description : prior.description(),
            prior.inboxPosition(), prior.hasInboxPosition()
        );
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
            requireCurrent();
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
        if (first.voiceNote()) return "[Voice message]";
        String ct = first.contentType() == null ? "" : first.contentType().toLowerCase(Locale.ROOT);
        if (ct.startsWith("image/")) {
            return record.attachments().size() > 1 ? "[Photos]" : "[Photo]";
        }
        if (first.fileName() != null && !first.fileName().isBlank()) {
            return "[File: " + first.fileName() + "]";
        }
        return "[File]";
    }

    /** Resolve only an exact, current local group. Never manufacture a group for an unknown handle. */
    String resolveGroupHandle(String handle) {
        synchronized (lock) {
            requireCurrent();
            if (account == null || !account.isLinked() || !SignalGroupRoutes.handle(handle)) return null;
            String resolved = null;
            for (ChatRecord chat : chats.values()) {
                if (!"group".equals(chat.type()) || !SignalGroupRoutes.internal(chat.id())) continue;
                if (handle.equals(SignalGroupRoutes.publicId(account, chat.id()))) {
                    if (resolved != null) return null;
                    resolved = chat.id();
                }
            }
            return resolved;
        }
    }

    private static boolean groupKind(String kind) {
        return "group".equalsIgnoreCase(kind) || "GroupV2".equalsIgnoreCase(kind);
    }

    /** For the signed Signal app's final Binder reply only. The runtime and chat JSON stay image-free. */
    byte[] nativeChatList(AccountState expected, byte[] original) {
        if (original == null || original.length == 0 || original.length > 1024 * 1024) return original;
        try {
            JSONObject reply = new JSONObject(new String(original, java.nio.charset.StandardCharsets.UTF_8));
            JSONArray rows = reply.optJSONArray("chats");
            if (rows == null || rows.length() > 200 || !reply.optBoolean("ok", true)) return original;
            int budget = NATIVE_THUMBNAIL_BUDGET_BYTES;
            boolean changed = false;
            synchronized (lock) {
                boolean linked = matchesLinkedDevice(expected);
                Map<String, String> addresses = new LinkedHashMap<>();
                if (linked) {
                    for (ChatRecord chat : chats.values()) indexChat(addresses, chat);
                }
                String owner = linked ? contactAci(expected.aci()) : null;
                for (int i = 0; i < rows.length(); i++) {
                    JSONObject row = rows.optJSONObject(i);
                    if (row == null) continue;
                    if (row.remove("nativeUniqueDirectName") != null) changed = true;
                    if (row.remove("nativeContactThumbnail") != null) changed = true;
                    if (!linked) continue;
                    String id = row.optString("chat", row.optString("id", ""));
                    if (!id.equals(row.optString("id", id))) continue;
                    String kind = row.optString("kind", row.optString("type", "direct"));
                    boolean group = groupKind(kind);
                    if (group != groupKind(row.optString("type", kind))) continue;
                    String key = SignalGroupRoutes.handle(id) ? resolveGroupHandle(id) : id;
                    String identity = contactAci(id);
                    if (identity != null) {
                        // Sync keeps existing thread keys. Only alias a unique spelling of that same
                        // direct UUID, never a phone, display name, or group with a matching field.
                        key = addresses.get(identity);
                        if (group || !identity.equals(contactAci(key))) continue;
                    }
                    if (key == null) continue;
                    ChatRecord stored = chats.get(key);
                    if (stored == null || group != "group".equals(stored.type())) continue;
                    String storedAci = contactAci(stored.aci());
                    if (identity != null && (!"direct".equals(stored.type()) || !identity.equals(storedAci))) continue;
                    String aci = optNullableString(row, "aci");
                    if (aci != null && (storedAci == null || !storedAci.equals(contactAci(aci)))) continue;
                    String phone = optNullableString(row, "phone");
                    String number = optNullableString(row, "number");
                    if ((phone != null && !phone.equals(stored.number())) || (number != null && !number.equals(stored.number()))) continue;
                    if (identity != null && owner != null && !owner.equals(identity)
                        && ("direct".equalsIgnoreCase(kind) || "DirectChat".equalsIgnoreCase(kind)
                            || "DirectMessage".equalsIgnoreCase(kind))
                        && !stored.blocked() && !stored.archived() && !"changed".equalsIgnoreCase(getSafetyState(key))
                        && stored.title() != null && stored.title().equals(row.opt("title"))
                        && !isRawIdentifierTitle(stored.title(), key, storedAci, stored.number(), null, null, null)) {
                        row.put("nativeUniqueDirectName", true);
                        changed = true;
                    }
                    SignalThumbnail picture = thumbnails.get(key);
                    if (picture == null && !group && identity != null) {
                        ContactDirectoryEntry dirEntry = contactDirectory.get(identity);
                        if (dirEntry != null) picture = dirEntry.thumbnail();
                    }
                    if (picture == null || picture.encoded.length() > budget) continue;
                    row.put("nativeContactThumbnail", picture.encoded);
                    budget -= picture.encoded.length();
                    changed = true;
                }
                return changed ? reply.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8) : original;
            }
        } catch (JSONException | RuntimeException invalid) {
            return original;
        }
    }

    /** Returns chats sorted by most recent message descending, then inbox position, then title, capped at {@code limit}. */
    public List<ChatRecord> listChats(int limit) {
        synchronized (lock) {
            int max = Math.max(1, Math.min(limit, 200));
            List<ChatRecord> sorted = new ArrayList<>(chats.values());
            sorted.sort((a, b) -> {
                int tsCmp = Long.compare(b.lastMessageAt(), a.lastMessageAt());
                if (tsCmp != 0) return tsCmp;
                int posA = a.hasInboxPosition() ? a.inboxPosition() : Integer.MAX_VALUE;
                int posB = b.hasInboxPosition() ? b.inboxPosition() : Integer.MAX_VALUE;
                int posCmp = Integer.compare(posA, posB);
                if (posCmp != 0) return posCmp;
                String titleA = a.title() == null ? "" : a.title();
                String titleB = b.title() == null ? "" : b.title();
                return titleA.compareToIgnoreCase(titleB);
            });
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
        Map<String, String> resolvedSenders = new LinkedHashMap<>();
        synchronized (lock) {
            for (Map.Entry<String, List<MessageRecord>> entry : messagesByChat.entrySet()) {
                ChatRecord chat = chats.get(entry.getKey());
                String title = chat != null ? chat.title() : entry.getKey();
                titles.put(entry.getKey(), title);
                for (MessageRecord msg : entry.getValue()) {
                    String resolvedSender = msg.senderName();
                    if ("inbound".equals(msg.direction())
                        && isRawIdentifierTitle(resolvedSender, msg.chatId(), null, null, msg.senderId(), null, msg.senderId())) {
                        String lookedUp = resolveContactDisplayNameLocked(msg.senderId());
                        if (lookedUp != null) resolvedSender = lookedUp;
                    }
                    if (matchesSearchQuery(msg, resolvedSender, needle)) {
                        hits.add(msg);
                        resolvedSenders.put(msg.id(), resolvedSender);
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
                    .put("id", hit.timestamp())
                    .put("direction", hit.direction())
                    .put("messageId", hit.id())
                    .put("senderId", hit.senderId())
                    .put("senderName", resolvedSenders.getOrDefault(hit.id(), hit.senderName()))
                    .put("text", formatMessagePreview(hit))
                    .put("timestamp", hit.timestamp())
            );
        }
        return results;
    }

    private static boolean matchesSearchQuery(MessageRecord msg, String resolvedSenderName, String needle) {
        if (msg.text().toLowerCase(Locale.ROOT).contains(needle)
            || msg.senderName().toLowerCase(Locale.ROOT).contains(needle)
            || (resolvedSenderName != null && resolvedSenderName.toLowerCase(Locale.ROOT).contains(needle))) {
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

    /** Old network callbacks must never overwrite a replacement engine's state. */
    void retire() {
        synchronized (lock) {
            retired = true;
        }
    }

    private void requireCurrent() {
        if (retired) throw new IllegalStateException("Signal store retired");
        if (isStoreLocked()) throw new IllegalStateException("STORE_LOCKED: refusing to access unreadable Signal store");
    }

    /** Permanently wipes all Signal credentials, protocol keys, sessions, chats, and encrypted store files. */
    public void wipe() {
        synchronized (lock) {
            requireCurrent();
            try {
                Path blobsDir = attachmentsDir();
                if (!Files.notExists(blobsDir)) {
                    try (var stream = Files.walk(blobsDir)) {
                        var paths = stream.sorted(Comparator.reverseOrder()).iterator();
                        while (paths.hasNext()) Files.deleteIfExists(paths.next());
                    }
                }
                Files.deleteIfExists(storeFile);
                if (keyAlias != null) {
                    KeyStore ks = KeyStore.getInstance(KEYSTORE_PROVIDER);
                    ks.load(null);
                    ks.deleteEntry(keyAlias);
                    cipherEngine = null;
                }
            } catch (GeneralSecurityException | IOException failed) {
                throw new IllegalStateException("Could not clear Signal state", failed);
            }
            account = null;
            profile = new ProfileState(null, null, null, null);
            privacy = PrivacyState.defaults();
            nextPreKeyId = 1;
            remoteIdentities.clear();
            identityTrustStates.clear();
            sessions.clear();
            preKeys.clear();
            signedPreKeys.clear();
            kyberPreKeys.clear();
            lastResortKyberPreKeyIds.clear();
            kyberUsedBaseKeys.clear();
            senderKeys.clear();
            chats.clear();
            thumbnails.clear();
            thumbnailSources.clear();
            storageFlags.clear();
            contactDirectory.clear();
            messagesByChat.clear();
            attachmentsById.clear();
            liveEvents.clear();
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
            String key = identityKeyName(address);
            String encoded = Base64.getEncoder().encodeToString(identityKey.serialize());
            String prior = remoteIdentities.put(key, encoded);
            boolean replaced = prior != null && !prior.equals(encoded);
            if (replaced) {
                identityTrustStates.put(key, "changed");
                ChatRecord chat = findChat(key);
                if (chat != null) {
                    chats.put(chat.id(), copyChatWith(
                        chat, null, null, null, null, null, null, null, "changed", null, null, null, null
                    ));
                }
                appendEventLocked("safety_changed", chat != null ? chat.id() : key, null, System.currentTimeMillis());
            }
            persistLocked();
            return replaced
                ? IdentityKeyStore.IdentityChange.REPLACED_EXISTING
                : IdentityKeyStore.IdentityChange.NEW_OR_UNCHANGED;
        }
    }

    @Override public boolean isTrustedIdentity(
        SignalProtocolAddress address,
        IdentityKey identityKey,
        IdentityKeyStore.Direction direction
    ) {
        synchronized (lock) {
            String key = identityKeyName(address);
            String stored = remoteIdentities.get(key);
            String encoded = Base64.getEncoder().encodeToString(identityKey.serialize());
            if (direction == IdentityKeyStore.Direction.RECEIVING) {
                // Signal-Android trust model: never drop incoming messages on key change; record changed state instead.
                if (stored != null && !stored.equals(encoded)) {
                    identityTrustStates.put(key, "changed");
                }
                return true;
            }
            if (stored == null) return true;
            if ("changed".equals(identityTrustStates.get(key))) {
                return false;
            }
            return stored.equals(encoded);
        }
    }

    @Override public IdentityKey getIdentity(SignalProtocolAddress address) {
        synchronized (lock) {
            String encoded = remoteIdentities.get(identityKeyName(address));
            if (encoded == null) return null;
            try {
                return new IdentityKey(Base64.getDecoder().decode(encoded));
            } catch (InvalidKeyException invalid) {
                return null;
            }
        }
    }

    /** Returns the stored remote IdentityKey for an ACI/address name, or null if unknown. */
    public IdentityKey getIdentityByName(String name) {
        if (name == null || name.isBlank()) return null;
        synchronized (lock) {
            String encoded = remoteIdentities.get(name.trim());
            if (encoded == null) return null;
            try {
                return new IdentityKey(Base64.getDecoder().decode(encoded));
            } catch (InvalidKeyException invalid) {
                return null;
            }
        }
    }

    private static String identityKeyName(SignalProtocolAddress address) {
        return address.getName();
    }

    @Override public SessionRecord loadSession(SignalProtocolAddress address) {
        return loadSessionAt(addressKey(address));
    }

    private SessionRecord loadSessionAt(String key) {
        synchronized (lock) {
            String encoded = sessions.get(key);
            if (encoded == null) return new SessionRecord();
            try {
                return new SessionRecord(Base64.getDecoder().decode(encoded));
            } catch (InvalidMessageException invalid) {
                return new SessionRecord();
            }
        }
    }

    @Override public List<SessionRecord> loadExistingSessions(List<SignalProtocolAddress> addresses) throws NoSessionException {
        return loadExistingSessions("", addresses);
    }

    private List<SessionRecord> loadExistingSessions(String prefix, List<SignalProtocolAddress> addresses) throws NoSessionException {
        synchronized (lock) {
            List<SessionRecord> out = new ArrayList<>(addresses.size());
            for (SignalProtocolAddress address : addresses) {
                String encoded = sessions.get(prefix + addressKey(address));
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
        List<Integer> devices = getAllDeviceSessionIds(name);
        devices.remove(Integer.valueOf(1));
        return devices;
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
        storeSessionAt(addressKey(address), record);
    }

    private void storeSessionAt(String key, SessionRecord record) {
        synchronized (lock) {
            sessions.put(key, Base64.getEncoder().encodeToString(record.serialize()));
            persistLocked();
        }
    }

    @Override public boolean containsSession(SignalProtocolAddress address) {
        synchronized (lock) {
            return sessions.containsKey(addressKey(address));
        }
    }

    @Override public void deleteSession(SignalProtocolAddress address) {
        deleteSessionAt(addressKey(address));
    }

    private void deleteSessionAt(String key) {
        synchronized (lock) {
            if (sessions.remove(key) != null) {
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
            while (kyberUsedBaseKeys.size() > MAX_KYBER_USED_BASE_KEYS) {
                Iterator<String> oldest = kyberUsedBaseKeys.keySet().iterator();
                if (!oldest.hasNext()) break;
                oldest.next();
                oldest.remove();
            }
            if (!lastResortKyberPreKeyIds.contains(kyberPreKeyId)) {
                kyberPreKeys.remove(kyberPreKeyId);
            }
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

    private static final String PNI_SESSION_PREFIX = "pni|";

    private void separateUnscopedSessionsLocked() {
        if (sessions.isEmpty() || account == null || account.pniIdentityKeyPairBase64() == null || account.aciIdentityKeyPairBase64() == null) return;
        IdentityKey pni;
        try {
            pni = new IdentityKeyPair(Base64.getDecoder().decode(account.pniIdentityKeyPairBase64())).getPublicKey();
            IdentityKey aci = new IdentityKeyPair(Base64.getDecoder().decode(account.aciIdentityKeyPairBase64())).getPublicKey();
            if (pni.equals(aci)) return;
        } catch (InvalidKeyException | IllegalArgumentException invalid) {
            return;
        }
        for (String key : new ArrayList<>(sessions.keySet())) {
            if (key.startsWith(PNI_SESSION_PREFIX)) continue;
            String encoded = sessions.get(key);
            try {
                SessionRecord record = new SessionRecord(Base64.getDecoder().decode(encoded));
                if (!pni.equals(record.getLocalIdentityKey())) continue;
                sessions.putIfAbsent(PNI_SESSION_PREFIX + key, encoded);
                sessions.remove(key);
            } catch (NoSessionException | InvalidMessageException | IllegalArgumentException invalid) {
                continue;
            }
        }
    }

    /** Repairs a reversed SessionBuilder self slot using only the authenticated local account key. */
    private void repairMisaddressedSelfSessionLocked() {
        if (account == null || !account.isLinked() || account.aciRegistrationId() <= 0) return;
        String self = normalizeBareAci(account.aci());
        if (self == null) return;
        try {
            String aci = UUID.fromString(self).toString();
            if (!aci.equalsIgnoreCase(self) || identityTrustStates.containsKey(aci)
                || !"unverified".equals(getSafetyState(aci))) return;
            String slot = aci + "." + account.deviceId();
            String encoded = sessions.get(slot);
            String stored = remoteIdentities.get(aci);
            if (encoded == null || stored == null) return;
            String prefix = aci + ".";
            for (String key : sessions.keySet()) {
                if ((key.startsWith(prefix) && !key.equals(slot)) || key.startsWith(PNI_SESSION_PREFIX + prefix)) return;
            }
            IdentityKey own = new IdentityKeyPair(Base64.getDecoder().decode(account.aciIdentityKeyPairBase64())).getPublicKey();
            SessionRecord session = new SessionRecord(Base64.getDecoder().decode(encoded));
            IdentityKey peer = session.getRemoteIdentityKey();
            if (peer == null || own.equals(peer) || !own.equals(session.getLocalIdentityKey())
                || session.getLocalRegistrationId() != account.aciRegistrationId()
                || !stored.equals(Base64.getEncoder().encodeToString(peer.serialize()))) return;

            remoteIdentities.put(aci, Base64.getEncoder().encodeToString(own.serialize()));
            sessions.remove(slot);
        } catch (InvalidKeyException | NoSessionException | InvalidMessageException | IllegalArgumentException invalid) {
            return;
        }
    }

    private void loadFromDisk() {
        synchronized (lock) {
            if (Files.notExists(storeFile)) return;
            try {
                if (!Files.isRegularFile(storeFile)) throw new IOException("Invalid Signal store");
                byte[] encrypted = Files.readAllBytes(storeFile);
                byte[] plaintext = cipherLocked().decrypt(encrypted);
                JSONObject root = new JSONObject(new String(plaintext, StandardCharsets.UTF_8));
                readAccount(root.optJSONObject("account"));
                readProfile(root.optJSONObject("profile"));
                readPrivacy(root.optJSONObject("privacy"));
                readRemoteIdentities(root.optJSONObject("remoteIdentities"));
                readStringMap(root.optJSONObject("identityTrustStates"), identityTrustStates);
                readStringMap(root.optJSONObject("sessions"), sessions);
                separateUnscopedSessionsLocked();
                readIntMap(root.optJSONObject("preKeys"), preKeys);
                readIntMap(root.optJSONObject("signedPreKeys"), signedPreKeys);
                readIntMap(root.optJSONObject("kyberPreKeys"), kyberPreKeys);
                readIntSet(root.optJSONArray("lastResortKyberPreKeyIds"), lastResortKyberPreKeyIds);
                readStringMap(root.optJSONObject("kyberUsedBaseKeys"), kyberUsedBaseKeys);
                readStringMap(root.optJSONObject("senderKeys"), senderKeys);
                readChats(root.optJSONArray("chats"));
                readContactDirectory(root.optJSONArray("contactDirectory"));
                repairMisaddressedSelfSessionLocked();
                readMessages(root.optJSONObject("messagesByChat"));
                int maxExisting = 0;
                for (Integer id : preKeys.keySet()) maxExisting = Math.max(maxExisting, id);
                for (Integer id : signedPreKeys.keySet()) maxExisting = Math.max(maxExisting, id);
                for (Integer id : kyberPreKeys.keySet()) maxExisting = Math.max(maxExisting, id);
                nextPreKeyId = Math.max(root.optInt("nextPreKeyId", 1), maxExisting + 1);
            } catch (Exception failed) {
                // Fail closed: never overwrite an existing encrypted store if initial load fails.
                storeLockError = failed.getClass().getSimpleName();
            }
        }
    }

    private void persistLocked() {
        requireCurrent();
        try {
            JSONObject root = new JSONObject();
            if (account != null) {
                root.put("account", writeAccount(account));
            }
            root.put("profile", profile.toJson());
            root.put("privacy", privacy.toJson());
            root.put("nextPreKeyId", nextPreKeyId);
            root.put("remoteIdentities", new JSONObject(remoteIdentities));
            root.put("identityTrustStates", new JSONObject(identityTrustStates));
            root.put("sessions", new JSONObject(sessions));
            root.put("preKeys", writeIntMap(preKeys));
            root.put("signedPreKeys", writeIntMap(signedPreKeys));
            root.put("kyberPreKeys", writeIntMap(kyberPreKeys));
            JSONArray lastResortArr = new JSONArray();
            for (Integer id : lastResortKyberPreKeyIds) lastResortArr.put(id);
            root.put("lastResortKyberPreKeyIds", lastResortArr);
            root.put("kyberUsedBaseKeys", new JSONObject(kyberUsedBaseKeys));
            root.put("senderKeys", new JSONObject(senderKeys));
            JSONArray chatsArr = new JSONArray();
            for (ChatRecord chat : chats.values()) {
                // Older stores used zero for missing. Persist the distinction privately, leaving broker JSON alone.
                JSONObject stored = chat.toJson();
                if (chat.inboxPosition() == 0 && chat.hasInboxPosition()) stored.put("explicitInboxZero", true);
                StorageFlags seen = storageFlags.getOrDefault(chat.id(), StorageFlags.NONE);
                if (seen.blocked()) stored.put("storageBlocked", true);
                if (seen.archived()) stored.put("storageArchived", true);
                SignalThumbnail image = thumbnails.get(chat.id());
                if (image != null) {
                    stored.put("contactThumbnail", image.encoded);
                    String source = thumbnailSources.get(chat.id());
                    if (source != null && !source.isBlank()) stored.put("contactThumbnailSource", source);
                }
                chatsArr.put(stored);
            }
            root.put("chats", chatsArr);
            if (!contactDirectory.isEmpty()) {
                JSONArray dirArr = new JSONArray();
                for (ContactDirectoryEntry entry : contactDirectory.values()) {
                    JSONObject item = new JSONObject().put("aci", entry.aci());
                    if (entry.number() != null) item.put("number", entry.number());
                    if (entry.displayName() != null) {
                        item.put("displayName", entry.displayName());
                        item.put("nameSource", entry.name().source().name());
                    }
                    if (entry.profileKeyBase64() != null) item.put("profileKeyBase64", entry.profileKeyBase64());
                    if (entry.thumbnail() != null) {
                        item.put("thumbnail", entry.thumbnail().encoded);
                        if (entry.thumbnailSource() != null) item.put("thumbnailSource", entry.thumbnailSource());
                    }
                    if (entry.profileFetchedAt() > 0L) item.put("profileFetchedAt", entry.profileFetchedAt());
                    dirArr.put(item);
                }
                root.put("contactDirectory", dirArr);
            }
            JSONObject msgRoot = new JSONObject();
            for (Map.Entry<String, List<MessageRecord>> entry : messagesByChat.entrySet()) {
                JSONArray arr = new JSONArray();
                for (MessageRecord msg : entry.getValue()) {
                    arr.put(msg.toStorageJson());
                }
                msgRoot.put(entry.getKey(), arr);
            }
            root.put("messagesByChat", msgRoot);
            byte[] encrypted = cipherLocked().encrypt(root.toString().getBytes(StandardCharsets.UTF_8));
            writePrivateBytes(storeFile, encrypted);
        } catch (JSONException | GeneralSecurityException | IOException failed) {
            throw new IllegalStateException("Failed to persist encrypted Signal store", failed);
        }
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
            obj.optLong("lastSyncAt", 0L),
            optNullableString(obj, "storageKeyBase64"),
            Math.max(0L, obj.optLong("storageManifestVersion", 0L))
        );
    }

    private static JSONObject writeAccount(AccountState state) throws JSONException {
        JSONObject out = new JSONObject()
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
        if (state.storageKeyBase64() != null && !state.storageKeyBase64().isBlank()) {
            out.put("storageKeyBase64", state.storageKeyBase64());
        }
        if (state.storageManifestVersion() > 0L) {
            out.put("storageManifestVersion", state.storageManifestVersion());
        }
        return out;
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

    private void readProfile(JSONObject obj) {
        if (obj == null) return;
        profile = new ProfileState(
            optNullableString(obj, "displayName"),
            optNullableString(obj, "about"),
            optNullableString(obj, "aboutEmoji"),
            optNullableString(obj, "username")
        );
    }

    private void readPrivacy(JSONObject obj) {
        if (obj == null) return;
        privacy = new PrivacyState(
            obj.optBoolean("readReceipts", true),
            obj.optBoolean("typingIndicators", true),
            obj.optBoolean("linkPreviews", false),
            obj.optBoolean("sealedSender", true),
            Math.max(0, obj.optInt("defaultDisappearingSeconds", 0)),
            obj.optString("phoneNumberSharing", "contacts")
        );
    }

    private void readRemoteIdentities(JSONObject obj) {
        if (obj == null) return;
        for (Iterator<String> keys = obj.keys(); keys.hasNext(); ) {
            String rawKey = keys.next();
            String val = obj.optString(rawKey, null);
            if (val == null) continue;
            // Normalize "<name>.<deviceId>" keys to account-level "<name>" keys.
            int dot = rawKey.lastIndexOf('.');
            String normalized = rawKey;
            if (dot > 0 && dot + 1 < rawKey.length()) {
                boolean allDigits = true;
                for (int i = dot + 1; i < rawKey.length(); i++) {
                    if (!Character.isDigit(rawKey.charAt(i))) {
                        allDigits = false;
                        break;
                    }
                }
                if (allDigits) {
                    normalized = rawKey.substring(0, dot);
                }
            }
            remoteIdentities.put(normalized, val);
        }
    }

    private static void readIntSet(JSONArray arr, Set<Integer> target) {
        if (arr == null) return;
        for (int i = 0; i < arr.length(); i++) {
            int val = arr.optInt(i, -1);
            if (val > 0) target.add(val);
        }
    }

    private static List<String> readStringList(JSONArray arr) {
        if (arr == null) return List.of();
        List<String> out = new ArrayList<>(arr.length());
        for (int i = 0; i < arr.length(); i++) {
            String v = arr.optString(i, "").trim();
            if (!v.isEmpty()) out.add(v);
        }
        return out;
    }

    private void readChats(JSONArray arr) {
        if (arr == null) return;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject obj = arr.optJSONObject(i);
            if (obj == null) continue;
            String id = obj.optString("id", "");
            if (id.isEmpty()) continue;
            SignalThumbnail image = SignalThumbnail.stored(obj.optString("contactThumbnail", null));
            if (image != null && thumbnails.size() < MAX_THUMBNAILS) {
                thumbnails.put(id, image);
                String src = optNullableString(obj, "contactThumbnailSource");
                thumbnailSources.put(id, THUMBNAIL_SOURCE_PROFILE.equals(src) ? THUMBNAIL_SOURCE_PROFILE : THUMBNAIL_SOURCE_SYNC);
            }
            storageFlags.put(id, new StorageFlags(obj.optBoolean("storageBlocked", false), obj.optBoolean("storageArchived", false)));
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
                    obj.optInt("unreadCount", 0),
                    obj.optBoolean("pinned", false),
                    obj.optBoolean("muted", false),
                    obj.optBoolean("archived", false),
                    obj.optBoolean("blocked", false),
                    Math.max(0, obj.optInt("disappearingSeconds", 0)),
                    obj.optString("safetyState", "unverified"),
                    readStringList(obj.optJSONArray("members")),
                    readStringList(obj.optJSONArray("admins")),
                    obj.optBoolean("adminOnly", false),
                    optNullableString(obj, "description"),
                    obj.optInt("inboxPosition", 0),
                    obj.optBoolean("explicitInboxZero", false)
                )
            );
        }
    }

    private void readContactDirectory(JSONArray arr) {
        if (arr == null) return;
        int thumbCount = 0;
        for (int i = 0; i < arr.length() && contactDirectory.size() < MAX_CONTACT_DIRECTORY; i++) {
            JSONObject obj = arr.optJSONObject(i);
            if (obj == null) continue;
            String aci = contactAci(optNullableString(obj, "aci"));
            if (aci == null) continue;
            String number = optNullableString(obj, "number");
            if (number != null && !E164.matcher(number).matches()) number = null;
            DirectoryName name = DirectoryName.read(obj);
            String pkB64 = optNullableString(obj, "profileKeyBase64");
            if (pkB64 != null) {
                try {
                    if (Base64.getDecoder().decode(pkB64).length != SignalProtoWire.PROFILE_KEY_BYTES) pkB64 = null;
                } catch (IllegalArgumentException invalid) {
                    pkB64 = null;
                }
            }
            SignalThumbnail thumb = SignalThumbnail.stored(optNullableString(obj, "thumbnail"));
            String thumbSource = null;
            if (thumb != null) {
                if (thumbCount < MAX_DIRECTORY_THUMBNAILS) {
                    thumbCount += 1;
                    String rawSource = optNullableString(obj, "thumbnailSource");
                    thumbSource = THUMBNAIL_SOURCE_SYNC.equals(rawSource) ? THUMBNAIL_SOURCE_SYNC : THUMBNAIL_SOURCE_PROFILE;
                } else {
                    thumb = null;
                }
            }
            long fetchedAt = Math.max(0L, obj.optLong("profileFetchedAt", 0L));
            contactDirectory.put(aci, new ContactDirectoryEntry(aci, number, name, pkB64, thumb, thumbSource, fetchedAt));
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
                Map<String, String> reactions = new LinkedHashMap<>();
                readStringMap(item.optJSONObject("reactions"), reactions);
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
                        attachments,
                        item.optLong("replyToTimestamp", 0L),
                        optNullableString(item, "quoteText"),
                        optNullableString(item, "quoteAuthor"),
                        item.optLong("editedAt", 0L),
                        item.optInt("editCount", 0),
                        item.optBoolean("deletedForEveryone", false),
                        item.optBoolean("deletedForMe", false),
                        optNullableString(item, "receiptStatus"),
                        reactions,
                        Math.max(0, item.optInt("expiresInSeconds", 0))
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
        try {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException fallback) {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static final class PniProtocolStoreView implements SignalProtocolStore {
        private final SignalEncryptedStore delegate;

        PniProtocolStoreView(SignalEncryptedStore delegate) {
            this.delegate = delegate;
        }

        @Override public IdentityKeyPair getIdentityKeyPair() {
            synchronized (delegate.lock) {
                if (delegate.account == null || delegate.account.pniIdentityKeyPairBase64() == null) {
                    return delegate.getIdentityKeyPair();
                }
                try {
                    return new IdentityKeyPair(Base64.getDecoder().decode(delegate.account.pniIdentityKeyPairBase64()));
                } catch (InvalidKeyException invalid) {
                    throw new IllegalStateException("Stored Signal PNI identity key pair is corrupt", invalid);
                }
            }
        }

        @Override public int getLocalRegistrationId() {
            synchronized (delegate.lock) {
                if (delegate.account == null) return 0;
                return delegate.account.pniRegistrationId() > 0
                    ? delegate.account.pniRegistrationId()
                    : delegate.account.aciRegistrationId();
            }
        }

        @Override public IdentityKeyStore.IdentityChange saveIdentity(SignalProtocolAddress address, IdentityKey identityKey) {
            return delegate.saveIdentity(address, identityKey);
        }

        @Override public boolean isTrustedIdentity(SignalProtocolAddress address, IdentityKey identityKey, IdentityKeyStore.Direction direction) {
            return delegate.isTrustedIdentity(address, identityKey, direction);
        }

        @Override public IdentityKey getIdentity(SignalProtocolAddress address) {
            return delegate.getIdentity(address);
        }

        @Override public SessionRecord loadSession(SignalProtocolAddress address) {
            return delegate.loadSessionAt(PNI_SESSION_PREFIX + addressKey(address));
        }

        @Override public List<SessionRecord> loadExistingSessions(List<SignalProtocolAddress> addresses) throws NoSessionException {
            return delegate.loadExistingSessions(PNI_SESSION_PREFIX, addresses);
        }

        @Override public List<Integer> getSubDeviceSessions(String name) {
            return delegate.getSubDeviceSessions(PNI_SESSION_PREFIX + name);
        }

        @Override public void storeSession(SignalProtocolAddress address, SessionRecord record) {
            delegate.storeSessionAt(PNI_SESSION_PREFIX + addressKey(address), record);
        }

        @Override public boolean containsSession(SignalProtocolAddress address) {
            synchronized (delegate.lock) {
                return delegate.sessions.containsKey(PNI_SESSION_PREFIX + addressKey(address));
            }
        }

        @Override public void deleteSession(SignalProtocolAddress address) {
            delegate.deleteSessionAt(PNI_SESSION_PREFIX + addressKey(address));
        }

        @Override public void deleteAllSessions(String name) {
            delegate.deleteAllSessions(PNI_SESSION_PREFIX + name);
        }

        @Override public PreKeyRecord loadPreKey(int preKeyId) throws InvalidKeyIdException {
            return delegate.loadPreKey(preKeyId);
        }

        @Override public void storePreKey(int preKeyId, PreKeyRecord record) {
            delegate.storePreKey(preKeyId, record);
        }

        @Override public boolean containsPreKey(int preKeyId) {
            return delegate.containsPreKey(preKeyId);
        }

        @Override public void removePreKey(int preKeyId) {
            delegate.removePreKey(preKeyId);
        }

        @Override public SignedPreKeyRecord loadSignedPreKey(int signedPreKeyId) throws InvalidKeyIdException {
            return delegate.loadSignedPreKey(signedPreKeyId);
        }

        @Override public List<SignedPreKeyRecord> loadSignedPreKeys() {
            return delegate.loadSignedPreKeys();
        }

        @Override public void storeSignedPreKey(int signedPreKeyId, SignedPreKeyRecord record) {
            delegate.storeSignedPreKey(signedPreKeyId, record);
        }

        @Override public boolean containsSignedPreKey(int signedPreKeyId) {
            return delegate.containsSignedPreKey(signedPreKeyId);
        }

        @Override public void removeSignedPreKey(int signedPreKeyId) {
            delegate.removeSignedPreKey(signedPreKeyId);
        }

        @Override public KyberPreKeyRecord loadKyberPreKey(int kyberPreKeyId) throws InvalidKeyIdException {
            return delegate.loadKyberPreKey(kyberPreKeyId);
        }

        @Override public List<KyberPreKeyRecord> loadKyberPreKeys() {
            return delegate.loadKyberPreKeys();
        }

        @Override public void storeKyberPreKey(int kyberPreKeyId, KyberPreKeyRecord record) {
            delegate.storeKyberPreKey(kyberPreKeyId, record);
        }

        @Override public boolean containsKyberPreKey(int kyberPreKeyId) {
            return delegate.containsKyberPreKey(kyberPreKeyId);
        }

        @Override public void markKyberPreKeyUsed(int kyberPreKeyId, int signedPreKeyId, ECPublicKey baseKey)
            throws ReusedBaseKeyException {
            delegate.markKyberPreKeyUsed(kyberPreKeyId, signedPreKeyId, baseKey);
        }

        @Override public void storeSenderKey(SignalProtocolAddress sender, UUID distributionId, SenderKeyRecord record) {
            delegate.storeSenderKey(sender, distributionId, record);
        }

        @Override public SenderKeyRecord loadSenderKey(SignalProtocolAddress sender, UUID distributionId) {
            return delegate.loadSenderKey(sender, distributionId);
        }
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
