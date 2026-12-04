import type { Page } from "playwright";
import type { AreaFlows, Capture, PhoneWorld } from "../flow.ts";
import { respond } from "./phone.ts";

/** The row or button named `name` on the topmost layer that draws one. */
const tap = (page: Page, name: string | RegExp) => page.getByRole("button", { name, exact: true }).filter({ visible: true }).last().click();

/** Settings → Apps → Passwords, the Password manager page, once it has read the vault. */
async function manager({ open, page }: Capture) {
  await open("Settings");
  const settings = page.getByRole("region", { name: "Settings" });
  await settings.getByRole("button", { name: "Apps", exact: true }).click();
  await settings.getByRole("button", { name: "Passwords", exact: true }).click();
  await page.getByRole("heading", { name: "Password manager" }).waitFor();
  await page.getByText("Checking…").waitFor({ state: "detached" }).catch(() => undefined);
}

/** Three saved entries in the phone's vault, and no autofill service chosen. */
function saved(world: PhoneWorld) {
  const entry = (id: string, label: string, username: string, site: string) =>
    ({ id, revision: 4, label, username, updatedAt: 1000, bindings: [{ kind: "web" as const, facet: `https://${site}`, display: site }] });
  world.settings.passwords.push(
    entry("entry-1", "Example Bank", "alex@example.com", "bank.example.com"),
    entry("entry-2", "Example Mail", "alex", "mail.example.com"),
    entry("entry-3", "A shop with a rather long name for its sign-in", "alex.rivera.longname@example.com", "shop.example.com"),
  );
}

