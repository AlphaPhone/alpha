// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
package ai.alphacompute.alphaphone.overlay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;
import static org.robolectric.util.ReflectionHelpers.ClassParameter.from;
import static org.robolectric.util.ReflectionHelpers.callConstructor;
import static org.robolectric.util.ReflectionHelpers.callInstanceMethod;
import static org.robolectric.util.ReflectionHelpers.callStaticMethod;
import static org.robolectric.util.ReflectionHelpers.getField;
import static org.robolectric.util.ReflectionHelpers.setField;

import android.app.Activity;
import android.app.Application;
import android.app.DirectAction;
import android.content.ComponentName;
import android.content.Context;
import android.os.Bundle;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import ai.alphacompute.alphaphone.BuildConfig;
import ai.alphacompute.alphaphone.R;
import ai.alphacompute.control.AlphaAccessibilityService;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(application = Application.class, sdk = 35)
public final class AlphaFloatingOverlayControllerTest {
    @Test public void readsOnlyTheCurrentSheetControlsFromTheExactHudActivity() {
        var hud = new ComponentName("ai.alphacompute.os.overlay", "ai.alphacompute.os.overlay.AlphaPhoneUseHudActivity");
        var sibling = new ComponentName(hud.getPackageName(), "ai.alphacompute.os.overlay.AlphaAssistSheetActivity");
        var collapsed = "phone-use-hud-collapsed";
        var expand = hudAction(collapsed, "Expand HUD sheet");
        assertEquals("Phone Use HUD", AlphaNativeScreen.Offer.parse(hud, List.of(expand), 1).text());
        assertNull(AlphaNativeScreen.Offer.parse(sibling, List.of(expand), 1));
        for (String label : List.of("Digest", "Phone Use", "Collapse HUD sheet", "Stop", "Resume", "Take Over", "Close HUD")) {
            assertNull(AlphaNativeScreen.Offer.parse(hud, List.of(hudAction(collapsed, label)), 1));
        }
        for (boolean phone : List.of(true, false)) {
            var layer = phone ? "phone-use-hud-phone" : "phone-use-hud-digest";
            var selected = phone ? "Phone Use" : "Digest";
            var alternate = phone ? "Digest" : "Phone Use";
            var offer = AlphaNativeScreen.Offer.parse(hud, List.of(hudAction(layer, alternate),
                hudAction(layer, "Collapse HUD sheet")), 2);
            assertEquals(selected, offer.text());
            assertEquals(2, offer.actions().size());
            assertNull(AlphaNativeScreen.Offer.parse(sibling, List.of(hudAction(layer, alternate)), 2));
            for (String label : List.of(selected, "Expand HUD sheet", "Stop", "Resume", "Take Over", "Close HUD")) {
                assertNull(AlphaNativeScreen.Offer.parse(hud, List.of(hudAction(layer, label)), 2));
            }
        }
    }

    private static DirectAction hudAction(String layer, String label) {
        return nativeAction("phone-use-hud", layer, "button", label);
    }

    @Test public void admitsClearSearchOnlyOnNativeSearchLists() {
        record SearchLists(String view, ComponentName component, List<String> shown, String covered) {}
        var lists = List.of(
            new SearchLists("notes", new ComponentName("ai.alphacompute.native.notes", "ai.alphacompute.nativeapp.notes.NotesActivity"),
                List.of("notes-list"), "notes-editor"),
            new SearchLists("phone", new ComponentName("ai.alphacompute.native.phone", "ai.alphacompute.nativeapp.phone.PhoneActivity"),
                List.of("phone-recents", "phone-contacts"), "phone-keypad"),
            new SearchLists("messages", new ComponentName("ai.alphacompute.native.messages", "ai.alphacompute.nativeapp.messages.MessagesActivity"),
                List.of("messages-list"), "messages-thread"));
        for (var surface : lists) {
            for (String layer : surface.shown()) {
                var clear = nativeAction(surface.view(), layer, "button", "Clear search");
                clear.getExtras().putString("value", "Private query");
                var offer = AlphaNativeScreen.Offer.parse(surface.component(), List.of(clear), 1);
                assertNotNull(offer);
                assertEquals(1, offer.actions().size());
                assertFalse(offer.summary().contains("Private query"));
                assertNull(AlphaNativeScreen.Offer.parse(surface.component(), List.of(
                    nativeAction(surface.view(), layer, "field", "Clear search")), 1));
                assertNull(AlphaNativeScreen.Offer.parse(new ComponentName(surface.component().getPackageName(), "OtherActivity"), List.of(clear), 1));
            }
            assertNull(AlphaNativeScreen.Offer.parse(surface.component(), List.of(
                nativeAction(surface.view(), surface.covered(), "button", "Clear search")), 1));
        }
    }

