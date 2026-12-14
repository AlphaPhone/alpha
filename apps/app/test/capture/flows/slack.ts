import type { Page } from "playwright";
import type { AreaFlows, Capture, PhoneWorld } from "../flow.ts";
import { standalone } from "../steps.ts";
import { control, openChat, write } from "./assistant.ts";
import { addAndOpenOnPhone } from "./clock.ts";
import { homeOf } from "./shell.ts";

const story = {
  auth: 'spec/app/slack/index.md, "Story: Connect a Slack workspace from my phone"',
  workspaces: 'spec/app/slack/index.md, "Story: See what changed in Slack while it is open"',
  conversation: 'spec/app/slack/index.md, "Story: Know who a message mentions"',
  search: 'spec/app/slack/index.md, "Story: Search my Slack workspace"',
} as const;

const connect = (page: Page) => page.getByRole("button", { name: "Connect workspace", exact: true });
const failed = (page: Page) => page.getByText("Slack sign-in did not finish. Try connecting again.");

/** The native browser leaves the owner's consent unanswered until a later callback or cancellation. */
function pendingConsent(world: PhoneWorld) {
  world.slack.consent = "leaves";
}

async function startConsent(page: Page) {
  await connect(page).click();
  await page.waitForFunction(() => typeof (globalThis as { alphaCapture?: { world: PhoneWorld } }).alphaCapture?.world.slack.resumeConsent === "function");
  await page.getByRole("button", { name: "Cancel", exact: true }).waitFor();
}

async function openSlack({ page, open }: Capture) {
  await open("Slack");
  await connect(page).waitFor();
}

