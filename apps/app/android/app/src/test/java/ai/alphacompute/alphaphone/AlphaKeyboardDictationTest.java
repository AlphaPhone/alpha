package ai.alphacompute.alphaphone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import ai.eliza.plugins.signin.CredentialPolicy.Account;
import ai.eliza.plugins.signin.CredentialPolicy.Notice;
import ai.eliza.plugins.signin.CredentialReader;
import android.graphics.Rect;
import android.text.InputType;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.TextView;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/**
 * JVM tests for {@link KeyboardDictationPolicy}, {@link KeyboardDictationCloud}, and
 * {@link AlphaKeyboardDictationService}: single-field/single-capture tickets, sensitive field
 * denial, Cloud custody/epoch/401/password-surface enforcement, and launcher manifest wiring.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class AlphaKeyboardDictationTest {
    private static final String ORIGIN = "https://api.alphaphone.dev";
    private static final Account OWNER = new Account("user-1", "org-1");

    @Test
    public void policyEnforcesSingleCaptureReplacementCancellationAndSensitiveFields() {
        KeyboardDictationPolicy policy = new KeyboardDictationPolicy();
        policy.open();
        long first = policy.start();
        assertTrue(policy.stop(first));
        assertFalse(policy.finish(first, false, true));
        assertFalse(policy.finish(first, true, false));
        assertTrue(policy.finish(first, true, true));
        assertFalse(policy.finish(first, true, true));

        policy.open();
        long cancelled = policy.start();
        assertTrue(policy.bindRecording(cancelled, "old"));
        assertTrue(policy.ownsRecording("old"));
        assertTrue(policy.stop(cancelled));
        policy.close();
        assertFalse(policy.finish(cancelled, true, true));

        policy.open();
        long oldTicket = policy.start();
        assertTrue(policy.bindRecording(oldTicket, "new"));
        assertFalse(policy.ownsRecording("old"));
        assertTrue(policy.ownsRecording("new"));
        assertTrue(policy.stop(oldTicket));
        policy.open();
        long nextTicket = policy.start();
        assertFalse(policy.stop(oldTicket));
        assertTrue(policy.stop(nextTicket));
        assertFalse(policy.finish(oldTicket, true, true));
        assertTrue(policy.finish(nextTicket, true, true));

        for (int deniedInput : new int[] {
            0,
            InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD,
        }) {
            assertFalse(KeyboardDictationPolicy.permitted(deniedInput, 0));
        }
        assertFalse(KeyboardDictationPolicy.permitted(InputType.TYPE_CLASS_TEXT, EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING));
        assertTrue(KeyboardDictationPolicy.permitted(InputType.TYPE_CLASS_TEXT, 0));
        assertTrue(KeyboardDictationPolicy.permitted(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE, 0));
    }

    @Test
    public void policyValidatesOriginsAndTokens() {
        assertEquals("https://api.alphaphone.dev", KeyboardDictationPolicy.requireOrigin("https://api.alphaphone.dev/"));
        assertThrows(IllegalArgumentException.class, () -> KeyboardDictationPolicy.requireOrigin("http://api.alphaphone.dev"));
        assertThrows(IllegalArgumentException.class, () -> KeyboardDictationPolicy.requireOrigin("https://api.alphaphone.dev/path"));
        assertThrows(IllegalArgumentException.class, () -> KeyboardDictationPolicy.requireOrigin("https://user@api.alphaphone.dev"));
        assertTrue(KeyboardDictationPolicy.validToken("valid-token-123"));
        assertFalse(KeyboardDictationPolicy.validToken(""));
        assertFalse(KeyboardDictationPolicy.validToken("bad\r\ntoken"));
    }

    @Test
    public void cloudTranscribesMultipartWavAndZeroesDecodedBytes() throws Exception {
        FakeCustody custody = new FakeCustody();
        custody.signIn(1, "cred-1", "secret-token", 200_000L);
        AtomicBoolean secretSurface = new AtomicBoolean(false);
        AtomicLong clock = new AtomicLong(100_000L);
        AlphaCloudSpeechAuthority authority = new AlphaCloudSpeechAuthority(
                Map.of(KeyboardDictationCloud.ENVIRONMENT, ORIGIN),
                ignored -> custody,
                secretSurface::get
        );

        byte[] wav = fakeWav();
        FakeHttpConnection connection = new FakeHttpConnection(
                new URL(ORIGIN + KeyboardDictationCloud.STT_PATH),
                200,
                "{\"transcript\":\"hello world\"}",
                Map.of("X-Eliza-STT-Provider", "cartesia")
        );
        KeyboardDictationCloud client = new KeyboardDictationCloud(
                authority,
                custody,
                (file, cancelled) -> wav,
                url -> {
                    assertEquals(ORIGIN + KeyboardDictationCloud.STT_PATH, url.toString());
                    return connection;
                },
                clock::get
        );

        String transcript = client.transcribe(new File("draft.m4a"));
        assertEquals("hello world", transcript);
        assertEquals("POST", connection.getRequestMethod());
        assertEquals("Bearer secret-token", connection.requestHeaders.get("Authorization"));
        assertTrue(connection.requestHeaders.get("Content-Type").startsWith("multipart/form-data; boundary=AlphaDictation"));
        String body = connection.sentBody.toString(StandardCharsets.UTF_8);
        assertTrue(body.contains("name=\"provider\"\r\n\r\ncartesia"));
        assertTrue(body.contains("name=\"audio\"; filename=\"recording.wav\""));
        assertTrue(connection.disconnected);
        for (byte b : wav) assertEquals(0, b);
        authority.close();
    }

    @Test
    public void cloudNormalizesSplitSpokenDomainsAndPreservesProse() throws Exception {
        FakeCustody custody = new FakeCustody();
        custody.signIn(1, "cred-1", "secret-token", 200_000L);
        AtomicBoolean secretSurface = new AtomicBoolean(false);
        AtomicLong clock = new AtomicLong(100_000L);
        AlphaCloudSpeechAuthority authority = new AlphaCloudSpeechAuthority(
                Map.of(KeyboardDictationCloud.ENVIRONMENT, ORIGIN),
                ignored -> custody,
                secretSurface::get
        );

        FakeHttpConnection domainConn = new FakeHttpConnection(
                new URL(ORIGIN + KeyboardDictationCloud.STT_PATH),
                200,
                "{\"transcript\":\"Can you open alphacompute. AI in the browser, please?\"}",
                Map.of("X-Eliza-STT-Provider", "cartesia")
        );
        KeyboardDictationCloud domainClient = new KeyboardDictationCloud(
                authority, custody, (file, cancelled) -> fakeWav(), url -> domainConn, clock::get
        );
        assertEquals(
                "Can you open alphacompute.ai in the browser, please?",
                domainClient.transcribe(new File("domain.m4a"))
        );

        FakeHttpConnection proseConn = new FakeHttpConnection(
                new URL(ORIGIN + KeyboardDictationCloud.STT_PATH),
                200,
                "{\"transcript\":\"I went home. A dog barked.\"}",
                Map.of("X-Eliza-STT-Provider", "cartesia")
        );
        KeyboardDictationCloud proseClient = new KeyboardDictationCloud(
                authority, custody, (file, cancelled) -> fakeWav(), url -> proseConn, clock::get
        );
        assertEquals("I went home. A dog barked.", proseClient.transcribe(new File("prose.m4a")));
        authority.close();
    }

    @Test
    public void cloudRefusesSignedOutExpiredAccountSwitchSecretSurfaceAndReports401() throws Exception {
        FakeCustody custody = new FakeCustody();
        AtomicBoolean secretSurface = new AtomicBoolean(false);
        AtomicLong clock = new AtomicLong(100_000L);
        AlphaCloudSpeechAuthority authority = new AlphaCloudSpeechAuthority(
                Map.of(KeyboardDictationCloud.ENVIRONMENT, ORIGIN),
                ignored -> custody,
                secretSurface::get
        );

        // Signed out is refused up front.
        assertThrows(IOException.class, () -> new KeyboardDictationCloud(
                authority, custody, (f, c) -> fakeWav(), url -> null, clock::get));

        // Expired credential is refused.
        custody.signIn(1, "cred-1", "secret-1", 50_000L);
        assertThrows(IOException.class, () -> new KeyboardDictationCloud(
                authority, custody, (f, c) -> fakeWav(), url -> null, clock::get));

        // Valid credential, then password surface opens mid-session.
        custody.signIn(2, "cred-2", "secret-2", 200_000L);
        KeyboardDictationCloud active = new KeyboardDictationCloud(
                authority, custody, (f, c) -> fakeWav(), url -> null, clock::get);
        secretSurface.set(true);
        assertThrows(IOException.class, active::check);
        secretSurface.set(false);

        // Epoch movement (account switch / sign-out) invalidates admitted dictation.
        custody.signIn(3, "cred-3", "secret-3", 200_000L);
        assertThrows(IOException.class, active::check);

        // HTTP 401 reports back to DeviceCustody once.
        FakeHttpConnection unauthorized = new FakeHttpConnection(
                new URL(ORIGIN + KeyboardDictationCloud.STT_PATH),
                401,
                "{\"error\":\"unauthorized\"}",
                Map.of()
        );
        KeyboardDictationCloud retrying = new KeyboardDictationCloud(
                authority, custody, (f, c) -> fakeWav(), url -> unauthorized, clock::get);
        assertThrows(IOException.class, () -> retrying.transcribe(new File("draft.m4a")));
        assertEquals(List.of("3:keyboard-dictation-401"), custody.reports);
        authority.close();
    }

    @Test
    public void serviceInputViewDisablesStartOnPasswordFieldsAndManifestRegistersAuxiliaryVoiceIme() throws Exception {
        String androidNs = "http://schemas.android.com/apk/res/android";
        Document launcherManifest = AlphaQuickSettingsTileTest.parseXml(
                AlphaQuickSettingsTileTest.resolveAppFile("manifests/launcher/AndroidManifest.xml"));
        Element imeService = AlphaQuickSettingsTileTest.findService(launcherManifest, ".AlphaKeyboardDictationService");
        assertNotNull(imeService);
        assertEquals("true", imeService.getAttributeNS(androidNs, "exported"));
        assertEquals("", imeService.getAttributeNS(androidNs, "enabled"));
        assertEquals("android.permission.BIND_INPUT_METHOD", imeService.getAttributeNS(androidNs, "permission"));
        assertEquals("@string/alpha_keyboard_dictation_name", imeService.getAttributeNS(androidNs, "label"));

        NodeList actions = imeService.getElementsByTagName("action");
        assertEquals(1, actions.getLength());
        assertEquals("android.view.InputMethod", ((Element) actions.item(0)).getAttributeNS(androidNs, "name"));

        NodeList metaData = imeService.getElementsByTagName("meta-data");
        assertEquals(1, metaData.getLength());
        Element imMeta = (Element) metaData.item(0);
        assertEquals("android.view.im", imMeta.getAttributeNS(androidNs, "name"));
        assertEquals("@xml/alpha_keyboard_dictation", imMeta.getAttributeNS(androidNs, "resource"));

        Document mainManifest = AlphaQuickSettingsTileTest.parseXml(
                AlphaQuickSettingsTileTest.resolveAppFile("manifests/main/AndroidManifest.xml"));
        assertNull(AlphaQuickSettingsTileTest.findService(mainManifest, ".AlphaKeyboardDictationService"));

        Document coreManifest = AlphaQuickSettingsTileTest.parseXml(
                AlphaQuickSettingsTileTest.resolveAppFile("manifests/core/AndroidManifest.xml"));
        Element coreImeService = AlphaQuickSettingsTileTest.findService(coreManifest, ".AlphaKeyboardDictationService");
        assertNotNull(coreImeService);
        assertEquals("true", coreImeService.getAttributeNS(androidNs, "exported"));
        assertEquals("", coreImeService.getAttributeNS(androidNs, "enabled"));
        assertEquals("android.permission.BIND_INPUT_METHOD", coreImeService.getAttributeNS(androidNs, "permission"));
        assertEquals("@string/alpha_keyboard_dictation_name", coreImeService.getAttributeNS(androidNs, "label"));

        Document stringsDoc = AlphaQuickSettingsTileTest.parseXml(
                AlphaQuickSettingsTileTest.resolveAppFile("src/launcher/res/values/alpha_keyboard_dictation.xml"));
        Element label = (Element) stringsDoc.getElementsByTagName("string").item(0);
        assertEquals("alpha_keyboard_dictation_name", label.getAttribute("name"));
        assertEquals("Alpha voice typing", label.getTextContent());

        Document imeXml = AlphaQuickSettingsTileTest.parseXml(
                AlphaQuickSettingsTileTest.resolveAppFile("src/launcher/res/xml/alpha_keyboard_dictation.xml"));
        Element root = imeXml.getDocumentElement();
        assertEquals("input-method", root.getTagName());
        assertEquals("true", root.getAttributeNS(androidNs, "supportsSwitchingToNextInputMethod"));
        Element subtype = (Element) root.getElementsByTagName("subtype").item(0);
        assertNotNull(subtype);
        assertEquals("@string/alpha_keyboard_dictation_name", subtype.getAttributeNS(androidNs, "label"));
        assertEquals("voice", subtype.getAttributeNS(androidNs, "imeSubtypeMode"));
        assertEquals("true", subtype.getAttributeNS(androidNs, "isAuxiliary"));
        assertEquals("true", subtype.getAttributeNS(androidNs, "overridesImplicitlyEnabledSubtype"));

        var controller = Robolectric.buildService(AlphaKeyboardDictationService.class).create();
        AlphaKeyboardDictationService service = controller.get();
        assertTrue(service.onEvaluateInputViewShown());

        EditorInfo passwordField = new EditorInfo();
        passwordField.inputType = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD;
        service.onStartInput(passwordField, false);
        View panel = service.onCreateInputView();
        assertNotNull(panel);

        service.onStartInputView(passwordField, false);
        TextView statusView = panel.findViewById(android.R.id.message);
        Button startButton = panel.findViewById(android.R.id.button1);
        Button cancelButton = panel.findViewById(android.R.id.button2);
        assertEquals("Voice typing is unavailable in this field.", statusView.getText().toString());
        assertEquals("Start", startButton.getText().toString());
        assertFalse(startButton.isEnabled());
        assertEquals("Cancel", cancelButton.getText().toString());

        service.onUpdateSelection(0, 0, 1, 1, -1, -1);
        service.onFinishInputView(true);
        service.onFinishInput();
        controller.destroy();
    }

    // spec/app/voice/index.md, "Story: Dictate into a field"
    @Test
    public void reopeningTheSameInputViewPermitsAFreshCaptureButNeverResumesAnOldOne() {
        var controller = Robolectric.buildService(AlphaKeyboardDictationService.class).create();
        try {
            var service = controller.get();
            EditorInfo field = new EditorInfo();
            field.inputType = InputType.TYPE_CLASS_TEXT;
            service.onStartInput(field, false);
            service.onCreateInputView();
            service.onStartInputView(field, false);
            KeyboardDictationPolicy policy = ReflectionHelpers.getField(service, "policy");
            long old = policy.start();
            service.onStartInputView(field, true);
            View replacement = service.onCreateInputView();
            Button stop = replacement.findViewById(android.R.id.button1);
            assertEquals("Stop", stop.getText().toString());
            assertTrue(stop.isEnabled());
            assertTrue(policy.stop(old));
            service.onFinishInputView(false);
            assertEquals(KeyboardDictationPolicy.State.CLOSED, policy.state());
            assertFalse(stop.isEnabled());

            service.onStartInputView(field, false);
            assertEquals("Start", stop.getText().toString());
            assertEquals(KeyboardDictationPolicy.State.READY, policy.state());
            long fresh = policy.start();
            assertTrue(policy.stop(fresh));
            assertFalse(policy.finish(old, true, true));
            assertTrue(policy.is(fresh, KeyboardDictationPolicy.State.TRANSCRIBING));
            service.onStartInputView(new EditorInfo(), false);
            assertEquals(KeyboardDictationPolicy.State.CLOSED, policy.state());
            assertFalse(policy.finish(fresh, true, true));
            assertFalse(stop.isEnabled());
        } finally {
            controller.destroy();
        }
    }

    // spec/app/voice/index.md, "Story: Dictate into a field"
    @Test
    @Config(qualifiers = "w640dp-h320dp-land-mdpi")
    public void shortKeyboardKeepsBothControlsOnScreenWithLargeStatusText() {
        var controller = Robolectric.buildService(AlphaKeyboardDictationService.class).create();
        try {
            ViewGroup panel = (ViewGroup) controller.get().onCreateInputView();
            TextView status = panel.findViewById(android.R.id.message);
            assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, status.getAccessibilityLiveRegion());
            status.setTextSize(30);
            status.setText("Voice typing stopped.\nCheck your settings.\nTap Start to try again.");
            panel.measure(View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(128, View.MeasureSpec.AT_MOST));
            panel.layout(0, 0, panel.getMeasuredWidth(), panel.getMeasuredHeight());
            for (int id : new int[]{android.R.id.button1, android.R.id.button2}) {
                View button = panel.findViewById(id);
                Rect bounds = new Rect();
                button.getDrawingRect(bounds);
                panel.offsetDescendantRectToMyCoords(button, bounds);
                assertTrue(bounds.toString(), bounds.height() >= 48 && bounds.width() >= 48);
                assertTrue(bounds.toString(), bounds.top >= 0 && bounds.bottom <= panel.getHeight());
            }
        } finally {
            controller.destroy();
        }
    }

    private static byte[] fakeWav() {
        byte[] wav = new byte[64];
        Arrays.fill(wav, (byte) 0x2a);
        return wav;
    }

    private static final class FakeCustody implements CredentialReader {
        Credential current;
        final List<Listener> listeners = new ArrayList<>();
        final List<String> reports = new ArrayList<>();

        @Override public Credential current() { return current; }
        @Override public Account account() { return current == null ? Account.NONE : current.account(); }
        @Override public Subscription listen(Listener listener) {
            listeners.add(listener);
            return () -> listeners.remove(listener);
        }
        @Override public void report401(int version, String reason) { reports.add(version + ":" + reason); }

        void signIn(int version, String id, String token, long expiresAt) {
            current = new Credential(version, id, token, OWNER, expiresAt);
            for (Listener listener : List.copyOf(listeners)) {
                listener.notice(new Notice.Announce(version, OWNER));
            }
        }
    }

    private static final class FakeHttpConnection extends HttpURLConnection {
        private final int status;
        private final byte[] responseBody;
        private final Map<String, String> responseHeaders;
        final Map<String, String> requestHeaders = new HashMap<>();
        final ByteArrayOutputStream sentBody = new ByteArrayOutputStream();
        boolean disconnected;

        FakeHttpConnection(URL url, int status, String body, Map<String, String> responseHeaders) {
            super(url);
            this.status = status;
            this.responseBody = body.getBytes(StandardCharsets.UTF_8);
            this.responseHeaders = responseHeaders;
        }

        @Override public void setRequestProperty(String key, String value) { requestHeaders.put(key, value); }
        @Override public OutputStream getOutputStream() { return sentBody; }
        @Override public int getResponseCode() { return status; }
        @Override public String getHeaderField(String name) { return responseHeaders.get(name); }
        @Override public InputStream getInputStream() { return new ByteArrayInputStream(responseBody); }
        @Override public void disconnect() { disconnected = true; }
        @Override public boolean usingProxy() { return false; }
        @Override public void connect() {}
    }
}
