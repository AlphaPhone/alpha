package ai.alphacompute.alphaphone;

import ai.eliza.plugins.passwords.PasswordSurfaces;
import ai.eliza.plugins.signin.CredentialReader;
import ai.eliza.plugins.signin.DeviceCustody;
import ai.eliza.voice.LocalVoiceRecording;
import android.Manifest;
import android.app.KeyguardManager;
import android.content.ComponentName;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.inputmethodservice.InputMethodService;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.ExtractedText;
import android.view.inputmethod.ExtractedTextRequest;
import android.view.inputmethod.InputConnection;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.File;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

/** LatinIME's auxiliary voice target. Never submits a message or opens conversation voice. */
public final class AlphaKeyboardDictationService extends InputMethodService {
    /** Characters each side of the cursor that must be unchanged when the transcript is inserted. */
    private static final int FIELD_CONTEXT = 64;
    private static final long TRANSCRIBE_DEADLINE_MS = 90_000L;
    private static final long MONITOR_INTERVAL_MS = 250L;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final KeyboardDictationPolicy policy = new KeyboardDictationPolicy();
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private LocalVoiceRecording capture;
    private CredentialReader credentialReader;
    private AlphaCloudSpeechAuthority speechAuthority;
    private KeyboardDictationCloud cloud;
    private InputConnection target;
    private EditorInfo editor;
    private String before;
    private String after;
    private String selected;
    private int selectionStart;
    private int selectionEnd;
    private long ticket;
    private long authorityEpoch;
    private TextView status;
    private Button action;
    private volatile boolean destroyed;
    private boolean inputViewVisible;

