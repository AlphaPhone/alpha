// spec/app/files/correction.md, "Story: Correct a page's edges"
import { Alert, Button, Dialog, DialogContent, DialogTitle, cn, focusRing } from "@repo/ui";
import type { ScanCorner, ScanCorners } from "@elizaos/plugin-files-client";
import { Effect, Exit, type Layer } from "effect";
import { RotateCw } from "lucide-react";
import { useMemo, useRef, useState, useSyncExternalStore, type PointerEvent, type RefObject } from "react";
import { Machine, type Correction } from "../../gen/app__files__correction.effect.vibe";
import { useMachine } from "../../gen/app__files__correction.react.ts";
import { bindScreenControlVisit, reportScreenPress, seeScreen } from "../assistant/screen-dom.ts";
import { thinScreenDestination } from "../assistant/thin-web-screen.ts";
import type { Resident, Shown } from "../runtime/ui.tsx";
import { ScanAssets, setScanOutline, type ScanOutline, type scan } from "./scan.vibe";
import { scanButton, scanCorrectionLayer, scanDocumentLayer, scanPanel, scanPrimary, scanTitle, type ScanCorrectionOrigin } from "./scan-dialog.ts";
import { From } from "../runtime/index.vibe";

type Runtime = Layer.Success<typeof scan> | Resident;
const names = ["Top left", "Top right", "Bottom right", "Bottom left"];
const moves: Readonly<Record<string, readonly [number, number]>> = { ArrowUp: [0, -.01], ArrowDown: [0, .01], ArrowLeft: [-.01, 0], ArrowRight: [.01, 0] };
const cancelCorrection = { type: "cancel" } as const;
const retryCorrection = { type: "tryAgain" } as const;
const moved = (values: ScanCorners, point: number, next: ScanCorner): ScanCorners =>
  [point === 0 ? next : values[0], point === 1 ? next : values[1], point === 2 ? next : values[2], point === 3 ? next : values[3]];
const limited = (value: number) => Math.max(0, Math.min(1, value));
const rotationTransform = (turns: number) => turns === 0 ? "" : `rotate(${turns * 90}deg)`;
const sameOutline = (left: ScanOutline, right: ScanOutline) => left.turns === right.turns
  && left.corners.every((corner, index) => corner.x === right.corners[index]?.x && corner.y === right.corners[index]?.y);
const unrotated = (nx: number, ny: number, turns: number): ScanCorner => {
  const step = ((turns % 4) + 4) % 4;
  if (step === 1) return { x: limited(ny), y: limited(1 - nx) };
  if (step === 2) return { x: limited(1 - nx), y: limited(1 - ny) };
  if (step === 3) return { x: limited(1 - ny), y: limited(nx) };
  return { x: limited(nx), y: limited(ny) };
};

