import type { DeviceNavigationOperation } from "@elizaos/plugin-maps-client";
import { Context, Effect, Layer, Stream, SubscriptionRef } from "effect";
import { type ReactElement, Suspense } from "react";
import { type ChatPhotoRequest, MediaHandoff } from "./assistant/handoff.vibe";
import { executeMedia } from "./assistant/media-executors.ts";
import { FileContext } from "./assistant/file-context.vibe";
import { MapsContext } from "./assistant/maps-context.vibe";
import { Machine as Shell, showing } from "../gen/app__shell.effect.vibe";
import type { View } from "../gen/app__shell.ts";
import { Machine as Layers, pageInert } from "../gen/app__shell__layers.effect.vibe";
import { ready } from "../gen/app__shell.react.ts";
import { Machine as Page } from "../gen/app__update__page.effect.vibe";
import { dialogShown, editorsMounted } from "../gen/app__update__page.ts";
import { MediaExecutors } from "./assistant/executors.vibe";
import { type Mount, type Place, mounts as every } from "./areas.ts";
import { createAsked } from "./calendar/asked.ts";
import { CalendarReviews } from "./calendar/reviews.vibe";
import { AccountSections } from "./account/sections.vibe";
import { FilesPlaces } from "./files/places.vibe";
import { PhotosTabs } from "./photos/places.vibe";
import { BrowserLibrary } from "./browser/places.vibe";
import { ScanExports } from "./files/scanEntry.vibe";
import { InboxCardEntry } from "./home/cards.vibe";
import { homeFrame } from "./home/firstFrame.ts";
import { AgentPages, BrowserDownloadsHandoff, InboxBrowserLinks } from "./platform/browser.vibe";
import { launchSiblingApp, openAlphaOverlay, openAppViaOverlay } from "./platform/contextBridge.vibe";
import { Device } from "./platform/device.vibe";
import type { Platform } from "./platform/platform.vibe";
import { usesSheetCommerce } from "./account/account.vibe";
import { resident } from "./resident.vibe";
import { type Alpha, type Area, Later, type Opened, type Opening } from "./runtime/area.tsx";
import { Contained } from "./runtime/contained.tsx";
import { rooted } from "./runtime/root.vibe";
import { untimed } from "./runtime/index.vibe";
import { screenStopped } from "./startup/recovery.vibe";
import { accessCover, startupAccessLifecycle } from "./startup/settingsAccess.vibe";
import { startupSignIn, StartupSignIn } from "./startup/signIn.vibe";
import * as Access from "../gen/app__startup__access.effect.vibe";
import { back, taking } from "./shell/shell.vibe";
import { ViewLoading } from "./shell/ViewLoading.tsx";
import { type AlphaSurface, currentSurface } from "./surface.ts";
import * as From from "./runtime/senders.auth.vibe";

/** Alpha as `boot` opened it, with what a hot update hands over from it to the Alpha that replaces it. */
export interface Booted extends Alpha {
  readonly surface: AlphaSurface;
  /** The screens opened so far, each by its place and its order there. */
  readonly opened: () => ReadonlySet<string>;
  /**
   * Done once the shell holds its first state, the page has decided whether it mounts its editors, Home's runtime is
   * built and each screen the replaced Alpha had opened is opened: the first draw of this Alpha is then the one the page
   * it replaces showed, with nothing in it gone back to empty.
   */
  readonly ready: () => Promise<void>;
}

/** The page has decided whether it mounts its editors: mounted, or holding for an update. */
const decided = Effect.flatMap(Page, (page) => Stream.runHead(Stream.filter(page.changes, (state) => editorsMounted(state) || dialogShown(state))));

/** How long an idle moment may wait before a screen's chunk is fetched anyway, in milliseconds. */
const idleWait = 2000;

