// spec/app/slack/index.md, "Story: See what changed in Slack while it is open"; spec/app/slack/index.md, "Story: Know who a message mentions"
import type { SlackConversationView, SlackMessageView, SlackSearchPage } from "@elizaos/plugin-slack-client";
import type { MessageBodyPart, MessageMention } from "@repo/ui";

const QUICK_REACTION_CODES: ReadonlyMap<string, string> = new Map(Object.entries({
  "👍": "+1",
  "❤️": "heart",
  "😂": "joy",
  "🔥": "fire",
  "👀": "eyes",
}));

const SKIN_TONE_MODIFIERS: ReadonlyMap<string, string> = new Map(Object.entries({
  "2": "🏻",
  "3": "🏼",
  "4": "🏽",
  "5": "🏾",
  "6": "🏿",
}));

const TONEABLE_REACTIONS: ReadonlySet<string> = new Set([
  "+1",
  "thumbsup",
  "-1",
  "thumbsdown",
  "clap",
  "pray",
  "raised_hands",
  "wave",
  "ok_hand",
  "muscle",
  "point_up",
  "point_right",
  "v",
  "crossed_fingers",
  "raising_hand",
  "shrug",
  "person_shrugging",
  "facepalm",
  "person_facepalming",
]);

const REACTION_GLYPHS: ReadonlyMap<string, string> = new Map(Object.entries({
  "+1": "👍",
  thumbsup: "👍",
  "-1": "👎",
  thumbsdown: "👎",
  clap: "👏",
  pray: "🙏",
  raised_hands: "🙌",
  wave: "👋",
  ok_hand: "👌",
  muscle: "💪",
  point_up: "☝️",
  point_right: "👉",
  handshake: "🤝",
  v: "✌️",
  crossed_fingers: "🤞",
  saluting_face: "🫡",
  raising_hand: "🙋",
  heart: "❤️",
  orange_heart: "🧡",
  yellow_heart: "💛",
  green_heart: "💚",
  blue_heart: "💙",
  purple_heart: "💜",
  black_heart: "🖤",
  broken_heart: "💔",
  sparkling_heart: "💖",
  tada: "🎉",
  confetti_ball: "🎊",
  rocket: "🚀",
  fire: "🔥",
  "100": "💯",
  sparkles: "✨",
  star: "⭐",
  star2: "🌟",
  zap: "⚡",
  trophy: "🏆",
  first_place_medal: "🥇",
  crown: "👑",
  gem: "💎",
  joy: "😂",
  rofl: "🤣",
  rolling_on_the_floor_laughing: "🤣",
  smile: "😄",
  grinning: "😀",
  smiley: "😃",
  grin: "😁",
  sweat_smile: "😅",
  blush: "😊",
  slightly_smiling_face: "🙂",
  wink: "😉",
  heart_eyes: "😍",
  "star-struck": "🤩",
  star_struck: "🤩",
  sunglasses: "😎",
  thinking_face: "🤔",
  neutral_face: "😐",
  grimacing: "😬",
  rolling_eyes: "🙄",
  face_with_rolling_eyes: "🙄",
  scream: "😱",
  cry: "😢",
  sob: "😭",
  angry: "😠",
  exploding_head: "🤯",
  mind_blown: "🤯",
  melting_face: "🫠",
  partying_face: "🥳",
  upside_down_face: "🙃",
  see_no_evil: "🙈",
  shrug: "🤷",
  person_shrugging: "🤷",
  facepalm: "🤦",
  person_facepalming: "🤦",
  eyes: "👀",
  white_check_mark: "✅",
  heavy_check_mark: "✔️",
  check: "✔️",
  ballot_box_with_check: "☑️",
  x: "❌",
  heavy_multiplication_x: "✖️",
  warning: "⚠️",
  no_entry: "⛔",
  question: "❓",
  exclamation: "❗",
  bulb: "💡",
  pin: "📌",
  pushpin: "📌",
  memo: "📝",
  wrench: "🔧",
  hammer_and_wrench: "🛠️",
  bug: "🐛",
  ship: "🚢",
  package: "📦",
  lock: "🔒",
  key: "🔑",
  bell: "🔔",
  mega: "📣",
  loudspeaker: "📣",
  speech_balloon: "💬",
  calendar: "📅",
  clock: "⏰",
  alarm_clock: "⏰",
  hourglass: "⏳",
  hourglass_flowing_sand: "⏳",
  coffee: "☕",
  pizza: "🍕",
  beers: "🍻",
  checkered_flag: "🏁",
  dart: "🎯",
  chart_with_upwards_trend: "📈",
  link: "🔗",
  paperclip: "📎",
  mag: "🔍",
  plus: "➕",
  heavy_plus_sign: "➕",
}));

