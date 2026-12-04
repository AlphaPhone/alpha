import type { Area } from "../runtime/ui.tsx";
import availability, { AvailabilityReview } from "./availability.tsx";

/** Inline calendar availability review inside Ask Alpha (areas.ts), sharing the availability sheet's machine. */
export default {
  open(alpha) {
    const runtime = availability.runtime(alpha);
    return function AskedAvailability() {
      return <AvailabilityReview runtime={runtime} placement="inline" />;
    };
  },
} satisfies Area;
