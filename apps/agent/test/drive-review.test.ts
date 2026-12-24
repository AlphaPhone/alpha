// spec/app/drive/agent.md, "Story: Execute approved Drive actions with phone-verified cards, live revocation, untrusted-data framing and strict bounds"
import { createHash, randomUUID } from "node:crypto";
import type { CloudLinkReply, CloudLinkRequest, CloudLinkService } from "@elizaos/agent-host";
import {
  AgentRuntime, Service, stringToUuid,
  type ActionResult, type IAgentRuntime, type Memory, type UUID,
} from "@elizaos/core";
import { DRIVE_READ_CAPABILITY, drivePlugin } from "@elizaos/plugin-drive";
import { describe, expect, it } from "vitest";
import { driveReviewRoute, withDriveReviews } from "../src/plugins/drive-review.vibe";

class FakeDriveCloudLink extends Service implements CloudLinkService {
  static override serviceType = "cloud";
  override capabilityDescription = "Synthetic read-only Google Drive cloud link";

  admitGoogle(operation: Parameters<CloudLinkService["admitGoogle"]>[0]) {
    return operation === "drive_change"
      ? { kind: "refused" as const, reason: "changes-off" as const }
      : { kind: "admitted" as const };
  }

  request(req: CloudLinkRequest): Promise<CloudLinkReply> {
    if (req.path.startsWith("/api/v1/eliza/google/accounts")) {
      return Promise.resolve({
        kind: "answered",
        status: 200,
        body: [{
          configured: true,
          connected: true,
          reason: "connected",
          identity: { id: "google-owner", email: "owner@example.test", name: "Owner" },
          linkedAt: "2026-11-01T10:00:00.000Z",
          grantedCapabilities: ["google.basic_identity", DRIVE_READ_CAPABILITY],
          connectionId: "conn-readonly-1",
        }],
      });
    }
    return Promise.resolve({ kind: "answered", status: 200, body: {} });
  }

  override stop(): Promise<void> {
    return Promise.resolve();
  }
}

/** A Drive whose sheet reads back `held` and whose file ends in `parents` once changed. My Drive's folder is "0ARealRoot". */
class WritableDriveCloudLink extends FakeDriveCloudLink {
  held: unknown[][] = [];
  parents: string[] = [];

  override admitGoogle() {
    return { kind: "admitted" as const };
  }

  override async request(req: CloudLinkRequest): Promise<CloudLinkReply> {
    const { pathname } = new URL(req.path, "https://cloud.test");
    const answered = (body: unknown) => ({ kind: "answered" as const, status: 200, body });
    if (pathname.endsWith("/accounts")) {
      const reply = await super.request(req);
      const [account] = (reply as { body: { grantedCapabilities: string[] }[] }).body;
      return answered([{ ...account, grantedCapabilities: [...account.grantedCapabilities, "google.drive.write"] }]);
    }
    if (pathname.endsWith("/values/update")) return answered({ spreadsheetId: "doc-1" });
    if (pathname.endsWith("/values")) return answered({ range: "Sheet1!A1:B2", values: this.held });
    const id = pathname.slice(pathname.lastIndexOf("/") + 1);
    return answered({ file: { id: id === "root" ? "0ARealRoot" : id, name: id, mimeType: "text/plain", parents: this.parents } });
  }
}

function createRuntime(agentName: string, link = new FakeDriveCloudLink()): { runtime: IAgentRuntime; owner: Memory } {
  const id = stringToUuid(agentName);
  const roomId = "7b2c3d4e-5f6a-4b7c-8d9e-0f1a2b3c4d5e" as UUID;
  const runtime = new AgentRuntime({ agentId: id, character: { name: "Alpha", bio: [] } });
  runtime.getWorld = () => Promise.resolve({
    id: stringToUuid(`${agentName}-world`),
    agentId: id,
    metadata: { roles: { [id]: "OWNER", [agentName]: "OWNER" } },
  });
  runtime.getRoom = () => Promise.resolve({
    id: roomId,
    source: "device",
    type: "DM" as const,
    worldId: stringToUuid(`${agentName}-world`),
  });
  const services = (runtime as unknown as { services: Map<string, Service[]> }).services;
  services.set("cloud", [link]);
  const owner: Memory = {
    id: stringToUuid(`${agentName}-msg`),
    entityId: id,
    agentId: id,
    roomId,
    content: { text: "Search and read my Drive doc", source: "device" },
    metadata: { type: "custom", role: "OWNER" },
  };
  return { runtime, owner };
}

