// spec/app/photos/viewer.md, "Cropping a photo shows its full rotated frame, and only the area applied changes the edit"
import { X } from "lucide-react";
import { useCallback, useRef, useState, type KeyboardEvent, type PointerEvent, type RefCallback } from "react";
import { Button, cn, focusRing } from "@repo/ui";
import { cropUnits, wholePhoto, type CropBounds } from "../../gen/app__photos__viewer.ts";
import { suiteScreenDestination } from "../assistant/suite-web-screen.ts";

export const editHeader = "flex h-13 shrink-0 items-center gap-2 pr-4 pl-3";
export const editTool = "bg-accent hover:bg-accent/90 active:bg-accent/80";
export const editFrame = "mx-8 mt-4.5 aspect-3/4 shrink self-stretch landscape:mx-4 landscape:mt-0 landscape:aspect-auto landscape:flex-1";

interface CropHeaderProps {
  readonly onCancel: () => void;
  readonly onApply?: () => void;
  readonly thinCancel?: { readonly ref: RefCallback<HTMLButtonElement>; readonly ready: string };
}

/** The crop actions stay available above its media and ratio controls. */
export function CropHeader({ onCancel, onApply, thinCancel }: CropHeaderProps) {
  return <header data-host-chrome="" className={editHeader}>
    <Button ref={thinCancel?.ref} variant="ghost" size="icon" aria-label="Cancel crop" onClick={onCancel}
      data-alpha-suite-control={thinCancel ? "photos-still-editor" : undefined} data-alpha-suite-ready={thinCancel?.ready}><X /></Button>
    <h1 className="sr-only">Crop photo</h1>
    <Button className="ml-auto px-4.5" size="sm" aria-label="Apply crop" disabled={onApply === undefined} onClick={onApply}>Done</Button>
  </header>;
}

const aspects = [
  { key: "Free", ratio: 0 }, { key: "Square", ratio: 1 },
  { key: "4:3", ratio: 4 / 3 }, { key: "16:9", ratio: 16 / 9 },
] as const;
type Aspect = (typeof aspects)[number];

const corners = [
  { key: "nw", label: "Resize from top left", style: "top-0 left-0 -translate-1/2 cursor-nwse-resize", east: false, south: false },
  { key: "ne", label: "Resize from top right", style: "top-0 right-0 translate-x-1/2 -translate-y-1/2 cursor-nesw-resize", east: true, south: false },
  { key: "sw", label: "Resize from bottom left", style: "bottom-0 left-0 -translate-x-1/2 translate-y-1/2 cursor-nesw-resize", east: false, south: true },
  { key: "se", label: "Resize from bottom right", style: "right-0 bottom-0 translate-1/2 cursor-nwse-resize", east: true, south: true },
] as const;
type Corner = (typeof corners)[number];

type Source = { readonly image: string; readonly width: number; readonly height: number };
type Delta = { readonly x: number; readonly y: number };
type Draft = { readonly bounds: CropBounds; readonly aspect: Aspect };
type Gesture = {
  readonly pointer: number;
  readonly origin: Delta;
  readonly frame: DOMRect;
  readonly bounds: CropBounds;
  readonly corner?: Corner;
};

type Interaction = { readonly draft: Draft; readonly gesture?: Gesture };

const minimum = cropUnits / 20;
const step = cropUnits / 50;
const free = aspects[0];
const clamp = (value: number, min: number, max: number) => Math.round(Math.max(min, Math.min(max, value)));
const percent = (value: number) => `${value / (cropUnits / 100)}%`;
const rectangle = ({ x, y, width, height }: CropBounds) => ({ left: percent(x), top: percent(y), width: percent(width), height: percent(height) });
const boundsMatch = (a: CropBounds, b: CropBounds) => a.x === b.x && a.y === b.y && a.width === b.width && a.height === b.height;
const sameDraft = (a: Draft, b: Draft) => a.aspect === b.aspect && boundsMatch(a.bounds, b.bounds);
const resetDraft: Draft = { bounds: wholePhoto, aspect: free };

function frameRatio(aspect: Aspect, { width, height }: Source): number {
  if (aspect.ratio === 0) return 0;
  return (height > width ? 1 / aspect.ratio : aspect.ratio) * height / width;
}

function fit(ratio: number): CropBounds {
  const width = clamp(cropUnits * ratio, 1, cropUnits);
  const height = clamp(cropUnits / ratio, 1, cropUnits);
  return { x: Math.floor((cropUnits - width) / 2), y: Math.floor((cropUnits - height) / 2), width, height };
}

