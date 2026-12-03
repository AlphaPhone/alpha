// spec/agent/index.md, "Story: Run Alpha's agent on the phone"
import { randomUUID } from "node:crypto";
import { type AgentAction, type AgentProvider, type AgentRoute, asRecord, readBoolean, readNumber, readString } from "./types.ts";

/** Action name exposed to the model for unified Safari and Photo Graph memory lookup. */
export const MEMORY_GRAPH_ACTION_NAME = "MEMORY_GRAPH";

/** Action name exposed to the model for Safari active-tab inspection and owner-approved action proposals. */
export const SAFARI_COPILOT_ACTION_NAME = "SAFARI_COPILOT";

/** One unified Safari or Photo Graph memory record held in the resident agent store. */
export interface AlphaMemoryRecord {
  readonly id: string;
  readonly source: "safariPage" | "screenshot" | "photo";
  readonly kind: "place" | "receipt" | "recipe" | "ticket" | "product" | "article" | "note";
  readonly title: string;
  readonly summary: string;
  readonly url: string | null;
  readonly placeName: string | null;
  readonly merchant: string | null;
  readonly amountText: string | null;
  readonly deadlineAt: string | null;
  readonly capturedAt: string;
}

/** Snapshot of the active Safari tab synced from the phone when non-sensitive. */
export interface AlphaSafariActiveTab {
  readonly url: string;
  readonly domain: string;
  readonly title: string;
  readonly text: string;
  readonly sensitive: boolean;
  readonly capturedAt: string;
}

/** Pending or owner-reviewed Safari action proposal tracked by the resident agent. */
export interface AlphaSafariActionProposal {
  readonly id: string;
  readonly kind: "navigate" | "click" | "type" | "submit" | "scroll" | "extract";
  readonly targetDomain: string;
  readonly reason: string;
  readonly url: string | null;
  readonly selector: string | null;
  readonly value: string | null;
  readonly status: "pending_owner_approval" | "approved" | "declined";
  readonly createdAt: string;
}

const sensitiveDomainTokens = [
  "bank", "chase", "wellsfargo", "bofa", "bankofamerica", "citi", "capitalone", "amex",
  "paypal", "venmo", "stripe", "coinbase", "schwab", "fidelity", "vanguard",
  "1password", "bitwarden", "accounts.google", "login.microsoftonline", "appleid.apple", "okta", "auth0",
] as const;

const validSources = new Set<AlphaMemoryRecord["source"]>(["safariPage", "screenshot", "photo"]);
const validKinds = new Set<AlphaMemoryRecord["kind"]>(["place", "receipt", "recipe", "ticket", "product", "article", "note"]);
const validActionKinds = new Set<AlphaSafariActionProposal["kind"]>(["navigate", "click", "type", "submit", "scroll", "extract"]);

function domainOf(rawUrl: string | null): string {
  if (rawUrl === null) return "";
  try {
    return new URL(rawUrl).hostname.toLowerCase();
  } catch {
    return "";
  }
}

/** Whether a domain or URL matches the privacy blocklist that may never be captured or acted upon. */
export function isSensitiveSafariDomain(raw: string): boolean {
  const normalized = raw.trim().toLowerCase();
  if (normalized === "") return false;
  const host = normalized.includes("://") ? domainOf(normalized) : normalized;
  return sensitiveDomainTokens.some((token) => host.includes(token));
}

function normalizeRecord(raw: unknown): AlphaMemoryRecord | undefined {
  const rec = asRecord(raw);
  const title = readString(rec, "title");
  if (title === undefined) return undefined;
  const sourceRaw = readString(rec, "source") ?? "screenshot";
  const source: AlphaMemoryRecord["source"] = validSources.has(sourceRaw as AlphaMemoryRecord["source"])
    ? (sourceRaw as AlphaMemoryRecord["source"])
    : "screenshot";
  const kindRaw = readString(rec, "kind") ?? "note";
  const kind: AlphaMemoryRecord["kind"] = validKinds.has(kindRaw as AlphaMemoryRecord["kind"])
    ? (kindRaw as AlphaMemoryRecord["kind"])
    : "note";
  const url = readString(rec, "url") ?? null;
  if (source === "safariPage" && url !== null && isSensitiveSafariDomain(url)) return undefined;
  return {
    id: readString(rec, "id") ?? randomUUID(),
    source,
    kind,
    title,
    summary: readString(rec, "summary") ?? title,
    url,
    placeName: readString(rec, "placeName") ?? null,
    merchant: readString(rec, "merchant") ?? null,
    amountText: readString(rec, "amountText") ?? null,
    deadlineAt: readString(rec, "deadlineAt") ?? null,
    capturedAt: readString(rec, "capturedAt") ?? new Date().toISOString(),
  };
}

