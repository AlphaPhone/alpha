// spec/app/telegram/index.md, "Story: Use my Telegram account on my phone"
import { normalizePhoneNumber } from "@elizaos/os-bridges";
import {
  Banner,
  Button,
  Dialog,
  DialogContent,
  DialogDescription,
  DialogTitle,
  Sheet,
  SheetContent,
  Spinner,
  cn,
  focusRing,
} from "@repo/ui";
import {
  isHttpsUrl,
  parseTelegramUrl,
  telegramMaxUrlLength,
  type TelegramBotCommand,
  type TelegramInlineButton,
  type TelegramMessage,
  type TelegramMessageEntity,
  type TelegramMessageEntityType,
  type TelegramReplyMarkup,
  type TelegramWebPage,
} from "@elizaos/plugin-telegram-client";
import { ChevronDown, ChevronUp, Copy, ExternalLink, Globe, ShieldCheck, Terminal, X } from "lucide-react";
import { Fragment, type ReactNode, useState } from "react";
import { type TelegramMediaEntry, isInlineImageMedia, telegramMediaLabel } from "./desk.vibe";

export const TELEGRAM_SERVICE_ACCOUNT = "user:777000";

const SAFE_LINK_PROTOCOLS: ReadonlySet<string> = new Set(["https:", "http:", "tg:", "mailto:"]);
const HTTP_PROTOCOLS: ReadonlySet<string> = new Set(["https:", "http:"]);

const ENTITY_PRIORITY: Readonly<Record<TelegramMessageEntityType, number>> = {
  blockquote: 100,
  pre: 95,
  spoiler: 80,
  textUrl: 70,
  url: 70,
  email: 70,
  phone: 70,
  mention: 65,
  mentionName: 65,
  botCommand: 65,
  hashtag: 65,
  cashtag: 65,
  bold: 50,
  italic: 45,
  underline: 40,
  strike: 35,
  code: 30,
  customEmoji: 20,
};

/** Whether a chat or message belongs to Telegram's official service account (`user:777000`), where rich metadata is withheld. */
export function isTelegramServiceMessage(chat: string, message?: Pick<TelegramMessage, "chat" | "from">): boolean {
  return chat === TELEGRAM_SERVICE_ACCOUNT
    || message?.chat === TELEGRAM_SERVICE_ACCOUNT
    || message?.from === TELEGRAM_SERVICE_ACCOUNT;
}

function validateUrlProtocols(raw: string | undefined, protocols: ReadonlySet<string>): string | undefined {
  if (raw === undefined) return undefined;
  const trimmed = raw.trim();
  if (trimmed === "" || trimmed.length > telegramMaxUrlLength || /\s/u.test(trimmed)) return undefined;
  const parsed = parseTelegramUrl(trimmed);
  if (parsed === undefined || !protocols.has(parsed.protocol)) return undefined;
  if (HTTP_PROTOCOLS.has(parsed.protocol) && (parsed.hostname === "" || parsed.username !== "" || parsed.password !== "")) return undefined;
  return trimmed;
}

/** Validates an external Telegram link URL (`https:`, `http:`, `tg:`, `mailto:`). */
export function safeTelegramLinkUrl(raw: string | undefined): string | undefined {
  return validateUrlProtocols(raw, SAFE_LINK_PROTOCOLS);
}

/** Validates an HTTP or HTTPS URL for web previews and external browser links. */
export function safeTelegramHttpUrl(raw: string | undefined): string | undefined {
  return validateUrlProtocols(raw, HTTP_PROTOCOLS);
}

/** Validates a Mini App URL (`https:` only with a non-empty hostname and no credentials). */
export function safeTelegramWebAppUrl(raw: string | undefined): string | undefined {
  if (raw === undefined) return undefined;
  const trimmed = raw.trim();
  if (!isHttpsUrl(trimmed)) return undefined;
  const parsed = parseTelegramUrl(trimmed);
  if (parsed === undefined || parsed.username !== "" || parsed.password !== "") return undefined;
  return trimmed;
}

