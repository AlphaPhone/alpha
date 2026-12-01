// spec/app/home/cards.md, "Story: The agenda card"; spec/app/home/cards.md, "Story: The other cards"; spec/app/home/cards.md, "Story: Open my day from a card"
import { HomeAgendaCard, type HomeAgendaItem, type HomeAgendaMark, type HomeAgendaNext, HomeBriefCard, HomeCallsCard, type HomeCardMeta, HomeMailCard, HomeWorkflowsCard } from "@repo/ui";
import type { ManagedRuntime } from "effect";
import { type ReactNode, useSyncExternalStore } from "react";
import * as Cards from "../../gen/app__home__cards.ts";
import type { Machine as HomeMachine } from "../../gen/app__home.effect.vibe";
import type { Shell } from "../../gen/app__shell.ts";
import type { Machine } from "../../gen/app__home__cards.effect.vibe";
import { useMachine } from "../../gen/app__home__cards.react.ts";
import { dayStart } from "../calendar/time.ts";
import { openCalls, openUnread } from "../phone/reports.vibe";
import { MessagingBridge } from "../messaging/bridge.vibe";
import { shortWhen } from "../comms/index.vibe";
import type { Resident } from "../runtime/ui.tsx";
import { useTimed } from "../runtime/ui.tsx";
import { untimed } from "../runtime/index.vibe";
import { fromAreas, latestTime, type MailStatus, named, openRoutedCard, others } from "./cards.vibe";
import { messagingStateOf, renderMessagingCard } from "./MessagingCards.tsx";

const where: Readonly<Record<Cards.Origin, string>> = { PhoneCalendar: "Calendar", AgentCalendar: "Alpha", Reminder: "Reminder" };

const clock = (at: number) => new Date(at).toLocaleTimeString([], { hour: "numeric", minute: "2-digit" });
const day = (at: number) => new Date(at).toLocaleDateString([], { weekday: "short", month: "short", day: "numeric" });
const sameDay = (a: number, b: number) => new Date(a).toDateString() === new Date(b).toDateString();
/** The time today, else the day and the time. */
const whenLabel = (at: number, now: number) => (sameDay(at, now) ? clock(at) : `${day(at)} ${clock(at)}`);
const titleOf = (item: Cards.Item) => named.title(item.origin, item.id) || "Untitled event";

function shown(item: Cards.Item, now: number): HomeAgendaItem {
  const start = clock(item.begin);
  const end = sameDay(item.begin, item.end) ? clock(item.end) : `${day(item.end)}, ${clock(item.end)}`;
  return {
    title: titleOf(item),
    when: item.overdue ? `Due ${whenLabel(item.begin, now)}` : item.allDay ? "All day" : item.end > item.begin ? `${start} – ${end}` : start,
  };
}

/** The item named under an overdue reminder: "Next:", its title and when it begins. */
function following(item: Cards.Item, now: number): HomeAgendaNext {
  const today = sameDay(item.begin, now);
  const time = item.begin <= now ? (item.allDay ? "All day" : "Now")
    : item.allDay ? (today ? "All day" : day(item.begin))
      : today ? clock(item.begin) : `${day(item.begin)} ${clock(item.begin)}`;
  return { text: `Next: ${titleOf(item)} ${time}`, source: where[item.origin] };
}

/** The day an item begins, as the agenda card's icon shows it. */
function dayMark(at: number): HomeAgendaMark {
  const date = new Date(at);
  return { kind: "Day", weekday: date.toLocaleDateString([], { weekday: "short" }), day: String(date.getDate()) };
}

