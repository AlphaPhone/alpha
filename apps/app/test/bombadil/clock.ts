// spec/app/clock/index.md, "A ringing alarm takes priority over a ringing timer"; spec/app/clock/index.md, "One sheet opens at a time, and editing an alarm requires a positive alarm id"
import { always } from "@antithesishq/bombadil";
import { extract } from "@antithesishq/bombadil/browser";

const clockAlerts = extract(({ document }) =>
  document.querySelectorAll("[role=alertdialog][aria-label='Ringing alarm'], [role=alertdialog][aria-label='Ringing timer']").length);

const openSheets = extract(({ document }) => {
  const clock = document.querySelector("[data-alpha-view='Clock']");
  if (!clock?.checkVisibility({ visibilityProperty: true })) return 0;
  const view = document.defaultView;
  return [...document.querySelectorAll<HTMLElement>("[role=dialog]")].filter((dialog) => {
    const label = dialog.getAttribute("aria-label") ?? "";
    if (label === "All apps" || label === "Ask Alpha") return false;
    if (dialog.closest("[aria-hidden='true'],[inert]") === null || dialog.contains(document.activeElement)) return true;
    if (dialog.closest("[inert]") !== null) return false;
    return view === null || [dialog, ...dialog.querySelectorAll("*")].some((surface) => {
      if (surface.closest("[inert]") !== null || surface.getClientRects().length === 0) return false;
      const style = view.getComputedStyle(surface);
      return style.pointerEvents !== "none" && style.visibility === "visible";
    });
  }).length;
});

/** At most one ringing Clock alert dialog is shown at any time (alarms take priority over timers). */
export const clockAtMostOneRingingAlert = always(() => clockAlerts.current <= 1);

/** At most one Clock sheet or dialog can receive owner input at a time. */
export const clockAtMostOneModalSheet = always(() => openSheets.current <= 1);
