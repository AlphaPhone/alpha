import type { ComponentProps } from "react";
import { AlarmClock, Timer } from "lucide-react";
import { cn } from "../../lib/cn.ts";
import { Progress } from "../Progress.tsx";
import { HomeCard, HomeCardText } from "./HomeCard.tsx";

export type HomeClockCardProps = Omit<ComponentProps<"button">, "children" | "title"> & {
  /** A timer that runs or rings, or the next alarm. */
  kind: "timer" | "alarm";
  /** The time left on the timer, that its time is up, or when the alarm rings, such as "7:00 AM". */
  time: string;
  /** The timer's name, or the alarm's name and how long until it rings. */
  detail: string;
  /** How much of the timer has run, from 0 to 1, as a ring around its icon; left out for an alarm or a ringing timer. */
  progress?: number;
  /** The timer's time is up. */
  ringing?: boolean;
};

/** The Clock card in Home's row: a timer counting down or ringing, or else the next alarm; a press opens Clock. */
export function HomeClockCard({ kind, time, detail, progress, ringing = false, ...props }: HomeClockCardProps) {
  const Glyph = kind === "timer" ? Timer : AlarmClock;
  const icon = progress === undefined ? <Glyph /> : (
    <Progress shape="ring" value={progress} max={1} aria-label="Time used"><Glyph /></Progress>
  );
  return (
    <HomeCard iconLabel="Clock" icon={icon} {...props}>
      <HomeCardText className="max-w-62 gap-px">
        <span className={cn("text-base font-semibold tabular-nums", ringing && "text-warn")}>{time}</span>
        {detail ? <span className="truncate text-caption text-muted-foreground">{detail}</span> : null}
      </HomeCardText>
    </HomeCard>
  );
}
