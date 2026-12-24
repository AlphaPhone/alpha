import { ArrowLeft, Check, ChevronDown, CloudOff, History, Search, X } from "lucide-react";
import { cn, focusRing } from "../../lib/cn.ts";
import { DriveEmptyView, DriveFileList } from "./DriveCollection.tsx";
import { DriveFileTypeIcon } from "./DriveIcons.tsx";
import { driveBarBtn, driveParts } from "./driveShared.tsx";

const DriveBottomSheet = driveParts.BottomSheet;
import type { DriveFileKind, DriveItemSummary, DrivePersonOption, DriveSearchFilters } from "./driveTypes.ts";

const TYPE_OPTIONS: readonly { kind: DriveFileKind; label: string }[] = [
  { kind: "folder", label: "Folders" },
  { kind: "gdoc", label: "Documents" },
  { kind: "gsheet", label: "Spreadsheets" },
  { kind: "gslide", label: "Presentations" },
  { kind: "gpdf", label: "PDFs" },
  { kind: "gimage", label: "Photos & images" },
  { kind: "gvideo", label: "Videos" },
  { kind: "gaudio", label: "Audio" },
];

export type DriveSearchFilterSheetKind = "type" | "people" | "modified" | null;

type DriveSearchFilterActions = {
  /** Updates the Type filter. */
  onSelectType: (kind: DriveFileKind | null) => void;
  /** Updates the People filter. */
  onSelectPerson: (personId: string | null) => void;
  /** Updates the Modified preset filter. */
  onSelectModified: (preset: DriveSearchFilters["modified"]) => void;
  /** Updates custom modified range start/end ISO date strings. */
  onChangeCustomRange: (start: string, end: string) => void;
  /** Applies the custom modified date range filter. */
  onApplyCustomRange: () => void;
};

export type DriveSearchScreenProps = DriveSearchFilterActions & {
  /** Current search query text. */
  query: string;
  /** Active Type, People, and Modified search filters. */
  filters: DriveSearchFilters;
  /** Which filter bottom sheet is currently open. */
  openFilterSheet: DriveSearchFilterSheetKind;
  /** Current calendar year used to label "This year (YYYY)" and "Last year (YYYY-1)". */
  currentYear: number;
  /** Known people options shown in the People filter sheet. */
  peopleOptions: readonly DrivePersonOption[];
  /** Recent search query suggestions shown before a query or filter is entered. */
  recentSearches: readonly string[];
  /** Recent files shown when no query or filter is active. */
  recentFiles: readonly DriveItemSummary[];
  /** Filtered search results shown when a query or filter is active. */
  results: readonly DriveItemSummary[];
  /** Adds the next results; given only when Drive has more. */
  onLoadMore?: () => void;
  /** Runs the search again; given only when it failed, which then shows in place of the results. */
  onRetry?: () => void;
  /** Closes the full-screen search overlay. */
  onClose: () => void;
  /** Updates the search query draft. */
  onQueryChange: (query: string) => void;
  /** Commits the search query on submit. */
  onCommitQuery?: () => void;
  /** Applies a recent search suggestion. */
  onPickRecentSearch: (query: string) => void;
  /** Opens or closes a filter sheet. */
  onOpenFilterSheet: (sheet: DriveSearchFilterSheetKind) => void;
  /** Opens a file or folder from recent files or results. */
  onOpenItem: (item: DriveItemSummary) => void;
  /** Opens the overflow action sheet for a listed item. */
  onOpenActions?: (item: DriveItemSummary) => void;
};

