// spec/app/slack/index.md, "Story: See what changed in Slack while it is open"; spec/app/slack/index.md, "Story: Know who a message mentions"
import { Avatar, Button, ConfirmDialog, cn, focusRing } from "@repo/ui";
import type {
  SlackAttachmentView,
  SlackBlockButtonView,
  SlackBlockView,
  SlackCommandCatalogEntry,
  SlackFileView,
  SlackMessageView,
} from "@elizaos/plugin-slack-client";
import type { MessageBodyPart, MessageMention } from "@repo/ui";
import { ExternalLink, FileText, Terminal } from "lucide-react";
import { Fragment, useState } from "react";
import { safeSlackHttpsUrl, slackMrkdwnParts } from "./format.ts";
import { formatSlackAttachmentSize } from "./mediaUpload.ts";

const URL_IN_TEXT = /https?:\/\/[^\s<>|]+/giu;
const HEX_COLOR = /^#(?:[0-9a-f]{3}|[0-9a-f]{6})$/iu;

function trimLinkPunctuation(raw: string): string {
  const stripped = raw.replace(/[.,!?;:]+$/u, "");
  let depth = 0;
  let end = stripped.length;
  for (let i = 0; i < stripped.length; i += 1) {
    if (stripped[i] === "(") depth += 1;
    else if (stripped[i] === ")") depth -= 1;
  }
  while (depth < 0 && end > 0 && stripped[end - 1] === ")") {
    end -= 1;
    depth += 1;
  }
  return stripped.slice(0, end);
}

function keyedItems<T>(items: readonly T[], baseKey: (item: T) => string): readonly { readonly key: string; readonly item: T }[] {
  const counts = new Map<string, number>();
  return items.map((item) => {
    const base = baseKey(item);
    const seen = (counts.get(base) ?? 0) + 1;
    counts.set(base, seen);
    return { key: seen === 1 ? base : `${base}#${seen}`, item };
  });
}

type LinkedPiece =
  | { readonly kind: "text"; readonly key: number; readonly text: string }
  | { readonly kind: "link"; readonly key: number; readonly label: string; readonly href: string };

function renderLinkedText(text: string): readonly LinkedPiece[] {
  const out: LinkedPiece[] = [];
  let cursor = 0;
  for (const hit of text.matchAll(URL_IN_TEXT)) {
    const index = hit.index;
    if (index === undefined) continue;
    const raw = trimLinkPunctuation(hit[0]);
    const href = safeSlackHttpsUrl(raw);
    if (href === undefined) continue;
    if (index > cursor) out.push({ kind: "text", key: cursor, text: text.slice(cursor, index) });
    out.push({ kind: "link", key: index, label: raw, href });
    cursor = index + raw.length;
  }
  if (cursor < text.length) out.push({ kind: "text", key: cursor, text: text.slice(cursor) });
  return out;
}

function InlineMention({ mention }: { mention: MessageMention }) {
  const className = cn(
    "inline-flex max-w-full items-center gap-1 rounded-full bg-primary/10 py-px pr-1.5 align-baseline font-medium text-primary",
    mention.picture === undefined ? "pl-1.5" : "pl-0.5",
  );
  const avatar = mention.picture === undefined ? null : (
    <Avatar size="xs" name={mention.name} src={mention.picture.src} aria-hidden />
  );
  if (mention.onOpen === undefined) {
    return (
      <span className={className}>
        {avatar}
        <span>@{mention.name}</span>
      </span>
    );
  }
  return (
    <button
      type="button"
      onClick={mention.onOpen}
      className={cn(focusRing, className, "transition-colors duration-fast ease-standard hover:bg-primary/20")}
    >
      {avatar}
      <span>@{mention.name}</span>
    </button>
  );
}

