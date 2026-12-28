// spec/app/shell/index.md, "Story: Move between Home and the apps"; spec/app/shell/index.md, "On Phone, Messages and Contacts the app's own bar stands in for Ask Alpha's bar at rest, and Core stows Ask Alpha to a pill beside it, until Ask Alpha rises"; spec/app/shell/gestures.md, "A swipe travels more than 46 points; a sideways one from within 30 points of a side edge, towards the middle, is Back"; spec/app/shell/gestures.md, "On the launcher a swipe up from the bottom bar goes Home; nothing else is a shell swipe"; spec/app/shell/layers.md, "The page under a layer or a hold takes no touch, and a covering layer or a hold takes none for Ask Alpha either"; spec/app/update/page.md, "A page that was not mounted mounts its editors only once no update is pending"; spec/app/assistant/dock.md, "The composer sits on the bottom of the canvas frame, which ends at the keyboard while it covers the composer, and is never lifted again"
import { Alert, AppHeader, EmptyState, SHEET_EASE, StartupMark, cn, pageMark } from "@repo/ui";
import { Effect, Option, Stream } from "effect";
import { type MouseEvent, type PointerEvent, type ReactNode, type SyntheticEvent, type TouchEvent, useCallback, useMemo, useRef, useState, useSyncExternalStore } from "react";
import { useMachineSelector as useComms } from "../gen/app__phone__comms.react.ts";
import * as ClockView from "../gen/app__clock.effect.vibe";
import type { Comms } from "../gen/app__phone__comms.ts";
import * as Pages from "../gen/app__settings.effect.vibe";
import { Machine as ShellMachine } from "../gen/app__shell.effect.vibe";
import { useMachine } from "../gen/app__shell.react.ts";
import { type Shell, type View, adjacentAskSheet, available, initial as initialShell } from "../gen/app__shell.ts";
import { useMachineSelector as useCanvas } from "../gen/app__shell__keyboard.react.ts";
import type { Canvas } from "../gen/app__shell__keyboard.ts";
import { useMachineSelector as useLayers } from "../gen/app__shell__layers.react.ts";
import { type Layers, assistantInert, pageInert, takesBack } from "../gen/app__shell__layers.ts";
import { useMachineSelector as useAccess } from "../gen/app__startup__access.react.ts";
import { type Access, completed as accessCompleted, coveredAt as accessCoveredAt, panel as accessPanel } from "../gen/app__startup__access.ts";
import { barHeight, edge, swipe } from "../gen/app__shell__gestures.ts";
import { useMachineSelector as usePage } from "../gen/app__update__page.react.ts";
import { type Page, dialogShown, editorsMounted } from "../gen/app__update__page.ts";
import { accountSections } from "./account/sections.vibe";
import { MapsContext, parseMapsDirections } from "./assistant/maps-context.vibe";
import { BrowserFrames } from "./browser/BrowserFrames.tsx";
import { showClockTab } from "./clock/clock.vibe";
import { OverlayControlBanner } from "./control/ControlBanner.tsx";
import { FilesPlaces, parseFilesPlace } from "./files/places.vibe";
import { photosTabs } from "./photos/places.vibe";
import { browserLibrary } from "./browser/places.vibe";
import { addLayerAt } from "./home/addHome.vibe";
import { MessagingBridge } from "./messaging/bridge.vibe";
import { noteSubjects, notesSelection } from "./notes/selection.vibe";
import { coarsePointer, desktopPreview, landscapeHomeInput, watchPrimaryPointer } from "./shell/canvas.vibe";
import {
  type AlphaIntentDetail,
  type AlphaIntentResult,
  DEFAULT_CONTEXT_LEASE_MS,
  dismissOverlayHost,
  finishAppTask,
  launchSiblingApp,
  publishForegroundContext,
  watchAppSurface,
  watchOverlaySurface,
} from "./platform/contextBridge.vibe";
import { native } from "./platform/device.vibe";
import type { Booted } from "./boot.tsx";
import type { Alpha } from "./runtime/area.tsx";
import { shallow } from "./runtime/ui.tsx";
import { versions } from "./settings/build.ts";
import { AppBack, SurfaceProvider } from "./shell/AppBack.tsx";
import { measureChrome, watchChrome } from "./shell/chrome.vibe";
import { launcherHeaderTop } from "./shell/launcherFrame.ts";
import { cameraCaptureDrawn } from "./assistant/screen-dom.ts";
import { exposeSuiteWebScreen } from "./assistant/suite-web-screen.ts";
import { AssistantHost, ShellLayerHost } from "./shell/ShellLayerHost.tsx";
import { home, taking } from "./shell/shell.vibe";
import { followFront } from "./shell/tasks.vibe";
import { isCommsView, viewHasHeader, views } from "./shell/views.tsx";
import { StandaloneView, type AlphaSurface, drawnView } from "./surface.ts";
import { canLeaveSignInStep, SignIn, useFirstRun } from "./startup/SignIn.tsx";
import { AccessWalkthrough } from "./startup/SettingsAccess.tsx";
import { firstFrame } from "./startup/cover.vibe";
import { LaunchFailure } from "./LaunchFailure.tsx";

export interface AppProps {
  /** Alpha as boot.tsx opened it: the root runtime, and every screen at its place. */
  alpha: Booted;
}

type StartedSwipe = {
  id: number;
  x: number;
  y: number;
  width: number;
  height: number;
  across: number;
  down: number;
  owner: string;
  touch?: {
    target: Element;
    identifier?: number;
    pointerCanceled?: true;
    scrolled: () => boolean;
  };
};

/** What App reads of the canvas: the height above the keyboard only while the keyboard covers the page. */
const frameOf = (canvas: Canvas | undefined) => canvas && {
  launcher: canvas.launcher, landscape: canvas.landscape, covered: canvas.covered, visible: canvas.covered ? canvas.visible : 0,
  voice: canvas.voice, landscapeInput: landscapeHomeInput(canvas),
};

/** What App reads of the layers: the layers themselves only while the page under them takes no touch, where a Home sheet beside Ask Alpha is looked for. */
const layersOf = (layers: Layers | undefined) => layers && {
  pageInert: pageInert(layers), assistantInert: assistantInert(layers), takesBack: takesBack(layers), held: pageInert(layers) ? layers : undefined,
};

const pageOf = (page: Page | undefined) => page && { dialogShown: dialogShown(page), editorsMounted: editorsMounted(page) };

const accessOf = (access: Access | undefined) => access && {
  begun: access.begun, completed: accessCompleted(access), allSet: access.finish.allSet, panel: accessPanel(access),
};

const emergencyOf = (comms: Comms | undefined) => comms?.emergency === true;

/** Where the staged app slides in from when Alpha's sheet stays open across a switch of communications apps. */
type StageSide = "left" | "right";

/** The app layer as the apps share it: the view on top, its trail's length, and whether it is still rising over Home. */
type Risen = { view: View | undefined; depth: number; overHome: boolean; slide?: { side: StageSide; from: View | undefined; to: View | undefined } };

