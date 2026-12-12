import type { ComponentMeta } from "vibestack/stories";
import type { DriveMovePickerProps } from "./DriveSharingAndDetails.tsx";
import { sampleDriveFolders } from "./samples.ts";

export const meta: ComponentMeta<DriveMovePickerProps> = {
  args: {
    mode: "move",
    title: "My Drive",
    rootTab: "myDrive",
    inSubfolder: false,
    folders: sampleDriveFolders,
    canConfirm: true,
  },
};
