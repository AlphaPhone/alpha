// spec/app/themes/index.md, "Story: Switch curated full-OS theme packs and navigation mode atomically"
import { Capacitor } from "@capacitor/core";
import {
  DEFAULT_NAV_MODE_ID,
  DEFAULT_THEME_PACK_ID,
  getThemePack,
  isNavModeId,
  isThemePackId,
  type NavModeId,
  type ThemePackId as DesignThemePackId,
} from "@repo/design-system";
import type { NavMode, ThemePackId as SpecThemePackId } from "../../gen/app__themes.ts";
import { plugin } from "../platform/index.vibe";

/** Current persisted full-OS theme pack, navigation mode, and OS overlay capability. */
interface ThemeBridgeStatus {
  readonly pack: SpecThemePackId;
  readonly mode: NavMode;
  readonly osOverlaysAvailable: boolean;
}

/** Port bridging the Themes state machine to native `AlphaThemeBridge` or browser storage. */
export interface ThemeBridgePort {
  getStatus(): Promise<ThemeBridgeStatus>;
  applyTheme(pack: SpecThemePackId): Promise<boolean>;
  setNavigationMode(mode: NavMode): Promise<boolean>;
}

interface NativeThemeResponse {
  readonly ok?: boolean;
  readonly activeThemeId?: string;
  readonly activeNavModeId?: string;
  readonly osOverlaysAvailable?: boolean;
}

interface NativeThemePlugin {
  getStatus(): Promise<NativeThemeResponse>;
  applyTheme(options: { readonly packId: string }): Promise<NativeThemeResponse>;
  setNavigationMode(options: { readonly modeId: string }): Promise<NativeThemeResponse>;
}

/** Bijective mapping from Quint spec theme pack variants to canonical `@repo/design-system` pack IDs. */
export const SPEC_PACK_TO_ID: Readonly<Record<SpecThemePackId, DesignThemePackId>> = {
  InkDark: "ink-dark",
  CrispLight: "crisp-light",
  TokyoNight: "tokyo-night",
  Gruvbox: "gruvbox",
  Catppuccin: "catppuccin",
  Everforest: "everforest",
};

/** Bijective mapping from canonical `@repo/design-system` pack IDs to Quint spec variants. */
export const ID_TO_SPEC_PACK: Readonly<Record<DesignThemePackId, SpecThemePackId>> = {
  "ink-dark": "InkDark",
  "crisp-light": "CrispLight",
  "tokyo-night": "TokyoNight",
  gruvbox: "Gruvbox",
  catppuccin: "Catppuccin",
  everforest: "Everforest",
};

/** Bijective mapping from Quint spec navigation mode variants to canonical IDs. */
export const SPEC_NAV_TO_ID: Readonly<Record<NavMode, NavModeId>> = {
  StockRecents: "stock-recents",
  FocusedHomeBack: "focused-home-back",
};

/** Bijective mapping from canonical navigation mode IDs to Quint spec variants. */
export const ID_TO_SPEC_NAV: Readonly<Record<NavModeId, NavMode>> = {
  "stock-recents": "StockRecents",
  "focused-home-back": "FocusedHomeBack",
};

const STORAGE_KEY_PACK = "alpha.os.themePack";
const STORAGE_KEY_NAV = "alpha.os.navMode";

function parseSpecPack(raw: string | null | undefined): SpecThemePackId {
  return raw && isThemePackId(raw) ? ID_TO_SPEC_PACK[raw] : ID_TO_SPEC_PACK[DEFAULT_THEME_PACK_ID];
}

function parseSpecNav(raw: string | null | undefined): NavMode {
  return raw && isNavModeId(raw) ? ID_TO_SPEC_NAV[raw] : ID_TO_SPEC_NAV[DEFAULT_NAV_MODE_ID];
}

/** Apply the selected curated theme pack onto `document.documentElement` so CSS OKLCH tokens update live. @throws {never} */
export function applyThemePackToDocument(pack: SpecThemePackId): void {
  if (typeof document === "undefined") return;
  const packId = SPEC_PACK_TO_ID[pack];
  const resolved = getThemePack(packId);
  const root = document.documentElement;
  root.dataset.alphaTheme = resolved.id;
  root.classList.toggle("dark", resolved.scheme === "dark");
  root.classList.toggle("light", resolved.scheme === "light");
}

/** Browser-backed theme port when running outside AOSP without `OverlayManager`. */
export function browserThemeBridgePort(): ThemeBridgePort {
  return {
    getStatus() {
      const storage = typeof localStorage !== "undefined" ? localStorage : undefined;
      return Promise.resolve({
        pack: parseSpecPack(storage?.getItem(STORAGE_KEY_PACK)),
        mode: parseSpecNav(storage?.getItem(STORAGE_KEY_NAV)),
        osOverlaysAvailable: false,
      });
    },
    applyTheme(pack) {
      if (typeof localStorage !== "undefined") {
        localStorage.setItem(STORAGE_KEY_PACK, SPEC_PACK_TO_ID[pack]);
      }
      applyThemePackToDocument(pack);
      return Promise.resolve(true);
    },
    setNavigationMode(mode) {
      if (typeof localStorage !== "undefined") {
        localStorage.setItem(STORAGE_KEY_NAV, SPEC_NAV_TO_ID[mode]);
      }
      return Promise.resolve(true);
    },
  };
}

/** Live theme port delegating to native `AlphaThemeBridge` on Android/AOSP and falling back cleanly in browsers. */
export function createLiveThemeBridgePort(): ThemeBridgePort {
  if (!Capacitor.isNativePlatform() || !Capacitor.isPluginAvailable("AlphaThemeBridge")) {
    return browserThemeBridgePort();
  }
  const bridge = plugin<NativeThemePlugin>("AlphaThemeBridge");
  return {
    async getStatus() {
      const response = await bridge.getStatus();
      return {
        pack: parseSpecPack(response.activeThemeId),
        mode: parseSpecNav(response.activeNavModeId),
        osOverlaysAvailable: Boolean(response.osOverlaysAvailable),
      };
    },
    async applyTheme(pack) {
      const response = await bridge.applyTheme({ packId: SPEC_PACK_TO_ID[pack] });
      const ok = Boolean(response.ok);
      if (ok) applyThemePackToDocument(pack);
      return ok;
    },
    async setNavigationMode(mode) {
      const response = await bridge.setNavigationMode({ modeId: SPEC_NAV_TO_ID[mode] });
      return Boolean(response.ok);
    },
  };
}
