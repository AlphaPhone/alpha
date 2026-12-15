import type { IncomingMessage, ServerResponse } from "node:http";
import {
  asRecord, createEmulatorServer, escapeHtml, sendBytes, sendHtml, sendJson, sendRedirect,
  type EmulatorOptions, type RunningEmulator,
} from "./server.ts";
import { isWebsiteTwinName, parseWebsiteTwinCatalog, type WebsiteTwin } from "./twins.ts";

export interface WebsiteTwinPage {
  readonly site: WebsiteTwin;
  readonly run: string;
  readonly url: string;
}

export interface WebsiteTwinServerConfig<S extends object> {
  readonly sites: readonly Pick<WebsiteTwin, "id" | "title" | "actions" | "search">[];
  readonly options?: Pick<EmulatorOptions, "port" | "maxBodyBytes" | "maxNamespaces" | "maxRequestLog">;
  readonly assets?: Readonly<Record<string, string | Uint8Array>>;
  readonly initial: (page: WebsiteTwinPage) => S;
  readonly render: (state: Readonly<S>, page: WebsiteTwinPage) => string;
  readonly apply: (
    state: Readonly<S>, action: string, fields: Readonly<Record<string, unknown>>, page: WebsiteTwinPage,
  ) => S | undefined;
}

function websiteRequest(req: IncomingMessage, res: ServerResponse): URL | undefined {
  const { host, origin, referer } = req.headers;
  const port = req.socket.localPort === 80 ? "" : `:${req.socket.localPort}`;
  if (host !== `127.0.0.1${port}` && host !== `localhost${port}`) return;
  const base = `http://${host}`;
  const url = URL.parse(req.url ?? "/", base);
  const source = req.headers["sec-fetch-site"];
  if (
    !url || url.origin !== base || !req.url?.startsWith("/") || req.url.startsWith("//")
    || (origin !== undefined && origin !== base)
    || (referer !== undefined && URL.parse(referer)?.origin !== base)
    || (source !== undefined && source !== "same-origin" && source !== "none")
    || (url.pathname.startsWith("/__control/") && (origin || referer || source))
  ) return;
  res.setHeader("cache-control", "no-store");
  res.setHeader("cross-origin-resource-policy", "same-origin");
  res.setHeader("referrer-policy", "same-origin");
  res.setHeader("x-content-type-options", "nosniff");
  res.setHeader("content-security-policy", [
    "default-src 'none'", "style-src 'self'", "img-src 'self'", "script-src 'self'", "connect-src 'self'",
    "form-action 'self'", "frame-ancestors 'none'", "base-uri 'none'",
  ].join("; "));
  return url;
}

function shell(title: string, body: string): string {
  return `<!doctype html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1"><title>${escapeHtml(title)}</title></head><body><header>Local simulation · Synthetic data only</header>${body}</body></html>`;
}

