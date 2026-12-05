import type { Page } from "playwright";
import type { Scene } from "../../fakes/scene.ts";
import type { WorkflowsScene } from "../../fakes/workflows.ts";
import type { AreaFlows, Capture, PhoneWorld } from "../flow.ts";
import { DIGEST_MISSED_TEXT } from "@elizaos/plugin-workflow-client";
import { away, control, draftHeld, draftLetGo, fourWaiting, gate, openChat, pictured, pictures, send, shows, write } from "./assistant.ts";

type Result = NonNullable<WorkflowsScene["hosted"]>["entries"][number];

/** A digest result the agent kept, `hours` ago. */
const result = (cursor: number, status: string, output: string, hours: number): Result => {
  const at = new Date(Date.now() - hours * 3_600_000).toISOString();
  return { cursor, runId: `run-${String(cursor)}`, workflowId: "workflow", workflowVersionId: "version", templateVersion: "template",
    scheduledAt: at, startedAt: at, completedAt: at, source: {}, status, output, error: null };
};

const morning = "Good morning. Today: the 1:1 with Maya at 10:00, the design review at 3:00 PM in Room 4, and dinner with Sam at 7:30. Two reminders are due: call the landlord about the heating, and renew the parking permit before Friday.";

/** The digests panel: Workflows, Add to Workflows, Scheduled digest. */
export async function digestsPanel(capture: Capture) {
  const { page } = capture;
  if (!(await control(page, "Add to Workflows").isVisible())) await capture.open("Workflows");
  await control(page, "Add to Workflows").click();
  await control(page, "Scheduled digest").click();
  await page.waitForTimeout(2000);
}

/** Home's row of cards scrolled with a finger's wheel until the latest brief is in sight. */
async function briefInSight(capture: Capture) {
  const { page } = capture;
  const row = page.getByRole("region", { name: "Your day" });
  const box = await row.boundingBox();
  if (box === null) throw new Error("Home draws no row of cards");
  await page.mouse.move(box.x + box.width / 2, box.y + box.height / 2);
  for (let step = 0; step < 8; step += 1) {
    await page.mouse.wheel(300, 0);
    await page.waitForTimeout(300);
  }
}

const revision = "d".repeat(64);
const hour = 3_600_000;

/** A schedule the agent keeps for the morning digest, reading the reviewed phone source. */
const morningLoop = { id: "monthly-statement", versionId: "monthly-statement-v3", name: "Morning digest", active: true, removed: false,
  spec: { version: 1, template: "morning", sourceId: "phone-day", sourceRevision: revision, timeZone: Intl.DateTimeFormat().resolvedOptions().timeZone, localTime: "07:30", enabled: true } };

/** The phone source the owner reviewed for the agent: Calendar and Reminders, current for five more days. */
const phoneSource = () => ({ id: "phone-day", revision, kind: "calendar", label: "Calendar and Reminders on this phone",
  observedAt: new Date(Date.now() - hour).toISOString(), expiresAt: new Date(Date.now() + 120 * hour).toISOString(), revoked: false,
  live: { provider: "native", ownerId: "owner-1", agentId: "agent-1", installationId: "install-1", enrollmentId: "enrol-1", sourceId: "phone-day", revision } });

/** The agent keeping the morning schedule, its source and `entries`, the newest a morning it missed two hours ago. */
const scheduled = (world: Scene) => {
  const missed = { ...result(3, "missed", "The scheduled time was missed. No backlog was executed.", 2), workflowId: morningLoop.id, workflowVersionId: morningLoop.versionId };
  world.workflows.hosted = { entries: [result(1, "finished", morning, 26), missed], reads: 0, acknowledgements: [],
    loops: [structuredClone(morningLoop)], sources: [phoneSource()] };
};

/** The digests panel with visible checks on and the morning schedule in focus. */
async function focused(capture: Capture) {
  const { page } = capture;
  await digestsPanel(capture);
  await control(page, "Check for digests while Alpha is visible", "switch").click();
  await page.waitForTimeout(2500);
  await page.getByRole("list", { name: "Digest schedules" }).getByRole("button").first().click();
  await page.waitForTimeout(1500);
}

/** The button `name` of the review sheet on top. */
const confirm = (page: Page, name: string) => page.getByRole("alertdialog").or(page.getByRole("dialog")).last().getByRole("button", { name, exact: true }).click();

/** Each POST to the agent's `path` answered `status`, until `unroute`. */
const answering = (capture: Capture, path: string, status: number) =>
  capture.page.route(`**${path}`, (route) => route.request().method() === "POST" ? route.fulfill({ status, json: {} }) : route.fallback());

/** Each POST to the agent's `path` held until the answer is called. */
async function held(capture: Capture, path: string) {
  let release = () => undefined as void;
  const gate = new Promise<void>((resolve) => { release = resolve; });
  await capture.page.route(`**${path}`, async (route) => {
    if (route.request().method() === "POST") await gate;
    await route.fallback();
  });
  return release;
}

