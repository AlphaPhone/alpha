import fs from "node:fs";
import { request as nodeRequest } from "node:http";
import type { AgentAsked } from "@repo/eliza-harness";

export interface ServiceKey {
  readonly token: string;
  readonly accountId: string;
  readonly organizationId: string;
  readonly mailBroker?: { readonly url: string; readonly token: string };
}

/** What a run is told of the lever's services (`@repo/eliza-harness`, `QaServices`): where to ask for an agent, the local cloud, and the owner's device key. */
export interface Services {
  readonly control: string;
  readonly token: string;
  readonly cloud: { readonly local: string };
  readonly key: ServiceKey;
  readonly model: string;
  readonly modelLog: string;
}

/** One agent the services started for a chain of cases. */
export interface StartedAgent { readonly id: string; readonly origin: string; readonly token: string; readonly key?: ServiceKey }

/** One JSON exchange over node:http, which a page's own fetch never replaces. */
export function said<A>(url: string, init: { readonly method?: string; readonly token: string; readonly body?: unknown }): Promise<A> {
  return new Promise<A>((resolve, reject) => {
    const sent = init.body === undefined ? undefined : JSON.stringify(init.body);
    const outgoing = nodeRequest(url, {
      method: init.method ?? (sent === undefined ? "GET" : "POST"),
      headers: { authorization: `Bearer ${init.token}`, ...(sent === undefined ? {} : { "content-type": "application/json", "content-length": String(Buffer.byteLength(sent)) }) },
    }, (incoming) => {
      let text = "";
      incoming.setEncoding("utf8").on("data", (part: string) => { text += part; }).on("end", () => {
        const status = incoming.statusCode ?? 0;
        if (status < 200 || status >= 300) return reject(new Error(`${init.method ?? "GET"} ${url} answered ${status} ${text.slice(0, 400)}`));
        resolve((text === "" ? undefined : JSON.parse(text)) as A);
      });
    });
    outgoing.once("error", reject).end(sent);
  });
}

/** The services a run was told of in the file `file` names, with the calls a chain makes of them. */
export function servicesAt(file: string) {
  const told = JSON.parse(fs.readFileSync(file, "utf8")) as Services;
  return {
    ...told,
    agent: (asked?: AgentAsked) => said<StartedAgent>(`${told.control}/agents`, { token: told.token, body: asked ?? {} }),
    stop: (id: string) => said<unknown>(`${told.control}/agents/${id}`, { token: told.token, method: "DELETE" }),
    mailLease: (gmail: boolean) => said<{ readonly access: string }>(`${told.control}/mail-lease?gmail=${gmail}`, { token: told.token }).then(({ access }) => access),
  };
}
