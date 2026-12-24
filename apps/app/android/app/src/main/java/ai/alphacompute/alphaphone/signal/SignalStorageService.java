package ai.alphacompute.alphaphone.signal;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.signal.libsignal.messagebackup.AccountEntropyPool;
import org.signal.libsignal.protocol.ServiceId;
import org.signal.libsignal.zkgroup.InvalidInputException;
import org.signal.libsignal.zkgroup.ServerPublicParams;
import org.signal.libsignal.zkgroup.VerificationFailedException;
import org.signal.libsignal.zkgroup.auth.AuthCredentialPresentation;
import org.signal.libsignal.zkgroup.auth.AuthCredentialWithPni;
import org.signal.libsignal.zkgroup.auth.AuthCredentialWithPniResponse;
import org.signal.libsignal.zkgroup.auth.ClientZkAuthOperations;
import org.signal.libsignal.zkgroup.groups.ClientZkGroupCipher;
import org.signal.libsignal.zkgroup.groups.GroupMasterKey;
import org.signal.libsignal.zkgroup.groups.GroupSecretParams;
import org.signal.libsignal.zkgroup.groups.ProfileKeyCiphertext;
import org.signal.libsignal.zkgroup.groups.UuidCiphertext;
import org.signal.libsignal.zkgroup.profiles.ProfileKey;

/**
 * Signal Storage Service ({@code https://storage.signal.org/v1/storage/*}) and Groups V2
 * ({@code https://storage.signal.org/v2/groups/}) cryptographic decoder and strict HTTPS client.
 *
 * <p>Signal linked devices obtain peer display names, {@code profileKey}s, and Group V2
 * master keys from encrypted Storage Service records, and obtain Group V2 titles, descriptions,
 * avatars, and member lists (including member {@code profileKey}s) from Groups V2 decrypted with
 * {@link ClientZkGroupCipher}.
 */
final class SignalStorageService {
    static final String STORAGE_HOST = "storage.signal.org";
    static final String STORAGE_BASE_URL = "https://" + STORAGE_HOST;
    static final int KEY_BYTES = 32;
    static final int GCM_IV_BYTES = 12;
    static final int GCM_TAG_BITS = 128;
    static final int GCM_TAG_BYTES = 16;
    static final int MAX_MANIFEST_BYTES = 1024 * 1024;
    static final int MAX_ITEMS_RESPONSE_BYTES = 4 * 1024 * 1024;
    static final int MAX_GROUP_RESPONSE_BYTES = 1024 * 1024;
    static final int MAX_READ_BATCH = 100;
    static final int MAX_STORAGE_CONTACTS = 500;
    static final int MAX_STORAGE_GROUPS = 200;

    static final int IDENTIFIER_TYPE_CONTACT = 1;
    static final int IDENTIFIER_TYPE_GROUPV2 = 3;
    static final int IDENTIFIER_TYPE_ACCOUNT = 4;
    static final int MEMBER_ROLE_ADMIN = 2;

    private static final byte[] STORAGE_KEY_INFO = "Storage Service Encryption".getBytes(StandardCharsets.UTF_8);
    private static final byte[] ITEM_KEY_HKDF_PREFIX = "20240801_SIGNAL_STORAGE_SERVICE_ITEM_".getBytes(StandardCharsets.UTF_8);

    // Official Signal production ZKGroup ServerPublicParams (from Signal-Android build configuration).
    static final String ZKGROUP_SERVER_PUBLIC_PARAMS_B64 =
        "AMhf5ywVwITZMsff/eCyudZx9JDmkkkbV6PInzG4p8x3VqVJSFiMvnvlEKWuRob/1eaIetR31IYeAbm0NdOuHH8Q"
            + "i+Rexi1wLlpzIo1gstHWBfZzy1+qHRV5A4TqPp15YzBPm0WSggW6PbSn+F4lf57VCnHF7p8SvzAA2ZZJPYJU"
            + "Rt8X7bbg+H3i+PEjH9DXItNEqs2sNcug37xZQDLm7X36nOoGPs54XsEGzPdEV+itQNGUFEjY6X9Uv+Acuks7"
            + "NpyGvCoKxGwgKgE5XyJ+nNKlyHHOLb6N1NuHyBrZrgtY/JYJHRooo5CEqYKBqdFnmbTVGEkCvJKxLnjwKWf+"
            + "fEPoWeQFj5ObDjcKMZf2Jm2Ae69x+ikU5gBXsRmoF94GXTLfN0/vLt98KDPnxwAQL9j5V1jGOY8jQl6MLxEs"
            + "56cwXN0dqCnImzVH3TZT1cJ8SW1BRX6qIVxEzjsSGx3yxF3suAilPMqGRp4ffyopjMD1JXiKR2RwLKzizUe5"
            + "e8XyGOy9fplzhw3jVzTRyUZTRSZKkMLWcQ/gv0E4aONNqs4P+NameAZYOD12qRkxosQQP5uux6B2nRyZ7sAV"
            + "54DgFyLiRcq1FvwKw2EPQdk4HDoePrO/RNUbyNddnM/mMgj4FW65xCoT1LmjrIjsv/Ggdlx46ueczhMgtBun"
            + "x1/w8k8V+l8LVZ8gAT6wkU5J+DPQalQguMg12Jzug3q4TbdHiGCmD9EunCwOmsLuLJkz6EcSYXtrlDEnAM+h"
            + "icw7iergYLLlMXpfTdGxJCWJmP4zqUFeTTmsmhsjGBt7NiEB/9pFFEB3pSbf4iiUukw63Eo8Aqnf4iwob6X1"
            + "QviCWuc8t0LUlT9vALgh/f2DPVOOmR0RW6bgRvc7DSF20V/omg+YBw==";

