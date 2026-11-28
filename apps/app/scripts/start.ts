import { mkdirSync, mkdtempSync, rmSync } from "node:fs";
import { build, createServer, preview } from "vite";

if (process.env.SPEC_TESTS === undefined || process.env.ALPHA_FAKES === "phone") {
  const dev = await createServer();
  await dev.listen();
  dev.printUrls();
} else {
  process.env.NODE_ENV = "development";
  mkdirSync(".cache", { recursive: true });
  const outDir = mkdtempSync(".cache/explore-");
  process.once("exit", () => rmSync(outDir, { recursive: true, force: true }));
  process.once("SIGINT", () => process.exit(0));
  process.once("SIGTERM", () => process.exit(0));
  await build({ build: { outDir }, logLevel: "error" });
  const serving = await preview({ build: { outDir } });
  serving.printUrls();
}
