package ai.alphacompute.alphaphone;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Rejoins spoken domains that speech-to-text split across a sentence-like space after the dot
 * (for example, {@code "alphacompute. AI" -> "alphacompute.ai"}, {@code "example. com" -> "example.com"})
 * while leaving ordinary two-sentence prose untouched.
 */
public final class SpokenDomainNormalizer {
    private static final Set<String> UNAMBIGUOUS_TLDS = Set.of(
        "com", "org", "edu", "gov", "mil", "io", "xyz", "gg", "biz"
    );

    private static final Set<String> LOWERCASE_SAFE_TLDS = Set.of(
        "com", "org", "edu", "gov", "mil", "io", "xyz", "gg", "biz",
        "ai", "dev", "co", "uk", "eu", "au", "ca", "de", "fr", "jp", "nl", "ch",
        "tv", "sh", "cc", "fm", "vc", "ly"
    );

    private static final Set<String> ALL_KNOWN_TLDS = Set.of(
        "com", "org", "edu", "gov", "mil", "io", "xyz", "gg", "biz",
        "ai", "dev", "co", "uk", "eu", "au", "ca", "de", "fr", "jp", "nl", "ch",
        "tv", "sh", "cc", "fm", "vc", "ly",
        "net", "app", "me", "fun", "tech", "cloud", "site", "online", "store",
        "live", "news", "bot", "pro", "page", "chat", "link", "so", "to", "in",
        "it", "us", "is", "info", "ac"
    );

    private static final Set<String> SECOND_LEVEL_CC = Set.of(
        "co", "com", "org", "ac", "gov", "net", "edu"
    );

    private static final Set<String> MULTI_LEVEL_CC_TLDS = Set.of(
        "uk", "jp", "au", "nz", "za", "kr", "il", "id", "th", "ca", "de", "fr", "nl", "ch", "eu", "br", "mx", "sg", "hk", "tw"
    );

    private static final Set<String> ABBREVIATIONS = Set.of(
        "mr", "mrs", "ms", "dr", "prof", "st", "jr", "sr", "vs", "etc",
        "e.g", "i.e", "u.s", "u.k", "a.m", "p.m", "no", "fig", "vol",
        "inc", "ltd", "corp", "dept", "est", "approx",
        "jan", "feb", "mar", "apr", "jun", "jul", "aug", "sep", "sept", "oct", "nov", "dec",
        "mon", "tue", "wed", "thu", "fri", "sat", "sun"
    );

    private static final Set<String> PROSE_HOST_STOPWORDS = Set.of(
        "yes", "no", "ok", "okay", "sure", "hello", "hi", "hey", "thanks", "please", "sorry",
        "done", "wait", "stop", "start", "good", "great", "nice", "fine", "right", "true", "false",
        "it", "this", "that", "these", "those", "here", "there", "home", "sleep", "bed", "work",
        "today", "tomorrow", "yesterday", "morning", "afternoon", "evening", "night", "later", "soon",
        "again", "too", "also", "well", "still", "already", "maybe", "actually", "really", "just",
        "only", "very", "much", "more", "less", "most", "best", "first", "last", "next", "back",
        "down", "out", "off", "over", "away", "around", "through", "about", "with", "from", "into",
        "nothing", "something", "everything", "anything", "someone", "everyone", "anyone", "nobody",
        "time", "day", "week", "month", "year", "way", "thing", "things", "place", "people", "person",
        "world", "life", "hand", "part", "case", "point", "fact", "lot", "bit", "kind", "sort", "end",
        "side", "head", "room", "door", "car", "house", "city", "town", "phone", "call", "text",
        "email", "message", "messages", "note", "notes", "file", "files", "page", "site", "web",
        "app", "apps", "link", "report", "meeting", "plan", "list", "task", "order", "item", "data",
        "code", "bug", "bugs", "fix", "test", "build", "run", "check", "help", "open", "close",
        "settings", "maps", "clock", "calendar", "inbox", "contacts", "camera", "browser", "wallet",
        "slack", "telegram", "reminders", "workflows", "mail", "voice", "alpha"
    );

    private static final Set<String> AMBIGUOUS_ENGLISH_TLDS = Set.of(
        "me", "in", "it", "is", "us", "so", "to", "net", "app", "fun", "live", "news", "site", "cloud",
        "tech", "online", "store", "page", "chat", "link", "pro", "bot", "info", "ac"
    );

    private static final Pattern WWW_SPLIT = Pattern.compile(
        "(^|[^A-Za-z0-9._%+-])(https?://)?(www)\\.[ \\t]+([A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?)",
        Pattern.CASE_INSENSITIVE
    );

    private static final Pattern DOMAIN_SPLIT = Pattern.compile(
        "(^|[^A-Za-z0-9._%+-])((?:https?://)?(?:[A-Za-z0-9._%+-]+@)?[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?(?:\\.[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?)*)\\.[ \\t]+([A-Za-z]{2,12})(?=$|[\\s,;:!?.)\\]\"'\\u201d\\u2019/?#])"
    );

