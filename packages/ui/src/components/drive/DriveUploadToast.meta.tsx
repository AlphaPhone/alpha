import type { ComponentMeta } from "vibestack/stories";
import type { DriveUploadToastProps } from "./DriveDialogsAndToasts.tsx";
import { sampleDriveUpload } from "./samples.ts";

export const meta: ComponentMeta<DriveUploadToastProps> = {
  args: {
    upload: sampleDriveUpload,
  },
};
