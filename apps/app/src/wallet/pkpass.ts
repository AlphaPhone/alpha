// spec/app/wallet/passes.md, "Story: Hold my passes, boarding passes, tickets, loyalty cards, and safe bank links"; spec/app/wallet/passes.md, "Story: Add or import a pass while rejecting raw payment card numbers"
import type { BarcodeFormat, PassKind, PassSummary } from "../../gen/app__wallet__passes.ts";

export const passTextLimits = { title: 120, organizationName: 100, subtitle: 140 } as const;

/** One structured field displayed on a pass face or back. */
export interface PassField {
  readonly key: string;
  readonly label: string;
  readonly value: string;
}

/** Rich on-device record for one pass, ticket, loyalty card, or safe bank quick-link. Never holds raw payment card PAN/CVV. */
export interface PassRecord {
  readonly id: string;
  readonly kind: PassKind;
  readonly title: string;
  readonly subtitle: string;
  readonly organizationName: string;
  readonly serialNumber: string;
  readonly barcodeFormat: BarcodeFormat;
  readonly barcodeValue: string;
  readonly altText: string;
  readonly hasNfc: boolean;
  readonly nfcMessage: string;
  readonly bankUrl: string;
  readonly backgroundColor: string;
  readonly foregroundColor: string;
  readonly labelColor: string;
  readonly logoDataUrl: string;
  readonly stripDataUrl: string;
  readonly headerFields: readonly PassField[];
  readonly primaryFields: readonly PassField[];
  readonly secondaryFields: readonly PassField[];
  readonly auxiliaryFields: readonly PassField[];
  readonly backFields: readonly PassField[];
  readonly relevantDate: string;
  readonly pinned: boolean;
  readonly archived: boolean;
}

/** Curated safe banking web portal presets that open in Alpha Browser without storing card credentials. */
export const BANK_PRESETS: readonly { readonly name: string; readonly host: string; readonly url: string; readonly accent: string }[] = [
  { name: "Chase", host: "secure.chase.com", url: "https://secure.chase.com", accent: "#117aca" },
  { name: "Bank of America", host: "secure.bankofamerica.com", url: "https://secure.bankofamerica.com", accent: "#c41230" },
  { name: "Citi", host: "online.citi.com", url: "https://online.citi.com", accent: "#003b70" },
  { name: "Capital One", host: "myaccounts.capitalone.com", url: "https://myaccounts.capitalone.com", accent: "#004977" },
  { name: "Wells Fargo", host: "connect.secure.wellsfargo.com", url: "https://connect.secure.wellsfargo.com", accent: "#b31b1b" },
  { name: "American Express", host: "global.americanexpress.com", url: "https://global.americanexpress.com", accent: "#006fcf" },
  { name: "Mercury", host: "app.mercury.com", url: "https://app.mercury.com", accent: "#3b4252" },
  { name: "Charles Schwab", host: "client.schwab.com", url: "https://client.schwab.com", accent: "#0073b1" },
];

const MAX_ARCHIVE_BYTES = 5 * 1024 * 1024;
const MAX_ENTRY_BYTES = 2 * 1024 * 1024;
const MAX_IMAGE_BYTES = 512 * 1024;
const MAX_ENTRIES = 64;
const ZIP_EOCD_SIG = 0x06054b50;
const ZIP_CD_SIG = 0x02014b50;
const ZIP_LOCAL_SIG = 0x04034b50;

const IIN_PREFIX = /^(?:4\d{12}(?:\d{3})?(?:\d{3})?|5[1-5]\d{14}|2(?:22[1-9]|2[3-9]\d|[3-6]\d\d|7[01]\d|720)\d{12}|3[47]\d{13}|6(?:011|5\d\d|4[4-9]\d)\d{12}|35(?:2[89]|[3-8]\d)\d{12}|3(?:0[0-5]|[68]\d)\d{11}|62\d{14,17})$/;
const CARD_SECRET_LABEL = /\b(?:cvv|cvc|cvv2|cid|security\s*code|card\s*number|pan)\b/i;

