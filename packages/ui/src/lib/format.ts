/** What `dateFormat` gives: `format`, `formatRange` and `formatToParts`, as an `Intl.DateTimeFormat` has them. */
export interface DateFormat {
  /** @throws {never} */
  readonly format: (at: Date | number) => string;
  readonly formatRange: (from: number, to: number) => string;
  readonly formatToParts: (at: number) => Intl.DateTimeFormatPart[];
}

const made = new Map<string, Intl.DateTimeFormat>();

/** @throws {never} */
function cached(options: Intl.DateTimeFormatOptions, locale: string | undefined, zone = ""): Intl.DateTimeFormat {
  const key = `${locale ?? ""}|${zone}|${JSON.stringify(options)}`;
  const known = made.get(key);
  if (known) return known;
  const formatter = new Intl.DateTimeFormat(locale, options);
  made.set(key, formatter);
  return formatter;
}

/** The phone's offsets from UTC in January and July: what tells one of its time zones from another, for a formatter that names the zone. @throws {never} */
const zone = (): string => `${new Date(2026, 0, 1).getTimezoneOffset()},${new Date(2026, 6, 1).getTimezoneOffset()}`;

/**
 * A date formatter for a locale and options, built the first time it is asked for: a formatter is costly to build, and
 * a list formats every row on every render. Where neither the options nor their time style name a time zone, it shows
 * the wall clock where the phone is now, so a formatter built before the owner travelled shows the new zone's time: it
 * formats in UTC, moved by the phone's offset at that moment. A formatter that prints the zone's name, by `timeZoneName`
 * or a long or full `timeStyle`, is built for the phone's zone instead, so it never names UTC for local time. @throws {never}
 */
export function dateFormat(options: Intl.DateTimeFormatOptions, locale?: string): DateFormat {
  if (options.timeZone !== undefined) return cached(options, locale);
  const namesZone = options.timeZoneName !== undefined || options.timeStyle === "long" || options.timeStyle === "full";
  if (namesZone) return cached(options, locale, zone());
  const utc = cached({ ...options, timeZone: "UTC" }, locale);
  const moved = (ms: number) => ms - new Date(ms).getTimezoneOffset() * 60_000;
  return {
    format: (at) => {
      const ms = typeof at === "number" ? at : at.getTime();
      return Number.isFinite(ms) ? utc.format(moved(ms)) : "Invalid Date";
    },
    formatRange: (from, to) => utc.formatRange(moved(from), moved(to)),
    formatToParts: (at) => utc.formatToParts(moved(at)),
  };
}
