package ai.alphacompute.alphaphone.signal;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;
import org.junit.Test;

public class SignalServiceProtoFieldsTest {

    @Test
    public void dataMessageUsesOfficialWireTagsForFlagsExpireTimerReactionAndDelete() throws Exception {
        UUID targetAuthor = UUID.fromString("11111111-2222-4333-8444-555555555555");
        int expectedFlags = SignalProtoWire.DATA_FLAG_EXPIRATION_TIMER_UPDATE | SignalProtoWire.DATA_FLAG_PROFILE_KEY_UPDATE;
        int expectedExpire = 86_400;
        SignalProtoWire.Reaction reaction = new SignalProtoWire.Reaction(
            "thumbsup",
            false,
            targetAuthor.toString(),
            1_765_000_010_000L
        );
        SignalProtoWire.Delete delete = new SignalProtoWire.Delete(1_765_000_020_000L);
        SignalProtoWire.DataMessage dm = new SignalProtoWire.DataMessage(
            "Official tags",
            1_765_000_030_000L,
            null,
            List.of(),
            expectedFlags,
            expectedExpire,
            new SignalProtoWire.Quote(1_765_000_005_000L, targetAuthor.toString(), "Earlier"),
            reaction,
            delete,
            0
        );

        byte[] contentBytes = SignalProtoWire.encodeDataContent(dm);
        Map<Integer, Object> contentFields = parseRawFields(contentBytes);
        assertTrue(contentFields.containsKey(1));
        Map<Integer, Object> dmFields = parseRawFields((byte[]) contentFields.get(1));

        assertFalse(dmFields.containsKey(3));
        assertFalse(dmFields.containsKey(14));
        assertEquals(Long.valueOf(expectedFlags), dmFields.get(4));
        assertEquals(Long.valueOf(expectedExpire), dmFields.get(5));
        assertTrue(dmFields.get(16) instanceof byte[]);
        assertTrue(dmFields.get(17) instanceof byte[]);

        SignalProtoWire.DecodedContent decoded = SignalProtoWire.decodeContent(contentBytes);
        assertNotNull(decoded.dataMessage());
        assertEquals(expectedFlags, decoded.dataMessage().flags());
        assertEquals(expectedExpire, decoded.dataMessage().expireTimer());
        assertNotNull(decoded.dataMessage().reaction());
        assertEquals("thumbsup", decoded.dataMessage().reaction().emoji());
        assertEquals(targetAuthor.toString(), decoded.dataMessage().reaction().targetAuthorAci());
        assertEquals(1_765_000_010_000L, decoded.dataMessage().reaction().targetSentTimestamp());
        assertNotNull(decoded.dataMessage().delete());
        assertEquals(1_765_000_020_000L, decoded.dataMessage().delete().targetSentTimestamp());

        ByteArrayOutputStream rawReaction = new ByteArrayOutputStream();
        writeString(rawReaction, 1, "heart");
        writeVarint(rawReaction, 2, 1L);
        writeVarint(rawReaction, 5, 1_765_000_040_000L);
        writeBytes(rawReaction, 6, uuidBytes(targetAuthor));

        ByteArrayOutputStream rawDelete = new ByteArrayOutputStream();
        writeVarint(rawDelete, 1, 1_765_000_050_000L);

        ByteArrayOutputStream rawDm = new ByteArrayOutputStream();
        writeString(rawDm, 1, "With reserved and viewOnce");
        writeBytes(rawDm, 3, new byte[] { 0x01, 0x02, 0x03 });
        writeVarint(rawDm, 4, SignalProtoWire.DATA_FLAG_EXPIRATION_TIMER_UPDATE);
        writeVarint(rawDm, 5, 3_600L);
        writeVarint(rawDm, 7, 1_765_000_060_000L);
        writeVarint(rawDm, 14, 1L);
        writeBytes(rawDm, 16, rawReaction.toByteArray());
        writeBytes(rawDm, 17, rawDelete.toByteArray());

        ByteArrayOutputStream rawContent = new ByteArrayOutputStream();
        writeBytes(rawContent, 1, rawDm.toByteArray());

        SignalProtoWire.DecodedContent parsedRaw = SignalProtoWire.decodeContent(rawContent.toByteArray());
        assertNotNull(parsedRaw.dataMessage());
        assertEquals("With reserved and viewOnce", parsedRaw.dataMessage().body());
        assertEquals(SignalProtoWire.DATA_FLAG_EXPIRATION_TIMER_UPDATE, parsedRaw.dataMessage().flags());
        assertEquals(3_600, parsedRaw.dataMessage().expireTimer());
        assertNotNull(parsedRaw.dataMessage().reaction());
        assertEquals("heart", parsedRaw.dataMessage().reaction().emoji());
        assertTrue(parsedRaw.dataMessage().reaction().remove());
        assertEquals(targetAuthor.toString(), parsedRaw.dataMessage().reaction().targetAuthorAci());
        assertNotNull(parsedRaw.dataMessage().delete());
        assertEquals(1_765_000_050_000L, parsedRaw.dataMessage().delete().targetSentTimestamp());
    }

    // spec/app/signal/index.md, "Marking through the displayed message leaves later arrivals unread"
    @Test
    public void mirroredReadFollowsOneInboundMessageAcrossChatsAndKeepsLaterArrivals() throws Exception {
        Path dir = Files.createTempDirectory("signal-read-target");
        try {
            var file = dir.resolve("store.enc");
            var cipher = SignalEncryptedStore.aesGcmCipher(new byte[32]);
            var store = new SignalEncryptedStore(file, cipher);
            var self = new SignalEncryptedStore.AccountState(
                UUID.randomUUID().toString(), null, null, 2, "Fixture", "test", null, 1, 2, "YWJj", null, 1L);
            store.saveAccount(self);
            String peer = "aaaaaaaa-1111-4222-8333-bbbbbbbbbbbb";
            String alias = "ACI:" + peer.toUpperCase(java.util.Locale.ROOT);
            String other = UUID.randomUUID().toString();
            String group = "group:fixture";
            store.recordMessage(peer, "direct", "Peer", null, peer, "dm", peer, "Peer", "inbound", "Private", 100L, false);
            store.recordMessage(group, "group", "Team", null, null, "a", other, "Other", "inbound", "First", 200L, false);
            store.recordMessage(group, "group", null, null, null, "b", alias, "Peer", "inbound", "Target", 300L, false);
            store.recordMessage(group, "group", null, null, null, "c", peer, "Peer", "inbound", "Later", 301L, false);
            store.recordMessage("group:other", "group", "Other", null, null, "d", other, "Other", "inbound", "Same time", 300L, false);
            var engine = new SignalClientEngine.LibSignalClientEngine(store, new SignalAttachmentCdnClient() {
                @Override public byte[] download(int n, String key, long id, int limit) {
                    throw new AssertionError("No downloads");
                }
                @Override public UploadResult upload(UploadForm form, byte[] bytes) {
                    throw new AssertionError("No uploads");
                }
            });
            try {
                var decoded = SignalProtoWire.decodeContent(SignalProtoWire.encodeSyncReadContent(List.of(
                    new SignalProtoWire.SyncReadReceipt(peer, 300L), new SignalProtoWire.SyncReadReceipt(alias, 300L),
                    new SignalProtoWire.SyncReadReceipt(other, 200L))));
                engine.ingestDecodedContent(self, decoded, other, null, "foreign", 400L);
                assertEquals(5, store.totalUnreadCount());
                engine.ingestDecodedContent(self, decoded, "aci:" + self.aci(), null, "own", 401L);
                engine.ingestDecodedContent(self, decoded, self.aci(), null, "repeat", 402L);
            } finally {
                engine.close();
            }
            var saved = new SignalEncryptedStore(file, cipher);
            assertEquals(3, saved.totalUnreadCount());
            assertEquals(1, saved.findChat(group).unreadCount());
            assertTrue(saved.findMessage(group, 200L).read());
            assertTrue(saved.findMessage(group, 300L).read());
            assertFalse(saved.findMessage(group, 301L).read());
            assertFalse(saved.findMessage(peer, 100L).read());
            assertFalse(saved.findMessage("group:other", 300L).read());
        } finally {
            deleteRecursively(dir);
        }
    }

