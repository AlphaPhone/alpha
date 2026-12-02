// spec/app/photos/memoryGraph.md, "Story: Index screenshots on device for Photo Graph"
import {
  Banner,
  Button,
  Card,
  CardTitle,
  Chip,
  Dialog,
  DialogContent,
  DialogTitle,
  EmptyState,
  Input,
  ListGroup,
  ListRow,
  Progress,
  SearchField,
  Sheet,
  SheetContent,
  Spinner,
  cn,
  dockClearance,
} from "@repo/ui";
import { Effect, type ManagedRuntime } from "effect";
import {
  CalendarClock,
  Camera,
  Check,
  ChevronRight,
  Compass,
  Copy,
  Cpu,
  ExternalLink,
  ImagePlus,
  Layers,
  MapPin,
  Receipt,
  RefreshCw,
  RotateCcw,
  Search,
  Settings,
  Sparkles,
  Square,
  Trash2,
  WandSparkles,
} from "lucide-react";
import { useState, useSyncExternalStore } from "react";
import type { MemoryFilter } from "../../gen/app__photos__memoryGraph.ts";
import { useMachine as useMemoryGraph } from "../../gen/app__photos__memoryGraph.react.ts";
import type { Machine as GraphMachine } from "../../gen/app__photos__memoryGraph.effect.vibe";
import {
  Device,
  type PhotoGraph,
  type PhotoGraphAnswer,
  type PhotoGraphInsights,
  type PhotoGraphRecord,
  type PhotoGraphSimilarMatch,
} from "../platform/index.vibe";
import {
  PhotoGraphShelf,
  appleMapsUrlForRecord,
  armPhotoGraphGeofences,
  askPhotoGraphMemory,
  cancelPhotoGraphScan,
  deletePhotoGraphRecord,
  enrichPhotoMemoriesWithAI,
  filterPhotoGraphRecords,
  findSimilarPhotoMemories,
  openPhotoGraphSettings,
  openPhotoGraphUrl,
  pickPhotoGraphImages,
  refreshPhotoGraph,
  resetSkippedPhotoGraphAssets,
  scanPhotoGraph,
  searchPhotoGraphMemory,
  selectMorePhotoGraphPhotos,
  selectPhotoGraphFilter,
  setPhotoGraphScope,
} from "./memoryGraph.vibe";

export interface PhotoGraphPanelProps {
  /** Photos runtime providing the Photo Graph machine, reactive shelf, and native services. */
  readonly runtime: ManagedRuntime.ManagedRuntime<GraphMachine | PhotoGraphShelf | PhotoGraph | Device, unknown>;
}

const filters: readonly { readonly id: MemoryFilter; readonly label: string }[] = [
  { id: "AllMemories", label: "All" },
  { id: "Places", label: "Places" },
  { id: "Deadlines", label: "Deadlines" },
  { id: "Receipts", label: "Receipts" },
  { id: "Safari", label: "Safari" },
];

const listPageSize = 80;

function MemoryKindIcon({ record }: { readonly record: PhotoGraphRecord }) {
  if (record.kind === "place" || record.placeName !== null) return <MapPin className="size-5 text-alpha" />;
  if (record.deadlineAt !== null && record.deadlineAt !== "") return <CalendarClock className="size-5 text-destructive" />;
  if (record.kind === "receipt") return <Receipt className="size-5 text-muted-foreground" />;
  return <Compass className="size-5 text-muted-foreground" />;
}

function MemoryThumbnail({ record }: { readonly record: PhotoGraphRecord }) {
  const [failedUrl, setFailedUrl] = useState<string | null>(null);
  const src = record.thumbnailUrl;
  const showImage = src !== null && src !== "" && failedUrl !== src;
  return (
    <span className="relative flex h-17 w-13 shrink-0 items-center justify-center overflow-hidden rounded-frame border border-border bg-secondary">
      {showImage ? (
        <img
          src={src}
          alt=""
          loading="lazy"
          decoding="async"
          className="size-full object-cover"
          onError={() => setFailedUrl(src)}
        />
      ) : (
        <MemoryKindIcon record={record} />
      )}
    </span>
  );
}

