import type { ComponentMeta } from "vibestack/stories";
import type { DriveSubTabsProps } from "./DriveCollection.tsx";

export const meta: ComponentMeta<DriveSubTabsProps> = {
  args: {
    tabs: [
      { id: "suggested", label: "Suggested" },
      { id: "activity", label: "Activity" },
    ],
    active: "suggested",
  },
};
