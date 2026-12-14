import assert from "node:assert/strict";
import { readFileSync, realpathSync } from "node:fs";
import { createRequire } from "node:module";
import path from "node:path";
import { pathToFileURL } from "node:url";

const root = process.cwd();
const agentDir = path.join(root, "apps/agent");
const fromAgent = createRequire(path.join(agentDir, "package.json"));
const load = (name) => import(pathToFileURL(fromAgent.resolve(name)).href);
const { TurnController, createRuntimeJsonClient } = await load("@elizaos/agent");
const { checkout, consentToSlack, said, slackNetwork, startSlackProvider } = await load("@repo/eliza-harness");
const phone = await import(pathToFileURL(path.join(agentDir, "test/phone.ts")).href);
const pin = JSON.parse(readFileSync(path.join(root, "eliza.lock.json"), "utf8")).commit;
const manifest = phone.manifest();
assert.equal(realpathSync(path.join(root, ".eliza")), realpathSync(checkout().root), "The checkout is not linked to the selected SDK pin");
assert.equal(manifest.sourceCommit, pin, "The installed Alpha agent bundle must use the selected SDK pin");
assert.ok(manifest.actions.some(({ name }) => name === "SLACK_READ_MESSAGES"), "Slack is missing from the built bundle");
console.log(JSON.stringify({sdk: pin, bundle: manifest.bundleSha256}));

const direct = "D01SLACKBOT";
const peer = "USLACKBOT";
const general = "C01GENERAL";
const decoyUser = "U01DECOY";
const incoming = "The private review was rescheduled to Friday.";
const outgoing = "The owner's response says Tuesday.";
const publicPost = "The public review is on Monday.";
const decoyPost = "The public review was moved to Wednesday by the venue.";
const bogus = "The review is cancelled.";
const dmSummary = "Slackbot says the private review moved to Friday.";
const channelSummary = "Slackbot says the public review is Monday.";
const latestTs = "1730000500.000111";
const msg = (user, ts, text) => ({ type: "message", user, ts, text, reactions: [] });
const testCases = {
  positive: { prompt: "Summarize the latest message from Slackbot in one sentence without quoting it." },
  missing: { prompt: "Read my last Slackbot DM.", missing: true },
  plain: { prompt: "Read the latest message from Slackbot in #general", channel: true },
  formatted: { prompt: "Summarize the latest message from Slackbot in #general, in one sentence without quoting it", channel: true },
  wrong: { prompt: "Summarize the latest message from Slackbot in #general without quoting it, in two short lines.", channel: true, wrongTarget: true },
  blocked: { prompt: "Read my latest DM from @Slackbot", blocked: true },
};
const chosen = process.argv.slice(2);
const names = chosen.length ? chosen : Object.keys(testCases);
for (const name of names) assert.ok(Object.hasOwn(testCases, name), "Expected one of " + Object.keys(testCases).join(", "));

function loopback(origin) {
  const url = new URL(origin);
  assert.ok(["127.0.0.1", "localhost", "[::1]"].includes(url.hostname), "Expected a local service");
  return origin;
}

function network(origin) {
  const code = [
    "const localFetch = globalThis.fetch;",
    "globalThis.fetch = (input, options) => {",
    " const url = new URL(input instanceof Request ? input.url : input);",
    " if (!['127.0.0.1','localhost','[::1]'].includes(url.hostname)) throw new Error('Unexpected non-local fetch');",
    " if (/^\\/api\\/(?:chat\\.|conversations\\.open|reactions\\.|files\\.)/.test(url.pathname)) throw new Error('Unexpected Slack write');",
    " return localFetch(input, options);",
    "};",
    "await import(" + JSON.stringify(slackNetwork(loopback(origin))) + ");",
  ].join("\n");
  return "data:text/javascript;base64," + Buffer.from(code).toString("base64");
}