/** In-memory coordinator for unified Safari and Photo Graph records, active tab context, and owner-approved Safari proposals. */
export class AlphaMemoryGraphCoordinator {
  private readonly records = new Map<string, AlphaMemoryRecord>();
  private readonly proposals = new Map<string, AlphaSafariActionProposal>();
  private activeTab: AlphaSafariActiveTab | undefined;

  upsertRecords(incoming: readonly unknown[]): number {
    let added = 0;
    for (const raw of incoming) {
      const normalized = normalizeRecord(raw);
      if (normalized === undefined) continue;
      if (!this.records.has(normalized.id)) added += 1;
      this.records.set(normalized.id, normalized);
    }
    return added;
  }

  setActiveTab(raw: unknown): AlphaSafariActiveTab | undefined {
    const rec = asRecord(raw);
    const url = readString(rec, "url");
    if (url === undefined) {
      this.activeTab = undefined;
      return undefined;
    }
    const domain = domainOf(url);
    const sensitive = readBoolean(rec, "sensitive") === true || isSensitiveSafariDomain(url);
    if (sensitive) {
      this.activeTab = { url, domain, title: "Protected page", text: "", sensitive: true, capturedAt: new Date().toISOString() };
      return this.activeTab;
    }
    this.activeTab = {
      url,
      domain,
      title: readString(rec, "title") ?? domain,
      text: (readString(rec, "text") ?? "").slice(0, 6000),
      sensitive: false,
      capturedAt: readString(rec, "capturedAt") ?? new Date().toISOString(),
    };
    return this.activeTab;
  }

  getActiveTab(): AlphaSafariActiveTab | undefined {
    return this.activeTab;
  }

  search(options: { readonly query?: string; readonly source?: string; readonly kind?: string; readonly limit?: number } = {}): readonly AlphaMemoryRecord[] {
    const tokens = (options.query ?? "").trim().toLowerCase().split(/\s+/).filter((token) => token.length > 0);
    const limit = Math.max(1, Math.min(100, options.limit ?? 30));
    const list = [...this.records.values()].filter((record) => {
      if (options.source !== undefined && options.source !== "" && record.source !== options.source) return false;
      if (options.kind !== undefined && options.kind !== "" && record.kind !== options.kind) return false;
      if (tokens.length === 0) return true;
      const haystack = `${record.title} ${record.summary} ${record.placeName ?? ""} ${record.merchant ?? ""} ${record.url ?? ""}`.toLowerCase();
      return tokens.every((token) => haystack.includes(token));
    });
    return list.sort((a, b) => b.capturedAt.localeCompare(a.capturedAt)).slice(0, limit);
  }

  savedPlaces(): readonly AlphaMemoryRecord[] {
    return this.search({ kind: "place", limit: 20 });
  }

  upcomingDeadlines(): readonly AlphaMemoryRecord[] {
    return [...this.records.values()]
      .filter((record) => record.deadlineAt !== null && record.deadlineAt !== "")
      .sort((a, b) => (a.deadlineAt ?? "").localeCompare(b.deadlineAt ?? ""));
  }

  proposeSafariAction(input: {
    readonly kind: AlphaSafariActionProposal["kind"];
    readonly targetDomain: string;
    readonly reason: string;
    readonly url?: string | null;
    readonly selector?: string | null;
    readonly value?: string | null;
  }): { readonly ok: true; readonly proposal: AlphaSafariActionProposal } | { readonly ok: false; readonly reason: string } {
    const domain = input.targetDomain.trim().toLowerCase();
    if (domain === "" || isSensitiveSafariDomain(domain) || (input.url !== undefined && input.url !== null && isSensitiveSafariDomain(input.url))) {
      return { ok: false, reason: "Sensitive banking, payment, or authentication domains cannot be automated." };
    }
    const proposal: AlphaSafariActionProposal = {
      id: randomUUID(),
      kind: input.kind,
      targetDomain: domain,
      reason: input.reason.trim() || `Run ${input.kind} in Safari`,
      url: input.url ?? null,
      selector: input.selector ?? null,
      value: input.value ?? null,
      status: "pending_owner_approval",
      createdAt: new Date().toISOString(),
    };
    this.proposals.set(proposal.id, proposal);
    return { ok: true, proposal };
  }

  decideSafariAction(id: string, approved: boolean): AlphaSafariActionProposal | undefined {
    const existing = this.proposals.get(id);
    if (existing === undefined || existing.status !== "pending_owner_approval") return undefined;
    const updated: AlphaSafariActionProposal = {
      ...existing,
      status: approved ? "approved" : "declined",
    };
    this.proposals.set(id, updated);
    return updated;
  }

