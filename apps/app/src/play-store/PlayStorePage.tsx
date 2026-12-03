// spec/app/playStore/index.md, "Story: Install Sandboxed Google Play in strict verified order"
import { Banner, Button, ConfirmDialog, ListGroup, ListRow, SettingsPage, Spinner, StatusDot } from "@repo/ui";
import type { ManagedRuntime } from "effect";
import { Download, Lock, Package, RefreshCw, ShieldCheck, Trash2 } from "lucide-react";
import { useState } from "react";
import type { Machine } from "../../gen/app__playStore.effect.vibe";
import { useMachine } from "../../gen/app__playStore.react.ts";
import { isMidInstall, type FailureCode, type PlayPhase, type PlayStoreState } from "../../gen/app__playStore.ts";
import { From } from "../runtime/index.vibe";

interface PlayStorePageProps {
  /** Runtime providing the `app__playStore` state machine. */
  readonly runtime: ManagedRuntime.ManagedRuntime<Machine, unknown>;
  /** Navigates back to the parent Settings page when mounted inside Settings. */
  readonly onBack?: () => void;
  /** Accessible back label matching Settings conventions. */
  readonly backLabel?: string;
}

const PHASE_LABEL: Readonly<Record<PlayPhase, string>> = {
  Idle: "Not installed",
  Verifying: "Verifying package signatures",
  InstallingGsf: "Installing Google Services Framework",
  InstallingGms: "Installing Google Play Services",
  InstallingStore: "Installing Google Play Store",
  Installed: "Installed (Sandboxed)",
  Failed: "Needs attention",
};

const FAILURE_MESSAGE: Readonly<Record<FailureCode, string>> = {
  NoFailure: "",
  GmsCompatUnavailable: "GrapheneOS GmsCompat and AlphaPlayInstaller are required on this OS build.",
  VerificationFailed: "Package signature or manifest verification failed. Nothing was installed.",
  GsfInstallFailed: "Google Services Framework failed to install into the user sandbox.",
  GmsInstallFailed: "Google Play Services failed to install. Play Store installation was halted.",
  StoreInstallFailed: "Google Play Store failed to install into the user sandbox.",
  PrivilegedGrantDetected: "Blocked: a Google package reported system privileges or left the /data/app sandbox.",
  UninstallFailed: "Could not remove all sandboxed Google Play packages.",
};

function packageStepState(installed: boolean, active: boolean): string {
  if (installed) return "Installed";
  if (active) return "Installing";
  return "Waiting";
}

function statusDotKind(state: PlayStoreState): "ok" | "busy" | "warn" | "off" {
  if (state.removing || isMidInstall(state.phase)) return "busy";
  if (state.phase === "Installed") return "ok";
  if (state.phase === "Failed") return "warn";
  return "off";
}

/**
 * Clean stock-Android Settings screen for 1-tap Sandboxed Google Play under GmsCompat.
 * Every control is offered strictly when the verified state machine allows it.
 * @model spec/app/playStore/index.md
 */
export function PlayStorePage({ runtime, onBack, backLabel = "Back to Settings" }: PlayStorePageProps) {
  const { state, can, send } = useMachine(runtime);
  const [confirmRemove, setConfirmRemove] = useState(false);

  if (state === undefined) {
    return (
      <SettingsPage title="Google Play" onBack={onBack} backLabel={backLabel}>
        <div className="flex items-center justify-center py-12">
          <Spinner label="Checking Sandboxed Google Play" />
        </div>
      </SettingsPage>
    );
  }

  const busy = isMidInstall(state.phase) || state.removing;
  const mayInstall = can({ type: "requestInstall" }, From.owner);
  const mayRefresh = can({ type: "requestRefresh" }, From.owner);
  const mayUninstall = can({ type: "requestUninstall" }, From.owner);
  const failureDetail = FAILURE_MESSAGE[state.failure];

  return (
    <SettingsPage
      title="Google Play"
      onBack={onBack}
      backLabel={backLabel}
      actions={mayRefresh ? (
        <Button
          variant="ghost"
          size="icon"
          aria-label="Refresh sandbox status"
          onClick={() => void send({ type: "requestRefresh" }, From.owner)}
        >
          <RefreshCw aria-hidden className="size-5" />
        </Button>
      ) : undefined}
    >
      <div className="flex flex-col gap-4">
        {failureDetail ? (
          <Banner
            data-play-store-failure={state.failure}
            variant={state.failure === "PrivilegedGrantDetected" ? "destructive" : "warn"}
          >
            <p className="text-sm leading-normal text-foreground">{failureDetail}</p>
          </Banner>
        ) : null}

        <ListGroup>
          <ListRow
            title="Sandboxed Google Play"
            detail={state.removing ? "Removing user-app packages" : PHASE_LABEL[state.phase]}
            leading={<Package />}
            trailing={busy ? <Spinner size="sm" label={PHASE_LABEL[state.phase]} /> : <StatusDot status={statusDotKind(state)} label={PHASE_LABEL[state.phase]} />}
          />
          {mayInstall ? (
            <div className="flex items-center justify-end gap-2 px-4.5 py-3">
              <Button
                data-play-store-install=""
                variant="primary"
                onClick={() => void send({ type: "requestInstall" }, From.owner)}
              >
                <Download aria-hidden className="size-4" />
                {state.phase === "Failed" ? "Retry install" : "Install Google Play"}
              </Button>
            </div>
          ) : null}
          {mayUninstall ? (
            <div className="flex items-center justify-end gap-2 px-4.5 py-3">
              <Button
                data-play-store-remove=""
                variant="destructive"
                onClick={() => setConfirmRemove(true)}
              >
                <Trash2 aria-hidden className="size-4" />
                Remove Google Play
              </Button>
            </div>
          ) : null}
        </ListGroup>

        <ListGroup heading="Install order">
          <ListRow
            title="1. Google Services Framework"
            detail="com.google.android.gsf"
            trailing={packageStepState(state.gsfInstalled, state.phase === "InstallingGsf")}
          />
          <ListRow
            title="2. Google Play Services"
            detail="com.google.android.gms"
            trailing={packageStepState(state.gmsInstalled, state.phase === "InstallingGms")}
          />
          <ListRow
            title="3. Google Play Store"
            detail="com.android.vending"
            trailing={packageStepState(state.storeInstalled, state.phase === "InstallingStore")}
          />
        </ListGroup>

        <ListGroup heading="Sandbox guarantees">
          <ListRow
            title="Compatibility layer"
            detail="GrapheneOS GmsCompat + AlphaPlayInstaller"
            leading={<ShieldCheck />}
            trailing={state.gmsCompatReady ? "Active" : "Unavailable"}
          />
          <ListRow
            title="Install partition"
            detail="Standard unprivileged user apps"
            leading={<Lock />}
            trailing={state.sandboxedInDataApp ? "/data/app" : "Violation"}
          />
          <ListRow
            title="Google privileged grants"
            detail="System and priv-app allowlist entries"
            trailing={state.googlePrivAppGrants === 0 ? "0 grants" : `${String(state.googlePrivAppGrants)} detected`}
          />
        </ListGroup>
      </div>

      <ConfirmDialog
        open={confirmRemove}
        title="Remove Sandboxed Google Play?"
        confirmLabel="Remove"
        destructive
        onCancel={() => setConfirmRemove(false)}
        onConfirm={() => {
          setConfirmRemove(false);
          void send({ type: "requestUninstall" }, From.owner);
        }}
      >
        Google Play Store, Google Play Services, and Google Services Framework will be removed from user app storage.
      </ConfirmDialog>
    </SettingsPage>
  );
}
