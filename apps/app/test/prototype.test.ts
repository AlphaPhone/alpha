import { pathToFileURL } from "node:url";
import { type Browser, chromium, type Page } from "playwright";
import { afterAll, beforeAll, expect, it, onTestFinished } from "vitest";
import { undoWindow } from "../gen/app__calendar.ts";
import { quickDispatch, quickResult } from "../gen/app__calendar__editor.ts";
import { touch } from "./capture/flows/shell.ts";

let browser: Browser;
beforeAll(async () => { browser = await chromium.launch(); });
afterAll(async () => { await browser?.close(); });

async function selectNativeBuild(page: Page) {
  await page.locator('[data-proto-id="proto-build"]').click();
  await page.locator("main[data-native-suite]").waitFor({ state: "visible" });
}

async function preview(file: string) {
  const page = await browser.newPage({ viewport: { width: 375, height: 812 } });
  const errors: string[] = [];
  page.on("pageerror", (error) => errors.push(error.message));
  onTestFinished(async () => {
    await page.close();
    expect(errors).toEqual([]);
  });
  const root = pathToFileURL(import.meta.dirname + "/../../../prototype/");
  await page.goto(new URL(file + ".html", root).href);
  const phone = page.getByRole("main");
  const action = (name: string) => phone.locator(`[data-story][data-quint="${name}"]`);
  const scenario = (name: string) => page.getByRole("combobox", { name: "State scenario" }).selectOption(name);
  const submit = async (text: string) => {
    await page.locator('[data-proto-id="proto-ask-alpha"]').click();
    const prompt = phone.getByRole("textbox", { name: "Ask Alpha" });
    await prompt.fill(text);
    await prompt.press("Enter");
  };
  const ask = async (text: string) => {
    await submit(text);
    const answer = await phone.locator("[data-screen-reply]").last().innerText();
    await phone.getByRole("button", { name: "Minimize Ask Alpha" }).click();
    return answer;
  };
  return { action, ask, submit, phone, page, scenario };
}

const accountBuilds = ["launcher", "native"] as const;
const referralStory = 'spec/app/account/codes.md, "Story: Share or apply a referral"';

async function billingPreview(build: (typeof accountBuilds)[number]) {
  const account = await preview("account");
  const { page } = account;
  await page.clock.install({ time: new Date("2026-01-01T00:00:00Z") });
  if (build === "native") await selectNativeBuild(page);
  else await page.reload();
  await page.clock.pauseAt(new Date("2026-01-01T01:00:00Z"));
  return account;
}

it.each(accountBuilds)('Keeps the %s referral and drafts on the reviewed page (spec/app/account/codes.md, "Leaving or refreshing the account page retires its referral without changing a submission")', async (build) => {
  const { phone, action, scenario } = await billingPreview(build);
  await scenario("no-plan");
  const own = phone.getByText("ALPHA-ALEX-42", { exact: true });
  const read = phone.getByRole("button", { name: "Show my referral code", exact: true })
    .and(phone.locator(`[data-story='${referralStory}'][data-quint="readReferral"]`));
  const friend = phone.getByPlaceholder("Friend's referral code");
  const gift = phone.getByPlaceholder("Gift code");
  expect(await own.count()).toBe(0);
  for (const leave of ["refresh", "navigate"]) {
    await read.click();
    expect(await own.isVisible()).toBe(true);
    await friend.fill("FRIEND-2026");
    await gift.fill("GIFT-50");
    if (leave === "refresh") await action("retireReferral").click();
    else {
      await phone.getByRole("tab", { name: "Overview" }).click();
      await phone.getByRole("tab", { name: "Billing" }).click();
    }
    expect(await own.count()).toBe(0);
    expect(await friend.inputValue()).toBe("");
    expect(await gift.inputValue()).toBe("");
  }
  await read.click();
  await phone.getByRole("tab", { name: "Overview" }).click();
  await action("askSignOut").click();
  await phone.locator('[data-proto-id="confirm-ok-btn"]').click();
  await phone.getByRole("button", { name: "Sign in", exact: true }).click();
  await phone.getByPlaceholder("name@example.com").fill("another@example.com");
  await phone.getByRole("button", { name: "Send code", exact: true }).click();
  await phone.getByPlaceholder("000000").fill("123456");
  await phone.getByRole("button", { name: "Verify", exact: true }).click();
  await phone.getByPlaceholder("Authenticator 6-digit code").fill("654321");
  await phone.getByRole("button", { name: "Confirm second factor" }).click();
  await phone.getByRole("tab", { name: "Billing" }).click();
  expect(await phone.locator('[data-proto-id="billing-standing-card"]').isVisible()).toBe(true);
  expect(await own.count()).toBe(0);
  expect(await action("readReferral").count()).toBe(0);
});

it.each(accountBuilds)('Keeps an interrupted %s sample reserved after checking the plan (spec/app/account/codes.md, "After a lost referral answer or an interrupted submission, the plan check never releases that same code")', async (build) => {
  const { phone, action, scenario } = await billingPreview(build);
  await scenario("no-plan");
  const friend = phone.getByPlaceholder("Friend's referral code");
  const gift = phone.getByPlaceholder("Gift code");
  const apply = phone.getByRole("button", { name: "Apply", exact: true })
    .and(phone.locator(`[data-story='${referralStory}'][data-quint="applyReferral"]`));
  const redeem = phone.getByRole("button", { name: "Redeem code", exact: true })
    .and(phone.locator(`[data-story='spec/app/account/codes.md, "Story: Redeem a code"'][data-quint="redeem"]`));
  await friend.fill("FRIEND-2026");
  await apply.click();
  expect(await friend.inputValue()).toBe("");
  expect(await redeem.isDisabled()).toBe(true);
  expect(await action("reviewPlan").count()).toBe(0);
  await phone.getByRole("tab", { name: "Overview" }).click();
  await phone.getByRole("tab", { name: "Billing" }).click();
  await action("planAnswered").click();
  await friend.fill(" friend-2026 ");
  await apply.click();
  expect(await action("planAnswered").count()).toBe(0);
  await gift.fill("GIFT-50");
  await redeem.click();
  expect(await gift.inputValue()).toBe("");
  expect(await apply.isDisabled()).toBe(true);
  await scenario("signed-out");
  await scenario("no-plan");
  await friend.fill("FRIEND-2026");
  await apply.click();
  expect(await action("planAnswered").isVisible()).toBe(true);
});

it.each(accountBuilds)('Keeps the current plan on returning from the %s billing portal (spec/app/account/billing.md, "Only the signed-in owner can open the billing portal for an eligible account")', async (build) => {
  const { phone, page, action } = await billingPreview(build);
  await phone.getByRole("tab", { name: "Billing" }).click();
  const plan = phone.locator('[data-proto-id="billing-standing-card"]');
  const current = await plan.textContent();
  expect(current).toContain("Alpha Pro");
  const manage = phone.getByRole("button", { name: "Manage billing" });
  await manage.click();
  const code = phone.getByPlaceholder("6-digit code");
  await code.fill("123456");
  await phone.getByRole("tab", { name: "Overview" }).click();
  await phone.getByRole("tab", { name: "Billing" }).click();
  await manage.click();
  expect(await code.inputValue()).toBe("");
  await code.fill("123456");
  await phone.getByRole("button", { name: "Verify", exact: true }).click();
  expect(await action("resumed").count()).toBe(0);
  await action("manageBilling").click();
  expect(await manage.count()).toBe(0);
  expect(await phone.getByRole("button", { name: "Apply", exact: true }).isDisabled()).toBe(true);
  await action("resumed").click();
  await manage.waitFor();
  await manage.click();
  expect(await action("resumed").count()).toBe(1);
  await page.clock.fastForward(1_801_000);
  expect(await action("resumed").count()).toBe(0);
  expect(await plan.textContent()).toBe(current);
  expect(await action("checkPayment").count()).toBe(0);
  await page.clock.fastForward(1_801_000);
  await manage.click();
  expect(await code.inputValue()).toBe("");
});

it.each(accountBuilds)('Requires the %s owner to verify and confirm changes to the exact plan (spec/app/account/change.md, "Story: Change or cancel my plan")', async (build) => {
  const { page, phone, action } = await billingPreview(build);
  const tap = (name: string) => phone.getByRole("button", { name, exact: true }).click();
  const code = phone.getByLabel("Confirmation code", { exact: true });
  await phone.getByRole("tab", { name: "Billing" }).click();
  await action("askCancel").click();
  await action("cancelPlan").click();
  await action("askToVerify").click();
  await code.fill("000000");
  await tap("Verify code");
  expect(await action("cancelPlan").count()).toBe(0);
  await code.fill("123456");
  await tap("Verify code");
  await action("cancelPlan").click();
  expect(await action("reviewChange").count()).toBe(0);
  await action("keepPlan").click();
  await action("reviewChange").click();
  await tap("Not now");
  await action("reviewChange").click();
  await page.clock.fastForward(61_000);
  expect(await action("confirmChange").count()).toBe(0);
  await action("reviewChange").click();
  await action("confirmChange").click();
  const plan = phone.locator('[data-proto-id="billing-standing-card"]');
  expect(await plan.textContent()).toContain("Alpha Pro");
  expect(await plan.textContent()).toContain("Changes to Plus at renewal");
  expect(await action("reviewChange").count()).toBe(0);
});

it.each(accountBuilds)('Keeps one %s subscription reserved until Cloud confirms it (spec/app/account/billing.md, "Story: Pay in the browser"; spec/app/account/billing.md, "Story: Keep billing to its sign-in")', async (build) => {
  const { phone, page, action, scenario } = await billingPreview(build);
  await scenario("no-plan");
  const tab = (name: string) => phone.getByRole("tab", { name, exact: true });
  const selected = action("reviewPlan").and(phone.getByRole("button", { name: /^Subscribe to Plus/ }));
  const plan = phone.locator('[data-proto-id="billing-standing-card"]').getByRole("heading");
  const pending = phone.locator('[data-proto-id="billing-waiting-stripe"]').getByRole("status");
  const held = async () => {
    expect(await plan.textContent()).toBe("No plan");
    for (const name of ["reviewPlan", "choosePlan", "resumed", "checkPayment"]) expect(await action(name).count()).toBe(0);
    expect(await phone.getByRole("button", { name: "Redeem code" }).isDisabled()).toBe(true);
  };
  expect(await selected.textContent()).toContain("$30/mo");
  expect(await phone.getByRole("button", { name: /^Subscribe to Pro/ }).textContent()).toContain("$100/mo");
  await selected.click();
  expect(await phone.locator('[data-proto-id="billing-purchase-review"]').textContent()).toContain("$30.00");
  await tab("Overview").click();
  await tab("Billing").click();
  expect(await action("choosePlan").count()).toBe(0);
  await selected.click();
  await action("choosePlan").click();
  expect(await pending.textContent()).toBe("Opening Stripe…");
  await held();
  await page.clock.runFor(3000);
  await action("resumed").click();
  expect(await plan.textContent()).toBe("No plan");
  expect(await action("reviewPlan").count()).toBe(0);
  await action("checkPayment").click();
  await held();
  await page.clock.runFor(3000);
  expect(await plan.textContent()).toContain("Alpha Plus");
  expect(await pending.count()).toBe(0);
  expect(await phone.getByRole("button", { name: "Manage billing" }).count()).toBe(1);

  await scenario("no-plan");
  await selected.click();
  await action("choosePlan").click();
  await tab("Overview").click();
  await page.clock.runFor(3000);
  await tab("Billing").click();
  await held();
  await page.clock.fastForward(86_400_000);
  await selected.click();
  await action("choosePlan").click();
  await page.clock.fastForward(1_801_000);
  await held();
  await scenario("no-plan");
  await page.clock.runFor(3000);
  expect(await pending.count()).toBe(0);
  await selected.click();
  await action("choosePlan").click();
  await page.clock.runFor(3000);
  await action("resumed").click();
  await action("checkPayment").click();
  await tab("Overview").click();
  await action("askSignOut").and(phone.getByRole("button", { name: "Sign out", exact: true })).click();
  await phone.getByRole("dialog", { name: "Sign out of Alpha?" }).getByRole("button", { name: "Sign out", exact: true }).click();
  await page.clock.runFor(3000);
  await tab("Billing").click();
  expect(await pending.count()).toBe(0);
  expect(await plan.count()).toBe(0);
  expect(await action("reviewPlan").count()).toBe(0);
});

it.each(accountBuilds)('Keeps the %s SIM read separate from EID and private for the visit (spec/app/settings/carrier.md, "Story: Read what my carrier needs to activate a SIM")', async build => {
  const { page, phone, ask, action } = await preview("index");
  if (build === "native") await selectNativeBuild(page);
  await page.getByRole("combobox", { name: "Jump to app" }).selectOption("Settings");
  if (build === "launcher") await phone.locator('[data-proto-id="settings-row-general"]').click();
  const open = phone.locator('[data-proto-id="gen-carrier-row"]');
  if (build === "native") expect(await open.getAttribute("data-native-control")).toBeNull();
  await open.click();
  const ids = phone.locator('[data-proto-id="carrier-identifiers"]');
  const eid = phone.locator('[data-proto-id="carrier-id-eid"]');
  expect(await ids.count()).toBe(0);
  expect(await action("askEid").count()).toBe(0);
  await action("showIdentifiers").click();
  await ids.waitFor();
  expect(await ids.innerText()).toContain("Access denied by Android");
  expect(await action("copyValue").count()).toBe(2);
  expect(await eid.count()).toBe(0);
  expect(await ask("What controls are visible")).toContain("can’t use this screen");
  await action("askEid").click();
  await eid.click();
  expect(await phone.locator('[data-proto-id="toast-active"]').innerText()).toBe("Copied");
  expect(await action("copyValue").count()).toBe(3);
  await phone.locator('[data-act="sys-back"]').click();
  await open.click();
  expect(await ids.count()).toBe(0);
  await action("showIdentifiers").click();
  await page.evaluate(() => window.dispatchEvent(new Event("blur")));
  expect(await action("showIdentifiers").innerText()).toContain("Show identifiers");
  expect(await ids.count()).toBe(0);
});

it('Keeps a failed carrier read private and allows a retry (spec/app/settings/carrier.md, "A read can fail")', async () => {
  const { page, phone, action, scenario } = await preview("index");
  await selectNativeBuild(page);
  await scenario("carrier-error");
  await page.getByRole("combobox", { name: "Jump to app" }).selectOption("Settings");
  await phone.locator('[data-proto-id="gen-carrier-row"]').click();
  await action("showIdentifiers").click();
  await phone.getByText("Read unavailable", { exact: true }).waitFor();
  expect(await action("copyValue").count()).toBe(0);
  expect(await action("askEid").count()).toBe(0);
  expect(await action("showIdentifiers").isEnabled()).toBe(true);
});

it('Separates reported device settings from unconfirmed choices (spec/app/settings/preferences.md, "Story: Check which device settings took effect")', async () => {
  const { phone, page, scenario } = await preview("index");
  await selectNativeBuild(page);
  await page.getByRole("combobox", { name: "Jump to app" }).selectOption("Settings");
  await phone.locator('[data-page="DevicePrivacy"]').click();
  const smooth = phone.getByRole("switch", { name: "Smooth display" });
  const hours = phone.locator('[data-act="os-reboot"][data-hours="18"]');
  expect(await smooth.getAttribute("aria-checked")).toBe("false");
  await smooth.click();
  await phone.getByText("Peak refresh rate set to 90 Hz").waitFor();
  expect(await smooth.getAttribute("aria-checked")).toBe("true");
  await smooth.click();
  await phone.getByText("Peak refresh rate set to 60 Hz").waitFor();
  await hours.click();
  expect(await hours.getAttribute("aria-pressed")).toBe("true");
  await phone.getByText("Preference only. This build does not restart your phone after inactivity.").waitFor();
  await phone.locator('[data-act="os-reboot"][data-hours="0"]').click();
  await scenario("display-60");
  expect(await smooth.isDisabled()).toBe(true);
  await scenario("display-access");
  await smooth.click();
  expect(await smooth.getAttribute("aria-checked")).toBe("false");
  await scenario("device-unconfirmed");
  await smooth.click();
  await phone.getByText("Peak setting unavailable. This display supports up to 90 Hz.").waitFor();
  expect(await smooth.getAttribute("aria-checked")).toBe("false");
  await hours.click();
  expect(await hours.getAttribute("aria-pressed")).toBe("false");
});

it('Keeps offline native redaction choices with their owner (spec/app/settings/localPii.md, "Story: Enable or disable local PII redaction and load or unload its model")', async () => {
  const { phone, page, scenario, action } = await preview("index");
  await selectNativeBuild(page);
  const settings = async (state: string) => {
    await scenario(state);
    await page.getByRole("combobox", { name: "Jump to app" }).selectOption("Settings");
    const privacy = phone.locator('[data-page="DevicePrivacy"]');
    if (await privacy.count()) await privacy.click();
  };
  const toggle = phone.getByRole("switch", { name: "Local PII redaction" });
  await settings("offline");
  expect(await toggle.count()).toBe(0);
  await action("setEnabled").and(phone.getByRole("button", { name: "Turn on local redaction" })).click();
  await toggle.click();
  expect(await toggle.getAttribute("aria-checked")).toBe("false");
  await settings("loading");
  expect(await action("setEnabled").count()).toBe(0);
  await settings("happy");
  expect(await toggle.getAttribute("aria-checked")).toBe("false");
  await settings("signed-out");
  expect(await toggle.count()).toBe(0);
  await phone.getByRole("button", { name: "Leave local redaction off" }).click();
  await toggle.click();
  expect(await toggle.getAttribute("aria-checked")).toBe("true");
  await settings("offline");
  expect(await toggle.getAttribute("aria-checked")).toBe("false");
  await settings("happy");
  await phone.getByText("Local scanning is off. Secret protection stays on.").waitFor();
});

it('Offers retry without claiming protection after a failed load (spec/app/settings/localPii.md, "Story: Enable or disable local PII redaction and load or unload its model")', async () => {
  const { phone, page, scenario } = await preview("index");
  await selectNativeBuild(page);
  await scenario("pii-retry");
  const ready = phone.getByText("Hides personal details on this phone before cloud requests.");
  expect(await ready.count()).toBe(0);
  await phone.getByText("Local protection hasn’t been confirmed.").waitFor();
  const retry = phone.getByRole("button", { name: "Retry loading the model" });
  await retry.click();
  await ready.waitFor();
  expect(await retry.count()).toBe(0);
});

it('Keeps See screen with the owner and withholds native Ask Alpha reads and presses while off (spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"; spec/app/control/index.md, "Story: Control a third-party app within an owner-approved lease")', async () => {
  const { ask, phone, page, scenario, submit } = await preview("index");
  await selectNativeBuild(page);
  await page.getByRole("combobox", { name: "Jump to app" }).selectOption("Settings");
  await phone.locator('[data-page="PhoneUse"]').click();
  const sharing = phone.getByRole("switch", { name: "See screen" });
  expect(await ask("Press See screen")).toContain("couldn’t find");
  expect(await sharing.getAttribute("aria-checked")).toBe("true");
  await sharing.click();
  expect(await ask("What controls are visible")).toContain("Turn on See screen");
  expect(await ask("Which fields are visible?")).toContain("Turn on See screen");
  expect(await ask("List the visible fields")).toContain("Turn on See screen");
  expect(await ask("Press Back")).toContain("Turn on See screen");
  const local = "Fill Message Alpha with private text";
  await submit(local);
  expect(await phone.getByRole("textbox", { name: "Ask Alpha" }).inputValue()).toBe(local);
  await phone.getByRole("button", { name: "Minimize Ask Alpha" }).click();
  expect(await sharing.getAttribute("aria-checked")).toBe("false");
  await scenario("control-lease");
  const stop = phone.locator('[data-proto-id="ctrl-stop-btn"]');
  await stop.click();
  expect(await stop.count()).toBe(0);
  await page.getByRole("combobox", { name: "Jump to app" }).selectOption("Settings");
  expect(await sharing.getAttribute("aria-checked")).toBe("false");
  await sharing.click();
  expect(await ask("Describe this screen")).toContain("Phone Use");
  for (const app of ["Telegram", "Slack", "Signal"]) {
    await page.getByRole("combobox", { name: "Jump to app" }).selectOption(app);
    if (app !== "Signal") {
      expect(await ask("Which tab is selected?")).toContain("can’t use this screen");
      await phone.locator(".view-layer").getByRole("button", { name: "Decline", exact: true }).click();
    }
    expect(await ask("Which tab is selected?")).toContain("“All”");
    await submit("Press Unread");
    expect(await ask("Which tab is selected?")).toContain("“Unread”");
    expect(await ask("Which buttons are available?")).not.toContain("Unread");
    expect(await ask("Press Unread")).toContain("couldn’t find");
    await submit("Press All");
    expect(await ask("What controls are visible?")).toContain("All (selected)");
  }
});

