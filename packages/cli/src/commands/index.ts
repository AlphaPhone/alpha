import type { RegisteredCommand } from "../runner.ts";
import { suiteCommand } from "./suite.ts";
import { captureCommand } from "./capture.ts";
import { deviceCommand } from "./device/index.ts";
import { elizaPinCommand } from "./eliza-pin.ts";
import { emulateCommand } from "./emulate.ts";
import { otaCommand } from "./ota/index.ts";
import { pixelBundleCommand } from "./pixel-bundle.ts";
import { pixelReleaseCommand } from "./pixel-release.ts";
import { qaCommand } from "./qa/index.ts";
import { statusCommand } from "./status.ts";
import { themesCommand } from "./themes.ts";

export const commands: readonly RegisteredCommand[] = [statusCommand, captureCommand, suiteCommand, otaCommand, pixelReleaseCommand, pixelBundleCommand, elizaPinCommand, qaCommand, deviceCommand, emulateCommand, themesCommand];
