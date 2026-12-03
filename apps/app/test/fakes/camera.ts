// spec/app/camera/index.md, "Story: Open the camera"; spec/app/camera/index.md, "Story: Take photos and videos"
import type { CameraGrant, CameraPlugin, CameraPreviewOptions, CameraPreviewResult, CameraSettings, PhotoCaptureOptions } from "@elizaos/os-bridges";
import { boardingPass } from "./img/boarding-pass.ts";
import { plugin, rejection, type Faked } from "./phone.ts";

/** The camera reported by Android, with the native preview and camera output independently observable. */
export interface CameraScene {
  permission: CameraGrant;
  microphone: CameraGrant;
  preview: CameraPreviewOptions | undefined;
  startGate: Promise<unknown>;
  recordingGate?: Promise<void>;
  photoGate?: Promise<void>;
  flashGate?: Promise<void>;
  refuseMode?: boolean;
  galleryVolume?: string;
  volumeShutter: boolean;
  readonly photos: PhotoCaptureOptions[];
  readonly modes: string[];
  /** Each flash setting Camera wrote, in order. */
  readonly flashes: string[];
  readonly focus: Array<{ x: number; y: number }>;
  readonly savedVideos: string[];
}

export const cameraScene = (): CameraScene => ({
  permission: "granted", microphone: "granted", preview: undefined, startGate: Promise.resolve(), volumeShutter: false, photos: [], modes: [], flashes: [], focus: [], savedVideos: [],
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

export function elizaCamera(world: CameraScene): Faked {
  const settings: CameraSettings = {
    flash: "off", zoom: 1, focusMode: "auto", exposureMode: "auto", exposureCompensation: 0, whiteBalance: "auto",
  };
  const permission = () => Promise.resolve({ camera: world.permission });
  const permissions = () => Promise.resolve({ camera: world.permission, microphone: world.microphone, photos: "granted" as const });
  const preview = (options: CameraPreviewOptions): CameraPreviewResult => ({
    width: 1280, height: 720, captureSize: { width: 3000, height: 4000 }, deviceId: options.direction ?? "back", minZoom: 1,
    maxZoom: options.direction === "front" ? 1 : 5, zoom: 1, hasFlash: options.direction !== "front", flash: "off",
  });
  let recording = false;
  return plugin<CameraPlugin>((_emit, onUnplug) => {
    onUnplug?.(() => { nativeLayer(false); });
    return {
    checkCameraPermission: permission,
    requestCameraPermission: permission,
    checkPermissions: permissions,
    requestPermissions: permissions,
    getDevices: () => Promise.resolve({
      devices: (["back", "front"] as const).map((direction) => ({
        deviceId: direction, direction, label: direction, hasZoom: direction === "back", hasFlash: direction === "back",
        maxZoom: direction === "back" ? 5 : 1, supportedResolutions: [{ width: 1280, height: 720 }],
        supportedFrameRates: [30], supportedCaptureAspectRatios: ["4:3", "16:9"],
      })),
    }),
    async startPreview(options) {
      if (world.permission !== "granted") throw rejection("Camera off", "CAMERA_PERMISSION_DENIED");
      await world.startGate;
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
        thumbnail: boardingPass, format: "jpeg", width: 1280, height: 720,
        /** As ElizaCamera answers: the item's URI in MediaStore.Images.Media.EXTERNAL_CONTENT_URI, and its library ID on its own volume. */
        path: `content://media/external/images/media/${row}`, libraryId: id,
      });
    },
    async startRecording() {
      if (world.preview === undefined) throw rejection("No live view", "PREVIEW_STOPPED");
      recording = true;
      await world.recordingGate;
    },
    stopRecording: () => {
      recording = false;
      const path = `content://media/external/video/media/${world.savedVideos.length + 1}`;
      world.savedVideos.push(path);
      return Promise.resolve({ path, duration: 1, width: 1280, height: 720, fileSize: 10_000, mimeType: "video/mp4" });
    },
    getRecordingState: () => Promise.resolve({ isRecording: recording, duration: recording ? 1 : 0, fileSize: recording ? 10_000 : 0 }),
    getSettings: () => Promise.resolve({ settings }),
    async setSettings({ settings: update }) {
      if (update.flash !== undefined && world.flashGate !== undefined) await world.flashGate;
      Object.assign(settings, update);
      if (update.flash !== undefined) world.flashes.push(update.flash);
    },
    setZoom: ({ zoom }) => {
      settings.zoom = zoom;
      return Promise.resolve();
    },
    setFocusPoint: (point) => {
      world.focus.push(point);
      return Promise.resolve();
    },
    setExposurePoint: () => Promise.resolve(),
    removeAllListeners: () => Promise.resolve(),
  };
  });
}
