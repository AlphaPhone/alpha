import type { ComponentMeta } from "vibestack/stories";
import type { DriveOverflowSheetProps } from "./DriveSheets.tsx";
import { samplePrimaryDriveDoc } from "./samples.ts";

export const meta: ComponentMeta<DriveOverflowSheetProps> = {
  args: {
    item: samplePrimaryDriveDoc,
  },
};
