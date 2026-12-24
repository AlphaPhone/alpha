package ai.alphacompute.alphaphone.overlay;

import ai.alphacompute.ipc.AlphaIpcContract;
import ai.alphacompute.ipc.PlacePresentation;
import android.content.Intent;
import android.graphics.Typeface;
import android.net.Uri;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.style.BackgroundColorSpan;
import android.text.style.ClickableSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.LeadingMarginSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StrikethroughSpan;
import android.text.style.StyleSpan;
import android.text.style.TypefaceSpan;
import android.text.style.UnderlineSpan;
import android.view.View;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

final class AlphaOverlayRichText {
    static final String NATIVE_MAPS_PACKAGE = "ai.alphacompute.native.maps";

    private static final Pattern FENCE_LINE = Pattern.compile("^[ \\t]{0,3}(`{3,}(?=[^`]*$)|~{3,}).*$");
    private static final Pattern TURN_TAG = Pattern.compile("(?:\\[(?:answer|promise)\\](?!\\()|<(?:answer|promise)>)[ \\t]*");
    private static final Pattern TURN_TAGS_AT_LINE_END = Pattern.compile("[ \\t]*(?:" + TURN_TAG + ")+$");
    private static final Pattern STREAMING_TURN_TAG_TAIL = Pattern.compile("(?:[\\[<](?:a(?:n(?:s(?:w(?:e(?:r)?)?)?)?)?|p(?:r(?:o(?:m(?:i(?:s(?:e)?)?)?)?)?)?)?|\\[(?:answer|promise)\\])$");
    private static final Pattern INLINE_CODE_SPLIT = Pattern.compile("(`+[^`]*`+|`.*$)");
    private static final Pattern TOOL_CALL_BLOCK = Pattern.compile("(?is)<tool_call>.*?</tool_call>|<function=[^>]*>.*?</function>(?:\\s*</tool_call>)?");
    private static final Pattern STRAY_TOOL_CLOSE = Pattern.compile("(?im)^[ \\t]*(?:</function>|</tool_call>)[ \\t]*$");
    private static final Pattern TOOL_CALL_OPEN = Pattern.compile("(?i)<tool_call>|<function=");
    private static final Pattern PARTIAL_TOOL_TAIL = Pattern.compile("(?i)<(?:t(?:o(?:o(?:l(?:_(?:c(?:a(?:l(?:l)?)?)?)?)?)?)?)?|f(?:u(?:n(?:c(?:t(?:i(?:o(?:n)?)?)?)?)?)?)?)?$");
    private static final Pattern FORM_BLOCK = Pattern.compile("(?is)\\[\\s*FORM\\s*\\].*?\\[\\s*/\\s*FORM\\s*\\]");
    private static final Pattern FORM_OPEN = Pattern.compile("(?i)\\[\\s*FORM\\s*\\]");
    private static final Pattern CHOICE_BLOCK = Pattern.compile(
        "(?ims)^[ \\t]*\\[CHOICE(?::([A-Za-z0-9._:-]{1,160}))?(?:[ \\t]+id=([A-Za-z0-9._:-]{1,128}))?"
            + "(?:[ \\t]+allow_custom)?[ \\t]*\\][ \\t]*\\n(.*?)^[ \\t]*\\[/CHOICE\\][ \\t]*$");
    private static final Pattern CHOICE_OPEN = Pattern.compile("(?im)^[ \\t]*\\[CHOICE(?:[: \\t][^\\]\\n]*)?\\]");
    private static final Pattern CHOICE_OPTION_LINE = Pattern.compile("^([^=\\r\\n]{1,500})=([^=\\r\\n]{1,80})$");
    private static final Pattern CARD_OPEN = Pattern.compile("\\[\\s*([A-Za-z][A-Za-z0-9_]*CARD)\\s*\\]");
    private static final Pattern PARTIAL_CARD_TAIL = Pattern.compile("\\[\\s*[A-Za-z0-9_:\\-= ]{0,48}$");
    private static final Pattern HEADING_LINE = Pattern.compile("^ {0,3}#{1,6}(?:[ \\t]+(.*?))?(?:[ \\t]+#+)?[ \\t]*$");
    private static final Pattern UNORDERED_LIST_LINE = Pattern.compile("^ {0,3}[-*+][ \\t]+(.*)$");
    private static final Pattern ORDERED_LIST_LINE = Pattern.compile("^ {0,3}(\\d{1,9})[.)][ \\t]+(.*)$");
    private static final Pattern QUOTE_LINE = Pattern.compile("^ {0,3}>[ \\t]?(.*)$");
    private static final Pattern RULE_LINE = Pattern.compile("^ {0,3}([-*_])(?:[ \\t]*\\1){2,}[ \\t]*$");
    private static final Pattern INLINE_LINK = Pattern.compile("^\\[([^\\]\\n]+)\\]\\(([^\\s()]+(?:\\([^\\s()]*\\)[^\\s()]*)*)\\)");
    private static final Pattern BARE_HTTPS_LINK = Pattern.compile("^https://[^\\s<>()\\[\\]]+(?:\\([^\\s<>()]*\\)[^\\s<>()\\[\\]]*)*");

    private static final int MAX_INLINE_DEPTH = 8;

    private AlphaOverlayRichText() {}

    record CardSpec(
        String tagName,
        String kind,
        String title,
        List<String> lines,
        String attribution,
        String actionLabel,
        String mapsQuery,
        Double latitude,
        Double longitude,
        boolean isNavigation,
        String webUri
    ) {
        boolean isMapsCard() {
            return "MAPSCARD".equalsIgnoreCase(tagName);
        }
    }

    record ChoiceOption(String value, String label) {}

    record ShareChoice(String id, String question, List<ChoiceOption> options) {}

    record ParsedReply(
        String displayMarkdown,
        String plainText,
        String spokenText,
        List<CardSpec> cards,
        List<ShareChoice> choices
    ) {}

