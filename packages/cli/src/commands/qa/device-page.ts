import { type Adb, ALPHA_PACKAGE, type ScreenPoint } from "./device-adb.ts";
import { count, list, record, text, texts } from "./device-data.ts";
import type { QaCase } from "./matrix.ts";

/** A control of the page with where to touch it, in device pixels. */
export interface PageControl {
  readonly label: string;
  readonly at: ScreenPoint;
}

/** A button of a card; `sends` marks one that approves what the card proposes, or picks what it then proposes. */
export interface CardControl extends PageControl {
  readonly sends: boolean;
  /** One of the numbers a card offers to choose from before it shows what it proposes: a choice that leads to a review, and never sends or calls itself. */
  readonly chooses: boolean;
}

/** A tab of the view in front. */
export interface PageTab extends PageControl {
  readonly selected: boolean;
}

/**
 * A card that waits for the owner's decision, shown after the prompt: one marked as a review, or any card of the
 * conversation or dialog with an Approve, Decline, Not now or Choose control. A sheet or alert without one is not a card.
 */
export interface PageCard {
  readonly proposal: string;
  readonly messageId: string;
  readonly kind: "review" | "email-review";
  readonly label: string;
  readonly text: string;
  readonly controls: readonly CardControl[];
}

/** What the page shows of the turn the prompt began. */
export interface PageTurn {
  readonly messageId: string;
  readonly replies: readonly string[];
}

/** What Alpha's page shows at one moment. */
export interface PageState {
  readonly view: string;
  readonly shown: readonly string[];
  readonly citySearch?: string;
  readonly alarm?: { readonly panel: "New alarm"; readonly selectedSound?: "Chime" | "Pulse" }
    | { readonly panel: "Alarm sound" | "Snooze duration" };
  readonly matchedDraft?: string;
  readonly draftFocused?: boolean;
  readonly withheld?: boolean;
  readonly draftContext: boolean;
  readonly detent: string;
  readonly field: (PageControl & { readonly value: string; readonly focused: boolean }) | undefined;
  readonly submit: PageControl | undefined;
  readonly opener: PageControl | undefined;
  readonly minimize: PageControl | undefined;
  readonly busy: boolean;
  readonly messageIds: readonly string[];
  readonly turn: PageTurn | undefined;
  readonly cards: readonly PageCard[];
  readonly tiles: readonly PageControl[];
  /** Ask Alpha's Talk button, where it is shown. */
  readonly talk: PageControl | undefined;
  /** The control that stops a voice conversation, where Talk shows one. */
  readonly endTalk: PageControl | undefined;
  /** Talk's phase as its waveform shows it, empty while Talk is not shown. */
  readonly voice: string;
  /** The app the page draws by its own mark, or Home, whatever its heading says. */
  readonly drawn: string;
  readonly tabs: readonly PageTab[];
  /** The chips each labelled field outside Ask Alpha shows, by the words of their Remove control: the To line of a mail being written holds its addresses. */
  readonly chips: Readonly<Record<string, readonly string[]>>;
}

/** Alpha's page on the phone, read and typed into over the WebView's debugging socket. */
export interface Page {
  /** The page as it is now; the turn is the one `prompt` began after the messages `known`. */
  readonly look: (prompt: string, known: readonly string[], draft?: QaCase["draft"]) => Promise<PageState>;
  /** The smallest control outside Ask Alpha whose text holds `words`, ignoring case. */
  readonly locate: (words: string) => Promise<PageControl | undefined>;
  /** The value of `expression` evaluated in the page, awaited when it is a promise. */
  readonly evaluate: (expression: string) => Promise<unknown>;
  /** Gives the page a function `name` whose every call hands its one text argument to `onCall`; the returned function takes it away. */
  readonly bind: (name: string, onCall: (payload: string) => void) => Promise<() => Promise<void>>;
  /** Whether the debugging socket is still open, so the page this lever reads is the one it opened. */
  readonly open: () => boolean;
  /** The shown, enabled control outside Ask Alpha whose accessible name is exactly `label`, and whether it is checked. */
  readonly control: (label: string) => Promise<(PageControl & { readonly checked: boolean }) | undefined>;
  readonly close: () => Promise<void>;
}

