import { expect, fn, userEvent, within } from "storybook/test";
import type { ComponentMeta } from "vibestack/stories";
import { fullHeight } from "./samples.ts";
import type { SettingsAppPageProps } from "./SettingsAppPage.tsx";

const onImagesChange = fn();
const onHandOver = fn();
const onAndroid = fn();

export const meta: ComponentMeta<SettingsAppPageProps> = {
  args: { app: "inbox", read: "loaded", images: false, onBack: fn(), onImagesChange, onHandOver, onAndroid },
  decorator: fullHeight,
  examples: {
    "Images unreadable": { read: "failed", onRecover: fn() },
    "Saving images": { saving: true },
    Calendar: { app: "calendar", grants: { calendar: "allowed" } },
  },
  play: {
    Default: async ({ canvasElement }: { canvasElement: HTMLElement }) => {
      onImagesChange.mockClear();
      onHandOver.mockClear();
      const canvas = within(canvasElement);
      await userEvent.click(canvas.getByRole("switch", { name: /Load images/ }));
      await userEvent.click(canvas.getByRole("button", { name: "Google & email" }));
      await expect([onImagesChange.mock.calls, onHandOver.mock.calls]).toEqual([[[true]], [["google-and-email"]]]);
    },
    Calendar: async ({ canvasElement }: { canvasElement: HTMLElement }) => {
      onAndroid.mockClear();
      await userEvent.click(within(canvasElement).getByRole("button", { name: /Permissions/ }));
      await expect(onAndroid.mock.calls).toEqual([[{ target: "app-permissions", channel: undefined }]]);
    },
  },
};