function renderMrkdwnNodes(parts: string | readonly MessageBodyPart[], keyPrefix: string) {
  if (typeof parts === "string") {
    const pieces = renderLinkedText(parts);
    return pieces.map((piece) => (
      piece.kind === "text" ? (
        <Fragment key={`${keyPrefix}-t-${piece.key}`}>{piece.text}</Fragment>
      ) : (
        <a
          key={`${keyPrefix}-l-${piece.key}`}
          href={piece.href}
          target="_blank"
          rel="noopener noreferrer"
          className={cn(focusRing, "wrap-anywhere text-primary underline underline-offset-2")}
        >
          {piece.label}
        </a>
      )
    ));
  }
  return parts.map((part, idx) => {
    const key = `${keyPrefix}-${idx}`;
    if (typeof part === "string") return <Fragment key={key}>{renderMrkdwnNodes(part, key)}</Fragment>;
    if (part.kind === "mention") return <InlineMention key={key} mention={part} />;
    if (part.kind === "bold") return <strong key={key} className="font-semibold">{renderMrkdwnNodes(part.children, key)}</strong>;
    if (part.kind === "italic") return <em key={key} className="italic">{renderMrkdwnNodes(part.children, key)}</em>;
    if (part.kind === "strike") return <del key={key} className="line-through opacity-80">{renderMrkdwnNodes(part.children, key)}</del>;
    if (part.kind === "code") {
      return <code key={key} className="rounded-sm bg-secondary px-1 py-0.5 font-mono text-sm text-foreground">{part.text}</code>;
    }
    if (part.kind === "codeblock") {
      return (
        <span key={key} className="my-1 block overflow-x-auto rounded-md border border-border/70 bg-secondary/80 px-2.5 py-2 font-mono text-xs leading-relaxed whitespace-pre-wrap text-foreground">
          <code>{part.text}</code>
        </span>
      );
    }
    return (
      <span key={key} className="my-0.5 block border-l-2 border-muted-foreground/50 pl-2.5 text-muted-foreground">
        {renderMrkdwnNodes(part.children, key)}
      </span>
    );
  });
}

function MrkdwnSpan({
  text,
  resolveMention,
  className,
}: {
  text: string;
  resolveMention: (member: string, label: string | undefined) => MessageMention;
  className?: string;
}) {
  const parts = slackMrkdwnParts(text, resolveMention);
  return <span className={cn("wrap-anywhere whitespace-pre-line", className)}>{renderMrkdwnNodes(parts, "m")}</span>;
}

function accentBarProps(color: string | undefined): { readonly className: string; readonly style?: { readonly backgroundColor: string } } {
  if (color === "good") return { className: "bg-ok" };
  if (color === "warning") return { className: "bg-warn" };
  if (color === "danger") return { className: "bg-destructive" };
  if (color !== undefined) {
    const candidate = color.startsWith("#") ? color : `#${color}`;
    if (HEX_COLOR.test(candidate)) return { className: "", style: { backgroundColor: candidate } };
  }
  return { className: "bg-primary" };
}

function openSafeExternalUrl(href: string): void {
  window.open(href, "_blank", "noopener,noreferrer");
}

function BlockActionButton({
  button,
  fallbackUrl,
  onConfirmRequest,
  onNotice,
}: {
  button: SlackBlockButtonView;
  fallbackUrl: string | undefined;
  onConfirmRequest: (button: SlackBlockButtonView, targetUrl: string | undefined) => void;
  onNotice: (text: string) => void;
}) {
  const buttonUrl = safeSlackHttpsUrl(button.url);
  const targetUrl = buttonUrl ?? fallbackUrl;
  const variant = button.style === "primary" ? "primary" : button.style === "danger" ? "destructive" : "secondary";
  const hasExternal = buttonUrl !== undefined;

  if (buttonUrl !== undefined && button.confirm === undefined) {
    return (
      <a
        href={buttonUrl}
        target="_blank"
        rel="noopener noreferrer"
        className={cn(
          focusRing,
          "inline-flex min-h-9 items-center gap-1.5 rounded-action px-3 py-1.5 text-sm font-medium transition-colors duration-fast ease-standard",
          button.style === "primary"
            ? "bg-primary text-primary-foreground hover:bg-primary/90"
            : button.style === "danger"
              ? "bg-destructive text-destructive-foreground hover:bg-destructive/90"
              : "border border-border/70 bg-secondary text-secondary-foreground hover:bg-accent",
        )}
      >
        <span>{button.text}</span>
        <ExternalLink aria-hidden className="size-3.5 shrink-0 opacity-80" />
      </a>
    );
  }

  return (
    <Button
      size="sm"
      variant={variant}
      onClick={() => {
        if (button.confirm !== undefined) {
          onConfirmRequest(button, targetUrl);
          return;
        }
        if (targetUrl !== undefined) {
          openSafeExternalUrl(targetUrl);
          return;
        }
        onNotice("Open in Slack to use this action");
      }}
    >
      <span>{button.text}</span>
      {hasExternal ? <ExternalLink aria-hidden className="size-3.5 shrink-0 opacity-80" /> : null}
    </Button>
  );
}

