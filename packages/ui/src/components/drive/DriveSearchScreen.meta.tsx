import type { ComponentMeta } from "vibestack/stories";
import type { DriveSearchScreenProps } from "./DriveSearch.tsx";
import { sampleDriveItems, sampleDrivePeople, sampleDriveSearchFilters } from "./samples.ts";

export const meta: ComponentMeta<DriveSearchScreenProps> = {
  args: {
    query: "",
    filters: sampleDriveSearchFilters,
    openFilterSheet: null,
    currentYear: 2026,
    peopleOptions: sampleDrivePeople,
    recentSearches: ["Roadmap", "Q4 Budget"],
    recentFiles: sampleDriveItems,
    results: sampleDriveItems,
  },
};
