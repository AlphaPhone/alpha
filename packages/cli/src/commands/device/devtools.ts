import { type Adb, ALPHA_PACKAGE } from "../qa/device-adb.ts";
import { count, list, record, text } from "../qa/device-data.ts";

/** One event Alpha's page sent over its DevTools socket. */
export interface DevtoolsEvent {
  readonly method: string;
  readonly params: Readonly<Record<string, unknown>>;
}

/** Alpha's page on the phone, reached over the DevTools socket of its WebView. */
export interface Devtools {
  readonly call: (method: string, params?: Readonly<Record<string, unknown>>) => Promise<Readonly<Record<string, unknown>>>;
  readonly listen: (heard: (event: DevtoolsEvent) => void) => void;
  readonly close: () => Promise<void>;
}

/** The pid of Alpha's page process, or undefined when Alpha is not running. */
export async function alphaPid(adb: Adb): Promise<number | undefined> {
  const pid = Number((await adb.shell(`pidof ${ALPHA_PACKAGE} || true`)).trim().split(/\s+/)[0]);
  return Number.isInteger(pid) && pid > 0 ? pid : undefined;
}

/** Connects to the socket of Alpha's own page, served from `https://localhost` or, under `device serve`, a development server's `http://localhost:<port>`, among the targets on the forwarded `port`. */
async function connect(port: number): Promise<WebSocket> {
  const targets: unknown = await (await fetch(`http://127.0.0.1:${String(port)}/json`)).json();
  const address = list(targets).map(record).filter((target) => target.type === "page" && /^(https:\/\/localhost|http:\/\/localhost:\d+)(\/|$)/.test(text(target.url)))
    .map((target) => text(target.webSocketDebuggerUrl)).find((url) => url !== "");
  if (address === undefined) throw new Error("Alpha's WebView lists no page of its own to inspect.");
  const socket = new WebSocket(address);
  await new Promise<void>((resolve, reject) => {
    socket.addEventListener("open", () => resolve(), { once: true });
    socket.addEventListener("error", () => {
      socket.close();
      reject(new Error("The WebView DevTools socket refused the connection."));
    }, { once: true });
  });
  return socket;
}

/** Opens the DevTools socket of Alpha's own page, from the APK's `https://localhost` or a development server's `http://localhost:<port>`. */
export async function openDevtools(adb: Adb): Promise<Devtools> {
  const pid = await alphaPid(adb);
  if (pid === undefined) throw new Error(`${ALPHA_PACKAGE} is not running on ${adb.serial}.`);
  const socketName = `webview_devtools_remote_${String(pid)}`;
  if (!(await adb.shell(`grep -a '@${socketName}$' /proc/net/unix || true`)).includes(socketName)) {
    throw new Error(`Alpha's page is not open on ${adb.serial}: its process ${String(pid)} offers no WebView DevTools socket. Open Alpha, or install a debuggable build on a phone that is not userdebug.`);
  }
  const port = count(Number((await adb.host(["forward", "tcp:0", `localabstract:${socketName}`])).trim()));
  if (port === 0) throw new Error("adb did not forward the WebView DevTools socket: it needs a userdebug phone or a debuggable Alpha.");
  const unforward = () => adb.host(["forward", "--remove", `tcp:${String(port)}`]).then(() => undefined, () => undefined);
  const socket = await connect(port).catch(async (failure: unknown) => {
    await unforward();
    throw failure;
  });
  const waiting = new Map<number, { readonly resolve: (result: Readonly<Record<string, unknown>>) => void; readonly reject: (error: Error) => void }>();
  const listeners: ((event: DevtoolsEvent) => void)[] = [];
  let sent = 0;
  socket.addEventListener("message", (message) => {
    const answer = record(JSON.parse(text(message.data)) as unknown);
    if (typeof answer.method === "string") {
      for (const heard of listeners) heard({ method: answer.method, params: record(answer.params) });
      return;
    }
    const id = count(answer.id);
    const asked = waiting.get(id);
    if (asked === undefined) return;
    waiting.delete(id);
    if (answer.error === undefined) {
      asked.resolve(record(answer.result));
      return;
    }
    asked.reject(new Error(text(record(answer.error).message)));
  });
  socket.addEventListener("close", () => {
    const closed = new Error("The WebView DevTools socket closed.");
    for (const pending of waiting.values()) pending.reject(closed);
    waiting.clear();
    void unforward();
  });
  return {
    call: (method, params = {}) => new Promise((resolve, reject) => {
      sent += 1;
      waiting.set(sent, { resolve, reject });
      socket.send(JSON.stringify({ id: sent, method, params }));
    }),
    listen: (heard) => {
      listeners.push(heard);
    },
    close: async () => {
      socket.close();
      await unforward();
    },
  };
}

/** What a remote object of the page shows as text. */
export function shown(value: unknown): string {
  const object = record(value);
  if ("value" in object) return typeof object.value === "string" ? object.value : JSON.stringify(object.value);
  return text(object.unserializableValue) || text(object.description) || text(object.type);
}

/** The value `expression` comes to in the page, awaited when it is a promise. */
export async function evaluate(devtools: Devtools, expression: string): Promise<unknown> {
  const answer = await devtools.call("Runtime.evaluate", { expression, returnByValue: true, awaitPromise: true, replMode: true });
  const thrown = record(answer.exceptionDetails);
  if (answer.exceptionDetails !== undefined) throw new Error(`The page threw: ${shown(thrown.exception) || text(thrown.text)}`);
  return record(answer.result).value;
}