type PromptAction = "clear" | "submit" | {
  readonly messageId: string;
  readonly card: PageCard;
  readonly control: CardControl;
};

export async function actOnPrompt(page: Pick<Page, "evaluate">, prompt: string, known: readonly string[], action: PromptAction): Promise<boolean> {
  return (await page.evaluate(`(${LOOK})(${JSON.stringify(prompt)}, ${JSON.stringify(known)}, null, ${JSON.stringify(action)})`)) === true;
}

export async function insertPrompt(page: Pick<Page, "evaluate">, qa: Pick<QaCase, "id" | "prompt">, known: readonly string[]) {
  const result = await page.evaluate(`(${LOOK})(${JSON.stringify(qa.prompt)}, ${JSON.stringify(known)}, null, "insert", ${JSON.stringify(qa.id)})`);
  return result === "narrow-calendar" || result === "no-signal-onboarding" ? result : result === true;
}

const LOOK = String.raw`(prompt, known, draft, action, id) => {
  const seen = (el) => {
    if (!el || el.closest("[inert],[hidden]")) return false;
    const r = el.getBoundingClientRect();
    return r.width > 0 && r.height > 0 && r.bottom > 0 && r.top < innerHeight && r.right > 0 && r.left < innerWidth;
  };
  const name = (el) => ((el.getAttribute("aria-label") || el.innerText || "").trim().split("\n")[0] || "").trim();
  const control = (el) => { const r = el.getBoundingClientRect(); return { label: name(el), x: (r.x + r.width / 2 - visualViewport.offsetLeft) * visualViewport.scale * devicePixelRatio, y: (r.y + r.height / 2 - visualViewport.offsetTop) * visualViewport.scale * devicePixelRatio }; };
  const first = (...selectors) => selectors.map((selector) => [...document.querySelectorAll(selector)].find(seen)).find(Boolean);
  const sheet = document.querySelector('section[aria-label="Ask Alpha"]');
  const field = [...document.querySelectorAll('section[aria-label="Ask Alpha"] textarea[data-alpha-composer]')].find((el) => seen(el) && !el.disabled && !el.closest("[data-alpha-messages-composer]"));
  const submit = field && [...field.parentElement.querySelectorAll(':scope > button[aria-label="Send"]')].find((el) => seen(el) && !el.disabled
    && !["data-alpha-review-send", "data-alpha-bar-send", "data-alpha-draft-send"].some((attribute) => el.hasAttribute(attribute)));
  const draftContext = Boolean(sheet?.querySelector('[role="group"][aria-label="Attached"],button[aria-label="Remove quote"],button[aria-label="Stop editing"]'));
  const privacy = field?.parentElement?.parentElement?.querySelector(':scope > [data-alpha-unavailable="sensitive"]');
  const sensitive = privacy && !privacy.closest('[hidden],[inert],[aria-hidden="true"]');
  const withheld = Boolean(sensitive
    && [...field.parentElement.querySelectorAll(':scope > button[aria-label="Send"]:disabled')].some(seen) && !submit);
  const opener = first('button[aria-label="Open conversation"]', '[aria-label="Assistant controls"] button[aria-label="Type"]', 'button[aria-label="Open Alpha"]');
  const log = document.querySelector('[role="log"][aria-label="Conversation"]');
  const rows = log ? [...log.querySelectorAll("[data-alpha-message-id]")] : [];
  const plain = (said) => said.trim().replace(/\s+/g, " ");
  const mine = rows.findLast((row) => row.querySelector('[aria-label="You"]') && plain(row.innerText) === plain(prompt) && !known.includes(row.dataset.alphaMessageId));
  const after = (el) => !prompt || typeof action === "string" || !log || !log.contains(el) || (mine !== undefined && Boolean(mine.compareDocumentPosition(el) & Node.DOCUMENT_POSITION_FOLLOWING));
  const reviews = '[data-alpha-review],[data-alpha-email-review]';
  const decides = /^(approve|decline|not now|choose)\b/i;
  const declines = /^(decline|not now|cancel|dismiss|discard|close|no thanks)\b/i;
  const buttons = (el) => [...el.querySelectorAll('button,[role="button"]')].filter((button) => seen(button) && !button.disabled);
  const asks = (el) => el.matches(reviews) || buttons(el).some((button) => decides.test(name(button))) || [...el.querySelectorAll('[role="group"][aria-label]')].some((group) => seen(group) && decides.test(group.getAttribute("aria-label")));
  const candidates = [...document.querySelectorAll(reviews + ',[role="dialog"],[role="alertdialog"]'), ...rows.filter((row) => !row.querySelector('[aria-label="You"]'))]
    .filter((el) => seen(el) && !(field && el.contains(field)) && !(sheet && el.contains(sheet)) && after(el) && asks(el));
  const surfaces = [...new Set(candidates)].filter((el) => !candidates.some((other) => other !== el && el.contains(other)) && buttons(el).length > 0);
  const cards = surfaces.map((el) => ({
    proposal: el.getAttribute("data-alpha-review") || el.getAttribute("data-alpha-review-version") || "",
    messageId: el.closest("[data-alpha-message-id]")?.dataset.alphaMessageId || "",
    kind: el.hasAttribute("data-alpha-email-review") ? "email-review" : "review",
    label: el.getAttribute("aria-label") || el.innerText.trim().split("\n")[0].trim(),
    text: el.innerText.trim().slice(0, 800),
    controls: buttons(el).map((button) => ({ ...control(button), sends: button.hasAttribute("data-alpha-review-send") || !declines.test(name(button)),
      chooses: !button.hasAttribute("data-alpha-review-send") && Boolean(log?.contains(button) && button.closest('[role="group"][aria-label="Choose a phone number"]')) })),
  }));
  const busy = Boolean(document.querySelector('button[aria-label="Stop reply"]'));
  const messageIds = rows.map((row) => row.dataset.alphaMessageId);
  if (action) {
    if (!document.hasFocus() || busy || draftContext) return false;
    const activate = (button) => {
      if (!button || button.closest('[aria-disabled="true"],[aria-hidden="true"],[data-alpha-review-send]')) return false;
      const box = button.getBoundingClientRect();
      if (!button.contains(document.elementFromPoint(box.x + box.width / 2, box.y + box.height / 2))) return false;
      button.click();
      return true;
    };
    if (typeof action === "string") {
      if (!field || field.readOnly || !prompt || cards.length || JSON.stringify(messageIds) !== JSON.stringify(known)) return false;
      if (action === "insert") {
        if (field !== document.activeElement || field.value !== "") return false;
        if (id === "screen.press-calendar-search") {
          if (!first('[data-alpha-view="Calendar"]')) return false;
          if (!document.documentElement.hasAttribute("data-alpha-wide")) return "narrow-calendar";
        }
        if (id === "screen.see-signal-signed-out") {
          const hub = first('[data-alpha-view="Signal"] [data-signal-surface="onboarding"]');
          if (!hub || hub.closest('[aria-hidden="true"]')) return "no-signal-onboarding";
          if (hub.dataset.alphaSensitive !== "true" || !sensitive) return false;
        }
        return document.execCommand("insertText", false, prompt);
      }
      if (field.value !== prompt) return false;
      if (action === "submit") return !withheld && activate(submit);
      if (!withheld || field !== document.activeElement) return false;
      field.select();
      return field === document.activeElement && field.value === prompt && document.execCommand("delete");
    }
    if (!mine || !action.messageId || mine.dataset.alphaMessageId !== action.messageId ||
        mine !== rows.findLast((row) => row.querySelector('[aria-label="You"]'))) return false;
    if (!action.card.messageId && !action.card.proposal) return false;
    const matching = cards.filter((card) => card.messageId === action.card.messageId && card.proposal === action.card.proposal &&
      card.kind === action.card.kind && card.label === action.card.label && card.text === action.card.text);
    if (matching.length !== 1) return false;
    const card = matching[0];
    const buttonsNow = card.controls.filter((c) => c.label === action.control.label && c.chooses === action.control.chooses && c.sends === action.control.sends);
    if (buttonsNow.length !== 1 || (!buttonsNow[0].chooses && buttonsNow[0].sends)) return false;
    const root = surfaces[cards.indexOf(card)];
    const button = buttons(root)[card.controls.indexOf(buttonsNow[0])];
    return activate(button);
  }
  const outside = (el) => seen(el) && !(sheet && sheet.contains(el));
  const all = (selector) => [...document.querySelectorAll(selector)].filter(outside);
  const inputs = draft && !withheld ? all(draft.selector).filter((input) => !input.closest('[aria-hidden="true"]')) : [];
  const input = inputs.length === 1 ? inputs[0] : undefined;
  const matched = input && !input.disabled && !input.readOnly && (input.type === "text" || input.type === "search")
    && !input.closest('[data-screen-withheld], fieldset[disabled], [aria-disabled="true"]') && getComputedStyle(input).visibility === "visible"
    && input.value === draft.expected;
  const cities = all('[data-alpha-suite-layer="clock-add-city"][data-state="open"] input[type="search"][aria-label="Search cities"]:enabled');
  const city = cities.length === 1 ? cities[0] : undefined;
  const picker = city?.closest('[data-alpha-suite-layer="clock-add-city"]');
  const result = picker?.querySelector('[data-screen-label="Add city in result position 1"]:enabled');
  const title = picker?.querySelector("h2");
  const citySearch = city && seen(title) && name(title) === "Add city" && (city.value === "" ? picker.querySelector("[data-alpha-clock-city-catalog]")
    : prompt.includes(city.value) && seen(result) && [...result.querySelectorAll("span")].some((part) => seen(part) && part.textContent === city.value)) ? city.value : undefined;
  const marks = { "data-alpha-camera-root": "Camera", "data-alpha-browser-page": "Browser", "data-alpha-phone-tab": "Phone", "data-alpha-messages-composer": "Messages", "data-alpha-telegram-list": "Telegram", "data-alpha-telegram-conversation": "Telegram", "data-alpha-telegram-auth": "Telegram", "data-alpha-slack-list": "Slack", "data-alpha-slack-conversation": "Slack" };
  const marked = [...new Set(Object.entries(marks).filter(([attribute]) => all("[" + attribute + "]").length > 0).map(([, view]) => view))];
  const chips = {};
  for (const remove of all('[role="group"][aria-label] button[aria-label^="Remove "]')) {
    const field = remove.closest('[role="group"][aria-label]').getAttribute("aria-label");
    (chips[field] = chips[field] || []).push(remove.getAttribute("aria-label").replace(/^Remove (invalid address )?/, ""));
  }
  const home = document.querySelector("[data-alpha-home-layer]");
  const named = all("[data-alpha-view]")[0];
  const heading = all("h1")[0];
  const view = named ? named.dataset.alphaView || "" : home && !home.inert ? "Home" : marked[0] || (heading ? name(heading) : "");
  const alarm = (() => {
    if (view !== "Clock" || withheld) return;
    const panels = all('[role="dialog"][data-state="open"]').filter((el) =>
      !el.closest('[aria-hidden="true"],[data-screen-withheld]') && getComputedStyle(el).visibility === "visible");
    if (panels.length !== 1) return;
    const front = panels[0];
    const title = front.querySelector("h2");
    if (!seen(title)) return;
    const panel = name(title);
    const layer = front.dataset.alphaSuiteLayer;
    if (layer === "clock-alarm-draft" && panel === "New alarm") {
      if (front.querySelector('[role="combobox"][aria-expanded="true"]')) return;
      const sound = front.querySelector('button[role="combobox"][aria-label="Alarm sound"][aria-expanded="false"]:not(:disabled)');
      const selectedSound = seen(sound) && !sound.closest('[aria-hidden="true"],[aria-disabled="true"]')
        && ["Chime", "Pulse"].find((value) => prompt.endsWith(" " + value) && sound.innerText.trim() === value);
      return selectedSound ? { panel, selectedSound } : { panel };
    }
    if (!(layer === "clock-alarm-sound" && panel === "Alarm sound" || layer === "clock-alarm-snooze" && panel === "Snooze duration")) return;
    const triggers = document.querySelectorAll('[role="dialog"][data-state="open"][data-alpha-suite-layer="clock-alarm-draft"] button[role="combobox"][aria-expanded="true"]:not(:disabled)');
    const options = front.querySelector('[role="listbox"]');
    if (front.id && triggers.length === 1 && triggers[0].getAttribute("aria-controls") === front.id && name(triggers[0]) === panel
      && seen(options) && name(options) === panel + " options" && buttons(options).some((button) => button.matches('[role="option"]'))) return { panel };
  })();
  const shown = [...new Set([
    ...all("[data-alpha-subview]").map((el) => el.dataset.alphaSubview),
    ...all('button[aria-label^="Back to "]').map((el) => el.getAttribute("aria-label").slice("Back to ".length)),
    ...all('[role="tab"][aria-selected="true"],[aria-pressed="true"],[aria-current]:not([aria-current="false"]),h1,h2,section[aria-label]').map(name),
    ...marked,
  ])].filter((one) => one && one !== view).slice(0, 40);
  return {
    view, shown, citySearch, alarm, withheld, draftContext, matched, draftFocused: matched && document.activeElement === input,
    detent: sheet ? sheet.dataset.alphaDetent || "" : "",
    field: field ? { ...control(field), value: field.value, focused: document.activeElement === field } : null,
    submit: submit ? control(submit) : null,
    opener: opener ? control(opener) : null,
    busy, messageIds,
    turn: mine ? { messageId: mine.dataset.alphaMessageId, replies: rows.slice(rows.indexOf(mine) + 1).filter((row) => !row.querySelector('[aria-label="You"]')).map((row) => row.innerText.trim()) } : null,
    cards,
    minimize: (() => { const button = first('button[aria-label="Minimize chat"]'); return button ? control(button) : null; })(),
    tiles: view === "Home" ? all("button").map(control).filter((tile) => tile.label !== "").slice(0, 60) : [],
    talk: (() => { const button = first('button[aria-label="Talk"]'); return button ? control(button) : null; })(),
    endTalk: (() => { const button = first('button[aria-label="Stop voice conversation"]'); return button ? control(button) : null; })(),
    voice: [...document.querySelectorAll("[data-alpha-voice-animation]")].map((el) => el.dataset.phase || "").find(Boolean) || "",
    drawn: [...document.querySelectorAll("[data-alpha-view]")].filter((el) => !el.closest("[inert],[hidden]")).map((el) => el.dataset.alphaView || "").findLast(Boolean) || (home && !home.inert ? "Home" : view),
    tabs: all('[role="tab"]').map((tab) => ({ ...control(tab), selected: tab.getAttribute("aria-selected") === "true" })),
    chips,
  };
}`;

