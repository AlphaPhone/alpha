// spec/app/camera/index.md, "Story: Open the camera"; spec/app/camera/index.md, "Story: Take photos and videos"
import type { CameraDevice, CameraErrorEvent, CameraGrant, CameraPlugin, CameraPreviewOptions, CameraPreviewResult, CameraSettings, PhotoCaptureOptions, VideoRecordingState } from "@elizaos/os-bridges";
import { boardingPass } from "./img/boarding-pass.ts";
import { plugin, rejection, type Emit, type Faked } from "./phone.ts";
import { savedVideo, type PhotosScene } from "./photos.ts";

/** What ElizaCamera tells the page's listeners: a preview it lost, and a recording's size and end. */
type CameraEvents = { error: CameraErrorEvent; recordingState: VideoRecordingState };

/** The camera reported by Android, with the native preview and camera output independently observable. */
export interface CameraScene {
  permission: CameraGrant;
  microphone: CameraGrant;
  directions?: readonly CameraDevice["direction"][];
  inventoryUnavailable?: boolean;
  preview: CameraPreviewOptions | undefined;
  startGate: Promise<unknown>;
  recordingGate?: Promise<void>;
  photoGate?: Promise<void>;
  flashGate?: () => Promise<void>;
  zoomGate?: Promise<void>;
  focusGate?: Promise<void>;
  startZoom?: number;
  refuseMode?: boolean;
  galleryVolume?: string;
  volumeShutter: boolean;
  readonly photos: PhotoCaptureOptions[];
  readonly modes: string[];
  /** Each flash setting Camera wrote, in order. */
  readonly flashes: string[];
  readonly zooms: Array<{ direction: CameraPreviewOptions["direction"]; zoom: number }>;
  readonly focus: Array<{ x: number; y: number }>;
  readonly savedVideos: string[];
  /** What Android's camera prompt answers when Camera asks; unset, it answers the permission as it stands. */
  answer?: CameraGrant;
  /** The bytes of the video a stop saves; 0 is a recording that holds nothing. */
  videoBytes?: number;
  /** When set, a stop waits for it before the phone answers. */
  stopGate?: Promise<void>;
  /** When set, Android's camera prompt stays open until it settles. */
  promptGate?: Promise<void>;
  /** The Android microphone prompt and the result it delivers separately from current grants. */
  microphonePrompt?: () => Promise<CameraGrant>;
  /** When set, a photo waits for it before the phone answers. */
  captureGate?: Promise<void>;
  /** The saved photo's thumbnail, a JPEG's base64, in place of the boarding pass. */
  thumbnail?: string;
  /** Tells the page's listeners an event of ElizaCamera, once it plugged in. */
  emit?: Emit<CameraEvents>;
}

export const cameraScene = (): CameraScene => ({
  permission: "granted", microphone: "granted", preview: undefined, startGate: Promise.resolve(), volumeShutter: false, photos: [], modes: [], flashes: [], zooms: [], focus: [], savedVideos: [],
});

/** The native key interceptor records the latest setting sent by Camera. */
export function cameraKeys(world: CameraScene) {
  return {
    setVolumeShutter({ enabled }: { enabled: boolean }) {
      world.volumeShutter = enabled;
      return Promise.resolve();
    },
  };
}

/**
 * Android draws CameraX's preview in a layer behind the transparent WebView. A page has no such layer, so the fake
 * stands one in behind the page while a preview runs: black, as the preview is before its first frame.
 */
function nativeLayer(shown: boolean) {
  if (typeof document === "undefined") return;
  const id = "alpha-fake-native-preview";
  const layer = document.getElementById(id);
  if (!shown) { layer?.remove(); return; }
  if (layer) return;
  const behind = document.createElement("div");
  behind.id = id;
  behind.setAttribute("aria-hidden", "true");
  behind.style.cssText = "position:fixed;inset:0;z-index:-1;pointer-events:none;background:#000";
  document.body.prepend(behind);
}

