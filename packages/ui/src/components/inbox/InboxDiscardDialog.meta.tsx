import { expect, fn, screen, userEvent, waitFor, within } from "storybook/test";
import type { ComponentMeta } from "vibestack/stories";
import type { InboxDiscardDialogProps } from "./InboxDiscardDialog.tsx";

const onDiscard = fn();
const onKeep = fn();

export const meta: ComponentMeta<InboxDiscardDialogProps> = {
  args: { open: true, gmailCopy: false, onDiscard, onKeep },
  examples: {
    "Saved in Gmail": { gmailCopy: true },
    "Send unconfirmed": { uncertain: "send", gmailCopy: true },
    "Copy unconfirmed": { uncertain: "copy", gmailCopy: true },
    Closed: { open: false },
  },
  play: {
    Default: async () => {
      onDiscard.mockClear();
      onKeep.mockClear();
      const dialog = await screen.findByRole("alertdialog", { name: "Discard this draft?" });
      await expect(within(dialog).getByRole("button", { name: "Keep" })).toHaveFocus();
      await userEvent.click(within(dialog).getByRole("button", { name: "Keep" }));
      await waitFor(() => expect([onDiscard.mock.calls.length, onKeep.mock.calls.length]).toEqual([0, 1]));
    },
    "Send unconfirmed": async () => {
      await expect(await screen.findByRole("alertdialog")).toHaveAccessibleDescription("This email may already have been sent. Discarding the draft cannot recall it.");
    },
    "Copy unconfirmed": async () => {
      await expect(await screen.findByRole("alertdialog")).toHaveAccessibleDescription("Gmail did not confirm the change. Discard removes only the draft on this phone.");
    },
    "Saved in Gmail": async () => {
      await expect(await screen.findByRole("alertdialog")).toHaveAccessibleDescription("Its copy in Gmail Drafts stays there.");
    },
  },
};
