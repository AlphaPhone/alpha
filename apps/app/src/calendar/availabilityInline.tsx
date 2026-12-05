import type { Area } from "../runtime/ui.tsx";
import availability, { AvailabilityReview } from "./availability.tsx";

/** Inline calendar availability review inside Ask Alpha (areas.ts), sharing the availability sheet's machine. */
export default {
  open(alpha) {
    return <AvailabilityReview runtime={availability.runtime(alpha)} placement="inline" />;
  },
} satisfies Area;