    @Test public void readsNativeNotesCardsAndOnlyCloseFromCoveredLayers() {
        var notes = new ComponentName("ai.alphacompute.native.notes", "ai.alphacompute.nativeapp.notes.NotesActivity");
        var sibling = new ComponentName(notes.getPackageName(), "ai.alphacompute.nativeapp.notes.OtherActivity");
        var list = "notes-list";
        var openFirst = nativeAction("notes", list, "button", "Open note in position 1");
        var openSecond = nativeAction("notes", list, "button", "Open note in position 2");
        openSecond.getExtras().putString("text", "Private note title");
        var notesList = AlphaNativeScreen.Offer.parse(notes, List.of(
            nativeAction("notes", list, "field", "Search your notes"), openFirst, openSecond), 1);
        assertNotNull(notesList);
        assertEquals(3, notesList.actions().size());
        assertFalse(notesList.text().contains("Private note title"));
        assertNull(AlphaNativeScreen.Offer.parse(notes, List.of(openSecond,
            new DirectAction.Builder("different-note-action").setExtras(openSecond.getExtras()).build()), 1));
        assertNull(AlphaNativeScreen.Offer.parse(sibling, List.of(openSecond), 1));
        assertNull(AlphaNativeScreen.Offer.parse(notes, List.of(
            nativeAction("notes", list, "field", "Open note in position 2")), 1));
        assertNull(AlphaNativeScreen.Offer.parse(notes, List.of(
            nativeAction("notes", "notes-editor", "button", "Open note in position 2")), 1));
        for (String label : List.of("Open note in position 0", "Open note in position 02", "Open note in position 2147483648", "Open Private note title")) {
            assertNull(AlphaNativeScreen.Offer.parse(notes, List.of(nativeAction("notes", list, "button", label)), 1));
        }
        var menu = "notes-editor-options";
        var close = nativeAction("notes", menu, "button", "Close note options");
        var offer = AlphaNativeScreen.Offer.parse(notes, List.of(close), 1);
        assertEquals("Note options", offer.text());
        assertEquals(1, offer.actions().size());
        assertNull(AlphaNativeScreen.Offer.parse(sibling, List.of(close), 1));
        assertNull(AlphaNativeScreen.Offer.parse(notes, List.of(close,
            nativeAction("notes", "notes-editor", "button", "Back")), 1));
        assertNull(AlphaNativeScreen.Offer.parse(notes, List.of(
            nativeAction("notes", menu, "field", "Close note options")), 1));
        for (String label : List.of("Ask Alpha", "Share", "Clear completed", "Delete", "Back", "More options")) {
            assertNull(AlphaNativeScreen.Offer.parse(notes, List.of(nativeAction("notes", menu, "button", label)), 1));
        }
        var analysis = "notes-editor-analysis";
        var dismiss = nativeAction("notes", analysis, "button", "Close note analysis");
        dismiss.getExtras().putString("text", "Private synthetic note analysis");
        var analysisOffer = AlphaNativeScreen.Offer.parse(notes, List.of(dismiss), 1);
        assertEquals("Note analysis", analysisOffer.text());
        assertEquals(1, analysisOffer.actions().size());
        assertNull(AlphaNativeScreen.Offer.parse(sibling, List.of(dismiss), 1));
        assertNull(AlphaNativeScreen.Offer.parse(notes, List.of(close, dismiss), 1));
        assertNull(AlphaNativeScreen.Offer.parse(notes, List.of(
            nativeAction("notes", analysis, "button", "Append to note")), 1));
    }

