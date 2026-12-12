import type { ComponentMeta } from "vibestack/stories";
import type { DriveTopBarProps } from "./DriveTopBar.tsx";
import { samplePrimaryDriveAccount } from "./samples.ts";

export const meta: ComponentMeta<DriveTopBarProps> = {
  args: {
    account: samplePrimaryDriveAccount,
  },
};
