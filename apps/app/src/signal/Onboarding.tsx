// spec/app/signal/index.md, "Story: Shield sensitive Signal setup, companion linking and safety surfaces on the phone"; spec/app/signal/index.md, "The onboarding hub offers linking and shows which setup paths the current provider supports"
import type { SignalStatus, TransferMethod, Transport } from "@elizaos/plugin-signal-client";
import type { Effect } from "effect";
import {
  AppHeader,
  Avatar,
  Banner,
  Button,
  Card,
  Input,
  Label,
  ListGroup,
  ListRow,
  Spinner,
  Switch,
  Tabs,
  TabsList,
  TabsTrigger,
  Textarea,
  WalletQr,
  cn,
  dockClearance,
} from "@repo/ui";
import {
  ArrowLeftRight,
  ChevronLeft,
  Copy,
  ExternalLink,
  MessageCircle,
  Phone,
  QrCode,
  RefreshCw,
  Shield,
  ShieldCheck,
  Smartphone,
  Upload,
} from "lucide-react";
import { useRef, useState } from "react";
import {
  formatCountdownMs,
  isValidSignalPhone,
  normalizeSignalPhone,
  signalTroubleMessage,
} from "./helpers.ts";
import type { SignalDesk, SignalShown } from "./desk.vibe";

type EntryMode = "hub" | "register" | "link" | "migrate";
type RunDesk = (work: (desk: SignalDesk.Shape) => Effect.Effect<unknown, never, never>) => void;

export interface SignalOnboardingScreenProps {
  readonly shown: SignalShown;
  readonly onBack?: (() => void) | undefined;
  readonly onCopy: (text: string, label?: string) => void;
  readonly runDesk: RunDesk;
}

function stageEntryMode(stage: SignalStatus["auth"]["stage"] | undefined): EntryMode | undefined {
  switch (stage) {
    case "RegisterPhone":
    case "RegisterCaptcha":
    case "RegisterVerify":
    case "RegisterProfilePin":
      return "register";
    case "LinkSecondaryQr":
    case "LinkSecondaryNaming":
      return "link";
    case "MigrateChoose":
    case "MigrateSvrPin":
    case "MigrateDeviceTransfer":
    case "MigrateBackupImport":
      return "migrate";
    case "SignedOut":
    case "ModeChoice":
    case "Authenticated":
    case "SessionExpired":
    case undefined:
      return undefined;
  }
}

function migrateTabForStage(
  stage: SignalStatus["auth"]["stage"] | undefined,
): Exclude<TransferMethod, "NoTransfer"> | undefined {
  if (stage === "MigrateDeviceTransfer") return "DirectDeviceTransfer";
  if (stage === "MigrateBackupImport") return "EncryptedBackupImport";
  if (stage === "MigrateSvrPin") return "Svr2PinRecovery";
  return undefined;
}

/** Sensitive onboarding hub offering Create new account, Link existing account, and Transfer or restore account. */
export function SignalOnboardingView({
  onBack,
  onChooseRegister,
  onChooseLink,
  onChooseMigrate,
  linkedDeviceOnly = false,
  trouble,
}: {
  readonly onBack?: (() => void) | undefined;
  readonly onChooseRegister: () => void;
  readonly onChooseLink: () => void;
  readonly onChooseMigrate: () => void;
  readonly linkedDeviceOnly?: boolean;
  readonly trouble?: string | undefined;
}) {
  return (
    <div
      data-alpha-sensitive="true"
      data-signal-surface="onboarding"
      className="flex h-full min-h-0 flex-col bg-background pt-[var(--alpha-safe-top)] text-foreground"
    >
      <AppHeader
        title="Signal"
        leading={onBack ? (
          <Button variant="ghost" size="icon" aria-label="Back" onClick={onBack}>
            <ChevronLeft aria-hidden />
          </Button>
        ) : undefined}
        className="mx-auto w-full max-w-(--breakpoint-md) shrink-0"
      />
      <div className={cn("mx-auto flex min-h-0 w-full max-w-md flex-1 flex-col gap-6 overflow-y-auto px-5 pt-6", dockClearance)}>
        <div className="flex flex-col gap-4">
          <div className="flex size-14 items-center justify-center rounded-tile bg-primary text-primary-foreground">
            <MessageCircle aria-hidden className="size-7" />
          </div>
          <h2 className="font-display text-3xl font-light text-foreground">Signal</h2>
          {linkedDeviceOnly ? (
            <p className="text-sm text-muted-foreground">
              Link this phone to your existing Signal account. Create or restore on your primary Signal phone first.
            </p>
          ) : null}
          {trouble ? <Banner variant="destructive">{trouble}</Banner> : null}
        </div>
        <div className="mt-auto flex flex-col gap-2.5 pt-2">
          <Button
            variant={linkedDeviceOnly ? "secondary" : "primary"}
            className="min-h-12 w-full gap-2"
            disabled={linkedDeviceOnly}
            onClick={onChooseRegister}
          >
            <Smartphone aria-hidden className="size-4" />
            Create new account
          </Button>
          <Button
            variant={linkedDeviceOnly ? "primary" : "secondary"}
            className="min-h-12 w-full gap-2"
            onClick={onChooseLink}
          >
            <QrCode aria-hidden className="size-4" />
            Link existing account
          </Button>
          <Button
            variant="outline"
            className="min-h-12 w-full gap-2"
            disabled={linkedDeviceOnly}
            onClick={onChooseMigrate}
          >
            <ArrowLeftRight aria-hidden className="size-4" />
            Transfer or restore account
          </Button>
        </div>
      </div>
    </div>
  );
}

