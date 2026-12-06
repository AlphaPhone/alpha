// spec/app/wallet/passes.md, "Story: Present a pass with scannable barcode, brightness boost, and NFC tap"; spec/app/wallet/passes.md, "Story: Pin, archive, delete passes, and open safe banking quick-links"
import { Alert, Button, ConfirmDialog, ListGroup, ListRow, Sheet, SheetContent, StatusDot, WalletQr } from "@repo/ui";
import { Archive, ArchiveRestore, ExternalLink, Nfc, Pin, PinOff, Sun, Trash2 } from "lucide-react";
import { useMemo, useRef, useState } from "react";
import type { BarcodeFormat, PassKind } from "../../gen/app__wallet__passes.ts";
import { bindScreenControlVisit, reportScreenPress, seeScreen, walletPassDetailLayer, walletSections, walletSectionsLayer } from "../assistant/screen-dom.ts";
import { thinScreenDestination } from "../assistant/thin-web-screen.ts";
import { encodeAztec, encodeCode128, encodePdf417 } from "./barcode.ts";
import type { Passing } from "./machines.ts";
import type { PassField, PassRecord } from "./pkpass.ts";

/** Props for presenting a selected pass, boarding pass, ticket, loyalty card, or bank link. */
export interface PassDetailSheetProps {
  readonly passing: Passing;
  readonly record: PassRecord;
  /** Looks up the currently selected record in the same ordinary Wallet deck. */
  readonly selectedForScreen: (() => PassRecord | undefined) | undefined;
}

const KIND_LABELS: Record<PassKind, string> = {
  BoardingPass: "Boarding pass",
  EventTicket: "Event ticket",
  LoyaltyCard: "Loyalty card",
  MembershipCard: "Membership card",
  TransitPass: "Transit pass",
  BankLink: "Bank quick-link",
};

const FORMAT_LABELS: Record<BarcodeFormat, string> = {
  NoBarcode: "No barcode",
  Qr: "QR code",
  Pdf417: "PDF417 barcode",
  Aztec: "Aztec code",
  Code128: "Code 128 barcode",
};

function PassBarcode({ format, value, altText, title }: {
  readonly format: BarcodeFormat;
  readonly value: string;
  readonly altText: string;
  readonly title: string;
}) {
  const drawing = useMemo(() => {
    if (!value || format === "NoBarcode" || format === "Qr") return undefined;
    if (format === "Code128") return encodeCode128(value);
    if (format === "Pdf417") return encodePdf417(value);
    return encodeAztec(value);
  }, [format, value]);

  if (!value || format === "NoBarcode") return null;

  const label = `${title} ${FORMAT_LABELS[format]}`;
  return (
    <div className="flex flex-col items-center gap-2 rounded-xl border border-border bg-background p-4 text-foreground shadow-sm dark:bg-foreground dark:text-background">
      {format === "Qr" ? (
        <WalletQr value={value} label={label} />
      ) : drawing ? (
        <svg
          role="img"
          aria-label={label}
          viewBox={`0 0 ${drawing.width} ${drawing.height}`}
          shapeRendering="crispEdges"
          className={format === "Aztec" ? "aspect-square w-full max-w-48" : "h-24 w-full max-w-72"}
        >
          <path d={drawing.path} fill="currentColor" />
        </svg>
      ) : (
        <p className="text-sm opacity-75">Barcode value cannot be encoded in {FORMAT_LABELS[format]}.</p>
      )}
      <p className="max-w-full truncate font-mono text-xs opacity-80">{altText || value}</p>
    </div>
  );
}

function FieldGrid({ fields, label }: { readonly fields: readonly PassField[]; readonly label: string }) {
  if (fields.length === 0) return null;
  return (
    <div aria-label={label} className="grid grid-cols-2 gap-3 rounded-xl border border-border/60 bg-secondary/40 p-3">
      {fields.map((field) => (
        <div key={`${field.key}-${field.label}`} className="min-w-0">
          {field.label && <p className="truncate text-xs uppercase tracking-caps text-muted-foreground">{field.label}</p>}
          <p className="truncate text-sm font-semibold text-foreground">{field.value}</p>
        </div>
      ))}
    </div>
  );
}

