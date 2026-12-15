package ai.alphacompute.alphaphone;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.system.ErrnoException;
import android.system.Os;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Android Keystore AES-256-GCM encrypted persistence for owner-supplied Direct-Key (BYOK) LLM and
 * voice provider settings inside AlphaCore.
 */
public final class AlphaDirectConfigStore {
    static final int MAX_API_KEY_LENGTH = 1024;
    private static final int MAX_URL_LENGTH = 2048;
    private static final int MAX_FIELD_LENGTH = 256;
    private static final String DIR_NAME = "direct-config";
    private static final String FILE_NAME = "config.enc";
    private static final String ANDROID_KEYSTORE = "AndroidKeyStore";
    private static final String KEY_ALIAS = "alpha.core.direct.config.v1";
    private static final String CIPHER_TRANSFORMATION = "AES/GCM/NoPadding";
    private static final byte FORMAT_VERSION = 1;
    private static final int GCM_IV_LENGTH = 12;
    private static final int GCM_TAG_BITS = 128;
    private static final byte[] FORMAT_AAD = "alpha.core.direct.config.v1".getBytes(StandardCharsets.UTF_8);
    private static final Set<PosixFilePermission> DIR_PRIVATE = PosixFilePermissions.fromString("rwx------");
    private static final Set<PosixFilePermission> FILE_PRIVATE = PosixFilePermissions.fromString("rw-------");

    private static final Object LOCK = new Object();
    private static volatile CipherBackend cipherBackend = new KeystoreCipherBackend();
    private static String cachedPath;
    private static long cachedLastModified = Long.MIN_VALUE;
    private static volatile StoredBundle cachedBundle;

    interface CipherBackend {
        byte[] encrypt(byte[] plaintext) throws GeneralSecurityException, IOException;
        byte[] decrypt(byte[] ciphertext) throws GeneralSecurityException, IOException;
    }

    public record LlmConfig(
        boolean enabled,
        String provider,
        String baseUrl,
        String model,
        String apiKey,
        long version,
        long updatedAtMs
    ) {
        public boolean isUsable() {
            return enabled
                && normalizeHttpsBaseUrl(baseUrl) != null
                && !trimToEmpty(model).isEmpty()
                && isValidApiKey(apiKey)
                && version >= 1L;
        }

        public String maskedKey() {
            return maskSecret(apiKey);
        }

        public JSONObject toSafeJson() throws JSONException {
            boolean hasKey = apiKey != null && !apiKey.isEmpty();
            return new JSONObject()
                .put("enabled", enabled)
                .put("configured", isUsable())
                .put("provider", provider == null || provider.isEmpty() ? "custom" : provider)
                .put("baseUrl", baseUrl == null ? "" : baseUrl)
                .put("model", model == null ? "" : model)
                .put("maskedKey", maskedKey())
                .put("hasApiKey", hasKey)
                .put("version", version)
                .put("updatedAtMs", updatedAtMs);
        }

        @Override public String toString() {
            return "LlmConfig[enabled=" + enabled
                + ", provider=" + provider
                + ", baseUrl=" + baseUrl
                + ", model=" + model
                + ", hasApiKey=" + (apiKey != null && !apiKey.isEmpty())
                + ", version=" + version
                + ", updatedAtMs=" + updatedAtMs + "]";
        }
    }