  listProposals(): readonly AlphaSafariActionProposal[] {
    return [...this.proposals.values()].sort((a, b) => b.createdAt.localeCompare(a.createdAt));
  }
}

/** Alpha unified memory and Safari Co-Pilot actions (`MEMORY_GRAPH`, `SAFARI_COPILOT`). */
export function memoryGraphActions(coordinator: AlphaMemoryGraphCoordinator): readonly AgentAction[] {
  const memoryGraphAction: AgentAction = {
    name: MEMORY_GRAPH_ACTION_NAME,
    description: "Search the owner's unified on-device Safari and Photo Graph memory for saved places, receipts, recipes, tickets, and upcoming return deadlines.",
    similes: ["SEARCH_PHOTO_GRAPH", "SEARCH_SAFARI_MEMORY", "LIST_SAVED_PLACES", "LIST_RETURN_DEADLINES"],
    validate: () => Promise.resolve(true),
    handler: async (_runtime, message, _state, options, callback) => {
      const params = asRecord(asRecord(options).parameters ?? options);
      const mode = readString(params, "mode") ?? "search";
      const query = readString(params, "query") ?? readString(asRecord(message.content), "text") ?? "";
      const source = readString(params, "source");
      const limit = readNumber(params, "limit") ?? 10;
      const items = mode === "places"
        ? coordinator.savedPlaces()
        : mode === "deadlines"
          ? coordinator.upcomingDeadlines()
          : coordinator.search({ query, source, limit });
      const text = items.length === 0
        ? "No matching Safari or Photo Graph memories were found."
        : items.map((item) => {
          const extras = [item.amountText, item.deadlineAt === null ? null : `due ${item.deadlineAt}`].filter((x): x is string => x !== null && x !== "").join(" · ");
          return `- ${item.title} (${item.kind}): ${item.summary}${extras === "" ? "" : ` [${extras}]`}`;
        }).join("\n");
      if (callback !== undefined) await callback({ text });
      return { success: true, text, data: { count: items.length, records: items } };
    },
  };

  const safariCopilotAction: AgentAction = {
    name: SAFARI_COPILOT_ACTION_NAME,
    description: "Inspect the owner's active non-sensitive Safari tab or propose a Safari action that waits for explicit owner approval before executing.",
    similes: ["ANALYZE_SAFARI_TAB", "PROPOSE_SAFARI_ACTION", "CHECK_SAFARI_FEES"],
    validate: () => Promise.resolve(true),
    handler: async (_runtime, _message, _state, options, callback) => {
      const params = asRecord(asRecord(options).parameters ?? options);
      const mode = readString(params, "mode") ?? "inspect";
      if (mode === "propose") {
        const kindRaw = readString(params, "kind") ?? "extract";
        const kind: AlphaSafariActionProposal["kind"] = validActionKinds.has(kindRaw as AlphaSafariActionProposal["kind"])
          ? (kindRaw as AlphaSafariActionProposal["kind"])
          : "extract";
        const active = coordinator.getActiveTab();
        const targetDomain = readString(params, "targetDomain") ?? active?.domain ?? "";
        const reason = readString(params, "reason") ?? `Run ${kind} on ${targetDomain}`;
        const result = coordinator.proposeSafariAction({
          kind,
          targetDomain,
          reason,
          url: readString(params, "url") ?? active?.url ?? null,
          selector: readString(params, "selector") ?? null,
          value: readString(params, "value") ?? null,
        });
        if (!result.ok) {
          if (callback !== undefined) await callback({ text: result.reason });
          return { success: false, text: result.reason, data: { refused: true } };
        }
        const text = `Proposed Safari action (${result.proposal.kind} on ${result.proposal.targetDomain}) waiting for your explicit approval.`;
        if (callback !== undefined) await callback({ text });
        return { success: true, text, data: { proposal: result.proposal, requiresOwnerApproval: true } };
      }
      const tab = coordinator.getActiveTab();
      if (tab === undefined) {
        const text = "No active Safari tab has been shared with Alpha yet.";
        if (callback !== undefined) await callback({ text });
        return { success: true, text, data: { activeTab: null } };
      }
      if (tab.sensitive) {
        const text = "The active Safari tab is on a protected domain and cannot be read or automated.";
        if (callback !== undefined) await callback({ text });
        return { success: false, text, data: { sensitive: true } };
      }
      const text = `Active Safari tab: ${tab.title} (${tab.url})\n${tab.text.slice(0, 600)}`;
      if (callback !== undefined) await callback({ text });
      return { success: true, text, data: { activeTab: tab } };
    },
  };

  return [memoryGraphAction, safariCopilotAction];
}

