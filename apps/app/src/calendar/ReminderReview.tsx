// spec/app/calendar/reminderReopen.md, "Story: Review reopening the selected reminder without an alert"; spec/app/calendar/editor.md, "Moving a completed reminder keeps its edited draft on screen until the owner approves rescheduling"
import { Button, Sheet, SheetContent } from "@repo/ui";

interface ReminderReviewProps {
  open: boolean;
  title: string;
  details?: string;
  action: string;
  sending?: boolean;
  onApprove: () => void;
  onCancel: () => void;
  returnFocus?: () => HTMLElement | null;
}

/** A reviewed change to the selected Calendar reminder. */
export function ReminderReview({ open, title, details, action, sending, onApprove, onCancel, returnFocus }: ReminderReviewProps) {
  return (
    <Sheet open={open} onOpenChange={(shown) => { if (!shown && !sending) onCancel(); }}>
      <SheetContent
        title={title}
        description={details}
        data-screen-withheld=""
        actions={
          <>
            <Button variant="secondary" disabled={sending} onClick={onCancel}>Cancel</Button>
            <Button loading={sending} onClick={onApprove}>{action}</Button>
          </>
        }
        onCloseAutoFocus={(event) => {
          const control = returnFocus?.();
          if (!control?.isConnected) return;
          event.preventDefault();
          control.focus();
        }}
      />
    </Sheet>
  );
}
