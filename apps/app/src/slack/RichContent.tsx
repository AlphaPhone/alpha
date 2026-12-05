// spec/app/slack/index.md, "Story: See what changed in Slack while it is open"; spec/app/slack/index.md, "Story: Know who a message mentions"
import { Avatar, Button, ConfirmDialog, Spinner, cn, focusRing } from "@repo/ui";
import type { MessageMention } from "@repo/ui";
import { ExternalLink, FileText, Image as ImageIcon } from "lucide-react";
import { Fragment, type ReactNode, useState } from "react";
import { parseSlackRichNodes, type SlackRichNode } from "./format.ts";
import { formatSlackAttachmentSize } from "./mediaUpload.ts";
import type {
  SlackAttachmentView,
  SlackBlockButtonView,
  SlackBlockView,
  SlackFileView,
  SlackMessageExtras,
} from "./richWire.ts";

export interface SlackRichCallbacks {
  readonly resolveMention: (member: string, label: string | undefined) => MessageMention;
  readonly canOpenChannel: (channelId: string) => boolean;
  readonly onOpenChannel: (channelId: string) => void;
  readonly onOpenUrl: (href: string) => void;
  readonly onBlockActionNotice: (message: string) => void;
  readonly messagePermalink?: string | undefined;
}

function nodeKeyWeight(node: SlackRichNode): number {
  if (typeof node === "string") return node.length;
  if (node.kind === "code" || node.kind === "codeblock") return node.text.length + 2;
  if (node.kind === "mention") return node.member.length + 2;
  if (node.kind === "channel") return node.id.length + node.label.length + 2;
  if (node.kind === "broadcast") return node.label.length + 2;
  if (node.kind === "link") return node.href.length + node.label.length + 2;
  return node.children.reduce((sum, child) => sum + nodeKeyWeight(child) + 1, 1);
}

function MentionChip({ mention }: { mention: MessageMention }) {
  const inner = (
    <>
      {mention.picture ? <Avatar size="xs" name={mention.name} src={mention.picture.src} aria-hidden /> : null}
      <span>@{mention.name}</span>
    </>
  );
  const base = cn(
    "inline-flex max-w-full items-center gap-1 rounded-full bg-primary/12 py-px pr-1.5 align-baseline text-sm font-medium text-primary",
    mention.picture ? "pl-0.5" : "pl-1.5",
  );
  if (!mention.onOpen) return <span className={base}>{inner}</span>;
  return (
    <button
      type="button"
      onClick={mention.onOpen}
      className={cn(
        focusRing,
        base,
        "relative transition-colors duration-fast ease-standard before:absolute before:-inset-x-1 before:-inset-y-2.5 hover:bg-primary/20 active:bg-primary/25 motion-reduce:transition-none",
      )}
    >
      {inner}
    </button>
  );
}

function ChannelChip({ id, label, canOpen, onOpen }: { id: string; label: string; canOpen: boolean; onOpen: (channelId: string) => void }) {
  const base = "inline-flex max-w-full items-center rounded-md bg-primary/10 px-1.5 py-px align-baseline text-sm font-medium text-primary";
  if (!canOpen) return <span className={base}>#{label}</span>;
  return (
    <button
      type="button"
      data-slack-channel-chip={id}
      onClick={() => onOpen(id)}
      className={cn(
        focusRing,
        base,
        "relative transition-colors duration-fast ease-standard before:absolute before:-inset-x-0.5 before:-inset-y-2 hover:bg-primary/20 active:bg-primary/25 motion-reduce:transition-none",
      )}
    >
      <span className="truncate">#{label}</span>
    </button>
  );
}

function BroadcastChip({ label }: { label: string }) {
  return (
    <span
      data-slack-broadcast=""
      className="inline-flex items-center rounded-md bg-warn/20 px-1.5 py-px align-baseline text-sm font-semibold text-foreground"
    >
      @{label}
    </span>
  );
}