function change(bounds: CropBounds, { x, y }: Delta, ratio: number, corner?: Corner): CropBounds {
  if (!corner) return { ...bounds, x: clamp(bounds.x + x, 0, cropUnits - bounds.width), y: clamp(bounds.y + y, 0, cropUnits - bounds.height) };
  const { east, south } = corner;
  const anchorX = east ? bounds.x : bounds.x + bounds.width;
  const anchorY = south ? bounds.y : bounds.y + bounds.height;
  const maxWidth = east ? cropUnits - anchorX : anchorX;
  const maxHeight = south ? cropUnits - anchorY : anchorY;
  const minWidth = Math.min(minimum, bounds.width);
  const minHeight = Math.min(minimum, bounds.height);
  let width = clamp(bounds.width + (east ? x : -x), minWidth, maxWidth);
  let height = clamp(bounds.height + (south ? y : -y), minHeight, maxHeight);
  if (ratio > 0) {
    if (Math.abs(width - bounds.width) / ratio >= Math.abs(height - bounds.height)) height = width / ratio;
    else width = height * ratio;
    const scale = Math.min(Math.max(1, minWidth / width, minHeight / height), maxWidth / width, maxHeight / height);
    width = clamp(width * scale, 1, maxWidth);
    height = clamp(height * scale, 1, maxHeight);
  }
  return { x: east ? anchorX : anchorX - width, y: south ? anchorY : anchorY - height, width, height };
}

interface Props {
  readonly source: Source;
  readonly bounds: CropBounds;
  readonly onCancel: () => void;
  readonly onApply: (bounds: CropBounds) => void;
  readonly onDecode: () => void;
  readonly thinCancel?: CropHeaderProps["thinCancel"];
  readonly thinReady?: string;
}