export async function createWebsiteTwinServer<S extends object>(
  config: WebsiteTwinServerConfig<S>,
): Promise<RunningEmulator<S>> {
  const catalog = parseWebsiteTwinCatalog({
    version: 1,
    sites: config.sites.map((site) => ({ ...site, path: `/sites/${site.id}/`, apiPath: `/api/${site.id}` })),
  });
  const byId = new Map(catalog.sites.map((site) => [site.id, site]));
  const defaultNamespace = `${catalog.sites[0]!.id}:default`;
  const routes = new Map<string, WebsiteTwin>();
  for (const site of catalog.sites) {
    routes.set(site.path, site);
    for (const suffix of ["/state", "/actions", "/reset"]) routes.set(site.apiPath + suffix, site);
  }
  const assets = new Map<string, { body: Uint8Array; contentType: string }>();
  const types = new Map([
    ["css", "text/css"], ["js", "text/javascript"], ["webp", "image/webp"], ["png", "image/png"], ["jpg", "image/jpeg"],
  ]);
  for (const [name, body] of Object.entries(config.assets ?? {})) {
    const extension = /^\/assets\/[a-zA-Z0-9_-][a-zA-Z0-9_.-]*\.([a-z]+)$/.exec(name)?.[1];
    const contentType = extension && types.get(extension);
    if (!contentType) throw new Error("Twin assets need an explicit filename under /assets/ with a supported type");
    assets.set(name, { body: typeof body === "string" ? Buffer.from(body) : body, contentType });
  }
  function pageFor(namespace: string): WebsiteTwinPage {
    const [id, run] = namespace.split(":");
    const site = byId.get(id);
    if (!site || !isWebsiteTwinName(run) || namespace !== `${id}:${run}`) throw new Error("Invalid twin namespace");
    return { site, run, url: `${site.path}?run=${run}` };
  }

  return createEmulatorServer({
    options: {
      port: config.options?.port,
      maxBodyBytes: config.options?.maxBodyBytes,
      maxNamespaces: config.options?.maxNamespaces,
      maxRequestLog: config.options?.maxRequestLog,
      host: "127.0.0.1",
      defaultNamespace,
    },
    createInitial: (namespace) => config.initial(pageFor(namespace)),
    scopeRequest(req, res) {
      const url = websiteRequest(req, res);
      if (!url) return false;
      const runs = url.searchParams.getAll("run");
      const run = runs[0] ?? "default";
      if (runs.length > 1 || !isWebsiteTwinName(run)) return false;
      if (url.pathname.startsWith("/__control/")) return { log: "metadata" };
      const site = routes.get(url.pathname);
      return { namespace: site ? `${site.id}:${run}` : defaultNamespace, log: "metadata" };
    },
    onRequest(req, res, ctx) {
      const headers = { "access-control-allow-origin": `http://${req.headers.host}` };
      const json = (status: number, data: unknown) => sendJson(res, status, data, headers);
      const path = req.pathname;
      if (req.method === "GET") {
        if (path === "/health") return json(200, { ok: true, version: 1 });
        if (path === "/api/catalog") return json(200, catalog);
        if (path === "/") {
          const links = catalog.sites.map((site) =>
            `<li><a href="${site.path}?run=${req.query.run ?? "default"}">${escapeHtml(site.title)}</a></li>`,
          );
          return sendHtml(res, 200, shell("Website twins", `<main><h1>Website twins</h1><ul>${links.join("")}</ul></main>`), headers);
        }
        const asset = assets.get(path);
        if (asset) return sendBytes(res, 200, asset.body, asset.contentType, headers);
      }
      const site = routes.get(path);
      if (!site) return json(404, { error: "unknown_route" });
      const page = pageFor(ctx.namespace);
      const html = path === site.path;
      const state = path === `${site.apiPath}/state`;
      const snapshot = () => json(200, { ...ctx.getState(), site: site.id, run: page.run });
      if (req.method === "GET" && state) return snapshot();
      if (req.method === "GET" && html) {
        const body = config.render(structuredClone(ctx.getState()), page);
        return sendHtml(res, 200, shell(site.title, body), headers);
      }
      if (req.method !== "POST" || state) return json(405, { error: "method_not_allowed" });
      const contentType = req.headers["content-type"]?.split(";")[0]?.trim().toLowerCase();
      if (contentType !== (html ? "application/x-www-form-urlencoded" : "application/json")) {
        return json(415, { error: "unsupported_media_type" });
      }
      const fields = asRecord(req.body);
      if (!fields) return json(400, { error: "invalid_fields" });
      if (path === `${site.apiPath}/reset`) {
        ctx.reset();
        return snapshot();
      }
      const { action, operation, ...input } = fields;
      if (html) {
        const form = new URLSearchParams(req.rawBody);
        if (form.getAll("operation").length + form.getAll("action").length !== 1) {
          return json(400, { error: "expected_one_operation" });
        }
      } else if (operation !== undefined) {
        return json(400, { error: "expected_json_action" });
      }
      const name = operation ?? action;
      if (typeof name !== "string" || !site.actions.includes(name)) return json(400, { error: "unknown_action" });
      const next = config.apply(structuredClone(ctx.getState()), name, input, page);
      if (next === undefined) return json(409, { error: "action_refused" });
      ctx.setState(next);
      if (html) return sendRedirect(res, page.url, headers, 303);
      return snapshot();
    },
  });
}