export const slack: AreaFlows = {
  area: "slack",
  flows: [
    {
      id: "connect",
      title: "Slack: decline consent, close the browser or cancel a pending connection",
      stories: [story.auth],
      phone(world) {
        world.slack.consent = "denies";
      },
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await openSlack(capture);
        await shot("connect a Slack workspace");
        await connect(page).click();
        await page.getByText("Slack sign-in was canceled.").waitFor();
        await shot("consent declined");
        await onPhone((phone) => { phone.slack.consent = "closes"; });
        await connect(page).click();
        await page.getByText("Browser closed before Slack returned.").waitFor();
        await shot("the consent browser closed");
        await onPhone(pendingConsent);
        await startConsent(page);
        await shot("waiting for the browser to return");
        await page.getByRole("button", { name: "Cancel", exact: true }).click();
        await connect(page).waitFor();
        await shot("sign-in cancelled");
      },
    },
    {
      id: "past-connect",
      title: "Slack: leaving the wait for consent cancels it",
      stories: [story.auth],
      phone: pendingConsent,
      async run(capture) {
        const { page, shot, press } = capture;
        await openSlack(capture);
        await startConsent(page);
        await shot("Slack is waiting for consent");
        if (standalone(page, "Slack")) {
          await page.getByRole("button", { name: "Cancel", exact: true }).click();
        } else {
          await press("back");
          await homeOf(page).first().waitFor();
          await shot("Back to Home cancelled the wait");
          await openSlack(capture);
        }
        await connect(page).waitFor();
        await shot("Slack again: back at Connect");
      },
    },
    {
      id: "offline-restart",
      title: "Slack: the agent goes offline during consent and Alpha restarts",
      stories: [story.auth],
      phone: pendingConsent,
      async run(capture) {
        const { page, world, shot, onPhone } = capture;
        await openSlack(capture);
        await startConsent(page);
        await shot("waiting for consent");
        world.slack.unreachable = true;
        await onPhone((phone) => { phone.slack.resumeConsent?.(); });
        await failed(page).waitFor();
        await shot("the agent could not receive the browser result");
        world.slack.unreachable = false;
        await startConsent(page);
        await shot("trying again before a restart");
        await page.reload({ waitUntil: "domcontentloaded" });
        await connect(page).or(homeOf(page)).first().waitFor();
        if (!await connect(page).isVisible()) await openSlack(capture);
        await shot("Slack offers a fresh sign-in after restart");
      },
    },
    {
      id: "alpha-helps",
      title: "Slack in a browser: unavailable native consent, Ask Alpha and screen sharing",
      device: "browser",
      stories: [story.auth],
      async run(capture) {
        const { page, shot } = capture;
        await capture.open("Slack");
        const unavailable = page.getByText("Slack unreachable", { exact: true });
        await connect(page).or(unavailable).waitFor();
        if (await connect(page).isVisible()) {
          await connect(page).click();
          await failed(page).waitFor();
          await shot("a web page cannot open native Slack consent");
        } else {
          await shot("the browser could not reach Slack");
        }
        await openChat(page);
        await shot("Ask Alpha over Slack");
        await write(page, "What's new in my Slack workspaces?");
        await shot("a question about Slack, unsent");
        await control(page, "Close Ask Alpha").click();
        await page.getByRole("button", { name: "Back", exact: true }).click();
        await capture.open("Settings");
        await page.getByRole("button", { name: /Privacy/i }).click();
        const sharing = page.getByRole("switch", { name: /Slack screen/i });
        await sharing.waitFor();
        await shot("privacy: what Alpha may see of Slack");
        await sharing.click();
        await page.getByRole("switch", { name: /Slack screen/i, checked: false }).waitFor();
        await shot("Slack screen sharing off");
      },
    },
    {
      id: "on-the-phone",
      title: "Slack on an Alpha phone: connect a workspace, read a channel and draft a message",
      stories: [story.auth, story.workspaces, story.conversation, story.search],
      phone: pendingConsent,
      world({ slack }) {
        const ts = "1700000001.000100";
        slack.conversations.set("T1", [{ id: "C1", kind: "channel", name: "general", title: "general", latestTs: ts, lastRead: "", counted: true, unread: 1, unreadAtLeast: false, mentions: 1, threadReplies: 0, muted: false }]);
        slack.users.set("T1", [{ id: "U2", name: "ana", realName: "Ana Lima" }]);
        slack.messages.set("T1/C1", [{ ts, user: "U2", userName: "Ana Lima", text: "Thanks <@U1> for reviewing the layout.", replyCount: 0, reactions: [], edited: false, own: false }]);
      },
      async run({ page, shot, onPhone }) {
        await addAndOpenOnPhone(page, shot, "Slack", "Connect Slack", 60_000);
        await startConsent(page);
        await shot("waiting for Slack consent");
        await onPhone((phone) => { phone.slack.resumeConsent?.(); });
        const channel = page.getByRole("button", { name: /^#general/ });
        await channel.waitFor();
        await shot("the connected workspace and its channels");
        await page.getByRole("button", { name: "New message", exact: true }).click();
        const finder = page.getByRole("dialog", { name: "New message", exact: true });
        await finder.getByRole("searchbox", { name: "Find a person" }).fill("ana");
        await finder.getByRole("button", { name: /Ana Lima/ }).waitFor();
        await shot("the workspace directory with no recipient chosen");
        await finder.getByRole("button", { name: "Close new message" }).click();
        await finder.waitFor({ state: "hidden" });
        await page.getByRole("searchbox", { name: "Search Slack" }).fill("layout");
        await page.getByText(/reviewing the layout/).waitFor();
        await shot("a workspace search found a message");
        await page.getByRole("button", { name: "Clear search" }).click();
        await channel.click();
        const composer = page.getByRole("textbox", { name: "Message #general", exact: true });
        await composer.waitFor();
        await shot("a channel conversation");
        await composer.fill("/sh");
        await page.getByRole("listbox", { name: "Slack slash commands" }).waitFor();
        await shot("channel slash commands");
        await composer.fill("I can check the next draft.");
        await shot("an unsent channel message");
      },
    },
  ],
};
