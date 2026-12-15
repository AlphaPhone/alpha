// @vitest-environment happy-dom
import { expect, it } from "vitest";
import { elizaOwner, mountCoreScreen, onScreen } from "./eliza/conversation.ts";

const resident = elizaOwner("core-screen-camera-capture");

it('Leaves a photo request on the Camera viewfinder to the turn that can capture it (spec/app/camera/agent.md, "Story: Take a photo for Alpha")', async () => {
  const mine = resident();
  const lease = crypto.randomUUID();
  const pressed: unknown[] = [];
  const core = await mountCoreScreen(mine, {
    isCurrent: (asked) => asked === lease,
    getNativeScreen: () => ({
      view: "camera", layer: "camera-photo", revision: 1, lease, actionable: [0, 1],
      controls: [{ role: "button", label: "Switch to front camera" }, { role: "button", label: "Timer: Off" }],
    }),
    performNativeScreenAction: (asked) => {
      pressed.push(asked);
      return { applied: true };
    },
  });
  try {
    const refusal = "[answer] I'm unable to take a photo right now — the camera capture action isn't available on this screen.";
    for (const [id, text] of [["photo", "Take a photo"], ["selfie", "Can you take a selfie please?"], ["rear", "Snap a picture with the back camera now."]] as const) {
      await mine.script({ kind: "text", parts: [refusal] }, text);
      core.turn(id, text);
      await onScreen(() => expect(core.replies.find((reply) => reply.id === id && reply.kind !== "preview"))
        .toMatchObject({ kind: "unavailable" }), 60_000);
    }
    expect(core.exchanges.filter(({ path }) => path.endsWith("/messages/stream"))).toEqual([]);
    expect(pressed).toEqual([]);

    const framing = "Can you describe a photo of the timer?";
    await mine.script({ kind: "text", parts: ["[answer] The timer is off."] }, framing);
    core.turn("framing", framing);
    await onScreen(() => expect(core.replies.find((reply) => reply.id === "framing" && reply.kind !== "preview"))
      .toMatchObject({ kind: "finished", text: "The timer is off." }), 60_000);
    const sent = core.exchanges.filter(({ path }) => path.endsWith("/messages/stream"));
    expect(sent.map(({ asked }) => asked.includes(framing))).toEqual([true]);
  } finally {
    core.unplug();
  }
}, 120_000);
