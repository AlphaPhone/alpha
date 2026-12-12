package ai.alphacompute.alphaphone.signal;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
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
            SignalProtoWire.SYNC_REQUEST_GROUPS,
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
                SignalProtoWire.SYNC_REQUEST_GROUPS,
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

    @Test
    public void decodeSyncContactsBlobAndIngestBoundedContactDetailsStream() throws Exception {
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
        writeBytes(aliceEntry, 13, uuidBytes(aliceUuid));

        ByteArrayOutputStream bobEntry = new ByteArrayOutputStream();
        writeString(bobEntry, 1, "+14155550102");
        writeString(bobEntry, 2, "Bob Builder");
        writeVarint(bobEntry, 7, 1L);
        writeString(bobEntry, 9, bobUuid.toString());

        ByteArrayOutputStream charlieEntry = new ByteArrayOutputStream();
        writeString(charlieEntry, 1, "+14155550103");
        writeString(charlieEntry, 2, "Charlie");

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

        stream.write(new byte[16]);

        byte[] rawStream = stream.toByteArray();
        List<SignalProtoWire.ContactDetails> allParsed = SignalProtoWire.decodeContactDetailsStream(rawStream, 10);
        assertEquals(3, allParsed.size());
        assertEquals(aliceUuid.toString(), allParsed.get(0).aci());
        assertEquals("+14155550101", allParsed.get(0).number());
        assertEquals("Alice Cooper", allParsed.get(0).name());
        assertEquals(604_800, allParsed.get(0).expireTimer());
        assertFalse(allParsed.get(0).blocked());

        assertEquals(bobUuid.toString(), allParsed.get(1).aci());
        assertEquals("Bob Builder", allParsed.get(1).name());
        assertTrue(allParsed.get(1).blocked());

        assertNull(allParsed.get(2).aci());
        assertEquals("+14155550103", allParsed.get(2).number());
        assertEquals("Charlie", allParsed.get(2).name());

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
                "eeeeeeee-1111-4222-8333-ffffffffffff",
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
            SignalAttachmentCdnClient mockCdn = new SignalAttachmentCdnClient() {
                @Override public byte[] download(int cdnNumber, String cdnKey, long cdnId, int maxBytes) {
                    downloadedKeys.add(cdnKey);
                    if ("contacts-cdn-key-1".equals(cdnKey)) trustedDownloads.countDown();
                    return encrypted.ciphertext();
                }

                @Override public UploadResult upload(UploadForm form, byte[] ciphertext) throws IOException {
                    throw new IOException("Unused in test");
                }
            };
            SignalClientEngine.LibSignalClientEngine engine = new SignalClientEngine.LibSignalClientEngine(store, mockCdn);
            try {
                int imported = engine.ingestSyncedContactsBlob(acct, decoded.syncContacts().blob());
                assertEquals(1, imported);

                SignalEncryptedStore.ChatRecord aliceChat = store.findChat(aliceUuid.toString());
                assertNotNull(aliceChat);
                assertEquals("Alice Cooper", aliceChat.title());
                assertEquals("+14155550101", aliceChat.number());
                assertEquals("Existing thread", aliceChat.lastMessage());
                assertEquals(1, aliceChat.unreadCount());
                assertEquals(604_800, aliceChat.disappearingSeconds());

                assertNull(store.findChat(bobUuid.toString()));
                assertNull(store.findChat("+14155550103"));
                List<SignalEncryptedStore.ChatRecord> listed = store.listChats(200);
                assertEquals(1, listed.size());
                for (SignalEncryptedStore.ChatRecord chat : listed) {
                    assertNotNull(chat.lastMessage());
                    assertTrue(chat.lastMessageAt() > 0L);
                }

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

                SignalProtoWire.AttachmentPointer untrusted = new SignalProtoWire.AttachmentPointer(
                    0L, "untrusted-contacts", 3, "application/octet-stream", encrypted.key(),
                    encrypted.plaintextSize(), encrypted.digest(), null, 0, 0, 0, null, 1_765_000_080_000L
                );
                engine.ingestDecodedContent(acct, contactsSyncContent(untrusted), null, null, "m-null", 1L);
                engine.ingestDecodedContent(acct, contactsSyncContent(untrusted), bobUuid.toString(), null, "m-foreign", 2L);
                engine.ingestDecodedContent(acct, decoded, acct.aci(), null, "m-self", 3L);
                assertTrue(trustedDownloads.await(10, TimeUnit.SECONDS));
                assertEquals(List.of("contacts-cdn-key-1", "contacts-cdn-key-1"), List.copyOf(downloadedKeys));
                var replacement = new SignalEncryptedStore.AccountState(
                    acct.aci(), acct.pni(), acct.number(), acct.deviceId(), acct.deviceName(), "new link",
                    acct.profileKeyBase64(), acct.aciRegistrationId(), acct.pniRegistrationId(),
                    acct.aciIdentityKeyPairBase64(), acct.pniIdentityKeyPairBase64(), acct.lastSyncAt());
                store.saveAccount(replacement);
                assertFalse(store.matchesLinkedDevice(acct));
                assertEquals(0, store.upsertSyncedContacts(acct, List.of(
                    new SignalProtoWire.ContactDetails(aliceUuid.toString(), null, "Stale name", 0, true)), 1));
                assertEquals(0, engine.ingestSyncedContactsBlob(acct, untrusted));
                assertEquals("Alice Cooper", store.findChat(aliceUuid.toString()).title());
                assertEquals(2, downloadedKeys.size());
            } finally {
                engine.close();
            }
        } finally {
            try (var walk = Files.walk(tempDir)) {
                walk.sorted((a, b) -> b.compareTo(a)).forEach(path -> {
                    try {
                        Files.deleteIfExists(path);
                    } catch (IOException ignored) {
                    }
                });
            }
        }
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