    @Test public void readsAndAdmitsOnlyNativePhoneContactDraftOpeners() throws Exception {
        var phone = new ComponentName("ai.alphacompute.native.phone", "ai.alphacompute.nativeapp.phone.PhoneActivity");
        var sibling = new ComponentName(phone.getPackageName(), "ai.alphacompute.nativeapp.phone.OtherActivity");
        var keypad = "phone-keypad";
        var recents = "phone-recents";
        var draft = "phone-new-contact";
        var add = nativeAction("phone", keypad, "button", "Add to contacts");
        var save = nativeAction("phone", recents, "button", "Save");
        var keys = new ArrayList<DirectAction>();
        for (String label : List.of("Recents", "Contacts", "Keypad", "0", "1", "2", "3", "4", "5", "6", "7", "8", "9", "*", "#", "Backspace")) {
            keys.add(nativeAction("phone", keypad, "button", label));
        }
        keys.add(add);
        var keypadOffer = AlphaNativeScreen.Offer.parse(phone, keys, 1);
        assertEquals(17, keypadOffer.actions().size());
        assertTrue(keypadOffer.summary().contains("Add to contacts"));
        var recentsOffer = AlphaNativeScreen.Offer.parse(phone, List.of(save), 1);
        assertEquals("Visible controls include Save.", recentsOffer.summary());
        var expand = nativeAction("phone", recents, "button", "Expand recent call in position 1");
        var collapse = nativeAction("phone", recents, "button", "Collapse recent call in position 60");
        var positions = AlphaNativeScreen.Offer.parse(phone, List.of(save, expand, collapse), 1);
        assertEquals(3, positions.actions().size());
        assertTrue(positions.summary().contains("Expand recent call in position 1"));
        assertTrue(positions.summary().contains("Collapse recent call in position 60"));
        for (String label : List.of("Expand recent call in position 0", "Expand recent call in position 01",
            "Expand recent call in position 61", "Collapse recent call in position 60 private", "Expand recent call in position 1 ")) {
            assertNull(AlphaNativeScreen.Offer.parse(phone, List.of(nativeAction("phone", recents, "button", label)), 1));
        }
        assertNull(AlphaNativeScreen.Offer.parse(phone, List.of(expand, nativeAction("phone", recents, "button", "Collapse recent call in position 1")), 1));
        assertNull(AlphaNativeScreen.Offer.parse(phone, List.of(collapse, nativeAction("phone", recents, "button", "Collapse recent call in position 2")), 1));
        assertNull(AlphaNativeScreen.Offer.parse(phone, List.of(nativeAction("phone", keypad, "button", "Expand recent call in position 1")), 1));
        assertNull(AlphaNativeScreen.Offer.parse(phone, List.of(nativeAction("phone", recents, "field", "Expand recent call in position 1")), 1));
        var privatePosition = nativeAction("phone", recents, "button", "Expand recent call in position 1");
        privatePosition.getExtras().putString("value", "Private call identity");
        assertNull(AlphaNativeScreen.Offer.parse(phone, List.of(privatePosition), 1));
        var contact = nativeAction("phone", "phone-contacts", "button", "Open contact in position 1");
        var favorite = nativeAction("phone", "phone-contacts", "button", "Open favorite contact in position 1");
        var contactPositions = AlphaNativeScreen.Offer.parse(phone, List.of(contact, favorite), 1);
        assertEquals(2, contactPositions.actions().size());
        assertTrue(contactPositions.summary().contains("Open favorite contact in position 1"));
        assertNotNull(AlphaNativeScreen.Offer.parse(phone, List.of(nativeAction("phone", "phone-contacts", "button", "Open favorite contact in position 60")), 1));
        for (String label : List.of("Open contact in position 0", "Open contact in position 01", "Open favorite contact in position 61",
            "Open favorite contact in position 1 private", "Open contact in position 1 ")) {
            assertNull(AlphaNativeScreen.Offer.parse(phone, List.of(nativeAction("phone", "phone-contacts", "button", label)), 1));
        }
        assertNull(AlphaNativeScreen.Offer.parse(phone, List.of(contact, contact), 1));
        assertNull(AlphaNativeScreen.Offer.parse(phone, List.of(nativeAction("phone", "phone-contacts", "field", "Open contact in position 1")), 1));
        assertNull(AlphaNativeScreen.Offer.parse(phone, List.of(nativeAction("phone", recents, "button", "Open favorite contact in position 1")), 1));
        var privateContact = nativeAction("phone", "phone-contacts", "button", "Open contact in position 1");
        privateContact.getExtras().putString("text", "Private contact identity");
        assertNull(AlphaNativeScreen.Offer.parse(phone, List.of(privateContact), 1));
        for (var opener : List.of(add, save, expand, collapse, contact, favorite)) {
            assertNull(AlphaNativeScreen.Offer.parse(sibling, List.of(opener), 1));
            assertNull(AlphaNativeScreen.Offer.parse(new ComponentName("ai.alphacompute.phone", phone.getClassName()), List.of(opener), 1));
        }
        for (String layer : List.of(keypad, recents, draft)) {
            assertNull(AlphaNativeScreen.Offer.parse(phone, List.of(nativeAction("phone", layer, "button", "Call")), 1));
        }
        assertNull(AlphaNativeScreen.Offer.parse(phone, List.of(nativeAction("phone", recents, "button", "Add to contacts")), 1));
        assertNull(AlphaNativeScreen.Offer.parse(phone, List.of(nativeAction("phone", keypad, "button", "Save")), 1));
        assertNull(AlphaNativeScreen.Offer.parse(phone, List.of(nativeAction("phone", draft, "button", "Save")), 1));
        assertNull(AlphaNativeScreen.Offer.parse(phone, List.of(nativeAction("phone", keypad, "field", "Add to contacts")), 1));
        assertNull(AlphaNativeScreen.Offer.parse(phone, List.of(nativeAction("phone", recents, "field", "Save")), 1));

        var phoneField = nativeAction("phone", draft, "field", "Phone");
        var number = "+1 202-555-0148";
        phoneField.getExtras().putString("value", number);
        phoneField.getExtras().putString("text", number);
        var draftOffer = AlphaNativeScreen.Offer.parse(phone, List.of(nativeAction("phone", draft, "field", "Name"), phoneField,
            nativeAction("phone", draft, "field", "Label (optional)"), nativeAction("phone", draft, "button", "Cancel")), 2);
        assertEquals("New contact", draftOffer.text());
        assertEquals(4, draftOffer.actions().size());
        assertFalse(draftOffer.summary().contains(number));
        JSONObject observation = callStaticMethod(AlphaNativeScreen.class, "metadata", from(AlphaNativeScreen.Offer.class, draftOffer));
        assertFalse(observation.toString().contains(number));
        var describedPhone = observation.getJSONObject("screen").getJSONArray("controls").getJSONObject(1);
        assertEquals("Phone", describedPhone.getString("label"));
        assertFalse(describedPhone.has("value"));
    }

