import { expect, fn, userEvent, within } from "storybook/test";
import type { ComponentMeta } from "vibestack/stories";
import type { SmsReviewCardProps } from "./SmsReviewCard.tsx";

const onSend = fn();
const onDecline = fn();

export const meta: ComponentMeta<SmsReviewCardProps> = {
  args: { to: "2025550142", body: "Alpha QA draft", onSend, onDecline },
  examples: {
    "To a contact": { to: "Maya Chen", number: "+14155550132", body: "Running ten minutes late, sorry." },
    "Long text": { body: "Running about twenty minutes late because the train is stuck outside the station. Start without me and I will catch up on the notes as soon as I sit down." },
    "From a SIM, shown in Talk": { note: "SIM 1 · Carrier", hint: "Tap Send to send this text", review: "review-1" },
    Deciding: { sendDisabled: true, declineDisabled: true },
    Settled: { onSend: undefined, onDecline: undefined },
  },
  play: {
    Default: async ({ canvasElement }: { canvasElement: HTMLElement }) => {
      onSend.mockClear();
      onDecline.mockClear();
      const card = within(canvasElement);
      await userEvent.click(card.getByRole("button", { name: "Send this text" }));
      await userEvent.click(card.getByRole("button", { name: "Decline Keep things as they are." }));
      await expect([onSend.mock.calls.length, onDecline.mock.calls.length]).toEqual([1, 1]);
    },
    "From a SIM, shown in Talk": async ({ canvasElement }: { canvasElement: HTMLElement }) => {
      onSend.mockClear();
      const card = within(canvasElement);
      await expect(card.getByText("SIM 1 · Carrier")).toBeTruthy();
      await expect(card.getByText("Tap Send to send this text")).toBeTruthy();
      await expect(card.queryByText(/say/i)).toBeNull();
      await userEvent.click(card.getByRole("button", { name: "Send this text" }));
      await expect(onSend.mock.calls.length).toBe(1);
    },
  },
};
