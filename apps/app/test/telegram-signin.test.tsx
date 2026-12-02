// @vitest-environment happy-dom
// spec/app/telegram/index.md, "Story: Use my Telegram account on my phone"; spec/app/telegram/index.md, "Story: Sign in to Telegram again now that my agent holds it"
import { Effect } from "effect";
import { afterEach, describe, expect, it, vi } from "vitest";
import { Machine as Shell } from "../gen/app__shell.effect.vibe";
import { matchTelegramCountry, normalizeTelegramPhone, stripCountryPrefix } from "../src/telegram/phone.ts";
import { button, closeAll, drawn, fill, only, open, press, shownText, underAct } from "./alpha.tsx";
import { scene } from "./fakes/scene.ts";

underAct();
afterEach(closeAll);

async function openTelegramSignIn(withPassword = false) {
  const world = { ...scene(), phone: true, now: 1_700_000_200_000 };
  if (withPassword) world.telegram.password = "secret-2fa";
  const { alpha } = await open(world, only("home", "view:Telegram"));
  await drawn(() => alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "openView", view: "Telegram" }))));
  await vi.waitFor(() => expect(shownText()).toContain("Sign in to Telegram"));
  return world;
}

async function selectCountry(labelMatch: RegExp) {
  const trigger = document.querySelector<HTMLButtonElement>('[role="combobox"][aria-label="Country code"]');
  if (!trigger) throw new Error("Country code selector not found");
  await drawn(() => {
    trigger.focus();
    trigger.dispatchEvent(new KeyboardEvent("keydown", { key: "Enter", bubbles: true }));
  });
  await vi.waitFor(() => expect(document.querySelector('[role="listbox"]')).not.toBeNull());
  const option = [...document.querySelectorAll<HTMLElement>('[role="option"]')].find((item) => labelMatch.test(item.textContent ?? ""));
  if (!option) throw new Error(`No country option matching ${String(labelMatch)}`);
  await drawn(() => option.click());
}

async function pressStepBack() {
  const stepBack = document.querySelector<HTMLButtonElement>('section button[aria-label="Back"]');
  if (!stepBack) throw new Error("AuthStepFrame back button not found");
  await drawn(() => stepBack.click());
}

describe('Telegram sign-in country code and uncluttered card (spec/app/telegram/index.md, "Story: Use my Telegram account on my phone")', () => {
  it("normalizes national digits with the selected dial code and respects pasted E.164 numbers", () => {
    expect(normalizeTelegramPhone("+1", "")).toBeUndefined();
    expect(normalizeTelegramPhone("+1", "   ---  ")).toBeUndefined();
    expect(normalizeTelegramPhone("+1", "+")).toBeUndefined();
    expect(normalizeTelegramPhone("+1", "5550101234")).toBe("+15550101234");
    expect(normalizeTelegramPhone("+1", "(555) 010-1234")).toBe("+15550101234");
    expect(normalizeTelegramPhone("+44", "7911 123456")).toBe("+447911123456");
    expect(normalizeTelegramPhone("+1", "+447911123456")).toBe("+447911123456");
    expect(normalizeTelegramPhone("+1", "+44 7911 123-456")).toBe("+447911123456");
    expect(normalizeTelegramPhone("+1", "+15550101234")).toBe("+15550101234");
    expect(normalizeTelegramPhone("+1", "+354 555 1234")).toBe("+3545551234");

    expect(matchTelegramCountry("+971 50 123 4567")?.code).toBe("AE");
    expect(matchTelegramCountry("+447911123456")?.code).toBe("UK");
    expect(matchTelegramCountry("+15550101234")?.code).toBe("US");
    expect(matchTelegramCountry("5550101234")).toBeUndefined();

    expect(stripCountryPrefix("+44 7911 123456", "+44")).toBe("7911 123456");
    expect(stripCountryPrefix("555 010 1234", "+1")).toBe("555 010 1234");
  });

  it("omits the bot-token notice across all sign-in stages and combines default +1 with national digits", async () => {
    await openTelegramSignIn(true);
    expect(shownText()).not.toMatch(/no bot token|user account/i);
    expect(button("Send code")?.disabled).toBe(true);

    await fill("Phone number", "---");
    expect(button("Send code")?.disabled).toBe(true);
    await fill("Phone number", "+");
    expect(button("Send code")?.disabled).toBe(true);

    await fill("Phone number", "(555) 010-1234");
    expect(button("Send code")?.disabled).toBe(false);
    await press("Send code");
    await vi.waitFor(() => expect(shownText()).toContain("Sent to +15550101234"));
    expect(shownText()).not.toMatch(/no bot token|user account/i);

    await fill("Code", "12345");
    await press("Verify");
    await vi.waitFor(() => expect(shownText()).toContain("Two-step password"));
    expect(shownText()).not.toMatch(/no bot token|user account/i);

    await pressStepBack();
    await vi.waitFor(() => expect(shownText()).toContain("Sign in to Telegram"));
    await press("Sign in with QR");
    await vi.waitFor(() => expect(shownText()).toContain("Scan with Telegram"));
    expect(shownText()).not.toMatch(/no bot token|user account/i);
  });

  it("applies a chosen international country code and does not double-prefix pasted E.164 input", async () => {
    await openTelegramSignIn(false);

    await selectCountry(/United Kingdom/);
    await fill("Phone number", "7911 123456");
    await press("Send code");
    await vi.waitFor(() => expect(shownText()).toContain("Sent to +447911123456"));

    await pressStepBack();
    await vi.waitFor(() => expect(shownText()).toContain("Sign in to Telegram"));

    await fill("Phone number", "+49 30 123456");
    const trigger = document.querySelector<HTMLButtonElement>('[role="combobox"][aria-label="Country code"]');
    expect(trigger?.textContent).toContain("DE +49");
    await press("Send code");
    await vi.waitFor(() => expect(shownText()).toContain("Sent to +4930123456"));
  });
});