    public record VoiceConfig(
        boolean enabled,
        String provider,
        String preferredProvider,
        String modelId,
        String voiceId,
        String apiKey,
        long updatedAtMs
    ) {
        public boolean isUsable() {
            return enabled && supported() && isValidApiKey(apiKey);
        }

        public String maskedKey() {
            return maskSecret(apiKey);
        }

        private boolean supported() {
            return provider != null && switch (provider.toLowerCase(Locale.ROOT)) {
                case "cartesia", "openai", "elevenlabs" -> true;
                default -> false;
            };
        }

        public JSONObject toSafeJson() throws JSONException {
            boolean hasKey = apiKey != null && !apiKey.isEmpty();
            String resolvedProvider = provider == null || provider.isEmpty() ? "auto" : provider;
            String resolvedPreferred = preferredProvider == null || preferredProvider.isEmpty()
                ? resolvedProvider
                : preferredProvider;
            return new JSONObject()
                .put("enabled", enabled)
                .put("configured", isUsable())
                .put("provider", resolvedProvider)
                .put("preferredProvider", resolvedPreferred)
                .put("modelId", modelId == null ? "" : modelId)
                .put("voiceId", voiceId == null ? "" : voiceId)
                .put("maskedKey", maskedKey())
                .put("hasApiKey", hasKey)
                .put("updatedAtMs", updatedAtMs);
        }

        @Override public String toString() {
            return "VoiceConfig[enabled=" + enabled
                + ", provider=" + provider
                + ", preferredProvider=" + preferredProvider
                + ", modelId=" + modelId
                + ", voiceId=" + voiceId
                + ", hasApiKey=" + (apiKey != null && !apiKey.isEmpty())
                + ", updatedAtMs=" + updatedAtMs + "]";
        }
    }

    record StoredBundle(LlmConfig llm, VoiceConfig voice) {}

    // spec/app/account/provider.md, "Story: Choose Cloud or my key"
    static StoredBundle confirmedKeys(Context context) throws JSONException {
        synchronized (LOCK) {
            return confirmedSummaryLocked(context);
        }
    }

    static void restoreIfUnselected(Context context, StoredBundle prior, StoredBundle attempted, String priorMode)
        throws IOException, GeneralSecurityException, JSONException {
        synchronized (LOCK) {
            if (confirmedSummaryLocked(context).equals(attempted) && priorMode.equals(AlphaAgentService.resolvedLlmMode(context))) {
                persistBundleLocked(context, prior);
            }
        }
    }

    static StoredBundle replaceConfirmed(Context context, StoredBundle reviewed, boolean voice, JSONObject replacement)
        throws IOException, GeneralSecurityException, JSONException {
        synchronized (LOCK) {
            if (!confirmedSummaryLocked(context).equals(reviewed)) throw new IllegalStateException();
            if (voice) {
                if (replacement == null) clearVoice(context);
                else saveVoice(context, replacement);
            } else {
                if (replacement == null) clearLlm(context);
                else saveLlm(context, replacement);
            }
            return confirmedSummaryLocked(context);
        }
    }

    private AlphaDirectConfigStore() {}

    static void setCipherBackendForTest(CipherBackend backend) {
        synchronized (LOCK) {
            cipherBackend = backend == null ? new KeystoreCipherBackend() : backend;
            clearCacheLocked();
        }
    }

    static void clearAllForTest(Context context) {
        synchronized (LOCK) {
            clearCacheLocked();
            if (context != null) {
                File file = storeFile(context);
                if (file.exists()) {
                    file.delete();
                }
            }
        }
    }

