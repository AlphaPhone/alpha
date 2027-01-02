// spec/app/camera/index.md, "Story: Open the camera"; spec/app/camera/index.md, "Story: Frame the shot"; spec/app/camera/index.md, "Story: Take photos and videos"; spec/app/camera/index.md, "Story: Let Alpha take a photo"
import { Button, cn, focusRing, pageMark } from "@repo/ui";
import { Camera as CameraIcon, ChevronLeft, MicOff, SwitchCamera, Timer, Video, X, Zap, ZapOff } from "lucide-react";
import { useCallback, useMemo, useRef, useState, useSyncExternalStore, type PointerEvent, type RefCallback } from "react";
import type { Camera as Visit, Event, FlashSetting, Lens, Mode, Said } from "../../gen/app__camera.ts";
import { chosenLens, flashOf, free, maxZoom, minZoom, oneTime, ready, recording } from "../../gen/app__camera.ts";
import { Machine as CameraMachine } from "../../gen/app__camera.effect.vibe";
import { useMachine } from "../../gen/app__camera.react.ts";
import { open as captureOpen } from "../../gen/app__camera__agent.ts";
import type { Clock as Reading, Film } from "../../gen/app__camera__recording.ts";
import { nearLimit, remaining, timer as elapsedClock } from "../../gen/app__camera__recording.ts";
import { allows } from "../../gen/kit__permission.ts";
import { CameraPort, openCameraCapture, type CameraMedia, type LensFacts, type Point } from "../platform/index.vibe";
import type { Resident, Shown } from "../runtime/ui.tsx";
import { shallow, useStore, useTimed } from "../runtime/ui.tsx";
import { useStandaloneAppSurface } from "../shell/ui.tsx";
import { untimed } from "../runtime/index.vibe";
import { drawsAppBack, type Shell } from "../../gen/app__shell.ts";
import type { Canvas } from "../../gen/app__shell__keyboard.ts";
import { useMachine as useShell } from "../../gen/app__shell.react.ts";
import { useMachine as useCanvas } from "../../gen/app__shell__keyboard.react.ts";
import { approveCapture, CameraAssets, cameraScreenPress, focus, focusFrame, openLastForScreen, shutter, zoomStops, type CameraThumbnails, type CenterFocus, type ZoomSetting, type camera } from "./camera.vibe";
import { bindScreenControlVisit, cameraCaptureDrawn, claimScreenPress, isScreenTargetProtected, screenFullyVisible, seeScreen } from "../assistant/screen-dom.ts";
import { suiteCameraCapture, suiteScreenConfirmation, suiteScreenDestination } from "../assistant/suite-web-screen.ts";
import { Effect, Fiber, type Layer } from "effect";
import { From } from "../runtime/index.vibe";

type Runtime = Layer.Success<typeof camera> | Resident;
type Can = (event: Event) => boolean;
type Fire = (event: Event) => void;

const notices = { Quiet: "", NotTaken: "Not saved", NothingRecorded: "Not saved", NotSaved: "Save unconfirmed", LightUnchanged: "Light unchanged" } satisfies Record<Said, string>;

/**
 * Camera's portrait bands on a 915px screen: header sits at `--camera-header-top` strictly above the viewfinder
 * (`--camera-finder-top`), zoom chips at 585, modes at 656 and the capture row at 712. Each stays anchored above Ask
 * Alpha's resting bar (`--alpha-dock-bar-clearance`) so dragging Ask Alpha's chat sheet up slides cleanly over Camera
 * without moving it.
 */
const bands = {
  finder: "top-(--camera-finder-top) h-[min(549px,calc(100%_-_var(--alpha-dock-bar-clearance,102px)_-_var(--camera-finder-top)_-_162px))]",
  zoom: "top-[min(585px,calc(100%_-_var(--alpha-dock-bar-clearance,102px)_-_217px))]",
  modes: "top-[min(656px,calc(100%_-_var(--alpha-dock-bar-clearance,102px)_-_162px))]",
  capture: "top-[min(712px,calc(100%_-_var(--alpha-dock-bar-clearance,102px)_-_106px))]",
  below: "top-[calc(var(--camera-finder-top)_+_min(549px,calc(100%_-_var(--alpha-dock-bar-clearance,102px)_-_var(--camera-finder-top)_-_162px)))]",
} as const;
/** In landscape the capture row is a 132px rail at the right, and what lies over the viewfinder stops at it. */
const railed = "landscape:right-33";
const cameraBands = "[--camera-header-top:max(--spacing(3),var(--alpha-native-inset-top,0px),env(safe-area-inset-top,0px))] [--camera-finder-top:max(--spacing(24),calc(var(--camera-header-top)+--spacing(15)))]";
const headerButton = cn("relative flex size-13 shrink-0 items-center justify-center rounded-tile text-foreground active:bg-accent disabled:cursor-default", focusRing);

/** The lens switch names the lens a press shows, so the lens in use is never guessed. */
const flipLabels = { Back: "Switch to front camera", Front: "Switch to back camera" } satisfies Record<Lens, string>;

const lightNames = { FlashOff: "off", FlashAuto: "auto", FlashOn: "on" } satisfies Record<FlashSetting, string>;

interface LightChoice {
  readonly setting: FlashSetting;
  readonly chosen: boolean;
  /** Present while a press may choose this setting. */
  readonly choose: (() => void) | undefined;
}

