// spec/app/slack/index.md, "Story: See what changed in Slack while it is open"; spec/app/slack/index.md, "Story: Know who a message mentions"
import { safeSlackHref, slackMentionedMembers } from "./format.ts";

export interface SlackFileView {
  readonly id: string;
  readonly name: string;
  readonly title?: string | undefined;
  readonly mimeType?: string | undefined;
  readonly fileType?: string | undefined;
  readonly size?: number | undefined;
  readonly permalink?: string | undefined;
  readonly thumbUrl?: string | undefined;
  readonly width?: number | undefined;
  readonly height?: number | undefined;
}

export interface SlackAttachmentFieldView {
  readonly title?: string | undefined;
  readonly value?: string | undefined;
  readonly short?: boolean | undefined;
}

export interface SlackAttachmentView {
  readonly color?: string | undefined;
  readonly fallback?: string | undefined;
  readonly pretext?: string | undefined;
  readonly authorName?: string | undefined;
  readonly authorLink?: string | undefined;
  readonly authorIcon?: string | undefined;
  readonly title?: string | undefined;
  readonly titleLink?: string | undefined;
  readonly text?: string | undefined;
  readonly serviceName?: string | undefined;
  readonly serviceIcon?: string | undefined;
  readonly fromUrl?: string | undefined;
  readonly imageUrl?: string | undefined;
  readonly thumbUrl?: string | undefined;
  readonly footer?: string | undefined;
  readonly fields?: readonly SlackAttachmentFieldView[] | undefined;
}

export interface SlackBlockConfirmView {
  readonly title: string;
  readonly text: string;
  readonly confirm: string;
  readonly deny: string;
}

export interface SlackBlockButtonView {
  readonly type: "button";
  readonly actionId: string;
  readonly text: string;
  readonly value?: string | undefined;
  readonly url?: string | undefined;
  readonly style?: "primary" | "danger" | undefined;
  readonly confirm?: SlackBlockConfirmView | undefined;
}

export interface SlackBlockImageElementView {
  readonly type: "image";
  readonly imageUrl: string;
  readonly altText: string;
}

export type SlackBlockContextElementView =
  | { readonly type: "text"; readonly text: string }
  | SlackBlockImageElementView;

export type SlackBlockView =
  | { readonly type: "header"; readonly blockId?: string | undefined; readonly text: string }
  | {
    readonly type: "section";
    readonly blockId?: string | undefined;
    readonly text?: string | undefined;
    readonly fields?: readonly string[] | undefined;
    readonly accessory?: SlackBlockButtonView | SlackBlockImageElementView | undefined;
  }
  | { readonly type: "divider"; readonly blockId?: string | undefined }
  | { readonly type: "context"; readonly blockId?: string | undefined; readonly elements: readonly SlackBlockContextElementView[] }
  | { readonly type: "image"; readonly blockId?: string | undefined; readonly imageUrl: string; readonly altText: string; readonly title?: string | undefined }
  | { readonly type: "actions"; readonly blockId?: string | undefined; readonly elements: readonly SlackBlockButtonView[] };

export interface SlackMessageExtras {
  readonly userImage?: string | undefined;
  readonly permalink?: string | undefined;
  readonly blocks?: readonly SlackBlockView[] | undefined;
  readonly attachments?: readonly SlackAttachmentView[] | undefined;
  readonly files?: readonly SlackFileView[] | undefined;
}

export interface SlackConversationExtras {
  readonly peer?: string | undefined;
  readonly peerImage?: string | undefined;
  readonly topic?: string | undefined;
  readonly purpose?: string | undefined;
  readonly memberCount?: number | undefined;
}

export interface SlackUserExtras {
  readonly title?: string | undefined;
  readonly statusText?: string | undefined;
  readonly statusEmoji?: string | undefined;
  readonly isBot?: boolean | undefined;
}

export interface SlackCommandView {
  readonly name: string;
  readonly usage: string;
  readonly description: string;
}

