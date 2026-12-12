import type { ComponentMeta } from "vibestack/stories";
import type { DriveDocsEditorProps } from "./DriveDocsEditor.tsx";
import { sampleDriveDocComments, sampleDriveDocFormat } from "./samples.ts";

export const meta: ComponentMeta<DriveDocsEditorProps> = {
  args: {
    title: "Product Roadmap 2026",
    body: "1. Mobile Experience\nFast preview and editing across Drive files.",
    editing: false,
    format: sampleDriveDocFormat,
    formatTab: "text",
    printLayout: true,
    canUndo: false,
    canRedo: false,
    findOpen: false,
    findQuery: "",
    replaceQuery: "",
    activeOverlay: null,
    comments: sampleDriveDocComments,
    commentDraft: "",
  },
};
