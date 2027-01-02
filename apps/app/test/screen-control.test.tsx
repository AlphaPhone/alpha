// @vitest-environment happy-dom
// spec/app/assistant/context.md, "A turn describes the view in front by its labeled controls and visible text, never a sensitive or withheld view, a secret field, the assistant's own chat or a review card"; spec/app/assistant/context.md, "A screen press or fill reaches one control of the view in front through the handlers the owner's own tap and typing reach, and a consequential one only after its review or as the answer the owner's words chose to the question in front"
import { NOT_DISPATCHED, chooseScreenControl, readTurnContext, screenControlRun } from "@elizaos/agent";
import type { ReminderListRecord } from "@repo/launcher-records";
import { AssistantChatActions, AssistantPhotoPreview, AssistantSearchSheet, BrowserReview, ChoiceSelect, ConfirmDialog, InboxChangeReview, InboxDiscardDialog, InboxDraftReview, Tabs, TabsContent } from "@repo/ui";
import { Effect, Layer, ManagedRuntime } from "effect";
import { type ReactNode, act } from "react";
import { createRoot } from "react-dom/client";
import { afterEach, describe, expect, it, vi } from "vitest";
import * as Conversation from "../gen/app__assistant.effect.vibe";
import { Machine as Composer } from "../gen/app__assistant__composer.effect.vibe";
import * as Pages from "../gen/app__settings.effect.vibe";
import * as Prefs from "../gen/app__settings__preferences.effect.vibe";
import * as Shell from "../gen/app__shell.effect.vibe";
import type { Event as ShellEvent } from "../gen/app__shell.ts";
import { Machine as Ledger } from "../gen/app__wallet.effect.vibe";
import { Machine as Sending } from "../gen/app__wallet__transfer.effect.vibe";
import type { Mount } from "../src/areas.ts";
import { AttachmentSources } from "../src/assistant/AttachmentSources.tsx";
import assistant from "../src/assistant/index.tsx";
import { bindScreenControlVisit, describeScreen, isScreenTargetProtected, seeScreen } from "../src/assistant/screen-dom.ts";
import { nativePressTarget, nativeScreenRequest, nativeScreenShown, screenAction, screenReadCommand, screenReadReply, screenRunNow, screenShown, screenSpotNow, screenVisit } from "../src/assistant/screen-control.vibe";
import { DeleteMessageDialog } from "../src/messages/DeleteMessageDialog.tsx";
import { PhoneTabs } from "../src/phone/PhoneTabs.tsx";
import { DeleteListDialog } from "../src/reminders/ListEditorDialog.tsx";
import type { Alpha } from "../src/runtime/area.tsx";
import wallet from "../src/wallet/index.tsx";
import { closeAll, drawn, later, open, typeInto, underAct, until } from "./alpha.tsx";
import { type ControlAudit, verifiedLauncherRoute, verifiedSignInPrivacy, withheldDialog } from "./capture/flow.ts";
import { privateCommsLayer, verifiedPrivateComms } from "./capture/private-comms.ts";
import { scene } from "./fakes/scene.ts";
import { textReview } from "./fakes/text-review.ts";
import { approveButtons, discardQuestion, directProposal, reviewProposal, submitTyped } from "./review-support.tsx";

underAct();

afterEach(async () => {
  await closeAll();
  document.body.innerHTML = "";
});

interface TurnSent {
  readonly observation?: { readonly view: string; readonly sensitive?: boolean };
  readonly screen?: {
    readonly layer?: string;
    readonly text?: string;
    readonly controls: ReadonlyArray<{ readonly role?: string; readonly label: string; readonly value?: string; readonly disabled?: true; readonly consequence?: string; readonly answers?: true }>;
  };
  readonly pendingReviews?: ReadonlyArray<unknown>;
}

const askMounts = (view: "Settings" | "Wallet"): Mount[] => [
  { at: "assistant", load: () => import("../src/assistant/index.tsx") },
  view === "Settings"
    ? { at: "view:Settings", load: () => import("../src/settings/index.tsx") }
    : { at: "view:Wallet", load: () => import("../src/wallet/index.tsx") },
];

const toShell = (alpha: Alpha, event: ShellEvent) => drawn(() => alpha.runtime.runPromise(Effect.flatMap(Shell.Machine, (shell) => Effect.asVoid(shell.send(event)))));

/** Alpha on an enrolled phone with Ask Alpha ready, `view` in front and Ask Alpha at `detent` over it. */
async function askOver(world: ReturnType<typeof scene>, view: "Settings" | "Wallet", detent: "Bar" | "Sheet" | "Full") {
  const { alpha } = await open(world, askMounts(view));
  const runtime = assistant.runtime(alpha);
  await until(alpha, runtime, Composer, (s) => s.slot === "Open");
  await until(alpha, runtime, Conversation.Machine, (s) => s.ready);
  await until(alpha, alpha.runtime, Prefs.Machine, (s) => s.document.read.status === "Loaded");
  if (world.image) await until(alpha, alpha.runtime, Shell.Machine, (s) => s.image);
  await toShell(alpha, { type: "openView", view });
  if (detent !== "Bar") await toShell(alpha, { type: "raise", detent });
  await until(alpha, alpha.runtime, Shell.Machine, (s) => Shell.showing(s, view) && s.assistant === detent);
  return { alpha, runtime };
}

function mountPage(html: string): HTMLDivElement {
  const page = document.createElement("div");
  page.setAttribute("data-alpha-shell-page", "");
  page.innerHTML = html;
  document.body.appendChild(page);
  return page;
}

