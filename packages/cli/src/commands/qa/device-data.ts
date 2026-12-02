/** `value` as a record, empty when it is anything else. */
export function record(value: unknown): Readonly<Record<string, unknown>> {
  return typeof value === "object" && value !== null && !Array.isArray(value) ? (value as Record<string, unknown>) : {};
}

/** `value` as a list, empty when it is anything else. */
export function list(value: unknown): readonly unknown[] {
  return Array.isArray(value) ? value : [];
}

/** `value` as text, empty when it is anything else. */
export function text(value: unknown): string {
  return typeof value === "string" ? value : "";
}

/** `value` as a finite number, zero when it is anything else. */
export function count(value: unknown): number {
  return typeof value === "number" && Number.isFinite(value) ? value : 0;
}

/** The texts of `value`, a list read from outside. */
export function texts(value: unknown): readonly string[] {
  return list(value).map(text).filter((one) => one !== "");
}
