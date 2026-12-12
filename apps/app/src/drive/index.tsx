// spec/app/drive/index.md, "Story: Browse my Google Drive"
import { Layer } from "effect";
import { together } from "../runtime/index.vibe";
import { area } from "../runtime/ui.tsx";
import { DriveApp } from "./DriveApp.tsx";
import { driveAgentLayer } from "./agent-shell.vibe";
import { driveSharingLayer } from "./sharing-shell.vibe";
import { driveBack, driveMainLayer } from "./shell.vibe";
import { driveStoreLive } from "./store.vibe";
import { driveViewerLayer } from "./viewer-shell.vibe";

const driveLayer = Layer.provideMerge(
  together(driveMainLayer, driveViewerLayer, driveSharingLayer, driveAgentLayer),
  driveStoreLive,
);

/** Google Drive area mounted at `view:Drive`. */
export default area(driveLayer, DriveApp, { back: driveBack() });
