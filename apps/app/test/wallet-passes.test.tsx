// @vitest-environment happy-dom
import { Effect } from "effect";
import { afterEach, describe, expect, it, vi } from "vitest";
import { Machine as Shell } from "../gen/app__shell.effect.vibe";
import { Machine as Passes } from "../gen/app__wallet__passes.effect.vibe";
import { type BarcodeDrawing, encodeAztec, encodeCode128, encodePdf417 } from "../src/wallet/barcode.ts";
import wallet from "../src/wallet/index.tsx";
import { importPkpassBytes } from "../src/wallet/passes.vibe";
import { containsPaymentCardData, decodePassRecords, looksLikePaymentCardPan, luhnValid, parsePkpass, validateBankLinkUrl } from "../src/wallet/pkpass.ts";
import { button, closeAll, drawn, fill, hardware, later, only, open, press, pressOnTop, underAct, until } from "./alpha.tsx";
import { scene } from "./fakes/scene.ts";

underAct();
afterEach(() => {
  vi.restoreAllMocks();
  delete (globalThis as { NDEFReader?: unknown }).NDEFReader;
  return closeAll();
});

const textBytes = (value: string) => new TextEncoder().encode(value);

async function deflateRaw(input: Uint8Array): Promise<Uint8Array> {
  const stream = new Blob([Uint8Array.from(input)]).stream().pipeThrough(new CompressionStream("deflate-raw"));
  const reader = stream.getReader();
  const chunks: Uint8Array[] = [];
  let total = 0;
  for (;;) {
    const step = await reader.read();
    if (step.done) break;
    chunks.push(step.value);
    total += step.value.byteLength;
  }
  const out = new Uint8Array(total);
  let offset = 0;
  for (const chunk of chunks) {
    out.set(chunk, offset);
    offset += chunk.byteLength;
  }
  return out;
}

/** Builds a minimal valid ZIP (.pkpass) archive in memory with STORE (0) or raw DEFLATE (8) entries. */
async function makeZip(files: ReadonlyArray<{ readonly name: string; readonly data: Uint8Array; readonly deflate?: boolean }>): Promise<Uint8Array> {
  const localParts: Uint8Array[] = [];
  const cdParts: Uint8Array[] = [];
  let offset = 0;

  for (const file of files) {
    const nameBytes = textBytes(file.name);
    const payload = file.deflate ? await deflateRaw(file.data) : file.data;
    const method = file.deflate ? 8 : 0;

    const local = new Uint8Array(30 + nameBytes.length + payload.length);
    const lv = new DataView(local.buffer);
    lv.setUint32(0, 0x04034b50, true);
    lv.setUint16(4, 20, true);
    lv.setUint16(8, method, true);
    lv.setUint32(18, payload.length, true);
    lv.setUint32(22, file.data.length, true);
    lv.setUint16(26, nameBytes.length, true);
    local.set(nameBytes, 30);
    local.set(payload, 30 + nameBytes.length);
    localParts.push(local);

    const cd = new Uint8Array(46 + nameBytes.length);
    const cv = new DataView(cd.buffer);
    cv.setUint32(0, 0x02014b50, true);
    cv.setUint16(4, 20, true);
    cv.setUint16(6, 20, true);
    cv.setUint16(10, method, true);
    cv.setUint32(20, payload.length, true);
    cv.setUint32(24, file.data.length, true);
    cv.setUint16(28, nameBytes.length, true);
    cv.setUint32(42, offset, true);
    cd.set(nameBytes, 46);
    cdParts.push(cd);

    offset += local.length;
  }

  const cdSize = cdParts.reduce((sum, part) => sum + part.length, 0);
  const eocd = new Uint8Array(22);
  const ev = new DataView(eocd.buffer);
  ev.setUint32(0, 0x06054b50, true);
  ev.setUint16(8, files.length, true);
  ev.setUint16(10, files.length, true);
  ev.setUint32(12, cdSize, true);
  ev.setUint32(16, offset, true);

  const out = new Uint8Array(offset + cdSize + 22);
  let cursor = 0;
  for (const part of [...localParts, ...cdParts, eocd]) {
    out.set(part, cursor);
    cursor += part.length;
  }
  return out;
}