/** Stage slide animation: 18% in from the side at 0.4 opacity, 0.42 s on the sheet's curve. */
function slideStage(layer: HTMLElement, side: StageSide) {
  if (typeof layer.animate !== "function" || window.matchMedia?.("(prefers-reduced-motion: reduce)").matches === true) return;
  layer.animate(
    [{ transform: `translateX(${side === "left" ? "18%" : "-18%"})`, opacity: 0.4 }, { transform: "none", opacity: 1 }],
    { duration: 420, easing: SHEET_EASE },
  );
}

/**
 * The one layer the apps share, over `shell`: whether Home still shows under an app rising from it, the callback that holds the layer,
 * which slides a switch of communications apps in while Ask Alpha rests at its sheet in portrait, unless an emergency call
 * is live, and ends the rise when it is cancelled, what ends the rise, and the capture handler that notes a return to
 * Phone chosen from the tabs on its Contacts tab.
 */
function useAppLayer(shell: Shell | undefined, showing: View | undefined, landscape: boolean, emergency: boolean) {
  const [risen, setRisen] = useState<Risen>({ view: undefined, depth: 0, overHome: false });
  // spec/app/shell/index.md, "Opening another communications app from the stage keeps Ask Alpha open": only a tab other than Contacts, chosen on Contacts, returns to Phone, and the mark lasts until the view next changes.
  const tabReturnRef = useRef(false);
  const markedLayerRef = useRef<HTMLDivElement | null>(null);
  const slidRef = useRef<Risen["slide"]>(undefined);
  const slide = risen.slide;
  const risenOver = useCallback(() => setRisen((was) => ({ ...was, overHome: false })), []);
  // spec/app/shell/index.md, "Opening another communications app from the stage keeps Ask Alpha open": Phone's own tabs on its Contacts tab swap at once.
  const holdLayer = useCallback((node: HTMLDivElement | null) => {
    if (!node) return;
    // spec/app/shell/index.md, "Opening another communications app from the stage keeps Ask Alpha open": going Home takes the layer away, so a layer drawn again after Home holds no mark from before it.
    if (markedLayerRef.current !== node) {
      markedLayerRef.current = node;
      tabReturnRef.current = false;
    }
    if (slide !== undefined && slidRef.current !== slide) {
      slidRef.current = slide;
      const fromTabs = slide.from === "Contacts" && slide.to === "Phone" && tabReturnRef.current;
      if (!fromTabs) slideStage(node, slide.side);
    }
    if (showing !== "Contacts") tabReturnRef.current = false;
    // spec/app/shell/index.md, "The shell holds the apps opened on the way here, the Apps drawer, how far Ask Alpha is raised, and what this phone admits": Home shows under a rising app until the rise is over, ended or stopped early.
    const stopped = (event: Event) => { if (event.target === node) risenOver(); };
    node.addEventListener("animationcancel", stopped);
    return () => node.removeEventListener("animationcancel", stopped);
  }, [showing, slide, risenOver]);
  if (shell !== undefined && risen.view !== showing) {
    // spec/app/shell/index.md, "Opening another communications app from the stage keeps Ask Alpha open": an emergency call is never staged.
    const staged = shell.assistant === "Sheet" && !landscape && !emergency && isCommsView(risen.view) && isCommsView(showing);
    const depth = shell.trail.length;
    setRisen({ view: showing, depth, overHome: risen.view === undefined || risen.overHome, slide: staged ? { side: depth < risen.depth ? "right" : "left", from: risen.view, to: showing } : undefined });
  }
  const choosing = (event: SyntheticEvent<HTMLElement>, keep: boolean) => {
    const target = event.target;
    const tab = target instanceof Element ? target.closest("[data-alpha-phone-tab]") : null;
    if (tab !== null) tabReturnRef.current = showing === "Contacts" && tab.getAttribute("data-alpha-phone-tab") !== "contacts";
    else if (!keep) tabReturnRef.current = false;
  };
  return { overHome: risen.view === showing && risen.overHome, holdLayer, risenOver, choosing };
}

/** A swipe can belong to the shell only while the touched surface has not panned. */
function touchScroll(target: Element, shell: HTMLElement) {
  const vertical: { element: Element; top: number }[] = [];
  for (let element: Element | null = target; element && element !== shell; element = element.parentElement) {
    const style = getComputedStyle(element);
    const touchAction = style.touchAction ?? "";
    if (touchAction === "none" || /pan-(x|left|right)/.test(touchAction)
      || ((style.overflowX === "auto" || style.overflowX === "scroll") && element.scrollWidth > element.clientWidth)) return;
    if ((style.overflowY === "auto" || style.overflowY === "scroll") && element.scrollHeight > element.clientHeight) {
      vertical.push({ element, top: element.scrollTop });
    }
  }
  return () => vertical.some(({ element, top }) => element.scrollTop !== top);
}

/**
 * The shell's swipes on `main`. Where `main` fills the window, as on the phone, `fills` gives its height, and a press
 * clear of its edges is let go before the page is measured.
 */
function useShellSwipe(alpha: Alpha, blocked: boolean, launcher: boolean, owner: string, fills: { height?: number } | undefined) {
  const startedRef = useRef<StartedSwipe | undefined>(undefined);
  const suppressClickRef = useRef(false);
  const finishSwipe = (from: StartedSwipe, element: HTMLElement, clientX: number, clientY: number, claim?: () => void) => {
    if (from.owner !== owner || from.touch?.scrolled()) return;
    const box = element.getBoundingClientRect();
    if (element.offsetWidth !== from.width || element.offsetHeight !== from.height) return;
    const dx = Math.round((clientX - box.left) * from.across) - from.x;
    const dy = Math.round((clientY - box.top) * from.down) - from.y;
    const went = swipe(launcher, from.width, from.height, from.x, from.y, dx, dy);
    if (went === "SwipeBack") {
      suppressClickRef.current = true;
      claim?.();
      void alpha.back();
    } else if (went === "SwipeHome") {
      suppressClickRef.current = true;
      claim?.();
      void alpha.runtime.runPromise(home());
    }
  };
  return {
    onPointerDown: (event: PointerEvent<HTMLElement>) => {
      suppressClickRef.current = false;
      if (blocked || !event.isPrimary || event.button !== 0 || event.defaultPrevented) return;
      startedRef.current = undefined;
      const target = event.target;
      if (target instanceof Element && target.closest("input, textarea, select, [contenteditable]:not([contenteditable=false]), [data-alpha-own-gesture]")) return;
      if (fills && event.clientX >= edge && event.clientX <= window.innerWidth - edge
        && (!launcher || event.clientY <= (fills.height ?? window.innerHeight) - barHeight)) return;
      const element = event.currentTarget;
      const box = element.getBoundingClientRect();
      const width = element.offsetWidth;
      const height = element.offsetHeight;
      if (box.width <= 0 || box.height <= 0 || width <= 0 || height <= 0) return;
      const across = width / box.width;
      const down = height / box.height;
      const x = Math.round((event.clientX - box.left) * across);
      const y = Math.round((event.clientY - box.top) * down);
      if (x >= edge && x <= width - edge && (!launcher || y <= height - barHeight)) return;
      const from: StartedSwipe = { id: event.pointerId, x, y, width, height, across, down, owner };
      if (event.pointerType === "touch" && target instanceof Element) {
        const scrolled = touchScroll(target, element);
        if (!scrolled) return;
        from.touch = { target, scrolled };
      }
      startedRef.current = from;
    },
    onPointerUp: (event: PointerEvent<HTMLElement>) => {
      const from = startedRef.current;
      if (!event.isPrimary || from?.id !== event.pointerId) return;
      startedRef.current = undefined;
      if (!event.defaultPrevented && !blocked) finishSwipe(from, event.currentTarget, event.clientX, event.clientY, () => event.preventDefault());
    },
    onPointerCancel: (event: PointerEvent<HTMLElement>) => {
      const from = startedRef.current;
      if (from?.id !== event.pointerId) return;
      if (from.touch?.identifier !== undefined) from.touch.pointerCanceled = true;
      else startedRef.current = undefined;
    },
    onTouchStart: (event: TouchEvent<HTMLElement>) => {
      const touch = startedRef.current?.touch;
      if (!touch) return;
      if (event.defaultPrevented || event.touches.length !== 1 || touch.target !== event.target) {
        startedRef.current = undefined;
        return;
      }
      touch.identifier = event.touches[0]?.identifier;
    },
    onTouchEnd: (event: TouchEvent<HTMLElement>) => {
      const from = startedRef.current;
      if (!from?.touch?.pointerCanceled) return;
      startedRef.current = undefined;
      if (event.defaultPrevented || event.touches.length !== 0 || blocked) return;
      const ended = Array.from(event.changedTouches).find((touch) => touch.identifier === from.touch?.identifier);
      if (ended) finishSwipe(from, event.currentTarget, ended.clientX, ended.clientY);
    },
    onTouchCancel: () => { if (startedRef.current?.touch) startedRef.current = undefined; },
    onClickCapture: (event: MouseEvent<HTMLElement>) => {
      if (!suppressClickRef.current) return;
      suppressClickRef.current = false;
      if (!event.isTrusted || event.detail === 0) return;
      event.preventDefault();
      event.stopPropagation();
    },
  };
}