function sha256(text: string): string {
  return createHash("sha256").update(text).digest("hex");
}

describe("Drive review sequential multi-step turns and honest read refusal mapping", () => {
  it("supports sequential Drive approval cards in one turn, blocks replay while executing, and closes on decline or cap", async () => {
    const { runtime, owner } = createRuntime("alpha-drive-multistep");
    const route = driveReviewRoute(runtime);
    const gate = Promise.withResolvers<void>();
    const searchStarted = Promise.withResolvers<void>();
    let readCalls = 0;

    const wrapped = withDriveReviews({
      name: "drive-test",
      description: "Synthetic Drive plugin",
      actions: [
        {
          name: "DRIVE_SEARCH_FILES",
          description: "Search Drive files",
          validate: () => Promise.resolve(true),
          handler: async () => {
            searchStarted.resolve();
            await gate.promise;
            return { success: true, text: "- Roadmap [id doc-1]" };
          },
        },
        {
          name: "DRIVE_READ_FILE",
          description: "Read Drive file",
          validate: () => Promise.resolve(true),
          handler: () => {
            readCalls += 1;
            return Promise.resolve({ success: true, text: `Document body ${readCalls}` });
          },
        },
      ],
    });

    const search = wrapped.actions!.find((a) => a.name === "DRIVE_SEARCH_FILES")!;
    const read = wrapped.actions!.find((a) => a.name === "DRIVE_READ_FILE")!;

    const turn = randomUUID();
    const message: Memory = { ...owner, content: { ...owner.content, metadata: { driveReviewTurn: turn } } };
    const signal = AbortSignal.timeout(15_000);
    const phone = (action: string, body: object) => route.handler({
      body: { turn, room: owner.roomId, action, ...body },
      parameters: new Map(),
      query: new Map(),
      headers: new Map(),
      signal,
    });

    const step1 = search.handler(runtime, message, undefined, { parameters: { query: "Roadmap", limit: 10 }, abortSignal: signal });
    const prep1 = await phone("DRIVE_SEARCH_FILES", { phase: "prepare" });
    expect(prep1.status).toBe(200);
    const { card: card1, digest: digest1 } = prep1.body as { card: string; digest: string };
    expect(sha256(card1)).toBe(digest1);
    expect(await phone("DRIVE_SEARCH_FILES", { phase: "decide", digest: digest1, approved: true }))
      .toMatchObject({ status: 200, body: { settled: true } });
    await searchStarted.promise;
    expect((await phone("DRIVE_SEARCH_FILES", { phase: "decide", digest: digest1, approved: true })).status).toBe(409);
    expect((await phone("DRIVE_SEARCH_FILES", { phase: "prepare" })).status).toBe(409);
    gate.resolve();
    const res1 = await step1;
    expect(res1.success).toBe(true);
    expect(res1.text).toContain("<<<UNTRUSTED_DRIVE_DATA");

    const step2 = read.handler(runtime, message, undefined, { parameters: { fileId: "doc-1" }, abortSignal: signal });
    const prep2 = await phone("DRIVE_READ_FILE", { phase: "prepare" });
    expect(prep2.status).toBe(200);
    const { card: card2, digest: digest2 } = prep2.body as { card: string; digest: string };
    expect(sha256(card2)).toBe(digest2);
    expect(await phone("DRIVE_READ_FILE", { phase: "decide", digest: digest2, approved: true }))
      .toMatchObject({ status: 200, body: { settled: true } });
    const res2 = await step2;
    expect(res2.success).toBe(true);
    expect(res2.text).toContain("Document body 1");

    const step3 = read.handler(runtime, message, undefined, { parameters: { fileId: "doc-2" }, abortSignal: signal });
    const prep3 = await phone("DRIVE_READ_FILE", { phase: "prepare" });
    expect(prep3.status).toBe(200);
    const { digest: digest3 } = prep3.body as { card: string; digest: string };
    expect(await phone("DRIVE_READ_FILE", { phase: "decide", digest: digest3, approved: true }))
      .toMatchObject({ status: 200, body: { settled: true } });
    expect((await step3).success).toBe(true);

    const step4 = read.handler(runtime, message, undefined, { parameters: { fileId: "doc-3" }, abortSignal: signal });
    const prep4 = await phone("DRIVE_READ_FILE", { phase: "prepare" });
    expect(prep4.status).toBe(200);
    const { digest: digest4 } = prep4.body as { card: string; digest: string };
    expect(await phone("DRIVE_READ_FILE", { phase: "decide", digest: digest4, approved: false }))
      .toMatchObject({ status: 200, body: { settled: true } });
    expect(await step4).toMatchObject({ success: false, data: { refusal: "unconfirmed" } });

    const step5 = await read.handler(runtime, message, undefined, { parameters: { fileId: "doc-4" }, abortSignal: signal });
    expect(step5).toMatchObject({ success: false, data: { refusal: "unconfirmed" } });
    expect((await phone("DRIVE_READ_FILE", { phase: "prepare" })).status).toBe(409);

    const capTurn = randomUUID();
    const capMessage: Memory = { ...owner, content: { ...owner.content, metadata: { driveReviewTurn: capTurn } } };
    const capPhone = (body: object) => route.handler({
      body: { turn: capTurn, room: owner.roomId, action: "DRIVE_READ_FILE", ...body },
      parameters: new Map(),
      query: new Map(),
      headers: new Map(),
      signal,
    });
    for (let i = 0; i < 6; i += 1) {
      const pending = read.handler(runtime, capMessage, undefined, { parameters: { fileId: `doc-cap-${i}` }, abortSignal: signal });
      const prep = await capPhone({ phase: "prepare" });
      expect(prep.status).toBe(200);
      const { digest } = prep.body as { digest: string };
      expect((await capPhone({ phase: "decide", digest, approved: true })).status).toBe(200);
      expect((await pending).success).toBe(true);
    }
    expect(await read.handler(runtime, capMessage, undefined, { parameters: { fileId: "doc-cap-7" }, abortSignal: signal }))
      .toMatchObject({ success: false, data: { refusal: "unconfirmed" } });
    expect((await capPhone({ phase: "prepare" })).status).toBe(409);
  });

  it("confirms an approved sheet edit or move that Drive saved in its own form, and doubts one it did not save", async () => {
    const link = new WritableDriveCloudLink();
    const { runtime, owner } = createRuntime("alpha-drive-verify", link);
    const route = driveReviewRoute(runtime);
    const { actions } = withDriveReviews(drivePlugin);
    const change = async (action: string, parameters: Record<string, string>) => {
      const turn = randomUUID();
      const signal = AbortSignal.timeout(15_000);
      const phone = (body: object) => route.handler({
        body: { turn, room: owner.roomId, action, ...body }, parameters: new Map(), query: new Map(), headers: new Map(), signal,
      });
      const message: Memory = { ...owner, content: { ...owner.content, metadata: { driveReviewTurn: turn } } };
      const pending = actions!.find(({ name }) => name === action)!
        .handler(runtime, message, undefined, { parameters: { fileId: "doc-1", ...parameters }, abortSignal: signal });
      const { digest } = (await phone({ phase: "prepare" })).body as { digest: string };
      await phone({ phase: "decide", digest, approved: true });
      return (await pending).success;
    };
    const edit = (sent: unknown[][], held: unknown[][], valueInputOption = "USER_ENTERED") => {
      link.held = held;
      return change("DRIVE_EDIT_SHEET", { range: "Sheet1!A1:B2", valuesJson: JSON.stringify(sent), valueInputOption });
    };
    expect(await edit([["Rent", 5], ["=A1", true]], [["Rent", 5], ["=A1", true]])).toBe(true);
    expect(await edit([["", ""]], [])).toBe(true);
    expect(await edit([["Rent", null]], [["Rent", "kept"]])).toBe(true);
    expect(await edit([["42", "$5"], ["12/22/2026", "true"]], [[42, 5], [46378, true]])).toBe(true);
    expect(await edit([["42"]], [[42]], "RAW")).toBe(false);
    expect(await edit([["42"]], [[43]])).toBe(false);
    expect(await edit([["Rent"]], [["Food"]])).toBe(false);
    expect(await edit([["Rent"]], [])).toBe(false);

    const move = (parents: string[], addParentId: string, removeParentId: string) => {
      link.parents = parents;
      return change("DRIVE_MOVE_FILE", { addParentId, removeParentId });
    };
    expect(await move(["0ARealRoot"], "root", "folder-1")).toBe(true);
    expect(await move(["folder-1"], "folder-1", "root")).toBe(true);
    expect(await move(["folder-1"], "root", "folder-1")).toBe(false);
    expect(await move(["folder-1", "0ARealRoot"], "folder-1", "root")).toBe(false);
  });

  it("surfaces honest static refusal reasons for Drive read failures without leaking raw text", async () => {
    const { runtime, owner } = createRuntime("alpha-drive-errors");
    const route = driveReviewRoute(runtime);
    let nextResult: ActionResult = { success: false, text: "UNTRUSTED RAW PROVIDER MESSAGE", data: { failure: "rejected" } };

    const makeAction = (name: string) => ({
      name,
      description: name,
      validate: () => Promise.resolve(true),
      handler: () => Promise.resolve(nextResult),
    });

    const wrapped = withDriveReviews({
      name: "drive-errors-test",
      description: "Synthetic Drive error plugin",
      actions: [
        makeAction("DRIVE_READ_FILE"),
        makeAction("DRIVE_LIST_PERMISSIONS"),
        makeAction("DRIVE_LIST_ACCESS_PROPOSALS"),
      ],
    });

    const cases: ReadonlyArray<{
      readonly action: string;
      readonly result: ActionResult;
      readonly expectedRefusal: string;
      readonly expectedText: string;
    }> = [
      {
        action: "DRIVE_LIST_PERMISSIONS",
        result: { success: false, text: "raw secret 1", data: { failure: "rejected", reason: "insufficient-file-permissions" } },
        expectedRefusal: "insufficient-file-permissions",
        expectedText: "file owners or editors",
      },
      {
        action: "DRIVE_LIST_ACCESS_PROPOSALS",
        result: { success: false, text: "raw secret 2", data: { failure: "rejected", reason: "insufficient-file-permissions" } },
        expectedRefusal: "insufficient-file-permissions",
        expectedText: "file owners or approvers",
      },
      {
        action: "DRIVE_READ_FILE",
        result: { success: false, text: "raw secret 3", data: { failure: "rejected", reason: "file-permission-denied" } },
        expectedRefusal: "file-permission-denied",
        expectedText: "denied reading or exporting",
      },
      {
        action: "DRIVE_READ_FILE",
        result: { success: false, text: "raw secret 4", data: { failure: "rejected", reason: "not-found" } },
        expectedRefusal: "not-found",
        expectedText: "could not find that file",
      },
      {
        action: "DRIVE_READ_FILE",
        result: { success: false, text: "raw secret 5", data: { failure: "export-too-large" } },
        expectedRefusal: "export-too-large",
        expectedText: "10 MiB export limit",
      },
      {
        action: "DRIVE_READ_FILE",
        result: { success: false, text: "raw secret 6", data: { failure: "rate-limited" } },
        expectedRefusal: "rate-limited",
        expectedText: "rate limit reached",
      },
      {
        action: "DRIVE_READ_FILE",
        result: { success: false, text: "raw secret 7", data: { failure: "reauth-required" } },
        expectedRefusal: "reauth-required",
        expectedText: "Reconnect Google Drive",
      },
      {
        action: "DRIVE_READ_FILE",
        result: { success: false, text: "raw secret 8", data: { failure: "rejected" } },
        expectedRefusal: "read-failed",
        expectedText: "Drive could not read that item",
      },
    ];

    const signal = AbortSignal.timeout(15_000);
    for (const testCase of cases) {
      nextResult = testCase.result;
      const turn = randomUUID();
      const message: Memory = { ...owner, content: { ...owner.content, metadata: { driveReviewTurn: turn } } };
      const target = wrapped.actions!.find((a) => a.name === testCase.action)!;
      const pending = target.handler(runtime, message, undefined, { parameters: { fileId: "doc-1" }, abortSignal: signal });
      const prep = await route.handler({
        body: { turn, room: owner.roomId, action: testCase.action, phase: "prepare" },
        parameters: new Map(),
        query: new Map(),
        headers: new Map(),
        signal,
      });
      expect(prep.status).toBe(200);
      const { digest } = prep.body as { digest: string };
      expect((await route.handler({
        body: { turn, room: owner.roomId, action: testCase.action, phase: "decide", digest, approved: true },
        parameters: new Map(),
        query: new Map(),
        headers: new Map(),
        signal,
      })).status).toBe(200);
      const outcome = await pending;
      expect(outcome.success).toBe(false);
      expect(outcome.data).toMatchObject({ refusal: testCase.expectedRefusal });
      expect(outcome.userFacingText).toContain(testCase.expectedText);
      expect(outcome.userFacingText).not.toContain("raw secret");
      expect(outcome.text).not.toContain("raw secret");
    }
  });
});
