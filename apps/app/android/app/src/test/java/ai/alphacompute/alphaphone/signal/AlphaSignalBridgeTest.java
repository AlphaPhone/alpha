package ai.alphacompute.alphaphone.signal;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.fail;

import android.app.Application;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.signal.libsignal.protocol.IdentityKeyPair;
import org.signal.libsignal.protocol.ServiceId;
import org.signal.libsignal.protocol.SignalProtocolAddress;
import org.signal.libsignal.protocol.fingerprint.NumericFingerprintGenerator;
import org.signal.libsignal.protocol.state.IdentityKeyStore;
import org.signal.libsignal.zkgroup.groups.GroupMasterKey;
import org.signal.libsignal.zkgroup.groups.GroupSecretParams;

/**
 * Verifies loopback auth/host/origin hardening, Keystore AES-256-GCM store persistence and wipe,
 * Signal protobuf/provisioning wire formatting, and full 7-endpoint HTTP/JSON lifecycle in
 * {@link AlphaSignalBridge}.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class AlphaSignalBridgeTest {
    private Application app;
    private Path tempDir;
    private SignalEncryptedStore store;
    private FakeSignalBackend fakeBackend;
    private AlphaSignalBridge bridge;

    @Before
    public void setUp() throws Exception {
        app = RuntimeEnvironment.getApplication();
        tempDir = Files.createTempDirectory("alpha-signal-bridge-test");
        byte[] key32 = new byte[32];
        for (int i = 0; i < 32; i++) {
            key32[i] = (byte) (i + 11);
        }
        store = new SignalEncryptedStore(tempDir.resolve("store.enc"), SignalEncryptedStore.aesGcmCipher(key32));
        fakeBackend = new FakeSignalBackend(store);
        bridge = new AlphaSignalBridge(fakeBackend);
    }

    @After
    public void tearDown() throws Exception {
        if (bridge != null) {
            bridge.stop();
        }
        AlphaSignalBridge.stopIfRunning();
        if (tempDir != null) {
            Files.walk(tempDir)
                .sorted((a, b) -> b.compareTo(a))
                .forEach(path -> {
                    try {
                        Files.deleteIfExists(path);
                    } catch (IOException ignored) {
                    }
                });
        }
    }

    @Test
    public void bridgeIsDefaultOffBindsLoopbackEnforcesBearerAuthAndStopsCleanly() throws Exception {
        assertFalse(bridge.isRunning());
        assertEquals(0, bridge.port());
        assertNull(bridge.baseUrl());
        assertNull(bridge.bearerToken());

        AlphaSignalBridge.Session session = bridge.startSession();
        assertTrue(bridge.isRunning());
        assertTrue(session.port() > 0);
        assertEquals("http://127.0.0.1:" + session.port(), session.baseUrl());
        assertEquals(64, session.bearerToken().length());

        String host = "127.0.0.1:" + session.port();
        String auth = "Bearer " + session.bearerToken();

        RawReply missingAuth = sendRaw(session.port(), buildHttp("GET", "/status", host, null, null, null));
        assertEquals(401, missingAuth.status);
        assertEquals("UNAUTHORIZED", new JSONObject(missingAuth.body).getString("code"));

        RawReply wrongAuth = sendRaw(session.port(), buildHttp("GET", "/status", host, "Bearer " + "f".repeat(64), null, null));
        assertEquals(401, wrongAuth.status);
        assertEquals("UNAUTHORIZED", new JSONObject(wrongAuth.body).getString("code"));

        RawReply withOrigin = sendRaw(session.port(), buildHttp("GET", "/status", host, auth, "https://evil.example", null));
        assertEquals(403, withOrigin.status);
        assertEquals("ORIGIN_FORBIDDEN", new JSONObject(withOrigin.body).getString("code"));

        RawReply badHost = sendRaw(session.port(), buildHttp("GET", "/status", "evil.example:" + session.port(), auth, null, null));
        assertEquals(403, badHost.status);
        assertEquals("INVALID_HOST", new JSONObject(badHost.body).getString("code"));

        RawReply portlessHost = sendRaw(session.port(), buildHttp("GET", "/status", "127.0.0.1", auth, null, null));
        assertEquals(403, portlessHost.status);
        assertEquals("INVALID_HOST", new JSONObject(portlessHost.body).getString("code"));

        String dupHost = "GET /status HTTP/1.1\r\nHost: " + host + "\r\nHost: localhost:" + session.port()
            + "\r\nAuthorization: " + auth + "\r\n\r\n";
        assertEquals(400, sendRaw(session.port(), dupHost).status);

        String chunked = "POST /send HTTP/1.1\r\nHost: " + host + "\r\nAuthorization: " + auth
            + "\r\nTransfer-Encoding: chunked\r\n\r\n0\r\n\r\n";
        assertEquals(400, sendRaw(session.port(), chunked).status);

        String oversized = "POST /send HTTP/1.1\r\nHost: " + host + "\r\nAuthorization: " + auth
            + "\r\nContent-Length: 70000\r\n\r\n";
        RawReply tooLarge = sendRaw(session.port(), oversized);
        assertEquals(413, tooLarge.status);
        assertEquals("PAYLOAD_TOO_LARGE", new JSONObject(tooLarge.body).getString("code"));

        assertEquals(405, sendRaw(session.port(), buildHttp("DELETE", "/status", host, auth, null, null)).status);
        assertEquals(404, sendRaw(session.port(), buildHttp("GET", "/nope", host, auth, null, null)).status);

        RawReply ok = sendRaw(session.port(), buildHttp("GET", "/status", "localhost:" + session.port(), auth, null, null));
        assertEquals(200, ok.status);
        assertTrue(new JSONObject(ok.body).getBoolean("ok"));

        bridge.stop();
        assertFalse(bridge.isRunning());
        assertEquals(0, bridge.port());
        assertNull(bridge.baseUrl());
        assertNull(bridge.bearerToken());
        assertTrue(fakeBackend.closed);
    }

    @Test
    public void encryptedStorePersistsCiphertextReloadsStateAndWipesCleanly() throws Exception {
        byte[] key32 = new byte[32];
        Arrays.fill(key32, (byte) 0x5a);
        Path storePath = tempDir.resolve("encrypted-reload.enc");
        SignalEncryptedStore writer = new SignalEncryptedStore(storePath, SignalEncryptedStore.aesGcmCipher(key32));

        SignalEncryptedStore.AccountState acct = new SignalEncryptedStore.AccountState(
            "11111111-2222-3333-4444-555555555555",
            "66666666-7777-8888-9999-aaaaaaaaaaaa",
            "+14155550199",
            2,
            "Alpha Phone",
            "super-secret-signal-password",
            "cHJvZmlsZWtleQ==",
            12345,
            54321,
            "aWRlbnRpdHktcGFpcg==",
            null,
            1_733_600_000_000L
        );
        writer.saveAccount(acct);
        writer.putRawSession("alice-aci.1", new byte[] { 1, 2, 3, 4, 5 });
        writer.recordMessage(
            "alice-aci",
            "direct",
            "Alice",
            "+14155550100",
            "alice-aci",
            "m-1",
            "alice-aci",
            "Alice",
            "inbound",
            "Top secret launch itinerary",
            1_733_600_001_000L,
            false
        );

        assertTrue(Files.isRegularFile(storePath));
        String rawDiskText = new String(Files.readAllBytes(storePath), StandardCharsets.ISO_8859_1);
        assertFalse(rawDiskText.contains("super-secret-signal-password"));
        assertFalse(rawDiskText.contains("Top secret launch itinerary"));
        assertFalse(rawDiskText.contains("+14155550199"));

        SignalEncryptedStore reader = new SignalEncryptedStore(storePath, SignalEncryptedStore.aesGcmCipher(key32));
        SignalEncryptedStore.AccountState reloaded = reader.account();
        assertNotNull(reloaded);
        assertTrue(reloaded.isLinked());
        assertEquals(acct.aci(), reloaded.aci());
        assertEquals(acct.number(), reloaded.number());
        assertEquals(acct.password(), reloaded.password());
        assertEquals(2, reloaded.deviceId());
        assertArrayEquals(new byte[] { 1, 2, 3, 4, 5 }, reader.getRawSession("alice-aci.1"));
        assertEquals(1, reader.chatCount());
        assertEquals(1, reader.totalUnreadCount());
        List<SignalEncryptedStore.MessageRecord> msgs = reader.listMessages("alice-aci", 10, 0L);
        assertEquals(1, msgs.size());
        assertEquals("Top secret launch itinerary", msgs.get(0).text());

        reader.wipe();
        assertNull(reader.account());
        assertEquals(0, reader.chatCount());
        assertEquals(0, reader.totalUnreadCount());
        assertFalse(Files.exists(storePath));

        Path providerIvPath = tempDir.resolve("provider-iv.enc");
        SignalEncryptedStore providerWriter = new SignalEncryptedStore(
            providerIvPath,
            SignalEncryptedStore.aesGcmCipherWithProviderIv(key32)
        );
        providerWriter.saveAccount(acct);
        SignalEncryptedStore providerReader = new SignalEncryptedStore(
            providerIvPath,
            SignalEncryptedStore.aesGcmCipherWithProviderIv(key32)
        );
        assertNotNull(providerReader.account());
        assertEquals(acct.password(), providerReader.account().password());

        Path fileA = SignalEncryptedStore.storePath(app, "a".repeat(64));
        Path fileB = SignalEncryptedStore.storePath(app, "b".repeat(64));
        assertThrows(IllegalArgumentException.class, () -> SignalEncryptedStore.storePath(app, ".."));
        Path unscoped = fileA.getParent().getParent().resolve("store.enc");
        SignalEncryptedStore.CipherEngine cipher = SignalEncryptedStore.aesGcmCipher(key32);
        new SignalEncryptedStore(unscoped, cipher).saveAccount(acct);
        SignalEncryptedStore ownerA = new SignalEncryptedStore(fileA, cipher);
        assertNull(ownerA.account());
        ownerA.saveAccount(acct);
        var ownerB = new SignalEncryptedStore(fileB, cipher);
        assertNull(ownerB.account());
        String blob = "att_same_id";
        ownerA.putAttachmentBlob(blob, new byte[] { 1 });
        assertNull(ownerB.getAttachmentBlob(blob));
        ownerB.putAttachmentBlob(blob, new byte[] { 2 });
        assertFalse(Files.exists(fileA.resolveSibling("store.key")));
        var locked = new SignalEncryptedStore(fileA, SignalEncryptedStore.aesGcmCipher(new byte[32]));
        assertTrue(locked.isStoreLocked());
        assertThrows(IllegalStateException.class, locked::account);
        assertThrows(IllegalStateException.class, locked::wipe);
        assertThrows(IllegalStateException.class, () -> locked.putAttachmentBlob(blob, new byte[] { 3 }));
        assertThrows(IllegalStateException.class, () -> locked.saveAccount(acct));
        assertThrows(IllegalStateException.class, () -> new SignalClientEngine.LibSignalClientEngine(locked));
        var restored = new SignalEncryptedStore(fileA, cipher);
        assertEquals(acct.password(), restored.account().password());
        assertArrayEquals(new byte[] { 1 }, restored.getAttachmentBlob(blob));
        restored.recordLiveEvent("message", "chat-A", "message-A", 1L, null);
        assertEquals(1, restored.pollEvents(0, 10).getJSONArray("events").length());
        restored.wipe();
        assertEquals(0, restored.pollEvents(0, 10).getJSONArray("events").length());
        assertNull(restored.getAttachmentBlob(blob));
        assertArrayEquals(new byte[] { 2 }, ownerB.getAttachmentBlob(blob));
        assertFalse(Files.exists(fileA));
        assertTrue(Files.exists(unscoped));
        restored.saveAccount(acct);
        assertTrue(Files.exists(fileA));
        ownerA.retire();
        assertThrows(IllegalStateException.class, ownerA::wipe);
        assertThrows(IllegalStateException.class, ownerA::account);
        assertThrows(IllegalStateException.class, ownerA::allocatePreKeyId);
        assertThrows(IllegalStateException.class, () -> ownerA.putAttachmentBlob(blob, new byte[] { 4 }));
        assertNull(restored.getAttachmentBlob(blob));
        assertThrows(IllegalStateException.class, () -> ownerA.saveAccount(acct));
        assertEquals(acct.password(), new SignalEncryptedStore(fileA, cipher).account().password());
    }

    @Test
    public void lateProvisioningConnectionsCannotOutliveDisconnectReplacementOrRetirement() throws Exception {
        var engine = new SignalClientEngine.LibSignalClientEngine(store, new SignalAttachmentCdnClient.HttpSignalAttachmentCdnClient());
        bridge = new AlphaSignalBridge(engine);
        Object initial = engine.beginLinkAttempt();
        assertTrue(engine.currentLinkAttempt(initial));
        Object replacement = engine.beginLinkAttempt();
        assertFalse(engine.currentLinkAttempt(initial));
        assertTrue(engine.currentLinkAttempt(replacement));
        assertTrue(engine.disconnect(true).getBoolean("wiped"));
        assertFalse(engine.currentLinkAttempt(replacement));
        Object fresh = engine.beginLinkAttempt();
        assertTrue(engine.currentLinkAttempt(fresh));
        assertFalse(engine.currentLinkAttempt(replacement));
        engine.close();
        assertFalse(engine.currentLinkAttempt(fresh));
        assertThrows(SignalClientEngine.BridgeException.class, engine::beginLinkAttempt);
    }

    // spec/app/signal/index.md, "Story: Link and use my Signal account on my phone"
    @Test
    public void readReceiptReportsOnlyMessagesThroughTheDisplayedTimestamp() throws Exception {
        fakeBackend.completeFakeLink("owner-aci", "+14155550199");
        long shown = 1_733_600_001_000L;
        for (int i = 0; i < 2; i++) {
            store.recordMessage("alice", "direct", "Alice", null, "alice", "m-" + i, "alice",
                "Alice", "inbound", "hello", shown + i, false);
        }
        var engine = new SignalClientEngine.LibSignalClientEngine(store, new SignalAttachmentCdnClient.HttpSignalAttachmentCdnClient());
        bridge = new AlphaSignalBridge(engine);
        var session = bridge.startSession();
        String host = "127.0.0.1:" + session.port();
        String auth = "Bearer " + session.bearerToken();
        for (Object invalid : new Object[] { null, 0, -1, 1.25, "bogus", "bob:last:" + shown }) {
            String body = new JSONObject().put("chatId", "alice").put("upTo", invalid).toString();
            RawReply reply = sendRaw(session.port(), buildHttp("POST", "/read", host, auth, null, body));
            assertEquals(400, reply.status);
            assertEquals(2, store.totalUnreadCount());
        }
        long start = store.pollEvents(0, 1).getLong("latestSeq");
        for (int expected : new int[] { 1, 0 }) {
            Object target = expected == 1 ? "alice:last:" + shown : shown;
            String body = new JSONObject().put("chatId", "alice").put("upTo", target).toString();
            RawReply reply = sendRaw(session.port(), buildHttp("POST", "/read", host, auth, null, body));
            assertEquals(200, reply.status);
            JSONObject result = new JSONObject(reply.body);
            assertTrue(result.getBoolean("ok"));
            assertEquals("alice", result.getString("chatId"));
            assertEquals(expected, result.getInt("marked"));
            assertEquals(shown, result.getLong("readUpTo"));
            assertEquals(1, result.getInt("unread"));
            assertEquals(1, store.findChat("alice").unreadCount());
        }
        assertEquals(0, engine.markRead("alice", shown + 1).getInt("unread"));
        assertEquals(0, store.totalUnreadCount());
        var events = store.pollEvents(start, 10).getJSONArray("events");
        assertEquals(2, events.length());
        for (int i = 0; i < events.length(); i++) {
            JSONObject event = events.getJSONObject(i);
            assertEquals("read", event.getString("type"));
            assertEquals("alice", event.getString("chatId"));
            assertEquals(shown + i, event.getLong("timestamp"));
            assertEquals(1 - i, event.getInt("unread"));
        }

        for (int i = 2; i < 5; i++) {
            store.recordMessage("alice", "direct", "Alice", null, "alice", "m-" + i, "alice",
                "Alice", "inbound", "hello", shown + i, false);
        }
        assertEquals(List.of(shown + 2, shown + 3, shown + 4),
            store.markChatReadWithReceipt("alice", shown + 4).markedTimestamps());
        assertEquals(List.of(), store.markChatReadWithReceipt("alice", shown + 4).markedTimestamps());
    }

    // spec/app/signal/index.md, "Story: Link and use my Signal account on my phone"
    @Test
    public void linkedDeviceFollowsThePrimaryPhonesChoicesAndReportsItsRemoval() throws Exception {
        fakeBackend.completeFakeLink("owner-aci", "+14155550199");
        var acct = store.account();
        var engine = new SignalClientEngine.LibSignalClientEngine(store, new SignalAttachmentCdnClient.HttpSignalAttachmentCdnClient());
        bridge = new AlphaSignalBridge(engine);
        var session = bridge.startSession();
        String host = "127.0.0.1:" + session.port();
        String auth = "Bearer " + session.bearerToken();

        byte[] configurationSyncWithBothOff = { 18, 6, 74, 4, 8, 0, 24, 0 };
        var choices = SignalProtoWire.decodeContent(configurationSyncWithBothOff);
        engine.ingestDecodedContent(acct, choices, "someone-else", null, "s1", 1000L);
        assertTrue(store.privacy().readReceipts());
        engine.ingestDecodedContent(acct, choices, "owner-aci", null, "s2", 1001L);
        var privacy = new JSONObject(sendRaw(session.port(), buildHttp("GET", "/privacy", host, auth, null, null)).body);
        assertFalse(privacy.getBoolean("readReceipts"));
        assertFalse(privacy.getBoolean("typingIndicators"));

        long start = store.pollEvents(0, 1).getLong("latestSeq");
        engine.connectionLost(new java.util.concurrent.ExecutionException(
            new org.signal.libsignal.net.DeviceDeregisteredException("removed")));
        assertEquals("disconnected", engine.status().getString("state"));
        assertFalse(engine.status().getBoolean("connected"));
        assertEquals("revoked", store.pollEvents(start, 10).getJSONArray("events").getJSONObject(0).getString("type"));
    }

    // spec/app/signal/index.md, "Story: Link and use my Signal account on my phone"
    @Test
    public void groupMessageReachesEveryoneElseWhenOneMemberCannotBeReached() throws Exception {
        List<ServiceId> members = List.of(aci(1), aci(2), aci(3));
        var reached = new java.util.ArrayList<ServiceId>();
        SignalClientEngine.LibSignalClientEngine.sendToEach(members, () -> true, member -> {
            if (member.equals(aci(2))) throw new IOException("unregistered");
            reached.add(member);
        });
        assertEquals(List.of(aci(1), aci(3)), reached);
        assertThrows(IOException.class, () -> SignalClientEngine.LibSignalClientEngine.sendToEach(members, () -> true, member -> {
            throw new IOException("unregistered");
        }));

        var connected = new java.util.concurrent.atomic.AtomicBoolean(true);
        reached.clear();
        assertThrows(IOException.class, () -> SignalClientEngine.LibSignalClientEngine.sendToEach(members, connected::get, member -> {
            if (!connected.get()) throw new IOException("Signal session ended");
            reached.add(member);
            connected.set(false);
        }));
        assertEquals(List.of(aci(1)), reached);
    }

    private static ServiceId aci(long number) {
        return new ServiceId.Aci(new java.util.UUID(1L, number));
    }

    @Test
    public void groupHandlesRouteThroughTheSameLocalGroupWithoutExposingItsPrivateId() throws Exception {
        fakeBackend.completeFakeLink("fixture-owner", "+14155550199");
        var engine = new SignalClientEngine.LibSignalClientEngine(store, new SignalAttachmentCdnClient.HttpSignalAttachmentCdnClient());
        bridge = new AlphaSignalBridge(engine);
        String key = "group:" + java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]);
        store.upsertGroup(key, "Book club", List.of(), List.of(), 0, false, null);
        store.recordMessage(key, "group", null, null, null, "sample", "member", "Reader", "inbound",
            "Synthetic fixture", 1_733_600_001_000L, false);
        var session = bridge.startSession();
        String host = "127.0.0.1:" + session.port();
        String auth = "Bearer " + session.bearerToken();
        RawReply page = sendRaw(session.port(), buildHttp("GET", "/chats", host, auth, null, null));
        assertEquals(200, page.status);
        assertFalse(page.body.contains(key));
        JSONObject group = new JSONObject(page.body).getJSONArray("chats").getJSONObject(0);
        String handle = group.getString("id");
        assertTrue(SignalGroupRoutes.handle(handle));
        assertEquals("Book club", group.getString("title"));
        assertEquals(key, engine.resolveClientChat(handle));
        assertThrows(SignalClientEngine.BridgeException.class, () -> engine.resolveClientChat(key));
        String path = "/chats/" + URLEncoder.encode(handle, StandardCharsets.UTF_8) + "/messages";
        RawReply history = sendRaw(session.port(), buildHttp("GET", path, host, auth, null, null));
        assertEquals(200, history.status);
        assertFalse(history.body.contains(key));
        assertTrue(history.body.contains("Synthetic fixture"));
        assertEquals(handle, new JSONObject(history.body).getString("chatId"));
        long shown = 1_733_600_001_000L;
        store.recordMessage(key, "group", null, null, null, "later", "member", "Reader", "inbound",
            "Arrived after the preview", shown + 1, false);
        String wrong = new JSONObject().put("chat", handle).put("upTo", "other:last:" + shown).toString();
        RawReply refused = sendRaw(session.port(), buildHttp("POST", "/read", host, auth, null, wrong));
        assertEquals(400, refused.status);
        assertEquals(2, store.findChat(key).unreadCount());
        String mark = new JSONObject().put("chat", handle).put("upTo", handle + ":last:" + shown).toString();
        RawReply read = sendRaw(session.port(), buildHttp("POST", "/read", host, auth, null, mark));
        assertEquals(200, read.status);
        assertFalse(read.body.contains(key));
        var receipt = new JSONObject(read.body);
        assertEquals(handle, receipt.getString("chatId"));
        assertEquals(shown, receipt.getLong("readUpTo"));
        assertEquals(1, receipt.getInt("marked"));
        assertEquals(1, receipt.getInt("unread"));
        assertEquals(1, store.findChat(key).unreadCount());
        assertEquals("direct", engine.resolveClientChat("direct"));
        assertEquals(key, store.findChat(key).id());
        var reply = new JSONObject().put("chatId", key).put("text", "Synthetic fixture");
        var mapped = engine.clientReply(reply);
        assertEquals(key, reply.getString("chatId"));
        assertEquals(handle, mapped.getString("chatId"));
        assertEquals("Synthetic fixture", mapped.getString("text"));

        store.upsertGroup(key, null, List.of("fixture-owner", "member"), List.of("member"), null, null, null);
        JSONObject listed = new JSONObject(sendRaw(session.port(), buildHttp("GET", "/chats", host, auth, null, null)).body)
            .getJSONArray("chats").getJSONObject(0);
        assertFalse(listed.getBoolean("isAdmin"));
        JSONArray members = listed.getJSONArray("members");
        assertEquals("fixture-owner", members.getJSONObject(0).getString("aci"));
        assertEquals("member", members.getJSONObject(0).getString("role"));
        assertEquals("admin", members.getJSONObject(1).getString("role"));

        byte[] identifier = GroupSecretParams.deriveFromMasterKey(new GroupMasterKey(new byte[32]))
            .getPublicParams().getGroupIdentifier().serialize();
        long beforeTyping = store.pollEvents(0, 1).getLong("latestSeq");
        for (byte[] named : new byte[][] { new byte[32], identifier }) {
            var typing = new SignalProtoWire.TypingMessage(shown, SignalProtoWire.TYPING_ACTION_STARTED, named);
            engine.ingestDecodedContent(store.account(),
                new SignalProtoWire.DecodedContent(null, null, List.of(), null, typing, null, false, false),
                "member", null, "typing", shown);
        }
        JSONArray typingEvents = store.pollEvents(beforeTyping, 10).getJSONArray("events");
        assertEquals(1, typingEvents.length());
        assertEquals(key, typingEvents.getJSONObject(0).getString("chatId"));

        assertEquals(501, assertThrows(SignalClientEngine.BridgeException.class,
            () -> engine.createGroup("New", List.of("member"), 0, false, null)).statusCode);
        assertEquals(501, assertThrows(SignalClientEngine.BridgeException.class,
            () -> engine.updateGroup(key, "Renamed", null, null, null, null, null, null)).statusCode);
        assertEquals(409, assertThrows(SignalClientEngine.BridgeException.class,
            () -> engine.setDisappearing(key, 60)).statusCode);
        assertEquals("Book club", store.findChat(key).title());
        assertEquals(0, store.findChat(key).disappearingSeconds());
        assertEquals(1, store.chatCount());
        var next = new SignalEncryptedStore.AccountState(
            "other-fixture", null, null, 4, "Fixture", "other", null, 234, 234, "YWJj", null, 1L);
        store.saveAccount(next);
        assertThrows(SignalClientEngine.BridgeException.class, () -> engine.resolveClientChat(handle));
    }

    @Test
    public void refusesRelinkAndUnverifiedSafetyNumbersThroughTheProductionBridge() throws Exception {
        fakeBackend.completeFakeLink("owner-aci", "+14155550199");
        store.recordMessage("alice", "direct", "Alice", null, "alice", "m-1", "alice",
            "Alice", "inbound", "hello", 1_733_600_001_000L, false);
        var engine = new SignalClientEngine.LibSignalClientEngine(store, new SignalAttachmentCdnClient.HttpSignalAttachmentCdnClient());
        bridge = new AlphaSignalBridge(engine);
        var session = bridge.startSession();
        String host = "127.0.0.1:" + session.port();
        String auth = "Bearer " + session.bearerToken();
        RawReply relink = sendRaw(session.port(), buildHttp("POST", "/link/start", host, auth, null, "{}"));
        assertEquals(409, relink.status);
        assertTrue(relink.body.contains("ALREADY_LINKED"));
        assertEquals("owner-aci", store.account().aci());

        RawReply missing = sendRaw(session.port(), buildHttp("GET", "/safety-number/alice", host, auth, null, null));
        assertEquals(409, missing.status);
        assertTrue(missing.body.contains("SAFETY_NUMBER_UNAVAILABLE"));
        assertFalse(missing.body.contains("digits"));
        RawReply verify = sendRaw(session.port(), buildHttp("POST", "/safety-number/alice/verify", host, auth, null, "{}"));
        assertEquals(409, verify.status);
        assertEquals("unverified", store.getSafetyState("alice"));
        assertEquals("Unverified", store.findChat("alice").toJson().getString("safetyState"));
        assertEquals(1, store.listMessages("alice", 10, 0L).size());
    }

    @Test
    public void verifiesTheDisplayedLibsignalFingerprintOnceAndRejectsRotatedKeys() throws Exception {
        String self = "11111111-2222-4333-8444-555555555555";
        String peer = "66666666-7777-4888-8999-aaaaaaaaaaaa";
        IdentityKeyPair localKeys = IdentityKeyPair.generate();
        var original = IdentityKeyPair.generate().getPublicKey();
        var replacement = IdentityKeyPair.generate().getPublicKey();
        var address = new SignalProtocolAddress(peer, 1);
        store.saveAccount(new SignalEncryptedStore.AccountState(
            self, null, "+14155550199", 2, "Test device", "local-fixture", null,
            1234, 5678, Base64.getEncoder().encodeToString(localKeys.serialize()), null, 1L));
        store.recordMessage(peer, "direct", "Alice", null, peer, "message", peer,
            "Alice", "inbound", "hello", 1_733_600_001_000L, false);
        store.saveIdentity(address, original);
        var engine = new SignalClientEngine.LibSignalClientEngine(store, new SignalAttachmentCdnClient.HttpSignalAttachmentCdnClient());
        bridge = new AlphaSignalBridge(engine);

        // Reconstruct the other phone's display with the compact ACI encoding used by Signal Android.
        var onPeer = new NumericFingerprintGenerator(5200).createFor(
            2, ServiceId.Aci.parseFromString(peer).toServiceIdBinary(), original,
            ServiceId.Aci.parseFromString(self).toServiceIdBinary(), localKeys.getPublicKey());
        JSONObject first = engine.getSafetyNumber(peer);
        assertEquals("Unverified", first.getString("state"));
        assertTrue(first.getString("digits60").matches("[0-9]{5}( [0-9]{5}){11}"));
        assertEquals(onPeer.getDisplayableFingerprint().getDisplayText(), first.getString("digits60").replace(" ", ""));
        assertTrue(onPeer.getScannableFingerprint().compareTo(Base64.getDecoder().decode(first.getString("fingerprint"))));

        store.saveIdentity(address, replacement);
        assertEquals(409, assertThrows(SignalClientEngine.BridgeException.class, () -> engine.verifySafetyNumber(peer)).statusCode);
        assertFalse(store.isTrustedIdentity(address, replacement, IdentityKeyStore.Direction.SENDING));
        assertEquals("Changed", store.findChat(peer).toJson().getString("safetyState"));
        JSONObject changed = engine.getSafetyNumber(peer);
        assertFalse(first.getString("fingerprint").equals(changed.getString("fingerprint")));
        assertEquals("Changed", changed.getString("state"));
        JSONObject result = engine.verifySafetyNumber(peer);
        assertEquals("Verified", result.getString("state"));
        assertEquals(changed.getString("fingerprint"), result.getString("fingerprint"));
        assertTrue(store.isTrustedIdentity(address, replacement, IdentityKeyStore.Direction.SENDING));
        assertEquals(409, assertThrows(SignalClientEngine.BridgeException.class, () -> engine.verifySafetyNumber(peer)).statusCode);

        JSONArray events = store.pollEvents(0, 10).getJSONArray("events");
        JSONObject last = events.getJSONObject(events.length() - 1);
        assertEquals("safety", last.getString("type"));
        assertEquals("Verified", last.getString("state"));
    }

    @Test
    public void loopbackTargetsOnlyTheUniqueTimestampAndAuthenticatedAuthor() throws Exception {
        fakeBackend.completeFakeLink("owner-aci", "+14155550199");
        var engine = new SignalClientEngine.LibSignalClientEngine(store, new SignalAttachmentCdnClient.HttpSignalAttachmentCdnClient());
        bridge = new AlphaSignalBridge(engine);
        long ts = 1_733_600_001_000L;
        String guid = "11223344-1234-1234-1234-112233445566";
        var msg = store.recordMessage("alice", "direct", "Alice", null, "alice", guid,
            "alice", "Alice", "inbound", "hello", ts, false);
        JSONObject row = store.toPublicMessageJson(msg);
        assertTrue(row.get("id") instanceof Number);
        assertEquals(ts, row.getLong("id"));
        assertEquals(guid, row.getString("messageId"));
        JSONObject hit = store.searchMessages("hello", 10).get(0);
        assertEquals(ts, hit.getLong("id"));
        assertEquals(guid, hit.getString("messageId"));

        // A guessed, stale or ambiguous ID must fail before invoking Signal.
        assertEquals(409, assertThrows(SignalClientEngine.BridgeException.class,
            () -> engine.replyMessage("alice", ts + 1, "wrong")).statusCode);
        assertEquals(403, assertThrows(SignalClientEngine.BridgeException.class,
            () -> engine.editMessage("alice", ts, "wrong")).statusCode);
        assertEquals(403, assertThrows(SignalClientEngine.BridgeException.class,
            () -> engine.deleteMessage("alice", ts, true)).statusCode);
        assertNull(store.applyEdit("alice", ts, "another", "wrong", ts + 2));
        assertNull(store.applyDelete("alice", ts, "another", true));
        assertNull(store.applyReaction("alice", ts, "another", "owner-aci", "+", false));
        assertEquals("updated", store.applyEdit("alice", ts, "alice", "updated", ts + 3).text());
        assertTrue(engine.deleteMessage("alice", ts, false).getJSONObject("message").getBoolean("deletedForMe"));
        assertNull(store.applyEdit("alice", ts, "alice", "resurrected", ts + 4));

        store.recordMessage("alice", "direct", "Alice", null, "alice", "second-guid",
            "alice", "Alice", "inbound", "also at ts", ts, false);
        assertNull(store.findMessage("alice", ts));
        assertEquals(409, assertThrows(SignalClientEngine.BridgeException.class,
            () -> engine.deleteMessage("alice", ts, false)).statusCode);

        byte[] forged = SignalProtoWire.encodeDataContent("unverified", ts + 5, List.of());
        var plaintext = new SignalProtoWire.Envelope(SignalProtoWire.ENVELOPE_TYPE_PLAINTEXT_CONTENT,
            "alice", null, 1, ts + 5, SignalProtoWire.padMessage(forged), "guid-3", ts + 5, "owner-aci");
        assertTrue(engine.handleIncomingEnvelope(SignalProtoWire.encodeEnvelope(plaintext), ts + 5));
        assertNull(store.findMessage("alice", ts + 5));
    }

    @Test
    public void refusesToConfirmDisconnectWhenTheEncryptedFileCouldNotBeDeleted() throws Exception {
        Path blocked = tempDir.resolve("blocked.enc");
        var blockedStore = new SignalEncryptedStore(blocked, SignalEncryptedStore.aesGcmCipher(new byte[32]));
        Files.createDirectories(blocked);
        Files.write(blocked.resolve("unrelated"), "leave alone".getBytes(StandardCharsets.UTF_8));
        bridge = new AlphaSignalBridge(new FakeSignalBackend(blockedStore));
        var session = bridge.startSession();
        String request = buildHttp("POST", "/disconnect", "127.0.0.1:" + session.port(),
            "Bearer " + session.bearerToken(), null, "{\"wipe\":true}");
        assertEquals(500, sendRaw(session.port(), request).status);
        Files.delete(blocked.resolve("unrelated"));
        assertEquals(200, sendRaw(session.port(), request).status);
    }

    @Test
    public void phoneSyncChecksBothTheCapturedListenerAndTheCurrentLaunch() {
        var current = new AtomicBoolean(true);
        BooleanSupplier launch = current::get;
        var env = new LinkedHashMap<String, String>();
        assertTrue(AlphaSignalBridge.injectEnvironment(env, launch, () -> fakeBackend));
        var calls = new AtomicInteger();
        fakeBackend.sync = active -> {
            calls.incrementAndGet();
            return SignalDeviceSync.Result.REQUESTED;
        };
        var request = AlphaSignalBridge.prepareSync(launch);
        assertEquals(SignalDeviceSync.Result.REQUESTED, request.dispatch(() -> true));
        assertEquals(SignalDeviceSync.Result.STALE, request.dispatch(() -> false));
        assertEquals(SignalDeviceSync.Result.STALE, AlphaSignalBridge.prepareSync(current::get).dispatch(() -> true));
        assertEquals(1, calls.get());
        fakeBackend.sync = active -> {
            current.set(false);
            assertFalse(active.getAsBoolean());
            return SignalDeviceSync.Result.REQUESTED;
        };
        assertEquals(SignalDeviceSync.Result.STALE, AlphaSignalBridge.prepareSync(launch).dispatch(() -> true));
        current.set(true);
        assertTrue(AlphaSignalBridge.injectEnvironment(env, launch, () -> new FakeSignalBackend(store)));
        assertEquals(SignalDeviceSync.Result.STALE, request.dispatch(() -> true));
        assertEquals(1, calls.get());
    }

    @Test
    public void linkedDeviceSyncRequiresEveryRequestAcceptedAndEnforcesMonotonicCooldown() {
        var gate = new SignalDeviceSync();
        SignalDeviceSync.Sender unexpected = (type, ts) -> { throw new AssertionError("unexpected dispatch"); };
        assertEquals(SignalDeviceSync.Result.NOT_LINKED, gate.request(null, true, 0, () -> true, unexpected));
        var primary = new SignalEncryptedStore.AccountState(
            "self", null, null, 1, "phone", "fake", null, 1, 2, "ZmFrZQ==", null, 0);
        assertEquals(SignalDeviceSync.Result.PRIMARY, gate.request(primary, true, 0, () -> true, unexpected));
        fakeBackend.completeFakeLink("self", "+15550100");
        var linked = store.account();
        assertEquals(SignalDeviceSync.Result.OFFLINE, gate.request(linked, false, 0, () -> true, unexpected));
        assertEquals(SignalDeviceSync.Result.STALE, gate.request(linked, true, 0, () -> false, unexpected));
        long interval = SignalDeviceSync.COOLDOWN_NS;
        var interrupted = new SignalDeviceSync();
        var live = new AtomicBoolean(true);
        assertEquals(SignalDeviceSync.Result.STALE, interrupted.request(linked, true, 0, live::get, (type, stamp) -> {
            live.set(false);
            return true;
        }));
        assertFalse(interrupted.requested());
        assertEquals(interval - 1, interrupted.remainingCooldown(1));
        assertEquals(0L, interrupted.remainingCooldown(interval));
        assertEquals(SignalDeviceSync.Result.REQUESTED, interrupted.request(linked, true, interval, () -> true, (type, stamp) -> true));
        assertTrue(interrupted.requested());
        var sent = new java.util.ArrayList<Integer>();
        var stamps = new java.util.HashSet<Long>();
        assertEquals(SignalDeviceSync.Result.REQUESTED, gate.request(linked, true, 0, () -> true, (type, ts) -> {
            assertEquals(SignalDeviceSync.Result.BUSY, gate.request(linked, true, interval, () -> true, unexpected));
            sent.add(type);
            return stamps.add(ts);
        }));
        assertEquals(List.of(SignalProtoWire.SYNC_REQUEST_CONTACTS,
            SignalProtoWire.SYNC_REQUEST_CONFIGURATION, SignalProtoWire.SYNC_REQUEST_BLOCKED), sent);
        assertEquals(SignalDeviceSync.Result.BUSY, gate.request(linked, true, interval - 1, () -> true, unexpected));
        assertEquals(SignalDeviceSync.Result.UNCONFIRMED, gate.request(linked, true, interval, () -> true,
            (type, ts) -> type != SignalProtoWire.SYNC_REQUEST_CONTACTS));
        assertEquals(SignalDeviceSync.Result.UNCONFIRMED, gate.request(linked, true, 2 * interval, () -> true,
            (type, ts) -> { throw new IOException("transport failed"); }));
        var active = new AtomicBoolean(true);
        assertEquals(SignalDeviceSync.Result.STALE, gate.request(linked, true, 3 * interval, active::get, (type, ts) -> {
            assertTrue(active.getAndSet(false));
            return true;
        }));
        assertEquals(SignalDeviceSync.Result.STALE, gate.request(linked, true, 4 * interval, () -> store.matchesLinkedDevice(linked),
            (type, ts) -> {
                if (type == SignalProtoWire.SYNC_REQUEST_BLOCKED) store.wipe();
                return true;
            }));
    }

    @Test
    public void signOutRequiresANewSuccessfulWipeOnTheSameLiveBridge() throws Exception {
        var current = new AtomicBoolean(true);
        var env = new LinkedHashMap<String, String>();
        var absent = AlphaSignalBridge.observeWipe();
        assertTrue(AlphaSignalBridge.injectEnvironment(env, current::get, () -> fakeBackend));
        int port = java.net.URI.create(env.get(AlphaSignalBridge.ENV_BRIDGE_URL)).getPort();
        String host = "127.0.0.1:" + port;
        String auth = "Bearer " + env.get(AlphaSignalBridge.ENV_BRIDGE_TOKEN);
        String wipe = buildHttp("POST", "/disconnect", host, auth, null, "{\"wipe\":true}");
        var observed = AlphaSignalBridge.observeWipe();
        assertFalse(observed.getAsBoolean());
        assertEquals(200, sendRaw(port, buildHttp("POST", "/disconnect", host, auth, null, "{\"wipe\":false}")).status);
        assertFalse(observed.getAsBoolean());
        Path blocked = Files.createDirectories(tempDir.resolve("store.enc"));
        Files.write(blocked.resolve("still-here"), new byte[] { 1 });
        assertEquals(500, sendRaw(port, wipe).status);
        assertFalse(observed.getAsBoolean());
        Files.delete(blocked.resolve("still-here"));
        assertEquals(200, sendRaw(port, wipe).status);
        assertTrue(observed.getAsBoolean());
        assertFalse(absent.getAsBoolean());
        assertFalse(AlphaSignalBridge.observeWipe().getAsBoolean());

        assertEquals(200, sendRaw(port, buildHttp("POST", "/link/start", host, auth, null, "{}")).status);
        assertFalse(observed.getAsBoolean());
        var next = AlphaSignalBridge.observeWipe();
        assertEquals(200, sendRaw(port, wipe).status);
        assertTrue(next.getAsBoolean());
        current.set(false);
        assertFalse(next.getAsBoolean());
        assertTrue(AlphaSignalBridge.injectEnvironment(env, () -> true, () -> new FakeSignalBackend(store)));
        assertFalse(next.getAsBoolean());
    }

    @Test
    public void rejectsRetiredOwnersBeforeDispatchAndWithholdsAnInFlightReply() throws Exception {
        var current = new AtomicBoolean(true);
        var env = new LinkedHashMap<String, String>();
        assertTrue(AlphaSignalBridge.injectEnvironment(env, current::get, () -> fakeBackend));
        current.set(false);
        AlphaSignalBridge.retireIfStale();
        assertTrue(fakeBackend.closed);
        assertFalse(AlphaSignalBridge.injectEnvironment(env, current::get, () -> fakeBackend));
        assertTrue(env.isEmpty());

        var replacement = new FakeSignalBackend(store);
        var checks = new AtomicInteger();
        bridge = new AlphaSignalBridge(replacement, () -> checks.incrementAndGet() == 1);
        var session = bridge.startSession();
        String request = buildHttp("GET", "/status", "127.0.0.1:" + session.port(),
            "Bearer " + session.bearerToken(), null, null);
        var response = sendRaw(session.port(), request);
        assertEquals(409, response.status);
        JSONObject conflict = new JSONObject(response.body);
        assertEquals("SESSION_RETIRED", conflict.getString("code"));
        assertFalse(conflict.has("connected"));
        assertFalse(conflict.has("aci"));
        assertEquals(2, checks.get());
        assertEquals(409, sendRaw(session.port(), request).status);
        assertEquals(3, checks.get());

        String host = "127.0.0.1:" + session.port();
        String events = "/events?after=0&limit=50";
        var retired = sendRaw(session.port(), buildHttp("GET", events, host, "Bearer " + session.bearerToken(), null, null));
        assertEquals(409, retired.status);
        JSONObject denied = new JSONObject(retired.body);
        assertEquals("SESSION_RETIRED", denied.getString("code"));
        assertFalse(denied.has("events"));
        assertEquals(4, checks.get());

        var unauthenticated = sendRaw(session.port(), buildHttp("GET", events, host, null, null, null));
        assertEquals(401, unauthenticated.status);
        assertEquals("UNAUTHORIZED", new JSONObject(unauthenticated.body).getString("code"));
        assertEquals(4, checks.get());
    }

    @Test
    public void anAcceptedPeerRetiresDuringHeadersEvenIfThePortIsReused() throws Exception {
        var first = bridge.startSession();
        String request = buildHttp("GET", "/events?after=0&limit=50", "127.0.0.1:" + first.port(),
            "Bearer " + first.bearerToken(), null, null);
        var in = new ByteArrayInputStream(request.getBytes(StandardCharsets.US_ASCII)) {
            @Override public synchronized int read() {
                if (available() == 1) bridge.stop();
                return super.read();
            }
        };
        var out = new ByteArrayOutputStream();
        bridge.serveRequest(in, out, first);
        assertFalse(bridge.isRunning());
        String reply = out.toString(StandardCharsets.UTF_8.name());
        assertTrue(reply.startsWith("HTTP/1.1 409 "));
        assertTrue(reply.contains("SESSION_RETIRED"));
        assertFalse(reply.contains("WWW-Authenticate"));
        assertFalse(reply.contains("\"events\""));

        bridge = new AlphaSignalBridge(new FakeSignalBackend(store));
        var fresh = bridge.startSession();
        var stale = new AlphaSignalBridge.Session(fresh.port(), fresh.baseUrl(), first.bearerToken());
        String host = "127.0.0.1:" + fresh.port();
        String oldRequest = buildHttp("GET", "/status", host, "Bearer " + first.bearerToken(), null, null);
        out.reset();
        bridge.serveRequest(new ByteArrayInputStream(oldRequest.getBytes(StandardCharsets.US_ASCII)), out, stale);
        assertTrue(out.toString(StandardCharsets.UTF_8.name()).startsWith("HTTP/1.1 409 "));
        assertEquals(401, sendRaw(fresh.port(), oldRequest).status);
        assertEquals(200, sendRaw(fresh.port(), buildHttp("GET", "/status", host,
            "Bearer " + fresh.bearerToken(), null, null)).status);
    }

    @Test
    public void protoWireBuildsOfficialQrUriPadsAndRoundTripsProvisionAndChatEnvelopes() throws Exception {
        byte[] pubKey = new byte[33];
        pubKey[0] = 0x05;
        for (int i = 1; i < 33; i++) {
            pubKey[i] = (byte) (i * 3);
        }
        String uri = SignalProtoWire.buildProvisioningUri("uuid-1234+test", pubKey);
        assertTrue(uri.startsWith("sgnl://linkdevice?uuid=uuid-1234%2Btest&pub_key="));
        String expectedPubEnc = URLEncoder.encode(Base64.getEncoder().encodeToString(pubKey), StandardCharsets.UTF_8);
        assertTrue(uri.endsWith("pub_key=" + expectedPubEnc));

        try {
            SignalProtoWire.buildProvisioningUri("uuid-1", new byte[12]);
            fail("Expected IllegalArgumentException for short key");
        } catch (IllegalArgumentException expected) {
        }

        byte[] original = "Hello Signal E2EE".getBytes(StandardCharsets.UTF_8);
        byte[] padded = SignalProtoWire.padMessage(original);
        assertEquals(159, padded.length);
        assertArrayEquals(original, SignalProtoWire.unpadMessage(padded));

        int[] boundaryLengths = new int[] { 0, 158, 159, 160, 319 };
        int[] expectedSizes = new int[] { 159, 159, 319, 319, 479 };
        for (int idx = 0; idx < boundaryLengths.length; idx++) {
            byte[] payload = new byte[boundaryLengths[idx]];
            Arrays.fill(payload, (byte) 0x41);
            byte[] bucketed = SignalProtoWire.padMessage(payload);
            assertEquals(expectedSizes[idx], bucketed.length);
            assertEquals((byte) 0x80, bucketed[payload.length]);
            assertArrayEquals(payload, SignalProtoWire.unpadMessage(bucketed));
        }

        SignalProtoWire.ProvisionMessage provMsg = new SignalProtoWire.ProvisionMessage(
            pubKey,
            new byte[] { 9, 8, 7, 6 },
            null,
            null,
            "11111111-2222-3333-4444-555555555555",
            "66666666-7777-8888-9999-aaaaaaaaaaaa",
            "+14155550101",
            "prov-code-99",
            "Signal-Android",
            new byte[] { 4, 4, 4, 4 },
            true,
            1
        );
        byte[] provPlain = SignalProtoWire.encodeProvisionMessage(provMsg);
        byte[] derived64 = new byte[64];
        for (int i = 0; i < 64; i++) {
            derived64[i] = (byte) (i + 1);
        }
        byte[] iv = new byte[16];
        Arrays.fill(iv, (byte) 0x22);
        Cipher aes = Cipher.getInstance("AES/CBC/PKCS5Padding");
        aes.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(Arrays.copyOfRange(derived64, 0, 32), "AES"), new IvParameterSpec(iv));
        byte[] cipherBytes = aes.doFinal(provPlain);
        ByteArrayOutputStream frame = new ByteArrayOutputStream();
        frame.write(0x01);
        frame.write(iv);
        frame.write(cipherBytes);
        Mac hmac = Mac.getInstance("HmacSHA256");
        hmac.init(new SecretKeySpec(Arrays.copyOfRange(derived64, 32, 64), "HmacSHA256"));
        byte[] mac = hmac.doFinal(frame.toByteArray());
        frame.write(mac);
        byte[] envBytes = SignalProtoWire.encodeProvisionEnvelope(pubKey, frame.toByteArray());

        SignalProtoWire.ProvisionEnvelope decodedEnv = SignalProtoWire.decodeProvisionEnvelope(envBytes);
        assertArrayEquals(pubKey, decodedEnv.publicKey());
        byte[] decryptedPlain = SignalProtoWire.decryptProvisionBodyWithDerivedKey(decodedEnv.body(), derived64);
        SignalProtoWire.ProvisionMessage decodedProv = SignalProtoWire.decodeProvisionMessage(decryptedPlain);
        assertEquals("11111111-2222-3333-4444-555555555555", decodedProv.aci());
        assertEquals("+14155550101", decodedProv.number());
        assertEquals("prov-code-99", decodedProv.provisioningCode());
        assertTrue(decodedProv.readReceipts());

        byte[] tampered = Arrays.copyOf(decodedEnv.body(), decodedEnv.body().length);
        tampered[tampered.length - 1] ^= 0x01;
        try {
            SignalProtoWire.decryptProvisionBodyWithDerivedKey(tampered, derived64);
            fail("Expected GeneralSecurityException on tampered MAC");
        } catch (GeneralSecurityException expected) {
        }

        byte[] textContent = SignalProtoWire.encodeTextDataContent("Meet at 5pm", 1_733_600_123_000L);
        assertEquals((byte) 0x0a, textContent[0]);
        assertEquals((byte) 0x0a, textContent[2]);
        assertEquals((byte) 0x38, textContent[4 + "Meet at 5pm".length()]);
        SignalProtoWire.DecodedContent parsedText = SignalProtoWire.decodeContent(textContent);
        assertNotNull(parsedText.dataMessage());
        assertEquals("Meet at 5pm", parsedText.dataMessage().body());
        assertEquals(1_733_600_123_000L, parsedText.dataMessage().timestamp());

        byte[] syncContent = SignalProtoWire.encodeSyncSentContent(
            "peer-aci-1",
            "+14155550122",
            "On my way",
            1_733_600_124_000L
        );
        SignalProtoWire.DecodedContent parsedSync = SignalProtoWire.decodeContent(syncContent);
        assertNotNull(parsedSync.syncSentMessage());
        assertEquals("peer-aci-1", parsedSync.syncSentMessage().destinationServiceId());
        assertEquals("+14155550122", parsedSync.syncSentMessage().destinationE164());
        assertEquals("On my way", parsedSync.syncSentMessage().message().body());

        SignalProtoWire.Envelope wireEnv = new SignalProtoWire.Envelope(
            SignalProtoWire.ENVELOPE_TYPE_CIPHERTEXT,
            "sender-aci-1",
            "+14155550133",
            1,
            1_733_600_125_000L,
            textContent,
            "guid-1",
            1_733_600_125_500L,
            "dest-aci-1"
        );
        SignalProtoWire.Envelope roundTripped = SignalProtoWire.decodeEnvelope(SignalProtoWire.encodeEnvelope(wireEnv));
        assertEquals(SignalProtoWire.ENVELOPE_TYPE_CIPHERTEXT, roundTripped.type());
        assertEquals("sender-aci-1", roundTripped.sourceServiceId());
        assertEquals("+14155550133", roundTripped.sourceE164());
        assertEquals("guid-1", roundTripped.serverGuid());
        assertArrayEquals(textContent, roundTripped.content());
    }

    @Test
    public void loopbackEndpointsServeFullSignalLifecycleAndInjectEnvironment() throws Exception {
        AlphaSignalBridge.Session session = bridge.startSession();
        String host = "127.0.0.1:" + session.port();
        String auth = "Bearer " + session.bearerToken();

        RawReply initialStatus = sendRaw(session.port(), buildHttp("GET", "/status", host, auth, null, null));
        assertEquals(200, initialStatus.status);
        JSONObject statusJson = new JSONObject(initialStatus.body);
        assertEquals("disconnected", statusJson.getString("state"));
        assertFalse(statusJson.getBoolean("connected"));

        RawReply sendUnlinked = sendRaw(
            session.port(),
            buildHttp("POST", "/send", host, auth, null, new JSONObject().put("chatId", "alice-aci").put("text", "Hi").toString())
        );
        assertEquals(409, sendUnlinked.status);
        assertEquals("NOT_LINKED", new JSONObject(sendUnlinked.body).getString("code"));

        RawReply linkReply = sendRaw(
            session.port(),
            buildHttp("POST", "/link/start", host, auth, null, new JSONObject().put("deviceName", "Alpha Pixel 10a").toString())
        );
        assertEquals(200, linkReply.status);
        JSONObject linkJson = new JSONObject(linkReply.body);
        assertEquals("linking", linkJson.getString("state"));
        assertTrue(linkJson.getString("provisioningUri").startsWith("sgnl://linkdevice?uuid="));
        assertEquals("Alpha Pixel 10a", linkJson.getString("deviceName"));

        fakeBackend.completeFakeLink("self-aci-1", "+14155550111");
        store.recordMessage(
            "group:team/alpha",
            "group",
            "Alpha Core",
            null,
            null,
            "m-1",
            "alice-aci",
            "Alice",
            "inbound",
            "Deploy Signal bridge tonight",
            1_733_600_010_000L,
            false
        );
        store.recordMessage(
            "group:team/alpha",
            "group",
            "Alpha Core",
            null,
            null,
            "m-2",
            "bob-aci",
            "Bob",
            "inbound",
            "Checking E2EE store tests",
            1_733_600_020_000L,
            false
        );

        RawReply chatsReply = sendRaw(session.port(), buildHttp("GET", "/chats?limit=10", host, auth, null, null));
        assertEquals(200, chatsReply.status);
        JSONArray chats = new JSONObject(chatsReply.body).getJSONArray("chats");
        assertEquals(1, chats.length());
        assertEquals("group:team/alpha", chats.getJSONObject(0).getString("id"));
        assertEquals(2, chats.getJSONObject(0).getInt("unreadCount"));

        String encodedChatId = URLEncoder.encode("group:team/alpha", StandardCharsets.UTF_8);
        RawReply historyReply = sendRaw(
            session.port(),
            buildHttp("GET", "/chats/" + encodedChatId + "/messages?limit=1&before=1733600015000", host, auth, null, null)
        );
        assertEquals(200, historyReply.status);
        JSONObject historyJson = new JSONObject(historyReply.body);
        assertEquals("group:team/alpha", historyJson.getString("chatId"));
        assertEquals(1, historyJson.getJSONArray("messages").length());
        assertEquals("Deploy Signal bridge tonight", historyJson.getJSONArray("messages").getJSONObject(0).getString("text"));

        store.recordMessage(
            "+14155550199",
            "direct",
            "+14155550199",
            "+14155550199",
            null,
            "m-plus",
            "+14155550199",
            "+14155550199",
            "inbound",
            "Literal plus path preserved",
            1_733_600_030_000L,
            false
        );
        RawReply plusHistory = sendRaw(
            session.port(),
            buildHttp("GET", "/chats/+14155550199/messages?limit=10", host, auth, null, null)
        );
        assertEquals(200, plusHistory.status);
        JSONObject plusJson = new JSONObject(plusHistory.body);
        assertEquals("+14155550199", plusJson.getString("chatId"));
        assertEquals(1, plusJson.getJSONArray("messages").length());
        assertEquals("Literal plus path preserved", plusJson.getJSONArray("messages").getJSONObject(0).getString("text"));
        assertEquals("+14155550199", AlphaSignalBridge.decodePathSegment("+14155550199"));
        assertEquals("group:a+b/c", AlphaSignalBridge.decodePathSegment("group%3Aa+b%2Fc"));

        RawReply searchReply = sendRaw(session.port(), buildHttp("GET", "/search?q=Signal&limit=10", host, auth, null, null));
        assertEquals(200, searchReply.status);
        JSONArray results = new JSONObject(searchReply.body).getJSONArray("results");
        assertEquals(1, results.length());
        assertEquals("m-1", results.getJSONObject(0).getString("messageId"));

        RawReply badSend = sendRaw(
            session.port(),
            buildHttp("POST", "/send", host, auth, null, new JSONObject().put("chatId", "alice-aci").put("text", "   ").toString())
        );
        assertEquals(400, badSend.status);
        assertEquals("INVALID_ARGUMENT", new JSONObject(badSend.body).getString("code"));

        RawReply sendOk = sendRaw(
            session.port(),
            buildHttp("POST", "/send", host, auth, null, new JSONObject().put("chatId", "alice-aci").put("text", "Shipped").toString())
        );
        assertEquals(200, sendOk.status);
        JSONObject sendJson = new JSONObject(sendOk.body);
        assertTrue(sendJson.getBoolean("sent"));
        assertEquals("outbound", sendJson.getJSONObject("message").getString("direction"));
        assertEquals("Shipped", sendJson.getJSONObject("message").getString("text"));

        RawReply discReply = sendRaw(
            session.port(),
            buildHttp("POST", "/disconnect", host, auth, null, new JSONObject().put("wipe", true).toString())
        );
        assertEquals(200, discReply.status);
        JSONObject discJson = new JSONObject(discReply.body);
        assertEquals("disconnected", discJson.getString("state"));
        assertTrue(discJson.getBoolean("wiped"));
        assertEquals(0, store.chatCount());

        Map<String, String> env = new LinkedHashMap<>();
        assertTrue(AlphaSignalBridge.injectEnvironment(env, () -> true, () -> new FakeSignalBackend(store)));
        String firstUrl = env.get(AlphaSignalBridge.ENV_BRIDGE_URL);
        String firstToken = env.get(AlphaSignalBridge.ENV_BRIDGE_TOKEN);
        assertTrue(firstUrl.startsWith("http://127.0.0.1:"));
        assertEquals(64, firstToken.length());

        Map<String, String> restartedEnv = new LinkedHashMap<>();
        assertTrue(AlphaSignalBridge.injectEnvironment(restartedEnv, () -> true, () -> new FakeSignalBackend(store)));
        String restartedUrl = restartedEnv.get(AlphaSignalBridge.ENV_BRIDGE_URL);
        String restartedToken = restartedEnv.get(AlphaSignalBridge.ENV_BRIDGE_TOKEN);
        assertTrue(restartedUrl.startsWith("http://127.0.0.1:"));
        assertEquals(64, restartedToken.length());
        assertFalse(firstToken.equals(restartedToken));
        int restartedPort = Integer.parseInt(restartedUrl.substring("http://127.0.0.1:".length()));
        RawReply restartedStatus = sendRaw(
            restartedPort,
            buildHttp("GET", "/status", "127.0.0.1:" + restartedPort, "Bearer " + restartedToken, null, null)
        );
        assertEquals(200, restartedStatus.status);
        assertTrue(new JSONObject(restartedStatus.body).getBoolean("ok"));
    }

    @Test
    public void storeEnforcesFailClosedLockIdentityTrustModelAndGroupTitlePreservation() throws Exception {
        byte[] key32 = new byte[32];
        Arrays.fill(key32, (byte) 0x33);
        Path storePath = tempDir.resolve("trust-and-lock.enc");
        SignalEncryptedStore s = new SignalEncryptedStore(storePath, SignalEncryptedStore.aesGcmCipher(key32));

        // PreKey IDs persist monotonically across restarts.
        int pk1 = s.allocatePreKeyId();
        int pk2 = s.allocatePreKeyId();
        assertEquals(1, pk1);
        assertEquals(2, pk2);

        // Group title is never overwritten by sender E.164 on inbound messages.
        s.upsertGroup("group:abc", "Engineering", List.of("alice-aci", "bob-aci"), List.of("alice-aci"), 0, false, "Core");
        s.recordMessage("group:abc", "group", null, null, null, "gm-1", "bob-aci", "+14155550199", "inbound", "Hello team", 1000L, false);
        assertEquals("Engineering", s.findChat("group:abc").title());
        assertEquals(1, s.findChat("group:abc").unreadCount());
        assertEquals(0, s.markChatRead("group:abc", 0L));
        assertEquals(0, s.markChatRead("group:abc", -1L));
        assertEquals(1, s.findChat("group:abc").unreadCount());
        assertEquals(1, s.markChatRead("group:abc", 1000L));
        assertEquals(0, s.findChat("group:abc").unreadCount());

        // Reloading preserves nextPreKeyId and group title.
        SignalEncryptedStore reloaded = new SignalEncryptedStore(storePath, SignalEncryptedStore.aesGcmCipher(key32));
        assertEquals(3, reloaded.allocatePreKeyId());
        assertEquals("Engineering", reloaded.findChat("group:abc").title());

        // Wrong key triggers STORE_LOCKED and refuses to overwrite store.enc.
        byte[] wrongKey = new byte[32];
        Arrays.fill(wrongKey, (byte) 0x77);
        SignalEncryptedStore locked = new SignalEncryptedStore(storePath, SignalEncryptedStore.aesGcmCipher(wrongKey));
        assertTrue(locked.isStoreLocked());
        try {
            locked.allocatePreKeyId();
            fail("Expected IllegalStateException when store is locked");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("STORE_LOCKED"));
        }

        // Original store is still intact with the right key!
        SignalEncryptedStore intact = new SignalEncryptedStore(storePath, SignalEncryptedStore.aesGcmCipher(key32));
        assertFalse(intact.isStoreLocked());
        assertEquals("Engineering", intact.findChat("group:abc").title());
    }

    @Test
    public void expandedBridgeRoutesSupportEventsPatchDeleteGroupsProfileAndPrivacy() throws Exception {
        AlphaSignalBridge.Session session = bridge.startSession();
        String host = "127.0.0.1:" + session.port();
        String auth = "Bearer " + session.bearerToken();
        fakeBackend.completeFakeLink("self-aci-1", "+14155550111");

        RawReply eventsReply = sendRaw(session.port(), buildHttp("GET", "/events?after=0&limit=50", host, auth, null, null));
        assertEquals(200, eventsReply.status);
        assertTrue(new JSONObject(eventsReply.body).getBoolean("ok"));

        RawReply profileReply = sendRaw(
            session.port(),
            buildHttp("PATCH", "/profile", host, auth, null, new JSONObject().put("displayName", "Shaw").toString())
        );
        assertEquals(200, profileReply.status);
        assertEquals("Shaw", new JSONObject(profileReply.body).getJSONObject("profile").getString("displayName"));

        RawReply privacyReply = sendRaw(
            session.port(),
            buildHttp("PATCH", "/privacy", host, auth, null, new JSONObject().put("readReceipts", false).toString())
        );
        assertEquals(200, privacyReply.status);
        assertFalse(new JSONObject(privacyReply.body).getJSONObject("privacy").getBoolean("readReceipts"));

        RawReply groupCreated = sendRaw(
            session.port(),
            buildHttp("POST", "/groups", host, auth, null, new JSONObject().put("title", "Launch").put("members", new JSONArray().put("alice-aci")).toString())
        );
        assertEquals(200, groupCreated.status);
        String groupId = new JSONObject(groupCreated.body).getJSONObject("chat").getString("id");
        String encGroupId = URLEncoder.encode(groupId, StandardCharsets.UTF_8);

        RawReply pinReply = sendRaw(
            session.port(),
            buildHttp("POST", "/chats/" + encGroupId + "/pin", host, auth, null, new JSONObject().put("pinned", true).toString())
        );
        assertEquals(200, pinReply.status);
        assertTrue(new JSONObject(pinReply.body).getJSONObject("chat").getBoolean("pinned"));

        RawReply groupPatched = sendRaw(
            session.port(),
            buildHttp("PATCH", "/groups/" + encGroupId, host, auth, null, new JSONObject().put("title", "Launch Crew").toString())
        );
        assertEquals(200, groupPatched.status);
        assertEquals("Launch Crew", new JSONObject(groupPatched.body).getJSONObject("chat").getString("title"));

        RawReply addMemberReply = sendRaw(
            session.port(),
            buildHttp("POST", "/groups/" + encGroupId + "/members", host, auth, null, new JSONObject().put("members", new JSONArray().put("bob-aci")).toString())
        );
        assertEquals(200, addMemberReply.status);
        assertTrue(new JSONObject(addMemberReply.body).getBoolean("ok"));

        RawReply removeMemberReply = sendRaw(
            session.port(),
            buildHttp("DELETE", "/groups/" + encGroupId + "/members/" + URLEncoder.encode("bob-aci", StandardCharsets.UTF_8), host, auth, null, null)
        );
        assertEquals(200, removeMemberReply.status);
        assertTrue(new JSONObject(removeMemberReply.body).getBoolean("ok"));

        RawReply leaveUnsupported = sendRaw(
            session.port(),
            buildHttp("POST", "/groups/" + encGroupId + "/leave", host, auth, null, "{}")
        );
        assertEquals(404, leaveUnsupported.status);

        RawReply inviteUnsupported = sendRaw(
            session.port(),
            buildHttp("POST", "/groups/" + encGroupId + "/invite-link", host, auth, null, new JSONObject().put("enabled", true).toString())
        );
        assertEquals(404, inviteUnsupported.status);

        RawReply joinUnsupported = sendRaw(
            session.port(),
            buildHttp("POST", "/groups/join", host, auth, null, new JSONObject().put("inviteLink", "https://signal.group/#abc").toString())
        );
        assertEquals(404, joinUnsupported.status);

        RawReply delReply = sendRaw(
            session.port(),
            buildHttp("DELETE", "/chats/" + encGroupId, host, auth, null, null)
        );
        assertEquals(200, delReply.status);
        assertTrue(new JSONObject(delReply.body).getBoolean("deleted"));
    }

    @Test
    public void bridgeSyncEndpointSupportsOnDemandSyncAndRateLimiting() throws Exception {
        AlphaSignalBridge.Session session = bridge.startSession();
        String host = "127.0.0.1:" + session.port();
        String auth = "Bearer " + session.bearerToken();

        RawReply wrongMethod = sendRaw(session.port(), buildHttp("GET", "/api/signal/account/sync", host, auth, null, null));
        assertEquals(405, wrongMethod.status);

        RawReply unlinked = sendRaw(session.port(), buildHttp("POST", "/api/signal/account/sync", host, auth, null, "{}"));
        assertEquals(409, unlinked.status);
        assertEquals("NOT_LINKED", new JSONObject(unlinked.body).getString("code"));

        fakeBackend.completeFakeLink("self-aci-sync", "+14155550199");

        RawReply firstSync = sendRaw(session.port(), buildHttp("POST", "/api/signal/account/sync", host, auth, null, "{}"));
        assertEquals(200, firstSync.status);
        JSONObject firstJson = new JSONObject(firstSync.body);
        assertTrue(firstJson.getBoolean("ok"));
        assertTrue(firstJson.getBoolean("requested"));

        RawReply rateLimited = sendRaw(session.port(), buildHttp("POST", "/api/alpha/signal/sync", host, auth, null, "{}"));
        assertEquals(429, rateLimited.status);
        assertEquals("RATE_LIMITED", new JSONObject(rateLimited.body).getString("code"));

        RawReply aliasRateLimited = sendRaw(session.port(), buildHttp("POST", "/sync", host, auth, null, "{}"));
        assertEquals(429, aliasRateLimited.status);
        assertEquals("RATE_LIMITED", new JSONObject(aliasRateLimited.body).getString("code"));

        AlphaSignalBridge.DirectReply directLimited = bridge.requestSyncDirect();
        assertEquals(429, directLimited.status());
        assertEquals("RATE_LIMITED", new JSONObject(new String(directLimited.body(), StandardCharsets.UTF_8)).getString("code"));
    }

    private record RawReply(int status, String body) {}

    private static String buildHttp(
        String method,
        String path,
        String host,
        String auth,
        String origin,
        String jsonBody
    ) {
        StringBuilder sb = new StringBuilder();
        sb.append(method).append(' ').append(path).append(" HTTP/1.1\r\n");
        if (host != null) sb.append("Host: ").append(host).append("\r\n");
        if (auth != null) sb.append("Authorization: ").append(auth).append("\r\n");
        if (origin != null) sb.append("Origin: ").append(origin).append("\r\n");
        if (jsonBody != null) {
            byte[] bytes = jsonBody.getBytes(StandardCharsets.UTF_8);
            sb.append("Content-Type: application/json\r\n");
            sb.append("Content-Length: ").append(bytes.length).append("\r\n");
        }
        sb.append("\r\n");
        if (jsonBody != null) sb.append(jsonBody);
        return sb.toString();
    }

    private static RawReply sendRaw(int port, String rawRequest) throws IOException {
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(5_000);
            OutputStream out = socket.getOutputStream();
            out.write(rawRequest.getBytes(StandardCharsets.UTF_8));
            out.flush();
            InputStream in = socket.getInputStream();
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] chunk = new byte[4_096];
            int n;
            while ((n = in.read(chunk)) != -1) {
                buf.write(chunk, 0, n);
            }
            String full = buf.toString(StandardCharsets.UTF_8);
            int split = full.indexOf("\r\n\r\n");
            String head = split >= 0 ? full.substring(0, split) : full;
            String body = split >= 0 ? full.substring(split + 4) : "";
            String firstLine = head.split("\r\n")[0];
            int status = Integer.parseInt(firstLine.split(" ")[1]);
            return new RawReply(status, body);
        }
    }

    private static final class FakeSignalBackend implements SignalClientEngine.SignalBackend {
        private final SignalEncryptedStore store;
        private String state = "disconnected";
        private String provisioningUri;
        private String deviceName;
        private boolean closed;
        private boolean syncRequested;

        FakeSignalBackend(SignalEncryptedStore store) {
            this.store = store;
        }

        void completeFakeLink(String aci, String number) {
            store.saveAccount(new SignalEncryptedStore.AccountState(
                aci,
                null,
                number,
                2,
                deviceName == null ? "Alpha Phone" : deviceName,
                "linked-pass",
                null,
                1001,
                1002,
                "ZmFrZS1pZGVudGl0eQ==",
                null,
                1_733_600_000_000L
            ));
            state = "connected";
            provisioningUri = null;
        }

        @Override public JSONObject status() throws JSONException {
            SignalEncryptedStore.AccountState acct = store.account();
            boolean linked = acct != null && acct.isLinked();
            return new JSONObject()
                .put("ok", true)
                .put("state", state)
                .put("connected", linked && "connected".equals(state))
                .put("linking", "linking".equals(state))
                .put("aci", linked ? acct.aci() : JSONObject.NULL)
                .put("pni", JSONObject.NULL)
                .put("number", linked ? acct.number() : JSONObject.NULL)
                .put("deviceId", linked ? acct.deviceId() : JSONObject.NULL)
                .put("deviceName", deviceName == null ? JSONObject.NULL : deviceName)
                .put("provisioningUri", provisioningUri == null ? JSONObject.NULL : provisioningUri)
                .put("chatCount", store.chatCount())
                .put("unreadCount", store.totalUnreadCount())
                .put("websocketConnected", linked)
                .put("lastSyncAt", linked ? acct.lastSyncAt() : JSONObject.NULL)
                .put("error", JSONObject.NULL);
        }

        @Override public JSONObject startLinking(String requestedName, int timeoutMs) throws JSONException {
            byte[] pub = new byte[33];
            pub[0] = 0x05;
            String uuid = "fake-uuid-001";
            deviceName = requestedName == null || requestedName.isBlank() ? "Alpha Phone" : requestedName;
            provisioningUri = SignalProtoWire.buildProvisioningUri(uuid, pub);
            state = "linking";
            return new JSONObject()
                .put("ok", true)
                .put("state", "linking")
                .put("provisioningUuid", uuid)
                .put("provisioningUri", provisioningUri)
                .put("deviceName", deviceName)
                .put("expiresAt", 1_733_600_300_000L);
        }

        @Override public JSONObject listChats(int limit) throws JSONException {
            JSONArray arr = new JSONArray();
            for (SignalEncryptedStore.ChatRecord chat : store.listChats(limit)) {
                arr.put(chat.toJson());
            }
            return new JSONObject().put("ok", true).put("chats", arr);
        }

        @Override public JSONObject listMessages(String chatId, int limit, long beforeMs) throws JSONException {
            JSONArray arr = new JSONArray();
            for (SignalEncryptedStore.MessageRecord msg : store.listMessages(chatId, limit, beforeMs)) {
                arr.put(msg.toJson());
            }
            return new JSONObject().put("ok", true).put("chatId", chatId).put("messages", arr);
        }

        @Override public JSONObject searchMessages(String query, int limit) throws JSONException {
            JSONArray arr = new JSONArray();
            for (JSONObject hit : store.searchMessages(query, limit)) {
                arr.put(hit);
            }
            return new JSONObject().put("ok", true).put("query", query).put("results", arr);
        }

        @Override public JSONObject sendMessage(String chatId, String text)
            throws SignalClientEngine.BridgeException, JSONException {
            SignalEncryptedStore.AccountState acct = store.account();
            if (acct == null || !acct.isLinked()) {
                throw new SignalClientEngine.BridgeException(409, "Conflict", "NOT_LINKED", "Not linked");
            }
            SignalEncryptedStore.MessageRecord saved = store.recordMessage(
                chatId,
                "direct",
                chatId,
                null,
                chatId,
                "out-1",
                acct.aci(),
                "You",
                "outbound",
                text,
                1_733_600_050_000L,
                true
            );
            return new JSONObject().put("ok", true).put("sent", true).put("message", saved.toJson());
        }

        @Override public JSONObject pollEvents(long afterSeq, int limit) throws JSONException {
            return store.pollEvents(afterSeq, limit);
        }

        @Override public JSONObject updateChatFlags(String chatId, Boolean pinned, Boolean muted, Boolean archived, Boolean blocked)
            throws JSONException {
            return new JSONObject().put("ok", true).put("chat", store.updateChatSettings(chatId, pinned, muted, archived, blocked, null).toJson());
        }

        @Override public JSONObject deleteChat(String chatId) throws JSONException {
            return new JSONObject().put("ok", true).put("deleted", store.deleteChat(chatId));
        }

        @Override public JSONObject updateProfile(String displayName, String about, String aboutEmoji, String username) throws JSONException {
            return new JSONObject().put("ok", true).put("profile", store.saveProfile(displayName, about, aboutEmoji, username).toJson());
        }

        @Override public JSONObject updatePrivacy(
            Boolean readReceipts, Boolean typingIndicators, Boolean linkPreviews,
            Boolean sealedSender, Integer defaultDisappearingSeconds, String phoneNumberSharing
        ) throws JSONException {
            return new JSONObject().put("ok", true).put("privacy", store.savePrivacy(
                readReceipts, typingIndicators, linkPreviews, sealedSender, defaultDisappearingSeconds, phoneNumberSharing
            ).toJson());
        }

        @Override public JSONObject createGroup(String title, List<String> members, int disappearingSeconds, boolean adminOnly, String description)
            throws JSONException {
            return new JSONObject().put("ok", true).put("chat", store.upsertGroup(
                "group:test-1", title, members, List.of("self-aci-1"), disappearingSeconds, adminOnly, description
            ).toJson());
        }

        @Override public JSONObject updateGroup(
            String groupId, String title, Boolean adminOnly, List<String> addMembers, List<String> removeMembers,
            String promoteAdmin, String demoteAdmin, String description
        ) throws JSONException {
            return new JSONObject().put("ok", true).put("chat", store.upsertGroup(
                groupId, title, null, null, null, adminOnly, description
            ).toJson());
        }

        private SignalDeviceSync.Request sync;

        @Override public SignalDeviceSync.Request prepareSync() {
            if (sync != null) return sync;
            return active -> {
                if (!active.getAsBoolean()) return SignalDeviceSync.Result.STALE;
                var acct = store.account();
                if (acct == null || !acct.isLinked()) return SignalDeviceSync.Result.NOT_LINKED;
                if (syncRequested) return SignalDeviceSync.Result.BUSY;
                syncRequested = true;
                return SignalDeviceSync.Result.REQUESTED;
            };
        }

        @Override public JSONObject disconnect(boolean wipe) throws JSONException {
            if (wipe) {
                store.wipe();
            }
            state = "disconnected";
            provisioningUri = null;
            return new JSONObject().put("ok", true).put("state", "disconnected").put("wiped", wipe);
        }

        @Override public void close() {
            closed = true;
        }
    }
}
