// spec/app/wallet/passes.md, "Story: Add or import a pass while rejecting raw payment card numbers"
import { Alert, Button, Chip, Input, Label, ListGroup, ListRow, Sheet, SheetContent } from "@repo/ui";
import type { ManagedRuntime } from "effect";
import { Building2, FileUp, ShieldAlert, Ticket } from "lucide-react";
import { useRef, useState } from "react";
import type { BarcodeFormat, Machine as PassesMachine, PassKind } from "../../gen/app__wallet__passes.effect.vibe";
import { bindScreenFill, reportScreenPress, seeScreen, walletPassDraftFields, walletPassDraftLayer, walletSections, walletSectionsLayer } from "../assistant/screen-dom.ts";
import { thinScreenDestination } from "../assistant/thin-web-screen.ts";
import type { Passing } from "./machines.ts";
import { type PassRecords, importPkpassBytes, saveBankQuickLink, saveManualPass } from "./passes.vibe";
import { BANK_PRESETS, containsPaymentCardData, passTextLimits, type PassField } from "./pkpass.ts";

/** Props for the Add Pass / Import .pkpass / Add Bank Quick-Link sheet. */
export interface AddPassSheetProps {
  readonly passing: Passing;
  readonly runtime: ManagedRuntime.ManagedRuntime<PassesMachine | PassRecords, unknown>;
  readonly initialMode: "import" | "manual" | "bank";
  readonly publicPasses: boolean;
}

const MANUAL_KINDS: readonly { readonly kind: Exclude<PassKind, "BankLink">; readonly label: string }[] = [
  { kind: "BoardingPass", label: "Boarding pass" },
  { kind: "EventTicket", label: "Event ticket" },
  { kind: "LoyaltyCard", label: "Loyalty card" },
  { kind: "MembershipCard", label: "Membership" },
  { kind: "TransitPass", label: "Transit pass" },
];

const BARCODE_FORMATS: readonly { readonly format: BarcodeFormat; readonly label: string }[] = [
  { format: "Qr", label: "QR" },
  { format: "Code128", label: "Code 128" },
  { format: "Pdf417", label: "PDF417" },
  { format: "Aztec", label: "Aztec" },
  { format: "NoBarcode", label: "None" },
];

/**
 * Sheet to import an Apple Wallet `.pkpass` archive, add a manual barcode/NFC pass, or add a safe HTTPS banking
 * quick-link while strictly refusing raw payment card numbers (PAN/CVV).
 * @model spec/app/wallet/passes.md
 */
function bindWalletPassField(input: HTMLInputElement | null, readSheet: () => HTMLDivElement | null, limit: number, set: (value: string) => void) {
  if (input === null) return undefined;
  return bindScreenFill(input, (value) => {
    const panel = readSheet();
    if (!panel?.hasAttribute("data-alpha-wallet-safe-pass-draft") || !panel.contains(input) || input.value !== ""
      || value.trim() === "" || value.length > limit || /[\p{Cc}\u2028\u2029]/u.test(value)
      || containsPaymentCardData([value])) return undefined;
    const peers = Array.from(panel.querySelectorAll<HTMLInputElement>("input[data-alpha-wallet-pass-field]"))
      .filter((peer) => peer !== input).map((peer) => ({ peer, value: peer.value }));
    if (peers.length !== walletPassDraftFields.length - 1) return undefined;
    return {
      apply: () => set(value),
      confirmed: () => panel.isConnected && readSheet() === panel && panel.hasAttribute("data-alpha-wallet-safe-pass-draft")
        && panel.contains(input) && input.value === value && peers.every((entry) => panel.contains(entry.peer) && entry.peer.value === entry.value),
      retainedField: true,
      waitForReadback: true,
    };
  });
}

