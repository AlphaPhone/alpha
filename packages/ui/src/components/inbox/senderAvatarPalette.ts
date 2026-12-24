export type SenderAvatarToneId =
  | "slate-blue"
  | "indigo"
  | "teal"
  | "sage"
  | "amber"
  | "terracotta"
  | "plum"
  | "graphite";

export type SenderAvatarTone = {
  readonly id: SenderAvatarToneId;
  readonly containerClass: string;
  readonly foregroundClass: string;
  readonly ringClass: string;
};

export type ResolvedSenderAvatar = {
  readonly initials: string;
  readonly seedKey: string;
  readonly tone: SenderAvatarTone;
};

const defaultTone: SenderAvatarTone = {
  id: "slate-blue",
  containerClass: "bg-[#E6EEFA] dark:bg-[#1A2538]",
  foregroundClass: "text-[#1E478A] dark:text-[#9AC0FF]",
  ringClass: "ring-[#1E478A]/14 dark:ring-[#9AC0FF]/18",
};

const tones: readonly SenderAvatarTone[] = [
  defaultTone,
  {
    id: "indigo",
    containerClass: "bg-[#ECEBFF] dark:bg-[#211F3B]",
    foregroundClass: "text-[#373493] dark:text-[#B3B8FF]",
    ringClass: "ring-[#373493]/14 dark:ring-[#B3B8FF]/18",
  },
  {
    id: "teal",
    containerClass: "bg-[#E2F3F5] dark:bg-[#132A2E]",
    foregroundClass: "text-[#115E67] dark:text-[#7FD5DF]",
    ringClass: "ring-[#115E67]/14 dark:ring-[#7FD5DF]/18",
  },
  {
    id: "sage",
    containerClass: "bg-[#E5F4EC] dark:bg-[#172B21]",
    foregroundClass: "text-[#1A603B] dark:text-[#8CD7AE]",
    ringClass: "ring-[#1A603B]/14 dark:ring-[#8CD7AE]/18",
  },
  {
    id: "amber",
    containerClass: "bg-[#FAF0DF] dark:bg-[#2F2516]",
    foregroundClass: "text-[#835512] dark:text-[#F2C47A]",
    ringClass: "ring-[#835512]/14 dark:ring-[#F2C47A]/18",
  },
  {
    id: "terracotta",
    containerClass: "bg-[#FAE8E6] dark:bg-[#321E1D]",
    foregroundClass: "text-[#8D3228] dark:text-[#F3A79C]",
    ringClass: "ring-[#8D3228]/14 dark:ring-[#F3A79C]/18",
  },
  {
    id: "plum",
    containerClass: "bg-[#F4E8F8] dark:bg-[#2B1D31]",
    foregroundClass: "text-[#6B2A82] dark:text-[#DEA9F0]",
    ringClass: "ring-[#6B2A82]/14 dark:ring-[#DEA9F0]/18",
  },
  {
    id: "graphite",
    containerClass: "bg-[#ECEEF2] dark:bg-[#22252C]",
    foregroundClass: "text-[#3B4252] dark:text-[#D5D9E2]",
    ringClass: "ring-[#3B4252]/14 dark:ring-[#D5D9E2]/18",
  },
];

const personalDomains = new Set([
  "gmail.com",
  "googlemail.com",
  "icloud.com",
  "me.com",
  "mac.com",
  "outlook.com",
  "hotmail.com",
  "live.com",
  "msn.com",
  "yahoo.com",
  "ymail.com",
  "aol.com",
  "proton.me",
  "protonmail.com",
  "pm.me",
  "fastmail.com",
  "hey.com",
  "zoho.com",
  "gmx.com",
  "mail.com",
]);

const multiPartPublicSuffixes = new Set([
  "co.uk",
  "org.uk",
  "ac.uk",
  "gov.uk",
  "com.au",
  "net.au",
  "org.au",
  "co.jp",
  "ne.jp",
  "or.jp",
  "co.nz",
  "com.br",
  "co.in",
  "co.kr",
  "com.sg",
  "com.mx",
  "co.za",
]);

const canonicalBrandDomainAliases: ReadonlyMap<string, string> = new Map(Object.entries({
  "slackhq.com": "slack.com",
  "slack-mail.com": "slack.com",
  "dropboxmail.com": "dropbox.com",
  "facebookmail.com": "facebook.com",
  "makenotion.com": "notion.so",
  "discordapp.com": "discord.com",
}));

