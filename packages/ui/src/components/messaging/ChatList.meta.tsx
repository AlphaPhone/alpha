import { expect, fn, userEvent, within } from "storybook/test";
import type { ComponentMeta } from "vibestack/stories";
import type { ChatListProps } from "./ChatList.tsx";

const onSelect = fn();

export const meta: ComponentMeta<ChatListProps> = {
  args: {
    "aria-label": "Chats",
    entries: [
      { id: "maya", title: "Maya Chen", kind: "direct", online: true, time: "09:41", preview: "See you at 3", unreadCount: 2 },
      { id: "design", title: "design", kind: "channel-public", time: "08:15", preview: "New mocks are up", previewSender: "Jordan", muted: true },
    ],
    onSelect,
  },
  examples: {
    Empty: { entries: [] },
  },
  play: {
    Default: async ({ canvasElement }: { canvasElement: HTMLElement }) => {
      onSelect.mockClear();
      const canvas = within(canvasElement);
      await userEvent.click(canvas.getByText("design"));
      await expect(onSelect.mock.calls).toEqual([["design"]]);
    },
  },
};
