// spec/app/themes/index.md, "Story: Switch curated full-OS theme packs and navigation mode atomically"
import "@repo/design-system/themes.css";

export { AppearancePage } from "./AppearancePage.tsx";
export { ThemePackPicker } from "./ThemePackPicker.tsx";
export {
  ThemeBridge,
  liveThemeBridge,
  themeBridgeLayer,
  themes,
} from "./themes.vibe";
export {
  ID_TO_SPEC_NAV,
  ID_TO_SPEC_PACK,
  SPEC_NAV_TO_ID,
  SPEC_PACK_TO_ID,
  applyThemePackToDocument,
  browserThemeBridgePort,
  createLiveThemeBridgePort,
  type ThemeBridgePort,
} from "./bridge.ts";
