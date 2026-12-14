// spec/app/account/signIn.md, "Story: Choose how to sign in"; spec/app/account/signIn.md, "Story: Sign in with a code"; spec/app/account/signIn.md, "Story: Sign in with Google"; spec/app/account/signIn.md, "Story: Pass a second check"; spec/app/account/signIn.md, "Story: Change my mind"
import { Banner, Button, Card, CardTitle, Input, Label, Spinner } from "@repo/ui";
import { Schema } from "effect";
import { useState } from "react";
import { cooldown, offered, type Trouble } from "../../gen/app__account__signIn.ts";
import { useMachine as useSignIn } from "../../gen/app__account__signIn.react.ts";
import { Schemas } from "../../gen/app__account__signIn.effect.vibe";
import type { Method } from "../../gen/app__account__session.ts";
import { untimed } from "../runtime/index.vibe";
import { useTimed } from "../runtime/ui.tsx";
import { normalizePhoneNumber } from "./phone.ts";
import { type AccountRuntime, useAccountShelf, useAccountTime } from "./useAccount.ts";

const troubleMessages: Partial<Record<Trouble, string>> = {
  WrongCode: "Wrong code",
  CodeSpent: "Code expired",
  NotSent: "Couldn’t send code",
  NotResent: "Couldn’t resend code",
  NoAnswer: "Couldn’t reach Alpha Cloud",
  NotSignedIn: "Sign-in didn’t finish",
  TooLate: "Code expired",
  TabExpired: "Sign-in timed out",
  Restarted: "Sign-in interrupted",
  Busy: "Account busy",
};

/** Interactive email/phone/Google sign-in, OTP verification, 2FA, and Back interruption UI. */
export function SignInView({ runtime }: { readonly runtime: AccountRuntime }) {
  const signIn = useTimed(runtime, useSignIn);
  const state = signIn.state;
  if (!state || state.step === "Closed") return null;
  return <SignInStep key={`${state.step}:${state.attempt}:${state.spent}`} runtime={runtime} signIn={signIn} />;
}

