// spec/app/telegram/index.md, "Story: Use my Telegram account on my phone"
import type { TelegramMessage, TelegramMessageMedia } from "@elizaos/plugin-telegram-client";

/** All 18 Telegram rich-text entity types emitted by Stage 3A (`MessageEntity*`). */
export type TelegramEntityType =
  | "bold"
  | "italic"
  | "underline"
  | "strike"
  | "code"
  | "pre"
  | "spoiler"
  | "textUrl"
  | "url"
  | "email"
  | "phone"
  | "mention"
  | "mentionName"
  | "hashtag"
  | "cashtag"
  | "botCommand"
  | "blockquote"
  | "customEmoji";

/** One Telegram rich-text entity using raw UTF-16 code-unit offsets. */
export interface TelegramMessageEntity {
  readonly type: TelegramEntityType;
  readonly offset: number;
  readonly length: number;
  readonly url?: string | undefined;
  readonly language?: string | undefined;
  readonly userId?: number | undefined;
  readonly documentId?: string | undefined;
  readonly collapsed?: boolean | undefined;
}

/** Telegram link preview metadata extracted from `messageMediaWebPage`. */
export interface TelegramWebPage {
  readonly url: string;
  readonly displayUrl?: string | undefined;
  readonly siteName?: string | undefined;
  readonly title?: string | undefined;
  readonly description?: string | undefined;
  readonly photo?: TelegramMessageMedia | undefined;
}

/** One interactive button inside an inline keyboard row. */
export type TelegramInlineButton =
  | { readonly kind: "callback"; readonly text: string; readonly data: string }
  | { readonly kind: "url"; readonly text: string; readonly url: string }
  | { readonly kind: "webApp"; readonly text: string; readonly url: string }
  | { readonly kind: "switchInline"; readonly text: string; readonly query: string; readonly samePeer?: boolean | undefined };

/** Bot reply markup attached to a Telegram message. */
export type TelegramReplyMarkup =
  | { readonly kind: "inline"; readonly rows: readonly (readonly TelegramInlineButton[])[] }
  | {
      readonly kind: "keyboard";
      readonly rows: readonly (readonly string[])[];
      readonly resize?: boolean | undefined;
      readonly singleUse?: boolean | undefined;
      readonly selective?: boolean | undefined;
      readonly placeholder?: string | undefined;
    }
  | { readonly kind: "hide"; readonly selective?: boolean | undefined }
  | {
      readonly kind: "forceReply";
      readonly singleUse?: boolean | undefined;
      readonly selective?: boolean | undefined;
      readonly placeholder?: string | undefined;
    };

/** One slash command advertised by a Telegram bot (`botInfo.commands`). */
export interface TelegramBotCommand {
  readonly command: string;
  readonly description: string;
}

/** Answer returned by `POST /api/telegram/account/bot-callback`. */
export interface TelegramBotCallbackAnswer {
  readonly message?: string | undefined;
  readonly alert: boolean;
  readonly url?: string | undefined;
}

/** Outcome returned by `TelegramDesk.pressBotCallback`. */
export type TelegramBotCallbackOutcome =
  | { readonly ok: true; readonly answer: TelegramBotCallbackAnswer }
  | { readonly ok: false; readonly message: string };

/** Outcome returned by `TelegramDesk.requestWebApp`. */
export type TelegramWebAppOutcome =
  | { readonly ok: true; readonly url: string }
  | { readonly ok: false; readonly message: string };

/** Optional Stage 3A fields attached to a Telegram message. */
export interface TelegramStage3Extras {
  readonly entities?: readonly TelegramMessageEntity[] | undefined;
  readonly webPage?: TelegramWebPage | undefined;
  readonly replyMarkup?: TelegramReplyMarkup | undefined;
}

/** Active composer-level reply markup derived from the newest non-inline bot markup in a chat. */
export type ActiveBotComposerMarkup =
  | {
      readonly messageId: number;
      readonly kind: "keyboard";
      readonly rows: readonly (readonly string[])[];
      readonly singleUse: boolean;
      readonly placeholder?: string | undefined;
    }
  | {
      readonly messageId: number;
      readonly kind: "forceReply";
      readonly singleUse: boolean;
      readonly placeholder?: string | undefined;
    };

const ENTITY_TYPES = new Set<string>([
  "bold", "italic", "underline", "strike", "code", "pre", "spoiler",
  "textUrl", "url", "email", "phone", "mention", "mentionName",
  "hashtag", "cashtag", "botCommand", "blockquote", "customEmoji",
]);

function asRecord(value: unknown): Record<string, unknown> | undefined {
  return typeof value === "object" && value !== null && !Array.isArray(value)
    ? value as Record<string, unknown>
    : undefined;
}

