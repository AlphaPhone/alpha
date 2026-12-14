/* eslint-disable @eslint-react/no-array-index-key -- A reply's blocks and runs are read from its text in order and never move. */
import { type ComponentProps, createContext, Fragment, type KeyboardEvent, type MouseEvent, type PointerEvent as ReactPointerEvent, type ReactNode, useCallback, use, useId, useMemo, useRef, useState } from "react";
import { ArrowLeft, AudioLines, Copy, CornerUpLeft, Ellipsis, GitBranch, Mail, Pencil, Square } from "lucide-react";
import { cn, focusRing } from "../../lib/cn.ts";
import { Mark } from "../Mark.tsx";
import { AssistantAttachmentChip, type AssistantAttachment } from "./AssistantAttachmentChip.tsx";
import { type MessageHold, useMessageText, watchMessageMenu } from "./messagePress.ts";
import { replyMarkdown, type ReplyBlock, type ReplyInline } from "./replyMarkdown.ts";

export type AssistantMessageProps = Omit<ComponentProps<"article">, "children"> & {
  /** Who wrote it: the owner, or Alpha. */
  author: "owner" | "alpha";
  /** What it says. */
  text: string;
  /** Draws the text verbatim when its words came from the phone. */
  literal?: true;
  /** The message this one quotes. */
  quote?: string;
  /** What went with the owner's message. */
  attachments?: AssistantAttachment[];
  /** The cards of Alpha's reply. */
  children?: ReactNode;
  /** Opens an image sent with the message, over the conversation. */
  onPreview?: (id: string) => void;
  /** Quotes the message in the next one. */
  onQuote?: () => void;
  /** Copies the message's text. */
  onCopy?: () => void;
  /** Opens an Inbox review for using Alpha's answer in an email draft. */
  onUseInEmail?: () => void;
  /** Puts the owner's message back in an empty composer to edit and send as a new one. */
  onEditAgain?: () => void;
  /** Takes another conversation from here, with the way back. */
  onFork?: () => void;
  /** Starts or stops reading Alpha's message aloud. */
  onReadAloud?: () => void;
  /** The speaker is reading this message. */
  readAloudActive?: boolean;
  /** Arms the long press on the message's text. */
  hold?: MessageHold;
  /** Opens an https link in Alpha's message. */
  onOpenLink?: (href: string) => void;
  /** Alpha is still writing it: a mark its last line has not closed is held back. */
  streaming?: boolean;
};

/**
 * Whether the conversation showing is held where it is, as while the owner's draft is not yet kept: a new chat is not
 * taken from one of its messages, nor is the original chat gone back to. It is read only by the controls that would
 * leave the conversation, as they are drawn, so a change of it draws no message again.
 */
export const AssistantConversationHeldContext = createContext(false);

const actionItem = cn(focusRing, "flex min-h-11 shrink-0 items-center gap-1.5 rounded-option px-3 text-sm font-semibold whitespace-nowrap focus-visible:-outline-offset-2 active:bg-accent pointer-fine:hover:bg-accent [&_svg]:size-4 [&_svg]:shrink-0");

/** Alpha's words with the model's Markdown marks drawn; an https link opens through `onOpenLink`. */
function ReplyRuns({ runs, onOpenLink }: { runs: readonly ReplyInline[]; onOpenLink?: ((href: string) => void) | undefined }): ReactNode {
  return runs.map((run, index) => {
    switch (run.kind) {
      case "text": return <Fragment key={index}>{run.text}</Fragment>;
      case "strong": return <strong key={index} className="font-semibold"><ReplyRuns runs={run.children} onOpenLink={onOpenLink} /></strong>;
      case "emphasis": return <em key={index}><ReplyRuns runs={run.children} onOpenLink={onOpenLink} /></em>;
      case "code": return <code key={index} className="rounded-sm bg-secondary px-1 font-mono text-sm">{run.text}</code>;
      case "link": return (
        <a key={index} className="pointer-events-auto underline underline-offset-2" href={run.href} target="_blank" rel="noopener noreferrer" onClick={(event) => {
          if (!onOpenLink) return;
          event.preventDefault();
          onOpenLink(run.href);
        }}><ReplyRuns runs={run.children} onOpenLink={onOpenLink} /></a>
      );
    }
  });
}

