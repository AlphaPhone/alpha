// spec/app/photos/viewer.md, "Story: Edit a photo or trim a video"
import { answered, keptPicture, type PhotoJob } from "./photoDraw.ts";

/** The photo this worker draws: each worker is made for one photo, and decodes it once. */
let kept: ReturnType<typeof keptPicture> | undefined;

self.addEventListener("message", ({ data }: MessageEvent<PhotoJob>) => {
  kept ??= keptPicture(data.file);
  void answered(data, kept).then((answer) => self.postMessage(answer));
});