/**
 * The screen of `mount`, opened the first time it is drawn (on commit via external store subscription, never during render),
 * and shown once the runtime opening it made is built, so its machines have started and it never draws a state they have
 * not reached (an unread month, an owner not known yet); at once on every later draw, and on the first draw once `open`
 * has opened it, as a hot update does. A runtime that fails to build shows the screen too, whose machines then say so.
 * One whose chunk cannot be loaded, or that cannot be opened, throws to its Contained; a chunk that failed is fetched
 * again on the next draw. Unlike React's lazy, no Suspense reveal throttle holds a screen that is ready.
 */
function openedScreen(
  mount: Mount,
  fetched: ReadonlyMap<Mount, Area>,
  fetch: (mount: Mount) => Promise<Area>,
  openWith: (loaded: Area, at: Place) => { screen?: ReactElement; broken?: { cause: unknown }; built: Promise<void> },
): Opening {
  let screen: ReactElement | undefined;
  let broken: { cause: unknown } | undefined;
  let built: Promise<void> | undefined;
  let done = false;
  let snapshot: Opened = {};
  const listeners = new Set<() => void>();
  const setSnapshot = (next: Opened) => {
    snapshot = next;
    for (const listener of listeners) listener();
  };
  const settled = (): Opened => (broken ? { failed: broken } : { screen });
  const open = (loaded: Area): Promise<void> => {
    if (built) return built;
    const opened = openWith(loaded, mount.at);
    screen = opened.screen;
    broken = opened.broken;
    built = opened.built.then(() => { done = true; }, () => { done = true; });
    return built;
  };
  let inFlight = false;
  const subscribe = (listener: () => void) => {
    listeners.add(listener);
    if (broken) {
      if (snapshot.failed !== broken) setSnapshot({ failed: broken });
    } else if (done && screen) {
      if (snapshot.screen !== screen) setSnapshot({ screen });
    } else if (!inFlight) {
      inFlight = true;
      const reveal = (loaded: Area) => {
        void open(loaded).then(() => {
          inFlight = false;
          setSnapshot(settled());
        });
      };
      const loaded = fetched.get(mount);
      if (loaded) reveal(loaded);
      else void fetch(mount).then(reveal, (cause: unknown) => {
        inFlight = false;
        setSnapshot({ failed: { cause } });
      });
    }
    return () => {
      listeners.delete(listener);
      if (listeners.size === 0 && snapshot.failed && !broken) snapshot = {};
    };
  };
  return {
    subscribe,
    shown: () => {
      if (done && snapshot.screen === undefined && snapshot.failed === undefined) snapshot = settled();
      return snapshot;
    },
    open: () => {
      const loaded = fetched.get(mount);
      return loaded ? open(loaded) : fetch(mount).then(open);
    },
    opened: () => built !== undefined,
  };
}

