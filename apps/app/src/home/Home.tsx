// spec/app/home/index.md, "Story: Open an app"; spec/app/home/index.md, "Story: Find an installed app in Apps"; spec/app/home/cards.md, "Visible cards follow timer, agenda, Messages, Phone, Workflows, mail, Telegram, Slack, Signal, brief and next alarm order"; spec/app/home/index.md, "On the assistant alone Home shows no tile and no card"; spec/app/home/index.md, "Story: Edit Home"; spec/app/home/index.md, "Story: Pull down for notifications"; spec/app/settings/android.md, "Home and General offer to enable system updates only on a phone with a qualified updater"
import type { InstalledApp } from "@elizaos/os-bridges";
import { AppsDrawer, type AppsDrawerProps, type DrawerApp, HomeScreen, type HomeTileItem, InstalledAppIcon } from "@repo/ui";
import { useCallback, useMemo, useState, useSyncExternalStore } from "react";
import { type Plan, homeNotice, onHome } from "../../gen/app__account__plan.ts";
import { useMachine as usePlan } from "../../gen/app__account__plan.react.ts";
import { useMachine as useAndroid } from "../../gen/app__settings__android.react.ts";
import { systemUpdaterShelf } from "../update/updates.vibe";
import * as Home from "../../gen/app__home.ts";
import { useMachine as useHome } from "../../gen/app__home.react.ts";
import { useMachine as useDrawer } from "../../gen/app__home__drawer.react.ts";
import { type Tile, badged, ready, saving } from "../../gen/app__home__tiles.ts";
import { adjacentAskSheet, type Shell, type View } from "../../gen/app__shell.ts";
import { useMachineSelector as useLayers } from "../../gen/app__shell__layers.react.ts";
import { type Layers, pageInert } from "../../gen/app__shell__layers.ts";
import { useMachine as useShell } from "../../gen/app__shell.react.ts";
import type { Canvas } from "../../gen/app__shell__keyboard.ts";
import { useMachineSelector as useCanvas } from "../../gen/app__shell__keyboard.react.ts";
import { reportScreenPress } from "../assistant/screen-dom.ts";
import { type Resident, type Shown, shallow, useStore, useTimed } from "../runtime/ui.tsx";
import { untimed } from "../runtime/index.vibe";
import { homeAddFrame, homeEditFrame, landscapeHomeInput } from "../shell/index.vibe";
import { feel } from "../shell/index.vibe";
import { views } from "../shell/views.tsx";
import { currentSurface, drawnView } from "../surface.ts";
import { useDayCards } from "./Cards.tsx";
import { homeFrame } from "./firstFrame.ts";
import { actOnAddHome, addLayerAt, addedTileKept, openAddHome, reconcileAddHome } from "./addHome.vibe";
import { catalog, labelOf } from "./catalog.vibe";
import { type AppsInput, type HomeEditInput, actInApps, beginHomeEditing, chooseApp, closeApps, editHome, openApps, openHomeFavorite, openOwnInApps, openOwnTile, told } from "./home.vibe";
import { launcherHeld, openNotifications, pullAdmitted, watchHomePull } from "./pull.vibe";
import { waiting } from "./waiting.vibe";
import type { HomeMachines } from "./index.tsx";

const owner = "Owner" as const;
const noop = () => undefined;
const noSnapshot = () => null;

// spec/app/account/plan.md, "Story: Be told on Home when AI is off"
const planForHome = (plan: Plan | undefined) => plan && onHome(plan, false) ? homeNotice(plan) : "NoNotice";

/** What Home reads of the canvas: the frame's width and height above the keyboard only while Home is being edited, where they scope the tiles' gestures. */
type HomeFrame = { readonly landscapeInput: boolean; readonly editFrame: boolean; readonly addFrame: boolean; readonly portrait: boolean; readonly width?: number; readonly visible?: number };

const frameAtRest = (canvas: Canvas | undefined): HomeFrame => ({ landscapeInput: landscapeHomeInput(canvas), editFrame: homeEditFrame(canvas), addFrame: false, portrait: canvas?.landscape === false });
const frameEditing = (canvas: Canvas | undefined): HomeFrame => ({ ...frameAtRest(canvas), addFrame: homeAddFrame(canvas), width: canvas?.width, visible: canvas?.visible });