function SlackNodeList({ nodes, callbacks }: { nodes: readonly SlackRichNode[]; callbacks: SlackRichCallbacks }) {
  const placed = nodes.reduce<{ readonly at: number; readonly list: readonly { readonly node: SlackRichNode; readonly at: number }[] }>(
    (acc, node) => ({ at: acc.at + nodeKeyWeight(node) + 1, list: [...acc.list, { node, at: acc.at }] }),
    { at: 0, list: [] },
  ).list;
  return (
    <>
      {placed.map(({ node, at }) => {
        if (typeof node === "string") return <Fragment key={at}>{node}</Fragment>;
        if (node.kind === "mention") return <MentionChip key={at} mention={callbacks.resolveMention(node.member, node.label)} />;
        if (node.kind === "broadcast") return <BroadcastChip key={at} label={node.label} />;
        if (node.kind === "channel") {
          return (
            <ChannelChip
              key={at}
              id={node.id}
              label={node.label}
              canOpen={callbacks.canOpenChannel(node.id)}
              onOpen={callbacks.onOpenChannel}
            />
          );
        }
        if (node.kind === "link") {
          return (
            <a
              key={at}
              href={node.href}
              target="_blank"
              rel="noopener noreferrer"
              onClick={(event) => {
                event.stopPropagation();
                if (node.href.startsWith("http://") || node.href.startsWith("https://")) {
                  event.preventDefault();
                  callbacks.onOpenUrl(node.href);
                }
              }}
              className={cn(focusRing, "wrap-anywhere font-medium text-primary underline decoration-primary/45 underline-offset-2 hover:decoration-primary")}
            >
              {node.label}
            </a>
          );
        }
        if (node.kind === "bold") return <strong key={at} className="font-semibold"><SlackNodeList nodes={node.children} callbacks={callbacks} /></strong>;
        if (node.kind === "italic") return <em key={at} className="italic"><SlackNodeList nodes={node.children} callbacks={callbacks} /></em>;
        if (node.kind === "strike") return <del key={at} className="line-through opacity-75"><SlackNodeList nodes={node.children} callbacks={callbacks} /></del>;
        if (node.kind === "code") {
          return (
            <code key={at} className="rounded-sm border border-border/60 bg-secondary/90 px-1 py-px font-mono text-sm text-foreground">
              {node.text}
            </code>
          );
        }
        if (node.kind === "codeblock") {
          return (
            <span
              key={at}
              data-slack-codeblock=""
              className="my-1.5 block overflow-hidden rounded-xl border border-border/70 bg-secondary/75 whitespace-normal"
            >
              {node.language ? (
                <span className="block border-b border-border/60 bg-secondary px-2.5 py-1 font-mono text-2xs font-medium tracking-caps text-muted-foreground uppercase">
                  {node.language}
                </span>
              ) : null}
              <code className="block overflow-x-auto px-2.5 py-2 font-mono text-xs leading-relaxed whitespace-pre text-foreground">
                {node.text}
              </code>
            </span>
          );
        }
        return (
          <span
            key={at}
            data-slack-quote=""
            className="my-1 block border-l-[3px] border-primary/45 pl-2.5 text-muted-foreground"
          >
            <SlackNodeList nodes={node.children} callbacks={callbacks} />
          </span>
        );
      })}
    </>
  );
}

/** Renders Slack mrkdwn into clean, safe pure-React inline and block elements. */
export function SlackRichText({ text, callbacks, className }: {
  text: string;
  callbacks: SlackRichCallbacks;
  className?: string | undefined;
}) {
  const nodes = parseSlackRichNodes(text);
  if (nodes.length === 0) return null;
  return (
    <p className={cn("min-w-0 text-base leading-snug wrap-anywhere whitespace-pre-line text-foreground", className)}>
      <SlackNodeList nodes={nodes} callbacks={callbacks} />
    </p>
  );
}

function SlackFileLink({
  href,
  onOpenUrl,
  className,
  children,
}: {
  href: string | undefined;
  onOpenUrl: (href: string) => void;
  className: string;
  children: ReactNode;
}) {
  if (href === undefined) return <div>{children}</div>;
  return (
    <a
      href={href}
      target="_blank"
      rel="noopener noreferrer"
      onClick={(event) => {
        event.preventDefault();
        event.stopPropagation();
        onOpenUrl(href);
      }}
      className={cn(focusRing, className)}
    >
      {children}
    </a>
  );
}

