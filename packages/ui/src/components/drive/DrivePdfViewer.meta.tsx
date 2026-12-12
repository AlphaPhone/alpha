import type { ComponentMeta } from "vibestack/stories";
import type { DrivePdfViewerProps } from "./DriveViewers.tsx";
import { sampleDrivePdfPages } from "./samples.ts";

export const meta: ComponentMeta<DrivePdfViewerProps> = {
  args: {
    fileName: "Launch Checklist.pdf",
    pages: sampleDrivePdfPages,
    currentPage: 1,
    searchOpen: false,
    searchQuery: "",
  },
};
