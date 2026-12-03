// spec/app/assistant/context.md, "An open Account panel reports its fixed section and tab name, and never while signing in"
import { Effect, Queue, Stream } from "effect";
import type { AccountTab } from "../../gen/app__assistant__context.ts";

/** The Account layer id shared by Settings, Inbox, and Ask Alpha's screen context. */
export const accountLayerId = "account";

export type AccountPanelTab = "overview" | "billing" | "provider" | "google";

/** What the open Account panel reports to Ask Alpha: its active tab and whether sign-in is open. */
export interface AccountSection {
  readonly tab: AccountPanelTab;
  readonly signingIn: boolean;
}

const same = (a: AccountSection | undefined, b: AccountSection | undefined) =>
  a === b || (a !== undefined && b !== undefined && a.tab === b.tab && a.signingIn === b.signingIn);

let current: AccountSection | undefined;
const listeners = new Set<() => void>();

/** What the Account panel last reported to Ask Alpha. @throws {never} */
export function accountSectionNow(): AccountSection | undefined {
  return current;
}

/** Report the Account panel's active tab and sign-in state to Ask Alpha. @throws {never} */
export function giveAccountSection(next: AccountSection | undefined): void {
  if (same(next, current)) return;
  current = next;
  for (const listener of [...listeners]) listener();
}

/** Map the Account panel's tab id to the spec's `AccountTab`. @throws {never} */
export function accountTabOf(tab: AccountPanelTab | undefined): AccountTab {
  switch (tab) {
    case "overview": return "OverviewTab";
    case "billing": return "BillingTab";
    case "provider": return "AiTab";
    case "google": return "GoogleTab";
    case undefined: return "UnknownTab";
  }
}

/** Each section state Account reports, starting with the one currently held. */
export const accountSections: Stream.Stream<AccountSection | undefined> = Stream.callback<AccountSection | undefined>((queue) =>
  Effect.acquireRelease(
    Effect.sync(() => {
      const told = () => {
        Queue.offerUnsafe(queue, current);
      };
      listeners.add(told);
      told();
      return told;
    }),
    (told) => Effect.sync(() => listeners.delete(told)),
  ),
);