export interface SlackCommandResult {
  readonly ok: true;
  readonly kind: "posted" | "updated" | "left" | "muted";
  readonly message: string;
  readonly ts?: string | undefined;
}

const SAFE_DATA_IMAGE = /^data:image\/(?:png|jpeg|webp|gif);base64,[A-Za-z0-9+/=]+$/u;
const SAFE_HEX_COLOR = /^#?(?:[0-9a-fA-F]{3}|[0-9a-fA-F]{6})$/u;
const SLACK_COMMAND_NAME = /^\/?[a-z][a-z0-9_-]*$/iu;

function asRecord(value: unknown): Record<string, unknown> | undefined {
  return typeof value === "object" && value !== null && !Array.isArray(value)
    ? value as Record<string, unknown>
    : undefined;
}

function asNonEmptyString(value: unknown): string | undefined {
  if (typeof value !== "string") return undefined;
  const trimmed = value.trim();
  return trimmed === "" ? undefined : trimmed;
}

function asTextString(value: unknown): string | undefined {
  return typeof value === "string" && value !== "" ? value : undefined;
}

function asPositiveInt(value: unknown): number | undefined {
  return typeof value === "number" && Number.isFinite(value) && value >= 0 ? Math.trunc(value) : undefined;
}

/** Validates an image URL for avatars, thumbnails, and embeds (https:// or safe base64 image data URIs). */
export function safeSlackImageSrc(raw: unknown): string | undefined {
  const value = asNonEmptyString(raw);
  if (value === undefined) return undefined;
  if (SAFE_DATA_IMAGE.test(value)) return value;
  const parsed = URL.parse(value);
  if (!parsed || parsed.protocol !== "https:" || !parsed.hostname) return undefined;
  if (parsed.username !== "" || parsed.password !== "") return undefined;
  return parsed.href;
}

/** Normalizes Slack attachment bar colors (`good`, `warning`, `danger`, or 6-digit hex) to safe CSS values. */
export function safeSlackColor(raw: unknown): string | undefined {
  const value = asNonEmptyString(raw);
  if (value === undefined) return undefined;
  const lower = value.toLowerCase();
  if (lower === "good") return "#16a34a";
  if (lower === "warning") return "#d97706";
  if (lower === "danger") return "#dc2626";
  if (SAFE_HEX_COLOR.test(value)) return value.startsWith("#") ? value : `#${value}`;
  return undefined;
}

function decodeConfirm(raw: unknown): SlackBlockConfirmView | undefined {
  const obj = asRecord(raw);
  if (obj === undefined) return undefined;
  const title = asNonEmptyString(obj.title);
  const text = asNonEmptyString(obj.text);
  const confirm = asNonEmptyString(obj.confirm);
  const deny = asNonEmptyString(obj.deny);
  if (title === undefined || text === undefined || confirm === undefined || deny === undefined) return undefined;
  return { title, text, confirm, deny };
}

function decodeButton(raw: unknown): SlackBlockButtonView | undefined {
  const obj = asRecord(raw);
  if (obj === undefined || obj.type !== "button") return undefined;
  const actionId = asNonEmptyString(obj.actionId);
  const text = asNonEmptyString(obj.text);
  if (actionId === undefined || text === undefined) return undefined;
  const style = obj.style === "primary" || obj.style === "danger" ? obj.style : undefined;
  const url = safeSlackHref(obj.url);
  const value = asTextString(obj.value);
  const confirm = decodeConfirm(obj.confirm);
  return {
    type: "button",
    actionId,
    text,
    ...(value === undefined ? {} : { value }),
    ...(url === undefined ? {} : { url }),
    ...(style === undefined ? {} : { style }),
    ...(confirm === undefined ? {} : { confirm }),
  };
}

function decodeImageElement(raw: unknown): SlackBlockImageElementView | undefined {
  const obj = asRecord(raw);
  if (obj === undefined || obj.type !== "image") return undefined;
  const imageUrl = safeSlackImageSrc(obj.imageUrl);
  if (imageUrl === undefined) return undefined;
  const altText = asNonEmptyString(obj.altText) ?? "Image";
  return { type: "image", imageUrl, altText };
}

