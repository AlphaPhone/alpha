import type { Page } from "playwright";
import type { View } from "../../gen/app__shell.ts";
import type { SeenScreen } from "../../src/assistant/screen-dom.ts";
import type { AlphaSurface } from "../../src/surface.ts";
import type { pressButton } from "../fakes/phone.ts";
import type { Scene } from "../fakes/scene.ts";

/** A story as the tests cite it: `spec/app/inbox/index.md, "Story: See my mail"`. */
export type Citation = `spec/${string}.md, "Story: ${string}"`;

/** The page a flow runs: an Alpha image's, with the fake phone's plugins, or a plain browser's. */
export type Device = "phone" | "browser";

export type ControlGap =
  | { readonly kind: "ambiguous" }
  | { readonly kind: "absent"; readonly reason: "no-offer" | "not-seen" | "wrong-role" | "unbound" | "not-offered"
    | "mismatch" | "disabled-offer" | "no-action" | "not-exposed" | "refused" };

/** Ask Alpha's offer beside the touch targets in one settled frame. Only missing or ambiguous actions have viewport bounds. */
export interface ControlAudit {
  readonly surface: AlphaSurface["mode"];
  readonly view: View | "Home" | null;
  readonly status: "ok" | "protected" | "unavailable";
  readonly takesBack: boolean;
  readonly startupPrivacy?: "sign-in" | "loading";
  readonly truncated?: boolean;
  readonly namedOnly: number;
  readonly counts: Readonly<Record<"direct" | "answer" | "review" | "absent" | "ambiguous" | "ownerOnly" | "protected" | "selected" | "partial" | "disabled", number>>;
  readonly gaps: readonly (ControlGap & {
    readonly role: "press" | "fill";
    readonly behindMenu?: true;
    readonly bounds: readonly [x: number, y: number, width: number, height: number];
  })[];
}

export type AuditedTarget = { readonly element: HTMLElement; readonly kind: keyof ControlAudit["counts"] };

export const privateFileMenu = '[role="menu"][data-state="open"][data-screen-withheld][data-alpha-thin-layer="files-preview-options"]';

/** A blank read explains a private dialog or file menu only if all live targets belong to that one explicitly withheld layer. */
export function withheldDialog(seen: SeenScreen | undefined, targets: readonly AuditedTarget[], menu: Element | null = null): boolean {
  if (!seen || seen.root || seen.heading !== undefined || seen.layer !== undefined || seen.tab !== undefined
    || seen.text !== "" || seen.controls.length !== 0 || seen.partial || !targets.length) return false;
  if (menu) return menu.matches(privateFileMenu) && targets.every(({ element, kind }) =>
    kind === "protected" && element.matches('[role="menuitem"]') && element.closest('[role="menu"]') === menu);
  const layer = targets[0]?.element.closest('[data-screen-withheld][data-state="open"]:is([role="dialog"],[role="alertdialog"])');
  return !!layer && targets.every(({ element, kind }) => kind === "protected" && layer.contains(element));
}

/** An initial loading frame may precede sign-in. At least one frame must prove a live sign-in control was withheld. */
export function verifiedSignInPrivacy(steps: readonly { readonly controls: ControlAudit | null }[]): boolean {
  return steps.some(({ controls }) => controls?.startupPrivacy === "sign-in" && controls.counts.protected > 0)
    && steps.every(({ controls }, index) => controls?.status === "protected" && controls.view === null && !controls.gaps.length
      && controls.counts.ownerOnly === 0 && (controls.startupPrivacy === "sign-in"
        || (index === 0 && controls.startupPrivacy === "loading" && controls.counts.protected === 0)));
}

type LauncherView = NonNullable<ControlAudit["view"]>;
type LauncherRoute = readonly [LauncherView, ...LauncherView[]];

/** A cross-app story may be owned by one area but never show its view. Verify every shot against the declared journey. */
export function verifiedLauncherRoute(route: LauncherRoute, steps: readonly { readonly controls: ControlAudit | null }[]): boolean {
  const surface = steps[0]?.controls?.surface;
  if (surface !== "launcher" && surface !== "monolith") return false;
  let at = -1;
  for (const { controls } of steps) {
    if (!controls || controls.surface !== surface || controls.status !== "ok" || !controls.view || controls.startupPrivacy) return false;
    if (controls.view !== route[at]) {
      at++;
      if (controls.view !== route[at]) return false;
    }
  }
  return at >= 0 && at === route.length - 1;
}

/** The fake phone's own world, which the page holds: the server's world as `test/fakes/page.ts` extends it. */
export type PhoneWorld = Scene & { readonly phone: true; readonly image: true };

/** One walk through the real page, from a fresh world to the screens it shows, and the stories those screens show. */
export interface Flow {
  readonly id: string;
  readonly title: string;
  readonly stories: readonly [Citation, ...Citation[]];
  /** Why this walk needs the launcher to move between apps. The inventory lists it separately from standalone app coverage. */
  readonly requiresLauncher?: string;
  /** On a launcher-only walk outside the owning view, the ordered views the shots must show, grouping consecutive repeats. */
  readonly launcherRoute?: LauncherRoute;
  readonly device?: Device;
  /** Which page the flow walks: Alpha's own (the default), or its public site at alphaphone.dev (`apps/site`), which needs no world. */
  readonly page?: "app" | "site";
  /** The screen it is walked on, where it is not a phone's 390 by 844. */
  readonly viewport?: { readonly width: number; readonly height: number };
  /** Where the walk begins: Home, past the first launch's walkthrough (the default), the first launch itself, or a blank tab for a page outside Alpha's. */
  readonly from?: "home" | "launch" | "overlay" | "nowhere";
  /** Shapes the world the agent and the cloud answer from, before the page opens. */
  readonly world?: (world: Scene) => void;
  /** Shapes the fake phone's world in the page before it plugs in; it runs in the page, so it uses nothing from outside its own body. */
  readonly phone?: (world: PhoneWorld) => void;
  readonly run: (capture: Capture) => Promise<void>;
}

/** What crosses into the page as data. */
export type Json = string | number | boolean | null | readonly Json[] | { readonly [key: string]: Json };

/** What a flow holds while it walks. */
export interface Capture {
  readonly page: Page;
  /** The world the agent and the cloud answer this page from, live: a change shows at the page's next read. */
  readonly world: Scene;
  /** One screenshot of the page as it stands, named for what it shows. */
  readonly shot: (label: string) => Promise<void>;
  /** Past the first launch's walkthrough, to Home. */
  readonly home: () => Promise<void>;
  /** The app named on Home, opened from its tile. */
  readonly open: (app: string) => Promise<void>;
  /** The phone's Back or Home button. */
  readonly press: (button: Parameters<typeof pressButton>[0]) => Promise<void>;
  /** `change` run in the page against the fake phone's live world; it runs in the page, so it uses nothing from outside its own body but `argument`. */
  readonly onPhone: (change: (world: PhoneWorld, argument: Json) => void, argument?: Json) => Promise<void>;
}

/** A story no screen of the page shows, and why: it is built, signed or kept off the page. */
export interface Unshown {
  readonly story: Citation;
  readonly why: string;
}

/** An area's walks, its stories that no screen shows by design, and its stories the app has a screen for but never reaches. */
export interface AreaFlows {
  readonly area: string;
  readonly flows: readonly Flow[];
  readonly unshown?: readonly Unshown[];
  /** Stories the app cannot reach today: `why` names the defect, with the file and line that leave the screen unreached. */
  readonly unreachable?: readonly Unshown[];
}
