import fs from "node:fs";
import path from "node:path";
import type { Page } from "playwright";
import { alsoPending, textReview } from "../../fakes/text-review.ts";
import type { Scene } from "../../fakes/scene.ts";
import type { AreaFlows, Capture, Json, PhoneWorld } from "../flow.ts";
import { asLauncher } from "./shell.ts";

/** A button of the page by its whole name. */
const button = (page: Page, name: string) => page.getByRole("button", { name, exact: true }).first();

/** Camera opened from Home. */
async function openCamera({ open, page }: Capture) {
  page.setDefaultTimeout(60_000);
  await open("Camera");
  await page.getByRole("region", { name: "Camera" }).waitFor();
  await page.waitForTimeout(1500);
}

/** The Camera's viewfinder. */
const viewfinder = (page: Page) => page.getByRole("button", { name: "Viewfinder. Tap to focus or pinch to zoom" });

/** Two fingers on the viewfinder spread from `from` to `to` pixels apart, as a touchscreen sends them. */
async function pinch(page: Page, from: number, to: number) {
  const box = await viewfinder(page).boundingBox();
  if (box === null) throw new Error("The viewfinder is not drawn");
  const [x, y] = [box.x + box.width / 2, box.y + box.height / 2];
  const fingers = (apart: number) => [{ x: x - apart / 2, y, id: 0 }, { x: x + apart / 2, y, id: 1 }];
  const touch = await page.context().newCDPSession(page);
  await touch.send("Input.dispatchTouchEvent", { type: "touchStart", touchPoints: fingers(from) });
  for (let step = 1; step <= 8; step += 1) await touch.send("Input.dispatchTouchEvent", { type: "touchMove", touchPoints: fingers(from + (to - from) * step / 8) });
  await touch.send("Input.dispatchTouchEvent", { type: "touchEnd", touchPoints: [] });
  await touch.detach();
}

/** Video mode, with a recording running. */
async function recordVideo(page: Page) {
  await page.getByRole("radio", { name: "Video mode", exact: true }).click();
  await button(page, "Start recording").click();
  await button(page, "Stop recording").waitFor();
}

/** The fake phone loses the live view, as CameraX does when the camera is taken away: a photo or recording asked then fails. */
function previewGone(world: PhoneWorld) {
  world.camera.preview = undefined;
}

/** ElizaCamera tells the page what `argument` names: `[event, data]`. */
function tell(world: PhoneWorld, argument: Json) {
  const [event, data] = argument as ["error" | "recordingState", never];
  world.camera.emit?.(event, data);
}

/**
 * The phone's library holds what ElizaCamera saves as its `n`th photo or video, as MediaStore does: `[kind, n, colour]`,
 * a picture of that colour, which a photo's own thumbnail shows too. A minute-long video where `seconds` says so.
 */
function kept(world: PhoneWorld, argument: Json) {
  const [kind, n, colour, seconds] = argument as ["image" | "video", number, string, number?];
  const canvas = document.createElement("canvas");
  canvas.width = 360;
  canvas.height = 480;
  const paint = canvas.getContext("2d");
  if (paint === null) throw new Error("The page draws no picture");
  paint.fillStyle = colour;
  paint.fillRect(0, 0, 360, 480);
  paint.fillStyle = "#fff";
  paint.beginPath();
  paint.arc(180, 200, 90, 0, 7);
  paint.fill();
  const image = canvas.toDataURL("image/jpeg");
  const name = `${kind === "video" ? "Clip" : "Photo"} ${String(n)}`;
  world.camera.galleryVolume = "external_primary";
  if (kind === "image") world.camera.thumbnail = image.slice(image.indexOf(",") + 1);
  world.photos.rows.unshift({
    id: `m:external_primary:${kind === "video" ? "v" : "i"}:${String(n)}`, name, owned: true, kind, image, date: Date.now(), width: 360, height: 480,
    size: kind === "video" ? 10_000 : image.length, revision: `rev-${kind}-${String(n)}`,
    ...(kind === "video" ? { duration: seconds ?? 5, path: `${location.origin}/_alpha_video_/clip.mp4` } : {}),
  });
}

/** The phone's video file, served where the phone's media server keeps it. */
async function servedClip(page: Page, file: "clip.webm" | "clip-minute.webm") {
  const clip = fs.readFileSync(path.resolve(import.meta.dirname, "../../fakes/img", file));
  await page.route(/_alpha_video_\/clip\.mp4/, (route) => route.fulfill({ status: 200, contentType: "video/webm", body: clip }));
}

/** Holds what `name` gates on the fake phone until `release` lets it go: its answers are late, as a slow phone's are. */
function held(world: PhoneWorld, name: Json) {
  const page = globalThis as unknown as { cameraRelease?: () => void };
  world.camera[name as "captureGate" | "promptGate" | "recordingGate" | "startGate"] = new Promise<void>((resolve) => { page.cameraRelease = resolve; });
}

/** The fake phone answers what `held` holds. */
function release() {
  (globalThis as unknown as { cameraRelease?: () => void }).cameraRelease?.();
}

/** The page is hidden or shown again, as Android's WebView tells it when the phone locks or another app covers Alpha, and back. */
export async function hidden(page: Page, now: boolean) {
  await page.evaluate((away) => {
    Object.defineProperty(document, "visibilityState", { configurable: true, get: () => (away ? "hidden" : "visible") });
    document.dispatchEvent(new Event("visibilitychange"));
  }, now);
  await page.waitForTimeout(1500);
}

/**
 * The computer's camera and microphone, a drawn picture and silence in place of Chromium's own fake device, which a loaded machine
 * cannot start. `answer` is what the browser answers when they are asked for: an error's name, or nothing for the picture.
 */
async function computerCamera(page: Page, answer?: string) {
  await page.evaluate((refused) => {
    const own = globalThis as unknown as { cameraAnswer?: string; cameraTurn?: number };
    own.cameraAnswer = refused;
    const canvas = document.createElement("canvas");
    canvas.width = 960;
    canvas.height = 720;
    const paint = canvas.getContext("2d");
    const draw = () => {
      if (paint === null) return;
      own.cameraTurn = (own.cameraTurn ?? 0) + 0.05;
      paint.fillStyle = "#0b6b3a";
      paint.fillRect(0, 0, 960, 720);
      paint.fillStyle = "#4ade80";
      paint.beginPath();
      paint.moveTo(480, 360);
      paint.arc(480, 360, 240, 0, own.cameraTurn % 6.28);
      paint.fill();
      document.documentElement.animate([], { duration: 40 }).onfinish = draw;
    };
    draw();
    const permissions = Object.getOwnPropertyDescriptors(Permissions.prototype);
    Object.defineProperty(Permissions.prototype, "query", { configurable: true, value(this: Permissions, wanted: PermissionDescriptor) {
      return (wanted.name as string) === "camera" && own.cameraAnswer !== undefined ? Promise.resolve({ state: "prompt" }) : permissions.query.value?.call(this, wanted);
    } });
    Object.defineProperty(MediaDevices.prototype, "getUserMedia", { configurable: true, value(wanted?: MediaStreamConstraints) {
      if (own.cameraAnswer !== undefined) return Promise.reject(new DOMException("Refused", own.cameraAnswer));
      const voice = () => {
        const sounding = new AudioContext();
        const hum = sounding.createOscillator();
        const heard = sounding.createMediaStreamDestination();
        hum.connect(heard);
        hum.start();
        return heard.stream.getAudioTracks();
      };
      const sound = wanted?.audio === undefined ? [] : voice();
      const picture = wanted?.video === undefined ? [] : canvas.captureStream(30).getVideoTracks();
      return Promise.resolve(new MediaStream([...picture, ...sound]));
    } });
  }, answer);
}