function decodeBlock(raw: unknown): SlackBlockView | undefined {
  const obj = asRecord(raw);
  if (obj === undefined || typeof obj.type !== "string") return undefined;
  const blockId = asNonEmptyString(obj.blockId);
  const base = blockId === undefined ? {} : { blockId };
  if (obj.type === "divider") return { type: "divider", ...base };
  if (obj.type === "header") {
    const text = asNonEmptyString(obj.text);
    return text === undefined ? undefined : { type: "header", ...base, text };
  }
  if (obj.type === "image") {
    const imageUrl = safeSlackImageSrc(obj.imageUrl);
    if (imageUrl === undefined) return undefined;
    const altText = asNonEmptyString(obj.altText) ?? "Image";
    const title = asNonEmptyString(obj.title);
    return { type: "image", ...base, imageUrl, altText, ...(title === undefined ? {} : { title }) };
  }
  if (obj.type === "section") {
    const text = asTextString(obj.text);
    const fields = Array.isArray(obj.fields) ? obj.fields.filter((f): f is string => typeof f === "string" && f.trim() !== "") : [];
    const accessory = decodeButton(obj.accessory) ?? decodeImageElement(obj.accessory);
    if (text === undefined && fields.length === 0 && accessory === undefined) return undefined;
    return {
      type: "section",
      ...base,
      ...(text === undefined ? {} : { text }),
      ...(fields.length === 0 ? {} : { fields }),
      ...(accessory === undefined ? {} : { accessory }),
    };
  }
  if (obj.type === "context" && Array.isArray(obj.elements)) {
    const elements = obj.elements.flatMap((el): SlackBlockContextElementView[] => {
      const img = decodeImageElement(el);
      if (img !== undefined) return [img];
      const rec = asRecord(el);
      const text = rec?.type === "text" ? asTextString(rec.text) : undefined;
      return text === undefined ? [] : [{ type: "text", text }];
    });
    return elements.length === 0 ? undefined : { type: "context", ...base, elements };
  }
  if (obj.type === "actions" && Array.isArray(obj.elements)) {
    const elements = obj.elements.flatMap((el) => {
      const btn = decodeButton(el);
      return btn === undefined ? [] : [btn];
    });
    return elements.length === 0 ? undefined : { type: "actions", ...base, elements };
  }
  return undefined;
}

function decodeAttachment(raw: unknown): SlackAttachmentView | undefined {
  const obj = asRecord(raw);
  if (obj === undefined) return undefined;
  const fields = Array.isArray(obj.fields)
    ? obj.fields.flatMap((entry): SlackAttachmentFieldView[] => {
      const field = asRecord(entry);
      if (field === undefined) return [];
      const title = asTextString(field.title);
      const value = asTextString(field.value);
      if (title === undefined && value === undefined) return [];
      return [{ ...(title === undefined ? {} : { title }), ...(value === undefined ? {} : { value }), ...(typeof field.short === "boolean" ? { short: field.short } : {}) }];
    })
    : [];
  const item: SlackAttachmentView = {
    ...(safeSlackColor(obj.color) === undefined ? {} : { color: safeSlackColor(obj.color) }),
    ...(asTextString(obj.fallback) === undefined ? {} : { fallback: asTextString(obj.fallback) }),
    ...(asTextString(obj.pretext) === undefined ? {} : { pretext: asTextString(obj.pretext) }),
    ...(asNonEmptyString(obj.authorName) === undefined ? {} : { authorName: asNonEmptyString(obj.authorName) }),
    ...(safeSlackHref(obj.authorLink) === undefined ? {} : { authorLink: safeSlackHref(obj.authorLink) }),
    ...(safeSlackImageSrc(obj.authorIcon) === undefined ? {} : { authorIcon: safeSlackImageSrc(obj.authorIcon) }),
    ...(asTextString(obj.title) === undefined ? {} : { title: asTextString(obj.title) }),
    ...(safeSlackHref(obj.titleLink) === undefined ? {} : { titleLink: safeSlackHref(obj.titleLink) }),
    ...(asTextString(obj.text) === undefined ? {} : { text: asTextString(obj.text) }),
    ...(asNonEmptyString(obj.serviceName) === undefined ? {} : { serviceName: asNonEmptyString(obj.serviceName) }),
    ...(safeSlackImageSrc(obj.serviceIcon) === undefined ? {} : { serviceIcon: safeSlackImageSrc(obj.serviceIcon) }),
    ...(safeSlackHref(obj.fromUrl) === undefined ? {} : { fromUrl: safeSlackHref(obj.fromUrl) }),
    ...(safeSlackImageSrc(obj.imageUrl) === undefined ? {} : { imageUrl: safeSlackImageSrc(obj.imageUrl) }),
    ...(safeSlackImageSrc(obj.thumbUrl) === undefined ? {} : { thumbUrl: safeSlackImageSrc(obj.thumbUrl) }),
    ...(asTextString(obj.footer) === undefined ? {} : { footer: asTextString(obj.footer) }),
    ...(fields.length === 0 ? {} : { fields }),
  };
  return Object.keys(item).length === 0 ? undefined : item;
}

