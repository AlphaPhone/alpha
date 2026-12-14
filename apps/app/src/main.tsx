// spec/app/platform/index.md, "Only the newest save's Alpha is drawn, once it is ready, and the one it replaces is let go after it"
import { Capacitor } from "@capacitor/core";
import { Alert, StartupFailureScreen, StartupMark } from "@repo/ui";
import { StrictMode } from "react";
import { flushSync } from "react-dom";
import { createRoot } from "react-dom/client";
import type { Booted } from "./boot.tsx";
import { single, whenFree } from "./runtime/single.ts";
import "./main.css";

if (typeof URL.parse !== "function") {
  URL.parse = (url, base) => {
    try {
      return new URL(url, base);
    } catch {
      return null;
    }
  };
}

/**
 * A launcher that shows each app in its own task moves its one page between windows, which hides the page for a moment.
 * While Android says a move is under way, no screen hears of it; once it ends, they hear only a real change.
 */
function holdMovesBack(page: HTMLElement) {
  document.addEventListener("visibilitychange", (event) => {
    if (page.dataset.alphaPageMoving !== undefined) event.stopImmediatePropagation();
    else page.dataset.alphaPageHeard = document.visibilityState;
  }, { capture: true });
}

holdMovesBack(document.documentElement);

const rootElement = document.getElementById("root");
if (!rootElement) throw new Error("Missing #root element");
const root = createRoot(rootElement);

/** Alpha's code, fetched once the mark is drawn: what the page loads before anything else shows is only the mark. */
const opening = () => Promise.all([import("./App.tsx"), import("./boot.tsx"), import("./platform/device.vibe"), import("./platform/platform.vibe")]);
type Code = Awaited<ReturnType<typeof opening>>;

let code: Code | undefined;
let latest: Booted | undefined;
let showing: Booted | undefined;

/**
 * Alpha booted over this page's platform and drawn. After a hot update of its code it is booted again over the Alpha
 * showing, drawn in its place once ready, and the one it replaced is disposed: the page does not reload, each screen
 * keeps what it holds, and its machines come from the new code.
 */
async function show([{ App }, { boot }, { native }, { browserPlatform, phonePlatform }]: Code) {
  const previous = showing;
  const phone = native();
  const alpha = boot(phone ? phonePlatform() : browserPlatform(location.origin), undefined, { requireNativeSignIn: phone, previous });
  latest = alpha;
  if (previous) await alpha.ready();
  if (alpha !== latest) return alpha.dispose();
  // eslint-disable-next-line @eslint-react/dom-no-flush-sync -- the replaced Alpha is disposed only once no mounted screen holds it
  flushSync(() => root.render(<StrictMode><App alpha={alpha} /></StrictMode>));
  showing = alpha;
  return previous?.dispose();
}

import.meta.hot?.accept(["./App.tsx", "./boot.tsx", "./platform/device.vibe", "./platform/platform.vibe"], (saved) => {
  if (code === undefined) return;
  const next = code.map((module, at) => saved[at] ?? module) as Code;
  if (typeof next[0].App !== "function" || typeof next[1].boot !== "function") return import.meta.hot?.invalidate("App.tsx or boot.tsx no longer exports App or boot");
  code = next;
  void show(next);
});

const core = new URLSearchParams(location.search).get("surface") === "core-screen" && Capacitor.isPluginAvailable("AlphaCoreScreen");
if (!core) root.render(<StrictMode><StartupMark className="fixed inset-0 z-sheet" /></StrictMode>);
if (core) {
  const { attachCoreScreen } = await import("./assistant/core-screen.vibe");
  await attachCoreScreen();
} else if (await single()) {
  try {
    code = await opening();
    await show(code);
  } catch {
    root.render(
      <StrictMode>
        <StartupFailureScreen
          kind="FailedToStart"
          platform={Capacitor.isNativePlatform() ? "android" : "web"}
          version={String(import.meta.env.VITE_ALPHA_VERSION || "development")}
          asHome={document.documentElement.hasAttribute("data-alpha-launcher")}
          onReload={() => location.reload()}
        />
      </StrictMode>,
    );
  }
} else {
  root.render(
    <StrictMode>
      <main className="flex min-h-dvh items-center justify-center bg-background p-6 pt-[max(--spacing(6),var(--alpha-safe-top))] pb-[max(--spacing(6),var(--alpha-safe-bottom))] text-foreground">
        <Alert variant="warn" className="max-w-sm">Alpha is open in another window</Alert>
      </main>
    </StrictMode>,
  );
  void whenFree().then(() => location.reload());
}
