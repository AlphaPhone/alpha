import { fn } from "storybook/test";
import type { ComponentMeta } from "vibestack/stories";
import type { ChoiceSelectProps } from "./ChoiceSelect.tsx";

export const meta: ComponentMeta<ChoiceSelectProps> = {
  args: {
    label: "Snooze duration",
    value: "10",
    choices: [
      { value: "5", label: "5m" },
      { value: "10", label: "10m" },
      { value: "20", label: "20m" },
    ],
    onValueChange: fn(),
  },
};
