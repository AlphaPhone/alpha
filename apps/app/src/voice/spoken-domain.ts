// spec/app/voice/index.md, "Story: Hold a spoken conversation"; spec/app/voice/dictation.md, "Story: Dictate instead of typing"

/**
 * Technical TLDs that are never ordinary English sentence-starting words, even when STT
 * capitalizes them after inserting a space following the dot (for example, "example. Com").
 */
const UNAMBIGUOUS_TLDS: ReadonlySet<string> = new Set([
  "com", "org", "edu", "gov", "mil", "io", "xyz", "gg", "biz",
]);

/**
 * Non-word TLDs safe to rejoin whenever STT leaves the TLD strictly lowercase after ". "
 * (for example, "alphacompute. ai", "site. dev", "alpha. co", "bbc. uk").
 */
const LOWERCASE_SAFE_TLDS: ReadonlySet<string> = new Set([
  ...UNAMBIGUOUS_TLDS,
  "ai", "dev", "co", "uk", "eu", "au", "ca", "de", "fr", "jp", "nl", "ch",
  "tv", "sh", "cc", "fm", "vc", "ly",
]);

/**
 * Broader allowlist of common TLDs eligible when anchored by an explicit URL/email/subdomain/path
 * or strong domain-navigation phrasing.
 */
const ALL_KNOWN_TLDS: ReadonlySet<string> = new Set([
  ...LOWERCASE_SAFE_TLDS,
  "net", "app", "me", "fun", "tech", "cloud", "site", "online", "store",
  "live", "news", "bot", "pro", "page", "chat", "link", "so", "to", "in",
  "it", "us", "is", "info", "ac",
]);

/** Common second-level domains in country-code TLDs (for example, "bbc. co. uk"). */
const SECOND_LEVEL_CC: ReadonlySet<string> = new Set(["co", "com", "org", "ac", "gov", "net", "edu"]);

/** Unambiguous country-code suffixes that validly follow a second-level label (for example, ".co.uk", ".com.au"). */
const MULTI_LEVEL_CC_TLDS: ReadonlySet<string> = new Set([
  "uk", "jp", "au", "nz", "za", "kr", "il", "id", "th", "ca", "de", "fr", "nl", "ch", "eu", "br", "mx", "sg", "hk", "tw",
]);

/** Abbreviations whose trailing period must never be joined to a following word. */
const ABBREVIATIONS: ReadonlySet<string> = new Set([
  "mr", "mrs", "ms", "dr", "prof", "st", "jr", "sr", "vs", "etc",
  "e.g", "i.e", "u.s", "u.k", "a.m", "p.m", "no", "fig", "vol",
  "inc", "ltd", "corp", "dept", "est", "approx",
  "jan", "feb", "mar", "apr", "jun", "jul", "aug", "sep", "sept", "oct", "nov", "dec",
  "mon", "tue", "wed", "thu", "fri", "sat", "sun",
]);

/**
 * Common prose words and built-in Alpha app names that frequently end a sentence before a new
 * sentence starting with "AI" or another short word TLD.
 */
const PROSE_HOST_STOPWORDS: ReadonlySet<string> = new Set([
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
  "slack", "telegram", "reminders", "workflows", "mail", "voice", "alpha",
]);

/** TLDs that are common English pronouns/prepositions/verbs and require explicit URL/email/subdomain anchors. */
const AMBIGUOUS_ENGLISH_TLDS: ReadonlySet<string> = new Set([
  "me", "in", "it", "is", "us", "so", "to", "net", "app", "fun", "live", "news", "site", "cloud",
  "tech", "online", "store", "page", "chat", "link", "pro", "bot", "info", "ac",
]);