    private static volatile ServerPublicParams cachedServerPublicParams;

    private SignalStorageService() {}

    /** Strictly allowlisted HTTPS transport seam for {@code https://storage.signal.org}. */
    interface StorageHttpClient {
        byte[] get(String path, String authorizationHeader, int maxBytes) throws IOException;
        byte[] putProtobuf(String path, String authorizationHeader, byte[] body, int maxBytes) throws IOException;
    }

    static final class HttpStatusException extends IOException {
        final int status;

        HttpStatusException(int status, String message) {
            super(message);
            this.status = status;
        }
    }

    /** Production HTTPS client strictly pinned to {@code https://storage.signal.org}, no redirects. */
    static final class HttpStorageClient implements StorageHttpClient {
        private static final int CONNECT_TIMEOUT_MS = 15_000;
        private static final int READ_TIMEOUT_MS = 30_000;

        @FunctionalInterface
        interface ConnectionOpener {
            HttpURLConnection open(URL url) throws IOException;
        }

        private final ConnectionOpener opener;

        HttpStorageClient() {
            this(url -> (HttpURLConnection) url.openConnection());
        }

        HttpStorageClient(ConnectionOpener opener) {
            this.opener = Objects.requireNonNull(opener, "opener");
        }

        @Override
        public byte[] get(String path, String authorizationHeader, int maxBytes) throws IOException {
            return execute("GET", path, authorizationHeader, null, maxBytes);
        }

        @Override
        public byte[] putProtobuf(String path, String authorizationHeader, byte[] body, int maxBytes) throws IOException {
            return execute("PUT", path, authorizationHeader, body == null ? new byte[0] : body, maxBytes);
        }

        private byte[] execute(String method, String path, String authorizationHeader, byte[] body, int maxBytes)
            throws IOException {
            if (maxBytes <= 0 || maxBytes > MAX_ITEMS_RESPONSE_BYTES) {
                throw new IOException("Invalid Storage Service response size cap");
            }
            String urlStr = buildStorageUrl(path);
            HttpURLConnection conn = opener.open(URI.create(urlStr).toURL());
            conn.setRequestMethod(method);
            conn.setInstanceFollowRedirects(false);
            conn.setUseCaches(false);
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            if (authorizationHeader != null && !authorizationHeader.isBlank()) {
                conn.setRequestProperty("Authorization", authorizationHeader);
            }
            try {
                if (body != null) {
                    conn.setDoOutput(true);
                    conn.setRequestProperty("Content-Type", "application/x-protobuf");
                    conn.setFixedLengthStreamingMode(body.length);
                    try (OutputStream out = conn.getOutputStream()) {
                        out.write(body);
                    }
                }
                int status = conn.getResponseCode();
                if (status < 200 || status >= 300) {
                    throw new HttpStatusException(status, "Signal storage request failed with HTTP " + status);
                }
                long declared = conn.getContentLengthLong();
                if (declared > maxBytes) {
                    throw new IOException("Signal storage response exceeds size cap");
                }
                try (InputStream in = conn.getInputStream()) {
                    return readBounded(in, maxBytes);
                }
            } finally {
                conn.disconnect();
            }
        }

        static String buildStorageUrl(String path) throws IOException {
            if (path == null || !path.startsWith("/") || path.length() > 256
                || path.contains("..") || path.contains("\\") || path.contains("://")
                || path.contains("?") || path.contains("#")) {
                throw new IOException("Invalid Signal storage request path");
            }
            for (int i = 0; i < path.length(); i++) {
                char c = path.charAt(i);
                if (c <= 0x20 || c >= 0x7f) {
                    throw new IOException("Invalid character in Signal storage request path");
                }
            }
            String candidate = STORAGE_BASE_URL + path;
            URI uri;
            try {
                uri = URI.create(candidate);
            } catch (IllegalArgumentException invalid) {
                throw new IOException("Malformed Signal storage URL", invalid);
            }
            if (!"https".equalsIgnoreCase(uri.getScheme())
                || !STORAGE_HOST.equalsIgnoreCase(uri.getHost())
                || uri.getUserInfo() != null
                || (uri.getPort() != -1 && uri.getPort() != 443)) {
                throw new IOException("Signal storage URL violates host allowlist");
            }
            return candidate;
        }

        private static byte[] readBounded(InputStream in, int maxBytes) throws IOException {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int total = 0;
            int read;
            while ((read = in.read(buf)) >= 0) {
                total += read;
                if (total > maxBytes) {
                    throw new IOException("Signal storage response exceeded byte cap");
                }
                out.write(buf, 0, read);
            }
            return out.toByteArray();
        }
    }

    // ---- Models ----

    record StorageManifest(long version, byte[] encryptedValue) {}

    record ManifestIdentifier(byte[] raw, int type) {}

    record ManifestRecord(long version, List<ManifestIdentifier> identifiers, int sourceDevice, byte[] recordIkm) {}

    record StorageItem(byte[] key, byte[] value) {}

