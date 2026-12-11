package ai.alphacompute.alphaphone.signal;

import android.content.Context;
import android.util.Log;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import kotlin.Pair;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.signal.libsignal.metadata.SealedSessionCipher;
import org.signal.libsignal.metadata.certificate.CertificateValidator;
import org.signal.libsignal.net.AuthKeysService;
import org.signal.libsignal.net.AuthMessagesService;
import org.signal.libsignal.net.AuthenticatedChatConnection;
import org.signal.libsignal.net.ChatConnection;
import org.signal.libsignal.net.ChatConnectionListener;
import org.signal.libsignal.net.ChatServiceException;
import org.signal.libsignal.net.DeviceSpecifier;
import org.signal.libsignal.net.Network;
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
import org.signal.libsignal.protocol.ecc.ECKeyPair;
import org.signal.libsignal.protocol.ecc.ECPrivateKey;
import org.signal.libsignal.protocol.ecc.ECPublicKey;
import org.signal.libsignal.protocol.kem.KEMKeyPair;
import org.signal.libsignal.protocol.kem.KEMKeyType;
import org.signal.libsignal.protocol.message.CiphertextMessage;
import org.signal.libsignal.protocol.message.PreKeySignalMessage;
import org.signal.libsignal.protocol.message.SignalMessage;
import org.signal.libsignal.protocol.state.KyberPreKeyRecord;
import org.signal.libsignal.protocol.state.PreKeyBundle;
import org.signal.libsignal.protocol.state.PreKeyRecord;
import org.signal.libsignal.protocol.state.SignedPreKeyRecord;
import org.signal.libsignal.protocol.util.KeyHelper;

/**
 * Signal runtime contract and real {@code org.signal:libsignal-client:0.109.1} /
 * {@code org.signal:libsignal-android:0.109.1} client engine supporting Linked-Device QR
 * provisioning ({@code sgnl://linkdevice}), persistent {@code chat.signal.org} WebSocket sync,
 * and PQXDH E2EE messaging backed by {@link SignalEncryptedStore}.
 */
public final class SignalClientEngine {
    private SignalClientEngine() {}

    /** Runtime exception mapped directly to an HTTP status + error code on {@link AlphaSignalBridge}. */
    public static final class BridgeException extends Exception {
        public final int statusCode;
        public final String reasonPhrase;
        public final String code;

        public BridgeException(int statusCode, String reasonPhrase, String code, String message) {
            super(message);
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
        String caption
    ) {}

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

