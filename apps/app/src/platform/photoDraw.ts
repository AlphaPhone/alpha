// spec/app/photos/viewer.md, "Story: Edit a photo or trim a video"
import type { CropRect } from "@elizaos/os-bridges";

export const photoLooks = {
  none: "none", vivid: "saturate(1.55) contrast(1.08)", warm: "sepia(.3) saturate(1.35) hue-rotate(-8deg)",
  cool: "saturate(1.1) hue-rotate(14deg) brightness(1.03)", mono: "grayscale(1) contrast(1.05)",
  fade: "contrast(.78) brightness(1.12) saturate(.75)", noir: "grayscale(1) contrast(1.55) brightness(.88)",
} as const;

export type PhotoLook = keyof typeof photoLooks;
export type PhotoTransform = { readonly turns: number; readonly look: PhotoLook; readonly crop?: CropRect; readonly whiteBackground?: boolean };
export interface BrowserEditFrame {
  readonly file: Blob;
  readonly width: number;
  readonly height: number;
  readonly thumbnail: string;
  readonly duration?: number;
}

/** What the photo worker is asked: an edit of its photo drawn and encoded, or the photo's small picture. */
export type PhotoJob = { readonly id: number; readonly file: Blob } & ({ readonly kind: "edit"; readonly edit: PhotoTransform } | { readonly kind: "thumbnail" });
/** The photo worker's answer to the job of the same `id`. */
export type PhotoAnswer = { readonly id: number } & ({ readonly kind: "edit"; readonly frame: BrowserEditFrame } | { readonly kind: "thumbnail"; readonly thumbnail: string } | { readonly kind: "failed"; readonly why: string });

const photoEdge = 2048;
const thumbEdge = 240;
export const photoPixels = 32_000_000;

type RGB = [number, number, number];
type ColorTransform = (r: number, g: number, b: number) => RGB;

function colorTransform(kind: string, n: number): ColorTransform | undefined {
  if (kind === "brightness") return (r, g, b) => [r * n, g * n, b * n];
  if (kind === "contrast") return (r, g, b) => [r * n + 127.5 * (1 - n), g * n + 127.5 * (1 - n), b * n + 127.5 * (1 - n)];
  if (kind === "saturate" || kind === "grayscale") {
    const s = kind === "grayscale" ? 1 - n : n;
    return (r, g, b) => { const l = .2126 * r + .7152 * g + .0722 * b; return [l + (r - l) * s, l + (g - l) * s, l + (b - l) * s]; };
  }
  if (kind === "sepia") return (r, g, b) => [r * (1 - n) + n * (.393 * r + .769 * g + .189 * b), g * (1 - n) + n * (.349 * r + .686 * g + .168 * b), b * (1 - n) + n * (.272 * r + .534 * g + .131 * b)];
  if (kind === "hue-rotate") {
    const c = Math.cos(n * Math.PI / 180), s = Math.sin(n * Math.PI / 180);
    return (r, g, b) => [
      (.213 + .787 * c - .213 * s) * r + (.715 - .715 * c - .715 * s) * g + (.072 - .072 * c + .928 * s) * b,
      (.213 - .213 * c + .143 * s) * r + (.715 + .285 * c + .140 * s) * g + (.072 - .072 * c - .283 * s) * b,
      (.213 - .213 * c - .787 * s) * r + (.715 - .715 * c + .715 * s) * g + (.072 + .928 * c + .072 * s) * b,
    ];
  }
  return undefined;
}

type Surface =
  | { readonly canvas: OffscreenCanvas; readonly drawer: OffscreenCanvasRenderingContext2D }
  | { readonly canvas: HTMLCanvasElement; readonly drawer: CanvasRenderingContext2D };