function urlForEntitySlice(raw: string): string | undefined {
  const trimmed = raw.trim();
  if (trimmed === "") return undefined;
  const direct = safeTelegramHttpUrl(trimmed);
  if (direct !== undefined) return direct;
  if (/^[a-z][a-z0-9+.-]*:/iu.test(trimmed)) return undefined;
  return safeTelegramHttpUrl(`https://${trimmed}`);
}

function mailtoForSlice(raw: string): string | undefined {
  const trimmed = raw.trim();
  if (trimmed === "" || /\s/u.test(trimmed) || !trimmed.includes("@")) return undefined;
  return safeTelegramLinkUrl(`mailto:${trimmed}`);
}

function telForSlice(raw: string): string | undefined {
  const number = normalizePhoneNumber(raw);
  return number === null ? undefined : `tel:${number}`;
}

function hostOfUrl(raw: string): string {
  return parseTelegramUrl(raw)?.host || raw;
}

/** Opens a validated external link in a new browsing context with `noopener,noreferrer`. */
export function openSafeTelegramUrl(raw: string): boolean {
  const safe = safeTelegramLinkUrl(raw);
  if (safe === undefined || typeof window === "undefined" || typeof window.open !== "function") return false;
  window.open(safe, "_blank", "noopener,noreferrer");
  return true;
}

type ValidEntity = TelegramMessageEntity & { readonly end: number };

interface EntityNode {
  readonly entity: ValidEntity;
  readonly children: EntityNode[];
}

function normalizeEntities(textLength: number, entities: readonly TelegramMessageEntity[]): readonly ValidEntity[] {
  const valid: ValidEntity[] = [];
  for (const entity of entities) {
    if (!Number.isInteger(entity.offset) || !Number.isInteger(entity.length)) continue;
    if (entity.offset < 0 || entity.length <= 0 || entity.offset + entity.length > textLength) continue;
    valid.push({ ...entity, end: entity.offset + entity.length });
  }
  valid.sort((a, b) =>
    a.offset - b.offset
    || b.length - a.length
    || (ENTITY_PRIORITY[b.type] - ENTITY_PRIORITY[a.type]));
  return valid;
}

function buildEntityForest(entities: readonly ValidEntity[], start: number, end: number): readonly EntityNode[] {
  const roots: EntityNode[] = [];
  let index = 0;
  let cursor = start;
  while (index < entities.length) {
    const current = entities[index];
    if (current === undefined) break;
    if (current.offset < cursor) {
      index += 1;
      continue;
    }
    if (current.offset >= end) break;
    const nodeEnd = Math.min(current.end, end);
    const atomic = current.type === "code" || current.type === "pre" || current.type === "customEmoji";
    const nested: ValidEntity[] = [];
    let scan = index + 1;
    while (scan < entities.length) {
      const candidate = entities[scan];
      if (candidate === undefined || candidate.offset >= nodeEnd) break;
      if (!atomic && candidate.end <= nodeEnd) {
        const sameRangeSameType = candidate.offset === current.offset
          && candidate.end === nodeEnd
          && candidate.type === current.type;
        if (!sameRangeSameType) nested.push(candidate);
      }
      scan += 1;
    }
    roots.push({
      entity: { ...current, end: nodeEnd, length: nodeEnd - current.offset },
      children: atomic ? [] : [...buildEntityForest(nested, current.offset, nodeEnd)],
    });
    cursor = nodeEnd;
    index = scan;
  }
  return roots;
}

export interface TelegramEntityHandlers {
  readonly onOpenMention?: (username: string) => void;
  readonly onOpenUserId?: (userId: number) => void;
  readonly onSearchTag?: (tag: string) => void;
  readonly onRunBotCommand?: (command: string) => void;
}

function SpoilerSpan({
  plainText,
  children,
  inverted,
}: {
  plainText: string;
  children: ReactNode;
  inverted: boolean;
}) {
  const [revealed, setRevealed] = useState(false);
  if (revealed) {
    return (
      <span
        data-telegram-spoiler="revealed"
        className={cn(
          "inline rounded-sm px-1 align-baseline",
          inverted ? "bg-primary-foreground/15 text-primary-foreground" : "bg-accent/70 text-foreground",
        )}
      >
        {children}
      </span>
    );
  }
  return (
    <button
      type="button"
      aria-label="Reveal spoiler"
      data-telegram-spoiler="hidden"
      onClick={() => setRevealed(true)}
      className={cn(
        focusRing,
        "inline rounded-sm px-1 align-baseline transition-colors duration-fast ease-standard",
        inverted ? "bg-primary-foreground/35" : "bg-foreground/20",
      )}
    >
      <span className="sr-only">Hidden spoiler</span>
      <span aria-hidden="true" className="opacity-0 select-none">{plainText}</span>
    </button>
  );
}

