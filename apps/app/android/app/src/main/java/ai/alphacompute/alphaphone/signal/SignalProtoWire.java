package ai.alphacompute.alphaphone.signal;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.signal.libsignal.protocol.InvalidKeyException;
import org.signal.libsignal.protocol.ecc.ECPrivateKey;
import org.signal.libsignal.protocol.ecc.ECPublicKey;
import org.signal.libsignal.protocol.kdf.HKDF;

/**
 * Pure-Java Signal Protocol wire codec for Linked-Device provisioning ({@code ProvisionEnvelope},
 * {@code ProvisionMessage}), WebSocket {@code Envelope}, {@code Content} ({@code DataMessage} and
 * {@code SyncMessage.Sent}), Signal message padding, and official {@code sgnl://linkdevice} URIs.
 */
public final class SignalProtoWire {
    /** Official Signal production Unidentified Sender trust root public key (Base64, 33 bytes). */
    public static final String SIGNAL_PRODUCTION_TRUST_ROOT_B64 = "BXu6QIKVz5MA8gstzfOgUYGydUkspLieRmGnMbIGIC4a";

    /** Signal Envelope message types from SignalService.proto. */
    public static final int ENVELOPE_TYPE_CIPHERTEXT = 1;
    public static final int ENVELOPE_TYPE_PREKEY_BUNDLE = 3;
    public static final int ENVELOPE_TYPE_UNIDENTIFIED_SENDER = 6;
    public static final int ENVELOPE_TYPE_PLAINTEXT_CONTENT = 8;

    private static final byte PROVISION_CIPHER_VERSION = 0x01;
    private static final int PROVISION_IV_BYTES = 16;
    private static final int PROVISION_MAC_BYTES = 32;
    private static final byte[] PROVISION_HKDF_INFO = "TextSecure Provisioning Message".getBytes(StandardCharsets.UTF_8);

    private static final int WIRE_VARINT = 0;
    private static final int WIRE_FIXED64 = 1;
    private static final int WIRE_LENGTH_DELIMITED = 2;
    private static final int WIRE_FIXED32 = 5;

    private SignalProtoWire() {}

    /** Parsed Signal {@code ProvisionEnvelope} protobuf. */
    public record ProvisionEnvelope(byte[] publicKey, byte[] body) {}

    /** Parsed Signal {@code ProvisionMessage} protobuf sent by the primary Signal device. */
    public record ProvisionMessage(
        byte[] aciIdentityKeyPublic,
        byte[] aciIdentityKeyPrivate,
        byte[] pniIdentityKeyPublic,
        byte[] pniIdentityKeyPrivate,
        String aci,
        String pni,
        String number,
        String provisioningCode,
        String userAgent,
        byte[] profileKey,
        boolean readReceipts,
        int provisioningVersion
    ) {}

    /** Parsed Signal WebSocket {@code Envelope} protobuf. */
    public record Envelope(
        int type,
        String sourceServiceId,
        String sourceE164,
        int sourceDevice,
        long timestamp,
        byte[] content,
        String serverGuid,
        long serverTimestamp,
        String destinationServiceId
    ) {}

    /** Parsed Signal {@code AttachmentPointer} protobuf inside a {@code DataMessage}. */
    public record AttachmentPointer(
        long cdnId,
        String cdnKey,
        int cdnNumber,
        String contentType,
        byte[] key,
        int size,
        byte[] digest,
        String fileName,
        int flags,
        int width,
        int height,
        String caption,
        long uploadTimestamp
    ) {}

    /** Parsed Signal {@code DataMessage} text and attachment payload. */
    public record DataMessage(
        String body,
        long timestamp,
        byte[] groupMasterKey,
        List<AttachmentPointer> attachments
    ) {
        public DataMessage {
            attachments = attachments == null ? List.of() : List.copyOf(attachments);
        }

        public DataMessage(String body, long timestamp, byte[] groupMasterKey) {
            this(body, timestamp, groupMasterKey, List.of());
        }
    }

