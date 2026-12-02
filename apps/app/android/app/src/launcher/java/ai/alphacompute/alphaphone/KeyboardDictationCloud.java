package ai.alphacompute.alphaphone;

import ai.eliza.plugins.signin.CredentialReader;
import ai.eliza.voice.RecordingPcm;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import org.json.JSONObject;

/**
 * Transcribes one keyboard dictation recording under Alpha's signed-in Cloud custody without
 * fallback or changing charge ownership. Any cancellation, visible password surface, account
 * switch, sign-out or key expiry ends the request immediately.
 */
final class KeyboardDictationCloud {
    static final String ENVIRONMENT = "production";
    static final String STT_PATH = "/api/v1/voice/stt";
    private static final int MAX_RESPONSE_BYTES = 256 * 1024;
    private static final int MAX_TRANSCRIPT_CHARS = 16_000;
    private static final int CONNECT_TIMEOUT_MS = 20_000;
    private static final int READ_TIMEOUT_MS = 60_000;

    @FunctionalInterface
    interface WavDecoder {
        byte[] decode(File file, BooleanSupplier cancelled) throws Exception;
    }

    @FunctionalInterface
    interface Connections {
        HttpURLConnection open(URL url) throws Exception;
    }

    private final AlphaCloudSpeechAuthority authority;
    private final WavDecoder decoder;
    private final Connections connections;
    private final LongSupplier clock;
    private final String origin;
    private final long admittedEpoch;
    private final String credentialId;
    private volatile boolean cancelled;
    private volatile HttpURLConnection connection;

    KeyboardDictationCloud(AlphaCloudSpeechAuthority authority, CredentialReader reader) throws Exception {
        this(authority, reader, RecordingPcm::decode, url -> (HttpURLConnection) url.openConnection(), System::currentTimeMillis);
    }

    KeyboardDictationCloud(
            AlphaCloudSpeechAuthority authority,
            CredentialReader reader,
            WavDecoder decoder,
            Connections connections,
            LongSupplier clock
    ) throws Exception {
        this.authority = authority;
        this.decoder = decoder;
        this.connections = connections;
        this.clock = clock;
        this.origin = KeyboardDictationPolicy.requireOrigin(authority.origin(ENVIRONMENT));
        this.admittedEpoch = authority.epoch();
        CredentialReader.Credential initial = reader == null ? null : reader.current();
        if (initial == null
                || initial.account() == null
                || !initial.account().complete()
                || initial.credentialId() == null
                || initial.credentialId().isEmpty()) {
            throw new IOException("Sign in to Alpha to use voice typing");
        }
        this.credentialId = initial.credentialId();
        check();
    }

    long admittedEpoch() {
        return admittedEpoch;
    }

    CredentialReader.Credential check() throws IOException {
        if (cancelled) throw new IOException("Dictation cancelled");
        final CredentialReader.Credential key;
        try {
            key = authority.read(ENVIRONMENT, credentialId, admittedEpoch);
        } catch (RuntimeException refused) {
            throw new IOException("Cloud voice authority changed", refused);
        }
        if (key.keyExpiresAt() > 0 && key.keyExpiresAt() <= clock.getAsLong()) {
            throw new IOException("Sign in again");
        }
        if (!KeyboardDictationPolicy.validToken(key.value())) {
            throw new IOException("Sign in again");
        }
        return key;
    }

    void cancel() {
        cancelled = true;
        HttpURLConnection active = connection;
        if (active != null) active.disconnect();
    }

    String transcribe(File file) throws Exception {
        check();
        byte[] wav = decoder.decode(file, () -> cancelled);
        if (wav == null || wav.length < 44) {
            if (wav != null) Arrays.fill(wav, (byte) 0);
            throw new IOException("Nothing was recorded");
        }
        try {
            CredentialReader.Credential saved = check();
            HttpURLConnection request = AlphaUtil.noCache(
                    connections.open(new URL(origin + STT_PATH)),
                    CONNECT_TIMEOUT_MS,
                    READ_TIMEOUT_MS
            );
            connection = request;
            String boundary = "AlphaDictation" + UUID.randomUUID().toString().replace("-", "");
            byte[] prefix = ("--" + boundary
                    + "\r\nContent-Disposition: form-data; name=\"provider\"\r\n\r\ncartesia\r\n--"
                    + boundary
                    + "\r\nContent-Disposition: form-data; name=\"audio\"; filename=\"recording.wav\"\r\n"
                    + "Content-Type: audio/wav\r\n\r\n").getBytes(StandardCharsets.US_ASCII);
            byte[] suffix = ("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.US_ASCII);
            request.setRequestMethod("POST");
            request.setDoOutput(true);
            request.setRequestProperty("Authorization", "Bearer " + saved.value());
            request.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);
            request.setFixedLengthStreamingMode(prefix.length + wav.length + suffix.length);
            check();
            try (OutputStream output = request.getOutputStream()) {
                output.write(prefix);
                output.write(wav);
                output.write(suffix);
            }
            int status = request.getResponseCode();
            if (status == HttpURLConnection.HTTP_UNAUTHORIZED) {
                authority.refused(ENVIRONMENT, credentialId, "keyboard-dictation-401");
                throw new IOException("Sign in again");
            }
            if (status < 200 || status >= 300) {
                throw new IOException("Cloud dictation unavailable");
            }
            String providerHeader = request.getHeaderField("X-Eliza-STT-Provider");
            if (providerHeader != null && !providerHeader.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")) {
                throw new IOException("Invalid dictation provider");
            }
            byte[] responseBytes;
            try (InputStream input = request.getInputStream()) {
                responseBytes = AlphaUtil.readBounded(input, MAX_RESPONSE_BYTES, "Dictation response too large");
            }
            if (cancelled) throw new IOException("Dictation cancelled");
            JSONObject body = new JSONObject(new String(responseBytes, StandardCharsets.UTF_8));
            Object text = body.opt("transcript");
            if (!(text instanceof String) || ((String) text).length() > MAX_TRANSCRIPT_CHARS) {
                throw new IOException("Invalid transcript");
            }
            check();
            return SpokenDomainNormalizer.normalize((String) text);
        } finally {
            Arrays.fill(wav, (byte) 0);
            HttpURLConnection active = connection;
            connection = null;
            if (active != null) active.disconnect();
        }
    }
}
