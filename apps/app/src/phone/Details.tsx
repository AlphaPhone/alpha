// spec/app/phone/details.md, "Story: See my SIM, carrier and number on the image"; spec/app/phone/details.md, "Story: Keep Alpha as my phone and SMS app"
import { Alert, Banner, Button, ListGroup, ListRow, SettingsFactRow, Spinner } from "@repo/ui";
import { Effect, type ManagedRuntime } from "effect";
import { ChevronRight, ExternalLink } from "lucide-react";
import type { Line, Machine as DetailsMachine } from "../../gen/app__phone__details.effect.vibe";
import { imeiElsewhere, simSummary } from "../../gen/app__phone__details.ts";
import { useMachine } from "../../gen/app__phone__details.react.ts";
import { SystemSettings, openCarrierSettings } from "../platform/index.vibe";

export interface DetailsProps {
  /** Provides the page's machine, the area's own, and Android settings handoffs. */
  runtime: ManagedRuntime.ManagedRuntime<DetailsMachine | SystemSettings, unknown>;
}

const networks = { NoService: "No service", Network2g: "2G", Network3g: "3G", Network4g: "4G", Network5g: "5G", WifiCalling: "Wi-Fi calling", NetworkUnknown: "Unknown network" } as const;
const voicemails = { VoicemailOn: "Set up", VoicemailNotSetUp: "Not set up", VoicemailNotOffered: "Not offered" } as const;

function LineRows({ line }: { line: Line }) {
  return (
    <ListGroup heading={line.simName || line.carrier || `SIM ${line.slot + 1}`}>
      <SettingsFactRow title="Carrier" reading={{ word: "reported", value: line.carrier }} />
      <SettingsFactRow title="Number" reading={{ word: "reported", value: line.number || "Not shown" }} />
      <SettingsFactRow title="Network" reading={{ word: "reported", value: `${networks[line.network]}${line.roaming ? " · Roaming" : ""}` }} />
      <SettingsFactRow title="Signal" reading={{ word: "reported", value: line.signal < 0 ? "Unknown" : `${line.signal} of 4` }} />
      {line.embedded && <SettingsFactRow title="SIM type" reading={{ word: "reported", value: "eSIM" }} />}
      {line.imei !== "" && <SettingsFactRow title="IMEI" reading={{ word: "reported", value: line.imei }} />}
    </ListGroup>
  );
}

/**
 * Settings → Phone: each line's SIM, carrier, number, network and signal, and the apps that handle calls and texts, read
 * when the page opens and forgotten when it closes.
 * @model spec/app/phone/details.md
 */
export function Details({ runtime }: DetailsProps) {
  const { state, cause, can, send } = useMachine(runtime);
  if (cause) return <Alert variant="destructive" className="m-4">Couldn’t load phone details</Alert>;
  if (!state?.shown) return null;
  const summary = simSummary(state);
  const openSettings = (target: "AppPermissions" | "MobileNetworks" | "AboutPhone") => {
    void runtime.runPromiseExit(Effect.flatMap(SystemSettings, (settings) => settings.open(target, "")));
  };
  const openVoicemailSettings = () => {
    void runtime.runPromiseExit(Effect.flatMap(openCarrierSettings("voicemail"), (opened) =>
      opened === "refused" ? Effect.flatMap(SystemSettings, (settings) => settings.open("MobileNetworks", "")) : Effect.void,
    ));
  };
  return (
    <section aria-label="Phone details" className="flex flex-col gap-3 pb-2">
      {state.info.status === "Loading" && <div className="flex justify-center py-4"><Spinner label="Reading phone details" /></div>}
      {state.info.status === "Failed" && <Banner variant="destructive" action={can({ type: "refresh" }) && <Button variant="outline" size="sm" onClick={() => void send({ type: "refresh" })}>Retry</Button>}>Couldn’t load details</Banner>}
      {summary === "SimsUnread" && (
        <Banner variant="warn" action={can({ type: "allow" })
          ? <Button size="sm" onClick={() => void send({ type: "allow" })}>Allow</Button>
          : <Button variant="outline" size="sm" onClick={() => openSettings("AppPermissions")}>Open Settings</Button>}>
          {can({ type: "allow" }) ? "Phone access needed" : "Allow phone access in Settings"}
        </Banner>
      )}
      {summary === "NoSim" && <ListRow title="No SIM" />}
      {state.lines.map((line) => <LineRows key={line.slot} line={line} />)}
      {state.info.status === "Loaded" && (
        <>
          <ListGroup heading="Apps">
            <SettingsFactRow title="Calls" reading={{ word: "reported", value: state.holders.phoneAlpha ? "Alpha" : state.holders.phoneApp || "None" }} />
            {can({ type: "roleAsked", sms: false }) && <ListRow title="Set as default phone app" data-story='spec/app/phone/details.md, "Story: Keep Alpha as my phone and SMS app"' data-quint="roleAsked" trailing={<ChevronRight aria-hidden className="size-4" />} onClick={() => void send({ type: "roleAsked", sms: false })} />}
            <SettingsFactRow title="Texts" reading={{ word: "reported", value: state.holders.smsAlpha ? "Alpha" : state.holders.smsApp || "None" }} />
            {can({ type: "roleAsked", sms: true }) && <ListRow title="Set as default SMS app" data-story='spec/app/phone/details.md, "Story: Keep Alpha as my phone and SMS app"' data-quint="roleAsked" trailing={<ChevronRight aria-hidden className="size-4" />} onClick={() => void send({ type: "roleAsked", sms: true })} />}
            {state.voicemail !== "VoicemailUnknown" && <SettingsFactRow title="Voicemail" reading={{ word: "reported", value: voicemails[state.voicemail] }} />}
            {imeiElsewhere(state) && <SettingsFactRow title="IMEI" reading={{ word: "reported", value: "In Android settings" }} />}
          </ListGroup>
          <ListGroup>
            <ListRow
              title={state.voicemail === "VoicemailNotSetUp" ? "Set up voicemail" : "Voicemail settings"}
              trailing={<ExternalLink role="img" aria-label="Opens in Android settings" className="size-4" />}
              onClick={openVoicemailSettings}
            />
            <ListRow
              title="Mobile network"
              trailing={<ExternalLink role="img" aria-label="Opens in Android settings" className="size-4" />}
              onClick={() => openSettings("MobileNetworks")}
            />
          </ListGroup>
        </>
      )}
    </section>
  );
}