function RegisterCaptchaAndVerifyStep({
  step,
  captchaToken,
  onCaptchaChange,
  onSubmitCaptcha,
  code,
  onCodeChange,
  resendRemainingMs,
  floodRemainingMs,
  asking,
  onResend,
  onVoiceFallback,
  onSubmitVerify,
}: {
  readonly step: 2 | 3;
  readonly captchaToken: string;
  readonly onCaptchaChange: (value: string) => void;
  readonly onSubmitCaptcha: () => void;
  readonly code: string;
  readonly onCodeChange: (value: string) => void;
  readonly resendRemainingMs: number;
  readonly floodRemainingMs: number;
  readonly asking: boolean;
  readonly onResend: () => void;
  readonly onVoiceFallback: () => void;
  readonly onSubmitVerify: () => void;
}) {
  if (step === 2) {
    return (
      <Card className="flex flex-col gap-4 p-5">
        <h2 className="font-display text-2xl font-light text-foreground">Complete CAPTCHA</h2>
        <div className="flex items-start gap-3 rounded-tile bg-secondary p-3.5">
          <Shield aria-hidden className="mt-0.5 size-5 shrink-0 text-primary" />
          <div className="min-w-0 flex-1 text-sm text-secondary-foreground">
            Complete the CAPTCHA in your browser, then paste the link below.
          </div>
        </div>
        <Button
          variant="secondary"
          className="min-h-11 w-full gap-2"
          onClick={() => {
            window.open("https://signalcaptchas.org/registration/generate.html", "_blank", "noopener,noreferrer");
          }}
        >
          <ExternalLink aria-hidden className="size-4" />
          Open CAPTCHA
        </Button>
        <div className="flex flex-col gap-1.5">
          <Label htmlFor="signal-reg-captcha">CAPTCHA link</Label>
          <Input
            id="signal-reg-captcha"
            aria-label="CAPTCHA link"
            placeholder="Paste link"
            className="font-mono"
            value={captchaToken}
            disabled={asking}
            onChange={(event) => onCaptchaChange(event.target.value)}
          />
        </div>
        <Button
          variant="primary"
          className="min-h-12 w-full"
          loading={asking}
          disabled={asking || captchaToken.trim() === ""}
          onClick={onSubmitCaptcha}
        >
          Submit CAPTCHA
        </Button>
      </Card>
    );
  }
  return (
    <Card className="flex flex-col gap-4 p-5">
      <h2 className="font-display text-2xl font-light text-foreground">Verification code</h2>
      <Input
        id="signal-reg-code"
        aria-label="Verification code"
        inputMode="numeric"
        maxLength={6}
        placeholder="000000"
        className="text-center font-mono text-xl tracking-caps"
        value={code}
        disabled={asking}
        onChange={(event) => onCodeChange(event.target.value)}
      />
      <div className="flex flex-wrap items-center justify-between gap-2">
        <Button
          variant="ghost"
          size="sm"
          className="min-h-11"
          disabled={asking || resendRemainingMs > 0 || floodRemainingMs > 0}
          onClick={onResend}
        >
          {resendRemainingMs > 0 ? `Resend in ${formatCountdownMs(resendRemainingMs)}` : "Resend code"}
        </Button>
        <Button
          variant="secondary"
          size="sm"
          className="min-h-11 gap-1.5"
          disabled={asking || resendRemainingMs > 0 || floodRemainingMs > 0}
          onClick={onVoiceFallback}
        >
          <Phone aria-hidden className="size-4" />
          Call me instead
        </Button>
      </div>
      <Button
        variant="primary"
        className="min-h-12 w-full"
        loading={asking}
        disabled={asking || code.replace(/\D+/gu, "").length !== 6}
        onClick={onSubmitVerify}
      >
        Verify code
      </Button>
    </Card>
  );
}