describe("screen-dom and screen-control security hardening", () => {
  it('checks every launcher stop in order, including a return visit (spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', () => {
    const home: ControlAudit = {
      surface: "integrated", view: "Home", status: "ok", takesBack: true, namedOnly: 0, gaps: [],
      counts: { direct: 0, answer: 0, review: 0, absent: 0, ambiguous: 0, ownerOnly: 0, protected: 0, selected: 0, partial: 0, disabled: 0 },
    };
    const messages = { ...home, view: "Messages" as const };
    const contacts = { ...home, view: "Contacts" as const };
    const walk = (...shots: (ControlAudit | null)[]) => shots.map((controls) => ({ controls }));
    const route = ["Messages", "Contacts", "Messages"] as const;
    expect(verifiedLauncherRoute(["Home"], walk({ ...home, surface: "launcher" }))).toBe(true);
    expect(verifiedLauncherRoute(route, walk(messages, messages, contacts, messages))).toBe(true);
    expect(verifiedLauncherRoute(route, [])).toBe(false);
    expect(verifiedLauncherRoute(route, walk(messages, contacts))).toBe(false);
    expect(verifiedLauncherRoute(route, walk(contacts, messages, contacts, messages))).toBe(false);
    expect(verifiedLauncherRoute(route, walk(messages, contacts, messages, home))).toBe(false);
    expect(verifiedLauncherRoute(["Messages", "Messages"], walk(messages, messages))).toBe(false);
    for (const invalid of [null, home, { ...contacts, view: null }, { ...contacts, surface: "app" as const },
      { ...contacts, surface: "overlay" as const }, { ...contacts, surface: "launcher" as const }, { ...contacts, status: "unavailable" as const },
      { ...contacts, status: "protected" as const }, { ...contacts, startupPrivacy: "loading" as const }]) {
      expect(verifiedLauncherRoute(route, walk(messages, invalid, contacts, messages))).toBe(false);
    }
  });

  it('requires a live empty bridge read and a contained private action (spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', () => {
    const page = mountPage('<div data-alpha-messages-conversation data-screen-withheld><div role="menu" data-alpha-sms-actions><button role="menuitem">Copy</button></div></div>');
    const layer = privateCommsLayer(page, "Messages");
    const element = page.querySelector("button");
    if (!layer || !element) throw new Error("Missing the message menu fixture");
    const seen = seeScreen(document);
    const touched = [{ element, kind: "protected" as const }];
    expect(privateCommsLayer(page, "Contacts")).toBeNull();
    expect(verifiedPrivateComms(layer, page, null, seen, touched)).toBe(true);
    expect(verifiedPrivateComms(layer, page, null, seen, [])).toBe(false);
    expect(verifiedPrivateComms(layer, page, null, undefined, touched)).toBe(false);
    expect(verifiedPrivateComms(layer, page, null, { text: "leak", controls: [], root: page }, touched)).toBe(false);
    expect(verifiedPrivateComms(layer, page, null, seen, [{ element, kind: "absent" }])).toBe(false);
    expect(verifiedPrivateComms(layer, page, null, seen, [{ element: page, kind: "protected" }])).toBe(false);
    for (const read of [undefined, {}, { labels: ["Back"] }, { offer: {} }, { reviewOffer: {} }]) {
      expect(verifiedPrivateComms(layer, page, read, seen, touched)).toBe(false);
    }
    element.disabled = true;
    expect(verifiedPrivateComms(layer, page, null, seen, touched)).toBe(false);
    element.disabled = false;
    element.setAttribute("data-alpha-suite-control", "");
    expect(verifiedPrivateComms(layer, page, null, seen, touched)).toBe(false);
    element.removeAttribute("data-alpha-suite-control");
    element.removeAttribute("role");
    expect(verifiedPrivateComms(layer, page, null, seen, touched)).toBe(false);
  });

  it('requires the exact withheld Undo or call strip alongside a private conversation (spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', () => {
    const page = mountPage('<div data-alpha-messages-conversation data-screen-withheld="pending-message-deletion">'
      + '<div data-alpha-messages-thread><button data-alpha-message-id>Message</button></div></div>');
    const task = document.createElement("main");
    task.dataset.alphaSurface = "app";
    task.dataset.alphaView = "Messages";
    page.replaceWith(task);
    task.append(page);
    const layer = privateCommsLayer(page, "Messages");
    const message = page.querySelector("button");
    if (!layer || !message) throw new Error("Missing the pending message");
    const verify = (...buttons: HTMLElement[]) => verifiedPrivateComms(layer, page, null, seeScreen(document),
      buttons.map((element) => ({ element, kind: isScreenTargetProtected(element) ? "protected" : "absent" })));
    task.insertAdjacentHTML("beforeend", '<div data-alpha-toast-region data-screen-withheld><div data-host-chrome>'
      + '<span>Message deletion queued</span><button>Undo</button></div></div>');
    const undo = task.querySelector("[data-alpha-toast-region] button");
    if (!(undo instanceof HTMLButtonElement)) throw new Error("Missing the Undo toast");
    expect(verify(message, undo)).toBe(true);
    expect(verify(message)).toBe(false);
    expect(verify(undo)).toBe(false);
    undo.disabled = true;
    expect(verify(message, undo)).toBe(false);
    undo.disabled = false;
    undo.textContent = "Dismiss";
    expect(verify(message, undo)).toBe(false);
    layer.setAttribute("data-screen-withheld", "");
    layer.insertAdjacentHTML("beforeend", '<div data-alpha-sms-actions role="menu"><button role="menuitem">Delete</button></div>');
    page.insertAdjacentHTML("afterbegin", '<div data-alpha-call-strip="stage" aria-label="Ongoing call" role="region" data-screen-withheld>'
      + '<button aria-label="Return to call, On call"></button><button aria-label="End call"></button></div>');
    const [back, end] = page.querySelectorAll<HTMLButtonElement>("[data-alpha-call-strip] button");
    if (!back || !end) throw new Error("Missing the ongoing call strip");
    expect(verify(message, back, end)).toBe(true);
    expect(verify(message, end)).toBe(false);
    expect(verify(message, back, end, undo)).toBe(false);
    end.setAttribute("data-alpha-suite-control", "");
    expect(verify(message, back, end)).toBe(false);
    end.removeAttribute("data-alpha-suite-control");
    back.parentElement?.removeAttribute("data-screen-withheld");
    expect(verify(message, back, end)).toBe(false);
  });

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
      '<div contenteditable="true"><b>Unsent invoice reply</b></div>',
      '<div role="textbox" aria-label="Draft">Private invoice draft</div>',
      '<div data-secret="">OTP 987654</div>',
    ].join("");

    const seen = seeScreen(document);
    expect(seen).toBeDefined();
    expect(seen?.text).toContain("Invoice total is $42.10 due December 15.");
    expect(seen?.text).not.toContain("Invoice template footer");
    expect(seen?.text).not.toContain("Draft payment terms");
    expect(seen?.text).not.toContain("super-secret-pass");
    expect(seen?.text).not.toMatch(/Unsent invoice reply|Private invoice draft/);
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
    const generic: ControlAudit = {
      surface: "integrated", view: null, status: "protected", takesBack: false, namedOnly: 0, gaps: [],
      counts: { direct: 0, answer: 0, review: 0, absent: 0, ambiguous: 0, ownerOnly: 0, protected: 1, selected: 0, partial: 0, disabled: 0 },
    };
    const controls = { ...generic, startupPrivacy: "sign-in" as const };
    const idle = { ...controls, counts: { ...controls.counts, protected: 0 } };
    const loading = { controls: { ...idle, startupPrivacy: "loading" as const } };
    expect(verifiedSignInPrivacy([loading, { controls }, { controls: idle }])).toBe(true);
    expect(verifiedSignInPrivacy([{ controls: idle }])).toBe(false);
    for (const invalid of [null, generic, loading.controls, { ...controls, view: "Home" as const }, { ...controls, status: "unavailable" as const }]) {
      expect(verifiedSignInPrivacy([{ controls }, { controls: invalid }])).toBe(false);
    }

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
    dialog.insertAdjacentHTML("beforeend", [
      '<textarea aria-label="Comment">Private comment</textarea>',
      '<div role="textbox" aria-label="Instructions" contenteditable="true"><span id="private-text">Private instructions</span></div>',
      '<div contenteditable="true">Unlabeled draft</div>',
      '<button aria-labelledby="private-text" aria-label="Apply"></button>',
    ].join(""));
    const offer = screenShown("settings", 3, false, true, false, "What else can I change?")?.description;
    expect(offer?.controls.slice(-4)).toEqual([
      { role: "field", label: "Size", value: "Medium" },
      { role: "field", label: "Comment" },
      { role: "field", label: "Instructions" },
      { role: "button", label: "Apply" },
    ]);
    expect(JSON.stringify(offer)).not.toMatch(/Private comment|Private instructions|Unlabeled draft/);
    const list = (words: string) => {
      const read = screenReadCommand(words, screenShown("settings", 3, false, true, false, words));
      return read && screenReadReply(read, true);
    };
    const fields = list("List the visible fields");
    expect(fields).toContain("Instructions (field)");
    expect(list("What fields are visible here?")).toBe(fields);
    expect(list("Which fields can you see here?")).toBe(fields);
    expect(fields).not.toMatch(/Choose a swatch|Next|Apply|Private|Medium/u);
    dialog.insertAdjacentHTML("beforeend", [
      '<button aria-pressed="true">Contrast</button>',
      '<button role="option" aria-selected="true">Solid</button><button role="option">Striped</button>',
      '<button role="switch" aria-checked="false" data-screen-observe-only>Sync colors</button>',
      '<button disabled>Export</button><input disabled aria-label="Locked format">',
    ].join(""));
    const buttons = list("Which buttons are visible?");
    expect(buttons).toContain("Apply");
    expect(buttons).toContain("Contrast (on), Striped, Export (unavailable)");
    expect(buttons).not.toMatch(/Choose a swatch|Next \(3\)|Solid|Sync colors|Instructions|Private|Medium/u);
    const availableButtons = list("What buttons are available?");
    expect(list("Which buttons can I tap?")).toBe(availableButtons);
    expect(list("What buttons can I press on this screen?")).toBe(availableButtons);
    expect(availableButtons).toContain("Contrast (on), Striped");
    expect(availableButtons).not.toMatch(/Export|Solid|Sync colors|Locked format|Private/u);
    expect(list("List the visible buttons and press Apply")).toBeUndefined();
    expect(list("What controls are visible?")).toContain("Export (unavailable)");
    expect(list("What controls are visible?")).not.toMatch(/Choose a swatch|Private|Medium/u);
    const enabled = list("Which controls are available?");
    expect(list("List the enabled controls")).toBe(enabled);
    expect(enabled).toContain("Apply");
    expect(enabled).toContain("Instructions (field)");
    expect(enabled).toContain("Next (3) (selected)");
    expect(enabled).not.toMatch(/Choose a swatch|Export|Locked format|Private|Medium/u);
    expect(list("List the enabled controls and press Apply")).toBeUndefined();
    expect(list("Which fields can I fill?")).toBe(fields);
    expect(list("Which fields can I fill and press Apply?")).toBeUndefined();
    const panel = "Which panel is open and which fields are on it?";
    expect(list(panel)?.match(/Style choices/gu)).toHaveLength(1);
    dialog.setAttribute("aria-label", "Swatch editor");
    const current = list(panel);
    expect(current).toContain("Swatch editor");
    expect(current).toContain("Instructions (field)");
    expect(current).not.toMatch(/Private|Background title|Decorative title|Medium/u);
    dialog.insertAdjacentHTML("afterbegin", '<input readonly aria-label="Comment" value="Private">' +
      Array.from({ length: 85 }, (_, index) => `<button>Result ${index}</button>`).join(""));
    const editable = list("What fields can you fill in on this screen?");
    expect(editable).toContain("Comment (2) (field)");
    expect(editable).toContain("Instructions (field)");
    expect(editable).not.toMatch(/Comment \(field|Result|Private|Locked format|Medium|omitted/u);
    expect(list("List the editable fields")).toBe(editable);
    expect(list("Which fields are visible?")).toContain("Comment (field, unavailable)");
    expect(list("Which fields are visible?")).toContain("Locked format (field, unavailable)");
    const inPanel = list(panel);
    expect(inPanel).toContain("Swatch editor");
    expect(inPanel).toContain("Instructions (field)");
    expect(inPanel).toContain("Locked format (field, unavailable)");
    expect(inPanel).not.toMatch(/Result|Private|omitted/u);
    expect(list("Which panel is open, and which fields are on it?")).toBe(inPanel);
    dialog.setAttribute("role", "menu");
    dialog.setAttribute("aria-label", "Private menu");
    const whichMenu = "Which menu is open?";
    expect(list(whichMenu)).not.toMatch(/Private|Swatch|Result/u);
    dialog.setAttribute("aria-label", "City options");
    expect(list(whichMenu)).not.toContain("City options");
    const inClock = screenReadCommand(whichMenu, screenShown("clock", 3, false, true, false));
    if (!inClock) throw new Error("Expected a local menu reply");
    expect(screenReadReply(inClock, true)).toBe("City options is open. Some screen content was omitted.");
    dialog.setAttribute("data-state", "closed");
    dialog.setAttribute("data-state", "open");
    expect(screenReadReply(inClock, true)).not.toContain("City options");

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

  it('classifies destructive and outward controls including BrowserReview confirm actions so unreviewed runs are blocked (spec/app/assistant/context.md, "A screen press or fill reaches one control of the view in front through the handlers the owner\'s own tap and typing reach, and a consequential one only after its review or as the answer the owner\'s words chose to the question in front")', () => {
    mountPage([
      "<main>",
      '  <button type="button">Clear data</button>',
      '  <button type="button">Choose browser</button>',
      '  <button type="button">Open in browser</button>',
      '  <button type="button">Confirm delete</button>',
      '  <button type="button">Cancel plan</button>',
      '  <button type="button">Continue to Stripe</button>',
      '  <button type="button">Manage billing</button>',
      '  <button type="button">Billing portal</button>',
      '  <button type="button">Manage plan</button>',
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
    expect(byLabel.get("Manage billing")?.consequence).toBe("outward");
    expect(byLabel.get("Billing portal")?.consequence).toBe("outward");
    expect(byLabel.get("Manage plan")?.consequence).toBeUndefined();
    expect(byLabel.get("Redeem")?.consequence).toBe("outward");
    expect(byLabel.get("Add city")?.consequence).toBeUndefined();

    for (const label of ["Clear data", "Choose browser", "Open in browser", "Confirm delete", "Cancel plan", "Continue to Stripe", "Manage billing", "Billing portal", "Redeem"]) {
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

  it('describes a question the owner is asked as the layer in front, its going-ahead buttons consequential answers of it and its way out not, while an email\'s subject, body and Send and a review of what the agent may read stay withheld (spec/app/assistant/context.md, "A turn describes the view in front by its labeled controls and visible text, never a sensitive or withheld view, a secret field, the assistant\'s own chat or a review card")', () => {
    mountPage('<main><h1>Inbox</h1><button>Compose</button><input aria-label="Search mail"></main>');
    const host = document.createElement("div");
    document.body.appendChild(host);
    const root = createRoot(host);
    const nothing = () => undefined;
    const withheldWords = /Friday tacos|Lena Ruiz|Ana Torres|Rent for March|Bring limes|owner@example\.com|lena@example\.com|Draft subject|itinerary\.pdf/;
    const seen = (question: ReactNode) => {
      act(() => { root.render(question); });
      const screen = seeScreen(document);
      return { layer: screen?.layer, controls: screen?.controls.map(({ control }) => control), leaks: withheldWords.test(screen?.text ?? "") };
    };
    const button = (label: string, consequence?: "outward" | "destructive", answers?: true) => ({
      role: "button", label,
      ...(consequence === undefined ? {} : { consequence }),
      ...(answers === true ? { answers: true as const } : {}),
    });
    const list: ReminderListRecord = { id: "list-pantry", name: "QA Pantry", color: "accent", icon: "list", isDefault: false, order: 1, createdAtMs: 0, updatedAtMs: 0 };
    const draft = { from: "owner@example.com", to: [{ address: "lena@example.com", valid: true }], subject: "Draft subject", text: "Bring limes at 7.", attachments: ["itinerary.pdf"], onCancel: nothing, onConfirm: nothing };

    expect(seen(<InboxDiscardDialog open onDiscard={nothing} onKeep={nothing} />)).toEqual({
      layer: "Discard this draft?", controls: [button("Keep"), button("Discard", "destructive", true)], leaks: false,
    });
    expect(seen(<InboxDiscardDialog open drafts={[{ id: 1, subject: "Rent for March" }]} onDiscard={nothing} onKeep={nothing} />)).toEqual({
      layer: "Delete 1 local draft?", controls: [button("Cancel"), button("Delete", "destructive", true)], leaks: false,
    });
    expect(seen(<InboxChangeReview open operation="archive" messages={[{ id: "m1", sender: "Lena Ruiz", subject: "Friday tacos" }]} onConfirm={nothing} onCancel={nothing} />)).toEqual({
      layer: "Archive 1 email?", controls: [button("No"), button("Yes", "outward", true)], leaks: false,
    });
    expect(seen(<InboxChangeReview open operation="trash" messages={[{ id: "m1", sender: "Lena Ruiz", subject: "Friday tacos" }, { id: "m2", sender: "Ana Torres", subject: "" }]} onConfirm={nothing} onCancel={nothing} />)).toEqual({
      layer: "Move to Trash 2 emails?", controls: [button("No"), button("Yes", "destructive", true)], leaks: false,
    });
    expect(seen(<InboxDraftReview open operation="send" {...draft} />)).toEqual({
      layer: "Send this email?", controls: [button("Cancel")], leaks: false,
    });
    expect(seen(<InboxDraftReview open operation="save" {...draft} />)).toEqual({
      layer: "Save to Gmail Drafts?", controls: [button("Cancel"), button("Save", "outward", true)], leaks: false,
    });
    expect(seen(<DeleteListDialog list={list} itemCount={2} onClose={nothing} onDelete={nothing} />)).toEqual({
      layer: "Delete \u201cQA Pantry\u201d?", controls: [button("Move reminders to Reminders", "destructive", true), button("Delete list and reminders", "destructive", true), button("Cancel"), button("Cancel delete list")], leaks: false,
    });
    expect(seen(<ConfirmDialog open title="Open private page?" confirmLabel="Open in browser" onConfirm={nothing} onCancel={nothing} />)).toEqual({
      layer: "Open private page?", controls: [button("Cancel"), button("Open in browser", "outward")], leaks: false,
    });
    expect(seen(<ConfirmDialog open screen="withheld" title="Share this email with Alpha?" confirmLabel="Add to chat" onConfirm={nothing} onCancel={nothing} />)).toEqual({ layer: undefined, controls: [], leaks: false });
    act(() => { root.render(null); });
    host.setAttribute("data-alpha-assistant-host", "");
    const compose = { type: "screen_press", label: "Compose" } as const;
    const search = { type: "screen_fill", label: "Search mail", value: "Friday" } as const;
    const inbox = screenVisit(screenShown("inbox", 5, false, true, false), "Press Compose");
    expect(screenRunNow(compose, false, inbox)).toBe("ControlRunsNow");
    expect(screenRunNow(search, false, inbox)).toBe("ControlRunsNow");
    act(() => { root.render(<AssistantChatActions placement="sheet" onAttach={nothing} onSearch={nothing} />); });
    act(() => { host.querySelector<HTMLButtonElement>('button[aria-label="Chat actions"]')?.click(); });
    const actions = Array.from(document.querySelectorAll<HTMLElement>('[role="menu"][aria-label="Chat actions"] [role="menuitem"]'));
    expect(actions.map((action) => action.textContent)).toEqual(["Attach media", "Search chat"]);
    expect(actions.every(isScreenTargetProtected)).toBe(true);
    const blank = seeScreen(document);
    expect(blank).toEqual({ controls: [], text: "" });
    expect(screenRunNow(compose, false, inbox)).toBe("ControlNotRun");
    const protectedActions = actions.map((element) => ({ element, kind: "protected" as const }));
    expect(withheldDialog(blank, protectedActions)).toBe(true);
    expect(withheldDialog(undefined, protectedActions)).toBe(false);
    expect(withheldDialog(blank, [])).toBe(false);
    const empty = { text: "", controls: [] };
    expect(withheldDialog({ ...empty, root: host }, protectedActions)).toBe(false);
    expect(withheldDialog({ ...empty, text: "private" }, protectedActions)).toBe(false);
    expect(withheldDialog({ ...empty, heading: "private" }, protectedActions)).toBe(false);
    expect(withheldDialog({ ...empty, layer: "private" }, protectedActions)).toBe(false);
    expect(withheldDialog({ ...empty, tab: "private" }, protectedActions)).toBe(false);
    expect(withheldDialog(blank, [...protectedActions, { element: host, kind: "protected" }])).toBe(false);
    for (const kind of ["absent", "ambiguous"] as const) {
      expect(withheldDialog(blank, protectedActions.map(({ element }) => ({ element, kind })))).toBe(false);
    }
    for (const portal of [
      <AssistantSearchSheet key="search" open search={{ words: "Friday", hits: [{ id: "1", chat: "Lena Ruiz", snippet: "Friday tacos" }], onWordsChange: nothing }} />,
      <AttachmentSources key="files" tab="Documents" room={1} accept="*" query="" selected={0} reading={false} status="Loaded"
        rows={[{ id: "1", name: "itinerary.pdf", kind: "file", selected: false, available: true }]} onClose={nothing} onReturnFocus={nothing} />,
      <AssistantPhotoPreview key="photo" open name="Friday tacos" src="data:image/png;base64," />,
    ]) {
      act(() => { root.render(portal); });
      expect(seeScreen(document)).toEqual({ controls: [], text: "" });
      expect(screenRunNow(compose, false, inbox)).toBe("ControlNotRun");
      expect(screenRunNow(search, false, inbox)).toBe("ControlNotRun");
    }
    act(() => { root.unmount(); });
  });

  it('distinguishes ConfirmDialog screen="asks" from screen="reviewed" with identical visible text in describeScreen, turn context, and screenAction (spec/app/assistant/context.md, "A turn describes the view in front by its labeled controls and visible text, never a sensitive or withheld view, a secret field, the assistant\'s own chat or a review card"; spec/app/assistant/context.md, "A screen press or fill reaches one control of the view in front through the handlers the owner\'s own tap and typing reach, and a consequential one only after its review or as the answer the owner\'s words chose to the question in front")', async () => {
    mountPage("<main><h1>Inbox</h1></main>");
    const host = document.createElement("div");
    document.body.appendChild(host);
    const root = createRoot(host);
    const runtime = ManagedRuntime.make(Layer.merge(Conversation.machine({
      ...Conversation.initial,
      context: { ...Conversation.initial.context, showing: { tag: "App", view: "Inbox" }, revision: 5, sensitive: false },
    }), Shell.machine()));
    const owner = () => Promise.resolve(true);
    const pressDiscard = { type: "screen_press", label: "Discard" } as const;
    const nothing = () => undefined;
    try {
      let asksClicks = 0;
      act(() => {
        root.render(
          <ConfirmDialog open screen="asks" title="Discard this draft?" cancelLabel="Keep" confirmLabel="Discard" destructive onConfirm={() => { asksClicks += 1; }} onCancel={nothing}>
            This removes the local draft.
          </ConfirmDialog>,
        );
      });
      const asksSeen = seeScreen(document);
      if (asksSeen === undefined) throw new Error("expected asks ConfirmDialog");
      const asksWire = describeScreen(asksSeen, "inbox", 5);
      expect(asksWire).toEqual({
        view: "inbox",
        revision: 5,
        layer: "Discard this draft?",
        controls: [
          { role: "button", label: "Keep" },
          { role: "button", label: "Discard", consequence: "destructive", answers: true },
        ],
        text: "Discard this draft?\nThis removes the local draft.",
        truncated: false,
      });
      expect(readTurnContext({ content: { metadata: { observation: { view: "inbox", revision: 5, sensitive: false }, screen: asksWire } } }).screen).toEqual(asksWire);
      const asksVisit = screenVisit(screenShown("inbox", 5, false, true, false), "Yes, discard it");
      const asksSpot = screenSpotNow(pressDiscard, asksVisit);
      expect(asksSpot).toContain("Discard this draft?");
      expect(screenRunNow(pressDiscard, false, asksVisit)).toBe("ControlAnswers");
      expect(await runtime.runPromise(screenAction(pressDiscard, owner, asksSpot, asksVisit))).toEqual({ kind: "refused", code: NOT_DISPATCHED });
      expect(asksClicks).toBe(0);
      expect(await runtime.runPromise(screenAction(pressDiscard, owner, false, asksVisit))).toEqual({ kind: "applied" });
      expect(asksClicks).toBe(1);

      let reviewedClicks = 0;
      act(() => {
        root.render(
          <ConfirmDialog open screen="reviewed" title="Discard this draft?" cancelLabel="Keep" confirmLabel="Discard" destructive onConfirm={() => { reviewedClicks += 1; }} onCancel={nothing}>
            This removes the local draft.
          </ConfirmDialog>,
        );
      });
      const reviewedSeen = seeScreen(document);
      if (reviewedSeen === undefined) throw new Error("expected reviewed ConfirmDialog");
      const reviewedWire = describeScreen(reviewedSeen, "inbox", 5);
      expect(reviewedWire).toEqual({
        view: "inbox",
        revision: 5,
        layer: "Discard this draft?",
        controls: [
          { role: "button", label: "Keep" },
          { role: "button", label: "Discard", consequence: "destructive" },
        ],
        text: "Discard this draft?\nThis removes the local draft.",
        truncated: false,
      });
      expect(readTurnContext({ content: { metadata: { observation: { view: "inbox", revision: 5, sensitive: false }, screen: reviewedWire } } }).screen).toEqual(reviewedWire);
      const reviewedVisit = screenVisit(screenShown("inbox", 5, false, true, false), "Press Discard");
      const reviewedSpot = screenSpotNow(pressDiscard, reviewedVisit);
      expect(reviewedSpot).toBe(asksSpot);
      expect(screenRunNow(pressDiscard, false, reviewedVisit)).toBe("ControlNeedsReview");
      expect(await runtime.runPromise(screenAction(pressDiscard, owner, false, reviewedVisit))).toEqual({ kind: "refused", code: NOT_DISPATCHED });
      expect(reviewedClicks).toBe(0);
      const dialogNode = document.querySelector("[role='alertdialog']");
      if (dialogNode === null) throw new Error("expected alertdialog element");
      dialogNode.setAttribute("data-screen-asks", "");
      expect(await runtime.runPromise(screenAction(pressDiscard, owner, false, reviewedVisit))).toEqual({ kind: "refused", code: NOT_DISPATCHED });
      expect(reviewedClicks).toBe(0);
      dialogNode.removeAttribute("data-screen-asks");
      expect(await runtime.runPromise(screenAction(pressDiscard, owner, reviewedSpot, reviewedVisit))).toEqual({ kind: "applied" });
      expect(reviewedClicks).toBe(1);

      act(() => {
        root.render(<ConfirmDialog open screen="asks" title="Delete photos forever" cancelLabel="OK" destructive onCancel={nothing} />);
      });
      const okOnlySeen = seeScreen(document);
      if (okOnlySeen === undefined) throw new Error("expected OK-only asks ConfirmDialog");
      expect(describeScreen(okOnlySeen, "photos", 5).controls).toEqual([{ role: "button", label: "OK" }]);
    } finally {
      act(() => { root.unmount(); });
      await runtime.dispose();
    }
  });

  it('answers only the current Delete message question inside Messages (spec/app/assistant/context.md, "A screen press or fill reaches one control of the view in front through the handlers the owner\'s own tap and typing reach, and a consequential one only after its review or as the answer the owner\'s words chose to the question in front")', async () => {
    const page = mountPage('<section aria-label="Conversation"><h1>Private recipient</h1><button>Delete</button></section>');
    const container = page.querySelector("section");
    if (!container) throw new Error("missing conversation");
    const root = createRoot(document.body.appendChild(document.createElement("div")));
    const runtime = ManagedRuntime.make(Layer.merge(Conversation.machine({
      ...Conversation.initial,
      context: { ...Conversation.initial.context, showing: { tag: "App", view: "Messages" }, revision: 5, sensitive: false },
    }), Shell.machine()));
    const press = { type: "screen_press", label: "Delete" } as const;
    const question = () => screenVisit(screenShown("messages", 5, false, true, false), "Yes, delete it");
    let deleted = 0;
    const show = () => {
      act(() => {
        root.render(<DeleteMessageDialog open canDelete container={container} onCancel={() => undefined} onDelete={() => { deleted += 1; }} onCloseAutoFocus={() => undefined} />);
      });
    };
    try {
      const background = question();
      show();
      const first = question();
      expect(screenRunNow(press, false, background)).toBe("ControlNotRun");
      expect(screenRunNow(press, false, first)).toBe("ControlAnswers");
      expect(screenSpotNow(press, first)).toContain("Delete message?");
      expect(seeScreen(document)?.text).not.toContain("Private recipient");
      for (const attribute of ["data-screen-withheld", "data-secret"]) {
        container.setAttribute(attribute, "");
        expect(seeScreen(document)).toEqual({ controls: [], text: "" });
        container.removeAttribute(attribute);
      }
      const review = document.createElement("div");
      review.setAttribute("role", "dialog");
      review.setAttribute("data-alpha-review", "");
      document.body.appendChild(review);
      expect(screenRunNow(press, false, first)).toBe("ControlNotRun");
      review.remove();
      act(() => { root.render(null); });
      show();
      const answer = (visit: typeof first) => runtime.runPromise(screenAction(press, () => Promise.resolve(true), false, visit));
      expect(await answer(first)).toEqual({ kind: "refused", code: NOT_DISPATCHED });
      expect(await answer(question())).toEqual({ kind: "applied" });
      expect(deleted).toBe(1);
    } finally {
      act(() => { root.unmount(); });
      await runtime.dispose();
    }
  });

  it('presses the visible control under Ask Alpha and refuses a withheld view (spec/app/assistant/context.md, "A screen press or fill reaches one control of the view in front through the handlers the owner\'s own tap and typing reach, and a consequential one only after its review or as the answer the owner\'s words chose to the question in front")', async () => {
    let clicks = 0;
    const page = mountPage('<main data-alpha-subview="timers"><section data-alpha-subview="timer-details"><button type="button">Next</button></section><aside data-alpha-subview="timer-summary"></aside></main>');
    const timers = page.querySelector("main");
    const summary = page.querySelector("aside");
    const next = page.querySelector("button");
    if (!timers || !summary || !next) throw new Error("expected timer details and summary");
    next.addEventListener("click", () => { clicks += 1; });

    const runtime = ManagedRuntime.make(Layer.merge(Conversation.machine({
      ...Conversation.initial,
      context: { ...Conversation.initial.context, showing: { tag: "App", view: "Clock" }, revision: 1, sensitive: false },
    }), Shell.machine()));

    try {
      const owner = () => Promise.resolve(true);
      const press = { type: "screen_press", label: "Next" } as const;
      const refusal = { kind: "refused", code: NOT_DISPATCHED };
      for (const attribute of ["disabled", "data-screen-observe-only", undefined]) {
        const release = attribute === undefined ? bindScreenControlVisit(next, false) : undefined;
        if (attribute !== undefined) next.setAttribute(attribute, "");
        const unavailable = screenShown("clock", 1, false, true, false);
        expect(unavailable?.description.controls).toEqual([{ role: "button", label: "Next", disabled: true }]);
        const stale = screenVisit(unavailable, "Press Next");
        release?.();
        if (attribute !== undefined) next.removeAttribute(attribute);
        expect(await runtime.runPromise(screenAction(press, owner, false, stale))).toEqual(refusal);
      }
      expect(clicks).toBe(0);
      const timer = document.createElement("input");
      timer.setAttribute("aria-label", "Timer label");
      timer.maxLength = 4;
      timer.value = "Tea";
      next.after(timer);
      const timerFill = { type: "screen_fill", label: "Timer label", value: "🚀🚀" } as const;
      const before = screenShown("clock", 1, false, true, false);
      const stalePress = screenVisit(before, "Press Next");
      const staleFill = screenVisit(before, "Fill Timer label");
      timers.setAttribute("inert", "");
      timers.setAttribute("aria-hidden", "true");
      timers.removeAttribute("inert");
      timers.removeAttribute("aria-hidden");
      expect(await runtime.runPromise(screenAction(press, owner, false, stalePress))).toEqual(refusal);
      expect(await runtime.runPromise(screenAction(timerFill, owner, false, staleFill))).toEqual(refusal);
      expect([clicks, timer.value]).toEqual([0, "Tea"]);

      const labelVisit = () => screenVisit(screenShown("clock", 1, false, true, false), "Fill Timer label");
      const beforeEdit = labelVisit();
      for (const text of ["Rice", "Tea"]) {
        timer.value = text;
        timer.dispatchEvent(new Event("input", { bubbles: true }));
        expect(screenRunNow(timerFill, false, beforeEdit)).toBe("ControlNotRun");
        expect(await runtime.runPromise(screenAction(timerFill, owner, false, beforeEdit))).toEqual(refusal);
        expect(timer.value).toBe(text);
      }
      const beforeFocus = labelVisit();
      timer.addEventListener("focus", () => { timer.value = "Milk"; }, { once: true });
      expect(await runtime.runPromise(screenAction(timerFill, owner, false, beforeFocus))).toEqual(refusal);
      expect(timer.value).toBe("Milk");
      timer.value = "Tea";
      timer.dispatchEvent(new Event("change", { bubbles: true }));

      const current = screenShown("clock", 1, false, true, false);
      const clock = screenVisit(current, "Press Next");
      const timerVisit = screenVisit(current, "Fill Timer label");
      summary.hidden = true;
      summary.hidden = false;
      summary.textContent = "Ready";
      const pressed = await runtime.runPromise(screenAction(press, owner, false, clock));
      expect(pressed).toEqual({ kind: "applied" });
      expect(clicks).toBe(1);

      for (const attribute of ["readonly", "aria-readonly"]) {
        const writable = screenVisit(screenShown("clock", 1, false, true, false), "Fill Timer label");
        timer.setAttribute(attribute, "true");
        const locked = screenShown("clock", 1, false, true, false);
        expect(locked?.description.controls).toContainEqual({ role: "field", label: "Timer label", disabled: true });
        expect(JSON.stringify(locked?.description)).not.toContain("Tea");
        expect(screenRunNow(timerFill, false, writable)).toBe("ControlNotRun");
        const stale = screenVisit(locked, "Fill Timer label");
        timer.removeAttribute(attribute);
        expect(await runtime.runPromise(screenAction(timerFill, owner, false, stale))).toEqual(refusal);
        expect(timer.value).toBe("Tea");
      }
      expect(await runtime.runPromise(screenAction({ ...timerFill, value: "🚀🚀x" }, owner, false, timerVisit))).toEqual({ kind: "refused", code: NOT_DISPATCHED });
      expect(timer.value).toBe("Tea");
      expect(await runtime.runPromise(screenAction(timerFill, owner, false, timerVisit))).toEqual({ kind: "applied" });
      expect(timer.value).toBe("🚀🚀");
      timer.addEventListener("input", () => { void Promise.resolve().then(() => { timer.value = "Tea"; }); }, { once: true });
      const replaced = screenVisit(screenShown("clock", 1, false, true, false), "Fill Timer label");
      expect(await runtime.runPromise(screenAction({ ...timerFill, value: "Time" }, owner, false, replaced))).toBeUndefined();
      expect(timer.value).toBe("Tea");
      timer.addEventListener("input", () => {
        timers.hidden = true;
        timers.hidden = false;
      }, { once: true });
      const reopened = screenVisit(screenShown("clock", 1, false, true, false), "Fill Timer label");
      expect(await runtime.runPromise(screenAction(timerFill, owner, false, reopened))).toBeUndefined();
      expect(timer.value).toBe("🚀🚀");
      timer.remove();

      const cities = document.createElement("select");
      cities.setAttribute("aria-label", "City");
      cities.innerHTML = [
        '<option value="home">Home</option><option value="il">Springfield</option><option value="ma">Springfield</option>',
        '<optgroup disabled><option value="ny">New York</option><option value="la">Hidden</option></optgroup>',
        '<option value="la">Los Angeles</option><option hidden>Detroit</option><option value="sf" label="San Francisco">Alias</option>',
      ].join("");
      page.querySelector("main")?.appendChild(cities);
      const cityVisit = screenVisit(screenShown("clock", 1, false, true, false), "Fill City");
      const cityFill = { type: "screen_fill", label: "City" } as const;
      for (const value of ["New York", "Springfield", "Los Angeles", "Detroit", "il", "sf", "Alias"]) {
        expect(await runtime.runPromise(screenAction({ ...cityFill, value }, owner, false, cityVisit))).toEqual({ kind: "refused", code: NOT_DISPATCHED });
      }
      expect(cities.value).toBe("home");
      expect(await runtime.runPromise(screenAction({ ...cityFill, value: "San Francisco" }, owner, false, cityVisit))).toEqual({ kind: "applied" });
      expect(cities.value).toBe("sf");
      cities.addEventListener("change", () => { cities.options[0]?.setAttribute("label", "Office"); }, { once: true });
      const changedCity = screenVisit(screenShown("clock", 1, false, true, false), "Fill City with Home");
      expect(await runtime.runPromise(screenAction({ ...cityFill, value: "Home" }, owner, false, changedCity))).toBeUndefined();
      expect(cities.value).toBe("home");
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
        const askSound = "Tap the Alarm sound button.";
        const openSound = { type: "screen_press", label: "Alarm sound" } as const;
        const literal = document.createElement("button");
        choices.after(literal);
        for (const label of ["The Alarm sound button", "The Alarm sound button.", "Alarm sound"]) {
          literal.textContent = label;
          const captured = screenShown("clock", 1, false, true, false, askSound);
          expect(captured?.description.controls).toContainEqual(expect.objectContaining({ role: "field", label: "Alarm sound" }));
          if (label !== "Alarm sound") expect(screenRunNow(openSound, false, screenVisit(captured, askSound))).toBe("ControlNotRun");
        }
        literal.remove();
        const soundVisit = screenVisit(screenShown("clock", 1, false, true, false), "Fill Alarm sound");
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
      page.setAttribute("data-screen-shown", "");
      const underTalk = await runtime.runPromise(screenAction(press, owner, false, clock));
      expect([underTalk, clicks]).toEqual([{ kind: "refused", code: NOT_DISPATCHED }, 1]);
      page.removeAttribute("data-screen-shown");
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
        const original = screenVisit(screenShown("clock", 1, false, true, false), "Press Next");
        const overlap = layer.cloneNode(true);
        document.body.appendChild(overlap);
        expect(screenRunNow(press, false, original)).toBe("ControlNotRun");
        document.body.removeChild(overlap);
        layer.setAttribute("data-state", "closed");
        layer.setAttribute("data-state", "open");
        expect(await runtime.runPromise(screenAction(press, owner, false, original))).toEqual({ kind: "refused", code: NOT_DISPATCHED });
        const reopened = screenVisit(screenShown("clock", 1, false, true, false), "Press Next");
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
      const seen = screenShown("home", 2, false, true, false);
      expect(seen?.description.controls.map((control) => control.label)).toEqual(["Next", "Search"]);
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
      const overlay = screenVisit(screenShown("home", 2, false, true, false), "Press Next");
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

describe("what Ask Alpha sees and presses under its own chat", () => {
  it('leaves General closed when the request is cancelled while Ask Alpha lowers (spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', async () => {
    const { alpha, runtime } = await askOver({ ...scene(), phone: true, image: true }, "Settings", "Full");
    await until(alpha, runtime, Conversation.Machine, (s) => s.context.showing.tag === "App" && s.context.showing.view === "Settings");
    const { context } = await runtime.runPromise(Conversation.Machine.use((m) => m.get()));
    const visit = screenVisit(screenShown("settings", context.revision, context.sensitive, true, false), "Press General");
    const press = { type: "screen_press", label: "General" } as const;
    const request = new AbortController();
    const result = runtime.runPromise(screenAction(press, () => Promise.resolve(!request.signal.aborted), false, visit));
    await until(alpha, alpha.runtime, Shell.Machine, (s) => s.assistant === "Sheet");
    request.abort();
    expect(screenRunNow(press, false, visit)).toBe("ControlRunsNow");
    await later(alpha, 300);
    expect((await alpha.runtime.runPromise(Pages.Machine.use((m) => m.get()))).page).toBe("Top");
    expect(await result).toEqual({ kind: "refused", code: NOT_DISPATCHED });
  });

  it('Let my agent see the screen in front and work its controls: with Ask Alpha at full height over Settings, the turn describes General as Settings\' own control and "Press General" lowers Ask Alpha to its sheet and opens General (spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', async () => {
    const world = { ...scene(), phone: true, image: true };
    const review = textReview(world.notes.owner, "press-general", { type: "screen_press", label: "General" });
    world.telephony.textReview = review;
    const { alpha, runtime } = await askOver(world, "Settings", "Full");
    world.ask.metadata = [];
    world.ask.nextReplyChunks = ["Opening General."];
    world.ask.nextActions = () => {
      review.proposal.payload.requestMessageId = `m${world.ask.said.length}u`;
      return [{ action: "PROPOSE_DEVICE_ACTION", data: { proposalId: review.proposal.id, state: "pending", executed: false, approvalRequired: false, awaitingDeviceExecution: true, directRequest: true } }];
    };
    await submitTyped(alpha, runtime, "Press General");
    // spec/app/assistant/context.md, "A turn describes the view in front by its labeled controls and visible text, never a sensitive or withheld view, a secret field, the assistant's own chat or a review card": Settings under the full chat is described as it draws, General not disabled.
    await vi.waitFor(() => expect((world.ask.metadata?.[0] as TurnSent | undefined)?.screen?.controls.find(({ label }) => label === "General")).toMatchObject({ label: "General" }));
    expect((world.ask.metadata?.[0] as TurnSent).screen?.controls.find(({ label }) => label === "General")?.disabled).toBeUndefined();
    // spec/app/assistant/context.md, "A screen press or fill reaches one control of the view in front through the handlers the owner's own tap and typing reach, and a consequential one only after its review or as the answer the owner's words chose to the question in front": the chat lowers to its sheet and the press reaches Settings' own General row.
    await vi.waitFor(async () => {
      if (review.receipts.length === 0) await later(alpha, 150);
      expect(review.receipts).toEqual([expect.objectContaining({ outcome: "applied", operationId: "press-general" })]);
    }, { timeout: 10_000 });
    await until(alpha, alpha.runtime, Shell.Machine, (s) => Shell.showing(s, "Settings") && s.assistant === "Sheet");
    await until(alpha, alpha.runtime, Pages.Machine, (s) => s.page === "General");
  });

  it('Let my agent see the screen in front and work its controls: under "Discard this draft?" the turn describes Discard as its answer, which runs at once as the owner\'s own direct request and never draws a card, and while a card waits for a yes no answer is described (spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', async () => {
    const world = { ...scene(), phone: true, image: true };
    const review = textReview(world.notes.owner, "review-keep", { type: "screen_press", label: "Keep" });
    world.telephony.textReview = review;
    const { alpha, runtime } = await askOver(world, "Settings", "Sheet");
    const question = discardQuestion();
    const sent = (turn: number) => world.ask.metadata?.[turn] as TurnSent | undefined;
    const discardSent = (turn: number) => sent(turn)?.screen?.controls.find(({ label }) => label === "Discard");
    const turnDone = async (turn: number) => {
      await vi.waitFor(() => expect(world.ask.metadata).toHaveLength(turn + 1));
      await until(alpha, runtime, Conversation.Machine, (s) => s.turn.reply === "Complete");
      await later(alpha, 300);
    };
    world.ask.metadata = [];
    const propose = (id: string, label: string, direct: boolean) => {
      Object.assign(review.proposal, { id, state: "pending" });
      review.proposal.payload.operation = { type: "screen_press", label };
      world.ask.nextActions = () => {
        review.proposal.payload.requestMessageId = direct ? `m${world.ask.said.length}u` : undefined;
        return [direct ? directProposal(id) : reviewProposal(id)];
      };
    };

    propose("review-discard", "Discard", false);
    world.ask.nextReplyChunks = ["Review Discard on your phone."];
    await submitTyped(alpha, runtime, "Discard it for review");
    await turnDone(0);
    // spec/app/assistant/context.md, "A turn describes the view in front by its labeled controls and visible text, never a sensitive or withheld view, a secret field, the assistant's own chat or a review card": the question's Discard is told as its answer.
    expect([sent(0)?.screen?.layer, discardSent(0)]).toEqual(["Discard this draft?", { role: "button", label: "Discard", consequence: "destructive", answers: true }]);
    // spec/app/assistant/context.md, "A screen press or fill reaches one control of the view in front through the handlers the owner's own tap and typing reach, and a consequential one only after its review or as the answer the owner's words chose to the question in front": no card ever stands for an answer.
    expect([approveButtons(), question.discarded(), review.receipts]).toEqual([[], 0, []]);

    propose("press-discard", "Discard", true);
    world.ask.nextReplyChunks = ["Discarding the draft."];
    await submitTyped(alpha, runtime, "Yes, discard it");
    // spec/app/assistant/context.md, "A screen press or fill reaches one control of the view in front through the handlers the owner's own tap and typing reach, and a consequential one only after its review or as the answer the owner's words chose to the question in front": the answer the owner's words chose runs at once, with no card.
    await vi.waitFor(async () => {
      if (review.receipts.length === 0) await later(alpha, 150);
      expect(review.receipts).toEqual([expect.objectContaining({ outcome: "applied", operationId: "press-discard" })]);
    }, { timeout: 10_000 });
    await turnDone(1);
    expect([question.discarded(), approveButtons()]).toEqual([1, []]);

    propose("review-keep", "Keep", false);
    world.ask.nextReplyChunks = ["Review Keep on your phone."];
    await submitTyped(alpha, runtime, "Maybe keep it");
    await turnDone(2);
    await vi.waitFor(() => expect(approveButtons()).toHaveLength(1));
    expect(document.body.textContent).not.toContain("Press “Discard”");
    propose("press-discard-again", "Discard", true);
    world.ask.nextReplyChunks = ["Discarding the draft."];
    await submitTyped(alpha, runtime, "Yes");
    await turnDone(3);
    // spec/app/assistant/context.md, "A turn describes the view in front by its labeled controls and visible text, never a sensitive or withheld view, a secret field, the assistant's own chat or a review card": while the Keep card waits for a yes, Discard is told only as consequential, and a press of it does not run at once.
    expect([sent(3)?.pendingReviews?.length, discardSent(3), question.discarded(), review.receipts.length]).toEqual([1, { role: "button", label: "Discard", consequence: "destructive" }, 1, 1]);
    // spec/app/assistant/context.md, "A screen press or fill reaches one control of the view in front through the handlers the owner's own tap and typing reach, and a consequential one only after its review or as the answer the owner's words chose to the question in front": the press goes back to a card of its own.
    await vi.waitFor(() => expect(document.body.textContent).toContain("Press “Discard”"));
    question.unmount();
  });

  it('Wallet describes public navigation and withholds a transfer draft once the owner types (spec/app/assistant/context.md, "A turn describes the view in front by its labeled controls and visible text, never a sensitive or withheld view, a secret field, the assistant\'s own chat or a review card")', async () => {
    const world = { ...scene(), phone: true };
    world.wallet.custody = "ready";
    const { alpha, runtime } = await askOver(world, "Wallet", "Bar");
    const walletRuntime = wallet.runtime(alpha);
    await until(alpha, walletRuntime, Ledger, (s) => s.standing.status === "Loaded" && s.custody === "Ready" && s.holdings.status === "Loaded");
    await toShell(alpha, { type: "raise", detent: "Sheet" });
    await until(alpha, alpha.runtime, Shell.Machine, (s) => Shell.showing(s, "Wallet") && s.assistant === "Sheet");
    const askInHost = async (text: string) => {
      act(() => {
        const box = document.querySelector<HTMLTextAreaElement>("[data-alpha-assistant-host] textarea[aria-label='Message Alpha']");
        if (!box) throw new Error("no composer");
        typeInto(box, text);
      });
      await until(alpha, runtime, Composer, (s) => s.draft.sync === "Kept");
      await drawn(() => {
        const send = document.querySelector<HTMLButtonElement>("[data-alpha-assistant-host] button[aria-label='Send']");
        if (!send) throw new Error("no send button");
        send.click();
      });
    };
    world.ask.metadata = [];
    await askInHost("Name the current view and list two things I can interact with here.");
    await vi.waitFor(() => {
      const answer = [...document.querySelectorAll("[role='log'] article")].at(-1)?.textContent;
      expect(answer).toContain("Crypto (selected)");
      expect(answer).toContain("Passes & Cards");
      expect(answer).not.toMatch(/balance|address|Receive|Add|0x5290|7EcDhSYG/iu);
    });
    expect(world.ask.metadata).toHaveLength(0);
    await askInHost("List the visible buttons");
    await vi.waitFor(() => {
      const answer = [...document.querySelectorAll("[role='log'] article")].at(-1)?.textContent;
      expect(answer).toContain("Passes & Cards");
      expect(answer).toContain("Receive");
      expect(answer).not.toMatch(/Crypto \(selected\)|wallet-sections|balance|address|0x5290/iu);
    });
    expect(world.ask.metadata).toHaveLength(0);
    world.ask.nextReplyChunks = ["I can see the Wallet tabs and Receive."];
    await askInHost("Use the Wallet screen to explain how I navigate it");
    await vi.waitFor(() => expect(world.ask.metadata).toHaveLength(1));
    const publicSent = world.ask.metadata?.[0] as TurnSent;
    expect(publicSent.observation).toMatchObject({ view: "wallet", sensitive: false });
    expect(publicSent.screen).toMatchObject({
      layer: "wallet-sections",
      text: "Wallet sections",
      controls: [{ role: "tab", label: "Crypto", value: "selected" }, { role: "tab", label: "Passes & Cards" }, { role: "button", label: "Receive" }],
    });
    expect(JSON.stringify(publicSent.screen)).not.toMatch(/ETH|SOL|Send|0x5290|7EcDhSYG/u);
    await until(alpha, runtime, Conversation.Machine, (s) => s.turn.reply === "Complete");
    await drawn(() => {
      const send = [...document.querySelectorAll<HTMLButtonElement>("[data-alpha-wallet-root] button")].find((one) => one.textContent === "Send");
      if (!send) throw new Error("no wallet send button");
      send.click();
    });
    await until(alpha, walletRuntime, Sending, (s) => s.stage === "Writing");
    const privateRecipient = "Owner's unsent recipient";
    await drawn(() => {
      const field = document.querySelector<HTMLInputElement>("[role='dialog'] input[aria-label='Recipient']");
      if (!field) throw new Error("no recipient in the transfer draft");
      typeInto(field, privateRecipient);
    });
    world.ask.metadata = [];
    world.ask.nextReplyChunks = ["Wallet is private, so I can't see it."];
    await askInHost("Does the recipient on Send match my notes?");
    await vi.waitFor(() => expect(world.ask.metadata).toHaveLength(1));
    const privateSent = world.ask.metadata?.[0] as TurnSent;
    expect(privateSent.observation).toMatchObject({ view: "wallet", sensitive: true });
    expect(privateSent.screen).toBeUndefined();
    // spec/app/assistant/context.md, "The day and the location go only to a peer that takes them, and a sensitive screen sends no optional field"
    expect(privateSent).not.toHaveProperty("notesFolders");
    expect(privateSent).not.toHaveProperty("phoneStatus");
    expect(JSON.stringify(privateSent)).not.toContain(privateRecipient);
  });

  it('preserves public flash/light selections and pins native lens and tab targets (spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', () => {
    const lease = crypto.randomUUID();
    for (const [view, layer, label, other] of [
      ["clock", "clock-timer", "Alarms", "New timer"],
      ["phone", "phone-recents", "Keypad", "Clear search"],
      ["photos", "photos-all", "Albums", "Open item in position 1"],
    ]) {
      const button = { role: "button" as const, label };
      const offer = { view, layer, revision: 1, lease, actionable: [0, 1], controls: [button, { ...button, label: other }] };
      const words = `Tap the ${label} tab.`;
      const operation = { type: "screen_press", label } as const;
      const captured = nativeScreenShown(offer, view, 1, false, true);
      expect(captured?.description.controls).toEqual(offer.controls);
      const named = nativeScreenShown(offer, view, 1, false, true, words);
      expect(named?.description.controls).toEqual([{ role: "tab", label }, offer.controls[1]]);
      expect(nativeScreenShown(offer, view, 1, false, true, `Press the ${label} button`)?.description.controls).toEqual(offer.controls);
      expect(nativeScreenShown({ ...offer, requiresOwnerReview: [0] }, view, 1, false, true, words)?.description.controls).toEqual(offer.controls);
      expect(screenRunNow(operation, false, screenVisit(named, words))).toBe("ControlRunsNow");
      expect(nativeScreenRequest(offer, words)).toEqual(operation);
      if (label === "Alarms") expect(nativeScreenRequest(offer, "Tap the Alarm tab")).toEqual(operation);
      expect(nativeScreenRequest(offer, `Press the ${label} button`)).toEqual(operation);
      expect(screenRunNow(operation, false, screenVisit(captured, words))).toBe("ControlRunsNow");
      expect(nativeScreenRequest(offer, `Tap the ${other} tab`)).toBe("unavailable");
      expect(nativeScreenRequest({ ...offer, view: "files" }, words)).toBe("unavailable");
      expect(nativeScreenRequest({ ...offer, layer: `${view}-details` }, words)).toBe("unavailable");
      expect(nativeScreenRequest({ ...offer, actionable: [1] }, words)).toBe("unavailable");
      expect(nativeScreenRequest({ ...offer, controls: [button, button] }, words)).toBe("unavailable");
    }
    const photoOffer = {
      view: "camera",
      layer: "camera-photo",
      revision: 3,
      lease,
      actionable: [0, 1, 2, 4, 6],
      requiresOwnerReview: [0],
      controls: [
        { role: "button" as const, label: "Video", consequence: "outward" as const },
        { role: "button" as const, label: "Switch to front camera", value: "private-ignored" },
        { role: "option" as const, label: "Flash off" },
        { role: "option" as const, label: "Flash auto", value: "selected" },
        { role: "option" as const, label: "Flash on", value: "private-ignored" },
        { role: "option" as const, label: "1x", value: "selected" },
        { role: "option" as const, label: "2x" },
      ],
    };
    const capturedPhoto = nativeScreenShown(photoOffer, "camera", 3, false, true);
    expect(capturedPhoto?.description.controls).toEqual([
      { role: "button", label: "Video", consequence: "outward" },
      { role: "button", label: "Switch to front camera" },
      { role: "option", label: "Flash off" },
      { role: "option", label: "Flash auto", value: "selected" },
      { role: "option", label: "Flash on" },
      { role: "option", label: "1x", value: "selected" },
      { role: "option", label: "2x" },
    ]);
    const photoVisit = screenVisit(capturedPhoto, "Turn on the flash");
    expect(screenRunNow({ type: "screen_press", label: "Flash on" }, false, photoVisit)).toBe("ControlRunsNow");
    expect(screenRunNow({ type: "screen_press", label: "Flash off" }, false, photoVisit)).toBe("ControlRunsNow");
    expect(screenRunNow({ type: "screen_press", label: "Flash auto" }, false, photoVisit)).toBe("ControlNotRun");
    expect(screenRunNow({ type: "screen_press", label: "Switch to front camera" }, false, photoVisit)).toBe("ControlRunsNow");
    expect(screenRunNow({ type: "screen_press", label: "Video" }, false, photoVisit)).toBe("ControlNeedsReview");
    expect(nativePressTarget(photoOffer, "Press Switch to front camera")).toEqual(photoOffer.controls[1]);
    expect(nativePressTarget(photoOffer, "Tap the Switch to front camera button.")).toEqual(photoOffer.controls[1]);
    expect(nativePressTarget(photoOffer, "Tap the Switch to back camera button.")).toBe("unavailable");
    expect(nativePressTarget(photoOffer, "Tap the Flash on button.")).toBe("unavailable");
    const exact = { role: "button" as const, label: "the Video button." };
    const literal = { ...photoOffer, controls: [...photoOffer.controls, exact] };
    expect(nativePressTarget(literal, "Tap the Video button.")).toEqual(exact);
    expect(nativePressTarget({ ...literal, controls: [...literal.controls, exact] }, "Tap the Video button.")).toBe("unavailable");
    expect(nativePressTarget(photoOffer, "Press Switch to back camera")).toBe("unavailable");
    expect(nativePressTarget(photoOffer, "Press 1x")).toBe("unavailable");
    expect(nativePressTarget(photoOffer, "Press 2x")).toEqual(photoOffer.controls[6]);
    for (const [view, layer, label] of [
      ["contacts", "contacts-list", "All"],
      ["contacts", "contacts-favorites", "Favorites"],
      ["notes", "notes-editor", "Default tint"],
      ["reminders", "reminders-new-list", "Green"],
      ["reminders", "reminders-new-list", "Shopping"],
    ] as const) {
      const selected = { role: "option" as const, label, value: "selected" };
      const offer = { view, layer, lease, revision: 3, actionable: [], controls: [selected] };
      expect(nativeScreenShown(offer, view, 3, false, true)?.description.controls).toEqual([selected]);
      expect(nativePressTarget(offer, "Press " + label)).toBe("unavailable");
    }

    const videoOffer = {
      view: "camera",
      layer: "camera-video",
      revision: 4,
      lease,
      actionable: [0, 1, 3],
      requiresOwnerReview: [1, 3],
      controls: [
        { role: "button" as const, label: "Photo" },
        { role: "button" as const, label: "Switch to back camera", consequence: "outward" as const },
        { role: "option" as const, label: "Light off", value: "selected" },
        { role: "option" as const, label: "Light on", consequence: "outward" as const },
      ],
    };
    const capturedVideo = nativeScreenShown(videoOffer, "camera", 4, false, true);
    expect(capturedVideo?.description.controls).toEqual([
      { role: "button", label: "Photo" },
      { role: "button", label: "Switch to back camera", consequence: "outward" },
      { role: "option", label: "Light off", value: "selected" },
      { role: "option", label: "Light on", consequence: "outward" },
    ]);
    expect(nativePressTarget(videoOffer, "Press Switch to front camera")).toBe("unavailable");
    expect(nativePressTarget(videoOffer, "Press Switch to back camera")).toEqual(videoOffer.controls[1]);
  });
});