    /** Saves or updates the encrypted Direct-Key LLM configuration and returns redacted metadata. */
    public static JSONObject saveLlm(Context context, JSONObject options) throws IOException, GeneralSecurityException, JSONException {
        if (context == null) throw new IllegalArgumentException("Context is required");
        JSONObject args = options == null ? new JSONObject() : options;
        synchronized (LOCK) {
            StoredBundle current = readForUpdateLocked(context);
            if (args.optBoolean("clearKey", false)) {
                persistBundleLocked(context, new StoredBundle(null, current.voice()));
                return emptyLlmJson();
            }
            LlmConfig previous = current.llm();
            boolean enabled = args.optBoolean("enabled", true);
            String provider = normalizeProvider(
                args.has("provider") ? args.optString("provider", "") : (previous == null ? "" : previous.provider()),
                "custom"
            );
            String rawBaseUrl = args.has("baseUrl")
                ? args.optString("baseUrl", "")
                : (previous == null ? "" : previous.baseUrl());
            String cleanBaseUrl = normalizeHttpsBaseUrl(rawBaseUrl);
            if (previous != null && !previous.provider().equals(provider) && !args.has("baseUrl")) {
                throw new IllegalArgumentException("Enter the HTTPS endpoint for the new provider.");
            }
            String model = normalizeField(
                args.has("model") ? args.optString("model", "") : (previous == null ? "" : previous.model()),
                MAX_FIELD_LENGTH
            );
            String incomingKey = args.has("apiKey") ? trimToEmpty(args.optString("apiKey", "")) : "";
            if (incomingKey.isEmpty() && previous != null && !previous.apiKey().isEmpty()
                && (!previous.provider().equals(provider) || !previous.baseUrl().equals(cleanBaseUrl))) {
                throw new IllegalArgumentException("Enter an API key for the new provider and endpoint.");
            }
            String resolvedKey = !incomingKey.isEmpty()
                ? incomingKey
                : (previous == null ? "" : trimToEmpty(previous.apiKey()));

            if (enabled) {
                if (cleanBaseUrl == null) {
                    throw new IllegalArgumentException("Base URL must be a valid HTTPS URL.");
                }
                if (model.isEmpty()) {
                    throw new IllegalArgumentException("Model ID is required.");
                }
                if (!isValidApiKey(resolvedKey)) {
                    throw new IllegalArgumentException("API key must be 1 to 1024 visible ASCII characters.");
                }
            } else if (!resolvedKey.isEmpty() && !isValidApiKey(resolvedKey)) {
                throw new IllegalArgumentException("API key must be 1 to 1024 visible ASCII characters.");
            }

            // spec/app/account/provider.md, "The agent answers with the owner's key, with Cloud while the plan allows, or not at all"
            if (previous != null && previous.version() >= 1 && previous.updatedAtMs() > 0
                && previous.enabled() == enabled && previous.provider().equals(provider) && previous.model().equals(model)
                && previous.baseUrl().equals(cleanBaseUrl == null ? "" : cleanBaseUrl)
                && previous.apiKey().equals(resolvedKey)) {
                return previous.toSafeJson();
            }
            long nextVersion = Math.max(1L, (previous == null ? 0L : previous.version()) + 1L);
            LlmConfig updated = new LlmConfig(
                enabled,
                provider,
                cleanBaseUrl == null ? "" : cleanBaseUrl,
                model,
                resolvedKey,
                nextVersion,
                System.currentTimeMillis()
            );
            persistBundleLocked(context, new StoredBundle(updated, current.voice()));
            return updated.toSafeJson();
        }
    }

    /** Clears the stored Direct-Key LLM configuration while preserving any voice configuration. */
    public static JSONObject clearLlm(Context context) throws IOException, GeneralSecurityException, JSONException {
        return clearLlm(context, null);
    }

    static JSONObject clearLlm(Context context, JSONObject expected) throws IOException, GeneralSecurityException, JSONException {
        if (context == null) return emptyLlmJson();
        synchronized (LOCK) {
            StoredBundle current = readForUpdateLocked(context);
            LlmConfig live = current.llm();
            if (live == null) return emptyLlmJson();
            if (expected != null && (!Boolean.valueOf(live.enabled()).equals(expected.opt("enabled"))
                || !live.provider().equals(expected.opt("provider"))
                || !live.baseUrl().equals(expected.opt("baseUrl"))
                || !live.model().equals(expected.opt("model"))
                || !live.apiKey().equals(expected.opt("apiKey")))) {
                throw new IllegalArgumentException("The saved provider configuration changed.");
            }
            persistBundleLocked(context, new StoredBundle(null, current.voice()));
            return emptyLlmJson();
        }
    }

    /** Returns the active, validated Direct-Key LLM configuration for launching the local runner, or null. */
    public static LlmConfig loadActiveLlm(Context context) {
        if (context == null) return null;
        synchronized (LOCK) {
            StoredBundle current = loadBundleLocked(context);
            LlmConfig llm = current.llm();
            return llm != null && llm.isUsable() ? llm : null;
        }
    }

    /** Returns redacted Direct-Key LLM configuration metadata safe for IPC responses. */
    public static JSONObject readLlmSummaryJson(Context context) throws JSONException {
        if (context == null) return emptyLlmJson();
        synchronized (LOCK) {
            StoredBundle current = confirmedSummaryLocked(context);
            return current.llm() == null ? emptyLlmJson() : current.llm().toSafeJson();
        }
    }

