import type { ComponentMeta } from "vibestack/stories";
import type { DriveActivityFeedProps } from "./DriveCollection.tsx";
import { sampleDriveActivities } from "./samples.ts";

export const meta: ComponentMeta<DriveActivityFeedProps> = {
  args: {
    activities: sampleDriveActivities,
  },
};