/** The computer's camera live: Retry starts it again where the browser was too slow to open it. */
async function live(page: Page) {
  const retry = button(page, "Retry");
  const ready = button(page, "Take photo").and(page.locator(":enabled"));
  for (let attempt = 0; attempt < 60; attempt += 1) {
    await page.waitForTimeout(3000);
    if (await ready.isVisible()) break;
    if (await retry.isVisible()) await retry.click();
  }
  if (!(await ready.isVisible())) {
    const told = await page.evaluate(() => navigator.mediaDevices.getUserMedia({ video: true }).then((opened) => {
      opened.getTracks().forEach((track) => { track.stop(); });
      return "the camera opens on its own";
    }, (cause: unknown) => String(cause)));
    throw new Error(`The browser's camera never opened: ${told}`);
  }
  await page.waitForTimeout(1000);
}

/** The computer's camera offers a light, as a phone's browser does; it lights as asked, or not at all once `refuses` is told. */
async function withLight(page: Page) {
  await page.evaluate(() => {
    const own = globalThis as unknown as { cameraLit?: boolean; cameraRefuses?: boolean; cameraGate?: Promise<void> };
    const track = MediaStreamTrack.prototype;
    const native = Object.getOwnPropertyDescriptors(track);
    Object.defineProperty(track, "getCapabilities", { value(this: MediaStreamTrack) { return { ...native.getCapabilities.value?.call(this), torch: true }; } });
    Object.defineProperty(track, "getSettings", { value(this: MediaStreamTrack) { return { ...native.getSettings.value?.call(this), torch: own.cameraLit === true }; } });
    Object.defineProperty(track, "applyConstraints", { async value(this: MediaStreamTrack, asked?: MediaTrackConstraints) {
      const light = asked?.advanced?.find((one) => "torch" in one) as { torch: boolean } | undefined;
      if (light === undefined) return native.applyConstraints.value?.call(this, asked);
      await own.cameraGate;
      if (own.cameraRefuses !== true) own.cameraLit = light.torch;
    } });
  });
}

/** The phone's camera answers the agent: the scene's review asks for a photo by `lens`, and the agent's reply offers it. */
function askedForPhoto(expiresIn = 3_600_000, lens: "back" | "front" = "back") {
  return (world: Scene) => {
    const review = textReview(world.notes.owner, "camera-shot", { type: "camera_capture_photo", lens });
    review.cameraLibraryId = true;
    review.proposal.expiresAt = new Date(Date.now() + expiresIn).toISOString();
    world.telephony.textReview = review;
    world.ask.nextReplyChunks = ["Review the photo on your phone before I take it."];
    world.ask.nextActions = () => [{ action: "PROPOSE_DEVICE_ACTION", data: { proposalId: "camera-shot", state: "pending", executed: false, approvalRequired: true, awaitingUserInput: true } }];
  };
}

/** Alpha asked for a photo, from the conversation, and its request shown. */
async function askForPhoto(page: Page) {
  const box = page.getByRole("textbox", { name: "Message Alpha" });
  if (!(await box.isVisible())) await button(page, "Type").click();
  await box.fill("Take a photo of my boarding pass");
  await button(page, "Send").click();
  await page.getByText("Review the photo on your phone before I take it.").first().waitFor({ timeout: 60_000 });
  await page.waitForTimeout(2500);
}

/** The conversation's Approve of the agent's request. */
const approve = (page: Page) => page.getByRole("button", { name: "Approve" }).filter({ visible: true }).last().click();

/** The Camera request's own control. */
const request = (page: Page, name: "Take photo" | "Decline") => page.getByRole("region", { name: "Camera request" }).getByRole("button", { name, exact: true });

/** The conversation opened over whatever is showing. */
async function conversation(page: Page) {
  const open = button(page, "Open conversation");
  if (await open.isVisible()) await open.click();
  await page.waitForTimeout(1500);
}