function MemoryMetadata({ record }: { readonly record: PhotoGraphRecord }) {
  const rows: Array<{ readonly label: string; readonly value: string }> = [];
  if (record.placeName !== null) rows.push({ label: "Place", value: record.placeName });
  if (record.merchant !== null) rows.push({ label: "Merchant", value: record.merchant });
  if (record.amountText !== null) rows.push({ label: "Amount", value: record.amountText });
  if (record.deadlineAt !== null && record.deadlineAt !== "") rows.push({ label: "Deadline", value: record.deadlineAt.slice(0, 10) });
  if (record.url !== null) rows.push({ label: "Link", value: record.url });
  const sourceLabel = record.source === "safariPage" || record.source === "safari_page"
    ? "Safari"
    : record.source === "photo"
      ? "Photo"
      : "Screenshot";
  rows.push({ label: "Source", value: `${sourceLabel} · ${record.kind}` });
  if (record.capturedAt !== "") rows.push({ label: "Captured", value: record.capturedAt.slice(0, 10) });

  return (
    <dl className="grid grid-cols-1 gap-2 rounded-md border border-border bg-secondary p-3 text-sm">
      {rows.map((row) => (
        <div key={row.label} className="flex items-baseline justify-between gap-3">
          <dt className="shrink-0 text-caption font-medium text-muted-foreground">{row.label}</dt>
          <dd className="min-w-0 truncate text-right text-foreground">{row.value}</dd>
        </div>
      ))}
    </dl>
  );
}

interface PhotoGraphDetailSheetProps {
  readonly record: PhotoGraphRecord | undefined;
  readonly runtime: PhotoGraphPanelProps["runtime"];
  readonly onSelectRecord: (next: PhotoGraphRecord) => void;
  readonly onClose: () => void;
}

