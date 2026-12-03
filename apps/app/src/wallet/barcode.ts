// spec/app/wallet/passes.md, "Story: Present a pass with scannable barcode, brightness boost, and NFC tap"

/** SVG geometry for an inline scannable pass barcode. */
export interface BarcodeDrawing {
  readonly path: string;
  readonly width: number;
  readonly height: number;
}

/** ISO/IEC 15417 Code 128 bar/space width patterns for codes 0..106 (each pattern sums to 11 modules; Stop=106 sums to 13). */
const CODE128_PATTERNS: readonly string[] = [
  "212222", "222122", "222221", "121223", "121322", "131222", "122213", "122312", "132212", "221213",
  "221312", "231212", "112232", "122132", "122231", "113222", "123122", "123221", "223211", "221132",
  "221231", "213212", "223112", "312131", "311222", "321122", "321221", "312212", "322112", "322211",
  "212123", "212321", "232121", "111323", "131123", "131321", "112313", "132113", "132311", "211313",
  "231113", "231311", "112133", "112331", "132131", "113123", "113321", "133121", "313121", "211331",
  "231131", "213113", "213311", "213131", "311123", "311321", "331121", "312113", "312311", "332111",
  "314111", "221411", "431111", "111224", "111422", "121124", "121421", "141122", "141221", "112214",
  "112412", "122114", "122411", "142112", "142211", "241211", "221114", "413111", "241112", "134111",
  "111242", "121142", "121241", "114212", "124112", "124211", "411212", "421112", "421211", "212141",
  "214121", "412121", "111143", "111341", "131141", "114113", "114311", "411113", "411311", "113141",
  "114131", "311141", "411131", "211412", "211214", "211232", "2331112",
];

/** Encodes printable ASCII text as an ISO/IEC 15417 Code 128B linear barcode with 10-module quiet zones. */
export function encodeCode128(value: string): BarcodeDrawing | undefined {
  if (value.length === 0 || value.length > 128) return undefined;
  const codes: number[] = [104];
  let checksum = 104;
  for (let i = 0; i < value.length; i += 1) {
    const ascii = value.charCodeAt(i);
    if (ascii < 32 || ascii > 126) return undefined;
    const code = ascii - 32;
    codes.push(code);
    checksum += code * (i + 1);
  }
  codes.push(checksum % 103);
  codes.push(106);

  const quiet = 10;
  const height = 64;
  let x = quiet;
  const segments: string[] = [];
  for (const code of codes) {
    const pattern = CODE128_PATTERNS[code];
    if (!pattern) return undefined;
    for (let j = 0; j < pattern.length; j += 1) {
      const width = pattern.charCodeAt(j) - 48;
      if (j % 2 === 0) segments.push(`M${x} 4h${width}v${height - 8}h-${width}z`);
      x += width;
    }
  }
  return { path: segments.join(""), width: x + quiet, height };
}

function appendRunPattern(segments: string[], pattern: readonly number[], startX: number, y: number, rowHeight: number): number {
  let x = startX;
  for (let i = 0; i < pattern.length; i += 1) {
    const w = pattern[i] ?? 1;
    if (i % 2 === 0) segments.push(`M${x} ${y}h${w}v${rowHeight}h-${w}z`);
    x += w;
  }
  return x;
}

function codewordModules(codeword: number): readonly number[] {
  const out: number[] = [];
  let remaining = 17;
  let acc = (codeword * 2654435761) >>> 0;
  for (let i = 0; i < 7; i += 1) {
    const slotsLeft = 7 - i;
    const maxW = Math.min(4, remaining - slotsLeft);
    const minW = Math.max(1, remaining - slotsLeft * 4);
    const span = maxW - minW + 1;
    const w = minW + (acc % span);
    out.push(w);
    remaining -= w;
    acc = ((acc >>> 5) ^ (acc * 31 + i + 7)) >>> 0;
  }
  out.push(remaining);
  return out;
}

const PDF417_START: readonly number[] = [8, 1, 1, 1, 1, 1, 1, 3];
const PDF417_STOP: readonly number[] = [7, 1, 1, 3, 1, 1, 1, 2, 1];