function DriveSearchFilterSheet({
  openFilterSheet,
  filters,
  peopleOptions,
  modifiedOptions,
  onClose,
  onSelectType,
  onSelectPerson,
  onSelectModified,
  onChangeCustomRange,
  onApplyCustomRange,
}: DriveSearchFilterActions & {
  openFilterSheet: DriveSearchFilterSheetKind;
  filters: DriveSearchFilters;
  peopleOptions: readonly DrivePersonOption[];
  modifiedOptions: readonly { value: Exclude<DriveSearchFilters["modified"], null | "custom">; label: string }[];
  onClose: () => void;
}) {
  if (!openFilterSheet) return null;
  const heading = openFilterSheet === "type" ? "Type" : openFilterSheet === "people" ? "People" : "Modified";
  return (
    <DriveBottomSheet label={`Filter by ${openFilterSheet}`} scrollable coversAssistant onClose={onClose}>
        <div className="sticky top-0 z-10 flex min-h-11 shrink-0 items-center justify-center bg-drive-bg px-14">
          <h2 className="text-md font-semibold">{heading}</h2>
          <button type="button" data-alpha-drive-navigation="" aria-label={`Close ${heading} filter`} onClick={onClose}
            className={cn(driveBarBtn, "absolute right-2 size-11")}>
            <X aria-hidden className="size-5" />
          </button>
        </div>
        {openFilterSheet === "type"
          ? TYPE_OPTIONS.map((option) => {
              const active = filters.type === option.kind;
              return (
                <button
                  key={option.kind}
                  type="button"
                  onClick={() => onSelectType(active ? null : option.kind)}
                  className={cn(
                    focusRing,
                    "flex min-h-12 w-full items-center gap-4 px-5 text-left text-base hover:bg-drive-surface",
                    active && "bg-drive-active-pill/45 font-semibold text-drive-accent",
                  )}
                >
                  <DriveFileTypeIcon kind={option.kind} className="size-5" />
                  <span className="flex-1">{option.label}</span>
                  {active ? <Check aria-hidden className="size-4.5" /> : null}
                </button>
              );
            })
          : openFilterSheet === "people"
            ? peopleOptions.map((person) => {
                const active = filters.people === person.id;
                return (
                  <button
                    key={person.id}
                    type="button"
                    onClick={() => onSelectPerson(active ? null : person.id)}
                    className={cn(
                      focusRing,
                      "flex min-h-13 w-full items-center gap-4 px-5 text-left hover:bg-drive-surface",
                      active && "bg-drive-active-pill/45 font-semibold text-drive-accent",
                    )}
                  >
                    <span className="min-w-0 flex-1">
                      <span className="block truncate text-base">{person.name}</span>
                      <span className="block truncate text-xs font-normal text-drive-muted">{person.email}</span>
                    </span>
                    {active ? <Check aria-hidden className="size-4.5" /> : null}
                  </button>
                );
              })
            : (
              <>
                {modifiedOptions.map((option) => {
                  const active = filters.modified === option.value;
                  return (
                    <button
                      key={option.value}
                      type="button"
                      onClick={() => onSelectModified(active ? null : option.value)}
                      className={cn(
                        focusRing,
                        "flex min-h-12 w-full items-center gap-4 px-5 text-left text-base hover:bg-drive-surface",
                        active && "bg-drive-active-pill/45 font-semibold text-drive-accent",
                      )}
                    >
                      <span className="flex-1">{option.label}</span>
                      {active ? <Check aria-hidden className="size-4.5" /> : null}
                    </button>
                  );
                })}
                <div className="mx-4 my-2 h-px bg-drive-border" />
                <div className="flex flex-col gap-3 px-4 pt-1 pb-2">
                  <div className="text-meta font-semibold">Custom date range</div>
                  <div className="flex gap-2">
                    <input
                      type="date"
                      aria-label="Start date"
                      value={filters.customStart}
                      onChange={(event) => onChangeCustomRange(event.target.value, filters.customEnd)}
                      className="min-h-10 min-w-0 flex-1 rounded-md border border-drive-border bg-transparent px-3 text-meta text-drive-fg outline-none focus:border-drive-accent"
                    />
                    <input
                      type="date"
                      aria-label="End date"
                      value={filters.customEnd}
                      onChange={(event) => onChangeCustomRange(filters.customStart, event.target.value)}
                      className="min-h-10 min-w-0 flex-1 rounded-md border border-drive-border bg-transparent px-3 text-meta text-drive-fg outline-none focus:border-drive-accent"
                    />
                  </div>
                  <button
                    type="button"
                    onClick={onApplyCustomRange}
                    className={cn(focusRing, "inline-flex min-h-10 items-center justify-center rounded-full bg-drive-active-pill px-4.5 text-sm font-semibold text-drive-on-active-pill")}
                  >
                    Apply range
                  </button>
                </div>
              </>
            )}
    </DriveBottomSheet>
  );
}

