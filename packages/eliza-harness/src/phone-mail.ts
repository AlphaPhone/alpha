import { randomBytes } from "node:crypto";
import http from "node:http";
import type { AddressInfo } from "node:net";

/** The phone's device lease for mail, as its native sign-in keeps it: rotated one refresh at a time, its access handed out until a minute before it ends. */
export interface MailLease { access(): Promise<string> }

interface LeasePair { readonly access: string; readonly accessExpiresIn: number; readonly refresh: string }

/**
 * The device lease that came with an owner's device key (`refresh`), held as `ElizaSignInPlugin.java` holds it: each
 * access asked for is the current one, and a new pair is taken from the cloud at `local` once the access is a minute
 * from its end, never two at once, so a spent refresh is never presented again.
 */
export function mailLease(local: string, refresh: string): MailLease {
  let held = { refresh, access: "", until: 0 };
  let rotating: Promise<string> | undefined;
  const rotate = async () => {
    const answer = await fetch(`${local}/api/v1/app-auth/mobile/lease`, { method: "POST", headers: { authorization: `Bearer ${held.refresh}` } });
    if (!answer.ok) throw new Error(`the cloud refused the mail lease: ${answer.status} ${(await answer.text()).slice(0, 200)}`);
    const pair = await answer.json() as LeasePair;
    held = { refresh: pair.refresh, access: pair.access, until: Date.now() + (pair.accessExpiresIn - 60) * 1000 };
    return pair.access;
  };
  return {
    access() {
      if (Date.now() < held.until) return Promise.resolve(held.access);
      rotating ??= rotate().finally(() => { rotating = undefined; });
      return rotating;
    },
  };
}

/** The phone's Gmail broker an agent launch is handed, by its address and bearer, and closed with the services. */
export interface MailBroker { readonly environment: Readonly<Record<string, string>>; stop(): Promise<void> }

const brokerPath = "/__owner-gmail";
const brokered = new Set(["/api/v1/eliza/google/accounts", "/api/v1/eliza/google/gmail/search"]);

/**
 * `GoogleBrokerHost.java` as an agent launch meets it: a loopback listener at `/__owner-gmail` that takes only a
 * bodiless GET under the launch's bearer for the owner's Gmail account list or search, sends it to the cloud at `local`
 * with the owner's device `lease`, and answers the cloud's status and body, or a refusal naming why nothing was read.
 */
export async function mailBroker(local: string, lease: MailLease): Promise<MailBroker> {
  const bearer = randomBytes(48).toString("base64url");
  const refusal = (outgoing: http.ServerResponse, status: number, reason: string) => void outgoing.writeHead(status, { "content-type": "application/json" }).end(JSON.stringify({ reason }));
  const server = http.createServer((incoming, outgoing) => void (async () => {
    const url = new URL(incoming.url ?? "/", "http://broker");
    const path = url.pathname.startsWith(`${brokerPath}/`) ? url.pathname.slice(brokerPath.length) : "";
    if (incoming.headers.authorization !== `Bearer ${bearer}`) return refusal(outgoing, 401, "not-authorized");
    if (incoming.method !== "GET" || incoming.headers.origin !== undefined || !brokered.has(path)) return refusal(outgoing, 403, "not-brokered");
    const access = await lease.access().catch(() => undefined);
    if (access === undefined) return refusal(outgoing, 401, "mail-lease-upgrade-required");
    const answer = await fetch(`${local}${path}${url.search}`, { headers: { authorization: `Bearer ${access}` } }).catch(() => undefined);
    if (answer === undefined) return refusal(outgoing, 502, "cloud-unreachable");
    outgoing.writeHead(answer.status, { "content-type": answer.headers.get("content-type") ?? "application/json" }).end(Buffer.from(await answer.arrayBuffer()));
  })().catch(() => refusal(outgoing, 502, "cloud-unreachable")));
  await new Promise<void>((done) => server.listen(0, "127.0.0.1", done));
  const port = (server.address() as AddressInfo).port;
  return {
    environment: { ELIZA_MANAGED_GMAIL_READ_BROKER: `http://127.0.0.1:${port}${brokerPath}`, ELIZA_MANAGED_GMAIL_READ_BROKER_TOKEN: bearer },
    stop: () => new Promise<void>((done) => { server.close(() => done()); server.closeAllConnections(); }),
  };
}