function SlackFileCards({ files, onOpenUrl }: { files: readonly SlackFileView[]; onOpenUrl: (href: string) => void }) {
  if (files.length === 0) return null;
  return (
    <div data-slack-files="" className="flex flex-col gap-1.5 pt-0.5">
      {files.map((file) => {
        const isImage = file.thumbUrl !== undefined && (file.mimeType?.startsWith("image/") || file.width !== undefined);
        const label = file.title ?? file.name;
        const metaParts = [
          file.fileType ? file.fileType.toUpperCase() : undefined,
          file.size !== undefined ? formatSlackAttachmentSize(file.size) : undefined,
        ].filter(Boolean);
        if (isImage && file.thumbUrl !== undefined) {
          return (
            <SlackFileLink key={file.id} href={file.permalink} onOpenUrl={onOpenUrl} className="block rounded-xl text-left">
              <div className="overflow-hidden rounded-xl border border-border/70 bg-secondary/40">
                <img
                  src={file.thumbUrl}
                  alt={label}
                  loading="lazy"
                  className="max-h-56 w-full object-cover"
                />
                <div className="flex items-center justify-between gap-2 border-t border-border/50 px-2.5 py-1.5 text-xs">
                  <span className="flex min-w-0 items-center gap-1.5 font-medium text-foreground">
                    <ImageIcon aria-hidden className="size-3.5 shrink-0 text-muted-foreground" />
                    <span className="truncate">{label}</span>
                  </span>
                  {metaParts.length > 0 ? <span className="shrink-0 text-muted-foreground tabular-nums">{metaParts.join(" \u00b7 ")}</span> : null}
                </div>
              </div>
            </SlackFileLink>
          );
        }
        return (
          <SlackFileLink
            key={file.id}
            href={file.permalink}
            onOpenUrl={onOpenUrl}
            className="block rounded-xl transition-colors duration-fast ease-standard hover:bg-accent/40"
          >
            <div className="flex items-center gap-2.5 rounded-xl border border-border/70 bg-secondary/45 px-2.5 py-2">
              <span aria-hidden className="flex size-9 shrink-0 items-center justify-center rounded-lg bg-primary/10 text-primary">
                <FileText className="size-4.5" />
              </span>
              <span className="flex min-w-0 flex-1 flex-col">
                <span className="truncate text-sm font-medium text-foreground">{label}</span>
                {metaParts.length > 0 ? <span className="truncate text-xs text-muted-foreground">{metaParts.join(" \u00b7 ")}</span> : null}
              </span>
              {file.permalink ? <ExternalLink aria-hidden className="size-4 shrink-0 text-muted-foreground" /> : null}
            </div>
          </SlackFileLink>
        );
      })}
    </div>
  );
}

function keyedItems<T>(items: readonly T[], baseOf: (item: T) => string): readonly { readonly item: T; readonly key: string }[] {
  const counts = new Map<string, number>();
  return items.map((item) => {
    const base = baseOf(item);
    const seen = counts.get(base) ?? 0;
    counts.set(base, seen + 1);
    return { item, key: seen === 0 ? base : `${base}#${seen}` };
  });
}

function SlackAttachmentCards({ attachments, callbacks }: { attachments: readonly SlackAttachmentView[]; callbacks: SlackRichCallbacks }) {
  if (attachments.length === 0) return null;
  const entries = keyedItems(attachments, (att) => att.titleLink ?? att.fromUrl ?? att.title ?? att.fallback ?? "att");
  return (
    <div data-slack-attachments="" className="flex flex-col gap-2 pt-0.5">
      {entries.map(({ item: attachment, key }) => {
        const authorLabel = attachment.authorName ?? attachment.serviceName;
        const authorIcon = attachment.authorIcon ?? attachment.serviceIcon;
        const linkHref = attachment.titleLink ?? attachment.fromUrl;
        const bodyText = attachment.text ?? (attachment.title === undefined ? attachment.fallback : undefined);
        const fields = keyedItems(attachment.fields ?? [], (field) => `${field.title ?? ""}:${field.value ?? ""}`);
        return (
          <div key={key} className="flex flex-col gap-1">
            {attachment.pretext ? <SlackRichText text={attachment.pretext} callbacks={callbacks} className="text-sm text-muted-foreground" /> : null}
            <div
              data-slack-attachment-card=""
              className="relative overflow-hidden rounded-xl border border-border/70 bg-secondary/35 pl-3 pr-3 py-2.5"
            >
              <span
                aria-hidden
                className="absolute inset-y-0 left-0 w-[3px] bg-primary"
                style={attachment.color ? { backgroundColor: attachment.color } : undefined}
              />
              <div className="flex items-start gap-2.5">
                <div className="flex min-w-0 flex-1 flex-col gap-1">
                  {authorLabel ? (
                    <div className="flex min-w-0 items-center gap-1.5 text-xs font-medium text-muted-foreground">
                      {authorIcon ? <img src={authorIcon} alt="" aria-hidden className="size-4 shrink-0 rounded-sm object-cover" /> : null}
                      {attachment.authorLink ? (
                        <a
                          href={attachment.authorLink}
                          target="_blank"
                          rel="noopener noreferrer"
                          onClick={(event) => { event.preventDefault(); event.stopPropagation(); callbacks.onOpenUrl(attachment.authorLink!); }}
                          className={cn(focusRing, "truncate hover:underline")}
                        >
                          {authorLabel}
                        </a>
                      ) : (
                        <span className="truncate">{authorLabel}</span>
                      )}
                      {attachment.serviceName && attachment.authorName && attachment.serviceName !== attachment.authorName ? (
                        <span className="shrink-0 opacity-75">{"\u00b7"} {attachment.serviceName}</span>
                      ) : null}
                    </div>
                  ) : null}
                  {attachment.title ? (
                    linkHref ? (
                      <a
                        href={linkHref}
                        target="_blank"
                        rel="noopener noreferrer"
                        onClick={(event) => { event.preventDefault(); event.stopPropagation(); callbacks.onOpenUrl(linkHref); }}
                        className={cn(focusRing, "text-sm leading-snug font-semibold text-primary hover:underline")}
                      >
                        {attachment.title}
                      </a>
                    ) : (
                      <p className="text-sm leading-snug font-semibold text-foreground">{attachment.title}</p>
                    )
                  ) : null}
                  {bodyText ? <SlackRichText text={bodyText} callbacks={callbacks} className="text-sm leading-snug text-foreground/90" /> : null}
                  {fields.length > 0 ? (
                    <div className="grid grid-cols-2 gap-x-3 gap-y-1.5 pt-1">
                      {fields.map(({ item: field, key: fieldKey }) => (
                        <div key={fieldKey} className={cn("min-w-0", field.short === false && "col-span-2")}>
                          {field.title ? <p className="text-xs font-semibold text-foreground">{field.title}</p> : null}
                          {field.value ? <SlackRichText text={field.value} callbacks={callbacks} className="text-xs text-muted-foreground" /> : null}
                        </div>
                      ))}
                    </div>
                  ) : null}
                </div>
                {attachment.thumbUrl && !attachment.imageUrl ? (
                  <img
                    src={attachment.thumbUrl}
                    alt={attachment.title ?? "Preview"}
                    loading="lazy"
                    className="size-16 shrink-0 rounded-lg border border-border/60 object-cover"
                  />
                ) : null}
              </div>
              {attachment.imageUrl ? (
                <img
                  src={attachment.imageUrl}
                  alt={attachment.title ?? "Attachment preview"}
                  loading="lazy"
                  className="mt-2 max-h-48 w-full rounded-lg border border-border/50 object-cover"
                />
              ) : null}
              {attachment.footer ? (
                <p className="mt-1.5 text-xs text-muted-foreground">{attachment.footer}</p>
              ) : null}
            </div>
          </div>
        );
      })}
    </div>
  );
}

