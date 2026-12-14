import fs from "node:fs";
import type { Page } from "playwright";
import type { AreaFlows, Capture, Citation } from "../flow.ts";

/** eliza's return pages as Alpha's API Worker serves them from its assets. */
const pages = new URL("../../../../../.eliza/packages/cloud-worker/dist/pages/", import.meta.url);
const api = "https://api.alphaphone.dev";
const web = "https://cloud.alphaphone.dev";

/** A page's template with its slots filled and escaped as eliza's return routes fill them, for Alpha Cloud and Alpha. */
function filled(template: string, slots: Readonly<Record<string, string>>): string {
  const escaped = (value: string) => value.replaceAll("&", "&amp;").replaceAll("<", "&lt;").replaceAll(">", "&gt;").replaceAll('"', "&quot;").replaceAll("'", "&#39;");
  return Object.entries(slots).reduce((text, [slot, value]) => text.replaceAll(`{{${slot}}}`, escaped(value)), fs.readFileSync(new URL(template, pages), "utf8"));
}

const names = { deploymentName: "Alpha Cloud", displayName: "Alpha" };
const intent = (path: string) => `intent://cloud.alphaphone.dev${path}#Intent;scheme=https;package=ai.alphacompute.alphaphone;end`;
const html = (body: string) => new Response(body, { headers: { "content-type": "text/html; charset=utf-8" } });

/** Alpha's API Worker as the web host reaches it: eliza's return pages at Alpha's registered returns, its Google and payer pages, and nothing else. */
function apiWorker(request: Request): Promise<Response> {
  const url = new URL(request.url);
  const served: Readonly<Record<string, () => Response>> = {
    "/alphaphone/auth/callback": () => html(filled("return-to-app.html", { ...names, purpose: "SignInPurpose", intentHref: intent("/alphaphone/auth/callback") })),
    "/alphaphone/billing/return": () => html(filled("return-to-app.html", { ...names, purpose: "BillingPurpose", intentHref: intent("/alphaphone/billing/return") })),
    "/api/v1/oauth/google/callback": () => html(filled("return-to-app.connected.html", names)),
    "/api/v1/subscriptions/checkout/payer": () => html(filled(`checkout-outcome.${url.searchParams.get("outcome") === "paid" ? "paid" : "canceled"}.html`, { deploymentName: names.deploymentName })),
  };
  return Promise.resolve(served[url.pathname]?.() ?? new Response("Not Found", { status: 404 }));
}

/** The web host Worker as Alpha's cloud builds it for deploying, read from its build as eliza's pages are. */
interface EdgeWorker {
  fetch(request: Request, env: { CLOUD_ENVIRONMENT: "production"; PUBLIC_API_ORIGIN: string; WEB_ORIGIN: string; API: { fetch(request: Request): Promise<Response> } }): Promise<Response>;
}
const edgeBuild = new URL("../../../../cloud/dist/src/edge.js", import.meta.url).href;

/** Every address the page asks for answered as the cloud answers it: the API origin by its Worker, every other one by the web host Worker bound to it, which reaches it only while `reached` says so. */
async function hosted(page: Page, reached: () => boolean) {
  const { default: edgeWorker } = (await import(edgeBuild)) as { default: EdgeWorker };
  await page.route("intent://**", (route) => route.abort());
  await page.route("**/*", async (route) => {
    const asked = new Request(route.request().url(), { method: route.request().method(), headers: route.request().headers() });
    const env = { CLOUD_ENVIRONMENT: "production" as const, PUBLIC_API_ORIGIN: api, WEB_ORIGIN: web, API: { fetch: (request: Request) => (reached() ? apiWorker(request) : Promise.reject(new Error("unreachable"))) } };
    const answer = new URL(asked.url).origin === api ? await apiWorker(asked) : await edgeWorker.fetch(asked, env);
    await route.fulfill({ status: answer.status, headers: Object.fromEntries(answer.headers), body: Buffer.from(await answer.arrayBuffer()) });
  });
}

