// spec/app/home/tiles.md, "What was saved comes back as it was saved, an empty Home included; with no record Home shows its defaults"
import { Effect } from "effect";
import { expect, it } from "vitest";
import { homeOrder } from "../gen/app__home__tiles.effect.vibe";
import { parsedTiles, savedKey, written } from "../src/home/saved.vibe";

it("Adds Alpha's apps that came after an older Home record once, beside their neighbours in Home order, and keeps the owner's explicit tiles", async () => {
  const legacy = (keys: readonly string[], version: 1 | 2 = 1) => Effect.runPromise(parsedTiles((key) =>
    Effect.succeed(key === "alpha.launcher.favorites.v1" ? JSON.stringify({ version, keys }) : undefined)));

  const supplemental = await legacy(["alpha:settings", "com.example.reader", "alpha:notes"]);
  expect(supplemental.found).toBe("Saved");
  expect(supplemental.tiles).toEqual([
    { tag: "Own", view: "Settings" },
    { tag: "Installed", app: "com.example.reader" },
    { tag: "Own", view: "Notes" },
    ...["Phone", "Messages", "Inbox", "Telegram", "Slack", "Calendar", "Clock", "Reminders", "Browser", "Camera", "Photos", "Maps", "Contacts", "Files", "Workflows", "Wallet"]
      .map((view) => ({ tag: "Own", view })),
  ]);

  const selected = await legacy(["alpha:wallet", "alpha:clock", "alpha:reminders", "alpha:telegram", "alpha:slack", "alpha:notes"]);
  expect(selected.tiles.slice(0, 6)).toEqual([
    { tag: "Own", view: "Wallet" },
    { tag: "Own", view: "Clock" },
    { tag: "Own", view: "Reminders" },
    { tag: "Own", view: "Telegram" },
    { tag: "Own", view: "Slack" },
    { tag: "Own", view: "Notes" },
  ]);
  expect(selected.tiles.filter((tile) => tile.tag === "Own" && tile.view === "Wallet")).toHaveLength(1);

  const sunday = await legacy(["alpha:files", "alpha:inventory", "alpha:automations"]);
  expect(sunday.tiles.slice(0, 3)).toEqual([{ tag: "Own", view: "Files" }, { tag: "Own", view: "Wallet" }, { tag: "Own", view: "Workflows" }]);

  const own = (...views: string[]) => views.map((view) => ({ tag: "Own", view }));
  const upgradedTiles = own("Inbox", "Telegram", "Slack", "Calendar", "Clock", "Reminders", "Notes", "Wallet");

  const earlierDefaults = await Effect.runPromise(parsedTiles((key) => Effect.succeed(key === "alpha.launcher.favorites.v1"
    ? JSON.stringify({
      version: 2,
      defaultPolicy: "alpha-apps",
      keys: ["phone", "messages", "inbox", "calendar", "browser", "camera", "photos", "maps", "notes", "contacts", "files", "automations", "settings"].map((app) => `alpha:${app}`),
    })
    : undefined)));
  expect(earlierDefaults).toEqual({ found: "Saved", tiles: own(...homeOrder) });

  const legacyV2 = await legacy(["alpha:inbox", "alpha:calendar", "alpha:notes"], 2);
  expect(legacyV2).toEqual({ found: "Saved", tiles: upgradedTiles });

  const saved = (raw: string) => Effect.runPromise(parsedTiles((key) => Effect.succeed(key === savedKey ? raw : undefined)));

  const preClockV1 = await saved(JSON.stringify({
    version: 1,
    tiles: [{ tag: "Own", view: "Inbox" }, { tag: "Own", view: "Calendar" }, { tag: "Own", view: "Notes" }],
  }));
  expect(preClockV1).toEqual({ found: "Saved", tiles: upgradedTiles });

  const noCalendarV1 = await saved(JSON.stringify({
    version: 1,
    tiles: [{ tag: "Own", view: "Notes" }, { tag: "Own", view: "Files" }],
  }));
  expect(noCalendarV1).toEqual({
    found: "Saved",
    tiles: own("Notes", "Files", "Wallet", "Telegram", "Slack", "Clock", "Reminders"),
  });

  const beforeMessagingV2 = await saved(JSON.stringify({ version: 2, tiles: own("Inbox", "Calendar", "Notes") }));
  expect(beforeMessagingV2).toEqual({ found: "Saved", tiles: own("Inbox", "Telegram", "Slack", "Calendar", "Notes", "Wallet") });

  const explicit = await saved(written(own("Notes")));
  expect(explicit).toEqual({ found: "Saved", tiles: own("Notes") });

  const empty = await saved(written([]));
  expect(empty).toEqual({ found: "Saved", tiles: [] });

  const dupV1 = await saved(JSON.stringify({
    version: 1,
    tiles: [{ tag: "Own", view: "Notes" }, { tag: "Own", view: "Notes" }],
  }));
  expect(dupV1).toEqual({
    found: "Saved",
    tiles: [{ tag: "Own", view: "Notes" }, { tag: "Own", view: "Notes" }],
  });
});
