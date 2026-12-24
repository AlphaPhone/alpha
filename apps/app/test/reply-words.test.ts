// spec/app/assistant/reply.md, "A recognized tool block outside a fence becomes its card; inside a fence every line stays code"
import { describe, expect, it } from "vitest";
import { replyBlocks, withoutTurnTags, wordsOf } from "../src/assistant/words.ts";

const card = '[MAPSCARD]\n{"kind":"locate","intent":"place-near","prompt":"Where are you?","query":"coffee shops"}\n[/MAPSCARD]';
const share = "[CHOICE:maps-share id=maps-share-1]\nYes, share the location of Blue Bottle.=Share location\nNo, do not share it.=Don't share\n[/CHOICE]";
const form = '[FORM]\n{"id":"f","fields":[]}\n[/FORM]';

describe("a reply's words as the owner reads and hears them", () => {
  it("takes out Maps cards, share questions and forms, keeps each share question's answers, and leaves the owner's words as written", () => {
    expect(replyBlocks(`Here you go.\n${card}\nShare it?\n${share}\n${form}`)).toEqual({
      words: "Here you go.\nShare it?",
      choices: [{ id: "maps-share-1", options: [{ value: "Yes, share the location of Blue Bottle.", label: "Share location" }, { value: "No, do not share it.", label: "Don't share" }] }],
    });
    expect(wordsOf({ mine: true, text: `Mine ${card}` })).toBe(`Mine ${card}`);
  });

  // spec/app/assistant/chats.md, "A question of Alpha's is answered once, and again only when its answer could not be sent"
  it("offers only a unique Maps share question with two distinct labels and values", () => {
    for (const rows of [
      " =Share\nNo=Keep", "Yes=  \nNo=Keep", " Yes =Share\nyes=Keep", "Yes=Share place\nNo=Share   Place",
      "Yes=Share=Place\nNo=Keep", "Yes=Share\nNo=Keep\nLater=Maybe",
    ]) {
      expect(replyBlocks(`[CHOICE:maps-share id=q]\n${rows}\n[/CHOICE]`).choices).toEqual([]);
    }
    const other = share.replace("maps-share-1", "different");
    expect(replyBlocks(`${share}\n${other}\n${share}`).choices).toEqual(replyBlocks(other).choices);
    expect(replyBlocks(`${share}\n${share.replace("Don't share", "Share location")}`).choices).toEqual([]);
  });

  // spec/app/assistant/chats.md, "A question of Alpha's is answered once, and again only when its answer could not be sent"
  it("distinguishes the Inbox thread and draft for one item and waits for the complete reply", () => {
    const thread = "[CHOICE:inbox-thread-chat:42.a id=chat:42.a]\nreply=Reply\nlater=Later\narchive=Archive\n[/CHOICE]";
    const draft = "[CHOICE:inbox-draft-chat:42.a id=chat:42.a]\nsend=Send\narchive=Archive\n[/CHOICE]";
    const both = thread + "\n" + draft;
    expect(replyBlocks(both, true).choices).toEqual([]);
    expect(replyBlocks(both).choices.map(({ id, options }) => [id, options.length])).toEqual([
      ["inbox-thread-chat:42.a/chat:42.a", 3], ["inbox-draft-chat:42.a/chat:42.a", 2],
    ]);
    expect(replyBlocks(thread.replace("later=Later", "bad")).choices).toEqual([]);
    expect(replyBlocks(thread + "\n" + draft + "\n" + thread).choices).toEqual(replyBlocks(draft).choices);
  });

  it("holds back a block still being written, keeps a code fence and a malformed card as written", () => {
    expect(replyBlocks('Looking now.\n[MAPSCARD]\n{"kind":"loc', true).words).toBe("Looking now.");
    expect(replyBlocks("A.\n[MAPS", true).words).toBe("A.");
    expect(replyBlocks("Done.\n[CHOICE:maps-share id=x]\nYes=Share", false).words).toBe("Done.\n[CHOICE:maps-share id=x]\nYes=Share");
    expect(replyBlocks("[CHOICE:task id=t]\nok=OK\n[/CHOICE]").words).toBe("[CHOICE:task id=t]\nok=OK\n[/CHOICE]");
    expect(replyBlocks("```\n[FORM]x[/FORM]\n```").words).toBe("```\n[FORM]x[/FORM]\n```");
    expect(replyBlocks("One.\n\n\n\nTwo.\n\n```\na\n\n\nb\n```\n\n\nLast.").words).toBe("One.\n\nTwo.\n\n```\na\n\n\nb\n```\n\nLast.");
    expect(replyBlocks("[MAPSCARD]\nnot json\n[/MAPSCARD]").words).toBe("[MAPSCARD]\nnot json\n[/MAPSCARD]");
    const bracketText = "[BROWSERCARD]\nhttps://example.org/\n[/BROWSERCARD]";
    const interrupted = "[CHOICE id=q]\nA=Alpha\n```text\nB=Beta\n[/CHOICE]\n```";
    for (const text of [bracketText, "```\n" + bracketText + "\n```", interrupted]) {
      expect(replyBlocks(text)).toEqual({ words: text, choices: [] });
    }
  });

  it("takes out a tool call written as text outside a fence, holds back an unclosed one only while streaming, and keeps fenced lines exactly", () => {
    expect(replyBlocks("<function=get_weather>{}</function>\nIt is sunny today.").words).toBe("It is sunny today.");
    expect(replyBlocks("Open Maps <tool_call>\n<function=phone_use() {}</function>\n</tool_call>").words).toBe("Open Maps");
    expect(replyBlocks("Sure. <function=a>{}</function> Done. <function=b>{}</function>  ").words).toBe("Sure. Done.");
    expect(replyBlocks("```\nkept  \n<function=x>{}</function>\n```\nSee <tool_call>x</tool_call>  ").words).toBe("```\nkept  \n<function=x>{}</function>\n```\nSee");
    expect(replyBlocks("Looking.\n<tool_call>\n<function=search>{\"q\":", true).words).toBe("Looking.");
    expect(replyBlocks("Looking. <tool_c", true).words).toBe("Looking.");
    expect(replyBlocks("Use the <function=search> tag to look.").words).toBe("Use the <function=search> tag to look.");
    expect(replyBlocks("Try <function=x>\n```\n</function>\n```").words).toBe("Try <function=x>\n```\n</function>\n```");
    expect(replyBlocks("Write `<tool_call>x</tool_call>` to call it.").words).toBe("Write `<tool_call>x</tool_call>` to call it.");
    expect(wordsOf({ mine: false, text: "Hi <tool_call>x</tool_call>" })).toBe("Hi");
    expect(wordsOf({ mine: true, text: "Hi <tool_call>x</tool_call>" })).toBe("Hi <tool_call>x</tool_call>");
  });
});

