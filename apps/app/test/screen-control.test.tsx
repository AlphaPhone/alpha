// @vitest-environment happy-dom
// spec/app/assistant/context.md, "A turn describes the view in front by its labeled controls and visible text, never a sensitive or withheld view, a secret field, the assistant's own chat or a review card"; spec/app/assistant/context.md, "A screen press or fill reaches one control of the view in front through the handlers the owner's own tap and typing reach, and a consequential one only after its review"
import { NOT_DISPATCHED, chooseScreenControl, screenControlRun } from "@elizaos/agent";
import { BrowserReview, ChoiceSelect, Tabs, TabsContent } from "@repo/ui";
import { ManagedRuntime } from "effect";
import { act } from "react";
import { createRoot } from "react-dom/client";
import { afterEach, describe, expect, it } from "vitest";
import * as Conversation from "../gen/app__assistant.effect.vibe";
import { isScreenTargetProtected, seeScreen } from "../src/assistant/screen-dom.ts";
import { screenAction, screenRunNow, screenShown, screenVisit } from "../src/assistant/screen-control.vibe";
import { PhoneTabs } from "../src/phone/PhoneTabs.tsx";
import { underAct } from "./alpha.tsx";

underAct();

afterEach(() => {
  document.body.innerHTML = "";
});

function mountPage(html: string): HTMLDivElement {
  const page = document.createElement("div");
  page.setAttribute("data-alpha-shell-page", "");
  page.innerHTML = html;
  document.body.appendChild(page);
  return page;
}