/** 4-step primary Signal registration wizard (Phone -> CAPTCHA handoff -> 6-digit OTP -> Profile & PIN). */
export function RegisterAccountFlow({
  shown,
  onBackToHub,
  runDesk,
}: {
  readonly shown: SignalShown;
  readonly onBackToHub: () => void;
  readonly runDesk: RunDesk;
}) {
  const [phone, setPhone] = useState(shown.lastRegisterPhone);
  const [transport, setTransport] = useState<Transport>(shown.lastRegisterTransport);
  const [captchaToken, setCaptchaToken] = useState("");
  const [code, setCode] = useState("");
  const [displayName, setDisplayName] = useState("");
  const [pin, setPin] = useState("");
  const [regLock, setRegLock] = useState(true);
  const [localError, setLocalError] = useState<string | undefined>(undefined);

  const auth = shown.status?.auth;
  const stage = auth?.stage;
  const step = stage === "RegisterCaptcha" ? 2 : stage === "RegisterVerify" ? 3 : stage === "RegisterProfilePin" ? 4 : 1;
  const serverError = shown.actionError ?? (auth ? signalTroubleMessage(auth.trouble) : undefined);
  const error = localError ?? serverError;
  const resendRemainingMs = auth && auth.resendAt > shown.now ? auth.resendAt - shown.now : 0;
  const floodRemainingMs = auth && auth.floodUntil > shown.now ? auth.floodUntil - shown.now : 0;

  const submitPhone = (chosenTransport: Transport) => {
    const candidate = phone.trim() !== "" ? phone : shown.lastRegisterPhone;
    const normalized = normalizeSignalPhone(candidate);
    if (!isValidSignalPhone(normalized)) {
      setLocalError("Enter a phone number with country code (e.g. +1 415 555 0199).");
      return;
    }
    setLocalError(undefined);
    runDesk((desk) => desk.registerStart({ phone: normalized, transport: chosenTransport }));
  };

  const submitCaptcha = () => {
    const trimmed = captchaToken.trim();
    if (!trimmed.startsWith("signalcaptcha://")) {
      setLocalError("Paste the link from the CAPTCHA page.");
      return;
    }
    setLocalError(undefined);
    runDesk((desk) => desk.registerCaptcha(trimmed));
  };

  const submitVerify = () => {
    const cleaned = code.replace(/\D+/gu, "");
    if (cleaned.length !== 6) {
      setLocalError("Enter the 6-digit verification code.");
      return;
    }
    setLocalError(undefined);
    runDesk((desk) => desk.registerVerify(cleaned));
  };

  const submitProfilePin = () => {
    const trimmedName = displayName.trim();
    if (trimmedName === "") {
      setLocalError("Enter a display name.");
      return;
    }
    if (pin.trim().length < 4) {
      setLocalError("Enter a Signal PIN with at least 4 characters.");
      return;
    }
    setLocalError(undefined);
    runDesk((desk) => desk.registerProfilePin({ displayName: trimmedName, pin: pin.trim(), regLock }));
  };

  return (
    <div
      data-alpha-sensitive="true"
      data-signal-surface="register"
      className="flex h-full min-h-0 flex-col bg-background pt-[var(--alpha-safe-top)] text-foreground"
    >
      <AppHeader
        title="Create account"
        detail
        leading={(
          <Button variant="ghost" size="icon" aria-label="Back" onClick={onBackToHub}>
            <ChevronLeft aria-hidden />
          </Button>
        )}
        className="mx-auto w-full max-w-(--breakpoint-md) shrink-0"
      >
        <span className="pr-2 text-xs font-semibold text-muted-foreground">{`Step ${step} of 4`}</span>
      </AppHeader>

      <div className={cn("mx-auto flex min-h-0 w-full max-w-md flex-1 flex-col gap-4 overflow-y-auto px-5 pt-3", dockClearance)}>
        <div className="flex gap-1.5" aria-hidden="true">
          {[1, 2, 3, 4].map((index) => (
            <span
              key={index}
              className={index <= step ? "h-1 flex-1 rounded-full bg-primary" : "h-1 flex-1 rounded-full bg-secondary"}
            />
          ))}
        </div>

        {floodRemainingMs > 0 ? (
          <Banner variant="warn">{`Please wait ${formatCountdownMs(floodRemainingMs)} before retrying.`}</Banner>
        ) : null}
        {error ? <Banner variant="destructive">{error}</Banner> : null}

        {step === 1 ? (
          <Card className="flex flex-col gap-4 p-5">
            <h2 className="font-display text-2xl font-light text-foreground">Phone number</h2>
            <Input
              id="signal-reg-phone"
              aria-label="Phone number"
              type="tel"
              inputMode="tel"
              placeholder="+1 415 555 0199"
              className="font-mono"
              value={phone}
              disabled={shown.asking}
              onChange={(event) => {
                setLocalError(undefined);
                setPhone(event.target.value);
              }}
            />
            <Tabs value={transport} onValueChange={(value) => setTransport(value as Transport)}>
              <TabsList aria-label="Verification method">
                <TabsTrigger value="Sms">SMS code</TabsTrigger>
                <TabsTrigger value="Voice">Voice call</TabsTrigger>
              </TabsList>
            </Tabs>
            <Button
              variant="primary"
              className="min-h-12 w-full"
              loading={shown.asking}
              disabled={shown.asking || floodRemainingMs > 0}
              onClick={() => submitPhone(transport)}
            >
              Continue
            </Button>
          </Card>
        ) : step === 2 || step === 3 ? (
          <RegisterCaptchaAndVerifyStep
            step={step}
            captchaToken={captchaToken}
            onCaptchaChange={(value) => {
              setLocalError(undefined);
              setCaptchaToken(value);
            }}
            onSubmitCaptcha={submitCaptcha}
            code={code}
            onCodeChange={(value) => {
              setLocalError(undefined);
              setCode(value);
            }}
            resendRemainingMs={resendRemainingMs}
            floodRemainingMs={floodRemainingMs}
            asking={shown.asking}
            onResend={() => {
              setLocalError(undefined);
              runDesk((desk) => desk.registerResend(transport));
            }}
            onVoiceFallback={() => {
              setLocalError(undefined);
              setTransport("Voice");
              runDesk((desk) => desk.registerResend("Voice"));
            }}
            onSubmitVerify={submitVerify}
          />
        ) : (
          <Card className="flex flex-col gap-4 p-5">
            <h2 className="font-display text-2xl font-light text-foreground">Profile &amp; PIN</h2>
            <div className="flex items-center gap-3">
              <Avatar name={displayName || "Signal"} size="lg" />
              <div className="flex min-w-0 flex-1 flex-col gap-1.5">
                <Label htmlFor="signal-reg-name">Display name</Label>
                <Input
                  id="signal-reg-name"
                  aria-label="Display name"
                  placeholder="Your name"
                  value={displayName}
                  disabled={shown.asking}
                  onChange={(event) => {
                    setLocalError(undefined);
                    setDisplayName(event.target.value);
                  }}
                />
              </div>
            </div>
            <div className="flex flex-col gap-1.5">
              <Label htmlFor="signal-reg-pin">Signal PIN</Label>
              <Input
                id="signal-reg-pin"
                aria-label="Signal PIN"
                type="password"
                placeholder="At least 4 characters"
                className="font-mono"
                value={pin}
                disabled={shown.asking}
                onChange={(event) => {
                  setLocalError(undefined);
                  setPin(event.target.value);
                }}
              />
            </div>
            <ListGroup>
              <ListRow
                title="Registration Lock"
                detail="Require PIN to re-register this number"
                trailing={(
                  <Switch
                    aria-label="Registration Lock"
                    checked={regLock}
                    disabled={shown.asking}
                    onCheckedChange={setRegLock}
                  />
                )}
              />
            </ListGroup>
            <Button
              variant="primary"
              className="min-h-12 w-full"
              loading={shown.asking}
              disabled={shown.asking}
              onClick={submitProfilePin}
            >
              Complete registration
            </Button>
          </Card>
        )}
      </div>
    </div>
  );
}

