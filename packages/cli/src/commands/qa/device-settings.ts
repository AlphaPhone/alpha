import type { Adb } from "./device-adb.ts";
import { record, text } from "./device-data.ts";
import { openPage } from "./device-page.ts";
import type { DeviceCaseResult } from "./device-run.ts";

const STREAMS = { voiceCall: 0, system: 1, ring: 2, media: 3, alarm: 4, notification: 5, accessibility: 10 } as const;
type Stream = keyof typeof STREAMS;
const RINGER_MODES = ["SILENT", "VIBRATE", "NORMAL"] as const;
const NIGHT_MODES = ["yes", "no", "auto"] as const;

const DND = ["off", "priority", "none", "alarms"] as const;

/** Alpha's own preferences a case may change through Settings or Ask Alpha: voice mode, model, AI mode and the preferences document that holds Ask before Alpha acts. */
const ALPHA_KEYS = ["alpha.voiceMode", "alpha.llmMode", "alpha.aiMode", "alpha.localModel", "alpha.preferences", "alpha.appearance", "alpha.textScale"] as const;

/** The owner's phone settings a run of the matrix may change, as Android and Alpha report them. */
export interface PhoneSettings {
  readonly volumes: Readonly<Record<Stream, number>>;
  readonly ringer: (typeof RINGER_MODES)[number] | "unknown";
  readonly night: string;
  readonly fontScale: string;
  /** Do Not Disturb, as `zen_mode` numbers it: 0 off, 1 priority, 2 none, 3 alarms. */
  readonly zen: string;
  readonly brightness: string;
  /** 1 while the phone sets the brightness itself. */
  readonly brightnessMode: string;
  /** Alpha's shared preferences by key, a key it does not hold absent; undefined where Alpha's page could not be read. */
  readonly alpha: Readonly<Record<string, string>> | undefined;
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
  `echo "zen=$(settings get global zen_mode)"`,
  `echo "brightness=$(settings get system screen_brightness)"`,
  `echo "brightnessMode=$(settings get system screen_brightness_mode)"`,
].join("; ");

/** Calls `method` of Alpha's native plugin `plugin` through its page, and answers what it resolved with. */
async function alphaCall(adb: Adb, plugin: string, method: string, options: Readonly<Record<string, unknown>>): Promise<unknown> {
  const page = await openPage(adb);
  try {
    return await page.evaluate(`Capacitor.nativePromise(${JSON.stringify(plugin)}, ${JSON.stringify(method)}, ${JSON.stringify(options)})`);
  } finally {
    await page.close();
  }
}

async function alphaPreferences(adb: Adb): Promise<Readonly<Record<string, string>> | undefined> {
  const snapshot = record(await alphaCall(adb, "AlphaPreferences", "snapshot", {}).catch(() => undefined)).values;
  const values = record(snapshot);
  if (values !== snapshot) return undefined;
  return Object.fromEntries(ALPHA_KEYS.flatMap((key) => (typeof values[key] === "string" ? [[key, values[key]]] : [])));
}

/** The phone's volumes per stream, ringer mode, night mode, font scale, Do Not Disturb, brightness and Alpha's own preferences now. */
export async function readSettings(adb: Adb): Promise<PhoneSettings> {
  const said = new Map((await adb.shell(READ)).split("\n").map((line) => line.trim()).filter((line) => line.includes("="))
    .map((line) => [line.slice(0, line.indexOf("=")), line.slice(line.indexOf("=") + 1)] as const));
  const volume = (name: Stream) => Number(/-> (\d+)/.exec(said.get(name) ?? "")?.[1] ?? Number.NaN);
  return {
    volumes: Object.fromEntries(Object.keys(STREAMS).map((name) => [name, volume(name as Stream)])) as Record<Stream, number>,
    ringer: RINGER_MODES.find((_, index) => String(index) === said.get("ringer")) ?? "unknown",
    night: /Night mode: (\S+)/.exec(said.get("night") ?? "")?.[1] ?? "",
    fontScale: (said.get("fontScale") ?? "").trim(),
    zen: (said.get("zen") ?? "").trim(),
    brightness: (said.get("brightness") ?? "").trim(),
    brightnessMode: (said.get("brightnessMode") ?? "").trim(),
    alpha: await alphaPreferences(adb),
  };
}

const alphaChanged = (before: PhoneSettings["alpha"], after: PhoneSettings["alpha"]) =>
  before === undefined || after === undefined ? [] : ALPHA_KEYS.filter((key) => before[key] !== after[key]);

