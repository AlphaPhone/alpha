import type { Page } from "playwright";
import type { PhoneWorld } from "./flow.ts";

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

export function standalone(page: Page, view: string) {
  const search = new URL(page.url()).searchParams;
  if (search.get("surface") !== "app") return false;
  if (search.get("view") !== view) throw new Error("This journey leaves the standalone app");
  return true;
}

export async function launch(page: Page, view: string) {
  if (standalone(page, view)) return page.locator(`[data-alpha-surface="app"][data-alpha-view="${view}"]`).waitFor();
  const tile = view === "Contacts" ? "Phone" : view;
  await page.locator(`[data-alpha-home-layer]:not([inert]) [data-home-tile="view:${tile}"]`).first().click();
  if (view === "Contacts") await page.getByRole("tab", { name: "Contacts", exact: true }).click();
}

export const button = (page: Page, name: string | RegExp) => page.getByRole("button", { name, exact: typeof name === "string" }).first();

export const keepSecrets = (world: PhoneWorld) => {
  const kept = sessionStorage.getItem("alpha-capture-secrets");
  for (const [key, value] of kept === null ? [] : (JSON.parse(kept) as [string, string][])) world.secrets.set(key, value);
  const set = world.secrets.set.bind(world.secrets);
  const forget = world.secrets.delete.bind(world.secrets);
  const save = () => sessionStorage.setItem("alpha-capture-secrets", JSON.stringify([...world.secrets]));
  world.secrets.set = (key, value) => {
    if ((world as unknown as { full?: boolean }).full === true && key.startsWith("sms-draft")) throw new Error("storage full");
    set(key, value);
    save();
    return world.secrets;
  };
  world.secrets.delete = (key) => { const gone = forget(key); save(); return gone; };
};

export const accountPerUser = (world: PhoneWorld) => {
  world.voice.startupSignIn = {
    status: ({ environment }) => {
      const user = sessionStorage.getItem("alpha-capture-user") ?? "user-1";
      return Promise.resolve({
        environment, methodsKnown: true, email: true, sms: false, google: false, googleMode: "browser",
        account: world.signedIn ? { signedIn: true, userId: user, organizationId: world.voice.organizationId, credentialId: `${world.voice.credentialId}${user === "user-1" ? "" : "-2"}`, keyExpiresAt: 4_102_444_800_000 } : { signedIn: false },
      });
    },
  };
};

export const selectPicture = (world: PhoneWorld) => {
  world.photos.selectedPicture = (picture) => {
    const found = world.photos.rows.find((one) => one.id === picture.id);
    return Promise.resolve({ name: found?.name ?? "Photo.png", mimeType: "image/png", size: 68, dataBase64: "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jP1sAAAAASUVORK5CYII=" });
  };
};

export async function drawPage(page: Page, lines: readonly string[], name: string): Promise<{ name: string; mimeType: string; buffer: Buffer }> {
  const browser = page.context().browser();
  if (browser === null) throw new Error("the capture has no browser to draw a page in");
  const drawing = await browser.newPage({ viewport: { width: 600, height: 780 } });
  await drawing.setContent(`<body style="margin:0;background:#ddd;display:grid;place-items:center;height:100vh"><div style="background:#fff;width:520px;height:700px;padding:48px;box-sizing:border-box;font:24px Georgia,serif;line-height:1.6;color:#111">${lines.map((line) => `<p style="margin:0 0 18px">${line}</p>`).join("")}</div></body>`);
  const buffer = await drawing.screenshot();
  await drawing.close();
  return { name, mimeType: "image/png", buffer };
}