function decodeFile(raw: unknown): SlackFileView | undefined {
  const obj = asRecord(raw);
  if (obj === undefined) return undefined;
  const id = asNonEmptyString(obj.id);
  const name = asNonEmptyString(obj.name) ?? asNonEmptyString(obj.title);
  if (id === undefined || name === undefined) return undefined;
  return {
    id,
    name,
    ...(asNonEmptyString(obj.title) === undefined ? {} : { title: asNonEmptyString(obj.title) }),
    ...(asNonEmptyString(obj.mimeType) === undefined ? {} : { mimeType: asNonEmptyString(obj.mimeType) }),
    ...(asNonEmptyString(obj.fileType) === undefined ? {} : { fileType: asNonEmptyString(obj.fileType) }),
    ...(asPositiveInt(obj.size) === undefined ? {} : { size: asPositiveInt(obj.size) }),
    ...(safeSlackHref(obj.permalink) === undefined ? {} : { permalink: safeSlackHref(obj.permalink) }),
    ...(safeSlackImageSrc(obj.thumbUrl) === undefined ? {} : { thumbUrl: safeSlackImageSrc(obj.thumbUrl) }),
    ...(asPositiveInt(obj.width) === undefined ? {} : { width: asPositiveInt(obj.width) }),
    ...(asPositiveInt(obj.height) === undefined ? {} : { height: asPositiveInt(obj.height) }),
  };
}

/** Extracts additive Lane 4B message fields (userImage, permalink, blocks, attachments, files) safely. */
export function decodeSlackMessageExtras(raw: unknown): SlackMessageExtras | undefined {
  const obj = asRecord(raw);
  if (obj === undefined) return undefined;
  const userImage = safeSlackImageSrc(obj.userImage);
  const permalink = safeSlackHref(obj.permalink);
  const blocks = Array.isArray(obj.blocks) ? obj.blocks.flatMap((entry) => { const d = decodeBlock(entry); return d === undefined ? [] : [d]; }) : [];
  const attachments = Array.isArray(obj.attachments) ? obj.attachments.flatMap((entry) => { const d = decodeAttachment(entry); return d === undefined ? [] : [d]; }) : [];
  const files = Array.isArray(obj.files) ? obj.files.flatMap((entry) => { const d = decodeFile(entry); return d === undefined ? [] : [d]; }) : [];
  const extras: SlackMessageExtras = {
    ...(userImage === undefined ? {} : { userImage }),
    ...(permalink === undefined ? {} : { permalink }),
    ...(blocks.length === 0 ? {} : { blocks }),
    ...(attachments.length === 0 ? {} : { attachments }),
    ...(files.length === 0 ? {} : { files }),
  };
  return Object.keys(extras).length === 0 ? undefined : extras;
}