export function AddPassSheet({ passing, runtime, initialMode, publicPasses }: AddPassSheetProps) {
  const { can, send } = passing;
  const [mode, setMode] = useState<"import" | "manual" | "bank">(initialMode);
  const [kind, setKind] = useState<Exclude<PassKind, "BankLink">>("LoyaltyCard");
  const [title, setTitle] = useState("");
  const [subtitle, setSubtitle] = useState("");
  const [organization, setOrganization] = useState("");
  const [barcodeFormat, setBarcodeFormat] = useState<BarcodeFormat>("Code128");
  const [barcodeValue, setBarcodeValue] = useState("");
  const [nfcMessage, setNfcMessage] = useState("");
  const [fieldLabel, setFieldLabel] = useState("");
  const [fieldValue, setFieldValue] = useState("");
  const [bankName, setBankName] = useState("");
  const [bankUrl, setBankUrl] = useState("");
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  const fileInputRef = useRef<HTMLInputElement>(null);
  const sheetRef = useRef<HTMLDivElement>(null);
  const closeButtonRef = useRef<HTMLButtonElement | null>(null);

  const close = { type: "closeAdd" } as const;
  const manual = publicPasses && initialMode === "manual" && mode === "manual";
  const safeDraft = manual && !busy && kind === "LoyaltyCard" && barcodeFormat === "Code128"
    && [barcodeValue, nfcMessage, fieldLabel, fieldValue, bankName, bankUrl, error].every((value) => value === "")
    && title.length <= passTextLimits.title && organization.length <= passTextLimits.organizationName && subtitle.length <= passTextLimits.subtitle
    && !containsPaymentCardData([title, organization, subtitle]);
  const pristine = safeDraft && title === "" && organization === "" && subtitle === "";
  const closedToPasses = (element: HTMLButtonElement) => {
    const panel = sheetRef.current;
    const sections = walletSections(element.ownerDocument);
    if (!pristine || !can(close) || !panel?.contains(element) || sections === null || panel.getAttribute("data-state") !== "open") return undefined;
    return (anchor: Element) => anchor === sections && !panel.isConnected && sections.getAttribute("data-state") === "open"
      && sections.querySelector('[data-alpha-wallet-tab="PassesTab"][aria-selected="true"]') !== null;
  };
  const bindClose = (element: HTMLButtonElement | null) => {
    closeButtonRef.current = element;
    if (element === null) return;
    const dispose = thinScreenDestination(element, () => closedToPasses(element), walletSections(element.ownerDocument) ?? undefined);
    return () => { dispose(); if (closeButtonRef.current === element) closeButtonRef.current = null; };
  };
  const onClose = () => {
    if (!can(close)) return;
    const button = closeButtonRef.current;
    const arrived = button === null ? undefined : closedToPasses(button);
    const closed = send(close);
    if (button === null || arrived === undefined) { void closed; return; }
    reportScreenPress(button, closed.then(() => () => {
      const shown = seeScreen(button.ownerDocument);
      return shown?.root !== undefined && arrived(shown.root);
    }));
  };
  const passFieldAttrs = (label: typeof walletPassDraftFields[number], text: string) => ({
    "data-alpha-wallet-pass-field": label,
    "data-alpha-thin-control": safeDraft && text === "" ? "" : undefined,
    "data-screen-value-withheld": "",
  });
  const bindTitleField = (input: HTMLInputElement | null) => bindWalletPassField(input, () => sheetRef.current, passTextLimits.title, setTitle);
  const bindOrganizationField = (input: HTMLInputElement | null) => bindWalletPassField(input, () => sheetRef.current, passTextLimits.organizationName, setOrganization);
  const bindSubtitleField = (input: HTMLInputElement | null) => bindWalletPassField(input, () => sheetRef.current, passTextLimits.subtitle, setSubtitle);

  const handleFile = async (file: File | undefined) => {
    if (!file) return;
    setError("");
    setBusy(true);
    try {
      const bytes = new Uint8Array(await file.arrayBuffer());
      const result = await runtime.runPromise(importPkpassBytes(bytes));
      if (!result.ok) setError(result.message);
    } finally {
      setBusy(false);
    }
  };

  const handleManualSubmit = async () => {
    setError("");
    const fields: PassField[] = fieldValue.trim() !== ""
      ? [{ key: "custom", label: fieldLabel.trim() || "Details", value: fieldValue.trim() }]
      : [];
    const result = await runtime.runPromise(saveManualPass({
      kind,
      title,
      subtitle,
      organizationName: organization,
      barcodeFormat,
      barcodeValue,
      nfcMessage,
      fields,
    }));
    if (!result.ok) setError(result.message);
  };

  const handleBankSubmit = async (name: string, url: string, accent = "") => {
    setError("");
    const result = await runtime.runPromise(saveBankQuickLink(name, url, accent));
    if (!result.ok) setError(result.message);
  };

  return (
    <Sheet open onOpenChange={(open) => { if (!open) onClose(); }}>
      <SheetContent ref={sheetRef} title="Add to Passes" closeLabel="Close add pass" withAskAlpha={manual}
        data-alpha-thin-layer={manual ? walletPassDraftLayer : undefined} data-alpha-thin-describe={manual ? "" : undefined}
        data-alpha-wallet-safe-pass-draft={safeDraft ? "" : undefined}
        closeButtonProps={pristine ? { ref: bindClose, "data-alpha-thin-control": walletSectionsLayer, "data-screen-press-receipt": "" } : undefined}>
        <div className="flex flex-col gap-4 pb-2">
          <div className="flex gap-2" role="group" aria-label="Add pass mode" data-screen-withheld="">
            <Chip pressed={mode === "import"} onPressedChange={() => { setError(""); setMode("import"); }}>
              <FileUp className="size-4" />
              Import .pkpass
            </Chip>
            <Chip pressed={mode === "manual"} onPressedChange={() => { setError(""); setMode("manual"); }}>
              <Ticket className="size-4" />
              Add card
            </Chip>
            <Chip pressed={mode === "bank"} onPressedChange={() => { setError(""); setMode("bank"); }}>
              <Building2 className="size-4" />
              Bank link
            </Chip>
          </div>

          {error && <Alert variant="warn" data-screen-withheld="">{error}</Alert>}

          {mode === "import" && (
            <div className="flex flex-col gap-3 rounded-xl border border-border/60 bg-secondary/40 p-4" data-screen-withheld="">
              <p className="text-sm text-foreground">
                Import an open Apple Wallet <span className="font-mono">.pkpass</span> boarding pass, event ticket, loyalty card, or transit pass.
              </p>
              <Input
                ref={fileInputRef}
                type="file"
                accept=".pkpass,application/vnd.apple.pkpass"
                aria-label="Choose .pkpass file"
                hidden
                className="hidden"
                onChange={(event) => {
                  const file = event.target.files?.[0];
                  event.target.value = "";
                  void handleFile(file);
                }}
              />
              <Button loading={busy} onClick={() => fileInputRef.current?.click()}>
                <FileUp className="size-4" />
                Choose .pkpass file
              </Button>
            </div>
          )}

          {mode === "manual" && (
            <div className="flex flex-col gap-3">
              <div className="flex flex-wrap gap-1.5" role="group" aria-label="Pass type" data-screen-withheld="">
                {MANUAL_KINDS.map((option) => (
                  <Chip key={option.kind} pressed={kind === option.kind} onPressedChange={() => setKind(option.kind)}>
                    {option.label}
                  </Chip>
                ))}
              </div>
              <div className="flex flex-col gap-1.5">
                <Label htmlFor="wallet-pass-title">Pass title</Label>
                <Input id="wallet-pass-title" aria-label="Pass title" value={title} onChange={(e) => setTitle(e.target.value)}
                  ref={safeDraft && title === "" ? bindTitleField : undefined} {...passFieldAttrs("Pass title", title)}
                  placeholder="e.g. Blue Bottle Rewards or SFO to NRT" />
              </div>
              <div className="grid grid-cols-2 gap-2">
                <div className="flex flex-col gap-1.5">
                  <Label htmlFor="wallet-pass-org">Issuer</Label>
                  <Input id="wallet-pass-org" aria-label="Issuer" value={organization} onChange={(e) => setOrganization(e.target.value)}
                    ref={safeDraft && organization === "" ? bindOrganizationField : undefined} {...passFieldAttrs("Issuer", organization)} placeholder="e.g. United" />
                </div>
                <div className="flex flex-col gap-1.5">
                  <Label htmlFor="wallet-pass-subtitle">Subtitle</Label>
                  <Input id="wallet-pass-subtitle" aria-label="Subtitle" value={subtitle} onChange={(e) => setSubtitle(e.target.value)}
                    ref={safeDraft && subtitle === "" ? bindSubtitleField : undefined} {...passFieldAttrs("Subtitle", subtitle)} placeholder="e.g. Gate G12 / Seat 4A" />
                </div>
              </div>
              <div className="contents" data-screen-withheld="">
              <div className="flex flex-wrap gap-1.5" role="group" aria-label="Barcode format">
                {BARCODE_FORMATS.map((option) => (
                  <Chip key={option.format} pressed={barcodeFormat === option.format} onPressedChange={() => setBarcodeFormat(option.format)}>
                    {option.label}
                  </Chip>
                ))}
              </div>
              {barcodeFormat !== "NoBarcode" && (
                <div className="flex flex-col gap-1.5">
                  <Label htmlFor="wallet-pass-barcode">Barcode or member code</Label>
                  <Input id="wallet-pass-barcode" aria-label="Barcode or member code" value={barcodeValue} onChange={(e) => setBarcodeValue(e.target.value)} placeholder="Member ID, ticket code, or boarding payload" />
                </div>
              )}
              <div className="grid grid-cols-2 gap-2">
                <div className="flex flex-col gap-1.5">
                  <Label htmlFor="wallet-pass-field-label">Detail label</Label>
                  <Input id="wallet-pass-field-label" aria-label="Detail label" value={fieldLabel} onChange={(e) => setFieldLabel(e.target.value)} placeholder="e.g. Seat or Points" />
                </div>
                <div className="flex flex-col gap-1.5">
                  <Label htmlFor="wallet-pass-field-value">Detail value</Label>
                  <Input id="wallet-pass-field-value" aria-label="Detail value" value={fieldValue} onChange={(e) => setFieldValue(e.target.value)} placeholder="e.g. 14A or 2,450" />
                </div>
              </div>
              <div className="flex flex-col gap-1.5">
                <Label htmlFor="wallet-pass-nfc">NFC tap payload (optional)</Label>
                <Input id="wallet-pass-nfc" aria-label="NFC tap payload (optional)" value={nfcMessage} onChange={(e) => setNfcMessage(e.target.value)} placeholder="Open NDEF pass identifier" />
              </div>
              <Button disabled={title.trim() === ""} onClick={() => void handleManualSubmit()}>
                Save pass
              </Button>
              </div>
            </div>
          )}

          {mode === "bank" && (
            <div className="flex flex-col gap-3" data-screen-withheld="">
              <div className="flex items-start gap-2 rounded-xl border border-border/60 bg-secondary/40 p-3 text-xs text-muted-foreground">
                <ShieldAlert aria-hidden className="mt-0.5 size-4 shrink-0" />
                <span>Bank quick-links open in Alpha Browser. Alpha Wallet never stores raw credit or debit card numbers or CVVs.</span>
              </div>
              <div className="flex flex-col gap-1.5">
                <Label htmlFor="wallet-bank-name">Bank name</Label>
                <Input id="wallet-bank-name" aria-label="Bank name" value={bankName} onChange={(e) => setBankName(e.target.value)} placeholder="e.g. Mercury" />
              </div>
              <div className="flex flex-col gap-1.5">
                <Label htmlFor="wallet-bank-url">HTTPS portal URL</Label>
                <Input id="wallet-bank-url" aria-label="HTTPS portal URL" value={bankUrl} onChange={(e) => setBankUrl(e.target.value)} placeholder="https://app.mercury.com" />
              </div>
              <Button disabled={bankUrl.trim() === ""} onClick={() => void handleBankSubmit(bankName, bankUrl)}>
                Save bank quick-link
              </Button>
              <ListGroup heading="Popular banks">
                {BANK_PRESETS.map((preset) => (
                  <ListRow
                    key={preset.url}
                    title={preset.name}
                    detail={preset.host}
                    trailing={<Button size="sm" variant="secondary" onClick={() => void handleBankSubmit(preset.name, preset.url, preset.accent)}>Add</Button>}
                  />
                ))}
              </ListGroup>
            </div>
          )}
        </div>
      </SheetContent>
    </Sheet>
  );
}