function SlackBlockItem({
  block,
  fallbackUrl,
  resolveMention,
  onConfirmRequest,
  onNotice,
}: {
  block: SlackBlockView;
  fallbackUrl: string | undefined;
  resolveMention: (member: string, label: string | undefined) => MessageMention;
  onConfirmRequest: (button: SlackBlockButtonView, targetUrl: string | undefined) => void;
  onNotice: (text: string) => void;
}) {
  if (block.type === "header") {
    return <h3 className="text-sm leading-snug font-semibold text-foreground wrap-anywhere">{block.text}</h3>;
  }
  if (block.type === "divider") {
    return <hr className="my-1 border-border/60" />;
  }
  if (block.type === "image") {
    const src = safeSlackHttpsUrl(block.imageUrl);
    if (src === undefined) return null;
    return (
      <figure className="flex flex-col gap-1">
        {block.title ? <figcaption className="text-xs font-medium text-muted-foreground">{block.title}</figcaption> : null}
        <img src={src} alt={block.altText} loading="lazy" className="max-h-64 w-full rounded-xl border border-border/50 object-cover" />
      </figure>
    );
  }
  if (block.type === "context") {
    if (block.elements.length === 0) return null;
    const elements = keyedItems(block.elements, (element) => (element.type === "image" ? `img:${element.imageUrl}:${element.altText}` : `txt:${element.text}`));
    return (
      <div className="flex flex-wrap items-center gap-1.5 text-xs text-muted-foreground">
        {elements.map(({ key, item: element }) => {
          if (element.type === "image") {
            const src = safeSlackHttpsUrl(element.imageUrl);
            if (src === undefined) return null;
            return <img key={key} src={src} alt={element.altText} loading="lazy" className="size-4 shrink-0 rounded-sm object-cover" />;
          }
          return <MrkdwnSpan key={key} text={element.text} resolveMention={resolveMention} />;
        })}
      </div>
    );
  }
  if (block.type === "actions") {
    if (block.elements.length === 0) return null;
    const buttons = keyedItems(block.elements, (button) => `${button.actionId}:${button.text}`);
    return (
      <div className="flex flex-wrap items-center gap-2 pt-0.5">
        {buttons.map(({ key, item: button }) => (
          <BlockActionButton
            key={key}
            button={button}
            fallbackUrl={fallbackUrl}
            onConfirmRequest={onConfirmRequest}
            onNotice={onNotice}
          />
        ))}
      </div>
    );
  }
  const accessoryImg = block.accessory?.type === "image" ? safeSlackHttpsUrl(block.accessory.imageUrl) : undefined;
  const sectionFields = block.fields && block.fields.length > 0 ? keyedItems(block.fields, (field) => field) : [];
  return (
    <div className="flex items-start justify-between gap-3">
      <div className="flex min-w-0 flex-1 flex-col gap-1.5">
        {block.text ? <p className="text-sm leading-snug text-foreground"><MrkdwnSpan text={block.text} resolveMention={resolveMention} /></p> : null}
        {sectionFields.length > 0 ? (
          <div className="grid grid-cols-1 gap-x-3 gap-y-1.5 sm:grid-cols-2">
            {sectionFields.map(({ key, item: field }) => (
              <div key={key} className="min-w-0 text-sm leading-snug text-foreground">
                <MrkdwnSpan text={field} resolveMention={resolveMention} />
              </div>
            ))}
          </div>
        ) : null}
      </div>
      {block.accessory?.type === "image" && accessoryImg !== undefined ? (
        <img src={accessoryImg} alt={block.accessory.altText} loading="lazy" className="size-14 shrink-0 rounded-lg border border-border/50 object-cover" />
      ) : block.accessory?.type === "button" ? (
        <div className="shrink-0">
          <BlockActionButton
            button={block.accessory}
            fallbackUrl={fallbackUrl}
            onConfirmRequest={onConfirmRequest}
            onNotice={onNotice}
          />
        </div>
      ) : null}
    </div>
  );
}