function PhotoGraphDetailSheet({ record, runtime, onSelectRecord, onClose }: PhotoGraphDetailSheetProps) {
  const [failedFullUrl, setFailedFullUrl] = useState<string | null>(null);
  const [lightboxOpen, setLightboxOpen] = useState(false);
  const [copiedId, setCopiedId] = useState<string | null>(null);
  const [deleting, setDeleting] = useState(false);
  const [similarState, setSimilarState] = useState<{
    readonly forId: string;
    readonly loading: boolean;
    readonly matches: readonly PhotoGraphSimilarMatch[];
  } | null>(null);

  const imageSrc = record === undefined ? null : (record.fullImageUrl ?? record.thumbnailUrl);
  const showImage = imageSrc !== null && imageSrc !== "" && failedFullUrl !== imageSrc;
  const mapsUrl = record === undefined ? null : appleMapsUrlForRecord(record);
  const ocrText = record?.rawText?.trim() ?? "";
  const copySource = ocrText !== "" ? ocrText : (record?.summary ?? "");
  const copied = record !== undefined && copiedId === record.id;
  const activeSimilar = record !== undefined && similarState?.forId === record.id ? similarState : null;
  const displayTags = (record?.tags ?? []).filter(
    (tag) => tag !== record?.kind && tag !== "geo-candidate" && tag !== "visual" && tag !== "geo-photo",
  ).slice(0, 6);

  function handleCopy() {
    if (record === undefined || copySource === "") return;
    void runtime.runPromiseExit(Effect.flatMap(Device, (device) => device.copyText(copySource))).then((exit) => {
      if (exit._tag === "Success" && exit.value) setCopiedId(record.id);
    });
  }

  function handleFindSimilar() {
    if (record === undefined || activeSimilar?.loading === true) return;
    const targetId = record.id;
    setSimilarState({ forId: targetId, loading: true, matches: [] });
    void runtime.runPromiseExit(findSimilarPhotoMemories(targetId, 6)).then((exit) => {
      const matches = exit._tag === "Success" ? exit.value : [];
      setSimilarState({ forId: targetId, loading: false, matches });
    });
  }

  function handleDelete() {
    if (record === undefined || deleting) return;
    setDeleting(true);
    void runtime.runPromiseExit(deletePhotoGraphRecord(record.id)).finally(() => {
      setDeleting(false);
      setLightboxOpen(false);
      onClose();
    });
  }

  return (
    <>
      <Sheet open={record !== undefined} onOpenChange={(open) => { if (!open) { setLightboxOpen(false); onClose(); } }}>
        {record !== undefined && (
          <SheetContent title={record.title} closeLabel="Close memory details">
            <div className="flex flex-col gap-3.5 pb-2">
              {showImage && (
                <button
                  type="button"
                  aria-label="View full original image"
                  className="overflow-hidden rounded-lg border border-border bg-secondary focus-visible:outline-focus focus-visible:outline-offset-focus"
                  onClick={() => setLightboxOpen(true)}
                >
                  <img
                    src={imageSrc}
                    alt={record.title}
                    decoding="async"
                    className="max-h-80 w-full object-contain"
                    onError={() => setFailedFullUrl(imageSrc)}
                  />
                </button>
              )}

              <p className="text-sm leading-details text-foreground">{record.summary}</p>

              {displayTags.length > 0 && (
                <div className="flex flex-wrap gap-1.5">
                  {displayTags.map((tag) => (
                    <span
                      key={tag}
                      className="rounded-full border border-border bg-secondary px-2.5 py-0.5 text-caption text-muted-foreground"
                    >
                      {tag}
                    </span>
                  ))}
                </div>
              )}

              <MemoryMetadata record={record} />

              <div className="flex flex-wrap gap-2">
                {mapsUrl !== null && (
                  <Button
                    variant="primary"
                    size="sm"
                    onClick={() => { void runtime.runPromiseExit(openPhotoGraphUrl(mapsUrl)); }}
                  >
                    <MapPin aria-hidden className="size-4" />
                    Open in Maps
                  </Button>
                )}
                {record.url !== null && (
                  <Button
                    variant="secondary"
                    size="sm"
                    onClick={() => {
                      const target = record.url;
                      if (target !== null) void runtime.runPromiseExit(openPhotoGraphUrl(target));
                    }}
                  >
                    <ExternalLink aria-hidden className="size-4" />
                    Open URL
                  </Button>
                )}
                <Button
                  variant="secondary"
                  size="sm"
                  loading={activeSimilar?.loading === true}
                  onClick={handleFindSimilar}
                >
                  <Layers aria-hidden className="size-4" />
                  Find similar
                </Button>
                {copySource !== "" && (
                  <Button variant="secondary" size="sm" onClick={handleCopy}>
                    {copied ? <Check aria-hidden className="size-4 text-ok" /> : <Copy aria-hidden className="size-4" />}
                    {copied ? "Copied" : "Copy text"}
                  </Button>
                )}
                <Button variant="destructive" size="sm" loading={deleting} onClick={handleDelete}>
                  <Trash2 aria-hidden className="size-4" />
                  Delete
                </Button>
              </div>

              {activeSimilar !== null && !activeSimilar.loading && (
                <div className="flex flex-col gap-2">
                  <h4 className="text-caption font-semibold text-muted-foreground">
                    {activeSimilar.matches.length > 0 ? "Visually & semantically similar" : "No similar memories found yet"}
                  </h4>
                  {activeSimilar.matches.length > 0 && (
                    <div className="flex gap-2.5 overflow-x-auto pb-1">
                      {activeSimilar.matches.map((match) => (
                        <button
                          key={match.record.id}
                          type="button"
                          className="flex w-24 shrink-0 flex-col gap-1 rounded-md border border-border bg-secondary p-1.5 text-left"
                          onClick={() => onSelectRecord(match.record)}
                        >
                          <span className="flex h-24 w-full items-center justify-center overflow-hidden rounded bg-background">
                            {match.record.thumbnailUrl !== null ? (
                              <img
                                src={match.record.thumbnailUrl}
                                alt=""
                                loading="lazy"
                                className="size-full object-cover"
                              />
                            ) : (
                              <MemoryKindIcon record={match.record} />
                            )}
                          </span>
                          <span className="truncate text-caption font-medium text-foreground">{match.record.title}</span>
                          <span className="text-caption text-muted-foreground">
                            {match.matchKind === "visual" ? "Visual" : "Related"}
                          </span>
                        </button>
                      ))}
                    </div>
                  )}
                </div>
              )}

              {ocrText !== "" && (
                <div className="flex flex-col gap-1.5">
                  <h4 className="text-caption font-semibold text-muted-foreground">Extracted OCR text</h4>
                  <pre className="max-h-56 overflow-y-auto rounded-md border border-border bg-secondary p-3 font-mono text-xs leading-details whitespace-pre-wrap break-words text-foreground">
                    {ocrText}
                  </pre>
                </div>
              )}
            </div>
          </SheetContent>
        )}
      </Sheet>

      <Dialog open={lightboxOpen && showImage && record !== undefined} onOpenChange={setLightboxOpen}>
        {record !== undefined && showImage && (
          <DialogContent aria-describedby={undefined} className="max-w-lg p-3">
            <DialogTitle className="truncate pr-8 text-base">{record.title}</DialogTitle>
            <div className="overflow-y-auto rounded-md bg-secondary">
              <img src={imageSrc} alt={record.title} className="max-h-96 w-full object-contain" />
            </div>
            <div className="flex justify-end">
              <Button variant="secondary" size="sm" onClick={() => setLightboxOpen(false)}>Close</Button>
            </div>
          </DialogContent>
        )}
      </Dialog>
    </>
  );
}