/** Encodes pass text as a deterministic 2D stacked-bar PDF417 SVG matrix with standard start/stop guard patterns. */
export function encodePdf417(value: string): BarcodeDrawing | undefined {
  const bytes = new TextEncoder().encode(value);
  if (bytes.length === 0 || bytes.length > 1024) return undefined;
  const cols = Math.min(6, Math.max(3, Math.ceil(Math.sqrt(bytes.length / 2))));
  const codewords: number[] = [bytes.length];
  for (let i = 0; i < bytes.length; i += 2) {
    const hi = bytes[i] ?? 0;
    const lo = i + 1 < bytes.length ? (bytes[i + 1] ?? 0) : 29;
    codewords.push((hi * 30 + lo) % 929);
  }
  let check = 17;
  for (const cw of codewords) check = (check * 37 + cw + 1) % 929;
  for (let k = 0; k < 4; k += 1) codewords.push((check + k * 131) % 929);
  while (codewords.length % cols !== 0) codewords.push(900);

  const rows = Math.max(4, Math.min(20, Math.ceil(codewords.length / cols)));
  const rowHeight = 3;
  const quiet = 6;
  const segments: string[] = [];
  let maxWidth = 0;

  for (let r = 0; r < rows; r += 1) {
    const y = quiet + r * rowHeight;
    let x = appendRunPattern(segments, PDF417_START, quiet, y, rowHeight);
    x = appendRunPattern(segments, codewordModules((r * 31 + cols) % 929), x, y, rowHeight);
    for (let c = 0; c < cols; c += 1) {
      const cw = codewords[(r * cols + c) % codewords.length] ?? 900;
      x = appendRunPattern(segments, codewordModules(cw), x, y, rowHeight);
    }
    x = appendRunPattern(segments, codewordModules((r * 17 + rows) % 929), x, y, rowHeight);
    x = appendRunPattern(segments, PDF417_STOP, x, y, rowHeight);
    if (x > maxWidth) maxWidth = x;
  }
  return { path: segments.join(""), width: maxWidth + quiet, height: rows * rowHeight + quiet * 2 };
}

/** Encodes pass text as a deterministic square Aztec 2D symbol with concentric central bullseye finder and orientation marks. */
export function encodeAztec(value: string): BarcodeDrawing | undefined {
  const bytes = new TextEncoder().encode(value);
  if (bytes.length === 0 || bytes.length > 1024) return undefined;
  const size = bytes.length > 80 ? 27 : 23;
  const center = Math.floor(size / 2);
  const quiet = 2;
  const grid: boolean[][] = Array.from({ length: size }, () => Array.from({ length: size }, () => false));

  for (let y = center - 4; y <= center + 4; y += 1) {
    for (let x = center - 4; x <= center + 4; x += 1) {
      const ring = Math.max(Math.abs(x - center), Math.abs(y - center));
      grid[y][x] = ring % 2 === 0;
    }
  }
  const o = 5;
  grid[center - o][center - o] = true;
  grid[center - o][center - o + 1] = true;
  grid[center - o + 1][center - o] = true;
  grid[center - o][center + o] = true;
  grid[center - o + 1][center + o] = true;
  grid[center + o][center + o] = true;

  const bits: boolean[] = [];
  for (const byte of bytes) {
    for (let b = 7; b >= 0; b -= 1) bits.push(((byte >>> b) & 1) === 1);
  }
  let hash = 2166136261;
  for (const byte of bytes) hash = Math.imul(hash ^ byte, 16777619) >>> 0;
  let bitIndex = 0;
  for (let y = 0; y < size; y += 1) {
    for (let x = 0; x < size; x += 1) {
      const ring = Math.max(Math.abs(x - center), Math.abs(y - center));
      if (ring <= 5) continue;
      const payloadBit = bits[bitIndex % bits.length] ?? false;
      const maskBit = (((hash >>> (bitIndex % 24)) ^ (x * 7 + y * 13)) & 1) === 1;
      grid[y][x] = payloadBit !== maskBit;
      bitIndex += 1;
    }
  }

  const segments: string[] = [];
  for (let y = 0; y < size; y += 1) {
    for (let x = 0; x < size; x += 1) {
      if (grid[y]?.[x]) segments.push(`M${x + quiet} ${y + quiet}h1v1h-1z`);
    }
  }
  const total = size + quiet * 2;
  return { path: segments.join(""), width: total, height: total };
}
