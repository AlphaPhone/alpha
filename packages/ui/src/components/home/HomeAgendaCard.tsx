import type { ComponentProps } from "react";
import { Bell } from "lucide-react";
import { cn } from "../../lib/cn.ts";
import { HomeCard, HomeCardText } from "./HomeCard.tsx";

/** An event or a reminder as the agenda card shows it. */
export type HomeAgendaItem = {
  title: string;
  /** When it is, or was due, such as "9:30 AM – 10:00 AM", "All day" or "Due 9:00 AM". */
  when: string;
};

/** The item named under an overdue reminder, as one line, and where it was read. */
export type HomeAgendaNext = {
  /** Such as "Next: Design review 3:00 PM". */
  text: string;
  /** Where it was read: the calendar's name, "Alpha" for the agent's calendar, or "Reminder". */
  source: string;
};

/** What the card's icon shows: the item's day, or how many reminders are overdue. */
export type HomeAgendaMark =
  | {
    kind: "Day";
    /** The short weekday, such as "Mon". */
    weekday: string;
    /** The day of the month, such as "1". */
    day: string;
  }
  | { kind: "Overdue"; count: number };

export type HomeAgendaCardProps = Omit<ComponentProps<"button">, "children" | "title"> & {
  /** What the card leads with: the overdue reminder, or else the next item that has not ended. */
  item: HomeAgendaItem;
  /** The item's day, or the number of overdue reminders, in place of the icon. */
  mark: HomeAgendaMark;
  /** Where the item was read, beside when it is; left out for an overdue reminder. */
  origin?: string;
  /** Under an overdue reminder, the next item that is not overdue. */
  next?: HomeAgendaNext;
  /** Why the item may not be up to date, such as "Not updated since 9:00 AM"; shown in place of the origin. */
  readLine?: string;
};

/**
 * The agenda card: what needs the owner first, its day or the overdue count on the icon, and where it was read; a
 * press opens Calendar.
 * @model spec/app/home/cards.md
 */
export function HomeAgendaCard({ item, mark, origin, next, readLine, ...props }: HomeAgendaCardProps) {
  const overdue = mark.kind === "Overdue";
  const icon = overdue ? <Bell /> : (
    <span className="flex flex-col items-center gap-px leading-none">
      <span className="text-2xs leading-none font-bold tracking-loose uppercase">{mark.weekday}</span>
      <span className="text-md leading-none font-semibold">{mark.day}</span>
    </span>
  );
  const aside = readLine ?? origin;
  return (
    <HomeCard variant="agenda" iconLabel={overdue ? `${mark.count} overdue` : `${mark.weekday} ${mark.day}`} icon={icon} count={overdue && mark.count > 1 ? mark.count : 0} {...props}>
      <HomeCardText>
        <span className="line-clamp-2 font-display text-panel-title leading-tight font-light tracking-tight wrap-anywhere [font-variation-settings:'opsz'_144]">{item.title}</span>
      </HomeCardText>
      <HomeCardText className="flex-row flex-wrap items-baseline gap-x-2 gap-y-1">
        <span className={cn("max-w-full text-sm wrap-anywhere", overdue ? "font-bold" : "font-medium")}>{item.when}</span>
        {aside ? <span className="ml-auto max-w-full text-right wrap-anywhere text-xs font-medium text-alpha-foreground/85">{aside}</span> : null}
      </HomeCardText>
      {next ? (
        <HomeCardText>
          <span className="line-clamp-2 text-xs font-medium text-alpha-foreground/85 wrap-anywhere">{next.source ? `${next.text} · ${next.source}` : next.text}</span>
        </HomeCardText>
      ) : null}
    </HomeCard>
  );
}
