package ai.alphacompute.alphaphone.signal;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.junit.Test;

public class SignalBinaryServiceIdProtoTest {

    @Test
    public void decodeProvisionMessageReadsOfficialBinaryFields17And18IgnoringFields13To16And19() throws Exception {
        UUID aciUuid = UUID.fromString("11111111-2222-4333-8444-555555555555");
        UUID pniUuid = UUID.fromString("66666666-7777-4888-9999-aaaaaaaaaaaa");
        byte[] aciRaw16 = uuidBytes(aciUuid);
        byte[] pniRaw16 = uuidBytes(pniUuid);
        byte[] backupKey32 = new byte[32];
        Arrays.fill(backupKey32, (byte) 0x5a);
        byte[] mediaKey32 = new byte[32];
        Arrays.fill(mediaKey32, (byte) 0x3c);
        byte[] salt16 = new byte[16];
        Arrays.fill(salt16, (byte) 0x7e);

        ByteArrayOutputStream raw16Msg = new ByteArrayOutputStream();
        writeBytes(raw16Msg, 1, new byte[] { 0x05, 1, 2, 3 });
        writeBytes(raw16Msg, 2, new byte[] { 9, 8, 7, 6 });
        writeString(raw16Msg, 3, "+14155550199");
        writeString(raw16Msg, 4, "prov-ios-2026");
        writeString(raw16Msg, 5, "Signal-iOS");
        writeBytes(raw16Msg, 6, new byte[] { 4, 4, 4, 4 });
        writeVarint(raw16Msg, 7, 1L);
        writeVarint(raw16Msg, 9, 1L);
        writeBytes(raw16Msg, 11, new byte[] { 0x05, 4, 5, 6 });
        writeBytes(raw16Msg, 12, new byte[] { 6, 5, 4, 3 });
        writeBytes(raw16Msg, 14, backupKey32);
        writeString(raw16Msg, 15, "entropy-pool-value");
        writeBytes(raw16Msg, 16, mediaKey32);
        writeBytes(raw16Msg, 17, aciRaw16);
        writeBytes(raw16Msg, 18, pniRaw16);
        writeBytes(raw16Msg, 19, salt16);

        SignalProtoWire.ProvisionMessage decoded16 = SignalProtoWire.decodeProvisionMessage(raw16Msg.toByteArray());
        assertEquals(aciUuid.toString(), decoded16.aci());
        assertEquals("PNI:" + pniUuid, decoded16.pni());
        assertEquals("+14155550199", decoded16.number());
        assertEquals("prov-ios-2026", decoded16.provisioningCode());
        assertTrue(decoded16.readReceipts());

        ByteArrayOutputStream raw17Msg = new ByteArrayOutputStream();
        writeBytes(raw17Msg, 2, new byte[] { 9, 8, 7, 6 });
        writeString(raw17Msg, 4, "prov-ios-17b");
        writeBytes(raw17Msg, 17, serviceIdBytes((byte) 0x00, aciUuid));
        writeBytes(raw17Msg, 18, serviceIdBytes((byte) 0x01, pniUuid));

        SignalProtoWire.ProvisionMessage decoded17 = SignalProtoWire.decodeProvisionMessage(raw17Msg.toByteArray());
        assertEquals(aciUuid.toString(), decoded17.aci());
        assertEquals("PNI:" + pniUuid, decoded17.pni());
        assertEquals("prov-ios-17b", decoded17.provisioningCode());

        ByteArrayOutputStream wrongPrefixMsg = new ByteArrayOutputStream();
        writeBytes(wrongPrefixMsg, 17, serviceIdBytes((byte) 0x01, aciUuid));
        writeBytes(wrongPrefixMsg, 18, serviceIdBytes((byte) 0x02, pniUuid));
        SignalProtoWire.ProvisionMessage invalidPrefix = SignalProtoWire.decodeProvisionMessage(wrongPrefixMsg.toByteArray());
        assertNull(invalidPrefix.aci());
        assertNull(invalidPrefix.pni());
    }

