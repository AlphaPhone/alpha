import type { ComponentMeta } from "vibestack/stories";
import type { DriveAccountSwitcherSheetProps } from "./DriveSheets.tsx";
import { sampleDriveAccounts } from "./samples.ts";

export const meta: ComponentMeta<DriveAccountSwitcherSheetProps> = {
  args: {
    open: true,
    accounts: sampleDriveAccounts,
    activeAccountId: "acct-1",
  },
};
