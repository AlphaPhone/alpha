import type { Page, Route } from "playwright";
import type { Scene } from "../../fakes/scene.ts";
import type { AreaFlows, Capture } from "../flow.ts";

const friend = "0x8617E340B3D01FA5F11F306F4090FD50E238070D";
const payee = "9WzDXwBbmkg8ZTbNMqUxvQRAyrZzDsGYdLVL9zYtAWWM";

/** The button named `name` on the topmost layer that draws one. */
const tap = (page: Page, name: string | RegExp) => page.getByRole("button", { name, exact: true }).filter({ visible: true }).last().click();

/** Wallet opened from Apps, as it has no tile on Home, once it has read the agent's wallet. */
async function openWallet({ open, page }: Capture) {
  await open("Apps");
  await page.getByRole("dialog", { name: "Apps" }).getByText("Wallet", { exact: true }).click();
  await page.getByRole("region", { name: "Wallet" }).waitFor();
  await page.getByText(/Reading/).first().waitFor({ state: "detached" }).catch(() => undefined);
}

/** Out to Home and back into Wallet, which reads the agent's wallet again. */
async function again(capture: Capture) {
  await capture.press("home");
  await capture.page.locator("[data-alpha-home-layer]:not([inert])").first().waitFor();
  await openWallet(capture);
}

/** The send form filled and asked for its review. */
async function ask(page: Page, recipient: string, amount: string) {
  await tap(page, "Send");
  await page.getByLabel("Recipient").fill(recipient);
  await page.getByLabel("Amount").fill(amount);
  await tap(page, "Review");
}

/** The wallet route's next answers to `method` held until the flow lets them go, while every other request passes on. */
async function hold(page: Page, method: string) {
  const held: Route[] = [];
  await page.route("**/api/wallet", (route) => (route.request().method() === method ? void held.push(route) : route.fallback()));
  return async (answer: (route: Route) => Promise<void> = (route) => route.fallback()) => {
    for (const route of held.splice(0)) await answer(route);
    await page.unroute("**/api/wallet");
  };
}

/** A wallet that is ready. */
const ready = (world: Scene) => { world.wallet.custody = "ready"; };

/** A request of the agent's, waiting for the owner. */
function agentAsks(world: Scene, asked: { family: "evm" | "solana"; symbol: string; recipient: string; amount: string }) {
  world.wallet.requests.push({ ...asked, asset: "native", id: ++world.wallet.issued, asker: "agent" });
}

