// spec/app/account/signIn.md, "Story: Sign in when Alpha needs it"; spec/app/update/page.md, "A page that was not mounted mounts its editors only once no update is pending"; spec/app/account/signIn.md, "Saving the owner's own key, or continuing without an account, ends a required sign-in, and drops any code on screen"
import { Button, StartupSignIn as SignInScreen } from "@repo/ui";
import { Exit } from "effect";
import { useMemo, useSyncExternalStore } from "react";
import { useMachine } from "../../gen/app__account__signIn.react.ts";
import { cooldown, sentAs, type SignIn as State, type Trouble } from "../../gen/app__account__signIn.ts";
import type { Alpha } from "../runtime/ui.tsx";
import {
  canLeaveStep,
  cancelSignInStep,
  checkSignIn,
  chooseGoogleSignIn,
  chooseLocalMode,
  latestSignInMillis,
  openSignInNetwork,
  resendSignInCode,
  sendSignInCode,
  signInClock,
  signInShelf,
  touchSignIn,
  verifySignInCode,
  type ConnectionWarning,
  type FirstRun,
} from "./signIn.vibe";

const messages: Partial<Record<Trouble, string>> = {
  WrongCode: "Wrong code",
  CodeSpent: "Code expired",
  NotSent: "Couldn’t send code",
  NotResent: "Couldn’t resend code",
  NoAnswer: "Couldn’t check code",
  NotSignedIn: "Couldn’t sign in",
  TooLate: "Code expired",
  TabExpired: "Sign-in expired",
  Busy: "Sign-in busy",
};
const networkMessages: Record<ConnectionWarning, string> = {
  Offline: "Offline · Connect Wi-Fi",
  Unvalidated: "No internet access",
  WithoutWifi: "Using mobile data",
  UnvalidatedWithoutWifi: "Mobile data · No internet",
};

const noFirstRunShelf = {
  subscribe: () => () => {},
  snapshot: (): FirstRun | undefined => undefined,
};
const noClockShelf = {
  subscribe: () => () => {},
  snapshot: () => 0,
};

export function useFirstRun(alpha: Alpha, ready: boolean) {
  const { state: flow } = useMachine(alpha.runtime);
  const loaded = flow !== undefined;
  const shelf = useMemo(() => {
    if (!alpha.requiresSignIn || !loaded) return noFirstRunShelf;
    const result = alpha.runtime.runSyncExit(signInShelf);
    return Exit.isSuccess(result) ? result.value : noFirstRunShelf;
  }, [alpha, loaded]);
  const read = useSyncExternalStore(shelf.subscribe, shelf.snapshot, shelf.snapshot);
  return { read: alpha.requiresSignIn && (loaded || ready) ? read : undefined, flow };
}

export function canLeaveSignInStep(read?: FirstRun, state?: State) {
  return read?.stage === "Required" && state !== undefined && canLeaveStep(state);
}

export function SignIn({ alpha, read, state }: { alpha: Alpha; read?: FirstRun; state?: State }) {
  const loaded = state !== undefined;
  const clockShelf = useMemo(() => {
    if (!loaded) return noClockShelf;
    const result = alpha.runtime.runSyncExit(signInClock);
    return Exit.isSuccess(result) ? result.value : noClockShelf;
  }, [alpha.runtime, loaded]);
  const nowMs = useSyncExternalStore(clockShelf.subscribe, clockShelf.snapshot, clockShelf.snapshot);
  const clockMs = () => {
    const result = alpha.runtime.runSyncExit(latestSignInMillis);
    return Exit.isSuccess(result) ? result.value : 0;
  };
  if (!read || read.stage === "Checking" || !state) return null;
  const touch = () => { alpha.runtime.runFork(touchSignIn); };
  const retry = () => { alpha.runtime.runFork(checkSignIn); };
  const online = read.connection !== "Offline";
  const connection = read.connection === undefined ? undefined : {
    message: networkMessages[read.connection],
    onOpen: () => alpha.runtime.runPromise(openSignInNetwork),
  };
  const startLocal = () => { alpha.runtime.runFork(chooseLocalMode); };
  const localOption = (
    <div className="mx-auto w-full max-w-lg shrink-0 border-t border-border bg-background px-6 pt-4 pb-[max(1.5rem,var(--alpha-safe-bottom))]">
      <Button
        variant="secondary"
        data-alpha-local-mode=""
        className="min-h-13 w-full rounded-list-icon text-base leading-tight font-medium"
        onClick={startLocal}
      >
        Continue without an account
      </Button>
      <p className="mt-2 text-center text-caption text-muted-foreground">The language model runs on this phone. Mail, Calendar and Slack need an account.</p>
    </div>
  );
  if (read.stage === "Unavailable") return (
    <div className="flex size-full flex-col bg-background" onPointerDownCapture={touch} onKeyDownCapture={touch}>
      <div className="min-h-0 flex-1">
        <SignInScreen stage="Choose" email={false} phone={false} online={online} connection={connection} message="Sign-in unavailable" onRetry={retry} />
      </div>
      {localOption}
    </div>
  );
  const busy = state.work !== "Resting";
  const issue = messages[state.trouble];
  const currentMs = Math.max(nowMs, clockMs());
  const onBack = canLeaveSignInStep(read, state) ? () => { alpha.runtime.runFork(cancelSignInStep); } : undefined;
  const onVerify = online && !busy && !state.spent && currentMs < state.expiresAt
    ? (code: string) => { alpha.runtime.runFork(verifySignInCode(code)); } : undefined;
  const method = state.method === "Phone" ? "phone" : "email";
  const codeIn = Math.ceil(Math.min(cooldown, Math.max(0, state.resendAt - currentMs)) / 1000);
  if (state.step === "Browser") return <SignInScreen stage="Browser" connection={connection} onBack={onBack} />;
  return (
    <div className="flex size-full flex-col bg-background" onPointerDownCapture={touch} onKeyDownCapture={touch}>
      <div className="min-h-0 flex-1">
        {state.step === "Code" ? (
          <SignInScreen stage="Code" attempt={state.attempt} method={method} address={state.address} busy={busy} problem={issue} connection={connection}
            onVerify={onVerify} onBack={onBack}
            resendIn={codeIn} onResend={online ? () => { alpha.runtime.runFork(resendSignInCode); } : undefined} />
        ) : state.step === "Second" ? (
          <SignInScreen stage="Second" attempt={state.attempt} factor={state.factor === "Sms" ? "sms" : "totp"}
            busy={busy} problem={issue} connection={connection} onVerify={onVerify} onBack={onBack} />
        ) : (
          <SignInScreen stage="Choose" email={read.email} phone={read.phone} online={online} busy={busy} message={issue} connection={connection}
            previous={state.prefill ? { method, address: state.address } : undefined}
            sendIn={(selected, address) => sentAs(selected === "phone" ? "Phone" : "Email", address) === state.sentTo ? codeIn : 0}
            onSend={(selected, address) => { alpha.runtime.runFork(sendSignInCode(selected, address)); }}
            onGoogle={read.google ? () => { alpha.runtime.runFork(chooseGoogleSignIn); } : undefined}
            onRetry={!read.email || !read.google || !read.phone ? retry : undefined} />
        )}
      </div>
      {state.step === "Choose" ? localOption : null}
    </div>
  );
}
