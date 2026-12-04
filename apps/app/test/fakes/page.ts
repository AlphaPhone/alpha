import { declared } from "./page-first.ts";
import type { PhotoLook } from "../../src/platform/photoCanvas.vibe";
import { developedRecording } from "./notes.ts";
import { plugIn, pressButton } from "./phone.ts";
import type { EditPicture, PhotoEdit } from "./photos.ts";
import { plugins } from "./plugins.ts";
import { servedUnder } from "./routes.ts";
import { scene } from "./scene.ts";
import { alphaChannels } from "./settings.ts";
import { developTelephony } from "./telephony.ts";

/** `picture` as the phone's editor makes it, by the same drawing Alpha's own editor uses; `picture` itself where nothing is asked. */
async function edited(picture: EditPicture, { rotation = 0, filter = "none", cropRect }: PhotoEdit): Promise<EditPicture> {
  if (rotation === 0 && filter === "none" && cropRect === undefined) return picture;
  const { photoLooks, renderBrowserPhoto } = await import("../../src/platform/photoCanvas.vibe");
  const look = Object.keys(photoLooks).find((name): name is PhotoLook => name === filter);
  if (look === undefined) throw new Error("Unknown photo filter");
  const { file, width, height } = await renderBrowserPhoto(await (await fetch(picture.image)).blob(), { turns: rotation / 90, look, ...(cropRect === undefined ? {} : { crop: cropRect }) });
  const bytes = Array.from(new Uint8Array(await file.arrayBuffer()), (byte) => String.fromCharCode(byte)).join("");
  return { image: `data:${file.type};base64,${btoa(bytes)}`, width, height };
}

const base = scene();
const now = Date.now();
base.files.drawsPages = true;
base.files.now = now;
base.files.stored.forEach((one, at) => { one.modified = now - at * 26 * 3_600_000; });
base.photos.access = { scope: "full", images: "full", videos: "full" };
base.notes.audio.set(developedRecording.audioId, { noteId: developedRecording.noteId, durationMs: developedRecording.durationMs });
base.settings.channels = alphaChannels;
/** Android's one CAMERA grant, which Alpha's facts and its access prompts read as Camera does. */
const cameraGrant: PropertyDescriptor = { get: () => base.camera.permission, set: (grant: typeof base.camera.permission) => { base.camera.permission = grant; }, enumerable: true };
Object.defineProperty(base.settings.permissionStates, "camera", cameraGrant);
Object.defineProperty(base.settings.hostFacts.permissions, "Camera", {
  get: () => base.camera.permission === "granted", set: (granted: boolean) => { base.camera.permission = granted ? "granted" : "denied"; }, enumerable: true,
});
base.calendar.rowIds = true;
base.calendar.withoutDeletions = true;
base.photos.catalogPages = true;
base.photos.drawsEdit = edited;
base.files.numbersBeforeExtension = true;
base.files.tellsOwnWrites = true;
const world = { ...base, phone: true, image: true, telephony: { ...developTelephony(now), holdMmsSubmission: true } };
Object.defineProperty(world, "now", { get: () => Date.now(), set: () => {}, enumerable: true, configurable: true });
/** The capture's hold on the fake phone (`test/capture/`): it shapes the world before the phone plugs in, then reaches it and the phone's buttons. */
const capture = globalThis as { alphaCapturePrepare?: (phone: typeof world) => void; alphaCapture?: { world: typeof world; pressButton: typeof pressButton } };
capture.alphaCapturePrepare?.(world);
capture.alphaCapture = { world, pressButton };
plugIn(plugins(world, { agent: servedUnder("/agent"), cloud: servedUnder("/cloud") }));
declared((globalThis as unknown as { Capacitor: { PluginHeaders: Parameters<typeof declared>[0] } }).Capacitor.PluginHeaders);