/** What differs between two readings of the phone's settings, one line each. */
export function settingsChanged(before: PhoneSettings, after: PhoneSettings): readonly string[] {
  return [
    ...Object.keys(STREAMS).map((name) => name as Stream).filter((name) => !Object.is(before.volumes[name], after.volumes[name]))
      .map((name) => `${name} volume ${String(before.volumes[name])} → ${String(after.volumes[name])}`),
    ...(before.ringer === after.ringer ? [] : [`ringer ${before.ringer} → ${after.ringer}`]),
    ...(before.night === after.night ? [] : [`night mode ${before.night} → ${after.night}`]),
    ...(before.fontScale === after.fontScale ? [] : [`font scale ${before.fontScale} → ${after.fontScale}`]),
    ...(before.zen === after.zen ? [] : [`Do Not Disturb (zen_mode) ${before.zen} → ${after.zen}`]),
    ...(before.brightness === after.brightness && before.brightnessMode === after.brightnessMode ? [] : [`brightness ${before.brightness} (mode ${before.brightnessMode}) → ${after.brightness} (mode ${after.brightnessMode})`]),
    ...alphaChanged(before.alpha, after.alpha).map((key) => `Alpha's ${key} ${before.alpha?.[key] ?? "unset"} → ${after.alpha?.[key] ?? "unset"}`),
  ];
}

/**
 * Sets back each of `before` the phone no longer has, volumes before the ringer mode that a ring volume changes, and
 * Alpha's preferences through its own page; turns the torch off when `lit`, since Android does not say whether it is on.
 * Says what had changed and what still differs.
 */
export async function restoreSettings(adb: Adb, before: PhoneSettings, lit: boolean): Promise<{ readonly changed: readonly string[]; readonly notRestored: readonly string[] }> {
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
    ...(before.zen === now.zen || !/^[0-3]$/.test(before.zen) ? [] : [`cmd notification set_dnd ${DND[Number(before.zen)] ?? "off"}`]),
    ...(before.brightness === now.brightness && before.brightnessMode === now.brightnessMode) || !/^\d+$/.test(before.brightness) || !/^[01]$/.test(before.brightnessMode) ? []
      : [`settings put system screen_brightness_mode 0`, `settings put system screen_brightness ${before.brightness}`, `settings put system screen_brightness_mode ${before.brightnessMode}`],
  ];
  if (commands.length > 0) await adb.shell(commands.join("; "));
  const torch = lit ? await alphaCall(adb, "ElizaSystem", "setFlashlight", { enabled: false }).then(() => [], (error: unknown) => [`the torch, which a case lit, could not be turned off: ${error instanceof Error ? error.message : String(error)}`]) : [];
  for (const key of alphaChanged(before.alpha, now.alpha)) {
    const was = before.alpha?.[key];
    await alphaCall(adb, "AlphaPreferences", was === undefined ? "remove" : "set", was === undefined ? { key } : { key, value: was }).catch(() => undefined);
  }
  const after = await readSettings(adb);
  const unread = before.alpha === undefined || after.alpha === undefined ? ["Alpha's preferences, which its page did not give, so they were not checked"] : [];
  return { changed: [...settingsChanged(before, now), ...(lit ? ["a case operated the flashlight"] : [])], notRestored: [...settingsChanged(before, after), ...torch, ...unread] };
}

const READ_OPERATIONS = /(?:^|_)(?:read|list|search)(?:_|$)/;
const READ_ACTIONS = /^(VIEWS|REPLY|NONE|IGNORE|CONTINUE)$|_(GET|READ|LIST\w*|SEARCH\w*|STATUS)$/;
const READ_ASKS = /^(list|get|read|search|status|show|find)$/;

/** The changes each case's turn made that stay after it: device operations the phone applied, and agent actions that were done, other than reads. */
export function sideEffectsOf(results: readonly DeviceCaseResult[]): readonly SideEffect[] {
  return results.flatMap((result) => {
    const turn = result.device?.turn;
    if (turn === undefined) return [];
    const applied = turn.operations.filter((operation) => /Applied|Unknown/.test(operation.phase) && (!READ_OPERATIONS.test(operation.type) || /(?:^|_)mark_/.test(operation.type)))
      .map((operation) => ({ id: result.id, what: `${operation.type} (${operation.phase})`, detail: { operation: operation.operation, result: operation.result } }));
    const done = turn.steps
      .filter((step) => (step.outcome === "RecordedDone" || step.outcome === "RecordedPartly") && !READ_ACTIONS.test(step.action) && !READ_ASKS.test(text(step.args.action) || text(step.args.op)))
      .map((step) => ({ id: result.id, what: step.outcome === "RecordedPartly" ? step.action + " (RecordedPartly)" : step.action, detail: step.args }));
    return [...applied, ...done];
  });
}