const WWW_SPLIT = /(^|[^A-Za-z0-9._%+-])(https?:\/\/)?(www)\.[ \t]+([A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?)/gi;

const DOMAIN_SPLIT = /(^|[^A-Za-z0-9._%+-])((?:https?:\/\/)?(?:[A-Za-z0-9._%+-]+@)?[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?(?:\.[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?)*)\.[ \t]+([A-Za-z]{2,12})(?=$|[\s,;:!?.)\]"'\u201d\u2019/?#])/g;

const DETERMINER_BEFORE = /\b(?:the|a|an|my|your|our|their|his|her|its|this|that|these|those|some|any|no|every|each)[ \t]+$/i;

const DOMAIN_CUE_BEFORE = /(?:^|[\s,;(])(?:open(?:[ \t]+up)?|visit|go[ \t]+to|head[ \t]+to|navigate[ \t]+to|browse(?:[ \t]+to)?|load|launch|pull[ \t]+up|bring[ \t]+up|take[ \t]+me[ \t]+to|show[ \t]+me|check[ \t]+out|look[ \t]+up|search(?:[ \t]+for)?|summarize|(?:web[ \t]?)?site(?:[ \t]+is)?|domain(?:[ \t]+is)?|url(?:[ \t]+is)?|link(?:[ \t]+is)?|homepage(?:[ \t]+is)?)[ \t]+$/i;

const DOMAIN_CUE_AFTER = /^[ \t]+(?:in[ \t]+(?:(?:the|my|your|this)[ \t]+)?(?:web[ \t]+)?browser|in[ \t]+(?:a[ \t]+)?(?:new|another)[ \t]+tab|(?:web[ \t]?)?site|homepage|home[ \t]+page|domain|url)\b/i;

const SENTENCE_PREDICATE_AFTER = /^[ \t]+(?:is|are|was|were|will|would|can|could|may|might|must|shall|should|has|have|had|does|do|did|runs?|helps?|helped|makes?|made|works?|worked|found|wrote|said|says|gives?|gave|uses?|used|needs?|needed|takes?|took|looks?|seems?|feels?|keeps?|lets?|shows?|builds?|built|models?|tools?|agents?|systems?|features?|assistants?|exhibits?|research|safety|powered|generated|based|driven|chart|charts|team)\b/i;

const MULTI_LEVEL_CC_AFTER = /^\.[ \t]+(?:uk|jp|au|nz|za|in|kr|il|id|th)\b/i;

const URL_PATH_AFTER = /^\/(?:[^\s]|$)|^[?#][^\s]/;

const STANDALONE_END = /^[.,!?]*$/;

const UTTERANCE_END_OR_PLEASE = /^(?:[.,!?]*$|,?[ \t]+please[.,!?]*$)/i;

const PURE_DIGITS = /^\d+$/;

const VERSION_LABEL = /^v\d+$/;

const SENTENCE_START_TITLE = /^[A-Z][a-z0-9-]+$/;

interface ParsedHost {
  readonly hasScheme: boolean;
  readonly hasEmail: boolean;
  readonly bareHost: string;
}

function parseHost(host: string): ParsedHost {
  const hasScheme = /^https?:\/\//i.test(host);
  const withoutScheme = host.replace(/^https?:\/\//i, "");
  const atIndex = withoutScheme.indexOf("@");
  const hasEmail = atIndex >= 0;
  const bareHost = hasEmail ? withoutScheme.slice(atIndex + 1) : withoutScheme;
  return { hasScheme, hasEmail, bareHost };
}

function formatJoinedHost(host: string, parsed: ParsedHost, before: string): string {
  if (!parsed.hasScheme && !parsed.hasEmail && before.trim() === "" && SENTENCE_START_TITLE.test(parsed.bareHost)) {
    return host.toLowerCase();
  }
  return host;
}

function shouldJoinSplitDomain(
  before: string,
  after: string,
  parsed: ParsedHost,
  tld: string,
): boolean {
  const lowerTld = tld.toLowerCase();
  if (!ALL_KNOWN_TLDS.has(lowerTld)) return false;

  const { hasScheme, hasEmail, bareHost } = parsed;
  const bareLower = bareHost.toLowerCase();
  const labels = bareLower.split(".");
  const firstLabel = labels[0] ?? "";
  const lastLabel = labels[labels.length - 1] ?? "";
  if (labels.some((label) => label.length === 0)) return false;

  if (!hasScheme && !hasEmail) {
    if (ABBREVIATIONS.has(bareLower)) return false;
    if (PURE_DIGITS.test(lastLabel)) return false;
    if (bareHost.length === 1 && bareHost !== bareLower) return false;
  }

  const hasMultiLabel = labels.length >= 2
    && labels.every((label) => label.length >= 2 && !PURE_DIGITS.test(label))
    && !VERSION_LABEL.test(firstLabel)
    && (tld === lowerTld || firstLabel === "www" || SECOND_LEVEL_CC.has(lastLabel));
  if (labels.length >= 2 && ALL_KNOWN_TLDS.has(lastLabel)) {
    const validCcPair = SECOND_LEVEL_CC.has(lastLabel)
      && (MULTI_LEVEL_CC_TLDS.has(lowerTld) || (lowerTld === "in" && tld === "in"));
    if (!validCcPair) return false;
  }
  const hasUrlPath = URL_PATH_AFTER.test(after);
  const hasMultiLevelCc = SECOND_LEVEL_CC.has(lowerTld) && MULTI_LEVEL_CC_AFTER.test(after);

  if (hasScheme || hasEmail || hasMultiLabel || hasUrlPath || hasMultiLevelCc) return true;

  if (tld === lowerTld && LOWERCASE_SAFE_TLDS.has(lowerTld)) return true;

  const precededByDeterminer = DETERMINER_BEFORE.test(before);
  const followedByPredicate = SENTENCE_PREDICATE_AFTER.test(after);

  if (UNAMBIGUOUS_TLDS.has(lowerTld)) {
    if ((lowerTld === "org" || lowerTld === "io") && followedByPredicate && (precededByDeterminer || PROSE_HOST_STOPWORDS.has(bareLower))) {
      return false;
    }
    return true;
  }

  if (precededByDeterminer || PROSE_HOST_STOPWORDS.has(bareLower) || followedByPredicate) return false;

  const isStandalone = before.trim() === "" && STANDALONE_END.test(after.trim());
  const isAllCaps = tld === tld.toUpperCase();
  const safeWordOrAcronym = !AMBIGUOUS_ENGLISH_TLDS.has(lowerTld);

  if (isStandalone && (safeWordOrAcronym || isAllCaps)) return true;
  if (safeWordOrAcronym && DOMAIN_CUE_BEFORE.test(before)) return true;
  if (DOMAIN_CUE_AFTER.test(after) && (safeWordOrAcronym || tld === lowerTld)) return true;
  if (bareHost === bareLower && tld === "AI" && UTTERANCE_END_OR_PLEASE.test(after)) return true;

  return false;
}

function joinOnce(input: string): string {
  return input.replace(DOMAIN_SPLIT, (match, lead: string, host: string, tld: string, offset: number) => {
    const hostStart = offset + lead.length;
    const matchEnd = offset + match.length;
    const before = input.slice(0, hostStart);
    const after = input.slice(matchEnd);
    const parsed = parseHost(host);
    if (!shouldJoinSplitDomain(before, after, parsed, tld)) return match;
    const joinedHost = formatJoinedHost(host, parsed, before);
    return `${lead}${joinedHost}.${tld.toLowerCase()}`;
  });
}

/**
 * Rejoins spoken domains that speech-to-text split across a sentence-like space after the dot
 * (for example, "alphacompute. AI" -> "alphacompute.ai", "example. com" -> "example.com")
 * while leaving ordinary two-sentence prose untouched.
 * @throws {never}
 */
export function normalizeSpokenDomains(text: string): string {
  if (!text.includes(".")) return text;
  let current = text.replace(WWW_SPLIT, (_match, lead: string, scheme: string | undefined, _www: string, next: string) =>
    `${lead}${scheme ?? ""}www.${next}`,
  );
  for (let pass = 0; pass < 2; pass++) {
    const next = joinOnce(current);
    if (next === current) break;
    current = next;
  }
  return current;
}
