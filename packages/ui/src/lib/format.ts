/** What `dateFormat` gives: `format`, as an `Intl.DateTimeFormat` has it. */
export interface DateFormat {
  /** @throws {never} */
  readonly format: (at: Date | number) => string;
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
 * a list formats every row on every render. Where the options name no time zone, it shows the wall clock where the
 * phone is now, so a formatter built before the owner travelled shows the new zone's time: it formats in UTC, moved by
 * the phone's offset at that moment. @throws {never}
 */
export function dateFormat(options: Intl.DateTimeFormatOptions, locale?: string): DateFormat {
  if (options.timeZone !== undefined) return cached(options, locale);
  if (options.timeZoneName !== undefined) return cached(options, locale, zone());
  const utc = cached({ ...options, timeZone: "UTC" }, locale);
  return {
    format: (at) => {
      const ms = typeof at === "number" ? at : at.getTime();
      return Number.isFinite(ms) ? utc.format(ms - new Date(ms).getTimezoneOffset() * 60_000) : "Invalid Date";
    },
  };
}
