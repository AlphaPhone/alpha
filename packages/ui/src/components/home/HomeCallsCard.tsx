import type { ComponentProps } from "react";
import { MessageSquare, Phone } from "lucide-react";
import { HomeCard, type HomeCardLine, HomeCardLines } from "./HomeCard.tsx";

export type HomeCallsCardProps = Omit<ComponentProps<"button">, "children" | "title" | "aria-label"> & {
  /** What a press opens and what waits there, in words. */
  "aria-label": string;
  /** The app the card comes from and opens. */
  app: "Messages" | "Phone";
  /** The rows waiting there: who, and the message or the missed call. */
  lines: readonly HomeCardLine[];
  /** How many wait in the app, as a badge on its icon. */
  count: number;
  /** When the newest of them came, beside the first row. */
  status?: string;
};

const icons = { Messages: <MessageSquare />, Phone: <Phone /> };

/** The Messages or Phone card, on an Alpha image: what waits there; a press opens the app. */
export function HomeCallsCard({ app, lines, count, status = "", ...props }: HomeCallsCardProps) {
  return (
    <HomeCard icon={icons[app]} count={count} {...props}>
      <HomeCardLines lines={lines} meta={status ? { text: status, tone: "quiet" } : undefined} />
    </HomeCard>
  );
}
