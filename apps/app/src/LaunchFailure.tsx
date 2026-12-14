// spec/app/startup/recovery.md, "Story: See that something went wrong, and get out of it"
import { StartupFailureScreen } from "@repo/ui";
import { useCallback, useRef, useState } from "react";
import { launchPlatform } from "./platform/homeRecovery.vibe";
import { watchLaunchFailure } from "./earlyRecovery.vibe";

type Offer = Parameters<Parameters<typeof watchLaunchFailure>[0]>[0];

export function LaunchFailure({ version = String(import.meta.env.VITE_ALPHA_VERSION || "development") }: { readonly version?: string }) {
  const [offer, setOffer] = useState<Offer>();
  const stopRef = useRef<() => void>(undefined);
  const mount = useCallback((node: HTMLDivElement | null) => {
    if (!node) return;
    const end = watchLaunchFailure(setOffer);
    stopRef.current = end;
    return end;
  }, []);
  const reload = () => {
    stopRef.current?.();
    window.location.reload();
  };
  return (
    <div ref={mount} data-alpha-recovery="" className="contents">
      <StartupFailureScreen kind="FailedToStart" platform={launchPlatform()} version={version} {...offer} onReload={reload} />
    </div>
  );
}
