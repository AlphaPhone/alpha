// spec/app/browser/safariCopilot.md, "Story: Co-pilot Safari with privacy controls and owner-approved actions"
import {
  Banner,
  Button,
  Card,
  CardTitle,
  EmptyState,
  ListGroup,
  ListRow,
  SearchField,
  Sheet,
  SheetContent,
  Spinner,
  StatusDot,
  Switch,
  cn,
  dockClearance,
} from "@repo/ui";
import { Effect, type ManagedRuntime } from "effect";
import { Check, ChevronRight, Compass, Copy, ExternalLink, Globe, RefreshCw, ShieldCheck, Sparkles, Wand2 } from "lucide-react";
import { useState, useSyncExternalStore } from "react";
import type { Machine as ApprovalsMachine } from "../../gen/app__approvals.effect.vibe";
import type { Machine as CopilotMachine } from "../../gen/app__browser__safariCopilot.effect.vibe";
import { useMachine as useSafariCopilot } from "../../gen/app__browser__safariCopilot.react.ts";
import type { Machine as LayersMachine } from "../../gen/app__shell__layers.effect.vibe";
import type { ApprovalDesk } from "../approvals/approvals.vibe";
import { Device, type SafariExtension, type SafariPageSummary, type SafariTabAnalysis } from "../platform/index.vibe";
import { From, type Time } from "../runtime/index.vibe";
import {
  SafariCopilotShelf,
  analyzeSafariActiveTab,
  openSafariUrl,
  proposeSafariAction,
  refreshSafariCopilot,
  updateSafariPolicy,
} from "./safariCopilot.vibe";

export interface SafariCopilotPanelProps {
  /** Browser runtime providing the Safari Co-Pilot machine, shelf, and approvals desk. */
  readonly runtime: ManagedRuntime.ManagedRuntime<
    CopilotMachine | SafariCopilotShelf | SafariExtension | ApprovalsMachine | ApprovalDesk | LayersMachine | Time | Device,
    unknown
  >;
}

function hostOf(rawUrl: string | null | undefined): string {
  if (rawUrl === null || rawUrl === undefined || rawUrl === "") return "";
  return URL.parse(rawUrl)?.hostname ?? rawUrl;
}

interface SafariPageDetailSheetProps {
  readonly page: SafariPageSummary | undefined;
  readonly activeTabUrl: string | null | undefined;
  readonly analysis: SafariTabAnalysis | undefined;
  readonly canCheckFees: boolean;
  readonly analyzing: boolean;
  readonly runtime: SafariCopilotPanelProps["runtime"];
  readonly onClose: () => void;
}

function SafariPageDetailSheet({
  page,
  activeTabUrl,
  analysis,
  canCheckFees,
  analyzing,
  runtime,
  onClose,
}: SafariPageDetailSheetProps) {
  const [copiedId, setCopiedId] = useState<string | null>(null);
  const isActivePage = page !== undefined && activeTabUrl !== null && activeTabUrl !== undefined && page.url === activeTabUrl;
  const copied = page !== undefined && copiedId === page.id;

  function handleCopyUrl() {
    if (page === undefined || page.url === "") return;
    void runtime.runPromiseExit(Effect.flatMap(Device, (device) => device.copyText(page.url))).then((exit) => {
      if (exit._tag === "Success" && exit.value) setCopiedId(page.id);
    });
  }

  return (
    <Sheet open={page !== undefined} onOpenChange={(open) => { if (!open) onClose(); }}>
      {page !== undefined && (
        <SheetContent title={page.title} description={page.domain || hostOf(page.url)} closeLabel="Close page details">
          <div className="flex flex-col gap-3.5 pb-2">
            <p className="text-sm leading-details text-foreground">{page.summary}</p>

            <dl className="grid grid-cols-1 gap-2 rounded-md border border-border bg-secondary p-3 text-sm">
              <div className="flex items-baseline justify-between gap-3">
                <dt className="shrink-0 text-caption font-medium text-muted-foreground">URL</dt>
                <dd className="min-w-0 truncate text-right text-foreground">{page.url}</dd>
              </div>
              {page.amountText !== null && (
                <div className="flex items-baseline justify-between gap-3">
                  <dt className="shrink-0 text-caption font-medium text-muted-foreground">Price / Fee</dt>
                  <dd className="min-w-0 truncate text-right text-foreground">{page.amountText}</dd>
                </div>
              )}
              <div className="flex items-baseline justify-between gap-3">
                <dt className="shrink-0 text-caption font-medium text-muted-foreground">Category</dt>
                <dd className="min-w-0 truncate text-right text-foreground">{page.kind}</dd>
              </div>
              {page.capturedAt !== "" && (
                <div className="flex items-baseline justify-between gap-3">
                  <dt className="shrink-0 text-caption font-medium text-muted-foreground">Captured</dt>
                  <dd className="min-w-0 truncate text-right text-foreground">{page.capturedAt.slice(0, 10)}</dd>
                </div>
              )}
            </dl>

            <div className="flex flex-wrap gap-2">
              {page.url !== "" && (
                <Button
                  variant="primary"
                  size="sm"
                  onClick={() => { void runtime.runPromiseExit(openSafariUrl(page.url)); }}
                >
                  <ExternalLink aria-hidden className="size-4" />
                  Open in Safari
                </Button>
              )}
              {page.url !== "" && (
                <Button variant="secondary" size="sm" onClick={handleCopyUrl}>
                  {copied ? <Check aria-hidden className="size-4 text-ok" /> : <Copy aria-hidden className="size-4" />}
                  {copied ? "Copied URL" : "Copy URL"}
                </Button>
              )}
              {isActivePage && canCheckFees && (
                <Button
                  variant="secondary"
                  size="sm"
                  onClick={() => { void runtime.runPromiseExit(analyzeSafariActiveTab); }}
                >
                  {analyzing ? <Spinner size="sm" label="Analyzing tab" /> : <Sparkles aria-hidden className="size-4" />}
                  BS &amp; Fee Check
                </Button>
              )}
            </div>

            {isActivePage && analysis !== undefined && (
              <div className="rounded-md border border-border bg-secondary p-3 text-sm leading-details text-foreground">
                <p className="mb-1 text-caption font-semibold text-muted-foreground">BS &amp; Fee Check</p>
                <p>{analysis.answer}</p>
                <p className="mt-1 text-caption text-muted-foreground">{analysis.engine}</p>
              </div>
            )}
          </div>
        </SheetContent>
      )}
    </Sheet>
  );
}