/** The currently reviewed document crop, manipulable by touch or arrow keys. @model spec/app/files/correction.md */
export function ScanCorrection({ runtime, origin }: Pick<Shown<Runtime>, "runtime"> & { readonly origin: RefObject<ScanCorrectionOrigin | undefined> }) {
  const { state, can, send } = useMachine(runtime);
  const assetsShelf = runtime.runSync(Effect.flatMap(ScanAssets, (assets) => assets.version()));
  useSyncExternalStore(assetsShelf.subscribe, assetsShelf.snapshot, assetsShelf.snapshot);
  const [drag, setDrag] = useState<{ image: number; point: number; corner: ScanCorner; box: DOMRect | undefined } | undefined>();
  const dialog = useRef<HTMLDivElement>(null);
  const picture = useRef<HTMLDivElement>(null);
  const started = origin.current;
  const visit = useMemo(() => ({ started, revision: state?.edges.revision }), [started, state?.edges.revision]);
  if (!state?.image) return null;
  const image = state.image;
  const page = runtime.runSync(Effect.flatMap(ScanAssets, (assets) => assets.read(image)));
  if (!page) return null;
  const draft = runtime.runSync(Effect.flatMap(ScanAssets, (assets) => assets.outline(image)));
  const corners = drag?.image === image ? moved(draft.corners, drag.point, drag.corner) : draft.corners;
  const canMove = can({ type: "moveCorner" }, "Owner");
  const canCancel = can(cancelCorrection, "Owner");
  const canRetry = can(retryCorrection, "Owner");
  const apply = (next: typeof draft) => { if (canMove) void runtime.runPromiseExit(setScanOutline(image, next)); };
  const offersCancel = canCancel && drag === undefined && started?.image === image && state.edges.revision >= started.revision;
  const offersRotate = offersCancel && canMove;
  const offersRetry = offersCancel && canRetry;
  const readCorrection = () => runtime.runSync(Effect.flatMap(Machine, (machine) => machine.get()));
  const currentPanel = (layer: HTMLElement, latest: Correction) => started !== undefined
    && origin.current === started && started.current() && dialog.current === layer
    && latest.image === image && seeScreen(layer.ownerDocument)?.root === layer;
  const captureCancel = (button: HTMLButtonElement) => {
    const layer = dialog.current;
    if (!layer || !started || !offersCancel) return undefined;
    const current = (latest: Correction) => currentPanel(layer, latest) && layer.contains(button) && latest.edges.revision === visit.revision;
    if (!current(readCorrection())) return undefined;
    const arrived = (anchor: Element) => {
      const latest = readCorrection();
      return anchor === started.scanner && !layer.isConnected && started.current() && latest.image === 0 && latest.edges.revision === visit.revision;
    };
    return { current, arrived };
  };
  const captureRotation = (button: HTMLButtonElement) => {
    const layer = dialog.current;
    const shownPage = picture.current;
    if (!layer || !shownPage || !offersRotate) return undefined;
    const readOutline = () => runtime.runSync(Effect.flatMap(ScanAssets, (assets) => assets.outline(image)));
    const next = { ...draft, turns: (draft.turns + 1) % 4 };
    const current = (latest: Correction, held: ScanOutline) => currentPanel(layer, latest) && layer.contains(button)
      && picture.current === shownPage && latest.edges.revision === state.edges.revision && sameOutline(held, draft);
    if (!current(readCorrection(), readOutline())) return undefined;
    const arrived = (anchor: Element) => {
      const latest = readCorrection();
      return anchor === layer && currentPanel(layer, latest) && layer.contains(button) && picture.current === shownPage
        && latest.edges.revision === state.edges.revision + 1 && sameOutline(readOutline(), next)
        && shownPage.style.transform === rotationTransform(next.turns);
    };
    return { current, arrived, next };
  };
  const captureRetry = (button: HTMLButtonElement) => {
    const layer = dialog.current;
    if (!layer || !offersRetry) return undefined;
    const current = (latest: Correction) => currentPanel(layer, latest) && layer.contains(button)
      && latest.failed && latest.edges.revision === state.edges.revision;
    if (!current(readCorrection())) return undefined;
    const arrived = (anchor: Element) => {
      const latest = readCorrection();
      const revision = state.edges.revision + 1;
      return anchor === layer && currentPanel(layer, latest) && latest.edges.revision === revision
        && layer.getAttribute("data-alpha-scan-outline") === String(revision);
    };
    return { current, arrived };
  };
  const bindControl = (button: HTMLButtonElement | null, offered: boolean,
    capture: (button: HTMLButtonElement) => { arrived: (anchor: Element) => boolean } | undefined) => {
    if (button === null || !offered) return;
    const disposeVisit = bindScreenControlVisit(button, visit);
    const disposeDestination = thinScreenDestination(button, () => capture(button)?.arrived, visit, "read");
    return () => { disposeVisit(); disposeDestination(); };
  };
  const cancel = (button?: HTMLButtonElement, trusted = true) => {
    if (!canCancel) return;
    const source = button === undefined ? undefined : captureCancel(button);
    if (source === undefined && !trusted && button !== undefined) {
      reportScreenPress(button, Promise.resolve(false));
      return;
    }
    setDrag(undefined);
    const result = runtime.runPromiseExit(Effect.flatMap(Machine, (machine) => machine.send(cancelCorrection, From.owner, source?.current)));
    if (button !== undefined && source !== undefined) reportScreenPress(button, result.then((exit) => Exit.isSuccess(exit) ? () => {
      const shown = seeScreen(button.ownerDocument);
      return shown?.root !== undefined && source.arrived(shown.root);
    } : false));
  };
  const rotate = (button: HTMLButtonElement, trusted: boolean) => {
    const source = captureRotation(button);
    if (!source) {
      if (trusted || !offersRotate) apply({ ...draft, turns: (draft.turns + 1) % 4 });
      else reportScreenPress(button, Promise.resolve(false));
      return;
    }
    const result = runtime.runPromise(setScanOutline(image, source.next, source.current));
    reportScreenPress(button, result.then((accepted) => accepted ? () => {
      const shown = seeScreen(button.ownerDocument);
      return shown?.root !== undefined && source.arrived(shown.root);
    } : false));
  };
  const retry = (button: HTMLButtonElement, trusted: boolean) => {
    const source = captureRetry(button);
    if (!source) {
      if (trusted || !offersRetry) void send(retryCorrection, From.owner);
      else reportScreenPress(button, Promise.resolve(false));
      return;
    }
    const result = runtime.runPromiseExit(Effect.flatMap(Machine, (machine) => machine.send(retryCorrection, From.owner, source.current)));
    reportScreenPress(button, result.then((exit) => Exit.isSuccess(exit) ? () => {
      const shown = seeScreen(button.ownerDocument);
      return shown?.root !== undefined && source.arrived(shown.root);
    } : false));
  };
  const place = (event: PointerEvent<HTMLButtonElement>, box: DOMRect | undefined): ScanCorner | undefined => {
    if (!box?.width || !box.height) return undefined;
    return unrotated((event.clientX - box.left) / box.width, (event.clientY - box.top) / box.height, draft.turns);
  };
  const widthDvh = page.width > 0 && page.height > 0 ? 55 * page.width / page.height : 55;
  return (
    <Dialog open onOpenChange={(open) => { if (!open) cancel(); }}>
      <DialogContent ref={dialog} aria-describedby={undefined} closeLabel="Cancel correction" withAskAlpha={offersCancel}
        data-alpha-thin-layer={offersCancel ? scanCorrectionLayer : undefined} data-alpha-scan-outline={state.edges.revision}
        data-screen-withheld={offersCancel ? undefined : ""} className={cn(scanPanel, "overflow-y-auto")}
        closeButtonProps={offersCancel ? {
          ref: (button) => bindControl(button, offersCancel, captureCancel), "data-alpha-thin-control": scanDocumentLayer, "data-screen-press-receipt": "",
          onClick: (event) => { event.preventDefault(); cancel(event.currentTarget, event.isTrusted); },
        } : undefined}>
        <DialogTitle className={scanTitle}>Correct page edges</DialogTitle>
        <div data-screen-withheld="" className="p-6">
          <div
            ref={picture}
            className="relative mx-auto w-full max-w-md"
            style={{ width: `min(100%, ${widthDvh}dvh)`, transform: rotationTransform(draft.turns) }}
          >
            <img src={page.uri} alt="Page to correct" className="block max-h-[55dvh] w-full object-contain" draggable={false} />
            <div className="absolute inset-0">
              <svg viewBox="0 0 100 100" preserveAspectRatio="none" className="pointer-events-none absolute inset-0 size-full fill-primary/15 stroke-primary" aria-hidden>
                <polygon points={corners.map(({ x, y }) => `${x * 100},${y * 100}`).join(" ")} vectorEffect="non-scaling-stroke" />
              </svg>
              {corners.map(({ x, y }, point) => (
                <button
                  key={names[point]}
                  type="button"
                  disabled={!canMove}
                  aria-label={`${names[point]} corner`}
                  className={cn("absolute flex size-11 -translate-1/2 touch-none items-center justify-center", focusRing)}
                  style={{ left: `${x * 100}%`, top: `${y * 100}%` }}
                  onPointerDown={(event) => {
                    if (!canMove) return;
                    try { event.currentTarget.setPointerCapture?.(event.pointerId); } catch (cause) { void cause; }
                    setDrag({ image, point, corner: { x, y }, box: event.currentTarget.parentElement?.getBoundingClientRect() });
                  }}
                  onPointerMove={(event) => {
                    if (drag?.image !== image || drag.point !== point) return;
                    const corner = place(event, drag.box);
                    if (corner) setDrag({ ...drag, corner });
                  }}
                  onPointerCancel={() => setDrag(undefined)}
                  onLostPointerCapture={() => setDrag(undefined)}
                  onPointerUp={(event) => {
                    if (drag?.image !== image || drag.point !== point) return;
                    const corner = place(event, drag.box);
                    setDrag(undefined);
                    if (corner) apply({ ...draft, corners: moved(draft.corners, point, corner) });
                  }}
                  onKeyDown={(event) => {
                    if (!canMove) return;
                    const xy = moves[event.key];
                    if (xy) {
                      event.preventDefault();
                      apply({ ...draft, corners: moved(draft.corners, point, { x: limited(x + xy[0]), y: limited(y + xy[1]) }) });
                    }
                  }}
                ><span className="size-3 rounded-full border border-primary-foreground bg-primary" /></button>
              ))}
            </div>
          </div>
        </div>
        {state.failed && <Alert data-screen-withheld="" variant="destructive">Invalid crop area</Alert>}
        <div className="flex flex-wrap justify-between gap-2">
          <div className="flex flex-wrap gap-2">
            <Button ref={(button) => bindControl(button, offersRotate, captureRotation)} variant="secondary" className={scanButton} disabled={!canMove}
              data-alpha-thin-control={offersRotate ? scanCorrectionLayer : undefined} data-screen-press-receipt={offersRotate ? "" : undefined}
              data-screen-withheld={offersRotate ? undefined : ""} onClick={(event) => rotate(event.currentTarget, event.isTrusted)}>
              <RotateCw />{`Rotate ${draft.turns * 90}°`}
            </Button>
            {canRetry && <Button ref={(button) => bindControl(button, offersRetry, captureRetry)} variant="secondary" className={scanButton}
              data-alpha-thin-control={offersRetry ? scanCorrectionLayer : undefined} data-screen-press-receipt={offersRetry ? "" : undefined}
              data-screen-withheld={offersRetry ? undefined : ""} onClick={(event) => retry(event.currentTarget, event.isTrusted)}>Try again</Button>}
          </div>
          <Button data-screen-withheld="" className={scanPrimary} disabled={!can({ type: "useCorrection" }, "Owner") || drag !== undefined} onClick={() => void send({ type: "useCorrection" }, From.owner)}>Apply</Button>
        </div>
      </DialogContent>
    </Dialog>
  );
}
