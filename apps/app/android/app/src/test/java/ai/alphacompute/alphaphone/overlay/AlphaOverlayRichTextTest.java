package ai.alphacompute.alphaphone.overlay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import ai.alphacompute.alphaphone.BuildConfig;
import ai.alphacompute.alphaphone.R;
import android.app.Application;
import android.content.ClipboardManager;
import android.content.Intent;
import android.graphics.Typeface;
import android.provider.Settings;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ClickableSpan;
import android.text.style.StrikethroughSpan;
import android.text.style.StyleSpan;
import android.text.style.TypefaceSpan;
import android.text.style.UnderlineSpan;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowChoreographer;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.shadows.ShadowSettings;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class AlphaOverlayRichTextTest {
    private Application app;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        Settings.Global.putFloat(app.getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 0f);
    }

    private static void drainUi() {
        ShadowLooper.shadowMainLooper().idleFor(Duration.ofMillis(32));
        ShadowLooper.shadowMainLooper().idleFor(Duration.ofMillis(32));
    }

    private static List<TextView> collectTextViews(View root) {
        List<TextView> out = new ArrayList<>();
        if (root instanceof TextView tv) {
            out.add(tv);
        }
        if (root instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                out.addAll(collectTextViews(group.getChildAt(i)));
            }
        }
        return out;
    }

    private static void tap(TextView view, int offset) {
        var layout = view.getLayout();
        int line = layout.getLineForOffset(offset);
        float x = view.getTotalPaddingLeft() + layout.getPrimaryHorizontal(offset);
        float y = view.getTotalPaddingTop() + (layout.getLineTop(line) + layout.getLineBottom(line)) / 2f;
        for (int action : List.of(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            var event = MotionEvent.obtain(0L, 10L, action, x, y, 0);
            view.dispatchTouchEvent(event);
            event.recycle();
        }
    }

    private static View findByContentDescription(View root, String description) {
        if (root == null || description == null) return null;
        CharSequence cd = root.getContentDescription();
        if (cd != null && description.contentEquals(cd)) return root;
        if (root instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = findByContentDescription(group.getChildAt(i), description);
                if (found != null) return found;
            }
        }
        return null;
    }

    @Test
    public void parsesAllMapsCardKindsAndBuildsNativeMapsIntents() {
        String locateRaw = "Here you go:\n[MAPSCARD]\n{\"kind\":\"locate\",\"intent\":\"place-near\",\"prompt\":\"Where are you?\",\"query\":\"coffee nearby\"}\n[/MAPSCARD]";
        AlphaOverlayRichText.ParsedReply locate = AlphaOverlayRichText.parse(locateRaw, false);
        assertEquals("Here you go:", locate.displayMarkdown());
        assertEquals(1, locate.cards().size());
        AlphaOverlayRichText.CardSpec locateCard = locate.cards().get(0);
        assertTrue(locateCard.isMapsCard());
        assertEquals("\"coffee nearby\" near you", locateCard.title());
        assertEquals(List.of("Where are you?"), locateCard.lines());
        assertEquals("Open in Maps", locateCard.actionLabel());
        Intent locateIntent = AlphaOverlayRichText.buildOpenMapsIntent(locateCard);
        assertEquals(Intent.ACTION_VIEW, locateIntent.getAction());
        assertEquals(AlphaOverlayRichText.NATIVE_MAPS_PACKAGE, locateIntent.getPackage());
        assertEquals("geo:0,0?q=coffee%20nearby", locateIntent.getDataString());

        String routeRaw = "[MAPSCARD]{\"kind\":\"route\",\"origin\":{\"name\":\"Home\"},\"destination\":{\"name\":\"SFO Airport\",\"formattedAddress\":\"San Francisco, CA\"},\"travelMode\":\"drive\",\"distanceMeters\":21400,\"durationSeconds\":1500,\"attribution\":\"OSM\"}[/MAPSCARD]";
        AlphaOverlayRichText.ParsedReply route = AlphaOverlayRichText.parse(routeRaw, false);
        assertEquals("", route.displayMarkdown());
        assertEquals(1, route.cards().size());
        AlphaOverlayRichText.CardSpec routeCard = route.cards().get(0);
        assertEquals("Route to SFO Airport", routeCard.title());
        assertTrue(routeCard.lines().get(0).contains("From Home"));
        assertTrue(routeCard.lines().get(1).contains("Drive"));
        assertTrue(routeCard.lines().get(1).contains("21.4 km"));
        assertTrue(routeCard.lines().get(1).contains("25 min"));
        assertEquals("OSM", routeCard.attribution());
        Intent navIntent = AlphaOverlayRichText.buildOpenMapsIntent(routeCard);
        assertTrue(navIntent.getDataString().startsWith("google.navigation:q="));

        String placeRaw = "[MAPSCARD]\n{\"kind\":\"place\",\"place\":{\"name\":\"Blue Bottle\",\"formattedAddress\":\"66 Mint St\",\"latitude\":37.7825,\"longitude\":-122.4077}}\n[/MAPSCARD]";
        AlphaOverlayRichText.ParsedReply place = AlphaOverlayRichText.parse(placeRaw, false);
        assertEquals(1, place.cards().size());
        assertEquals("Blue Bottle", place.cards().get(0).title());
        assertTrue(AlphaOverlayRichText.buildMapsUri(place.cards().get(0)).toString().startsWith("geo:37.782500,-122.407700"));

        String placesRaw = "[MAPSCARD]\n{\"kind\":\"places\",\"query\":\"ramen\",\"near\":{\"name\":\"Mission\"},\"places\":[{\"name\":\"Marufuku\",\"formattedAddress\":\"1581 Webster St\"}]}\n[/MAPSCARD]";
        AlphaOverlayRichText.ParsedReply places = AlphaOverlayRichText.parse(placesRaw, false);
        assertEquals(1, places.cards().size());
        assertEquals("Ramen near Mission", places.cards().get(0).title());
        assertEquals(1, places.cards().get(0).lines().size());
        assertEquals("geo:0,0?q=ramen", AlphaOverlayRichText.buildMapsUri(places.cards().get(0)).toString());

        String anchoredPlacesRaw = "[MAPSCARD]\n{\"kind\":\"places\",\"query\":\"coffee\",\"near\":{\"name\":\"Ferry Building\",\"latitude\":37.7955,\"longitude\":-122.3937},\"places\":[{\"name\":\"Cafe\",\"latitude\":37.8,\"longitude\":-122.4}]}\n[/MAPSCARD]";
        AlphaOverlayRichText.ParsedReply anchoredPlaces = AlphaOverlayRichText.parse(anchoredPlacesRaw, false);
        assertEquals("geo:37.795500,-122.393700?q=coffee", AlphaOverlayRichText.buildMapsUri(anchoredPlaces.cards().get(0)).toString());

        String handoffRaw = "[MAPSCARD]{\"kind\":\"handoff\",\"handoffKind\":\"share\",\"place\":{\"name\":\"Golden Gate\"},\"webUri\":\"https://maps.example/gg\"}[/MAPSCARD]";
        AlphaOverlayRichText.ParsedReply handoff = AlphaOverlayRichText.parse(handoffRaw, false);
        assertEquals("Location link for Golden Gate", handoff.cards().get(0).title());
        assertFalse(handoff.cards().get(0).isNavigation());
    }

    @Test
    public void parsesGenericCardTagsStripsMetaBlocksAndRespectsStreamingAndCodeFences() {
        String generic = "[answer] Checking weather.\n[WEATHERCARD]\n{\"title\":\"San Francisco\",\"summary\":\"64 F, Partly Cloudy\",\"humidity\":\"62%\"}\n[/WEATHERCARD]\n<tool_call><function=noop(){}</function></tool_call>";
        AlphaOverlayRichText.ParsedReply parsed = AlphaOverlayRichText.parse(generic, false);
        assertEquals("Checking weather.", parsed.displayMarkdown());
        assertEquals(1, parsed.cards().size());
        assertEquals("WEATHERCARD", parsed.cards().get(0).tagName());
        assertEquals("San Francisco", parsed.cards().get(0).title());
        assertEquals(List.of("64 F, Partly Cloudy"), parsed.cards().get(0).lines());

        String streamingHalf = "Looking now.\n[MAPSCARD]\n{\"kind\":\"loc";
        AlphaOverlayRichText.ParsedReply partial = AlphaOverlayRichText.parse(streamingHalf, true);
        assertEquals("Looking now.", partial.displayMarkdown());
        assertTrue(partial.cards().isEmpty());

        String fenced = "Example:\n```\n[MAPSCARD]\n{\"kind\":\"place\"}\n[/MAPSCARD]\n```";
        AlphaOverlayRichText.ParsedReply fencedReply = AlphaOverlayRichText.parse(fenced, false);
        assertTrue(fencedReply.cards().isEmpty());
        assertTrue(fencedReply.displayMarkdown().contains("[MAPSCARD]"));

        String choiceRaw = "Share location?\n[CHOICE:maps-share id=loc1]\nShare my location=Share\nNo thanks=Not now\n[/CHOICE]\n[FORM]secret form[/FORM]";
        AlphaOverlayRichText.ParsedReply choiceParsed = AlphaOverlayRichText.parse(choiceRaw, false);
        assertEquals("Share location?", choiceParsed.displayMarkdown());
        assertEquals(1, choiceParsed.choices().size());
        assertEquals("loc1", choiceParsed.choices().get(0).id());
        assertEquals(2, choiceParsed.choices().get(0).options().size());
        assertEquals("Share my location", choiceParsed.choices().get(0).options().get(0).value());
        assertEquals("Share", choiceParsed.choices().get(0).options().get(0).label());
        assertFalse(choiceParsed.spokenText().contains("CHOICE"));
        assertFalse(choiceParsed.spokenText().contains("FORM"));

        AlphaOverlayRichText.ParsedReply partialChoice = AlphaOverlayRichText.parse("Asking...\n[CHOICE:maps-share id=1]\nShare=Yes", true);
        assertEquals("Asking...", partialChoice.displayMarkdown());
    }

    // spec/app/assistant/reply.md, "Story: Read a reply with its cards"
    @Test
    public void namedQuestionsRetainTheirScopeAndEveryValidInboxOption() {
        String thread = "[CHOICE:inbox-thread-chat:42.a id=chat:42.a]\n"
            + "inbox reply chat:42.a=Reply to Alex\ninbox snooze chat:42.a=Snooze\ninbox archive chat:42.a=Archive\n[/CHOICE]";
        String draft = "[CHOICE:inbox-draft-chat:42.a id=chat:42.a]\n"
            + "inbox approve chat:42.a=Send\ninbox archive chat:42.a=Archive\n[/CHOICE]";
        var choices = AlphaOverlayRichText.parse(thread + "\n" + draft + "\n"
            + "[CHOICE id=pick allow_custom]\nx=First\ny=Second\n[/CHOICE]", false).choices();
        assertEquals(3, choices.size());
        assertEquals("inbox-thread-chat:42.a/chat:42.a", choices.get(0).question());
        assertEquals("inbox-draft-chat:42.a/chat:42.a", choices.get(1).question());
        assertEquals("pick", choices.get(2).question());
        assertEquals(List.of(
            new AlphaOverlayRichText.ChoiceOption("inbox reply chat:42.a", "Reply to Alex"),
            new AlphaOverlayRichText.ChoiceOption("inbox snooze chat:42.a", "Snooze"),
            new AlphaOverlayRichText.ChoiceOption("inbox archive chat:42.a", "Archive")
        ), choices.get(0).options());
    }

    // spec/app/assistant/reply.md, "Story: Read a reply with its cards"
    @Test
    public void aChoiceCannotStartAScreenReadOrPhoneUseUnderAnUnrelatedLabel() {
        for (String command : List.of("Describe the screen", "Scroll down — what else is on this screen?",
            "Press Next", "Please tap Save", "Click Search", "Fill Search with private words",
            "Fill Message Alpha with  private draft", "Please fill Message Alpha on the Ask Alpha sheet with  private draft",
            "Fill Message Alpha on the Ask Alpha sheet with:", "Fill Message Alpha with")) {
            String raw = "Pick one\n[CHOICE id=q]\n" + command + "=Skip\nlater=Later\nok=OK\n[/CHOICE]";
            var parsed = AlphaOverlayRichText.parse(raw, false);
            assertTrue(command, parsed.choices().isEmpty());
            assertEquals("Pick one", parsed.displayMarkdown());
            assertEquals("Pick one", parsed.spokenText());
        }
        var chat = AlphaOverlayRichText.parse("[CHOICE id=q]\nPress release ideas=News\n"
            + "Tap into ideas=More\nPlease fill me in with today’s news=Brief\n"
            + "Fill Message Alpha without sending anything=Explain\n[/CHOICE]", false);
        assertEquals(4, chat.choices().get(0).options().size());
        assertEquals("Fill Message Alpha without sending anything", chat.choices().get(0).options().get(3).value());
    }

    // spec/app/assistant/reply.md, "Story: Read a reply with its cards"
    @Test
    public void ambiguousOrMalformedChoiceBlocksNeverOfferASubsetOfTheirAnswers() {
        String open = "[CHOICE:maps-share id=pick]\n";
        String close = "\n[/CHOICE]";
        String body = "yes=Share\nno=Decline";
        for (var invalid : List.of("yes=Share", body + "\nextra", body + "\nextra=one=two", body + "\n",
            body + "\n next = share ", body + "\n yes =Another", body + "\n =Empty", body + "\nother= ",
            body + "\n" + "x".repeat(501) + "=Too long", body + "\nother=" + "x".repeat(81))) {
            assertTrue(AlphaOverlayRichText.parse(open + invalid + close, false).choices().isEmpty());
        }
        String valid = open + body + close;
        String repeated = valid + "\n```\nexample\n```\n" + valid;
        for (var refused : List.of(repeated, "[CHOICE:maps-share]\n" + body + close,
            open + "broken" + close + "\n" + valid, "Example " + valid, "```\n" + valid + "\n```")) {
            assertTrue(AlphaOverlayRichText.parse(refused, false).choices().isEmpty());
        }
    }

    @Test
    public void formatsMarkdownIntoSpannablesWithoutRawSyntaxAndPreservesSnakeCase() {
        String md = "## Top Spots\n- **Blue Bottle** with *pour over* and `espresso`\n- Visit [Alpha](https://alphacompute.ai) [Plain](http://insecure.test) https://status.alphacompute.ai. and ~~old~~ `my_var_name` snake_case_id\n> Fresh roast daily";
        List<String> opened = new ArrayList<>();
        SpannableStringBuilder rendered = AlphaOverlayRichText.formatMarkdown(
            md,
            0xFF151515,
            0xFFFFFFFF,
            0xFF8F8F8F,
            0xFF8A93FF,
            opened::add
        );
        for (ClickableSpan link : rendered.getSpans(0, rendered.length(), ClickableSpan.class)) link.onClick(new View(app));
        assertEquals(List.of("https://alphacompute.ai", "https://status.alphacompute.ai"), opened);
        String text = rendered.toString();
        assertFalse(text.contains("**"));
        assertFalse(text.contains("~~"));
        assertFalse(text.contains("##"));
        assertTrue(text.contains("\u2022 Blue Bottle with pour over and espresso"));
        assertTrue(text.contains("snake_case_id"));
        assertTrue(text.contains("Alpha Plain https://status.alphacompute.ai."));
        assertFalse(text.contains("(https://alphacompute.ai)"));
        assertFalse(text.contains("(http://insecure.test)"));

        StyleSpan[] styleSpans = rendered.getSpans(0, rendered.length(), StyleSpan.class);
        boolean hasBold = false;
        boolean hasItalic = false;
        for (StyleSpan span : styleSpans) {
            if (span.getStyle() == Typeface.BOLD) hasBold = true;
            if (span.getStyle() == Typeface.ITALIC) hasItalic = true;
        }
        assertTrue(hasBold);
        assertTrue(hasItalic);
        assertTrue(rendered.getSpans(0, rendered.length(), TypefaceSpan.class).length >= 2);
        assertEquals(2, rendered.getSpans(0, rendered.length(), UnderlineSpan.class).length);
        assertTrue(rendered.getSpans(0, rendered.length(), StrikethroughSpan.class).length >= 1);

        String plain = AlphaOverlayRichText.toPlainText("**Bold** and *italic* `code`");
        assertEquals("Bold and italic code", plain);
        String spoken = AlphaOverlayRichText.toSpokenText("- **First** item\n[MAPSCARD]{\"kind\":\"locate\",\"query\":\"coffee\",\"prompt\":\"Share location\"}[/MAPSCARD]");
        assertFalse(spoken.contains("MAPSCARD"));
        assertFalse(spoken.contains("*"));
        assertTrue(spoken.contains("First item"));
    }

    // spec/app/assistant/reply.md, "Copy, quote, read aloud, use in email and Talk take the reply's plain words, without its marks"
    @Test
    public void copiedLinksKeepTheirAddressAndSpokenLinksOnlyTheirWords() {
        var linked = AlphaOverlayRichText.parse("[Booking](https://example.com/x_(y)) [Mail](http://a.test) "
            + "https://docs.python.org/3/library/__future__.html https://example.com/_a_/b. [https://a.test](https://a.test)", false);
        assertEquals("Booking (https://example.com/x_(y)) Mail https://docs.python.org/3/library/__future__.html "
            + "https://example.com/_a_/b. https://a.test", linked.plainText());
        assertEquals("Booking Mail https://docs.python.org/3/library/__future__.html https://example.com/_a_/b. https://a.test",
            linked.spokenText());
    }

    // spec/app/assistant/reply.md, "A recognized tool block outside a fence becomes its card; inside a fence every line stays code"
    // spec/app/assistant/reply.md, "The agent's turn tag is never drawn, copied, quoted, emailed or spoken, and a reply still being written holds back what may become one"
    @Test
    public void wordsAroundTagsCallsAndInlineCodeAreKept() {
        for (var reply : List.of(
            List.of("Sure, [answer] it is at noon. [promise]\nDone <answer>soon", "Sure, it is at noon.\nDone soon"),
            List.of("[answer] Say `a [answer] b` now [promise]", "Say a [answer] b now"),
            List.of("Write `<tool_call>` to open and `</tool_call>` to close.", "Write <tool_call> to open and </tool_call> to close."),
            List.of("A form is ``[FORM]`` and ends with ``[/FORM]`` here", "A form is [FORM] and ends with [/FORM] here"),
            List.of("Say `<tool_call>`. <tool_call>{\"name\":\"x\"}</tool_call>Done.", "Say <tool_call>. Done."),
            List.of("Done.\n<tool_call>\n{\"name\":\"x\"}\n</tool_call>", "Done.")
        )) {
            for (boolean streaming : List.of(false, true)) {
                var parsed = AlphaOverlayRichText.parse(reply.get(0), streaming);
                assertEquals(reply.get(1), parsed.plainText());
                assertEquals(reply.get(1), parsed.spokenText());
                assertEquals(reply.get(1), drawn(parsed.displayMarkdown()));
            }
        }
    }

    // spec/app/assistant/reply.md, "Story: Read a reply with its cards"
    @Test
    public void shownAndCopiedRepliesKeepTheirParagraphsAndTheirCodeAsWritten() {
        String code = "\n  def a():\n    pass\n\n\n  def b():";
        String words = "First paragraph.\n\nSecond paragraph.\n\n" + code + "\n\nLast.";
        var parsed = AlphaOverlayRichText.parse("First paragraph.\n\n\n\nSecond paragraph.\n\n```python\n" + code + "\n```\n\nLast.", false);
        assertEquals(words, parsed.plainText());
        assertEquals(words, drawn(parsed.displayMarkdown()));
        var command = AlphaOverlayRichText.parse("Run this:\n```npm install```\nThen **restart**.\n[MAPSCARD]{\"kind\":\"locate\",\"query\":\"coffee\"}[/MAPSCARD]", false);
        assertEquals("Run this:\nnpm install\nThen restart.", command.plainText());
        assertEquals(1, command.cards().size());
    }

    private static String drawn(String markdown) {
        return AlphaOverlayRichText.formatMarkdown(markdown, 0, 0, 0, 0, href -> {}).toString();
    }

    // spec/app/maps/index.md, "Story: Let the agent help with Maps"
    @Test
    public void repeatedPlacesKeepOneAnchoredActionAndLeaveOtherResultsAlone() {
        String card = """
            [MAPSCARD]
            {"kind":"places","query":"coffee","near":{"name":"Ferry Building","latitude":37.7955,"longitude":-122.3937},"places":[
              {"name":"Harbor","formattedAddress":"1, Ferry Building, Shop 46, San Francisco, CA 94111, USA"},
              {"name":"Harbor","formattedAddress":"1, Ferry Building, Shop 46, San Francisco, CA 94111, USA"},
              {"name":"Market","formattedAddress":"Market, 5 Embarcadero Ctr, San Francisco, CA 94111, USA"},
              {"name":"Cafe","formattedAddress":"Cafe"},{"name":"Fourth"},{"name":"Fifth"},{"name":"Sixth"}],
              "attribution":"Google Maps"}
            [/MAPSCARD]
            """;
        for (boolean live : List.of(true, false)) {
            var parsed = AlphaOverlayRichText.parse("Two options.\n" + card + card, live);
            assertEquals("Two options.", parsed.displayMarkdown());
            assertEquals(1, parsed.cards().size());
            var result = parsed.cards().get(0);
            assertEquals(List.of("Harbor · 1 Ferry Building, Shop 46", "Market · 5 Embarcadero Ctr", "Cafe", "Fourth", "Fifth"), result.lines());
            assertEquals("Google Maps", result.attribution());
            assertEquals("geo:37.795500,-122.393700?q=coffee", AlphaOverlayRichText.buildOpenMapsIntent(result).getDataString());
        }
        String reordered = """
            [MAPSCARD]{"kind":"places","query":"coffee","places":[
              {"name":"Harbor","address":"1 Pier St"},{"address":"1 Pier St","name":"Harbor"}]}[/MAPSCARD]
            [MAPSCARD]{"query":"coffee","kind":"places","places":[
              {"address":"1 Pier St","name":"Harbor"},{"name":"Harbor","address":"1 Pier St"}]}[/MAPSCARD]
            """;
        var combined = AlphaOverlayRichText.parse(reordered, false).cards();
        assertEquals(1, combined.size());
        assertEquals(List.of("Harbor · 1 Pier St"), combined.get(0).lines());
        for (String other : List.of(card.replace("Sixth", "Another"), card.replace("37.7955", "37.82"),
                card.replace("Google Maps", "Other source"), card.replace("coffee", "tea"),
                "[MAPSCARD]{\"kind\":\"place\",\"place\":{\"name\":\"Ferry Building\"}}[/MAPSCARD]",
                "[MAPSCARD]{\"kind\":\"route\",\"destination\":{\"name\":\"Ferry Building\"}}[/MAPSCARD]")) {
            assertEquals(2, AlphaOverlayRichText.parse(card + other + "\n" + card, false).cards().size());
        }
        assertEquals(1, AlphaOverlayRichText.parse(card + card.replace("[/MAPSCARD]", ""), false).cards().size());
        String question = "[CHOICE:maps-share id=pick]\nyes=Share\nno=Decline\n[/CHOICE]\n";
        var mixed = AlphaOverlayRichText.parse(card + question + card, false);
        assertEquals(1, mixed.cards().size());
        assertEquals(1, mixed.choices().size());
        assertEquals("maps-share/pick", mixed.choices().get(0).question());
        assertTrue(AlphaOverlayRichText.parse(card + question + card + question, false).choices().isEmpty());
    }

    @Test
    public void overlayControllerRendersMapsCardFormattedMarkdownAndLaunchesNativeMaps() {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        ShadowSettings.setCanDrawOverlays(true);
        AlphaFloatingOverlayController controller = AlphaFloatingOverlayController.shared(app);
        try {
            controller.resetCustomPosition();
            controller.attachFallbackService(app);
            drainUi();
            controller.onForegroundWindowChanged("com.android.launcher3", "Launcher", false, false);
            drainUi();

            controller.expandFromAssist("launcher", "Coffee nearby?", false);
            drainUi();
            assertEquals(AlphaFloatingOverlayController.Mode.SHEET, controller.currentMode());
            View root = controller.debugRootView();
            assertNotNull(root);
            View actionBtn = root.findViewById(R.id.alpha_overlay_send);
            LinearLayout messagesList = (LinearLayout) ((ViewGroup) root.findViewById(R.id.alpha_overlay_messages)).getChildAt(0);
            assertNotNull(actionBtn);
            assertNotNull(messagesList);

            controller.chatClientForTest().configureAgentForTest(() -> null, () -> {}, ready -> () -> {}, 15_000L, 200L);
            actionBtn.performClick();
            assertTrue(controller.isTurnInFlight());
            controller.cancelChatClientTurnForTest();

            String rawReply = "Try **Sightglass** for *espresso* nearby. [Its menu](https://example.com/menu)\n\n[MAPSCARD]\n{\"kind\":\"locate\",\"intent\":\"place-near\",\"prompt\":\"Share your location to search coffee nearby.\",\"query\":\"coffee nearby\"}\n[/MAPSCARD]\n[CHOICE:maps-share id=loc1]\nShare my location for this request=Share once\nNo thanks=Not now\n[/CHOICE]";
            controller.onAssistantDelta("Try **Sightglass** for *espresso* nearby.\n[MAPSCARD]\n{\"kind\":\"loc");
            drainUi();

            for (TextView tv : collectTextViews(messagesList)) {
                String shown = tv.getText() == null ? "" : tv.getText().toString();
                assertFalse(shown.contains("[MAPSCARD]"));
                assertFalse(shown.contains("{\"kind\""));
            }

            controller.onAssistantDone(rawReply, false);
            drainUi();

            boolean foundStyledBubble = false;
            boolean foundCardTitle = false;
            boolean foundCardPrompt = false;
            TextView assistantBubble = null;
            for (TextView tv : collectTextViews(messagesList)) {
                CharSequence cs = tv.getText();
                String shown = cs == null ? "" : cs.toString();
                assertFalse(shown.contains("[MAPSCARD]"));
                assertFalse(shown.contains("[CHOICE"));
                assertFalse(shown.contains("**"));
                assertFalse(shown.contains("{\"kind\""));
                if (shown.contains("Try Sightglass for espresso nearby.")) {
                    foundStyledBubble = true;
                    assistantBubble = tv;
                    assertTrue(cs instanceof Spanned);
                    StyleSpan[] spans = ((Spanned) cs).getSpans(0, cs.length(), StyleSpan.class);
                    assertTrue(spans.length >= 2);
                }
                if (shown.contains("\"coffee nearby\" near you")) {
                    foundCardTitle = true;
                }
                if (shown.contains("Share your location to search coffee nearby.")) {
                    foundCardPrompt = true;
                }
            }
            assertTrue(foundStyledBubble);
            assertTrue(foundCardTitle);
            assertTrue(foundCardPrompt);

            View shareOnceBtn = findByContentDescription(messagesList, "Share once");
            assertNotNull(shareOnceBtn);

            Object host = org.robolectric.util.ReflectionHelpers.callInstanceMethod(messagesList, "getViewRootImpl");
            org.robolectric.shadows.ShadowViewRootImpl window = org.robolectric.shadow.api.Shadow.extract(host);
            window.callWindowFocusChanged(true);
            drainUi();
            assertTrue(messagesList.hasWindowFocus());
            assistantBubble.performClick();
            drainUi();
            View copyBtn = findByContentDescription(messagesList, "Copy");
            assertNotNull(copyBtn);
            copyBtn.performClick();
            drainUi();
            ClipboardManager clipboard = app.getSystemService(ClipboardManager.class);
            assertNotNull(clipboard);
            assertNotNull(clipboard.getPrimaryClip());
            String copied = clipboard.getPrimaryClip().getItemAt(0).getText().toString();
            assertEquals("Try Sightglass for espresso nearby. Its menu (https://example.com/menu)", copied);
            assertEquals("Copied", copyBtn.getContentDescription());

            View openMapsBtn = findByContentDescription(messagesList, "Open in Maps");
            assertNotNull(openMapsBtn);
            tap(assistantBubble, assistantBubble.getText().toString().indexOf("Try") + 1);
            drainUi();
            assertEquals(null, Shadows.shadowOf(app).getNextStartedActivity());
            tap(assistantBubble, assistantBubble.getText().toString().indexOf("Its menu") + 3);
            drainUi();
            Intent link = Shadows.shadowOf(app).getNextStartedActivity();
            assertEquals(Intent.ACTION_VIEW, link.getAction());
            assertEquals("https://example.com/menu", link.getDataString());
            assertTrue((link.getFlags() & Intent.FLAG_ACTIVITY_NEW_TASK) != 0);

            openMapsBtn.performClick();
            drainUi();

            Intent started = Shadows.shadowOf(app).getNextStartedActivity();
            assertNotNull(started);
            assertEquals(Intent.ACTION_VIEW, started.getAction());
            assertEquals(AlphaOverlayRichText.NATIVE_MAPS_PACKAGE, started.getPackage());
            assertEquals("geo:0,0?q=coffee%20nearby", started.getDataString());
        } finally {
            controller.cancelChatClientTurnForTest();
            controller.chatClientForTest().configureAgentForTest(null, null, null, 15_000L, 200L);
            controller.onAssistantDone("", false);
            controller.collapseToPill();
            controller.resetCustomPosition();
            controller.detachFallbackService(app);
            drainUi();
            ShadowSettings.setCanDrawOverlays(false);
            ShadowChoreographer.reset();
        }
    }
}