/** What Home reads of the layers: whether the page under them takes no touch, and the layers themselves only while Add to Home is open. */
type HomeLayers = { readonly inert: boolean; readonly adding?: Layers } | undefined;

const shellAsIs = (shell: Shell | undefined) => shell;

/** Two shells Home draws the same: any two while an app covers Home, which is then hidden and takes no touch, so Home draws again only when an app opens over it or it is left. */
const bothCovered = (a: Shell | undefined, b: Shell | undefined) => {
  if (a === b) return true;
  if (a === undefined || b === undefined) return false;
  const surface = currentSurface();
  return drawnView(surface, a) !== undefined && drawnView(surface, b) !== undefined;
};

const layersAtRest = (layers: Layers | undefined): HomeLayers => layers && { inert: pageInert(layers) };
const layersAdding = (layers: Layers | undefined): HomeLayers => layers && { inert: pageInert(layers), adding: layers };

/** A tile's id on the screen: `view:<View>` for one of Alpha's own apps, `app:<key>` for an installed one. */
const idOf = (tile: Tile): string => (tile.tag === "Own" ? `view:${tile.view}` : `app:${tile.app}`);

const tileOf = (id: string): Tile => (id.startsWith("view:") ? { tag: "Own", view: id.slice("view:".length) as View } : { tag: "Installed", app: id.slice("app:".length) });

const imageOf = (app: InstalledApp | undefined): string | undefined =>
  app?.icon ? (app.icon.startsWith("data:") ? app.icon : `data:image/png;base64,${app.icon}`) : undefined;

const profileNames: Readonly<Record<NonNullable<InstalledApp["profile"]>, string>> = {
  work: "Work", private: "Private", clone: "Clone", other: "Other profile",
};

const ALPHA_SUITE_PACKAGES: ReadonlySet<string> = new Set([
  "ai.alphacompute.alphaphone",
  "ai.alphacompute.os.settings",
  "ai.alphacompute.os.overlay",
  "ai.alphacompute.phone",
  "ai.alphacompute.messages",
  "ai.alphacompute.contacts",
  "ai.alphacompute.browser",
  "ai.alphacompute.inbox",
  "ai.alphacompute.telegram",
  "ai.alphacompute.slack",
  "ai.alphacompute.calendar",
  "ai.alphacompute.clock",
  "ai.alphacompute.reminders",
  "ai.alphacompute.camera",
  "ai.alphacompute.photos",
  "ai.alphacompute.maps",
  "ai.alphacompute.notes",
  "ai.alphacompute.files",
  "ai.alphacompute.workflows",
  "ai.alphacompute.wallet",
  "ai.alphacompute.settings",
]);

/** Whether `packageName` belongs to Alpha's own core or pre-installed suite APKs already represented by built-in views. */
export function isAlphaSuitePackage(packageName: string): boolean {
  return packageName.startsWith("ai.alphacompute.native.") || ALPHA_SUITE_PACKAGES.has(packageName);
}

function drawerApp(id: string, app: InstalledApp): DrawerApp {
  return { id, label: app.label, packageName: app.packageName, activityName: app.activityName,
    profile: app.profile && profileNames[app.profile], locked: app.locked, user: app.user, image: imageOf(app) };
}

/** A press on a tile of one of Alpha's own apps fetches its screen at once. */
const pressTile = (id: string) => { if (id.startsWith("view:")) homeFrame.want(id as `view:${View}`); };

/** The default launcher shows only Alpha views. Keep installed favourites for other presentations and the assistant. */
const tilesKey = (h: Home.Home, s: Shell, beside: boolean): string => Home.tilesShown(h, s)
  .filter((tile) => h.host !== "AsLauncher" || tile.tag === "Own")
  .map((tile) => idOf(tile) + (tile.tag === "Installed" && !h.editing && !Home.favoriteAt(h, tile.app, s, beside) ? "!" : ""))
  .join("\n");