    @Test
    public void mirroredReadsRejectMissingUnrelatedUnsupportedAndAmbiguousTargets() throws Exception {
        Path dir = Files.createTempDirectory("signal-read-ambiguous");
        try {
            var store = new SignalEncryptedStore(dir.resolve("store.enc"), SignalEncryptedStore.aesGcmCipher(new byte[32]));
            var self = new SignalEncryptedStore.AccountState(
                UUID.randomUUID().toString(), null, null, 2, "Fixture", "test", null, 1, 2, "YWJj", null, 1L);
            store.saveAccount(self);
            String peer = UUID.randomUUID().toString();
            String group = "group:fixture";
            store.recordMessage(peer, "direct", "Peer", null, peer, "dm", peer, "Peer", "inbound", "Keep", 100L, false);
            store.recordMessage(peer, "direct", "Peer", null, peer, "duplicate", peer, "Peer", "inbound", "Seen", 200L, true);
            store.recordMessage(group, "group", "Team", null, null, "a", "aci:" + peer, "Peer", "inbound", "Dupe", 200L, false);
            for (String id : List.of("b", "c")) {
                store.recordMessage(group, "group", null, null, null, id, peer, "Peer", "inbound", "Dupe", 300L, false);
            }
            store.recordMessage(group, "group", null, null, null, "d", self.aci(), "You", "outbound", "Sent", 400L, false);
            store.recordMessage(group, "group", null, null, null, "e", "PNI:" + peer, "Peer", "inbound", "PNI", 500L, false);
            store.recordMessage(group, "group", null, null, null, "f", peer, "Peer", "inbound", "Removed", 600L, false);
            assertNotNull(store.applyDelete(group, 600L, peer, true));
            var stale = new SignalEncryptedStore.AccountState(
                self.aci(), null, null, 3, "Fixture", "other", null, 3, 4, "YWJj", null, 1L);
            store.applySyncedReads(stale, List.of(new SignalProtoWire.SyncReadReceipt(peer, 100L)));
            store.applySyncedReads(self, List.of(
                new SignalProtoWire.SyncReadReceipt(null, 100L),
                new SignalProtoWire.SyncReadReceipt("+14155550101", 100L),
                new SignalProtoWire.SyncReadReceipt(UUID.randomUUID().toString(), 100L),
                new SignalProtoWire.SyncReadReceipt(peer, 0L),
                new SignalProtoWire.SyncReadReceipt(peer, 150L),
                new SignalProtoWire.SyncReadReceipt(peer, 200L),
                new SignalProtoWire.SyncReadReceipt(peer, 300L),
                new SignalProtoWire.SyncReadReceipt(self.aci(), 400L),
                new SignalProtoWire.SyncReadReceipt("PNI:" + peer, 500L),
                new SignalProtoWire.SyncReadReceipt(peer, 600L)));
            assertEquals(1, store.findChat(peer).unreadCount());
            assertEquals(4, store.findChat(group).unreadCount());
        } finally {
            deleteRecursively(dir);
        }
    }

    private static byte[] nested(int field, byte[]... parts) {
        var value = new ByteArrayOutputStream();
        for (byte[] part : parts) value.write(part, 0, part.length);
        var out = new ByteArrayOutputStream();
        writeBytes(out, field, value.toByteArray());
        return out.toByteArray();
    }

    @Test
    public void groupRoutingSurvivesReceivedEditsAndSentCopies() throws Exception {
        for (byte[] group : new byte[][] { null, new byte[32] }) {
            int revision = group == null ? 0 : 7;
            var data = new SignalProtoWire.DataMessage(
                "Hello", 43L, group, List.of(), 0, 0, null, null, null, revision
            );
            var received = SignalProtoWire.decodeContent(SignalProtoWire.encodeDataContent(data));
            var edit = SignalProtoWire.decodeContent(SignalProtoWire.encodeEditContent(42L, data));
            String destination = group == null ? "+14155550100" : null;
            var sent = SignalProtoWire.decodeContent(SignalProtoWire.encodeSyncSentContent(null, destination, 43L, data));
            var sentEdit = SignalProtoWire.decodeContent(
                SignalProtoWire.encodeSyncSentEditContent(null, destination, 42L, data)).syncSentMessage();
            assertEquals(destination, sentEdit.destinationE164());
            assertEquals(43L, sentEdit.timestamp());
            assertEquals(42L, sentEdit.editMessage().targetSentTimestamp());
            for (var decoded : List.of(received.dataMessage(), edit.editMessage().dataMessage(),
                sent.syncSentMessage().message(), sentEdit.editMessage().dataMessage())) {
                assertEquals("Hello", decoded.body());
                assertArrayEquals(group, decoded.groupMasterKey());
                assertEquals(revision, decoded.groupRevision());
            }
        }
    }

    @Test
    public void unusableGroupContextsNeverBecomeDirectMessagesOrPickTheLastGroup() {
        byte[] first = nested(1, new byte[32]);
        byte[] other = first.clone();
        other[other.length - 1] = 1;
        for (byte[] bad : List.of(
            new byte[] { 120, 1 }, // DataMessage field 15 encoded as a varint
            nested(15), nested(15, new byte[] { 16, 1 }), // empty or revision only
            nested(15, nested(1)), nested(15, nested(1, new byte[31])), nested(15, nested(1, new byte[33])),
            nested(15, new byte[] { 8, 1 }, first), // wrong identity wire type followed by a valid identity
            nested(15, first, other)
        )) {
            assertInvalidGroupRoute(bad);
        }
        assertInvalidGroupRoute(nested(15, first), nested(15, other));
    }

    private static void assertInvalidGroupRoute(byte[]... contexts) {
        var data = new ByteArrayOutputStream();
        writeString(data, 1, "Must not reach a direct chat");
        for (byte[] context : contexts) data.write(context, 0, context.length);
        byte[] body = data.toByteArray();
        byte[] edit = nested(11, new byte[] { 8, 42 }, nested(2, body));
        var sentCopy = new ByteArrayOutputStream();
        writeString(sentCopy, 1, "+14155550100");
        writeVarint(sentCopy, 2, 43L);
        writeBytes(sentCopy, 3, body);
        byte[] sent = nested(2, nested(1, sentCopy.toByteArray()));
        for (byte[] content : List.of(nested(1, body), edit, sent)) {
            assertThrows(IOException.class, () -> SignalProtoWire.decodeContent(content));
        }
    }

    @Test
    public void syncReadUsesField5AndSyncRequestUsesField4() throws Exception {
        String senderAci = "22222222-3333-4444-8555-666666666666";
        byte[] readContent = SignalProtoWire.encodeSyncReadContent(
            List.of(new SignalProtoWire.SyncReadReceipt(senderAci, 1_765_000_070_000L))
        );
        Map<Integer, Object> readTop = parseRawFields(readContent);
        Map<Integer, Object> readSyncFields = parseRawFields((byte[]) readTop.get(2));
        assertFalse(readSyncFields.containsKey(4));
        assertTrue(readSyncFields.get(5) instanceof byte[]);

        SignalProtoWire.DecodedContent decodedRead = SignalProtoWire.decodeContent(readContent);
        assertNull(decodedRead.syncRequest());
        assertEquals(1, decodedRead.syncReadReceipts().size());
        assertEquals(senderAci, decodedRead.syncReadReceipts().get(0).senderAci());
        assertEquals(1_765_000_070_000L, decodedRead.syncReadReceipts().get(0).timestamp());

        int[] requestTypes = new int[] {
            SignalProtoWire.SYNC_REQUEST_CONTACTS,
            SignalProtoWire.SYNC_REQUEST_BLOCKED,
            SignalProtoWire.SYNC_REQUEST_CONFIGURATION,
            SignalProtoWire.SYNC_REQUEST_KEYS
        };
        for (int reqType : requestTypes) {
            byte[] reqContent = SignalProtoWire.encodeSyncRequestContent(reqType);
            Map<Integer, Object> reqTop = parseRawFields(reqContent);
            Map<Integer, Object> reqSyncFields = parseRawFields((byte[]) reqTop.get(2));
            assertTrue(reqSyncFields.get(4) instanceof byte[]);
            assertFalse(reqSyncFields.containsKey(5));
            Map<Integer, Object> reqInner = parseRawFields((byte[]) reqSyncFields.get(4));
            assertEquals(Long.valueOf(reqType), reqInner.get(1));

            SignalProtoWire.DecodedContent decodedReq = SignalProtoWire.decodeContent(reqContent);
            assertNotNull(decodedReq.syncRequest());
            assertEquals(reqType, decodedReq.syncRequest().type());
            assertTrue(decodedReq.syncReadReceipts().isEmpty());
        }

        assertArrayEquals(
            new int[] {
                SignalProtoWire.SYNC_REQUEST_CONTACTS,
                SignalProtoWire.SYNC_REQUEST_CONFIGURATION,
                SignalProtoWire.SYNC_REQUEST_BLOCKED
            },
            SignalClientEngine.LibSignalClientEngine.INITIAL_SYNC_REQUEST_TYPES
        );
    }

