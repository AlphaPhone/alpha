// @vitest-environment happy-dom
import { Deferred, Effect, Option, Stream } from "effect";
import { readTurnContext } from "@elizaos/agent";
import { afterEach, describe, expect, it, vi } from "vitest";
import * as Resident from "../gen/app__account.effect.vibe";
import * as Session from "../gen/app__account__session.effect.vibe";
import { Machine as Home } from "../gen/app__home.effect.vibe";
import { Machine as Shell } from "../gen/app__shell.effect.vibe";
import { Machine as Layers } from "../gen/app__shell__layers.effect.vibe";
import { type Engagement, Engagements } from "../src/update/activity.vibe";
import * as Updates from "../gen/app__update.effect.vibe";
import { Machine as Conversation } from "../gen/app__assistant.effect.vibe";
import { Machine as Pages, updatesRow } from "../gen/app__settings.effect.vibe";
import * as Page from "../gen/app__update__page.effect.vibe";
import * as Voice from "../gen/app__voice.effect.vibe";
import { AccountShelf } from "../src/account/bridge.vibe";
import { accountRuntime } from "../src/account/index.tsx";
import { dictate } from "../src/assistant/dictation.vibe";
import assistant from "../src/assistant/index.tsx";
import home from "../src/home/index.tsx";
import { phoneStatus } from "../src/settings/status.vibe";
import { Time, untimed } from "../src/runtime/index.vibe";
import { scheduleAutomaticUpdates } from "../src/update/updates.vibe";
import { button, closeAll, drawn, fill, hardware, later, only, open as openAlpha, openOver, press, seen, underAct, until } from "./alpha.tsx";
import { prepared } from "./fakes/notes.ts";
import { listenerCount } from "./fakes/phone.ts";
import { scene } from "./fakes/scene.ts";
import { apk, manifestDigest, release, signer, tell } from "./fakes/update.ts";
import { fakeWorld } from "./fakes/world.vibe";

const updateMounts = only("home", "assistant", "view:Settings", "settings/update", "overlay", "notice");
await Promise.all(updateMounts.map((mount) => mount.load()));
const open = (world: ReturnType<typeof scene>, mounts = updateMounts) => openAlpha(world, mounts);

underAct();
afterEach(closeAll);

/** The pressable row whose title is `title`, regardless of its second-line detail. */
const rowButton = (title: string) => [...document.querySelectorAll("button")].find((found) => found.querySelector("span > span")?.textContent === title);
const pressRow = (title: string) => drawn(() => {
  const found = rowButton(title);
  if (!found) throw new Error(`no button ${title}`);
  found.click();
});

const updatesOf = (alpha: Awaited<ReturnType<typeof open>>["alpha"]) => alpha.runtime.runPromise(Updates.Machine.use((updates) => updates.get()));

/** A phone running Alpha 120, signed by `signer`, whose channel offers `offered`. */
function phoneWith(offered: readonly ReturnType<typeof release>[], digest: string | undefined = manifestDigest) {
  const world = { ...scene(), phone: true };
  world.update.manifest = JSON.stringify(offered.length === 1 ? offered[0] : { schema: "alpha-update/index-v1", releases: offered });
  world.update.digest = digest;
  return world;
}

/** What the account reports to updates, as its sign-in card will once the account area draws it. */
const report = (alpha: Awaited<ReturnType<typeof open>>["alpha"], area: string, engagement: Partial<Engagement>) =>
  alpha.runtime.runPromise(Effect.flatMap(Engagements, (reports) => reports.report(area, engagement)));

/** Settings → General, where the update rows are drawn. */
async function general(alpha: Awaited<ReturnType<typeof open>>["alpha"]) {
  await until(alpha, home.runtime(alpha), Home, (state) => state.tiles.load.status === "Loaded");
  await vi.waitFor(() => expect(button("Settings")).toBeDefined());
  await press("Settings");
  await until(alpha, alpha.runtime, Shell, (s) => s.trail.at(-1) === "Settings");
  await press("General");
}

/** Open a phone offering release `version`, wait for the offer, and open Settings → General. */
async function openOfferInGeneral(permission: ReturnType<typeof phoneWith>["update"]["permission"], version = 121) {
  const world = phoneWith([release(version)]);
  world.update.permission = permission;
  const { alpha } = await open(world);
  await until(alpha, alpha.runtime, Updates.Machine, (s) => s.checked === "Fine" && s.offer.release.version === version);
  await general(alpha);
  return { alpha, world };
}

