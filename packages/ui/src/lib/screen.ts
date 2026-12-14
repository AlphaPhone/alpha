/**
 * How a layer stands to the agent's description of the screen: `reviewed` is described, and a consequential button in it
 * waits on a review card; `asks` is described as a question the layer asks the owner before something of theirs is done;
 * `observe-only` describes the layer but reserves its controls for the owner. `withheld` is never described.
 */
export type ScreenShown = "reviewed" | "asks" | "observe-only" | "withheld";

/** The attribute a layer carries to stand to the screen description as `screen` says. */
export function screenMark(screen: ScreenShown): { readonly "data-screen-asks"?: ""; readonly "data-screen-withheld"?: ""; readonly "data-screen-observe-only"?: "" } {
  if (screen === "observe-only") return { "data-screen-observe-only": "" };
  return screen === "asks" ? { "data-screen-asks": "" } : screen === "withheld" ? { "data-screen-withheld": "" } : {};
}
