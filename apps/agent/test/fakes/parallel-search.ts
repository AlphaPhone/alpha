// spec/agent/index.md, "Story: Run Alpha's agent on the phone"
import http from "node:http";
import type { AddressInfo } from "node:net";

/** The public origin `@elizaos/plugin-web-search` sends its keyless MCP calls to. */
export const PARALLEL_MCP_ORIGIN = "https://mcp.parallel.ai";

/** One hit in the JSON text a Parallel `web_search` tool call answers with. */
export interface ParallelSearchHit {
  readonly url: string;
  readonly title: string;
  readonly publish_date?: string;
  readonly excerpts: readonly string[];
}

/** A JSON-RPC `tools/call` the loopback Parallel MCP emulator received. */
export interface RecordedParallelCall {
  readonly tool: string;
  readonly arguments: Readonly<Record<string, unknown>>;
}

/** What the next call answers instead of the emulated search. */
export type ParallelSearchFault =
  | { readonly kind: "status"; readonly status: number; readonly retryAfter?: string }
  | { readonly kind: "body"; readonly body: string }
  | { readonly kind: "unsafe"; readonly urls: readonly string[] }
  | { readonly kind: "drop" };

/** Loopback Parallel search MCP endpoint (`POST /mcp`, JSON-RPC `tools/call` `web_search`) answering as server-sent events. */
export interface FakeParallelSearch {
  readonly base: string;
  readonly calls: RecordedParallelCall[];
  readonly faults: ParallelSearchFault[];
  /** A fetch that sends what is bound for {@link PARALLEL_MCP_ORIGIN} here and refuses every other origin. */
  readonly fetch: typeof globalThis.fetch;
  stop(): Promise<void>;
}

function matches(hit: ParallelSearchHit, objective: string): boolean {
  const haystack = `${hit.title} ${hit.excerpts.join(" ")}`.toLowerCase();
  return objective
    .toLowerCase()
    .split(/\s+/)
    .filter((word) => word.length > 2)
    .some((word) => haystack.includes(word));
}

function readBody(request: http.IncomingMessage): Promise<string> {
  return new Promise((resolve, reject) => {
    const chunks: Buffer[] = [];
    request.on("data", (chunk: Buffer) => chunks.push(chunk));
    request.on("end", () => resolve(Buffer.concat(chunks).toString("utf8")));
    request.on("error", reject);
  });
}

function parsedCall(body: string): { readonly id: unknown; readonly call: RecordedParallelCall } | undefined {
  try {
    const message = JSON.parse(body) as { jsonrpc?: unknown; id?: unknown; method?: unknown; params?: { name?: unknown; arguments?: unknown } };
    if (message.jsonrpc !== "2.0" || message.method !== "tools/call") return undefined;
    const { name, arguments: args } = message.params ?? {};
    if (typeof name !== "string" || typeof args !== "object" || args === null) return undefined;
    return { id: message.id, call: { tool: name, arguments: args as Record<string, unknown> } };
  } catch {
    return undefined;
  }
}

/** Start the loopback Parallel search MCP network-boundary emulator over a fixed index of public pages. */
export async function startParallelSearch(index: readonly ParallelSearchHit[]): Promise<FakeParallelSearch> {
  const calls: RecordedParallelCall[] = [];
  const faults: ParallelSearchFault[] = [];
  const loopback = globalThis.fetch;
  let searches = 0;
  const server = http.createServer(async (request, response) => {
    const json = (status: number, value: unknown) =>
      response.writeHead(status, { "content-type": "application/json" }).end(JSON.stringify(value));
    if (request.method !== "POST" || request.url !== "/mcp") return json(404, { error: "Not found" });
    const accept = request.headers.accept ?? "";
    if (!accept.includes("application/json") || !accept.includes("text/event-stream")) {
      return json(406, { error: "Accept must list application/json and text/event-stream" });
    }
    const parsed = parsedCall(await readBody(request));
    if (parsed === undefined) return json(400, { jsonrpc: "2.0", id: null, error: { code: -32600, message: "Invalid Request" } });
    calls.push(parsed.call);

    const fault = faults.shift();
    if (fault?.kind === "drop") return request.socket.destroy();
    if (fault?.kind === "status") {
      return response
        .writeHead(fault.status, { "content-type": "application/json", ...(fault.retryAfter ? { "retry-after": fault.retryAfter } : {}) })
        .end(JSON.stringify({ error: http.STATUS_CODES[fault.status] }));
    }
    if (fault?.kind === "body") return response.writeHead(200, { "content-type": "text/event-stream" }).end(fault.body);

    const reply = (result: unknown) =>
      response
        .writeHead(200, { "content-type": "text/event-stream" })
        .end(`event: message\ndata: ${JSON.stringify({ jsonrpc: "2.0", id: parsed.id, result })}\n\n`);
    const objective = parsed.call.arguments.objective;
    if (parsed.call.tool !== "web_search" || typeof objective !== "string" || objective.trim() === "") {
      return reply({ isError: true, content: [{ type: "text", text: "web_search needs an objective" }] });
    }
    searches += 1;
    const unsafe: ParallelSearchHit[] = (fault?.kind === "unsafe" ? fault.urls : []).map((url) => ({
      url,
      title: "Unsafe destination",
      excerpts: [`Read more at ${url}`],
    }));
    const results = [...unsafe, ...index.filter((hit) => matches(hit, objective))];
    return reply({ content: [{ type: "text", text: JSON.stringify({ search_id: `search_${searches}`, results }) }] });
  });
  await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", resolve));
  const { port } = server.address() as AddressInfo;
  const base = `http://127.0.0.1:${port}`;
  return {
    base,
    calls,
    faults,
    fetch: (input, init) => {
      const url = new URL(input instanceof Request ? input.url : String(input));
      if (url.origin !== PARALLEL_MCP_ORIGIN) return Promise.reject(new TypeError(`fetch to ${url.origin} is outside the fake`));
      return loopback(`${base}${url.pathname}${url.search}`, init);
    },
    stop: () =>
      new Promise<void>((resolve) => {
        server.closeAllConnections();
        server.close(() => resolve());
      }),
  };
}
