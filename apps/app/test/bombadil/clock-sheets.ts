// spec/app/clock/index.md, "One sheet opens at a time, and editing an alarm requires a positive alarm id"
export function countClockSheets({ document }: { document: Document }): number {
  return document.querySelectorAll("[data-alpha-clock-sheet]:not([data-state=closed])").length;
}