function asNonEmptyString(value: unknown): string | undefined {
  return typeof value === "string" && value !== "" ? value : undefined;
}

function asNonNegativeInt(value: unknown): number | undefined {
  return typeof value === "number" && Number.isSafeInteger(value) && value >= 0 ? value : undefined;
}

function asPositiveInt(value: unknown): number | undefined {
  return typeof value === "number" && Number.isSafeInteger(value) && value > 0 ? value : undefined;
}

function parseSafeUrl(raw: string, allowHttp: boolean): string | undefined {
  const trimmed = raw.trim();
  if (trimmed === "") return undefined;
  const parsed = URL.parse(trimmed);
  if (!parsed || !parsed.hostname || parsed.username !== "" || parsed.password !== "") return undefined;
  if (parsed.protocol !== "https:" && (!allowHttp || parsed.protocol !== "http:")) return undefined;
  return parsed.href;
}

/** Validates and normalizes an external `http://` or `https://` URL, rejecting unsafe schemes and credentials. */
export function parseSafeHttpUrl(raw: string): string | undefined {
  return parseSafeUrl(raw, true);
}

/** Strictly validates an `https://` URL for sandboxed Mini Apps, rejecting `http:`, `javascript:`, `data:`, and `file:`. */
export function parseSafeHttpsUrl(raw: string): string | undefined {
  return parseSafeUrl(raw, false);
}

/** Formats a clean host label for link previews and Mini App headers. */
export function displayHostOf(url: string): string | undefined {
  const parsed = URL.parse(url);
  if (!parsed || !parsed.hostname) return undefined;
  return parsed.hostname.replace(/^www\./iu, "");
}

function parseEntity(raw: unknown): TelegramMessageEntity | undefined {
  const rec = asRecord(raw);
  if (rec === undefined) return undefined;
  const type = typeof rec.type === "string" && ENTITY_TYPES.has(rec.type) ? rec.type as TelegramEntityType : undefined;
  const offset = asNonNegativeInt(rec.offset);
  const length = asPositiveInt(rec.length);
  if (type === undefined || offset === undefined || length === undefined) return undefined;
  const rawUrl = asNonEmptyString(rec.url);
  const safeUrl = rawUrl === undefined ? undefined : parseSafeHttpUrl(rawUrl);
  const language = asNonEmptyString(rec.language);
  const userId = asPositiveInt(rec.userId);
  const documentId = asNonEmptyString(rec.documentId);
  const collapsed = typeof rec.collapsed === "boolean" ? rec.collapsed : undefined;
  return {
    type,
    offset,
    length,
    ...(safeUrl === undefined ? {} : { url: safeUrl }),
    ...(language === undefined ? {} : { language }),
    ...(userId === undefined ? {} : { userId }),
    ...(documentId === undefined ? {} : { documentId }),
    ...(collapsed === undefined ? {} : { collapsed }),
  };
}

function parsePhotoRef(raw: unknown): TelegramMessageMedia | undefined {
  const rec = asRecord(raw);
  if (rec === undefined) return undefined;
  const kind = rec.kind === "photo" || rec.kind === "document" ? rec.kind : undefined;
  const id = asNonEmptyString(rec.id);
  const mime = asNonEmptyString(rec.mime);
  if (kind === undefined || id === undefined || mime === undefined) return undefined;
  const size = asNonNegativeInt(rec.size);
  const width = asNonNegativeInt(rec.width);
  const height = asNonNegativeInt(rec.height);
  const name = asNonEmptyString(rec.name);
  return {
    kind,
    id,
    mime,
    ...(size === undefined ? {} : { size }),
    ...(width === undefined ? {} : { width }),
    ...(height === undefined ? {} : { height }),
    ...(name === undefined ? {} : { name }),
  };
}

function parseWebPage(raw: unknown): TelegramWebPage | undefined {
  const rec = asRecord(raw);
  if (rec === undefined) return undefined;
  const rawUrl = asNonEmptyString(rec.url);
  const url = rawUrl === undefined ? undefined : parseSafeHttpUrl(rawUrl);
  if (url === undefined) return undefined;
  const displayUrl = asNonEmptyString(rec.displayUrl);
  const siteName = asNonEmptyString(rec.siteName);
  const title = asNonEmptyString(rec.title);
  const description = asNonEmptyString(rec.description);
  const photo = parsePhotoRef(rec.photo);
  return {
    url,
    ...(displayUrl === undefined ? {} : { displayUrl }),
    ...(siteName === undefined ? {} : { siteName }),
    ...(title === undefined ? {} : { title }),
    ...(description === undefined ? {} : { description }),
    ...(photo === undefined ? {} : { photo }),
  };
}