describe("Updates", () => {
  it('Shares the current automatic update permission from General without checking or installing (spec/app/update/index.md, "Story: Allow automatic updates")', async () => {
    const { alpha, world } = await openOfferInGeneral("supported");
    world.ask.metadata = [];
    const before = [world.update.checks.length, world.update.installs.length];
    const ask = assistant.runtime(alpha);
    const turn = (await ask.runPromise(Conversation.use((c) => c.get()))).turn.send.id + 1;
    if (document.querySelector<HTMLTextAreaElement>("textarea[aria-label='Message Alpha']")?.hidden !== false) await press("Type");
    await fill("Message Alpha", "Can Alpha update itself automatically?");
    await press("Send");
    await until(alpha, ask, Conversation, (c) => c.turn.send.id === turn && c.turn.reply === "Complete");
    const { observation, screen } = readTurnContext({ content: { metadata: world.ask.metadata.at(-1) } });
    expect(observation?.selectedObject).toEqual({ kind: "settings", id: "settings-general" });
    expect(screen).toMatchObject({ view: "settings", truncated: false });
    expect(screen?.layer).toBeUndefined();
    expect(screen?.controls).toContainEqual(expect.objectContaining({ role: "button", label: "Check for updates" }));
    expect(screen?.text.split("\n")).toContain("Automatic updates Allowed");
    expect([world.update.checks.length, world.update.installs.length]).toEqual(before);
  });

  it("Check for updates and install the one offered (spec/app/update/index.md, \"Story: Check for updates\"; spec/app/update/index.md, \"Story: Install an update\")", async () => {
    const world = phoneWith([release(121, { notes: "Fixes the clock." }), release(122, { signerSha256: "d".repeat(64) })]);
    world.update.permission = "permission-required";
    const { alpha } = await open(world);
    // spec/app/update/index.md, "Alpha checks on its own only while on screen, once the phone has reported its signing root, when a check is due, and never during another check or an install": the first check runs at once.
    await until(alpha, alpha.runtime, Updates.Machine, (s) => s.checked === "Fine" && s.installed === 120);
    // spec/app/update/index.md, "Of a complete manifest, Alpha keeps only the well-formed launcher release signed by the phone's own signing root"
    expect((await updatesOf(alpha)).offer.release.version).toBe(121);
    expect(world.update.installs).toEqual([]);
    await general(alpha);
    // spec/app/update/index.md, "A version name is shown only when it has 1 to 64 characters, and notes only when they have at most 500"
    expect([document.body.textContent?.includes("Version 1.121 (121)"), document.body.textContent?.includes("Fixes the clock.")]).toEqual([true, true]);
    // spec/app/update/index.md, "Allow automatic updates is offered only while the permission is required, and opens Android's setting"
    await press("Allow automatic updates");
    expect(world.update.opened).toEqual(["install-unknown-apps"]);
    // spec/app/update/index.md, "Check for updates checks at once, takes over a check Alpha started on its own, and waits during an install or its own check"
    await press("Check for updates");
    await until(alpha, alpha.runtime, Updates.Machine, (s) => s.note === "Ready");
    expect([world.update.checks.length, document.body.textContent?.includes("A compatible update is ready below.")]).toEqual([2, true]);
    // spec/app/update/index.md, "Install update installs the offer that applies, unless Android's install permission is missing or Alpha is busy": the permission arrives, and the owner installs.
    world.update.permission = "supported";
    await seen(false);
    await seen(true);
    await until(alpha, alpha.runtime, Updates.Machine, (s) => s.permission === "Supported");
    // spec/app/update/index.md, "Android's install permission is unsupported, required, starting or supported"
    expect(document.body.textContent).toContain("Automatic updatesAllowed");
    let letGo = () => {};
    world.update.installHeld = new Promise<void>((resolve) => { letGo = resolve; });
    await pressRow("Install update");
    // spec/app/update/index.md, "Settings shows Install update with the offered version while an offer applies, and its label says when it is downloading"
    await until(alpha, alpha.runtime, Updates.Machine, (s) => s.installing);
    expect([document.body.textContent?.includes("Downloading update"), button("Check for updates")]).toEqual([true, undefined]);
    const activation = { activationId: "manual", bridgeId: "settings" };
    world.update.state = { ...activation, pending: true, phase: "preparing" };
    tell(world.update, "alphaUpdateReady");
    await until(alpha, alpha.runtime, Page.Machine, (s) => s.reply === "Readied");
    letGo();
    await until(alpha, alpha.runtime, Updates.Machine, (s) => !s.installing);
    const requested = { apkUrl: "https://releases.alphacompute.cc/alpha-121.apk", sha256: apk, sizeBytes: 4096, versionCode: 121 };
    expect(world.update.installs).toEqual([requested]);
    // spec/app/update/index.md, "After Install update, Settings says whether Android took the update, the offer is gone, Android's permission is missing, or it could not start"
    expect(document.body.textContent).toContain("Update requested.");
    // spec/app/update/page.md, "The update settles for this page when nothing is pending, or with the outcome of its own activation"
    world.update.state = { ...activation, outcome: "canceled", resume: true, idle: true };
    tell(world.update, "alphaUpdateSettled");
    await until(alpha, alpha.runtime, Page.Machine, (s) => s.activation === 0 && !s.frozen);
    await until(alpha, alpha.runtime, Layers, (s) => !s.holds.includes("update"));
    expect(await updatesOf(alpha)).toMatchObject({ installed: 120, offer: { release: { version: 121 } } });
    expect(rowButton("Install update")).toBeDefined();
    expect(document.body.textContent).not.toContain("Android is installing the update.");
    // spec/app/update/index.md, "An install Android took is not started again automatically before a new check": back at rest on Home, Alpha hands Android nothing more.
    await alpha.back();
    await alpha.back();
    await until(alpha, alpha.runtime, Updates.Machine, (s) => s.activity.home && !s.activity.open);
    await later(alpha, 60_000);
    expect(world.update.installs.length).toBe(1);
    await general(alpha);
    const retry = Promise.withResolvers<void>();
    world.update.installHeld = retry.promise;
    try {
      await pressRow("Install update");
      await until(alpha, alpha.runtime, Updates.Machine, (s) => s.installing);
      expect((await updatesOf(alpha)).note).toBe("Silent");
      expect(document.body.textContent).toContain("Downloading update");
      expect(document.body.textContent).not.toContain("Update requested.");
    } finally {
      retry.resolve();
    }
    await until(alpha, alpha.runtime, Updates.Machine, (s) => !s.installing);
    expect(world.update.installs).toEqual([requested, requested]);
    expect((await updatesOf(alpha)).installed).toBe(120);
    expect(document.body.textContent).toContain("Update requested.");
  });

  it('Ask Alpha checks for updates on Settings → General (spec/agent/index.md, "The launch names Home and every Alpha app but Notes and Browser as a view the agent may show, by the id the phone opens it by"; spec/app/update/index.md, "Check for updates checks at once, takes over a check Alpha started on its own, and waits during an install or its own check"; spec/app/settings/index.md, "Ask Alpha\'s check for updates opens General with its place on the update rows")', async () => {
    const world = phoneWith([release(121)]);
    world.update.permission = "permission-required";
    let answerCheck = () => {};
    world.update.checkHeld = new Promise<void>((resolve) => { answerCheck = resolve; });
    const { alpha } = await open(world);
    await until(alpha, alpha.runtime, Updates.Machine, (s) => s.check.status === "Loading" && !s.asked);
    await until(alpha, home.runtime(alpha), Home, (state) => state.tiles.load.status === "Loaded");
    const ask = assistant.runtime(alpha);
    const turn = (await ask.runPromise(Effect.flatMap(Conversation, (c) => c.get()))).turn.send.id + 1;
    world.ask.nextReplyChunks = ["Checking for Alpha updates."];
    world.ask.nextActions = (metadata) => [prepared(String((metadata as { viewClientId?: unknown }).viewClientId), "updates", false)];
    if (document.querySelector<HTMLTextAreaElement>("textarea[aria-label='Message Alpha']")?.hidden !== false) await press("Type");
    await fill("Message Alpha", "Check if there's an update for Alpha");
    await press("Send");
    await until(alpha, ask, Conversation, (c) => c.turn.send.id === turn && c.turn.reply === "Complete");
    // spec/app/update/index.md, "Check for updates checks at once, takes over a check Alpha started on its own, and waits during an install or its own check": the check Alpha started on its own is taken over, not refused.
    await until(alpha, alpha.runtime, Updates.Machine, (s) => s.asked && s.check.status === "Loading");
    await until(alpha, alpha.runtime, Pages, (p) => p.page === "General" && p.places.at(-1) === updatesRow);
    expect(document.body.textContent).toContain("Checking for updates");
    answerCheck();
    await until(alpha, alpha.runtime, Updates.Machine, (s) => s.asked && s.note === "Ready");
    await vi.waitFor(() => expect(world.notes.views.at(-1)).toMatchObject({ path: "result", body: { viewId: "updates", success: true } }));
    expect([world.update.checks.length, document.body.textContent?.includes("A compatible update is ready below."), world.update.installs]).toEqual([1, true, []]);
  });

  it("Install update that Android refuses says why at once (spec/app/update/index.md, \"Story: Install an update\")", async () => {
    const { alpha, world } = await openOfferInGeneral("unsupported");
    // spec/app/update/index.md, "An install Android refused for its permission offers Allow automatic updates at once"
    world.update.installAnswer = "permission-required";
    await pressRow("Install update");
    await until(alpha, alpha.runtime, Updates.Machine, (s) => !s.installing && s.permission === "Required");
    expect([button("Allow automatic updates") !== undefined, rowButton("Install update"), document.body.textContent?.includes("Allow Alpha to install updates, then try again.")]).toEqual([true, undefined, true]);
    // spec/app/update/index.md, "When the install ends, is put off, or finds its offer changed or withdrawn, Alpha is free again": a withdrawn offer goes, and a check falls due at once.
    world.update.permission = "supported";
    await seen(false);
    await seen(true);
    await until(alpha, alpha.runtime, Updates.Machine, (s) => s.permission === "Supported");
    // spec/app/update/index.md, "After Install update, Settings says whether Android took the update, the offer is gone, Android's permission is missing, or it could not start": a changed offer waits for the next check.
    world.update.installAnswer = "offer-response-changed";
    await pressRow("Install update");
    await until(alpha, alpha.runtime, Updates.Machine, (s) => !s.installing && s.note === "CouldNotStart");
    expect([(await updatesOf(alpha)).offer.manifest, document.body.textContent?.includes("The update couldn’t start. Try again.")]).toEqual([0, true]);
    world.update.installAnswer = "offer-withdrawn";
    world.update.manifest = undefined;
    world.update.digest = undefined;
    const checks = world.update.checks.length;
    await pressRow("Install update");
    await until(alpha, alpha.runtime, Updates.Machine, (s) => !s.installing && s.offer.release.version === 0);
    expect(document.body.textContent).toContain("The update is no longer offered.");
    await until(alpha, alpha.runtime, Updates.Machine, (s) => s.checked === "Fine");
    expect(world.update.checks.length).toBe(checks + 1);
  });

  it("A failed check keeps the offer and the channel's withdrawal removes it (spec/app/update/index.md, \"Story: Keep the offer that fits this phone\")", async () => {
    const world = phoneWith([release(121)]);
    world.update.permission = "starting";
    const { alpha } = await open(world);
    await until(alpha, alpha.runtime, Updates.Machine, (s) => s.checked === "Fine");
    // spec/app/update/index.md, "A check that fails never replaces the saved offer"
    world.update.unreadable = true;
    await general(alpha);
    // spec/app/update/index.md, "Android's install permission is unsupported, required, starting or supported": a phone still starting says so, and installs nothing on its own.
    expect([document.body.textContent?.includes("Automatic updatesStarting"), world.update.installs]).toEqual([true, []]);
    await press("Check for updates");
    await until(alpha, alpha.runtime, Updates.Machine, (s) => s.note === "CouldNotCheck");
    expect([(await updatesOf(alpha)).offer.release.version, (await updatesOf(alpha)).offer.manifest]).toEqual([121, 0]);
    // spec/app/update/index.md, "A check is due fifteen minutes after one that was answered, a minute after one that failed, and at once before the first or when the clock went back"
    world.update.manifest = undefined;
    world.update.digest = undefined;
    const before = world.update.checks.length;
    await later(alpha, 59_000);
    expect(world.update.checks.length).toBe(before);
    await later(alpha, 2_000);
    await until(alpha, alpha.runtime, Updates.Machine, (s) => world.update.checks.length > before && s.check.status !== "Loading");
    // spec/app/update/index.md, "Checks that keep failing are tried again after a minute, then two, four and eight, and then every fifteen": a second failure waits two minutes.
    expect((await updatesOf(alpha)).misses).toBe(2);
    await later(alpha, 110_000);
    expect(world.update.checks.length).toBe(before + 1);
    world.update.unreadable = false;
    await later(alpha, 20_000);
    // spec/app/update/index.md, "Only the answer to the newest check is taken: a complete manifest replaces the offer, a withdrawn one removes it, and anything else keeps it"
    await until(alpha, alpha.runtime, Updates.Machine, (s) => s.checked === "Fine" && s.offer.release.version === 0);
    expect(button("Install update")).toBeUndefined();
  });

  it("Only a complete manifest of well-formed releases is understood, and a check that never answers is unreadable (spec/app/update/index.md, \"Story: Read the update channel\")", async () => {
    const { alpha, world } = await openOfferInGeneral("permission-required");
    const checking = async (manifest: unknown) => {
      world.update.manifest = JSON.stringify(manifest);
      const before = world.update.checks.length;
      await press("Check for updates");
      await until(alpha, alpha.runtime, Updates.Machine, (s) => world.update.checks.length > before && s.note !== "Silent");
      return updatesOf(alpha);
    };
    // spec/app/update/index.md, "A release is well formed only with a signer, a version, an HTTPS address of at most 2048 characters without credentials, a digest, and a size of at most 2 GiB"; spec/app/update/index.md, "A check that fails never replaces the saved offer"
    for (const broken of [
      { apkUrl: "http://releases.alphacompute.cc/alpha-122.apk" }, { apkUrl: "https://owner:secret@releases.alphacompute.cc/alpha-122.apk" },
      { sha256: "B".repeat(64) }, { sha256: "b".repeat(63) }, { signerSha256: signer.toUpperCase() }, { sizeBytes: 0 },
    ]) expect(await checking(release(122, broken))).toMatchObject({ note: "CouldNotCheck", checked: "Missed", offer: { release: { version: 121 }, manifest: 0 } });
    // spec/app/update/index.md, "An index of more than 16 releases is not complete"
    const seventeen = Array.from({ length: 17 }, (_, at) => release(122, { signerSha256: at === 0 ? signer : at.toString(16).padStart(64, "e") }));
    expect(await checking({ schema: "alpha-update/index-v1", releases: seventeen })).toMatchObject({ note: "CouldNotCheck", offer: { release: { version: 121 } } });
    // spec/app/update/index.md, "A version name is shown only when it has 1 to 64 characters, and notes only when they have at most 500": a name with a control character counts as none.
    expect(await checking(release(122, { versionName: "1.122\u0007" }))).toMatchObject({ note: "Ready", offer: { release: { version: 122, name: 0, versionName: "" } } });
    expect([document.body.textContent?.includes("Version 1.122"), document.body.textContent?.includes("122")]).toEqual([false, true]);
    // spec/app/update/index.md, "Alpha notes the newest launcher release a complete manifest offers builds signed by another root"; spec/app/update/index.md, "After a check from Settings, the status row says what it found": a newer release signed by another key is not offered, and Settings says why.
    expect(await checking(release(123, { signerSha256: "d".repeat(64) }))).toMatchObject({ note: "NothingNew", others: 123, offer: { release: { version: 0 } } });
    expect([document.body.textContent?.includes("signed with a different key than this build of Alpha"), button("Install update")]).toEqual([true, undefined]);
    expect(await checking(release(122))).toMatchObject({ note: "Ready", others: 0, offer: { release: { version: 122 } } });
    // spec/app/update/index.md, "Every check and every install ends, so Settings never waits on one for ever": a check the channel never answers is unreadable after a minute.
    world.update.checkHeld = new Promise<void>(() => {});
    const before = world.update.checks.length;
    await press("Check for updates");
    await until(alpha, alpha.runtime, Updates.Machine, (s) => world.update.checks.length > before && s.check.status === "Loading");
    await later(alpha, 60_000);
    await until(alpha, alpha.runtime, Updates.Machine, (s) => s.note === "CouldNotCheck" && s.check.status !== "Loading");
    expect((await updatesOf(alpha)).offer.release.version).toBe(122);
    expect((await alpha.runtime.runPromise(phoneStatus()))?.app?.update).toEqual({ finding: "check-failed" });
  });

  it("Alpha updates itself while the phone rests on Home, and waits while it is busy (spec/app/update/index.md, \"Story: Install an update\")", async () => {
    const world = phoneWith([release(121)]);
    world.update.installAnswer = "starting";
    world.voice.onDevice = false;
    world.voice.credentialId = "cred-owner-9";
    const { alpha } = await open(world);
    // spec/app/update/index.md, "An automatic update starts only on screen, with the owner idle, the phone quiet, Android's permission, and an offer from a check that succeeded"
    await until(alpha, alpha.runtime, Updates.Machine, (s) => s.deferrals === 1);
    expect(world.update.installs).toEqual([{ apkUrl: "https://releases.alphacompute.cc/alpha-121.apk", sha256: apk, sizeBytes: 4096, versionCode: 121, automatic: true, manifestSha256: manifestDigest }]);
    // spec/app/update/index.md, "An automatic update Android put off is tried again after a minute, then two, four and eight, and then every fifteen"
    world.update.installAnswer = undefined;
    await later(alpha, 30_000);
    expect(world.update.installs.length).toBe(1);
    // spec/app/update/index.md, "The owner is idle only on Home with nothing open, not typing, no voice, no dialog and the connection not busy, and the phone is quiet only with Alpha in front, no call and normal audio"; spec/app/update/index.md, "Alpha holds what the phone reports, the owner's activity, the check, the saved offer and whether an install is under way": a voice conversation, as voice reports it, keeps it waiting past its retry time.
    await until(alpha, assistant.runtime(alpha), Voice.Machine, (s) => s.route.account === "CloudAccount" && s.route.consent && s.warmed);
    await press("Talk");
    await until(alpha, alpha.runtime, Updates.Machine, (s) => s.activity.voice);
    await later(alpha, 60_000);
    expect(world.update.installs.length).toBe(1);
    // spec/app/update/index.md, "A signed-out phone resting on its untouched sign-in card is idle; a card touched in any way is an open screen"
    await report(alpha, "account", { card: "Touched" });
    await press("Stop voice conversation");
    await until(alpha, alpha.runtime, Updates.Machine, (s) => !s.activity.voice && s.activity.open);
    await alpha.back();
    await later(alpha, 120_000);
    expect(world.update.installs.length).toBe(1);
    // spec/app/update/index.md, "Any one activity keeps an automatic update from starting": an open app keeps it waiting too.
    await press("Settings");
    await later(alpha, 60_000);
    expect(world.update.installs.length).toBe(1);
    await alpha.back();
    const field = document.body.appendChild(document.createElement("input"));
    await drawn(() => field.focus());
    await report(alpha, "account", { card: "Resting" });
    await until(alpha, alpha.runtime, Updates.Machine, (s) => s.deferrals === 0 && !s.installing);
    expect([world.update.installs.length, (await updatesOf(alpha)).activity.typing]).toEqual([2, false]);
    field.remove();
  });

  it("A restart keeps the offer and the last check (spec/app/update/index.md, \"Story: Start again where Alpha left off\")", async () => {
    const world = phoneWith([release(121)], undefined);
    world.update.permission = "permission-required";
    const first = await open(world);
    await until(first.alpha, first.alpha.runtime, Updates.Machine, (s) => s.checked === "Fine" && s.offer.release.version === 121);
    await first.close();
    world.now += 60_000;
    const { alpha } = await open(world);
    // spec/app/update/index.md, "A restart keeps the saved offer, the last check, the failed checks and the deferrals, reads the installed version, the signing root and the permission again, and forgets the owner's activity, a check or install under way, the note and what the channel offered other builds"
    await until(alpha, alpha.runtime, Updates.Machine, (s) => s.installed === 120 && s.permission === "Required");
    expect([(await updatesOf(alpha)).offer.release.version, world.update.checks.length]).toEqual([121, 1]);
  });

  it("Early-boot Starting permission wakes after 30s and starts an automatic update without a visibility change (spec/app/update/index.md, \"Android's install permission is unsupported, required, starting or supported\")", async () => {
    const world = phoneWith([release(121)]);
    world.update.permission = "starting";
    const { alpha } = await open(world);
    await until(alpha, alpha.runtime, Updates.Machine, (s) => s.checked === "Fine" && s.permission === "Starting");
    expect(world.update.installs).toEqual([]);
    // spec/app/update/index.md, "Android's install permission is unsupported, required, starting or supported": once Android leaves its 30s boot window, the bounded wake re-reads permission automatically.
    world.update.permission = "supported";
    await later(alpha, 31_000);
    await until(alpha, alpha.runtime, Updates.Machine, (s) => s.permission === "Supported" && !s.installing && world.update.installs.length === 1);
    expect(world.update.installs).toEqual([{ apkUrl: "https://releases.alphacompute.cc/alpha-121.apk", sha256: apk, sizeBytes: 4096, versionCode: 121, automatic: true, manifestSha256: manifestDigest }]);
  });

  it('Coming Home while the scheduler reads its clock starts the due check (spec/app/update/index.md, "Alpha checks on its own only while on screen, once the phone has reported its signing root, when a check is due, and never during another check or an install")', async () => {
    const checking = await Effect.runPromise(Effect.scoped(Effect.gen(function* () {
      const updates = yield* Updates.Machine;
      const reading = yield* Deferred.make<void>();
      const released = yield* Deferred.make<void>();
      const now = Effect.gen(function* () {
        yield* Deferred.succeed(reading, undefined);
        yield* Deferred.await(released);
        return 1000;
      });
      yield* Effect.forkScoped(Effect.provideService(scheduleAutomaticUpdates, Time, {
        now: () => now, latest: () => Effect.succeed(1000), until: () => Effect.never,
      }));
      yield* Deferred.await(reading);
      yield* updates.send({ type: "observePhone", installed: 120, signer: 1, permission: "Supported" });
      yield* updates.send({ type: "show", visible: true });
      yield* Deferred.succeed(released, undefined);
      const due = Stream.runHead(Stream.filter(updates.changes, (state) => state.check.status === "Loading"));
      return Option.flatten(yield* Effect.timeoutOption(due, 1000));
    })).pipe(Effect.provide(Updates.machine())));
    expect(Option.map(checking, (state) => state.check.status)).toEqual(Option.some("Loading"));
  });

  it('Home recovers a missing signing root and sees its offered update without being reopened (spec/app/update/index.md, "Story: Keep the offer that fits this phone")', async () => {
    const world = phoneWith([release(121)]);
    world.update.signer = "";
    const { alpha } = await open(world, only("home", "overlay", "notice"));
    await until(alpha, alpha.runtime, Page.Machine, (s) => s.mount === "Mounted");
    expect((await updatesOf(alpha)).signer).toBe(0);
    world.update.signer = signer;
    await later(alpha, 60_000);
    expect((await updatesOf(alpha)).installed).toBe(120);
    await later(alpha, 15 * 60_000);
    expect((await updatesOf(alpha)).offer.release.version).toBe(121);
  });

  it("Connecting engagement from startup sign-in blocks automatic updates until settled (spec/app/update/index.md, \"Alpha holds what the phone reports, the owner's activity, the check, the saved offer and whether an install is under way\")", async () => {
    let releaseStatus = () => {};
    const statusGate = new Promise<void>((resolve) => { releaseStatus = resolve; });
    const world = phoneWith([release(121)]);
    world.voice.startupSignIn = {
      status: async ({ environment }) => {
        await statusGate;
        return {
          environment, methodsKnown: true, email: true, sms: false, google: false, googleMode: "browser",
          account: { signedIn: false },
        };
      },
    };
    const { alpha } = await openOver(fakeWorld(world), only("home", "overlay", "notice"), { world, requireNativeSignIn: true });
    // spec/app/update/index.md, "The owner is idle only on Home with nothing open, not typing, no voice, no dialog and the connection not busy, and the phone is quiet only with Alpha in front, no call and normal audio"
    await until(alpha, alpha.runtime, Updates.Machine, (s) => s.checked === "Fine" && s.permission === "Supported" && s.activity.busy);
    expect(world.update.installs).toEqual([]);
    // spec/app/update/index.md, "A signed-out phone resting on its untouched sign-in card is idle; a card touched in any way is an open screen"
    releaseStatus();
    await until(alpha, alpha.runtime, Updates.Machine, (s) => !s.activity.busy && !s.installing && world.update.installs.length === 1);
    expect(world.update.installs[0]?.automatic).toBe(true);
  });

  it(`Connecting engagement from account session blocks automatic updates until settled (spec/app/update/index.md, "Alpha holds what the phone reports, the owner's activity, the check, the saved offer and whether an install is under way")`, async () => {
    const world = phoneWith([release(121)]);
    world.update.permission = "permission-required";
    const { alpha } = await open(world, only("home", "overlay", "notice"));
    await until(alpha, alpha.runtime, Updates.Machine, (s) => s.checked === "Fine" && s.permission === "Required");
    const account = accountRuntime(alpha);
    await until(alpha, account, Resident.Machine, (s) => s.phase === "Up");
    await until(alpha, account, Session.Machine, (s) => s.work === "Resting");
    const { replying } = await account.runPromise(AccountShelf);
    replying.set(() => true);
    await account.runPromise(Session.Machine.use((session) => session.send({ type: "admit", account: 2, method: "Email", created: false, busy: true, now: untimed })));
    await until(alpha, alpha.runtime, Updates.Machine, (s) => s.activity.busy);
    world.update.permission = "supported";
    await seen(false);
    await seen(true);
    await until(alpha, alpha.runtime, Updates.Machine, (s) => s.permission === "Supported");
    expect(world.update.installs).toEqual([]);
    replying.set(() => false);
    await until(alpha, alpha.runtime, Updates.Machine, (s) => !s.activity.busy && !s.installing && world.update.installs.length === 1);
    expect(world.update.installs).toHaveLength(1);
  });

  it("A cancelled automatic update retries on the next 15-minute poll without tight-looping in the same cycle (spec/app/update/index.md, \"An automatic update starts only on screen, with the owner idle, the phone quiet, Android's permission, and an offer from a check that succeeded\")", async () => {
    const world = phoneWith([release(121)]);
    const { alpha } = await open(world);
    await until(alpha, alpha.runtime, Page.Machine, (s) => s.mount === "Mounted");
    await until(alpha, alpha.runtime, Updates.Machine, (s) => !s.installing && world.update.installs.length === 1);
    // spec/app/update/index.md, "A page lets a hands-off update go ahead while the owner is idle with no call and normal audio, on screen or asleep": asleep on Home, the page lets Android's background update go ahead.
    await seen(false);
    world.update.state = { pending: true, phase: "preparing", activationId: "a9", bridgeId: "b9", automatic: true };
    window.dispatchEvent(new Event("alpha-launcher-update-changed"));
    await until(alpha, alpha.runtime, Page.Machine, (s) => s.reply === "Readied");
    expect(world.update.answers).toEqual([{ activationId: "a9", ready: true }]);
    await seen(true);
    world.update.state = { ...world.update.state, phase: "paused", canContinue: true };
    await later(alpha, 1_000);
    await until(alpha, alpha.runtime, Page.Machine, (s) => s.canContinue);
    world.update.state = { activationId: "a9", bridgeId: "b9", outcome: "canceled", resume: true, idle: true };
    tell(world.update, "alphaUpdateSettled");
    await until(alpha, alpha.runtime, Page.Machine, (s) => s.activation === 0 && !s.frozen);
    // spec/app/update/index.md, "A check is due fifteen minutes after one that was answered, a minute after one that failed, and at once before the first or when the clock went back"; spec/app/update/index.md, "When the install ends, is put off, or finds its offer changed or withdrawn, Alpha is free again": the release Android took waits for the next check.
    await later(alpha, 600_000);
    expect([world.update.checks.length, world.update.installs.length]).toEqual([1, 1]);
    await later(alpha, 300_000);
    await until(alpha, alpha.runtime, Updates.Machine, (s) => !s.installing && world.update.checks.length === 2 && world.update.installs.length === 2);
    expect(world.update.installs).toHaveLength(2);
  });

  it('Home and Settings open the system updater Android offers (spec/app/settings/android.md, "Home and General offer to enable system updates only on a phone with a qualified updater"; spec/app/settings/android.md, "Each Android page is offered on the Settings page it belongs to"; spec/app/settings/android.md, "Android says whether it opened that page, a nearby one, or none")', async () => {
    const settingsMounts = only("home", "view:Settings", "settings/update", "overlay", "notice");
    const openGeneral = async (world: ReturnType<typeof scene>) => {
      const opened = await open(world, settingsMounts);
      await until(opened.alpha, opened.alpha.runtime, Page.Machine, (s) => s.mount === "Mounted");
      await until(opened.alpha, home.runtime(opened.alpha), Home, (s) => s.tiles.load.status === "Loaded");
      await vi.waitFor(() => expect(button("Settings")).toBeDefined(), { timeout: 15_000 });
      await general(opened.alpha);
      return opened;
    };
    const withoutUpdater = { ...scene(), phone: true };
    await openGeneral(withoutUpdater);
    expect(rowButton("System update")).toBeUndefined();
    await closeAll();

    const browserWorld = { ...scene(), phone: false };
    browserWorld.settings.hostFacts.systemUpdaterAvailable = true;
    browserWorld.settings.hostFacts.fieldUpdaterEligible = true;
    await openGeneral(browserWorld);
    expect(rowButton("System update")).toBeUndefined();
    expect(rowButton("Enable system updates")).toBeUndefined();
    await closeAll();

    const withUpdater = { ...scene(), phone: true };
    withUpdater.settings.hostFacts.systemUpdaterAvailable = true;
    withUpdater.settings.hostFacts.fieldUpdaterEligible = true;
    const { alpha } = await open(withUpdater, settingsMounts);
    await vi.waitFor(() => expect(button("Enable system updates")).toBeDefined());
    expect(withUpdater.settings.opened).not.toContain("field-system-update");
    await press("Enable system updates");
    await vi.waitFor(() => expect(withUpdater.settings.opened).toContain("field-system-update"));
    await seen(false);
    await seen(true);
    await vi.waitFor(() => expect(button("Enable system updates")).toBeDefined());
    await general(alpha);
    await vi.waitFor(() => expect(rowButton("Enable system updates")).toBeDefined());
    expect(rowButton("System update")).toBeUndefined();
    await pressRow("Enable system updates");
    await vi.waitFor(() => expect(withUpdater.settings.opened.filter((page) => page === "field-system-update")).toHaveLength(2));
    withUpdater.settings.hostFacts.fieldUpdaterEligible = false;
    await seen(false, true);
    await vi.waitFor(() => expect(rowButton("System update")).toBeDefined());
    expect(rowButton("Enable system updates")).toBeUndefined();
    await pressRow("System update");
    await vi.waitFor(() => expect(withUpdater.settings.opened).toContain("system-update"));
    expect(document.body.textContent).not.toContain("Android could not open");
  });
});

