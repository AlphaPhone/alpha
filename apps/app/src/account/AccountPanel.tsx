// spec/app/account/session.md, "Story: Hold the account signed in"; spec/app/account/session.md, "Story: Sign out"; spec/app/account/session.md, "Story: Renew my sign-in"; spec/app/account/session.md, "Alpha asks for a sign-in only when the phone has said none is saved and neither the owner's own key nor on-device AI is in use"
import { Banner, Button, Card, CardTitle, ConfirmDialog, ListRow, Spinner, StatusDot, Tabs, TabsContent, TabsList, TabsTrigger } from "@repo/ui";
import { Cpu } from "lucide-react";
import { useCallback, useRef } from "react";
import { renewOffered, type Trouble as SessionTrouble } from "../../gen/app__account__session.ts";
import { useMachine as useSession } from "../../gen/app__account__session.react.ts";
import { useMachine as useSignIn } from "../../gen/app__account__signIn.react.ts";
import { giveAccountSection } from "../assistant/account-context.ts";
import { type AiMode, iosOnDeviceEngine, isIOS } from "../platform/index.vibe";
import { untimed } from "../runtime/index.vibe";
import { useStore, useTimed } from "../runtime/ui.tsx";
import { BillingView } from "./BillingView.tsx";
import { AccountShelf } from "./bridge.vibe";
import { openBillingOffers } from "./machines.vibe";
import { GoogleView } from "./GoogleView.tsx";
import type { Profile } from "./profile.vibe";
import { type AccountSection, shownSection } from "./sections.vibe";
import { ProviderView, formatLocalModelName, useIosLiveAiSummary } from "./ProviderView.tsx";
import { RecordsView } from "./RecordsView.tsx";
import { SignInView } from "./SignInView.tsx";
import { type AccountRuntime, useAccountShelf, useAccountTime } from "./useAccount.ts";

const sessionTroubles: Partial<Record<SessionTrouble, string>> = {
  NotStored: "Couldn’t save sign-in",
  NotSignedOut: "Couldn’t sign out",
  NotRead: "Couldn’t read sign-in",
  Unconfirmed: "Rechecking sign-in…",
};

const sections: ReadonlyArray<AccountSection> = ["overview", "billing", "provider", "google"];

// spec/app/assistant/context.md, "Story: Know when my words leave the phone"
/** Where the agent's language model runs, as Account names it beside the sign-in. */
const modelRunsOn: Record<AiMode, string> = { local: "This phone", cloud: "Alpha Cloud", "own-key": "Your key" };

/** Verified Cloud profile read summary matching Settings's account read contract. */
function VerifiedProfileSummary({ profile }: { readonly profile: Profile }) {
  switch (profile.tag) {
    case "Reading":
      return <Spinner label="Reading account" className="text-muted-foreground" />;
    case "SignInRequired":
      return null;
    case "Unavailable":
      return <p role="status" className="text-sm text-muted-foreground">Account unavailable</p>;
    case "Read": {
      const primary = profile.contact || profile.name || "Signed in";
      const secondary = profile.contact && profile.name && profile.contact !== profile.name ? profile.name : undefined;
      return (
        <div data-screen-withheld="" className="min-w-0 wrap-anywhere">
          <p className="text-sm text-muted-foreground">{primary}</p>
          {secondary ? <p className="text-sm text-muted-foreground">{secondary}</p> : null}
        </div>
      );
    }
  }
}