function BlockquoteSpan({
  children,
  collapsed,
  allowToggle,
  inverted,
}: {
  children: ReactNode;
  collapsed: boolean;
  allowToggle: boolean;
  inverted: boolean;
}) {
  const collapsible = collapsed && allowToggle;
  const [expanded, setExpanded] = useState(!collapsible);
  return (
    <span
      data-telegram-blockquote={collapsible ? (expanded ? "expanded" : "collapsed") : "open"}
      className={cn(
        "my-1 block rounded-r-md border-l-[3px] py-1 pr-2 pl-2.5 text-sm",
        inverted
          ? "border-primary-foreground/70 bg-primary-foreground/12 text-primary-foreground/95"
          : "border-primary/70 bg-primary/8 text-foreground/90",
      )}
    >
      <span className={cn("block", collapsible && !expanded && "line-clamp-2")}>{children}</span>
      {collapsible ? (
        <button
          type="button"
          aria-expanded={expanded}
          onClick={() => setExpanded((prev) => !prev)}
          className={cn(
            focusRing,
            "mt-1 inline-flex items-center gap-0.5 rounded-sm text-xs font-medium",
            inverted ? "text-primary-foreground underline underline-offset-2" : "text-primary hover:underline",
          )}
        >
          {expanded ? <ChevronUp aria-hidden className="size-3.5" /> : <ChevronDown aria-hidden className="size-3.5" />}
          <span>{expanded ? "Show less" : "Show more"}</span>
        </button>
      ) : null}
    </span>
  );
}