/** The flash, or a video's light: one control for each setting, the one in use checked, so a single press reaches any of them. */
function Lights({ video, choices, busy, bind }: { video: boolean; choices: readonly LightChoice[]; busy: boolean; bind?: (setting: FlashSetting) => RefCallback<HTMLButtonElement> }) {
  const noun = video ? "Light" : "Flash";
  return (
    <div role="radiogroup" aria-label={noun} aria-busy={busy} data-alpha-camera="light" className="flex h-13 shrink-0 items-center">
      {choices.map(({ setting, chosen, choose }) => (
        <button key={setting} type="button" role="radio" aria-checked={chosen} aria-label={`${noun} ${lightNames[setting]}`}
          data-alpha-camera-setting={setting} data-alpha-suite-control={bind === undefined ? undefined : ""} ref={bind?.(setting)}
          disabled={!chosen && choose === undefined} className={cn("grid size-11 place-items-center rounded-full", focusRing)} onClick={choose}>
          <span className={cn("relative grid size-10 place-items-center rounded-full transition-colors duration-base motion-reduce:transition-none", chosen ? "bg-foreground text-background" : "text-foreground/55")}>
            {setting === "FlashOff" ? <ZapOff className="size-5" aria-hidden /> : <Zap className="size-5" aria-hidden />}
            {setting === "FlashAuto" && <span aria-hidden className="absolute right-1 bottom-0.5 text-camera-badge font-bold">A</span>}
          </span>
        </button>
      ))}
    </div>
  );
}

const read = ({ minutes, seconds }: Reading) => `${minutes}:${seconds.toString().padStart(2, "0")}`;

// spec/app/camera/recording.md, "Story: Read the clock"
const timed = (film: Film) => nearLimit(film) ? `${read(elapsedClock(film))} · ${read(remaining(film))} left` : read(elapsedClock(film));

/** The web preview's scale at a zoom in tenths, mirrored for the front lens. */
const previewScale = (lens: Lens, zoom: number) => `${(lens === "Front" ? -1 : 1) * zoom / 10} ${zoom / 10}`;

const launcherOf = (canvas: Canvas | undefined) => canvas?.launcher ?? false;

/** What Camera reads of the shell: whether Back is drawn on and off the launcher. */
function cameraShell(shell: Shell | undefined) {
  return shell === undefined ? undefined : {
    backOnLauncher: drawsAppBack(shell, true, "FirstPage"), back: drawsAppBack(shell, false, "FirstPage"),
  };
}

/** Solid-black 1x1 PNG data URI preventing WebView's default play-icon video poster before a live frame renders. */
const blackVideoPoster = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=";

type FocusPress = CenterFocus & { result?: Promise<boolean> };

function centerVisible(button: HTMLButtonElement): boolean {
  if (isScreenTargetProtected(button) || !screenFullyVisible(button)) return false;
  const box = button.getBoundingClientRect();
  return button.ownerDocument.elementFromPoint(box.left + box.width / 2, box.top + box.height / 2) === button;
}