function SlackAttachmentCard({
  attachment,
  resolveMention,
}: {
  attachment: SlackAttachmentView;
  resolveMention: (member: string, label: string | undefined) => MessageMention;
}) {
  const bar = accentBarProps(attachment.color);
  const serviceIcon = safeSlackHttpsUrl(attachment.serviceIcon);
  const authorIcon = safeSlackHttpsUrl(attachment.authorIcon);
  const authorLink = safeSlackHttpsUrl(attachment.authorLink);
  const titleLink = safeSlackHttpsUrl(attachment.titleLink) ?? safeSlackHttpsUrl(attachment.fromUrl);
  const imageUrl = safeSlackHttpsUrl(attachment.imageUrl);
  const thumbUrl = imageUrl === undefined ? safeSlackHttpsUrl(attachment.thumbUrl) : undefined;
  const bodyText = attachment.text ?? (attachment.title === undefined && (!attachment.fields || attachment.fields.length === 0) ? attachment.fallback : undefined);

  return (
    <div className="flex flex-col gap-1">
      {attachment.pretext ? (
        <p className="text-sm leading-snug text-foreground">
          <MrkdwnSpan text={attachment.pretext} resolveMention={resolveMention} />
        </p>
      ) : null}
      <div className="relative overflow-hidden rounded-xl border border-border/60 bg-secondary/45 py-2.5 pr-3 pl-3.5">
        <span aria-hidden className={cn("absolute inset-y-0 left-0 w-[3px]", bar.className)} style={bar.style} />
        <div className="flex items-start justify-between gap-3">
          <div className="flex min-w-0 flex-1 flex-col gap-1">
            {attachment.serviceName ? (
              <div className="flex items-center gap-1.5 text-xs font-medium text-muted-foreground">
                {serviceIcon ? <img src={serviceIcon} alt="" aria-hidden loading="lazy" className="size-4 shrink-0 rounded-sm object-cover" /> : null}
                <span className="truncate">{attachment.serviceName}</span>
              </div>
            ) : null}
            {attachment.authorName ? (
              <div className="flex items-center gap-1.5 text-xs font-medium text-muted-foreground">
                {authorIcon ? <img src={authorIcon} alt="" aria-hidden loading="lazy" className="size-4 shrink-0 rounded-full object-cover" /> : null}
                {authorLink ? (
                  <a href={authorLink} target="_blank" rel="noopener noreferrer" className={cn(focusRing, "truncate text-foreground hover:underline")}>
                    {attachment.authorName}
                  </a>
                ) : (
                  <span className="truncate text-foreground">{attachment.authorName}</span>
                )}
              </div>
            ) : null}
            {attachment.title ? (
              titleLink ? (
                <a href={titleLink} target="_blank" rel="noopener noreferrer" className={cn(focusRing, "text-sm leading-snug font-semibold text-primary wrap-anywhere hover:underline")}>
                  {attachment.title}
                </a>
              ) : (
                <p className="text-sm leading-snug font-semibold text-foreground wrap-anywhere">{attachment.title}</p>
              )
            ) : null}
            {bodyText ? (
              <p className="text-sm leading-snug text-foreground/90">
                <MrkdwnSpan text={bodyText} resolveMention={resolveMention} />
              </p>
            ) : null}
            {attachment.fields && attachment.fields.length > 0 ? (
              <div className="grid grid-cols-1 gap-x-3 gap-y-1.5 pt-1 sm:grid-cols-2">
                {keyedItems(attachment.fields, (field) => `${field.title ?? ""}:${field.value ?? ""}`).map(({ key, item: field }) => (
                  <div key={key} className={cn("min-w-0", field.short === false && "sm:col-span-2")}>
                    {field.title ? <p className="text-xs font-semibold text-foreground">{field.title}</p> : null}
                    {field.value ? <p className="text-xs leading-snug text-muted-foreground"><MrkdwnSpan text={field.value} resolveMention={resolveMention} /></p> : null}
                  </div>
                ))}
              </div>
            ) : null}
            {imageUrl ? (
              <img src={imageUrl} alt={attachment.title ?? attachment.serviceName ?? "Attachment preview"} loading="lazy" className="mt-1.5 max-h-56 w-full rounded-lg border border-border/50 object-cover" />
            ) : null}
            {attachment.footer ? <p className="pt-0.5 text-xs text-muted-foreground">{attachment.footer}</p> : null}
          </div>
          {thumbUrl ? (
            <img src={thumbUrl} alt={attachment.title ?? "Preview thumbnail"} loading="lazy" className="size-14 shrink-0 rounded-lg border border-border/50 object-cover" />
          ) : null}
        </div>
      </div>
    </div>
  );
}