const returns: readonly (readonly [string, string])[] = [
  ["sign-in return on the App Link host", `${web}/alphaphone/auth/callback?code=sign-in-code&state=sign-in-state`],
  ["payment return on the App Link host", `${web}/alphaphone/billing/return?session=checkout-1`],
  ["Google connection finished: connected, nothing left to do", `${api}/api/v1/oauth/google/callback?state=connect-state&code=connect-code`],
  ["payment finished", `${api}/api/v1/subscriptions/checkout/payer?outcome=paid`],
  ["payment canceled", `${api}/api/v1/subscriptions/checkout/payer?outcome=canceled`],
  ["an address over plain http: not found", "http://cloud.alphaphone.dev/alphaphone/auth/callback"],
  ["another host's address: not found", "https://elsewhere.alphaphone.dev/alphaphone/auth/callback"],
  ["an API route on the App Link host: not found", `${web}/api/v1/user`],
  ["an address the API Worker does not serve: not found", `${web}/alphaphone/nothing-here`],
];

/** A return state as the app makes one: 43 URL-safe characters. */
const state = "Qm9vdHN0cmFwLWNsb3VkLWRlbGVnYXRpb24tc3RhdGU";

const delegations: readonly (readonly [string, string])[] = [
  ["a well-formed return: Continue in Alpha Phone", `?state=${state}&code=consent-code-1`],
  ["the authorization cancelled", `?state=${state}&error=access_denied&error_description=The+owner+declined`],
  ["a return link that is invalid", `?state=short&code=consent-code-1`],
  ["a code and an error both: invalid", `?state=${state}&code=consent-code-1&error=access_denied`],
  ["the page reopened with an empty query", ""],
];

/** Settings, and the Account sheet opened from its Account row once it names the account. */
async function accountSheet({ page, open }: Capture) {
  page.setDefaultTimeout(90_000);
  await open("Settings");
  await page.locator("button[data-settings-row='account']").getByText("owner@alpha.test").waitFor();
}

const reach: Citation = 'spec/cloud/index.md, "Story: Reach my account\'s services from the app"';
const operated = (story: string, why: string) => ({ story: story as Citation, why });

