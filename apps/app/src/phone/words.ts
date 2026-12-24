// spec/app/phone/index.md, "Each digit, or each digit taken back, is judged by the phone and looked up among the contacts on the phone"; spec/app/phone/index.md, "The agent reads the newest calls of the window the owner asked about, and only missed ones when asked"; spec/app/messages/index.md, "The filter chip starts a new list at once, the search once typing pauses, and Retry reads it again"
// spec/app/messages/index.md, "Two numbers are one recipient when all their digits agree, or their last ten where at most one names its country"; spec/app/messages/index.md, "The title of a conversation with one person opens them in Contacts, and a group's lists its people"
import { normalizePhoneNumber } from "@elizaos/os-bridges";
import { dateFormat } from "@repo/ui";
import { isShortCode, numbersMatch } from "../../gen/app__messages.ts";
import type { Typed } from "../../gen/app__phone.ts";

/** Whether the keypad is blank, partial or holds a number Android can accept. @throws {never} */
export function judge(digits: string): Typed {
  if (digits === "") return "Blank";
  return normalizePhoneNumber(digits) === null ? "Partial" : "Dialable";
}

const betweenWords = /(?:[^\p{L}\p{Mn}\p{Mc}\p{N}]|\p{Variation_Selector})+/u;

/** Whether every word of `query` matches: a word with digits the digits of `number`, any other the start of a word of one of `names`. @throws {never} */
export function matches(query: string, names: string, number = ""): boolean {
  const digits = number.replace(/\D/g, "");
  const words = names.toLowerCase().split(betweenWords);
  return query.toLowerCase().split(/\s+/).flatMap((word) => /\d/.test(word) ? [word] : word.split(betweenWords)).filter((word) => word !== "").every((word) =>
    /\d/.test(word) ? digits.includes(word.replace(/\D/g, "")) : words.some((name) => name.startsWith(word)));
}

/** Caller name as held by the address book or provider, with a readable fallback for a number. */
export function callerTitle(number: string, name: string | null): string {
  if (number === "") return "Unknown";
  return name || displayNumber(number);
}

/** Show a North American number as it is read out on Phone and keep international numbers intact. @throws {never} */
export function displayNumber(number: string): string {
  const digits = number.replace(/\D/g, "");
  const local = digits.length === 11 && digits[0] === "1" ? digits.slice(1) : digits;
  return local.length === 10 && !/^\+(?!1)/.test(number.trim()) ? `(${local.slice(0, 3)}) ${local.slice(3, 6)}-${local.slice(6)}` : number;
}

/** A caller without a name uses the number mark. */
export function callerInitials(name: string): string {
  const words = name.trim().split(/\s+/).filter((word) => /^\p{L}/u.test(word));
  const first = words[0];
  const last = words.length > 1 ? words.at(-1) : undefined;
  return first === undefined ? "#" : `${Array.from(first)[0]}${Array.from(last ?? "")[0] ?? ""}`.toUpperCase();
}

/** Local recency as shown in the call log and voicemail. */
export function shortWhen(at: number, now: number): string {
  if (!Number.isFinite(at)) return "";
  const minute = 60_000;
  const age = now - at;
  const date = new Date(at);
  const today = new Date(now);
  if (age >= 0 && age < minute) return "now";
  if (age >= 0 && age < 60 * minute) return `${Math.floor(age / minute)}m`;
  if (sameDay(date, today)) return dateFormat({ hour: "numeric", minute: "2-digit" }).format(date);
  if (age >= 0 && age < 6 * 24 * 60 * minute) return dateFormat({ weekday: "short" }).format(date);
  return dateFormat({ month: "short", day: "numeric", year: date.getFullYear() === today.getFullYear() ? undefined : "numeric" }).format(date);
}

/** The start of the local day that holds `at`, in milliseconds. @throws {never} */
export function localMidnight(at: number): number {
  const day = new Date(at);
  day.setHours(0, 0, 0, 0);
  return day.getTime();
}

/** `at` as the phone's local date and minute, `YYYY-MM-DD HH:mm`, as a call-log read tells the agent each time. @throws {never} */
export function localMinute(at: number): string {
  const date = new Date(at);
  const two = (value: number) => String(value).padStart(2, "0");
  return `${date.getFullYear()}-${two(date.getMonth() + 1)}-${two(date.getDate())} ${two(date.getHours())}:${two(date.getMinutes())}`;
}

/** Whether two moments fall on the same local day. @throws {never} */
export function sameDay(one: Date, other: Date): boolean {
  return one.getDate() === other.getDate() && one.getMonth() === other.getMonth() && one.getFullYear() === other.getFullYear();
}

/** Minutes and seconds, rounded down to the current full second. */
export function clockLength(seconds: number): string {
  const whole = Math.max(0, Math.floor(seconds));
  return `${Math.floor(whole / 60)}:${String(whole % 60).padStart(2, "0")}`;
}

/** Whether two numbers reach the same phone, as the spec matches their digits. @throws {never} */
export function sameNumber(one: string, other: string): boolean {
  const a = one.replace(/\D/g, "");
  const b = other.replace(/\D/g, "");
  return numbersMatch(a.length, b.length, a === b, a.slice(-10) === b.slice(-10), one.trim().startsWith("+") && other.trim().startsWith("+"));
}

/** A person's first name as a message addresses them; a number stays whole. @throws {never} */
function firstName(label: string): string {
  return /^[+(\d]/.test(label) ? label : (label.split(/\s+/, 1)[0] ?? label);
}

/** Whom a message goes to: one person by first name, two by both, more by how many, and no one as empty. @throws {never} */
export function addressees(labels: ReadonlyArray<string>): string {
  if (labels.length === 0) return "";
  if (labels.length === 1) return firstName(labels[0] ?? "");
  if (labels.length === 2) return `${firstName(labels[0] ?? "")} & ${firstName(labels[1] ?? "")}`;
  return `${labels.length} people`;
}

/** Who a message goes to, as its field says it. @throws {never} */
export function writingTo(labels: ReadonlyArray<string>): string {
  const to = addressees(labels);
  return to === "" ? "Message" : `Text ${to}`;
}

/** A short code, such as a carrier's or a service's, by how many digits it has. @throws {never} */
export function shortCode(number: string): boolean {
  return isShortCode(number.replace(/\D/g, "").length);
}
