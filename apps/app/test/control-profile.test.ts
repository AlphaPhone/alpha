import { expect, it } from "vitest";
import * as Profile from "../gen/app__control__profile.ts";

it('Preserves a manual edit in either slot through repeated restore (spec/app/control/profile.md, "Story: Enforce reversible profile invariants")', () => {
  const slots: Profile.SettingSlot[] = ["SlotOne", "SlotTwo"];
  for (const slot of slots) {
    const preview = Profile.step(Profile.initial, { type: "previewProfile" });
    expect(preview).toEqual(Profile.initial);
    const applied = Profile.step(preview, { type: "applyProfile", target1: "ValProfile", target2: "ValProfile" });
    expect(applied).toMatchObject({ live1: "ValProfile", live2: "ValProfile", receiptCount: 1 });
    const edited = Profile.step(applied, { type: "manualEdit", slot, nextVal: "ValManual" });
    const restored = Profile.step(edited, { type: "restoreProfile" });
    expect([restored.live1, restored.live2]).toEqual(slot === "SlotOne" ? ["ValManual", "ValBase"] : ["ValBase", "ValManual"]);
    expect(restored.phase).toBe("ProfileRestored");
    expect(Profile.step(restored, { type: "restoreProfile" })).toEqual(restored);
    expect(Profile.stepReversibleProfileInvariants(edited, "restoreProfile", restored)).toBe(true);
  }
});
