// spec/app/telegram/index.md, "Story: Use my Telegram account on my phone"; spec/app/telegram/index.md, "Story: Sign in to Telegram again now that my agent holds it"

export interface TelegramCountry {
  readonly code: string;
  readonly dial: string;
  readonly name: string;
}

export const DEFAULT_TELEGRAM_COUNTRY: TelegramCountry = {
  code: "US",
  dial: "+1",
  name: "United States / Canada",
};

export const TELEGRAM_COUNTRIES: readonly TelegramCountry[] = [
  DEFAULT_TELEGRAM_COUNTRY,
  { code: "GB", dial: "+44", name: "United Kingdom" },
  { code: "DE", dial: "+49", name: "Germany" },
  { code: "FR", dial: "+33", name: "France" },
  { code: "ES", dial: "+34", name: "Spain" },
  { code: "IT", dial: "+39", name: "Italy" },
  { code: "NL", dial: "+31", name: "Netherlands" },
  { code: "CH", dial: "+41", name: "Switzerland" },
  { code: "SE", dial: "+46", name: "Sweden" },
  { code: "PL", dial: "+48", name: "Poland" },
  { code: "AU", dial: "+61", name: "Australia" },
  { code: "JP", dial: "+81", name: "Japan" },
  { code: "KR", dial: "+82", name: "South Korea" },
  { code: "SG", dial: "+65", name: "Singapore" },
  { code: "IN", dial: "+91", name: "India" },
  { code: "ID", dial: "+62", name: "Indonesia" },
  { code: "PH", dial: "+63", name: "Philippines" },
  { code: "BR", dial: "+55", name: "Brazil" },
  { code: "MX", dial: "+52", name: "Mexico" },
  { code: "AE", dial: "+971", name: "United Arab Emirates" },
  { code: "IL", dial: "+972", name: "Israel" },
  { code: "TR", dial: "+90", name: "Turkey" },
  { code: "UA", dial: "+380", name: "Ukraine" },
];

const COUNTRIES_BY_PREFIX = [...TELEGRAM_COUNTRIES].sort((left, right) => right.dial.length - left.dial.length);

export function countryByCode(code: string): TelegramCountry {
  return TELEGRAM_COUNTRIES.find((entry) => entry.code === code) ?? DEFAULT_TELEGRAM_COUNTRY;
}

/** Combine a selected dial code with national digits less a leading trunk 0 (Italy keeps its 0), or preserve a pasted `+...` E.164 phone number without double-prefixing. */
export function normalizeTelegramPhone(dialCode: string, raw: string): string | undefined {
  const trimmed = raw.trim();
  if (trimmed === "") return undefined;
  if (trimmed.startsWith("+")) {
    const digits = trimmed.slice(1).replace(/\D/g, "");
    return digits === "" ? undefined : `+${digits}`;
  }
  const digits = trimmed.replace(/\D/g, "");
  const national = dialCode === "+39" ? digits : digits.replace(/^0/, "");
  return national === "" ? undefined : `${dialCode}${national}`;
}

/** Match the longest known country dial prefix when the owner types or pastes an E.164 number starting with `+`. */
export function matchTelegramCountry(raw: string): TelegramCountry | undefined {
  const trimmed = raw.trim();
  if (!trimmed.startsWith("+")) return undefined;
  const compact = `+${trimmed.slice(1).replace(/\D/g, "")}`;
  if (compact.length <= 1) return undefined;
  return COUNTRIES_BY_PREFIX.find((entry) => compact.startsWith(entry.dial));
}

/** Remove an explicit leading dial code when the owner switches countries after typing a prefixed number. */
export function stripCountryPrefix(raw: string, dialCode: string): string {
  const trimmed = raw.trim();
  if (!trimmed.startsWith(dialCode)) return raw;
  return trimmed.slice(dialCode.length).replace(/^[\s()-]+/, "");
}
