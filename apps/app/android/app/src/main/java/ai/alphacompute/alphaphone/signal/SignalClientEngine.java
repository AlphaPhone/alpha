package ai.alphacompute.alphaphone.signal;

import android.content.Context;
import android.util.Log;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.UnaryOperator;
import kotlin.Pair;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.signal.libsignal.metadata.SealedSessionCipher;
import org.signal.libsignal.metadata.certificate.CertificateValidator;
import org.signal.libsignal.net.AuthDevicesService;
import org.signal.libsignal.net.AuthKeysService;
import org.signal.libsignal.net.AuthMessagesService;
import org.signal.libsignal.net.AuthProfilesService;
import org.signal.libsignal.net.AuthenticatedChatConnection;
import org.signal.libsignal.net.AvatarCdnUrlValidationConfig;
import org.signal.libsignal.net.ChatConnection;
import org.signal.libsignal.net.ChatConnectionListener;
import org.signal.libsignal.net.ChatServiceException;
import org.signal.libsignal.net.DeviceDeregisteredException;
import org.signal.libsignal.net.DeviceSpecifier;
import org.signal.libsignal.net.FetchedProfile;
import org.signal.libsignal.net.LinkedDevice;
import org.signal.libsignal.net.MismatchedDeviceException;
import org.signal.libsignal.net.Network;
import org.signal.libsignal.net.PreKeyCounts;
import org.signal.libsignal.net.Profile;
import org.signal.libsignal.net.ProvisioningConnection;
import org.signal.libsignal.net.ProvisioningConnectionListener;
import org.signal.libsignal.net.PublicEcPreKey;
import org.signal.libsignal.net.PublicKemPreKey;
import org.signal.libsignal.net.PublicSignedEcPreKey;
import org.signal.libsignal.net.RequestResult;
import org.signal.libsignal.net.SingleOutboundMessage;
import org.signal.libsignal.net.UnauthenticatedChatConnection;
import org.signal.libsignal.protocol.IdentityKey;
import org.signal.libsignal.protocol.IdentityKeyPair;
import org.signal.libsignal.protocol.InvalidKeyException;
import org.signal.libsignal.protocol.ServiceId;
import org.signal.libsignal.protocol.SessionBuilder;
import org.signal.libsignal.protocol.SessionCipher;
import org.signal.libsignal.protocol.SignalProtocolAddress;
import org.signal.libsignal.protocol.UntrustedIdentityException;
import org.signal.libsignal.protocol.ecc.ECKeyPair;
import org.signal.libsignal.protocol.ecc.ECPrivateKey;
import org.signal.libsignal.protocol.ecc.ECPublicKey;
import org.signal.libsignal.protocol.fingerprint.Fingerprint;
import org.signal.libsignal.protocol.fingerprint.NumericFingerprintGenerator;
import org.signal.libsignal.protocol.groups.GroupSessionBuilder;
import org.signal.libsignal.protocol.kem.KEMKeyPair;
import org.signal.libsignal.protocol.kem.KEMKeyType;
import org.signal.libsignal.protocol.message.CiphertextMessage;
import org.signal.libsignal.protocol.message.PreKeySignalMessage;
import org.signal.libsignal.protocol.message.SenderKeyDistributionMessage;
import org.signal.libsignal.protocol.message.SignalMessage;
import org.signal.libsignal.protocol.state.KyberPreKeyRecord;
import org.signal.libsignal.protocol.state.PreKeyBundle;
import org.signal.libsignal.protocol.state.PreKeyRecord;
import org.signal.libsignal.protocol.state.SignalProtocolStore;
import org.signal.libsignal.protocol.state.SignedPreKeyRecord;
import org.signal.libsignal.protocol.util.KeyHelper;
import org.signal.libsignal.zkgroup.InvalidInputException;
import org.signal.libsignal.zkgroup.groups.GroupMasterKey;
import org.signal.libsignal.zkgroup.groups.GroupSecretParams;
import org.signal.libsignal.zkgroup.profiles.ProfileKey;

/**
 * Signal runtime contract and real {@code org.signal:libsignal-client:0.109.1} /
 * {@code org.signal:libsignal-android:0.109.1} client engine supporting Linked-Device QR
 * provisioning ({@code sgnl://linkdevice}), persistent {@code chat.signal.org} WebSocket sync,
 * and PQXDH E2EE messaging backed by {@link SignalEncryptedStore}.
 */
public final class SignalClientEngine {
    private SignalClientEngine() {}

    private enum ImportFailure {
        METADATA, CDN_POINTER, CDN_TLS, CDN_TIMEOUT, CDN_DNS, CDN_AUTH, CDN_NOT_FOUND, CDN_LIMITED, CDN_HTTP,
        CDN_DOWNLOAD, SIZE_LIMIT, DECRYPTION, PROTOBUF, LOCAL
    }

    private static ImportFailure downloadFailure(IOException error) {
        if (error instanceof SignalAttachmentCdnClient.HttpSignalAttachmentCdnClient.InvalidPointer) return ImportFailure.CDN_POINTER;
        if (error instanceof SignalAttachmentCdnClient.HttpSignalAttachmentCdnClient.DownloadLimit) return ImportFailure.SIZE_LIMIT;
        if (error instanceof javax.net.ssl.SSLException) return ImportFailure.CDN_TLS;
        if (error instanceof java.net.SocketTimeoutException) return ImportFailure.CDN_TIMEOUT;
        if (error instanceof java.net.UnknownHostException) return ImportFailure.CDN_DNS;
        if (error instanceof SignalAttachmentCdnClient.HttpSignalAttachmentCdnClient.DownloadStatus http) {
            return switch (http.status) {
                case 401, 403 -> ImportFailure.CDN_AUTH;
                case 404, 410 -> ImportFailure.CDN_NOT_FOUND;
                case 429 -> ImportFailure.CDN_LIMITED;
                default -> ImportFailure.CDN_HTTP;
            };
        }
        return ImportFailure.CDN_DOWNLOAD;
    }

    /** Runtime exception mapped directly to an HTTP status + error code on {@link AlphaSignalBridge}. */
    public static final class BridgeException extends Exception {
        public final int statusCode;
        public final String reasonPhrase;
        public final String code;

        private final ImportFailure importFailure;

        public BridgeException(int statusCode, String reasonPhrase, String code, String message) {
            this(statusCode, reasonPhrase, code, message, null);
        }

        private BridgeException(int statusCode, String reasonPhrase, String code, String message, ImportFailure failure) {
            super(message);
            this.importFailure = failure;
            this.statusCode = statusCode;
            this.reasonPhrase = reasonPhrase;
            this.code = code;
        }
    }

    /** Outbound unencrypted attachment payload submitted to {@link SignalBackend#sendMediaMessage}. */
    public record OutboundAttachment(
        String contentType,
        String fileName,
        byte[] data,
        int width,
        int height,
        String caption,
        boolean voiceNote
    ) {}

    static boolean isAudioType(String contentType) {
        return contentType != null && contentType.length() > 6 && contentType.regionMatches(true, 0, "audio/", 0, 6);
    }

    /** Pluggable backend interface powering {@link AlphaSignalBridge}'s loopback endpoints. */
    public interface SignalBackend {
        JSONObject status() throws JSONException;
        JSONObject startLinking(String deviceName, int timeoutMs) throws BridgeException, JSONException;
        JSONObject listChats(int limit) throws JSONException;
        JSONObject listMessages(String chatId, int limit, long beforeMs) throws JSONException;
        JSONObject searchMessages(String query, int limit) throws JSONException;
        JSONObject sendMessage(String chatId, String text) throws BridgeException, JSONException;
        default JSONObject sendMediaMessage(String chatId, String text, List<OutboundAttachment> attachments)
            throws BridgeException, JSONException {
            throw new BridgeException(501, "Not Implemented", "NOT_IMPLEMENTED", "Signal media send not supported");
        }
        default JSONObject getAttachment(String attachmentId) throws BridgeException, JSONException {
            throw new BridgeException(501, "Not Implemented", "NOT_IMPLEMENTED", "Signal attachment download not supported");
        }
        default JSONObject pollEvents(long afterSeq, int limit) throws JSONException {
            return new JSONObject().put("ok", true).put("after", afterSeq).put("latestSeq", 0L).put("events", new JSONArray());
        }
        default JSONObject replyMessage(String chatId, long replyToTimestamp, String text) throws BridgeException, JSONException {
            throw new BridgeException(501, "Not Implemented", "NOT_IMPLEMENTED", "Signal replies not supported");
        }
        default JSONObject reactMessage(String chatId, long targetTimestamp, String emoji, boolean remove)
            throws BridgeException, JSONException {
            throw new BridgeException(501, "Not Implemented", "NOT_IMPLEMENTED", "Signal reactions not supported");
        }
        default JSONObject editMessage(String chatId, long targetTimestamp, String newText) throws BridgeException, JSONException {
            throw new BridgeException(501, "Not Implemented", "NOT_IMPLEMENTED", "Signal edits not supported");
        }
        default JSONObject deleteMessage(String chatId, long targetTimestamp, boolean forEveryone)
            throws BridgeException, JSONException {
            throw new BridgeException(501, "Not Implemented", "NOT_IMPLEMENTED", "Signal deletes not supported");
        }
        default JSONObject markRead(String chatId, long upToTimestamp) throws BridgeException, JSONException {
            throw new BridgeException(501, "Not Implemented", "NOT_IMPLEMENTED", "Signal read receipts not supported");
        }
        default JSONObject sendTyping(String chatId, boolean typing) throws BridgeException, JSONException {
            throw new BridgeException(501, "Not Implemented", "NOT_IMPLEMENTED", "Signal typing indicators not supported");
        }
        default JSONObject setDisappearing(String chatId, int seconds) throws BridgeException, JSONException {
            throw new BridgeException(501, "Not Implemented", "NOT_IMPLEMENTED", "Disappearing messages not supported");
        }
        default JSONObject updateChatFlags(String chatId, Boolean pinned, Boolean muted, Boolean archived, Boolean blocked)
            throws BridgeException, JSONException {
            throw new BridgeException(501, "Not Implemented", "NOT_IMPLEMENTED", "Chat settings not supported");
        }
        default JSONObject clearChat(String chatId) throws BridgeException, JSONException {
            throw new BridgeException(501, "Not Implemented", "NOT_IMPLEMENTED", "Clear chat not supported");
        }
        default JSONObject deleteChat(String chatId) throws BridgeException, JSONException {
            throw new BridgeException(501, "Not Implemented", "NOT_IMPLEMENTED", "Delete chat not supported");
        }
        default JSONObject getSafetyNumber(String chatId) throws BridgeException, JSONException {
            throw new BridgeException(501, "Not Implemented", "NOT_IMPLEMENTED", "Safety numbers not supported");
        }
        default JSONObject verifySafetyNumber(String chatId) throws BridgeException, JSONException {
            throw new BridgeException(501, "Not Implemented", "NOT_IMPLEMENTED", "Safety number verification not supported");
        }
        default JSONObject getProfile() throws BridgeException, JSONException {
            throw new BridgeException(501, "Not Implemented", "NOT_IMPLEMENTED", "Profile not supported");
        }
        default JSONObject updateProfile(String displayName, String about, String aboutEmoji, String username)
            throws BridgeException, JSONException {
            throw new BridgeException(501, "Not Implemented", "NOT_IMPLEMENTED", "Profile update not supported");
        }
        default JSONObject getPrivacy() throws BridgeException, JSONException {
            throw new BridgeException(501, "Not Implemented", "NOT_IMPLEMENTED", "Privacy settings not supported");
        }
        default JSONObject updatePrivacy(
            Boolean readReceipts,
            Boolean typingIndicators,
            Boolean linkPreviews,
            Boolean sealedSender,
            Integer defaultDisappearingSeconds,
            String phoneNumberSharing
        ) throws BridgeException, JSONException {
            throw new BridgeException(501, "Not Implemented", "NOT_IMPLEMENTED", "Privacy update not supported");
        }
        default JSONObject listDevices() throws BridgeException, JSONException {
            throw new BridgeException(501, "Not Implemented", "NOT_IMPLEMENTED", "Linked devices not supported");
        }
        default JSONObject unlinkDevice(int deviceId) throws BridgeException, JSONException {
            throw new BridgeException(501, "Not Implemented", "NOT_IMPLEMENTED", "Unlink device not supported");
        }
        default JSONObject createGroup(
            String title,
            List<String> members,
            int disappearingSeconds,
            boolean adminOnly,
            String description
        ) throws BridgeException, JSONException {
            throw new BridgeException(501, "Not Implemented", "NOT_IMPLEMENTED", "Group creation not supported");
        }
        default JSONObject updateGroup(
            String groupId,
            String title,
            Boolean adminOnly,
            List<String> addMembers,
            List<String> removeMembers,
            String promoteAdmin,
            String demoteAdmin,
            String description
        ) throws BridgeException, JSONException {
            throw new BridgeException(501, "Not Implemented", "NOT_IMPLEMENTED", "Group update not supported");
        }
        default SignalDeviceSync.Request prepareSync() {
            return current -> SignalDeviceSync.Result.UNSUPPORTED;
        }
        JSONObject disconnect(boolean wipe) throws JSONException;
        void close();
    }

    /** Creates the production {@code libsignal 0.109.1} backend persisted in Android Keystore AES-256-GCM. */
    static SignalBackend createProduction(Context context, String scope) {
        return new LibSignalClientEngine(SignalEncryptedStore.open(context, scope));
    }

    /**
     * Production Signal engine executing real {@code libsignal 0.109.1} Rust/JNI networking
     * ({@link Network}, {@link ProvisioningConnection}, {@link AuthenticatedChatConnection},
     * {@link AuthKeysService}, {@link AuthMessagesService}, {@link SessionBuilder},
     * {@link SessionCipher}, {@link SealedSessionCipher}).
     */
    public static final class LibSignalClientEngine implements SignalBackend {
        private static final String TAG = "AlphaSignalEngine";
        private static final String USER_AGENT = "Signal-Android/8.37.3 AlphaPhone/1.0";
        private static final String DEFAULT_DEVICE_NAME = "Alpha Phone";
        private static final long LINK_EXPIRY_MS = 300_000L;
        private static final int DEFAULT_LINK_TIMEOUT_MS = 15_000;
        private static final int NETWORK_OP_TIMEOUT_MS = 20_000;
        private static final int INITIAL_ONE_TIME_PREKEYS = 20;
        private static final int MIN_PREKEY_REPLENISH_THRESHOLD = 10;
        private static final int MAX_MISMATCH_RETRY_ATTEMPTS = 3;
        private static final int PRIMARY_DEVICE_ID = 1;
        private static final int MAX_SYNC_CONTACTS = 500;
        private static final int MAX_SYNC_GROUPS = 200;
        static final List<String> ALLOWED_AVATAR_CDN_PREFIXES = List.of(
            "https://cdn.signal.org/",
            "https://cdn2.signal.org/",
            "https://cdn3.signal.org/"
        );
        static final long PROFILE_REFRESH_TTL_MS = 6L * 60L * 60L * 1000L;
        static final long PROFILE_FAILURE_COOLDOWN_MS = 15L * 60L * 1000L;
        static final long GROUP_REFRESH_TTL_MS = 30L * 60L * 1000L;
        static final long GROUP_FAILURE_COOLDOWN_MS = 10L * 60L * 1000L;
        static final long STORAGE_SYNC_COOLDOWN_MS = 2L * 60L * 1000L;
        static final long KEYS_REQUEST_COOLDOWN_MS = 10L * 60L * 1000L;
        static final int MAX_PROFILE_FETCH_BATCH = 24;
        static final int MAX_GROUP_FETCH_BATCH = 12;
        private static final int MAX_CACHED_COOLDOWNS = 512;
        static final int[] INITIAL_SYNC_REQUEST_TYPES = new int[] {
            SignalProtoWire.SYNC_REQUEST_CONTACTS,
            SignalProtoWire.SYNC_REQUEST_CONFIGURATION,
            SignalProtoWire.SYNC_REQUEST_BLOCKED
        };

        record LinkDeviceIdentity(String aci, String pni, int deviceId) {}

        record FetchedPeerProfile(String givenName, String familyName, String avatarUrl) {}

        @FunctionalInterface
        interface PeerProfileFetcher {
            FetchedPeerProfile fetch(ServiceId.Aci peerAci, byte[] profileKey32) throws IOException;
        }

        private record GroupAuthCredential(long redemptionTime, byte[] credentialBytes) {}

        private final SignalEncryptedStore store;
        private final SignalAttachmentCdnClient cdnClient;
        private final PeerProfileFetcher injectedProfileFetcher;
        private final SignalStorageService.StorageHttpClient storageHttpClient;

        enum SyncPart { CONTACTS, GROUPS }
        enum SyncStage {
            TRANSPORT_ACCEPTED, TRANSPORT_UNCONFIRMED, RECEIVED, MISSING_BLOB,
            DECRYPTED, DECODED, NO_RECORDS, NO_ELIGIBLE_ROWS, COMMITTED, STALE, IMPORT_FAILED
        }
        private final java.util.function.Consumer<String> syncTrace;

        private void markSync(SyncPart part, SyncStage stage) {
            try {
                syncTrace.accept("sync " + part.name() + " " + stage.name());
            } catch (RuntimeException ignored) {
            }
        }

