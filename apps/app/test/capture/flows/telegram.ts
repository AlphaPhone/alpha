import type { AreaFlows } from "../flow.ts";
import { addAndOpenOnPhone } from "./clock.ts";

export const telegram: AreaFlows = {
  area: "telegram",
  flows: [
    {
      id: "on-the-phone",
      title: "Telegram on an Alpha phone: QR, phone sign-in, chats and a draft",
      stories: ['spec/app/telegram/index.md, "Story: Use my Telegram account on my phone"'],
      world({ telegram, now }) {
        const chat = "user:2";
        const message = { id: 1, chat, date: Math.floor(now / 1000) - 60, text: "Are we still on for Tuesday?", out: false, mentioned: false, reactions: [], fromName: "Alex Rivera" };
        telegram.chats.push({ chat, title: "Alex Rivera", kind: "DirectMessage", unread: 1, mentions: 0, pinned: false, archived: false, muteUntil: 0, canPost: true, readInboxMaxId: 0, lastMessage: message });
        telegram.messages.set(chat, [message]);
      },
      async run({ page, shot, world }) {
        await addAndOpenOnPhone(page, shot, "Telegram", "Sign in to Telegram");
        await page.getByRole("button", { name: "Sign in with QR" }).click();
        const usePhone = page.getByRole("button", { name: "Use phone number" });
        await usePhone.waitFor();
        await shot("sign in with QR");
        await usePhone.click();
        await page.getByRole("textbox", { name: "Phone number", exact: true }).fill("+15550109999");
        await page.getByRole("button", { name: "Send code" }).click();
        const code = page.getByRole("textbox", { name: "Code", exact: true });
        await code.waitFor();
        await shot("the phone verification step");
        await code.fill(world.telegram.code);
        await page.getByRole("button", { name: "Verify" }).click();
        const chat = page.getByRole("list", { name: "Telegram chats" }).getByRole("button", { name: /^Alex Rivera/ });
        await chat.waitFor();
        await shot("the signed-in chat list");
        await chat.click();
        const composer = page.getByRole("textbox", { name: "Message", exact: true });
        await composer.waitFor();
        await shot("a Telegram conversation");
        await composer.fill("Tuesday works for me.");
        await shot("an unsent Telegram message");
      },
    },
  ],
};
