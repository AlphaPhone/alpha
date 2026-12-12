import type { ComponentMeta } from "vibestack/stories";
import type { DriveShareScreenProps } from "./DriveSharingAndDetails.tsx";
import { sampleDriveCollaborators, sampleDriveProposals } from "./samples.ts";

export const meta: ComponentMeta<DriveShareScreenProps> = {
  args: {
    fileName: "Product Roadmap 2026",
    emailDraft: "",
    inviteRole: "editor",
    notifyPeople: true,
    messageDraft: "",
    pendingProposals: sampleDriveProposals,
    collaborators: sampleDriveCollaborators,
    generalAccess: "restricted",
    linkRole: "viewer",
    activeMenu: null,
  },
};
