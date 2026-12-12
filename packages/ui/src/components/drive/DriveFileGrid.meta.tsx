import type { ComponentMeta } from "vibestack/stories";
import type { DriveFileGridProps } from "./DriveCollection.tsx";
import { sampleDriveItems } from "./samples.ts";

export const meta: ComponentMeta<DriveFileGridProps> = {
  args: {
    items: sampleDriveItems,
  },
};