function SlackFileCard({ file }: { file: SlackFileView }) {
  const thumbUrl = safeSlackHttpsUrl(file.thumbUrl);
  const permalink = safeSlackHttpsUrl(file.permalink);
  const label = file.title && file.title.trim() !== "" ? file.title : file.name;
  const metaParts = [
    file.fileType ? file.fileType.toUpperCase() : file.mimeType,
    file.size !== undefined && file.size > 0 ? formatSlackAttachmentSize(file.size) : undefined,
  ].filter(Boolean);
  const content = (
    <div className="flex items-center gap-2.5">
      {thumbUrl ? (
        <img src={thumbUrl} alt={label} loading="lazy" className="size-12 shrink-0 rounded-lg border border-border/50 object-cover" />
      ) : (
        <span aria-hidden className="flex size-10 shrink-0 items-center justify-center rounded-lg bg-secondary text-primary">
          <FileText className="size-5" />
        </span>
      )}
      <div className="flex min-w-0 flex-1 flex-col">
        <span className="truncate text-sm font-medium text-foreground">{label}</span>
        {metaParts.length > 0 ? <span className="truncate text-xs text-muted-foreground">{metaParts.join(" - ")}</span> : null}
      </div>
      {permalink ? <ExternalLink aria-hidden className="size-4 shrink-0 text-muted-foreground" /> : null}
    </div>
  );
  if (permalink !== undefined) {
    return (
      <a
        href={permalink}
        target="_blank"
        rel="noopener noreferrer"
        className={cn(focusRing, "block rounded-xl border border-border/60 bg-secondary/45 px-3 py-2 transition-colors duration-fast ease-standard hover:bg-secondary/80")}
      >
        {content}
      </a>
    );
  }
  return <div className="rounded-xl border border-border/60 bg-secondary/45 px-3 py-2">{content}</div>;
}

/** True when a Slack message carries structured Block Kit blocks, attachments, or files beyond plain text. */
export function hasSlackRichContent(message: SlackMessageView): boolean {
  return (message.blocks !== undefined && message.blocks.length > 0)
    || (message.attachments !== undefined && message.attachments.length > 0)
    || (message.files !== undefined && message.files.length > 0);
}

function blocksCarryText(blocks: readonly SlackBlockView[] | undefined): boolean {
  if (blocks === undefined || blocks.length === 0) return false;
  return blocks.some((block) => block.type === "header" || block.type === "section" || block.type === "context");
}