function ReplyBlocks({ blocks, onOpenLink }: { blocks: readonly ReplyBlock[]; onOpenLink?: ((href: string) => void) | undefined }): ReactNode {
  return blocks.map((block, index) => {
    switch (block.kind) {
      case "paragraph": return <p key={index}>{block.lines.map((line, at) => <Fragment key={at}>{at > 0 ? <br /> : null}<ReplyRuns runs={line} onOpenLink={onOpenLink} /></Fragment>)}</p>;
      case "heading": return <p key={index} className="font-semibold"><ReplyRuns runs={block.words} onOpenLink={onOpenLink} /></p>;
      case "quote": return <blockquote key={index} className="flex flex-col gap-2 border-l-2 border-border pl-3 text-muted-foreground"><ReplyBlocks blocks={block.blocks} onOpenLink={onOpenLink} /></blockquote>;
      case "code": return <pre key={index} className="rounded-md bg-secondary p-3 font-mono text-sm whitespace-pre-wrap wrap-anywhere">{block.text}</pre>;
      case "rule": return <hr key={index} className="border-border" />;
      case "list": {
        const items = block.items.map((item, at) => <li key={at} className="space-y-1 pl-0.5"><ReplyBlocks blocks={item} onOpenLink={onOpenLink} /></li>);
        return block.start === undefined
          ? <ul key={index} className="flex list-disc flex-col gap-1 pl-5">{items}</ul>
          : <ol key={index} start={block.start} className="flex list-decimal flex-col gap-1 pl-5">{items}</ol>;
      }
    }
  });
}

/** Gives focus back to the message whose row of actions `from` is in. */
function refocus(from: HTMLElement) {
  from.closest("article")?.querySelector<HTMLButtonElement>("button[aria-haspopup=menu]")?.focus({ preventScroll: true });
}

/** Moves between the actions of the row with the arrow keys, Home and End, as a menu does; Escape closes it. */
function roam(event: KeyboardEvent<HTMLDivElement>, close: () => void) {
  const items = [...event.currentTarget.querySelectorAll<HTMLElement>("[role=menuitem]")];
  const at = items.indexOf(event.target as HTMLElement);
  const to = { ArrowRight: at + 1, ArrowDown: at + 1, ArrowLeft: at - 1, ArrowUp: at - 1, Home: 0, End: items.length - 1 }[event.key];
  if (event.key === "Escape") {
    event.preventDefault();
    refocus(event.currentTarget);
    close();
  } else if (to !== undefined && items.length) {
    event.preventDefault();
    items[(to + items.length) % items.length]?.focus();
  }
}

type Open = false | "pointer" | "keys" | "more" | "back";

/** Keeps focus where it is as an action is pressed, so the press does not blur the message and close its row first. */
const keepMenuFocus = (event: ReactPointerEvent<HTMLButtonElement> | MouseEvent<HTMLButtonElement>) => event.preventDefault();

/**
 * The row of what can be done with an open message, each action only where it is offered: a new chat from here only
 * while the conversation is not held (`AssistantConversationHeldContext`), which only an open row reads.
 */