    private static final Pattern SCHEME_PREFIX = Pattern.compile("^https?://", Pattern.CASE_INSENSITIVE);
    private static final Pattern DETERMINER_BEFORE = Pattern.compile(
        "\\b(?:the|a|an|my|your|our|their|his|her|its|this|that|these|those|some|any|no|every|each)[ \\t]+$",
        Pattern.CASE_INSENSITIVE
    );
    private static final Pattern DOMAIN_CUE_BEFORE = Pattern.compile(
        "(?:^|[\\s,;(])(?:open(?:[ \\t]+up)?|visit|go[ \\t]+to|head[ \\t]+to|navigate[ \\t]+to|browse(?:[ \\t]+to)?|load|launch|pull[ \\t]+up|bring[ \\t]+up|take[ \\t]+me[ \\t]+to|show[ \\t]+me|check[ \\t]+out|look[ \\t]+up|search(?:[ \\t]+for)?|summarize|(?:web[ \\t]?)?site(?:[ \\t]+is)?|domain(?:[ \\t]+is)?|url(?:[ \\t]+is)?|link(?:[ \\t]+is)?|homepage(?:[ \\t]+is)?)[ \\t]+$",
        Pattern.CASE_INSENSITIVE
    );
    private static final Pattern DOMAIN_CUE_AFTER = Pattern.compile(
        "^[ \\t]+(?:in[ \\t]+(?:(?:the|my|your|this)[ \\t]+)?(?:web[ \\t]+)?browser|in[ \\t]+(?:a[ \\t]+)?(?:new|another)[ \\t]+tab|(?:web[ \\t]?)?site|homepage|home[ \\t]+page|domain|url)\\b",
        Pattern.CASE_INSENSITIVE
    );
    private static final Pattern SENTENCE_PREDICATE_AFTER = Pattern.compile(
        "^[ \\t]+(?:is|are|was|were|will|would|can|could|may|might|must|shall|should|has|have|had|does|do|did|runs?|helps?|helped|makes?|made|works?|worked|found|wrote|said|says|gives?|gave|uses?|used|needs?|needed|takes?|took|looks?|seems?|feels?|keeps?|lets?|shows?|builds?|built|models?|tools?|agents?|systems?|features?|assistants?|exhibits?|research|safety|powered|generated|based|driven|chart|charts|team)\\b",
        Pattern.CASE_INSENSITIVE
    );
    private static final Pattern MULTI_LEVEL_CC_AFTER = Pattern.compile(
        "^\\.[ \\t]+(?:uk|jp|au|nz|za|in|kr|il|id|th)\\b",
        Pattern.CASE_INSENSITIVE
    );
    private static final Pattern URL_PATH_AFTER = Pattern.compile("^/(?:[^\\s]|$)|^[?#][^\\s]");
    private static final Pattern STANDALONE_END = Pattern.compile("^[.,!?]*$");
    private static final Pattern UTTERANCE_END_OR_PLEASE = Pattern.compile(
        "^(?:[.,!?]*$|,?[ \\t]+please[.,!?]*$)",
        Pattern.CASE_INSENSITIVE
    );
    private static final Pattern PURE_DIGITS = Pattern.compile("^\\d+$");
    private static final Pattern VERSION_LABEL = Pattern.compile("^v\\d+$");
    private static final Pattern SENTENCE_START_TITLE = Pattern.compile("^[A-Z][a-z0-9-]+$");

    private SpokenDomainNormalizer() {
    }

    public static String normalize(String text) {
        if (text == null || text.indexOf('.') < 0) return text;
        String current = joinWwwSplit(text);
        for (int pass = 0; pass < 2; pass++) {
            String next = joinOnce(current);
            if (next.equals(current)) break;
            current = next;
        }
        return current;
    }

    private static String joinWwwSplit(String input) {
        Matcher matcher = WWW_SPLIT.matcher(input);
        if (!matcher.find()) return input;
        StringBuilder out = new StringBuilder(input.length());
        int last = 0;
        do {
            out.append(input, last, matcher.start());
            String lead = matcher.group(1);
            String scheme = matcher.group(2);
            String next = matcher.group(4);
            out.append(lead);
            if (scheme != null) out.append(scheme);
            out.append("www.").append(next);
            last = matcher.end();
        } while (matcher.find());
        out.append(input, last, input.length());
        return out.toString();
    }

    private static final class ParsedHost {
        final boolean hasScheme;
        final boolean hasEmail;
        final String bareHost;

        ParsedHost(boolean hasScheme, boolean hasEmail, String bareHost) {
            this.hasScheme = hasScheme;
            this.hasEmail = hasEmail;
            this.bareHost = bareHost;
        }
    }

    private static ParsedHost parseHost(String host) {
        boolean hasScheme = SCHEME_PREFIX.matcher(host).find();
        String withoutScheme = SCHEME_PREFIX.matcher(host).replaceFirst("");
        int atIndex = withoutScheme.indexOf('@');
        boolean hasEmail = atIndex >= 0;
        String bareHost = hasEmail ? withoutScheme.substring(atIndex + 1) : withoutScheme;
        return new ParsedHost(hasScheme, hasEmail, bareHost);
    }

