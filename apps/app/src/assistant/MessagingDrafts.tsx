// spec/app/telegram/index.md, "Story: Use my Telegram account on my phone"; spec/app/slack/index.md, "Story: Connect a Slack workspace from my phone"; spec/app/signal/index.md, "An agent-proposed Signal send dispatches only after the owner explicitly approves a pending proposal"
import { Banner, Button, Textarea, cn, focusRing } from "@repo/ui";
import { Layer } from "effect";
import { Hash, MessageCircle, Send } from "lucide-react";
import { useMemo, useState } from "react";
import { useMachine as useShell } from "../../gen/app__shell.react.ts";
import { area, type Resident, type Shown, useStore } from "../runtime/ui.tsx";
import { SignalDesk, type SignalShown } from "../signal/desk.vibe";
import { proposalActionLabel, proposalRequiresText } from "../signal/helpers.ts";
import { SlackDesk, type SlackShown } from "../slack/desk.vibe";
import { TelegramDesk, type TelegramShown } from "../telegram/desk.vibe";

const selectTelegramProposal = (shown: TelegramShown) => shown.proposal;
const selectTelegramDecided = (shown: TelegramShown) => shown.decided;
const selectSignalProposal = (shown: SignalShown) => shown.proposal;
const selectSignalDecided = (shown: SignalShown) => shown.decided;
const selectSlackDrafts = (shown: SlackShown) => shown.drafts;

const secondaryPill = cn(
  focusRing,
  "inline-flex min-h-9 shrink-0 items-center rounded-action bg-accent px-4 text-sm font-semibold text-foreground disabled:cursor-default disabled:opacity-50",
);

/**
 * Inline Telegram, Signal, and Slack send approval cards rendered directly inside Ask Alpha when Ask Alpha is open.
 * Consumes resident `TelegramDesk`, `SignalDesk`, and `SlackDesk` APIs directly so approvals stay synced across chat and the messaging apps.
 */