describe("An open page during an update (spec/app/update/page.md, \"Story: Save my work before Alpha updates\")", () => {
  it("answers Android ready once, holds with Continue update while Android pauses, and carries on when the update settles (spec/app/update/page.md, \"Story: Carry on after the update\")", async () => {
    const world = { ...scene(), phone: true };
    const { alpha } = await open(world);
    await until(alpha, alpha.runtime, Page.Machine, (s) => s.mount === "Mounted");
    await press("Settings");
    await until(alpha, alpha.runtime, Shell, (s) => s.trail.at(-1) === "Settings");
    // spec/app/update/page.md, "A pending update is read for this page, never an older one than the page has taken up"; spec/app/update/page.md, "When every area has saved its drafts the page answers ready, and otherwise it refuses"
    world.update.state = { pending: true, phase: "preparing", activationId: "a1", bridgeId: "b1" };
    tell(world.update, "alphaUpdateReady");
    await until(alpha, alpha.runtime, Page.Machine, (s) => s.reply === "Readied");
    expect(world.update.answers).toEqual([{ activationId: "a1", ready: true }]);
    // spec/app/update/page.md, "A mounted page's navigation is frozen exactly while an update is pending": Back and Home take nothing.
    await until(alpha, alpha.runtime, Layers, (s) => s.holds.includes("update"));
    await hardware("back");
    await hardware("home");
    expect((await alpha.runtime.runPromise(Shell.use((shell) => shell.get()))).trail).toEqual(["Settings"]);
    // spec/app/update/page.md, "Updating Alpha… shows while a page holds or an update is pending, and Continue update only while it is paused and Android allows"
    world.update.state = { ...world.update.state, phase: "paused", canContinue: true };
    await later(alpha, 1_000);
    await until(alpha, alpha.runtime, Page.Machine, (s) => s.canContinue);
    expect(document.body.textContent).toContain("Updating Alpha…");
    // spec/app/account/index.md, "A sign-in or key change, or an update, holds the agent: a running agent is stopped first, and the holder is told once it is down"
    await until(alpha, accountRuntime(alpha), Resident.Machine, (s) => s.forUpdate && s.phase === "Down");
    // spec/app/update/page.md, "Continue update is sent once per tap, never while the last one is still going"
    await press("Continue update");
    await until(alpha, alpha.runtime, Page.Machine, (s) => !s.continuing);
    expect([world.update.continued, world.update.answers.length]).toEqual([["a1"], 1]);
    // spec/app/update/page.md, "An update read under another bridge is never taken up or answered by this page"
    world.update.state = { pending: true, phase: "preparing", activationId: "a2", bridgeId: "b2" };
    await later(alpha, 1_000);
    await until(alpha, alpha.runtime, Page.Machine, (s) => !s.canContinue && s.activation !== 0);
    expect([world.update.answers.length, document.body.textContent?.includes("Updating Alpha…")]).toEqual([1, true]);
    // spec/app/update/page.md, "An unknown outcome lets a page go only once Android's updater is idle, and then neither reconnects nor explains"
    world.update.state = { activationId: "a1", bridgeId: "b1", outcome: "rolled-back" };
    await later(alpha, 1_000);
    expect((await alpha.runtime.runPromise(Page.Machine.use((page) => page.get()))).activation).not.toBe(0);
    // spec/app/update/page.md, "The update settles for this page when nothing is pending, or with the outcome of its own activation"
    const reconnects = world.update.health.length;
    world.update.state = { activationId: "a1", bridgeId: "b1", outcome: "canceled", resume: true, idle: true };
    tell(world.update, "alphaUpdateSettled");
    // spec/app/update/page.md, "A page reconnects only after a cancelled update it was ready for"
    await until(alpha, alpha.runtime, Page.Machine, (s) => s.activation === 0 && !s.frozen);
    await until(alpha, alpha.runtime, Layers, (s) => s.holds.length === 0);
    // spec/app/account/index.md, "The change ends when its holder lets go, and an agent stopped for it is then started on the new sign-in or key"
    await until(alpha, accountRuntime(alpha), Resident.Machine, (s) => !s.forUpdate && s.phase === "Up");
    await later(alpha, 0);
    await vi.waitFor(() => expect(world.update.health.length).toBeGreaterThan(reconnects));
    expect(document.body.textContent).not.toContain("Updating Alpha…");
    await alpha.back();
    expect((await alpha.runtime.runPromise(Shell.use((shell) => shell.get()))).trail).toEqual([]);
  });

  it("refuses an update during a recording, and after the manual update fails says to finish first (spec/app/update/page.md, \"A page is ready for an update only with no voice turn, connection step, call or recording under way, and for a hands-off update only while the phone is still idle\")", async () => {
    const world = { ...scene(), phone: true };
    const { alpha } = await open(world);
    await until(alpha, alpha.runtime, Page.Machine, (s) => s.mount === "Mounted");
    // spec/app/update/index.md, "Alpha holds what the phone reports, the owner's activity, the check, the saved offer and whether an install is under way": a recording opened for Ask Alpha's composer, as voice reports it.
    const area = assistant.runtime(alpha);
    await until(alpha, area, Voice.Machine, (s) => s.warmed);
    await drawn(() => document.querySelector<HTMLTextAreaElement>("textarea[data-alpha-composer]")?.focus());
    await drawn(() => area.runPromise(dictate()));
    await until(alpha, alpha.runtime, Updates.Machine, (s) => s.activity.recording);
    world.update.state = { pending: true, phase: "preparing", activationId: "a3", bridgeId: "b3" };
    tell(world.update, "alphaUpdateReady");
    // spec/app/update/page.md, "No page is ready for an update while it is recording"
    await until(alpha, alpha.runtime, Page.Machine, (s) => s.reply === "Refused");
    expect(world.update.answers).toEqual([{ activationId: "a3", ready: false }]);
    // spec/app/update/page.md, "The refusal is explained only for a manual update this page itself refused"
    const reconnects = world.update.health.length;
    world.update.state = { activationId: "a3", bridgeId: "b3", outcome: "failed", idle: true };
    tell(world.update, "alphaUpdateSettled");
    await until(alpha, alpha.runtime, Page.Machine, (s) => s.activation === 0 && s.notice);
    await later(alpha, 0);
    expect(document.body.textContent).toContain("Finish your changes, then try updating again.");
    // spec/app/update/page.md, "A page reconnects only after a cancelled update it was ready for": a failure is no reason to.
    expect(world.update.health.length).toBe(reconnects);
  });

  it('a page that cannot read the update holds, and a browser has no update to wait for (spec/app/update/page.md, "A page that cannot read the update state holds rather than mount")', async () => {
    const world = { ...scene(), phone: true };
    world.update.stateUnreadable = true;
    const { alpha } = await open(world);
    await until(alpha, alpha.runtime, Page.Machine, (s) => s.mount === "Holding");
    expect([document.body.textContent?.includes("Updating Alpha…"), button("Settings")]).toEqual([true, undefined]);
    world.update.stateUnreadable = false;
    await later(alpha, 1_000);
    await until(alpha, alpha.runtime, Page.Machine, (s) => s.mount === "Mounted");
    expect(button("Settings")).toBeDefined();
    await closeAll();
    const browser = await open(scene());
    await until(browser.alpha, browser.alpha.runtime, Page.Machine, (s) => s.mount === "Mounted");
    expect(document.body.textContent).not.toContain("Updating Alpha…");
  });

  it.each(["not-dispatched", "rejected"] as const)(`Home answers a later staged update when its settlement listener is %s (spec/app/update/page.md, "While an update is pending or the page holds, Android's activation is read again every second")`, async (reason) => {
    const world = phoneWith([]);
    world.platform.unavailableListener = { plugin: "AlphaDevice", event: "alphaUpdateSettled", reason };
    const { alpha } = await open(world, only("home", "overlay", "notice"));
    await until(alpha, alpha.runtime, Page.Machine, (s) => s.mount === "Mounted");
    world.update.state = { pending: true, phase: "preparing", activationId: "pending", bridgeId: "home" };
    await later(alpha, 1_000);
    await vi.waitFor(() => expect([world.update.answers, listenerCount("AlphaDevice", "alphaUpdateReady")]).toEqual([[{ activationId: "pending", ready: true }], 0]));
    world.update.state = { activationId: "pending", bridgeId: "home", outcome: "installed", idle: true };
    await later(alpha, 1_000);
    expect(await alpha.runtime.runPromise(Page.Machine.use((page) => page.get()))).toMatchObject({ activation: 0, frozen: false });
  });

  it("a page that opens during an update holds and answers ready at once (spec/app/update/page.md, \"Story: Open Alpha while an update is pending\")", async () => {
    const world = { ...scene(), phone: true };
    world.update.state = { pending: true, phase: "preparing", activationId: "a7", bridgeId: "b7", automatic: true };
    const { alpha } = await open(world);
    // spec/app/update/page.md, "A page that was not mounted mounts its editors only once no update is pending"
    await until(alpha, alpha.runtime, Page.Machine, (s) => s.mount === "Holding" && s.reply === "Readied");
    expect([world.update.answers, document.body.textContent?.includes("Updating Alpha…")]).toEqual([[{ activationId: "a7", ready: true }], true]);
    world.update.state = { activationId: "a7", bridgeId: "b7", outcome: "installed", idle: true };
    await later(alpha, 1_000);
    await until(alpha, alpha.runtime, Page.Machine, (s) => s.mount === "Mounted");
  });
});