function parseInlineButton(raw: unknown): TelegramInlineButton | undefined {
  const rec = asRecord(raw);
  if (rec === undefined) return undefined;
  const text = asNonEmptyString(rec.text);
  if (text === undefined) return undefined;
  if (rec.kind === "callback") {
    const data = asNonEmptyString(rec.data);
    return data === undefined ? undefined : { kind: "callback", text, data };
  }
  if (rec.kind === "url") {
    const rawUrl = asNonEmptyString(rec.url);
    const url = rawUrl === undefined ? undefined : parseSafeHttpUrl(rawUrl);
    return url === undefined ? undefined : { kind: "url", text, url };
  }
  if (rec.kind === "webApp") {
    const rawUrl = asNonEmptyString(rec.url);
    const url = rawUrl === undefined ? undefined : parseSafeHttpsUrl(rawUrl);
    return url === undefined ? undefined : { kind: "webApp", text, url };
  }
  if (rec.kind === "switchInline") {
    const query = typeof rec.query === "string" ? rec.query : "";
    const samePeer = typeof rec.samePeer === "boolean" ? rec.samePeer : undefined;
    return { kind: "switchInline", text, query, ...(samePeer === undefined ? {} : { samePeer }) };
  }
  return undefined;
}

function markupPromptFlags(rec: Record<string, unknown>): {
  readonly singleUse?: boolean;
  readonly selective?: boolean;
  readonly placeholder?: string;
} {
  const placeholder = asNonEmptyString(rec.placeholder);
  return {
    ...(typeof rec.singleUse === "boolean" ? { singleUse: rec.singleUse } : {}),
    ...(typeof rec.selective === "boolean" ? { selective: rec.selective } : {}),
    ...(placeholder === undefined ? {} : { placeholder }),
  };
}

function parseReplyMarkup(raw: unknown): TelegramReplyMarkup | undefined {
  const rec = asRecord(raw);
  if (rec === undefined) return undefined;
  if (rec.kind === "inline") {
    if (!Array.isArray(rec.rows)) return undefined;
    const rows = rec.rows
      .filter(Array.isArray)
      .map((row) => (row as unknown[]).map(parseInlineButton).filter((btn): btn is TelegramInlineButton => btn !== undefined))
      .filter((row) => row.length > 0);
    return rows.length === 0 ? undefined : { kind: "inline", rows };
  }
  if (rec.kind === "keyboard") {
    if (!Array.isArray(rec.rows)) return undefined;
    const rows = rec.rows
      .filter(Array.isArray)
      .map((row) => (row as unknown[]).filter((cell): cell is string => typeof cell === "string" && cell !== ""))
      .filter((row) => row.length > 0);
    if (rows.length === 0) return undefined;
    return {
      kind: "keyboard",
      rows,
      ...(typeof rec.resize === "boolean" ? { resize: rec.resize } : {}),
      ...markupPromptFlags(rec),
    };
  }
  if (rec.kind === "hide") {
    return { kind: "hide", ...(typeof rec.selective === "boolean" ? { selective: rec.selective } : {}) };
  }
  if (rec.kind === "forceReply") {
    return { kind: "forceReply", ...markupPromptFlags(rec) };
  }
  return undefined;
}

/** Parses optional Stage 3A fields (`entities`, `webPage`, `replyMarkup`) from a raw message record. */
export function parseStage3Extras(raw: unknown): TelegramStage3Extras | undefined {
  const rec = asRecord(raw);
  if (rec === undefined) return undefined;
  const entities = Array.isArray(rec.entities)
    ? rec.entities.map(parseEntity).filter((one): one is TelegramMessageEntity => one !== undefined)
    : undefined;
  const webPage = parseWebPage(rec.webPage);
  const replyMarkup = parseReplyMarkup(rec.replyMarkup);
  const keptEntities = entities !== undefined && entities.length > 0 ? entities : undefined;
  if (keptEntities === undefined && webPage === undefined && replyMarkup === undefined) return undefined;
  return {
    ...(keptEntities === undefined ? {} : { entities: keptEntities }),
    ...(webPage === undefined ? {} : { webPage }),
    ...(replyMarkup === undefined ? {} : { replyMarkup }),
  };
}

/**
 * Extracts a `${chat}:${id}` -> `TelegramStage3Extras` map from raw Telegram route replies (`/history`, `/send`,
 * `/edit`, `/forward`) so Stage 3A fields survive even when an older pinned client schema strips excess keys.
 */