/** What the mail card shows of Inbox's status: when beside the first message, an exception under them, and all of it in words. */
function mailShown(status: MailStatus, notUpdated: boolean): { readonly meta?: HomeCardMeta; readonly foot?: string; readonly said: string } {
  const tone = notUpdated ? "warn" : "quiet";
  switch (status.kind) {
    case "Quiet":
      return notUpdated ? { meta: { text: "Not up to date", tone }, said: "Not up to date" } : { said: "" };
    case "Updating":
      return { meta: { text: "Updating…", tone: "quiet" }, said: "Updating email…" };
    case "Failed": {
      const foot = `Open to retry${status.read ? ` · last updated ${status.read}` : ""}`;
      return { foot, said: foot };
    }
    case "Read":
      return {
        meta: { text: status.read || status.source, tone },
        said: [status.source, status.read ? `Updated ${status.read}` : ""].filter(Boolean).join(" · "),
      };
    default: {
      const _exhaustive: never = status;
      return _exhaustive;
    }
  }
}

/** Why the lead item may not be up to date: its calendar's last read failed, or it was read on an earlier day. */
function readLineOf(state: Cards.Cards, item: Cards.Item, now: number): string {
  const feeds = item.origin === "PhoneCalendar" ? [state.calendar] : item.origin === "AgentCalendar" ? [state.agent] : [state.calendar, state.agent];
  const behind = feeds.find((feed) => feed.source !== "Unanswered" && (feed.source !== "Ready" || feed.day < state.today));
  if (behind === undefined) return "";
  return behind.source === "Ready" ? `Updated ${whenLabel(behind.since, now)}` : "Not up to date";
}

/** Home's day cards: the row, and whether the row's place above the tiles is known yet. */
export interface DayCards {
  /** The cards drawn, in order, each with its key; empty when none is. */
  readonly cards: readonly ReactNode[];
  /** A card is drawn, or both calendars have answered (or run out) since Home's cards last started, so the agenda is known. */
  readonly settled: boolean;
}

/**
 * Home's row of cards, in the spec's order and only those drawn: the agenda, Messages, Phone, Workflows, mail and the
 * brief, each from what its area told Home; a press opens the card's app. Empty when no card is drawn.
 */