export const cloud: AreaFlows = {
  area: "cloud",
  flows: [
    {
      id: "return-pages",
      title: "Back to Alpha from the browser, through the App Link host",
      from: "nowhere",
      stories: ['spec/cloud/rollout.md, "Story: Bring me back to the app when its link did not open"'],
      async run({ page, shot }) {
        let reached = true;
        await hosted(page, () => reached);
        for (const [label, address] of returns) {
          await page.goto(address);
          await shot(label);
        }
        reached = false;
        await page.goto(`${web}/alphaphone/auth/callback?code=sign-in-code&state=sign-in-state`);
        await shot("the API Worker unreachable: try again in 30 seconds");
      },
    },
    {
      id: "delegation-return",
      title: "Alpha's own return page after a provider's consent",
      device: "browser",
      from: "launch",
      stories: ['spec/cloud/index.md, "Story: Come back to Alpha after authorizing a connection in my browser"'],
      async run({ page, shot }) {
        const origin = new URL(page.url()).origin;
        for (const [label, query] of delegations) {
          await page.goto(`${origin}/delegation-return.html${query}`);
          await page.locator("#message").waitFor();
          await shot(label);
        }
      },
    },
    {
      id: "account-services",
      title: "My account, plan and referral, read from Alpha Cloud",
      world: (world) => { world.redemption = { calls: [], referral: { code: "3FA91C07BE", total_referrals: 2, is_active: true } }; },
      stories: [reach],
      async run(capture) {
        const { page, shot } = capture;
        await accountSheet(capture);
        await shot("Settings: the Account row names the account");
        await page.locator("button[data-settings-row='account']").click();
        await page.getByLabel("Cloud plan").waitFor();
        await shot("the account's balance and plan");
        await page.getByRole("dialog").getByText("View plans").click();
        await page.getByLabel("Plans").waitFor();
        await shot("the plans Alpha Cloud offers");
        await page.getByRole("dialog").getByText("Redeem code").click();
        await page.getByRole("dialog").getByText("Referral", { exact: true }).click();
        await page.getByRole("button", { name: "Show my referral code" }).click();
        await page.waitForTimeout(1500);
        const sheet = await page.getByRole("dialog").boundingBox();
        if (sheet !== null) await page.mouse.move(sheet.x + sheet.width / 2, sheet.y + sheet.height / 2);
        await page.mouse.wheel(0, 2000);
        await page.waitForTimeout(300);
        await shot("my referral code");
      },
    },
    {
      id: "services-on-the-phone",
      title: "Maps, Gmail and Calendar, reached through the phone",
      stories: [reach],
      async run({ page, shot, open, press }) {
        page.setDefaultTimeout(90_000);
        await open("Maps");
        const field = page.locator('input[aria-label="Search Maps"]');
        await field.click();
        await field.fill("harbour");
        await field.press("Enter");
        await page.getByRole("button", { name: "Harbour Cafe" }).first().waitFor();
        await shot("Maps: places found through Alpha Cloud");
        await press("home");
        await open("Inbox");
        await page.locator("ul[aria-label='Email messages'] button").first().waitFor();
        await shot("Inbox: Gmail read through the connected Google account");
        await press("home");
        await open("Calendar");
        await page.getByRole("button", { name: /^Choose date/ }).first().waitFor();
        await page.waitForTimeout(2500);
        await shot("Calendar: the agent's Google Calendar read");
      },
    },
    {
      id: "held-back",
      title: "A request held back for the mail lease reads as a sign-in",
      stories: [reach],
      phone: (world) => {
        world.mailLease.held = false;
      },
      async run({ page, shot, open }) {
        page.setDefaultTimeout(90_000);
        await open("Inbox");
        const again = page.getByRole("button", { name: /Connect Eliza Cloud|Reconnect Gmail/ }).first();
        await again.waitFor();
        await shot("Inbox: sign in once more for mail");
        await again.click();
        await page.locator("ul[aria-label='Email messages'] button").first().waitFor();
        await shot("signed in for mail: the list is read");
      },
    },
    {
      id: "google-connection",
      title: "Google consent needs the mail lease and changing mail needs the account session",
      stories: [reach],
      world: (world) => {
        world.inbox.google = undefined;
        world.inbox.consent = { authUrl: "https://accounts.google.com/o/oauth2/v2/auth?state=alpha-capture", requests: [], opened: [] };
      },
      phone: (world) => {
        world.mailLease.session = false;
        world.inbox.consent = { authUrl: "https://accounts.google.com/o/oauth2/v2/auth?state=alpha-capture", requests: [], opened: [] };
      },
      async run({ page, shot, open, onPhone, world, press, home }) {
        page.setDefaultTimeout(90_000);
        const list = page.locator("ul[aria-label='Email messages'] button").first();
        await open("Inbox");
        const connect = page.getByRole("button", { name: "Connect Gmail" }).first();
        await connect.waitFor();
        await shot("Google not connected: Connect Gmail");
        await onPhone((phone) => { phone.mailLease.held = false; });
        await connect.click();
        await page.waitForTimeout(800);
        await shot("without a mail lease the phone holds back Google consent");
        await page.waitForTimeout(8000);
        await onPhone((phone) => {
          if (phone.mailLease.heldBack === 0 || phone.inbox.consent?.opened.length !== 0) throw new Error("Consent was not blocked by the missing mail lease");
          phone.mailLease.held = true;
        });
        const requests = () => world.inbox.consent?.requests.length;
        if (requests() !== 0) throw new Error("Google consent reached Cloud without a mail lease");
        await shot("no consent request after waiting");
        await connect.click();
        await page.waitForTimeout(2500);
        await onPhone((phone) => {
          if (phone.inbox.consent?.opened.length !== 1) throw new Error("Expected one Google consent page after restoring the mail lease");
        });
        if (requests() !== 1) throw new Error("Expected one Google consent request after restoring the mail lease");
        await shot("with the mail lease restored, Google consent opens once");
        world.inbox.google = { email: "owner@gmail.test", connection: "grant-2", capabilities: ["google.basic_identity", "google.calendar.read", "google.calendar.write", "google.gmail.triage", "google.gmail.send", "google.gmail.manage"] };
        await press("home");
        await home();
        await open("Inbox");
        await list.waitFor();
        await shot("Google connected: its mail is read");
        const row = await list.boundingBox();
        if (row === null) throw new Error("Inbox draws no message");
        const y = row.y + row.height / 2;
        await page.mouse.move(row.x + row.width - 30, y);
        await page.mouse.down();
        await page.mouse.move(row.x + row.width - 200, y, { steps: 10 });
        await page.mouse.up();
        await page.locator("[role=dialog], [role=alertdialog]").last().getByRole("button", { name: "Yes", exact: true }).last().click();
        await page.waitForTimeout(13_000);
        if (world.inbox.changes.length !== 0) throw new Error("A mail change reached Cloud without an account session");
        await shot("a mail change held back for want of the account session");
        await press("home");
        await home();
        await open("Settings");
        await page.locator("button[data-settings-row='account']").click();
        const account = page.getByRole("dialog", { name: "Account" });
        await account.getByRole("tab", { name: "Google" }).click();
        const google = account.getByRole("tabpanel", { name: "Google" });
        await google.getByRole("button", { name: "Connect Google", exact: true }).waitFor();
        await google.getByRole("button", { name: "Connect Drive for reading", exact: true }).waitFor();
        await shot("Settings shows the Google connection and separate Drive permissions");
      },
    },
    {
      id: "held-back-calendar",
      title: "A calendar read held back for the mail lease",
      stories: [reach],
      phone: (world) => {
        world.mailLease.held = false;
      },
      async run({ page, shot, open }) {
        page.setDefaultTimeout(90_000);
        await open("Calendar");
        await page.getByRole("button", { name: /^Choose date/ }).first().waitFor();
        await page.waitForTimeout(4000);
        await shot("Calendar while the phone has no mail lease");
      },
    },
  ],
  unshown: [
    operated('spec/cloud/index.md, "Story: Know which cloud the app talks to"', "the API origin and App Link host of each environment are named in @repo/deployment and the cloud profile, and the page shows no host: every screen that reaches the cloud reads only Alpha Cloud's answers"),
    operated('spec/cloud/index.md, "Story: Register Alpha\'s app with the cloud"', "the registration lives in the cloud's profile and the App Links statement; the phone shows only that sign-in returns to Alpha (captured under account)"),
    operated('spec/cloud/index.md, "Story: Operate Alpha\'s own cloud"', "operator work: completing and deploying the profile at the hosted origins, run from the operator CLI, never on the phone"),
    operated('spec/cloud/local.md, "Story: Check Alpha\'s contract on my computer"', "a developer command on a computer (the local cloud and its gates), with no page"),
    operated('spec/cloud/provisioning.md, "Story: Bring a deployment up, one confirmed step at a time"', "operator commands that provision Cloudflare, with no page"),
    operated('spec/cloud/rollout.md, "Story: Deploy an environment without reading a secret into the repository"', "an operator deploy command, with no page"),
    operated('spec/cloud/rollout.md, "Story: Keep every secret private and fitting its environment"', "a secrets file on the operator's machine, with no page"),
    operated('spec/cloud/rollout.md, "Story: Create an environment\'s Cloudflare resources once"', "an operator provisioning command, with no page"),
    operated('spec/cloud/rollout.md, "Story: Render a deployment only when it is provisioned"', "Wrangler configuration written by an operator command, with no page"),
    operated('spec/cloud/rollout.md, "Story: Serve one reviewed profile from the API Worker"', "the API Worker's answer to the phone's profile read; a phone told to try again is captured under platform"),
    operated('spec/cloud/rollout.md, "Story: Tell whether a deployed environment is ready"', "an operator smoke check over the network, with no page"),
  ],
};