    record StorageContact(
        String aci,
        String e164,
        byte[] profileKey,
        String givenName,
        String familyName,
        String systemGivenName,
        String systemFamilyName,
        String systemNickname,
        String nicknameGiven,
        String nicknameFamily,
        String sharedGiven,
        String sharedFamily,
        String username,
        boolean blocked,
        boolean archived,
        boolean hidden
    ) {
        StorageContact {
            profileKey = (profileKey != null && profileKey.length == KEY_BYTES) ? profileKey.clone() : null;
        }

        @Override public byte[] profileKey() {
            return profileKey == null ? null : profileKey.clone();
        }

        String nickname() {
            return combineNameParts(nicknameGiven, nicknameFamily);
        }

        String systemName() {
            String sys = combineNameParts(systemGivenName, systemFamilyName);
            return sys != null ? sys : trimToNull(systemNickname);
        }

        /** Preferred display name following Signal priority: nickname > system contact > profile > shared. */
        String bestDisplayName() {
            String nick = nickname();
            if (nick != null) return nick;
            String sys = systemName();
            if (sys != null) return sys;
            String prof = combineNameParts(givenName, familyName);
            if (prof != null) return prof;
            return combineNameParts(sharedGiven, sharedFamily);
        }
    }

    record StorageGroup(byte[] masterKey, boolean blocked, boolean archived) {
        StorageGroup {
            masterKey = (masterKey != null && masterKey.length == KEY_BYTES) ? masterKey.clone() : null;
        }

        @Override public byte[] masterKey() {
            return masterKey == null ? null : masterKey.clone();
        }
    }

    record StorageRecord(StorageContact contact, StorageGroup groupV2) {}

    record StorageSyncSnapshot(long manifestVersion, List<StorageContact> contacts, List<StorageGroup> groups) {}

    record GroupAttributeBlob(String title, byte[] avatar, int disappearingSeconds, String description) {}

    record GroupMemberInfo(String aci, boolean admin, byte[] profileKey) {
        GroupMemberInfo {
            profileKey = (profileKey != null && profileKey.length == KEY_BYTES) ? profileKey.clone() : null;
        }

        @Override public byte[] profileKey() {
            return profileKey == null ? null : profileKey.clone();
        }
    }

    /** The whole current state of a group; an empty description means it has none, a null one that it could not be read. */
    record GroupV2Details(
        byte[] masterKey,
        String title,
        String description,
        String avatarUrl,
        int disappearingSeconds,
        boolean announcementsOnly,
        boolean terminated,
        int revision,
        List<GroupMemberInfo> members
    ) {
        GroupV2Details {
            masterKey = masterKey == null ? null : masterKey.clone();
            members = members == null ? List.of() : List.copyOf(members);
        }

        @Override public byte[] masterKey() {
            return masterKey == null ? null : masterKey.clone();
        }

        List<ServiceId> recipientsFor(String selfAci) throws IOException {
            if (terminated || selfAci == null) throw new IOException("Group is unavailable");
            boolean allowed = false;
            LinkedHashSet<ServiceId> peers = new LinkedHashSet<>();
            for (GroupMemberInfo member : members) {
                if (member.aci().equalsIgnoreCase(selfAci)) {
                    allowed = !announcementsOnly || member.admin();
                } else {
                    try {
                        peers.add(ServiceId.Aci.parseFromString(member.aci()));
                    } catch (ServiceId.InvalidServiceIdException invalid) {
                        throw new IOException("Invalid group member", invalid);
                    }
                }
            }
            if (!allowed || peers.isEmpty() || peers.size() + 1 != members.size()) {
                throw new IOException("Group membership does not allow delivery");
            }
            return List.copyOf(peers);
        }
    }

    private record RawGroupMember(byte[] userId, int role, byte[] profileKey) {}

    private record RawGroup(
        byte[] titleCiphertext,
        byte[] descriptionCiphertext,
        String avatarUrl,
        byte[] timerCiphertext,
        int version,
        List<RawGroupMember> members,
        boolean announcementsOnly,
        boolean terminated
    ) {}

    // ---- Key Derivation & AES-256-GCM ----

    static byte[] deriveMasterKeyFromAep(String accountEntropyPool) {
        if (accountEntropyPool == null) return null;
        String normalized = accountEntropyPool.trim().toLowerCase(Locale.ROOT);
        if (normalized.isEmpty() || !AccountEntropyPool.isValid(normalized)) return null;
        byte[] master = AccountEntropyPool.deriveSvrKey(normalized);
        return master != null && master.length == KEY_BYTES ? master : null;
    }

    static byte[] deriveStorageKeyFromMasterKey(byte[] masterKey32) throws GeneralSecurityException {
        if (masterKey32 == null || masterKey32.length != KEY_BYTES) {
            throw new IllegalArgumentException("Master key must be exactly 32 bytes");
        }
        return hmacSha256(masterKey32, STORAGE_KEY_INFO);
    }

    static byte[] deriveStorageKeyFromAep(String accountEntropyPool) throws GeneralSecurityException {
        byte[] master = deriveMasterKeyFromAep(accountEntropyPool);
        if (master == null) return null;
        return deriveStorageKeyFromMasterKey(master);
    }

    static byte[] deriveManifestKey(byte[] storageKey32, long version) throws GeneralSecurityException {
        if (storageKey32 == null || storageKey32.length != KEY_BYTES) {
            throw new IllegalArgumentException("Storage key must be exactly 32 bytes");
        }
        return hmacSha256(storageKey32, ("Manifest_" + version).getBytes(StandardCharsets.UTF_8));
    }

