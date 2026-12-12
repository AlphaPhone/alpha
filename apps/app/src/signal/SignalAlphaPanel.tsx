// spec/app/signal/index.md, "Story: Share bounded Signal context with Ask Alpha only on non-sensitive authenticated views"; spec/app/signal/index.md, "Ask Alpha receives Signal context only when authenticated, not on a sensitive surface, and Signal sharing is allowed"
import type { SignalChat } from "@elizaos/plugin-signal-client";
import type { Effect } from "effect";
import {
  Banner,
  Button,
  Input,
  Mark,
  Sheet,
  SheetContent,
  Spinner,
  cn,
} from "@repo/ui";
import { ArrowUp, Lock, Sparkles, Square } from "lucide-react";
import { useState } from "react";
import { signalAlphaContextAllowed, signalPrimaryCanLinkCompanion, signalShowsChats } from "../../gen/app__signal.ts";
import { isSignalShownSensitive, type SignalDesk, type SignalShown } from "./desk.vibe";
import { SignalProposalCard } from "./Sheets.tsx";

type RunDesk = (work: (desk: SignalDesk.Shape) => Effect.Effect<unknown, never, never>) => void;

/** Embedded Ask Alpha drawer inside Signal wired to Alpha's real agent runtime (`TurnController`). */
export function SignalAlphaPanel({
  open,
  shown,
  activeChat,
  onOpenChange,
  onEditProposal,
  runDesk,
}: {
  readonly open: boolean;
  readonly shown: SignalShown;
  readonly activeChat: SignalChat | undefined;
  readonly onOpenChange: (open: boolean) => void;
  readonly onEditProposal?: (() => void) | undefined;
  readonly runDesk: RunDesk;
}) {
  const [draft, setDraft] = useState("");
  const stage = shown.status?.auth.stage ?? "SignedOut";
  const mode = shown.status?.auth.mode ?? "NoMode";
  const authenticated = shown.status !== undefined && signalShowsChats(stage);
  const sensitive = isSignalShownSensitive(shown);
  const contextAllowed = signalAlphaContextAllowed(authenticated, sensitive, shown.alpha.shareAllowed);
  const canLinkCompanion = signalPrimaryCanLinkCompanion(stage, mode);

  const contextLabel = !contextAllowed
    ? "Private"
    : activeChat !== undefined
      ? `Signal · ${activeChat.title}`
      : "Signal · Chats";

  const quickChips: ReadonlyArray<{ readonly label: string; readonly prompt: string }> = [
    { label: "Summarize unread", prompt: "Summarize unread Signal messages" },
    { label: "Draft reply", prompt: activeChat ? `Draft reply to ${activeChat.title}` : "Draft a Signal reply" },
    { label: "Search", prompt: activeChat ? `Search Signal in ${activeChat.title}` : "Search my Signal messages" },
    ...(activeChat ? [{ label: "Set 24h timer", prompt: `Set 24h disappearing timer in ${activeChat.title}` }] : []),
    ...(canLinkCompanion && activeChat === undefined ? [{ label: "Link device", prompt: "Help me link a companion Signal device" }] : []),
  ];

  const sendPrompt = (text: string) => {
    const trimmed = text.trim();
    if (trimmed === "" || shown.alpha.replying) return;
    setDraft("");
    runDesk((desk) => desk.askAlpha(trimmed));
  };

  return (
    <Sheet open={open} onOpenChange={onOpenChange}>
      <SheetContent
        title={(
          <span className="flex items-center gap-2.5">
            <span className="flex size-8 shrink-0 items-center justify-center rounded-full bg-alpha text-alpha-foreground">
              <Mark aria-hidden className="size-6" />
            </span>
            <span>Ask Alpha</span>
          </span>
        )}
        closeLabel="Close Ask Alpha"
        className="bottom-0 max-h-[82dvh]"
        data-signal-alpha-panel=""
        data-screen-withheld=""
      >
        <div className="flex flex-col gap-3">
          <div className="flex items-center gap-2">
            <span
              data-signal-alpha-context=""
              className={cn(
                "inline-flex items-center gap-1.5 rounded-chip px-3 py-1 text-xs font-semibold",
                contextAllowed ? "bg-primary/15 text-primary" : "bg-secondary text-muted-foreground",
              )}
            >
              {!contextAllowed ? <Lock aria-hidden className="size-3.5" /> : <Sparkles aria-hidden className="size-3.5" />}
              {contextLabel}
            </span>
          </div>

          <div className="flex flex-wrap gap-1.5" aria-label="Quick Signal prompts">
            {quickChips.map((chip) => (
              <Button
                key={chip.label}
                variant="secondary"
                size="sm"
                className="min-h-11 gap-1.5 rounded-chip px-3 text-xs"
                disabled={shown.alpha.replying}
                onClick={() => sendPrompt(chip.prompt)}
              >
                <Sparkles aria-hidden className="size-3.5 text-primary" />
                {chip.label}
              </Button>
            ))}
          </div>

          {shown.alpha.error ? <Banner variant="warn">{shown.alpha.error}</Banner> : null}

          {shown.proposal !== undefined ? (
            <SignalProposalCard
              proposal={shown.proposal}
              compact
              onApprove={() => runDesk((desk) => desk.approve(shown.proposal))}
              onDecline={() => runDesk((desk) => desk.decline(shown.proposal))}
              onEdit={onEditProposal}
            />
          ) : null}

          {shown.alpha.messages.length > 0 || shown.alpha.replying ? (
            <ol
              aria-label="Ask Alpha Signal transcript"
              className="flex max-h-64 min-h-16 flex-col gap-2 overflow-y-auto py-1"
            >
              {shown.alpha.messages.map((line) => (
                <li
                  key={line.id}
                  className={cn(
                    "max-w-[88%] rounded-tile px-3.5 py-2.5 text-sm whitespace-pre-line wrap-anywhere",
                    line.role === "user"
                      ? "self-end bg-primary text-primary-foreground"
                      : "self-start bg-secondary text-secondary-foreground",
                  )}
                >
                  {line.text}
                </li>
              ))}
              {shown.alpha.replying ? (
                <li className="flex items-center gap-2 self-start rounded-tile bg-secondary px-3.5 py-2.5 text-sm text-secondary-foreground">
                  {shown.alpha.preview !== "" ? (
                    <span>{shown.alpha.preview}</span>
                  ) : (
                    <>
                      <Spinner size="sm" label="Alpha is thinking" />
                      <span className="text-muted-foreground">Thinking…</span>
                    </>
                  )}
                </li>
              ) : null}
            </ol>
          ) : null}

          <form
            className="flex items-center gap-2 pt-1"
            onSubmit={(event) => {
              event.preventDefault();
              sendPrompt(draft);
            }}
          >
            <Input
              aria-label="Ask Alpha in Signal"
              placeholder="Ask Alpha about Signal"
              value={draft}
              disabled={shown.alpha.replying}
              onChange={(event) => setDraft(event.target.value)}
            />
            {shown.alpha.replying ? (
              <Button
                type="button"
                variant="secondary"
                size="icon"
                aria-label="Stop Alpha reply"
                className="size-11 shrink-0 rounded-full"
                onClick={() => runDesk((desk) => desk.stopAlpha())}
              >
                <Square aria-hidden className="size-4" />
              </Button>
            ) : (
              <Button
                type="submit"
                variant="primary"
                size="icon"
                aria-label="Send to Alpha"
                className="size-11 shrink-0 rounded-full"
                disabled={draft.trim() === ""}
              >
                <ArrowUp aria-hidden className="size-4" />
              </Button>
            )}
          </form>
        </div>
      </SheetContent>
    </Sheet>
  );
}
