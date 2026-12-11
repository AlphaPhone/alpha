// spec/app/home/cards.md, "The Telegram and Slack cards show unread and mention counts with up to two preview rows, marked not up to date when stale, and are not drawn when disconnected or with nothing unread"; spec/app/home/cards.md, "A card opens its app: the agenda Calendar, Messages and Phone their own, mail Inbox, Telegram and Slack their own, the brief and Workflows Workflows; the agenda asks its calendar again if the last read did not succeed"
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
