// spec/app/files/scan.md, "Searchable PDF reads only unread pages in order, then asks for a separate save"
import { Alert, Button, Dialog, DialogContent, DialogTitle, Textarea, cn, focusRing } from "@repo/ui";
import { Exit, type Layer } from "effect";
import { X } from "lucide-react";
import { useState, type RefObject } from "react";
import { Machine } from "../../gen/app__files__scan.effect.vibe";
import { canCancelSearch, currentSearch, type Scan } from "../../gen/app__files__scan.ts";
import { reportScreenPress, seeScreen } from "../assistant/screen-dom.ts";
import { thinScreenDestination } from "../assistant/thin-web-screen.ts";
import { native } from "../platform/index.vibe";
import { From } from "../runtime/index.vibe";
import type { Shown, Resident } from "../runtime/ui.tsx";
import { ScanAssets, confirmSearch, searchWords, type SearchLine, type scan } from "./scan.vibe";
import { scanActions, scanButton, scanPanel, scanPrimary, scanText, scanTitle } from "./scan-dialog.ts";

type Runtime = Layer.Success<typeof scan> | Resident;
const reviewLayer = "files-scan-searchable-review";
const saveProblems = {
  NoProblem: undefined,
  TooLarge: "Document too large",
  TooMuchText: "Couldn't add text",
  NotDrawn: "Couldn't create PDF",
} satisfies Record<Scan["problem"], string | undefined>;
type ReviewProps = { readonly state: Scan; readonly scanner: RefObject<HTMLDivElement | null>; readonly layer: string };

function pageVersions(pages: Scan["pages"]): string {
  return pages.map(({ image, camera, text, blank, edits, links }) => [image, camera, text, blank, edits, links].join(":")).join("/");
}

function captureCancel(button: HTMLButtonElement, { state, scanner, layer }: ReviewProps,
  runtime: Shown<Runtime>["runtime"]) {
  const dialog = button.closest(`[role='dialog'][data-alpha-thin-layer='${reviewLayer}']`);
  const parent = scanner.current;
  if (dialog === null || parent === null) return undefined;
  const read = () => runtime.runSync(Machine.use((machine) => machine.get()));
  const pages = pageVersions(state.pages);
  const { search, pdf } = state;
  const sameScan = (latest: Scan) => scanner.current === parent && parent.isConnected
    && parent.getAttribute("data-alpha-thin-layer") === layer && latest.open && latest.origin === state.origin
    && latest.images === state.images && pageVersions(latest.pages) === pages
    && latest.pdf.id === pdf.id && latest.pdf.outcome === pdf.outcome;
  const current = (latest: Scan) => sameScan(latest) && currentSearch(latest, search.ticket)
    && latest.search.stage === search.stage && latest.search.tried === search.tried
    && latest.search.remaining.join("/") === search.remaining.join("/")
    && button.isConnected && dialog.contains(button) && seeScreen(button.ownerDocument)?.root === dialog;
  if (!current(read())) return undefined;
  const arrived = (anchor: Element) => {
    const latest = read();
    return anchor === parent && !dialog.isConnected && sameScan(latest)
      && latest.search.ticket === search.ticket && latest.search.stage === "SearchClosed";
  };
  return { current, arrived };
}

