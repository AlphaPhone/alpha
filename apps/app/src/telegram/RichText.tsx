// spec/app/telegram/index.md, "Story: Use my Telegram account on my phone"
import { cn, focusRing } from "@repo/ui";
import { Check, Copy } from "lucide-react";
import { Fragment, type MouseEvent, type ReactNode, useState } from "react";
import { type TelegramEntityType, type TelegramMessageEntity, parseSafeHttpUrl } from "./stage3.ts";

/** Interactive handlers invoked when the user taps rich-text entities inside a Telegram message. */
export interface RichTextHandlers {
  readonly onMentionClick?: ((username: string) => void) | undefined;
  readonly onMentionUserClick?: ((userId: number, label: string) => void) | undefined;
  readonly onCommandClick?: ((command: string) => void) | undefined;
  readonly onHashtagClick?: ((tag: string) => void) | undefined;
  readonly onCopyCode?: ((code: string) => void) | undefined;
}

type StyledSegment = {
  readonly start: number;
  readonly end: number;
  readonly text: string;
  readonly entities: readonly TelegramMessageEntity[];
};

const FALLBACK_TOKEN_RE = /(https?:\/\/[^\s<>|]+)|((?:^|[\s([{"'])@[A-Za-z][A-Za-z0-9_]{3,31}\b)|((?:^|[\s([{"'])\/[A-Za-z][A-Za-z0-9_]{0,31}(?:@[A-Za-z][A-Za-z0-9_]{2,31})?\b)|((?:^|[\s([{"'])#[A-Za-z0-9_]{1,64}\b)/giu;
const SAFE_EMAIL_RE = /^[^\s@<>]+@[^\s@<>]+\.[^\s@<>]+$/u;
const SAFE_PHONE_RE = /^\+?[0-9][0-9\s().-]{4,24}$/u;

function trimUrlSuffix(candidate: string): string {
  let clean = candidate.replace(/[.,!?;:]+$/u, "");
  while (clean.endsWith(")")) {
    const opens = (clean.match(/\(/gu) ?? []).length;
    const closes = (clean.match(/\)/gu) ?? []).length;
    if (closes <= opens) break;
    clean = clean.slice(0, -1);
  }
  return clean;
}

function isLowSurrogate(text: string, index: number): boolean {
  if (index <= 0 || index >= text.length) return false;
  const code = text.charCodeAt(index);
  return code >= 0xdc00 && code <= 0xdfff;
}

function clampEntity(text: string, entity: TelegramMessageEntity): TelegramMessageEntity | undefined {
  let start = Math.max(0, Math.min(text.length, entity.offset));
  let end = Math.max(start, Math.min(text.length, entity.offset + entity.length));
  if (isLowSurrogate(text, start)) start -= 1;
  if (isLowSurrogate(text, end)) end += 1;
  if (end <= start) return undefined;
  return { ...entity, offset: start, length: end - start };
}

/** Synthesizes fallback URL, `@mention`, `/command`, and `#hashtag` entities when the backend omits `entities`. */
function parseFallbackEntities(text: string): readonly TelegramMessageEntity[] {
  const out: TelegramMessageEntity[] = [];
  for (const hit of text.matchAll(FALLBACK_TOKEN_RE)) {
    const matchIndex = hit.index;
    if (matchIndex === undefined) continue;
    if (hit[1] !== undefined) {
      const clean = trimUrlSuffix(hit[1]);
      if (parseSafeHttpUrl(clean) !== undefined) {
        out.push({ type: "url", offset: matchIndex, length: clean.length });
      }
      continue;
    }
    const raw = hit[2] ?? hit[3] ?? hit[4];
    if (raw === undefined) continue;
    const lead = raw.search(/[@/#]/u);
    if (lead < 0) continue;
    const token = raw.slice(lead);
    const offset = matchIndex + lead;
    const type: TelegramEntityType = hit[2] !== undefined ? "mention" : hit[3] !== undefined ? "botCommand" : "hashtag";
    out.push({ type, offset, length: token.length });
  }
  return out;
}

/** Returns whether `text` carries explicit Stage 3A entities or fallback interactive tokens. */
export function hasRichTextContent(text: string, entities?: readonly TelegramMessageEntity[]): boolean {
  if (text === "") return false;
  if (entities !== undefined && entities.length > 0) return true;
  return parseFallbackEntities(text).length > 0;
}

/** Splits `text` at every UTF-16 entity boundary so nested and overlapping entities never drop or duplicate characters. */
function segmentRichText(text: string, entities: readonly TelegramMessageEntity[]): readonly StyledSegment[] {
  const clamped = entities
    .map((one) => clampEntity(text, one))
    .filter((one): one is TelegramMessageEntity => one !== undefined);
  if (clamped.length === 0) {
    return text === "" ? [] : [{ start: 0, end: text.length, text, entities: [] }];
  }
  const points = new Set<number>([0, text.length]);
  for (const entity of clamped) {
    points.add(entity.offset);
    points.add(entity.offset + entity.length);
  }
  const sorted = [...points].sort((a, b) => a - b);
  const segments: StyledSegment[] = [];
  for (let index = 0; index + 1 < sorted.length; index += 1) {
    const start = sorted[index];
    const end = sorted[index + 1];
    if (start === undefined || end === undefined || end <= start) continue;
    const active = clamped.filter((entity) => entity.offset <= start && entity.offset + entity.length >= end);
    segments.push({ start, end, text: text.slice(start, end), entities: active });
  }
  return segments;
}

function stopBubbleTap(event: MouseEvent<HTMLElement>): void {
  event.stopPropagation();
}

function SpoilerSpan({ children, inverted }: { children: ReactNode; inverted: boolean }) {
  const [revealed, setRevealed] = useState(false);
  return (
    <button
      type="button"
      data-telegram-spoiler={revealed ? "revealed" : "hidden"}
      aria-pressed={revealed}
      aria-label={revealed ? "Hide spoiler" : "Reveal spoiler"}
      onClick={(event) => {
        stopBubbleTap(event);
        setRevealed((current) => !current);
      }}
      className={cn(
        focusRing,
        "inline rounded-sm px-1 transition-colors duration-fast ease-standard",
        revealed
          ? inverted
            ? "bg-primary-foreground/15 text-primary-foreground"
            : "bg-muted/60 text-foreground"
          : inverted
            ? "bg-primary-foreground/35 text-transparent select-none hover:bg-primary-foreground/45"
            : "bg-muted-foreground/30 text-transparent select-none hover:bg-muted-foreground/40",
      )}
    >
      {children}
    </button>
  );
}

function PreCodeBlock({
  code,
  language,
  inverted,
  onCopyCode,
}: {
  code: string;
  language?: string | undefined;
  inverted: boolean;
  onCopyCode?: ((code: string) => void) | undefined;
}) {
  const [copied, setCopied] = useState(false);
  return (
    <span
      data-telegram-pre=""
      className={cn(
        "my-1.5 block overflow-hidden rounded-lg border text-left",
        inverted ? "border-primary-foreground/25 bg-primary-foreground/12" : "border-border/70 bg-background/80",
      )}
    >
      <span
        className={cn(
          "flex items-center justify-between gap-2 border-b px-2.5 py-1 text-2xs font-medium",
          inverted ? "border-primary-foreground/20 text-primary-foreground/80" : "border-border/60 text-muted-foreground",
        )}
      >
        <span className="truncate font-mono lowercase">{language ?? "code"}</span>
        {onCopyCode ? (
          <button
            type="button"
            aria-label="Copy code block"
            onClick={(event) => {
              stopBubbleTap(event);
              onCopyCode(code);
              setCopied(true);
            }}
            className={cn(
              focusRing,
              "inline-flex items-center gap-1 rounded-sm px-1.5 py-0.5 transition-colors duration-fast ease-standard",
              inverted ? "hover:bg-primary-foreground/20" : "hover:bg-accent hover:text-foreground",
            )}
          >
            {copied ? <Check aria-hidden className="size-3" /> : <Copy aria-hidden className="size-3" />}
            <span>{copied ? "Copied" : "Copy"}</span>
          </button>
        ) : null}
      </span>
      <code className="block overflow-x-auto px-2.5 py-2 font-mono text-xs leading-relaxed whitespace-pre">
        {code}
      </code>
    </span>
  );
}

function wrapInlineStyles(content: ReactNode, entities: readonly TelegramMessageEntity[], inverted: boolean): ReactNode {
  let node = content;
  for (const entity of entities) {
    if (entity.type === "code") {
      node = (
        <code
          className={cn(
            "rounded-sm px-1 py-0.5 font-mono text-sm",
            inverted ? "bg-primary-foreground/18 text-primary-foreground" : "bg-muted text-foreground",
          )}
        >
          {node}
        </code>
      );
    } else if (entity.type === "bold") {
      node = <strong className="font-semibold">{node}</strong>;
    } else if (entity.type === "italic") {
      node = <em className="italic">{node}</em>;
    } else if (entity.type === "underline") {
      node = <span className="underline decoration-current underline-offset-2">{node}</span>;
    } else if (entity.type === "strike") {
      node = <del className="line-through opacity-80">{node}</del>;
    } else if (entity.type === "spoiler") {
      node = <SpoilerSpan inverted={inverted}>{node}</SpoilerSpan>;
    } else if (entity.type === "customEmoji") {
      node = <span data-telegram-custom-emoji={entity.documentId ?? ""}>{node}</span>;
    }
  }
  return node;
}

function renderInteractiveSegment(
  segment: StyledSegment,
  inverted: boolean,
  handlers: RichTextHandlers,
): ReactNode {
  const linkClass = cn(
    focusRing,
    "wrap-anywhere rounded-sm underline underline-offset-2 transition-opacity duration-fast ease-standard hover:opacity-80",
    inverted ? "text-primary-foreground" : "text-primary",
  );
  const tokenClass = cn(
    focusRing,
    "inline rounded-sm font-medium transition-opacity duration-fast ease-standard hover:underline",
    inverted ? "text-primary-foreground underline underline-offset-2" : "text-primary",
  );
  const styled = wrapInlineStyles(segment.text, segment.entities, inverted);
  const textUrl = segment.entities.find((one) => one.type === "textUrl" && one.url !== undefined);
  if (textUrl?.url !== undefined) {
    return (
      <a href={textUrl.url} target="_blank" rel="noopener noreferrer" onClick={stopBubbleTap} className={linkClass}>
        {styled}
      </a>
    );
  }
  const urlEntity = segment.entities.find((one) => one.type === "url");
  if (urlEntity !== undefined) {
    const href = parseSafeHttpUrl(segment.text);
    if (href !== undefined) {
      return (
        <a href={href} target="_blank" rel="noopener noreferrer" onClick={stopBubbleTap} className={linkClass}>
          {styled}
        </a>
      );
    }
  }
  const mentionName = segment.entities.find((one) => one.type === "mentionName" && one.userId !== undefined);
  if (mentionName?.userId !== undefined && handlers.onMentionUserClick !== undefined) {
    const userId = mentionName.userId;
    return (
      <button
        type="button"
        data-telegram-entity="mentionName"
        onClick={(event) => {
          stopBubbleTap(event);
          handlers.onMentionUserClick?.(userId, segment.text);
        }}
        className={tokenClass}
      >
        {styled}
      </button>
    );
  }
  const mention = segment.entities.find((one) => one.type === "mention");
  if (mention !== undefined && handlers.onMentionClick !== undefined) {
    const handle = segment.text.trim();
    return (
      <button
        type="button"
        data-telegram-entity="mention"
        onClick={(event) => {
          stopBubbleTap(event);
          handlers.onMentionClick?.(handle);
        }}
        className={tokenClass}
      >
        {styled}
      </button>
    );
  }
  const command = segment.entities.find((one) => one.type === "botCommand");
  if (command !== undefined && handlers.onCommandClick !== undefined) {
    const cmd = segment.text.trim();
    return (
      <button
        type="button"
        data-telegram-entity="botCommand"
        onClick={(event) => {
          stopBubbleTap(event);
          handlers.onCommandClick?.(cmd);
        }}
        className={cn(tokenClass, "font-mono text-sm")}
      >
        {styled}
      </button>
    );
  }
  const tag = segment.entities.find((one) => one.type === "hashtag" || one.type === "cashtag");
  if (tag !== undefined && handlers.onHashtagClick !== undefined) {
    const value = segment.text.trim();
    return (
      <button
        type="button"
        data-telegram-entity={tag.type}
        onClick={(event) => {
          stopBubbleTap(event);
          handlers.onHashtagClick?.(value);
        }}
        className={tokenClass}
      >
        {styled}
      </button>
    );
  }
  const email = segment.entities.find((one) => one.type === "email");
  if (email !== undefined && SAFE_EMAIL_RE.test(segment.text.trim())) {
    return (
      <a href={`mailto:${segment.text.trim()}`} onClick={stopBubbleTap} className={linkClass}>
        {styled}
      </a>
    );
  }
  const phone = segment.entities.find((one) => one.type === "phone");
  if (phone !== undefined && SAFE_PHONE_RE.test(segment.text.trim())) {
    const cleanPhone = segment.text.trim().replace(/[^\d+]/gu, "");
    return (
      <a href={`tel:${cleanPhone}`} onClick={stopBubbleTap} className={linkClass}>
        {styled}
      </a>
    );
  }
  return styled;
}

type BlockGroup =
  | { readonly kind: "pre"; readonly key: string; readonly code: string; readonly language?: string | undefined }
  | { readonly kind: "blockquote"; readonly key: string; readonly segments: readonly StyledSegment[] }
  | { readonly kind: "inline"; readonly key: string; readonly segments: readonly StyledSegment[] };

function groupSegmentsIntoBlocks(segments: readonly StyledSegment[]): readonly BlockGroup[] {
  const blocks: BlockGroup[] = [];
  for (const segment of segments) {
    const pre = segment.entities.find((one) => one.type === "pre");
    if (pre !== undefined) {
      const prev = blocks.at(-1);
      if (prev?.kind === "pre" && prev.key === `pre:${pre.offset}:${pre.length}`) {
        blocks[blocks.length - 1] = { ...prev, code: prev.code + segment.text };
      } else {
        blocks.push({ kind: "pre", key: `pre:${pre.offset}:${pre.length}`, code: segment.text, language: pre.language });
      }
      continue;
    }
    const quote = segment.entities.find((one) => one.type === "blockquote");
    if (quote !== undefined) {
      const key = `quote:${quote.offset}:${quote.length}`;
      const prev = blocks.at(-1);
      if (prev?.kind === "blockquote" && prev.key === key) {
        blocks[blocks.length - 1] = { ...prev, segments: [...prev.segments, segment] };
      } else {
        blocks.push({ kind: "blockquote", key, segments: [segment] });
      }
      continue;
    }
    const prev = blocks.at(-1);
    if (prev?.kind === "inline") {
      blocks[blocks.length - 1] = { ...prev, segments: [...prev.segments, segment] };
    } else {
      blocks.push({ kind: "inline", key: `inline:${segment.start}`, segments: [segment] });
    }
  }
  return blocks;
}

/**
 * Telegram UTF-16 rich-text renderer supporting all 18 Stage 3A entity types (nested and overlapping),
 * tap-to-reveal spoilers, copyable fenced code blocks, blockquotes, and interactive `@mention`, `/command`,
 * `#hashtag`, and validated link spans with automatic plain-text fallback parsing when entities are absent.
 */
export function RichText({
  text,
  entities,
  inverted = false,
  handlers = {},
}: {
  text: string;
  entities?: readonly TelegramMessageEntity[] | undefined;
  inverted?: boolean | undefined;
  handlers?: RichTextHandlers | undefined;
}) {
  if (text === "") return null;
  const activeEntities = entities !== undefined && entities.length > 0 ? entities : parseFallbackEntities(text);
  const segments = segmentRichText(text, activeEntities);
  const blocks = groupSegmentsIntoBlocks(segments);

  return (
    <div
      data-alpha-telegram-rich-text=""
      className="min-w-0 text-base leading-snug wrap-anywhere whitespace-pre-line"
    >
      {blocks.map((block) => {
        if (block.kind === "pre") {
          return (
            <PreCodeBlock
              key={block.key}
              code={block.code}
              language={block.language}
              inverted={inverted}
              onCopyCode={handlers.onCopyCode}
            />
          );
        }
        if (block.kind === "blockquote") {
          return (
            <span
              key={block.key}
              data-telegram-blockquote=""
              className={cn(
                "my-1 block rounded-r-md border-l-2 py-1 pr-2 pl-2.5 text-sm leading-snug",
                inverted
                  ? "border-primary-foreground/75 bg-primary-foreground/12 text-primary-foreground/95"
                  : "border-primary bg-primary/8 text-foreground/90",
              )}
            >
              {block.segments.map((seg) => (
                <Fragment key={`${seg.start}-${seg.end}`}>
                  {renderInteractiveSegment(seg, inverted, handlers)}
                </Fragment>
              ))}
            </span>
          );
        }
        return (
          <Fragment key={block.key}>
            {block.segments.map((seg) => (
              <Fragment key={`${seg.start}-${seg.end}`}>
                {renderInteractiveSegment(seg, inverted, handlers)}
              </Fragment>
            ))}
          </Fragment>
        );
      })}
    </div>
  );
}
