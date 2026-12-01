import type { ComponentMeta } from "vibestack/stories";
import type { HomeMailCardProps } from "./HomeMailCard.tsx";

export const meta: ComponentMeta<HomeMailCardProps> = {
  args: { "aria-label": "Open Inbox, 3 unread", unread: 3, lines: [{ title: "Lunch on Friday?", detail: "Ana Lima" }, { title: "Your hold is ready", detail: "City library" }], meta: { text: "9:41 AM", tone: "quiet" } },
  examples: {
    "Read failed": { meta: undefined, foot: "Open to retry · last updated 9:41 AM" },
    Updating: { meta: { text: "Updating…", tone: "quiet" } },
    "Partial page": { unread: 17, more: true, meta: { text: "Mon, Nov 23 9:41 AM", tone: "quiet" } },
    "Not up to date": { meta: { text: "Not up to date", tone: "warn" } },
  },
};