/** One editable text-layer draft over the scan's exact current pages. */
export function ScanSearchable({ runtime, ...review }: Pick<Shown<Runtime>, "runtime"> & ReviewProps) {
  const { state, layer } = review;
  const { search } = state;
  const [draft, setDraft] = useState<{ readonly revision: number; readonly lines: ReadonlyMap<string, SearchLine> }>(() => ({ revision: 0, lines: new Map() }));
  const assets = runtime.runSync(ScanAssets);
  const saving = search.stage === "SearchSaving";
  const offersCancel = !saving && canCancelSearch(state, search.ticket, "Owner") && currentSearch(state, search.ticket);
  const visit = `${search.ticket}:${draft.revision}`;
  const saveLabel = native() ? "Save" : "Download";
  const ready = search.stage === "SearchReview";
  const problem = saveProblems[state.problem];
  const current = search.pages.findIndex((page) => page.image === search.remaining[0]);
  const submit = (save: boolean) => void runtime.runPromiseExit(confirmSearch(search.ticket, [...draft.lines.values()], save));
  const close = (button?: HTMLButtonElement) => {
    const offered = button !== undefined && offersCancel;
    const witness = offered ? captureCancel(button, review, runtime) : undefined;
    if (offered && witness === undefined) {
      reportScreenPress(button, Promise.resolve(false));
      return;
    }
    const result = runtime.runPromiseExit(Machine.use((machine) => machine.send({ type: "cancelSearch", ticket: search.ticket }, From.owner, witness?.current)));
    if (button && witness) reportScreenPress(button, result.then((exit) => Exit.isSuccess(exit) ? () => {
      const shown = seeScreen(button.ownerDocument);
      return shown?.root !== undefined && witness.arrived(shown.root);
    } : false));
  };
  const bindClose = (button: HTMLButtonElement | null) => {
    if (!button || !offersCancel) return;
    return thinScreenDestination(button, () => captureCancel(button, review, runtime)?.arrived, visit);
  };
  return (
    <Dialog open onOpenChange={(open) => { if (!open) close(); }}>
      <DialogContent aria-label="Review searchable PDF" aria-describedby={undefined} withAskAlpha={offersCancel}
        data-alpha-thin-layer={offersCancel ? reviewLayer : undefined} data-screen-withheld={offersCancel ? undefined : ""}
        className={cn(scanPanel, "inset-x-0 w-[calc(100%_-_38px)] max-w-[35rem] shrink-0 overflow-hidden bg-background text-foreground")}>
        <div className="mt-4 flex shrink-0 items-center justify-between gap-3">
          <DialogTitle className={scanTitle}>Review text</DialogTitle>
          <Button key={visit} ref={bindClose} variant="ghost" size="icon" className="size-11 shrink-0" aria-label="Cancel searchable PDF"
            data-alpha-thin-control={offersCancel ? layer : undefined} data-screen-press-receipt={offersCancel ? "" : undefined}
            onClick={(event) => close(event.currentTarget)}><X aria-hidden /></Button>
        </div>
        <div role="region" aria-label="Review details" tabIndex={0} data-screen-withheld="" className={cn("min-h-0 space-y-4 overflow-y-auto overscroll-contain", focusRing)}>
          <p className="text-sm leading-details text-muted-foreground"><span className="inline-block rounded-full bg-secondary px-2.5 py-0.5 text-meta leading-details font-semibold">On device</span></p>
          {search.stage === "SearchReading" && <p role="status">Reading page {current + 1} of {search.pages.length}…</p>}
          {search.stage === "SearchFailed" && <Alert variant="destructive">Couldn't read text</Alert>}
          {saving && <p role="status">Saving searchable PDF…</p>}
          {ready && search.tried && problem !== undefined && <Alert variant="destructive">{problem}</Alert>}
          {ready && search.tried && state.pdf.outcome === "Refused" && <Alert variant="destructive">PDF not saved</Alert>}
          {search.pages.map((page, index) => {
            const number = index + 1;
            const picture = runtime.runSync(assets.read(page.image));
            const words = runtime.runSync(searchWords(search.ticket, page));
            if (picture === undefined || words === undefined) return null;
            return (
              <section key={page.image} aria-label={`Page ${number}`} className="rounded-lg border border-border p-3">
                <h3 className="mb-3 font-semibold">Page {number}</h3>
                <img alt={`Scanned page ${number}`} src={picture.uri} className="mb-3 block max-h-[30dvh] w-full object-contain" loading="lazy" />
                {words.lines.length === 0 && <p className="mb-4">No text</p>}
                {words.lines.map((line, position) => {
                  const key = `${page.image}:${position}`;
                  return (
                    <label key={key} className="block">
                      <span>Page {number} line {position + 1}</span>
                      <Textarea rows={2} className={cn(scanText, "mt-1.5 mb-3 field-sizing-fixed")} maxLength={4000} value={draft.lines.get(key)?.text ?? line.text} disabled={!ready}
                        onChange={(event) => {
                          const text = event.currentTarget.value;
                          setDraft((prior) => ({ revision: prior.revision + 1, lines: new Map(prior.lines).set(key, { image: page.image, line: position, text }) }));
                        }} />
                    </label>
                  );
                })}
              </section>
            );
          })}
          <div className="flex flex-wrap gap-2">
            <Button variant="secondary" className={scanButton} aria-label="Keep reviewed text" disabled={!ready} onClick={() => submit(false)}>Keep text</Button>
          </div>
        </div>
        <div className={scanActions} data-screen-withheld="">
          <Button className={cn(scanPrimary, "basis-full justify-start")} aria-label={`${saveLabel} reviewed searchable PDF`} disabled={!ready} loading={saving} onClick={() => submit(true)}>{saveLabel} PDF</Button>
        </div>
      </DialogContent>
    </Dialog>
  );
}
