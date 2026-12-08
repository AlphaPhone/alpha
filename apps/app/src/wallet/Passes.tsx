// spec/app/wallet/passes.md, "Story: Hold my passes, boarding passes, tickets, loyalty cards, and safe bank links"; spec/app/wallet/passes.md, "Story: Pin, archive, delete passes, and open safe banking quick-links"
import { Alert, Button, Chip, EmptyState, ListGroup, ListRow } from "@repo/ui";
import { Effect, type ManagedRuntime } from "effect";
import { Building2, ExternalLink, FileUp, IdCard, Nfc, Pin, Plane, Plus, QrCode, Ticket, TrainFront } from "lucide-react";
import { useMemo, useState, useSyncExternalStore } from "react";
import { Machine as PassesMachine, type Notice, type PassKind, type PassSummary } from "../../gen/app__wallet__passes.effect.vibe";
import { reportScreenPress, seeScreen, walletPassDraftLayer, walletSections } from "../assistant/screen-dom.ts";
import { thinScreenDestination } from "../assistant/thin-web-screen.ts";
import { AddPassSheet } from "./AddPassSheet.tsx";
import type { Passing } from "./machines.ts";
import { PassDetailSheet } from "./PassDetailSheet.tsx";
import { type PassRecords, passRecordsShelf } from "./passes.vibe";
import type { PassRecord } from "./pkpass.ts";

/** Props for the Wallet Passes & Cards tab deck. */
export interface PassesProps {
  readonly passing: Passing;
  readonly runtime: ManagedRuntime.ManagedRuntime<PassesMachine | PassRecords, unknown>;
  readonly publicPasses: boolean;
}

const NOTICES: Record<Exclude<Notice, "Quiet">, { readonly variant: "ok" | "info" | "warn"; readonly text: string }> = {
  Added: { variant: "ok", text: "Pass saved to this device." },
  Imported: { variant: "ok", text: "Imported .pkpass into Wallet." },
  ImportFailed: { variant: "warn", text: "Couldn't read that .pkpass archive." },
  PanRejected: { variant: "warn", text: "Payment card numbers cannot be stored in Alpha Wallet. Use a bank quick-link instead." },
  Deleted: { variant: "info", text: "Pass removed from this device." },
  LinkOpened: { variant: "ok", text: "Opened bank portal in Alpha Browser." },
  LinkRefused: { variant: "warn", text: "Couldn't open that bank quick-link." },
};

const FILTERS: readonly { readonly value: "all" | PassKind; readonly label: string }[] = [
  { value: "all", label: "All" },
  { value: "BoardingPass", label: "Boarding" },
  { value: "EventTicket", label: "Tickets" },
  { value: "LoyaltyCard", label: "Loyalty" },
  { value: "MembershipCard", label: "Memberships" },
  { value: "TransitPass", label: "Transit" },
  { value: "BankLink", label: "Banks" },
];

function kindIcon(kind: PassKind) {
  switch (kind) {
    case "BoardingPass": return <Plane aria-hidden className="size-4 shrink-0" />;
    case "EventTicket": return <Ticket aria-hidden className="size-4 shrink-0" />;
    case "TransitPass": return <TrainFront aria-hidden className="size-4 shrink-0" />;
    case "BankLink": return <Building2 aria-hidden className="size-4 shrink-0" />;
    case "LoyaltyCard":
    case "MembershipCard":
      return <IdCard aria-hidden className="size-4 shrink-0" />;
  }
}

function PassCard({ summary, record, onSelect }: {
  readonly summary: PassSummary;
  readonly record: PassRecord | undefined;
  readonly onSelect: () => void;
}) {
  const accentStyle = record?.backgroundColor
    ? { backgroundColor: record.backgroundColor, color: record.foregroundColor || "var(--primary-foreground)" }
    : undefined;
  const quickFields = record ? [...record.primaryFields, ...record.secondaryFields].slice(0, 3) : [];
  return (
    <button
      type="button"
      onClick={onSelect}
      aria-label={`Open ${summary.title}`}
      style={accentStyle}
      className="flex w-full flex-col gap-2 rounded-xl border border-border/60 bg-card p-4 text-left text-card-foreground shadow-sm transition-transform active:scale-[0.99]"
    >
      <div className="flex items-center justify-between gap-2">
        <span className="flex min-w-0 items-center gap-2 text-xs font-medium opacity-80">
          {kindIcon(summary.kind)}
          <span className="truncate">{record?.organizationName || summary.kind}</span>
        </span>
        <span className="flex shrink-0 items-center gap-1.5 opacity-80">
          {summary.pinned && <Pin aria-label="Pinned" className="size-3.5" />}
          {summary.hasNfc && <Nfc aria-label="NFC tap supported" className="size-3.5" />}
          {summary.barcodeFormat !== "NoBarcode" && <QrCode aria-label="Scannable barcode" className="size-3.5" />}
        </span>
      </div>
      <div className="min-w-0">
        <p className="truncate text-base font-semibold">{summary.title}</p>
        {summary.subtitle && <p className="truncate text-sm opacity-80">{summary.subtitle}</p>}
      </div>
      {quickFields.length > 0 && (
        <div className="mt-1 flex flex-wrap gap-x-4 gap-y-1 border-t border-current/15 pt-2 text-xs">
          {quickFields.map((field) => (
            <span key={`${field.key}-${field.label}`} className="min-w-0 truncate">
              {field.label ? <span className="opacity-70">{field.label}: </span> : null}
              <span className="font-semibold">{field.value}</span>
            </span>
          ))}
        </div>
      )}
    </button>
  );
}