function SlackBlockButton({
  button,
  callbacks,
}: {
  button: SlackBlockButtonView;
  callbacks: SlackRichCallbacks;
}) {
  const [confirmOpen, setConfirmOpen] = useState(false);
  const [busy, setBusy] = useState(false);
  const [feedback, setFeedback] = useState<string | undefined>(undefined);

  const variant = button.style === "primary" ? "primary" : button.style === "danger" ? "destructive" : "secondary";

  const execute = () => {
    if (button.url !== undefined) {
      callbacks.onOpenUrl(button.url);
      return;
    }
    setBusy(true);
    const notice = callbacks.messagePermalink !== undefined
      ? `"${button.text}" requires Slack app - open in Slack to run.`
      : `"${button.text}" is only interactive inside Slack's first-party app.`;
    setFeedback(notice);
    callbacks.onBlockActionNotice(notice);
    setBusy(false);
  };

  return (
    <>
      <div className="flex flex-col items-start gap-1">
        <Button
          size="sm"
          variant={variant}
          disabled={busy}
          data-slack-block-button={button.actionId}
          onClick={(event) => {
            event.stopPropagation();
            if (button.confirm !== undefined) {
              setConfirmOpen(true);
              return;
            }
            execute();
          }}
          className="h-8 rounded-lg px-2.5 text-xs font-medium"
        >
          {busy ? <Spinner size="sm" aria-hidden className="size-3.5" /> : null}
          <span>{button.text}</span>
          {button.url !== undefined ? <ExternalLink aria-hidden className="size-3 opacity-80" /> : null}
        </Button>
        {feedback ? (
          <div className="flex flex-wrap items-center gap-1.5 text-xs text-muted-foreground">
            <span>{feedback}</span>
            {callbacks.messagePermalink ? (
              <button
                type="button"
                onClick={(event) => {
                  event.stopPropagation();
                  callbacks.onOpenUrl(callbacks.messagePermalink!);
                }}
                className={cn(focusRing, "font-medium text-primary underline underline-offset-2")}
              >
                Open in Slack
              </button>
            ) : null}
          </div>
        ) : null}
      </div>
      {button.confirm !== undefined ? (
        <ConfirmDialog
          open={confirmOpen}
          title={button.confirm.title}
          confirmLabel={button.confirm.confirm}
          cancelLabel={button.confirm.deny}
          destructive={button.style === "danger"}
          onConfirm={() => {
            setConfirmOpen(false);
            execute();
          }}
          onCancel={() => setConfirmOpen(false)}
        >
          {button.confirm.text}
        </ConfirmDialog>
      ) : null}
    </>
  );
}

