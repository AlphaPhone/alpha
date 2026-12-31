import { ChevronLeft, Download, Star, Trash2, X } from "lucide-react";
import { type Ref, useMemo, useState } from "react";
import { cn, focusRing } from "../../lib/cn.ts";
import { dockClearance } from "../../lib/styles.ts";
import { Button } from "../Button.tsx";
import { ChoiceSelect, type ChoiceSelectProps } from "../ChoiceSelect.tsx";
import { Label } from "../Label.tsx";
import { Select, SelectContent, SelectItem, SelectTrigger } from "../Select.tsx";
import { Spinner } from "../Spinner.tsx";
import { Tabs, TabsContent, TabsList, TabsTrigger } from "../Tabs.tsx";

export interface BrowserLibraryEntry {
  url: string;
  title?: string;
}

export interface BrowserHistoryRange {
  /** Names the range. */
  id: string;
  /** What the time range picker says. */
  label: string;
}

type LibraryRetry = { readonly ref: Ref<HTMLButtonElement>; readonly visit: string };

export interface BrowserLibraryProps {
  /** The list showing, Bookmarks or History. */
  section: BrowserLibrarySection;
  /** Shows the other list; absent while it cannot be picked. */
  onSection?: (section: BrowserLibrarySection) => void;
  bookmarks: readonly BrowserLibraryEntry[];
  history: readonly BrowserLibraryEntry[];
  loading: boolean;
  failed: boolean;
  onBack: () => void;
  /** The current Browser visit and the read drawn in its active library panel. */
  thin?: {
    readonly returnTo: "browser-blank" | "browser-page";
    readonly backRef: Ref<HTMLButtonElement>;
    readonly visit: string;
    readonly read?: string;
    readonly retry?: LibraryRetry;
  };
  onDownloads: () => void;
  onOpen: (url: string) => void;
  onRemoveBookmark?: (entry: BrowserLibraryEntry) => void;
  onRemoveHistory?: (entry: BrowserLibraryEntry) => void;
  /** The time ranges history can be cleared over, the first chosen at first. */
  historyRanges?: readonly BrowserHistoryRange[];
  /** Allows Ask Alpha to pick the draft range on a non-sensitive launcher page. */
  askHistoryRange?: boolean;
  /** Clears history over the chosen range; absent while history cannot be cleared. */
  onClearHistory?: (range: string) => void;
  /** Asks to clear every kind of browsing data; absent while that cannot be asked. */
  onResetData?: () => void;
  onRetry?: () => void;
}

const sections = ["Bookmarks", "History"] as const;
const rangeLabel = "Time range";
const rangeTrigger = {
  id: "alpha-history-range",
  className: "h-auto min-h-11 w-auto min-w-32.5 flex-1 rounded-md bg-background px-3 text-base",
};

/** One of the library's two lists. */
export type BrowserLibrarySection = typeof sections[number];

/**
 * Bookmarks and history from the phone's Browser session: the back control and the Bookmarks and History segments in a
 * 56px header, and on History a trash button that opens the time range for clearing history, with Reset browser data.
 * The time range is a 44px white field beside Clear history, with Reset browser data as quiet text under them.
 */
