import { expect, fireEvent, fn, userEvent, within } from "storybook/test";
import type { ComponentMeta } from "vibestack/stories";
import { inGroup } from "./samples.ts";
import type { StartupAccessRowProps } from "./StartupAccessRow.tsx";

const onAct = fn();
const onReview = fn();

export const meta: ComponentMeta<StartupAccessRowProps> = {
  args: { access: "Camera", word: "AskFirst", current: true, action: "Allow", onAct },
  decorator: inGroup,
  examples: {
    "Android answering": { busy: true, onAct: undefined },
    "Needs Settings": { word: "Off", action: "Settings" },
    "Could not check": { word: "CouldNotCheck", action: "Try again" },
    "Android never answered": { action: "Check" },
    "Being read": { word: "Reading", action: undefined },
    "Allowed, in review": { word: "Allowed", native: true, action: "Settings" },
    "Not the step": { access: "Calendar", word: "Allowed", native: true, current: false, action: undefined, onAct: undefined, onReview: undefined },
    "Earlier step, reviewable": { access: "Microphone", word: "Allowed", native: true, current: false, action: undefined, onAct: undefined, onReview },
    "Precise location": { access: "Location", word: "Precise", native: true, current: false, action: undefined, onAct: undefined, onReview: undefined },
    "Selected photos": { access: "Photos", word: "SelectedPhotos", native: true, current: false, action: undefined, onAct: undefined, onReview: undefined },
  },
  play: {
    Default: async ({ canvasElement }: { canvasElement: HTMLElement }) => {
      onAct.mockClear();
      const canvas = within(canvasElement);
      await expect(canvas.getByText("Photos and text scans")).toBeVisible();
      await userEvent.click(canvas.getByRole("button", { name: "Allow" }));
      await expect(onAct.mock.calls.length).toBe(1);
    },
    "Android answering": async ({ canvasElement }: { canvasElement: HTMLElement }) => {
      onAct.mockClear();
      const button = within(canvasElement).getByRole("button", { name: "Checking" });
      await fireEvent.click(button);
      await expect([button.getAttribute("aria-busy"), onAct.mock.calls.length]).toEqual(["true", 0]);
    },
    "Being read": ({ canvasElement }: { canvasElement: HTMLElement }) => expect(within(canvasElement).getByRole("button", { name: "Checking" })).toBeDisabled(),
    "Not the step": ({ canvasElement }: { canvasElement: HTMLElement }) => expect(within(canvasElement).queryByText("Photos and text scans")).toBeNull(),
    "Earlier step, reviewable": async ({ canvasElement }: { canvasElement: HTMLElement }) => {
      onReview.mockClear();
      const canvas = within(canvasElement);
      await expect(canvas.getByText("Only while using")).toBeVisible();
      await userEvent.click(canvas.getByRole("button", { name: /Microphone/ }));
      await expect(onReview.mock.calls.length).toBe(1);
    },
  },
};