/** Secondary device QR linking flow + automatic advance to device naming confirmation. */
export function LinkSecondaryFlow({
  shown,
  onBackToHub,
  onCopy,
  runDesk,
}: {
  readonly shown: SignalShown;
  readonly onBackToHub: () => void;
  readonly onCopy: (text: string, label?: string) => void;
  readonly runDesk: RunDesk;
}) {
  const [deviceName, setDeviceName] = useState("Alpha Phone");
  const auth = shown.status?.auth;
  const qrUri = shown.status?.qrUri ?? "";
  const naming = auth?.stage === "LinkSecondaryNaming";
  const hasExpiry = auth !== undefined && auth.qrExpiresAt > 0;
  const remainingMs = hasExpiry ? Math.max(0, auth.qrExpiresAt - shown.now) : 0;
  const expired = auth?.trouble === "QrExpired" || (hasExpiry && remainingMs <= 0);
  const error = shown.linkError ?? shown.actionError ?? (auth ? signalTroubleMessage(auth.trouble) : undefined);
  const hasLinkError = !naming && (shown.linkError !== undefined || (qrUri === "" && !shown.asking && error !== undefined));

  return (
    <div
      data-alpha-sensitive="true"
      data-signal-surface="link-secondary"
      className="flex h-full min-h-0 flex-col bg-background pt-[var(--alpha-safe-top)] text-foreground"
    >
      <AppHeader
        title="Link device"
        detail
        leading={(
          <Button variant="ghost" size="icon" aria-label="Back" onClick={onBackToHub}>
            <ChevronLeft aria-hidden />
          </Button>
        )}
        className="mx-auto w-full max-w-(--breakpoint-md) shrink-0"
      />
      <div className={cn("mx-auto flex min-h-0 w-full max-w-md flex-1 flex-col gap-4 overflow-y-auto px-5 pt-3", dockClearance)}>
        {error ? <Banner variant="destructive">{error}</Banner> : null}

        {naming ? (
          <Card className="flex flex-col gap-4 p-5">
            <h2 className="font-display text-2xl font-light text-foreground">Name this device</h2>
            <div className="flex flex-col gap-1.5">
              <Label htmlFor="signal-link-device-name">Device name</Label>
              <Input
                id="signal-link-device-name"
                aria-label="Device name"
                value={deviceName}
                disabled={shown.asking}
                onChange={(event) => setDeviceName(event.target.value)}
              />
            </div>
            <Button
              variant="primary"
              className="min-h-12 w-full"
              loading={shown.asking}
              disabled={shown.asking || deviceName.trim() === ""}
              onClick={() => runDesk((desk) => desk.confirmLink(deviceName.trim()))}
            >
              Finish linking
            </Button>
          </Card>
        ) : hasLinkError ? (
          <Card data-signal-link-error="" className="flex flex-col gap-4 p-5">
            <h2 className="font-display text-2xl font-light text-foreground">Linking failed</h2>
            <p className="text-sm text-muted-foreground">
              Device linking did not finish. Generate a new QR code to try again.
            </p>
            <div className="flex flex-col gap-1.5">
              <Label htmlFor="signal-link-retry-device-name">Device name</Label>
              <Input
                id="signal-link-retry-device-name"
                aria-label="Device name"
                value={deviceName}
                disabled={shown.asking}
                onChange={(event) => setDeviceName(event.target.value)}
              />
            </div>
            <Button
              variant="primary"
              className="min-h-12 w-full gap-2"
              loading={shown.asking}
              disabled={shown.asking}
              onClick={() => runDesk((desk) => desk.startLinkQr(deviceName.trim() || "Alpha Phone"))}
            >
              <QrCode aria-hidden className="size-4" />
              New QR
            </Button>
          </Card>
        ) : (
          <Card className="flex flex-col items-center gap-4 p-5">
            <div className="flex w-full items-center justify-between gap-2">
              <span className="text-sm font-semibold text-foreground">Scan from primary phone</span>
              {expired || hasExpiry ? (
                <span
                  data-signal-qr-expiry=""
                  className={expired ? "rounded-chip bg-secondary px-2.5 py-1 text-xs font-semibold text-warn tabular-nums" : "rounded-chip bg-secondary px-2.5 py-1 text-xs font-semibold text-ok tabular-nums"}
                >
                  {expired ? "Expired" : formatCountdownMs(remainingMs)}
                </span>
              ) : null}
            </div>

            {qrUri !== "" ? (
              <div data-signal-link-uri={qrUri} className={expired ? "opacity-30" : ""}>
                <WalletQr value={qrUri} label="Signal device-link QR code" />
              </div>
            ) : (
              <div className="flex size-56 items-center justify-center rounded-lg bg-secondary">
                <Spinner label="Generating linking QR code" />
              </div>
            )}

            <p className="text-center text-xs text-muted-foreground">
              Linking syncs your contacts and new messages. Earlier chat history stays on your primary phone.
            </p>

            <div className="flex w-full gap-2">
              <Button
                variant="secondary"
                className="min-h-11 flex-1 gap-1.5"
                loading={shown.asking}
                disabled={shown.asking}
                onClick={() => runDesk((desk) => desk.startLinkQr(deviceName))}
              >
                <RefreshCw aria-hidden className="size-4" />
                Refresh QR
              </Button>
              <Button
                variant="secondary"
                className="min-h-11 flex-1 gap-1.5"
                disabled={qrUri === ""}
                onClick={() => onCopy(qrUri, "Link copied")}
              >
                <Copy aria-hidden className="size-4" />
                Copy link
              </Button>
            </div>

            <Button
              variant="outline"
              className="min-h-11 w-full"
              disabled={shown.asking}
              onClick={() => runDesk((desk) => desk.look())}
            >
              Check link status
            </Button>
          </Card>
        )}
      </div>
    </div>
  );
}