    @Test public void readsOnlyFixedPositionsForTheSignedNativeMessagesList() throws Exception {
        var messages = new ComponentName("ai.alphacompute.native.messages", "ai.alphacompute.nativeapp.messages.MessagesActivity");
        String list = "messages-list";
        String position = "Open conversation in position 1";
        var opener = nativeAction("messages", list, "button", position);
        var offer = AlphaNativeScreen.Offer.parse(messages, List.of(
            nativeAction("messages", list, "field", "Search messages"), opener,
            nativeAction("messages", list, "button", "Open conversation in position 60")), 1);
        assertNotNull(offer);
        JSONObject observation = callStaticMethod(AlphaNativeScreen.class, "metadata", from(AlphaNativeScreen.Offer.class, offer));
        var control = observation.getJSONObject("screen").getJSONArray("controls").getJSONObject(1);
        assertEquals(position, control.getString("label"));
        assertEquals("button", control.getString("role"));
        assertFalse(control.has("value"));
        assertFalse(control.has("consequence"));
        for (String label : List.of("Open conversation in position 0", "Open conversation in position 01",
            "Open conversation in position 61", "Open conversation in position 1 ", "Open conversation in position 1 private")) {
            assertNull(AlphaNativeScreen.Offer.parse(messages, List.of(nativeAction("messages", list, "button", label)), 1));
        }
        assertNull(AlphaNativeScreen.Offer.parse(messages, List.of(opener, opener), 1));
        assertNull(AlphaNativeScreen.Offer.parse(messages, List.of(nativeAction("messages", list, "field", position)), 1));
        assertNull(AlphaNativeScreen.Offer.parse(messages, List.of(nativeAction("messages", "messages-thread", "button", position)), 1));
        assertNull(AlphaNativeScreen.Offer.parse(new ComponentName("ai.alphacompute.messages", messages.getClassName()), List.of(opener), 1));
        opener.getExtras().putString("text", "Private sender and message");
        assertNull(AlphaNativeScreen.Offer.parse(messages, List.of(opener), 1));

        String thread = "messages-thread";
        var opened = AlphaNativeScreen.Offer.parse(messages, List.of(
            nativeAction("messages", thread, "button", "Back"), nativeAction("messages", thread, "button", "Attach"),
            nativeAction("messages", thread, "field", "Text message")), 2);
        assertNotNull(opened);
        JSONObject openedObservation = callStaticMethod(AlphaNativeScreen.class, "metadata", from(AlphaNativeScreen.Offer.class, opened));
        var openedControls = openedObservation.getJSONObject("screen").getJSONArray("controls");
        assertEquals("destructive", openedControls.getJSONObject(0).getString("consequence"));
        assertFalse(openedControls.getJSONObject(1).has("consequence"));
        assertEquals("destructive", openedControls.getJSONObject(2).getString("consequence"));
        var back = AlphaNativeScreen.Operation.parse(new JSONObject().put("lease", "00000000-0000-4000-8000-000000000001")
            .put("role", "button").put("label", "Back"));
        assertNotNull(back);
        assertEquals("Press “Back”", back.draftReviewTitle());
        assertEquals("Messages\n\nGoing back can discard the current unsent reply.", back.draftReviewDetail("messages", thread));
    }

