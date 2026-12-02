import { Capacitor } from "@capacitor/core";
import { Alert, StartupFailureScreen, StartupMark } from "@repo/ui";
import { StrictMode } from "react";
import { createRoot } from "react-dom/client";
import { single, whenFree } from "./runtime/single.ts";
import { currentSurface } from "./surface.ts";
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

const root = createRoot(document.getElementById("root")!);

const surface = currentSurface();

/** An app's own task fetches its app's screen before it draws, so the app rises over Home already drawn. */
const ownScreen = () => surface.mode === "task"
  ? import("./areas.ts").then(({ mounts }) => mounts.find((mount) => mount.at === `view:${surface.view}`)?.load())
  : undefined;

/** Alpha's code, fetched once the mark is drawn: what the page loads before anything else shows is only the mark. */
const opening = () => Promise.all([import("./App.tsx"), import("./boot.tsx"), import("./platform/device.vibe"), import("./platform/platform.vibe"), ownScreen()]);

const rising = surface.mode === "task";
document.documentElement.toggleAttribute("data-alpha-task-rising", rising);
root.render(<StrictMode>{rising ? null : <StartupMark className="fixed inset-0 z-sheet" />}</StrictMode>);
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