function PassDeckSection({
  items,
  records,
  label,
  heading,
  className,
  onSelect,
}: {
  readonly items: readonly PassSummary[];
  readonly records: Readonly<Record<string, PassRecord>>;
  readonly label: string;
  readonly heading?: string;
  readonly className?: string;
  readonly onSelect: (id: string) => void;
}) {
  if (items.length === 0) return null;
  return (
    <section aria-label={label} className={className ? `flex flex-col gap-2.5 ${className}` : "flex flex-col gap-2.5"}>
      {heading && <h3 className="text-xs font-semibold uppercase tracking-caps text-muted-foreground">{heading}</h3>}
      {items.map((item) => (
        <PassCard key={item.id} summary={item} record={records[item.id]} onSelect={() => onSelect(item.id)} />
      ))}
    </section>
  );
}

/**
 * Stacked deck of local passes, boarding passes, event tickets, loyalty/membership cards, transit passes,
 * and safe HTTPS bank quick-links.
 * @model spec/app/wallet/passes.md
 */
export function Passes({ passing, runtime, publicPasses }: PassesProps) {
  const { state, can, send } = passing;
  const shelf = useMemo(() => runtime.runSync(passRecordsShelf), [runtime]);
  const records = useSyncExternalStore(shelf.subscribe, shelf.snapshot, shelf.snapshot);
  const [filter, setFilter] = useState<"all" | PassKind>("all");
  const [addMode, setAddMode] = useState<"import" | "manual" | "bank">("import");
  const [showArchived, setShowArchived] = useState(false);

  const openAdd = { type: "openAdd" } as const;
  const dismiss = { type: "dismissNotice" } as const;

  const launchAdd = (mode: "import" | "manual" | "bank") => {
    setAddMode(mode);
    return can(openAdd) ? send(openAdd) : undefined;
  };
  const offerAdd = publicPasses && can(openAdd);
  const manualAddArrival = (button: HTMLButtonElement) => {
    const sections = walletSections(button.ownerDocument);
    if (sections === null || !sections.contains(button) || sections.getAttribute("data-state") !== "open"
      || sections.querySelector('[data-alpha-wallet-tab="PassesTab"][aria-selected="true"]') === null) return undefined;
    return (anchor: Element) => walletSections(button.ownerDocument) === sections
      && sections.querySelector('[data-alpha-wallet-tab="PassesTab"][aria-selected="true"]') !== null
      && anchor.matches(`[data-alpha-thin-layer="${walletPassDraftLayer}"][data-state="open"]`);
  };
  const bindManualAdd = (button: HTMLButtonElement | null) => {
    if (button === null) return;
    return thinScreenDestination(button, () => manualAddArrival(button), walletSections(button.ownerDocument) ?? undefined);
  };
  const openManual = (button: HTMLButtonElement) => {
    const arrived = offerAdd ? manualAddArrival(button) : undefined;
    const opened = launchAdd("manual");
    if (opened === undefined || arrived === undefined) { void opened; return; }
    reportScreenPress(button, opened.then(() => () => {
      const screen = seeScreen(button.ownerDocument);
      return screen?.root !== undefined && arrived(screen.root);
    }));
  };

  const visible = state.items.filter((item) => filter === "all" || item.kind === filter);
  const activePasses = visible.filter((item) => !item.archived && item.kind !== "BankLink");
  const pinnedPasses = activePasses.filter((item) => item.pinned);
  const regularPasses = activePasses.filter((item) => !item.pinned);
  const bankLinks = visible.filter((item) => !item.archived && item.kind === "BankLink");
  const archived = visible.filter((item) => item.archived);
  const selectedRecord = state.selected ? records[state.selected] : undefined;
  const selectedForScreen = () => {
    const current = runtime.runSync(Effect.flatMap(PassesMachine, (machine) => machine.get()));
    return current.tab === "PassesTab" && !current.adding ? shelf.snapshot()[current.selected] : undefined;
  };

  return (
    <div className="flex flex-col gap-4">
      {state.notice !== "Quiet" && (
        <Alert variant={NOTICES[state.notice].variant} data-screen-withheld="">
          <div className="flex items-center gap-2">
            <span className="min-w-0 flex-1">{NOTICES[state.notice].text}</span>
            {can(dismiss) && <Button size="sm" variant="ghost" onClick={() => void send(dismiss)}>OK</Button>}
          </div>
        </Alert>
      )}

      <div className="flex flex-wrap gap-2">
        <Button size="sm" disabled={!can(openAdd)} data-screen-withheld="" onClick={() => void launchAdd("import")}>
          <FileUp className="size-4" />
          Import .pkpass
        </Button>
        <Button size="sm" variant="secondary" disabled={!can(openAdd)} ref={offerAdd ? bindManualAdd : undefined}
          data-alpha-wallet-add-pass={offerAdd ? "" : undefined} data-alpha-thin-control={offerAdd ? walletPassDraftLayer : undefined}
          data-screen-press-receipt={offerAdd ? "" : undefined} onClick={(event) => openManual(event.currentTarget)}>
          <Plus className="size-4" />
          Add pass
        </Button>
        <Button size="sm" variant="secondary" disabled={!can(openAdd)} data-screen-withheld="" onClick={() => void launchAdd("bank")}>
          <Building2 className="size-4" />
          Add bank
        </Button>
      </div>

      <div className="contents" data-screen-withheld="">
      {state.items.length > 0 && (
        <div className="flex gap-1.5 overflow-x-auto pb-1" role="group" aria-label="Filter passes">
          {FILTERS.map((entry) => (
            <Chip key={entry.value} pressed={filter === entry.value} onPressedChange={() => setFilter(entry.value)}>
              {entry.label}
            </Chip>
          ))}
        </div>
      )}

      {state.items.length === 0 && (
        <EmptyState icon={<Ticket />} title="No passes yet">
          <p className="max-w-xs text-center text-sm text-muted-foreground">
            Keep boarding passes, tickets, loyalty cards, and safe bank web links on this device. No credit card numbers are ever stored.
          </p>
          <Button disabled={!can(openAdd)} onClick={() => void launchAdd("import")}>Import .pkpass</Button>
        </EmptyState>
      )}

      <PassDeckSection
        items={pinnedPasses}
        records={records}
        label="Pinned passes"
        heading="Pinned"
        onSelect={(id) => void send({ type: "selectPass", id })}
      />

      <PassDeckSection
        items={regularPasses}
        records={records}
        label="Active passes"
        heading={pinnedPasses.length > 0 ? "Passes" : undefined}
        onSelect={(id) => void send({ type: "selectPass", id })}
      />

      {bankLinks.length > 0 && (
        <ListGroup heading="Bank quick-links" aria-label="Bank quick-links">
          {bankLinks.map((item) => {
            const openBank = { type: "openBankLink", id: item.id } as const;
            return (
              <ListRow
                key={item.id}
                leading={<Building2 aria-hidden className="size-4" />}
                title={item.title}
                detail={item.subtitle}
                trailing={(
                  <div className="flex items-center gap-1.5">
                    <Button
                      size="sm"
                      variant="ghost"
                      aria-label={`Manage ${item.title}`}
                      onClick={() => void send({ type: "selectPass", id: item.id })}
                    >
                      Details
                    </Button>
                    <Button
                      size="sm"
                      variant="secondary"
                      aria-label={`Open ${item.title} in browser`}
                      disabled={!can(openBank)}
                      onClick={() => void send(openBank)}
                    >
                      <ExternalLink className="size-4" />
                      Open
                    </Button>
                  </div>
                )}
              />
            );
          })}
        </ListGroup>
      )}

      {archived.length > 0 && (
        <div className="flex flex-col gap-2">
          <Button size="sm" variant="ghost" className="self-start" onClick={() => setShowArchived((prev) => !prev)}>
            {showArchived ? `Hide archived (${archived.length})` : `Show archived (${archived.length})`}
          </Button>
          {showArchived && (
            <PassDeckSection
              items={archived}
              records={records}
              label="Archived passes"
              className="opacity-75"
              onSelect={(id) => void send({ type: "selectPass", id })}
            />
          )}
        </div>
      )}

      </div>
      {state.adding && <AddPassSheet passing={passing} runtime={runtime} initialMode={addMode} publicPasses={publicPasses} />}
      {selectedRecord && <PassDetailSheet key={selectedRecord.id} passing={passing} record={selectedRecord}
        selectedForScreen={publicPasses ? selectedForScreen : undefined} />}
    </div>
  );
}