describe("screen-dom and screen-control security hardening", () => {
  it('strips hidden CSS text and secret fields inside same-origin iframes while preserving visible formatted text (spec/app/assistant/context.md, "A turn describes the view in front by its labeled controls and visible text, never a sensitive or withheld view, a secret field, the assistant\'s own chat or a review card")', () => {
    const page = mountPage('<main><h1>Invoice email</h1><iframe title="Formatted email"></iframe></main>');
    const frame = page.querySelector("iframe");
    if (!frame) throw new Error("expected iframe");
    const doc = frame.contentDocument ?? document.implementation.createHTMLDocument("");
    if (frame.contentDocument === null) Object.defineProperty(frame, "contentDocument", { value: doc, configurable: true });
    doc.body.innerHTML = [
      "<p>Invoice total is $42.10 due December 15.</p>",
      '<div style="display: none">Invoice template footer</div>',
      '<span style="visibility: hidden">Draft payment terms</span>',
      '<input type="password" value="super-secret-pass" />',
      '<div data-secret="">OTP 987654</div>',
    ].join("");

    const seen = seeScreen(document);
    expect(seen).toBeDefined();
    expect(seen?.text).toContain("Invoice total is $42.10 due December 15.");
    expect(seen?.text).not.toContain("Invoice template footer");
    expect(seen?.text).not.toContain("Draft payment terms");
    expect(seen?.text).not.toContain("super-secret-pass");
    expect(seen?.text).not.toContain("987654");
  });

  it('withholds an entire view and any portaled overlay when data-screen-withheld-view is mounted, and omits data-secret and data-screen-withheld subtrees (spec/app/assistant/context.md, "A turn describes the view in front by its labeled controls and visible text, never a sensitive or withheld view, a secret field, the assistant\'s own chat or a review card")', () => {
    mountPage('<div data-screen-withheld-view=""><input aria-label="Address" value="https://private.example/secret" /><button type="button">Menu</button></div>');
    const portal = document.createElement("div");
    portal.setAttribute("role", "dialog");
    portal.setAttribute("aria-label", "Leave private browsing?");
    portal.innerHTML = '<button type="button">Choose browser</button>';
    document.body.appendChild(portal);

    expect(seeScreen(document)).toBeUndefined();
    const portalBtn = portal.querySelector("button");
    if (!portalBtn) throw new Error("expected portal button");
    expect(isScreenTargetProtected(portalBtn)).toBe(true);

    document.body.innerHTML = "";
    mountPage([
      "<main>",
      '  <button type="button">Local voice: On-Device (Paradee)</button>',
      '  <div data-screen-withheld=""><label for="otp">Verification code</label><input id="otp" autocomplete="one-time-code" data-secret="" value="123456" /><button type="button">Verify code</button></div>',
      '  <div data-secret=""><span>Recovery secret ABC-999</span><input aria-label="Redeem code" value="GIFT-SECRET" /></div>',
      "</main>",
    ].join(""));

    const seen = seeScreen(document);
    expect(seen).toBeDefined();
    expect(seen?.controls.map((one) => one.control.label)).toEqual(["Local voice: On-Device (Paradee)"]);
    expect(seen?.text).not.toContain("123456");
    expect(seen?.text).not.toContain("ABC-999");
    expect(seen?.text).not.toContain("GIFT-SECRET");
    const dialog = document.createElement("section");
    dialog.setAttribute("role", "dialog");
    dialog.setAttribute("aria-labelledby", "background-title decorative-title");
    dialog.innerHTML = [
      '<div data-screen-withheld><h2 id="decorative-title">Decorative title</h2><span id="decoration">Decorative caption</span></div>',
      '<h2>Style choices</h2><p>Choose a swatch.</p>',
      '<label for="pattern">Pattern caption</label><input id="pattern" autocomplete="section-example billing cc-name" value="sample">',
      '<span id="legend">Fixture legend</span><input aria-labelledby="legend" autocomplete="current-password">',
      '<label>Wrapped caption<input autocomplete="one-time-code"></label>',
      '<button aria-labelledby="decoration" aria-label="Next"></button><button role="tab" aria-selected="true">Next</button><button>Next (2)</button>',
      '<button aria-labelledby="swatch"></button><span id="swatch">Warm color</span>',
      '<select aria-label="Size"><option selected>Medium</option></select>',
    ].join("");
    const background = document.createElement("p");
    background.id = "background-title";
    background.textContent = "Background title";
    document.body.append(background, dialog);
    const described = seeScreen(document);
    if (!described) throw new Error("expected foreground dialog");
    expect(described.layer).toBe("Style choices");
    expect(described.tab).toBe("Next (3)");
    expect(described.text).toBe("Style choices\nChoose a swatch.\nWarm color");
    const names = described.controls.map(({ control }) => control.label);
    expect(names).toEqual(["Next", "Next (3)", "Next (2)", "Warm color", "Size"]);
    expect(described.controls.at(-1)?.control.value).toBe("Medium");
    const choices = described.controls.map(({ control, element }) => ({ ...control, element }));
    for (const [index, label] of names.slice(0, 4).entries()) {
      const choice = chooseScreenControl(choices, label, false);
      expect(choice.kind === "one" && choice.control.element).toBe(dialog.querySelectorAll("button")[index]);
    }

    document.body.innerHTML = "";
    const phone = createRoot(mountPage(""));
    act(() => {
      phone.render(
        <Tabs value="Recents">
          <PhoneTabs title="Phone" contacts voicemail unheard={false} />
          <TabsContent value="Recents"><p>No recent calls</p></TabsContent>
          <TabsContent value="Keypad" data-screen-withheld=""><button type="button">7</button></TabsContent>
          <TabsContent value="Voicemail" data-screen-withheld=""><button type="button">Voicemail from Ana Torres</button></TabsContent>
        </Tabs>,
      );
    });
    const phoneSeen = seeScreen(document);
    expect(phoneSeen?.controls.map(({ control }) => `${control.role}:${control.label}`)).toEqual(["tab:Recents", "tab:Keypad", "tab:Voicemail", "tab:Contacts"]);
    expect(phoneSeen?.text).not.toContain("Ana Torres");
    const keypadTab = phoneSeen?.controls.find(({ control }) => control.label === "Keypad")?.element;
    if (!(keypadTab instanceof HTMLElement)) throw new Error("expected the Keypad tab");
    expect(isScreenTargetProtected(keypadTab)).toBe(false);
    act(() => { phone.unmount(); });
  });

  it('classifies destructive and outward controls including BrowserReview confirm actions so unreviewed runs are blocked (spec/app/assistant/context.md, "A screen press or fill reaches one control of the view in front through the handlers the owner\'s own tap and typing reach, and a consequential one only after its review")', () => {
    mountPage([
      "<main>",
      '  <button type="button">Clear data</button>',
      '  <button type="button">Choose browser</button>',
      '  <button type="button">Open in browser</button>',
      '  <button type="button">Confirm delete</button>',
      '  <button type="button">Cancel plan</button>',
      '  <button type="button">Continue to Stripe</button>',
      '  <button type="button">Redeem</button>',
      '  <button type="button">Add city</button>',
      "</main>",
    ].join(""));

    const seen = seeScreen(document);
    if (!seen) throw new Error("expected visible screen");
    const byLabel = new Map(seen.controls.map((one) => [one.control.label, one.control]));
    expect(byLabel.get("Clear data")?.consequence).toBe("destructive");
    expect(byLabel.get("Confirm delete")?.consequence).toBe("destructive");
    expect(byLabel.get("Cancel plan")?.consequence).toBe("destructive");
    expect(byLabel.get("Choose browser")?.consequence).toBe("outward");
    expect(byLabel.get("Open in browser")?.consequence).toBe("outward");
    expect(byLabel.get("Continue to Stripe")?.consequence).toBe("outward");
    expect(byLabel.get("Redeem")?.consequence).toBe("outward");
    expect(byLabel.get("Add city")?.consequence).toBeUndefined();

    for (const label of ["Clear data", "Choose browser", "Open in browser", "Confirm delete", "Cancel plan", "Continue to Stripe", "Redeem"]) {
      const control = byLabel.get(label);
      if (!control) throw new Error(`expected control ${label}`);
      expect(screenControlRun(control, false)).toBe("ControlNeedsReview");
      expect(screenControlRun(control, true)).toBe("ControlRunsNow");
    }

    document.body.innerHTML = "";
    const host = mountPage("");
    const root = createRoot(host);
    act(() => {
      root.render(
        <BrowserReview open title="Clear browsing data?" confirmLabel="Clear data" destructive onConfirm={() => undefined} onCancel={() => undefined}>
          History, cookies, and tabs
        </BrowserReview>,
      );
    });
    const confirmBtn = [...document.querySelectorAll("button")].find((btn) => btn.textContent === "Clear data");
    expect(confirmBtn?.getAttribute("data-consequence")).toBe("destructive");
    act(() => { root.unmount(); });
  });

  it('presses the visible control under Ask Alpha and refuses a withheld view (spec/app/assistant/context.md, "A screen press or fill reaches one control of the view in front through the handlers the owner\'s own tap and typing reach, and a consequential one only after its review")', async () => {
    let clicks = 0;
    const page = mountPage('<main><button type="button">Next</button></main>');
    page.querySelector("button")?.addEventListener("click", () => { clicks += 1; });

    const runtime = ManagedRuntime.make(Conversation.machine({
      ...Conversation.initial,
      context: { ...Conversation.initial.context, showing: { tag: "App", view: "Clock" }, revision: 1, sensitive: false },
    }));

    try {
      const owner = () => Promise.resolve(true);
      const press = { type: "screen_press", label: "Next" } as const;
      const clock = screenVisit(screenShown("clock", 1, false, true), "Press Next");
      const pressed = await runtime.runPromise(screenAction(press, owner, false, clock));
      expect(pressed).toEqual({ kind: "applied" });
      expect(clicks).toBe(1);

      const timer = document.createElement("input");
      timer.setAttribute("aria-label", "Timer label");
      timer.maxLength = 4;
      timer.value = "Tea";
      page.querySelector("main")?.appendChild(timer);
      const timerVisit = screenVisit(screenShown("clock", 1, false, true), "Fill Timer label");
      const timerFill = { type: "screen_fill", label: "Timer label", value: "🚀🚀" } as const;
      expect(await runtime.runPromise(screenAction({ ...timerFill, value: "🚀🚀x" }, owner, false, timerVisit))).toEqual({ kind: "refused", code: NOT_DISPATCHED });
      expect(timer.value).toBe("Tea");
      expect(await runtime.runPromise(screenAction(timerFill, owner, false, timerVisit))).toEqual({ kind: "applied" });
      expect(timer.value).toBe("🚀🚀");
      timer.remove();

      const cities = document.createElement("select");
      cities.setAttribute("aria-label", "City");
      cities.innerHTML = '<option value="home">Home</option><option value="il">Springfield</option><option value="ma">Springfield</option><optgroup disabled><option value="ny">New York</option><option value="la">Hidden</option></optgroup><option value="la">Los Angeles</option>';
      page.querySelector("main")?.appendChild(cities);
      const cityVisit = screenVisit(screenShown("clock", 1, false, true), "Fill City");
      const cityFill = { type: "screen_fill", label: "City" } as const;
      for (const value of ["New York", "Springfield", "Los Angeles"]) {
        expect(await runtime.runPromise(screenAction({ ...cityFill, value }, owner, false, cityVisit))).toEqual({ kind: "refused", code: NOT_DISPATCHED });
      }
      expect(cities.value).toBe("home");
      expect(await runtime.runPromise(screenAction({ ...cityFill, value: "il" }, owner, false, cityVisit))).toEqual({ kind: "applied" });
      expect(cities.value).toBe("il");
      cities.remove();

      const choices = document.createElement("div");
      page.querySelector("main")?.appendChild(choices);
      const selection = createRoot(choices);
      try {
        act(() => selection.render(<ChoiceSelect
          label="Alarm sound"
          value="radar"
          choices={[
            { value: "radar", label: "Radar" },
            { value: "pulse", label: "Pulse" },
            { value: "chime", label: "Chime", disabled: true },
            { value: "light", label: "Calm" },
            { value: "soft", label: "Calm" },
          ]}
          onValueChange={() => undefined}
        />));
        const soundVisit = screenVisit(screenShown("clock", 1, false, true), "Fill Alarm sound");
        const sound = { type: "screen_fill", label: "Alarm sound" } as const;
        for (const value of ["Chime", "Calm", "pulse-id"]) {
          expect(await runtime.runPromise(screenAction({ ...sound, value }, owner, false, soundVisit))).toEqual({ kind: "refused", code: NOT_DISPATCHED });
        }
        expect(await runtime.runPromise(screenAction({ ...sound, value: "Pulse" }, owner, false, soundVisit))).toBeUndefined();
        expect(choices.querySelector('[role="combobox"]')?.textContent).toBe("Radar");
      } finally {
        act(() => selection.unmount());
        choices.remove();
      }

      page.setAttribute("inert", "");
      const whileCovered = await runtime.runPromise(screenAction(press, owner, false, clock));
      expect(whileCovered).toEqual({ kind: "refused", code: NOT_DISPATCHED });
      expect(clicks).toBe(1);
      page.removeAttribute("inert");

      const hiddenBtn = document.createElement("button");
      hiddenBtn.type = "button";
      hiddenBtn.textContent = "Inert child";
      hiddenBtn.setAttribute("inert", "");
      page.appendChild(hiddenBtn);
      expect(isScreenTargetProtected(hiddenBtn)).toBe(true);

      page.querySelector("main")?.setAttribute("data-screen-withheld-view", "");
      const afterWithheld = await runtime.runPromise(screenAction(press, owner, false, clock));
      expect(afterWithheld).toEqual({ kind: "refused", code: NOT_DISPATCHED });
      expect(clicks).toBe(1);

      const home = page.querySelector("main");
      if (home === null) throw new Error("expected foreground page");
      home.removeAttribute("data-screen-withheld-view");
      const layer = document.createElement("section");
      layer.setAttribute("role", "dialog");
      layer.setAttribute("data-state", "open");
      layer.innerHTML = '<button type="button">Next</button>';
      let layerClicks = 0;
      layer.querySelector("button")?.addEventListener("click", () => { layerClicks += 1; });
      document.body.appendChild(layer);
      try {
        const original = screenVisit(screenShown("clock", 1, false, true), "Press Next");
        const overlap = layer.cloneNode(true);
        document.body.appendChild(overlap);
        expect(screenRunNow(press, false, original)).toBe("ControlNotRun");
        document.body.removeChild(overlap);
        layer.setAttribute("data-state", "closed");
        layer.setAttribute("data-state", "open");
        expect(await runtime.runPromise(screenAction(press, owner, false, original))).toEqual({ kind: "refused", code: NOT_DISPATCHED });
        const reopened = screenVisit(screenShown("clock", 1, false, true), "Press Next");
        expect(await runtime.runPromise(screenAction(press, owner, false, reopened))).toEqual({ kind: "applied" });
        expect(layerClicks).toBe(1);
      } finally {
        layer.remove();
      }
      home.setAttribute("data-alpha-home-layer", "");
      const field = document.createElement("input");
      field.setAttribute("aria-label", "Search");
      home.appendChild(field);
      const fill = { type: "screen_fill", label: "Search", value: "draft" } as const;
      const seen = screenShown("home", 2, false, true);
      expect(seen?.description.controls.map((control) => control.label)).toEqual(["Next", "Search"]);
      const refusal = { kind: "refused", code: NOT_DISPATCHED };
      const named = screenVisit(seen, "Please tap Next.");
      expect(screenRunNow(press, false, named)).toBe("ControlRunsNow");
      expect(await runtime.runPromise(screenAction(press, owner, true, named))).toEqual(refusal);
      const conversation = runtime.runSync(Conversation.Machine);
      await runtime.runPromise(conversation.send({ type: "look", showing: { tag: "Home" }, zone: "", day: 0, selected: false, sensitive: false, section: "Top" }));
      for (const words of ["Open Next", "Press Nex", "Do not press Next", "Press Search", "Fill Search"]) {
        const visit = screenVisit(seen, words);
        expect(screenRunNow(press, true, visit)).toBe("ControlNotRun");
        expect(await runtime.runPromise(screenAction(press, owner, true, visit))).toEqual(refusal);
      }
      expect(await runtime.runPromise(screenAction(press, owner, true, clock))).toEqual(refusal);
      expect(await runtime.runPromise(screenAction(press, () => Promise.resolve(false), true, named))).toEqual(refusal);
      expect(await runtime.runPromise(screenAction(fill, owner, true, named))).toEqual(refusal);
      const dialog = document.createElement("section");
      dialog.setAttribute("role", "dialog");
      dialog.innerHTML = '<button type="button">Next</button>';
      let dialogClicks = 0;
      dialog.querySelector("button")?.addEventListener("click", () => { dialogClicks += 1; });
      document.body.appendChild(dialog);
      const overlay = screenVisit(screenShown("home", 2, false, true), "Press Next");
      expect(screenRunNow(press, true, overlay)).toBe("ControlNotRun");
      expect(await runtime.runPromise(screenAction(press, owner, true, named))).toEqual(refusal);
      expect(dialogClicks).toBe(0);
      dialog.remove();
      expect(field.value).toBe("");
      expect(clicks).toBe(1);
      expect(await runtime.runPromise(screenAction(press, owner, false, named))).toEqual({ kind: "applied" });
      home.querySelector("button")?.click();
      expect(clicks).toBe(3);
    } finally {
      await runtime.dispose();
    }
  });
});