    /** Parsed Signal {@code SyncMessage.Sent} payload mirrored from a linked primary device. */
    public record SyncSentMessage(String destinationServiceId, String destinationE164, long timestamp, DataMessage message) {}

    /** Parsed Signal {@code Content} container holding either an inbound data message or a sync sent message. */
    public record DecodedContent(DataMessage dataMessage, SyncSentMessage syncSentMessage) {}

    /**
     * Builds the official Signal Linked-Device QR provisioning URI
     * ({@code sgnl://linkdevice?uuid=<uuid>&pub_key=<url_encoded_base64>}).
     */
    public static String buildProvisioningUri(String provisioningUuid, byte[] publicKeyBytes) {
        if (provisioningUuid == null || provisioningUuid.isBlank()) {
            throw new IllegalArgumentException("provisioningUuid must not be blank");
        }
        if (publicKeyBytes == null || publicKeyBytes.length != 33) {
            throw new IllegalArgumentException("publicKeyBytes must be a 33-byte Curve25519 serialized public key");
        }
        String encodedUuid = URLEncoder.encode(provisioningUuid.trim(), StandardCharsets.UTF_8);
        String encodedPubKey = URLEncoder.encode(
            Base64.getEncoder().encodeToString(publicKeyBytes),
            StandardCharsets.UTF_8
        );
        return "sgnl://linkdevice?uuid=" + encodedUuid + "&pub_key=" + encodedPubKey;
    }

    /** Applies Signal's standard {@code 0x80 || 0x00*} 160-byte bucket padding to plaintext {@code Content}. */
    public static byte[] padMessage(byte[] plaintext) {
        int len = plaintext == null ? 0 : plaintext.length;
        int paddedSize = (((len + 1) / 160) + 1) * 160 - 1;
        byte[] out = new byte[paddedSize];
        if (len > 0) {
            System.arraycopy(plaintext, 0, out, 0, len);
        }
        out[len] = (byte) 0x80;
        return out;
    }

    /** Strips Signal's standard {@code 0x80 || 0x00*} padding from decrypted {@code Content} bytes. */
    public static byte[] unpadMessage(byte[] padded) {
        if (padded == null || padded.length == 0) {
            return new byte[0];
        }
        int end = padded.length - 1;
        while (end >= 0 && padded[end] == 0x00) {
            end -= 1;
        }
        if (end < 0 || padded[end] != (byte) 0x80) {
            return Arrays.copyOf(padded, padded.length);
        }
        return Arrays.copyOf(padded, end);
    }

    /** Decrypts an incoming Signal {@code ProvisionEnvelope} using the bridge's Curve25519 ephemeral private key. */
    public static ProvisionMessage decryptProvisionEnvelope(byte[] envelopeBytes, ECPrivateKey ephemeralPrivateKey)
        throws IOException, GeneralSecurityException, InvalidKeyException {
        ProvisionEnvelope envelope = decodeProvisionEnvelope(envelopeBytes);
        if (envelope.publicKey() == null || envelope.publicKey().length == 0) {
            throw new IOException("ProvisionEnvelope missing primary public key");
        }
        if (envelope.body() == null || envelope.body().length < 1 + PROVISION_IV_BYTES + PROVISION_MAC_BYTES + 16) {
            throw new IOException("ProvisionEnvelope body truncated");
        }
        ECPublicKey primaryPublic = new ECPublicKey(envelope.publicKey());
        byte[] sharedSecret = ephemeralPrivateKey.calculateAgreement(primaryPublic);
        byte[] derived = HKDF.deriveSecrets(sharedSecret, PROVISION_HKDF_INFO, 64);
        byte[] plaintext = decryptProvisionBodyWithDerivedKey(envelope.body(), derived);
        return decodeProvisionMessage(plaintext);
    }

