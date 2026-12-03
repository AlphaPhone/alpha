import { scheduler } from "node:timers/promises";
import { count, record, text } from "./device-data.ts";
import type { Page } from "./device-page.ts";

/** What the recorder saw in the page: a plugin call, a native event or call result, or Talk's waveform phase. */
export type VoiceRecordKind = "call" | "event" | "result" | "phase";

/** One thing the page did, on the phone's clock, with every auth, token, credential and cookie key and all audio left out. */
export interface VoiceRecord {
  readonly phoneMs: number;
  readonly kind: VoiceRecordKind;
  readonly plugin?: string;
  readonly name: string;
  readonly data: Readonly<Record<string, unknown>>;
}

/** The Capacitor calls and events of Alpha's voice, recorded from the page while it runs. */
export interface VoiceRecorder {
  /** The phone's clock minus this machine's, measured over the smallest of five round trips. */
  readonly offsetMs: number;
  /** Every record so far, oldest first. */
  readonly records: () => readonly VoiceRecord[];
  /** The phone's clock now, read from this machine's. */
  readonly phoneNow: () => number;
  /** The first record at or after `fromMs` that `wanted` accepts, waiting for it up to `limitMs`. */
  readonly next: (wanted: (one: VoiceRecord) => boolean, fromMs: number, limitMs: number) => Promise<VoiceRecord | undefined>;
  /** Puts the page's own Capacitor logging back as it was and stops recording. */
  readonly close: () => Promise<void>;
}

const BINDING = "__alphaVoiceQaRecord";
const SLOT = "__alphaVoiceQa";
const POLL_MS = 50;

/**
 * The page script: it wraps Capacitor's logToNative and logFromNative, which the bridge calls for every plugin call and
 * every native result while isLoggingEnabled holds, and never throws into them. Listener callbacks are named from the
 * addListener calls it sees, and by the data's shape for listeners added before it.
 */
const HOOK = String.raw`(binding, slot) => {
  const cap = window.Capacitor;
  if (!cap || typeof cap.logToNative !== "function") throw new Error("Capacitor's bridge is not on this page");
  if (window[slot]) window[slot].restore();
  const send = window[binding];
  const saved = { toNative: cap.logToNative, fromNative: cap.logFromNative, enabled: cap.isLoggingEnabled };
  const secret = /auth|token|credential|cookie/i;
  const agent = Object.keys(cap.Plugins || {}).find((name) => name === "ElizaAgent") || "";
  const calls = {
    AlphaVoiceCloud: new Set(["startLiveCapture", "stopLiveCapture", "synthesizeLocal", "stopPlayback", "cancel", "setSpeechOutputMuted"]),
    ElizaCloudSpeech: new Set(["startCloudSpeech", "stopCloudSpeech", "speakCloudSpeech", "cancelCloudSpeech", "setCloudSpeechMuted", "setCloudSpeechOutputMuted"]),
  };
  const results = new Set(["startLiveCapture", "stopLiveCapture", "startCloudSpeech"]);
  const names = new Map();
  const clean = (value, depth) => {
    if (typeof value === "string") return value.length > 2000 ? value.slice(0, 2000) : value;
    if (typeof value !== "object" || value === null) return value;
    if (depth > 5) return null;
    if (Array.isArray(value)) return value.slice(0, 64).map((one) => clean(one, depth + 1));
    const out = {};
    for (const [key, one] of Object.entries(value)) if (!secret.test(key) && key !== "pcm16" && key !== "frames") out[key] = clean(one, depth + 1);
    return out;
  };
  const out = (kind, plugin, name, data) => { try { send(JSON.stringify({ phoneMs: Date.now(), kind, plugin, name, data: clean(data, 0) })); } catch {} };
  const shaped = (data) => "vad" in data || "peak" in data ? "liveCaptureFrames"
    : "final" in data || "soFar" in data ? "liveCaptureTranscript"
    : "reason" in data && "playbackId" in data ? "playbackStopped"
    : "atMs" in data && "playbackId" in data ? "playbackSegmentStarted"
    : Object.keys(data).join(",") === "playbackId" ? "playbackEnded"
    : "captureId" in data && "atMs" in data ? "liveCaptureBargeIn"
    : "captureId" in data ? "liveCaptureEnded"
    : "unnamed:" + Object.keys(data).sort().join(",");
  const eventData = (name, data) => name === "liveCaptureFrames" ? { vad: data.vad, peak: data.peak } : data;
  cap.logToNative = (call) => {
    try {
      const options = call.options || {};
      const plugin = call.pluginId;
      if (call.methodName === "addListener") { if (calls[plugin]) names.set(call.callbackId, { plugin, event: String(options.eventName || "") }); return; }
      if (calls[plugin] && calls[plugin].has(call.methodName)) {
        if (results.has(call.methodName)) names.set(call.callbackId, { plugin, method: call.methodName });
        out("call", plugin, call.methodName, options);
        return;
      }
      if (plugin === agent && /^request/.test(call.methodName)) {
        const path = String(options.path || "").split("?")[0];
        const raw = typeof options.body === "string" ? (() => { try { return JSON.parse(options.body); } catch { return {}; } })() : options.body || {};
        out("call", agent, call.methodName, /^\/api\/conversations\/[^/]+\/messages/.test(path) ? { path, method: options.method, text: typeof raw.text === "string" ? raw.text : "" } : { path, method: options.method });
      }
    } catch {}
  };
  cap.logFromNative = (result) => {
    try {
      const plugin = result.pluginId;
      if (!calls[plugin]) return;
      const seen = names.get(result.callbackId);
      const data = result.data && typeof result.data === "object" ? result.data : {};
      if (seen && seen.event) { out("event", plugin, seen.event, eventData(seen.event, data)); return; }
      if (seen && seen.method) { out("result", plugin, seen.method, result.success === false ? { failed: true } : data); names.delete(result.callbackId); return; }
      if (result.methodName === "addListener") {
        const name = plugin === "ElizaCloudSpeech" && "type" in data ? "cloudSpeechEvent" : shaped(data);
        out("event", plugin, name, eventData(name, data));
      }
    } catch {}
  };
  cap.isLoggingEnabled = true;
  let phase;
  const look = () => {
    try {
      const now = [...document.querySelectorAll("[data-alpha-voice-animation]")].map((el) => el.dataset.phase || "").find(Boolean) || "Off";
      if (now !== phase) { phase = now; out("phase", "", now, {}); }
    } catch {}
  };
  const observer = new MutationObserver(look);
  observer.observe(document.body, { subtree: true, childList: true, attributes: true, attributeFilter: ["data-phase"] });
  look();
  window[slot] = { restore: () => { observer.disconnect(); cap.logToNative = saved.toNative; cap.logFromNative = saved.fromNative; cap.isLoggingEnabled = saved.enabled; delete window[slot]; } };
  return { agent, logging: saved.enabled };
}`;

