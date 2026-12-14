// spec/app/home/index.md, "Story: Open an app"; spec/app/home/index.md, "Story: See the apps on this phone"
import type { LauncherApp, NotificationShadeOutcome } from "@elizaos/os-bridges";

/** Seed the default Home record saved by the earlier Alpha launcher. */
export function saveEarlierDefaultHome(): void {
  localStorage.setItem("alpha.launcher.favorites.v1", JSON.stringify({
    version: 2,
    defaultPolicy: "alpha-apps",
    keys: "phone messages inbox calendar browser camera photos maps notes contacts files automations settings"
      .split(" ").map((app) => `alpha:${app}`),
  }));
}

/** What the fake phone's launcher holds: its apps, how it answers, and what Home asked of it. */
export interface LauncherScene {
  /** Alpha is the phone's launcher, and Android hands it the shade. */
  launcher: boolean;
  /** This page is Alpha's assistant surface. */
  assistant: boolean;
  apps: LauncherApp[];
  /** A listing fails, as when a profile is being unlocked. */
  unlisted: boolean;
  /** Each app Android refuses to open, with the code it rejects with. */
  readonly refusing: Map<string, string>;
  /** What the shade answers; "silent" never answers. */
  shade: NotificationShadeOutcome | "silent";
  /** Each package Home asked Android to open, and each it asked App info for. */
  readonly opened: string[];
  readonly infos: string[];
  /** Each window the page asked for, an app or Home, and each ticket the page said it drew. */
  readonly fronts: (string | undefined)[];
  readonly drawn: number[];
  /** Bring a window forward as Android's Recents does, and the page goes to it. */
  bringForward: (view: string | undefined) => void;
  /** The standalone Clock is installed and opens when asked; set before the page starts for its alerts to be there. */
  standalone: boolean;
  /** Each app of its own the page opened. */
  readonly siblings: string[];
  /** Exact requests reaching Android’s system chat opener, and whether it can open. */
  overlay?: { opened: boolean; readonly requests: unknown[] };
  refuseNextFinish?: boolean;
  finishedTasks: number;
  shades: number;
  /** Tell the page the apps changed, as Android's package listener does. */
  changed: () => void;
}

export function launcherScene(): LauncherScene {
  return {
    launcher: true, assistant: false, unlisted: false, refusing: new Map(), shade: "opened", opened: [], infos: [], fronts: [], drawn: [], bringForward: () => {}, standalone: false, siblings: [], finishedTasks: 0, shades: 0, changed: () => {},
    apps: [
      { packageName: "org.fixture.clock", activityName: "org.fixture.clock.Main", label: "Clock" },
      { packageName: "org.fixture.mail", activityName: "org.fixture.mail.Main", label: "Mail" },
    ],
  };
}