/** Provider injecting unified Safari active-tab, saved places, and upcoming return deadlines into Ask Alpha turns. */
export function memoryGraphProvider(coordinator: AlphaMemoryGraphCoordinator): AgentProvider {
  return {
    name: "MEMORY_GRAPH_CONTEXT",
    description: "Unified on-device Safari Co-Pilot and Photo Graph summary (active non-sensitive tab, saved places, and upcoming deadlines).",
    get: () => {
      const tab = coordinator.getActiveTab();
      const places = coordinator.savedPlaces().slice(0, 5);
      const deadlines = coordinator.upcomingDeadlines().slice(0, 5);
      const lines: string[] = [];
      if (tab !== undefined && !tab.sensitive) {
        lines.push(`Active Safari tab: ${tab.title} (${tab.domain})`);
      }
      if (places.length > 0) {
        lines.push(`Saved places: ${places.map((p) => p.title).join(", ")}`);
      }
      if (deadlines.length > 0) {
        lines.push(`Upcoming deadlines: ${deadlines.map((d) => `${d.title} (${d.deadlineAt ?? ""})`).join(", ")}`);
      }
      return Promise.resolve({
        text: lines.join("\n"),
        data: {
          activeTab: tab === undefined || tab.sensitive ? null : { title: tab.title, url: tab.url, domain: tab.domain },
          placesCount: places.length,
          deadlinesCount: deadlines.length,
        },
      });
    },
  };
}

/** HTTP routes for syncing and querying unified Safari and Photo Graph memory on the resident agent; the page's host route list does not admit them. */
export function memoryGraphRoutes(coordinator: AlphaMemoryGraphCoordinator): readonly AgentRoute[] {
  return [
    {
      method: "GET",
      path: "/api/alpha/memory/search",
      handler: ({ query }) => {
        const q = (query.get("q") ?? query.get("query") ?? "").trim();
        const source = query.get("source")?.trim() || undefined;
        const kind = query.get("kind")?.trim() || undefined;
        const limitRaw = query.get("limit")?.trim();
        const parsedLimit = limitRaw === undefined || limitRaw === "" ? 30 : Number.parseInt(limitRaw, 10);
        const records = coordinator.search({
          query: q,
          source,
          kind,
          limit: Number.isFinite(parsedLimit) ? parsedLimit : 30,
        });
        return Promise.resolve({
          status: 200,
          body: {
            records,
            activeTab: coordinator.getActiveTab() ?? null,
            proposals: coordinator.listProposals(),
          },
        });
      },
    },
    {
      method: "POST",
      path: "/api/alpha/memory/records",
      maxBodyBytes: 65536,
      handler: ({ body }) => {
        const rec = asRecord(body);
        const incoming = Array.isArray(rec.records) ? rec.records : [];
        const added = coordinator.upsertRecords(incoming);
        if ("activeTab" in rec) {
          coordinator.setActiveTab(rec.activeTab);
        }
        return Promise.resolve({
          status: 200,
          body: { ok: true, added, total: coordinator.search({ limit: 100 }).length },
        });
      },
    },
    {
      method: "POST",
      path: "/api/alpha/memory/safari-action",
      maxBodyBytes: 4096,
      handler: ({ body }) => {
        const rec = asRecord(body);
        const decisionId = readString(rec, "decisionId");
        if (decisionId !== undefined) {
          const approved = readBoolean(rec, "approved") === true;
          const updated = coordinator.decideSafariAction(decisionId, approved);
          if (updated === undefined) {
            return Promise.resolve({ status: 404, body: { ok: false, error: "proposal_not_found" } });
          }
          return Promise.resolve({ status: 200, body: { ok: true, proposal: updated } });
        }
        const kindRaw = readString(rec, "kind") ?? "extract";
        const kind: AlphaSafariActionProposal["kind"] = validActionKinds.has(kindRaw as AlphaSafariActionProposal["kind"])
          ? (kindRaw as AlphaSafariActionProposal["kind"])
          : "extract";
        const targetDomain = readString(rec, "targetDomain") ?? coordinator.getActiveTab()?.domain ?? "";
        const reason = readString(rec, "reason") ?? `Run ${kind} on ${targetDomain}`;
        const result = coordinator.proposeSafariAction({
          kind,
          targetDomain,
          reason,
          url: readString(rec, "url") ?? null,
          selector: readString(rec, "selector") ?? null,
          value: readString(rec, "value") ?? null,
        });
        if (!result.ok) {
          return Promise.resolve({ status: 403, body: { ok: false, error: "sensitive_domain", reason: result.reason } });
        }
        return Promise.resolve({ status: 201, body: { ok: true, proposal: result.proposal } });
      },
    },
  ];
}
