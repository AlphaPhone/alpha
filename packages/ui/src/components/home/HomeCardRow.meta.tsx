import type { ComponentMeta } from "vibestack/stories";
import { HomeAgendaCard } from "./HomeAgendaCard.tsx";
import { HomeBriefCard } from "./HomeBriefCard.tsx";
import type { HomeCardRowProps } from "./HomeCardRow.tsx";
import { HomeMailCard } from "./HomeMailCard.tsx";

export const homeCards = [
  <HomeAgendaCard key="agenda" aria-label="Open calendar event: Design review, Tue, Nov 24, 3:00 PM – 3:30 PM" mark={{ kind: "Day", weekday: "Tue", day: "24" }} origin="Work" item={{ title: "Design review", when: "3:00 PM – 3:30 PM" }} />,
  <HomeMailCard key="mail" aria-label="Open Inbox, 3 unread" unread={3} lines={[{ title: "Lunch on Friday?", detail: "Ana Lima" }]} meta={{ text: "9:41 AM", tone: "quiet" }} />,
  <HomeBriefCard key="brief" outcome="Finished" summary="Two meetings today; the design review moved to 3 PM." status="Ran 7:00 AM" />,
];

export const meta: ComponentMeta<HomeCardRowProps> = {
  args: { children: homeCards },
};