/** Extracts additive Lane 4B conversation fields (peer, peerImage, topic, purpose, memberCount) safely. */
export function decodeSlackConversationExtras(raw: unknown): SlackConversationExtras | undefined {
  const obj = asRecord(raw);
  if (obj === undefined) return undefined;
  const peer = asNonEmptyString(obj.peer);
  const peerImage = safeSlackImageSrc(obj.peerImage);
  const topicObj = asRecord(obj.topic);
  const purposeObj = asRecord(obj.purpose);
  const topic = asNonEmptyString(obj.topic) ?? asNonEmptyString(topicObj?.value);
  const purpose = asNonEmptyString(obj.purpose) ?? asNonEmptyString(purposeObj?.value);
  const memberCount = asPositiveInt(obj.memberCount) ?? asPositiveInt(obj.numMembers);
  const extras: SlackConversationExtras = {
    ...(peer === undefined ? {} : { peer }),
    ...(peerImage === undefined ? {} : { peerImage }),
    ...(topic === undefined ? {} : { topic }),
    ...(purpose === undefined ? {} : { purpose }),
    ...(memberCount === undefined || memberCount === 0 ? {} : { memberCount }),
  };
  return Object.keys(extras).length === 0 ? undefined : extras;
}

/** Extracts additive Lane 4B user fields (title, statusText, statusEmoji, isBot) safely. */
export function decodeSlackUserExtras(raw: unknown): SlackUserExtras | undefined {
  const obj = asRecord(raw);
  if (obj === undefined) return undefined;
  const title = asNonEmptyString(obj.title);
  const statusText = asNonEmptyString(obj.statusText);
  const statusEmoji = asNonEmptyString(obj.statusEmoji);
  const isBot = obj.isBot === true ? true : undefined;
  const extras: SlackUserExtras = {
    ...(title === undefined ? {} : { title }),
    ...(statusText === undefined ? {} : { statusText }),
    ...(statusEmoji === undefined ? {} : { statusEmoji }),
    ...(isBot === undefined ? {} : { isBot }),
  };
  return Object.keys(extras).length === 0 ? undefined : extras;
}

/**
 * Decodes the `GET /api/slack/accounts/{accountId}/commands` payload safely, normalizing bare (`topic`) and
 * slash-prefixed (`/topic`) command names to `/<name>` for UI matching.
 * @throws {never}
 */
export function decodeSlackCommands(raw: unknown): readonly SlackCommandView[] {
  const obj = asRecord(raw);
  if (obj === undefined || !Array.isArray(obj.commands)) return [];
  return obj.commands.flatMap((entry): SlackCommandView[] => {
    const rec = asRecord(entry);
    if (rec === undefined) return [];
    const rawName = asNonEmptyString(rec.name);
    if (rawName === undefined || !SLACK_COMMAND_NAME.test(rawName)) return [];
    const name = `/${rawName.replace(/^\/+/u, "").toLowerCase()}`;
    const usage = asNonEmptyString(rec.usage) ?? name;
    const description = asNonEmptyString(rec.description) ?? "";
    return [{ name, usage, description }];
  });
}

/**
 * Decodes the `POST /api/slack/accounts/{accountId}/commands` response safely.
 * @throws {never}
 */
export function decodeSlackCommandResult(raw: unknown): SlackCommandResult | undefined {
  const obj = asRecord(raw);
  if (obj === undefined || obj.ok !== true) return undefined;
  const kind = obj.kind;
  if (kind !== "posted" && kind !== "updated" && kind !== "left" && kind !== "muted") return undefined;
  const message = asNonEmptyString(obj.message) ?? "Done";
  const ts = asNonEmptyString(obj.ts);
  return { ok: true, kind, message, ...(ts === undefined ? {} : { ts }) };
}