const REACTION_LABEL_OVERRIDES: ReadonlyMap<string, string> = new Map(Object.entries({
  "+1": "thumbs up",
  "-1": "thumbs down",
}));

const SLACK_TOKEN = /<([^<>]+)>/gu;
const SLACK_MENTION = /<@([UW][A-Z0-9]+)(?:\|([^<>]*))?>/gu;

/** How a mention reads in plain text: given the member's id and the label Slack wrote with it, if any. */
export type SlackMentionText = (member: string, label: string | undefined) => string;

const systemUsers: ReadonlyMap<string, string> = new Map([
  ["USLACK", "Slack"],
  ["USLACKBOT", "Slackbot"],
]);

export function slackMentionLabel(member: string, label: string | undefined): string | undefined {
  return label || systemUsers.get(member);
}

export function slackSender({ user, userName }: Pick<SlackMessageView, "user" | "userName">): string {
  return userName === user || userName === "" ? systemUsers.get(user) ?? userName : userName;
}

const labelOrMember: SlackMentionText = (member, label) => slackMentionLabel(member, label) ?? "member";

/** A Slack message as text between the members it mentions, each with the label Slack wrote for it. */
export type SlackTextPart =
  | { readonly kind: "text"; readonly text: string }
  | { readonly kind: "mention"; readonly member: string; readonly label: string | undefined; readonly token: string };

function splitSkinTone(name: string): { readonly base: string; readonly tone: string | undefined } {
  const parts = name.split("::skin-tone-");
  return { base: parts[0] ?? name, tone: parts[1] };
}

/** Converts a quick-reaction emoji glyph or Slack reaction shortcode into the wire shortcode Slack expects. */
export function slackReactionCode(input: string): string {
  return QUICK_REACTION_CODES.get(input) ?? input;
}

/** Renders a Slack reaction shortcode (including `::skin-tone-N` suffixes) as a Unicode emoji glyph when known. */
export function slackReactionGlyph(name: string): string {
  const { base, tone } = splitSkinTone(name);
  const glyph = REACTION_GLYPHS.get(base);
  if (glyph === undefined) return `:${base}:`;
  const modifier = tone !== undefined && TONEABLE_REACTIONS.has(base) ? SKIN_TONE_MODIFIERS.get(tone) : undefined;
  if (modifier === undefined) return glyph;
  return `${glyph.replace(/\uFE0F$/u, "")}${modifier}`;
}

/** Returns a human-readable accessible label for a Slack reaction shortcode. */
export function slackReactionLabel(name: string): string {
  const { base } = splitSkinTone(name);
  return REACTION_LABEL_OVERRIDES.get(base) ?? base.replaceAll("_", " ").replaceAll("-", " ");
}

function decodeSlackEntities(text: string): string {
  return text.replace(/&(lt|gt|amp);/g, (_match, entity: string) => (entity === "lt" ? "<" : entity === "gt" ? ">" : "&"));
}