    private static DirectAction nativeAction(String view, String layer, String role, String label) {
        Bundle extras = new Bundle();
        extras.putString("protocol", "ai.alphacompute.screen.v1");
        extras.putString("view", view);
        extras.putString("layer", layer);
        extras.putLong("revision", 1);
        extras.putString("role", role);
        extras.putString("label", label);
        return new DirectAction.Builder(layer + ":" + label).setExtras(extras).build();
    }

    @Test public void keepsOnlyTheExactAssistantVoiceFallbackControlsLocal() {
        var assistant = new ComponentName("ai.alphacompute.native.assistant", "ai.alphacompute.nativeapp.assistant.AssistantActivity");
        var wrong = new ComponentName(assistant.getPackageName(), "ai.alphacompute.nativeapp.assistant.OtherActivity");
        var fallback = "assistant-voice-fallback";
        var command = AlphaNativeScreen.AssistantCommand.parse("Press Close voice input");
        assertEquals(fallback, command.layer());
        assertEquals("", AlphaNativeScreen.AssistantCommand.parse("Describe the screen").layer());
        assertEquals("", AlphaNativeScreen.AssistantCommand.parse("What do you see on screen?").layer());
        assertEquals("", AlphaNativeScreen.AssistantCommand.parse("What controls are visible right now?").layer());
        assertEquals("", AlphaNativeScreen.AssistantCommand.parse("What do you see?").layer());
        assertEquals("", AlphaNativeScreen.AssistantCommand.parse("Look at my screen").layer());
        assertNull(AlphaNativeScreen.AssistantCommand.parse("Describe the screen door"));
        assertNull(AlphaNativeScreen.AssistantCommand.parse("What do you see on screen and where am I?"));
        assertNull(AlphaNativeScreen.AssistantCommand.parse("Press Stop listening"));
        assertNull(AlphaNativeScreen.AssistantCommand.parse("Press Send message"));
        var close = nativeAction("assistant", fallback, "button", "Close voice input");
        var prompt = nativeAction("assistant", fallback, "field", "Voice prompt");
        String privateDraft = "  private voice prompt fixture\n";
        prompt.getExtras().putString("value", privateDraft);
        prompt.getExtras().putString("text", privateDraft);
        var fill = (AlphaNativeScreen.AssistantFill) AlphaNativeScreen.AssistantCommand.parse(
            "Fill Voice prompt in the Assistant app with " + privateDraft);
        assertEquals(fallback, fill.layer());
        assertEquals(privateDraft, fill.value());
        assertTrue(fill.valid());
        assertFalse(((AlphaNativeScreen.AssistantFill) AlphaNativeScreen.AssistantCommand.parse(
            "Fill Voice prompt in the Assistant app with")).valid());
        assertEquals("assistant-chat", AlphaNativeScreen.AssistantCommand.parse("Fill Message Alpha in the Assistant app with draft").layer());
        assertNull(AlphaNativeScreen.AssistantCommand.parse("Fill Voice prompt with draft"));
        assertNull(AlphaNativeScreen.AssistantCommand.parse("Press Voice prompt"));
        var offer = AlphaNativeScreen.Offer.parse(assistant, List.of(close, prompt), 1);
        assertEquals(2, offer.actions().size());
        assertTrue(offer.actions().containsKey(command.control()));
        assertTrue(offer.actions().containsKey(fill.control()));
        assertEquals("Visible controls include Close voice input, Voice prompt.", offer.summary());
        assertEquals("Visible controls include Voice prompt.", AlphaNativeScreen.Offer.parse(assistant, List.of(prompt), 1).summary());
        assertNull(AlphaNativeScreen.Offer.parse(wrong, List.of(close, prompt), 1));
        assertNull(AlphaNativeScreen.Offer.parse(assistant, List.of(nativeAction("assistant", "assistant-chat", "field", "Voice prompt")), 1));
        assertNull(AlphaNativeScreen.Offer.parse(assistant, List.of(nativeAction("assistant", fallback, "button", "Voice prompt")), 1));
        for (String label : List.of("Stop listening", "Send message", "Send voice turn", "Runtime status")) {
            assertNull(AlphaNativeScreen.Offer.parse(assistant, List.of(nativeAction("assistant", fallback, "button", label)), 1));
        }
        assertNull(AlphaNativeScreen.Offer.parse(assistant, List.of(
            nativeAction("assistant", fallback, "field", "Message Alpha")), 1));
    }

