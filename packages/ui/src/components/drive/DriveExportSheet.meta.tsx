import type { ComponentMeta } from "vibestack/stories";
import type { DriveExportSheetProps } from "./DriveSheets.tsx";
import { sampleDriveExportOptions } from "./samples.ts";

export const meta: ComponentMeta<DriveExportSheetProps> = {
  args: {
    open: true,
    options: sampleDriveExportOptions,
  },
};
