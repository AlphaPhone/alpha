import type { Locator, Page } from "playwright";
import type { AreaFlows, Capture } from "../flow.ts";

const desktop = { width: 1440, height: 900 } as const;

/** The demo's shots every `every` milliseconds until `until`, named by the time it has played. */
async function played({ page, shot }: Capture, every: number, until: number) {
  await page.locator("#root").waitFor();
  for (let at = 0; at <= until; at += every) {
    await shot(`the demo at ${String(Math.floor(at / 60_000))}:${String(Math.floor((at % 60_000) / 1000)).padStart(2, "0")}`);
    await page.waitForTimeout(every);
  }
}

/** A part of the phone that shows only on one beat or from it, how long its own motion and that of what holds it has played before its shot, in milliseconds, and what the shot shows. */
type Beat = readonly [(phone: Locator) => Locator, number, string];

/** The phone while it plays `scene`, or `part` of it. */
const inScene = (scene: string, part?: string) => (phone: Locator) => phone.page().locator(`[data-scene="${scene}"]${part === undefined ? "" : ` ${part}`}`);
/** Words on the phone. */
const said = (text: string) => (phone: Locator) => phone.getByText(text);

/** Every beat of the nine scenes, in the order they play, each shot while it is on the phone. */
const beats: readonly Beat[] = [
  [inScene("Home"), 300, "Home at rest"],
  [inScene("Home", "[data-touch]"), 280, "Home: a touch lands on the Ask Alpha bar"],
  [inScene("Home", "[data-draft]"), 900, "Home: What's on today? typed in the bar"],
  [inScene("Day", "[data-sheet=open]"), 350, "Day: the conversation opens over Home with the question"],
  [said("Checking your calendar"), 300, "Day: checking your calendar"],
  [said("Design review"), 700, "Day: two things this afternoon"],
  [inScene("Coffee", "[data-draft]"), 900, "Coffee: Coffee near lunch? asked in the bar"],
  [said("Looking near Guerrero St"), 300, "Coffee: looking near Guerrero St"],
  [said("Second Sun"), 500, "Coffee: three places within a five-minute walk"],
  [inScene("Coffee", "[data-touch]"), 280, "Coffee: a touch lands on Fog & Filter"],
  [inScene("Maps"), 450, "Maps opens on Fog & Filter, its three places marked"],
  [said("Open until 6"), 900, "Maps: the place's card"],
  [inScene("Maps", "[data-touch]"), 280, "Maps: a touch lands on the bar"],
  [inScene("Maps", "[data-draft]"), 900, "Maps: Show me their menu typed in the bar"],
  [said("Opening their menu"), 300, "Maps: opening their menu"],
  [inScene("Menu"), 350, "Browser: the menu's page loading"],
  [said("Opened their menu"), 900, "Browser: the menu, Opened their menu in the bar"],
  [inScene("Apps"), 600, "Apps: back on Home"],
  [inScene("Apps", "[data-touch]"), 280, "Apps: a touch lands on the Inbox"],
  [inScene("Inbox"), 700, "Inbox: the mail"],
  [inScene("Inbox", "[data-touch]"), 280, "Inbox: a touch lands on the bar"],
  [inScene("Inbox", "[data-draft]"), 900, "Inbox: What needs me? asked in the bar"],
  [said("Reading your inbox"), 300, "Mail: reading your inbox"],
  [said("Draft replies"), 600, "Mail: three need you, Draft replies offered"],
  [inScene("Mail", "[data-touch]"), 280, "Mail: a touch lands on Draft replies"],
  [said("Drafting three replies"), 300, "Mail: drafting three replies"],
  [said("Both changes work for me"), 900, "Mail: the first reply, Cancel or Send"],
  [inScene("Mail", "[data-touch]"), 280, "Mail: a touch lands on Send"],
  [inScene("Mail", "[data-sent]"), 600, "Mail: the reply sent"],
  [inScene("Note", "[data-touch]"), 200, "Note: the conversation closed, a touch on the microphone"],
  [said("Listening"), 300, "Note: Listening opens"],
  [said("is 4417."), 400, "Note: the note heard"],
  [said("Saved to Notes"), 900, "Note: Studio gate code, saved to Notes"],
  [inScene("Home"), 500, "Home again: the demo plays over"],
];

/** The page's clock stopped a moment ahead of where it stands, tried again when the page's time passes that moment before it is reached. */
async function stopped(page: Page, tries = 5): Promise<void> {
  const stopping = page.clock.pauseAt((await page.evaluate(() => Date.now())) + 40);
  if (tries > 1) await stopping.catch(() => stopped(page, tries - 1));
  else await stopping;
}

/** The demo from the page's opening, one shot on each beat as it plays, with its time and its motion held still while the shot is taken. */
async function onEachBeat({ page, shot }: Capture) {
  await page.clock.install();
  await page.reload();
  const motion = await page.context().newCDPSession(page);
  await motion.send("Animation.enable");
  const phone = page.locator("[role=img][data-scene]");
  for (const [part, after, label] of beats) {
    await part(phone).first().waitFor({ timeout: 60_000 });
    const shown = await part(phone).first().elementHandle({ timeout: 60_000 });
    await page.waitForFunction(([element, played]) => {
      const motions = element === null ? [] : element.getAnimations({ subtree: true });
      for (let above = element?.parentElement; above && !above.matches("[role=img]"); above = above.parentElement) motions.push(...above.getAnimations());
      return motions.every((motion) => motion.playState !== "running" || Number(motion.currentTime ?? 0) >= played);
    }, [shown, after] as const);
    await motion.send("Animation.setPlaybackRate", { playbackRate: 0 });
    await stopped(page);
    await shot(label);
    await page.clock.resume();
    await motion.send("Animation.setPlaybackRate", { playbackRate: 1 });
  }
}

export const site: AreaFlows = {
  area: "site",
  flows: [
    {
      id: "demo-desktop",
      title: "alphaphone.dev: the demo plays through",
      page: "site",
      viewport: desktop,
      stories: ['spec/site/index.md, "Story: Walk through what Alpha does"'],
      run: onEachBeat,
    },
    {
      id: "demo-phone",
      title: "alphaphone.dev on a phone",
      page: "site",
      stories: ['spec/site/index.md, "Story: Walk through what Alpha does"'],
      run: (capture) => played(capture, 12_000, 48_000),
    },
    {
      id: "demo-reduced-motion",
      title: "alphaphone.dev with less motion",
      page: "site",
      viewport: desktop,
      stories: ['spec/site/index.md, "Story: Walk through what Alpha does"'],
      async run(capture) {
        await capture.page.emulateMedia({ reducedMotion: "reduce" });
        await capture.page.reload();
        await played(capture, 15_000, 45_000);
      },
    },
    {
      id: "policies",
      title: "Alpha Cloud's Terms and Privacy Policy",
      page: "site",
      stories: ['spec/site/index.md, "Story: Read Alpha Cloud\'s policies"'],
      async run({ page, shot }) {
        for (const [where, name] of [["/terms", "Terms of Service"], ["/privacy", "Privacy Policy"]] as const) {
          await page.goto(new URL(where, page.url()).href);
          await shot(`${name}, top`);
          await page.mouse.wheel(0, 1600);
          await shot(`${name}, further down`);
          await page.keyboard.press("End");
          await shot(`${name}, the end`);
        }
        await page.setViewportSize(desktop);
        await page.goto(new URL("/privacy", page.url()).href);
        await shot("Privacy Policy on a wide screen");
      },
    },
  ],
};
