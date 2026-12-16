package ai.alphacompute.alphaphone.signal;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class SignalAttachmentMediaTest {
    private Path tempDir;
    private SignalEncryptedStore store;

    @Before
    public void setUp() throws Exception {
        tempDir = Files.createTempDirectory("alpha-signal-media-test");
        store = openStore();
    }

    private SignalEncryptedStore openStore() throws Exception {
        byte[] key32 = new byte[32];
        for (int i = 0; i < 32; i++) {
            key32[i] = (byte) (i + 31);
        }
        return new SignalEncryptedStore(tempDir.resolve("store.enc"), SignalEncryptedStore.aesGcmCipher(key32));
    }

    @After
    public void tearDown() throws Exception {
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
    public void attachmentCryptoRoundTripRejectsTamperedDigestMacPaddingAndOversize() throws Exception {
        int[] lengths = new int[] { 1, 15, 16, 17, 32, 4_096 };
        for (int len : lengths) {
            byte[] plain = new byte[len];
            for (int i = 0; i < len; i++) {
                plain[i] = (byte) ((i * 7 + len) & 0xff);
            }
            SignalAttachmentCrypto.EncryptedAttachment enc = SignalAttachmentCrypto.encrypt(plain);
            assertEquals(SignalAttachmentCrypto.KEY_BYTES, enc.key().length);
            assertEquals(SignalAttachmentCrypto.DIGEST_BYTES, enc.digest().length);
            assertEquals(len, enc.plaintextSize());
            assertTrue(enc.ciphertext().length >= SignalAttachmentCrypto.IV_BYTES + 16 + SignalAttachmentCrypto.MAC_BYTES);

            byte[] decrypted = SignalAttachmentCrypto.decrypt(enc.ciphertext(), enc.key(), enc.digest(), len);
            assertArrayEquals(plain, decrypted);
        }

        byte[] sample = "Confidential Alpha Signal photo bytes".getBytes(StandardCharsets.UTF_8);
        SignalAttachmentCrypto.EncryptedAttachment enc = SignalAttachmentCrypto.encrypt(sample);

        byte[] tamperedCiphertext = Arrays.copyOf(enc.ciphertext(), enc.ciphertext().length);
        tamperedCiphertext[20] ^= 0x01;
        try {
            SignalAttachmentCrypto.decrypt(tamperedCiphertext, enc.key(), enc.digest(), sample.length);
            fail("Expected GeneralSecurityException on bad SHA-256 digest");
        } catch (GeneralSecurityException expected) {
            assertTrue(expected.getMessage().contains("digest"));
        }

        byte[] tamperedDigestMatch = SignalAttachmentCrypto.sha256(tamperedCiphertext);
        try {
            SignalAttachmentCrypto.decrypt(tamperedCiphertext, enc.key(), tamperedDigestMatch, sample.length);
            fail("Expected GeneralSecurityException on bad HMAC-SHA256");
        } catch (GeneralSecurityException expected) {
            assertTrue(expected.getMessage().contains("HMAC"));
        }

        byte[] tamperedIv = Arrays.copyOf(enc.ciphertext(), enc.ciphertext().length);
        tamperedIv[0] ^= 0x80;
        try {
            SignalAttachmentCrypto.decrypt(tamperedIv, enc.key(), SignalAttachmentCrypto.sha256(tamperedIv), sample.length);
            fail("Expected GeneralSecurityException on tampered IV");
        } catch (GeneralSecurityException expected) {
            assertTrue(expected.getMessage().contains("HMAC"));
        }

        byte[] tamperedMac = Arrays.copyOf(enc.ciphertext(), enc.ciphertext().length);
        tamperedMac[tamperedMac.length - 1] ^= 0x04;
        try {
            SignalAttachmentCrypto.decrypt(tamperedMac, enc.key(), SignalAttachmentCrypto.sha256(tamperedMac), sample.length);
            fail("Expected GeneralSecurityException on tampered MAC");
        } catch (GeneralSecurityException expected) {
            assertTrue(expected.getMessage().contains("HMAC"));
        }

        byte[] wrongKey = Arrays.copyOf(enc.key(), enc.key().length);
        wrongKey[40] ^= 0x01;
        try {
            SignalAttachmentCrypto.decrypt(enc.ciphertext(), wrongKey, enc.digest(), sample.length);
            fail("Expected GeneralSecurityException on wrong key");
        } catch (GeneralSecurityException expected) {
        }

        byte[] truncated = Arrays.copyOf(enc.ciphertext(), 40);
        try {
            SignalAttachmentCrypto.decrypt(truncated, enc.key(), SignalAttachmentCrypto.sha256(truncated), sample.length);
            fail("Expected GeneralSecurityException on truncated ciphertext");
        } catch (GeneralSecurityException expected) {
        }

        try {
            SignalAttachmentCrypto.encrypt(new byte[SignalAttachmentCrypto.MAX_MESSAGE_UPLOAD_PLAINTEXT_BYTES + 1]);
            fail("Expected IllegalArgumentException for oversized upload");
        } catch (IllegalArgumentException expected) {
        }

        byte[] paddedPlain = new byte[sample.length + 12];
        System.arraycopy(sample, 0, paddedPlain, 0, sample.length);
        byte[] key64 = new byte[64];
        Arrays.fill(key64, (byte) 0x33);
        byte[] iv16 = new byte[16];
        Arrays.fill(iv16, (byte) 0x44);
        SignalAttachmentCrypto.EncryptedAttachment zeroPaddedEnc = SignalAttachmentCrypto.encrypt(paddedPlain, key64, iv16);
        assertArrayEquals(
            sample,
            SignalAttachmentCrypto.decrypt(zeroPaddedEnc.ciphertext(), key64, zeroPaddedEnc.digest(), sample.length)
        );

        paddedPlain[paddedPlain.length - 1] = 0x09;
        SignalAttachmentCrypto.EncryptedAttachment nonZeroTail = SignalAttachmentCrypto.encrypt(paddedPlain, key64, iv16);
        try {
            SignalAttachmentCrypto.decrypt(nonZeroTail.ciphertext(), key64, nonZeroTail.digest(), sample.length);
            fail("Expected GeneralSecurityException for non-zero trailing bytes");
        } catch (GeneralSecurityException expected) {
        }

        assertTrue(SignalAttachmentCrypto.isValidAttachmentId("att_abc123-XYZ"));
        assertFalse(SignalAttachmentCrypto.isValidAttachmentId("../secret"));
        assertFalse(SignalAttachmentCrypto.isValidAttachmentId("a/b"));
        assertFalse(SignalAttachmentCrypto.isValidAttachmentId(""));
        assertFalse(SignalAttachmentCrypto.isValidAttachmentId("bad$id"));
    }

    @Test
    public void attachmentPointerProtoRoundTripsCdn3CdnKeyLegacyCdnIdAndSyncSent() throws Exception {
        byte[] key64 = new byte[64];
        for (int i = 0; i < 64; i++) key64[i] = (byte) (i + 1);
        byte[] digest32 = new byte[32];
        for (int i = 0; i < 32; i++) digest32[i] = (byte) (0xa0 + i);

        SignalProtoWire.AttachmentPointer cdn3Photo = new SignalProtoWire.AttachmentPointer(
            0L,
            "cdn3-object-key-xyz",
            3,
            "image/jpeg",
            key64,
            12_345,
            digest32,
            "sunset.jpg",
            0,
            1920,
            1080,
            "Golden hour",
            1_765_000_000_000L
        );
        SignalProtoWire.AttachmentPointer cdn2File = new SignalProtoWire.AttachmentPointer(
            987_654_321L,
            null,
            2,
            "application/pdf",
            key64,
            54_321,
            digest32,
            "spec.pdf",
            1,
            0,
            0,
            null,
            1_765_000_001_000L
        );

        byte[] dataContent = SignalProtoWire.encodeDataContent(
            null,
            1_765_000_100_000L,
            List.of(cdn3Photo, cdn2File)
        );
        SignalProtoWire.DecodedContent decoded = SignalProtoWire.decodeContent(dataContent);
        assertNotNull(decoded.dataMessage());
        assertNull(decoded.dataMessage().body());
        assertEquals(2, decoded.dataMessage().attachments().size());

        SignalProtoWire.AttachmentPointer outPhoto = decoded.dataMessage().attachments().get(0);
        assertEquals("cdn3-object-key-xyz", outPhoto.cdnKey());
        assertEquals(3, outPhoto.cdnNumber());
        assertEquals("image/jpeg", outPhoto.contentType());
        assertArrayEquals(key64, outPhoto.key());
        assertEquals(12_345, outPhoto.size());
        assertArrayEquals(digest32, outPhoto.digest());
        assertEquals("sunset.jpg", outPhoto.fileName());
        assertEquals(1920, outPhoto.width());
        assertEquals(1080, outPhoto.height());
        assertEquals("Golden hour", outPhoto.caption());
        assertEquals(1_765_000_000_000L, outPhoto.uploadTimestamp());

        SignalProtoWire.AttachmentPointer outFile = decoded.dataMessage().attachments().get(1);
        assertEquals(987_654_321L, outFile.cdnId());
        assertNull(outFile.cdnKey());
        assertEquals(2, outFile.cdnNumber());
        assertEquals("application/pdf", outFile.contentType());
        assertEquals("spec.pdf", outFile.fileName());
        assertEquals(1, outFile.flags());

        byte[] syncContent = SignalProtoWire.encodeSyncSentContent(
            "peer-aci-99",
            "+14155550177",
            "Sent doc",
            1_765_000_200_000L,
            List.of(cdn2File)
        );
        SignalProtoWire.DecodedContent decodedSync = SignalProtoWire.decodeContent(syncContent);
        assertNotNull(decodedSync.syncSentMessage());
        assertEquals("Sent doc", decodedSync.syncSentMessage().message().body());
        assertEquals(1, decodedSync.syncSentMessage().message().attachments().size());
        assertEquals(987_654_321L, decodedSync.syncSentMessage().message().attachments().get(0).cdnId());
    }

    @Test
    public void encryptedStoreProtectsAttachmentBlobsAndKeysAndWipesAll() throws Exception {
        byte[] key32 = new byte[32];
        Arrays.fill(key32, (byte) 0x42);
        Path storePath = tempDir.resolve("media-store.enc");
        SignalEncryptedStore writer = new SignalEncryptedStore(storePath, SignalEncryptedStore.aesGcmCipher(key32));

        String secretPayload = "PRIVATE-SIGNAL-ATTACHMENT-BYTES-998877";
        byte[] rawBytes = secretPayload.getBytes(StandardCharsets.UTF_8);
        String keyB64 = Base64.getEncoder().encodeToString(new byte[64]);
        String digestB64 = Base64.getEncoder().encodeToString(SignalAttachmentCrypto.sha256(rawBytes));

        SignalEncryptedStore.AttachmentRecord att = new SignalEncryptedStore.AttachmentRecord(
            "att_store_001",
            "application/pdf",
            "board-deck.pdf",
            rawBytes.length,
            0,
            0,
            "Q4 summary",
            3,
            "cdn3-secret-key",
            0L,
            keyB64,
            digestB64,
            1_765_000_000_000L,
            false
        );
        JSONObject withoutVoiceNote = att.toStorageJson();
        withoutVoiceNote.remove("voiceNote");
        assertFalse(SignalEncryptedStore.AttachmentRecord.fromStorageJson(withoutVoiceNote).voiceNote());
        writer.putAttachmentBlob(att.id(), rawBytes);
        SignalEncryptedStore.MessageRecord saved = writer.recordMessage(
            "alice-aci",
            "direct",
            "Alice",
            "+14155550100",
            "alice-aci",
            "msg-att-1",
            "alice-aci",
            "Alice",
            "inbound",
            "",
            1_765_000_010_000L,
            false,
            List.of(att)
        );

        Path blobFile = tempDir.resolve("attachments").resolve("att_store_001.enc");
        assertTrue(Files.isRegularFile(blobFile));
        String blobDisk = new String(Files.readAllBytes(blobFile), StandardCharsets.ISO_8859_1);
        assertFalse(blobDisk.contains(secretPayload));
        String storeDisk = new String(Files.readAllBytes(storePath), StandardCharsets.ISO_8859_1);
        assertFalse(storeDisk.contains("board-deck.pdf"));
        assertFalse(storeDisk.contains("cdn3-secret-key"));

        JSONObject publicJson = writer.toPublicMessageJson(saved);
        JSONObject pubAtt = publicJson.getJSONArray("attachments").getJSONObject(0);
        assertEquals("att_store_001", pubAtt.getString("id"));
        assertEquals("board-deck.pdf", pubAtt.getString("fileName"));
        assertTrue(pubAtt.getBoolean("cached"));
        assertFalse(pubAtt.has("keyBase64"));
        assertFalse(pubAtt.has("digestBase64"));
        assertFalse(pubAtt.has("cdnKey"));

        assertEquals("[File: board-deck.pdf]", writer.listChats(10).get(0).lastMessage());
        assertEquals(1, writer.searchMessages("board-deck", 10).size());
        assertEquals(1, writer.searchMessages("Q4 summary", 10).size());

        SignalEncryptedStore reader = new SignalEncryptedStore(storePath, SignalEncryptedStore.aesGcmCipher(key32));
        SignalEncryptedStore.AttachmentRecord reloadedAtt = reader.findAttachment("att_store_001");
        assertNotNull(reloadedAtt);
        assertEquals(keyB64, reloadedAtt.keyBase64());
        assertArrayEquals(rawBytes, reader.getAttachmentBlob("att_store_001"));

        reader.wipe();
        assertNull(reader.findAttachment("att_store_001"));
        assertFalse(Files.exists(storePath));
        assertFalse(Files.exists(blobFile));
    }

    @Test
    public void cdnClientValidatesHostsBoundsAndUploadForms() throws Exception {
        assertEquals(
            "https://cdn3.signal.org/attachments/obj-key-1",
            SignalAttachmentCdnClient.HttpSignalAttachmentCdnClient.buildDownloadUrl(3, "obj-key-1", 0L)
        );
        assertEquals(
            "https://cdn3.signal.org/attachments/obj%20key%2B1",
            SignalAttachmentCdnClient.HttpSignalAttachmentCdnClient.buildDownloadUrl(3, "obj key+1", 0L)
        );
        assertEquals(
            "https://cdn2.signal.org/attachments/445566",
            SignalAttachmentCdnClient.HttpSignalAttachmentCdnClient.buildDownloadUrl(2, null, 445566L)
        );

        try {
            SignalAttachmentCdnClient.HttpSignalAttachmentCdnClient.buildDownloadUrl(3, "../escape", 0L);
            fail("Expected IOException for traversal cdnKey");
        } catch (IOException expected) {
        }

        SignalAttachmentCdnClient.HttpSignalAttachmentCdnClient.validateAllowedCdnUrl("https://cdn3.signal.org/attachments/abc");
        for (String rejected : new String[] {
            "http://cdn3.signal.org/attachments/abc",
            "https://evil.example/attachments/abc",
            "https://user:pass@cdn3.signal.org/attachments/abc"
        }) {
            try {
                SignalAttachmentCdnClient.HttpSignalAttachmentCdnClient.validateAllowedCdnUrl(rejected);
                fail("Expected IOException for " + rejected);
            } catch (IOException expected) {
            }
        }

        byte[] exact = SignalAttachmentCdnClient.HttpSignalAttachmentCdnClient.readBounded(
            new ByteArrayInputStream(new byte[64]),
            64
        );
        assertEquals(64, exact.length);
        try {
            SignalAttachmentCdnClient.HttpSignalAttachmentCdnClient.readBounded(
                new ByteArrayInputStream(new byte[65]),
                64
            );
            fail("Expected IOException when stream exceeds cap");
        } catch (IOException expected) {
        }

        SignalAttachmentCdnClient.UploadForm v4 = SignalAttachmentCdnClient.parseUploadForm(
            3,
            new JSONObject()
                .put("cdn", 3)
                .put("key", "cdn3-k-1")
                .put("signedUploadLocation", "https://cdn3.signal.org/upload/1")
                .put("headers", new JSONObject().put("Authorization", "Bearer upload-tok"))
        );
        assertEquals(3, v4.cdnNumber());
        assertEquals("cdn3-k-1", v4.cdnKey());
        assertEquals("https://cdn3.signal.org/upload/1", v4.signedUploadLocation());
        assertEquals("Bearer upload-tok", v4.headers().get("Authorization"));
    }

    @Test
    public void cdnClientCreatesResumableUploadThenSendsCiphertextOnCdn3AndCdn2() throws Exception {
        byte[] ciphertext = "encrypted-attachment-bytes".getBytes(StandardCharsets.UTF_8);
        List<FakeCdnConnection> cdn3 = new java.util.ArrayList<>();
        SignalAttachmentCdnClient.UploadResult uploaded3 = new SignalAttachmentCdnClient.HttpSignalAttachmentCdnClient(
            url -> FakeCdnConnection.record(cdn3, url, cdn3.isEmpty() ? 201 : 204, "/upload/attachments/tus-42")
        ).upload(
            SignalAttachmentCdnClient.parseUploadForm(
                3,
                new JSONObject()
                    .put("cdn", 3)
                    .put("key", "cdn3-key")
                    .put("signedUploadLocation", "https://cdn3.signal.org/upload/attachments")
                    .put("headers", new JSONObject().put("Authorization", "Basic upload-tok"))
            ),
            ciphertext
        );
        assertEquals(List.of(
            "POST https://cdn3.signal.org/upload/attachments Basic upload-tok 1.0.0 " + ciphertext.length + " null",
            "PATCH https://cdn3.signal.org/upload/attachments/tus-42 Basic upload-tok 1.0.0 null 0"
        ), FakeCdnConnection.summaries(cdn3, "Authorization", "Tus-Resumable", "Upload-Length", "Upload-Offset"));
        assertEquals(
            "filename " + Base64.getEncoder().encodeToString("cdn3-key".getBytes(StandardCharsets.UTF_8)),
            cdn3.get(0).getRequestProperty("Upload-Metadata")
        );
        assertArrayEquals(ciphertext, cdn3.get(1).sent.toByteArray());
        assertEquals("cdn3-key", uploaded3.cdnKey());
        assertEquals(3, uploaded3.cdnNumber());

        List<FakeCdnConnection> cdn2 = new java.util.ArrayList<>();
        SignalAttachmentCdnClient.UploadForm gcsForm = SignalAttachmentCdnClient.parseUploadForm(
            2,
            new JSONObject()
                .put("cdn", 2)
                .put("key", "cdn2-key")
                .put("signedUploadLocation", "https://storage.googleapis.com/signal-cdn2/attachments/cdn2-key?X-Goog-Signature=s")
                .put("headers", new JSONObject().put("x-goog-resumable", "start"))
        );
        new SignalAttachmentCdnClient.HttpSignalAttachmentCdnClient(
            url -> FakeCdnConnection.record(
                cdn2,
                url,
                cdn2.isEmpty() ? 201 : 200,
                "https://storage.googleapis.com/signal-cdn2/attachments/cdn2-key?upload_id=u1"
            )
        ).upload(gcsForm, ciphertext);
        assertEquals(List.of(
            "POST https://storage.googleapis.com/signal-cdn2/attachments/cdn2-key?X-Goog-Signature=s start null",
            "PUT https://storage.googleapis.com/signal-cdn2/attachments/cdn2-key?upload_id=u1 null bytes 0-"
                + (ciphertext.length - 1) + "/" + ciphertext.length
        ), FakeCdnConnection.summaries(cdn2, "x-goog-resumable", "Content-Range"));
        assertArrayEquals(ciphertext, cdn2.get(1).sent.toByteArray());

        List<FakeCdnConnection> hijacked = new java.util.ArrayList<>();
        try {
            new SignalAttachmentCdnClient.HttpSignalAttachmentCdnClient(
                url -> FakeCdnConnection.record(hijacked, url, 201, "https://evil.example/upload")
            ).upload(gcsForm, ciphertext);
            fail("Expected IOException for a Location outside the Signal upload hosts");
        } catch (IOException expected) {
        }
        assertEquals(1, hijacked.size());

        try {
            SignalAttachmentCdnClient.parseUploadForm(
                0,
                new JSONObject().put("key", "stored").put("policy", "p").put("signature", "s")
            );
            fail("Expected IOException for a form without a resumable upload location");
        } catch (IOException expected) {
        }
    }

    private void saveLinkedAccount() throws Exception {
        store.saveAccount(new SignalEncryptedStore.AccountState(
            "11111111-1111-4111-8111-111111111111",
            null,
            "+14155550199",
            2,
            "Alpha Phone",
            "pass-1",
            null,
            1001,
            1002,
            "ZmFrZS1pZGVudGl0eQ==",
            null,
            1_765_000_000_000L
        ));
    }

    @Test
    public void voiceNoteFlagSurvivesWireIngestAndEncryptedHistoryWithoutMarkingOrdinaryAudio() throws Exception {
        saveLinkedAccount();
        SignalClientEngine.LibSignalClientEngine engine =
            new SignalClientEngine.LibSignalClientEngine(store, new InMemoryCdnClient());
        try {
            byte[] data = "test-audio".getBytes(StandardCharsets.UTF_8);
            List<SignalClientEngine.OutboundAttachment> items = List.of(
                new SignalClientEngine.OutboundAttachment("audio/ogg", "note.ogg", data, 0, 0, null, true),
                new SignalClientEngine.OutboundAttachment("audio/ogg", "clip.ogg", data, 0, 0, null, false)
            );
            var keys = List.of("note", "clip").iterator();
            var uploaded = engine.prepareAndUploadAttachments(items, () -> new SignalAttachmentCdnClient.UploadForm(
                3, keys.next(), 0L, "https://cdn3.signal.org/upload/mock", Map.of()
            ));
            assertTrue(uploaded.records().get(0).voiceNote());
            assertFalse(uploaded.records().get(1).voiceNote());
            long time = 1_765_000_500_000L;
            var decoded = SignalProtoWire.decodeContent(SignalProtoWire.encodeDataContent(null, time, uploaded.pointers()));
            assertEquals(1, decoded.dataMessage().attachments().get(0).flags());
            assertEquals(0, decoded.dataMessage().attachments().get(1).flags());
            String sender = "22222222-2222-4222-8222-222222222222";
            engine.ingestDecodedContent(store.account(), decoded, sender, "+14155550122", "srv-guid-voice", time);
            JSONArray received = engine.listMessages(sender, 10, 0L)
                .getJSONArray("messages").getJSONObject(0).getJSONArray("attachments");
            assertTrue(received.getJSONObject(0).getBoolean("voiceNote"));
            assertFalse(received.getJSONObject(1).getBoolean("voiceNote"));
            SignalEncryptedStore reopened = openStore();
            assertTrue(reopened.findAttachment(received.getJSONObject(0).getString("id")).voiceNote());
            assertFalse(reopened.findAttachment(received.getJSONObject(1).getString("id")).voiceNote());
            assertEquals("[Voice message]", reopened.listChats(1).get(0).lastMessage());
        } finally {
            engine.close();
        }
    }

    @Test
    public void engineMockCdnUploadIngestVerifiedDownloadAndTamperRejection() throws Exception {
        saveLinkedAccount();
        InMemoryCdnClient mockCdn = new InMemoryCdnClient();
        SignalClientEngine.LibSignalClientEngine engine = new SignalClientEngine.LibSignalClientEngine(store, mockCdn);
        try {
            byte[] photoPlain = "PNG-BINARY-SAMPLE-PHOTO-PAYLOAD".getBytes(StandardCharsets.UTF_8);
            SignalClientEngine.OutboundAttachment outbound = new SignalClientEngine.OutboundAttachment(
                "image/png",
                "alpha-capture.png",
                photoPlain,
                800,
                600,
                "View from lab",
                false
            );

            SignalClientEngine.LibSignalClientEngine.UploadedAttachmentBundle uploaded = engine.prepareAndUploadAttachments(
                List.of(outbound),
                () -> new SignalAttachmentCdnClient.UploadForm(
                    3,
                    "mock-cdn3-key-1",
                    0L,
                    "https://cdn3.signal.org/upload/mock-1",
                    Map.of()
                )
            );
            assertEquals(1, uploaded.pointers().size());
            assertEquals(1, mockCdn.blobsByKey.size());
            byte[] cdnCiphertext = mockCdn.blobsByKey.get("3:mock-cdn3-key-1");
            assertNotNull(cdnCiphertext);
            assertFalse(new String(cdnCiphertext, StandardCharsets.ISO_8859_1).contains("PNG-BINARY-SAMPLE"));

            byte[] wireContent = SignalProtoWire.encodeDataContent(null, 1_765_000_500_000L, uploaded.pointers());
            SignalProtoWire.DecodedContent decoded = SignalProtoWire.decodeContent(wireContent);
            engine.ingestDecodedContent(
                store.account(),
                decoded,
                "22222222-2222-4222-8222-222222222222",
                "+14155550122",
                "srv-guid-media-1",
                1_765_000_500_000L
            );

            JSONObject history = engine.listMessages("22222222-2222-4222-8222-222222222222", 10, 0L);
            JSONObject msgJson = history.getJSONArray("messages").getJSONObject(0);
            JSONObject attMeta = msgJson.getJSONArray("attachments").getJSONObject(0);
            String attId = attMeta.getString("id");
            assertFalse(attMeta.getBoolean("cached"));
            assertEquals("image/png", attMeta.getString("contentType"));
            assertEquals("alpha-capture.png", attMeta.getString("fileName"));

            JSONObject fetched = engine.getAttachment(attId);
            assertTrue(fetched.getBoolean("ok"));
            assertTrue(fetched.getJSONObject("attachment").getBoolean("cached"));
            assertArrayEquals(photoPlain, Base64.getDecoder().decode(fetched.getString("dataBase64")));
            assertEquals(1, mockCdn.downloadCalls);

            JSONObject fetchedAgain = engine.getAttachment(attId);
            assertArrayEquals(photoPlain, Base64.getDecoder().decode(fetchedAgain.getString("dataBase64")));
            assertEquals(1, mockCdn.downloadCalls);

            byte[] badBlob = Arrays.copyOf(cdnCiphertext, cdnCiphertext.length);
            badBlob[18] ^= 0x55;
            mockCdn.blobsByKey.put("3:mock-cdn3-tampered", badBlob);
            SignalProtoWire.AttachmentPointer tamperedPtr = new SignalProtoWire.AttachmentPointer(
                0L,
                "mock-cdn3-tampered",
                3,
                "image/png",
                uploaded.pointers().get(0).key(),
                photoPlain.length,
                uploaded.pointers().get(0).digest(),
                "tampered.png",
                0,
                100,
                100,
                null,
                1_765_000_600_000L
            );
            engine.ingestDecodedContent(
                store.account(),
                SignalProtoWire.decodeContent(SignalProtoWire.encodeDataContent(null, 1_765_000_600_000L, List.of(tamperedPtr))),
                "22222222-2222-4222-8222-222222222222",
                "+14155550122",
                "srv-guid-media-tampered",
                1_765_000_600_000L
            );
            JSONArray allMsgs = engine.listMessages("22222222-2222-4222-8222-222222222222", 10, 0L).getJSONArray("messages");
            String tamperedId = allMsgs.getJSONObject(1).getJSONArray("attachments").getJSONObject(0).getString("id");
            try {
                engine.getAttachment(tamperedId);
                fail("Expected BridgeException on tampered CDN blob");
            } catch (SignalClientEngine.BridgeException expected) {
                assertEquals(502, expected.statusCode);
                assertEquals("ATTACHMENT_DECRYPT_FAILED", expected.code);
            }
            assertFalse(store.hasAttachmentBlob(tamperedId));
        } finally {
            engine.close();
        }
    }

    @Test
    public void bridgePreservesExplicitVoiceNoteAndRejectsNonAudioOrMistypedVoiceFlags() throws Exception {
        AlphaSignalBridge bridge = new AlphaSignalBridge(new FakeMediaBackend(store));
        try {
            AlphaSignalBridge.Session session = bridge.startSession();
            String host = "127.0.0.1:" + session.port();
            String auth = "Bearer " + session.bearerToken();
            JSONObject audio = new JSONObject()
                .put("contentType", "audio/aac")
                .put("voiceNote", "true")
                .put("dataBase64", "YWJj");
            JSONObject request = new JSONObject().put("chatId", "alice-aci").put("attachments", new JSONArray().put(audio));
            assertEquals(400, sendRaw(session.port(), buildHttp("POST", "/send-media", host, auth, null, request.toString())).status);
            audio.put("voiceNote", true).put("contentType", "image/png");
            assertEquals(400, sendRaw(session.port(), buildHttp("POST", "/send-media", host, auth, null, request.toString())).status);
            audio.put("contentType", "audio/aac");
            RawReply reply = sendRaw(session.port(), buildHttp("POST", "/send-media", host, auth, null, request.toString()));
            assertEquals(200, reply.status);
            JSONObject attachment = new JSONObject(reply.body).getJSONObject("message").getJSONArray("attachments").getJSONObject(0);
            assertTrue(attachment.getBoolean("voiceNote"));
        } finally {
            bridge.stop();
        }
    }

    @Test
    public void bridgeMediaEndpointsEnforceAuthPathSafetyAndBounds() throws Exception {
        FakeMediaBackend backend = new FakeMediaBackend(store);
        AlphaSignalBridge bridge = new AlphaSignalBridge(backend);
        try {
            AlphaSignalBridge.Session session = bridge.startSession();
            String host = "127.0.0.1:" + session.port();
            String auth = "Bearer " + session.bearerToken();

            byte[] sampleFile = "Quarterly engineering roadmap PDF".getBytes(StandardCharsets.UTF_8);
            JSONObject mediaReq = new JSONObject()
                .put("chatId", "alice-aci")
                .put("text", "Here is the roadmap")
                .put("attachments", new JSONArray().put(
                    new JSONObject()
                        .put("contentType", "application/pdf")
                        .put("fileName", "roadmap.pdf")
                        .put("dataBase64", Base64.getEncoder().encodeToString(sampleFile))
                ));

            RawReply unauth = sendRaw(session.port(), buildHttp("POST", "/send-media", host, null, null, mediaReq.toString()));
            assertEquals(401, unauth.status);

            RawReply withOrigin = sendRaw(session.port(), buildHttp("POST", "/send-media", host, auth, "https://evil.example", mediaReq.toString()));
            assertEquals(403, withOrigin.status);

            RawReply sent = sendRaw(session.port(), buildHttp("POST", "/send-media", host, auth, null, mediaReq.toString()));
            assertEquals(200, sent.status);
            JSONObject sentJson = new JSONObject(sent.body);
            assertTrue(sentJson.getBoolean("sent"));
            JSONObject attMeta = sentJson.getJSONObject("message").getJSONArray("attachments").getJSONObject(0);
            String attId = attMeta.getString("id");
            assertEquals("roadmap.pdf", attMeta.getString("fileName"));
            assertFalse(attMeta.getBoolean("voiceNote"));

            RawReply fetched = sendRaw(session.port(), buildHttp("GET", "/attachments/" + attId, host, auth, null, null));
            assertEquals(200, fetched.status);
            JSONObject fetchedJson = new JSONObject(fetched.body);
            assertArrayEquals(sampleFile, Base64.getDecoder().decode(fetchedJson.getString("dataBase64")));

            RawReply traversal = sendRaw(session.port(), buildHttp("GET", "/attachments/..%2Fsecret", host, auth, null, null));
            assertEquals(400, traversal.status);

            RawReply badId = sendRaw(session.port(), buildHttp("GET", "/attachments/bad$id", host, auth, null, null));
            assertEquals(400, badId.status);

            RawReply badB64 = sendRaw(
                session.port(),
                buildHttp(
                    "POST",
                    "/send-media",
                    host,
                    auth,
                    null,
                    new JSONObject()
                        .put("chatId", "alice-aci")
                        .put("attachments", new JSONArray().put(
                            new JSONObject().put("contentType", "image/png").put("dataBase64", "%%%not-base64%%%")
                        ))
                        .toString()
                )
            );
            assertEquals(400, badB64.status);

            String tooLargeMedia = "POST /send-media HTTP/1.1\r\nHost: " + host + "\r\nAuthorization: " + auth
                + "\r\nContent-Length: 7000000\r\n\r\n";
            RawReply overCap = sendRaw(session.port(), tooLargeMedia);
            assertEquals(413, overCap.status);
        } finally {
            bridge.stop();
        }
    }

    private record RawReply(int status, String body) {}

    private static String buildHttp(String method, String path, String host, String auth, String origin, String jsonBody) {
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
            int status = Integer.parseInt(head.split("\r\n")[0].split(" ")[1]);
            return new RawReply(status, body);
        }
    }

    private static final class FakeCdnConnection extends java.net.HttpURLConnection {
        private final int status;
        private final String location;
        private final ByteArrayOutputStream sent = new ByteArrayOutputStream();

        private FakeCdnConnection(java.net.URL url, int status, String location) {
            super(url);
            this.status = status;
            this.location = location;
        }

        static FakeCdnConnection record(List<FakeCdnConnection> exchange, java.net.URL url, int status, String location) {
            FakeCdnConnection conn = new FakeCdnConnection(url, status, location);
            exchange.add(conn);
            return conn;
        }

        static List<String> summaries(List<FakeCdnConnection> exchange, String... headers) {
            List<String> out = new java.util.ArrayList<>();
            for (FakeCdnConnection conn : exchange) {
                StringBuilder line = new StringBuilder(conn.method + " " + conn.url);
                for (String header : headers) {
                    line.append(' ').append(conn.getRequestProperty(header));
                }
                out.add(line.toString());
            }
            return out;
        }

        @Override
        public void setRequestMethod(String requestMethod) {
            method = requestMethod;
        }

        @Override
        public OutputStream getOutputStream() {
            return sent;
        }

        @Override
        public int getResponseCode() {
            return status;
        }

        @Override
        public String getHeaderField(String name) {
            return "Location".equalsIgnoreCase(name) ? location : null;
        }

        @Override
        public void connect() {
        }

        @Override
        public void disconnect() {
        }

        @Override
        public boolean usingProxy() {
            return false;
        }
    }

    private static final class InMemoryCdnClient implements SignalAttachmentCdnClient {
        final Map<String, byte[]> blobsByKey = new LinkedHashMap<>();
        int downloadCalls;

        @Override public UploadResult upload(UploadForm form, byte[] ciphertext) {
            String key = form.cdnNumber() + ":" + (form.cdnKey() != null ? form.cdnKey() : form.cdnId());
            blobsByKey.put(key, Arrays.copyOf(ciphertext, ciphertext.length));
            return new UploadResult(form.cdnNumber(), form.cdnKey(), form.cdnId(), 1_765_000_000_000L);
        }

        @Override public byte[] download(int cdnNumber, String cdnKey, long cdnId, int maxBytes) throws IOException {
            downloadCalls += 1;
            String key = cdnNumber + ":" + (cdnKey != null ? cdnKey : cdnId);
            byte[] found = blobsByKey.get(key);
            if (found == null) throw new IOException("Missing CDN blob " + key);
            if (found.length > maxBytes) throw new IOException("Exceeds cap");
            return Arrays.copyOf(found, found.length);
        }
    }

    private static final class FakeMediaBackend implements SignalClientEngine.SignalBackend {
        private final SignalEncryptedStore store;

        FakeMediaBackend(SignalEncryptedStore store) {
            this.store = store;
        }

        @Override public JSONObject status() throws JSONException {
            return new JSONObject().put("ok", true).put("state", "connected").put("connected", true);
        }

        @Override public JSONObject startLinking(String deviceName, int timeoutMs) throws JSONException {
            return new JSONObject().put("ok", true);
        }

        @Override public JSONObject listChats(int limit) throws JSONException {
            return new JSONObject().put("ok", true).put("chats", new JSONArray());
        }

        @Override public JSONObject listMessages(String chatId, int limit, long beforeMs) throws JSONException {
            JSONArray arr = new JSONArray();
            for (SignalEncryptedStore.MessageRecord msg : store.listMessages(chatId, limit, beforeMs)) {
                arr.put(store.toPublicMessageJson(msg));
            }
            return new JSONObject().put("ok", true).put("chatId", chatId).put("messages", arr);
        }

        @Override public JSONObject searchMessages(String query, int limit) throws JSONException {
            return new JSONObject().put("ok", true).put("results", new JSONArray());
        }

        @Override public JSONObject sendMessage(String chatId, String text) throws JSONException {
            return new JSONObject().put("ok", true).put("sent", true);
        }

        @Override public JSONObject sendMediaMessage(String chatId, String text, List<SignalClientEngine.OutboundAttachment> attachments)
            throws JSONException {
            SignalClientEngine.OutboundAttachment first = attachments.get(0);
            String attId = "att_bridge_1";
            store.putAttachmentBlob(attId, first.data());
            SignalEncryptedStore.AttachmentRecord rec = new SignalEncryptedStore.AttachmentRecord(
                attId,
                first.contentType(),
                first.fileName(),
                first.data().length,
                first.width(),
                first.height(),
                first.caption(),
                3,
                "cdn-k-1",
                0L,
                null,
                null,
                1_765_000_000_000L,
                first.voiceNote()
            );
            SignalEncryptedStore.MessageRecord saved = store.recordMessage(
                chatId,
                "direct",
                chatId,
                null,
                chatId,
                "out-media-1",
                "self-aci",
                "You",
                "outbound",
                text,
                1_765_000_100_000L,
                true,
                List.of(rec)
            );
            return new JSONObject().put("ok", true).put("sent", true).put("message", store.toPublicMessageJson(saved));
        }

        @Override public JSONObject getAttachment(String attachmentId) throws SignalClientEngine.BridgeException, JSONException {
            SignalEncryptedStore.AttachmentRecord rec = store.findAttachment(attachmentId);
            if (rec == null) {
                throw new SignalClientEngine.BridgeException(404, "Not Found", "ATTACHMENT_NOT_FOUND", "Not found");
            }
            byte[] bytes = store.getAttachmentBlob(attachmentId);
            return new JSONObject()
                .put("ok", true)
                .put("attachment", rec.toPublicJson(true))
                .put("dataBase64", Base64.getEncoder().encodeToString(bytes));
        }

        @Override public JSONObject disconnect(boolean wipe) throws JSONException {
            if (wipe) store.wipe();
            return new JSONObject().put("ok", true).put("state", "disconnected").put("wiped", wipe);
        }

        @Override public void close() {}
    }
}
