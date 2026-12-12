import type { ComponentMeta } from "vibestack/stories";
import type { DriveSheetsEditorProps } from "./DriveSheetsEditor.tsx";
import { sampleDriveSheetComments, sampleDriveSheets } from "./samples.ts";

export const meta: ComponentMeta<DriveSheetsEditorProps> = {
  args: {
    title: "Q4 Budget Forecast",
    sheets: sampleDriveSheets,
    activeTab: 0,
    selectedRow: 1,
    selectedCol: 1,
    formulaDraft: "$120",
    freezeHeader: true,
    canUndo: false,
    canRedo: false,
    activeOverlay: null,
    formatTab: "text",
    comments: sampleDriveSheetComments,
    commentDraft: "",
    renameTabDraft: "Summary",
  },
};
