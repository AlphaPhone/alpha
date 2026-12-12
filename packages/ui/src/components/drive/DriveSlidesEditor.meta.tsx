import type { ComponentMeta } from "vibestack/stories";
import type { DriveSlidesEditorProps } from "./DriveSlidesEditor.tsx";
import { sampleDriveSlideComments, sampleDriveSlideLayouts, sampleDriveSlides } from "./samples.ts";

export const meta: ComponentMeta<DriveSlidesEditorProps> = {
  args: {
    title: "Q4 Launch Review",
    slides: sampleDriveSlides,
    activeSlideIndex: 0,
    layouts: sampleDriveSlideLayouts,
    comments: sampleDriveSlideComments,
    commentDraft: "",
    notesOpen: false,
    presentMode: false,
    presentHudVisible: true,
    activeOverlay: null,
  },
};
