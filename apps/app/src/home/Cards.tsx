// spec/app/home/cards.md, "Story: The agenda card"; spec/app/home/cards.md, "Story: The other cards"; spec/app/home/cards.md, "Story: See my running timer first"; spec/app/home/cards.md, "Story: Open my day from a card"
import { HomeAgendaCard, type HomeAgendaItem, type HomeAgendaMark, type HomeAgendaNext, HomeBriefCard, HomeCallsCard, type HomeCardMeta, HomeMailCard, HomeWorkflowsCard, dateFormat } from "@repo/ui";
import type { ManagedRuntime } from "effect";
import { type ReactNode, useMemo } from "react";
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
import { useStore, useTimed } from "../runtime/ui.tsx";
import { untimed } from "../runtime/index.vibe";
import { fromAreas, latestTime, type MailStatus, named, openRoutedCard, others } from "./cards.vibe";
import { renderMessagingCard } from "./MessagingCards.tsx";

const where: Readonly<Record<Cards.Origin, string>> = { PhoneCalendar: "Calendar", AgentCalendar: "Alpha", Reminder: "Reminder" };

const clockFormat = dateFormat({ hour: "numeric", minute: "2-digit" });
const dayFormat = dateFormat({ weekday: "short", month: "short", day: "numeric" });
const weekdayFormat = dateFormat({ weekday: "short" });
const clock = (at: number) => clockFormat.format(at);
const day = (at: number) => dayFormat.format(at);
const startOfDay = (at: number) => new Date(at).setHours(0, 0, 0, 0);
const sameDay = (a: number, b: number) => startOfDay(a) === startOfDay(b);
/** The time today, else the day and the time. */
const whenLabel = (at: number, now: number) => (sameDay(at, now) ? clock(at) : `${day(at)} ${clock(at)}`);
/** The titles of the items read, by `<origin>:<id>`. */
type Titles = { readonly map: ReadonlyMap<string, string> };
const titleOf = (item: Cards.Item, titles: Titles) => titles.map.get(`${item.origin}:${item.id}`) || "Untitled event";

function shown(item: Cards.Item, now: number, titles: Titles): HomeAgendaItem {
  const start = clock(item.begin);
  const end = sameDay(item.begin, item.end) ? clock(item.end) : `${day(item.end)}, ${clock(item.end)}`;
  return {
    title: titleOf(item, titles),
    when: item.overdue ? `Due ${item.allDay ? day(item.begin) : whenLabel(item.begin, now)}` : item.allDay ? "All day" : item.end > item.begin ? `${start} – ${end}` : start,
  };
}

/** The item named under an overdue reminder: "Next:", its title and when it begins. */
function following(item: Cards.Item, now: number, titles: Titles): HomeAgendaNext {
  const today = sameDay(item.begin, now);
  const time = item.begin <= now ? (item.allDay ? "All day" : "Now")
    : item.allDay ? (today ? "All day" : day(item.begin))
      : today ? clock(item.begin) : `${day(item.begin)} ${clock(item.begin)}`;
  return { text: `Next: ${titleOf(item, titles)} ${time}`, source: where[item.origin] };
}