/** Full Account panel combining Session, Sign-In, Plan & Billing, AI Provider, Google, and Resident Agent controls. */
export function AccountPanel({
  runtime,
  profile,
}: {
  readonly runtime: AccountRuntime;
  readonly profile: Profile;
}) {
  const session = useTimed(runtime, useSession);
  const signIn = useTimed(runtime, useSignIn);
  const shelf = useAccountShelf(runtime);
  const tabsListRef = useRef<HTMLDivElement | null>(null);
  const onIOS = isIOS();
  const iosAiSummary = useIosLiveAiSummary(shelf.aiMode === "cloud" && shelf.providerMode === "CloudAi");
  const tab = useStore(shownSection) ?? (onIOS ? "provider" : "overview");

  const sesState = session.state;
  const sigState = signIn.state;
  const signingIn = Boolean(sigState && sigState.step !== "Closed");
  // spec/app/assistant/context.md, "An open Account panel reports its fixed section and tab name, and never while signing in"
  const reportMount = useCallback((element: HTMLDivElement | null) => {
    if (!element) return;
    return () => {
      giveAccountSection(undefined);
    };
  }, []);
  const reportSection = useCallback((element: HTMLDivElement | null) => {
    if (element) giveAccountSection({ tab, signingIn });
  }, [tab, signingIn]);
  const known = sesState?.known === true;
  const signedIn = known && sesState.account > 0;
  const signingOut = sesState?.work === "Leaving" || sesState?.work === "Removing";
  const savingSignIn = sesState?.work === "Holding" || sesState?.work === "Storing";
  const showRenew = useAccountTime(runtime, (now) => sesState !== undefined && renewOffered(sesState, now));
  const troubleText = sesState ? sessionTroubles[sesState.trouble] : undefined;
  const beginEvent = { type: "begin", origin: "ByOwner" } as const;
  const sessionDotStatus = signingOut || savingSignIn || !known ? "busy" : signedIn ? "ok" : "off";
  const sessionDotLabel = signingOut ? "Signing out" : savingSignIn ? "Saving sign-in" : signedIn ? "Signed in" : known ? "Signed out" : "Checking sign-in";
  const chooseTab = (next: AccountSection) => {
    shownSection.set(next);
    if (!onIOS) {
      tabsListRef.current?.querySelector<HTMLElement>(`[data-tab="${next}"]`)
        ?.scrollIntoView?.({ block: "nearest", inline: "nearest", container: "nearest" } as ScrollIntoViewOptions);
    }
    if (next === "billing") runtime.runFork(openBillingOffers(true));
  };

  return (
    <div ref={reportMount} className="min-h-[min(65dvh,calc(var(--alpha-viewport-height,100dvh)_-_var(--alpha-safe-top)_-_--spacing(73)))] overflow-y-auto">
      <div ref={reportSection} className="space-y-3">
      {!onIOS || profile.tag === "Read" ? <VerifiedProfileSummary profile={profile} /> : null}

      {sesState && sesState.notice === "SignedOut" ? (
        <Banner
          variant="info"
          action={<Button size="sm" variant="ghost" onClick={() => { void session.send({ type: "dismissNotice" }); }}>Dismiss</Button>}
        >
          Signed out
        </Banner>
      ) : null}

      {sesState && sesState.notice === "Ended" ? (
        <Banner
          variant="warn"
          action={<Button size="sm" variant="ghost" onClick={() => { void session.send({ type: "dismissNotice" }); }}>Dismiss</Button>}
        >
          Sign-in ended
        </Banner>
      ) : null}

      {sesState && sesState.devices ? (
        <Banner
          variant="warn"
          action={<Button size="sm" variant="ghost" onClick={() => { void session.send({ type: "dismissDevices" }); }}>Dismiss</Button>}
        >
          Earlier sign-in unconfirmed
        </Banner>
      ) : null}

      {troubleText ? (
        <Banner
          variant="destructive"
          action={sesState && session.can({ type: "readAgain" }) ? (
            <Button size="sm" variant="secondary" onClick={() => { void session.send({ type: "readAgain" }); }}>Try again</Button>
          ) : undefined}
        >
          {troubleText}
        </Banner>
      ) : null}

      {signingIn ? (
        <SignInView runtime={runtime} />
      ) : (
        <Tabs
          value={tab}
          className={onIOS ? "gap-2.5" : "space-y-3"}
          onValueChange={(next) => { const section = sections.find((one) => one === next); if (section !== undefined) chooseTab(section); }}
        >
          {onIOS ? (
            <TabsList className="grid w-full grid-cols-4">
              <TabsTrigger value="provider" className="px-2">AI</TabsTrigger>
              <TabsTrigger value="overview" className="px-2">Account</TabsTrigger>
              <TabsTrigger value="billing" className="px-2">Billing</TabsTrigger>
              <TabsTrigger value="google" className="px-2">Google</TabsTrigger>
            </TabsList>
          ) : (
            <TabsList ref={tabsListRef} aria-label="Account sections" className="w-full flex-nowrap touch-pan-x overflow-x-auto [scrollbar-width:none]">
              <TabsTrigger value="overview" data-tab="overview" className="flex-auto shrink-0 px-3 whitespace-nowrap">Overview</TabsTrigger>
              <TabsTrigger value="billing" data-tab="billing" className="flex-auto shrink-0 px-3 whitespace-nowrap">Billing</TabsTrigger>
              <TabsTrigger value="provider" data-tab="provider" className="flex-auto shrink-0 px-3 whitespace-nowrap">AI</TabsTrigger>
              <TabsTrigger value="google" data-tab="google" className="flex-auto shrink-0 px-3 whitespace-nowrap">Google</TabsTrigger>
            </TabsList>
          )}

          <TabsContent value="overview" className="space-y-3">
            <Card className="space-y-2 p-4">
              <div className="flex items-center justify-between gap-2">
                <CardTitle>Alpha account</CardTitle>
                <StatusDot status={sessionDotStatus} label={sessionDotLabel} showLabel />
              </div>
              {signingOut || savingSignIn ? (
                <div className="flex items-center gap-2 text-sm text-muted-foreground" role="status">
                  <Spinner size="sm" label={signingOut ? "Signing out" : "Saving sign-in"} />
                  <span>{signingOut ? "Signing out…" : "Saving sign-in…"}</span>
                </div>
              ) : null}
              {signedIn && profile.tag !== "SignInRequired" && !(profile.tag === "Read" && profile.contact) && shelf.identity ? (
                <p data-screen-withheld="" className="text-sm text-muted-foreground">{shelf.identity.email || shelf.identity.phone || shelf.identity.userId}</p>
              ) : known && !signedIn ? (
                <p className="text-sm text-muted-foreground">Mail, Calendar and Slack need an account.</p>
              ) : null}
              {showRenew ? (
                <Banner variant="warn">Sign-in expires soon</Banner>
              ) : null}
              <div className="flex flex-wrap gap-2">
                {!signedIn || showRenew ? (
                  <Button
                    size="sm"
                    disabled={!signIn.can(beginEvent) || savingSignIn || signingOut}
                    onClick={() => { void signIn.send(beginEvent); }}
                  >
                    {showRenew ? "Renew sign-in" : "Sign in"}
                  </Button>
                ) : null}
                {signedIn && session.can({ type: "askSignOut" }) ? (
                  <Button
                    size="sm"
                    variant="secondary"
                    onClick={() => { void session.send({ type: "askSignOut" }); }}
                    data-story='spec/app/account/session.md, "Story: Sign out"' data-quint="askSignOut"
                  >
                    Sign out
                  </Button>
                ) : null}
              </div>
            </Card>
            <Card className="overflow-hidden p-0">
              <ListRow
                title="Language model"
                data-story='spec/app/assistant/context.md, "Story: Know when my words leave the phone"' data-quint="disclosed"
                detail={shelf.aiMode === "local" ? (onIOS ? (iosAiSummary?.shortLabel ?? iosOnDeviceEngine()) : (formatLocalModelName(shelf.localModel) || undefined)) : undefined}
                leading={<Cpu />}
                trailing={shelf.aiMode === "cloud" && known && !signedIn ? "Sign in needed" : modelRunsOn[shelf.aiMode]}
                onClick={() => { chooseTab("provider"); }}
              />
            </Card>
            <RecordsView runtime={runtime} />
          </TabsContent>

          <TabsContent value="billing">
            <BillingView runtime={runtime} />
          </TabsContent>

          <TabsContent value="provider">
            <ProviderView runtime={runtime} />
          </TabsContent>

          <TabsContent value="google">
            <GoogleView runtime={runtime} />
          </TabsContent>
        </Tabs>
      )}

      <ConfirmDialog screen="asks"
        open={Boolean(sesState?.leave.showing)}
        title="Sign out of Alpha Cloud?"
        confirmLabel="Confirm sign out"
        cancelLabel="Keep signed in"
        destructive
        onConfirm={() => {
          void session.send({ type: "confirmSignOut", busy: runtime.runSync(AccountShelf).replying.get()(), now: untimed });
        }}
        onCancel={() => { void session.send({ type: "keepSignedIn" }); }}
      >
        Removes saved Alpha Cloud sign-in.
      </ConfirmDialog>
      </div>
    </div>
  );
}
