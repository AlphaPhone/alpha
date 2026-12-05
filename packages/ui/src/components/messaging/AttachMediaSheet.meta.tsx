import { Camera, FileText, Image, Paperclip, Search } from "lucide-react";
import { expect, fn, userEvent, within } from "storybook/test";
import type { ComponentMeta } from "vibestack/stories";
import type { AttachMediaSheetProps } from "./AttachMediaSheet.tsx";

const onOpenChange = fn();
const onSelectPhoto = fn();
const onSelectFile = fn();
const onCaptionChange = fn();
const onClear = fn();
const onSubmit = fn();

export const meta: ComponentMeta<AttachMediaSheetProps> = {
  args: {
    open: true,
    onOpenChange,
    title: "Send to #design",
    tiles: [
      { id: "photo", label: "Photo", icon: <Image aria-hidden className="size-5 text-primary" />, onSelect: onSelectPhoto },
      { id: "file", label: "File", icon: <FileText aria-hidden className="size-5 text-primary" />, onSelect: onSelectFile },
    ],
    footerHint: <span>Max 4 MB per attachment</span>,
  },
  examples: {
    "Messages MMS": {
      title: "Add to message",
      menuRole: true,
      menuLabel: "Message attachments",
      tiles: [
        { id: "media", label: "Add media", icon: <Image aria-hidden className="size-5 text-primary" />, onSelect: onSelectPhoto },
        { id: "camera", label: "Camera", icon: <Camera aria-hidden className="size-5 text-primary" />, onSelect: onSelectFile },
      ],
      footerHint: <span>Up to 5 pictures per MMS message</span>,
    },
    "Ask Alpha actions": {
      title: "Chat actions",
      menuRole: true,
      menuLabel: "Chat actions",
      tiles: [
        { id: "attach", label: "Attach media", icon: <Paperclip aria-hidden className="size-5 text-primary" />, onSelect: onSelectPhoto },
        { id: "search", label: "Search chat", icon: <Search aria-hidden className="size-5 text-primary" />, onSelect: onSelectFile },
      ],
    },
    "Staged file": {
      title: "Send to #design",
      context: { label: "Replying in thread", excerpt: "Can you share the updated roadmap PDF?" },
      staged: {
        fileName: "roadmap-q4.pdf",
        detail: "1.4 MB · application/pdf",
        icon: <FileText aria-hidden className="size-5 text-primary" />,
        caption: "Latest deck attached",
        onCaptionChange,
        onClear,
        submitLabel: "Send file",
        onSubmit,
      },
    },
    "With error": {
      error: "Attachments must be 4 MB or smaller.",
    },
  },
  play: {
    Default: async ({ canvasElement }: { canvasElement: HTMLElement }) => {
      onSelectPhoto.mockClear();
      onSelectFile.mockClear();
      const body = within(canvasElement.ownerDocument.body);
      await userEvent.click(await body.findByRole("button", { name: "Photo" }));
      await userEvent.click(await body.findByRole("button", { name: "File" }));
      await expect([onSelectPhoto.mock.calls.length, onSelectFile.mock.calls.length]).toEqual([1, 1]);
    },
    "Messages MMS": async ({ canvasElement }: { canvasElement: HTMLElement }) => {
      onSelectPhoto.mockClear();
      const body = within(canvasElement.ownerDocument.body);
      await expect((await body.findAllByRole("menuitem")).map((item) => item.textContent)).toEqual([
        "Add media",
        "Camera",
      ]);
      await userEvent.click(await body.findByRole("menuitem", { name: "Add media" }));
      await expect(onSelectPhoto.mock.calls.length).toBe(1);
    },
    "Staged file": async ({ canvasElement }: { canvasElement: HTMLElement }) => {
      onSubmit.mockClear();
      const body = within(canvasElement.ownerDocument.body);
      await userEvent.click(await body.findByRole("button", { name: "Send file" }));
      await expect(onSubmit.mock.calls.length).toBe(1);
    },
  },
};
