import { expect, fn, userEvent, within } from "storybook/test";
import type { ComponentMeta } from "vibestack/stories";
import { ListGroup } from "../ListGroup.tsx";
import { SettingsFactRow } from "./SettingsFactRow.tsx";
import type { SettingsLayerPageProps } from "./SettingsLayerPage.tsx";

const onBack = fn();

export const meta: ComponentMeta<SettingsLayerPageProps> = {
  args: {
    open: true,
    title: "Account",
    opener: "[data-settings-row=account]",
    onBack,
    children: (
      <ListGroup>
        <SettingsFactRow title="Plan" reading={{ word: "reported", value: "Free" }} />
      </ListGroup>
    ),
  },
  play: {
    Default: async ({ canvasElement }: { canvasElement: HTMLElement }) => {
      onBack.mockClear();
      await userEvent.click(within(canvasElement.ownerDocument.body).getByRole("button", { name: "Back to Settings" }));
      await expect(onBack.mock.calls.length).toBe(1);
    },
  },
};
