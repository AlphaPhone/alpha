// spec/app/calendar/link.md, "Story: See whether my agent's Calendar reaches Google"; spec/app/calendar/link.md, "Story: Link a Google calendar I can write to, and be told it is synced only when it is"; spec/app/calendar/link.md, "Story: Disconnect Google from Calendar without leaving sync running"
import type { Area } from "../runtime/ui.tsx";
import { CalendarSwitches, GoogleRow } from "./Calendar.tsx";
import calendar from "./index.tsx";

export default {
  open(alpha) {
    const runtime = calendar.runtime(alpha);
    return (
      <>
        <GoogleRow runtime={runtime} />
        <CalendarSwitches runtime={runtime} />
      </>
    );
  },
} satisfies Area;
