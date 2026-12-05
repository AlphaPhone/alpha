import type { Page } from "playwright";
import type { AreaFlows, Capture } from "../flow.ts";

const story = {
  auth: 'spec/app/slack/index.md, "Story: Connect a Slack workspace from my phone"',
  workspaces: 'spec/app/slack/index.md, "Story: See what changed in Slack while it is open"',
  conversation: 'spec/app/slack/index.md, "Story: Know who a message mentions"',
  search: 'spec/app/slack/index.md, "Story: Search my Slack workspace"',
  notices: 'spec/app/slack/index.md, "Story: Open Slack from its notice"',
  agent: 'spec/app/slack/index.md, "Story: Sign in to Slack again now that my agent holds it"',
} as const;

const tiles = JSON.stringify({ version: 1, tiles: ["Inbox", "Calendar", "Browser", "Camera", "Photos", "Maps", "Notes", "Files", "Workflows", "Settings", "Telegram", "Slack"].map((view) => ({ tag: "Own", view })) });

/** Home as the owner left it after adding Telegram and Slack from Add to Home. */
async function homeWithSlack({ page, home }: Capture) {
  await page.evaluate((saved) => { localStorage.setItem("alpha.home.tiles", saved); }, tiles);
  await page.reload({ waitUntil: "domcontentloaded" });
  await home();
}

/** Slack opened from its tile on Home, at its first screen. */
async function openSlack(capture: Capture) {
  await homeWithSlack(capture);
  await capture.open("Slack");
  await capture.page.getByText("Connect Slack").waitFor();
}

/** Slack's scope review, reached from Connect workspace. */
async function reviewScopes(page: Page) {
  await page.getByRole("button", { name: "Connect workspace" }).click();
  await page.getByText("Review Slack user scopes").waitFor();
}

/** A finger's touch along `points`, sent as the touchscreen sends it. */
async function touch(page: Page, points: readonly (readonly [number, number])[]) {
  const session = await page.context().newCDPSession(page);
  const [first, ...rest] = points;
  if (first === undefined) return;
  await session.send("Input.dispatchTouchEvent", { type: "touchStart", touchPoints: [{ x: first[0], y: first[1] }] });
  for (const [x, y] of rest) await session.send("Input.dispatchTouchEvent", { type: "touchMove", touchPoints: [{ x, y }] });
  await session.send("Input.dispatchTouchEvent", { type: "touchEnd", touchPoints: [] });
  await session.detach();
}

/** Back in a browser, which has no Back button: a swipe in from the left edge. */
async function back(page: Page) {
  await touch(page, [[4, 400], [30, 400], [70, 400], [120, 400]]);
  await page.waitForTimeout(600);
}

/** Home in a browser, where only the launcher swipes Home: Back from the edge until Home is in front. */
async function toHome(page: Page) {
  const home = page.locator("[data-alpha-home-layer]:not([inert])");
  for (let step = 0; step < 4 && (await home.count()) === 0; step += 1) await back(page);
  await home.first().waitFor();
}

/** Ask Alpha raised over the app in front: its mark where it rests on the bar, or Type where it rests as the pill. */
async function askAlpha(page: Page) {
  const mark = page.getByRole("button", { name: "Open conversation", exact: true }).filter({ visible: true });
  await ((await mark.count()) > 0 ? mark.last() : page.getByRole("button", { name: "Type", exact: true }).filter({ visible: true }).last()).click();
  await page.waitForTimeout(800);
}