function renderEntityNode(
  text: string,
  node: EntityNode,
  key: string,
  inverted: boolean,
  handlers: TelegramEntityHandlers,
  insideInteractive: boolean,
): ReactNode {
  const { entity, children } = node;
  const slice = text.slice(entity.offset, entity.end);
  const renderChildren = (nextInteractive: boolean) => children.length === 0
    ? slice
    : renderNodesInRange(text, children, entity.offset, entity.end, key, inverted, handlers, nextInteractive);
  const linkClass = cn(
    focusRing,
    "wrap-anywhere underline underline-offset-2",
    inverted ? "text-primary-foreground" : "text-primary",
  );
  const interactiveTextClass = cn(
    focusRing,
    "inline rounded-sm font-medium hover:underline",
    inverted ? "text-primary-foreground underline underline-offset-2" : "text-primary",
  );

  switch (entity.type) {
    case "bold":
      return <strong key={key} className="font-semibold">{renderChildren(insideInteractive)}</strong>;
    case "italic":
      return <em key={key} className="italic">{renderChildren(insideInteractive)}</em>;
    case "underline":
      return <u key={key} className="underline underline-offset-2">{renderChildren(insideInteractive)}</u>;
    case "strike":
      return <del key={key} className="line-through opacity-80">{renderChildren(insideInteractive)}</del>;
    case "code":
      return (
        <code
          key={key}
          className={cn(
            "rounded-sm px-1 py-0.5 font-mono text-sm",
            inverted ? "bg-primary-foreground/15 text-primary-foreground" : "bg-background/70 text-foreground",
          )}
        >
          {slice}
        </code>
      );
    case "pre":
      return (
        <span
          key={key}
          data-telegram-pre={entity.language ?? ""}
          className={cn(
            "my-1 block overflow-x-auto rounded-md border px-2.5 py-2 font-mono text-xs leading-relaxed whitespace-pre-wrap",
            inverted
              ? "border-primary-foreground/25 bg-primary-foreground/15 text-primary-foreground"
              : "border-border/70 bg-background/80 text-foreground",
          )}
        >
          {entity.language ? (
            <span className={cn("mb-1 block text-2xs font-semibold uppercase", inverted ? "text-primary-foreground/80" : "text-muted-foreground")}>
              {entity.language}
            </span>
          ) : null}
          <code>{slice}</code>
        </span>
      );
    case "spoiler": {
      const content = renderChildren(insideInteractive);
      if (insideInteractive) {
        return <span key={key} data-telegram-spoiler="revealed">{content}</span>;
      }
      return <SpoilerSpan key={key} plainText={slice} inverted={inverted}>{content}</SpoilerSpan>;
    }
    case "blockquote":
      return (
        <BlockquoteSpan key={key} collapsed={entity.collapsed === true} allowToggle={!insideInteractive} inverted={inverted}>
          {renderChildren(insideInteractive)}
        </BlockquoteSpan>
      );
    case "textUrl": {
      const href = insideInteractive ? undefined : safeTelegramLinkUrl(entity.url);
      if (href === undefined) return <Fragment key={key}>{renderChildren(insideInteractive)}</Fragment>;
      const external = href.startsWith("http://") || href.startsWith("https://");
      return (
        <a
          key={key}
          href={href}
          target={external ? "_blank" : undefined}
          rel={external ? "noopener noreferrer" : undefined}
          className={linkClass}
        >
          {renderChildren(true)}
        </a>
      );
    }
    case "url": {
      const href = insideInteractive ? undefined : urlForEntitySlice(slice);
      if (href === undefined) return <Fragment key={key}>{renderChildren(insideInteractive)}</Fragment>;
      return (
        <a key={key} href={href} target="_blank" rel="noopener noreferrer" className={linkClass}>
          {renderChildren(true)}
        </a>
      );
    }
    case "email": {
      const href = insideInteractive ? undefined : mailtoForSlice(slice);
      if (href === undefined) return <Fragment key={key}>{renderChildren(insideInteractive)}</Fragment>;
      return <a key={key} href={href} className={linkClass}>{renderChildren(true)}</a>;
    }
    case "phone": {
      const href = insideInteractive ? undefined : telForSlice(slice);
      if (href === undefined) return <Fragment key={key}>{renderChildren(insideInteractive)}</Fragment>;
      return <a key={key} href={href} className={linkClass}>{renderChildren(true)}</a>;
    }
    case "mention": {
      const { onOpenMention } = handlers;
      return !insideInteractive && onOpenMention ? (
        <button key={key} type="button" onClick={() => onOpenMention(slice)} className={interactiveTextClass}>
          {renderChildren(true)}
        </button>
      ) : <span key={key} className="font-medium">{renderChildren(insideInteractive)}</span>;
    }
    case "mentionName": {
      const { onOpenUserId } = handlers;
      const { userId } = entity;
      return !insideInteractive && onOpenUserId && userId !== undefined ? (
        <button key={key} type="button" onClick={() => onOpenUserId(userId)} className={interactiveTextClass}>
          {renderChildren(true)}
        </button>
      ) : <span key={key} className="font-medium">{renderChildren(insideInteractive)}</span>;
    }
    case "hashtag":
    case "cashtag": {
      const { onSearchTag } = handlers;
      return !insideInteractive && onSearchTag ? (
        <button key={key} type="button" onClick={() => onSearchTag(slice)} className={interactiveTextClass}>
          {renderChildren(true)}
        </button>
      ) : <span key={key} className="font-medium">{renderChildren(insideInteractive)}</span>;
    }
    case "botCommand": {
      const { onRunBotCommand } = handlers;
      return !insideInteractive && onRunBotCommand ? (
        <button key={key} type="button" onClick={() => onRunBotCommand(slice)} className={interactiveTextClass}>
          {renderChildren(true)}
        </button>
      ) : <span key={key} className="font-medium">{renderChildren(insideInteractive)}</span>;
    }
    case "customEmoji":
      return (
        <span key={key} data-telegram-custom-emoji={entity.documentId ?? ""} className="inline-block align-baseline">
          {slice}
        </span>
      );
  }
}

