/** Ask Alpha's sheet motion geometry, thresholds, and easing helpers. */

/** Clamps a value to [0, 1]. */
export const clamp01 = (value: number): number => Math.min(1, Math.max(0, value));

/** Cubic-bezier easing for Ask Alpha's sheet motion. */
export const SHEET_EASE = "cubic-bezier(0.22,1,0.36,1)";
/** Transition for a sheet settling after a drag or a detent change. */
export const PANEL_TRANSITION = `height .42s ${SHEET_EASE}, border-radius .42s, opacity .2s`;
/** Transition for a tap opening or closing from the bar; changes height while staying opaque. */
export const RESIZE_TRANSITION = `height .42s ${SHEET_EASE}, border-radius .42s, opacity .12s linear`;
/** How long a tap close keeps the sheet's composer before fading to show the bar in its place. */
export const CLOSE_MS = 400;
export const CLOSE_FADE_MS = 120;
/** How long rows are revealed while a resize animates, and when a tap resize hands back to PANEL_TRANSITION. */
export const REVEAL_MS = 480;
export const RESIZE_SETTLE_MS = 460;

/** Movement under which a release is a tap, not a drag; the slop every pull check shares. */
export const TAP_SLOP = 8;
/** The least pull distance from the pill. */
export const DEFAULT_PULL_DISTANCE = 56;
/** The least pull distance from the input bar. */
export const BAR_PULL_DISTANCE = 24;
/** The speed at which a release counts as a pull however short. */
export const DEFAULT_PULL_VELOCITY = 0.5;

/** How close to the collapsed form or the top a release must land to snap there. */
export const CHAT_SNAP_ZONE = 120;
/** Finger speed at release, in pixels per millisecond, that makes a drag a flick. */
export const CHAT_FLICK_VELOCITY = 1;
/** Window at the end of a drag that counts toward its release speed. */
export const FLICK_WINDOW_MS = 100;
/** A finger held still this long before lifting has not flicked, however fast it got there. */
export const FLICK_HOLD_MS = 80;
/** A remembered sheet never rests shorter than this. */
export const SHEET_MIN_HEIGHT = 200;
/** How many move samples a drag keeps. */
export const KEPT_SAMPLES = 32;
/** The floor is the input bar's height plus this, the gap it rests above the screen's foot. */
export const FLOOR_GAP = 28;
/** The input bar's height when none is drawn to measure. */
export const FALLBACK_BAR = 62;
/** Where a pull from the pill starts, at most half the screen. */
export const PILL_START = 80;
/** Travel over which a row that has just fit fades in. */
export const ROW_REVEAL = 16;
/** The sheet's composer block while the sheet is not drawing one. */
export const CLOSED_COMPOSER_BLOCK = 98;
/** The half height never reaches closer than this to the top. */
const SHEET_TOP_MARGIN = 72;

export type Sample = { y: number; t: number };

/** How far the finger rose over how many milliseconds of the end of a drag; none once it had stopped. */
export function flickSpan(track: Sample[], time: number): { rise: number; run: number } {
  const last: Sample | undefined = track[track.length - 1];
  if (!last || time - last.t > FLICK_HOLD_MS) return { rise: 0, run: 0 };
  const end = last.t;
  const first = track.find((sample) => end - sample.t <= FLICK_WINDOW_MS);
  return first && end > first.t ? { rise: first.y - last.y, run: end - first.t } : { rise: 0, run: 0 };
}

/** Upward speed at release in pixels per millisecond; zero when the finger had stopped. */
export function releaseVelocity(track: Sample[], time: number): number {
  const { rise, run } = flickSpan(track, time);
  return run > 0 ? rise / run : 0;
}

/** A remembered height held between the shortest usable sheet and the full screen. */
export function clampSheetHeight(rounded: number, full: number, half: number): number {
  return Math.min(full, Math.max(rounded, Math.min(SHEET_MIN_HEIGHT, half)));
}

/** The open sheet's resting height: the share of the screen it was left at, else the default. */
export function restingHeight(share: number | undefined, full: number, half: number): number {
  if (!share) return half;
  return clampSheetHeight(Math.round(share * full), full, half);
}

/** The full height and default half height of the sheet for a viewport height. */
export function sheetBounds(viewport: number): { full: number; half: number } {
  const half = Math.min(Math.max(SHEET_MIN_HEIGHT, viewport - SHEET_TOP_MARGIN), Math.max(SHEET_MIN_HEIGHT, Math.round(viewport * 0.6)));
  return { full: viewport, half };
}

/** Ask Alpha's form when pressed and the geometry of the pull. */
export type ChatDrag = {
  open: boolean;
  /** The height the finger's travel is added to. */
  start: number;
  /** The height the sheet is drawn at, 0 while the bar is pulled down. */
  height: number;
  full: number;
  half: number;
  floor: number;
  /** The finger's travel downward since the press. */
  delta: number;
  moved: boolean;
};

/** The drag's geometry at the press, from Ask Alpha open (at `shown`), on the bar, or on the pill. */
export function pressDrag(form: "open" | "bar" | "pill", shown: number, floor: number, viewport: number): ChatDrag {
  const { full, half } = sheetBounds(viewport);
  const start = form === "open" ? shown : Math.min(form === "bar" ? floor : PILL_START, half);
  return { open: form === "open", start, height: form === "open" ? shown : 0, full, half, floor, delta: 0, moved: false };
}