export const slack: AreaFlows = {
  area: "slack",
  flows: [
    {
      id: "connect",
      title: "Slack: connect a workspace, review scopes, decline, wait for Slack",
      device: "browser",
      stories: [story.auth],
      async run(capture) {
        const { page, shot } = capture;
        await openSlack(capture);
        await shot("connect Slack: user account only");
        await reviewScopes(page);
        await shot("review the user scopes");
        await page.getByRole("button", { name: "Cancel" }).click();
        await page.getByText("Scope consent was declined.").waitFor();
        await shot("consent declined");
        await reviewScopes(page);
        await page.getByRole("button", { name: "Approve & connect" }).click();
        await page.getByText("Continue in Slack").waitFor();
        await shot("continue in Slack: waiting for the callback");
        await page.waitForTimeout(8000);
        await shot("still waiting after eight seconds");
        await page.getByRole("button", { name: "Cancel" }).click();
        await page.getByText("Connect Slack").waitFor();
        await shot("sign-in cancelled");
        await reviewScopes(page);
        await back(page);
        await shot("Back from the scope review");
        await reviewScopes(page);
        await page.getByRole("button", { name: "Approve & connect" }).click();
        await page.getByText("Continue in Slack").waitFor();
        await back(page);
        await page.getByText("Connect Slack").waitFor();
        await shot("Back while waiting for Slack");
      },
    },
    {
      id: "past-connect",
      title: "Slack: leaving the wait for Slack cancels it, and no workspace ever connects",
      device: "browser",
      stories: [story.auth],
      async run(capture) {
        const { page, shot } = capture;
        await homeWithSlack(capture);
        await shot("Home with Slack: no badge, no card");
        await capture.open("Slack");
        await page.getByText("Connect Slack").waitFor();
        await shot("Slack opens on Connect, with no workspace");
        await reviewScopes(page);
        await page.getByRole("button", { name: "Approve & connect" }).click();
        await page.getByText("Continue in Slack").waitFor();
        await toHome(page);
        await shot("Home: leaving Slack cancelled the wait");
        await capture.open("Slack");
        await page.getByText("Connect Slack").waitFor();
        await page.waitForTimeout(1000);
        await shot("Slack again: back at Connect");
      },
    },
    {
      id: "offline-restart",
      title: "Slack: approved with no network, then Alpha restarted during the wait",
      device: "browser",
      stories: [story.auth],
      async run(capture) {
        const { page, shot } = capture;
        await openSlack(capture);
        await reviewScopes(page);
        await page.context().setOffline(true);
        await page.waitForTimeout(1000);
        await shot("the scope review with no network: Approve still offered");
        await page.getByRole("button", { name: "Approve & connect" }).click();
        await page.getByText("Continue in Slack").waitFor();
        await page.waitForTimeout(2000);
        await shot("approved with no network: Alpha waits for Slack all the same");
        await page.context().setOffline(false);
        await page.reload({ waitUntil: "domcontentloaded" });
        const connect = page.getByText("Connect Slack");
        await connect.or(page.locator("[data-alpha-home-layer]:not([inert])")).first().waitFor({ timeout: 90_000 });
        if (!(await connect.isVisible())) await capture.open("Slack");
        await connect.waitFor();
        await page.waitForTimeout(800);
        await shot("after a restart during the wait: back at Connect, no trouble told");
      },
    },
    {
      id: "alpha-helps",
      title: "Slack: Ask Alpha sees nothing of Slack's sign-in",
      device: "browser",
      stories: [story.auth],
      async run(capture) {
        const { page, shot } = capture;
        await openSlack(capture);
        await askAlpha(page);
        await shot("Ask Alpha over Slack's sign-in");
        await page.getByPlaceholder("Message Alpha").fill("What's new in my Slack workspaces?");
        await page.keyboard.press("Enter");
        await page.waitForTimeout(2000);
        await shot("a question about Slack typed: Send stays off");
        await back(page);
        await toHome(page);
        await capture.open("Settings");
        await page.getByRole("button", { name: /Privacy/i }).click();
        await page.getByText("Slack screen").waitFor();
        await shot("privacy: what Alpha may see of Slack");
        await page.getByText("Slack screen").click();
        await shot("Slack screen sharing off");
      },
    },
    {
      id: "on-the-phone",
      title: "Slack on an Alpha phone: added to Home and opened",
      stories: [story.auth],
      async run({ page, shot }) {
        const tile = page.locator('[data-home-tile="view:Notes"]');
        const box = await tile.boundingBox();
        if (box === null) throw new Error("Home shows no Notes tile");
        await page.mouse.move(box.x + box.width / 2, box.y + box.height / 2);
        await page.mouse.down();
        await page.waitForTimeout(900);
        await page.mouse.up();
        await page.getByRole("button", { name: "Add to Home" }).click();
        const sheet = page.getByRole("dialog", { name: "Add to Home" });
        await sheet.waitFor();
        await shot("Add to Home offers Slack");
        await sheet.getByRole("button", { name: "Slack", exact: true }).click();
        await page.keyboard.press("Escape");
        await page.getByRole("button", { name: "Done" }).click();
        await shot("Slack on Home");
        await page.locator("[data-alpha-home-layer]:not([inert])").getByRole("button", { name: /^Slack/ }).first().click();
        await page.getByText("Connect Slack").waitFor({ timeout: 60_000 });
        await shot("Slack opened on the phone");
        await reviewScopes(page);
        await page.getByRole("button", { name: "Approve & connect" }).click();
        await page.getByText("Continue in Slack").waitFor();
        await page.waitForTimeout(3000);
        await shot("approved on the phone: no browser opens");
      },
    },
  ],
  unreachable: [story.workspaces, story.conversation, story.search, story.notices, story.agent].map((one) => ({
    story: one,
    why: "No Slack workspace can ever connect, so this screen is never drawn: src/slack/auth.vibe:23-38 (openOAuthBrowser) builds the authorize URL and stores it in the ledger, but nothing opens it, src/slack/Slack.tsx:129 and :178 only read pendingOAuth to say \"Waiting for OAuth callback...\", and completeSlackOAuthCallback (src/slack/auth.vibe:149) and submitSlackTokenAttempt (:162) have no caller in src/ (only test/slack.test.tsx and test/messaging.browser.test.tsx), with no handler for alphaphone://slack/oauth/callback anywhere.",
  })),
};
