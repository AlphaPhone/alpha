import type { Page } from "playwright";

export async function awayAndBack(page: Page, pause: number) {
  for (const state of ["hidden", "visible"] as const) {
    await page.evaluate((now) => {
      Object.defineProperty(document, "visibilityState", { configurable: true, get: () => now });
      document.dispatchEvent(new Event("visibilitychange"));
    }, state);
    await page.waitForTimeout(pause);
  }
}

export const tap = (page: Page, name: string | RegExp) => page.getByRole("button", { name, exact: true }).filter({ visible: true }).last().click();
