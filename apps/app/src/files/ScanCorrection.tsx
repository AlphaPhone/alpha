// spec/app/files/correction.md, "Story: Correct a page's edges"
import { Alert, Button, Dialog, DialogContent, DialogTitle, cn, focusRing } from "@repo/ui";
import type { ScanCorner, ScanCorners } from "@elizaos/plugin-files-client";
import { Effect, type Layer } from "effect";
import { RotateCw } from "lucide-react";
import { useState, useSyncExternalStore, type PointerEvent } from "react";
import { useMachine } from "../../gen/app__files__correction.react.ts";
import type { Resident, Shown } from "../runtime/ui.tsx";
import { ScanAssets, setScanOutline, type scan } from "./scan.vibe";
import { scanButton, scanPanel, scanPrimary, scanTitle } from "./scan-dialog.ts";
import { From } from "../runtime/index.vibe";

type Runtime = Layer.Success<typeof scan> | Resident;
const names = ["Top left", "Top right", "Bottom right", "Bottom left"];
const moves: Readonly<Record<string, readonly [number, number]>> = { ArrowUp: [0, -.01], ArrowDown: [0, .01], ArrowLeft: [-.01, 0], ArrowRight: [.01, 0] };
const moved = (values: ScanCorners, point: number, next: ScanCorner): ScanCorners =>
  [point === 0 ? next : values[0], point === 1 ? next : values[1], point === 2 ? next : values[2], point === 3 ? next : values[3]];
const limited = (value: number) => Math.max(0, Math.min(1, value));
const unrotated = (nx: number, ny: number, turns: number): ScanCorner => {
  const step = ((turns % 4) + 4) % 4;
  if (step === 1) return { x: limited(ny), y: limited(1 - nx) };
  if (step === 2) return { x: limited(1 - nx), y: limited(1 - ny) };
  if (step === 3) return { x: limited(1 - ny), y: limited(nx) };
  return { x: limited(nx), y: limited(ny) };
};

/** The currently reviewed document crop, manipulable by touch or arrow keys. @model spec/app/files/correction.md */
export function ScanCorrection({ runtime }: Pick<Shown<Runtime>, "runtime">) {
  const { state, can, send } = useMachine(runtime);
  const assetsShelf = runtime.runSync(Effect.flatMap(ScanAssets, (assets) => assets.version()));
  useSyncExternalStore(assetsShelf.subscribe, assetsShelf.snapshot, assetsShelf.snapshot);
  const [drag, setDrag] = useState<{ image: number; point: number; corner: ScanCorner; box: DOMRect | undefined } | undefined>();
  if (!state?.image) return null;
  const image = state.image;
  const page = runtime.runSync(Effect.flatMap(ScanAssets, (assets) => assets.read(image)));
  if (!page) return null;
  const draft = runtime.runSync(Effect.flatMap(ScanAssets, (assets) => assets.outline(image)));
  const corners = drag?.image === image ? moved(draft.corners, drag.point, drag.corner) : draft.corners;
  const canMove = can({ type: "moveCorner" }, "Owner");
  const canCancel = can({ type: "cancel" }, "Owner");
  const canRetry = can({ type: "tryAgain" }, "Owner");
  const apply = (next: typeof draft) => { if (canMove) void runtime.runPromiseExit(setScanOutline(image, next)); };
  const place = (event: PointerEvent<HTMLButtonElement>, box: DOMRect | undefined): ScanCorner | undefined => {
    if (!box?.width || !box.height) return undefined;
    return unrotated((event.clientX - box.left) / box.width, (event.clientY - box.top) / box.height, draft.turns);
  };
  const widthDvh = page.width > 0 && page.height > 0 ? 55 * page.width / page.height : 55;
  return (
    <Dialog open onOpenChange={(open) => { if (!open && canCancel) { setDrag(undefined); void send({ type: "cancel" }, From.owner); } }}>
      <DialogContent aria-describedby={undefined} closeLabel="Cancel correction" className={cn(scanPanel, "overflow-y-auto")}>
        <DialogTitle className={scanTitle}>Correct page edges</DialogTitle>
        <div className="p-6">
          <div
            className="relative mx-auto w-full max-w-md"
            style={{ width: `min(100%, ${widthDvh}dvh)`, transform: draft.turns === 0 ? undefined : `rotate(${draft.turns * 90}deg)` }}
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
        {state.failed && <Alert variant="destructive">Invalid crop area</Alert>}
        <div className="flex flex-wrap justify-between gap-2">
          <div className="flex flex-wrap gap-2">
            <Button variant="secondary" className={scanButton} disabled={!canMove} onClick={() => apply({ ...draft, turns: (draft.turns + 1) % 4 })}><RotateCw />Rotate {draft.turns * 90}°</Button>
            {canRetry && <Button variant="secondary" className={scanButton} onClick={() => void send({ type: "tryAgain" }, From.owner)}>Try again</Button>}
          </div>
          <Button className={scanPrimary} disabled={!can({ type: "useCorrection" }, "Owner") || drag !== undefined} onClick={() => void send({ type: "useCorrection" }, From.owner)}>Apply</Button>
        </div>
      </DialogContent>
    </Dialog>
  );
}
