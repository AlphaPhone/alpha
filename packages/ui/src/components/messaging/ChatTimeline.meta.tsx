import { expect, fn, screen, userEvent, waitFor, within } from "storybook/test";
import type { ComponentMeta } from "vibestack/stories";
import type { ChatTimelineProps } from "./ChatTimeline.tsx";

const onReply = fn();
const onReact = fn();
const onEdit = fn();
const onDelete = fn();
const onOpenThread = fn();

export const meta: ComponentMeta<ChatTimelineProps> = {
  args: {
    layout: "bubble",
    messages: [
      {
        id: 1,
        sender: "Maya Chen",
        own: false,
        time: "09:41",
        body: "Are we still on for the design review?",
        edited: false,
        reactions: [{ emoji: "👍", count: 2, reacted: false }],
        canReply: true,
        canReact: true,
        canEdit: false,
        canRemove: false,
      },
      {
        id: 2,
        sender: "You",
        own: true,
        time: "09:43",
        body: "Yes, 3pm in the studio.",
        edited: true,
        quoteSender: "Maya Chen",
        quoteExcerpt: "Are we still on for the design review?",
        reactions: [],
        canReply: true,
        canReact: true,
        canEdit: true,
        canRemove: true,
      },
    ],
    onReply,
    onReact,
    onEdit,
    onDelete,
  },
  examples: {
    "Compact with a thread": {
      layout: "compact",
      onOpenThread,
      messages: [
        {
          id: 7,
          sender: "Jordan Lee",
          own: false,
          time: "14:02",
          body: "Shipping the beta build tonight.",
          edited: false,
          reactions: [{ value: "thumbsup", emoji: "👍", count: 3, reacted: true, label: "Thumbs up" }],
          replyCount: 2,
          lastReplyTime: "14:10",
          canReply: true,
          canReact: true,
          canEdit: false,
          canRemove: false,
        },
      ],
    },
  },
  play: {
    Default: async ({ canvasElement }: { canvasElement: HTMLElement }) => {
      onReact.mockClear();
      onEdit.mockClear();
      const canvas = within(canvasElement);
      await userEvent.click(canvas.getByRole("button", { name: "👍, 2" }));
      const actionsOf = (name: string) => within(canvas.getByRole("article", { name })).getByRole("button", { name: "Message actions" });
      await userEvent.click(actionsOf("Maya Chen at 09:41"));
      await userEvent.click(await screen.findByRole("menuitem", { name: "React with Heart" }));
      await waitFor(async () => {
        await expect(screen.queryByRole("menu")).toBeNull();
      });
      await userEvent.click(actionsOf("You at 09:43"));
      await userEvent.click(await screen.findByRole("menuitem", { name: "Edit" }));
      await waitFor(async () => {
        await expect(screen.queryByRole("menu")).toBeNull();
      });
      await expect([onReact.mock.calls, onEdit.mock.calls]).toEqual([[[1, "👍", true], [1, "❤️", true]], [[2, "Yes, 3pm in the studio."]]]);
    },
    "Compact with a thread": async ({ canvasElement }: { canvasElement: HTMLElement }) => {
      onReact.mockClear();
      onOpenThread.mockClear();
      const canvas = within(canvasElement);
      await userEvent.click(canvas.getByRole("button", { name: "Thumbs up, 3" }));
      await userEvent.click(canvas.getByRole("button", { name: /2 replies/ }));
      await expect([onReact.mock.calls, onOpenThread.mock.calls]).toEqual([[[7, "thumbsup", false]], [[7]]]);
    },
  },
};
