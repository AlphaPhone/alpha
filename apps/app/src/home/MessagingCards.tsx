// spec/app/home/cards.md, "Telegram, Slack and Signal show unread counts and up to two previews only for connected accounts with unread rows, and label stale data"; spec/app/home/cards.md, "Cards open their own apps, including Signal, with Calendar for agenda, Inbox for mail and Workflows for the brief. Only agenda retries a failed calendar read"
import { HomeCard, HomeCardFoot, type HomeCardMeta, HomeCardLines } from "@repo/ui";
import { Hash, MessageCircle, Send } from "lucide-react";
import type { ReactNode } from "react";
import * as Cards from "../../gen/app__home__cards.ts";
import type { MessagingPlatform } from "../messaging/bridge.vibe";

/** Render one Home Telegram, Slack, or Signal card with unread/mention counts and up to two preview rows. */
export function renderMessagingCard(
  platform: MessagingPlatform,
  kind: "TelegramCard" | "SlackCard" | "SignalCard",
  card: Cards.Messaging,
  open: { readonly disabled: boolean; readonly onClick: () => void },
): ReactNode {
  const status = Cards.messagingCard(card);
  if (status === "Hidden") return null;
  const isSignal = platform === "Signal";
  const meta: HomeCardMeta | undefined = card.mentions > 0
    ? isSignal
      ? { text: `${card.mentions} ${card.mentions === 1 ? "request" : "requests"}`, tone: "warn" }
      : { text: `${card.mentions} @`, tone: "mention" }
    : undefined;
  const unread = `${platform}, ${card.unread} unread`;
  const secondaryUnit = isSignal
    ? (card.mentions === 1 ? "request" : "requests")
    : (card.mentions === 1 ? "mention" : "mentions");
  const label = card.mentions > 0 ? `${unread}, ${card.mentions} ${secondaryUnit}` : unread;
  return (
    <HomeCard
      key={kind}
      icon={platform === "Slack" ? <Hash /> : platform === "Signal" ? <MessageCircle /> : <Send />}
      count={card.unread}
      data-screen-label={label}
      iconLabel={label}
      disabled={open.disabled}
      onClick={open.onClick}
    >
      <HomeCardLines withheld lines={card.rows.slice(0, 2)} meta={meta} />
      {status === "NotUpdated" ? <HomeCardFoot>Not up to date</HomeCardFoot> : null}
    </HomeCard>
  );
}