function Viewfinder({ runtime, state, native, nativePreview, zoom, clamp, focusAt, thinFocus, bind }: {
  runtime: Shown<Runtime>["runtime"];
  state: Visit;
  native: boolean;
  nativePreview: boolean;
  zoom: (tenths: number) => number;
  /** The zoom the lens can take nearest to `tenths`, which a pinch shows while the fingers move. */
  clamp: (tenths: number) => number;
  focusAt: (point: Point, center?: CenterFocus) => Promise<boolean>;
  thinFocus?: string;
  bind: (video: HTMLVideoElement | null) => (() => void) | undefined;
}) {
  const pointersRef = useRef(new Map<number, Point>());
  const pinchRef = useRef<{ distance: number; zoom: number; level: number } | undefined>(undefined);
  const videoRef = useRef<HTMLVideoElement | null>(null);
  const pinchedRef = useRef(false);
  const focusPressRef = useRef<FocusPress | undefined>(undefined);
  const [touching, setTouching] = useState(false);
  const [target, setTarget] = useState<(Point & { preview: number; screenTap?: number }) | undefined>(undefined);
  const focusFadeRef = useRef<Fiber.Fiber<void, unknown> | undefined>(undefined);
  const clearFocusFade = useCallback(() => {
    const running = focusFadeRef.current;
    if (running !== undefined) {
      focusFadeRef.current = undefined;
      void runtime.runFork(Fiber.interrupt(running));
    }
  }, [runtime]);
  const scheduleFocusFade = useCallback(() => {
    clearFocusFade();
    const fade = Effect.sleep("1600 millis").pipe(Effect.andThen(Effect.sync(() => {
      focusFadeRef.current = undefined;
      setTarget(undefined);
    })));
    focusFadeRef.current = runtime.runFork(fade);
  }, [clearFocusFade, runtime]);
  const attach = useCallback((video: HTMLVideoElement | null) => {
    if (!video) return;
    videoRef.current = video;
    const release = bind(video);
    return () => {
      videoRef.current = null;
      clearFocusFade();
      release?.();
    };
  }, [bind, clearFocusFade]);
  const offersFocus = thinFocus !== undefined && !touching && (state.writing === 0 || target?.screenTap === state.writing);
  const bindFocus: RefCallback<HTMLButtonElement> = (button) => {
    if (!button || thinFocus === undefined) return;
    return suiteScreenConfirmation(button, `${thinFocus}:${state.taps}:${state.writing}`, async (press, current) => {
      const available = () => pointersRef.current.size === 0 && pinchRef.current === undefined && centerVisible(button) && current();
      if (state.writing !== 0 || !available()) return false;
      const request: FocusPress = { frame: thinFocus, taps: state.taps, current: available };
      focusPressRef.current = request;
      try {
        if (!press(() => button.click())) return false;
      } finally {
        focusPressRef.current = undefined;
      }
      return request.result ?? false;
    });
  };
  const input = (event: PointerEvent<HTMLButtonElement>) => ({ x: event.clientX, y: event.clientY });
  function spread() {
    const [a, b] = pointersRef.current.values();
    return a && b ? Math.hypot(a.x - b.x, a.y - b.y) : 0;
  }
  function down(event: PointerEvent<HTMLButtonElement>) {
    const held = pointersRef.current;
    if (held.size === 0) {
      pinchedRef.current = false;
      setTouching(true);
    }
    event.currentTarget.setPointerCapture?.(event.pointerId);
    held.set(event.pointerId, input(event));
    if (held.size === 2) {
      pinchRef.current = { distance: spread(), zoom: state.zoom, level: state.zoom };
      pinchedRef.current = true;
    }
  }
  function move(event: PointerEvent<HTMLButtonElement>) {
    if (!pointersRef.current.has(event.pointerId)) return;
    pointersRef.current.set(event.pointerId, input(event));
    const start = pinchRef.current;
    if (!start || start.distance <= 0 || pointersRef.current.size !== 2) return;
    const level = clamp(Math.round(start.zoom * spread() / start.distance));
    if (nativePreview) {
      zoom(level);
      return;
    }
    start.level = level;
    if (videoRef.current) videoRef.current.style.scale = previewScale(state.lens, level);
  }
  function up(event: PointerEvent<HTMLButtonElement>) {
    pointersRef.current.delete(event.pointerId);
    if (pointersRef.current.size === 0) setTouching(false);
    const pinch = pinchRef.current;
    if (pointersRef.current.size >= 2 || pinch === undefined) return;
    pinchRef.current = undefined;
    if (nativePreview) return;
    const applied = zoom(pinch.level);
    if (videoRef.current) videoRef.current.style.scale = previewScale(state.lens, applied);
  }
  return (
    <button
      type="button"
      aria-label="Viewfinder. Tap to focus or pinch to zoom"
      data-alpha-camera="viewfinder"
      data-screen-label={offersFocus ? "Focus at center" : undefined}
      data-screen-fully-visible={offersFocus ? "" : undefined}
      data-alpha-suite-control={offersFocus ? "" : undefined}
      ref={offersFocus ? bindFocus : undefined}
      className={cn(
        "absolute inset-x-0 block touch-none overflow-hidden landscape:top-0 landscape:right-33 landscape:bottom-(--alpha-dock-bar-clearance,0px) landscape:h-auto",
        bands.finder,
        !native && "bg-background",
        focusRing,
      )}
      onPointerDown={down}
      onPointerMove={move}
      onPointerUp={up}
      onPointerCancel={up}
      onLostPointerCapture={up}
      onClick={(event) => {
        if (event.detail === 0) pinchedRef.current = false;
        else if (pinchedRef.current) {
          pinchedRef.current = false;
          return;
        }
        if (!ready(state)) return;
        const box = event.currentTarget.getBoundingClientRect();
        if (!box.width || !box.height) return;
        const x = event.detail === 0 ? box.left + box.width / 2 : event.clientX;
        const y = event.detail === 0 ? box.top + box.height / 2 : event.clientY;
        const page = event.currentTarget.ownerDocument.documentElement;
        const relX = Math.max(0, Math.min(1, (x - box.left) / box.width));
        const relY = Math.max(0, Math.min(1, (y - box.top) / box.height));
        const point = {
          x: relX,
          y: relY,
          viewportX: page.clientWidth > 0 ? Math.max(0, Math.min(1, x / page.clientWidth)) : relX,
          viewportY: page.clientHeight > 0 ? Math.max(0, Math.min(1, y / page.clientHeight)) : relY,
        };
        const request = event.detail === 0 ? focusPressRef.current : undefined;
        focusPressRef.current = undefined;
        setTarget({ ...point, preview: state.preview, screenTap: request && request.taps + 1 });
        scheduleFocusFade();
        const result = focusAt(point, request);
        if (request) request.result = result;
      }}
    >
      <video
        ref={attach}
        autoPlay
        muted
        playsInline
        poster={blackVideoPoster}
        aria-hidden
        className={cn("pointer-events-none absolute inset-0 size-full object-cover", (nativePreview || !ready(state)) && "invisible")}
        style={nativePreview ? undefined : { scale: previewScale(state.lens, state.zoom) }}
      />
      <span aria-hidden className="pointer-events-none absolute top-1/2 -left-[4%] block aspect-3/4 w-[108%] -translate-y-1/2" />
      {state.focus > 0 && target !== undefined && target.preview === state.preview && (
        <span
          key={state.focus}
          role="status"
          aria-label={state.confirmed === state.focus ? "Camera focus applied" : "Focus target"}
          className="pointer-events-none absolute z-10 size-10.5 -translate-1/2 rounded-frame border-2 border-camera-focus shadow-focus-target motion-safe:transition-opacity"
          style={{ left: `${target.x * 100}%`, top: `${target.y * 100}%` }}
        />
      )}
      {state.shot !== 0 && (
        <span
          key={state.shot}
          aria-hidden
          className={cn("pointer-events-none absolute inset-0 block bg-foreground opacity-0 transition-opacity duration-slow ease-out motion-reduce:hidden", state.flash ? "starting:opacity-100" : "starting:opacity-85")}
        />
      )}
    </button>
  );
}

function Access({ state, present, native, can, fire, takeSilent }: {
  state: Visit;
  present: boolean;
  native: boolean;
  can: Can;
  fire: Fire;
  takeSilent: () => void;
}) {
  const video = state.mode === "Video";
  const noCamera = !allows(state.permission);
  const standalone = useStandaloneAppSurface();
  const failed = state.phase === "Failed" || !present;
  const noMic = !noCamera && !failed && video && !allows(state.mic) && !recording(state);
  if (!state.showing || !noCamera && !failed && !noMic) return null;
  const title = failed ? "Can’t start camera" : noCamera ? "Camera off" : "Mic off";
  const ask = { type: noCamera ? "askAccess" : "askMicrophone" } as const;
  const allow = failed ? undefined : can(ask) ? ask : native && can({ type: "openSettings" }) ? { type: "openSettings" } as const : undefined;
  const settled = free(state) && state.pending.length === 0 && state.film.stage !== "Checking"
    && (!state.permission.asked || !noCamera);
  const layer = !standalone || state.covered || captureOpen(state.agent) ? undefined
    : noCamera && allow ? "camera-access" : !settled ? undefined
      : failed ? "camera-failed" : noMic && ready(state) ? "camera-mic-off" : undefined;
  const action = cn("min-h-11 rounded-tile bg-foreground/16 px-4 text-base font-normal text-foreground", focusRing);
  return (
    <section role="alert" aria-label={title} data-alpha-camera-access=""
      data-alpha-suite-layer={layer}
      data-alpha-suite-describe="notice"
      className="absolute inset-x-4 top-[38%] z-50 flex max-h-[max(160px,calc(62%_-_var(--alpha-dock-bar-clearance,108px)))] flex-col gap-3 overflow-y-auto overscroll-contain rounded-xl bg-camera-panel p-4 text-center text-foreground landscape:right-37">
      <span aria-hidden className="relative flex self-center">
        {noMic ? <MicOff className="size-8" /> : <CameraIcon className="size-8" />}
        {!noMic && <span className="absolute -top-0.5 left-1/2 -ml-px h-9 w-[2.5px] -rotate-45 rounded-full bg-current ring-2 ring-camera-panel" />}
      </span>
      <strong>{title}</strong>
      <div className="flex flex-wrap justify-center gap-2">
        {allow && <button type="button" className={action} aria-label={allow.type === "openSettings" ? "Allow in Settings" : undefined} onClick={() => fire(allow)}>{native ? "Allow" : "Retry"}</button>}
        {failed && can({ type: "retry" }) && <button type="button" className={action} onClick={() => fire({ type: "retry" })}>Retry</button>}
        {noMic && can({ type: "startRecording", sound: false }) && (
          <button type="button" className={action} aria-label="Record without sound" data-consequence="outward" onClick={takeSilent}>No sound</button>
        )}
      </div>
    </section>
  );
}