/** Native Safari Web Extension Co-Pilot section inside Alpha's Browser area. */
export function SafariCopilotPanel({ runtime }: SafariCopilotPanelProps) {
  const copilot = useSafariCopilot(runtime);
  const shelf = runtime.runSync(SafariCopilotShelf);
  const snap = useSyncExternalStore(shelf.subscribe, shelf.snapshot, shelf.snapshot);
  const [searchQuery, setSearchQuery] = useState("");
  const [selectedId, setSelectedId] = useState<string | null>(null);
  const state = copilot.state;
  if (!state || !state.available) return null;

  const status = snap.status;
  const activeDomain = hostOf(status?.activeTabUrl);
  const analysis = state.analyzed && snap.analysis?.ticket === state.analyzeTicket ? snap.analysis : undefined;
  const canCheckFees = copilot.can({ type: "analyzeTab" }, "Owner");
  const canPropose = copilot.can({ type: "proposeAction", actionId: 1 }, "Owner");
  const needle = searchQuery.trim().toLowerCase();
  const visiblePages = needle === ""
    ? snap.pages
    : snap.pages.filter((page) => [page.title, page.summary, page.domain, page.url, page.amountText ?? ""].join(" ").toLowerCase().includes(needle));
  const selectedPage = selectedId === null ? undefined : snap.pages.find((page) => page.id === selectedId);

  return (
    <section aria-label="Safari Co-Pilot" className={cn("mx-auto flex w-full max-w-md flex-col gap-3.5 px-4 pt-2", dockClearance)} data-alpha-safari-copilot="">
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
        <p className="text-caption text-muted-foreground tabular-nums">
          {status?.engine ?? "On-Device"} · {snap.pages.length} captured · privacy blocklist active
        </p>
        <div className="flex items-center justify-between gap-3 pt-1">
          <span className="text-sm text-foreground">Passive Safari capture</span>
          <Switch
            aria-label="Passive Safari capture"
            data-consequence="outward"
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
                  }, From.owner));
                }}
              >
                <Wand2 aria-hidden className="size-4" />
                Propose Safari action
              </Button>
            </div>
          )}
          {analysis !== undefined && (
            <div className="rounded-md bg-secondary p-3 text-sm leading-details text-foreground">
              <p>{analysis.answer}</p>
              <p className="mt-1 text-caption text-muted-foreground">{analysis.engine}</p>
            </div>
          )}
          {snap.lastActionMessage !== "" && (
            <p role="status" className="text-caption text-muted-foreground">{snap.lastActionMessage}</p>
          )}
        </Card>
      )}

      {snap.pages.length > 0 && (
        <SearchField
          aria-label="Search captured Safari pages"
          placeholder="Filter captured pages…"
          value={searchQuery}
          onValueChange={setSearchQuery}
          clearLabel="Clear Safari search"
        />
      )}

      {visiblePages.length === 0 ? (
        <EmptyState
          icon={<Globe className="size-6" />}
          title={searchQuery.trim() !== "" ? "No matching Safari pages" : "No Safari pages captured yet"}
        >
          <p>
            {searchQuery.trim() !== ""
              ? "Try another keyword or clear the filter."
              : "Enable Alpha Safari Extension in Safari Settings to index non-sensitive pages on device."}
          </p>
        </EmptyState>
      ) : (
        <ListGroup>
          {visiblePages.map((page) => (
            <ListRow
              key={page.id}
              title={page.title}
              detail={page.summary}
              leading={(
                <span className="flex size-10 shrink-0 items-center justify-center rounded-frame border border-border bg-secondary">
                  <Globe className="size-4.5 text-alpha" />
                </span>
              )}
              trailing={(
                <>
                  <span className="max-w-28 truncate text-caption text-muted-foreground">{page.amountText ?? page.domain}</span>
                  <ChevronRight aria-hidden className="size-4 text-muted-foreground" />
                </>
              )}
              onClick={() => setSelectedId(page.id)}
            />
          ))}
        </ListGroup>
      )}

      <SafariPageDetailSheet
        page={selectedPage}
        activeTabUrl={status?.activeTabUrl}
        analysis={analysis}
        canCheckFees={canCheckFees}
        analyzing={state.analyzing}
        runtime={runtime}
        onClose={() => setSelectedId(null)}
      />
      <div aria-hidden className="h-12 shrink-0" />
    </section>
  );
}
