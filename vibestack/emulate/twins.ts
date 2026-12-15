import { readBoundedBytes } from "./response.ts";

export interface WebsiteTwin {
  readonly id: string;
  readonly title: string;
  readonly path: string;
  readonly apiPath: string;
  readonly actions: readonly string[];
  readonly readOnly?: boolean;
  readonly search?: { readonly label: string; readonly field: string };
}

export interface WebsiteTwinCatalog {
  readonly version: 1;
  readonly sites: readonly WebsiteTwin[];
}

export interface WebsiteTwinTarget extends WebsiteTwin {
  readonly url: string;
  readonly stateUrl: string;
  readonly actionsUrl: string;
  readonly resetUrl: string;
}

export interface WebsiteTwinDiscovery extends WebsiteTwinCatalog {
  readonly origin: string;
  readonly run: string;
  readonly sites: readonly WebsiteTwinTarget[];
}

export interface WebsiteTwinOptions {
  readonly baseUrl?: string;
  readonly run?: string;
  readonly site?: string;
  readonly fetchImpl?: typeof fetch;
}

export const isWebsiteTwinName = (name: unknown): name is string =>
  typeof name === "string" && /^[a-zA-Z0-9_-]{1,64}$/.test(name);

function localPath(value: unknown, field: string): string {
  if (
    typeof value !== "string" || !value.startsWith("/") || value.startsWith("//")
    || /[\\?#%\s\p{Cc}]/u.test(value)
    || new URL(value, "http://127.0.0.1").pathname !== value
  ) {
    throw new Error(`Twin catalog ${field} must be an origin-relative path without a query or fragment`);
  }
  return value;
}

function searchControl(value: unknown, field: string): WebsiteTwin["search"] {
  if (value === undefined) return;
  if (
    !value || typeof value !== "object" || !("field" in value) || !isWebsiteTwinName(value.field)
    || !("label" in value) || typeof value.label !== "string" || !value.label.trim() || /[\p{Cc}\p{Cf}]/u.test(value.label)
  ) {
    throw new Error(`Twin catalog ${field}.search requires a field name and an accessible label`);
  }
  return { label: value.label, field: value.field };
}

export function parseWebsiteTwinCatalog(raw: unknown): WebsiteTwinCatalog {
  if (
    !raw || typeof raw !== "object" || !("version" in raw) || raw.version !== 1
    || !("sites" in raw) || !Array.isArray(raw.sites) || raw.sites.length === 0
  ) {
    throw new Error("Expected a version 1 twin catalog with a non-empty sites array");
  }
  const ids = new Set<string>();
  const sites = raw.sites.map((item: unknown, index: number): WebsiteTwin => {
    const field = `sites[${index}]`;
    if (!item || typeof item !== "object" || !("id" in item) || !isWebsiteTwinName(item.id) || ids.has(item.id)) {
      throw new Error(`Twin catalog ${field}.id must be a unique site name`);
    }
    ids.add(item.id);
    if (!("title" in item) || typeof item.title !== "string" || !item.title.trim() || /[\p{Cc}\p{Cf}]/u.test(item.title)) {
      throw new Error(`Twin catalog ${field}.title must be a non-empty label`);
    }
    if (
      !("actions" in item) || !Array.isArray(item.actions) || !item.actions.every(isWebsiteTwinName)
      || new Set(item.actions).size !== item.actions.length
    ) {
      throw new Error(`Twin catalog ${field}.actions must be a list of unique action names`);
    }
    const search = searchControl("search" in item ? item.search : undefined, field);
    const readOnly = "readOnly" in item ? item.readOnly : undefined;
    if (readOnly !== undefined && typeof readOnly !== "boolean") {
      throw new Error(`Twin catalog ${field}.readOnly must be a boolean`);
    }
    return {
      id: item.id,
      title: item.title,
      path: localPath("path" in item && item.path, `${field}.path`),
      apiPath: localPath("apiPath" in item && item.apiPath, `${field}.apiPath`),
      actions: item.actions,
      ...(readOnly === undefined ? {} : { readOnly }),
      ...(search && { search }),
    };
  });
  return { version: 1, sites };
}

function loopbackOrigin(baseUrl: string): string {
  const url = URL.parse(baseUrl);
  if (
    !url || !["http:", "https:"].includes(url.protocol)
    || !["127.0.0.1", "[::1]", "localhost"].includes(url.hostname)
    || url.username || url.password || url.href !== `${url.origin}/`
  ) {
    throw new Error("Expected a loopback HTTP(S) origin without credentials, path, query or fragment");
  }
  return url.origin;
}

export async function discoverWebsiteTwins(options: WebsiteTwinOptions = {}): Promise<WebsiteTwinDiscovery> {
  const configured = typeof process === "undefined" ? undefined : process.env?.VIBESTACK_TWINS_URL;
  const origin = loopbackOrigin(options.baseUrl ?? configured ?? "http://127.0.0.1:4319");
  const run = options.run ?? "default";
  if (!isWebsiteTwinName(run)) throw new Error("Twin run must contain 1–64 letters, digits, underscores or hyphens");
  if (options.site !== undefined && !isWebsiteTwinName(options.site)) throw new Error("Invalid twin site name");

  const url = `${origin}/api/catalog`;
  const response = await (options.fetchImpl ?? fetch)(url, {
    signal: AbortSignal.timeout(5000),
    ...(options.run === undefined ? {} : { headers: { "x-vibestack-namespace": run }, cache: "no-store" as const }),
    redirect: "error",
    credentials: "omit",
    referrerPolicy: "no-referrer",
  }).catch((cause: unknown) => {
    throw new Error(`Cannot load ${url}. Start the local twin server or set VIBESTACK_TWINS_URL.`, { cause });
  });
  if (!response.ok || response.headers.get("content-type")?.split(";")[0]?.trim().toLowerCase() !== "application/json") {
    await response.body?.cancel();
    throw new Error(`Expected JSON from ${url}, received HTTP ${response.status}`);
  }
  const content = await readBoundedBytes(response, 1024 * 1024);
  let raw: unknown;
  try {
    raw = JSON.parse(new TextDecoder().decode(content));
  } catch {
    throw new Error(`Invalid JSON from ${url}`);
  }
  const catalog = parseWebsiteTwinCatalog(raw);
  const sites = catalog.sites.filter((site) => options.site === undefined || site.id === options.site);
  if (sites.length === 0) throw new Error(`Unknown twin site "${options.site}"`);
  return {
    version: 1,
    origin,
    run,
    sites: sites.map((site) => {
      const api = origin + site.apiPath.replace(/\/$/, "");
      return {
        ...site,
        url: `${origin}${site.path}?run=${run}`,
        stateUrl: `${api}/state?run=${run}`,
        actionsUrl: `${api}/actions?run=${run}`,
        resetUrl: `${api}/reset?run=${run}`,
      };
    }),
  };
}