function renderNodesInRange(
  text: string,
  nodes: readonly EntityNode[],
  start: number,
  end: number,
  prefix: string,
  inverted: boolean,
  handlers: TelegramEntityHandlers,
  insideInteractive: boolean,
): ReactNode[] {
  const out: ReactNode[] = [];
  let cursor = start;
  nodes.forEach((node, idx) => {
    if (node.entity.offset > cursor) {
      out.push(<Fragment key={`${prefix}:t:${cursor}`}>{text.slice(cursor, node.entity.offset)}</Fragment>);
    }
    out.push(renderEntityNode(text, node, `${prefix}:e:${idx}:${node.entity.offset}`, inverted, handlers, insideInteractive));
    cursor = node.entity.end;
  });
  if (cursor < end) {
    out.push(<Fragment key={`${prefix}:t:${cursor}`}>{text.slice(cursor, end)}</Fragment>);
  }
  return out;
}

/** Renders Telegram UTF-16 `MessageEntity*` formatting safely as pure React nodes. */
export function TelegramFormattedBody({
  text,
  entities,
  inverted,
  handlers,
}: {
  text: string;
  entities: readonly TelegramMessageEntity[];
  inverted: boolean;
  handlers: TelegramEntityHandlers;
}) {
  const normalized = normalizeEntities(text.length, entities);
  if (normalized.length === 0) return <>{text}</>;
  const forest = buildEntityForest(normalized, 0, text.length);
  return <>{renderNodesInRange(text, forest, 0, text.length, "r", inverted, handlers, false)}</>;
}

/** Renders a `messageMediaWebPage` link preview card inside a Telegram message bubble. */
export function TelegramWebPageCard({
  webPage,
  photoEntry,
  own,
}: {
  webPage: TelegramWebPage;
  photoEntry: TelegramMediaEntry | undefined;
  own: boolean;
}) {
  const safeUrl = safeTelegramHttpUrl(webPage.url);
  if (safeUrl === undefined) return null;
  const site = webPage.siteName || webPage.displayUrl || hostOfUrl(safeUrl);
  const photo = webPage.photo;
  const readyPhoto = photo !== undefined
    && isInlineImageMedia(photo)
    && photoEntry?.status === "ready"
    && photoEntry.id === photo.id
    ? photoEntry
    : undefined;
  return (
    <a
      href={safeUrl}
      target="_blank"
      rel="noopener noreferrer"
      data-telegram-webpage-card=""
      className={cn(
        focusRing,
        "flex flex-col gap-1.5 overflow-hidden rounded-lg border-l-[3px] px-2.5 py-2 text-left transition-colors duration-fast ease-standard",
        own
          ? "border-primary-foreground/80 bg-primary-foreground/15 text-primary-foreground hover:bg-primary-foreground/22"
          : "border-primary bg-background/70 text-foreground hover:bg-background/95",
      )}
    >
      <span className={cn("flex items-center gap-1 text-2xs font-semibold", own ? "text-primary-foreground/90" : "text-primary")}>
        <Globe aria-hidden className="size-3 shrink-0" />
        <span className="truncate">{site}</span>
      </span>
      {webPage.title ? (
        <span className="line-clamp-2 text-sm leading-snug font-semibold">{webPage.title}</span>
      ) : null}
      {webPage.description ? (
        <span className={cn("line-clamp-3 text-xs leading-snug", own ? "text-primary-foreground/85" : "text-muted-foreground")}>
          {webPage.description}
        </span>
      ) : null}
      {readyPhoto !== undefined && photo !== undefined ? (
        <img
          src={readyPhoto.src}
          alt={webPage.title || telegramMediaLabel(photo)}
          className="mt-0.5 block max-h-44 w-full rounded-md object-cover"
        />
      ) : null}
    </a>
  );
}

function keyItems<T>(items: readonly T[], signature: (item: T) => string): readonly { readonly item: T; readonly key: string }[] {
  const counts = new Map<string, number>();
  return items.map((item) => {
    const sig = signature(item);
    const seen = (counts.get(sig) ?? 0) + 1;
    counts.set(sig, seen);
    return { item, key: `${sig}#${seen}` };
  });
}