export function extractStage3FromRouteReply(body: unknown): Readonly<Record<string, TelegramStage3Extras>> {
  const rec = asRecord(body);
  if (rec === undefined) return {};
  const list: unknown[] = [];
  if (Array.isArray(rec.messages)) {
    for (const item of rec.messages as readonly unknown[]) list.push(item);
  }
  if (rec.message !== undefined) list.push(rec.message);
  if (list.length === 0) return {};
  const out: Record<string, TelegramStage3Extras> = {};
  for (const item of list) {
    const msg = asRecord(item);
    if (msg === undefined) continue;
    const chat = asNonEmptyString(msg.chat);
    const id = asPositiveInt(msg.id);
    if (chat === undefined || id === undefined) continue;
    const extras = parseStage3Extras(msg);
    if (extras !== undefined) out[`${chat}:${id}`] = extras;
  }
  return out;
}

/** Reads Stage 3A extras for a message from either its direct fields or the desk side-table cache. */
export function stage3ExtrasFor(
  message: TelegramMessage,
  sideTable: Readonly<Record<string, TelegramStage3Extras>>,
): TelegramStage3Extras | undefined {
  const direct = parseStage3Extras(message);
  if (direct !== undefined) return direct;
  return sideTable[`${message.chat}:${message.id}`];
}

/** Parses `POST /api/telegram/account/bot-callback` reply JSON with strict URL validation. */
export function parseBotCallbackAnswer(body: unknown): TelegramBotCallbackAnswer | undefined {
  const rec = asRecord(body);
  if (rec === undefined) return undefined;
  const alert = rec.alert === true;
  const message = asNonEmptyString(rec.message);
  const rawUrl = asNonEmptyString(rec.url);
  const url = rawUrl === undefined ? undefined : parseSafeHttpUrl(rawUrl);
  return {
    alert,
    ...(message === undefined ? {} : { message }),
    ...(url === undefined ? {} : { url }),
  };
}

/** Parses `GET /api/telegram/account/bot-commands` reply JSON into normalized command items. */
export function parseBotCommandsReply(body: unknown): readonly TelegramBotCommand[] {
  const rec = asRecord(body);
  if (rec === undefined || !Array.isArray(rec.commands)) return [];
  const seen = new Set<string>();
  const out: TelegramBotCommand[] = [];
  for (const item of rec.commands) {
    const entry = asRecord(item);
    if (entry === undefined) continue;
    const command = typeof entry.command === "string" ? entry.command.trim().replace(/^\/+/u, "") : "";
    if (command === "" || seen.has(command.toLowerCase())) continue;
    seen.add(command.toLowerCase());
    const description = typeof entry.description === "string" ? entry.description.trim() : "";
    out.push({ command, description });
  }
  return out;
}

/** Parses `POST /api/telegram/account/web-app` reply JSON enforcing strict `https://` URLs only. */
export function parseWebAppReply(body: unknown): string | undefined {
  const rec = asRecord(body);
  if (rec === undefined) return undefined;
  const rawUrl = asNonEmptyString(rec.url);
  return rawUrl === undefined ? undefined : parseSafeHttpsUrl(rawUrl);
}

/** Extracts an error message from a Telegram route refusal payload, falling back to `fallback`. */
export function refusalMessageOf(body: unknown, fallback: string): string {
  const rec = asRecord(body);
  const error = asRecord(rec?.error);
  const message = asNonEmptyString(error?.message);
  return message ?? fallback;
}

/**
 * Resolves the active composer-level bot markup (`keyboard` or `forceReply`) from chronological conversation messages.
 * A newer `hide` markup clears any earlier reply keyboard; inline keyboards do not replace the composer keyboard.
 */
export function activeBotComposerMarkup(
  messages: readonly TelegramMessage[],
  sideTable: Readonly<Record<string, TelegramStage3Extras>>,
): ActiveBotComposerMarkup | undefined {
  for (let index = messages.length - 1; index >= 0; index -= 1) {
    const message = messages[index];
    if (message === undefined || message.out) continue;
    const markup = stage3ExtrasFor(message, sideTable)?.replyMarkup;
    if (markup === undefined || markup.kind === "inline") continue;
    if (markup.kind === "hide") return undefined;
    if (markup.kind === "keyboard") {
      return {
        messageId: message.id,
        kind: "keyboard",
        rows: markup.rows,
        singleUse: markup.singleUse === true,
        ...(markup.placeholder === undefined ? {} : { placeholder: markup.placeholder }),
      };
    }
    return {
      messageId: message.id,
      kind: "forceReply",
      singleUse: markup.singleUse === true,
      ...(markup.placeholder === undefined ? {} : { placeholder: markup.placeholder }),
    };
  }
  return undefined;
}