    @Test
    public void resolveLinkedDeviceIdentityFallsBackToLinkDeviceResponseFields() throws Exception {
        JSONObject resp = new JSONObject()
            .put("uuid", "11111111-2222-4333-8444-555555555555")
            .put("pni", "66666666-7777-4888-9999-aaaaaaaaaaaa")
            .put("deviceId", 3);

        SignalClientEngine.LibSignalClientEngine.LinkDeviceIdentity fromResponse =
            SignalClientEngine.LibSignalClientEngine.resolveLinkedDeviceIdentity(resp, null, null);
        assertEquals("11111111-2222-4333-8444-555555555555", fromResponse.aci());
        assertEquals("PNI:66666666-7777-4888-9999-aaaaaaaaaaaa", fromResponse.pni());
        assertEquals(3, fromResponse.deviceId());

        SignalClientEngine.LibSignalClientEngine.LinkDeviceIdentity preferProvision =
            SignalClientEngine.LibSignalClientEngine.resolveLinkedDeviceIdentity(
                resp,
                "aaaaaaaa-1111-4222-8333-bbbbbbbbbbbb",
                "PNI:cccccccc-2222-4333-9444-dddddddddddd"
            );
        assertEquals("aaaaaaaa-1111-4222-8333-bbbbbbbbbbbb", preferProvision.aci());
        assertEquals("PNI:cccccccc-2222-4333-9444-dddddddddddd", preferProvision.pni());
        assertEquals(3, preferProvision.deviceId());

        JSONObject nullPniResp = new JSONObject("{\"uuid\":\"11111111-2222-4333-8444-555555555555\",\"pni\":null,\"deviceId\":0}");
        SignalClientEngine.LibSignalClientEngine.LinkDeviceIdentity nullPni =
            SignalClientEngine.LibSignalClientEngine.resolveLinkedDeviceIdentity(nullPniResp, null, null);
        assertEquals("11111111-2222-4333-8444-555555555555", nullPni.aci());
        assertNull(nullPni.pni());
        assertEquals(2, nullPni.deviceId());

        JSONObject aciKeyResp = new JSONObject().put("aci", "aci:99999999-8888-4777-8666-555555555555").put("deviceId", 4);
        SignalClientEngine.LibSignalClientEngine.LinkDeviceIdentity aciFallback =
            SignalClientEngine.LibSignalClientEngine.resolveLinkedDeviceIdentity(aciKeyResp, null, null);
        assertEquals("99999999-8888-4777-8666-555555555555", aciFallback.aci());
        assertNull(aciFallback.pni());
        assertEquals(4, aciFallback.deviceId());
    }

    // Signal Android DeviceContactsReaderTest preserves an explicit zero on field 10.
    @Test
    public void contactSyncDistinguishesZeroFromMissingAndKeepsZeroAfterReload() throws Exception {
        UUID first = UUID.fromString("ffffffff-1111-4222-8333-bbbbbbbbbbbb");
        UUID second = UUID.fromString("aaaaaaaa-1111-4222-8333-bbbbbbbbbbbb");
        UUID missing = UUID.fromString("cccccccc-1111-4222-8333-bbbbbbbbbbbb");
        UUID wrongWire = UUID.fromString("dddddddd-1111-4222-8333-bbbbbbbbbbbb");
        ByteArrayOutputStream stream = new ByteArrayOutputStream();
        for (UUID id : List.of(missing, second, first, wrongWire)) {
            ByteArrayOutputStream entry = new ByteArrayOutputStream();
            writeBytes(entry, 13, uuidBytes(id));
            if (id.equals(first)) writeVarint(entry, 10, 0L);
            if (id.equals(second)) writeVarint(entry, 10, 1L);
            if (id.equals(wrongWire)) writeString(entry, 10, "0");
            writeRawVarint(stream, entry.size());
            stream.write(entry.toByteArray());
        }
        var contacts = SignalProtoWire.decodeContactDetailsStream(stream.toByteArray(), 4);
        assertEquals(4, contacts.size());
        assertFalse(contacts.get(0).hasInboxPosition());
        assertEquals(1, contacts.get(1).inboxPosition());
        assertTrue(contacts.get(2).hasInboxPosition());
        assertEquals(0, contacts.get(2).inboxPosition());
        assertFalse(contacts.get(3).hasInboxPosition());
        var unindexed = new SignalEncryptedStore.ChatRecord(
            missing.toString(), "direct", "Fixture", null, missing.toString(), null, 0L, 0);
        assertFalse(unindexed.hasInboxPosition());

        Path tempDir = Files.createTempDirectory("signal-position");
        try {
            Path file = tempDir.resolve("store.enc");
            var cipher = SignalEncryptedStore.aesGcmCipher(new byte[32]);
            var store = new SignalEncryptedStore(file, cipher);
            var account = new SignalEncryptedStore.AccountState(
                "eeeeeeee-1111-4222-8333-ffffffffffff", null, null, 2, "Fixture",
                "fixture", null, 1001, 1002, "YWJj", null, 1L);
            store.saveAccount(account);
            assertEquals(2, store.upsertSyncedContacts(account, contacts, 4));
            assertNull(store.findChat(missing.toString()));
            assertNull(store.findChat(wrongWire.toString()));
            assertEquals(first.toString(), store.listChats(2).get(0).id());
            assertNull(store.findChat(first.toString()).lastMessage());
            // A subsequent contact-only update must not erase the known position.
            assertEquals(1, store.upsertSyncedContacts(account, List.of(
                new SignalProtoWire.ContactDetails(first.toString(), null, null, 0, false)), 1));
            var reopened = new SignalEncryptedStore(file, cipher);
            assertEquals(2, reopened.listChats(10).size());
            assertEquals(first.toString(), reopened.listChats(2).get(0).id());
            assertTrue(reopened.findChat(first.toString()).hasInboxPosition());
            assertEquals(0, reopened.findChat(first.toString()).inboxPosition());
            assertEquals(1, reopened.findChat(second.toString()).inboxPosition());
            assertFalse(reopened.findChat(first.toString()).toJson().has("explicitInboxZero"));
        } finally {
            deleteRecursively(tempDir);
        }
    }

    @Test
    public void aBoundNumberKeepsItsThreadAndNameAcrossAciOnlyRefreshesAndMessages() throws Exception {
        Path dir = Files.createTempDirectory("signal-contact-address");
        try {
            Path file = dir.resolve("store.enc");
            var cipher = SignalEncryptedStore.aesGcmCipher(new byte[32]);
            var store = new SignalEncryptedStore(file, cipher);
            var account = new SignalEncryptedStore.AccountState(
                UUID.randomUUID().toString(), null, null, 2, "Fixture", "fixture", null, 1, 2, "YWJj", null, 1L);
            store.saveAccount(account);
            String phone = "+14155550101";
            String aci = "aaaaaaaa-1111-4222-8333-bbbbbbbbbbbb";
            String alias = "ACI:" + aci.toUpperCase(java.util.Locale.ROOT);
            store.recordMessage(phone, "direct", "River", phone, null, "m1", phone, "River",
                "inbound", "First", 1000L, false);
            assertEquals(1, store.upsertSyncedContacts(account, List.of(
                new SignalProtoWire.ContactDetails(alias, phone, null, 0, false, 0, false)), 1));
            assertEquals(aci, store.findChat(phone).aci());
            store = new SignalEncryptedStore(file, cipher);
            for (String placeholder : List.of(aci, alias, phone, "pni:" + aci, "UUID:" + aci,
                "00000000-0000-0000-0000-000000000000")) {
                assertEquals(1, store.upsertSyncedContacts(account, List.of(
                    new SignalProtoWire.ContactDetails(alias, null, placeholder, 0, false, 0, false)), 1));
                assertEquals(1, store.listChats(10).size());
                assertEquals("River", store.findChat(phone).title());
                assertEquals(phone, store.findChat(aci).id());
            }
            store.recordMessage(aci, "direct", aci, null, aci, "m2", aci, aci,
                "inbound", "Second", 2000L, false);
            assertEquals(1, store.listChats(10).size());
            assertEquals(2, store.listMessages(phone, 10, 0).size());
            assertEquals("River", store.findChat(phone).title());
            assertEquals(1, store.upsertSyncedContacts(account, List.of(
                new SignalProtoWire.ContactDetails(aci, null, "River Lane", 0, false)), 1));
            assertEquals("River Lane", store.findChat(phone).title());
            assertEquals(2, store.findChat(phone).unreadCount());
        } finally {
            deleteRecursively(dir);
        }
    }