describe("a reply's words without the agent's turn tag (spec/app/assistant/reply.md, \"The agent's turn tag is never drawn, copied, quoted, emailed or spoken, and a reply still being written holds back what may become one\")", () => {
  it("takes the exact tag out of prose, holds back one still being written, and never reads the owner's words", () => {
    expect([
      wordsOf({ mine: false, text: "It is [answer] Paris." }),
      replyBlocks("Paris <pro", true).words,
      replyBlocks("Paris [answer]", true).words,
      replyBlocks("Paris <pro").words,
      wordsOf({ mine: true, text: "<promise> [answer] mine" }),
    ]).toEqual(["It is Paris.", "Paris", "Paris", "Paris <pro", "<promise> [answer] mine"]);
  });

  it("keeps a type, a closing tag, another case, code and a link's words as written, whole and streamed", () => {
    const survives = ["useState<Answer>(null)", "Promise<Answer>", "```xml\n<answer>42</answer>\n```", "[answer](https://example.com)", "Run `[answer]` as written.", "Say [ANSWER] or </promise>."];
    for (const text of survives) {
      expect([withoutTurnTags(text), withoutTurnTags(text, true), replyBlocks(text).words]).toEqual([text, text, text]);
      for (let at = 1; at <= text.length; at++) expect(text.startsWith(replyBlocks(text.slice(0, at), true).words)).toBe(true);
    }
  });

  it("strips <think> blocks and bare </think> tags in prose, holds back unclosed <think> while streaming, and preserves code", () => {
    expect(replyBlocks("<think>internal plan</think>\n\nYou're welcome.").words).toBe("You're welcome.");
    expect(replyBlocks("<THINK>step 1\nstep 2</THINK>\nHello there.").words).toBe("Hello there.");
    expect(replyBlocks("Hi <think>hidden</think> there.").words).toBe("Hi there.");
    expect(replyBlocks("</think>\n\nYou're welcome.").words).toBe("You're welcome.");
    expect(replyBlocks("Sure. </think> Done.").words).toBe("Sure. Done.");
    expect(replyBlocks("Hello <think>still thinking", true).words).toBe("Hello");
    expect(replyBlocks("Hello <thi", true).words).toBe("Hello");
    expect(replyBlocks("Hello </thi", true).words).toBe("Hello");
    expect(replyBlocks("Hello <think> world", false).words).toBe("Hello world");
    expect(withoutTurnTags("<think>plan</think>\nHi")).toBe("Hi");
    expect(wordsOf({ mine: false, text: "</think>\nYou're welcome." }, true)).toBe("You're welcome.");
    const planned = "<think>plan\n```js\ncode\n```\nmore</think>The answer is 4.";
    expect([replyBlocks(planned).words, replyBlocks(planned, true).words]).toEqual(["The answer is 4.", "The answer is 4."]);
    const closedOnFence = "<think>plan\n```js\ncode\n```</think>\nThe answer is 4.";
    expect([replyBlocks(closedOnFence).words, replyBlocks(closedOnFence, true).words]).toEqual(["The answer is 4.", "The answer is 4."]);
    const unclosed = "Write <think> first\n```\n</think>\n```\nThen answer.";
    expect(replyBlocks(unclosed).words).toBe(unclosed.replace("<think> ", ""));
    const fenced = "```\n<think>code</think>\n</think>\n```";
    const inline = "Write `<think>x</think>` or `</think>` literally.";
    expect(replyBlocks(fenced).words).toBe(fenced);
    expect(replyBlocks(inline).words).toBe(inline);
    expect(wordsOf({ mine: true, text: "<think>mine</think>" })).toBe("<think>mine</think>");
  });
});