function MessagingDrafts({ runtime }: Shown<Resident>) {
  const shell = useShell(runtime).state;
  const telegramDesk = useMemo(() => runtime.runSync(TelegramDesk), [runtime]);
  const signalDesk = useMemo(() => runtime.runSync(SignalDesk), [runtime]);
  const slackDesk = useMemo(() => runtime.runSync(SlackDesk), [runtime]);
  const telegramProposal = useStore(telegramDesk.shown, selectTelegramProposal);
  const telegramDecided = useStore(telegramDesk.shown, selectTelegramDecided);
  const signalProposal = useStore(signalDesk.shown, selectSignalProposal);
  const signalDecided = useStore(signalDesk.shown, selectSignalDecided);
  const slackDrafts = useStore(slackDesk.shown, selectSlackDrafts);
  const [edited, setEdited] = useState<Readonly<Record<string, string>>>({});
  const [editing, setEditing] = useState<ReadonlySet<string>>(() => new Set());
  const [approving, setApproving] = useState<ReadonlySet<string>>(() => new Set());
  const [dismissed, setDismissed] = useState<ReadonlySet<string>>(() => new Set());

  const assistantOpen = shell?.assistant === "Sheet" || shell?.assistant === "Full";
  if (!assistantOpen) return null;

  const waitingSlack = slackDrafts.filter((draft) =>
    !dismissed.has(draft.id)
    && (draft.phase === "open" || draft.phase === "posting" || draft.phase === "unconfirmed" || draft.phase === "not_sent"),
  );
  const telegramAlert = telegramProposal === undefined && (telegramDecided === "NotDelivered" || telegramDecided === "Unsure" || telegramDecided === "Stale");
  const signalAlert = signalProposal === undefined && (signalDecided === "NotDelivered" || signalDecided === "Unsure" || signalDecided === "Stale");
  if (telegramProposal === undefined && !telegramAlert && signalProposal === undefined && !signalAlert && waitingSlack.length === 0) return null;

  const toggleEdit = (id: string) => {
    setEditing((current) => {
      const next = new Set(current);
      if (next.has(id)) next.delete(id);
      else next.add(id);
      return next;
    });
  };

  return (
    <>
      {telegramProposal !== undefined ? (
        <section
          role="group"
          aria-label={`Telegram message to ${telegramProposal.title}`}
          data-screen-withheld=""
          data-alpha-review={`assistant-telegram-proposal-${telegramProposal.id}`}
          className="overflow-hidden rounded-tile bg-secondary text-foreground"
        >
          <div className="px-4 pt-3.5 pb-3 text-left">
            <div className="flex items-center gap-2">
              <Send aria-hidden className="size-4 shrink-0 text-alpha" />
              <div className="min-w-0 flex-1 text-sm font-semibold break-words">{`Telegram · ${telegramProposal.title}`}</div>
            </div>
            <p className="mt-2 mb-0 rounded-sm bg-background px-3 py-2.5 text-base leading-details font-medium whitespace-pre-line text-foreground wrap-anywhere ring-1 ring-border ring-inset">
              {telegramProposal.text}
            </p>
          </div>
          <div className="flex items-center justify-end gap-2 border-t border-border/60 px-4 py-2.5">
            <button
              type="button"
              className={secondaryPill}
              onClick={() => { void runtime.runPromise(telegramDesk.decline()); }}
            >
              Decline
            </button>
            <Button
              variant="primary"
              size="sm"
              data-alpha-review-send=""
              disabled={telegramProposal.text.trim() === ""}
              onClick={() => { void runtime.runPromise(telegramDesk.approve()); }}
            >
              Send
            </Button>
          </div>
        </section>
      ) : telegramDecided === "NotDelivered" ? (
        <Banner variant="destructive">Telegram did not send this message.</Banner>
      ) : telegramDecided === "Unsure" || telegramDecided === "Stale" ? (
        <Banner variant="warn">Telegram did not confirm Alpha&apos;s message. Check the chat before sending again.</Banner>
      ) : null}

      {signalProposal !== undefined ? (
        <section
          role="group"
          aria-label={`Signal ${proposalActionLabel(signalProposal.opKind)} for ${signalProposal.title}`}
          data-screen-withheld=""
          data-alpha-review={`assistant-signal-proposal-${signalProposal.id}`}
          className="overflow-hidden rounded-tile bg-secondary text-foreground"
        >
          <div className="px-4 pt-3.5 pb-3 text-left">
            <div className="flex items-center gap-2">
              <MessageCircle aria-hidden className="size-4 shrink-0 text-alpha" />
              <div className="min-w-0 flex-1 text-sm font-semibold break-words">{`Signal · ${signalProposal.title}`}</div>
              <span className="rounded-chip bg-background px-2 py-0.5 text-2xs font-semibold text-muted-foreground">
                {proposalActionLabel(signalProposal.opKind)}
              </span>
            </div>
            {signalProposal.text.trim() !== "" ? (
              <p className="mt-2 mb-0 rounded-sm bg-background px-3 py-2.5 text-base leading-details font-medium whitespace-pre-line text-foreground wrap-anywhere ring-1 ring-border ring-inset">
                {signalProposal.text}
              </p>
            ) : null}
          </div>
          <div className="flex items-center justify-end gap-2 border-t border-border/60 px-4 py-2.5">
            <button
              type="button"
              className={secondaryPill}
              onClick={() => { void runtime.runPromise(signalDesk.decline()); }}
            >
              Decline
            </button>
            <Button
              variant="primary"
              size="sm"
              data-alpha-review-send=""
              disabled={proposalRequiresText(signalProposal.opKind) && signalProposal.text.trim() === ""}
              onClick={() => { void runtime.runPromise(signalDesk.approve()); }}
            >
              {proposalRequiresText(signalProposal.opKind) ? "Send" : proposalActionLabel(signalProposal.opKind)}
            </Button>
          </div>
        </section>
      ) : signalDecided === "NotDelivered" ? (
        <Banner variant="destructive">Signal did not send this message.</Banner>
      ) : signalDecided === "Unsure" || signalDecided === "Stale" ? (
        <Banner variant="warn">Signal did not confirm Alpha&apos;s message. Check the chat before sending again.</Banner>
      ) : null}

      {waitingSlack.map((draft) => {
        const target = `${draft.teamName} · ${draft.destination}`;
        const body = edited[draft.id] ?? draft.text;
        const sending = draft.phase === "posting" || (draft.phase === "open" && approving.has(draft.id));
        const isOpen = draft.phase === "open";
        const isEditing = isOpen && !sending && editing.has(draft.id);
        const approveDraft = () => {
          if (approving.has(draft.id)) return;
          setApproving((current) => new Set(current).add(draft.id));
          void runtime.runPromise(slackDesk.approve(draft.id, draft.revision, body)).finally(() => {
            const drop = (ids: ReadonlySet<string>) => (ids.has(draft.id) ? new Set([...ids].filter((item) => item !== draft.id)) : ids);
            setApproving(drop);
            setEditing(drop);
          });
        };
        const handleDecline = () => {
          if (isOpen && !sending) {
            void runtime.runPromise(slackDesk.decline(draft.id));
          } else {
            setDismissed((current) => new Set(current).add(draft.id));
          }
        };
        return (
          <section
            key={draft.id}
            role="group"
            aria-label={`Slack message to ${target}`}
            data-screen-withheld=""
            data-alpha-review={`assistant-slack-draft-${draft.id}`}
            className="overflow-hidden rounded-tile bg-secondary text-foreground"
          >
            <div className="px-4 pt-3.5 pb-3 text-left">
              <div className="flex items-center gap-2">
                <Hash aria-hidden className="size-4 shrink-0 text-alpha" />
                <div className="min-w-0 flex-1 text-sm font-semibold break-words">{`Slack · ${target}`}</div>
              </div>
              {draft.threadTs !== undefined ? (
                <small className="mt-1 block text-meta text-muted-foreground">In a thread</small>
              ) : null}
              {draft.phase === "not_sent" ? (
                <div className="mt-2"><Banner variant="destructive">Slack did not send this message.</Banner></div>
              ) : draft.phase === "unconfirmed" ? (
                <div className="mt-2"><Banner variant="warn">Slack did not confirm this post. Check the conversation before sending again.</Banner></div>
              ) : null}
              <div className="mt-2">
                {isEditing ? (
                  <Textarea
                    aria-label={`Message to ${target}`}
                    rows={3}
                    className="resize-none bg-background text-base leading-details"
                    value={body}
                    disabled={sending}
                    onChange={(event) => { setEdited((current) => ({ ...current, [draft.id]: event.target.value })); }}
                  />
                ) : (
                  <p className="m-0 rounded-sm bg-background px-3 py-2.5 text-base leading-details font-medium whitespace-pre-line text-foreground wrap-anywhere ring-1 ring-border ring-inset">
                    {body}
                  </p>
                )}
              </div>
            </div>
            <div className="flex items-center justify-end gap-2 border-t border-border/60 px-4 py-2.5">
              <button type="button" disabled={sending} className={secondaryPill} onClick={handleDecline}>
                Decline
              </button>
              {isOpen ? (
                <button type="button" disabled={sending} className={secondaryPill} onClick={() => toggleEdit(draft.id)}>
                  {isEditing ? "Done" : "Edit"}
                </button>
              ) : null}
              {isOpen || sending ? (
                <Button
                  variant="primary"
                  size="sm"
                  data-alpha-review-send=""
                  loading={sending}
                  disabled={body.trim() === ""}
                  onClick={approveDraft}
                >
                  Send
                </Button>
              ) : null}
            </div>
          </section>
        );
      })}
    </>
  );
}

/** Inline Telegram and Slack send approval cards in Ask Alpha (areas.ts), over the resident messaging desks. */
export default area(Layer.empty, MessagingDrafts);