function inlineButtonSignature(item: TelegramInlineButton): string {
  if (item.kind === "callback") return `cb:${item.text}:${item.data}`;
  if (item.kind === "url") return `url:${item.text}:${item.url}`;
  if (item.kind === "webApp") return `wa:${item.text}:${item.url}`;
  return `sw:${item.text}:${item.query}`;
}

/** Renders Telegram inline keyboard button rows (`replyInlineMarkup`) directly beneath a message bubble. */
export function TelegramInlineKeyboard({
  messageId,
  markup,
  pendingKey,
  onCallback,
  onWebApp,
  onSwitchInline,
}: {
  messageId: number;
  markup: Extract<TelegramReplyMarkup, { readonly kind: "inline" }>;
  pendingKey: string | undefined;
  onCallback: (messageId: number, data: string, key: string) => void;
  onWebApp: (messageId: number, button: Extract<TelegramInlineButton, { readonly kind: "webApp" }>, key: string) => void;
  onSwitchInline: (query: string) => void;
}) {
  if (markup.rows.length === 0) return null;
  const buttonClass = cn(
    focusRing,
    "inline-flex min-h-9 min-w-0 flex-1 items-center justify-center gap-1.5 rounded-lg border border-border/60 bg-secondary/90 px-2.5 py-1.5 text-center text-xs font-medium text-foreground transition-colors duration-fast ease-standard hover:bg-accent active:bg-accent disabled:pointer-events-none disabled:opacity-55",
  );
  const keyedRows = keyItems(markup.rows, (row) => row.map(inlineButtonSignature).join("|"));
  return (
    <div
      role="group"
      aria-label="Message actions from bot"
      data-telegram-inline-keyboard={messageId}
      className="flex w-full flex-col gap-1"
    >
      {keyedRows.map(({ item: row, key: rowKey }) => (
        <div key={`${messageId}:${rowKey}`} className="flex w-full gap-1">
          {keyItems(row, inlineButtonSignature).map(({ item, key: itemKey }) => {
            const key = `${messageId}:${rowKey}:${itemKey}`;
            const busy = pendingKey === key;
            if (item.kind === "url") {
              const safeUrl = safeTelegramLinkUrl(item.url);
              if (safeUrl === undefined) {
                return (
                  <button key={key} type="button" disabled className={buttonClass}>
                    <span className="truncate">{item.text}</span>
                  </button>
                );
              }
              const external = safeUrl.startsWith("http://") || safeUrl.startsWith("https://");
              return (
                <a
                  key={key}
                  href={safeUrl}
                  target={external ? "_blank" : undefined}
                  rel={external ? "noopener noreferrer" : undefined}
                  className={buttonClass}
                >
                  <span className="truncate">{item.text}</span>
                  <ExternalLink aria-hidden className="size-3 shrink-0 text-muted-foreground" />
                </a>
              );
            }
            if (item.kind === "webApp") {
              const safeUrl = safeTelegramWebAppUrl(item.url);
              return (
                <button
                  key={key}
                  type="button"
                  disabled={safeUrl === undefined || pendingKey !== undefined}
                  onClick={() => onWebApp(messageId, item, key)}
                  className={buttonClass}
                >
                  {busy ? <Spinner size="sm" label={`Opening ${item.text}`} /> : <Globe aria-hidden className="size-3.5 shrink-0 text-primary" />}
                  <span className="truncate">{item.text}</span>
                </button>
              );
            }
            if (item.kind === "switchInline") {
              return (
                <button
                  key={key}
                  type="button"
                  onClick={() => onSwitchInline(item.query)}
                  className={buttonClass}
                >
                  <span className="truncate">{item.text}</span>
                </button>
              );
            }
            return (
              <button
                key={key}
                type="button"
                disabled={pendingKey !== undefined}
                onClick={() => onCallback(messageId, item.data, key)}
                className={buttonClass}
              >
                {busy ? <Spinner size="sm" label={`Running ${item.text}`} /> : null}
                <span className="truncate">{item.text}</span>
              </button>
            );
          })}
        </div>
      ))}
    </div>
  );
}

