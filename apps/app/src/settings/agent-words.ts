// spec/app/settings/facts.md, "A volume step is taken on the stream's own levels, stays within them, and an unmute brings back the level it had"; spec/app/settings/preferences.md, "The owner changes a preference, the agent only the appearance and the text size, and the phone none"
import type { DeviceOperation } from "@elizaos/agent";

type SystemOperation = Extract<DeviceOperation, { type: "system_volume" | "system_appearance" | "system_text_size" }>;
type Volume = Extract<SystemOperation, { type: "system_volume" }>;

const streamWords = { media: "Media volume", ring: "Ring volume", alarm: "Alarm volume" } as const satisfies Record<Volume["stream"], string>;
const stepWords = { max: "to maximum", up: "up", down: "down", mute: "muted", unmute: "unmuted" } as const satisfies Record<NonNullable<Volume["change"]>, string>;
const themeWords = { light: "Light", dark: "Dark", system: "Same as the phone" } as const satisfies Record<Extract<SystemOperation, { type: "system_appearance" }>["theme"], string>;

/** What a change of the phone's volume, appearance or text size asks for, as its review names it. @throws {never} */
export function systemWords(operation: SystemOperation): { title: string; detail: string } {
  switch (operation.type) {
    case "system_volume":
      return { title: "Change the volume", detail: `${streamWords[operation.stream]} ${operation.percent !== undefined ? `to ${operation.percent}%` : operation.change === undefined ? "" : stepWords[operation.change]}`.trim() };
    case "system_appearance":
      return { title: "Change the appearance", detail: themeWords[operation.theme] };
    case "system_text_size":
      return { title: "Change the text size", detail: operation.percent !== undefined ? `${operation.percent}%` : operation.change === "smaller" ? "Smaller" : "Larger" };
  }
}