function SlackBlockKit({ blocks, callbacks }: { blocks: readonly SlackBlockView[]; callbacks: SlackRichCallbacks }) {
  if (blocks.length === 0) return null;
  const blockEntries = keyedItems(blocks, (block) => block.blockId ?? block.type);
  return (
    <div data-slack-blocks="" className="flex flex-col gap-2 rounded-xl border border-border/70 bg-secondary/30 p-3">
      {blockEntries.map(({ item: block, key }) => {
        if (block.type === "divider") return <hr key={key} className="border-border/60" />;
        if (block.type === "header") {
          return <h3 key={key} className="text-base leading-snug font-semibold tracking-tight text-foreground">{block.text}</h3>;
        }
        if (block.type === "image") {
          return (
            <figure key={key} className="flex flex-col gap-1">
              {block.title ? <figcaption className="text-xs font-medium text-muted-foreground">{block.title}</figcaption> : null}
              <img src={block.imageUrl} alt={block.altText} loading="lazy" className="max-h-56 w-full rounded-lg border border-border/50 object-cover" />
            </figure>
          );
        }
        if (block.type === "context") {
          const contextItems = keyedItems(block.elements, (el) => (el.type === "image" ? el.imageUrl : el.text));
          return (
            <div key={key} className="flex flex-wrap items-center gap-1.5 text-xs text-muted-foreground">
              {contextItems.map(({ item: el, key: elKey }) => (
                el.type === "image" ? (
                  <img key={elKey} src={el.imageUrl} alt={el.altText} className="size-4 shrink-0 rounded-sm object-cover" />
                ) : (
                  <SlackRichText key={elKey} text={el.text} callbacks={callbacks} className="text-xs text-muted-foreground" />
                )
              ))}
            </div>
          );
        }
        if (block.type === "actions") {
          return (
            <div key={key} className="flex flex-wrap items-start gap-2 pt-0.5">
              {block.elements.map((btn) => (
                <SlackBlockButton key={btn.actionId} button={btn} callbacks={callbacks} />
              ))}
            </div>
          );
        }
        const sectionFields = keyedItems(block.fields ?? [], (field) => field);
        return (
          <div key={key} className="flex items-start gap-2.5">
            <div className="flex min-w-0 flex-1 flex-col gap-1.5">
              {block.text ? <SlackRichText text={block.text} callbacks={callbacks} className="text-sm leading-snug" /> : null}
              {sectionFields.length > 0 ? (
                <div className="grid grid-cols-2 gap-x-3 gap-y-1.5">
                  {sectionFields.map(({ item: field, key: fieldKey }) => (
                    <SlackRichText key={fieldKey} text={field} callbacks={callbacks} className="text-xs leading-snug" />
                  ))}
                </div>
              ) : null}
            </div>
            {block.accessory?.type === "image" ? (
              <img
                src={block.accessory.imageUrl}
                alt={block.accessory.altText}
                loading="lazy"
                className="size-14 shrink-0 rounded-lg border border-border/60 object-cover"
              />
            ) : block.accessory?.type === "button" ? (
              <div className="shrink-0">
                <SlackBlockButton button={block.accessory} callbacks={callbacks} />
              </div>
            ) : null}
          </div>
        );
      })}
    </div>
  );
}

/** Unified rich content renderer for one Slack message: mrkdwn text, files, link unfurl attachments, and Block Kit blocks. */
export function SlackMessageContent({
  text,
  extras,
  callbacks,
}: {
  text: string;
  extras: SlackMessageExtras | undefined;
  callbacks: SlackRichCallbacks;
}) {
  const files = extras?.files ?? [];
  const attachments = extras?.attachments ?? [];
  const blocks = extras?.blocks ?? [];
  return (
    <div className="flex min-w-0 flex-col gap-1.5">
      {text !== "" ? <SlackRichText text={text} callbacks={callbacks} /> : null}
      {files.length > 0 ? <SlackFileCards files={files} onOpenUrl={callbacks.onOpenUrl} /> : null}
      {attachments.length > 0 ? <SlackAttachmentCards attachments={attachments} callbacks={callbacks} /> : null}
      {blocks.length > 0 ? <SlackBlockKit blocks={blocks} callbacks={callbacks} /> : null}
    </div>
  );
}