/** Move or resize a crop over the whole rotated image. The preview changes only after applying it. */
export function CropFrame({ source, bounds, onCancel, onApply, onDecode, thinCancel, thinReady }: Props) {
  const [interaction, setInteraction] = useState<Interaction>({ draft: { bounds, aspect: free } });
  const liveRef = useRef(interaction);
  const { draft } = interaction;
  const imageRef = useRef<HTMLDivElement>(null);
  const outlineRef = useRef<HTMLDivElement>(null);
  const frameFocus = useCallback((node: HTMLDivElement | null) => {
    outlineRef.current = node;
    node?.focus({ preventScroll: true });
  }, []);
  const ratio = frameRatio(draft.aspect, source);
  const imageRatio = source.width / source.height;
  const rect = draft.bounds;
  const left = percent(rect.x), top = percent(rect.y);
  const right = percent(rect.x + rect.width), bottom = percent(rect.y + rect.height);
  const outside = `polygon(evenodd, 0% 0%, 100% 0%, 100% 100%, 0% 100%, 0% 0%, ${left} ${top}, ${right} ${top}, ${right} ${bottom}, ${left} ${bottom}, ${left} ${top})`;

  function update(next: Interaction) {
    liveRef.current = next;
    setInteraction(next);
  }
  function begin(event: PointerEvent<HTMLElement>, corner?: Corner) {
    const current = liveRef.current;
    if (event.button !== 0 || current.gesture) return;
    const frame = imageRef.current?.getBoundingClientRect();
    if (!frame || frame.width < 1 || frame.height < 1) return;
    event.stopPropagation();
    try {
      event.currentTarget.setPointerCapture?.(event.pointerId);
    } catch {
      return;
    }
    update({ ...current, gesture: { pointer: event.pointerId, origin: { x: event.clientX, y: event.clientY }, frame, bounds: current.draft.bounds, corner } });
  }
  function move(event: PointerEvent<HTMLElement>) {
    const current = liveRef.current;
    const held = current.gesture;
    if (!held || held.pointer !== event.pointerId) return;
    const delta = {
      x: (event.clientX - held.origin.x) / held.frame.width * cropUnits,
      y: (event.clientY - held.origin.y) / held.frame.height * cropUnits,
    };
    update({ ...current, draft: { ...current.draft, bounds: change(held.bounds, delta, ratio, held.corner) } });
  }
  function end(event: PointerEvent<HTMLElement>) {
    const current = liveRef.current;
    if (current.gesture?.pointer === event.pointerId) update({ draft: current.draft });
  }
  function nudge(event: KeyboardEvent<HTMLDivElement>) {
    const directions: Record<string, Delta> = { ArrowLeft: { x: -step, y: 0 }, ArrowRight: { x: step, y: 0 }, ArrowUp: { x: 0, y: -step }, ArrowDown: { x: 0, y: step } };
    const delta = directions[event.key];
    if (delta === undefined) return;
    event.preventDefault();
    const current = liveRef.current;
    update({ ...current, draft: { ...current.draft, bounds: change(current.draft.bounds, delta, ratio, event.shiftKey ? corners[3] : undefined) } });
  }
  function choice(aspect: Aspect): Draft {
    const wanted = frameRatio(aspect, source);
    return { aspect, bounds: wanted === 0 ? rect : fit(wanted) };
  }
  const bindThinAction = useCallback((button: HTMLButtonElement | null, next: Draft) => {
    if (!button || thinReady === undefined) return undefined;
    return suiteScreenDestination(button, () => {
      const anchor = button.closest("[data-alpha-suite-layer='photos-crop']");
      const outline = outlineRef.current;
      const image = imageRef.current?.querySelector("img");
      if (!anchor || !outline || !image || liveRef.current !== interaction || liveRef.current.gesture !== undefined) return undefined;
      const matches = (expected: Draft) =>
        anchor.getAttribute("data-alpha-suite-ready") === thinReady && anchor.contains(outline) && anchor.contains(image)
        && image.complete && image.naturalWidth > 0 && image.getAttribute("src") === source.image
        && Object.entries(rectangle(expected.bounds)).every(([key, value]) => outline.style.getPropertyValue(key) === value)
        && anchor.querySelector("[aria-label='Crop aspect'] [aria-pressed='true']")?.getAttribute("aria-label") === `${expected.aspect.key} crop`;
      if (!matches(draft)) return undefined;
      return (drawn) => drawn === anchor && liveRef.current.gesture === undefined
        && sameDraft(liveRef.current.draft, next) && matches(next);
    }, JSON.stringify([thinReady, draft.aspect.key, draft.bounds]));
  }, [draft, interaction, source.image, thinReady]);
  function thinAction(next: Draft) {
    return thinReady === undefined || interaction.gesture !== undefined || sameDraft(draft, next)
      ? undefined : { "data-alpha-suite-control": "photos-crop", "data-alpha-suite-ready": thinReady, "data-consequence": "none" };
  }
  const thinReset = thinAction(resetDraft);
  return <>
    <CropHeader onCancel={onCancel} onApply={() => onApply(rect)} thinCancel={thinCancel} />
    <div className={cn("relative flex min-h-0 items-center justify-center p-5 [container-type:size]", editFrame)}>
      <div ref={imageRef} className="relative touch-none" style={{ width: `min(100cqw, calc(100cqh * ${imageRatio}))`, aspectRatio: imageRatio }}>
        <div className="pointer-events-none absolute inset-0 overflow-hidden">
          <img src={source.image} alt="" draggable={false} onLoad={onDecode} className="absolute inset-0 size-full" />
          <div aria-hidden className="absolute inset-0 bg-background/65" style={{ clipPath: outside }} />
        </div>
        <div ref={frameFocus} tabIndex={0} role="group" aria-label="Crop area" aria-describedby="alpha-photos-crop-keys"
          className={cn(focusRing, "absolute cursor-move border-2 border-foreground")}
          style={rectangle(rect)}
          onPointerDown={(event) => begin(event)} onPointerMove={move} onPointerUp={end} onPointerCancel={end} onLostPointerCapture={end} onKeyDown={nudge}>
          <span aria-hidden className="pointer-events-none absolute inset-x-0 top-1/3 h-1/3 border-y border-foreground/40" />
          <span aria-hidden className="pointer-events-none absolute inset-y-0 left-1/3 w-1/3 border-x border-foreground/40" />
          {corners.map((corner) => <button key={corner.key} type="button" aria-label={corner.label} tabIndex={-1}
            className={cn("absolute grid size-10 place-items-center", corner.style)} onPointerDown={(event) => begin(event, corner)}>
            <span className="pointer-events-none size-3 rounded-full bg-foreground" />
          </button>)}
        </div>
      </div>
    </div>
    <p className="sr-only" id="alpha-photos-crop-keys">Use the arrow keys to move the crop. Hold Shift to resize it.</p>
    <div role="group" aria-label="Crop aspect" className="mt-6.5 flex shrink-0 flex-wrap justify-center gap-2 px-3 pb-4 landscape:mt-2">
      {aspects.map((aspect) => {
        const next = choice(aspect);
        const thinAspect = thinAction(next);
        return <Button key={aspect.key} size="sm" variant="secondary" ref={thinAspect ? (button) => bindThinAction(button, next) : undefined}
          className={cn("px-3.5", draft.aspect === aspect ? "bg-foreground text-background hover:bg-foreground/90 active:bg-foreground/80" : editTool)}
          aria-label={`${aspect.key} crop`} aria-pressed={draft.aspect === aspect} onClick={() => update({ draft: next })} {...thinAspect}>{aspect.key}</Button>;
      })}
      <Button variant="secondary" size="sm" className={cn("px-3.5", editTool)} aria-label="Reset crop"
        ref={thinReset ? (button) => bindThinAction(button, resetDraft) : undefined}
        onClick={() => update({ draft: resetDraft })} {...thinReset}>Reset</Button>
    </div>
  </>;
}
