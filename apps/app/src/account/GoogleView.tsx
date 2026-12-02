// spec/app/account/google.md, "Story: See my Google accounts"; spec/app/account/google.md, "Story: Connect a Google account"; spec/app/account/google.md, "Story: Disconnect a Google account"; spec/app/account/access.md, "Story: Decide what the agent may change in Google"
import { Banner, Button, Card, CardTitle, ConfirmDialog, EmptyState, ListGroup, ListRow, Switch } from "@repo/ui";
import { Effect, Exit } from "effect";
import { Mail, RefreshCw } from "lucide-react";
import { shown } from "../../gen/app__account__access.ts";
import { useMachine as useAccess } from "../../gen/app__account__access.react.ts";
import type { Note } from "../../gen/app__account__google.ts";
import { useMachine as useGoogle } from "../../gen/app__account__google.react.ts";
import { currentSignIn } from "../../gen/app__account__session.ts";
import { useMachine as useSession } from "../../gen/app__account__session.react.ts";
import { type OwnerReauthFailure, type OwnerReauthState, idleOwnerReauthState } from "../platform/index.vibe";
import { untimed } from "../runtime/index.vibe";
import { type Readable, useStore, useTimed } from "../runtime/ui.tsx";
import { GoogleConnectReauth, refreshGoogleAccounts } from "./google.vibe";
import { OwnerReauthDialog } from "./OwnerReauthDialog.tsx";
import { type AccountRuntime, useAccountShelf } from "./useAccount.ts";

const googleNotes: Partial<Record<Note, string>> = {
  Denied: "Google sign-in declined",
  Failed: "Couldn’t connect Google",
  Narrowed: "Fewer Google permissions granted",
  Disconnected: "Google disconnected",
  StillConnected: "Still connected",
  Unconfirmed: "Disconnect unconfirmed",
  CutByRestart: "Rechecking Google…",
};

const reauthFailureNotes: Record<OwnerReauthFailure, string> = {
  TooManyAttempts: "Too many confirmation attempts. Wait a moment and try again.",
  WrongAccount: "Confirm with the same Alpha account signed in on this phone.",
  Unavailable: "Could not send your Alpha confirmation code. Check your connection and try again.",
  Expired: "That code expired. Try again.",
  VerificationFailed: "Could not confirm your Alpha account. Try again.",
};

const idleReauth: Readable<OwnerReauthState> = { snapshot: () => idleOwnerReauthState, subscribe: () => () => undefined };

function useGoogleReauth(runtime: AccountRuntime): { readonly state: OwnerReauthState; readonly failure: OwnerReauthFailure | undefined } {
  const exit = runtime.runSyncExit(GoogleConnectReauth);
  const service = Exit.isSuccess(exit) ? exit.value : undefined;
  const state = useStore(service ?? idleReauth);
  return { state, failure: service?.reauthFailure() };
}

