import type { ComponentProps } from "react";
import { Workflow } from "lucide-react";
import { HomeCard, type HomeCardLine, HomeCardLines, type HomeCardMeta } from "./HomeCard.tsx";

/** How current Workflows' rows are. */
export type HomeWorkflowsFreshness = "UpToDate" | "NotCurrent" | "Stale" | "SomeUnavailable";

export type HomeWorkflowsCardProps = Omit<ComponentProps<"button">, "children" | "title"> & {
  /** The first two enabled workflows, shown by name. */
  lines: readonly HomeCardLine[];
  /** How many more are enabled. */
  more: number;
  /** How current they are. */
  freshness: HomeWorkflowsFreshness;
};

const marks: Record<HomeWorkflowsFreshness, string | undefined> = {
  UpToDate: undefined,
  NotCurrent: "Not current",
  Stale: "Stale",
  SomeUnavailable: "Some unavailable",
};

/** The Workflows card: the first two enabled workflows, and beside the first how many more or how current they are; a press opens Workflows. */
export function HomeWorkflowsCard({ lines, more, freshness, ...props }: HomeWorkflowsCardProps) {
  const mark = marks[freshness];
  const meta: HomeCardMeta | undefined = mark ? { text: mark, tone: "warn" } : more > 0 ? { text: `+${more}`, tone: "quiet" } : undefined;
  const said = [lines.map(({ title }) => title).join(", "), more > 0 ? `${more} more` : "", mark ?? ""].filter(Boolean).join(", ");
  return (
    <HomeCard icon={<Workflow />} aria-label={`Open Workflows: ${said}`} {...props}>
      <HomeCardLines lines={lines.map(({ title }) => ({ title, detail: "" }))} meta={meta} />
    </HomeCard>
  );
}