/** Builds the cross-area handoff and context layers shared by the root runtime. */
function crossAreaLayers(getAlpha: () => Alpha) {
  let chatPhotoSeq = 0;
  const media = Layer.effect(MediaHandoff, Effect.gen(function* () {
    const chatPhoto = yield* SubscriptionRef.make<ChatPhotoRequest | undefined>(undefined);
    return {
    attach: (file, current, suggestion) => Effect.suspend(() => {
      if (currentSurface().mode === "app") {
        return openAlphaOverlay("media-handoff", suggestion, false);
      }
      return Effect.promise(async () => {
        const [{ default: assistant }, { stageAttachment }] = await Promise.all([import("./assistant/index.tsx"), import("./assistant/attachments.vibe")]);
        return assistant.runtime(getAlpha()).runPromise(stageAttachment(file, current, suggestion));
      }).pipe(Effect.catchCause(() => Effect.succeed(false)));
    }),
    offerTranscript: (transcript) => Effect.suspend(() => {
      if (currentSurface().mode === "app") {
        return openAlphaOverlay("transcript-handoff", `Summarize "${transcript.title}"`, false);
      }
      return Effect.promise(async () => {
        const [{ default: assistant }, { stageTranscript }] = await Promise.all([import("./assistant/index.tsx"), import("./assistant/attachments.vibe")]);
        return assistant.runtime(getAlpha()).runPromise(stageTranscript(transcript));
      }).pipe(Effect.catchCause(() => Effect.succeed(false)));
    }),
    offerBrowserPage: (page) => Effect.suspend(() => {
      if (currentSurface().mode === "app") {
        return openAlphaOverlay("browser-page-handoff", undefined, false);
      }
      return Effect.promise(async () => {
        const [{ default: assistant }, { stageBrowserPage }] = await Promise.all([import("./assistant/index.tsx"), import("./assistant/attachments.vibe")]);
        return assistant.runtime(getAlpha()).runPromise(stageBrowserPage(page));
      }).pipe(Effect.catchCause(() => Effect.succeed(false)));
    }),
    reviewedDraft: () => Effect.promise(async () => {
      const [{ default: assistant }, { captureReviewedDraft }] = await Promise.all([import("./assistant/index.tsx"), import("./assistant/attachments.vibe")]);
      return assistant.runtime(getAlpha()).runPromise(captureReviewedDraft());
    }).pipe(Effect.catchCause(() => Effect.succeed(undefined))),
    offerPageSpeech: (speech) => Effect.promise(async () => {
      const [{ default: assistant }, { readPage }] = await Promise.all([import("./assistant/index.tsx"), import("./assistant/read-aloud.vibe")]);
      return assistant.runtime(getAlpha()).runPromise(readPage(speech));
    }).pipe(Effect.catchCause(() => Effect.succeed(false))),
    stopPageSpeech: (item, source) => Effect.promise(async () => {
      const [{ default: assistant }, { stopPage }] = await Promise.all([import("./assistant/index.tsx"), import("./assistant/read-aloud.vibe")]);
      return assistant.runtime(getAlpha()).runPromise(stopPage(item, source));
    }).pipe(Effect.ignoreCause),
    startChatPhoto: (request) => Effect.gen(function* () {
      const next: ChatPhotoRequest = { ...request, id: ++chatPhotoSeq };
      yield* SubscriptionRef.set(chatPhoto, next);
      return next;
    }),
    currentChatPhoto: () => SubscriptionRef.get(chatPhoto),
    clearChatPhoto: (id) => SubscriptionRef.update(chatPhoto, (current) => current?.id === id ? undefined : current),
    chatPhotoChanges: SubscriptionRef.changes(chatPhoto),
  }; }));
  const executors = Layer.succeed(MediaExecutors, {
    filesContext: () => Effect.tryPromise(async () => {
      const [{ default: files }, { filesReadContext }] = await Promise.all([import("./files/index.tsx"), import("./files/agent.vibe")]);
      return files.runtime(getAlpha()).runPromise(filesReadContext);
    }).pipe(Effect.orElseSucceed(() => undefined)),
    readyFiles: () => Effect.tryPromise(async (signal) => {
      const [{ default: files }, { readyFilesReadContext }] = await Promise.all([import("./files/index.tsx"), import("./files/agent.vibe")]);
      return files.runtime(getAlpha()).runPromise(readyFilesReadContext, { signal });
    }).pipe(Effect.orElseSucceed(() => undefined)),
    reviewFiles: (operation) => Effect.tryPromise(async () => {
      const [{ default: files }, { reviewFileAction }] = await Promise.all([import("./files/index.tsx"), import("./files/agent.vibe")]);
      return files.runtime(getAlpha()).runPromise(reviewFileAction(operation));
    }).pipe(Effect.orElseSucceed(() => undefined)),
    execute: (operation, call, authority) => Effect.tryPromise(() => executeMedia(getAlpha(), operation, call, authority)).pipe(Effect.orElseSucceed(() => undefined)),
  });
  const filesShowing = Effect.gen(function* () {
    const shell = yield* Shell;
    const layers = yield* Layers;
    const device = yield* Device;
    return (yield* device.showing()) && showing(yield* shell.get(), "Files") && !pageInert(yield* layers.get());
  });
  const inFiles = <A,>(read: (signal: AbortSignal) => Promise<A | undefined>) => Effect.tryPromise(async (signal) => {
    const alpha = getAlpha();
    if (!(await alpha.runtime.runPromise(filesShowing, { signal }))) return undefined;
    const result = await read(signal);
    return (await alpha.runtime.runPromise(filesShowing, { signal })) ? result : undefined;
  }).pipe(Effect.orElseSucceed(() => undefined));
  const fileContext = Layer.succeed(FileContext, {
    selected: () => inFiles(async (signal) => {
      const [{ default: files }, { selectedTextContext }] = await Promise.all([import("./files/index.tsx"), import("./files/preview.vibe")]);
      return files.runtime(getAlpha()).runPromise(selectedTextContext(), { signal });
    }),
    read: (expected) => inFiles(async (signal) => {
      const [{ default: files }, { readCurrentFileText }] = await Promise.all([import("./files/index.tsx"), import("./files/preview.vibe")]);
      return files.runtime(getAlpha()).runPromise(readCurrentFileText(expected), { signal });
    }),
  });
  const downloads = Layer.succeed(BrowserDownloadsHandoff, {
    open: () => Effect.suspend(() => {
      if (currentSurface().mode === "app") {
        return Effect.asVoid(launchSiblingApp("Files", "alpha://files/downloads", JSON.stringify({ view: "Files", section: "downloads" })));
      }
      return Effect.tryPromise(async () => {
        const [{ default: files }, { showBrowserDownloads }] = await Promise.all([import("./files/index.tsx"), import("./files/files.vibe")]);
        await files.runtime(getAlpha()).runPromise(showBrowserDownloads);
      }).pipe(Effect.orElseSucceed(() => undefined));
    }),
  });
  const filesPlaces = Layer.succeed(FilesPlaces, {
    show: (place, current) => Effect.tryPromise(async (signal) => {
      const [{ default: files }, { showPlace }] = await Promise.all([import("./files/index.tsx"), import("./files/files.vibe")]);
      return files.runtime(getAlpha()).runPromise(showPlace(place, current), { signal });
    }).pipe(Effect.orElseSucceed(() => false)),
  });
  const photosTabs = Layer.succeed(PhotosTabs, {
    show: (tab, current) => Effect.tryPromise(async (signal) => {
      const [{ default: photos }, { showTab }] = await Promise.all([import("./photos/index.tsx"), import("./photos/tabs.vibe")]);
      return photos.runtime(getAlpha()).runPromise(showTab(tab, current), { signal });
    }).pipe(Effect.orElseSucceed(() => false)),
  });
  const browserLibrary = Layer.succeed(BrowserLibrary, {
    show: (section, current) => Effect.tryPromise(async (signal) => {
      const [{ default: browser }, { showLibrary }] = await Promise.all([import("./browser/index.tsx"), import("./browser/library.vibe")]);
      return browser.runtime(getAlpha()).runPromise(showLibrary(section, current), { signal });
    }).pipe(Effect.orElseSucceed(() => false)),
  });
  const accountSections = Layer.succeed(AccountSections, {
    show: (section, card) => Effect.tryPromise(async () => {
      const [{ accountRuntime }, { showSection }] = await Promise.all([import("./account/index.tsx"), import("./account/agent.vibe")]);
      return accountRuntime(getAlpha()).runPromise(showSection(section, card));
    }).pipe(Effect.orElseSucceed(() => false)),
  });
  const agentPages = Layer.succeed(AgentPages, {
    open: (page, current) => Effect.suspend(() => {
      if (currentSurface().mode === "overlay") {
        const payload = JSON.stringify({
          view: "Browser",
          action: "browser_open",
          url: page.operation.url,
          atOnce: page.atOnce,
        });
        return Effect.flatMap(current, (latest) => latest ? openAppViaOverlay("alpha://browser/open", undefined, payload) : Effect.succeed(false));
      }
      return Effect.tryPromise(async () => {
        const [{ default: browser }, { openAgentPage }] = await Promise.all([import("./browser/index.tsx"), import("./browser/agent.vibe")]);
        return browser.runtime(getAlpha()).runPromise(openAgentPage({ ...page, current }));
      }).pipe(Effect.orElseSucceed(() => false));
    }),
    history: (command) => Effect.suspend(() => {
      if (currentSurface().mode === "overlay") {
        return Effect.succeed({ ok: false, code: "UNAVAILABLE", message: "Browser is not showing." } as const);
      }
      return Effect.tryPromise(async () => {
        const [{ default: browser }, { runAgentHistory }] = await Promise.all([import("./browser/index.tsx"), import("./browser/agent.vibe")]);
        return browser.runtime(getAlpha()).runPromise(runAgentHistory(command));
      }).pipe(Effect.orElseSucceed(() => ({ ok: false, code: "UNAVAILABLE", message: "Browser is unavailable." } as const)));
    }),
  });
  const inboxLinks = Layer.succeed(InboxBrowserLinks, {
    open: (href, current) => Effect.suspend(() => {
      if (currentSurface().mode === "app") {
        const payload = JSON.stringify({ view: "Browser", action: "open_link", url: href, from: "Inbox" });
        return launchSiblingApp("Browser", "alpha://browser/open", payload);
      }
      return Effect.tryPromise(async (signal) => {
        const [{ default: browser }, { openMessageLink }] = await Promise.all([import("./browser/index.tsx"), import("./browser/browser.vibe")]);
        return browser.runtime(getAlpha()).runPromise(openMessageLink(href, "Inbox", current), { signal });
      }).pipe(Effect.orElseSucceed(() => false));
    }),
  });
  const mapsContext = Layer.succeed(MapsContext, {
    selected: () => Effect.tryPromise(async (signal) => {
      const [{ default: maps }, { mapsSelected }] = await Promise.all([import("./maps/index.tsx"), import("./maps/agent.vibe")]);
      return maps.runtime(getAlpha()).runPromise(mapsSelected(), { signal });
    }).pipe(Effect.orElseSucceed(() => undefined)),
    navigate: (operation: DeviceNavigationOperation, onlyWhileShown?: true) => Effect.tryPromise(async (signal) => {
      const [{ default: maps }, { navigated }] = await Promise.all([import("./maps/index.tsx"), import("./maps/relay.vibe")]);
      return maps.runtime(getAlpha()).runPromise(navigated(operation, onlyWhileShown), { signal });
    }).pipe(Effect.orElseSucceed(() => ({ failed: { code: "MAPS_DEVICE_UNAVAILABLE" as const, message: "Maps could not be opened on the phone." } }))),
  });
  const inboxCard = Layer.succeed(InboxCardEntry, {
    prepare: () => Effect.tryPromise(async (signal) => {
      const [{ default: inbox }, { prepareInboxCardEntry }] = await Promise.all([import("./inbox/index.tsx"), import("./inbox/message.vibe")]);
      const runtime = inbox.runtime(getAlpha());
      const enter = await runtime.runPromise(prepareInboxCardEntry(), { signal });
      return (route: number) => Effect.promise((signal) => runtime.runPromise(enter(route), { signal })).pipe(Effect.ignoreCause);
    }).pipe(Effect.orElseSucceed(() => undefined)),
  });
  const scans = Layer.succeed(ScanExports, {
    record: (selection) => Effect.tryPromise(async () => {
      const [{ default: files }, { retainScanExport }] = await Promise.all([import("./files/index.tsx"), import("./files/scan.vibe")]);
      await files.runtime(getAlpha()).runPromise(retainScanExport(selection));
    }).pipe(Effect.orElseSucceed(() => undefined)),
  });
  const calendarReviews = Layer.succeed(CalendarReviews, {
    asked: createAsked(),
    relist: () => Effect.tryPromise(async () => {
      const [{ default: calendar }, { relistRequests }] = await Promise.all([import("./calendar/index.tsx"), import("./calendar/agent.vibe")]);
      await calendar.runtime(getAlpha()).runPromise(relistRequests);
    }).pipe(Effect.orElseSucceed(() => undefined)),
    syncNow: () => Effect.tryPromise(async () => {
      const [{ default: calendar }, { syncCalendarNow }] = await Promise.all([import("./calendar/index.tsx"), import("./calendar/calendar.vibe")]);
      await calendar.runtime(getAlpha()).runPromise(syncCalendarNow());
    }).pipe(Effect.orElseSucceed(() => undefined)),
    pending: (requestId) => Effect.tryPromise(async () => {
      const [{ default: calendar }, { pendingCalendarReview }] = await Promise.all([import("./calendar/index.tsx"), import("./calendar/agent.vibe")]);
      return await calendar.runtime(getAlpha()).runPromise(pendingCalendarReview(requestId));
    }).pipe(Effect.orElseSucceed(() => undefined)),
    decide: (requestId, approve) => Effect.tryPromise(async () => {
      const [{ default: calendar }, { decideCalendarReview }] = await Promise.all([import("./calendar/index.tsx"), import("./calendar/agent.vibe")]);
      return await calendar.runtime(getAlpha()).runPromise(decideCalendarReview(requestId, approve));
    }).pipe(Effect.orElseSucceed(() => ({ settled: false as const, note: "Could not reach Calendar right now." }))),
  });
  return Layer.mergeAll(media, executors, fileContext, mapsContext, downloads, filesPlaces, photosTabs, browserLibrary, accountSections, agentPages, inboxLinks, inboxCard, scans, calendarReviews);
}