    /**
     * Verifies HMAC-SHA256 and decrypts a {@code ProvisionEnvelope.body} frame using the 64-byte
     * HKDF-derived {@code aesKey || macKey} material.
     */
    public static byte[] decryptProvisionBodyWithDerivedKey(byte[] body, byte[] derivedKey64)
        throws IOException, GeneralSecurityException {
        if (derivedKey64 == null || derivedKey64.length != 64) {
            throw new IllegalArgumentException("derivedKey64 must be 64 bytes");
        }
        if (body == null || body.length < 1 + PROVISION_IV_BYTES + PROVISION_MAC_BYTES + 16) {
            throw new IOException("ProvisionEnvelope body too short");
        }
        if (body[0] != PROVISION_CIPHER_VERSION) {
            throw new IOException("Unsupported ProvisionEnvelope version: " + (body[0] & 0xff));
        }
        byte[] aesKey = Arrays.copyOfRange(derivedKey64, 0, 32);
        byte[] macKey = Arrays.copyOfRange(derivedKey64, 32, 64);
        int macOffset = body.length - PROVISION_MAC_BYTES;
        byte[] expectedMac = Arrays.copyOfRange(body, macOffset, body.length);

        Mac hmac = Mac.getInstance("HmacSHA256");
        hmac.init(new SecretKeySpec(macKey, "HmacSHA256"));
        hmac.update(body, 0, macOffset);
        byte[] actualMac = hmac.doFinal();
        if (!MessageDigest.isEqual(expectedMac, actualMac)) {
            throw new GeneralSecurityException("ProvisionEnvelope HMAC verification failed");
        }

        byte[] iv = Arrays.copyOfRange(body, 1, 1 + PROVISION_IV_BYTES);
        int cipherOffset = 1 + PROVISION_IV_BYTES;
        int cipherLen = macOffset - cipherOffset;
        Cipher aes = Cipher.getInstance("AES/CBC/PKCS5Padding");
        aes.init(Cipher.DECRYPT_MODE, new SecretKeySpec(aesKey, "AES"), new IvParameterSpec(iv));
        return aes.doFinal(body, cipherOffset, cipherLen);
    }