const brandToneByDomain: ReadonlyMap<string, SenderAvatarToneId> = new Map(Object.entries<SenderAvatarToneId>({
  "github.com": "graphite",
  "google.com": "slate-blue",
  "stripe.com": "indigo",
  "linear.app": "indigo",
  "figma.com": "plum",
  "substack.com": "amber",
  "amazon.com": "amber",
  "slack.com": "plum",
  "apple.com": "graphite",
  "vercel.com": "graphite",
  "shopify.com": "sage",
  "airbnb.com": "terracotta",
  "notion.so": "graphite",
}));

function extractEmailAddress(rawFrom: string): string | undefined {
  const bracketed = /<([^<>\s]+@[^<>\s]+)>/u.exec(rawFrom)?.[1];
  if (bracketed) return bracketed.trim().toLowerCase();
  const bare = /\b([^\s<>"']+@[^\s<>"']+)\b/u.exec(rawFrom)?.[1];
  return bare?.trim().toLowerCase();
}

function isPersonalDomain(rootDomain: string | undefined): boolean {
  const cleaned = rootDomain?.trim().toLowerCase() ?? "";
  return cleaned.length > 0 && personalDomains.has(cleaned);
}

function extractRootDomain(domain: string): string {
  const parts = domain.replace(/^\.+|\.+$/gu, "").toLowerCase().split(".").filter(Boolean);
  if (parts.length <= 2) return parts.join(".");
  const lastTwo = `${parts[parts.length - 2]}.${parts[parts.length - 1]}`;
  if (multiPartPublicSuffixes.has(lastTwo) && parts.length >= 3) {
    return `${parts[parts.length - 3]}.${lastTwo}`;
  }
  return lastTwo;
}

function canonicalizeCorporateDomain(rootDomain: string): string {
  return canonicalBrandDomainAliases.get(rootDomain) ?? rootDomain;
}

function stableHash(input: string): number {
  let hash = 0x811c9dc5 | 0;
  for (let index = 0; index < input.length; index += 1) {
    hash ^= input.charCodeAt(index);
    hash = Math.imul(hash, 0x01000193);
  }
  return hash;
}

function computeInitials(displayName: string): string {
  const cleaned = displayName.trim().replace(/^["']+|["']+$/gu, "");
  if (cleaned.length === 0) return "?";
  const at = cleaned.indexOf("@");
  const primary = at >= 0 ? cleaned.slice(0, at) : cleaned;
  const words = primary
    .split(/[\s._-]+/u)
    .map((token) => Array.from(token).filter((char) => /[\p{L}\p{N}]/u.test(char)).join(""))
    .filter((token) => token.length > 0);
  if (words.length === 0) return (Array.from(cleaned)[0] ?? "?").toUpperCase();
  const first = Array.from(words[0] ?? "")[0] ?? "?";
  if (words.length === 1) return first.toUpperCase();
  const last = Array.from(words[words.length - 1] ?? "")[0] ?? "";
  return `${first}${last}`.toUpperCase();
}

/**
 * Resolves a deterministic brand/domain avatar tone and clean monogram initials
 * matching the native Kotlin `InboxSenderAvatarPalette`.
 */
export function resolveSenderAvatar(rawFrom: string | undefined, displayName: string): ResolvedSenderAvatar {
  const email = extractEmailAddress(rawFrom ?? displayName);
  const at = email?.indexOf("@") ?? -1;
  const domain = email && at >= 0 ? email.slice(at + 1).trim() : undefined;
  const extractedRoot = domain ? extractRootDomain(domain) : undefined;
  const rootDomain = extractedRoot
    ? (isPersonalDomain(extractedRoot) ? extractedRoot : canonicalizeCorporateDomain(extractedRoot))
    : undefined;
  const seedKey = rootDomain && !isPersonalDomain(rootDomain)
    ? rootDomain
    : email ?? (displayName.trim().toLowerCase() || "unknown");
  const brandToneId = rootDomain ? brandToneByDomain.get(rootDomain) : undefined;
  const brandTone = brandToneId ? tones.find((tone) => tone.id === brandToneId) : undefined;
  const tone = brandTone ?? tones[((stableHash(seedKey) % tones.length) + tones.length) % tones.length] ?? defaultTone;
  return {
    initials: computeInitials(displayName),
    seedKey,
    tone,
  };
}