function ZoomStops({ state, lens, top, zoom, can, hidden, bind }: {
  state: Visit; lens: LensFacts | undefined; top: string; zoom: (level: number) => void; can: Can; hidden: boolean;
  bind?: (setting: ZoomSetting, sourceZoom: number) => RefCallback<HTMLButtonElement>;
}) {
  const enabled = zoomStops.filter(([level]) => level >= (lens?.minimum ?? 10) && level <= (lens?.maximum ?? 10));
  if (hidden || !ready(state) || enabled.length < 2) return null;
  const nearest = enabled.reduce((a, b) => Math.abs(a[0] - state.zoom) < Math.abs(b[0] - state.zoom) ? a : b);
  return (
    <div role="radiogroup" aria-label="Zoom" data-alpha-camera="zoom" className={cn("pointer-events-none absolute inset-x-0 z-10 flex h-11 items-center justify-center landscape:top-auto landscape:bottom-[calc(var(--alpha-dock-bar-clearance,0px)+--spacing(15))]", top, railed)}>
      {enabled.map(([level, label, setting]) => (
        <button
          key={level}
          type="button"
          role="radio"
          aria-label={setting}
          aria-checked={nearest[0] === level}
          disabled={!can({ type: "zoomTo", level })}
          data-alpha-camera-setting={bind === undefined ? undefined : setting}
          data-alpha-suite-control={bind === undefined ? undefined : ""}
          ref={bind?.(setting, state.zoom)}
          className={cn("pointer-events-auto grid size-11 place-items-center rounded-full font-bold", focusRing)}
          onClick={() => zoom(level)}
        >
          <span className={cn("relative isolate grid size-10 place-items-center transition-colors duration-base before:absolute before:inset-0 before:-z-10 before:rounded-full before:transition-[scale,background-color] before:duration-base motion-reduce:transition-none motion-reduce:before:transition-none", state.zoom === level ? "text-meta text-background before:bg-foreground" : "text-xs text-foreground before:scale-85 before:bg-background/65")}>
            {label}
          </span>
        </button>
      ))}
    </div>
  );
}

function LastCapture({ id, media, thumbnails, open, openFromAsk, bindNative }: {
  id: number;
  media: CameraMedia;
  thumbnails: CameraThumbnails;
  open: () => void;
  openFromAsk?: (button: HTMLButtonElement) => boolean;
  bindNative?: RefCallback<HTMLButtonElement>;
}) {
  const thumbnail = useSyncExternalStore(thumbnails.subscribe, () => thumbnails.snapshot(id));
  const video = media.mime.startsWith("video/");
  const preview = thumbnail || media.source;
  return (
    <button type="button" aria-label={video ? "Open last video" : "Open last photo"} ref={bindNative}
      data-alpha-suite-control={bindNative === undefined ? undefined : ""}
      data-screen-press-receipt={openFromAsk === undefined ? undefined : ""}
      onClick={(event) => { if (!openFromAsk?.(event.currentTarget)) open(); }}
      className={cn("relative block size-13 shrink-0 overflow-hidden rounded-md ring-[1.5px] ring-foreground/70", focusRing)}>
      {!preview || (video && !thumbnail) ? <Video aria-hidden className="m-auto size-5" /> : <img src={preview} alt="" className="size-full object-cover" />}
    </button>
  );
}

type SelfTimer = 0 | 3 | 10;
type TimerPreview = { readonly frame: string; readonly suite: boolean; readonly current: () => boolean };
const nextTimer = (seconds: SelfTimer): SelfTimer => seconds === 0 ? 3 : seconds === 3 ? 10 : 0;
const timerLabel = (seconds: SelfTimer) => seconds === 0 ? "Self-timer off" : `Self-timer ${seconds}s`;