/** The agent saying it also offers an evening brief from the phone's own source. */
const offersEvening = (capture: Capture) => capture.page.route("**/api/workflow/status", async (route) => {
  const response = await route.fetch();
  await route.fulfill({ response, json: { ...(await response.json() as object), hostedNativeSourceProtocol: 1, hostedNativeEveningProtocol: 1 } });
});

/** `agentId`'s owner signs in, whose agent keeps `hosted`; coming back to Workflows reads its list for them. */
async function signsIn({ page, world }: Capture, agentId: string, hosted: WorkflowsScene["hosted"]) {
  (world.notes as { owner: string }).owner = agentId;
  world.workflows.hosted = hosted;
  await control(page, "Open conversation").click();
  await page.waitForTimeout(1000);
  await control(page, "Minimize chat").click();
  await page.waitForTimeout(3000);
}

/** Android's native digest inbox holding `rows`, its background checks off. */
const nativeInbox = (world: PhoneWorld) => {
  const at = (hours: number) => new Date(Date.now() - hours * 3_600_000).toISOString();
  const row = (cursor: number, status: string, output: string, hours: number) => ({ cursor, runId: `run-${String(cursor)}`, workflowId: "workflow", workflowVersionId: "version", templateVersion: "template",
    scheduledAt: at(hours), startedAt: at(hours), completedAt: at(hours), source: {}, status, output, error: null });
  (world.workflows as unknown as { nativeDigests: unknown }).nativeDigests = {
    snapshot: { rows: [
      row(1, "finished", "Good morning. Today: the 1:1 with Maya at 10:00 and the design review at 3:00 PM.", 30),
      row(2, "failed", "The evening brief could not run.", 18),
      row(3, "missed", "A missed run.", 6),
    ], backgroundEnabled: false, noticesAllowed: false, lease: "native-digest-lease", support: "nativeScheduled" },
    incoming: undefined,
    manualLeases: [],
  };
};

/** Android's notification of the result `cursor` tapped: its row opened, or asked about. */
async function tapped(capture: Capture, cursor: number, mode: "open" | "ask") {
  await capture.onPhone((phone, given) => {
    const [at, how] = given as [number, string];
    (phone.workflows as unknown as { nativeDigests: { notice?: unknown } }).nativeDigests.notice =
      { token: `tap-${String(at)}-${how}`, mode: how, runId: `run-${String(at)}`, workflowId: "workflow", workflowVersionId: "version", cursor: at };
  }, [cursor, mode]);
  await away(capture.page);
  await capture.page.waitForTimeout(4000);
}

/** Android's missed result as eliza's digest service records one (plugin-workflows `service/digests.vibe`), in place of the row it kept. */
const missedRow = (capture: Capture) => capture.onPhone((phone, text) => {
  const native = (phone.workflows as unknown as { nativeDigests: { snapshot: { rows: { cursor: number; scheduledAt: string; output: unknown }[] } } }).nativeDigests;
  native.snapshot = { ...native.snapshot, rows: native.snapshot.rows.map((row) => row.cursor === 3 ? { ...row, output: { scheduledAt: row.scheduledAt, status: "missed", text } } : row) };
}, DIGEST_MISSED_TEXT);

/** The kept result whose status reads `status`, opened from the panel's list. */
async function openResult({ page }: Capture, status: string | RegExp) {
  await page.locator("ul[aria-label='Digest results'] li > button").filter({ hasText: status }).first().click();
  await page.waitForTimeout(1200);
}

/** The agent keeping no schedules and no results yet. */
const noSchedules = (world: Scene) => {
  world.workflows.hosted = { entries: [], reads: 0, acknowledgements: [] };
};