/** Renders a bot's reply keyboard (`replyKeyboardMarkup`) above the Telegram composer. */
export function TelegramReplyKeyboard({
  markup,
  disabled,
  onSelect,
  onDismiss,
}: {
  markup: Extract<TelegramReplyMarkup, { readonly kind: "keyboard" }>;
  disabled: boolean;
  onSelect: (text: string) => void;
  onDismiss: () => void;
}) {
  if (markup.rows.length === 0) return null;
  const keyedRows = keyItems(markup.rows, (row) => row.join("\0"));
  return (
    <div
      role="region"
      aria-label="Bot keyboard"
      data-telegram-reply-keyboard=""
      className="mx-auto flex w-full max-w-(--breakpoint-md) shrink-0 flex-col gap-1.5 border-t border-border/55 bg-background px-3 py-2"
    >
      <div className="flex items-center justify-between px-0.5">
        <span className="text-2xs font-medium text-muted-foreground">Bot keyboard</span>
        <Button
          variant="ghost"
          size="icon"
          aria-label="Hide bot keyboard"
          className="size-7 rounded-full text-muted-foreground hover:text-foreground"
          onClick={onDismiss}
        >
          <X aria-hidden className="size-3.5" />
        </Button>
      </div>
      <div className="flex flex-col gap-1">
        {keyedRows.map(({ item: row, key: rowKey }) => (
          <div key={rowKey} className="flex w-full gap-1">
            {keyItems(row, (label) => label).map(({ item: label, key: labelKey }) => (
              <Button
                key={`${rowKey}:${labelKey}`}
                variant="secondary"
                size="sm"
                disabled={disabled}
                className="min-h-9 min-w-0 flex-1 truncate rounded-lg text-xs font-medium"
                onClick={() => onSelect(label)}
              >
                {label}
              </Button>
            ))}
          </div>
        ))}
      </div>
    </div>
  );
}

/** Renders slash bot commands (`GET /api/telegram/account/bot-commands`) above the Telegram composer. */
export function TelegramBotCommandMenu({
  commands,
  filter,
  disabled,
  onSelect,
  onClose,
}: {
  commands: readonly TelegramBotCommand[];
  filter: string;
  disabled: boolean;
  onSelect: (command: string) => void;
  onClose: () => void;
}) {
  const needle = filter.trim().replace(/^\/+/u, "").toLowerCase();
  const visible = needle === ""
    ? commands
    : commands.filter((one) => one.command.toLowerCase().startsWith(needle));
  if (visible.length === 0) return null;
  return (
    <div
      role="region"
      aria-label="Bot commands"
      data-telegram-bot-commands=""
      className="mx-auto flex max-h-52 w-full max-w-(--breakpoint-md) shrink-0 flex-col overflow-y-auto overscroll-contain border-t border-border/55 bg-background px-3 py-1.5"
    >
      <div className="flex items-center justify-between px-1 pb-1">
        <span className="flex items-center gap-1.5 text-2xs font-semibold text-muted-foreground">
          <Terminal aria-hidden className="size-3" />
          <span>Commands</span>
        </span>
        <Button
          variant="ghost"
          size="icon"
          aria-label="Close bot commands"
          className="size-7 rounded-full text-muted-foreground hover:text-foreground"
          onClick={onClose}
        >
          <X aria-hidden className="size-3.5" />
        </Button>
      </div>
      <div className="flex flex-col divide-y divide-border/40">
        {visible.map((item) => (
          <button
            key={item.command}
            type="button"
            disabled={disabled}
            onClick={() => onSelect(`/${item.command}`)}
            className={cn(
              focusRing,
              "flex min-h-10 w-full items-baseline justify-between gap-3 rounded-lg px-2 py-1.5 text-left transition-colors duration-fast ease-standard hover:bg-accent/60 disabled:opacity-50",
            )}
          >
            <span className="shrink-0 font-mono text-sm font-semibold text-primary">{`/${item.command}`}</span>
            {item.description ? (
              <span className="min-w-0 truncate text-xs text-muted-foreground">{item.description}</span>
            ) : null}
          </button>
        ))}
      </div>
    </div>
  );
}