/**
 * Full-screen Google Drive Search view with exact 3 filter chips (Type, People, Modified with
 * year-qualified labels and custom date range), recent searches, and live results.
 */
export function DriveSearchScreen({
  query,
  filters,
  openFilterSheet,
  currentYear,
  peopleOptions,
  recentSearches,
  recentFiles,
  results,
  onLoadMore,
  onRetry,
  onClose,
  onQueryChange,
  onCommitQuery,
  onPickRecentSearch,
  onOpenFilterSheet,
  onSelectType,
  onSelectPerson,
  onSelectModified,
  onChangeCustomRange,
  onApplyCustomRange,
  onOpenItem,
  onOpenActions,
}: DriveSearchScreenProps) {
  const hasFilter = Boolean(query.trim() || filters.type || filters.people || filters.modified);
  const modifiedOptions: readonly { value: Exclude<DriveSearchFilters["modified"], null | "custom">; label: string }[] = [
    { value: "today", label: "Today" },
    { value: "7d", label: "Last 7 days" },
    { value: "30d", label: "Last 30 days" },
    { value: "year", label: `This year (${currentYear})` },
    { value: "lastYear", label: `Last year (${currentYear - 1})` },
  ];

  const typeLabel = filters.type ? (TYPE_OPTIONS.find((option) => option.kind === filters.type)?.label ?? "Type") : "Type";
  const peopleLabel = filters.people ? (peopleOptions.find((person) => person.id === filters.people)?.name.split(" ")[0] ?? "People") : "People";
  const modifiedLabel = filters.modified
    ? filters.modified === "custom"
      ? `${filters.customStart} – ${filters.customEnd}`
      : (modifiedOptions.find((option) => option.value === filters.modified)?.label ?? "Modified")
    : "Modified";

  const chips: readonly { id: Exclude<DriveSearchFilterSheetKind, null>; label: string; active: boolean; clear: () => void }[] = [
    { id: "type", label: typeLabel, active: Boolean(filters.type), clear: () => onSelectType(null) },
    { id: "people", label: peopleLabel, active: Boolean(filters.people), clear: () => onSelectPerson(null) },
    { id: "modified", label: modifiedLabel, active: Boolean(filters.modified), clear: () => onSelectModified(null) },
  ];

  return (
    <div data-alpha-covers-assistant="" data-state={openFilterSheet ?? "search"} className="absolute inset-0 z-sheet flex flex-col overflow-hidden bg-drive-bg text-drive-fg">
      <form
        role="search"
        aria-label="Search in Drive"
        onSubmit={(event) => {
          event.preventDefault();
          onCommitQuery?.();
        }}
        className="flex shrink-0 items-center gap-1 border-b border-drive-border px-2 pt-[max(--spacing(3),var(--alpha-safe-top))] pb-1.5"
      >
        <button
          type="button"
          onClick={onClose}
          data-alpha-drive-navigation=""
          aria-label="Back"
          className={cn(focusRing, "inline-flex size-11 shrink-0 items-center justify-center rounded-full text-drive-fg hover:bg-drive-fg/8")}
        >
          <ArrowLeft aria-hidden className="size-5.5" />
        </button>
        <input
          type="search"
          aria-label="Search in Drive"
          placeholder="Search in Drive"
          value={query}
          onChange={(event) => onQueryChange(event.target.value)}
          className="h-11 min-w-0 flex-1 border-0 bg-transparent text-md text-drive-fg outline-none placeholder:text-drive-muted"
        />
        {query ? (
          <button
            type="button"
            onClick={() => onQueryChange("")}
            aria-label="Clear search"
            className={cn(focusRing, "inline-flex size-11 shrink-0 items-center justify-center rounded-full text-drive-muted hover:bg-drive-fg/8")}
          >
            <X aria-hidden className="size-5" />
          </button>
        ) : null}
      </form>

      <div role="toolbar" aria-label="Search filters" className="flex shrink-0 items-center gap-2 overflow-x-auto px-4 py-2.5">
        {chips.map((chip) =>
          chip.active ? (
            <span key={chip.id} className="inline-flex h-8 shrink-0 items-center gap-1.25 rounded-md bg-drive-active-pill px-3 text-meta font-semibold whitespace-nowrap text-drive-on-active-pill">
              <button
                type="button"
                onClick={() => onOpenFilterSheet(chip.id)}
                className={cn(focusRing, "inline-flex items-center gap-1.25 rounded-sm")}
              >
                <Check aria-hidden className="size-3.5" />
                <span>{chip.label}</span>
              </button>
              <button
                type="button"
                aria-label={`Clear ${chip.id} filter`}
                onClick={chip.clear}
                className={cn(focusRing, "inline-flex items-center justify-center rounded-full p-0.5")}
              >
                <X aria-hidden className="size-3.5" />
              </button>
            </span>
          ) : (
            <button
              data-alpha-drive-navigation=""
              key={chip.id}
              type="button"
              onClick={() => onOpenFilterSheet(chip.id)}
              className={cn(
                focusRing,
                "inline-flex h-8 shrink-0 items-center gap-1.25 rounded-md border border-drive-border bg-transparent px-3 text-meta font-medium whitespace-nowrap text-drive-fg hover:bg-drive-surface",
              )}
            >
              <span>{chip.label}</span>
              <ChevronDown aria-hidden className="size-3.5 text-drive-muted" />
            </button>
          ),
        )}
      </div>

      <div className="min-h-0 flex-1 overflow-y-auto pb-8">
        {!hasFilter ? (
          <div>
            {recentSearches.map((recent) => (
              <button
                key={recent}
                type="button"
                onClick={() => onPickRecentSearch(recent)}
                className={cn(focusRing, "flex min-h-12 w-full items-center gap-4 px-5 text-left text-base text-drive-fg hover:bg-drive-surface")}
              >
                <History aria-hidden className="size-5 shrink-0 text-drive-muted" />
                <span className="truncate">{recent}</span>
              </button>
            ))}
            {recentFiles.length > 0 ? (
              <>
                <div className="px-4 pt-2 pb-1.5 text-xs font-semibold text-drive-muted">Recent files</div>
                <DriveFileList
                  items={recentFiles}
                  showReasonLine
                  onItemPress={onOpenItem}
                  onOpenActions={onOpenActions ? (item) => onOpenActions(item) : undefined}
                />
              </>
            ) : null}
          </div>
        ) : onRetry ? (
          <DriveEmptyView icon={<CloudOff />} title="Search didn’t finish" description="Google Drive did not answer." actionLabel="Try again" onAction={onRetry} />
        ) : results.length === 0 ? (
          <DriveEmptyView icon={<Search />} title="No matching files" description="Try another keyword or clear filters." />
        ) : (
          <>
            <DriveFileList
              items={results}
              onItemPress={onOpenItem}
              onOpenActions={onOpenActions ? (item) => onOpenActions(item) : undefined}
            />
            {onLoadMore ? (
              <div className="flex justify-center py-3">
                <button
                  type="button"
                  onClick={onLoadMore}
                  className={cn(focusRing, "rounded-full border border-drive-border bg-drive-surface px-4 py-2 text-sm font-medium text-drive-fg")}
                >
                  Load more
                </button>
              </div>
            ) : null}
          </>
        )}
      </div>

      <DriveSearchFilterSheet
        openFilterSheet={openFilterSheet}
        filters={filters}
        peopleOptions={peopleOptions}
        modifiedOptions={modifiedOptions}
        onClose={() => onOpenFilterSheet(null)}
        onSelectType={onSelectType}
        onSelectPerson={onSelectPerson}
        onSelectModified={onSelectModified}
        onChangeCustomRange={onChangeCustomRange}
        onApplyCustomRange={onApplyCustomRange}
      />
    </div>
  );
}