const LOCATE = String.raw`(words) => {
  const sheet = document.querySelector('section[aria-label="Ask Alpha"]');
  const wanted = words.toLowerCase();
  const found = [...document.querySelectorAll('button,[role="button"],[role="link"],a,[role="row"],[role="listitem"],li')].filter((el) => {
    if (el.closest("[inert],[hidden]") || (sheet && sheet.contains(el))) return false;
    const r = el.getBoundingClientRect();
    return r.width > 0 && r.height > 0 && r.bottom > 0 && r.top < innerHeight && (el.innerText || "").toLowerCase().includes(wanted);
  }).sort((a, b) => a.innerText.length - b.innerText.length)[0];
  if (!found) return null;
  const r = found.getBoundingClientRect();
  return { label: found.innerText.trim().split("\n")[0], x: (r.x + r.width / 2 - visualViewport.offsetLeft) * visualViewport.scale * devicePixelRatio, y: (r.y + r.height / 2 - visualViewport.offsetTop) * visualViewport.scale * devicePixelRatio };
}`;

const CONTROL = String.raw`(label) => {
  const sheet = document.querySelector('section[aria-label="Ask Alpha"]');
  const found = [...document.querySelectorAll('button,[role="button"],[role="radio"],[role="switch"]')].find((el) => {
    if (el.disabled || el.closest("[inert],[hidden]") || (sheet && sheet.contains(el)) || el.getAttribute("aria-label") !== label) return false;
    const r = el.getBoundingClientRect();
    return r.width > 0 && r.height > 0 && r.bottom > 0 && r.top < innerHeight;
  });
  if (!found) return null;
  const r = found.getBoundingClientRect();
  return { label, checked: found.getAttribute("aria-checked") === "true" || found.getAttribute("aria-pressed") === "true", x: (r.x + r.width / 2) * devicePixelRatio, y: (r.y + r.height / 2) * devicePixelRatio };
}`;

