// @vitest-environment happy-dom
// spec/app/slack/index.md, "Story: Connect a Slack workspace from my phone"; spec/app/slack/index.md, "Story: See what changed in Slack while it is open"
import { afterEach, describe, expect, it, vi } from "vitest";
import {
  formatSlackText,
  formatSlackTitle,
  slackReactionCode,
  slackReactionGlyph,
  slackReactionLabel,
} from "../src/slack/format.ts";
import { button, choose, closeAll, fill, later, only, open, press, shownText, underAct } from "./alpha.tsx";
import { slackScene } from "./fakes/messaging.ts";
import { scene } from "./fakes/scene.ts";

underAct();
afterEach(async () => {
  try { await closeAll(); } finally { vi.unstubAllEnvs(); }
});

describe('Slack formatting and UI polish (spec/app/slack/index.md, "Story: Connect a Slack workspace from my phone"; spec/app/slack/index.md, "Story: See what changed in Slack while it is open")', () => {
  it("formats Slack mrkdwn links, channels, mentions, broadcasts, mailto, and HTML entities without double-unescaping", () => {
    const people = new Map([["U2", "Ben Ito"]]);
    expect(
      formatSlackText(
        "Check <https://alpha.phone/docs|Alpha docs> &amp; <https://example.org> in <#C1|design> with <@U1|ana>, <@U2>, <!here>, <!channel>, <!everyone>, <!subteam^S1|@eng>, <mailto:team@alpha.phone|team@alpha.phone> &lt;raw&gt; &amp;lt;literal&amp;gt;",
        people,
      ),
    ).toBe(
      "Check Alpha docs (https://alpha.phone/docs) & https://example.org in #design with @ana, @Ben Ito, @here, @channel, @everyone, @eng, team@alpha.phone <raw> &lt;literal&gt;",
    );
    expect(formatSlackText("<https://alpha.phone|https://alpha.phone/> and <!date^1700000000^{date_short}|Nov 14>")).toBe(
      "https://alpha.phone and Nov 14",
    );
    expect(formatSlackText("&lt;https://not-a-slack-token.example&gt;")).toBe("<https://not-a-slack-token.example>");
  });

  it("maps Slack reaction shortcodes and skin-tone suffixes to Unicode emoji glyphs and clean labels", () => {
    expect(slackReactionGlyph("white_check_mark")).toBe("✅");
    expect(slackReactionGlyph("tada")).toBe("🎉");
    expect(slackReactionGlyph("rocket")).toBe("🚀");
    expect(slackReactionGlyph("+1::skin-tone-3")).toBe("👍🏼");
    expect(slackReactionGlyph("clap::skin-tone-5")).toBe("👏🏾");
    expect(slackReactionGlyph("party_blob")).toBe(":party_blob:");
    expect(slackReactionLabel("+1::skin-tone-3")).toBe("thumbs up");
    expect(slackReactionLabel("white_check_mark")).toBe("white check mark");
    expect(slackReactionCode("🔥")).toBe("fire");
    expect(slackReactionCode("white_check_mark")).toBe("white_check_mark");
    expect(
      formatSlackTitle({
        id: "G1", kind: "group", name: "mpdm-ana--ben--cora-1", title: "mpdm-ana--ben--cora-1",
        latestTs: "", lastRead: "", counted: true, unread: 0, unreadAtLeast: false, mentions: 0, threadReplies: 0, muted: false,
      }),
    ).toBe("ana, ben, cora");
  });

  it("renders decoded Slack mrkdwn links, emoji reaction chips toggling exact shortcodes, and landmark-clean chrome", async () => {
    const world = { ...scene(), phone: true, slack: slackScene() };
    const accountId = world.slack.joins.accountId;
    world.slack.accounts = [world.slack.joins];
    world.slack.conversations.set(accountId, [
      {
        id: "C1", kind: "channel", name: "design", title: "#design", latestTs: "1700000002.000100", lastRead: "1700000001.000100",
        counted: true, unread: 1, unreadAtLeast: false, mentions: 1, threadReplies: 2, muted: false,
      },
    ]);
    world.slack.messages.set(`${accountId}/C1`, [
      {
        ts: "1700000002.000100",
        user: "U2",
        userName: "Ana Lima",
        text: "See <https://alpha.phone/specs|Specs> &amp; ping <!here> in <#C1|design>",
        replyCount: 0,
        reactions: [
          { name: "white_check_mark", count: 2, mine: false },
          { name: "+1::skin-tone-3", count: 1, mine: true },
          { name: "party_blob", count: 1, mine: false },
        ],
        edited: false,
        own: false,
      },
    ]);
    world.slack.users.set(accountId, []);

    vi.stubEnv("VITE_ALPHA_SURFACE", "app");
    vi.stubEnv("VITE_ALPHA_VIEW", "Slack");
    const { alpha } = await open(world, only("view:Slack"));
    await vi.waitFor(() => expect(shownText()).toContain("#design"));
    expect(shownText()).toContain("2 thread replies");
    expect(document.querySelectorAll("main").length).toBeLessThanOrEqual(1);

    await fill("Search Slack", "zzzz-nomatch");
    await later(alpha, 500);
    await vi.waitFor(() => expect(shownText()).toContain("No results"));
    await press("Clear search");
    await vi.waitFor(() => expect(shownText()).toContain("#design"));

    await choose("Slack options", "New message");
    await vi.waitFor(() => expect(shownText()).toContain("Search your workspace"));
    await press("Close new message");

    await press(/#design/);
    await vi.waitFor(() => expect(shownText()).toContain("Specs (https://alpha.phone/specs) & ping @here in #design"));
    expect(document.querySelectorAll("main").length).toBeLessThanOrEqual(1);
    expect(document.querySelector('[role="region"][aria-label="#design messages"]')).not.toBeNull();
    expect(document.querySelector('[role="log"][aria-label="Slack messages"]')).not.toBeNull();

    const specLink = document.querySelector<HTMLAnchorElement>('a[href="https://alpha.phone/specs"]');
    expect(specLink).not.toBeNull();
    expect(specLink?.getAttribute("rel")).toBe("noopener noreferrer");

    const checkChip = button("white check mark, 2");
    const tonedChip = button("thumbs up, 1");
    const customChip = button("party blob, 1");
    expect(checkChip?.textContent).toContain("✅");
    expect(tonedChip?.textContent).toContain("👍🏼");
    expect(customChip?.textContent).toContain(":party_blob:");

    await press("white check mark, 2");
    await vi.waitFor(() => {
      const reactions = world.slack.messages.get(`${accountId}/C1`)?.[0]?.reactions ?? [];
      expect(reactions.find((r) => r.name === "white_check_mark")?.mine).toBe(true);
    });

    await press("thumbs up, 1");
    await vi.waitFor(() => {
      const reactions = world.slack.messages.get(`${accountId}/C1`)?.[0]?.reactions ?? [];
      expect(reactions.some((r) => r.name === "+1::skin-tone-3")).toBe(false);
    });
  });
});
