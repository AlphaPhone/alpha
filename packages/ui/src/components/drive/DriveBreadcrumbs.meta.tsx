import type { ComponentMeta } from "vibestack/stories";
import type { DriveBreadcrumbsProps } from "./DriveCollection.tsx";
import { sampleDriveBreadcrumbs } from "./samples.ts";

export const meta: ComponentMeta<DriveBreadcrumbsProps> = {
  args: {
    crumbs: sampleDriveBreadcrumbs,
  },
};
