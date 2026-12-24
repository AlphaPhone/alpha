package ai.alphacompute.alphaphone.signal;

import static org.junit.Assert.*;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import ai.alphacompute.alphaphone.signal.SignalClientEngine.LibSignalClientEngine.StorageRefresh;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.signal.libsignal.messagebackup.AccountEntropyPool;
import org.signal.libsignal.net.AvatarCdnUrlValidationConfig;
import org.signal.libsignal.protocol.ServiceId;
import org.signal.libsignal.protocol.ecc.ECKeyPair;
import org.signal.libsignal.protocol.ecc.ECPublicKey;
import org.signal.libsignal.protocol.kdf.HKDF;
import org.signal.libsignal.zkgroup.groups.ClientZkGroupCipher;
import org.signal.libsignal.zkgroup.groups.GroupMasterKey;
import org.signal.libsignal.zkgroup.groups.GroupSecretParams;
import org.signal.libsignal.zkgroup.profiles.ProfileKey;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class SignalProfileAndDirectoryTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    private static void writeVarint(ByteArrayOutputStream out, long value) {
        long v = value;
        while ((v & ~0x7fL) != 0L) {
            out.write((int) ((v & 0x7fL) | 0x80L));
            v >>>= 7;
        }
        out.write((int) v);
    }

    private static void writeBytes(ByteArrayOutputStream out, int field, byte[] bytes) {
        writeVarint(out, ((long) field << 3) | 2L);
        writeVarint(out, bytes.length);
        out.write(bytes, 0, bytes.length);
    }

    private static void writeString(ByteArrayOutputStream out, int field, String value) {
        writeBytes(out, field, value.getBytes(StandardCharsets.UTF_8));
    }

    private static void writeUint(ByteArrayOutputStream out, int field, long value) {
        writeVarint(out, ((long) field << 3));
        writeVarint(out, value);
    }

    private static byte[] jpegBytes(int width, int height, int color) {
        Bitmap bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        bmp.eraseColor(color);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertTrue(bmp.compress(Bitmap.CompressFormat.JPEG, 90, out));
        bmp.recycle();
        return out.toByteArray();
    }

    private static byte[] fixedBytes(int len, int seed) {
        byte[] out = new byte[len];
        for (int i = 0; i < len; i++) out[i] = (byte) ((seed + i * 31) & 0xff);
        return out;
    }

    private static byte[] uuidBytes(UUID uuid) {
        return ByteBuffer.allocate(16)
            .putLong(uuid.getMostSignificantBits())
            .putLong(uuid.getLeastSignificantBits())
            .array();
    }

    private static SignalEncryptedStore.AccountState testAccount(String aci, String pni, String storageKeyB64) {
        return new SignalEncryptedStore.AccountState(
            aci, pni, "+14155550100", 2, "Alpha Test", "pw", null, 100, 101, "YWJj", "ZGVm", 1L, storageKeyB64, 0L
        );
    }

    private static byte[] encryptProvisionEnvelope(ECPublicKey recipientPub, byte[] plaintext) throws Exception {
        ECKeyPair ephemeral = ECKeyPair.generate();
        byte[] shared = ephemeral.getPrivateKey().calculateAgreement(recipientPub);
        byte[] derived = HKDF.deriveSecrets(shared, "TextSecure Provisioning Message".getBytes(StandardCharsets.UTF_8), 64);
        byte[] aesKey = new byte[32];
        byte[] macKey = new byte[32];
        System.arraycopy(derived, 0, aesKey, 0, 32);
        System.arraycopy(derived, 32, macKey, 0, 32);

        byte[] iv = fixedBytes(16, 17);
        Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(aesKey, "AES"), new IvParameterSpec(iv));
        byte[] ciphertext = cipher.doFinal(plaintext);

        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.write(0x01);
        body.write(iv);
        body.write(ciphertext);
        byte[] macInput = body.toByteArray();

        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(macKey, "HmacSHA256"));
        byte[] tag = mac.doFinal(macInput);
        body.write(tag);

        ByteArrayOutputStream env = new ByteArrayOutputStream();
        writeBytes(env, 1, ephemeral.getPublicKey().serialize());
        writeBytes(env, 2, body.toByteArray());
        return env.toByteArray();
    }

    @Test
    public void contactDetailsDataMessageProvisionAndSyncKeysParseCleanly() throws Exception {
        UUID peerUuid = UUID.randomUUID();
        byte[] profileKey = fixedBytes(32, 7);
        byte[] badProfileKey = fixedBytes(16, 3);

        // ContactDetails field 6 = profileKey (32 bytes), field 13 = aciBinary, field 2 = name
        ByteArrayOutputStream detailsValid = new ByteArrayOutputStream();
        writeBytes(detailsValid, 13, uuidBytes(peerUuid));
        writeString(detailsValid, 2, "Elena Vance");
        writeBytes(detailsValid, 6, profileKey);
        writeUint(detailsValid, 10, 1);

        ByteArrayOutputStream detailsBadKey = new ByteArrayOutputStream();
        writeString(detailsBadKey, 1, "+14155550199");
        writeBytes(detailsBadKey, 6, badProfileKey);

        ByteArrayOutputStream stream = new ByteArrayOutputStream();
        writeVarint(stream, detailsValid.size());
        stream.write(detailsValid.toByteArray());
        writeVarint(stream, detailsBadKey.size());
        stream.write(detailsBadKey.toByteArray());

        List<SignalProtoWire.ContactDetails> parsed = SignalProtoWire.decodeContactDetailsStream(stream.toByteArray(), 10);
        assertEquals(2, parsed.size());
        assertEquals(peerUuid.toString(), parsed.get(0).aci());
        assertEquals("Elena Vance", parsed.get(0).name());
        assertArrayEquals(profileKey, parsed.get(0).profileKey());
        assertNull(parsed.get(1).profileKey());

        // DataMessage field 6 = profileKey (official SignalService.proto field 6), including silent PROFILE_KEY_UPDATE
        SignalProtoWire.DataMessage dm = new SignalProtoWire.DataMessage(
            null, 5000L, null, List.of(), SignalProtoWire.DATA_FLAG_PROFILE_KEY_UPDATE, 0, null, null, null, 0, profileKey
        );
        SignalProtoWire.DecodedContent decodedDm = SignalProtoWire.decodeContent(SignalProtoWire.encodeDataContent(dm));
        assertNotNull(decodedDm.dataMessage());
        assertEquals(SignalProtoWire.DATA_FLAG_PROFILE_KEY_UPDATE, decodedDm.dataMessage().flags());
        assertArrayEquals(profileKey, decodedDm.dataMessage().profileKey());

        // ProvisionMessage field 13 = masterKey, field 15 = accountEntropyPool
        String aep = AccountEntropyPool.generate();
        byte[] masterKey = fixedBytes(32, 91);
        ByteArrayOutputStream provMsg = new ByteArrayOutputStream();
        writeBytes(provMsg, 2, fixedBytes(32, 1));
        writeString(provMsg, 4, "123456");
        writeBytes(provMsg, 6, profileKey);
        writeString(provMsg, 8, peerUuid.toString());
        writeBytes(provMsg, 13, masterKey);
        writeString(provMsg, 15, aep);

        ECKeyPair linkKeys = ECKeyPair.generate();
        byte[] provEnv = encryptProvisionEnvelope(linkKeys.getPublicKey(), provMsg.toByteArray());
        SignalProtoWire.ProvisionMessage prov = SignalProtoWire.decryptProvisionEnvelope(provEnv, linkKeys.getPrivateKey());
        assertEquals(aep, prov.accountEntropyPool());
        assertArrayEquals(masterKey, prov.masterKey());
        assertArrayEquals(profileKey, prov.profileKey());

        // SyncMessage: field 13 = Keys, field 12 = FetchLatest(STORAGE_MANIFEST), field 1 = Sent with field 10 editMessage
        byte[] storageKey = fixedBytes(32, 55);
        ByteArrayOutputStream keysMsg = new ByteArrayOutputStream();
        writeBytes(keysMsg, 1, storageKey);
        writeBytes(keysMsg, 2, masterKey);
        writeString(keysMsg, 3, aep);

        ByteArrayOutputStream fetchLatest = new ByteArrayOutputStream();
        writeUint(fetchLatest, 1, SignalProtoWire.FETCH_LATEST_STORAGE_MANIFEST);

        ByteArrayOutputStream editedDm = new ByteArrayOutputStream();
        writeString(editedDm, 1, "Updated body");
        ByteArrayOutputStream editMsg = new ByteArrayOutputStream();
        writeUint(editMsg, 1, 7777L);
        writeBytes(editMsg, 2, editedDm.toByteArray());
        ByteArrayOutputStream sentMsg = new ByteArrayOutputStream();
        writeString(sentMsg, 7, peerUuid.toString());
        writeUint(sentMsg, 2, 8888L);
        writeBytes(sentMsg, 10, editMsg.toByteArray());

        ByteArrayOutputStream syncMsg = new ByteArrayOutputStream();
        writeBytes(syncMsg, 1, sentMsg.toByteArray());
        writeBytes(syncMsg, 12, fetchLatest.toByteArray());
        writeBytes(syncMsg, 13, keysMsg.toByteArray());

        ByteArrayOutputStream content = new ByteArrayOutputStream();
        writeBytes(content, 2, syncMsg.toByteArray());

        SignalProtoWire.DecodedContent decodedSync = SignalProtoWire.decodeContent(content.toByteArray());
        assertNotNull(decodedSync.syncKeys());
        assertArrayEquals(storageKey, decodedSync.syncKeys().storageServiceKey());
        assertArrayEquals(masterKey, decodedSync.syncKeys().masterKey());
        assertEquals(aep, decodedSync.syncKeys().accountEntropyPool());
        assertEquals(SignalProtoWire.FETCH_LATEST_STORAGE_MANIFEST, decodedSync.fetchLatestType());
        assertNotNull(decodedSync.syncSentMessage());
        assertNotNull(decodedSync.syncSentMessage().editMessage());
        assertEquals(7777L, decodedSync.syncSentMessage().editMessage().targetSentTimestamp());
        assertEquals("Updated body", decodedSync.syncSentMessage().editMessage().dataMessage().body());
    }

    @Test
    public void profileAvatarAesGcmRoundTripAndFailClosedValidation() throws Exception {
        byte[] profileKey = fixedBytes(32, 13);
        byte[] iv = fixedBytes(12, 29);
        byte[] jpeg = jpegBytes(128, 128, 0xff2266aa);

        byte[] ciphertext = SignalAttachmentCrypto.encryptProfileAvatar(jpeg, profileKey, iv);
        byte[] decrypted = SignalAttachmentCrypto.decryptProfileAvatar(ciphertext, profileKey);
        assertArrayEquals(jpeg, decrypted);

        SignalThumbnail thumb = SignalThumbnail.decode(decrypted, SignalAttachmentCrypto.MAX_PROFILE_AVATAR_PLAINTEXT_BYTES);
        assertNotNull(thumb);
        byte[] thumbBytes = Base64.getDecoder().decode(thumb.encoded);
        Bitmap decodedBmp = BitmapFactory.decodeByteArray(thumbBytes, 0, thumbBytes.length);
        assertEquals(64, decodedBmp.getWidth());
        assertEquals(64, decodedBmp.getHeight());
        decodedBmp.recycle();

        // Tampered GCM tag / ciphertext must fail closed.
        byte[] tampered = ciphertext.clone();
        tampered[tampered.length - 1] ^= 0x01;
        assertThrows(GeneralSecurityException.class, () -> SignalAttachmentCrypto.decryptProfileAvatar(tampered, profileKey));

        // Tampered IV must fail closed.
        byte[] badIv = ciphertext.clone();
        badIv[0] ^= 0x40;
        assertThrows(GeneralSecurityException.class, () -> SignalAttachmentCrypto.decryptProfileAvatar(badIv, profileKey));

        // Wrong 32-byte key must fail closed.
        byte[] wrongKey = fixedBytes(32, 99);
        assertThrows(GeneralSecurityException.class, () -> SignalAttachmentCrypto.decryptProfileAvatar(ciphertext, wrongKey));

        // Wrong key length must fail closed.
        assertThrows(GeneralSecurityException.class, () -> SignalAttachmentCrypto.decryptProfileAvatar(ciphertext, new byte[31]));
        assertThrows(GeneralSecurityException.class, () -> SignalAttachmentCrypto.decryptProfileAvatar(ciphertext, new byte[33]));

        // Truncated ciphertext (< 12 IV + 16 tag) must fail closed.
        assertThrows(GeneralSecurityException.class, () -> SignalAttachmentCrypto.decryptProfileAvatar(new byte[27], profileKey));

        // Oversized payload cap must fail closed.
        assertThrows(GeneralSecurityException.class, () -> SignalAttachmentCrypto.decryptProfileAvatar(ciphertext, profileKey, 16));
    }

    @Test
    public void avatarCdnValidationBlocksSsrfAndUntrustedRedirects() throws Exception {
        assertEquals(
            "https://cdn.signal.org/profiles/abc123",
            SignalAttachmentCdnClient.HttpSignalAttachmentCdnClient.normalizeAndValidateAvatarUrl("https://cdn.signal.org/profiles/abc123")
        );
        assertEquals(
            "https://cdn2.signal.org/avatars/xyz",
            SignalAttachmentCdnClient.HttpSignalAttachmentCdnClient.normalizeAndValidateAvatarUrl("https://cdn2.signal.org/avatars/xyz")
        );
        assertEquals(
            "https://cdn3.signal.org/groups/grp1",
            SignalAttachmentCdnClient.HttpSignalAttachmentCdnClient.normalizeAndValidateAvatarUrl("https://cdn3.signal.org/groups/grp1")
        );
        assertEquals(
            "https://cdn.signal.org/profiles/legacy",
            SignalAttachmentCdnClient.HttpSignalAttachmentCdnClient.normalizeAndValidateAvatarUrl("profiles/legacy")
        );
        assertEquals(
            "https://cdn.signal.org/avatars/groupkey",
            SignalAttachmentCdnClient.HttpSignalAttachmentCdnClient.normalizeAndValidateAvatarUrl("avatars/groupkey")
        );

        // Verify libsignal's native AvatarCdnUrlValidationConfig accepts our official prefixes.
        AvatarCdnUrlValidationConfig config = AvatarCdnUrlValidationConfig.Companion.fromUrlPrefixes(
            SignalClientEngine.LibSignalClientEngine.ALLOWED_AVATAR_CDN_PREFIXES
        );
        assertTrue(config.validateUrl("https://cdn.signal.org/profiles/abc"));
        assertTrue(config.validateUrl("https://cdn2.signal.org/profiles/abc"));
        assertFalse(config.validateUrl("https://evil.example/profiles/abc"));

        List<String> forbiddenUrls = List.of(
            "",
            "http://cdn.signal.org/profiles/abc",
            "https://evil.example/profiles/abc",
            "https://cdn.signal.org.evil.example/profiles/abc",
            "https://user:pass@cdn.signal.org/profiles/abc",
            "https://cdn.signal.org:8443/profiles/abc",
            "https://cdn.signal.org/profiles/abc?token=1",
            "https://cdn.signal.org/profiles/abc#frag",
            "https://cdn.signal.org/profiles/../secret",
            "https://cdn.signal.org/profiles/%2e%2e/secret",
            "https://cdn.signal.org/profiles/a%2fb",
            "https://cdn.signal.org/profiles/a\\b",
            "https://cdn.signal.org/profiles//double",
            "../etc/passwd",
            "/etc/passwd",
            "https://cdn.signal.org/profiles/has space"
        );
        for (String bad : forbiddenUrls) {
            assertThrows("Expected SSRF/malformed URL rejection for: " + bad, IOException.class, () ->
                SignalAttachmentCdnClient.HttpSignalAttachmentCdnClient.normalizeAndValidateAvatarUrl(bad)
            );
        }

        // Test allowlisted redirect passes, evil redirect fails closed, and size cap enforced.
        byte[] payload = fixedBytes(48, 5);
        SignalAttachmentCdnClient.HttpSignalAttachmentCdnClient okClient = new SignalAttachmentCdnClient.HttpSignalAttachmentCdnClient(url -> {
            if ("cdn.signal.org".equals(url.getHost())) {
                return stubConnection(url, 302, "https://cdn2.signal.org/profiles/final", new byte[0]);
            }
            return stubConnection(url, 200, null, payload);
        });
        assertArrayEquals(payload, okClient.downloadAvatar("https://cdn.signal.org/profiles/start", 1024));

        SignalAttachmentCdnClient.HttpSignalAttachmentCdnClient evilRedirectClient = new SignalAttachmentCdnClient.HttpSignalAttachmentCdnClient(url ->
            stubConnection(url, 302, "https://evil.example/profiles/steal", new byte[0])
        );
        assertThrows(IOException.class, () -> evilRedirectClient.downloadAvatar("https://cdn.signal.org/profiles/start", 1024));
        assertThrows(IOException.class, () -> okClient.downloadAvatar("https://cdn.signal.org/profiles/start", 16));
    }

    @Test
    public void storageServiceKeyDerivationManifestAndItemDecryptionWorkForBothKeyVersions() throws Exception {
        // Verify pure-Java HKDF-SHA256 matches libsignal-client's native HKDF byte-for-byte.
        byte[] ikm = fixedBytes(32, 41);
        byte[] info = "20240801_SIGNAL_STORAGE_SERVICE_ITEM_test".getBytes(StandardCharsets.UTF_8);
        assertArrayEquals(
            HKDF.deriveSecrets(ikm, new byte[0], info, 32),
            SignalStorageService.hkdfSha256(ikm, new byte[0], info, 32)
        );

        // Verify AccountEntropyPool derivation and embedded ZKGroup ServerPublicParams.
        String aep = AccountEntropyPool.generate();
        byte[] master = SignalStorageService.deriveMasterKeyFromAep(aep);
        assertNotNull(master);
        assertEquals(32, master.length);
        byte[] storageKey = SignalStorageService.deriveStorageKeyFromAep(aep);
        assertArrayEquals(SignalStorageService.deriveStorageKeyFromMasterKey(master), storageKey);
        assertNotNull(SignalStorageService.serverPublicParams());

        // Strict storage URL validation blocks host/path injection.
        assertEquals("https://storage.signal.org/v1/storage/manifest", SignalStorageService.HttpStorageClient.buildStorageUrl("/v1/storage/manifest"));
        assertThrows(IOException.class, () -> SignalStorageService.HttpStorageClient.buildStorageUrl("v1/storage/manifest"));
        assertThrows(IOException.class, () -> SignalStorageService.HttpStorageClient.buildStorageUrl("/v1/../evil"));
        assertThrows(IOException.class, () -> SignalStorageService.HttpStorageClient.buildStorageUrl("/v1/storage?x=1"));

        UUID aliceUuid = UUID.randomUUID();
        UUID bobUuid = UUID.randomUUID();
        byte[] alicePk = fixedBytes(32, 11);
        byte[] groupMaster = fixedBytes(32, 88);

        for (boolean useRecordIkm : new boolean[] { true, false }) {
            byte[] recordIkm = useRecordIkm ? fixedBytes(32, 73) : null;
            byte[] contactId1 = fixedBytes(16, 1);
            byte[] contactId2 = fixedBytes(16, 2);
            byte[] groupId = fixedBytes(16, 3);
            byte[] corruptId = fixedBytes(16, 4);

            // Build ManifestRecord
            ByteArrayOutputStream manifestRecord = new ByteArrayOutputStream();
            writeUint(manifestRecord, 1, 7L);
            for (byte[] id : List.of(contactId1, contactId2, corruptId)) {
                ByteArrayOutputStream ident = new ByteArrayOutputStream();
                writeBytes(ident, 1, id);
                writeUint(ident, 2, SignalStorageService.IDENTIFIER_TYPE_CONTACT);
                writeBytes(manifestRecord, 2, ident.toByteArray());
            }
            ByteArrayOutputStream groupIdent = new ByteArrayOutputStream();
            writeBytes(groupIdent, 1, groupId);
            writeUint(groupIdent, 2, SignalStorageService.IDENTIFIER_TYPE_GROUPV2);
            writeBytes(manifestRecord, 2, groupIdent.toByteArray());
            if (recordIkm != null) writeBytes(manifestRecord, 4, recordIkm);

            byte[] manifestKey = SignalStorageService.deriveManifestKey(storageKey, 7L);
            byte[] encManifest = SignalStorageService.encryptStorageBlob(manifestKey, fixedBytes(12, 2), manifestRecord.toByteArray());
            ByteArrayOutputStream manifestOuter = new ByteArrayOutputStream();
            writeUint(manifestOuter, 1, 7L);
            writeBytes(manifestOuter, 2, encManifest);

            // Contact 1: aciBinary (16B UUID) + profile given/family + profileKey
            ByteArrayOutputStream c1 = new ByteArrayOutputStream();
            writeBytes(c1, 25, uuidBytes(aliceUuid));
            writeString(c1, 2, "+14155550111");
            writeBytes(c1, 3, alicePk);
            writeString(c1, 6, "Alice");
            writeString(c1, 7, "Nguyen");
            ByteArrayOutputStream rec1 = new ByteArrayOutputStream();
            writeBytes(rec1, 1, c1.toByteArray());

            // Contact 2: nickname takes priority over system and profile name
            ByteArrayOutputStream nick = new ByteArrayOutputStream();
            writeString(nick, 1, "Bobby");
            ByteArrayOutputStream c2 = new ByteArrayOutputStream();
            writeString(c2, 1, bobUuid.toString());
            writeString(c2, 6, "Robert");
            writeString(c2, 17, "Rob");
            writeBytes(c2, 22, nick.toByteArray());
            ByteArrayOutputStream rec2 = new ByteArrayOutputStream();
            writeBytes(rec2, 1, c2.toByteArray());

            // Group V2 record
            ByteArrayOutputStream g1 = new ByteArrayOutputStream();
            writeBytes(g1, 1, groupMaster);
            ByteArrayOutputStream rec3 = new ByteArrayOutputStream();
            writeBytes(rec3, 3, g1.toByteArray());

            ByteArrayOutputStream itemsResp = new ByteArrayOutputStream();
            Map<byte[], byte[]> plainItems = new LinkedHashMap<>();
            plainItems.put(contactId1, rec1.toByteArray());
            plainItems.put(contactId2, rec2.toByteArray());
            plainItems.put(groupId, rec3.toByteArray());
            int ivSeed = 10;
            for (Map.Entry<byte[], byte[]> entry : plainItems.entrySet()) {
                byte[] itemKey = SignalStorageService.deriveItemKey(storageKey, recordIkm, entry.getKey());
                byte[] encItem = SignalStorageService.encryptStorageBlob(itemKey, fixedBytes(12, ivSeed++), entry.getValue());
                ByteArrayOutputStream storageItem = new ByteArrayOutputStream();
                writeBytes(storageItem, 1, entry.getKey());
                writeBytes(storageItem, 2, encItem);
                writeBytes(itemsResp, 1, storageItem.toByteArray());
            }
            // Add one corrupt item to prove fail-soft per-item resilience
            ByteArrayOutputStream corruptItem = new ByteArrayOutputStream();
            writeBytes(corruptItem, 1, corruptId);
            writeBytes(corruptItem, 2, fixedBytes(40, 99));
            writeBytes(itemsResp, 1, corruptItem.toByteArray());

            SignalStorageService.StorageHttpClient fakeHttp = new SignalStorageService.StorageHttpClient() {
                @Override public byte[] get(String path, String auth, int maxBytes) {
                    assertEquals("/v1/storage/manifest", path);
                    return manifestOuter.toByteArray();
                }

                @Override public byte[] putProtobuf(String path, String auth, byte[] body, int maxBytes) {
                    assertEquals("/v1/storage/read", path);
                    return itemsResp.toByteArray();
                }
            };

            SignalStorageService.StorageSyncSnapshot snap = SignalStorageService.fetchStorageContactsAndGroups(
                fakeHttp, "Basic dGVzdDp0ZXN0", storageKey, 0L
            );
            assertNotNull(snap);
            assertEquals(7L, snap.manifestVersion());
            assertEquals(2, snap.contacts().size());
            assertEquals(1, snap.groups().size());
            assertEquals(aliceUuid.toString(), snap.contacts().get(0).aci());
            assertEquals("Alice Nguyen", snap.contacts().get(0).bestDisplayName());
            assertArrayEquals(alicePk, snap.contacts().get(0).profileKey());
            assertEquals("Bobby", snap.contacts().get(1).bestDisplayName());
            assertArrayEquals(groupMaster, snap.groups().get(0).masterKey());

            // Up-to-date manifest version short-circuits cleanly.
            assertNull(SignalStorageService.fetchStorageContactsAndGroups(fakeHttp, "Basic dGVzdDp0ZXN0", storageKey, 7L));
        }
    }

    private static SignalStorageService.GroupV2Details readGroup(byte[] key, ByteArrayOutputStream group) throws Exception {
        ByteArrayOutputStream response = new ByteArrayOutputStream();
        writeBytes(response, 1, group.toByteArray());
        return SignalStorageService.decryptGroupV2Response(key, response.toByteArray());
    }

    @Test
    public void groupsV2CipherDecryptsTitleMembersProfileKeysAndAvatar() throws Exception {
        byte[] groupMasterKeyBytes = fixedBytes(32, 61);
        GroupSecretParams secretParams = GroupSecretParams.deriveFromMasterKey(new GroupMasterKey(groupMasterKeyBytes));
        ClientZkGroupCipher cipher = new ClientZkGroupCipher(secretParams);

        UUID selfUuid = UUID.randomUUID();
        UUID peerUuid = UUID.randomUUID();
        ServiceId.Aci selfAci = new ServiceId.Aci(selfUuid);
        ServiceId.Aci peerAci = new ServiceId.Aci(peerUuid);
        byte[] peerPkBytes = fixedBytes(32, 77);
        ProfileKey peerPk = new ProfileKey(peerPkBytes);

        ByteArrayOutputStream titleBlob = new ByteArrayOutputStream();
        writeString(titleBlob, 1, "Alpha Founders");
        ByteArrayOutputStream descBlob = new ByteArrayOutputStream();
        writeString(descBlob, 4, "Hardware & OS launch");
        ByteArrayOutputStream timerBlob = new ByteArrayOutputStream();
        writeUint(timerBlob, 3, 3600);

        ByteArrayOutputStream m1 = new ByteArrayOutputStream();
        writeBytes(m1, 1, cipher.encrypt(selfAci).serialize());
        writeUint(m1, 2, SignalStorageService.MEMBER_ROLE_ADMIN);

        ByteArrayOutputStream m2 = new ByteArrayOutputStream();
        writeBytes(m2, 1, cipher.encrypt(peerAci).serialize());
        writeUint(m2, 2, 1);
        writeBytes(m2, 3, cipher.encryptProfileKey(peerPk, peerAci).serialize());

        ByteArrayOutputStream groupProto = new ByteArrayOutputStream();
        writeBytes(groupProto, 2, cipher.encryptBlob(titleBlob.toByteArray()));
        writeString(groupProto, 3, "avatars/alpha-founders");
        writeBytes(groupProto, 4, cipher.encryptBlob(timerBlob.toByteArray()));
        writeUint(groupProto, 6, 4);
        writeBytes(groupProto, 7, m1.toByteArray());
        writeBytes(groupProto, 7, m2.toByteArray());
        writeBytes(groupProto, 11, cipher.encryptBlob(descBlob.toByteArray()));

        SignalStorageService.GroupV2Details details = readGroup(groupMasterKeyBytes, groupProto);
        assertEquals("Alpha Founders", details.title());
        assertEquals("Hardware & OS launch", details.description());
        assertEquals("avatars/alpha-founders", details.avatarUrl());
        assertEquals(3600, details.disappearingSeconds());
        assertEquals(2, details.members().size());
        assertTrue(details.members().get(0).admin());
        assertEquals(peerUuid.toString(), details.members().get(1).aci());
        assertArrayEquals(peerPkBytes, details.members().get(1).profileKey());
        assertEquals(4, details.revision());
        assertEquals(List.of(peerAci), details.recipientsFor(selfUuid.toString()));
        assertThrows(IOException.class, () -> details.recipientsFor(UUID.randomUUID().toString()));

        ByteArrayOutputStream freshGroup = new ByteArrayOutputStream();
        writeUint(freshGroup, 6, 5);
        writeBytes(freshGroup, 7, m1.toByteArray());
        writeUint(freshGroup, 12, 1);
        ByteArrayOutputStream replacement = new ByteArrayOutputStream();
        ServiceId.Aci newPeer = new ServiceId.Aci(UUID.randomUUID());
        writeBytes(replacement, 1, cipher.encrypt(newPeer).serialize());
        writeUint(replacement, 2, 1);
        writeBytes(freshGroup, 7, replacement.toByteArray());
        SignalStorageService.GroupV2Details changed = readGroup(groupMasterKeyBytes, freshGroup);
        assertEquals(5, changed.revision());
        assertEquals(List.of(newPeer), changed.recipientsFor(selfUuid.toString()));
        assertThrows(IOException.class, () -> changed.recipientsFor(newPeer.toServiceIdString()));
        assertThrows(IOException.class, () -> changed.recipientsFor(peerUuid.toString()));
        writeUint(freshGroup, 14, 1);
        SignalStorageService.GroupV2Details ended = readGroup(groupMasterKeyBytes, freshGroup);
        assertThrows(IOException.class, () -> ended.recipientsFor(selfUuid.toString()));

        writeBytes(groupProto, 7, m2.toByteArray());
        SignalStorageService.GroupV2Details duplicate = readGroup(groupMasterKeyBytes, groupProto);
        assertThrows(IOException.class, () -> duplicate.recipientsFor(selfUuid.toString()));
        writeBytes(groupProto, 7, new byte[0]);
        assertThrows(IOException.class, () -> readGroup(groupMasterKeyBytes, groupProto));

        // Encrypt & decrypt group avatar blob
        byte[] rawJpeg = jpegBytes(96, 96, 0xffcc4411);
        ByteArrayOutputStream avatarBlob = new ByteArrayOutputStream();
        writeBytes(avatarBlob, 2, rawJpeg);
        byte[] encAvatar = cipher.encryptBlob(avatarBlob.toByteArray());
        assertArrayEquals(rawJpeg, SignalStorageService.decryptGroupV2Avatar(groupMasterKeyBytes, encAvatar));

        // Apply to store: upgrades existing unnamed "Signal Group" and caches member profileKey in directory
        var file = temp.getRoot().toPath().resolve("gv2.enc");
        var store = new SignalEncryptedStore(file, SignalEncryptedStore.aesGcmCipher(new byte[32]));
        var acct = testAccount(selfUuid.toString(), "PNI:" + UUID.randomUUID(), null);
        store.saveAccount(acct);
        String groupId = "group:" + Base64.getUrlEncoder().withoutPadding().encodeToString(groupMasterKeyBytes);
        store.recordMessage(groupId, "group", null, null, null, "m1", peerUuid.toString(), peerUuid.toString(), "inbound", "Hi!", 1000L, false);
        assertEquals("Signal Group", store.findChat(groupId).title());

        SignalThumbnail groupThumb = SignalThumbnail.decode(rawJpeg, SignalAttachmentCrypto.MAX_PROFILE_AVATAR_PLAINTEXT_BYTES);
        assertTrue(store.applyGroupV2Metadata(acct, details, groupThumb, false));
        SignalEncryptedStore.ChatRecord upgraded = store.findChat(groupId);
        assertEquals("Alpha Founders", upgraded.title());
        assertEquals("Hardware & OS launch", upgraded.description());
        assertEquals(3600, upgraded.disappearingSeconds());
        assertEquals(2, upgraded.memberIds().size());
        assertEquals(List.of(selfUuid.toString()), upgraded.adminIds());
        assertNotNull(store.lookupContactDirectory(peerUuid.toString()));
        assertEquals(Base64.getEncoder().encodeToString(peerPkBytes), store.lookupContactDirectory(peerUuid.toString()).profileKeyBase64());

        ByteArrayOutputStream unreadableDescription = new ByteArrayOutputStream();
        writeBytes(unreadableDescription, 7, m1.toByteArray());
        writeBytes(unreadableDescription, 11, new byte[64]);
        assertTrue(store.applyGroupV2Metadata(acct, readGroup(groupMasterKeyBytes, unreadableDescription), null, false));
        assertEquals("Hardware & OS launch", store.findChat(groupId).description());
        assertEquals(0, store.findChat(groupId).disappearingSeconds());
        assertTrue(store.applyGroupV2Metadata(acct, changed, null, false));
        assertNull(store.findChat(groupId).description());
    }

    // spec/app/signal/index.md, "Story: Link and use my Signal account on my phone"
    @Test
    public void primaryArchiveAndBlockChoicesFollowBothWaysAndLeaveThisPhonesOwn() throws Exception {
        var file = temp.getRoot().toPath().resolve("storage-flags.enc");
        var cipher = SignalEncryptedStore.aesGcmCipher(new byte[32]);
        var store = new SignalEncryptedStore(file, cipher);
        var acct = testAccount(UUID.randomUUID().toString(), null, null);
        store.saveAccount(acct);
        String peer = UUID.randomUUID().toString();
        byte[] groupKey = fixedBytes(32, 9);
        String group = "group:" + Base64.getUrlEncoder().withoutPadding().encodeToString(groupKey);
        store.recordMessage(peer, "direct", "River", null, peer, "m1", peer, "River", "inbound", "Hi", 1000L, false);
        store.recordMessage(group, "group", "Club", null, null, "m2", peer, "River", "inbound", "Hi", 1000L, false);
        for (boolean chosen : new boolean[] { true, false }) {
            var contact = new SignalStorageService.StorageContact(
                peer, null, null, null, null, null, null, null, null, null, null, null, null, chosen, chosen, false);
            store.upsertStorageContactsAndGroups(acct, List.of(contact),
                List.of(new SignalStorageService.StorageGroup(groupKey, chosen, chosen)), chosen ? 1L : 2L);
            store = new SignalEncryptedStore(file, cipher);
            for (String chat : List.of(peer, group)) {
                assertEquals(chosen, store.findChat(chat).blocked());
                assertEquals(chosen, store.findChat(chat).archived());
            }
        }
        store.updateChatSettings(peer, null, null, true, true, null);
        store.upsertStorageContactsAndGroups(acct, List.of(new SignalStorageService.StorageContact(
            peer, null, null, null, null, null, null, null, null, null, null, null, null, false, false, false)), List.of(), 3L);
        assertTrue(store.findChat(peer).archived());
        assertTrue(store.findChat(peer).blocked());
    }

    // spec/app/signal/index.md, "Story: Link and use my Signal account on my phone"
    @Test
    public void everyContactGetsItsProfileNameEvenBehindManyWithoutAPhotoOrProfile() throws Exception {
        var store = new SignalEncryptedStore(temp.getRoot().toPath().resolve("many-profiles.enc"), SignalEncryptedStore.aesGcmCipher(new byte[32]));
        var acct = testAccount(UUID.randomUUID().toString(), null, null);
        store.saveAccount(acct);
        List<String> peers = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            peers.add(UUID.randomUUID().toString());
            store.recordPeerProfileKey(acct, peers.get(i), fixedBytes(32, i + 1), null);
        }
        var engine = new SignalClientEngine.LibSignalClientEngine(
            store, new SignalAttachmentCdnClient.HttpSignalAttachmentCdnClient(), ignored -> {},
            (aci, key) -> peers.indexOf(aci.toServiceIdString()) < 24 && peers.indexOf(aci.toServiceIdString()) % 2 == 0
                ? null
                : new SignalClientEngine.LibSignalClientEngine.FetchedPeerProfile("Peer", null, null),
            new SignalStorageService.HttpStorageClient()
        );
        try {
            assertEquals(12, engine.refreshPendingPeerProfilesNow(acct, 24));
            assertEquals(16, engine.refreshPendingPeerProfilesNow(acct, 24));
            assertEquals("Peer", store.resolveContactDisplayName(peers.get(39)));
        } finally {
            engine.close();
        }
    }

    private static SignalStorageService.StorageContact storedContact(String peer, String nickname, String systemName) {
        return new SignalStorageService.StorageContact(
            peer, "+14155550177", fixedBytes(32, 12), "Public", "Profile", systemName, null, null,
            nickname, null, null, null, null, false, false, false
        );
    }

    @Test
    public void ownerNicknameSurvivesReloadContactSyncKeyRotationAndPeerProfileChanges() throws Exception {
        var file = temp.getRoot().toPath().resolve("nickname.enc");
        var cipher = SignalEncryptedStore.aesGcmCipher(new byte[32]);
        var store = new SignalEncryptedStore(file, cipher);
        var acct = testAccount(UUID.randomUUID().toString(), null, null);
        store.saveAccount(acct);
        String peer = UUID.randomUUID().toString();
        store.recordMessage(peer, "direct", peer, null, peer, "m1", peer, peer, "inbound", "Hi", 1000L, false);
        store.upsertStorageContactsAndGroups(acct, List.of(storedContact(peer, "Local nickname", "Address book")), List.of(), 1L);
        assertEquals("Local nickname", store.findChat(peer).title());

        var restored = new SignalEncryptedStore(file, cipher);
        restored.recordPeerProfileKey(acct, peer, fixedBytes(32, 33), null);
        restored.applyPeerProfile(acct, peer, "Peer changed their name", null, 2000L);
        assertEquals("Local nickname", restored.lookupContactDirectory(peer).displayName());
        assertEquals("Local nickname", restored.findChat(peer).title());
        assertEquals(2000L, restored.lookupContactDirectory(peer).profileFetchedAt());
        var synced = new SignalProtoWire.ContactDetails(peer, "+14155550177", "Address book", 0, false, 1, false, true, null, null);
        restored.upsertSyncedContacts(acct, List.of(synced), 5);
        assertEquals("Local nickname", restored.findChat(peer).title());
        assertEquals("Local nickname", restored.toPublicMessageJson(restored.findMessage(peer, 1000L)).getString("senderName"));

        restored.upsertStorageContactsAndGroups(acct, List.of(storedContact(peer, "New nickname", "Address book")), List.of(), 2L);
        assertEquals("New nickname", restored.findChat(peer).title());
        restored.upsertStorageContactsAndGroups(acct, List.of(storedContact(peer, null, "Address book")), List.of(), 3L);
        restored.applyPeerProfile(acct, peer, "Another peer name", null, 3000L);
        assertEquals("Address book", restored.findChat(peer).title());
        restored.upsertStorageContactsAndGroups(acct, List.of(storedContact(peer, null, null)), List.of(), 4L);
        assertEquals("Public Profile", restored.findChat(peer).title());
        var profileOnly = new SignalEncryptedStore(file, cipher);
        profileOnly.applyPeerProfile(acct, peer, "New profile", null, 4000L);
        assertEquals("New profile", profileOnly.findChat(peer).title());
        assertEquals("New profile", profileOnly.lookupContactDirectory(peer).displayName());
    }

    @Test
    public void removingTheOnlyNicknameAllowsTheNextProfileAfterReload() throws Exception {
        var file = temp.getRoot().toPath().resolve("removed-nickname.enc");
        var cipher = SignalEncryptedStore.aesGcmCipher(new byte[32]);
        var store = new SignalEncryptedStore(file, cipher);
        var acct = testAccount(UUID.randomUUID().toString(), null, null);
        store.saveAccount(acct);
        String peer = UUID.randomUUID().toString();
        store.recordMessage(peer, "direct", peer, null, peer, "m1", peer, peer, "inbound", "Hi", 1000L, false);
        var nicknamed = new SignalStorageService.StorageContact(
            peer, null, null, null, null, null, null, null, "Private name", null, null, null, null, false, false, false
        );
        store.upsertStorageContactsAndGroups(acct, List.of(nicknamed), List.of(), 1L);
        assertEquals("Private name", store.findChat(peer).title());
        var cleared = new SignalStorageService.StorageContact(
            peer, null, null, null, null, null, null, null, null, null, null, null, null, false, false, false
        );
        store.upsertStorageContactsAndGroups(acct, List.of(cleared), List.of(), 2L);
        var restored = new SignalEncryptedStore(file, cipher);
        assertNull(restored.resolveContactDisplayName(peer));
        assertNotEquals("Private name", restored.findChat(peer).title());
        restored.applyPeerProfile(acct, peer, "Current profile", null, 3000L);
        assertEquals("Current profile", restored.findChat(peer).title());
        assertEquals("Current profile", restored.resolveContactDisplayName(peer));
    }

    @Test
    public void primaryContactNameOutranksStorageAndLiveProfileNames() throws Exception {
        var file = temp.getRoot().toPath().resolve("primary-contact.enc");
        var cipher = SignalEncryptedStore.aesGcmCipher(new byte[32]);
        var store = new SignalEncryptedStore(file, cipher);
        var acct = testAccount(UUID.randomUUID().toString(), null, null);
        store.saveAccount(acct);
        String peer = UUID.randomUUID().toString();
        var synced = new SignalProtoWire.ContactDetails(peer, "+14155550177", "Primary name", 0, false, 1, false, true, null, null);
        store.upsertSyncedContacts(acct, List.of(synced), 5);
        var restored = new SignalEncryptedStore(file, cipher);
        restored.upsertStorageContactsAndGroups(acct, List.of(storedContact(peer, null, null)), List.of(), 1L);
        restored.applyPeerProfile(acct, peer, "New profile", null, 3000L);
        assertEquals("Primary name", restored.lookupContactDirectory(peer).displayName());
        assertEquals("Primary name", restored.findChat(peer).title());
    }

    @Test
    public void anUnsourcedDirectoryNameIsProtectedUntilStorageIdentifiesItsSource() throws Exception {
        var file = temp.getRoot().toPath().resolve("unsourced-name.enc");
        var cipher = SignalEncryptedStore.aesGcmCipher(new byte[32]);
        var store = new SignalEncryptedStore(file, cipher);
        var acct = testAccount(UUID.randomUUID().toString(), null, null);
        store.saveAccount(acct);
        String peer = UUID.randomUUID().toString();
        store.upsertStorageContactsAndGroups(acct, List.of(storedContact(peer, "Saved name", null)), List.of(), 1L);
        JSONObject stored = new JSONObject(new String(cipher.decrypt(Files.readAllBytes(file)), StandardCharsets.UTF_8));
        stored.getJSONArray("contactDirectory").getJSONObject(0).remove("nameSource");
        Files.write(file, cipher.encrypt(stored.toString().getBytes(StandardCharsets.UTF_8)));

        var restored = new SignalEncryptedStore(file, cipher);
        restored.applyPeerProfile(acct, peer, "Peer update", null, 3000L);
        assertEquals("Saved name", restored.resolveContactDisplayName(peer));
        restored.upsertStorageContactsAndGroups(acct, List.of(storedContact(peer, null, null)), List.of(), 2L);
        restored.applyPeerProfile(acct, peer, "Newer profile", null, 4000L);
        assertEquals("Newer profile", restored.resolveContactDisplayName(peer));
    }

    @Test
    public void aPendingManifestSurvivesDisconnectAndBypassesTheCooldownOnce() {
        var refresh = new StorageRefresh();
        assertEquals(StorageRefresh.Read.INCREMENTAL, refresh.begin(true, 1000L));
        assertFalse(refresh.due(1001L));
        refresh.request();
        refresh.request();
        assertEquals(StorageRefresh.Read.SKIP, refresh.begin(false, 1002L));
        assertTrue(refresh.due(1003L));
        assertEquals(StorageRefresh.Read.FULL, refresh.begin(true, 1003L));
        assertEquals(StorageRefresh.Read.SKIP, refresh.begin(true, 1004L));
        assertEquals(StorageRefresh.Read.INCREMENTAL,
            refresh.begin(true, 1003L + SignalClientEngine.LibSignalClientEngine.STORAGE_SYNC_COOLDOWN_MS));
    }

    @Test
    public void manifestRequestsDuringProfileFetchRefreshNewContactsExactlyOnce() throws Exception {
        var store = new SignalEncryptedStore(temp.getRoot().toPath().resolve("overlap.enc"),
            SignalEncryptedStore.aesGcmCipher(new byte[32]));
        var acct = testAccount(UUID.randomUUID().toString(), null, null);
        store.saveAccount(acct);
        String first = UUID.randomUUID().toString();
        String second = UUID.randomUUID().toString();
        String later = UUID.randomUUID().toString();
        store.recordPeerProfileKey(acct, first, fixedBytes(32, 1), null);
        var fetching = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        var engine = new SignalClientEngine.LibSignalClientEngine(
            store, new SignalAttachmentCdnClient.HttpSignalAttachmentCdnClient(), ignored -> {},
            (aci, key) -> {
                String peer = aci.toServiceIdString();
                if (peer.equals(first)) {
                    fetching.countDown();
                    try {
                        if (!resume.await(10, TimeUnit.SECONDS)) throw new IOException("Profile fetch timed out");
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new IOException(interrupted);
                    }
                } else if (peer.equals(second)) {
                    // Only a redundant third pass would see this key. No new request follows it.
                    store.recordPeerProfileKey(acct, later, fixedBytes(32, 3), null);
                }
                return new SignalClientEngine.LibSignalClientEngine.FetchedPeerProfile(
                    peer.equals(first) ? "Ari" : "Blair", null, null);
            }, new SignalStorageService.HttpStorageClient());
        try {
            var latest = new SignalProtoWire.DecodedContent(null, null, List.of(), null, null, null,
                false, false, null, null, null, null, SignalProtoWire.FETCH_LATEST_STORAGE_MANIFEST, null, null);
            engine.ingestDecodedContent(acct, latest, acct.aci(), null, "start", 1000L);
            assertTrue(fetching.await(10, TimeUnit.SECONDS));
            store.recordPeerProfileKey(acct, second, fixedBytes(32, 2), null);
            engine.ingestDecodedContent(acct, latest, acct.aci(), null, "refresh", 1001L);
            engine.ingestDecodedContent(acct, latest, acct.aci(), null, "repeat", 1002L);
            resume.countDown();
            engine.awaitEnrichmentIdleForTest(10_000L);
            assertEquals("Ari", store.resolveContactDisplayName(first));
            assertEquals("Blair", store.resolveContactDisplayName(second));
            assertNull(store.resolveContactDisplayName(later));
        } finally {
            resume.countDown();
            engine.close();
        }
    }

    @Test
    public void peerProfileIngestionFetchesAvatarPersistsAcrossReloadPreservesOnSyncAndRateLimits() throws Exception {
        var file = temp.getRoot().toPath().resolve("profiles.enc");
        var cipher = SignalEncryptedStore.aesGcmCipher(new byte[32]);
        var store = new SignalEncryptedStore(file, cipher);
        UUID selfUuid = UUID.randomUUID();
        UUID peerUuid = UUID.randomUUID();
        String peerAci = peerUuid.toString();
        var acct = testAccount(selfUuid.toString(), null, null);
        store.saveAccount(acct);

        // Initial direct chat created from raw ACI message (previously showed "Signal contact" + dot pattern)
        store.recordMessage(peerAci, "direct", peerAci, null, peerAci, "m1", peerAci, peerAci, "inbound", "Hey there", 1000L, false);
        assertEquals(peerAci, store.findChat(peerAci).title());

        byte[] peerProfileKey = fixedBytes(32, 23);
        byte[] avatarJpeg = jpegBytes(120, 120, 0xff1188ee);
        byte[] encryptedAvatar = SignalAttachmentCrypto.encryptProfileAvatar(avatarJpeg, peerProfileKey, fixedBytes(12, 4));
        AtomicInteger profileCalls = new AtomicInteger(0);
        AtomicInteger avatarCalls = new AtomicInteger(0);

        SignalAttachmentCdnClient mockCdn = new SignalAttachmentCdnClient() {
            @Override public UploadResult upload(UploadForm form, byte[] ciphertext) {
                throw new UnsupportedOperationException();
            }

            @Override public byte[] download(int cdnNumber, String cdnKey, long cdnId, int maxBytes) {
                throw new UnsupportedOperationException();
            }

            @Override public byte[] downloadAvatar(String avatarUrl, int maxBytes) {
                avatarCalls.incrementAndGet();
                assertEquals("https://cdn.signal.org/profiles/maya-avatar", avatarUrl);
                return encryptedAvatar;
            }
        };

        SignalClientEngine.LibSignalClientEngine.PeerProfileFetcher mockFetcher = (aci, key) -> {
            profileCalls.incrementAndGet();
            assertEquals(peerAci, aci.toServiceIdString());
            assertArrayEquals(peerProfileKey, key);
            return new SignalClientEngine.LibSignalClientEngine.FetchedPeerProfile("Maya", "Lin", "profiles/maya-avatar");
        };

        var engine = new SignalClientEngine.LibSignalClientEngine(store, mockCdn, ignored -> {}, mockFetcher, new SignalStorageService.HttpStorageClient());
        try {
            // Silent DATA_FLAG_PROFILE_KEY_UPDATE (empty body) must still record profileKey and trigger profile + avatar fetch!
            SignalProtoWire.DataMessage keyUpdate = new SignalProtoWire.DataMessage(
                null, 2000L, null, List.of(), SignalProtoWire.DATA_FLAG_PROFILE_KEY_UPDATE, 0, null, null, null, 0, peerProfileKey
            );
            engine.ingestDecodedContent(acct, new SignalProtoWire.DecodedContent(keyUpdate, null), peerAci, null, "pk-update", 2000L);
            engine.awaitEnrichmentIdleForTest(5_000L);

            assertEquals(1, profileCalls.get());
            assertEquals(1, avatarCalls.get());
            assertEquals("Maya Lin", store.findChat(peerAci).title());
            assertEquals("Maya Lin", store.toPublicMessageJson(store.findMessage(peerAci, 1000L)).getString("senderName"));

            // Verify nativeChatList includes the real decrypted 64x64 JPEG thumbnail and nativeUniqueDirectName
            JSONObject chatRow = new JSONObject().put("chat", peerAci).put("title", "Maya Lin").put("kind", "DirectChat");
            byte[] reply = new JSONObject().put("chats", new JSONArray().put(chatRow)).toString().getBytes(StandardCharsets.UTF_8);
            JSONObject decorated = new JSONObject(new String(store.nativeChatList(acct, reply), StandardCharsets.UTF_8))
                .getJSONArray("chats").getJSONObject(0);
            assertTrue(decorated.getBoolean("nativeUniqueDirectName"));
            assertTrue(decorated.has("nativeContactThumbnail"));
            String savedThumbB64 = decorated.getString("nativeContactThumbnail");

            // A subsequent SyncMessage.Contacts WITHOUT a system avatar must NOT erase the CDN profile avatar!
            SignalProtoWire.ContactDetails emptySyncContact = new SignalProtoWire.ContactDetails(
                peerAci, "+14155550177", null, 0, false, 1, false, true, null, null
            );
            assertEquals(1, store.upsertSyncedContacts(acct, List.of(emptySyncContact), 5));
            JSONObject afterSync = new JSONObject(new String(store.nativeChatList(acct, reply), StandardCharsets.UTF_8))
                .getJSONArray("chats").getJSONObject(0);
            assertEquals(savedThumbB64, afterSync.getString("nativeContactThumbnail"));
            assertEquals("Maya Lin", store.findChat(peerAci).title());

            // Rate/TTL cache prevents redundant refetch within 6h TTL.
            assertFalse(engine.refreshPeerProfileNow(acct, peerAci, peerProfileKey, false));
            assertEquals(1, profileCalls.get());
        } finally {
            engine.close();
        }

        // Verify encrypted store reload preserves contactDirectory, display name, and profile avatar.
        var reloaded = new SignalEncryptedStore(file, cipher);
        assertEquals("Maya Lin", reloaded.findChat(peerAci).title());
        assertNotNull(reloaded.lookupContactDirectory(peerAci));
        assertEquals("Maya Lin", reloaded.lookupContactDirectory(peerAci).displayName());
        assertNotNull(reloaded.lookupContactDirectory(peerAci).thumbnail());

        // Wipe removes contactDirectory cleanly.
        reloaded.wipe();
        assertNull(reloaded.lookupContactDirectory(peerAci));
    }

    @Test
    public void failSoftAvatarDownloadStillPersistsPeerName() throws Exception {
        var file = temp.getRoot().toPath().resolve("failsoft.enc");
        var store = new SignalEncryptedStore(file, SignalEncryptedStore.aesGcmCipher(new byte[32]));
        UUID selfUuid = UUID.randomUUID();
        UUID peerUuid = UUID.randomUUID();
        String peerAci = peerUuid.toString();
        var acct = testAccount(selfUuid.toString(), null, null);
        store.saveAccount(acct);
        store.recordMessage(peerAci, "direct", peerAci, null, peerAci, "m1", peerAci, peerAci, "inbound", "Ping", 1000L, false);

        SignalAttachmentCdnClient failingCdn = new SignalAttachmentCdnClient() {
            @Override public UploadResult upload(UploadForm form, byte[] ciphertext) {
                throw new UnsupportedOperationException();
            }

            @Override public byte[] download(int cdnNumber, String cdnKey, long cdnId, int maxBytes) {
                throw new UnsupportedOperationException();
            }

            @Override public byte[] downloadAvatar(String avatarUrl, int maxBytes) throws IOException {
                throw new IOException("CDN temporarily unreachable");
            }
        };

        var engine = new SignalClientEngine.LibSignalClientEngine(
            store,
            failingCdn,
            ignored -> {},
            (aci, key) -> new SignalClientEngine.LibSignalClientEngine.FetchedPeerProfile("Jordan", "Park", "https://cdn.signal.org/profiles/jordan"),
            new SignalStorageService.HttpStorageClient()
        );
        try {
            byte[] pk = fixedBytes(32, 37);
            store.recordPeerProfileKey(acct, peerAci, pk, null);
            assertTrue(engine.refreshPeerProfileNow(acct, peerAci, pk, false));
            assertEquals("Jordan Park", store.findChat(peerAci).title());
        } finally {
            engine.close();
        }
    }

    @Test
    public void nonInboxDirectoryResolvesGroupSendersMirroredEditsAndLargeThumbnailBudget() throws Exception {
        var file = temp.getRoot().toPath().resolve("directory.enc");
        var store = new SignalEncryptedStore(file, SignalEncryptedStore.aesGcmCipher(new byte[32]));
        UUID selfUuid = UUID.randomUUID();
        UUID devonUuid = UUID.randomUUID();
        String devonAci = devonUuid.toString();
        var acct = testAccount(selfUuid.toString(), null, null);
        store.saveAccount(acct);

        // Non-inbox contact (no inboxPosition, not archived) is cached in directory WITHOUT cluttering inbox chats!
        SignalProtoWire.ContactDetails nonInboxContact = new SignalProtoWire.ContactDetails(
            devonAci, "+14155550142", "Devon Brooks", 0, false, 0, false, false, null, fixedBytes(32, 4)
        );
        assertEquals(0, store.upsertSyncedContacts(acct, List.of(nonInboxContact), 10));
        assertEquals(0, store.chatCount());
        assertEquals("Devon Brooks", store.resolveContactDisplayName(devonAci));

        // Group message from Devon immediately resolves senderName to "Devon Brooks" (and quote author too).
        byte[] groupMaster = fixedBytes(32, 50);
        String groupId = "group:" + Base64.getUrlEncoder().withoutPadding().encodeToString(groupMaster);
        var engine = new SignalClientEngine.LibSignalClientEngine(store, new SignalAttachmentCdnClient.HttpSignalAttachmentCdnClient());
        try {
            SignalProtoWire.DataMessage groupDm = new SignalProtoWire.DataMessage(
                "See you at 5", 3000L, groupMaster, List.of(), 0, 0,
                new SignalProtoWire.Quote(2000L, selfUuid.toString(), "On my way"), null, null, 0, null
            );
            engine.ingestDecodedContent(acct, new SignalProtoWire.DecodedContent(groupDm, null), devonAci, null, "gmsg1", 3000L);
            SignalEncryptedStore.MessageRecord stored = store.findMessage(groupId, 3000L);
            assertNotNull(stored);
            assertEquals("Devon Brooks", stored.senderName());
            JSONObject pub = store.toPublicMessageJson(stored);
            assertEquals("Devon Brooks", pub.getString("senderName"));
            assertEquals("You", pub.getJSONObject("quote").getString("author"));

            // Search finds the message by Devon's resolved name.
            assertEquals(1, store.searchMessages("Devon", 10).size());

            // SyncMessage.Sent to self sets "Note to Self", and SyncMessage.Sent with editMessage updates stored body!
            SignalProtoWire.DataMessage selfNote = new SignalProtoWire.DataMessage("Buy milk", 4000L, null, List.of());
            SignalProtoWire.SyncSentMessage sentNote = new SignalProtoWire.SyncSentMessage(selfUuid.toString(), null, 4000L, selfNote);
            engine.ingestDecodedContent(acct, new SignalProtoWire.DecodedContent(null, sentNote), selfUuid.toString(), null, "s1", 4000L);
            assertEquals("Note to Self", store.findChat(selfUuid.toString()).title());

            SignalProtoWire.EditMessage editNote = new SignalProtoWire.EditMessage(
                4000L, new SignalProtoWire.DataMessage("Buy oat milk", 4500L, null, List.of())
            );
            SignalProtoWire.SyncSentMessage sentEdit = new SignalProtoWire.SyncSentMessage(selfUuid.toString(), null, 4500L, null, editNote);
            engine.ingestDecodedContent(acct, new SignalProtoWire.DecodedContent(null, sentEdit), selfUuid.toString(), null, "s2", 4500L);
            assertEquals("Buy oat milk", store.findMessage(selfUuid.toString(), 4000L).text());
            assertEquals("Buy oat milk", store.findChat(selfUuid.toString()).lastMessage());

            // Verify nativeChatList budget exceeds the 32 KiB cap (supports 30+ avatars comfortably).
            Bitmap pattern = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888);
            for (int y = 0; y < 64; y++) {
                for (int x = 0; x < 64; x++) {
                    pattern.setPixel(x, y, 0xff000000 | ((x * 4) << 16) | ((y * 4) << 8) | (((x ^ y) * 3) & 0xff));
                }
            }
            ByteArrayOutputStream jpegOut = new ByteArrayOutputStream();
            assertTrue(pattern.compress(Bitmap.CompressFormat.JPEG, 92, jpegOut));
            pattern.recycle();
            SignalThumbnail bigThumb = SignalThumbnail.decode(jpegOut.toByteArray());
            assertNotNull(bigThumb);

            int count = Math.max(20, (36 * 1024) / Math.max(1, bigThumb.encoded.length()) + 2);
            JSONArray rows = new JSONArray();
            for (int i = 0; i < count; i++) {
                String peer = UUID.randomUUID().toString();
                store.recordMessage(peer, "direct", "Person " + i, null, peer, "m-" + i, peer, "Person " + i, "inbound", "hi", 5000L + i, false);
                store.applyPeerProfile(acct, peer, "Person " + i, bigThumb, 6000L);
                rows.put(new JSONObject().put("chat", peer).put("title", "Person " + i).put("kind", "DirectChat"));
            }
            byte[] response = new JSONObject().put("chats", rows).toString().getBytes(StandardCharsets.UTF_8);
            JSONArray decorated = new JSONObject(new String(store.nativeChatList(acct, response), StandardCharsets.UTF_8)).getJSONArray("chats");
            int thumbsAttached = 0;
            int totalEncodedBytes = 0;
            for (int i = 0; i < decorated.length(); i++) {
                if (decorated.getJSONObject(i).has("nativeContactThumbnail")) {
                    thumbsAttached += 1;
                    totalEncodedBytes += decorated.getJSONObject(i).getString("nativeContactThumbnail").length();
                }
            }
            assertEquals(count, thumbsAttached);
            assertTrue("Expected total native thumbnail payload > 32 KiB, got " + totalEncodedBytes, totalEncodedBytes > 32 * 1024);
        } finally {
            engine.close();
        }
    }

    private static HttpURLConnection stubConnection(URL url, int status, String location, byte[] body) {
        return new HttpURLConnection(url) {
            @Override public void disconnect() {}
            @Override public boolean usingProxy() { return false; }
            @Override public void connect() {}
            @Override public int getResponseCode() { return status; }
            @Override public String getHeaderField(String name) {
                return "Location".equalsIgnoreCase(name) ? location : null;
            }
            @Override public long getContentLengthLong() { return body.length; }
            @Override public InputStream getInputStream() { return new ByteArrayInputStream(body); }
        };
    }
}
