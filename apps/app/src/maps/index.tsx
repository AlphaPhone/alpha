// spec/app/maps/connection.md, "Soon after Alpha starts, the account and the coverage are read ahead, and an opening within ten minutes takes them"; spec/app/maps/index.md, "Back leaves one mode: navigation to its directions, directions to the place, the place to the search, the search to the map"; spec/app/maps/credits.md, "The credits panel opens from the badge or the information button of a drawn surface"
import { Effect } from "effect";
import { type ComponentProps, lazy, Suspense } from "react";
import { Machine } from "../../gen/app__maps.effect.vibe";
import { Machine as Credits } from "../../gen/app__maps__credits.effect.vibe";
import { area } from "../runtime/ui.tsx";
import type { Maps as MapsScreen } from "./Maps.tsx";
import { maps, readAhead } from "./maps.vibe";

const Drawn = lazy(() => import("./Maps.tsx").then(({ Maps: screen }) => ({ default: screen })));

/** Maps' screen, whose map code is read when it is first drawn, so that Alpha can start Maps' machines without it. */
function Maps(props: ComponentProps<typeof MapsScreen>) {
  return <Suspense fallback={null}><Drawn {...props} /></Suspense>;
}

/** Whether `sent` was taken. */
const taken = (sent: Effect.Effect<unknown, unknown>) => Effect.match(sent, { onFailure: () => false, onSuccess: () => true });

/** Back inside Maps: the credits panel while it is open, else one mode of the screen, while it has one to leave. */
const back = Effect.gen(function* () {
  const credits = yield* Credits;
  if (yield* taken(credits.send({ type: "closeInfo" }))) return true;
  const screen = yield* Machine;
  return yield* taken(screen.send({ type: "goBack" }));
});

/** Maps, at its view (areas.ts): its machines start in an idle moment after Alpha starts, to read ahead, and live until Alpha closes. */
export default area(maps, Maps, { back, warm: readAhead() });