    @Test
    public void directUpdatesFollowTheBoundThreadAcrossReloadWithoutChangingAuthors() throws Exception {
        Path dir = Files.createTempDirectory("signal-thread-updates");
        try {
            Path file = dir.resolve("store.enc");
            var cipher = SignalEncryptedStore.aesGcmCipher(new byte[32]);
            var first = new SignalEncryptedStore(file, cipher);
            var self = new SignalEncryptedStore.AccountState(
                UUID.randomUUID().toString(), null, null, 2, "Fixture", "fixture", null, 1, 2, "YWJj", null, 1L);
            first.saveAccount(self);
            String phone = "+14155550101";
            String peer = UUID.randomUUID().toString();
            String alias = "ACI:" + peer.toUpperCase(java.util.Locale.ROOT);
            first.recordMessage(phone, "direct", "River", phone, null, "out", self.aci(), "You",
                "outbound", "First", 1000L, true);
            assertEquals("sent", first.findMessage(phone, 1000L).receiptStatus());
            assertEquals(1, first.upsertSyncedContacts(self, List.of(
                new SignalProtoWire.ContactDetails(peer, phone, "River", 0, false, 0, false)), 1));
            var store = new SignalEncryptedStore(file, cipher);
            var engine = new SignalClientEngine.LibSignalClientEngine(store, new SignalAttachmentCdnClient() {
                @Override public byte[] download(int n, String key, long id, int limit) {
                    throw new AssertionError("No media requests");
                }
                @Override public UploadResult upload(UploadForm form, byte[] bytes) {
                    throw new AssertionError("No uploads");
                }
            });
            try {
                var text = new SignalProtoWire.DataMessage("Second", 2000L, null);
                engine.ingestDecodedContent(self, new SignalProtoWire.DecodedContent(text, null), peer, null, "in", 2000L);
                assertEquals(peer, store.findMessage(phone, 2000L).senderId());
                var arrived = store.pollEvents(0L, 100).getJSONArray("events").getJSONObject(0).getJSONObject("message");
                assertEquals("inbound", arrived.getString("direction"));
                assertEquals("River", arrived.getString("senderName"));
                assertEquals("Second", arrived.getString("text"));
                assertEquals(2000L, arrived.getLong("id"));
                var edit = new SignalProtoWire.EditMessage(2000L, new SignalProtoWire.DataMessage("Revised", 2100L, null));
                engine.ingestDecodedContent(self, new SignalProtoWire.DecodedContent(
                    null, null, List.of(), null, null, edit, false, false), alias, null, "edit", 2100L);
                assertEquals("Revised", store.findMessage(phone, 2000L).text());
                assertEquals("Revised", store.findChat(phone).lastMessage());
                assertNull(store.applyDelete(phone, 2000L, self.aci(), true));
                var editAgain = new SignalProtoWire.EditMessage(2100L, new SignalProtoWire.DataMessage("Final", 2150L, null));
                engine.ingestDecodedContent(self, new SignalProtoWire.DecodedContent(
                    null, null, List.of(), null, null, editAgain, false, false), peer, null, "edit-again", 2150L);
                assertEquals("Final", store.findMessage(phone, 2000L).text());

                store.applyReceipt(phone, List.of(1000L), "delivered");
                assertEquals("delivered", store.findMessage(phone, 1000L).receiptStatus());
                var receipt = new SignalProtoWire.ReceiptMessage(SignalProtoWire.RECEIPT_TYPE_READ, List.of(1000L));
                var typing = new SignalProtoWire.TypingMessage(2200L, SignalProtoWire.TYPING_ACTION_STARTED, null);
                engine.ingestDecodedContent(self, new SignalProtoWire.DecodedContent(
                    null, null, List.of(), receipt, typing, null, false, false), peer, null, "receipt", 2200L);
                assertEquals("read", store.findMessage(phone, 1000L).receiptStatus());
                var events = store.pollEvents(0L, 100).getJSONArray("events");
                var last = events.getJSONObject(events.length() - 1);
                assertEquals("typing", last.getString("type"));
                assertEquals(phone, last.getString("chatId"));

                var reaction = new SignalProtoWire.DataMessage(null, 2300L, null, List.of(), 0, 0, null,
                    new SignalProtoWire.Reaction("👍", false, alias, 2000L), null, 0);
                var mirror = new SignalProtoWire.SyncSentMessage(peer, null, 2300L, reaction);
                var read = new SignalProtoWire.SyncReadReceipt(peer, 2000L);
                engine.ingestDecodedContent(self, new SignalProtoWire.DecodedContent(
                    null, mirror, List.of(read), null, null, null, false, false), self.aci(), null, "sync", 2300L);
                assertEquals("👍", store.findMessage(phone, 2000L).reactions().get(self.aci()));
                assertTrue(store.findMessage(phone, 2000L).read());
                store.applyReaction(phone, 2150L, peer, peer, "👍", false);
                var shown = store.toPublicMessageJson(store.findMessage(phone, 2000L)).getJSONArray("reactions");
                assertEquals(1, shown.length());
                assertEquals(2, shown.getJSONObject(0).getInt("count"));
                assertTrue(shown.getJSONObject(0).getBoolean("chosen"));

                var timer = new SignalProtoWire.DataMessage(null, 2400L, null, List.of(),
                    SignalProtoWire.DATA_FLAG_EXPIRATION_TIMER_UPDATE, 60, null, null, null, 0);
                engine.ingestDecodedContent(self, new SignalProtoWire.DecodedContent(timer, null), peer, null, "timer", 2400L);
                assertEquals(60, store.findChat(phone).disappearingSeconds());
                var remove = new SignalProtoWire.DataMessage(null, 2500L, null, List.of(), 0, 0, null,
                    null, new SignalProtoWire.Delete(2150L), 0);
                engine.ingestDecodedContent(self, new SignalProtoWire.DecodedContent(remove, null), peer, null, "delete", 2500L);
                assertTrue(store.findMessage(phone, 2000L).deletedForEveryone());
            } finally {
                engine.close();
            }
            var saved = new SignalEncryptedStore(file, cipher);
            assertEquals(1, saved.listChats(10).size());
            assertEquals(phone, saved.findChat(peer).id());
            assertEquals("River", saved.findChat(phone).title());
            assertTrue(saved.findChat(phone).hasInboxPosition());
            assertTrue(saved.findChat(phone).lastMessage() == null || saved.findChat(phone).lastMessage().isEmpty());
            assertEquals(0, saved.findChat(phone).unreadCount());
            assertEquals(peer, saved.directThread(peer, "+14155550102"));
            String stranger = UUID.randomUUID().toString();
            assertEquals(stranger, saved.directThread(stranger, phone));
        } finally {
            deleteRecursively(dir);
        }
    }

    @Test
    public void ambiguousOrConflictingDirectIdentifiersCannotRelabelAnotherChat() throws Exception {
        Path dir = Files.createTempDirectory("signal-contact-conflict");
        try {
            var store = new SignalEncryptedStore(dir.resolve("store.enc"), SignalEncryptedStore.aesGcmCipher(new byte[32]));
            var account = new SignalEncryptedStore.AccountState(
                UUID.randomUUID().toString(), null, null, 2, "Fixture", "fixture", null, 1, 2, "YWJj", null, 1L);
            store.saveAccount(account);
            String one = "+14155550101";
            String two = "+14155550102";
            String first = UUID.randomUUID().toString();
            String other = UUID.randomUUID().toString();
            store.recordMessage(one, "direct", "First", one, first, "m1", one, "First", "inbound", "One", 1L, false);
            store.recordMessage(two, "direct", "Other", two, other, "m2", two, "Other", "inbound", "Two", 2L, false);
            for (var update : List.of(
                new SignalProtoWire.ContactDetails(first, two, "Wrong", 0, false, 1, false),
                new SignalProtoWire.ContactDetails(UUID.randomUUID().toString(), one, "Wrong", 0, false, 1, false),
                new SignalProtoWire.ContactDetails("PNI:" + first, one, "Wrong", 0, false, 1, false),
                new SignalProtoWire.ContactDetails(null, one, "Wrong", 0, false, 1, false)
            )) {
                assertEquals(0, store.upsertSyncedContacts(account, List.of(update), 1));
            }
            assertEquals(2, store.listChats(10).size());
            assertEquals("First", store.findChat(one).title());
            assertEquals("Other", store.findChat(two).title());
            String third = "+14155550103";
            assertEquals(0, store.upsertSyncedContacts(account, List.of(
                new SignalProtoWire.ContactDetails(first, third, "Wrong", 0, false, 1, false),
                new SignalProtoWire.ContactDetails(other, third, "Wrong", 0, false, 1, false)), 2));
            store.recordMessage(third, "direct", "Third", third, "aci:" + first, "m3", third, "Third",
                "inbound", "Three", 3L, false);
            assertEquals(0, store.upsertSyncedContacts(account, List.of(
                new SignalProtoWire.ContactDetails(first, null, "Ambiguous", 0, false, 0, false)), 1));
            assertEquals(3, store.listChats(10).size());
            assertEquals("Third", store.findChat(third).title());
            String group = UUID.randomUUID().toString();
            store.upsertGroup(group, "Book club", List.of(), List.of(), 0, false, null);
            assertEquals(0, store.upsertSyncedContacts(account, List.of(
                new SignalProtoWire.ContactDetails(group, null, "Wrong", 0, false, 1, false)), 1));
            assertEquals("Book club", store.findChat(group).title());
        } finally {
            deleteRecursively(dir);
        }
    }