function useSurfaceHost(alpha: Alpha) {
  const machine = useMachine(alpha.runtime);
  const layers = useLayers(alpha.runtime, layersOf, shallow);
  const canvas = useCanvas(alpha.runtime, frameOf, shallow);
  const phone = native();
  const [portalNode, setPortalNode] = useState<HTMLElement | null>(null);
  return { ...machine, layers, canvas, phone, portalNode, setPortalNode };
}

/**
 * A ref that tells Alpha's Android host, on the page's root while the element is drawn, whether the page takes Back:
 * standalone Android apps can also take Back through their mounted view before leaving the task.
 */
function backMark(canGoBack: boolean) {
  return (node: HTMLElement | null) => {
    const root = node?.ownerDocument.documentElement;
    if (!root) return;
    root.dataset.alphaCanGoBack = String(canGoBack);
    return () => { delete root.dataset.alphaCanGoBack; };
  };
}

const markPreviewed = pageMark("alpha-previewed");

function SurfaceChrome({ alpha, setPortalNode, canGoBack, topBanner }: {
  readonly alpha: Alpha;
  readonly setPortalNode: (node: HTMLElement | null) => void;
  readonly canGoBack: boolean;
  readonly topBanner?: ReactNode;
}) {
  const markBack = useMemo(() => backMark(canGoBack), [canGoBack]);
  return (
    <>
      <div ref={markBack} data-alpha-top-alerts="" className="pointer-events-none fixed inset-x-0 top-[var(--alpha-safe-top)] z-alert mx-auto flex max-w-103 flex-col gap-2 px-3 pt-2 *:pointer-events-auto">
        {topBanner}
        {alpha.slot("overlay")}
      </div>
      {alpha.slot("notice")}
      <div ref={setPortalNode} data-alpha-portal-root="" className="contents" />
    </>
  );
}

/** Transparent system-wide Ask Alpha overlay surface hosted inside `AlphaVoiceInteractionSession`. */
function OverlaySurface({ alpha }: { readonly alpha: Alpha }) {
  const { state, cause, can, layers, canvas, phone, portalNode, setPortalNode } = useSurfaceHost(alpha);
  const canGoBack = state !== undefined && cause === undefined
    && (can({ type: "goBack" }) || state.textAsk.tag === "TextAskVisit" || (layers !== undefined && layers.takesBack));
  const dismissBackdrop = useCallback((event: MouseEvent<HTMLElement>) => {
    if (event.target === event.currentTarget) void alpha.runtime.runPromise(dismissOverlayHost());
  }, [alpha]);
  const overlayRef = useCallback((node: HTMLElement | null) => {
    if (!node) return;
    const stopChrome = watchChrome(node, (event) => { void alpha.runtime.runPromise(measureChrome(event)); });
    const stopOverlay = watchOverlaySurface(node);
    const unmark = pageMark("alpha-surface-overlay")(node);
    return () => {
      unmark?.();
      stopOverlay();
      stopChrome();
    };
  }, [alpha]);
  return (
    <ShellLayerHost alpha={alpha} portalContainer={portalNode}>
      <main
        ref={overlayRef}
        data-alpha-surface="overlay"
        data-alpha-native={phone ? "" : undefined}
        onClick={dismissBackdrop}
        style={canvas?.covered ? { height: canvas.visible } : undefined}
        className="pointer-events-none relative mx-auto flex h-dvh w-full flex-col overflow-hidden bg-transparent font-sans text-base text-foreground *:pointer-events-auto"
      >
        <div
          data-alpha-assistant-host=""
          ref={pageMark("alpha-assistant-shown")}
          onClick={dismissBackdrop}
          className="relative flex min-h-0 flex-1 flex-col justify-end [&>:is([data-alpha-detent],[data-alpha-ghost])]:absolute [&>:is([data-alpha-detent],[data-alpha-ghost])]:inset-x-0 [&>:is([data-alpha-detent],[data-alpha-ghost])]:bottom-0 [&>:is([data-alpha-detent],[data-alpha-ghost])]:max-w-none"
          inert={cause !== undefined || (layers !== undefined && layers.assistantInert)}
        >
          {alpha.slot("assistant")}
        </div>
        <SurfaceChrome alpha={alpha} setPortalNode={setPortalNode} canGoBack={canGoBack} topBanner={<OverlayControlBanner alpha={alpha} />} />
      </main>
    </ShellLayerHost>
  );
}

function parseIntentPayload(raw: string): Record<string, unknown> {
  if (raw.trim().length === 0) return {};
  try {
    const parsed: unknown = JSON.parse(raw);
    return typeof parsed === "object" && parsed !== null && !Array.isArray(parsed)
      ? (parsed as Record<string, unknown>)
      : {};
  } catch {
    return {};
  }
}

