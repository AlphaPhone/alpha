import type { Adb } from "./device-adb.ts";
import { list, record, text } from "./device-data.ts";
import type { DeviceCaseResult } from "./device-run.ts";

const STREAMS = { voiceCall: 0, system: 1, ring: 2, media: 3, alarm: 4, notification: 5, accessibility: 10 } as const;
type Stream = keyof typeof STREAMS;
const RINGER_MODES = ["SILENT", "VIBRATE", "NORMAL"] as const;
const NIGHT_MODES = ["yes", "no", "auto"] as const;

/** The owner's phone settings a run of the matrix may change, as Android reports them. */
export interface PhoneSettings {
  readonly volumes: Readonly<Record<Stream, number>>;
  readonly ringer: (typeof RINGER_MODES)[number] | "unknown";
  readonly night: string;
  readonly fontScale: string;
}

/** Something a run left on the phone or in the agent that the owner did not have before it. */
export interface SideEffect {
  readonly id: string;
  readonly what: string;
  readonly detail: unknown;
}

const READ = [
  ...Object.entries(STREAMS).map(([name, stream]) => `echo "${name}=$(cmd audio get-stream-volume ${String(stream)})"`),
  `echo "ringer=$(settings get global mode_ringer)"`,
  `echo "night=$(cmd uimode night)"`,
  `echo "fontScale=$(settings get system font_scale)"`,
].join("; ");

/** The phone's volumes per stream, ringer mode, night mode and font scale now. */
export async function readSettings(adb: Adb): Promise<PhoneSettings> {
  const said = new Map((await adb.shell(READ)).split("\n").map((line) => line.trim()).filter((line) => line.includes("="))
    .map((line) => [line.slice(0, line.indexOf("=")), line.slice(line.indexOf("=") + 1)] as const));
  const volume = (name: Stream) => Number(/-> (\d+)/.exec(said.get(name) ?? "")?.[1] ?? Number.NaN);
  return {
    volumes: Object.fromEntries(Object.keys(STREAMS).map((name) => [name, volume(name as Stream)])) as Record<Stream, number>,
    ringer: RINGER_MODES[Number(said.get("ringer"))] ?? "unknown",
    night: /Night mode: (\S+)/.exec(said.get("night") ?? "")?.[1] ?? "",
    fontScale: (said.get("fontScale") ?? "").trim(),
  };
}

/** What differs between two readings of the phone's settings, one line each. */
export function settingsChanged(before: PhoneSettings, after: PhoneSettings): readonly string[] {
  return [
    ...Object.keys(STREAMS).map((name) => name as Stream).filter((name) => before.volumes[name] !== after.volumes[name])
      .map((name) => `${name} volume ${String(before.volumes[name])} → ${String(after.volumes[name])}`),
    ...(before.ringer === after.ringer ? [] : [`ringer ${before.ringer} → ${after.ringer}`]),
    ...(before.night === after.night ? [] : [`night mode ${before.night} → ${after.night}`]),
    ...(before.fontScale === after.fontScale ? [] : [`font scale ${before.fontScale} → ${after.fontScale}`]),
  ];
}

/** Sets back each of `before` the phone no longer has, volumes before the ringer mode that a ring volume changes; says what had changed and what still differs. */
export async function restoreSettings(adb: Adb, before: PhoneSettings): Promise<{ readonly changed: readonly string[]; readonly notRestored: readonly string[] }> {
  const now = await readSettings(adb);
  const volumes = Object.entries(STREAMS).filter(([name]) => Number.isFinite(before.volumes[name as Stream]) && before.volumes[name as Stream] !== now.volumes[name as Stream])
    .map(([name, stream]) => `cmd audio set-volume ${String(stream)} ${String(before.volumes[name as Stream])}`);
  const commands = [
    ...volumes,
    ...(before.ringer !== "unknown" && (volumes.length > 0 || before.ringer !== now.ringer) ? [`cmd audio set-ringer-mode ${before.ringer}`] : []),
    ...(NIGHT_MODES.some((mode) => mode === before.night) && before.night !== now.night ? [`cmd uimode night ${before.night}`] : []),
    ...(before.fontScale === now.fontScale ? []
      : /^\d+(\.\d+)?$/.test(before.fontScale) ? [`settings put system font_scale ${before.fontScale}`]
      : before.fontScale === "null" ? ["settings delete system font_scale"] : []),
  ];
  if (commands.length > 0) await adb.shell(commands.join("; "));
  return { changed: settingsChanged(before, now), notRestored: settingsChanged(before, await readSettings(adb)) };
}

const READ_OPERATIONS = /read|_list|search/;
const READ_ACTIONS = /^(VIEWS|REPLY|NONE|IGNORE|CONTINUE)$|_(GET|READ|LIST\w*|SEARCH\w*|STATUS)$/;
const READ_ASKS = /^(list|get|read|search|status|show|find)$/;

/** A tool step's arguments, recorded as pairs of name and value, as one record. */
function argsOf(args: unknown): Readonly<Record<string, unknown>> {
  return Array.isArray(args) ? Object.fromEntries(list(args).map(list).filter(([key]) => typeof key === "string").map(([key, value]) => [text(key), value])) : record(args);
}

/** The changes each case's turn made that stay after it: device operations the phone applied, and agent actions that were done, other than reads. */
export function sideEffectsOf(results: readonly DeviceCaseResult[]): readonly SideEffect[] {
  return results.flatMap((result) => {
    const turn = result.device?.turn;
    if (turn === undefined) return [];
    const applied = turn.operations.filter((operation) => /Applied|Unknown/.test(operation.phase) && !READ_OPERATIONS.test(operation.type))
      .map((operation) => ({ id: result.id, what: `${operation.type} (${operation.phase})`, detail: { operation: operation.operation, result: operation.result } }));
    const done = turn.steps.map((step) => ({ step, args: argsOf(step.args) }))
      .filter(({ step, args }) => step.outcome === "RecordedDone" && !READ_ACTIONS.test(step.action) && !READ_ASKS.test(text(args.action) || text(args.op)))
      .map(({ step, args }) => ({ id: result.id, what: step.action, detail: args }));
    return [...applied, ...done];
  });
}