function scanButtonLabel(remainingUnindexed: number, screenshotsOnly: boolean): string {
  if (remainingUnindexed <= 0) return screenshotsOnly ? "Scan screenshots" : "Scan all photos";
  return `Scan all (${remainingUnindexed} left)`;
}

function PhotoAccessNotice({
  access,
  totalInLibrary,
  scopePlural,
  busy,
  runtime,
}: {
  readonly access: "full" | "limited" | "denied" | "notDetermined";
  readonly totalInLibrary: number;
  readonly scopePlural: string;
  readonly busy: boolean;
  readonly runtime: PhotoGraphPanelProps["runtime"];
}) {
  if (access === "limited") {
    return (
      <Banner variant="info">
        <div className="flex flex-col gap-2">
          <p className="text-xs leading-details">
            Limited Photos access · {totalInLibrary} {scopePlural} accessible.
          </p>
          <div className="flex flex-wrap gap-2">
            <Button
              variant="primary"
              size="sm"
              disabled={busy}
              onClick={() => { void runtime.runPromiseExit(selectMorePhotoGraphPhotos); }}
            >
              <ImagePlus aria-hidden className="size-3.5" />
              Select more photos
            </Button>
            <Button
              variant="secondary"
              size="sm"
              onClick={() => { void runtime.runPromiseExit(openPhotoGraphSettings); }}
            >
              <Settings aria-hidden className="size-3.5" />
              Full access
            </Button>
          </div>
        </div>
      </Banner>
    );
  }
  if (access === "denied") {
    return (
      <Banner variant="info">
        <div className="flex flex-wrap items-center justify-between gap-2">
          <p className="text-xs leading-details">
            Photos library access is off. Pick photos anytime, or allow Full Access in Settings.
          </p>
          <Button
            variant="secondary"
            size="sm"
            onClick={() => { void runtime.runPromiseExit(openPhotoGraphSettings); }}
          >
            <Settings aria-hidden className="size-3.5" />
            Open Settings
          </Button>
        </div>
      </Banner>
    );
  }
  return null;
}

const quickAskPrompts: readonly { readonly label: string; readonly prompt: string }[] = [
  { label: "Saved spots", prompt: "What food, coffee, or travel spots did I save?" },
  { label: "Receipt spend", prompt: "How much have I spent across my saved receipts?" },
  { label: "Expiring returns", prompt: "Any return windows or deadlines coming up soon?" },
  { label: "Tickets & flights", prompt: "Show my saved tickets, flights, or reservations" },
];

function PhotoInsightsStrip({
  insights,
  enriching,
  busy,
  runtime,
}: {
  readonly insights: PhotoGraphInsights | undefined;
  readonly enriching: boolean;
  readonly busy: boolean;
  readonly runtime: PhotoGraphPanelProps["runtime"];
}) {
  if (insights === undefined) return null;
  return (
    <div className="flex flex-wrap items-center gap-1.5">
      <span className="inline-flex items-center gap-1 rounded-full bg-secondary px-2.5 py-1 text-caption font-medium text-foreground">
        <Cpu aria-hidden className="size-3.5 text-alpha" />
        {insights.appleIntelligenceAvailable ? "Apple Intelligence" : "Vision + Semantic AI"}
      </span>
      {insights.receiptCount > 0 && (
        <span className="inline-flex items-center gap-1 rounded-full border border-border bg-secondary px-2.5 py-1 text-caption font-medium tabular-nums text-foreground">
          <Receipt aria-hidden className="size-3.5 text-muted-foreground" />
          {insights.receiptCount} receipts · {insights.totalSpendFormatted}
        </span>
      )}
      {insights.vectorIndexedCount > 0 && (
        <span className="inline-flex items-center gap-1 rounded-full border border-border bg-secondary px-2.5 py-1 text-caption tabular-nums text-muted-foreground">
          <Sparkles aria-hidden className="size-3.5 text-alpha" />
          {insights.vectorIndexedCount} semantic
        </span>
      )}
      {insights.appleIntelligenceAvailable && insights.totalCount > 0 && (
        <Button
          variant="ghost"
          size="sm"
          disabled={busy || enriching}
          onClick={() => { void runtime.runPromiseExit(enrichPhotoMemoriesWithAI(15)); }}
        >
          <WandSparkles aria-hidden className="size-3.5" />
          {enriching ? "Cleaning…" : "AI Clean"}
        </Button>
      )}
    </div>
  );
}