function controlOf(value: unknown): PageControl | undefined {
  const { label, x, y } = record(value);
  return typeof x === "number" && typeof y === "number" ? { label: text(label), at: { x, y } } : undefined;
}

function cardOf(value: unknown): PageCard {
  const { kind, label, text: body, controls, proposal, messageId } = record(value);
  return {
    proposal: text(proposal),
    messageId: text(messageId),
    kind: kind === "email-review" ? kind : "review",
    label: text(label),
    text: text(body),
    controls: list(controls).flatMap((one) => {
      const control = controlOf(one);
      return control ? [{ ...control, sends: record(one).sends === true, chooses: record(one).chooses === true }] : [];
    }),
  };
}

function stateOf(value: unknown, draft?: QaCase["draft"]): PageState {
  const seen = record(value);
  const field = controlOf(seen.field);
  const turn = record(seen.turn);
  const { panel, selectedSound } = record(seen.alarm);
  const alarm: PageState["alarm"] = panel === "New alarm"
    ? { panel, ...(selectedSound === "Chime" || selectedSound === "Pulse" ? { selectedSound } : {}) }
    : panel === "Alarm sound" || panel === "Snooze duration" ? { panel } : undefined;
  return {
    view: text(seen.view),
    shown: texts(seen.shown),
    ...(draft && seen.matched === true ? { matchedDraft: draft.label, draftFocused: seen.draftFocused === true } : {}),
    ...(typeof seen.citySearch === "string" ? { citySearch: seen.citySearch } : {}),
    ...(alarm ? { alarm } : {}),
    draftContext: seen.draftContext === true,
    withheld: seen.withheld === true,
    detent: text(seen.detent),
    field: field ? { ...field, value: text(record(seen.field).value), focused: record(seen.field).focused === true } : undefined,
    submit: controlOf(seen.submit),
    opener: controlOf(seen.opener),
    minimize: controlOf(seen.minimize),
    busy: seen.busy === true,
    messageIds: texts(seen.messageIds),
    turn: text(turn.messageId) === "" ? undefined : { messageId: text(turn.messageId), replies: texts(turn.replies) },
    cards: list(seen.cards).map(cardOf),
    tiles: list(seen.tiles).flatMap((one) => controlOf(one) ?? []),
    talk: controlOf(seen.talk),
    endTalk: controlOf(seen.endTalk),
    voice: text(seen.voice),
    drawn: text(seen.drawn),
    tabs: list(seen.tabs).flatMap((one) => {
      const tab = controlOf(one);
      return tab ? [{ ...tab, selected: record(one).selected === true }] : [];
    }),
    chips: Object.fromEntries(Object.entries(record(seen.chips)).map(([field, held]) => [field, texts(held)])),
  };
}

