import { describe, expect, it } from "vitest";
import www from "../enterprise/www/worker.mjs";

describe('Public links (spec/site/index.md, "Story: Walk through what Alpha does")', () => {
  it("redirects www to HTTPS on the canonical host and preserves the path and query", () => {
    for (const path of ["/", "/privacy?from=mobile", "//example.org/?q=one%20two"]) {
      const response = www.fetch(new Request("http://www.alphaphone.dev" + path));
      expect(response.status).toBe(308);
      expect(response.headers.get("location")).toBe("https://alphaphone.dev" + path);
    }
  });
});
