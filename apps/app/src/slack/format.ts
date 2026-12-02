// spec/app/slack/index.md, "Story: See what changed in Slack while it is open"; spec/app/slack/index.md, "Story: Know who a message mentions"
import type { SlackConversationView } from "@elizaos/plugin-slack-client";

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

const labelOrMember: SlackMentionText = (_member, label) => label !== undefined && label !== "" ? label : "member";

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

function formatMpdmSlug(value: string): string {
  return value.replace(/^mpdm-/u, "").replace(/-\d+$/u, "").split("--").join(", ");
}

/** Formats a Slack conversation title cleanly, avoiding duplicate `#` prefixes and raw `mpdm-` group slugs. */
export function formatSlackTitle(conversation: SlackConversationView | undefined): string {
  if (conversation === undefined) return "Conversation";
  if (conversation.kind === "channel" || conversation.kind === "private") return `#${conversation.name.replace(/^#+/u, "")}`;
  if (conversation.kind === "group" && conversation.title.startsWith("mpdm-")) return formatMpdmSlug(conversation.title);
  return conversation.title;
}

/** Formats a Slack search match's channel label without prefixing `#` onto direct messages or raw `mpdm-` group slugs. */
export function formatSlackSearchChannel(
  channelId: string,
  channelName: string,
  known?: readonly SlackConversationView[],
): string {
  const matched = known?.find((conversation) => conversation.id === channelId);
  if (matched !== undefined) return formatSlackTitle(matched);
  const cleaned = channelName.replace(/^#+/u, "");
  if (cleaned.startsWith("mpdm-")) return formatMpdmSlug(cleaned);
  if (channelId.startsWith("D")) return cleaned;
  return `#${cleaned}`;
}
