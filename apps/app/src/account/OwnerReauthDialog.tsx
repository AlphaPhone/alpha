// spec/app/account/google.md, "Story: Connect a Google account"; spec/app/inbox/index.md, "Story: Connect Gmail and keep to its grant"
import type { SecondFactor } from "@elizaos/os-bridges";
import { Button, Dialog, DialogContent, DialogDescription, DialogTitle, Input, Spinner } from "@repo/ui";
import { useState } from "react";
import type { OwnerReauthState } from "../platform/index.vibe";

/** Owner confirmation dialog shown when the phone needs a fresh session before opening Google OAuth consent. */
export function OwnerReauthDialog({
  reauth,
  target,
  purpose = "connect",
  onVerify,
  onSendSms,
  onResend,
  onCancel,
}: {
  readonly reauth: OwnerReauthState;
  readonly target: string;
  readonly purpose?: "connect" | "disconnect";
  readonly onVerify: (code: string, factor?: SecondFactor) => void;
  readonly onSendSms: () => void;
  readonly onResend: () => void;
  readonly onCancel: () => void;
}) {
  const [code, setCode] = useState("");
  const [shownKind, setShownKind] = useState(reauth.kind);
  if (reauth.kind !== shownKind) {
    setShownKind(reauth.kind);
    setCode("");
  }
  if (reauth.kind === "Idle") return null;
  const busy = reauth.kind === "Starting" || reauth.busy === true;
  const cancel = () => {
    setCode("");
    onCancel();
  };
  const submit = (factor?: SecondFactor) => {
    const entered = code;
    setCode("");
    onVerify(entered, factor);
  };
  const description = purpose === "disconnect"
    ? reauth.kind === "UseFactor"
      ? `Confirm your Alpha account before disconnecting ${target}.`
      : `Confirm your Alpha account with the code sent to ${reauth.email} before disconnecting ${target}.`
    : reauth.kind === "UseFactor"
      ? `Step 1 of 2: confirm your Alpha account before opening ${target}.`
      : `Step 1 of 2: confirm your Alpha account with the code sent to ${reauth.email}. Google sign-in opens next.`;
  return (
    <Dialog open onOpenChange={(open) => { if (!open) cancel(); }}>
      <DialogContent closeLabel="Cancel">
        <DialogTitle>Confirm it’s you</DialogTitle>
        <DialogDescription>{description}</DialogDescription>
        {reauth.kind === "Starting" ? (
          <div className="py-2"><Spinner label="Sending confirmation code" /></div>
        ) : (
          <form className="grid gap-3" onSubmit={(event) => {
            event.preventDefault();
            if (busy || !code.trim()) return;
            if (reauth.kind === "EnterCode") submit();
            else if (reauth.factors.length === 1 && (reauth.factors[0] !== "sms" || reauth.smsSent)) submit(reauth.factors[0]);
          }}>
            <Input aria-label="Confirmation code" autoComplete="one-time-code" inputMode="numeric" placeholder="6-digit code"
              value={code} onChange={(event) => setCode(event.currentTarget.value)} />
            {reauth.error ? <p role="status" className="text-sm text-destructive">{reauth.error}</p> : null}
            <div className="flex flex-wrap gap-2">
              {reauth.kind === "EnterCode" ? (
                <Button type="submit" disabled={busy || !code.trim()}>Verify code</Button>
              ) : reauth.factors.map((factor) => factor === "sms" && !reauth.smsSent ? (
                <Button key={factor} type="button" disabled={busy} onClick={onSendSms}>
                  Text me a code
                </Button>
              ) : (
                <Button key={factor} type="button" disabled={busy || !code.trim()} onClick={() => submit(factor)}>
                  Verify {factor === "totp" ? "authenticator" : "text message"} code
                </Button>
              ))}
              <Button type="button" variant="secondary" disabled={busy} onClick={() => { setCode(""); onResend(); }}>
                Send another email
              </Button>
              <Button type="button" variant="ghost" disabled={busy} onClick={cancel}>Not now</Button>
            </div>
          </form>
        )}
      </DialogContent>
    </Dialog>
  );
}