function ActionsRow({ rowId, owner, open, setOpen, close, pick, pressMenu, onQuote, onCopy, onUseInEmail, onEditAgain, onFork, onReadAloud, readAloudActive }: Pick<AssistantMessageProps, "onQuote" | "onCopy" | "onUseInEmail" | "onEditAgain" | "onFork" | "onReadAloud"> & {
  rowId: string;
  owner: boolean;
  open: Exclude<Open, false>;
  setOpen: (open: Open) => void;
  close: () => void;
  pick: (event: MouseEvent<HTMLButtonElement>, act: () => void) => void;
  pressMenu: (pressing: boolean) => void;
  readAloudActive: boolean;
}) {
  const held = use(AssistantConversationHeldContext);
  const forkable = held ? undefined : onFork;
  const fork = open === "more" ? forkable : undefined;
  const dismissible = useCallback((node: HTMLDivElement | null) => {
    if (node) return watchMessageMenu(node, close);
  }, [close]);
  const holdMenuPress = () => pressMenu(true);
  const releaseMenuPress = () => pressMenu(false);
  return (
    <div
      ref={dismissible}
      id={rowId}
      role="menu"
      aria-label={fork ? "More message actions" : "Message actions"}
      aria-orientation="horizontal"
      className={cn("flex max-w-full flex-wrap items-center gap-0.5 rounded-md bg-secondary p-1", owner ? "self-end justify-end" : "self-start")}
      onPointerDownCapture={holdMenuPress}
      onMouseDownCapture={holdMenuPress}
      onTouchStartCapture={holdMenuPress}
      onPointerCancelCapture={releaseMenuPress}
      onClickCapture={releaseMenuPress}
      onKeyDown={(event) => roam(event, fork ? () => setOpen("back") : close)}
    >
      {fork ? (
        <>
          <button type="button" role="menuitem" autoFocus className={actionItem} onPointerDown={keepMenuFocus} onMouseDown={keepMenuFocus} onClick={(event) => pick(event, fork)}><GitBranch aria-hidden />New chat from here</button>
          <button type="button" role="menuitem" aria-label="Back to message actions" className={actionItem} onPointerDown={keepMenuFocus} onMouseDown={keepMenuFocus} onClick={() => setOpen("back")}><ArrowLeft aria-hidden /></button>
        </>
      ) : (
        <>
          {[
            onQuote && { key: "reply", act: onQuote, icon: <CornerUpLeft aria-hidden />, text: "Reply" },
            onCopy && { key: "copy", act: onCopy, icon: <Copy aria-hidden />, text: "Copy" },
            onUseInEmail && { key: "email", act: onUseInEmail, icon: <Mail aria-hidden />, text: "Email", label: "Use in email" },
            onReadAloud && { key: "read", act: onReadAloud, icon: readAloudActive ? <Square aria-hidden /> : <AudioLines aria-hidden />, text: "Read aloud", label: readAloudActive ? "Stop reading" : undefined, className: "text-primary" },
            onEditAgain && { key: "edit", act: onEditAgain, icon: <Pencil aria-hidden />, text: "Edit", label: "Edit and resend" },
          ].filter((item) => item !== undefined).map((item, index) => {
            const props = {
              type: "button",
              role: "menuitem",
              autoFocus: open === "keys" && index === 0,
              "aria-label": item.label,
              className: cn(actionItem, item.className),
              onPointerDown: keepMenuFocus,
              onMouseDown: keepMenuFocus,
              onClick: item.key === "read" ? (event) => {
                event.currentTarget.focus({ preventScroll: true });
                item.act();
              } : (event) => pick(event, item.act),
            } satisfies ComponentProps<"button">;
            if (item.key !== "read") return <button key={item.key} {...props}>{item.icon}{item.text}</button>;
            return readAloudActive
              ? <button key={item.key} {...props} data-story='spec/app/voice/output.md, "Story: Listen to a message, a note or a page"' data-quint="stop">{item.icon}{item.text}</button>
              : <button key={item.key} {...props} data-story='spec/app/voice/output.md, "Story: Listen to a message, a note or a page"' data-quint="read">{item.icon}{item.text}</button>;
          })}
          {forkable && <button type="button" role="menuitem" aria-label="More message actions" autoFocus={open === "back"} className={actionItem} onPointerDown={keepMenuFocus} onMouseDown={keepMenuFocus} onClick={() => setOpen("more")}><Ellipsis aria-hidden /></button>}
        </>
      )}
    </div>
  );
}

/**
 * One message of the conversation: the owner's in a quiet bubble at the end, Alpha's as formatted Markdown under its
 * mark with the cards of its reply. Pressing the text opens a row of what can be done with it under the message, each
 * action only where it is offered; a link in the text is its own control beside that press, never inside it
 * (spec/app/assistant/reply.md).
 * @model spec/app/assistant/chats.md
 */