function SignInStep({ runtime, signIn }: { readonly runtime: AccountRuntime; readonly signIn: ReturnType<typeof useSignIn> }) {
  const shelf = useAccountShelf(runtime);
  const [method, setMethod] = useState<Method>(signIn.state?.prefill && signIn.state.method === "Phone" ? "Phone" : "Email");
  const [addresses, setAddresses] = useState<Partial<Record<Method, string>>>({});
  const [code, setCode] = useState("");
  const state = signIn.state;
  const resendAt = state?.resendAt ?? 0;
  const waitSeconds = useAccountTime(runtime, (now) => Math.ceil(Math.min(cooldown, Math.max(0, resendAt - now)) / 1000));
  if (!state || state.step === "Closed") return null;

  const online = shelf.online;
  const displayedAddress = addresses[method] ?? (state.prefill && state.method === method ? state.address : "");
  const normalizedPhone = method === "Phone" ? normalizePhoneNumber(displayedAddress) : displayedAddress;
  const troubleText = troubleMessages[state.trouble];
  const smsOffered = offered(state, "Phone");
  const googleOffered = offered(state, "Google");
  const sendEvent = { type: "sendCode", method, address: displayedAddress, now: untimed, online } as const;
  const googleEvent = { type: "chooseGoogle", now: untimed, online } as const;
  const resendEvent = { type: "resend", now: untimed, online } as const;
  const checkEvent = { type: "checkCode", code: Schema.decodeUnknownSync(Schemas.SecretCode)(code), now: untimed, online } as const;
  const canCheck = code.trim() !== "" && signIn.can(checkEvent);
  const cancelEvent = { type: "cancel" } as const;

  return (
    <Card data-screen-withheld="" className="space-y-3 p-4">
      <div className="flex items-center justify-between gap-2">
        <CardTitle>Sign in to Alpha Cloud</CardTitle>
        {signIn.can(cancelEvent) ? (
          <Button variant="ghost" size="sm" onClick={() => { setCode(""); void signIn.send(cancelEvent); }}>
            Back
          </Button>
        ) : null}
      </div>

      {!online ? (
        <Banner variant="warn">Offline</Banner>
      ) : null}

      {troubleText ? (
        <Banner variant="destructive">{troubleText}</Banner>
      ) : null}

      {state.step === "Choose" ? (
        <div className="space-y-3">
          <div className="flex gap-2">
            <Button
              variant={method === "Email" ? "primary" : "secondary"}
              size="sm"
              onClick={() => setMethod("Email")}
            >
              Email
            </Button>
            {smsOffered ? (
              <Button
                variant={method === "Phone" ? "primary" : "secondary"}
                size="sm"
                onClick={() => setMethod("Phone")}
              >
                Phone
              </Button>
            ) : null}
          </div>

          <form
            noValidate
            className="space-y-3"
            onSubmit={(event) => {
              event.preventDefault();
              if (signIn.can(sendEvent)) void signIn.send(sendEvent);
            }}
          >
            <div className="space-y-1.5">
              <Label htmlFor="account-signin-address">
                {method === "Phone" ? "Phone number" : "Email address"}
              </Label>
              <Input
                id="account-signin-address"
                type={method === "Phone" ? "tel" : "email"}
                placeholder={method === "Phone" ? "+1 415 555 0100" : "you@example.com"}
                value={displayedAddress}
                onChange={(event) => setAddresses({ ...addresses, [method]: event.target.value })}
              />
              {method === "Phone" && normalizedPhone !== "" && normalizedPhone !== displayedAddress ? (
                <p className="text-caption text-muted-foreground">Will send to {normalizedPhone}</p>
              ) : null}
            </div>

            <Button
              type="submit"
              className="w-full"
              loading={state.work === "Sending"}
              disabled={!signIn.can(sendEvent)}
            >
              Send code
            </Button>
          </form>

          {googleOffered ? (
            <Button
              variant="secondary"
              className="w-full"
              disabled={!signIn.can(googleEvent)}
              onClick={() => { void signIn.send(googleEvent); }}
            >
              Continue with Google
            </Button>
          ) : null}
        </div>
      ) : null}

      {state.step === "Browser" ? (
        <div className="space-y-3">
          <div className="flex items-center gap-2 text-sm text-muted-foreground">
            <Spinner size="sm" label="Waiting for Google sign-in" />
            <span>Finish in browser…</span>
          </div>
          <Button
            variant="secondary"
            size="sm"
            disabled={!signIn.can({ type: "reopenGoogle", now: untimed, online })}
            onClick={() => { void signIn.send({ type: "reopenGoogle", now: untimed, online }); }}
          >
            Open browser again
          </Button>
        </div>
      ) : null}

      {state.step === "Code" ? (
        <form
          noValidate
          className="space-y-3"
          onSubmit={(event) => {
            event.preventDefault();
            if (!state.spent && canCheck) void signIn.send(checkEvent);
          }}
        >
          <p className="text-sm text-muted-foreground">
            Code sent to {state.address}
          </p>
          {!state.spent ? (
            <div className="space-y-1.5">
              <Label htmlFor="account-signin-code">Verification code</Label>
              <Input
                id="account-signin-code"
                autoComplete="one-time-code"
                data-secret=""
                inputMode="numeric"
                placeholder="123456"
                value={code}
                onChange={(event) => setCode(event.target.value)}
              />
            </div>
          ) : null}
          <div className="flex flex-wrap gap-2">
            {!state.spent ? (
              <Button
                type="submit"
                loading={state.work === "Verifying"}
                disabled={!canCheck}
              >
                Verify code
              </Button>
            ) : null}
            <Button
              variant="secondary"
              loading={state.work === "Resending"}
              disabled={!signIn.can(resendEvent)}
              onClick={() => { void signIn.send(resendEvent); }}
            >
              {waitSeconds > 0 ? `Resend in ${waitSeconds}s` : "Resend code"}
            </Button>
          </div>
        </form>
      ) : null}

      {state.step === "Second" ? (
        <form
          noValidate
          className="space-y-3"
          onSubmit={(event) => {
            event.preventDefault();
            if (canCheck) void signIn.send(checkEvent);
          }}
        >
          <p className="text-sm text-muted-foreground">
            {state.factor === "Sms" ? "SMS code" : "Authenticator code"}
          </p>
          <div className="space-y-1.5">
            <Label htmlFor="account-signin-second-code">Second-factor code</Label>
            <Input
              id="account-signin-second-code"
              autoComplete="one-time-code"
              data-secret=""
              inputMode="numeric"
              placeholder="123456"
              value={code}
              onChange={(event) => setCode(event.target.value)}
            />
          </div>
          <Button
            type="submit"
            loading={state.work === "Verifying"}
            disabled={!canCheck}
          >
            Confirm second factor
          </Button>
        </form>
      ) : null}
    </Card>
  );
}
