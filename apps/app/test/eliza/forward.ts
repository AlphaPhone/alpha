import { request as nodeRequest } from "node:http";
import type { Answering } from "../fakes/routes.ts";

/** One exchange a forwarded service answered: what was asked, what it said, and how long it took. Bodies are text, cut at `kept` characters. */
export interface Exchange {
  readonly at: number;
  readonly method: string;
  readonly path: string;
  readonly headers: Readonly<Record<string, string>>;
  readonly asked: string;
  status: number;
  answered: string;
  ms: number;
  ended: boolean;
}

const kept = 400_000;

function loopbackOrigin(origin: string): URL {
  const service = new URL(origin);
  if (service.protocol !== "http:" || service.hostname !== "127.0.0.1" || !service.port || service.username || service.password) {
    throw new Error("The lever forwards only to its loopback service");
  }
  return service;
}

/**
 * A fake plugin's service that is a real one on this machine: each request goes to the loopback `origin` under `token`,
 * as the phone's native code adds its credential, and its answer comes back as it is written, a stream included. When
 * `mail` is given, requests carrying the fake plugin's `Bearer mail-lease` marker are sent through the loopback mail
 * broker instead so MailAccess routes carry a fresh device lease. Each exchange is appended to `heard`, where one is
 * given, as it starts, and filled in as its answer arrives.
 * @throws {Error} where `origin` is not a loopback service
 */
export function forward(origin: string, token: string, heard?: Exchange[], mail?: { readonly origin: string; readonly token: string }): Answering {
  const service = loopbackOrigin(origin);
  const mailService = mail === undefined ? undefined : { url: loopbackOrigin(mail.origin), token: mail.token };
  return async (request) => {
    const { pathname, search } = new URL(request.url);
    const useMail = mailService !== undefined && request.headers.get("authorization") === "Bearer mail-lease";
    const target = new URL(useMail ? mailService.url.origin : service.origin);
    target.pathname = useMail ? `/cloud${pathname}` : pathname;
    target.search = search;
    const headers = new Headers(request.headers);
    const declared = Object.fromEntries([...headers].filter(([name]) => name.startsWith("x-eliza-") && name !== "x-eliza-device-key"));
    headers.set("authorization", `Bearer ${useMail ? mailService.token : token}`);
    headers.set("accept-encoding", "identity");
    headers.delete("host");
    headers.delete("transfer-encoding");
    headers.delete("content-length");
    const body = request.body === null ? undefined : Buffer.from(await request.arrayBuffer());
    if (body !== undefined) headers.set("content-length", String(body.byteLength));
    const exchange: Exchange = { at: Date.now(), method: request.method, path: `${pathname}${search}`, headers: declared, asked: body?.toString("utf8").slice(0, kept) ?? "", status: 0, answered: "", ms: 0, ended: false };
    heard?.push(exchange);
    const done = () => {
      exchange.ms = Date.now() - exchange.at;
      exchange.ended = true;
    };
    return new Promise<Response>((resolve, reject) => {
      const outgoing = nodeRequest(target, { method: request.method, headers: Object.fromEntries(headers), signal: request.signal }, (incoming) => {
        const status = incoming.statusCode ?? 502;
        exchange.status = status;
        const received = new Headers(Object.entries(incoming.headersDistinct).flatMap(([name, values]) => values?.map((value) => [name, value]) ?? []));
        if (request.method === "HEAD" || status === 204 || status === 205 || status === 304) {
          incoming.resume();
          done();
          return resolve(new Response(null, { status, headers: received }));
        }
        const decoder = new TextDecoder();
        const stream = new ReadableStream<Uint8Array>({
          start(controller) {
            incoming.on("data", (part: Buffer) => {
              if (exchange.answered.length < kept) exchange.answered += decoder.decode(part, { stream: true });
              controller.enqueue(new Uint8Array(part));
            });
            incoming.once("end", () => { done(); controller.close(); });
            incoming.once("error", (cause) => { done(); controller.error(cause); });
          },
          cancel() {
            done();
            incoming.destroy();
          },
        });
        resolve(new Response(stream, { status, headers: received }));
      });
      outgoing.once("error", (cause) => { done(); reject(cause); }).end(body);
    });
  };
}