export function pageReader(evaluate: Page["evaluate"]): Page["look"] {
  return async (prompt, known, draft) => stateOf(await evaluate(`(${LOOK})(${JSON.stringify(prompt)}, ${JSON.stringify(known)}, ${JSON.stringify(draft ?? null)})`), draft);
}

/** Whether a WebView page is Alpha's own launcher page, served from the app's local origin, rather than a site the Browser has open. */
function isAlphaPage(url: string): boolean {
  return /^https:\/\/localhost(\/|$)/.test(url);
}

/** Opens Alpha's page on the phone through the debugging socket its WebView offers on a userdebug build. */
export async function openPage(adb: Pick<Adb, "host" | "shell" | "serial">): Promise<Page> {
  const pid = (await adb.shell(`pidof ${ALPHA_PACKAGE}`)).trim().split(/\s+/)[0] ?? "";
  if (!/^\d+$/.test(pid)) throw new Error(`${ALPHA_PACKAGE} is not running on ${adb.serial}.`);
  const port = count(Number((await adb.host(["forward", "tcp:0", `localabstract:webview_devtools_remote_${pid}`])).trim()));
  if (port === 0) throw new Error("adb did not forward the WebView debugging socket; it needs a userdebug build or a debuggable app.");
  const release = () => adb.host(["forward", "--remove", `tcp:${String(port)}`]).catch(() => undefined);
  try {
    return await connectPage(port, release);
  } catch (error) {
    await release();
    throw error;
  }
}

