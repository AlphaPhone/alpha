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
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.signal.libsignal.protocol.IdentityKeyPair;
import org.signal.libsignal.protocol.InvalidKeyException;
import org.signal.libsignal.protocol.ecc.ECKeyPair;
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

    /** Fixed byte length of a Signal zkgroup ProfileKey. */
    public static final int PROFILE_KEY_BYTES = 32;
    /** Fixed byte length of a Signal Storage Service master key or storage key. */
    public static final int STORAGE_KEY_BYTES = 32;

    /** Signal SyncMessage.FetchLatest types from SignalService.proto. */
    public static final int FETCH_LATEST_UNKNOWN = 0;
    public static final int FETCH_LATEST_LOCAL_PROFILE = 1;
    public static final int FETCH_LATEST_STORAGE_MANIFEST = 2;
    public static final int FETCH_LATEST_SUBSCRIPTION_STATUS = 3;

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
        int provisioningVersion,
        String accountEntropyPool,
        byte[] masterKey
    ) {
        public ProvisionMessage {
            profileKey = profileKey == null ? null : Arrays.copyOf(profileKey, profileKey.length);
            masterKey = masterKey == null ? null : Arrays.copyOf(masterKey, masterKey.length);
        }

        public ProvisionMessage(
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
        ) {
            this(
                aciIdentityKeyPublic, aciIdentityKeyPrivate, pniIdentityKeyPublic, pniIdentityKeyPrivate,
                aci, pni, number, provisioningCode, userAgent, profileKey, readReceipts, provisioningVersion,
                null, null
            );
        }
    }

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

    /** AttachmentPointer flags. */
    public static final int ATTACHMENT_FLAG_VOICE_MESSAGE = 1;

    /** Signal DataMessage flags. */
    public static final int DATA_FLAG_END_SESSION = 1;
    public static final int DATA_FLAG_EXPIRATION_TIMER_UPDATE = 2;
    public static final int DATA_FLAG_PROFILE_KEY_UPDATE = 4;

    /** Signal ReceiptMessage types. */
    public static final int RECEIPT_TYPE_DELIVERY = 0;
    public static final int RECEIPT_TYPE_READ = 1;
    public static final int RECEIPT_TYPE_VIEWED = 2;

    /** Signal TypingMessage actions. */
    public static final int TYPING_ACTION_STARTED = 0;
    public static final int TYPING_ACTION_STOPPED = 1;

    /** Signal SyncMessage.Request types from SignalService.proto. */
    public static final int SYNC_REQUEST_UNKNOWN = 0;
    public static final int SYNC_REQUEST_CONTACTS = 1;
    // Request type 2 (GROUPS) is reserved. Continue to accept v1 inbound group records.
    public static final int SYNC_REQUEST_BLOCKED = 3;
    public static final int SYNC_REQUEST_CONFIGURATION = 4;
    public static final int SYNC_REQUEST_KEYS = 5;

    /** Parsed Signal {@code DataMessage.Quote} protobuf. */
    public record Quote(long id, String authorAci, String text) {}

    /** Parsed Signal {@code DataMessage.Reaction} protobuf. */
    public record Reaction(String emoji, boolean remove, String targetAuthorAci, long targetSentTimestamp) {}

    /** Parsed Signal {@code DataMessage.Delete} protobuf. */
    public record Delete(long targetSentTimestamp) {}

    /** Parsed Signal {@code DataMessage} text, attachments, quote, reaction, delete, timer, profileKey, and group payload. */
    public record DataMessage(
        String body,
        long timestamp,
        byte[] groupMasterKey,
        List<AttachmentPointer> attachments,
        int flags,
        int expireTimer,
        Quote quote,
        Reaction reaction,
        Delete delete,
        int groupRevision,
        byte[] profileKey
    ) {
        public DataMessage {
            groupMasterKey = groupMasterKey == null ? null : Arrays.copyOf(groupMasterKey, groupMasterKey.length);
            attachments = attachments == null ? List.of() : List.copyOf(attachments);
            profileKey = (profileKey != null && profileKey.length == PROFILE_KEY_BYTES)
                ? Arrays.copyOf(profileKey, PROFILE_KEY_BYTES)
                : null;
        }

        public DataMessage(
            String body,
            long timestamp,
            byte[] groupMasterKey,
            List<AttachmentPointer> attachments,
            int flags,
            int expireTimer,
            Quote quote,
            Reaction reaction,
            Delete delete,
            int groupRevision
        ) {
            this(body, timestamp, groupMasterKey, attachments, flags, expireTimer, quote, reaction, delete, groupRevision, null);
        }

        public DataMessage(String body, long timestamp, byte[] groupMasterKey, List<AttachmentPointer> attachments) {
            this(body, timestamp, groupMasterKey, attachments, 0, 0, null, null, null, 0, null);
        }

        public DataMessage(String body, long timestamp, byte[] groupMasterKey) {
            this(body, timestamp, groupMasterKey, List.of(), 0, 0, null, null, null, 0, null);
        }
    }

    /** Parsed Signal {@code SyncMessage.Sent} payload mirrored from a linked primary device. */
    public record SyncSentMessage(
        String destinationServiceId,
        String destinationE164,
        long timestamp,
        DataMessage message,
        EditMessage editMessage
    ) {
        public SyncSentMessage(String destinationServiceId, String destinationE164, long timestamp, DataMessage message) {
            this(destinationServiceId, destinationE164, timestamp, message, null);
        }
    }

    /** Parsed Signal {@code SyncMessage.Keys} payload carrying Storage Service entropy or keys. */
    public record SyncKeys(byte[] storageServiceKey, byte[] masterKey, String accountEntropyPool) {
        public SyncKeys {
            storageServiceKey = (storageServiceKey != null && storageServiceKey.length == STORAGE_KEY_BYTES)
                ? Arrays.copyOf(storageServiceKey, STORAGE_KEY_BYTES)
                : null;
            masterKey = (masterKey != null && masterKey.length == STORAGE_KEY_BYTES)
                ? Arrays.copyOf(masterKey, STORAGE_KEY_BYTES)
                : null;
            accountEntropyPool = (accountEntropyPool == null || accountEntropyPool.isBlank())
                ? null
                : accountEntropyPool.trim();
        }
    }

    /** Parsed Signal {@code SyncMessage.Read} receipt mirrored from another linked device. */
    public record SyncReadReceipt(String senderAci, long timestamp) {}

    /** Parsed Signal {@code SyncMessage.Configuration} privacy choices; null fields were not sent. */
    public record SyncConfiguration(Boolean readReceipts, Boolean typingIndicators) {}

    /** Parsed Signal {@code SyncMessage.Request} payload requesting sync data from the primary device. */
    public record SyncRequest(int type) {}

    /** Parsed Signal {@code SyncMessage.Contacts} metadata and encrypted attachment pointer. */
    public record SyncContacts(AttachmentPointer blob, boolean complete) {}

    /** Parsed Signal {@code SyncMessage.Groups} encrypted attachment pointer. */
    public record SyncGroups(AttachmentPointer blob) {}

    /** Parsed Signal {@code ContactDetails} entry from a decrypted {@code SyncMessage.Contacts} stream. */
    public record ContactDetails(
        String aci,
        String number,
        String name,
        int expireTimer,
        boolean blocked,
        int inboxPosition,
        boolean archived,
        boolean hasInboxPosition,
        SignalThumbnail thumbnail,
        byte[] profileKey
    ) {
        public ContactDetails {
            profileKey = (profileKey != null && profileKey.length == PROFILE_KEY_BYTES)
                ? Arrays.copyOf(profileKey, PROFILE_KEY_BYTES)
                : null;
        }

        public ContactDetails(
            String aci,
            String number,
            String name,
            int expireTimer,
            boolean blocked,
            int inboxPosition,
            boolean archived,
            boolean hasInboxPosition,
            SignalThumbnail thumbnail
        ) {
            this(aci, number, name, expireTimer, blocked, inboxPosition, archived, hasInboxPosition, thumbnail, null);
        }

        public ContactDetails(String aci, String number, String name, int expireTimer, boolean blocked) {
            this(aci, number, name, expireTimer, blocked, 0, false, false, null, null);
        }

        public ContactDetails(String aci, String number, String name, int expireTimer, boolean blocked,
                              int inboxPosition, boolean archived) {
            this(aci, number, name, expireTimer, blocked, inboxPosition, archived, inboxPosition >= 0, null, null);
        }

        private ContactDetails withThumbnail(SignalThumbnail value) {
            return new ContactDetails(aci, number, name, expireTimer, blocked, inboxPosition, archived, hasInboxPosition, value, profileKey);
        }
    }

    /** Parsed Signal {@code GroupDetails} entry from a decrypted {@code SyncMessage.Groups} stream. */
    public record GroupDetails(
        byte[] id,
        String name,
        List<String> members,
        boolean active,
        int expireTimer,
        boolean blocked,
        int inboxPosition,
        boolean archived,
        SignalThumbnail thumbnail
    ) {
        public GroupDetails(byte[] id, String name, List<String> members, boolean active, int expireTimer,
                            boolean blocked, int inboxPosition, boolean archived) {
            this(id, name, members, active, expireTimer, blocked, inboxPosition, archived, null);
        }

        private GroupDetails withThumbnail(SignalThumbnail value) {
            return new GroupDetails(id, name, members, active, expireTimer, blocked, inboxPosition, archived, value);
        }

        public GroupDetails {
            id = id == null ? null : Arrays.copyOf(id, id.length);
            members = members == null ? List.of() : List.copyOf(members);
        }
    }

    /** Parsed Signal {@code ReceiptMessage} (delivery / read / viewed). */
    public record ReceiptMessage(int type, List<Long> timestamps) {
        public ReceiptMessage {
            timestamps = timestamps == null ? List.of() : List.copyOf(timestamps);
        }
    }

    /** Parsed Signal {@code TypingMessage}. */
    public record TypingMessage(long timestamp, int action, byte[] groupId) {}

    /** Parsed Signal {@code EditMessage}. */
    public record EditMessage(long targetSentTimestamp, DataMessage dataMessage) {}

    /** Parsed Signal {@code Content} container holding inbound data, sync, receipt, typing, or edit payloads. */
    public record DecodedContent(
        DataMessage dataMessage,
        SyncSentMessage syncSentMessage,
        List<SyncReadReceipt> syncReadReceipts,
        ReceiptMessage receiptMessage,
        TypingMessage typingMessage,
        EditMessage editMessage,
        boolean hasContactsSync,
        boolean hasGroupsSync,
        SyncRequest syncRequest,
        SyncContacts syncContacts,
        SyncGroups syncGroups,
        SyncKeys syncKeys,
        int fetchLatestType,
        SyncConfiguration syncConfiguration,
        byte[] senderKeyDistributionMessage
    ) {
        public DecodedContent {
            syncReadReceipts = syncReadReceipts == null ? List.of() : List.copyOf(syncReadReceipts);
        }

        public DecodedContent(
            DataMessage dataMessage,
            SyncSentMessage syncSentMessage,
            List<SyncReadReceipt> syncReadReceipts,
            ReceiptMessage receiptMessage,
            TypingMessage typingMessage,
            EditMessage editMessage,
            boolean hasContactsSync,
            boolean hasGroupsSync,
            SyncRequest syncRequest,
            SyncContacts syncContacts,
            SyncGroups syncGroups
        ) {
            this(
                dataMessage, syncSentMessage, syncReadReceipts, receiptMessage, typingMessage, editMessage,
                hasContactsSync, hasGroupsSync, syncRequest, syncContacts, syncGroups, null, FETCH_LATEST_UNKNOWN, null, null
            );
        }

        public DecodedContent(
            DataMessage dataMessage,
            SyncSentMessage syncSentMessage,
            List<SyncReadReceipt> syncReadReceipts,
            ReceiptMessage receiptMessage,
            TypingMessage typingMessage,
            EditMessage editMessage,
            boolean hasContactsSync,
            boolean hasGroupsSync,
            SyncRequest syncRequest,
            SyncContacts syncContacts
        ) {
            this(
                dataMessage,
                syncSentMessage,
                syncReadReceipts,
                receiptMessage,
                typingMessage,
                editMessage,
                hasContactsSync,
                hasGroupsSync,
                syncRequest,
                syncContacts,
                null
            );
        }

        public DecodedContent(
            DataMessage dataMessage,
            SyncSentMessage syncSentMessage,
            List<SyncReadReceipt> syncReadReceipts,
            ReceiptMessage receiptMessage,
            TypingMessage typingMessage,
            EditMessage editMessage,
            boolean hasContactsSync,
            boolean hasGroupsSync
        ) {
            this(
                dataMessage,
                syncSentMessage,
                syncReadReceipts,
                receiptMessage,
                typingMessage,
                editMessage,
                hasContactsSync,
                hasGroupsSync,
                null,
                null,
                null
            );
        }

        public DecodedContent(DataMessage dataMessage, SyncSentMessage syncSentMessage) {
            this(dataMessage, syncSentMessage, List.of(), null, null, null, false, false, null, null, null);
        }
    }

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

    /**
     * Encrypts a linked-device display name into a Signal {@code DeviceName} protobuf
     * ({@code DeviceName.proto}: fields 1=ephemeralPublic, 2=syntheticIv, 3=ciphertext)
     * suitable for Base64 transmission in {@code accountAttributes.name}.
     */
    public static byte[] encryptDeviceName(String deviceName, IdentityKeyPair aciIdentityKeyPair)
        throws GeneralSecurityException, InvalidKeyException {
        if (deviceName == null || deviceName.isBlank() || aciIdentityKeyPair == null) {
            return null;
        }
        byte[] plaintext = deviceName.trim().getBytes(StandardCharsets.UTF_8);
        if (plaintext.length > 150) {
            plaintext = Arrays.copyOf(plaintext, 150);
        }
        ECKeyPair ephemeral = ECKeyPair.generate();
        byte[] masterSecret = ephemeral.getPrivateKey().calculateAgreement(aciIdentityKeyPair.getPublicKey().getPublicKey());
        return encryptDeviceNameWithMasterSecret(ephemeral.getPublicKey().serialize(), masterSecret, plaintext);
    }

    static byte[] encryptDeviceNameWithMasterSecret(byte[] ephemeralPublicKey, byte[] masterSecret, byte[] plaintext)
        throws GeneralSecurityException {
        byte[] syntheticIvKey = hmacSha256(masterSecret, "auth".getBytes(StandardCharsets.UTF_8));
        byte[] syntheticIv = Arrays.copyOf(hmacSha256(syntheticIvKey, plaintext), PROVISION_IV_BYTES);
        byte[] cipherKeyKey = hmacSha256(masterSecret, "cipher".getBytes(StandardCharsets.UTF_8));
        byte[] cipherKey = hmacSha256(cipherKeyKey, syntheticIv);

        Cipher aesCtr = Cipher.getInstance("AES/CTR/NoPadding");
        aesCtr.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(cipherKey, "AES"), new IvParameterSpec(new byte[16]));
        byte[] ciphertext = aesCtr.doFinal(plaintext);

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeBytesField(out, 1, ephemeralPublicKey);
        writeBytesField(out, 2, syntheticIv);
        writeBytesField(out, 3, ciphertext);
        return out.toByteArray();
    }

    private static byte[] hmacSha256(byte[] key, byte[] input) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        return mac.doFinal(input);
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
        if (msg.masterKey() != null && msg.masterKey().length == STORAGE_KEY_BYTES) {
            writeBytesField(out, 13, msg.masterKey());
        }
        if (msg.accountEntropyPool() != null && !msg.accountEntropyPool().isBlank()) {
            writeStringField(out, 15, msg.accountEntropyPool().trim());
        }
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
        byte[] masterKey = null;
        String accountEntropyPool = null;

        byte[] aciBinary = null;
        byte[] pniBinary = null;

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
                case 13 -> {
                    byte[] rawMaster = readBytesOrSkip(reader, wire);
                    if (rawMaster != null && rawMaster.length == STORAGE_KEY_BYTES) {
                        masterKey = rawMaster;
                    }
                }
                case 15 -> {
                    String aep = readStringOrSkip(reader, wire);
                    if (aep != null && !aep.isBlank()) {
                        accountEntropyPool = aep.trim();
                    }
                }
                case 17 -> aciBinary = readBytesOrSkip(reader, wire);
                case 18 -> pniBinary = readBytesOrSkip(reader, wire);
                default -> reader.skip(wire);
            }
        }
        if ((aci == null || aci.isBlank()) && aciBinary != null) {
            String decodedAci = decodeServiceIdBinary(aciBinary, false);
            if (decodedAci != null && !decodedAci.startsWith("PNI:")) {
                aci = decodedAci;
            }
        }
        if ((pni == null || pni.isBlank()) && pniBinary != null) {
            pni = decodeServiceIdBinary(pniBinary, true);
        }
        return new ProvisionMessage(
            aciPub, aciPriv, pniPub, pniPriv, aci, pni, number, provisioningCode, userAgent, profileKey, readReceipts, version,
            accountEntropyPool, masterKey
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

        byte[] sourceServiceIdBinary = null;
        byte[] destinationServiceIdBinary = null;
        byte[] serverGuidBinary = null;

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
                case 19 -> sourceServiceIdBinary = readBytesOrSkip(reader, wire);
                case 20 -> destinationServiceIdBinary = readBytesOrSkip(reader, wire);
                case 21 -> serverGuidBinary = readBytesOrSkip(reader, wire);
                default -> reader.skip(wire);
            }
        }
        if ((sourceServiceId == null || sourceServiceId.isBlank()) && sourceServiceIdBinary != null) {
            sourceServiceId = decodeServiceIdBinary(sourceServiceIdBinary, false);
        }
        if ((destinationServiceId == null || destinationServiceId.isBlank()) && destinationServiceIdBinary != null) {
            destinationServiceId = decodeServiceIdBinary(destinationServiceIdBinary, false);
        }
        if ((serverGuid == null || serverGuid.isBlank()) && serverGuidBinary != null) {
            serverGuid = decodeRawUuidBinary(serverGuidBinary);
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
        return encodeDataContent(new DataMessage(body, timestamp, null, attachments, 0, 0, null, null, null, 0));
    }

    /** Encodes a Signal {@code Content} protobuf containing a full {@code DataMessage}. */
    public static byte[] encodeDataContent(DataMessage message) {
        byte[] dataMsg = encodeDataMessage(message);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeBytesField(out, 1, dataMsg);
        return out.toByteArray();
    }

    /** Encodes a Signal {@code Content} protobuf containing an {@code EditMessage}. */
    public static byte[] encodeEditContent(long targetSentTimestamp, DataMessage updated) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeBytesField(out, 11, encodeEditMessage(targetSentTimestamp, updated));
        return out.toByteArray();
    }

    private static byte[] encodeEditMessage(long targetSentTimestamp, DataMessage updated) {
        ByteArrayOutputStream edit = new ByteArrayOutputStream();
        if (targetSentTimestamp > 0L) {
            writeVarintField(edit, 1, targetSentTimestamp);
        }
        writeBytesField(edit, 2, encodeDataMessage(updated));
        return edit.toByteArray();
    }

    /** Encodes a Signal {@code Content} protobuf containing a {@code ReceiptMessage}. */
    public static byte[] encodeReceiptContent(int receiptType, List<Long> timestamps) {
        ByteArrayOutputStream receipt = new ByteArrayOutputStream();
        writeVarintField(receipt, 1, receiptType);
        if (timestamps != null) {
            for (Long ts : timestamps) {
                if (ts != null && ts > 0L) {
                    writeVarintField(receipt, 2, ts);
                }
            }
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeBytesField(out, 5, receipt.toByteArray());
        return out.toByteArray();
    }

    /** Encodes a Signal {@code Content} protobuf containing a {@code TypingMessage}. */
    public static byte[] encodeTypingContent(long timestamp, int action, byte[] groupId) {
        ByteArrayOutputStream typing = new ByteArrayOutputStream();
        if (timestamp > 0L) {
            writeVarintField(typing, 1, timestamp);
        }
        writeVarintField(typing, 2, action);
        if (groupId != null && groupId.length > 0) {
            writeBytesField(typing, 3, groupId);
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeBytesField(out, 6, typing.toByteArray());
        return out.toByteArray();
    }

    /** Encodes a Signal {@code Content} protobuf containing a {@code SyncMessage.Read} batch for own linked devices. */
    public static byte[] encodeSyncReadContent(List<SyncReadReceipt> reads) {
        ByteArrayOutputStream sync = new ByteArrayOutputStream();
        if (reads != null) {
            for (SyncReadReceipt r : reads) {
                if (r == null || r.timestamp() <= 0L) continue;
                ByteArrayOutputStream entry = new ByteArrayOutputStream();
                if (r.senderAci() != null && !r.senderAci().isBlank()) {
                    writeStringField(entry, 3, r.senderAci());
                }
                writeVarintField(entry, 2, r.timestamp());
                writeBytesField(sync, 5, entry.toByteArray());
            }
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeBytesField(out, 2, sync.toByteArray());
        return out.toByteArray();
    }

    /** Encodes a Signal {@code Content} protobuf containing a {@code SyncMessage.Request} for primary device sync. */
    public static byte[] encodeSyncRequestContent(int requestType) {
        ByteArrayOutputStream req = new ByteArrayOutputStream();
        writeVarintField(req, 1, requestType & 0xffff_ffffL);
        ByteArrayOutputStream sync = new ByteArrayOutputStream();
        writeBytesField(sync, 4, req.toByteArray());
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeBytesField(out, 2, sync.toByteArray());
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
        return encodeSyncSentContent(
            destinationServiceId,
            destinationE164,
            timestamp,
            new DataMessage(body, timestamp, null, attachments, 0, 0, null, null, null, 0)
        );
    }

    /** Encodes a Signal {@code Content} protobuf containing a full {@code SyncMessage.Sent} copy (including Group V2). */
    public static byte[] encodeSyncSentContent(
        String destinationServiceId,
        String destinationE164,
        long timestamp,
        DataMessage message
    ) {
        return encodeSyncSent(destinationServiceId, destinationE164, timestamp, 3, encodeDataMessage(message));
    }

    /** Encodes a Signal {@code Content} protobuf containing a {@code SyncMessage.Sent} copy of an {@code EditMessage}. */
    public static byte[] encodeSyncSentEditContent(
        String destinationServiceId,
        String destinationE164,
        long targetSentTimestamp,
        DataMessage updated
    ) {
        return encodeSyncSent(destinationServiceId, destinationE164, updated.timestamp(), 10,
            encodeEditMessage(targetSentTimestamp, updated));
    }

    private static byte[] encodeSyncSent(
        String destinationServiceId,
        String destinationE164,
        long timestamp,
        int payloadField,
        byte[] payload
    ) {
        ByteArrayOutputStream sent = new ByteArrayOutputStream();
        if (destinationE164 != null && !destinationE164.isEmpty()) {
            writeStringField(sent, 1, destinationE164);
        }
        writeVarintField(sent, 2, timestamp);
        writeBytesField(sent, payloadField, payload);
        if (destinationServiceId != null && !destinationServiceId.isEmpty()) {
            writeStringField(sent, 7, destinationServiceId);
        }
        ByteArrayOutputStream sync = new ByteArrayOutputStream();
        writeBytesField(sync, 1, sent.toByteArray());
        ByteArrayOutputStream content = new ByteArrayOutputStream();
        writeBytesField(content, 2, sync.toByteArray());
        return content.toByteArray();
    }

    /** Decodes a Signal {@code Content} protobuf (extracting Data, Sync, Receipt, Typing, Edit, and sender key payloads). */
    public static DecodedContent decodeContent(byte[] contentBytes) throws IOException {
        DataMessage dataMessage = null;
        SyncSentMessage syncSentMessage = null;
        List<SyncReadReceipt> syncReadReceipts = new ArrayList<>();
        ReceiptMessage receiptMessage = null;
        TypingMessage typingMessage = null;
        EditMessage editMessage = null;
        boolean hasContactsSync = false;
        boolean hasGroupsSync = false;
        SyncRequest syncRequest = null;
        SyncContacts syncContacts = null;
        SyncGroups syncGroups = null;
        SyncKeys syncKeys = null;
        int fetchLatestType = FETCH_LATEST_UNKNOWN;
        SyncConfiguration syncConfiguration = null;
        byte[] senderKeyDistributionMessage = null;

        ProtoReader reader = new ProtoReader(contentBytes);
        while (reader.hasNext()) {
            int tag = (int) reader.readVarint();
            int field = tag >>> 3;
            int wire = tag & 0x07;
            if (field == 1 && wire == WIRE_LENGTH_DELIMITED) {
                dataMessage = decodeDataMessage(reader.readBytes());
            } else if (field == 2 && wire == WIRE_LENGTH_DELIMITED) {
                SyncPayload sync = decodeSyncMessage(reader.readBytes());
                if (sync.sent != null) syncSentMessage = sync.sent;
                if (!sync.reads.isEmpty()) syncReadReceipts.addAll(sync.reads);
                hasContactsSync = hasContactsSync || sync.hasContacts;
                hasGroupsSync = hasGroupsSync || sync.hasGroups;
                if (sync.request != null) syncRequest = sync.request;
                if (sync.contacts != null) syncContacts = sync.contacts;
                if (sync.groups != null) syncGroups = sync.groups;
                if (sync.keys != null) syncKeys = sync.keys;
                if (sync.fetchLatestType != FETCH_LATEST_UNKNOWN) fetchLatestType = sync.fetchLatestType;
                if (sync.configuration != null) syncConfiguration = sync.configuration;
            } else if (field == 5 && wire == WIRE_LENGTH_DELIMITED) {
                receiptMessage = decodeReceiptMessage(reader.readBytes());
            } else if (field == 6 && wire == WIRE_LENGTH_DELIMITED) {
                typingMessage = decodeTypingMessage(reader.readBytes());
            } else if (field == 7 && wire == WIRE_LENGTH_DELIMITED) {
                senderKeyDistributionMessage = reader.readBytes();
            } else if (field == 11 && wire == WIRE_LENGTH_DELIMITED) {
                editMessage = decodeEditMessage(reader.readBytes());
            } else {
                reader.skip(wire);
            }
        }
        return new DecodedContent(
            dataMessage,
            syncSentMessage,
            syncReadReceipts,
            receiptMessage,
            typingMessage,
            editMessage,
            hasContactsSync,
            hasGroupsSync,
            syncRequest,
            syncContacts,
            syncGroups,
            syncKeys,
            fetchLatestType,
            syncConfiguration,
            senderKeyDistributionMessage
        );
    }

    private static byte[] encodeDataMessage(DataMessage msg) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (msg == null) return out.toByteArray();
        if (msg.body() != null) {
            writeStringField(out, 1, msg.body());
        }
        if (msg.attachments() != null) {
            for (AttachmentPointer pointer : msg.attachments()) {
                if (pointer != null) {
                    writeBytesField(out, 2, encodeAttachmentPointer(pointer));
                }
            }
        }
        if (msg.flags() != 0) {
            writeVarintField(out, 4, msg.flags() & 0xffff_ffffL);
        }
        if (msg.expireTimer() > 0) {
            writeVarintField(out, 5, msg.expireTimer());
        }
        if (msg.profileKey() != null && msg.profileKey().length == PROFILE_KEY_BYTES) {
            writeBytesField(out, 6, msg.profileKey());
        }
        if (msg.timestamp() > 0L) {
            writeVarintField(out, 7, msg.timestamp());
        }
        if (msg.quote() != null) {
            writeBytesField(out, 8, encodeQuote(msg.quote()));
        }
        if (msg.groupMasterKey() != null && msg.groupMasterKey().length > 0) {
            writeBytesField(out, 15, encodeGroupV2(msg.groupMasterKey(), msg.groupRevision()));
        }
        if (msg.reaction() != null) {
            writeBytesField(out, 16, encodeReaction(msg.reaction()));
        }
        if (msg.delete() != null && msg.delete().targetSentTimestamp() > 0L) {
            ByteArrayOutputStream del = new ByteArrayOutputStream();
            writeVarintField(del, 1, msg.delete().targetSentTimestamp());
            writeBytesField(out, 17, del.toByteArray());
        }
        return out.toByteArray();
    }

    private static byte[] encodeQuote(Quote quote) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (quote.id() > 0L) writeVarintField(out, 1, quote.id());
        if (quote.text() != null && !quote.text().isEmpty()) writeStringField(out, 3, quote.text());
        if (quote.authorAci() != null && !quote.authorAci().isEmpty()) writeStringField(out, 5, quote.authorAci());
        return out.toByteArray();
    }

    private static byte[] encodeReaction(Reaction reaction) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (reaction.emoji() != null) writeStringField(out, 1, reaction.emoji());
        if (reaction.remove()) writeVarintField(out, 2, 1L);
        if (reaction.targetAuthorAci() != null && !reaction.targetAuthorAci().isEmpty()) {
            writeStringField(out, 4, reaction.targetAuthorAci());
        }
        if (reaction.targetSentTimestamp() > 0L) {
            writeVarintField(out, 5, reaction.targetSentTimestamp());
        }
        return out.toByteArray();
    }

    private static byte[] encodeGroupV2(byte[] masterKey, int revision) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeBytesField(out, 1, masterKey);
        if (revision > 0) {
            writeVarintField(out, 2, revision);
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

    private record GroupV2Context(byte[] masterKey, int revision) {}

    private static DataMessage decodeDataMessage(byte[] bytes) throws IOException {
        String body = null;
        long timestamp = 0L;
        byte[] groupMasterKey = null;
        int groupRevision = 0;
        int flags = 0;
        int expireTimer = 0;
        byte[] profileKey = null;
        Quote quote = null;
        Reaction reaction = null;
        Delete delete = null;
        List<AttachmentPointer> attachments = new ArrayList<>();
        ProtoReader reader = new ProtoReader(bytes);
        while (reader.hasNext()) {
            int tag = (int) reader.readVarint();
            int field = tag >>> 3;
            int wire = tag & 0x07;
            switch (field) {
                case 1 -> body = readStringOrSkip(reader, wire);
                case 2 -> {
                    if (wire == WIRE_LENGTH_DELIMITED) {
                        attachments.add(decodeAttachmentPointer(reader.readBytes()));
                    } else {
                        reader.skip(wire);
                    }
                }
                case 4 -> flags = (int) readVarintOrSkip(reader, wire);
                case 5 -> expireTimer = (int) readVarintOrSkip(reader, wire);
                case 6 -> profileKey = readProfileKeyOrSkip(reader, wire);
                case 7 -> timestamp = readVarintOrSkip(reader, wire);
                case 8 -> {
                    if (wire == WIRE_LENGTH_DELIMITED) {
                        quote = decodeQuote(reader.readBytes());
                    } else {
                        reader.skip(wire);
                    }
                }
                case 15 -> {
                    // Only an absent group context may fall back to the direct conversation.
                    if (wire != WIRE_LENGTH_DELIMITED || groupMasterKey != null) {
                        throw new IOException("Invalid or repeated Signal group context");
                    }
                    GroupV2Context gv2 = decodeGroupV2Context(reader.readBytes());
                    groupMasterKey = gv2.masterKey;
                    groupRevision = gv2.revision;
                }
                case 16 -> {
                    if (wire == WIRE_LENGTH_DELIMITED) {
                        reaction = decodeReaction(reader.readBytes());
                    } else {
                        reader.skip(wire);
                    }
                }
                case 17 -> {
                    if (wire == WIRE_LENGTH_DELIMITED) {
                        delete = decodeDelete(reader.readBytes());
                    } else {
                        reader.skip(wire);
                    }
                }
                default -> reader.skip(wire);
            }
        }
        return new DataMessage(
            body, timestamp, groupMasterKey, attachments, flags, expireTimer, quote, reaction, delete, groupRevision, profileKey
        );
    }

    private static Quote decodeQuote(byte[] bytes) throws IOException {
        long id = 0L;
        String authorAci = null;
        byte[] authorAciBinary = null;
        String text = null;
        ProtoReader reader = new ProtoReader(bytes);
        while (reader.hasNext()) {
            int tag = (int) reader.readVarint();
            int field = tag >>> 3;
            int wire = tag & 0x07;
            switch (field) {
                case 1 -> id = readVarintOrSkip(reader, wire);
                case 3 -> text = readStringOrSkip(reader, wire);
                case 5 -> authorAci = readStringOrSkip(reader, wire);
                case 8 -> authorAciBinary = readBytesOrSkip(reader, wire);
                default -> reader.skip(wire);
            }
        }
        if ((authorAci == null || authorAci.isBlank()) && authorAciBinary != null) {
            authorAci = decodeServiceIdBinary(authorAciBinary, false);
        }
        return new Quote(id, authorAci, text);
    }

    private static Reaction decodeReaction(byte[] bytes) throws IOException {
        String emoji = null;
        boolean remove = false;
        String targetAuthorAci = null;
        byte[] targetAuthorAciBinary = null;
        long targetSentTimestamp = 0L;
        ProtoReader reader = new ProtoReader(bytes);
        while (reader.hasNext()) {
            int tag = (int) reader.readVarint();
            int field = tag >>> 3;
            int wire = tag & 0x07;
            switch (field) {
                case 1 -> emoji = readStringOrSkip(reader, wire);
                case 2 -> remove = readVarintOrSkip(reader, wire) != 0L;
                case 4 -> targetAuthorAci = readStringOrSkip(reader, wire);
                case 5 -> targetSentTimestamp = readVarintOrSkip(reader, wire);
                case 6 -> targetAuthorAciBinary = readBytesOrSkip(reader, wire);
                default -> reader.skip(wire);
            }
        }
        if ((targetAuthorAci == null || targetAuthorAci.isBlank()) && targetAuthorAciBinary != null) {
            targetAuthorAci = decodeServiceIdBinary(targetAuthorAciBinary, false);
        }
        return new Reaction(emoji, remove, targetAuthorAci, targetSentTimestamp);
    }

    private static Delete decodeDelete(byte[] bytes) throws IOException {
        long targetSentTimestamp = 0L;
        ProtoReader reader = new ProtoReader(bytes);
        while (reader.hasNext()) {
            int tag = (int) reader.readVarint();
            int field = tag >>> 3;
            int wire = tag & 0x07;
            if (field == 1 && wire == WIRE_VARINT) {
                targetSentTimestamp = reader.readVarint();
            } else {
                reader.skip(wire);
            }
        }
        return new Delete(targetSentTimestamp);
    }

    private static GroupV2Context decodeGroupV2Context(byte[] groupContextBytes) throws IOException {
        byte[] masterKey = null;
        int revision = 0;
        ProtoReader reader = new ProtoReader(groupContextBytes);
        while (reader.hasNext()) {
            int tag = (int) reader.readVarint();
            int field = tag >>> 3;
            int wire = tag & 0x07;
            if (field == 1) {
                if (wire != WIRE_LENGTH_DELIMITED || masterKey != null) {
                    throw new IOException("Invalid or repeated Signal group identity");
                }
                masterKey = reader.readBytes();
            } else if (field == 2 && wire == WIRE_VARINT) {
                revision = (int) reader.readVarint();
            } else {
                reader.skip(wire);
            }
        }
        if (masterKey == null || masterKey.length != SignalEncryptedStore.GROUP_MASTER_KEY_BYTES) {
            throw new IOException("Missing or invalid Signal group identity");
        }
        return new GroupV2Context(masterKey, revision);
    }

    private static final class SyncPayload {
        SyncSentMessage sent;
        final List<SyncReadReceipt> reads = new ArrayList<>();
        boolean hasContacts;
        boolean hasGroups;
        SyncRequest request;
        SyncContacts contacts;
        SyncGroups groups;
        SyncKeys keys;
        int fetchLatestType = FETCH_LATEST_UNKNOWN;
        SyncConfiguration configuration;
    }

    private static SyncPayload decodeSyncMessage(byte[] syncBytes) throws IOException {
        SyncPayload payload = new SyncPayload();
        ProtoReader reader = new ProtoReader(syncBytes);
        while (reader.hasNext()) {
            int tag = (int) reader.readVarint();
            int field = tag >>> 3;
            int wire = tag & 0x07;
            if (field == 1 && wire == WIRE_LENGTH_DELIMITED) {
                payload.sent = decodeSentRecord(reader.readBytes());
            } else if (field == 2 && wire == WIRE_LENGTH_DELIMITED) {
                payload.contacts = decodeSyncContacts(reader.readBytes());
                payload.hasContacts = true;
            } else if (field == 3 && wire == WIRE_LENGTH_DELIMITED) {
                payload.groups = decodeSyncGroups(reader.readBytes());
                payload.hasGroups = true;
            } else if (field == 4 && wire == WIRE_LENGTH_DELIMITED) {
                payload.request = decodeSyncRequest(reader.readBytes());
            } else if (field == 5 && wire == WIRE_LENGTH_DELIMITED) {
                SyncReadReceipt rr = decodeSyncReadReceipt(reader.readBytes());
                if (rr != null) payload.reads.add(rr);
            } else if (field == 9 && wire == WIRE_LENGTH_DELIMITED) {
                payload.configuration = decodeSyncConfiguration(reader.readBytes());
            } else if (field == 12 && wire == WIRE_LENGTH_DELIMITED) {
                payload.fetchLatestType = decodeSyncFetchLatest(reader.readBytes());
            } else if (field == 13 && wire == WIRE_LENGTH_DELIMITED) {
                payload.keys = decodeSyncKeys(reader.readBytes());
            } else {
                reader.skip(wire);
            }
        }
        return payload;
    }

    private static SyncConfiguration decodeSyncConfiguration(byte[] bytes) throws IOException {
        Boolean readReceipts = null;
        Boolean typingIndicators = null;
        ProtoReader reader = new ProtoReader(bytes);
        while (reader.hasNext()) {
            int tag = (int) reader.readVarint();
            int field = tag >>> 3;
            int wire = tag & 0x07;
            if (field == 1 && wire == WIRE_VARINT) {
                readReceipts = reader.readVarint() != 0L;
            } else if (field == 3 && wire == WIRE_VARINT) {
                typingIndicators = reader.readVarint() != 0L;
            } else {
                reader.skip(wire);
            }
        }
        return new SyncConfiguration(readReceipts, typingIndicators);
    }

    private static int decodeSyncFetchLatest(byte[] bytes) throws IOException {
        int type = FETCH_LATEST_UNKNOWN;
        ProtoReader reader = new ProtoReader(bytes);
        while (reader.hasNext()) {
            int tag = (int) reader.readVarint();
            int field = tag >>> 3;
            int wire = tag & 0x07;
            if (field == 1 && wire == WIRE_VARINT) {
                type = (int) reader.readVarint();
            } else {
                reader.skip(wire);
            }
        }
        return type;
    }

    private static SyncKeys decodeSyncKeys(byte[] bytes) throws IOException {
        byte[] storageService = null;
        byte[] master = null;
        String accountEntropyPool = null;
        ProtoReader reader = new ProtoReader(bytes);
        while (reader.hasNext()) {
            int tag = (int) reader.readVarint();
            int field = tag >>> 3;
            int wire = tag & 0x07;
            switch (field) {
                case 1 -> {
                    byte[] raw = readBytesOrSkip(reader, wire);
                    if (raw != null && raw.length == STORAGE_KEY_BYTES) storageService = raw;
                }
                case 2 -> {
                    byte[] raw = readBytesOrSkip(reader, wire);
                    if (raw != null && raw.length == STORAGE_KEY_BYTES) master = raw;
                }
                case 3 -> accountEntropyPool = readStringOrSkip(reader, wire);
                default -> reader.skip(wire);
            }
        }
        if (storageService == null && master == null && (accountEntropyPool == null || accountEntropyPool.isBlank())) {
            return null;
        }
        return new SyncKeys(storageService, master, accountEntropyPool);
    }

    private static SyncGroups decodeSyncGroups(byte[] bytes) throws IOException {
        AttachmentPointer blob = null;
        ProtoReader reader = new ProtoReader(bytes);
        while (reader.hasNext()) {
            int tag = (int) reader.readVarint();
            int field = tag >>> 3;
            int wire = tag & 0x07;
            if (field == 1 && wire == WIRE_LENGTH_DELIMITED) {
                blob = decodeAttachmentPointer(reader.readBytes());
            } else {
                reader.skip(wire);
            }
        }
        return new SyncGroups(blob);
    }

    private static SyncRequest decodeSyncRequest(byte[] bytes) throws IOException {
        int type = SYNC_REQUEST_UNKNOWN;
        ProtoReader reader = new ProtoReader(bytes);
        while (reader.hasNext()) {
            int tag = (int) reader.readVarint();
            int field = tag >>> 3;
            int wire = tag & 0x07;
            if (field == 1 && wire == WIRE_VARINT) {
                type = (int) reader.readVarint();
            } else {
                reader.skip(wire);
            }
        }
        return new SyncRequest(type);
    }

    private static SyncContacts decodeSyncContacts(byte[] bytes) throws IOException {
        AttachmentPointer blob = null;
        boolean complete = false;
        ProtoReader reader = new ProtoReader(bytes);
        while (reader.hasNext()) {
            int tag = (int) reader.readVarint();
            int field = tag >>> 3;
            int wire = tag & 0x07;
            if (field == 1 && wire == WIRE_LENGTH_DELIMITED) {
                blob = decodeAttachmentPointer(reader.readBytes());
            } else if (field == 2 && wire == WIRE_VARINT) {
                complete = reader.readVarint() != 0L;
            } else {
                reader.skip(wire);
            }
        }
        return new SyncContacts(blob, complete);
    }

    /**
     * Decodes a bounded Signal {@code ContactDetails} chunked stream (varint length + protobuf + optional inline avatar bytes).
     */
    public static List<ContactDetails> decodeContactDetailsStream(byte[] streamBytes, int maxContacts) throws IOException {
        if (streamBytes == null || streamBytes.length == 0 || maxContacts <= 0) {
            return List.of();
        }
        List<ContactDetails> out = new ArrayList<>();
        int remainingImages = 64;
        ProtoReader reader = new ProtoReader(streamBytes);
        while (reader.hasNext() && out.size() < maxContacts) {
            long entryLen = reader.readVarint();
            if (entryLen <= 0L || entryLen > reader.remaining()) {
                break;
            }
            byte[] entryBytes = reader.readExact((int) entryLen);
            DecodedContactDetails parsed = decodeSingleContactDetails(entryBytes);
            int length = parsed.avatarLength;
            if (length > reader.remaining()) break;
            SignalThumbnail thumbnail = null;
            if (length > 0 && length <= SignalThumbnail.MAX_SOURCE_BYTES && remainingImages > 0) {
                remainingImages--;
                thumbnail = SignalThumbnail.decode(reader.readExact(length));
            } else if (length > 0) {
                reader.skipExact(length);
            }
            if ((parsed.details.aci() != null && !parsed.details.aci().isBlank())
                || (parsed.details.number() != null && !parsed.details.number().isBlank())) {
                out.add(thumbnail == null ? parsed.details : parsed.details.withThumbnail(thumbnail));
            }
        }
        return List.copyOf(out);
    }

    private record DecodedContactDetails(ContactDetails details, int avatarLength) {}

    private static DecodedContactDetails decodeSingleContactDetails(byte[] bytes) throws IOException {
        String number = null;
        String name = null;
        String aci = null;
        byte[] aciBinary = null;
        byte[] profileKey = null;
        int expireTimer = 0;
        boolean blocked = false;
        int inboxPosition = 0;
        boolean hasInboxPosition = false;
        boolean archived = false;
        int avatarLength = 0;

        ProtoReader reader = new ProtoReader(bytes);
        while (reader.hasNext()) {
            int tag = (int) reader.readVarint();
            int field = tag >>> 3;
            int wire = tag & 0x07;
            switch (field) {
                case 1 -> number = readStringOrSkip(reader, wire);
                case 2 -> name = readStringOrSkip(reader, wire);
                case 3 -> {
                    if (wire == WIRE_LENGTH_DELIMITED) {
                        avatarLength = decodeContactAvatarLength(reader.readBytes());
                    } else {
                        reader.skip(wire);
                    }
                }
                case 6 -> profileKey = readProfileKeyOrSkip(reader, wire);
                case 7 -> blocked = readVarintOrSkip(reader, wire) != 0L;
                case 8 -> expireTimer = Math.max(0, (int) readVarintOrSkip(reader, wire));
                case 9 -> aci = readStringOrSkip(reader, wire);
                case 10 -> {
                    // Signal Android starts at zero. An omitted field can be just an address-book contact.
                    if (wire == WIRE_VARINT) {
                        long position = reader.readVarint();
                        if (position >= 0 && position <= 0xffff_ffffL) {
                            inboxPosition = (int) Math.min(position, Integer.MAX_VALUE);
                            hasInboxPosition = true;
                        }
                    } else {
                        reader.skip(wire);
                    }
                }
                case 11 -> archived = readVarintOrSkip(reader, wire) != 0L;
                case 13 -> aciBinary = readBytesOrSkip(reader, wire);
                default -> reader.skip(wire);
            }
        }
        if ((aci == null || aci.isBlank()) && aciBinary != null) {
            String decodedAci = decodeServiceIdBinary(aciBinary, false);
            if (decodedAci != null && !decodedAci.startsWith("PNI:")) {
                aci = decodedAci;
            }
        }
        return new DecodedContactDetails(
            new ContactDetails(aci, number, name, expireTimer, blocked, inboxPosition, archived, hasInboxPosition, null, profileKey),
            avatarLength
        );
    }

    /**
     * Decodes a bounded Signal {@code GroupDetails} chunked stream (varint length + protobuf + optional inline avatar bytes).
     */
    public static List<GroupDetails> decodeGroupDetailsStream(byte[] streamBytes, int maxGroups) throws IOException {
        if (streamBytes == null || streamBytes.length == 0 || maxGroups <= 0) {
            return List.of();
        }
        List<GroupDetails> out = new ArrayList<>();
        int remainingImages = 64;
        ProtoReader reader = new ProtoReader(streamBytes);
        while (reader.hasNext() && out.size() < maxGroups) {
            long entryLen = reader.readVarint();
            if (entryLen <= 0L || entryLen > reader.remaining()) {
                break;
            }
            byte[] entryBytes = reader.readExact((int) entryLen);
            DecodedGroupDetails parsed = decodeSingleGroupDetails(entryBytes);
            int length = parsed.avatarLength;
            if (length > reader.remaining()) break;
            SignalThumbnail thumbnail = null;
            if (length > 0 && length <= SignalThumbnail.MAX_SOURCE_BYTES && remainingImages > 0) {
                remainingImages--;
                thumbnail = SignalThumbnail.decode(reader.readExact(length));
            } else if (length > 0) {
                reader.skipExact(length);
            }
            if (parsed.details.id() != null && parsed.details.id().length > 0) {
                out.add(thumbnail == null ? parsed.details : parsed.details.withThumbnail(thumbnail));
            }
        }
        return List.copyOf(out);
    }

    private record DecodedGroupDetails(GroupDetails details, int avatarLength) {}

    private record DecodedGroupMember(String uuid, String e164) {}

    private static DecodedGroupDetails decodeSingleGroupDetails(byte[] bytes) throws IOException {
        byte[] id = null;
        String name = null;
        List<String> membersE164 = new ArrayList<>();
        List<DecodedGroupMember> structuredMembers = new ArrayList<>();
        boolean active = true;
        int expireTimer = 0;
        boolean blocked = false;
        int inboxPosition = 0;
        boolean archived = false;
        int avatarLength = 0;

        ProtoReader reader = new ProtoReader(bytes);
        while (reader.hasNext()) {
            int tag = (int) reader.readVarint();
            int field = tag >>> 3;
            int wire = tag & 0x07;
            switch (field) {
                case 1 -> id = readBytesOrSkip(reader, wire);
                case 2 -> name = readStringOrSkip(reader, wire);
                case 3 -> {
                    String e164 = readStringOrSkip(reader, wire);
                    if (e164 != null && !e164.isBlank()) {
                        membersE164.add(e164.trim());
                    }
                }
                case 4 -> {
                    if (wire == WIRE_LENGTH_DELIMITED) {
                        avatarLength = decodeContactAvatarLength(reader.readBytes());
                    } else {
                        reader.skip(wire);
                    }
                }
                case 5 -> active = readVarintOrSkip(reader, wire) != 0L;
                case 6 -> expireTimer = Math.max(0, (int) readVarintOrSkip(reader, wire));
                case 8 -> blocked = readVarintOrSkip(reader, wire) != 0L;
                case 9 -> {
                    if (wire == WIRE_LENGTH_DELIMITED) {
                        DecodedGroupMember member = decodeGroupMember(reader.readBytes());
                        if (member != null) {
                            structuredMembers.add(member);
                        }
                    } else {
                        reader.skip(wire);
                    }
                }
                case 10 -> inboxPosition = Math.max(0, (int) readVarintOrSkip(reader, wire));
                case 11 -> archived = readVarintOrSkip(reader, wire) != 0L;
                default -> reader.skip(wire);
            }
        }
        java.util.LinkedHashSet<String> mergedMembers = new java.util.LinkedHashSet<>();
        java.util.HashSet<String> coveredE164 = new java.util.HashSet<>();
        for (DecodedGroupMember member : structuredMembers) {
            if (member.e164 != null && !member.e164.isBlank()) {
                coveredE164.add(member.e164);
            }
            if (member.uuid != null && !member.uuid.isBlank()) {
                mergedMembers.add(member.uuid);
            } else if (member.e164 != null && !member.e164.isBlank()) {
                mergedMembers.add(member.e164);
            }
        }
        for (String e164 : membersE164) {
            if (!coveredE164.contains(e164)) {
                mergedMembers.add(e164);
            }
        }
        return new DecodedGroupDetails(
            new GroupDetails(id, name, List.copyOf(mergedMembers), active, expireTimer, blocked, inboxPosition, archived),
            avatarLength
        );
    }

    private static DecodedGroupMember decodeGroupMember(byte[] bytes) throws IOException {
        String uuid = null;
        String e164 = null;
        ProtoReader reader = new ProtoReader(bytes);
        while (reader.hasNext()) {
            int tag = (int) reader.readVarint();
            int field = tag >>> 3;
            int wire = tag & 0x07;
            switch (field) {
                case 1 -> {
                    String raw = readStringOrSkip(reader, wire);
                    if (raw != null && !raw.isBlank()) uuid = raw.trim();
                }
                case 2 -> {
                    String raw = readStringOrSkip(reader, wire);
                    if (raw != null && !raw.isBlank()) e164 = raw.trim();
                }
                default -> reader.skip(wire);
            }
        }
        if (uuid == null && e164 == null) {
            return null;
        }
        return new DecodedGroupMember(uuid, e164);
    }

    private static int decodeContactAvatarLength(byte[] bytes) throws IOException {
        int length = 0;
        ProtoReader reader = new ProtoReader(bytes);
        while (reader.hasNext()) {
            int tag = (int) reader.readVarint();
            int field = tag >>> 3;
            int wire = tag & 0x07;
            if (field == 2 && wire == WIRE_VARINT) {
                long raw = reader.readVarint();
                if (raw < 0L || raw > Integer.MAX_VALUE) throw new IOException("Invalid inline image length");
                length = (int) raw;
            } else {
                reader.skip(wire);
            }
        }
        return length;
    }

    private static SyncReadReceipt decodeSyncReadReceipt(byte[] bytes) throws IOException {
        String senderAci = null;
        byte[] senderAciBinary = null;
        long timestamp = 0L;
        ProtoReader reader = new ProtoReader(bytes);
        while (reader.hasNext()) {
            int tag = (int) reader.readVarint();
            int field = tag >>> 3;
            int wire = tag & 0x07;
            switch (field) {
                case 2 -> timestamp = readVarintOrSkip(reader, wire);
                case 3 -> senderAci = readStringOrSkip(reader, wire);
                case 4 -> senderAciBinary = readBytesOrSkip(reader, wire);
                default -> reader.skip(wire);
            }
        }
        if ((senderAci == null || senderAci.isBlank()) && senderAciBinary != null) {
            senderAci = decodeServiceIdBinary(senderAciBinary, false);
        }
        return timestamp > 0L ? new SyncReadReceipt(senderAci, timestamp) : null;
    }

    private static ReceiptMessage decodeReceiptMessage(byte[] bytes) throws IOException {
        int type = 0;
        List<Long> timestamps = new ArrayList<>();
        ProtoReader reader = new ProtoReader(bytes);
        while (reader.hasNext()) {
            int tag = (int) reader.readVarint();
            int field = tag >>> 3;
            int wire = tag & 0x07;
            if (field == 1 && wire == WIRE_VARINT) {
                type = (int) reader.readVarint();
            } else if (field == 2 && wire == WIRE_VARINT) {
                timestamps.add(reader.readVarint());
            } else if (field == 2 && wire == WIRE_LENGTH_DELIMITED) {
                ProtoReader packed = new ProtoReader(reader.readBytes());
                while (packed.hasNext()) {
                    timestamps.add(packed.readVarint());
                }
            } else {
                reader.skip(wire);
            }
        }
        return new ReceiptMessage(type, timestamps);
    }

    private static TypingMessage decodeTypingMessage(byte[] bytes) throws IOException {
        long timestamp = 0L;
        int action = 0;
        byte[] groupId = null;
        ProtoReader reader = new ProtoReader(bytes);
        while (reader.hasNext()) {
            int tag = (int) reader.readVarint();
            int field = tag >>> 3;
            int wire = tag & 0x07;
            switch (field) {
                case 1 -> timestamp = readVarintOrSkip(reader, wire);
                case 2 -> action = (int) readVarintOrSkip(reader, wire);
                case 3 -> groupId = readBytesOrSkip(reader, wire);
                default -> reader.skip(wire);
            }
        }
        return new TypingMessage(timestamp, action, groupId);
    }

    private static EditMessage decodeEditMessage(byte[] bytes) throws IOException {
        long targetSentTimestamp = 0L;
        DataMessage dataMessage = null;
        ProtoReader reader = new ProtoReader(bytes);
        while (reader.hasNext()) {
            int tag = (int) reader.readVarint();
            int field = tag >>> 3;
            int wire = tag & 0x07;
            if (field == 1 && wire == WIRE_VARINT) {
                targetSentTimestamp = reader.readVarint();
            } else if (field == 2 && wire == WIRE_LENGTH_DELIMITED) {
                dataMessage = decodeDataMessage(reader.readBytes());
            } else {
                reader.skip(wire);
            }
        }
        return new EditMessage(targetSentTimestamp, dataMessage);
    }

    private static SyncSentMessage decodeSentRecord(byte[] sentBytes) throws IOException {
        String destinationE164 = null;
        String destinationServiceId = null;
        byte[] destinationServiceIdBinary = null;
        long timestamp = 0L;
        DataMessage message = null;
        EditMessage editMessage = null;
        List<String> udDestinations = new ArrayList<>();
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
            } else if (field == 5 && wire == WIRE_LENGTH_DELIMITED) {
                String udDest = decodeUnidentifiedDeliveryStatusDestination(reader.readBytes());
                if (udDest != null && !udDest.isBlank()) {
                    udDestinations.add(udDest);
                }
            } else if (field == 7 && wire == WIRE_LENGTH_DELIMITED) {
                destinationServiceId = reader.readString();
            } else if (field == 10 && wire == WIRE_LENGTH_DELIMITED) {
                editMessage = decodeEditMessage(reader.readBytes());
            } else if (field == 12 && wire == WIRE_LENGTH_DELIMITED) {
                destinationServiceIdBinary = reader.readBytes();
            } else {
                reader.skip(wire);
            }
        }
        if ((destinationServiceId == null || destinationServiceId.isBlank()) && destinationServiceIdBinary != null) {
            destinationServiceId = decodeServiceIdBinary(destinationServiceIdBinary, false);
        }
        DataMessage effectiveDm = message != null ? message : (editMessage != null ? editMessage.dataMessage() : null);
        boolean isGroup = effectiveDm != null && effectiveDm.groupMasterKey() != null && effectiveDm.groupMasterKey().length > 0;
        if (!isGroup && (destinationServiceId == null || destinationServiceId.isBlank())
            && (destinationE164 == null || destinationE164.isBlank()) && udDestinations.size() == 1) {
            destinationServiceId = udDestinations.get(0);
        }
        return new SyncSentMessage(destinationServiceId, destinationE164, timestamp, message, editMessage);
    }

    private static String decodeUnidentifiedDeliveryStatusDestination(byte[] bytes) throws IOException {
        String destinationServiceId = null;
        byte[] destinationServiceIdBinary = null;
        ProtoReader reader = new ProtoReader(bytes);
        while (reader.hasNext()) {
            int tag = (int) reader.readVarint();
            int field = tag >>> 3;
            int wire = tag & 0x07;
            if (field == 3 && wire == WIRE_LENGTH_DELIMITED) {
                destinationServiceId = reader.readString();
            } else if (field == 6 && wire == WIRE_LENGTH_DELIMITED) {
                destinationServiceIdBinary = reader.readBytes();
            } else {
                reader.skip(wire);
            }
        }
        if ((destinationServiceId == null || destinationServiceId.isBlank()) && destinationServiceIdBinary != null) {
            destinationServiceId = decodeServiceIdBinary(destinationServiceIdBinary, false);
        }
        return destinationServiceId;
    }

    private static byte[] readProfileKeyOrSkip(ProtoReader reader, int wire) throws IOException {
        byte[] raw = readBytesOrSkip(reader, wire);
        return raw != null && raw.length == PROFILE_KEY_BYTES ? raw : null;
    }

    /** Decodes Signal's 16-byte raw UUID or 17-byte ServiceId binary into canonical string form. */
    static String decodeServiceIdBinary(byte[] raw, boolean defaultPni) {
        if (raw == null || raw.length == 0) return null;
        if (raw.length == 16) {
            String uuid = decodeRawUuidBinary(raw, 0);
            if (uuid == null) return null;
            return defaultPni ? "PNI:" + uuid : uuid;
        }
        if (raw.length == 17) {
            byte kind = raw[0];
            String uuid = decodeRawUuidBinary(raw, 1);
            if (uuid == null) return null;
            if (kind == 0x00) {
                return uuid;
            }
            if (kind == 0x01) {
                return "PNI:" + uuid;
            }
            return null;
        }
        return null;
    }

    /** Decodes a 16-byte big-endian RFC 4122 UUID. */
    static String decodeRawUuidBinary(byte[] raw) {
        if (raw == null || raw.length != 16) return null;
        return decodeRawUuidBinary(raw, 0);
    }

    private static String decodeRawUuidBinary(byte[] raw, int offset) {
        if (raw == null || offset < 0 || raw.length - offset < 16) return null;
        long msb = 0L;
        long lsb = 0L;
        for (int i = 0; i < 8; i++) {
            msb = (msb << 8) | (raw[offset + i] & 0xffL);
            lsb = (lsb << 8) | (raw[offset + i + 8] & 0xffL);
        }
        return new UUID(msb, lsb).toString();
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

        int remaining() {
            return buf.length - pos;
        }

        byte[] readExact(int len) throws IOException {
            if (len < 0 || len > buf.length - pos) {
                throw new IOException("Truncated protobuf slice");
            }
            byte[] slice = Arrays.copyOfRange(buf, pos, pos + len);
            pos += len;
            return slice;
        }

        void skipExact(int len) throws IOException {
            if (len < 0 || len > buf.length - pos) {
                throw new IOException("Truncated protobuf skip");
            }
            pos += len;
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