/** HTTPS-only Telegram Mini App launcher sheet displaying the verified host before opening externally. */
export function TelegramWebAppSheet({
  launch,
  onCopyUrl,
  onClose,
}: {
  launch: { readonly title: string; readonly url: string } | undefined;
  onCopyUrl: (url: string) => void;
  onClose: () => void;
}) {
  const safeUrl = launch === undefined ? undefined : safeTelegramWebAppUrl(launch.url);
  const host = safeUrl === undefined ? undefined : hostOfUrl(safeUrl);
  return (
    <Sheet open={launch !== undefined} onOpenChange={(open) => { if (!open) onClose(); }}>
      <SheetContent title={launch?.title || "Telegram Mini App"} closeLabel="Close mini app" className="bottom-0">
        {launch === undefined ? null : safeUrl === undefined ? (
          <div data-telegram-webapp-sheet="" className="flex flex-col gap-3 pb-1">
            <Banner variant="destructive">Mini Apps can only open verified HTTPS links.</Banner>
          </div>
        ) : (
          <div data-telegram-webapp-sheet="" className="flex flex-col gap-4 pb-1">
            <div className="flex items-start gap-2.5 rounded-xl bg-secondary/70 px-3.5 py-3 text-left">
              <ShieldCheck aria-hidden className="mt-0.5 size-4.5 shrink-0 text-primary" />
              <div className="flex min-w-0 flex-1 flex-col gap-0.5">
                <span className="text-xs font-semibold text-foreground">Verified HTTPS Mini App</span>
                <span className="truncate text-sm font-medium text-primary">{host}</span>
                <span className="line-clamp-2 text-xs break-all text-muted-foreground">{safeUrl}</span>
              </div>
            </div>
            <div className="flex flex-wrap items-center gap-2">
              <a
                href={safeUrl}
                target="_blank"
                rel="noopener noreferrer"
                onClick={onClose}
                className={cn(
                  focusRing,
                  "inline-flex min-h-11 flex-1 items-center justify-center gap-2 rounded-full bg-primary px-4 text-sm font-medium text-primary-foreground transition-colors duration-fast ease-standard hover:bg-primary/90",
                )}
              >
                <ExternalLink aria-hidden className="size-4" />
                <span>Open Mini App</span>
              </a>
              <Button variant="secondary" onClick={() => onCopyUrl(safeUrl)}>
                <Copy aria-hidden className="size-4" />
                <span>Copy link</span>
              </Button>
            </div>
          </div>
        )}
      </SheetContent>
    </Sheet>
  );
}

/** Modal dialog shown when a Telegram inline callback returns `alert: true`. */
export function TelegramCallbackAlertDialog({
  alert,
  onClose,
}: {
  alert: { readonly title: string; readonly message: string; readonly url?: string } | undefined;
  onClose: () => void;
}) {
  const safeUrl = alert?.url === undefined ? undefined : safeTelegramLinkUrl(alert.url);
  const external = safeUrl !== undefined && (safeUrl.startsWith("http://") || safeUrl.startsWith("https://"));
  return (
    <Dialog open={alert !== undefined} onOpenChange={(open) => { if (!open) onClose(); }}>
      <DialogContent closeLabel="Dismiss bot alert">
        {alert === undefined ? null : (
          <div data-telegram-callback-alert="" className="flex flex-col gap-4">
            <DialogTitle>{alert.title || "Bot notice"}</DialogTitle>
            <DialogDescription className="text-sm leading-relaxed wrap-anywhere whitespace-pre-line text-foreground">
              {alert.message}
            </DialogDescription>
            <div className="flex items-center justify-end gap-2">
              {safeUrl !== undefined ? (
                <a
                  href={safeUrl}
                  target={external ? "_blank" : undefined}
                  rel={external ? "noopener noreferrer" : undefined}
                  onClick={onClose}
                  className={cn(
                    focusRing,
                    "inline-flex min-h-10 items-center justify-center gap-1.5 rounded-full bg-secondary px-4 text-sm font-medium text-foreground hover:bg-accent",
                  )}
                >
                  <ExternalLink aria-hidden className="size-3.5" />
                  <span>Open link</span>
                </a>
              ) : null}
              <Button variant="primary" onClick={onClose}>OK</Button>
            </div>
          </div>
        )}
      </DialogContent>
    </Dialog>
  );
}