export const wallet: AreaFlows = {
  area: "wallet",
  flows: [
    {
      id: "make",
      title: "Make my wallet",
      stories: ['spec/app/wallet/index.md, "Story: Make my wallet"'],
      world: (world) => { world.wallet.storageKey = false; },
      async run(capture) {
        const { page, shot, world } = capture;
        await openWallet(capture);
        await shot("this phone cannot hold a wallet");
        world.wallet.storageKey = true;
        await again(capture);
        await shot("no wallet yet, Make wallet offered");
        await tap(page, "Make wallet");
        await page.getByRole("button", { name: "Send" }).waitFor();
        await shot("wallet made, holdings shown");
      },
    },
    {
      id: "make-refused",
      title: "Making the wallet: reading, busy, refused, and an answer that never came",
      stories: ['spec/app/wallet/index.md, "Story: Make my wallet"'],
      async run(capture) {
        const { page, shot, open } = capture;
        const reading = await hold(page, "GET");
        await open("Apps");
        await page.getByRole("dialog", { name: "Apps" }).getByText("Wallet", { exact: true }).click();
        await page.getByRole("region", { name: "Wallet" }).waitFor();
        await shot("reading the wallet");
        await reading();
        await page.getByRole("button", { name: "Make wallet" }).waitFor();
        const refusing = await hold(page, "POST");
        await tap(page, "Make wallet");
        await shot("making the wallet, Make wallet busy");
        await refusing((route) => route.fulfill({ status: 409, json: { error: "The wallet could not seal its keys.", code: "refused" } }));
        await page.getByText("The wallet could not be made").waitFor();
        await shot("the making refused, Make wallet offered again");
        const dropping = await hold(page, "POST");
        await tap(page, "Make wallet");
        await dropping((route) => route.abort("connectionreset"));
        await page.waitForTimeout(1500);
        await shot("the making's answer never came");
        await again(capture);
        await shot("read again: still no wallet");
      },
    },
    {
      id: "keys-unavailable",
      title: "A wallet whose keys this launch cannot open",
      stories: ['spec/app/wallet/index.md, "Story: Make my wallet"', 'spec/app/wallet/index.md, "Story: See what I hold"'],
      world(world) {
        world.wallet.custody = "ready";
        world.wallet.storageKey = false;
      },
      async run(capture) {
        const { page, shot, world } = capture;
        await openWallet(capture);
        await page.getByText("This wallet's keys cannot be opened right now").waitFor();
        await shot("keys cannot be opened: holdings shown, no Send");
        world.wallet.storageKey = true;
        await again(capture);
        await shot("the keys open again, Send offered");
      },
    },
    {
      id: "hold",
      title: "What I hold, and what happened",
      stories: ['spec/app/wallet/index.md, "Story: See what I hold"', 'spec/app/wallet/index.md, "Story: See what happened"'],
      world(world) {
        ready(world);
        world.wallet.unread = ["solana"];
        const past = (intentId: string, atomicUnits: string, reservedAt: number, status: "notSent" | "pending" | "confirmed" | "failed") =>
          ({ intentId, family: "evm" as const, chainId: "1", asset: "native", symbol: "ETH", decimals: 18, atomicUnits, recipient: friend, maximumFee: "21000000000000", reservedAt: Date.now() - reservedAt * 86_400_000, status, operationRef: status === "notSent" ? "" : `0x${intentId}` });
        world.wallet.operations.push(past("a", "1000000000000000000", 0, "pending"), past("b", "250000000000000000", 1, "confirmed"), past("c", "30000000000000000", 3, "failed"), past("d", "4000000000000000", 9, "notSent"));
      },
      async run(capture) {
        const { page, shot, world } = capture;
        await openWallet(capture);
        await shot("Ethereum held, Solana could not be read");
        await page.getByRole("list", { name: "Past transfers" }).or(page.getByLabel("Past transfers")).first().scrollIntoViewIfNeeded();
        await shot("past transfers: pending, arrived, reverted, not sent");
        world.wallet.unread = [];
        world.wallet.operations[0] = { ...world.wallet.operations[0], status: "confirmed" };
        await again(capture);
        await shot("both networks read, the pending transfer arrived");
        world.wallet.unreachable = true;
        await again(capture);
        await shot("the wallet could not be read, Try again offered");
        world.wallet.unreachable = false;
        await tap(page, "Try again");
        await page.getByRole("button", { name: "Try again" }).waitFor({ state: "detached" });
        await shot("read again after Try again");
      },
    },
    {
      id: "holdings-unread",
      title: "Holdings that could not be read",
      stories: ['spec/app/wallet/index.md, "Story: See what I hold"'],
      world(world) {
        ready(world);
        world.wallet.holdings = [];
        world.wallet.holdingsUnreachable = true;
      },
      async run(capture) {
        const { shot, world } = capture;
        await openWallet(capture);
        await shot("both networks could not be read, nothing shown as held");
        world.wallet.holdingsUnreachable = false;
        await again(capture);
        await shot("an empty wallet: nothing held");
      },
    },
    {
      id: "receive",
      title: "Receive to my address",
      stories: ['spec/app/wallet/index.md, "Story: Receive"'],
      world: ready,
      async run(capture) {
        const { page, shot, press } = capture;
        await openWallet(capture);
        await tap(page, "Receive");
        await shot("receive: addresses with QR codes");
        await tap(page, "Copy Ethereum address");
        await page.getByRole("button", { name: "Ethereum address copied" }).waitFor();
        await shot("Ethereum address copied");
        await page.mouse.wheel(0, 600);
        await shot("receive scrolled to Solana");
        await press("back");
        await page.getByRole("button", { name: "Receive" }).waitFor();
        await shot("Back puts the address away");
      },
    },
    {
      id: "send",
      title: "Send, review and approve",
      stories: ['spec/app/wallet/transfer.md, "Story: Send"'],
      world: ready,
      async run(capture) {
        const { page, shot, world } = capture;
        await openWallet(capture);
        await tap(page, "Send");
        await shot("empty send form");
        await page.getByLabel("Recipient").fill(friend);
        await page.getByLabel("Amount").fill("1.0000000000000000001");
        await shot("an amount finer than ETH: Review held back");
        await page.getByLabel("Amount").fill("1.5");
        await tap(page, "Review");
        await page.getByRole("button", { name: "Approve" }).waitFor();
        await shot("review of the agent's exact terms");
        await tap(page, "Approve");
        await page.getByRole("button", { name: "OK" }).waitFor();
        await shot("submitted, the transfer pending");
        await tap(page, "OK");
        world.wallet.unresolved = true;
        await ask(page, friend, "0.25");
        await tap(page, "Approve");
        await page.getByRole("button", { name: "OK" }).waitFor();
        await shot("signed but not acknowledged");
        await tap(page, "OK");
        world.wallet.unresolved = false;
        world.wallet.refusal = "That is not an address on this chain.";
        await ask(page, "not an address", "1");
        await page.getByText("That is not an address on this chain.").waitFor();
        await shot("asking turned down, form kept open");
        world.wallet.reviewFor = 4_000;
        await page.getByLabel("Recipient").fill(friend);
        await tap(page, "Review");
        await page.getByRole("button", { name: "Approve" }).waitFor();
        await shot("a short review, still good");
        await page.getByRole("button", { name: "Review again" }).waitFor({ timeout: 15_000 });
        await shot("the review lapsed, Approve gone");
        world.wallet.reviewFor = 60_000;
        await tap(page, "Review again");
        await page.getByRole("button", { name: "Approve" }).waitFor();
        world.wallet.refusal = "The transfer authority changed before signing.";
        await tap(page, "Approve");
        await page.getByText("The transfer authority changed before signing.").waitFor();
        await shot("approval turned down, Review again offered");
        await tap(page, "Review again");
        await page.getByRole("button", { name: "Approve" }).waitFor();
        await tap(page, "Approve");
        await page.getByRole("button", { name: "OK" }).waitFor();
        await shot("approved on the fresh review");
      },
    },
    {
      id: "agent-asked",
      title: "Decide what my agent asked",
      stories: ['spec/app/wallet/index.md, "Story: Decide what my agent asked"', 'spec/app/wallet/transfer.md, "Story: Decide what my agent asked"'],
      world(world) {
        ready(world);
        world.wallet.requests.push({ id: 1, family: "evm", asset: "native", symbol: "ETH", recipient: friend, amount: "1", asker: "owner" });
        world.wallet.issued = 1;
        agentAsks(world, { family: "solana", symbol: "SOL", recipient: payee, amount: "2" });
        agentAsks(world, { family: "solana", symbol: "SOL", recipient: payee, amount: "3" });
      },
      async run(capture) {
        const { page, shot, world } = capture;
        await openWallet(capture);
        await page.getByRole("button", { name: `Review 2 SOL to ${payee}` }).waitFor();
        await shot("the agent's requests first, then my own");
        await tap(page, `Review 2 SOL to ${payee}`);
        await page.getByRole("button", { name: "Approve" }).waitFor();
        await shot("review of the agent's request");
        await tap(page, "Approve");
        await page.getByRole("button", { name: "OK" }).waitFor();
        await shot("the agent's request approved");
        await tap(page, "OK");
        world.wallet.refusal = "This wallet holds too little SOL for the transfer and its network fee.";
        await tap(page, `Review 3 SOL to ${payee}`);
        await page.getByText("This wallet holds too little SOL").first().waitFor();
        await shot("a request the wallet cannot cover");
        await tap(page, "Decline");
        await page.getByRole("button", { name: `Review 3 SOL to ${payee}` }).waitFor({ state: "detached" });
        await shot("declined, one request of mine still waits");
        await tap(page, `Decline 1 ETH to ${friend}`);
        await page.getByRole("button", { name: `Decline 1 ETH to ${friend}` }).waitFor({ state: "detached" });
        await shot("declined from the list, nothing waits");
      },
    },
    {
      id: "decided-at-stop",
      title: "A decision sent when Alpha stops",
      stories: ['spec/app/wallet/transfer.md, "Story: Send"', 'spec/app/wallet/transfer.md, "Story: Decide what my agent asked"'],
      world(world) {
        ready(world);
        agentAsks(world, { family: "evm", symbol: "ETH", recipient: friend, amount: "1" });
      },
      async run(capture) {
        const { page, shot, world } = capture;
        await openWallet(capture);
        await tap(page, `Review 1 ETH to ${friend}`);
        world.wallet.stalled = true;
        await tap(page, "Approve");
        await shot("approval sent, waiting for the agent");
        await page.reload({ waitUntil: "domcontentloaded" });
        world.wallet.stalled = false;
        await page.getByText("Alpha cannot tell whether this was sent").waitFor({ timeout: 120_000 });
        await shot("after a restart: the outcome is unknown");
        await tap(page, `Decline 1 ETH to ${friend}`);
        await page.getByRole("button", { name: `Decline 1 ETH to ${friend}` }).waitFor({ state: "detached" });
        await shot("the spent request taken off the list");
      },
    },
    {
      id: "off-on",
      title: "Switch the wallet off and on",
      stories: ['spec/app/wallet/index.md, "Story: Switch the wallet off and on"'],
      world(world) {
        ready(world);
        agentAsks(world, { family: "evm", symbol: "ETH", recipient: friend, amount: "1" });
      },
      async run(capture) {
        const { page, shot } = capture;
        await openWallet(capture);
        await page.getByRole("button", { name: "Turn wallet off" }).scrollIntoViewIfNeeded();
        await shot("Turn wallet off at the bottom");
        await tap(page, "Turn wallet off");
        await page.getByRole("button", { name: "Turn on" }).waitFor();
        await shot("wallet is off: nothing shown");
        await tap(page, "Turn on");
        await page.getByRole("button", { name: "Send" }).waitFor();
        await shot("wallet on again, the request still waits");
      },
    },
  ],
};
