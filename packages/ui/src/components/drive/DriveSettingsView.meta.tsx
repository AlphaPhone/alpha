import type { ComponentMeta } from "vibestack/stories";
import type { DriveSettingsViewProps } from "./DriveCollection.tsx";
import { samplePrimaryDriveAccount } from "./samples.ts";

export const meta: ComponentMeta<DriveSettingsViewProps> = {
  args: {
    account: samplePrimaryDriveAccount,
    wifiOnly: true,
    cacheMb: 12,
  },
};