async function handleSettingsViewIntent(
  alpha: Alpha,
  detail: AlphaIntentDetail,
  payload: Record<string, unknown>,
): Promise<AlphaIntentResult> {
  if (payload.chats === true) {
    const [{ default: assistant }, { listedChats }] = await Promise.all([import("./assistant/index.tsx"), import("./assistant/views.vibe")]);
    const listed = await assistant.runtime(alpha).runPromise(listedChats());
    return { switched: listed, result: { view: "Settings", uri: detail.uri, chats: listed } };
  }
  if (payload.updates === true) {
    const [{ settingsSection }, { checkFromAgent }] = await Promise.all([import("./assistant/views.vibe"), import("./update/agent.vibe")]);
    const opened = await alpha.runtime.runPromise(Effect.andThen(settingsSection(undefined), checkFromAgent()));
    return opened
      ? { switched: true, result: { view: "Settings", uri: detail.uri, updates: true } }
      : { switched: false, errorCode: "UpdatesUnavailable" };
  }
  const accountView = typeof payload.accountView === "string" ? payload.accountView : undefined;
  const accountSection = accountView === undefined ? undefined : accountSections.get(accountView);
  if (accountSection !== undefined) {
    const [{ accountRuntime }, { showSection }] = await Promise.all([import("./account/index.tsx"), import("./account/agent.vibe")]);
    const opened = await accountRuntime(alpha).runPromise(showSection(accountSection));
    return { switched: opened, result: { view: "Settings", uri: detail.uri, opened, accountView } };
  }
  const section = typeof payload.section === "string" ? payload.section : undefined;
  if (section !== undefined && section.length > 0) {
    const parsed = Pages.parseEvent({ type: "openSection", page: section });
    if (parsed?.type !== "openSection") return { switched: false, errorCode: "SettingsSectionUnavailable" };
    const { settingsSection } = await import("./assistant/views.vibe");
    const opened = await alpha.runtime.runPromise(settingsSection(parsed.page));
    return opened
      ? { switched: true, result: { view: "Settings", uri: detail.uri, section: parsed.page } }
      : { switched: false, errorCode: "SettingsSectionUnavailable" };
  }
  if (payload.plainSettings === true) {
    const { settingsSection } = await import("./assistant/views.vibe");
    await alpha.runtime.runPromise(settingsSection(undefined));
  }
  return { switched: true, result: { view: "Settings", uri: detail.uri } };
}

async function handleAppViewIntent(
  alpha: Alpha,
  view: View,
  detail: AlphaIntentDetail,
  surface: HTMLElement,
): Promise<AlphaIntentResult> {
  const payload = parseIntentPayload(detail.payloadJson);
  if (view === "Messages" && (detail.uri.startsWith("alpha://messages/compose") || payload.action === "compose")) {
    if (detail.uri !== "alpha://messages/compose" || payload.view !== view || payload.action !== "compose"
      || (payload.from !== "Contacts" && payload.from !== "Phone") || typeof payload.to !== "string"
      || !/^\+?[0-9]{3,20}$/u.test(payload.to) || Object.keys(payload).length !== 4) {
      return { switched: false, errorCode: "IntentFailed" };
    }
    const { receiveMessageAddress } = await import("./messages/composer.vibe");
    const addressed = await alpha.runtime.runPromise(receiveMessageAddress(payload.to));
    return addressed ? { switched: true, result: { view, addressed } } : { switched: false, errorCode: "DraftUnavailable" };
  }
  if (view === "Messages" && (payload.messagesFilter === "UnreadThreads" || payload.messagesFilter === "AllThreads")) {
    const { showMessagesFilter } = await import("./messages/agent.vibe");
    const messagesFilter = payload.messagesFilter;
    const shown = await alpha.runtime.runPromise(showMessagesFilter(messagesFilter));
    if (shown) {
      return { switched: true, result: { view, uri: detail.uri, messagesFilter } };
    }
    return { switched: false, errorCode: "MessagesFilterUnavailable" };
  }
  if (view === "Clock" && payload.clockTab !== undefined) {
    const selected = ClockView.parseEvent({ type: "selectTab", tab: payload.clockTab });
    if (selected?.type === "selectTab" && await alpha.runtime.runPromise(Effect.flatMap(ClockView.Machine, (clock) => showClockTab(clock, selected.tab)))) {
      return { switched: true, result: { view, uri: detail.uri, clockTab: selected.tab } };
    }
    return { switched: false, errorCode: "ClockTabUnavailable" };
  }
  if (view === "Reminders" && (payload.reminderForm === "new" || payload.reminderForm === "lists")) {
    const { agentNewReminder, agentReminderLists } = await import("./reminders/agent.vibe");
    const reminderForm = payload.reminderForm;
    const opened = await alpha.runtime.runPromise(reminderForm === "new" ? agentNewReminder() : agentReminderLists());
    if (opened) {
      return { switched: true, result: { view, uri: detail.uri, reminderForm } };
    }
    return { switched: false, errorCode: reminderForm === "new" ? "ReminderFormUnavailable" : "ReminderListsUnavailable" };
  }
  if (view === "Notes") {
    const target = typeof payload.target === "object" && payload.target !== null
      ? (payload.target as Record<string, unknown>)
      : undefined;
    const noteId = typeof target?.noteId === "string"
      ? target.noteId
      : typeof payload.noteId === "string" ? payload.noteId : undefined;
    if (noteId !== undefined && noteId.length > 0) {
      const { agentOpen } = await import("./notes/agent.vibe");
      const turn = detail.ticket > 0 ? detail.ticket : 1;
      const opened = await alpha.runtime.runPromise(agentOpen(noteId, { turn, current: turn, sensitive: false }));
      return {
        switched: true,
        result: { view, uri: detail.uri, opened, ...(opened && target !== undefined ? { shown: target } : {}) },
      };
    }
  }
  if (view === "Browser" && Object.hasOwn(payload, "url")) {
    if (payload.view !== view || typeof payload.url !== "string" || payload.url.length === 0) {
      return { switched: false, errorCode: "IntentFailed" };
    }
    const url = payload.url;
    if (payload.action === "browser_open" && typeof payload.atOnce === "boolean") {
      const [{ default: browser }, { openAgentPage }] = await Promise.all([
        import("./browser/index.tsx"),
        import("./browser/agent.vibe"),
      ]);
      const accepted = await browser.runtime(alpha).runPromise(openAgentPage({
        operation: { type: "browser_navigate", url },
        atOnce: payload.atOnce,
        current: Effect.succeed(true),
      }));
      return { switched: accepted, result: { view, uri: detail.uri, opened: accepted && payload.atOnce } };
    }
    if (payload.action === "open_link" && (payload.from === "Inbox" || (payload.from === "Messages" && detail.uri === "alpha://browser/open"))) {
      const [{ default: browser }, { openMessageLink }] = await Promise.all([
        import("./browser/index.tsx"),
        import("./browser/browser.vibe"),
      ]);
      const opened = await browser.runtime(alpha).runPromise(openMessageLink(url, "Ask Alpha"));
      return { switched: opened, result: { view, uri: detail.uri, opened } };
    }
    return { switched: false, errorCode: "IntentFailed" };
  }
  if (view === "Browser" && Object.hasOwn(payload, "browserLibrary")) {
    const section = typeof payload.browserLibrary === "string" ? browserLibrary.get(payload.browserLibrary) : undefined;
    if (payload.view !== view || detail.claimId.length === 0 || section === undefined) {
      return { switched: false, errorCode: "IntentFailed" };
    }
    const [{ default: browser }, { showLibrary }] = await Promise.all([
      import("./browser/index.tsx"),
      import("./browser/library.vibe"),
    ]);
    const switched = await browser.runtime(alpha).runPromise(showLibrary(section, Effect.succeed(true)));
    return { switched, result: { view, uri: detail.uri, ...(switched ? { browserLibrary: payload.browserLibrary } : {}) } };
  }
  if (view === "Photos" && detail.uri === "alpha://photos/camera-capture") {
    if (detail.claimId.length === 0 || detail.claimId !== detail.nonce) {
      return { switched: false, errorCode: "CameraCaptureUnavailable" };
    }
    const [{ default: photos }, { drawBorrowedCameraCapture }] = await Promise.all([
      import("./photos/index.tsx"),
      import("./photos/viewer.vibe"),
    ]);
    const drawn = await photos.runtime(alpha).runPromise(drawBorrowedCameraCapture(
      detail.claimId, (kind, source) => surface.isConnected
        && surface.ownerDocument.visibilityState === "visible"
        && cameraCaptureDrawn(surface, kind === "video" ? "Clip" : "Still", source),
    ));
    return drawn
      ? { switched: true, result: { cameraCapture: "drawn" } }
      : { switched: false, errorCode: "CameraCaptureUnavailable" };
  }
  if (view === "Photos" && Object.hasOwn(payload, "photoTab")) {
    const photoTab = payload.photoTab;
    if (payload.view !== view || detail.claimId.length === 0 || typeof photoTab !== "string") {
      return { switched: false, errorCode: "IntentFailed" };
    }
    const [{ default: photos }, { showTab }] = await Promise.all([
      import("./photos/index.tsx"),
      import("./photos/tabs.vibe"),
    ]);
    const tab = photosTabs.get(photoTab);
    if (tab === undefined) return { switched: false, errorCode: "IntentFailed" };
    const switched = await photos.runtime(alpha).runPromise(showTab(tab));
    return { switched, result: { view, uri: detail.uri, ...(switched ? { photoTab } : {}) } };
  }
  if (view === "Files" && payload.filesPlace !== undefined) {
    const place = Option.getOrUndefined(parseFilesPlace(payload.filesPlace));
    const shown = detail.claimId.length > 0 && place !== undefined && await alpha.runtime.runPromise(
      Effect.flatMap(FilesPlaces, (files) => files.show(place, Effect.succeed(true))),
    );
    return shown ? { switched: true, result: { filesPlace: place } } : { switched: false, errorCode: "FilesPlaceUnavailable" };
  }
  if (view === "Files" && detail.uri === "alpha://files/downloads" && payload.section === "downloads") {
    const shown = await alpha.runtime.runPromise(
      Effect.flatMap(FilesPlaces, (files) => files.show("Downloads", Effect.succeed(true))),
    );
    return shown ? { switched: true, result: { filesPlace: "Downloads" } } : { switched: false, errorCode: "FilesPlaceUnavailable" };
  }
  if (view === "Drive" && (typeof payload.fileId === "string" || typeof payload.folderId === "string")) {
    const [{ default: drive }, { openDriveTarget }] = await Promise.all([
      import("./drive/index.tsx"),
      import("./drive/agent-shell.vibe"),
    ]);
    const opened = await drive.runtime(alpha).runPromise(openDriveTarget({
      ...(typeof payload.fileId === "string" ? { fileId: payload.fileId } : {}),
      ...(typeof payload.folderId === "string" ? { folderId: payload.folderId } : {}),
    }));
    return opened
      ? { switched: true, result: { view, uri: detail.uri, opened: true } }
      : { switched: false, errorCode: "DriveTargetUnavailable" };
  }
  if (view === "Maps" && Object.hasOwn(payload, "mapsDirections")) {
    const directions = parseMapsDirections(payload.mapsDirections);
    if (payload.view !== view || detail.uri !== "alpha://maps/" || detail.claimId.length === 0 || detail.nonce.length === 0 || directions === undefined) {
      return { switched: false, errorCode: "IntentFailed" };
    }
    const answer = await alpha.runtime.runPromise(Effect.flatMap(MapsContext, (maps) =>
      maps.navigate?.(directions, true) ?? Effect.succeed(undefined),
    ));
    if (answer !== undefined && "status" in answer && (answer.status.state === "awaiting-confirmation" || answer.status.state === "awaiting-location" || answer.status.state === "selected")) {
      return { switched: true, result: { mapsDirections: answer.status.state } };
    }
    return { switched: false, errorCode: "MapsDirectionsUnavailable" };
  }
  if (view === "Settings") return handleSettingsViewIntent(alpha, detail, payload);
  return { switched: true, result: { view, uri: detail.uri } };
}