    @Test
    public void decodeSyncContactsBlobAndIngestBoundedContactDetailsStream() throws Exception {
        UUID selfUuid = UUID.fromString("eeeeeeee-1111-4222-8333-ffffffffffff");
        UUID aliceUuid = UUID.fromString("aaaaaaaa-1111-4222-8333-bbbbbbbbbbbb");
        UUID bobUuid = UUID.fromString("cccccccc-2222-4333-9444-dddddddddddd");

        ByteArrayOutputStream avatarMeta = new ByteArrayOutputStream();
        writeString(avatarMeta, 1, "image/jpeg");
        writeVarint(avatarMeta, 2, 12L);

        ByteArrayOutputStream aliceEntry = new ByteArrayOutputStream();
        writeString(aliceEntry, 1, "+14155550101");
        writeString(aliceEntry, 2, "Alice Cooper");
        writeBytes(aliceEntry, 3, avatarMeta.toByteArray());
        writeVarint(aliceEntry, 8, 604_800L);
        writeVarint(aliceEntry, 10, 2L);
        writeBytes(aliceEntry, 13, uuidBytes(aliceUuid));

        ByteArrayOutputStream bobEntry = new ByteArrayOutputStream();
        writeString(bobEntry, 1, "+14155550102");
        writeString(bobEntry, 2, "Bob Builder");
        writeVarint(bobEntry, 7, 1L);
        writeString(bobEntry, 9, bobUuid.toString());
        writeVarint(bobEntry, 10, 1L);
        writeVarint(bobEntry, 11, 1L);

        ByteArrayOutputStream charlieEntry = new ByteArrayOutputStream();
        writeString(charlieEntry, 1, "+14155550103");
        writeString(charlieEntry, 2, "Charlie");
        writeVarint(charlieEntry, 10, 3L);

        ByteArrayOutputStream selfEntry = new ByteArrayOutputStream();
        writeString(selfEntry, 1, "+14155550199");
        writeBytes(selfEntry, 13, uuidBytes(selfUuid));
        writeVarint(selfEntry, 10, 4L);

        ByteArrayOutputStream stream = new ByteArrayOutputStream();
        byte[] aliceBytes = aliceEntry.toByteArray();
        writeRawVarint(stream, aliceBytes.length);
        stream.write(aliceBytes);
        byte[] fakeAvatar = new byte[12];
        Arrays.fill(fakeAvatar, (byte) 0x55);
        stream.write(fakeAvatar);

        byte[] bobBytes = bobEntry.toByteArray();
        writeRawVarint(stream, bobBytes.length);
        stream.write(bobBytes);

        byte[] charlieBytes = charlieEntry.toByteArray();
        writeRawVarint(stream, charlieBytes.length);
        stream.write(charlieBytes);

        byte[] selfBytes = selfEntry.toByteArray();
        writeRawVarint(stream, selfBytes.length);
        stream.write(selfBytes);

        stream.write(new byte[16]);

        byte[] rawStream = stream.toByteArray();
        List<SignalProtoWire.ContactDetails> allParsed = SignalProtoWire.decodeContactDetailsStream(rawStream, 10);
        assertEquals(4, allParsed.size());
        assertEquals(aliceUuid.toString(), allParsed.get(0).aci());
        assertEquals("+14155550101", allParsed.get(0).number());
        assertEquals("Alice Cooper", allParsed.get(0).name());
        assertEquals(604_800, allParsed.get(0).expireTimer());
        assertEquals(2, allParsed.get(0).inboxPosition());
        assertFalse(allParsed.get(0).archived());
        assertFalse(allParsed.get(0).blocked());

        assertEquals(bobUuid.toString(), allParsed.get(1).aci());
        assertEquals("Bob Builder", allParsed.get(1).name());
        assertTrue(allParsed.get(1).blocked());
        assertEquals(1, allParsed.get(1).inboxPosition());
        assertTrue(allParsed.get(1).archived());

        assertNull(allParsed.get(2).aci());
        assertEquals("+14155550103", allParsed.get(2).number());
        assertEquals("Charlie", allParsed.get(2).name());
        assertEquals(3, allParsed.get(2).inboxPosition());

        assertEquals(selfUuid.toString(), allParsed.get(3).aci());
        assertNull(allParsed.get(3).name());

        List<SignalProtoWire.ContactDetails> bounded = SignalProtoWire.decodeContactDetailsStream(rawStream, 2);
        assertEquals(2, bounded.size());

        byte[] key64 = new byte[SignalAttachmentCrypto.KEY_BYTES];
        byte[] iv16 = new byte[SignalAttachmentCrypto.IV_BYTES];
        Arrays.fill(key64, (byte) 0x33);
        Arrays.fill(iv16, (byte) 0x44);
        SignalAttachmentCrypto.EncryptedAttachment encrypted = SignalAttachmentCrypto.encrypt(rawStream, key64, iv16);

        SignalProtoWire.AttachmentPointer pointer = new SignalProtoWire.AttachmentPointer(
            0L,
            "contacts-cdn-key-1",
            3,
            "application/octet-stream",
            encrypted.key(),
            encrypted.plaintextSize(),
            encrypted.digest(),
            null,
            0,
            0,
            0,
            null,
            1_765_000_080_000L
        );

        SignalProtoWire.DecodedContent decoded = contactsSyncContent(pointer);
        assertTrue(decoded.hasContactsSync());
        assertNotNull(decoded.syncContacts());
        assertTrue(decoded.syncContacts().complete());
        assertNotNull(decoded.syncContacts().blob());
        assertEquals("contacts-cdn-key-1", decoded.syncContacts().blob().cdnKey());

        Path tempDir = Files.createTempDirectory("signal-contacts-sync-test");
        try {
            byte[] storeKey = new byte[32];
            Arrays.fill(storeKey, (byte) 0x77);
            SignalEncryptedStore store = new SignalEncryptedStore(
                tempDir.resolve("store.enc"),
                SignalEncryptedStore.aesGcmCipher(storeKey)
            );
            SignalEncryptedStore.AccountState acct = new SignalEncryptedStore.AccountState(
                selfUuid.toString(),
                null,
                "+14155550199",
                2,
                "Alpha Phone",
                "pw",
                null,
                1001,
                1002,
                "YWJj",
                null,
                1_765_000_000_000L
            );
            store.saveAccount(acct);
            store.recordMessage(
                aliceUuid.toString(),
                "direct",
                aliceUuid.toString(),
                null,
                aliceUuid.toString(),
                "msg-1",
                aliceUuid.toString(),
                aliceUuid.toString(),
                "inbound",
                "Existing thread",
                1_765_000_001_000L,
                false
            );

            List<String> downloadedKeys = new CopyOnWriteArrayList<>();
            CountDownLatch trustedDownloads = new CountDownLatch(2);
            CountDownLatch failures = new CountDownLatch(4);
            SignalAttachmentCdnClient mockCdn = new SignalAttachmentCdnClient() {
                @Override public byte[] download(int cdnNumber, String cdnKey, long cdnId, int maxBytes) throws IOException {
                    if ("private-tls".equals(cdnKey)) throw new javax.net.ssl.SSLHandshakeException("private server details");
                    if ("private-missing".equals(cdnKey)) {
                        throw new SignalAttachmentCdnClient.HttpSignalAttachmentCdnClient.DownloadStatus(404);
                    }
                    if ("private-corrupt".equals(cdnKey)) return new byte[80];
                    downloadedKeys.add(cdnKey);
                    if ("contacts-cdn-key-1".equals(cdnKey)) trustedDownloads.countDown();
                    return encrypted.ciphertext();
                }

                @Override public UploadResult upload(UploadForm form, byte[] ciphertext) throws IOException {
                    throw new IOException("Unused in test");
                }
            };
            List<String> syncTrace = new CopyOnWriteArrayList<>();
            CountDownLatch committed = new CountDownLatch(2);
            SignalClientEngine.LibSignalClientEngine engine = new SignalClientEngine.LibSignalClientEngine(store, mockCdn,
                event -> {
                    syncTrace.add(event);
                    if (event.equals("sync CONTACTS COMMITTED")) committed.countDown();
                    if (event.startsWith("sync CONTACTS IMPORT_FAILED ")) failures.countDown();
                });
            try {
                int imported = engine.ingestSyncedContactsBlob(acct, decoded.syncContacts().blob());
                assertEquals(4, imported);

                SignalEncryptedStore.ChatRecord aliceChat = store.findChat(aliceUuid.toString());
                assertNotNull(aliceChat);
                assertEquals("Alice Cooper", aliceChat.title());
                assertEquals("+14155550101", aliceChat.number());
                assertEquals("Existing thread", aliceChat.lastMessage());
                assertEquals(1, aliceChat.unreadCount());
                assertEquals(604_800, aliceChat.disappearingSeconds());
                assertEquals(2, aliceChat.inboxPosition());

                SignalEncryptedStore.ChatRecord bobChat = store.findChat(bobUuid.toString());
                assertNotNull(bobChat);
                assertEquals("Bob Builder", bobChat.title());
                assertTrue(bobChat.blocked());
                assertTrue(bobChat.archived());
                assertEquals(1, bobChat.inboxPosition());

                SignalEncryptedStore.ChatRecord charlieChat = store.findChat("+14155550103");
                assertNotNull(charlieChat);
                assertEquals("Charlie", charlieChat.title());
                assertEquals(3, charlieChat.inboxPosition());

                SignalEncryptedStore.ChatRecord noteToSelf = store.findChat(selfUuid.toString());
                assertNotNull(noteToSelf);
                assertEquals("Note to Self", noteToSelf.title());

                List<SignalEncryptedStore.ChatRecord> listed = store.listChats(200);
                assertEquals(4, listed.size());
                assertEquals(aliceUuid.toString(), listed.get(0).id());
                assertEquals(bobUuid.toString(), listed.get(1).id());
                assertEquals("+14155550103", listed.get(2).id());
                assertEquals(selfUuid.toString(), listed.get(3).id());

                assertEquals(0, store.upsertSyncedContacts(acct,
                    List.of(new SignalProtoWire.ContactDetails(null, "+14155550104", "Dana", 0, false)),
                    10
                ));
                assertNull(store.findChat("+14155550104"));

                var foreignRead = SignalProtoWire.decodeContent(SignalProtoWire.encodeSyncReadContent(
                    List.of(new SignalProtoWire.SyncReadReceipt(aliceUuid.toString(), 1_765_000_001_000L))));
                engine.ingestDecodedContent(acct, foreignRead, bobUuid.toString(), null, "m-peer-read", 4L);
                assertEquals(1, store.findChat(aliceUuid.toString()).unreadCount());
                var foreignSent = SignalProtoWire.decodeContent(SignalProtoWire.encodeSyncSentContent(
                    aliceUuid.toString(), null, "Not my message", 1_765_000_002_000L));
                engine.ingestDecodedContent(acct, foreignSent, bobUuid.toString(), null, "m-peer-sent", 5L);
                assertEquals("Existing thread", store.findChat(aliceUuid.toString()).lastMessage());
                store.touchLastSync(1_765_000_003_000L);
                assertTrue(store.matchesLinkedDevice(acct));
                engine.ingestDecodedContent(acct, foreignRead, "ACI:" + acct.aci(), null, "m-same-read", 6L);
                assertEquals(0, store.findChat(aliceUuid.toString()).unreadCount());

                store.recordMessage(
                    aliceUuid.toString(),
                    "direct",
                    "+14155550101",
                    "+14155550101",
                    aliceUuid.toString(),
                    "msg-2",
                    aliceUuid.toString(),
                    "+14155550101",
                    "inbound",
                    "Follow-up message",
                    1_765_000_002_000L,
                    false
                );
                assertEquals("Alice Cooper", store.findChat(aliceUuid.toString()).title());

                SignalProtoWire.AttachmentPointer untrusted = new SignalProtoWire.AttachmentPointer(
                    0L, "untrusted-contacts", 3, "application/octet-stream", encrypted.key(),
                    encrypted.plaintextSize(), encrypted.digest(), null, 0, 0, 0, null, 1_765_000_080_000L
                );
                engine.ingestDecodedContent(acct, contactsSyncContent(untrusted), null, null, "m-null", 1L);
                engine.ingestDecodedContent(acct, contactsSyncContent(untrusted), bobUuid.toString(), null, "m-foreign", 2L);
                assertEquals(List.of("sync CONTACTS DECRYPTED", "sync CONTACTS DECODED", "sync CONTACTS COMMITTED"), syncTrace);
                syncTrace.clear();
                engine.ingestDecodedContent(acct, decoded, acct.aci(), null, "m-self", 3L);
                assertTrue(trustedDownloads.await(10, TimeUnit.SECONDS));
                assertTrue(committed.await(10, TimeUnit.SECONDS));
                assertEquals(List.of("sync CONTACTS RECEIVED", "sync CONTACTS DECRYPTED",
                    "sync CONTACTS DECODED", "sync CONTACTS COMMITTED"), syncTrace);
                assertEquals(List.of("contacts-cdn-key-1", "contacts-cdn-key-1"), List.copyOf(downloadedKeys));
                syncTrace.clear();
                for (String key : List.of("private-tls", "private-missing", "private-corrupt", "private-metadata")) {
                    var damaged = new SignalProtoWire.AttachmentPointer(
                        0L, key, 3, "application/octet-stream", encrypted.key(), encrypted.plaintextSize(),
                        key.equals("private-metadata") ? null : encrypted.digest(), null, 0, 0, 0, null, 0L);
                    engine.ingestDecodedContent(acct, contactsSyncContent(damaged), acct.aci(), null, key, 5L);
                }
                assertTrue(failures.await(10, TimeUnit.SECONDS));
                assertEquals(List.of("sync CONTACTS IMPORT_FAILED CDN_TLS", "sync CONTACTS IMPORT_FAILED CDN_NOT_FOUND",
                    "sync CONTACTS IMPORT_FAILED DECRYPTION", "sync CONTACTS IMPORT_FAILED METADATA"),
                    syncTrace.stream().filter(marker -> !marker.endsWith(" RECEIVED")).toList());
                assertTrue(store.matchesLinkedDevice(acct));

                var replacement = new SignalEncryptedStore.AccountState(
                    acct.aci(), acct.pni(), acct.number(), acct.deviceId(), acct.deviceName(), "new link",
                    acct.profileKeyBase64(), acct.aciRegistrationId(), acct.pniRegistrationId(),
                    acct.aciIdentityKeyPairBase64(), acct.pniIdentityKeyPairBase64(), acct.lastSyncAt());
                store.saveAccount(replacement);
                assertFalse(store.matchesLinkedDevice(acct));
                assertEquals(0, store.upsertSyncedContacts(acct, List.of(
                    new SignalProtoWire.ContactDetails(aliceUuid.toString(), null, "Stale name", 0, true)), 1));
                assertEquals(0, engine.ingestSyncedContactsBlob(acct, untrusted));
                assertEquals("sync CONTACTS STALE", syncTrace.get(syncTrace.size() - 1));
                assertEquals("Alice Cooper", store.findChat(aliceUuid.toString()).title());
                assertEquals(2, downloadedKeys.size());
            } finally {
                engine.close();
            }
        } finally {
            deleteRecursively(tempDir);
        }
    }