export const passwords: AreaFlows = {
  area: "passwords",
  flows: [
    {
      id: "unlock",
      title: "Unlock, search and lock my passwords",
      stories: ['spec/app/passwords/index.md, "Story: Unlock my passwords"'],
      phone: saved,
      async run(capture) {
        const { page, shot, press } = capture;
        await manager(capture);
        await shot("Password manager, locked");
        await tap(page, "Unlock");
        await page.getByText("Example Bank").waitFor();
        await shot("unlocked: saved passwords listed");
        await page.getByLabel("Search passwords").fill("mail");
        await shot("search narrows the list");
        await page.getByLabel("Search passwords").fill("nothing like this");
        await shot("search with no match");
        await page.getByLabel("Search passwords").fill("");
        await tap(page, "Lock");
        await page.getByText("Example Bank").waitFor({ state: "detached" });
        await shot("locked again, the list gone");
        await tap(page, "Unlock");
        await page.getByText("Example Bank").waitFor();
        await press("back");
        await tap(page, "Passwords");
        await page.getByRole("button", { name: "Unlock", exact: true }).waitFor();
        await shot("leaving the page locked it");
      },
    },
    {
      id: "unlock-refused",
      title: "An unlock the owner refuses",
      stories: ['spec/app/passwords/index.md, "Story: Unlock my passwords"'],
      phone(world) {
        world.settings.refusesUnlock = true;
        world.settings.passwords.push({ id: "entry-1", revision: 1, label: "Example Bank", username: "alex@example.com", updatedAt: 1000, bindings: [{ kind: "web", facet: "https://bank.example.com", display: "bank.example.com" }] });
      },
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await manager(capture);
        await tap(page, "Unlock");
        await page.getByRole("button", { name: "Unlock", exact: true }).waitFor();
        await shot("the screen lock was cancelled: still locked, nothing listed");
        await onPhone((world) => { world.settings.refusesUnlock = false; });
        await tap(page, "Unlock");
        await page.getByText("Example Bank").waitFor();
        await shot("unlocked on the second try");
      },
    },
    {
      id: "unlock-states",
      title: "Unlocking, unlocked, locking, and locked by leaving Alpha",
      stories: ['spec/app/passwords/index.md, "Story: Unlock my passwords"'],
      phone: saved,
      async run(capture) {
        const { page, shot } = capture;
        const away = async (state: "hidden" | "visible") => {
          await page.evaluate((now) => {
            Object.defineProperty(document, "visibilityState", { configurable: true, get: () => now });
            document.dispatchEvent(new Event("visibilitychange"));
          }, state);
          await page.waitForTimeout(800);
        };
        await manager(capture);
        for (const [method, name] of [["unlock", "Unlock"], ["lock", "Lock"]] as const) {
          await respond(capture, `ElizaPasswords.${method}`, (_options, fake) => new Promise((done) => { (globalThis as unknown as { alphaRelease: () => void }).alphaRelease = () => done(fake()); }));
          await tap(page, name);
          await page.getByText(`${name}ing…`).waitFor();
          await shot(`${name.toLowerCase()}ing: waiting for Android`);
          await page.evaluate(() => { (globalThis as unknown as { alphaRelease: () => void }).alphaRelease(); });
          await page.getByText("Example Bank").waitFor({ state: name === "Unlock" ? "visible" : "detached" });
          await shot(name === "Unlock" ? "Android unlocked it: the list read" : "Android locked it: the list gone");
        }
        for (const method of ["unlock", "lock"]) await respond(capture, `ElizaPasswords.${method}`, (_options, fake) => fake());
        await tap(page, "Unlock");
        await page.getByText("Example Bank").waitFor();
        await page.getByLabel("Search passwords").fill("bank");
        await shot("unlocked with a search, about to leave Alpha");
        await away("hidden");
        await away("visible");
        await page.getByRole("button", { name: "Unlock", exact: true }).waitFor();
        await shot("back from another app: locked, the list and the search gone");
        await respond(capture, "ElizaPasswords.unlock", (_options, fake, world) => fake().then((answer) => { world.settings.passwordsUnlocked = false; return answer; }));
        await tap(page, "Unlock");
        await page.waitForTimeout(2500);
        await shot("the list read finds the vault locked");
        await respond(capture, "ElizaPasswords.unlock", (_options, fake) => fake());
        await respond(capture, "ElizaPasswords.list", () => Promise.reject(Object.assign(new Error("Saved passwords are unavailable"), { code: "unavailable" })));
        if (await page.getByRole("button", { name: "Unlock", exact: true }).isVisible()) await tap(page, "Unlock");
        await page.waitForTimeout(2500);
        await shot("the list could not be read");
      },
    },
    {
      id: "change-states",
      title: "A change refused, a vault that locked meanwhile, and one answered after the page was left",
      stories: ['spec/app/passwords/index.md, "Story: Add, change and delete a password"'],
      phone: saved,
      async run(capture) {
        const { page, shot, press, onPhone } = capture;
        const held = (method: string) => respond(capture, `ElizaPasswords.${method}`, (_options, fake) => {
          const answer = fake();
          return new Promise((done) => { (globalThis as unknown as { alphaRelease: () => void }).alphaRelease = () => done(answer); });
        });
        const refused = (method: string) => respond(capture, `ElizaPasswords.${method}`, () => Promise.reject(Object.assign(new Error("conflict"), { code: "conflict" })));
        const usual = (method: string) => respond(capture, `ElizaPasswords.${method}`, (_options, fake) => fake());
        await manager(capture);
        await tap(page, "Unlock");
        await page.getByText("Example Bank").waitFor();
        await refused("openEditor");
        await tap(page, /^Example Bank/);
        await page.waitForTimeout(2000);
        await shot("the vault refused the save, the entry changed elsewhere: what the page says");
        if (await page.getByRole("button", { name: "Unlock", exact: true }).isVisible()) await tap(page, "Unlock");
        await page.getByText("Example Bank").waitFor();
        await refused("remove");
        await tap(page, "Options for Example Mail");
        await page.getByRole("menuitem", { name: "Delete password" }).click();
        await tap(page, "Delete");
        await page.waitForTimeout(2000);
        await shot("the vault refused the deletion: what the page says");
        if (await page.getByRole("button", { name: "Unlock", exact: true }).isVisible()) await tap(page, "Unlock");
        await page.getByText("Example Bank").waitFor();
        await usual("openEditor");
        await onPhone((world) => { world.settings.passwordsUnlocked = false; });
        await tap(page, /^Example Bank/);
        await page.waitForTimeout(2000);
        await shot("the vault had locked under the change: what the page says");
        await usual("remove");
        if (await page.getByRole("button", { name: "Unlock", exact: true }).isVisible()) await tap(page, "Unlock");
        await page.getByText("Example Bank").waitFor();
        await held("openEditor");
        await tap(page, /^Example Bank/);
        await page.waitForTimeout(1200);
        await shot("Android's editor open over the page, the change not answered");
        await press("back");
        await page.waitForTimeout(800);
        await page.evaluate(() => { (globalThis as unknown as { alphaRelease: () => void }).alphaRelease(); });
        await page.waitForTimeout(1200);
        await shot("the change answered after the page was left: nothing said there");
        await usual("openEditor");
        await page.getByRole("button", { name: "Passwords", exact: true }).or(page.getByRole("heading", { name: "Password manager" })).first().waitFor();
        if (!(await page.getByRole("heading", { name: "Password manager" }).isVisible())) await tap(page, "Passwords");
        await page.getByRole("button", { name: "Unlock", exact: true }).waitFor();
        await tap(page, "Unlock");
        await page.getByText("Updated account").waitFor();
        await shot("opened and unlocked again: the list follows the change");
        await held("remove");
        await tap(page, "Options for Example Mail");
        await page.getByRole("menuitem", { name: "Delete password" }).click();
        await tap(page, "Delete");
        await page.waitForTimeout(1000);
        await shot("a deletion under way: one change at a time");
        await page.evaluate(() => { (globalThis as unknown as { alphaRelease: () => void }).alphaRelease(); });
        await page.getByText("Password deleted").waitFor();
        await shot("the deletion answered, the list read again");
      },
    },
    {
      id: "change",
      title: "Add, change and delete a password",
      stories: ['spec/app/passwords/index.md, "Story: Add, change and delete a password"'],
      phone: saved,
      async run(capture) {
        const { page, shot } = capture;
        await manager(capture);
        await tap(page, "Unlock");
        await tap(page, /^Example Bank/);
        await page.getByText("Updated account").waitFor();
        await shot("edited in Android's editor, saved");
        await tap(page, "Add password");
        await page.getByText("New account").waitFor();
        await shot("a new password added");
        await tap(page, "Options for Updated account");
        await shot("an entry's options");
        await page.getByRole("menuitem", { name: "Reveal password" }).click();
        await shot("password revealed by Android");
        await tap(page, "Options for Updated account");
        await page.getByRole("menuitem", { name: "Copy password" }).click();
        await page.getByText("Password copied").waitFor();
        await shot("password copied");
        await tap(page, "Options for New account");
        await page.getByRole("menuitem", { name: "Delete password" }).click();
        await shot("delete asks first");
        await tap(page, "Cancel");
        await tap(page, "Options for New account");
        await page.getByRole("menuitem", { name: "Delete password" }).click();
        await tap(page, "Delete");
        await page.getByText("Password deleted").waitFor();
        await shot("password deleted");
      },
    },
    {
      id: "delete-locked",
      title: "The delete question open when the unlock runs out, and when Alpha goes to the background",
      stories: ['spec/app/passwords/index.md, "Story: Add, change and delete a password"'],
      phone: saved,
      async run(capture) {
        const { page, shot } = capture;
        const question = page.getByText("Delete password for “Example Mail”?");
        const unlock = page.getByRole("button", { name: "Unlock", exact: true });
        const asked = async () => {
          await tap(page, "Unlock");
          await page.getByText("Example Bank").waitFor();
          await tap(page, "Options for Example Mail");
          await page.getByRole("menuitem", { name: "Delete password" }).click();
          await question.waitFor();
        };
        await manager(capture);
        await page.clock.install();
        await asked();
        await shot("the delete question open, a minute to go");
        await page.clock.fastForward("01:05");
        await unlock.waitFor();
        await question.waitFor({ state: "detached" });
        await page.waitForTimeout(1000);
        await shot("the unlock ran out: the question gone, the page locked");
        await asked();
        await shot("unlocked again, nothing deleted, and the question open once more");
        for (const state of ["hidden", "visible"]) {
          await page.evaluate((now) => {
            Object.defineProperty(document, "visibilityState", { configurable: true, get: () => now });
            document.dispatchEvent(new Event("visibilitychange"));
          }, state);
          await page.waitForTimeout(800);
        }
        await unlock.waitFor();
        await question.waitFor({ state: "detached" });
        await shot("back from another app: the question gone, the page locked");
        await tap(page, "Unlock");
        await page.getByText("Example Mail").waitFor();
        await shot("unlocked: Example Mail not deleted");
      },
    },
    {
      id: "change-not-saved",
      title: "A change Android's editor did not save",
      stories: ['spec/app/passwords/index.md, "Story: Add, change and delete a password"'],
      phone: saved,
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await manager(capture);
        await tap(page, "Unlock");
        await page.getByText("Example Bank").waitFor();
        await onPhone((world) => { world.settings.passwordEditorAnswer = "failed"; });
        await tap(page, /^Example Bank/);
        await page.getByText("Could not confirm the password vault").waitFor();
        await shot("the editor failed: Alpha cannot confirm the change");
        await onPhone((world) => { world.settings.passwordEditorAnswer = "cancelled"; });
        await tap(page, "Add password");
        await page.getByText("Could not confirm the password vault").waitFor({ state: "detached" });
        await shot("backed out of the editor: nothing changed");
      },
    },
    {
      id: "empty",
      title: "An empty vault",
      stories: ['spec/app/passwords/index.md, "Story: Unlock my passwords"', 'spec/app/passwords/index.md, "Story: Add, change and delete a password"'],
      async run(capture) {
        const { page, shot } = capture;
        await manager(capture);
        await tap(page, "Unlock");
        await page.getByText("No saved passwords").waitFor();
        await shot("unlocked: no saved passwords");
        await tap(page, "Add password");
        await page.getByText("New account").waitFor();
        await shot("the first password added");
      },
    },
    {
      id: "autofill",
      title: "Choose Alpha for autofill",
      stories: ['spec/app/passwords/index.md, "Story: Fill passwords in"'],
      async run(capture) {
        const { page, shot, onPhone, press } = capture;
        await manager(capture);
        await page.getByRole("button", { name: "Use for autofill" }).waitFor();
        await shot("no autofill service, Use for autofill offered");
        await tap(page, /^Use for autofill/);
        await page.waitForTimeout(800);
        const opened = await page.evaluate(() => (globalThis as unknown as { alphaCapture: { world: { settings: { opened: readonly string[] } } } }).alphaCapture.world.settings.opened.at(-1));
        if (opened !== "autofill-picker") throw new Error(`Android's autofill picker was not opened: ${String(opened)}`);
        await shot("Android's autofill picker opened over the page");
        await onPhone((world) => { world.settings.autofill = { supported: true, selected: "this-app" }; });
        for (const state of ["hidden", "visible"]) {
          await page.evaluate((now) => {
            Object.defineProperty(document, "visibilityState", { configurable: true, get: () => now });
            document.dispatchEvent(new Event("visibilitychange"));
          }, state);
          await page.waitForTimeout(1500);
        }
        await shot("back from Android's picker with Alpha chosen: the status read again on the page");
        await press("back");
        await tap(page, "Passwords");
        await page.getByRole("button", { name: "Use for autofill" }).waitFor({ state: "detached" });
        await shot("Alpha is the autofill service");
        for (const [autofill, label] of [
          [{ supported: true, selected: "other" }, "another app is the autofill service: Use for autofill offered"],
          [{ supported: false, selected: "none" }, "a phone without autofill: not offered"],
        ] as const) {
          await onPhone((world, argument) => { world.settings.autofill = argument as unknown as typeof world.settings.autofill; }, autofill);
          await press("back");
          await tap(page, "Passwords");
          await page.getByRole("heading", { name: "Password manager" }).waitFor();
          await page.waitForTimeout(2000);
          await shot(label);
        }
      },
    },
    {
      id: "from-browser",
      title: "Password manager from the Browser menu",
      stories: ['spec/app/passwords/index.md, "Story: Unlock my passwords"', 'spec/app/passwords/index.md, "Story: Fill passwords in"'],
      phone: saved,
      async run(capture) {
        const { page, shot, open } = capture;
        await open("Browser");
        await page.getByRole("button", { name: /menu/i }).first().click();
        await shot("Browser menu with Passwords");
        await tap(page, "Password manager");
        await page.getByRole("heading", { name: "Password manager" }).waitFor();
        await shot("Password manager over Settings");
        await tap(page, "Unlock");
        await page.getByText("Example Bank").waitFor();
        await shot("unlocked from the Browser");
      },
    },
    {
      id: "expire",
      title: "The unlock runs out",
      stories: ['spec/app/passwords/index.md, "Story: Unlock my passwords"'],
      phone: saved,
      async run(capture) {
        const { page, shot } = capture;
        await manager(capture);
        await page.clock.install();
        await tap(page, "Unlock");
        await page.getByText("Example Bank").waitFor();
        await shot("unlocked, a minute to go");
        await page.clock.fastForward("01:05");
        await page.getByRole("button", { name: "Unlock", exact: true }).waitFor();
        await shot("locked itself after a minute");
      },
    },
  ],
  unreachable: [
    {
      story: 'spec/app/passwords/entry.md, "Story: Write a password entry"',
      why: "EntryEditor (apps/app/src/passwords/EntryEditor.tsx) is drawn only at apps/app/src/passwords/Passwords.tsx:119, inside the Passwords sheet, which shows only while passwordsLayer is listed (Passwords.tsx:210); the one opener, openPasswords at apps/app/src/passwords/passwords.vibe:421, has no caller, and the Browser menu's Passwords (apps/app/src/browser/browser.vibe:704) goes to the Settings page, whose Add password and rows hand the entry to Android's editor (apps/app/src/settings/PasswordEntries.tsx:26,59)",
    },
    {
      story: 'spec/app/passwords/index.md, "Story: Recover a damaged vault"',
      why: "Vault cannot be opened and Reset vault are drawn only in PasswordsBody (apps/app/src/passwords/Passwords.tsx:47-71), inside the Passwords sheet that only openPasswords (apps/app/src/passwords/passwords.vibe:421, no caller) opens; the Settings Password manager page the app does reach (apps/app/src/settings/PasswordEntries.tsx) has no damaged state",
    },
  ],
};
