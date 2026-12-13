// spec/app/settings/localPii.md, "Story: Enable or disable local PII redaction and load or unload its model"
import { ListGroup, SettingsSwitchRow } from "@repo/ui";
import { ShieldCheck } from "lucide-react";
import { piiRow, type PiiToggleRow } from "../../gen/app__settings__localPii.ts";
import { useMachine as useSession } from "../../gen/app__account__session.react.ts";
import { piiAuthority } from "./localPii.vibe";
import { useMachine } from "../../gen/app__settings__localPii.react.ts";
import { From } from "../runtime/index.vibe";
import type { SettingsRuntime } from "./Settings.tsx";

const detailByRow: Readonly<Record<PiiToggleRow, string>> = {
  PiiRowLoaded: "Local protection ready · checks personal details before cloud requests",
  PiiRowUnconfirmed: "Change unconfirmed · check the agent connection and try again",
  PiiRowLoading: "Loading model…",
  PiiRowUnloading: "Unloading model…",
  PiiRowUnloaded: "Local scanning off · secret and notification protection stay on",
  PiiRowUnavailable: "Unavailable · secret and notification protection stay on",
};

/** Settings › Privacy switch for loading or unloading Alpha's on-device PII redaction model. */
export function LocalPiiControls({ runtime }: { runtime: SettingsRuntime }) {
  const { state, can, send } = useMachine(runtime);
  const { state: authority } = useSession(runtime, piiAuthority);
  if (!state) return null;
  const row = authority === undefined ? "PiiRowUnavailable" : piiRow(state);
  const busy = row === "PiiRowLoading" || row === "PiiRowUnloading";
  const next = !state.enabled;
  const event = { type: "setEnabled", on: next } as const;
  return (
    <ListGroup heading="On-device PII redaction">
      <SettingsSwitchRow
        title="Local PII redaction"
        detail={detailByRow[row]}
        icon={<ShieldCheck />}
        checked={authority !== undefined && state.enabled}
        locked={authority === undefined}
        saving={busy}
        onCheckedChange={authority !== undefined && can(event, "Owner") ? (checked) => {
          void send({ type: "setEnabled", on: checked }, From.owner);
        } : undefined}
      />
    </ListGroup>
  );
}