const TINY_PNG = new Uint8Array([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 0x00, 0x00, 0x00, 0x0d]);

async function openWalletPasses(world = { ...scene(), phone: false }) {
  const running = await open(world, only("view:Wallet"));
  const runtime = wallet.runtime(running.alpha);
  await drawn(() => running.alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => Effect.ignore(shell.send({ type: "openView", view: "Wallet" })))));
  await until(running.alpha, runtime, Passes, (s) => s.tab === "CryptoTab");
  await drawn(() => {
    const trigger = [...document.querySelectorAll<HTMLButtonElement>('[role="tab"]')].find((el) => el.textContent?.includes("Passes"));
    if (!trigger) throw new Error("Passes & Cards tab trigger not found");
    trigger.dispatchEvent(new MouseEvent("mousedown", { bubbles: true, button: 0 }));
    trigger.click();
  });
  await until(running.alpha, runtime, Passes, (s) => s.tab === "PassesTab");
  const deck = () => runtime.runPromise(Effect.flatMap(Passes, (m) => m.get()));
  return { ...running, runtime, deck };
}

/** The dark and light modules of each row a barcode draws, as one base-36 number a row. */
function symbolRows(drawing: BarcodeDrawing | undefined, rowHeight: number): string {
  const rows = new Map<number, bigint>();
  const runs = [...(drawing?.path ?? "").matchAll(/M(\d+) (\d+)h(\d+)/g)].map(([, x, y, dark]) => ({ x: Number(x), y: Number(y), dark: Number(dark) }));
  const right = Math.max(...runs.map(({ x, dark }) => x + dark));
  const top = Math.min(...runs.map(({ y }) => y));
  for (const { x, y, dark } of runs) rows.set((y - top) / rowHeight, (rows.get((y - top) / rowHeight) ?? 0n) + (((1n << BigInt(dark)) - 1n) << BigInt(right - x - dark)));
  return [...rows].sort(([a], [b]) => a - b).map(([, row]) => row.toString(36)).join(" ");
}