function recordOf(payload: string): VoiceRecord | undefined {
  const seen = record(JSON.parse(payload) as unknown);
  const kind = text(seen.kind);
  if (kind !== "call" && kind !== "event" && kind !== "result" && kind !== "phase") return undefined;
  return { phoneMs: count(seen.phoneMs), kind, ...(text(seen.plugin) === "" ? {} : { plugin: text(seen.plugin) }), name: text(seen.name), data: record(seen.data) };
}

/** The phone's clock minus this machine's: the midpoint of the quickest of `rounds` reads of the page's Date.now(). */
export async function clockOffset(page: Page, rounds = 5): Promise<number> {
  const trips: { readonly rtt: number; readonly offset: number }[] = [];
  for (let at = 0; at < rounds; at += 1) {
    const sent = Date.now();
    const phone = count(await page.evaluate("Date.now()"));
    const back = Date.now();
    trips.push({ rtt: back - sent, offset: phone - (sent + back) / 2 });
  }
  return trips.reduce((best, one) => (one.rtt < best.rtt ? one : best)).offset;
}

/** Installs the recording hook in Alpha's page; the caller restarts Talk afterwards so its listeners are named. A wait for a record ends when `signal` aborts. */
export async function startRecorder(page: Page, signal?: AbortSignal): Promise<VoiceRecorder> {
  const records: VoiceRecord[] = [];
  const unbind = await page.bind(BINDING, (payload) => {
    const one = recordOf(payload);
    if (one !== undefined) records.push(one);
  });
  await page.evaluate(`(${HOOK})(${JSON.stringify(BINDING)}, ${JSON.stringify(SLOT)})`);
  const offsetMs = await clockOffset(page);
  const phoneNow = () => Date.now() + offsetMs;
  return {
    offsetMs,
    records: () => records,
    phoneNow,
    next: async (wanted, fromMs, limitMs) => {
      const end = performance.now() + limitMs;
      let checked = 0;
      for (;;) {
        const found = records.slice(checked).find((one) => one.phoneMs >= fromMs && wanted(one));
        if (found !== undefined) return found;
        checked = records.length;
        if (performance.now() >= end || !page.open()) return undefined;
        await scheduler.wait(POLL_MS, { signal });
      }
    },
    close: async () => {
      await page.evaluate(`window[${JSON.stringify(SLOT)}]?.restore()`).catch(() => undefined);
      await unbind();
    },
  };
}
