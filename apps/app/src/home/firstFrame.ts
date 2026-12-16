// spec/app/home/index.md, "Story: Start Home"
import type { Place } from "../areas.ts";
import { externalStore } from "../runtime/store.ts";

const drawn = externalStore(false);
let fetching: ((place?: Place) => void) | undefined;

/**
 * Home's first complete frame: its tiles read and its day cards' first answer in, so nothing pushes the tiles after
 * it shows. Home tells it once; whatever waits for a finished Home reads it as an external store (the startup cover
 * holds Home until it is whole), and boot fetches the
 * screens' chunks once it is drawn, so an app's first open shows the app rather than an empty frame.
 */
export const homeFrame = {
  snapshot: drawn.snapshot,
  subscribe: drawn.subscribe,
  /** Home has drawn its first complete frame. @throws {never} */
  drawn(): void {
    if (!drawn.snapshot()) drawn.set(true);
  },
  /** Fetch the chunk of the screen at `place` now, such as on a press on its tile, or every screen's chunk without one. @throws {never} */
  want(place?: Place): void {
    fetching?.(place);
  },
  /**
   * How boot fetches chunks; the one boot that is running serves it, over a Home not drawn yet, or over the Home a hot
   * update keeps drawn (`kept`). @throws {never}
   */
  serve(fetch: (place?: Place) => void, kept: boolean): () => void {
    fetching = fetch;
    if (!kept && drawn.snapshot()) drawn.set(false);
    return () => {
      if (fetching === fetch) fetching = undefined;
    };
  },
};
