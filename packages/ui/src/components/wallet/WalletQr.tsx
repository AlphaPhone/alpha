import { type ComponentProps, useMemo } from "react";
import { cn } from "../../lib/cn.ts";
import { qrModules } from "../../lib/qr.ts";

export type WalletQrProps = Omit<ComponentProps<"svg">, "children"> & {
  /** The UTF-8 text or binary payload, at most 2953 bytes. */
  value: string | Uint8Array;
  /** What the code is, for assistive technology, such as "Ethereum address as a QR code". */
  label: string;
};

const quiet = 4;

/** The code's modules as one path, inside the quiet zone, and the side of the square it fills; undefined for a value too long to hold. */
const drawing = (value: string | Uint8Array) => {
  const modules = qrModules(value);
  if (!modules) return undefined;
  const path = modules.flatMap((row, y) => row.map((dark, x) => (dark ? `M${x + quiet} ${y + quiet}h1v1h-1z` : ""))).join("");
  return { path, size: modules.length + 2 * quiet };
};

const frame = cn("aspect-square w-full max-w-56 rounded-lg bg-background text-foreground dark:bg-foreground dark:text-background");

/** `value` as a QR code another phone can scan: dark on light in both looks, with the quiet zone a scanner needs. Nothing is drawn for a value too long to hold. */
export function WalletQr({ value, label, className, ...props }: WalletQrProps) {
  const drawn = useMemo(() => drawing(value), [value]);
  if (!drawn) return null;
  const { path, size } = drawn;
  return (
    <svg role="img" aria-label={label} viewBox={`0 0 ${size} ${size}`} shapeRendering="crispEdges" className={cn(frame, className)} {...props}>
      <path d={path} fill="currentColor" />
    </svg>
  );
}