    @Test public void admitsAssistantNewOnlyAsTheExactDrawnDrawerButton() {
        var assistant = new ComponentName("ai.alphacompute.native.assistant", "ai.alphacompute.nativeapp.assistant.AssistantActivity");
        var wrong = new ComponentName(assistant.getPackageName(), "ai.alphacompute.nativeapp.assistant.OtherActivity");
        var drawer = "assistant-threads";
        var command = AlphaNativeScreen.AssistantCommand.parse("Press New");
        assertEquals(drawer, command.layer());
        assertNull(AlphaNativeScreen.AssistantCommand.parse("Press New thread"));
        assertNull(AlphaNativeScreen.AssistantCommand.parse("Press New and send a message"));
        var close = nativeAction("assistant", drawer, "button", "Close threads");
        var create = nativeAction("assistant", drawer, "button", "New");
        var offer = AlphaNativeScreen.Offer.parse(assistant, List.of(close, create), 1);
        assertTrue(offer.actions().containsKey(command.control()));
        assertEquals("Visible controls include Close threads, New.", offer.summary());
        assertFalse(AlphaNativeScreen.Offer.parse(assistant, List.of(close), 1).actions().containsKey(command.control()));
        assertNull(AlphaNativeScreen.Offer.parse(wrong, List.of(close, create), 1));
        assertNull(AlphaNativeScreen.Offer.parse(assistant, List.of(nativeAction("assistant", "assistant-chat", "button", "New")), 1));
        assertNull(AlphaNativeScreen.Offer.parse(assistant, List.of(nativeAction("assistant", drawer, "field", "New")), 1));
    }