/**
 * Alpha over `platform`: one root runtime of the resident machines, and each screen of `mounts` at its place, opened
 * when it is first drawn, and contained: one that throws or cannot be loaded stops alone. Each screen's code is a chunk
 * of its own; once Home's first frame is drawn the chunks are fetched one per idle moment (and a tile's on a press), so
 * an app's first open waits only for its machines to start, not for its code. A heavy chunk is left to the press on its tile or its first draw, so
 * reading it never stalls what the owner is doing. An area that asks to be warmed has its machines started as soon as
 * the idle sweep has read its chunk, so its first opening finds what they read ahead. `previous` is the Alpha this one
 * replaces in a hot update: the screens it opened are opened again, and Home, drawn already, is not waited for again.
 */
export function boot(platform: Layer.Layer<Platform>, mounts: readonly Mount[] = every, {
  requireNativeSignIn = false, previous, surface = currentSurface(),
}: { readonly requireNativeSignIn?: boolean; readonly previous?: Booted; readonly surface?: AlphaSurface } = {}): Booted {
  /** Late-bound StartupSignIn forwarded to the resident layer while the root is being built. */
  let builtSignIn: Context.Service.Shape<typeof StartupSignIn> | undefined;
  const signedIn = () => {
    if (builtSignIn === undefined) throw new Error("StartupSignIn was read before the root was built");
    return builtSignIn;
  };
  const lateSignIn = Layer.succeed(StartupSignIn, {
    changes: Stream.unwrap(Effect.sync(() => signedIn().changes)),
    shelf: () => Effect.suspend(() => signedIn().shelf()),
    clock: () => Effect.suspend(() => signedIn().clock()),
    active: () => Effect.suspend(() => signedIn().active()),
    confirmedAccount: () => Effect.suspend(() => signedIn().confirmedAccount()),
    check: () => Effect.suspend(() => signedIn().check()),
    touch: () => Effect.suspend(() => signedIn().touch()),
    openNetwork: () => Effect.suspend(() => signedIn().openNetwork()),
    send: (method, address) => Effect.suspend(() => signedIn().send(method, address)),
    chooseGoogle: () => Effect.suspend(() => signedIn().chooseGoogle()),
    verify: (code) => Effect.suspend(() => signedIn().verify(code)),
    resend: () => Effect.suspend(() => signedIn().resend()),
    back: () => Effect.suspend(() => signedIn().back()),
    useLocalMode: () => Effect.suspend(() => signedIn().useLocalMode()),
  });
  const signIn = Layer.tap(startupSignIn(requireNativeSignIn), (context) => Effect.sync(() => { builtSignIn = Context.get(context, StartupSignIn); }));
  const accountSheet = usesSheetCommerce((place) => mounts.some((mount) => mount.at === place));
  // spec/app/startup/access.md, "Story: Walk through each access in order"; spec/app/shell/index.md, "Back closes one layer: Ask Alpha by a step, then the app on top"
  const showsStartup = requireNativeSignIn && (surface.mode === "launcher" || surface.mode === "integrated");
  const startup = Layer.provideMerge(startupAccessLifecycle(showsStartup), Layer.provideMerge(signIn, Layer.provideMerge(resident(accountSheet), lateSignIn)));
  const root = rooted(Layer.provideMerge(startup, Layer.merge(platform, crossAreaLayers(() => alpha))));
  const placed = new Map<Place, ReactElement[]>();
  /** The runtimes `over` makes while a screen is being opened. */
  let making: Array<{ context: () => Promise<unknown> }> | undefined;
  const firsts: Promise<void>[] = [];
  const openings = new Map<string, Opening>();
  let readied: Promise<void> | undefined;
  const alpha: Booted = {
    surface,
    runtime: root.runtime,
    over: (layer) => {
      const made = root.over(layer);
      making?.push(made);
      return made;
    },
    slot: (place) => placed.get(place),
    back: () => root.runtime.runPromiseExit(back()),
    requiresSignIn: requireNativeSignIn,
    taking: (place, took) => void root.runtime.runPromiseExit(taking(place, took)),
    dispose: () => {
      quiet();
      return root.dispose();
    },
    opened: () => new Set([...openings].filter(([, opening]) => opening.opened()).map(([key]) => key)),
    ready: () => (readied ??= Promise.all([
      ready(root.runtime),
      root.runtime.runPromise(decided),
      ...firsts,
      ...[...(previous?.opened() ?? [])].flatMap((key) => openings.get(key)?.open() ?? []),
    ]).then(() => undefined, () => undefined)),
  };
  if (showsStartup) alpha.taking("startup/sign-in", () => root.runtime.runPromise(StartupSignIn.use((signIn) => Effect.gen(function* () {
    if (yield* signIn.active()) {
      yield* signIn.back();
      return true;
    }
    const covered = yield* accessCover();
    const current = () => Effect.runSync(signIn.confirmedAccount()) && !covered();
    if (!current()) return false;
    const permissions = yield* Access.Machine;
    const access = yield* permissions.get();
    if (Access.canLeave(access, "Owner") && !Access.completed(access)) {
      const left = yield* Effect.exit(permissions.send({ type: "leave", now: untimed }, From.owner, current));
      return left._tag === "Success";
    }
    if (Access.canDone(access, "Owner")) {
      const done = yield* Effect.exit(permissions.send({ type: "done" }, From.owner, current));
      return done._tag === "Success";
    }
    return current() && !access.covered && (!access.begun || !Access.completed(access));
  }))));
  const stopped = (place: string, cause: unknown) => void root.runtime.runPromiseExit(Effect.andThen(Effect.logError(`the screen at ${place} stopped`, cause), screenStopped(place)));
  const fetched = new Map<Mount, Area>();
  const fetching = new Map<Mount, Promise<Area>>();
  /** `mount`'s chunk, fetched once and never opened here; one that failed is fetched again when next asked. */
  const fetch = (mount: Mount): Promise<Area> => {
    const known = fetching.get(mount);
    if (known) return known;
    const loading = mount.load().then(({ default: loaded }) => {
      fetched.set(mount, loaded);
      return loaded;
    });
    fetching.set(mount, loading);
    void loading.catch(() => fetching.delete(mount));
    return loading;
  };
  const later = mounts.filter((mount) => mount.first === undefined);
  const light = later.filter((mount) => mount.heavy === undefined);
  let idle: (() => void) | undefined;
  let prefetching = false;
  let disposed = false;
  /** The chunks the idle sweep has asked for: each once, so one that cannot be loaded is left to its first draw. */
  const swept = new Set<Mount>();
  /** Fetch the chunk at `place`, or with no place every light chunk not fetched yet, one per idle moment, in the order of areas.ts. */
  const prefetch = (place?: Place) => {
    if (disposed) return;
    if (place !== undefined) {
      for (const mount of later) if (mount.at === place) void fetch(mount).catch(() => undefined);
      return;
    }
    if (prefetching) return;
    prefetching = true;
    const fiber = root.runtime.runFork(Effect.gen(function* () {
      for (const mount of light) {
        if (!prefetching || disposed) return;
        if (swept.has(mount) || fetched.has(mount)) continue;
        swept.add(mount);
        yield* Effect.sleep(idleWait);
        if (!prefetching || disposed) return;
        yield* Effect.ignore(Effect.promise(() => fetch(mount).then((loaded) => loaded.warm?.(alpha))));
      }
    }));
    idle = () => { fiber.interruptUnsafe(); };
  };
  const unserve = homeFrame.serve(prefetch, previous !== undefined);
  const unwatch = homeFrame.subscribe(() => { if (homeFrame.snapshot()) prefetch(); });
  if (homeFrame.snapshot()) prefetch();
  function quiet() {
    disposed = true;
    prefetching = false;
    idle?.();
    unserve();
    unwatch();
  }
  const openWith = (loaded: Area, at: Place) => {
    let screen: ReactElement | undefined;
    let broken: { cause: unknown } | undefined;
    let built: Promise<void>;
    making = [];
    try {
      screen = loaded.open(alpha, at);
    } catch (cause) {
      broken = { cause };
    } finally {
      const made = making ?? [];
      making = undefined;
      built = Promise.all(made.map((runtime) => runtime.context())).then(() => undefined, () => undefined);
    }
    return { screen, broken, built };
  };
  /** The screen drawn first, opened at once: one that cannot be opened stops Alpha from booting. */
  const openFirst = (first: Area, at: Place) => {
    const { screen, broken, built } = openWith(first, at);
    if (broken) throw broken.cause;
    firsts.push(built);
    return screen;
  };
  /** The screen at `key`, opened the first time it is drawn, or before that by a hot update that replaced an Alpha where it was open. */
  const openLater = (mount: Mount, key: string) => {
    const opening = openedScreen(mount, fetched, fetch, openWith);
    openings.set(key, opening);
    return opening;
  };
  for (const mount of mounts) {
    const key = `${mount.at} ${placed.get(mount.at)?.length ?? 0}`;
    const screen = mount.first ? openFirst(mount.first, mount.at) : <Later opening={openLater(mount, key)} />;
    const isView = mount.at.startsWith("view:");
    const fallback = isView ? <ViewLoading alpha={alpha} place={mount.at as `view:${View}`} /> : null;
    const drawn = (
      <Contained key={key} place={mount.at} told={isView} onStopped={stopped}>
        <Suspense fallback={fallback}>{screen}</Suspense>
      </Contained>
    );
    placed.set(mount.at, [...(placed.get(mount.at) ?? []), drawn]);
  }
  return alpha;
}