    static ParsedReply parse(String rawText, boolean streaming) {
        if (rawText == null || rawText.isEmpty()) {
            return new ParsedReply("", "", "", List.of(), List.of());
        }
        List<CardSpec> cards = new ArrayList<>();
        Set<Map<String, Object>> placeResults = new HashSet<>();
        Map<String, ShareChoice> choices = new LinkedHashMap<>();
        StringBuilder proseOut = new StringBuilder(rawText.length());
        String[] rawLines = rawText.split("\n", -1);
        List<String> outsideLines = new ArrayList<>();
        String openFenceMarker = null;

        for (int i = 0; i < rawLines.length; i++) {
            String line = rawLines[i].endsWith("\r")
                ? rawLines[i].substring(0, rawLines[i].length() - 1)
                : rawLines[i];
            String fence = extractFenceMarker(line);
            if (openFenceMarker == null) {
                if (fence != null) {
                    if (!outsideLines.isEmpty()) {
                        appendProcessedProse(String.join("\n", outsideLines), streaming && i == rawLines.length - 1, proseOut, cards, choices, placeResults);
                        outsideLines.clear();
                    }
                    openFenceMarker = fence;
                    proseOut.append(line).append('\n');
                } else {
                    outsideLines.add(line);
                }
            } else {
                proseOut.append(line).append('\n');
                if (closesFence(line, openFenceMarker)) {
                    openFenceMarker = null;
                }
            }
        }

        if (!outsideLines.isEmpty()) {
            appendProcessedProse(String.join("\n", outsideLines), streaming, proseOut, cards, choices, placeResults);
        }

        choices.values().removeIf(java.util.Objects::isNull);
        String displayMarkdown = normalizeBlankLines(proseOut.toString());
        String plainText = stripMarkdownToPlainText(displayMarkdown, false);
        String spokenText = stripMarkdownToPlainText(displayMarkdown, true);
        if (spokenText.isEmpty() && !cards.isEmpty()) {
            spokenText = buildCardsSpokenFallback(cards);
        }
        return new ParsedReply(
            displayMarkdown,
            plainText,
            spokenText,
            Collections.unmodifiableList(cards),
            List.copyOf(choices.values())
        );
    }

    static String toPlainText(String rawText) {
        return parse(rawText, false).plainText();
    }

    static String toSpokenText(String rawText) {
        return parse(rawText, false).spokenText();
    }

    static Intent buildOpenMapsIntent(CardSpec card) {
        Intent intent = new Intent(Intent.ACTION_VIEW, buildMapsUri(card));
        intent.setPackage(NATIVE_MAPS_PACKAGE);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return intent;
    }

    static Intent buildOpenMapsFallbackIntent(CardSpec card) {
        Intent intent = new Intent(Intent.ACTION_VIEW, buildMapsUri(card));
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return intent;
    }

    static Uri buildMapsUri(CardSpec card) {
        if (card == null) {
            return Uri.parse("geo:0,0");
        }
        String query = card.mapsQuery() == null ? "" : card.mapsQuery().trim();
        if (card.isNavigation() && !query.isEmpty()) {
            return Uri.parse("google.navigation:q=" + Uri.encode(query));
        }
        if (card.latitude() != null && card.longitude() != null) {
            String coords = String.format(Locale.US, "%.6f,%.6f", card.latitude(), card.longitude());
            if ("places".equals(card.kind()) && !query.isEmpty()) {
                return Uri.parse("geo:" + coords + "?q=" + Uri.encode(query));
            }
            if (!query.isEmpty()) {
                return Uri.parse("geo:" + coords + "?q=" + Uri.encode(coords + "(" + query + ")"));
            }
            if (card.title() != null && !card.title().isBlank()) {
                return Uri.parse("geo:" + coords + "?q=" + Uri.encode(coords + "(" + card.title().trim() + ")"));
            }
            return Uri.parse("geo:" + coords);
        }
        if (!query.isEmpty()) {
            return Uri.parse("geo:0,0?q=" + Uri.encode(query));
        }
        if (card.title() != null && !card.title().isBlank() && !"Location needed".equalsIgnoreCase(card.title().trim())) {
            return Uri.parse("geo:0,0?q=" + Uri.encode(card.title().trim()));
        }
        return Uri.parse("geo:0,0");
    }