    @Test public void keepsAnExplicitAssistantDraftLocalWhenTheAppIsUnavailable() {
        try (var activity = Robolectric.buildActivity(Activity.class).setup()) {
            Activity host = activity.get();
            var overlay = callConstructor(AlphaFloatingOverlayController.class, from(Context.class, host));
            View root = callInstanceMethod(overlay, "buildRootHierarchy", from(Context.class, host));
            host.setContentView(root);
            setField(overlay, "rootView", root);
            callInstanceMethod(overlay, "setMode", from(AlphaFloatingOverlayController.Mode.class, AlphaFloatingOverlayController.Mode.SHEET));

            EditText composer = root.findViewById(R.id.alpha_overlay_input);
            View send = root.findViewById(R.id.alpha_overlay_send);
            LinearLayout messages = getField(overlay, "messagesList");
            for (String label : List.of("Message Alpha", "Voice prompt")) {
                int before = messages.getChildCount();
                composer.setText("  Fill " + label + " in the Assistant app with private fixture ");
                assertTrue(send.performClick());
                assertEquals("", composer.getText().toString());
                assertEquals(before + 1, messages.getChildCount());
                assertEquals("Open the Assistant app and ask from there to fill its draft.",
                    ((TextView) messages.getChildAt(before)).getText());
                assertFalse(Boolean.TRUE.equals(getField(overlay, "turnInFlight")));
            }
        }
    }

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
            setField(overlay, "accessibilityHost", new AlphaAccessibilityService());
            overlay.onForegroundWindowChanged("com.example.foreground", "com.example.foreground.MainActivity", false, false);
            shadowOf(Looper.getMainLooper()).idle();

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

            View hide = getField(overlay, "hideSheetControl");
            assertTrue(hide.performClick());
            assertFalse(composer.isShown());
            overlay.expandFromAssist(null, AlphaFloatingOverlayController.PillAction.OPEN, null);
            shadowOf(Looper.getMainLooper()).idle();
            assertTrue(composer.isAttachedToWindow() && composer.isShown());
            assertEquals("Screen hidden", sharing.getText());
            String fallbackLiteral = "Local draft while the app screen is hidden";
            composer.setText("Fill Message Alpha with " + fallbackLiteral);
            assertTrue(send.performClick());
            assertEquals(fallbackLiteral, composer.getText().toString());
            assertEquals(fallbackLiteral, watched.get());
            assertEquals(2, messages.getChildCount());
            assertEquals("Filled Message Alpha.", ((TextView) messages.getChildAt(1)).getText());
            assertFalse(Boolean.TRUE.equals(getField(overlay, "turnInFlight")));

