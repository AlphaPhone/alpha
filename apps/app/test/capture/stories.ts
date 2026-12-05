import fs from "node:fs";
import path from "node:path";
import type { Citation } from "./flow.ts";

/** Every story of the spec tree, as the tests cite it, in the order the files and their headings give. */
export function stories(root: string): readonly Citation[] {
  return fs
    .globSync("spec/**/*.md", { cwd: root })
    .sort()
    .flatMap((file) =>
      fs
        .readFileSync(path.join(root, file), "utf8")
        .split("\n")
        .flatMap((line) => {
          const heading = /^#{2,} (Story: .+?)\s*$/.exec(line)?.[1];
          return heading === undefined ? [] : [`${file.split(path.sep).join("/")}, "${heading}"` as Citation];
        }),
    );
}

/** The area a story belongs to: the directory under `spec/app/` it is written in, or the spec's own top directory beside the app. */
export const areaOf = (story: Citation): string => {
  const [, top = "", area = ""] = story.split("/");
  return top === "app" ? area : top;
};
