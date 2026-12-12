import type { ComponentMeta } from "vibestack/stories";
import type { DriveSuggestedFoldersStripProps } from "./DriveCollection.tsx";
import { sampleDriveFolders } from "./samples.ts";

export const meta: ComponentMeta<DriveSuggestedFoldersStripProps> = {
  args: {
    folders: sampleDriveFolders,
  },
};