    /** Encodes a {@code ProvisionEnvelope} protobuf (used in protocol tests and transport verification). */
    public static byte[] encodeProvisionEnvelope(byte[] publicKey, byte[] body) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (publicKey != null) writeBytesField(out, 1, publicKey);
        if (body != null) writeBytesField(out, 2, body);
        return out.toByteArray();
    }

    /** Decodes a {@code ProvisionEnvelope} protobuf. */
    public static ProvisionEnvelope decodeProvisionEnvelope(byte[] bytes) throws IOException {
        byte[] publicKey = null;
        byte[] body = null;
        ProtoReader reader = new ProtoReader(bytes);
        while (reader.hasNext()) {
            int tag = (int) reader.readVarint();
            int field = tag >>> 3;
            int wire = tag & 0x07;
            if (field == 1 && wire == WIRE_LENGTH_DELIMITED) {
                publicKey = reader.readBytes();
            } else if (field == 2 && wire == WIRE_LENGTH_DELIMITED) {
                body = reader.readBytes();
            } else {
                reader.skip(wire);
            }
        }
        return new ProvisionEnvelope(publicKey, body);
    }

    /** Encodes a {@code ProvisionMessage} protobuf. */
    public static byte[] encodeProvisionMessage(ProvisionMessage msg) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (msg.aciIdentityKeyPublic() != null) writeBytesField(out, 1, msg.aciIdentityKeyPublic());
        if (msg.aciIdentityKeyPrivate() != null) writeBytesField(out, 2, msg.aciIdentityKeyPrivate());
        if (msg.number() != null) writeStringField(out, 3, msg.number());
        if (msg.provisioningCode() != null) writeStringField(out, 4, msg.provisioningCode());
        if (msg.userAgent() != null) writeStringField(out, 5, msg.userAgent());
        if (msg.profileKey() != null) writeBytesField(out, 6, msg.profileKey());
        if (msg.readReceipts()) writeVarintField(out, 7, 1L);
        if (msg.aci() != null) writeStringField(out, 8, msg.aci());
        if (msg.provisioningVersion() > 0) writeVarintField(out, 9, msg.provisioningVersion());
        if (msg.pni() != null) writeStringField(out, 10, msg.pni());
        if (msg.pniIdentityKeyPublic() != null) writeBytesField(out, 11, msg.pniIdentityKeyPublic());
        if (msg.pniIdentityKeyPrivate() != null) writeBytesField(out, 12, msg.pniIdentityKeyPrivate());
        return out.toByteArray();
    }

    /** Decodes a {@code ProvisionMessage} protobuf. */
    public static ProvisionMessage decodeProvisionMessage(byte[] bytes) throws IOException {
        byte[] aciPub = null;
        byte[] aciPriv = null;
        byte[] pniPub = null;
        byte[] pniPriv = null;
        String aci = null;
        String pni = null;
        String number = null;
        String provisioningCode = null;
        String userAgent = null;
        byte[] profileKey = null;
        boolean readReceipts = false;
        int version = 0;

        ProtoReader reader = new ProtoReader(bytes);
        while (reader.hasNext()) {
            int tag = (int) reader.readVarint();
            int field = tag >>> 3;
            int wire = tag & 0x07;
            switch (field) {
                case 1 -> aciPub = readBytesOrSkip(reader, wire);
                case 2 -> aciPriv = readBytesOrSkip(reader, wire);
                case 3 -> number = readStringOrSkip(reader, wire);
                case 4 -> provisioningCode = readStringOrSkip(reader, wire);
                case 5 -> userAgent = readStringOrSkip(reader, wire);
                case 6 -> profileKey = readBytesOrSkip(reader, wire);
                case 7 -> readReceipts = readVarintOrSkip(reader, wire) != 0L;
                case 8 -> aci = readStringOrSkip(reader, wire);
                case 9 -> version = (int) readVarintOrSkip(reader, wire);
                case 10 -> pni = readStringOrSkip(reader, wire);
                case 11 -> pniPub = readBytesOrSkip(reader, wire);
                case 12 -> pniPriv = readBytesOrSkip(reader, wire);
                default -> reader.skip(wire);
            }
        }
        return new ProvisionMessage(
            aciPub, aciPriv, pniPub, pniPriv, aci, pni, number, provisioningCode, userAgent, profileKey, readReceipts, version
        );
    }

    /** Decodes an incoming Signal WebSocket {@code Envelope} protobuf. */
    public static Envelope decodeEnvelope(byte[] bytes) throws IOException {
        int type = 0;
        String sourceServiceId = null;
        String sourceE164 = null;
        int sourceDevice = 1;
        long timestamp = 0L;
        byte[] content = null;
        String serverGuid = null;
        long serverTimestamp = 0L;
        String destinationServiceId = null;

        ProtoReader reader = new ProtoReader(bytes);
        while (reader.hasNext()) {
            int tag = (int) reader.readVarint();
            int field = tag >>> 3;
            int wire = tag & 0x07;
            switch (field) {
                case 1 -> type = (int) readVarintOrSkip(reader, wire);
                case 2 -> sourceE164 = readStringOrSkip(reader, wire);
                case 5 -> timestamp = readVarintOrSkip(reader, wire);
                case 7 -> sourceDevice = (int) readVarintOrSkip(reader, wire);
                case 8 -> content = readBytesOrSkip(reader, wire);
                case 9 -> serverGuid = readStringOrSkip(reader, wire);
                case 10 -> serverTimestamp = readVarintOrSkip(reader, wire);
                case 11 -> sourceServiceId = readStringOrSkip(reader, wire);
                case 13 -> destinationServiceId = readStringOrSkip(reader, wire);
                default -> reader.skip(wire);
            }
        }
        return new Envelope(
            type, sourceServiceId, sourceE164, sourceDevice, timestamp, content, serverGuid, serverTimestamp, destinationServiceId
        );
    }

    /** Encodes a Signal {@code Envelope} protobuf. */
    public static byte[] encodeEnvelope(Envelope envelope) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (envelope.type() != 0) writeVarintField(out, 1, envelope.type());
        if (envelope.sourceE164() != null) writeStringField(out, 2, envelope.sourceE164());
        if (envelope.timestamp() != 0L) writeVarintField(out, 5, envelope.timestamp());
        if (envelope.sourceDevice() != 0) writeVarintField(out, 7, envelope.sourceDevice());
        if (envelope.content() != null) writeBytesField(out, 8, envelope.content());
        if (envelope.serverGuid() != null) writeStringField(out, 9, envelope.serverGuid());
        if (envelope.serverTimestamp() != 0L) writeVarintField(out, 10, envelope.serverTimestamp());
        if (envelope.sourceServiceId() != null) writeStringField(out, 11, envelope.sourceServiceId());
        if (envelope.destinationServiceId() != null) writeStringField(out, 13, envelope.destinationServiceId());
        return out.toByteArray();
    }

    /** Encodes a Signal {@code Content} protobuf containing a text {@code DataMessage}. */
    public static byte[] encodeTextDataContent(String body, long timestamp) {
        return encodeDataContent(body, timestamp, List.of());
    }

    /** Encodes a Signal {@code Content} protobuf containing a {@code DataMessage} with optional text and attachments. */
    public static byte[] encodeDataContent(String body, long timestamp, List<AttachmentPointer> attachments) {
        byte[] dataMsg = encodeDataMessage(body, timestamp, attachments);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeBytesField(out, 1, dataMsg);
        return out.toByteArray();
    }

    /** Encodes a Signal {@code Content} protobuf containing a {@code SyncMessage.Sent} copy for linked sibling devices. */
    public static byte[] encodeSyncSentContent(String destinationServiceId, String destinationE164, String body, long timestamp) {
        return encodeSyncSentContent(destinationServiceId, destinationE164, body, timestamp, List.of());
    }

    /** Encodes a Signal {@code Content} protobuf containing a {@code SyncMessage.Sent} copy with optional attachments. */
    public static byte[] encodeSyncSentContent(
        String destinationServiceId,
        String destinationE164,
        String body,
        long timestamp,
        List<AttachmentPointer> attachments
    ) {
        byte[] dataMsg = encodeDataMessage(body, timestamp, attachments);
        ByteArrayOutputStream sent = new ByteArrayOutputStream();
        if (destinationE164 != null && !destinationE164.isEmpty()) {
            writeStringField(sent, 1, destinationE164);
        }
        writeVarintField(sent, 2, timestamp);
        writeBytesField(sent, 3, dataMsg);
        if (destinationServiceId != null && !destinationServiceId.isEmpty()) {
            writeStringField(sent, 7, destinationServiceId);
        }
        ByteArrayOutputStream sync = new ByteArrayOutputStream();
        writeBytesField(sync, 1, sent.toByteArray());
        ByteArrayOutputStream content = new ByteArrayOutputStream();
        writeBytesField(content, 2, sync.toByteArray());
        return content.toByteArray();
    }

    /** Decodes a Signal {@code Content} protobuf (extracting {@code DataMessage} and/or {@code SyncMessage.Sent}). */
    public static DecodedContent decodeContent(byte[] contentBytes) throws IOException {
        DataMessage dataMessage = null;
        SyncSentMessage syncSentMessage = null;
        ProtoReader reader = new ProtoReader(contentBytes);
        while (reader.hasNext()) {
            int tag = (int) reader.readVarint();
            int field = tag >>> 3;
            int wire = tag & 0x07;
            if (field == 1 && wire == WIRE_LENGTH_DELIMITED) {
                dataMessage = decodeDataMessage(reader.readBytes());
            } else if (field == 2 && wire == WIRE_LENGTH_DELIMITED) {
                syncSentMessage = decodeSyncMessageSent(reader.readBytes());
            } else {
                reader.skip(wire);
            }
        }
        return new DecodedContent(dataMessage, syncSentMessage);
    }

    private static byte[] encodeDataMessage(String body, long timestamp, List<AttachmentPointer> attachments) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (body != null) {
            writeStringField(out, 1, body);
        }
        if (attachments != null) {
            for (AttachmentPointer pointer : attachments) {
                if (pointer != null) {
                    writeBytesField(out, 2, encodeAttachmentPointer(pointer));
                }
            }
        }
        if (timestamp > 0L) {
            writeVarintField(out, 7, timestamp);
        }
        return out.toByteArray();
    }

    /** Encodes a Signal {@code AttachmentPointer} protobuf. */
    public static byte[] encodeAttachmentPointer(AttachmentPointer pointer) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (pointer.cdnKey() != null && !pointer.cdnKey().isEmpty()) {
            writeStringField(out, 15, pointer.cdnKey());
        } else if (pointer.cdnId() > 0L) {
            writeFixed64Field(out, 1, pointer.cdnId());
        }
        if (pointer.contentType() != null && !pointer.contentType().isEmpty()) {
            writeStringField(out, 2, pointer.contentType());
        }
        if (pointer.key() != null && pointer.key().length > 0) {
            writeBytesField(out, 3, pointer.key());
        }
        if (pointer.size() > 0) {
            writeVarintField(out, 4, pointer.size());
        }
        if (pointer.digest() != null && pointer.digest().length > 0) {
            writeBytesField(out, 6, pointer.digest());
        }
        if (pointer.fileName() != null && !pointer.fileName().isEmpty()) {
            writeStringField(out, 7, pointer.fileName());
        }
        if (pointer.flags() != 0) {
            writeVarintField(out, 8, pointer.flags() & 0xffff_ffffL);
        }
        if (pointer.width() > 0) {
            writeVarintField(out, 9, pointer.width());
        }
        if (pointer.height() > 0) {
            writeVarintField(out, 10, pointer.height());
        }
        if (pointer.caption() != null && !pointer.caption().isEmpty()) {
            writeStringField(out, 11, pointer.caption());
        }
        if (pointer.uploadTimestamp() > 0L) {
            writeVarintField(out, 13, pointer.uploadTimestamp());
        }
        if (pointer.cdnNumber() > 0) {
            writeVarintField(out, 14, pointer.cdnNumber());
        }
        return out.toByteArray();
    }

    /** Decodes a Signal {@code AttachmentPointer} protobuf. */
    public static AttachmentPointer decodeAttachmentPointer(byte[] bytes) throws IOException {
        long cdnId = 0L;
        String cdnKey = null;
        int cdnNumber = 0;
        String contentType = null;
        byte[] key = null;
        int size = 0;
        byte[] digest = null;
        String fileName = null;
        int flags = 0;
        int width = 0;
        int height = 0;
        String caption = null;
        long uploadTimestamp = 0L;

        ProtoReader reader = new ProtoReader(bytes);
        while (reader.hasNext()) {
            int tag = (int) reader.readVarint();
            int field = tag >>> 3;
            int wire = tag & 0x07;
            switch (field) {
                case 1 -> {
                    if (wire == WIRE_FIXED64) {
                        cdnId = reader.readFixed64();
                    } else if (wire == WIRE_VARINT) {
                        cdnId = reader.readVarint();
                    } else {
                        reader.skip(wire);
                    }
                }
                case 2 -> contentType = readStringOrSkip(reader, wire);
                case 3 -> key = readBytesOrSkip(reader, wire);
                case 4 -> size = (int) readVarintOrSkip(reader, wire);
                case 6 -> digest = readBytesOrSkip(reader, wire);
                case 7 -> fileName = readStringOrSkip(reader, wire);
                case 8 -> flags = (int) readVarintOrSkip(reader, wire);
                case 9 -> width = (int) readVarintOrSkip(reader, wire);
                case 10 -> height = (int) readVarintOrSkip(reader, wire);
                case 11 -> caption = readStringOrSkip(reader, wire);
                case 13 -> uploadTimestamp = readVarintOrSkip(reader, wire);
                case 14 -> cdnNumber = (int) readVarintOrSkip(reader, wire);
                case 15 -> cdnKey = readStringOrSkip(reader, wire);
                default -> reader.skip(wire);
            }
        }
        return new AttachmentPointer(
            cdnId,
            cdnKey,
            cdnNumber,
            contentType,
            key,
            size,
            digest,
            fileName,
            flags,
            width,
            height,
            caption,
            uploadTimestamp
        );
    }

    private static DataMessage decodeDataMessage(byte[] bytes) throws IOException {
        String body = null;
        long timestamp = 0L;
        byte[] groupMasterKey = null;
        List<AttachmentPointer> attachments = new ArrayList<>();
        ProtoReader reader = new ProtoReader(bytes);
        while (reader.hasNext()) {
            int tag = (int) reader.readVarint();
            int field = tag >>> 3;
            int wire = tag & 0x07;
            if (field == 1 && wire == WIRE_LENGTH_DELIMITED) {
                body = reader.readString();
            } else if (field == 2 && wire == WIRE_LENGTH_DELIMITED) {
                attachments.add(decodeAttachmentPointer(reader.readBytes()));
            } else if (field == 7 && wire == WIRE_VARINT) {
                timestamp = reader.readVarint();
            } else if (field == 15 && wire == WIRE_LENGTH_DELIMITED) {
                groupMasterKey = decodeGroupV2MasterKey(reader.readBytes());
            } else {
                reader.skip(wire);
            }
        }
        return new DataMessage(body, timestamp, groupMasterKey, attachments);
    }

    private static byte[] decodeGroupV2MasterKey(byte[] groupContextBytes) throws IOException {
        ProtoReader reader = new ProtoReader(groupContextBytes);
        while (reader.hasNext()) {
            int tag = (int) reader.readVarint();
            int field = tag >>> 3;
            int wire = tag & 0x07;
            if (field == 1 && wire == WIRE_LENGTH_DELIMITED) {
                return reader.readBytes();
            }
            reader.skip(wire);
        }
        return null;
    }

    private static SyncSentMessage decodeSyncMessageSent(byte[] syncBytes) throws IOException {
        ProtoReader reader = new ProtoReader(syncBytes);
        while (reader.hasNext()) {
            int tag = (int) reader.readVarint();
            int field = tag >>> 3;
            int wire = tag & 0x07;
            if (field == 1 && wire == WIRE_LENGTH_DELIMITED) {
                return decodeSentRecord(reader.readBytes());
            }
            reader.skip(wire);
        }
        return null;
    }

    private static SyncSentMessage decodeSentRecord(byte[] sentBytes) throws IOException {
        String destinationE164 = null;
        String destinationServiceId = null;
        long timestamp = 0L;
        DataMessage message = null;
        ProtoReader reader = new ProtoReader(sentBytes);
        while (reader.hasNext()) {
            int tag = (int) reader.readVarint();
            int field = tag >>> 3;
            int wire = tag & 0x07;
            if (field == 1 && wire == WIRE_LENGTH_DELIMITED) {
                destinationE164 = reader.readString();
            } else if (field == 2 && wire == WIRE_VARINT) {
                timestamp = reader.readVarint();
            } else if (field == 3 && wire == WIRE_LENGTH_DELIMITED) {
                message = decodeDataMessage(reader.readBytes());
            } else if (field == 7 && wire == WIRE_LENGTH_DELIMITED) {
                destinationServiceId = reader.readString();
            } else {
                reader.skip(wire);
            }
        }
        return new SyncSentMessage(destinationServiceId, destinationE164, timestamp, message);
    }

    private static void writeVarintField(ByteArrayOutputStream out, int fieldNumber, long value) {
        writeRawVarint(out, ((long) fieldNumber << 3) | WIRE_VARINT);
        writeRawVarint(out, value);
    }

    private static void writeFixed64Field(ByteArrayOutputStream out, int fieldNumber, long value) {
        writeRawVarint(out, ((long) fieldNumber << 3) | WIRE_FIXED64);
        for (int i = 0; i < 8; i++) {
            out.write((int) ((value >>> (i * 8)) & 0xffL));
        }
    }

    private static void writeStringField(ByteArrayOutputStream out, int fieldNumber, String value) {
        writeBytesField(out, fieldNumber, value.getBytes(StandardCharsets.UTF_8));
    }

    private static void writeBytesField(ByteArrayOutputStream out, int fieldNumber, byte[] value) {
        writeRawVarint(out, ((long) fieldNumber << 3) | WIRE_LENGTH_DELIMITED);
        writeRawVarint(out, value.length);
        out.write(value, 0, value.length);
    }

    private static void writeRawVarint(ByteArrayOutputStream out, long value) {
        long current = value;
        while ((current & ~0x7fL) != 0L) {
            out.write((int) ((current & 0x7fL) | 0x80L));
            current >>>= 7;
        }
        out.write((int) current);
    }

    private static byte[] readBytesOrSkip(ProtoReader reader, int wire) throws IOException {
        if (wire == WIRE_LENGTH_DELIMITED) return reader.readBytes();
        reader.skip(wire);
        return null;
    }

    private static String readStringOrSkip(ProtoReader reader, int wire) throws IOException {
        if (wire == WIRE_LENGTH_DELIMITED) return reader.readString();
        reader.skip(wire);
        return null;
    }

    private static long readVarintOrSkip(ProtoReader reader, int wire) throws IOException {
        if (wire == WIRE_VARINT) return reader.readVarint();
        reader.skip(wire);
        return 0L;
    }

    private static final class ProtoReader {
        private final byte[] buf;
        private int pos;

        ProtoReader(byte[] buf) {
            this.buf = buf == null ? new byte[0] : buf;
        }

        boolean hasNext() {
            return pos < buf.length;
        }

        long readVarint() throws IOException {
            long result = 0L;
            int shift = 0;
            while (pos < buf.length && shift < 64) {
                int b = buf[pos++] & 0xff;
                result |= (long) (b & 0x7f) << shift;
                if ((b & 0x80) == 0) {
                    return result;
                }
                shift += 7;
            }
            throw new IOException("Malformed protobuf varint");
        }

        byte[] readBytes() throws IOException {
            long length = readVarint();
            if (length < 0L || length > buf.length - pos) {
                throw new IOException("Malformed protobuf length-delimited field");
            }
            int len = (int) length;
            byte[] slice = Arrays.copyOfRange(buf, pos, pos + len);
            pos += len;
            return slice;
        }

        String readString() throws IOException {
            return new String(readBytes(), StandardCharsets.UTF_8);
        }

        void skip(int wire) throws IOException {
            switch (wire) {
                case WIRE_VARINT -> readVarint();
                case WIRE_FIXED64 -> advance(8);
                case WIRE_LENGTH_DELIMITED -> {
                    long len = readVarint();
                    if (len < 0L || len > buf.length - pos) {
                        throw new IOException("Invalid protobuf skip length");
                    }
                    pos += (int) len;
                }
                case WIRE_FIXED32 -> advance(4);
                default -> throw new IOException("Unsupported protobuf wire type: " + wire);
            }
        }

        long readFixed64() throws IOException {
            if (pos + 8 > buf.length) {
                throw new IOException("Truncated protobuf fixed64 field");
            }
            long result = 0L;
            for (int i = 0; i < 8; i++) {
                result |= ((long) (buf[pos++] & 0xff)) << (i * 8);
            }
            return result;
        }

        private void advance(int count) throws IOException {
            if (pos + count > buf.length) {
                throw new IOException("Truncated protobuf fixed field");
            }
            pos += count;
        }
    }
}