    private static String joinOnce(String input) {
        Matcher matcher = DOMAIN_SPLIT.matcher(input);
        if (!matcher.find()) return input;
        StringBuilder out = new StringBuilder(input.length());
        int last = 0;
        do {
            out.append(input, last, matcher.start());
            String lead = matcher.group(1);
            String host = matcher.group(2);
            String tld = matcher.group(3);
            int hostStart = matcher.start() + lead.length();
            int matchEnd = matcher.end();
            String before = input.substring(0, hostStart);
            String after = input.substring(matchEnd);
            ParsedHost parsed = parseHost(host);
            if (shouldJoinSplitDomain(before, after, parsed, tld)) {
                String joinedHost = formatJoinedHost(host, parsed, before);
                out.append(lead).append(joinedHost).append('.').append(tld.toLowerCase(Locale.ROOT));
            } else {
                out.append(input, matcher.start(), matchEnd);
            }
            last = matchEnd;
        } while (matcher.find());
        out.append(input, last, input.length());
        return out.toString();
    }

    private static String formatJoinedHost(String host, ParsedHost parsed, String before) {
        if (!parsed.hasScheme && !parsed.hasEmail && before.trim().isEmpty()
            && SENTENCE_START_TITLE.matcher(parsed.bareHost).matches()) {
            return host.toLowerCase(Locale.ROOT);
        }
        return host;
    }

    private static boolean shouldJoinSplitDomain(String before, String after, ParsedHost parsed, String tld) {
        String lowerTld = tld.toLowerCase(Locale.ROOT);
        if (!ALL_KNOWN_TLDS.contains(lowerTld)) return false;

        boolean hasScheme = parsed.hasScheme;
        boolean hasEmail = parsed.hasEmail;
        String bareHost = parsed.bareHost;
        String bareLower = bareHost.toLowerCase(Locale.ROOT);
        String[] labels = bareLower.split("\\.", -1);
        for (String label : labels) {
            if (label.isEmpty()) return false;
        }
        String firstLabel = labels[0];
        String lastLabel = labels[labels.length - 1];

        if (!hasScheme && !hasEmail) {
            if (ABBREVIATIONS.contains(bareLower)) return false;
            if (PURE_DIGITS.matcher(lastLabel).matches()) return false;
            if (bareHost.length() == 1 && !bareHost.equals(bareLower)) return false;
        }

        boolean hasMultiLabel = labels.length >= 2 && !VERSION_LABEL.matcher(firstLabel).matches();
        if (hasMultiLabel) {
            for (String label : labels) {
                if (label.length() < 2 || PURE_DIGITS.matcher(label).matches()) {
                    hasMultiLabel = false;
                    break;
                }
            }
        }
        hasMultiLabel = hasMultiLabel && (tld.equals(lowerTld) || "www".equals(firstLabel) || SECOND_LEVEL_CC.contains(lastLabel));
        if (labels.length >= 2 && ALL_KNOWN_TLDS.contains(lastLabel)) {
            boolean validCcPair = SECOND_LEVEL_CC.contains(lastLabel)
                && (MULTI_LEVEL_CC_TLDS.contains(lowerTld) || ("in".equals(lowerTld) && "in".equals(tld)));
            if (!validCcPair) return false;
        }
        boolean hasUrlPath = URL_PATH_AFTER.matcher(after).find();
        boolean hasMultiLevelCc = SECOND_LEVEL_CC.contains(lowerTld) && MULTI_LEVEL_CC_AFTER.matcher(after).find();

        if (hasScheme || hasEmail || hasMultiLabel || hasUrlPath || hasMultiLevelCc) return true;

        if (tld.equals(lowerTld) && LOWERCASE_SAFE_TLDS.contains(lowerTld)) return true;

        boolean precededByDeterminer = DETERMINER_BEFORE.matcher(before).find();
        boolean followedByPredicate = SENTENCE_PREDICATE_AFTER.matcher(after).find();

        if (UNAMBIGUOUS_TLDS.contains(lowerTld)) {
            if (("org".equals(lowerTld) || "io".equals(lowerTld))
                && followedByPredicate
                && (precededByDeterminer || PROSE_HOST_STOPWORDS.contains(bareLower))) {
                return false;
            }
            return true;
        }

        if (precededByDeterminer || PROSE_HOST_STOPWORDS.contains(bareLower) || followedByPredicate) return false;

        boolean isStandalone = before.trim().isEmpty() && STANDALONE_END.matcher(after.trim()).matches();
        boolean isAllCaps = tld.equals(tld.toUpperCase(Locale.ROOT));
        boolean safeWordOrAcronym = !AMBIGUOUS_ENGLISH_TLDS.contains(lowerTld);

        if (isStandalone && (safeWordOrAcronym || isAllCaps)) return true;
        if (safeWordOrAcronym && DOMAIN_CUE_BEFORE.matcher(before).find()) return true;
        if (DOMAIN_CUE_AFTER.matcher(after).find() && (safeWordOrAcronym || tld.equals(lowerTld))) return true;
        if (bareHost.equals(bareLower) && "AI".equals(tld) && UTTERANCE_END_OR_PLEASE.matcher(after).matches()) {
            return true;
        }

        return false;
    }
}
