import type { AreaFlows, Citation } from "../flow.ts";

const built = (story: string, why: string) => ({ story: story as Citation, why });

export const release: AreaFlows = {
  area: "release",
  flows: [],
  unshown: [
    built('spec/release/index.md, "Story: Build a candidate"', "the release owner's build on a computer, with no signing authority and no page; the phone sees only the update it is offered (captured under update)"),
    built('spec/release/index.md, "Story: Sign a release"', "signing from a reviewed plan with Alpha's key, on the release owner's machine, with no page"),
    built('spec/release/index.md, "Story: Publish a release"', "voice qualification and publishing on the release owner's machine; the phone's side, an update offered, is captured under update"),
    built('spec/release/index.md, "Story: Read back a phone that updated itself"', "a readback over adb by the release owner, with no page"),
    built('spec/release/os.md, "Story: Enrol the image\'s updater"', "the AOSP image's updater configuration, built into the image, with no page"),
    built('spec/release/os.md, "Story: Update an image by hand"', "flashing an image update over a cable from a computer, with no page"),
    built('spec/release/os.md, "Story: Recover an image"', "restoring a factory or known-good image over a cable, with no page"),
    built('spec/release/os.md, "Story: Run the drills"', "recovery drills recorded by the release owner, with no page"),
    built('spec/release/os.md, "Story: Sign a preserving OS update"', "signing an image update on the release owner's machine, with no page"),
    built('spec/release/pilot.md, "Story: Update a pilot phone by cable"', "a cable update of a pilot phone from a computer, with no page"),
  ],
};
