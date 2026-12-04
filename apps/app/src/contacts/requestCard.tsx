import { Layer } from "effect";
import { area, type Resident, type Shown } from "../runtime/ui.tsx";
import { Review } from "./Review.tsx";

function ContactReviewOverlay({ runtime, alpha }: Shown<Resident>) {
  return <Review runtime={runtime} placement="overlay" inlineAvailable={alpha.slot("assistant/contacts") !== undefined} />;
}

/** The bottom-sheet fallback review of what the agent asked of the phone when Ask Alpha is closed; its machine is resident. */
export default area(Layer.empty, ContactReviewOverlay);