/**
 * Full-screen pass presentation sheet with scannable QR/Code128/PDF417/Aztec barcode, brightness boost toggle,
 * NFC pass tap handoff, structured pass fields, and pin/archive/delete actions.
 * @model spec/app/wallet/passes.md
 */
export function PassDetailSheet({ passing, record, selectedForScreen }: PassDetailSheetProps) {
  const { state, can, send } = passing;
  const [confirmDelete, setConfirmDelete] = useState(false);
  const sheet = useRef<HTMLDivElement>(null);
  const closeButton = useRef<HTMLButtonElement>(null);

  const close = { type: "closeDetail" } as const;
  const toggleBright = { type: "toggleBrightness" } as const;
  const startNfc = { type: "startNfcTap" } as const;
  const stopNfc = { type: "stopNfcTap" } as const;
  const pin = { type: "pinPass", id: record.id, pinned: !record.pinned } as const;
  const archive = { type: "archivePass", id: record.id, archived: !record.archived } as const;
  const remove = { type: "deletePass", id: record.id } as const;
  const openBank = { type: "openBankLink", id: record.id } as const;
  const offered = selectedForScreen !== undefined && !confirmDelete && state.selected === record.id && can(close);

  const returnedToDeck = (button: HTMLButtonElement) => {
    const panel = sheet.current;
    const deck = walletSections(button.ownerDocument);
    if (!offered || selectedForScreen?.() !== record || !panel?.contains(button) || deck === null
      || panel.getAttribute("data-state") !== "open" || seeScreen(button.ownerDocument)?.root !== panel) return undefined;
    return (anchor: Element) => anchor === deck && !panel.isConnected && deck.getAttribute("data-state") === "open"
      && deck.querySelector('[data-alpha-wallet-tab="PassesTab"][aria-selected="true"]') !== null;
  };
  const bindClose = (button: HTMLButtonElement | null) => {
    if (button === null) return;
    closeButton.current = button;
    const retireVisit = bindScreenControlVisit(button, record);
    const retireDestination = thinScreenDestination(button, () => returnedToDeck(button), record);
    return () => {
      retireDestination();
      retireVisit();
      if (closeButton.current === button) closeButton.current = null;
    };
  };
  const onClose = () => {
    if (!can(close)) return;
    const button = closeButton.current;
    const returned = button === null ? undefined : returnedToDeck(button);
    const closed = send(close);
    if (button === null || returned === undefined) { void closed; return; }
    reportScreenPress(button, closed.then(() => () => {
      const latest = seeScreen(button.ownerDocument)?.root;
      return latest !== undefined && returned(latest);
    }));
  };

  const summaryFields = [...record.headerFields, ...record.primaryFields, ...record.secondaryFields, ...record.auxiliaryFields];
  const cardStyle = record.backgroundColor
    ? { backgroundColor: record.backgroundColor, color: record.foregroundColor || "var(--primary-foreground)" }
    : undefined;

  return (
    <>
      <Sheet open onOpenChange={(open) => { if (!open) onClose(); }}>
        <SheetContent ref={sheet} title={<span data-screen-withheld="">{record.title}</span>}
          description={<span data-screen-withheld="">{KIND_LABELS[record.kind]}</span>} closeLabel="Close pass" withAskAlpha={offered}
          data-alpha-thin-layer={offered ? walletPassDetailLayer : undefined}
          closeButtonProps={offered ? { ref: bindClose, "data-alpha-thin-control": walletSectionsLayer, "data-screen-press-receipt": "" } : undefined}>
          <div className="flex flex-col gap-4 pb-2" data-screen-withheld="">
            <div className="overflow-hidden rounded-xl border border-border/60 bg-card p-4" style={cardStyle}>
              <div className="flex items-center justify-between gap-2">
                <div className="flex min-w-0 items-center gap-2.5">
                  {record.logoDataUrl && (
                    <img src={record.logoDataUrl} alt="" className="size-8 shrink-0 rounded-md object-contain" />
                  )}
                  <div className="min-w-0">
                    <p className="truncate text-xs opacity-80">{record.organizationName || KIND_LABELS[record.kind]}</p>
                    <p className="truncate text-lg font-semibold">{record.title}</p>
                  </div>
                </div>
                {record.pinned && <Pin aria-label="Pinned pass" className="size-4 shrink-0" />}
              </div>
              {record.subtitle && <p className="mt-1 truncate text-sm opacity-85">{record.subtitle}</p>}
              {record.stripDataUrl && (
                <img src={record.stripDataUrl} alt="" className="mt-3 max-h-28 w-full rounded-lg object-cover" />
              )}
            </div>

            {record.kind === "BankLink" ? (
              <div className="flex flex-col gap-3 rounded-xl border border-border/60 bg-secondary/40 p-4">
                <p className="text-sm text-muted-foreground">
                  Opens {record.subtitle} in Alpha Browser. Alpha Wallet never stores credit or debit card numbers.
                </p>
                <Button disabled={!can(openBank)} onClick={() => void send(openBank)}>
                  <ExternalLink className="size-4" />
                  Open in Alpha Browser
                </Button>
              </div>
            ) : (
              <>
                <PassBarcode format={record.barcodeFormat} value={record.barcodeValue} altText={record.altText} title={record.title} />

                <div className="flex flex-wrap gap-2">
                  {record.barcodeFormat !== "NoBarcode" && can(toggleBright) && (
                    <Button size="sm" variant={state.brightnessBoosted ? "primary" : "secondary"} onClick={() => void send(toggleBright)}>
                      <Sun className="size-4" />
                      {state.brightnessBoosted ? "Max brightness on" : "Boost brightness"}
                    </Button>
                  )}
                  {record.hasNfc && state.nfc !== "NfcReady" && can(startNfc) && (
                    <Button size="sm" variant="secondary" onClick={() => void send(startNfc)}>
                      <Nfc className="size-4" />
                      Tap with NFC
                    </Button>
                  )}
                  {record.hasNfc && state.nfc === "NfcReady" && can(stopNfc) && (
                    <Button size="sm" variant="outline" onClick={() => void send(stopNfc)}>
                      <Nfc className="size-4" />
                      Cancel NFC tap
                    </Button>
                  )}
                </div>

                {record.hasNfc && state.nfc !== "NfcIdle" && (
                  <Alert variant={state.nfc === "NfcTapped" ? "ok" : state.nfc === "NfcUnavailable" ? "warn" : "info"}>
                    <div className="flex items-center gap-2">
                      <StatusDot
                        status={state.nfc === "NfcTapped" ? "ok" : state.nfc === "NfcUnavailable" ? "warn" : "busy"}
                        label={state.nfc}
                      />
                      <span className="text-sm">
                        {state.nfc === "NfcReady"
                          ? "Hold your phone near the NFC reader..."
                          : state.nfc === "NfcTapped"
                            ? "NFC pass tapped."
                            : "NFC is unavailable on this device. Scan the barcode above instead."}
                      </span>
                    </div>
                  </Alert>
                )}
              </>
            )}

            <FieldGrid fields={summaryFields} label="Pass details" />

            {record.backFields.length > 0 && (
              <ListGroup heading="More info">
                {record.backFields.map((field) => (
                  <ListRow key={`${field.key}-${field.label}`} title={field.label || field.key} detail={field.value} />
                ))}
              </ListGroup>
            )}

            <div className="flex flex-wrap gap-2 pt-1">
              {!record.archived && can(pin) && (
                <Button size="sm" variant="secondary" onClick={() => void send(pin)}>
                  {record.pinned ? <PinOff className="size-4" /> : <Pin className="size-4" />}
                  {record.pinned ? "Unpin" : "Pin"}
                </Button>
              )}
              {can(archive) && (
                <Button size="sm" variant="secondary" onClick={() => void send(archive)}>
                  {record.archived ? <ArchiveRestore className="size-4" /> : <Archive className="size-4" />}
                  {record.archived ? "Unarchive" : "Archive"}
                </Button>
              )}
              {can(remove) && (
                <Button size="sm" variant="ghost" onClick={() => setConfirmDelete(true)}>
                  <Trash2 className="size-4" />
                  Delete
                </Button>
              )}
            </div>
          </div>
        </SheetContent>
      </Sheet>

      <ConfirmDialog
        open={confirmDelete}
        title="Delete pass?"
        confirmLabel="Delete pass"
        destructive
        withheld
        onConfirm={() => {
          setConfirmDelete(false);
          if (can(remove)) void send(remove);
        }}
        onCancel={() => setConfirmDelete(false)}
      >
        Remove {record.title} from this device.
      </ConfirmDialog>
    </>
  );
}
