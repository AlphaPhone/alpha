import { expect, fireEvent, fn, userEvent, waitFor, within } from "storybook/test";
import type { ComponentMeta } from "vibestack/stories";
import type { InboxMessageRowProps } from "./InboxMessageRow.tsx";

const onOpen = fn();
const onChosenChange = fn();
const onToggleStar = fn();

const swipe = (target: HTMLElement) => userEvent.pointer([
  { keys: "[MouseLeft>]", target, coords: { clientX: 240, clientY: 30 } },
  { coords: { clientX: 120, clientY: 30 } },
  { keys: "[/MouseLeft]", coords: { clientX: 120, clientY: 30 } },
]);

export const meta: ComponentMeta<InboxMessageRowProps> = {
  args: { sender: "Ana Lima", subject: "Lunch on Friday?", snippet: "I booked the table by the window for one o'clock", time: "09:41", onOpen, onChosenChange, onToggleStar: undefined },
  examples: {
    Unread: { unread: true, attachment: true },
    Selecting: { selecting: true },
    Chosen: { selecting: true, chosen: true },
    "Saved list": { onChosenChange: undefined, onSwipe: undefined, onToggleStar: undefined },
    "Star toggle": { sender: "GitHub", senderAddress: "GitHub <notifications@github.com>", onToggleStar },
    Starred: { sender: "Stripe", senderAddress: "Stripe Billing <billing@stripe.com>", starred: true, onToggleStar },
    "Avatar fallback": { sender: "Shopify", senderAddress: "Shopify <support@shopify.com>", avatarUrl: "https://broken.invalid/avatar.png", onToggleStar: undefined },
    "Long sender": { sender: "Bruno Costa, Carla Dias and Daniel Esteves", subject: "Re: Re: Fwd: The quarterly planning offsite, travel and the rest of the schedule", unread: true },
  },
  play: {
    Default: async ({ canvasElement }: { canvasElement: HTMLElement }) => {
      onOpen.mockClear();
      await userEvent.click(within(canvasElement).getByRole("button", { name: /Lunch on Friday/ }));
      await expect(onOpen.mock.calls.length).toBe(1);
    },
    Selecting: async ({ canvasElement }: { canvasElement: HTMLElement }) => {
      onOpen.mockClear();
      onChosenChange.mockClear();
      const target = within(canvasElement).getByRole("checkbox", { name: /Lunch on Friday/ });
      await swipe(target);
      await expect(onChosenChange).not.toHaveBeenCalled();
      await userEvent.click(target);
      await expect([onOpen.mock.calls.length, onChosenChange.mock.calls]).toEqual([0, [[true]]]);
    },
    "Saved list": async ({ canvasElement }: { canvasElement: HTMLElement }) => {
      onOpen.mockClear();
      await expect(within(canvasElement).queryByRole("checkbox")).toBeNull();
      const target = within(canvasElement).getByRole("button", { name: /Lunch on Friday/ });
      await swipe(target);
      await expect(onOpen).not.toHaveBeenCalled();
      await userEvent.click(target);
      await expect(onOpen).toHaveBeenCalledTimes(1);
    },
    "Star toggle": async ({ canvasElement }: { canvasElement: HTMLElement }) => {
      onOpen.mockClear();
      onToggleStar.mockClear();
      const canvas = within(canvasElement);
      await expect(canvasElement.querySelector("[data-avatar-tone]")).toHaveAttribute("data-avatar-tone", "graphite");
      await userEvent.click(canvas.getByRole("button", { name: "Star" }));
      await expect([onToggleStar.mock.calls.length, onOpen.mock.calls.length]).toEqual([1, 0]);
    },
    Starred: async ({ canvasElement }: { canvasElement: HTMLElement }) => {
      onOpen.mockClear();
      onToggleStar.mockClear();
      const canvas = within(canvasElement);
      await expect(canvasElement.querySelector("[data-avatar-tone]")).toHaveAttribute("data-avatar-tone", "indigo");
      const star = canvas.getByRole("button", { name: "Remove star" });
      await expect(star).toHaveAttribute("aria-pressed", "true");
      await userEvent.click(star);
      await expect([onToggleStar.mock.calls.length, onOpen.mock.calls.length]).toEqual([1, 0]);
    },
    "Avatar fallback": async ({ canvasElement }: { canvasElement: HTMLElement }) => {
      const img = canvasElement.querySelector("img");
      if (img) await fireEvent.error(img);
      await waitFor(async () => {
        await expect(canvasElement.querySelector("img")).toBeNull();
      });
      await expect(canvasElement.querySelector("[data-avatar-tone]")).toHaveAttribute("data-avatar-tone", "sage");
      await expect(canvasElement.querySelector("[data-avatar-tone]")).toHaveTextContent("S");
    },
  },
};