/** Connected Google accounts, OAuth connect/disconnect, and per-sign-in agent write toggles. */
export function GoogleView({ runtime }: { readonly runtime: AccountRuntime }) {
  const session = useTimed(runtime, useSession);
  const google = useTimed(runtime, useGoogle);
  const access = useTimed(runtime, useAccess);
  const shelf = useAccountShelf(runtime);
  const { state: reauth, failure: reauthFailure } = useGoogleReauth(runtime);

  const sesState = session.state;
  const gooState = google.state;
  const accState = access.state;
  if (!sesState || !gooState || !accState) return null;

  const signIn = currentSignIn(sesState);
  const switches = shown(accState);
  const noteText = (gooState.note === "Failed" || gooState.note === "StillConnected") && reauth.kind === "Idle" && reauthFailure !== undefined
    ? reauthFailureNotes[reauthFailure]
    : googleNotes[gooState.note];
  const connectEvent = { type: "connect", read: true, modify: true, send: true, signIn, origin: "ByOwner", now: untimed } as const;
  const refreshEvent = { type: "refresh", signIn } as const;
  const leavingDisplay = shelf.googleAccounts.find((item) => item.id === gooState.leaving);

  return (
    <div className="space-y-3">
      {noteText ? (
        <Banner variant={gooState.note === "Disconnected" ? "info" : "warn"}>{noteText}</Banner>
      ) : null}

      {accState.trouble === "NotSaved" ? (
        <Banner variant="destructive">Couldn’t save access</Banner>
      ) : null}

      {gooState.tab.open && reauth.kind === "Idle" ? (
        <Banner
          variant="info"
          action={<Button size="sm" variant="secondary" onClick={() => { void google.send({ type: "stopWaiting" }); }}>Check accounts</Button>}
        >
          Finish connecting Google in your browser…
        </Banner>
      ) : null}

      <Card className="space-y-2 p-4">
        <div className="flex items-center justify-between gap-2">
          <CardTitle>Google</CardTitle>
          <div className="flex items-center gap-2">
            {(gooState.list.status === "Failed" || gooState.note === "Unconfirmed") && google.can(refreshEvent) ? (
              <Button
                size="sm"
                variant="ghost"
                aria-label="Retry Google accounts"
                onClick={() => { void runtime.runPromise(refreshGoogleAccounts(signIn)); }}
              >
                <RefreshCw aria-hidden className="size-3.5" />
                Retry
              </Button>
            ) : null}
            <Button
              size="sm"
              disabled={!google.can(connectEvent)}
              onClick={() => { void google.send(connectEvent); }}
            >
              Connect Google
            </Button>
          </div>
        </div>
      </Card>

      <ListGroup heading="Connected accounts">
        {gooState.links.length === 0 ? (
          <EmptyState icon={<Mail className="size-5" />} title="No Google accounts" />
        ) : (
          gooState.links.map((link) => {
            const meta = shelf.googleAccounts.find((item) => item.id === link.id);
            const rights = [
              link.read ? "Read" : null,
              link.modify ? "Modify" : null,
              link.send ? "Send" : null,
            ].filter(Boolean).join(" · ") || "Limited";
            return (
              <ListRow
                key={link.id}
                title={meta?.email || `Google #${link.id}`}
                detail={rights}
                trailing={
                  <Button
                    size="sm"
                    variant="ghost"
                    disabled={!google.can({ type: "askDisconnect", account: link.id })}
                    onClick={() => { void google.send({ type: "askDisconnect", account: link.id }); }}
                  >
                    Disconnect
                  </Button>
                }
              />
            );
          })
        )}
      </ListGroup>

      <ListGroup heading="Agent access">
        <ListRow
          title="Gmail changes"
          asChild
          trailing={
            <Switch
              id="account-google-access-mail"
              checked={switches.mail}
              disabled={!access.can({ type: "setAccess", which: "MailChanges", on: !switches.mail, origin: "ByOwner" })}
              onCheckedChange={(checked) => { void access.send({ type: "setAccess", which: "MailChanges", on: checked, origin: "ByOwner" }); }}
            />
          }
        >
          <label htmlFor="account-google-access-mail" />
        </ListRow>
        <ListRow
          title="Calendar edits"
          asChild
          trailing={
            <Switch
              id="account-google-access-calendar"
              checked={switches.calendar}
              disabled={!access.can({ type: "setAccess", which: "CalendarEdits", on: !switches.calendar, origin: "ByOwner" })}
              onCheckedChange={(checked) => { void access.send({ type: "setAccess", which: "CalendarEdits", on: checked, origin: "ByOwner" }); }}
            />
          }
        >
          <label htmlFor="account-google-access-calendar" />
        </ListRow>
      </ListGroup>

      <ConfirmDialog
        open={gooState.review.showing}
        title="Disconnect Google account?"
        confirmLabel="Confirm disconnect"
        cancelLabel="Keep connected"
        destructive
        onConfirm={() => { void google.send({ type: "confirmDisconnect" }); }}
        onCancel={() => { void google.send({ type: "keepAccount" }); }}
      >
        {leavingDisplay?.email
          ? `${leavingDisplay.email} · Pauses Calendar sync & clears cached mail.`
          : "Pauses Calendar sync & clears cached mail."}
      </ConfirmDialog>

      <OwnerReauthDialog
        reauth={reauth}
        target="Google"
        purpose={gooState.work === "Disconnecting" ? "disconnect" : "connect"}
        onVerify={(entered, factor) => { void runtime.runPromise(Effect.flatMap(GoogleConnectReauth, (service) => service.verify(entered, factor))); }}
        onSendSms={() => { void runtime.runPromise(Effect.flatMap(GoogleConnectReauth, (service) => service.sendSms())); }}
        onResend={() => { void runtime.runPromise(Effect.flatMap(GoogleConnectReauth, (service) => service.resend())); }}
        onCancel={() => { void runtime.runPromise(Effect.flatMap(GoogleConnectReauth, (service) => service.cancel())); }}
      />
    </div>
  );
}
