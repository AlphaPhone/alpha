// spec/app/passwords/index.md, "Story: Unlock my passwords"; spec/app/passwords/index.md, "Story: Add, change and delete a password"; spec/app/passwords/index.md, "Story: Recover a damaged vault"; spec/app/passwords/index.md, "Story: Fill passwords in"
import { Banner, Button, Card, ConfirmDialog, EmptyState, ListGroup, ListRow, SearchField, Sheet, SheetContent, Spinner, StatusDot } from "@repo/ui";
import { Effect } from "effect";
import { KeyRound, Lock, Plus, ShieldAlert, Unlock, X } from "lucide-react";
import { useMemo, useSyncExternalStore } from "react";
import { useMachine as usePasswords } from "../../gen/app__passwords.react.ts";
import { useMachine as useLayers } from "../../gen/app__shell__layers.react.ts";
import { listed, top } from "../../gen/app__shell__layers.ts";
import type { Resident, Shown } from "../runtime/ui.tsx";
import { EntryEditor } from "./EntryEditor.tsx";
import { PasswordVault, matchingPasswords, passwordsLayer } from "./passwords.vibe";

const noticeText: Record<string, string | undefined> = {
  Quiet: undefined,
  Expired: "Vault locked",
  Failed: "Couldn’t read vault",
  Saved: "Saved",
  Removed: "Deleted",
  ResetDone: "Vault reset",
  Unsure: "Change unconfirmed",
  Filled: "Filled",
};

const serviceLabel: Record<string, string> = {
  Unknown: "Checking autofill",
  Unsupported: "Autofill unsupported",
  Alpha: "Alpha autofill",
  Other: "Other autofill",
  NoService: "Autofill off",
};

type PasswordsHook = ReturnType<typeof usePasswords>;

function PasswordsBody({ runtime, machine }: { runtime: Shown<Resident>["runtime"]; machine: PasswordsHook }) {
  const { state, can, send } = machine;
  const vault = useMemo(() => runtime.runSync(Effect.flatMap(PasswordVault, (found) => Effect.succeed(found))), [runtime]);
  const snap = useSyncExternalStore((listener) => vault.subscribe(listener), () => vault.snapshot(), () => vault.snapshot());
  if (!state) return null;

  const shownNotice = noticeText[state.notice];
  const filtered = matchingPasswords(snap.entries, state.query);

  return (
    <div className="flex flex-col gap-4">
      {shownNotice ? <Banner variant={state.notice === "Failed" || state.notice === "Unsure" ? "warn" : "info"}>{shownNotice}</Banner> : null}

      {state.damaged ? (
        <EmptyState icon={<ShieldAlert className="text-destructive" />} title="Vault key lost">
          {can({ type: "askReset" }) ? (
            <Button variant="destructive" onClick={() => void send({ type: "askReset" })}>Reset vault</Button>
          ) : null}
        </EmptyState>
      ) : null}

      <ConfirmDialog
        open={state.reset.showing}
        onCancel={() => { if (can({ type: "cancelReset" })) void send({ type: "cancelReset" }); }}
        title="Reset vault?"
        confirmLabel="Reset vault"
        destructive
        onConfirm={() => { if (can({ type: "confirmReset" })) void send({ type: "confirmReset" }); }}
      >
        Erases all saved passwords.
      </ConfirmDialog>

      {!state.damaged && state.lock !== "Unlocked" ? (
        <EmptyState icon={<Lock />} title="Vault locked">
          {state.lock === "Unlocking" ? (
            <Spinner label="Unlocking vault" />
          ) : can({ type: "unlock" }) ? (
            <Button variant="primary" onClick={() => void send({ type: "unlock" })}>
              <Unlock className="mr-1.5 size-4" aria-hidden />
              Unlock passwords
            </Button>
          ) : null}
        </EmptyState>
      ) : null}

      {state.lock === "Unlocked" ? (
        <div className="flex flex-col gap-3">
          <div className="flex flex-wrap items-center gap-2">
            {can({ type: "openNew" }) ? (
              <Button variant="primary" size="sm" onClick={() => {
                vault.resetDraft();
                void send({ type: "openNew" });
              }}>
                <Plus className="mr-1 size-4" aria-hidden />
                Add password
              </Button>
            ) : null}
            {can({ type: "lockNow" }) ? (
              <Button variant="secondary" size="sm" onClick={() => void send({ type: "lockNow" })}>
                <Lock className="mr-1 size-4" aria-hidden />
                Lock
              </Button>
            ) : null}
            {state.count > 0 ? (
              <span className="ms-auto text-caption text-muted-foreground tabular-nums">{filtered.length}</span>
            ) : null}
          </div>

          {state.entry.form !== "Closed" ? (
            <Card>
              <EntryEditor
                state={state}
                draft={snap.draft}
                can={can}
                send={send}
                onDraftChange={(patch) => vault.setDraft(patch)}
              />
            </Card>
          ) : null}

          {state.listing.status === "Loading" ? (
            <Spinner label="Loading saved passwords" className="self-center" />
          ) : (
            <>
              <SearchField
                aria-label="Search passwords"
                value={state.query}
                onValueChange={(query) => { if (can({ type: "search", query })) void send({ type: "search", query }); }}
                placeholder="Search"
              />
              {state.count === 0 ? (
                <EmptyState icon={<KeyRound />} title="No saved passwords" />
              ) : filtered.length === 0 ? (
                <EmptyState icon={<KeyRound />} title="No matches" />
              ) : (
                <ListGroup aria-label="Saved passwords">
                  {filtered.map((entry) => (
                    <ListRow
                      key={entry.id}
                      aria-label={entry.name}
                      title={entry.name}
                      detail={[entry.username, entry.websites.join(", ")].filter(Boolean).join(" · ")}
                      onClick={() => {
                        if (!can({ type: "openEdit" })) return;
                        vault.resetDraft(entry);
                        void send({ type: "openEdit" });
                      }}
                    />
                  ))}
                </ListGroup>
              )}
            </>
          )}
        </div>
      ) : null}

      <Card className="flex-row items-center justify-between">
        <StatusDot
          status={state.service === "Alpha" ? "ok" : state.service === "Unknown" ? "busy" : "off"}
          label={serviceLabel[state.service] ?? "Autofill"}
          showLabel
        />
        {can({ type: "useForAutofill" }) ? (
          <Button variant="outline" size="sm" onClick={() => void send({ type: "useForAutofill" })}>
            Use for autofill
          </Button>
        ) : null}
      </Card>
    </div>
  );
}