// spec/app/shell/index.md, "Phone and Messages exist only on an Alpha image, and Contacts only where that image admits it"
// spec/app/shell/index.md, "A standalone task keeps only its own app in its trail"
/** Standalone single-view surface packaged inside a suite Alpha app APK. */
function AppSurface({ alpha, view }: { readonly alpha: Alpha; readonly view: View }) {
  const { state, cause, send, layers, canvas, phone, portalNode, setPortalNode } = useSurfaceHost(alpha);
  const unavailable = !available(state ?? initialShell, view);
  const comms = !unavailable && isCommsView(view);
  const inert = cause !== undefined || (layers !== undefined && layers.pageInert);
  const hasStepBack = cause === undefined && layers !== undefined && layers.takesBack;
  const canGoBack = hasStepBack || (state !== undefined && cause === undefined && (state.trail.length > 1 || state.assistant !== "Bar"));
  const appRef = useCallback((node: HTMLElement | null) => {
    if (!node) return;
    const entered = unavailable ? undefined : send({ type: "standaloneInFront", view });
    const stopSuiteScreen = exposeSuiteWebScreen(node, view);
    const stopChrome = watchChrome(node, (event) => { void alpha.runtime.runPromise(measureChrome(event)); });
    const stopApp = watchAppSurface(view, async (detail) => {
      if (unavailable) return { switched: false, errorCode: "ViewUnavailable" };
      await entered;
      node.ownerDocument.defaultView?.dispatchEvent(new CustomEvent("alpha-view-intent", { detail }));
      return handleAppViewIntent(alpha, view, detail, node);
    });
    const appFiber = alpha.runtime.runFork(Effect.gen(function* () {
      const shell = yield* ShellMachine;
      const pages = yield* Pages.Machine;
      const bridge = yield* MessagingBridge;
      if (phone) yield* taking(`standalone:${view}`, async () => {
        const doc = node.ownerDocument;
        if (node.isConnected && node.hasAttribute("data-alpha-app-back") && doc.visibilityState === "visible"
          && doc.documentElement.dataset.alphaCanGoBack === "false") {
          await finishAppTask();
        }
        return true;
      });
      if (entered) yield* Effect.promise(() => entered);
      const syncSibling = Stream.runForEach(shell.changes, (state) => Effect.gen(function* () {
        const active = state.trail.at(-1);
        if (active === undefined || active === view || !available(state, view) || (yield* shell.get()).route !== state.route) return;
        yield* launchSiblingApp(active);
        yield* Effect.exit(shell.send({ type: "standaloneInFront", view }, (current) => current.route === state.route));
      }));
      const publishContext = Effect.gen(function* () {
        const pageState = yield* pages.get();
        const msgSnap = bridge.snapshot();
        const platform = view === "Telegram" ? "Telegram" : view === "Slack" ? "Slack" : view === "Signal" ? "Signal" : undefined;
        const msgCtx = platform === undefined ? undefined : msgSnap.contexts[platform];
        const sensitive = (view === "Settings" && Pages.sensitive(pageState))
          || (platform !== undefined && (msgCtx?.sensitive === true || msgCtx?.pane === "auth"));
        const note = !sensitive && view === "Notes" ? yield* notesSelection() : undefined;
        const selectedObject = note ?? (view === "Settings" ? { kind: "settings", id: pageState.page } : undefined);
        const snapshotJson = JSON.stringify({
          view,
          title: node.ownerDocument.title || view,
          ...(view === "Settings" ? { section: pageState.page } : {}),
          ...(selectedObject === undefined ? {} : { selectedObject }),
        });
        yield* publishForegroundContext({
          view,
          route: view === "Settings" ? `/${pageState.page.toLowerCase()}` : `/${view.toLowerCase()}`,
          snapshotJson,
          sensitive,
          leaseMs: DEFAULT_CONTEXT_LEASE_MS,
        });
      });
      const contextSources = [
        Stream.as(pages.changes, undefined),
        Stream.as(bridge.changes, undefined),
        Stream.as(noteSubjects, undefined),
      ];
      const syncContext = Effect.andThen(
        publishContext,
        Stream.runForEach(Stream.mergeAll(contextSources, { concurrency: "unbounded" }), () => publishContext),
      );
      yield* Effect.all([syncSibling, syncContext], { concurrency: "unbounded" });
    }));
    return () => {
      appFiber.interruptUnsafe();
      stopSuiteScreen?.();
      stopApp();
      stopChrome();
    };
  }, [alpha, phone, send, unavailable, view]);
  if (unavailable && state === undefined && cause === undefined) return <StartupMark className="fixed inset-0 z-sheet" />;
  return (
    <ShellLayerHost alpha={alpha} portalContainer={portalNode}>
      <main
        ref={appRef}
        data-alpha-surface="app"
        data-alpha-app-back={phone && !unavailable && cause === undefined && state?.trail.at(-1) === view ? "" : undefined}
        data-alpha-view={view}
        data-alpha-native={phone ? "" : undefined}
        style={canvas?.covered ? { height: canvas.visible } : undefined}
        className={cn(
          "relative mx-auto flex h-dvh w-full flex-col overflow-hidden bg-background font-sans text-base text-foreground [--alpha-call-inset-top:max(var(--alpha-native-inset-top,0px),env(safe-area-inset-top))] in-data-[alpha-camera-native]:bg-transparent in-data-[alpha-browser-under]:bg-transparent in-data-[alpha-browser-under]:bg-[linear-gradient(to_bottom,var(--background)_var(--alpha-browser-under-top),transparent_0_var(--alpha-browser-under-bottom),var(--background)_0),linear-gradient(to_right,var(--background)_var(--alpha-browser-under-left),transparent_0_var(--alpha-browser-under-right),var(--background)_0)] in-data-[alpha-call-strip-over]:pt-[calc(var(--alpha-call-inset-top)_+_4rem)]",
          view === "Camera" && "bg-camera-panel",
          !phone && "sm:pointer-fine:max-w-103 sm:pointer-fine:border-x sm:pointer-fine:border-border/60",
        )}
      >
        <div
          data-alpha-shell-page=""
          data-alpha-comms-stage={comms ? "" : undefined}
          className="relative flex min-h-0 min-w-0 flex-1 flex-col overflow-auto overscroll-contain in-data-[alpha-call-strip-over]:[--alpha-native-inset-top:0px] in-data-[alpha-call-strip-over]:[--alpha-safe-top:0px]"
          inert={inert}
        >
          {comms && alpha.slot("phone/stage")}
          {(unavailable || !viewHasHeader(view)) && <AppHeader
            title={views[view].label}
            leading={hasStepBack && <AppBack alpha={alpha} />}
            className={launcherHeaderTop}
          />}
          {unavailable ? <EmptyState role="status" title={`${views[view].label} unavailable on this device`}
            data-alpha-suite-layer={`${view.toLowerCase()}-image-unavailable`} data-alpha-suite-describe="notice"
            className="my-auto text-center">
            <p className="text-sm text-muted-foreground">This app requires the Alpha Phone system image.</p>
          </EmptyState> : <StandaloneView value={view}>{alpha.slot(`view:${view}`)}</StandaloneView>}
        </div>
        <SurfaceChrome alpha={alpha} setPortalNode={setPortalNode} canGoBack={canGoBack} />
      </main>
    </ShellLayerHost>
  );
}

