// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
package ai.alphacompute.alphaphone.overlay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;
import static org.robolectric.util.ReflectionHelpers.ClassParameter.from;
import static org.robolectric.util.ReflectionHelpers.callConstructor;
import static org.robolectric.util.ReflectionHelpers.callInstanceMethod;
import static org.robolectric.util.ReflectionHelpers.getField;
import static org.robolectric.util.ReflectionHelpers.setField;

import android.app.Activity;
import android.content.Context;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import ai.alphacompute.alphaphone.R;
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE, sdk = 35)
public final class AlphaFloatingOverlayControllerTest {
    @Test public void keepsTheLiteralInTheMountedComposerWithoutStartingATurn() {
        try (var activity = Robolectric.buildActivity(Activity.class).setup()) {
            Activity host = activity.get();
            var overlay = callConstructor(AlphaFloatingOverlayController.class, from(Context.class, host));
            View root = callInstanceMethod(overlay, "buildRootHierarchy", from(Context.class, host));
            host.setContentView(root);
            setField(overlay, "rootView", root);
            var session = new AlphaVoiceInteractionSession(host, new AlphaVoiceInteractionSessionService.WarmOverlayWebViewPool(host));
            var visit = session.new CoreAssistVisit();
            setField(session, "coreAssistVisit", visit);
            setField(overlay, "coreAssistVisit", visit);
            callInstanceMethod(overlay, "setMode", from(AlphaFloatingOverlayController.Mode.class, AlphaFloatingOverlayController.Mode.SHEET));

            EditText composer = root.findViewById(R.id.alpha_overlay_input);
            View send = root.findViewById(R.id.alpha_overlay_send);
            TextView sharing = root.findViewById(R.id.alpha_overlay_see_screen);
            LinearLayout messages = getField(overlay, "messagesList");
            assertTrue(composer.isAttachedToWindow() && composer.isShown());
            assertEquals("Message Alpha", composer.getContentDescription());
            var watched = new AtomicReference<String>();
            composer.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence text, int start, int before, int count) {}
                @Override public void afterTextChanged(Editable text) { watched.set(text.toString()); }
            });
            String literal = "  Core fixture café  ";
            composer.setText("Fill Message Alpha with " + literal);
            assertTrue(send.performClick());
            assertEquals(literal, composer.getText().toString());
            assertEquals(literal, watched.get());
            assertEquals(literal.length(), composer.getSelectionStart());
            assertEquals(1, messages.getChildCount());
            assertEquals("Filled Message Alpha.", ((TextView) messages.getChildAt(0)).getText());
            assertFalse(Boolean.TRUE.equals(getField(overlay, "turnInFlight")));

            assertTrue(sharing.performClick());
            String protectedCommand = "Fill Message Alpha with local fixture when hidden";
            composer.setText(protectedCommand);
            assertTrue(send.performClick());
            assertEquals(protectedCommand, composer.getText().toString());
            assertEquals(1, messages.getChildCount());
            assertFalse(Boolean.TRUE.equals(getField(overlay, "turnInFlight")));

            assertTrue(sharing.performClick());
            setField(session, "coreAssistVisit", null);
            String staleCommand = "Fill Message Alpha with stale local fixture";
            composer.setText(staleCommand);
            assertTrue(send.performClick());
            assertEquals(staleCommand, composer.getText().toString());
            assertEquals(1, messages.getChildCount());
            assertFalse(Boolean.TRUE.equals(getField(overlay, "turnInFlight")));

            callInstanceMethod(overlay, "setMode", from(AlphaFloatingOverlayController.Mode.class, AlphaFloatingOverlayController.Mode.PILL));
            callInstanceMethod(overlay, "setMode", from(AlphaFloatingOverlayController.Mode.class, AlphaFloatingOverlayController.Mode.SHEET));
            String fallbackLiteral = "Local draft while the app screen is hidden";
            composer.setText("Fill Message Alpha with " + fallbackLiteral);
            assertTrue(send.performClick());
            assertEquals(fallbackLiteral, composer.getText().toString());
            assertEquals(fallbackLiteral, watched.get());
            assertEquals(2, messages.getChildCount());
            assertEquals("Filled Message Alpha.", ((TextView) messages.getChildAt(1)).getText());
            assertFalse(Boolean.TRUE.equals(getField(overlay, "turnInFlight")));

            composer.setText("Press See screen");
            assertTrue(send.performClick());
            assertEquals("Screen off", sharing.getText());
            assertEquals("", composer.getText().toString());
            assertEquals("See screen is off.", ((TextView) messages.getChildAt(2)).getText());

            composer.setText(protectedCommand);
            assertTrue(send.performClick());
            assertEquals(protectedCommand, composer.getText().toString());
            assertEquals(3, messages.getChildCount());

            AlphaOverlayChatClient initialClient = getField(overlay, "chatClient");
            initialClient.close();
            var recognized = new ArrayList<Consumer<JSONObject>>();
            try (var speech = new AlphaOverlayChatClient(host, overlay, (plugin, method, id, options, resolve, reject) -> {
                switch (method) {
                    case "startRecording", "stopRecording" -> resolve.accept(new JSONObject(Map.of("recordingId", id)));
                    case "transcribeLocalRecording" -> recognized.add(resolve);
                }
                return true;
            })) {
                setField(overlay, "chatClient", speech);
                View mic = getField(overlay, "sheetMicButton");
                View hide = getField(overlay, "hideSheetControl");
                composer.setText("");
                assertTrue(mic.performClick());
                assertTrue(mic.performClick());
                recognized.get(0).accept(new JSONObject(Map.of("text", "Press See screen")));
                assertEquals("Press See screen", composer.getText().toString());
                assertEquals("Screen off", sharing.getText());
                assertEquals(3, messages.getChildCount());

                assertTrue(send.performClick());
                assertEquals("See screen", sharing.getText());
                assertEquals("See screen is on.", ((TextView) messages.getChildAt(3)).getText());

                assertTrue(mic.performClick());
                assertTrue(mic.performClick());
                assertTrue(hide.performClick());
                assertFalse(composer.isShown());
                recognized.get(1).accept(new JSONObject(Map.of("text", "old transcript")));
                assertFalse(composer.isShown());
                assertEquals(4, messages.getChildCount());

                View talk = root.findViewById(R.id.alpha_overlay_mic);
                assertTrue(talk.performClick());
                shadowOf(Looper.getMainLooper()).idle();
                assertTrue(composer.isShown());
                assertTrue(mic.performClick());
                recognized.get(1).accept(new JSONObject(Map.of("text", "Hide Ask Alpha")));
                assertTrue(composer.isShown());
                assertEquals("", composer.getText().toString());

                recognized.get(2).accept(new JSONObject(Map.of("text", "What controls are on the Ask Alpha sheet?")));
                assertTrue(((TextView) messages.getChildAt(5)).getText().toString().contains("Message Alpha"));
                assertEquals("", composer.getText().toString());
                assertTrue(mic.performClick());
                assertTrue(mic.performClick());
                composer.setText("Typed draft");
                recognized.get(3).accept(new JSONObject(Map.of("text", "Hide Ask Alpha")));
                assertTrue(composer.isShown());
                assertEquals("Typed draft", composer.getText().toString());
                assertEquals(6, messages.getChildCount());
                assertFalse(Boolean.TRUE.equals(getField(overlay, "turnInFlight")));
            }
        }
    }
}
