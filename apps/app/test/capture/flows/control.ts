import { deepStrictEqual } from "node:assert";
import type { AreaFlows, Capture } from "../flow.ts";

const firefox = "org.mozilla.firefox";
const chrome = "com.android.chrome";
const overlay = 'spec/app/control/overlay.md, "Story: Approve and stop Alpha in another app"' as const;
const privateText = "private-control-fixture";
const approval = (packageName: string, requestedAt: number) => ({ packageName, requestedAt, maxOps: 40, durationMs: 300_000 });
const stop = { reason: "kill_switch" };

async function leaseReview({ page, shot }: Capture) {
  let asking: { packageName: string; requestedAt: number } | null = null;
  let lease = { status: "LeaseInactive", packageName: "", usedOps: 0, maxOps: 0 };
  let acting = false;
  let changed: { packageName: string; requestedAt: number } | null = null;
  let refuse = false;
  const granted: unknown[] = [];
  const stopped: unknown[] = [];
  const state = () => ({
    lease,
    leaseRequest: asking,
    pending: acting ? { opId: 1, op: { type: "ui_click", label: privateText } } : null,
    recentReceipts: [{ text: privateText }],
  });
  await page.route("**/agent/api/alpha/control/*", async (route) => {
    const request = route.request();
    const path = new URL(request.url()).pathname;
    if (request.method() === "GET" && path.endsWith("/state")) return route.fulfill({ json: state() });
    if (request.method() === "POST" && path.endsWith("/lease")) {
      const body = request.postDataJSON() as { packageName: string; requestedAt: number };
      granted.push(body);
      if (changed) {
        asking = changed;
        changed = null;
      }
      if (!asking || asking.packageName !== body.packageName || asking.requestedAt !== body.requestedAt) {
        return route.fulfill({ status: 409, json: { error: "LEASE_REQUEST_CHANGED" } });
      }
      lease = { status: "LeaseActive", packageName: asking.packageName, usedOps: 0, maxOps: 40 };
      asking = null;
      return route.fulfill({ json: { lease } });
    }
    if (request.method() === "POST" && path.endsWith("/stop")) {
      stopped.push(request.postDataJSON());
      if (refuse) return route.fulfill({ status: 409, json: { error: "NOT_STOPPED" } });
      lease = { ...lease, status: "LeaseRevoked" };
      acting = false;
      asking = null;
      return route.fulfill({ json: state() });
    }
    return route.fulfill({ status: 404, json: {} });
  });
  const layer = page.locator('[data-alpha-surface="overlay"]');
  const request = layer.locator("[data-alpha-control-lease-request]");
  const active = layer.locator("[data-alpha-control-banner]");
  const button = (name: "Approve" | "Dismiss" | "Stop") =>
    (name === "Stop" ? active : request).getByRole("button", { name, exact: true });
  return {
    request, active, granted, stopped,
    ask(packageName: string, requestedAt: number) { asking = { packageName, requestedAt }; },
    replaceOnApproval(packageName: string, requestedAt: number) { changed = { packageName, requestedAt }; },
    act() { acting = true; lease = { ...lease, usedOps: 1 }; },
    refuseStop(value: boolean) { refuse = value; },
    async press(name: "Approve" | "Dismiss" | "Stop") { await button(name).click(); },
    async review(label: string, expected: readonly string[]) {
      for (const text of expected) await active.or(request).getByText(text, { exact: true }).waitFor();
      if (await layer.getByText(privateText, { exact: false }).count()) throw new Error("The indicator exposed private control data");
      await shot(label);
    },
  };
}

export const control: AreaFlows = {
  area: "control",
  flows: [
    {
      id: "lease-review",
      title: "Dismiss a request, approve a later one and stop the active operation",
      from: "overlay",
      stories: [overlay, 'spec/app/control/index.md, "Story: Control a third-party app within an owner-approved lease"'],
      async run(capture) {
        const ui = await leaseReview(capture);
        ui.ask(firefox, 1000);
        await ui.review("The owner can approve or dismiss the named app", [`Allow Alpha in ${firefox}`, "Approve", "Dismiss"]);
        await ui.press("Dismiss");
        await ui.request.waitFor({ state: "hidden" });
        deepStrictEqual(ui.granted, []);
        ui.ask(firefox, 2000);
        await ui.request.getByText(`Allow Alpha in ${firefox}`).waitFor();
        await ui.press("Approve");
        await ui.review("The current lease starts with forty steps available", [`Alpha control active in ${firefox}`, "0/40", "Stop"]);
        deepStrictEqual(ui.granted, [approval(firefox, 2000)]);
        ui.act();
        await ui.review("The operation shows progress without arguments or receipt text", [`Alpha acting in ${firefox}`, "1/40", "Stop"]);
        deepStrictEqual(ui.stopped, []);
        ui.refuseStop(true);
        await ui.press("Stop");
        await ui.review("A failed stop says so and offers another attempt", ["Alpha could not confirm it stopped", "Stop"]);
        deepStrictEqual(ui.stopped, [stop]);
        ui.refuseStop(false);
        await ui.press("Stop");
        await ui.active.waitFor({ state: "hidden" });
        deepStrictEqual(ui.stopped, [stop, stop]);
        ui.ask(firefox, 3000);
        await ui.review("After Stop the same app must ask again", [`Allow Alpha in ${firefox}`, "Approve", "Dismiss"]);
        deepStrictEqual(ui.granted, [approval(firefox, 2000)]);
      },
    },
    {
      id: "lease-changed",
      title: "A changed request needs its own approval",
      from: "overlay",
      stories: [overlay],
      async run(capture) {
        const ui = await leaseReview(capture);
        ui.ask(chrome, 1000);
        await ui.review("The current app request before it is replaced", [`Allow Alpha in ${chrome}`, "Approve"]);
        ui.replaceOnApproval(firefox, 2000);
        await ui.press("Approve");
        await ui.review("The previous approval failed and the new app needs review",
          [`Alpha could not start in ${chrome}`, `Allow Alpha in ${firefox}`, "Approve"]);
        deepStrictEqual(ui.granted, [approval(chrome, 1000)]);
        await ui.press("Approve");
        await ui.active.getByText(`Alpha control active in ${firefox}`).waitFor();
        ui.ask(chrome, 3000);
        await ui.review("The first lease can still be stopped while another app asks",
          [`Alpha control active in ${firefox}`, `Allow Alpha in ${chrome}`, "Stop", "Dismiss", "Approve"]);
        await ui.press("Approve");
        await ui.request.waitFor({ state: "hidden" });
        await ui.review("Approval moves control to the newly reviewed app", [`Alpha control active in ${chrome}`, "0/40", "Stop"]);
        deepStrictEqual(ui.granted, [approval(chrome, 1000), approval(firefox, 2000), approval(chrome, 3000)]);
        await ui.press("Stop");
        await ui.active.waitFor({ state: "hidden" });
        deepStrictEqual(ui.stopped, [stop]);
      },
    },
  ],
  unshown: [
    {
      story: 'spec/app/control/index.md, "Story: Enforce formal safety guarantees over external app control"',
      why: "The agent checks leases, observed Android windows and receipts. The overlay receives only an activity summary.",
    },
    {
      story: 'spec/app/control/profile.md, "Story: Apply and restore reversible OS profiles while preserving manual edits"',
      why: "Android applies and restores settings through ReversibleProfileController. The page has no profile editor.",
    },
    {
      story: 'spec/app/control/profile.md, "Story: Enforce reversible profile invariants"',
      why: "The profile receipt invariants are checked on the model and Android controller.",
    },
  ],
};