/** Browser autofill bar offered strictly for the focused site's saved credentials. */
export function AutofillPrompt({ runtime }: { runtime: Shown<Resident>["runtime"] }) {
  const { state, can, send } = usePasswords(runtime);
  const vault = useMemo(() => runtime.runSync(Effect.flatMap(PasswordVault, (found) => Effect.succeed(found))), [runtime]);
  const snap = useSyncExternalStore((listener) => vault.subscribe(listener), () => vault.snapshot(), () => vault.snapshot());
  if (!state || !state.browserFill || state.field === 0 || !state.foreground) return null;
  const origin = state.field;
  const host = snap.origins.get(origin) ?? `site #${origin}`;
  const fillEv = { type: "fill", origin } as const;
  if (!can(fillEv)) return null;
  return (
    <div role="region" aria-label="Password autofill" className="fixed inset-x-4 bottom-20 z-toast flex items-center justify-between gap-3 rounded-tile bg-card px-4 py-3 text-card-foreground shadow-md">
      <div className="flex min-w-0 items-center gap-2">
        <KeyRound className="size-4 shrink-0 text-primary" aria-hidden />
        <span className="truncate text-sm font-medium">{host}</span>
      </div>
      <Button variant="primary" size="sm" onClick={() => void send(fillEv)}>Fill password</Button>
    </div>
  );
}

/** Overlay area for the Password Manager sheet and Browser autofill prompt. */
export function PasswordsOverlay({ runtime }: Shown<Resident>) {
  const layers = useLayers(runtime);
  const passwordsMachine = usePasswords(runtime);
  const isListed = layers.state ? listed(layers.state, passwordsLayer) : false;
  const isTop = layers.state ? top(layers.state).id === passwordsLayer : false;
  const closeLayer = { type: "closeLayer", id: passwordsLayer } as const;
  const onClose = () => { if (layers.can(closeLayer)) void layers.send(closeLayer); };

  return (
    <>
      {isListed && passwordsMachine.state ? (
        <Sheet open={isTop} onOpenChange={(open) => { if (!open) onClose(); }}>
          <SheetContent
            title="Password manager"
            className="max-h-dvh max-w-105 gap-3 overflow-y-auto bg-background px-6 pt-8 pb-7 text-foreground"
            actions={<Button variant="secondary" onClick={onClose}>Done</Button>}
          >
            <Button variant="ghost" size="icon" aria-label="Close Password manager" className="absolute top-6 right-5 size-10" onClick={onClose}>
              <X />
            </Button>
            <PasswordsBody runtime={runtime} machine={passwordsMachine} />
          </SheetContent>
        </Sheet>
      ) : null}
      <AutofillPrompt runtime={runtime} />
    </>
  );
}