    @Test
    public void decodeSyncGroupsBlobAndIngestBoundedGroupDetailsStream() throws Exception {
        UUID selfUuid = UUID.fromString("eeeeeeee-1111-4222-8333-ffffffffffff");
        UUID memberA = UUID.fromString("11111111-2222-4333-8444-555555555555");
        UUID memberB = UUID.fromString("66666666-7777-4888-9999-aaaaaaaaaaaa");

        byte[] groupOneId = new byte[32];
        Arrays.fill(groupOneId, (byte) 0x1a);
        byte[] groupTwoId = new byte[16];
        Arrays.fill(groupTwoId, (byte) 0x2b);
        byte[] inactiveGroupId = new byte[16];
        Arrays.fill(inactiveGroupId, (byte) 0x3c);

        ByteArrayOutputStream avatarMeta = new ByteArrayOutputStream();
        writeString(avatarMeta, 1, "image/png");
        writeVarint(avatarMeta, 2, 10L);

        ByteArrayOutputStream memberOneProto = new ByteArrayOutputStream();
        writeString(memberOneProto, 1, memberA.toString());
        writeString(memberOneProto, 2, "+14155550111");

        ByteArrayOutputStream memberTwoProto = new ByteArrayOutputStream();
        writeString(memberTwoProto, 1, memberB.toString());

        ByteArrayOutputStream groupOne = new ByteArrayOutputStream();
        writeBytes(groupOne, 1, groupOneId);
        writeString(groupOne, 2, "Alpha Builders");
        writeString(groupOne, 3, "+14155550111");
        writeString(groupOne, 3, "+14155550113");
        writeBytes(groupOne, 4, avatarMeta.toByteArray());
        writeVarint(groupOne, 5, 1L);
        writeVarint(groupOne, 6, 3_600L);
        writeVarint(groupOne, 8, 0L);
        writeBytes(groupOne, 9, memberOneProto.toByteArray());
        writeBytes(groupOne, 9, memberTwoProto.toByteArray());
        writeVarint(groupOne, 10, 1L);
        writeVarint(groupOne, 11, 0L);

        ByteArrayOutputStream groupTwo = new ByteArrayOutputStream();
        writeBytes(groupTwo, 1, groupTwoId);
        writeString(groupTwo, 2, "Archived Crew");
        writeString(groupTwo, 3, "+14155550120");
        writeVarint(groupTwo, 8, 1L);
        writeVarint(groupTwo, 10, 2L);
        writeVarint(groupTwo, 11, 1L);

        ByteArrayOutputStream inactiveGroup = new ByteArrayOutputStream();
        writeBytes(inactiveGroup, 1, inactiveGroupId);
        writeString(inactiveGroup, 2, "Left Group");
        writeVarint(inactiveGroup, 5, 0L);

        ByteArrayOutputStream stream = new ByteArrayOutputStream();
        byte[] g1Bytes = groupOne.toByteArray();
        writeRawVarint(stream, g1Bytes.length);
        stream.write(g1Bytes);
        byte[] fakeAvatar = new byte[10];
        Arrays.fill(fakeAvatar, (byte) 0x66);
        stream.write(fakeAvatar);

        byte[] g2Bytes = groupTwo.toByteArray();
        writeRawVarint(stream, g2Bytes.length);
        stream.write(g2Bytes);

        byte[] g3Bytes = inactiveGroup.toByteArray();
        writeRawVarint(stream, g3Bytes.length);
        stream.write(g3Bytes);
        stream.write(new byte[12]);

        byte[] rawStream = stream.toByteArray();
        List<SignalProtoWire.GroupDetails> parsed = SignalProtoWire.decodeGroupDetailsStream(rawStream, 10);
        assertEquals(3, parsed.size());
        assertArrayEquals(groupOneId, parsed.get(0).id());
        assertEquals("Alpha Builders", parsed.get(0).name());
        assertEquals(List.of(memberA.toString(), memberB.toString(), "+14155550113"), parsed.get(0).members());
        assertTrue(parsed.get(0).active());
        assertEquals(3_600, parsed.get(0).expireTimer());
        assertFalse(parsed.get(0).blocked());
        assertEquals(1, parsed.get(0).inboxPosition());
        assertFalse(parsed.get(0).archived());

        assertEquals("Archived Crew", parsed.get(1).name());
        assertTrue(parsed.get(1).active());
        assertTrue(parsed.get(1).blocked());
        assertTrue(parsed.get(1).archived());
        assertEquals(2, parsed.get(1).inboxPosition());

        assertFalse(parsed.get(2).active());

        assertEquals(2, SignalProtoWire.decodeGroupDetailsStream(rawStream, 2).size());

        byte[] key64 = new byte[SignalAttachmentCrypto.KEY_BYTES];
        byte[] iv16 = new byte[SignalAttachmentCrypto.IV_BYTES];
        Arrays.fill(key64, (byte) 0x51);
        Arrays.fill(iv16, (byte) 0x62);
        SignalAttachmentCrypto.EncryptedAttachment encrypted = SignalAttachmentCrypto.encrypt(rawStream, key64, iv16);

        SignalProtoWire.AttachmentPointer pointer = new SignalProtoWire.AttachmentPointer(
            0L,
            "groups-cdn-key-1",
            3,
            "application/octet-stream",
            encrypted.key(),
            encrypted.plaintextSize(),
            encrypted.digest(),
            null,
            0,
            0,
            0,
            null,
            1_765_000_090_000L
        );

        SignalProtoWire.DecodedContent decoded = groupsSyncContent(pointer);
        assertTrue(decoded.hasGroupsSync());
        assertNotNull(decoded.syncGroups());
        assertNotNull(decoded.syncGroups().blob());
        assertEquals("groups-cdn-key-1", decoded.syncGroups().blob().cdnKey());

        Path tempDir = Files.createTempDirectory("signal-groups-sync-test");
        try {
            byte[] storeKey = new byte[32];
            Arrays.fill(storeKey, (byte) 0x79);
            SignalEncryptedStore store = new SignalEncryptedStore(
                tempDir.resolve("store.enc"),
                SignalEncryptedStore.aesGcmCipher(storeKey)
            );
            SignalEncryptedStore.AccountState acct = new SignalEncryptedStore.AccountState(
                selfUuid.toString(),
                null,
                "+14155550199",
                2,
                "Alpha Phone",
                "pw",
                null,
                1001,
                1002,
                "YWJj",
                null,
                1_765_000_000_000L
            );
            store.saveAccount(acct);

            List<String> downloadedKeys = new CopyOnWriteArrayList<>();
            CountDownLatch trustedDownloads = new CountDownLatch(2);
            SignalAttachmentCdnClient mockCdn = new SignalAttachmentCdnClient() {
                @Override public byte[] download(int cdnNumber, String cdnKey, long cdnId, int maxBytes) {
                    downloadedKeys.add(cdnKey);
                    if ("groups-cdn-key-1".equals(cdnKey)) trustedDownloads.countDown();
                    return encrypted.ciphertext();
                }

                @Override public UploadResult upload(UploadForm form, byte[] ciphertext) throws IOException {
                    throw new IOException("Unused in test");
                }
            };
            List<String> syncTrace = new CopyOnWriteArrayList<>();
            CountDownLatch committed = new CountDownLatch(2);
            SignalClientEngine.LibSignalClientEngine engine = new SignalClientEngine.LibSignalClientEngine(store, mockCdn,
                event -> {
                    syncTrace.add(event);
                    if (event.equals("sync GROUPS COMMITTED")) committed.countDown();
                });
            try {
                int imported = engine.ingestSyncedGroupsBlob(acct, decoded.syncGroups().blob());
                assertEquals(1, imported);

                String g1ChatId = "group:" + Base64.getUrlEncoder().withoutPadding().encodeToString(groupOneId);
                String g2ChatId = "group:" + Base64.getUrlEncoder().withoutPadding().encodeToString(groupTwoId);
                String g3ChatId = "group:" + Base64.getUrlEncoder().withoutPadding().encodeToString(inactiveGroupId);

                SignalEncryptedStore.ChatRecord g1Chat = store.findChat(g1ChatId);
                assertNotNull(g1Chat);
                assertEquals("group", g1Chat.type());
                assertEquals("Alpha Builders", g1Chat.title());
                assertEquals(List.of(memberA.toString(), memberB.toString(), "+14155550113"), g1Chat.memberIds());
                assertEquals(3_600, g1Chat.disappearingSeconds());
                assertEquals(1, g1Chat.inboxPosition());

                assertNull(store.findChat(g2ChatId));

                assertNull(store.findChat(g3ChatId));

                SignalProtoWire.AttachmentPointer untrusted = new SignalProtoWire.AttachmentPointer(
                    0L, "untrusted-groups", 3, "application/octet-stream", encrypted.key(),
                    encrypted.plaintextSize(), encrypted.digest(), null, 0, 0, 0, null, 1_765_000_090_000L
                );
                engine.ingestDecodedContent(acct, groupsSyncContent(untrusted), null, null, "g-null", 1L);
                engine.ingestDecodedContent(acct, groupsSyncContent(untrusted), memberA.toString(), null, "g-foreign", 2L);
                assertEquals(List.of("sync GROUPS DECRYPTED", "sync GROUPS DECODED", "sync GROUPS COMMITTED"), syncTrace);
                syncTrace.clear();
                engine.ingestDecodedContent(acct, decoded, acct.aci(), null, "g-self", 3L);
                assertTrue(trustedDownloads.await(10, TimeUnit.SECONDS));
                assertTrue(committed.await(10, TimeUnit.SECONDS));
                assertEquals(List.of("sync GROUPS RECEIVED", "sync GROUPS DECRYPTED",
                    "sync GROUPS DECODED", "sync GROUPS COMMITTED"), syncTrace);
                assertEquals(List.of("groups-cdn-key-1", "groups-cdn-key-1"), List.copyOf(downloadedKeys));
                var replacement = new SignalEncryptedStore.AccountState(
                    acct.aci(), acct.pni(), acct.number(), acct.deviceId(), acct.deviceName(), "new link",
                    acct.profileKeyBase64(), acct.aciRegistrationId(), acct.pniRegistrationId(),
                    acct.aciIdentityKeyPairBase64(), acct.pniIdentityKeyPairBase64(), acct.lastSyncAt());
                store.saveAccount(replacement);
                assertEquals(0, store.upsertSyncedGroups(acct, parsed, 3));
                assertEquals(0, engine.ingestSyncedGroupsBlob(acct, untrusted));
                assertEquals("sync GROUPS STALE", syncTrace.get(syncTrace.size() - 1));
                assertEquals(2, downloadedKeys.size());
            } finally {
                engine.close();
            }
        } finally {
            deleteRecursively(tempDir);
        }
    }

