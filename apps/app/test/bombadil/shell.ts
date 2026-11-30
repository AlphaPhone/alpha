// spec/app/shell/index.md, "Phone and Messages exist only on an Alpha image, and Contacts only where that image admits it"; spec/app/startup/index.md, "Until the connection has resolved, Home shows only the Alpha mark"; spec/app/startup/index.md, "A connection that has not resolved thirty seconds after start counts as unreachable"
import { always } from "@antithesishq/bombadil";
import { actions, extract } from "@antithesishq/bombadil/browser";

let markFirstSeen: number | undefined;
const startupMark = extract(({ document, window }) => {
  const center = document.elementFromPoint(window.innerWidth / 2, window.innerHeight / 2);
  if (!center?.closest('[role="status"][aria-label="Loading Alpha"]')) {
    markFirstSeen = undefined;
    return "absent";
  }
  const now = window.performance.now();
  markFirstSeen ??= now;
  return now - markFirstSeen <= 30_000 + 2_500 ? "loading" : "stalled";
});

/** While the startup mark covers the page, its owner can wait for Alpha again. */
export const waitForStartup = actions(() => startupMark.current === "loading" ? ["Wait"] : []);

/** The startup mark clears within the connection deadline plus Home's first-frame settling window. */
export const startupMarkClears = always(() => startupMark.current !== "stalled");

const offersImageApp = extract(({ document }) => {
  const imageOnly = ["Phone", "Messages", "Contacts"];
  const addToHome = [...document.querySelectorAll('[role="dialog"]')]
    .find((dialog) => dialog.querySelector("h2")?.textContent === "Add to Home");
  return imageOnly.some((view) => document.querySelector(`[data-home-tile="view:${view}"], [data-launcher-app="view:${view}"]`) !== null)
    || [...(addToHome?.querySelectorAll("button") ?? [])].some((row) => imageOnly.includes(row.textContent?.trim() ?? ""));
});

/** A browser is no Alpha image, so its Home never offers the apps only an image admits. */
export const shellImageAppsAreNotOffered = always(() => !offersImageApp.current);