/** Returns whether a digit string satisfies the ISO/IEC 7812 Luhn checksum. */
export function luhnValid(digits: string): boolean {
  if (!/^\d{13,19}$/.test(digits)) return false;
  let sum = 0;
  let doubleNext = false;
  for (let i = digits.length - 1; i >= 0; i -= 1) {
    let n = digits.charCodeAt(i) - 48;
    if (doubleNext) {
      n *= 2;
      if (n > 9) n -= 9;
    }
    sum += n;
    doubleNext = !doubleNext;
  }
  return sum % 10 === 0;
}

/** Detects whether text contains a raw payment card Primary Account Number (PAN) matching major card IINs and Luhn checksum, in one group of digits or in neighbouring groups. */
export function looksLikePaymentCardPan(text: string): boolean {
  for (const [run] of text.matchAll(/\d+(?:[\s-]+\d+)*/g)) {
    const groups = run.split(/[\s-]+/);
    for (let first = 0; first < groups.length; first += 1) {
      let digits = "";
      for (let next = first; next < groups.length && digits.length < 19; next += 1) {
        digits += groups[next] ?? "";
        if (IIN_PREFIX.test(digits) && luhnValid(digits)) return true;
      }
    }
  }
  return false;
}

/** Returns true if any text or labeled field in a pass candidate carries a raw payment card PAN or CVV security code. */
export function containsPaymentCardData(
  texts: readonly string[],
  fields: readonly PassField[] = [],
): boolean {
  for (const value of texts) {
    if (value && looksLikePaymentCardPan(value)) return true;
  }
  for (const field of fields) {
    if (looksLikePaymentCardPan(field.value) || looksLikePaymentCardPan(field.label)) return true;
    const labelText = `${field.key} ${field.label}`;
    if (CARD_SECRET_LABEL.test(labelText) && /^\d{3,4}$/.test(field.value.trim())) return true;
  }
  return false;
}

/** Validates a banking quick-link URL: HTTPS only, valid hostname, no embedded credentials, max 512 chars. @throws {never} */
export function validateBankLinkUrl(raw: string): { readonly ok: true; readonly url: string; readonly host: string } | { readonly ok: false; readonly reason: string } {
  const trimmed = raw.trim();
  if (trimmed === "" || trimmed.length > 512) return { ok: false, reason: "Enter an HTTPS bank URL." };
  const candidate = /^https?:\/\//i.test(trimmed) ? trimmed : `https://${trimmed}`;
  let parsed: URL;
  try {
    parsed = new URL(candidate);
  } catch {
    return { ok: false, reason: "Enter a valid HTTPS bank URL." };
  }
  if (parsed.protocol !== "https:") return { ok: false, reason: "Bank quick-links must use https://." };
  if (parsed.username !== "" || parsed.password !== "") return { ok: false, reason: "Bank quick-links cannot include credentials." };
  if (!parsed.hostname || !parsed.hostname.includes(".")) return { ok: false, reason: "Enter a full bank domain name." };
  return { ok: true, url: parsed.toString(), host: parsed.hostname };
}

/** Maps a rich on-device PassRecord to the bounded PassSummary held in the formal Passes state machine. @throws {never} */
export function summaryOf(record: PassRecord): PassSummary {
  const fields = [...record.headerFields, ...record.primaryFields, ...record.secondaryFields, ...record.auxiliaryFields, ...record.backFields];
  const rawPanPresent = containsPaymentCardData(
    [record.title, record.subtitle, record.organizationName, record.serialNumber, record.barcodeValue, record.altText, record.nfcMessage, record.bankUrl],
    fields,
  );
  return {
    id: record.id,
    kind: record.kind,
    title: record.title,
    subtitle: record.subtitle,
    barcodeFormat: record.kind === "BankLink" ? "NoBarcode" : record.barcodeFormat,
    hasNfc: record.kind === "BankLink" ? false : record.hasNfc,
    pinned: record.archived ? false : record.pinned,
    archived: record.archived,
    rawPanPresent,
  };
}

