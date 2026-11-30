// spec/app/photos/memoryGraph.md, "Story: Index screenshots on device for Photo Graph"
import { Button, Card, CardTitle, Chip, EmptyState, Input, ListGroup, ListRow, Spinner, cn, dockClearance } from "@repo/ui";
import type { ManagedRuntime } from "effect";
import { CalendarClock, Camera, Compass, MapPin, Receipt, Search, Sparkles } from "lucide-react";
import { useState, useSyncExternalStore } from "react";
import type { MemoryFilter } from "../../gen/app__photos__memoryGraph.ts";
import { useMachine as useMemoryGraph } from "../../gen/app__photos__memoryGraph.react.ts";
import type { Machine as GraphMachine } from "../../gen/app__photos__memoryGraph.effect.vibe";
import type { PhotoGraph } from "../platform/index.vibe";
import {
  PhotoGraphShelf,
  armPhotoGraphGeofences,
  askPhotoGraphMemory,
  filterPhotoGraphRecords,
  scanPhotoGraph,
  selectPhotoGraphFilter,
} from "./memoryGraph.vibe";

export interface PhotoGraphPanelProps {
  /** Photos runtime providing the Photo Graph machine and reactive shelf. */
  readonly runtime: ManagedRuntime.ManagedRuntime<GraphMachine | PhotoGraphShelf | PhotoGraph, unknown>;
}

const filters: readonly { readonly id: MemoryFilter; readonly label: string }[] = [
  { id: "AllMemories", label: "All" },
  { id: "Places", label: "Places" },
  { id: "Deadlines", label: "Deadlines" },
  { id: "Receipts", label: "Receipts" },
  { id: "Safari", label: "Safari" },
];

/** On-device Vision OCR Photo Graph surface inside Alpha's Photos area. */
export function PhotoGraphPanel({ runtime }: PhotoGraphPanelProps) {
  const graph = useMemoryGraph(runtime);
  const shelf = runtime.runSync(PhotoGraphShelf);
  const snap = useSyncExternalStore(shelf.subscribe, shelf.snapshot, shelf.snapshot);
  const [question, setQuestion] = useState("");
  const state = graph.state;
  if (!state || !state.available) return null;

  const visible = filterPhotoGraphRecords(snap.records, state.filter);

  return (
    <div className={cn("flex min-h-0 flex-1 flex-col gap-4 overflow-y-auto px-4 pt-1", dockClearance)} data-alpha-photo-graph="">
      <Card>
        <div className="flex items-start justify-between gap-3">
          <div className="flex flex-col gap-0.5">
            <CardTitle>Photo Graph</CardTitle>
            <p className="text-caption text-muted-foreground tabular-nums">
              {snap.records.length} indexed · {snap.places.length} spots · {snap.deadlines.length} deadlines · {state.geofences} geofences
            </p>
          </div>
          {state.scanning && <Spinner size="sm" label="Scanning screenshots" />}
        </div>
        {snap.statusText !== "" && <p className="text-caption text-muted-foreground">{snap.statusText}</p>}
        <div className="flex flex-wrap gap-2">
          <Button
            variant="primary"
            size="sm"
            disabled={!graph.can({ type: "startScan" })}
            onClick={() => { void runtime.runPromiseExit(scanPhotoGraph); }}
          >
            <Camera aria-hidden className="size-4" />
            {state.scanning ? "Scanning…" : "Scan screenshots"}
          </Button>
          <Button
            variant="secondary"
            size="sm"
            disabled={!graph.can({ type: "armGeofences", requested: snap.places.length })}
            onClick={() => { void runtime.runPromiseExit(armPhotoGraphGeofences); }}
          >
            <MapPin aria-hidden className="size-4" />
            Arm geofences
          </Button>
        </div>
      </Card>

      <Card>
        <div className="flex items-center gap-2">
          <Sparkles aria-hidden className="size-4 text-alpha" />
          <CardTitle className="text-base">Ask Photo Memory</CardTitle>
        </div>
        <form
          className="flex gap-2"
          onSubmit={(event) => {
            event.preventDefault();
            if (question.trim() === "" || !graph.can({ type: "askMemory" })) return;
            void runtime.runPromiseExit(askPhotoGraphMemory(question));
          }}
        >
          <Input
            aria-label="Ask Photo Graph"
            placeholder="Where was that ramen spot or receipt deadline?"
            value={question}
            onChange={(event) => setQuestion(event.currentTarget.value)}
          />
          <Button type="submit" size="sm" disabled={question.trim() === "" || !graph.can({ type: "askMemory" })}>
            {state.asking ? <Spinner size="sm" label="Searching memory" /> : "Ask"}
          </Button>
        </form>
        {snap.answer !== undefined && (
          <div className="rounded-md bg-secondary p-3 text-sm text-foreground">
            <p>{snap.answer.answer}</p>
            <p className="mt-1 text-caption text-muted-foreground">{snap.answer.engine}</p>
          </div>
        )}
      </Card>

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
          title="No indexed memories yet"
        >
          <p>Tap Scan screenshots to index saved places, receipts, and deadlines privately on device.</p>
        </EmptyState>
      ) : (
        <ListGroup>
          {visible.map((record) => {
            const leading = record.kind === "place"
              ? <MapPin className="text-alpha" />
              : record.deadlineAt !== null
                ? <CalendarClock className="text-destructive" />
                : record.kind === "receipt"
                  ? <Receipt className="text-muted-foreground" />
                  : <Compass className="text-muted-foreground" />;
            const trailing = record.deadlineAt !== null
              ? `Due ${record.deadlineAt.slice(0, 10)}`
              : record.amountText ?? record.kind;
            return (
              <ListRow
                key={record.id}
                title={record.title}
                detail={record.summary}
                leading={leading}
                trailing={trailing}
              />
            );
          })}
        </ListGroup>
      )}
      <div aria-hidden className="h-8 shrink-0" />
    </div>
  );
}
