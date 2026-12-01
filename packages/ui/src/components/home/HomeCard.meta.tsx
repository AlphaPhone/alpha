import { Mail } from "lucide-react";
import type { ComponentMeta } from "vibestack/stories";
import { type HomeCardProps, HomeCardLines } from "./HomeCard.tsx";

export const meta: ComponentMeta<HomeCardProps> = {
  args: { "aria-label": "Open Messages, 2 unread", icon: <Mail />, count: 2, children: <HomeCardLines lines={[{ title: "Ana Lima", detail: "Lunch on Friday?" }, { title: "Bruno Costa", detail: "Photo" }]} meta={{ text: "9:41 AM", tone: "quiet" }} /> },
  examples: { "Over 99": { count: 128 }, "No count": { count: 0 } },
};