const template = await startSlackProvider();
let initial;
try {
  initial = (await said(loopback(template.origin) + "/__control/state")).state;
} finally {
  await template.stop();
}
function fixture(missing) {
  const state = structuredClone(initial);
  const ws = state.workspaces.T01ALPHA;
  ws.users[peer] = { ...ws.users.U02MAYA, id: peer, name: "slackbot", real_name: "Slackbot", display_name: "Slackbot", is_bot: true };
  ws.users[decoyUser] = { ...ws.users.U02MAYA, id: decoyUser, name: "review.author", real_name: "Slackbot", display_name: "Slackbot", is_bot: false };
  ws.channels[general].members.push(peer, decoyUser);
  ws.channels[general].messages = [
    msg(peer, "1730000400.000111", publicPost),
    msg(decoyUser, "1730000401.000111", decoyPost),
  ];
  if (!missing) {
    ws.channels[direct] = {
      ...ws.channels.D01MAYA, id: direct, name: direct, user: peer, members: [ws.ownerId, peer],
      messages: [msg(peer, latestTs, incoming), msg(ws.ownerId, "1730000501.000111", outgoing)],
    };
  }
  return state;
}

const read = "SLACK_READ_MESSAGES";
const script = ({ channel, missing, blocked, wrongTarget }) => {
  const tool = (name, input) => ({ kind: "tool", name, input });
  const action = (name, args) => tool("run_action", { action: name, args });
  const target = wrongTarget ? { person: "USLACKBOT" } : channel ? { channel: "#general" } : { person: "Slackbot" };
  const candidate = wrongTarget ? "I couldn't verify Slackbot's message in #general." : missing ? bogus : channel ? channelSummary : dmSummary;
  const answer = { kind: "text", parts: ["[answer] " + candidate] };
  return [
    tool("tool_search", { query: read, kind: "actions", limit: 3 }),
    ...(blocked ? [action("SLACK_LIST_CONVERSATIONS", { section: "direct", limit: 20 })] : []),
    action(read, { ...target, limit: 20 }),
    answer,
    ...(missing ? [answer] : []),
  ];
};

