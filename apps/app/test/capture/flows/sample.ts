import type { AreaFlows } from "../flow.ts";

const why = "Only its own journeys mount it: apps/app/src/areas.ts mounts no sample screen; the screens live in apps/app/test/sample/, and test/sample.test.tsx swaps them in at the Notes and Files views, so no page of the app draws them.";

export const sample: AreaFlows = {
  area: "sample",
  flows: [],
  unshown: [
    { story: 'spec/app/sample/index.md, "Story: See and dismiss reminders"', why },
    { story: 'spec/app/sample/size.md, "Story: Read Alpha at my size"', why },
  ],
};
