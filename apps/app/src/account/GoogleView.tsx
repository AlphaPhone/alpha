// spec/app/account/google.md, "Story: See my Google accounts"; spec/app/account/google.md, "Story: Connect a Google account"; spec/app/account/google.md, "Story: Disconnect a Google account"; spec/app/account/access.md, "Story: Decide what the agent may change in Google"
import { Banner, Button, Card, CardTitle, ConfirmDialog, EmptyState, ListGroup, ListRow, Switch } from "@repo/ui";
import { Mail, RefreshCw } from "lucide-react";
import { shown } from "../../gen/app__account__access.ts";
import { useMachine as useAccess } from "../../gen/app__account__access.react.ts";
import type { Note } from "../../gen/app__account__google.ts";
import { useMachine as useGoogle } from "../../gen/app__account__google.react.ts";
import { currentSignIn } from "../../gen/app__account__session.ts";
import { useMachine as useSession } from "../../gen/app__account__session.react.ts";
import { From, untimed } from "../runtime/index.vibe";
import { useTimed } from "../runtime/ui.tsx";
import { refreshGoogleAccounts } from "./google.vibe";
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

/** Connected Google accounts, OAuth connect/disconnect, and per-sign-in agent write toggles. */
export function GoogleView({ runtime }: { readonly runtime: AccountRuntime }) {
  const session = useTimed(runtime, useSession);
  const google = useTimed(runtime, useGoogle);
  const access = useTimed(runtime, useAccess);
  const shelf = useAccountShelf(runtime);

  const sesState = session.state;
  const gooState = google.state;
  const accState = access.state;
  if (!sesState || !gooState || !accState) return null;

  const signIn = currentSignIn(sesState);
  const signedOut = sesState.known && signIn === 0;
  const switches = shown(accState);
  const signedIn = signIn > 0 && shelf.identity !== undefined && shelf.identity.id === sesState.account;
  const existingDrive = gooState.links.some((link) => link.driveWrite) ? "manage" : gooState.links.some((link) => link.driveRead) ? "read" : undefined;
  const existingMail = gooState.links.some((link) => link.read || link.modify || link.send)
    || shelf.googleAccounts.some((link) => (link.mailCapabilities?.length ?? 0) > 0);
  const noteText = googleNotes[gooState.note];
  const connectEvent = { type: "connect", read: true, modify: true, send: true, driveRead: false, driveWrite: false, signIn, origin: "ByOwner", now: untimed } as const;
  const readDrive = { ...connectEvent, read: false, modify: false, send: false, driveRead: true };
  const manageDrive = { ...readDrive, driveWrite: true };
  const refreshEvent = { type: "refresh", signIn } as const;
  const leavingDisplay = shelf.googleAccounts.find((item) => item.id === gooState.leaving);

  return (
    <div className="space-y-3" data-screen-withheld="">
      {noteText ? (
        <Banner variant={gooState.note === "Disconnected" ? "info" : "warn"}>{noteText}</Banner>
      ) : null}

      {accState.trouble === "NotSaved" ? (
        <Banner variant="destructive">Couldn’t save access</Banner>
      ) : null}

      {gooState.tab.open ? (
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
              disabled={!signedIn || !google.can(connectEvent)}
              onClick={() => { void google.send(connectEvent); }}
            >
              Connect Google
            </Button>
          </div>
        </div>
        {signedIn ? (
          <>
            <p className="text-sm text-muted-foreground">
              Connect Google requests Gmail and Calendar access.
              {existingDrive === "manage" ? " It also keeps Drive read and write access." : existingDrive === "read" ? " It also keeps Drive read access." : null}
            </p>
            <div className="flex flex-wrap gap-2">
              {existingDrive !== "manage" ? (
                <Button size="sm" variant="secondary" disabled={!google.can(readDrive)} onClick={() => { void google.send(readDrive); }}>
                  Connect Drive for reading
                </Button>
              ) : null}
              <Button size="sm" variant="secondary" disabled={!google.can(manageDrive)} onClick={() => { void google.send(manageDrive); }}>
                Connect Drive for reading and writing
              </Button>
            </div>
            <p className="text-sm text-muted-foreground">
              {existingMail ? "Drive connections also request existing Gmail access and Calendar permissions. " : null}
              To let Alpha change files, turn on Drive changes below.
            </p>
          </>
        ) : null}
        {signedOut ? (
          <p className="text-sm text-muted-foreground">
            Sign in to your Alpha account to connect Google for Gmail, Calendar, and Drive. Your on-device AI model stays separate.
          </p>
        ) : null}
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
              link.driveWrite ? "Drive" : link.driveRead ? "Drive (read-only)" : null,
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
                    disabled={!signedIn || !meta?.grantId || !google.can({ type: "askDisconnect", account: link.id })}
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
              disabled={!signedIn || !access.can({ type: "setAccess", which: "MailChanges", on: !switches.mail }, "Owner")}
              onCheckedChange={(checked) => { void access.send({ type: "setAccess", which: "MailChanges", on: checked }, From.owner); }}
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
              disabled={!signedIn || !access.can({ type: "setAccess", which: "CalendarEdits", on: !switches.calendar }, "Owner")}
              onCheckedChange={(checked) => { void access.send({ type: "setAccess", which: "CalendarEdits", on: checked }, From.owner); }}
            />
          }
        >
          <label htmlFor="account-google-access-calendar" />
        </ListRow>
        <ListRow
          title="Drive changes"
          asChild
          trailing={
            <Switch
              id="account-google-access-drive"
              checked={switches.drive}
              disabled={!signedIn || !access.can({ type: "setAccess", which: "DriveChanges", on: !switches.drive }, "Owner")}
              onCheckedChange={(checked) => { void access.send({ type: "setAccess", which: "DriveChanges", on: checked }, From.owner); }}
            />
          }
        >
          <label htmlFor="account-google-access-drive" />
        </ListRow>
      </ListGroup>

      <ConfirmDialog screen="withheld"
        open={gooState.review.showing}
        title="Disconnect Google account?"
        confirmLabel="Confirm disconnect"
        cancelLabel="Keep connected"
        destructive
        onConfirm={() => { void google.send({ type: "confirmDisconnect" }); }}
        onCancel={() => { void google.send({ type: "keepAccount" }); }}
      >
        {leavingDisplay?.email
          ? `${leavingDisplay.email} · Pauses Calendar sync & clears cached mail and offline Drive files.`
          : "Pauses Calendar sync & clears cached mail and offline Drive files."}
      </ConfirmDialog>
    </div>
  );
}