function AskPhotoMemoryCard({
  question,
  setQuestion,
  asking,
  canAsk,
  answer,
  runtime,
  onSelectRecord,
}: {
  readonly question: string;
  readonly setQuestion: (next: string) => void;
  readonly asking: boolean;
  readonly canAsk: (question: string) => boolean;
  readonly answer: PhotoGraphAnswer | undefined;
  readonly runtime: PhotoGraphPanelProps["runtime"];
  readonly onSelectRecord: (record: PhotoGraphRecord) => void;
}) {
  function submitPrompt(raw: string) {
    const trimmed = raw.trim();
    if (!canAsk(trimmed)) return;
    setQuestion(trimmed);
    void runtime.runPromiseExit(askPhotoGraphMemory(trimmed));
  }

  const cited = answer?.citedRecords ?? [];
  return (
    <Card>
      <div className="flex items-center gap-2">
        <Sparkles aria-hidden className="size-4 text-alpha" />
        <CardTitle className="text-base">Ask Photo Memory</CardTitle>
      </div>
      <form
        className="flex gap-2"
        onSubmit={(event) => {
          event.preventDefault();
          submitPrompt(question);
        }}
      >
        <Input
          aria-label="Ask Photo Graph"
          placeholder="Ask about spots, spending, returns, or photos…"
          value={question}
          onChange={(event) => setQuestion(event.currentTarget.value)}
        />
        <Button type="submit" size="sm" disabled={!canAsk(question.trim())}>
          {asking ? <Spinner size="sm" label="Searching memory" /> : "Ask"}
        </Button>
      </form>
      <div className="flex flex-wrap gap-1.5">
        {quickAskPrompts.map((item) => (
          <Chip
            key={item.label}
            pressed={false}
            disabled={!canAsk(item.prompt)}
            onPressedChange={() => submitPrompt(item.prompt)}
          >
            {item.label}
          </Chip>
        ))}
      </div>
      {answer !== undefined && (
        <div className="flex flex-col gap-2.5 rounded-md bg-secondary p-3 text-sm leading-details text-foreground">
          <p className="whitespace-pre-line">{answer.answer}</p>
          <p className="text-caption text-muted-foreground">{answer.engine}</p>
          {cited.length > 0 && (
            <div className="flex gap-2 overflow-x-auto pt-1">
              {cited.slice(0, 6).map((rec) => (
                <button
                  key={rec.id}
                  type="button"
                  className="flex w-28 shrink-0 flex-col gap-1 rounded-md border border-border bg-background p-1.5 text-left"
                  onClick={() => onSelectRecord(rec)}
                >
                  <span className="flex h-20 w-full items-center justify-center overflow-hidden rounded bg-secondary">
                    {rec.thumbnailUrl !== null ? (
                      <img src={rec.thumbnailUrl} alt="" loading="lazy" className="size-full object-cover" />
                    ) : (
                      <MemoryKindIcon record={rec} />
                    )}
                  </span>
                  <span className="truncate text-caption font-medium text-foreground">{rec.title}</span>
                  {(rec.amountText !== null || rec.placeName !== null) && (
                    <span className="truncate text-caption text-muted-foreground">
                      {rec.amountText ?? rec.placeName}
                    </span>
                  )}
                </button>
              ))}
            </div>
          )}
        </div>
      )}
    </Card>
  );
}