    /** Saves or updates the encrypted Direct-Key Voice configuration and returns redacted metadata. */
    public static JSONObject saveVoice(Context context, JSONObject options) throws IOException, GeneralSecurityException, JSONException {
        if (context == null) throw new IllegalArgumentException("Context is required");
        JSONObject args = options == null ? new JSONObject() : options;
        synchronized (LOCK) {
            StoredBundle current = readForUpdateLocked(context);
            VoiceConfig previous = current.voice();
            boolean clearKey = args.optBoolean("clearKey", false);
            boolean enabled = args.optBoolean("enabled", !clearKey);
            String preferred = normalizeProvider(
                args.has("preferredProvider")
                    ? args.optString("preferredProvider", "")
                    : (args.has("provider") ? args.optString("provider", "") : (previous == null ? "" : previous.preferredProvider())),
                "auto"
            );
            if (clearKey) {
                persistBundleLocked(context, new StoredBundle(current.llm(), null));
                return emptyVoiceJson(preferred);
            }
            String provider = normalizeProvider(
                args.has("provider")
                    ? args.optString("provider", "")
                    : (previous == null ? preferred : previous.provider()),
                "auto"
            );
            String modelId = normalizeField(
                args.has("modelId") ? args.optString("modelId", "") : (previous == null ? "" : previous.modelId()),
                MAX_FIELD_LENGTH
            );
            String voiceId = normalizeField(
                args.has("voiceId") ? args.optString("voiceId", "") : (previous == null ? "" : previous.voiceId()),
                MAX_FIELD_LENGTH
            );
            String incomingKey = args.has("apiKey") ? trimToEmpty(args.optString("apiKey", "")) : "";
            if (incomingKey.isEmpty() && previous != null && !previous.apiKey().isEmpty()
                && !previous.provider().equals(provider)) {
                throw new IllegalArgumentException("Enter an API key for the new voice provider.");
            }
            String resolvedKey = !incomingKey.isEmpty()
                ? incomingKey
                : (previous == null ? "" : trimToEmpty(previous.apiKey()));

            if (enabled) {
                if ("auto".equals(provider)) {
                    throw new IllegalArgumentException("Voice provider is required.");
                }
                if (!isValidApiKey(resolvedKey)) {
                    throw new IllegalArgumentException("Voice API key must be 1 to 1024 visible ASCII characters.");
                }
            } else if (!resolvedKey.isEmpty() && !isValidApiKey(resolvedKey)) {
                throw new IllegalArgumentException("Voice API key must be 1 to 1024 visible ASCII characters.");
            }

            VoiceConfig updated = new VoiceConfig(
                enabled,
                provider,
                preferred,
                modelId,
                voiceId,
                resolvedKey,
                System.currentTimeMillis()
            );
            if (enabled && !updated.supported()) {
                throw new IllegalArgumentException("Unsupported voice provider.");
            }
            persistBundleLocked(context, new StoredBundle(current.llm(), updated));
            return updated.toSafeJson();
        }
    }

    /** Clears the stored Direct-Key Voice configuration while preserving any LLM configuration. */
    public static JSONObject clearVoice(Context context) throws IOException, GeneralSecurityException, JSONException {
        return clearVoice(context, null);
    }

    static JSONObject clearVoice(Context context, JSONObject expected) throws IOException, GeneralSecurityException, JSONException {
        if (context == null) return emptyVoiceJson("auto");
        synchronized (LOCK) {
            StoredBundle current = readForUpdateLocked(context);
            VoiceConfig live = current.voice();
            if (live == null) return emptyVoiceJson("auto");
            if (expected != null && (!Boolean.valueOf(live.enabled()).equals(expected.opt("enabled"))
                || !live.provider().equals(expected.opt("provider"))
                || !live.preferredProvider().equals(expected.opt("provider"))
                || !live.modelId().equals(expected.opt("modelId"))
                || !live.voiceId().equals(expected.opt("voiceId"))
                || !live.apiKey().equals(expected.opt("apiKey")))) {
                throw new IllegalArgumentException("The saved voice configuration changed.");
            }
            persistBundleLocked(context, new StoredBundle(current.llm(), null));
            return emptyVoiceJson("auto");
        }
    }

