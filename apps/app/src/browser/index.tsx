import { area } from "../runtime/ui.tsx";
import { Effect, Layer } from "effect";
import { Browser } from "./Browser.tsx";
import { reviewing } from "./agent.vibe";
import { browserAutofill } from "./autofill.vibe";
import { back, browser, browserSteps } from "./browser.vibe";
import { cancelHistory, library } from "./library.vibe";
import { cancelReading, reading } from "./reading.vibe";
import { cancelExternal, sharing } from "./share.vibe";
import { site } from "./site.vibe";
import { safariCopilot } from "./safariCopilot.vibe";

const backFromHistory = Effect.flatMap(cancelHistory(), (cancelled) => cancelled ? Effect.succeed(true) : back);
const backFromShare = Effect.flatMap(cancelExternal(), (cancelled) => cancelled ? Effect.succeed(true) : backFromHistory);

/** The Browser, at its view (areas.ts): its tabs, kept across restarts, and each tab's page in the phone's tab host. */
export default area(Layer.provideMerge(Layer.mergeAll(library, sharing, site, reviewing, reading, safariCopilot, browserSteps, browserAutofill), browser), Browser,
  { back: Effect.flatMap(cancelReading(), (cancelled) => cancelled ? Effect.succeed(true) : backFromShare) });