async function connectPage(port: number, release: () => Promise<unknown>): Promise<Page> {
  const targets: unknown = await (await fetch(`http://127.0.0.1:${String(port)}/json`, { signal: AbortSignal.timeout(5000) })).json();
  const address = list(targets).map(record).filter((target) => target.type === "page" && isAlphaPage(text(target.url))).map((target) => text(target.webSocketDebuggerUrl)).find((url) => url !== "");
  if (address === undefined) throw new Error("Alpha's WebView lists no page to inspect.");
  const socket = new WebSocket(address);
  await new Promise<void>((resolve, reject) => {
    socket.addEventListener("close", () => reject(new Error("The WebView closed before opening.")), { once: true });
    socket.addEventListener("open", () => resolve(), { once: true });
    socket.addEventListener("error", () => reject(new Error("The WebView debugging socket refused the connection.")), { once: true });
  });
  const waiting = new Map<number, { readonly resolve: (result: Readonly<Record<string, unknown>>) => void; readonly reject: (error: Error) => void }>();
  let sent = 0;
  const bound = new Map<string, (payload: string) => void>();
  socket.addEventListener("message", (event) => {
    const answer = record(JSON.parse(text(event.data)) as unknown);
    if (answer.method === "Runtime.bindingCalled") {
      const { name, payload } = record(answer.params);
      bound.get(text(name))?.(text(payload));
      return;
    }
    const asked = waiting.get(count(answer.id));
    if (asked === undefined) return;
    waiting.delete(count(answer.id));
    if (answer.error !== undefined) asked.reject(new Error(text(record(answer.error).message)));
    else asked.resolve(record(answer.result));
  });
  socket.addEventListener("close", () => {
    for (const asked of waiting.values()) asked.reject(new Error("The WebView debugging socket closed."));
    waiting.clear();
  });
  const call = (method: string, params: Readonly<Record<string, unknown>>) => new Promise<Readonly<Record<string, unknown>>>((resolve, reject) => {
    if (socket.readyState !== WebSocket.OPEN) {
      reject(new Error("The WebView debugging socket closed."));
      return;
    }
    sent += 1;
    waiting.set(sent, { resolve, reject });
    socket.send(JSON.stringify({ id: sent, method, params }));
  });
  const evaluate = async (expression: string): Promise<unknown> => {
    const answer = await call("Runtime.evaluate", { expression, returnByValue: true, awaitPromise: true });
    if (answer.exceptionDetails !== undefined) throw new Error(`The page threw: ${JSON.stringify(answer.exceptionDetails).slice(0, 400)}`);
    return record(answer.result).value;
  };
  return {
    look: pageReader(evaluate),
    locate: async (words) => controlOf(await evaluate(`(${LOCATE})(${JSON.stringify(words)})`)),
    evaluate,
    bind: async (name, onCall) => {
      bound.set(name, onCall);
      await call("Runtime.enable", {});
      await call("Runtime.addBinding", { name });
      return async () => {
        bound.delete(name);
        await call("Runtime.removeBinding", { name }).catch(() => undefined);
      };
    },
    open: () => socket.readyState === WebSocket.OPEN,
    control: async (label) => {
      const found = await evaluate(`(${CONTROL})(${JSON.stringify(label)})`);
      const control = controlOf(found);
      return control === undefined ? undefined : { ...control, checked: record(found).checked === true };
    },
    close: async () => {
      socket.close();
      await release();
    },
  };
}