function EncryptedBackupCard({
  asking,
  onError,
  onImport,
}: {
  readonly asking: boolean;
  readonly onError: (message: string | undefined) => void;
  readonly onImport: (input: { readonly passphrase: string; readonly backupPayload: string; readonly backupMac: string }) => void;
}) {
  const [passphrase, setPassphrase] = useState("");
  const [backupPayload, setBackupPayload] = useState("");
  const [backupMac, setBackupMac] = useState("");
  const [fileName, setFileName] = useState<string | undefined>(undefined);
  const fileRef = useRef<HTMLInputElement | null>(null);

  const handleFile = (file: File | undefined) => {
    if (file === undefined) return;
    onError(undefined);
    const reader = new FileReader();
    reader.onerror = () => {
      onError("Couldn't read that backup file.");
    };
    reader.onload = () => {
      const raw = typeof reader.result === "string" ? reader.result : "";
      try {
        const parsed = JSON.parse(raw) as Record<string, unknown>;
        const payload = typeof parsed.payload === "string"
          ? parsed.payload
          : typeof parsed.backupPayload === "string"
            ? parsed.backupPayload
            : "";
        const mac = typeof parsed.mac === "string"
          ? parsed.mac
          : typeof parsed.backupMac === "string"
            ? parsed.backupMac
            : "";
        if (payload === "" || mac === "") {
          onError("That file isn't a valid Signal backup.");
          return;
        }
        setBackupPayload(payload);
        setBackupMac(mac);
        setFileName(file.name);
      } catch {
        onError("That file isn't a valid Signal backup.");
      }
    };
    reader.readAsText(file);
  };

  const hasValidBackup = backupPayload !== "" && backupMac !== "";

  return (
    <Card className="flex flex-col gap-4 p-5">
      <div className="flex flex-col gap-2">
        <div className="flex items-center justify-between gap-2">
          <Label>Encrypted backup file</Label>
          {fileName ? <span className="truncate font-mono text-xs text-muted-foreground">{fileName}</span> : null}
        </div>
        <Button
          variant="secondary"
          className="min-h-11 w-full gap-2"
          disabled={asking}
          onClick={() => fileRef.current?.click()}
        >
          <Upload aria-hidden className="size-4" />
          {fileName ? "Replace backup file" : "Choose backup file"}
        </Button>
        <Input
          ref={fileRef}
          type="file"
          hidden
          className="hidden"
          aria-label="Backup file"
          accept=".backup,.json,application/json"
          onChange={(event) => {
            handleFile(event.target.files?.[0]);
            event.target.value = "";
          }}
        />
      </div>

      <div className="flex flex-col gap-1.5">
        <Label htmlFor="signal-mig-backup">30-digit backup passphrase</Label>
        <Textarea
          id="signal-mig-backup"
          aria-label="Backup passphrase"
          rows={3}
          className="font-mono"
          placeholder="30-digit backup passphrase (6 groups of 5)"
          value={passphrase}
          disabled={asking}
          onChange={(event) => {
            onError(undefined);
            setPassphrase(event.target.value);
          }}
        />
      </div>

      <Button
        variant="primary"
        className="min-h-12 w-full gap-2"
        loading={asking}
        disabled={asking || !hasValidBackup || passphrase.replace(/\s+/gu, "").length < 8}
        onClick={() => {
          onError(undefined);
          onImport({
            passphrase: passphrase.trim(),
            backupPayload,
            backupMac,
          });
        }}
      >
        <Upload aria-hidden className="size-4" />
        Import backup
      </Button>
    </Card>
  );
}