    /** Returns the active, validated Direct-Key Voice configuration, or null when unset or disabled. */
    public static VoiceConfig loadActiveVoice(Context context) {
        if (context == null) return null;
        synchronized (LOCK) {
            StoredBundle current = loadBundleLocked(context);
            VoiceConfig voice = current.voice();
            return voice != null && voice.isUsable() ? voice : null;
        }
    }

    /** Returns redacted Direct-Key Voice configuration metadata safe for IPC responses. */
    public static JSONObject readVoiceSummaryJson(Context context) throws JSONException {
        if (context == null) return emptyVoiceJson("auto");
        synchronized (LOCK) {
            StoredBundle current = confirmedSummaryLocked(context);
            return current.voice() == null ? emptyVoiceJson("auto") : current.voice().toSafeJson();
        }
    }

    /** Validates and normalizes an HTTPS provider base URL with no trailing slash, query, or fragment. */
    public static String normalizeHttpsBaseUrl(String raw) {
        if (raw == null) return null;
        String cleaned = raw.trim();
        while (cleaned.endsWith("/")) {
            cleaned = cleaned.substring(0, cleaned.length() - 1);
        }
        if (cleaned.isEmpty() || cleaned.length() > MAX_URL_LENGTH) return null;
        for (int i = 0; i < cleaned.length(); i++) {
            char ch = cleaned.charAt(i);
            if (ch <= 0x20 || ch >= 0x7F) return null;
        }
        try {
            URI uri = URI.create(cleaned);
            if (!"https".equalsIgnoreCase(uri.getScheme())) return null;
            if (uri.getHost() == null || uri.getHost().isBlank()) return null;
            if (uri.getUserInfo() != null && !uri.getUserInfo().isEmpty()) return null;
            if (uri.getRawQuery() != null || uri.getRawFragment() != null) return null;
            return cleaned;
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    /** True when the key is 1 to 1024 visible ASCII characters matching agent LaunchFrame requirements. */
    public static boolean isValidApiKey(String raw) {
        if (raw == null || raw.isEmpty() || raw.length() > MAX_API_KEY_LENGTH) return false;
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            if (ch < 0x21 || ch > 0x7E) return false;
        }
        return true;
    }

    static String maskSecret(String secret) {
        if (secret == null || secret.isEmpty()) return "";
        if (secret.length() <= 8) return "****";
        return secret.substring(0, 4) + "..." + secret.substring(secret.length() - 4);
    }

    private static JSONObject emptyLlmJson() throws JSONException {
        return new JSONObject()
            .put("enabled", false)
            .put("configured", false)
            .put("provider", "custom")
            .put("baseUrl", "")
            .put("model", "")
            .put("maskedKey", "")
            .put("hasApiKey", false)
            .put("version", 0L)
            .put("updatedAtMs", 0L);
    }

    private static JSONObject emptyVoiceJson(String preferredProvider) throws JSONException {
        String preferred = preferredProvider == null || preferredProvider.isEmpty() ? "auto" : preferredProvider;
        return new JSONObject()
            .put("enabled", false)
            .put("configured", false)
            .put("provider", "auto")
            .put("preferredProvider", preferred)
            .put("modelId", "")
            .put("voiceId", "")
            .put("maskedKey", "")
            .put("hasApiKey", false)
            .put("updatedAtMs", 0L);
    }

    static boolean matchesCachedLlm(LlmConfig launched) {
        StoredBundle stored = cachedBundle;
        return launched != null && stored != null && launched.equals(stored.llm());
    }

    /** Check the ciphertext again on the launch or turn worker, outside the channel policy lock. */
    static boolean verifyLlm(Context context, LlmConfig launched) {
        return checkLlm(context, launched) == LlmCheck.MATCH;
    }

    enum LlmCheck { MATCH, CHANGED, UNREADABLE }

    static LlmCheck checkLlm(Context context, LlmConfig launched) {
        if (launched == null) return LlmCheck.CHANGED;
        synchronized (LOCK) {
            try {
                return launched.equals(readForUpdateLocked(context).llm()) ? LlmCheck.MATCH : LlmCheck.CHANGED;
            } catch (IOException | GeneralSecurityException | JSONException | RuntimeException unreadable) {
                return LlmCheck.UNREADABLE;
            }
        }
    }

    // spec/app/account/provider.md, "Erasing Alpha leaves no key and no provider, and refuses every answer still in flight"
    static boolean resetPending(Context context) {
        boolean pending;
        try {
            pending = AlphaResetPlugin.RESET.pending(context);
        } catch (RuntimeException unavailable) {
            pending = true;
        }
        if (pending) synchronized (LOCK) {
            clearCacheLocked();
        }
        return pending;
    }

    private static void requireAvailable(Context context) throws IOException {
        if (resetPending(context)) throw new IOException("Provider keys unavailable during reset.");
    }

    private static StoredBundle loadBundleLocked(Context context) {
        if (resetPending(context)) return new StoredBundle(null, null);
        File file = storeFile(context);
        if (!file.isFile()) {
            clearCacheLocked();
            return new StoredBundle(null, null);
        }
        String path = file.getAbsolutePath();
        long lastMod = file.lastModified();
        if (cachedBundle != null && path.equals(cachedPath) && lastMod == cachedLastModified) {
            return cachedBundle;
        }
        try {
            return readForUpdateLocked(context);
        } catch (IOException | GeneralSecurityException | JSONException | RuntimeException unreadable) {
            clearCacheLocked();
            return new StoredBundle(null, null);
        }
    }

    // spec/app/account/provider.md, "Story: See where my requests go"
    private static StoredBundle confirmedSummaryLocked(Context context) throws JSONException {
        try {
            return readForUpdateLocked(context);
        } catch (IOException | GeneralSecurityException | JSONException | RuntimeException unreadable) {
            throw new JSONException("Could not confirm saved provider keys.");
        }
    }

    /** A failed read may hide a configured provider. Never replace it with an empty bundle. */
    private static StoredBundle readForUpdateLocked(Context context)
        throws IOException, GeneralSecurityException, JSONException {
        byte[] plaintext = null;
        try {
            requireAvailable(context);
            File file = storeFile(context);
            if (Files.notExists(file.toPath())) {
                clearCacheLocked();
                return new StoredBundle(null, null);
            }
            plaintext = cipherBackend.decrypt(Files.readAllBytes(file.toPath()));
            requireAvailable(context);
            JSONObject root = new JSONObject(new String(plaintext, StandardCharsets.UTF_8));
            if (!root.has("llm") && !root.has("voice")) throw new JSONException("Invalid saved provider settings.");
            StoredBundle bundle = new StoredBundle(
                parseLlm(root.has("llm") ? root.getJSONObject("llm") : null),
                parseVoice(root.has("voice") ? root.getJSONObject("voice") : null)
            );
            cachedPath = file.getAbsolutePath();
            cachedLastModified = file.lastModified();
            cachedBundle = bundle;
            return bundle;
        } catch (IOException | GeneralSecurityException | JSONException | RuntimeException unreadable) {
            clearCacheLocked();
            throw unreadable;
        } finally {
            if (plaintext != null) Arrays.fill(plaintext, (byte) 0);
        }
    }

    private static void persistBundleLocked(Context context, StoredBundle bundle)
        throws IOException, GeneralSecurityException, JSONException {
        File file = storeFile(context);
        if (bundle.llm() == null && bundle.voice() == null) {
            requireAvailable(context);
            Files.deleteIfExists(file.toPath());
            clearCacheLocked();
            return;
        }
        JSONObject root = new JSONObject();
        if (bundle.llm() != null) {
            LlmConfig llm = bundle.llm();
            root.put("llm", new JSONObject()
                .put("enabled", llm.enabled())
                .put("provider", llm.provider())
                .put("baseUrl", llm.baseUrl())
                .put("model", llm.model())
                .put("apiKey", llm.apiKey())
                .put("version", llm.version())
                .put("updatedAtMs", llm.updatedAtMs()));
        }
        if (bundle.voice() != null) {
            VoiceConfig voice = bundle.voice();
            root.put("voice", new JSONObject()
                .put("enabled", voice.enabled())
                .put("provider", voice.provider())
                .put("preferredProvider", voice.preferredProvider())
                .put("modelId", voice.modelId())
                .put("voiceId", voice.voiceId())
                .put("apiKey", voice.apiKey())
                .put("updatedAtMs", voice.updatedAtMs()));
        }
        byte[] plaintext = root.toString().getBytes(StandardCharsets.UTF_8);
        byte[] encrypted;
        try {
            encrypted = cipherBackend.encrypt(plaintext);
        } finally {
            Arrays.fill(plaintext, (byte) 0);
        }
        requireAvailable(context);
        writePrivateBytes(file.toPath(), encrypted);
        requireAvailable(context);
        cachedPath = file.getAbsolutePath();
        cachedLastModified = file.lastModified();
        cachedBundle = bundle;
    }

    private static LlmConfig parseLlm(JSONObject obj) {
        if (obj == null) return null;
        return new LlmConfig(
            obj.optBoolean("enabled", false),
            normalizeProvider(obj.optString("provider", ""), "custom"),
            trimToEmpty(obj.optString("baseUrl", "")),
            normalizeField(obj.optString("model", ""), MAX_FIELD_LENGTH),
            trimToEmpty(obj.optString("apiKey", "")),
            Math.max(0L, obj.optLong("version", 0L)),
            Math.max(0L, obj.optLong("updatedAtMs", 0L))
        );
    }

    private static VoiceConfig parseVoice(JSONObject obj) {
        if (obj == null) return null;
        String provider = normalizeProvider(obj.optString("provider", ""), "auto");
        return new VoiceConfig(
            obj.optBoolean("enabled", false),
            provider,
            normalizeProvider(obj.optString("preferredProvider", ""), provider),
            normalizeField(obj.optString("modelId", ""), MAX_FIELD_LENGTH),
            normalizeField(obj.optString("voiceId", ""), MAX_FIELD_LENGTH),
            trimToEmpty(obj.optString("apiKey", "")),
            Math.max(0L, obj.optLong("updatedAtMs", 0L))
        );
    }

    private static void clearCacheLocked() {
        cachedPath = null;
        cachedLastModified = Long.MIN_VALUE;
        cachedBundle = null;
    }

    private static File storeFile(Context context) {
        Context appContext = context.getApplicationContext();
        File base = appContext.getNoBackupFilesDir();
        if (base == null) {
            base = appContext.getFilesDir();
        }
        return new File(new File(base, DIR_NAME), FILE_NAME);
    }

    private static void writePrivateBytes(Path target, byte[] bytes) throws IOException {
        Path dir = target.getParent();
        if (dir != null) {
            Files.createDirectories(dir);
            try {
                Files.setPosixFilePermissions(dir, DIR_PRIVATE);
            } catch (IOException | UnsupportedOperationException ignored) {
            }
            try {
                Os.chmod(dir.toString(), 0700);
            } catch (ErrnoException | RuntimeException | LinkageError ignored) {
            }
        }
        Path temp = Files.createTempFile(dir, ".direct-config-", ".tmp", PosixFilePermissions.asFileAttribute(FILE_PRIVATE));
        try {
            Files.write(temp, bytes, StandardOpenOption.WRITE, StandardOpenOption.SYNC);
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            try {
                Os.chmod(target.toString(), 0600);
            } catch (ErrnoException | RuntimeException | LinkageError ignored) {
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static String normalizeProvider(String raw, String fallback) {
        String trimmed = trimToEmpty(raw).toLowerCase(Locale.ROOT);
        if (trimmed.isEmpty() || trimmed.length() > 64) return fallback;
        for (int i = 0; i < trimmed.length(); i++) {
            char ch = trimmed.charAt(i);
            boolean ok = (ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9') || ch == '-' || ch == '_';
            if (!ok) return fallback;
        }
        return trimmed;
    }

    private static String normalizeField(String raw, int maxLen) {
        String trimmed = trimToEmpty(raw);
        if (trimmed.length() > maxLen) {
            trimmed = trimmed.substring(0, maxLen);
        }
        StringBuilder clean = new StringBuilder(trimmed.length());
        for (int i = 0; i < trimmed.length(); i++) {
            char ch = trimmed.charAt(i);
            if (ch >= 0x20 && ch != 0x7F) {
                clean.append(ch);
            }
        }
        return clean.toString().trim();
    }

    private static String trimToEmpty(String raw) {
        return raw == null ? "" : raw.trim();
    }

    static byte[] encryptWithKey(SecretKey key, byte[] plaintext) throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance(CIPHER_TRANSFORMATION);
        cipher.init(Cipher.ENCRYPT_MODE, key);
        cipher.updateAAD(FORMAT_AAD);
        byte[] iv = cipher.getIV();
        if (iv == null || iv.length != GCM_IV_LENGTH) {
            throw new GeneralSecurityException("Unexpected GCM IV length");
        }
        byte[] body = cipher.doFinal(plaintext);
        ByteArrayOutputStream out = new ByteArrayOutputStream(1 + iv.length + body.length);
        out.write(FORMAT_VERSION);
        out.write(iv, 0, iv.length);
        out.write(body, 0, body.length);
        return out.toByteArray();
    }

    static byte[] decryptWithKey(SecretKey key, byte[] encoded) throws GeneralSecurityException {
        if (encoded == null || encoded.length < 1 + GCM_IV_LENGTH + 16 || encoded[0] != FORMAT_VERSION) {
            throw new GeneralSecurityException("Invalid encrypted direct config payload");
        }
        byte[] iv = Arrays.copyOfRange(encoded, 1, 1 + GCM_IV_LENGTH);
        byte[] body = Arrays.copyOfRange(encoded, 1 + GCM_IV_LENGTH, encoded.length);
        Cipher cipher = Cipher.getInstance(CIPHER_TRANSFORMATION);
        cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_BITS, iv));
        cipher.updateAAD(FORMAT_AAD);
        return cipher.doFinal(body);
    }

    @FunctionalInterface
    interface KeySupplier {
        SecretKey get() throws GeneralSecurityException, IOException;
    }

    static byte[] encryptWithKeyRecovery(
        KeySupplier loadExistingKey,
        KeySupplier regenerateFreshKey,
        byte[] plaintext
    ) throws GeneralSecurityException, IOException {
        try {
            return encryptWithKey(loadExistingKey.get(), plaintext);
        } catch (GeneralSecurityException invalidatedOrCorrupt) {
            return encryptWithKey(regenerateFreshKey.get(), plaintext);
        }
    }

    private static final class KeystoreCipherBackend implements CipherBackend {
        @Override public byte[] encrypt(byte[] plaintext) throws GeneralSecurityException, IOException {
            return encryptWithKeyRecovery(this::getOrCreateKey, this::regenerateKey, plaintext);
        }

        @Override public byte[] decrypt(byte[] ciphertext) throws GeneralSecurityException, IOException {
            return decryptWithKey(getOrCreateKey(), ciphertext);
        }

        private SecretKey getOrCreateKey() throws GeneralSecurityException, IOException {
            KeyStore store = KeyStore.getInstance(ANDROID_KEYSTORE);
            store.load(null);
            if (store.containsAlias(KEY_ALIAS)) {
                try {
                    KeyStore.Entry entry = store.getEntry(KEY_ALIAS, null);
                    if (entry instanceof KeyStore.SecretKeyEntry secretEntry && secretEntry.getSecretKey() != null) {
                        return secretEntry.getSecretKey();
                    }
                } catch (GeneralSecurityException | RuntimeException corrupted) {
                    deleteAliasQuietly(store);
                }
            }
            return generateFreshKey();
        }

        private SecretKey regenerateKey() throws GeneralSecurityException, IOException {
            KeyStore store = KeyStore.getInstance(ANDROID_KEYSTORE);
            store.load(null);
            deleteAliasQuietly(store);
            return generateFreshKey();
        }

        private void deleteAliasQuietly(KeyStore store) {
            try {
                if (store.containsAlias(KEY_ALIAS)) {
                    store.deleteEntry(KEY_ALIAS);
                }
            } catch (GeneralSecurityException | RuntimeException ignored) {
            }
        }

        private SecretKey generateFreshKey() throws GeneralSecurityException {
            KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE);
            KeyGenParameterSpec spec = new KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build();
            generator.init(spec);
            return generator.generateKey();
        }
    }
}
