// spec/app/account/session.md, "Story: Hold the account signed in"; spec/app/account/session.md, "Story: Sign out"; spec/app/account/session.md, "Story: Renew my sign-in"
import { Banner, Button, Card, CardTitle, ConfirmDialog, Spinner, StatusDot, Tabs, TabsContent, TabsList, TabsTrigger } from "@repo/ui";
import { Cpu } from "lucide-react";
import { useRef } from "react";
import { renewOffered, type Trouble as SessionTrouble } from "../../gen/app__account__session.ts";
import { useMachine as useSession } from "../../gen/app__account__session.react.ts";
import { useMachine as useSignIn } from "../../gen/app__account__signIn.react.ts";
import { type AiMode, iosOnDeviceEngine, isIOS } from "../platform/index.vibe";
import { untimed } from "../runtime/index.vibe";
import { useTimed } from "../runtime/ui.tsx";
import { BillingView } from "./BillingView.tsx";
import { openBillingOffers } from "./machines.vibe";
import { GoogleView } from "./GoogleView.tsx";
import type { Profile } from "./profile.vibe";
import { ProviderView, useIosLiveAiSummary } from "./ProviderView.tsx";
import { RecordsView } from "./RecordsView.tsx";
import { SignInView } from "./SignInView.tsx";
import { type AccountRuntime, setAccountAiMode, setAccountVoiceMode, useAccountShelf, useAccountTime } from "./useAccount.ts";

const sessionTroubles: Partial<Record<SessionTrouble, string>> = {
  NotStored: "Couldn’t save sign-in",
  NotSignedOut: "Couldn’t sign out",
  NotRead: "Couldn’t read sign-in",
  Unconfirmed: "Rechecking sign-in…",
};

/** Verified Cloud profile read summary matching Settings's account read contract. */
function VerifiedProfileSummary({ profile, aiMode }: { readonly profile: Profile; readonly aiMode: AiMode }) {
  switch (profile.tag) {
    case "Reading":
      return <Spinner label="Reading account" className="text-muted-foreground" />;
    case "SignInRequired":
      return (
        <p role="status" className="text-sm text-muted-foreground">
          {aiMode === "local" ? "On-device AI" : "Sign-in required"}
        </p>
      );
    case "Unavailable":
      return (
        <p role="status" className="text-sm text-muted-foreground">
          {aiMode === "local" ? "On-device AI · Cloud offline" : "Account unavailable"}
        </p>
      );
    case "Read": {
      const primary = profile.contact || profile.name || "Signed in";
      const secondary = profile.contact && profile.name && profile.contact !== profile.name ? profile.name : undefined;
      return (
        <div className="min-w-0 wrap-anywhere">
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
  onRefresh,
}: {
  readonly runtime: AccountRuntime;
  readonly profile: Profile;
  readonly onRefresh?: () => void;
}) {
  const session = useTimed(runtime, useSession);
  const signIn = useTimed(runtime, useSignIn);
  const shelf = useAccountShelf(runtime);
  const tabsListRef = useRef<HTMLDivElement | null>(null);

  const sesState = session.state;
  const sigState = signIn.state;
  const signedIn = sesState !== undefined && sesState.account > 0 && sesState.known;
  const signingOut = sesState?.work === "Leaving" || sesState?.work === "Removing";
  const savingSignIn = sesState?.work === "Holding" || sesState?.work === "Storing";
  const showRenew = useAccountTime(runtime, (now) => sesState !== undefined && renewOffered(sesState, now));
  const troubleText = sesState ? sessionTroubles[sesState.trouble] : undefined;
  const beginEvent = { type: "begin", origin: "ByOwner" } as const;
  const localMode = shelf.aiMode === "local";
  const onIOS = isIOS();
  const iosAiSummary = useIosLiveAiSummary(shelf.aiMode === "cloud" && shelf.providerMode === "CloudAi");
  const sessionDotStatus = signingOut || savingSignIn ? "busy" : signedIn || localMode ? "ok" : "off";
  const sessionDotLabel = signingOut
    ? "Signing out"
    : savingSignIn
      ? "Saving sign-in"
      : signedIn
        ? "Signed in"
        : localMode
          ? "On-device AI"
          : "Signed out";

  return (
    <div className="min-h-[min(65dvh,calc(var(--alpha-viewport-height,100dvh)_-_var(--alpha-safe-top)_-_--spacing(73)))] space-y-3 overflow-y-auto">
      {!onIOS || profile.tag === "Read" ? <VerifiedProfileSummary profile={profile} aiMode={shelf.aiMode} /> : null}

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

      {sigState && sigState.step !== "Closed" ? (
        <SignInView runtime={runtime} />
      ) : (
        <Tabs
          defaultValue={onIOS ? "provider" : "overview"}
          className={onIOS ? "gap-2.5" : "space-y-3"}
          onValueChange={(next) => {
            if (!onIOS) {
              tabsListRef.current?.querySelector<HTMLElement>(`[data-tab="${next}"]`)
                ?.scrollIntoView?.({ block: "nearest", inline: "nearest", container: "nearest" } as ScrollIntoViewOptions);
            }
            if (next === "billing") runtime.runFork(openBillingOffers());
          }}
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
                <CardTitle>Alpha Cloud session</CardTitle>
                <StatusDot
                  status={sessionDotStatus}
                  label={sessionDotLabel}
                  showLabel
                />
              </div>
              {signingOut || savingSignIn ? (
                <div className="flex items-center gap-2 text-sm text-muted-foreground" role="status">
                  <Spinner size="sm" label={signingOut ? "Signing out" : "Saving sign-in"} />
                  <span>{signingOut ? "Signing out…" : "Saving sign-in…"}</span>
                </div>
              ) : null}
              {signedIn && profile.tag !== "SignInRequired" && shelf.identity ? (
                <p className="text-sm text-muted-foreground">{shelf.identity.email || shelf.identity.phone || shelf.identity.userId}</p>
              ) : localMode ? (
                <p className="flex items-center gap-1.5 text-sm text-muted-foreground">
                  <Cpu aria-hidden className="size-4 shrink-0" />
                  <span className="truncate">{onIOS ? (iosAiSummary?.shortLabel ?? iosOnDeviceEngine()) : shelf.localModel}</span>
                </p>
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
                {!signedIn && !localMode && !savingSignIn ? (
                  <Button
                    size="sm"
                    variant="secondary"
                    onClick={() => {
                      void Promise.all([
                        setAccountAiMode(runtime, "local", shelf.localModel),
                        setAccountVoiceMode(runtime, "local"),
                      ]).then(() => { onRefresh?.(); });
                    }}
                  >
                    Use on-device AI
                  </Button>
                ) : null}
                {signedIn && session.can({ type: "askSignOut" }) ? (
                  <Button
                    size="sm"
                    variant="secondary"
                    onClick={() => { void session.send({ type: "askSignOut" }); }}
                  >
                    Sign out
                  </Button>
                ) : null}
              </div>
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

      <ConfirmDialog
        open={Boolean(sesState?.leave.showing)}
        title="Sign out of Alpha Cloud?"
        confirmLabel="Confirm sign out"
        cancelLabel="Keep signed in"
        destructive
        onConfirm={() => {
          void session.send({ type: "confirmSignOut", busy: false, now: untimed });
        }}
        onCancel={() => { void session.send({ type: "keepSignedIn" }); }}
      >
        Removes saved Alpha Cloud sign-in.
      </ConfirmDialog>
    </div>
  );
}
