import type { ComponentMeta } from "vibestack/stories";
import type { HomeCallsCardProps } from "./HomeCallsCard.tsx";

export const meta: ComponentMeta<HomeCallsCardProps> = {
  args: { "aria-label": "Open Messages, 2 unread", app: "Messages", count: 2, lines: [{ title: "Ana Lima", detail: "On my way" }, { title: "Bruno Costa", detail: "Photo" }], status: "9:21 PM" },
  examples: { Phone: { "aria-label": "Open Phone, 1 missed call", app: "Phone", count: 1, lines: [{ title: "Carla Dias", detail: "Missed" }], status: "9:41 AM" } },
};
