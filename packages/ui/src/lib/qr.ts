import qrcode from "qrcode-generator";

/** The dark modules of a byte-mode QR code from UTF-8 text or a binary payload at error correction level L, without its quiet zone. */
export function qrModules(value: string | Uint8Array): boolean[][] | undefined {
  const bytes = typeof value === "string" ? new TextEncoder().encode(value) : value;
  if (bytes.length > 2953) return undefined;
  const code = qrcode(0, "L");
  code.addData(String.fromCharCode(...bytes), "Byte");
  code.make();
  const size = code.getModuleCount();
  return Array.from({ length: size }, (_, row) =>
    Array.from({ length: size }, (_, column) => code.isDark(row, column)));
}
