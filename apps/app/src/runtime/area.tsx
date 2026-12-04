import type { Machine as SignInMachine } from "../../gen/app__account__signIn.effect.vibe";
import type { StartupSignIn } from "../startup/signIn.vibe";
import type { Effect, Layer, ManagedRuntime } from "effect";
import { type ComponentType, type ReactElement, type ReactNode, useSyncExternalStore } from "react";
import type { Place } from "../areas.ts";
import type { MediaHandoff } from "../assistant/attachments.vibe";
import type { CalendarReviews } from "../calendar/reviews.vibe";
import type { ScanExports } from "../files/scanEntry.vibe";
import type { InboxCardEntry } from "../home/cards.vibe";
import type { AgentPages, BrowserDownloadsHandoff, InboxBrowserLinks } from "../platform/index.vibe";
import type { Platform } from "../platform/index.vibe";
import type { resident } from "../resident.vibe";
import type { Whole } from "./reactor.vibe";

/** What the root runtime gives every area: the platform and the resident machines. */
export type Resident = Platform | MediaHandoff | AgentPages | BrowserDownloadsHandoff | InboxBrowserLinks | InboxCardEntry | ScanExports | CalendarReviews | SignInMachine | StartupSignIn | Layer.Success<ReturnType<typeof resident>>;

/** Alpha as boot.tsx opened it. */
export interface Alpha {
  /** The root runtime: the platform and every resident machine, from launch to exit. */
  readonly requiresSignIn: boolean;
  readonly runtime: ManagedRuntime.ManagedRuntime<Resident, unknown>;
  /** A runtime of an area's own machines over the root's, made once and kept until Alpha is disposed. */
  over<I, E>(layer: Layer.Layer<I, E, Resident | NoInfer<I> | Whole>): ManagedRuntime.ManagedRuntime<I | Resident, unknown>;
  /** The screens mounted at `place` (areas.ts), each loaded the first time it is drawn: what a screen draws where it offers other areas a place. */
  slot(place: Place): ReactNode;
  /** Back, from the header as from the phone: the shell's layers first, then the screen showing, then the app on top. */
  back(): Promise<unknown>;
  /** While the screen at `place` (or an active `"ui-layer"`) shows, ask `took` for each Back: whether it went back a step of its own. */
  taking(place: Place | "ui-layer", took: () => Promise<boolean>): void;
  dispose(): Promise<void>;
}

/** What a screen is given: the runtime of its machines, and Alpha, for the places it offers. */
export interface Shown<R> {
  runtime: ManagedRuntime.ManagedRuntime<R, unknown>;
  alpha: Alpha;
}

/** What `src/<area>/index.tsx` exports by default, and what each further screen of an area exports. */
export interface Area {
  /**
   * The screen at `place` over the area's runtime, which is made here, when the screen is first loaded, and never
   * during a render. A screen is a component of its module drawn with props, so the screen a hot update opens over new
   * runtimes is the same component and keeps what it holds.
   */
  open(alpha: Alpha, place: Place): ReactElement;
  /** Starts the area's machines before its screen is first drawn, for an area that reads ahead what its first opening needs. */
  warm?(alpha: Alpha): void;
}

/**
 * An area's screen and the machines only it needs, which live from the screen's first load until Alpha closes and
 * may follow or tell the resident ones. The screen's `runtime` prop names the machines it reads: where `layer` and
 * the resident machines do not provide each of them, this does not compile. `back` is the screen's own step back,
 * such as from a thread to its list: it says whether it took one. With `warm`, Alpha starts the machines once the
 * area's code is read in an idle moment, before the screen is first drawn.
 */
export function area<I, E>(layer: Layer.Layer<I, E, Resident | NoInfer<I> | Whole>, Screen: ComponentType<Shown<NoInfer<I> | Resident>>, options: { back?: Effect.Effect<boolean, never, NoInfer<I> | Resident>; warm?: Effect.Effect<void, never, NoInfer<I> | Resident> } = {}) {
  const opened = new WeakMap<Alpha, ManagedRuntime.ManagedRuntime<I | Resident, unknown>>();
  function runtime(alpha: Alpha) {
    const known = opened.get(alpha);
    if (known) return known;
    const made = alpha.over(layer);
    opened.set(alpha, made);
    return made;
  }
  const { warm } = options;
  return {
    runtime,
    ...(warm ? { warm: (alpha: Alpha) => void runtime(alpha).runPromiseExit(warm) } : {}),
    open(alpha: Alpha, place: Place): ReactElement {
      const shown = runtime(alpha);
      const { back } = options;
      if (back) alpha.taking(place, () => shown.runPromise(back));
      return <Screen runtime={shown} alpha={alpha} />;
    },
  };
}

/** What a screen opened on its first draw shows: nothing yet, the screen once its runtime is built, or why it could not be opened. */
export interface Opened {
  readonly screen?: ReactElement;
  readonly failed?: { cause: unknown };
}

/** A screen opened the first time it is drawn, as boot.tsx keeps it: what `Later` draws, and whether it has been opened. */
export interface Opening {
  readonly subscribe: (listener: () => void) => () => void;
  readonly shown: () => Opened;
  /** Opens the screen now, as a hot update does for each screen the page it replaces had opened: done once its runtime is built. */
  readonly open: () => Promise<void>;
  readonly opened: () => boolean;
}

/** The screen `opening` holds, once it is opened; a screen that cannot be opened throws to its Contained. */
export function Later({ opening }: { opening: Opening }) {
  const shown = useSyncExternalStore(opening.subscribe, opening.shown, opening.shown);
  if (shown.failed) throw shown.failed.cause;
  return shown.screen ?? null;
}