            setField(overlay, "capturedScreen", new AlphaOverlayChatClient.ScreenSnapshot(
                "com.example.foreground", "", null, false, false, "", 0));
            callInstanceMethod(overlay, "updateSeeScreenChip");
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
            var voiceCalls = new ArrayList<String>();
            var permissionDenied = new AtomicBoolean();
            try (var speech = new AlphaOverlayChatClient(host, overlay, (plugin, method, id, options, resolve, reject) -> {
                voiceCalls.add(method);
                switch (method) {
                    case "startRecording" -> {
                        if (permissionDenied.get()) reject.accept("permission-denied", "Microphone permission denied.");
                        else resolve.accept(new JSONObject(Map.of("recordingId", id)));
                    }
                    case "stopRecording" -> resolve.accept(new JSONObject(Map.of("recordingId", id)));
                    case "transcribeLocalRecording" -> recognized.add(resolve);
                }
                return true;
            })) {
                setField(overlay, "chatClient", speech);
                View mic = getField(overlay, "sheetMicButton");
                TextView voiceStatus = getField(overlay, "voiceStatusView");
                String dictation = "Press Voice dictation";
                mic.setEnabled(false);
                composer.setText(dictation);
                assertTrue(send.performClick());
                assertEquals(dictation, composer.getText().toString());
                assertTrue(voiceCalls.isEmpty());

                mic.setEnabled(true);
                permissionDenied.set(true);
                assertTrue(send.performClick());
                shadowOf(Looper.getMainLooper()).idle();
                assertEquals("", composer.getText().toString());
                assertEquals("Microphone permission denied.", voiceStatus.getText());
                assertEquals(List.of("startRecording"), voiceCalls);
                assertEquals(3, messages.getChildCount());

                permissionDenied.set(false);
                composer.setText(dictation);
                assertTrue(send.performClick());
                shadowOf(Looper.getMainLooper()).idle();
                assertEquals("", composer.getText().toString());
                assertEquals("Listening...", voiceStatus.getText());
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

                int nextCall = voiceCalls.size();
                composer.setText(dictation);
                assertTrue(send.performClick());
                composer.setText(dictation);
                assertTrue(send.performClick());
                assertEquals(List.of("startRecording", "stopRecording", "transcribeLocalRecording"),
                    voiceCalls.subList(nextCall, voiceCalls.size()));
                recognized.get(4).accept(new JSONObject(Map.of("text", "Hide Ask Alpha")));
                assertTrue(composer.isShown());
                assertEquals("", composer.getText().toString());

                assertTrue(mic.performClick());
                assertTrue(mic.performClick());
                int afterRecognition = voiceCalls.size();
                recognized.get(5).accept(new JSONObject(Map.of("text", dictation)));
                assertEquals(dictation, composer.getText().toString());
                assertEquals(afterRecognition, voiceCalls.size());
                assertEquals(6, messages.getChildCount());
                assertFalse(Boolean.TRUE.equals(getField(overlay, "turnInFlight")));

                composer.setText("Owner's unsent draft");
                shadowOf(Looper.getMainLooper()).idle();
                String originalVoiceStatus = voiceStatus.getText().toString();
                int originalVoiceCalls = voiceCalls.size();
                overlay.continueVoiceFromHandoff("standalone-assistant");
                shadowOf(Looper.getMainLooper()).idle();
                if (!BuildConfig.ALPHA_CORE_HEADLESS) {
                    assertEquals(originalVoiceStatus, voiceStatus.getText().toString());
                    assertEquals(originalVoiceCalls, voiceCalls.size());
                    assertTrue(composer.isShown());
                    assertEquals("Owner's unsent draft", composer.getText().toString());
                    return;
                }
                assertEquals("Listening...", voiceStatus.getText());
                assertTrue(hide.performClick());
                shadowOf(Looper.getMainLooper()).idle();
                assertFalse(composer.isShown());
                assertEquals(AlphaFloatingOverlayController.Mode.VOICE_ACTIVE, overlay.currentMode());
                assertEquals("Finish recording", talk.getContentDescription());
                assertTrue(talk.performClick());
                assertEquals(7, recognized.size());
                recognized.get(6).accept(new JSONObject(Map.of("text", "Hide Ask Alpha")));
                assertFalse(composer.isShown());
                assertEquals("Owner's unsent draft", composer.getText().toString());
                assertFalse(Boolean.TRUE.equals(getField(overlay, "turnInFlight")));
            }
        }
    }
}
