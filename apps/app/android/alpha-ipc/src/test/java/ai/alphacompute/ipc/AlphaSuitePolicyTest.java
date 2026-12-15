package ai.alphacompute.ipc;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.pm.PackageManager;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.Test;

/** Unit tests for least-privilege package authorization in {@link AlphaSuitePolicy}. */
public final class AlphaSuitePolicyTest {
    // spec/app/notes/voice.md, "The phone transcribes all the audio not yet transcribed, one request at a time, shown or not, until the owner cancels or a transcription fails"
    @Test public void savedNoteRecognizerAdmitsOnlyTheBoundedNativeNotesRequest() {
        String request = "notes-c54c40df-7eb4-4cfe-ad11-6095294b63c2";
        int window = SavedNoteSpeech.MAX_WAV_BYTES;
        assertTrue(SavedNoteSpeech.admits("ai.alphacompute.notes", request, window));
        assertTrue(SavedNoteSpeech.admits("ai.alphacompute.native.notes", request, window));
        assertFalse(SavedNoteSpeech.admits("ai.alphacompute.native.notes.extra", request, window));
        assertFalse(SavedNoteSpeech.admits("ai.alphacompute.native.notes", request, window + 2));
        assertFalse(SavedNoteSpeech.admits("ai.alphacompute.native.notes", "dictation-" + request, window));
        assertFalse(SavedNoteSpeech.admits(null, request, window));
        assertFalse(SavedNoteSpeech.admits("ai.alphacompute.alphaphone", request, window));
        assertFalse(SavedNoteSpeech.admits("ai.alphacompute.wallet", request, window));
        assertFalse(SavedNoteSpeech.admits("ai.alphacompute.notes", "dictation-c54c40df-7eb4-4cfe-ad11-6095294b63c2", window));
        assertFalse(SavedNoteSpeech.admits("ai.alphacompute.notes", request, 44));
        assertFalse(SavedNoteSpeech.admits("ai.alphacompute.notes", request, window - 1));
        assertFalse(SavedNoteSpeech.admits("ai.alphacompute.notes", request, window + 2));
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test public void nativeSettingsCanPublishControlsWithoutAThinAppReviewPolicy() {
        assertNull(ThinNotesObservation.ownerReviewConsequence(null, "settings-os-themes", "button", "Back"));
        assertNull(ThinNotesObservation.ownerReviewConsequence(null, "settings-os-themes", "option", "Tokyo Night"));
        assertNull(ThinNotesObservation.ownerReviewConsequence(null, "settings-os-notifications", "toggle", "Smart bundles"));
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test public void acceptsOnlyPublicWalletSectionsAndPassControls() {
        var policy = AlphaSuitePolicy.defaults();
        var wallet = new ThinNotesObservation.Profile(policy.ruleForView("Wallet"), ThinNotesObservation.APP_ACTION);
        var notes = new ThinNotesObservation.Profile(policy.ruleForView("Notes"), ThinNotesObservation.ACTION);
        var id = "c54c40df-7eb4-4cfe-ad11-6095294b63c2";
        var encoded = """
            {"protocol":"ai.alphacompute.screen.v1","view":"wallet","layer":"wallet-sections","revision":3,
             "controls":[{"role":"tab","label":"Crypto","value":"selected"},
               {"role":"tab","label":"Passes & Cards","id":"%s"}]}
            """.formatted(id);
        var offer = ThinNotesObservation.offer(wallet, encoded);
        assertNotNull(offer);
        assertEquals("Wallet sections", offer.publicTitle());
        assertEquals(List.of(new ThinNotesObservation.Control(null, "tab", "Crypto", null, false, "selected"),
            new ThinNotesObservation.Control(id, "tab", "Passes & Cards", null, false)), offer.controls());
        assertNull(ThinNotesObservation.offer(wallet, encoded.replace("wallet-sections", "wallet-send")));
        assertNull(ThinNotesObservation.offer(wallet, encoded.replace("Passes & Cards", "Recipient")));
        assertNull(ThinNotesObservation.offer(wallet, encoded.replace("selected", "Private balance")));
        assertNull(ThinNotesObservation.offer(wallet, encoded.replace("\"id\":\"" + id + "\"", "\"value\":\"selected\"")));
        assertNull(ThinNotesObservation.offer(notes, encoded.replace("\"view\":\"wallet\"", "\"view\":\"notes\"")));

        var close = "c517197a-b85e-4455-aac4-54aede8fb403";
        var sections = """
            {"protocol":"ai.alphacompute.screen.v1","view":"wallet","layer":"wallet-sections","revision":4,
             "controls":[{"role":"tab","label":"Crypto","id":"%s"},
               {"role":"tab","label":"Passes & Cards","value":"selected"},
               {"role":"button","label":"Add pass","id":"%s"}]}
            """.formatted(id, close);
        assertEquals(new ThinNotesObservation.Control(close, "button", "Add pass", null, false),
            ThinNotesObservation.offer(wallet, sections).controls().get(2));
        assertNull(ThinNotesObservation.offer(wallet, sections.replace("Add pass", "Send")));
        assertNull(ThinNotesObservation.offer(wallet, sections.replace("Add pass", "Receive")));
        assertNull(ThinNotesObservation.offer(wallet, sections.replace(close, id)));
        var crypto = """
            {"protocol":"ai.alphacompute.screen.v1","view":"wallet","layer":"wallet-sections","revision":4,
             "controls":[{"role":"tab","label":"Crypto","value":"selected"},
               {"role":"tab","label":"Passes & Cards","id":"%s"},
               {"role":"button","label":"Receive","id":"%s"}]}
            """.formatted(id, close);
        assertEquals(new ThinNotesObservation.Control(close, "button", "Receive", null, false),
            ThinNotesObservation.offer(wallet, crypto).controls().get(2));
        assertNull(ThinNotesObservation.offer(wallet, crypto.replace("Receive", "Add pass")));
        assertNull(ThinNotesObservation.offer(wallet, crypto.replace(close, id)));
        String issuer = "c54c40df-7eb4-4cfe-ad11-6095294b63c6";
        String subtitle = "c54c40df-7eb4-4cfe-ad11-6095294b63c7";
        var draft = """
            {"protocol":"ai.alphacompute.screen.v1","view":"wallet","layer":"wallet-add-pass","revision":5,
             "controls":[{"role":"button","label":"Close add pass","id":"%s"},
               {"role":"field","label":"Pass title","id":"%s"},{"role":"field","label":"Issuer","id":"%s"},
               {"role":"field","label":"Subtitle","id":"%s"}]}
            """.formatted(close, id, issuer, subtitle);
        var manual = ThinNotesObservation.offer(wallet, draft);
        assertNotNull(manual);
        assertEquals("Add to Passes", manual.publicTitle());
        assertEquals(List.of(new ThinNotesObservation.Control(close, "button", "Close add pass", null, false),
            new ThinNotesObservation.Control(id, "field", "Pass title", null, false),
            new ThinNotesObservation.Control(issuer, "field", "Issuer", null, false),
            new ThinNotesObservation.Control(subtitle, "field", "Subtitle", null, false)), manual.controls());
        var kindId = "c54c40df-7eb4-4cfe-ad11-6095294b63c8";
        var kind = "{\"role\":\"toggle\",\"label\":\"Event ticket\",\"id\":\"" + kindId + "\"}";
        var kindDraft = draft.replace("]}", "," + kind + "]}");
        assertEquals(new ThinNotesObservation.Control(kindId, "toggle", "Event ticket", null, false),
            ThinNotesObservation.offer(wallet, kindDraft).controls().getLast());
        assertNull(ThinNotesObservation.offer(wallet, kindDraft.replace("Event ticket", "Loyalty card")));
        assertNull(ThinNotesObservation.offer(wallet, kindDraft.replace("Event ticket", "Bank link")));
        assertNull(ThinNotesObservation.offer(wallet, kindDraft.replace("\"toggle\"", "\"field\"")));
        assertNull(ThinNotesObservation.offer(wallet, kindDraft.replace("\"Event ticket\"", "\"Event ticket\",\"value\":\"on\"")));
        assertNull(ThinNotesObservation.offer(wallet, kindDraft.replace("wallet-add-pass", "wallet-pass-detail")));
        assertNull(ThinNotesObservation.offer(new ThinNotesObservation.Profile(wallet.app(), ThinNotesObservation.ACTION), kindDraft));
        for (var field : Map.of("Pass title", 120, "Issuer", 100, "Subtitle", 140).entrySet()) {
            assertTrue(ThinNotesObservation.acceptsInput(wallet, manual.layer(), "field", field.getKey(), "A".repeat(field.getValue())));
            assertFalse(ThinNotesObservation.acceptsInput(wallet, manual.layer(), "field", field.getKey(), "A".repeat(field.getValue() + 1)));
            assertFalse(ThinNotesObservation.acceptsInput(wallet, manual.layer(), "field", field.getKey(), "A\nB"));
            assertFalse(ThinNotesObservation.acceptsInput(wallet, manual.layer(), "field", field.getKey(), "   "));
        }
        assertNull(ThinNotesObservation.offer(wallet, draft.replace("Close add pass", "Save pass")));
        assertNull(ThinNotesObservation.offer(wallet, draft.replace("Pass title", "Barcode or member code")));
        assertNull(ThinNotesObservation.offer(wallet, draft.replace("Issuer", "NFC tap payload (optional)")));
        assertNull(ThinNotesObservation.offer(wallet, draft.replace("Subtitle", "Issuer")));
        assertNull(ThinNotesObservation.offer(wallet, draft.replace(subtitle, issuer)));
        assertNull(ThinNotesObservation.offer(wallet, draft.replace("\"label\":\"Subtitle\"", "\"label\":\"Subtitle\",\"value\":\"Private subtitle\"")));
        assertNull(ThinNotesObservation.offer(wallet, draft.replace("\"label\":\"Pass title\"", "\"label\":\"Pass title\",\"value\":\"Private title\"")));
        assertNull(ThinNotesObservation.offer(notes, draft.replace("\"view\":\"wallet\"", "\"view\":\"notes\"")));
        var blank = draft.substring(0, draft.indexOf("\"controls\"")) + "\"controls\":[]}";
        assertEquals(List.of(), ThinNotesObservation.offer(wallet, blank).controls());

        var details = """
            {"protocol":"ai.alphacompute.screen.v1","view":"wallet","layer":"wallet-pass-detail","revision":6,
             "controls":[{"role":"button","label":"Close pass","id":"%s"}]}
            """.formatted(close);
        var selected = ThinNotesObservation.offer(wallet, details);
        assertNotNull(selected);
        assertEquals("Pass details", selected.publicTitle());
        assertEquals(List.of(new ThinNotesObservation.Control(close, "button", "Close pass", null, false)), selected.controls());
        assertNull(ThinNotesObservation.offer(new ThinNotesObservation.Profile(wallet.app(), ThinNotesObservation.ACTION), details));
        assertNull(ThinNotesObservation.offer(wallet, details.replace("Close pass", "Delete pass")));
        assertNull(ThinNotesObservation.offer(wallet, details.replace("\"button\"", "\"field\"")));
        assertNull(ThinNotesObservation.offer(wallet, details.replace("\"id\"", "\"value\"")));
        assertNull(ThinNotesObservation.offer(notes, details.replace("\"view\":\"wallet\"", "\"view\":\"notes\"")));

        var receive = details.replace("wallet-pass-detail", "wallet-receive").replace("Close pass", "Close receive");
        var receiving = ThinNotesObservation.offer(wallet, receive);
        assertNotNull(receiving);
        assertEquals("Receive", receiving.publicTitle());
        assertEquals(List.of(new ThinNotesObservation.Control(close, "button", "Close receive", null, false)), receiving.controls());
        assertNull(ThinNotesObservation.offer(wallet, receive.replace("Close receive", "Copy Ethereum address")));
        assertNull(ThinNotesObservation.offer(wallet, receive.replace("\"id\"", "\"value\"")));
        assertNull(ThinNotesObservation.offer(new ThinNotesObservation.Profile(wallet.app(), ThinNotesObservation.ACTION), receive));

        var transfer = details.replace("wallet-pass-detail", "wallet-transfer-draft").replace("Close pass", "Close transfer draft");
        var drafting = ThinNotesObservation.offer(wallet, transfer);
        assertNotNull(drafting);
        assertEquals("Send", drafting.publicTitle());
        assertEquals(List.of(new ThinNotesObservation.Control(close, "button", "Close transfer draft", null, false)), drafting.controls());
        assertNull(ThinNotesObservation.offer(wallet, transfer.replace("Close transfer draft", "Review")));
        assertNull(ThinNotesObservation.offer(wallet, transfer.replace("\"id\"", "\"value\"")));
        assertNull(ThinNotesObservation.offer(new ThinNotesObservation.Profile(wallet.app(), ThinNotesObservation.ACTION), transfer));
    }

    @Test public void admitsOnlyTheFixedActionsForTheSignedPhotosSelectionAndAlbumChooser() {
        var policy = AlphaSuitePolicy.defaults();
        var photos = new ThinNotesObservation.Profile(policy.ruleForView("Photos"), ThinNotesObservation.APP_ACTION);
        var wrongCarrier = new ThinNotesObservation.Profile(photos.app(), ThinNotesObservation.ACTION);
        var files = new ThinNotesObservation.Profile(policy.ruleForView("Files"), ThinNotesObservation.APP_ACTION);
        String shape = """
            {"protocol":"ai.alphacompute.screen.v1","view":"photos","layer":"%s","revision":6,
             "controls":[{"role":"button","label":"%s","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c1"}]}
            """;
        String selection = shape.formatted("photos-selected-items", "Add to album");
        String picked = selection.replace("}]", """
            },{"role":"button","label":"Cancel selection","id":"21d7c33a-9d67-4247-9ec7-b3ec42cad453"}]
            """.strip());
        String chooser = shape.formatted("photos-add-to-album", "Cancel");
        var source = ThinNotesObservation.offer(photos, picked);
        var destination = ThinNotesObservation.offer(photos, chooser);
        assertNotNull(source);
        assertNotNull(destination);
        assertNotNull(ThinNotesObservation.offer(photos, selection));
        assertEquals(List.of("Add to album", "Cancel selection"), source.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertEquals(List.of("Select items", "Add to album"), List.of(source.publicTitle(), destination.publicTitle()));
        assertTrue(ThinNotesObservation.needsActionFocus(photos, source.layer(), "button", "Add to album"));
        assertTrue(ThinNotesObservation.needsActionFocus(photos, source.layer(), "button", "Cancel selection"));
        assertFalse(ThinNotesObservation.needsActionFocus(wrongCarrier, source.layer(), "button", "Cancel selection"));
        assertTrue(ThinNotesObservation.needsActionFocus(photos, destination.layer(), "button", "Cancel"));
        assertFalse(ThinNotesObservation.needsActionFocus(wrongCarrier, destination.layer(), "button", "Cancel"));
        assertNull(ThinNotesObservation.offer(wrongCarrier, chooser));
        assertNull(ThinNotesObservation.offer(files, chooser.replace("\"photos\"", "\"files\"")));
        assertNull(ThinNotesObservation.offer(photos, chooser.replace("Cancel", "Private album name")));
        assertNull(ThinNotesObservation.offer(photos, chooser.replace("Cancel", "New album")));
        assertNull(ThinNotesObservation.offer(photos, chooser.replace("\"button\"", "\"field\"")));
        assertNull(ThinNotesObservation.offer(photos, picked.replace("Add to album", "Delete")));
        assertNull(ThinNotesObservation.offer(photos, picked.replace("Cancel selection", "Select all")));
        assertNull(ThinNotesObservation.offer(wrongCarrier, picked));
        assertNull(ThinNotesObservation.offer(photos, chooser.replace(",\"id\":\"c54c40df-7eb4-4cfe-ad11-6095294b63c1\"", "")));
    }

    @Test public void admitsBackAttachmentsAndAReviewedDraftOnTheSignedMessagesConversation() {
        var policy = AlphaSuitePolicy.defaults();
        var rule = policy.ruleForView("Messages");
        var messages = new ThinNotesObservation.Profile(rule, ThinNotesObservation.APP_ACTION);
        var wrongCarrier = new ThinNotesObservation.Profile(rule, ThinNotesObservation.ACTION);
        var slack = new ThinNotesObservation.Profile(policy.ruleForView("Slack"), ThinNotesObservation.APP_ACTION);
        String control = """
            {"role":"button","label":"Back","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2"}
            """.strip();
        String layout = """
            {"protocol":"ai.alphacompute.screen.v1","view":"messages","layer":"messages-conversation","revision":8,"controls":[%s]}
            """;
        String field = """
            {"role":"field","label":"Message","consequence":"destructive","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c3"}
            """.strip();
        var offered = ThinNotesObservation.offer(messages, layout.formatted(control));
        assertNotNull(offered);
        assertEquals("Conversation", offered.publicTitle());
        assertEquals(List.of("Back"), offered.controls().stream().map(ThinNotesObservation.Control::label).toList());
        var ordinary = ThinNotesObservation.offer(messages, layout.formatted(control + "," + field));
        assertNotNull(ordinary);
        assertEquals(List.of("Back", "Message"), ordinary.controls().stream().map(ThinNotesObservation.Control::label).toList());
        String attachments = control.replace("Back", "Message attachments").replace("63c2", "63c4");
        String picker = layout.replace("messages-conversation", "messages-attachments")
            .formatted(control.replace("Back", "Close message attachments"));
        var close = ThinNotesObservation.offer(messages, picker);
        assertNotNull(ThinNotesObservation.offer(messages, layout.formatted(String.join(",", control, attachments, field))));
        assertNotNull(close);
        assertEquals("Add to message", close.publicTitle());
        assertEquals(List.of("Close message attachments"), close.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertNull(ThinNotesObservation.offer(messages, layout.formatted(attachments)));
        assertNull(ThinNotesObservation.offer(messages, layout.formatted(attachments + "," + control)));
        assertNull(ThinNotesObservation.offer(messages, picker.replace("Close message attachments", "Add media")));
        assertNull(ThinNotesObservation.offer(messages, picker.replace("Close message attachments", "Camera")));
        assertNull(ThinNotesObservation.offer(messages, picker.replace("Close message attachments", "Close attachments")));
        assertNull(ThinNotesObservation.offer(messages, picker.replace("messages-attachments", "messages-conversation")));
        assertNull(ThinNotesObservation.offer(wrongCarrier, picker));
        assertEquals("destructive", ThinNotesObservation.ownerReviewConsequence(messages, ordinary.layer(), "field", "Message"));
        assertTrue(ThinNotesObservation.needsActionFocus(messages, ordinary.layer(), "field", "Message"));
        assertFalse(ThinNotesObservation.needsActionFocus(wrongCarrier, ordinary.layer(), "field", "Message"));
        assertTrue(ThinNotesObservation.acceptsInput(messages, ordinary.layer(), "field", "Message", "Keep this reply"));
        assertFalse(ThinNotesObservation.acceptsInput(messages, ordinary.layer(), "field", "Message", " "));
        assertFalse(ThinNotesObservation.acceptsInput(messages, ordinary.layer(), "field", "Message", "First\nSecond"));
        var observation = ThinNotesObservation.offer(messages, layout.formatted(""));
        assertNotNull(observation);
        assertTrue(observation.controls().isEmpty());
        assertNull(ThinNotesObservation.offer(wrongCarrier, layout.formatted(control)));
        assertNull(ThinNotesObservation.offer(slack, layout.formatted(control).replace("\"messages\"", "\"slack\"")));
        assertNull(ThinNotesObservation.offer(messages, layout.formatted(control.replace("Back", "Send"))));
        assertNull(ThinNotesObservation.offer(messages, layout.formatted(control.replace("button", "field"))));
        assertNull(ThinNotesObservation.offer(messages, layout.formatted(field.replace("\"consequence\":\"destructive\",", ""))));
        assertNull(ThinNotesObservation.offer(messages, layout.formatted(field.replace("\"role\":\"field\"", "\"role\":\"field\",\"value\":\"Private reply\""))));
        assertNull(ThinNotesObservation.offer(messages, layout.formatted(field.replace("Message", "Text to someone"))));
    }

    @Test public void admitsOnlyUncommittedToAndBackOnTheSignedNewMessageDraft() {
        var rule = AlphaSuitePolicy.defaults().ruleForView("Messages");
        var messages = new ThinNotesObservation.Profile(rule, ThinNotesObservation.APP_ACTION);
        var wrongCarrier = new ThinNotesObservation.Profile(rule, ThinNotesObservation.ACTION);
        String offered = """
            {"protocol":"ai.alphacompute.screen.v1","view":"messages","layer":"messages-new","revision":8,"controls":[
              {"role":"button","label":"Back","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2"},
              {"role":"field","label":"To","id":"21d7c33a-9d67-4247-9ec7-b3ec42cad453"}]}
            """;
        var draft = ThinNotesObservation.offer(messages, offered);
        assertNotNull(draft);
        assertEquals("New message", draft.publicTitle());
        assertEquals(List.of("Back", "To"), draft.controls().stream().map(ThinNotesObservation.Control::label).toList());
        String opener = """
            {"protocol":"ai.alphacompute.screen.v1","view":"messages","layer":"messages-list","revision":8,"controls":[
              {"role":"button","label":"New message","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2"}]}
            """;
        assertNotNull(ThinNotesObservation.offer(messages, opener));
        assertNull(ThinNotesObservation.offer(messages, opener.replace("messages-list", "messages-search")));
        assertNull(ThinNotesObservation.offer(wrongCarrier, offered));
        assertNull(ThinNotesObservation.offer(messages, offered.replace("Back", "Send")));
        assertNull(ThinNotesObservation.offer(messages, offered.replace("To", "Message")));
        assertNull(ThinNotesObservation.offer(messages, offered.replace("\"label\":\"To\"", "\"label\":\"To\",\"value\":\"private recipient\"")));
        assertTrue(ThinNotesObservation.acceptsInput(messages, "messages-new", "field", "To", "415-555-0139"));
        for (String input : List.of("4155550139,4155550140", "4155550139;", "4155550139\n", "x".repeat(231))) {
            assertFalse(ThinNotesObservation.acceptsInput(messages, "messages-new", "field", "To", input));
        }
    }

    @Test public void reviewsOnlyTheUnaddressedSignedNewMessageBody() {
        var rule = AlphaSuitePolicy.defaults().ruleForView("Messages");
        var messages = new ThinNotesObservation.Profile(rule, ThinNotesObservation.APP_ACTION);
        var wrongCarrier = new ThinNotesObservation.Profile(rule, ThinNotesObservation.ACTION);
        String offered = """
            {"protocol":"ai.alphacompute.screen.v1","view":"messages","layer":"messages-new","revision":8,"controls":[
              {"role":"button","label":"Back","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c1"},
              {"role":"field","label":"To","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2"},
              {"role":"field","label":"Message","consequence":"destructive","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c3"}]}
            """;
        var draft = ThinNotesObservation.offer(messages, offered);
        assertNotNull(draft);
        assertEquals(List.of("Back", "To", "Message"), draft.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertNull(ThinNotesObservation.offer(wrongCarrier, offered));
        assertNull(ThinNotesObservation.offer(messages, offered.replace("\"consequence\":\"destructive\",", "")));
        assertNull(ThinNotesObservation.offer(messages, offered.replace("\"label\":\"Message\"", "\"label\":\"Message\",\"value\":\"private draft\"")));
        assertNull(ThinNotesObservation.offer(messages, offered.replace("Back", "Send")));
        assertEquals("destructive", ThinNotesObservation.ownerReviewConsequence(messages, draft.layer(), "field", "Message"));
        assertNull(ThinNotesObservation.ownerReviewConsequence(messages, draft.layer(), "field", "To"));
        assertTrue(ThinNotesObservation.savesNewMessageBody(messages, draft.layer(), "field", "Message"));
        assertFalse(ThinNotesObservation.savesNewMessageBody(wrongCarrier, draft.layer(), "field", "Message"));
        assertFalse(ThinNotesObservation.needsActionFocus(messages, draft.layer(), "field", "Message"));
        assertTrue(ThinNotesObservation.acceptsInput(messages, draft.layer(), "field", "Message", "Keep this unsent"));
        assertFalse(ThinNotesObservation.acceptsInput(messages, draft.layer(), "field", "Message", "  "));
        assertFalse(ThinNotesObservation.acceptsInput(messages, draft.layer(), "field", "Message", "Do not split\nthis draft"));
    }

    @Test public void pagesOnlyTheSignedNewMessageContacts() {
        var rule = AlphaSuitePolicy.defaults().ruleForView("Messages");
        var messages = new ThinNotesObservation.Profile(rule, ThinNotesObservation.APP_ACTION);
        var wrongCarrier = new ThinNotesObservation.Profile(rule, ThinNotesObservation.ACTION);
        String offered = """
            {"protocol":"ai.alphacompute.screen.v1","view":"messages","layer":"messages-new","revision":8,"controls":[
              {"role":"button","label":"Back","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c1"},
              {"role":"field","label":"To","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2"},
              {"role":"button","label":"More contacts","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c3"},
              {"role":"field","label":"Message","consequence":"destructive","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c4"}]}
            """;
        var draft = ThinNotesObservation.offer(messages, offered);
        assertNotNull(draft);
        assertEquals(List.of("Back", "To", "More contacts", "Message"), draft.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertNull(ThinNotesObservation.offer(wrongCarrier, offered));
        assertNull(ThinNotesObservation.offer(messages, offered.replace("More contacts", "Private contact name")));
        assertNull(ThinNotesObservation.offer(messages, offered.replace("More contacts", "Allow Contacts access")));
        assertNull(ThinNotesObservation.offer(messages, offered.replace("\"label\":\"More contacts\"", "\"label\":\"More contacts\",\"value\":\"private cursor\"")));
        assertTrue(ThinNotesObservation.loadsMoreMessageContacts(messages, draft.layer(), "button", "More contacts"));
        assertFalse(ThinNotesObservation.needsActionFocus(messages, draft.layer(), "button", "More contacts"));
        assertFalse(ThinNotesObservation.loadsMoreMessageContacts(messages, "messages-list", "button", "More contacts"));
        assertFalse(ThinNotesObservation.loadsMoreMessageContacts(wrongCarrier, draft.layer(), "button", "More contacts"));
    }

    @Test public void admitsOnlyPublicControlsAndTheOlderReadOnTheSignedMessagesList() {
        var rule = AlphaSuitePolicy.defaults().ruleForView("Messages");
        var messages = new ThinNotesObservation.Profile(rule, ThinNotesObservation.APP_ACTION);
        var wrongCarrier = new ThinNotesObservation.Profile(rule, ThinNotesObservation.ACTION);
        String offered = """
            {"protocol":"ai.alphacompute.screen.v1","view":"messages","layer":"messages-list","revision":8,"controls":[
              {"role":"button","label":"Search messages","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c1"},
              {"role":"button","label":"New message","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2"},
              {"role":"button","label":"Older conversations","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c3"}]}
            """;
        var list = ThinNotesObservation.offer(messages, offered);
        assertNotNull(list);
        assertEquals("Messages", list.publicTitle());
        assertEquals(List.of("Search messages", "New message", "Older conversations"), list.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertNull(ThinNotesObservation.offer(wrongCarrier, offered));
        assertNull(ThinNotesObservation.offer(messages, offered.replace("messages-list", "messages-search").replace("New message", "Back to messages")));
        assertNull(ThinNotesObservation.offer(messages, offered.replace("Older conversations", "Private conversation")));
        assertNull(ThinNotesObservation.offer(messages, offered.replace("\"label\":\"Older conversations\"", "\"label\":\"Older conversations\",\"value\":\"private cursor\"")));
        assertTrue(ThinNotesObservation.loadsOlderConversations(messages, list.layer(), "button", "Older conversations"));
        assertFalse(ThinNotesObservation.needsActionFocus(messages, list.layer(), "button", "Older conversations"));
        assertFalse(ThinNotesObservation.loadsOlderConversations(wrongCarrier, list.layer(), "button", "Older conversations"));
        assertFalse(ThinNotesObservation.loadsOlderConversations(messages, list.layer(), "field", "Older conversations"));
    }

    @Test public void admitsPublicSearchControlsWithoutTheCurrentMessagesQuery() {
        var rule = AlphaSuitePolicy.defaults().ruleForView("Messages");
        var messages = new ThinNotesObservation.Profile(rule, ThinNotesObservation.APP_ACTION);
        var wrongCarrier = new ThinNotesObservation.Profile(rule, ThinNotesObservation.ACTION);
        String offered = """
            {"protocol":"ai.alphacompute.screen.v1","view":"messages","layer":"messages-search","revision":8,"controls":[
              {"role":"button","label":"Back to messages","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c1"},
              {"role":"field","label":"Search conversations","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2"},
              {"role":"button","label":"Clear search","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c3"}]}
            """;
        var search = ThinNotesObservation.offer(messages, offered);
        assertNotNull(search);
        assertEquals("Search conversations", search.publicTitle());
        assertEquals(List.of("Back to messages", "Search conversations", "Clear search"), search.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertNull(ThinNotesObservation.offer(wrongCarrier, offered));
        assertNull(ThinNotesObservation.offer(messages, offered.replace("messages-search", "messages-list")));
        assertNull(ThinNotesObservation.offer(messages, offered.replace("\"label\":\"Search conversations\"", "\"label\":\"Search conversations\",\"value\":\"private query\"")));
        assertNull(ThinNotesObservation.offer(messages, offered.replace("Clear search", "Private result")));
        assertTrue(ThinNotesObservation.clearsMessagesSearch(messages, search.layer(), "button", "Clear search"));
        assertFalse(ThinNotesObservation.needsActionFocus(messages, search.layer(), "button", "Clear search"));
        assertFalse(ThinNotesObservation.clearsMessagesSearch(wrongCarrier, search.layer(), "button", "Clear search"));
        assertFalse(ThinNotesObservation.clearsMessagesSearch(messages, search.layer(), "field", "Clear search"));
    }

    @Test public void retriesOnlyTheSignedMessagesListOrSearchRead() {
        var rule = AlphaSuitePolicy.defaults().ruleForView("Messages");
        var messages = new ThinNotesObservation.Profile(rule, ThinNotesObservation.APP_ACTION);
        var wrongCarrier = new ThinNotesObservation.Profile(rule, ThinNotesObservation.ACTION);
        String offered = """
            {"protocol":"ai.alphacompute.screen.v1","view":"messages","layer":"%s","revision":8,"controls":[
              {"role":"button","label":"Retry","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c1"}]}
            """;
        for (String layer : List.of("messages-list", "messages-search")) {
            String retry = offered.formatted(layer);
            assertNotNull(ThinNotesObservation.offer(messages, retry));
            assertNull(ThinNotesObservation.offer(wrongCarrier, retry));
            assertNull(ThinNotesObservation.offer(messages, retry.replace("\"button\"", "\"field\"")));
            assertNull(ThinNotesObservation.offer(messages, retry.replace("\"label\":\"Retry\"", "\"label\":\"Retry\",\"value\":\"private query\"")));
            assertTrue(ThinNotesObservation.retriesMessagesThreads(messages, layer, "button", "Retry"));
            assertFalse(ThinNotesObservation.needsActionFocus(messages, layer, "button", "Retry"));
            assertFalse(ThinNotesObservation.retriesMessagesThreads(wrongCarrier, layer, "button", "Retry"));
        }
        assertNull(ThinNotesObservation.offer(messages, offered.formatted("messages-new")));
        assertFalse(ThinNotesObservation.retriesMessagesThreads(messages, "messages-new", "button", "Retry"));
    }

    @Test public void admitsOnlyTheFixedTelegramChatSearchControls() {
        var policy = AlphaSuitePolicy.defaults();
        var telegram = new ThinNotesObservation.Profile(policy.ruleForView("Telegram"), ThinNotesObservation.APP_ACTION);
        var wrongCarrier = new ThinNotesObservation.Profile(telegram.app(), ThinNotesObservation.ACTION);
        var slack = new ThinNotesObservation.Profile(policy.ruleForView("Slack"), ThinNotesObservation.APP_ACTION);
        String compose = """
            {"protocol":"ai.alphacompute.screen.v1","view":"telegram","layer":"telegram-composer","revision":8,"controls":[
             {"role":"button","label":"Back to chats","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c1"},
             {"role":"button","label":"Chat options","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2"},
             {"role":"field","label":"Message","consequence":"destructive","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c3"}]}
            """;
        String single = """
            {"protocol":"ai.alphacompute.screen.v1","view":"telegram","layer":"%s","revision":8,"controls":[
             {"role":"button","label":"%s","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c1"}]}
            """;
        String search = """
            {"protocol":"ai.alphacompute.screen.v1","view":"telegram","layer":"telegram-chat-search","revision":8,"controls":[
             {"role":"field","label":"Search in chat","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c1"},
             {"role":"button","label":"Close chat search","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2"}]}
            """;
        var composer = ThinNotesObservation.offer(telegram, compose);
        var chat = ThinNotesObservation.offer(telegram, single.formatted("telegram-chat", "Chat options"));
        var menu = ThinNotesObservation.offer(telegram, single.formatted("telegram-chat-options", "Search in chat"));
        var field = ThinNotesObservation.offer(telegram, search);
        assertNotNull(composer);
        assertNotNull(chat);
        assertNotNull(menu);
        assertNotNull(field);
        assertEquals(List.of("Chat", "Chat options", "Search in chat"), List.of(chat.publicTitle(), menu.publicTitle(), field.publicTitle()));
        assertTrue(ThinNotesObservation.needsActionFocus(telegram, composer.layer(), "button", "Chat options"));
        assertTrue(ThinNotesObservation.needsActionFocus(telegram, menu.layer(), "button", "Search in chat"));
        assertFalse(ThinNotesObservation.needsActionFocus(wrongCarrier, menu.layer(), "button", "Search in chat"));
        assertFalse(ThinNotesObservation.needsActionFocus(telegram, field.layer(), "field", "Search in chat"));
        assertTrue(ThinNotesObservation.acceptsInput(telegram, field.layer(), "field", "Search in chat", "her plans"));
        assertFalse(ThinNotesObservation.acceptsInput(telegram, field.layer(), "field", "Search in chat", "two\nlines"));
        assertNull(ThinNotesObservation.offer(wrongCarrier, search));
        assertNull(ThinNotesObservation.offer(slack, search.replace("\"telegram\"", "\"slack\"")));
        assertNull(ThinNotesObservation.offer(telegram, compose.replace("Chat options", "Mute chat")));
        assertNull(ThinNotesObservation.offer(telegram, search.replace("Close chat search", "Send")));
        assertNull(ThinNotesObservation.offer(telegram, search.replace("\"field\"", "\"button\"")));
        String clear = "{\"role\":\"button\",\"label\":\"Clear chat search\",\"id\":\"c54c40df-7eb4-4cfe-ad11-6095294b63c3\"}";
        String close = "{\"role\":\"button\",\"label\":\"Close chat search\"";
        String withClear = search.replace(close, clear + "," + close);
        var filledSearch = ThinNotesObservation.offer(telegram, withClear);
        assertNotNull(filledSearch);
        assertEquals(List.of("Search in chat", "Clear chat search", "Close chat search"),
            filledSearch.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertNull(ThinNotesObservation.offer(wrongCarrier, withClear));
        assertNull(ThinNotesObservation.offer(telegram, withClear.replace(clear, clear.replace("\"button\"", "\"field\""))));
        assertNull(ThinNotesObservation.offer(telegram, withClear.replace("Clear chat search", "Close chat search")));
        assertNull(ThinNotesObservation.offer(telegram, search.replace("Close chat search", "Clear chat search")));
        assertNull(ThinNotesObservation.offer(telegram, single.formatted("telegram-chat-options", "Clear chat search")));
        assertNull(ThinNotesObservation.offer(telegram, single.formatted("telegram-chat-options", "Mute chat")));
        assertNull(ThinNotesObservation.offer(telegram, single.formatted("telegram-chat-filters", "Chat options")));
    }

    @Test public void admitsTelegramListSearchWithItsPublicFilters() {
        var policy = AlphaSuitePolicy.defaults();
        var telegram = new ThinNotesObservation.Profile(policy.ruleForView("Telegram"), ThinNotesObservation.APP_ACTION);
        var wrongCarrier = new ThinNotesObservation.Profile(telegram.app(), ThinNotesObservation.ACTION);
        String wire = """
            {"protocol":"ai.alphacompute.screen.v1","view":"telegram","layer":"telegram-chat-filters","revision":8,"controls":[
             {"role":"field","label":"Search Telegram","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c1"},
             {"role":"button","label":"Clear search","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2"},
             {"role":"tab","label":"All"},{"role":"tab","label":"Unread","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c3"}]}
            """;
        var offer = ThinNotesObservation.offer(telegram, wire);
        assertNotNull(offer);
        assertEquals(List.of("Search Telegram", "Clear search", "All", "Unread"), offer.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertTrue(ThinNotesObservation.readsTelegramList(telegram, offer.layer(), "field", "Search Telegram"));
        assertTrue(ThinNotesObservation.readsTelegramList(telegram, offer.layer(), "button", "Clear search"));
        String paged = wire.replace("Clear search", "Load more");
        assertNotNull(ThinNotesObservation.offer(telegram, paged));
        String options = paged.replace("{\"role\":\"tab\",\"label\":\"All\"}", """
            {"role":"button","label":"Telegram options","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c4"},
            {"role":"button","label":"New chat","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c5"},
            {"role":"tab","label":"Personal"},{"role":"tab","label":"Groups"},{"role":"tab","label":"Channels"},
            {"role":"tab","label":"All"}
            """);
        var list = ThinNotesObservation.offer(telegram, options);
        assertNotNull(list);
        assertEquals(9, list.controls().size());
        assertNull(ThinNotesObservation.offer(wrongCarrier, options));
        assertNull(ThinNotesObservation.offer(telegram, options.replace("Load more", "Clear search")));
        assertNull(ThinNotesObservation.offer(telegram, options.replace("New chat", "Telegram options")));
        assertNull(ThinNotesObservation.offer(telegram, options.replace("Telegram options", "Sign out")));
        assertNull(ThinNotesObservation.offer(telegram, options.replace("\"Telegram options\"", "\"Telegram options\",\"disabled\":true")));
        assertNull(ThinNotesObservation.offer(telegram, options.replace("\"Telegram options\"", "\"Telegram options\",\"value\":\"private\"")));
        String menu = """
            {"protocol":"ai.alphacompute.screen.v1","view":"telegram","layer":"telegram-options","revision":9,"controls":[]}
            """;
        var shown = ThinNotesObservation.offer(telegram, menu);
        assertNotNull(shown);
        assertTrue(shown.controls().isEmpty());
        assertEquals("Telegram options", shown.publicTitle());
        assertNull(ThinNotesObservation.offer(wrongCarrier, menu));
        assertNull(ThinNotesObservation.offer(telegram, options.replace("telegram-chat-filters", "telegram-options")));
        assertTrue(ThinNotesObservation.readsTelegramList(telegram, offer.layer(), "button", "Load more"));
        assertNull(ThinNotesObservation.offer(wrongCarrier, paged));
        assertNull(ThinNotesObservation.offer(telegram, paged.replace("telegram-chat-filters", "telegram-chat")));
        assertNull(ThinNotesObservation.offer(telegram, paged.replace("\"role\":\"button\"", "\"role\":\"field\"")));
        assertFalse(ThinNotesObservation.acceptsInput(telegram, offer.layer(), "field", "Search Telegram", "first\nsecond"));
        assertNull(ThinNotesObservation.offer(wrongCarrier, wire));
        assertNull(ThinNotesObservation.offer(telegram, wire.replace("telegram-chat-filters", "telegram-chat-search")));
        assertNull(ThinNotesObservation.offer(telegram, wire.replace("Unread", "Private folder")));
        assertNull(ThinNotesObservation.offer(telegram, wire.replace("\"label\":\"Search Telegram\"", "\"label\":\"Search Telegram\",\"value\":\"private query\"")));
        assertNull(ThinNotesObservation.offer(telegram, wire.replace("\"role\":\"button\"", "\"role\":\"field\"")));
    }

    @Test public void admitsOnlyTheSignedTelegramNewChatDraftAndClose() {
        var policy = AlphaSuitePolicy.defaults();
        var telegram = new ThinNotesObservation.Profile(policy.ruleForView("Telegram"), ThinNotesObservation.APP_ACTION);
        var wrongCarrier = new ThinNotesObservation.Profile(telegram.app(), ThinNotesObservation.ACTION);
        String opener = """
            {"protocol":"ai.alphacompute.screen.v1","view":"telegram","layer":"telegram-chat-filters","revision":8,"controls":[
             {"role":"button","label":"New chat","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c1"}]}
            """;
        String sheet = """
            {"protocol":"ai.alphacompute.screen.v1","view":"telegram","layer":"telegram-new-chat","revision":9,"controls":[
             {"role":"button","label":"Close new chat","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2"},
             {"role":"field","label":"Username or phone number","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c3"}]}
            """;
        assertNotNull(ThinNotesObservation.offer(telegram, opener));
        var offered = ThinNotesObservation.offer(telegram, sheet);
        assertNotNull(offered);
        assertEquals("New chat", offered.publicTitle());
        assertTrue(ThinNotesObservation.acceptsInput(telegram, offered.layer(), "field", "Username or phone number", "+1 415 555 0102"));
        assertFalse(ThinNotesObservation.acceptsInput(telegram, offered.layer(), "field", "Username or phone number", "first\nsecond"));
        assertNull(ThinNotesObservation.offer(wrongCarrier, sheet));
        assertNull(ThinNotesObservation.offer(telegram, opener.replace("telegram-chat-filters", "telegram-chat")));
        assertNull(ThinNotesObservation.offer(telegram, sheet.replace("Close new chat", "Open")));
        assertNull(ThinNotesObservation.offer(telegram, sheet.replace("Username or phone number", "Password")));
        assertNull(ThinNotesObservation.offer(telegram, sheet.replace("\"label\":\"Username or phone number\"", "\"label\":\"Username or phone number\",\"value\":\"+1 415 555 0102\"")));
    }

    @Test public void admitsOnlyTheSignedTelegramProfileClose() {
        var telegram = new ThinNotesObservation.Profile(AlphaSuitePolicy.defaults().ruleForView("Telegram"), ThinNotesObservation.APP_ACTION);
        var wrongCarrier = new ThinNotesObservation.Profile(telegram.app(), ThinNotesObservation.ACTION);
        String offered = """
            {"protocol":"ai.alphacompute.screen.v1","view":"telegram","layer":"telegram-profile","revision":12,"controls":[
            {"role":"button","label":"Close profile","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c1"}]}
            """;
        var offer = ThinNotesObservation.offer(telegram, offered);
        assertNotNull(offer);
        assertEquals("Profile", offer.publicTitle());
        assertEquals(List.of("Close profile"), offer.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertNull(ThinNotesObservation.offer(wrongCarrier, offered));
        assertNull(ThinNotesObservation.offer(telegram, offered.replace("telegram-profile", "telegram-chat")));
        assertNull(ThinNotesObservation.offer(telegram, offered.replace("Close profile", "Mute notifications")));
        assertNull(ThinNotesObservation.offer(telegram, offered.replace("\"role\":\"button\"", "\"role\":\"field\"")));
    }

    @Test public void admitsOnlyTheSignedTelegramFileClose() {
        var telegram = new ThinNotesObservation.Profile(AlphaSuitePolicy.defaults().ruleForView("Telegram"), ThinNotesObservation.APP_ACTION);
        var wrongCarrier = new ThinNotesObservation.Profile(telegram.app(), ThinNotesObservation.ACTION);
        String offered = """
            {"protocol":"ai.alphacompute.screen.v1","view":"telegram","layer":"telegram-file","revision":12,"controls":[
            {"role":"button","label":"Close file","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c1"}]}
            """;
        var offer = ThinNotesObservation.offer(telegram, offered);
        assertNotNull(offer);
        assertEquals("File", offer.publicTitle());
        assertEquals(List.of("Close file"), offer.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertNull(ThinNotesObservation.offer(wrongCarrier, offered));
        assertNull(ThinNotesObservation.offer(telegram, offered.replace("telegram-file", "telegram-chat")));
        assertNull(ThinNotesObservation.offer(telegram, offered.replace("Close file", "Save copy")));
        assertNull(ThinNotesObservation.offer(telegram, offered.replace("Close file", "Retry")));
    }

    // spec/app/workflows/automations.md, "Story: Create or edit an automation on a schedule"
    @Test public void admitsOnlyTheSignedAutomationOpenerAndReviewedDraft() {
        var workflows = ThinNotesObservation.profileFor("ai.alphacompute.workflows", AlphaSuitePolicy.THIN_ACTIVITY);
        var wrongCarrier = new ThinNotesObservation.Profile(workflows.app(), ThinNotesObservation.ACTION);
        String opener = """
            {"protocol":"ai.alphacompute.screen.v1","view":"workflows","layer":"workflows-add","revision":1,"controls":[
              {"role":"button","label":"Automation","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c1"}]}
            """;
        assertNotNull(ThinNotesObservation.offer(workflows, opener));
        assertNotNull(ThinNotesObservation.offer(workflows, opener.replace("workflows-add", "workflows-add-more")));
        assertNull(ThinNotesObservation.offer(wrongCarrier, opener));
        assertNull(ThinNotesObservation.offer(workflows, opener.replace("workflows-add", "workflows-list")));
        assertNull(ThinNotesObservation.offer(workflows, opener.replace("button", "field")));
        assertNull(ThinNotesObservation.offer(workflows, opener.replace("\"id\"", "\"disabled\":true,\"id\"")));
        String draft = """
            {"protocol":"ai.alphacompute.screen.v1","view":"workflows","layer":"workflows-automation-draft","revision":2,"controls":[
              {"role":"field","label":"Time","consequence":"destructive","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2"},
              {"role":"field","label":"Name","consequence":"destructive","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c3"},
              {"role":"field","label":"Instructions","consequence":"destructive","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c4"},
              {"role":"button","label":"Cancel","consequence":"destructive","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c5"}]}
            """;
        var offer = ThinNotesObservation.offer(workflows, draft);
        assertNotNull(offer);
        assertEquals("New automation", offer.publicTitle());
        var layer = offer.layer();
        for (var control : offer.controls()) {
            assertEquals("destructive", ThinNotesObservation.ownerReviewConsequence(workflows, layer, control.role(), control.label()));
            assertNull(ThinNotesObservation.offer(workflows, draft.replace(",\"id\":\"" + control.id() + "\"", "")));
        }
        assertNull(ThinNotesObservation.offer(wrongCarrier, draft));
        assertNull(ThinNotesObservation.offer(workflows, draft.replace(layer, "workflows-step-draft")));
        assertNull(ThinNotesObservation.offer(workflows, draft.replace("63c5", "63c2")));
        assertNull(ThinNotesObservation.offer(workflows, draft.replace("button", "field")));
        assertNull(ThinNotesObservation.offer(workflows, draft.replace("destructive", "outward")));
        assertNull(ThinNotesObservation.offer(workflows, draft.replace("\"consequence\":\"destructive\",", "")));
        assertNull(ThinNotesObservation.offer(workflows, draft.replace("\"Name\"", "\"Name\",\"value\":\"private\"")));
        for (String label : List.of("Review", "Save", "Run now", "Schedule")) {
            assertNull(ThinNotesObservation.offer(workflows, draft.replace("Cancel", label)));
        }
        assertTrue(ThinNotesObservation.acceptsInput(workflows, layer, "field", "Name", ""));
        assertTrue(ThinNotesObservation.acceptsInput(workflows, layer, "field", "Name", "a".repeat(80)));
        assertFalse(ThinNotesObservation.acceptsInput(workflows, layer, "field", "Name", "a".repeat(81)));
        assertFalse(ThinNotesObservation.acceptsInput(workflows, layer, "field", "Name", "a\nb"));
        assertTrue(ThinNotesObservation.acceptsInput(workflows, layer, "field", "Instructions", "\n\t" + "a".repeat(1_998)));
        assertFalse(ThinNotesObservation.acceptsInput(workflows, layer, "field", "Instructions", "a".repeat(2_001)));
        assertTrue(ThinNotesObservation.acceptsInput(workflows, layer, "field", "Time", "23:59"));
        for (String value : List.of("24:00", "09:60", "9:00", "09:30 AM", "")) {
            assertFalse(ThinNotesObservation.acceptsInput(workflows, layer, "field", "Time", value));
        }
        assertFalse(ThinNotesObservation.acceptsInput(wrongCarrier, layer, "field", "Name", "Wake up"));
        assertFalse(ThinNotesObservation.acceptsInput(workflows, layer, "button", "Cancel", ""));
    }

    @Test public void admitsOnlyTheSignedWorkflowsClockOpenDraftAndClose() {
        var workflows = new ThinNotesObservation.Profile(AlphaSuitePolicy.defaults().ruleForView("Workflows"), ThinNotesObservation.APP_ACTION);
        var wrongCarrier = new ThinNotesObservation.Profile(workflows.app(), ThinNotesObservation.ACTION);
        String offered = """
            {"protocol":"ai.alphacompute.screen.v1","view":"workflows","layer":"workflows-clock-alarms","revision":12,"controls":[
            {"role":"button","label":"Close Clock","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c1"}]}
            """;
        var offer = ThinNotesObservation.offer(workflows, offered);
        assertNotNull(offer);
        assertEquals("Clock alarms", offer.publicTitle());
        assertEquals(List.of("Close Clock"), offer.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertNull(ThinNotesObservation.offer(wrongCarrier, offered));
        assertNull(ThinNotesObservation.offer(workflows, offered.replace("workflows-clock-alarms", "workflows-add")));
        assertNull(ThinNotesObservation.offer(workflows, offered.replace("Close Clock", "Confirm Clock request")));
        assertNull(ThinNotesObservation.offer(workflows, offered.replace("\"role\":\"button\"", "\"role\":\"field\"")));
        String opener = offered.replace("workflows-clock-alarms", "workflows-add").replace("Close Clock", "Clock alarms");
        assertEquals("Add to Workflows", ThinNotesObservation.offer(workflows, opener).publicTitle());
        assertNotNull(ThinNotesObservation.offer(workflows, opener.replace("workflows-add", "workflows-add-more")));
        assertNull(ThinNotesObservation.offer(wrongCarrier, opener));
        assertNull(ThinNotesObservation.offer(workflows, opener.replace("workflows-add", "workflows-list")));
        assertNull(ThinNotesObservation.offer(workflows, opener.replace("\"role\":\"button\"", "\"role\":\"field\"")));
        assertNull(ThinNotesObservation.offer(workflows, opener.replace("\"label\":\"Clock alarms\"", "\"label\":\"Clock alarms\",\"value\":\"Private draft\"")));
        assertNull(ThinNotesObservation.offer(workflows, opener.replace("\"label\":\"Clock alarms\"", "\"label\":\"Clock alarms\",\"disabled\":true")));
        String draft = """
            {"protocol":"ai.alphacompute.screen.v1","view":"workflows","layer":"workflows-clock-alarms","revision":13,"controls":[
            {"role":"button","label":"Close Clock","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c1"},
            {"role":"field","label":"Alarm time","id":"bdeca617-7afb-4242-905f-ca38754fbceb"},
            {"role":"field","label":"Alarm label","id":"08b34ed9-4c53-41d5-b268-f860677f0bb8"}]}
            """;
        var draftOffer = ThinNotesObservation.offer(workflows, draft);
        assertNotNull(draftOffer);
        assertEquals(List.of("Close Clock", "Alarm time", "Alarm label"), draftOffer.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertTrue(draftOffer.controls().stream().allMatch((control) -> control.value() == null));
        assertNull(ThinNotesObservation.offer(wrongCarrier, draft));
        assertNull(ThinNotesObservation.offer(workflows, draft.replace("workflows-clock-alarms", "workflows-add")));
        assertNull(ThinNotesObservation.offer(workflows, draft.replace("Alarm label", "Review Clock request")));
        assertNull(ThinNotesObservation.offer(workflows, draft.replace("\"label\":\"Alarm label\"", "\"label\":\"Alarm label\",\"value\":\"Private draft\"")));
        assertTrue(ThinNotesObservation.acceptsInput(workflows, offer.layer(), "field", "Alarm time", "06:35"));
        assertFalse(ThinNotesObservation.acceptsInput(workflows, offer.layer(), "field", "Alarm time", "24:00"));
        assertTrue(ThinNotesObservation.acceptsInput(workflows, offer.layer(), "field", "Alarm label", "Morning focus"));
        assertFalse(ThinNotesObservation.acceptsInput(workflows, offer.layer(), "field", "Alarm label", "two\nlines"));
        assertFalse(ThinNotesObservation.acceptsInput(workflows, offer.layer(), "field", "Alarm label", "x".repeat(201)));
        assertFalse(ThinNotesObservation.acceptsInput(wrongCarrier, offer.layer(), "field", "Alarm label", "Morning focus"));
        var repeatDays = List.of("Repeat on Mon", "Repeat on Tue", "Repeat on Wed", "Repeat on Thu",
            "Repeat on Fri", "Repeat on Sat", "Repeat on Sun");
        var repeatControls = new ArrayList<String>();
        for (int index = 0; index < repeatDays.size(); index++) {
            repeatControls.add("""
                {"role":"toggle","label":"%s","id":"c54c40df-7eb4-4cfe-ad11-6095294b63d%d","value":"%s"}
                """.formatted(repeatDays.get(index), index, index == 0 ? "on" : "off"));
        }
        String repeatDraft = draft.replace("}]}", "}," + String.join(",", repeatControls) + "]}");
        var repeatOffer = ThinNotesObservation.offer(workflows, repeatDraft);
        assertNotNull(repeatOffer);
        var mountedDays = repeatOffer.controls().subList(3, 10);
        assertEquals(repeatDays, mountedDays.stream().map(ThinNotesObservation.Control::label).toList());
        assertEquals(List.of("on", "off", "off", "off", "off", "off", "off"),
            mountedDays.stream().map(ThinNotesObservation.Control::value).toList());
        String dayOnly = offered.replace("Close Clock", "Repeat on Mon").replace("\"button\"", "\"toggle\"");
        assertNull(ThinNotesObservation.offer(workflows, dayOnly).controls().get(0).value());
        String scrolledDraft = repeatDraft.replace(
            "{\"role\":\"button\",\"label\":\"Close Clock\",\"id\":\"c54c40df-7eb4-4cfe-ad11-6095294b63c1\"},", "");
        assertEquals(9, ThinNotesObservation.offer(workflows, scrolledDraft).controls().size());
        assertNull(ThinNotesObservation.offer(wrongCarrier, repeatDraft));
        assertNull(ThinNotesObservation.offer(workflows, dayOnly.replace("workflows-clock-alarms", "workflows-add")));
        assertNull(ThinNotesObservation.offer(workflows, repeatDraft.replace("Repeat on Sun", "Repeat on Mon")));
        assertNull(ThinNotesObservation.offer(workflows, repeatDraft.replace("Repeat on Sun", "Repeat on Someday")));
        assertNull(ThinNotesObservation.offer(workflows, dayOnly.replace("\"toggle\"", "\"button\"")));
        assertNull(ThinNotesObservation.offer(workflows, repeatDraft.replace("\"value\":\"on\"", "\"value\":\"Private draft\"")));
        assertNull(ThinNotesObservation.offer(workflows, repeatDraft.replace("\"value\":\"on\"", "\"value\":true")));
        assertNull(ThinNotesObservation.offer(workflows, repeatDraft.replace("\"value\":\"on\"", "\"value\":\"on\",\"consequence\":\"outward\"")));
        assertNull(ThinNotesObservation.offer(workflows, offered.replace("\"role\":\"button\"", "\"role\":\"button\",\"value\":\"on\"")));
        assertFalse(ThinNotesObservation.acceptsInput(workflows, offer.layer(), "toggle", "Repeat on Mon", "true"));

        String chooseSnooze = dayOnly.replace("Repeat on Mon", "Snooze");
        assertNotNull(ThinNotesObservation.offer(workflows, chooseSnooze));
        assertNull(ThinNotesObservation.offer(workflows, chooseSnooze.replace("workflows-clock-alarms", "workflows-add")));
        assertNull(ThinNotesObservation.offer(workflows, chooseSnooze.replace("\"toggle\"", "\"button\"")));
        String snooze = """
            {"protocol":"ai.alphacompute.screen.v1","view":"workflows","layer":"workflows-clock-alarms","revision":14,"controls":[
            {"role":"toggle","label":"Set alarm","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c1"},
            {"role":"field","label":"Snooze minutes","id":"bdeca617-7afb-4242-905f-ca38754fbceb"}]}
            """;
        var snoozeOffer = ThinNotesObservation.offer(workflows, snooze);
        assertNotNull(snoozeOffer);
        assertEquals(List.of("Set alarm", "Snooze minutes"), snoozeOffer.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertNull(ThinNotesObservation.offer(wrongCarrier, snooze));
        assertNull(ThinNotesObservation.offer(workflows, snooze.replace("Snooze minutes", "Alarm time")));
        assertNull(ThinNotesObservation.offer(workflows, snooze.replace("Set alarm", "Snooze")));
        assertNull(ThinNotesObservation.offer(workflows, snooze.replace("\"label\":\"Snooze minutes\"", "\"label\":\"Snooze minutes\",\"value\":\"17\"")));
        String showAlarms = """
            {"role":"toggle","label":"Show alarms","id":"27b69e34-30ff-4693-a52e-e23413a82557"}
            """.strip();
        String dismiss = """
            {"role":"toggle","label":"Dismiss","id":"22aebb88-b059-4bf4-a180-24178ca7c9b5"}
            """.strip();
        String setAlarm = """
            {"role":"toggle","label":"Set alarm","id":"cd82d4e2-efde-4619-b997-13ab2ef43d40"}
            """.strip();
        String snoozeChoice = """
            {"role":"toggle","label":"Snooze","id":"41a807ca-f61c-4361-99a8-4cc36f67a232"}
            """.strip();
        String fullAlarm = repeatDraft.replace("]}", "," + String.join(",", showAlarms, snoozeChoice, dismiss) + "]}");
        assertEquals(13, ThinNotesObservation.offer(workflows, fullAlarm).controls().size());
        assertNull(ThinNotesObservation.offer(workflows, fullAlarm.replace(showAlarms, setAlarm)));
        String fullSnooze = snooze.replace("}]}", "}," + String.join(",", showAlarms, dismiss) + "]}");
        assertEquals(4, ThinNotesObservation.offer(workflows, fullSnooze).controls().size());
        for (String alternate : List.of(showAlarms, dismiss)) {
            String fieldless = offered.replace("}]}", "}," + String.join(",", setAlarm, snoozeChoice, alternate) + "]}");
            var controls = ThinNotesObservation.offer(workflows, fieldless).controls();
            assertEquals(List.of("button", "toggle", "toggle", "toggle"), controls.stream().map(ThinNotesObservation.Control::role).toList());
            assertTrue(controls.stream().allMatch(control -> control.id() != null && control.value() == null));
            assertNull(ThinNotesObservation.offer(wrongCarrier, fieldless));
            assertNull(ThinNotesObservation.offer(workflows, fieldless.replace("workflows-clock-alarms", "workflows-add")));
            assertNull(ThinNotesObservation.offer(workflows, fieldless.replace(alternate, alternate.replace("\"toggle\"", "\"button\""))));
            assertNull(ThinNotesObservation.offer(workflows, fieldless.replace(alternate, alternate.replace("\"id\"", "\"value\":\"on\",\"id\""))));
            assertNull(ThinNotesObservation.offer(workflows, fieldless.replace(alternate, alternate.replace("\"id\"", "\"consequence\":\"outward\",\"id\""))));
            assertNull(ThinNotesObservation.offer(workflows, fieldless.replace(alternate, alternate.replace("Show alarms", "Review Clock request")
                .replace("Dismiss", "Confirm Clock request"))));
            assertNull(ThinNotesObservation.offer(workflows, fieldless.replace("}]}", "}," + (alternate.equals(showAlarms) ? dismiss : showAlarms) + "]}")));
        }
        for (String minutes : List.of("1", "17", "60")) {
            assertTrue(ThinNotesObservation.acceptsInput(workflows, snoozeOffer.layer(), "field", "Snooze minutes", minutes));
        }
        for (String minutes : List.of("0", "61", "2.5", "1e1", "")) {
            assertFalse(ThinNotesObservation.acceptsInput(workflows, snoozeOffer.layer(), "field", "Snooze minutes", minutes));
        }
    }

    @Test public void admitsOnlyTheSignedWorkflowStepSourceField() {
        var policy = AlphaSuitePolicy.defaults();
        var workflows = new ThinNotesObservation.Profile(policy.ruleForView("Workflows"), ThinNotesObservation.APP_ACTION);
        var wrongCarrier = new ThinNotesObservation.Profile(workflows.app(), ThinNotesObservation.ACTION);
        var notes = new ThinNotesObservation.Profile(policy.ruleForView("Notes"), ThinNotesObservation.APP_ACTION);
        String offered = """
            {"protocol":"ai.alphacompute.screen.v1","view":"workflows","layer":"workflows-step-draft","revision":12,"controls":[
            {"role":"field","label":"Input from","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c1"}]}
            """;
        var offer = ThinNotesObservation.offer(workflows, offered);
        assertNotNull(offer);
        assertEquals(List.of("Input from"), offer.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertNull(ThinNotesObservation.offer(wrongCarrier, offered));
        assertNull(ThinNotesObservation.offer(notes, offered.replace("workflows", "notes")));
        assertNull(ThinNotesObservation.offer(workflows, offered.replace("workflows-step-draft", "workflows-add")));
        assertNull(ThinNotesObservation.offer(workflows, offered.replace("\"role\":\"field\"", "\"role\":\"button\"")));
        assertNull(ThinNotesObservation.offer(workflows, offered.replace("\"id\"", "\"value\"")));
    }

    @Test public void admitsOnlyTheVisibleSignedWorkflowStepOrdinals() {
        var policy = AlphaSuitePolicy.defaults();
        var workflows = new ThinNotesObservation.Profile(policy.ruleForView("Workflows"), ThinNotesObservation.APP_ACTION);
        var wrongCarrier = new ThinNotesObservation.Profile(workflows.app(), ThinNotesObservation.ACTION);
        var files = new ThinNotesObservation.Profile(policy.ruleForView("Files"), ThinNotesObservation.APP_ACTION);
        String offered = """
            {"protocol":"ai.alphacompute.screen.v1","view":"workflows","layer":"workflows-step-input-options","revision":12,"controls":[
            {"role":"option","label":"Step 2","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c1"},
            {"role":"option","label":"Step 32","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2"}]}
            """;
        var offer = ThinNotesObservation.offer(workflows, offered);
        assertNotNull(offer);
        assertEquals("Input from", offer.publicTitle());
        assertEquals(List.of("Step 2", "Step 32"), offer.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertNull(ThinNotesObservation.offer(wrongCarrier, offered));
        assertNull(ThinNotesObservation.offer(files, offered.replace("\"view\":\"workflows\"", "\"view\":\"files\"")));
        assertNull(ThinNotesObservation.offer(workflows, offered.replace("workflows-step-input-options", "workflows-step-draft")));
        assertNull(ThinNotesObservation.offer(workflows, offered.replace("Step 32", "Step 33")));
        assertNull(ThinNotesObservation.offer(workflows, offered.replace("Step 32", "Step 02")));
        assertNull(ThinNotesObservation.offer(workflows, offered.replace("Step 32", "Private title")));
        assertNull(ThinNotesObservation.offer(workflows, offered.replace("\"role\":\"option\"", "\"role\":\"button\"")));
        assertNull(ThinNotesObservation.offer(workflows, offered.replace("\"id\"", "\"value\"")));
    }

    @Test public void readsSignedWorkflowStepChoicesAndRunsOnlyStagedDefaultChoices() {
        var policy = AlphaSuitePolicy.defaults();
        var workflows = new ThinNotesObservation.Profile(policy.ruleForView("Workflows"), ThinNotesObservation.APP_ACTION);
        var wrongCarrier = new ThinNotesObservation.Profile(workflows.app(), ThinNotesObservation.ACTION);
        String held = "c54c40df-7eb4-4cfe-ad11-6095294b63c1";
        String offered = """
            {"protocol":"ai.alphacompute.screen.v1","view":"workflows","layer":"workflows-step-operation-options","revision":12,"controls":[
            {"role":"option","label":"Check for text"},
            {"role":"option","label":"Supplied text"},
            {"role":"option","label":"Compose text","id":"%s"}]}
            """.formatted(held);
        var offer = ThinNotesObservation.offer(workflows, offered);
        assertNotNull(offer);
        assertEquals("Step", offer.publicTitle());
        assertEquals(List.of("Check for text", "Supplied text", "Compose text"), offer.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertEquals(List.of(held), offer.controls().stream().map(ThinNotesObservation.Control::id).filter(id -> id != null).toList());
        assertNotNull(ThinNotesObservation.offer(workflows, offered.replace(",\"id\":\"" + held + "\"", "")));
        assertNull(ThinNotesObservation.offer(wrongCarrier, offered));
        assertNull(ThinNotesObservation.offer(workflows, offered.replace("workflows-step-operation-options", "workflows-step-draft")));
        assertNull(ThinNotesObservation.offer(workflows, offered.replace("Compose text", "Save a note")));
        assertNull(ThinNotesObservation.offer(workflows, offered.replace("Compose text", "Private note")));
        assertNull(ThinNotesObservation.offer(workflows, offered.replace("\"role\":\"option\"", "\"role\":\"button\"")));
    }

    @Test public void opensAndCancelsOnlyTheSignedWorkflowSaveReview() {
        var policy = AlphaSuitePolicy.defaults();
        var workflows = new ThinNotesObservation.Profile(policy.ruleForView("Workflows"), ThinNotesObservation.APP_ACTION);
        var wrongCarrier = new ThinNotesObservation.Profile(workflows.app(), ThinNotesObservation.ACTION);
        String offered = """
            {"protocol":"ai.alphacompute.screen.v1","view":"workflows","layer":"workflows-save-review","revision":12,"controls":[
            {"role":"button","label":"Cancel","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c1"}]}
            """;
        var offer = ThinNotesObservation.offer(workflows, offered);
        assertNotNull(offer);
        assertEquals("Review workflow", offer.publicTitle());
        assertEquals(List.of("Cancel"), offer.controls().stream().map(ThinNotesObservation.Control::label).toList());
        String opening = offered.replace("workflows-save-review", "workflows-step-draft").replace("Cancel", "Review workflow");
        assertNotNull(ThinNotesObservation.offer(workflows, opening));
        assertNull(ThinNotesObservation.offer(wrongCarrier, offered));
        assertNull(ThinNotesObservation.offer(wrongCarrier, opening));
        assertNull(ThinNotesObservation.offer(workflows, opening.replace("workflows-step-draft", "workflows-add")));
        assertNull(ThinNotesObservation.offer(workflows, offered.replace("Cancel", "Save workflow")));
        assertNull(ThinNotesObservation.offer(workflows, offered.replace("Cancel", "Send again")));
        assertNull(ThinNotesObservation.offer(workflows, offered.replace("\"id\"", "\"title\"")));
        assertNull(ThinNotesObservation.offer(workflows, offered.replace("\"role\":\"button\"", "\"role\":\"field\"")));
        String save = offered.replace("}]}", "},{\"role\":\"button\",\"label\":\"Save workflow\",\"consequence\":\"outward\"}]}");
        String handle = "c54c40df-7eb4-4cfe-ad11-6095294b63c2";
        String prepared = """
            {"layer":"workflows-save-review","revision":12,"controls":[{"label":"Save workflow","id":"%s"}]}
            """.formatted(handle);
        var reviewed = ThinNotesObservation.offer(workflows, save);
        assertNotNull(reviewed);
        assertEquals(Map.of("Save workflow", handle), ThinNotesObservation.reviewOffer(workflows, reviewed, prepared));
        assertEquals(Map.of(), ThinNotesObservation.reviewOffer(wrongCarrier, reviewed, prepared));
        assertEquals(Map.of(), ThinNotesObservation.reviewOffer(workflows, offer, prepared));
        assertEquals(Map.of(), ThinNotesObservation.reviewOffer(workflows, reviewed, prepared.replace("\"revision\":12", "\"revision\":13")));
        assertNull(ThinNotesObservation.offer(workflows, save.replace("\"consequence\":\"outward\"", "\"id\":\"" + handle + "\"")));
    }

    @Test public void describesTheSignedWorkflowSuggestionAndOnlyDiscardsIt() {
        var policy = AlphaSuitePolicy.defaults();
        var workflows = new ThinNotesObservation.Profile(policy.ruleForView("Workflows"), ThinNotesObservation.APP_ACTION);
        var wrongCarrier = new ThinNotesObservation.Profile(workflows.app(), ThinNotesObservation.ACTION);
        String offered = """
            {"protocol":"ai.alphacompute.screen.v1","view":"workflows","layer":"workflows-generated-draft","revision":12,"controls":[
            {"role":"button","label":"Discard","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c1"}]}
            """;
        var offer = ThinNotesObservation.offer(workflows, offered);
        assertNotNull(offer);
        assertEquals("Generated workflow draft", offer.publicTitle());
        assertEquals(List.of("Discard"), offer.controls().stream().map(ThinNotesObservation.Control::label).toList());
        var readOnly = ThinNotesObservation.offer(workflows, offered.replaceAll(",\"id\":\"[^\"]+\"", ""));
        assertNotNull(readOnly);
        assertNull(readOnly.controls().getFirst().id());
        assertNull(ThinNotesObservation.offer(wrongCarrier, offered));
        assertNull(ThinNotesObservation.offer(workflows, offered.replace("Discard", "Use draft")));
        assertNull(ThinNotesObservation.offer(workflows, offered.replace("Discard", "Private suggested step")));
        assertNull(ThinNotesObservation.offer(workflows, offered.replace("\"id\"", "\"value\"")));
        assertNull(ThinNotesObservation.offer(workflows, offered.replace("\"role\":\"button\"", "\"role\":\"field\"")));
    }

    @Test public void preparesOnlyAnApprovedUseOfTheCurrentWorkflowSuggestion() throws Exception {
        var rule = AlphaSuitePolicy.defaults().ruleForView("Workflows");
        var profile = new ThinNotesObservation.Profile(rule, ThinNotesObservation.APP_ACTION);
        var wrongCarrier = new ThinNotesObservation.Profile(rule, ThinNotesObservation.ACTION);
        String handle = "c54c40df-7eb4-4cfe-ad11-6095294b63c1";
        String advertised = """
            {"protocol":"ai.alphacompute.screen.v1","view":"workflows","layer":"workflows-generated-draft","revision":12,"controls":[
            {"role":"button","label":"Discard","id":"%s"},
            {"role":"button","label":"Use draft","consequence":"destructive"}]}
            """.formatted(handle);
        var offer = ThinNotesObservation.offer(profile, advertised);
        assertNotNull(offer);
        assertNull(offer.controls().getLast().id());
        assertNull(ThinNotesObservation.offer(wrongCarrier, advertised));
        assertNull(ThinNotesObservation.offer(profile, advertised.replace("destructive", "outward")));
        assertNull(ThinNotesObservation.offer(profile, advertised.replace("\"consequence\":\"destructive\"", "\"id\":\"" + handle + "\"")));
        String review = """
            {"layer":"workflows-generated-draft","revision":12,"controls":[{"label":"Use draft","id":"%s"}]}
            """.formatted(handle);
        assertEquals(Map.of("Use draft", handle), ThinNotesObservation.reviewOffer(profile, offer, review));
        assertEquals(Map.of(), ThinNotesObservation.reviewOffer(wrongCarrier, offer, review));
        assertEquals(Map.of(), ThinNotesObservation.reviewOffer(profile, offer, review.replace("12", "13")));
        String detail = "Current draft\nOld text.\n\nGenerated replacement\nNew text.";
        String prepared = new org.json.JSONObject().put("status", "prepared").put("reviewNonce", handle)
            .put("reviewTitle", "Use generated draft").put("reviewDetail", detail).toString();
        assertEquals(new ThinNotesObservation.PreparedReview(handle, "Use generated draft", detail),
            ThinNotesObservation.preparedReview(profile, offer, prepared));
        assertNull(ThinNotesObservation.preparedReview(wrongCarrier, offer, prepared));
        assertNull(ThinNotesObservation.preparedReview(profile, offer, prepared.replace("Use generated draft", "Use a different draft")));
    }

    @Test public void onlyAdmitsTheLiveCancelFromTheSignedDraftingWorkflow() {
        var policy = AlphaSuitePolicy.defaults();
        var workflows = new ThinNotesObservation.Profile(policy.ruleForView("Workflows"), ThinNotesObservation.APP_ACTION);
        var wrongCarrier = new ThinNotesObservation.Profile(workflows.app(), ThinNotesObservation.ACTION);
        String handle = "c54c40df-7eb4-4cfe-ad11-6095294b63c1";
        String offered = """
            {"protocol":"ai.alphacompute.screen.v1","view":"workflows","layer":"workflows-drafting","revision":12,"controls":[
            {"role":"button","label":"Cancel","id":"%s"}]}
            """.formatted(handle);
        var offer = ThinNotesObservation.offer(workflows, offered);
        assertNotNull(offer);
        assertEquals("Drafting workflow", offer.publicTitle());
        assertEquals(List.of(new ThinNotesObservation.Control(handle, "button", "Cancel", null, false)), offer.controls());
        assertNull(ThinNotesObservation.offer(wrongCarrier, offered));
        assertNull(ThinNotesObservation.offer(workflows, offered.replace("Cancel", "Draft workflow")));
        assertNull(ThinNotesObservation.offer(workflows, offered.replace("Cancel", "What should it do?")));
        assertNull(ThinNotesObservation.offer(workflows, offered.replace(",\"id\":\"" + handle + "\"", "")));
        assertNull(ThinNotesObservation.offer(workflows, offered.replace("\"id\"", "\"value\"")));
    }

    @Test public void admitsOnlyTheSignedWorkflowRefreshRetryAndFilterClose() {
        var policy = AlphaSuitePolicy.defaults();
        var workflows = new ThinNotesObservation.Profile(policy.ruleForView("Workflows"), ThinNotesObservation.APP_ACTION);
        var wrongCarrier = new ThinNotesObservation.Profile(workflows.app(), ThinNotesObservation.ACTION);
        String handle = "c54c40df-7eb4-4cfe-ad11-6095294b63c1";
        String refresh = """
            {"protocol":"ai.alphacompute.screen.v1","view":"workflows","layer":"workflows-filters","revision":12,"controls":[
            {"role":"button","label":"Refresh list","id":"%s"}]}
            """.formatted(handle);
        var offer = ThinNotesObservation.offer(workflows, refresh);
        assertNotNull(offer);
        assertEquals("Filter workflows", offer.publicTitle());
        String retry = refresh.replace("workflows-filters", "workflows-list").replace("Refresh list", "Retry workflows");
        assertNotNull(ThinNotesObservation.offer(workflows, retry));
        assertNull(ThinNotesObservation.offer(wrongCarrier, refresh));
        assertNull(ThinNotesObservation.offer(wrongCarrier, retry));
        assertNull(ThinNotesObservation.offer(workflows, refresh.replace("Refresh list", "Retry workflows")));
        assertNull(ThinNotesObservation.offer(workflows, retry.replace("Retry workflows", "Refresh list")));
        assertNull(ThinNotesObservation.offer(workflows, retry.replace("\"role\":\"button\"", "\"role\":\"field\"")));
        assertNull(ThinNotesObservation.offer(workflows, refresh.replace("\"id\"", "\"value\"")));
        String close = refresh.replace("Refresh list", "Close filters");
        var filterClose = ThinNotesObservation.offer(workflows, close);
        assertNotNull(filterClose);
        assertEquals(List.of(new ThinNotesObservation.Control(handle, "button", "Close filters", null, false)), filterClose.controls());
        assertNull(ThinNotesObservation.offer(wrongCarrier, close));
        assertNull(ThinNotesObservation.offer(workflows, close.replace("workflows-filters", "workflows-list")));
        assertNull(ThinNotesObservation.offer(workflows, close.replace("\"role\":\"button\"", "\"role\":\"option\"")));
        assertNull(ThinNotesObservation.offer(workflows, close.replace(",\"id\":\"" + handle + "\"", "")));
        var notes = new ThinNotesObservation.Profile(policy.ruleForView("Notes"), ThinNotesObservation.APP_ACTION);
        assertNull(ThinNotesObservation.offer(notes, close.replace("\"view\":\"workflows\"", "\"view\":\"notes\"")
            .replace("workflows-filters", "notes-list")));
    }

    // spec/app/workflows/list.md, "Filter choices are made on a sheet and take effect together, on Done"
    @Test public void readsTheMountedWorkflowFilterSheetWithTheRemindersChoice() {
        var workflows = new ThinNotesObservation.Profile(AlphaSuitePolicy.defaults().ruleForView("Workflows"), ThinNotesObservation.APP_ACTION);
        String reminders = "{\"role\":\"option\",\"label\":\"Reminders\",\"id\":\"00000000-0000-4000-8000-000000000003\"}";
        String offered = """
            {"protocol":"ai.alphacompute.screen.v1","view":"workflows","layer":"workflows-filters","revision":2,"controls":[
            {"role":"button","label":"Close filters","id":"00000000-0000-4000-8000-000000000001"},
            {"role":"option","label":"All types","id":"00000000-0000-4000-8000-000000000002"},
            %s,
            {"role":"option","label":"Prompts"},
            {"role":"option","label":"Workflows","id":"00000000-0000-4000-8000-000000000004"},
            {"role":"option","label":"Schedules","id":"00000000-0000-4000-8000-000000000005"},
            {"role":"option","label":"All"},
            {"role":"option","label":"Active","id":"00000000-0000-4000-8000-000000000006"},
            {"role":"option","label":"Inactive","id":"00000000-0000-4000-8000-000000000007"},
            {"role":"option","label":"Removed","id":"00000000-0000-4000-8000-000000000008"},
            {"role":"button","label":"Refresh list","id":"00000000-0000-4000-8000-000000000009"},
            {"role":"button","label":"Done","id":"00000000-0000-4000-8000-000000000010"}]}
            """.formatted(reminders);
        var offer = ThinNotesObservation.offer(workflows, offered);
        assertNotNull(offer);
        assertEquals("Filter workflows", offer.publicTitle());
        assertEquals(List.of("Close filters", "All types", "Reminders", "Prompts", "Workflows", "Schedules", "All", "Active",
            "Inactive", "Removed", "Refresh list", "Done"), offer.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertEquals(new ThinNotesObservation.Control("00000000-0000-4000-8000-000000000003", "option", "Reminders", null, false), offer.controls().get(2));
        assertNull(offer.controls().get(3).id());
        String wrongLayer = """
            {"protocol":"ai.alphacompute.screen.v1","view":"workflows","layer":"workflows-list","revision":2,"controls":[%s]}
            """.formatted(reminders);
        assertNull(ThinNotesObservation.offer(workflows, wrongLayer));
        assertNull(ThinNotesObservation.offer(workflows, offered.replace(reminders, reminders.replace("\"option\"", "\"button\""))));
        assertNull(ThinNotesObservation.offer(workflows, offered.replace(reminders, reminders.replace("\"id\"", "\"consequence\":\"outward\",\"id\""))));
        assertNull(ThinNotesObservation.offer(workflows, offered.replace(reminders, reminders.replace("\"Reminders\"", "\"Calendar\""))));
    }

    @Test public void admitsOnlyTheSignedInboxAttachmentClose() {
        var inbox = new ThinNotesObservation.Profile(AlphaSuitePolicy.defaults().ruleForView("Inbox"), ThinNotesObservation.APP_ACTION);
        var wrongCarrier = new ThinNotesObservation.Profile(inbox.app(), ThinNotesObservation.ACTION);
        String offered = """
            {"protocol":"ai.alphacompute.screen.v1","view":"inbox","layer":"inbox-attachment","revision":12,"controls":[
            {"role":"button","label":"Close","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c1"}]}
            """;
        var offer = ThinNotesObservation.offer(inbox, offered);
        assertNotNull(offer);
        assertEquals("Attachment", offer.publicTitle());
        assertEquals(List.of("Close"), offer.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertNull(ThinNotesObservation.offer(wrongCarrier, offered));
        assertNull(ThinNotesObservation.offer(inbox, offered.replace("inbox-attachment", "inbox-message")));
        assertNull(ThinNotesObservation.offer(inbox, offered.replace("\"label\":\"Close\"", "\"label\":\"Save\"")));
        assertNull(ThinNotesObservation.offer(inbox, offered.replace("\"role\":\"button\"", "\"role\":\"field\"")));
    }

    @Test public void admitsOnlyTheSignedInboxListPageButton() {
        var inbox = new ThinNotesObservation.Profile(AlphaSuitePolicy.defaults().ruleForView("Inbox"), ThinNotesObservation.APP_ACTION);
        var wrongCarrier = new ThinNotesObservation.Profile(inbox.app(), ThinNotesObservation.ACTION);
        String offered = """
            {"protocol":"ai.alphacompute.screen.v1","view":"inbox","layer":"inbox-list","revision":12,"controls":[
            {"role":"button","label":"Load more","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c1"}]}
            """;
        var page = ThinNotesObservation.offer(inbox, offered);
        assertNotNull(page);
        assertEquals(List.of("Load more"), page.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertTrue(ThinNotesObservation.loadsMoreInbox(inbox, page.layer(), page.controls().get(0).role(), page.controls().get(0).label()));
        assertNull(ThinNotesObservation.offer(wrongCarrier, offered));
        assertNull(ThinNotesObservation.offer(inbox, offered.replace("inbox-list", "inbox-folders")));
        assertNull(ThinNotesObservation.offer(inbox, offered.replace("\"role\":\"button\"", "\"role\":\"field\"")));
        assertNull(ThinNotesObservation.offer(inbox, offered.replace(",\"id\"", ",\"consequence\":\"outward\",\"id\"")));
    }

    @Test public void admitsTheFixedSignedInboxFolderChips() {
        var inbox = new ThinNotesObservation.Profile(AlphaSuitePolicy.defaults().ruleForView("Inbox"), ThinNotesObservation.APP_ACTION);
        var wrongCarrier = new ThinNotesObservation.Profile(inbox.app(), ThinNotesObservation.ACTION);
        String offered = """
            {"protocol":"ai.alphacompute.screen.v1","view":"inbox","layer":"inbox-list","revision":12,"controls":[
            {"role":"toggle","label":"%s","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c1"}]}
            """;
        for (var label : List.of("Inbox", "Sent", "Archive")) {
            String current = offered.formatted(label);
            var result = ThinNotesObservation.offer(inbox, current);
            assertNotNull(result);
            assertEquals(label, result.controls().get(0).label());
            assertTrue(ThinNotesObservation.readsInboxFolder(inbox, result.layer(), result.controls().get(0).role(), label));
            assertNull(ThinNotesObservation.offer(wrongCarrier, current));
            assertNull(ThinNotesObservation.offer(inbox, current.replace("inbox-list", "inbox-folders")));
            assertNull(ThinNotesObservation.offer(inbox, current.replace("\"role\":\"toggle\"", "\"role\":\"field\"")));
        }
    }

    @Test public void readsOnlyTheFixedInboxFolderOptionsFromTheSignedMenu() {
        var inbox = new ThinNotesObservation.Profile(AlphaSuitePolicy.defaults().ruleForView("Inbox"), ThinNotesObservation.APP_ACTION);
        var other = new ThinNotesObservation.Profile(inbox.app(), ThinNotesObservation.ACTION);
        String offered = """
            {"protocol":"ai.alphacompute.screen.v1","view":"inbox","layer":"inbox-folders","revision":12,"controls":[
            {"role":"option","label":"%s","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c1"}]}
            """;
        for (var label : List.of("Starred", "All mail", "Drafts", "Spam", "Trash")) {
            var current = offered.formatted(label);
            var result = ThinNotesObservation.offer(inbox, current);
            assertNotNull(result);
            assertTrue(ThinNotesObservation.readsInboxFolder(inbox, result.layer(), result.controls().get(0).role(), label));
            assertNull(ThinNotesObservation.offer(other, current));
            assertNull(ThinNotesObservation.offer(inbox, current.replace("\"option\"", "\"button\"")));
            assertNull(ThinNotesObservation.offer(inbox, current.replace(",\"id\"", ",\"disabled\":true,\"id\"")));
        }
        assertNull(ThinNotesObservation.offer(inbox, offered.formatted("Personal folder")));
    }

    @Test public void admitsOnlyRefreshInTheSignedInboxOptionsMenu() {
        var inbox = new ThinNotesObservation.Profile(AlphaSuitePolicy.defaults().ruleForView("Inbox"), ThinNotesObservation.APP_ACTION);
        var wrongCarrier = new ThinNotesObservation.Profile(inbox.app(), ThinNotesObservation.ACTION);
        String offered = """
            {"protocol":"ai.alphacompute.screen.v1","view":"inbox","layer":"inbox-options","revision":12,"controls":[
            {"role":"button","label":"Refresh","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c1"}]}
            """;
        var menu = ThinNotesObservation.offer(inbox, offered);
        assertNotNull(menu);
        assertEquals("Mail options", menu.publicTitle());
        assertTrue(ThinNotesObservation.refreshesInbox(inbox, menu.layer(), menu.controls().get(0).role(), menu.controls().get(0).label()));
        assertNull(ThinNotesObservation.offer(wrongCarrier, offered));
        assertNull(ThinNotesObservation.offer(inbox, offered.replace("inbox-options", "inbox-list")));
        assertNull(ThinNotesObservation.offer(inbox, offered.replace("\"role\":\"button\"", "\"role\":\"field\"")));
        assertNull(ThinNotesObservation.offer(inbox, offered.replace("\"label\":\"Refresh\"", "\"label\":\"Select emails\"")));
        assertNotNull(ThinNotesObservation.offer(inbox, offered.replace("inbox-options", "inbox-list").replace("Refresh", "Mail options")));
    }

    @Test public void standaloneAccessNoticesHaveNoControlOrOwnerData() {
        var policy = AlphaSuitePolicy.defaults();
        var photos = new ThinNotesObservation.Profile(policy.ruleForView("Photos"), ThinNotesObservation.APP_ACTION);
        String library = """
            {"protocol":"ai.alphacompute.screen.v1","view":"photos","layer":"photos-library-grid","revision":2,"controls":[]}
            """;
        assertEquals(new ThinNotesObservation.Offer(2, "photos-library-grid", List.of(), "Photos"), ThinNotesObservation.offer(photos, library));
        var clock = new ThinNotesObservation.Profile(policy.ruleForView("Clock"), ThinNotesObservation.APP_ACTION);
        String wrongApp = """
            {"protocol":"ai.alphacompute.screen.v1","view":"clock","layer":"contacts-image-unavailable","revision":4,
            "controls":[{"role":"button","label":"Alarms","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c1"}]}
            """;
        assertNull(ThinNotesObservation.offer(clock, wrongApp));
        assertNull(ThinNotesObservation.offer(clock, wrongApp.replace("contacts-image-unavailable", "clock-image-unavailable")));
        for (String view : List.of("Phone", "Messages", "Contacts", "Camera", "Photos", "Files")) {
            var app = policy.ruleForView(view);
            var profile = new ThinNotesObservation.Profile(app, ThinNotesObservation.APP_ACTION);
            String layer = app.id() + (app.imageOnly() ? "-image-unavailable" : "-access");
            String title = switch (view) {
                case "Camera" -> "Camera off";
                case "Photos" -> "Photos access needed";
                case "Files" -> "Allow all files access";
                default -> view + " unavailable on this device";
            };
            String offered = """
                {"protocol":"ai.alphacompute.screen.v1","view":"%s","layer":"%s","revision":1,"controls":[]}
                """.formatted(app.id(), layer);
            assertEquals(new ThinNotesObservation.Offer(1, layer, List.of(), title), ThinNotesObservation.offer(profile, offered));
            assertNull(ThinNotesObservation.offer(profile, offered.replace("[]", "[{\"role\":\"button\",\"label\":\"Allow\"}]")));
            assertNull(ThinNotesObservation.offer(profile, offered.replace("\"controls\":[]", "\"controls\":[],\"text\":\"private\"")));
            assertNull(ThinNotesObservation.offer(profile, offered.replace(layer, view.equals("Files") ? "camera-access" : "files-access")));
            assertNull(ThinNotesObservation.offer(new ThinNotesObservation.Profile(app, ThinNotesObservation.ACTION), offered));
        }
    }

    @Test public void describesOnlyTheGmailCopyStatusWithoutAnyActionOrPrivateContent() {
        var policy = AlphaSuitePolicy.defaults();
        var inbox = new ThinNotesObservation.Profile(policy.ruleForView("Inbox"), ThinNotesObservation.APP_ACTION);
        var other = new ThinNotesObservation.Profile(inbox.app(), ThinNotesObservation.ACTION);
        var slack = new ThinNotesObservation.Profile(policy.ruleForView("Slack"), ThinNotesObservation.APP_ACTION);
        for (var state : List.of("saving", "saved", "deleting", "unknown")) {
            String offered = """
                {"protocol":"ai.alphacompute.screen.v1","view":"inbox","layer":"inbox-copy-%s","revision":12,"controls":[]}
                """.formatted(state);
            var receipt = ThinNotesObservation.offer(inbox, offered);
            assertNotNull(receipt);
            assertNotNull(receipt.publicTitle());
            assertTrue(receipt.controls().isEmpty());
            assertNull(ThinNotesObservation.offer(other, offered));
            assertNull(ThinNotesObservation.offer(slack, offered.replace("\"view\":\"inbox\"", "\"view\":\"slack\"")));
            assertNull(ThinNotesObservation.offer(inbox, offered.replace("[]", """
                [{"role":"button","label":"Check Gmail copy","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c1"}]
                """)));
            assertNull(ThinNotesObservation.offer(inbox, offered.replace("\"controls\":[]", "\"controls\":[],\"text\":\"private draft\"")));
        }
    }

    @Test public void describesOnlyTheSignedOutInboxLanding() {
        var policy = AlphaSuitePolicy.defaults();
        var inbox = new ThinNotesObservation.Profile(policy.ruleForView("Inbox"), ThinNotesObservation.APP_ACTION);
        var wrongCarrier = new ThinNotesObservation.Profile(inbox.app(), ThinNotesObservation.ACTION);
        var slack = new ThinNotesObservation.Profile(policy.ruleForView("Slack"), ThinNotesObservation.APP_ACTION);
        String offered = """
            {"protocol":"ai.alphacompute.screen.v1","view":"inbox","layer":"inbox-signed-out","revision":12,"controls":[]}
            """;
        assertEquals(new ThinNotesObservation.Offer(12, "inbox-signed-out", List.of(), "Sign in to Alpha"),
            ThinNotesObservation.offer(inbox, offered));
        assertNull(ThinNotesObservation.offer(wrongCarrier, offered));
        assertNull(ThinNotesObservation.offer(slack, offered.replace("\"view\":\"inbox\"", "\"view\":\"slack\"")));
        assertNull(ThinNotesObservation.offer(inbox, offered.replace("[]", """
            [{"role":"button","label":"Sign in","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c1"}]
            """)));
        assertNull(ThinNotesObservation.offer(inbox, offered.replace("\"controls\":[]", "\"controls\":[],\"text\":\"private account\"")));
    }

    @Test public void admitsTheSignedInboxFailedListRetry() {
        var inbox = new ThinNotesObservation.Profile(AlphaSuitePolicy.defaults().ruleForView("Inbox"), ThinNotesObservation.APP_ACTION);
        var wrongCarrier = new ThinNotesObservation.Profile(inbox.app(), ThinNotesObservation.ACTION);
        String offered = """
            {"protocol":"ai.alphacompute.screen.v1","view":"inbox","layer":"inbox-list-unreachable","revision":12,"controls":[
            {"role":"button","label":"Compose","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c1"},
            {"role":"button","label":"More folders","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2"},
            {"role":"button","label":"Try again","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c3"}]}
            """;
        var available = ThinNotesObservation.offer(inbox, offered);
        assertNotNull(available);
        assertEquals("Gmail connection error", available.publicTitle());
        assertEquals(List.of("Compose", "More folders", "Try again"), available.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertTrue(ThinNotesObservation.refreshesInbox(inbox, available.layer(), "button", "Try again"));
        assertNull(ThinNotesObservation.offer(wrongCarrier, offered));
        assertNull(ThinNotesObservation.offer(inbox, offered.replace("inbox-list-unreachable", "inbox-list")));
        assertNull(ThinNotesObservation.offer(inbox, offered.replace("Try again", "Reconnect Gmail")));
        assertNull(ThinNotesObservation.offer(inbox, offered.replace("\"role\":\"button\",\"label\":\"Try again\"", "\"role\":\"field\",\"label\":\"Try again\"")));
    }

    @Test public void admitsOnlyTheSignedInboxSearchDraftAndBack() {
        var policy = AlphaSuitePolicy.defaults();
        var inbox = new ThinNotesObservation.Profile(policy.ruleForView("Inbox"), ThinNotesObservation.APP_ACTION);
        var wrongCarrier = new ThinNotesObservation.Profile(inbox.app(), ThinNotesObservation.ACTION);
        var files = new ThinNotesObservation.Profile(policy.ruleForView("Files"), ThinNotesObservation.APP_ACTION);
        String offered = """
            {"protocol":"ai.alphacompute.screen.v1","view":"inbox","layer":"inbox-search","revision":8,"controls":[
              {"role":"button","label":"Back to inbox","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2"},
              {"role":"field","label":"Search mail","id":"21d7c33a-9d67-4247-9ec7-b3ec42cad453"}]}
            """;
        var search = ThinNotesObservation.offer(inbox, offered);
        assertNotNull(search);
        assertEquals("Search mail", search.publicTitle());
        assertEquals(List.of("Back to inbox", "Search mail"), search.controls().stream().map(ThinNotesObservation.Control::label).toList());
        String clear = offered.replace("]}", ", {\"role\":\"button\",\"label\":\"Clear search\",\"id\":\"c54c40df-7eb4-4cfe-ad11-6095294b63c3\"}]}");
        var clearDraft = ThinNotesObservation.offer(inbox, clear);
        assertNotNull(clearDraft);
        assertEquals(List.of("Back to inbox", "Search mail", "Clear search"), clearDraft.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertTrue(ThinNotesObservation.refreshesInbox(inbox, clearDraft.layer(), "button", "Clear search"));
        assertFalse(ThinNotesObservation.refreshesInbox(inbox, "inbox-list", "button", "Clear search"));
        assertFalse(ThinNotesObservation.refreshesInbox(inbox, clearDraft.layer(), "field", "Clear search"));
        assertFalse(ThinNotesObservation.refreshesInbox(wrongCarrier, clearDraft.layer(), "button", "Clear search"));
        assertNull(ThinNotesObservation.offer(inbox, clear.replace("inbox-search", "inbox-list")));
        assertNull(ThinNotesObservation.offer(inbox, clear.replace("\"label\":\"Clear search\"", "\"label\":\"Back to inbox\"")));
        assertNull(ThinNotesObservation.offer(inbox, clear.replace("\"label\":\"Clear search\"", "\"label\":\"Clear search\",\"consequence\":\"destructive\"")));
        assertNull(ThinNotesObservation.offer(wrongCarrier, offered));
        assertNull(ThinNotesObservation.offer(files, offered.replace("\"view\":\"inbox\"", "\"view\":\"files\"")));
        assertNull(ThinNotesObservation.offer(inbox, offered.replace("Back to inbox", "Submit search")));
        assertNull(ThinNotesObservation.offer(inbox, offered.replace("\"field\"", "\"button\"")));
        assertNull(ThinNotesObservation.offer(inbox, offered.replace("\"label\":\"Search mail\"", "\"label\":\"Search mail\",\"value\":\"private query\"")));
        assertTrue(ThinNotesObservation.acceptsInput(inbox, "inbox-search", "field", "Search mail", "subject:review"));
        assertFalse(ThinNotesObservation.acceptsInput(inbox, "inbox-search", "field", "Search mail", "subject:\nreview"));

        String first = "Open email in position 1";
        String last = "Open email in position 999999999";
        String row = """
            {"role":"button","label":"%s","consequence":"destructive","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c%s"}
            """;
        String rows = row.formatted(first, 4) + "," + row.formatted(last, 5);
        String list = """
            {"protocol":"ai.alphacompute.screen.v1","view":"inbox","layer":"inbox-list","revision":9,"controls":[
              {"role":"button","label":"Search email","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2"},%s]}
            """.formatted(rows);
        String results = clear.replace("]}", "," + rows + "]}");
        var otherPackage = new ThinNotesObservation.Profile(new AlphaSuitePolicy.AppRule("inbox", "Inbox", "app",
            files.app().applicationId(), inbox.app().agentRoutePrefixes(), inbox.app().cloudRoutePrefixes(),
            inbox.app().secureStoreSlots(), false), ThinNotesObservation.APP_ACTION);
        for (String screen : List.of(list, results)) {
            var visible = ThinNotesObservation.offer(inbox, screen);
            assertNotNull(visible);
            assertEquals(List.of(first, last), visible.controls().stream().filter(control -> "destructive".equals(control.consequence()))
                .map(ThinNotesObservation.Control::label).toList());
            assertEquals("destructive", ThinNotesObservation.ownerReviewConsequence(inbox, visible.layer(), "button", last));
            assertNull(ThinNotesObservation.ownerReviewConsequence(wrongCarrier, visible.layer(), "button", last));
            assertNull(ThinNotesObservation.offer(wrongCarrier, screen));
            assertNull(ThinNotesObservation.offer(otherPackage, screen));
            assertNull(ThinNotesObservation.offer(inbox, screen.replace(visible.layer(), "inbox-compose")));
            assertNull(ThinNotesObservation.offer(inbox, screen.replace(last, "Open email in position 2").replace(first, "Open email in position 3")));
            assertNull(ThinNotesObservation.offer(inbox, screen.replace(",\"consequence\":\"destructive\"", "")));
            assertNull(ThinNotesObservation.offer(inbox, screen.replace("destructive", "outward")));
            assertNull(ThinNotesObservation.offer(inbox, screen.replace(",\"id\":\"c54c40df-7eb4-4cfe-ad11-6095294b63c4\"", "")));
            assertNull(ThinNotesObservation.offer(inbox, screen.replace("\"consequence\"", "\"value\":\"private subject\",\"consequence\"")));
            assertNull(ThinNotesObservation.offer(inbox, screen.replace("\"button\",\"label\":\"Open", "\"field\",\"label\":\"Open")));
            for (String invalid : List.of(first, "Private subject", "Open email in position 0", "Open email in position 01",
                "Open email in position 1000000000", "Open email in position 2 ", "open email in position 2", "Open email in position 2 Subject")) {
                assertNull(ThinNotesObservation.offer(inbox, screen.replace(last, invalid)));
            }
        }
        assertNull(ThinNotesObservation.offer(inbox, results.replace("Back to inbox", "Submit search")));
        assertNull(ThinNotesObservation.offer(inbox, list.replace("Search email", "Private subject")));
    }

    @Test public void admitsFixedDraftControlsOnTheSignedSavedAlarmEditor() {
        var policy = AlphaSuitePolicy.defaults();
        var clock = new ThinNotesObservation.Profile(policy.ruleForView("Clock"), ThinNotesObservation.APP_ACTION);
        var wrongCarrier = new ThinNotesObservation.Profile(policy.ruleForView("Clock"), ThinNotesObservation.ACTION);
        String cancel = "\"role\":\"button\",\"label\":\"Cancel\",\"id\":\"c54c40df-7eb4-4cfe-ad11-6095294b63c2\"";
        String vibrate = "\"role\":\"toggle\",\"label\":\"Vibrate\",\"id\":\"21d7c33a-9d67-4247-9ec7-b3ec42cad453\"";
        String step = "\"role\":\"button\",\"label\":\"Increase minute\",\"id\":\"d1222868-ee84-4b79-8f3b-85504961a3b0\"";
        String template = """
            {"protocol":"ai.alphacompute.screen.v1","view":"clock","layer":"clock-alarm-edit","revision":8,"controls":[%s]}
            """;
        String offered = template.formatted("{" + cancel + "},{" + vibrate + "},{" + step + "}");
        var parsed = ThinNotesObservation.offer(clock, offered);
        assertNotNull(parsed);
        assertEquals("Edit alarm", parsed.publicTitle());
        assertEquals(List.of("Cancel", "Vibrate", "Increase minute"), parsed.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertNotNull(ThinNotesObservation.offer(clock, template.formatted("{" + cancel + "}")));
        assertNotNull(ThinNotesObservation.offer(clock, template.formatted("{" + vibrate + "}")));
        assertNull(ThinNotesObservation.offer(wrongCarrier, offered));
        assertNull(ThinNotesObservation.offer(clock, offered.replace("Cancel", "Save")));
        assertNull(ThinNotesObservation.offer(clock, offered.replace("Cancel", "Delete alarm")));
        for (String label : List.of("Decrease minute", "Increase hour", "Decrease hour", "Toggle AM or PM")) {
            assertNotNull(ThinNotesObservation.offer(clock, offered.replace("Increase minute", label)));
        }
        assertNull(ThinNotesObservation.offer(clock, offered.replace("Increase minute", "Set minute")));
        assertNull(ThinNotesObservation.offer(clock, offered.replace(step, step + ",\"value\":\"15\"")));
        assertNull(ThinNotesObservation.offer(clock, offered.replace("\"button\"", "\"field\"")));
        assertNull(ThinNotesObservation.offer(clock, offered.replace("\"toggle\"", "\"button\"")));
        assertNull(ThinNotesObservation.offer(clock, offered.replace("clock-alarm-edit", "clock-alarms")));
        assertNull(ThinNotesObservation.offer(clock, offered.replace(vibrate, vibrate + ",\"value\":\"on\"")));
        assertNull(ThinNotesObservation.offer(clock, offered.replace(cancel, "\"role\":\"button\",\"label\":\"Cancel\"")));

        String dirtyCancel = "\"role\":\"button\",\"label\":\"Cancel\",\"consequence\":\"destructive\"";
        String dirty = offered.replace(cancel, dirtyCancel);
        var discard = ThinNotesObservation.offer(clock, dirty);
        assertNotNull(discard);
        assertEquals(new ThinNotesObservation.Control(null, "button", "Cancel", "destructive", false), discard.controls().get(0));
        assertNull(ThinNotesObservation.offer(wrongCarrier, dirty));
        assertNull(ThinNotesObservation.offer(clock, dirty.replace(dirtyCancel, cancel + ",\"consequence\":\"destructive\"")));
        assertNull(ThinNotesObservation.offer(clock, dirty.replace(dirtyCancel, dirtyCancel + ",\"disabled\":true")));
        assertNull(ThinNotesObservation.offer(clock, dirty.replace(dirtyCancel, dirtyCancel + ",\"value\":\"Private label\"")));
        assertNull(ThinNotesObservation.offer(clock, dirty.replace("destructive", "outward")));
        assertNull(ThinNotesObservation.offer(clock, dirty.replace("Cancel", "Save")));

        String reviewId = "7101d70f-e50c-4499-8d7f-9c8ec12598bc";
        String review = """
            {"layer":"clock-alarm-edit","revision":8,"controls":[{"label":"Cancel","id":"%s"}]}
            """.formatted(reviewId);
        assertEquals(Map.of("Cancel", reviewId), ThinNotesObservation.reviewOffer(clock, discard, review));
        assertEquals(Map.of(), ThinNotesObservation.reviewOffer(clock, parsed, review));
        assertEquals(Map.of(), ThinNotesObservation.reviewOffer(wrongCarrier, discard, review));
        assertEquals(Map.of(), ThinNotesObservation.reviewOffer(clock, discard, review.replace("clock-alarm-edit", "clock-alarm-draft")));
        assertEquals(Map.of(), ThinNotesObservation.reviewOffer(clock, discard, review.replace("revision\":8", "revision\":9")));
        assertEquals(Map.of(), ThinNotesObservation.reviewOffer(clock, discard, review.replace(reviewId, "d1222868-ee84-4b79-8f3b-85504961a3b0")));

        String labelId = "883506fc-3dd5-40b9-97f7-f53fb55cd3a0";
        String labelField = "\"role\":\"field\",\"label\":\"Alarm label\",\"id\":\"" + labelId + "\",\"consequence\":\"destructive\"";
        String rename = template.formatted("{" + dirtyCancel + "},{" + labelField + "}");
        var draft = ThinNotesObservation.offer(clock, rename);
        assertNotNull(draft);
        assertEquals(new ThinNotesObservation.Control(labelId, "field", "Alarm label", "destructive", false), draft.controls().get(1));
        assertEquals("destructive", ThinNotesObservation.ownerReviewConsequence(clock, draft.layer(), "field", "Alarm label"));
        assertEquals(Map.of("Cancel", reviewId), ThinNotesObservation.reviewOffer(clock, draft, review));
        assertEquals(Map.of(), ThinNotesObservation.reviewOffer(clock, draft, review.replace("Cancel", "Alarm label")));
        var visible = new ArrayList<>(List.of(cancel, vibrate, step, labelField));
        for (String action : List.of("Decrease minute", "Increase hour", "Decrease hour", "Toggle AM or PM")) {
            visible.add("\"role\":\"button\",\"label\":\"%s\",\"id\":\"%s\"".formatted(action, new UUID(0L, visible.size())));
        }
        assertNotNull(ThinNotesObservation.offer(clock, template.formatted("{" + String.join("},{", visible) + "}")));
        assertNull(ThinNotesObservation.offer(wrongCarrier, rename));
        assertNull(ThinNotesObservation.offer(clock, rename.replace(labelField, labelField + ",\"value\":\"Private label\"")));
        assertNull(ThinNotesObservation.offer(clock, rename.replace(labelField, labelField.replace("field", "button"))));
        assertNull(ThinNotesObservation.offer(clock, rename.replace("Alarm label", "Alarm sound")));
        assertNull(ThinNotesObservation.offer(clock, rename.replace(",\"id\":\"" + labelId + "\"", "")));
        assertNull(ThinNotesObservation.offer(clock, rename.replace(labelField, labelField.replace(",\"consequence\":\"destructive\"", ""))));
        assertFalse(ThinNotesObservation.acceptsInput(wrongCarrier, draft.layer(), "field", "Alarm label", "Wake up"));
        for (String value : List.of("", "Wake up", "🔔".repeat(100))) {
            assertTrue(ThinNotesObservation.acceptsInput(clock, draft.layer(), "field", "Alarm label", value));
        }
        for (String value : List.of("x".repeat(201), "two\nlines", "\t", "\u2028", "\u2029", "\uD800")) {
            assertFalse(ThinNotesObservation.acceptsInput(clock, draft.layer(), "field", "Alarm label", value));
        }

        String title = "Discard alarm changes?";
        String detail = "Close this editor and discard its unsaved changes. The saved alarm stays unchanged.";
        String prepared = """
            {"status":"prepared","reviewNonce":"%s","reviewTitle":"%s","reviewDetail":"%s"}
            """.formatted(reviewId, title, detail);
        assertEquals(new ThinNotesObservation.PreparedReview(reviewId, title, detail),
            ThinNotesObservation.preparedReview(clock, discard, prepared));
        assertNull(ThinNotesObservation.preparedReview(clock, parsed, prepared));
        assertNull(ThinNotesObservation.preparedReview(wrongCarrier, discard, prepared));
        assertNull(ThinNotesObservation.preparedReview(clock, discard, prepared.replace(title, "Save alarm changes?")));
        assertNull(ThinNotesObservation.preparedReview(clock, discard, prepared.replace(detail, "Private alarm label.")));

        String save = "\"role\":\"button\",\"label\":\"Save\",\"consequence\":\"outward\"";
        String edits = template.formatted("{" + dirtyCancel + "},{" + save + "},{" + step + "}");
        var edited = ThinNotesObservation.offer(clock, edits);
        assertNotNull(edited);
        assertEquals(new ThinNotesObservation.Control(null, "button", "Save", "outward", false), edited.controls().get(1));
        assertNull(ThinNotesObservation.offer(wrongCarrier, edits));
        assertNull(ThinNotesObservation.offer(clock, edits.replace(save, save + ",\"id\":\"d1222868-ee84-4b79-8f3b-85504961a3b0\"")));
        assertNull(ThinNotesObservation.offer(clock, edits.replace(save, save + ",\"disabled\":false")));
        assertNull(ThinNotesObservation.offer(clock, edits.replace(save, save + ",\"value\":\"Private alarm label\"")));
        assertNull(ThinNotesObservation.offer(clock, edits.replace(save, save.replace("button", "field"))));
        assertNull(ThinNotesObservation.offer(clock, edits.replace(save, save.replace("outward", "destructive"))));

        String saveId = "dc477777-58ab-4100-964a-8c8678f5dacd";
        String saveReview = review.replace("Cancel", "Save").replace(reviewId, saveId);
        String both = review.replace("}]}", "},{\"label\":\"Save\",\"id\":\"" + saveId + "\"}]}");
        assertEquals(Map.of("Cancel", reviewId, "Save", saveId), ThinNotesObservation.reviewOffer(clock, edited, both));
        assertEquals(Map.of("Save", saveId), ThinNotesObservation.reviewOffer(clock, edited, saveReview));
        assertEquals(Map.of("Cancel", reviewId), ThinNotesObservation.reviewOffer(clock, edited, review));
        assertEquals(Map.of(), ThinNotesObservation.reviewOffer(clock, discard, both));
        assertEquals(Map.of(), ThinNotesObservation.reviewOffer(wrongCarrier, edited, both));
        assertEquals(Map.of(), ThinNotesObservation.reviewOffer(clock, edited, both.replace("clock-alarm-edit", "clock-alarm-draft")));
        assertEquals(Map.of(), ThinNotesObservation.reviewOffer(clock, edited, both.replace("Save", "Cancel")));
        assertEquals(Map.of(), ThinNotesObservation.reviewOffer(clock, edited, both.replace(saveId, reviewId)));
        assertEquals(Map.of(), ThinNotesObservation.reviewOffer(clock, edited, both.replace(saveId, "d1222868-ee84-4b79-8f3b-85504961a3b0")));
        assertEquals(Map.of(), ThinNotesObservation.reviewOffer(clock, edited,
            both.replace("\"label\":\"Save\"", "\"label\":\"Save\",\"value\":\"Private time\"")));

        String saveTitle = "Save alarm changes?";
        String saveDetail = "Save this alarm's edited time. It will stay off.";
        String preparedSave = prepared.replace(reviewId, saveId).replace(title, saveTitle).replace(detail, saveDetail);
        assertEquals(new ThinNotesObservation.PreparedReview(saveId, saveTitle, saveDetail),
            ThinNotesObservation.preparedReview(clock, edited, preparedSave));
        assertEquals(new ThinNotesObservation.PreparedReview(reviewId, title, detail),
            ThinNotesObservation.preparedReview(clock, edited, prepared));
        assertNull(ThinNotesObservation.preparedReview(clock, discard, preparedSave));
        assertNull(ThinNotesObservation.preparedReview(clock, edited, preparedSave.replace(saveDetail, detail)));
    }

    @Test public void admitsTheFixedControlsOnTheSignedClockCityPicker() {
        var policy = AlphaSuitePolicy.defaults();
        var clock = new ThinNotesObservation.Profile(policy.ruleForView("Clock"), ThinNotesObservation.APP_ACTION);
        var otherCarrier = new ThinNotesObservation.Profile(clock.app(), ThinNotesObservation.ACTION);
        var maps = new ThinNotesObservation.Profile(policy.ruleForView("Maps"), ThinNotesObservation.APP_ACTION);
        String offered = """
            {"protocol":"ai.alphacompute.screen.v1","view":"clock","layer":"clock-add-city","revision":3,"controls":[
              {"role":"button","label":"Close add city","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2"},
              {"role":"field","label":"Search cities","id":"21d7c33a-9d67-4247-9ec7-b3ec42cad453"},
              {"role":"button","label":"Clear","id":"d1222868-ee84-4b79-8f3b-85504961a3b0"}]}
            """;
        var cityPicker = ThinNotesObservation.offer(clock, offered);
        assertNotNull(cityPicker);
        assertEquals("Add city", cityPicker.publicTitle());
        assertEquals(List.of("Close add city", "Search cities", "Clear"),
            cityPicker.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertNull(ThinNotesObservation.offer(otherCarrier, offered));
        assertNull(ThinNotesObservation.offer(maps, offered.replace("\"clock\"", "\"maps\"")));
        assertNull(ThinNotesObservation.offer(clock, offered.replace("clock-add-city", "clock-world")));
        assertNull(ThinNotesObservation.offer(clock, offered.replace("Close add city", "London")));
        assertNull(ThinNotesObservation.offer(clock, offered.replace("\"field\"", "\"button\"")));
        assertNull(ThinNotesObservation.offer(clock, offered.replace("\"label\":\"Search cities\"", "\"label\":\"Search cities\",\"value\":\"private query\"")));

        var files = new ThinNotesObservation.Profile(policy.ruleForView("Files"), ThinNotesObservation.APP_ACTION);
        String result = """
            {"role":"button","label":"Add city in result position 2","id":"7101d70f-e50c-4499-8d7f-9c8ec12598bc"}
            """.strip();
        String next = result.replace("position 2", "position 999")
            .replace("7101d70f-e50c-4499-8d7f-9c8ec12598bc", "dc477777-58ab-4100-964a-8c8678f5dacd");
        String results = offered.replace("}]}", "}," + result + "," + next + "]}");
        var withResults = ThinNotesObservation.offer(clock, results);
        assertNotNull(withResults);
        assertEquals(List.of("Close add city", "Search cities", "Clear", "Add city in result position 2", "Add city in result position 999"),
            withResults.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertEquals(new ThinNotesObservation.Control("7101d70f-e50c-4499-8d7f-9c8ec12598bc", "button",
            "Add city in result position 2", null, false, null), withResults.controls().get(3));
        assertNull(ThinNotesObservation.offer(clock, results.replace("position 999", "position 2")));
        String onlyResult = """
            {"protocol":"ai.alphacompute.screen.v1","view":"clock","layer":"clock-add-city","revision":3,"controls":[%s]}
            """.formatted(result);
        assertNull(ThinNotesObservation.offer(otherCarrier, onlyResult));
        assertNull(ThinNotesObservation.offer(clock, onlyResult.replace("clock-add-city", "clock-world")));
        assertNull(ThinNotesObservation.offer(files, onlyResult.replace("\"clock\"", "\"files\"").replace("clock-add-city", "files-library")));
        assertNull(ThinNotesObservation.offer(clock, onlyResult.replace("\"button\"", "\"field\"")));
        assertNull(ThinNotesObservation.offer(clock, onlyResult.replace(",\"id\":\"7101d70f-e50c-4499-8d7f-9c8ec12598bc\"", "")));
        assertNull(ThinNotesObservation.offer(clock, onlyResult.replace("7101d70f-e50c-4499-8d7f-9c8ec12598bc", "London")));
        for (String extra : List.of("\"value\":\"London\"", "\"consequence\":\"outward\"", "\"disabled\":true", "\"disabled\":false", "\"city\":\"London\"")) {
            assertNull(ThinNotesObservation.offer(clock, onlyResult.replace("\"id\":", extra + ",\"id\":")));
        }
        for (String malformed : List.of("0", "02", "-2", "1000", "2 London")) {
            assertNull(ThinNotesObservation.offer(clock, onlyResult.replace("position 2", "position " + malformed)));
        }
        assertNull(ThinNotesObservation.offer(clock, onlyResult.replace("Add city", "add city")));
    }

    @Test public void admitsOnlyPinnedCityOptionsAndMovesOnTheSignedClock() {
        var policy = AlphaSuitePolicy.defaults();
        var clock = new ThinNotesObservation.Profile(policy.ruleForView("Clock"), ThinNotesObservation.APP_ACTION);
        var otherCarrier = new ThinNotesObservation.Profile(clock.app(), ThinNotesObservation.ACTION);
        var files = new ThinNotesObservation.Profile(policy.ruleForView("Files"), ThinNotesObservation.APP_ACTION);
        String template = """
            {"protocol":"ai.alphacompute.screen.v1","view":"%s","layer":"%s","revision":3,"controls":[%s]}
            """;
        String firstCity = """
            {"role":"button","label":"City options in position 1","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2"}
            """.strip();
        String lastCity = firstCity.replace("position 1", "position 24")
            .replace("c54c40df-7eb4-4cfe-ad11-6095294b63c2", "21d7c33a-9d67-4247-9ec7-b3ec42cad453");
        String world = template.formatted("clock", "clock-world", "{\"role\":\"tab\",\"label\":\"World\"}," + firstCity + "," + lastCity);
        var options = ThinNotesObservation.offer(clock, world);
        assertNotNull(options);
        assertEquals(List.of("World", "City options in position 1", "City options in position 24"),
            options.controls().stream().map(ThinNotesObservation.Control::label).toList());
        String opener = template.formatted("clock", "clock-world", firstCity);
        assertNull(ThinNotesObservation.offer(otherCarrier, opener));
        assertNull(ThinNotesObservation.offer(files, template.formatted("files", "files-library", firstCity)));
        assertNull(ThinNotesObservation.offer(clock, opener.replace("clock-world", "clock-city-options")));
        assertNull(ThinNotesObservation.offer(clock, opener.replace("clock-world", "clock-stopwatch")));
        assertNull(ThinNotesObservation.offer(clock, opener.replace("City options", "city options")));
        for (String malformed : List.of("0", "01", "25", "1 Rome")) {
            assertNull(ThinNotesObservation.offer(clock, opener.replace("position 1", "position " + malformed)));
        }

        String up = firstCity.replace("City options in position 1", "Move up");
        String down = lastCity.replace("City options in position 24", "Move down");
        String menuLayer = "clock-city-options";
        String menu = template.formatted("clock", menuLayer, up + "," + down);
        var moves = ThinNotesObservation.offer(clock, menu);
        assertNotNull(moves);
        assertEquals("City options", moves.publicTitle());
        assertEquals(List.of("Move up", "Move down"), moves.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertNotNull(ThinNotesObservation.offer(clock, template.formatted("clock", menuLayer, down)));
        String emptyMenu = template.formatted("clock", menuLayer, "");
        var description = ThinNotesObservation.offer(clock, emptyMenu);
        assertNotNull(description);
        assertEquals("City options", description.publicTitle());
        assertTrue(description.controls().isEmpty());
        assertNull(ThinNotesObservation.offer(otherCarrier, emptyMenu));
        assertNull(ThinNotesObservation.offer(files, template.formatted("files", menuLayer, "")));
        assertNull(ThinNotesObservation.offer(files, template.formatted("files", menuLayer, up)));
        assertNotNull(ThinNotesObservation.offer(files, template.formatted("files", "files-library", up)));
        assertNull(ThinNotesObservation.offer(clock, menu.replace(menuLayer, "clock-world")));
        assertNull(ThinNotesObservation.offer(clock, menu.replace("Move up", "move up")));
        assertNull(ThinNotesObservation.offer(clock, menu.replace("Move up", "Move down")));
        assertNull(ThinNotesObservation.offer(clock, template.formatted("clock", menuLayer, up + "," + down + "," + lastCity)));
        assertNull(ThinNotesObservation.offer(clock, menu.replace("Move up", "Remove")));
        assertNull(ThinNotesObservation.offer(clock, opener.replace("City options in position 1", "Remove")));
        for (String encoded : List.of(opener, template.formatted("clock", menuLayer, up))) {
            assertNull(ThinNotesObservation.offer(clock, encoded.replace("\"button\"", "\"field\"")));
            assertNull(ThinNotesObservation.offer(clock, encoded.replace(",\"id\":\"c54c40df-7eb4-4cfe-ad11-6095294b63c2\"", "")));
            assertNull(ThinNotesObservation.offer(clock, encoded.replace("c54c40df-7eb4-4cfe-ad11-6095294b63c2", "Rome")));
            for (String extra : List.of("\"value\":\"Rome\"", "\"consequence\":\"destructive\"", "\"disabled\":false", "\"city\":\"Rome\"")) {
                assertNull(ThinNotesObservation.offer(clock, encoded.replace("\"id\":", extra + ",\"id\":")));
            }
        }

        String remove = "{\"role\":\"button\",\"label\":\"Remove\",\"consequence\":\"destructive\"}";
        String removableMenu = template.formatted("clock", menuLayer, up + "," + down + "," + remove);
        var withRemove = ThinNotesObservation.offer(clock, removableMenu);
        assertNotNull(withRemove);
        assertEquals("City options", withRemove.publicTitle());
        assertEquals(moves.controls(), withRemove.controls().subList(0, 2));
        assertEquals(new ThinNotesObservation.Control(null, "button", "Remove", "destructive", false, null),
            withRemove.controls().getLast());
        String onlyRemove = template.formatted("clock", menuLayer, remove);
        assertNotNull(ThinNotesObservation.offer(clock, onlyRemove));
        assertNull(ThinNotesObservation.offer(otherCarrier, onlyRemove));
        assertNull(ThinNotesObservation.offer(files, template.formatted("files", menuLayer, remove)));
        assertNull(ThinNotesObservation.offer(clock, onlyRemove.replace(menuLayer, "clock-world")));
        assertNull(ThinNotesObservation.offer(clock, onlyRemove.replace("\"button\"", "\"option\"")));
        assertNull(ThinNotesObservation.offer(clock, onlyRemove.replace("destructive", "outward")));
        assertNull(ThinNotesObservation.offer(clock, onlyRemove.replace("\"consequence\":\"destructive\"",
            "\"id\":\"7101d70f-e50c-4499-8d7f-9c8ec12598bc\"")));
        for (String extra : List.of("\"id\":\"7101d70f-e50c-4499-8d7f-9c8ec12598bc\"", "\"disabled\":true",
            "\"disabled\":false", "\"value\":\"Rome\"", "\"city\":\"Rome\"")) {
            assertNull(ThinNotesObservation.offer(clock, onlyRemove.replace("\"consequence\":", extra + ",\"consequence\":")));
        }

        String reviewId = "7101d70f-e50c-4499-8d7f-9c8ec12598bc";
        String review = """
            {"layer":"clock-city-options","revision":3,"controls":[{"label":"Remove","id":"%s"}]}
            """.formatted(reviewId);
        assertEquals(Map.of("Remove", reviewId), ThinNotesObservation.reviewOffer(clock, withRemove, review));
        assertEquals(Map.of(), ThinNotesObservation.reviewOffer(otherCarrier, withRemove, review));
        assertEquals(Map.of(), ThinNotesObservation.reviewOffer(files, withRemove, review));
        assertEquals(Map.of(), ThinNotesObservation.reviewOffer(clock, moves, review));
        assertEquals(Map.of(), ThinNotesObservation.reviewOffer(clock, withRemove, review.replace("revision\":3", "revision\":4")));
        assertEquals(Map.of(), ThinNotesObservation.reviewOffer(clock, withRemove, review.replace(menuLayer, "clock-world")));
        assertEquals(Map.of(), ThinNotesObservation.reviewOffer(clock, withRemove, review.replace("Remove", "Move up")));
        assertEquals(Map.of(), ThinNotesObservation.reviewOffer(clock, withRemove, review.replace(reviewId,
            "c54c40df-7eb4-4cfe-ad11-6095294b63c2")));
        assertEquals(Map.of(), ThinNotesObservation.reviewOffer(clock, withRemove, review.replace("\"id\":", "\"city\":\"Rome\",\"id\":")));

        String title = "Remove World Clock city";
        String detail = "Remove Rome from World Clock.";
        String prepared = """
            {"status":"prepared","reviewNonce":"%s","reviewTitle":"%s","reviewDetail":"%s"}
            """.formatted(reviewId, title, detail);
        assertEquals(new ThinNotesObservation.PreparedReview(reviewId, title, detail),
            ThinNotesObservation.preparedReview(clock, withRemove, prepared));
        assertNull(ThinNotesObservation.preparedReview(otherCarrier, withRemove, prepared));
        assertNull(ThinNotesObservation.preparedReview(files, withRemove, prepared));
        assertNull(ThinNotesObservation.preparedReview(clock, options, prepared));
        assertNull(ThinNotesObservation.preparedReview(clock, moves, prepared));
        assertNull(ThinNotesObservation.preparedReview(clock, withRemove, prepared.replace(title, "Remove city")));
        assertNull(ThinNotesObservation.preparedReview(clock, withRemove, prepared.replace(reviewId, "wrong nonce")));
        for (String invalid : List.of("Rome", "Remove  from World Clock.", "Remove Rome  from World Clock.",
            "Remove Rome from World Clock", "Remove Rome\\nParis from World Clock.", "Remove Rome\\u2028Paris from World Clock.")) {
            assertNull(ThinNotesObservation.preparedReview(clock, withRemove, prepared.replace(detail, invalid)));
        }
        String longest = "Remove " + "x".repeat(75) + " from World Clock.";
        assertEquals(100, longest.length());
        assertNotNull(ThinNotesObservation.preparedReview(clock, withRemove, prepared.replace(detail, longest)));
        assertNull(ThinNotesObservation.preparedReview(clock, withRemove, prepared.replace(detail, longest.replace("x ", "xx "))));
    }

    // spec/app/clock/timers.md, "Story: Run multiple countdown timers"
    @Test public void admitsOnlyTheFixedTimerActionsAlongsideClockNavigation() {
        var policy = AlphaSuitePolicy.defaults();
        var clock = new ThinNotesObservation.Profile(policy.ruleForView("Clock"), ThinNotesObservation.APP_ACTION);
        var otherCarrier = new ThinNotesObservation.Profile(clock.app(), ThinNotesObservation.ACTION);
        var files = new ThinNotesObservation.Profile(policy.ruleForView("Files"), ThinNotesObservation.APP_ACTION);
        String pause = """
            {"role":"button","label":"Pause","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2"}
            """.strip();
        String navigation = """
            {"role":"tab","label":"Timers"},
            {"role":"button","label":"New timer","id":"21d7c33a-9d67-4247-9ec7-b3ec42cad453"}
            """.strip();
        String template = """
            {"protocol":"ai.alphacompute.screen.v1","view":"clock","layer":"clock-timers","revision":3,"controls":[%s]}
            """;
        var paused = ThinNotesObservation.offer(clock, template.formatted(navigation + "," + pause));
        assertNotNull(paused);
        assertEquals("Timers", paused.publicTitle());
        assertEquals(List.of("Timers", "New timer", "Pause"),
            paused.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertNotNull(ThinNotesObservation.offer(clock, template.formatted(navigation)));
        assertNull(ThinNotesObservation.offer(otherCarrier, template.formatted(pause)));
        assertNull(ThinNotesObservation.offer(files, template.formatted(pause).replace("\"clock\"", "\"files\"")));
        assertNull(ThinNotesObservation.offer(clock, template.formatted(pause).replace("clock-timers", "clock-alarms")));
        assertNotNull(ThinNotesObservation.offer(clock, template.formatted(pause).replace("clock-timers", "clock-stopwatch")));
        assertNull(ThinNotesObservation.offer(clock, template.formatted(pause + "," + pause)));
        assertNull(ThinNotesObservation.offer(clock, template.formatted(pause.replace("button", "field"))));
        assertNull(ThinNotesObservation.offer(clock, template.formatted("{\"role\":\"button\",\"label\":\"Pause\"}")));
        String resume = pause.replace("Pause", "Resume").replace("c54c40df-7eb4-4cfe-ad11-6095294b63c2", "d1222868-ee84-4b79-8f3b-85504961a3b0");
        var transitions = ThinNotesObservation.offer(clock, template.formatted(navigation + "," + pause + "," + resume));
        assertNotNull(transitions);
        assertEquals(List.of("Timers", "New timer", "Pause", "Resume"),
            transitions.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertNull(ThinNotesObservation.offer(clock, template.formatted(resume).replace("clock-timers", "clock-alarms")));
        assertNotNull(ThinNotesObservation.offer(clock, template.formatted(resume).replace("clock-timers", "clock-stopwatch")));
        String first = pause.replace("Pause", "Pause timer in row 1");
        String second = pause.replace("Pause", "Pause timer in row 2").replace("b63c2", "b63c3");
        String resumeThird = resume.replace("Resume", "Resume timer in row 3");
        String numbered = template.formatted(navigation + "," + first + "," + second + "," + resumeThird);
        var rows = ThinNotesObservation.offer(clock, numbered);
        assertNotNull(rows);
        assertEquals(List.of("Timers", "New timer", "Pause timer in row 1", "Pause timer in row 2", "Resume timer in row 3"),
            rows.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertNotNull(ThinNotesObservation.offer(clock, template.formatted(first + "," + second + "," + resume)));
        assertNotNull(ThinNotesObservation.offer(clock, template.formatted(pause + "," + resumeThird)));
        assertNull(ThinNotesObservation.offer(clock, template.formatted(pause + "," + second)));
        assertNull(ThinNotesObservation.offer(clock, template.formatted(resumeThird + "," + pause.replace("Pause", "Resume"))));
        assertNotNull(ThinNotesObservation.offer(clock, numbered.replace("row 3", "row 16")));
        assertNull(ThinNotesObservation.offer(clock, numbered.replace("row 3", "row 17")));
        assertNull(ThinNotesObservation.offer(clock, numbered.replace("row 3", "row 2")));
        assertNull(ThinNotesObservation.offer(clock, numbered.replace("Pause timer in row 2", "Pause")));
        assertNull(ThinNotesObservation.offer(clock, numbered.replace("clock-timers", "clock-stopwatch")));
        assertNull(ThinNotesObservation.offer(otherCarrier, numbered));
        for (String other : List.of("Pause Private title", "Resume Private title", "Pause timer in row 0", "Pause timer in row 02", "Start", "Reset", "Delete timer", "Add 1 minute", "Open alarm settings")) {
            assertNull(ThinNotesObservation.offer(clock, template.formatted(pause.replace("Pause", other))));
        }
        for (String extra : List.of("\"value\":\"Private title\"", "\"disabled\":true", "\"consequence\":\"outward\"")) {
            assertNull(ThinNotesObservation.offer(clock, template.formatted(pause.substring(0, pause.length() - 1) + "," + extra + "}")));
        }
    }

    @Test public void admitsOnlyFixedAndNumberedEditActionsAlongsideAlarmNavigation() {
        var policy = AlphaSuitePolicy.defaults();
        var clock = new ThinNotesObservation.Profile(policy.ruleForView("Clock"), ThinNotesObservation.APP_ACTION);
        var otherCarrier = new ThinNotesObservation.Profile(clock.app(), ThinNotesObservation.ACTION);
        var files = new ThinNotesObservation.Profile(policy.ruleForView("Files"), ThinNotesObservation.APP_ACTION);
        String template = """
            {"protocol":"ai.alphacompute.screen.v1","view":"clock","layer":"clock-alarms","revision":3,"controls":[%s]}
            """;
        String navigation = """
            {"role":"tab","label":"World","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2"},
            {"role":"tab","label":"Alarms"},
            {"role":"tab","label":"Timers","id":"21d7c33a-9d67-4247-9ec7-b3ec42cad453"},
            {"role":"tab","label":"Stopwatch","id":"d1222868-ee84-4b79-8f3b-85504961a3b0"},
            {"role":"button","label":"Add alarm","id":"d1222868-ee84-4b79-8f3b-85504961a3b1"}
            """.strip();
        String edit = """
            {"role":"button","label":"Edit alarm","id":"d1222868-ee84-4b79-8f3b-85504961a3b2"}
            """.strip();
        String offered = template.formatted(navigation + "," + edit);
        var observed = ThinNotesObservation.offer(clock, offered);
        assertNotNull(observed);
        assertEquals("Alarms", observed.publicTitle());
        assertEquals(List.of("World", "Alarms", "Timers", "Stopwatch", "Add alarm", "Edit alarm"),
            observed.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertNotNull(ThinNotesObservation.offer(clock, template.formatted(navigation)));
        assertNull(ThinNotesObservation.offer(otherCarrier, offered));
        assertNull(ThinNotesObservation.offer(files, offered.replace("\"view\":\"clock\"", "\"view\":\"files\"")));
        assertNull(ThinNotesObservation.offer(clock, offered.replace("clock-alarms", "clock-world")));
        assertNull(ThinNotesObservation.offer(clock, offered.replace("clock-alarms", "clock-alarm-edit")));
        assertNull(ThinNotesObservation.offer(clock, template.formatted(edit + "," + edit.replace("61a3b2", "61a3b3"))));
        assertNull(ThinNotesObservation.offer(clock, template.formatted(edit.replace("button", "field"))));
        assertNull(ThinNotesObservation.offer(clock, template.formatted("{\"role\":\"button\",\"label\":\"Edit alarm\"}")));
        String first = edit.replace("Edit alarm", "Edit alarm in row 1");
        String second = edit.replace("Edit alarm", "Edit alarm in row 2").replace("61a3b2", "61a3b3");
        String numbered = template.formatted(navigation + "," + first + "," + second);
        var rows = ThinNotesObservation.offer(clock, numbered);
        assertNotNull(rows);
        assertEquals(List.of("World", "Alarms", "Timers", "Stopwatch", "Add alarm", "Edit alarm in row 1", "Edit alarm in row 2"),
            rows.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertNotNull(ThinNotesObservation.offer(clock, numbered.replace("row 2", "row 64")));
        assertNull(ThinNotesObservation.offer(clock, numbered.replace("row 2", "row 65")));
        assertNull(ThinNotesObservation.offer(clock, numbered.replace("Edit alarm in row 2", "Edit alarm")));
        assertNull(ThinNotesObservation.offer(clock, numbered.replace("clock-alarms", "clock-world")));
        assertNull(ThinNotesObservation.offer(files, numbered.replace("\"view\":\"clock\"", "\"view\":\"files\"").replace("clock-alarms", "files-root")));
        assertNull(ThinNotesObservation.offer(clock, numbered.replace("\"button\",\"label\":\"Edit alarm in row 2\"", "\"toggle\",\"label\":\"Edit alarm in row 2\"")));
        for (String label : List.of("Edit alarm at 09:15", "Edit alarm in row 0", "Edit alarm in row 02", "Delete alarm", "Enable alarm", "Dismiss alarm", "Save")) {
            assertNull(ThinNotesObservation.offer(clock, template.formatted(edit.replace("Edit alarm", label))));
        }
        for (String extra : List.of("\"value\":\"09:15\"", "\"disabled\":true", "\"consequence\":\"outward\"")) {
            assertNull(ThinNotesObservation.offer(clock, template.formatted(edit.substring(0, edit.length() - 1) + "," + extra + "}")));
        }
    }

    @Test public void photosFocusIsLimitedToCurrentMediaPreviewActions() {
        var policy = AlphaSuitePolicy.defaults();
        var photos = new ThinNotesObservation.Profile(policy.ruleForView("Photos"), ThinNotesObservation.APP_ACTION);
        var files = new ThinNotesObservation.Profile(policy.ruleForView("Files"), ThinNotesObservation.APP_ACTION);
        var borrowed = new ThinNotesObservation.Profile(photos.app(), ThinNotesObservation.APP_ACTION, true);
        var wrongCarrier = new ThinNotesObservation.Profile(photos.app(), ThinNotesObservation.ACTION);
        Map.of("photos-viewer-loading", "Loading preview", "photos-viewer-failed", "Preview unavailable",
            "photos-viewer-hidden", "Viewer controls hidden", "photos-viewer-actions", "Photo actions").forEach((layer, title) -> {
                String status = """
                    {"protocol":"ai.alphacompute.screen.v1","view":"photos","layer":"%s","revision":6,"controls":[]}
                    """.formatted(layer);
                assertEquals(new ThinNotesObservation.Offer(6, layer, List.of(), title), ThinNotesObservation.offer(photos, status));
                assertNull(ThinNotesObservation.offer(borrowed, status));
                assertNull(ThinNotesObservation.offer(wrongCarrier, status));
                assertNull(ThinNotesObservation.offer(files, status.replace("\"photos\"", "\"files\"")));
                assertNull(ThinNotesObservation.offer(photos, status.replace("[]", "[{\"role\":\"button\",\"label\":\"Back from photo\"}]")));
                assertNull(ThinNotesObservation.offer(photos, status.replace("[]", "[],\"text\":\"private.jpg\"")));
            });
        for (String layer : List.of("photos-clip-viewer", "photos-still-viewer")) {
            String actions = """
                {"protocol":"ai.alphacompute.screen.v1","view":"photos","layer":"%s","revision":6,
                 "controls":[{"role":"button","label":"Photo actions","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2"}]}
                """.formatted(layer);
            assertNotNull(ThinNotesObservation.offer(photos, actions));
            assertNull(ThinNotesObservation.offer(borrowed, actions));
            assertNull(ThinNotesObservation.offer(wrongCarrier, actions));
            assertNull(ThinNotesObservation.offer(photos, actions.replace("viewer", "editor")));
            assertNull(ThinNotesObservation.offer(photos, actions.replace("button", "field")));
            assertNull(ThinNotesObservation.offer(photos, actions.replace(",\"id\":\"c54c40df-7eb4-4cfe-ad11-6095294b63c2\"", "")));
        }
        assertTrue(ThinNotesObservation.needsActionFocus(photos, "photos-clip-viewer", "button", "Edit video"));
        assertFalse(ThinNotesObservation.needsActionFocus(files, "photos-clip-viewer", "button", "Edit video"));
        assertFalse(ThinNotesObservation.needsActionFocus(photos, "photos-clip-editor", "button", "Edit video"));
        assertFalse(ThinNotesObservation.needsActionFocus(photos, "photos-clip-viewer", "field", "Edit video"));
        assertFalse(ThinNotesObservation.needsActionFocus(photos, "photos-clip-viewer", "button", "Save video copy"));
        assertTrue(ThinNotesObservation.needsActionFocus(photos, "photos-still-viewer", "button", "Edit photo"));
        assertTrue(ThinNotesObservation.needsActionFocus(photos, "photos-still-editor", "button", "Rotate"));
        assertFalse(ThinNotesObservation.needsActionFocus(files, "photos-still-editor", "button", "Rotate"));
        assertFalse(ThinNotesObservation.needsActionFocus(photos, "photos-still-viewer", "button", "Rotate"));
        assertFalse(ThinNotesObservation.needsActionFocus(photos, "photos-still-editor", "field", "Rotate"));
        for (String label : List.of("Original", "Vivid", "Warm", "Cool", "Mono", "Fade", "Noir")) {
            assertTrue(label, ThinNotesObservation.needsActionFocus(photos, "photos-still-editor", "toggle", label));
        }
        assertFalse(ThinNotesObservation.needsActionFocus(files, "photos-still-editor", "toggle", "Mono"));
        assertFalse(ThinNotesObservation.needsActionFocus(photos, "photos-still-viewer", "toggle", "Mono"));
        assertFalse(ThinNotesObservation.needsActionFocus(photos, "photos-still-editor", "button", "Mono"));
        assertFalse(ThinNotesObservation.needsActionFocus(photos, "photos-still-editor", "toggle", "mono"));
        assertTrue(ThinNotesObservation.needsActionFocus(photos, "photos-still-editor", "toggle", "Crop"));
        assertTrue(ThinNotesObservation.needsActionFocus(photos, "photos-crop", "button", "Cancel crop"));
        assertFalse(ThinNotesObservation.needsActionFocus(photos, "photos-still-editor", "button", "Crop"));
        assertTrue(ThinNotesObservation.needsActionFocus(photos, "photos-crop", "toggle", "Square crop"));
        assertTrue(ThinNotesObservation.needsActionFocus(photos, "photos-crop", "button", "Reset crop"));
        assertFalse(ThinNotesObservation.needsActionFocus(photos, "photos-crop", "button", "Square crop"));
        assertFalse(ThinNotesObservation.needsActionFocus(photos, "photos-crop", "button", "Apply crop"));
        assertFalse(ThinNotesObservation.needsActionFocus(photos, "photos-still-editor", "button", "Save copy"));
        assertFalse(ThinNotesObservation.needsActionFocus(photos, "photos-still-editor", "button", "Cancel edit"));
    }

    @Test public void requiresTheSignedClipEditorForTrimPlaybackControls() {
        var policy = AlphaSuitePolicy.defaults();
        var photos = new ThinNotesObservation.Profile(policy.ruleForView("Photos"), ThinNotesObservation.APP_ACTION);
        var wrongCarrier = new ThinNotesObservation.Profile(photos.app(), ThinNotesObservation.ACTION);
        var files = new ThinNotesObservation.Profile(policy.ruleForView("Files"), ThinNotesObservation.APP_ACTION);
        String offer = """
            {"protocol":"ai.alphacompute.screen.v1","view":"photos","layer":"photos-clip-editor","revision":8,
             "controls":[{"role":"button","label":"Preview trim","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2"}]}
            """;
        var start = ThinNotesObservation.offer(photos, offer);
        var pause = ThinNotesObservation.offer(photos, offer.replace("Preview trim", "Pause preview"));
        String closeOffer = offer.replace("Preview trim", "Close video editor");
        var close = ThinNotesObservation.offer(photos, closeOffer);
        assertNotNull(start);
        assertNotNull(pause);
        assertNotNull(close);
        assertEquals("Edit video", close.publicTitle());
        assertEquals("Close video editor", close.controls().getFirst().label());
        assertNull(ThinNotesObservation.offer(wrongCarrier, closeOffer));
        assertNull(ThinNotesObservation.offer(photos, closeOffer.replace("photos-clip-editor", "photos-clip-viewer")));
        assertEquals("Edit video", start.publicTitle());
        assertTrue(ThinNotesObservation.needsActionFocus(photos, start.layer(), "button", start.controls().getFirst().label()));
        assertTrue(ThinNotesObservation.needsActionFocus(photos, pause.layer(), "button", pause.controls().getFirst().label()));
        assertFalse(ThinNotesObservation.needsActionFocus(photos, "photos-clip-viewer", "button", "Preview trim"));
        assertNull(ThinNotesObservation.offer(wrongCarrier, offer));
        assertNull(ThinNotesObservation.offer(photos, offer.replace("photos-clip-editor", "photos-clip-viewer")));
        assertNull(ThinNotesObservation.offer(files, offer.replace("\"photos\"", "\"files\"")));
        assertNull(ThinNotesObservation.offer(photos, offer.replace("\"button\"", "\"field\"")));
        assertNull(ThinNotesObservation.offer(photos, offer.replace(",\"id\":\"c54c40df-7eb4-4cfe-ad11-6095294b63c2\"", "")));
    }

    @Test public void admitsUnsavedClipEditsOnlyInTheSignedClipEditor() {
        var policy = AlphaSuitePolicy.defaults();
        var photos = new ThinNotesObservation.Profile(policy.ruleForView("Photos"), ThinNotesObservation.APP_ACTION);
        var wrongCarrier = new ThinNotesObservation.Profile(photos.app(), ThinNotesObservation.ACTION);
        var files = new ThinNotesObservation.Profile(policy.ruleForView("Files"), ThinNotesObservation.APP_ACTION);
        String control = """
            {"role":"toggle","label":"Crop video","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2"}
            """.strip();
        String template = """
            {"protocol":"ai.alphacompute.screen.v1","view":"photos","layer":"photos-clip-editor","revision":8,"controls":[%s]}
            """;
        String offered = template.formatted(control);
        var parsed = ThinNotesObservation.offer(photos, offered);
        assertNotNull(parsed);
        assertEquals("Edit video", parsed.publicTitle());
        assertEquals("Crop video", parsed.controls().getFirst().label());
        assertEquals("toggle", parsed.controls().getFirst().role());
        assertNull(parsed.controls().getFirst().value());
        assertNull(ThinNotesObservation.offer(wrongCarrier, offered));
        assertNull(ThinNotesObservation.offer(files, offered.replace("\"photos\"", "\"files\"").replace("photos-clip-editor", "files-internal")));
        assertNull(ThinNotesObservation.offer(photos, offered.replace("photos-clip-editor", "photos-clip-viewer")));
        assertNull(ThinNotesObservation.offer(photos, offered.replace("photos-clip-editor", "photos-still-editor")));
        assertNull(ThinNotesObservation.offer(photos, offered.replace("\"toggle\"", "\"button\"")));
        assertNull(ThinNotesObservation.offer(photos, template.formatted("{\"role\":\"toggle\",\"label\":\"Crop video\"}")));
        for (String extra : List.of("\"value\":\"on\"", "\"disabled\":true", "\"consequence\":\"outward\"")) {
            assertNull(ThinNotesObservation.offer(photos, template.formatted(control.substring(0, control.length() - 1) + "," + extra + "}")));
        }
        String rotate = control.replace("Crop video", "Rotate video").replace("toggle", "button");
        String start = control.replace("Crop video", "Start seconds").replace("toggle", "field");
        String end = start.replace("Start seconds", "End seconds").replace("b63c2", "b63c3");
        var trim = ThinNotesObservation.offer(photos, template.formatted(start + "," + end));
        assertNotNull(trim);
        assertEquals(List.of("Start seconds", "End seconds"), trim.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertTrue(trim.controls().stream().allMatch(row -> row.value() == null && row.id() != null));
        assertNotNull(ThinNotesObservation.offer(photos, template.formatted(rotate)));
        assertNull(ThinNotesObservation.offer(photos, template.formatted(rotate).replace("photos-clip-editor", "photos-clip-viewer")));
        assertNull(ThinNotesObservation.offer(photos, template.formatted(start.replace("field", "toggle"))));
        assertNull(ThinNotesObservation.offer(wrongCarrier, template.formatted(start)));
        assertTrue(ThinNotesObservation.acceptsInput(photos, trim.layer(), "field", "Start seconds", "1.2"));
        assertTrue(ThinNotesObservation.acceptsInput(photos, trim.layer(), "field", "End seconds", "5"));
        assertFalse(ThinNotesObservation.acceptsInput(photos, "photos-clip-viewer", "field", "Start seconds", "1.2"));
        assertFalse(ThinNotesObservation.acceptsInput(photos, trim.layer(), "button", "Start seconds", "1.2"));
        assertFalse(ThinNotesObservation.acceptsInput(wrongCarrier, trim.layer(), "field", "Start seconds", "1.2"));
        for (String invalid : List.of("1.25", "NaN", "-1", "1e2", "2s", "2\n")) {
            assertFalse(ThinNotesObservation.acceptsInput(photos, trim.layer(), "field", "End seconds", invalid));
        }
    }

    @Test public void grantsTheLongerReadbackOnlyToSignedPlaybackStarts() {
        var policy = AlphaSuitePolicy.defaults();
        var photos = new ThinNotesObservation.Profile(policy.ruleForView("Photos"), ThinNotesObservation.APP_ACTION);
        var wrongCarrier = new ThinNotesObservation.Profile(policy.ruleForView("Photos"), ThinNotesObservation.ACTION);
        var files = new ThinNotesObservation.Profile(policy.ruleForView("Files"), ThinNotesObservation.APP_ACTION);
        assertTrue(ThinNotesObservation.startsMediaPlayback(photos, "photos-clip-viewer", "button", "Play video"));
        assertTrue(ThinNotesObservation.startsMediaPlayback(photos, "photos-clip-editor", "button", "Preview trim"));
        assertFalse(ThinNotesObservation.startsMediaPlayback(photos, "photos-clip-viewer", "button", "Pause video"));
        assertFalse(ThinNotesObservation.startsMediaPlayback(photos, "photos-clip-editor", "button", "Pause preview"));
        assertFalse(ThinNotesObservation.startsMediaPlayback(photos, "photos-clip-editor", "button", "Play video"));
        assertFalse(ThinNotesObservation.startsMediaPlayback(photos, "photos-clip-viewer", "field", "Play video"));
        assertFalse(ThinNotesObservation.startsMediaPlayback(wrongCarrier, "photos-clip-viewer", "button", "Play video"));
        assertFalse(ThinNotesObservation.startsMediaPlayback(files, "photos-clip-viewer", "button", "Play video"));
    }

    @Test public void givesTheExactStandaloneNewMessageTimeToOpenItsLocalDraft() {
        var policy = AlphaSuitePolicy.defaults();
        var messages = new ThinNotesObservation.Profile(policy.ruleForView("Messages"), ThinNotesObservation.APP_ACTION);
        var legacy = new ThinNotesObservation.Profile(policy.ruleForView("Messages"), ThinNotesObservation.ACTION);
        var notes = new ThinNotesObservation.Profile(policy.ruleForView("Notes"), ThinNotesObservation.APP_ACTION);
        assertTrue(ThinNotesObservation.opensLocalMessageDraft(messages, "messages-list", "button", "New message"));
        assertFalse(ThinNotesObservation.opensLocalMessageDraft(messages, "messages-list", "field", "New message"));
        assertFalse(ThinNotesObservation.opensLocalMessageDraft(messages, "messages-list", "button", "Search messages"));
        assertFalse(ThinNotesObservation.opensLocalMessageDraft(messages, "messages-search", "button", "New message"));
        assertFalse(ThinNotesObservation.opensLocalMessageDraft(legacy, "messages-list", "button", "New message"));
        assertFalse(ThinNotesObservation.opensLocalMessageDraft(notes, "messages-list", "button", "New message"));
    }

    @Test public void requiresTheSignedClipViewerForOriginalPlaybackControls() {
        var policy = AlphaSuitePolicy.defaults();
        var photos = new ThinNotesObservation.Profile(policy.ruleForView("Photos"), ThinNotesObservation.APP_ACTION);
        var wrongCarrier = new ThinNotesObservation.Profile(photos.app(), ThinNotesObservation.ACTION);
        var files = new ThinNotesObservation.Profile(policy.ruleForView("Files"), ThinNotesObservation.APP_ACTION);
        String shape = """
            {"protocol":"ai.alphacompute.screen.v1","view":"photos","layer":"photos-clip-viewer","revision":8,
             "controls":[{"role":"button","label":"%s","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2"}]}
            """;
        for (String label : List.of("Play video", "Pause video")) {
            String offer = shape.formatted(label);
            var playback = ThinNotesObservation.offer(photos, offer);
            assertNotNull(playback);
            assertEquals("Video", playback.publicTitle());
            assertEquals(label, playback.controls().getFirst().label());
            assertTrue(ThinNotesObservation.needsActionFocus(photos, playback.layer(), "button", label));
            assertFalse(ThinNotesObservation.needsActionFocus(wrongCarrier, playback.layer(), "button", label));
            assertFalse(ThinNotesObservation.needsActionFocus(photos, "photos-clip-editor", "button", label));
            assertNull(ThinNotesObservation.offer(wrongCarrier, offer));
            assertNull(ThinNotesObservation.offer(photos, offer.replace("photos-clip-viewer", "photos-clip-editor")));
            assertNull(ThinNotesObservation.offer(files, offer.replace("\"photos\"", "\"files\"")));
            assertNull(ThinNotesObservation.offer(photos, offer.replace("\"button\"", "\"field\"")));
            assertNull(ThinNotesObservation.offer(photos, offer.replace(",\"id\":\"c54c40df-7eb4-4cfe-ad11-6095294b63c2\"", "")));
        }
        String soundShape = shape.replace("\"button\"", "\"toggle\"");
        String id = "c54c40df-7eb4-4cfe-ad11-6095294b63c2";
        String seek = "Video position";
        String field = shape.formatted(seek).replace("\"button\"", "\"field\"");
        var position = ThinNotesObservation.offer(photos, field);
        assertNotNull(position);
        assertEquals("Video", position.publicTitle());
        assertEquals(List.of(new ThinNotesObservation.Control(id, "field", seek, null, false, null)), position.controls());
        var borrowed = new ThinNotesObservation.Profile(photos.app(), ThinNotesObservation.APP_ACTION, true);
        for (var refused : List.of(borrowed, files, wrongCarrier)) {
            assertNull(ThinNotesObservation.offer(refused, field.replace("\"photos\"", "\"" + refused.app().id() + "\"")));
            assertFalse(ThinNotesObservation.acceptsInput(refused, position.layer(), "field", seek, "1.2"));
        }
        for (String layer : List.of("photos-clip-editor", "photos-still-viewer", "photos-camera-video")) {
            assertNull(ThinNotesObservation.offer(photos, field.replace(position.layer(), layer)));
            assertFalse(ThinNotesObservation.acceptsInput(photos, layer, "field", seek, "1.2"));
        }
        assertNull(ThinNotesObservation.offer(photos, shape.formatted(seek)));
        assertNull(ThinNotesObservation.offer(photos, field.replace(seek, "video position")));
        assertNull(ThinNotesObservation.offer(photos, field.replace(seek, "Video position: private.mp4")));
        assertNull(ThinNotesObservation.offer(photos, field.replace(",\"id\":\"" + id + "\"", "")));
        for (String extra : List.of("\"value\":\"1.2\"", "\"consequence\":\"outward\"", "\"disabled\":true")) {
            assertNull(ThinNotesObservation.offer(photos, field.replace("\"id\":", extra + ",\"id\":")));
        }
        String playAndSeek = field.replace("}]}", "},{\"role\":\"button\",\"label\":\"Play video\",\"id\":\"dc477777-58ab-4100-964a-8c8678f5dacd\"}]}");
        assertNotNull(ThinNotesObservation.offer(photos, playAndSeek));
        assertNull(ThinNotesObservation.offer(photos, playAndSeek.replace("Play video", "Pause video")));
        assertNull(ThinNotesObservation.offer(photos, playAndSeek.replace("Play video", seek).replace("button", "field")));
        assertFalse(ThinNotesObservation.acceptsInput(photos, position.layer(), "button", seek, "1.2"));
        for (String valid : List.of("0", "1.2", "5")) {
            assertTrue(ThinNotesObservation.acceptsInput(photos, position.layer(), "field", seek, valid));
        }
        for (String invalid : List.of("", "1.25", "NaN", "-1", "1e2", "2s", "2\n", "1".repeat(4_001))) {
            assertFalse(ThinNotesObservation.acceptsInput(photos, position.layer(), "field", seek, invalid));
        }
        for (String label : List.of("Mute video", "Unmute video")) {
            String offer = soundShape.formatted(label);
            var sound = ThinNotesObservation.offer(photos, offer);
            assertNotNull(sound);
            assertEquals("Video", sound.publicTitle());
            assertEquals(List.of(new ThinNotesObservation.Control(id, "toggle", label, null, false, null)), sound.controls());
            assertFalse(ThinNotesObservation.needsActionFocus(photos, sound.layer(), "toggle", label));
            assertFalse(ThinNotesObservation.startsMediaPlayback(photos, sound.layer(), "toggle", label));
            assertNull(ThinNotesObservation.offer(wrongCarrier, offer));
            assertNull(ThinNotesObservation.offer(photos, offer.replace("\"view\":\"photos\"", "\"view\":\"camera\"")));
            assertNull(ThinNotesObservation.offer(photos, offer.replace("photos-clip-viewer", "photos-clip-editor")));
            assertNull(ThinNotesObservation.offer(photos, offer.replace("photos-clip-viewer", "photos-still-viewer")));
            assertNull(ThinNotesObservation.offer(files, offer.replace("\"photos\"", "\"files\"").replace("photos-clip-viewer", "files-library")));
            assertNull(ThinNotesObservation.offer(photos, offer.replace("\"toggle\"", "\"button\"")));
            assertNull(ThinNotesObservation.offer(photos, offer.replace("\"toggle\"", "\"field\"")));
            assertNull(ThinNotesObservation.offer(photos, offer.replace(",\"id\":\"" + id + "\"", "")));
            assertNull(ThinNotesObservation.offer(photos, offer.replace(id, "private-video.mp4")));
            for (String extra : List.of("\"value\":\"on\"", "\"consequence\":\"outward\"", "\"disabled\":false", "\"disabled\":true")) {
                assertNull(ThinNotesObservation.offer(photos, offer.replace("\"id\":", extra + ",\"id\":")));
            }
        }
        String muted = soundShape.formatted("Mute video");
        assertNull(ThinNotesObservation.offer(photos, muted.replace("Mute video", "mute video")));
        assertNull(ThinNotesObservation.offer(files, muted.replace("\"photos\"", "\"files\"")
            .replace("photos-clip-viewer", "files-library").replace("Mute video", "UNMUTE VIDEO")));
        String playback = muted.replace("}]}", "},{\"role\":\"button\",\"label\":\"Play video\",\"id\":\"dc477777-58ab-4100-964a-8c8678f5dacd\"}]}");
        var withPlayback = ThinNotesObservation.offer(photos, playback);
        assertNotNull(withPlayback);
        assertEquals(List.of("Mute video", "Play video"), withPlayback.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertNull(ThinNotesObservation.offer(photos, playback.replace("\"button\",\"label\":\"Play video\"",
            "\"toggle\",\"label\":\"Unmute video\"")));
    }

    @Test public void admitsOnlyTheExactBorrowedCameraPreviewAndItsVisibleMediaControls() {
        String activity = AlphaCameraCaptureHandoff.PHOTOS_CAPTURE_ACTIVITY;
        String photos = AlphaCameraCaptureHandoff.PHOTOS_PACKAGE;
        String photoLayer = AlphaCameraCaptureHandoff.PHOTO_LAYER;
        String videoLayer = AlphaCameraCaptureHandoff.VIDEO_LAYER;
        var borrowed = ThinNotesObservation.profileFor(photos, activity);
        var normal = ThinNotesObservation.profileFor(photos, AlphaSuitePolicy.THIN_ACTIVITY);
        assertNotNull(borrowed);
        assertNotNull(normal);
        assertTrue(borrowed.cameraCapture());
        assertFalse(normal.cameraCapture());
        assertEquals(ThinNotesObservation.APP_ACTION, borrowed.carrier());
        assertNull(ThinNotesObservation.profileFor(AlphaCameraCaptureHandoff.CAMERA_PACKAGE, activity));
        assertNull(ThinNotesObservation.profileFor(photos, activity + "Lookalike"));

        String wire = """
            {"protocol":"ai.alphacompute.screen.v1","view":"photos","layer":"%s","revision":8,"controls":[%s]}
            """;
        String playId = "c54c40df-7eb4-4cfe-ad11-6095294b63c2";
        String soundId = "dc477777-58ab-4100-964a-8c8678f5dacd";
        String play = """
            {"role":"button","label":"Play video","id":"%s"}
            """.formatted(playId).strip();
        String mute = """
            {"role":"toggle","label":"Mute video","id":"%s"}
            """.formatted(soundId).strip();
        var still = ThinNotesObservation.offer(borrowed, wire.formatted(photoLayer, ""));
        assertNotNull(still);
        assertEquals("Camera photo", still.publicTitle());
        assertEquals(List.of(), still.controls());
        String backId = "3af51aa6-0ed4-4f5e-b203-0102b28c1af7";
        String back = play.replace(playId, backId).replace("Play video", "Back to Camera");
        var stillBack = ThinNotesObservation.offer(borrowed, wire.formatted(photoLayer, back));
        assertNotNull(stillBack);
        assertEquals(List.of(new ThinNotesObservation.Control(backId, "button", "Back to Camera", null, false)), stillBack.controls());
        assertTrue(ThinNotesObservation.returnsToCamera(borrowed, photoLayer, "button", "Back to Camera"));
        assertTrue(ThinNotesObservation.returnsToCamera(borrowed, videoLayer, "button", "Back to Camera"));
        assertFalse(ThinNotesObservation.returnsToCamera(normal, videoLayer, "button", "Back to Camera"));
        assertFalse(ThinNotesObservation.returnsToCamera(borrowed, videoLayer, "toggle", "Back to Camera"));
        assertFalse(ThinNotesObservation.returnsToCamera(borrowed, "photos-clip-viewer", "button", "Back to Camera"));
        assertNull(ThinNotesObservation.offer(borrowed, wire.formatted(videoLayer, back + "," + back.replace(backId, playId))));
        var video = ThinNotesObservation.offer(borrowed, wire.formatted(videoLayer, play + "," + mute + "," + back));
        assertNotNull(video);
        assertEquals("Camera video", video.publicTitle());
        assertEquals(List.of(new ThinNotesObservation.Control(playId, "button", "Play video", null, false),
            new ThinNotesObservation.Control(soundId, "toggle", "Mute video", null, false),
            new ThinNotesObservation.Control(backId, "button", "Back to Camera", null, false)), video.controls());
        assertEquals(List.of(), ThinNotesObservation.offer(borrowed, wire.formatted(videoLayer, "")).controls());
        String paused = play.replace("Play video", "Pause video");
        String unmute = mute.replace("Mute video", "Unmute video");
        assertNotNull(ThinNotesObservation.offer(borrowed, wire.formatted(videoLayer, paused + "," + unmute)));
        assertTrue(ThinNotesObservation.needsActionFocus(borrowed, videoLayer, "button", "Play video"));
        assertTrue(ThinNotesObservation.needsActionFocus(borrowed, videoLayer, "button", "Pause video"));
        assertTrue(ThinNotesObservation.startsMediaPlayback(borrowed, videoLayer, "button", "Play video"));
        assertFalse(ThinNotesObservation.startsMediaPlayback(borrowed, videoLayer, "button", "Pause video"));
        assertFalse(ThinNotesObservation.needsActionFocus(borrowed, videoLayer, "toggle", "Mute video"));
        assertFalse(ThinNotesObservation.startsMediaPlayback(normal, videoLayer, "button", "Play video"));
        assertFalse(ThinNotesObservation.startsMediaPlayback(borrowed, "photos-clip-viewer", "button", "Play video"));

        assertNull(ThinNotesObservation.offer(normal, wire.formatted(photoLayer, "")));
        assertNull(ThinNotesObservation.offer(normal, wire.formatted(videoLayer, play)));
        assertNull(ThinNotesObservation.offer(borrowed, wire.formatted(photoLayer, play)));
        assertNull(ThinNotesObservation.offer(borrowed, wire.formatted("photos-clip-viewer", play)));
        assertNull(ThinNotesObservation.offer(borrowed, wire.formatted("photos-library-grid", "")));
        assertNull(ThinNotesObservation.offer(borrowed, wire.formatted(videoLayer, play + "," + paused.replace(playId, soundId))));
        assertNull(ThinNotesObservation.offer(borrowed, wire.formatted(videoLayer, mute + "," + unmute.replace(soundId, playId))));
        assertNull(ThinNotesObservation.offer(borrowed, wire.formatted(videoLayer, play + "," + mute.replace(soundId, playId))));
        for (String label : List.of("Rewind video", "Save video", "Share", "Edit video", "play video")) {
            assertNull(ThinNotesObservation.offer(borrowed, wire.formatted(videoLayer, play.replace("Play video", label))));
        }
        for (String role : List.of("field", "toggle", "option", "link")) {
            assertNull(ThinNotesObservation.offer(borrowed, wire.formatted(videoLayer, play.replace("\"button\"", "\"" + role + "\""))));
        }
        for (String extra : List.of("\"value\":\"private\"", "\"disabled\":false", "\"consequence\":\"outward\"", "\"uri\":\"content://media/private\"")) {
            assertNull(ThinNotesObservation.offer(borrowed, wire.formatted(videoLayer, mute.replace("\"id\":", extra + ",\"id\":"))));
        }
        assertNull(ThinNotesObservation.offer(borrowed, wire.formatted(videoLayer, play.replace(playId, "private-name.mp4"))));
        assertNull(ThinNotesObservation.offer(borrowed, wire.formatted(videoLayer, play).replace("\"view\":", "\"title\":\"private-name.mp4\",\"view\":")));
    }

    @Test public void admitsOnlyFixedPlaybackSoundAndNavigationInSignedFilesMediaPreviews() {
        var policy = AlphaSuitePolicy.defaults();
        var files = new ThinNotesObservation.Profile(policy.ruleForView("Files"), ThinNotesObservation.APP_ACTION);
        var wrongCarrier = new ThinNotesObservation.Profile(files.app(), ThinNotesObservation.ACTION);
        var photos = new ThinNotesObservation.Profile(policy.ruleForView("Photos"), ThinNotesObservation.APP_ACTION);
        String wire = """
            {"protocol":"ai.alphacompute.screen.v1","view":"files","layer":"%s","revision":8,"controls":[%s]}
            """;
        String playbackId = "c54c40df-7eb4-4cfe-ad11-6095294b63c2";
        String soundId = "663c3eba-30a5-4ff3-8a43-0a37d8843c7e";
        String play = "{\"role\":\"button\",\"label\":\"Play %s\",\"id\":\"" + playbackId + "\"}";
        String mute = "{\"role\":\"toggle\",\"label\":\"Mute %s\",\"id\":\"" + soundId + "\"}";
        String navigation = """
            {"role":"button","label":"Close","id":"ec3e499e-8be7-43f9-bf11-fea89157951b"},
            {"role":"button","label":"File actions","id":"95b2707a-a6c1-439a-bc3d-4d62dc0efa92"}
            """;
        for (String kind : List.of("audio", "video")) {
            String layer = "files-preview-" + kind;
            String title = "audio".equals(kind) ? "Audio preview" : "Video preview";
            String start = play.formatted(kind);
            String pause = start.replace("Play", "Pause");
            String quiet = mute.formatted(kind);
            String restore = quiet.replace("Mute", "Unmute");
            var full = ThinNotesObservation.offer(files, wire.formatted(layer, navigation + "," + start + "," + quiet));
            assertNotNull(full);
            assertEquals(title, full.publicTitle());
            assertEquals(List.of("Close", "File actions", "Play " + kind, "Mute " + kind),
                full.controls().stream().map(ThinNotesObservation.Control::label).toList());
            assertEquals(List.of(), ThinNotesObservation.offer(files, wire.formatted(layer, "")).controls());
            assertEquals(playbackId, ThinNotesObservation.offer(files, wire.formatted(layer, pause)).controls().getFirst().id());
            assertEquals(List.of(new ThinNotesObservation.Control(soundId, "toggle", "Unmute " + kind, null, false)),
                ThinNotesObservation.offer(files, wire.formatted(layer, restore)).controls());
            assertTrue(ThinNotesObservation.needsActionFocus(files, layer, "button", "Play " + kind));
            assertTrue(ThinNotesObservation.needsActionFocus(files, layer, "button", "Pause " + kind));
            assertTrue(ThinNotesObservation.startsMediaPlayback(files, layer, "button", "Play " + kind));
            assertFalse(ThinNotesObservation.startsMediaPlayback(files, layer, "button", "Pause " + kind));
            assertFalse(ThinNotesObservation.needsActionFocus(files, layer, "button", "Close"));
            assertFalse(ThinNotesObservation.needsActionFocus(files, layer, "toggle", "Mute " + kind));
            assertFalse(ThinNotesObservation.startsMediaPlayback(files, layer, "toggle", "Unmute " + kind));
            assertFalse(ThinNotesObservation.needsActionFocus(wrongCarrier, layer, "button", "Play " + kind));
            assertFalse(ThinNotesObservation.startsMediaPlayback(photos, layer, "button", "Play " + kind));
            assertFalse(ThinNotesObservation.startsMediaPlayback(files, layer, "field", "Play " + kind));

            String wrongKind = "audio".equals(kind) ? "video" : "audio";
            assertNull(ThinNotesObservation.offer(files, wire.formatted(layer, play.formatted(wrongKind))));
            assertNull(ThinNotesObservation.offer(files, wire.formatted(layer, mute.formatted(wrongKind))));
            assertNull(ThinNotesObservation.offer(files, wire.formatted("files-preview", start)));
            assertNull(ThinNotesObservation.offer(files, wire.formatted("files-preview", quiet)));
            assertNull(ThinNotesObservation.offer(wrongCarrier, wire.formatted(layer, start)));
            assertNull(ThinNotesObservation.offer(wrongCarrier, wire.formatted(layer, quiet)));
            assertNull(ThinNotesObservation.offer(photos, wire.formatted(layer, start).replace("\"view\":\"files\"", "\"view\":\"photos\"")));
            assertNull(ThinNotesObservation.offer(photos, wire.formatted(layer, quiet).replace("\"view\":\"files\"", "\"view\":\"photos\"")));
            assertNull(ThinNotesObservation.offer(files, wire.formatted(layer, start + ","
                + pause.replace(playbackId, "10493082-3527-41bb-b2c8-441ee7b6ab92"))));
            assertNull(ThinNotesObservation.offer(files, wire.formatted(layer, start.replace("\"button\"", "\"field\""))));
            assertNull(ThinNotesObservation.offer(files, wire.formatted(layer, quiet.replace("\"toggle\"", "\"button\""))));
            assertNull(ThinNotesObservation.offer(files, wire.formatted(layer, quiet.replace("Mute", "mute"))));
            assertNull(ThinNotesObservation.offer(files, wire.formatted(layer, quiet + "," + restore.replace(soundId, playbackId))));
            assertNull(ThinNotesObservation.offer(files, wire.formatted(layer, start + "," + quiet.replace(soundId, playbackId))));
            assertNull(ThinNotesObservation.offer(files, wire.formatted(layer, start.replace("Play " + kind, "Rename private.mp4"))));
            for (String extra : List.of("\"value\":\"private\"", "\"disabled\":false", "\"consequence\":\"outward\"", "\"src\":\"content://private\"")) {
                assertNull(ThinNotesObservation.offer(files, wire.formatted(layer, start.replace("\"id\":", extra + ",\"id\":"))));
                assertNull(ThinNotesObservation.offer(files, wire.formatted(layer, quiet.replace("\"id\":", extra + ",\"id\":"))));
            }
            assertNull(ThinNotesObservation.offer(files, wire.formatted(layer, start).replace("\"view\":", "\"title\":\"private.mp4\",\"view\":")));
        }
    }

    @Test public void admitsFixedFileMenuTitlesAndTheirControls() {
        var policy = AlphaSuitePolicy.defaults();
        var files = new ThinNotesObservation.Profile(policy.ruleForView("Files"), ThinNotesObservation.APP_ACTION);
        var notes = new ThinNotesObservation.Profile(policy.ruleForView("Notes"), ThinNotesObservation.ACTION);
        String offered = """
            {"protocol":"ai.alphacompute.screen.v1","view":"files","layer":"files-preview-options","revision":8,"controls":[]}
            """;
        var parsed = ThinNotesObservation.offer(files, offered);
        assertNotNull(parsed);
        assertEquals("File actions", parsed.publicTitle());
        assertTrue(parsed.controls().isEmpty());
        assertNull(ThinNotesObservation.offer(files, offered.replace("files-preview-options", "files-library")));
        assertNull(ThinNotesObservation.offer(notes, offered.replace("\"view\":\"files\"", "\"view\":\"notes\"")));
        assertNull(ThinNotesObservation.offer(files, offered.replace("\"controls\":[]", "\"controls\":[],\"title\":\"notes.txt\"")));

        String handle = "c54c40df-7eb4-4cfe-ad11-6095294b63c2";
        String actions = offered.replace("[]", "[{\"role\":\"button\",\"label\":\"Details\",\"id\":\"" + handle + "\"}]");
        var menu = ThinNotesObservation.offer(files, actions);
        assertNotNull(menu);
        assertEquals("File actions", menu.publicTitle());
        assertEquals(handle, menu.controls().getFirst().id());

        String refresh = actions.replace("files-preview-options", "files-options").replace("\"Details\"", "\"Refresh\"");
        var filesOptions = ThinNotesObservation.offer(files, refresh);
        assertNotNull(filesOptions);
        assertEquals(handle, filesOptions.controls().getFirst().id());
        assertTrue(ThinNotesObservation.refreshesFiles(files, filesOptions.layer(), "button", "Refresh"));
        assertNull(ThinNotesObservation.offer(files, refresh.replace("files-options", "files-library")));
        assertNull(ThinNotesObservation.offer(files, refresh.replace("\"button\"", "\"field\"")));
        assertNull(ThinNotesObservation.offer(files, refresh.replace(",\"id\":\"" + handle + "\"", "")));
        assertNull(ThinNotesObservation.offer(notes, refresh.replace("\"view\":\"files\"", "\"view\":\"notes\"")));
        assertNull(ThinNotesObservation.offer(new ThinNotesObservation.Profile(files.app(), ThinNotesObservation.ACTION), refresh));

        String retry = refresh.replace("files-options", "files-library").replace("Refresh", "Retry");
        var failedHome = ThinNotesObservation.offer(files, retry);
        assertNotNull(failedHome);
        assertEquals(handle, failedHome.controls().getFirst().id());
        assertTrue(ThinNotesObservation.refreshesFiles(files, failedHome.layer(), "button", "Retry"));
        assertNull(ThinNotesObservation.offer(files, retry.replace("files-library", "files-options")));
        assertNull(ThinNotesObservation.offer(files, retry.replace("\"button\"", "\"field\"")));
        assertNull(ThinNotesObservation.offer(files, retry.replace(",\"id\":\"" + handle + "\"", "")));
        assertNull(ThinNotesObservation.offer(new ThinNotesObservation.Profile(files.app(), ThinNotesObservation.ACTION), retry));

        var app = files.app();
        var wrongFilePackage = new ThinNotesObservation.Profile(new AlphaSuitePolicy.AppRule(app.id(), app.view(), app.surface(),
            "com.example.files", app.agentRoutePrefixes(), app.cloudRoutePrefixes(), app.secureStoreSlots(), app.imageOnly()),
            ThinNotesObservation.APP_ACTION);
        for (String label : List.of("All files", "Downloads", "Images", "Videos", "Audio", "Documents", "Back")) {
            assertTrue(ThinNotesObservation.readsFilesListing(files, "files-library", "button", label));
            assertFalse(ThinNotesObservation.readsFilesListing(wrongFilePackage, "files-library", "button", label));
            assertFalse(ThinNotesObservation.readsFilesListing(files, "files-options", "button", label));
            assertFalse(ThinNotesObservation.readsFilesListing(files, "files-library", "field", label));
            assertFalse(ThinNotesObservation.readsFilesLibraryPosition(files, "files-library", "button", label));
        }
        for (String label : List.of("Open volume in position 2", "Open folder in position 2", "Open PDF in position 2",
            "Open image in position 2", "Open audio in position 2", "Open video in position 2", "Open text in position 2",
            "Go to folder in path position 2")) {
            String position = retry.replace("Retry", label);
            var positionOffer = ThinNotesObservation.offer(files, position);
            assertNotNull(positionOffer);
            assertEquals(new ThinNotesObservation.Control(handle, "button", label, null, false, null),
                positionOffer.controls().getFirst());
            assertTrue(ThinNotesObservation.readsFilesLibraryPosition(files, positionOffer.layer(), "button", label));
            assertNotNull(ThinNotesObservation.offer(files, position.replace("position 2", "position 999999999")));
            assertNull(ThinNotesObservation.offer(wrongFilePackage, position));
            assertNull(ThinNotesObservation.offer(files, position.replace(label, " " + label)));
            for (String malformed : List.of("0", "02", "-2", "1000000000", "Private folder", "2/private")) {
                assertNull(ThinNotesObservation.offer(files, position.replace("position 2", "position " + malformed)));
            }
            assertNull(ThinNotesObservation.offer(files, position.replace("files-library", "files-copy-to")));
            assertNull(ThinNotesObservation.offer(files, position.replace("files-library", "files-preview")));
            assertNull(ThinNotesObservation.offer(files, position.replace("\"button\"", "\"field\"")));
            assertNull(ThinNotesObservation.offer(files, position.replace(",\"id\":\"" + handle + "\"", "")));
            assertNull(ThinNotesObservation.offer(files, position.replace(handle, "private folder")));
            for (String extra : List.of("\"value\":\"private path\"", "\"consequence\":\"outward\"", "\"disabled\":true", "\"path\":\"private.pdf\"")) {
                assertNull(ThinNotesObservation.offer(files, position.replace("\"id\":", extra + ",\"id\":")));
            }
            assertNull(ThinNotesObservation.offer(notes, position.replace("\"view\":\"files\"", "\"view\":\"notes\"").replace("files-library", "notes-list")));
            assertNull(ThinNotesObservation.offer(new ThinNotesObservation.Profile(files.app(), ThinNotesObservation.ACTION), position));
        }
        assertNull(ThinNotesObservation.offer(files, retry.replace("Retry", "Open pdf in position 2")));
        assertNull(ThinNotesObservation.offer(files, retry.replace("Retry", "Open Image in position 2")));
        assertNull(ThinNotesObservation.offer(files, retry.replace("Retry", "Open Text in position 2")));
        assertNull(ThinNotesObservation.offer(files, retry.replace("Retry", "Open Audio in position 2")));
        assertNull(ThinNotesObservation.offer(files, retry.replace("Retry", "Open Video in position 2")));
        assertNull(ThinNotesObservation.offer(files, retry.replace("Retry", "go to folder in path position 2")));

        String browseStorage = refresh.replace("Refresh", "Browse storage");
        var browse = ThinNotesObservation.offer(files, browseStorage);
        assertNotNull(browse);
        assertEquals(handle, browse.controls().getFirst().id());
        assertNull(ThinNotesObservation.offer(files, browseStorage.replace("files-options", "files-library")));
        assertNull(ThinNotesObservation.offer(files, browseStorage.replace("\"button\"", "\"field\"")));
        assertNull(ThinNotesObservation.offer(files, browseStorage.replace(",\"id\":\"" + handle + "\"", "")));
        assertNull(ThinNotesObservation.offer(notes, browseStorage.replace("\"view\":\"files\"", "\"view\":\"notes\"")));
        assertNull(ThinNotesObservation.offer(new ThinNotesObservation.Profile(files.app(), ThinNotesObservation.ACTION), browseStorage));

        String select = browseStorage.replace("Browse storage", "Select");
        var selectOffer = ThinNotesObservation.offer(files, select);
        assertNotNull(selectOffer);
        assertEquals(handle, selectOffer.controls().getFirst().id());
        assertNull(ThinNotesObservation.offer(files, select.replace("files-options", "files-library")));
        assertNull(ThinNotesObservation.offer(files, select.replace("\"button\"", "\"field\"")));
        assertNull(ThinNotesObservation.offer(new ThinNotesObservation.Profile(files.app(), ThinNotesObservation.ACTION), select));

        String details = actions.replace("files-preview-options", "files-preview-details").replace("\"Details\"", "\"Close details\"");
        var card = ThinNotesObservation.offer(files, details);
        assertNotNull(card);
        assertEquals("File details", card.publicTitle());
        assertEquals(handle, card.controls().getFirst().id());
        assertNull(ThinNotesObservation.offer(files, offered.replace("files-preview-options", "files-preview-details")));
        assertNull(ThinNotesObservation.offer(files, details.replace("Close details", "Share")));

        String trashItem = details.replace("files-preview-details", "files-trash-item").replace("Close details", "Cancel");
        var binned = ThinNotesObservation.offer(files, trashItem);
        assertNotNull(binned);
        assertEquals("Trash item", binned.publicTitle());
        assertEquals(handle, binned.controls().getFirst().id());
        assertNull(ThinNotesObservation.offer(files, trashItem.replace("Cancel", "Restore")));
        assertNull(ThinNotesObservation.offer(files, trashItem.replace("Cancel", "Delete now")));
        assertNull(ThinNotesObservation.offer(files, trashItem.replace("\"button\"", "\"field\"")));
        assertNull(ThinNotesObservation.offer(files, trashItem.replace(",\"id\":\"" + handle + "\"", "")));
        assertNull(ThinNotesObservation.offer(files, trashItem.replace("}]",
            "},{\"role\":\"button\",\"label\":\"Cancel\",\"id\":\"b6f02767-5af6-4c56-8c31-4c483cec5859\"}]")));
        assertNull(ThinNotesObservation.offer(notes, trashItem.replace("\"view\":\"files\"", "\"view\":\"notes\"")));
        assertNull(ThinNotesObservation.offer(new ThinNotesObservation.Profile(files.app(), ThinNotesObservation.ACTION), trashItem));

        String emptyReview = trashItem.replace("files-trash-item", "files-trash-empty-review");
        var emptying = ThinNotesObservation.offer(files, emptyReview);
        assertNotNull(emptying);
        assertEquals("Empty Trash", emptying.publicTitle());
        assertEquals(handle, emptying.controls().getFirst().id());
        assertNull(ThinNotesObservation.offer(files, emptyReview.replace("Cancel", "Empty")));
        assertNull(ThinNotesObservation.offer(files, emptyReview.replace("\"button\"", "\"field\"")));
        assertNull(ThinNotesObservation.offer(files, emptyReview.replace(",\"id\":\"" + handle + "\"", "")));
        assertNull(ThinNotesObservation.offer(new ThinNotesObservation.Profile(files.app(), ThinNotesObservation.ACTION), emptyReview));

        String deleteReview = emptyReview.replace("files-trash-empty-review", "files-trash-delete-review");
        var deleting = ThinNotesObservation.offer(files, deleteReview);
        assertNotNull(deleting);
        assertEquals("Delete permanently", deleting.publicTitle());
        assertEquals(handle, deleting.controls().getFirst().id());
        assertNull(ThinNotesObservation.offer(files, deleteReview.replace("Cancel", "Delete")));
        assertNull(ThinNotesObservation.offer(files, deleteReview.replace("}]",
            "},{\"role\":\"button\",\"label\":\"Cancel\",\"id\":\"b6f02767-5af6-4c56-8c31-4c483cec5859\"}]")));
        assertNull(ThinNotesObservation.offer(notes, deleteReview.replace("\"view\":\"files\"", "\"view\":\"notes\"")));

        for (var prompt : Map.of("files-trash-move-review", "Move to Trash", "files-scan-discard-review", "Delete scan draft").entrySet()) {
            String review = trashItem.replace("files-trash-item", prompt.getKey());
            var cancel = new ThinNotesObservation.Control(handle, "button", "Cancel", null, false);
            assertEquals(new ThinNotesObservation.Offer(8, prompt.getKey(), List.of(cancel), prompt.getValue()),
                ThinNotesObservation.offer(files, review));
            assertNull(ThinNotesObservation.offer(files, offered.replace("files-preview-options", prompt.getKey())));
            assertNull(ThinNotesObservation.offer(files, review.replace("Cancel", "Delete")));
            assertNull(ThinNotesObservation.offer(files, review.replace("Cancel", "Move to Trash")));
            assertNull(ThinNotesObservation.offer(files, review.replace("\"button\"", "\"field\"")));
            assertNull(ThinNotesObservation.offer(files, review.replace(",\"id\":\"" + handle + "\"", "")));
            assertNull(ThinNotesObservation.offer(files, review.replace(handle, "private.txt")));
            assertNull(ThinNotesObservation.offer(wrongFilePackage, review));
            assertNull(ThinNotesObservation.offer(files, review.replace("}]",
                "},{\"role\":\"button\",\"label\":\"Delete\",\"id\":\"b6f02767-5af6-4c56-8c31-4c483cec5859\"}]")));
            for (String extra : List.of("\"value\":\"private.txt\"", "\"disabled\":true", "\"consequence\":\"destructive\"")) {
                assertNull(ThinNotesObservation.offer(files, review.replace("\"id\":", extra + ",\"id\":")));
            }
            assertNull(ThinNotesObservation.offer(notes, review.replace("\"view\":\"files\"", "\"view\":\"notes\"")));
            assertNull(ThinNotesObservation.offer(new ThinNotesObservation.Profile(files.app(), ThinNotesObservation.ACTION), review));
        }

        String document = offered.replace("files-preview-options", "files-scan-document");
        var scanner = ThinNotesObservation.offer(files, document);
        assertNotNull(scanner);
        assertEquals("Scan document", scanner.publicTitle());
        assertTrue(scanner.controls().isEmpty());
        var scanText = ThinNotesObservation.offer(files, document.replace("files-scan-document", "files-scan-text"));
        assertNotNull(scanText);
        assertEquals("Scan text", scanText.publicTitle());
        assertNull(ThinNotesObservation.offer(new ThinNotesObservation.Profile(files.app(), ThinNotesObservation.ACTION), document));
        String openScanner = details.replace("files-preview-details", "files-options").replace("Close details", "Scan document");
        assertEquals(handle, ThinNotesObservation.offer(files, openScanner).controls().getFirst().id());
        assertNull(ThinNotesObservation.offer(files, openScanner.replace("files-options", "files-library")));
        assertNull(ThinNotesObservation.offer(files, openScanner.replace("\"button\"", "\"field\"")));
        String closeScanner = details.replace("files-preview-details", "files-scan-document").replace("Close details", "Close document");
        assertEquals(handle, ThinNotesObservation.offer(files, closeScanner).controls().getFirst().id());
        assertNull(ThinNotesObservation.offer(files, closeScanner.replace("files-scan-document", "files-scan-text")));
        assertNull(ThinNotesObservation.offer(files, closeScanner.replace("Close document", "Capture page")));
        assertTrue(ThinNotesObservation.navigatesFilesScanner(files, "files-scan-document", "button", "Close document"));
        assertFalse(ThinNotesObservation.navigatesFilesScanner(notes, "files-scan-document", "button", "Close document"));
        String scannerAction = details.replace("files-preview-details", "files-scan-document").replace("Close details", "Searchable PDF");
        assertEquals(handle, ThinNotesObservation.offer(files, scannerAction).controls().getFirst().id());
        assertNull(ThinNotesObservation.offer(files, scannerAction.replace("Searchable PDF", "Save PDF")));
        assertNull(ThinNotesObservation.offer(files, scannerAction.replace("\"button\"", "\"field\"")));
        String correctPage = scannerAction.replace("Searchable PDF", "Correct page 20");
        assertEquals(handle, ThinNotesObservation.offer(files, correctPage).controls().getFirst().id());
        assertNull(ThinNotesObservation.offer(files, correctPage.replace("Correct page 20", "Correct page 21")));
        assertNull(ThinNotesObservation.offer(files, correctPage.replace("files-scan-document", "files-options")));
        String recognizePage = scannerAction.replace("Searchable PDF", "Read text on page 20");
        assertEquals(handle, ThinNotesObservation.offer(files, recognizePage).controls().getFirst().id());
        assertNull(ThinNotesObservation.offer(files, recognizePage.replace("page 20", "page 21")));
        assertNull(ThinNotesObservation.offer(files, recognizePage.replace("files-scan-document", "files-scan-text")));
        assertNull(ThinNotesObservation.offer(files, recognizePage.replace("\"button\"", "\"field\"")));
        String reorder = scannerAction.replace("Searchable PDF", "Move page 2 earlier")
            .replace("\"id\":", "\"consequence\":\"destructive\",\"id\":");
        for (String label : List.of("Move page 2 earlier", "Move page 20 earlier", "Move page 1 later", "Move page 19 later")) {
            var move = ThinNotesObservation.offer(files, reorder.replace("Move page 2 earlier", label));
            assertNotNull(move);
            assertEquals("Scan document", move.publicTitle());
            assertEquals(List.of(new ThinNotesObservation.Control(handle, "button", label, "destructive", false)), move.controls());
            assertEquals("destructive", ThinNotesObservation.ownerReviewConsequence(files, move.layer(), "button", label));
            assertTrue(ThinNotesObservation.handlesFilesScan(files, move.layer(), "button", label));
        }
        for (String label : List.of("Move page 1 earlier", "Move page 20 later", "Move page 21 earlier",
            "Move page 0 later", "Move page 02 earlier", "move page 2 earlier", "Move page 2 up", "Remove page 2")) {
            assertNull(ThinNotesObservation.offer(files, reorder.replace("Move page 2 earlier", label)));
        }
        var unreviewed = reorder.replace("\"consequence\":\"destructive\",", "");
        assertNull(ThinNotesObservation.offer(files, unreviewed));
        assertNull(ThinNotesObservation.offer(files, reorder.replace("destructive", "outward")));
        assertNull(ThinNotesObservation.offer(files, reorder.replace("\"button\"", "\"toggle\"")));
        assertNull(ThinNotesObservation.offer(files, reorder.replace("\"id\":", "\"disabled\":false,\"id\":")));
        assertNull(ThinNotesObservation.offer(files, reorder.replace("\"id\":", "\"src\":\"data:image/private\",\"id\":")));
        assertNull(ThinNotesObservation.offer(files, reorder.replace("files-scan-document", "files-scan-text")));
        assertNull(ThinNotesObservation.offer(files, unreviewed.replace("files-scan-document", "files-preview")));
        assertNull(ThinNotesObservation.offer(notes, reorder.replace("\"view\":\"files\"", "\"view\":\"notes\"")));
        assertNull(ThinNotesObservation.offer(new ThinNotesObservation.Profile(files.app(), ThinNotesObservation.ACTION), reorder));
        assertNull(ThinNotesObservation.ownerReviewConsequence(files, "files-scan-text", "button", "Move page 2 earlier"));
        assertFalse(ThinNotesObservation.handlesFilesScan(files, "files-scan-document", "field", "Move page 2 earlier"));
        String correction = correctPage.replace("files-scan-document", "files-scan-correction").replace("Correct page 20", "Cancel correction");
        var correctionReview = ThinNotesObservation.offer(files, correction);
        assertNotNull(correctionReview);
        assertEquals("Correct page edges", correctionReview.publicTitle());
        assertEquals(handle, correctionReview.controls().getFirst().id());
        assertNull(ThinNotesObservation.offer(files, correction.replace("Cancel correction", "Top left corner")));
        assertNull(ThinNotesObservation.offer(files, correction.replace("Cancel correction", "Apply")));
        assertNull(ThinNotesObservation.offer(files, correction.replace("files-scan-correction", "files-options")));
        String rotation = correction.replace("}]", "},{\"role\":\"button\",\"label\":\"Rotate 90°\",\"id\":\"b6f02767-5af6-4c56-8c31-4c483cec5859\"}]");
        assertEquals(2, ThinNotesObservation.offer(files, rotation).controls().size());
        assertNull(ThinNotesObservation.offer(files, rotation.replace("Rotate 90°", "Rotate 30°")));
        assertNull(ThinNotesObservation.offer(files, rotation.replace("Cancel correction", "Rotate 180°")));
        String correctionRetry = rotation.replace("}]", "},{\"role\":\"button\",\"label\":\"Try again\",\"id\":\"15f182d6-454b-4ae2-b646-a0211fe43ca8\"}]");
        assertEquals(3, ThinNotesObservation.offer(files, correctionRetry).controls().size());
        assertNull(ThinNotesObservation.offer(files, correctionRetry.replace("Try again", "Rotate 180°")));
        assertNull(ThinNotesObservation.offer(files, correctionRetry.replace("files-scan-correction", "files-options")));
        String scanLinks = scannerAction.replace("Searchable PDF", "Review links on page 20");
        assertEquals(handle, ThinNotesObservation.offer(files, scanLinks).controls().getFirst().id());
        assertNull(ThinNotesObservation.offer(files, scanLinks.replace("page 20", "page 21")));
        assertNull(ThinNotesObservation.offer(files, scanLinks.replace("files-scan-document", "files-options")));
        String linksReview = scanLinks.replace("files-scan-document", "files-scan-links").replace("Review links on page 20", "Close links");
        var scanLinkOffer = ThinNotesObservation.offer(files, linksReview);
        assertNotNull(scanLinkOffer);
        assertEquals("Scanned links", scanLinkOffer.publicTitle());
        assertEquals(handle, scanLinkOffer.controls().getFirst().id());
        assertNull(ThinNotesObservation.offer(files, linksReview.replace("Close links", "https://scan-review.invalid/private-doc")));
        assertNull(ThinNotesObservation.offer(files, linksReview.replace("files-scan-links", "files-options")));
        String searchable = details.replace("files-preview-details", "files-scan-searchable-review").replace("Close details", "Cancel searchable PDF");
        var review = ThinNotesObservation.offer(files, searchable);
        assertNotNull(review);
        assertEquals("Review text", review.publicTitle());
        assertEquals(handle, review.controls().getFirst().id());
        assertNull(ThinNotesObservation.offer(files, searchable.replace("Cancel searchable PDF", "Save reviewed searchable PDF")));
        assertNull(ThinNotesObservation.offer(files, searchable.replace("\"button\"", "\"field\"")));
        assertNull(ThinNotesObservation.offer(files, searchable.replace("files-scan-searchable-review", "files-scan-document")));
        assertNull(ThinNotesObservation.offer(notes, searchable.replace("\"view\":\"files\"", "\"view\":\"notes\"")));
        String lines = searchable.replace("}]", "},{\"role\":\"field\",\"label\":\"Page 2 line 7\",\"id\":\"b6f02767-5af6-4c56-8c31-4c483cec5859\"}]");
        var lineOffer = ThinNotesObservation.offer(files, lines);
        assertNotNull(lineOffer);
        assertEquals("Page 2 line 7", lineOffer.controls().getLast().label());
        assertNull(lineOffer.controls().getLast().value());
        assertTrue(ThinNotesObservation.acceptsInput(files, lineOffer.layer(), "field", "Page 2 line 7", "One\tline"));
        assertFalse(ThinNotesObservation.acceptsInput(files, lineOffer.layer(), "field", "Page 2 line 7", "Two\nlines"));
        assertFalse(ThinNotesObservation.acceptsInput(files, lineOffer.layer(), "field", "Page 2 line 7", "x".repeat(4_001)));
        assertNull(ThinNotesObservation.offer(files, lines.replace("Page 2 line 7", "Page 21 line 7")));
        assertNull(ThinNotesObservation.offer(files, lines.replace("\"label\":\"Page 2 line 7\"", "\"label\":\"Page 2 line 7\",\"value\":\"Private OCR text\"")));

        String nestedDraft = offered.replace("files-preview-options", "files-destination-folder-draft").replace("[]",
            "[{\"role\":\"field\",\"label\":\"Name\",\"id\":\"" + handle + "\"},"
                + "{\"role\":\"button\",\"label\":\"Cancel\",\"id\":\"b6f02767-5af6-4c56-8c31-4c483cec5859\"}]");
        var folderDraft = ThinNotesObservation.offer(files, nestedDraft);
        assertNotNull(folderDraft);
        assertEquals("New folder", folderDraft.publicTitle());
        assertEquals(handle, folderDraft.controls().getFirst().id());
        assertEquals("Cancel", folderDraft.controls().getLast().label());
        assertNull(ThinNotesObservation.offer(files, nestedDraft.replace("Cancel", "Create")));
        assertNull(ThinNotesObservation.offer(files, nestedDraft.replace("\"field\"", "\"button\"")));
        assertNull(ThinNotesObservation.offer(files, nestedDraft.replace(",\"id\":\"" + handle + "\"", "")));
        assertNull(ThinNotesObservation.offer(new ThinNotesObservation.Profile(files.app(), ThinNotesObservation.ACTION), nestedDraft));

        String filter = actions.replace("files-preview-options", "files-filter")
            .replace("\"button\",\"label\":\"Details\"", "\"field\",\"label\":\"Filter\"");
        var form = ThinNotesObservation.offer(files, filter);
        assertNotNull(form);
        assertEquals("Filter files", form.publicTitle());
        assertEquals(handle, form.controls().getFirst().id());
        assertNull(ThinNotesObservation.offer(files, filter.replace("\"field\"", "\"button\"")));
        assertNotNull(ThinNotesObservation.offer(files, filter.replace("\"field\"", "\"button\"").replace("\"Filter\"", "\"Apply filter\"")));
        assertNull(ThinNotesObservation.offer(files, filter.replace("\"Filter\"", "\"Apply filter\"")));
        assertNull(ThinNotesObservation.offer(files, filter.replace("\"Filter\"", "\"Folder contents\"")));
        assertNull(ThinNotesObservation.offer(notes, filter.replace("\"view\":\"files\"", "\"view\":\"notes\"")));

        String selection = actions.replace("files-preview-options", "files-selection").replace("\"Details\"", "\"Cancel selection\"");
        var selected = ThinNotesObservation.offer(files, selection);
        assertNotNull(selected);
        assertEquals("File selection", selected.publicTitle());
        assertEquals(handle, selected.controls().getFirst().id());
        assertNull(ThinNotesObservation.offer(files, selection.replace("files-selection", "files-library")));
        assertNull(ThinNotesObservation.offer(files, selection.replace("\"button\"", "\"field\"")));
        assertNull(ThinNotesObservation.offer(files, selection.replace("Cancel selection", "Copy")));
        assertNull(ThinNotesObservation.offer(files, selection.replace("\"revision\":8", "\"revision\":8,\"title\":\"Receipts.txt\"")));
        assertNull(ThinNotesObservation.offer(notes, selection.replace("\"view\":\"files\"", "\"view\":\"notes\"")));
        assertNull(ThinNotesObservation.offer(new ThinNotesObservation.Profile(policy.ruleForView("Files"), ThinNotesObservation.ACTION), selection));

        String emptySelection = selection.replace("files-selection", "files-selection-empty");
        var empty = ThinNotesObservation.offer(files, emptySelection);
        assertNotNull(empty);
        assertEquals("File selection", empty.publicTitle());
        assertEquals(handle, empty.controls().getFirst().id());
        assertNull(ThinNotesObservation.offer(files, emptySelection.replace("Cancel selection", "Select all")));
        assertNull(ThinNotesObservation.offer(files, emptySelection.replace("Cancel selection", "Select private file")));
        assertNull(ThinNotesObservation.offer(notes, emptySelection.replace("\"view\":\"files\"", "\"view\":\"notes\"")));
        assertNull(ThinNotesObservation.offer(new ThinNotesObservation.Profile(files.app(), ThinNotesObservation.ACTION), emptySelection));

        String selectAllControl = ", {\"role\":\"button\",\"label\":\"Select all\",\"id\":\"ba1cd2d7-56da-40d2-bc5d-1d50bac09ca8\"}]}";
        String withSelectAll = emptySelection.replace("]}", selectAllControl);
        var choosing = ThinNotesObservation.offer(files, withSelectAll);
        assertNotNull(choosing);
        assertEquals(List.of("Cancel selection", "Select all"), choosing.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertNotNull(ThinNotesObservation.offer(files, withSelectAll.replace("files-selection-empty", "files-selection")));
        assertNull(ThinNotesObservation.offer(files, withSelectAll.replace("Select all", "Move all")));
        assertNull(ThinNotesObservation.offer(files, withSelectAll.replace("Select all", "Cancel selection")));
        assertNull(ThinNotesObservation.offer(new ThinNotesObservation.Profile(files.app(), ThinNotesObservation.ACTION), withSelectAll));
        assertNull(ThinNotesObservation.offer(files, emptySelection.replace("files-selection-empty", "files-library").replace("Cancel selection", "Select all")));

        String singleSelection = selection.replace("files-selection", "files-selection-single");
        String withRename = singleSelection.replace("]}", ", {\"role\":\"button\",\"label\":\"Rename\",\"id\":\"d64d7c77-fac8-4167-9545-aaf41791b290\"}]}");
        var single = ThinNotesObservation.offer(files, withRename);
        assertNotNull(single);
        assertEquals("File selection", single.publicTitle());
        assertEquals(List.of("Cancel selection", "Rename"), single.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertNotNull(ThinNotesObservation.offer(files, singleSelection));
        assertNull(ThinNotesObservation.offer(files, singleSelection.replace("Cancel selection", "Rename")));
        assertNull(ThinNotesObservation.offer(files, withRename.replace("Rename", "Copy")));
        assertNull(ThinNotesObservation.offer(files, withRename.replace("Rename", "Cancel selection")));
        assertNull(ThinNotesObservation.offer(files, withRename.replace("files-selection-single", "files-selection-empty")));
        assertNull(ThinNotesObservation.offer(new ThinNotesObservation.Profile(files.app(), ThinNotesObservation.ACTION), singleSelection));

        String withDetails = withRename.replace("]}", ", {\"role\":\"button\",\"label\":\"Details\",\"id\":\"1ca123df-2bfa-4e30-9344-7ca55f6815a2\"}]}");
        var selectedWithDetails = ThinNotesObservation.offer(files, withDetails);
        assertNotNull(selectedWithDetails);
        assertEquals(List.of("Cancel selection", "Rename", "Details"), selectedWithDetails.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertNull(ThinNotesObservation.offer(files, withDetails.replace("\"Details\"", "\"Rename\"")));
        assertNull(ThinNotesObservation.offer(files, withDetails.replace("\"Details\"", "\"Open private.txt\"")));
        var selectedWithSelectAll = ThinNotesObservation.offer(files, withDetails.replace("]}", selectAllControl));
        assertNotNull(selectedWithSelectAll);
        assertEquals(4, selectedWithSelectAll.controls().size());

        String selectedDetails = singleSelection.replace("files-selection-single", "files-selection-details").replace("Cancel selection", "Close details");
        var selectedCard = ThinNotesObservation.offer(files, selectedDetails);
        assertNotNull(selectedCard);
        assertEquals("File details", selectedCard.publicTitle());
        assertEquals(handle, selectedCard.controls().getFirst().id());
        assertNull(ThinNotesObservation.offer(files, selectedDetails.replace("Close details", "Share")));
        assertNull(ThinNotesObservation.offer(files, selectedDetails.replace("\"button\"", "\"field\"")));
        assertNull(ThinNotesObservation.offer(files, selectedDetails.replace("\"revision\":8", "\"revision\":8,\"title\":\"private.txt\"")));
        assertNull(ThinNotesObservation.offer(new ThinNotesObservation.Profile(files.app(), ThinNotesObservation.ACTION), selectedDetails));

        String copy = selection.replace("files-selection", "files-copy-to").replace("Cancel selection", "Cancel");
        var destination = ThinNotesObservation.offer(files, copy);
        assertNotNull(destination);
        assertEquals("Copy to", destination.publicTitle());
        assertEquals(handle, destination.controls().getFirst().id());
        assertNull(ThinNotesObservation.offer(files, copy.replace("\"button\"", "\"field\"")));
        assertNull(ThinNotesObservation.offer(files, copy.replace("Cancel", "Copy here")));
        assertNull(ThinNotesObservation.offer(files, copy.replace("Cancel", "Open private folder")));
        assertNull(ThinNotesObservation.offer(files, copy.replace("\"revision\":8", "\"revision\":8,\"title\":\"Receipts\"")));
        assertNull(ThinNotesObservation.offer(notes, copy.replace("\"view\":\"files\"", "\"view\":\"notes\"")));
        assertNull(ThinNotesObservation.offer(new ThinNotesObservation.Profile(policy.ruleForView("Files"), ThinNotesObservation.ACTION), copy));

        String move = copy.replace("files-copy-to", "files-move-to");
        var moveDestination = ThinNotesObservation.offer(files, move);
        assertNotNull(moveDestination);
        assertEquals("Move to", moveDestination.publicTitle());
        assertEquals(handle, moveDestination.controls().getFirst().id());
        assertNull(ThinNotesObservation.offer(files, move.replace("Cancel", "Move here")));
        assertNull(ThinNotesObservation.offer(files, move.replace("Cancel", "Open private folder")));
        assertNull(ThinNotesObservation.offer(notes, move.replace("\"view\":\"files\"", "\"view\":\"notes\"")));

        String parentControl = selectAllControl.replace("Select all", "Parent folder");
        for (String chooser : List.of(copy, move)) {
            String navigation = chooser.replace("]}", parentControl);
            var readOnlyChooser = ThinNotesObservation.offer(files, navigation);
            assertNotNull(readOnlyChooser);
            assertEquals(List.of("Cancel", "Parent folder"), readOnlyChooser.controls().stream().map(ThinNotesObservation.Control::label).toList());
            assertNull(ThinNotesObservation.offer(files, chooser.replace("Cancel", "Parent folder")));
            assertNull(ThinNotesObservation.offer(files, navigation.replace("Parent folder", "Open private folder")));
            assertNull(ThinNotesObservation.offer(files, navigation.replace("Parent folder", "Cancel")));
            assertNull(ThinNotesObservation.offer(files, navigation.replace("Parent folder\"", "Parent folder\",\"value\":\"private folder\"")));
            assertNull(ThinNotesObservation.offer(new ThinNotesObservation.Profile(files.app(), ThinNotesObservation.ACTION), navigation));
        }
        assertNull(ThinNotesObservation.offer(files, actions.replace("files-preview-options", "files-library").replace("Details", "Parent folder")));

        String share = copy.replace("files-copy-to", "files-share").replace("Cancel", "Close share");
        var shareSheet = ThinNotesObservation.offer(files, share);
        assertNotNull(shareSheet);
        assertEquals("Share", shareSheet.publicTitle());
        assertEquals(List.of(new ThinNotesObservation.Control(handle, "button", "Close share", null, false)), shareSheet.controls());
        assertNull(ThinNotesObservation.offer(files, share.replace("Close share", "Share to an app")));
        assertNull(ThinNotesObservation.offer(files, share.replace("\"button\"", "\"field\"")));
        assertNull(ThinNotesObservation.offer(files, share.replace("\"label\":\"Close share\"", "\"label\":\"Close share\",\"value\":\"private.txt\"")));
        assertNull(ThinNotesObservation.offer(files, share.replace("files-share", "files-selection")));
        assertNull(ThinNotesObservation.offer(notes, share.replace("\"view\":\"files\"", "\"view\":\"notes\"")));
        assertNull(ThinNotesObservation.offer(new ThinNotesObservation.Profile(files.app(), ThinNotesObservation.ACTION), share));
    }

    @Test public void describesTheSettingsPrivacyNotificationsRoundTripWithOnlyItsNavigation() {
        var policy = AlphaSuitePolicy.defaults();
        var settings = new ThinNotesObservation.Profile(policy.ruleForView("Settings"), ThinNotesObservation.APP_ACTION);
        var wrongCarrier = new ThinNotesObservation.Profile(settings.app(), ThinNotesObservation.ACTION);
        var files = new ThinNotesObservation.Profile(policy.ruleForView("Files"), ThinNotesObservation.APP_ACTION);
        String offered = """
            {"protocol":"ai.alphacompute.screen.v1","view":"settings","layer":"settings-app-permissions","revision":8,"controls":[]}
            """;
        var permissions = ThinNotesObservation.offer(settings, offered);
        assertNotNull(permissions);
        assertEquals("App permissions", permissions.publicTitle());
        assertTrue(permissions.controls().isEmpty());
        assertNull(ThinNotesObservation.offer(wrongCarrier, offered));
        assertNull(ThinNotesObservation.offer(files, offered.replace("\"view\":\"settings\"", "\"view\":\"files\"")));
        assertNull(ThinNotesObservation.offer(settings, offered.replace("settings-app-permissions", "settings-privacy")));
        assertNull(ThinNotesObservation.offer(settings, offered.replace("\"controls\":[]", "\"controls\":[],\"text\":\"Microphone Allowed\"")));
        String id = "c54c40df-7eb4-4cfe-ad11-6095294b63c2";
        String back = offered.replace("[]", "[{\"role\":\"button\",\"label\":\"Back to Privacy\",\"id\":\"" + id + "\"}]");
        var withBack = ThinNotesObservation.offer(settings, back);
        assertNotNull(withBack);
        assertEquals("App permissions", withBack.publicTitle());
        assertEquals(List.of(new ThinNotesObservation.Control(id, "button", "Back to Privacy", null, false)), withBack.controls());
        assertNull(ThinNotesObservation.offer(wrongCarrier, back));
        assertNull(ThinNotesObservation.offer(files, back.replace("\"view\":\"settings\"", "\"view\":\"files\"")));
        assertNull(ThinNotesObservation.offer(settings, back.replace("Back to Privacy", "Back to General")));
        assertNull(ThinNotesObservation.offer(settings, back.replace("Back to Privacy", "Camera")));
        assertNull(ThinNotesObservation.offer(settings, back.replace("\"button\"", "\"field\"")));
        assertNull(ThinNotesObservation.offer(settings, back.replace(",\"id\":\"" + id + "\"", "")));
        assertNull(ThinNotesObservation.offer(settings, back.replace("}]", ",\"disabled\":true}]")));
        assertNull(ThinNotesObservation.offer(settings, back.replace("}]", "},{\"role\":\"button\",\"label\":\"Camera\"}]")));
        String opener = "{\"role\":\"button\",\"label\":\"Notifications\",\"id\":\"c54c40df-7eb4-4cfe-ad11-6095294b63c3\"}";
        String pair = back.replace("}]", "}," + opener + "]");
        var roundTrip = ThinNotesObservation.offer(settings, pair);
        assertNotNull(roundTrip);
        assertEquals(List.of("Back to Privacy", "Notifications"), roundTrip.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertNull(ThinNotesObservation.offer(settings, pair.replace("\"Notifications\"", "\"Notifications Allowed\"")));
        String nested = back.replace("settings-app-permissions", "settings-privacy-notifications");
        var notifications = ThinNotesObservation.offer(settings, nested);
        assertNotNull(notifications);
        assertEquals("Notifications", notifications.publicTitle());
        assertEquals(List.of(new ThinNotesObservation.Control(id, "button", "Back to Privacy", null, false)), notifications.controls());
        assertNull(ThinNotesObservation.offer(wrongCarrier, nested));
        assertNull(ThinNotesObservation.offer(files, nested.replace("\"view\":\"settings\"", "\"view\":\"files\"")));
        assertNull(ThinNotesObservation.offer(settings, nested.replace("Back to Privacy", "Back to General")));
        assertNull(ThinNotesObservation.offer(settings, nested.replace("Back to Privacy", "Private channel name")));
        assertNull(ThinNotesObservation.offer(settings, nested.replace("settings-privacy-notifications", "settings-notifications")));
        String privacyLayer = pair.replace("settings-app-permissions", "settings-privacy")
            .replace("Back to Privacy", "Back to Settings").replace("\"Notifications\"", "\"Permissions\"");
        var privacy = ThinNotesObservation.offer(settings, privacyLayer);
        assertNotNull(privacy);
        assertEquals("Privacy", privacy.publicTitle());
        assertEquals(List.of("Back to Settings", "Permissions"), privacy.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertNull(ThinNotesObservation.offer(wrongCarrier, privacyLayer));
        assertNull(ThinNotesObservation.offer(files, privacyLayer.replace("\"view\":\"settings\"", "\"view\":\"files\"")));
        assertNull(ThinNotesObservation.offer(settings, privacyLayer.replace("Back to Settings", "Back to Privacy")));
        assertNull(ThinNotesObservation.offer(settings, privacyLayer.replace("\"Permissions\"", "\"Password manager\"")));
        assertNull(ThinNotesObservation.offer(settings, privacyLayer.replace("\"button\"", "\"field\"")));
        String privacyRows = privacyLayer.replace("}]", "}," + opener.replace("Notifications", "Inbox").replace("b63c3", "b63c4")
            + "," + opener.replace("Notifications", "Calendar").replace("b63c3", "b63c5") + "]");
        var navigation = ThinNotesObservation.offer(settings, privacyRows);
        assertNotNull(navigation);
        assertEquals(List.of("Back to Settings", "Permissions", "Inbox", "Calendar"),
            navigation.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertNull(ThinNotesObservation.offer(wrongCarrier, privacyRows));
        assertNull(ThinNotesObservation.offer(settings, privacyRows.replace("Calendar", "Calendar edits")));
        assertNull(ThinNotesObservation.offer(settings, privacyRows.replace("Inbox", "Google & email")));
        assertNull(ThinNotesObservation.offer(settings, privacyRows.replace("Calendar", "Inbox")));
        assertNull(ThinNotesObservation.offer(settings, privacyRows.replace("\"Inbox\"", "\"Inbox\",\"value\":\"private@example.invalid\"")));
        assertNull(ThinNotesObservation.offer(settings, pair.replace("Notifications", "Calendar")));
        String calendarLayer = back.replace("settings-app-permissions", "settings-privacy-calendar");
        var calendar = ThinNotesObservation.offer(settings, calendarLayer);
        assertNotNull(calendar);
        assertEquals("Calendar", calendar.publicTitle());
        assertEquals(List.of(new ThinNotesObservation.Control(id, "button", "Back to Privacy", null, false)), calendar.controls());
        assertNull(ThinNotesObservation.offer(wrongCarrier, calendarLayer));
        assertNull(ThinNotesObservation.offer(files, calendarLayer.replace("\"view\":\"settings\"", "\"view\":\"files\"")));
        assertNull(ThinNotesObservation.offer(settings, calendarLayer.replace("Back to Privacy", "Google Calendar")));
        assertNull(ThinNotesObservation.offer(settings, calendarLayer.replace("Back to Privacy", "Permissions")));
        assertNull(ThinNotesObservation.offer(settings, calendarLayer.replace("\"revision\":8", "\"revision\":8,\"text\":\"Connected\"")));
        String inboxLayer = back.replace("settings-app-permissions", "settings-privacy-inbox");
        var inboxSettings = ThinNotesObservation.offer(settings, inboxLayer);
        assertNotNull(inboxSettings);
        assertEquals("Inbox", inboxSettings.publicTitle());
        assertEquals(List.of(new ThinNotesObservation.Control(id, "button", "Back to Privacy", null, false)), inboxSettings.controls());
        assertNull(ThinNotesObservation.offer(wrongCarrier, inboxLayer));
        var inbox = new ThinNotesObservation.Profile(policy.ruleForView("Inbox"), ThinNotesObservation.APP_ACTION);
        assertNull(ThinNotesObservation.offer(inbox, inboxLayer.replace("\"view\":\"settings\"", "\"view\":\"inbox\"")));
        assertNull(ThinNotesObservation.offer(settings, inboxLayer.replace("Back to Privacy", "Google & email")));
        assertNull(ThinNotesObservation.offer(settings, inboxLayer.replace("Back to Privacy", "Load images")));
        assertNull(ThinNotesObservation.offer(settings, inboxLayer.replace("\"revision\":8", "\"revision\":8,\"text\":\"private-inbox@example.invalid\"")));
        String displayLayer = back.replace("settings-app-permissions", "settings-display").replace("Back to Privacy", "Back to General");
        var display = ThinNotesObservation.offer(settings, displayLayer);
        assertNotNull(display);
        assertEquals("Display", display.publicTitle());
        assertEquals(List.of(new ThinNotesObservation.Control(id, "button", "Back to General", null, false)), display.controls());
        assertNull(ThinNotesObservation.offer(wrongCarrier, displayLayer));
        assertNull(ThinNotesObservation.offer(files, displayLayer.replace("\"view\":\"settings\"", "\"view\":\"files\"")));
        String currentChoices = displayLayer.replace("}]", "},{\"role\":\"option\",\"label\":\"Dark\"},{\"role\":\"toggle\",\"label\":\"115 percent\"}]");
        var withChoices = ThinNotesObservation.offer(settings, currentChoices);
        assertNotNull(withChoices);
        assertEquals(List.of("Back to General", "Dark", "115 percent"), withChoices.controls().stream().map(ThinNotesObservation.Control::label).toList());
        String networkLayer = displayLayer.replace("settings-display", "settings-network");
        var network = ThinNotesObservation.offer(settings, networkLayer);
        assertNotNull(network);
        assertEquals("Network", network.publicTitle());
        assertEquals(List.of(new ThinNotesObservation.Control(id, "button", "Back to General", null, false)), network.controls());
        assertNull(ThinNotesObservation.offer(wrongCarrier, networkLayer));
        assertNull(ThinNotesObservation.offer(files, networkLayer.replace("\"view\":\"settings\"", "\"view\":\"files\"")));
        assertNull(ThinNotesObservation.offer(settings, networkLayer.replace("Back to General", "Scan again")));
        assertNull(ThinNotesObservation.offer(settings, networkLayer.replace("Back to General", "Join Fixture private Wi-Fi")));
        assertNull(ThinNotesObservation.offer(settings, networkLayer.replace("\"revision\":8", "\"revision\":8,\"text\":\"Fixture private Wi-Fi\"")));
        String setup = displayLayer.replace("settings-display", "settings-carrier");
        String setupRow = setup.replace("settings-carrier", "settings-general").replace("Back to General", "Carrier & SIM setup");
        assertNotNull(ThinNotesObservation.offer(settings, setupRow));
        assertNull(ThinNotesObservation.offer(settings, setupRow.replace("settings-general", "settings-top")));
        assertNull(ThinNotesObservation.offer(wrongCarrier, setupRow));
        var guidance = ThinNotesObservation.offer(settings, setup);
        assertNotNull(guidance);
        assertEquals("Carrier & SIM setup", guidance.publicTitle());
        assertEquals(List.of(new ThinNotesObservation.Control(id, "button", "Back to General", null, false)), guidance.controls());
        assertNull(ThinNotesObservation.offer(wrongCarrier, setup));
        assertNull(ThinNotesObservation.offer(files, setup.replace("\"view\":\"settings\"", "\"view\":\"files\"")));
        assertNull(ThinNotesObservation.offer(settings, setup.replace("Back to General", "Show identifiers")));
        assertNull(ThinNotesObservation.offer(settings, setup.replace("}]", ",\"value\":\"private carrier\"}]")));
        assertNull(ThinNotesObservation.offer(settings, setup.replace("\"revision\":8", "\"revision\":8,\"text\":\"private carrier\"")));
        String phoneLayer = displayLayer.replace("settings-display", "settings-phone");
        var phoneSettings = ThinNotesObservation.offer(settings, phoneLayer);
        assertNotNull(phoneSettings);
        assertEquals("Phone", phoneSettings.publicTitle());
        assertEquals(List.of(new ThinNotesObservation.Control(id, "button", "Back to General", null, false)), phoneSettings.controls());
        assertNull(ThinNotesObservation.offer(wrongCarrier, phoneLayer));
        assertNull(ThinNotesObservation.offer(files, phoneLayer.replace("\"view\":\"settings\"", "\"view\":\"files\"")));
        assertNull(ThinNotesObservation.offer(settings, phoneLayer.replace("Back to General", "Mobile network")));
        assertNull(ThinNotesObservation.offer(settings, phoneLayer.replace("Back to General", "Set as default phone app")));
        assertNull(ThinNotesObservation.offer(settings, phoneLayer.replace("}]", ",\"value\":\"+14155550199\"}]")));
        assertNull(ThinNotesObservation.offer(settings, phoneLayer.replace("\"revision\":8", "\"revision\":8,\"text\":\"tel:+14155550199\"")));
    }

    @Test public void describesOrdinaryTrashWithOnlyItsFilesBackControl() {
        var policy = AlphaSuitePolicy.defaults();
        var files = new ThinNotesObservation.Profile(policy.ruleForView("Files"), ThinNotesObservation.APP_ACTION);
        var oldCarrier = new ThinNotesObservation.Profile(files.app(), ThinNotesObservation.ACTION);
        var notes = new ThinNotesObservation.Profile(policy.ruleForView("Notes"), ThinNotesObservation.ACTION);
        String handle = "c54c40df-7eb4-4cfe-ad11-6095294b63c2";
        String shell = """
            {"protocol":"ai.alphacompute.screen.v1","view":"files","layer":"files-trash","revision":8,"controls":[%s]}
            """;
        String back = "{\"role\":\"button\",\"label\":\"Files\",\"id\":\"" + handle + "\"}";
        var offer = ThinNotesObservation.offer(files, shell.formatted(back));
        assertNotNull(offer);
        assertEquals("Trash", offer.publicTitle());
        assertEquals(List.of(new ThinNotesObservation.Control(handle, "button", "Files", null, false)), offer.controls());
        for (String label : List.of("Empty", "Restore all", "Private file.txt")) {
            assertNull(ThinNotesObservation.offer(files, shell.formatted(back.replace("Files", label))));
        }
        assertNull(ThinNotesObservation.offer(files, shell.formatted("")));
        assertNull(ThinNotesObservation.offer(files, shell.formatted(back + "," + back.replace("Files", "Restore all"))));
        assertNull(ThinNotesObservation.offer(files, shell.formatted(back.replace("button", "field"))));
        assertNull(ThinNotesObservation.offer(files, shell.formatted("{\"role\":\"button\",\"label\":\"Files\"}")));
        assertNull(ThinNotesObservation.offer(oldCarrier, shell.formatted(back)));
        assertNull(ThinNotesObservation.offer(notes, shell.formatted(back).replace("\"view\":\"files\"", "\"view\":\"notes\"")));
    }

    @Test public void describesTheOpenPhotoAlbumWithOnlyItsPublicControls() {
        var photos = new ThinNotesObservation.Profile(AlphaSuitePolicy.defaults().ruleForView("Photos"), ThinNotesObservation.APP_ACTION);
        var otherCarrier = new ThinNotesObservation.Profile(photos.app(), ThinNotesObservation.ACTION);
        String offered = """
            {"protocol":"ai.alphacompute.screen.v1","view":"photos","layer":"photos-album-grid","revision":8,"controls":[]}
            """;
        var album = ThinNotesObservation.offer(photos, offered);
        assertNotNull(album);
        assertEquals("Photo album", album.publicTitle());
        assertTrue(album.controls().isEmpty());
        assertNull(ThinNotesObservation.offer(otherCarrier, offered));
        assertNull(ThinNotesObservation.offer(photos, offered.replace("photos-album-grid", "photos-sections")));
        assertNull(ThinNotesObservation.offer(photos, offered.replace("\"controls\":[]", "\"controls\":[],\"title\":\"Private album fixture\"")));
        assertNull(ThinNotesObservation.offer(photos, offered.replace("[]", "[{\"role\":\"button\",\"label\":\"Private photo fixture\"}]")));

        String handle = "c54c40df-7eb4-4cfe-ad11-6095294b63c2";
        String back = "{\"role\":\"button\",\"label\":\"Back to albums\",\"id\":\"" + handle + "\"}";
        String withBack = offered.replace("[]", "[" + back + "]");
        var mounted = ThinNotesObservation.offer(photos, withBack);
        assertNotNull(mounted);
        assertEquals("Photo album", mounted.publicTitle());
        assertEquals(List.of(new ThinNotesObservation.Control(handle, "button", "Back to albums", null, false)), mounted.controls());
        assertNull(ThinNotesObservation.offer(otherCarrier, withBack));
        assertNull(ThinNotesObservation.offer(photos, withBack.replace("Back to albums", "Private photo fixture")));
        assertNull(ThinNotesObservation.offer(photos, withBack.replace("\"button\"", "\"field\"")));
        assertNull(ThinNotesObservation.offer(photos, offered.replace("[]", "[" + back + "," + back + "]")));
        String tools = back.replace("Back to albums", "Photos tools").replace(handle, "644ec0a6-e56e-4ed4-aaf0-53b384d24285");
        var full = ThinNotesObservation.offer(photos, offered.replace("[]", "[" + back + "," + tools + "]"));
        assertNotNull(full);
        assertEquals(List.of("Back to albums", "Photos tools"), full.controls().stream().map(ThinNotesObservation.Control::label).toList());

        String mediaLabel = "Open media in position 1";
        String mediaId = "95b2707a-a6c1-439a-bc3d-4d62dc0efa92";
        String lastLabel = "Open media in position 999999999";
        String lastId = "95b2707a-a6c1-439a-bc3d-4d62dc0efa93";
        String media = back.replace("Back to albums", mediaLabel).replace(handle, mediaId);
        String lastMedia = media.replace(mediaLabel, lastLabel).replace(mediaId, lastId);
        String albumWithMedia = offered.replace("[]", "[" + String.join(",", back, tools, media, lastMedia) + "]");
        var visibleItems = ThinNotesObservation.offer(photos, albumWithMedia);
        assertNotNull(visibleItems);
        assertEquals("Photo album", visibleItems.publicTitle());
        assertEquals(List.of("Back to albums", "Photos tools", mediaLabel, lastLabel), visibleItems.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertEquals(new ThinNotesObservation.Control(mediaId, "button", mediaLabel, null, false), visibleItems.controls().get(2));
        assertTrue(ThinNotesObservation.opensPhotoAlbumMedia(photos, visibleItems.layer(), "button", mediaLabel));
        assertNull(ThinNotesObservation.offer(otherCarrier, albumWithMedia));
        var capture = ThinNotesObservation.profileFor(AlphaCameraCaptureHandoff.PHOTOS_PACKAGE, AlphaCameraCaptureHandoff.PHOTOS_CAPTURE_ACTIVITY);
        assertNull(ThinNotesObservation.offer(capture, albumWithMedia));
        var files = ThinNotesObservation.profileFor("ai.alphacompute.files", AlphaSuitePolicy.THIN_ACTIVITY);
        assertNull(ThinNotesObservation.offer(files, albumWithMedia.replace("\"view\":\"photos\"", "\"view\":\"files\"").replace("photos-album-grid", "files-library")));
        for (String layer : List.of("photos-sections", "photos-library-grid", "photos-still-viewer", "photos-clip-viewer")) {
            assertNull(ThinNotesObservation.offer(photos, albumWithMedia.replace("photos-album-grid", layer)));
        }
        for (String invalid : List.of("Open media in position 0", "Open media in position 01", "Open media in position 1000000000",
            "Open media in position 1 private name", "open media in position 1", " Open media in position 1", lastLabel)) {
            assertNull(ThinNotesObservation.offer(photos, albumWithMedia.replace(mediaLabel + "\"", invalid + "\"")));
        }
        for (String metadata : List.of("\"value\":\"private name\"", "\"uri\":\"content://private\"", "\"disabled\":false", "\"consequence\":\"outward\"")) {
            assertNull(ThinNotesObservation.offer(photos, albumWithMedia.replace(media, media.replace("\"id\":", metadata + ",\"id\":"))));
        }
        assertNull(ThinNotesObservation.offer(photos, albumWithMedia.replace(media, media.replace("\"button\"", "\"field\""))));
        assertNull(ThinNotesObservation.offer(photos, albumWithMedia.replace(",\"id\":\"" + mediaId + "\"", "")));
        assertNull(ThinNotesObservation.offer(photos, albumWithMedia.replace(mediaId, lastId)));

        var controls = new ArrayList<>(List.of(back, tools));
        for (int ordinal = 1; ordinal <= 59; ordinal++) {
            controls.add(media.replace(mediaLabel, "Open media in position " + ordinal).replace(mediaId, new UUID(0L, ordinal).toString()));
        }
        var maximum = ThinNotesObservation.offer(photos, offered.replace("[]", "[" + String.join(",", controls.subList(0, 60)) + "]"));
        assertNotNull(maximum);
        assertEquals(60, maximum.controls().size());
        assertNull(ThinNotesObservation.offer(photos, offered.replace("[]", "[" + String.join(",", controls) + "]")));
    }

    @Test public void photosNewAlbumOffersOnlyItsCurrentLocalDraft() {
        var policy = AlphaSuitePolicy.defaults();
        var photos = new ThinNotesObservation.Profile(policy.ruleForView("Photos"), ThinNotesObservation.APP_ACTION);
        var otherCarrier = new ThinNotesObservation.Profile(photos.app(), ThinNotesObservation.ACTION);
        var files = new ThinNotesObservation.Profile(policy.ruleForView("Files"), ThinNotesObservation.APP_ACTION);
        String tool = """
            {"protocol":"ai.alphacompute.screen.v1","view":"photos","layer":"photos-albums-tools","revision":6,
              "controls":[{"role":"button","label":"New album","id":"644ec0a6-e56e-4ed4-aaf0-53b384d24285"}]}
            """;
        var menu = ThinNotesObservation.offer(photos, tool);
        assertNotNull(menu);
        assertEquals("Photos tools", menu.publicTitle());
        assertNull(ThinNotesObservation.offer(photos, tool.replace("New album", "Rename album")));
        assertNull(ThinNotesObservation.offer(photos, tool.replace("New album", "Delete album")));

        String draft = """
            {"protocol":"ai.alphacompute.screen.v1","view":"photos","layer":"photos-new-album","revision":7,
              "controls":[{"role":"field","label":"Album name","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2"},
                          {"role":"button","label":"Cancel","id":"bdeca617-7afb-4242-905f-ca38754fbceb"}]}
            """;
        var editor = ThinNotesObservation.offer(photos, draft);
        assertNotNull(editor);
        assertEquals("New album", editor.publicTitle());
        assertEquals(List.of("Album name", "Cancel"), editor.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertNull(ThinNotesObservation.offer(otherCarrier, draft));
        assertNull(ThinNotesObservation.offer(files, draft.replace("\"view\":\"photos\"", "\"view\":\"files\"")));
        assertNull(ThinNotesObservation.offer(photos, draft.replace("Cancel", "Save")));
        assertNull(ThinNotesObservation.offer(photos, draft.replace("\"field\"", "\"button\"")));
        assertTrue(ThinNotesObservation.acceptsInput(photos, editor.layer(), "field", "Album name", "A".repeat(80)));
        assertFalse(ThinNotesObservation.acceptsInput(photos, editor.layer(), "field", "Album name", "A".repeat(81)));
        assertFalse(ThinNotesObservation.acceptsInput(photos, editor.layer(), "field", "Album name", "First\nSecond"));
        assertTrue(ThinNotesObservation.needsActionFocus(photos, menu.layer(), "button", "New album"));
        assertTrue(ThinNotesObservation.needsActionFocus(photos, editor.layer(), "button", "Cancel"));
        assertFalse(ThinNotesObservation.needsActionFocus(photos, editor.layer(), "button", "Save"));
    }

    @Test public void photosRenameUsesOnlyTheSignedAlbumMenuAndLocalNameDraft() {
        var policy = AlphaSuitePolicy.defaults();
        var photos = new ThinNotesObservation.Profile(policy.ruleForView("Photos"), ThinNotesObservation.APP_ACTION);
        var wrongCarrier = new ThinNotesObservation.Profile(photos.app(), ThinNotesObservation.ACTION);
        var files = new ThinNotesObservation.Profile(policy.ruleForView("Files"), ThinNotesObservation.APP_ACTION);
        String menuOffer = """
            {"protocol":"ai.alphacompute.screen.v1","view":"photos","layer":"photos-album-tools","revision":8,
             "controls":[{"role":"button","label":"Select","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2"},
                         {"role":"button","label":"Rename album","id":"644ec0a6-e56e-4ed4-aaf0-53b384d24285"}]}
            """;
        var menu = ThinNotesObservation.offer(photos, menuOffer);
        assertNotNull(menu);
        assertEquals("Photos tools", menu.publicTitle());
        assertEquals(List.of("Select", "Rename album"), menu.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertTrue(ThinNotesObservation.needsActionFocus(photos, menu.layer(), "button", "Select"));
        assertTrue(ThinNotesObservation.needsActionFocus(photos, menu.layer(), "button", "Rename album"));
        assertNull(ThinNotesObservation.offer(wrongCarrier, menuOffer));
        assertNull(ThinNotesObservation.offer(photos, menuOffer.replace("Rename album", "Delete album")));

        String draftOffer = menuOffer.replace("photos-album-tools", "photos-rename-album")
            .replace("\"role\":\"button\",\"label\":\"Select\"", "\"role\":\"field\",\"label\":\"Album name\"")
            .replace("Rename album", "Cancel");
        var draft = ThinNotesObservation.offer(photos, draftOffer);
        assertNotNull(draft);
        assertEquals("Rename album", draft.publicTitle());
        assertEquals(List.of("Album name", "Cancel"), draft.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertTrue(ThinNotesObservation.needsActionFocus(photos, draft.layer(), "button", "Cancel"));
        assertTrue(ThinNotesObservation.acceptsInput(photos, draft.layer(), "field", "Album name", "A".repeat(80)));
        assertFalse(ThinNotesObservation.acceptsInput(photos, draft.layer(), "field", "Album name", "A".repeat(81)));
        assertFalse(ThinNotesObservation.acceptsInput(photos, draft.layer(), "field", "Album name", "A\nB"));
        assertNull(ThinNotesObservation.offer(wrongCarrier, draftOffer));
        assertNull(ThinNotesObservation.offer(files, draftOffer.replace("\"photos\"", "\"files\"")));
        assertNull(ThinNotesObservation.offer(photos, draftOffer.replace("Cancel", "Save")));
        assertNull(ThinNotesObservation.offer(photos, draftOffer.replace("Album name", "Fixture private album")));
    }

    @Test public void photosSelectionOffersOnlyItsTwoFixedSurfaceControls() {
        var policy = AlphaSuitePolicy.defaults();
        var photos = new ThinNotesObservation.Profile(policy.ruleForView("Photos"), ThinNotesObservation.APP_ACTION);
        var otherCarrier = new ThinNotesObservation.Profile(photos.app(), ThinNotesObservation.ACTION);
        var files = new ThinNotesObservation.Profile(policy.ruleForView("Files"), ThinNotesObservation.APP_ACTION);
        String menuOffer = """
            {"protocol":"ai.alphacompute.screen.v1","view":"photos","layer":"photos-selection-tools","revision":8,
              "controls":[{"role":"button","label":"Select","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2"}]}
            """;
        var menu = ThinNotesObservation.offer(photos, menuOffer);
        assertNotNull(menu);
        assertEquals("Photos tools", menu.publicTitle());
        assertEquals("Select", menu.controls().getFirst().label());
        assertTrue(ThinNotesObservation.needsActionFocus(photos, "photos-album-grid", "button", "Photos tools"));
        assertTrue(ThinNotesObservation.needsActionFocus(photos, menu.layer(), "button", "Select"));
        String grid = menuOffer.replace("photos-selection-tools", "photos-library-grid").replace("Select", "Photos tools");
        assertNotNull(ThinNotesObservation.offer(photos, grid));
        assertNull(ThinNotesObservation.offer(photos, grid.replace("Photos tools", "Fixture private photo")));
        assertNull(ThinNotesObservation.offer(photos, grid.replace("\"button\"", "\"tab\"")));
        assertTrue(ThinNotesObservation.needsActionFocus(photos, "photos-library-grid", "button", "Photos tools"));
        assertNull(ThinNotesObservation.offer(photos, menuOffer.replace("Select", "New album")));

        String selectionOffer = menuOffer.replace("photos-selection-tools", "photos-selection").replace("Select", "Cancel selection");
        var selection = ThinNotesObservation.offer(photos, selectionOffer);
        assertNotNull(selection);
        assertEquals("Select items", selection.publicTitle());
        assertEquals("Cancel selection", selection.controls().getFirst().label());
        assertTrue(ThinNotesObservation.needsActionFocus(photos, selection.layer(), "button", "Cancel selection"));
        assertNull(ThinNotesObservation.offer(otherCarrier, selectionOffer));
        assertNull(ThinNotesObservation.offer(files, selectionOffer.replace("\"photos\"", "\"files\"")));
        assertNull(ThinNotesObservation.offer(photos, selectionOffer.replace("\"button\"", "\"field\"")));
        for (var candidate : List.of("Select all", "Share", "Delete", "Fixture private photo")) {
            assertNull(ThinNotesObservation.offer(photos, selectionOffer.replace("Cancel selection", candidate)));
        }
    }

    @Test public void photosSectionsPreserveTheVisibleTabsAlongsideTools() {
        var policy = AlphaSuitePolicy.defaults();
        var photos = new ThinNotesObservation.Profile(policy.ruleForView("Photos"), ThinNotesObservation.APP_ACTION);
        var wrongCarrier = new ThinNotesObservation.Profile(photos.app(), ThinNotesObservation.ACTION);
        String tabs = """
            {"protocol":"ai.alphacompute.screen.v1","view":"photos","layer":"photos-sections","revision":8,
              "controls":[{"role":"tab","label":"Library"},{"role":"tab","label":"Albums","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2"}]}
            """;
        var sections = ThinNotesObservation.offer(photos, tabs);
        assertNotNull(sections);
        assertNull(sections.controls().getFirst().id());
        assertEquals(List.of("Library", "Albums"), sections.controls().stream().map(ThinNotesObservation.Control::label).toList());

        String tools = "{\"role\":\"button\",\"label\":\"Photos tools\",\"id\":\"644ec0a6-e56e-4ed4-aaf0-53b384d24285\"}";
        String added = tabs.replace("[{", "[" + tools + ",{");
        var full = ThinNotesObservation.offer(photos, added);
        assertNotNull(full);
        assertEquals(List.of("Photos tools", "Library", "Albums"), full.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertTrue(ThinNotesObservation.needsActionFocus(photos, full.layer(), "button", "Photos tools"));
        assertNull(ThinNotesObservation.offer(wrongCarrier, added));
        assertNull(ThinNotesObservation.offer(photos, added.replace("Albums", "Memory")));
        assertNull(ThinNotesObservation.offer(photos, added.replace("Photos tools", "Fixture private photo")));
        assertNull(ThinNotesObservation.offer(photos, added.replace("\"role\":\"tab\"", "\"role\":\"button\"")));
        assertNull(ThinNotesObservation.offer(photos, added.replace("[{", "[{\"role\":\"tab\",\"label\":\"Library\"},{")));

        String clear = "{\"role\":\"button\",\"label\":\"Clear filter\",\"id\":\"bdeca617-7afb-4242-905f-ca38754fbceb\"}";
        var filtered = ThinNotesObservation.offer(photos, added.replace("]}", "," + clear + "]}"));
        assertNotNull(filtered);
        assertEquals(List.of("Photos tools", "Library", "Albums", "Clear filter"), filtered.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertFalse(ThinNotesObservation.needsActionFocus(photos, filtered.layer(), "button", "Clear filter"));
        assertTrue(ThinNotesObservation.clearsPhotoFilter(photos, filtered.layer(), "button", "Clear filter"));
        String selection = tabs.replace("photos-sections", "photos-library-grid").replaceAll("\\[.*]", "[" + clear + "]");
        assertNotNull(ThinNotesObservation.offer(photos, selection));
        assertNull(ThinNotesObservation.offer(wrongCarrier, selection));
        assertNull(ThinNotesObservation.offer(photos, selection.replace("photos-library-grid", "photos-selection")));
        assertNull(ThinNotesObservation.offer(photos, selection.replace("\"button\"", "\"field\"")));
        assertNull(ThinNotesObservation.offer(photos, selection.replace(",\"id\":", ",\"privateId\":")));
        assertNull(ThinNotesObservation.offer(photos, selection.replace("\"label\":", "\"disabled\":true,\"label\":")));
    }

    // spec/app/photos/index.md, "An album opens from the albums listed, and closes back to them"
    @Test public void onlyActivePhotosAlbumsOffersTheFourBuiltInAlbumButtons() {
        String photosPackage = AlphaCameraCaptureHandoff.PHOTOS_PACKAGE;
        var photos = ThinNotesObservation.profileFor(photosPackage, AlphaSuitePolicy.THIN_ACTIVITY);
        assertNotNull(photos);
        var capture = ThinNotesObservation.profileFor(photosPackage, AlphaCameraCaptureHandoff.PHOTOS_CAPTURE_ACTIVITY);
        assertNotNull(capture);
        var wrongCarrier = new ThinNotesObservation.Profile(photos.app(), ThinNotesObservation.ACTION);
        var files = ThinNotesObservation.profileFor("ai.alphacompute.files", AlphaSuitePolicy.THIN_ACTIVITY);
        assertNotNull(files);

        String page = """
            {"protocol":"ai.alphacompute.screen.v1","view":"photos","layer":"photos-sections","revision":8,"controls":[%s]}
            """;
        String button = "{\"role\":\"button\",\"label\":\"%s\",\"id\":\"%s\"}";
        String selectedAlbumTab = "{\"role\":\"tab\",\"label\":\"Albums\"}";
        String library = "{\"role\":\"tab\",\"label\":\"Library\",\"id\":\"c54c40df-7eb4-4cfe-ad11-6095294b63c2\"}";
        String tools = button.formatted("Photos tools", "644ec0a6-e56e-4ed4-aaf0-53b384d24285");
        String favoriteId = "10493082-3527-41bb-b2c8-441ee7b6ab92";
        String videosId = "95b2707a-a6c1-439a-bc3d-4d62dc0efa92";
        String favorite = button.formatted("Open Favorites album", favoriteId);
        String videos = button.formatted("Open Videos album", videosId);
        String camera = button.formatted("Open Camera album", "bdeca617-7afb-4242-905f-ca38754fbceb");
        String screenshots = button.formatted("Open Screenshots album", "dc477777-58ab-4100-964a-8c8678f5dacd");
        String clear = button.formatted("Clear filter", "2b457ccb-d89b-4da6-8904-26f7c62fb862");
        String albumButtons = String.join(",", favorite, videos, camera, screenshots);
        String sections = page.formatted(String.join(",", tools, library, selectedAlbumTab, albumButtons));
        var offer = ThinNotesObservation.offer(photos, sections);
        assertNotNull(offer);
        assertEquals(List.of("Photos tools", "Library", "Albums", "Open Favorites album", "Open Videos album",
            "Open Camera album", "Open Screenshots album"), offer.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertNull(offer.controls().get(2).id());
        assertEquals(new ThinNotesObservation.Control(favoriteId, "button", "Open Favorites album", null, false), offer.controls().get(3));
        for (var album : offer.controls().subList(3, 7)) {
            assertTrue(ThinNotesObservation.opensBuiltInPhotoAlbum(photos, offer.layer(), album.role(), album.label()));
            assertNull(ThinNotesObservation.ownerReviewConsequence(photos, offer.layer(), album.role(), album.label()));
            assertFalse(ThinNotesObservation.needsActionFocus(photos, offer.layer(), album.role(), album.label()));
        }

        assertNull(ThinNotesObservation.offer(photos, sections.replace(albumButtons, albumButtons + "," + clear)));
        assertNull(ThinNotesObservation.offer(photos, page.formatted(albumButtons)));
        assertNull(ThinNotesObservation.offer(photos, sections.replace(library, selectedAlbumTab.replace("Albums", "Library"))));
        assertNull(ThinNotesObservation.offer(photos, sections.replace(library, selectedAlbumTab.replace("Albums", "Library"))
            .replace(selectedAlbumTab, library.replace("Library", "Albums"))));
        assertNull(ThinNotesObservation.offer(photos, sections.replace(selectedAlbumTab, selectedAlbumTab.replace("}", ",\"disabled\":true}"))));
        assertNull(ThinNotesObservation.offer(photos, sections.replace(favorite, favorite.replace(",\"id\":\"" + favoriteId + "\"", ""))));
        assertNull(ThinNotesObservation.offer(photos, sections.replace(favorite, favorite.replace("button", "field"))));
        assertNull(ThinNotesObservation.offer(photos, sections.replace("Open Favorites album", "open Favorites album")));
        assertNull(ThinNotesObservation.offer(photos, sections.replace("Open Favorites album", "Open Private album")));
        assertNull(ThinNotesObservation.offer(photos, sections.replace(videosId, favoriteId)));
        assertNull(ThinNotesObservation.offer(photos, sections.replace("Open Videos album", "Open Favorites album")));
        for (String extra : List.of("\"value\":\"private\"", "\"disabled\":false", "\"disabled\":true", "\"consequence\":\"outward\"", "\"albumId\":\"private\"")) {
            assertNull(ThinNotesObservation.offer(photos, sections.replace(favorite, favorite.replace("\"id\":", extra + ",\"id\":"))));
        }
        String albumOnly = page.formatted(favorite);
        assertNull(ThinNotesObservation.offer(photos, albumOnly.replace("photos-sections", "photos-album-grid")));
        assertNull(ThinNotesObservation.offer(photos, albumOnly.replace("photos-sections", "photos-library-grid")));
        assertNull(ThinNotesObservation.offer(files, albumOnly.replace("\"photos\"", "\"files\"").replace("photos-sections", "files-library")));
        assertNull(ThinNotesObservation.offer(wrongCarrier, sections));
        assertNull(ThinNotesObservation.offer(capture, sections));
    }

    @Test public void photosCropCarriesOnlyItsPublicTitleAndLocalControls() {
        var policy = AlphaSuitePolicy.defaults();
        var photos = new ThinNotesObservation.Profile(policy.ruleForView("Photos"), ThinNotesObservation.APP_ACTION);
        var otherCarrier = new ThinNotesObservation.Profile(photos.app(), ThinNotesObservation.ACTION);
        var files = new ThinNotesObservation.Profile(policy.ruleForView("Files"), ThinNotesObservation.APP_ACTION);
        String handle = "c54c40df-7eb4-4cfe-ad11-6095294b63c2";
        String offered = """
            {"protocol":"ai.alphacompute.screen.v1","view":"photos","layer":"photos-crop","revision":8,
              "controls":[{"role":"button","label":"Cancel crop","id":"%s"}]}
            """.formatted(handle);
        var crop = ThinNotesObservation.offer(photos, offered);
        assertNotNull(crop);
        assertEquals("Crop photo", crop.publicTitle());
        assertEquals(List.of(new ThinNotesObservation.Control(handle, "button", "Cancel crop", null, false)), crop.controls());
        String extra = """
            ,{"role":"toggle","label":"Square crop","id":"644ec0a6-e56e-4ed4-aaf0-53b384d24285"},
            {"role":"button","label":"Reset crop","id":"bdeca617-7afb-4242-905f-ca38754fbceb"}
            """;
        String ready = offered.replace("]}", extra + "]}");
        var editable = ThinNotesObservation.offer(photos, ready);
        assertNotNull(editable);
        assertEquals(List.of("Cancel crop", "Square crop", "Reset crop"), editable.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertNull(ThinNotesObservation.offer(photos, ready.replace("Cancel crop", "Free crop")));
        assertNull(ThinNotesObservation.offer(photos, ready.replace("\"toggle\"", "\"button\"")));
        assertNull(ThinNotesObservation.offer(photos, ready.replace("Reset crop", "Save copy")));
        assertNull(ThinNotesObservation.offer(otherCarrier, offered));
        assertNull(ThinNotesObservation.offer(files, offered.replace("\"view\":\"photos\"", "\"view\":\"files\"")));
        assertNull(ThinNotesObservation.offer(photos, offered.replace("Cancel crop", "Apply crop")));
        assertNull(ThinNotesObservation.offer(photos, offered.replace("\"button\"", "\"field\"")));
        assertNull(ThinNotesObservation.offer(photos, offered.replace(",\"id\":\"" + handle + "\"", "")));
    }

    @Test public void recordingAndLoadingAnnounceOnlyTheCurrentAppStatus() {
        for (String app : List.of("Camera", "Browser")) {
            boolean recording = "Camera".equals(app);
            var rule = AlphaSuitePolicy.defaults().ruleForView(app);
            var profile = new ThinNotesObservation.Profile(rule, ThinNotesObservation.APP_ACTION);
            String layer = recording ? "camera-recording" : "browser-loading";
            String json = """
                {"protocol":"ai.alphacompute.screen.v1","view":"%s","layer":"%s","revision":2,"controls":[]}
                """.formatted(rule.id(), layer);
            assertEquals(new ThinNotesObservation.Offer(2, layer, List.of(), recording ? "Recording video" : "Loading page"),
                ThinNotesObservation.offer(profile, json));
            assertNull(ThinNotesObservation.offer(profile, json.replace(layer, recording ? "browser-loading" : "camera-recording")));
            assertNull(ThinNotesObservation.offer(profile, json.replace("[]", "[{\"role\":\"button\",\"label\":\"Stop\"}]")));
            assertNull(ThinNotesObservation.offer(new ThinNotesObservation.Profile(rule, ThinNotesObservation.ACTION), json));
        }
    }

    @Test public void cameraAdmitsOnlyPublicViewfinderPressesOnTheActivePreview() {
        var policy = AlphaSuitePolicy.defaults();
        var camera = new ThinNotesObservation.Profile(policy.ruleForView("Camera"), ThinNotesObservation.APP_ACTION);
        var wrongCarrier = new ThinNotesObservation.Profile(camera.app(), ThinNotesObservation.ACTION);
        var photos = new ThinNotesObservation.Profile(policy.ruleForView("Photos"), ThinNotesObservation.APP_ACTION);
        String handle = "c54c40df-7eb4-4cfe-ad11-6095294b63c2";
        String template = """
            {"protocol":"ai.alphacompute.screen.v1","view":"camera","layer":"camera-mode","revision":8,
             "controls":[{"role":"button","label":"%s","id":"%s"}]}
            """;
        var app = camera.app();
        var wrongPackage = new ThinNotesObservation.Profile(new AlphaSuitePolicy.AppRule(app.id(), app.view(), app.surface(),
            photos.app().applicationId(), app.agentRoutePrefixes(), app.cloudRoutePrefixes(), app.secureStoreSlots(), false),
            ThinNotesObservation.APP_ACTION);
        String focus = template.formatted("Focus at center", handle);
        assertNull(ThinNotesObservation.offer(camera, focus.replace("Focus at center", "focus at center")));
        assertNull(ThinNotesObservation.offer(camera, focus.replace("Focus at center", "Focus at center ")));
        String notice = "{\"role\":\"button\",\"label\":\"Dismiss camera message\",\"id\":\"c54c40df-7eb4-4cfe-ad11-6095294b63c4\"}";
        assertNull(ThinNotesObservation.offer(camera, focus.replace("]}", "," + notice + "]}")));
        for (String label : List.of("Dismiss camera message", "Focus at center")) {
            String offer = template.formatted(label, handle);
            assertEquals(List.of(new ThinNotesObservation.Control(handle, "button", label, null, false)),
                ThinNotesObservation.offer(camera, offer).controls());
            assertNull(ThinNotesObservation.offer(camera, offer.replace("camera-mode", "camera-other")));
            assertNull(ThinNotesObservation.offer(camera, offer.replace("camera-mode", "camera-recording")));
            assertNull(ThinNotesObservation.offer(camera, offer.replace("\"button\"", "\"field\"")));
            assertNull(ThinNotesObservation.offer(camera, offer.replace(",\"id\":\"" + handle + "\"", "")));
            assertNull(ThinNotesObservation.offer(camera, offer.replace("\"role\":\"button\"", "\"role\":\"button\",\"disabled\":true")));
            assertNull(ThinNotesObservation.offer(camera, offer.replace("\"role\":\"button\"", "\"role\":\"button\",\"value\":\"private\"")));
            assertNull(ThinNotesObservation.offer(wrongPackage, offer));
            assertNull(ThinNotesObservation.offer(wrongCarrier, offer));
            assertNull(ThinNotesObservation.offer(photos, offer.replace("\"view\":\"camera\"", "\"view\":\"photos\"")));
        }
    }

    @Test public void cameraOffersOnlyOneFixedLastCaptureWithoutMediaIdentity() {
        var policy = AlphaSuitePolicy.defaults();
        var camera = new ThinNotesObservation.Profile(policy.ruleForView("Camera"), ThinNotesObservation.APP_ACTION);
        var wrongCarrier = new ThinNotesObservation.Profile(camera.app(), ThinNotesObservation.ACTION);
        var photos = new ThinNotesObservation.Profile(policy.ruleForView("Photos"), ThinNotesObservation.APP_ACTION);
        String handle = "c54c40df-7eb4-4cfe-ad11-6095294b63c2";
        String photo = """
            {"role":"button","label":"Open last photo","id":"%s"}
            """.formatted(handle).strip();
        String clip = photo.replace("Open last photo", "Open last video")
            .replace(handle, "21d7c33a-9d67-4247-9ec7-b3ec42cad453");
        String template = """
            {"protocol":"ai.alphacompute.screen.v1","view":"%s","layer":"%s","revision":8,"controls":[%s]}
            """;
        String offer = template.formatted("camera", "camera-mode", photo);
        assertEquals(List.of(new ThinNotesObservation.Control(handle, "button", "Open last photo", null, false)),
            ThinNotesObservation.offer(camera, offer).controls());
        assertNotNull(ThinNotesObservation.offer(camera, template.formatted("camera", "camera-mode", clip)));
        assertNull(ThinNotesObservation.offer(camera, template.formatted("camera", "camera-mode", photo + "," + clip)));
        assertNull(ThinNotesObservation.offer(camera, offer.replace("camera-mode", "camera-other")));
        assertNull(ThinNotesObservation.offer(camera, offer.replace("\"button\"", "\"field\"")));
        assertNull(ThinNotesObservation.offer(camera, offer.replace("Open last photo", "open last photo")));
        assertNull(ThinNotesObservation.offer(camera, offer.replace(",\"id\":\"" + handle + "\"", "")));
        for (String extra : List.of("\"value\":\"capture.jpg\"", "\"consequence\":\"outward\"", "\"path\":\"content://media/\"")) {
            assertNull(ThinNotesObservation.offer(camera, offer.replace("\"id\":", extra + ",\"id\":")));
        }
        assertNull(ThinNotesObservation.offer(wrongCarrier, offer));
        assertNull(ThinNotesObservation.offer(photos, template.formatted("photos", "photos-list", photo)));
    }

    @Test public void photosInfoCarriesOnlyItsPublicTitleAndCloseControl() {
        var policy = AlphaSuitePolicy.defaults();
        var photos = new ThinNotesObservation.Profile(policy.ruleForView("Photos"), ThinNotesObservation.APP_ACTION);
        var files = new ThinNotesObservation.Profile(policy.ruleForView("Files"), ThinNotesObservation.APP_ACTION);
        String offer = """
            {"protocol":"ai.alphacompute.screen.v1","view":"photos","layer":"photos-photo-info","revision":8,
             "controls":[{"role":"button","label":"Close photo info","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2"}]}
            """;
        var photo = ThinNotesObservation.offer(photos, offer);
        assertNotNull(photo);
        assertEquals("Photo info", photo.publicTitle());
        assertEquals("c54c40df-7eb4-4cfe-ad11-6095294b63c2", photo.controls().getFirst().id());
        var video = ThinNotesObservation.offer(photos, offer.replace("photos-photo-info", "photos-video-info")
            .replace("Close photo info", "Close video info"));
        assertNotNull(video);
        assertEquals("Video info", video.publicTitle());
        assertNull(ThinNotesObservation.offer(photos, offer.replace("Close photo info", "Camera.jpg")));
        assertNull(ThinNotesObservation.offer(photos, offer.replace("\"role\":\"button\"", "\"role\":\"field\"")));
        assertNull(ThinNotesObservation.offer(photos, offer.replace("\"revision\":8", "\"revision\":8,\"text\":\"Camera.jpg\"")));
        assertNull(ThinNotesObservation.offer(files, offer.replace("\"view\":\"photos\"", "\"view\":\"files\"")));
    }

    @Test public void admitsOnlyTheWorkflowsRunTitlesAndTheirPublicControls() {
        var policy = AlphaSuitePolicy.defaults();
        var workflows = new ThinNotesObservation.Profile(policy.ruleForView("Workflows"), ThinNotesObservation.APP_ACTION);
        var wrongCarrier = new ThinNotesObservation.Profile(workflows.app(), ThinNotesObservation.ACTION);
        var photos = new ThinNotesObservation.Profile(policy.ruleForView("Photos"), ThinNotesObservation.APP_ACTION);
        String history = """
            {"protocol":"ai.alphacompute.screen.v1","view":"workflows","layer":"workflows-run-history","revision":8,"controls":[]}
            """;
        var retained = ThinNotesObservation.offer(workflows, history);
        assertNotNull(retained);
        assertEquals("Run history", retained.publicTitle());
        assertTrue(retained.controls().isEmpty());
        assertNull(ThinNotesObservation.offer(workflows, history.replace("[]", "[{\"role\":\"button\",\"label\":\"Finished execution\"}]")));
        assertNull(ThinNotesObservation.offer(wrongCarrier, history));

        String done = "{\"role\":\"button\",\"label\":\"Done\",\"id\":\"c54c40df-7eb4-4cfe-ad11-6095294b63c2\"}";
        String historyButton = done.replace("Done", "More history");
        String extended = history.replace("[]", "[" + historyButton + "]");
        var pageable = ThinNotesObservation.offer(workflows, extended);
        assertNotNull(pageable);
        assertEquals("Run history", pageable.publicTitle());
        assertEquals(new ThinNotesObservation.Control("c54c40df-7eb4-4cfe-ad11-6095294b63c2", "button", "More history", null, false), pageable.controls().getFirst());
        assertNull(ThinNotesObservation.offer(workflows, extended.replace("More history", "Monthly statement")));
        assertNull(ThinNotesObservation.offer(workflows, extended.replace("\"button\"", "\"field\"")));
        assertNull(ThinNotesObservation.offer(workflows, extended.replace("\"label\":", "\"disabled\":true,\"label\":")));
        assertNull(ThinNotesObservation.offer(workflows, extended.replace(historyButton, historyButton + "," + done)));
        assertNull(ThinNotesObservation.offer(wrongCarrier, extended));

        String opening = "{\"role\":\"button\",\"label\":\"Open finished run in position %s\",\"id\":\"%s\"}";
        String firstId = "10493082-3527-41bb-b2c8-441ee7b6ab92";
        String lastId = "95b2707a-a6c1-439a-bc3d-4d62dc0efa92";
        String first = opening.formatted(1, firstId);
        String last = opening.formatted(999999999, lastId);
        String openOnly = history.replace("[]", "[" + first + "]");
        String routine = openOnly.replace("workflows-run-history", "workflows-list").replace("Open finished run", "Open routine");
        assertNotNull(ThinNotesObservation.offer(workflows, routine));
        assertNull(ThinNotesObservation.offer(wrongCarrier, routine));
        assertNull(ThinNotesObservation.offer(workflows, routine.replace("position 1", "position 0")));
        assertNull(ThinNotesObservation.offer(workflows, routine.replace("workflows-list", "workflows-run-history")));
        assertNull(ThinNotesObservation.offer(workflows, routine.replace("\"id\":", "\"value\":\"Private name\",\"id\":")));
        String editing = extended.replace("More history", "Edit steps");
        String detail = editing.replace("workflows-run-history", "workflows-detail");
        assertEquals("Workflow details", ThinNotesObservation.offer(workflows, detail).publicTitle());
        assertNotNull(ThinNotesObservation.offer(workflows, editing));
        assertNull(ThinNotesObservation.offer(wrongCarrier, detail));
        assertNull(ThinNotesObservation.offer(workflows, detail.replace("Edit steps", "Run now")));
        assertNull(ThinNotesObservation.offer(workflows, detail.replace("workflows-detail", "workflows-list")));
        assertNull(ThinNotesObservation.offer(workflows, detail.replace("\"id\":", "\"value\":\"Private name\",\"id\":")));
        String trigger = done.replace("Done", "Workflow actions").replace("c54c40df-7eb4-4cfe-ad11-6095294b63c2", firstId);
        String active = detail.replace("]}", "," + trigger + "]}");
        assertEquals(List.of("Edit steps", "Workflow actions"), ThinNotesObservation.offer(workflows, active).controls()
            .stream().map(ThinNotesObservation.Control::label).toList());
        assertNull(ThinNotesObservation.offer(workflows, active.replace("workflows-detail", "workflows-run-history")));
        String back = trigger.replace("Workflow actions", "Back to workflows").replace(firstId, lastId);
        String complete = active.replace("[", "[" + back + ",");
        assertEquals(List.of("Back to workflows", "Edit steps", "Workflow actions"), ThinNotesObservation.offer(workflows, complete)
            .controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertNull(ThinNotesObservation.offer(wrongCarrier, complete));
        assertNull(ThinNotesObservation.offer(workflows, complete.replace(back, back.replace("button", "field"))));
        assertNull(ThinNotesObservation.offer(workflows, complete.replace(back, back.replace("\"id\":", "\"value\":\"private\",\"id\":"))));
        assertNull(ThinNotesObservation.offer(workflows, history.replace("[]", "[" + back + "]")));
        assertNull(ThinNotesObservation.offer(workflows, routine.replace(first.replace("Open finished run", "Open routine"), back)));
        String menu = history.replace("workflows-run-history", "workflows-actions").replace("[]", "[" + done.replace("Done", "Change")
            + ",{\"role\":\"button\",\"label\":\"Remove workflow\",\"consequence\":\"destructive\"}]");
        var actions = ThinNotesObservation.offer(workflows, menu);
        assertEquals("Workflow actions", actions.publicTitle());
        assertNotNull(actions.controls().getFirst().id());
        assertNull(actions.controls().getLast().id());
        assertNull(ThinNotesObservation.offer(wrongCarrier, menu));
        assertNull(ThinNotesObservation.offer(workflows, menu.replace("Change", "Confirm run")));
        assertNull(ThinNotesObservation.offer(workflows, menu.replace("\"consequence\":\"destructive\"", "\"id\":\"" + firstId + "\"")));
        String rename = "workflows-rename-draft";
        String editor = history.replace("workflows-run-history", rename).replace("[]", "[" + done.replace("button", "field")
            .replace("Done", "Workflow name") + "," + trigger.replace("Workflow actions", "Cancel") + "]");
        assertEquals("Rename workflow", ThinNotesObservation.offer(workflows, editor).publicTitle());
        assertNull(ThinNotesObservation.offer(wrongCarrier, editor));
        assertNull(ThinNotesObservation.offer(workflows, editor.replace(rename, "workflows-list")));
        assertNull(ThinNotesObservation.offer(workflows, editor.replace("Cancel", "Rename")));
        assertNull(ThinNotesObservation.offer(workflows, editor.replace("field", "button")));
        assertNull(ThinNotesObservation.offer(workflows, editor.replace("\"id\":", "\"value\":\"Private name\",\"id\":")));
        String edited = "workflows-rename-edited";
        String unreviewed = editor.replace(rename, edited);
        String reviewed = unreviewed.replace("\"id\":", "\"consequence\":\"destructive\",\"id\":");
        var changes = ThinNotesObservation.offer(workflows, reviewed);
        assertEquals("Rename workflow", changes.publicTitle());
        assertEquals(List.of("Workflow name", "Cancel"), changes.controls().stream().map(ThinNotesObservation.Control::label).toList());
        for (var control : changes.controls()) {
            assertNotNull(control.id());
            assertEquals("destructive", ThinNotesObservation.ownerReviewConsequence(workflows, edited, control.role(), control.label()));
            assertNull(ThinNotesObservation.ownerReviewConsequence(workflows, rename, control.role(), control.label()));
            assertNull(ThinNotesObservation.ownerReviewConsequence(wrongCarrier, edited, control.role(), control.label()));
        }
        assertNull(ThinNotesObservation.offer(workflows, unreviewed));
        assertNull(ThinNotesObservation.offer(wrongCarrier, reviewed));
        assertNull(ThinNotesObservation.offer(workflows, reviewed.replace(edited, rename)));
        assertNull(ThinNotesObservation.offer(workflows, reviewed.replace("destructive", "outward")));
        assertNull(ThinNotesObservation.offer(workflows, reviewed.replace("Cancel", "Rename")));
        assertNull(ThinNotesObservation.offer(workflows, reviewed.replace("\"id\":", "\"value\":\"Private name\",\"id\":")));
        for (String layer : List.of(rename, edited)) {
            assertTrue(ThinNotesObservation.acceptsInput(workflows, layer, "field", "Workflow name", "a".repeat(80)));
            assertFalse(ThinNotesObservation.acceptsInput(wrongCarrier, layer, "field", "Workflow name", "New"));
            assertFalse(ThinNotesObservation.acceptsInput(workflows, layer, "button", "Cancel", "New"));
            for (String value : List.of(" ", "a".repeat(81), "two\nlines", "\tbad", "x\u2028y")) {
                assertFalse(ThinNotesObservation.acceptsInput(workflows, layer, "field", "Workflow name", value));
            }
        }
        var withRuns = ThinNotesObservation.offer(workflows, history.replace("[]", "[" + first + "," + last + "," + historyButton + "]"));
        assertNotNull(withRuns);
        assertEquals("Run history", withRuns.publicTitle());
        assertEquals(List.of("Open finished run in position 1", "Open finished run in position 999999999", "More history"),
            withRuns.controls().stream().map(ThinNotesObservation.Control::label).toList());
        for (var run : withRuns.controls().subList(0, 2)) {
            assertTrue(ThinNotesObservation.readsWorkflowRunPosition(workflows, withRuns.layer(), run.role(), run.label()));
            assertFalse(ThinNotesObservation.needsActionFocus(workflows, withRuns.layer(), run.role(), run.label()));
            assertNull(ThinNotesObservation.ownerReviewConsequence(workflows, withRuns.layer(), run.role(), run.label()));
        }
        assertNull(ThinNotesObservation.offer(wrongCarrier, openOnly));
        assertNull(ThinNotesObservation.offer(workflows, openOnly.replace("workflows-run-history", "workflows-list")));
        assertNull(ThinNotesObservation.offer(workflows, openOnly.replace("workflows-run-history", "workflows-run-details")));
        assertNull(ThinNotesObservation.offer(photos, openOnly.replace("\"view\":\"workflows\"", "\"view\":\"photos\"")
            .replace("workflows-run-history", "photos-list")));
        assertNull(ThinNotesObservation.offer(workflows, openOnly.replace("\"button\"", "\"field\"")));
        assertNull(ThinNotesObservation.offer(workflows, openOnly.replace("Open finished run", "open finished run")));
        for (String bogus : List.of("0", "01", "-1", "1 ", "1000000000")) {
            assertNull(ThinNotesObservation.offer(workflows, openOnly.replace(first, opening.formatted(bogus, firstId))));
        }
        for (String extra : List.of("\"value\":\"private\"", "\"disabled\":false", "\"consequence\":\"outward\"", "\"runId\":\"private\"")) {
            assertNull(ThinNotesObservation.offer(workflows, openOnly.replace("\"id\":", extra + ",\"id\":")));
        }
        assertNull(ThinNotesObservation.offer(workflows, openOnly.replace(first, first + "," + opening.formatted(1, lastId))));
        assertNull(ThinNotesObservation.offer(workflows, openOnly.replace(first, first + "," + opening.formatted(2, firstId))));
        var fullHistory = new ArrayList<String>();
        for (int position = 1; position <= 60; position++) {
            fullHistory.add(opening.formatted(position, new UUID(0, position)));
        }
        assertEquals(60, ThinNotesObservation.offer(workflows, history.replace("[]", "[" + String.join(",", fullHistory) + "]")).controls().size());
        assertNull(ThinNotesObservation.offer(workflows, history.replace("[]", "[" + String.join(",", fullHistory) + "," + historyButton + "]")));

        String details = history.replace("workflows-run-history", "workflows-run-details").replace("[]", "[" + done + "]");
        var finished = ThinNotesObservation.offer(workflows, details);
        assertNotNull(finished);
        assertEquals("Run details", finished.publicTitle());
        assertEquals("c54c40df-7eb4-4cfe-ad11-6095294b63c2", finished.controls().getFirst().id());
        var titleOnly = ThinNotesObservation.offer(workflows, history.replace("workflows-run-history", "workflows-run-details"));
        assertNotNull(titleOnly);
        assertEquals("Run details", titleOnly.publicTitle());
        assertTrue(titleOnly.controls().isEmpty());
        assertNull(ThinNotesObservation.offer(workflows, details.replace("Done", "Approve")));
        assertNull(ThinNotesObservation.offer(workflows, details.replace("\"button\"", "\"field\"")));
        assertNull(ThinNotesObservation.offer(workflows, details.replace(done, "{\"role\":\"button\",\"label\":\"Done\"}")));
        assertNull(ThinNotesObservation.offer(workflows, details.replace("\"revision\":8", "\"revision\":8,\"output\":\"private result\"")));
        assertNull(ThinNotesObservation.offer(photos, details.replace("\"view\":\"workflows\"", "\"view\":\"photos\"")));
        String headerBack = back.replace("Back to workflows", "Back");
        for (String onlyBack : List.of(history.replace("[]", "[" + headerBack + "]"), details.replace(done, headerBack))) {
            assertEquals(List.of(new ThinNotesObservation.Control(lastId, "button", "Back", null, false)),
                ThinNotesObservation.offer(workflows, onlyBack).controls());
            assertNull(ThinNotesObservation.offer(wrongCarrier, onlyBack));
            assertNull(ThinNotesObservation.offer(workflows, onlyBack.replace(headerBack, back)));
            assertNull(ThinNotesObservation.offer(workflows, onlyBack.replace("button", "field")));
            assertNull(ThinNotesObservation.offer(workflows, onlyBack.replace(headerBack, headerBack + "," + headerBack.replace(lastId, firstId))));
            for (String extra : List.of("\"disabled\":true", "\"disabled\":false", "\"consequence\":\"outward\"", "\"value\":\"private\"")) {
                assertNull(ThinNotesObservation.offer(workflows, onlyBack.replace("\"id\":", extra + ",\"id\":")));
            }
        }
        assertNull(ThinNotesObservation.offer(workflows, detail.replace("Edit steps", "Back")));
        assertEquals(List.of("Back", "Open finished run in position 1", "More history"),
            ThinNotesObservation.offer(workflows, extended.replace(historyButton, headerBack + "," + first + "," + historyButton))
                .controls().stream().map(ThinNotesObservation.Control::label).toList());
        String both = details.replace(done, headerBack + "," + done);
        assertEquals(List.of("Back", "Done"), ThinNotesObservation.offer(workflows, both).controls()
            .stream().map(ThinNotesObservation.Control::label).toList());
        assertNull(ThinNotesObservation.offer(workflows, both.replace("Done", "Retry")));
        assertNull(ThinNotesObservation.offer(workflows, both.replace("Back", "Retry")));
        assertNull(ThinNotesObservation.offer(workflows, both.replace(lastId, "c54c40df-7eb4-4cfe-ad11-6095294b63c2")));
        String retry = details.replace("Done", "Retry");
        var retriable = ThinNotesObservation.offer(workflows, retry);
        assertNotNull(retriable);
        assertEquals("Run details", retriable.publicTitle());
        assertTrue(ThinNotesObservation.retriesWorkflowRun(workflows, retriable.layer(), "button", retriable.controls().getFirst().label()));
        assertNull(ThinNotesObservation.offer(wrongCarrier, retry));
        assertNull(ThinNotesObservation.offer(workflows, retry.replace("workflows-run-details", "workflows-run-history")));
        assertNull(ThinNotesObservation.offer(workflows, retry.replace("\"button\"", "\"field\"")));
    }

    @Test public void admitsOnlyTheWorkflowsDigestTitlesAndDraftControls() {
        var workflows = new ThinNotesObservation.Profile(AlphaSuitePolicy.defaults().ruleForView("Workflows"), ThinNotesObservation.APP_ACTION);
        var wrongCarrier = new ThinNotesObservation.Profile(workflows.app(), ThinNotesObservation.ACTION);
        String panel = """
            {"protocol":"ai.alphacompute.screen.v1","view":"workflows","layer":"workflows-digests","revision":8,
             "controls":[{"role":"button","label":"Back","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2"},
                         {"role":"button","label":"Schedule digest","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c3"}]}
            """;
        var list = ThinNotesObservation.offer(workflows, panel);
        assertNotNull(list);
        assertEquals("Scheduled digests", list.publicTitle());
        assertEquals(2, list.controls().size());
        assertNull(ThinNotesObservation.offer(workflows, panel.replace("Schedule digest", "Run missed digest")));
        assertNull(ThinNotesObservation.offer(wrongCarrier, panel));

        String draft = """
            {"protocol":"ai.alphacompute.screen.v1","view":"workflows","layer":"workflows-digest-draft","revision":9,
             "controls":[{"role":"toggle","label":"Evening","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2"},
                         {"role":"field","label":"Time","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c3"},
                         {"role":"button","label":"Cancel","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c4"}]}
            """;
        var editor = ThinNotesObservation.offer(workflows, draft);
        assertNotNull(editor);
        assertEquals("Schedule digest", editor.publicTitle());
        assertEquals(List.of("Evening", "Time", "Cancel"), editor.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertNull(ThinNotesObservation.offer(workflows, draft.replace("Cancel", "Review")));
        assertNull(ThinNotesObservation.offer(workflows, draft.replace("Time", "Private calendar")));
        assertNull(ThinNotesObservation.offer(workflows, draft.replace("\"field\"", "\"button\"")));
        assertNull(ThinNotesObservation.offer(wrongCarrier, draft));
        var scrolled = ThinNotesObservation.offer(workflows, draft.replaceAll("(?s)\\[.*]", "[]"));
        assertNotNull(scrolled);
        assertEquals("Schedule digest", scrolled.publicTitle());
        assertTrue(scrolled.controls().isEmpty());
    }

    @Test public void admitsOnlyThePackagedSettingsPageTitleAndBack() {
        var policy = AlphaSuitePolicy.defaults();
        var settings = new ThinNotesObservation.Profile(policy.ruleForView("Settings"), ThinNotesObservation.APP_ACTION);
        var otherCarrier = new ThinNotesObservation.Profile(settings.app(), ThinNotesObservation.ACTION);
        var files = new ThinNotesObservation.Profile(policy.ruleForView("Files"), ThinNotesObservation.APP_ACTION);
        String back = """
            {"role":"button","label":"Back to General","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2"}
            """.strip();
        String page = """
            {"protocol":"ai.alphacompute.screen.v1","view":"settings","layer":"settings-%s","revision":8,
             "controls":[%s]}
            """;
        for (var section : Map.of("sound", "Sound", "battery", "Battery", "notifications", "Notifications").entrySet()) {
            String offered = page.formatted(section.getKey(), back);
            var accepted = ThinNotesObservation.offer(settings, offered);
            assertNotNull(accepted);
            assertEquals(section.getValue(), accepted.publicTitle());
            assertEquals(List.of(new ThinNotesObservation.Control("c54c40df-7eb4-4cfe-ad11-6095294b63c2", "button", "Back to General", null, false)), accepted.controls());
            assertNull(ThinNotesObservation.offer(otherCarrier, offered));
            assertNull(ThinNotesObservation.offer(files, offered.replace("\"view\":\"settings\"", "\"view\":\"files\"")));
            assertNull(ThinNotesObservation.offer(settings, page.formatted(section.getKey(), "")));
            assertNull(ThinNotesObservation.offer(settings, offered.replace(back, "{\"role\":\"button\",\"label\":\"Back to General\"}")));
            assertNull(ThinNotesObservation.offer(settings, offered.replace("\"button\"", "\"field\"")));
            assertNull(ThinNotesObservation.offer(settings, offered.replace("Back to General", "Back to Privacy")));
            assertNull(ThinNotesObservation.offer(settings, offered.replace("\"label\":\"Back to General\"", "\"label\":\"Back to General\",\"value\":\"40%\"")));
        }
        assertNull(ThinNotesObservation.offer(settings, page.formatted("sound", back.replace("Back to General", "Sound settings"))));
        assertNull(ThinNotesObservation.offer(settings, page.formatted("battery", back.replace("Back to General", "Battery saver"))));
        assertNull(ThinNotesObservation.offer(settings, page.formatted("notifications", back.replace("Back to General", "Fixture private channel"))));
        String activityBack = back.replace("Back to General", "Back to About");
        String activity = page.formatted("activity", activityBack);
        var accepted = ThinNotesObservation.offer(settings, activity);
        assertNotNull(accepted);
        assertEquals("Agent activity", accepted.publicTitle());
        assertEquals(List.of(new ThinNotesObservation.Control("c54c40df-7eb4-4cfe-ad11-6095294b63c2", "button", "Back to About", null, false)), accepted.controls());
        assertNull(ThinNotesObservation.offer(otherCarrier, activity));
        assertNull(ThinNotesObservation.offer(files, activity.replace("\"view\":\"settings\"", "\"view\":\"files\"")));
        assertNull(ThinNotesObservation.offer(settings, activity.replace("Back to About", "Back to General")));
        assertNull(ThinNotesObservation.offer(settings, activity.replace("Back to About", "Restart Alpha")));
        assertNull(ThinNotesObservation.offer(settings, activity.replace("\"button\"", "\"field\"")));
        assertNull(ThinNotesObservation.offer(settings, page.formatted("activity", activityBack + ",{\"role\":\"button\",\"label\":\"Private journal contact\"}")));
    }

    @Test public void describesTheSavedInboxMessageListWithAnEmptyActionMap() {
        var policy = AlphaSuitePolicy.defaults();
        var inbox = new ThinNotesObservation.Profile(policy.ruleForView("Inbox"), ThinNotesObservation.APP_ACTION);
        var files = new ThinNotesObservation.Profile(policy.ruleForView("Files"), ThinNotesObservation.APP_ACTION);
        var otherCarrier = new ThinNotesObservation.Profile(inbox.app(), ThinNotesObservation.ACTION);
        String offered = """
            {"protocol":"ai.alphacompute.screen.v1","view":"inbox","layer":"inbox-list","revision":8,"controls":[]}
            """;
        var saved = ThinNotesObservation.offer(inbox, offered);
        assertNotNull(saved);
        assertEquals("Message list", saved.publicTitle());
        assertTrue(saved.controls().isEmpty());
        assertNull(ThinNotesObservation.offer(otherCarrier, offered));
        assertNull(ThinNotesObservation.offer(files, offered.replace("\"inbox\"", "\"files\"")));
        assertNull(ThinNotesObservation.offer(inbox, offered.replace("inbox-list", "inbox-message")));
        assertNull(ThinNotesObservation.offer(inbox, offered.replace("\"controls\":[]", "\"controls\":[],\"text\":\"Private subject\"")));

        String compose = "{\"role\":\"button\",\"label\":\"Compose\",\"id\":\"c54c40df-7eb4-4cfe-ad11-6095294b63c2\"}";
        var live = ThinNotesObservation.offer(inbox, offered.replace("[]", "[" + compose + "]"));
        assertNotNull(live);
        assertNull(live.publicTitle());
        assertEquals("Compose", live.controls().get(0).label());
    }

    @Test public void admitsDirectionsNavigationAndStartingPointWithoutTheDraftValue() {
        var policy = AlphaSuitePolicy.defaults();
        var maps = new ThinNotesObservation.Profile(policy.ruleForView("Maps"), ThinNotesObservation.APP_ACTION);
        var otherCarrier = new ThinNotesObservation.Profile(maps.app(), ThinNotesObservation.ACTION);
        var browser = new ThinNotesObservation.Profile(policy.ruleForView("Browser"), ThinNotesObservation.APP_ACTION);
        String directions = """
            {"protocol":"ai.alphacompute.screen.v1","view":"maps","layer":"maps-directions","revision":7,"controls":[]}
            """;
        var empty = ThinNotesObservation.offer(maps, directions);
        assertNotNull(empty);
        assertEquals("Directions", empty.publicTitle());
        assertTrue(empty.controls().isEmpty());
        String id = "c54c40df-7eb4-4cfe-ad11-6095294b63c2";
        String steps = "{\"role\":\"button\",\"label\":\"Steps\",\"id\":\"" + id + "\"}";
        String starting = "{\"role\":\"field\",\"label\":\"Starting point\",\"id\":\"b935ddf1-c0ca-46cd-af6a-4002e2a84564\"}";
        String back = "{\"role\":\"button\",\"label\":\"Back to place\",\"id\":\"2c3c9ca7-ab14-4a9d-81cf-19435305d6b8\"}";
        String fields = directions.replace("[]", "[" + starting + "," + steps + "," + back + "]");
        var offered = ThinNotesObservation.offer(maps, fields);
        assertNotNull(offered);
        assertEquals(List.of("Starting point", "Steps", "Back to place"), offered.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertNull(ThinNotesObservation.offer(maps, fields.replace("Steps", "Start")));
        String recommended = "{\"role\":\"toggle\",\"label\":\"Recommended\",\"id\":\"3e22749a-6b12-4fe9-994f-18277c461a5d\"}";
        String alternative = "{\"role\":\"toggle\",\"label\":\"Alternative 1\",\"id\":\"a3186b1b-1c0e-4c51-b8b0-1ea540bf6bee\"}";
        String choices = fields.replace("]}", "," + recommended + "," + alternative + "]}");
        var routed = ThinNotesObservation.offer(maps, choices);
        assertNotNull(routed);
        assertEquals(List.of("Starting point", "Steps", "Back to place", "Recommended", "Alternative 1"),
            routed.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertNotNull(ThinNotesObservation.offer(maps, choices.replace("Alternative 1", "Alternative 2")));
        assertNull(ThinNotesObservation.offer(otherCarrier, choices));
        assertNull(ThinNotesObservation.offer(maps, choices.replace("Alternative 1", "Alternative 3")));
        assertNull(ThinNotesObservation.offer(maps, choices.replace("Alternative 1", "Alternative 1, 8 min")));
        assertNull(ThinNotesObservation.offer(maps, choices.replace("\"toggle\"", "\"button\"")));
        assertNull(ThinNotesObservation.offer(maps, directions.replace("maps-directions", "maps-browse").replace("[]", "[" + alternative + "]")));
        String allChoices = directions.replace("[]", "[" + recommended + "," + alternative + ","
            + alternative.replace("Alternative 1", "Alternative 2").replace("a3186b1b", "b9e31c05") + "]");
        assertNull(ThinNotesObservation.offer(maps, allChoices));
        String resize = "{\"role\":\"button\",\"label\":\"Resize directions sheet\",\"id\":\"8e89dadf-6d92-4bbd-bcb4-66ed7a501ce2\"}";
        String withResize = choices.replace("]}", "," + resize + "]}");
        assertNotNull(ThinNotesObservation.offer(maps, withResize));
        assertNull(ThinNotesObservation.offer(otherCarrier, withResize));
        String headerBack = steps.replace("Steps", "Back").replace(id, "10493082-3527-41bb-b2c8-441ee7b6ab92");
        String withBack = withResize.replace("]}", "," + headerBack + "]}");
        assertEquals(List.of("Starting point", "Steps", "Back to place", "Recommended", "Alternative 1", "Resize directions sheet", "Back"),
            ThinNotesObservation.offer(maps, withBack).controls().stream().map(ThinNotesObservation.Control::label).toList());
        String onlyBack = directions.replace("[]", "[" + headerBack + "]");
        assertNotNull(ThinNotesObservation.offer(maps, onlyBack));
        assertTrue(ThinNotesObservation.waitsForMapsSheet(maps, "maps-directions", "button", "Back"));
        assertFalse(ThinNotesObservation.waitsForMapsSheet(maps, "maps-directions", "field", "Back"));
        var app = maps.app();
        var otherPackage = new ThinNotesObservation.Profile(new AlphaSuitePolicy.AppRule(app.id(), app.view(), app.surface(),
            "com.example.maps", app.agentRoutePrefixes(), app.cloudRoutePrefixes(), app.secureStoreSlots(), app.imageOnly()),
            ThinNotesObservation.APP_ACTION);
        for (var other : List.of(otherCarrier, otherPackage)) {
            assertNull(ThinNotesObservation.offer(other, onlyBack));
            assertFalse(ThinNotesObservation.waitsForMapsSheet(other, "maps-directions", "button", "Back"));
        }
        assertNull(ThinNotesObservation.offer(maps, withBack.replace("Back to place", "Back")));
        assertNull(ThinNotesObservation.offer(maps, withBack.replace(headerBack, headerBack.replace("button", "toggle").replace("Back", "Alternative 2"))));
        assertNull(ThinNotesObservation.offer(maps, onlyBack.replace("button", "field")));
        for (String extra : List.of("\"disabled\":true", "\"disabled\":false", "\"consequence\":\"outward\"", "\"value\":\"private\"")) {
            assertNull(ThinNotesObservation.offer(maps, onlyBack.replace("\"id\":", extra + ",\"id\":")));
        }
        assertNull(ThinNotesObservation.offer(maps, withResize.replace("Resize directions sheet", "Resize place sheet")));
        assertNull(ThinNotesObservation.offer(maps, directions.replace("maps-directions", "maps-place").replace("[]", "[" + resize + "]")));
        String placeResize = directions.replace("maps-directions", "maps-place")
            .replace("[]", "[" + resize.replace("Resize directions sheet", "Resize place sheet") + "]");
        var resizedPlace = ThinNotesObservation.offer(maps, placeResize);
        assertNotNull(resizedPlace);
        assertEquals("Resize place sheet", resizedPlace.controls().get(0).label());
        assertNull(ThinNotesObservation.offer(otherCarrier, placeResize));
        assertNull(ThinNotesObservation.offer(maps, placeResize.replace("maps-place", "maps-place-name")));
        assertNull(ThinNotesObservation.offer(maps, placeResize.replace("maps-place", "maps-navigating")));
        assertNull(ThinNotesObservation.offer(maps, placeResize.replace("Resize place sheet", "Resize place")));
        String open = directions.replace("maps-directions", "maps-place").replace("[]", "[" + back.replace("Back to place", "Directions") + "]");
        var place = ThinNotesObservation.offer(maps, open);
        assertNotNull(place);
        assertEquals("Place details", place.publicTitle());
        assertEquals("Directions", place.controls().get(0).label());
        assertNull(ThinNotesObservation.offer(maps, open.replace("Directions", "Back to place")));
        assertNull(ThinNotesObservation.offer(maps, open.replace("maps-place", "maps-search")));
        assertNull(ThinNotesObservation.offer(maps, fields.replace("\"field\"", "\"button\"")));
        assertNull(ThinNotesObservation.offer(maps, fields.replace("maps-directions", "maps-browse")));
        assertNull(ThinNotesObservation.offer(maps, fields.replace("\"label\":\"Starting point\"", "\"label\":\"Starting point\",\"value\":\"Private origin\"")));
        assertTrue(ThinNotesObservation.acceptsInput(maps, "maps-directions", "field", "Starting point", "43.73, 7.42"));
        assertTrue(ThinNotesObservation.acceptsInput(maps, "maps-directions", "field", "Starting point", "x".repeat(300)));
        assertFalse(ThinNotesObservation.acceptsInput(maps, "maps-directions", "field", "Starting point", "x".repeat(301)));
        assertFalse(ThinNotesObservation.acceptsInput(maps, "maps-directions", "field", "Starting point", "Draft\nSubmit"));
        assertNull(ThinNotesObservation.offer(maps, directions.replace("[]", "[],\"text\":\"Private trip instruction\"")));
        assertNull(ThinNotesObservation.offer(otherCarrier, directions));
        assertNull(ThinNotesObservation.offer(browser, directions.replace("\"maps\"", "\"browser\"")));
    }

    // spec/app/clock/alarms.md, "Story: Manage my alarms"
    @Test public void describesTheClockAlarmDraftAndItsToggleWithoutTheSavedAlarm() {
        var policy = AlphaSuitePolicy.defaults();
        var clock = new ThinNotesObservation.Profile(policy.ruleForView("Clock"), ThinNotesObservation.APP_ACTION);
        var defaultCarrier = new ThinNotesObservation.Profile(clock.app(), ThinNotesObservation.ACTION);
        var contacts = new ThinNotesObservation.Profile(policy.ruleForView("Contacts"), ThinNotesObservation.APP_ACTION);
        String draft = """
            {"protocol":"ai.alphacompute.screen.v1","view":"clock","layer":"clock-alarm-draft","revision":9,
             "controls":[{"role":"toggle","label":"Monday","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2"},{"role":"toggle","label":"One-time","disabled":true},
                         {"role":"toggle","label":"Vibrate","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c3"}]}
            """;
        var offered = ThinNotesObservation.offer(clock, draft);
        assertNotNull(offered);
        assertEquals("New alarm", offered.publicTitle());
        assertEquals(List.of("Monday", "One-time", "Vibrate"), offered.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertNull(offered.controls().get(1).id());
        assertNull(ThinNotesObservation.offer(defaultCarrier, draft));
        assertNull(ThinNotesObservation.offer(contacts, draft.replace("\"clock\"", "\"contacts\"")));
        assertNull(ThinNotesObservation.offer(clock, draft.replace("\"revision\":9", "\"revision\":9,\"title\":\"Private alarm\"")));
        assertNull(ThinNotesObservation.offer(clock, draft.replace("clock-alarm-draft", "clock-alarms")));
        assertNull(ThinNotesObservation.offer(clock, draft.replace("\"role\":\"toggle\",\"label\":\"Vibrate\"", "\"role\":\"button\",\"label\":\"Vibrate\"")));
        assertNull(ThinNotesObservation.offer(clock, draft.replace(",\"id\":\"c54c40df-7eb4-4cfe-ad11-6095294b63c3\"", "")));

        String picker = """
            {"protocol":"ai.alphacompute.screen.v1","view":"clock","layer":"%s","revision":10,"controls":[%s]}
            """;
        String optionId = UUID.randomUUID().toString();
        String closeId = UUID.randomUUID().toString();
        record Picker(String layer, String title, String option, String otherTitle, String otherOption) {}
        for (var choice : List.of(
            new Picker("clock-alarm-sound", "Alarm sound", "Pulse", "Snooze duration", "20m"),
            new Picker("clock-alarm-snooze", "Snooze duration", "20m", "Alarm sound", "Pulse"))) {
            String option = "{\"role\":\"option\",\"label\":\"%s\",\"id\":\"%s\"}".formatted(choice.option(), optionId);
            String close = "{\"role\":\"button\",\"label\":\"Close %s\",\"id\":\"%s\"}".formatted(choice.title(), closeId);
            String dialog = picker.formatted(choice.layer(), option + "," + close);
            var visible = new ThinNotesObservation.Control(optionId, "option", choice.option(), null, false);
            var dismiss = new ThinNotesObservation.Control(closeId, "button", "Close " + choice.title(), null, false);
            assertEquals(new ThinNotesObservation.Offer(10, choice.layer(), List.of(visible, dismiss), choice.title()),
                ThinNotesObservation.offer(clock, dialog));
            assertEquals(List.of(visible), ThinNotesObservation.offer(clock, picker.formatted(choice.layer(), option)).controls());
            assertEquals(List.of(dismiss), ThinNotesObservation.offer(clock, picker.formatted(choice.layer(), close)).controls());
            assertNull(ThinNotesObservation.offer(defaultCarrier, dialog));
            assertNull(ThinNotesObservation.offer(contacts, dialog.replace("\"clock\"", "\"contacts\"")));
            assertNull(ThinNotesObservation.offer(clock, picker.formatted("clock-alarm-draft", close)));
            assertNull(ThinNotesObservation.offer(clock, dialog.replace(choice.title(), choice.otherTitle())));
            assertNull(ThinNotesObservation.offer(clock, dialog.replace(choice.option(), choice.otherOption())));
            assertNull(ThinNotesObservation.offer(clock, dialog.replace(choice.option(), "Private alarm label")));
            assertNull(ThinNotesObservation.offer(clock, dialog.replace("\"button\"", "\"option\"")));
            assertNull(ThinNotesObservation.offer(clock, dialog.replace("\"option\"", "\"button\"")));
            assertNull(ThinNotesObservation.offer(clock, dialog.replace(closeId, optionId)));
            assertNull(ThinNotesObservation.offer(clock, dialog.replace(option, close.replace(closeId, optionId))));
            assertNull(ThinNotesObservation.offer(clock, dialog.replace(closeId, "invalid")));
            assertNull(ThinNotesObservation.offer(clock, dialog.replace(",\"id\":\"" + closeId + "\"", "")));
            assertNull(ThinNotesObservation.offer(clock, dialog.replace("\"button\"", "\"button\",\"consequence\":\"outward\"")));
            assertNull(ThinNotesObservation.offer(clock, dialog.replace("\"option\"", "\"option\",\"value\":\"selected\"")));
        }
    }

    @Test public void admitsOnlyBackFromAnInboxMessage() {
        var policy = AlphaSuitePolicy.defaults();
        var inbox = new ThinNotesObservation.Profile(policy.ruleForView("Inbox"), ThinNotesObservation.APP_ACTION);
        var otherCarrier = new ThinNotesObservation.Profile(inbox.app(), ThinNotesObservation.ACTION);
        var settings = new ThinNotesObservation.Profile(policy.ruleForView("Settings"), ThinNotesObservation.APP_ACTION);
        String id = "c54c40df-7eb4-4cfe-ad11-6095294b63c2";
        String back = "{\"role\":\"button\",\"label\":\"Back to the list\",\"id\":\"" + id + "\"}";
        String message = """
            {"protocol":"ai.alphacompute.screen.v1","view":"inbox","layer":"inbox-message","revision":8,
             "controls":[%s]}
            """;
        String offered = message.formatted(back);
        var accepted = ThinNotesObservation.offer(inbox, offered);
        assertNotNull(accepted);
        assertEquals("Message details", accepted.publicTitle());
        assertEquals(List.of(new ThinNotesObservation.Control(id, "button", "Back to the list", null, false)), accepted.controls());
        assertNull(ThinNotesObservation.offer(otherCarrier, offered));
        assertNull(ThinNotesObservation.offer(settings, offered.replace("\"view\":\"inbox\"", "\"view\":\"settings\"")));
        assertNull(ThinNotesObservation.offer(inbox, offered.replace("Back to the list", "Reply")));
        assertNull(ThinNotesObservation.offer(inbox, offered.replace("\"button\"", "\"field\"")));
        assertNull(ThinNotesObservation.offer(inbox, message.formatted(back + ",{\"role\":\"button\",\"label\":\"Private subject\"}")));
        assertNull(ThinNotesObservation.offer(inbox, message.formatted("{\"role\":\"button\",\"label\":\"Back to the list\"}")));
    }

    @Test public void admitsBrowserAddressDraftsWithoutTheirValueOrSubmission() {
        var policy = AlphaSuitePolicy.defaults();
        var browser = new ThinNotesObservation.Profile(policy.ruleForView("Browser"), ThinNotesObservation.APP_ACTION);
        var otherCarrier = new ThinNotesObservation.Profile(browser.app(), ThinNotesObservation.ACTION);
        var files = new ThinNotesObservation.Profile(policy.ruleForView("Files"), ThinNotesObservation.APP_ACTION);
        String draftOffer = """
            {"protocol":"ai.alphacompute.screen.v1","view":"browser","layer":"%s","revision":8,
             "controls":[{"role":"field","label":"Address","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2"},
                         {"role":"button","label":"Clear address","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c4"},
                         {"role":"button","label":"Cancel editing","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c3"}]}
            """;
        for (String layer : List.of("browser-address", "browser-loaded-address")) {
            String offered = draftOffer.formatted(layer);
            var address = ThinNotesObservation.offer(browser, offered);
            assertNotNull(address);
            assertEquals("Edit address", address.publicTitle());
            assertEquals(List.of("Address", "Clear address", "Cancel editing"), address.controls().stream().map(ThinNotesObservation.Control::label).toList());
            assertNull(ThinNotesObservation.offer(otherCarrier, offered));
            assertNull(ThinNotesObservation.offer(files, offered.replace("\"view\":\"browser\"", "\"view\":\"files\"")));
            assertNull(ThinNotesObservation.offer(browser, offered.replace("Cancel editing", "Go")));
            assertNull(ThinNotesObservation.offer(browser, offered.replace("Clear address", "Clear browsing data")));
            assertNull(ThinNotesObservation.offer(browser, offered.replace("\"role\":\"field\"", "\"role\":\"button\"")));
            assertNull(ThinNotesObservation.offer(browser, offered.replace("\"label\":\"Address\"", "\"label\":\"Address\",\"value\":\"https://example.test/private\"")));
        }
    }

    @Test public void admitsOnlyThePublicBrowserNavigationControls() {
        var policy = AlphaSuitePolicy.defaults();
        var browser = new ThinNotesObservation.Profile(policy.ruleForView("Browser"), ThinNotesObservation.APP_ACTION);
        var otherCarrier = new ThinNotesObservation.Profile(browser.app(), ThinNotesObservation.ACTION);
        var files = new ThinNotesObservation.Profile(policy.ruleForView("Files"), ThinNotesObservation.APP_ACTION);
        String failure = """
            {"protocol":"ai.alphacompute.screen.v1","view":"browser","layer":"browser-failed","revision":8,
             "controls":[{"role":"button","label":"Edit address","id":"b54c40df-7eb4-4cfe-ad11-6095294b63c2"}]}
            """;
        var failed = ThinNotesObservation.offer(browser, failure);
        assertNotNull(failed);
        assertEquals("Page unavailable", failed.publicTitle());
        assertEquals(List.of("Edit address"), failed.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertNull(ThinNotesObservation.offer(otherCarrier, failure));
        assertNull(ThinNotesObservation.offer(files, failure.replace("\"view\":\"browser\"", "\"view\":\"files\"")));
        assertNull(ThinNotesObservation.offer(browser, failure.replace("Edit address", "Open in browser")));
        assertNull(ThinNotesObservation.offer(browser, failure.replace("button", "field")));
        assertNull(ThinNotesObservation.offer(browser, failure.replace("\"id\":", "\"value\":\"https://example.test/private\",\"id\":")));
        assertNull(ThinNotesObservation.offer(browser, failure.replace("]}", ",{\"role\":\"button\",\"label\":\"Go\"}]}")));

        String offered = """
            {"protocol":"ai.alphacompute.screen.v1","view":"browser","layer":"browser-switcher","revision":8,
             "controls":[{"role":"button","label":"Back to page","id":"b54c40df-7eb4-4cfe-ad11-6095294b63c2"},
                         {"role":"button","label":"New tab","id":"b54c40df-7eb4-4cfe-ad11-6095294b63c3"}]}
            """;
        var switcher = ThinNotesObservation.offer(browser, offered);
        assertNotNull(switcher);
        assertEquals("Tabs", switcher.publicTitle());
        assertEquals(List.of("Back to page", "New tab"), switcher.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertNull(ThinNotesObservation.offer(otherCarrier, offered));
        assertNull(ThinNotesObservation.offer(files, offered.replace("\"view\":\"browser\"", "\"view\":\"files\"")));
        assertNull(ThinNotesObservation.offer(browser, offered.replace("New tab", "New private tab")));
        assertNull(ThinNotesObservation.offer(browser, offered.replace("New tab", "Close current tab")));

        String positionLabel = "Open tab in position 1";
        String positionId = "103c9ba6-2ea3-437b-8ad9-5a32b699de17";
        String position = "{\"role\":\"button\",\"label\":\"%s\",\"id\":\"%s\"}".formatted(positionLabel, positionId);
        String withPosition = offered.replace("]}", "," + position + "]}");
        var switcherWithPosition = ThinNotesObservation.offer(browser, withPosition);
        assertNotNull(switcherWithPosition);
        assertEquals("Tabs", switcherWithPosition.publicTitle());
        assertEquals(List.of("Back to page", "New tab", positionLabel),
            switcherWithPosition.controls().stream().map(ThinNotesObservation.Control::label).toList());
        var tabButton = switcherWithPosition.controls().getLast();
        assertEquals(new ThinNotesObservation.Control(positionId, "button", positionLabel, null, false), tabButton);
        assertTrue(ThinNotesObservation.opensBrowserTabPosition(browser, "browser-switcher", tabButton.role(), tabButton.label()));
        assertNull(ThinNotesObservation.offer(otherCarrier, withPosition));
        assertNull(ThinNotesObservation.offer(files, withPosition.replace("\"view\":\"browser\",\"layer\":\"browser-switcher\"",
            "\"view\":\"files\",\"layer\":\"files-library\"")));
        assertNull(ThinNotesObservation.offer(browser, withPosition.replace("browser-switcher", "browser-page")));
        var app = browser.app();
        var differentPackage = new AlphaSuitePolicy.AppRule(app.id(), app.view(), app.surface(), "com.example.browser",
            app.agentRoutePrefixes(), app.cloudRoutePrefixes(), app.secureStoreSlots(), app.imageOnly());
        assertNull(ThinNotesObservation.offer(new ThinNotesObservation.Profile(differentPackage, ThinNotesObservation.APP_ACTION), withPosition));
        for (String malformed : List.of("Open tab in position 0", "Open tab in position 01", "Open tab in position 9", "Open tab in position 1 title",
            "open tab in position 1", " Open tab in position 1")) {
            assertNull(ThinNotesObservation.offer(browser, withPosition.replace(positionLabel, malformed)));
        }
        for (String metadata : List.of("\"disabled\":false", "\"value\":\"https://example.test/private\"", "\"consequence\":\"outward\"", "\"private\":false")) {
            assertNull(ThinNotesObservation.offer(browser, withPosition.replace(position, position.substring(0, position.length() - 1) + "," + metadata + "}")));
        }
        assertNull(ThinNotesObservation.offer(browser, withPosition.replace(position, position.replace("\"button\"", "\"field\""))));
        assertNull(ThinNotesObservation.offer(browser, withPosition.replace(",\"id\":\"" + positionId + "\"", "")));
        assertNull(ThinNotesObservation.offer(browser, withPosition.replace(positionId, "b54c40df-7eb4-4cfe-ad11-6095294b63c2")));
        assertNull(ThinNotesObservation.offer(browser, withPosition.replace("]}", "," + position.replace(positionId, "103c9ba6-2ea3-437b-8ad9-5a32b699de18") + "]}")));
        var allPositions = new ArrayList<String>();
        for (int ordinal = 1; ordinal <= 8; ordinal++) {
            allPositions.add(position.replace(positionLabel, "Open tab in position " + ordinal).replace(positionId, new UUID(0L, ordinal).toString()));
        }
        assertNotNull(ThinNotesObservation.offer(browser, offered.replace("]}", "," + String.join(",", allPositions.subList(1, 8)) + "]}")));
        assertNull(ThinNotesObservation.offer(browser, offered.replace("]}", "," + String.join(",", allPositions) + "]}")));
        assertNull(ThinNotesObservation.offer(browser, offered.replaceFirst("(?s)\\[.*\\]", "[" + String.join(",", allPositions) + "]")));

        String menuOffer = offered.replace("browser-switcher", "browser-menu")
            .replace("Back to page", "Close menu").replace("New tab", "Library, bookmarks and history");
        var menu = ThinNotesObservation.offer(browser, menuOffer);
        assertNotNull(menu);
        assertEquals("Browser menu", menu.publicTitle());
        assertEquals(List.of("Close menu", "Library, bookmarks and history"), menu.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertNull(ThinNotesObservation.offer(otherCarrier, menuOffer));
        assertNull(ThinNotesObservation.offer(browser, menuOffer.replace("Close menu", "Share")));
        assertNotNull(ThinNotesObservation.offer(browser, menuOffer.replace("Close menu", "Find in page")));
        String fullMenu = menuOffer.replace("]}", """
            ,{"role":"button","label":"New tab","id":"b54c40df-7eb4-4cfe-ad11-6095294b63c4"},
             {"role":"button","label":"Find in page","id":"b54c40df-7eb4-4cfe-ad11-6095294b63c5"}]}
            """);
        assertEquals(4, ThinNotesObservation.offer(browser, fullMenu).controls().size());
        assertNull(ThinNotesObservation.offer(otherCarrier, fullMenu));
        assertNull(ThinNotesObservation.offer(browser, fullMenu.replace("New tab", "New private tab")));
        assertNull(ThinNotesObservation.offer(browser, fullMenu.replace("\"button\",\"label\":\"New tab\"", "\"field\",\"label\":\"New tab\"")));

        String findOffer = offered.replace("browser-switcher", "browser-find").replace("Back to page", "Close find in page")
            .replace("\"role\":\"button\",\"label\":\"New tab\"", "\"role\":\"field\",\"label\":\"Find in page\"");
        var find = ThinNotesObservation.offer(browser, findOffer);
        assertNotNull(find);
        assertEquals("Find in page", find.publicTitle());
        assertEquals(List.of("Close find in page", "Find in page"), find.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertNull(ThinNotesObservation.offer(otherCarrier, findOffer));
        assertNull(ThinNotesObservation.offer(browser, findOffer.replace("Close find in page", "Next match")));
        assertNull(ThinNotesObservation.offer(browser, findOffer.replace("\"label\":\"Find in page\"", "\"label\":\"Find in page\",\"value\":\"private query\"")));

        String findSteps = """
            {"protocol":"ai.alphacompute.screen.v1","view":"browser","layer":"browser-find","revision":8,
             "controls":[{"role":"field","label":"Find in page","id":"b54c40df-7eb4-4cfe-ad11-6095294b63c2"},
                         {"role":"button","label":"Previous match","id":"b54c40df-7eb4-4cfe-ad11-6095294b63c3"},
                         {"role":"button","label":"Next match","id":"b54c40df-7eb4-4cfe-ad11-6095294b63c4"},
                         {"role":"button","label":"Close find in page","id":"b54c40df-7eb4-4cfe-ad11-6095294b63c5"}]}
            """;
        var steps = ThinNotesObservation.offer(browser, findSteps);
        assertNotNull(steps);
        assertEquals("Find in page", steps.publicTitle());
        assertEquals(List.of("Find in page", "Previous match", "Next match", "Close find in page"),
            steps.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertNull(ThinNotesObservation.offer(otherCarrier, findSteps));
        assertNull(ThinNotesObservation.offer(files, findSteps.replace("\"view\":\"browser\"", "\"view\":\"files\"")));
        assertNull(ThinNotesObservation.offer(browser, menuOffer.replace("Close menu", "Next match")));
        assertNull(ThinNotesObservation.offer(browser, findSteps.replace("Next match", "Private match")));
        assertNull(ThinNotesObservation.offer(browser, findSteps.replace("Previous match", "Next match")));
        assertNull(ThinNotesObservation.offer(browser, findSteps.replace("b54c40df-7eb4-4cfe-ad11-6095294b63c4", "b54c40df-7eb4-4cfe-ad11-6095294b63c3")));
        assertNull(ThinNotesObservation.offer(browser, findSteps.replace("\"role\":\"button\",\"label\":\"Next match\"", "\"role\":\"field\",\"label\":\"Next match\"")));
        assertNull(ThinNotesObservation.offer(browser, findSteps.replace("\"label\":\"Next match\"", "\"label\":\"Next match\",\"disabled\":true")));
        assertNull(ThinNotesObservation.offer(browser, findSteps.replace("\"label\":\"Next match\"", "\"label\":\"Next match\",\"consequence\":\"outward\"")));
        assertNull(ThinNotesObservation.offer(browser, findSteps.replace("\"label\":\"Find in page\"", "\"label\":\"Find in page\",\"value\":\"private query\"")));
        assertNull(ThinNotesObservation.offer(browser, findSteps.replace("{\"role\":\"button\",\"label\":\"Next match\",\"id\":\"b54c40df-7eb4-4cfe-ad11-6095294b63c4\"},", "")));
        assertNull(ThinNotesObservation.offer(browser, findSteps.replace("\"label\":\"Next match\",\"id\":\"b54c40df-7eb4-4cfe-ad11-6095294b63c4\"", "\"label\":\"Next match\"")));

        String libraryOffer = """
            {"protocol":"ai.alphacompute.screen.v1","view":"browser","layer":"browser-library","revision":8,
             "controls":[{"role":"button","label":"Back to page","id":"b54c40df-7eb4-4cfe-ad11-6095294b63c2"},
                         {"role":"tab","label":"Bookmarks"},
                         {"role":"tab","label":"History","id":"b54c40df-7eb4-4cfe-ad11-6095294b63c3"},
                         {"role":"button","label":"Retry","id":"b54c40df-7eb4-4cfe-ad11-6095294b63c4"}]}
            """;
        var library = ThinNotesObservation.offer(browser, libraryOffer);
        assertNotNull(library);
        assertEquals("Browser library", library.publicTitle());
        assertEquals(List.of("Back to page", "Bookmarks", "History", "Retry"), library.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertNull(ThinNotesObservation.offer(otherCarrier, libraryOffer));
        assertNull(ThinNotesObservation.offer(files, libraryOffer.replace("\"view\":\"browser\"", "\"view\":\"files\"")));
        assertNull(ThinNotesObservation.offer(browser, libraryOffer.replace("Retry", "Clear history")));
        assertNull(ThinNotesObservation.offer(browser, libraryOffer.replace("\"role\":\"button\",\"label\":\"Retry\"", "\"role\":\"tab\",\"label\":\"Retry\"")));
        assertNull(ThinNotesObservation.offer(browser, libraryOffer.replace(",\"id\":\"b54c40df-7eb4-4cfe-ad11-6095294b63c4\"", "")));
    }

    @Test public void admitsCalendarRetryOnlyOnItsSignedDay() {
        var policy = AlphaSuitePolicy.defaults();
        var calendar = new ThinNotesObservation.Profile(policy.ruleForView("Calendar"), ThinNotesObservation.APP_ACTION);
        var otherCarrier = new ThinNotesObservation.Profile(calendar.app(), ThinNotesObservation.ACTION);
        String displayed = """
            {"protocol":"ai.alphacompute.screen.v1","view":"calendar","layer":"calendar-day","revision":2,
             "controls":[{"role":"button","label":"Retry","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2"}]}
            """;
        var offered = ThinNotesObservation.offer(calendar, displayed);
        assertNotNull(offered);
        var control = offered.controls().getFirst();
        assertTrue(ThinNotesObservation.retriesCalendarDay(calendar, offered.layer(), control.role(), control.label()));
        assertNull(ThinNotesObservation.offer(otherCarrier, displayed));
        assertNull(ThinNotesObservation.offer(calendar, displayed.replace("calendar-day", "calendar-search")));
        assertNotNull(ThinNotesObservation.offer(calendar, displayed.replace("calendar-day", "calendar-search").replace("Retry", "New event")));
        assertNull(ThinNotesObservation.offer(calendar, displayed.replace("\"button\"", "\"field\"")));
        assertNull(ThinNotesObservation.offer(calendar, displayed.replace(",\"id\":\"c54c40df-7eb4-4cfe-ad11-6095294b63c2\"", "")));
    }

    // spec/app/calendar/editor.md, "The owner restores the draft offered, read against the event as it now is, or discards it"
    @Test public void resumesCalendarEventDraftsOnlyFromSignedDayAndSearchOffers() {
        var policy = AlphaSuitePolicy.defaults();
        var app = policy.ruleForView("Calendar");
        var calendar = new ThinNotesObservation.Profile(app, ThinNotesObservation.APP_ACTION);
        var otherPackage = new AlphaSuitePolicy.AppRule(app.id(), app.view(), app.surface(), "com.example.calendar",
            app.agentRoutePrefixes(), app.cloudRoutePrefixes(), app.secureStoreSlots(), app.imageOnly());
        var label = "Resume event draft";
        var id = "57f55984-b267-4e53-8215-030dc886d830";
        var displayed = """
            {"protocol":"ai.alphacompute.screen.v1","view":"calendar","layer":"calendar-day","revision":3,
             "controls":[{"role":"button","label":"%s","id":"%s"}]}
            """.formatted(label, id);
        for (String layer : List.of("calendar-day", "calendar-search")) {
            var offer = ThinNotesObservation.offer(calendar, displayed.replace("calendar-day", layer));
            assertNotNull(offer);
            assertEquals(List.of(new ThinNotesObservation.Control(id, "button", label, null, false)), offer.controls());
            var resume = offer.controls().getFirst();
            assertTrue(ThinNotesObservation.resumesCalendarEventDraft(calendar, offer.layer(), resume.role(), resume.label()));
        }
        assertNull(ThinNotesObservation.offer(new ThinNotesObservation.Profile(app, ThinNotesObservation.ACTION), displayed));
        assertNull(ThinNotesObservation.offer(new ThinNotesObservation.Profile(otherPackage, ThinNotesObservation.APP_ACTION), displayed));
        assertNull(ThinNotesObservation.offer(new ThinNotesObservation.Profile(policy.ruleForView("Browser"), ThinNotesObservation.APP_ACTION),
            displayed.replace("\"calendar\"", "\"browser\"").replace("calendar-day", "browser-page")));
        for (String layer : List.of("calendar-event-detail", "calendar-new-event", "calendar-edit-event")) {
            assertNull(ThinNotesObservation.offer(calendar, displayed.replace("calendar-day", layer)));
        }
        for (String malformed : List.of(" resume event draft", "Resume event draft ", "Resume event draft for Private title")) {
            assertNull(ThinNotesObservation.offer(calendar, displayed.replace(label, malformed)));
        }
        for (String metadata : List.of("\"disabled\":false", "\"value\":\"private title\"", "\"consequence\":\"outward\"", "\"draftId\":1")) {
            assertNull(ThinNotesObservation.offer(calendar, displayed.replace("\"" + id + "\"}", "\"" + id + "\"," + metadata + "}")));
        }
        assertNull(ThinNotesObservation.offer(calendar, displayed.replace("\"button\"", "\"field\"")));
        assertNull(ThinNotesObservation.offer(calendar, displayed.replace(",\"id\":\"" + id + "\"", "")));
        assertNull(ThinNotesObservation.offer(calendar, displayed.replace(id, "123")));
    }

    @Test public void admitsPrivateCalendarEventPositionsOnlyOnSignedCalendarLists() {
        var policy = AlphaSuitePolicy.defaults();
        var app = policy.ruleForView("Calendar");
        var calendar = new ThinNotesObservation.Profile(app, ThinNotesObservation.APP_ACTION);
        var otherCarrier = new ThinNotesObservation.Profile(app, ThinNotesObservation.ACTION);
        var otherPackage = new AlphaSuitePolicy.AppRule(app.id(), app.view(), app.surface(), "com.example.calendar",
            app.agentRoutePrefixes(), app.cloudRoutePrefixes(), app.secureStoreSlots(), app.imageOnly());
        var mislabeled = new ThinNotesObservation.Profile(otherPackage, ThinNotesObservation.APP_ACTION);
        var otherApp = new ThinNotesObservation.Profile(policy.ruleForView("Browser"), ThinNotesObservation.APP_ACTION);
        var label = "Open event in position 1";
        var id = "2adf3847-d962-41ef-8270-8a5fe31d2d5c";
        var last = "Open event in position 999999999";
        var lastId = "5caa6992-1ac8-47ce-a61d-377dc9adcb76";
        var todayId = "3a48cf73-2800-4310-ac22-c6ff7ddedec5";
        var displayed = """
            {"protocol":"ai.alphacompute.screen.v1","view":"calendar","layer":"calendar-day","revision":8,
             "controls":[{"role":"button","label":"Today","id":"%s"},{"role":"button","label":"%s","id":"%s"},
                         {"role":"button","label":"%s","id":"%s"}]}
            """.formatted(todayId, label, id, last, lastId);
        var offer = ThinNotesObservation.offer(calendar, displayed);
        assertNotNull(offer);
        assertEquals(List.of(new ThinNotesObservation.Control(todayId, "button", "Today", null, false),
            new ThinNotesObservation.Control(id, "button", label, null, false),
            new ThinNotesObservation.Control(lastId, "button", last, null, false)), offer.controls());
        assertNull(ThinNotesObservation.offer(otherCarrier, displayed));
        assertNull(ThinNotesObservation.offer(mislabeled, displayed));
        assertNull(ThinNotesObservation.offer(otherApp, displayed.replace("\"view\":\"calendar\"", "\"view\":\"browser\"")
            .replace("calendar-day", "browser-page")));
        for (String layer : List.of("calendar-search", "calendar-event-detail", "calendar-new-event")) {
            assertNull(ThinNotesObservation.offer(calendar, displayed.replace("calendar-day", layer)));
        }
        var search = displayed.replace("calendar-day", "calendar-search")
            .replace("\"button\",\"label\":\"Today\"", "\"field\",\"label\":\"Search events\"");
        var results = ThinNotesObservation.offer(calendar, search);
        assertNotNull(results);
        assertEquals(offer.controls().subList(1, 3), results.controls().subList(1, 3));
        assertNull(ThinNotesObservation.offer(otherCarrier, search));
        assertNull(ThinNotesObservation.offer(mislabeled, search));
        assertNull(ThinNotesObservation.offer(calendar, search.replace("Search events", "Search events in London")));
        assertNull(ThinNotesObservation.offer(calendar, search.replace(label, "Open event in position 4").replace(last, label)));
        assertNull(ThinNotesObservation.offer(calendar, search.replace(label, label + " private title")));
        assertNull(ThinNotesObservation.offer(calendar, search.replace("\"" + id + "\"}", "\"" + id + "\",\"value\":\"private title\"}")));
        var invitations = displayed.replace("Open event in position", "Open invitation in position");
        var invitation = ThinNotesObservation.offer(calendar, invitations);
        assertNotNull(invitation);
        assertEquals(List.of(offer.controls().get(0),
            new ThinNotesObservation.Control(id, "button", "Open invitation in position 1", null, false),
            new ThinNotesObservation.Control(lastId, "button", "Open invitation in position 999999999", null, false)), invitation.controls());
        assertNull(ThinNotesObservation.offer(otherCarrier, invitations));
        assertNull(ThinNotesObservation.offer(mislabeled, invitations));
        assertNull(ThinNotesObservation.offer(otherApp, invitations.replace("\"view\":\"calendar\"", "\"view\":\"browser\"")
            .replace("calendar-day", "browser-page")));
        assertNull(ThinNotesObservation.offer(calendar, search.replace("Open event in position", "Open invitation in position")));
        assertNull(ThinNotesObservation.offer(calendar, invitations.replace("calendar-day", "calendar-event-detail")));
        assertNull(ThinNotesObservation.offer(calendar, invitations.replace("position 1", "position 3").replace("position 999999999", "position 2")));
        assertNull(ThinNotesObservation.offer(calendar, invitations.replace("\"button\",\"label\":\"Open invitation", "\"field\",\"label\":\"Open invitation")));
        assertNull(ThinNotesObservation.offer(calendar, invitations.replace(",\"id\":\"" + id + "\"", "")));
        for (String malformed : List.of("Open event in position 0", "Open event in position 01", "Open event in position 1000000000",
            "Open event in position 1 with a private title", "Open event in position 1 ", " open event in position 1", last)) {
            var invalid = displayed.replace(label + "\"", malformed + "\"");
            assertNull(ThinNotesObservation.offer(calendar, invalid));
            assertNull(ThinNotesObservation.offer(calendar, invalid.replace("event in position", "invitation in position")));
        }
        for (String metadata : List.of("\"disabled\":false", "\"value\":\"private title\"", "\"consequence\":\"outward\"", "\"eventId\":12")) {
            for (var day : List.of(displayed, invitations)) {
                assertNull(ThinNotesObservation.offer(calendar, day.replace("\"" + id + "\"}", "\"" + id + "\"," + metadata + "}")));
            }
        }
        assertNull(ThinNotesObservation.offer(calendar, displayed.replace("\"role\":\"button\",\"label\":\"" + label,
            "\"role\":\"field\",\"label\":\"" + label)));
        assertNull(ThinNotesObservation.offer(calendar, displayed.replace(",\"id\":\"" + id + "\"", "")));
        assertNull(ThinNotesObservation.offer(calendar, displayed.replace(id, todayId)));
        assertNull(ThinNotesObservation.offer(calendar, displayed.replace(id, "123")));
    }

    @Test public void describesOnlyTheDismissalOfTheSignedCalendarsSheet() {
        var policy = AlphaSuitePolicy.defaults();
        var calendar = new ThinNotesObservation.Profile(policy.ruleForView("Calendar"), ThinNotesObservation.APP_ACTION);
        var notes = new ThinNotesObservation.Profile(policy.ruleForView("Notes"), ThinNotesObservation.ACTION);
        var id = "a09ee84d-1d23-421e-a2aa-19cdb5970066";
        var encoded = """
            {"protocol":"ai.alphacompute.screen.v1","view":"calendar","layer":"calendar-calendars","revision":2,
             "controls":[{"role":"button","label":"Close calendars","id":"%s"}]}
            """.formatted(id);
        var offer = ThinNotesObservation.offer(calendar, encoded);
        assertNotNull(offer);
        assertEquals("Calendars", offer.publicTitle());
        assertEquals(List.of(new ThinNotesObservation.Control(id, "button", "Close calendars", null, false)), offer.controls());
        assertNull(ThinNotesObservation.offer(calendar, encoded.replace("Close calendars", "Connect Google Calendar")));
        assertNull(ThinNotesObservation.offer(calendar, encoded.replace("\"button\"", "\"field\"")));
        assertNull(ThinNotesObservation.offer(notes, encoded.replace("\"view\":\"calendar\"", "\"view\":\"notes\"")));
    }

    @Test public void describesOnlyCancelAndTheReturnOfTheSignedCalendarReminderDraft() {
        var app = AlphaSuitePolicy.defaults().ruleForView("Calendar");
        var calendar = new ThinNotesObservation.Profile(app, ThinNotesObservation.APP_ACTION);
        var id = "a09ee84d-1d23-421e-a2aa-19cdb5970067";
        var encoded = """
            {"protocol":"ai.alphacompute.screen.v1","view":"calendar","layer":"calendar-reminder-discard","revision":2,
             "controls":[{"role":"button","label":"Cancel","id":"%s"}]}
            """.formatted(id);
        var offer = ThinNotesObservation.offer(calendar, encoded);
        assertNotNull(offer);
        assertEquals("Discard calendar draft?", offer.publicTitle());
        assertEquals(List.of(new ThinNotesObservation.Control(id, "button", "Cancel", null, false)), offer.controls());
        assertNull(ThinNotesObservation.offer(calendar, encoded.replace("Cancel", "Discard")));
        assertNull(ThinNotesObservation.offer(calendar, encoded.replace("Cancel\"", "Cancel\",\"value\":\"private title\"")));
        assertNull(ThinNotesObservation.offer(new ThinNotesObservation.Profile(app, ThinNotesObservation.ACTION), encoded));

        var returned = """
            {"protocol":"ai.alphacompute.screen.v1","view":"calendar","layer":"calendar-reminder-draft","revision":3,"controls":[]}
            """;
        var draft = ThinNotesObservation.offer(calendar, returned);
        assertNotNull(draft);
        assertEquals("Calendar reminder draft", draft.publicTitle());
        assertTrue(draft.controls().isEmpty());
        assertNull(ThinNotesObservation.offer(calendar, encoded.replace("calendar-reminder-discard", "calendar-reminder-draft")));
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test public void calendarConflictReportsOnlyTheFixedStatusOnTheAppSurface() {
        var app = AlphaSuitePolicy.defaults().ruleForView("Calendar");
        var calendar = new ThinNotesObservation.Profile(app, ThinNotesObservation.APP_ACTION);
        var encoded = """
            {"protocol":"ai.alphacompute.screen.v1","view":"calendar","layer":"calendar-event-changed","revision":1,"controls":[]}
            """;
        var offer = ThinNotesObservation.offer(calendar, encoded);
        assertNotNull(offer);
        assertEquals("Event changed", offer.publicTitle());
        assertTrue(offer.controls().isEmpty());
        assertNull(ThinNotesObservation.offer(calendar, encoded.replace("[]", "[{\"role\":\"button\",\"label\":\"Keep my changes\"}]")));
        assertNull(ThinNotesObservation.offer(calendar, encoded.replace("[]", "[],\"title\":\"private title\"")));
        assertNull(ThinNotesObservation.offer(new ThinNotesObservation.Profile(app, ThinNotesObservation.ACTION), encoded));
    }

    @Test public void describesCalendarRepeatPhoneDestinationAndAlertOnItsSignedNewEventDraft() {
        var policy = AlphaSuitePolicy.defaults();
        var calendar = new ThinNotesObservation.Profile(policy.ruleForView("Calendar"), ThinNotesObservation.APP_ACTION);
        var otherCarrier = new ThinNotesObservation.Profile(calendar.app(), ThinNotesObservation.ACTION);
        String displayed = """
            {"protocol":"ai.alphacompute.screen.v1","view":"calendar","layer":"calendar-new-event","revision":2,
             "controls":[{"role":"button","label":"Back to calendar","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2"},
                         {"role":"toggle","label":"Daily","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c3"},
                         {"role":"toggle","label":"Weekly","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c4"},
                         {"role":"toggle","label":"This phone's calendar","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c5"},
                         {"role":"toggle","label":"None","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c6"}]}
            """;
        var offered = ThinNotesObservation.offer(calendar, displayed);
        assertNotNull(offered);
        assertEquals("New event", offered.publicTitle());
        assertEquals(List.of("Back to calendar", "Daily", "Weekly", "This phone's calendar", "None"),
            offered.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertNull(ThinNotesObservation.offer(otherCarrier, displayed));
        assertNull(ThinNotesObservation.offer(calendar, displayed.replace("\"role\":\"toggle\",\"label\":\"Daily\"", "\"role\":\"field\",\"label\":\"Daily\"")));
        assertNull(ThinNotesObservation.offer(calendar, displayed.replace("calendar-new-event", "calendar-edit-event")));
        assertNull(ThinNotesObservation.offer(calendar, displayed.replace("\"role\":\"toggle\",\"label\":\"This phone's calendar\"", "\"role\":\"button\",\"label\":\"This phone's calendar\"")));
        assertNull(ThinNotesObservation.offer(calendar, displayed.replace(",\"id\":\"c54c40df-7eb4-4cfe-ad11-6095294b63c5\"", "")));
        for (var label : List.of("None", "At start", "10 min", "1 hour")) {
            String offer = displayed.replace("\"None\"", "\"" + label + "\"");
            var selected = ThinNotesObservation.offer(calendar, offer);
            assertNotNull(selected);
            assertEquals(label, selected.controls().getLast().label());
            assertNull(ThinNotesObservation.offer(otherCarrier, offer));
            assertNull(ThinNotesObservation.offer(calendar, offer.replace("\"role\":\"toggle\",\"label\":\"" + label, "\"role\":\"button\",\"label\":\"" + label)));
            assertNull(ThinNotesObservation.offer(calendar, offer.replace(",\"id\":\"c54c40df-7eb4-4cfe-ad11-6095294b63c6\"", "")));
            assertNull(ThinNotesObservation.offer(calendar, offer.replace("\"label\":\"" + label + "\"", "\"label\":\"" + label + "\",\"disabled\":true")));
            assertNull(ThinNotesObservation.offer(calendar, """
                {"protocol":"ai.alphacompute.screen.v1","view":"calendar","layer":"calendar-edit-event","revision":2,
                 "controls":[{"role":"toggle","label":"%s","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c6"}]}
                """.formatted(label)));
        }
    }

    @Test public void admitsTheSignedRemindersOverviewSearchControlsWithoutValues() {
        var policy = AlphaSuitePolicy.defaults();
        var reminders = new ThinNotesObservation.Profile(policy.ruleForView("Reminders"), ThinNotesObservation.APP_ACTION);
        var otherCarrier = new ThinNotesObservation.Profile(reminders.app(), ThinNotesObservation.ACTION);
        String displayed = """
            {"protocol":"ai.alphacompute.screen.v1","view":"reminders","layer":"reminders-lists","revision":2,
             "controls":[{"role":"field","label":"Search reminders","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2"},
                         {"role":"button","label":"Clear","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c3"}]}
            """;
        var offered = ThinNotesObservation.offer(reminders, displayed);
        assertNotNull(offered);
        assertEquals(List.of("Search reminders", "Clear"), offered.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertNull(ThinNotesObservation.offer(otherCarrier, displayed));
        assertNull(ThinNotesObservation.offer(reminders, displayed.replace("\"role\":\"button\",\"label\":\"Clear\"", "\"role\":\"field\",\"label\":\"Clear\"")));
        assertNull(ThinNotesObservation.offer(reminders, displayed.replace("\"label\":\"Search reminders\"", "\"label\":\"Search reminders\",\"value\":\"private query\"")));
    }

    @Test public void admitsOnlyTheSignedRemindersSortMenuControlsAndSelections() {
        var policy = AlphaSuitePolicy.defaults();
        var reminders = new ThinNotesObservation.Profile(policy.ruleForView("Reminders"), ThinNotesObservation.APP_ACTION);
        var wrongCarrier = new ThinNotesObservation.Profile(reminders.app(), ThinNotesObservation.ACTION);
        var workflows = new ThinNotesObservation.Profile(policy.ruleForView("Workflows"), ThinNotesObservation.APP_ACTION);
        String menu = """
            {"protocol":"ai.alphacompute.screen.v1","view":"reminders","layer":"reminders-sort-filter","revision":12,"controls":[%s]}
            """;
        String checkedSort = "{\"role\":\"option\",\"label\":\"Sort by Due date\"}";
        String checkedPriority = "{\"role\":\"option\",\"label\":\"All priorities\"}";
        String handle = "c54c40df-7eb4-4cfe-ad11-6095294b63c1";
        String choice = "{\"role\":\"option\",\"label\":\"Sort by Title\",\"id\":\"" + handle + "\"}";
        String mixed = menu.formatted(String.join(",", checkedSort, choice, checkedPriority));
        var offer = ThinNotesObservation.offer(reminders, mixed);
        assertNotNull(offer);
        assertEquals("Sort and filter", offer.publicTitle());
        assertEquals(List.of(
            new ThinNotesObservation.Control(null, "option", "Sort by Due date", null, false, "selected"),
            new ThinNotesObservation.Control(handle, "option", "Sort by Title", null, false),
            new ThinNotesObservation.Control(null, "option", "All priorities", null, false, "selected")
        ), offer.controls());
        assertNotNull(ThinNotesObservation.offer(reminders, menu.formatted(checkedSort)));
        assertNotNull(ThinNotesObservation.offer(reminders, menu.formatted(choice.replace("option", "button"))));
        assertNull(ThinNotesObservation.offer(reminders, menu.formatted(checkedSort.replace("option", "button"))));
        assertNull(ThinNotesObservation.offer(reminders, mixed.replace("\"label\":\"All priorities\"", "\"label\":\"All priorities\",\"value\":\"selected\"")));
        assertNull(ThinNotesObservation.offer(reminders, mixed.replace("\"label\":\"All priorities\"", "\"label\":\"All priorities\",\"disabled\":true")));
        assertNull(ThinNotesObservation.offer(reminders, menu.formatted(checkedSort + "," + checkedSort.replace("Due date", "Created"))));
        assertNull(ThinNotesObservation.offer(reminders, menu.formatted(checkedPriority + "," + checkedPriority.replace("All priorities", "High priority"))));
        String showCompleted = choice.replace("option", "button").replace("Sort by Title", "Show completed");
        assertNotNull(ThinNotesObservation.offer(reminders, menu.formatted(showCompleted)));
        assertNull(ThinNotesObservation.offer(reminders, menu.formatted(showCompleted.replace("Show completed", "Clear completed"))));
        assertNull(ThinNotesObservation.offer(reminders, menu.formatted(checkedSort.replace("Sort by Due date", "Show completed"))));
        assertNull(ThinNotesObservation.offer(wrongCarrier, mixed));
        assertNull(ThinNotesObservation.offer(workflows, mixed.replace("\"view\":\"reminders\"", "\"view\":\"workflows\"")));
        var otherLayer = ThinNotesObservation.offer(reminders, mixed.replace("reminders-sort-filter", "reminders-items"));
        assertNotNull(otherLayer);
        assertNull(otherLayer.publicTitle());
        assertTrue(otherLayer.controls().stream().noneMatch(control -> control.value() != null));
    }

    @Test public void admitsPrivateReminderPositionsOnlyInTheSignedItemsList() {
        var policy = AlphaSuitePolicy.defaults();
        var app = policy.ruleForView("Reminders");
        var reminders = new ThinNotesObservation.Profile(app, ThinNotesObservation.APP_ACTION);
        var otherCarrier = new ThinNotesObservation.Profile(app, ThinNotesObservation.ACTION);
        var otherPackage = new AlphaSuitePolicy.AppRule(app.id(), app.view(), app.surface(), "com.example.reminders",
            app.agentRoutePrefixes(), app.cloudRoutePrefixes(), app.secureStoreSlots(), app.imageOnly());
        var mislabeled = new ThinNotesObservation.Profile(otherPackage, ThinNotesObservation.APP_ACTION);
        var otherApp = new ThinNotesObservation.Profile(policy.ruleForView("Browser"), ThinNotesObservation.APP_ACTION);
        String title = "Open reminder in position 1";
        String last = "Open reminder in position 999999999";
        String id = "7dfaafbf-8e30-4dbc-a1ba-cae36d77da2f";
        String lastId = "5caa6992-1ac8-47ce-a61d-377dc9adcb76";
        String backId = "3a48cf73-2800-4310-ac22-c6ff7ddedec5";
        String displayed = """
            {"protocol":"ai.alphacompute.screen.v1","view":"reminders","layer":"reminders-items","revision":5,
             "controls":[{"role":"button","label":"Back","id":"%s"},{"role":"button","label":"%s","id":"%s"},
                         {"role":"button","label":"%s","id":"%s"}]}
            """.formatted(backId, title, id, last, lastId);
        var offer = ThinNotesObservation.offer(reminders, displayed);
        assertNotNull(offer);
        assertEquals(List.of(new ThinNotesObservation.Control(backId, "button", "Back", null, false),
            new ThinNotesObservation.Control(id, "button", title, null, false),
            new ThinNotesObservation.Control(lastId, "button", last, null, false)), offer.controls());
        assertTrue(ThinNotesObservation.opensReminderPosition(reminders, offer.layer(), "button", title));
        assertFalse(ThinNotesObservation.opensReminderPosition(reminders, offer.layer(), "button", "Save"));
        String lists = displayed.replace("reminders-items", "reminders-lists")
            .replace("Open reminder in position", "Open list in position").replace("999999999", "32");
        var overview = ThinNotesObservation.offer(reminders, lists);
        assertNotNull(overview);
        assertTrue(ThinNotesObservation.opensReminderPosition(reminders, overview.layer(), "button", "Open list in position 32"));
        String picker = lists.replace("reminders-lists", "reminders-task-list")
            .replace("\"label\":\"Open list", "\"consequence\":\"destructive\",\"label\":\"Select list");
        var choices = ThinNotesObservation.offer(reminders, picker);
        assertNotNull(choices);
        assertEquals("List", choices.publicTitle());
        String firstChoice = "Select list in position 1";
        String lastChoice = "Select list in position 32";
        assertEquals(List.of(new ThinNotesObservation.Control(backId, "button", "Back", null, false),
            new ThinNotesObservation.Control(id, "button", firstChoice, "destructive", false),
            new ThinNotesObservation.Control(lastId, "button", lastChoice, "destructive", false)), choices.controls());
        assertTrue(ThinNotesObservation.opensReminderPosition(reminders, choices.layer(), "button", lastChoice));
        assertEquals("destructive", ThinNotesObservation.ownerReviewConsequence(reminders, choices.layer(), "button", firstChoice));
        assertNull(ThinNotesObservation.ownerReviewConsequence(reminders, choices.layer(), "button", "Back"));
        assertNull(ThinNotesObservation.offer(otherCarrier, picker));
        assertNull(ThinNotesObservation.offer(mislabeled, picker));
        assertNull(ThinNotesObservation.offer(otherApp, picker.replace("\"reminders\"", "\"browser\"")));
        assertNull(ThinNotesObservation.offer(reminders, picker.replace("reminders-task-list", "reminders-lists")));
        assertNull(ThinNotesObservation.offer(reminders, picker.replace("\"consequence\":\"destructive\",", "")));
        assertNull(ThinNotesObservation.offer(reminders, picker.replace("destructive", "outward")));
        assertNull(ThinNotesObservation.offer(reminders, picker.replace("Back", "Save")));
        assertNull(ThinNotesObservation.offer(reminders, picker.replace(lastId, id)));
        assertNull(ThinNotesObservation.offer(reminders, picker.replace("\"id\":\"" + id + "\"", "\"value\":\"Private\"")));
        assertNull(ThinNotesObservation.offer(reminders, picker.replace("\"id\":\"" + id, "\"value\":\"Private\",\"id\":\"" + id)));
        assertNull(ThinNotesObservation.offer(reminders, picker.replace(lastChoice, "Select list in position 2").replace(firstChoice, "Select list in position 3")));
        for (String invalid : List.of("Private", "Select list in position 0", "Select list in position 01", "Select list in position 33",
            "Select list in position 32 Private", "Select list in position 32 ", "Open list in position 2", firstChoice)) {
            assertNull(ThinNotesObservation.offer(reminders, picker.replace(lastChoice, invalid)));
        }
        assertNull(ThinNotesObservation.offer(otherCarrier, lists));
        assertNull(ThinNotesObservation.offer(mislabeled, lists));
        assertNull(ThinNotesObservation.offer(reminders, lists.replace("reminders-lists", "reminders-items")));
        assertNull(ThinNotesObservation.offer(reminders, lists.replace("reminders-lists", "reminders-search")));
        assertNull(ThinNotesObservation.offer(reminders, lists.replace("\"button\",\"label\":\"Open list", "\"field\",\"label\":\"Open list")));
        assertNull(ThinNotesObservation.offer(reminders, lists.replace("\"" + id + "\"}", "\"" + id + "\",\"value\":\"private\"}")));
        for (String invalid : List.of("0", "01", "1", "33", "32 Shopping", "32 ")) {
            assertNull(ThinNotesObservation.offer(reminders, lists.replace("position 32", "position " + invalid)));
        }
        assertNull(ThinNotesObservation.offer(otherCarrier, displayed));
        assertNull(ThinNotesObservation.offer(mislabeled, displayed));
        assertNull(ThinNotesObservation.offer(otherApp, displayed.replace("\"view\":\"reminders\"", "\"view\":\"browser\"")));
        for (String layer : List.of("reminders-lists", "reminders-task-draft", "reminders-sort-filter")) {
            assertNull(ThinNotesObservation.offer(reminders, displayed.replace("reminders-items", layer)));
        }
        for (String invalid : List.of("Open reminder in position 0", "Open reminder in position 01", "Open reminder in position 1000000000",
            "Open reminder in position 1 Shower", "Open reminder in position 1 ", " open reminder in position 1", last)) {
            assertNull(ThinNotesObservation.offer(reminders, displayed.replace(title + "\"", invalid + "\"")));
        }
        for (String metadata : List.of("\"disabled\":false", "\"value\":\"private title\"", "\"consequence\":\"outward\"", "\"reminderId\":12")) {
            assertNull(ThinNotesObservation.offer(reminders, displayed.replace("\"" + id + "\"}", "\"" + id + "\"," + metadata + "}")));
        }
        assertNull(ThinNotesObservation.offer(reminders, displayed.replace("\"role\":\"button\",\"label\":\"" + title,
            "\"role\":\"field\",\"label\":\"" + title)));
        assertNull(ThinNotesObservation.offer(reminders, displayed.replace(",\"id\":\"" + id + "\"", "")));
        assertNull(ThinNotesObservation.offer(reminders, displayed.replace(id, lastId)));
        assertNull(ThinNotesObservation.offer(reminders, displayed.replace(id, "123")));
    }

    @Test public void admitsSignedRemindersSearchWithOnlyPrivateQueryAndResultHandles() {
        var policy = AlphaSuitePolicy.defaults();
        var app = policy.ruleForView("Reminders");
        var reminders = new ThinNotesObservation.Profile(app, ThinNotesObservation.APP_ACTION);
        var otherCarrier = new ThinNotesObservation.Profile(app, ThinNotesObservation.ACTION);
        var otherPackage = new AlphaSuitePolicy.AppRule(app.id(), app.view(), app.surface(), "com.example.reminders",
            app.agentRoutePrefixes(), app.cloudRoutePrefixes(), app.secureStoreSlots(), app.imageOnly());
        var mislabeled = new ThinNotesObservation.Profile(otherPackage, ThinNotesObservation.APP_ACTION);
        var otherApp = new ThinNotesObservation.Profile(policy.ruleForView("Browser"), ThinNotesObservation.APP_ACTION);
        String search = "Search reminders";
        String result = "Open reminder in position 2";
        String queryId = "7dfaafbf-8e30-4dbc-a1ba-cae36d77da2f";
        String resultId = "5caa6992-1ac8-47ce-a61d-377dc9adcb76";
        String clearId = "3a48cf73-2800-4310-ac22-c6ff7ddedec5";
        String createId = "c54c40df-7eb4-4cfe-ad11-6095294b63c4";
        String packet = """
            {"protocol":"ai.alphacompute.screen.v1","view":"reminders","layer":"reminders-search","revision":5,
             "controls":[{"role":"field","label":"%s","id":"%s"},{"role":"button","label":"Clear","id":"%s"},
                         {"role":"button","label":"New reminder","id":"%s"},{"role":"button","label":"%s","id":"%s"}]}
            """.formatted(search, queryId, clearId, createId, result, resultId);
        var offer = ThinNotesObservation.offer(reminders, packet);
        assertNotNull(offer);
        assertEquals(search, offer.publicTitle());
        assertEquals(List.of(new ThinNotesObservation.Control(queryId, "field", search, null, false),
            new ThinNotesObservation.Control(clearId, "button", "Clear", null, false),
            new ThinNotesObservation.Control(createId, "button", "New reminder", null, false),
            new ThinNotesObservation.Control(resultId, "button", result, null, false)), offer.controls());
        assertTrue(ThinNotesObservation.opensReminderPosition(reminders, offer.layer(), "button", result));
        assertTrue(ThinNotesObservation.returnsFromReminderEditor(reminders, "reminders-task-draft", "button", "Back"));
        assertFalse(ThinNotesObservation.returnsFromReminderEditor(reminders, offer.layer(), "button", "Back"));
        assertFalse(ThinNotesObservation.returnsFromReminderEditor(reminders, "reminders-task-draft", "button", "Save"));
        assertFalse(ThinNotesObservation.returnsFromReminderEditor(otherCarrier, "reminders-task-draft", "button", "Back"));
        assertFalse(ThinNotesObservation.returnsFromReminderEditor(mislabeled, "reminders-task-draft", "button", "Back"));
        assertTrue(ThinNotesObservation.acceptsInput(reminders, offer.layer(), "field", search, "Alpha lab fixture"));
        assertFalse(ThinNotesObservation.acceptsInput(reminders, offer.layer(), "field", search, "Alpha\nfixture"));
        assertFalse(ThinNotesObservation.acceptsInput(reminders, offer.layer(), "field", "Title", "Alpha lab fixture"));
        assertNull(ThinNotesObservation.offer(otherCarrier, packet));
        assertNull(ThinNotesObservation.offer(mislabeled, packet));
        assertNull(ThinNotesObservation.offer(otherApp, packet.replace("\"view\":\"reminders\"", "\"view\":\"browser\"")));
        for (String invalid : List.of("Open reminder in position 02", "Open reminder in position 2: private title", "Save", "Delete")) {
            assertNull(ThinNotesObservation.offer(reminders, packet.replace(result, invalid)));
        }
        for (String id : List.of(queryId, clearId, createId, resultId)) {
            assertNull(ThinNotesObservation.offer(reminders, packet.replace(",\"id\":\"" + id + "\"", "")));
            for (String extra : List.of("\"value\":\"private\"", "\"disabled\":false", "\"consequence\":\"outward\"", "\"reminderId\":12")) {
                assertNull(ThinNotesObservation.offer(reminders, packet.replace("\"id\":\"" + id, extra + ",\"id\":\"" + id)));
            }
        }
        assertNull(ThinNotesObservation.offer(reminders, packet.replace("\"role\":\"field\"", "\"role\":\"button\"")));
        assertNull(ThinNotesObservation.offer(reminders, packet.replace(resultId, queryId)));
    }

    @Test public void admitsOnlyTheSignedRemindersListEditorClose() {
        var policy = AlphaSuitePolicy.defaults();
        var reminders = new ThinNotesObservation.Profile(policy.ruleForView("Reminders"), ThinNotesObservation.APP_ACTION);
        var otherCarrier = new ThinNotesObservation.Profile(reminders.app(), ThinNotesObservation.ACTION);
        String editor = """
            {"protocol":"ai.alphacompute.screen.v1","view":"reminders","layer":"reminders-list-draft","revision":4,
             "controls":[{"role":"button","label":"Close list editor","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c4"}]}
            """;
        var offered = ThinNotesObservation.offer(reminders, editor);
        assertNotNull(offered);
        assertEquals(List.of("Close list editor"), offered.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertNull(ThinNotesObservation.offer(otherCarrier, editor));
        assertNull(ThinNotesObservation.offer(reminders, editor.replace("reminders-list-draft", "reminders-lists")));
        assertNull(ThinNotesObservation.offer(reminders, editor.replace("\"button\"", "\"field\"")));
    }

    @Test public void admitsOnlyTheSignedMapsSearchControlsWithoutQueryOrPlaces() {
        var policy = AlphaSuitePolicy.defaults();
        var maps = new ThinNotesObservation.Profile(policy.ruleForView("Maps"), ThinNotesObservation.APP_ACTION);
        var otherCarrier = new ThinNotesObservation.Profile(maps.app(), ThinNotesObservation.ACTION);
        String displayed = """
            {"protocol":"ai.alphacompute.screen.v1","view":"maps","layer":"maps-search","revision":2,
             "controls":[{"role":"field","label":"Search Maps","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2"},
                         {"role":"button","label":"Back","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c3"},
                         {"role":"button","label":"Clear search","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c4"}]}
            """;
        var offered = ThinNotesObservation.offer(maps, displayed);
        assertNotNull(offered);
        assertEquals("Map search", offered.publicTitle());
        assertEquals(List.of("Search Maps", "Back", "Clear search"), offered.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertNull(ThinNotesObservation.offer(otherCarrier, displayed));
        assertNull(ThinNotesObservation.offer(maps, displayed.replace("maps-search", "maps-browse")));
        assertNull(ThinNotesObservation.offer(maps, displayed.replace("Clear search", "Clear recent searches")));
        assertNull(ThinNotesObservation.offer(maps, displayed.replace("Clear search", "Private place")));
        assertNull(ThinNotesObservation.offer(maps, displayed.replace("\"label\":\"Search Maps\"", "\"label\":\"Search Maps\",\"value\":\"private query\"")));
        String browse = """
            {"protocol":"ai.alphacompute.screen.v1","view":"maps","layer":"maps-browse","revision":3,
             "controls":[{"role":"field","label":"Search Maps","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2"}]}
            """;
        var field = offered.controls().getFirst();
        assertEquals(List.of(field), ThinNotesObservation.offer(maps, browse).controls());
        String both = browse.replace("]}", ",{\"role\":\"button\",\"label\":\"Search\",\"id\":\"c54c40df-7eb4-4cfe-ad11-6095294b63c3\"}]}");
        assertEquals(List.of("Search Maps", "Search"), ThinNotesObservation.offer(maps, both).controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertTrue(ThinNotesObservation.waitsForMapsSheet(maps, "maps-browse", field.role(), field.label()));
        assertFalse(ThinNotesObservation.waitsForMapsSheet(maps, "maps-search", field.role(), field.label()));
        assertTrue(ThinNotesObservation.acceptsInput(maps, "maps-browse", field.role(), field.label(), "x".repeat(300)));
        for (String invalid : List.of("x".repeat(301), "a\nb", "a\tb", "\u2028", "\uD800")) {
            assertFalse(ThinNotesObservation.acceptsInput(maps, "maps-browse", field.role(), field.label(), invalid));
        }
        var app = maps.app();
        var otherPackage = new ThinNotesObservation.Profile(new AlphaSuitePolicy.AppRule(app.id(), app.view(), app.surface(),
            "com.example.maps", app.agentRoutePrefixes(), app.cloudRoutePrefixes(), app.secureStoreSlots(), app.imageOnly()),
            ThinNotesObservation.APP_ACTION);
        for (var other : List.of(otherCarrier, otherPackage)) {
            assertNull(ThinNotesObservation.offer(other, browse));
            assertFalse(ThinNotesObservation.waitsForMapsSheet(other, "maps-browse", field.role(), field.label()));
            assertFalse(ThinNotesObservation.acceptsInput(other, "maps-browse", field.role(), field.label(), "harbour"));
        }
        assertNull(ThinNotesObservation.offer(maps, browse.replace("maps-browse", "maps-unknown")));
        assertNull(ThinNotesObservation.offer(maps, browse.replace("\"field\"", "\"button\"")));
        assertNull(ThinNotesObservation.offer(maps, browse.replace("Search Maps", "Search")));
        assertNull(ThinNotesObservation.offer(maps, browse.replace(",\"id\":\"" + field.id() + "\"", "")));
        for (String extra : List.of("\"value\":\"private query\"", "\"disabled\":true", "\"consequence\":\"outward\"")) {
            assertNull(ThinNotesObservation.offer(maps, browse.replace("\"id\":", extra + ",\"id\":")));
        }
        String raised = displayed.replace("]}", ",{\"role\":\"button\",\"label\":\"Raise the search\",\"id\":\"c54c40df-7eb4-4cfe-ad11-6095294b63c5\"}]}");
        for (String label : List.of("Raise the search", "Lower the search", "Show half the search")) {
            var resized = ThinNotesObservation.offer(maps, raised.replace("Raise the search", label));
            assertNotNull(resized);
            assertEquals(label, resized.controls().getLast().label());
            assertTrue(ThinNotesObservation.waitsForMapsSheet(maps, resized.layer(), "button", label));
        }
        assertNull(ThinNotesObservation.offer(otherCarrier, raised));
        assertNull(ThinNotesObservation.offer(maps, raised.replace("Clear search", "Lower the search")));
        assertNull(ThinNotesObservation.offer(maps, raised.replace("Raise the search", "Resize place sheet")));
        assertNull(ThinNotesObservation.offer(maps, raised.replace("\"button\",\"label\":\"Raise", "\"field\",\"label\":\"Raise")));
        assertNull(ThinNotesObservation.offer(maps, raised.replace(",\"id\":\"c54c40df-7eb4-4cfe-ad11-6095294b63c5\"", "")));
        assertNull(ThinNotesObservation.offer(maps, raised.replace("\"Raise the search\"", "\"Raise the search\",\"value\":\"private query\"")));
        String withCredits = raised.replace("]}", ",{\"role\":\"button\",\"label\":\"Map credits\",\"id\":\"c54c40df-7eb4-4cfe-ad11-6095294b63c6\"}]}");
        var search = ThinNotesObservation.offer(maps, withCredits);
        assertNotNull(search);
        assertEquals(List.of("Search Maps", "Back", "Clear search", "Raise the search", "Map credits"),
            search.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertNull(ThinNotesObservation.offer(otherCarrier, withCredits));
        assertNull(ThinNotesObservation.offer(maps, withCredits.replace("Map credits", "Provider attribution")));
        assertNull(ThinNotesObservation.offer(maps, withCredits.replace("\"button\",\"label\":\"Map credits\"", "\"field\",\"label\":\"Map credits\"")));
        assertNull(ThinNotesObservation.offer(maps, withCredits.replace("\"Map credits\"", "\"Map credits\",\"value\":\"private query\"")));
        assertNull(ThinNotesObservation.offer(maps, withCredits.replace(",\"id\":\"c54c40df-7eb4-4cfe-ad11-6095294b63c6\"", "")));
        assertNull(ThinNotesObservation.offer(maps, withCredits.replace("maps-search", "maps-credits")));
        String categories = withCredits.replace("Clear search", "Coffee");
        int position = 0;
        for (String category : List.of("Food", "Gas", "Pharmacy", "Groceries", "Gym")) {
            categories = categories.replace("]}", ",{\"role\":\"button\",\"label\":\"" + category
                + "\",\"id\":\"" + new UUID(0L, ++position) + "\"}]}");
        }
        var empty = ThinNotesObservation.offer(maps, categories);
        assertNotNull(empty);
        assertEquals(List.of("Search Maps", "Back", "Coffee", "Raise the search", "Map credits", "Food", "Gas", "Pharmacy", "Groceries", "Gym"),
            empty.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertNull(ThinNotesObservation.offer(otherCarrier, categories));
        var recenter = categories.replace("Coffee", "Recenter").replace("Raise the search", "Show half the search");
        assertNotNull(ThinNotesObservation.offer(maps, recenter));
        assertNull(ThinNotesObservation.offer(maps, recenter.replace("Recenter", "recenter")));
        assertNull(ThinNotesObservation.offer(maps, recenter.replace("Show half the search", "Raise the search")));
        assertNull(ThinNotesObservation.offer(maps, recenter.replace("Show half the search", "Lower the search")));
        assertNull(ThinNotesObservation.offer(otherCarrier, recenter));
        assertNull(ThinNotesObservation.offer(maps, recenter.replace("Recenter", "Recenter on home")));
        assertNull(ThinNotesObservation.offer(maps, withCredits.replace("Map credits", "Recenter")));
        assertNull(ThinNotesObservation.offer(maps, categories.replace("Coffee", "Clear search")));
        assertNull(ThinNotesObservation.offer(maps, categories.replace("Coffee", "Gym")));
        assertNull(ThinNotesObservation.offer(maps, categories.replace("Coffee", "Private cafe")));
        assertNull(ThinNotesObservation.offer(maps, categories.replace("\"button\",\"label\":\"Coffee\"", "\"field\",\"label\":\"Coffee\"")));
        assertNull(ThinNotesObservation.offer(maps, categories.replace(",\"id\":\"c54c40df-7eb4-4cfe-ad11-6095294b63c4\"", "")));
        assertNull(ThinNotesObservation.offer(maps, categories.replace("\"Coffee\"", "\"Coffee\",\"value\":\"private search\"")));
        String rows = withCredits.replace("]}", """
            ,{"role":"button","label":"Open result in position 2","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c7"},
             {"role":"button","label":"Open result in position 10","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c8"}]}
            """);
        var results = ThinNotesObservation.offer(maps, rows);
        assertNotNull(results);
        assertEquals("Open result in position 10", results.controls().getLast().label());
        assertNull(ThinNotesObservation.offer(otherCarrier, rows));
        for (String ordinal : List.of("0", "1", "2", "09", "11", "9 Cafe")) {
            assertNull(ThinNotesObservation.offer(maps, rows.replace("position 10", "position " + ordinal)));
        }
        assertNull(ThinNotesObservation.offer(maps, rows.replace("Clear search", "Coffee")));
        assertNull(ThinNotesObservation.offer(maps, rows.replace("maps-search", "maps-place")));
        String one = """
            {"protocol":"ai.alphacompute.screen.v1","view":"maps","layer":"maps-search","revision":2,
             "controls":[{"role":"button","label":"Open result in position 1","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c7"}]}
            """;
        assertNotNull(ThinNotesObservation.offer(maps, one));
        assertNull(ThinNotesObservation.offer(maps, one.replace("maps-search", "maps-unknown")));
        assertNull(ThinNotesObservation.offer(maps, one.replace("maps-search", "maps-unknown").replace("Open result in position 1", "Coffee")));
        assertNull(ThinNotesObservation.offer(maps, one.replace("maps-search", "maps-unknown").replace("Open result", " open result")));
        assertNull(ThinNotesObservation.offer(maps, rows.replace("\"button\",\"label\":\"Open result", "\"field\",\"label\":\"Open result")));
        assertNull(ThinNotesObservation.offer(maps, rows.replace(",\"id\":\"c54c40df-7eb4-4cfe-ad11-6095294b63c7\"", "")));
        assertNull(ThinNotesObservation.offer(maps, rows.replace("position 2\"", "position 2\",\"value\":\"private spot\"")));
    }

    @Test public void admitsOnlyTheSignedBrowseMapRetry() {
        var policy = AlphaSuitePolicy.defaults();
        var maps = new ThinNotesObservation.Profile(policy.ruleForView("Maps"), ThinNotesObservation.APP_ACTION);
        var otherCarrier = new ThinNotesObservation.Profile(maps.app(), ThinNotesObservation.ACTION);
        String retry = """
            {"protocol":"ai.alphacompute.screen.v1","view":"maps","layer":"maps-browse","revision":2,
             "controls":[{"role":"button","label":"Search","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2"},
                         {"role":"button","label":"Retry map","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c4"}]}
            """;
        var shown = ThinNotesObservation.offer(maps, retry);
        assertNotNull(shown);
        assertEquals(List.of("Search", "Retry map"), shown.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertNull(ThinNotesObservation.offer(otherCarrier, retry));
        assertNull(ThinNotesObservation.offer(maps, retry.replace("maps-browse", "maps-place")));
        var recenter = retry.replace("Retry map", "Recenter");
        assertNotNull(ThinNotesObservation.offer(maps, recenter));
        assertNull(ThinNotesObservation.offer(maps, recenter.replace("Search", "Retry map")));
        assertNull(ThinNotesObservation.offer(maps, recenter.replace("maps-browse", "maps-place")));
        assertNull(ThinNotesObservation.offer(maps, recenter.replace("\"Recenter\"", "\"Recenter\",\"value\":\"location\"")));
        assertNull(ThinNotesObservation.offer(maps, recenter.replace("\"button\",\"label\":\"Recenter\"", "\"field\",\"label\":\"Recenter\"")));
        assertNull(ThinNotesObservation.offer(maps, retry.replace("Retry map", "Retry connection")));
        assertNull(ThinNotesObservation.offer(maps, retry.replace("\"label\":\"Retry map\"", "\"label\":\"Retry map\",\"consequence\":\"outward\"")));
        assertNull(ThinNotesObservation.offer(maps, retry.replace("\"label\":\"Retry map\"", "\"label\":\"Retry map\",\"disabled\":true")));
    }

    @Test public void admitsOnlyTheSignedMapCreditsToggle() {
        var maps = new ThinNotesObservation.Profile(AlphaSuitePolicy.defaults().ruleForView("Maps"), ThinNotesObservation.APP_ACTION);
        var wrongCarrier = new ThinNotesObservation.Profile(maps.app(), ThinNotesObservation.ACTION);
        String open = """
            {"protocol":"ai.alphacompute.screen.v1","view":"maps","layer":"maps-browse","revision":2,
             "controls":[{"role":"button","label":"Map credits","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c4"}]}
            """;
        String close = open.replace("maps-browse", "maps-credits");
        assertNotNull(ThinNotesObservation.offer(maps, open));
        assertEquals("Map credits", ThinNotesObservation.offer(maps, close).publicTitle());
        assertNull(ThinNotesObservation.offer(wrongCarrier, close));
        assertNull(ThinNotesObservation.offer(maps, close.replace("Map credits", "Provider attribution")));
        assertNull(ThinNotesObservation.offer(maps, close.replace("maps-credits", "maps-place")));
        String place = open.replace("maps-browse", "maps-place").replace("]}", ",{\"role\":\"button\",\"label\":\"Close place\",\"id\":\"c54c40df-7eb4-4cfe-ad11-6095294b63c5\"}]}");
        assertEquals("Place details", ThinNotesObservation.offer(maps, place).publicTitle());
        assertNull(ThinNotesObservation.offer(wrongCarrier, place));
        assertNull(ThinNotesObservation.offer(maps, place.replace("maps-place", "maps-place-name")));
        assertNull(ThinNotesObservation.offer(maps, place.replace("Close place", "Directions")));
        assertNull(ThinNotesObservation.offer(maps, place.replace(",\"id\":\"c54c40df-7eb4-4cfe-ad11-6095294b63c5\"", "")));
        assertNull(ThinNotesObservation.offer(maps, place.replace("\"Map credits\"", "\"Map credits\",\"value\":\"private place\"")));
        for (String label : List.of("Back", "Share", "Clear search")) {
            String navigation = place.replace("Map credits", label);
            assertNotNull(ThinNotesObservation.offer(maps, navigation));
            assertNull(ThinNotesObservation.offer(wrongCarrier, navigation));
            assertNull(ThinNotesObservation.offer(maps, navigation.replace("Close place", "Directions")));
            assertNull(ThinNotesObservation.offer(maps, navigation.replace(label + "\"", label + "\",\"value\":\"private place\"")));
            assertNull(ThinNotesObservation.offer(maps, navigation.replace("maps-place", "maps-share")));
        }
        String share = open.replace("maps-browse", "maps-share").replace("Map credits", "Close share");
        assertEquals("Share", ThinNotesObservation.offer(maps, share).publicTitle());
        assertNull(ThinNotesObservation.offer(wrongCarrier, share));
        assertNull(ThinNotesObservation.offer(maps, share.replace("maps-share", "maps-place")));
        assertNull(ThinNotesObservation.offer(maps, share.replace("button", "field")));
        assertNull(ThinNotesObservation.offer(maps, share.replace("Close share\"", "Close share\",\"value\":\"private link\"")));
        for (String label : List.of("Share", "Email", "Copy link", "Back")) {
            assertNull(ThinNotesObservation.offer(maps, share.replace("Close share", label)));
        }
    }

    @Test public void admitsOnlyTheExactSignedVoicemailPlaybackButton() {
        var policy = AlphaSuitePolicy.defaults();
        var phone = new ThinNotesObservation.Profile(policy.ruleForView("Phone"), ThinNotesObservation.APP_ACTION);
        var legacy = new ThinNotesObservation.Profile(phone.app(), ThinNotesObservation.ACTION);
        String displayed = """
            {"protocol":"ai.alphacompute.screen.v1","view":"phone","layer":"phone-voicemail-playback","revision":2,
             "controls":[{"role":"button","label":"Play","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2"}]}
            """;
        var playback = ThinNotesObservation.offer(phone, displayed);
        assertNotNull(playback);
        assertEquals("Voicemail playback", playback.publicTitle());
        assertEquals(List.of("Play"), playback.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertNotNull(ThinNotesObservation.offer(phone, displayed.replace("Play", "Pause")));
        assertTrue(ThinNotesObservation.needsActionFocus(phone, playback.layer(), "button", "Play"));
        assertFalse(ThinNotesObservation.needsActionFocus(phone, playback.layer(), "button", "Pause"));
        assertNull(ThinNotesObservation.offer(legacy, displayed));
        assertNull(ThinNotesObservation.offer(phone, displayed.replace("phone-voicemail-playback", "phone-tabs")));
        assertNull(ThinNotesObservation.offer(phone, displayed.replace("Play", "Call back")));
        for (String layer : List.of("phone-tabs", "phone-keypad")) {
            String tab = displayed.replace("phone-voicemail-playback", layer).replace("button", "tab").replace("Play", "Voicemail");
            assertNotNull(ThinNotesObservation.offer(phone, tab));
            assertTrue(ThinNotesObservation.opensVoicemail(phone, layer, "tab", "Voicemail"));
            assertNull(ThinNotesObservation.offer(legacy, tab));
            assertNull(ThinNotesObservation.offer(phone, tab.replace("\"tab\"", "\"button\"")));
            assertNull(ThinNotesObservation.offer(phone, tab.replace(layer, "phone-voicemail-playback")));
            assertNull(ThinNotesObservation.offer(phone, tab.replace("\"id\"", "\"value\"")));
        }
        assertNull(ThinNotesObservation.offer(phone, displayed.replace("\"role\":\"button\"", "\"role\":\"field\"")));
    }

    @Test public void reviewedCreateMatchesTheExactDisplayedFilesOffer() {
        var files = new ThinNotesObservation.Profile(AlphaSuitePolicy.defaults().ruleForView("Files"), ThinNotesObservation.APP_ACTION);
        String offerJson = """
            {"protocol":"ai.alphacompute.screen.v1","view":"files","layer":"files-new-folder","revision":8,
             "controls":[{"role":"button","label":"Create","consequence":"outward"}]}
            """;
        String handle = "c54c40df-7eb4-4cfe-ad11-6095294b63c2";
        String reviewJson = """
            {"layer":"files-new-folder","revision":8,"controls":[{"id":"%s","label":"Create"}]}
            """.formatted(handle);
        var offer = ThinNotesObservation.offer(files, offerJson);
        assertNotNull(offer);
        assertNull(offer.controls().get(0).id());
        assertEquals(Map.of("Create", handle), ThinNotesObservation.reviewOffer(files, offer, reviewJson));
        assertEquals(Map.of(), ThinNotesObservation.reviewOffer(files, offer, reviewJson.replace("revision\":8", "revision\":7")));
        assertEquals(Map.of(), ThinNotesObservation.reviewOffer(files, offer, reviewJson.replace("Create", "Save")));
        var disabled = ThinNotesObservation.offer(files, offerJson.replace("\"outward\"", "\"outward\",\"disabled\":true"));
        assertEquals(Map.of(), ThinNotesObservation.reviewOffer(files, disabled, reviewJson));
        var other = new ThinNotesObservation.Profile(AlphaSuitePolicy.defaults().ruleForView("Notes"), ThinNotesObservation.ACTION);
        assertEquals(Map.of(), ThinNotesObservation.reviewOffer(other, offer, reviewJson));
    }

    @Test public void reviewsExactlyOneCurrentRemindersListWrite() {
        var app = AlphaSuitePolicy.defaults().ruleForView("Reminders");
        var profile = new ThinNotesObservation.Profile(app, ThinNotesObservation.APP_ACTION);
        String offered = """
            {"protocol":"ai.alphacompute.screen.v1","view":"reminders","layer":"reminders-list-draft","revision":8,"controls":[
            {"role":"button","label":"Save list","consequence":"outward"}]}
            """;
        String handle = "c54c40df-7eb4-4cfe-ad11-6095294b63c2";
        String review = """
            {"layer":"reminders-list-draft","revision":8,"controls":[{"id":"%s","label":"Save list"}]}
            """.formatted(handle);
        var offer = ThinNotesObservation.offer(profile, offered);
        assertNotNull(offer);
        assertEquals(Map.of("Save list", handle), ThinNotesObservation.reviewOffer(profile, offer, review));
        var wrongCarrier = new ThinNotesObservation.Profile(app, ThinNotesObservation.ACTION);
        assertEquals(Map.of(), ThinNotesObservation.reviewOffer(wrongCarrier, offer, review));
        assertEquals(Map.of(), ThinNotesObservation.reviewOffer(profile, offer, review.replace("Save list", "Create list")));
        var disabled = ThinNotesObservation.offer(profile, offered.replace("\"outward\"", "\"outward\",\"disabled\":true"));
        assertEquals(Map.of(), ThinNotesObservation.reviewOffer(profile, disabled, review));
        var create = ThinNotesObservation.offer(profile, offered.replace("Save list", "Create list"));
        assertEquals(Map.of("Create list", handle), ThinNotesObservation.reviewOffer(profile, create, review.replace("Save list", "Create list")));
        var twoActions = ThinNotesObservation.offer(profile, offered.replace("]}", ", {\"role\":\"button\",\"label\":\"Create list\",\"consequence\":\"outward\"}]}"));
        assertEquals(Map.of(), ThinNotesObservation.reviewOffer(profile, twoActions, review));
    }

    @Test public void preservesOnlyLineFeedAndTabForEligibleThinValues() {
        var policy = AlphaSuitePolicy.defaults();
        var inbox = new ThinNotesObservation.Profile(policy.ruleForView("Inbox"), ThinNotesObservation.APP_ACTION);
        var notes = new ThinNotesObservation.Profile(policy.ruleForView("Notes"), ThinNotesObservation.ACTION);
        var maps = new ThinNotesObservation.Profile(policy.ruleForView("Maps"), ThinNotesObservation.APP_ACTION);
        String value = "First line\n\tSecond line";
        assertTrue(ThinNotesObservation.acceptsInput(inbox, "inbox-compose", "field", "Message", value));
        assertFalse(ThinNotesObservation.acceptsInput(inbox, "inbox-compose", "button", "Back from draft", value));
        assertTrue(ThinNotesObservation.acceptsInput(notes, "notes-editor", "field", "Note", value));
        assertFalse(ThinNotesObservation.acceptsInput(notes, "notes-editor", "field", "Title", value));
        assertFalse(ThinNotesObservation.acceptsInput(maps, "maps-place-name", "field", "Place name", value));
        for (var app : Map.of("Slack", "slack-composer", "Telegram", "telegram-composer").entrySet()) {
            var messenger = new ThinNotesObservation.Profile(policy.ruleForView(app.getKey()), ThinNotesObservation.APP_ACTION);
            assertTrue(ThinNotesObservation.acceptsInput(messenger, app.getValue(), "field", "Message", value));
        }
        for (char forbidden : new char[] { '\r', 0x00, 0x1B, 0x7F, 0x85, 0x2028, 0x2029 }) {
            assertFalse(ThinNotesObservation.acceptsInput(inbox, "inbox-compose", "field", "Message", "First" + forbidden + "second"));
            assertFalse(ThinNotesObservation.acceptsInput(notes, "notes-editor", "field", "Note", "First" + forbidden + "second"));
        }
        assertFalse(ThinNotesObservation.acceptsInput(inbox, "inbox-compose", "field", "Message", "\n" + "a".repeat(4_000)));
    }

    @Test public void reviewedNoteDraftRequiresTheExactNotesEditorControl() {
        var policy = AlphaSuitePolicy.defaults();
        var notes = new ThinNotesObservation.Profile(policy.ruleForView("Notes"), ThinNotesObservation.ACTION);
        var files = new ThinNotesObservation.Profile(policy.ruleForView("Files"), ThinNotesObservation.APP_ACTION);
        String offerJson = """
            {"protocol":"ai.alphacompute.screen.v1","view":"notes","layer":"notes-editor","revision":8,
             "controls":[{"role":"field","label":"Title","consequence":"outward","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2"},
                         {"role":"field","label":"Note","consequence":"outward","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c3"},
                         {"role":"button","label":"Back to notes","consequence":"destructive","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c4"}]}
            """;
        var offer = ThinNotesObservation.offer(notes, offerJson);
        assertNotNull(offer);
        assertEquals("Title", offer.controls().get(0).label());
        assertEquals("destructive", offer.controls().get(2).consequence());
        assertNull(ThinNotesObservation.offer(files, offerJson.replace("\"view\":\"notes\"", "\"view\":\"files\"")));
        assertNull(ThinNotesObservation.offer(notes, offerJson.replace("notes-editor", "notes-list")));
        assertNull(ThinNotesObservation.offer(notes, offerJson.replace("\"field\",\"label\":\"Title\"", "\"button\",\"label\":\"Title\"")));
        assertNull(ThinNotesObservation.offer(notes, offerJson.replace(
            "\"field\",\"label\":\"Title\",\"consequence\":\"outward\",", "\"button\",\"label\":\"Title\",")));
        assertNull(ThinNotesObservation.offer(notes, offerJson.replace("outward", "destructive")));
        assertNull(ThinNotesObservation.offer(notes, offerJson.replace("\"consequence\":\"outward\",", "")));
        assertNull(ThinNotesObservation.offer(notes, offerJson.replace("\"label\":\"Note\"", "\"label\":\"Note\",\"value\":\"Private note\"")));
        assertNull(ThinNotesObservation.offer(notes, offerJson.replace("\"label\":\"Title\"", "\"label\":\"Title\",\"disabled\":true")));
        assertTrue(ThinNotesObservation.acceptsInput(notes, "notes-editor", "field", "Note", "a".repeat(4_000)));
        assertFalse(ThinNotesObservation.acceptsInput(notes, "notes-editor", "field", "Title", "a".repeat(241)));
        assertFalse(ThinNotesObservation.acceptsInput(notes, "notes-folder-draft", "field", "Folder name", "a".repeat(41)));
    }

    @Test public void admitsTheSignedNotesEditorMoreAndOnlyTheActionsTitle() {
        var notes = new ThinNotesObservation.Profile(AlphaSuitePolicy.defaults().ruleForView("Notes"), ThinNotesObservation.ACTION);
        var wrongCarrier = new ThinNotesObservation.Profile(notes.app(), ThinNotesObservation.APP_ACTION);
        String id = "b54c40df-7eb4-4cfe-ad11-6095294b63c4";
        String more = "{\"role\":\"button\",\"label\":\"More\",\"id\":\"" + id + "\"}";
        String shape = """
            {"protocol":"ai.alphacompute.screen.v1","view":"notes","layer":"%s","revision":8,"controls":[%s]}
            """;
        String editor = shape.formatted("notes-editor", more);
        var opener = ThinNotesObservation.offer(notes, editor);
        assertNotNull(opener);
        assertEquals(List.of(new ThinNotesObservation.Control(id, "button", "More", null, false)), opener.controls());
        assertNull(ThinNotesObservation.offer(wrongCarrier, editor));
        assertNull(ThinNotesObservation.offer(notes, shape.formatted("notes-list", more)));
        assertNull(ThinNotesObservation.offer(notes, editor.replace("button", "field")));
        assertNull(ThinNotesObservation.offer(notes, editor.replace("\"label\":\"More\"", "\"label\":\"More\",\"disabled\":true")));
        String share = more.replace("More", "Share note");
        var preview = ThinNotesObservation.offer(notes, shape.formatted("notes-editor-actions", share));
        assertNotNull(preview);
        assertEquals("Note actions", preview.publicTitle());
        assertEquals(List.of(new ThinNotesObservation.Control(id, "button", "Share note", null, false)), preview.controls());
        assertNull(ThinNotesObservation.offer(wrongCarrier, shape.formatted("notes-editor-actions", share)));
        assertNull(ThinNotesObservation.offer(notes, shape.formatted("notes-editor-actions", share.replace("button", "field"))));
        assertNull(ThinNotesObservation.offer(notes, shape.formatted("notes-editor-actions", share + "," + share)));
        assertNull(ThinNotesObservation.offer(notes, shape.formatted("notes-editor-actions", share.replace("\"label\":\"Share note\"",
            "\"label\":\"Share note\",\"consequence\":\"outward\""))));
        assertNull(ThinNotesObservation.offer(notes, shape.formatted("notes-detail-actions", share)));
        for (String layer : List.of("notes-editor-actions", "notes-detail-actions")) {
            var menu = ThinNotesObservation.offer(notes, shape.formatted(layer, ""));
            assertNotNull(menu);
            assertEquals("Note actions", menu.publicTitle());
            assertEquals(List.of(), menu.controls());
            assertNull(ThinNotesObservation.offer(wrongCarrier, shape.formatted(layer, "")));
            for (String label : List.of("More", "Email", "Copy text", "Save file", "Pin", "Delete", "Move to private folder", "Screen draft title")) {
                assertNull(ThinNotesObservation.offer(notes, shape.formatted(layer, more.replace("More", label))));
            }
        }
    }

    @Test public void admitsOnlyReviewedDoneInSavedNotesEditorLayers() {
        var policy = AlphaSuitePolicy.defaults();
        var notes = new ThinNotesObservation.Profile(policy.ruleForView("Notes"), ThinNotesObservation.ACTION);
        var wrongCarrier = new ThinNotesObservation.Profile(notes.app(), ThinNotesObservation.APP_ACTION);
        String id = "d54c40df-7eb4-4cfe-ad11-6095294b63c7";
        String shape = """
            {"protocol":"ai.alphacompute.screen.v1","view":"notes","layer":"%s","revision":8,
             "controls":[{"role":"button","label":"Done","consequence":"destructive","id":"%s"}]}
            """;
        for (String layer : List.of("notes-editor", "notes-checklist-draft")) {
            String offered = shape.formatted(layer, id);
            var approved = ThinNotesObservation.offer(notes, offered);
            assertNotNull(approved);
            assertEquals(List.of(new ThinNotesObservation.Control(id, "button", "Done", "destructive", false)), approved.controls());
            assertEquals("destructive", ThinNotesObservation.ownerReviewConsequence(notes, layer, "button", "Done"));
            assertTrue(ThinNotesObservation.finishesNotesEditor(notes, layer, "button", "Done"));
            assertFalse(ThinNotesObservation.finishesNotesEditor(notes, layer, "field", "Done"));
            assertFalse(ThinNotesObservation.finishesNotesEditor(notes, layer, "button", "Back to notes"));
            assertFalse(ThinNotesObservation.finishesNotesEditor(wrongCarrier, layer, "button", "Done"));
            assertNull(ThinNotesObservation.offer(wrongCarrier, offered));
            assertNull(ThinNotesObservation.offer(notes, offered.replace("button", "field")));
            assertNull(ThinNotesObservation.offer(notes, offered.replace("\"consequence\":\"destructive\",", "")));
            assertNull(ThinNotesObservation.offer(notes, offered.replace(",\"id\":\"" + id + "\"", "")));
            assertNull(ThinNotesObservation.offer(notes, offered.replace("\"label\":\"Done\"", "\"label\":\"Done\",\"value\":\"Private item\"")));
        }
        assertFalse(ThinNotesObservation.finishesNotesEditor(notes, "notes-selection", "button", "Done"));
        assertNull(ThinNotesObservation.offer(notes, shape.formatted("notes-selection", id)));
    }

    @Test public void admitsOnlyCloseOfTheSignedNotesSharePanel() {
        var policy = AlphaSuitePolicy.defaults();
        var notes = new ThinNotesObservation.Profile(policy.ruleForView("Notes"), ThinNotesObservation.ACTION);
        var wrongCarrier = new ThinNotesObservation.Profile(notes.app(), ThinNotesObservation.APP_ACTION);
        var maps = new ThinNotesObservation.Profile(policy.ruleForView("Maps"), ThinNotesObservation.APP_ACTION);
        String id = "e54c40df-7eb4-4cfe-ad11-6095294b63c7";
        String shape = """
            {"protocol":"ai.alphacompute.screen.v1","view":"notes","layer":"notes-share","revision":8,"controls":[%s]}
            """;
        String entry = """
            {"role":"button","label":"Close share","id":"%s"}
            """.formatted(id).strip();
        String offered = shape.formatted(entry);
        var close = ThinNotesObservation.offer(notes, offered);
        assertNotNull(close);
        assertEquals("Share", close.publicTitle());
        assertEquals(List.of(new ThinNotesObservation.Control(id, "button", "Close share", null, false)), close.controls());
        assertNull(ThinNotesObservation.offer(wrongCarrier, offered));
        assertNull(ThinNotesObservation.offer(maps, offered.replace("\"view\":\"notes\"", "\"view\":\"maps\"")));
        assertNull(ThinNotesObservation.offer(notes, offered.replace("notes-share", "notes-list")));
        assertNull(ThinNotesObservation.offer(notes, offered.replace("button", "field")));
        assertNull(ThinNotesObservation.offer(notes, offered.replace(",\"id\":\"" + id + "\"", "")));
        assertNull(ThinNotesObservation.offer(notes, shape.formatted("")));
        assertNull(ThinNotesObservation.offer(notes, shape.formatted(entry + ",{\"role\":\"button\",\"label\":\"Copy text\"}")));
        for (String label : List.of("Share", "Copy text", "Save file", "Private note title")) {
            assertNull(ThinNotesObservation.offer(notes, offered.replace("Close share", label)));
        }
        for (String extra : List.of("\"disabled\":true", "\"value\":\"Private note words\"", "\"consequence\":\"outward\"")) {
            assertNull(ThinNotesObservation.offer(notes, offered.replace("\"label\":\"Close share\"", "\"label\":\"Close share\"," + extra)));
        }
    }

    @Test public void admitsPauseResumeAndKeepInTheExactSignedNotesRecordingViews() {
        var notes = new ThinNotesObservation.Profile(AlphaSuitePolicy.defaults().ruleForView("Notes"), ThinNotesObservation.ACTION);
        var wrongCarrier = new ThinNotesObservation.Profile(notes.app(), ThinNotesObservation.APP_ACTION);
        String screen = """
            {"protocol":"ai.alphacompute.screen.v1","view":"notes","layer":"notes-recording-active","revision":10,
             "controls":[{"role":"button","label":"Pause","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c6"}]}
            """;
        for (String label : List.of("Pause", "Resume")) {
            var offer = ThinNotesObservation.offer(notes, screen.replace("Pause", label));
            assertNotNull(offer);
            assertEquals("Voice recording", offer.publicTitle());
            assertEquals(List.of(label), offer.controls().stream().map(ThinNotesObservation.Control::label).toList());
        }
        assertNull(ThinNotesObservation.offer(wrongCarrier, screen));
        assertNull(ThinNotesObservation.offer(notes, screen.replace("Pause", "Stop recording")));
        assertNull(ThinNotesObservation.offer(notes, screen.replace("Pause", "Discard recording")));
        assertNull(ThinNotesObservation.offer(notes, screen.replace("\"button\"", "\"field\"")));

        String review = screen.replace("notes-recording-active", "notes-recording-discard-review").replace("Pause", "Keep");
        var question = ThinNotesObservation.offer(notes, review);
        assertNotNull(question);
        assertEquals("Discard this recording?", question.publicTitle());
        assertEquals(List.of("Keep"), question.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertNull(ThinNotesObservation.offer(wrongCarrier, review));
        assertNull(ThinNotesObservation.offer(notes, review.replace("Keep", "Discard")));
        assertNull(ThinNotesObservation.offer(notes, review.replace("Keep", "Pause")));
    }

    @Test public void admitsExactSignedNotesVoicePlaybackControls() {
        var policy = AlphaSuitePolicy.defaults();
        var notes = new ThinNotesObservation.Profile(policy.ruleForView("Notes"), ThinNotesObservation.ACTION);
        var wrongCarrier = new ThinNotesObservation.Profile(notes.app(), ThinNotesObservation.APP_ACTION);
        var photos = new ThinNotesObservation.Profile(policy.ruleForView("Photos"), ThinNotesObservation.APP_ACTION);
        String id = "f54c40df-7eb4-4cfe-ad11-6095294b63c7";
        String shape = """
            {"protocol":"ai.alphacompute.screen.v1","view":"notes","layer":"notes-voice-playback","revision":10,"controls":[%s]}
            """;
        String entry = """
            {"role":"button","label":"Stop recording playback","id":"%s"}
            """.formatted(id).strip();
        String offered = shape.formatted(entry);
        var stop = ThinNotesObservation.offer(notes, offered);
        assertNotNull(stop);
        assertEquals("Voice note", stop.publicTitle());
        assertEquals(List.of(new ThinNotesObservation.Control(id, "button", "Stop recording playback", null, false)), stop.controls());
        assertTrue(ThinNotesObservation.stopsNotesRecording(notes, stop.layer(), "button", "Stop recording playback"));
        assertFalse(ThinNotesObservation.stopsNotesRecording(notes, "notes-voice-note", "button", "Stop recording playback"));
        assertFalse(ThinNotesObservation.stopsNotesRecording(wrongCarrier, stop.layer(), "button", "Stop recording playback"));
        assertNull(ThinNotesObservation.offer(wrongCarrier, offered));
        assertNull(ThinNotesObservation.offer(photos, offered.replace("\"view\":\"notes\"", "\"view\":\"photos\"")));
        assertNull(ThinNotesObservation.offer(notes, offered.replace(stop.layer(), "notes-list")));
        assertNull(ThinNotesObservation.offer(notes, offered.replace("button", "field")));
        assertNull(ThinNotesObservation.offer(notes, offered.replace(",\"id\":\"" + id + "\"", "")));
        assertNull(ThinNotesObservation.offer(notes, shape.formatted("")));
        for (String label : List.of("Play recording", "Back to notes", "Share", "Private title")) {
            assertNull(ThinNotesObservation.offer(notes, offered.replace("Stop recording playback", label)));
        }
        assertNull(ThinNotesObservation.offer(notes, offered.replace("\"label\":\"Stop recording playback\"",
            "\"label\":\"Stop recording playback\",\"disabled\":true")));
        assertNull(ThinNotesObservation.offer(notes, offered.replace("\"label\":\"Stop recording playback\"",
            "\"label\":\"Stop recording playback\",\"value\":\"Private notes\"")));

        String playButton = entry.replace("Stop recording playback", "Play recording");
        String detail = shape.replace("notes-voice-playback", "notes-voice-note");
        String ready = detail.formatted(playButton);
        var play = ThinNotesObservation.offer(notes, ready);
        assertNotNull(play);
        assertEquals("Voice note", play.publicTitle());
        assertEquals(List.of(new ThinNotesObservation.Control(id, "button", "Play recording", null, false)), play.controls());
        String fullDetail = detail.formatted("""
            {"role":"button","label":"Back to notes","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2"},
            {"role":"button","label":"More","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c3"},%s
            """.formatted(playButton));
        var complete = ThinNotesObservation.offer(notes, fullDetail);
        assertNotNull(complete);
        assertEquals(3, complete.controls().size());
        String reviewOpener = playButton.replace("Play recording", "Review transcript").replace("b63c7", "b63c8");
        String generateTranscript = reviewOpener.replace("Review transcript", "Generate transcript");
        String retryTranscript = reviewOpener.replace("Review transcript", "Try again").replace("b63c8", "b63c9");
        assertNotNull(ThinNotesObservation.offer(notes, fullDetail.replace(playButton, playButton + "," + generateTranscript)));
        assertNotNull(ThinNotesObservation.offer(notes, fullDetail.replace(playButton, playButton + "," + retryTranscript)));
        assertNull(ThinNotesObservation.offer(notes, detail.formatted(playButton + "," + generateTranscript + "," + retryTranscript)));
        assertNull(ThinNotesObservation.offer(notes, shape.formatted(entry + "," + generateTranscript)));
        assertNull(ThinNotesObservation.offer(notes, shape.formatted(entry + "," + retryTranscript)));
        assertNull(ThinNotesObservation.offer(notes, detail.formatted(playButton + "," + generateTranscript.replace("button", "field"))));
        assertNull(ThinNotesObservation.offer(wrongCarrier, detail.formatted(playButton + "," + retryTranscript)));
        var staged = ThinNotesObservation.offer(notes, fullDetail.replace(playButton, playButton + "," + reviewOpener));
        assertNotNull(staged);
        assertEquals(List.of("Back to notes", "More", "Play recording", "Review transcript"),
            staged.controls().stream().map(ThinNotesObservation.Control::label).toList());
        var playingReview = ThinNotesObservation.offer(notes, shape.formatted(entry + "," + reviewOpener));
        assertNotNull(playingReview);
        assertEquals(List.of("Stop recording playback", "Review transcript"),
            playingReview.controls().stream().map(ThinNotesObservation.Control::label).toList());
        var finishedReview = ThinNotesObservation.offer(notes, detail.formatted(playButton + "," + reviewOpener));
        assertNotNull(finishedReview);
        assertEquals(List.of("Play recording", "Review transcript"),
            finishedReview.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertNull(ThinNotesObservation.offer(notes, shape.formatted(reviewOpener)));
        assertNull(ThinNotesObservation.offer(notes, shape.formatted(entry + "," + reviewOpener.replace("Review transcript", "Add to note"))));
        assertNull(ThinNotesObservation.offer(notes, shape.formatted(entry + "," + reviewOpener.replace("Review transcript", "Stop recording playback"))));
        assertNull(ThinNotesObservation.offer(notes, detail.formatted(reviewOpener)));
        assertNull(ThinNotesObservation.offer(wrongCarrier, fullDetail.replace(playButton, playButton + "," + reviewOpener)));
        String reviewShape = shape.replace("notes-voice-playback", "notes-voice-transcript-review");
        String closeReview = playButton.replace("Play recording", "Cancel");
        var review = ThinNotesObservation.offer(notes, reviewShape.formatted(closeReview));
        assertNotNull(review);
        assertEquals("Review transcript", review.publicTitle());
        assertEquals(List.of(new ThinNotesObservation.Control(id, "button", "Cancel", null, false)), review.controls());
        assertNull(ThinNotesObservation.offer(notes, reviewShape.formatted(closeReview.replace("Cancel", "Add to note"))));
        assertNull(ThinNotesObservation.offer(notes, reviewShape.formatted(closeReview.replace("button", "field"))));
        assertNull(ThinNotesObservation.offer(notes, reviewShape.formatted(closeReview + "," + reviewOpener)));
        assertNull(ThinNotesObservation.offer(notes, reviewShape.formatted("")));
        assertNull(ThinNotesObservation.offer(wrongCarrier, reviewShape.formatted(closeReview)));
        String transcribingShape = shape.replace("notes-voice-playback", "notes-voice-transcribing");
        String cancelTranscribing = playButton.replace("Play recording", "Cancel transcription");
        String transcribing = transcribingShape.formatted(cancelTranscribing);
        var transcription = ThinNotesObservation.offer(notes, transcribing);
        assertNotNull(transcription);
        assertEquals("Voice transcription", transcription.publicTitle());
        assertEquals(List.of(new ThinNotesObservation.Control(id, "button", "Cancel transcription", null, false)), transcription.controls());
        assertNull(ThinNotesObservation.offer(wrongCarrier, transcribing));
        assertNull(ThinNotesObservation.offer(photos, transcribing.replace("\"view\":\"notes\"", "\"view\":\"photos\"")));
        assertNull(ThinNotesObservation.offer(notes, detail.formatted(cancelTranscribing)));
        assertNull(ThinNotesObservation.offer(notes, reviewShape.formatted(cancelTranscribing)));
        assertNull(ThinNotesObservation.offer(notes, transcribing.replace("Cancel transcription", "Try again")));
        assertNull(ThinNotesObservation.offer(notes, transcribing.replace("button", "field")));
        assertNull(ThinNotesObservation.offer(notes, transcribing.replace(",\"id\":\"" + id + "\"", "")));
        assertNull(ThinNotesObservation.offer(notes, transcribingShape.formatted(cancelTranscribing + "," + reviewOpener)));
        assertNotNull(ThinNotesObservation.offer(notes, fullDetail.replace("," + playButton, "")));
        assertNull(ThinNotesObservation.offer(notes, detail.formatted(playButton
            + ",{\"role\":\"button\",\"label\":\"More\",\"id\":\"c54c40df-7eb4-4cfe-ad11-6095294b63c3\"}")));
        assertTrue(ThinNotesObservation.needsActionFocus(notes, "notes-voice-note", "button", "Play recording"));
        assertFalse(ThinNotesObservation.needsActionFocus(notes, "notes-voice-playback", "button", "Stop recording playback"));
        assertFalse(ThinNotesObservation.needsActionFocus(wrongCarrier, "notes-voice-note", "button", "Play recording"));
        assertNull(ThinNotesObservation.offer(wrongCarrier, ready));
        assertNull(ThinNotesObservation.offer(photos, ready.replace("\"view\":\"notes\"", "\"view\":\"photos\"")));
        assertNull(ThinNotesObservation.offer(notes, ready.replace("notes-voice-note", "notes-linked-note")));
        assertNull(ThinNotesObservation.offer(notes, ready.replace("button", "field")));
        assertNull(ThinNotesObservation.offer(notes, ready.replace(",\"id\":\"" + id + "\"", "")));
        for (String extra : List.of("\"disabled\":true", "\"value\":\"Private recording\"", "\"consequence\":\"outward\"")) {
            assertNull(ThinNotesObservation.offer(notes, ready.replace("\"label\":\"Play recording\"", "\"label\":\"Play recording\"," + extra)));
        }
    }

    @Test public void admitsOnlyTheSignedNotesChecklistControlsWithReviewForChanges() {
        var policy = AlphaSuitePolicy.defaults();
        var notes = new ThinNotesObservation.Profile(policy.ruleForView("Notes"), ThinNotesObservation.ACTION);
        var wrongCarrier = new ThinNotesObservation.Profile(notes.app(), ThinNotesObservation.APP_ACTION);
        var otherApp = new ThinNotesObservation.Profile(policy.ruleForView("Calendar"), ThinNotesObservation.APP_ACTION);
        String id = "c54c40df-7eb4-4cfe-ad11-6095294b63c2";
        String shape = """
            {"protocol":"ai.alphacompute.screen.v1","view":"notes","layer":"notes-checklist-draft","revision":8,"controls":[%s]}
            """;
        String entry = """
            {"role":"field","label":"New item","id":"%s"}
            """.formatted(id).strip();
        String offered = shape.formatted(entry);
        var checklist = ThinNotesObservation.offer(notes, offered);
        assertNotNull(checklist);
        assertEquals("Checklist", checklist.publicTitle());
        assertEquals(List.of(new ThinNotesObservation.Control(id, "field", "New item", null, false)), checklist.controls());
        String more = """
            {"role":"button","label":"More","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c3"}
            """.strip();
        var actions = ThinNotesObservation.offer(notes, shape.formatted(more));
        assertNotNull(actions);
        assertEquals(List.of("More"), actions.controls().stream().map(ThinNotesObservation.Control::label).toList());
        var both = ThinNotesObservation.offer(notes, shape.formatted(more + "," + entry));
        assertNotNull(both);
        assertEquals(List.of("More", "New item"), both.controls().stream().map(ThinNotesObservation.Control::label).toList());
        String done = """
            {"role":"button","label":"Done","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c4","consequence":"destructive"}
            """.strip();
        String add = """
            {"role":"button","label":"Add item","consequence":"outward"}
            """.strip();
        String title = """
            {"role":"field","label":"Title","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c6","consequence":"outward"}
            """.strip();
        String back = """
            {"role":"button","label":"Back to notes","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c7","consequence":"destructive"}
            """.strip();
        String format = """
            {"role":"button","label":"Turn into text","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c8","consequence":"destructive"}
            """.strip();
        var full = ThinNotesObservation.offer(notes, shape.formatted(String.join(",", back, format, more, done, title, entry, add)));
        assertNotNull(full);
        assertEquals(List.of("Back to notes", "Turn into text", "More", "Done", "Title", "New item", "Add item"), full.controls().stream().map(ThinNotesObservation.Control::label).toList());
        String item = """
            {"role":"field","label":"Item","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c9","consequence":"outward"}
            """.strip();
        String secondItem = item.replace("\"Item\"", "\"Item (2)\"").replace("b63c9", "b63d0");
        var withRows = ThinNotesObservation.offer(notes, shape.formatted(String.join(",", back, format, more, done, title, entry, add, item, secondItem)));
        assertNotNull(withRows);
        assertEquals(List.of("Back to notes", "Turn into text", "More", "Done", "Title", "New item", "Add item", "Item", "Item (2)"),
            withRows.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertEquals("outward", ThinNotesObservation.ownerReviewConsequence(notes, full.layer(), "field", "Item (2)"));
        String tick = """
            {"role":"toggle","label":"Check item 2","id":"c54c40df-7eb4-4cfe-ad11-6095294b63d2","consequence":"destructive"}
            """.strip();
        String untick = tick.replace("Check item 2", "Uncheck item 1").replace("b63d2", "b63d3");
        var ticks = ThinNotesObservation.offer(notes, shape.formatted(String.join(",", tick, untick, item, secondItem)));
        assertNotNull(ticks);
        assertEquals(List.of("Check item 2", "Uncheck item 1", "Item", "Item (2)"), ticks.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertEquals("destructive", ThinNotesObservation.ownerReviewConsequence(notes, full.layer(), "toggle", "Check item 2"));
        assertNull(ThinNotesObservation.ownerReviewConsequence(notes, full.layer(), "button", "Check item 2"));
        assertNull(ThinNotesObservation.offer(notes, shape.formatted(tick.replace("\"toggle\"", "\"button\""))));
        assertNull(ThinNotesObservation.offer(notes, shape.formatted(tick + "," + untick.replace("Uncheck item 1", "Check item 2"))));
        assertNull(ThinNotesObservation.offer(notes, shape.formatted(tick.replace("Check item 2", "Check Private item"))));
        assertNull(ThinNotesObservation.offer(wrongCarrier, shape.formatted(tick)));
        assertNull(ThinNotesObservation.offer(notes, shape.formatted(tick.replace(",\"consequence\":\"destructive\"", ""))));
        assertFalse(ThinNotesObservation.acceptsInput(notes, full.layer(), "toggle", "Check item 2", "true"));
        assertTrue(ThinNotesObservation.acceptsInput(notes, full.layer(), "field", "Item (61)", "a".repeat(500)));
        assertFalse(ThinNotesObservation.acceptsInput(notes, full.layer(), "field", "Item (2)", "a".repeat(501)));
        assertFalse(ThinNotesObservation.acceptsInput(notes, full.layer(), "field", "Item (2)", "One\nTwo"));
        assertNull(ThinNotesObservation.offer(wrongCarrier, shape.formatted(item)));
        assertNull(ThinNotesObservation.offer(notes, shape.formatted(item.replace(",\"consequence\":\"outward\"", ""))));
        for (String invalid : List.of("Item (1)", "Item (02)", "Item Oat milk")) {
            assertNull(ThinNotesObservation.offer(notes, shape.formatted(item.replace("\"Item\"", "\"" + invalid + "\""))));
        }
        assertEquals("destructive", ThinNotesObservation.ownerReviewConsequence(notes, full.layer(), "button", "Turn into text"));
        assertNull(ThinNotesObservation.offer(notes, shape.formatted(format.replace(",\"consequence\":\"destructive\"", ""))));
        assertNull(ThinNotesObservation.offer(notes, shape.formatted(format).replace("notes-checklist-draft", "notes-editor")));
        assertNull(ThinNotesObservation.offer(wrongCarrier, shape.formatted(format)));
        assertEquals("destructive", full.controls().getFirst().consequence());
        assertEquals("outward", full.controls().getLast().consequence());
        assertNull(full.controls().getLast().id());
        assertNull(ThinNotesObservation.ownerReviewConsequence(notes, full.layer(), "button", "Add item"));
        assertNull(ThinNotesObservation.offer(notes, shape.formatted(back.replace(",\"consequence\":\"destructive\"", ""))));
        assertNull(ThinNotesObservation.offer(notes, shape.formatted(back.replace("button", "field"))));
        assertNull(ThinNotesObservation.offer(wrongCarrier, shape.formatted(back)));
        assertFalse(ThinNotesObservation.acceptsInput(notes, full.layer(), "button", "Back to notes", "unsent text"));
        assertEquals("outward", ThinNotesObservation.ownerReviewConsequence(notes, full.layer(), "field", "Title"));
        assertNull(ThinNotesObservation.offer(notes, shape.formatted(title.replace(",\"consequence\":\"outward\"", ""))));
        assertNull(ThinNotesObservation.offer(notes, shape.formatted(title.replace("field", "button"))));
        assertNull(ThinNotesObservation.offer(wrongCarrier, shape.formatted(title)));
        assertTrue(ThinNotesObservation.acceptsInput(notes, full.layer(), "field", "Title", "a".repeat(240)));
        assertFalse(ThinNotesObservation.acceptsInput(notes, full.layer(), "field", "Title", "a".repeat(241)));
        assertFalse(ThinNotesObservation.acceptsInput(notes, full.layer(), "field", "Title", "One\nTwo"));
        assertNull(ThinNotesObservation.offer(notes, shape.formatted(add.replace(",\"consequence\":\"outward\"", ""))));
        assertNull(ThinNotesObservation.offer(notes, shape.formatted(add.replace("outward", "destructive"))));
        assertNull(ThinNotesObservation.offer(notes, shape.formatted(add.replace("\"label\":\"Add item\"", "\"label\":\"Add item\",\"id\":\"" + id + "\""))));
        assertNull(ThinNotesObservation.offer(notes, shape.formatted(add.replace("button", "field"))));
        assertNull(ThinNotesObservation.offer(notes, shape.formatted(add).replace("notes-checklist-draft", "notes-editor")));
        assertNull(ThinNotesObservation.offer(wrongCarrier, shape.formatted(add)));
        assertFalse(ThinNotesObservation.acceptsInput(notes, full.layer(), "button", "Add item", "private item"));
        String addReviewId = "c54c40df-7eb4-4cfe-ad11-6095294b63c5";
        String review = """
            {"layer":"notes-checklist-draft","revision":8,"controls":[{"label":"Add item","id":"%s"}]}
            """.formatted(addReviewId);
        assertEquals(Map.of("Add item", addReviewId), ThinNotesObservation.reviewOffer(notes, full, review));
        assertEquals(Map.of(), ThinNotesObservation.reviewOffer(notes, full, review.replace("Add item", "Title")));
        assertEquals(Map.of(), ThinNotesObservation.reviewOffer(wrongCarrier, full, review));
        String detail = "Checklist “" + "週".repeat(240) + "”. Item “" + "🍑".repeat(250) + "”.";
        String preview = """
            {"status":"prepared","reviewNonce":"%s","reviewTitle":"Add checklist item","reviewDetail":"%s"}
            """.formatted(addReviewId, detail);
        assertEquals(new ThinNotesObservation.PreparedReview(addReviewId, "Add checklist item", detail),
            ThinNotesObservation.preparedReview(notes, full, preview));
        assertNull(ThinNotesObservation.preparedReview(wrongCarrier, full, preview));
        assertNull(ThinNotesObservation.preparedReview(notes, both, preview));
        String reverse = """
            {"role":"button","label":"Turn into checklist","consequence":"outward"}
            """.strip();
        String textEditor = shape.formatted(reverse).replace("notes-checklist-draft", "notes-editor");
        var textFormat = ThinNotesObservation.offer(notes, textEditor);
        assertNotNull(textFormat);
        assertNull(textFormat.controls().getFirst().id());
        assertNull(ThinNotesObservation.offer(notes, shape.formatted(reverse)));
        assertNull(ThinNotesObservation.offer(notes, shape.formatted(reverse + "," + reverse).replace("notes-checklist-draft", "notes-editor")));
        assertNull(ThinNotesObservation.offer(wrongCarrier, textEditor));
        assertNull(ThinNotesObservation.offer(notes, textEditor.replace("button", "toggle")));
        assertNull(ThinNotesObservation.offer(notes, textEditor.replace("outward", "destructive")));
        assertNull(ThinNotesObservation.offer(notes, textEditor.replace("\"label\":\"Turn into checklist\"",
            "\"label\":\"Turn into checklist\",\"id\":\"" + addReviewId + "\"")));
        String formatReview = review.replace("notes-checklist-draft", "notes-editor").replace("Add item", "Turn into checklist");
        assertEquals(Map.of("Turn into checklist", addReviewId), ThinNotesObservation.reviewOffer(notes, textFormat, formatReview));
        assertEquals(Map.of(), ThinNotesObservation.reviewOffer(wrongCarrier, textFormat, formatReview));
        assertEquals(Map.of(), ThinNotesObservation.reviewOffer(notes, textFormat, review));
        String formatDetail = "Each nonblank line becomes an unchecked item.\n1. One\n2. " + "週".repeat(500);
        String formatPreview = """
            {"status":"prepared","reviewNonce":"%s","reviewTitle":"Turn note into checklist","reviewDetail":"%s"}
            """.formatted(addReviewId, formatDetail.replace("\n", "\\n"));
        assertEquals(new ThinNotesObservation.PreparedReview(addReviewId, "Turn note into checklist", formatDetail),
            ThinNotesObservation.preparedReview(notes, textFormat, formatPreview));
        assertNull(ThinNotesObservation.preparedReview(notes, full, formatPreview));
        assertNull(ThinNotesObservation.preparedReview(wrongCarrier, textFormat, formatPreview));
        assertNull(ThinNotesObservation.preparedReview(notes, textFormat, formatPreview.replace("Turn note into checklist", "Change note")));
        assertNull(ThinNotesObservation.preparedReview(notes, textFormat, formatPreview.replace("\\n1.", "\\t1.")));
        assertNull(ThinNotesObservation.preparedReview(notes, textFormat, formatPreview.replace("週", "週".repeat(9))));
        assertNull(ThinNotesObservation.offer(wrongCarrier, shape.formatted(more + "," + entry)));
        assertNull(ThinNotesObservation.offer(notes, shape.formatted(more.replace("button", "field") + "," + entry)));
        assertNull(ThinNotesObservation.offer(notes, shape.formatted(more.replace("\"label\":\"More\"", "\"label\":\"More\",\"disabled\":true"))));
        assertNull(ThinNotesObservation.offer(notes, shape.formatted(more.replace("\"label\":\"More\"", "\"label\":\"More\",\"value\":\"Private name\""))));
        assertNull(ThinNotesObservation.offer(wrongCarrier, offered));
        assertNull(ThinNotesObservation.offer(otherApp, offered.replace("\"view\":\"notes\"", "\"view\":\"calendar\"")));
        assertNull(ThinNotesObservation.offer(notes, offered.replace("notes-checklist-draft", "notes-editor")));
        var saving = ThinNotesObservation.offer(notes, shape.formatted(""));
        assertNotNull(saving);
        assertEquals("Checklist", saving.publicTitle());
        assertTrue(saving.controls().isEmpty());
        assertNull(ThinNotesObservation.offer(wrongCarrier, shape.formatted("")));
        assertNull(ThinNotesObservation.offer(otherApp, shape.formatted("").replace("\"view\":\"notes\"", "\"view\":\"calendar\"")));
        assertNull(ThinNotesObservation.offer(notes, shape.formatted(entry + ",{\"role\":\"button\",\"label\":\"Add item\"}")));
        assertNull(ThinNotesObservation.offer(notes, offered.replace("\"role\":\"field\"", "\"role\":\"button\"")));
        assertNull(ThinNotesObservation.offer(notes, offered.replace(",\"id\":\"" + id + "\"", "")));
        for (String extra : List.of("\"disabled\":true", "\"value\":\"Private item\"", "\"consequence\":\"outward\"")) {
            assertNull(ThinNotesObservation.offer(notes, offered.replace("\"label\":\"New item\"", "\"label\":\"New item\"," + extra)));
        }
        for (String label : List.of("Title", "Add item", "Turn into text", "Done", "Private item")) {
            assertNull(ThinNotesObservation.offer(notes, offered.replace("New item", label)));
            assertNull(ThinNotesObservation.offer(notes, shape.formatted(more.replace("More", label))));
        }
        assertTrue(ThinNotesObservation.acceptsInput(notes, checklist.layer(), "field", "New item", "a".repeat(500)));
        assertFalse(ThinNotesObservation.acceptsInput(wrongCarrier, checklist.layer(), "field", "New item", "a"));
        assertFalse(ThinNotesObservation.acceptsInput(notes, checklist.layer(), "field", "New item", "a".repeat(501)));
        assertFalse(ThinNotesObservation.acceptsInput(notes, checklist.layer(), "field", "New item", "One\nTwo"));
        assertFalse(ThinNotesObservation.acceptsInput(notes, checklist.layer(), "field", "New item", "One\tTwo"));
    }

    @Test public void admitsClearFilterAndNotePositionsOnlyInTheSignedNotesList() {
        var policy = AlphaSuitePolicy.defaults();
        var notes = new ThinNotesObservation.Profile(policy.ruleForView("Notes"), ThinNotesObservation.ACTION);
        var wrongCarrier = new ThinNotesObservation.Profile(notes.app(), ThinNotesObservation.APP_ACTION);
        String offered = """
            {"protocol":"ai.alphacompute.screen.v1","view":"notes","layer":"notes-list","revision":8,
             "controls":[{"role":"button","label":"Notes options","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2"},
                         {"role":"button","label":"Clear filter","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c3"}]}
            """;
        var clear = ThinNotesObservation.offer(notes, offered);
        assertNotNull(clear);
        assertEquals(List.of("Notes options", "Clear filter"), clear.controls().stream().map(ThinNotesObservation.Control::label).toList());
        String position = "Open note in position 2";
        String row = offered.replace("Clear filter", position);
        var rows = ThinNotesObservation.offer(notes, row);
        assertNotNull(rows);
        assertEquals(List.of("Notes options", position), rows.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertTrue(ThinNotesObservation.opensNotePosition(notes, rows.layer(), "button", position));
        for (String invalid : List.of("Open note in position", "Open note in position 0", "Open note in position 02",
                "Open note in position 2 private", "open note in position 2", " Open note in position 2")) {
            assertNull(ThinNotesObservation.offer(notes, row.replace(position, invalid)));
        }
        assertNull(ThinNotesObservation.offer(wrongCarrier, row));
        assertNull(ThinNotesObservation.offer(notes, row.replace("notes-list", "notes-editor")));
        assertNull(ThinNotesObservation.offer(notes, row.replace("\"button\",\"label\":\"Open note", "\"field\",\"label\":\"Open note")));
        assertNull(ThinNotesObservation.offer(notes, row.replace(",\"id\":\"c54c40df-7eb4-4cfe-ad11-6095294b63c3\"", "")));
        assertNull(ThinNotesObservation.offer(notes, row.replace(position, position + "\",\"value\":\"Private")));
        var other = new ThinNotesObservation.Profile(policy.ruleForView("Inbox"), ThinNotesObservation.APP_ACTION);
        assertNull(ThinNotesObservation.offer(other, row.replace("notes", "inbox")));
        assertNull(ThinNotesObservation.offer(wrongCarrier, offered));
        assertNull(ThinNotesObservation.offer(notes, offered.replace("notes-list", "notes-preview")));
        assertNull(ThinNotesObservation.offer(notes, offered.replace("\"role\":\"button\",\"label\":\"Clear filter\"", "\"role\":\"field\",\"label\":\"Clear filter\"")));
        for (String extra : List.of("\"disabled\":true", "\"consequence\":\"outward\"", "\"value\":\"Private folder\"")) {
            assertNull(ThinNotesObservation.offer(notes, offered.replace("\"label\":\"Clear filter\"", "\"label\":\"Clear filter\"," + extra)));
        }
        assertNull(ThinNotesObservation.offer(notes, offered.replace(",\"id\":\"c54c40df-7eb4-4cfe-ad11-6095294b63c3\"", "")));
    }

    @Test public void admitsOnlyTheNotesFolderRenameDraftAndItsPublicControls() {
        var notes = new ThinNotesObservation.Profile(AlphaSuitePolicy.defaults().ruleForView("Notes"), ThinNotesObservation.ACTION);
        var wrongCarrier = new ThinNotesObservation.Profile(notes.app(), ThinNotesObservation.APP_ACTION);
        String menu = """
            {"protocol":"ai.alphacompute.screen.v1","view":"notes","layer":"notes-options","revision":8,
             "controls":[{"role":"button","label":"New folder","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2"},
                         {"role":"button","label":"Rename folder","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c3"},
                         {"role":"button","label":"Recently deleted","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c4"}]}
            """;
        var options = ThinNotesObservation.offer(notes, menu);
        assertNotNull(options);
        assertEquals("Notes options", options.publicTitle());
        assertEquals(List.of("New folder", "Rename folder", "Recently deleted"), options.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertNull(ThinNotesObservation.offer(wrongCarrier, menu));
        assertNull(ThinNotesObservation.offer(notes, menu.replace("Rename folder", "Delete folder")));
        assertNull(ThinNotesObservation.offer(notes, menu.replace("Recently deleted", "Erase all")));
        assertNull(ThinNotesObservation.offer(notes, menu.replace("\"label\":\"Recently deleted\"", "\"label\":\"Recently deleted\",\"disabled\":true")));
        String choosingMenu = menu.replace("}]", """
            },{"role":"button","label":"Select","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c5"}]
            """);
        var choosing = ThinNotesObservation.offer(notes, choosingMenu);
        assertNotNull(choosing);
        assertEquals(List.of("New folder", "Rename folder", "Recently deleted", "Select"),
            choosing.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertNull(ThinNotesObservation.offer(notes, choosingMenu.replace("\"label\":\"Select\"", "\"label\":\"Select a private note\"")));

        String allOptions = choosingMenu.replace("}]", """
            },{"role":"button","label":"Previous notes","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c6"}]
            """);
        var previous = ThinNotesObservation.offer(notes, allOptions);
        assertNotNull(previous);
        assertEquals(List.of("New folder", "Rename folder", "Recently deleted", "Select", "Previous notes"),
            previous.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertNull(ThinNotesObservation.offer(wrongCarrier, allOptions));
        assertNull(ThinNotesObservation.offer(notes, allOptions.replace("notes-options", "notes-list")));
        assertNull(ThinNotesObservation.offer(notes, allOptions.replace("Previous notes", "Private earlier memo")));

        String emptySelection = """
            {"protocol":"ai.alphacompute.screen.v1","view":"notes","layer":"notes-selection-empty","revision":9,
             "controls":[{"role":"button","label":"Done","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c4"}]}
            """;
        for (String selection : List.of(emptySelection, emptySelection.replace("notes-selection-empty", "notes-selection"))) {
            var selecting = ThinNotesObservation.offer(notes, selection);
            assertNotNull(selecting);
            assertEquals("Select notes", selecting.publicTitle());
            assertEquals(List.of("Done"), selecting.controls().stream().map(ThinNotesObservation.Control::label).toList());
            assertNull(ThinNotesObservation.offer(wrongCarrier, selection));
            for (String label : List.of("Delete selected notes", "Select a private note", "1 selected")) {
                assertNull(ThinNotesObservation.offer(notes, selection.replace("Done", label)));
            }
            assertNull(ThinNotesObservation.offer(notes, selection.replace("button", "field")));
            assertNull(ThinNotesObservation.offer(notes, selection.replace("\"label\":\"Done\"", "\"label\":\"Done\",\"disabled\":true")));
            assertNull(ThinNotesObservation.offer(notes, selection.replace("\"label\":\"Done\"", "\"label\":\"Done\",\"value\":\"Private note\"")));
        }

        String selectionReview = emptySelection.replace("notes-selection-empty", "notes-selection-review").replace("Done", "Cancel");
        var cancelling = ThinNotesObservation.offer(notes, selectionReview);
        assertNotNull(cancelling);
        assertEquals("Review selection", cancelling.publicTitle());
        assertEquals(List.of("Cancel"), cancelling.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertNull(ThinNotesObservation.offer(wrongCarrier, selectionReview));
        assertNull(ThinNotesObservation.offer(notes, selectionReview.replace("Cancel", "Delete")));
        assertNull(ThinNotesObservation.offer(notes, selectionReview.replace("button", "field")));
        assertNull(ThinNotesObservation.offer(notes, selectionReview.replace("\"label\":\"Cancel\"", "\"label\":\"Cancel\",\"value\":\"Private note\"")));

        String draft = """
            {"protocol":"ai.alphacompute.screen.v1","view":"notes","layer":"notes-folder-rename","revision":9,
             "controls":[{"role":"field","label":"Folder name","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2"},
                         {"role":"button","label":"Cancel","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c3"}]}
            """;
        var rename = ThinNotesObservation.offer(notes, draft);
        assertNotNull(rename);
        assertEquals("Rename folder", rename.publicTitle());
        assertEquals(List.of("Folder name", "Cancel"), rename.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertNull(ThinNotesObservation.offer(wrongCarrier, draft));
        assertNull(ThinNotesObservation.offer(notes, draft.replace("Cancel", "Save")));
        assertNull(ThinNotesObservation.offer(notes, draft.replace("\"label\":\"Folder name\"", "\"label\":\"Folder name\",\"value\":\"Private folder\"")));
        assertTrue(ThinNotesObservation.acceptsInput(notes, "notes-folder-rename", "field", "Folder name", "a".repeat(40)));
        assertFalse(ThinNotesObservation.acceptsInput(notes, "notes-folder-rename", "field", "Folder name", "a".repeat(41)));
        assertFalse(ThinNotesObservation.acceptsInput(notes, "notes-folder-rename", "field", "Folder name", "Line\nBreak"));
    }

    @Test public void admitsBackWithOptionalMoreForTheCurrentNotesLinkAndVoiceDetails() {
        var notes = new ThinNotesObservation.Profile(AlphaSuitePolicy.defaults().ruleForView("Notes"), ThinNotesObservation.ACTION);
        var wrongCarrier = new ThinNotesObservation.Profile(notes.app(), ThinNotesObservation.APP_ACTION);
        String id = "c54c40df-7eb4-4cfe-ad11-6095294b63c4";
        String back = "{\"role\":\"button\",\"label\":\"Back to notes\",\"id\":\"" + id + "\"}";
        String moreId = "c54c40df-7eb4-4cfe-ad11-6095294b63c5";
        String more = back.replace("Back to notes", "More").replace(id, moreId);
        String base = """
            {"protocol":"ai.alphacompute.screen.v1","view":"notes","layer":"%s","revision":7,"controls":[%s]}
            """;
        for (String layer : List.of("notes-linked-note", "notes-voice-note")) {
            String value = base.formatted(layer, back);
            var accepted = ThinNotesObservation.offer(notes, value);
            assertNotNull(accepted);
            assertEquals("notes-voice-note".equals(layer) ? "Voice note" : null, accepted.publicTitle());
            assertEquals(List.of(new ThinNotesObservation.Control(id, "button", "Back to notes", null, false)), accepted.controls());
            var withMore = ThinNotesObservation.offer(notes, base.formatted(layer, back + "," + more));
            assertNotNull(withMore);
            assertEquals(List.of("Back to notes", "More"), withMore.controls().stream().map(ThinNotesObservation.Control::label).toList());
            assertNull(ThinNotesObservation.offer(wrongCarrier, value));
            assertNull(ThinNotesObservation.offer(notes, base.formatted(layer, more)));
            assertNull(ThinNotesObservation.offer(notes, base.formatted(layer, "")));
            assertNull(ThinNotesObservation.offer(notes, base.formatted(layer, back + "," + back.replace(id, moreId))));
            assertNull(ThinNotesObservation.offer(notes, base.formatted(layer, back + "," + more.replace("More", "Share note"))));
            assertNull(ThinNotesObservation.offer(notes, value.replace("button", "field")));
            assertNull(ThinNotesObservation.offer(notes, value.replace("\"label\":\"Back to notes\"", "\"label\":\"Back to notes\",\"disabled\":true")));
            for (String label : List.of("Open private source", "Private note title")) {
                assertNull(ThinNotesObservation.offer(notes, value.replace("Back to notes", label)));
            }
            if ("notes-linked-note".equals(layer)) {
                assertNull(ThinNotesObservation.offer(notes, value.replace("Back to notes", "Play recording")));
            }
        }
    }

    @Test public void admitsOnlyCancelForSignedLinkedSourceReview() {
        var notes = new ThinNotesObservation.Profile(AlphaSuitePolicy.defaults().ruleForView("Notes"), ThinNotesObservation.ACTION);
        var wrongCarrier = new ThinNotesObservation.Profile(notes.app(), ThinNotesObservation.APP_ACTION);
        String review = """
            {"protocol":"ai.alphacompute.screen.v1","view":"notes","layer":"notes-link-remove-review","revision":9,
             "controls":[{"role":"button","label":"Cancel","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c5"}]}
            """;
        var offer = ThinNotesObservation.offer(notes, review);
        assertNotNull(offer);
        assertEquals("Remove web source?", offer.publicTitle());
        assertEquals(List.of("Cancel"), offer.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertNull(ThinNotesObservation.offer(wrongCarrier, review));
        assertNull(ThinNotesObservation.offer(notes, review.replace("Cancel", "Remove")));
        assertNull(ThinNotesObservation.offer(notes, review.replace("Cancel", "Back to notes")));
        assertNull(ThinNotesObservation.offer(notes, review.replace("\"button\"", "\"field\"")));
    }

    @Test public void admitsBackRetryAndCancelWithFixedTitlesForPreviousNotesAndTrash() {
        var notes = new ThinNotesObservation.Profile(AlphaSuitePolicy.defaults().ruleForView("Notes"), ThinNotesObservation.ACTION);
        var wrongCarrier = new ThinNotesObservation.Profile(notes.app(), ThinNotesObservation.APP_ACTION);
        String panel = """
            {"protocol":"ai.alphacompute.screen.v1","view":"notes","layer":"notes-previous-list","revision":8,
             "controls":[{"role":"button","label":"Return to Notes","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2"}]}
            """;
        var list = ThinNotesObservation.offer(notes, panel);
        assertNotNull(list);
        assertEquals("Previous notes", list.publicTitle());
        assertEquals("Return to Notes", list.controls().getFirst().label());
        assertNull(ThinNotesObservation.offer(wrongCarrier, panel));

        String retry = """
            ,{"role":"button","label":"Try again","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c3"}]
            """;
        String failed = panel.replace("notes-previous-list", "notes-previous-failed").replace("]", retry.trim());
        var failure = ThinNotesObservation.offer(notes, failed);
        assertNotNull(failure);
        assertEquals("Couldn't load previous notes", failure.publicTitle());
        assertEquals(List.of("Return to Notes", "Try again"), failure.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertNull(ThinNotesObservation.offer(wrongCarrier, failed));
        assertNull(ThinNotesObservation.offer(notes, failed.replace("Try again", "Private recovered note")));
        assertNull(ThinNotesObservation.offer(notes, failed.replace("Try again", "Return to Notes")));
        assertNull(ThinNotesObservation.offer(notes, failed.replace("Try again", "Generate transcript")));
        assertNull(ThinNotesObservation.offer(notes, failed.replace("notes-previous-failed", "notes-previous-list")));

        String detail = panel.replace("notes-previous-list", "notes-previous-note").replace("Return to Notes", "Back to previous notes");
        var note = ThinNotesObservation.offer(notes, detail);
        assertNotNull(note);
        assertEquals("Previous note", note.publicTitle());
        assertEquals("Back to previous notes", note.controls().getFirst().label());
        assertNull(ThinNotesObservation.offer(wrongCarrier, detail));
        assertNull(ThinNotesObservation.offer(notes, detail.replace("Back to previous notes", "Private earlier memo")));
        assertNull(ThinNotesObservation.offer(notes, detail.replace("Back to previous notes", "Delete")));
        assertNull(ThinNotesObservation.offer(notes, detail.replace("\"role\":\"button\"", "\"role\":\"field\"")));
        assertNull(ThinNotesObservation.offer(notes, detail.replace("\"revision\":8", "\"revision\":8,\"text\":\"Private earlier words\"")));

        String trash = panel.replace("notes-previous-list", "notes-trash").replace("Return to Notes", "Back to notes");
        var bin = ThinNotesObservation.offer(notes, trash);
        assertNotNull(bin);
        assertEquals("Recently deleted", bin.publicTitle());
        assertEquals("Back to notes", bin.controls().getFirst().label());
        assertNull(ThinNotesObservation.offer(wrongCarrier, trash));
        for (String label : List.of("Private deleted memo", "Recover", "Delete now", "Empty Recently deleted")) {
            assertNull(ThinNotesObservation.offer(notes, trash.replace("Back to notes", label)));
        }
        String emptyReview = panel.replace("notes-previous-list", "notes-trash-empty-review").replace("Return to Notes", "Cancel");
        var confirmation = ThinNotesObservation.offer(notes, emptyReview);
        assertNotNull(confirmation);
        assertEquals("Delete all?", confirmation.publicTitle());
        assertEquals(List.of("Cancel"), confirmation.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertNull(ThinNotesObservation.offer(wrongCarrier, emptyReview));
        assertNull(ThinNotesObservation.offer(notes, emptyReview.replace("Cancel", "Delete all")));
        assertNull(ThinNotesObservation.offer(notes, emptyReview.replace("Cancel", "Private deleted memo")));
        assertNull(ThinNotesObservation.offer(notes, emptyReview.replace("\"button\"", "\"field\"")));
    }

    @Test public void describesSignedContactsLayersWithPublicTitles() {
        var policy = AlphaSuitePolicy.defaults();
        var contacts = new ThinNotesObservation.Profile(policy.ruleForView("Contacts"), ThinNotesObservation.APP_ACTION);
        var legacy = new ThinNotesObservation.Profile(contacts.app(), ThinNotesObservation.ACTION);
        var files = new ThinNotesObservation.Profile(policy.ruleForView("Files"), ThinNotesObservation.APP_ACTION);
        String handle = "c54c40df-7eb4-4cfe-ad11-6095294b63c2";
        String description = """
            {"protocol":"ai.alphacompute.screen.v1","view":"contacts","layer":"%s","revision":5,"controls":[]}
            """;
        assertEquals(new ThinNotesObservation.Offer(5, "contacts-list", List.of(), "Contacts"),
            ThinNotesObservation.offer(contacts, description.formatted("contacts-list")));
        String access = description.formatted("contacts-access");
        assertEquals(new ThinNotesObservation.Offer(5, "contacts-access", List.of(), "Contacts access"),
            ThinNotesObservation.offer(contacts, access));
        assertNull(ThinNotesObservation.offer(contacts, description.formatted("contacts-detail")));
        assertNull(ThinNotesObservation.offer(legacy, access));
        assertNull(ThinNotesObservation.offer(files, access.replace("\"view\":\"contacts\"", "\"view\":\"files\"")));
        for (String label : List.of("Allow", "Open Settings", "Retry")) {
            assertNull(ThinNotesObservation.offer(contacts, access.replace("[]",
                "[{\"role\":\"button\",\"label\":\"%s\",\"id\":\"%s\"}]".formatted(label, handle))));
        }
        for (String layer : List.of("contacts-new", "contacts-edit")) {
            String cancel = """
                [{"role":"button","label":"Cancel","id":"%s","consequence":"destructive"}]
                """.formatted(handle);
            String offered = description.formatted(layer).replace("[]", cancel);
            var draft = ThinNotesObservation.offer(contacts, offered);
            assertNotNull(draft);
            assertEquals(List.of(new ThinNotesObservation.Control(handle, "button", "Cancel", "destructive", false)), draft.controls());
            assertNull(ThinNotesObservation.offer(contacts, offered.replace(",\"consequence\":\"destructive\"", "")));
            assertNull(ThinNotesObservation.offer(contacts, offered.replace("destructive", "outward")));
            assertNull(ThinNotesObservation.offer(contacts, offered.replace("button", "field")));
            assertNull(ThinNotesObservation.offer(contacts, offered.replace(layer, "contacts-detail")));
            assertNull(ThinNotesObservation.ownerReviewConsequence(legacy, layer, "button", "Cancel"));
            assertNull(ThinNotesObservation.ownerReviewConsequence(files, layer, "button", "Cancel"));
        }
        record ContactScreen(String layer, String title, String role, String control) {}
        var screens = List.of(
            new ContactScreen("contacts-list", "Contacts", "button", "Clear filter"),
            new ContactScreen("contacts-list", "Contacts", "button", "Retry"),
            new ContactScreen("contacts-list", "Contacts", "button", "More contacts"),
            new ContactScreen("contacts-detail", "Contact details", "button", "Back to contacts"),
            new ContactScreen("contacts-new", "New contact", "button", "Add phone"),
            new ContactScreen("contacts-edit", "Edit contact", "field", "Notes"));
        for (var screen : screens) {
            String encoded = """
                {"protocol":"ai.alphacompute.screen.v1","view":"contacts","layer":"%s","revision":5,
                 "controls":[{"role":"%s","label":"%s","id":"%s"}]}
                """.formatted(screen.layer(), screen.role(), screen.control(), handle);
            var accepted = ThinNotesObservation.offer(contacts, encoded);
            assertNotNull(accepted);
            assertEquals(screen.title(), accepted.publicTitle());
            assertEquals(List.of(new ThinNotesObservation.Control(handle, screen.role(), screen.control(), null, false)), accepted.controls());
            assertNull(ThinNotesObservation.offer(legacy, encoded));
            assertNull(ThinNotesObservation.offer(files, encoded.replace("\"view\":\"contacts\"", "\"view\":\"files\"")));
            assertNull(ThinNotesObservation.offer(contacts, encoded.replace("\"revision\":5", "\"revision\":5,\"title\":\"Private contact\"")));
            assertNull(ThinNotesObservation.offer(contacts, encoded.replace("\"id\":", "\"value\":\"Private value\",\"id\":")));
            if ("Retry".equals(screen.control()) || "More contacts".equals(screen.control())) {
                assertTrue(ThinNotesObservation.readsContactsList(contacts, accepted.layer(), screen.role(), screen.control()));
                assertNull(ThinNotesObservation.offer(contacts, encoded.replace("contacts-list", "contacts-detail")));
                assertNull(ThinNotesObservation.offer(contacts, encoded.replace("\"button\"", "\"field\"")));
                assertNull(ThinNotesObservation.offer(contacts, encoded.replace(",\"id\":\"" + handle + "\"", "")));
            }
        }

        String row = "{\"role\":\"button\",\"label\":\"Open contact in position 1\",\"id\":\"%s\"}".formatted(handle);
        String secondHandle = "dc477777-58ab-4100-964a-8c8678f5dacd";
        String second = row.replace(handle, secondHandle).replace("position 1", "position 999999999");
        String list = description.formatted("contacts-list");
        String positioned = list.replace("[]", "[" + row + "," + second + "]");
        var positionOffer = ThinNotesObservation.offer(contacts, positioned);
        assertNotNull(positionOffer);
        assertEquals(List.of(
            new ThinNotesObservation.Control(handle, "button", "Open contact in position 1", null, false),
            new ThinNotesObservation.Control(secondHandle, "button", "Open contact in position 999999999", null, false)), positionOffer.controls());
        assertTrue(ThinNotesObservation.readsContactsList(contacts, "contacts-list", "button", "Open contact in position 1"));
        assertFalse(ThinNotesObservation.readsContactsList(legacy, "contacts-list", "button", "Open contact in position 1"));
        assertNull(ThinNotesObservation.offer(legacy, positioned));
        assertNull(ThinNotesObservation.offer(files, positioned.replace("\"contacts\"", "\"files\"").replace("contacts-list", "files-library")));
        for (String layer : List.of("contacts-access", "contacts-detail", "contacts-edit")) {
            assertNull(ThinNotesObservation.offer(contacts, positioned.replace("contacts-list", layer)));
        }
        for (String invalid : List.of("0", "01", "+1", "1000000000", "1 Private contact")) {
            assertNull(ThinNotesObservation.offer(contacts, positioned.replace("position 1", "position " + invalid)));
        }
        assertNull(ThinNotesObservation.offer(contacts, positioned.replace("Open contact", "open contact")));
        assertNull(ThinNotesObservation.offer(contacts, positioned.replace("Open contact", " Open contact")));
        assertNull(ThinNotesObservation.offer(contacts, positioned.replace("\"button\"", "\"option\"")));
        assertNull(ThinNotesObservation.offer(contacts, positioned.replace(",\"id\":\"" + handle + "\"", "")));
        assertNull(ThinNotesObservation.offer(contacts, positioned.replace(handle, "private contact ID")));
        assertNull(ThinNotesObservation.offer(contacts, positioned.replace("position 999999999", "position 1")));
        assertNull(ThinNotesObservation.offer(contacts, positioned.replace(secondHandle, handle)));
        for (String extra : List.of("\"value\":\"Private contact\"", "\"disabled\":true", "\"disabled\":false",
            "\"consequence\":\"outward\"", "\"contactId\":\"private\"")) {
            assertNull(ThinNotesObservation.offer(contacts, positioned.replace("\"id\":", extra + ",\"id\":")));
        }
    }

    @Test public void reviewedSaveMatchesOnlyTheNewContactsForm() {
        var contacts = new ThinNotesObservation.Profile(AlphaSuitePolicy.defaults().ruleForView("Contacts"), ThinNotesObservation.APP_ACTION);
        String offerJson = """
            {"protocol":"ai.alphacompute.screen.v1","view":"contacts","layer":"contacts-new","revision":5,
             "controls":[{"role":"button","label":"Save","consequence":"outward"}]}
            """;
        String handle = "c54c40df-7eb4-4cfe-ad11-6095294b63c2";
        String reviewJson = """
            {"layer":"contacts-new","revision":5,"controls":[{"id":"%s","label":"Save"}]}
            """.formatted(handle);
        assertEquals(Map.of("Save", handle), ThinNotesObservation.reviewOffer(contacts, ThinNotesObservation.offer(contacts, offerJson), reviewJson));
        var edit = ThinNotesObservation.offer(contacts, offerJson.replace("contacts-new", "contacts-edit"));
        assertEquals(Map.of(), ThinNotesObservation.reviewOffer(contacts, edit, reviewJson.replace("contacts-new", "contacts-edit")));
    }

    @Test public void admitsSearchAlongsidePublicSlackSections() {
        var slack = new ThinNotesObservation.Profile(AlphaSuitePolicy.defaults().ruleForView("Slack"), ThinNotesObservation.APP_ACTION);
        String offer = """
            {"protocol":"ai.alphacompute.screen.v1","view":"slack","layer":"slack-sections","revision":8,"controls":[
              {"role":"field","label":"Search Slack","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2"},
              {"role":"button","label":"Clear search","id":"644ec0a6-e56e-4ed4-aaf0-53b384d24285"},
              {"role":"tab","label":"All"},
              {"role":"tab","label":"Channels","id":"bdeca617-7afb-4242-905f-ca38754fbceb"},
              {"role":"tab","label":"DMs","id":"fdd69bcd-0dc4-4a9e-af16-67f7afa7bc49"}]}
            """;
        var allowed = ThinNotesObservation.offer(slack, offer);
        assertNotNull(allowed);
        assertEquals(List.of("Search Slack", "Clear search", "All", "Channels", "DMs"),
            allowed.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertTrue(ThinNotesObservation.readsSlackSearch(slack, allowed.layer(), "field", "Search Slack"));
        assertTrue(ThinNotesObservation.readsSlackSearch(slack, allowed.layer(), "button", "Clear search"));
        String options = offer.replace("Clear search", "Slack options");
        assertNotNull(ThinNotesObservation.offer(slack, options));
        String sections = options.replace("{\"role\":\"tab\",\"label\":\"All\"}", """
            {"role":"tab","label":"All"},
            {"role":"tab","label":"Unread","id":"e5ff1a23-dad5-488f-ade3-ea1ced8ff959"},
            {"role":"tab","label":"Mentions","id":"c3a6bf61-0a00-4ac5-a81a-c190bc21788f"}
            """);
        var filters = ThinNotesObservation.offer(slack, sections);
        assertNotNull(filters);
        assertEquals(List.of("Search Slack", "Slack options", "All", "Unread", "Mentions", "Channels", "DMs"),
            filters.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertNull(ThinNotesObservation.offer(slack, sections.replace("Unread", "Unread 1")));
        assertNull(ThinNotesObservation.offer(slack, sections.replace("\"Mentions\"", "\"Mentions\",\"value\":\"1\"")));
        assertNull(ThinNotesObservation.offer(slack, sections.replace("\"tab\",\"label\":\"Unread\"", "\"button\",\"label\":\"Unread\"")));
        assertNull(ThinNotesObservation.offer(slack, sections.replace("Slack options", "Clear search")));
        assertNull(ThinNotesObservation.offer(new ThinNotesObservation.Profile(slack.app(), ThinNotesObservation.ACTION), sections));
        assertNull(ThinNotesObservation.offer(slack, options.replace("button", "field")));
        assertNull(ThinNotesObservation.offer(slack, options.replace("Slack options", "Conversation options")));
        assertNull(ThinNotesObservation.offer(slack, options.replace(",\"id\":\"644ec0a6-e56e-4ed4-aaf0-53b384d24285\"", "")));
        String opener = "{\"role\":\"button\",\"label\":\"New message\",\"id\":\"644ec0a6-e56e-4ed4-aaf0-53b384d24286\"}";
        String workspace = sections.replace("[", "[" + opener + ",");
        var withOpener = ThinNotesObservation.offer(slack, workspace);
        assertNotNull(withOpener);
        assertEquals("New message", withOpener.controls().get(0).label());
        assertNull(ThinNotesObservation.offer(slack, offer.replace("[", "[" + opener + ",")));
        assertNull(ThinNotesObservation.offer(slack, workspace.replace(opener, opener.replace("button", "field"))));
        assertNull(ThinNotesObservation.offer(slack, workspace.replace("\"New message\"", "\"New message\",\"disabled\":true")));

        String close = "{\"role\":\"button\",\"label\":\"Close new message\",\"id\":\"644ec0a6-e56e-4ed4-aaf0-53b384d24287\"}";
        String person = "{\"role\":\"field\",\"label\":\"Find a person\",\"id\":\"644ec0a6-e56e-4ed4-aaf0-53b384d24288\"}";
        String sheet = """
            {"protocol":"ai.alphacompute.screen.v1","view":"slack","layer":"slack-new-dm","revision":9,"controls":[%s,%s]}
            """.formatted(close, person);
        var finder = ThinNotesObservation.offer(slack, sheet);
        assertNotNull(finder);
        assertEquals("New message", finder.publicTitle());
        assertEquals(List.of("Close new message", "Find a person"), finder.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertTrue(ThinNotesObservation.acceptsInput(slack, finder.layer(), "field", "Find a person", "Ana Lima"));
        assertFalse(ThinNotesObservation.acceptsInput(slack, finder.layer(), "field", "Find a person", "Ana\nLima"));
        assertFalse(ThinNotesObservation.acceptsInput(slack, finder.layer(), "field", "Find a person", "a".repeat(4_001)));
        assertFalse(ThinNotesObservation.acceptsInput(slack, allowed.layer(), "field", "Find a person", "Ana"));
        assertNull(ThinNotesObservation.offer(new ThinNotesObservation.Profile(slack.app(), ThinNotesObservation.ACTION), sheet));
        String other = sheet.replace("slack-new-dm", "slack-other");
        assertNull(ThinNotesObservation.offer(slack, other));
        assertNull(ThinNotesObservation.offer(slack, other.replace(close + "," + person, opener)));
        assertNull(ThinNotesObservation.offer(slack, sheet.replace(close + ",", "")));
        assertNull(ThinNotesObservation.offer(slack, sheet.replace(person, person + "," + opener)));
        assertNull(ThinNotesObservation.offer(slack, sheet.replace("Close new message", "Ana Lima")));
        assertNull(ThinNotesObservation.offer(slack, sheet.replace("Find a person", "Message")));
        assertNull(ThinNotesObservation.offer(slack, sheet.replace("field", "button")));
        assertNull(ThinNotesObservation.offer(slack, sheet.replace("\"Find a person\"", "\"Find a person\",\"value\":\"Ana\"")));
        assertNull(ThinNotesObservation.offer(slack, sheet.replace("d24288", "d24287")));
        Map.of("slack-options", "Slack options", "slack-conversation-options", "Conversation options").forEach((layer, title) -> {
            String menu = """
                {"protocol":"ai.alphacompute.screen.v1","view":"slack","layer":"%s","revision":8,"controls":[]}
                """.formatted(layer);
            assertEquals(new ThinNotesObservation.Offer(8, layer, List.of(), title), ThinNotesObservation.offer(slack, menu));
            assertNull(ThinNotesObservation.offer(slack, menu.replace("[]", "[{\"role\":\"button\",\"label\":\"Sign out\"}]")));
            assertNull(ThinNotesObservation.offer(new ThinNotesObservation.Profile(slack.app(), ThinNotesObservation.ACTION), menu));
        });
        assertFalse(ThinNotesObservation.needsActionFocus(slack, allowed.layer(), "button", "Clear search"));
        assertNull(ThinNotesObservation.offer(slack, offer.replace("slack-sections", "slack-thread")));
        assertNull(ThinNotesObservation.offer(slack, offer.replace("\"field\"", "\"button\"")));
        assertNull(ThinNotesObservation.offer(slack, offer.replace("Clear search", "Private fixture query")));
        assertNull(ThinNotesObservation.offer(slack, offer.replace("\"label\":\"Search Slack\"", "\"label\":\"Search Slack\",\"value\":\"Private query\"")));
        assertNull(ThinNotesObservation.offer(new ThinNotesObservation.Profile(slack.app(), ThinNotesObservation.ACTION), offer));
    }

    @Test public void admitsOnlyBackInASignedSlackThread() {
        var policy = AlphaSuitePolicy.defaults();
        var slack = new ThinNotesObservation.Profile(policy.ruleForView("Slack"), ThinNotesObservation.APP_ACTION);
        var wrongCarrier = new ThinNotesObservation.Profile(slack.app(), ThinNotesObservation.ACTION);
        var telegram = new ThinNotesObservation.Profile(policy.ruleForView("Telegram"), ThinNotesObservation.APP_ACTION);
        String offer = """
            {"protocol":"ai.alphacompute.screen.v1","view":"slack","layer":"slack-thread","revision":8,
             "controls":[{"role":"button","label":"Back to channel","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2"}]}
            """;
        var parsed = ThinNotesObservation.offer(slack, offer);
        assertNotNull(parsed);
        assertEquals("Thread", parsed.publicTitle());
        assertEquals("Back to channel", parsed.controls().get(0).label());
        assertNull(ThinNotesObservation.offer(wrongCarrier, offer));
        assertNull(ThinNotesObservation.offer(telegram, offer.replace("\"view\":\"slack\"", "\"view\":\"telegram\"")));
        assertNull(ThinNotesObservation.offer(slack, offer.replace("Back to channel", "Send")));
        assertNull(ThinNotesObservation.offer(slack, offer.replace("\"role\":\"button\"", "\"role\":\"field\"")));
        assertNull(ThinNotesObservation.offer(slack, offer.replace("\"controls\":", "\"title\":\"Private channel\",\"controls\":")));
    }

    @Test public void reviewedMessageDraftMatchesOnlyThePublicComposerField() {
        var policy = AlphaSuitePolicy.defaults();
        var slack = new ThinNotesObservation.Profile(policy.ruleForView("Slack"), ThinNotesObservation.APP_ACTION);
        var telegram = new ThinNotesObservation.Profile(policy.ruleForView("Telegram"), ThinNotesObservation.APP_ACTION);
        String composer = """
            {"protocol":"ai.alphacompute.screen.v1","view":"slack","layer":"slack-composer","revision":8,
             "controls":[%s]}
            """;
        String field = "{\"role\":\"field\",\"label\":\"Message\",\"consequence\":\"destructive\",\"id\":\"c54c40df-7eb4-4cfe-ad11-6095294b63c2\"}";
        String offer = composer.formatted(field);
        assertNotNull(ThinNotesObservation.offer(slack, offer));
        assertNotNull(ThinNotesObservation.offer(telegram, offer.replace("slack", "telegram")));
        String options = "{\"role\":\"button\",\"label\":\"Conversation options\",\"id\":\"644ec0a6-e56e-4ed4-aaf0-53b384d24285\"}";
        String conversation = composer.formatted(field + "," + options);
        assertNotNull(ThinNotesObservation.offer(slack, conversation));
        assertNull(ThinNotesObservation.offer(slack, composer.formatted(options)));
        assertNull(ThinNotesObservation.offer(slack, conversation.replace("Conversation options", "Slack options")));
        assertNull(ThinNotesObservation.offer(slack, conversation.replace("\"destructive\"", "\"outward\"")));
        assertNull(ThinNotesObservation.offer(telegram, conversation.replace("slack", "telegram")));
        assertNull(ThinNotesObservation.offer(telegram, offer.replace("\"view\":\"slack\"", "\"view\":\"telegram\"")));
        assertNull(ThinNotesObservation.offer(slack, offer.replace("slack-composer", "slack-sections")));
        assertNull(ThinNotesObservation.offer(slack, offer.replace("\"role\":\"field\"", "\"role\":\"button\"")));
        assertNull(ThinNotesObservation.offer(slack, offer.replace("\"label\":\"Message\"", "\"label\":\"Private channel\"")));
        assertNull(ThinNotesObservation.offer(slack, offer.replace("\"consequence\":\"destructive\",", "")));
        String back = "{\"role\":\"button\",\"label\":\"Back to chats\",\"id\":\"c54c40df-7eb4-4cfe-ad11-6095294b63c3\"}";
        String withBack = composer.formatted(field + "," + back);
        String telegramOffer = withBack.replace("slack", "telegram");
        var parsed = ThinNotesObservation.offer(telegram, telegramOffer);
        assertNotNull(parsed);
        assertEquals(List.of("Message", "Back to chats"), parsed.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertEquals("destructive", parsed.controls().get(0).consequence());
        assertNull(parsed.controls().get(1).consequence());
        assertNull(ThinNotesObservation.offer(slack, withBack));
        assertNull(ThinNotesObservation.offer(telegram, telegramOffer.replace("Back to chats", "Send")));
        assertNull(ThinNotesObservation.offer(telegram, telegramOffer.replace("\"role\":\"button\"", "\"role\":\"field\"")));
        assertNull(ThinNotesObservation.offer(telegram, composer.replace("slack", "telegram").formatted(back)));
        assertNull(ThinNotesObservation.offer(new ThinNotesObservation.Profile(telegram.app(), ThinNotesObservation.ACTION), telegramOffer));
        String slackOffer = withBack.replace("Back to chats", "Back to conversations");
        var slackParsed = ThinNotesObservation.offer(slack, slackOffer);
        assertNotNull(slackParsed);
        assertEquals(List.of("Message", "Back to conversations"), slackParsed.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertEquals("destructive", slackParsed.controls().get(0).consequence());
        assertNull(slackParsed.controls().get(1).consequence());
        assertNull(ThinNotesObservation.offer(slack, slackOffer.replace("Back to conversations", "Back to channel")));
        assertNull(ThinNotesObservation.offer(telegram, telegramOffer.replace("Back to chats", "Back to conversations")));
        String attach = """
            {"role":"button","label":"Attach media","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c4"}
            """;
        String full = composer.formatted(String.join(",", field, back.replace("Back to chats", "Back to conversations"), options, attach));
        String info = options.replace("Conversation options", "Conversation info").replace("644ec0a6", "644ec0a7");
        String withInfo = full.replace(options, options + "," + info);
        var infoOffer = ThinNotesObservation.offer(slack, withInfo);
        assertNotNull(infoOffer);
        assertEquals(5, infoOffer.controls().size());
        assertNull(ThinNotesObservation.offer(telegram, withInfo.replace("slack", "telegram")));
        String closeInfo = composer.replace("slack-composer", "slack-info").formatted(info.replace("Conversation info", "Close channel info"));
        var details = ThinNotesObservation.offer(slack, closeInfo);
        assertNotNull(details);
        assertEquals("Conversation info", details.publicTitle());
        assertNull(ThinNotesObservation.offer(slack, closeInfo.replace("Close channel info", "View profile")));
        assertNull(ThinNotesObservation.offer(slack, closeInfo.replace("\"button\"", "\"field\"")));
        assertNull(ThinNotesObservation.offer(slack, closeInfo.replace("\"controls\":[", "\"controls\":[" + field + ",")));
        assertNull(ThinNotesObservation.offer(slack, closeInfo.replace("\"controls\":", "\"title\":\"Private channel\",\"controls\":")));
        assertNull(ThinNotesObservation.offer(telegram, closeInfo.replace("\"view\":\"slack\"", "\"view\":\"telegram\"")));
        assertNull(ThinNotesObservation.offer(new ThinNotesObservation.Profile(slack.app(), ThinNotesObservation.ACTION), closeInfo));
        String chooser = composer.replace("slack-composer", "slack-attachments").formatted(attach.replace("Attach media", "Close attachments"));
        for (var profile : List.of(slack, telegram)) {
            String view = profile.app().id();
            String open = profile == slack ? full : full.replace("slack", "telegram")
                .replace("Back to conversations", "Back to chats").replace("Conversation options", "Chat options");
            String close = chooser.replace("slack", view);
            var picker = ThinNotesObservation.offer(profile, close);
            assertNotNull(ThinNotesObservation.offer(profile, open));
            assertNotNull(picker);
            assertEquals("Attachments", picker.publicTitle());
            assertEquals(List.of("Close attachments"), picker.controls().stream().map(ThinNotesObservation.Control::label).toList());
            assertNull(ThinNotesObservation.offer(profile, open.replace("Attach media", "Send file")));
            assertNull(ThinNotesObservation.offer(profile, open.replace("Attach media", "Close attachments")));
            assertNull(ThinNotesObservation.offer(profile, chooser.replace("slack-attachments", "slack-composer").replace("slack", view)));
            assertNull(ThinNotesObservation.offer(profile, close.replace("Close attachments", "Attach media")));
            assertNull(ThinNotesObservation.offer(profile, close.replace("Close attachments", "Photo")));
            assertNull(ThinNotesObservation.offer(profile, close.replace("\"role\":", "\"value\":\"private.txt\",\"role\":")));
            assertNull(ThinNotesObservation.offer(profile, close.replace(view + "-attachments", profile == slack ? "telegram-attachments" : "slack-attachments")));
            assertNull(ThinNotesObservation.offer(new ThinNotesObservation.Profile(profile.app(), ThinNotesObservation.ACTION), close));
        }
    }

    @Test public void mapsPlaceNameReviewBelongsToTheCurrentMapsDraft() {
        var policy = AlphaSuitePolicy.defaults();
        var maps = new ThinNotesObservation.Profile(policy.ruleForView("Maps"), ThinNotesObservation.APP_ACTION);
        var files = new ThinNotesObservation.Profile(policy.ruleForView("Files"), ThinNotesObservation.APP_ACTION);
        String layer = "maps-place-name";
        String offer = """
            {"protocol":"ai.alphacompute.screen.v1","view":"maps","layer":"maps-place-name","revision":8,
             "controls":[{"role":"field","label":"Place name","consequence":"destructive","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2"},
                         {"role":"button","label":"Cancel","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c3"}]}
            """;
        var parsed = ThinNotesObservation.offer(maps, offer);
        assertNotNull(parsed);
        assertEquals("Rename place", parsed.publicTitle());
        assertEquals("destructive", ThinNotesObservation.ownerReviewConsequence(maps, layer, "field", "Place name"));
        assertNull(ThinNotesObservation.ownerReviewConsequence(maps, layer, "button", "Cancel"));
        assertNull(ThinNotesObservation.offer(files, offer.replace("\"view\":\"maps\"", "\"view\":\"files\"")));
        assertNull(ThinNotesObservation.offer(maps, offer.replace(layer, "maps-search")));
        assertNull(ThinNotesObservation.offer(maps, offer.replace("\"role\":\"field\"", "\"role\":\"button\"")));
        assertNull(ThinNotesObservation.offer(maps, offer.replace("Cancel", "Apply place name")));
        assertNull(ThinNotesObservation.offer(maps, offer.replace("\"consequence\":\"destructive\",", "")));
        assertTrue(ThinNotesObservation.acceptsInput(maps, layer, "field", "Place name", "a".repeat(300)));
        assertFalse(ThinNotesObservation.acceptsInput(maps, layer, "field", "Place name", "a".repeat(301)));
    }

    @Test public void defaultsContainCoreAndAllEighteenViews() {
        AlphaSuitePolicy policy = AlphaSuitePolicy.defaults();
        assertEquals(40, policy.allRules().size());
        assertTrue(policy.isKnownPackage(AlphaIpcContract.CORE_PACKAGE));
        assertNotNull(policy.ruleForView("Notes"));
        assertNotNull(policy.ruleForView("Browser"));
        assertNotNull(policy.ruleForView("Wallet"));
        assertNotNull(policy.ruleForView("Settings"));
        for (var view : policy.allRules().values()) {
            if ("app".equals(view.surface())) {
                assertEquals(view, policy.ruleForThinActivity(view.applicationId(), AlphaSuitePolicy.THIN_ACTIVITY));
                assertNull(policy.ruleForThinActivity(view.applicationId() + ".extra", AlphaSuitePolicy.THIN_ACTIVITY));
                assertNull(policy.ruleForThinActivity(view.applicationId(), AlphaSuitePolicy.THIN_ACTIVITY + "Extra"));
            }
        }
        assertNull(policy.ruleForThinActivity(AlphaIpcContract.CORE_PACKAGE, AlphaSuitePolicy.THIN_ACTIVITY));
        assertEquals("ai.alphacompute.phone", policy.ruleForView("Phone").applicationId());
        assertEquals("ai.alphacompute.messages", policy.ruleForView("Messages").applicationId());
        assertEquals("ai.alphacompute.notes", policy.ruleForView("Notes").applicationId());
        assertEquals("ai.alphacompute.settings", policy.ruleForView("Settings").applicationId());
    }

    // spec/app/shell/index.md, "On Phone, Messages and Contacts the app's own bar stands in for Ask Alpha's bar at rest, and Core stows Ask Alpha to a pill beside it, until Ask Alpha rises"
    @Test public void onlyCommunicationsAppsMayClaimTheRestingBar() {
        AlphaSuitePolicy policy = AlphaSuitePolicy.defaults();
        for (String prefix : new String[]{"ai.alphacompute.", "ai.alphacompute.native."}) {
            for (String app : new String[]{"phone", "messages", "contacts"}) {
                assertTrue(policy.ownsCommunicationsBar(prefix + app));
            }
            assertFalse(policy.ownsCommunicationsBar(prefix + "notes"));
            assertFalse(policy.ownsCommunicationsBar(prefix + "contacts.other"));
        }
    }

    @Test public void enforcesLeastPrivilegeForNativeCompanionPackages() {
        AlphaSuitePolicy policy = AlphaSuitePolicy.defaults();
        String[] allNativePackages = new String[] {
            "ai.alphacompute.native.assistant",
            "ai.alphacompute.native.phone",
            "ai.alphacompute.native.messages",
            "ai.alphacompute.native.notes",
            "ai.alphacompute.os.overlay",
            "ai.alphacompute.os.settings",
            "ai.alphacompute.native.contacts",
            "ai.alphacompute.native.browser",
            "ai.alphacompute.native.inbox",
            "ai.alphacompute.native.telegram",
            "ai.alphacompute.native.slack",
            "ai.alphacompute.native.signal",
            "ai.alphacompute.native.calendar",
            "ai.alphacompute.native.clock",
            "ai.alphacompute.native.reminders",
            "ai.alphacompute.native.camera",
            "ai.alphacompute.native.photos",
            "ai.alphacompute.native.maps",
            "ai.alphacompute.native.files",
            "ai.alphacompute.native.workflows",
            "ai.alphacompute.native.wallet"
        };
        for (String pkg : allNativePackages) {
            assertTrue("Expected native package in policy: " + pkg, policy.isKnownPackage(pkg));
            assertTrue(policy.isAgentRouteAllowed(pkg, "/api/health"));
            assertTrue(policy.isAgentRouteAllowed(pkg, "/api/status"));
            assertFalse(policy.isAgentRouteAllowed(pkg, AlphaIpcContract.CONTROL_UPGRADE_ROUTE));
            assertFalse(policy.isAgentRouteAllowed(pkg, AlphaIpcContract.CONTROL_UPGRADE_ROUTE + "?from=settings"));
            assertFalse(policy.isAgentRouteAllowed(pkg, "/api/alpha-control/interrupt"));
            if (!"ai.alphacompute.native.wallet".equals(pkg)) {
                assertFalse(policy.isAgentRouteAllowed(pkg, "/api/wallet"));
            }
            boolean cloudUserAllowed = "ai.alphacompute.os.settings".equals(pkg)
                || "ai.alphacompute.native.inbox".equals(pkg)
                || "ai.alphacompute.native.calendar".equals(pkg)
                || "ai.alphacompute.native.maps".equals(pkg);
            assertEquals(cloudUserAllowed, policy.isCloudRouteAllowed(pkg, "/api/v1/user"));
        }

        String files = "ai.alphacompute.native.files";
        assertTrue(policy.isCloudRouteAllowed(files, "/api/v1/eliza/google/accounts"));
        assertTrue(policy.isCloudRouteAllowed(files, "/api/v1/eliza/google/status"));
        assertTrue(policy.isCloudRouteAllowed(files, "/api/v1/eliza/google/drive/files"));
        assertFalse(policy.isCloudRouteAllowed(files, "/api/v1/eliza/google/gmail/messages"));
        assertFalse(policy.isCloudRouteAllowed(files, "/api/v1/eliza/google/calendar/events"));
        assertFalse(policy.isCloudRouteAllowed(files, "/api/v1/eliza/google/disconnect"));
        assertFalse(policy.isCloudRouteAllowed(files, "/api/v1/eliza/google/drive/../disconnect"));

        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.native.assistant", "/api/chat"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.native.assistant", "/api/conversations"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.native.assistant", "/api/conversations/conv-1/messages"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.native.assistant", "/api/alpha/control/state"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.native.assistant", "/api/alpha/notifications/status"));
        assertFalse(policy.isAgentRouteAllowed("ai.alphacompute.native.assistant", "/api/alpha/control/stop"));
        assertFalse(policy.isAgentRouteAllowed("ai.alphacompute.native.assistant", "/api/approvals"));

        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.native.phone", "/api/health"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.native.phone", "/api/status"));
        assertFalse(policy.isAgentRouteAllowed("ai.alphacompute.native.phone", "/api/views/phone/lookup"));
        assertFalse(policy.isAgentRouteAllowed("ai.alphacompute.native.phone", "/api/views/notes"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.native.messages", "/api/messages/reply-draft"));
        assertFalse(policy.isAgentRouteAllowed("ai.alphacompute.native.messages", "/api/notes/ask"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.native.notes", "/api/notes/state"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.native.notes", "/api/notes/interact"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.native.notes", "/api/notes/trash/erase"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.native.notes", "/api/notes/ask"));
        assertFalse(policy.isAgentRouteAllowed("ai.alphacompute.native.notes", "/api/alpha/notes/transcription?format=wav"));
        assertFalse(policy.isAgentRouteAllowed("ai.alphacompute.native.notes", "/api/notes/delete"));

        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.os.overlay", "/api/chat"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.os.overlay", "/api/conversations"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.os.overlay", "/api/conversations/conv-1/messages"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.os.overlay", "/api/alpha/control/state"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.os.overlay", "/api/alpha/control/stop"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.os.overlay", "/api/alpha/notifications/status"));
        assertFalse(policy.isAgentRouteAllowed("ai.alphacompute.os.overlay", "/api/notifications"));
        assertFalse(policy.isAgentRouteAllowed("ai.alphacompute.os.overlay", "/api/alpha/control/lease"));
        assertFalse(policy.isLifecycleCommandAllowed("ai.alphacompute.os.overlay"));
        assertFalse(policy.isGoogleConsentAllowed("ai.alphacompute.os.overlay"));
        assertFalse(policy.isSharedPreferenceWriteAllowed("ai.alphacompute.os.overlay", AlphaIpcContract.KEY_APPEARANCE));

        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.os.settings", "/api/auth/me"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.os.settings", "/api/alpha/local-llm/status"));
        String settings = "ai.alphacompute.os.settings";
        // spec/app/calendar/link.md, "Story: Disconnect Google from Calendar without leaving sync running"
        String sync = "/api/lifeops/calendar/sync-control";
        assertFalse(policy.isAgentRouteAllowed(settings, sync));
        assertTrue(policy.isAgentUnaryRequestAllowed(settings, "GET", sync, null, false));
        for (String path : List.of(sync + "/destinations", sync + "?all=1", sync + "/")) {
            assertFalse(policy.isAgentUnaryRequestAllowed(settings, "GET", path, null, false));
        }
        for (boolean pause : List.of(true, false)) {
            String body = AlphaSuitePolicy.calendarSyncBody(pause, 15);
            byte[] payload = body.getBytes(StandardCharsets.UTF_8);
            assertTrue(policy.isAgentUnaryRequestAllowed(settings, "POST", sync, payload, false));
            assertFalse(policy.isAgentUnaryRequestAllowed(settings, "GET", sync, payload, false));
            assertFalse(policy.isAgentUnaryRequestAllowed(settings, "POST", sync, payload, true));
            assertFalse(policy.isAgentUnaryRequestAllowed(settings, "DELETE", sync, payload, false));
            assertFalse(policy.isAgentUnaryRequestAllowed("ai.alphacompute.native.inbox", "POST", sync, payload, false));
            for (String bad : List.of(body.replace("pause", "select").replace("resume", "select"),
                body.replace("15", "-1"), body.replace("15", "1.5"), body.replace("15", "9007199254740992"),
                body.replace("15,", "16,"), body.replace("}", ",\"destination\":{}}"))) {
                assertFalse(policy.isAgentUnaryRequestAllowed(settings, "POST", sync, bad.getBytes(StandardCharsets.UTF_8), false));
            }
        }
        String pii = "/api/alpha/privacy/local-pii";
        byte[] choice = "{\"enabled\":false}".getBytes(StandardCharsets.UTF_8);
        assertTrue(policy.isAgentUnaryRequestAllowed(settings, "GET", pii, null, false));
        assertTrue(policy.isAgentUnaryRequestAllowed(settings, "POST", pii, choice, false));
        assertFalse(policy.isAgentUnaryRequestAllowed(settings, "POST", pii, new byte[1025], false));
        assertFalse(policy.isAgentUnaryRequestAllowed(settings, "POST", pii, null, true));
        assertFalse(policy.isAgentUnaryRequestAllowed(settings, "GET", pii, choice, false));
        assertFalse(policy.isAgentUnaryRequestAllowed(settings, "DELETE", pii, null, false));
        assertFalse(policy.isAgentRouteAllowed(settings, pii + "/other"));
        assertFalse(policy.isAgentRouteAllowed(settings, pii + "?enabled=true"));
        assertFalse(policy.isAgentRouteAllowed("ai.alphacompute.settings", pii));
        assertFalse(policy.isAgentRouteAllowed("ai.alphacompute.os.settings", "/api/alpha/privacy/local-pii-other"));
        assertFalse(policy.isAgentRouteAllowed("ai.alphacompute.native.notes", "/api/alpha/privacy/local-pii"));
        assertFalse(policy.isAgentRouteAllowed("ai.alphacompute.os.settings", "/api/approvals"));
        assertTrue(policy.isCloudRouteAllowed("ai.alphacompute.os.settings", "/api/v1/billing/limits"));
        assertTrue(policy.isCloudRouteAllowed("ai.alphacompute.os.settings", "/api/v1/subscriptions/plans"));
        assertTrue(policy.isCloudRouteAllowed("ai.alphacompute.os.settings", "/api/v1/subscription/redeem"));
        assertTrue(policy.isCloudRouteAllowed("ai.alphacompute.os.settings", "/api/v1/referrals/apply"));
        assertTrue(policy.isCloudRouteAllowed("ai.alphacompute.os.settings", "/api/v1/eliza/google/accounts"));
        assertFalse(policy.isCloudRouteAllowed("ai.alphacompute.os.settings", "/api/v1/maps/routes"));
        assertTrue(policy.isLifecycleCommandAllowed("ai.alphacompute.os.settings"));
        assertTrue(policy.isGoogleConsentAllowed("ai.alphacompute.os.settings"));
        assertTrue(policy.isSharedPreferenceWriteAllowed("ai.alphacompute.os.settings", AlphaIpcContract.KEY_APPEARANCE));
        assertFalse(policy.isSharedPreferenceWriteAllowed("ai.alphacompute.os.settings", AlphaIpcContract.KEY_INSTALL));
        assertTrue(policy.isSignInMethodAllowed("ai.alphacompute.os.settings", "startGoogle"));
        assertTrue(policy.isSignInMethodAllowed("ai.alphacompute.os.settings", "signOut"));
        assertTrue(policy.isSignInMethodAllowed("ai.alphacompute.os.settings", "upgradeMailLease"));

        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.native.browser", "/api/auth/me"));
        assertTrue(policy.isCloudRouteAllowed("ai.alphacompute.native.inbox", "/api/v1/eliza/google/gmail/search?q=alpha"));
        assertFalse(policy.isCloudRouteAllowed("ai.alphacompute.native.inbox", "/api/v1/billing/limits"));
        assertTrue(policy.isSignInMethodAllowed("ai.alphacompute.native.inbox", "upgradeMailLease"));
        assertFalse(policy.isSignInMethodAllowed("ai.alphacompute.native.inbox", "signOut"));

        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.native.telegram", "/api/telegram/account"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.native.telegram", "/api/telegram/account/status"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.native.telegram", "/api/messages/reply-draft"));
        assertFalse(policy.isAgentRouteAllowed("ai.alphacompute.native.telegram", "/api/slack/accounts"));
        assertFalse(policy.isAgentRouteAllowed("ai.alphacompute.native.telegram", "/api/telegram/accounting/status"));

        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.native.slack", "/api/slack"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.native.slack", "/api/slack/accounts"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.native.slack", "/api/messages/reply-draft"));
        assertFalse(policy.isAgentRouteAllowed("ai.alphacompute.native.slack", "/api/signal/account/status"));

        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.native.signal", "/api/signal/account"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.native.signal", "/api/signal/account/status"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.native.signal", "/api/messages/reply-draft"));
        assertFalse(policy.isAgentRouteAllowed("ai.alphacompute.native.signal", "/api/telegram/account/status"));

        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.native.calendar", "/api/lifeops/calendar/feed"));
        assertTrue(policy.isCloudRouteAllowed("ai.alphacompute.native.calendar", "/api/v1/eliza/google/calendar/events"));
        assertFalse(policy.isCloudRouteAllowed("ai.alphacompute.native.calendar", "/api/v1/eliza/google/gmail/read"));
        assertTrue(policy.isSignInMethodAllowed("ai.alphacompute.native.calendar", "upgradeMailLease"));

        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.native.clock", "/api/alpha/clock"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.native.reminders", "/api/alpha/reminders/items"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.native.reminders", "/api/scheduled-tasks?ownerVisibleOnly=1"));
        assertTrue(policy.isCloudRouteAllowed("ai.alphacompute.native.maps", "/api/v1/maps/routes"));
        assertFalse(policy.isCloudRouteAllowed("ai.alphacompute.native.maps", "/api/v1/eliza/google/status"));

        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.native.workflows", "/api/workflow/workflows"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.native.workflows", "/api/triggers"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.native.workflows", "/api/approvals"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.native.wallet", "/api/wallet"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.native.wallet", "/api/wallet/holdings"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.native.wallet", "/api/approvals"));
        assertFalse(policy.isAgentRouteAllowed("ai.alphacompute.native.wallet", "/api/wallet-other"));
    }

    @Test public void enforcesLeastPrivilegeAgentRoutes() {
        AlphaSuitePolicy policy = AlphaSuitePolicy.defaults();
        assertTrue(policy.isAgentRouteAllowed(AlphaIpcContract.CORE_PACKAGE, "/api/wallet/requests"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.notes", "/api/notes/state"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.notes", "/api/alpha/notes/transcription?format=wav"));
        assertFalse(policy.isAgentRouteAllowed("ai.alphacompute.notes", "/api/wallet"));
        assertFalse(policy.isAgentRouteAllowed("ai.alphacompute.notes", "/api/conversations"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.wallet", "/api/wallet"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.wallet", "/api/wallet/holdings"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.wallet", "/api/client-devices/alpha"));
        assertFalse(policy.isAgentRouteAllowed("ai.alphacompute.wallet", "/api/wallet-other"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.slack", "/api/slack/accounts"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.slack", "/api/slack/oauth/start"));
        assertFalse(policy.isAgentRouteAllowed("ai.alphacompute.slack", "/api/telegram/account/status"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.telegram", "/api/telegram/account/status"));
        assertFalse(policy.isAgentRouteAllowed("ai.alphacompute.telegram", "/api/slack/accounts"));
        assertFalse(policy.isAgentRouteAllowed("ai.alphacompute.telegram", "/api/telegram/accounting/status"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.calendar", "/api/lifeops/calendar"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.calendar", "/api/lifeops/calendar/events"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.calendar", "/api/auth/me"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.calendar", "/api/approvals"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.calendar", "/api/notes/list"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.browser", "/api/auth/me"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.notes", "/api/auth/me"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.files", "/api/notes/state"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.clock", "/api/client-devices/alpha"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.reminders", "/api/client-devices/alpha"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.workflows", "/api/lifeops/calendar"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.workflows", "/api/alpha/reminders"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.workflows", "/api/notes/state"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.workflows", "/api/auth/me"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.settings", "/api/conversations"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.settings", "/api/agents"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.settings", "/api/turns/123"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.settings", "/api/lifeops/calendar"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.settings", "/api/alpha/local-llm/status"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.settings", "/api/alpha/local-llm/catalog"));
        assertTrue(policy.isAgentRouteAllowed(AlphaIpcContract.CORE_PACKAGE, "/api/alpha/local-llm/download"));
        assertFalse(policy.isAgentRouteAllowed("ai.alphacompute.notes", "/api/alpha/local-llm/status"));
        assertFalse(policy.isAgentRouteAllowed("com.example.untrusted", "/api/health"));
    }

    @Test public void nativeOverlayCanResumeAnExistingTakeoverWithoutGrantingLeases() {
        AlphaSuitePolicy policy = AlphaSuitePolicy.defaults();
        String overlay = "ai.alphacompute.os.overlay";
        String lease = "/api/alpha/control/lease";
        String id = "0123456789abcdef0123456789abcdef";
        byte[] resume = AlphaSuitePolicy.controlResumeBody(id);
        assertEquals("{\"resumeTakeover\":true,\"takeoverId\":\"" + id + "\"}", new String(resume, StandardCharsets.UTF_8));
        for (String invalid : new String[] {
            "{\"resumeTakeover\":true}",
            "{\"resumeTakeover\":true,\"takeoverId\":\"\"}",
            "{\"resumeTakeover\":true,\"takeoverId\":\"" + id + "\",\"maxOps\":5}",
            "{\"resumeTakeover\":true,\"takeoverId\":\"" + id.replace('a', 'A') + "\"}",
            "{\"resumeTakeover\":true,\"takeoverId\":\"" + id.substring(1) + "\"}",
        }) {
            assertFalse(policy.isAgentUnaryRequestAllowed(overlay, "POST", lease, invalid.getBytes(StandardCharsets.UTF_8), false));
        }
        assertFalse(policy.isAgentUnaryRequestAllowed(overlay, "POST", lease, null, false));
        byte[] grant = "{\"packageName\":\"org.mozilla.firefox\",\"maxOps\":3,\"durationMs\":20000}".getBytes(StandardCharsets.UTF_8);
        byte[] denied = "{\"resumeTakeover\":false}".getBytes(StandardCharsets.UTF_8);
        assertTrue(policy.isAgentUnaryRequestAllowed(overlay, "POST", lease, resume, false));
        assertFalse(policy.isAgentRouteAllowed(overlay, lease));
        assertFalse(policy.isAgentUnaryRequestAllowed(overlay, "POST", lease, grant, false));
        assertFalse(policy.isAgentUnaryRequestAllowed(overlay, "POST", lease, denied, false));
        assertFalse(policy.isAgentUnaryRequestAllowed(overlay, "POST", lease, resume, true));
        assertFalse(policy.isAgentUnaryRequestAllowed(overlay, "GET", lease, resume, false));
        assertFalse(policy.isAgentUnaryRequestAllowed(overlay, "POST", lease + "?extra=1", resume, false));
        assertFalse(policy.isAgentUnaryRequestAllowed("ai.alphacompute.os.settings", "POST", lease, resume, false));
        assertFalse(policy.isAgentUnaryRequestAllowed("com.example.untrusted", "POST", lease, resume, false));
        assertTrue(policy.isAgentUnaryRequestAllowed(AlphaIpcContract.CORE_PACKAGE, "POST", lease, grant, false));
    }

    // spec/app/calendar/index.md, "Calendar shows the reminders it is told of for the day it shows, among that day's events"
    @Test public void datedReminderRowsAreForOneCalendarReadOnly() {
        var policy = AlphaSuitePolicy.defaults();
        String app = "ai.alphacompute.native.calendar";
        String base = "/api/alpha/calendar/reminder-days";
        String days = base + "?from=2026-06-01&until=2026-09-01";
        assertTrue(policy.isAgentUnaryRequestAllowed(app, "GET", days, null, false));
        assertFalse(policy.isAgentRouteAllowed(app, days));
        assertFalse(policy.isAgentUnaryRequestAllowed(app, "POST", days, null, false));
        assertFalse(policy.isAgentUnaryRequestAllowed(app, "GET", days, new byte[1], false));
        assertFalse(policy.isAgentUnaryRequestAllowed(app, "GET", days, null, true));
        for (String other : java.util.List.of("ai.alphacompute.native.reminders", "ai.alphacompute.os.overlay",
            "ai.alphacompute.calendar", "other.app")) {
            assertFalse(policy.isAgentUnaryRequestAllowed(other, "GET", days, null, false));
        }
        for (String target : java.util.List.of(base, base + "/extra", days + "&owner=another", days + "&from=2026-06-01",
            days.replace("09-01", "09-02"), days.replace("06-01", "06-31"), days.replace("09-01", "06-01"),
            days.replace("09-01", "05-01"), "/api/alpha/reminders")) {
            assertFalse(policy.isAgentUnaryRequestAllowed(app, "GET", target, null, false));
        }
    }

    // spec/app/calendar/reminderReopen.md, "Confirm submits only the same reviewed reminder once"
    @Test public void reviewedReopenUsesAnExactBoundedCalendarPostOnly() {
        var policy = AlphaSuitePolicy.defaults();
        String app = "ai.alphacompute.native.calendar";
        String route = "/api/alpha/calendar/reopen-reminder";
        byte[] bytes = new byte[1024];
        assertTrue(policy.isAgentUnaryRequestAllowed(app, "POST", route, bytes, false));
        assertFalse(policy.isAgentRouteAllowed(app, route));
        assertFalse(policy.isAgentUnaryRequestAllowed(app, "GET", route, bytes, false));
        assertFalse(policy.isAgentUnaryRequestAllowed(app, "POST", route, bytes, true));
        assertFalse(policy.isAgentUnaryRequestAllowed(app, "POST", route, null, false));
        assertFalse(policy.isAgentUnaryRequestAllowed(app, "POST", route, new byte[0], false));
        assertFalse(policy.isAgentUnaryRequestAllowed(app, "POST", route, new byte[1025], false));
        for (String target : java.util.List.of(route + "?id=other", route + "/extra", "/api/alpha/reminders/items/a/reopen")) {
            assertFalse(policy.isAgentUnaryRequestAllowed(app, "POST", target, bytes, false));
        }
        for (String other : java.util.List.of("ai.alphacompute.native.reminders", "ai.alphacompute.os.overlay",
            "ai.alphacompute.calendar", "other.app")) {
            assertFalse(policy.isAgentUnaryRequestAllowed(other, "POST", route, bytes, false));
        }
    }

    @Test public void nativeOverlayCanReadNotificationsFeedWithoutMarkingRead() {
        AlphaSuitePolicy policy = AlphaSuitePolicy.defaults();
        String overlay = "ai.alphacompute.os.overlay";
        String feed = "/api/notifications?nativeTransport=true&afterSequence=0&limit=32";
        String markRead = "/api/notifications/550e8400-e29b-41d4-a716-446655440000/read";
        assertTrue(policy.isAgentUnaryRequestAllowed(overlay, "GET", feed, null, false));
        assertTrue(policy.isAgentUnaryRequestAllowed(overlay, "GET", "/api/notifications?nativeTransport=true", new byte[0], false));
        assertFalse(policy.isAgentRouteAllowed(overlay, "/api/notifications"));
        assertFalse(policy.isAgentRouteAllowed(overlay, feed));
        assertFalse(policy.isAgentRouteAllowed(overlay, markRead));
        assertFalse(policy.isAgentUnaryRequestAllowed(overlay, "POST", markRead, null, false));
        assertFalse(policy.isAgentUnaryRequestAllowed(overlay, "GET", markRead, null, false));
        assertFalse(policy.isAgentUnaryRequestAllowed(overlay, "POST", "/api/notifications", "{}".getBytes(StandardCharsets.UTF_8), false));
        assertFalse(policy.isAgentUnaryRequestAllowed(overlay, "GET", feed, "{}".getBytes(StandardCharsets.UTF_8), false));
        assertFalse(policy.isAgentUnaryRequestAllowed(overlay, "GET", feed, null, true));
        assertFalse(policy.isAgentUnaryRequestAllowed("ai.alphacompute.os.settings", "GET", feed, null, false));
        assertTrue(policy.isAgentUnaryRequestAllowed("ai.alphacompute.settings", "POST", markRead, null, false));
    }

    @Test public void rejectsPathTraversalAndUnsafeCharacters() {
        AlphaSuitePolicy policy = AlphaSuitePolicy.defaults();
        assertNull(AlphaSuitePolicy.normalizePath("/api/notes/../wallet"));
        assertNull(AlphaSuitePolicy.normalizePath("/api/notes/%2e%2e/wallet"));
        assertNull(AlphaSuitePolicy.normalizePath("/api//notes/state"));
        assertNull(AlphaSuitePolicy.normalizePath("api/notes/state"));
        assertNull(AlphaSuitePolicy.normalizePath("/api/notes/state\u0000"));
        assertNull(AlphaSuitePolicy.normalizePath("/api/notes/state?q=ok\r\nX-Injected: 1"));
        assertNull(AlphaSuitePolicy.normalizePath("/api/notes/state?q=\u0000"));
        assertNull(AlphaSuitePolicy.normalizePath("/api/notes/state#frag\u007f"));
        assertNull(AlphaSuitePolicy.normalizePath("/api/notes/state#frag"));
        assertNull(AlphaSuitePolicy.normalizePath("/api/notes/state?q=ok#frag"));
        assertNull(AlphaSuitePolicy.normalizePath("/api/notes/%252e%252e/wallet"));
        assertNull(AlphaSuitePolicy.normalizePath("/api/notes/%25252e%25252e/wallet"));
        assertNull(AlphaSuitePolicy.normalizePath("/api/notes/%2525252e/wallet"));
        assertNull(AlphaSuitePolicy.normalizePath("/api/notes/%2f..%2fwallet"));
        assertNull(AlphaSuitePolicy.normalizePath("/api/notes/%252fwallet"));
        assertNull(AlphaSuitePolicy.normalizePath("/api/notes/%5cwallet"));
        assertNull(AlphaSuitePolicy.normalizePath("/api/notes/%255cwallet"));
        assertNull(AlphaSuitePolicy.normalizePath("/api/notes/%00/state"));
        assertNull(AlphaSuitePolicy.normalizePath("/api/notes/%0d%0a"));
        assertNull(AlphaSuitePolicy.normalizePath("/api/notes/%7f"));
        assertNull(AlphaSuitePolicy.normalizePath("/api/notes/state%3fadmin=1"));
        assertNull(AlphaSuitePolicy.normalizePath("/api/notes/state%23frag"));
        assertNull(AlphaSuitePolicy.normalizePath("/api/notes/..;/wallet"));
        assertNull(AlphaSuitePolicy.normalizePath("/api/notes/..%3b/wallet"));
        assertNull(AlphaSuitePolicy.normalizePath("/api/notes/state extra"));
        assertNull(AlphaSuitePolicy.normalizePath("/api/notes/%2"));
        assertNull(AlphaSuitePolicy.normalizePath("/api/notes/%ZZ"));
        assertEquals("/api/notes/my%20note", AlphaSuitePolicy.normalizePath("/api/notes/my%20note"));
        assertEquals("/api/notes/100%25", AlphaSuitePolicy.normalizePath("/api/notes/100%25"));
        assertEquals("/api/notes/caf%C3%A9", AlphaSuitePolicy.normalizePath("/api/notes/caf%C3%A9"));
        assertFalse(policy.isAgentRouteAllowed("ai.alphacompute.notes", "/api/notes/../wallet"));
        assertFalse(policy.isAgentRouteAllowed("ai.alphacompute.notes", "/api/notes/%2e%2e/wallet"));
        assertFalse(policy.isAgentRouteAllowed("ai.alphacompute.notes", "/api/notes/%252e%252e/wallet"));
        assertFalse(policy.isAgentRouteAllowed("ai.alphacompute.notes", "/api/notes/..;/wallet"));
        assertFalse(policy.isAgentRouteAllowed("ai.alphacompute.notes", "/api/notes/state#frag"));
        assertFalse(policy.isAgentRouteAllowed("ai.alphacompute.notes", "/api/notes/state?q=ok\r\nInjected: 1"));
        assertFalse(policy.isCloudRouteAllowed("ai.alphacompute.maps", "/api/v1/maps/routes?q=ok\n"));
        assertFalse(policy.isCloudRouteAllowed("ai.alphacompute.maps", "/api/v1/maps/%252e%252e/user"));
        assertFalse(policy.isCloudRouteAllowed("ai.alphacompute.maps", "/api/v1/maps/routes#frag"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.notes", "/api/notes/my%20note?draft=1"));
    }

    @Test public void signatureMatchHelperEnforcesNonEmptyAndMatchResult() {
        assertTrue(AlphaIpcContract.isSignatureMatchForCore(
            "ai.alphacompute.notes",
            AlphaIpcContract.CORE_PACKAGE,
            PackageManager.SIGNATURE_MATCH
        ));
        assertFalse(AlphaIpcContract.isSignatureMatchForCore(
            "ai.alphacompute.notes",
            AlphaIpcContract.CORE_PACKAGE,
            PackageManager.SIGNATURE_NO_MATCH
        ));
        assertFalse(AlphaIpcContract.isSignatureMatchForCore(
            "",
            AlphaIpcContract.CORE_PACKAGE,
            PackageManager.SIGNATURE_MATCH
        ));
        assertFalse(AlphaIpcContract.isSignatureMatchForCore(
            null,
            AlphaIpcContract.CORE_PACKAGE,
            PackageManager.SIGNATURE_MATCH
        ));
    }

    @Test public void enforcesCloudRoutesAndSecureStoreSlots() {
        AlphaSuitePolicy policy = AlphaSuitePolicy.defaults();
        assertTrue(policy.isCloudRouteAllowed("ai.alphacompute.maps", "/api/v1/maps/routes"));
        assertTrue(policy.isCloudRouteAllowed("ai.alphacompute.maps", "/api/v1/user"));
        assertFalse(policy.isCloudRouteAllowed("ai.alphacompute.maps", "/api/v1/eliza/google/gmail/read"));
        assertTrue(policy.isCloudRouteAllowed("ai.alphacompute.inbox", "/api/v1/user"));
        assertTrue(policy.isCloudRouteAllowed("ai.alphacompute.inbox", "/api/v1/eliza/google/gmail/search?q=test"));
        assertTrue(policy.isCloudRouteAllowed("ai.alphacompute.calendar", "/api/v1/user"));
        assertFalse(policy.isCloudRouteAllowed("ai.alphacompute.notes", "/api/v1/user"));

        assertTrue(policy.isSecureStoreSlotAllowed("ai.alphacompute.slack", "messaging-sessions:slack:v2"));
        assertTrue(policy.isSecureStoreSlotAllowed("ai.alphacompute.telegram", "messaging-sessions:telegram:v2"));
        assertFalse(policy.isSecureStoreSlotAllowed("ai.alphacompute.slack", "messaging-sessions:telegram:v2"));
        assertFalse(policy.isSecureStoreSlotAllowed("ai.alphacompute.telegram", "messaging-sessions:slack:v2"));
        assertFalse(policy.isSecureStoreSlotAllowed("ai.alphacompute.slack", "messaging-sessions:v1"));
        assertFalse(policy.isSecureStoreSlotAllowed("ai.alphacompute.wallet", "messaging-sessions:slack:v2"));
        assertTrue(policy.isSecureStoreSlotAllowed("ai.alphacompute.notes", "notes-draft:42"));
        assertFalse(policy.isSecureStoreSlotAllowed("ai.alphacompute.notes", "notes-draft:"));
        assertFalse(policy.isSecureStoreSlotAllowed("ai.alphacompute.notes", "inbox-saved-bodies"));
        assertTrue(policy.isSecureStoreSlotAllowed("ai.alphacompute.messages", "sms-draft:v2:new"));
        assertTrue(policy.isSecureStoreSlotAllowed("ai.alphacompute.messages", "sms-outgoing:v2:device"));
        assertFalse(policy.isSecureStoreSlotAllowed("ai.alphacompute.browser", "sms-draft:v2:new"));
    }

    @Test public void limitsTheInstalledDraftPresenceRequestToTheStandaloneMessagesPackage() {
        var policy = AlphaSuitePolicy.defaults();
        String messages = "ai.alphacompute.messages";
        assertTrue(policy.isLegacyMessagesDraftPresenceAllowed(messages, "presence"));
        for (String caller : List.of(AlphaIpcContract.CORE_PACKAGE, "ai.alphacompute.phone", "ai.alphacompute.native.messages", "com.example.messages")) {
            assertFalse(policy.isLegacyMessagesDraftPresenceAllowed(caller, "presence"));
        }
        assertFalse(policy.isLegacyMessagesDraftPresenceAllowed(null, "presence"));
        assertFalse(policy.isLegacyMessagesDraftPresenceAllowed(messages, "read"));
        assertFalse(policy.isLegacyMessagesDraftPresenceAllowed(messages, "retire"));
    }

    @Test public void enforcesPrivilegeCapabilitiesAndPreferences() {
        AlphaSuitePolicy policy = AlphaSuitePolicy.defaults();
        assertTrue(policy.isLifecycleCommandAllowed(AlphaIpcContract.CORE_PACKAGE));
        assertTrue(policy.isLifecycleCommandAllowed("ai.alphacompute.settings"));
        assertFalse(policy.isLifecycleCommandAllowed("ai.alphacompute.notes"));

        assertTrue(policy.isActiveContextReadAllowed(AlphaIpcContract.CORE_PACKAGE));
        assertFalse(policy.isActiveContextReadAllowed("ai.alphacompute.settings"));
        assertFalse(policy.isActiveContextReadAllowed("ai.alphacompute.notes"));

        assertTrue(policy.isSignInMethodAllowed("ai.alphacompute.notes", "status"));
        assertFalse(policy.isSignInMethodAllowed("ai.alphacompute.notes", "signOut"));
        assertTrue(policy.isSignInMethodAllowed("ai.alphacompute.inbox", "upgradeMailLease"));
        assertFalse(policy.isSignInMethodAllowed("ai.alphacompute.maps", "upgradeMailLease"));
        for (String method : new String[] {
            "startEmail", "startPhone", "verify", "resend", "sendFactorCode", "cancel",
            "signOut", "reauthenticate", "startGoogle", "upgradeMailLease", "cancelMailLeaseUpgrade"
        }) {
            assertTrue(policy.isSignInMethodAllowed("ai.alphacompute.settings", method));
        }

        assertTrue(policy.isSharedPreferenceWriteAllowed("ai.alphacompute.settings", AlphaIpcContract.KEY_APPEARANCE));
        assertTrue(policy.isSharedPreferenceWriteAllowed("ai.alphacompute.settings", AlphaIpcContract.KEY_AI_MODE));
        assertTrue(policy.isSharedPreferenceWriteAllowed("ai.alphacompute.settings", AlphaIpcContract.KEY_LLM_MODE));
        assertTrue(policy.isSharedPreferenceWriteAllowed("ai.alphacompute.settings", AlphaIpcContract.KEY_VOICE_MODE));
        assertTrue(policy.isSharedPreferenceWriteAllowed("ai.alphacompute.settings", AlphaIpcContract.KEY_LOCAL_MODEL));
        assertTrue(AlphaIpcContract.isReadablePreferenceKey(AlphaIpcContract.KEY_AI_MODE));
        assertTrue(AlphaIpcContract.isReadablePreferenceKey(AlphaIpcContract.KEY_LLM_MODE));
        assertTrue(AlphaIpcContract.isReadablePreferenceKey(AlphaIpcContract.KEY_VOICE_MODE));
        assertTrue(AlphaIpcContract.isReadablePreferenceKey(AlphaIpcContract.KEY_LOCAL_MODEL));
        assertFalse(policy.isSharedPreferenceWriteAllowed("ai.alphacompute.settings", AlphaIpcContract.KEY_INSTALL));
        assertTrue(policy.isSharedPreferenceWriteAllowed(AlphaIpcContract.CORE_PACKAGE, AlphaIpcContract.KEY_INSTALL));
        assertFalse(policy.isSharedPreferenceWriteAllowed("ai.alphacompute.notes", AlphaIpcContract.KEY_APPEARANCE));
        assertFalse(policy.isSharedPreferenceWriteAllowed("ai.alphacompute.notes", AlphaIpcContract.KEY_AI_MODE));
        assertFalse(policy.isSharedPreferenceWriteAllowed("ai.alphacompute.notes", AlphaIpcContract.KEY_LLM_MODE));
        assertFalse(policy.isSharedPreferenceWriteAllowed("ai.alphacompute.notes", AlphaIpcContract.KEY_VOICE_MODE));
        for (String chosen : new String[] { AlphaIpcContract.KEY_LLM_MODE_CHOSEN, AlphaIpcContract.KEY_VOICE_MODE_CHOSEN }) {
            assertTrue(policy.isSharedPreferenceWriteAllowed("ai.alphacompute.settings", chosen));
            assertTrue(policy.isSharedPreferenceWriteAllowed(AlphaIpcContract.CORE_PACKAGE, chosen));
            assertFalse(policy.isSharedPreferenceWriteAllowed("ai.alphacompute.notes", chosen));
            assertTrue(AlphaIpcContract.isReadablePreferenceKey(chosen));
        }
    }

    @Test public void googleSettingsCanManageConnectionsWithoutAccessToDriveFiles() {
        var policy = AlphaSuitePolicy.defaults();
        String google = "/api/v1/eliza/google/";
        for (String pkg : new String[]{"ai.alphacompute.settings", "ai.alphacompute.os.settings"}) {
            for (String path : new String[]{"accounts", "status", "connect/initiate", "disconnect"}) {
                assertTrue(path, policy.isCloudRouteAllowed(pkg, google + path));
            }
            for (String path : new String[]{"drive/files", "drive/files/one", "drive/files/id/content",
                "drive/files?side=owner", "drive/about", "drive/drives", "drive/files/id/export"}) {
                assertFalse(path, policy.isCloudRouteAllowed(pkg, google + path));
                assertTrue(path, policy.isCloudRouteAllowed("ai.alphacompute.native.files", google + path));
            }
        }
        assertFalse(policy.isCloudRouteAllowed("ai.alphacompute.native.files", google + "disconnect"));
    }

    @Test public void parsesCompiledSuitePolicyMatchingDefaults() throws Exception {
        Path registry = Path.of("src/main/assets/alpha-suite-policy.json");
        AlphaSuitePolicy parsed = AlphaSuitePolicy.fromJson(new String(Files.readAllBytes(registry), StandardCharsets.UTF_8));
        assertEquals(AlphaSuitePolicy.defaults().allRules(), parsed.allRules());
    }
    @Test public void photosSelectedScanCarriesOnlyItsLocalControls() {
        var policy = AlphaSuitePolicy.defaults();
        var photos = new ThinNotesObservation.Profile(policy.ruleForView("Photos"), ThinNotesObservation.APP_ACTION);
        var otherCarrier = new ThinNotesObservation.Profile(photos.app(), ThinNotesObservation.ACTION);
        String scan = """
            {"protocol":"ai.alphacompute.screen.v1","view":"photos","layer":"photos-scan-text","revision":8,
             "controls":[{"role":"button","label":"Cancel scan","id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2"},
                         {"role":"button","label":"Read text","id":"bdeca617-7afb-4242-905f-ca38754fbceb"}]}
            """;
        var visible = ThinNotesObservation.offer(photos, scan);
        assertNotNull(visible);
        assertEquals("Scan text", visible.publicTitle());
        assertEquals(List.of("Cancel scan", "Read text"), visible.controls().stream().map(ThinNotesObservation.Control::label).toList());
        assertTrue(ThinNotesObservation.needsActionFocus(photos, visible.layer(), "button", "Cancel scan"));
        assertTrue(ThinNotesObservation.needsActionFocus(photos, visible.layer(), "button", "Read text"));
        String openReview = scan.replace("Read text", "Searchable PDF");
        assertNotNull(ThinNotesObservation.offer(photos, openReview));
        assertTrue(ThinNotesObservation.needsActionFocus(photos, visible.layer(), "button", "Searchable PDF"));
        assertNull(ThinNotesObservation.offer(photos, scan.replace("Read text", "Save photo PDF")));
        assertNull(ThinNotesObservation.offer(photos, scan.replace("Read text", "Cancel scan")));
        assertNull(ThinNotesObservation.offer(photos, scan.replace("photos-scan-text", "files-scan-text")));
        assertNull(ThinNotesObservation.offer(otherCarrier, scan));
        String returned = """
            {"protocol":"ai.alphacompute.screen.v1","view":"photos","layer":"photos-scan-return","revision":9,"controls":[]}
            """;
        var library = ThinNotesObservation.offer(photos, returned);
        assertNotNull(library);
        assertEquals("Photos", library.publicTitle());
        assertTrue(library.controls().isEmpty());
        assertNull(ThinNotesObservation.offer(otherCarrier, returned));
        assertNull(ThinNotesObservation.offer(photos, scan.replace("photos-scan-text", "photos-scan-return")));
        String review = scan.replace("photos-scan-text", "photos-scan-searchable-review")
            .replace("Cancel scan", "Cancel searchable PDF").replace("\"button\",\"label\":\"Read text\"", "\"field\",\"label\":\"Page 1 line 1\"");
        var searchable = ThinNotesObservation.offer(photos, review);
        assertNotNull(searchable);
        assertEquals("Review text", searchable.publicTitle());
        assertEquals("Page 1 line 1", searchable.controls().getLast().label());
        assertNull(searchable.controls().getLast().value());
        assertTrue(ThinNotesObservation.acceptsInput(photos, searchable.layer(), "field", "Page 1 line 1", "One\tline"));
        assertFalse(ThinNotesObservation.acceptsInput(photos, searchable.layer(), "field", "Page 1 line 1", "Two\nlines"));
        assertFalse(ThinNotesObservation.acceptsInput(photos, searchable.layer(), "field", "Page 1 line 1", "x".repeat(4_001)));
        assertFalse(ThinNotesObservation.acceptsInput(photos, "files-scan-searchable-review", "field", "Page 1 line 1", "One line"));
        assertNull(ThinNotesObservation.offer(photos, review.replace("Page 1 line 1", "RAW OCR WORDS")));
        assertNull(ThinNotesObservation.offer(photos, review.replace("photos-scan-searchable-review", "files-scan-searchable-review")));
        assertNull(ThinNotesObservation.offer(otherCarrier, review));
    }

}