/** Renders a Slack message's lead text (when not superseded by Block Kit text), Block Kit blocks, link unfurls, and file previews. */
export function SlackRichContent({
  message,
  resolveMention,
  onNotice,
}: {
  message: SlackMessageView;
  resolveMention: (member: string, label: string | undefined) => MessageMention;
  onNotice: (text: string) => void;
}) {
  const [confirming, setConfirming] = useState<{ readonly button: SlackBlockButtonView; readonly targetUrl: string | undefined } | undefined>(undefined);
  const fallbackUrl = safeSlackHttpsUrl(message.permalink);
  const showLeadText = message.text.trim() !== "" && !blocksCarryText(message.blocks);

  return (
    <div className="flex min-w-0 flex-col gap-2">
      {showLeadText ? (
        <p className="min-w-0 text-base leading-snug wrap-anywhere whitespace-pre-line">
          <MrkdwnSpan text={message.text} resolveMention={resolveMention} />
        </p>
      ) : null}
      {message.blocks && message.blocks.length > 0 ? (
        <div className="flex min-w-0 flex-col gap-2">
          {keyedItems(message.blocks, (block) => (
            block.blockId
            ?? `${block.type}:${"text" in block ? (block.text ?? "") : "imageUrl" in block ? block.imageUrl : ""}`
          )).map(({ key, item: block }) => (
            <SlackBlockItem
              key={key}
              block={block}
              fallbackUrl={fallbackUrl}
              resolveMention={resolveMention}
              onConfirmRequest={(button, targetUrl) => setConfirming({ button, targetUrl })}
              onNotice={onNotice}
            />
          ))}
        </div>
      ) : null}
      {message.attachments && message.attachments.length > 0 ? (
        <div className="flex min-w-0 flex-col gap-2">
          {keyedItems(message.attachments, (attachment) => (
            `${attachment.titleLink ?? attachment.fromUrl ?? ""}:${attachment.title ?? attachment.pretext ?? attachment.text ?? attachment.fallback ?? "att"}`
          )).map(({ key, item: attachment }) => (
            <SlackAttachmentCard key={key} attachment={attachment} resolveMention={resolveMention} />
          ))}
        </div>
      ) : null}
      {message.files && message.files.length > 0 ? (
        <div className="flex min-w-0 flex-col gap-1.5">
          {message.files.map((file) => (
            <SlackFileCard key={file.id} file={file} />
          ))}
        </div>
      ) : null}
      <ConfirmDialog
        open={confirming !== undefined}
        title={confirming?.button.confirm?.title ?? "Continue?"}
        confirmLabel={confirming?.button.confirm?.confirm ?? "Continue"}
        cancelLabel={confirming?.button.confirm?.deny ?? "Cancel"}
        destructive={confirming?.button.style === "danger"}
        onConfirm={() => {
          const picked = confirming;
          setConfirming(undefined);
          if (picked?.targetUrl !== undefined) {
            openSafeExternalUrl(picked.targetUrl);
          } else {
            onNotice("Open in Slack to use this action");
          }
        }}
        onCancel={() => setConfirming(undefined)}
      >
        {confirming?.button.confirm?.text}
      </ConfirmDialog>
    </div>
  );
}

/** Slash command suggestion tray displayed above the Slack composer when the user types a leading `/`. */
export function SlackCommandTray({
  commands,
  draft,
  onPick,
}: {
  commands: readonly SlackCommandCatalogEntry[];
  draft: string;
  onPick: (value: string) => void;
}) {
  if (!draft.startsWith("/") || /\s/u.test(draft) || commands.length === 0) return null;
  const typed = draft.slice(1).toLowerCase();
  const matching = commands.filter((entry) => entry.name.startsWith(typed));
  if (matching.length === 0) return null;

  return (
    <div
      role="listbox"
      aria-label="Slack slash commands"
      className="mx-auto flex w-full max-w-(--breakpoint-md) flex-col gap-0.5 border-t border-border/60 bg-background px-3 py-1.5"
    >
      {matching.map((entry) => (
        <button
          key={entry.name}
          type="button"
          role="option"
          aria-selected={false}
          onClick={() => onPick(entry.usage.includes("<") ? `/${entry.name} ` : `/${entry.name}`)}
          className={cn(
            focusRing,
            "flex min-h-10 items-center gap-2.5 rounded-xl px-2.5 py-1.5 text-left transition-colors duration-fast ease-standard hover:bg-secondary/80 active:bg-accent",
          )}
        >
          <span aria-hidden className="flex size-7 shrink-0 items-center justify-center rounded-lg bg-secondary text-primary">
            <Terminal className="size-3.5" />
          </span>
          <span className="flex min-w-0 flex-1 flex-col">
            <span className="truncate text-sm font-semibold text-foreground">{entry.usage}</span>
            <span className="truncate text-xs text-muted-foreground">{entry.description}</span>
          </span>
        </button>
      ))}
    </div>
  );
}
