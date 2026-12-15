// spec/app/account/index.md, "Story: Have the agent running"; spec/app/account/records.md, "Story: Restart after a failure that kept records"
import { Banner, Button, Card, CardTitle, ConfirmDialog, StatusDot } from "@repo/ui";
import { ownerIsAsked, seen } from "../../gen/app__account.ts";
import { useMachine as useResident } from "../../gen/app__account.react.ts";
import { phoneMustRestart } from "../../gen/app__account__records.ts";
import { useMachine as useRecords } from "../../gen/app__account__records.react.ts";
import { type AccountRuntime, useAccountShelf } from "./useAccount.ts";
import { From } from "../runtime/index.vibe";

const seenLabels = {
  SeenReady: { dot: "ok" as const, text: "Ready" },
  SeenStarting: { dot: "busy" as const, text: "Starting" },
  SeenRecovering: { dot: "warn" as const, text: "Recovering" },
  SeenStopped: { dot: "off" as const, text: "Stopped" },
  SeenOffline: { dot: "off" as const, text: "Offline" },
};

/** Alpha assistant recovery card and kept-records archive review dialog for Account. */
export function RecordsView({ runtime }: { readonly runtime: AccountRuntime }) {
  const resident = useResident(runtime);
  const records = useRecords(runtime);
  const shelf = useAccountShelf(runtime);
  const resState = resident.state;
  const recState = records.state;
  if (!resState || !recState) return null;

  const held = resState.forSignIn || resState.forKey || resState.forUpdate || resState.erasing;
  const reviewing = resState.phase === "Review";
  if (!ownerIsAsked(resState) && resState.phase !== "Unstopped" && !reviewing && !phoneMustRestart(recState)) {
    return null;
  }

  const status = seenLabels[seen(shelf.online, resState)];
  // spec/app/account/index.md, "Only the owner can start the agent from Account when a retry needs their decision"
  const canStart = resident.can({ type: "start", found: false, origin: "ByOwner" }, "SignInChange");
  const canRetryStop = resident.can({ type: "retryStop" }, "SignInChange");
  const archive = { type: "archive", review: recState.review.ticket, reviewing, held } as const;
  const canArchive = records.can(archive);
  const archiving = recState.attempt.outcome === "Sent";
  const close = () => {
    if (records.can({ type: "closeReview" })) void records.send({ type: "closeReview" });
  };

  return (
    <div className="space-y-3">
      <Card className="space-y-2 p-4">
        <div className="flex items-center justify-between gap-2">
          <CardTitle>Alpha assistant</CardTitle>
          <StatusDot status={status.dot} label={status.text} showLabel />
        </div>
        {ownerIsAsked(resState) ? (
          <Button
            size="sm"
            data-story='spec/app/account/index.md, "Story: Have the agent running"'
            data-quint="start"
            data-screen-observe-only=""
            disabled={!canStart}
            onClick={() => { void resident.send({ type: "start", found: false, origin: "ByOwner" }, From.signInChange); }}
          >
            Start agent
          </Button>
        ) : null}
        {resState.phase === "Unstopped" ? (
          <Button
            size="sm"
            variant="secondary"
            data-screen-observe-only=""
            disabled={!canRetryStop}
            onClick={() => { void resident.send({ type: "retryStop" }, From.signInChange); }}
          >
            Retry stop
          </Button>
        ) : null}
        {reviewing && !recState.showing && !phoneMustRestart(recState) ? (
          <Button
            size="sm"
            variant="secondary"
            disabled={!records.can({ type: "opened" })}
            onClick={() => { void records.send({ type: "opened" }); }}
          >
            Review kept records
          </Button>
        ) : null}
        {phoneMustRestart(recState) ? (
          <Banner variant="destructive">
            Archive unconfirmed. Restart your phone.
          </Banner>
        ) : null}
      </Card>

      <ConfirmDialog
        open={recState.showing && reviewing && (canArchive || archiving)}
        title="Archive kept records?"
        confirmLabel="Archive and restart"
        data-story='spec/app/account/records.md, "Story: Restart after a failure that kept records"' data-quint="archive"
        cancelLabel="Close review"
        destructive
        loading={archiving}
        onConfirm={() => { if (canArchive) void records.send(archive); }}
        onCancel={close}
      >
        {`${recState.kept} ${recState.kept === 1 ? "record" : "records"} kept. Archive and restart.`}
      </ConfirmDialog>
      <ConfirmDialog open={recState.showing && reviewing && !canArchive && !archiving}
        title="Review kept records" cancelLabel="Close review" onCancel={close}>
        {recState.review.status === "Loading" ? "Reading records…" : "Couldn’t confirm the recovery. Close this review and try again."}
      </ConfirmDialog>
    </div>
  );
}