/** Account transfer and restoration flow: Signal PIN recovery, Direct Device Transfer, and Encrypted Backup. */
export function MigrateAccountFlow({
  shown,
  onBackToHub,
  runDesk,
}: {
  readonly shown: SignalShown;
  readonly onBackToHub: () => void;
  readonly runDesk: RunDesk;
}) {
  const auth = shown.status?.auth;
  const stage = auth?.stage;
  const stageTab = migrateTabForStage(stage);
  const [prevStage, setPrevStage] = useState(stage);
  const [tab, setTab] = useState<Exclude<TransferMethod, "NoTransfer">>(stageTab ?? "Svr2PinRecovery");
  const [phone, setPhone] = useState("");
  const [pin, setPin] = useState("");
  const [localError, setLocalError] = useState<string | undefined>(undefined);

  if (stage !== prevStage) {
    setPrevStage(stage);
    if (stageTab !== undefined) setTab(stageTab);
  }

  const pinTriesLeft = auth?.pinTriesLeft ?? 10;
  const pinLocked = auth?.trouble === "PinLocked" || pinTriesLeft <= 0;
  const sasPending = auth?.sasPending === true && auth.stage === "MigrateDeviceTransfer";
  const rawCode = shown.status?.sasCode;
  const sasCode = sasPending && rawCode !== undefined && /^\d{3} ?\d{3}$/u.test(rawCode) ? rawCode : undefined;
  const transferUri = shown.status?.qrUri ?? "";
  const error = localError ?? shown.actionError ?? (auth ? signalTroubleMessage(auth.trouble) : undefined);

  const handleTabChange = (next: string) => {
    setLocalError(undefined);
    setTab(next as Exclude<TransferMethod, "NoTransfer">);
  };

  const handlePinRestore = () => {
    const trimmedPhone = phone.trim();
    const normalizedPhone = trimmedPhone === "" ? "" : normalizeSignalPhone(trimmedPhone);
    if (trimmedPhone !== "" && !isValidSignalPhone(normalizedPhone)) {
      setLocalError("Enter a phone number with country code (e.g. +1 415 555 0199).");
      return;
    }
    setLocalError(undefined);
    runDesk((desk) => desk.migrateVerify({
      method: "Svr2PinRecovery",
      pin: pin.trim(),
      ...(normalizedPhone !== "" ? { phone: normalizedPhone } : {}),
    }));
  };

  return (
    <div
      data-alpha-sensitive="true"
      data-signal-surface="migrate"
      className="flex h-full min-h-0 flex-col bg-background pt-[var(--alpha-safe-top)] text-foreground"
    >
      <AppHeader
        title="Transfer & restore"
        detail
        leading={(
          <Button variant="ghost" size="icon" aria-label="Back" onClick={onBackToHub}>
            <ChevronLeft aria-hidden />
          </Button>
        )}
        className="mx-auto w-full max-w-(--breakpoint-md) shrink-0"
      />
      <div className={cn("mx-auto flex min-h-0 w-full max-w-md flex-1 flex-col gap-4 overflow-y-auto px-5 pt-2", dockClearance)}>
        <Tabs value={tab} onValueChange={handleTabChange}>
          <TabsList aria-label="Restore method">
            <TabsTrigger value="Svr2PinRecovery">PIN</TabsTrigger>
            <TabsTrigger value="DirectDeviceTransfer">Transfer</TabsTrigger>
            <TabsTrigger value="EncryptedBackupImport">Backup</TabsTrigger>
          </TabsList>
        </Tabs>

        {error ? <Banner variant={pinLocked ? "destructive" : "warn"}>{error}</Banner> : null}

        {tab === "Svr2PinRecovery" ? (
          <Card className="flex flex-col gap-4 p-5">
            <div className="flex items-center justify-between gap-2">
              <span className="text-sm font-semibold text-foreground">Signal PIN</span>
              <span
                data-signal-pin-tries=""
                className={pinTriesLeft <= 3 ? "rounded-chip bg-secondary px-2.5 py-1 text-xs font-semibold text-warn tabular-nums" : "rounded-chip bg-secondary px-2.5 py-1 text-xs font-semibold text-muted-foreground tabular-nums"}
              >
                {pinTriesLeft === 1 ? "1 attempt left" : `${pinTriesLeft} attempts left`}
              </span>
            </div>
            <div className="flex flex-col gap-1.5">
              <Label htmlFor="signal-mig-phone">Phone number</Label>
              <Input
                id="signal-mig-phone"
                aria-label="Recovery phone number"
                type="tel"
                placeholder="+1 415 555 0199"
                className="font-mono"
                value={phone}
                disabled={shown.asking || pinLocked}
                onChange={(event) => {
                  setLocalError(undefined);
                  setPhone(event.target.value);
                }}
              />
            </div>
            <div className="flex flex-col gap-1.5">
              <Label htmlFor="signal-mig-pin">Signal PIN</Label>
              <Input
                id="signal-mig-pin"
                aria-label="Recovery Signal PIN"
                type="password"
                placeholder="Enter Signal PIN"
                className="font-mono"
                value={pin}
                disabled={shown.asking || pinLocked}
                onChange={(event) => {
                  setLocalError(undefined);
                  setPin(event.target.value);
                }}
              />
            </div>
            <Button
              variant="primary"
              className="min-h-12 w-full"
              loading={shown.asking}
              disabled={shown.asking || pinLocked || pin.trim() === ""}
              onClick={handlePinRestore}
            >
              Restore account
            </Button>
          </Card>
        ) : tab === "DirectDeviceTransfer" ? (
          sasPending ? (
            <Card className="flex flex-col items-center gap-4 p-5 text-center">
              <span className="inline-flex items-center gap-1.5 rounded-chip bg-secondary px-3 py-1 text-xs font-semibold text-foreground">
                <ShieldCheck aria-hidden className="size-4 text-primary" />
                Verify code
              </span>
              <div
                data-signal-sas-code=""
                className="font-mono text-3xl font-semibold tracking-caps text-foreground tabular-nums"
              >
                {sasCode ?? "Waiting for a code"}
              </div>
              <p className="text-sm text-muted-foreground">Confirm both devices show this code.</p>
              <div className="flex w-full gap-2">
                <Button
                  variant="secondary"
                  className="min-h-12 flex-1"
                  disabled={shown.asking}
                  onClick={() => runDesk((desk) => desk.migrateVerify({ method: "DirectDeviceTransfer", matched: false }))}
                >
                  Cancel
                </Button>
                <Button
                  variant="primary"
                  className="min-h-12 flex-1"
                  loading={shown.asking}
                  disabled={shown.asking || sasCode === undefined}
                  onClick={() => runDesk((desk) => desk.migrateVerify({ method: "DirectDeviceTransfer", matched: true, displayedCode: sasCode }))}
                >
                  Codes match
                </Button>
              </div>
            </Card>
          ) : (
            <Card className="flex flex-col items-center gap-4 p-5">
              <span className="text-sm font-semibold text-foreground">Scan from previous phone</span>
              {transferUri !== "" ? (
                <WalletQr value={transferUri} label="Signal direct device transfer QR code" />
              ) : (
                <div className="flex size-48 items-center justify-center rounded-lg bg-secondary text-muted-foreground">
                  <ArrowLeftRight aria-hidden className="size-10" />
                </div>
              )}
              <Button
                variant="primary"
                className="min-h-12 w-full gap-2"
                loading={shown.asking}
                disabled={shown.asking}
                onClick={() => runDesk((desk) => desk.migrateStart({ method: "DirectDeviceTransfer" }))}
              >
                <ArrowLeftRight aria-hidden className="size-4" />
                Start device transfer
              </Button>
            </Card>
          )
        ) : (
          <EncryptedBackupCard
            asking={shown.asking}
            onError={setLocalError}
            onImport={(input) => {
              runDesk((desk) => desk.migrateVerify({
                method: "EncryptedBackupImport",
                ...input,
              }));
            }}
          />
        )}
      </div>
    </div>
  );
}