function normalizeUrlForCompare(value: string): string {
  return value.replace(/^https?:\/\//iu, "").replace(/\/+$/u, "").toLowerCase();
}

function formatSlackToken(token: string, mention: SlackMentionText): string {
  const pipe = token.indexOf("|");
  const target = pipe === -1 ? token : token.slice(0, pipe);
  const label = pipe === -1 ? undefined : token.slice(pipe + 1);
  if (target.startsWith("#")) {
    const channel = label && label !== "" ? label : target.slice(1);
    return `#${channel.replace(/^#+/u, "")}`;
  }
  if (target.startsWith("@")) {
    return `@${mention(target.slice(1), label).replace(/^@+/u, "")}`;
  }
  if (target.startsWith("!")) {
    const directive = target.slice(1);
    if (directive === "here" || directive === "channel" || directive === "everyone") return `@${directive}`;
    if (directive.startsWith("subteam^")) {
      const group = label && label !== "" ? label : directive.slice("subteam^".length);
      return `@${group.replace(/^@+/u, "")}`;
    }
    if (directive.startsWith("date^")) return label && label !== "" ? label : directive;
    return label && label !== "" ? label : `@${directive}`;
  }
  if (target.startsWith("mailto:")) {
    const address = target.slice("mailto:".length);
    if (!label || label === "" || label.toLowerCase() === address.toLowerCase()) return address;
    return `${label} (${address})`;
  }
  if (target.startsWith("tel:")) {
    const phone = target.slice("tel:".length);
    return label && label !== "" ? label : phone;
  }
  if (/^https?:\/\//iu.test(target)) {
    if (!label || label === "" || normalizeUrlForCompare(label) === normalizeUrlForCompare(target)) return target;
    return `${label} (${target})`;
  }
  return label && label !== "" ? label : token;
}

/**
 * Unwraps Slack mrkdwn tokens (`<url|label>`, `<#C|name>`, `<@U|name>`, `<!here>`, `<mailto:...>`) and decodes
 * Slack HTML entities (`&lt;`, `&gt;`, `&amp;`) into clean display text compatible with `MessageItem` linkification.
 */
export function formatSlackText(text: string, mention: SlackMentionText = labelOrMember): string {
  if (text === "") return "";
  const unwrapped = text.replace(SLACK_TOKEN, (_whole, token: string) => formatSlackToken(token, mention));
  return decodeSlackEntities(unwrapped);
}

/** The members a Slack message mentions, by id, each once. */
export function slackMentionedMembers(text: string): readonly string[] {
  return [...new Set(Array.from(text.matchAll(SLACK_MENTION), (hit) => hit[1] ?? ""))].filter((member) => member !== "");
}

/** Collects every Slack member id mentioned across plain text, Block Kit sections/context, and attachments. */
export function slackMessageMentionedMembers(message: SlackMessageView): readonly string[] {
  const chunks: string[] = [message.text];
  for (const block of message.blocks ?? []) {
    if (block.type === "section") {
      if (block.text !== undefined) chunks.push(block.text);
      for (const field of block.fields ?? []) chunks.push(field);
    } else if (block.type === "context") {
      for (const element of block.elements) {
        if (element.type === "text") chunks.push(element.text);
      }
    }
  }
  for (const attachment of message.attachments ?? []) {
    if (attachment.pretext !== undefined) chunks.push(attachment.pretext);
    if (attachment.text !== undefined) chunks.push(attachment.text);
    for (const field of attachment.fields ?? []) {
      if (field.value !== undefined) chunks.push(field.value);
    }
  }
  return [...new Set(chunks.flatMap((chunk) => slackMentionedMembers(chunk)))];
}

/** Returns a validated HTTPS URL without embedded userinfo credentials, or undefined when unsafe. */
export function safeSlackHttpsUrl(raw: string | undefined): string | undefined {
  if (raw === undefined) return undefined;
  const trimmed = raw.trim();
  if (trimmed === "") return undefined;
  const parsed = URL.parse(trimmed);
  if (parsed === null || parsed.protocol !== "https:" || parsed.hostname === "") return undefined;
  if (parsed.username !== "" || parsed.password !== "") return undefined;
  return parsed.href;
}

/** Renders a Slack user status emoji (shortcode `:name:` or raw Unicode) for display. */
export function formatSlackStatusEmoji(emoji: string | undefined): string | undefined {
  if (emoji === undefined) return undefined;
  const trimmed = emoji.trim();
  if (trimmed === "") return undefined;
  if (trimmed.startsWith(":") && trimmed.endsWith(":") && trimmed.length > 2) {
    return slackReactionGlyph(trimmed.slice(1, -1));
  }
  return trimmed;
}

/** Parses a leading single-segment `/command [text]` composer entry, leaving paths like `/usr/bin` untouched. */
export function parseSlackSlashCommand(input: string): { readonly command: string; readonly text: string } | undefined {
  const trimmed = input.trim();
  const hit = /^\/([a-z][a-z0-9_-]*)(?:\s+([\s\S]*))?$/iu.exec(trimmed);
  if (hit === null || hit[1] === undefined) return undefined;
  return { command: hit[1].toLowerCase(), text: (hit[2] ?? "").trim() };
}

/** Plain-text summary for copying or action-sheet excerpts across plain text, blocks, attachments, and files. */
export function slackMessageSummary(message: SlackMessageView, mention: SlackMentionText = labelOrMember): string {
  const primary = formatSlackText(message.text, mention).trim();
  if (primary !== "") return primary;
  for (const block of message.blocks ?? []) {
    if (block.type === "header" && block.text.trim() !== "") return block.text.trim();
    if (block.type === "section" && block.text !== undefined && block.text.trim() !== "") {
      return formatSlackText(block.text, mention).trim();
    }
    if (block.type === "image" && (block.title ?? block.altText).trim() !== "") {
      return (block.title ?? block.altText).trim();
    }
  }
  for (const attachment of message.attachments ?? []) {
    const candidate = attachment.title ?? attachment.text ?? attachment.fallback;
    if (candidate !== undefined && candidate.trim() !== "") return formatSlackText(candidate, mention).trim();
  }
  const firstFile = message.files?.[0];
  if (firstFile !== undefined) return (firstFile.title ?? firstFile.name).trim();
  return "";
}

/** Splits a Slack message at the members it mentions, so each can be drawn as that person rather than as text. */
export function slackTextParts(text: string): readonly SlackTextPart[] {
  const parts: SlackTextPart[] = [];
  let cursor = 0;
  for (const hit of text.matchAll(SLACK_MENTION)) {
    const member = hit[1];
    if (member === undefined) continue;
    if (hit.index > cursor) parts.push({ kind: "text", text: text.slice(cursor, hit.index) });
    parts.push({ kind: "mention", member, label: hit[2] === undefined || hit[2] === "" ? undefined : decodeSlackEntities(hit[2]), token: hit[0] });
    cursor = hit.index + hit[0].length;
  }
  if (cursor < text.length) parts.push({ kind: "text", text: text.slice(cursor) });
  return parts;
}

const SLACK_CODE_FENCE = /```(?:\n)?([\s\S]*?)```/gu;
const SLACK_INLINE_CODE = /`([^`\n]+)`/gu;
const SLACK_INLINE_STYLE = /(^|[\s([{'"-])(\*|_|~)(?=\S)(.+?)(?<=\S)\2(?=$|[\s.,!?;:)\]}'"-])/gu;
const SLACK_QUOTE_PREFIX = /^(?:&gt;|>)[ \t]?(.*)$/u;
const SLACK_URL_OR_TOKEN = /<[^<>]+>|https?:\/\/[^\s<>|]+/gu;

function pushMergedPart(out: MessageBodyPart[], next: MessageBodyPart): void {
  if (typeof next === "string") {
    if (next === "") return;
    const last = out.at(-1);
    if (typeof last === "string") {
      out[out.length - 1] = last + next;
      return;
    }
  }
  out.push(next);
}

function parsePlainMrkdwnText(text: string): readonly MessageBodyPart[] {
  const parts: MessageBodyPart[] = [];
  let cursor = 0;
  for (const hit of text.matchAll(SLACK_INLINE_STYLE)) {
    const index = hit.index;
    const lead = hit[1] ?? "";
    const marker = hit[2];
    const inner = hit[3];
    if (index === undefined || marker === undefined || inner === undefined) continue;
    const matchStart = index + lead.length;
    if (matchStart > cursor) pushMergedPart(parts, text.slice(cursor, matchStart));
    const kind = marker === "*" ? "bold" : marker === "_" ? "italic" : "strike";
    pushMergedPart(parts, { kind, children: parsePlainMrkdwnText(inner) });
    cursor = index + hit[0].length;
  }
  if (cursor < text.length) pushMergedPart(parts, text.slice(cursor));
  return parts;
}

function parseInlineWithoutCode(
  chunk: string,
  resolveMention: (member: string, label: string | undefined) => MessageMention,
): readonly MessageBodyPart[] {
  const out: MessageBodyPart[] = [];
  let cursor = 0;
  for (const hit of chunk.matchAll(SLACK_URL_OR_TOKEN)) {
    const index = hit.index;
    const raw = hit[0];
    if (index === undefined) continue;
    if (index > cursor) {
      const before = decodeSlackEntities(chunk.slice(cursor, index));
      for (const part of parsePlainMrkdwnText(before)) pushMergedPart(out, part);
    }
    if (raw.startsWith("<") && raw.endsWith(">")) {
      const token = raw.slice(1, -1);
      const mentionMatch = /^@([UW][A-Z0-9]+)(?:\|([^<>]*))?$/u.exec(token);
      if (mentionMatch !== null && mentionMatch[1] !== undefined) {
        const label = mentionMatch[2] === undefined || mentionMatch[2] === "" ? undefined : decodeSlackEntities(mentionMatch[2]);
        pushMergedPart(out, resolveMention(mentionMatch[1], label));
      } else {
        pushMergedPart(out, decodeSlackEntities(formatSlackToken(token, labelOrMember)));
      }
    } else {
      pushMergedPart(out, decodeSlackEntities(raw));
    }
    cursor = index + raw.length;
  }
  if (cursor < chunk.length) {
    const rest = decodeSlackEntities(chunk.slice(cursor));
    for (const part of parsePlainMrkdwnText(rest)) pushMergedPart(out, part);
  }
  return out;
}

function parseMrkdwnLine(
  line: string,
  resolveMention: (member: string, label: string | undefined) => MessageMention,
): readonly MessageBodyPart[] {
  const out: MessageBodyPart[] = [];
  let cursor = 0;
  for (const hit of line.matchAll(SLACK_INLINE_CODE)) {
    const index = hit.index;
    const code = hit[1];
    if (index === undefined || code === undefined) continue;
    if (index > cursor) {
      for (const part of parseInlineWithoutCode(line.slice(cursor, index), resolveMention)) pushMergedPart(out, part);
    }
    pushMergedPart(out, { kind: "code", text: decodeSlackEntities(code) });
    cursor = index + hit[0].length;
  }
  if (cursor < line.length) {
    for (const part of parseInlineWithoutCode(line.slice(cursor), resolveMention)) pushMergedPart(out, part);
  }
  return out;
}

function parseMrkdwnSegment(
  segment: string,
  resolveMention: (member: string, label: string | undefined) => MessageMention,
): readonly MessageBodyPart[] {
  const out: MessageBodyPart[] = [];
  const lines = segment.split("\n");
  for (let index = 0; index < lines.length; index += 1) {
    const line = lines[index] ?? "";
    const quoteMatch = SLACK_QUOTE_PREFIX.exec(line);
    if (quoteMatch !== null) {
      pushMergedPart(out, { kind: "quote", children: parseMrkdwnLine(quoteMatch[1] ?? "", resolveMention) });
    } else {
      const parsed = parseMrkdwnLine(line, resolveMention);
      for (const part of parsed) pushMergedPart(out, part);
      const nextIsQuote = index + 1 < lines.length && SLACK_QUOTE_PREFIX.test(lines[index + 1] ?? "");
      if (index + 1 < lines.length && !nextIsQuote) pushMergedPart(out, "\n");
    }
  }
  return out;
}

/**
 * Parses Slack mrkdwn (`*bold*`, `_italic_`, `~strike~`, `` `code` ``, fenced code blocks, `&gt; quotes`, mentions and
 * Slack link tokens) into safe pure-React `MessageBodyPart` nodes without HTML injection. Returns a plain string when
 * no formatting or mention nodes are present so unchanged timeline rows keep referential equality.
 */
export function slackMrkdwnParts(
  text: string,
  resolveMention: (member: string, label: string | undefined) => MessageMention,
): string | readonly MessageBodyPart[] {
  if (text === "") return "";
  const out: MessageBodyPart[] = [];
  let cursor = 0;
  for (const hit of text.matchAll(SLACK_CODE_FENCE)) {
    const index = hit.index;
    const code = hit[1];
    if (index === undefined || code === undefined) continue;
    if (index > cursor) {
      const before = text.slice(cursor, index).replace(/\n$/u, "");
      if (before !== "") {
        for (const part of parseMrkdwnSegment(before, resolveMention)) pushMergedPart(out, part);
      }
    }
    pushMergedPart(out, { kind: "codeblock", text: decodeSlackEntities(code.replace(/\n$/u, "")) });
    cursor = index + hit[0].length;
    if (text[cursor] === "\n") cursor += 1;
  }
  if (cursor < text.length) {
    for (const part of parseMrkdwnSegment(text.slice(cursor), resolveMention)) pushMergedPart(out, part);
  }
  if (out.length === 0) return "";
  if (out.length === 1 && typeof out[0] === "string") return out[0];
  return out;
}

function formatMpdmSlug(value: string): string {
  return value.replace(/^mpdm-/u, "").replace(/-\d+$/u, "").split("--").join(", ");
}

/** Formats a Slack conversation title cleanly, avoiding duplicate `#` prefixes, raw `mpdm-` group slugs, and raw system DM IDs. */
export function formatSlackTitle(conversation: SlackConversationView | undefined): string {
  if (conversation === undefined) return "Conversation";
  if (conversation.kind === "channel" || conversation.kind === "private") return `#${conversation.name.replace(/^#+/u, "")}`;
  if (conversation.kind === "group" && conversation.title.startsWith("mpdm-")) return formatMpdmSlug(conversation.title);
  if (conversation.kind === "direct" && conversation.peer !== undefined) {
    return slackSender({ user: conversation.peer, userName: conversation.title });
  }
  return conversation.title;
}

/** Formats a Slack search match's channel label without prefixing `#` onto direct messages or raw `mpdm-` group slugs. */
export function formatSlackSearchChannel(
  { channel, channelName, user }: SlackSearchPage["matches"][number],
  known: readonly SlackConversationView[],
): string {
  const matched = known.find((conversation) => conversation.id === channel);
  if (matched !== undefined) return formatSlackTitle(matched);
  const cleaned = channelName.replace(/^#+/u, "");
  if (cleaned.startsWith("mpdm-")) return formatMpdmSlug(cleaned);
  if (channel.startsWith("D")) return slackSender({ user, userName: cleaned });
  return `#${cleaned}`;
}
