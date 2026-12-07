/**
 * How a layer stands to the agent's description of the screen: `reviewed` is described, and a consequential button in it
 * waits on a review card; `asks` is described as a question the layer asks the owner before something of theirs is done;
 * `withheld` is never described.
 */
export type ScreenShown = "reviewed" | "asks" | "withheld";

/** The attribute a layer carries to stand to the screen description as `screen` says. */
export function screenMark(screen: ScreenShown): { readonly "data-screen-asks"?: ""; readonly "data-screen-withheld"?: "" } {
  return screen === "asks" ? { "data-screen-asks": "" } : screen === "withheld" ? { "data-screen-withheld": "" } : {};
}
