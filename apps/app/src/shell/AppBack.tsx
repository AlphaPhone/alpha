// spec/app/shell/index.md, "Story: Move between Home and the apps"; spec/app/shell/index.md, "On the launcher the first page of Settings and of Workflows draws no Back, and Android's Back still leaves it"
import { Button, cn } from "@repo/ui";
import { ChevronLeft } from "lucide-react";
import { type ReactNode, type Ref, createContext, use } from "react";
import { type AppPage, type Shell, drawsAppBack } from "../../gen/app__shell.ts";
import { useMachineSelector as useShellSelector } from "../../gen/app__shell.react.ts";
import type { Canvas } from "../../gen/app__shell__keyboard.ts";
import { useMachineSelector as useCanvasSelector } from "../../gen/app__shell__keyboard.react.ts";
import { bindScreenControlVisit, claimScreenPress } from "../assistant/screen-dom.ts";
import type { Alpha } from "../runtime/ui.tsx";
import { type AlphaSurface, currentSurface } from "../surface.ts";

const SurfaceContext = createContext<AlphaSurface | undefined>(undefined);

/** Provides the resolved active `AlphaSurface` to descendant views and shell back controls. */
export function SurfaceProvider({ surface, children }: { surface: AlphaSurface; children: ReactNode }) {
  return <SurfaceContext value={surface}>{children}</SurfaceContext>;
}

/** Whether the active surface is a standalone single-view app (`surface=app`). */
export function useStandaloneAppSurface(): boolean {
  return (use(SurfaceContext) ?? currentSurface()).mode === "app";
}

const launcherOf = (canvas: Canvas | undefined) => canvas?.launcher ?? false;

const drawsOn = (launcher: boolean, page: AppPage) => (shell: Shell | undefined) => shell !== undefined && drawsAppBack(shell, launcher, page);

/** Whether Back is drawn, by whether Alpha is the launcher and which page asks: one selector each, so a header redraws only when its answer changes. */
const drawsBack: Readonly<Record<"launcher" | "app", Readonly<Record<AppPage, (shell: Shell | undefined) => boolean>>>> = {
  launcher: { FirstPage: drawsOn(true, "FirstPage"), InnerPage: drawsOn(true, "InnerPage") },
  app: { FirstPage: drawsOn(false, "FirstPage"), InnerPage: drawsOn(false, "InnerPage") },
};

function useBack(alpha: Alpha, page: AppPage): boolean {
  const launcher = useCanvasSelector(alpha.runtime, launcherOf);
  return useShellSelector(alpha.runtime, drawsBack[launcher ? "launcher" : "app"][page]);
}

/** Whether an app's first page draws its Back: never while Alpha is the launcher (`drawsAppBack`, FirstPage) or in a standalone thin app (`surface=app`). */
export function useFirstPageBack(alpha: Alpha): boolean {
  const standalone = useStandaloneAppSurface();
  const draws = useBack(alpha, "FirstPage");
  return !standalone && draws;
}

/**
 * The shell's Back control placed inside an area's own header; `className` sizes it to that header. Marked as an app's
 * `firstPage`, it is not drawn while Alpha is the launcher or in a standalone suite app (`surface=app`); Android's Back
 * still leaves. `standaloneHide` hides a root Back control only in standalone `surface=app` mode without changing
 * integrated launcher mode. `label` names it, "Back" unless the app's own header names it otherwise. `thinDestination`
 * names the next screen of an in-app Back. The launcher can bind Ask Alpha to the page's own return step with `screenBack`.
 */
export function AppBack({ alpha, className, firstPage = false, standaloneHide = false, label = "Back", thinDestination, screenBack, ref }: {
  alpha: Alpha;
  className?: string;
  firstPage?: boolean;
  standaloneHide?: boolean;
  label?: string;
  thinDestination?: string;
  screenBack?: false | {
    readonly visit: object;
    readonly press: (button: HTMLButtonElement) => Promise<false | { readonly destination: "same-view"; readonly confirmed: () => boolean }>;
  };
  ref?: Ref<HTMLButtonElement>;
}) {
  const standalone = useStandaloneAppSurface();
  const draws = useBack(alpha, firstPage ? "FirstPage" : "InnerPage");
  if (!draws || (standalone && (firstPage || standaloneHide))) return null;
  const step = standalone ? undefined : screenBack;
  return <Button variant="ghost" size="icon" aria-label={label} data-alpha-suite-control={thinDestination}
    ref={step === undefined ? ref : (button) => button ? bindScreenControlVisit(button, step && step.visit) : undefined}
    data-screen-press-receipt={step ? "" : undefined} className={cn("rounded-lg", className)}
    onClick={({ currentTarget }) => {
      if (!claimScreenPress(currentTarget, async () => step ? step.press(currentTarget) : false)) void alpha.back();
    }}><ChevronLeft /></Button>;
}
