import { renderToStaticMarkup } from "react-dom/server";
import { afterEach, describe, expect, it } from "vitest";
import { mapsDirectionsIn } from "../src/assistant/maps-context.vibe";
import { setWebDevEnrollmentForTest } from "../src/assistant/media-review.vibe";
import { UntoldSteps } from "../src/assistant/ReplyFailure.tsx";
import { needsResidentAgent } from "../src/voice/voice.vibe";
import * as Shell from "../gen/app__shell.effect.vibe";

describe("action-and-dock-fixes regressions", () => {
  afterEach(() => {
    setWebDevEnrollmentForTest(undefined);
  });

  // spec/app/maps/index.md, "A map card in the conversation opens its place on the phone's map once Maps is on screen, never over navigation"
  it("extracts a Maps place selection when MAPS_PLACE is paired with VIEWS maps", () => {
    const place = {
      provider: "eliza-cloud",
      providerPlaceId: "sf-1",
      name: "San Francisco",
      formattedAddress: "San Francisco, CA, USA",
      coordinates: { latitude: 37.7749, longitude: -122.4194 },
    };
    const result = mapsDirectionsIn([
      { action: "MAPS_PLACE", data: { query: "San Francisco", count: 1, places: [place] } },
      { action: "VIEWS", data: { values: { navigationBinding: { viewId: "maps" } } } },
    ]);
    expect(result).toEqual({ kind: "select", place });
  });

  // spec/app/maps/index.md, "A map card in the conversation opens its place on the phone's map once Maps is on screen, never over navigation"
  it("does not extract MAPS_PLACE when VIEWS did not open Maps", () => {
    const place = {
      provider: "eliza-cloud",
      providerPlaceId: "sf-1",
      name: "San Francisco",
      coordinates: { latitude: 37.7749, longitude: -122.4194 },
    };
    expect(mapsDirectionsIn([{ action: "MAPS_PLACE", data: { query: "San Francisco", count: 1, places: [place] } }])).toBeUndefined();
  });

  // spec/app/assistant/reply.md, "Each step the agent marked untold draws Alpha's step notice under its reply, live and read again, and a reply with no text that marks one is answered, never declined"
  it("renders a user-facing notice instead of raw 'Propose device action did not complete'", () => {
    const html = renderToStaticMarkup(<UntoldSteps untold={["PROPOSE_DEVICE_ACTION", "BOOK_TABLE"]} />);
    expect(html).toContain("That device action did not complete");
    expect(html).not.toContain("Propose device action did not complete");
    expect(html).toContain("Book table did not complete");
  });

  // spec/app/shell/index.md, "Agent navigation shows an admitted app or Home without minimizing Ask Alpha"
  it("preserves Ask Alpha detent across agentShowView, agentShowInside, and agentGoHome", () => {
    const base: Shell.Shell = { ...Shell.initial, assistant: "Full" };
    const opened = Shell.agentShowView(base, "Maps");
    expect(opened.assistant).toBe("Full");
    expect(opened.trail).toEqual(["Maps"]);

    const inside = Shell.agentShowInside(opened, "Notes");
    expect(inside.assistant).toBe("Full");
    expect(inside.trail).toEqual(["Maps", "Notes"]);

    const home = Shell.agentGoHome(inside);
    expect(home.assistant).toBe("Full");
    expect(home.trail).toEqual([]);

    const sheetBase: Shell.Shell = { ...Shell.initial, assistant: "Sheet", trail: ["Maps"] };
    expect(Shell.canAgentShowView(sheetBase, "Maps")).toBe(false);
    expect(Shell.canAgentGoHome({ ...Shell.initial, assistant: "Sheet" })).toBe(false);
  });

  // spec/app/assistant/context.md, "A turn carries what the phone reads of itself as it is sent: the battery, the volumes, the appearance, the text size, the account signed in, Alpha's version and update, and the notifications Alpha collects"
  it("routes signed-in account, version, and notification queries to the resident agent so phoneStatus is included", () => {
    expect(needsResidentAgent("What account am I signed in with to alpha?")).toBe(true);
    expect(needsResidentAgent("Which account am I logged in with?")).toBe(true);
    expect(needsResidentAgent("What Alpha version am I running?")).toBe(true);
    expect(needsResidentAgent("Do I have any notifications?")).toBe(true);
    expect(needsResidentAgent("What is 2 plus 2?")).toBe(false);
  });
});