describe("a Maps card's search handed to Maps", () => {
  it("stays left until Maps takes it, is offered once at a time, and its watchers hear it left, offered, taken and dropped", async () => {
    const { dropHandedQuery, handToMaps, handedQuery, offerHandedQuery, watchHandoff } = await import("../src/maps/handoff.ts");
    let woken = 0;
    const stop = watchHandoff(() => { woken += 1; });
    handToMaps("coffee shops");
    let answer = (_taken: boolean) => {};
    const refusing = offerHandedQuery(() => new Promise((settle) => { answer = settle; }));
    const onItsWay = [handedQuery(), await offerHandedQuery(() => Promise.resolve(true))];
    answer(false);
    await refusing;
    const refused = handedQuery();
    await offerHandedQuery(() => Promise.resolve(true));
    const taken = handedQuery();
    handToMaps("tea");
    await offerHandedQuery(() => undefined);
    const unoffered = handedQuery();
    dropHandedQuery();
    expect([onItsWay, refused, taken, unoffered, handedQuery(), woken]).toEqual([[undefined, undefined], "coffee shops", undefined, "tea", undefined, 7]);
    stop();
  });

  it("derives a Maps search query for place, places, route, handoff and locate cards (spec/app/maps/index.md, \"A map card in the conversation opens its place on the phone's map once Maps is on screen, never over navigation\")", async () => {
    const { mapsCardQuery } = await import("../src/assistant/maps-cards.tsx");
    const place = { name: "Ferry Building", latitude: 37.7955, longitude: -122.3937, provider: "osm", providerPlaceId: "p1", formattedAddress: "1 Ferry Building, San Francisco, CA", categories: [] };
    const bare = { ...place, name: "Golden Gate Park", formattedAddress: "San Francisco, CA" };
    const origin = { ...place, name: "SFO", formattedAddress: "San Francisco, CA" };
    expect([
      mapsCardQuery({ kind: "place", place, attribution: "OSM" }),
      mapsCardQuery({ kind: "place", place: bare, attribution: "OSM" }),
      mapsCardQuery({ kind: "places", query: "ramen", places: [place], nextCursor: null, attribution: "OSM" }),
      mapsCardQuery({ kind: "route", origin, destination: bare, travelMode: "drive", distanceMeters: 1000, durationSeconds: 300, warnings: [], attribution: "OSM" }),
      mapsCardQuery({ kind: "handoff", handoffKind: "navigate", place: bare, geoUri: "geo:37.7955,-122.3937", appleMapsUri: "https://maps.apple.com/?ll=37.7955,-122.3937", webUri: "https://maps.example/p" }),
      mapsCardQuery({ kind: "locate", intent: "place-near", prompt: "Where?", query: "coffee shops" }),
      mapsCardQuery({ kind: "locate", intent: "route-origin", prompt: "Where?", destination: bare }),
    ]).toEqual([
      "1 Ferry Building, San Francisco, CA",
      "Golden Gate Park, San Francisco, CA",
      "ramen",
      "Golden Gate Park, San Francisco, CA",
      "Golden Gate Park, San Francisco, CA",
      "coffee shops",
      "Golden Gate Park, San Francisco, CA",
    ]);
  });
});