    @Test
    public void decodeEnvelopeReadsOfficialBinaryFields19To21IgnoringStoryAndReportSpamToken() throws Exception {
        UUID srcAci = UUID.fromString("aaaaaaaa-1111-4222-8333-bbbbbbbbbbbb");
        UUID dstPni = UUID.fromString("cccccccc-2222-4333-9444-dddddddddddd");
        UUID serverGuid = UUID.fromString("eeeeeeee-3333-4444-a555-ffffffffffff");
        byte[] spamToken = new byte[16];
        Arrays.fill(spamToken, (byte) 0x19);
        byte[] payload = new byte[] { 0x33, 0x44, 0x55 };

        ByteArrayOutputStream env1 = new ByteArrayOutputStream();
        writeVarint(env1, 1, SignalProtoWire.ENVELOPE_TYPE_UNIDENTIFIED_SENDER);
        writeVarint(env1, 5, 1_765_000_000_000L);
        writeVarint(env1, 7, 2L);
        writeBytes(env1, 8, payload);
        writeVarint(env1, 10, 1_765_000_000_100L);
        writeVarint(env1, 16, 1L);
        writeBytes(env1, 17, spamToken);
        writeBytes(env1, 19, uuidBytes(srcAci));
        writeBytes(env1, 20, serviceIdBytes((byte) 0x01, dstPni));
        writeBytes(env1, 21, uuidBytes(serverGuid));

        SignalProtoWire.Envelope decoded1 = SignalProtoWire.decodeEnvelope(env1.toByteArray());
        assertEquals(SignalProtoWire.ENVELOPE_TYPE_UNIDENTIFIED_SENDER, decoded1.type());
        assertEquals(srcAci.toString(), decoded1.sourceServiceId());
        assertEquals("PNI:" + dstPni, decoded1.destinationServiceId());
        assertEquals(serverGuid.toString(), decoded1.serverGuid());
        assertEquals(2, decoded1.sourceDevice());
        assertArrayEquals(payload, decoded1.content());

        ByteArrayOutputStream env2 = new ByteArrayOutputStream();
        writeVarint(env2, 1, SignalProtoWire.ENVELOPE_TYPE_CIPHERTEXT);
        writeBytes(env2, 19, serviceIdBytes((byte) 0x00, srcAci));
        writeBytes(env2, 20, serviceIdBytes((byte) 0x00, dstPni));

        SignalProtoWire.Envelope decoded2 = SignalProtoWire.decodeEnvelope(env2.toByteArray());
        assertEquals(srcAci.toString(), decoded2.sourceServiceId());
        assertEquals(dstPni.toString(), decoded2.destinationServiceId());

        ByteArrayOutputStream env3 = new ByteArrayOutputStream();
        writeVarint(env3, 1, SignalProtoWire.ENVELOPE_TYPE_PREKEY_BUNDLE);
        writeBytes(env3, 19, serviceIdBytes((byte) 0x01, dstPni));

        SignalProtoWire.Envelope decoded3 = SignalProtoWire.decodeEnvelope(env3.toByteArray());
        assertEquals("PNI:" + dstPni, decoded3.sourceServiceId());
    }

    @Test
    public void decodeContentReadsQuoteField8ReactionField6SyncSentField12AndSyncReadField4() throws Exception {
        UUID quoteAuthor = UUID.fromString("12121212-3434-4567-89ab-cdef01234567");
        UUID reactAuthor = UUID.fromString("23232323-4545-4678-9abc-def012345678");
        UUID sentDestPni = UUID.fromString("34343434-5656-4789-abcd-ef0123456789");
        UUID readSender = UUID.fromString("45454545-6767-489a-bcde-f01234567890");
        byte[] groupId32 = new byte[32];
        Arrays.fill(groupId32, (byte) 0x42);

        ByteArrayOutputStream quote = new ByteArrayOutputStream();
        writeVarint(quote, 1, 1_765_000_001_000L);
        writeString(quote, 3, "Original note");
        writeBytes(quote, 8, uuidBytes(quoteAuthor));
        writeBytes(quote, 9, groupId32);

        ByteArrayOutputStream reaction = new ByteArrayOutputStream();
        writeString(reaction, 1, "+1");
        writeVarint(reaction, 5, 1_765_000_002_000L);
        writeBytes(reaction, 6, uuidBytes(reactAuthor));

        ByteArrayOutputStream dm = new ByteArrayOutputStream();
        writeString(dm, 1, "Replying now");
        writeVarint(dm, 7, 1_765_000_003_000L);
        writeBytes(dm, 8, quote.toByteArray());
        writeBytes(dm, 16, reaction.toByteArray());

        ByteArrayOutputStream sent = new ByteArrayOutputStream();
        writeVarint(sent, 2, 1_765_000_003_000L);
        writeBytes(sent, 3, dm.toByteArray());
        writeBytes(sent, 12, serviceIdBytes((byte) 0x01, sentDestPni));

        ByteArrayOutputStream read = new ByteArrayOutputStream();
        writeVarint(read, 2, 1_765_000_004_000L);
        writeBytes(read, 4, uuidBytes(readSender));

        ByteArrayOutputStream sync = new ByteArrayOutputStream();
        writeBytes(sync, 1, sent.toByteArray());
        writeBytes(sync, 5, read.toByteArray());

        ByteArrayOutputStream content = new ByteArrayOutputStream();
        writeBytes(content, 2, sync.toByteArray());

        SignalProtoWire.DecodedContent decoded = SignalProtoWire.decodeContent(content.toByteArray());
        assertNotNull(decoded.syncSentMessage());
        assertEquals("PNI:" + sentDestPni, decoded.syncSentMessage().destinationServiceId());
        assertNotNull(decoded.syncSentMessage().message().quote());
        assertEquals(quoteAuthor.toString(), decoded.syncSentMessage().message().quote().authorAci());
        assertNotNull(decoded.syncSentMessage().message().reaction());
        assertEquals(reactAuthor.toString(), decoded.syncSentMessage().message().reaction().targetAuthorAci());
        assertEquals(1, decoded.syncReadReceipts().size());
        assertEquals(readSender.toString(), decoded.syncReadReceipts().get(0).senderAci());
    }