function SelfTimerControl({ selfTimer, active, counting, visit, preview, onCycle }: {
  selfTimer: SelfTimer;
  active: boolean;
  counting: boolean;
  visit: object;
  preview: TimerPreview | undefined;
  onCycle: () => void;
}) {
  const drawn = (button: HTMLButtonElement, seconds: SelfTimer) => !button.disabled && screenFullyVisible(button)
    && !isScreenTargetProtected(button) && button.getAttribute("aria-label") === timerLabel(seconds);
  const cycle = (button: HTMLButtonElement, press?: () => boolean): false | (() => boolean) => {
    if (!preview?.current() || !drawn(button, selfTimer)) return false;
    if (press) {
      if (!press()) return false;
    } else onCycle();
    return () => preview.current() && drawn(button, nextTimer(selfTimer));
  };
  const bind = (button: HTMLButtonElement | null) => {
    if (!button) return;
    const release = bindScreenControlVisit(button, preview && !counting ? visit : false);
    if (!preview?.suite || counting) return release;
    const retire = suiteScreenConfirmation(button, `${preview.frame}:${selfTimer}`, (press, current) =>
      Promise.resolve(current() && cycle(button, press)));
    return () => { retire(); release(); };
  };
  return (
    <button
      ref={bind}
      type="button"
      aria-label={timerLabel(selfTimer)}
      data-alpha-camera="self-timer"
      data-alpha-suite-control={preview?.suite && !counting ? "" : undefined}
      data-alpha-suite-ready={preview?.suite && !counting ? selfTimer : undefined}
      data-screen-press-receipt=""
      disabled={!active || counting}
      onClick={({ currentTarget }) => {
        if (!claimScreenPress(currentTarget, () => Promise.resolve(cycle(currentTarget)))) onCycle();
      }}
      className={cn(
        "relative flex size-13 shrink-0 items-center justify-center gap-0.5 rounded-full transition-colors duration-base disabled:opacity-45",
        selfTimer > 0 ? "bg-foreground/18 text-camera-focus" : "text-foreground/75 hover:text-foreground",
        focusRing,
      )}
    >
      <Timer className="size-5" aria-hidden />
      {selfTimer > 0 && <span aria-hidden className="text-xs font-semibold tabular-nums">{selfTimer}s</span>}
    </button>
  );
}

function CountdownOverlay({ seconds }: { seconds: number }) {
  return (
    <div
      role="status"
      aria-live="assertive"
      aria-label={`Taking photo in ${seconds}`}
      data-alpha-camera="countdown"
      className="pointer-events-none absolute inset-0 z-20 flex items-center justify-center bg-background/45"
    >
      <span className="font-display text-camera-countdown font-bold text-foreground tabular-nums drop-shadow-lg">{seconds}</span>
    </div>
  );
}

function useCameraCountdown(runtime: Shown<Runtime>["runtime"]) {
  const [selfTimer, setSelfTimer] = useState<SelfTimer>(0);
  const [countdown, setCountdown] = useState<number | null>(null);
  const countdownFiberRef = useRef<Fiber.Fiber<void, unknown> | undefined>(undefined);
  const cancelCountdown = useCallback(() => {
    const running = countdownFiberRef.current;
    if (running !== undefined) {
      countdownFiberRef.current = undefined;
      void runtime.runFork(Fiber.interrupt(running));
    }
    setCountdown(null);
  }, [runtime]);
  const startCountdown = useCallback((seconds: number, source: Visit) => {
    cancelCountdown();
    const program = Effect.gen(function* () {
      for (let left = seconds; left > 0; left -= 1) {
        yield* Effect.sync(() => setCountdown(left));
        yield* Effect.sleep("1 second");
      }
      yield* Effect.sync(() => {
        countdownFiberRef.current = undefined;
        setCountdown(null);
      });
      yield* shutter(source);
    });
    countdownFiberRef.current = runtime.runFork(program);
  }, [cancelCountdown, runtime]);
  const cycleSelfTimer = useCallback(() => {
    setSelfTimer(nextTimer);
  }, []);
  return { selfTimer, countdown, cancelCountdown, startCountdown, cycleSelfTimer };
}

function CameraCaptureBar({ state, last, assets, standalone, video, inProgress, active, activeCountdown, videoShutter, photoShutter, selfTimer, timerPreview, openCapture, openLastFromAsk, bindNativeCapture, onShutter, onCycleSelfTimer }: {
  state: Visit;
  last: CameraMedia | undefined;
  assets: { readonly thumbnails: CameraThumbnails };
  standalone: boolean;
  video: boolean;
  inProgress: boolean;
  active: boolean;
  activeCountdown: number | null;
  videoShutter: boolean;
  photoShutter: boolean;
  selfTimer: SelfTimer;
  timerPreview: TimerPreview | undefined;
  openCapture: () => void;
  openLastFromAsk: (button: HTMLButtonElement) => boolean;
  bindNativeCapture?: RefCallback<HTMLButtonElement>;
  onShutter: () => void;
  onCycleSelfTimer: () => void;
}) {
  const counting = activeCountdown !== null;
  const visit = useMemo(() => ({ camera: state.visit, preview: state.preview, video, selfTimer, counting }),
    [state.visit, state.preview, video, selfTimer, counting]);
  return (
    <div data-alpha-camera="capture" className={cn("absolute inset-x-0 z-10 flex h-22.5 items-center justify-between px-11 landscape:top-13 landscape:bottom-(--alpha-dock-bar-clearance,0px) landscape:left-auto landscape:h-auto landscape:w-33 landscape:flex-col-reverse landscape:px-0 landscape:py-2", bands.capture)}>
      {last !== undefined ? (
        <LastCapture key={standalone ? undefined : `${state.visit}:${state.last}`} id={state.last} media={last} thumbnails={assets.thumbnails}
          open={openCapture} openFromAsk={standalone ? undefined : openLastFromAsk} bindNative={bindNativeCapture} />
      ) : <span aria-hidden className="size-13" />}
      <button
        type="button"
        ref={(button) => button ? bindScreenControlVisit(button, visit) : undefined}
        aria-label={activeCountdown !== null ? "Cancel countdown" : !video ? "Take photo" : state.film.stage === "Running" ? "Stop recording" : "Start recording"}
        aria-busy={state.shot !== 0 || inProgress && state.film.stage !== "Running"}
        disabled={!active || (activeCountdown === null && (video ? !videoShutter : !photoShutter))}
        data-consequence={activeCountdown !== null || (video && state.film.stage === "Running") ? undefined : "outward"}
        onClick={onShutter}
        className={cn("flex size-20 shrink-0 items-center justify-center rounded-full ring-4 ring-foreground ring-inset", focusRing)}
      >
        {activeCountdown !== null ? (
          <span aria-hidden className="flex size-15.5 items-center justify-center rounded-full bg-alpha text-alpha-foreground">
            <X className="size-7" />
          </span>
        ) : (
          <span aria-hidden className={cn("size-15.5 transition-[clip-path,background-color] duration-base ease-standard motion-reduce:transition-none", inProgress ? "bg-record-shutter [clip-path:inset(--spacing(4)_round_var(--radius-frame))]" : cn("[clip-path:inset(0_round_50%)]", video ? "bg-record-shutter" : "bg-foreground"))} />
        )}
      </button>
      {!video && !inProgress ? (
        <SelfTimerControl selfTimer={selfTimer} active={active} counting={counting} visit={visit} preview={timerPreview} onCycle={onCycleSelfTimer} />
      ) : <span aria-hidden className="size-13" />}
    </div>
  );
}