    static byte[] deriveItemKey(byte[] storageKey32, byte[] recordIkm, byte[] rawId) throws GeneralSecurityException {
        if (rawId == null || rawId.length == 0) {
            throw new IllegalArgumentException("Storage item identifier must not be empty");
        }
        if (recordIkm != null && recordIkm.length == KEY_BYTES) {
            byte[] info = new byte[ITEM_KEY_HKDF_PREFIX.length + rawId.length];
            System.arraycopy(ITEM_KEY_HKDF_PREFIX, 0, info, 0, ITEM_KEY_HKDF_PREFIX.length);
            System.arraycopy(rawId, 0, info, ITEM_KEY_HKDF_PREFIX.length, rawId.length);
            return hkdfSha256(recordIkm, new byte[0], info, KEY_BYTES);
        }
        if (storageKey32 == null || storageKey32.length != KEY_BYTES) {
            throw new IllegalArgumentException("Storage key must be exactly 32 bytes");
        }
        String label = "Item_" + Base64.getEncoder().encodeToString(rawId);
        return hmacSha256(storageKey32, label.getBytes(StandardCharsets.UTF_8));
    }

    static byte[] hmacSha256(byte[] key, byte[] data) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        return mac.doFinal(data);
    }

    /** RFC 5869 HKDF-SHA256 matching {@code org.signal.libsignal.protocol.kdf.HKDF}. */
    static byte[] hkdfSha256(byte[] ikm, byte[] salt, byte[] info, int outputLength) throws GeneralSecurityException {
        if (outputLength <= 0 || outputLength > 255 * 32) {
            throw new IllegalArgumentException("Invalid HKDF output length");
        }
        byte[] actualSalt = (salt == null || salt.length == 0) ? new byte[32] : salt;
        byte[] prk = hmacSha256(actualSalt, ikm);
        byte[] infoBytes = info == null ? new byte[0] : info;
        ByteArrayOutputStream okm = new ByteArrayOutputStream(outputLength);
        byte[] previous = new byte[0];
        int counter = 1;
        while (okm.size() < outputLength) {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(prk, "HmacSHA256"));
            mac.update(previous);
            mac.update(infoBytes);
            mac.update((byte) counter);
            previous = mac.doFinal();
            int remaining = outputLength - okm.size();
            okm.write(previous, 0, Math.min(previous.length, remaining));
            counter += 1;
        }
        return okm.toByteArray();
    }

    static byte[] encryptStorageBlob(byte[] key32, byte[] iv12, byte[] plaintext) throws GeneralSecurityException {
        if (key32 == null || key32.length != KEY_BYTES) {
            throw new IllegalArgumentException("AES-256 key must be 32 bytes");
        }
        if (iv12 == null || iv12.length != GCM_IV_BYTES) {
            throw new IllegalArgumentException("GCM IV must be 12 bytes");
        }
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key32, "AES"), new GCMParameterSpec(GCM_TAG_BITS, iv12));
        byte[] ct = cipher.doFinal(plaintext == null ? new byte[0] : plaintext);
        byte[] out = new byte[GCM_IV_BYTES + ct.length];
        System.arraycopy(iv12, 0, out, 0, GCM_IV_BYTES);
        System.arraycopy(ct, 0, out, GCM_IV_BYTES, ct.length);
        return out;
    }

    static byte[] decryptStorageBlob(byte[] key32, byte[] ivAndCiphertextAndTag) throws GeneralSecurityException {
        if (key32 == null || key32.length != KEY_BYTES) {
            throw new IllegalArgumentException("AES-256 key must be 32 bytes");
        }
        if (ivAndCiphertextAndTag == null || ivAndCiphertextAndTag.length < GCM_IV_BYTES + GCM_TAG_BYTES) {
            throw new GeneralSecurityException("Encrypted storage blob is truncated");
        }
        byte[] iv = Arrays.copyOfRange(ivAndCiphertextAndTag, 0, GCM_IV_BYTES);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key32, "AES"), new GCMParameterSpec(GCM_TAG_BITS, iv));
        return cipher.doFinal(ivAndCiphertextAndTag, GCM_IV_BYTES, ivAndCiphertextAndTag.length - GCM_IV_BYTES);
    }

    // ---- High-level Storage Service & Groups V2 Fetch ----

    static StorageSyncSnapshot fetchStorageContactsAndGroups(
        StorageHttpClient httpClient,
        String basicAuthHeader,
        byte[] storageKey32,
        long knownManifestVersion
    ) throws IOException, GeneralSecurityException {
        Objects.requireNonNull(httpClient, "httpClient");
        if (storageKey32 == null || storageKey32.length != KEY_BYTES) {
            throw new IllegalArgumentException("Storage key must be 32 bytes");
        }
        byte[] manifestBytes = httpClient.get("/v1/storage/manifest", basicAuthHeader, MAX_MANIFEST_BYTES);
        StorageManifest manifest = decodeStorageManifest(manifestBytes);
        if (manifest.encryptedValue() == null || manifest.encryptedValue().length == 0) {
            throw new IOException("Signal storage manifest missing encrypted payload");
        }
        if (knownManifestVersion > 0L && manifest.version() <= knownManifestVersion) {
            return null;
        }
        byte[] manifestKey = deriveManifestKey(storageKey32, manifest.version());
        byte[] decryptedManifest = decryptStorageBlob(manifestKey, manifest.encryptedValue());
        ManifestRecord record = decodeManifestRecord(decryptedManifest);

        List<byte[]> keysToFetch = new ArrayList<>();
        int contactCount = 0;
        int groupCount = 0;
        for (ManifestIdentifier id : record.identifiers()) {
            if (id.raw() == null || id.raw().length == 0) continue;
            if (id.type() == IDENTIFIER_TYPE_CONTACT && contactCount < MAX_STORAGE_CONTACTS) {
                keysToFetch.add(id.raw());
                contactCount += 1;
            } else if (id.type() == IDENTIFIER_TYPE_GROUPV2 && groupCount < MAX_STORAGE_GROUPS) {
                keysToFetch.add(id.raw());
                groupCount += 1;
            }
        }

        List<StorageContact> contacts = new ArrayList<>();
        List<StorageGroup> groups = new ArrayList<>();
        for (int start = 0; start < keysToFetch.size(); start += MAX_READ_BATCH) {
            int end = Math.min(start + MAX_READ_BATCH, keysToFetch.size());
            byte[] readBody = encodeReadOperation(keysToFetch.subList(start, end));
            byte[] respBytes = httpClient.putProtobuf("/v1/storage/read", basicAuthHeader, readBody, MAX_ITEMS_RESPONSE_BYTES);
            List<StorageItem> items = decodeStorageItems(respBytes);
            for (StorageItem item : items) {
                if (item.key() == null || item.key().length == 0 || item.value() == null || item.value().length == 0) {
                    continue;
                }
                try {
                    byte[] itemKey = deriveItemKey(storageKey32, record.recordIkm(), item.key());
                    byte[] itemPlain = decryptStorageBlob(itemKey, item.value());
                    StorageRecord parsed = decodeStorageRecord(itemPlain);
                    if (parsed.contact() != null) contacts.add(parsed.contact());
                    if (parsed.groupV2() != null) groups.add(parsed.groupV2());
                } catch (GeneralSecurityException | IOException ignoredSingleItem) {
                    // Fail-soft per individual item so one malformed record never blocks remaining contacts/groups.
                }
            }
        }
        return new StorageSyncSnapshot(manifest.version(), contacts, groups);
    }

    static ServerPublicParams serverPublicParams() throws InvalidInputException {
        ServerPublicParams cached = cachedServerPublicParams;
        if (cached != null) return cached;
        ServerPublicParams created = new ServerPublicParams(Base64.getDecoder().decode(ZKGROUP_SERVER_PUBLIC_PARAMS_B64));
        cachedServerPublicParams = created;
        return created;
    }

    static String buildGroupV2AuthHeader(GroupSecretParams secretParams, AuthCredentialPresentation presentation) {
        String username = toHexLower(secretParams.getPublicParams().serialize());
        String password = toHexLower(presentation.serialize());
        return "Basic " + Base64.getEncoder().encodeToString((username + ":" + password).getBytes(StandardCharsets.UTF_8));
    }

    static GroupV2Details fetchAndDecryptGroupV2(
        StorageHttpClient httpClient,
        byte[] groupMasterKey32,
        ServiceId.Aci selfAci,
        ServiceId.Pni selfPni,
        long redemptionTimeSeconds,
        byte[] authCredentialResponseBytes
    ) throws IOException, InvalidInputException, VerificationFailedException {
        Objects.requireNonNull(httpClient, "httpClient");
        if (groupMasterKey32 == null || groupMasterKey32.length != KEY_BYTES) {
            throw new IllegalArgumentException("Group master key must be 32 bytes");
        }
        if (selfAci == null || selfPni == null || authCredentialResponseBytes == null || authCredentialResponseBytes.length == 0) {
            throw new IllegalArgumentException("Missing ACI, PNI, or group auth credential response");
        }
        ClientZkAuthOperations authOps = new ClientZkAuthOperations(serverPublicParams());
        AuthCredentialWithPni credential = authOps.receiveAuthCredentialWithPniAsServiceId(
            selfAci,
            selfPni,
            redemptionTimeSeconds,
            new AuthCredentialWithPniResponse(authCredentialResponseBytes)
        );
        GroupSecretParams secretParams = GroupSecretParams.deriveFromMasterKey(new GroupMasterKey(groupMasterKey32));
        AuthCredentialPresentation presentation = authOps.createAuthCredentialPresentation(secretParams, credential);
        String authHeader = buildGroupV2AuthHeader(secretParams, presentation);
        byte[] responseBytes = httpClient.get("/v2/groups/", authHeader, MAX_GROUP_RESPONSE_BYTES);
        return decryptGroupV2Response(groupMasterKey32, responseBytes);
    }

    static GroupV2Details decryptGroupV2Response(byte[] groupMasterKey32, byte[] groupResponseBytes)
        throws IOException, InvalidInputException, VerificationFailedException {
        RawGroup raw = decodeGroupResponse(groupResponseBytes);
        if (raw == null) {
            throw new IOException("Signal Groups V2 response missing group payload");
        }
        GroupSecretParams secretParams = GroupSecretParams.deriveFromMasterKey(new GroupMasterKey(groupMasterKey32));
        ClientZkGroupCipher cipher = new ClientZkGroupCipher(secretParams);

        String title = null;
        if (raw.titleCiphertext() != null && raw.titleCiphertext().length > 0) {
            title = trimToNull(decodeGroupAttributeBlob(cipher.decryptBlob(raw.titleCiphertext())).title());
        }
        String description = "";
        if (raw.descriptionCiphertext() != null && raw.descriptionCiphertext().length > 0) {
            try {
                String text = decodeGroupAttributeBlob(cipher.decryptBlob(raw.descriptionCiphertext())).description();
                if (text != null) description = text.trim();
            } catch (VerificationFailedException | IOException unreadable) {
                description = null;
            }
        }
        int disappearingSeconds = 0;
        if (raw.timerCiphertext() != null && raw.timerCiphertext().length > 0) {
            disappearingSeconds = decodeGroupAttributeBlob(cipher.decryptBlob(raw.timerCiphertext())).disappearingSeconds();
            if (disappearingSeconds < 0) throw new IOException("Invalid group timer");
        }

        List<GroupMemberInfo> members = new ArrayList<>(raw.members().size());
        for (RawGroupMember m : raw.members()) {
            if (m.userId() == null || m.userId().length == 0 || m.role() == 0) {
                throw new IOException("Incomplete group member");
            }
            ServiceId memberId = cipher.decrypt(new UuidCiphertext(m.userId()));
            if (!(memberId instanceof ServiceId.Aci memberAci)) throw new IOException("Invalid group member");
            byte[] profileKey = null;
            if (m.profileKey() != null && m.profileKey().length > 0) {
                try {
                    ProfileKey pk = cipher.decryptProfileKey(new ProfileKeyCiphertext(m.profileKey()), memberAci);
                    profileKey = pk.serialize();
                } catch (InvalidInputException | VerificationFailedException ignored) {
                }
            }
            members.add(new GroupMemberInfo(
                memberAci.toServiceIdString().toLowerCase(Locale.ROOT),
                m.role() == MEMBER_ROLE_ADMIN,
                profileKey
            ));
        }

        return new GroupV2Details(
            groupMasterKey32,
            title,
            description,
            trimToNull(raw.avatarUrl()),
            disappearingSeconds,
            raw.announcementsOnly(),
            raw.terminated(),
            raw.version(),
            members
        );
    }

    static byte[] decryptGroupV2Avatar(byte[] groupMasterKey32, byte[] encryptedAvatarBytes)
        throws IOException, InvalidInputException, VerificationFailedException {
        if (groupMasterKey32 == null || groupMasterKey32.length != KEY_BYTES
            || encryptedAvatarBytes == null || encryptedAvatarBytes.length == 0) {
            throw new IOException("Invalid group avatar decryption inputs");
        }
        GroupSecretParams secretParams = GroupSecretParams.deriveFromMasterKey(new GroupMasterKey(groupMasterKey32));
        byte[] decryptedBlob = new ClientZkGroupCipher(secretParams).decryptBlob(encryptedAvatarBytes);
        GroupAttributeBlob blob = decodeGroupAttributeBlob(decryptedBlob);
        if (blob.avatar() == null || blob.avatar().length == 0) {
            throw new IOException("Decrypted group avatar blob is empty");
        }
        return blob.avatar();
    }

    // ---- Protobuf Wire Codecs ----

    static StorageManifest decodeStorageManifest(byte[] bytes) throws IOException {
        ProtoReader r = new ProtoReader(bytes);
        long version = 0L;
        byte[] value = null;
        while (!r.eof()) {
            int tag = (int) r.readVarint();
            int field = tag >>> 3;
            int wire = tag & 7;
            if (field == 1 && wire == 0) version = r.readVarint();
            else if (field == 2 && wire == 2) value = r.readBytes();
            else r.skip(wire);
        }
        return new StorageManifest(version, value);
    }

    static ManifestRecord decodeManifestRecord(byte[] bytes) throws IOException {
        ProtoReader r = new ProtoReader(bytes);
        long version = 0L;
        int sourceDevice = 0;
        List<ManifestIdentifier> identifiers = new ArrayList<>();
        byte[] recordIkm = null;
        while (!r.eof()) {
            int tag = (int) r.readVarint();
            int field = tag >>> 3;
            int wire = tag & 7;
            if (field == 1 && wire == 0) version = r.readVarint();
            else if (field == 2 && wire == 2) identifiers.add(decodeManifestIdentifier(r.readBytes()));
            else if (field == 3 && wire == 0) sourceDevice = (int) r.readVarint();
            else if (field == 4 && wire == 2) recordIkm = r.readBytes();
            else r.skip(wire);
        }
        return new ManifestRecord(version, identifiers, sourceDevice, recordIkm);
    }

    private static ManifestIdentifier decodeManifestIdentifier(byte[] bytes) throws IOException {
        ProtoReader r = new ProtoReader(bytes);
        byte[] raw = null;
        int type = 0;
        while (!r.eof()) {
            int tag = (int) r.readVarint();
            int field = tag >>> 3;
            int wire = tag & 7;
            if (field == 1 && wire == 2) raw = r.readBytes();
            else if (field == 2 && wire == 0) type = (int) r.readVarint();
            else r.skip(wire);
        }
        return new ManifestIdentifier(raw, type);
    }

    static byte[] encodeReadOperation(List<byte[]> keys) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (keys != null) {
            for (byte[] key : keys) {
                if (key == null || key.length == 0) continue;
                writeBytesField(out, 1, key);
            }
        }
        return out.toByteArray();
    }

    static List<StorageItem> decodeStorageItems(byte[] bytes) throws IOException {
        ProtoReader r = new ProtoReader(bytes);
        List<StorageItem> items = new ArrayList<>();
        while (!r.eof()) {
            int tag = (int) r.readVarint();
            int field = tag >>> 3;
            int wire = tag & 7;
            if (field == 1 && wire == 2) items.add(decodeStorageItem(r.readBytes()));
            else r.skip(wire);
        }
        return items;
    }

    private static StorageItem decodeStorageItem(byte[] bytes) throws IOException {
        ProtoReader r = new ProtoReader(bytes);
        byte[] key = null;
        byte[] value = null;
        while (!r.eof()) {
            int tag = (int) r.readVarint();
            int field = tag >>> 3;
            int wire = tag & 7;
            if (field == 1 && wire == 2) key = r.readBytes();
            else if (field == 2 && wire == 2) value = r.readBytes();
            else r.skip(wire);
        }
        return new StorageItem(key, value);
    }

    static StorageRecord decodeStorageRecord(byte[] bytes) throws IOException {
        ProtoReader r = new ProtoReader(bytes);
        StorageContact contact = null;
        StorageGroup groupV2 = null;
        while (!r.eof()) {
            int tag = (int) r.readVarint();
            int field = tag >>> 3;
            int wire = tag & 7;
            if (field == 1 && wire == 2) contact = decodeContactRecord(r.readBytes());
            else if (field == 3 && wire == 2) groupV2 = decodeGroupV2Record(r.readBytes());
            else r.skip(wire);
        }
        return new StorageRecord(contact, groupV2);
    }

    static StorageContact decodeContactRecord(byte[] bytes) throws IOException {
        ProtoReader r = new ProtoReader(bytes);
        String aci = null;
        String aciFromBinary = null;
        String e164 = null;
        byte[] profileKey = null;
        String givenName = null;
        String familyName = null;
        String username = null;
        boolean blocked = false;
        boolean archived = false;
        String systemGiven = null;
        String systemFamily = null;
        String systemNickname = null;
        boolean hidden = false;
        String nicknameGiven = null;
        String nicknameFamily = null;
        String sharedGiven = null;
        String sharedFamily = null;

        while (!r.eof()) {
            int tag = (int) r.readVarint();
            int field = tag >>> 3;
            int wire = tag & 7;
            if (field == 1 && wire == 2) aci = trimToNull(r.readString());
            else if (field == 2 && wire == 2) e164 = trimToNull(r.readString());
            else if (field == 3 && wire == 2) {
                byte[] pk = r.readBytes();
                if (pk.length == KEY_BYTES) profileKey = pk;
            } else if (field == 6 && wire == 2) givenName = trimToNull(r.readString());
            else if (field == 7 && wire == 2) familyName = trimToNull(r.readString());
            else if (field == 8 && wire == 2) username = trimToNull(r.readString());
            else if (field == 9 && wire == 0) blocked = r.readVarint() != 0L;
            else if (field == 11 && wire == 0) archived = r.readVarint() != 0L;
            else if (field == 17 && wire == 2) systemGiven = trimToNull(r.readString());
            else if (field == 18 && wire == 2) systemFamily = trimToNull(r.readString());
            else if (field == 19 && wire == 2) systemNickname = trimToNull(r.readString());
            else if (field == 20 && wire == 0) hidden = r.readVarint() != 0L;
            else if (field == 22 && wire == 2) {
                String[] name = decodeNamePair(r.readBytes());
                nicknameGiven = name[0];
                nicknameFamily = name[1];
            } else if (field == 25 && wire == 2) aciFromBinary = decodeUuidBinary(r.readBytes());
            else if (field == 30 && wire == 2) {
                String[] name = decodeNamePair(r.readBytes());
                sharedGiven = name[0];
                sharedFamily = name[1];
            } else {
                r.skip(wire);
            }
        }
        String resolvedAci = aci != null ? aci : aciFromBinary;
        if (resolvedAci == null && e164 == null) return null;
        return new StorageContact(
            resolvedAci,
            e164,
            profileKey,
            givenName,
            familyName,
            systemGiven,
            systemFamily,
            systemNickname,
            nicknameGiven,
            nicknameFamily,
            sharedGiven,
            sharedFamily,
            username,
            blocked,
            archived,
            hidden
        );
    }

    private static String[] decodeNamePair(byte[] bytes) throws IOException {
        ProtoReader r = new ProtoReader(bytes);
        String given = null;
        String family = null;
        while (!r.eof()) {
            int tag = (int) r.readVarint();
            int field = tag >>> 3;
            int wire = tag & 7;
            if (field == 1 && wire == 2) given = trimToNull(r.readString());
            else if (field == 2 && wire == 2) family = trimToNull(r.readString());
            else r.skip(wire);
        }
        return new String[] { given, family };
    }

    private static StorageGroup decodeGroupV2Record(byte[] bytes) throws IOException {
        ProtoReader r = new ProtoReader(bytes);
        byte[] masterKey = null;
        boolean blocked = false;
        boolean archived = false;
        while (!r.eof()) {
            int tag = (int) r.readVarint();
            int field = tag >>> 3;
            int wire = tag & 7;
            if (field == 1 && wire == 2) {
                byte[] key = r.readBytes();
                if (key.length == KEY_BYTES) masterKey = key;
            } else if (field == 2 && wire == 0) blocked = r.readVarint() != 0L;
            else if (field == 4 && wire == 0) archived = r.readVarint() != 0L;
            else r.skip(wire);
        }
        return masterKey == null ? null : new StorageGroup(masterKey, blocked, archived);
    }

    private static RawGroup decodeGroupResponse(byte[] bytes) throws IOException {
        ProtoReader r = new ProtoReader(bytes);
        RawGroup group = null;
        while (!r.eof()) {
            int tag = (int) r.readVarint();
            int field = tag >>> 3;
            int wire = tag & 7;
            if (field == 1 && wire == 2) group = decodeRawGroup(r.readBytes());
            else r.skip(wire);
        }
        return group;
    }

    private static RawGroup decodeRawGroup(byte[] bytes) throws IOException {
        ProtoReader r = new ProtoReader(bytes);
        byte[] title = null;
        byte[] description = null;
        String avatarUrl = null;
        byte[] timer = null;
        int version = 0;
        List<RawGroupMember> members = new ArrayList<>();
        boolean announcementsOnly = false;
        boolean terminated = false;
        while (!r.eof()) {
            int tag = (int) r.readVarint();
            int field = tag >>> 3;
            int wire = tag & 7;
            if (field == 2 && wire == 2) title = r.readBytes();
            else if (field == 3 && wire == 2) avatarUrl = r.readString();
            else if (field == 4 && wire == 2) timer = r.readBytes();
            else if (field == 6 && wire == 0) {
                long revision = r.readVarint();
                if (revision < 0 || revision > Integer.MAX_VALUE) throw new IOException("Invalid group revision");
                version = (int) revision;
            }
            else if (field == 7 && wire == 2) members.add(decodeRawMember(r.readBytes()));
            else if (field == 11 && wire == 2) description = r.readBytes();
            else if (field == 12 && wire == 0) announcementsOnly = r.readVarint() != 0L;
            else if (field == 14 && wire == 0) terminated = r.readVarint() != 0L;
            else r.skip(wire);
        }
        return new RawGroup(title, description, avatarUrl, timer, version, members, announcementsOnly, terminated);
    }

    private static RawGroupMember decodeRawMember(byte[] bytes) throws IOException {
        ProtoReader r = new ProtoReader(bytes);
        byte[] userId = null;
        int role = 0;
        byte[] profileKey = null;
        while (!r.eof()) {
            int tag = (int) r.readVarint();
            int field = tag >>> 3;
            int wire = tag & 7;
            if (field == 1 && wire == 2) userId = r.readBytes();
            else if (field == 2 && wire == 0) {
                long value = r.readVarint();
                if (value != 1 && value != MEMBER_ROLE_ADMIN) throw new IOException("Invalid group role");
                role = (int) value;
            }
            else if (field == 3 && wire == 2) profileKey = r.readBytes();
            else r.skip(wire);
        }
        return new RawGroupMember(userId, role, profileKey);
    }

    static GroupAttributeBlob decodeGroupAttributeBlob(byte[] bytes) throws IOException {
        ProtoReader r = new ProtoReader(bytes);
        String title = null;
        byte[] avatar = null;
        int duration = 0;
        String description = null;
        while (!r.eof()) {
            int tag = (int) r.readVarint();
            int field = tag >>> 3;
            int wire = tag & 7;
            if (field == 1 && wire == 2) title = r.readString();
            else if (field == 2 && wire == 2) avatar = r.readBytes();
            else if (field == 3 && wire == 0) duration = (int) r.readVarint();
            else if (field == 4 && wire == 2) description = r.readString();
            else r.skip(wire);
        }
        return new GroupAttributeBlob(title, avatar, duration, description);
    }

    static String combineNameParts(String given, String family) {
        String g = trimToNull(given);
        String f = trimToNull(family);
        if (g != null && f != null) return g + " " + f;
        return g != null ? g : f;
    }

    private static String decodeUuidBinary(byte[] raw) {
        if (raw == null) return null;
        int offset;
        if (raw.length == 16) {
            offset = 0;
        } else if (raw.length == 17 && raw[0] == 0) {
            offset = 1;
        } else {
            return null;
        }
        ByteBuffer buf = ByteBuffer.wrap(raw, offset, 16);
        long msb = buf.getLong();
        long lsb = buf.getLong();
        if (msb == 0L && lsb == 0L) return null;
        return new UUID(msb, lsb).toString().toLowerCase(Locale.ROOT);
    }

    private static String trimToNull(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String toHexLower(byte[] bytes) {
        char[] hex = "0123456789abcdef".toCharArray();
        char[] out = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xff;
            out[i * 2] = hex[v >>> 4];
            out[i * 2 + 1] = hex[v & 0x0f];
        }
        return new String(out);
    }

    private static void writeVarint(ByteArrayOutputStream out, long value) {
        long v = value;
        while ((v & ~0x7fL) != 0L) {
            out.write((int) ((v & 0x7fL) | 0x80L));
            v >>>= 7;
        }
        out.write((int) v);
    }

    private static void writeBytesField(ByteArrayOutputStream out, int field, byte[] bytes) {
        writeVarint(out, ((long) field << 3) | 2L);
        writeVarint(out, bytes.length);
        out.write(bytes, 0, bytes.length);
    }

    private static final class ProtoReader {
        private final byte[] buf;
        private int pos;

        ProtoReader(byte[] buf) {
            this.buf = buf == null ? new byte[0] : buf;
        }

        boolean eof() {
            return pos >= buf.length;
        }

        long readVarint() throws IOException {
            long result = 0L;
            int shift = 0;
            while (pos < buf.length && shift < 64) {
                int b = buf[pos++] & 0xff;
                result |= (long) (b & 0x7f) << shift;
                if ((b & 0x80) == 0) return result;
                shift += 7;
            }
            throw new IOException("Malformed varint in Signal storage protobuf");
        }

        byte[] readBytes() throws IOException {
            long lenLong = readVarint();
            if (lenLong < 0L || lenLong > buf.length - pos) {
                throw new IOException("Truncated length-delimited field in Signal storage protobuf");
            }
            int len = (int) lenLong;
            byte[] out = Arrays.copyOfRange(buf, pos, pos + len);
            pos += len;
            return out;
        }

        String readString() throws IOException {
            return new String(readBytes(), StandardCharsets.UTF_8);
        }

        void skip(int wireType) throws IOException {
            switch (wireType) {
                case 0 -> readVarint();
                case 1 -> skipBytes(8);
                case 2 -> {
                    long len = readVarint();
                    if (len < 0L || len > buf.length - pos) throw new IOException("Truncated skip field");
                    pos += (int) len;
                }
                case 5 -> skipBytes(4);
                default -> throw new IOException("Unsupported protobuf wire type: " + wireType);
            }
        }

        private void skipBytes(int count) throws IOException {
            if (count < 0 || count > buf.length - pos) throw new IOException("Truncated fixed protobuf field");
            pos += count;
        }
    }
}
