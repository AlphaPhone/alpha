// spec/app/home/tiles.md, "What was saved comes back as it was saved, an empty Home included; with no record Home shows its defaults"
import { Effect } from "effect";
import { expect, it } from "vitest";
import { parsedTiles, savedKey, written } from "../src/home/saved.vibe";

it("Preserves the owner's tile selection when reading a stored launcher favorites record", async () => {
  const favorites = (keys: readonly string[], version: 1 | 2 = 1, defaultPolicy?: "alpha-apps") => Effect.runPromise(parsedTiles((key) =>
    Effect.succeed(key === "alpha.launcher.favorites.v1" ? JSON.stringify({ version, keys, defaultPolicy }) : undefined)));

  const supplemental = await favorites(["alpha:settings", "com.example.reader", "alpha:notes"]);
  expect(supplemental.found).toBe("Saved");
  expect(supplemental.tiles).toEqual([
    { tag: "Own", view: "Settings" },
    { tag: "Installed", app: "com.example.reader" },
    { tag: "Own", view: "Notes" },
    ...["Phone", "Messages", "Inbox", "Telegram", "Slack", "Signal", "Calendar", "Clock", "Reminders", "Browser", "Camera", "Photos", "Maps", "Files", "Drive", "Workflows"]
      .map((view) => ({ tag: "Own", view })),
  ]);

  const pixel = await favorites("phone messages inbox calendar browser camera photos maps notes contacts files automations settings"
    .split(" ").map((app) => `alpha:${app}`), 2, "alpha-apps");
  expect(pixel).toEqual({
    found: "Saved",
    tiles: ["Phone", "Messages", "Inbox", "Telegram", "Slack", "Signal", "Calendar", "Clock", "Reminders", "Browser", "Camera", "Photos", "Maps", "Notes", "Files", "Drive", "Workflows", "Settings"]
      .map((view) => ({ tag: "Own", view })),
  });

  const selected = await favorites(["alpha:wallet", "alpha:clock", "alpha:reminders", "alpha:telegram", "alpha:slack", "alpha:notes"]);
  expect(selected.tiles.slice(0, 6)).toEqual([
    { tag: "Own", view: "Wallet" },
    { tag: "Own", view: "Clock" },
    { tag: "Own", view: "Reminders" },
    { tag: "Own", view: "Telegram" },
    { tag: "Own", view: "Slack" },
    { tag: "Own", view: "Notes" },
  ]);
  expect(selected.tiles.filter((tile) => tile.tag === "Own" && tile.view === "Wallet")).toHaveLength(1);

  const aliases = await favorites(["alpha:files", "alpha:inventory", "alpha:automations"]);
  expect(aliases.tiles.slice(0, 3)).toEqual([{ tag: "Own", view: "Files" }, { tag: "Own", view: "Wallet" }, { tag: "Own", view: "Workflows" }]);

  const own = (...views: string[]) => views.map((view) => ({ tag: "Own", view }));
  const expandedTiles = own("Inbox", "Calendar", "Clock", "Reminders", "Notes");

  const storedV2 = await favorites(["alpha:inbox", "alpha:calendar", "alpha:notes"], 2);
  expect(storedV2).toEqual({ found: "Saved", tiles: expandedTiles });

  const customizedV2 = await favorites(["alpha:settings", "alpha:notes", "alpha:clock", "alpha:reminders"], 2, "alpha-apps");
  expect(customizedV2).toEqual({ found: "Saved", tiles: own("Settings", "Notes", "Clock", "Reminders") });

  const saved = (raw: string) => Effect.runPromise(parsedTiles((key) => Effect.succeed(key === savedKey ? raw : undefined)));

  const preClockV1 = await saved(JSON.stringify({
    version: 1,
    tiles: [{ tag: "Own", view: "Inbox" }, { tag: "Own", view: "Calendar" }, { tag: "Own", view: "Notes" }],
  }));
  expect(preClockV1).toEqual({ found: "Saved", tiles: expandedTiles });

  const noCalendarV1 = await saved(JSON.stringify({
    version: 1,
    tiles: [{ tag: "Own", view: "Notes" }, { tag: "Own", view: "Files" }],
  }));
  expect(noCalendarV1).toEqual({
    found: "Saved",
    tiles: own("Notes", "Files", "Clock", "Reminders"),
  });

  for (const version of [2, 3]) {
    for (const tiles of [own("Inbox", "Calendar", "Reminders", "Workflows", "Settings"), own("Wallet", "Inbox", "Settings"), []]) {
      expect(await saved(JSON.stringify({ version, tiles }))).toEqual({ found: "Saved", tiles });
    }
  }

  const explicit = await saved(written([{ tag: "Own", view: "Notes" }]));
  expect(explicit).toEqual({ found: "Saved", tiles: own("Notes") });

  const duplicates = own("Notes", "Notes");
  for (const version of [1, 2]) {
    expect(await saved(JSON.stringify({ version, tiles: duplicates }))).toEqual({ found: "Saved", tiles: duplicates });
  }
});