export function BrowserLibrary({ section, onSection, bookmarks, history, loading, failed, onBack, thin, onDownloads, onOpen, onRemoveBookmark, onRemoveHistory, historyRanges = [], askHistoryRange, onClearHistory, onResetData, onRetry }: BrowserLibraryProps) {
  const [clearOpen, setClearOpen] = useState(false);
  const [range, setRange] = useState(historyRanges[0]?.id ?? "");
  const choices = useMemo<ChoiceSelectProps["choices"]>(() => historyRanges.map(({ id, label }) => ({ value: id, label })), [historyRanges]);
  const selection = { value: range, onValueChange: setRange };
  const historyShown = section === "History";
  const thinNavigation = clearOpen ? undefined : thin;
  const retry = failed ? thinNavigation?.retry : undefined;
  return (
    <Tabs value={section} onValueChange={(value) => { onSection?.(value as BrowserLibrarySection); setClearOpen(false); }} className="absolute inset-0 z-50 min-h-0 gap-0 bg-background motion-safe:animate-rise">
      <header data-host-chrome="" className="flex min-h-13 shrink-0 items-center gap-0.5 px-2 in-data-[alpha-launcher]:mt-11 in-data-[alpha-launcher]:min-h-14 in-data-[alpha-launcher]:gap-2 in-data-[alpha-launcher]:pr-3">
        <h1 className="sr-only">Browser library</h1>
        <Button variant="ghost" size="icon" aria-label="Back to page" ref={thinNavigation?.backRef} data-alpha-suite-control={thinNavigation?.returnTo}
          data-alpha-suite-ready={thinNavigation?.visit} className="size-13 rounded-lg in-data-[alpha-launcher]:size-11" onClick={onBack}><ChevronLeft aria-hidden /></Button>
        <TabsList aria-label="Browser library" className="gap-0.5 p-0.75">
          {sections.map((one) => <TabsTrigger key={one} value={one} data-alpha-suite-control={thinNavigation ? "" : undefined}
            className="min-h-11 flex-none data-[state=active]:bg-alpha data-[state=active]:text-alpha-foreground">{one}</TabsTrigger>)}
        </TabsList>
        {historyShown && (onClearHistory || onResetData) && (
          <Button variant="ghost" size="icon" aria-label="Clear history" aria-expanded={clearOpen} aria-controls="alpha-history-clear" className="ml-auto rounded-full" onClick={() => setClearOpen(!clearOpen)}>
            <Trash2 aria-hidden />
          </Button>
        )}
      </header>
      <Button variant="ghost" className="mx-5 min-h-11 shrink-0 justify-start gap-3 rounded-xl" onClick={onDownloads}><Download aria-hidden />Downloads</Button>
      {sections.map((one) => (
        <TabsContent key={one} value={one} className="flex min-h-0 flex-1 flex-col rounded-none data-[state=inactive]:hidden">
          <div data-screen-withheld={thin !== undefined && retry === undefined ? "" : undefined} data-browser-library-read={thinNavigation?.read}
            className={cn(dockClearance, "min-h-0 flex-1 overflow-y-auto pt-2")}>
            {one === "History" && clearOpen && (
              <div id="alpha-history-clear" role="group" aria-label="Clear history options" data-screen-withheld={askHistoryRange ? undefined : ""}
                className="mx-5 mt-1 mb-2.5 flex flex-col gap-2 rounded-xl bg-secondary p-3.5">
                <Label htmlFor={rangeTrigger.id} className="font-semibold">{rangeLabel}</Label>
                <div className="flex flex-wrap gap-2">
                  {askHistoryRange ? (
                    <ChoiceSelect {...rangeTrigger} {...selection} label={rangeLabel} choices={choices} />
                  ) : (
                    <Select {...selection}>
                      <SelectTrigger {...rangeTrigger} />
                      <SelectContent data-screen-withheld="">
                        {choices.map(({ value, label }) => <SelectItem key={value} value={value}>{label}</SelectItem>)}
                      </SelectContent>
                    </Select>
                  )}
                  <Button onClick={() => onClearHistory?.(range)} disabled={onClearHistory === undefined}
                    className="h-auto min-h-11 rounded-md bg-foreground px-3.5 text-background hover:bg-foreground/90 active:bg-foreground/80">Clear history</Button>
                </div>
                {onResetData && <Button variant="ghost" onClick={onResetData}
                  className="h-auto min-h-11 self-start rounded-none px-0 text-sm font-normal text-muted-foreground hover:bg-transparent active:bg-transparent">Reset browser data</Button>}
              </div>
            )}
            <LibraryList title={one} entries={one === "Bookmarks" ? bookmarks : history}
              loading={loading} failed={failed} onRetry={onRetry} retry={retry} onOpen={onOpen}
              onRemove={one === "Bookmarks" ? onRemoveBookmark : onRemoveHistory} />
          </div>
        </TabsContent>
      ))}
    </Tabs>
  );
}

type LibraryListProps = Pick<BrowserLibraryProps, "onOpen" | "onRetry" | "loading" | "failed"> & {
  onRemove?: (entry: BrowserLibraryEntry) => void;
  title: typeof sections[number];
  entries: readonly BrowserLibraryEntry[];
  retry?: LibraryRetry;
};

function LibraryList({ title, entries, loading, failed, onRetry, retry, onOpen, onRemove }: LibraryListProps) {
  if (failed) return <div className="flex flex-col items-center gap-3 px-6 py-10" role="status">
    <p>Could not read the library</p>
    {onRetry && <Button variant="secondary" ref={retry?.ref} data-alpha-suite-control={retry === undefined ? undefined : "browser-library"}
      data-alpha-suite-ready={retry?.visit} onClick={onRetry}>Retry</Button>}
  </div>;
  if (loading) return <div className="flex justify-center py-10"><Spinner label={`Loading ${title.toLowerCase()}`} /></div>;
  if (entries.length === 0) return <div role="status" aria-label={`No ${title.toLowerCase()}`} className="flex flex-col items-center gap-2.5 px-6 py-15 text-center text-body text-muted-foreground"><Star aria-hidden className="size-7" />Empty</div>;
  return (
    <ul>{entries.map((entry) => (
      <li key={entry.url} className="flex items-center pr-2.5">
        <LibraryRow entry={entry} onOpen={onOpen} />
        {onRemove && <Button variant="ghost" size="icon" aria-label={`${title === "Bookmarks" ? "Remove bookmark" : "Remove from history"} ${entry.title || entry.url}`}
          className="size-11 shrink-0 rounded-full text-muted-foreground" onClick={() => onRemove(entry)}><X aria-hidden className="size-4.5" /></Button>}
      </li>
    ))}</ul>
  );
}

function LibraryRow({ entry, onOpen }: { entry: BrowserLibraryEntry; onOpen: BrowserLibraryProps["onOpen"] }) {
  const address = URL.parse(entry.url);
  const host = address?.hostname.replace(/^www\./, "") ?? entry.url;
  const where = address ? address.host + (address.pathname === "/" ? "" : address.pathname) + address.search : entry.url;
  const title = entry.title || host;
  return (
    <button type="button" className={cn(focusRing, "flex min-h-14 min-w-0 flex-1 items-center gap-3.5 py-2 pr-3 pl-5 text-left active:bg-accent")} onClick={() => onOpen(entry.url)}>
      <span aria-hidden className="flex size-10 shrink-0 items-center justify-center rounded-full font-display text-date">{title.slice(0, 1)}</span>
      <span className="min-w-0">
        <span className="block truncate text-prose leading-plain">{title}</span>
        <span className="mt-0.5 block truncate text-fine text-muted-foreground">{where}</span>
      </span>
    </button>
  );
}
