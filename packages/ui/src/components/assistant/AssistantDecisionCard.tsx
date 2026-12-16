import { CalendarClock, ClipboardCheck } from "lucide-react";
import { cn, focusRing } from "../../lib/cn.ts";
import { Button } from "../Button.tsx";
import { Card } from "../Card.tsx";
import { AssistantCardFrame, type AssistantCardFrameProps } from "./AssistantCardFrame.tsx";

export type AssistantDecisionCardProps = Pick<AssistantCardFrameProps, "settled"> & {
  /** A proposal for the owner to decide, or a change to the calendar to review. */
  variant: "proposal" | "review";
  /** What is proposed or changed. */
  title: string;
  /** What it means, a line or two. */
  detail?: string;
  /** The words of the button; "Review" when left out. */
  action?: string;
  /** The card has been handed on and its decider has not answered. */
  waiting?: boolean;
  /** Hands the card to the area that decides it: the card never decides. */
  onHandOn?: () => void;
  /** Declines the proposal, offered in the card's compact action footer. */
  onDecline?: () => void;
  /** Decline is shown but can't be pressed, such as while the decision is being made. */
  declineDisabled?: boolean;
};

const icons = { proposal: <ClipboardCheck />, review: <CalendarClock /> };

/**
 * A proposal or a calendar change in a reply. It is handed to approvals or to Calendar and settles on what they decide.
 * Given `onDecline`, renders a compact card with the title and detail above a single action bar holding Decline and the primary action.
 * @model spec/app/assistant/cards.md
 */
export function AssistantDecisionCard({ variant, title, detail, action = "Review", waiting = false, onHandOn, onDecline, declineDisabled = false, settled }: AssistantDecisionCardProps) {
  if (!onDecline) {
    return <AssistantCardFrame icon={icons[variant]} title={title} detail={detail} settled={settled}
      actions={onHandOn ? <Button variant="primary" loading={waiting} onClick={onHandOn}>{action}</Button> : null} />;
  }
  return (
    <Card data-screen-withheld="" className="gap-0 overflow-hidden rounded-tile border-0 bg-secondary p-0 text-secondary-foreground">
      <div className="px-4 pt-3.5 pb-3 text-left">
        <span className="flex min-w-0 flex-col gap-0.5">
          <span className={cn("text-sm font-semibold break-words", settled && "text-muted-foreground")}>{title}</span>
          {detail ? <span className="text-meta leading-details whitespace-pre-line break-words text-muted-foreground">{detail}</span> : null}
        </span>
      </div>
      {settled ? null : (
        <div className="flex items-center justify-end gap-2 border-t border-border/60 px-4 py-2.5">
          <button type="button" disabled={declineDisabled} onClick={onDecline}
            className={cn(focusRing, "inline-flex min-h-9 shrink-0 items-center rounded-full bg-accent px-4 text-sm font-semibold text-secondary-foreground transition-colors duration-fast ease-standard hover:bg-accent/80 active:bg-accent/70 disabled:cursor-default disabled:opacity-50")}>Decline</button>
          {onHandOn ? <Button variant="primary" size="sm" loading={waiting} onClick={onHandOn}>{action}</Button> : null}
        </div>
      )}
    </Card>
  );
}