const mountedTileOrder = (frame: Element) => Array.from(frame.querySelectorAll("[data-home-tile]"),
  (tile) => tile.getAttribute("data-home-tile")).join("\n");

function tileItem(tile: Tile, known: ReadonlyMap<string, InstalledApp>, said?: string, editing = false): HomeTileItem {
  if (tile.tag === "Own") {
    const Glyph = views[tile.view].icon;
    const badge = badged(tile, said !== undefined, editing) ? said : undefined;
    return { id: idOf(tile), label: views[tile.view].label, icon: <Glyph className="size-7.5" />, ...(badge ? { badge } : {}) };
  }
  return { id: idOf(tile), label: labelOf(tile.app), icon: <InstalledAppIcon image={imageOf(known.get(tile.app))} /> };
}

/** Home: the day, its cards and the tiles kept on it, each control offered exactly when the rules allow its event. */
export function HomePage({ runtime, alpha }: Shown<HomeMachines | Resident>) {
  const home = useHome(runtime);
  const plan = usePlan(alpha.runtime, planForHome, Object.is);
  const android = useTimed(alpha.runtime, useAndroid);
  const updateShelf = useMemo(() => alpha.runtime.runSync(systemUpdaterShelf), [alpha.runtime]);
  const updateAction = useStore(updateShelf);
  const h = home.state;
  const shell = useShell(alpha.runtime, shellAsIs, bothCovered);
  const canvas = useCanvas(alpha.runtime, h?.editing ? frameEditing : frameAtRest, shallow);
  const layers = useLayers(alpha.runtime, h?.adding ? layersAdding : layersAtRest, shallow);
  const drawer = useDrawer(runtime);
  const known = useStore(catalog);
  const inline = useStore(told);
  const waits = useStore(waiting);
  const s = shell.state;
  const landscapePhone = canvas.landscapeInput;
  const alongside = s !== undefined && Home.besideHomeSheet(s, landscapePhone);
  const { cards: day, settled } = useDayCards(runtime, s, alongside, alpha.slot("home/cards"));
  const [mount, setMount] = useState<{ frame: HTMLElement; current: () => boolean }>();
  const homeScroller = useCallback((node: HTMLDivElement | null) => {
    const frame = node?.closest("main");
    if (!node || !frame) return;
    let live = true;
    setMount({ frame, current: () => live && node.isConnected && frame.isConnected });
    const admits = () => {
      const admitted = runtime.runSyncExit(pullAdmitted);
      return admitted._tag === "Success" && admitted.value;
    };
    const stopPull = watchHomePull(node, admits, () => { void runtime.runPromise(openNotifications()); });
    return () => {
      live = false;
      stopPull();
      void runtime.runPromiseExit(reconcileAddHome());
    };
  }, [runtime]);
  const hold = useCallback((held: () => void) => {
    const fiber = alpha.runtime.runFork(launcherHeld(held));
    return () => fiber.interruptUnsafe();
  }, [alpha]);
  const route = s?.route;
  const editingTiles = h?.editing === true;
  const shownTiles = h !== undefined && s !== undefined && ready(h.tiles) ? tilesKey(h, s, alongside) : undefined;
  const tiles = useMemo(() => shownTiles?.split("\n").filter(Boolean).map((entry) => {
    const inert = entry.endsWith("!");
    const tile = tileOf(inert ? entry.slice(0, -1) : entry);
    return { ...tileItem(tile, known.apps, tile.tag === "Own" ? waits.get(tile.view) : undefined, editingTiles), inert };
  }), [shownTiles, known.apps, waits, editingTiles]);
  const openTile = useCallback((id: string) => {
    if (route === undefined) return;
    const tile = tileOf(id);
    if (tile.tag === "Own") void runtime.runPromise(openOwnTile(tile.view, route, alongside));
    else void runtime.runPromise(openHomeFavorite(tile.app, route, alongside));
  }, [runtime, route, alongside]);
  const openDrawer = useCallback(() => {
    if (route !== undefined) void runtime.runPromise(openApps(route, alongside));
  }, [runtime, route, alongside]);
  const startEditing = useCallback((control?: HTMLButtonElement) => {
    if (route === undefined || (control && (!control.isConnected || control.closest("[inert]")))) return;
    const starting = runtime.runPromise(beginHomeEditing(route, alongside));
    if (control) {
      reportScreenPress(control, starting.then((accepted) => !accepted ? false : () => mount !== undefined
        && mount.current() && mount.frame.ownerDocument.visibilityState === "visible" && !control.isConnected
        && mount.frame.querySelector("[data-home-add-trigger]")?.closest("[inert]") === null
        && mountedTileOrder(mount.frame) === ""));
    } else {
      void starting.then((accepted) => {
        if (accepted) void alpha.runtime.runPromise(feel("LongPress"));
      });
    }
  }, [runtime, alpha, route, alongside, mount]);
  const whole = h !== undefined && s !== undefined && (h.host === "AssistantOnly" || (ready(h.tiles) && (!Home.showsCards(h) || settled)));
  const markWhole = useCallback(() => {
    if (whole) homeFrame.drawn();
    return noop;
  }, [whole]);
  useSyncExternalStore(markWhole, noSnapshot, noSnapshot);
  if (!h || !s || h.host === "AssistantOnly") return null;
  const can = (event: Home.Event) => home.can(event, owner);
  const editVisible = Home.editSite(s, alongside) && canvas.editFrame && layers !== undefined && !layers.inert;
  const editing = h.editing && editVisible;
  const portraitEditBar = h.editing && canvas.portrait && canvas.addFrame && (s.assistant === "Typing" || s.assistant === "Sheet")
    && Home.addSite(s, false) && layers !== undefined && !layers.inert;
  const editButtons = editVisible || portraitEditBar;
  const notice = inline && inline.place === Home.noticeAt(h, s, alongside) ? inline.notice : undefined;
  const beginEditing = { type: "beginEditing", shell: s, beside: alongside } as const;
  const mayEdit = editing && !saving(h.tiles);
  const addBeside = layers?.adding && h.adding && alongside && canvas.editFrame && mount
    ? addLayerAt(layers.adding, s.route, true) : undefined;
  const addModal = layers?.adding && h.adding && canvas.addFrame && Home.addSite(s, false)
    ? addLayerAt(layers.adding, s.route, false) : undefined;
  const addLayer = addBeside ?? addModal;
  const add = { type: "showHidden", shell: s, beside: alongside } as const;
  const onShowHidden = editButtons && mount && can(add) ? (control: HTMLButtonElement) => {
    const before = mountedTileOrder(mount.frame);
    const opening = runtime.runPromise(openAddHome(s.route, alongside, mount.current));
    reportScreenPress(control, opening.then((id) => id === undefined ? false : () => {
      const sheet = mount.frame.ownerDocument.querySelector('[data-home-add-visit][data-state="open"]');
      return mount.current() && mount.frame.ownerDocument.visibilityState === "visible"
        && sheet?.getAttribute("data-home-add-visit") === id && mountedTileOrder(mount.frame) === before;
    }));
  } : undefined;
  const actOnEdit = (event: HomeEditInput) => runtime.runPromise(editHome(event, s.route, alongside));
  const offered = (event: HomeEditInput) => editVisible && can(event) ? () => { void actOnEdit(event); } : undefined;
  const done = { type: "done" } as const;
  const onDone = editButtons && can(done) ? (control: HTMLButtonElement) => {
    const before = mount === undefined ? undefined : mountedTileOrder(mount.frame);
    const ending = actOnEdit(done);
    reportScreenPress(control, ending.then((accepted) => !accepted ? false : () => mount !== undefined
      && mount.current() && mount.frame.ownerDocument.visibilityState === "visible" && !control.isConnected
      && mount.frame.ownerDocument.querySelector('[data-home-add-visit][data-state="open"]') === null
      && mountedTileOrder(mount.frame) === before));
  } : undefined;
  const onAddToHome = addLayer !== undefined && !saving(h.tiles) ? (id: string, control: HTMLButtonElement) => {
    const before = mount === undefined ? undefined : mountedTileOrder(mount.frame);
    const sheet = control.closest('[data-home-add-visit][data-state="open"]');
    const action = runtime.runPromise(actOnAddHome(addLayer, tileOf(id)));
    reportScreenPress(control, action.then(async (added) => {
      if (added?.tag !== "Added") return false;
      const kept = await runtime.runPromise(addedTileKept(added));
      if (kept === false) return false;
      return () => {
        if (kept !== true || mount === undefined || !added.current() || sheet === null || control.isConnected) return false;
        const active = mount.frame.ownerDocument.querySelector('[data-home-add-visit][data-state="open"]');
        const expected = before === "" ? id : `${before}\n${id}`;
        return (added.sheetStays ? active === sheet : active === null)
          && mountedTileOrder(mount.frame) === expected;
      };
    }));
  } : undefined;
  const closeAdding = addLayer === undefined ? undefined : (control?: HTMLButtonElement) => {
    if (control === undefined) {
      void runtime.runPromise(actOnAddHome(addLayer));
      return;
    }
    const sheet = control.closest('[data-home-add-visit][data-state="open"]');
    if (mount === undefined || !mount.current() || sheet === null || sheet.getAttribute("data-home-add-visit") !== addLayer) return false;
    const before = mountedTileOrder(mount.frame);
    const closing = runtime.runPromise(actOnAddHome(addLayer));
    reportScreenPress(control, closing.then((closed) => closed?.tag !== "Closed" ? false : () => {
      const page = mount.frame.ownerDocument;
      return mount.current() && page.visibilityState === "visible" && !sheet.isConnected
        && page.querySelector('[data-home-add-visit][data-state="open"]') === null
        && mount.frame.querySelector("[data-home-add-trigger]:not(:disabled)") !== null
        && mountedTileOrder(mount.frame) === before;
    }));
    return true;
  };
  const showingApps = Home.offersDrawer(h) && s.drawer && Home.onPhone(h);
  const paired = showingApps && adjacentAskSheet(s, landscapePhone);
  const drawerActive = showingApps && layers !== undefined && !layers.inert && s.textAsk.tag === "NoTextAsk"
    && (s.assistant === "Bar" || paired);
  const catalogApps = showingApps ? h.installed.apps.flatMap((id) => {
    const app = known.apps.get(id);
    return app && !isAlphaSuitePackage(app.packageName) ? [drawerApp(id, app)] : [];
  }) : [];
  // spec/app/home/index.md, "Apps also lists Alpha's own apps that are not on Home, and opens one as its tile would"
  const ownApps: DrawerApp[] = showingApps ? Home.drawerViews(h, s).map((view) => {
    const Glyph = views[view].icon;
    return { id: `view:${view}`, label: views[view].label, packageName: "", icon: <Glyph className="size-7.5" /> };
  }) : [];
  const opening = h.handoff.ask.tag !== "Shade" && h.handoff.attempt.outcome === "Sent" ? h.handoff.ask.app : undefined;
  const selected = drawer.state;
  const menuApp = selected?.menu;
  const act = (event: AppsInput) => {
    if (!drawerActive) return;
    void runtime.runPromise(actInApps(s.route, paired, event)).then((accepted) => {
      if (accepted && event.type === "openMenu") void alpha.runtime.runPromise(feel("LongPress"));
    });
  };
  const menu: AppsDrawerProps["menu"] = drawerActive && selected && menuApp && catalogApps.some(({ id }) => id === menuApp) ? {
    app: menuApp,
    actions: {
      onHome: h.tiles.favourites.some((tile) => tile.tag === "Installed" && tile.app === menuApp),
      add: home.can({ type: "pinInstalled", app: menuApp, shell: s, drawer: selected }, owner)
        ? () => { void runtime.runPromise(chooseApp(menuApp, "Pin", s.route, paired)); } : undefined,
      info: home.can({ type: "showAppInfo", app: menuApp, shell: s, drawer: selected, now: untimed }, owner)
        ? () => { void runtime.runPromise(chooseApp(menuApp, "Info", s.route, paired)); } : undefined,
      close: () => { if (drawer.can({ type: "closeMenu" })) act({ type: "closeMenu" }); },
    },
  } : undefined;
  const fieldUpdate = { type: "handOff", page: "General", target: "FieldSystemUpdate", channel: "", at: untimed } as const;
  const bareHome = !h.editing && !showingApps && s.trail.length === 0 && layers !== undefined
    && !layers.inert && s.assistant === "Bar" && s.textAsk.tag === "NoTextAsk";
  const dismissPlan = { type: "dismissHomeNotice" } as const;
  const planNotice = bareHome && plan.state !== "NoNotice" && plan.can(dismissPlan)
    ? { kind: plan.state, onDismiss: () => { void plan.send(dismissPlan); } } : undefined;
  const enableUpdates = bareHome && updateAction === "EnableSystemUpdates" && Home.onPhone(h) && android.can(fieldUpdate)
    ? () => { void android.send(fieldUpdate); } : undefined;
  const deck = (
    <HomeScreen
      launcher={h.host === "AsLauncher"}
      onEnableSystemUpdates={enableUpdates}
      planNotice={planNotice}
      cards={Home.showsCards(h) ? day : []}
      tiles={tiles}
      cardsInert={s.assistant !== "Bar" && (!alongside || h.editing)}
      drawerInert={s.assistant !== "Bar" && !alongside}
      covered={h.editing && !editVisible}
      held={s.trail.length > 0}
      editing={editing || (h.editing && addLayer !== undefined)}
      portraitEditBar={portraitEditBar}
      tileGestureScope={h.editing ? `${s.route}:${editVisible}:${editing}:${canvas.width}:${canvas.visible}` : "home"}
      onPressTile={pressTile}
      onOpenTile={openTile}
      onOpenDrawer={Home.offersDrawer(h) ? openDrawer : undefined}
      onBeginEditing={editVisible && can(beginEditing) ? startEditing : undefined}
      hold={hold}
      onRemoveTile={mayEdit ? (id) => offered({ type: "removeFromHome", tile: tileOf(id), shell: s, beside: alongside })?.() : undefined}
      onMoveTile={mayEdit ? ({ id, onto, behind }) => offered({ type: "moveTile", tile: tileOf(id), onto: tileOf(onto), behind, shell: s, beside: alongside })?.() : undefined}
      scrollRef={homeScroller}
      onShowHidden={onShowHidden}
      onDone={onDone}
      notice={notice}
      adding={addLayer !== undefined}
      addVisit={addLayer}
      addInFrame={addBeside === undefined ? undefined : mount?.frame}
      hidden={Home.hiddenApps(h, s).map((view) => tileItem({ tag: "Own", view }, known.apps))}
      onAddToHome={onAddToHome}
      onCloseAdding={closeAdding}
    />
  );
  return (
    <>
      <div inert={showingApps || undefined} className="flex min-h-0 flex-1 flex-col">
        {deck}
      </div>
      {showingApps && (
        <AppsDrawer apps={[...ownApps, ...catalogApps]} query={drawer.state?.query ?? ""}
          catalog={h.installed.read.status === "Failed" ? "unavailable" : h.installed.read.status === "Loaded" ? "ready" : "reading"}
          opening={opening} notice={notice} hold={hold} menu={menu} modal={!paired} inactive={!drawerActive}
          onSearch={(query) => {
            // spec/app/home/drawer.md, "Story: Find an installed app by name"
            const event = { type: "search", query, open: showingApps } as const;
            if (drawer.can(event)) act(event);
          }}
          onClose={() => { if (drawerActive) void runtime.runPromise(closeApps(s.route, paired)); }}
          onOpen={(app) => {
            const tile = app.startsWith("view:") ? tileOf(app) : undefined;
            if (tile?.tag !== "Own") act({ type: "openApp", app, now: untimed });
            else if (drawerActive) void runtime.runPromise(openOwnInApps(tile.view, s.route, paired));
          }}
          onOpenMenu={drawerActive ? (app) => {
            const event = { type: "openMenu", app, open: showingApps, listed: catalogApps.map(({ id }) => id) } as const;
            if (drawer.can(event)) act(event);
          } : undefined}
          onRetry={drawerActive && can({ type: "tryAgain", shell: s }) ? () => act({ type: "tryAgain", shell: s }) : undefined} />
      )}
    </>
  );
}
