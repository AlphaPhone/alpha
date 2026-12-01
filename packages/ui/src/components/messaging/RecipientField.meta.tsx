import { expect, fn, userEvent, within } from "storybook/test";
import type { ComponentMeta } from "vibestack/stories";
import type { RecipientFieldProps } from "./RecipientField.tsx";

const onKey = fn();
const onRemove = fn();

export const meta: ComponentMeta<RecipientFieldProps> = {
  args: {
    tags: [
      { key: "+14155550134", label: "Ana Lee", contact: true, detail: "(415) 555-0134" },
      { key: "+14155550188", label: "(415) 555-0188", contact: false },
    ],
    query: "",
    placeholder: "Name or number",
    onQuery: fn(),
    onSelect: fn(),
    onRemove,
    onKey,
    onCommit: fn(),
  },
  examples: {
    Empty: { tags: [] },
    Selected: { selected: "+14155550188" },
    Typing: { query: "be" },
  },
  play: {
    Default: async ({ canvasElement }: { canvasElement: HTMLElement }) => {
      onKey.mockClear();
      const field = within(canvasElement);
      await userEvent.click(field.getByRole("textbox", { name: "To" }));
      await userEvent.keyboard("{Backspace}");
      await expect(onKey).toHaveBeenLastCalledWith("Backspace");
    },
    Selected: async ({ canvasElement }: { canvasElement: HTMLElement }) => {
      onRemove.mockClear();
      await userEvent.click(within(canvasElement).getByRole("button", { name: "Remove (415) 555-0188" }));
      await expect(onRemove).toHaveBeenLastCalledWith("+14155550188");
    },
  },
};
