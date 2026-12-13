import { Effect } from "effect";
import { Machine as Tabs } from "../../../gen/app__browser.effect.vibe";
import { Machine as Camera, flashOf, free, ready } from "../../../gen/app__camera.effect.vibe";
import { Machine as Preferences } from "../../../gen/app__settings__preferences.effect.vibe";
import { idOf } from "../../../src/browser/browser.vibe";
import browser from "../../../src/browser/index.tsx";
import camera from "../../../src/camera/index.tsx";
import { NoteContent } from "../../../src/notes/content.vibe";
import notes from "../../../src/notes/index.tsx";
import type { Alpha } from "../../../src/runtime/area.tsx";
import type { Scene } from "../../fakes/scene.ts";

export async function unmetAfter(alpha: Alpha, world: Scene, view: string, clauses: readonly string[], heading: () => string | undefined): Promise<string[]> {
  if (view === "Browser" && clauses.includes("a new phone's preferences: Alpha acts without asking first, and Browser page for Alpha is on")) {
    const prefs = await alpha.runtime.runPromise(Effect.flatMap(Preferences, (machine) => machine.get()));
    const { open, selected } = await browser.runtime(alpha).runPromise(Effect.flatMap(Tabs, (tabs) => tabs.get()));
    const { tabs, pages, failing, siteSearch } = world.browser;
    const loaded = (tab: number) => {
      const native = tabs.get(idOf(tab));
      return native?.committed && native.error === "" && !native.loading ? native.history[native.at] : undefined;
    };
    const wikipedia = "https://en.wikipedia.org/wiki/Felines";
    const google = (url: string | undefined) => /^https:\/\/(?:www\.)?google\.com\/$/u.test(url ?? "");
    return clauses.filter((clause) => {
      switch (clause) {
        case "network on": return failing.size !== 0 || !pages?.has(wikipedia) || !pages.has("https://google.com/") ||
          siteSearch?.("https://wikipedia.com/", "felines") !== wikipedia;
        case "fewer than eight tabs open": return open.length === 0 || open.length >= 8;
        case "the Wikipedia page of the previous case has finished loading":
        case "the Wikipedia tab is in front": return loaded(selected) !== wikipedia;
        case "Google's home page has finished loading in the tab in front": return !google(loaded(selected));
        case "the Wikipedia page of browser.site-search and Google are both open, with Google in front":
          return !google(loaded(selected)) || !open.some((tab) => loaded(tab) === wikipedia);
        case "a new phone's preferences: Alpha acts without asking first, and Browser page for Alpha is on":
          return prefs.document.read.status !== "Loaded" || prefs.saving.read.status === "Loading" || prefs.askFirst || !prefs.shares.includes("BrowserPage");
        default: return false;
      }
    });
  }
  if (view === "Camera") {
    const state = await camera.runtime(alpha).runPromise(Effect.flatMap(Camera, (machine) => machine.get()));
    const live = ready(state) && free(state) && state.lens.toLowerCase() === world.camera.preview?.direction;
    return clauses.filter((clause) => {
      switch (clause) {
        case "back lens with a flash, Photo mode, flash off":
        case "back lens with a flash, Photo mode, flash on": {
          const on = clause.endsWith(" on");
          return !live || state.lens !== "Back" || state.mode !== "Photo" || flashOf(state) !== (on ? "FlashOn" : "FlashOff") ||
            (world.camera.flashes.at(-1) ?? "off") !== (on ? "on" : "off");
        }
        case "front lens showing":
        case "front lens already showing, from the case before": return !live || state.lens !== "Front";
        case "back lens showing": return !live || state.lens !== "Back";
        case "Photo mode, nothing being taken": return !live || state.mode !== "Photo";
        case "Video mode, nothing being recorded": return !live || state.mode !== "Video";
        default: return false;
      }
    });
  }
  if (view === "Notes") {
    const { collection } = (await notes.runtime(alpha).runPromise(NoteContent)).snapshot();
    const matches = collection.rows.filter((row) => collection.noteByNumber.get(row.id)?.title.toLowerCase() === "test note");
    return clauses.filter((clause) => {
      if (clause === 'Notes holds the note "test note"') return matches.length !== 1;
      if (clause !== 'the note "test note" is in the folder "main notes folder"') return false;
      const folders = collection.folders.filter((folder) => folder.name.toLowerCase() === "main notes folder");
      return matches.length !== 1 || folders.length !== 1 || matches[0]?.folder !== folders[0]?.id;
    });
  }
  if (view === "Files") {
    const title = heading();
    return clauses.filter((clause) => (clause === "Files is showing All files" && title !== "All files")
      || (clause === "Files is showing the Download folder" && title !== "Download"));
  }
  return [];
}