export function AssistantMessage({ author, text, literal, quote, attachments = [], children, onPreview, onQuote, onCopy, onUseInEmail, onEditAgain, onFork, onReadAloud, readAloudActive = false, hold, onOpenLink, streaming = false, className, ...props }: AssistantMessageProps) {
  const owner = author === "owner";
  const shown = useMemo(() => owner || literal
    ? <span className="wrap-anywhere whitespace-pre-line">{text}</span>
    : <span className="flex flex-col gap-3 wrap-anywhere"><ReplyBlocks blocks={replyMarkdown(text, streaming)} onOpenLink={onOpenLink} /></span>,
  [literal, onOpenLink, owner, streaming, text]);
  const bubble = cn("max-w-full text-left text-base", owner ? "rounded-tile rounded-br-box bg-alpha px-4 py-2.75 leading-normal text-alpha-foreground" : "text-body leading-chat");
  const actions = Boolean(onQuote || onCopy || onUseInEmail || onEditAgain || onFork || onReadAloud);
  const [open, setOpen] = useState<Open>(false);
  const rowId = useId();
  const menuPressingRef = useRef(false);
  const close = useCallback(() => {
    menuPressingRef.current = false;
    setOpen(false);
  }, [setOpen]);
  const toggle = useCallback(() => setOpen((was) => (was ? false : "pointer")), [setOpen]);
  const press = useMessageText(actions, hold, { toggle, open: () => setOpen("pointer"), close });
  const pressMenu = useCallback((pressing: boolean) => {
    menuPressingRef.current = pressing;
  }, []);
  const pick = (event: MouseEvent<HTMLButtonElement>, act: () => void) => {
    refocus(event.currentTarget);
    close();
    act();
  };
  return (
    <article
      aria-label={owner ? "You" : "Alpha"}
      onBlur={(event) => {
        if (menuPressingRef.current && event.relatedTarget === null) return;
        if (!(event.relatedTarget instanceof Node && event.currentTarget.contains(event.relatedTarget))) close();
      }}
      className={cn("flex min-w-0 flex-col gap-2", owner ? "ml-auto max-w-4/5 items-end" : "items-start", className)}
      {...props}
    >
      {attachments.length ? (
        <div className={cn("flex max-w-full min-w-0 flex-wrap gap-2", owner && "justify-end")}>
          {attachments.map((attachment) => <AssistantAttachmentChip key={attachment.id} attachment={attachment} onPreview={onPreview && (() => onPreview(attachment.id))} />)}
        </div>
      ) : null}
      {quote ? <p className="line-clamp-2 border-l-2 border-border pl-3 text-sm break-words text-muted-foreground">{quote}</p> : null}
      {text ? (
        <div data-alpha-agent-line="" className="flex max-w-full items-start gap-2.5">
          {owner ? null : <span aria-hidden data-alpha-agent-mark="" className="mt-0.75 flex size-4.5 shrink-0 items-center justify-center overflow-hidden rounded-full bg-alpha text-alpha-foreground"><Mark aria-hidden className="size-full shrink-0 scale-[1.18]" /></span>}
          <div className="relative max-w-full">
            {actions && (
              <button
                type="button"
                aria-haspopup="menu"
                aria-expanded={Boolean(open)}
                aria-controls={open ? rowId : undefined}
                aria-label="Message actions"
                className={cn(focusRing, "pointer-events-none absolute inset-0 min-h-11", owner && "rounded-tile rounded-br-box")}
                onClick={toggle}
                onKeyDown={(event) => {
                  if (event.key !== "Enter" && event.key !== " " && event.key !== "ArrowDown") return;
                  event.preventDefault();
                  setOpen("keys");
                }}
              />
            )}
            <div {...press} data-alpha-message-text="" data-alpha-own-gesture="" className={cn(bubble, "relative select-text", actions && "cursor-pointer")}>{shown}</div>
          </div>
        </div>
      ) : null}
      {text && actions && open ? (
        <ActionsRow rowId={rowId} owner={owner} open={open} setOpen={setOpen} close={close} pick={pick} pressMenu={pressMenu} onQuote={onQuote} onCopy={onCopy} onUseInEmail={onUseInEmail}
          onEditAgain={onEditAgain} onFork={onFork} onReadAloud={onReadAloud} readAloudActive={readAloudActive} />
      ) : null}
      {children ? <div className="flex w-full flex-col gap-3">{children}</div> : null}
    </article>
  );
}