    static SpannableStringBuilder formatMarkdown(
        String markdown,
        int codeBgColor,
        int codeTextColor,
        int mutedTextColor,
        int linkColor,
        Consumer<String> openLink
    ) {
        SpannableStringBuilder out = new SpannableStringBuilder();
        if (markdown == null || markdown.isEmpty()) {
            return out;
        }
        String[] lines = markdown.split("\n", -1);
        int i = 0;
        boolean needNewline = false;

        while (i < lines.length) {
            String line = lines[i];
            String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                if (out.length() > 0 && !endsWithDoubleNewline(out)) {
                    out.append('\n');
                    needNewline = true;
                }
                i++;
                continue;
            }

            String fence = extractFenceMarker(line);
            if (fence != null) {
                int from = ++i;
                while (i < lines.length && !closesFence(lines[i], fence)) i++;
                String code = String.join("\n", Arrays.asList(lines).subList(from, i));
                if (i < lines.length) i++;
                if (needNewline && out.length() > 0) out.append('\n');
                int start = out.length();
                out.append(code);
                int end = out.length();
                if (end > start) {
                    out.setSpan(new TypefaceSpan("monospace"), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    out.setSpan(new RelativeSizeSpan(0.90f), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    out.setSpan(new ForegroundColorSpan(codeTextColor), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    out.setSpan(new BackgroundColorSpan(codeBgColor), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    out.setSpan(new LeadingMarginSpan.Standard(16, 16), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
                needNewline = true;
                continue;
            }

            if (RULE_LINE.matcher(line).matches()) {
                if (out.length() > 0 && !endsWithDoubleNewline(out)) {
                    out.append('\n');
                    needNewline = true;
                }
                i++;
                continue;
            }

            if (needNewline && out.length() > 0) {
                out.append('\n');
            }

            Matcher heading = HEADING_LINE.matcher(line);
            if (heading.matches()) {
                String content = heading.group(1) == null ? "" : heading.group(1).trim();
                int start = out.length();
                appendInlineMarkdown(out, content, codeBgColor, codeTextColor, linkColor, openLink, 0);
                int end = out.length();
                if (end > start) {
                    out.setSpan(new StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    out.setSpan(new RelativeSizeSpan(1.08f), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
                needNewline = true;
                i++;
                continue;
            }

            Matcher quote = QUOTE_LINE.matcher(line);
            if (quote.matches()) {
                String content = quote.group(1) == null ? "" : quote.group(1).trim();
                int start = out.length();
                appendInlineMarkdown(out, content, codeBgColor, codeTextColor, linkColor, openLink, 0);
                int end = out.length();
                if (end > start) {
                    out.setSpan(new ForegroundColorSpan(mutedTextColor), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    out.setSpan(new StyleSpan(Typeface.ITALIC), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    out.setSpan(new LeadingMarginSpan.Standard(20, 20), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
                needNewline = true;
                i++;
                continue;
            }

            Matcher bullet = UNORDERED_LIST_LINE.matcher(line);
            if (bullet.matches()) {
                String content = bullet.group(1) == null ? "" : bullet.group(1).trim();
                int start = out.length();
                out.append("\u2022 ");
                appendInlineMarkdown(out, content, codeBgColor, codeTextColor, linkColor, openLink, 0);
                int end = out.length();
                if (end > start) {
                    out.setSpan(new LeadingMarginSpan.Standard(8, 28), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
                needNewline = true;
                i++;
                continue;
            }

            Matcher ordered = ORDERED_LIST_LINE.matcher(line);
            if (ordered.matches()) {
                String number = ordered.group(1) == null ? "1" : ordered.group(1);
                String content = ordered.group(2) == null ? "" : ordered.group(2).trim();
                int start = out.length();
                out.append(number).append(". ");
                appendInlineMarkdown(out, content, codeBgColor, codeTextColor, linkColor, openLink, 0);
                int end = out.length();
                if (end > start) {
                    out.setSpan(new LeadingMarginSpan.Standard(8, 32), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
                needNewline = true;
                i++;
                continue;
            }

            appendInlineMarkdown(out, line, codeBgColor, codeTextColor, linkColor, openLink, 0);
            needNewline = true;
            i++;
        }

        while (out.length() > 0 && out.charAt(out.length() - 1) == '\n') {
            out.delete(out.length() - 1, out.length());
        }
        return out;
    }

    private static void appendProcessedProse(
        String chunk,
        boolean streaming,
        StringBuilder proseOut,
        List<CardSpec> cards,
        Map<String, ShareChoice> choices,
        Set<Map<String, Object>> placeResults
    ) {
        String cleaned = stripTurnTags(chunk, streaming);
        cleaned = stripToolCallsAndMetaBlocks(cleaned, streaming, choices);
        proseOut.append(extractStructuredCards(cleaned, streaming, cards, placeResults)).append('\n');
    }

    private static String stripTurnTags(String text, boolean streaming) {
        String working = streaming ? STREAMING_TURN_TAG_TAIL.matcher(text).replaceFirst("") : text;
        String[] lines = working.split("\n", -1);
        StringBuilder out = new StringBuilder(working.length());
        for (int i = 0; i < lines.length; i++) {
            if (i > 0) out.append('\n');
            String line = lines[i];
            Matcher codeMatcher = INLINE_CODE_SPLIT.matcher(line);
            int lastEnd = 0;
            while (codeMatcher.find()) {
                if (codeMatcher.start() > lastEnd) {
                    out.append(TURN_TAG.matcher(line.substring(lastEnd, codeMatcher.start())).replaceAll(""));
                }
                out.append(codeMatcher.group());
                lastEnd = codeMatcher.end();
            }
            if (lastEnd < line.length()) {
                String tail = TURN_TAGS_AT_LINE_END.matcher(line.substring(lastEnd)).replaceFirst("");
                out.append(TURN_TAG.matcher(tail).replaceAll(""));
            }
        }
        return out.toString();
    }

    // spec/app/assistant/reply.md, "Story: Read a reply with its cards"
    private static ShareChoice parseChoice(String id, String question, String body) {
        if (!body.endsWith("\n")) return null;
        List<ChoiceOption> options = new ArrayList<>();
        var values = new HashSet<String>();
        var labels = new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        for (String line : body.substring(0, body.length() - 1).split("\n", -1)) {
            Matcher option = CHOICE_OPTION_LINE.matcher(line.trim());
            if (!option.matches()) return null;
            String value = option.group(1).trim();
            String label = option.group(2).trim();
            if (AlphaIpcContract.isScreenCommandChoice(value)) return null;
            if (value.isBlank() || label.isBlank() || !values.add(value) || !labels.add(label)) return null;
            options.add(new ChoiceOption(value, label));
        }
        return options.size() < 2 ? null : new ShareChoice(id, question, List.copyOf(options));
    }

    private static String stripToolCallsAndMetaBlocks(String text, boolean streaming, Map<String, ShareChoice> outChoices) {
        String out = STRAY_TOOL_CLOSE.matcher(removeProseBlocks(text, TOOL_CALL_BLOCK)).replaceAll("");
        out = removeProseBlocks(out, FORM_BLOCK);
        Matcher choiceMatcher = CHOICE_BLOCK.matcher(out);
        StringBuilder afterChoices = new StringBuilder(out.length());
        int cursor = 0;
        while (choiceMatcher.find()) {
            afterChoices.append(out, cursor, choiceMatcher.start());
            String scope = choiceMatcher.group(1);
            String id = choiceMatcher.group(2);
            if (id != null) {
                String question = scope == null ? id : scope + "/" + id;
                outChoices.put(question, outChoices.containsKey(question) ? null : parseChoice(id, question, choiceMatcher.group(3)));
            }
            cursor = choiceMatcher.end();
        }
        afterChoices.append(out, cursor, out.length());
        out = afterChoices.toString();
        if (streaming) {
            for (Pattern open : List.of(TOOL_CALL_OPEN, FORM_OPEN, CHOICE_OPEN)) {
                Matcher opened = open.matcher(out);
                if (findInProse(out, opened, 0)) out = out.substring(0, opened.start());
            }
            out = PARTIAL_TOOL_TAIL.matcher(out).replaceFirst("");
        }
        return out;
    }

    private static String removeProseBlocks(String text, Pattern block) {
        StringBuilder kept = new StringBuilder(text.length());
        Matcher matcher = block.matcher(text);
        int cursor = 0;
        while (findInProse(text, matcher, cursor)) {
            kept.append(text, cursor, matcher.start());
            cursor = matcher.end();
        }
        return kept.append(text, cursor, text.length()).toString();
    }

    private static boolean findInProse(String text, Matcher matcher, int from) {
        boolean found = matcher.find(from);
        while (found && isInsideInlineCode(text, matcher.start())) found = matcher.find(matcher.start() + 1);
        return found;
    }

    private static String extractStructuredCards(String text, boolean streaming, List<CardSpec> outCards, Set<Map<String, Object>> placeResults) {
        StringBuilder kept = new StringBuilder(text.length());
        int cursor = 0;
        Matcher openMatcher = CARD_OPEN.matcher(text);

        while (openMatcher.find(cursor)) {
            int openStart = openMatcher.start();
            int openEnd = openMatcher.end();
            String tagName = openMatcher.group(1);
            if (isInsideInlineCode(text, openStart)) {
                kept.append(text, cursor, openEnd);
                cursor = openEnd;
                continue;
            }
            Pattern closePattern = Pattern.compile("\\[\\s*/\\s*" + Pattern.quote(tagName) + "\\s*\\]", Pattern.CASE_INSENSITIVE);
            Matcher closeMatcher = closePattern.matcher(text);
            if (!closeMatcher.find(openEnd)) {
                kept.append(text, cursor, openStart);
                if (streaming) {
                    return kept.toString();
                }
                String remainder = text.substring(openEnd).trim();
                CardSpec recovered = parseCardPayload(tagName, remainder, placeResults);
                if (recovered != null) {
                    outCards.add(recovered);
                } else if (!remainder.startsWith("{")) {
                    kept.append(remainder);
                }
                return kept.toString();
            }
            kept.append(text, cursor, openStart);
            String payload = text.substring(openEnd, closeMatcher.start()).trim();
            CardSpec card = parseCardPayload(tagName, payload, placeResults);
            if (card != null) {
                outCards.add(card);
            } else if (!payload.isEmpty() && !payload.startsWith("{")) {
                kept.append(payload);
            }
            cursor = closeMatcher.end();
        }

        if (cursor < text.length()) {
            String tail = text.substring(cursor);
            if (streaming) {
                Matcher partial = PARTIAL_CARD_TAIL.matcher(tail);
                if (partial.find() && !isInsideInlineCode(tail, partial.start())) {
                    tail = tail.substring(0, partial.start());
                }
            }
            kept.append(tail);
        }
        return kept.toString();
    }

    private static boolean isInsideInlineCode(String text, int index) {
        int lineStart = text.lastIndexOf('\n', index - 1) + 1;
        int lineEnd = text.indexOf('\n', index);
        Matcher code = INLINE_CODE_SPLIT.matcher(text.substring(lineStart, lineEnd < 0 ? text.length() : lineEnd));
        while (code.find()) {
            if (code.start() <= index - lineStart && index - lineStart < code.end()) return true;
        }
        return false;
    }

    private static Map<String, Object> placeFields(JSONObject object) {
        var fields = new LinkedHashMap<String, Object>();
        for (var keys = object.keys(); keys.hasNext();) {
            String key = keys.next();
            fields.put(key, placeValue(object.opt(key)));
        }
        return fields;
    }

    private static Object placeValue(Object value) {
        if (value instanceof JSONObject object) return placeFields(object);
        if (value instanceof JSONArray array) {
            var items = new ArrayList<>(array.length());
            for (int i = 0; i < array.length(); i++) items.add(placeValue(array.opt(i)));
            return items;
        }
        return value;
    }

    private static CardSpec parseCardPayload(String tagName, String payload, Set<Map<String, Object>> placeResults) {
        if (payload == null || payload.isBlank()) return null;
        String trimmed = payload.trim();
        if (!trimmed.startsWith("{")) return null;
        try {
            JSONObject obj = new JSONObject(trimmed);
            if ("MAPSCARD".equalsIgnoreCase(tagName)) {
                String kind = optClean(obj, "kind").toLowerCase(Locale.ROOT);
                if (("place".equals(kind) || "places".equals(kind)) && !placeResults.add(placeFields(obj))) return null;
                return parseMapsCardObject(obj, kind);
            }
            return parseGenericCardObject(tagName, obj);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static CardSpec parseMapsCardObject(JSONObject obj, String kind) {
        String attribution = optClean(obj, "attribution");
        switch (kind) {
            case "place": {
                JSONObject place = obj.optJSONObject("place");
                String name = place != null ? optClean(place, "name") : optClean(obj, "name");
                String address = place != null ? optClean(place, "formattedAddress", "address") : optClean(obj, "formattedAddress", "address");
                String title = !name.isEmpty() ? name : (!address.isEmpty() ? address : "Place");
                List<String> lines = new ArrayList<>();
                if (!address.isEmpty() && !address.equalsIgnoreCase(title)) lines.add(address);
                String query = buildPlaceQuery(name, address);
                Double lat = extractCoord(place != null ? place : obj, "latitude", "lat");
                Double lng = extractCoord(place != null ? place : obj, "longitude", "lng", "lon");
                return new CardSpec("MAPSCARD", "place", title, lines, attribution, "Open in Maps", query, lat, lng, false, "");
            }
            case "places": {
                String query = optClean(obj, "query");
                JSONObject near = obj.optJSONObject("near");
                String nearName = near != null ? optClean(near, "name") : "";
                String title = PlacePresentation.searchTitle(query, nearName);
                List<String> lines = new ArrayList<>();
                JSONArray places = obj.optJSONArray("places");
                Set<Map<String, Object>> seen = new HashSet<>();
                if (places != null) {
                    for (int i = 0; i < places.length() && lines.size() < 5; i++) {
                        JSONObject item = places.optJSONObject(i);
                        String name = optClean(item, "name");
                        if (name.isEmpty() || !seen.add(placeFields(item))) continue;
                        String address = PlacePresentation.shortAddress(name, optClean(item, "formattedAddress", "address"));
                        lines.add(address.isEmpty() ? name : name + " · " + address);
                    }
                }
                Double lat = near != null ? extractCoord(near, "latitude", "lat") : null;
                Double lng = near != null ? extractCoord(near, "longitude", "lng", "lon") : null;
                if (lat == null || lng == null || Math.abs(lat) > 90.0 || Math.abs(lng) > 180.0) {
                    lat = null;
                    lng = null;
                }
                return new CardSpec("MAPSCARD", "places", title, lines, attribution, "Open in Maps", query, lat, lng, false, "");
            }
            case "route": {
                JSONObject origin = obj.optJSONObject("origin");
                JSONObject destination = obj.optJSONObject("destination");
                String originName = origin != null ? optClean(origin, "name") : "";
                String destName = destination != null ? optClean(destination, "name") : optClean(obj, "destinationName");
                String destAddr = destination != null ? optClean(destination, "formattedAddress", "address") : "";
                String title = !destName.isEmpty() ? "Route to " + destName : "Directions";
                List<String> lines = new ArrayList<>();
                if (!originName.isEmpty()) lines.add("From " + originName);
                String mode = formatTravelMode(optClean(obj, "travelMode"));
                String dist = obj.has("distanceMeters") ? formatDistance(obj.optDouble("distanceMeters", -1)) : "";
                String dur = obj.has("durationSeconds") ? formatDuration(obj.optDouble("durationSeconds", -1)) : "";
                StringBuilder summary = new StringBuilder();
                if (!mode.isEmpty()) summary.append(mode);
                if (!dist.isEmpty()) {
                    if (summary.length() > 0) summary.append(" \u2022 ");
                    summary.append(dist);
                }
                if (!dur.isEmpty()) {
                    if (summary.length() > 0) summary.append(" \u2022 ");
                    summary.append(dur);
                }
                if (summary.length() > 0) lines.add(summary.toString());
                JSONArray warnings = obj.optJSONArray("warnings");
                if (warnings != null) {
                    for (int i = 0; i < Math.min(warnings.length(), 3); i++) {
                        String w = warnings.optString(i, "").trim();
                        if (!w.isEmpty()) lines.add(w);
                    }
                }
                String query = buildPlaceQuery(destName, destAddr);
                Double lat = extractCoord(destination, "latitude", "lat");
                Double lng = extractCoord(destination, "longitude", "lng", "lon");
                return new CardSpec("MAPSCARD", "route", title, lines, attribution, "Open in Maps", query, lat, lng, true, "");
            }
            case "handoff": {
                String handoffKind = optClean(obj, "handoffKind").toLowerCase(Locale.ROOT);
                JSONObject place = obj.optJSONObject("place");
                String placeName = place != null ? optClean(place, "name") : optClean(obj, "name");
                String placeAddr = place != null ? optClean(place, "formattedAddress", "address") : "";
                String webUri = optClean(obj, "webUri", "url");
                boolean isShare = "share".equals(handoffKind);
                String title = isShare
                    ? ("Location link" + (placeName.isEmpty() ? "" : " for " + placeName))
                    : ("Directions" + (placeName.isEmpty() ? "" : " to " + placeName));
                List<String> lines = new ArrayList<>();
                if (!placeAddr.isEmpty()) lines.add(placeAddr);
                if (!webUri.isEmpty()) lines.add(webUri);
                String query = buildPlaceQuery(placeName, placeAddr);
                Double lat = extractCoord(place, "latitude", "lat");
                Double lng = extractCoord(place, "longitude", "lng", "lon");
                return new CardSpec("MAPSCARD", "handoff", title, lines, attribution, "Open in Maps", query, lat, lng, !isShare, webUri);
            }
            case "locate": {
                String intent = optClean(obj, "intent").toLowerCase(Locale.ROOT);
                String prompt = optClean(obj, "prompt");
                String query = optClean(obj, "query");
                JSONObject destination = obj.optJSONObject("destination");
                String destName = destination != null ? optClean(destination, "name") : "";
                String destAddr = destination != null ? optClean(destination, "formattedAddress", "address") : "";
                boolean isRoute = "route-origin".equals(intent);
                String title;
                if (isRoute && !destName.isEmpty()) {
                    title = "Directions to " + destName;
                } else if (!query.isEmpty()) {
                    title = isRoute ? "Directions to " + query : "\"" + query + "\" near you";
                } else {
                    title = "Location needed";
                }
                List<String> lines = new ArrayList<>();
                if (!prompt.isEmpty()) lines.add(prompt);
                String openQuery = !query.isEmpty() ? query : buildPlaceQuery(destName, destAddr);
                return new CardSpec("MAPSCARD", "locate", title, lines, attribution, "Open in Maps", openQuery, null, null, isRoute, "");
            }
            default: {
                String query = optClean(obj, "query", "location", "destination");
                String title = optClean(obj, "title", "name");
                if (title.isEmpty()) title = !query.isEmpty() ? query : "Maps";
                List<String> lines = new ArrayList<>();
                String prompt = optClean(obj, "prompt", "subtitle", "address", "formattedAddress", "summary");
                if (!prompt.isEmpty() && !prompt.equalsIgnoreCase(title)) lines.add(prompt);
                Double lat = extractCoord(obj, "latitude", "lat");
                Double lng = extractCoord(obj, "longitude", "lng", "lon");
                return new CardSpec("MAPSCARD", kind.isEmpty() ? "maps" : kind, title, lines, attribution, "Open in Maps", query, lat, lng, false, optClean(obj, "webUri", "url"));
            }
        }
    }

    private static CardSpec parseGenericCardObject(String tagName, JSONObject obj) {
        String title = optClean(obj, "title", "name", "heading", "subject", "label");
        if (title.isEmpty()) {
            title = prettifyCardTag(tagName);
        }
        List<String> lines = new ArrayList<>();
        addIfPresent(lines, optClean(obj, "subtitle"), title);
        addIfPresent(lines, optClean(obj, "prompt"), title);
        addIfPresent(lines, optClean(obj, "summary"), title);
        addIfPresent(lines, optClean(obj, "description"), title);
        addIfPresent(lines, optClean(obj, "address", "formattedAddress", "location"), title);
        addIfPresent(lines, optClean(obj, "message", "body"), title);
        JSONArray rawLines = obj.optJSONArray("lines");
        if (rawLines != null) {
            for (int i = 0; i < Math.min(rawLines.length(), 5); i++) {
                addIfPresent(lines, rawLines.optString(i, "").trim(), title);
            }
        }
        if (lines.isEmpty()) {
            Iterator<String> keys = obj.keys();
            while (keys.hasNext() && lines.size() < 4) {
                String key = keys.next();
                if ("kind".equalsIgnoreCase(key) || "title".equalsIgnoreCase(key) || "name".equalsIgnoreCase(key)) {
                    continue;
                }
                Object value = obj.opt(key);
                if (value instanceof String || value instanceof Number || value instanceof Boolean) {
                    String str = String.valueOf(value).trim();
                    if (!str.isEmpty()) {
                        lines.add(capitalizeWord(key) + ": " + str);
                    }
                }
            }
        }
        String attribution = optClean(obj, "attribution");
        String query = optClean(obj, "query");
        String webUri = optClean(obj, "webUri", "url");
        String actionLabel = optClean(obj, "actionLabel");
        return new CardSpec(
            tagName.toUpperCase(Locale.ROOT),
            optClean(obj, "kind"),
            title,
            lines,
            attribution,
            actionLabel,
            query,
            extractCoord(obj, "latitude", "lat"),
            extractCoord(obj, "longitude", "lng", "lon"),
            false,
            webUri
        );
    }

    private static void appendInlineMarkdown(
        SpannableStringBuilder out,
        String text,
        int codeBgColor,
        int codeTextColor,
        int linkColor,
        Consumer<String> openLink,
        int depth
    ) {
        if (text == null || text.isEmpty()) return;
        if (depth >= MAX_INLINE_DEPTH) {
            out.append(text);
            return;
        }
        int len = text.length();
        int i = 0;
        while (i < len) {
            char ch = text.charAt(i);
            if (ch == '\\' && i + 1 < len && isEscapableAscii(text.charAt(i + 1))) {
                out.append(text.charAt(i + 1));
                i += 2;
                continue;
            }
            if (ch == '`') {
                int tickCount = countRun(text, i, '`');
                String delim = text.substring(i, i + tickCount);
                int close = text.indexOf(delim, i + tickCount);
                if (close > i + tickCount) {
                    String inner = text.substring(i + tickCount, close);
                    if (inner.length() >= 2 && inner.startsWith(" ") && inner.endsWith(" ") && !inner.trim().isEmpty()) {
                        inner = inner.substring(1, inner.length() - 1);
                    }
                    int start = out.length();
                    out.append(inner);
                    int end = out.length();
                    if (end > start) {
                        out.setSpan(new TypefaceSpan("monospace"), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                        out.setSpan(new RelativeSizeSpan(0.92f), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                        out.setSpan(new ForegroundColorSpan(codeTextColor), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                        out.setSpan(new BackgroundColorSpan(codeBgColor), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    }
                    i = close + tickCount;
                    continue;
                }
            }
            if (ch == '[') {
                Matcher linkMatcher = INLINE_LINK.matcher(text.substring(i));
                if (linkMatcher.find()) {
                    String label = linkMatcher.group(1);
                    String href = linkMatcher.group(2);
                    int start = out.length();
                    appendInlineMarkdown(out, label, codeBgColor, codeTextColor, linkColor, openLink, depth + 1);
                    if (out.length() > start && isHttps(href)) markLink(out, start, href, linkColor, openLink);
                    i += linkMatcher.end();
                    continue;
                }
            }
            String bareLink = bareLinkAt(text, i);
            if (bareLink != null) {
                int start = out.length();
                out.append(bareLink);
                markLink(out, start, bareLink, linkColor, openLink);
                i += bareLink.length();
                continue;
            }
            if (ch == '~' && i + 1 < len && text.charAt(i + 1) == '~') {
                int close = findClosingDelimiter(text, i + 2, "~~");
                if (close > i + 2) {
                    int start = out.length();
                    appendInlineMarkdown(out, text.substring(i + 2, close), codeBgColor, codeTextColor, linkColor, openLink, depth + 1);
                    int end = out.length();
                    if (end > start) {
                        out.setSpan(new StrikethroughSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    }
                    i = close + 2;
                    continue;
                }
            }
            if (ch == '*' || ch == '_') {
                int run = countRun(text, i, ch);
                int width = Math.min(run, 3);
                String mark = text.substring(i, i + width);
                char before = i > 0 ? text.charAt(i - 1) : ' ';
                char after = i + width < len ? text.charAt(i + width) : ' ';
                boolean canOpen = run <= 3 && !Character.isWhitespace(after) && (ch == '*' || !Character.isLetterOrDigit(before));
                int close = canOpen ? findClosingDelimiter(text, i + width, mark) : -1;
                if (close > i + width) {
                    int start = out.length();
                    appendInlineMarkdown(out, text.substring(i + width, close), codeBgColor, codeTextColor, linkColor, openLink, depth + 1);
                    int end = out.length();
                    if (end > start) {
                        int style = width == 3 ? Typeface.BOLD_ITALIC : (width == 2 ? Typeface.BOLD : Typeface.ITALIC);
                        out.setSpan(new StyleSpan(style), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    }
                    i = close + width;
                    continue;
                }
            }
            out.append(ch);
            i++;
        }
    }

    private static String stripMarkdownToPlainText(String markdown, boolean spoken) {
        if (markdown == null || markdown.isEmpty()) return "";
        String[] lines = markdown.split("\n", -1);
        List<String> out = new ArrayList<>();
        boolean afterBlank = false;
        int i = 0;
        while (i < lines.length) {
            String line = lines[i];
            if (line.isBlank()) {
                afterBlank = !out.isEmpty();
                i++;
                continue;
            }
            if (RULE_LINE.matcher(line).matches()) {
                i++;
                continue;
            }
            if (afterBlank) out.add("");
            afterBlank = false;
            String fence = extractFenceMarker(line);
            if (fence != null) {
                int from = ++i;
                while (i < lines.length && !closesFence(lines[i], fence)) i++;
                out.addAll(Arrays.asList(lines).subList(from, i));
                if (i < lines.length) i++;
                continue;
            }
            i++;
            Matcher heading = HEADING_LINE.matcher(line);
            if (heading.matches()) {
                out.add(stripInlineToPlain(heading.group(1) == null ? "" : heading.group(1).trim(), spoken, 0));
                continue;
            }
            Matcher quote = QUOTE_LINE.matcher(line);
            if (quote.matches()) {
                out.add(stripInlineToPlain(quote.group(1) == null ? "" : quote.group(1).trim(), spoken, 0));
                continue;
            }
            Matcher bullet = UNORDERED_LIST_LINE.matcher(line);
            if (bullet.matches()) {
                out.add((spoken ? "" : "\u2022 ") + stripInlineToPlain(bullet.group(1) == null ? "" : bullet.group(1).trim(), spoken, 0));
                continue;
            }
            Matcher ordered = ORDERED_LIST_LINE.matcher(line);
            if (ordered.matches()) {
                out.add(ordered.group(1) + ". " + stripInlineToPlain(ordered.group(2) == null ? "" : ordered.group(2).trim(), spoken, 0));
                continue;
            }
            out.add(stripInlineToPlain(line, spoken, 0));
        }
        return String.join("\n", out).stripTrailing();
    }

    private static String stripInlineToPlain(String text, boolean spoken, int depth) {
        if (text == null || text.isEmpty() || depth >= MAX_INLINE_DEPTH) return text == null ? "" : text;
        StringBuilder out = new StringBuilder(text.length());
        int len = text.length();
        int i = 0;
        while (i < len) {
            char ch = text.charAt(i);
            if (ch == '\\' && i + 1 < len && isEscapableAscii(text.charAt(i + 1))) {
                out.append(text.charAt(i + 1));
                i += 2;
                continue;
            }
            if (ch == '`') {
                int tickCount = countRun(text, i, '`');
                String delim = text.substring(i, i + tickCount);
                int close = text.indexOf(delim, i + tickCount);
                if (close > i + tickCount) {
                    out.append(text.substring(i + tickCount, close).trim());
                    i = close + tickCount;
                    continue;
                }
            }
            if (ch == '[') {
                Matcher linkMatcher = INLINE_LINK.matcher(text.substring(i));
                if (linkMatcher.find()) {
                    String label = stripInlineToPlain(linkMatcher.group(1), spoken, depth + 1);
                    String href = linkMatcher.group(2);
                    out.append(label);
                    if (!spoken && !label.equals(href) && isHttps(href)) out.append(" (").append(href).append(')');
                    i += linkMatcher.end();
                    continue;
                }
            }
            String bareLink = bareLinkAt(text, i);
            if (bareLink != null) {
                out.append(bareLink);
                i += bareLink.length();
                continue;
            }
            if (ch == '~' && i + 1 < len && text.charAt(i + 1) == '~') {
                int close = findClosingDelimiter(text, i + 2, "~~");
                if (close > i + 2) {
                    out.append(stripInlineToPlain(text.substring(i + 2, close), spoken, depth + 1));
                    i = close + 2;
                    continue;
                }
            }
            if (ch == '*' || ch == '_') {
                int run = countRun(text, i, ch);
                int width = Math.min(run, 3);
                String mark = text.substring(i, i + width);
                char before = i > 0 ? text.charAt(i - 1) : ' ';
                char after = i + width < len ? text.charAt(i + width) : ' ';
                boolean canOpen = run <= 3 && !Character.isWhitespace(after) && (ch == '*' || !Character.isLetterOrDigit(before));
                int close = canOpen ? findClosingDelimiter(text, i + width, mark) : -1;
                if (close > i + width) {
                    out.append(stripInlineToPlain(text.substring(i + width, close), spoken, depth + 1));
                    i = close + width;
                    continue;
                }
            }
            out.append(ch);
            i++;
        }
        return out.toString();
    }

    private static int findClosingDelimiter(String text, int from, String mark) {
        char ch = mark.charAt(0);
        int markLen = mark.length();
        int len = text.length();
        for (int i = from; i < len; i++) {
            char cur = text.charAt(i);
            if (cur == '`') {
                int tickCount = countRun(text, i, '`');
                int end = text.indexOf(text.substring(i, i + tickCount), i + tickCount);
                if (end > i) i = end + tickCount - 1;
                continue;
            }
            if (cur == '\\') {
                i++;
                continue;
            }
            if (cur != ch) continue;
            int run = countRun(text, i, ch);
            char before = i > 0 ? text.charAt(i - 1) : ' ';
            char after = i + run < len ? text.charAt(i + run) : ' ';
            if (run == markLen && !Character.isWhitespace(before) && (ch != '_' || !Character.isLetterOrDigit(after))) {
                return i;
            }
            i += run - 1;
        }
        return -1;
    }

    private static int countRun(String text, int index, char ch) {
        int count = 0;
        while (index + count < text.length() && text.charAt(index + count) == ch) {
            count++;
        }
        return count;
    }

    private static boolean isEscapableAscii(char ch) {
        return (ch >= '!' && ch <= '/') || (ch >= ':' && ch <= '@') || (ch >= '[' && ch <= '`') || (ch >= '{' && ch <= '~');
    }

    private static boolean isHttps(String href) {
        return href.toLowerCase(Locale.ROOT).startsWith("https://");
    }

    private static String bareLinkAt(String text, int index) {
        if (text.charAt(index) != 'h' || (index > 0 && Character.isLetterOrDigit(text.charAt(index - 1)))) return null;
        Matcher matcher = BARE_HTTPS_LINK.matcher(text.substring(index));
        if (!matcher.find()) return null;
        String found = trimTrailingLinkPunctuation(matcher.group());
        return found.length() > "https://".length() ? found : null;
    }

    private static void markLink(SpannableStringBuilder out, int start, String href, int linkColor, Consumer<String> openLink) {
        int end = out.length();
        for (ClickableSpan inner : out.getSpans(start, end, ClickableSpan.class)) out.removeSpan(inner);
        out.setSpan(new ClickableSpan() {
            @Override public void onClick(View widget) {
                openLink.accept(href);
            }

            @Override public void updateDrawState(TextPaint paint) {}
        }, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        out.setSpan(new ForegroundColorSpan(linkColor), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        out.setSpan(new UnderlineSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    private static String trimTrailingLinkPunctuation(String raw) {
        int end = raw.length();
        while (end > 0) {
            char c = raw.charAt(end - 1);
            if (c == '.' || c == ',' || c == '!' || c == '?' || c == ';' || c == ':' || c == '\'' || c == '"' || c == '*' || c == '_') {
                end--;
            } else {
                break;
            }
        }
        return raw.substring(0, end);
    }

    private static String extractFenceMarker(String line) {
        Matcher m = FENCE_LINE.matcher(line);
        return m.matches() ? m.group(1) : null;
    }

    private static boolean closesFence(String line, String openMarker) {
        String trimmed = line.trim();
        if (trimmed.length() < openMarker.length()) return false;
        char fenceChar = openMarker.charAt(0);
        for (int i = 0; i < trimmed.length(); i++) {
            if (trimmed.charAt(i) != fenceChar) return false;
        }
        return true;
    }

    private static boolean endsWithDoubleNewline(CharSequence seq) {
        int len = seq.length();
        return len >= 2 && seq.charAt(len - 1) == '\n' && seq.charAt(len - 2) == '\n';
    }

    private static String normalizeBlankLines(String text) {
        StringBuilder out = new StringBuilder(text.length());
        String fence = null;
        boolean afterBlank = false;
        for (String line : text.split("\n", -1)) {
            if (fence == null && line.isEmpty()) {
                afterBlank = true;
                continue;
            }
            if (afterBlank) out.append('\n');
            afterBlank = false;
            out.append(line).append('\n');
            if (fence == null) fence = extractFenceMarker(line);
            else if (closesFence(line, fence)) fence = null;
        }
        return out.toString().trim();
    }

    private static String buildCardsSpokenFallback(List<CardSpec> cards) {
        StringBuilder sb = new StringBuilder();
        for (CardSpec card : cards) {
            if (sb.length() > 0) sb.append(". ");
            sb.append(card.title());
            if (!card.lines().isEmpty()) {
                sb.append(". ").append(card.lines().get(0));
            }
        }
        return sb.toString().trim();
    }

    private static String optClean(JSONObject obj, String... keys) {
        if (obj == null) return "";
        for (String key : keys) {
            if (!obj.has(key) || obj.isNull(key)) continue;
            String val = obj.optString(key, "").trim();
            if (!val.isEmpty() && !"null".equalsIgnoreCase(val)) return val;
        }
        return "";
    }

    private static Double extractCoord(JSONObject obj, String... keys) {
        if (obj == null) return null;
        for (String key : keys) {
            if (!obj.has(key) || obj.isNull(key)) continue;
            double v = obj.optDouble(key, Double.NaN);
            if (!Double.isNaN(v) && Double.isFinite(v)) return v;
        }
        return null;
    }

    private static String buildPlaceQuery(String name, String address) {
        String cleanName = name == null ? "" : name.trim();
        String cleanAddr = address == null ? "" : address.trim();
        if (cleanName.isEmpty() && cleanAddr.isEmpty()) return "";
        if (cleanAddr.isEmpty()) return cleanName;
        if (cleanName.isEmpty() || cleanAddr.toLowerCase(Locale.ROOT).contains(cleanName.toLowerCase(Locale.ROOT))) {
            return cleanAddr;
        }
        return cleanName + ", " + cleanAddr;
    }

    private static String formatTravelMode(String raw) {
        return switch (raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT)) {
            case "drive", "driving" -> "Drive";
            case "walk", "walking" -> "Walk";
            case "bicycle", "bike", "bicycling" -> "Bike";
            case "transit" -> "Transit";
            default -> raw == null ? "" : capitalizeWord(raw);
        };
    }

    private static String formatDistance(double meters) {
        if (Double.isNaN(meters) || meters < 0) return "";
        if (meters < 1000.0) return Math.round(meters) + " m";
        return String.format(Locale.US, "%.1f km", meters / 1000.0);
    }

    private static String formatDuration(double seconds) {
        if (Double.isNaN(seconds) || seconds < 0) return "";
        long mins = Math.max(1L, Math.round(seconds / 60.0));
        if (mins < 60L) return mins + " min";
        return (mins / 60L) + " h " + (mins % 60L) + " min";
    }

    private static String prettifyCardTag(String tagName) {
        String base = tagName.toUpperCase(Locale.ROOT);
        if (base.endsWith("CARD") && base.length() > 4) {
            base = base.substring(0, base.length() - 4);
        }
        String[] parts = base.split("_+");
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (p.isEmpty()) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(capitalizeWord(p.toLowerCase(Locale.ROOT)));
        }
        return sb.length() == 0 ? "Details" : sb.toString();
    }

    private static String capitalizeWord(String word) {
        if (word == null || word.isEmpty()) return "";
        return Character.toUpperCase(word.charAt(0)) + word.substring(1);
    }

    private static void addIfPresent(List<String> lines, String value, String title) {
        if (value == null || value.isBlank()) return;
        if (value.equalsIgnoreCase(title)) return;
        if (!lines.contains(value)) lines.add(value);
    }
}
