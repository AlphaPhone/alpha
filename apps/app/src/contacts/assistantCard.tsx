import { Layer } from "effect";
import { area, type Resident, type Shown } from "../runtime/ui.tsx";
import { Review } from "./Review.tsx";

function AskedContactReview({ runtime }: Shown<Resident>) {
  return <Review runtime={runtime} placement="inline" />;
}

/** The agent's contact review card embedded inline inside Ask Alpha (areas.ts), over the resident agent-requests machine. */
export default area(Layer.empty, AskedContactReview);
