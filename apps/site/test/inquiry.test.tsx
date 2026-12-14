import { describe, expect, it } from "vitest";
import pages from "../enterprise/delivery/pages-entry.mjs";
import worker from "../enterprise/delivery/worker.mjs";

describe('Enterprise inquiries (spec/site/index.md, "Story: Walk through what Alpha does")', () => {
  it("reports success only after the private email binding accepts a valid project", async () => {
    const from = "https://alphaphone.dev";
    const key = "test".repeat(10);
    const sent: unknown[] = [];
    const bindings = {
      INQUIRY_KEY: key,
      INQUIRY_ORIGIN: "https://alpha-phone-inquiries.test.workers.dev",
      INQUIRY_RELAY: {
        fetch: (url: string, init: RequestInit) => worker.fetch(new Request(url, init), {
          INQUIRY_KEY: key,
          INQUIRY_TO: "sales@example.com",
          EMAIL: { send: (mail: unknown) => { sent.push(mail); return { messageId: "receipt" }; } },
        }),
      },
    };
    const post = (origin = from, website = "") => new Request(from + "/api/inquiries", {
      method: "POST", headers: { origin, "content-type": "application/json" },
      body: JSON.stringify({ company: "Example", focus: "Tablet", email: "test@example.org", job: "Plan a pilot.", website }),
    });
    await expect(pages.fetch(post("https://example.org"), bindings)).resolves.toMatchObject({ status: 403 });
    await expect(pages.fetch(post(from, "spam"), bindings)).resolves.toMatchObject({ status: 400 });
    await expect(pages.fetch(post(), {})).resolves.toMatchObject({ status: 503 });
    await expect(pages.fetch(post(), bindings)).resolves.toMatchObject({ status: 201 });
    expect(sent).toHaveLength(1);
    expect(sent[0]).toMatchObject({ to: "sales@example.com", replyTo: "test@example.org" });
  });
});