        private final SignalEncryptedStore store;
        private final SignalAttachmentCdnClient cdnClient;
        private final SecureRandom random = new SecureRandom();
        private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "AlphaSignalEngine");
            thread.setDaemon(true);
            return thread;
        });
        private final AtomicInteger preKeyCounter = new AtomicInteger(1);
        private final Object stateLock = new Object();

        private volatile Network network;
        private volatile ProvisioningConnection provisioningConnection;
        private volatile AuthenticatedChatConnection authConnection;
        private volatile ScheduledFuture<?> reconnectFuture;
        private volatile String state = "disconnected";
        private volatile String activeProvisioningUri;
        private volatile String activeDeviceName;
        private volatile boolean websocketConnected;
        private volatile String lastError;
        private volatile int reconnectAttempt;

        public LibSignalClientEngine(SignalEncryptedStore store) {
            this(store, new SignalAttachmentCdnClient.HttpSignalAttachmentCdnClient());
        }

        LibSignalClientEngine(SignalEncryptedStore store, SignalAttachmentCdnClient cdnClient) {
            this.store = Objects.requireNonNull(store, "store");
            this.cdnClient = Objects.requireNonNull(cdnClient, "cdnClient");
            SignalEncryptedStore.AccountState existing = store.account();
            if (existing != null && existing.isLinked()) {
                this.state = "connected";
                this.activeDeviceName = existing.deviceName();
                scheduler.execute(this::connectAuthenticatedChatQuietly);
            }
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

        @Override public JSONObject startLinking(String deviceName, int timeoutMs) throws BridgeException, JSONException {
            String resolvedName = (deviceName == null || deviceName.isBlank()) ? DEFAULT_DEVICE_NAME : deviceName.trim();
            int waitMs = timeoutMs > 0 ? Math.min(timeoutMs, 30_000) : DEFAULT_LINK_TIMEOUT_MS;
            closeProvisioningQuietly();

            ECKeyPair ephemeralKeyPair;
            Network net;
            try {
                net = ensureNetwork();
                ephemeralKeyPair = ECKeyPair.generate();
            } catch (LinkageError | RuntimeException unavailable) {
                lastError = "Signal native library unavailable: " + unavailable.getMessage();
                state = "error";
                throw new BridgeException(502, "Bad Gateway", "UPSTREAM_ERROR", lastError);
            }

            CompletableFuture<String> addressFuture = new CompletableFuture<>();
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
                    synchronized (stateLock) {
                        if ("linking".equals(state)) {
                            lastError = cause != null && cause.getMessage() != null
                                ? cause.getMessage()
                                : "Provisioning connection closed";
                            state = "disconnected";
                            activeProvisioningUri = null;
                        }
                    }
                }
            };

            ProvisioningConnection conn;
            try {
                conn = net.connectProvisioning(listener).get(waitMs, TimeUnit.MILLISECONDS);
                provisioningConnection = conn;
                if (scheduler.isShutdown()) throw new IllegalStateException("Signal link retired");
                conn.start();
                String uuid = addressFuture.get(waitMs, TimeUnit.MILLISECONDS);
                String uri = SignalProtoWire.buildProvisioningUri(uuid, ephemeralKeyPair.getPublicKey().serialize());
                long expiresAt = System.currentTimeMillis() + LINK_EXPIRY_MS;
                synchronized (stateLock) {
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
                closeProvisioningQuietly();
                String msg = failed.getCause() != null && failed.getCause().getMessage() != null
                    ? failed.getCause().getMessage()
                    : (failed.getMessage() == null ? "Signal provisioning failed" : failed.getMessage());
                lastError = msg;
                state = "error";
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
                if (prov.aci() == null || prov.aci().isBlank() || prov.aciIdentityKeyPrivate() == null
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
                store.storeKyberPreKey(aciLastResort.getId(), aciLastResort);

                SignedPreKeyRecord pniSigned = pniPair != null ? generateSignedPreKey(pniPair, nextPreKeyId(), now) : null;
                KyberPreKeyRecord pniLastResort = pniPair != null ? generateKyberPreKey(pniPair, nextPreKeyId(), now) : null;
                if (pniSigned != null && pniLastResort != null) {
                    store.storeSignedPreKey(pniSigned.getId(), pniSigned);
                    store.storeKyberPreKey(pniLastResort.getId(), pniLastResort);
                }

                JSONObject accountAttributes = new JSONObject()
                    .put("fetchesMessages", true)
                    .put("registrationId", aciRegId)
                    .put("pniRegistrationId", pniRegId)
                    .put("name", deviceName)
                    .put("capabilities", new JSONObject()
                        .put("storage", true)
                        .put("gv2", true)
                        .put("gv1-migration", true)
                        .put("senderKey", true)
                        .put("announcementGroup", true)
                        .put("changeNumber", true)
                        .put("stories", false)
                        .put("giftBadges", false)
                        .put("pni", true)
                        .put("paymentActivation", false));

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
                    (prov.aci() + ":" + password).getBytes(StandardCharsets.UTF_8)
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
                JSONObject respJson = new JSONObject(new String(response.body(), StandardCharsets.UTF_8));
                int deviceId = respJson.optInt("deviceId", 2);
                String profileKeyB64 = prov.profileKey() != null
                    ? Base64.getEncoder().encodeToString(prov.profileKey())
                    : null;

                SignalEncryptedStore.AccountState linkedAccount = new SignalEncryptedStore.AccountState(
                    prov.aci(),
                    prov.pni(),
                    prov.number(),
                    deviceId,
                    deviceName,
                    password,
                    profileKeyB64,
                    aciRegId,
                    pniRegId,
                    Base64.getEncoder().encodeToString(aciPair.serialize()),
                    pniPair != null ? Base64.getEncoder().encodeToString(pniPair.serialize()) : null,
                    System.currentTimeMillis()
                );
                synchronized (stateLock) {
                    if (source != provisioningConnection || scheduler.isShutdown()) return;
                    store.saveAccount(linkedAccount);
                    state = "connected";
                    activeProvisioningUri = null;
                    activeDeviceName = deviceName;
                    lastError = null;
                }
                closeProvisioningQuietly();
                connectAuthenticatedChatQuietly();
                uploadInitialOneTimePreKeysQuietly(aciPair);
            } catch (Exception failed) {
                synchronized (stateLock) {
                    if (source != provisioningConnection || scheduler.isShutdown()) return;
                    Log.w(TAG, "Signal provisioning completion failed", failed);
                    state = "error";
                    activeProvisioningUri = null;
                    lastError = failed.getMessage() == null ? "Signal device link failed" : failed.getMessage();
                }
                closeProvisioningQuietly();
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

        private void connectAuthenticatedChatQuietly() {
            SignalEncryptedStore.AccountState acct = store.account();
            if (acct == null || !acct.isLinked() || scheduler.isShutdown()) return;
            closeAuthConnectionQuietly();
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
                            handleIncomingEnvelope(envelopeBytes, serverDeliveryTimestamp);
                            try {
                                ack.send();
                            } catch (ChatServiceException ignored) {
                            }
                        }

                        @Override public void onQueueEmpty(ChatConnection connection) {
                            if (!scheduler.isShutdown() && connection == authConnection) store.touchLastSync(System.currentTimeMillis());
                        }

                        @Override public void onConnectionInterrupted(ChatConnection connection, ChatServiceException cause) {
                            if (scheduler.isShutdown() || connection != authConnection) return;
                            websocketConnected = false;
                            if (cause != null && cause.getMessage() != null) {
                                lastError = cause.getMessage();
                            }
                            scheduleReconnect();
                        }
                    }
                ).get(NETWORK_OP_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                authConnection = conn;
                if (scheduler.isShutdown()) {
                    closeAuthConnectionQuietly();
                    return;
                }
                conn.start();
                websocketConnected = true;
                reconnectAttempt = 0;
                state = "connected";
                lastError = null;
                store.touchLastSync(System.currentTimeMillis());
            } catch (Exception failed) {
                websocketConnected = false;
                lastError = failed.getMessage();
                scheduleReconnect();
            }
        }

        private void scheduleReconnect() {
            SignalEncryptedStore.AccountState acct = store.account();
            if (acct == null || !acct.isLinked() || scheduler.isShutdown()) return;
            synchronized (stateLock) {
                if (scheduler.isShutdown()) return;
                if (reconnectFuture != null) {
                    reconnectFuture.cancel(false);
                }
                long delaySec = Math.min(60L, 2L << Math.min(reconnectAttempt, 5));
                reconnectAttempt += 1;
                reconnectFuture = scheduler.schedule(this::connectAuthenticatedChatQuietly, delaySec, TimeUnit.SECONDS);
            }
        }

        private void handleIncomingEnvelope(byte[] envelopeBytes, long serverDeliveryTimestamp) {
            SignalEncryptedStore.AccountState acct = store.account();
            if (acct == null || !acct.isLinked()) return;
            try {
                SignalProtoWire.Envelope envelope = SignalProtoWire.decodeEnvelope(envelopeBytes);
                if (envelope.content() == null || envelope.content().length == 0) return;

                String senderId = envelope.sourceServiceId();
                String senderE164 = envelope.sourceE164();
                byte[] paddedPlaintext;

                if (envelope.type() == SignalProtoWire.ENVELOPE_TYPE_UNIDENTIFIED_SENDER) {
                    ECPublicKey trustRoot = new ECPublicKey(
                        Base64.getDecoder().decode(SignalProtoWire.SIGNAL_PRODUCTION_TRUST_ROOT_B64)
                    );
                    SealedSessionCipher sealed = new SealedSessionCipher(
                        store,
                        UUID.fromString(acct.aci()),
                        acct.number(),
                        acct.deviceId()
                    );
                    SealedSessionCipher.DecryptionResult decrypted = sealed.decrypt(
                        new CertificateValidator(trustRoot),
                        envelope.content(),
                        envelope.timestamp() > 0L ? envelope.timestamp() : serverDeliveryTimestamp
                    );
                    senderId = decrypted.getSenderUuid();
                    if (decrypted.getSenderE164().isPresent()) {
                        senderE164 = decrypted.getSenderE164().get();
                    }
                    paddedPlaintext = decrypted.getPaddedMessage();
                } else if (envelope.type() == SignalProtoWire.ENVELOPE_TYPE_PREKEY_BUNDLE) {
                    if (senderId == null || senderId.isBlank()) return;
                    SessionCipher cipher = new SessionCipher(
                        store,
                        new SignalProtocolAddress(acct.aci(), acct.deviceId()),
                        new SignalProtocolAddress(senderId, envelope.sourceDevice())
                    );
                    paddedPlaintext = cipher.decrypt(new PreKeySignalMessage(envelope.content()));
                } else if (envelope.type() == SignalProtoWire.ENVELOPE_TYPE_CIPHERTEXT) {
                    if (senderId == null || senderId.isBlank()) return;
                    SessionCipher cipher = new SessionCipher(
                        store,
                        new SignalProtocolAddress(acct.aci(), acct.deviceId()),
                        new SignalProtocolAddress(senderId, envelope.sourceDevice())
                    );
                    paddedPlaintext = cipher.decrypt(new SignalMessage(envelope.content()));
                } else if (envelope.type() == SignalProtoWire.ENVELOPE_TYPE_PLAINTEXT_CONTENT) {
                    paddedPlaintext = envelope.content();
                } else {
                    return;
                }

                byte[] contentBytes = SignalProtoWire.unpadMessage(paddedPlaintext);
                SignalProtoWire.DecodedContent decoded = SignalProtoWire.decodeContent(contentBytes);
                long ts = envelope.timestamp() > 0L ? envelope.timestamp() : serverDeliveryTimestamp;
                String msgId = envelope.serverGuid() != null && !envelope.serverGuid().isBlank()
                    ? envelope.serverGuid()
                    : "sig-" + ts + "-" + Math.abs((senderId == null ? "" : senderId).hashCode());

                ingestDecodedContent(acct, decoded, senderId, senderE164, msgId, ts);
                store.touchLastSync(System.currentTimeMillis());
            } catch (Exception failed) {
                Log.w(TAG, "Failed to process incoming Signal envelope", failed);
            }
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
            if (decoded.dataMessage() != null && hasMessageContent(decoded.dataMessage())) {
                SignalProtoWire.DataMessage dm = decoded.dataMessage();
                String chatId = dm.groupMasterKey() != null
                    ? "group:" + Base64.getUrlEncoder().withoutPadding().encodeToString(dm.groupMasterKey())
                    : (senderId != null && !senderId.isBlank() ? senderId : senderE164);
                if (chatId != null && !chatId.isBlank()) {
                    String chatType = dm.groupMasterKey() != null ? "group" : "direct";
                    String label = senderE164 != null && !senderE164.isBlank() ? senderE164 : chatId;
                    List<SignalEncryptedStore.AttachmentRecord> attachments = convertPointersToRecords(msgId, dm.attachments());
                    store.recordMessage(
                        chatId,
                        chatType,
                        label,
                        senderE164,
                        senderId,
                        msgId,
                        senderId != null ? senderId : chatId,
                        label,
                        "inbound",
                        dm.body() == null ? "" : dm.body(),
                        dm.timestamp() > 0L ? dm.timestamp() : ts,
                        false,
                        attachments
                    );
                }
            }
            if (decoded.syncSentMessage() != null && decoded.syncSentMessage().message() != null
                && hasMessageContent(decoded.syncSentMessage().message())) {
                SignalProtoWire.SyncSentMessage sent = decoded.syncSentMessage();
                SignalProtoWire.DataMessage dm = sent.message();
                String targetId = sent.destinationServiceId() != null && !sent.destinationServiceId().isBlank()
                    ? sent.destinationServiceId()
                    : sent.destinationE164();
                if (targetId != null && !targetId.isBlank()) {
                    String label = sent.destinationE164() != null ? sent.destinationE164() : targetId;
                    String syncMsgId = "sync-" + (sent.timestamp() > 0L ? sent.timestamp() : ts);
                    List<SignalEncryptedStore.AttachmentRecord> attachments = convertPointersToRecords(syncMsgId, dm.attachments());
                    store.recordMessage(
                        targetId,
                        "direct",
                        label,
                        sent.destinationE164(),
                        sent.destinationServiceId(),
                        syncMsgId,
                        acct.aci(),
                        "You",
                        "outbound",
                        dm.body() == null ? "" : dm.body(),
                        sent.timestamp() > 0L ? sent.timestamp() : ts,
                        true,
                        attachments
                    );
                }
            }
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
                records.add(
                    new SignalEncryptedStore.AttachmentRecord(
                        attId,
                        ptr.contentType() == null || ptr.contentType().isBlank()
                            ? "application/octet-stream"
                            : ptr.contentType().trim(),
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
                        ptr.uploadTimestamp()
                    )
                );
            }
            return records;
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

        @Override public JSONObject listChats(int limit) throws JSONException {
            JSONArray chatsArr = new JSONArray();
            for (SignalEncryptedStore.ChatRecord chat : store.listChats(limit)) {
                chatsArr.put(chat.toJson());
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
                    failed.getMessage() == null ? "Signal CDN download failed" : failed.getMessage()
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
                    0,
                    Math.max(0, item.width()),
                    Math.max(0, item.height()),
                    safeCaption,
                    uploaded.uploadTimestamp()
                );
                String attId = "att_" + UUID.randomUUID().toString().replace("-", "");
                SignalEncryptedStore.AttachmentRecord record = new SignalEncryptedStore.AttachmentRecord(
                    attId,
                    contentType,
                    safeName,
                    encrypted.plaintextSize(),
                    Math.max(0, item.width()),
                    Math.max(0, item.height()),
                    safeCaption,
                    uploaded.cdnNumber(),
                    uploaded.cdnKey(),
                    uploaded.cdnId(),
                    Base64.getEncoder().encodeToString(encrypted.key()),
                    Base64.getEncoder().encodeToString(encrypted.digest()),
                    uploaded.uploadTimestamp()
                );
                pointers.add(pointer);
                records.add(record);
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
                throw new BridgeException(502, "Bad Gateway", "UPSTREAM_ERROR", "Signal WebSocket is disconnected");
            }

            SignalEncryptedStore.ChatRecord existingChat = store.findChat(chatId);
            String recipientIdStr = existingChat != null && existingChat.aci() != null ? existingChat.aci() : chatId;
            ServiceId recipientServiceId;
            try {
                recipientServiceId = ServiceId.parseFromString(recipientIdStr);
            } catch (ServiceId.InvalidServiceIdException invalid) {
                throw new BridgeException(
                    400,
                    "Bad Request",
                    "INVALID_ARGUMENT",
                    "Recipient must be a valid Signal ACI/ServiceId or known chatId"
                );
            }

            final AuthenticatedChatConnection activeConn = conn;
            UploadedAttachmentBundle uploaded = attachments.isEmpty()
                ? new UploadedAttachmentBundle(List.of(), List.of(), Map.of())
                : prepareAndUploadAttachments(attachments, () -> requestUploadForm(activeConn));

            long timestamp = System.currentTimeMillis();
            String safeText = text == null ? "" : text;
            String wireBody = safeText.isEmpty() && !uploaded.pointers().isEmpty() ? null : safeText;
            byte[] paddedContent = SignalProtoWire.padMessage(
                SignalProtoWire.encodeDataContent(wireBody, timestamp, uploaded.pointers())
            );
            SignalProtocolAddress localAddress = new SignalProtocolAddress(acct.aci(), acct.deviceId());

            try {
                List<Integer> targetDevices = store.getAllDeviceSessionIds(recipientServiceId.toServiceIdString());
                if (targetDevices.isEmpty()) {
                    AuthKeysService keysService = new AuthKeysService(activeConn);
                    RequestResult<Pair<IdentityKey, List<PreKeyBundle>>, ?> preKeysResult = keysService
                        .getPreKeys(recipientServiceId, DeviceSpecifier.AllDevices.INSTANCE)
                        .get(NETWORK_OP_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                    if (!(preKeysResult instanceof RequestResult.Success<?> success)) {
                        throw new BridgeException(502, "Bad Gateway", "UPSTREAM_ERROR", "Failed to fetch recipient Signal prekeys");
                    }
                    @SuppressWarnings("unchecked")
                    Pair<IdentityKey, List<PreKeyBundle>> pair = (Pair<IdentityKey, List<PreKeyBundle>>) success.getResult();
                    List<PreKeyBundle> bundles = pair.getSecond();
                    targetDevices = new ArrayList<>(bundles.size());
                    for (PreKeyBundle bundle : bundles) {
                        SignalProtocolAddress remoteAddr = new SignalProtocolAddress(recipientServiceId, bundle.getDeviceId());
                        new SessionBuilder(store, localAddress, remoteAddr).process(bundle);
                        targetDevices.add(bundle.getDeviceId());
                    }
                }

                List<SingleOutboundMessage<CiphertextMessage>> outbound = new ArrayList<>(targetDevices.size());
                for (int targetDeviceId : targetDevices) {
                    SignalProtocolAddress remoteAddr = new SignalProtocolAddress(recipientServiceId, targetDeviceId);
                    SessionCipher cipher = new SessionCipher(store, localAddress, remoteAddr);
                    CiphertextMessage encrypted = cipher.encrypt(paddedContent);
                    int remoteRegId = cipher.getRemoteRegistrationId();
                    outbound.add(new SingleOutboundMessage<>(targetDeviceId, remoteRegId, encrypted));
                }

                AuthMessagesService messagesService = new AuthMessagesService(activeConn);
                RequestResult<?, ?> sendResult = messagesService
                    .sendMessage(recipientServiceId, timestamp, outbound, false, false)
                    .get(NETWORK_OP_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                if (!(sendResult instanceof RequestResult.Success<?>)) {
                    throw new BridgeException(502, "Bad Gateway", "UPSTREAM_ERROR", "Signal server rejected message send");
                }

                sendSyncCopyToOwnDevicesQuietly(
                    activeConn,
                    acct,
                    localAddress,
                    recipientServiceId.toServiceIdString(),
                    existingChat != null ? existingChat.number() : null,
                    wireBody,
                    timestamp,
                    uploaded.pointers()
                );

                for (Map.Entry<String, byte[]> entry : uploaded.plaintextById().entrySet()) {
                    store.putAttachmentBlob(entry.getKey(), entry.getValue());
                }

                String targetChatId = existingChat != null ? existingChat.id() : recipientServiceId.toServiceIdString();
                SignalEncryptedStore.MessageRecord saved = store.recordMessage(
                    targetChatId,
                    existingChat != null ? existingChat.type() : "direct",
                    existingChat != null ? existingChat.title() : targetChatId,
                    existingChat != null ? existingChat.number() : null,
                    recipientServiceId.toServiceIdString(),
                    "out-" + timestamp + "-" + UUID.randomUUID(),
                    acct.aci(),
                    "You",
                    "outbound",
                    safeText,
                    timestamp,
                    true,
                    uploaded.records()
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
                String msg = failed.getMessage() == null ? "Signal encryption or send failed" : failed.getMessage();
                throw new BridgeException(502, "Bad Gateway", "UPSTREAM_ERROR", msg);
            }
        }

        private void sendSyncCopyToOwnDevicesQuietly(
            AuthenticatedChatConnection conn,
            SignalEncryptedStore.AccountState acct,
            SignalProtocolAddress localAddress,
            String recipientAci,
            String recipientE164,
            String text,
            long timestamp,
            List<SignalProtoWire.AttachmentPointer> pointers
        ) {
            try {
                List<Integer> ownDevices = store.getAllDeviceSessionIds(acct.aci());
                if (ownDevices.isEmpty()) return;
                byte[] syncPadded = SignalProtoWire.padMessage(
                    SignalProtoWire.encodeSyncSentContent(recipientAci, recipientE164, text, timestamp, pointers)
                );
                List<SingleOutboundMessage<CiphertextMessage>> syncOutbound = new ArrayList<>();
                for (int ownDeviceId : ownDevices) {
                    if (ownDeviceId == acct.deviceId()) continue;
                    SignalProtocolAddress siblingAddr = new SignalProtocolAddress(acct.aci(), ownDeviceId);
                    SessionCipher cipher = new SessionCipher(store, localAddress, siblingAddr);
                    CiphertextMessage encrypted = cipher.encrypt(syncPadded);
                    syncOutbound.add(new SingleOutboundMessage<>(ownDeviceId, cipher.getRemoteRegistrationId(), encrypted));
                }
                if (!syncOutbound.isEmpty()) {
                    new AuthMessagesService(conn)
                        .sendSyncMessage(timestamp, syncOutbound, false)
                        .get(NETWORK_OP_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                }
            } catch (Exception ignored) {
            }
        }

        @Override public JSONObject disconnect(boolean wipe) throws JSONException {
            cancelReconnect();
            closeProvisioningQuietly();
            closeAuthConnectionQuietly();
            synchronized (stateLock) {
                state = "disconnected";
                activeProvisioningUri = null;
                activeDeviceName = null;
                websocketConnected = false;
                lastError = null;
                if (wipe) store.wipe();
            }
            return new JSONObject()
                .put("ok", true)
                .put("state", "disconnected")
                .put("wiped", wipe);
        }

        @Override public void close() {
            synchronized (stateLock) {
                scheduler.shutdownNow();
                cancelReconnect();
            }
            store.retire();
            closeProvisioningQuietly();
            closeAuthConnectionQuietly();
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
            ProvisioningConnection conn = provisioningConnection;
            provisioningConnection = null;
            if (conn != null) {
                try {
                    var done = conn.disconnect();
                    if (!scheduler.isShutdown()) done.get(3_000, TimeUnit.MILLISECONDS);
                } catch (Exception ignored) {
                }
            }
        }

        private void closeAuthConnectionQuietly() {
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
            return (preKeyCounter.getAndIncrement() & 0x00ff_ffff) + 1;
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
