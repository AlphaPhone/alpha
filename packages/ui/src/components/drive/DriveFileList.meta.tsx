import type { ComponentMeta } from "vibestack/stories";
import type { DriveFileListProps } from "./DriveCollection.tsx";
import { sampleDriveItems } from "./samples.ts";

export const meta: ComponentMeta<DriveFileListProps> = {
  args: {
    items: sampleDriveItems,
  },
};
