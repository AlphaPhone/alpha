import type { ComponentProps } from "react";
import { FileText } from "lucide-react";
import { cn } from "../../lib/cn.ts";
import { HomeCard, HomeCardLines, HomeCardText } from "./HomeCard.tsx";

export type HomeBriefCardProps = Omit<ComponentProps<"button">, "children" | "title"> & {
  /** The brief kept for Home finished, or its run failed. */
  outcome: "Finished" | "RunFailed";
  /** What the brief says. */
  summary?: string;
  /** When it ran or failed, such as "Ran 7:02 AM". */
  status: string;
};

/** The brief card: the latest brief and when it ran, or that its run failed; a press opens Workflows. */
export function HomeBriefCard({ outcome, summary, status, className, ...props }: HomeBriefCardProps) {
  return (
    <HomeCard icon={<FileText />} aria-label={`Latest brief, ${status}: ${summary ?? "Didn't run"}`} className={cn("w-[min(100%,calc(280px_*_clamp(1,var(--alpha-text-scale,1),1.3)))] max-w-full", className)} {...props}>
      <HomeCardLines lines={[{ title: "Latest brief", detail: "" }]} meta={{ text: status, tone: outcome === "RunFailed" ? "strong" : "quiet" }} />
      <HomeCardText>
        <span className="line-clamp-2 text-caption font-medium wrap-anywhere">{summary ?? "Didn't run"}</span>
      </HomeCardText>
    </HomeCard>
  );
}