/** Coordinates Signal's unauthenticated onboarding hub, registration wizard, secondary QR linking, and migration flows. */
export function SignalOnboardingScreen({ shown, onBack, onCopy, runDesk }: SignalOnboardingScreenProps) {
  const [chosen, setChosen] = useState<EntryMode | undefined>(undefined);
  const fromStage = stageEntryMode(shown.status?.auth.stage);
  const mode: EntryMode = chosen ?? (fromStage ?? "hub");
  const auth = shown.status?.auth;
  const trouble = shown.actionError ?? (auth ? signalTroubleMessage(auth.trouble) : undefined);

  const backToHub = () => {
    setChosen("hub");
    if (fromStage !== undefined) {
      runDesk((desk) => desk.cancelOnboarding());
    } else {
      runDesk((desk) => desk.clearError());
    }
  };

  if (mode === "register") {
    return (
      <RegisterAccountFlow
        shown={shown}
        onBackToHub={backToHub}
        runDesk={runDesk}
      />
    );
  }
  if (mode === "link") {
    return (
      <LinkSecondaryFlow
        shown={shown}
        onBackToHub={backToHub}
        onCopy={onCopy}
        runDesk={runDesk}
      />
    );
  }
  if (mode === "migrate") {
    return (
      <MigrateAccountFlow
        shown={shown}
        onBackToHub={backToHub}
        runDesk={runDesk}
      />
    );
  }
  const linkedDeviceOnly = shown.backend === "android-loopback";
  return (
    <SignalOnboardingView
      onBack={onBack}
      linkedDeviceOnly={linkedDeviceOnly}
      trouble={trouble}
      onChooseRegister={() => {
        runDesk((desk) => desk.clearError());
        setChosen("register");
      }}
      onChooseLink={() => {
        runDesk((desk) => desk.clearError());
        setChosen("link");
        runDesk((desk) => desk.startLinkQr("Alpha Phone"));
      }}
      onChooseMigrate={() => {
        runDesk((desk) => desk.clearError());
        setChosen("migrate");
      }}
    />
  );
}