describe("Wallet Passes & Cards", () => {
  it('Parses stored and deflated .pkpass archives, extracts barcodes/fields/logos, and rejects zip-slip or raw PANs (spec/app/wallet/passes.md, "Story: Add or import a pass while rejecting raw payment card numbers")', async () => {
    const boardingJson = JSON.stringify({
      organizationName: "United Airlines",
      description: "Flight UA 837",
      serialNumber: "UA837-001",
      backgroundColor: ["rgb", "(14, 38, 74)"].join(""),
      foregroundColor: ["#", "ffffff"].join(""),
      boardingPass: {
        transitType: "PKTransitTypeAir",
        primaryFields: [
          { key: "origin", label: "San Francisco", value: "SFO" },
          { key: "dest", label: "Tokyo", value: "NRT" },
        ],
        secondaryFields: [
          { key: "gate", label: "Gate", value: "G12" },
          { key: "seat", label: "Seat", value: "4A" },
        ],
        auxiliaryFields: [{ key: "boarding", label: "Boarding", value: "11:15" }],
      },
      barcodes: [{ format: "PKBarcodeFormatPDF417", message: "M1NUBS/ALPHA  E123456 SFONRTUA 0837", altText: "UA837 / 4A" }],
    });
    const zip = await makeZip([
      { name: "pass.json", data: textBytes(boardingJson), deflate: true },
      { name: "logo.png", data: TINY_PNG },
    ]);
    const parsed = await parsePkpass(zip, "bp-1");
    expect(parsed.ok).toBe(true);
    if (parsed.ok) {
      expect(parsed.record.kind).toBe("BoardingPass");
      expect(parsed.record.title).toBe("SFO to NRT");
      expect(parsed.record.barcodeFormat).toBe("Pdf417");
      expect(parsed.record.logoDataUrl.startsWith("data:image/png;base64,")).toBe(true);
      expect(parsed.record.secondaryFields.map((f) => `${f.label}:${f.value}`)).toEqual(["Gate:G12", "Seat:4A"]);
    }

    const zipSlip = await makeZip([{ name: "../pass.json", data: textBytes(boardingJson) }]);
    const slipResult = await parsePkpass(zipSlip, "bad-zip");
    expect(slipResult.ok).toBe(false);

    const panPass = await makeZip([{
      name: "pass.json",
      data: textBytes(JSON.stringify({
        organizationName: "Bank",
        generic: { primaryFields: [{ key: "card", label: "Card Number", value: "4532 0151 1283 0366" }] },
      })),
    }]);
    const panResult = await parsePkpass(panPass, "pan-1");
    expect(panResult).toMatchObject({ ok: false, reason: "pan-rejected" });

    expect(luhnValid("4532015112830366")).toBe(true);
    expect(looksLikePaymentCardPan("4532-0151-1283-0366")).toBe(true);
    expect(looksLikePaymentCardPan("UA837-MEMBER-99210")).toBe(false);
    expect(["4111 1111 1111 1111 12/25", "4111111111111111 12/28 123", "Card 1 4111 1111 1111 1111", "4111-1111-1111-1111 05/27", "378282246310005 1234", "94111111111111111123"].map(looksLikePaymentCardPan))
      .toEqual([true, true, true, true, true, false]);
    expect(containsPaymentCardData(["Member 4412"], [{ key: "cvv", label: "CVV", value: "412" }])).toBe(true);

    const decodedImages = decodePassRecords(JSON.stringify([{
      id: "svg-guard",
      kind: "LoyaltyCard",
      title: "Coffee Club",
      barcodeFormat: "NoBarcode",
      logoDataUrl: "data:image/svg+xml;base64,PHN2Zz48L3N2Zz4=",
      stripDataUrl: "data:image/png;base64,iVBORw0KGgo=",
    }]));
    expect(decodedImages[0]?.logoDataUrl).toBe("");
    expect(decodedImages[0]?.stripDataUrl).toBe("data:image/png;base64,iVBORw0KGgo=");
    const many = Array.from({ length: 130 }, (_, i) => ({ id: `lc-${i}`, kind: "LoyaltyCard", title: `Club ${i}`, barcodeFormat: "NoBarcode" }));
    expect(decodePassRecords(JSON.stringify(many))).toHaveLength(130);
  });

  it('Encodes deterministic Code128, PDF417, and Aztec SVG barcodes and validates HTTPS bank links (spec/app/wallet/passes.md, "Story: Present a pass with scannable barcode, brightness boost, and NFC tap")', () => {
    const code128 = encodeCode128("MEMBER-4412");
    expect(code128).toBeDefined();
    expect(code128!.path).toContain("M10 4");
    expect(encodeCode128("")).toBeUndefined();

    const pdf417 = encodePdf417("M1NUBS/ALPHA SFONRTUA 0837");
    expect(pdf417).toBeDefined();
    expect(pdf417!.width).toBeGreaterThan(pdf417!.height);

    const aztec = encodeAztec("GTC-2026-KEYNOTE-A1");
    expect(aztec).toBeDefined();
    expect(aztec!.width).toBe(aztec!.height);

    // spec/app/wallet/passes.md, "Story: Present a pass with scannable barcode, brightness boost, and NFC tap": the symbols ZXing 3.5.3 read back as "SEAT 12A"
    expect(symbolRows(encodeAztec("SEAT 12A"), 1)).toBe("93ve b50i 5mb6 4a74 kus p9x 5sma 6xm9 5ho0 6jzh 5uaz 9es 7wh9 5ywq 7w8z 1sim 1yew 6z4 ajh2");
    expect(symbolRows(encodePdf417("SEAT 12A"), 3)).toBe("r8msb623ac7mvr1mqrzd r8ms3czlhznlk9fso5k9 r8mrpmiztaquhvjmf57t r8mqz5j530yvceyatjjd r8mqybqdk9ywx6d01fs9 r8ms4k22btdfh7mmac6h r8mro3piidqnzbfy7six r8msei1ajzach9ajt8a1 r8mqtic4co9hbi41ky09");
    expect([encodeAztec(""), encodePdf417("")]).toEqual([undefined, undefined]);

    expect(validateBankLinkUrl("https://app.mercury.com")).toEqual({ ok: true, url: "https://app.mercury.com/", host: "app.mercury.com" });
    expect(validateBankLinkUrl("http://insecure.bank.com").ok).toBe(false);
    expect(validateBankLinkUrl("javascript:alert(1)").ok).toBe(false);
    expect(validateBankLinkUrl("https://user:pass@bank.com").ok).toBe(false);
  });

  it('Imports .pkpass, presents barcode with brightness boost, pins/archives/deletes, rejects raw PAN, runs NFC tap, and opens bank quick-links (spec/app/wallet/passes.md, "Story: Hold my passes, boarding passes, tickets, loyalty cards, and safe bank links"; spec/app/wallet/passes.md, "Story: Pin, archive, delete passes, and open safe banking quick-links")', async () => {
    const openSpy = vi.spyOn(window, "open").mockImplementation(() => null);
    const { alpha, runtime, deck } = await openWalletPasses();

    const zip = await makeZip([{
      name: "pass.json",
      data: textBytes(JSON.stringify({
        organizationName: "ANA",
        description: "NH 7",
        boardingPass: {
          transitType: "PKTransitTypeAir",
          primaryFields: [
            { key: "from", label: "From", value: "SFO" },
            { key: "to", label: "To", value: "NRT" },
          ],
          secondaryFields: [{ key: "seat", label: "Seat", value: "2K" }],
        },
        barcodes: [{ format: "PKBarcodeFormatPDF417", message: "M1ALPHA/NUBS NH0007 SFONRT 2K", altText: "NH7 / 2K" }],
      })),
    }]);
    let importedOk = false;
    await drawn(async () => {
      const imported = await runtime.runPromise(importPkpassBytes(zip));
      importedOk = imported.ok;
    });
    expect(importedOk).toBe(true);
    await until(alpha, runtime, Passes, (s) => s.items.length === 1 && s.notice === "Imported");

    await press("Open SFO to NRT");
    // spec/app/wallet/passes.md, "The boost is shown as on only while the phone takes it": a browser has no brightness to boost
    await until(alpha, runtime, Passes, (s) => s.selected !== "" && !s.brightnessBoosted);
    expect(document.querySelector('svg[role="img"][aria-label="SFO to NRT PDF417 barcode"] path')).not.toBeNull();

    await pressOnTop("Pin");
    await until(alpha, runtime, Passes, (s) => s.items[0]?.pinned === true);
    await pressOnTop("Archive");
    await until(alpha, runtime, Passes, (s) => s.items[0]?.archived === true && s.items[0]?.pinned === false);

    await hardware("back");
    await until(alpha, runtime, Passes, (s) => s.selected === "" && !s.brightnessBoosted);

    await press("Add pass");
    await until(alpha, runtime, Passes, (s) => s.adding);
    await fill("Pass title", "Personal Card");
    await fill("Barcode or member code", "4532 0151 1283 0366");
    await pressOnTop("Save pass");
    await until(alpha, runtime, Passes, (s) => s.notice === "PanRejected");
    expect((await deck()).items.length).toBe(1);

    await fill("Pass title", "Blue Bottle");
    await fill("Barcode or member code", "BB-99102");
    await fill("NFC tap payload (optional)", "alpha:loyalty:bb-99102");
    await pressOnTop("Save pass");
    await until(alpha, runtime, Passes, (s) => s.items.length === 2 && !s.adding && s.notice === "Added");

    await press("Open Blue Bottle");
    await until(alpha, runtime, Passes, (s) => s.selected !== "");
    expect(document.querySelector('svg[role="img"][aria-label="Blue Bottle Code 128 barcode"] path')).not.toBeNull();

    await pressOnTop("Tap with NFC");
    await until(alpha, runtime, Passes, (s) => s.nfc === "NfcUnavailable");

    (globalThis as { NDEFReader?: unknown }).NDEFReader = class {
      write = vi.fn(() => Promise.resolve());
    };
    await pressOnTop("Tap with NFC");
    await until(alpha, runtime, Passes, (s) => s.nfc === "NfcTapped");

    await pressOnTop("Delete");
    await pressOnTop("Delete pass");
    await until(alpha, runtime, Passes, (s) => s.items.length === 1 && s.selected === "" && !s.brightnessBoosted && s.nfc === "NfcIdle");

    await press("Add bank");
    await until(alpha, runtime, Passes, (s) => s.adding);
    await fill("Bank name", "Mercury");
    await fill("HTTPS portal URL", "https://app.mercury.com");
    await pressOnTop("Save bank quick-link");
    await until(alpha, runtime, Passes, (s) => s.items.some((item) => item.kind === "BankLink" && item.title === "Mercury"));

    await press("Open Mercury in browser");
    await until(alpha, runtime, Passes, (s) => s.notice === "LinkOpened");
    expect(openSpy).toHaveBeenCalledWith("https://app.mercury.com/", "_blank", "noopener,noreferrer");
  });

  it('Hydrates saved passes from KeyValueStore across Wallet restarts (spec/app/wallet/passes.md, "Saved passes are hydrated only when every entry is valid and free of raw payment card data")', async () => {
    const world = { ...scene(), phone: false };
    const first = await openWalletPasses(world);
    await press("Add bank");
    await until(first.alpha, first.runtime, Passes, (s) => s.adding);
    await fill("Bank name", "Chase");
    await fill("HTTPS portal URL", "https://secure.chase.com");
    await pressOnTop("Save bank quick-link");
    await until(first.alpha, first.runtime, Passes, (s) => s.items.length === 1);
    await first.close();

    const second = await openWalletPasses(world);
    await until(second.alpha, second.runtime, Passes, (s) => s.items.length === 1);
    expect((await second.deck()).items[0]?.title).toBe("Chase");

    // spec/app/wallet/passes.md, "A pass is told as added, imported or removed only once the phone kept the change, and a change it could not keep is told"
    const write = localStorage.setItem.bind(localStorage);
    const full = vi.spyOn(localStorage, "setItem").mockImplementation((key, value) => {
      if (key.includes("wallet-passes")) throw new DOMException("full", "QuotaExceededError");
      write(key, value);
    });
    await press("Add bank");
    await fill("Bank name", "Mercury");
    await fill("HTTPS portal URL", "https://app.mercury.com");
    await pressOnTop("Save bank quick-link");
    await until(second.alpha, second.runtime, Passes, (s) => s.items.length === 2 && s.notice === "NotSaved");
    full.mockRestore();
    await press("Manage Mercury");
    await pressOnTop("Pin");
    await until(second.alpha, second.runtime, Passes, (s) => s.items[1]?.pinned === true && s.notice === "Quiet");
    await second.close();
    const third = await openWalletPasses(world);
    await until(third.alpha, third.runtime, Passes, (s) => s.items.length === 2);
  });

  it('Gives back the brightness the phone had once the barcode closes, and leaves an automatic one alone and not shown as boosted (spec/app/wallet/passes.md, "Story: Present a pass with scannable barcode, brightness boost, and NFC tap")', async () => {
    const world = { ...scene(), phone: true };
    world.settings.screen = { brightness: 0.8, mode: "manual", writes: [] };
    const { alpha, runtime } = await openWalletPasses(world);
    await press("Add pass");
    await fill("Pass title", "Blue Bottle");
    await fill("Barcode or member code", "BB-99102");
    await pressOnTop("Save pass");
    await until(alpha, runtime, Passes, (s) => s.items.length === 1 && !s.adding);
    await press("Open Blue Bottle");
    await expect.poll(() => world.settings.screen?.writes).toEqual([1]);
    await later(alpha, 100);
    await until(alpha, runtime, Passes, (s) => s.brightnessBoosted);
    expect(button("Max brightness on")).toBeDefined();
    await hardware("back");
    await until(alpha, runtime, Passes, (s) => s.selected === "" && !s.brightnessBoosted);
    await expect.poll(() => world.settings.screen).toEqual({ brightness: 0.8, mode: "manual", writes: [1, 0.8] });

    // spec/app/wallet/passes.md, "The boost is shown as on only while the phone takes it"
    world.settings.screen = { brightness: 0.3, mode: "automatic", writes: [] };
    await press("Open Blue Bottle");
    await until(alpha, runtime, Passes, (s) => s.selected !== "" && !s.brightnessBoosted);
    await press("Boost brightness");
    await later(alpha, 100);
    await until(alpha, runtime, Passes, (s) => s.selected !== "" && !s.brightnessBoosted);
    await hardware("back");
    await until(alpha, runtime, Passes, (s) => s.selected === "");
    expect(world.settings.screen).toEqual({ brightness: 0.3, mode: "automatic", writes: [] });
  });
});
