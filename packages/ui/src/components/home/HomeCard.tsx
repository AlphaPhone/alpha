import type { ComponentProps, ReactNode } from "react";
import { cn, launcherRing } from "../../lib/cn.ts";
import { Card } from "../Card.tsx";

/** One line a card shows: who or what, and a few words about it. */
export type HomeCardLine = { title: string; detail: string };

/** How the words beside a card's first title read: quiet, a mention, a warning, or set in bold. */
export type HomeCardTone = "quiet" | "mention" | "warn" | "strong";

/** The short words beside a card's first title: when, how many more, or why it is not up to date. */
export type HomeCardMeta = { text: string; tone: HomeCardTone };

export type HomeCardProps = Omit<ComponentProps<"button">, "title"> & {
  /** The icon and its badge in words, heard before the card's lines: the app a press opens and what waits there, such as "Inbox, 3 unread". */
  iconLabel: string;
  /** The icon of the app the card opens, or the agenda's date, heard as `iconLabel`. */
  icon: ReactNode;
  /** How many wait, drawn as a badge on the icon; left out or 0, no badge. */
  count?: number;
  /** The count covers a partial page and can be higher. */
  countMore?: boolean;
  /** The agenda casts its light text and icon against Alpha's blue. */
  variant?: "agenda" | "row";
};

export type HomeCardLinesProps = {
  /** The lines, in the order given; the first sits beside the icon. */
  lines: readonly HomeCardLine[];
  /** Beside the first line's title. */
  meta?: HomeCardMeta;
  /** The lines are the owner's private words, such as a conversation's or an email's preview or the call log, so the agent's description of the screen never holds them. */
  withheld?: boolean;
};

export type HomeCardTextProps = ComponentProps<"span">;

/** What a badge says of `count`: the number, with "+" when it may be higher, and "99+" past 99. */
export const badgeOf = (count: number, more: boolean): string => (count > 99 ? "99+" : `${count}${more ? "+" : ""}`);

const tones: Record<HomeCardTone, string> = {
  quiet: "text-muted-foreground in-data-[home-card=agenda]:text-alpha-foreground/85",
  mention: "font-bold text-primary",
  warn: "font-semibold text-warn",
  strong: "font-semibold text-foreground",
};

/**
 * A card in Home's row: one press opens the app it comes from. The icon, with its count as a badge, sits beside the
 * first of the card's lines; every later line lines up under the first.
 */
export function HomeCard({ iconLabel, icon, count = 0, countMore = false, variant = "row", className, children, ...props }: HomeCardProps) {
  const agenda = variant === "agenda";
  return (
    <Card
      asChild
      className={cn(
        "focus-visible:outline-none",
        launcherRing,
        "in-data-[alpha-keyboard]:focus-visible:-outline-offset-focus",
        "grid shrink-0 snap-start grid-cols-[--spacing(9)_minmax(0,1fr)] content-start items-center gap-x-3 gap-y-2.5 rounded-home-card border-0 px-4 py-3.5 text-left transition-colors duration-fast ease-standard motion-reduce:transition-none",
        agenda
          ? "w-[min(100%,calc(280px_*_clamp(1,var(--alpha-text-scale,1),1.3)))] gap-y-2 bg-alpha text-alpha-foreground active:bg-alpha/90"
          : "w-max max-w-[calc(100%-3rem)] min-w-50 bg-secondary text-foreground active:bg-accent",
        className,
      )}
    >
      <button type="button" {...props} data-home-card={variant}>
        <span
          role="img"
          aria-label={iconLabel}
          className={cn(
            "relative row-start-1 flex size-9 items-center justify-center rounded-full [&_svg:not([class*='size-'])]:size-4.5",
            agenda ? "bg-alpha-foreground/16 text-alpha-foreground" : "bg-primary/12 text-primary",
          )}
        >
          {icon}
          {count > 0 ? (
            <span className={cn("absolute -top-1.25 -right-2 flex h-4.5 min-w-4.5 items-center justify-center rounded-full bg-destructive px-1.25 text-badge leading-none font-bold text-destructive-foreground tabular-nums ring-2", agenda ? "ring-alpha" : "ring-secondary")}>
              {badgeOf(count, countMore)}
            </span>
          ) : null}
        </span>
        {children}
      </button>
    </Card>
  );
}

/** A row of a card under its first, in the text column. */
export function HomeCardText({ className, ...props }: HomeCardTextProps) {
  return <span className={cn("col-start-2 flex min-w-0 flex-col", className)} {...props} />;
}

/** The lines of a card, a name over a few quieter words each; the first beside the icon, with its meta. */
export function HomeCardLines({ lines, meta, withheld = false }: HomeCardLinesProps) {
  const rows = lines.map((line, index) => (
    // eslint-disable-next-line @eslint-react/no-array-index-key -- Two lines can read alike, and a line holds no state of its own.
    <HomeCardText key={index} className="max-w-62 gap-px">
      <span className="flex min-w-0 items-baseline gap-2">
        <span className="min-w-0 flex-auto truncate text-base font-semibold">{line.title}</span>
        {index === 0 && meta ? <span className={cn("shrink-0 text-xs tabular-nums", tones[meta.tone])}>{meta.text}</span> : null}
      </span>
      {line.detail ? <span className="truncate text-caption text-muted-foreground in-data-[home-card=agenda]:text-alpha-foreground/85">{line.detail}</span> : null}
    </HomeCardText>
  ));
  return withheld ? <span data-screen-withheld="" className="contents">{rows}</span> : rows;
}

/** A line under a card's rows that says what went wrong, shown only then. */
export function HomeCardFoot({ children }: { children: ReactNode }) {
  return <HomeCardText><span className="truncate text-xs font-semibold text-warn">{children}</span></HomeCardText>;
}