    @Test
    public void encryptDeviceNameCiphertextAndServiceIdNormalizationWorkCleanly() throws Exception {
        byte[] ephPub = new byte[33];
        ephPub[0] = 0x05;
        Arrays.fill(ephPub, 1, 33, (byte) 0x11);
        byte[] masterSecret = new byte[32];
        Arrays.fill(masterSecret, (byte) 0x22);
        byte[] plainName = "Alpha Phone".getBytes(StandardCharsets.UTF_8);

        byte[] encoded = SignalProtoWire.encryptDeviceNameWithMasterSecret(ephPub, masterSecret, plainName);
        assertTrue(encoded.length <= 225);

        byte[] parsedEph = null;
        byte[] parsedIv = null;
        byte[] parsedCipher = null;
        int pos = 0;
        while (pos < encoded.length) {
            int tag = encoded[pos++] & 0xff;
            int field = tag >>> 3;
            int len = encoded[pos++] & 0xff;
            byte[] slice = Arrays.copyOfRange(encoded, pos, pos + len);
            pos += len;
            if (field == 1) parsedEph = slice;
            else if (field == 2) parsedIv = slice;
            else if (field == 3) parsedCipher = slice;
        }
        assertArrayEquals(ephPub, parsedEph);
        assertNotNull(parsedIv);
        assertEquals(16, parsedIv.length);
        assertNotNull(parsedCipher);

        Mac keyMac = Mac.getInstance("HmacSHA256");
        keyMac.init(new SecretKeySpec(masterSecret, "HmacSHA256"));
        byte[] cipherKeyKey = keyMac.doFinal("cipher".getBytes(StandardCharsets.UTF_8));
        Mac cipherMac = Mac.getInstance("HmacSHA256");
        cipherMac.init(new SecretKeySpec(cipherKeyKey, "HmacSHA256"));
        byte[] cipherKey = cipherMac.doFinal(parsedIv);
        Cipher decrypt = Cipher.getInstance("AES/CTR/NoPadding");
        decrypt.init(Cipher.DECRYPT_MODE, new SecretKeySpec(cipherKey, "AES"), new IvParameterSpec(new byte[16]));
        assertEquals("Alpha Phone", new String(decrypt.doFinal(parsedCipher), StandardCharsets.UTF_8));

        assertEquals(
            "11111111-2222-4333-8444-555555555555",
            SignalClientEngine.LibSignalClientEngine.normalizeAciServiceId("aci:11111111-2222-4333-8444-555555555555")
        );
        assertNull(SignalClientEngine.LibSignalClientEngine.normalizeAciServiceId("PNI:11111111-2222-4333-8444-555555555555"));
        assertEquals(
            "PNI:66666666-7777-4888-9999-aaaaaaaaaaaa",
            SignalClientEngine.LibSignalClientEngine.normalizePniServiceId("66666666-7777-4888-9999-aaaaaaaaaaaa")
        );
        assertTrue(SignalClientEngine.LibSignalClientEngine.matchesPniServiceId(
            "66666666-7777-4888-9999-aaaaaaaaaaaa",
            "PNI:66666666-7777-4888-9999-aaaaaaaaaaaa"
        ));
        assertTrue(SignalClientEngine.LibSignalClientEngine.matchesPniServiceId(
            "PNI:66666666-7777-4888-9999-aaaaaaaaaaaa",
            "66666666-7777-4888-9999-aaaaaaaaaaaa"
        ));
        assertFalse(SignalClientEngine.LibSignalClientEngine.matchesPniServiceId(
            "PNI:66666666-7777-4888-9999-aaaaaaaaaaaa",
            "11111111-2222-4333-8444-555555555555"
        ));
    }

    private static byte[] uuidBytes(UUID uuid) {
        ByteBuffer buf = ByteBuffer.allocate(16);
        buf.putLong(uuid.getMostSignificantBits());
        buf.putLong(uuid.getLeastSignificantBits());
        return buf.array();
    }

    private static byte[] serviceIdBytes(byte kind, UUID uuid) {
        byte[] raw = uuidBytes(uuid);
        byte[] out = new byte[17];
        out[0] = kind;
        System.arraycopy(raw, 0, out, 1, 16);
        return out;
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
