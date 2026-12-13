// spec/app/settings/localPii.md, "Story: Enable or disable local PII redaction and load or unload its model"
import { ListGroup, SettingsSwitchRow } from "@repo/ui";
import { ShieldCheck } from "lucide-react";
import { piiRow, type PiiToggleRow } from "../../gen/app__settings__localPii.ts";
import { useMachine } from "../../gen/app__settings__localPii.react.ts";
import { From } from "../runtime/index.vibe";
import type { SettingsRuntime } from "./Settings.tsx";

const detailByRow: Readonly<Record<PiiToggleRow, string>> = {
  PiiRowLoaded: "Model loaded · protects personal details before cloud requests",
  PiiRowLoading: "Loading model…",
  PiiRowUnloading: "Unloading model…",
  PiiRowUnloaded: "Model unloaded · secret and notification protection stay on",
  PiiRowUnavailable: "Unavailable · secret and notification protection stay on",
};

/** Settings › Privacy switch for loading or unloading Alpha's on-device PII redaction model. */
export function LocalPiiControls({ runtime }: { runtime: SettingsRuntime }) {
  const { state, can, send } = useMachine(runtime);
  if (!state) return null;
  const row = piiRow(state);
  const busy = row === "PiiRowLoading" || row === "PiiRowUnloading";
  const next = !state.enabled;
  const event = { type: "setEnabled", on: next } as const;
  return (
    <ListGroup heading="On-device PII redaction">
      <SettingsSwitchRow
        title="Local PII redaction"
        detail={detailByRow[row]}
        icon={<ShieldCheck />}
        checked={state.enabled}
        saving={busy}
        onCheckedChange={can(event, "Owner") ? (checked) => {
          void send({ type: "setEnabled", on: checked }, From.owner);
        } : undefined}
      />
    </ListGroup>
  );
}