/** The day an item begins, as the agenda card's icon shows it. */
function dayMark(at: number): HomeAgendaMark {
  return { kind: "Day", weekday: weekdayFormat.format(at), day: String(new Date(at).getDate()) };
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
 * Home's row of cards, in the spec's order and only those drawn: a running timer, the agenda, Messages, Phone,
 * Workflows, mail, the brief and the next alarm, each from what its area told Home; a press opens the card's app.
 * `clock` is the card Clock draws for its timer or alarm. Empty when no card is drawn.
 */
export function useDayCards(runtime: ManagedRuntime.ManagedRuntime<Machine | HomeMachine | Resident, unknown>, shell: Shell | undefined, beside: boolean, clock: ReactNode): DayCards {
  const { state, can, send } = useTimed(runtime, useMachine);
  const titles = useStore(named);
  const given = useStore(fromAreas);
  const bridge = useMemo(() => runtime.runSync(MessagingBridge), [runtime]);
  const messaging = useStore(bridge);
  const now = state && Math.max(runtime.runSync(latestTime), state.calendar.since, state.agent.since, dayStart(state.today));
  return useMemo(() => {
    if (!state || !shell || now === undefined) return { cards: [], settled: false };
    const answered = state.calendar.source !== "Unanswered" && state.agent.source !== "Unanswered";
    const told = others(given, shell.image, now, messaging.cards.Telegram, messaging.cards.Slack, messaging.cards.Signal);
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
    const clockCard = () => <div key="clock" className="contents" inert={shell.assistant !== "Bar" || undefined} data-screen-shown={shell.assistant !== "Bar" ? "" : undefined}>{clock}</div>;
    const drawn: Record<Cards.Kind, () => ReactNode> = {
      TimerCard: clockCard,
      AlarmCard: clockCard,
      AgendaCard: () => {
        const items = Cards.candidates(state, told);
        const first = Cards.lead(items, now)[0];
        if (first === undefined) return null;
        const lead = shown(first, now, titles);
        const next = first.overdue ? Cards.following(items, now)[0] : undefined;
        const overdueCount = items.filter((item) => item.overdue).length;
        const readLine = !first.overdue && Cards.agendaCard(state, now, told) === "NotUpdated" ? readLineOf(state, first, now) || "Not up to date" : undefined;
        return (
          <HomeAgendaCard
            key="agenda"
            data-story='spec/app/home/cards.md, "Story: Open my day from a card"' data-quint="openCard"
            mark={first.overdue ? { kind: "Overdue", count: overdueCount } : dayMark(first.begin)}
            origin={first.overdue ? undefined : where[first.origin]}
            item={lead}
            next={next && following(next, now, titles)}
            readLine={readLine}
            {...open("AgendaCard")}
          />
        );
      },
      MessagesCard: () => (
        <HomeCallsCard key="messages" app="Messages"
          count={given.waiting.messages || told.messages.length} status={given.waiting.messagesAt > 0 ? shortWhen(given.waiting.messagesAt, latest) : ""}
          lines={told.messages} disabled={open("MessagesCard").disabled} onClick={beside ? undefined : () => {
            if (!can({ type: "openCard", kind: "MessagesCard", now })) return;
            void send({ type: "openCard", kind: "MessagesCard", now: untimed }).then(() => runtime.runPromise(openUnread()));
          }} />
      ),
      PhoneCard: () => (
        <HomeCallsCard key="phone" app="Phone" said={given.waiting.phoneSaid}
          count={given.waiting.phone || told.phone.length} status={given.waiting.phoneAt > 0 ? shortWhen(given.waiting.phoneAt, latest) : ""}
          lines={told.phone} disabled={open("PhoneCard").disabled} onClick={beside ? undefined : () => {
            if (!can({ type: "openCard", kind: "PhoneCard", now })) return;
            void send({ type: "openCard", kind: "PhoneCard", now: untimed }).then(() => runtime.runPromise(openCalls()));
          }} />
      ),
      MailCard: () => {
        const { meta, foot, said } = mailShown(given.mailStatus, Cards.mailCard(told.mail) === "NotUpdated");
        return (
          <HomeMailCard key="mail" aria-description={said || undefined}
            unread={told.mail.unread} more={given.mailMore} lines={told.mail.rows} meta={meta} foot={foot} {...open("MailCard")} />
        );
      },
      TelegramCard: () => renderMessagingCard("Telegram", "TelegramCard", messaging.cards.Telegram, open("TelegramCard")),
      SlackCard: () => renderMessagingCard("Slack", "SlackCard", messaging.cards.Slack, open("SlackCard")),
      SignalCard: () => renderMessagingCard("Signal", "SignalCard", messaging.cards.Signal, open("SignalCard")),
      BriefOfToday: () => given.brief && (
        <HomeBriefCard key="brief" outcome={given.brief.outcome} summary={given.brief.summary}
          status={`${given.brief.outcome === "Finished" ? "Ran" : "Failed"} ${whenLabel(given.brief.at, latest)}`} {...open("BriefOfToday")} />
      ),
      WorkflowsCard: () => <HomeWorkflowsCard key="workflows" lines={Cards.flowRows(told.flows)} more={Cards.moreFlows(told.flows)} freshness={told.flows.freshness} {...open("WorkflowsCard")} />,
    };
    const cards = Cards.row(state, now, told).map((kind) => drawn[kind]());
    return { cards, settled: answered || cards.some(Boolean) };
  }, [runtime, state, shell, beside, clock, titles, given, messaging, now, can, send]);
}
