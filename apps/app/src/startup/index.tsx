// spec/app/startup/index.md, "Story: Come up knowing where Alpha runs"; spec/app/startup/access.md, "Story: Walk through each access in order"; spec/app/startup/recovery.md, "Story: See that something went wrong, and get out of it"
import { Layer } from "effect";
import { type Resident, type Shown, area } from "../runtime/ui.tsx";
import { StartupOverlay } from "./Startup.tsx";

export { StartupJournalView } from "./Startup.tsx";
export { StartupDesk } from "./boot.vibe";
export {
  clearJournal,
  harvestExit,
  pruneJournal,
  recordFailure,
} from "./journal.vibe";
export {
  reportPageLost,
  reportUnbuildable,
  requestReload,
  requestSwitchHome,
} from "./recovery.vibe";

function Screen({ runtime }: Shown<Resident>) {
  return <StartupOverlay runtime={runtime} />;
}

/** Startup overlay area, mounted at `overlay` in areas.ts. */
export default area(Layer.empty, Screen);
