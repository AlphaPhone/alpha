import type { ComponentMeta } from "vibestack/stories";
import type { DriveDetailsScreenProps } from "./DriveSharingAndDetails.tsx";
import { sampleDriveDetails } from "./samples.ts";

export const meta: ComponentMeta<DriveDetailsScreenProps> = {
  args: {
    details: sampleDriveDetails,
  },
};