    @Test
    public void coldEmptyConnectAndOnDemandSyncRequireALinkAndAnAuthenticatedConnection() throws Exception {
        Path tempDir = Files.createTempDirectory("signal-sync-guards-test");
        try {
            byte[] storeKey = new byte[32];
            Arrays.fill(storeKey, (byte) 0x41);
            SignalEncryptedStore store = new SignalEncryptedStore(
                tempDir.resolve("store.enc"),
                SignalEncryptedStore.aesGcmCipher(storeKey)
            );
            SignalAttachmentCdnClient unusedCdn = new SignalAttachmentCdnClient() {
                @Override public byte[] download(int cdnNumber, String cdnKey, long cdnId, int maxBytes) throws IOException {
                    throw new IOException("Unused in test");
                }

                @Override public UploadResult upload(UploadForm form, byte[] ciphertext) throws IOException {
                    throw new IOException("Unused in test");
                }
            };
            List<String> syncTrace = new CopyOnWriteArrayList<>();
            SignalClientEngine.LibSignalClientEngine engine = new SignalClientEngine.LibSignalClientEngine(store, unusedCdn, syncTrace::add);
            try {
                assertEquals(SignalDeviceSync.Result.NOT_LINKED, engine.prepareSync().dispatch(() -> true));

                SignalEncryptedStore.AccountState primary = new SignalEncryptedStore.AccountState(
                    "11111111-2222-4333-8444-555555555555",
                    null,
                    "+14155550199",
                    1,
                    "Primary Phone",
                    "pw",
                    null,
                    1001,
                    1002,
                    "YWJj",
                    null,
                    1_765_000_000_000L
                );
                store.saveAccount(primary);
                assertFalse(engine.shouldAutoSyncOnColdEmptyConnect(primary));
                var primaryResult = engine.prepareSync().dispatch(() -> true);
                assertEquals(SignalDeviceSync.Result.PRIMARY, primaryResult);
                assertFalse(primaryResult.body().getBoolean("requested"));

                SignalEncryptedStore.AccountState linked = new SignalEncryptedStore.AccountState(
                    "11111111-2222-4333-8444-555555555555",
                    null,
                    "+14155550199",
                    2,
                    "Alpha Phone",
                    "pw",
                    null,
                    1001,
                    1002,
                    "YWJj",
                    null,
                    1_765_000_000_000L
                );
                store.saveAccount(linked);
                assertTrue(engine.shouldAutoSyncOnColdEmptyConnect(linked));
                assertFalse(engine.shouldAutoSyncOnColdEmptyConnect(linked));
                assertEquals(SignalDeviceSync.Result.OFFLINE, engine.prepareSync().dispatch(() -> true));
                assertEquals(List.of("sync REQUEST NOT_LINKED", "sync REQUEST PRIMARY", "sync REQUEST OFFLINE"), syncTrace);
                engine.initialSyncFor(linked).run();
                assertEquals("sync REQUEST OFFLINE", syncTrace.get(syncTrace.size() - 1));
                assertTrue(engine.shouldAutoSyncOnColdEmptyConnect(linked));
                assertFalse(engine.shouldAutoSyncOnColdEmptyConnect(linked));
                var retiredInitial = engine.initialSyncFor(linked);
                var retired = engine.prepareSync();
                engine.disconnect(true);
                store.saveAccount(linked);
                assertTrue(engine.shouldAutoSyncOnColdEmptyConnect(linked));
                int before = syncTrace.size();
                retiredInitial.run();
                assertEquals(before, syncTrace.size());
                assertFalse(engine.shouldAutoSyncOnColdEmptyConnect(linked));
                assertEquals(SignalDeviceSync.Result.STALE, retired.dispatch(() -> true));
                assertEquals("sync REQUEST STALE", syncTrace.get(syncTrace.size() - 1));

                store.recordMessage(
                    "aaaaaaaa-1111-4222-8333-bbbbbbbbbbbb",
                    "direct",
                    "Alice",
                    "+14155550101",
                    "aaaaaaaa-1111-4222-8333-bbbbbbbbbbbb",
                    "m-1",
                    "aaaaaaaa-1111-4222-8333-bbbbbbbbbbbb",
                    "Alice",
                    "inbound",
                    "Hello",
                    1_765_000_010_000L,
                    false
                );
                SignalClientEngine.LibSignalClientEngine nonEmptyEngine = new SignalClientEngine.LibSignalClientEngine(store, unusedCdn);
                try {
                    assertFalse(nonEmptyEngine.shouldAutoSyncOnColdEmptyConnect(linked));
                } finally {
                    nonEmptyEngine.close();
                }
            } finally {
                engine.close();
            }
        } finally {
            deleteRecursively(tempDir);
        }
    }