function sanitizeColor(raw: unknown): string {
  if (typeof raw !== "string") return "";
  const trimmed = raw.trim();
  if (/^#[0-9a-fA-F]{3,8}$/.test(trimmed)) return trimmed;
  if (/^rgba?\(\s*\d{1,3}\s*,\s*\d{1,3}\s*,\s*\d{1,3}(?:\s*,\s*(?:0|1|0?\.\d+))?\s*\)$/.test(trimmed)) return trimmed;
  return "";
}

function sanitizeEntryPath(name: string): string | undefined {
  if (name === "" || name.startsWith("/") || name.includes("\\") || name.includes("\0")) return undefined;
  const parts = name.split("/");
  if (parts.some((part) => part === "..")) return undefined;
  return name;
}

async function inflateRaw(compressed: Uint8Array): Promise<Uint8Array> {
  if (typeof DecompressionStream === "undefined") {
    throw new Error("Deflate decompression is unavailable in this environment.");
  }
  const stream = new Blob([Uint8Array.from(compressed)]).stream().pipeThrough(new DecompressionStream("deflate-raw"));
  const reader = stream.getReader();
  const chunks: Uint8Array[] = [];
  let total = 0;
  for (;;) {
    const step = await reader.read();
    if (step.done) break;
    total += step.value.byteLength;
    if (total > MAX_ENTRY_BYTES) {
      await reader.cancel();
      throw new Error("Pass archive entry exceeds the 2 MB limit.");
    }
    chunks.push(step.value);
  }
  const out = new Uint8Array(total);
  let offset = 0;
  for (const chunk of chunks) {
    out.set(chunk, offset);
    offset += chunk.byteLength;
  }
  return out;
}

/** Extracts entries from a bounded ZIP archive (.pkpass) using STORE (0) or raw DEFLATE (8). */
export async function unzipEntries(bytes: Uint8Array): Promise<Map<string, Uint8Array>> {
  if (bytes.byteLength < 22 || bytes.byteLength > MAX_ARCHIVE_BYTES) {
    throw new Error("Pass file must be a valid .pkpass archive under 5 MB.");
  }
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
  let eocdOffset = -1;
  const minOffset = Math.max(0, bytes.byteLength - 65_557);
  for (let pos = bytes.byteLength - 22; pos >= minOffset; pos -= 1) {
    if (view.getUint32(pos, true) === ZIP_EOCD_SIG) {
      eocdOffset = pos;
      break;
    }
  }
  if (eocdOffset < 0) throw new Error("Not a valid .pkpass ZIP archive.");
  const entryCount = view.getUint16(eocdOffset + 10, true);
  const cdSize = view.getUint32(eocdOffset + 12, true);
  const cdOffset = view.getUint32(eocdOffset + 16, true);
  if (entryCount === 0 || entryCount > MAX_ENTRIES) throw new Error("Pass archive entry count is out of bounds.");
  if (cdOffset + cdSize > bytes.byteLength) throw new Error("Pass archive directory is truncated.");

  const decoder = new TextDecoder("utf-8", { fatal: false });
  const entries = new Map<string, Uint8Array>();
  let cursor = cdOffset;
  for (let i = 0; i < entryCount; i += 1) {
    if (cursor + 46 > bytes.byteLength || view.getUint32(cursor, true) !== ZIP_CD_SIG) {
      throw new Error("Corrupted pass archive central directory.");
    }
    const method = view.getUint16(cursor + 10, true);
    const compressedSize = view.getUint32(cursor + 20, true);
    const uncompressedSize = view.getUint32(cursor + 24, true);
    const nameLen = view.getUint16(cursor + 28, true);
    const extraLen = view.getUint16(cursor + 30, true);
    const commentLen = view.getUint16(cursor + 32, true);
    const localOffset = view.getUint32(cursor + 42, true);
    const rawName = decoder.decode(bytes.subarray(cursor + 46, cursor + 46 + nameLen));
    cursor += 46 + nameLen + extraLen + commentLen;
    if (rawName.endsWith("/")) continue;
    const safeName = sanitizeEntryPath(rawName);
    if (!safeName) throw new Error("Pass archive contains an unsafe entry path.");
    if (uncompressedSize > MAX_ENTRY_BYTES) throw new Error("Pass archive entry exceeds the 2 MB limit.");
    if (localOffset + 30 > bytes.byteLength || view.getUint32(localOffset, true) !== ZIP_LOCAL_SIG) {
      throw new Error("Corrupted pass archive file header.");
    }
    const localNameLen = view.getUint16(localOffset + 26, true);
    const localExtraLen = view.getUint16(localOffset + 28, true);
    const dataStart = localOffset + 30 + localNameLen + localExtraLen;
    if (dataStart + compressedSize > bytes.byteLength) throw new Error("Pass archive data is truncated.");
    const slice = bytes.subarray(dataStart, dataStart + compressedSize);
    if (method === 0) {
      entries.set(safeName, Uint8Array.from(slice));
    } else if (method === 8) {
      entries.set(safeName, await inflateRaw(slice));
    } else {
      throw new Error(`Unsupported ZIP compression method (${method}).`);
    }
  }
  return entries;
}

function asRecord(value: unknown): Record<string, unknown> | undefined {
  return typeof value === "object" && value !== null && !Array.isArray(value) ? value as Record<string, unknown> : undefined;
}

function asString(value: unknown): string {
  if (typeof value === "string") return value.trim();
  if (typeof value === "number" && Number.isFinite(value)) return String(value);
  return "";
}

function parseFields(raw: unknown): PassField[] {
  if (!Array.isArray(raw)) return [];
  const out: PassField[] = [];
  for (const item of raw.slice(0, 16)) {
    const obj = asRecord(item);
    if (!obj) continue;
    const key = asString(obj.key);
    const value = asString(obj.value);
    if (value === "") continue;
    out.push({ key: key || `f${out.length}`, label: asString(obj.label), value });
  }
  return out;
}

function imageDataUrl(entries: Map<string, Uint8Array>, candidates: readonly string[]): string {
  for (const name of candidates) {
    const data = entries.get(name);
    if (!data || data.byteLength < 8 || data.byteLength > MAX_IMAGE_BYTES) continue;
    const isPng = data[0] === 0x89 && data[1] === 0x50 && data[2] === 0x4e && data[3] === 0x47;
    const isJpeg = data[0] === 0xff && data[1] === 0xd8 && data[2] === 0xff;
    if (!isPng && !isJpeg) continue;
    let binary = "";
    for (let i = 0; i < data.byteLength; i += 1) binary += String.fromCharCode(data[i] ?? 0);
    return `data:${isPng ? "image/png" : "image/jpeg"};base64,${btoa(binary)}`;
  }
  return "";
}

const PK_BARCODE_MAP: Readonly<Record<string, BarcodeFormat>> = {
  PKBarcodeFormatQR: "Qr",
  PKBarcodeFormatPDF417: "Pdf417",
  PKBarcodeFormatAztec: "Aztec",
  PKBarcodeFormatCode128: "Code128",
};

function detectStyle(pass: Record<string, unknown>): { readonly kind: PassKind; readonly section: Record<string, unknown> | undefined } {
  const boarding = asRecord(pass.boardingPass);
  if (boarding) {
    const transit = asString(boarding.transitType);
    const isTransit = transit === "PKTransitTypeTrain" || transit === "PKTransitTypeBus" || transit === "PKTransitTypeBoat";
    return { kind: isTransit ? "TransitPass" : "BoardingPass", section: boarding };
  }
  const ticket = asRecord(pass.eventTicket);
  if (ticket) return { kind: "EventTicket", section: ticket };
  const store = asRecord(pass.storeCard) ?? asRecord(pass.coupon);
  if (store) return { kind: "LoyaltyCard", section: store };
  const generic = asRecord(pass.generic);
  return { kind: "MembershipCard", section: generic };
}

/** Result of parsing an Apple Wallet `.pkpass` archive. */
export type PkpassParseResult =
  | { readonly ok: true; readonly record: PassRecord }
  | { readonly ok: false; readonly reason: "pan-rejected" | "invalid"; readonly message: string };

/** Parses a `.pkpass` archive into a validated PassRecord, rejecting raw payment card numbers and malformed archives. */
export async function parsePkpass(bytes: Uint8Array, id: string): Promise<PkpassParseResult> {
  let entries: Map<string, Uint8Array>;
  try {
    entries = await unzipEntries(bytes);
  } catch (error) {
    return { ok: false, reason: "invalid", message: error instanceof Error ? error.message : "Could not read .pkpass archive." };
  }
  const passBytes = entries.get("pass.json");
  if (!passBytes) return { ok: false, reason: "invalid", message: "Archive is missing pass.json." };
  let parsed: unknown;
  try {
    parsed = JSON.parse(new TextDecoder("utf-8").decode(passBytes));
  } catch {
    return { ok: false, reason: "invalid", message: "pass.json is not valid JSON." };
  }
  const pass = asRecord(parsed);
  if (!pass) return { ok: false, reason: "invalid", message: "pass.json must be an object." };

  const { kind, section } = detectStyle(pass);
  const headerFields = parseFields(section?.headerFields);
  const primaryFields = parseFields(section?.primaryFields);
  const secondaryFields = parseFields(section?.secondaryFields);
  const auxiliaryFields = parseFields(section?.auxiliaryFields);
  const backFields = parseFields(section?.backFields);

  const organizationName = asString(pass.organizationName);
  const description = asString(pass.description);
  const logoText = asString(pass.logoText);
  const serialNumber = asString(pass.serialNumber);
  const routeTitle = kind === "BoardingPass" && primaryFields.length >= 2
    ? `${primaryFields[0]?.value ?? ""} to ${primaryFields[1]?.value ?? ""}`
    : "";
  const title = routeTitle || logoText || description || organizationName || primaryFields[0]?.value || "Imported pass";
  const subtitleParts = [
    organizationName && organizationName !== title ? organizationName : "",
    secondaryFields[0] ? `${secondaryFields[0].label ? `${secondaryFields[0].label} ` : ""}${secondaryFields[0].value}` : "",
  ].filter(Boolean);
  const subtitle = subtitleParts.join(" / ") || description || serialNumber;

  const barcodes = Array.isArray(pass.barcodes) ? pass.barcodes : pass.barcode ? [pass.barcode] : [];
  const firstBarcode = asRecord(barcodes[0]);
  const barcodeMessage = asString(firstBarcode?.message);
  const barcodeFormat: BarcodeFormat = barcodeMessage !== ""
    ? (PK_BARCODE_MAP[asString(firstBarcode?.format)] ?? "Qr")
    : "NoBarcode";
  const altText = asString(firstBarcode?.altText);

  const nfc = asRecord(pass.nfc);
  const nfcMessage = asString(nfc?.message);
  const hasNfc = nfcMessage !== "";

  const record: PassRecord = {
    id,
    kind,
    title: title.slice(0, passTextLimits.title),
    subtitle: subtitle.slice(0, passTextLimits.subtitle),
    organizationName: organizationName.slice(0, passTextLimits.organizationName),
    serialNumber: serialNumber.slice(0, 80),
    barcodeFormat,
    barcodeValue: barcodeMessage.slice(0, 2048),
    altText: altText.slice(0, 120),
    hasNfc,
    nfcMessage: nfcMessage.slice(0, 512),
    bankUrl: "",
    backgroundColor: sanitizeColor(pass.backgroundColor),
    foregroundColor: sanitizeColor(pass.foregroundColor),
    labelColor: sanitizeColor(pass.labelColor),
    logoDataUrl: imageDataUrl(entries, ["logo@2x.png", "logo.png", "icon@2x.png", "icon.png"]),
    stripDataUrl: imageDataUrl(entries, ["strip@2x.png", "strip.png", "background@2x.png", "background.png"]),
    headerFields,
    primaryFields,
    secondaryFields,
    auxiliaryFields,
    backFields,
    relevantDate: asString(pass.relevantDate).slice(0, 64),
    pinned: false,
    archived: false,
  };

  if (summaryOf(record).rawPanPresent) {
    return {
      ok: false,
      reason: "pan-rejected",
      message: "Payment card numbers cannot be stored in Alpha Wallet. Use a bank quick-link or your banking app instead.",
    };
  }
  return { ok: true, record };
}

const VALID_KINDS = new Set<PassKind>(["BoardingPass", "EventTicket", "LoyaltyCard", "MembershipCard", "TransitPass", "BankLink"]);
const VALID_FORMATS = new Set<BarcodeFormat>(["NoBarcode", "Qr", "Pdf417", "Aztec", "Code128"]);
const SAFE_IMAGE_DATA_URL = /^data:image\/(?:png|jpeg);base64,/i;

function safeImageDataUrl(raw: unknown): string {
  const value = asString(raw);
  return SAFE_IMAGE_DATA_URL.test(value) ? value : "";
}

function decodePassRecord(raw: unknown): PassRecord | undefined {
  const obj = asRecord(raw);
  if (!obj) return undefined;
  const id = asString(obj.id);
  const kind = asString(obj.kind) as PassKind;
  const title = asString(obj.title);
  const barcodeFormat = asString(obj.barcodeFormat) as BarcodeFormat;
  if (!id || !title || !VALID_KINDS.has(kind) || !VALID_FORMATS.has(barcodeFormat)) return undefined;
  const archived = obj.archived === true;
  const pinned = archived ? false : obj.pinned === true;
  const bankUrl = kind === "BankLink" ? asString(obj.bankUrl) : "";
  if (kind === "BankLink" && !validateBankLinkUrl(bankUrl).ok) return undefined;
  const record: PassRecord = {
    id,
    kind,
    title,
    subtitle: asString(obj.subtitle),
    organizationName: asString(obj.organizationName),
    serialNumber: asString(obj.serialNumber),
    barcodeFormat: kind === "BankLink" ? "NoBarcode" : barcodeFormat,
    barcodeValue: kind === "BankLink" ? "" : asString(obj.barcodeValue),
    altText: asString(obj.altText),
    hasNfc: kind === "BankLink" ? false : obj.hasNfc === true,
    nfcMessage: kind === "BankLink" ? "" : asString(obj.nfcMessage),
    bankUrl,
    backgroundColor: sanitizeColor(obj.backgroundColor),
    foregroundColor: sanitizeColor(obj.foregroundColor),
    labelColor: sanitizeColor(obj.labelColor),
    logoDataUrl: safeImageDataUrl(obj.logoDataUrl),
    stripDataUrl: safeImageDataUrl(obj.stripDataUrl),
    headerFields: parseFields(obj.headerFields),
    primaryFields: parseFields(obj.primaryFields),
    secondaryFields: parseFields(obj.secondaryFields),
    auxiliaryFields: parseFields(obj.auxiliaryFields),
    backFields: parseFields(obj.backFields),
    relevantDate: asString(obj.relevantDate),
    pinned,
    archived,
  };
  return summaryOf(record).rawPanPresent ? undefined : record;
}

/** Decodes persisted JSON pass records, dropping any malformed, duplicate, or payment-card entries. @throws {never} */
export function decodePassRecords(raw: string): readonly PassRecord[] {
  let parsed: unknown;
  try {
    parsed = JSON.parse(raw);
  } catch {
    return [];
  }
  if (!Array.isArray(parsed)) return [];
  const seen = new Set<string>();
  const out: PassRecord[] = [];
  for (const item of parsed) {
    const record = decodePassRecord(item);
    if (!record || seen.has(record.id)) continue;
    seen.add(record.id);
    out.push(record);
  }
  return out;
}
