import { type Adb, ALPHA_PACKAGE, type ScreenPoint } from "./device-adb.ts";
import { count, list, record, text, texts } from "./device-data.ts";

/** A control of the page with where to touch it, in device pixels. */
export interface PageControl {
  readonly label: string;
  readonly at: ScreenPoint;
}

/** A button of a card; `sends` marks the one that would approve what the card proposes. */
export interface CardControl extends PageControl {
  readonly sends: boolean;
}

/** A review card or dialog that waits for the owner, shown after the prompt. */
export interface PageCard {
  readonly kind: "review" | "email-review" | "dialog";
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
  /** Talk's phase as its waveform shows it, empty while Talk is not shown. */
  readonly voice: string;
  /** The app the page draws by its own mark, or Home, whatever its heading says. */
  readonly drawn: string;
}

/** Alpha's page on the phone, read and typed into over the WebView's debugging socket. */
export interface Page {
  /** The page as it is now; the turn is the one `prompt` began after the messages `known`. */
  readonly look: (prompt: string, known: readonly string[]) => Promise<PageState>;
  /** Selects everything in the focused Ask Alpha field, so that one Delete empties it. */
  readonly selectField: () => Promise<void>;
  /** Types `text` into the focused field as the keyboard would commit it. */
  readonly insertText: (text: string) => Promise<void>;
  readonly close: () => Promise<void>;
}

const LOOK = String.raw`(prompt, known) => {
  const seen = (el) => {
    if (!el || el.closest("[inert],[hidden]")) return false;
    const r = el.getBoundingClientRect();
    return r.width > 0 && r.height > 0 && r.bottom > 0 && r.top < innerHeight && r.right > 0 && r.left < innerWidth;
  };
  const name = (el) => ((el.getAttribute("aria-label") || el.innerText || "").trim().split("\n")[0] || "").trim();
  const control = (el) => { const r = el.getBoundingClientRect(); return { label: name(el), x: (r.x + r.width / 2) * devicePixelRatio, y: (r.y + r.height / 2) * devicePixelRatio }; };
  const first = (...selectors) => selectors.map((selector) => [...document.querySelectorAll(selector)].find(seen)).find(Boolean);
  const sheet = document.querySelector('section[aria-label="Ask Alpha"]');
  const field = [...document.querySelectorAll('section[aria-label="Ask Alpha"] textarea[data-alpha-composer]')].find((el) => seen(el) && !el.disabled && !el.closest("[data-alpha-messages-composer]"));
  const submit = field && [...field.parentElement.querySelectorAll(':scope > button[aria-label="Send"]')].find((el) => seen(el) && !el.disabled
    && !["data-alpha-review-send", "data-alpha-bar-send", "data-alpha-draft-send"].some((attribute) => el.hasAttribute(attribute)));
  const opener = first('button[aria-label="Open conversation"]', '[aria-label="Assistant controls"] button[aria-label="Type"]', 'button[aria-label="Open Alpha"]');
  const log = document.querySelector('[role="log"][aria-label="Conversation"]');
  const rows = log ? [...log.querySelectorAll("[data-alpha-message-id]")] : [];
  const plain = (said) => said.trim().replace(/\s+/g, " ");
  const mine = rows.findLast((row) => row.querySelector('[aria-label="You"]') && plain(row.innerText) === plain(prompt) && !known.includes(row.dataset.alphaMessageId));
  const after = (el) => !log || !log.contains(el) || (mine !== undefined && Boolean(mine.compareDocumentPosition(el) & Node.DOCUMENT_POSITION_FOLLOWING));
  const waiting = '[data-alpha-review],[data-alpha-email-review],[role="dialog"],[role="alertdialog"]';
  const cards = [...document.querySelectorAll(waiting)].filter((el) => seen(el) && !el.parentElement.closest(waiting) && !(field && el.contains(field)) && !(sheet && el.contains(sheet)) && after(el)).map((el) => ({
    kind: el.hasAttribute("data-alpha-review") ? "review" : el.hasAttribute("data-alpha-email-review") ? "email-review" : "dialog",
    label: el.getAttribute("aria-label") || "",
    text: el.innerText.trim().slice(0, 800),
    controls: [...el.querySelectorAll('button,[role="button"]')].filter((button) => seen(button) && !button.disabled).map((button) => ({ ...control(button), sends: button.hasAttribute("data-alpha-review-send") })),
  })).filter((card) => card.kind === "dialog" || card.controls.length > 0);
  const outside = (el) => seen(el) && !(sheet && sheet.contains(el));
  const all = (selector) => [...document.querySelectorAll(selector)].filter(outside);
  const marks = { "data-alpha-camera-root": "Camera", "data-alpha-browser-page": "Browser", "data-alpha-phone-tab": "Phone", "data-alpha-messages-composer": "Messages", "data-alpha-telegram-list": "Telegram", "data-alpha-telegram-conversation": "Telegram", "data-alpha-telegram-auth": "Telegram" };
  const marked = [...new Set(Object.entries(marks).filter(([attribute]) => all("[" + attribute + "]").length > 0).map(([, view]) => view))];
  const home = document.querySelector("[data-alpha-home-layer]");
  const named = all("[data-alpha-view]")[0];
  const heading = all("h1")[0];
  const view = named ? named.dataset.alphaView || "" : home && !home.inert ? "Home" : heading ? name(heading) : marked[0] || "";
  const shown = [...new Set([
    ...all("[data-alpha-subview]").map((el) => el.dataset.alphaSubview),
    ...all('[role="tab"][aria-selected="true"],[aria-pressed="true"],[aria-current]:not([aria-current="false"]),h1,h2,section[aria-label]').map(name),
    ...marked,
  ])].filter((one) => one && one !== view).slice(0, 40);
  return {
    view, shown,
    detent: sheet ? sheet.dataset.alphaDetent || "" : "",
    field: field ? { ...control(field), value: field.value, focused: document.activeElement === field } : null,
    submit: submit ? control(submit) : null,
    opener: opener ? control(opener) : null,
    busy: Boolean(document.querySelector('button[aria-label="Stop reply"]')),
    messageIds: rows.map((row) => row.dataset.alphaMessageId),
    turn: mine ? { messageId: mine.dataset.alphaMessageId, replies: rows.slice(rows.indexOf(mine) + 1).filter((row) => !row.querySelector('[aria-label="You"]')).map((row) => row.innerText.trim()) } : null,
    cards,
    minimize: (() => { const button = first('button[aria-label="Minimize chat"]'); return button ? control(button) : null; })(),
    tiles: view === "Home" ? all("button").map(control).filter((tile) => tile.label !== "").slice(0, 60) : [],
    talk: (() => { const button = first('button[aria-label="Talk"]'); return button ? control(button) : null; })(),
    voice: [...document.querySelectorAll("[data-alpha-voice-animation]")].map((el) => el.dataset.phase || "").find(Boolean) || "",
    drawn: [...document.querySelectorAll("[data-alpha-view]")].filter((el) => !el.closest("[inert],[hidden]")).map((el) => el.dataset.alphaView || "").findLast(Boolean) || (home && !home.inert ? "Home" : view),
  };
}`;