function repaint({ drawer, canvas }: Surface, look: PhotoLook) {
  if (look === "none") return;
  const steps = [...photoLooks[look].matchAll(/([a-z-]+)\(([-.\d]+)/g)].flatMap((match) => {
    const transform = colorTransform(match[1] ?? "", Number(match[2]));
    return transform ? [transform] : [];
  });
  const image = drawer.getImageData(0, 0, canvas.width, canvas.height);
  const data = image.data;
  for (const change of steps) {
    for (let at = 0; at < data.length; at += 4) {
      const [r, g, b] = change(data[at] ?? 0, data[at + 1] ?? 0, data[at + 2] ?? 0);
      data[at] = r;
      data[at + 1] = g;
      data[at + 2] = b;
    }
  }
  drawer.putImageData(image, 0, 0);
}

/** A canvas of `width` by `height` within `edge`: off the page wherever the platform has one, as a worker always does. */
function canvasAt(width: number, height: number, edge: number): Surface {
  const scale = Math.min(1, edge / Math.max(width, height));
  const wide = Math.max(1, Math.round(width * scale));
  const high = Math.max(1, Math.round(height * scale));
  if (typeof OffscreenCanvas === "undefined") {
    const canvas = Object.assign(document.createElement("canvas"), { width: wide, height: high });
    const drawer = canvas.getContext("2d");
    if (drawer === null) throw new Error("Photo editing is unavailable.");
    return { canvas, drawer };
  }
  const canvas = new OffscreenCanvas(wide, high);
  const drawer = canvas.getContext("2d");
  if (drawer === null) throw new Error("Photo editing is unavailable.");
  return { canvas, drawer };
}

function encoded({ canvas }: Surface, quality: number): Promise<Blob> {
  if ("convertToBlob" in canvas) return canvas.convertToBlob({ type: "image/jpeg", quality });
  return new Promise((resolve, reject) => canvas.toBlob((output) => output === null ? reject(new Error("The photo could not be encoded.")) : resolve(output), "image/jpeg", quality));
}

function dataUrl(file: Blob): Promise<string> {
  return new Promise((resolve, reject) => {
    const reader = new FileReader();
    reader.onload = () => typeof reader.result === "string" ? resolve(reader.result) : reject(new Error("The picture could not be read."));
    reader.onerror = () => reject(reader.error ?? new Error("The picture could not be read."));
    reader.readAsDataURL(file);
  });
}

/** `image`'s small picture, a JPEG data URL within the thumbnail edge. */
async function thumbnailOf(image: CanvasImageSource & { readonly width: number; readonly height: number }): Promise<string> {
  const thumb = canvasAt(image.width, image.height, thumbEdge);
  thumb.drawer.drawImage(image, 0, 0, thumb.canvas.width, thumb.canvas.height);
  return dataUrl(await encoded(thumb, .78));
}

function extract(crop: CropRect | undefined, width: number, height: number) {
  if (crop === undefined) return { x: 0, y: 0, width, height };
  if (![crop.x, crop.y, crop.width, crop.height].every(Number.isFinite) || crop.x < 0 || crop.y < 0 || crop.width <= 0 || crop.height <= 0 || crop.x + crop.width > 1.000000001 || crop.y + crop.height > 1.000000001) throw new Error("Choose a crop within the photo.");
  const left = Math.min(width - 1, Math.round(crop.x * width));
  const top = Math.min(height - 1, Math.round(crop.y * height));
  const right = Math.min(width, Math.max(left + 1, Math.round((crop.x + crop.width) * width)));
  const bottom = Math.min(height, Math.max(top + 1, Math.round((crop.y + crop.height) * height)));
  return { x: left, y: top, width: right - left, height: bottom - top };
}

/** `picture` with `edit` drawn, encoded as the JPEG Save keeps, with its small picture. */
async function drawPhoto(picture: ImageBitmap, edit: PhotoTransform): Promise<BrowserEditFrame> {
  const { width, height } = picture;
  if (width < 1 || height < 1 || width * height > photoPixels) throw new Error("This photo is too large to edit.");
  const rotated = edit.turns % 2 !== 0;
  const wide = rotated ? height : width, high = rotated ? width : height;
  const kept = extract(edit.crop, wide, high);
  const surface = canvasAt(kept.width, kept.height, photoEdge);
  const { canvas, drawer } = surface;
  if (edit.whiteBackground) {
    drawer.fillStyle = "white";
    drawer.fillRect(0, 0, canvas.width, canvas.height);
  }
  const filtered = typeof drawer.filter === "string";
  if (filtered) drawer.filter = photoLooks[edit.look];
  drawer.scale(canvas.width / kept.width, canvas.height / kept.height);
  drawer.translate(wide / 2 - kept.x, high / 2 - kept.y);
  drawer.rotate(edit.turns * Math.PI / 2);
  drawer.drawImage(picture, -width / 2, -height / 2);
  if (!filtered) repaint(surface, edit.look);
  const saved = await encoded(surface, .9);
  return { file: saved, width: canvas.width, height: canvas.height, thumbnail: await thumbnailOf(canvas) };
}

/** The one photo an editor works on, decoded once for all its edits, and again only after a decode that failed. */
export function keptPicture(file: Blob) {
  let picture: Promise<ImageBitmap> | undefined;
  return {
    decoded(): Promise<ImageBitmap> {
      if (picture !== undefined) return picture;
      const decoding = createImageBitmap(file);
      picture = decoding;
      decoding.catch(() => { if (picture === decoding) picture = undefined; });
      return decoding;
    },
    close(): void {
      const kept = picture;
      picture = undefined;
      kept?.then((one) => one.close(), () => undefined);
    },
  };
}

/** Does `job`, over the photo `kept` holds. */
export async function answered(job: PhotoJob, kept: ReturnType<typeof keptPicture>): Promise<PhotoAnswer> {
  try {
    const picture = await kept.decoded();
    return job.kind === "edit" ? { id: job.id, kind: "edit", frame: await drawPhoto(picture, job.edit) } : { id: job.id, kind: "thumbnail", thumbnail: await thumbnailOf(picture) };
  } catch (cause) {
    return { id: job.id, kind: "failed", why: cause instanceof Error ? cause.message : "The photo could not be drawn." };
  }
}

/** Whether `data`, from the photo worker, is one of its answers. */
export function isPhotoAnswer(data: unknown): data is PhotoAnswer {
  if (typeof data !== "object" || data === null || !("id" in data) || typeof data.id !== "number" || !("kind" in data)) return false;
  if (data.kind === "thumbnail") return "thumbnail" in data && typeof data.thumbnail === "string";
  if (data.kind === "failed") return "why" in data && typeof data.why === "string";
  return data.kind === "edit" && "frame" in data && typeof data.frame === "object" && data.frame !== null && "file" in data.frame && data.frame.file instanceof Blob
    && "width" in data.frame && typeof data.frame.width === "number" && "height" in data.frame && typeof data.frame.height === "number"
    && "thumbnail" in data.frame && typeof data.frame.thumbnail === "string";
}
