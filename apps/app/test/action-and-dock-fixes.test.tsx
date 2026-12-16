import { renderToStaticMarkup } from "react-dom/server";
import { afterEach, describe, expect, it } from "vitest";
import { mapsDirectionsIn } from "../src/assistant/maps-context.vibe";
import { setWebDevEnrollmentForTest } from "../src/assistant/media-review.vibe";
import { UntoldSteps } from "../src/assistant/ReplyFailure.tsx";
import * as Shell from "../gen/app__shell.effect.vibe";

describe("action-and-dock-fixes regressions", () => {
  afterEach(() => {
    setWebDevEnrollmentForTest(undefined);
  });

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

  it("does not extract MAPS_PLACE when VIEWS did not open Maps", () => {
    const place = {
      provider: "eliza-cloud",
      providerPlaceId: "sf-1",
      name: "San Francisco",
      coordinates: { latitude: 37.7749, longitude: -122.4194 },
    };
    expect(mapsDirectionsIn([{ action: "MAPS_PLACE", data: { query: "San Francisco", count: 1, places: [place] } }])).toBeUndefined();
  });

  it("renders a user-facing notice instead of raw 'Propose device action did not complete'", () => {
    const html = renderToStaticMarkup(<UntoldSteps untold={["PROPOSE_DEVICE_ACTION", "BOOK_TABLE"]} />);
    expect(html).toContain("That device action did not complete");
    expect(html).not.toContain("Propose device action did not complete");
    expect(html).toContain("Book table did not complete");
  });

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
});