    private static void deleteRecursively(Path dir) throws IOException {
        try (var walk = Files.walk(dir)) {
            walk.sorted((a, b) -> b.compareTo(a)).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                }
            });
        }
    }

    private static SignalProtoWire.DecodedContent groupsSyncContent(SignalProtoWire.AttachmentPointer pointer)
        throws Exception {
        ByteArrayOutputStream groupsProto = new ByteArrayOutputStream();
        writeBytes(groupsProto, 1, SignalProtoWire.encodeAttachmentPointer(pointer));
        ByteArrayOutputStream syncProto = new ByteArrayOutputStream();
        writeBytes(syncProto, 3, groupsProto.toByteArray());
        ByteArrayOutputStream contentProto = new ByteArrayOutputStream();
        writeBytes(contentProto, 2, syncProto.toByteArray());
        return SignalProtoWire.decodeContent(contentProto.toByteArray());
    }

    private static SignalProtoWire.DecodedContent contactsSyncContent(SignalProtoWire.AttachmentPointer pointer)
        throws Exception {
        ByteArrayOutputStream contactsProto = new ByteArrayOutputStream();
        writeBytes(contactsProto, 1, SignalProtoWire.encodeAttachmentPointer(pointer));
        writeVarint(contactsProto, 2, 1L);
        ByteArrayOutputStream syncProto = new ByteArrayOutputStream();
        writeBytes(syncProto, 2, contactsProto.toByteArray());
        ByteArrayOutputStream contentProto = new ByteArrayOutputStream();
        writeBytes(contentProto, 2, syncProto.toByteArray());
        return SignalProtoWire.decodeContent(contentProto.toByteArray());
    }

    private static Map<Integer, Object> parseRawFields(byte[] buf) throws IOException {
        Map<Integer, Object> fields = new LinkedHashMap<>();
        int[] pos = new int[] { 0 };
        while (pos[0] < buf.length) {
            int tag = (int) readRawVarint(buf, pos);
            int field = tag >>> 3;
            int wire = tag & 0x07;
            if (wire == 0) {
                fields.put(field, readRawVarint(buf, pos));
            } else if (wire == 2) {
                int len = (int) readRawVarint(buf, pos);
                byte[] slice = Arrays.copyOfRange(buf, pos[0], pos[0] + len);
                pos[0] += len;
                fields.put(field, slice);
            } else if (wire == 1) {
                pos[0] += 8;
            } else if (wire == 5) {
                pos[0] += 4;
            } else {
                throw new IOException("Unexpected wire type: " + wire);
            }
        }
        return fields;
    }

    private static long readRawVarint(byte[] buf, int[] pos) throws IOException {
        long result = 0L;
        int shift = 0;
        while (pos[0] < buf.length && shift < 64) {
            int b = buf[pos[0]++] & 0xff;
            result |= (long) (b & 0x7f) << shift;
            if ((b & 0x80) == 0) {
                return result;
            }
            shift += 7;
        }
        throw new IOException("Malformed varint");
    }

    private static byte[] uuidBytes(UUID uuid) {
        ByteBuffer buf = ByteBuffer.allocate(16);
        buf.putLong(uuid.getMostSignificantBits());
        buf.putLong(uuid.getLeastSignificantBits());
        return buf.array();
    }

    private static void writeVarint(ByteArrayOutputStream out, int field, long value) {
        writeRawVarint(out, ((long) field << 3));
        writeRawVarint(out, value);
    }

    private static void writeString(ByteArrayOutputStream out, int field, String value) {
        writeBytes(out, field, value.getBytes(StandardCharsets.UTF_8));
    }

    private static void writeBytes(ByteArrayOutputStream out, int field, byte[] value) {
        writeRawVarint(out, ((long) field << 3) | 2L);
        writeRawVarint(out, value.length);
        out.write(value, 0, value.length);
    }

    private static void writeRawVarint(ByteArrayOutputStream out, long value) {
        long cur = value;
        while ((cur & ~0x7fL) != 0L) {
            out.write((int) ((cur & 0x7fL) | 0x80L));
            cur >>>= 7;
        }
        out.write((int) cur);
    }
}