function controlOf(value: unknown): PageControl | undefined {
  const { label, x, y } = record(value);
  return typeof x === "number" && typeof y === "number" ? { label: text(label), at: { x, y } } : undefined;
}

function cardOf(value: unknown): PageCard {
  const { kind, label, text: body, controls } = record(value);
  return {
    kind: kind === "review" || kind === "email-review" ? kind : "dialog",
    label: text(label),
    text: text(body),
    controls: list(controls).flatMap((one) => {
      const control = controlOf(one);
      return control ? [{ ...control, sends: record(one).sends === true }] : [];
    }),
  };
}

function stateOf(value: unknown): PageState {
  const seen = record(value);
  const field = controlOf(seen.field);
  const turn = record(seen.turn);
  return {
    view: text(seen.view),
    shown: texts(seen.shown),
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
    voice: text(seen.voice),
    drawn: text(seen.drawn),
  };
}

/** Whether a WebView page is Alpha's own launcher page, served from the app's local origin, rather than a site the Browser has open. */
function isAlphaPage(url: string): boolean {
  return /^https:\/\/localhost(\/|$)/.test(url);
}

/** Opens Alpha's page on the phone through the debugging socket its WebView offers on a userdebug build. */
export async function openPage(adb: Adb): Promise<Page> {
  const pid = (await adb.shell(`pidof ${ALPHA_PACKAGE}`)).trim().split(/\s+/)[0] ?? "";
  if (!/^\d+$/.test(pid)) throw new Error(`${ALPHA_PACKAGE} is not running on ${adb.serial}.`);
  const port = count(Number((await adb.host(["forward", "tcp:0", `localabstract:webview_devtools_remote_${pid}`])).trim()));
  if (port === 0) throw new Error("adb did not forward the WebView debugging socket; it needs a userdebug build or a debuggable app.");
  const targets: unknown = await (await fetch(`http://127.0.0.1:${String(port)}/json`)).json();
  const address = list(targets).map(record).filter((target) => target.type === "page" && isAlphaPage(text(target.url))).map((target) => text(target.webSocketDebuggerUrl)).find((url) => url !== "");
  if (address === undefined) throw new Error("Alpha's WebView lists no page to inspect.");
  const socket = new WebSocket(address);
  await new Promise<void>((resolve, reject) => {
    socket.addEventListener("open", () => resolve(), { once: true });
    socket.addEventListener("error", () => reject(new Error("The WebView debugging socket refused the connection.")), { once: true });
  });
  const waiting = new Map<number, { readonly resolve: (result: Readonly<Record<string, unknown>>) => void; readonly reject: (error: Error) => void }>();
  let sent = 0;
  socket.addEventListener("message", (event) => {
    const answer = record(JSON.parse(text(event.data)) as unknown);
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
    sent += 1;
    waiting.set(sent, { resolve, reject });
    socket.send(JSON.stringify({ id: sent, method, params }));
  });
  const evaluate = async (expression: string): Promise<unknown> => {
    const answer = await call("Runtime.evaluate", { expression, returnByValue: true });
    if (answer.exceptionDetails !== undefined) throw new Error(`The page threw: ${JSON.stringify(answer.exceptionDetails).slice(0, 400)}`);
    return record(answer.result).value;
  };
  return {
    look: async (prompt, known) => stateOf(await evaluate(`(${LOOK})(${JSON.stringify(prompt)}, ${JSON.stringify(known)})`)),
    selectField: async () => {
      await evaluate(`document.querySelector('section[aria-label="Ask Alpha"] textarea[data-alpha-composer]')?.select()`);
    },
    insertText: async (typed) => {
      await call("Input.insertText", { text: typed });
    },
    close: async () => {
      socket.close();
      await adb.host(["forward", "--remove", `tcp:${String(port)}`]).catch((failure: unknown) => {
        if (!String(failure).includes("not found")) throw failure;
      });
    },
  };
}