/** Collects every `<@U...>` / `<@W...>` member id referenced inside Block Kit blocks and attachments. */
export function extractRichMentionIds(extras: SlackMessageExtras | undefined): readonly string[] {
  if (extras === undefined) return [];
  const texts: string[] = [];
  for (const block of extras.blocks ?? []) {
    if (block.type === "header") texts.push(block.text);
    else if (block.type === "section") {
      if (block.text !== undefined) texts.push(block.text);
      for (const field of block.fields ?? []) texts.push(field);
    } else if (block.type === "context") {
      for (const el of block.elements) if (el.type === "text") texts.push(el.text);
    }
  }
  for (const attachment of extras.attachments ?? []) {
    if (attachment.pretext !== undefined) texts.push(attachment.pretext);
    if (attachment.title !== undefined) texts.push(attachment.title);
    if (attachment.text !== undefined) texts.push(attachment.text);
    for (const field of attachment.fields ?? []) {
      if (field.title !== undefined) texts.push(field.title);
      if (field.value !== undefined) texts.push(field.value);
    }
  }
  return [...new Set(texts.flatMap((chunk) => slackMentionedMembers(chunk)))];
}

export interface SlackRichBatch {
  readonly accountId: string;
  readonly messages: Readonly<Record<string, SlackMessageExtras>>;
  readonly conversations: Readonly<Record<string, SlackConversationExtras>>;
  readonly users: Readonly<Record<string, SlackUserExtras>>;
}

const SLACK_ACCOUNT_ROUTE = /^\/api\/slack\/accounts\/([^/]+)\/(.+)$/u;

function safeDecodeSegment(value: string): string | undefined {
  try {
    return decodeURIComponent(value);
  } catch {
    return undefined;
  }
}

/**
 * Inspects a raw JSON response from `/api/slack/accounts/{accountId}/...` to preserve additive rich fields before strict client decoding.
 * @throws {never}
 */
export function extractSlackRichBatch(pathname: string, json: unknown): SlackRichBatch | undefined {
  const matched = SLACK_ACCOUNT_ROUTE.exec(pathname);
  if (matched === null || matched[1] === undefined || matched[2] === undefined) return undefined;
  const accountId = safeDecodeSegment(matched[1]);
  if (accountId === undefined || accountId === "") return undefined;
  const rest = matched[2];
  const obj = asRecord(json);
  if (obj === undefined) return undefined;
  const messages: Record<string, SlackMessageExtras> = {};
  const conversations: Record<string, SlackConversationExtras> = {};
  const users: Record<string, SlackUserExtras> = {};
  if (Array.isArray(obj.messages)) {
    for (const entry of obj.messages) {
      const rec = asRecord(entry);
      const ts = asNonEmptyString(rec?.ts);
      const extras = decodeSlackMessageExtras(rec);
      if (ts !== undefined && extras !== undefined) messages[ts] = extras;
    }
  }
  if (Array.isArray(obj.conversations)) {
    for (const entry of obj.conversations) {
      const rec = asRecord(entry);
      const id = asNonEmptyString(rec?.id);
      const extras = decodeSlackConversationExtras(rec);
      if (id !== undefined && extras !== undefined) conversations[id] = extras;
    }
  } else if (rest.endsWith("/info")) {
    const id = asNonEmptyString(obj.id);
    const extras = decodeSlackConversationExtras(obj);
    if (id !== undefined && extras !== undefined) conversations[id] = extras;
  }
  if (Array.isArray(obj.users)) {
    for (const entry of obj.users) {
      const rec = asRecord(entry);
      const id = asNonEmptyString(rec?.id);
      const extras = decodeSlackUserExtras(rec);
      if (id !== undefined && extras !== undefined) users[id] = extras;
    }
  }
  if (Object.keys(messages).length === 0 && Object.keys(conversations).length === 0 && Object.keys(users).length === 0) {
    return undefined;
  }
  return { accountId, messages, conversations, users };
}