/** Camera’s live viewfinder, framing controls, shutter, last capture and capture approval. @model spec/app/camera/index.md */
export function Camera({ runtime, alpha }: Shown<Runtime>) {
  const { state, can: permits, send } = useTimed(runtime, useMachine);
  const shell = useShell(alpha.runtime, cameraShell, shallow).state;
  const launcher = useCanvas(alpha.runtime, launcherOf).state;
  const standalone = useStandaloneAppSurface();
  const { selfTimer, countdown, cancelCountdown, startCountdown, cycleSelfTimer } = useCameraCountdown(runtime);
  const assets = runtime.runSync(CameraAssets);
  const microphoneAnswered = useStore(assets.microphoneAnswered);
  const bind = useCallback((video: HTMLVideoElement | null) => {
    if (!video) return;
    void runtime.runPromiseExit(Effect.flatMap(CameraAssets, (assets) => assets.bind(video)));
    return () => {
      cancelCountdown();
      void runtime.runPromiseExit(Effect.flatMap(CameraAssets, (assets) => assets.bind(null)));
    };
  }, [cancelCountdown, runtime]);
  const activeCountdown = state === undefined || state.mode === "Video" || !ready(state) || recording(state) ? null : countdown;
  if (!state) return (
    <section
      aria-label="Camera"
      data-alpha-camera-root=""
      // eslint-disable-next-line better-tailwindcss/no-unknown-classes -- design.md, "Dark": Camera keeps a dark viewfinder and controls in both themes, as in develop
      className="dark relative isolate min-h-0 flex-1 overflow-hidden bg-background text-foreground"
    />
  );

  const port = runtime.runSync(CameraPort);
  const lens = runtime.runSync(assets.lens(state.preview));
  const last = state.last === 0 ? undefined : runtime.runSync(assets.read(state.last));
  const can: Can = (event) => permits(event, "Owner");
  const fire: Fire = (event) => { if (can(event)) void send(event, From.owner); };
  const video = state.mode === "Video";
  const inProgress = recording(state);
  const active = ready(state);
  const openLastFromAsk = (button: HTMLButtonElement) => claimScreenPress(button, async () => {
    const source = button.closest("[data-alpha-camera-root]");
    const mounted = () => source !== null && source.contains(button) && !isScreenTargetProtected(button) && screenFullyVisible(button);
    const read = await runtime.runPromise(openLastForScreen({ visit: state.visit, photo: state.last, mounted }));
    if (read === false) return false;
    const kind = last?.mime.startsWith("video/") === true ? "Clip" : "Still";
    return { destination: "photos", confirmed: () => {
      const shown = Effect.runSync(read());
      const destination = seeScreen(button.ownerDocument)?.root;
      return destination !== undefined && shown?.kind === kind && cameraCaptureDrawn(destination, kind, shown.uri);
    } };
  });
  const native = port.nativePreview && state.phase === "Ready";
  const clampZoom = (level: number) => Math.min(Math.min(maxZoom, lens?.maximum ?? oneTime), Math.max(Math.max(minZoom, lens?.minimum ?? oneTime), level));
  const currentZoom = (level: number) => {
    const event = { type: "zoomTo", level: clampZoom(level) } satisfies Event;
    if (event.level === state.zoom || !can(event)) return state.zoom;
    void send(event, From.owner);
    return event.level;
  };
  const click = () => {
    if (activeCountdown !== null) {
      cancelCountdown();
      return;
    }
    if (!video && selfTimer > 0) {
      startCountdown(selfTimer, state);
      return;
    }
    void runtime.runPromiseExit(shutter());
  };
  const photoShutter = can({ type: "shutter" });
  const writingLight = !port.nativePreview && state.torch.write !== 0;
  const lightSetting = port.nativePreview ? flashOf(state) : state.torch.lit ? "FlashOn" : "FlashOff";
  const lights = (port.nativePreview && !video ? ["FlashOff", "FlashAuto", "FlashOn"] as const : ["FlashOff", "FlashOn"] as const).map((setting): LightChoice => {
    const event: Event = port.nativePreview ? { type: "chooseFlash", flash: setting } : { type: "toggleTorch" };
    return { setting, chosen: setting === lightSetting, choose: setting !== lightSetting && can(event) ? () => fire(event) : undefined };
  });
  const videoShutter = (state.film.stage === "Running" && can({ type: "stopRecording", now: untimed })) || can({ type: "startRecording", sound: true });
  const overlayShown = (state.showing && (!allows(state.permission) || state.phase === "Failed" || !port.present || (video && !allows(state.mic) && !inProgress))) || (active && state.agent.stage === "Asked");
  const thinViewfinder = active && !overlayShown && !inProgress;
  const recordingVideo = standalone && active && !overlayShown && state.film.stage === "Running";
  const thinModes = thinViewfinder && allows(state.mic);
  const thinLight = thinViewfinder && native && lens?.flash === true;
  const alternate = !port.nativePreview || lens?.alternate === "Available";
  const flip = { type: "flip", alternate } satisfies Event;
  const nextLens = state.lens === "Back" ? "Front" : "Back";
  const canFlip = can(flip);
  const thinLens = thinViewfinder && native && canFlip;
  const thinZoom = thinViewfinder && native && free(state) && state.lens === "Back" && (lens?.maximum ?? oneTime) > (lens?.minimum ?? oneTime);
  const frame = thinViewfinder ? focusFrame(state) : undefined;
  const thinFocus = standalone && native ? frame : undefined;
  const timerPreview = !video && frame !== undefined ? {
    frame, suite: thinFocus !== undefined,
    current: () => focusFrame(runtime.runSync(Effect.flatMap(CameraMachine, (machine) => machine.get()))) === frame,
  } : undefined;
  const capture = last?.ownedCapture;
  const thinCapture = standalone && native && thinViewfinder && free(state) && can({ type: "openLast" }) && capture !== undefined;
  const bindNativeCapture = thinCapture ? (button: HTMLButtonElement | null) => {
    if (button === null) return undefined;
    const source = button.closest("[data-alpha-camera-root]");
    return suiteCameraCapture(button, `${state.visit}:${state.preview}:${state.last}`, () => {
      const live = runtime.runSync(Effect.flatMap(CameraMachine, (machine) => machine.get()));
      return source?.contains(button) && !isScreenTargetProtected(button) && screenFullyVisible(button)
        && live.visit === state.visit && live.preview === state.preview && live.last === state.last && ready(live) && free(live)
        && live.agent.stage !== "Asked" && runtime.runSync(assets.read(live.last)) === last ? capture : undefined;
    });
  } : undefined;
  const viewfinderLayer = thinModes || thinLight || thinLens || thinZoom || thinCapture || thinFocus !== undefined ? "camera-mode" : undefined;
  const openCapture = () => {
    if (thinCapture && capture !== undefined) void runtime.runPromiseExit(openCameraCapture(capture));
    else fire({ type: "openLast" });
  };
  const dismiss = { type: "dismiss" } as const;
  const samePreview = (live: Visit) => live.visit === state.visit && live.preview === state.preview;
  const sameNotice = (live: Visit) => samePreview(live) && live.said === state.said;
  const noticeLayer = standalone && can(dismiss) ? viewfinderLayer : undefined;
  const bindNotice = (button: HTMLButtonElement | null) => {
    if (button === null) return;
    const live = () => runtime.runSync(Effect.flatMap(CameraMachine, (machine) => machine.get()));
    return suiteScreenDestination(button, () => {
      const anchor = button.closest("[data-alpha-camera-root]");
      if (anchor === null || !sameNotice(live())) return undefined;
      return (arrived) => {
        const current = live();
        return arrived === anchor && samePreview(current) && current.said === "Quiet" && !button.isConnected
          && arrived.querySelector("[data-alpha-camera='said']") === null;
      };
    }, `${state.visit}:${state.preview}:${state.said}`);
  };
  const bindSetting = (setting: Mode | FlashSetting | Lens | ZoomSetting, source?: number | FlashSetting): RefCallback<HTMLButtonElement> => (element) => {
    if (element === null) return;
    const witness = source === undefined ? `${state.visit}:${state.preview}:${setting}` : `${state.visit}:${state.preview}:${state.mode}:${source}:${setting}`;
    return suiteScreenConfirmation(element, witness, (press, current) => {
      const currentPreview = Effect.flatMap(CameraMachine, (machine) => Effect.map(machine.get(), (live) => {
        const sameSetting = source === undefined || live.mode === state.mode &&
          (typeof source === "number" ? live.zoom === source : free(live) && flashOf(live) === source);
        return live.visit === state.visit && live.preview === state.preview && sameSetting && current();
      }));
      return runtime.runPromise(cameraScreenPress(setting, press, currentPreview));
    });
  };
  const bindLight = thinLight ? (setting: FlashSetting) => bindSetting(setting, video ? lightSetting : undefined) : undefined;

  return (
    <section
      aria-label="Camera"
      data-alpha-camera-root=""
      data-alpha-camera-native={native ? "" : undefined}
      data-screen-withheld-view={state.showing && state.mic.asked && !microphoneAnswered ? "" : undefined}
      data-alpha-suite-layer={recordingVideo ? "camera-recording" : viewfinderLayer}
      data-alpha-suite-describe={recordingVideo ? "" : undefined}
      data-alpha-suite-ready={thinLight && video ? lightSetting : undefined}
      ref={native ? pageMark("alpha-camera-native") : undefined}
      // eslint-disable-next-line better-tailwindcss/no-unknown-classes -- design.md, "Dark": Camera keeps a dark viewfinder and controls in both themes, as in develop
      className={cn("dark relative isolate min-h-0 flex-1 overflow-hidden text-foreground", cameraBands, !native && "bg-background")}
    >
      {native && (
        <>
          <span aria-hidden className="absolute inset-x-0 top-0 h-(--camera-finder-top) bg-background landscape:hidden" />
          <span aria-hidden className={cn("absolute inset-x-0 bottom-0 bg-background landscape:top-auto landscape:h-(--alpha-dock-bar-clearance,0px)", bands.below)} />
          <span aria-hidden className="absolute inset-y-0 right-0 hidden w-33 bg-background landscape:block" />
        </>
      )}
      <Viewfinder runtime={runtime} state={state} native={native} nativePreview={port.nativePreview} bind={bind}
        zoom={currentZoom} clamp={clampZoom} thinFocus={thinFocus} focusAt={(point, center) => runtime.runPromise(focus(point, center))} />

      <header data-alpha-app-header="main" className={cn("absolute inset-x-0 top-0 z-10 grid h-13 items-center px-2.5 portrait:top-(--camera-header-top)", inProgress ? "grid-cols-[auto_minmax(0,1fr)_auto]" : "grid-cols-[--spacing(13)_minmax(0,1fr)_--spacing(13)]", railed)}>
        <div className="flex items-center justify-start">
          {!standalone && shell && (launcher ? shell.backOnLauncher : shell.back) && <button type="button" className={cn(headerButton, "rounded-lg")} aria-label="Back to apps" onClick={() => void alpha.back()}><ChevronLeft className="size-5.5" aria-hidden /></button>}
        </div>
        <div className="flex min-w-0 items-center justify-center gap-1">
          {inProgress && (
            <span role="timer" aria-label="Recording" className="flex h-7.5 shrink-0 items-center gap-2 rounded-segment bg-background/75 px-3 text-sm font-semibold whitespace-nowrap text-foreground tabular-nums">
              <span aria-hidden className="size-1.75 rounded-full bg-record motion-safe:animate-blink" />{timed(state.film)}
            </span>
          )}
          {lens?.flash && (writingLight || lights.some(({ choose }) => choose !== undefined)) && <Lights video={video} choices={lights} busy={writingLight} bind={bindLight} />}
          {lens !== undefined && !lens.flash && !inProgress && (
            <span data-alpha-camera="no-flash" className="flex h-13 shrink-0 items-center gap-1.5 px-2.5 text-sm font-semibold text-foreground/70">
              <ZapOff className="size-4.5" aria-hidden />{state.lens === "Front" ? "Front" : "Back"} camera has no flash
            </span>
          )}
        </div>
        <div className="flex items-center justify-end">
          {!inProgress && (
            <button
              type="button" className={cn(headerButton, !alternate && "hidden")} hidden={!alternate} aria-label={flipLabels[state.lens]}
              data-alpha-camera-setting={nextLens} data-alpha-suite-control={thinLens ? "" : undefined}
              ref={thinLens ? bindSetting(nextLens) : undefined} disabled={!canFlip} onClick={() => {
                if (!canFlip) return;
                cancelCountdown();
                void runtime.runPromiseExit(Effect.flatMap(CameraMachine, (machine) =>
                  machine.send(flip, From.owner, samePreview)));
              }}
            >
              <SwitchCamera className="size-5.5" aria-hidden />
            </button>
          )}
        </div>
      </header>

      {activeCountdown !== null && activeCountdown > 0 && <CountdownOverlay seconds={activeCountdown} />}

      {state.said !== "Quiet" && (
        <button key={state.said} ref={noticeLayer === undefined ? undefined : bindNotice}
          type="button" data-alpha-camera="said" aria-label="Dismiss camera message" data-alpha-suite-control={noticeLayer}
          className={cn("absolute inset-x-4 top-[calc(var(--camera-finder-top)+--spacing(3))] z-20 flex items-center rounded-tile bg-background/62 px-4 py-3 text-left text-foreground motion-safe:animate-drop landscape:top-16 landscape:right-37", focusRing)}
          onClick={() => {
            if (can(dismiss)) void runtime.runPromiseExit(Effect.flatMap(CameraMachine, (machine) => machine.send(dismiss, From.owner, sameNotice)));
          }}>
          <span className="text-subject leading-normal">{notices[state.said]}</span>
        </button>
      )}
      <ZoomStops state={state} lens={lens} top={bands.zoom} zoom={currentZoom} can={can} hidden={overlayShown} bind={thinZoom ? bindSetting : undefined} />
      <Access state={state} present={port.present} native={port.nativePreview} can={can} fire={fire} takeSilent={() => fire({ type: "startRecording", sound: false })} />
      {active && state.agent.stage === "Asked" && (
        <section aria-label="Camera request" data-screen-withheld="" className={cn("absolute inset-x-4 z-20 mx-auto flex max-w-md -translate-y-full flex-col gap-3 rounded-tile bg-secondary p-4 text-secondary-foreground landscape:top-auto landscape:right-37 landscape:bottom-[calc(var(--alpha-dock-bar-clearance,0px)+--spacing(28))] landscape:translate-y-0", bands.zoom)}>
          <strong>Take a photo for Alpha?</strong>
          {state.requestedLens !== "AsShown" && <span className="text-sm text-muted-foreground">{chosenLens(state) === "Front" ? "Front camera" : "Back camera"}</span>}
          <div className="flex flex-wrap justify-end gap-2">
            <Button variant="ghost" size="sm" disabled={!can({ type: "agentDecline" })} onClick={() => fire({ type: "agentDecline" })}>Decline</Button>
            <Button size="sm" disabled={!can({ type: "agentApprove" })} onClick={() => void runtime.runPromiseExit(approveCapture())}>Take photo</Button>
          </div>
        </section>
      )}

      {!inProgress && (
        <div role="radiogroup" aria-label="Camera mode" data-alpha-camera="modes" data-screen-observe-only={active ? undefined : ""}
          className={cn("absolute inset-x-0 z-10 flex h-11 items-center justify-center gap-2 landscape:top-auto landscape:bottom-[calc(var(--alpha-dock-bar-clearance,0px)+--spacing(2))]", bands.modes, railed)}>
          {(["Video", "Photo"] satisfies Mode[]).map((mode) => (
            <button
              key={mode}
              type="button"
              role="radio"
              aria-label={`${mode} mode`}
              aria-checked={state.mode === mode}
              data-alpha-camera-setting={mode}
              data-alpha-suite-control={thinModes ? "" : undefined}
              ref={thinModes ? bindSetting(mode) : undefined}
              disabled={!can({ type: "setMode", mode })}
              className={cn("flex min-h-11 shrink-0 flex-col items-center justify-center gap-1.25 px-3.5 text-subject font-semibold transition-colors duration-base disabled:opacity-60 landscape:rounded-tile landscape:bg-background/62", state.mode === mode ? "text-foreground" : "text-foreground/55", focusRing)}
              onClick={() => {
                cancelCountdown();
                fire({ type: "setMode", mode });
              }}
            >
              {mode}<span aria-hidden className={cn("size-1 rounded-full bg-foreground", state.mode !== mode && "invisible")} />
            </button>
          ))}
        </div>
      )}

      <CameraCaptureBar state={state} last={last && can({ type: "openLast" }) ? last : undefined} assets={assets} standalone={standalone}
        video={video} inProgress={inProgress} active={active} activeCountdown={activeCountdown} videoShutter={videoShutter}
        photoShutter={photoShutter} selfTimer={selfTimer} timerPreview={timerPreview} openCapture={openCapture} openLastFromAsk={openLastFromAsk}
        bindNativeCapture={bindNativeCapture} onShutter={click} onCycleSelfTimer={cycleSelfTimer} />
    </section>
  );
}