it('Opens a reminder by its current position in the overview, search and All without moving a draft (spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"; spec/app/reminders/editor.md, "Story: Create and edit a reminder safely")', async () => {
  const { ask, phone, page, submit } = await preview("index");
  await page.getByRole("combobox", { name: "Jump to app" }).selectOption("Reminders");
  const quick = phone.getByRole("textbox", { name: "Quick add reminder" });
  const second = phone.getByRole("button", { name: /Review Q1 hardware BOM/ }).and(phone.locator('[data-act="rem-open-editor"]'));
  const openAt = async (position: number) => {
    await second.evaluate(row => row.scrollIntoView({ block: "center" }));
    const visible = await ask("What controls are visible");
    const open = "Open reminder in position " + position;
    expect(visible).toContain(open);
    expect(visible).not.toMatch(/hardware BOM|module pricing|battery report|curve CSV|dry cleaning|Ticket #418/);
    await submit("Press " + open);
    expect(await phone.getByRole("textbox", { name: "Title" }).inputValue()).toBe("Review Q1 hardware BOM");
    expect(await phone.getByRole("textbox", { name: "Notes" }).inputValue()).toBe("Check camera module pricing.");
    expect(await ask("What controls are visible")).not.toMatch(/hardware BOM|module pricing/);
    await submit("Press Back");
  };
  await openAt(2);
  await submit("Press New reminder");
  const date = phone.getByLabel("Due date", { exact: true });
  const time = phone.getByLabel("Due time", { exact: true });
  await submit("Press Afternoon (1 PM)");
  expect(await date.inputValue()).toBe("2026-12-09");
  expect(await time.inputValue()).toBe("13:00");
  await submit("Press Next week");
  expect(await date.inputValue()).toBe("2026-12-16");
  await submit("Press Next week");
  await phone.getByRole("button", { name: "Open Ask Alpha" }).click();
  expect(await phone.locator("[data-screen-reply]").last().innerText()).toContain("Pressed “Next week”");
  await phone.getByRole("button", { name: "Minimize Ask Alpha" }).click();
  await submit("Fill Due time with 14:30");
  await phone.getByRole("button", { name: "Approve" }).click();
  expect(await time.inputValue()).toBe("14:30");
  await submit("Press Back");
  await quick.fill("Private errand");
  await second.evaluate(row => row.scrollIntoView({ block: "center" }));
  expect(await ask("What controls are visible")).not.toMatch(/Private errand|hardware BOM|Open reminder in position/);
  expect(await ask("Press Open reminder in position 2")).toContain("couldn’t find");
  expect(await quick.inputValue()).toBe("Private errand");
  await quick.fill("");
  const search = phone.getByRole("textbox", { name: "Search reminders" });
  await search.fill(" ");
  expect(await ask("What controls are visible")).not.toContain("Open reminder in position");
  await submit("Fill Search reminders with module pricing");
  await openAt(1);
  expect(await search.inputValue()).toBe("module pricing");
  await search.fill("");
  await submit("Press All");
  await openAt(2);
  await quick.fill("Private errand");
  expect(await ask("What controls are visible")).not.toMatch(/Private errand|hardware BOM|Open reminder in position/);
});

it('Reviews an ordinal on the native List page and changes the unsaved reminder without reporting list names (spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', async () => {
  const { ask, phone, page, submit } = await preview("index");
  await selectNativeBuild(page);
  await page.getByRole("combobox", { name: "Jump to app" }).selectOption("Reminders");
  await phone.locator('[data-proto-id="rem-list-default"]').click();
  const quick = phone.getByRole("textbox", { name: "New reminder..." });
  await quick.fill("Private errand");
  for (const [day, state] of [["Tomorrow", "Today (off), Tomorrow (on)"], ["Today", "Today (on), Tomorrow (off)"], ["Today", "Today (off), Tomorrow (off)"]] as const) {
    await submit("Press " + day);
    await phone.getByRole("button", { name: "Approve" }).click();
    const controls = await ask("What controls are visible");
    expect(controls).toContain(state);
    expect(controls).not.toMatch(/Private errand|\bAdd\b/);
    expect(await quick.inputValue()).toBe("Private errand");
  }
  await phone.locator('[data-act="rem-back-overview"]').click();
  await phone.getByRole("button", { name: "New reminder", exact: true }).click();
  const list = phone.locator('[data-proto-id="rem-ed-opt-list"]');
  await list.click();
  const read = await ask("What controls are visible");
  expect(read).toContain("Select list in position 2");
  expect(read).not.toMatch(/Work|Groceries|Personal/);
  await submit("Press Select list in position 2");
  await phone.getByRole("button", { name: "Approve" }).click();
  await list.waitFor();
  expect(await list.innerText()).toContain("Work");
});

it('Picks a visible Browser tab by its original position in the launcher (spec/app/browser/index.md, "Story: Open, pick and close tabs"; spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', async () => {
  const { page, phone, ask, submit } = await preview("index");
  await page.getByRole("combobox", { name: "Jump to app" }).selectOption("Browser");
  const control = (id: string) => phone.locator(`[data-proto-id="${id}"]`);
  const search = phone.getByRole("searchbox", { name: "Search Google or type a URL" });
  const offer = () => ask("What controls are visible");
  const tabs = control("browser-tabs-overlay");
  await submit("Press Tabs");
  await submit("Press New tab");
  expect(await control("browser-address-input").inputValue()).toBe("");
  await page.keyboard.press("Escape");
  expect(await offer()).not.toMatch(/\bGo\b/);
  const available = await ask("Which controls are available?");
  expect(available).toContain("Search Google or type a URL (field)");
  expect(available).not.toMatch(/\bGo\b|\(disabled\)/);
  await submit("Please fill the Search Google or type a URL with tea  with roses.");
  expect(await search.inputValue()).toBe("tea  with roses.");
  expect(await offer()).not.toContain("roses");
  await submit("Tap the Clear search button.");
  expect(await search.inputValue()).toBe("");
  await submit("Fill this Search Google or type a URL with Orchard");
  expect(await search.inputValue()).toBe("Orchard");
  await submit("Fill the Search Google or type a URL field with Tea with  milk");
  expect(await search.inputValue()).toBe("Tea with  milk");
  await search.fill("local unsent words");
  const enabled = await ask("List the enabled controls");
  expect(enabled).toContain("Clear search");
  expect(enabled).not.toMatch(/\bGo\b|local unsent words/);
  await submit("Press Tabs");
  const onBlank = await offer();
  expect(onBlank).toContain("Open tab in position 1");
  expect(onBlank).not.toMatch(/position [234]|Alpha Phone|Private|Sign In|local unsent|alpha\.local|bank\.example/);
  await submit("Press Back to page");
  expect(await search.inputValue()).toBe("local unsent words");
  await submit("Press Tabs");
  await submit("Press Open tab in position 1");
  expect(await control("browser-article").innerText()).toContain("Alpha Phone");
  await submit("Press Tabs");
  const onPage = await offer();
  expect(onPage).toContain("Open tab in position 4");
  expect(onPage).not.toMatch(/position [123]|Alpha Phone|Private|Sign In|local unsent|alpha\.local|bank\.example/);
  const clip = await page.addStyleTag({ content: '[data-proto-id="br-tab-card-tab-4"] { transform: translateX(calc(1rem + 6px)); }' });
  expect(await offer()).not.toContain("Open tab in position 4");
  expect(await ask("Press Open tab in position 4")).toContain("couldn’t find");
  await clip.evaluate(style => { style.parentNode?.removeChild(style); });
  await page.evaluate(() => {
    document.addEventListener("click", function reorder(event) {
      if (!(event.target instanceof HTMLElement) || event.target.dataset.act !== "br-switch-tab") return;
      document.removeEventListener("click", reorder, true);
      const grid = event.target.closest(".mw-tabs-grid");
      if (grid?.firstElementChild) grid.append(grid.firstElementChild);
    }, true);
  });
  await submit("Press Open tab in position 4");
  expect(await tabs.count()).toBe(1);
  await submit("Press Open tab in position 4");
  expect(await tabs.count()).toBe(0);
  expect(await search.inputValue()).toBe("local unsent words");
});

it('Keeps a native Browser tab pick between two permitted pages and withholds a private switcher (spec/app/browser/index.md, "Picking another open tab shows it and uncovers the page"; spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', async () => {
  const { page, phone, ask, submit } = await preview("index");
  await selectNativeBuild(page);
  const jump = page.getByRole("combobox", { name: "Jump to app" });
  const control = (id: string) => phone.locator(`[data-proto-id="${id}"]`);
  const offer = () => ask("What controls are visible");
  await jump.selectOption("Browser");
  expect(await ask("Press Tabs")).toContain("couldn’t find");
  await control("br-tabs-btn").click();
  expect(await offer()).toContain("can’t use this screen");
  await control("br-tab-close-tab-3").click();
  await submit("Press New tab");
  await page.keyboard.press("Escape");
  await submit("Press Tabs");
  expect(await offer()).not.toContain("Open tab in position");
  await control("br-tab-select-tab-1").click();
  await submit("Press Tabs");
  expect(await ask("Press Open tab in position 3")).toContain("couldn’t find");
  await control("br-tab-select-tab-4").click();
  const search = control("browser-newtab-search");
  const malformed = "Type private into the “Search Google or type a URL” field";
  await submit(malformed);
  const composer = phone.getByRole("textbox", { name: "Ask Alpha" });
  expect(await composer.inputValue()).toBe(malformed);
  await composer.fill("");
  await phone.getByRole("button", { name: "Minimize Ask Alpha" }).click();
  await submit("Could you please type tea  with roses into the Search Google or type a URL field");
  expect(await search.inputValue()).toBe("tea  with roses");
  await submit("Please,enter tea  with roses. in the Search Google or type a URL field?");
  expect(await search.inputValue()).toBe("tea  with roses.");
  expect(await offer()).not.toContain("roses");
  await submit("Press Clear search");
  expect(await search.inputValue()).toBe("");
  await search.fill("https://docs.elizaos.ai/vibestack");
  await search.press("Enter");
  await submit("Press Tabs");
  const offered = await offer();
  expect(offered).toContain("Open tab in position 1");
  expect(offered).not.toMatch(/position [23]|Alpha Phone|Vibestack|Sign In|alpha\.local|bank\.example/);
  await page.evaluate(() => {
    document.addEventListener("click", function retarget(event) {
      if (!(event.target instanceof HTMLElement) || event.target.dataset.act !== "br-switch-tab") return;
      document.removeEventListener("click", retarget, true);
      event.target.dataset.id = "tab-2";
    }, true);
  });
  await submit("Press Open tab in position 1");
  expect(await control("browser-tabs-overlay").count()).toBe(1);
  await submit("Press Open tab in position 1");
  expect(await control("browser-article").innerText()).toContain("Alpha Phone");
  await submit("Press Tabs");
  await submit("Press Open tab in position 3");
  expect(await control("browser-article").innerText()).toContain("Vibestack Documentation");
  const address = control("browser-address-input");
  for (let position = 4; position <= 10; position++) {
    await control("br-tabs-btn").click();
    await control("br-tabs-new").click();
    await address.fill(position === 9 ? "https://news.ycombinator.com/item?id=42091" : "https://docs.elizaos.ai/vibestack");
    await address.press("Enter");
  }
  await page.setViewportSize({ width: 375, height: 600 });
  await submit("Press Tabs");
  const firstRows = await offer();
  expect(firstRows).toContain("Open tab in position 3");
  expect(firstRows).not.toMatch(/position (?:1|2|9)\b/);
  expect(await ask("Press Open tab in position 1")).toContain("couldn’t find");
  const revealNinth = () => control("br-tab-card-tab-10").evaluate(card => card.scrollIntoView({ block: "center" }));
  await revealNinth();
  const lastRows = await offer();
  expect(lastRows).toContain("Open tab in position 9");
  expect(lastRows).not.toMatch(/position 10|Vibestack|Show HN|ycombinator|elizaos|42091/);
  await page.evaluate(() => {
    document.addEventListener("click", function scrollAway(event) {
      if (!(event.target instanceof HTMLElement) || event.target.dataset.act !== "br-switch-tab") return;
      document.removeEventListener("click", scrollAway, true);
      event.target.closest(".screen-scroll")?.scrollTo(0, 0);
    }, true);
  });
  await submit("Press Open tab in position 9");
  expect(await control("browser-tabs-overlay").count()).toBe(1);
  await revealNinth();
  await submit("Press Open tab in position 9");
  expect(await control("browser-article").innerText()).toContain("Local-first formal specs");
  await jump.selectOption("Settings");
  await phone.locator('[data-page="DevicePrivacy"]').click();
  await phone.getByRole("switch", { name: "Browser page for Alpha" }).click();
  await jump.selectOption("Browser");
  expect(await offer()).toContain("can’t use this screen");
});

it.each([
  { view: "Notes", match: "Readiness", title: "Launch Readiness Checklist", row: "note", privateText: /Readiness|Verify offline|Sign off calendar/i },
  { view: "Workflows", match: "Receipt", title: "Receipt Note Archiver", row: "routine", privateText: /Receipt|Archiver|Daily Morning Brief/i },
])('Searches %s privately, opens the filtered row and clears either search control (spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', async ({ view, match, title, row, privateText }) => {
  const { page, phone, submit, ask } = await preview("index");
  await page.getByRole("combobox", { name: "Jump to app" }).selectOption(view);
  const label = "Search " + view.toLowerCase();
  const search = phone.getByRole("searchbox", { name: label });
  const result = phone.getByText(title, { exact: true });
  await submit("Fill " + label + " with " + match);
  expect(await search.inputValue()).toBe(match);
  expect(await result.isVisible()).toBe(true);
  const visible = await ask("What controls are visible");
  expect(visible).not.toMatch(privateText);
  expect(visible).not.toContain("Clear search (2)");
  await submit("Press Open " + row + " in position 1");
  expect(await phone.getByRole("heading", { name: title }).isVisible()).toBe(true);
  expect(await ask("What controls are visible")).not.toMatch(privateText);
  await submit("Press Back");
  expect(await search.inputValue()).toBe(match);
  await submit("Press Clear search");
  expect(await search.inputValue()).toBe("");
  await submit("Fill " + label + " with Private missing itinerary");
  expect(await result.count()).toBe(0);
  expect(await ask("What controls are visible")).not.toContain("Private missing itinerary");
  await submit("Press Clear search (2)");
  expect(await search.inputValue()).toBe("");
  expect(await result.isVisible()).toBe(true);
  await submit("Could you please enter " + match + " in the " + label + " field");
  expect(await search.inputValue()).toBe(match);
  expect(await ask("Which fields can I fill?")).not.toMatch(privateText);
});

it.each(accountBuilds)('Opens and titles a new note in %s through Ask Alpha (spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', async build => {
  const { page, phone, submit, ask } = await preview("index");
  if (build === "native") await selectNativeBuild(page);
  await page.getByRole("combobox", { name: "Jump to app" }).selectOption("Notes");
  await submit("Could you press New note?");
  const title = phone.locator('[data-proto-id="note-ed-title"]');
  expect(await title.inputValue()).toBe("");
  expect(await ask("What fields are visible here?")).toContain("Title (field)");
  await submit("Please fill title with Weekend plans!");
  expect(await title.inputValue()).toBe("Weekend plans!");
  const body = phone.locator('[data-proto-id="note-ed-body"]');
  expect(await body.inputValue()).toBe("");
  if (build === "launcher") {
    await submit("Fill Note body with Pack snacks");
    expect(await body.inputValue()).toBe("Pack snacks");
    expect(await title.inputValue()).toBe("Weekend plans!");
    const approve = phone.locator('[data-proto-id="screen-review"]').getByRole("button", { name: "Approve" });
    await submit("Fill my Note body with Pack water");
    expect(await body.inputValue()).toBe("Pack snacks");
    await approve.click();
    await submit("Fill this Note title with Day trip");
    expect(await title.inputValue()).toBe("Weekend plans!");
    await approve.click();
    expect(await body.inputValue()).toBe("Pack water");
    expect(await title.inputValue()).toBe("Day trip");
  }
});

it('Keeps native Notes editable without offering dictation while the resident is stopped (spec/app/voice/index.md, "Using the transcript fills the field dictation started in, and dictation never sends")', async () => {
  const { page, phone, scenario } = await preview("index");
  await selectNativeBuild(page);
  await scenario("agent-stopped");
  await page.getByRole("combobox", { name: "Jump to app" }).selectOption("Notes");
  await phone.locator('[data-proto-id="note-new-btn"]').click();
  const body = phone.locator('[data-proto-id="note-ed-body"]');
  await body.fill("Typed while stopped");
  await phone.locator('[data-proto-id="note-more-btn"]').click();
  expect(await phone.locator('[data-proto-id="note-more-menu"]').count()).toBe(1);
  expect(await phone.locator('[data-proto-id="note-menu-dictate"]').count()).toBe(0);
  expect(await body.inputValue()).toBe("Typed while stopped");
});

it('Requires review before appending native Notes dictation (spec/app/voice/index.md, "Using the transcript fills the field dictation started in, and dictation never sends")', async () => {
  const { page, phone } = await preview("index");
  await selectNativeBuild(page);
  const jump = page.getByRole("combobox", { name: "Jump to app" });
  const control = (id: string) => phone.locator(`[data-proto-id="${id}"]`);
  await jump.selectOption("Notes");
  await control("note-new-btn").click();
  const body = control("note-ed-body");
  await body.fill("Shopping list");
  const review = async () => {
    await control("note-more-btn").click();
    await control("note-menu-dictate").click();
    const dialog = control("note-dictation");
    await dialog.getByRole("button", { name: "Start", exact: true }).click();
    await dialog.getByRole("button", { name: "Stop", exact: true }).click();
    expect(await dialog.innerText()).toContain("Pick up the prints on Saturday morning.");
    expect(await body.inputValue()).toBe("Shopping list");
  };
  await review();
  await control("note-dictation-cancel").click();
  await review();
  await control("note-dictation-next").click();
  expect(await body.inputValue()).toBe("Shopping list\nPick up the prints on Saturday morning.");
  await control("note-more-btn").click();
  await control("note-menu-dictate").click();
  await jump.selectOption("Clock");
  await jump.selectOption("Notes");
  expect(await control("note-dictation").count()).toBe(0);
});

it.each(accountBuilds)('Keeps login details out of the %s Browser and gives filling to Android (spec/app/browser/autofill.md, "Story: Offer saved login autofill on a committed HTTPS site")', async build => {
  const { page, phone } = await preview("index");
  if (build === "native") await selectNativeBuild(page);
  const control = (id: string) => phone.locator(`[data-proto-id="${id}"]`);
  const offer = control("browser-autofill-bar");
  const menu = async (id: string) => {
    await control("br-menu-btn").click();
    expect(await offer.count()).toBe(0);
    await control(id).click();
  };
  const open = async (url: string) => {
    await control("br-url-pill").click();
    const address = control("browser-address-input");
    await address.fill(url);
    await address.press("Enter");
    await control("browser-article").waitFor();
  };
  const site = "https://bank.example.com/signin";
  await page.getByRole("combobox", { name: "Jump to app" }).selectOption("Browser");
  await open(site);
  expect(await offer.count()).toBe(0);
  await menu("br-menu-passwords");
  await control("pw-unlock-btn").click();
  await control("passwords-sheet-close").click();
  expect(await phone.innerText()).not.toContain("alex@example.com");
  expect(await offer.count()).toBe(build === "native" ? 0 : 1);
  await menu("br-menu-passwords");
  await control("pw-autofill-btn").click();
  expect(await control("pw-autofill-btn").innerText()).toContain("Use for autofill");
  await control("passwords-sheet-close").click();
  expect(await offer.count()).toBe(build === "native" ? 0 : 1);
  if (build === "launcher") {
    await offer.getByRole("button", { name: "Dismiss login autofill" }).click();
    expect(await offer.count()).toBe(0);
    await menu("br-menu-reload");
    await offer.getByRole("button", { name: "Fill bank.example.com login" }).click();
    expect(await control("passwords-sheet").count()).toBe(1);
    await control("passwords-sheet-close").click();
    expect(await phone.getByLabel("Site username").inputValue()).toBe("");
    expect(await phone.getByLabel("Site password").inputValue()).toBe("");
  }
  for (const url of ["http://bank.example.com/signin", "https://other.bank.example.com/signin", "https://bank.example.com:8443/signin"]) {
    await open(url);
    expect(await offer.count()).toBe(0);
  }
  await menu("br-menu-private-tab");
  const search = control("browser-newtab-search");
  await search.fill(site);
  await search.press("Enter");
  await control("browser-login-form").waitFor();
  expect(await offer.count()).toBe(0);
});

it.each(accountBuilds)('Keeps Back with the front Browser layer and selected tab in %s (spec/app/browser/index.md, "One layer at a time covers the page, and Back uncovers it"; spec/app/browser/index.md, "Picking another open tab shows it and uncovers the page")', async build => {
  const { page, phone, ask, scenario } = await preview("index");
  if (build === "native") await selectNativeBuild(page);
  const jump = page.getByRole("combobox", { name: "Jump to app" });
  const control = (id: string) => phone.locator(`[data-proto-id="${id}"]`);
  const back = () => page.keyboard.press("Escape");
  await jump.selectOption("Browser");
  await control("br-url-pill").click();
  const address = control("browser-address-input");
  await address.fill("https://docs.elizaos.ai/vibestack");
  await address.press("Enter");
  const article = control("browser-article");
  expect(await article.innerText()).toContain("Vibestack Documentation");
  await control("br-menu-btn").click();
  expect((await ask("Which menu is open?")).trim()).toBe("Browser menu is open.");
  await back();
  expect(await control("browser-menu").count()).toBe(0);
  expect(await ask("Which menu is open?")).not.toContain("Browser menu");
  await control("br-tabs-btn").click();
  await back();
  expect(await control("browser-tabs-overlay").count()).toBe(0);
  expect(await article.innerText()).toContain("Vibestack Documentation");
  await control("br-tabs-btn").click();
  await control("br-tabs-new").click();
  await back();
  await back();
  expect(await control("view-browser").count()).toBe(0);
  await jump.selectOption("Browser");
  await control("br-tabs-btn").click();
  await control("br-tab-select-tab-1").click();
  await back();
  expect(await article.innerText()).toContain("Alpha Phone");
  await scenario("loading");
  await jump.selectOption("Browser");
  await page.locator('[data-proto-id="proto-ask-alpha"]').click();
  const pending = phone.getByRole("textbox", { name: "Ask Alpha" });
  await pending.fill("What controls are visible");
  await pending.press("Enter");
  expect(await pending.inputValue()).toBe("What controls are visible");
  expect(await phone.locator("[data-screen-reply]").count()).toBe(0);
  await phone.getByRole("button", { name: "Stop reply" }).click();
  await phone.getByRole("button", { name: "Minimize Ask Alpha" }).click();
  await control("br-tabs-btn").click();
  if (build === "native") await control("br-tab-close-tab-3").click();
  await control("br-tabs-new").click();
  await address.fill("https://docs.elizaos.ai/vibestack");
  await address.press("Enter");
  await control("br-tabs-btn").click();
  const offer = await ask("What controls are visible");
  expect(offer).toContain("Back to page");
  expect(offer).not.toContain("Open tab in position");
});

it.each(accountBuilds)('Reviews the exact unsaved Alarm label in %s (spec/app/clock/alarms.md, "Story: Manage my alarms")', async build => {
  const { phone, page, submit, ask } = await preview("index");
  if (build === "native") await selectNativeBuild(page);
  await page.getByRole("combobox", { name: "Jump to app" }).selectOption("Clock");
  await phone.getByRole("tab", { name: "Alarms" }).click();
  const row = phone.locator('[data-proto-id="clk-alarm-open-al-2"]');
  const cancel = phone.locator('[data-proto-id="clk-ed-cancel"]');
  const label = phone.getByRole("textbox", { name: "Alarm label" });
  const review = phone.locator('[data-proto-id="screen-review"]');
  const approve = async (receipt: string) => {
    await review.getByRole("button", { name: "Approve" }).click();
    expect(await phone.locator('[data-proto-id="toast-active"]').innerText()).toBe(receipt);
  };
  await row.click();
  expect(await label.getAttribute("maxlength")).toBe("200");
  await label.scrollIntoViewIfNeeded();
  for (const changes of [["clk-ed-h-up", "clk-ed-h-dn"], ["clk-ed-cancel", "clk-alarm-open-al-2"]]) {
    await submit("Fill Alarm label with Stale");
    expect(await review.innerText()).not.toContain("Morning brief");
    for (const id of changes) await phone.locator(`[data-proto-id="${id}"]`).dispatchEvent("click");
    await approve("The screen changed. Ask again.");
    expect(await label.inputValue()).toBe("Morning brief");
  }
  await label.scrollIntoViewIfNeeded();
  const boundary = "🔔".repeat(100);
  for (const invalid of [boundary + "x", "two\u2028lines", "a\tb"]) {
    expect(await ask("Fill Alarm label with " + invalid)).toContain("doesn’t fit");
    expect(await label.inputValue()).toBe("Morning brief");
  }
  await label.fill("");
  await submit("Fill Alarm label with Declined");
  expect(await review.innerText()).toContain("Declined");
  await review.getByRole("button", { name: "Cancel" }).click();
  expect(await label.inputValue()).toBe("");
  await submit("Fill Alarm label with " + boundary);
  expect(await review.innerText()).toContain(boundary);
  expect(await review.innerText()).toContain("The alarm won’t be saved.");
  await approve("Filled “Alarm label”.");
  expect(await label.inputValue()).toBe(boundary);
  const controls = await ask("Describe the screen");
  expect(controls).toContain("Alarm label (field)");
  expect(controls).not.toMatch(/Morning brief|🔔/);
  await submit("Clear Alarm label");
  expect(await review.innerText()).toContain("Leave the label blank.");
  expect(await review.innerText()).not.toMatch(/Morning brief|🔔/);
  await approve("Cleared “Alarm label”.");
  expect(await label.inputValue()).toBe("");
  await phone.locator('[data-proto-id="clk-ed-save"]').scrollIntoViewIfNeeded();
  expect(await ask("Press Save")).toContain("couldn’t find");
  await cancel.click();
  await row.click();
  expect(await label.inputValue()).toBe("Morning brief");
  await label.scrollIntoViewIfNeeded();
  await submit("Fill Alarm label with Outdated");
  const enabled = phone.locator('[data-proto-id="clk-alarm-sw-al-2"]');
  await enabled.dispatchEvent("click");
  await enabled.dispatchEvent("click");
  await approve("The screen changed. Ask again.");
  expect(await label.inputValue()).toBe("Morning brief");
  expect(await ask("Describe the screen")).toContain("can’t use this screen");
});

it('Edits the launcher timer through Ask Alpha and starts only the reviewed draft (spec/app/clock/timers.md, "Story: Run multiple countdown timers"; spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', async () => {
  const { phone, page, submit, ask, scenario } = await preview("index");
  await scenario("empty");
  await page.getByRole("combobox", { name: "Jump to app" }).selectOption("Clock");
  const button = (name: string) => phone.getByRole("button", { name, exact: true });
  const field = (name: string) => phone.getByRole("textbox", { name, exact: true });
  const review = phone.locator('[data-proto-id="screen-review"]');
  const approve = review.getByRole("button", { name: "Approve" });
  await submit("Press Timers");
  expect(await button("New timer").count()).toBe(1);
  await submit("Press New timer");
  expect(await ask("Which fields can I fill?")).toContain("Hours (field), Minutes (field), Seconds (field), Timer label (field)");
  await submit("Fill the Minutes with 7");
  expect(await field("Minutes").inputValue()).toBe("7");
  await submit("Tap the Increase minutes button.");
  expect(await field("Minutes").inputValue()).toBe("8");
  await submit("Fill Timer label with Private tea break");
  expect(await field("Timer label").inputValue()).toBe("Private tea break");
  expect(await ask("Which fields can I fill?")).not.toContain("Private tea break");
  await submit("Press Back to timers");
  expect(await button("Pause").count()).toBe(0);
  await submit("Press New timer");
  expect(await field("Timer label").inputValue()).toBe("");
  expect(await field("Minutes").inputValue()).toBe("5");
  for (const [name, max] of [["Hours", 23], ["Minutes", 59], ["Seconds", 59]] as const) {
    const increase = "Increase " + name.toLowerCase();
    const decrease = "Decrease " + name.toLowerCase();
    await submit(`Fill ${name} with ${max - 1}`);
    await submit("Press " + increase);
    expect(await field(name).inputValue()).toBe(String(max));
    expect(await button(increase).isDisabled()).toBe(true);
    await submit(`Fill ${name} with 1`);
    await submit("Press " + decrease);
    expect(await field(name).inputValue()).toBe("0");
    expect(await button(decrease).isDisabled()).toBe(true);
  }
  expect(await button("Start").isDisabled()).toBe(true);
  await submit("Fill Minutes with 07");
  expect(await field("Minutes").inputValue()).toBe("07");
  await submit("Press Start");
  expect(await review.innerText()).toContain("7:00");
  for (const name of ["Increase minutes", "Decrease minutes"]) await button(name).dispatchEvent("click");
  await approve.click();
  expect(await field("Minutes").inputValue()).toBe("7");
  await submit("Press Start");
  await approve.click();
  expect(await button("Pause").count()).toBe(1);
});

it('Opens and fills a launcher alarm chooser through Ask Alpha and controls visible native alarm and timer rows (spec/app/clock/alarms.md, "Story: Manage my alarms"; spec/app/clock/timers.md, "Story: Run multiple countdown timers"; spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', async () => {
  const { phone, page, submit, ask } = await preview("index");
  await page.getByRole("combobox", { name: "Jump to app" }).selectOption("Clock");
  await phone.getByRole("tab", { name: "Stopwatch" }).click();
  expect(await ask("What controls are visible")).toContain("Reset (disabled)");
  const available = await ask("Which controls are available?");
  expect(available).toContain("Start");
  expect(available).not.toMatch(/\bReset\b|\(disabled\)/);
  const buttons = await ask("Which buttons can I tap?");
  expect(buttons).toContain("Start");
  expect(buttons).not.toMatch(/\bReset\b|\(disabled\)/);
  expect(await ask("Press Reset")).toContain("couldn’t find");
  await phone.getByRole("tab", { name: "Alarms" }).click();
  await phone.getByRole("button", { name: "Add alarm", exact: true }).click();
  const sound = phone.getByRole("combobox", { name: "Alarm sound" });
  await sound.scrollIntoViewIfNeeded();
  await submit("Press Alarm sound");
  await phone.getByRole("option", { name: "Chime" }).waitFor();
  await submit("Press Chime");
  await sound.waitFor();
  expect(await sound.innerText()).toContain("Chime");
  const editable = await ask("Which fields can I fill?");
  expect(editable).toContain("Alarm sound (field)");
  expect(editable).not.toContain("Chime");
  await submit("Tap the Alarm sound button");
  await phone.getByRole("option", { name: "Chime" }).waitFor();
  await submit("Press Close Alarm sound");
  expect(await sound.innerText()).toContain("Chime");
  await submit("Fill Alarm sound with Pulse");
  expect(await sound.innerText()).toContain("Pulse");
  await phone.getByRole("button", { name: "Cancel", exact: true }).click();
  await phone.getByRole("button", { name: "Add alarm", exact: true }).waitFor();

  await page.clock.install({ time: new Date("2026-01-01T00:00:00Z") });
  await selectNativeBuild(page);
  await page.clock.pauseAt(new Date("2026-01-01T01:00:00Z"));
  await page.getByRole("combobox", { name: "Jump to app" }).selectOption("Clock");
  const receipt = async (control: string) => {
    await phone.getByRole("button", { name: "Open Ask Alpha" }).click();
    expect(await phone.locator("[data-screen-reply]").last().innerText()).toContain(`Pressed “${control}”`);
    await phone.getByRole("button", { name: "Minimize Ask Alpha" }).click();
  };
  const menu = phone.getByRole("button", { name: "Alarm options" });
  const label = phone.getByRole("textbox", { name: "Alarm label" });
  const offered = await ask("What controls are visible");
  expect(offered).toContain("Edit alarm in row 2");
  expect(offered).toContain("Alarm options in row 2");
  expect(offered).not.toMatch(/Wake up|Morning brief|Take vitamins|\d:\d\d|al-\d|Toggle|Delete/);
  const viewport = { width: 375, height: 812 };
  await page.setViewportSize({ ...viewport, height: 380 });
  expect(await ask("What controls are visible")).not.toMatch(/(?:Edit alarm|Alarm options) in row 3/);
  await phone.getByRole("button", { name: /Take vitamins/ }).evaluate(row => row.scrollIntoView({ block: "start" }));
  const scrolled = await ask("What controls are visible");
  expect(scrolled).toContain("Edit alarm in row 3");
  expect(scrolled).toContain("Alarm options in row 3");
  await page.setViewportSize(viewport);
  await submit("Press Alarm options in row 2");
  await receipt("Alarm options in row 2");
  expect(await ask("Which menu is open?")).toContain("Alarm options is open.");
  expect((await ask("What controls are visible")).trim()).toMatch(/^Alarm options\s+Edit$/);
  for (const hidden of ["Edit alarm in row 2", "Alarm options in row 1", "New alarm", "Delete"]) {
    expect(await ask("Press " + hidden)).toContain("couldn’t find");
  }
  await submit("Press Edit");
  expect(await label.inputValue()).toBe("Morning brief");
  await receipt("Edit");
  await phone.getByRole("button", { name: "Cancel", exact: true }).click();
  await menu.nth(1).click();
  const toggle = phone.getByRole("switch", { name: "Toggle Morning brief" });
  await toggle.click();
  await toggle.click();
  expect(await ask("Press Edit")).toContain("can’t use this screen");
  expect(await ask("Press Edit alarm in row 2")).toContain("can’t use this screen");
  expect(await label.count()).toBe(0);
  await menu.nth(1).click();
  await submit("Press Edit alarm in row 2");
  expect(await label.inputValue()).toBe("Morning brief");
  await receipt("Edit alarm in row 2");
  await phone.getByRole("button", { name: "Cancel", exact: true }).click();
  for (const row of [2, 0]) {
    await menu.nth(row).click();
    await phone.getByRole("button", { name: "Delete", exact: true }).click();
  }
  await page.clock.fastForward(5000);
  expect(await ask("Press Edit alarm in row 2")).toContain("couldn’t find");
  expect(await ask("Press Alarm options in row 2")).toContain("couldn’t find");
  await submit("Press Alarm options");
  await receipt("Alarm options");
  await submit("Press Edit");
  expect(await label.inputValue()).toBe("Morning brief");
  await phone.getByRole("button", { name: "Cancel", exact: true }).click();
  await submit("Press Edit alarm");
  expect(await label.inputValue()).toBe("Morning brief");
  await phone.getByRole("button", { name: "Cancel", exact: true }).click();
  await phone.getByRole("tab", { name: "Timers" }).click();
  const button = (name: string) => phone.getByRole("button", { name, exact: true });
  for (const question of ["Which preset durations can I choose here?", "Name the available preset durations", "What timer presets are available?"]) {
    const choices = await ask(question);
    expect(choices).toContain("1m, 3m, 5m, 10m, 15m, 30m");
    expect(choices).not.toMatch(/Pour-over|Stretch|Start|New timer/);
  }
  expect(await ask("Press 5m")).toContain("couldn’t find");
  expect(await button("Start").count()).toBe(2);
  expect(await ask("Press Resume")).toContain("couldn’t find");
  await button("Start").first().click();
  await button("Start").click();
  const timers = await ask("What controls are visible");
  expect(timers).toContain("Pause timer in row 1, Pause timer in row 2");
  expect(timers).not.toMatch(/Pour-over|Stretch|\d:\d\d|tm-\d|Reset|Delete|Start/);
  await page.setViewportSize({ ...viewport, height: 540 });
  expect(await ask("What controls are visible")).not.toContain("Pause timer in row 2");
  await page.setViewportSize(viewport);
  await page.locator('[data-proto-id="proto-ask-alpha"]').click();
  const prompt = phone.getByRole("textbox", { name: "Ask Alpha" });
  await prompt.fill("Press Pause timer in row 2");
  await page.clock.runFor(2000);
  await prompt.press("Enter");
  await receipt("Pause timer in row 2");
  const second = phone.locator('[data-proto-id^="clk-timer-"]').filter({ hasText: "Stretch break" });
  await second.getByRole("button", { name: "Resume" }).waitFor();
  expect(await ask("What controls are visible")).toContain("Pause, Resume");
  await submit("Press Pause");
  await receipt("Pause");
  expect(await ask("Press Resume")).toContain("couldn’t find");
  await submit("Press Resume timer in row 2");
  await receipt("Resume timer in row 2");
  await second.getByRole("button", { name: "Pause" }).waitFor();
  await submit("Press Resume");
  await receipt("Resume");
  await button("New timer").click();
  expect(await ask("What controls are visible")).not.toMatch(/Pause|Resume|Start/);
  expect(await ask("Which preset durations can I choose here?")).toContain("don’t see any available preset durations");
  const seconds = phone.locator('[data-proto-id="clk-nt-s"]');
  await submit("Press Decrease Seconds");
  expect(await seconds.innerText()).toBe("55");
  await submit("Press Increase Seconds");
  expect(await seconds.innerText()).toBe("00");
  await button("Back to timers").click();
  expect(await button("Pause").count()).toBe(2);
  const tabLabels = await ask("List the tabs");
  expect(tabLabels).toContain("World");
  expect(tabLabels).toContain("Timers (selected)");
  expect(tabLabels).not.toMatch(/New timer|Pause/);
  expect(await ask("Tap the New timer tab")).toContain("couldn’t find");
  await submit("Tap the Alarm tab");
  await receipt("Alarms");
  await submit("Press World");
  const cities = await ask("What buttons are visible");
  expect(cities).toContain("City options in position 2");
  expect(cities).not.toMatch(/London|Tokyo|New York/);
  await submit("Press City options in position 2");
  await receipt("City options in position 2");
  expect(await ask("What controls are visible")).not.toMatch(/Move up|Move down|Remove|Add city/);
  await button("London options").click();
  await submit("Press Add city");
  const city = phone.getByRole("textbox", { name: "Search cities" });
  await submit("Type London into the Search cities field");
  expect(await city.inputValue()).toBe("London");
  for (const request of [
    "Type Tokyo into the “Search cities” field",
    "Type Tokyo! into the Search cities field",
    "Enter Tokyo and press Add city in the Search cities field",
    "Type Tokyo into Name in the Search cities field",
    "Type Tokyo into Name in the Search cities field.",
    "Type Tokyo into the Alarm label field",
  ]) {
    expect(await ask(request)).toContain("couldn’t find");
    expect(await city.inputValue()).toBe("London");
  }
  expect(await ask("Press Add city in result position 1")).toContain("couldn’t find");
  await submit("Fill Search cities with Berlin");
  await submit("Press Add city in result position 1");
  await receipt("Add city in result position 1");
  await button("Berlin options").waitFor();
});

it('Reviews the draft name and cancels without renaming the selected folder (spec/app/files/index.md, "Story: Change my files"; spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', async () => {
  const { phone, page, submit, ask } = await preview("index");
  await selectNativeBuild(page);
  await page.getByRole("combobox", { name: "Jump to app" }).selectOption("Files");
  await phone.locator('[data-proto-id="fl-storage-internal"]').click();
  const options = phone.getByRole("button", { name: "Files options" });
  await options.click();
  await phone.locator('[data-proto-id="fl-tool-select"]').click();
  const root = await ask("What controls are visible");
  expect(root).toContain("Cancel selection");
  expect(root).not.toMatch(/Toggle item|Select all|Documents/);
  expect(await ask("Press Toggle item in position 1")).toContain("couldn’t find");
  await phone.locator('[data-act="fl-toggle-select"]').first().click();
  await phone.getByRole("button", { name: "Rename", exact: true }).click();
  const name = phone.getByRole("textbox", { name: "Name", exact: true });
  const original = await name.inputValue();
  const controls = (await ask("What controls are visible")).trim();
  expect(controls).toMatch(/^Rename\s+Name \(field\), Cancel$/);
  await submit("Fill Name with Orchard");
  const approve = phone.getByRole("button", { name: "Approve", exact: true });
  await approve.click();
  expect(await name.inputValue()).toBe("Orchard");
  for (const question of ["Which fields are visible?", "List the visible fields", "Which fields can I fill?", "List the editable fields",
    "Which panel is open and which fields are on it?"]) {
    expect((await ask(question)).trim()).toMatch(/^Rename\s+Name \(field\)$/);
  }
  for (const question of ["What buttons are available?", "Please list visible buttons."]) {
    expect((await ask(question)).trim()).toMatch(/^Rename\s+Cancel$/);
  }
  for (const question of ["Which controls can you see on the current screen right now?",
    "Which panel is open?", "Please list visible controls!"]) {
    expect((await ask(question)).trim()).toBe(controls);
  }
  expect(await name.inputValue()).toBe("Orchard");
  await submit("Press Cancel");
  await approve.click();
  await name.waitFor({ state: "hidden" });
  await phone.getByText(original, { exact: true }).first().waitFor();
  expect(await phone.getByRole("button", { name: "Details", exact: true }).isEnabled()).toBe(true);
  await submit("Press Cancel selection");
  await submit("Press Open folder in position 1");
  const folder = phone.getByRole("textbox", { name: "Folder name" });
  for (let i = 1; i <= 15; i++) {
    await options.click();
    await phone.getByRole("button", { name: "New folder", exact: true }).click();
    await folder.fill(`Orchard ${i}`);
    await folder.press("Enter");
  }
  const open = "Open PDF in position 17";
  expect(await ask(`Press ${open}`)).toContain("couldn’t find");
  await page.setViewportSize({ width: 375, height: 1800 });
  const listing = await ask("What controls are visible");
  expect(listing).toContain(open);
  expect(listing).not.toMatch(/Orchard|Release-Spec|Bank-Statement/);
  const revealPdf = () => phone.getByText("Q4-Release-Spec.pdf", { exact: true }).evaluate(row => row.scrollIntoView({ block: "center" }));
  const scrollBeforePress = (action: string) => page.evaluate((act) => {
    document.addEventListener("click", function scrollAway(event) {
      if (!(event.target instanceof HTMLElement) || event.target.dataset.act !== act) return;
      document.removeEventListener("click", scrollAway, true);
      event.target.closest(".screen-scroll")?.scrollTo(0, 0);
    }, true);
  }, action);
  await page.setViewportSize({ width: 375, height: 600 });
  await revealPdf();
  expect(await ask("What controls are visible")).toContain(open);
  await scrollBeforePress("fl-open-preview");
  await submit(`Press ${open}`);
  expect(await phone.getByRole("button", { name: "Close preview" }).count()).toBe(0);
  await revealPdf();
  await submit(`Press ${open}`);
  const closePreview = phone.getByRole("button", { name: "Close preview" });
  await closePreview.waitFor();
  await submit("Press Close preview");
  await page.setViewportSize({ width: 375, height: 1800 });
  await submit("Press Files options");
  await submit("Press Select");
  const toggle = "Toggle item in position 17";
  const selecting = await ask("What controls are visible");
  expect(selecting).toContain(toggle);
  expect(selecting).not.toMatch(/Details|Orchard|Release-Spec|Bank-Statement/);
  await page.setViewportSize({ width: 375, height: 600 });
  await revealPdf();
  const scrolled = await ask("What controls are visible");
  expect(scrolled).toContain(toggle);
  expect(scrolled).not.toMatch(/Toggle item in position 1\b/);
  await scrollBeforePress("fl-toggle-select");
  await submit(`Press ${toggle}`);
  const details = phone.getByRole("button", { name: "Details", exact: true });
  expect(await details.isDisabled()).toBe(true);
  await revealPdf();
  await submit(`Press ${toggle}`);
  expect(await details.isEnabled()).toBe(true);
  await submit("Press Details");
  await phone.getByRole("dialog").filter({ hasText: "Q4-Release-Spec.pdf" }).getByRole("button", { name: "Close", exact: true }).waitFor();
  const offered = await ask("What controls are visible");
  expect(offered).toContain("Preview");
  expect(offered).toContain("Rename");
  expect(offered).not.toContain("Q4-Release-Spec");
  await submit("Press Rename");
  await approve.click();
  expect(await name.inputValue()).toBe("Q4-Release-Spec.pdf");
  await submit("Fill Name with Orchard.pdf");
  await approve.click();
  expect(await name.inputValue()).toBe("Orchard.pdf");
  await page.evaluate(() => {
    document.addEventListener("click", function changeAction(event) {
      if (!(event.target instanceof HTMLElement) || event.target.dataset.act !== "fl-rename-cancel") return;
      document.removeEventListener("click", changeAction, true);
      event.target.dataset.act = "fl-rename-save";
    }, true);
  });
  await submit("Press Cancel");
  await approve.click();
  expect(await name.inputValue()).toBe("Orchard.pdf");
  await submit("Press Cancel");
  await approve.click();
  expect(await details.isEnabled()).toBe(true);
  await submit("Press Details");
  await submit("Press Preview");
  await phone.getByRole("dialog").getByRole("button", { name: "Q4-Release-Spec.pdf", exact: true }).waitFor();
  await submit("Press Close preview");
  await closePreview.waitFor({ state: "detached" });
  await options.waitFor();
  expect(await details.count()).toBe(0);
  await options.click();
  await phone.locator('[data-proto-id="fl-tool-filter"]').click();
  await submit("Fill Search files with Q4-Release");
  await options.click();
  await phone.locator('[data-proto-id="fl-tool-select"]').click();
  await phone.getByText("Q4-Release-Spec.pdf", { exact: true }).click();
  await phone.getByRole("button", { name: "Rename", exact: true }).click();
  await submit("Fill Name with Filtered.pdf");
  await approve.click();
  expect(await name.inputValue()).toBe("Filtered.pdf");
  await submit("Press Cancel");
  await approve.click();
  await name.waitFor({ state: "hidden" });
  expect(await details.isEnabled()).toBe(true);
});

it('Lets Ask Alpha inspect local PDFs and images and return from a nested native Files folder to storage (spec/app/files/index.md, "Story: Browse my storage"; spec/app/files/index.md, "Story: Change my files"; spec/app/files/preview.md, "Story: Look at a file"; spec/app/files/preview.md, "Story: Act on the file I am looking at"; spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', async () => {
  const { phone, page, submit, ask } = await preview("index");
  await selectNativeBuild(page);
  await page.getByRole("combobox", { name: "Jump to app" }).selectOption("Files");
  const storage = phone.locator('[data-proto-id="fl-storage-internal"]');
  const options = phone.getByRole("button", { name: "Files options" });
  const browse = phone.getByRole("button", { name: "Browse storage" });
  const inspect = async (kind: "PDF" | "image", name: string) => {
    const open = `Open ${kind} in position 2`;
    const listing = await ask("What controls are visible");
    const textRow = "Open text in position 3";
    expect(listing.match(/Open [^,]+ in position \d+/g)).toEqual(kind === "PDF" ? [open, textRow] : [open]);
    expect(listing).not.toMatch(/\.pdf|\.txt|\.jpg|\.mp4|\.m4a/i);
    if (kind === "PDF") {
      await submit(`Press ${textRow}`);
      await phone.getByRole("dialog").getByRole("button", { name: "release-checklist.txt", exact: true }).waitFor();
      const firstCard = phone.getByRole("dialog").locator('[data-proto-id="files-pv-textcard-0"]');
      await firstCard.waitFor();
      const textControls = await ask("What controls are visible");
      expect(textControls).toContain("Close preview");
      expect(textControls).not.toMatch(/release-checklist|tokens\.css/);
      await submit("Press Close preview");
      await firstCard.waitFor({ state: "detached" });
      expect(await ask("What controls are visible")).toBe(listing);
    }
    await submit(`Press ${open}`);
    const previewTitle = phone.getByRole("dialog").getByRole("button", { name, exact: true });
    await previewTitle.waitFor();
    if (kind === "PDF") await submit("Press Next page");
    const previewControls = await ask("What controls are visible");
    if (kind === "PDF") expect(previewControls).toContain("Previous page");
    expect(previewControls).toContain("File actions");
    expect(previewControls).not.toContain(name);
    await submit("Press File actions");
    expect((await ask("Which menu is open?")).trim()).toBe("File actions is open.");
    const menu = await ask("What controls are visible");
    expect(menu).toContain("Details");
    expect(menu).not.toMatch(/Share|Email|Android|Messages/);
    await submit("Press Details");
    await phone.getByRole("dialog").filter({ hasText: name }).getByRole("button", { name: "Close", exact: true }).waitFor();
    expect((await ask("What controls are visible")).trim()).toMatch(/^File details\s+Close, Rename$/);
    await submit("Press Close");
    await previewTitle.waitFor();
    await submit("Press File actions");
    if (kind === "PDF") await submit("Press Details");
    const approve = phone.getByRole("button", { name: "Approve", exact: true });
    const field = phone.getByRole("textbox", { name: "Name", exact: true });
    await submit("Press Rename");
    await approve.click();
    expect(await field.inputValue()).toBe(name);
    expect(await ask("Fill Name with ../Orchard")).toContain("doesn’t fit");
    await submit("Fill Name with Orchard");
    expect(await field.inputValue()).toBe(name);
    await approve.click();
    expect(await field.inputValue()).toBe("Orchard");
    expect((await ask("What controls are visible")).trim()).toMatch(/^Rename\s+Name \(field\), Cancel$/);
    expect(await ask("Press Rename")).toContain("couldn’t find");
    await submit("Press Cancel");
    await approve.click();
    await previewTitle.waitFor();
    expect(await ask("What controls are visible")).toBe(previewControls);
    await submit("Press Close preview");
    expect(await ask("What controls are visible")).toBe(listing);
  };
  await storage.click();
  await options.click();
  expect(await browse.count()).toBe(0);
  await phone.getByRole("button", { name: "Grid view" }).click();
  await submit("Press Open folder in position 1");
  expect(await ask("Press Open PDF in position 1")).toContain("couldn’t find");
  await inspect("PDF", "Q4-Release-Spec.pdf");
  await submit("Press Files options");
  await submit("Press Select");
  const selection = await ask("What controls are visible");
  expect(selection).toContain("Cancel selection");
  expect(selection).toContain("Select all");
  expect(selection).toContain("Toggle item in position 2");
  expect(selection).not.toMatch(/\.pdf|\.txt|Documents|Rename|Share|Delete|Details/);
  await submit("Press Toggle item in position 2");
  expect(await ask("What controls are visible")).toContain("Details");
  await submit("Press Details");
  await phone.getByRole("dialog").filter({ hasText: "Q4-Release-Spec.pdf" }).getByRole("button", { name: "Close", exact: true }).waitFor();
  await submit("Press Close");
  await submit("Press Select all");
  expect(await ask("What controls are visible")).not.toMatch(/Select all|Details/);
  await submit("Press Cancel selection");
  expect(await ask("What controls are visible")).toContain("Open PDF in position 2");
  await submit("Press Parent folder");
  await submit("Press Open folder in position 3");
  await options.click();
  await phone.getByRole("button", { name: "List view" }).click();
  await inspect("image", "GoldenGate-Export.jpg");
  await options.click();
  await browse.waitFor();
  await submit("Press Browse storage");
  await storage.waitFor();
  await phone.getByRole("button", { name: "Open Ask Alpha" }).click();
  expect(await phone.locator("[data-screen-reply]").last().innerText()).toContain("Pressed “Browse storage”");
  await phone.getByRole("button", { name: "Minimize Ask Alpha" }).click();
  await phone.getByRole("button", { name: /Q4-Release-Spec\.pdf/ }).click();
  await submit("Press File actions");
  await submit("Press Details");
  expect((await ask("What controls are visible")).trim()).toMatch(/^File details\s+Close$/);
  expect(await ask("Press Rename")).toContain("couldn’t find");
  await submit("Press Close");
  await submit("Press Close preview");
  await phone.locator('[data-proto-id="fl-home-trash-row"]').click();
  expect(await ask("What controls are visible")).not.toMatch(/in position|\.jpg|\.txt/i);
});

it('Distinguishes limited, denied and locked Photos from an empty library (spec/app/photos/index.md, "Story: Give Photos access"; spec/app/photos/index.md, "Story: Browse the library"; spec/app/photos/trash.md, "Story: See what I deleted")', async () => {
  const { action, phone, scenario, page } = await preview("index");
  await selectNativeBuild(page);
  const access = 'spec/app/photos/index.md, "Story: Give Photos access"';
  const control = (name: string, quint: string, story = access) =>
    phone.getByRole("button", { name, exact: true }).and(action(quint)).and(phone.locator(`[data-story='${story}']`));
  await scenario("photos-locked");
  await phone.getByText("Unlock to continue", { exact: true }).waitFor();
  expect(await action("askAccess").count()).toBe(0);
  expect(await action("openSettings").count()).toBe(0);
  await scenario("photos-denied");
  await phone.getByText("Photos access needed").waitFor();
  expect(await phone.getByText("No photos", { exact: true }).count()).toBe(0);
  expect(await action("askAccess").count()).toBe(0);
  await control("Open settings", "openSettings").click();
  await phone.locator('[data-proto-id="view-settings-top"]').waitFor();
  await scenario("photos-limited");
  await phone.getByText("Only selected items are visible").waitFor();
  await control("Choose items or allow all", "pickItems").click();
  await phone.locator('[data-act="ph-open-viewer"]').first().waitFor();
  expect(await action("pickItems").count()).toBe(1);
  expect(await action("openSettings").count()).toBe(1);
  await control("Allow all photos", "openSettings").click();
  await phone.locator('[data-proto-id="view-settings-top"]').waitFor();
  await scenario("photos-error");
  await control("Try again", "retry", 'spec/app/photos/index.md, "Story: Browse the library"').click();
  await phone.getByText("No photos", { exact: true }).waitFor();
  await scenario("photos-trash-error");
  await control("Try again", "retry", 'spec/app/photos/trash.md, "Story: See what I deleted"').click();
  await phone.getByText("Trash empty", { exact: true }).waitFor();
  expect(await action("retry").count()).toBe(0);
  await scenario("photos-ask");
  await control("Allow access", "askAccess").click();
  await phone.locator('[data-act="ph-open-viewer"]').first().waitFor();
  expect(await action("askAccess").count()).toBe(0);
  await phone.locator('[data-act="ph-set-tab"][data-tab="Albums"]').click();
  await phone.getByRole("button", { name: "Photos tools" }).click();
  await phone.locator('[data-act="ph-toggle-search"]').click();
  await phone.getByRole("searchbox", { name: "Search photos and albums" }).fill("Nonexistent Album");
  await phone.getByText("No matches", { exact: true }).waitFor();
  expect(await phone.getByText("Recently deleted", { exact: true }).count()).toBe(0);
  await phone.getByRole("button", { name: "Clear search" }).click();
  await phone.getByText("Recently deleted", { exact: true }).waitFor();
});

it('Maps Gas searches for a gas station (spec/app/maps/index.md, "Story: Search for a place"; spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', async () => {
  const { phone, ask } = await preview("index");
  await phone.getByRole("button", { name: "Maps", exact: true }).click();
  const controls = () => ask("What controls are visible");
  expect(await controls()).toContain("Search Maps");
  const search = phone.getByRole("searchbox", { name: "Search Maps" });
  await search.click();
  expect(await controls()).not.toMatch(/Home|Blue Bottle|Mission Dolores|Valencia|Mint St/);
  await phone.getByRole("button", { name: "Gas", exact: true }).click();
  expect(await search.inputValue()).toBe("gas station");
});

it('Maps opens a saved place by position and its number on the keypad for review (spec/app/maps/index.md, "Story: Search for a place"; spec/app/maps/index.md, "Story: Look at a place"; spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', async () => {
  const { phone, page, ask, submit, action } = await preview("index");
  await selectNativeBuild(page);
  await phone.getByRole("button", { name: "Maps", exact: true }).click();
  const first = "Open saved place in position 1";
  const second = "Open saved place in position 2";
  const offer = () => ask("What controls are visible");
  const strip = phone.locator('[data-proto-id="maps-browse-chips"]');
  const clip = await page.addStyleTag({ content: '[data-proto-id="maps-browse-chips"] { max-width: 13rem; padding-right: 4px; }' });
  expect(await ask("Press " + second)).toContain("couldn’t find");
  await strip.evaluate(row => { row.scrollLeft = row.scrollWidth; });
  const scrolled = await offer();
  expect(scrolled).toContain(second);
  expect(scrolled).not.toContain(first);
  expect(scrolled).not.toMatch(/Home|Blue Bottle|Valencia|Mint St|pl-coffee/);
  await submit("Press " + second);
  await phone.getByRole("heading", { name: "Blue Bottle Coffee" }).waitFor();
  expect(await offer()).not.toMatch(/Open saved place|Blue Bottle|Mint St/);
  await submit("Press Close place detail");
  await clip.evaluate(style => { style.parentNode?.removeChild(style); });
  await submit("Press Search Maps");
  expect(await offer()).toContain("Raise the search");
  await submit("Press Raise the search");
  const suggestions = phone.locator('[data-proto-id="maps-results-body"]');
  await suggestions.evaluate(row => { row.scrollTop = row.scrollHeight; });
  const visible = await offer();
  expect(visible).toContain(first);
  expect(visible).not.toMatch(/Home|Blue Bottle|Mission Dolores|Valencia|Mint St/);
  await submit("Press " + first);
  await phone.getByRole("heading", { name: "Home", exact: true }).waitFor();
  await submit("Press Close place detail");
  await phone.getByRole("button", { name: "Saved places", exact: true }).click();
  const sheet = await offer();
  expect(sheet).toContain(first);
  expect(sheet).toContain(second);
  expect(sheet).not.toMatch(/Home|Blue Bottle|Valencia|Mint St|pl-coffee/);
  await page.evaluate(() => {
    document.addEventListener("click", function retarget(event) {
      if (!(event.target instanceof HTMLElement) || event.target.dataset.quint !== "pickSaved") return;
      document.removeEventListener("click", retarget, true);
      event.target.dataset.id = "pl-coffee";
    }, true);
  });
  await submit("Press " + first);
  expect(await action("pickSaved").count()).toBe(2);
  await submit("Press " + first);
  await phone.getByRole("heading", { name: "Home", exact: true }).waitFor();
  await submit("Press Close place detail");
  await phone.locator('[data-proto-id="maps-saved-chip-pl-coffee"]').click();
  await phone.locator('[data-proto-id="maps-place-call-btn"]').click();
  const number = phone.getByRole("textbox", { name: "Phone number" });
  expect(await number.inputValue()).toBe("+14155550194");
});

it('Phone accepts forty dial characters and reopens the keys after deletion (spec/app/phone/index.md, "The keypad holds at most forty dial characters, and is blank exactly when it holds none")', async () => {
  const { phone, page, scenario, ask, submit } = await preview("index");
  await selectNativeBuild(page);
  await scenario("phone-no-voicemail");
  const tabs = await ask("List the tabs");
  expect(tabs).toContain("Keypad");
  expect(tabs).not.toContain("Voicemail");
  await submit("Tap the Keypad tab");
  await phone.getByRole("tab", { name: "Keypad", selected: true }).waitFor();
  await submit("Tap the Recents tab");
  await phone.getByRole("tab", { name: "Recents", selected: true }).waitFor();
  await phone.getByRole("tab", { name: "Keypad" }).click();
  const number = phone.getByRole("textbox", { name: "Phone number" });
  const key = phone.locator('[data-proto-id="keypad-key-7"]');
  const prefix = "2".repeat(39);
  await number.fill(prefix);
  expect(await number.inputValue()).toBe(prefix);
  await key.click();
  expect(await number.inputValue()).toBe(prefix + "7");
  expect(await key.isDisabled()).toBe(true);
  await phone.getByRole("button", { name: "Delete digit" }).click();
  expect(await number.inputValue()).toBe(prefix);
  expect(await key.isEnabled()).toBe(true);
  for (const invalid of ["555-0100 ext. 23", "555+456", "3".repeat(41)]) {
    await number.fill("+1 (415) 555-0100");
    expect(await number.inputValue()).toBe("+14155550100");
    await number.fill(invalid);
    expect(await number.inputValue()).toBe("");
    expect(await phone.locator('[data-proto-id="phone-dial-btn"]').isDisabled()).toBe(true);
  }
});

it('Phone asks once, keeps denied history hidden, retries failed reads and respects carrier readiness (spec/app/phone/index.md, "Story: Give Alpha the call log"; spec/app/phone/index.md, "Story: See my recent calls")', async () => {
  const { action, phone, scenario, page } = await preview("index");
  await selectNativeBuild(page);
  const history = phone.locator('[data-proto-id="phone-recents-list"]');
  const prompt = phone.getByRole("dialog", { name: "Allow Phone to access your phone call logs?" });
  await scenario("phone-log");
  expect(await prompt.count()).toBe(0);
  expect(await history.count()).toBe(0);
  await action("allow").click();
  await prompt.getByText("Don’t allow", { exact: true }).click();
  expect(await action("allow").count()).toBe(0);
  expect(await action("pickChip").count()).toBe(0);
  expect(await history.count()).toBe(0);
  await action("goToSettings").click();
  await phone.locator('[data-proto-id="view-settings-top"]').waitFor();
  await scenario("phone-denied");
  expect(await action("goToSettings").count()).toBe(1);
  expect(await phone.getByText("No recent calls", { exact: true }).count()).toBe(0);
  await scenario("phone-log");
  await action("allow").click();
  await prompt.getByText("Allow", { exact: true }).click();
  await history.waitFor();
  const all = phone.getByRole("button", { name: "All calls", exact: true });
  const missed = phone.getByRole("button", { name: "Missed", exact: true });
  expect(await all.isDisabled()).toBe(true);
  await missed.click();
  expect(await missed.getAttribute("aria-pressed")).toBe("true");
  expect(await all.isEnabled()).toBe(true);
  await all.click();
  await scenario("phone-error");
  expect(await history.count()).toBe(0);
  expect(await action("pickChip").count()).toBe(0);
  await action("retry").click();
  await history.waitFor();
  expect(await phone.getByRole("tab", { name: "Voicemail" }).count()).toBe(1);
  await scenario("phone-no-voicemail");
  expect(await phone.getByRole("tab", { name: "Voicemail" }).count()).toBe(0);
  await history.waitFor();
});

async function openTimedCalendarReminder() {
  const { page, phone } = await preview("index");
  await page.clock.install({ time: new Date("2026-12-09T17:00:00Z") });
  await page.clock.pauseAt(new Date("2026-12-09T17:01:00Z"));
  await selectNativeBuild(page);
  await page.getByRole("combobox", { name: "Jump to app" }).selectOption("Calendar");
  const control = (id: string) => phone.locator(`[data-proto-id="${id}"]`);
  await control("cal-block-r-1").click();
  return { page, control };
}

it('Preserves the original due time through snooze, completion and a reviewed no-alert reopen (spec/app/calendar/reminderReopen.md, "Story: Review reopening the selected reminder without an alert"; spec/app/reminders/index.md, "Story: Create, update, move, complete and delete reminders with Undo")', async () => {
  const { page, control } = await openTimedCalendarReminder();
  const detail = control("view-calendar-reminder");
  const act = (name: string) => detail.locator(`[data-story][data-quint="${name}"]`);
  await act("snoozeFromCalendar").click();
  expect(await control("cal-rem-until").innerText()).toContain("9:58 AM");
  expect(await control("cal-rem-due").innerText()).toContain("9:00 AM");
  await control("cal-rem-done").click();
  await act("toggleComplete").click();
  await control("cal-complete-close").click();
  await control("cal-block-r-1").click();
  const history = await control("cal-rem-hist-0").innerText();
  expect(history).toMatch(/9:48 AM[\s\S]*9:00 AM/);
  const review = control("cal-rem-review-sheet");
  await act("offer").click();
  expect(await review.innerText()).toMatch(/9:50 AM[\s\S]*No alert/);
  expect(await review.locator("input").count()).toBe(0);
  expect(await detail.locator("[data-native-control]").count()).toBe(0);
  await act("cancel").click();
  expect(await control("cal-rem-due").innerText()).toContain("9:00 AM");
  await act("offer").click();
  await page.clock.runFor(120_000);
  await act("confirm").click();
  expect(await control("cal-rem-done").count()).toBe(0);
  await act("offer").click();
  expect(await review.innerText()).toContain("9:52 AM");
  await act("confirm").click();
  expect(await control("cal-rem-due").innerText()).toContain("9:52 AM");
  expect(await control("cal-rem-source").innerText()).toContain("No alert");
  expect(await act("snoozeFromCalendar").count()).toBe(0);
  expect(await control("cal-rem-done").isEnabled()).toBe(true);
  expect(await control("cal-rem-history").locator('[data-proto-id^="cal-rem-hist-"]').allInnerTexts()).toEqual([history]);
});

it('Keeps quick reminders private, verifies lost receipts and never recreates a missing row (spec/app/calendar/editor.md, "Story: Write an event"; spec/app/calendar/editor.md, "Story: Keep my draft through a restart")', async () => {
  const { page, phone, scenario } = await preview("index");
  await selectNativeBuild(page);
  const jump = page.getByRole("combobox", { name: "Jump to app" });
  const quick = (part: string) => phone.locator(`[data-proto-id="cal-quick-${part}"]`);
  await scenario("calendar-reminder-lost");
  await jump.selectOption("Calendar");
  await quick("open").click();
  expect(await quick("page").getAttribute("data-screen-withheld")).not.toBeNull();
  expect(await quick("page").locator("[data-native-control]").count()).toBe(0);
  const title = "Call the design team";
  await quick("title").fill(title);
  await quick("dueTime").fill("14:30");
  await quick("lead").click();
  await quick("repeat").click();
  await quick("review").click();
  expect(await quick("summary").innerText()).toContain("10 minutes before");
  await quick("back").click();
  await quick("back").click();
  expect(await quick("open").innerText()).toContain("Resume reminder draft");
  await quick("open").click();
  expect(await quick("title").inputValue()).toBe(title);
  const due = Date.parse(`${await quick("dueDate").inputValue()}T${await quick("dueTime").inputValue()}Z`);
  await quick("review").click();
  const review = {
    ownerHere: true, reviewed: await quick("summary").isVisible(), kept: true, available: true,
    uniqueTime: true, due, alert: due - 600_000, now: Date.UTC(2026, 11, 9, 9, 48, 12),
  };
  const create = quickDispatch(review, false, true, true);
  expect(await quick("create").isEnabled()).toBe(create.command === "SendOnce");
  await quick("create").click();
  expect(await quick("error").innerText()).toContain("verify");
  await jump.selectOption("Clock");
  await jump.selectOption("Calendar");
  expect(await quick("open").innerText()).toContain("Check pending reminder");
  await quick("open").click();
  expect(await quick("create").count()).toBe(0);
  const lost = quickResult(create, true, false, false, true, false);
  const retry = quickDispatch({ ...review, reviewed: false }, lost.pending, false, true);
  expect(await quick("check").isEnabled()).toBe(retry.command === "LookupOnly");
  await quick("check").click();
  await phone.locator('[data-proto-id="cal-search-btn"]').click();
  await phone.locator('[data-proto-id="cal-search-input"]').fill(title);
  const rows = phone.locator('[data-proto-id^="cal-sr-rem-r-cal-"]');
  expect(await rows.count()).toBe(1);
  await rows.first().click();
  expect(await phone.locator('[data-proto-id="cal-rem-source"]').innerText()).toContain("10 minutes before");
  expect(await phone.locator('[data-proto-id="cal-rem-notes"]').count()).toBe(0);
  await scenario("calendar-reminder-missing");
  await jump.selectOption("Calendar");
  await quick("open").click();
  await quick("title").fill("Unconfirmed visit");
  await quick("dueTime").fill("16:00");
  await quick("review").click();
  await quick("create").click();
  await quick("check").click();
  expect(await quick("error").innerText()).toContain("verify");
  expect(await quick("create").count()).toBe(0);
  await quick("discard").click();
  await quick("back").click();
  expect(await quick("check").isEnabled()).toBe(true);
  await quick("discard").click();
  await quick("remove").click();
  expect(await quick("open").innerText()).toContain("Add reminder");
});

it('Requires an owner review and limits Undo to five seconds on this visit (spec/app/calendar/index.md, "Story: See reminders among my events")', async () => {
  const { page, control } = await openTimedCalendarReminder();
  expect(await control("cal-rem-reschedule").count()).toBe(0);
  await control("cal-rem-done").click();
  await control("cal-complete-close").click();
  await control("cal-rem-done").click();
  await control("cal-complete-confirm").click();
  expect(await control("cal-complete-confirm").innerText()).toContain("Undo completion");
  await control("cal-complete-confirm").click();
  await control("cal-block-r-1").click();
  await control("cal-rem-done").click();
  await control("cal-complete-confirm").click();
  await page.clock.runFor(4_999);
  expect(await control("cal-completion-review").isVisible()).toBe(undoWindow(4_999, 4_999));
  await page.clock.runFor(1);
  expect(await control("cal-completion-review").isVisible()).toBe(undoWindow(5_000, 5_000));
  expect(await control("cal-completion-review").count()).toBe(0);
  await control("cal-block-r-1").click();
  await control("cal-rem-reschedule").click();
  await control("cal-rem-time").fill("2026-12-09T16:30");
  await control("cal-rem-confirm").click();
  await control("cal-rem-cancel").click();
  expect(await control("cal-rem-time").inputValue()).toBe("2026-12-09T16:30");
  await control("cal-rem-confirm").click();
  await control("cal-rem-confirm").click();
  await control("cal-block-r-1").click();
  expect(await control("cal-rem-due").innerText()).toContain("4:30 PM");
  expect(await control("cal-rem-done").isEnabled()).toBe(true);
});

it('Offers only Back from a native reminder and returns to the same Calendar day (spec/app/calendar/index.md, "Story: See reminders among my events"; spec/app/calendar/index.md, "Story: Move through the days")', async () => {
  const { page, phone, ask, submit, scenario } = await preview("index");
  await selectNativeBuild(page);
  const jump = page.getByRole("combobox", { name: "Jump to app" });
  await jump.selectOption("Calendar");
  const control = (id: string) => phone.locator(`[data-proto-id="${id}"]`);
  await control("cal-wday-2026-12-08").click();
  await submit("Press Next week");
  await control("cal-wday-2026-12-15").waitFor();
  const nextWeek = await ask("What controls are visible");
  expect(nextWeek).toContain("Choose date 2026-12-16");
  expect(nextWeek).not.toContain("Choose date 2026-12-15");
  await submit("Press Previous week");
  await control("cal-block-r-5").waitFor();
  expect(await control("cal-block-r-5").getAttribute("aria-label")).toContain("Completed");
  await control("cal-search-btn").click();
  await control("cal-search-input").fill("battery");
  await control("cal-sr-rem-r-1").click();
  expect(await control("cal-rem-header").innerText()).toContain("Send EVT2 battery report");
  expect((await ask("What controls are visible")).trim()).toMatch(/^Reminder\s+Back to calendar$/);
  await submit("Press Back to calendar");
  await control("cal-block-r-5").waitFor();
  expect(await control("view-calendar-reminder").count()).toBe(0);
  await scenario("offline");
  await jump.selectOption("Calendar");
  expect(await control("cal-block-r-1").count()).toBe(0);
  expect(await control("cal-rem-unavailable").isVisible()).toBe(true);
});

// spec/app/calendar/index.md, "Schedule and Search open an event in the loaded window without changing the selected day"
it.each(accountBuilds)('Resumes one kept event from another day or search in %s and discards only on confirmation (spec/app/calendar/editor.md, "Story: Keep my draft through a restart"; spec/app/calendar/index.md, "Story: Search my events and choose which calendars I see")', async build => {
  const { page, phone, ask, submit } = await preview("index");
  if (build === "native") await selectNativeBuild(page);
  const jump = page.getByRole("combobox", { name: "Jump to app" });
  await jump.selectOption("Calendar");
  const button = (name: string) => phone.getByRole("button", { name, exact: true });
  const title = phone.getByRole("textbox", { name: "Title", exact: true });
  const search = phone.getByRole("textbox", { name: "Search events", exact: true });
  const resume = button("Resume event draft");
  const name = "Unsent field visit";
  await button("Search events").click();
  await search.fill("Dentist");
  if (build === "native") {
    const result = await ask("What controls are visible");
    expect(result).toContain("Open event in position 1");
    expect(result).not.toMatch(/Dentist|Castro|4:30/);
    await submit("Press Open event in position 1");
    expect(await phone.locator('[data-proto-id="cal-event-header"] h1').innerText()).toBe("Dentist Checkup");
    expect(await search.count()).toBe(0);
    await submit("Press Close event");
    expect(await search.inputValue()).toBe("Dentist");
  }
  await submit("Press Reset event search");
  expect(await search.inputValue()).toBe("");
  if (build === "native") expect(await ask("What controls are visible")).not.toContain("Open event in position");
  await submit("Press New event");
  const day = phone.locator('[data-act="cal-form-day"]').last();
  const dayLabel = await day.getAttribute("data-native-control") ?? await day.innerText();
  expect(await ask("What controls are visible")).not.toContain(dayLabel);
  await day.evaluate(el => el.scrollIntoView({ block: "nearest", inline: "end", behavior: "instant" }));
  expect(await ask("What controls are visible")).toContain(dayLabel);
  await title.fill(name);
  await submit("Press Back to calendar");
  expect(await search.count()).toBe(0);
  await phone.locator('[data-proto-id="cal-wday-2026-12-10"]').click();
  expect(await phone.locator('[data-act="cal-new-form"]').count()).toBe(0);
  const controls = await ask("What controls are visible");
  expect(controls).toContain("Resume event draft");
  expect(controls).not.toContain(name);
  expect(controls).not.toContain("Discard event draft");
  await submit("Press Resume event draft");
  expect(await title.inputValue()).toBe(name);
  await title.fill(name + " revised");
  await page.keyboard.press("Escape");
  await button("Search events").click();
  await search.fill("Dentist");
  await phone.locator('[data-proto-id="cal-sr-ev-dentist"]').click();
  await phone.locator('[data-proto-id="cal-event-menu-btn"]').click();
  expect(await phone.locator('[data-act="cal-edit-event"]').count()).toBe(0);
  await phone.locator('[data-proto-id="cal-event-header-back"]').click();
  if (build === "native") expect(await search.inputValue()).toBe("Dentist");
  else await button("Search events").click();
  await search.fill(name);
  expect(await phone.locator('[data-act="cal-open-event"]').count()).toBe(0);
  await submit("Press Resume event draft");
  expect(await title.inputValue()).toBe(name + " revised");
  await page.keyboard.press("Escape");
  expect(await search.count()).toBe(0);
  await resume.click();
  await jump.selectOption("Home");
  await jump.selectOption("Calendar");
  expect(await search.count()).toBe(0);
  await button("Discard event draft").click();
  expect(await page.locator('[data-proto-id="proto-ask-alpha"]').count()).toBe(0);
  await button("Cancel").click();
  await resume.click();
  expect(await title.inputValue()).toBe(name + " revised");
  await button("Back to calendar").click();
  await button("Discard event draft").click();
  await jump.selectOption("Home");
  await jump.selectOption("Calendar");
  expect(await button("Discard").count()).toBe(0);
  await button("Discard event draft").click();
  await button("Discard").click();
  expect(await resume.count()).toBe(0);
  await phone.locator('[data-proto-id="cal-add-btn"]').click();
  expect(await title.inputValue()).toBe("");
  await page.keyboard.press("Escape");
  expect(await resume.count()).toBe(0);
});

it(`Keeps a signed-out draft separate from a signed-in Calendar and reviews native Cancel (spec/app/calendar/editor.md, "Story: Keep each account's draft with that account"; spec/app/calendar/editor.md, "Story: Write an event")`, async () => {
  const { page, phone, scenario, submit } = await preview("account");
  await selectNativeBuild(page);
  await scenario("signed-out");
  const jump = page.getByRole("combobox", { name: "Jump to app" });
  const button = (name: string) => phone.getByRole("button", { name, exact: true });
  const title = phone.getByRole("textbox", { name: "Title", exact: true });
  await jump.selectOption("Calendar");
  await button("New event").click();
  await title.fill("Local only");
  await button("Back to calendar").click();
  expect(await button("Resume event draft").isVisible()).toBe(true);
  await jump.selectOption("Settings");
  await button("Sign in").click();
  await button("Continue with Google").click();
  await button("Complete sign-in").click();
  await phone.locator('[data-proto-id="account-records-card"]').getByText("Connected", { exact: true }).waitFor();
  await jump.selectOption("Calendar");
  expect(await button("Resume event draft").count()).toBe(0);
  await button("New event").click();
  await title.fill("New owner");
  await submit("Press Cancel");
  await phone.locator('[data-proto-id="confirm-cancel-btn"]').click();
  expect(await title.inputValue()).toBe("New owner");
  await submit("Press Cancel");
  await button("Approve").click();
  expect(await title.count()).toBe(0);
  expect(await button("Resume event draft").count()).toBe(0);
});

// spec/app/calendar/index.md, "Story: Look at an event"; spec/app/calendar/editor.md, "Story: Write an event"
it('Retains the launcher Calendar reminder and its owner controls (spec/app/calendar/index.md, "Story: See reminders among my events")', async () => {
  const { phone, page, ask, submit } = await preview("index");
  await page.getByRole("combobox", { name: "Jump to app" }).selectOption("Calendar");
  const control = (id: string) => phone.locator(`[data-proto-id="${id}"]`);
  const invitation = await ask("What controls are visible");
  expect(invitation).toContain("Open invitation in position 1");
  expect(invitation).not.toMatch(/Accept|Decline|Firmware Demo/);
  await submit("Press Open invitation in position 1");
  expect(await control("cal-ev-rsvp").innerText()).toContain("Invited");
  expect(await ask("What controls are visible")).not.toMatch(/Going|Maybe|Firmware Demo|Main Auditorium/);
  await phone.locator('[data-act="cal-close-detail"]').click();
  await control("cal-hour-13").evaluate(el => el.scrollIntoView({ block: "center", behavior: "instant" }));
  const hours = await ask("What controls are visible");
  expect(hours).toContain("New event at 1 PM");
  expect(hours).not.toContain("New event at 2 PM");
  await submit("Press New event at 1 PM");
  expect(await control("cal-start-readout").innerText()).toBe("1:00 PM");
  expect(await control("cal-end-readout").innerText()).toBe("2:00 PM");
  await submit("Press Back to calendar");
  await control("cal-block-cal-rem-1").click();
  await control("cal-rem-done").click();
  await control("cal-rem-reopen").click();
  await control("cal-rem-reopen-noalert").click();
  expect(await control("cal-rem-source").innerText()).toContain("No alert");
  expect(await control("cal-rem-done").isEnabled()).toBe(true);
  expect(await control("cal-rem-due").innerText()).toContain("9:00 AM");
});

// spec/app/calendar/index.md, "An event opens from the rows shown, with what it offers"
it('Opens only a matching unsaved Calendar draft in the native prototype (spec/app/calendar/sharing.md, "Story: Hear what is on my days, and change the event I pointed at, without a card")', async () => {
  const { page, phone, ask, submit } = await preview("index");
  await selectNativeBuild(page);
  const form = phone.locator('[data-proto-id="view-calendar-form"]');
  const event = phone.locator('.cal-event-block[data-id="ev-dentist"]');
  await submit("Move Dentist Checkup to 6pm");
  await form.waitFor({ timeout: 3000 });
  expect(await form.locator("#cal-f-title").inputValue()).toBe("Dentist Checkup");
  expect(await form.locator('[data-proto-id="cal-start-readout"]').innerText()).toBe("6:00 PM");
  expect(await form.locator('[data-proto-id="cal-end-readout"]').innerText()).toBe("7:00 PM");
  await form.getByRole("button", { name: "Cancel", exact: true }).click();
  expect(await event.getAttribute("aria-label")).toContain("4:30 PM");
  const openDentist = async (id: string) => {
    await phone.locator(`[data-proto-id="${id}"]`).evaluate(el => el.scrollIntoView({ block: "center", behavior: "instant" }));
    const controls = await ask("What controls are visible");
    expect(controls).toContain("Open event in position 7");
    expect(controls).not.toMatch(/Open event in position [1-6]\b|Dentist|Castro|4:30|Hardware Standup|Firmware Demo/);
    await submit("Press Open event in position 7");
    expect(await phone.locator('[data-proto-id="cal-event-header"] h1').innerText()).toBe("Dentist Checkup");
    const detail = await ask("What controls are visible");
    expect(detail).toContain("Close event");
    expect(detail).not.toMatch(/Dentist|Castro|4:30|insurance/);
    await submit("Press Close event");
  };
  expect(await ask("What controls are visible")).not.toContain("Open event in position 7");
  await openDentist("cal-block-ev-dentist");
  await phone.locator('[data-proto-id="cal-month-trigger"]').click();
  await phone.locator('[data-proto-id="cal-layout-tabs-agenda"]').click();
  await openDentist("cal-ag-ev-ev-dentist");
  await phone.locator('[data-proto-id="cal-month-trigger"]').click();
  await phone.locator('[data-proto-id="cal-layout-tabs-timeline"]').click();
  await submit("Change the 4:30pm calendar event today to be at 6pm");
  await form.waitFor({ timeout: 3000 });
  await form.locator('[data-proto-id="cal-form-save"]').click();
  expect(await event.getAttribute("aria-label")).toContain("6:00 PM");
});

it('Keeps an unmatched Calendar answer in chat without unrelated approval cards (spec/app/calendar/sharing.md, "A late answer belongs to the message that asked for the edit")', async () => {
  const { page, phone, submit } = await preview("index");
  await selectNativeBuild(page);
  await submit("Change the 5pm calendar event today to be at 6pm");
  await phone.getByText("I couldn’t find a matching event today.", { exact: true }).waitFor({ timeout: 3000 });
  expect(await phone.locator('[data-proto-id="view-calendar-form"],[data-proto-id="asst-cal-proposal"],[data-proto-id="asst-avail-card"]').count()).toBe(0);
});

const calendarReview = 'spec/app/calendar/agent.md, "Story: Approve what the agent changes"';

it(`Retires a pending local Calendar review on sign-in and permits a fresh request (spec/app/calendar/agent.md, "Story: Approve what the agent changes"; spec/app/calendar/agent.md, "The status follows the request's state and whether its owner was verified")`, async () => {
  const { phone, page, scenario, submit } = await preview("account");
  const jump = page.getByRole("combobox", { name: "Jump to app" });
  const approval = phone.locator('[data-proto-id="asst-cal-proposal"]');
  const minimize = phone.getByRole("button", { name: "Minimize Ask Alpha" });
  await scenario("signed-out-local");
  await submit("Move Design Review to 1pm");
  await approval.waitFor({ timeout: 3000 });
  await minimize.click();
  await jump.selectOption("Settings");
  await phone.getByRole("button", { name: "Sign in", exact: true }).click();
  await phone.getByRole("button", { name: "Continue with Google" }).click();
  await phone.getByRole("button", { name: "Complete sign-in" }).click();
  await phone.locator('[data-proto-id="account-records-card"]').getByText("Ready", { exact: true }).waitFor();
  await phone.getByRole("button", { name: "Open Ask Alpha" }).click();
  expect(await approval.count()).toBe(0);
  const prompt = phone.getByRole("textbox", { name: "Ask Alpha" });
  await prompt.fill("Move Design Review to 1pm");
  await prompt.press("Enter");
  await approval.getByRole("button", { name: "Approve", exact: true })
    .and(approval.locator(`[data-story='${calendarReview}'][data-quint="approve"]`)).click();
  await minimize.click();
  await jump.selectOption("Calendar");
  expect(await phone.locator('.cal-event-block[data-id="ev-sync"]').getAttribute("aria-label")).toContain("1:00 PM");
});

it('Offers a Calendar review only for the active request in the launcher prototype (spec/app/calendar/agent.md, "The owner can decline")', async () => {
  const { phone, submit, page } = await preview("index");
  const approval = phone.locator('[data-proto-id="asst-cal-proposal"]');
  await submit("Move Design Review to 1pm");
  await approval.waitFor({ timeout: 3000 });
  expect(await approval.getByRole("button", { name: "Approve", exact: true })
    .and(approval.locator(`[data-story='${calendarReview}'][data-quint="approve"]`)).isEnabled()).toBe(true);
  await approval.getByRole("button", { name: "Decline", exact: true })
    .and(approval.locator(`[data-story='${calendarReview}'][data-quint="decline"]`)).click();
  expect(await approval.count()).toBe(0);
  const result = phone.locator('[data-proto-id="asst-cal-settled"]');
  expect(await result.innerText()).toContain("Declined");
  const prompt = phone.getByRole("textbox", { name: "Ask Alpha" });
  await prompt.fill("Can you remove my reminder?");
  await prompt.press("Enter");
  expect(await result.count()).toBe(0);
  expect(await approval.count()).toBe(0);
  await phone.getByRole("button", { name: "Minimize Ask Alpha" }).click();
  await page.getByRole("combobox", { name: "Jump to app" }).selectOption("Calendar");
  expect(await phone.locator('.cal-event-block[data-id="ev-sync"]').getAttribute("aria-label")).toContain("10:15 AM");
});

it.each(accountBuilds)('Shares exactly the clipped phone interval after an empty selection in %s (spec/app/calendar/sharing.md, "Story: Choose the calendars and see the answer before it is shared")', async build => {
  const { page, phone, scenario } = await preview("index");
  if (build === "native") await selectNativeBuild(page);
  await scenario("availability");
  const sheet = phone.locator('[data-proto-id="cal-avail-overlay"]');
  const check = sheet.locator('[data-quint="check"]');
  expect(await sheet.getByRole("checkbox", { checked: true }).count()).toBe(0);
  expect(await check.isDisabled()).toBe(true);
  await sheet.getByRole("checkbox", { name: /Phone calendar/ }).click();
  await check.click();
  const shown = [
    "Busy · 1 calendar",
    "Wed, Dec 9, 2026 · 12:00 PM – 5:00 PM · America/Los_Angeles (UTC−08:00)",
    "4:30 PM – 5:00 PM",
    "Transparent events ignored · 0",
  ];
  expect(await sheet.locator('[data-proto-id="ov-avail-answered"]').textContent()).toBe(shown.join("\n"));
  await sheet.locator('[data-quint="share"]').click();
  expect(await sheet.count()).toBe(0);
  expect(await phone.locator('.alpha[data-proto-id^="asst-bubble-availability-"] p').allTextContents()).toEqual(shown);
});

it('Refuses synced availability and retires stale choices on a new request, Back or navigation (spec/app/calendar/sharing.md, "Story: Choose the calendars and see the answer before it is shared")', async () => {
  const { page, phone, submit } = await preview("index");
  await selectNativeBuild(page);
  const jump = page.getByRole("combobox", { name: "Jump to app" });
  const review = phone.locator('[data-proto-id="asst-avail-card"]');
  const local = review.getByRole("checkbox", { name: /Phone calendar/ });
  const check = review.locator('[data-quint="check"]');
  await jump.selectOption("Notes");
  await submit("Am I free this afternoon?");
  expect(await review.count()).toBe(0);
  await jump.selectOption("Home");
  await submit("Check my availability");
  await local.click();
  await review.getByRole("checkbox", { name: /Work/ }).click();
  await check.click();
  expect(await review.innerText()).toContain("Availability is unknown");
  expect(await review.locator('[data-quint="share"]').count()).toBe(0);
  await review.locator('[data-quint="close"]').click();
  await submit("Am I free today from 1pm to 1:30pm?");
  await local.click();
  await check.click();
  expect(await review.innerText()).toContain("Free · 1 calendar");
  expect(await review.innerText()).toContain("1:00 PM – 1:30 PM");
  const prompt = phone.getByRole("textbox", { name: "Ask Alpha" });
  await prompt.fill("Summarize my notes");
  await prompt.press("Enter");
  expect(await review.count()).toBe(0);
  await submit("Am I free this afternoon?");
  await local.click();
  await page.keyboard.press("Escape");
  expect(await review.count()).toBe(0);
  await submit("Am I free this afternoon?");
  expect(await check.isDisabled()).toBe(true);
  await local.click();
  await check.click();
  await jump.selectOption("Calendar");
  await jump.selectOption("Home");
  expect(await review.count()).toBe(0);
  expect(await phone.locator('.alpha[data-proto-id^="asst-bubble-availability-"]').count()).toBe(0);
});

it('Withholds a free answer when Undo restores a busy interval before Share (spec/app/calendar/sharing.md, "Story: Choose the calendars and see the answer before it is shared")', async () => {
  const { page, phone, submit } = await preview("index");
  await page.clock.install({ time: new Date("2026-12-09T17:00:00Z") });
  await page.clock.pauseAt(new Date("2026-12-09T17:01:00Z"));
  await page.getByRole("combobox", { name: "Jump to app" }).selectOption("Calendar");
  const control = (id: string) => phone.locator(`[data-proto-id="${id}"]`);
  await control("cal-block-ev-dentist").click();
  await control("cal-event-menu-btn").click();
  await control("cal-menu-delete").click();
  await control("confirm-ok-btn").click();
  await submit("Am I free this afternoon?");
  await control("asst-avail-pick-phone-local").click();
  await control("asst-avail-check").click();
  expect(await control("asst-avail-answered").innerText()).toContain("Free · 1 calendar");
  await control("toast-undo-btn").click();
  await control("asst-avail-share").click();
  expect(await control("asst-avail-unknown").innerText()).toContain("Nothing was shared.");
  expect(await control("asst-avail-share").count()).toBe(0);
  expect(await phone.locator('.alpha[data-proto-id^="asst-bubble-availability-"]').count()).toBe(0);
});

it('Opens Calendar from the agenda (spec/app/home/cards.md, "Story: Open my day from a card")', async () => {
  const { action, phone } = await preview("index");
  await action("openCard").click();
  await phone.locator('[data-alpha-view="Calendar"]').waitFor();
});

it('Dismisses the offline plan notice on uncovered Home (spec/app/account/plan.md, "Story: Be told on Home when AI is off")', async () => {
  const { action, phone, scenario } = await preview("index");
  await scenario("offline");
  const notice = phone.getByText("You’re offline. Alpha is using your last verified plan.");
  await notice.waitFor();
  await action("dismissHomeNotice").and(phone.getByRole("button", { name: "Dismiss plan notice" })).click();
  expect(await notice.count()).toBe(0);
  expect(await action("dismissHomeNotice").count()).toBe(0);
});

it('Restores each default app separately (spec/app/phone/details.md, "Story: Keep Alpha as my phone and SMS app")', async () => {
  const { action, phone, scenario } = await preview("index");
  await scenario("phone-roles");
  const roles = phone.locator('[data-proto-id="phone-details-apps"]');
  await roles.getByText("System Phone").waitFor();
  await action("roleAsked").and(roles.getByRole("button", { name: "Set as default phone app" })).click();
  expect(await roles.getByText("Alpha", { exact: true }).count()).toBe(1);
  await roles.getByText("Google Messages").waitFor();
  await action("roleAsked").and(roles.getByRole("button", { name: "Set as default SMS app" })).click();
  expect(await roles.getByText("Alpha", { exact: true }).count()).toBe(2);
  expect(await action("roleAsked").count()).toBe(0);
});

it('Keeps my draft when declining, answering and hanging up (spec/app/phone/comms.md, "Story: Answer or decline a call while I talk to Alpha"; spec/app/phone/comms.md, "Story: Never lose End")', async () => {
  const { action, phone, scenario } = await preview("index");
  const draft = phone.getByRole("textbox", { name: "Ask Alpha" });
  const ongoing = phone.getByRole("region", { name: "Ongoing call" });
  for (const response of ["Decline", "Answer"]) {
    await scenario("incoming-call");
    await draft.fill("Remind me to call back");
    await action("ringChosen").and(phone.getByRole("button", { name: response, exact: true })).click();
    expect(await action("ringChosen").count()).toBe(0);
    expect(await ongoing.count()).toBe(response === "Answer" ? 1 : 0);
    expect(await draft.inputValue()).toBe("Remind me to call back");
    if (response === "Answer") {
      const end = ongoing.getByRole("button", { name: "End call" });
      await end.click();
      expect(await end.count()).toBe(0);
      expect(await draft.inputValue()).toBe("Remind me to call back");
    }
  }
});

it('Restores a contact draft between native calls from the same number and opens visible directory entries (spec/app/phone/index.md, "Story: Know when a call is live"; spec/app/phone/comms.md, "Story: Answer or decline a call while I talk to Alpha"; spec/app/contacts/index.md, "Story: Browse my contacts"; spec/app/contacts/index.md, "Story: Add or change a contact"; spec/app/contacts/index.md, "Story: Look at one contact"; spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', async () => {
  const { phone, page, scenario, submit, ask } = await preview("index");
  await selectNativeBuild(page);
  const button = (name: string) => phone.getByRole("button", { name, exact: true });
  await scenario("phone-log");
  await phone.getByRole("tab", { name: "Contacts" }).click();
  await button("New contact").click();
  const draft = phone.getByRole("dialog", { name: "New contact" });
  const name = draft.getByRole("textbox", { name: "Name", exact: true });
  const number = draft.getByRole("textbox", { name: "Phone", exact: true });
  await name.fill("Unsaved contact");
  await number.fill("5550188");
  await scenario("incoming-call");
  expect(await draft.count()).toBe(0);
  expect(await button("Answer call").isVisible()).toBe(true);
  await page.keyboard.press("Escape");
  expect(await name.inputValue()).toBe("Unsaved contact");
  expect(await number.inputValue()).toBe("5550188");
  expect(await draft.locator("[data-native-control]").count()).toBe(0);
  await scenario("incoming-call");
  expect(await draft.count()).toBe(0);
  await button("Decline call").click();
  expect(await name.inputValue()).toBe("Unsaved contact");
  expect(await number.inputValue()).toBe("5550188");
  expect(await draft.locator('[data-native-control="Name"]').count()).toBe(1);
  const save = draft.getByRole("button", { name: "Save", exact: true });
  await save.click();
  await page.getByRole("combobox", { name: "Jump to app" }).selectOption("Contacts");
  for (let position = 6; position <= 12; position++) {
    await button("New contact").click();
    await name.fill(`Orchid ${position}`);
    await save.click();
  }
  const open = "Open contact in position 12";
  await page.setViewportSize({ width: 375, height: 600 });
  expect(await ask(`Press ${open}`)).toContain("couldn’t find");
  await page.setViewportSize({ width: 375, height: 1800 });
  const directory = await ask("What controls are visible");
  expect(directory).toContain(open);
  expect(directory).not.toMatch(/Orchid|Unsaved contact|5550188/);
  await page.evaluate(() => {
    document.addEventListener("click", function retarget(event) {
      if (!(event.target instanceof HTMLElement) || event.target.dataset.act !== "ct-open") return;
      document.removeEventListener("click", retarget, true);
      const first = document.querySelector<HTMLElement>('[data-act="ct-open"]')?.dataset.id;
      if (first) event.target.dataset.id = first;
    }, true);
  });
  await submit(`Press ${open}`);
  expect(await phone.getByRole("button", { name: "Back to contacts" }).count()).toBe(0);
  await submit(`Press ${open}`);
  await phone.getByRole("heading", { name: "Orchid 12" }).waitFor();
  await submit("Press Back to contacts");
  await submit("Fill Search contacts with Unsaved contact");
  expect(await phone.getByRole("textbox", { name: "Search contacts" }).inputValue()).toBe("Unsaved contact");
  expect(await ask(`Press ${open}`)).toContain("couldn’t find");
  await submit("Press Open contact in position 1");
  await phone.getByRole("heading", { name: "Unsaved contact" }).waitFor();
});

it('Returns to the active native call after taking notes (spec/app/phone/index.md, "Story: Know when a call is live")', async () => {
  const { phone, page, scenario } = await preview("index");
  await selectNativeBuild(page);
  const button = (name: string) => phone.getByRole("button", { name, exact: true });
  await scenario("incoming-call");
  await button("Answer call").click();
  for (const label of ["Mute", "Speaker"]) {
    expect(await button(label).getAttribute("aria-pressed")).toBe("false");
    await button(label).click();
    expect(await button(label).getAttribute("aria-pressed")).toBe("true");
  }
  await page.keyboard.press("Escape");
  await button("Return to call").click();
  await button("Notes").click();
  expect(await phone.getByRole("textbox", { name: "Note title" }).inputValue()).toBe("Call with Daniel Park");
  await phone.getByRole("button", { name: /^Return to call/ }).click();
  expect(await button("Mute").getAttribute("aria-pressed")).toBe("true");
  await button("End call").click();
  expect(await button("End call").count()).toBe(0);
  expect(await phone.getByRole("tab", { name: "Recents" }).isVisible()).toBe(true);
});

it('Returns from the drawer preview and opens Notes from Home (spec/app/home/index.md, "Story: Open an app")', async () => {
  const { action, phone } = await preview("apps");
  await phone.getByRole("button", { name: "Close apps" }).click();
  await action("tilesShown").getByRole("button", { name: "Notes", exact: true }).click();
  await phone.locator('[data-alpha-view="Notes"]').waitFor();
});

it('Reviews schedule choices in the current native workflow draft and cancels without creating it (spec/app/workflows/automations.md, "Story: Create or edit an automation on a schedule"; spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', async () => {
  const { ask, phone, page, submit } = await preview("index");
  await selectNativeBuild(page);
  await page.getByRole("combobox", { name: "Jump to app" }).selectOption("Workflows");
  const button = (name: string) => phone.getByRole("button", { name, exact: true });
  const rows = phone.locator('[data-act="wf-open-detail"]');
  const before = await rows.count();
  const review = phone.getByRole("dialog");
  const approve = review.getByRole("button", { name: "Approve" });
  const date = phone.getByRole("textbox", { name: "Date (YYYY-MM-DD)" });
  const name = phone.getByRole("textbox", { name: "Name", exact: true });
  const edge = await rows.first().evaluate(row => {
    const dock = document.querySelector(".asst-dock-pill-wrap,.asst-stowed-wrap,.asst-dock-shell");
    const item = row.closest(".list-row");
    if (!dock || !item) throw new Error("Expected Workflows and Ask Alpha together");
    return dock.getBoundingClientRect().top - item.getBoundingClientRect().bottom + 1;
  });
  const clipped = await page.addStyleTag({ content: `[data-proto-id="wf-items-list"] { transform: translateY(${edge}px); }` });
  expect(await ask("Press Open routine in position 1")).toContain("couldn’t find");
  await clipped.evaluate(style => { style.parentNode?.removeChild(style); });
  const controls = await ask("What buttons are visible");
  expect(controls).toContain("Open routine in position 1");
  expect(controls).not.toMatch(/Daily Morning Brief|Receipt Note Archiver|Evening Inbox Triage/);
  await submit("Press Open routine in position 1");
  await phone.locator('[data-proto-id="view-wf-detail"]').getByText("Daily Morning Brief", { exact: true }).first().waitFor();
  await submit("Press Back");
  expect(await rows.count()).toBe(before);
  await submit("Press Add to Workflows");
  await submit("Press Automation");
  expect(await ask("What controls are visible")).not.toContain("Date (YYYY-MM-DD)");
  expect(await ask("Press Daily")).toContain("couldn’t find");
  await submit("Press One-time");
  await approve.waitFor();
  await name.fill("Temporary");
  await name.fill("");
  await approve.click();
  expect(await button("Daily").isDisabled()).toBe(true);
  expect(await date.count()).toBe(0);
  for (const preset of ["Weekdays", "Weekends", "Mondays", "One-time"]) {
    await submit(`Press ${preset}`);
    await approve.waitFor();
    expect(await button(preset).isEnabled()).toBe(true);
    await approve.click();
    expect(await button(preset).isDisabled()).toBe(true);
  }
  await date.scrollIntoViewIfNeeded();
  expect(await ask("What controls are visible")).toContain("Date (YYYY-MM-DD)");
  await submit("Fill Date (YYYY-MM-DD) with 2098-02-17");
  await approve.click();
  expect(await date.inputValue()).toBe("2098-02-17");
  await button("Daily").scrollIntoViewIfNeeded();
  await submit("Press Daily");
  await approve.click();
  expect(await date.count()).toBe(0);
  await button("Cancel").scrollIntoViewIfNeeded();
  await submit("Press Cancel");
  await review.getByRole("button", { name: "Cancel" }).click();
  await name.waitFor();
  await submit("Press Cancel");
  await approve.click();
  await button("Add to Workflows").waitFor();
  expect(await rows.count()).toBe(before);
});

it('Edits a stopped workflow in place and turns it off only on confirmation (spec/app/workflows/builder.md, "Story: Save a workflow on the agent once")', async () => {
  const { action, phone, page } = await preview("index");
  await selectNativeBuild(page);
  await page.getByRole("combobox", { name: "Jump to app" }).selectOption("Workflows");
  const rows = phone.locator('[data-act="wf-open-detail"]');
  const before = await rows.count();
  await phone.getByRole("button", { name: /^Daily Morning Brief/ }).click();
  expect(await phone.getByRole("button", { name: "Edit steps" }).count()).toBe(0);
  await action("stopRun").click();
  await action("openBuilder").click();
  const name = phone.getByLabel("Workflow name", { exact: true });
  expect(await name.inputValue()).toBe("Daily Morning Brief");
  expect(await phone.getByLabel("Schedule time").inputValue()).toBe("07:00");
  await phone.getByText("Workflow steps (4)", { exact: true }).waitFor();
  await name.fill("Morning review");
  await phone.getByLabel("Step details").fill("Check tomorrow’s events");
  await phone.getByRole("button", { name: "Add step", exact: true }).click();
  await action("reviewSave").click();
  await phone.getByText(/This updates the existing workflow. It will be off after saving./).waitFor();
  await phone.getByRole("button", { name: "Cancel", exact: true }).click();
  await page.keyboard.press("Escape");
  expect(await phone.getByRole("switch", { name: "Toggle Daily Morning Brief" }).getAttribute("aria-checked")).toBe("true");
  await action("openBuilder").click();
  expect(await name.inputValue()).toBe("Morning review");
  await action("reviewSave").click();
  await action("confirmSave").and(phone.getByRole("button", { name: "Save workflow" })).click();
  expect(await phone.getByRole("switch", { name: "Toggle Morning review" }).getAttribute("aria-checked")).toBe("false");
  await phone.locator('[data-proto-id="wf-runs-list"]').getByText("Stopped", { exact: true }).waitFor();
  await action("openBuilder").click();
  await phone.getByText("Workflow steps (5)", { exact: true }).waitFor();
  await phone.getByText("Check tomorrow’s events", { exact: true }).waitFor();
  await page.keyboard.press("Escape");
  await page.keyboard.press("Escape");
  expect(await rows.count()).toBe(before);
  await rows.filter({ hasText: "Morning review" }).waitFor();
});

it('Leaves untouched steps without a draft and prevents stale edits (spec/app/workflows/builder.md, "Story: Write a workflow step by step"; spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', async () => {
  const { action, phone, page, ask, submit } = await preview("workflows");
  const toggle = phone.getByRole("switch", { name: "Toggle Receipt Note Archiver" });
  await phone.getByRole("button", { name: /^Receipt Note Archiver/ }).click();
  await action("openBuilder").click();
  const step = phone.getByRole("combobox", { name: "Step", exact: true });
  await step.scrollIntoViewIfNeeded();
  await submit("Press Step");
  await phone.getByRole("option", { name: "Calendar" }).waitFor();
  await page.keyboard.press("Escape");
  await step.waitFor();
  await page.keyboard.press("Escape");
  await toggle.click();
  await action("openBuilder").click();
  const name = phone.getByLabel("Workflow name", { exact: true });
  await name.fill("Archive receipts");
  await page.keyboard.press("Escape");
  await toggle.click();
  await action("openBuilder").click();
  await phone.getByText("This workflow changed. Your draft is still on this phone.", { exact: true }).waitFor();
  expect(await action("reviewSave").count()).toBe(0);
  expect(await name.count()).toBe(0);
  await phone.getByRole("button", { name: "Discard draft" }).click();
  await phone.getByRole("button", { name: "Confirm discard" }).click();
  await action("openBuilder").click();
  expect(await name.inputValue()).toBe("Receipt Note Archiver");
  await step.scrollIntoViewIfNeeded();
  await submit("Fill Step with Calendar");
  expect(await step.innerText()).toContain("Calendar");
  await submit("Press Step");
  expect(await ask("Press Selected notes")).toContain("couldn’t find");
  await submit("Press Compose text");
  const source = phone.getByRole("combobox", { name: "Input from", exact: true });
  await source.scrollIntoViewIfNeeded();
  expect(await source.innerText()).toContain("Step 3");
  await submit("Press Input from");
  await submit("Press Step 1");
  expect(await source.innerText()).toContain("Step 1");
  await submit("Fill Input from with Step 2");
  expect(await source.innerText()).toContain("Step 2");
  const details = phone.getByLabel("Step details");
  await details.fill("Keep the amounts");
  await step.scrollIntoViewIfNeeded();
  expect(await ask("Fill Step with Calendar")).toContain("couldn’t find");
  expect(await details.inputValue()).toBe("Keep the amounts");
  await phone.getByRole("button", { name: "Add step", exact: true }).click();
  await phone.getByText("Step 2 · Keep the amounts", { exact: true }).waitFor();
  const remove = phone.getByRole("button", { name: "Remove last step", exact: true });
  await details.fill("Only for the second step");
  await remove.click();
  await remove.click();
  expect(await details.inputValue()).toBe("Only for the second step");
  await remove.click();
  expect(await source.innerText()).toContain("Step 1");
  expect(await details.inputValue()).toBe("");
  await details.fill("Only for Compose text");
  await step.click();
  await phone.getByRole("option", { name: "Supplied text", exact: true }).click();
  expect(await details.inputValue()).toBe("");
});

it('Stops the pending run from Workflows (spec/app/workflows/runs.md, "Story: Stop a run")', async () => {
  const { action, phone, page } = await preview("index");
  await page.getByRole("link", { name: "Workflows" }).click();
  await phone.getByRole("button", { name: /^Daily Morning Brief/ }).click();
  await action("stopRun").and(phone.getByRole("button", { name: "Stop run" })).click();
  await phone.getByText("Run stopped", { exact: true }).waitFor();
  await phone.locator('[data-proto-id="wf-runs-list"]').getByText("Stopped", { exact: true }).waitFor();
  expect(await action("stopRun").count()).toBe(0);
});

it.each(["index", "workflows"])('Reviews the newest missed morning digest and requests it once from %s (spec/app/digests/schedules.md, "Story: Run a missed digest")', async (entry) => {
  const { action, phone } = await preview(entry);
  const button = (name: string) => phone.getByRole("button", { name, exact: true });
  if (entry === "index") await button("Workflows").click();
  await button("Add to Workflows").click();
  await phone.getByRole("button", { name: /^Scheduled digest/ }).click();
  const morning = phone.getByRole("button", { name: /^Morning digest/ });
  const evening = phone.getByRole("button", { name: /^Evening digest/ });
  const offer = action("reviewRunNow").and(button("Run missed digest"));
  const results = phone.locator('[data-proto-id="wf-dig-results"]');
  await results.getByText(/Missed Today/).waitFor();
  const kept = await results.innerText();
  await evening.click();
  await button("Resume").waitFor();
  expect(await button("Run missed digest").count()).toBe(0);
  await morning.click();
  await offer.waitFor();
  await button("Pause").click();
  await phone.getByRole("dialog").getByRole("button", { name: "Pause" }).click();
  expect(await button("Run missed digest").count()).toBe(0);
  await button("Resume").click();
  await phone.getByRole("dialog").getByRole("button", { name: "Resume" }).click();
  await offer.waitFor();
  await button("Schedule digest").click();
  expect(await button("Run missed digest").count()).toBe(0);
  await button("Cancel").click();
  await offer.click();
  const review = phone.getByRole("dialog", { name: "Run missed “Morning digest” now?" });
  await review.getByText("Runs missed digest once.").waitFor();
  expect(await offer.count()).toBe(0);
  await action("cancelRunNow").and(button("Cancel")).click();
  await offer.click();
  expect(await results.innerText()).toBe(kept);
  await action("confirmRunNow").and(button("Run now")).click();
  await phone.getByText("Morning digest requested", { exact: true }).waitFor();
  expect(await review.count()).toBe(0);
  await evening.click();
  await morning.click();
  expect(await button("Run missed digest").count()).toBe(0);
  expect(await results.innerText()).toBe(kept);
});

it.each(accountBuilds)('Back keeps the %s Talk controls active until Stop (spec/app/voice/index.md, "Story: Go where the conversation takes me"; spec/app/shell/index.md, "Story: Move between Home and the apps")', async (build) => {
  const { action, phone, scenario, page } = await preview("index");
  if (build === "native") await selectNativeBuild(page);
  await scenario("voice");
  const button = (name: string) => phone.getByRole("button", { name, exact: true });
  await button("Mute speaker").click();
  await action("mute").click();
  await page.keyboard.press("Escape");
  await button("Open conversation").waitFor();
  await page.getByRole("combobox", { name: "Jump to app" }).selectOption("Notes");
  expect(await button("Unmute speaker").getAttribute("aria-pressed")).toBe("true");
  expect(await action("unmute").getAttribute("aria-pressed")).toBe("true");
  await button("Stop voice conversation").click();
  expect(await phone.getByRole("region", { name: "Voice conversation" }).count()).toBe(0);
});

it('Keeps an unclear first clip in native Talk for review and discards it on Stop (spec/app/voice/index.md, "Story: Go where the conversation takes me")', async () => {
  const { action, phone, scenario, page } = await preview("index");
  await selectNativeBuild(page);
  const draft = phone.getByRole("textbox", { name: "Ask Alpha" });
  const button = (name: string) => phone.getByRole("button", { name, exact: true });
  await scenario("voice-handoff");
  const note = phone.getByText("First part unclear. Review before sending.");
  await expect.poll(() => note.evaluate(el => {
    const box = el.getBoundingClientRect();
    return el === document.elementFromPoint(box.left + box.width / 2, box.top + box.height / 2);
  })).toBe(true);
  await page.keyboard.press("Escape");
  await page.getByRole("combobox", { name: "Jump to app" }).selectOption("Clock");
  expect(await action("sendTurn").count()).toBe(0);
  await action("handoffDraftOnly").and(button("Review voice draft")).click();
  expect(await draft.inputValue()).toBe("my calendar");
  expect(await button("my calendar").count()).toBe(0);
  expect(await button("Stop voice conversation").count()).toBe(0);
  await draft.fill("Review my calendar");
  await phone.locator('[data-proto-id="asst-send-btn"]').click();
  expect(await button("Review my calendar").count()).toBe(1);
  await scenario("voice-handoff");
  await button("Stop voice conversation").click();
  expect(await draft.inputValue()).toBe("");
  expect(await button("my calendar").count()).toBe(0);
});

it('Discards muted speech and finishes one reply in the native Talk pill across apps (spec/app/voice/index.md, "Story: Mute, interrupt and stop"; spec/app/voice/index.md, "Story: Go where the conversation takes me")', async () => {
  const { action, phone, scenario, page } = await preview("assistant");
  await page.clock.install({ time: new Date("2026-01-01T00:00:00Z") });
  await selectNativeBuild(page);
  await page.clock.pauseAt(new Date("2026-01-01T01:00:00Z"));
  await scenario("voice");
  const button = (name: string) => phone.getByRole("button", { name, exact: true });
  const interim = phone.locator('[data-proto-id="asst-voice-interim"]');
  await interim.waitFor();
  await action("mute").click();
  expect(await interim.count()).toBe(0);
  await button("Voice activity").click();
  await button("Voice activity").click();
  expect(await action("sendTurn").isDisabled()).toBe(true);
  expect(await interim.count()).toBe(0);
  await action("unmute").click();
  await button("Voice activity").click();
  await action("sendTurn").click();
  await button("Minimize Ask Alpha").click();
  await page.getByRole("combobox", { name: "Jump to app" }).selectOption("Notes");
  const voice = phone.getByRole("region", { name: "Voice conversation" });
  await page.clock.runFor(2000);
  expect(await voice.getByRole("status").textContent()).toBe("Speaking");
  await page.clock.runFor(4000);
  expect(await voice.getByRole("status").textContent()).toBe("Listening");
  await button("Open conversation").click();
  expect(await phone.getByRole("button", { name: /Move my 2 PM review/ }).count()).toBe(0);
  expect(await button("What is next on my schedule today?").count()).toBe(1);
  expect(await phone.getByRole("button", { name: /Want me to join 5 minutes early/ }).count()).toBe(1);
});

it('Keeps Read aloud out of Talk and dictation (spec/app/voice/output.md, "Story: Listen to a message, a note or a page"; spec/app/voice/index.md, "Story: Hold a spoken conversation"; spec/app/voice/index.md, "Story: Dictate into a field")', async () => {
  const { action, phone, scenario } = await preview("assistant");
  const reply = phone.getByRole("button", { name: /Here is your morning snapshot/ });
  const composer = phone.locator('[data-proto-id="asst-composer"]');
  for (const name of ["Talk to Alpha", "Dictate message"]) {
    if (name === "Dictate message") {
      await scenario("dictation");
      await phone.getByRole("button", { name: "Switch to keyboard" }).click();
    }
    expect(await composer.getByRole("button", { name: /^(Talk to Alpha|Dictate message)$/ }).count()).toBe(1);
    await reply.click();
    await action("read").click();
    await phone.getByText("Reading aloud", { exact: true }).waitFor();
    await composer.getByRole("button", { name, exact: true }).click();
    expect(await phone.getByText("Reading aloud", { exact: true }).count()).toBe(0);
    await reply.click();
    expect(await action("read").isDisabled()).toBe(true);
    await reply.click();
    await phone.getByRole("button", { name: name === "Dictate message" ? "Switch to keyboard" : "Stop voice conversation", exact: true }).click();
  }
  await reply.click();
  await action("read").click();
  await action("stop").and(phone.getByRole("button", { name: "Stop", exact: true })).click();
  expect(await phone.getByText("Reading aloud", { exact: true }).count()).toBe(0);
});

it.each(accountBuilds)(`Answers a named question once in %s without sending the draft (spec/app/assistant/chats.md, "Story: Act on Alpha's newest answer"; spec/app/signal/index.md, "An agent-proposed Signal send dispatches only after the owner explicitly approves a pending proposal")`, async (build) => {
  const { action, phone, page } = await preview("assistant");
  if (build === "native") await selectNativeBuild(page);
  const button = (name: string) => phone.getByRole("button", { name, exact: true });
  const answers = action("answerQuestion");
  const jump = async (title: RegExp) => {
    await button("Chat actions").click();
    await phone.getByRole("button", { name: /^Search chat/ }).click();
    await phone.getByRole("button", { name: title }).first().click();
  };
  const field = phone.getByRole("textbox", { name: "Ask Alpha" });
  const reviews = phone.locator('[data-proto-id="asst-email-draft-card"],[data-proto-id="assistant-messaging-drafts"]');
  const signalReview = phone.locator('[data-proto-id="assistant-signal-draft"]');
  const original = await signalReview.allTextContents();
  expect(original).toHaveLength(build === "launcher" ? 1 : 0);
  expect(await reviews.count()).toBe(2);
  await jump(/^Q2 design review prep/);
  expect(await reviews.count()).toBe(0);
  expect(await signalReview.count()).toBe(0);
  expect(await answers.allTextContents()).toEqual(["Themes", "Voice", "Home"]);
  for (const text of ["My draft", "   "]) {
    await field.fill(text);
    expect(await answers.and(button("Themes")).isDisabled()).toBe(true);
    expect(await field.inputValue()).toBe(text);
  }
  await field.fill("");
  await button("Chat actions").click();
  await phone.getByRole("button", { name: /^Attach media/ }).click();
  await button("Whiteboard_Q2.jpg").click();
  await button("Attach (1)").click();
  expect(await answers.count()).toBe(0);
  await button("Clear Whiteboard_Q2.jpg").click();
  await button("Talk to Alpha").click();
  expect(await answers.count()).toBe(0);
  await button("Stop voice conversation").click();
  await phone.getByRole("button", { name: /Which topic should we cover first/ }).click();
  expect(await answers.count()).toBe(0);
  await button("Fork").click();
  await answers.and(button("Themes")).click();
  const transcript = phone.locator('[data-proto-id="asst-transcript"]');
  expect(await transcript.locator(".asst-msg-wrap.user .asst-bubble-text").allTextContents())
    .toEqual(["Pull key points from the Q2 design notes.", "Themes"]);
  expect(await transcript.innerText()).toContain("Compare one screen across all six themes.");
  expect(await answers.count()).toBe(0);
  await button("Return to original").click();
  await button("Minimize Ask Alpha").click();
  await button("Open Ask Alpha").click();
  expect(await transcript.innerText()).toContain("Which topic should we cover first?");
  expect(await transcript.innerText()).not.toContain("Compare one screen");
  expect(await answers.count()).toBe(0);
  await field.fill("Send Signal Bring the theme samples.");
  await field.press("Enter");
  expect(await signalReview.innerText()).toContain("Bring the theme samples.");
  await jump(/^Morning prep & drafts/);
  expect(await reviews.count()).toBe(2);
  expect(await signalReview.allTextContents()).toEqual(original);
  await jump(/^Q2 design review prep/);
  expect(await signalReview.innerText()).toContain("Bring the theme samples.");
});

it.each(["Core", "split"])('Fills only the current typed %s sheet draft and keeps staged shares private (spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"; spec/app/assistant/composer.md, "Story: Keep what I am writing")', async sheet => {
  const { action, phone, page, scenario } = await preview("assistant");
  await selectNativeBuild(page);
  const split = sheet === "split";
  if (split) await scenario("split-sheet");
  const button = (name: string) => phone.getByRole("button", { name, exact: true });
  const draft = phone.getByRole("textbox", { name: "Ask Alpha" });
  const transcript = phone.locator(".asst-msg-wrap");
  const original = await transcript.allTextContents();
  const send = action("nativeDraftFillAllowed").and(button("Send"));
  const fill = "Fill Message Alpha with";
  const invalid = "Could you please fill Message Alpha on the Ask Alpha sheet with: private draft";
  await draft.fill(invalid);
  await draft.press("Enter");
  expect(await draft.inputValue()).toBe(invalid);
  for (const suffix of ["", "   ", ": private", "\tprivate", ...(split ? [" a\u2028b", " " + "x".repeat(4001)] : [])]) {
    await draft.fill(fill + suffix);
    await draft.press("Enter");
    expect(await draft.inputValue()).toBe(fill + suffix);
  }
  await draft.fill(fill + " retired");
  await button("Minimize Ask Alpha").click();
  await button("Open Ask Alpha").click();
  await send.click();
  expect(await draft.inputValue()).toBe(fill + " retired");
  expect(await transcript.allTextContents()).toEqual(original);
  const literal = "  <private> & notes  ";
  for (const prefix of ["  Please ", "Would you please, "]) {
    await draft.fill(prefix + "fill Message Alpha on the Ask Alpha sheet with " + literal);
    await send.click();
    expect(await draft.inputValue()).toBe(literal);
  }
  expect(await transcript.allTextContents()).toHaveLength(original.length + (split ? 0 : 2));
  if (!split) expect((await phone.locator("[data-screen-reply]").allInnerTexts()).map((text) => text.trim())).toEqual(["Filled Message Alpha.", "Filled Message Alpha."]);
  const after = await transcript.allTextContents();
  await button("Chat actions").click();
  await phone.getByRole("button", { name: /^Attach media/ }).click();
  await button("Whiteboard_Q2.jpg").click();
  await button("Attach (1)").click();
  await draft.fill(fill + " unsent");
  await draft.press("Enter");
  expect(await draft.inputValue()).toBe(split ? "unsent" : fill + " unsent");
  expect(await transcript.allTextContents()).toEqual(after);
  await button("Clear Whiteboard_Q2.jpg").click();
  await draft.fill("Fill Message Alpha without sending anything");
  await draft.press("Enter");
  expect(await draft.inputValue()).toBe("");
  expect(await phone.locator(".asst-msg-wrap.user .asst-bubble-text").last().innerText()).toBe("Fill Message Alpha without sending anything");
  expect((await transcript.allTextContents()).join(" ")).not.toMatch(/<private>|retired|unsent/);
});

it('Keeps a dictated command and an unavailable Assistant app fill out of native chat (spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"; spec/app/voice/index.md, "Story: Hold a spoken conversation"; spec/app/voice/index.md, "Story: Dictate into a field")', async () => {
  const { action, phone, page, scenario } = await preview("assistant");
  await selectNativeBuild(page);
  const button = (name: string) => phone.getByRole("button", { name, exact: true });
  const draft = phone.getByRole("textbox", { name: "Ask Alpha" });
  const command = "Fill Message Alpha with spoken words";
  const posted = phone.locator(".asst-msg-wrap.user");
  const before = await posted.allTextContents();
  await scenario("spoken-fill");
  await action("sendTurn").click();
  await button("Stop voice conversation").click();
  expect(await draft.inputValue()).toBe("");
  expect(await posted.allTextContents()).toEqual(before);
  await scenario("dictation");
  await button("Switch to keyboard").click();
  expect(await draft.evaluate((input) => input === document.activeElement)).toBe(true);
  await draft.fill("Hold this");
  await phone.locator('[data-proto-id="asst-composer"]').getByRole("button", { name: "Send", exact: true }).waitFor();
  expect(await button("Dictate message").count()).toBe(0);
  await draft.fill("");
  await button("Dictate message").click();
  await button("Finish").click();
  await phone.getByRole("textbox", { name: "Transcribed text" }).fill(command);
  await button("Use in draft").click();
  expect(await draft.evaluate((input) => input === document.activeElement)).toBe(true);
  await draft.press("Enter");
  expect(await draft.inputValue()).toBe(command);
  await draft.fill("Fill Message Alpha in the Assistant app with private note");
  await draft.press("Enter");
  expect(await draft.inputValue()).toBe("");
  expect(await posted.allTextContents()).toEqual(before);
  expect(await phone.locator("[data-screen-reply]").innerText()).toContain("Open the Assistant app");
  expect(await phone.locator('[data-proto-id="asst-transcript"]').innerText()).not.toContain("private note");
  await scenario("contact-request");
  await draft.fill(command);
  await draft.press("Enter");
  expect(await draft.inputValue()).toBe(command);
  expect(await posted.allTextContents()).toEqual(before);
});

it('Offers to send only a nonblank draft (spec/app/assistant/composer.md, "Story: Keep what I am writing")', async () => {
  const { action, phone } = await preview("assistant");
  const field = action("edit").and(phone.getByRole("textbox", { name: "Ask Alpha" }));
  const composer = phone.locator('[data-proto-id="asst-composer"]');
  const send = composer.getByRole("button", { name: "Send", exact: true });
  await field.fill("Meet at noon");
  await send.waitFor();
  expect(await composer.getByRole("button", { name: /^(Talk to Alpha|Dictate message)$/ }).count()).toBe(0);
  await field.fill("   ");
  await send.waitFor({ state: "hidden" });
  await composer.getByRole("button", { name: "Talk to Alpha" }).waitFor();
});

it('Previews the selected photo before and after sending (spec/app/assistant/attachments.md, "Story: See what I sent")', async () => {
  const { action, phone } = await preview("assistant");
  const button = (name: string) => phone.getByRole("button", { name, exact: true });
  const previewPhoto = async (name: string) => {
    await action("preview").and(button("Preview " + name)).click();
    const dialog = phone.getByRole("dialog", { name });
    await dialog.waitFor();
    await action("closePreview").and(dialog.getByRole("button", { name: "Close" })).click();
    expect(await dialog.count()).toBe(0);
  };
  await button("Chat actions").click();
  await phone.getByRole("button", { name: /^Attach media/ }).click();
  await button("Whiteboard_Q2.jpg").click();
  await button("Sightglass_menu.jpg").click();
  await button("Attach (2)").click();
  await previewPhoto("Whiteboard_Q2.jpg");
  const composer = phone.locator('[data-proto-id="asst-composer"]');
  await action("edit").fill("Where did we meet?");
  await composer.getByRole("button", { name: "Send", exact: true }).click();
  await phone.getByText("Where did we meet?", { exact: true }).waitFor();
  expect(await composer.locator('[data-quint="preview"]').count()).toBe(0);
  await previewPhoto("Sightglass_menu.jpg");
});

it('Closes each Android entry and searches chat from the Home bar (spec/app/startup/index.md, "Story: Be called up as the assistant"; spec/app/shell/index.md, "Story: Open text Ask Alpha from Android"; spec/app/assistant/search.md, "Story: Search my conversations")', async () => {
  const { action, phone, scenario } = await preview("assistant");
  for (const [state, close, label] of [["assistant-only", "leave", "Close"], ["text-ask", "closeTextAsk", "Close Ask Alpha"]] as const) {
    await scenario(state);
    await action("edit").fill("Plan tomorrow");
    await action(close).and(phone.getByRole("button", { name: label, exact: true })).click();
    expect(await action("edit").count()).toBe(0);
    await phone.getByRole("navigation", { name: "Apps on Home" }).waitFor();
  }
  const actions = phone.getByRole("button", { name: "Chat actions", exact: true });
  const menu = phone.getByRole("dialog", { name: "Chat actions", exact: true });
  for (const entry of ["bar", "sheet"]) {
    await actions.click();
    expect(await menu.getByRole("button", { name: /^Attach media/ }).count()).toBe(1);
    expect(await menu.getByRole("button", { name: /^(Share current email|Voice:)/ }).count()).toBe(0);
    if (entry === "bar") await menu.getByRole("button", { name: "Close Chat actions" }).click();
  }
  await menu.getByRole("button", { name: /^Search chat/ }).click();
  await phone.getByRole("searchbox", { name: "Search conversations" }).fill("Q2 design");
  await phone.getByRole("button", { name: /^Q2 design review prep/ }).first().click();
  await phone.getByRole("button", { name: "Themes", exact: true }).waitFor();
});

it('Dismisses a review only after a downward pull without deciding the request (spec/app/shell/gestures.md, "Story: Put a sheet away with a finger")', async () => {
  const { action, page, phone } = await preview("approvals");
  const sheet = action("sheetRelease").and(phone.getByRole("dialog"));
  const first = await action("approve").getAttribute("data-req-id");
  expect(first).toBeTruthy();
  const pull = async (distance: number) => {
    const { x, y, scale } = await sheet.evaluate((panel) => {
      if (!(panel instanceof HTMLElement)) throw new Error("missing approval sheet");
      const box = panel.getBoundingClientRect();
      const scale = box.height / panel.offsetHeight;
      return { x: box.x + box.width / 2, y: box.y + 12 * scale, scale };
    });
    await touch(page, [[x, y], [x, y + 24 * scale], [x, y + distance * scale]]);
  };
  await pull(40);
  await sheet.evaluate((panel) => Promise.all(panel.getAnimations().map((animation) => animation.finished)).then(() => undefined));
  expect(await action("approve").getAttribute("data-req-id")).toBe(first);
  await pull(104);
  await sheet.waitFor({ state: "detached", timeout: 5000 });
  expect(await phone.getByText(/^(Approved|Declined): /).count()).toBe(0);
});

it('Moves to the next request after each decision (spec/app/approvals/proposal.md, "Story: Decide"; spec/app/approvals/index.md, "Story: One action at a time")', async () => {
  const { action, phone } = await preview("approvals");
  const approve = action("approve");
  const decline = action("decline");
  const first = await approve.getAttribute("data-req-id");
  await decline.and(phone.getByRole("button", { name: "Decline" })).click();
  const next = await approve.getAttribute("data-req-id");
  expect(next).not.toBe(first);
  await approve.click();
  expect(new Set([first, next, await decline.getAttribute("data-req-id")]).size).toBe(3);
});

it('Keeps incompatible downloads removable and out of use (spec/app/account/provider.md, "Story: See where my requests go")', async () => {
  const { phone, scenario } = await preview("index");
  await scenario("model-memory");
  const installed = phone.locator('[data-proto-id="ai-model-gemma-4-e2b-it-q4"]');
  await installed.getByText("Needs more RAM").waitFor();
  expect(await installed.getByText("Ready", { exact: true }).count()).toBe(0);
  expect(await installed.getByRole("button", { name: "Activate" }).isDisabled()).toBe(true);
  expect(await installed.getByRole("button", { name: /Delete/ }).isEnabled()).toBe(true);
  const absent = phone.locator('[data-proto-id="ai-model-qwen3.5-4b-q4"]');
  expect(await absent.getByRole("button", { name: "Download" }).isDisabled()).toBe(true);
});

it.each(accountBuilds)('Reviews a %s key before saving and never silently resumes a paused engine (spec/app/account/provider.md, "Story: Use my own key")', async (build) => {
  const { page, phone } = await preview("account");
  if (build === "native") await selectNativeBuild(page);
  await phone.getByRole("tab", { name: "AI", exact: true }).click();
  const slot = phone.locator('[data-proto-id="ai-key-cerebras"]');
  const card = phone.locator('[data-proto-id="ai-model-mode-card"]');
  const check = async () => {
    await slot.getByRole("button", { name: "Add key" }).click();
    await slot.getByPlaceholder("Paste API key").fill("sample-key");
    await slot.getByRole("button", { name: "Check key" }).click();
  };
  const review = phone.locator('[data-proto-id="ai-switch-key-dialog"]');
  await slot.getByRole("button", { name: "Add key" }).click();
  await slot.getByPlaceholder("Paste API key").fill("withdrawn-sample");
  await phone.getByRole("tab", { name: "Overview", exact: true }).click();
  await phone.getByRole("tab", { name: "AI", exact: true }).click();
  expect(await slot.getByPlaceholder("Paste API key").count()).toBe(0);
  await check();
  await review.getByRole("button", { name: "Cancel" }).click();
  await slot.getByText("None", { exact: true }).waitFor();
  await check();
  if (build === "launcher") {
    await review.getByRole("button", { name: "Save without switching" }).click();
    const save = phone.locator('[data-proto-id="ai-save-key-dialog"]');
    await save.getByRole("button", { name: "Save key" }).click();
    await slot.getByText("Saved on device").waitFor();
    expect(await card.getByRole("tab", { name: "Alpha Cloud" }).getAttribute("aria-selected")).toBe("true");
    await card.getByRole("tab", { name: "Own API Key" }).click();
    await review.getByRole("button", { name: "Confirm" }).click();
  } else {
    await review.getByRole("button", { name: "Use key" }).click();
  }
  await slot.getByRole("button", { name: "Remove" }).click();
  await check();
  await review.getByText("Cerebras receives your key, message, conversation and the context you allow.").waitFor();
  expect(await review.getByRole("button", { name: "Save without switching" }).count()).toBe(0);
  await review.getByRole("button", { name: "Cancel" }).click();
  await card.getByText("Save a text key to finish setup.").waitFor();
  await check();
  await review.getByRole("button", { name: "Use key" }).click();
  await card.getByText("Using your saved Cerebras text key.").waitFor();
  const voice = phone.locator('[data-proto-id="ai-key-voice"]');
  await voice.getByRole("button", { name: "Add key" }).click();
  await voice.getByPlaceholder("Paste API key").fill("sample-voice-key");
  await voice.getByRole("button", { name: "Check key" }).click();
  const saveVoice = phone.locator('[data-proto-id="ai-save-voice-dialog"]');
  await saveVoice.getByRole("button", { name: "Save voice key" }).click();
  await voice.getByText("Saved on device").waitFor();
  await card.getByText("Using your saved Cerebras text key.").waitFor();
});

it('Shows the installed model only while it is active on this phone (spec/app/account/provider.md, "Story: See where my requests go")', async () => {
  const { phone } = await preview("account");
  await phone.getByRole("tab", { name: "AI", exact: true }).click();
  const card = phone.locator('[data-proto-id="ai-model-mode-card"]');
  const catalog = phone.locator('[data-proto-id="ai-local-models"]');
  const unload = catalog.getByRole("button", { name: "Unload" });
  expect(await unload.count()).toBe(0);
  const gemma = catalog.locator('[data-proto-id="ai-model-gemma-4-e2b-it-q4"]');
  await gemma.getByRole("button", { name: "Activate" }).click();
  await card.getByText("Gemma 4 E2B IT (Q4_0) runs on this phone.").waitFor();
  expect(await unload.count()).toBe(1);
  const images = catalog.locator('[data-proto-id="ai-model-gemma-4-e2b-it-q4-vision"]');
  await images.getByRole("button", { name: "Download" }).click();
  await images.getByRole("button", { name: /Delete/ }).waitFor();
  expect(await images.getByRole("button", { name: "Activate" }).count()).toBe(0);
  expect(await gemma.getByRole("button", { name: "Unload" }).count()).toBe(1);
  const cloud = card.getByRole("tab", { name: "Alpha Cloud" });
  const review = phone.locator('[data-proto-id="ai-switch-cloud-dialog"]');
  await cloud.click();
  await review.getByText("Alpha Cloud receives your message, conversation and the context you allow.").waitFor();
  await review.getByRole("button", { name: "Cancel" }).click();
  expect(await unload.count()).toBe(1);
  await cloud.click();
  const confirm = review.getByRole("button", { name: "Confirm" });
  expect(await confirm.getAttribute("data-screen-observe-only")).toBe("");
  expect(await confirm.getAttribute("data-quint")).toBe("choose");
  await confirm.click();
  expect(await unload.count()).toBe(0);
  await card.getByRole("tab", { name: "On-Device" }).click();
  await card.getByText("Activate a downloaded chat model to finish setup.").waitFor();
  await card.getByRole("tab", { name: "Own API Key" }).click();
  await card.getByText("Activate a downloaded chat model to finish setup.").waitFor();
  await phone.getByPlaceholder("Paste API key").waitFor();
  await gemma.getByRole("button", { name: "Activate" }).click();
  await unload.click();
  await gemma.getByRole("button", { name: "Activate" }).waitFor();
  const embedding = catalog.locator('[data-proto-id="ai-model-bge-small-en-v1.5"]');
  await embedding.getByRole("button", { name: "Download" }).click();
  const activate = embedding.getByRole("button", { name: "Activate" });
  await activate.waitFor();
  expect(await activate.isDisabled()).toBe(true);
  expect(await unload.count()).toBe(0);
  await gemma.getByRole("button", { name: /Delete/ }).click();
  await phone.locator('[data-proto-id="ai-model-delete-dialog"]').getByRole("button", { name: "Delete", exact: true }).click();
  expect(await images.count()).toBe(0);
});

it.each(accountBuilds)('Only the owner can release a Stop in %s Account (spec/app/account/index.md, "Story: Have the agent running")', async (build) => {
  const { action, submit, page, phone, scenario } = await preview("account");
  if (build === "native") await selectNativeBuild(page);
  const jump = page.getByRole("combobox", { name: "Jump to app" });
  const start = action("start").and(phone.getByRole("button", { name: "Start agent", exact: true }));
  await scenario("offline");
  await jump.selectOption("Settings");
  await phone.locator('[data-proto-id="account-records-card"]').waitFor();
  expect(await start.count()).toBe(0);
  await scenario("agent-stopped");
  expect(await start.getAttribute("data-screen-observe-only")).toBe("");
  const review = await start.getAttribute("data-review");
  await jump.selectOption("Clock");
  await jump.selectOption("Settings");
  expect(await start.getAttribute("data-review")).not.toBe(review);
  await jump.selectOption("Home");
  expect(await phone.getByRole("button", { name: "Talk to Alpha" }).isDisabled()).toBe(true);
  await jump.selectOption("Settings");
  await submit("Press Start agent");
  const draft = phone.getByRole("textbox", { name: "Ask Alpha" });
  expect(await draft.inputValue()).toBe("Press Start agent");
  expect(await phone.getByRole("button", { name: "Send", exact: true }).isDisabled()).toBe(true);
  expect(await phone.locator("[data-screen-reply]").count()).toBe(0);
  await phone.getByRole("button", { name: "Minimize Ask Alpha" }).click();
  expect(await start.isVisible()).toBe(true);
  await start.click();
  expect(await start.count()).toBe(0);
  await phone.locator('[data-proto-id="account-records-card"]').getByText(build === "native" ? "Connected" : "Ready", { exact: true }).waitFor();
  await page.locator('[data-proto-id="proto-ask-alpha"]').click();
  expect(await draft.inputValue()).toBe("Press Start agent");
  expect(await phone.getByRole("button", { name: "Send", exact: true }).isEnabled()).toBe(true);
  expect(await phone.locator("[data-screen-reply]").count()).toBe(0);
});

it('Offers Start after local retries fail before connecting and keeps cloud sign-in separate (spec/app/account/index.md, "Only the owner can start the agent from Account when a retry needs their decision")', async () => {
  const { action, page, phone, scenario } = await preview("account");
  await selectNativeBuild(page);
  await scenario("signed-out");
  await page.getByRole("combobox", { name: "Jump to app" }).selectOption("Settings");
  const card = phone.locator('[data-proto-id="account-records-card"]');
  await card.waitFor();
  const start = card.getByRole("button", { name: "Start agent" }).and(action("start"));
  expect(await start.count()).toBe(0);
  await scenario("agent-local");
  await start.click();
  await card.getByText("Alpha is running on this device").waitFor();
  expect(await card.getByText("Running", { exact: true }).isVisible()).toBe(true);
  expect(await phone.locator('[data-proto-id="account-alpha-card"]').getByText("Signed out").isVisible()).toBe(true);
  expect(await start.count()).toBe(0);
});

it.each([
  ["stop-change", "Ready", false],
  ["stop-held", "Recovering", true],
  ["stop-cancelled", "Recovering", true],
  ["stop-erased", "Stopped", false],
] as const)('Recovers %s with the original stop purpose in the launcher prototype (spec/app/account/index.md, "Story: Reopen Alpha")', async (state, result, ownerStart) => {
  const { action, submit, phone, scenario } = await preview("account");
  await scenario(state);
  const card = phone.locator('[data-proto-id="account-records-card"]');
  const retry = action("retryStop");
  expect(await retry.getAttribute("data-screen-observe-only")).toBe("");
  await submit("Press Retry stop");
  expect(await phone.getByRole("textbox", { name: "Ask Alpha" }).inputValue()).toBe("Press Retry stop");
  expect(await phone.locator("[data-screen-reply]").count()).toBe(0);
  await phone.getByRole("button", { name: "Minimize Ask Alpha" }).click();
  expect(await retry.isVisible()).toBe(true);
  expect(await card.getByRole("button", { name: "Start agent" }).count()).toBe(0);
  await retry.click();
  expect(await retry.count()).toBe(0);
  await card.getByText(result, { exact: true }).waitFor();
  expect(await card.getByRole("button", { name: "Start agent" }).isVisible()).toBe(ownerStart);
});

it('Keeps the session when signing out is cancelled (spec/app/account/session.md, "Story: Sign out")', async () => {
  const { action, phone, page, scenario } = await preview("account");
  const jump = page.getByRole("combobox", { name: "Jump to app" });
  const signOut = action("askSignOut").and(phone.getByRole("button", { name: "Sign out", exact: true }));
  await signOut.click();
  await phone.getByRole("button", { name: "Keep signed in" }).click();
  await signOut.click();
  await jump.selectOption("Clock");
  expect(await phone.getByRole("dialog", { name: "Sign out of Alpha?" }).count()).toBe(0);
  await jump.selectOption("Settings");
  await signOut.waitFor();
  await scenario("loading");
  await jump.selectOption("Settings");
  expect(await signOut.isDisabled()).toBe(true);
});

it.each([
  ["launcher", "account", false],
  ["native", "account", true],
  ["launcher Home", "index", false],
  ["native Home", "index", true],
] as const)('Archives the %s records only from a fresh review (spec/app/account/records.md, "Story: Restart after a failure that kept records")', async (_label, entry, native) => {
  const { phone, page, scenario } = await preview(entry);
  if (native) await selectNativeBuild(page);
  const jump = page.getByRole("combobox", { name: "Jump to app" });
  if (entry === "index") {
    await jump.selectOption("Settings");
    await phone.getByRole("button", { name: /^Account\b/ }).click();
  }
  const card = phone.locator('[data-proto-id="account-records-card"]');
  const review = phone.getByRole("button", { name: "Review kept records", exact: true });
  const dialog = phone.getByRole("dialog", { name: "Archive kept records?" });
  const confirm = dialog.getByRole("button", { name: "Archive and restart", exact: true })
    .and(phone.locator(`[data-story='spec/app/account/records.md, "Story: Restart after a failure that kept records"'][data-quint="archive"]`));
  await card.waitFor();
  expect(await review.count()).toBe(0);
  await scenario("agent-kept");
  expect(await review.getAttribute("data-screen-observe-only")).toBe("");
  expect(await card.innerText()).not.toContain("14");
  await review.click();
  expect(await confirm.getAttribute("data-screen-observe-only")).toBe("");
  expect(await dialog.innerText()).toContain("14 records");
  await jump.selectOption("Clock");
  expect(await dialog.count()).toBe(0);
  await jump.selectOption("Settings");
  expect(await phone.locator('[data-quint="archive"]').count()).toBe(0);
  await review.click();
  await dialog.getByRole("button", { name: "Close review" }).click();
  expect(await confirm.count()).toBe(0);
  await review.click();
  expect(await dialog.innerText()).toContain("14 records");
  await confirm.click();
  await card.getByText(native ? "Connected" : "Ready", { exact: true }).waitFor();
  expect(await review.count()).toBe(0);
  expect(await confirm.count()).toBe(0);
  await scenario("agent-lost-archive");
  await card.getByText("Archive unconfirmed. Restart your phone.").waitFor();
  expect(await review.count()).toBe(0);
  expect(await confirm.count()).toBe(0);
  expect(await card.getByRole("button", { name: "Start agent" }).count()).toBe(0);
});

// spec/app/assistant/dock.md, "In the launcher, apps without their own bar use the compact pill except for the Browser, and Type or a swipe up raises Ask Alpha"
it('Reviews an Inbox row from the focused Ask Alpha field (spec/app/inbox/message.md, "Story: Read a message")', async () => {
  const { ask, phone, page } = await preview("inbox");
  await page.getByRole("combobox", { name: "Jump to app" }).selectOption("Inbox");
  const summary = await ask("What controls are visible");
  expect(summary).toContain("Open email in position 1");
  expect(summary).not.toMatch(/Maya Chen|Hardware demo timing/);
  await phone.locator('[data-act="asst-open-typing"]').click();
  const prompt = phone.getByRole("textbox", { name: "Ask Alpha" });
  expect(await prompt.evaluate(field => field === document.activeElement)).toBe(true);
  await page.keyboard.type("Press Open email in position 1");
  await page.keyboard.press("Enter");
  const review = phone.locator('[data-proto-id="screen-review"]');
  await review.getByRole("button", { name: "Approve" }).click();
  expect(await phone.locator('[data-proto-id="inbox-msg-header"]').innerText()).toContain("Hardware demo timing");
  const reader = await ask("What controls are visible");
  expect(reader).toContain("Back to Inbox");
  expect(reader).not.toMatch(/Maya Chen|Can we move Thursday|Open email in position/);
});

it('Withholds the native signed-out Inbox during Search and keeps the query across Account (spec/app/inbox/index.md, "Story: See my mail"; spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', async () => {
  const { action, ask, phone, scenario, page } = await preview("inbox");
  await selectNativeBuild(page);
  await scenario("signed-out-local");
  await page.getByRole("combobox", { name: "Jump to app" }).selectOption("Inbox");
  expect(await action("compose").count()).toBe(0);
  expect(await phone.getByRole("button", { name: "Mail options" }).count()).toBe(0);
  expect(await ask("Describe this screen")).toMatch(/Sign in to Alpha\s+No controls are available/);
  await action("openSearch").click();
  const query = phone.getByRole("searchbox", { name: "Search mail" });
  await query.fill("private subject");
  expect((await ask("Describe this screen")).trim()).toBe("I can’t use this screen.");
  await query.press("Enter");
  const account = phone.getByRole("dialog", { name: "Account", exact: true });
  await account.getByRole("button", { name: "Sign in", exact: true }).waitFor();
  await page.keyboard.press("Escape");
  expect(await account.count()).toBe(0);
  expect(await query.inputValue()).toBe("private subject");
  await phone.getByRole("button", { name: "Back to inbox" }).click();
  await phone.getByRole("button", { name: "Sign in", exact: true }).click();
  await account.waitFor();
});

it.each(accountBuilds)('Reviews only the open Inbox message before attaching it to a %s prompt (spec/app/inbox/message.md, "Story: Ask Alpha about a message"; spec/app/assistant/context.md, "Story: Keep reviewed email and voice-note context out of my request words")', async (build) => {
  const { action, phone, page, submit } = await preview("inbox");
  if (build === "native") await selectNativeBuild(page);
  const button = (name: string) => phone.getByRole("button", { name, exact: true });
  const field = phone.getByRole("textbox", { name: "Ask Alpha" });
  const review = phone.getByRole("dialog", { name: "Share this email with Alpha?" });
  const posted = phone.locator(".asst-msg-wrap.user .asst-bubble-text");
  await phone.getByRole("button", { name: /Maya Chen Hardware demo timing/ }).click();
  await action("askAlpha").and(button("Ask Alpha")).click();
  const before = await posted.allTextContents();
  expect(await review.innerText()).toContain("Can we move Thursday's hardware demo");
  await review.getByRole("button", { name: "Don't share" }).click();
  expect(await field.inputValue()).toBe("");
  await button("Minimize Ask Alpha").click();
  await button("Older").click();

  const prompt = "Can you summarize this email?";
  await submit(prompt);
  expect(await review.innerText()).toContain("Let me know once the Shenzhen units clear customs");
  expect(await review.innerText()).not.toContain("Can we move Thursday's hardware demo");
  const jump = page.getByRole("combobox", { name: "Jump to app" });
  await jump.selectOption("Notes");
  expect(await review.count()).toBe(0);
  expect(await field.inputValue()).toBe(prompt);
  await jump.selectOption("Inbox");
  await field.press("Enter");
  await review.getByRole("button", { name: "Add to chat" }).click();
  await button("Clear Hardware demo timing").waitFor();
  expect(await field.inputValue()).toBe(prompt);
  expect(await posted.allTextContents()).toEqual(before);
  await field.press("Enter");
  expect(await posted.allTextContents()).toEqual([...before, prompt]);
  expect(await button("Clear Hardware demo timing").count()).toBe(0);
  await field.fill("Describe this screen");
  await field.press("Enter");
  expect(await phone.locator("[data-screen-reply]").last().innerText()).toContain(build === "native" ? "Email" : "Hardware demo timing");
  expect(await phone.locator('[data-proto-id="asst-transcript"]').innerText()).not.toMatch(/Shenzhen units clear customs|Can we move Thursday's hardware demo/);
});

it('Leaves search and starts a new draft (spec/app/inbox/index.md, "Story: See my mail"; spec/app/inbox/drafts.md, "Story: Write a message")', async () => {
  const { action, phone } = await preview("inbox");
  await action("openSearch").click();
  await phone.getByRole("searchbox", { name: "Search mail" }).fill("budget");
  await phone.getByRole("button", { name: "Back to inbox" }).click();
  await action("compose").click();
  await phone.getByRole("textbox", { name: "Message body" }).fill("Review the budget");
});

it('Opens Drive navigation and searches the suggested files (spec/app/drive/index.md, "Story: Browse my Google Drive"; spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', async () => {
  const { action, ask, phone, page, scenario, submit } = await preview("drive");
  const offer = () => ask("What controls are visible");
  const drawer = phone.getByRole("navigation", { name: "Drive navigation" });
  await action("openDrawer").click();
  await drawer.waitFor();
  await page.reload();
  const home = await offer();
  expect(home).toContain("Home · Suggested");
  expect(home).toContain("Open navigation drawer");
  expect(home).not.toMatch(/Budget|Launch Plan|Alex|Rivera|@|Switch Google account/);
  expect(await ask("Press Suggested")).toContain("couldn’t find");
  await submit("Press Open navigation drawer");
  await drawer.waitFor();
  await phone.getByRole("button", { name: "Open Ask Alpha", exact: true }).click();
  await phone.getByRole("button", { name: "Minimize Ask Alpha" }).click();
  const choices = await offer();
  expect(choices).toMatch(/Recent.*Offline.*Storage/);
  expect(choices).not.toMatch(/Search in Drive|Starred|Open navigation drawer|GB|@/);
  expect(await ask("Press Search in Drive")).toContain("couldn’t find");
  await submit("Press Storage");
  await phone.locator('[data-proto-id="drive-storage-view"]').waitFor();
  const storage = await offer();
  expect(storage).toContain("Drive · Storage");
  expect(storage).toContain("Back");
  expect(storage).not.toMatch(/GB|@|Budget/);
  await submit("Press Back");
  await action("openSearch").click();
  const search = phone.getByRole("searchbox", { name: "Search in Drive" });
  await search.fill("Budget");
  await phone.locator('[data-proto-id="drive-search-results"]').getByText("Q4 Budget & Forecast", { exact: true }).waitFor();
  const filters = await offer();
  expect(filters).toMatch(/Back.*Type.*People.*Modified/);
  expect(filters).not.toMatch(/Budget|Forecast|field|Starred|Open navigation drawer/);
  expect(await ask("Fill Search in Drive with private")).toContain("couldn’t find");
  for (const name of ["Type", "People", "Modified"]) {
    await submit("Press " + name);
    const sheet = await offer();
    expect(sheet).toContain("Close " + name + " filter");
    expect(sheet).not.toMatch(/Back|Budget|Alex|@|Documents|Today|Start date/);
    await submit("Press Close " + name + " filter");
    expect(await search.inputValue()).toBe("Budget");
  }
  await submit("Press Back");
  await submit("Press Starred");
  expect(await ask("Which tab is active?")).toContain("Starred");
  expect(await ask("Press Starred")).toContain("couldn’t find");
  await submit("Press Files");
  expect(await offer()).toContain("Files · My Drive");
  await page.reload();
  await scenario("offline");
  await page.getByRole("combobox", { name: "Jump to app" }).selectOption("Drive");
  await phone.getByRole("button", { name: "View Offline files" }).waitFor();
  expect(await action("openSearch").isDisabled()).toBe(true);
  await page.reload();
  await selectNativeBuild(page);
  await page.getByRole("combobox", { name: "Jump to app" }).selectOption("Drive");
  expect(await offer()).toContain("can’t use this screen");
});

it.each(accountBuilds)('Limits Signal read marks to the filtered %s list (spec/app/signal/index.md, "Marking through the displayed message leaves later arrivals unread")', async (build) => {
  const { action, page } = await preview("signal");
  if (build === "native") await selectNativeBuild(page);
  const chats = action("signalShowsChats");
  if (build === "launcher") await chats.getByRole("button", { name: "Search Signal" }).click();
  const search = chats.getByRole("searchbox", { name: "Search Signal" });
  await search.fill("Maya");
  const maya = chats.locator('[data-proto-id="signal-chat-row-sig-maya"]');
  await maya.getByLabel("2 unread").waitFor();
  await chats.getByRole("button", { name: "More options" }).click();
  await chats.getByRole("menuitem", { name: "Mark listed chats read" }).click();
  expect(await maya.getByLabel("2 unread").count()).toBe(0);
  await search.fill("");
  await chats.locator('[data-proto-id="signal-chat-row-sig-group-hw"]').getByLabel("1 unread").waitFor();
});

it('Searches linked chats and withholds them while linking (spec/app/signal/index.md, "Story: Link and use my Signal account on my phone")', async () => {
  const { action, page } = await preview("signal");
  const chats = action("signalShowsChats");
  await chats.getByRole("button", { name: "Search Signal" }).click();
  await chats.getByRole("searchbox", { name: "Search Signal" }).fill("Maya");
  await chats.locator('[data-proto-id="signal-chat-row-sig-maya"]').waitFor();
  await page.goto(page.url() + "#signal-onboarding");
  await page.locator('[data-proto-id="signal-onboarding"]').waitFor();
  expect(await chats.count()).toBe(0);
});