/** On-device Vision OCR Photo Graph surface inside Alpha's Photos area. */
export function PhotoGraphPanel({ runtime }: PhotoGraphPanelProps) {
  const graph = useMemoryGraph(runtime);
  const shelf = runtime.runSync(PhotoGraphShelf);
  const snap = useSyncExternalStore(shelf.subscribe, shelf.snapshot, shelf.snapshot);
  const [question, setQuestion] = useState("");
  const [searchQuery, setSearchQuery] = useState("");
  const [selectedRecord, setSelectedRecord] = useState<PhotoGraphRecord | null>(null);
  const [visibleLimit, setVisibleLimit] = useState(listPageSize);
  const state = graph.state;
  if (!state || !state.available) return null;

  const busy = state.scanning || snap.pickingPhotos || snap.scanProgress?.isScanning === true;
  const visible = filterPhotoGraphRecords(snap.records, state.filter, searchQuery);
  const rendered = visible.slice(0, visibleLimit);
  const remainingRows = Math.max(0, visible.length - rendered.length);
  const activeDetail = selectedRecord === null
    ? undefined
    : (snap.records.find((item) => item.id === selectedRecord.id) ?? selectedRecord);
  const indexedCount = Math.max(snap.totalIndexed, snap.records.length);
  const progress = snap.scanProgress;
  const hasKnownBatch = progress !== undefined && progress.batchTotal > 0;
  const scopePlural = snap.screenshotsOnly ? "screenshots" : "photos";
  const statsParts = [
    `${indexedCount} indexed`,
    `${snap.places.length} spots`,
    `${snap.deadlines.length} deadlines`,
  ];
  if (snap.remainingUnindexed > 0) statsParts.push(`${snap.remainingUnindexed} left`);

  return (
    <div className={cn("flex min-h-0 flex-1 flex-col gap-3.5 overflow-y-auto px-4 pt-1", dockClearance)} data-alpha-photo-graph="">
      <Card>
        <div className="flex items-start justify-between gap-2">
          <div className="min-w-0 flex-1 flex-col gap-0.5">
            <CardTitle>Photo Graph</CardTitle>
            <p className="mt-0.5 text-caption text-muted-foreground tabular-nums">{statsParts.join(" · ")}</p>
          </div>
          {busy ? (
            <Spinner size="sm" label="Indexing photos" />
          ) : (
            <Button
              variant="ghost"
              size="icon"
              aria-label="Refresh Photo Graph"
              onClick={() => { void runtime.runPromiseExit(refreshPhotoGraph); }}
            >
              <RefreshCw className="size-4" />
            </Button>
          )}
        </div>

        <PhotoInsightsStrip insights={snap.insights} enriching={snap.enriching} busy={busy} runtime={runtime} />

        <div role="group" aria-label="Scan library scope" className="flex flex-wrap gap-2">
          <Chip
            pressed={snap.screenshotsOnly}
            disabled={busy}
            onPressedChange={() => { void runtime.runPromiseExit(setPhotoGraphScope(true)); }}
          >
            Screenshots
          </Chip>
          <Chip
            pressed={!snap.screenshotsOnly}
            disabled={busy}
            onPressedChange={() => { void runtime.runPromiseExit(setPhotoGraphScope(false)); }}
          >
            All photos
          </Chip>
        </div>

        <PhotoAccessNotice
          access={snap.photoAccess}
          totalInLibrary={snap.totalInLibrary}
          scopePlural={scopePlural}
          busy={busy}
          runtime={runtime}
        />

        {busy && (
          <div className="flex flex-col gap-1.5">
            <Progress
              aria-label="Photo scan progress"
              value={hasKnownBatch ? progress.scannedInBatch : null}
              max={hasKnownBatch ? progress.batchTotal : 100}
            />
            <p role="status" className="text-caption text-muted-foreground tabular-nums">
              {progress !== undefined && progress.statusText !== ""
                ? progress.statusText
                : hasKnownBatch
                  ? `Scanned ${progress.scannedInBatch} of ${progress.batchTotal} · ${progress.newlyIndexed} indexed`
                  : `Indexing ${scopePlural}…`}
            </p>
          </div>
        )}

        {!busy && snap.statusText !== "" && (
          <p role="status" className="text-caption text-muted-foreground">{snap.statusText}</p>
        )}

        <div className="flex flex-wrap gap-2">
          {busy ? (
            <Button
              variant="destructive"
              size="sm"
              onClick={() => { void runtime.runPromiseExit(cancelPhotoGraphScan); }}
            >
              <Square aria-hidden className="size-3.5" />
              Stop scan
            </Button>
          ) : (
            <>
              <Button
                variant="primary"
                size="sm"
                disabled={!graph.can({ type: "startScan" })}
                onClick={() => { void runtime.runPromiseExit(scanPhotoGraph); }}
              >
                <Camera aria-hidden className="size-4" />
                {scanButtonLabel(snap.remainingUnindexed, snap.screenshotsOnly)}
              </Button>
              <Button
                variant="secondary"
                size="sm"
                onClick={() => { void runtime.runPromiseExit(pickPhotoGraphImages); }}
              >
                <ImagePlus aria-hidden className="size-4" />
                Pick photos
              </Button>
            </>
          )}
          {snap.places.length > 0 && (
            <Button
              variant="secondary"
              size="sm"
              disabled={!graph.can({ type: "armGeofences", requested: snap.places.length })}
              onClick={() => { void runtime.runPromiseExit(armPhotoGraphGeofences); }}
            >
              <MapPin aria-hidden className="size-4" />
              Arm geofences
            </Button>
          )}
          {!busy && snap.skippedCount > 0 && (
            <Button
              variant="ghost"
              size="sm"
              onClick={() => { void runtime.runPromiseExit(resetSkippedPhotoGraphAssets); }}
            >
              <RotateCcw aria-hidden className="size-3.5" />
              Re-scan skipped ({snap.skippedCount})
            </Button>
          )}
        </div>
      </Card>

      <AskPhotoMemoryCard
        question={question}
        setQuestion={setQuestion}
        asking={state.asking}
        canAsk={(prompt) => graph.can({ type: "askMemory", question: prompt })}
        answer={state.answered && snap.answer?.ticket === state.askTicket ? snap.answer.value : undefined}
        runtime={runtime}
        onSelectRecord={(rec) => setSelectedRecord(rec)}
      />

      <SearchField
        aria-label="Search Photo Graph memories"
        placeholder="Semantic search: ramen, beach, receipts, OCR…"
        value={searchQuery}
        onValueChange={(next) => {
          setSearchQuery(next);
          void runtime.runPromiseExit(searchPhotoGraphMemory(next));
        }}
        clearLabel="Clear memory search"
      />

      <div role="group" aria-label="Memory categories" className="flex flex-wrap gap-2">
        {filters.map((item) => (
          <Chip
            key={item.id}
            pressed={state.filter === item.id}
            onPressedChange={() => { void runtime.runPromiseExit(selectPhotoGraphFilter(item.id)); }}
          >
            {item.label}
          </Chip>
        ))}
      </div>

      {visible.length === 0 ? (
        <EmptyState
          icon={<Search className="size-7" />}
          title={searchQuery.trim() !== "" ? "No matching memories" : "No indexed memories yet"}
        >
          <p>
            {searchQuery.trim() !== ""
              ? "Try a different keyword or clear the search filter."
              : "Scan your library or tap Pick photos to index places, receipts, and notes privately on device."}
          </p>
        </EmptyState>
      ) : (
        <>
          <ListGroup>
            {rendered.map((record) => {
              const trailingText = record.deadlineAt !== null && record.deadlineAt !== ""
                ? `Due ${record.deadlineAt.slice(0, 10)}`
                : record.amountText ?? record.placeName ?? record.kind;
              return (
                <ListRow
                  key={record.id}
                  title={record.title}
                  detail={record.summary}
                  leading={<MemoryThumbnail record={record} />}
                  trailing={(
                    <>
                      <span className="max-w-28 truncate text-caption text-muted-foreground">{trailingText}</span>
                      <ChevronRight aria-hidden className="size-4 text-muted-foreground" />
                    </>
                  )}
                  onClick={() => setSelectedRecord(record)}
                />
              );
            })}
          </ListGroup>
          {remainingRows > 0 && (
            <Button
              variant="secondary"
              size="sm"
              className="self-center"
              onClick={() => setVisibleLimit((prev) => prev + listPageSize)}
            >
              Show more ({remainingRows} remaining)
            </Button>
          )}
        </>
      )}

      <PhotoGraphDetailSheet
        record={activeDetail}
        runtime={runtime}
        onSelectRecord={(rec) => setSelectedRecord(rec)}
        onClose={() => setSelectedRecord(null)}
      />
      <div aria-hidden className="h-8 shrink-0" />
    </div>
  );
}
