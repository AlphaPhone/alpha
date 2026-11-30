// spec/app/browser/safariCopilot.md, "Story: Co-pilot Safari with privacy controls and owner-approved actions"
import { Banner, Button, Card, CardTitle, EmptyState, ListGroup, ListRow, Spinner, StatusDot, Switch, cn, dockClearance } from "@repo/ui";
import type { ManagedRuntime } from "effect";
import { Compass, Globe, RefreshCw, ShieldCheck, Sparkles, Wand2 } from "lucide-react";
import { useSyncExternalStore } from "react";
import type { Machine as ApprovalsMachine } from "../../gen/app__approvals.effect.vibe";
import type { Machine as CopilotMachine } from "../../gen/app__browser__safariCopilot.effect.vibe";
import { useMachine as useSafariCopilot } from "../../gen/app__browser__safariCopilot.react.ts";
import type { Machine as LayersMachine } from "../../gen/app__shell__layers.effect.vibe";
import type { ApprovalDesk } from "../approvals/approvals.vibe";
import type { SafariExtension } from "../platform/index.vibe";
import type { Time } from "../runtime/index.vibe";
import {
  SafariCopilotShelf,
  analyzeSafariActiveTab,
  proposeSafariAction,
  refreshSafariCopilot,
  updateSafariPolicy,
} from "./safariCopilot.vibe";

export interface SafariCopilotPanelProps {
  /** Browser runtime providing the Safari Co-Pilot machine, shelf, and approvals desk. */
  readonly runtime: ManagedRuntime.ManagedRuntime<CopilotMachine | SafariCopilotShelf | SafariExtension | ApprovalsMachine | ApprovalDesk | LayersMachine | Time, unknown>;
}

function hostOf(rawUrl: string | null | undefined): string {
  if (rawUrl === null || rawUrl === undefined || rawUrl === "") return "";
  return URL.parse(rawUrl)?.hostname ?? rawUrl;
}

/** Native Safari Web Extension Co-Pilot section inside Alpha's Browser area. */
export function SafariCopilotPanel({ runtime }: SafariCopilotPanelProps) {
  const copilot = useSafariCopilot(runtime);
  const shelf = runtime.runSync(SafariCopilotShelf);
  const snap = useSyncExternalStore(shelf.subscribe, shelf.snapshot, shelf.snapshot);
  const state = copilot.state;
  if (!state || !state.available) return null;

  const status = snap.status;
  const activeDomain = hostOf(status?.activeTabUrl);
  const canCheckFees = copilot.can({ type: "analyzeTab" }, "Owner");
  const canPropose = copilot.can({ type: "proposeAction", actionId: 1 }, "Owner");

  return (
    <section aria-label="Safari Co-Pilot" className={cn("mx-auto flex w-full max-w-md flex-col gap-3 px-4 pt-2", dockClearance)} data-alpha-safari-copilot="">
      <Card>
        <div className="flex items-center justify-between gap-2">
          <div className="flex items-center gap-2">
            <Compass aria-hidden className="size-4.5 text-alpha" />
            <CardTitle className="text-base">Safari Co-Pilot</CardTitle>
            <StatusDot status="ok" label="Active" />
          </div>
          <Button
            variant="ghost"
            size="icon"
            aria-label="Refresh Safari Co-Pilot"
            onClick={() => { void runtime.runPromiseExit(refreshSafariCopilot); }}
          >
            <RefreshCw className="size-4" />
          </Button>
        </div>
        <p className="text-caption text-muted-foreground">
          {status?.engine ?? "On-Device"} · {snap.pages.length} captured · privacy blocklist active
        </p>
        <div className="flex items-center justify-between gap-3 pt-1">
          <span className="text-sm text-foreground">Passive Safari capture</span>
          <Switch
            aria-label="Passive Safari capture"
            checked={state.passiveCapture}
            onCheckedChange={(checked) => {
              void runtime.runPromiseExit(updateSafariPolicy(checked, state.overlayPill));
            }}
          />
        </div>
      </Card>

      {state.hasActiveTab && (
        <Card>
          <div className="flex items-start justify-between gap-2">
            <div className="min-w-0">
              <p className="text-caption font-medium text-muted-foreground">Active Safari tab</p>
              <CardTitle className="truncate text-base">{status?.activeTabTitle ?? activeDomain}</CardTitle>
              <p className="truncate text-caption text-muted-foreground">{activeDomain}</p>
            </div>
            {state.sensitiveTab && <ShieldCheck aria-hidden className="size-5 shrink-0 text-destructive" />}
          </div>
          {state.sensitiveTab ? (
            <Banner variant="info">Protected domain: passive capture and actions are blocked.</Banner>
          ) : (
            <div className="flex flex-wrap gap-2">
              <Button
                variant="primary"
                size="sm"
                disabled={!canCheckFees}
                onClick={() => { void runtime.runPromiseExit(analyzeSafariActiveTab); }}
              >
                {state.analyzing ? <Spinner size="sm" label="Analyzing tab" /> : <Sparkles aria-hidden className="size-4" />}
                BS &amp; Fee Check
              </Button>
              <Button
                variant="secondary"
                size="sm"
                disabled={!canPropose}
                onClick={() => {
                  void runtime.runPromiseExit(proposeSafariAction({
                    kind: "extract",
                    targetDomain: activeDomain || "safari",
                    url: status?.activeTabUrl ?? undefined,
                    reason: `Extract structured details from ${status?.activeTabTitle ?? activeDomain} in Safari`,
                  }, "Owner"));
                }}
              >
                <Wand2 aria-hidden className="size-4" />
                Propose Safari action
              </Button>
            </div>
          )}
          {snap.analysis !== undefined && (
            <div className="rounded-md bg-secondary p-3 text-sm text-foreground">
              <p>{snap.analysis.answer}</p>
              <p className="mt-1 text-caption text-muted-foreground">{snap.analysis.engine}</p>
            </div>
          )}
          {snap.lastActionMessage !== "" && (
            <p role="status" className="text-caption text-muted-foreground">{snap.lastActionMessage}</p>
          )}
        </Card>
      )}

      {snap.pages.length === 0 ? (
        <EmptyState
          icon={<Globe className="size-6" />}
          title="No Safari pages captured yet"
        >
          <p>Enable Alpha Safari Extension in Safari Settings to index non-sensitive pages on device.</p>
        </EmptyState>
      ) : (
        <ListGroup>
          {snap.pages.map((page) => (
            <ListRow
              key={page.id}
              title={page.title}
              detail={page.summary}
              leading={<Globe className="text-muted-foreground" />}
              trailing={page.amountText ?? page.domain}
            />
          ))}
        </ListGroup>
      )}
      <div aria-hidden className="h-12 shrink-0" />
    </section>
  );
}