/** Whether the finger is past the slop, and the height it puts the sheet at. */
export function moveDrag(d: ChatDrag, delta: number): boolean {
  if (!d.moved && Math.abs(delta) < TAP_SLOP) return false;
  d.moved = true;
  d.delta = delta;
  d.height = !d.open && delta > 0 ? 0 : clamp01((d.start - delta) / Math.max(1, d.full)) * d.full;
  return true;
}

/** Style when pulling the resting bar down to dismiss it to the pill: follows the finger downward and fades out. */
export function barDismissPaint(d: ChatDrag): { translateY: number; opacity: number } | undefined {
  if (d.open || d.height > 0 || d.delta <= 0) return undefined;
  return { translateY: d.delta, opacity: 1 - clamp01(Math.abs(d.delta) / Math.max(80, d.half)) };
}

/** The sheet never paints shorter than its composer, which stays where the bar rests. */
export function paintedHeight(d: ChatDrag): number {
  return d.height > 0 ? Math.max(d.height, d.floor) : 0;
}

/** How far an open sheet dragged toward its collapsed form has handed over to it, 0 to 1. */
export function collapseShare(d: ChatDrag): number {
  if (!d.open) return 0;
  const zone = Math.min(CHAT_SNAP_ZONE, (d.full - d.floor) / 3);
  return clamp01((d.floor + zone - d.height) / Math.max(1, zone));
}

/** Opacity of the bar or pill drawn under a sheet a finger holds: hidden while one rises from it, fading in as an open sheet is pulled onto it. */
export function dockOpacity(d: ChatDrag): number {
  if (!d.open) return d.height > 0 ? 0 : 1;
  return collapseShare(d);
}

/** How the sheet is drawn under the finger. */
export function dragPaint(d: ChatDrag): { height: number; opacity: number; radius: string } {
  return { height: paintedHeight(d), opacity: 1 - collapseShare(d), radius: d.height >= d.full ? "0px" : "30px 30px 0 0" };
}

/** A row above the pinned composer stays hidden until it fits, then fades in over ROW_REVEAL. */
export function rowReveal(room: number): number {
  return clamp01(room / ROW_REVEAL);
}

/**
 * How a drag that moved ended: `tap` when it came back within the slop and was not quick; else its direction (a flick's
 * aim, else its travel), whether it was a flick, whether it was quick enough to settle without a minimum pull, and how
 * far it went. A touch release can report a stale position, so the furthest observed point stands; the latest move counts
 * toward quickness once two real moves were seen and it went past the slop; and only a mouse's release is a sample of the
 * flick, which is the speed over the last 100 ms.
 */
export function releaseOf(start: Sample, track: Sample[], lifted: Sample, touch: boolean): { tap: boolean; direction: "up" | "down"; flick: boolean; quick: boolean; travel: number; y: number } {
  const last = track[track.length - 1] ?? lifted;
  const previous = track.length > 1 ? track[track.length - 2] : undefined;
  const useLast = touch && Math.abs(start.y - last.y) > Math.abs(start.y - lifted.y);
  const end = useLast ? last : lifted;
  const rise = start.y - end.y;
  const velocity = rise / Math.max(1, end.t - start.t);
  const recentRise = previous ? previous.y - last.y : 0;
  const recent = previous && previous.t > start.t && Math.abs(recentRise) >= TAP_SLOP ? recentRise / Math.max(1, last.t - previous.t) : velocity;
  const quick = Math.max(Math.abs(velocity), Math.abs(recent)) >= DEFAULT_PULL_VELOCITY;
  const flickTrack = touch ? track : [...track, lifted];
  const speed = releaseVelocity(flickTrack, lifted.t);
  const flick = Math.abs(speed) >= CHAT_FLICK_VELOCITY;
  const travel = Math.abs(rise);
  return { tap: travel < TAP_SLOP && !quick, direction: (flick ? speed > 0 : rise > 0) ? "up" : "down", flick, quick, travel, y: end.y };
}

/** Cubic-bezier control points for `SHEET_EASE`. */
const OVERLAY_EASE = [0.22, 1, 0.36, 1] as const;

const bezier = (u: number, a: number, b: number) => 3 * (1 - u) * (1 - u) * u * a + 3 * (1 - u) * u * u * b + u * u * u;

/**
 * The share of a SHEET_EASE move's time at which it has covered `progress` of its way, so a row can be shown at the
 * moment the sheet's height lets it fit during a resize.
 */
export function easedTimeAt(progress: number): number {
  const [x1, y1, x2, y2] = OVERLAY_EASE;
  const goal = clamp01(progress);
  if (goal === 0 || goal === 1) return goal;
  let [low, high] = [0, 1];
  for (let step = 0; step < 24; step++) {
    const middle = (low + high) / 2;
    if (bezier(middle, y1, y2) < goal) low = middle;
    else high = middle;
  }
  return clamp01(bezier((low + high) / 2, x1, x2));
}

/**
 * The header's opacity keyframes while the sheet's height eases from `from` to `to` over a SHEET_EASE move: hidden until
 * the sheet has `fit` of height for it, then shown over the next ROW_REVEAL. Their offsets are already
 * times on that curve, so the animation that plays them runs linearly.
 */
export function revealFrames(from: number, to: number, fit: number): Keyframe[] {
  const [low, high] = [Math.min(from, to), Math.max(from, to)];
  const heights = [from, fit, fit + ROW_REVEAL, to].filter((height) => low <= height && height <= high);
  const at = (height: number) => (to === from ? 0 : easedTimeAt((height - from) / (to - from)));
  return heights.map((height) => ({ offset: at(height), opacity: rowReveal(height - fit), easing: "linear" })).toSorted((a, b) => a.offset - b.offset);
}