export const camera: AreaFlows = {
  area: "camera",
  flows: [
    {
      id: "frame",
      title: "Open the camera and frame the shot",
      stories: ['spec/app/camera/index.md, "Story: Open the camera"', 'spec/app/camera/index.md, "Story: Frame the shot"'],
      async run(capture) {
        const { page, shot } = capture;
        await openCamera(capture);
        await page.getByRole("radio", { name: "Photo mode", exact: true, checked: true }).waitFor();
        await shot("the viewfinder in Photo mode");
        await page.getByRole("radio", { name: "Zoom 2x", exact: true }).click();
        await page.getByRole("radio", { name: "Zoom 2x", exact: true, checked: true }).waitFor();
        await shot("zoomed to 2x");
        await pinch(page, 120, 180);
        await page.getByRole("radio", { name: "Zoom 2x", exact: true, disabled: false }).waitFor();
        await shot("pinched out between the chips");
        for (const label of ["Flash auto", "Flash on"]) {
          await page.getByRole("radio", { name: label, exact: true }).click();
          await page.getByRole("radio", { name: label, exact: true, checked: true }).waitFor();
          await shot(label);
        }
        await viewfinder(page).click({ position: { x: 120, y: 260 } });
        await page.getByRole("status", { name: "Camera focus applied", exact: true }).waitFor();
        await shot("tapped to focus");
        await page.getByRole("radio", { name: "Video mode", exact: true }).click();
        await shot("Video mode with its light");
        await page.getByRole("radio", { name: "Light on", exact: true }).click();
        await page.getByRole("radio", { name: "Light on", exact: true, checked: true }).waitFor();
        await shot("the torch on");
        await page.getByRole("radio", { name: "Photo mode", exact: true }).click();
        await button(page, "Switch to front camera").click();
        await button(page, "Switch to back camera").waitFor();
        await page.getByText("Front camera has no flash", { exact: true }).waitFor();
        await shot("the front lens: no flash, no zoom");
        await button(page, "Switch to back camera").click();
        await page.getByRole("radio", { name: "Flash off", exact: true, checked: true }).waitFor();
        await page.getByRole("radio", { name: "Zoom 1x", exact: true, checked: true }).waitFor();
        await shot("the back lens again: flash off, one time");
        await viewfinder(page).click({ position: { x: 90, y: 160 } });
        await viewfinder(page).click({ position: { x: 290, y: 360 } });
        await page.getByRole("status", { name: "Camera focus applied", exact: true }).waitFor();
        await shot("tapped twice: the focus at the newest tap");
        await recordVideo(page);
        await page.getByRole("radio", { name: "Zoom 5x", exact: true }).click();
        await page.getByRole("radio", { name: "Zoom 5x", exact: true, checked: true }).waitFor();
        await shot("zoomed to 5x while recording");
        await pinch(page, 180, 90);
        await page.getByRole("radio", { name: "Zoom 2x", exact: true, checked: true, disabled: false }).waitFor();
        await shot("pinched in while recording: no chip lit");
      },
    },
    {
      id: "launcher",
      title: "Camera where Alpha is the launcher: no Back drawn",
      stories: ['spec/app/camera/index.md, "Story: Open the camera"', 'spec/app/camera/index.md, "Story: Leave and come back"'],
      phone: asLauncher,
      async run(capture) {
        const { page, shot, press } = capture;
        await openCamera(capture);
        await shot("on the launcher: flip and flash, no Back");
        await press("back");
        await page.waitForTimeout(1000);
        await shot("Android's Back still leaves");
      },
    },
    {
      id: "light",
      title: "A browser camera's light, and pinch to zoom",
      device: "browser",
      stories: ['spec/app/camera/index.md, "Story: Frame the shot"'],
      async run(capture) {
        const { page, shot } = capture;
        await computerCamera(page);
        await withLight(page);
        await openCamera(capture);
        await live(page);
        await shot("a browser camera with a light, off");
        await page.evaluate(() => {
          const own = globalThis as unknown as { cameraGate?: Promise<void>; cameraRelease?: () => void };
          own.cameraGate = new Promise((resolve) => { own.cameraRelease = resolve; });
        });
        await page.getByRole("radio", { name: "Flash on", exact: true }).click();
        await page.getByRole("radio", { name: "Flash on", exact: true, disabled: true }).waitFor();
        await shot("the light asked: the control waits for the camera");
        await page.evaluate(release);
        await page.getByRole("radio", { name: "Flash on", exact: true, checked: true }).waitFor();
        await shot("the camera confirmed the light");
        await page.getByRole("radio", { name: "Video mode", exact: true }).click();
        await page.getByRole("radio", { name: "Light on", exact: true, checked: true }).waitFor();
        await shot("Video mode keeps the light on");
        await page.evaluate(() => { (globalThis as unknown as { cameraRefuses?: boolean }).cameraRefuses = true; });
        await page.getByRole("radio", { name: "Light off", exact: true }).click();
        await button(page, "Dismiss camera message").filter({ hasText: "Light unchanged" }).waitFor();
        await shot("the camera refused to turn the light off");
        await button(page, "Dismiss camera message").click();
        await page.waitForTimeout(600);
        await shot("dismissed: the light still on");
        await pinch(page, 100, 160);
        await page.waitForTimeout(600);
        await shot("pinched out: the picture enlarged between the chips");
        await pinch(page, 160, 100);
        await page.waitForTimeout(600);
        await shot("pinched back in");
      },
    },
    {
      id: "capture",
      title: "Take a photo and a video, and open them in Photos",
      stories: ['spec/app/camera/index.md, "Story: Take photos and videos"', 'spec/app/camera/recording.md, "Story: Record a video"'],
      async run(capture) {
        const { page, shot, press, onPhone } = capture;
        await servedClip(page, "clip.webm");
        await openCamera(capture);
        await shot("before: the last capture is the boarding pass");
        await onPhone(held, "captureGate");
        await button(page, "Take photo").click();
        await page.waitForTimeout(120);
        await shot("the photo being taken");
        await onPhone(kept, ["image", 1, "#0a7a55"]);
        await onPhone(release);
        await page.waitForTimeout(1200);
        await shot("the photo taken is the last capture");
        await button(page, "Open last photo").click();
        await page.waitForTimeout(2000);
        await shot("the last photo in Photos");
        await press("back");
        if (!(await page.getByRole("region", { name: "Camera" }).isVisible())) await press("back");
        if (!(await page.getByRole("region", { name: "Camera" }).isVisible())) await openCamera(capture);
        await page.waitForTimeout(1500);
        await onPhone(kept, ["image", 2, "#8a2be2"]);
        await onPhone(() => { window.dispatchEvent(new Event("alpha:volume-shutter")); });
        await page.waitForTimeout(1500);
        await shot("the volume key took another photo: the newest last capture");
        await page.getByRole("radio", { name: "Video mode", exact: true }).click();
        await button(page, "Start recording").click();
        await button(page, "Stop recording").waitFor();
        await page.waitForTimeout(2200);
        await shot("recording, the timer running");
        await button(page, "Stop recording").click();
        await button(page, "Open last video").waitFor();
        await shot("the video saved as the last capture, no thumbnail yet");
        await button(page, "Start recording").waitFor();
        await button(page, "Start recording").click();
        await button(page, "Stop recording").waitFor();
        await page.waitForTimeout(1500);
        await onPhone(kept, ["video", 2, "#c2410c"]);
        await button(page, "Stop recording").click();
        await page.waitForTimeout(2500);
        await shot("the next video, with its own thumbnail");
        await button(page, "Open last video").click();
        await page.waitForTimeout(2500);
        await shot("the last video in Photos");
      },
    },
    {
      id: "last-capture",
      title: "The last capture: a late library read, and one deleted since",
      stories: ['spec/app/camera/index.md, "Story: Open the camera"', 'spec/app/camera/index.md, "Story: Take photos and videos"'],
      phone: (world) => {
        const page = globalThis as unknown as { cameraRelease?: () => void };
        const gate = new Promise<void>((resolve) => { page.cameraRelease = resolve; });
        world.photos.listGate = () => gate;
      },
      async run(capture) {
        const { page, shot, press, onPhone } = capture;
        await openCamera(capture);
        await shot("the library still being read: no last capture yet");
        await onPhone(kept, ["image", 1, "#0a7a55"]);
        await button(page, "Take photo").click();
        await button(page, "Open last photo").waitFor();
        await page.waitForTimeout(800);
        await shot("a photo taken before the library answered");
        await onPhone(release);
        await page.waitForTimeout(2000);
        await shot("the library's older answer came late: the photo taken stays");
        await onPhone((world) => { world.photos.rows.splice(0, world.photos.rows.length, ...world.photos.rows.filter((row) => !row.owned)); });
        await press("home");
        await page.waitForTimeout(800);
        await capture.open("Camera");
        await page.waitForTimeout(2000);
        await shot("every capture deleted since: no last capture");
      },
    },
    {
      id: "clock",
      title: "Read the clock: near the limit, and the limit",
      stories: ['spec/app/camera/recording.md, "Story: Read the clock"', 'spec/app/camera/recording.md, "Story: Record a video"'],
      async run(capture) {
        const { page, shot } = capture;
        await page.clock.install();
        await openCamera(capture);
        await page.getByRole("radio", { name: "Video mode", exact: true }).click();
        await button(page, "Start recording").click();
        await button(page, "Stop recording").waitFor();
        await shot("recording begins: no tenths on the timer");
        await page.clock.runFor(59_400);
        await shot("about a minute in: minutes and seconds, no tenths");
        await page.clock.runFor(182_000);
        await shot("a minute left: the time remaining");
        await page.clock.runFor(60_000);
        await page.waitForTimeout(1500);
        await shot("five minutes stop the recording");
      },
    },
    {
      id: "trim-clock",
      title: "Read the trim handles of a recorded video",
      stories: ['spec/app/camera/recording.md, "Story: Read the clock"'],
      phone: (world) => {
        world.photos.beginVideoEdit = () => Promise.resolve({ sessionId: "alpha-test-video-edit", operationId: "alpha-test-video-edit", duration: 61, width: 360, height: 480 });
      },
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await servedClip(page, "clip-minute.webm");
        await openCamera(capture);
        await recordVideo(page);
        await page.waitForTimeout(1500);
        await onPhone(kept, ["video", 1, "#0f4c81", 61]);
        await button(page, "Stop recording").click();
        await button(page, "Open last video").waitFor();
        await page.waitForTimeout(1500);
        await button(page, "Open last video").click();
        await button(page, "Edit video").waitFor();
        await page.waitForTimeout(2000);
        await button(page, "Edit video").click();
        await button(page, "Rotate video").and(page.locator(":enabled")).waitFor();
        await page.waitForTimeout(1000);
        await shot("the trim handles on the whole video");
        const [start, end] = [page.getByRole("slider", { name: "Start seconds" }), page.getByRole("slider", { name: "End seconds" })];
        await start.focus();
        for (let step = 0; step < 7; step += 1) await page.keyboard.press("ArrowRight");
        await page.waitForTimeout(800);
        await shot("the start handle moved by tenths");
        await end.focus();
        for (let step = 0; step < 10; step += 1) await page.keyboard.press("ArrowLeft");
        await page.waitForTimeout(800);
        await shot("the end handle at a whole minute");
      },
    },
    {
      id: "access-lost",
      title: "Camera access taken away in Settings while Alpha was behind",
      stories: ['spec/app/camera/index.md, "Story: Open the camera"', 'spec/app/camera/index.md, "Story: Leave and come back"'],
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await openCamera(capture);
        await recordVideo(page);
        await page.waitForTimeout(2000);
        await onPhone(kept, ["video", 1, "#0f4c81"]);
        await shot("recording before Alpha goes to the background");
        await hidden(page, true);
        await onPhone((world) => { world.camera.permission = "denied"; });
        await hidden(page, false);
        await page.waitForTimeout(1500);
        await shot("back with camera access taken away: the viewfinder gone, the recording kept");
        await onPhone((world) => { world.camera.permission = "granted"; });
        await hidden(page, true);
        await hidden(page, false);
        await page.waitForTimeout(1500);
        await shot("allowed again: the preview back");
      },
    },
    {
      id: "no-access",
      title: "Camera refused: asked once, then Settings",
      stories: ['spec/app/camera/index.md, "Story: Open the camera"'],
      phone: (world) => {
        world.camera.permission = "denied";
      },
      async run(capture) {
        const { page, shot, onPhone, press, open } = capture;
        await openCamera(capture);
        await shot("camera off, Allow asks Android");
        await onPhone(held, "promptGate");
        await button(page, "Allow").click();
        await page.waitForTimeout(800);
        await shot("Android's prompt open: Camera waits for its answer");
        await onPhone(release);
        await page.getByRole("button", { name: "Allow in Settings" }).waitFor();
        await shot("Android refused again: Allow now opens Settings");
        await page.getByRole("button", { name: "Allow in Settings" }).click();
        await page.waitForTimeout(800);
        await onPhone((world) => { if (world.settings.opened.length !== 1) throw new Error("Android's Settings was not asked to open"); });
        await hidden(page, true);
        await hidden(page, false);
        await shot("back from Settings, still refused");
        await onPhone((world) => { world.camera.permission = "granted"; });
        await press("home");
        await page.waitForTimeout(600);
        await open("Camera");
        await page.waitForTimeout(1500);
        await shot("allowed in Settings: the preview on coming back");
      },
    },
    {
      id: "asked",
      title: "Camera not yet asked: Allow, and Android grants it",
      stories: ['spec/app/camera/index.md, "Story: Open the camera"'],
      phone: (world) => {
        world.camera.permission = "prompt";
        world.camera.answer = "granted";
      },
      async run(capture) {
        const { page, shot } = capture;
        await openCamera(capture);
        await shot("camera not yet asked");
        await button(page, "Allow").click();
        await page.waitForTimeout(1500);
        await shot("granted: the preview starts");
      },
    },
    {
      id: "preview-lost",
      title: "The preview lost while ready, and started again",
      stories: ['spec/app/camera/index.md, "Story: Open the camera"'],
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await openCamera(capture);
        await onPhone(tell, ["error", { code: "PREVIEW_STOPPED", message: "Camera disconnected" }]);
        await page.waitForTimeout(1200);
        await shot("the preview lost");
        const retry = button(page, "Retry");
        if (await retry.isVisible()) {
          await retry.click();
          await page.waitForTimeout(1200);
          await shot("Retry started the preview again");
        }
        await onPhone(held, "captureGate");
        await button(page, "Take photo").click();
        await page.waitForTimeout(150);
        await onPhone(tell, ["error", { code: "PREVIEW_STOPPED", message: "Camera disconnected" }]);
        await page.waitForTimeout(1200);
        await shot("the preview lost while a photo was being taken: Not saved");
        await onPhone(release);
        await button(page, "Retry").click();
        await page.waitForTimeout(1200);
        const said = button(page, "Dismiss camera message");
        if (await said.isVisible()) await said.click();
        await recordVideo(page);
        await page.waitForTimeout(1500);
        await onPhone(kept, ["video", 1, "#0f4c81"]);
        await onPhone(tell, ["error", { code: "PREVIEW_STOPPED", message: "Camera disconnected" }]);
        await page.waitForTimeout(1800);
        await shot("the preview lost while recording: what was recorded kept");
      },
    },
    {
      id: "not-saved",
      title: "A photo or a video the phone did not save",
      stories: ['spec/app/camera/index.md, "Story: Take photos and videos"', 'spec/app/camera/recording.md, "Story: Record a video"'],
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await openCamera(capture);
        await onPhone(previewGone);
        await button(page, "Take photo").click();
        await page.waitForTimeout(1200);
        await shot("a photo not taken: Not saved");
        await button(page, "Dismiss camera message").click();
        await page.getByRole("radio", { name: "Video mode", exact: true }).click();
        await button(page, "Start recording").click();
        await page.waitForTimeout(1200);
        await shot("a recorder that did not start: Save unconfirmed");
        await button(page, "Dismiss camera message").click();
        await onPhone((world) => {
          world.camera.preview = { direction: "back" };
          world.camera.videoBytes = 0;
        });
        await button(page, "Start recording").click();
        await button(page, "Stop recording").waitFor();
        await page.waitForTimeout(1200);
        await button(page, "Stop recording").click();
        await page.waitForTimeout(1200);
        await shot("a recording that holds nothing: Not saved");
      },
    },
    {
      id: "recording-ends",
      title: "A recording cut by the limit, a call, Back, or a stop that never ends",
      stories: ['spec/app/camera/recording.md, "Story: Record a video"', 'spec/app/camera/index.md, "Story: Take photos and videos"'],
      async run(capture) {
        const { page, shot, onPhone, press } = capture;
        await page.clock.install();
        await openCamera(capture);
        await recordVideo(page);
        await page.clock.runFor(3_000);
        await onPhone(tell, ["recordingState", { isRecording: true, duration: 3, fileSize: 20_000_000 }]);
        await page.clock.runFor(2_000);
        await shot("recording, 20 MB in");
        await onPhone(tell, ["recordingState", { isRecording: true, duration: 6, fileSize: 105_000_000 }]);
        await page.clock.runFor(1_500);
        await page.waitForTimeout(800);
        await shot("100 MB reached: what fits is kept");
        await button(page, "Start recording").waitFor();
        await button(page, "Start recording").click();
        await button(page, "Stop recording").waitFor();
        await page.clock.runFor(2_000);
        await onPhone(tell, ["recordingState", { isRecording: false, duration: 2, fileSize: 4_000_000 }]);
        await page.clock.runFor(1_500);
        await page.waitForTimeout(800);
        await shot("a call took the camera: the recording kept");
        await button(page, "Start recording").click();
        await button(page, "Stop recording").waitFor();
        await page.clock.runFor(2_000);
        await press("back");
        await page.clock.runFor(1_500);
        await page.waitForTimeout(800);
        await shot("Back stopped the recording, still in Camera");
        await onPhone(held, "recordingGate");
        await button(page, "Start recording").click();
        await page.waitForTimeout(400);
        await shot("the recorder still opening");
        await press("back");
        await page.waitForTimeout(600);
        await shot("Back while it opens: still in Camera, the stop waits for the recorder");
        await onPhone(release);
        await page.clock.runFor(1_500);
        await page.waitForTimeout(800);
        await shot("the recorder opened, then stopped: what it held kept");
        await onPhone((world) => { world.camera.stopGate = new Promise(() => undefined); });
        if (!(await button(page, "Start recording").isVisible())) await openCamera(capture);
        await button(page, "Start recording").click();
        await button(page, "Stop recording").waitFor();
        await page.clock.runFor(2_000);
        await button(page, "Stop recording").click();
        await page.clock.runFor(1_000);
        await shot("stopping, the phone not yet answering");
        await page.clock.runFor(11_000);
        await page.waitForTimeout(800);
        await shot("the stop timed out: Save unconfirmed");
      },
    },
    {
      id: "no-microphone",
      title: "Mic off: record without sound",
      stories: ['spec/app/camera/index.md, "Story: Take photos and videos"', 'spec/app/camera/recording.md, "Story: Record a video"'],
      phone: (world) => {
        world.camera.microphone = "denied";
      },
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await openCamera(capture);
        await page.getByRole("radio", { name: "Video mode", exact: true }).click();
        await shot("mic off in Video mode");
        await button(page, "Record without sound").click();
        await button(page, "Stop recording").waitFor();
        await page.waitForTimeout(1200);
        await shot("recording without sound");
        await button(page, "Stop recording").click();
        await page.waitForTimeout(800);
        await shot("the silent video saved");
        await button(page, "Allow").click();
        await page.waitForTimeout(1200);
        await shot("the microphone asked and refused: Mic off, Allow opens Settings");
        await page.getByRole("button", { name: "Allow in Settings" }).click();
        await page.waitForTimeout(1500);
        await onPhone((world) => {
          if (world.settings.opened.length !== 1) throw new Error("Android's Settings was not asked to open");
          world.camera.microphone = "granted";
        });
        await hidden(page, true);
        await hidden(page, false);
        await page.waitForTimeout(1200);
        await button(page, "Start recording").click();
        await button(page, "Stop recording").waitFor();
        await page.waitForTimeout(1200);
        await shot("the microphone allowed in Settings: recording with sound");
      },
    },
    {
      id: "microphone-prompt",
      title: "Android's microphone prompt open over Video",
      stories: ['spec/app/camera/index.md, "Story: Open the camera"'],
      phone: (world) => {
        world.camera.microphone = "prompt";
      },
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await openCamera(capture);
        await page.getByRole("radio", { name: "Video mode", exact: true }).click();
        await page.waitForTimeout(800);
        await shot("the microphone never asked for: Allow or No sound");
        await onPhone((world) => {
          const native = globalThis as unknown as { cameraAnswered?: () => void; Capacitor: { nativePromise: (plugin: string, method: string, options: unknown) => Promise<unknown> } };
          const { nativePromise } = native.Capacitor;
          native.Capacitor.nativePromise = async (plugin, method, options) => {
            if (plugin === "ElizaCamera" && method === "requestPermissions") {
              await new Promise<void>((resolve) => { native.cameraAnswered = resolve; });
              world.camera.microphone = "granted";
            }
            return nativePromise(plugin, method, options);
          };
        });
        await button(page, "Allow").click();
        await page.getByRole("button", { name: "Allow in Settings" }).waitFor();
        await page.waitForTimeout(1000);
        await shot("Android's microphone prompt open: Allow already sends to Settings, No sound still offered");
        await onPhone(() => { (globalThis as unknown as { cameraAnswered?: () => void }).cameraAnswered?.(); });
        await page.getByRole("alert", { name: "Mic off" }).waitFor({ state: "detached" });
        await page.waitForTimeout(800);
        await shot("allowed: the card gone, ready to record");
      },
    },
    {
      id: "limit-unconfirmed",
      title: "100 MB reached, and the phone could not finalize the video",
      stories: ['spec/app/camera/recording.md, "Story: Record a video"', 'spec/app/camera/index.md, "Story: Take photos and videos"'],
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await page.clock.install();
        await onPhone(kept, ["image", 1, "#0b6b3a"]);
        await openCamera(capture);
        await button(page, "Take photo").click();
        await page.clock.runFor(1_500);
        await page.waitForTimeout(800);
        await recordVideo(page);
        await page.clock.runFor(3_000);
        await onPhone(tell, ["recordingState", { isRecording: true, duration: 3, fileSize: 60_000_000 }]);
        await page.clock.runFor(2_000);
        await shot("recording, a photo the last capture");
        await onPhone((world) => {
          world.camera.stopGate = Promise.reject(Object.assign(new Error("CameraX could not finalize recording (code 8)"), { code: "RECORDING_ERROR" }));
          world.camera.stopGate.catch(() => undefined);
        });
        await onPhone(tell, ["recordingState", { isRecording: true, duration: 6, fileSize: 105_000_000 }]);
        await page.clock.runFor(1_500);
        await button(page, "Start recording").waitFor();
        await page.waitForTimeout(800);
        await shot("100 MB reached, the phone could not finalize it: Save unconfirmed, the last capture unchanged");
      },
    },
    {
      id: "landscape",
      title: "Camera on a phone held sideways",
      stories: ['spec/app/camera/index.md, "Story: Open the camera"', 'spec/app/camera/index.md, "Story: Take photos and videos"'],
      viewport: { width: 844, height: 390 },
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await onPhone(kept, ["image", 1, "#0b6b3a"]);
        await openCamera(capture);
        await shot("the viewfinder beside the capture rail");
        await page.getByRole("radio", { name: "Zoom 2x", exact: true }).click();
        await page.waitForTimeout(800);
        await shot("zoomed to 2x");
        await button(page, "Take photo").click();
        await button(page, "Open last photo").waitFor();
        await page.waitForTimeout(1200);
        await shot("a photo taken: the last capture on the rail");
        await recordVideo(page);
        await page.waitForTimeout(1500);
        await shot("recording");
        await button(page, "Stop recording").click();
        await button(page, "Start recording").waitFor();
        await page.waitForTimeout(800);
        await shot("Video mode after it, the video saved");
        await page.getByRole("radio", { name: "Photo mode", exact: true }).click();
        await onPhone(previewGone);
        await button(page, "Take photo").click();
        await button(page, "Dismiss camera message").waitFor();
        await page.waitForTimeout(800);
        await shot("a photo not taken: the banner");
      },
    },
    {
      id: "landscape-off",
      title: "Camera off, and the microphone off, on a phone held sideways",
      stories: ['spec/app/camera/index.md, "Story: Open the camera"'],
      viewport: { width: 844, height: 390 },
      phone: (world) => {
        world.camera.permission = "denied";
        world.camera.microphone = "denied";
      },
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await openCamera(capture);
        await shot("Camera off: the card beside the rail");
        await onPhone((world) => { world.camera.permission = "granted"; });
        await hidden(page, true);
        await hidden(page, false);
        await page.getByRole("radio", { name: "Video mode", exact: true }).click();
        await page.waitForTimeout(1200);
        await shot("Mic off: the card beside the rail");
      },
    },
    {
      id: "browser-none",
      title: "A browser with no camera to give, as a page that is not secure has none",
      device: "browser",
      stories: ['spec/app/camera/index.md, "Story: Open the camera"'],
      async run(capture) {
        const { page, shot } = capture;
        await page.context().clearPermissions();
        await page.evaluate(() => { Object.defineProperty(navigator, "mediaDevices", { configurable: true, value: undefined }); });
        await openCamera(capture);
        await page.waitForTimeout(1500);
        await shot((await button(page, "Retry").isVisible()) ? "no camera at all: can't start camera, Retry" : "no camera at all: can't start camera, nothing to press");
      },
    },
    {
      id: "failed",
      title: "The camera cannot start",
      stories: ['spec/app/camera/index.md, "Story: Open the camera"'],
      phone: (world) => {
        world.camera.startGate = Promise.reject(new Error("The camera is busy"));
        world.camera.startGate.catch(() => undefined);
      },
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await openCamera(capture);
        await shot("can't start camera");
        const retry = button(page, "Retry");
        if (await retry.isVisible()) {
          await retry.click();
          await page.waitForTimeout(800);
          await shot("Retry fails again");
        }
        await onPhone((world) => { world.camera.startGate = Promise.resolve(); });
        await retry.click();
        await page.waitForTimeout(1200);
        await shot("Retry started the camera");
      },
    },
    {
      id: "starting",
      title: "The camera still starting",
      stories: ['spec/app/camera/index.md, "Story: Open the camera"'],
      phone: (world) => {
        world.camera.startGate = new Promise(() => undefined);
      },
      async run(capture) {
        const { shot } = capture;
        await openCamera(capture);
        await shot("the preview starting");
      },
    },
    {
      id: "leave",
      title: "Leave the camera and come back",
      stories: ['spec/app/camera/index.md, "Story: Leave and come back"'],
      async run(capture) {
        const { page, shot, press, open, onPhone } = capture;
        const seated = async () => {
          await open("Camera");
          await page.getByRole("region", { name: "Camera" }).waitFor();
          await page.waitForTimeout(1200);
        };
        await page.clock.install();
        await openCamera(capture);
        await press("home");
        await page.waitForTimeout(800);
        await onPhone((world) => { if (world.camera.preview !== undefined) throw new Error("The camera is still held"); });
        await shot("Home: the camera released");
        await seated();
        await shot("Camera again, the preview restarted");
        await hidden(page, true);
        await onPhone((world) => { if (world.camera.preview !== undefined) throw new Error("The camera is still held"); });
        await hidden(page, false);
        await shot("the phone locked and unlocked: the preview restarted");
        await onPhone(held, "captureGate");
        await button(page, "Take photo").click();
        await page.waitForTimeout(150);
        await press("home");
        await page.waitForTimeout(600);
        await onPhone(release);
        await seated();
        await shot("a photo still being taken was let go: its answer refused");
        await conversation(page);
        await shot("Ask Alpha over the camera");
        await button(page, "Expand chat").click();
        await page.waitForTimeout(800);
        await shot("Ask Alpha covering the camera");
        await onPhone(held, "startGate");
        await button(page, "Shrink chat").click();
        await page.waitForTimeout(800);
        await shot("uncovered within ten seconds: the preview was kept");
        await button(page, "Expand chat").click();
        await page.waitForTimeout(800);
        await page.clock.runFor(11_000);
        await page.waitForTimeout(800);
        await onPhone((world) => { if (world.camera.preview !== undefined) throw new Error("The preview is still held"); });
        await shot("covered past ten seconds: the preview let go");
        await button(page, "Shrink chat").click();
        await press("back");
        await page.waitForTimeout(1500);
        await shot("Ask Alpha closed: the preview starting again");
        await onPhone(release);
        await page.waitForTimeout(1200);
        await shot("the preview restarted");
        await recordVideo(page);
        await page.clock.runFor(3_000);
        await shot("recording before leaving");
        await onPhone(kept, ["video", 1, "#0f4c81"]);
        await press("home");
        await page.waitForTimeout(1200);
        await shot("Home: leaving stopped the recording");
        await onPhone((world) => { if (world.camera.savedVideos.length !== 1 || world.camera.preview !== undefined) throw new Error("The recording was not kept, or the camera is still held"); });
        await seated();
        await shot("Camera again: the video kept is the last capture");
        await onPhone(held, "recordingGate");
        await button(page, "Start recording").click();
        await page.waitForTimeout(400);
        await press("home");
        await page.waitForTimeout(600);
        await onPhone(release);
        await page.waitForTimeout(800);
        await seated();
        await shot("a recording the phone opened after Camera was left is stopped");
        await onPhone(held, "startGate");
        await press("home");
        await page.waitForTimeout(600);
        await open("Camera");
        await page.waitForTimeout(600);
        await press("home");
        await onPhone(release);
        await page.waitForTimeout(800);
        await onPhone((world) => { if (world.camera.preview !== undefined) throw new Error("The retired preview is still held"); });
        await seated();
        await shot("a preview that opened after Camera was left was released, then started again");
        await press("back");
        await page.waitForTimeout(800);
        await shot("Back leaves Camera");
      },
    },
    {
      id: "browser",
      title: "Camera in a browser, on the computer's camera",
      device: "browser",
      stories: ['spec/app/camera/index.md, "Story: Open the camera"', 'spec/app/camera/index.md, "Story: Take photos and videos"'],
      async run(capture) {
        const { page, shot } = capture;
        await computerCamera(page);
        await openCamera(capture);
        await live(page);
        await shot("the browser's live viewfinder");
        await button(page, "Take photo").click();
        await page.waitForTimeout(1500);
        await shot("a photo taken in the browser");
        await page.getByRole("radio", { name: "Video mode", exact: true }).click();
        await button(page, "Start recording").click();
        await page.waitForTimeout(2200);
        await shot("recording in the browser");
        await button(page, "Stop recording").click();
        await page.waitForTimeout(1500);
        await shot("the browser's recording saved");
        await page.evaluate(() => {
          const own = globalThis as unknown as { cameraRecorder?: MediaRecorder };
          const native = Object.getOwnPropertyDescriptors(MediaRecorder.prototype);
          Object.defineProperty(MediaRecorder.prototype, "start", { configurable: true, value(this: MediaRecorder, every?: number) {
            own.cameraRecorder = this;
            native.start.value?.call(this, every);
          } });
        });
        await button(page, "Start recording").click();
        await page.waitForTimeout(2500);
        await page.evaluate(() => { (globalThis as unknown as { cameraRecorder?: MediaRecorder }).cameraRecorder?.dispatchEvent(new Event("error")); });
        await page.waitForTimeout(2000);
        await shot("the browser lost its encoder: Save unconfirmed, the viewfinder ready again");
      },
    },
    {
      id: "browser-refused",
      title: "A browser that refuses its camera",
      device: "browser",
      stories: ['spec/app/camera/index.md, "Story: Open the camera"'],
      async run(capture) {
        const { page, shot, open } = capture;
        await computerCamera(page, "NotAllowedError");
        await openCamera(capture);
        await shot("a browser not yet asked for its camera");
        const retry = button(page, "Retry");
        await retry.click();
        await page.waitForTimeout(2000);
        await shot("the browser refused its camera");
        if (await retry.isVisible()) {
          await retry.click();
          await page.waitForTimeout(1500);
          await shot("Retry asks again, refused again");
        }
        await page.evaluate(() => { (globalThis as unknown as { cameraAnswer?: string }).cameraAnswer = undefined; });
        await button(page, "Back to apps").click();
        await page.waitForTimeout(1000);
        await open("Camera");
        await live(page);
        await shot("the browser's camera allowed on coming back");
      },
    },
    {
      id: "for-alpha",
      title: "Alpha asks for a photo, and I approve what is shown",
      stories: ['spec/app/camera/agent.md, "Story: Take a photo for Alpha"', 'spec/app/camera/index.md, "Story: Let Alpha take a photo"'],
      world: askedForPhoto(),
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await onPhone(held, "startGate");
        await askForPhoto(page);
        await shot("Alpha's request to take a photo");
        await approve(page);
        await page.waitForTimeout(2500);
        await shot("the request waits for the preview to start");
        await onPhone(release);
        await page.waitForTimeout(1500);
        await shot("the request over the viewfinder");
        await onPhone(kept, ["image", 1, "#0a7a55"]);
        await onPhone(held, "captureGate");
        await request(page, "Take photo").click();
        await page.waitForTimeout(150);
        await shot("the photo being taken for Alpha");
        await onPhone(release);
        await page.waitForTimeout(2500);
        await shot("the photo taken for Alpha is the last capture");
        await conversation(page);
        await page.waitForTimeout(1500);
        await shot("the photo offered in the draft, not yet sent");
        await button(page, "Send").click();
        await page.waitForTimeout(3000);
        await shot("the draft sent with its photo");
      },
    },
    {
      id: "for-alpha-asked",
      title: "Alpha asks before camera access was ever asked",
      stories: ['spec/app/camera/index.md, "Story: Let Alpha take a photo"', 'spec/app/camera/agent.md, "Story: Take a photo for Alpha"'],
      world: askedForPhoto(),
      phone: (world) => {
        world.camera.permission = "prompt";
        world.camera.answer = "granted";
      },
      async run(capture) {
        const { page, shot } = capture;
        await askForPhoto(page);
        await approve(page);
        await page.waitForTimeout(2500);
        await shot("the request waits on camera access, not yet asked");
        await button(page, "Allow").click();
        await page.waitForTimeout(2500);
        await shot("Android allowed it: the viewfinder with no request over it");
        await conversation(page);
        await shot("the conversation: the request already ended, no cause told");
      },
    },
    {
      id: "for-alpha-lost",
      title: "The preview is lost, or the phone locks, under Alpha's request",
      stories: ['spec/app/camera/index.md, "Story: Let Alpha take a photo"', 'spec/app/camera/agent.md, "Story: Take a photo for Alpha"'],
      world: askedForPhoto(),
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await askForPhoto(page);
        await approve(page);
        await page.waitForTimeout(2500);
        await onPhone(tell, ["error", { code: "PREVIEW_STOPPED", message: "Camera disconnected" }]);
        await page.waitForTimeout(2000);
        await shot("the preview lost under the request: the request ended");
        await conversation(page);
        await shot("the conversation: no cause told");
      },
    },
    {
      id: "for-alpha-locked",
      title: "The phone locks while Alpha's request waits",
      stories: ['spec/app/camera/index.md, "Story: Let Alpha take a photo"', 'spec/app/camera/agent.md, "Story: Take a photo for Alpha"'],
      world: askedForPhoto(),
      async run(capture) {
        const { page, shot } = capture;
        await askForPhoto(page);
        await approve(page);
        await page.waitForTimeout(2500);
        await shot("the request before the phone locks");
        await hidden(page, true);
        await hidden(page, false);
        await page.waitForTimeout(1500);
        await shot("unlocked: the request ended, the viewfinder alone");
        await conversation(page);
        await shot("the conversation: no cause told");
      },
    },
    {
      id: "for-alpha-unseen",
      title: "Alpha's request over a viewfinder that never goes live expires",
      stories: ['spec/app/camera/index.md, "Story: Let Alpha take a photo"', 'spec/app/camera/agent.md, "Story: Take a photo for Alpha"'],
      world: askedForPhoto(),
      phone: (world) => {
        world.camera.startGate = new Promise(() => undefined);
      },
      async run(capture) {
        const { page, shot } = capture;
        await askForPhoto(page);
        await approve(page);
        await page.waitForTimeout(2500);
        await shot("the request waits for a preview that is starting");
        await page.waitForTimeout(100_000);
        await shot("past a minute and a half: the viewfinder still starting");
        await conversation(page);
        await page.waitForTimeout(1500);
        await shot("the conversation: the request expired, no cause told");
      },
    },
    {
      id: "for-alpha-no-offer",
      title: "The conversation is opened while Alpha's photo is taken: no photo fills the draft",
      stories: ['spec/app/camera/agent.md, "Story: Take a photo for Alpha"'],
      world: askedForPhoto(),
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await askForPhoto(page);
        await approve(page);
        await page.waitForTimeout(2500);
        await onPhone(kept, ["image", 1, "#0a7a55"]);
        await onPhone(held, "captureGate");
        await request(page, "Take photo").click();
        await page.waitForTimeout(400);
        await conversation(page);
        await page.getByRole("textbox", { name: "Message Alpha" }).fill("Never mind the photo");
        await shot("another draft begun while the photo is taken");
        await onPhone(release);
        await page.waitForTimeout(3000);
        await shot("the photo is the last capture, and the draft is left as it was");
      },
    },
    {
      id: "for-alpha-restart",
      title: "Alpha restarts while its photo is being taken",
      stories: ['spec/app/camera/agent.md, "Story: Take a photo for Alpha"'],
      world: askedForPhoto(),
      phone: (world) => {
        const journal = world.telephony.enrollment?.journal;
        const kept = JSON.parse(sessionStorage.getItem("alpha-capture-journal") ?? "[]") as Parameters<NonNullable<typeof journal>["set"]>[];
        for (const [id, entry] of kept) journal?.set(id, entry);
      },
      async run(capture) {
        const { page, shot, onPhone, press, home, open } = capture;
        await askForPhoto(page);
        await approve(page);
        await page.waitForTimeout(2500);
        await onPhone(held, "captureGate");
        await request(page, "Take photo").click();
        await page.waitForTimeout(400);
        await shot("the photo being taken as Alpha stops");
        await onPhone((world) => {
          const kept = [...world.telephony.enrollment?.journal.entries() ?? []];
          if (kept.length === 0) throw new Error("The phone's journal holds nothing of the photo being taken");
          sessionStorage.setItem("alpha-capture-journal", JSON.stringify(kept));
        });
        await page.reload();
        await page.locator("[data-alpha-home-layer]").first().waitFor({ state: "attached" });
        await page.waitForTimeout(3000);
        await shot("Alpha started again: never shot again");
        await press("home");
        await home();
        await conversation(page);
        await page.waitForTimeout(3000);
        await shot("the conversation after the restart: nothing told of the photo");
        await button(page, "Minimize chat").click();
        await press("home");
        await open("Settings");
        await button(page, "About").click();
        await page.getByRole("button", { name: /Agent activity/ }).click();
        await page.waitForTimeout(3000);
        await shot("Agent activity after the restart: what became of the photo");
      },
    },
    {
      id: "for-alpha-front",
      title: "Alpha asks for the front camera",
      stories: ['spec/app/camera/index.md, "Story: Let Alpha take a photo"'],
      world: askedForPhoto(3_600_000, "front"),
      async run(capture) {
        const { page, shot } = capture;
        await openCamera(capture);
        await conversation(page);
        await askForPhoto(page);
        await approve(page);
        await page.waitForTimeout(2500);
        await shot("the front lens turned to for the request");
      },
    },
    {
      id: "for-alpha-left",
      title: "I leave Camera while Alpha's request waits",
      stories: ['spec/app/camera/index.md, "Story: Let Alpha take a photo"', 'spec/app/camera/agent.md, "Story: Take a photo for Alpha"'],
      world: askedForPhoto(),
      async run(capture) {
        const { page, shot, press } = capture;
        await askForPhoto(page);
        await approve(page);
        await page.waitForTimeout(2500);
        await shot("the request over the viewfinder");
        await press("home");
        await page.waitForTimeout(1500);
        await conversation(page);
        await shot("the request ended by leaving Camera: no cause told");
      },
    },
    {
      id: "for-alpha-let-go",
      title: "I leave Camera while Alpha's photo is being taken",
      stories: ['spec/app/camera/index.md, "Story: Let Alpha take a photo"', 'spec/app/camera/agent.md, "Story: Take a photo for Alpha"'],
      world: askedForPhoto(),
      async run(capture) {
        const { page, shot, press, onPhone } = capture;
        await askForPhoto(page);
        await approve(page);
        await page.waitForTimeout(2500);
        await onPhone(held, "captureGate");
        await request(page, "Take photo").click();
        await page.waitForTimeout(150);
        await press("home");
        await page.waitForTimeout(1500);
        await conversation(page);
        await shot("left while its photo was being taken: not confirmed");
      },
    },
    {
      id: "for-alpha-second",
      title: "Alpha asks for another photo while its first request waits",
      stories: ['spec/app/camera/agent.md, "Story: Take a photo for Alpha"'],
      world(world) {
        askedForPhoto()(world);
        if (world.telephony.textReview !== undefined) alsoPending(world.telephony.textReview, "camera-again", { type: "camera_capture_photo", lens: "back" });
      },
      async run(capture) {
        const { page, shot, world } = capture;
        await askForPhoto(page);
        await approve(page);
        await page.waitForTimeout(2500);
        await conversation(page);
        world.ask.nextReplyChunks = ["And one more, when you are ready."];
        world.ask.nextActions = () => [{ action: "PROPOSE_DEVICE_ACTION", data: { proposalId: "camera-again", state: "pending", executed: false, approvalRequired: true, awaitingUserInput: true } }];
        await page.getByRole("textbox", { name: "Message Alpha" }).fill("Take another one");
        await button(page, "Send").click();
        await page.getByText("And one more, when you are ready.").first().waitFor({ timeout: 60_000 });
        await page.waitForTimeout(2500);
        await shot("another request asked while the first waits over the viewfinder");
        const again = page.getByRole("button", { name: "Approve" }).filter({ visible: true }).last();
        if (await again.isVisible() && await again.isEnabled()) {
          await again.click();
          await page.waitForTimeout(2500);
          await shot("the second approved in the conversation: one request over the viewfinder");
        }
        const minimize = button(page, "Minimize chat");
        if (await minimize.isVisible()) await minimize.click();
        await page.waitForTimeout(1500);
        await shot("the viewfinder holds the first request alone");
      },
    },
    {
      id: "for-alpha-taking",
      title: "Alpha asks while I am taking a photo",
      stories: ['spec/app/camera/index.md, "Story: Let Alpha take a photo"'],
      world: askedForPhoto(),
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await openCamera(capture);
        await conversation(page);
        await askForPhoto(page);
        await onPhone(held, "captureGate");
        await button(page, "Take photo").click();
        await page.waitForTimeout(400);
        await shot("my photo being taken, the request still to be answered");
        await approve(page);
        await page.waitForTimeout(2500);
        await shot("the request refused while my photo is taken: no card over the viewfinder");
        await conversation(page);
        await shot("the conversation, no cause told");
        await onPhone(kept, ["image", 1, "#0a7a55"]);
        await onPhone(release);
        await page.waitForTimeout(1500);
        await shot("my own photo, saved as the last capture");
      },
    },
    {
      id: "for-alpha-declined",
      title: "Alpha asks for a photo, and I decline",
      stories: ['spec/app/camera/agent.md, "Story: Take a photo for Alpha"', 'spec/app/camera/index.md, "Story: Let Alpha take a photo"'],
      world: askedForPhoto(),
      async run(capture) {
        const { page, shot } = capture;
        await askForPhoto(page);
        await approve(page);
        await page.waitForTimeout(2500);
        await request(page, "Decline").click();
        await page.waitForTimeout(1500);
        await shot("declined: the viewfinder alone");
        await conversation(page);
        await shot("the conversation after declining");
      },
    },
    {
      id: "for-alpha-over-camera",
      title: "Alpha asks while I am in Camera: the conversation lowers",
      stories: ['spec/app/camera/index.md, "Story: Let Alpha take a photo"', 'spec/app/camera/agent.md, "Story: Take a photo for Alpha"'],
      world: askedForPhoto(),
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await openCamera(capture);
        await conversation(page);
        await askForPhoto(page);
        await shot("the request asked over Camera");
        await approve(page);
        await page.waitForTimeout(2500);
        await shot("the conversation lowered for the request");
        await button(page, "Switch to front camera").click();
        await page.waitForTimeout(1500);
        await shot("the front lens shown: the back-camera request cannot be approved");
        await button(page, "Switch to back camera").click();
        await page.waitForTimeout(1500);
        await shot("the back lens again: the request asked again");
        await pinch(page, 100, 180);
        await page.waitForTimeout(800);
        await shot("zoomed by pinch under the request: it asks again about the new view");
        await onPhone((world) => { if (world.camera.volumeShutter) throw new Error("The volume keys would fire the shutter under the request"); });
        await conversation(page);
        await button(page, "Expand chat").click();
        await page.waitForTimeout(1000);
        await shot("Ask Alpha covering the request");
        await button(page, "Shrink chat").click();
        await button(page, "Minimize chat").click();
        await page.waitForTimeout(1500);
        await shot("uncovered: the request over the viewfinder again, to approve");
        await capture.onPhone(previewGone);
        await request(page, "Take photo").click();
        await page.waitForTimeout(2500);
        await shot("the shutter fired, the photo not confirmed");
        await conversation(page);
        await shot("the conversation: not sure the photo was taken");
      },
    },
    {
      id: "for-alpha-recording",
      title: "Alpha asks while I am recording",
      stories: ['spec/app/camera/index.md, "Story: Let Alpha take a photo"', 'spec/app/camera/agent.md, "Story: Take a photo for Alpha"'],
      world: askedForPhoto(),
      async run(capture) {
        const { page, shot } = capture;
        await openCamera(capture);
        await recordVideo(page);
        await conversation(page);
        await askForPhoto(page);
        await approve(page);
        await page.waitForTimeout(2500);
        await shot("the request while recording");
        await conversation(page);
        await shot("the conversation: the camera is busy");
      },
    },
    ...([
      ["denied", "Alpha asks with the camera refused", "the request with the camera off", (world: PhoneWorld) => { world.camera.permission = "denied"; }],
      ["failed", "Alpha asks while the camera cannot start", "the request with the camera failed", (world: PhoneWorld) => {
        world.camera.startGate = Promise.reject(new Error("The camera is busy"));
        world.camera.startGate.catch(() => undefined);
      }],
    ] as const).map(([id, title, label, phone]) => ({
      id: `for-alpha-${id}`,
      title,
      stories: ['spec/app/camera/index.md, "Story: Let Alpha take a photo"', 'spec/app/camera/agent.md, "Story: Take a photo for Alpha"'] as const,
      world: askedForPhoto(),
      phone,
      async run(capture: Capture) {
        const { page, shot } = capture;
        await askForPhoto(page);
        await approve(page);
        await page.waitForTimeout(3000);
        await shot(label);
        await conversation(page);
        await shot("the conversation told why");
      },
    })),
    {
      id: "for-alpha-withdrawn",
      title: "A request I neither take nor decline: nothing withdraws a claimed one, and it expires",
      stories: ['spec/app/camera/agent.md, "Story: Take a photo for Alpha"', 'spec/app/camera/index.md, "Story: Let Alpha take a photo"'],
      world: askedForPhoto(40_000),
      async run(capture) {
        const { page, shot } = capture;
        await askForPhoto(page);
        await approve(page);
        await page.waitForTimeout(2500);
        await shot("the request over the viewfinder");
        await page.waitForTimeout(5000);
        if (capture.world.telephony.textReview?.proposal.state !== "executing") throw new Error("the request is no longer executing");
        await shot("five seconds on, still executing at the resident: still shown");
        await page.waitForTimeout(40_000);
        await shot("past the forty seconds the agent gave it: still offered");
        await page.getByRole("region", { name: "Camera request" }).waitFor({ state: "detached", timeout: 120_000 });
        await page.waitForTimeout(800);
        await shot("a minute and a half waited: the request expired, the viewfinder alone");
        await conversation(page);
        await shot("the conversation after the request expired: no cause told");
      },
    },
  ],
};
