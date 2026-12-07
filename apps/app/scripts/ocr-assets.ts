import { readFileSync } from "node:fs";
import { createRequire } from "node:module";
import { dirname, join } from "node:path";
import type { Plugin } from "vite";

const require = createRequire(import.meta.url);

interface Asset {
  readonly bytes: Buffer;
  readonly type: string;
}

/** The exact locked dependency files used by the offline OCR worker. */
export function localOcrAssets(): ReadonlyMap<string, Asset> {
  const files = new Map<string, Asset>();
  const add = (name: string, dependency: string, source: string, type: string) => {
    const directory = dirname(require.resolve(`${dependency}/package.json`));
    files.set(name, { bytes: readFileSync(join(directory, source)), type });
  };
  add("worker.min.js", "tesseract.js", "dist/worker.min.js", "text/javascript");
  for (const core of ["lstm", "simd-lstm", "relaxedsimd-lstm"]) {
    const name = `tesseract-core-${core}.wasm.js`;
    add(name, "tesseract.js-core", name, "text/javascript");
  }
  add("eng.traineddata.gz", "@tesseract.js-data/eng", "4.0.0_best_int/eng.traineddata.gz", "application/gzip");
  add("tesseract-LICENSE.txt", "tesseract.js", "LICENSE.md", "text/plain");
  add("core-LICENSE.txt", "tesseract.js-core", "LICENSE", "text/plain");
  return files;
}

/** Serve the locked on-device OCR runtime and optionally include it in a package. */
export function localOcr(bundle = false): Plugin {
  let cached: ReturnType<typeof localOcrAssets> | undefined;
  const load = () => (cached ??= localOcrAssets());
  return {
    name: "alpha-local-ocr",
    configureServer(server) {
      server.middlewares.use((request, response, next) => {
        const url = request.url ?? "";
        if (!url.startsWith("/ocr/") || request.method !== "GET" && request.method !== "HEAD") return next();
        const file = load().get(url.slice(5));
        if (file === undefined) return next();
        response.writeHead(200, { "Content-Type": file.type, "Content-Length": file.bytes.length, "X-Content-Type-Options": "nosniff", "Cache-Control": "no-cache" });
        response.end(request.method === "HEAD" ? undefined : file.bytes);
      });
    },
    generateBundle() {
      if (!bundle) return;
      for (const [name, file] of load()) this.emitFile({ type: "asset", fileName: `ocr/${name}`, source: file.bytes });
    },
  };
}
