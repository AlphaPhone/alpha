import type { ComponentProps } from "react";
import { MessageSquare, Phone } from "lucide-react";
import { HomeCard, type HomeCardLine, HomeCardLines } from "./HomeCard.tsx";

export type HomeCallsCardProps = Omit<ComponentProps<"button">, "children" | "title"> & {
  /** The app the card comes from and opens. */
  app: "Messages" | "Phone";
  /** The rows waiting there: who, and the message or the missed call. */
  lines: readonly HomeCardLine[];
  /** How many wait in the app, as a badge on its icon. */
  count: number;
  /** When the newest of them came, beside the first row. */
  status?: string;
  /** What waits there in words, such as "2 missed calls, 1 voicemail", heard on the icon in place of the count. */
  said?: string;
};

const icons = { Messages: <MessageSquare />, Phone: <Phone /> };

const nouns = { Messages: "unread", Phone: "waiting" };

/** The Messages or Phone card, on an Alpha image: what waits there; a press opens the app. */
export function HomeCallsCard({ app, lines, count, status = "", said, ...props }: HomeCallsCardProps) {
  const label = `${app}, ${count} ${nouns[app]}`;
  return (
    <HomeCard
      data-screen-label={label}
      aria-description={said || undefined}
      iconLabel={said ? `${app}, ${said}` : label}
      icon={icons[app]}
      count={count}
      {...props}
    >
      <HomeCardLines withheld lines={lines} meta={status ? { text: status, tone: "quiet" } : undefined} />
    </HomeCard>
  );
}
