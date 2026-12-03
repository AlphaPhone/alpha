import type { ComponentProps } from "react";
import { Inbox } from "lucide-react";
import { HomeCard, HomeCardFoot, type HomeCardLine, HomeCardLines, type HomeCardMeta } from "./HomeCard.tsx";

export type HomeMailCardProps = Omit<ComponentProps<"button">, "children" | "title"> & {
  /** How many messages are unread. */
  unread: number;
  /** The count covers a partial page and can be higher. */
  more?: boolean;
  /** The unread messages Inbox loaded: subject and sender, never a body. */
  lines: readonly HomeCardLine[];
  /** Beside the first message: when Inbox read its page, "Updating…" while it reads, or that it is not up to date. */
  meta?: HomeCardMeta;
  /** Under the messages, only when Inbox's last read failed: "Open to retry" with when it last read. */
  foot?: string;
};

/** The mail card: the unread count on its icon, who wrote and about what, and when it was read; a press opens Inbox. */
export function HomeMailCard({ unread, more = false, lines, meta, foot, ...props }: HomeMailCardProps) {
  const label = `Inbox, ${unread}${more ? "+" : ""} unread`;
  return (
    <HomeCard data-screen-label={label} iconLabel={label} icon={<Inbox />} count={unread} countMore={more} {...props}>
      <HomeCardLines withheld lines={lines} meta={meta} />
      {foot ? <HomeCardFoot>{foot}</HomeCardFoot> : null}
    </HomeCard>
  );
}
