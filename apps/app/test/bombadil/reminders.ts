// spec/app/reminders/index.md, "The default list always exists, every item belongs to a valid list, timing rules hold, and ids remain unique and below the next id"; spec/app/reminders/alerts.md, "Every tracked alert has a unique positive id, never rings early, never rings while completed, and any snoozed alert is strictly in the future"
import { always } from "@antithesishq/bombadil";
import { extract } from "@antithesishq/bombadil/browser";

const snapshot = extract(({ document }) => {
  const main = document.querySelector("main[aria-label=Reminders], [aria-label=Reminders]");
  const overview = main?.querySelector("[data-reminders-overview]") ?? null;
  const listsContainer = overview?.querySelector("section[aria-label='Lists'], section[aria-label='My lists']") ?? null;
  const listsText = [...(listsContainer?.querySelectorAll("button") ?? [])].map((btn) => (btn.getAttribute("aria-label") ?? btn.textContent ?? "").trim());
  const overviewButtons = [...(overview?.querySelectorAll("button") ?? [])].map((btn) => (btn.getAttribute("aria-label") ?? btn.textContent ?? "").trim());
  const alertBanners = document.querySelectorAll("[role=alertdialog][aria-label^='Due reminder:']").length;
  return {
    onOverview: Boolean(overview),
    hasListsSection: Boolean(listsContainer),
    hasDefaultList: listsText.some((text) => text === "Reminders" || text.startsWith("Reminders")),
    hasNewListAction: overviewButtons.some((text) => text === "New list"),
    alertBanners,
  };
});

/** On the Reminders overview, when custom lists are shown the default Reminders list is always present; before any custom list exists, only the New list control is shown. */
export const remindersDefaultListAlwaysShown = always(() =>
  !snapshot.current.onOverview || (snapshot.current.hasListsSection ? snapshot.current.hasDefaultList : snapshot.current.hasNewListAction),
);

/** At most one due-reminder alert banner occupies the screen at a time. */
export const remindersAtMostOneAlertBanner = always(() => snapshot.current.alertBanners <= 1);
