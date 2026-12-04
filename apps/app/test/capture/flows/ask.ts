import type { AreaFlows } from "../flow.ts";

export const ask: AreaFlows = {
  area: "ask",
  flows: [],
  unreachable: [
    {
      story: 'spec/app/ask/index.md, "Story: Talk to my agent"',
      why: "the story's own screen, apps/app/src/ask/Ask.tsx (an area in apps/app/src/ask/index.tsx), is never mounted: apps/app/src/areas.ts:28-70 lists every screen of Alpha and has no line for ./ask/index.tsx, so its Reaching your agent spinner, Your agent did not answer with Try again, its own Stop and Send, The reply stopped, and Alpha cannot tell whether the agent finished are never drawn; Ask Alpha's sheet (apps/app/src/assistant) is the assistant area's, shown under its stories",
    },
  ],
};
