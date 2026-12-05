import { expect, within } from "storybook/test";
import type { ComponentMeta } from "vibestack/stories";
import type { AssistantStepsProps } from "./AssistantSteps.tsx";

export const meta: ComponentMeta<AssistantStepsProps> = {
  args: { steps: [{ label: "Using Notes", status: "done" }, { label: "Using Calendar", status: "running" }] },
  examples: {
    "Three parts": {
      steps: [{ label: "Using Messages", status: "proposed" }, { label: "Using Calendar", status: "done" }, { label: "Using Reminders", status: "not_done" }],
    },
  },
  play: {
    "Three parts": async ({ canvasElement }: { canvasElement: HTMLElement }) => {
      await expect(within(canvasElement).getByRole("list", { name: "2 of 3 steps finished" })).toBeInTheDocument();
      await expect(within(canvasElement).getByRole("img", { name: "Not done" })).toBeInTheDocument();
    },
  },
};