    private final Runnable monitor = new Runnable() {
        @Override
        public void run() {
            if (!active()) return;
            if (!allowedNow() || !sameAuthorityEpoch()) {
                fail(R.string.alpha_keyboard_dictation_error_stopped);
                return;
            }
            main.postDelayed(this, MONITOR_INTERVAL_MS);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        capture = new LocalVoiceRecording(this, "alpha-keyboard-dictation-", event -> main.post(() -> {
            if (!policy.ownsRecording(event.optString("recordingId"))) return;
            if ("recorded".equals(event.optString("status"))) {
                transcribe(event.optString("recordingId"));
            } else {
                fail(R.string.alpha_keyboard_dictation_error_mic_stopped);
            }
        }));
    }

    private boolean ensureCloudCustody() {
        if (speechAuthority != null && credentialReader != null) {
            return true;
        }
        String origin = BuildConfig.CLOUD_API_ORIGIN;
        if (origin == null || origin.isBlank()) {
            return false;
        }
        CredentialReader reader = DeviceCustody.reader(getApplicationContext(), origin);
        AlphaCloudSpeechAuthority authority = new AlphaCloudSpeechAuthority(
                Map.of(KeyboardDictationCloud.ENVIRONMENT, origin),
                ignored -> reader,
                PasswordSurfaces::visible
        );
        credentialReader = reader;
        speechAuthority = authority;
        return true;
    }

    @Override
    public View onCreateInputView() {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        int touch = Math.round(48 * getResources().getDisplayMetrics().density);
        panel.setPadding(pad, pad / 2, pad, pad / 2);
        boolean dark = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        panel.setBackgroundColor(dark ? Color.rgb(20, 20, 20) : Color.WHITE);

        ScrollView scroll = new ScrollView(this);
        LinearLayout details = new LinearLayout(this);
        details.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(details);
        panel.addView(scroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
        TextView title = new TextView(this);
        title.setAccessibilityHeading(true);
        title.setText(R.string.alpha_keyboard_dictation_title);
        title.setTextSize(20);
        title.setTextColor(dark ? Color.WHITE : Color.BLACK);
        details.addView(title);

        status = new TextView(this);
        status.setId(android.R.id.message);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setTextSize(15);
        status.setPadding(0, pad / 2, 0, pad / 2);
        status.setTextColor(dark ? Color.LTGRAY : Color.DKGRAY);
        details.addView(status);

        LinearLayout controls = new LinearLayout(this);
        action = new Button(this);
        action.setId(android.R.id.button1);
        action.setMinHeight(touch);
        action.setOnClickListener(view -> {
            if (view != action || !view.isEnabled()) return;
            if (policy.state() == KeyboardDictationPolicy.State.RECORDING) {
                try {
                    transcribe(capture.stop().getString("recordingId"));
                } catch (Exception error) {
                    fail(R.string.alpha_keyboard_dictation_error_nothing_recorded);
                }
            } else {
                start();
            }
        });
        controls.addView(action, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));

        Button cancel = new Button(this);
        cancel.setId(android.R.id.button2);
        cancel.setMinHeight(touch);
        cancel.setText(R.string.alpha_keyboard_dictation_action_cancel);
        cancel.setOnClickListener(view -> {
            if (action.getParent() != controls) return;
            cancel();
            keyboard();
        });
        controls.addView(cancel, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        panel.addView(controls);

        renderPanel();
        return panel;
    }

    @Override
    public boolean onEvaluateInputViewShown() {
        super.onEvaluateInputViewShown();
        // A deliberately selected voice panel must remain visible with a hardware keyboard too.
        return true;
    }

    @Override
    public void onStartInputView(EditorInfo info, boolean restarting) {
        super.onStartInputView(info, restarting);
        inputViewVisible = true;
        if (info == null || info != editor) {
            cancel();
        } else if (policy.state() == KeyboardDictationPolicy.State.CLOSED) {
            policy.open();
        }
        renderPanel();
    }

    @Override
    public void onWindowHidden() {
        boolean wasVisible = inputViewVisible;
        inputViewVisible = false;
        cancel();
        super.onWindowHidden();
        // Back closes dictation and restores the normal IME for the next tap. A switch caused by
        // Cancel already selected that keyboard and must keep its newly opening window visible.
        String current = Settings.Secure.getString(getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD);
        ComponentName component = current == null ? null : ComponentName.unflattenFromString(current);
        if (wasVisible && new ComponentName(this, AlphaKeyboardDictationService.class).equals(component)) {
            keyboard();
            requestHideSelf(0);
        }
    }

    @Override
    public void onStartInput(EditorInfo info, boolean restarting) {
        cancel();
        super.onStartInput(info, restarting);
        editor = info;
        target = getCurrentInputConnection();
        selectionStart = info == null ? -1 : info.initialSelStart;
        selectionEnd = info == null ? -1 : info.initialSelEnd;
        renderPanel();
    }

    private boolean active() {
        return policy.state() == KeyboardDictationPolicy.State.RECORDING
                || policy.state() == KeyboardDictationPolicy.State.TRANSCRIBING;
    }

    private boolean fieldAllowed() {
        return editor != null && KeyboardDictationPolicy.permitted(editor.inputType, editor.imeOptions);
    }

    private boolean sameAuthorityEpoch() {
        try {
            return speechAuthority != null && authorityEpoch == speechAuthority.epoch();
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    private boolean allowedNow() {
        KeyguardManager lock = getSystemService(KeyguardManager.class);
        AudioManager audio = getSystemService(AudioManager.class);
        PowerManager power = getSystemService(PowerManager.class);
        return fieldAllowed()
                && !destroyed
                && getCurrentInputConnection() != null
                && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                && lock != null && !lock.isKeyguardLocked()
                && power != null && power.isInteractive()
                && audio != null && audio.getMode() == AudioManager.MODE_NORMAL
                && !PasswordSurfaces.visible();
    }

    private void renderPanel() {
        if (status == null || action == null) return;
        if (active()) {
            boolean recording = policy.state() == KeyboardDictationPolicy.State.RECORDING;
            status.setText(recording ? R.string.alpha_keyboard_dictation_status_listening : R.string.alpha_keyboard_dictation_status_transcribing);
            action.setText(R.string.alpha_keyboard_dictation_action_stop);
            action.setEnabled(recording);
            return;
        }
        boolean permitted = policy.state() == KeyboardDictationPolicy.State.READY && allowedNow();
        status.setText(!fieldAllowed() ? R.string.alpha_keyboard_dictation_status_unavailable_field
                : checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
                        ? R.string.alpha_keyboard_dictation_status_mic_permission
                : !permitted ? R.string.alpha_keyboard_dictation_status_unavailable_now
                : R.string.alpha_keyboard_dictation_status_ready);
        action.setText(R.string.alpha_keyboard_dictation_action_start);
        action.setEnabled(permitted);
    }

    private static String text(CharSequence value) {
        return value == null ? "" : value.toString();
    }

    private void start() {
        if (!allowedNow() || policy.state() != KeyboardDictationPolicy.State.READY) {
            renderPanel();
            return;
        }
        try {
            AudioManager audio = getSystemService(AudioManager.class);
            if (audio == null || !audio.getActiveRecordingConfigurations().isEmpty()) {
                fail(R.string.alpha_keyboard_dictation_error_recording_active);
                return;
            }
            if (!ensureCloudCustody()) {
                fail(R.string.alpha_keyboard_dictation_error_sign_in_and_mic);
                return;
            }
            target = getCurrentInputConnection();
            if (target == null) {
                renderPanel();
                return;
            }
            ExtractedText selection = target.getExtractedText(new ExtractedTextRequest(), 0);
            if (selection != null) {
                selectionStart = selection.startOffset + selection.selectionStart;
                selectionEnd = selection.startOffset + selection.selectionEnd;
            }
            before = text(target.getTextBeforeCursor(FIELD_CONTEXT, 0));
            after = text(target.getTextAfterCursor(FIELD_CONTEXT, 0));
            selected = text(target.getSelectedText(0));
            cloud = new KeyboardDictationCloud(speechAuthority, credentialReader);
            authorityEpoch = cloud.admittedEpoch();
            ticket = policy.start();
            String recordingId = capture.start(LocalVoiceRecording.LONG_LIMIT_MS).getString("recordingId");
            if (!policy.bindRecording(ticket, recordingId)) {
                throw new IllegalStateException("Capture changed");
            }
            renderPanel();
            main.post(monitor);
        } catch (Exception error) {
            fail(R.string.alpha_keyboard_dictation_error_sign_in_and_mic);
        }
    }

    private boolean sameField() {
        InputConnection current = getCurrentInputConnection();
        return target != null
                && current == target
                && editor == getCurrentInputEditorInfo()
                && allowedNow()
                && Objects.equals(before, text(current.getTextBeforeCursor(FIELD_CONTEXT, 0)))
                && Objects.equals(after, text(current.getTextAfterCursor(FIELD_CONTEXT, 0)))
                && Objects.equals(selected, text(current.getSelectedText(0)));
    }

    private void transcribe(String recordingId) {
        if (!policy.stop(ticket)) return;
        final long owned = ticket;
        final KeyboardDictationCloud request = cloud;
        final File audio = capture.selected(recordingId);
        if (audio == null || request == null) {
            fail(R.string.alpha_keyboard_dictation_error_nothing_recorded);
            return;
        }
        renderPanel();
        // A bound deadline cancels transport and fences late callbacks without blocking the keyboard.
        main.postDelayed(() -> {
            if (policy.is(owned, KeyboardDictationPolicy.State.TRANSCRIBING)) {
                fail(R.string.alpha_keyboard_dictation_error_timeout);
            }
        }, TRANSCRIBE_DEADLINE_MS);
        try {
            worker.execute(() -> {
                try {
                    String result = request.transcribe(audio);
                    main.post(() -> {
                        if (!policy.is(owned, KeyboardDictationPolicy.State.TRANSCRIBING)) return;
                        try {
                            request.check();
                            if (!sameField()) {
                                fail(R.string.alpha_keyboard_dictation_error_field_changed);
                                return;
                            }
                            if (result.isBlank()) {
                                fail(R.string.alpha_keyboard_dictation_error_no_speech);
                                return;
                            }
                            if (!policy.finish(owned, true, sameAuthorityEpoch())) {
                                fail(R.string.alpha_keyboard_dictation_error_account_changed);
                                return;
                            }
                            target.finishComposingText();
                            if (!target.commitText(result, 1)) {
                                fail(R.string.alpha_keyboard_dictation_error_insert_failed);
                                return;
                            }
                            cancel();
                            keyboard();
                        } catch (Exception error) {
                            fail(R.string.alpha_keyboard_dictation_error_account_changed);
                        }
                    });
                } catch (Exception error) {
                    main.post(() -> {
                        if (policy.is(owned, KeyboardDictationPolicy.State.TRANSCRIBING)) {
                            fail(R.string.alpha_keyboard_dictation_error_transcribe_failed);
                        }
                    });
                } finally {
                    capture.discard(recordingId);
                }
            });
        } catch (RejectedExecutionException closed) {
            request.cancel();
            capture.discard(recordingId);
            if (policy.is(owned, KeyboardDictationPolicy.State.TRANSCRIBING)) {
                fail(R.string.alpha_keyboard_dictation_error_closed);
            }
        }
    }

    private void fail(int messageResId) {
        cancel();
        policy.open();
        if (status != null) status.setText(messageResId);
        if (action != null) {
            action.setText(R.string.alpha_keyboard_dictation_action_start);
            action.setEnabled(allowedNow());
        }
    }

    private void cancel() {
        policy.close();
        if (action != null) action.setEnabled(false);
        main.removeCallbacks(monitor);
        if (cloud != null) cloud.cancel();
        cloud = null;
        if (capture != null) capture.cancel();
        before = null;
        after = null;
        selected = null;
    }

    private void keyboard() {
        if (!switchToPreviousInputMethod() && !switchToNextInputMethod(false)) {
            requestHideSelf(0);
        }
    }

    @Override
    public void onUpdateSelection(
            int oldStart,
            int oldEnd,
            int newStart,
            int newEnd,
            int candidateStart,
            int candidateEnd
    ) {
        super.onUpdateSelection(oldStart, oldEnd, newStart, newEnd, candidateStart, candidateEnd);
        if (active() && (newStart != selectionStart || newEnd != selectionEnd)) {
            fail(R.string.alpha_keyboard_dictation_error_field_changed);
        }
        selectionStart = newStart;
        selectionEnd = newEnd;
    }

    @Override
    public void onFinishInputView(boolean finishingInput) {
        cancel();
        super.onFinishInputView(finishingInput);
    }

    @Override
    public void onFinishInput() {
        cancel();
        target = null;
        editor = null;
        super.onFinishInput();
    }

    @Override
    public void onDestroy() {
        destroyed = true;
        cancel();
        worker.shutdownNow();
        if (speechAuthority != null) {
            speechAuthority.close();
            speechAuthority = null;
        }
        super.onDestroy();
    }
}
