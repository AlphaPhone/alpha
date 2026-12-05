import type { AreaFlows } from "../flow.ts";

const story = {
  auth: 'spec/app/telegram/index.md, "Story: Use my Telegram account on my phone"',
  notices: 'spec/app/telegram/index.md, "Story: Open Telegram from its notice"',
  agent: 'spec/app/telegram/index.md, "Story: Sign in to Telegram again now that my agent holds it"',
} as const;

/** Why no screen past Telegram's first sign-in step is reached, on a phone or in a browser. */
const noRelay =
  "on an Alpha phone the only Telegram wiring is unavailableTelegram (apps/app/src/platform/platform.vibe:50, apps/app/src/platform/telegram.vibe:390), which refuses every request unsent, so sign-in ends at its first request and no chat, conversation, composer or notice is ever drawn (captures/telegram/on-the-phone); in a browser the client asks /telegram at the page's own origin (apps/app/src/platform/platform.vibe:72), and no server answers it in either repository";

export const telegram: AreaFlows = {
  area: "telegram",
  flows: [
    {
      id: "on-the-phone",
      title: "Telegram on an Alpha phone: added to Home and opened, every request refused unsent (platform.vibe:50, telegram.vibe:390)",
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
        await shot("Add to Home offers Telegram");
        await sheet.getByRole("button", { name: "Telegram", exact: true }).click();
        await page.keyboard.press("Escape");
        await page.getByRole("button", { name: "Done" }).click();
        await shot("Telegram on Home");
        await page.locator("[data-alpha-home-layer]:not([inert])").getByRole("button", { name: /^Telegram/ }).first().click();
        await page.getByText("Sign in to Telegram").waitFor();
        await shot("Telegram opened on the phone");
        await page.getByRole("button", { name: "Continue" }).click();
        await page.getByRole("textbox", { name: "Phone number", exact: true }).fill("+15550109999");
        await page.getByRole("button", { name: "Send code" }).click();
        await page.getByText("Telegram could not be reached while offline.").waitFor();
        await shot("Send code refused unsent: Telegram could not be reached while offline");
        await page.getByRole("button", { name: "Sign in with QR" }).click();
        await page.waitForTimeout(2500);
        await shot("Sign in with QR on the phone: what it shows");
      },
    },
  ],
  unreachable: [story.notices, story.agent].map((one) => ({ story: one, why: noRelay })),
};
