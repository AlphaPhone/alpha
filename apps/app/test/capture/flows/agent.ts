import type { AreaFlows } from "../flow.ts";
import { awayAndBack } from "../steps.ts";
import { control, field, openChat, send, shows, write } from "./assistant.ts";
import { digestsPanel } from "./digests.ts";
import { deviceNoteWorld, deviceNoticesPhone, startStatementDeviceReview } from "./workflows.ts";

export const agent: AreaFlows = {
  area: "agent",
  flows: [
    {
      id: "resident",
      title: "The agent on the phone: ready, answering as Alpha, and when it is not ready",
      stories: ['spec/agent/index.md, "Story: Run Alpha\'s agent on the phone"'],
      async run(capture) {
        const { page, world } = capture;
        await openChat(page);
        world.ask.nextReplyChunks = ["I'm Alpha, the assistant on this phone. I can check your calendar, mail, notes, files, maps and the browser."];
        await send(page, "Who are you?");
        await shows(page, "I'm Alpha, the assistant on this phone.");
        await capture.shot("the agent answers as Alpha");
        await page.reload();
        await page.waitForTimeout(400);
        await capture.shot("Alpha restarting, before Home");
        await capture.home();
        await page.waitForTimeout(1500);
        await capture.shot("restarted: Home, Ask Alpha back on its bar");
        await openChat(page);
        await shows(page, "I'm Alpha, the assistant on this phone.");
        await capture.shot("after the restart the conversation is as it was");
        world.ask.nextReplyChunks = ["You asked who I am. I'm still Alpha, and I remember it."];
        await send(page, "What did I just ask you?");
        await shows(page, "I remember it.");
        await capture.shot("and the agent answers in it");
        world.residentAvailable = false;
        await page.reload();
        await capture.home();
        await page.waitForTimeout(3000);
        await capture.shot("Home while the resident agent is not ready");
        await openChat(page);
        await write(page, "Are you back yet?");
        await page.waitForTimeout(600);
        await capture.shot("Ask Alpha while it is not ready: my words written, Send dimmed, no conversation");
        await control(page, "Minimize chat").click();
        world.residentAvailable = true;
        await control(page, "Try again").click();
        await page.waitForTimeout(4000);
        await capture.shot("the agent answers Try again: the notice gone");
        await openChat(page);
        await page.waitForTimeout(2500);
        await capture.shot("Ask Alpha after Try again: still Messages did not load, Send still dimmed");
        await awayAndBack(page, 1500);
        await page.waitForTimeout(2000);
        await capture.shot("Alpha hidden and shown again: the conversation remembered, Send offered");
      },
    },
    {
      id: "resident-failed",
      title: "The agent failed to start, then started again from Agent activity",
      stories: ['spec/agent/index.md, "Story: Run Alpha\'s agent on the phone"'],
      phone: (world) => {
        world.settings.recovery = { retained: 3, archived: 3, starts: 0, tokens: [] };
      },
      async run(capture) {
        const { page, world } = capture;
        world.ask.kept.set("c1", { roomId: "r1", title: "Weekend in Big Sur", messages: [
          { id: "w1", role: "user", text: "Find us a cabin near Big Sur" },
          { id: "w2", role: "assistant", text: "Two cabins are free: Deetjen's and Glen Oaks." },
        ] });
        world.ask.opened = 1;
        await page.waitForTimeout(3000);
        await capture.shot("Home with the resident agent failed");
        await openChat(page);
        await write(page, "Are you there?");
        await page.getByRole("button", { name: "Send", exact: true, disabled: true }).waitFor();
        await capture.shot("Ask Alpha with the agent failed: Send dimmed");
        await field(page).fill("");
        await capture.press("home");
        await capture.open("Settings");
        await control(page, "About").click();
        await control(page, /Agent activity/).click();
        await page.getByRole("button", { name: "Restart Alpha" }).waitFor();
        await capture.shot("Agent activity: the agent failed, Restart Alpha offered");
        await page.getByRole("button", { name: "Restart Alpha" }).click();
        const review = page.getByRole("alertdialog", { name: "Restart Alpha?" });
        await review.getByText("Archive 3 records and restart.").waitFor();
        await capture.onPhone(({ settings }) => {
          if (settings.recovery?.starts !== 0 || settings.recovery.tokens.length) throw new Error("The recovery ran before confirmation");
        });
        await capture.shot("The owner reviews three records before restarting");
        await review.getByRole("button", { name: "Archive and restart" }).click();
        await review.waitFor({ state: "hidden" });
        await page.getByLabel("Refresh phone actions", { exact: true }).waitFor();
        await capture.onPhone(({ settings }) => {
          const recovery = settings.recovery;
          if (recovery?.starts !== 1 || recovery.tokens.length !== 1 || recovery.tokens[0] !== "1.check") {
            throw new Error("Expected one archive of the reviewed records and one restart");
          }
        });
        await capture.shot("the agent started again");
        await control(page, /^Load(ing)? conversations$/).click();
        await control(page, "Restore conversation: Weekend in Big Sur").click();
        await shows(page, "Two cabins are free");
        await send(page, "Is Glen Oaks still free?");
        await shows(page, "You said: Is Glen Oaks still free?");
        await capture.shot("the conversation it remembers, answered again");
      },
    },
    {
      id: "saved-places",
      title: "Maps keeps my saved places through the agent, after it restarts too",
      stories: ['spec/agent/index.md, "Story: Give the plugins the phone\'s device services, and say plainly which it cannot give yet"'],
      async run(capture) {
        const { page, world } = capture;
        const place = { name: "Blue Bottle Coffee", latitude: 37.776, longitude: -122.423, provider: "osm", providerPlaceId: "osm-blue-bottle", formattedAddress: "315 Linden St, San Francisco, CA 94102", categories: ["cafe"] };
        const shown = `[MAPSCARD]\n${JSON.stringify({ kind: "place", place, attribution: "© OpenStreetMap contributors" })}\n[/MAPSCARD]`;
        await openChat(page);
        world.ask.nextReplyChunks = [`I saved Blue Bottle Coffee to your places as Work coffee.\n${shown}`];
        await send(page, "Save Blue Bottle on Linden as my work coffee");
        await shows(page, "I saved Blue Bottle Coffee to your places as Work coffee.");
        await page.waitForTimeout(800);
        await capture.shot("asked to keep a place: the agent saved it");
        await page.reload();
        await capture.home();
        await page.waitForTimeout(1500);
        await capture.shot("Alpha restarted: Home");
        await openChat(page);
        world.ask.nextReplyChunks = [`Work coffee is Blue Bottle on Linden.\n${shown}`];
        await send(page, "Where is my work coffee?");
        await shows(page, "Work coffee is Blue Bottle on Linden.");
        await page.waitForTimeout(800);
        await capture.shot("after the restart, asked by its name: the agent's answer with its place card");
        await control(page, "Minimize chat").click();
        await capture.open("Maps");
        await page.waitForTimeout(2500);
        await page.locator('input[aria-label="Search Maps"]').click();
        await page.waitForTimeout(1500);
        await capture.shot("Maps itself: the place saved with the agent is not among the saved places Maps lists");
      },
    },
    {
      id: "workflow-phone-step",
      title: "A workflow takes a step on this phone, through the agent's workflow-device service",
      stories: ['spec/agent/index.md, "Story: Give the plugins the phone\'s device services, and say plainly which it cannot give yet"'],
      world: deviceNoteWorld,
      phone: deviceNoticesPhone,
      async run(capture) {
        const { page, world } = capture;
        await startStatementDeviceReview(capture, () => capture.open("Workflows"));
        await capture.shot("the workflow's step on this phone, waiting for the owner");
        await page.getByRole("button", { name: "Approve device action" }).click();
        await page.getByRole("button", { name: "Approve device action" }).waitFor({ state: "detached" });
        await page.waitForTimeout(1500);
        await capture.shot("the step answered on the phone, the run carrying on");
        if (world.telephony.textReview?.receipts.length !== 1) throw new Error("the step's receipt never reached the agent");
        world.workflows.stage = "Done";
        await page.getByText("Your statement is ready.").first().waitFor({ timeout: 60_000 });
        await page.waitForTimeout(800);
        await capture.shot("the receipt in, the agent's run went on and finished");
        await capture.press("home");
        await capture.open("Notes");
        await page.getByText("Statement saved by Workflows").first().waitFor();
        await page.waitForTimeout(1000);
        await capture.shot("the step taken: its note in Notes");
      },
    },
    {
      id: "device-services",
      title: "What the agent's plugins get from the phone, and what they cannot yet",
      stories: ['spec/agent/index.md, "Story: Give the plugins the phone\'s device services, and say plainly which it cannot give yet"'],
      async run(capture) {
        const { page } = capture;
        await digestsPanel(capture);
        await capture.shot("digests on a ready agent given no native source: no schedule can be made, and nothing names what is missing");
        await capture.press("home");
        await capture.open("Workflows");
        await control(page, "Add to Workflows").click();
        await page.waitForTimeout(1000);
        await capture.shot("workflows that take steps on this phone");
      },
    },
  ],
  unshown: [
    {
      story: 'spec/agent/index.md, "Story: Build the pack only from the pinned eliza"',
      why: "the pack is built and checked off the phone by apps/agent (node dist/src/main.js build, then check) against eliza.lock.json; its manifest and bundle are never drawn by the page",
    },
  ],
};