/**
 * Alpha: Home, or the app on top of the trail under its title, with Back offered exactly when the rules allow it, and
 * over them Ask Alpha, whatever covers the screen, and the notices. Each screen is its area's, drawn at its place.
 * One startup cover, the white page with the Alpha mark, stays over it until what shows under it is ready, kept at one
 * place so its fade never starts over.
 * The apps share one layer: it rises over Home when an app opens
 * from Home, with Home showing under it until the rise ends or is cancelled; an app opened from another, and Back, swap
 * in it at once, except that while Ask Alpha rests at its sheet a switch of communications apps slides in.
 * @model spec/app/shell/index.md
 */
export function App({ alpha }: AppProps) {
  const resolved = alpha.surface;
  let content: ReactNode;
  switch (resolved.mode) {
    case "overlay":
      content = <OverlaySurface alpha={alpha} />;
      break;
    case "app":
      content = <AppSurface alpha={alpha} view={resolved.view} />;
      break;
    case "integrated":
    case "launcher":
      content = <IntegratedApp alpha={alpha} surface={resolved} />;
      break;
  }
  return <SurfaceProvider surface={resolved}>{content}</SurfaceProvider>;
}

function IntegratedApp({ alpha, surface: given }: { readonly alpha: Alpha; readonly surface: AlphaSurface }) {
  const [surface] = useState(given);
  const { state, cause, can } = useMachine(alpha.runtime);
  const layers = useLayers(alpha.runtime, layersOf, shallow);
  const page = usePage(alpha.runtime, pageOf, shallow);
  const canvas = useCanvas(alpha.runtime, frameOf, shallow);
  const fitted = useSyncExternalStore(desktopPreview.subscribe, desktopPreview.snapshot, () => undefined);
  const phone = native();
  const preview = phone ? undefined : fitted;
  const launcher = canvas?.launcher ?? false;
  const coarse = useSyncExternalStore(watchPrimaryPointer, coarsePointer, () => false);
  const [portalNode, setPortalNode] = useState<HTMLElement | null>(null);
  const [menuShield, setMenuShield] = useState(false);
  const frame = useCallback((node: HTMLElement | null) => {
    if (!node) return;
    const stopChrome = watchChrome(node, (event) => { void alpha.runtime.runPromise(measureChrome(event)); });
    const tasks = alpha.runtime.runFork(followFront(surface));
    return () => {
      tasks.interruptUnsafe();
      stopChrome();
    };
  }, [alpha, surface]);
  const updating = page !== undefined && page.dialogShown;
  const { read: signedIn, flow: signInFlow } = useFirstRun(alpha, state !== undefined && cause === undefined && page !== undefined && page.editorsMounted && !updating);
  const signingIn = alpha.requiresSignIn && signedIn?.stage !== "Admitted";
  const access = useAccess(alpha.runtime, accessOf, shallow);
  const enrolled = alpha.requiresSignIn && signedIn?.accountConfirmed === true;
  const accessCovered = !state || cause !== undefined || !page || !layers
    || accessCoveredAt(state, layers.pageInert, updating || !page.editorsMounted);
  const accessHolding = enrolled && (!access || !access.begun || !access.completed || access.allSet);
  const accessMayShow = accessHolding && !accessCovered;
  const accessStage = access !== undefined && access.panel;
  const accessShowing = accessMayShow && (accessStage === "Walkthrough" || accessStage === "AllSet" || accessStage === "Review");
  const [homeShown, setHomeShown] = useState(() => !alpha.slot("home"));
  const homeLayer = useCallback((node: HTMLDivElement | null) => {
    const main = node?.closest("main");
    if (!main || homeShown) return;
    const stop = new AbortController();
    void alpha.runtime.runPromise(firstFrame(main), { signal: stop.signal }).then(() => setHomeShown(true), () => undefined);
    return () => stop.abort();
  }, [alpha, homeShown]);
  const emergencyCall = useComms(alpha.runtime, emergencyOf);
  const windowed = surface.mode === "launcher";
  const showing = state === undefined ? undefined : drawnView(surface, state);
  const { overHome, holdLayer, risenOver, choosing } = useAppLayer(state, showing, canvas?.landscape === true, emergencyCall);
  const shellFailed = cause !== undefined;
  const swipeBlocked = !state || shellFailed || signingIn || accessHolding || state.textAsk.tag === "TextAskVisit";
  const swipeOwner = state ? `${showing ?? "home"}:${state.assistant}:${launcher}:${state.textAskThrough}` : "";
  const swipeHandlers = useShellSwipe(alpha, swipeBlocked, launcher, swipeOwner, phone && !preview ? { height: canvas?.covered ? canvas.visible : undefined } : undefined);
  const pageReady = state !== undefined && cause === undefined && page !== undefined && page.editorsMounted && !updating;
  const signInWaits = signingIn && (!signedIn || signedIn.stage === "Checking" || !signInFlow);
  const cover = !updating && cause === undefined
    && (!pageReady || signInWaits || (accessMayShow && !accessShowing) || (!signingIn && !accessHolding && !homeShown))
    ? <StartupMark key="startup" className="fixed inset-0 z-sheet" /> : null;
  const back = state !== undefined && !shellFailed && can({ type: "goBack" });
  const canGoBack = state !== undefined && !shellFailed && (accessMayShow || (signingIn ? canLeaveSignInStep(signedIn, signInFlow)
    : back || state.textAsk.tag === "TextAskVisit" || (layers !== undefined && layers.takesBack)));
  const previewed = preview !== undefined;
  const markPage = useCallback((node: HTMLElement | null) => {
    const unback = backMark(canGoBack)(node);
    const unpreview = previewed ? markPreviewed(node) : undefined;
    return () => {
      unback?.();
      unpreview?.();
    };
  }, [canGoBack, previewed]);
  if (!state) {
    if (updating) return <>{alpha.slot("overlay")}</>;
    return cause
      ? <LaunchFailure version={versions().app} />
      : <ShellLayerHost alpha={alpha} portalContainer={portalNode}>{null}{cover}</ShellLayerHost>;
  }
  const inert = shellFailed || (layers !== undefined && layers.pageInert);
  const accessOnly = showing !== undefined && !available(state, showing);
  const comms = !accessOnly && isCommsView(showing);
  const side = state.textAsk.tag === "NoTextAsk" && showing === undefined && canvas?.landscape === true && (phone || coarse);
  const nativeHomeSide = phone && side;
  const sideDock = phone && canvas?.landscape && showing !== undefined && !comms;
  const inboxLandscapeBar = !phone && showing === "Inbox" && state.assistant === "Bar" && state.textAsk.tag === "NoTextAsk"
    && canvas?.landscape === true && coarse;
  const fullScreen = state.assistant === "Full" && (phone || !side);
  const sheetBeside = layers !== undefined && !shellFailed && (!inert || (layers.held !== undefined && addLayerAt(layers.held, state.route, true) !== undefined))
    && adjacentAskSheet(state, canvas?.landscapeInput === true);
  const voiceOverHome = phone && side && canvas?.voice === true;
  const strip = comms && fullScreen;
  const assistantCoversAccess = pageReady && accessCoveredAt(state, false, false);
  const assistantHidden = signingIn || (accessHolding && !assistantCoversAccess);
  const assistantHeld = shellFailed || (layers !== undefined && layers.assistantInert);
  const pageInert = signingIn ? updating : inert || fullScreen || voiceOverHome;
  const frameStyle = preview
    ? { left: preview.left, top: preview.top, width: preview.width, height: preview.height, transform: `scale(${preview.scale})`, transformOrigin: "top left" }
    : canvas?.covered ? { height: canvas.visible } : undefined;
  return (
    <ShellLayerHost alpha={alpha} portalContainer={portalNode} offersLayerAssistant={!assistantHidden && !assistantHeld} onMenuShieldChange={setMenuShield}>
      <main
        data-alpha-native={phone ? "" : undefined}
        data-alpha-launcher={launcher ? "" : undefined}
        data-alpha-menu-beside-sheet={state.assistant === "Sheet" ? "" : undefined}
        data-alpha-desktop-preview={preview ? "" : undefined}
        ref={frame}
        {...swipeHandlers}
        onMouseDownCapture={(event) => choosing(event, false)}
        onKeyDownCapture={(event) => choosing(event, false)}
        onFocusCapture={(event) => choosing(event, true)}
        style={frameStyle}
        className={cn("relative mx-auto flex h-dvh w-full flex-col overflow-hidden bg-background font-sans text-base text-foreground [--alpha-call-inset-top:max(var(--alpha-native-inset-top,0px),env(safe-area-inset-top))] in-data-[alpha-camera-native]:bg-transparent in-data-[alpha-browser-under]:bg-transparent in-data-[alpha-browser-under]:bg-[linear-gradient(to_bottom,var(--background)_var(--alpha-browser-under-top),transparent_0_var(--alpha-browser-under-bottom),var(--background)_0),linear-gradient(to_right,var(--background)_var(--alpha-browser-under-left),transparent_0_var(--alpha-browser-under-right),var(--background)_0)] in-data-[alpha-call-strip-over]:pt-[calc(var(--alpha-call-inset-top)_+_4rem)]", showing === "Camera" && "bg-camera-panel", !phone && "sm:pointer-fine:max-w-103 sm:pointer-fine:border-x sm:pointer-fine:border-border/60", side && "flex-row", sideDock && "[--alpha-side-dock-width:min(400px,46%)] [--alpha-menu-bottom:0px]", nativeHomeSide && "gap-4 [--alpha-home-ask-width:min(400px,46%)]", preview && "absolute m-0 rounded-panel")}
      >
        <div
          data-alpha-shell-page=""
          data-alpha-comms-stage={comms ? "" : undefined}
          ref={markPage}
          className={cn(
            "relative flex min-h-0 min-w-0 flex-1 flex-col in-data-[alpha-menu-shield]:isolate in-data-[alpha-call-strip-over]:[--alpha-native-inset-top:0px] in-data-[alpha-call-strip-over]:[--alpha-safe-top:0px]",
            showing !== undefined && "overflow-auto overscroll-contain",
            strip && "overflow-hidden",
            nativeHomeSide && "[--alpha-dock-overlap:0px]",
            nativeHomeSide && !launcher && "[&_[data-alpha-apps-drawer]]:top-0",
          )}
          inert={pageInert || menuShield}
          data-alpha-menu-background={menuShield && !pageInert ? "" : undefined}
          data-screen-shown={!signingIn && !inert && (fullScreen || voiceOverHome) ? "" : undefined}
          data-screen-lowers={!signingIn && !inert && fullScreen ? "" : undefined}
        >
          {signingIn || accessHolding ? (
            <div className="contents" data-alpha-first-run={signingIn ? "sign-in" : "access"} data-screen-withheld-view="">
              {signingIn && !updating ? <SignIn alpha={alpha} read={signedIn} state={signInFlow} /> : null}
            </div>
          ) : null}
          {!signingIn && !accessHolding && comms && alpha.slot("phone/stage")}
          {signingIn || accessHolding || page === undefined || !page.editorsMounted ? null : (
            <>
              <div
                key="home"
                ref={homeLayer}
                data-alpha-home-layer=""
                inert={showing !== undefined || undefined}
                className={cn(
                  showing === undefined ? "contents" : "absolute inset-0 isolate flex flex-col",
                  showing !== undefined && (comms || windowed || !overHome ? "invisible" : "motion-reduce:invisible in-data-[alpha-browser-under]:invisible"),
                )}
              >
                {alpha.slot("home")}
              </div>
              {showing !== undefined && (
                <div
                  ref={holdLayer}
                  data-alpha-view={showing}
                  onAnimationEnd={(event) => { if (event.target === event.currentTarget) risenOver(); }}
                  className={cn("relative flex min-h-0 flex-1 flex-col in-data-[alpha-camera-native]:bg-transparent in-data-[alpha-browser-under]:bg-transparent", !windowed && "motion-safe:animate-rise", showing === "Camera" ? "bg-camera-panel" : "bg-background")}
                >
                  {(accessOnly || !viewHasHeader(showing)) && <AppHeader
                    title={views[showing].label}
                    leading={back && <AppBack alpha={alpha} />}
                    className={launcherHeaderTop}
                  />}
                  {accessOnly ? <EmptyState role="status" title={showing === "Messages" ? "Text messages are private" : "Call history is private"}
                    className="my-auto text-center">
                    <p className="text-sm text-muted-foreground">{showing === "Messages"
                      ? "Open Messages in the system launcher to read and send texts."
                      : "Open Phone in the system launcher to see recent calls and dial."}</p>
                  </EmptyState> : alpha.slot(`view:${showing}`)}
                </div>
              )}
            </>
          )}
          {!phone && <BrowserFrames alpha={alpha} preview={preview} />}
        </div>
        {accessShowing ? <AccessWalkthrough runtime={alpha.runtime} /> : null}
        <AssistantHost
          data-alpha-assistant-host=""
          hidden={assistantHidden}
          ref={assistantHidden ? undefined : pageMark("alpha-assistant-shown")}
          className={cn(
            "in-data-[alpha-notes-trash-sheet]:invisible in-data-[alpha-covers-assistant]:invisible",
            comms && "absolute inset-x-0 bottom-0 flex flex-col [&>[data-alpha-ghost]]:hidden",
            comms && state.assistant === "Bar" && "pointer-events-none",
            sheetBeside && "[&>[data-alpha-chat-scrim]]:hidden",
            !comms && "[&>:is([data-alpha-detent],[data-alpha-ghost])]:absolute [&>:is([data-alpha-detent],[data-alpha-ghost])]:inset-x-0 [&>:is([data-alpha-detent],[data-alpha-ghost])]:bottom-0 [&>:is([data-alpha-detent],[data-alpha-ghost])]:max-w-none",
            sideDock && [
              "[&&>:is([data-alpha-detent],[data-alpha-ghost])]:start-auto [&>:is([data-alpha-detent],[data-alpha-ghost])]:w-[var(--alpha-side-dock-width)]",
              "[&&>:is([data-alpha-detent],[data-alpha-ghost]):not([data-alpha-detent=bar])]:h-full [&>:is([data-alpha-detent],[data-alpha-ghost]):not([data-alpha-detent=bar])]:max-h-full",
              "[&>:is([data-alpha-detent],[data-alpha-ghost]):not([data-alpha-detent=bar])]:rounded-none [&>:is([data-alpha-detent],[data-alpha-ghost]):not([data-alpha-detent=bar])]:shadow-none",
            ],
            inboxLandscapeBar && "[&&>[data-alpha-detent=bar]]:start-auto [&>[data-alpha-detent=bar]]:w-[min(400px,46%)]",
            side && [
              "relative flex w-[var(--alpha-home-ask-width,min(400px,46%))] shrink-0 flex-col justify-end",
              "[&>[data-alpha-detent=sheet]]:inset-0 [&>[data-alpha-detent=sheet]]:h-full [&>[data-alpha-detent=sheet]]:max-h-full",
              "[&>[data-alpha-detent=full]]:inset-0",
            ],
            nativeHomeSide && [
              "[&>[data-alpha-detent=bar]>[data-host-chrome]]:ml-0",
              "[&>[data-alpha-detent]_[data-alpha-composer]]:min-h-[min(168px,28dvh)] [&>[data-alpha-detent]_[data-alpha-composer]]:rounded-none",
              "[&>[data-alpha-detent]:not([data-alpha-detent=bar])]:h-full! [&>[data-alpha-detent]:not([data-alpha-detent=bar])]:rounded-none [&>[data-alpha-detent]:not([data-alpha-detent=bar])]:shadow-none",
            ],
          )}
          inert={assistantHeld}
        >
          {!assistantHidden && alpha.slot("assistant")}
        </AssistantHost>
        <div data-alpha-top-alerts="" className="pointer-events-none fixed inset-x-0 top-[var(--alpha-safe-top)] z-alert mx-auto flex max-w-103 flex-col gap-2 px-3 pt-2 *:pointer-events-auto">
          {alpha.slot("overlay")}
        </div>
        {alpha.slot("notice")}
        {shellFailed && !updating && <Alert variant="destructive" className="absolute inset-x-4 top-[max(--spacing(3),var(--alpha-safe-top))] z-dialog">Alpha could not read where you were</Alert>}
        <div ref={setPortalNode} data-alpha-portal-root="" className="contents" />
      </main>
      {cover}
    </ShellLayerHost>
  );
}
