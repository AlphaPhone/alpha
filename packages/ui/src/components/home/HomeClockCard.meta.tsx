import type { ComponentMeta } from "vibestack/stories";
import type { HomeClockCardProps } from "./HomeClockCard.tsx";

export const meta: ComponentMeta<HomeClockCardProps> = {
  args: { kind: "timer", time: "04:12", detail: "Tea", progress: 0.3 },
  examples: {
    Ringing: { kind: "timer", time: "Time's up", detail: "Tea", ringing: true },
    Alarm: { kind: "alarm", time: "7:00 AM", detail: "Breakfast · in 9h" },
  },
};