export const digests: AreaFlows = {
  area: "digests",
  flows: [
    {
      id: "browser-results",
      title: "See my digests in a browser: opt in, open one, a new one arrives, kept through a restart",
      device: "browser",
      stories: [
        'spec/app/digests/index.md, "Story: See my digests"',
        'spec/app/digests/index.md, "Story: Receive results without losing or repeating one"',
        'spec/app/digests/index.md, "Story: Keep digests to their owner and through a restart"',
      ],
      world(world) {
        world.workflows.hosted = { entries: [
          result(1, "finished", morning, 26),
          result(2, "failed", "The evening brief could not run: the calendar did not answer.", 14),
          result(3, "finished", "Good evening. Tomorrow starts with standup at 9:30.", 2),
        ], reads: 0, acknowledgements: [] };
      },
      async run(capture) {
        const { page, world } = capture;
        await digestsPanel(capture);
        await capture.shot("the digests panel before checks are on");
        await control(page, "Check for digests while Alpha is visible", "switch").click();
        await page.waitForTimeout(3000);
        await capture.shot("checks on: the results the agent sent");
        await page.locator("ul[aria-label='Digest results'] li > button").first().click();
        await page.waitForTimeout(1500);
        await capture.shot("one result open");
        await control(page, "Back").click();
        world.workflows.hosted?.entries.push(result(4, "finished", "Good morning. The landlord called back: the heating is fixed on Thursday.", 0.2),
          result(5, "missed", "The scheduled time was missed. No backlog was executed.", 0.1));
        await control(page, "Refresh digests").click();
        await page.waitForTimeout(3000);
        await capture.shot("a new result and a missed one arrived while the panel was open, each listed once");
        await page.reload();
        await page.waitForTimeout(4000);
        await capture.shot("after a restart the panel is closed, Workflows shown");
        await digestsPanel(capture);
        await page.waitForTimeout(2000);
        await capture.shot("the panel opened again: every result kept, the switch as it was");
      },
    },
    {
      id: "phone-results",
      title: "Android's digest inbox on the phone: the brief on Home, background checks, ask Alpha",
      stories: [
        'spec/app/digests/index.md, "Story: See my digests"',
        'spec/app/digests/index.md, "Story: Keep digests to their owner and through a restart"',
        'spec/app/digests/index.md, "Story: Receive results without losing or repeating one"',
      ],
      world(world) {
        world.workflows.hosted = { entries: [], reads: 0, acknowledgements: [] };
      },
      phone: nativeInbox,
      async run(capture) {
        const { page } = capture;
        await page.waitForTimeout(2000);
        await briefInSight(capture);
        await capture.shot("Home's brief: the latest that ran, a failed evening brief, not the newer missed one");
        await digestsPanel(capture);
        await capture.shot("the digests panel with background checks offered");
        await control(page, "Check for digests in the background", "switch").click();
        await page.waitForTimeout(2500);
        await capture.shot("Android refused the background-checks switch: not saved");
        await page.locator("ul[aria-label='Digest results'] li > button").filter({ hasText: "failed" }).click();
        await page.waitForTimeout(1500);
        await capture.shot("a failed result open");
        await control(page, "Back").click();
        await page.locator("ul[aria-label='Digest results'] li > button").filter({ hasText: "finished" }).click();
        await page.waitForTimeout(1000);
        await capture.shot("a finished brief open, with Ask Alpha");
        await control(page, "Ask Alpha").click();
        await page.waitForTimeout(2000);
        await capture.shot("the brief handed to Ask Alpha as a draft I send myself");
        await control(page, "Send").click();
        await page.waitForTimeout(2500);
        await capture.shot("sent with the saved result attached");
      },
    },
    {
      id: "schedules",
      title: "My digest schedules: pause, a change not saved, a new morning digest reviewed and checked",
      device: "browser",
      stories: [
        'spec/app/digests/schedules.md, "Story: Keep my digest schedules"',
      ],
      world: scheduled,
      async run(capture) {
        const { page } = capture;
        await digestsPanel(capture);
        await capture.shot("a kept morning schedule and the source it reads");
        await page.getByRole("list", { name: "Digest schedules" }).getByRole("button").first().click();
        await page.waitForTimeout(1500);
        await capture.shot("the schedule in focus: Pause and Remove offered");
        await control(page, "Pause").click();
        await page.waitForTimeout(800);
        await capture.shot("pausing is reviewed first");
        await confirm(page, "Pause");
        await page.waitForTimeout(2500);
        await capture.shot("paused: Resume offered");
        await answering(capture, "/api/workflow/hosted/loops", 409);
        await control(page, "Resume").click();
        await confirm(page, "Resume");
        await page.waitForTimeout(2500);
        await capture.shot("the agent did not save the resume");
        await page.unroute("**/api/workflow/hosted/loops");
        await control(page, "Resume").click();
        await confirm(page, "Resume");
        await page.waitForTimeout(2500);
        await capture.shot("resumed when asked again");
        await control(page, "Schedule digest").click();
        await page.waitForTimeout(1000);
        await capture.shot("the editor: morning, a time in my zone, a current source");
        await page.getByRole("group", { name: "Source" }).getByRole("button").first().click();
        await page.waitForTimeout(800);
        await capture.shot("a source picked: Review offered");
        await control(page, "Review").click();
        await page.waitForTimeout(800);
        await capture.shot("the new schedule reviewed before it is kept");
        await answering(capture, "/api/workflow/hosted/loops", 503);
        await confirm(page, "Schedule digest");
        await page.waitForTimeout(2500);
        await capture.shot("the agent did not confirm the change: Check change");
        await page.unroute("**/api/workflow/hosted/loops");
        await control(page, "Check change").click();
        await page.waitForTimeout(2500);
        await capture.shot("its record read: the agent never had it, Try again offered");
        await control(page, "Try again").click();
        await page.waitForTimeout(2500);
        await capture.shot("sent again under its own number: two schedules kept");
      },
    },
    {
      id: "schedule-evening",
      title: "An evening digest, where the agent offers it: scheduled, its change on its way, and kept",
      device: "browser",
      stories: ['spec/app/digests/schedules.md, "Story: Keep my digest schedules"'],
      world: scheduled,
      async run(capture) {
        const { page } = capture;
        await offersEvening(capture);
        await digestsPanel(capture);
        await control(page, "Schedule digest").click();
        await page.waitForTimeout(800);
        await capture.shot("the editor offers Morning and Evening");
        await control(page, "Evening").click();
        await page.locator("input[type=time]").fill("21:15");
        await page.getByRole("group", { name: "Source" }).getByRole("button").first().click();
        await page.waitForTimeout(800);
        await capture.shot("an evening brief at 21:15, its source picked");
        await control(page, "Review").click();
        await page.waitForTimeout(800);
        await capture.shot("the evening brief reviewed");
        const release = await held(capture, "/api/workflow/hosted/loops");
        await confirm(page, "Schedule digest");
        await page.waitForTimeout(1500);
        await capture.shot("the change on its way to the agent");
        release();
        await page.waitForTimeout(2500);
        await page.unroute("**/api/workflow/hosted/loops");
        await capture.shot("the evening brief kept beside the morning one");
      },
    },
    {
      id: "schedule-checked",
      title: "A change the agent made without saying so, and one whose record cannot be read",
      device: "browser",
      stories: ['spec/app/digests/schedules.md, "Story: Keep my digest schedules"'],
      world: scheduled,
      async run(capture) {
        const { page } = capture;
        await focused(capture);
        await page.route("**/api/workflow/hosted/loops", async (route) => {
          if (route.request().method() !== "POST") return route.fallback();
          await route.fetch();
          await route.fulfill({ status: 503, json: {} });
        });
        await control(page, "Pause").click();
        await confirm(page, "Pause");
        await page.waitForTimeout(2500);
        await capture.shot("the pause not confirmed, though the agent made it");
        await page.unroute("**/api/workflow/hosted/loops");
        await control(page, "Check change").click();
        await page.waitForTimeout(2500);
        await capture.shot("its record read: the change is settled, the schedule still drawn as it was");
        await control(page, "Refresh digests").click();
        await page.waitForTimeout(2500);
        await capture.shot("read again: Paused, Resume offered");
        await answering(capture, "/api/workflow/hosted/loops", 503);
        await control(page, "Resume").click();
        await confirm(page, "Resume");
        await page.waitForTimeout(2500);
        await page.route("**/api/workflow/hosted/loops", (route) => route.fulfill({ status: 503, json: {} }));
        await control(page, "Check change").click();
        await page.waitForTimeout(2500);
        await capture.shot("the record could not be read: Allow a different change offered");
        await page.unroute("**/api/workflow/hosted/loops");
        await control(page, "Allow a different change").click();
        await page.waitForTimeout(1500);
        await capture.shot("let go: another change can be made");
      },
    },
    {
      id: "schedule-standings",
      title: "Schedules whose source lapsed or was revoked, in another zone, and none that can be read",
      device: "browser",
      stories: ['spec/app/digests/schedules.md, "Story: Keep my digest schedules"'],
      world(world) {
        const loop = (id: string, name: string, more: object) => ({ ...structuredClone(morningLoop), id, versionId: `${id}-v1`, name, ...more });
        const source = phoneSource();
        world.workflows.hosted = { entries: [], reads: 0, acknowledgements: [],
          loops: [
            loop("tokyo", "Morning digest in Tokyo", { spec: { ...morningLoop.spec, timeZone: "Asia/Tokyo" } }),
            loop("lapsed", "Weekday digest", { active: false, sourceState: "expired" }),
            loop("revoked", "Weekend digest", { active: false, sourceState: "revoked" }),
          ],
          sources: [source, { ...source, id: "old-inbox", label: "Inbox on this phone", revoked: true }] };
      },
      async run(capture) {
        const { page } = capture;
        await digestsPanel(capture);
        await capture.shot("a schedule in another zone, one whose source expired, one whose source was revoked");
        await page.getByRole("list", { name: "Digest schedules" }).getByRole("button").nth(1).click();
        await page.waitForTimeout(1500);
        await capture.shot("the one stopped by its source in focus: only Remove");
        await page.route("**/api/workflow/hosted/loops", (route) => route.fulfill({ status: 503, json: {} }));
        await control(page, "Refresh digests").click();
        await page.waitForTimeout(2500);
        await capture.shot("the schedules could not be read: some digest information is missing");
        await page.unroute("**/api/workflow/hosted/loops");
        await page.route("**/api/workflow/status", async (route) => {
          const response = await route.fetch();
          await route.fulfill({ response, json: { engine: "eliza-typed", status: "unavailable", reason: "No verified workflow worker is installed" } });
        });
        await control(page, "Refresh digests").click();
        await page.waitForTimeout(2500);
        await capture.shot("an agent with no workflow worker, as eliza's status answers: scheduled digests aren't available");
      },
    },
    {
      id: "schedule-voided",
      title: "The schedule changes under an open review, which is voided",
      device: "browser",
      stories: ['spec/app/digests/schedules.md, "Story: Keep my digest schedules"', 'spec/app/digests/schedules.md, "Story: Run a missed digest"'],
      world: scheduled,
      async run(capture) {
        const { page } = capture;
        await focused(capture);
        const release = await held(capture, "/api/workflow/hosted/loops");
        await control(page, "Pause").click();
        await confirm(page, "Pause");
        await page.waitForTimeout(1500);
        await capture.shot("a pause on its way: Run missed digest still offered");
        await control(page, "Run missed digest").click();
        await page.waitForTimeout(800);
        await capture.shot("running the missed digest under review, the pause still on its way");
        release();
        await page.waitForTimeout(4000);
        await capture.shot("the agent paused the schedule: the open review is gone, Resume offered");
      },
    },
    {
      id: "schedule-remove",
      title: "Remove a digest schedule, reviewed first",
      device: "browser",
      stories: ['spec/app/digests/schedules.md, "Story: Keep my digest schedules"'],
      world: scheduled,
      async run(capture) {
        const { page } = capture;
        await focused(capture);
        await control(page, "Remove").click();
        await page.waitForTimeout(800);
        await capture.shot("removing is reviewed first");
        await confirm(page, "Remove");
        await page.waitForTimeout(2500);
        await capture.shot("removed: no schedule left, Schedule digest offered");
      },
    },
    {
      id: "missed-run",
      title: "Run a missed morning digest: reviewed, refused and offered again, run once",
      device: "browser",
      stories: ['spec/app/digests/schedules.md, "Story: Run a missed digest"'],
      world: scheduled,
      async run(capture) {
        const { page } = capture;
        await focused(capture);
        await capture.shot("a missed morning: Run missed digest offered");
        await control(page, "Run missed digest").click();
        await page.waitForTimeout(800);
        await capture.shot("running it is reviewed first");
        await answering(capture, "/run", 409);
        await confirm(page, "Run now");
        await page.waitForTimeout(2500);
        await capture.shot("the agent refused the run: offered again");
        await page.unroute("**/run");
        await control(page, "Run missed digest").click();
        await confirm(page, "Run now");
        await page.waitForTimeout(2500);
        await capture.shot("the agent took the run: not offered again");
      },
    },
    {
      id: "missed-run-unknown",
      title: "A missed digest's run left unanswered, checked and let go",
      device: "browser",
      stories: ['spec/app/digests/schedules.md, "Story: Run a missed digest"'],
      world: scheduled,
      async run(capture) {
        const { page } = capture;
        await focused(capture);
        await answering(capture, "/run", 503);
        await control(page, "Run missed digest").click();
        await confirm(page, "Run now");
        await page.waitForTimeout(2500);
        await capture.shot("the agent did not confirm whether it ran: Check run");
        await control(page, "Check run").click();
        await page.waitForTimeout(2500);
        await capture.shot("its record read: no run found, Allow another run");
        await page.unroute("**/run");
        await control(page, "Allow another run").click();
        await page.waitForTimeout(1500);
        await capture.shot("let go: that occurrence is not offered again");
      },
    },
    {
      id: "schedules-restart",
      title: "A schedule change left unconfirmed, kept through a restart",
      device: "browser",
      stories: ['spec/app/digests/schedules.md, "Story: Keep schedules to their owner and through a restart"'],
      world: scheduled,
      async run(capture) {
        const { page } = capture;
        await focused(capture);
        await answering(capture, "/api/workflow/hosted/loops", 503);
        await control(page, "Pause").click();
        await confirm(page, "Pause");
        await page.waitForTimeout(2500);
        await capture.shot("a pause the agent did not confirm");
        await page.reload();
        await page.waitForTimeout(4000);
        await capture.shot("after a restart the panel is closed, Workflows shown");
        await page.unroute("**/api/workflow/hosted/loops");
        await digestsPanel(capture);
        await page.getByRole("list", { name: "Digest schedules" }).getByRole("button").first().click();
        await page.waitForTimeout(1500);
        await capture.shot("the panel again: the schedule as the agent keeps it, the unconfirmed pause not shown");
      },
    },
    {
      id: "run-restart",
      title: "A Run now left unconfirmed, and Alpha restarted",
      device: "browser",
      stories: ['spec/app/digests/schedules.md, "Story: Keep schedules to their owner and through a restart"'],
      world: scheduled,
      async run(capture) {
        const { page } = capture;
        await focused(capture);
        await answering(capture, "/run", 503);
        await control(page, "Run missed digest").click();
        await confirm(page, "Run now");
        await page.waitForTimeout(2500);
        await capture.shot("a Run now the agent did not confirm");
        await page.reload();
        await page.waitForTimeout(4000);
        await page.unroute("**/run");
        await digestsPanel(capture);
        await page.getByRole("list", { name: "Digest schedules" }).getByRole("button").first().click();
        await page.waitForTimeout(1500);
        await capture.shot("after a restart: no Check run, the missed digest offered again");
      },
    },
    {
      id: "schedules-owner",
      title: "Another owner signs in with a schedule change unconfirmed",
      device: "browser",
      stories: ['spec/app/digests/schedules.md, "Story: Keep schedules to their owner and through a restart"'],
      world: scheduled,
      async run(capture) {
        const { page, world } = capture;
        await focused(capture);
        await answering(capture, "/api/workflow/hosted/loops", 503);
        await control(page, "Pause").click();
        await confirm(page, "Pause");
        await page.waitForTimeout(2500);
        await capture.shot("my schedule, with a pause the agent did not confirm");
        await page.unroute("**/api/workflow/hosted/loops");
        const mine = world.workflows.hosted;
        await signsIn(capture, "agent-sam", { entries: [], reads: 0, acknowledgements: [], loops: [], sources: [] });
        await capture.shot("Sam signed in: the panel closed");
        await digestsPanel(capture);
        await capture.shot("Sam's panel: none of my schedules, no change of mine");
        await control(page, "Back").click();
        await signsIn(capture, "agent-owner", mine);
        await digestsPanel(capture);
        await page.getByRole("list", { name: "Digest schedules" }).getByRole("button").first().click();
        await page.waitForTimeout(1500);
        await capture.shot("signed in again: my schedule, its change let go");
      },
    },
    {
      id: "results-owner",
      title: "Another owner signs in on the digests panel",
      device: "browser",
      stories: ['spec/app/digests/index.md, "Story: Keep digests to their owner and through a restart"'],
      world: scheduled,
      async run(capture) {
        const { page, world } = capture;
        await digestsPanel(capture);
        await control(page, "Check for digests while Alpha is visible", "switch").click();
        await page.waitForTimeout(2500);
        await capture.shot("my digests, checks on");
        const mine = world.workflows.hosted;
        await signsIn(capture, "agent-sam", { entries: [result(1, "finished", "Good morning, Sam. Two meetings today.", 3)], reads: 0, acknowledgements: [] });
        await capture.shot("Sam signed in: the panel closed");
        await digestsPanel(capture);
        await capture.shot("Sam's panel: Sam's results alone, checks off until chosen");
        await control(page, "Back").click();
        await signsIn(capture, "agent-owner", mine);
        await digestsPanel(capture);
        await capture.shot("signed in again: my results, and checks as I chose them");
      },
    },
    {
      id: "checks-unanswered",
      title: "The digest checks switch while its answer is awaited, and after a restart",
      device: "browser",
      stories: [
        'spec/app/digests/index.md, "Story: See my digests"',
        'spec/app/digests/index.md, "Story: Keep digests to their owner and through a restart"',
      ],
      world: scheduled,
      async run(capture) {
        const { page } = capture;
        await digestsPanel(capture);
        let reads = 0;
        await page.route("**/api/client-devices/capabilities", async (route) => {
          reads += 1;
          if (reads === 1) await route.continue();
        });
        await control(page, "Check for digests while Alpha is visible", "switch").click();
        await page.waitForTimeout(2000);
        await capture.shot("the switch's answer awaited");
        await page.unroute("**/api/client-devices/capabilities");
        await page.reload();
        await page.waitForTimeout(4000);
        await digestsPanel(capture);
        await capture.shot("after a restart: off, and nothing says it was not confirmed");
      },
    },
    {
      id: "phone-checks",
      title: "Android's background checks and digest notifications: confirmed, unanswered, and after a restart",
      stories: [
        'spec/app/digests/index.md, "Story: See my digests"',
        'spec/app/digests/index.md, "Story: Keep digests to their owner and through a restart"',
      ],
      world(world) {
        world.workflows.hosted = { entries: [], reads: 0, acknowledgements: [] };
      },
      phone: nativeInbox,
      async run(capture) {
        const { page } = capture;
        const android = (answer: "Saves" | "Unanswered") => capture.onPhone((phone, how) => {
          (phone.workflows as unknown as { nativeDigests: { settings: unknown } }).nativeDigests.settings = how;
        }, answer);
        await digestsPanel(capture);
        await control(page, "Enable digest notifications").click();
        await page.waitForTimeout(2000);
        await capture.shot("Android refused the notifications: couldn't be enabled");
        await android("Saves");
        await control(page, "Check for digests in the background", "switch").click();
        await page.waitForTimeout(2500);
        await capture.shot("Android saved the switch: background checks on");
        await control(page, "Enable digest notifications").click();
        await page.waitForTimeout(2000);
        await capture.shot("Android enabled the notifications: no longer offered");
        await android("Unanswered");
        await control(page, "Check for digests in the background", "switch").click();
        await page.waitForTimeout(2000);
        await capture.shot("Android's answer awaited: the switch dimmed");
        await page.reload();
        await control(page, "Add to Workflows").waitFor();
        await page.waitForTimeout(3000);
        await digestsPanel(capture);
        await capture.shot("after a restart: the switch as Android has it, and nothing says it was not confirmed");
      },
    },
    {
      id: "phone-foreground",
      title: "A phone that can only check while Alpha is open offers no switch",
      stories: ['spec/app/digests/index.md, "Story: See my digests"'],
      world(world) {
        world.workflows.hosted = { entries: [], reads: 0, acknowledgements: [] };
      },
      phone: (world) => {
        (world.workflows as unknown as { nativeDigests: unknown }).nativeDigests = {
          snapshot: { rows: [], backgroundEnabled: false, noticesAllowed: true, lease: "native-digest-lease", support: "foreground" },
          incoming: undefined,
          manualLeases: [],
        };
      },
      async run(capture) {
        await digestsPanel(capture);
        await capture.shot("no switch, and no digest results yet");
      },
    },
    {
      id: "panel-opening",
      title: "The digests panel opening while the agent's schedules are read",
      device: "browser",
      stories: ['spec/app/digests/index.md, "Story: See my digests"'],
      world: scheduled,
      async run(capture) {
        const { page } = capture;
        await capture.open("Workflows");
        await page.getByRole("list", { name: "Workflows" }).waitFor();
        await page.waitForTimeout(2000);
        const release = gate();
        await page.route("**/api/workflow/**", async (route) => {
          await release.held;
          await route.fallback();
        });
        await digestsPanel(capture);
        await capture.shot("the panel opening, its schedules still being read: the spinner alone");
        release.release();
        await page.waitForTimeout(3000);
        await capture.shot("read: the schedules and their source");
      },
    },
    {
      id: "result-missed",
      title: "A missed digest's result opened on the phone",
      stories: ['spec/app/digests/index.md, "Story: See my digests"'],
      world: noSchedules,
      phone: nativeInbox,
      async run(capture) {
        await missedRow(capture);
        await digestsPanel(capture);
        await openResult(capture, /missed/i);
        await capture.shot("a missed result open on the phone: Missed, its words, and whether Ask Alpha is offered");
      },
    },
    {
      id: "result-missed-browser",
      title: "A missed digest's result opened in a browser",
      device: "browser",
      stories: ['spec/app/digests/index.md, "Story: See my digests"'],
      world(world) {
        scheduled(world);
        const hosted = world.workflows.hosted;
        if (hosted !== undefined) {
          hosted.entries = hosted.entries.map((entry) => entry.status === "missed" ? { ...entry, output: { scheduledAt: entry.scheduledAt, status: "missed", text: DIGEST_MISSED_TEXT } } : entry);
        }
      },
      async run(capture) {
        const { page } = capture;
        await digestsPanel(capture);
        await control(page, "Check for digests while Alpha is visible", "switch").click();
        await page.waitForTimeout(3000);
        await openResult(capture, /missed/i);
        await capture.shot("a missed result open in a browser: Missed, its words, no Ask Alpha");
      },
    },
    {
      id: "result-gone",
      title: "A result open when Android no longer keeps it",
      stories: ['spec/app/digests/index.md, "Story: See my digests"'],
      world: noSchedules,
      phone: nativeInbox,
      async run(capture) {
        const { page } = capture;
        await digestsPanel(capture);
        await openResult(capture, "finished");
        await capture.shot("a finished result open");
        await capture.onPhone((phone) => {
          const native = (phone.workflows as unknown as { nativeDigests: { snapshot: { rows: { cursor: number }[] } } }).nativeDigests;
          native.snapshot = { ...native.snapshot, rows: native.snapshot.rows.filter(({ cursor }) => cursor !== 1) };
        });
        await away(page);
        await page.waitForTimeout(2000);
        await capture.shot("Android no longer keeps it: This result isn't available");
      },
    },
    {
      id: "ask-blocked",
      title: "Ask Alpha about a result with the draft full, then with a send in hand",
      stories: ['spec/app/digests/index.md, "Story: See my digests"'],
      world: noSchedules,
      phone: nativeInbox,
      async run(capture) {
        const { page } = capture;
        await capture.onPhone(pictured, pictures);
        await openChat(page);
        await send(page, "Hello there");
        await shows(page, "You said: Hello there");
        await fourWaiting(capture);
        await control(page, "Minimize chat").click();
        await digestsPanel(capture);
        await openResult(capture, "finished");
        await control(page, "Ask Alpha").click();
        await page.waitForTimeout(2500);
        await capture.shot("the draft already full: Ask Alpha pressed, nothing handed over, nothing said");
        await openChat(page);
        await page.waitForTimeout(800);
        await capture.shot("the draft as it was: four files, no result among them");
        for (let left = 4; left > 0; left -= 1) await page.locator("button[aria-label^='Remove ']").filter({ visible: true }).last().click();
        await write(page, "Anything on today?");
        await page.waitForTimeout(1500);
        await draftHeld(capture);
        await control(page, "Send").click();
        await page.waitForTimeout(800);
        await control(page, "Minimize chat").click();
        await page.waitForTimeout(800);
        await control(page, "Ask Alpha").click();
        await page.waitForTimeout(2500);
        await capture.shot("a send in hand: Ask Alpha pressed, nothing handed over, nothing said");
        await draftLetGo(page);
      },
    },
    {
      id: "ask-joins-first",
      title: "Ask Alpha about a result after Send was pressed on the first message of a new chat, its draft still being written",
      stories: ['spec/app/digests/index.md, "Story: See my digests"'],
      world: noSchedules,
      phone: nativeInbox,
      async run(capture) {
        const { page } = capture;
        await digestsPanel(capture);
        await openResult(capture, "finished");
        await openChat(page);
        await write(page, "Anything on today?");
        await page.waitForTimeout(1500);
        await draftHeld(capture);
        await control(page, "Send").click();
        await page.waitForTimeout(1500);
        await capture.shot("Send pressed on a first message, the phone still writing its draft");
        await control(page, "Minimize chat").click();
        await page.waitForTimeout(800);
        await control(page, "Ask Alpha").click();
        await page.waitForTimeout(2500);
        await capture.shot("Ask Alpha pressed then: whether the result joins the message already sent");
        await draftLetGo(page);
        await page.waitForTimeout(4000);
        await capture.shot("the draft written: what the message took with it");
      },
    },
    {
      id: "phone-notice-blocked",
      title: "A digest notification's Ask Alpha with the draft full, its receipt left pending until there is room",
      stories: ['spec/app/digests/index.md, "Story: Keep digests to their owner and through a restart"'],
      world: noSchedules,
      phone: nativeInbox,
      async run(capture) {
        const { page } = capture;
        await capture.onPhone(pictured, pictures);
        await openChat(page);
        await fourWaiting(capture);
        await control(page, "Minimize chat").click();
        await tapped(capture, 1, "ask");
        await capture.shot("the notification's Ask Alpha with the draft full: its result open, nothing handed over, nothing said");
        const pending = () => page.evaluate(() => (globalThis as unknown as { alphaCapture: { world: { workflows: { nativeDigests: { notice?: unknown } } } } }).alphaCapture.world.workflows.nativeDigests.notice !== undefined);
        if (!(await pending())) throw new Error("the notification was settled, though nothing was handed over");
        await openChat(page);
        await page.waitForTimeout(800);
        await capture.shot("Ask Alpha: the four files and nothing of the result");
        for (let left = 4; left > 0; left -= 1) await page.locator("button[aria-label^='Remove ']").filter({ visible: true }).last().click();
        await control(page, "Minimize chat").click();
        await page.waitForTimeout(4000);
        await capture.shot("room again, the notification still pending: whether the result is handed over now");
      },
    },
    {
      id: "phone-notice-gone",
      title: "A digest notification tapped for a result Android no longer keeps",
      stories: ['spec/app/digests/index.md, "Story: Keep digests to their owner and through a restart"'],
      world: noSchedules,
      phone: nativeInbox,
      async run(capture) {
        const { page } = capture;
        await tapped(capture, 41, "open");
        await page.waitForTimeout(2000);
        await capture.shot("a notification whose result is no longer kept: Home, nothing opened, nothing said");
      },
    },
    {
      id: "schedule-no-source",
      title: "A schedule whose only source expired: seen, but no new one can be scheduled",
      device: "browser",
      stories: ['spec/app/digests/schedules.md, "Story: Keep my digest schedules"'],
      world(world) {
        world.workflows.hosted = { entries: [], reads: 0, acknowledgements: [],
          loops: [{ ...structuredClone(morningLoop), active: false, sourceState: "expired" }],
          sources: [{ ...phoneSource(), expiresAt: new Date(Date.now() - hour).toISOString() }] };
      },
      async run(capture) {
        await digestsPanel(capture);
        await capture.shot("no source is current: the schedule shows, Schedule digest is not offered");
      },
    },
    {
      id: "phone-notice",
      title: "Android's digest notifications: one opens its result, one asks Alpha about it",
      stories: [
        'spec/app/digests/index.md, "Story: Keep digests to their owner and through a restart"',
        'spec/app/digests/index.md, "Story: See my digests"',
      ],
      world(world) {
        world.workflows.hosted = { entries: [], reads: 0, acknowledgements: [] };
      },
      phone: nativeInbox,
      async run(capture) {
        const { page } = capture;
        await tapped(capture, 1, "open");
        await capture.shot("a result notification tapped: that result open");
        await capture.press("home");
        await page.waitForTimeout(1500);
        await tapped(capture, 1, "ask");
        await capture.shot("the notification's Ask Alpha: the result handed to a draft I send");
      },
    },
  ],
};
