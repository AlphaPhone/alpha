import { Capacitor } from "@capacitor/core";
import { Alert, StartupFailureScreen, StartupMark } from "@repo/ui";
import { StrictMode } from "react";
import { createRoot } from "react-dom/client";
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

const root = createRoot(document.getElementById("root")!);

/** Alpha's code, fetched once the mark is drawn: what the page loads before anything else shows is only the mark. */
const opening = () => Promise.all([import("./App.tsx"), import("./boot.tsx"), import("./platform/device.vibe"), import("./platform/platform.vibe")]);

root.render(<StrictMode><StartupMark className="fixed inset-0 z-sheet" /></StrictMode>);
if (await single()) {
  try {
    const [{ App }, { boot }, { native }, { browserPlatform, phonePlatform }] = await opening();
    root.render(<StrictMode><App alpha={boot(native() ? phonePlatform() : browserPlatform(location.origin), undefined, native())} /></StrictMode>);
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