export function useDayCards(runtime: ManagedRuntime.ManagedRuntime<Machine | HomeMachine | Resident, unknown>, shell: Shell | undefined, beside: boolean): DayCards {
  const { state, can, send } = useTimed(runtime, useMachine);
  useSyncExternalStore(named.subscribe, named.snapshot, named.snapshot);
  const given = useSyncExternalStore(fromAreas.subscribe, fromAreas.snapshot, fromAreas.snapshot);
  const bridge = runtime.runSync(MessagingBridge);
  const messaging = useSyncExternalStore((listener) => bridge.subscribe(listener), () => bridge.snapshot(), () => bridge.snapshot());
  if (!state || !shell) return { cards: [], settled: false };
  const answered = state.calendar.source !== "Unanswered" && state.agent.source !== "Unanswered";
  const told = others(given, shell.image, messagingStateOf(messaging.cards.Telegram), messagingStateOf(messaging.cards.Slack));
  const now = Math.max(runtime.runSync(latestTime), state.calendar.since, state.agent.since, dayStart(state.today));
  const latest = now;
  const open = (kind: Cards.Kind) => {
    if (kind === "MailCard" || beside) {
      const admitted = kind === "MailCard"
        ? can({ type: "openMailCard", shell, beside, shown: Cards.mailCard(told.mail) !== "Hidden" })
        : can({ type: "openCardBeside", kind, shell, landscapePhone: true, shown: Cards.shownBeside(kind, told.flows, told.brief) });
      return {
        disabled: !admitted,
        onClick: () => { if (admitted) void runtime.runPromise(openRoutedCard(kind, shell.route, beside)); },
      };
    }
    return {
      disabled: !can({ type: "openCard", kind, now }),
      onClick: () => void send({ type: "openCard", kind, now: untimed }),
    };
  };
  const drawn: Record<Cards.Kind, () => ReactNode> = {
    AgendaCard: () => {
      const items = Cards.candidates(state, told);
      const first = Cards.lead(items, now)[0];
      if (first === undefined) return null;
      const lead = shown(first, now);
      const next = first.overdue ? Cards.following(items, now)[0] : undefined;
      const overdueCount = items.filter((item) => item.overdue).length;
      const readLine = !first.overdue && Cards.agendaCard(state, now, told) === "NotUpdated" ? readLineOf(state, first, now) || "Not up to date" : undefined;
      return (
        <HomeAgendaCard
          key="agenda"
          mark={first.overdue ? { kind: "Overdue", count: overdueCount } : dayMark(first.begin)}
          origin={first.overdue ? undefined : where[first.origin]}
          aria-label={first.overdue
            ? `Open overdue reminder: ${lead.title}, ${lead.when}${overdueCount > 1 ? `, ${overdueCount} overdue reminders` : ""}`
            : `Open calendar event: ${lead.title}, ${day(first.begin)}, ${lead.when}`}
          aria-description={readLine}
          item={lead}
          next={next && following(next, now)}
          readLine={readLine}
          {...open("AgendaCard")}
        />
      );
    },
    MessagesCard: () => (
      <HomeCallsCard key="messages" app="Messages" aria-label={`Open Messages, ${given.waiting.messages || told.messages.length} unread`}
        count={given.waiting.messages || told.messages.length} status={given.waiting.messagesAt > 0 ? shortWhen(given.waiting.messagesAt, latest) : ""}
        lines={told.messages} disabled={open("MessagesCard").disabled} onClick={beside ? undefined : () => {
          if (!can({ type: "openCard", kind: "MessagesCard", now })) return;
          void send({ type: "openCard", kind: "MessagesCard", now: untimed }).then(() => runtime.runPromise(openUnread()));
        }} />
    ),
    PhoneCard: () => (
      <HomeCallsCard key="phone" app="Phone" aria-label={given.waiting.phoneSaid ? `Open Phone, ${given.waiting.phoneSaid}` : "Open Phone"}
        count={given.waiting.phone || told.phone.length} status={given.waiting.phoneAt > 0 ? shortWhen(given.waiting.phoneAt, latest) : ""}
        lines={told.phone} disabled={open("PhoneCard").disabled} onClick={beside ? undefined : () => {
          if (!can({ type: "openCard", kind: "PhoneCard", now })) return;
          void send({ type: "openCard", kind: "PhoneCard", now: untimed }).then(() => runtime.runPromise(openCalls()));
        }} />
    ),
    MailCard: () => {
      const { meta, foot, said } = mailShown(given.mailStatus, Cards.mailCard(told.mail) === "NotUpdated");
      return (
        <HomeMailCard key="mail" aria-label={`Open Inbox, ${told.mail.unread}${given.mailMore ? "+" : ""} unread`} aria-description={said || undefined}
          unread={told.mail.unread} more={given.mailMore} lines={told.mail.rows} meta={meta} foot={foot} {...open("MailCard")} />
      );
    },
    TelegramCard: () => renderMessagingCard("Telegram", "TelegramCard", messaging.cards.Telegram, open("TelegramCard")),
    SlackCard: () => renderMessagingCard("Slack", "SlackCard", messaging.cards.Slack, open("SlackCard")),
    BriefOfToday: () => given.brief && (
      <HomeBriefCard key="brief" outcome={given.brief.outcome} summary={given.brief.summary}
        status={`${given.brief.outcome === "Finished" ? "Ran" : "Failed"} ${whenLabel(given.brief.at, latest)}`} {...open("BriefOfToday")} />
    ),
    WorkflowsCard: () => <HomeWorkflowsCard key="workflows" lines={Cards.flowRows(told.flows)} more={Cards.moreFlows(told.flows)} freshness={told.flows.freshness} {...open("WorkflowsCard")} />,
  };
  const cards = Cards.row(state, now, told).map((kind) => drawn[kind]());
  return { cards, settled: answered || cards.some(Boolean) };
}