        private SignalDeviceSync.Result dispatchResult(SignalDeviceSync.Result result) {
            try {
                syncTrace.accept("sync REQUEST " + result.name());
            } catch (RuntimeException ignored) {
            }
            return result;
        }
        private final SecureRandom random = new SecureRandom();
        private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "AlphaSignalEngine");
            thread.setDaemon(true);
            return thread;
        });
        private final ScheduledExecutorService enrichmentExecutor = Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "AlphaSignalEnrichment");
            thread.setDaemon(true);
            return thread;
        });
        private final Object stateLock = new Object();
        private final Object connectionLock = new Object();
        private final Object enrichmentLock = new Object();
        private volatile SignalDeviceSync deviceSync = new SignalDeviceSync();
        private final AtomicBoolean coldEmptySyncScheduled = new AtomicBoolean(false);
        // The single-thread executor runs one pass at a time. Track the newest pass under enrichmentLock.
        private enum EnrichmentPass { IDLE, QUEUED, RUNNING }
        private EnrichmentPass enrichmentPass = EnrichmentPass.IDLE;
        private final Map<String, Long> profileCooldownUntilMs = new LinkedHashMap<>();
        private final Map<String, Long> groupCooldownUntilMs = new LinkedHashMap<>();
        private StorageRefresh storageRefresh = new StorageRefresh();
        private long lastKeysRequestMs;
        private long cachedGroupCredRedemptionTime;
        private byte[] cachedGroupCredBytes;
        private long cachedGroupCredFetchedAtMs;
        private volatile AvatarCdnUrlValidationConfig cachedAvatarValidationConfig;

        private volatile Network network;
        private volatile ProvisioningConnection provisioningConnection;
        private Object linkAttempt;
        private volatile boolean unlinking;
        private volatile AuthenticatedChatConnection authConnection;
        private volatile ScheduledFuture<?> reconnectFuture;
        private volatile String state = "disconnected";
        private volatile String activeProvisioningUri;
        private volatile String activeDeviceName;
        private volatile boolean websocketConnected;
        private volatile String lastError;
        private volatile int reconnectAttempt;
        private SafetyReview pendingSafetyReview;

        public LibSignalClientEngine(SignalEncryptedStore store) {
            this(store, new SignalAttachmentCdnClient.HttpSignalAttachmentCdnClient());
            SignalEncryptedStore.AccountState existing = store.account();
            if (existing != null && existing.isLinked()) {
                this.state = "connected";
                this.activeDeviceName = existing.deviceName();
                scheduler.execute(this::connectAuthenticatedChatQuietly);
            }
        }

        // Injected media transports exercise local ingest and retrieval without connecting to Signal.
        LibSignalClientEngine(SignalEncryptedStore store, SignalAttachmentCdnClient cdnClient) {
            this(store, cdnClient, marker -> {
                if (marker.contains(" " + SyncStage.IMPORT_FAILED + " ")) Log.w(TAG, marker);
                else if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, marker);
            });
        }

        LibSignalClientEngine(SignalEncryptedStore store, SignalAttachmentCdnClient cdnClient,
                              java.util.function.Consumer<String> trace) {
            this(store, cdnClient, trace, null, new SignalStorageService.HttpStorageClient());
        }

        LibSignalClientEngine(
            SignalEncryptedStore store,
            SignalAttachmentCdnClient cdnClient,
            java.util.function.Consumer<String> trace,
            PeerProfileFetcher profileFetcher,
            SignalStorageService.StorageHttpClient storageHttpClient
        ) {
            this.syncTrace = Objects.requireNonNull(trace, "trace");
            this.store = Objects.requireNonNull(store, "store");
            this.cdnClient = Objects.requireNonNull(cdnClient, "cdnClient");
            this.injectedProfileFetcher = profileFetcher;
            this.storageHttpClient = Objects.requireNonNull(storageHttpClient, "storageHttpClient");
            if (store.isStoreLocked()) throw new IllegalStateException("STORE_LOCKED: Signal store unavailable");
        }

        @FunctionalInterface
        interface UploadFormProvider {
            SignalAttachmentCdnClient.UploadForm fetchUploadForm() throws IOException;
        }

        record UploadedAttachmentBundle(
            List<SignalProtoWire.AttachmentPointer> pointers,
            List<SignalEncryptedStore.AttachmentRecord> records,
            Map<String, byte[]> plaintextById
        ) {}

        private Network ensureNetwork() {
            Network current = network;
            if (current != null) return current;
            synchronized (stateLock) {
                if (network == null) {
                    network = new Network(Network.Environment.PRODUCTION, USER_AGENT);
                }
                return network;
            }
        }

        @Override public JSONObject status() throws JSONException {
            SignalEncryptedStore.AccountState acct = store.account();
            boolean linked = acct != null && acct.isLinked();
            String currentState = state;
            return new JSONObject()
                .put("ok", true)
                .put("state", currentState)
                .put("connected", linked && "connected".equals(currentState))
                .put("linking", "linking".equals(currentState))
                .put("aci", linked ? acct.aci() : JSONObject.NULL)
                .put("pni", linked && acct.pni() != null ? acct.pni() : JSONObject.NULL)
                .put("number", linked && acct.number() != null ? acct.number() : JSONObject.NULL)
                .put("deviceId", linked ? acct.deviceId() : JSONObject.NULL)
                .put("deviceName", activeDeviceName != null ? activeDeviceName : (linked ? acct.deviceName() : JSONObject.NULL))
                .put("provisioningUri", activeProvisioningUri != null ? activeProvisioningUri : JSONObject.NULL)
                .put("chatCount", store.chatCount())
                .put("unreadCount", store.totalUnreadCount())
                .put("websocketConnected", websocketConnected)
                .put("lastSyncAt", linked && acct.lastSyncAt() > 0L ? acct.lastSyncAt() : JSONObject.NULL)
                .put("error", lastError != null ? lastError : JSONObject.NULL);
        }

        // The first network wait happens before libsignal returns a connection. Fence that
        // gap too, so an old attempt cannot install a connection after a successful unlink.
        Object beginLinkAttempt() throws BridgeException {
            ProvisioningConnection prior;
            Object attempt = new Object();
            synchronized (stateLock) {
                if (unlinking || scheduler.isShutdown()) throw retiredLink();
                if (store.account() != null) {
                    throw new BridgeException(409, "Conflict", "ALREADY_LINKED",
                        "Disconnect and clear the existing Signal link before linking another account");
                }
                prior = provisioningConnection;
                provisioningConnection = null;
                linkAttempt = attempt;
                activeProvisioningUri = null;
            }
            disconnectProvisioning(prior);
            return attempt;
        }

        boolean currentLinkAttempt(Object attempt) {
            synchronized (stateLock) {
                return attempt != null && attempt == linkAttempt && !unlinking && !scheduler.isShutdown();
            }
        }

        private static BridgeException retiredLink() {
            return new BridgeException(409, "Conflict", "LINK_RETIRED", "Signal link retired");
        }

        @Override public synchronized JSONObject startLinking(String deviceName, int timeoutMs) throws BridgeException, JSONException {
            String resolvedName = (deviceName == null || deviceName.isBlank()) ? DEFAULT_DEVICE_NAME : deviceName.trim();
            int waitMs = timeoutMs > 0 ? Math.min(timeoutMs, 30_000) : DEFAULT_LINK_TIMEOUT_MS;
            Object attempt = beginLinkAttempt();

            ECKeyPair ephemeralKeyPair;
            Network net;
            try {
                net = ensureNetwork();
                ephemeralKeyPair = ECKeyPair.generate();
            } catch (LinkageError | RuntimeException unavailable) {
                synchronized (stateLock) {
                    if (!currentLinkAttempt(attempt)) throw retiredLink();
                    lastError = "Signal native library unavailable: " + unavailable.getMessage();
                    state = "error";
                    linkAttempt = null;
                }
                throw new BridgeException(502, "Bad Gateway", "UPSTREAM_ERROR", lastError);
            }

            CompletableFuture<String> addressFuture = new CompletableFuture<>();
            java.util.concurrent.atomic.AtomicBoolean envelopeReceived = new java.util.concurrent.atomic.AtomicBoolean(false);
            ProvisioningConnectionListener listener = new ProvisioningConnectionListener() {
                @Override public void onReceivedAddress(
                    ProvisioningConnection connection,
                    String address,
                    ChatConnectionListener.ServerMessageAck ack
                ) {
                    try {
                        ack.send();
                    } catch (ChatServiceException ignored) {
                    }
                    addressFuture.complete(address);
                }

                @Override public void onReceivedEnvelope(
                    ProvisioningConnection connection,
                    byte[] envelopeBytes,
                    ChatConnectionListener.ServerMessageAck ack
                ) {
                    envelopeReceived.set(true);
                    try {
                        ack.send();
                    } catch (ChatServiceException ignored) {
                    }
                    synchronized (stateLock) {
                        if (scheduler.isShutdown() || connection != provisioningConnection) return;
                        scheduler.execute(() -> completeProvisioningEnvelope(connection, envelopeBytes, ephemeralKeyPair, resolvedName));
                    }
                }

                @Override public void onConnectionInterrupted(ProvisioningConnection connection, ChatServiceException cause) {
                    if (!addressFuture.isDone()) {
                        addressFuture.completeExceptionally(
                            cause != null ? cause : new IOException("Provisioning socket closed before address received")
                        );
                    }
                    if (envelopeReceived.get()) {
                        return;
                    }
                    synchronized (stateLock) {
                        if (scheduler.isShutdown() || connection != provisioningConnection) return;
                        if ("linking".equals(state)) {
                            lastError = cause != null && cause.getMessage() != null
                                ? cause.getMessage()
                                : "Provisioning connection closed";
                            state = "error";
                            activeProvisioningUri = null;
                        }
                    }
                }
            };

            ProvisioningConnection conn;
            try {
                conn = net.connectProvisioning(listener).get(waitMs, TimeUnit.MILLISECONDS);
                boolean accepted;
                synchronized (stateLock) {
                    accepted = currentLinkAttempt(attempt);
                    if (accepted) provisioningConnection = conn;
                }
                if (!accepted) {
                    disconnectProvisioning(conn);
                    throw retiredLink();
                }
                conn.start();
                String uuid = addressFuture.get(waitMs, TimeUnit.MILLISECONDS);
                String uri = SignalProtoWire.buildProvisioningUri(uuid, ephemeralKeyPair.getPublicKey().serialize());
                long expiresAt = System.currentTimeMillis() + LINK_EXPIRY_MS;
                synchronized (stateLock) {
                    if (!currentLinkAttempt(attempt) || conn != provisioningConnection) throw retiredLink();
                    state = "linking";
                    activeProvisioningUri = uri;
                    activeDeviceName = resolvedName;
                    lastError = null;
                }
                return new JSONObject()
                    .put("ok", true)
                    .put("state", "linking")
                    .put("provisioningUuid", uuid)
                    .put("provisioningUri", uri)
                    .put("deviceName", resolvedName)
                    .put("expiresAt", expiresAt);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                closeProvisioningQuietly();
                throw new BridgeException(502, "Bad Gateway", "UPSTREAM_ERROR", "Signal provisioning interrupted");
            } catch (ExecutionException | TimeoutException | RuntimeException failed) {
                String msg = failed.getCause() != null && failed.getCause().getMessage() != null
                    ? failed.getCause().getMessage()
                    : (failed.getMessage() == null ? "Signal provisioning failed" : failed.getMessage());
                synchronized (stateLock) {
                    if (!currentLinkAttempt(attempt)) throw retiredLink();
                    lastError = msg;
                    state = "error";
                }
                closeProvisioningQuietly();
                throw new BridgeException(502, "Bad Gateway", "UPSTREAM_ERROR", msg);
            }
        }

        private void completeProvisioningEnvelope(ProvisioningConnection source, byte[] envelopeBytes, ECKeyPair ephemeralKeyPair, String deviceName) {
            if (source != provisioningConnection || scheduler.isShutdown()) return;
            UnauthenticatedChatConnection unauth = null;
            try {
                SignalProtoWire.ProvisionMessage prov = SignalProtoWire.decryptProvisionEnvelope(
                    envelopeBytes,
                    ephemeralKeyPair.getPrivateKey()
                );
                String normalizedAci = normalizeAciServiceId(prov.aci());
                String normalizedPni = normalizePniServiceId(prov.pni());
                String trimmedNumber = prov.number() == null ? null : prov.number().trim();
                if (trimmedNumber != null && trimmedNumber.isEmpty()) {
                    trimmedNumber = null;
                }
                String basicAuthPrincipal = normalizedAci != null ? normalizedAci : trimmedNumber;
                if (basicAuthPrincipal == null || prov.aciIdentityKeyPrivate() == null
                    || prov.provisioningCode() == null || prov.provisioningCode().isBlank()) {
                    throw new IOException("ProvisionMessage missing required ACI identity or provisioning code");
                }

                ECPrivateKey aciPriv = new ECPrivateKey(prov.aciIdentityKeyPrivate());
                IdentityKeyPair aciPair = new IdentityKeyPair(new IdentityKey(aciPriv.publicKey()), aciPriv);
                IdentityKeyPair pniPair = null;
                if (prov.pniIdentityKeyPrivate() != null && prov.pniIdentityKeyPrivate().length > 0) {
                    ECPrivateKey pniPriv = new ECPrivateKey(prov.pniIdentityKeyPrivate());
                    pniPair = new IdentityKeyPair(new IdentityKey(pniPriv.publicKey()), pniPriv);
                }

                int aciRegId = KeyHelper.generateRegistrationId(false);
                int pniRegId = KeyHelper.generateRegistrationId(false);
                String password = generateDevicePassword();

                long now = System.currentTimeMillis();
                SignedPreKeyRecord aciSigned = generateSignedPreKey(aciPair, nextPreKeyId(), now);
                KyberPreKeyRecord aciLastResort = generateKyberPreKey(aciPair, nextPreKeyId(), now);
                store.storeSignedPreKey(aciSigned.getId(), aciSigned);
                store.storeLastResortKyberPreKey(aciLastResort.getId(), aciLastResort);

                SignedPreKeyRecord pniSigned = pniPair != null ? generateSignedPreKey(pniPair, nextPreKeyId(), now) : null;
                KyberPreKeyRecord pniLastResort = pniPair != null ? generateKyberPreKey(pniPair, nextPreKeyId(), now) : null;
                if (pniSigned != null && pniLastResort != null) {
                    store.storeSignedPreKey(pniSigned.getId(), pniSigned);
                    store.storeLastResortKyberPreKey(pniLastResort.getId(), pniLastResort);
                }

                byte[] encryptedName = SignalProtoWire.encryptDeviceName(deviceName, aciPair);
                JSONObject accountAttributes = new JSONObject()
                    .put("fetchesMessages", true)
                    .put("registrationId", aciRegId)
                    .put("pniRegistrationId", pniRegId)
                    .put("capabilities", new JSONObject()
                        .put("storage", true)
                        .put("usernameChangeSyncMessage", true)
                        .put("optionalPhoneNumber", true)
                        .put("replyPrivately", true)
                        .put("contactDelete", true)
                        .put("adminRemoveAndDelete", true)
                        .put("gv2", true)
                        .put("gv1-migration", true)
                        .put("senderKey", true)
                        .put("announcementGroup", true)
                        .put("changeNumber", true)
                        .put("stories", false)
                        .put("giftBadges", false)
                        .put("pni", true)
                        .put("paymentActivation", false));
                if (encryptedName != null && encryptedName.length <= 225) {
                    accountAttributes.put("name", Base64.getEncoder().encodeToString(encryptedName));
                }

                JSONObject linkBody = new JSONObject()
                    .put("verificationCode", prov.provisioningCode())
                    .put("accountAttributes", accountAttributes)
                    .put("aciSignedPreKey", encodeSignedPreKeyJson(aciSigned))
                    .put("aciPqLastResortPreKey", encodeKyberPreKeyJson(aciLastResort));
                if (pniSigned != null && pniLastResort != null) {
                    linkBody.put("pniSignedPreKey", encodeSignedPreKeyJson(pniSigned));
                    linkBody.put("pniPqLastResortPreKey", encodeKyberPreKeyJson(pniLastResort));
                }

                String basicAuth = "Basic " + Base64.getEncoder().encodeToString(
                    (basicAuthPrincipal + ":" + password).getBytes(StandardCharsets.UTF_8)
                );
                Map<String, String> headers = new LinkedHashMap<>();
                headers.put("Authorization", basicAuth);
                headers.put("Content-Type", "application/json");

                unauth = ensureNetwork().connectUnauthChat(new ChatConnectionListener() {
                    @Override public void onIncomingMessage(
                        ChatConnection connection,
                        byte[] envelope,
                        long serverDeliveryTimestamp,
                        ServerMessageAck ack
                    ) {
                        try {
                            ack.send();
                        } catch (ChatServiceException ignored) {
                        }
                    }
                }).get(NETWORK_OP_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                unauth.start();

                ChatConnection.Request linkReq = new ChatConnection.Request(
                    "PUT",
                    "/v1/devices/link",
                    headers,
                    linkBody.toString().getBytes(StandardCharsets.UTF_8),
                    NETWORK_OP_TIMEOUT_MS
                );
                if (source != provisioningConnection || scheduler.isShutdown()) return;
                ChatConnection.Response response = unauth.send(linkReq).get(NETWORK_OP_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                if (response.status() < 200 || response.status() >= 300) {
                    throw new IOException("Signal device link rejected with HTTP " + response.status());
                }
                String respBodyStr = response.body() == null
                    ? ""
                    : new String(response.body(), StandardCharsets.UTF_8).trim();
                JSONObject respJson = respBodyStr.isEmpty() ? new JSONObject() : new JSONObject(respBodyStr);
                LinkDeviceIdentity linkedIdentity = resolveLinkedDeviceIdentity(respJson, normalizedAci, normalizedPni);
                if (linkedIdentity.aci() == null) {
                    throw new IOException("Signal device link response missing ACI");
                }
                int deviceId = linkedIdentity.deviceId();
                String profileKeyB64 = prov.profileKey() != null
                    ? Base64.getEncoder().encodeToString(prov.profileKey())
                    : null;
                String storageKeyB64 = deriveStorageKeyBase64(prov.accountEntropyPool(), prov.masterKey(), null);

                SignalEncryptedStore.AccountState linkedAccount = new SignalEncryptedStore.AccountState(
                    linkedIdentity.aci(),
                    linkedIdentity.pni(),
                    trimmedNumber,
                    deviceId,
                    deviceName,
                    password,
                    profileKeyB64,
                    aciRegId,
                    pniRegId,
                    Base64.getEncoder().encodeToString(aciPair.serialize()),
                    pniPair != null ? Base64.getEncoder().encodeToString(pniPair.serialize()) : null,
                    System.currentTimeMillis(),
                    storageKeyB64,
                    0L
                );
                Runnable initialSync;
                synchronized (stateLock) {
                    if (source != provisioningConnection || scheduler.isShutdown() || unlinking) return;
                    if (store.account() != null) return;
                    store.saveAccount(linkedAccount);
                    store.savePrivacy(prov.readReceipts(), null, null, null, null, null);
                    coldEmptySyncScheduled.set(true);
                    initialSync = initialSyncFor(linkedAccount);
                    state = "connected";
                    activeProvisioningUri = null;
                    activeDeviceName = deviceName;
                    lastError = null;
                }
                closeProvisioningQuietly(source);
                connectAuthenticatedChatQuietly();
                uploadInitialOneTimePreKeysQuietly(aciPair);
                initialSync.run();
            } catch (Exception failed) {
                synchronized (stateLock) {
                    if (source != provisioningConnection || scheduler.isShutdown()) return;
                    Log.w(TAG, "Signal provisioning completion failed", failed);
                    state = "error";
                    activeProvisioningUri = null;
                    lastError = failed.getMessage() == null ? "Signal device link failed" : failed.getMessage();
                }
                closeProvisioningQuietly(source);
            } finally {
                if (unauth != null) {
                    try {
                        unauth.disconnect().get(3_000, TimeUnit.MILLISECONDS);
                    } catch (Exception ignored) {
                    }
                }
            }
        }

        private void uploadInitialOneTimePreKeysQuietly(IdentityKeyPair aciPair) {
            AuthenticatedChatConnection conn = authConnection;
            if (conn == null) return;
            try {
                AuthKeysService keysService = new AuthKeysService(conn);
                List<PublicEcPreKey> ecBatch = new ArrayList<>(INITIAL_ONE_TIME_PREKEYS);
                List<PublicKemPreKey> kemBatch = new ArrayList<>(INITIAL_ONE_TIME_PREKEYS);
                long now = System.currentTimeMillis();
                for (int i = 0; i < INITIAL_ONE_TIME_PREKEYS; i++) {
                    int ecId = nextPreKeyId();
                    PreKeyRecord ecRec = new PreKeyRecord(ecId, ECKeyPair.generate());
                    store.storePreKey(ecId, ecRec);
                    ecBatch.add(new PublicEcPreKey(ecRec));

                    int kemId = nextPreKeyId();
                    KyberPreKeyRecord kemRec = generateKyberPreKey(aciPair, kemId, now);
                    store.storeKyberPreKey(kemId, kemRec);
                    kemBatch.add(new PublicKemPreKey(kemRec));
                }
                keysService.setOneTimeEcPreKeys(ServiceId.Kind.ACI, ecBatch).get(NETWORK_OP_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                keysService.setOneTimeKemPreKeys(ServiceId.Kind.ACI, kemBatch).get(NETWORK_OP_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            } catch (Exception ignored) {
            }
        }

        private void replenishPreKeysIfNeededQuietly() {
            AuthenticatedChatConnection conn = authConnection;
            if (conn == null) return;
            try {
                IdentityKeyPair aciPair = store.getIdentityKeyPair();
                AuthKeysService keysService = new AuthKeysService(conn);
                RequestResult<?, ?> countRes = keysService.getPreKeyCount().get(NETWORK_OP_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                boolean needsEc = store.oneTimePreKeyCount() < MIN_PREKEY_REPLENISH_THRESHOLD;
                boolean needsKem = needsEc;
                if (countRes instanceof RequestResult.Success<?> success && success.getResult() instanceof PreKeyCounts counts) {
                    needsEc = counts.getAciEcPreKeyCount() < MIN_PREKEY_REPLENISH_THRESHOLD;
                    needsKem = counts.getAciKemPreKeyCount() < MIN_PREKEY_REPLENISH_THRESHOLD;
                }
                if (!needsEc && !needsKem) return;
                uploadInitialOneTimePreKeysQuietly(aciPair);
            } catch (Exception ignored) {
            }
        }

        private void connectAuthenticatedChatQuietly() {
            synchronized (connectionLock) {
                if (scheduler.isShutdown()) return;
                SignalEncryptedStore.AccountState acct = store.account();
                if (acct == null || !acct.isLinked()) return;
                if (authConnection != null && websocketConnected) {
                    return;
                }
                closeAuthConnectionLocked();
                String username = acct.deviceId() > 1 ? acct.aci() + "." + acct.deviceId() : acct.aci();
                try {
                    AuthenticatedChatConnection conn = ensureNetwork().connectAuthChat(
                        username,
                        acct.password(),
                        false,
                        new ChatConnectionListener() {
                            @Override public void onIncomingMessage(
                                ChatConnection connection,
                                byte[] envelopeBytes,
                                long serverDeliveryTimestamp,
                                ServerMessageAck ack
                            ) {
                                if (scheduler.isShutdown() || connection != authConnection) return;
                                if (handleIncomingEnvelope(envelopeBytes, serverDeliveryTimestamp)
                                    && !scheduler.isShutdown() && connection == authConnection) {
                                    try {
                                        ack.send();
                                    } catch (ChatServiceException ignored) {
                                    }
                                }
                            }

                            @Override public void onQueueEmpty(ChatConnection connection) {
                                if (!scheduler.isShutdown() && connection == authConnection) {
                                    store.touchLastSync(System.currentTimeMillis());
                                }
                            }

                            @Override public void onConnectionInterrupted(ChatConnection connection, ChatServiceException cause) {
                                if (scheduler.isShutdown() || connection != authConnection) return;
                                synchronized (connectionLock) {
                                    if (scheduler.isShutdown() || connection != authConnection) return;
                                    connectionLost(cause);
                                }
                            }
                        }
                    ).get(NETWORK_OP_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                    authConnection = conn;
                    if (scheduler.isShutdown()) {
                        closeAuthConnectionLocked();
                        return;
                    }
                    conn.start();
                    websocketConnected = true;
                    reconnectAttempt = 0;
                    state = "connected";
                    lastError = null;
                    store.touchLastSync(System.currentTimeMillis());
                    scheduler.execute(() -> {
                        if (!scheduler.isShutdown() && authConnection == conn) replenishPreKeysIfNeededQuietly();
                    });
                    scheduleInitialSyncOnColdEmptyConnectIfNeeded(acct);
                    scheduleEnrichmentPass(acct, false);
                } catch (Exception failed) {
                    connectionLost(failed);
                }
            }
        }

        /** Reconnects after a lost connection, unless Signal answered that this device is no longer linked. */
        void connectionLost(Throwable cause) {
            websocketConnected = false;
            if (cause != null && cause.getMessage() != null) lastError = cause.getMessage();
            for (Throwable at = cause; at != null; at = at.getCause()) {
                if (at instanceof DeviceDeregisteredException) {
                    synchronized (stateLock) {
                        if (scheduler.isShutdown()) return;
                        cancelReconnect();
                        state = "disconnected";
                        store.recordLiveEvent("revoked", null, null, System.currentTimeMillis(), null);
                    }
                    return;
                }
            }
            scheduleReconnect();
        }

        private void scheduleReconnect() {
            synchronized (stateLock) {
                if (scheduler.isShutdown()) return;
                SignalEncryptedStore.AccountState acct = store.account();
                if (acct == null || !acct.isLinked()) return;
                if (reconnectFuture != null) {
                    reconnectFuture.cancel(false);
                }
                long delaySec = Math.min(60L, 2L << Math.min(reconnectAttempt, 5));
                reconnectAttempt += 1;
                reconnectFuture = scheduler.schedule(this::connectAuthenticatedChatQuietly, delaySec, TimeUnit.SECONDS);
            }
        }

        /**
         * Processes an incoming Signal envelope and returns true when safe to ACK to Signal's server.
         * Returns false on transient local store failures so Signal redelivers the message rather than deleting it.
         */
        boolean handleIncomingEnvelope(byte[] envelopeBytes, long serverDeliveryTimestamp) {
            try {
                SignalEncryptedStore.AccountState acct = store.account();
                if (acct == null || !acct.isLinked()) return false;
                SignalProtoWire.Envelope envelope = SignalProtoWire.decodeEnvelope(envelopeBytes);
                if (envelope.content() == null || envelope.content().length == 0) return true;

                String senderId = envelope.sourceServiceId();
                String senderE164 = envelope.sourceE164();
                int senderDevice = envelope.sourceDevice();
                boolean isPniTarget = matchesPniServiceId(acct.pni(), envelope.destinationServiceId());
                SignalProtocolStore activeStore = isPniTarget ? store.pniProtocolStore() : store;
                String localServiceId = isPniTarget ? normalizePniServiceId(acct.pni()) : normalizeAciServiceId(acct.aci());
                byte[] paddedPlaintext;

                if (envelope.type() == SignalProtoWire.ENVELOPE_TYPE_UNIDENTIFIED_SENDER) {
                    ECPublicKey trustRoot = new ECPublicKey(
                        Base64.getDecoder().decode(SignalProtoWire.SIGNAL_PRODUCTION_TRUST_ROOT_B64)
                    );
                    UUID localAciUuid = parseAciUuid(acct.aci());
                    SealedSessionCipher sealed = new SealedSessionCipher(
                        activeStore,
                        localAciUuid,
                        acct.number(),
                        acct.deviceId()
                    );
                    SealedSessionCipher.DecryptionResult decrypted = sealed.decrypt(
                        new CertificateValidator(trustRoot),
                        envelope.content(),
                        envelope.timestamp() > 0L ? envelope.timestamp() : serverDeliveryTimestamp
                    );
                    senderId = decrypted.getSenderUuid();
                    senderDevice = decrypted.getDeviceId();
                    if (decrypted.getSenderE164().isPresent()) {
                        senderE164 = decrypted.getSenderE164().get();
                    }
                    paddedPlaintext = decrypted.getPaddedMessage();
                } else if (envelope.type() == SignalProtoWire.ENVELOPE_TYPE_PREKEY_BUNDLE) {
                    if (senderId == null || senderId.isBlank()) return true;
                    SessionCipher cipher = new SessionCipher(
                        activeStore,
                        new SignalProtocolAddress(localServiceId, acct.deviceId()),
                        new SignalProtocolAddress(senderId, envelope.sourceDevice())
                    );
                    paddedPlaintext = cipher.decrypt(new PreKeySignalMessage(envelope.content()));
                } else if (envelope.type() == SignalProtoWire.ENVELOPE_TYPE_CIPHERTEXT) {
                    if (senderId == null || senderId.isBlank()) return true;
                    SessionCipher cipher = new SessionCipher(
                        activeStore,
                        new SignalProtocolAddress(localServiceId, acct.deviceId()),
                        new SignalProtocolAddress(senderId, envelope.sourceDevice())
                    );
                    paddedPlaintext = cipher.decrypt(new SignalMessage(envelope.content()));
                } else {
                    // Plaintext control envelopes cannot authenticate a message, an author or a mutation.
                    return true;
                }

                byte[] contentBytes = SignalProtoWire.unpadMessage(paddedPlaintext);
                SignalProtoWire.DecodedContent decoded = SignalProtoWire.decodeContent(contentBytes);
                if (decoded.senderKeyDistributionMessage() != null) {
                    new GroupSessionBuilder(activeStore).process(
                        new SignalProtocolAddress(senderId, senderDevice),
                        new SenderKeyDistributionMessage(decoded.senderKeyDistributionMessage())
                    );
                }
                long ts = envelope.timestamp() > 0L ? envelope.timestamp() : serverDeliveryTimestamp;
                String msgId = envelope.serverGuid() != null && !envelope.serverGuid().isBlank()
                    ? envelope.serverGuid()
                    : "sig-" + ts + "-" + Math.abs((senderId == null ? "" : senderId).hashCode());

                ingestDecodedContent(acct, decoded, senderId, senderE164, msgId, ts);
                store.touchLastSync(System.currentTimeMillis());
                return true;
            } catch (IllegalStateException storeFailure) {
                Log.w(TAG, "Transient Signal store error; leaving envelope un-ACKed for redelivery", storeFailure);
                return false;
            } catch (Exception failed) {
                Log.w(TAG, "Failed to process incoming Signal envelope", failed);
                return true;
            }
        }

        private static UUID parseAciUuid(String rawAci) throws ServiceId.InvalidServiceIdException {
            String normalized = normalizeAciServiceId(rawAci);
            return ServiceId.Aci.parseFromString(normalized == null ? "" : normalized).getRawUUID();
        }

        static String normalizeAciServiceId(String rawAci) {
            if (rawAci == null) return null;
            String normalized = rawAci.trim();
            if (normalized.regionMatches(true, 0, "aci:", 0, 4)) {
                normalized = normalized.substring(4).trim();
            }
            if (normalized.isEmpty() || normalized.regionMatches(true, 0, "pni:", 0, 4)) {
                return null;
            }
            return normalized;
        }

        static String normalizePniServiceId(String rawPni) {
            if (rawPni == null) return null;
            String normalized = rawPni.trim();
            if (normalized.isEmpty()) return null;
            if (normalized.regionMatches(true, 0, "pni:", 0, 4)) {
                String uuid = normalized.substring(4).trim();
                return uuid.isEmpty() ? null : "PNI:" + uuid;
            }
            return "PNI:" + normalized;
        }

        static LinkDeviceIdentity resolveLinkedDeviceIdentity(
            JSONObject responseJson,
            String provisionAci,
            String provisionPni
        ) {
            String aci = normalizeAciServiceId(provisionAci);
            if (aci == null) {
                aci = normalizeAciServiceId(optNonBlankJsonString(responseJson, "uuid"));
            }
            if (aci == null) {
                aci = normalizeAciServiceId(optNonBlankJsonString(responseJson, "aci"));
            }
            String pni = normalizePniServiceId(provisionPni);
            if (pni == null) {
                pni = normalizePniServiceId(optNonBlankJsonString(responseJson, "pni"));
            }
            int rawDeviceId = responseJson != null ? responseJson.optInt("deviceId", 2) : 2;
            int deviceId = rawDeviceId > 0 ? rawDeviceId : 2;
            return new LinkDeviceIdentity(aci, pni, deviceId);
        }

        private static String optNonBlankJsonString(JSONObject obj, String key) {
            if (obj == null || key == null || !obj.has(key) || obj.isNull(key)) {
                return null;
            }
            String value = obj.optString(key, "").trim();
            return value.isEmpty() ? null : value;
        }

        static boolean matchesPniServiceId(String accountPni, String destinationServiceId) {
            String normAcct = normalizePniServiceId(accountPni);
            if (normAcct == null || destinationServiceId == null || destinationServiceId.isBlank()) {
                return false;
            }
            String dest = destinationServiceId.trim();
            if (normAcct.equalsIgnoreCase(dest)) {
                return true;
            }
            String bareAcct = normAcct.substring(4);
            return bareAcct.equalsIgnoreCase(dest);
        }

        void ingestDecodedContent(
            SignalEncryptedStore.AccountState acct,
            SignalProtoWire.DecodedContent decoded,
            String senderId,
            String senderE164,
            String msgId,
            long ts
        ) {
            if (decoded == null) return;

            if (decoded.dataMessage() != null) {
                SignalProtoWire.DataMessage dm = decoded.dataMessage();
                if (senderId != null && !senderId.isBlank()
                    && dm.profileKey() != null && dm.profileKey().length == SignalProtoWire.PROFILE_KEY_BYTES) {
                    boolean keyRecorded = store.recordPeerProfileKey(acct, senderId, dm.profileKey(), senderE164);
                    if (keyRecorded || shouldOpportunisticallyRefreshProfile(senderId)) {
                        scheduleSinglePeerProfileRefresh(acct, senderId, dm.profileKey());
                    }
                }
                boolean isGroup = dm.groupMasterKey() != null && dm.groupMasterKey().length > 0;
                String chatId = isGroup
                    ? "group:" + Base64.getUrlEncoder().withoutPadding().encodeToString(dm.groupMasterKey())
                    : store.directThread(senderId, senderE164);
                if (chatId != null && !chatId.isBlank()) {
                    if (dm.reaction() != null && dm.reaction().targetSentTimestamp() > 0L) {
                        store.applyReaction(
                            chatId,
                            dm.reaction().targetSentTimestamp(),
                            dm.reaction().targetAuthorAci(),
                            senderId != null ? senderId : chatId,
                            dm.reaction().emoji(),
                            dm.reaction().remove()
                        );
                    }
                    if (dm.delete() != null && dm.delete().targetSentTimestamp() > 0L) {
                        store.applyDelete(chatId, dm.delete().targetSentTimestamp(), senderId, true);
                    }
                    if ((dm.flags() & SignalProtoWire.DATA_FLAG_EXPIRATION_TIMER_UPDATE) != 0) {
                        store.updateChatSettings(chatId, null, null, null, null, Math.max(0, dm.expireTimer()));
                    }
                    if (hasMessageContent(dm)) {
                        String chatType = isGroup ? "group" : "direct";
                        String resolvedDirName = store.resolveContactDisplayName(senderId);
                        String senderLabel = resolvedDirName != null
                            ? resolvedDirName
                            : (senderE164 != null && !senderE164.isBlank()
                                ? senderE164
                                : (senderId != null && !senderId.isBlank() ? senderId : chatId));
                        // For groups, pass null chatTitle so recordMessage preserves any existing group title.
                        String chatTitle = isGroup ? null : senderLabel;
                        List<SignalEncryptedStore.AttachmentRecord> attachments = convertPointersToRecords(msgId, dm.attachments());
                        long quoteId = dm.quote() != null ? dm.quote().id() : 0L;
                        String quoteText = dm.quote() != null ? dm.quote().text() : null;
                        String quoteAuthor = dm.quote() != null ? dm.quote().authorAci() : null;
                        store.recordMessage(
                            chatId,
                            chatType,
                            chatTitle,
                            isGroup ? null : senderE164,
                            isGroup ? null : senderId,
                            msgId,
                            senderId != null ? senderId : chatId,
                            senderLabel,
                            "inbound",
                            dm.body() == null ? "" : dm.body(),
                            dm.timestamp() > 0L ? dm.timestamp() : ts,
                            false,
                            attachments,
                            quoteId,
                            quoteText,
                            quoteAuthor,
                            Math.max(0, dm.expireTimer())
                        );
                        if (isGroup && dm.groupMasterKey().length == SignalEncryptedStore.GROUP_MASTER_KEY_BYTES) {
                            scheduleGroupRefreshIfNeeded(acct, chatId, dm.groupMasterKey());
                        }
                    }
                }
            }

            if (decoded.editMessage() != null && decoded.editMessage().dataMessage() != null) {
                SignalProtoWire.EditMessage edit = decoded.editMessage();
                SignalProtoWire.DataMessage dm = edit.dataMessage();
                boolean isGroup = dm.groupMasterKey() != null && dm.groupMasterKey().length > 0;
                String chatId = isGroup
                    ? "group:" + Base64.getUrlEncoder().withoutPadding().encodeToString(dm.groupMasterKey())
                    : store.directThread(senderId, senderE164);
                if (chatId != null && !chatId.isBlank() && edit.targetSentTimestamp() > 0L && dm.body() != null) {
                    store.applyEdit(chatId, edit.targetSentTimestamp(), senderId, dm.body(), ts);
                }
            }

            if (decoded.receiptMessage() != null && senderId != null && !senderId.isBlank()) {
                SignalProtoWire.ReceiptMessage receipt = decoded.receiptMessage();
                String status = switch (receipt.type()) {
                    case SignalProtoWire.RECEIPT_TYPE_READ, SignalProtoWire.RECEIPT_TYPE_VIEWED -> "read";
                    default -> "delivered";
                };
                store.applyReceipt(store.directThread(senderId, senderE164), receipt.timestamps(), status);
            }

            if (decoded.typingMessage() != null) {
                SignalProtoWire.TypingMessage typing = decoded.typingMessage();
                String chatId = (typing.groupId() != null && typing.groupId().length > 0)
                    ? groupChatFor(typing.groupId())
                    : store.directThread(senderId, senderE164);
                if (chatId != null && !chatId.isBlank()) {
                    try {
                        JSONObject extra = new JSONObject()
                            .put("typing", typing.action() == SignalProtoWire.TYPING_ACTION_STARTED)
                            .put("senderId", senderId == null ? JSONObject.NULL : senderId);
                        store.recordLiveEvent("typing", chatId, null, typing.timestamp() > 0L ? typing.timestamp() : ts, extra);
                    } catch (JSONException ignored) {
                    }
                }
            }

            if (!store.matchesLinkedDevice(acct)) return;
            String normalizedSelf = normalizeAciServiceId(acct.aci());
            String normalizedSender = normalizeAciServiceId(senderId);
            if (normalizedSelf == null || !normalizedSelf.equalsIgnoreCase(normalizedSender)) return;
            store.applySyncedReads(acct, decoded.syncReadReceipts());

            SignalProtoWire.SyncConfiguration choices = decoded.syncConfiguration();
            if (choices != null) store.savePrivacy(choices.readReceipts(), choices.typingIndicators(), null, null, null, null);

            if (decoded.syncContacts() != null && !scheduler.isShutdown()) {
                SignalProtoWire.AttachmentPointer contactsBlob = decoded.syncContacts().blob();
                markSync(SyncPart.CONTACTS, contactsBlob == null ? SyncStage.MISSING_BLOB : SyncStage.RECEIVED);
                if (contactsBlob != null) scheduler.execute(() -> ingestSyncedContactsBlobQuietly(acct, contactsBlob));
            }

            if (decoded.syncGroups() != null && !scheduler.isShutdown()) {
                SignalProtoWire.AttachmentPointer groupsBlob = decoded.syncGroups().blob();
                markSync(SyncPart.GROUPS, groupsBlob == null ? SyncStage.MISSING_BLOB : SyncStage.RECEIVED);
                if (groupsBlob != null) scheduler.execute(() -> ingestSyncedGroupsBlobQuietly(acct, groupsBlob));
            }

            boolean refreshStorage = decoded.fetchLatestType() == SignalProtoWire.FETCH_LATEST_STORAGE_MANIFEST;
            if (decoded.syncKeys() != null) {
                SignalProtoWire.SyncKeys keys = decoded.syncKeys();
                String derivedStorageKey = deriveStorageKeyBase64(
                    keys.accountEntropyPool(),
                    keys.masterKey(),
                    keys.storageServiceKey()
                );
                if (derivedStorageKey != null && store.updateAccountStorageState(acct, derivedStorageKey, null)) {
                    refreshStorage = true;
                }
            }
            if (refreshStorage) scheduleEnrichmentPass(acct, true);

            if (decoded.syncSentMessage() != null) {
                SignalProtoWire.SyncSentMessage sent = decoded.syncSentMessage();
                if (sent.editMessage() != null && sent.editMessage().dataMessage() != null) {
                    SignalProtoWire.EditMessage edit = sent.editMessage();
                    SignalProtoWire.DataMessage editDm = edit.dataMessage();
                    boolean isEditGroup = editDm.groupMasterKey() != null && editDm.groupMasterKey().length > 0;
                    String editTargetId = isEditGroup
                        ? "group:" + Base64.getUrlEncoder().withoutPadding().encodeToString(editDm.groupMasterKey())
                        : store.directThread(sent.destinationServiceId(), sent.destinationE164());
                    if (editTargetId != null && !editTargetId.isBlank() && edit.targetSentTimestamp() > 0L && editDm.body() != null) {
                        store.applyEdit(
                            editTargetId,
                            edit.targetSentTimestamp(),
                            acct.aci(),
                            editDm.body(),
                            sent.timestamp() > 0L ? sent.timestamp() : ts
                        );
                    }
                }
                if (sent.message() != null) {
                    SignalProtoWire.DataMessage dm = sent.message();
                    boolean isGroup = dm.groupMasterKey() != null && dm.groupMasterKey().length > 0;
                    String targetId = isGroup
                        ? "group:" + Base64.getUrlEncoder().withoutPadding().encodeToString(dm.groupMasterKey())
                        : store.directThread(sent.destinationServiceId(), sent.destinationE164());
                    if (targetId != null && !targetId.isBlank()) {
                        if (dm.reaction() != null && dm.reaction().targetSentTimestamp() > 0L) {
                            store.applyReaction(targetId, dm.reaction().targetSentTimestamp(), dm.reaction().targetAuthorAci(), acct.aci(), dm.reaction().emoji(), dm.reaction().remove());
                        }
                        if (dm.delete() != null && dm.delete().targetSentTimestamp() > 0L) {
                            store.applyDelete(targetId, dm.delete().targetSentTimestamp(), acct.aci(), true);
                        }
                        if ((dm.flags() & SignalProtoWire.DATA_FLAG_EXPIRATION_TIMER_UPDATE) != 0) {
                            store.updateChatSettings(targetId, null, null, null, null, Math.max(0, dm.expireTimer()));
                        }
                        if (hasMessageContent(dm)) {
                            String chatType = isGroup ? "group" : "direct";
                            String destNorm = normalizeAciServiceId(sent.destinationServiceId());
                            String label;
                            if (isGroup) {
                                label = null;
                            } else if (destNorm != null && destNorm.equalsIgnoreCase(normalizedSelf)) {
                                label = "Note to Self";
                            } else {
                                String resolvedDest = store.resolveContactDisplayName(sent.destinationServiceId());
                                label = resolvedDest != null
                                    ? resolvedDest
                                    : (sent.destinationE164() != null ? sent.destinationE164() : targetId);
                            }
                            String syncMsgId = "sync-" + (sent.timestamp() > 0L ? sent.timestamp() : ts);
                            List<SignalEncryptedStore.AttachmentRecord> attachments = convertPointersToRecords(syncMsgId, dm.attachments());
                            long quoteId = dm.quote() != null ? dm.quote().id() : 0L;
                            String quoteText = dm.quote() != null ? dm.quote().text() : null;
                            String quoteAuthor = dm.quote() != null ? dm.quote().authorAci() : null;
                            store.recordMessage(
                                targetId,
                                chatType,
                                label,
                                isGroup ? null : sent.destinationE164(),
                                isGroup ? null : sent.destinationServiceId(),
                                syncMsgId,
                                acct.aci(),
                                "You",
                                "outbound",
                                dm.body() == null ? "" : dm.body(),
                                sent.timestamp() > 0L ? sent.timestamp() : ts,
                                true,
                                attachments,
                                quoteId,
                                quoteText,
                                quoteAuthor,
                                Math.max(0, dm.expireTimer())
                            );
                            if (isGroup && dm.groupMasterKey().length == SignalEncryptedStore.GROUP_MASTER_KEY_BYTES) {
                                scheduleGroupRefreshIfNeeded(acct, targetId, dm.groupMasterKey());
                            }
                        }
                    }
                }
            }
        }

        int ingestSyncedContactsBlob(
            SignalEncryptedStore.AccountState acct,
            SignalProtoWire.AttachmentPointer blob
        ) throws BridgeException, IOException {
            if (blob == null || !store.matchesLinkedDevice(acct)) {
                markSync(SyncPart.CONTACTS, blob == null ? SyncStage.MISSING_BLOB : SyncStage.STALE);
                return 0;
            }
            SignalEncryptedStore.AttachmentRecord record = buildSyncBlobAttachmentRecord("sync_contacts_blob", blob);
            byte[] plaintext = downloadAndDecryptAttachment(record);
            markSync(SyncPart.CONTACTS, SyncStage.DECRYPTED);
            List<SignalProtoWire.ContactDetails> contacts = SignalProtoWire.decodeContactDetailsStream(
                plaintext,
                MAX_SYNC_CONTACTS
            );
            markSync(SyncPart.CONTACTS, contacts.isEmpty() ? SyncStage.NO_RECORDS : SyncStage.DECODED);
            int committed = store.upsertSyncedContacts(acct, contacts, MAX_SYNC_CONTACTS);
            if (committed > 0) markSync(SyncPart.CONTACTS, SyncStage.COMMITTED);
            else if (!contacts.isEmpty()) markSync(SyncPart.CONTACTS,
                store.matchesLinkedDevice(acct) ? SyncStage.NO_ELIGIBLE_ROWS : SyncStage.STALE);
            if (!contacts.isEmpty()) {
                scheduleEnrichmentPass(acct, false);
            }
            return committed;
        }

        int ingestSyncedGroupsBlob(
            SignalEncryptedStore.AccountState acct,
            SignalProtoWire.AttachmentPointer blob
        ) throws BridgeException, IOException {
            if (blob == null || !store.matchesLinkedDevice(acct)) {
                markSync(SyncPart.GROUPS, blob == null ? SyncStage.MISSING_BLOB : SyncStage.STALE);
                return 0;
            }
            SignalEncryptedStore.AttachmentRecord record = buildSyncBlobAttachmentRecord("sync_groups_blob", blob);
            byte[] plaintext = downloadAndDecryptAttachment(record);
            markSync(SyncPart.GROUPS, SyncStage.DECRYPTED);
            List<SignalProtoWire.GroupDetails> groups = SignalProtoWire.decodeGroupDetailsStream(
                plaintext,
                MAX_SYNC_GROUPS
            );
            markSync(SyncPart.GROUPS, groups.isEmpty() ? SyncStage.NO_RECORDS : SyncStage.DECODED);
            int committed = store.upsertSyncedGroups(acct, groups, MAX_SYNC_GROUPS);
            if (committed > 0) markSync(SyncPart.GROUPS, SyncStage.COMMITTED);
            else if (!groups.isEmpty()) markSync(SyncPart.GROUPS,
                store.matchesLinkedDevice(acct) ? SyncStage.NO_ELIGIBLE_ROWS : SyncStage.STALE);
            return committed;
        }

        private static SignalEncryptedStore.AttachmentRecord buildSyncBlobAttachmentRecord(
            String id,
            SignalProtoWire.AttachmentPointer blob
        ) {
            return new SignalEncryptedStore.AttachmentRecord(
                id,
                blob.contentType() == null || blob.contentType().isBlank()
                    ? "application/octet-stream"
                    : blob.contentType().trim(),
                null,
                Math.max(0, blob.size()),
                0,
                0,
                null,
                blob.cdnNumber(),
                blob.cdnKey(),
                blob.cdnId(),
                blob.key() != null && blob.key().length > 0 ? Base64.getEncoder().encodeToString(blob.key()) : null,
                blob.digest() != null && blob.digest().length > 0 ? Base64.getEncoder().encodeToString(blob.digest()) : null,
                blob.uploadTimestamp(),
                false
            );
        }

        private void importFailed(SyncPart part, SignalProtoWire.AttachmentPointer blob, Exception error) {
            ImportFailure reason = ImportFailure.LOCAL;
            if (error instanceof IOException) {
                reason = ImportFailure.PROTOBUF;
            } else if (error instanceof BridgeException bridge) {
                if (blob.key() == null || blob.key().length != SignalAttachmentCrypto.KEY_BYTES ||
                    blob.digest() == null || blob.digest().length != SignalAttachmentCrypto.DIGEST_BYTES) {
                    reason = ImportFailure.METADATA;
                } else if (blob.size() > SignalAttachmentCrypto.MAX_DOWNLOAD_PLAINTEXT_BYTES) {
                    reason = ImportFailure.SIZE_LIMIT;
                } else if (bridge.importFailure != null) {
                    reason = bridge.importFailure;
                } else if ("ATTACHMENT_DECRYPT_FAILED".equals(bridge.code)) {
                    reason = ImportFailure.DECRYPTION;
                }
            }
            try {
                syncTrace.accept("sync " + part.name() + " " + SyncStage.IMPORT_FAILED + " " + reason.name());
            } catch (RuntimeException ignored) {
            }
        }

        private void ingestSyncedContactsBlobQuietly(
            SignalEncryptedStore.AccountState acct,
            SignalProtoWire.AttachmentPointer blob
        ) {
            try {
                ingestSyncedContactsBlob(acct, blob);
            } catch (Exception failed) {
                importFailed(SyncPart.CONTACTS, blob, failed);
            }
        }

        private void ingestSyncedGroupsBlobQuietly(
            SignalEncryptedStore.AccountState acct,
            SignalProtoWire.AttachmentPointer blob
        ) {
            try {
                ingestSyncedGroupsBlob(acct, blob);
            } catch (Exception failed) {
                importFailed(SyncPart.GROUPS, blob, failed);
            }
        }

        boolean shouldAutoSyncOnColdEmptyConnect(SignalEncryptedStore.AccountState acct) {
            return store.matchesLinkedDevice(acct) && acct.deviceId() != PRIMARY_DEVICE_ID && store.chatCount() == 0
                && coldEmptySyncScheduled.compareAndSet(false, true);
        }

        private void scheduleInitialSyncOnColdEmptyConnectIfNeeded(SignalEncryptedStore.AccountState acct) {
            if (scheduler.isShutdown() || !shouldAutoSyncOnColdEmptyConnect(acct)) return;
            scheduler.schedule(initialSyncFor(acct), deviceSync.remainingCooldown(System.nanoTime()), TimeUnit.NANOSECONDS);
        }

        private static boolean hasMessageContent(SignalProtoWire.DataMessage dm) {
            return (dm.body() != null && !dm.body().isBlank())
                || (dm.attachments() != null && !dm.attachments().isEmpty());
        }

        private static List<SignalEncryptedStore.AttachmentRecord> convertPointersToRecords(
            String msgId,
            List<SignalProtoWire.AttachmentPointer> pointers
        ) {
            if (pointers == null || pointers.isEmpty()) return List.of();
            List<SignalEncryptedStore.AttachmentRecord> records = new ArrayList<>(pointers.size());
            for (int i = 0; i < pointers.size(); i++) {
                SignalProtoWire.AttachmentPointer ptr = pointers.get(i);
                if (ptr == null) continue;
                String attId = buildDeterministicAttachmentId(msgId, i, ptr);
                records.add(attachmentRecord(attId, ptr));
            }
            return records;
        }

        private static SignalEncryptedStore.AttachmentRecord attachmentRecord(
            String attId, SignalProtoWire.AttachmentPointer ptr
        ) {
            String type = ptr.contentType() == null || ptr.contentType().isBlank()
                ? "application/octet-stream"
                : ptr.contentType().trim();
            return new SignalEncryptedStore.AttachmentRecord(
                attId,
                type,
                sanitizeOptionalFileName(ptr.fileName()),
                Math.max(0, ptr.size()),
                Math.max(0, ptr.width()),
                Math.max(0, ptr.height()),
                ptr.caption() == null || ptr.caption().isBlank() ? null : ptr.caption(),
                ptr.cdnNumber(),
                ptr.cdnKey(),
                ptr.cdnId(),
                ptr.key() != null && ptr.key().length > 0 ? Base64.getEncoder().encodeToString(ptr.key()) : null,
                ptr.digest() != null && ptr.digest().length > 0 ? Base64.getEncoder().encodeToString(ptr.digest()) : null,
                ptr.uploadTimestamp(),
                (ptr.flags() & SignalProtoWire.ATTACHMENT_FLAG_VOICE_MESSAGE) != 0 && isAudioType(type)
            );
        }

        private static String buildDeterministicAttachmentId(
            String msgId,
            int index,
            SignalProtoWire.AttachmentPointer ptr
        ) {
            String seed = msgId + ":" + index + ":" + ptr.cdnNumber() + ":"
                + (ptr.cdnKey() == null ? ptr.cdnId() : ptr.cdnKey()) + ":"
                + (ptr.digest() == null ? "" : Base64.getEncoder().encodeToString(ptr.digest()));
            try {
                byte[] hash = SignalAttachmentCrypto.sha256(seed.getBytes(StandardCharsets.UTF_8));
                StringBuilder hex = new StringBuilder(36);
                hex.append("att_");
                for (int i = 0; i < 16; i++) {
                    hex.append(String.format(Locale.ROOT, "%02x", hash[i] & 0xff));
                }
                return hex.toString();
            } catch (GeneralSecurityException impossible) {
                return "att_" + UUID.randomUUID().toString().replace("-", "");
            }
        }

        private static String sanitizeOptionalFileName(String raw) {
            if (raw == null) return null;
            String cleaned = raw.trim().replace('\\', '/');
            int slash = cleaned.lastIndexOf('/');
            if (slash >= 0) {
                cleaned = cleaned.substring(slash + 1);
            }
            StringBuilder out = new StringBuilder(Math.min(cleaned.length(), 180));
            for (int i = 0; i < cleaned.length() && out.length() < 180; i++) {
                char ch = cleaned.charAt(i);
                if (ch >= 0x20 && ch != 0x7f) {
                    out.append(ch);
                }
            }
            String result = out.toString().trim();
            return result.isEmpty() ? null : result;
        }

        String resolveClientChat(String id) throws BridgeException {
            if (!SignalGroupRoutes.internal(id) && !SignalGroupRoutes.handle(id)) return id;
            if (SignalGroupRoutes.handle(id) && !unlinking && !scheduler.isShutdown()) {
                String target = store.resolveGroupHandle(id);
                if (target != null) return target;
            }
            throw new BridgeException(404, "Not Found", "NOT_FOUND", "Refresh Signal to reopen this group");
        }

        JSONObject clientReply(JSONObject reply) throws JSONException {
            return SignalGroupRoutes.forClient(store.account(), reply);
        }

        UnaryOperator<byte[]> prepareNativeChatList() {
            var account = store.account();
            var gate = deviceSync;
            return bytes -> unlinking || scheduler.isShutdown() || gate != deviceSync
                ? bytes : store.nativeChatList(account, bytes);
        }

        @Override public JSONObject listChats(int limit) throws JSONException {
            List<SignalEncryptedStore.ChatRecord> listed = store.listChats(limit);
            JSONArray chatsArr = new JSONArray();
            for (SignalEncryptedStore.ChatRecord chat : listed) {
                chatsArr.put(store.toPublicChatJson(chat));
            }
            return new JSONObject().put("ok", true).put("chats", chatsArr);
        }

        @Override public JSONObject listMessages(String chatId, int limit, long beforeMs) throws JSONException {
            JSONArray messagesArr = new JSONArray();
            for (SignalEncryptedStore.MessageRecord msg : store.listMessages(chatId, limit, beforeMs)) {
                messagesArr.put(store.toPublicMessageJson(msg));
            }
            return new JSONObject()
                .put("ok", true)
                .put("chatId", chatId)
                .put("messages", messagesArr);
        }

        @Override public JSONObject searchMessages(String query, int limit) throws JSONException {
            JSONArray results = new JSONArray();
            for (JSONObject item : store.searchMessages(query, limit)) {
                results.put(item);
            }
            return new JSONObject()
                .put("ok", true)
                .put("query", query)
                .put("results", results);
        }

        @Override public JSONObject sendMessage(String chatId, String text) throws BridgeException, JSONException {
            return deliverEncryptedMessage(chatId, text, List.of());
        }

        @Override public JSONObject sendMediaMessage(String chatId, String text, List<OutboundAttachment> attachments)
            throws BridgeException, JSONException {
            if (attachments == null || attachments.isEmpty()) {
                throw new BridgeException(400, "Bad Request", "INVALID_ARGUMENT", "At least one attachment is required");
            }
            if (attachments.size() > 4) {
                throw new BridgeException(400, "Bad Request", "INVALID_ARGUMENT", "At most 4 attachments per Signal message");
            }
            return deliverEncryptedMessage(chatId, text == null ? "" : text, attachments);
        }

        @Override public JSONObject getAttachment(String attachmentId) throws BridgeException, JSONException {
            SignalEncryptedStore.AccountState acct = store.account();
            if (acct == null || !acct.isLinked()) {
                throw new BridgeException(409, "Conflict", "NOT_LINKED", "Signal account is not linked");
            }
            if (!SignalAttachmentCrypto.isValidAttachmentId(attachmentId)) {
                throw new BridgeException(400, "Bad Request", "INVALID_ARGUMENT", "Invalid attachment id");
            }
            String safeId = attachmentId.trim();
            SignalEncryptedStore.AttachmentRecord record = store.findAttachment(safeId);
            if (record == null) {
                throw new BridgeException(404, "Not Found", "ATTACHMENT_NOT_FOUND", "Attachment not found");
            }
            byte[] plaintext = store.getAttachmentBlob(safeId);
            if (plaintext == null) {
                plaintext = downloadAndDecryptAttachment(record);
                store.putAttachmentBlob(safeId, plaintext);
            }
            return new JSONObject()
                .put("ok", true)
                .put("attachment", record.toPublicJson(true))
                .put("dataBase64", Base64.getEncoder().encodeToString(plaintext));
        }

        byte[] downloadAndDecryptAttachment(SignalEncryptedStore.AttachmentRecord record) throws BridgeException {
            if (record.keyBase64() == null || record.digestBase64() == null) {
                throw new BridgeException(502, "Bad Gateway", "ATTACHMENT_METADATA_INCOMPLETE", "Attachment missing E2EE key or digest");
            }
            byte[] key64;
            byte[] digest32;
            try {
                key64 = Base64.getDecoder().decode(record.keyBase64());
                digest32 = Base64.getDecoder().decode(record.digestBase64());
            } catch (IllegalArgumentException invalid) {
                throw new BridgeException(502, "Bad Gateway", "ATTACHMENT_METADATA_INCOMPLETE", "Corrupt attachment key or digest");
            }
            byte[] ciphertext;
            try {
                ciphertext = cdnClient.download(
                    record.cdnNumber(),
                    record.cdnKey(),
                    record.cdnId(),
                    SignalAttachmentCrypto.MAX_CIPHERTEXT_BYTES
                );
            } catch (IOException failed) {
                throw new BridgeException(
                    502,
                    "Bad Gateway",
                    "ATTACHMENT_DOWNLOAD_FAILED",
                    failed.getMessage() == null ? "Signal CDN download failed" : failed.getMessage(),
                    downloadFailure(failed)
                );
            }
            try {
                return SignalAttachmentCrypto.decrypt(
                    ciphertext,
                    key64,
                    digest32,
                    record.size(),
                    SignalAttachmentCrypto.MAX_DOWNLOAD_PLAINTEXT_BYTES
                );
            } catch (GeneralSecurityException | IllegalArgumentException invalid) {
                throw new BridgeException(
                    502,
                    "Bad Gateway",
                    "ATTACHMENT_DECRYPT_FAILED",
                    invalid.getMessage() == null ? "Attachment integrity or decryption failed" : invalid.getMessage()
                );
            }
        }

        UploadedAttachmentBundle prepareAndUploadAttachments(
            List<OutboundAttachment> attachments,
            UploadFormProvider uploadFormProvider
        ) throws BridgeException {
            long totalRawBytes = 0L;
            for (OutboundAttachment item : attachments) {
                if (item == null || item.data() == null || item.data().length == 0) {
                    throw new BridgeException(400, "Bad Request", "INVALID_ARGUMENT", "Attachment payload must not be empty");
                }
                totalRawBytes += item.data().length;
                if (totalRawBytes > SignalAttachmentCrypto.MAX_MESSAGE_UPLOAD_PLAINTEXT_BYTES) {
                    throw new BridgeException(413, "Payload Too Large", "PAYLOAD_TOO_LARGE", "Attachments in one message exceed the 4 MiB total");
                }
            }

            List<SignalProtoWire.AttachmentPointer> pointers = new ArrayList<>(attachments.size());
            List<SignalEncryptedStore.AttachmentRecord> records = new ArrayList<>(attachments.size());
            Map<String, byte[]> plaintextById = new LinkedHashMap<>();

            for (OutboundAttachment item : attachments) {
                String contentType = (item.contentType() == null || item.contentType().isBlank())
                    ? "application/octet-stream"
                    : item.contentType().trim();
                String safeName = sanitizeOptionalFileName(item.fileName());
                String safeCaption = (item.caption() == null || item.caption().isBlank()) ? null : item.caption().trim();
                SignalAttachmentCrypto.EncryptedAttachment encrypted;
                try {
                    encrypted = SignalAttachmentCrypto.encrypt(item.data());
                } catch (GeneralSecurityException | IllegalArgumentException failed) {
                    throw new BridgeException(500, "Internal Server Error", "ATTACHMENT_ENCRYPT_FAILED", failed.getMessage());
                }

                SignalAttachmentCdnClient.UploadResult uploaded;
                try {
                    SignalAttachmentCdnClient.UploadForm form = uploadFormProvider.fetchUploadForm();
                    uploaded = cdnClient.upload(form, encrypted.ciphertext());
                } catch (IOException failed) {
                    throw new BridgeException(
                        502,
                        "Bad Gateway",
                        "ATTACHMENT_UPLOAD_FAILED",
                        failed.getMessage() == null ? "Signal CDN attachment upload failed" : failed.getMessage()
                    );
                }

                SignalProtoWire.AttachmentPointer pointer = new SignalProtoWire.AttachmentPointer(
                    uploaded.cdnId(),
                    uploaded.cdnKey(),
                    uploaded.cdnNumber(),
                    contentType,
                    encrypted.key(),
                    encrypted.plaintextSize(),
                    encrypted.digest(),
                    safeName,
                    item.voiceNote() ? SignalProtoWire.ATTACHMENT_FLAG_VOICE_MESSAGE : 0,
                    Math.max(0, item.width()),
                    Math.max(0, item.height()),
                    safeCaption,
                    uploaded.uploadTimestamp()
                );
                String attId = "att_" + UUID.randomUUID().toString().replace("-", "");
                pointers.add(pointer);
                records.add(attachmentRecord(attId, pointer));
                plaintextById.put(attId, item.data());
            }
            return new UploadedAttachmentBundle(pointers, records, plaintextById);
        }

        private SignalAttachmentCdnClient.UploadForm requestUploadForm(AuthenticatedChatConnection conn) throws IOException {
            String[] endpoints = new String[] { "/v4/attachments/form/upload", "/v3/attachments/form/upload" };
            int[] defaultCdns = new int[] { 3, 2 };
            IOException lastFailure = null;
            for (int i = 0; i < endpoints.length; i++) {
                try {
                    ChatConnection.Request req = new ChatConnection.Request(
                        "GET",
                        endpoints[i],
                        Collections.emptyMap(),
                        null,
                        NETWORK_OP_TIMEOUT_MS
                    );
                    ChatConnection.Response resp = conn.send(req).get(NETWORK_OP_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                    if (resp.status() == 404 && i + 1 < endpoints.length) {
                        continue;
                    }
                    if (resp.status() < 200 || resp.status() >= 300) {
                        lastFailure = new IOException("Signal upload form request failed with HTTP " + resp.status());
                        continue;
                    }
                    JSONObject json = new JSONObject(new String(resp.body(), StandardCharsets.UTF_8));
                    return SignalAttachmentCdnClient.parseUploadForm(defaultCdns[i], json);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IOException("Interrupted requesting Signal attachment upload form", interrupted);
                } catch (Exception failed) {
                    lastFailure = new IOException("Failed requesting Signal attachment upload form", failed);
                }
            }
            throw lastFailure != null ? lastFailure : new IOException("Signal attachment upload form unavailable");
        }

        private JSONObject deliverEncryptedMessage(String chatId, String text, List<OutboundAttachment> attachments)
            throws BridgeException, JSONException {
            return deliverDataMessage(chatId, text, attachments, null, null, null, 0, null);
        }

        private AuthenticatedChatConnection requireConnectedChat() throws BridgeException {
            SignalEncryptedStore.AccountState acct = store.account();
            if (acct == null || !acct.isLinked()) {
                throw new BridgeException(409, "Conflict", "NOT_LINKED", "Signal account is not linked");
            }
            AuthenticatedChatConnection conn = authConnection;
            if (conn == null || !websocketConnected) {
                connectAuthenticatedChatQuietly();
                conn = authConnection;
            }
            if (conn == null) {
                throw new BridgeException(502, "Bad Gateway", "UPSTREAM_ERROR", "Signal is currently offline. Reconnecting…");
            }
            return conn;
        }

        private JSONObject deliverDataMessage(
            String chatId,
            String text,
            List<OutboundAttachment> attachments,
            SignalProtoWire.Quote quote,
            SignalProtoWire.Reaction reaction,
            SignalProtoWire.Delete delete,
            int flags,
            Integer expireTimerOverride
        ) throws BridgeException, JSONException {
            SignalEncryptedStore.AccountState acct = store.account();
            if (acct == null || !acct.isLinked()) {
                throw new BridgeException(409, "Conflict", "NOT_LINKED", "Signal account is not linked");
            }
            SignalEncryptedStore.ChatRecord existingChat = store.findChat(chatId);
            boolean isGroup = chatId.startsWith("group:") || (existingChat != null && "group".equals(existingChat.type()));
            byte[] groupMasterKey = isGroup ? decodeGroupMasterKey(chatId) : null;
            Delivery delivery = deliveryFor(acct, chatId, existingChat, groupMasterKey);
            List<ServiceId> recipientServiceIds = delivery.recipients();
            AuthenticatedChatConnection activeConn = delivery.connection();

            UploadedAttachmentBundle uploaded = (attachments == null || attachments.isEmpty())
                ? new UploadedAttachmentBundle(List.of(), List.of(), Map.of())
                : prepareAndUploadAttachments(attachments, () -> requestUploadForm(activeConn));
            if (isGroup && !uploaded.pointers().isEmpty() && !delivery.equals(deliveryFor(acct, chatId, existingChat, groupMasterKey))) {
                throw new BridgeException(409, "Conflict", "GROUP_CHANGED", "Signal group changed during upload");
            }

            long timestamp = System.currentTimeMillis();
            String safeText = text == null ? "" : text;
            String wireBody = (safeText.isEmpty() && (!uploaded.pointers().isEmpty() || reaction != null || delete != null || flags != 0))
                ? null
                : safeText;
            int expireTimer = expireTimerOverride != null
                ? Math.max(0, expireTimerOverride)
                : delivery.expireTimer();

            SignalProtoWire.DataMessage dataMessage = new SignalProtoWire.DataMessage(
                wireBody,
                timestamp,
                groupMasterKey,
                uploaded.pointers(),
                flags,
                expireTimer,
                quote,
                reaction,
                delete,
                delivery.revision()
            );
            byte[] paddedContent = SignalProtoWire.padMessage(SignalProtoWire.encodeDataContent(dataMessage));
            SignalProtocolAddress localAddress = new SignalProtocolAddress(acct.aci(), acct.deviceId());

            try {
                sendToEach(recipientServiceIds, () -> activeConn == authConnection && websocketConnected, recipient -> {
                    if (isGroup) requireCurrentGroupLink(acct, activeConn);
                    sendToRecipientWithRetry(activeConn, localAddress, recipient, paddedContent, timestamp);
                });
                if (isGroup) requireCurrentLink(acct);

                String syncDestAci = isGroup ? null : recipientServiceIds.get(0).toServiceIdString();
                String syncDestE164 = isGroup ? null : (existingChat != null ? existingChat.number() : null);
                sendSyncCopyToOwnDevicesQuietly(activeConn, acct, localAddress, timestamp,
                    SignalProtoWire.encodeSyncSentContent(syncDestAci, syncDestE164, timestamp, dataMessage));

                for (Map.Entry<String, byte[]> entry : uploaded.plaintextById().entrySet()) {
                    store.putAttachmentBlob(entry.getKey(), entry.getValue());
                }

                String targetChatId = existingChat != null
                    ? existingChat.id()
                    : (isGroup ? chatId : recipientServiceIds.get(0).toServiceIdString());

                if (reaction != null || delete != null || (flags & SignalProtoWire.DATA_FLAG_EXPIRATION_TIMER_UPDATE) != 0) {
                    return new JSONObject().put("ok", true).put("sent", true).put("timestamp", timestamp);
                }

                SignalEncryptedStore.MessageRecord saved = store.recordMessage(
                    targetChatId,
                    isGroup ? "group" : (existingChat != null ? existingChat.type() : "direct"),
                    isGroup ? (existingChat != null ? existingChat.title() : targetChatId) : (existingChat != null ? existingChat.title() : targetChatId),
                    isGroup ? null : (existingChat != null ? existingChat.number() : null),
                    isGroup ? null : recipientServiceIds.get(0).toServiceIdString(),
                    "out-" + timestamp + "-" + UUID.randomUUID(),
                    acct.aci(),
                    "You",
                    "outbound",
                    safeText,
                    timestamp,
                    true,
                    uploaded.records(),
                    quote != null ? quote.id() : 0L,
                    quote != null ? quote.text() : null,
                    quote != null ? quote.authorAci() : null,
                    expireTimer
                );
                return new JSONObject()
                    .put("ok", true)
                    .put("sent", true)
                    .put("message", store.toPublicMessageJson(saved));
            } catch (BridgeException known) {
                throw known;
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new BridgeException(502, "Bad Gateway", "UPSTREAM_ERROR", "Signal send interrupted");
            } catch (Exception failed) {
                String msg = failed.getMessage() == null ? "Could not send Signal message" : failed.getMessage();
                throw new BridgeException(502, "Bad Gateway", "UPSTREAM_ERROR", msg);
            }
        }

        private void requireTrustedRecipients(List<ServiceId> recipients) throws BridgeException {
            for (ServiceId recipient : recipients) {
                if ("changed".equals(store.getSafetyState(recipient.toServiceIdString()))) {
                    throw new BridgeException(409, "Conflict", "SAFETY_NUMBER_CHANGED",
                        "Review the changed Signal safety number before sending");
                }
            }
        }

        private record Delivery(AuthenticatedChatConnection connection, List<ServiceId> recipients, int revision, int expireTimer) {}

        private void requireCurrentGroupLink(SignalEncryptedStore.AccountState acct, AuthenticatedChatConnection connection)
            throws BridgeException {
            requireCurrentLink(acct);
            if (connection != authConnection || !websocketConnected) throw retiredLink();
        }

        private void requireCurrentLink(SignalEncryptedStore.AccountState acct) throws BridgeException {
            if (unlinking || scheduler.isShutdown() || !store.matchesLinkedDevice(acct)) throw retiredLink();
        }

        @FunctionalInterface
        interface RecipientSend {
            void to(ServiceId recipient) throws Exception;
        }

        /**
         * Sends to every recipient, so one who cannot be reached costs nobody else the message. Fails when none got it
         * or when the connection was lost before all did.
         */
        static void sendToEach(List<ServiceId> recipients, BooleanSupplier connected, RecipientSend send) throws Exception {
            Exception failure = null;
            int failed = 0;
            for (ServiceId recipient : recipients) {
                try {
                    send.to(recipient);
                } catch (InterruptedException interrupted) {
                    throw interrupted;
                } catch (Exception unreachable) {
                    if (!connected.getAsBoolean()) throw unreachable;
                    if (failure == null) failure = unreachable;
                    failed += 1;
                }
            }
            if (failure == null) return;
            if (failed == recipients.size()) throw failure;
            Log.w(TAG, "Signal message did not reach " + failed + " of " + recipients.size() + " recipients");
        }

        private Delivery deliveryFor(
            SignalEncryptedStore.AccountState acct, String chatId, SignalEncryptedStore.ChatRecord existingChat, byte[] groupKey
        ) throws BridgeException {
            if (groupKey == null) {
                List<ServiceId> direct = directRecipients(chatId, existingChat);
                requireTrustedRecipients(direct);
                return new Delivery(requireConnectedChat(), direct, 0, existingChat == null ? 0 : Math.max(0, existingChat.disappearingSeconds()));
            }
            AuthenticatedChatConnection connection = requireConnectedChat();
            requireCurrentGroupLink(acct, connection);
            try {
                GroupAuthCredential credential = requestGroupAuthCredential(connection);
                if (credential == null) throw new IOException("Missing group credential");
                requireCurrentGroupLink(acct, connection);
                SignalStorageService.GroupV2Details details = readGroupV2(
                    acct, groupKey, credential.redemptionTime(), credential.credentialBytes()
                );
                requireCurrentGroupLink(acct, connection);
                List<ServiceId> peers = details.recipientsFor(normalizeAciServiceId(acct.aci()));
                requireTrustedRecipients(peers);
                return new Delivery(connection, peers, details.revision(), details.disappearingSeconds());
            } catch (BridgeException known) {
                throw known;
            } catch (Exception failure) {
                if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
                throw new BridgeException(409, "Conflict", "GROUP_UNAVAILABLE", "Could not verify current Signal group membership");
            }
        }

        private static List<ServiceId> directRecipients(String chatId, SignalEncryptedStore.ChatRecord existingChat)
            throws BridgeException {
            String recipientIdStr = existingChat != null && existingChat.aci() != null ? existingChat.aci() : chatId;
            try {
                return List.of(parseServiceIdNormalized(recipientIdStr));
            } catch (ServiceId.InvalidServiceIdException invalid) {
                throw new BridgeException(400, "Bad Request", "INVALID_ARGUMENT", "Invalid Signal recipient or chat");
            }
        }

        private static ServiceId parseServiceIdNormalized(String raw) throws ServiceId.InvalidServiceIdException {
            String trimmed = raw == null ? "" : raw.trim();
            if (trimmed.startsWith("aci:")) {
                trimmed = trimmed.substring(4);
            }
            return ServiceId.parseFromString(trimmed);
        }

        /** Finds the stored group a typing message names by the public identifier derived from its master key. */
        private String groupChatFor(byte[] groupIdentifier) {
            for (SignalEncryptedStore.ChatRecord chat : store.listChats(200)) {
                if (!SignalGroupRoutes.internal(chat.id())) continue;
                try {
                    byte[] derived = GroupSecretParams.deriveFromMasterKey(new GroupMasterKey(decodeGroupMasterKey(chat.id())))
                        .getPublicParams().getGroupIdentifier().serialize();
                    if (Arrays.equals(derived, groupIdentifier)) return chat.id();
                } catch (BridgeException | InvalidInputException invalid) {
                    continue;
                }
            }
            return null;
        }

        private static byte[] decodeGroupMasterKey(String chatId) throws BridgeException {
            String raw = chatId.startsWith("group:") ? chatId.substring("group:".length()) : chatId;
            if (raw.isBlank()) {
                throw new BridgeException(400, "Bad Request", "INVALID_ARGUMENT", "Invalid Signal group identifier");
            }
            byte[] decoded;
            try {
                decoded = Base64.getUrlDecoder().decode(raw);
            } catch (IllegalArgumentException badBase64) {
                decoded = new byte[0];
            }
            if (decoded.length != SignalEncryptedStore.GROUP_MASTER_KEY_BYTES) {
                throw new BridgeException(400, "Bad Request", "INVALID_ARGUMENT", "Invalid Signal group identifier");
            }
            return decoded;
        }

        /**
         * Sends an encrypted payload to {@code recipientServiceId}, handling Signal 409 MismatchedDevices and
         * 410 StaleDevices responses with bounded session cleanup, prekey refresh, and retry.
         */
        private void sendToRecipientWithRetry(
            AuthenticatedChatConnection conn,
            SignalProtocolAddress localAddress,
            ServiceId recipientServiceId,
            byte[] paddedContent,
            long timestamp
        ) throws Exception {
            AuthKeysService keysService = new AuthKeysService(conn);
            AuthMessagesService messagesService = new AuthMessagesService(conn);
            BooleanSupplier current = () -> !unlinking && !scheduler.isShutdown() && authConnection == conn && websocketConnected;
            String recipientKey = recipientServiceId.toServiceIdString();

            for (int attempt = 0; attempt < MAX_MISMATCH_RETRY_ATTEMPTS; attempt++) {
                if (!current.getAsBoolean()) throw new IOException("Signal session ended");
                requireTrustedRecipients(List.of(recipientServiceId));
                List<Integer> targetDevices = store.getAllDeviceSessionIds(recipientKey);
                if (recipientKey.equals(localAddress.getName())) targetDevices.remove(Integer.valueOf(localAddress.getDeviceId()));
                if (targetDevices.isEmpty()) {
                    targetDevices = fetchAndEstablishSessions(keysService, localAddress, recipientServiceId, DeviceSpecifier.AllDevices.INSTANCE, current);
                }
                List<SingleOutboundMessage<CiphertextMessage>> outbound = new ArrayList<>(targetDevices.size());
                for (int targetDeviceId : targetDevices) {
                    SignalProtocolAddress remoteAddr = new SignalProtocolAddress(recipientServiceId, targetDeviceId);
                    SessionCipher cipher = new SessionCipher(store, localAddress, remoteAddr);
                    CiphertextMessage encrypted = cipher.encrypt(paddedContent);
                    int remoteRegId = cipher.getRemoteRegistrationId();
                    outbound.add(new SingleOutboundMessage<>(targetDeviceId, remoteRegId, encrypted));
                }

                if (!current.getAsBoolean()) throw new IOException("Signal session ended");
                RequestResult<?, ?> sendResult = messagesService
                    .sendMessage(recipientServiceId, timestamp, outbound, false, false)
                    .get(NETWORK_OP_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                if (sendResult instanceof RequestResult.Success<?>) {
                    return;
                }
                if (sendResult instanceof RequestResult.ApplicationError appErr
                    && appErr.getCause() instanceof MismatchedDeviceException mismatch
                    && attempt + 1 < MAX_MISMATCH_RETRY_ATTEMPTS) {
                    reconcileMismatchedDevices(keysService, localAddress, recipientServiceId, mismatch, current);
                    continue;
                }
                if (sendResult instanceof RequestResult.RetryableNetworkError && attempt + 1 < MAX_MISMATCH_RETRY_ATTEMPTS) {
                    continue;
                }
                throw new BridgeException(502, "Bad Gateway", "UPSTREAM_ERROR", "Signal could not deliver the message");
            }
            throw new BridgeException(502, "Bad Gateway", "UPSTREAM_ERROR", "Signal could not deliver after updating device keys");
        }

        private List<Integer> fetchAndEstablishSessions(
            AuthKeysService keysService,
            SignalProtocolAddress localAddress,
            ServiceId recipientServiceId,
            DeviceSpecifier specifier,
            BooleanSupplier current
        ) throws Exception {
            if (!current.getAsBoolean()) throw new IOException("Signal session ended");
            RequestResult<Pair<IdentityKey, List<PreKeyBundle>>, ?> preKeysResult = keysService
                .getPreKeys(recipientServiceId, specifier)
                .get(NETWORK_OP_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            if (!(preKeysResult instanceof RequestResult.Success<?> success)) {
                throw new BridgeException(502, "Bad Gateway", "UPSTREAM_ERROR", "Could not fetch recipient encryption keys");
            }
            @SuppressWarnings("unchecked")
            Pair<IdentityKey, List<PreKeyBundle>> pair = (Pair<IdentityKey, List<PreKeyBundle>>) success.getResult();
            List<PreKeyBundle> bundles = pair.getSecond();
            List<Integer> devices = new ArrayList<>(bundles.size());
            for (PreKeyBundle bundle : bundles) {
                if (!current.getAsBoolean()) throw new IOException("Signal session ended");
                SignalProtocolAddress remoteAddr = new SignalProtocolAddress(recipientServiceId, bundle.getDeviceId());
                if (remoteAddr.equals(localAddress)) continue;
                establishSession(store, localAddress, remoteAddr, bundle);
                devices.add(bundle.getDeviceId());
            }
            return devices;
        }

        static void establishSession(
            SignalProtocolStore store,
            SignalProtocolAddress localAddress,
            SignalProtocolAddress remoteAddress,
            PreKeyBundle bundle
        ) throws InvalidKeyException, UntrustedIdentityException {
            new SessionBuilder(store, remoteAddress, localAddress).process(bundle);
        }

        private void reconcileMismatchedDevices(
            AuthKeysService keysService,
            SignalProtocolAddress localAddress,
            ServiceId fallbackRecipient,
            MismatchedDeviceException mismatch,
            BooleanSupplier current
        ) throws Exception {
            if (!current.getAsBoolean()) throw new IOException("Signal session ended");
            MismatchedDeviceException.Entry[] entries = mismatch.getEntries();
            if (entries == null || entries.length == 0) {
                store.deleteAllSessions(fallbackRecipient.toServiceIdString());
                fetchAndEstablishSessions(keysService, localAddress, fallbackRecipient, DeviceSpecifier.AllDevices.INSTANCE, current);
                return;
            }
            for (MismatchedDeviceException.Entry entry : entries) {
                if (!current.getAsBoolean()) throw new IOException("Signal session ended");
                ServiceId accountId = entry.getAccount() != null ? entry.getAccount() : fallbackRecipient;
                if (entry.getExtraDevices() != null) {
                    for (int extraId : entry.getExtraDevices()) {
                        store.deleteSession(new SignalProtocolAddress(accountId, extraId));
                    }
                }
                Set<Integer> toFetch = new LinkedHashSet<>();
                if (entry.getStaleDevices() != null) {
                    for (int staleId : entry.getStaleDevices()) {
                        store.deleteSession(new SignalProtocolAddress(accountId, staleId));
                        toFetch.add(staleId);
                    }
                }
                if (entry.getMissingDevices() != null) {
                    for (int missingId : entry.getMissingDevices()) {
                        toFetch.add(missingId);
                    }
                }
                for (int deviceId : toFetch) {
                    fetchAndEstablishSessions(keysService, localAddress, accountId, new DeviceSpecifier.SpecificDevice(deviceId), current);
                }
            }
        }

        @Override public SignalDeviceSync.Request prepareSync() {
            AuthenticatedChatConnection conn = authConnection;
            SignalDeviceSync gate = deviceSync;
            return active -> {
                if (gate != deviceSync || !active.getAsBoolean()) return dispatchResult(SignalDeviceSync.Result.STALE);
                SignalEncryptedStore.AccountState acct = store.account();
                boolean connected = conn != null && authConnection == conn && websocketConnected;
                BooleanSupplier current = () -> !unlinking && !scheduler.isShutdown() && conn == authConnection
                    && websocketConnected && gate == deviceSync && active.getAsBoolean() && store.matchesLinkedDevice(acct);
                SignalDeviceSync.Result result = dispatchResult(gate.request(acct, connected, System.nanoTime(), current, (type, timestamp) -> {
                    boolean accepted = sendSyncContentToOwnDevicesQuietly(conn, acct,
                        new SignalProtocolAddress(acct.aci(), acct.deviceId()),
                        SignalProtoWire.encodeSyncRequestContent(type), timestamp, true, current);
                    SyncStage stage = accepted ? SyncStage.TRANSPORT_ACCEPTED : SyncStage.TRANSPORT_UNCONFIRMED;
                    if (type == SignalProtoWire.SYNC_REQUEST_CONTACTS) markSync(SyncPart.CONTACTS, stage);
                    return accepted;
                }));
                if (result == SignalDeviceSync.Result.REQUESTED && acct != null) {
                    scheduleEnrichmentPass(acct, true);
                }
                return result;
            };
        }

        Runnable initialSyncFor(SignalEncryptedStore.AccountState acct) {
            var gate = deviceSync;
            BooleanSupplier current = () -> !scheduler.isShutdown() && !unlinking && gate == deviceSync
                && store.matchesLinkedDevice(acct);
            return () -> {
                SignalDeviceSync.Result result;
                try {
                    if (!current.getAsBoolean() || gate.requested()) return;
                    result = prepareSync().dispatch(current);
                } catch (IllegalStateException unavailable) {
                    result = SignalDeviceSync.Result.STALE;
                }
                if (result == SignalDeviceSync.Result.OFFLINE || result == SignalDeviceSync.Result.STALE) {
                    synchronized (stateLock) {
                        if (current.getAsBoolean()) coldEmptySyncScheduled.set(false);
                    }
                }
            };
        }

        private void sendSyncCopyToOwnDevicesQuietly(
            AuthenticatedChatConnection conn,
            SignalEncryptedStore.AccountState acct,
            SignalProtocolAddress localAddress,
            long timestamp,
            byte[] encodedSync
        ) {
            sendSyncContentToOwnDevicesQuietly(conn, acct, localAddress, encodedSync, timestamp, false,
                () -> !unlinking && !scheduler.isShutdown() && authConnection == conn && websocketConnected
                    && store.matchesLinkedDevice(acct));
        }

        private boolean sendSyncContentToOwnDevicesQuietly(
            AuthenticatedChatConnection conn,
            SignalEncryptedStore.AccountState acct,
            SignalProtocolAddress localAddress,
            byte[] encodedSyncContent,
            long timestamp,
            boolean ensurePrimaryDevice,
            BooleanSupplier current
        ) {
            try {
                if (!current.getAsBoolean()) return false;
                ServiceId selfId = parseServiceIdNormalized(acct.aci());
                String selfKey = selfId.toServiceIdString();
                AuthKeysService keysService = new AuthKeysService(conn);
                AuthMessagesService messagesService = new AuthMessagesService(conn);
                byte[] syncPadded = SignalProtoWire.padMessage(encodedSyncContent);

                for (int attempt = 0; attempt < MAX_MISMATCH_RETRY_ATTEMPTS; attempt++) {
                    List<Integer> ownDevices = new ArrayList<>();
                    for (int devId : store.getAllDeviceSessionIds(selfKey)) {
                        if (devId != acct.deviceId()) ownDevices.add(devId);
                    }
                    boolean needsPrimaryFetch = ensurePrimaryDevice
                        && acct.deviceId() != PRIMARY_DEVICE_ID
                        && !ownDevices.contains(PRIMARY_DEVICE_ID);
                    if (ownDevices.isEmpty() || needsPrimaryFetch) {
                        List<Integer> fetched = fetchAndEstablishSessions(
                            keysService,
                            localAddress,
                            selfId,
                            DeviceSpecifier.AllDevices.INSTANCE,
                            current
                        );
                        ownDevices.clear();
                        for (int devId : fetched) {
                            if (devId != acct.deviceId()) ownDevices.add(devId);
                        }
                    }
                    if (!current.getAsBoolean() || ownDevices.isEmpty()
                        || (ensurePrimaryDevice && !ownDevices.contains(PRIMARY_DEVICE_ID))) return false;

                    List<SingleOutboundMessage<CiphertextMessage>> syncOutbound = new ArrayList<>();
                    for (int ownDeviceId : ownDevices) {
                        SignalProtocolAddress siblingAddr = new SignalProtocolAddress(selfId, ownDeviceId);
                        SessionCipher cipher = new SessionCipher(store, localAddress, siblingAddr);
                        CiphertextMessage encrypted = cipher.encrypt(syncPadded);
                        syncOutbound.add(new SingleOutboundMessage<>(ownDeviceId, cipher.getRemoteRegistrationId(), encrypted));
                    }
                    if (syncOutbound.isEmpty() || !current.getAsBoolean()) return false;
                    RequestResult<?, ?> syncRes = messagesService
                        .sendSyncMessage(timestamp, syncOutbound, false)
                        .get(NETWORK_OP_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                    if (!current.getAsBoolean()) return false;
                    if (syncRes instanceof RequestResult.Success<?>) return true;
                    if (syncRes instanceof RequestResult.ApplicationError appErr
                        && appErr.getCause() instanceof MismatchedDeviceException mismatch
                        && attempt + 1 < MAX_MISMATCH_RETRY_ATTEMPTS) {
                        reconcileMismatchedDevices(keysService, localAddress, selfId, mismatch, current);
                        continue;
                    }
                    return false;
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } catch (Exception failed) {
                Log.w(TAG, "Signal sync send to own devices failed: " + failed.getClass().getSimpleName());
            }
            return false;
        }

        // ---- Expanded Signal endpoints ----

        @Override public JSONObject pollEvents(long afterSeq, int limit) throws JSONException {
            return store.pollEvents(afterSeq, limit);
        }

        private SignalEncryptedStore.MessageRecord requireTarget(String chatId, long timestamp, boolean own)
            throws BridgeException {
            SignalEncryptedStore.MessageRecord target = store.findMessage(chatId, timestamp);
            if (target == null || target.deletedForMe() || target.deletedForEveryone() || target.senderId().isBlank()) {
                throw new BridgeException(409, "Conflict", "MESSAGE_UNAVAILABLE", "Select a current Signal message");
            }
            if (own) {
                SignalEncryptedStore.AccountState account = store.account();
                if (account == null || !"outbound".equals(target.direction()) || !target.senderId().equalsIgnoreCase(account.aci())) {
                    throw new BridgeException(403, "Forbidden", "NOT_AUTHOR", "Only the author can change this message");
                }
            }
            return target;
        }

        @Override public JSONObject replyMessage(String chatId, long replyToTimestamp, String text)
            throws BridgeException, JSONException {
            SignalEncryptedStore.MessageRecord target = requireTarget(chatId, replyToTimestamp, false);
            SignalProtoWire.Quote quote = new SignalProtoWire.Quote(replyToTimestamp, target.senderId(), target.text());
            return deliverDataMessage(chatId, text, List.of(), quote, null, null, 0, null);
        }

        @Override public JSONObject reactMessage(String chatId, long targetTimestamp, String emoji, boolean remove)
            throws BridgeException, JSONException {
            SignalEncryptedStore.AccountState acct = store.account();
            if (acct == null || !acct.isLinked()) {
                throw new BridgeException(409, "Conflict", "NOT_LINKED", "Signal account is not linked");
            }
            SignalEncryptedStore.MessageRecord target = requireTarget(chatId, targetTimestamp, false);
            String targetAuthor = target.senderId();
            SignalProtoWire.Reaction reaction = new SignalProtoWire.Reaction(emoji, remove, targetAuthor, target.latestRevision());
            deliverDataMessage(chatId, "", List.of(), null, reaction, null, 0, null);
            SignalEncryptedStore.MessageRecord updated = store.applyReaction(chatId, targetTimestamp, targetAuthor, acct.aci(), emoji, remove);
            JSONObject resp = new JSONObject().put("ok", true);
            if (updated == null) throw new BridgeException(409, "Conflict", "MESSAGE_UNAVAILABLE", "Signal message changed");
            return resp.put("message", store.toPublicMessageJson(updated));
        }

        @Override public JSONObject editMessage(String chatId, long targetTimestamp, String newText)
            throws BridgeException, JSONException {
            SignalEncryptedStore.AccountState acct = store.account();
            if (acct == null || !acct.isLinked()) {
                throw new BridgeException(409, "Conflict", "NOT_LINKED", "Signal account is not linked");
            }
            long targetRevision = requireTarget(chatId, targetTimestamp, true).latestRevision();
            SignalEncryptedStore.ChatRecord existingChat = store.findChat(chatId);
            boolean isGroup = chatId.startsWith("group:") || (existingChat != null && "group".equals(existingChat.type()));
            byte[] groupMasterKey = isGroup ? decodeGroupMasterKey(chatId) : null;
            Delivery delivery = deliveryFor(acct, chatId, existingChat, groupMasterKey);
            AuthenticatedChatConnection activeConn = delivery.connection();
            long now = System.currentTimeMillis();
            SignalProtoWire.DataMessage editedData = new SignalProtoWire.DataMessage(
                newText, now, groupMasterKey, List.of(), 0, isGroup ? delivery.expireTimer() : 0,
                null, null, null, delivery.revision()
            );
            byte[] padded = SignalProtoWire.padMessage(SignalProtoWire.encodeEditContent(targetRevision, editedData));
            SignalProtocolAddress localAddress = new SignalProtocolAddress(acct.aci(), acct.deviceId());
            try {
                sendToEach(delivery.recipients(), () -> activeConn == authConnection && websocketConnected, recipient -> {
                    if (isGroup) requireCurrentGroupLink(acct, activeConn);
                    sendToRecipientWithRetry(activeConn, localAddress, recipient, padded, now);
                });
                if (isGroup) requireCurrentLink(acct);
                sendSyncCopyToOwnDevicesQuietly(activeConn, acct, localAddress, now,
                    SignalProtoWire.encodeSyncSentEditContent(
                        isGroup ? null : delivery.recipients().get(0).toServiceIdString(),
                        isGroup || existingChat == null ? null : existingChat.number(),
                        targetRevision,
                        editedData
                    ));
            } catch (BridgeException known) {
                throw known;
            } catch (Exception failed) {
                throw new BridgeException(502, "Bad Gateway", "UPSTREAM_ERROR", "Could not edit Signal message");
            }
            SignalEncryptedStore.MessageRecord updated = store.applyEdit(chatId, targetTimestamp, acct.aci(), newText, now);
            JSONObject resp = new JSONObject().put("ok", true);
            if (updated == null) throw new BridgeException(409, "Conflict", "MESSAGE_UNAVAILABLE", "Signal message changed");
            return resp.put("message", store.toPublicMessageJson(updated));
        }

        @Override public JSONObject deleteMessage(String chatId, long targetTimestamp, boolean forEveryone)
            throws BridgeException, JSONException {
            SignalEncryptedStore.AccountState acct = store.account();
            if (acct == null || !acct.isLinked()) {
                throw new BridgeException(409, "Conflict", "NOT_LINKED", "Signal account is not linked");
            }
            SignalEncryptedStore.MessageRecord target = requireTarget(chatId, targetTimestamp, forEveryone);
            if (forEveryone) {
                SignalProtoWire.Delete del = new SignalProtoWire.Delete(target.latestRevision());
                deliverDataMessage(chatId, "", List.of(), null, null, del, 0, null);
            }
            SignalEncryptedStore.MessageRecord updated = store.applyDelete(chatId, targetTimestamp, target.senderId(), forEveryone);
            JSONObject resp = new JSONObject().put("ok", true).put("forEveryone", forEveryone);
            if (updated == null) throw new BridgeException(409, "Conflict", "MESSAGE_UNAVAILABLE", "Signal message changed");
            return resp.put("message", store.toPublicMessageJson(updated));
        }

        @Override public JSONObject markRead(String chatId, long upToTimestamp) throws BridgeException, JSONException {
            SignalEncryptedStore.AccountState acct = store.account();
            if (acct == null || !acct.isLinked()) {
                throw new BridgeException(409, "Conflict", "NOT_LINKED", "Signal account is not linked");
            }
            var receipt = store.markChatReadWithReceipt(chatId, upToTimestamp);
            if (store.privacy().readReceipts() && receipt.marked() > 0) {
                AuthenticatedChatConnection conn = authConnection;
                SignalEncryptedStore.ChatRecord chat = store.findChat(chatId);
                if (conn != null && websocketConnected && chat != null && !"group".equals(chat.type()) && chat.aci() != null) {
                    try {
                        ServiceId peer = parseServiceIdNormalized(chat.aci());
                        byte[] padded = SignalProtoWire.padMessage(
                            SignalProtoWire.encodeReceiptContent(SignalProtoWire.RECEIPT_TYPE_READ, receipt.markedTimestamps())
                        );
                        sendToRecipientWithRetry(
                            conn,
                            new SignalProtocolAddress(acct.aci(), acct.deviceId()),
                            peer,
                            padded,
                            System.currentTimeMillis()
                        );
                    } catch (Exception ignored) {
                    }
                }
            }
            return new JSONObject().put("ok", true).put("chatId", chatId)
                .put("readUpTo", upToTimestamp).put("marked", receipt.marked()).put("unread", receipt.unread());
        }

        @Override public JSONObject sendTyping(String chatId, boolean typing) throws BridgeException, JSONException {
            SignalEncryptedStore.AccountState acct = store.account();
            if (acct == null || !acct.isLinked()) {
                throw new BridgeException(409, "Conflict", "NOT_LINKED", "Signal account is not linked");
            }
            if (!store.privacy().typingIndicators()) {
                return new JSONObject().put("ok", true).put("typing", false);
            }
            AuthenticatedChatConnection conn = authConnection;
            if (conn != null && websocketConnected) {
                try {
                    SignalEncryptedStore.ChatRecord existingChat = store.findChat(chatId);
                    boolean isGroup = chatId.startsWith("group:") || (existingChat != null && "group".equals(existingChat.type()));
                    if (isGroup) return new JSONObject().put("ok", true).put("typing", false);
                    List<ServiceId> recipients = directRecipients(chatId, existingChat);
                    requireTrustedRecipients(recipients);
                    long now = System.currentTimeMillis();
                    byte[] padded = SignalProtoWire.padMessage(
                        SignalProtoWire.encodeTypingContent(
                            now,
                            typing ? SignalProtoWire.TYPING_ACTION_STARTED : SignalProtoWire.TYPING_ACTION_STOPPED,
                            null
                        )
                    );
                    SignalProtocolAddress localAddress = new SignalProtocolAddress(acct.aci(), acct.deviceId());
                    for (ServiceId recipient : recipients) {
                        sendToRecipientWithRetry(conn, localAddress, recipient, padded, now);
                    }
                } catch (Exception ignored) {
                }
            }
            return new JSONObject().put("ok", true).put("typing", typing);
        }

        @Override public JSONObject setDisappearing(String chatId, int seconds) throws BridgeException, JSONException {
            SignalEncryptedStore.AccountState acct = store.account();
            if (acct == null || !acct.isLinked()) {
                throw new BridgeException(409, "Conflict", "NOT_LINKED", "Signal account is not linked");
            }
            SignalEncryptedStore.ChatRecord existingChat = store.findChat(chatId);
            if (chatId.startsWith("group:") || (existingChat != null && "group".equals(existingChat.type()))) {
                throw new BridgeException(409, "Conflict", "GROUP_UNSUPPORTED",
                    "Change this group's disappearing messages on your primary phone");
            }
            int cleanSeconds = Math.max(0, seconds);
            SignalEncryptedStore.ChatRecord updated = store.updateChatSettings(chatId, null, null, null, null, cleanSeconds);
            if (authConnection != null && websocketConnected) {
                try {
                    deliverDataMessage(
                        chatId,
                        "",
                        List.of(),
                        null,
                        null,
                        null,
                        SignalProtoWire.DATA_FLAG_EXPIRATION_TIMER_UPDATE,
                        cleanSeconds
                    );
                } catch (Exception ignored) {
                }
            }
            return new JSONObject().put("ok", true).put("chat", store.toPublicChatJson(updated));
        }

        @Override public JSONObject updateChatFlags(String chatId, Boolean pinned, Boolean muted, Boolean archived, Boolean blocked)
            throws BridgeException, JSONException {
            SignalEncryptedStore.ChatRecord updated = store.updateChatSettings(chatId, pinned, muted, archived, blocked, null);
            return new JSONObject().put("ok", true).put("chat", store.toPublicChatJson(updated));
        }

        @Override public JSONObject clearChat(String chatId) throws JSONException {
            store.clearChatMessages(chatId);
            return new JSONObject().put("ok", true).put("chatId", chatId);
        }

        @Override public JSONObject deleteChat(String chatId) throws JSONException {
            boolean deleted = store.deleteChat(chatId);
            return new JSONObject().put("ok", true).put("chatId", chatId).put("deleted", deleted);
        }

        // The loopback plugin sends an empty verify body. Consume only the last successful
        // read for this link, then compare the identity again under the encrypted store lock.
        private record SafetyReview(String chatId, String peerId, IdentityKey peerKey, String digits, String fingerprint) {
            JSONObject response(String state) throws JSONException {
                StringBuilder grouped = new StringBuilder(71);
                for (int i = 0; i < digits.length(); i += 5) {
                    if (i != 0) grouped.append(' ');
                    grouped.append(digits, i, i + 5);
                }
                return new JSONObject()
                    .put("ok", true)
                    .put("chatId", chatId)
                    .put("digits60", grouped.toString())
                    .put("fingerprint", fingerprint)
                    .put("digits", digits)
                    .put("qrData", fingerprint)
                    .put("state", SignalEncryptedStore.safetyWireState(state));
            }
        }

        @Override public JSONObject getSafetyNumber(String chatId) throws BridgeException, JSONException {
            synchronized (stateLock) {
                pendingSafetyReview = null;
                SignalEncryptedStore.AccountState acct = store.account();
                if (acct == null || !acct.isLinked()) {
                    throw new BridgeException(409, "Conflict", "NOT_LINKED", "Signal account is not linked");
                }
                SignalEncryptedStore.ChatRecord chat = store.findChat(chatId);
                String peerId = (chat != null && chat.aci() != null) ? chat.aci() : chatId;
                if (chat == null || !"direct".equals(chat.type())) throw safetyUnavailable();
                try {
                    IdentityKey remoteKey = store.getIdentityByName(peerId);
                    if (remoteKey == null) throw safetyUnavailable();
                    ServiceId localId = parseServiceIdNormalized(acct.aci());
                    ServiceId remoteId = parseServiceIdNormalized(peerId);
                    if (!(localId instanceof ServiceId.Aci) || !(remoteId instanceof ServiceId.Aci)) throw safetyUnavailable();
                    Fingerprint fp = new NumericFingerprintGenerator(5200).createFor(
                        2, localId.toServiceIdBinary(), store.getIdentityKeyPair().getPublicKey(),
                        remoteId.toServiceIdBinary(), remoteKey
                    );
                    String digits = fp.getDisplayableFingerprint().getDisplayText();
                    if (!digits.matches("[0-9]{60}")) throw safetyUnavailable();
                    pendingSafetyReview = new SafetyReview(chatId, peerId, remoteKey, digits,
                        Base64.getEncoder().encodeToString(fp.getScannableFingerprint().getSerialized()));
                    return pendingSafetyReview.response(store.getSafetyState(peerId));
                } catch (ServiceId.InvalidServiceIdException | RuntimeException | LinkageError unavailable) {
                    pendingSafetyReview = null;
                    throw safetyUnavailable();
                }
            }
        }

        // 404 and 501 tell the plugin the endpoint is absent, which would enable a synthetic fallback.
        private static BridgeException safetyUnavailable() {
            return new BridgeException(409, "Conflict", "SAFETY_NUMBER_UNAVAILABLE",
                "Signal identity keys are unavailable. Exchange a message before comparing safety numbers.");
        }

        @Override public JSONObject verifySafetyNumber(String chatId) throws BridgeException, JSONException {
            synchronized (stateLock) {
                SafetyReview review = pendingSafetyReview;
                pendingSafetyReview = null;
                if (review == null || !review.chatId().equals(chatId)
                    || !store.markSafetyVerified(chatId, review.peerId(), review.peerKey())) {
                    throw new BridgeException(409, "Conflict", "SAFETY_REVIEW_REQUIRED",
                        "Read and compare the current Signal safety number before verifying");
                }
                return review.response("Verified");
            }
        }

        @Override public JSONObject getProfile() throws JSONException {
            return new JSONObject().put("ok", true).put("profile", store.profile().toJson());
        }

        @Override public JSONObject updateProfile(String displayName, String about, String aboutEmoji, String username)
            throws JSONException {
            SignalEncryptedStore.ProfileState updated = store.saveProfile(displayName, about, aboutEmoji, username);
            return new JSONObject().put("ok", true).put("profile", updated.toJson());
        }

        @Override public JSONObject getPrivacy() throws JSONException {
            return store.privacy().toJson().put("ok", true);
        }

        @Override public JSONObject updatePrivacy(
            Boolean readReceipts,
            Boolean typingIndicators,
            Boolean linkPreviews,
            Boolean sealedSender,
            Integer defaultDisappearingSeconds,
            String phoneNumberSharing
        ) throws JSONException {
            SignalEncryptedStore.PrivacyState updated = store.savePrivacy(
                readReceipts, typingIndicators, linkPreviews, sealedSender, defaultDisappearingSeconds, phoneNumberSharing
            );
            return updated.toJson().put("ok", true);
        }

        @Override public JSONObject listDevices() throws BridgeException, JSONException {
            SignalEncryptedStore.AccountState acct = store.account();
            if (acct == null || !acct.isLinked()) {
                throw new BridgeException(409, "Conflict", "NOT_LINKED", "Signal account is not linked");
            }
            JSONArray devicesArr = new JSONArray();
            AuthenticatedChatConnection conn = authConnection;
            if (conn != null && websocketConnected) {
                try {
                    RequestResult<?, ?> res = new AuthDevicesService(conn)
                        .getDevices()
                        .get(NETWORK_OP_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                    if (res instanceof RequestResult.Success<?> success && success.getResult() instanceof List<?> rawList) {
                        for (Object item : rawList) {
                            if (item instanceof LinkedDevice dev) {
                                devicesArr.put(new JSONObject()
                                    .put("id", dev.getId())
                                    .put("name", dev.getId() == acct.deviceId() ? acct.deviceName() : "Device " + dev.getId())
                                    .put("lastSeen", dev.getLastSeen() != null ? dev.getLastSeen().toEpochMilli() : 0L)
                                    .put("isCurrent", dev.getId() == acct.deviceId()));
                            }
                        }
                    }
                } catch (Exception ignored) {
                }
            }
            if (devicesArr.length() == 0) {
                devicesArr.put(new JSONObject()
                    .put("id", acct.deviceId())
                    .put("name", acct.deviceName() != null ? acct.deviceName() : DEFAULT_DEVICE_NAME)
                    .put("lastSeen", acct.lastSyncAt())
                    .put("isCurrent", true));
            }
            return new JSONObject().put("ok", true).put("devices", devicesArr);
        }

        @Override public JSONObject unlinkDevice(int deviceId) throws BridgeException, JSONException {
            SignalEncryptedStore.AccountState acct = store.account();
            if (acct == null || !acct.isLinked()) {
                throw new BridgeException(409, "Conflict", "NOT_LINKED", "Signal account is not linked");
            }
            if (deviceId <= 1) {
                throw new BridgeException(400, "Bad Request", "INVALID_ARGUMENT", "Cannot unlink primary device");
            }
            AuthenticatedChatConnection conn = requireConnectedChat();
            try {
                RequestResult<?, ?> res = new AuthDevicesService(conn)
                    .removeDevice(deviceId)
                    .get(NETWORK_OP_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                if (!(res instanceof RequestResult.Success<?>)) {
                    throw new BridgeException(502, "Bad Gateway", "UPSTREAM_ERROR", "Could not unlink device");
                }
            } catch (BridgeException known) {
                throw known;
            } catch (Exception failed) {
                throw new BridgeException(502, "Bad Gateway", "UPSTREAM_ERROR", "Could not unlink device");
            }
            return new JSONObject().put("ok", true).put("unlinkedDeviceId", deviceId);
        }

        @Override public JSONObject disconnect(boolean wipe) throws JSONException {
            synchronized (stateLock) {
                if (unlinking) throw new IllegalStateException("Signal disconnect in progress");
                unlinking = true;
                cancelReconnect();
            }
            try {
                closeProvisioningQuietly();
                closeAuthConnectionQuietly();
                synchronized (stateLock) {
                    state = "disconnected";
                    activeProvisioningUri = null;
                    activeDeviceName = null;
                    websocketConnected = false;
                    lastError = null;
                    pendingSafetyReview = null;
                    if (wipe) {
                        store.wipe();
                        deviceSync = new SignalDeviceSync();
                        coldEmptySyncScheduled.set(false);
                        clearEnrichmentState();
                    }
                }
            } finally {
                synchronized (stateLock) {
                    unlinking = false;
                }
            }
            return new JSONObject()
                .put("ok", true)
                .put("state", "disconnected")
                .put("wiped", wipe);
        }

        @Override public void close() {
            synchronized (stateLock) {
                scheduler.shutdownNow();
                enrichmentExecutor.shutdownNow();
                pendingSafetyReview = null;
                cancelReconnect();
            }
            store.retire();
            closeProvisioningQuietly();
            closeAuthConnectionQuietly();
        }

        // ---- Peer Profile, Storage Service, and Groups V2 Enrichment ----

        private void clearEnrichmentState() {
            synchronized (enrichmentLock) {
                profileCooldownUntilMs.clear();
                groupCooldownUntilMs.clear();
                storageRefresh = new StorageRefresh();
                lastKeysRequestMs = 0L;
                cachedGroupCredRedemptionTime = 0L;
                cachedGroupCredBytes = null;
                cachedGroupCredFetchedAtMs = 0L;
                enrichmentPass = EnrichmentPass.IDLE;
            }
        }

        static String deriveStorageKeyBase64(String accountEntropyPool, byte[] masterKey, byte[] rawStorageKey) {
            try {
                if (rawStorageKey != null && rawStorageKey.length == SignalStorageService.KEY_BYTES) {
                    return Base64.getEncoder().encodeToString(rawStorageKey);
                }
                if (accountEntropyPool != null && !accountEntropyPool.isBlank()) {
                    byte[] derived = SignalStorageService.deriveStorageKeyFromAep(accountEntropyPool);
                    if (derived != null && derived.length == SignalStorageService.KEY_BYTES) {
                        return Base64.getEncoder().encodeToString(derived);
                    }
                }
                if (masterKey != null && masterKey.length == SignalStorageService.KEY_BYTES) {
                    byte[] derived = SignalStorageService.deriveStorageKeyFromMasterKey(masterKey);
                    if (derived != null && derived.length == SignalStorageService.KEY_BYTES) {
                        return Base64.getEncoder().encodeToString(derived);
                    }
                }
            } catch (GeneralSecurityException | IllegalArgumentException | LinkageError ignored) {
            }
            return null;
        }

        private boolean canEnrichProfiles() {
            if (unlinking || scheduler.isShutdown() || enrichmentExecutor.isShutdown()) return false;
            return injectedProfileFetcher != null || (authConnection != null && websocketConnected);
        }

        private boolean shouldOpportunisticallyRefreshProfile(String rawAci) {
            String normalized = normalizeAciServiceId(rawAci);
            if (normalized == null) return false;
            String key = normalized.toLowerCase(Locale.ROOT);
            SignalEncryptedStore.ContactDirectoryEntry entry = store.lookupContactDirectory(key);
            if (entry == null) return true;
            if (SignalEncryptedStore.sanitizeDisplayName(entry.displayName()) == null || entry.thumbnail() == null) {
                long now = System.currentTimeMillis();
                synchronized (enrichmentLock) {
                    return now >= profileCooldownUntilMs.getOrDefault(key, 0L);
                }
            }
            return false;
        }

        /** Per-link storage demand survives a lost connection until an authenticated read can start. */
        static final class StorageRefresh {
            enum Read { SKIP, INCREMENTAL, FULL }
            private boolean pending;
            private long nextCheckMs;

            void request() {
                pending = true;
            }

            boolean due(long now) {
                return pending || now >= nextCheckMs;
            }

            Read begin(boolean connected, long now) {
                if (!connected || !due(now)) return Read.SKIP;
                Read read = pending ? Read.FULL : Read.INCREMENTAL;
                pending = false;
                nextCheckMs = now + STORAGE_SYNC_COOLDOWN_MS;
                return read;
            }
        }

        private void scheduleEnrichmentPass(SignalEncryptedStore.AccountState acct, boolean forceStorage) {
            SignalDeviceSync gate = deviceSync;
            if (unlinking || scheduler.isShutdown() || !store.matchesLinkedDevice(acct)) return;
            synchronized (enrichmentLock) {
                if (gate != deviceSync || unlinking) return;
                if (forceStorage) storageRefresh.request();
                EnrichmentPass previous = enrichmentPass;
                if (!canEnrichProfiles() || previous == EnrichmentPass.QUEUED) return;
                if (previous == EnrichmentPass.RUNNING && !storageRefresh.pending) return;
                // An active pass may already have read the manifest. Queue one successor for new keys or edits.
                enrichmentPass = EnrichmentPass.QUEUED;
                try {
                    enrichmentExecutor.execute(() -> executeEnrichmentPass(gate, acct));
                } catch (RejectedExecutionException rejected) {
                    enrichmentPass = previous;
                }
            }
        }

        private void executeEnrichmentPass(SignalDeviceSync gate, SignalEncryptedStore.AccountState acct) {
            synchronized (enrichmentLock) {
                if (gate != deviceSync) return;
                enrichmentPass = EnrichmentPass.RUNNING;
            }
            try {
                runEnrichmentPassQuietly(gate, acct);
            } finally {
                synchronized (enrichmentLock) {
                    if (gate == deviceSync && enrichmentPass == EnrichmentPass.RUNNING) {
                        enrichmentPass = EnrichmentPass.IDLE;
                    }
                }
            }
        }

        private void scheduleSinglePeerProfileRefresh(
            SignalEncryptedStore.AccountState acct,
            String peerAci,
            byte[] profileKey32
        ) {
            if (acct == null || !acct.isLinked() || !canEnrichProfiles()) return;
            byte[] copy = profileKey32.clone();
            try {
                enrichmentExecutor.execute(() -> {
                    try {
                        refreshPeerProfileNow(acct, peerAci, copy, false);
                    } catch (RuntimeException ignored) {
                    }
                });
            } catch (RuntimeException ignored) {
            }
        }

        private void scheduleGroupRefreshIfNeeded(
            SignalEncryptedStore.AccountState acct,
            String chatId,
            byte[] groupMasterKey32
        ) {
            if (acct == null || !acct.isLinked() || authConnection == null || !websocketConnected) return;
            if (unlinking || scheduler.isShutdown() || enrichmentExecutor.isShutdown()) return;
            SignalEncryptedStore.ChatRecord chat = store.findChat(chatId);
            boolean needsMeta = chat == null
                || chat.title() == null
                || chat.title().isBlank()
                || "Signal Group".equals(chat.title())
                || chat.memberIds().size() <= 1;
            if (!needsMeta) return;
            long now = System.currentTimeMillis();
            synchronized (enrichmentLock) {
                if (now < groupCooldownUntilMs.getOrDefault(chatId, 0L)) return;
            }
            byte[] keyCopy = groupMasterKey32.clone();
            try {
                enrichmentExecutor.execute(() -> {
                    try {
                        refreshSingleGroupV2OverAuthConnectionQuietly(acct, keyCopy, false);
                        refreshPendingPeerProfilesNow(acct, MAX_PROFILE_FETCH_BATCH);
                    } catch (RuntimeException ignored) {
                    }
                });
            } catch (RuntimeException ignored) {
            }
        }

        /** Test barrier allowing JVM tests to wait cleanly for queued background enrichment tasks. */
        void awaitEnrichmentIdleForTest(long timeoutMs) throws Exception {
            if (enrichmentExecutor.isShutdown()) return;
            enrichmentExecutor.submit(() -> {}).get(timeoutMs, TimeUnit.MILLISECONDS);
        }

        private void runEnrichmentPassQuietly(SignalDeviceSync gate, SignalEncryptedStore.AccountState expected) {
            try {
                if (gate != deviceSync || unlinking || scheduler.isShutdown()) return;
                SignalEncryptedStore.AccountState current = store.account();
                if (current == null || !store.matchesLinkedDevice(expected)) return;

                if (authConnection != null && websocketConnected) {
                    if (current.storageKeyBase64() == null || current.storageKeyBase64().isBlank()) {
                        requestSyncKeysIfMissingQuietly(current);
                    } else {
                        syncStorageOverAuthConnectionQuietly(gate, current);
                    }
                    refreshGroupsV2BatchOverAuthConnectionQuietly(current);
                }
                refreshPendingPeerProfilesNow(current, MAX_PROFILE_FETCH_BATCH);
            } catch (RuntimeException ignored) {
            }
        }

        private void requestSyncKeysIfMissingQuietly(SignalEncryptedStore.AccountState acct) {
            if (acct.deviceId() == PRIMARY_DEVICE_ID) return;
            AuthenticatedChatConnection conn = authConnection;
            if (conn == null || !websocketConnected || unlinking || scheduler.isShutdown()) return;
            long now = System.currentTimeMillis();
            synchronized (enrichmentLock) {
                if (now - lastKeysRequestMs < KEYS_REQUEST_COOLDOWN_MS) return;
                lastKeysRequestMs = now;
            }
            BooleanSupplier current = () -> !unlinking && !scheduler.isShutdown()
                && conn == authConnection && websocketConnected && store.matchesLinkedDevice(acct);
            sendSyncContentToOwnDevicesQuietly(
                conn,
                acct,
                new SignalProtocolAddress(acct.aci(), acct.deviceId()),
                SignalProtoWire.encodeSyncRequestContent(SignalProtoWire.SYNC_REQUEST_KEYS),
                now,
                true,
                current
            );
        }

        private void syncStorageOverAuthConnectionQuietly(SignalDeviceSync gate, SignalEncryptedStore.AccountState acct) {
            AuthenticatedChatConnection conn = authConnection;
            if (conn == null || !websocketConnected || unlinking || scheduler.isShutdown()) return;
            synchronized (enrichmentLock) {
                if (gate != deviceSync || !storageRefresh.due(System.currentTimeMillis())) return;
            }
            try {
                String authHeader = requestStorageAuthHeader(conn);
                if (authHeader == null) return;
                StorageRefresh.Read read;
                synchronized (enrichmentLock) {
                    if (gate != deviceSync || unlinking || scheduler.isShutdown()) return;
                    read = storageRefresh.begin(conn == authConnection && websocketConnected, System.currentTimeMillis());
                }
                if (read != StorageRefresh.Read.SKIP) {
                    syncStorageServiceNow(acct, authHeader, read == StorageRefresh.Read.FULL);
                }
            } catch (Exception failed) {
                Log.w(TAG, "Signal Storage Service sync skipped: " + failed.getClass().getSimpleName());
            }
        }

        /** Fetches and decrypts Storage Service contacts and group records using {@link #storageHttpClient}. */
        int syncStorageServiceNow(SignalEncryptedStore.AccountState expected, String storageAuthHeader, boolean force)
            throws IOException, GeneralSecurityException {
            if (unlinking || scheduler.isShutdown() || !store.matchesLinkedDevice(expected)) return 0;
            SignalEncryptedStore.AccountState current = store.account();
            if (current == null || current.storageKeyBase64() == null || current.storageKeyBase64().isBlank()) return 0;
            byte[] storageKey;
            try {
                storageKey = Base64.getDecoder().decode(current.storageKeyBase64());
            } catch (IllegalArgumentException invalid) {
                return 0;
            }
            if (storageKey.length != SignalStorageService.KEY_BYTES) return 0;
            long knownVersion = force ? 0L : current.storageManifestVersion();
            SignalStorageService.StorageSyncSnapshot snapshot = SignalStorageService.fetchStorageContactsAndGroups(
                storageHttpClient,
                storageAuthHeader,
                storageKey,
                knownVersion
            );
            if (snapshot == null || unlinking || scheduler.isShutdown() || !store.matchesLinkedDevice(expected)) {
                return 0;
            }
            int enriched = store.upsertStorageContactsAndGroups(
                expected,
                snapshot.contacts(),
                snapshot.groups(),
                snapshot.manifestVersion()
            );
            // Opportunistically fetch active non-blocked Storage Service groups we don't yet have locally.
            if (authConnection != null && websocketConnected && !snapshot.groups().isEmpty()) {
                int fetchedGroups = 0;
                for (SignalStorageService.StorageGroup g : snapshot.groups()) {
                    if (fetchedGroups >= MAX_GROUP_FETCH_BATCH || unlinking || scheduler.isShutdown()) break;
                    if (g.blocked() || g.archived() || g.masterKey() == null) continue;
                    String chatId = "group:" + Base64.getUrlEncoder().withoutPadding().encodeToString(g.masterKey());
                    if (store.findChat(chatId) != null) continue;
                    if (refreshSingleGroupV2OverAuthConnectionQuietly(expected, g.masterKey(), true)) {
                        fetchedGroups += 1;
                    }
                }
            }
            return enriched;
        }

        private void refreshGroupsV2BatchOverAuthConnectionQuietly(SignalEncryptedStore.AccountState acct) {
            if (authConnection == null || !websocketConnected || unlinking || scheduler.isShutdown()) return;
            List<byte[]> candidates = store.listGroupRefreshCandidates(acct, Integer.MAX_VALUE);
            int attempted = 0;
            for (byte[] masterKey : candidates) {
                if (attempted >= MAX_GROUP_FETCH_BATCH || unlinking || scheduler.isShutdown() || !store.matchesLinkedDevice(acct)) return;
                String chatId = "group:" + Base64.getUrlEncoder().withoutPadding().encodeToString(masterKey);
                if (coolingDown(groupCooldownUntilMs, chatId)) continue;
                attempted += 1;
                refreshSingleGroupV2OverAuthConnectionQuietly(acct, masterKey, false);
            }
        }

        private boolean refreshSingleGroupV2OverAuthConnectionQuietly(
            SignalEncryptedStore.AccountState acct,
            byte[] groupMasterKey32,
            boolean createIfMissing
        ) {
            if (groupMasterKey32 == null || groupMasterKey32.length != SignalEncryptedStore.GROUP_MASTER_KEY_BYTES) {
                return false;
            }
            String chatId = "group:" + Base64.getUrlEncoder().withoutPadding().encodeToString(groupMasterKey32);
            long now = System.currentTimeMillis();
            synchronized (enrichmentLock) {
                if (now < groupCooldownUntilMs.getOrDefault(chatId, 0L)) return false;
            }
            AuthenticatedChatConnection conn = authConnection;
            if (conn == null || !websocketConnected || unlinking || scheduler.isShutdown()) return false;
            try {
                GroupAuthCredential cred = requestGroupAuthCredential(conn);
                if (cred == null) {
                    recordCooldown(groupCooldownUntilMs, chatId, now + GROUP_FAILURE_COOLDOWN_MS);
                    return false;
                }
                boolean updated = refreshGroupV2Now(
                    acct,
                    groupMasterKey32,
                    cred.redemptionTime(),
                    cred.credentialBytes(),
                    createIfMissing
                );
                recordCooldown(groupCooldownUntilMs, chatId, now + GROUP_REFRESH_TTL_MS);
                return updated;
            } catch (Exception failed) {
                recordCooldown(groupCooldownUntilMs, chatId, now + GROUP_FAILURE_COOLDOWN_MS);
                Log.w(TAG, "Signal Groups V2 metadata fetch failed: " + failed.getClass().getSimpleName());
                return false;
            }
        }

        private SignalStorageService.GroupV2Details readGroupV2(
            SignalEncryptedStore.AccountState expected, byte[] groupMasterKey32, long redemptionTimeSeconds, byte[] authCredentialResponseBytes
        ) throws Exception {
            String normAci = normalizeAciServiceId(expected.aci());
            String normPni = normalizePniServiceId(expected.pni());
            if (normAci == null || normPni == null) throw new IOException("Missing group identity");
            ServiceId.Aci selfAci = ServiceId.Aci.parseFromString(normAci);
            ServiceId.Pni selfPni = ServiceId.Pni.parseFromString(normPni);
            return SignalStorageService.fetchAndDecryptGroupV2(
                storageHttpClient,
                groupMasterKey32,
                selfAci,
                selfPni,
                redemptionTimeSeconds,
                authCredentialResponseBytes
            );
        }

        /** Fetches, decrypts, and persists Groups V2 metadata, member profile keys, and group avatar thumbnail. */
        boolean refreshGroupV2Now(
            SignalEncryptedStore.AccountState expected,
            byte[] groupMasterKey32,
            long redemptionTimeSeconds,
            byte[] authCredentialResponseBytes,
            boolean createIfMissing
        ) throws Exception {
            if (unlinking || scheduler.isShutdown() || !store.matchesLinkedDevice(expected)) return false;
            SignalStorageService.GroupV2Details details = readGroupV2(expected, groupMasterKey32, redemptionTimeSeconds, authCredentialResponseBytes);
            if (unlinking || scheduler.isShutdown() || !store.matchesLinkedDevice(expected)) return false;
            SignalThumbnail avatarThumb = null;
            if (details.avatarUrl() != null && !details.avatarUrl().isBlank()) {
                avatarThumb = downloadAndDecodeGroupAvatarQuietly(details.avatarUrl(), groupMasterKey32);
            }
            return store.applyGroupV2Metadata(expected, details, avatarThumb, createIfMissing);
        }

        /** Refreshes up to {@code maxCount} pending peer profiles with stored 32-byte profile keys. */
        int refreshPendingPeerProfilesNow(SignalEncryptedStore.AccountState expected, int maxCount) {
            if (maxCount <= 0 || !canEnrichProfiles() || !store.matchesLinkedDevice(expected)) return 0;
            long now = System.currentTimeMillis();
            List<SignalEncryptedStore.ProfileRefreshCandidate> candidates =
                store.listProfileRefreshCandidates(expected, Integer.MAX_VALUE, PROFILE_REFRESH_TTL_MS, now);
            int updated = 0;
            int attempted = 0;
            for (SignalEncryptedStore.ProfileRefreshCandidate candidate : candidates) {
                if (attempted >= maxCount || !canEnrichProfiles() || !store.matchesLinkedDevice(expected)) break;
                if (coolingDown(profileCooldownUntilMs, candidate.aci())) continue;
                attempted += 1;
                if (refreshPeerProfileNow(expected, candidate.aci(), candidate.profileKey(), false)) {
                    updated += 1;
                }
            }
            return updated;
        }

        /**
         * Fetches one peer's Signal profile via {@link AuthProfilesService} (or injected test seam),
         * downloads and AES-256-GCM decrypts their CDN avatar if present, and persists both atomically.
         */
        boolean refreshPeerProfileNow(
            SignalEncryptedStore.AccountState expected,
            String rawPeerAci,
            byte[] profileKey32,
            boolean force
        ) {
            if (profileKey32 == null || profileKey32.length != SignalProtoWire.PROFILE_KEY_BYTES) return false;
            if (!canEnrichProfiles() || !store.matchesLinkedDevice(expected)) return false;
            String normalizedAci = normalizeAciServiceId(rawPeerAci);
            if (normalizedAci == null) return false;
            String key = normalizedAci.toLowerCase(Locale.ROOT);
            String selfAci = normalizeAciServiceId(expected.aci());
            if (selfAci != null && selfAci.equalsIgnoreCase(key)) return false;

            long now = System.currentTimeMillis();
            if (!force) {
                synchronized (enrichmentLock) {
                    if (now < profileCooldownUntilMs.getOrDefault(key, 0L)) return false;
                }
            }

            ServiceId.Aci peerAci;
            try {
                peerAci = ServiceId.Aci.parseFromString(key);
            } catch (ServiceId.InvalidServiceIdException invalid) {
                recordCooldown(profileCooldownUntilMs, key, now + PROFILE_FAILURE_COOLDOWN_MS);
                return false;
            }

            FetchedPeerProfile fetched;
            try {
                if (injectedProfileFetcher != null) {
                    fetched = injectedProfileFetcher.fetch(peerAci, profileKey32.clone());
                } else {
                    AuthenticatedChatConnection conn = authConnection;
                    if (conn == null || !websocketConnected) return false;
                    fetched = fetchPeerProfileOverAuthConnection(conn, peerAci, profileKey32);
                }
            } catch (Exception failed) {
                recordCooldown(profileCooldownUntilMs, key, now + PROFILE_FAILURE_COOLDOWN_MS);
                Log.w(TAG, "Signal peer profile fetch failed: " + failed.getClass().getSimpleName());
                return false;
            }

            if (unlinking || scheduler.isShutdown() || !store.matchesLinkedDevice(expected)) return false;
            if (fetched == null) {
                recordCooldown(profileCooldownUntilMs, key, now + PROFILE_FAILURE_COOLDOWN_MS);
                return false;
            }

            String displayName = SignalEncryptedStore.combineProfileName(fetched.givenName(), fetched.familyName());
            SignalThumbnail avatarThumb = null;
            if (fetched.avatarUrl() != null && !fetched.avatarUrl().isBlank()) {
                avatarThumb = downloadAndDecodeProfileAvatarQuietly(fetched.avatarUrl(), profileKey32);
            }
            recordCooldown(profileCooldownUntilMs, key, now + PROFILE_REFRESH_TTL_MS);
            return store.applyPeerProfile(expected, key, displayName, avatarThumb, now);
        }

        private AvatarCdnUrlValidationConfig avatarCdnValidationConfig() {
            AvatarCdnUrlValidationConfig cached = cachedAvatarValidationConfig;
            if (cached != null) return cached;
            AvatarCdnUrlValidationConfig created = AvatarCdnUrlValidationConfig.Companion.fromUrlPrefixes(ALLOWED_AVATAR_CDN_PREFIXES);
            cachedAvatarValidationConfig = created;
            return created;
        }

        private FetchedPeerProfile fetchPeerProfileOverAuthConnection(
            AuthenticatedChatConnection conn,
            ServiceId.Aci peerAci,
            byte[] profileKey32
        ) throws Exception {
            ProfileKey key = new ProfileKey(profileKey32);
            RequestResult<FetchedProfile, ?> res = new AuthProfilesService(conn)
                .getProfile(peerAci, key, null, avatarCdnValidationConfig())
                .get(NETWORK_OP_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            if (res instanceof RequestResult.Success<?> success && success.getResult() instanceof FetchedProfile fp) {
                Profile profile = fp.getProfile();
                if (profile == null) return null;
                return new FetchedPeerProfile(profile.getGivenName(), profile.getFamilyName(), profile.getAvatar());
            }
            return null;
        }

        private SignalThumbnail downloadAndDecodeProfileAvatarQuietly(String rawAvatarUrl, byte[] profileKey32) {
            try {
                String safeUrl = SignalAttachmentCdnClient.HttpSignalAttachmentCdnClient.normalizeAndValidateAvatarUrl(rawAvatarUrl);
                byte[] encrypted = cdnClient.downloadAvatar(safeUrl, SignalAttachmentCrypto.MAX_PROFILE_AVATAR_CIPHERTEXT_BYTES);
                byte[] decrypted = SignalAttachmentCrypto.decryptProfileAvatar(encrypted, profileKey32);
                return SignalThumbnail.decode(decrypted, SignalAttachmentCrypto.MAX_PROFILE_AVATAR_PLAINTEXT_BYTES);
            } catch (IOException | GeneralSecurityException | IllegalArgumentException failed) {
                Log.w(TAG, "Signal peer avatar fetch/decrypt failed: " + failed.getClass().getSimpleName());
                return null;
            }
        }

        private SignalThumbnail downloadAndDecodeGroupAvatarQuietly(String rawAvatarUrl, byte[] groupMasterKey32) {
            try {
                String safeUrl = SignalAttachmentCdnClient.HttpSignalAttachmentCdnClient.normalizeAndValidateAvatarUrl(rawAvatarUrl);
                byte[] encrypted = cdnClient.downloadAvatar(safeUrl, SignalAttachmentCrypto.MAX_PROFILE_AVATAR_CIPHERTEXT_BYTES);
                byte[] decryptedImage = SignalStorageService.decryptGroupV2Avatar(groupMasterKey32, encrypted);
                return SignalThumbnail.decode(decryptedImage, SignalAttachmentCrypto.MAX_PROFILE_AVATAR_PLAINTEXT_BYTES);
            } catch (Exception failed) {
                Log.w(TAG, "Signal group avatar fetch/decrypt failed: " + failed.getClass().getSimpleName());
                return null;
            }
        }

        private String requestStorageAuthHeader(AuthenticatedChatConnection conn) throws Exception {
            ChatConnection.Request req = new ChatConnection.Request(
                "GET",
                "/v1/storage/auth",
                Collections.emptyMap(),
                null,
                NETWORK_OP_TIMEOUT_MS
            );
            ChatConnection.Response resp = conn.send(req).get(NETWORK_OP_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            if (resp.status() < 200 || resp.status() >= 300 || resp.body() == null) return null;
            JSONObject json = new JSONObject(new String(resp.body(), StandardCharsets.UTF_8));
            String user = optNonBlankJsonString(json, "username");
            String pass = optNonBlankJsonString(json, "password");
            if (user == null || pass == null) return null;
            return "Basic " + Base64.getEncoder().encodeToString((user + ":" + pass).getBytes(StandardCharsets.UTF_8));
        }

        private GroupAuthCredential requestGroupAuthCredential(AuthenticatedChatConnection conn) throws Exception {
            long nowSec = System.currentTimeMillis() / 1000L;
            long todayStartSec = (nowSec / 86_400L) * 86_400L;
            synchronized (enrichmentLock) {
                if (cachedGroupCredBytes != null
                    && cachedGroupCredRedemptionTime == todayStartSec
                    && (System.currentTimeMillis() - cachedGroupCredFetchedAtMs) < 6L * 60L * 60L * 1000L) {
                    return new GroupAuthCredential(cachedGroupCredRedemptionTime, cachedGroupCredBytes.clone());
                }
            }
            long endSec = todayStartSec + 7L * 86_400L;
            String path = "/v1/certificate/auth/group?redemptionStartSeconds=" + todayStartSec
                + "&redemptionEndSeconds=" + endSec + "&v101=true";
            ChatConnection.Request req = new ChatConnection.Request(
                "GET",
                path,
                Collections.emptyMap(),
                null,
                NETWORK_OP_TIMEOUT_MS
            );
            ChatConnection.Response resp = conn.send(req).get(NETWORK_OP_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            if (resp.status() < 200 || resp.status() >= 300 || resp.body() == null) return null;
            JSONObject json = new JSONObject(new String(resp.body(), StandardCharsets.UTF_8));
            JSONArray creds = json.optJSONArray("credentials");
            if (creds == null || creds.length() == 0) return null;
            GroupAuthCredential fallback = null;
            for (int i = 0; i < creds.length(); i++) {
                JSONObject item = creds.optJSONObject(i);
                if (item == null) continue;
                long redemptionTime = item.optLong("redemptionTime", 0L);
                String encoded = optNonBlankJsonString(item, "credential");
                if (redemptionTime <= 0L || encoded == null) continue;
                byte[] decoded;
                try {
                    decoded = Base64.getDecoder().decode(encoded);
                } catch (IllegalArgumentException invalid) {
                    continue;
                }
                if (decoded.length == 0) continue;
                GroupAuthCredential candidate = new GroupAuthCredential(redemptionTime, decoded);
                if (redemptionTime == todayStartSec) {
                    synchronized (enrichmentLock) {
                        cachedGroupCredRedemptionTime = redemptionTime;
                        cachedGroupCredBytes = decoded.clone();
                        cachedGroupCredFetchedAtMs = System.currentTimeMillis();
                    }
                    return candidate;
                }
                if (fallback == null) fallback = candidate;
            }
            if (fallback != null) {
                synchronized (enrichmentLock) {
                    cachedGroupCredRedemptionTime = fallback.redemptionTime();
                    cachedGroupCredBytes = fallback.credentialBytes().clone();
                    cachedGroupCredFetchedAtMs = System.currentTimeMillis();
                }
            }
            return fallback;
        }

        private boolean coolingDown(Map<String, Long> map, String key) {
            synchronized (enrichmentLock) {
                return System.currentTimeMillis() < map.getOrDefault(key, 0L);
            }
        }

        private void recordCooldown(Map<String, Long> map, String key, long untilMs) {
            synchronized (enrichmentLock) {
                if (!map.containsKey(key) && map.size() >= MAX_CACHED_COOLDOWNS) {
                    var it = map.keySet().iterator();
                    if (it.hasNext()) {
                        it.next();
                        it.remove();
                    }
                }
                map.put(key, untilMs);
            }
        }

        private void cancelReconnect() {
            synchronized (stateLock) {
                if (reconnectFuture != null) {
                    reconnectFuture.cancel(false);
                    reconnectFuture = null;
                }
            }
        }

        private void closeProvisioningQuietly() {
            closeProvisioningQuietly(null);
        }

        private void closeProvisioningQuietly(ProvisioningConnection expected) {
            ProvisioningConnection conn;
            synchronized (stateLock) {
                if (expected != null && expected != provisioningConnection) return;
                linkAttempt = null;
                conn = provisioningConnection;
                provisioningConnection = null;
            }
            disconnectProvisioning(conn);
        }

        private void disconnectProvisioning(ProvisioningConnection conn) {
            if (conn != null) {
                try {
                    var done = conn.disconnect();
                    if (!scheduler.isShutdown()) done.get(3_000, TimeUnit.MILLISECONDS);
                } catch (Exception ignored) {
                }
            }
        }

        private void closeAuthConnectionQuietly() {
            synchronized (connectionLock) {
                closeAuthConnectionLocked();
            }
        }

        private void closeAuthConnectionLocked() {
            websocketConnected = false;
            AuthenticatedChatConnection conn = authConnection;
            authConnection = null;
            if (conn != null) {
                try {
                    var done = conn.disconnect();
                    if (!scheduler.isShutdown()) done.get(3_000, TimeUnit.MILLISECONDS);
                } catch (Exception ignored) {
                }
            }
        }

        private int nextPreKeyId() {
            return store.allocatePreKeyId();
        }

        private String generateDevicePassword() {
            byte[] bytes = new byte[24];
            random.nextBytes(bytes);
            return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        }

        private static SignedPreKeyRecord generateSignedPreKey(IdentityKeyPair identity, int id, long timestamp)
            throws InvalidKeyException {
            ECKeyPair pair = ECKeyPair.generate();
            byte[] signature = identity.getPrivateKey().calculateSignature(pair.getPublicKey().serialize());
            return new SignedPreKeyRecord(id, timestamp, pair, signature);
        }

        private static KyberPreKeyRecord generateKyberPreKey(IdentityKeyPair identity, int id, long timestamp) {
            KEMKeyPair pair = KEMKeyPair.generate(KEMKeyType.KYBER_1024);
            byte[] signature = identity.getPrivateKey().calculateSignature(pair.getPublicKey().serialize());
            return new KyberPreKeyRecord(id, timestamp, pair, signature);
        }

        private static JSONObject encodeSignedPreKeyJson(SignedPreKeyRecord record) throws JSONException, InvalidKeyException {
            return new JSONObject()
                .put("keyId", record.getId())
                .put("publicKey", Base64.getEncoder().encodeToString(record.getKeyPair().getPublicKey().serialize()))
                .put("signature", Base64.getEncoder().encodeToString(record.getSignature()));
        }

        private static JSONObject encodeKyberPreKeyJson(KyberPreKeyRecord record) throws JSONException, InvalidKeyException {
            return new JSONObject()
                .put("keyId", record.getId())
                .put("publicKey", Base64.getEncoder().encodeToString(record.getKeyPair().getPublicKey().serialize()))
                .put("signature", Base64.getEncoder().encodeToString(record.getSignature()));
        }
    }
}