/** ElizaCamera over `world`; a recording it saves lands in `library` too, as MediaStore holds it for Photos. */
export function elizaCamera(world: CameraScene, library?: PhotosScene): Faked {
  const settings: CameraSettings = {
    flash: "off", zoom: 1, focusMode: "auto", exposureMode: "auto", exposureCompensation: 0, whiteBalance: "auto",
  };
  const permission = () => Promise.resolve({ camera: world.permission });
  const permissions = () => Promise.resolve({ camera: world.permission, microphone: world.microphone, photos: "granted" as const });
  const preview = (options: CameraPreviewOptions): CameraPreviewResult => ({
    width: 1280, height: 720, captureSize: { width: 3000, height: 4000 }, deviceId: options.direction ?? "back", minZoom: 1,
    maxZoom: options.direction === "front" ? 1 : 5, zoom: settings.zoom, hasFlash: options.direction !== "front", flash: "off",
  });
  let recording = false;
  return plugin<CameraPlugin, CameraEvents>((emit, onUnplug) => {
    world.emit = emit;
    onUnplug?.(() => { nativeLayer(false); });
    return {
    checkCameraPermission: permission,
    requestCameraPermission: async () => {
      if (world.promptGate !== undefined) await world.promptGate;
      if (world.answer !== undefined) world.permission = world.answer;
      return permission();
    },
    checkPermissions: permissions,
    requestPermissions: async () => {
      const microphone = world.microphonePrompt === undefined ? world.microphone : await world.microphonePrompt();
      return { ...await permissions(), microphone };
    },
    getDevices: () => world.inventoryUnavailable ? Promise.reject(rejection("Camera list unavailable", "DEVICE_ENUM_ERROR")) : Promise.resolve({
      devices: (world.directions ?? (["back", "front"] as const)).map((direction) => ({
        deviceId: direction, direction, label: direction, hasZoom: direction === "back", hasFlash: direction === "back",
        maxZoom: direction === "back" ? 5 : 1, supportedResolutions: [{ width: 1280, height: 720 }],
        supportedFrameRates: [30], supportedCaptureAspectRatios: ["4:3", "16:9"],
      })),
    }),
    async startPreview(options) {
      if (world.permission !== "granted") throw rejection("Camera off", "CAMERA_PERMISSION_DENIED");
      if (options.direction !== undefined && world.directions?.includes(options.direction) === false) {
        throw rejection("No camera in that direction", "CAMERA_START_FAILED");
      }
      await world.startGate;
      settings.zoom = world.startZoom ?? settings.zoom;
      if (options.direction === "front" && settings.zoom !== 1) throw rejection("Zoom unsupported on the front lens", "CAMERA_START_FAILED");
      world.preview = options;
      nativeLayer(true);
      return preview(options);
    },
    stopPreview: () => {
      world.preview = undefined;
      nativeLayer(false);
      return Promise.resolve();
    },
    switchCamera: (options) => {
      world.preview = options;
      return Promise.resolve(preview(options));
    },
    setCaptureMode: ({ mode }) => {
      if (world.refuseMode) return Promise.reject(rejection("Mode unavailable", "CAPTURE_MODE_ERROR"));
      world.modes.push(mode);
      return Promise.resolve();
    },
    capturePhoto: async (options = {}) => {
      if (world.captureGate !== undefined) await world.captureGate;
      if (world.preview === undefined) return Promise.reject(rejection("No live view", "PREVIEW_STOPPED"));
      if (options.thumbnailOnly && (!options.saveToGallery || options.quality !== undefined || options.width !== undefined || options.height !== undefined)) {
        return Promise.reject(rejection("Incompatible thumbnail options", "INVALID_OPTIONS"));
      }
      world.photos.push(options);
      await world.photoGate;
      if (!options.saveToGallery) return Promise.resolve({ base64: boardingPass, format: "jpeg", width: options.width ?? 3000, height: options.height ?? 4000 });
      const row = world.photos.length;
      const id = world.galleryVolume === undefined ? `image-${row}` : `m:${world.galleryVolume}:i:${row}`;
      return Promise.resolve({
        thumbnail: world.thumbnail ?? boardingPass, format: "jpeg", width: 1280, height: 720,
        /** As ElizaCamera answers: the item's URI in MediaStore.Images.Media.EXTERNAL_CONTENT_URI, and its library ID on its own volume. */
        path: `content://media/external/images/media/${row}`, libraryId: id,
      });
    },
    async startRecording() {
      if (world.preview === undefined) throw rejection("No live view", "PREVIEW_STOPPED");
      recording = true;
      await world.recordingGate;
    },
    async stopRecording() {
      await world.stopGate;
      recording = false;
      const path = `content://media/external/video/media/${world.savedVideos.length + 1}`;
      const fileSize = world.videoBytes ?? 10_000;
      if (fileSize > 0) world.savedVideos.push(path);
      if (fileSize > 0 && library !== undefined) savedVideo(library, world.savedVideos.length, fileSize);
      return { path, duration: fileSize > 0 ? 1 : 0, width: 1280, height: 720, fileSize, mimeType: "video/mp4" };
    },
    getRecordingState: () => Promise.resolve({ isRecording: recording, duration: recording ? 1 : 0, fileSize: recording ? 10_000 : 0 }),
    getSettings: () => Promise.resolve({ settings }),
    async setSettings({ settings: update }) {
      if (update.flash !== undefined && world.flashGate !== undefined) await world.flashGate();
      Object.assign(settings, update);
      if (update.flash !== undefined) world.flashes.push(update.flash);
    },
    async setZoom({ zoom }) {
      const active = world.preview;
      if (active === undefined) throw rejection("No live view", "PREVIEW_STOPPED");
      world.zooms.push({ direction: active.direction, zoom });
      await world.zoomGate;
      if (world.preview !== active) throw rejection("Preview changed", "CAMERA_INACTIVE");
      settings.zoom = zoom;
    },
    setFocusPoint: (point) => {
      world.focus.push(point);
      return world.focusGate ?? Promise.resolve();
    },
    setExposurePoint: () => Promise.resolve(),
    removeAllListeners: () => Promise.resolve(),
  };
  });
}