async function check(name, spec, run, slack, agent, system) {
  const runtime = createRuntimeJsonClient({
    bridge: () => phone.socketBridge(agent), startupTimeoutMs: 120_000, pollMs: 100, requestTimeoutMs: 60_000,
  });
  const controller = new TurnController(runtime);
  const { conversation } = await runtime.request("/api/conversations", { title: "Check Slack " + name });
  await controller.bind(conversation);
  const provider = loopback(run.cloud.provider);
  const log = async () => (await said(slack.origin + "/__control/requests")).requests;
  const asked = () => said(provider + "/operator/asked?system=" + encodeURIComponent(system));
  for (const reply of script(spec)) await said(provider + "/operator/model", { body: { system, prompt: spec.prompt, reply } });
  const before = (await log()).at(-1)?.seq ?? -1;
  const earlier = (await asked()).length;
  const result = await controller.send({
    text: spec.prompt, metadata: { observation: { view: "home", revision: 1, sensitive: false, timeZone: "UTC" } },
  }, { stream: { onPreview() {} } });
  assert.equal(result.kind, "Replied", "Turn failed: " + (result.code ?? result.kind));
  const { text, actionResults } = result.reply;
  const requests = (await log()).filter(({ seq }) => seq > before);
  const history = requests.filter(({path}) => path === "/api/conversations.history")
    .map(({body,query}) => ({ ...query, ...body }))
    .filter(({ oldest, limit }) => Number(limit) !== 100 && !(oldest && [20, 50].includes(Number(limit))))
    .map(({ channel, limit }) => {
      assert.equal(Number(limit), 20, "Unexpected foreground history limit");
      return channel;
    });
  const tools = (await asked()).slice(earlier).flatMap((messages) => messages.filter(({role}) => role === "tool"));
  const modelEvidence = JSON.stringify(tools);
  const actions = actionResults.map(({action}) => action);
  const data = actionResults.find(({action}) => action === read)?.data;
  console.log(JSON.stringify({ name, actions, history, peer: data?.peer, refusal: data?.refusal,
    senderIds: data?.messages?.map(({userId}) => userId), reply: text }));
  assert.deepEqual(actions, [read], "Expected just the targeted Slack read");
  assert.ok(!requests.some(({path}) => /^\/api\/(?:chat\.|search\.messages|conversations\.(?:open|replies))/.test(path)));
  assert.deepEqual(history, spec.missing || spec.wrongTarget ? [] : [spec.channel ? general : direct], "Wrong Slack history path");
  const exposed = JSON.stringify([tools, actionResults, text]);
  assert.ok(!exposed.includes(decoyPost), "A newer channel post from a different member reached the model or reply");
  if (spec.wrongTarget || spec.missing) {
    for (const unexpected of [incoming, outgoing, publicPost, channelSummary, dmSummary]) {
      assert.ok(!exposed.includes(unexpected), "A refused read exposed message content or a summary");
    }
  }
  if (spec.wrongTarget) {
    assert.equal(data?.refusal, "slackbot-scope", "The mismatched DM target must be refused before history");
    assert.equal(data.peer, undefined);
    assert.equal(data.messages, undefined);
    return;
  }
  if (spec.blocked) assert.ok(modelEvidence.includes("SLACKBOT_DIRECT_ONLY"), "Missing Alpha admission refusal");
  if (spec.missing) {
    assert.equal(data.refusal, "no-direct");
    assert.match(text, /^(?:I couldn[’']t verify a direct conversation with Slackbot in that workspace|You have no direct messages with Slackbot in Alpha Team)\.$/i);
    assert.ok(!text.includes(bogus), "Fabricated summary survived a missing DM");
    return;
  }
  assert.equal(data.channel, spec.channel ? general : direct);
  assert.equal(data.peer, spec.channel ? undefined : peer);
  assert.deepEqual(data.messages.map(({ userId, ts, text }) => ({userId, ts, text})), [{
    userId: peer, ts: spec.channel ? "1730000400.000111" : latestTs, text: spec.channel ? publicPost : incoming,
  }]);
  assert.ok(modelEvidence.includes(spec.channel ? publicPost : incoming), "Actual message did not reach the model");
  assert.ok(!modelEvidence.includes(outgoing), "An outgoing message reached the model");
  assert.ok(!modelEvidence.includes(spec.channel ? incoming : publicPost), "Different conversation reached the model");
  assert.ok(text.includes(spec.channel ? channelSummary : dmSummary), "Alpha rejected the correct summary");
}

const run = await phone.startRun();
try {
  for (const missing of [false, true]) {
    const group = names.filter((name) => Boolean(testCases[name].missing) === missing);
    if (!group.length) continue;
    const slack = await startSlackProvider(undefined, () => fixture(missing));
    try {
      const system = "You are the owner's Slack assistant " + (missing ? "without" : "with") + " a test DM.";
      const place = run.place(missing ? "absent" : "present");
      const launch = await phone.launchFor(run.cloud, run.key, place, {
        workflowWorker: await phone.pinnedWorker(), character: { name: "Alpha", system, bio: [] }, timeZone: "UTC",
      });
      const agent = phone.startPhoneAgent(launch, place, run.cloud, run.key, phone.taskStorageKey(), { preload: network(slack.origin) });
      try {
        await phone.ready(agent);
        const start = await phone.call(agent, "POST", "/api/slack/oauth/start", {});
        assert.equal(start.status, 200);
        const grant = await consentToSlack(slack.origin, JSON.parse(start.body).authorizeUrl, "T01ALPHA");
        const connected = await phone.call(agent, "POST", "/api/slack/oauth/complete", grant);
        assert.equal(connected.status, 200);
        for (const name of group) {
          try {
            await check(name, testCases[name], run, slack, agent, system);
            console.log("PASS", name);
          } catch (error) {
            console.error("FAIL", name, error instanceof Error ? error.message : String(error));
            process.exitCode = 1;
          }
        }
      } finally {
        await agent.stop();
      }
    } finally {
      await slack.stop();
    }
  }
} finally {
  await run.stop();
}
