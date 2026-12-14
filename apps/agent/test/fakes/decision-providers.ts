// spec/agent/index.md, "Story: Run Alpha's agent on the phone"
import { asRecord, bearerToken, createCannedMatcher, createEmulatorServer, sendJson } from "vibestack/emulate";

const CLEF_BASE = "/client/v4/accounts/acct-1/ai/run";
const JEV_PATH = "/v1/systemone";

/** One isolated loopback server per test. The two providers use different envelopes and image contracts. */
export async function startDecisionProviders() {
  const answers = createCannedMatcher<{ prompt: unknown; questions: Record<string, unknown> }, Record<string, unknown>>({
    name: "Alpha routing decisions",
    strict: true,
    rules: [
      {
        match: ({ prompt, questions }) => prompt === "Set a 5 minute timer" && asRecord(questions.route)?.type === "choice",
        respond: {
          answers: { route: { type: "choice", choice: "tools", probabilities: { tools: 0.94, chat: 0.06 }, confidence: 0.94 } },
          usage: { input_tokens: 420, output_tokens: 0 },
        },
      },
      {
        match: ({ prompt, questions }) => prompt === "Check screen" && asRecord(questions.urgent)?.type === "noul",
        respond: {
          answers: { urgent: { type: "noul", noul: 0.91 } },
          usage: { input_tokens: 310, output_tokens: 0 },
        },
      },
    ],
  });
  const server = await createEmulatorServer({
    createInitial: () => ({ accepted: 0 }),
    onRequest: (req, res, ctx) => {
      const body = asRecord(req.body);
      const model = body?.model;
      const jev = req.pathname === JEV_PATH;
      const clef = typeof model === "string" && /^clef-(2|flash|omni)$/.test(model) &&
        req.pathname === `${CLEF_BASE}/@cf/cloudflare/${model}`;
      if (!jev && !clef) return sendJson(res, 404, { error: "unknown endpoint" });
      if (req.method !== "POST") return sendJson(res, 405, { error: "expected POST" });
      if (bearerToken(req.headers) !== (jev ? "jev-key" : "cf-tok")) return sendJson(res, 401, { error: "unauthorized" });
      const questions = asRecord(body?.questions);
      if (req.headers["content-type"] !== "application/json" || !body || typeof model !== "string" ||
        !questions || Object.keys(questions).length !== 1) return sendJson(res, 400, { error: "invalid decision request" });
      const beta = req.headers["typesafe-danger-zone-images"];
      if (jev ? body.images !== undefined || beta !== (body.assets === undefined ? undefined : "true")
        : body.assets !== undefined || beta !== undefined) return sendJson(res, 400, { error: "invalid image request" });
      const result = { model, ...answers.match({ prompt: asRecord(body.state)?.prompt, questions }) };
      ctx.setState({ accepted: ctx.getState().accepted + 1 });
      sendJson(res, 200, jev ? result : { success: true, result, errors: [], messages: [] });
    },
  });
  function redirectFrom(origin: string): typeof fetch {
    return (input, init) => {
      const url = new URL(input instanceof Request ? input.url : input);
      if (url.origin !== origin) throw new Error("Unexpected decision provider origin");
      return fetch(`${server.origin}${url.pathname}${url.search}`, { ...init, redirect: "error" });
    };
  }
  return { ...server, redirectFrom, clefBase: server.origin + CLEF_BASE };
}
