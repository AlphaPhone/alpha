// @vitest-environment jsdom
import type { MailMessage } from "@elizaos/cloud";
import { describe, expect, it } from "vitest";
import { type InlineImageMap, frameDocument, prepareMessage } from "../src/inbox/mail-html.ts";

const samplePngBase64 = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO7Z0sQAAAAASUVORK5CYII=";
const sampleJpgBase64 = "/9j/4AAQSkZJRgABAQEASABIAAD/2wBDAAgGBgcGBQgHBwcJCQgKDBQNDAsLDBkSEw8UHRofHh0a";

function mailWithHtml(bodyHtml: string | null, bodyText = "Plain body", inlineImages?: InlineImageMap): MailMessage {
  const base: MailMessage = {
    message: {
      id: "msg-1",
      threadId: "thread-1",
      subject: "Images test",
      from: "Sender <sender@example.com>",
      to: ["me@example.com"],
      cc: [],
      snippet: bodyText,
      receivedAt: "2026-01-10T12:00:00.000Z",
      labels: ["INBOX"],
      isUnread: true,
      isImportant: false,
      likelyReplyNeeded: false,
      triageScore: 0,
      triageReason: "",
      metadata: { historyId: "100" },
    },
    bodyText,
    bodyHtml,
    bodyHtmlStatus: bodyHtml === null ? "none" : "available",
    attachments: [],
  };
  return inlineImages ? Object.assign(base, { inlineImages }) : base;
}

describe("mail-html image sanitization and rendering", () => {
  // spec/app/inbox/message.md, "Story: Stay safe with what a message carries"
  it("accepts data:image/jpg and strips RFC 2045 whitespace/newlines in base64 data URIs", () => {
    const wrapped = `data:image/jpg;base64,${sampleJpgBase64.slice(0, 24)}\r\n  ${sampleJpgBase64.slice(24, 48)}\n\t${sampleJpgBase64.slice(48)}`;
    const prepared = prepareMessage(mailWithHtml(`<p>Receipt</p><img src="${wrapped}" alt="Logo" />`));
    expect(prepared.formatted).toBeDefined();
    expect(prepared.formatted?.remoteImages).toBe(0);

    const hiddenDoc = frameDocument(prepared.formatted!, false);
    expect(hiddenDoc).toContain(`src="data:image/jpeg;base64,${sampleJpgBase64}"`);
    expect(hiddenDoc).not.toContain("\r\n");
  });

  // spec/app/inbox/message.md, "Remote images load only after Show images, or when the owner turned on loading them in Settings"
  it("upgrades protocol-relative // URLs to https:// and gates them behind remote image consent", () => {
    const prepared = prepareMessage(mailWithHtml(`<img src="//cdn.example.com/hero.png" alt="Hero" />`));
    expect(prepared.formatted?.remoteImages).toBe(1);

    const hiddenDoc = frameDocument(prepared.formatted!, false);
    expect(hiddenDoc).toContain("[Image: Hero]");
    expect(hiddenDoc).not.toContain("https://cdn.example.com/hero.png");

    const shownDoc = frameDocument(prepared.formatted!, true);
    expect(shownDoc).toContain(`src="https://cdn.example.com/hero.png"`);
  });

  // spec/app/inbox/message.md, "Remote images load only after Show images, or when the owner turned on loading them in Settings"
  it("extracts the first valid URL from srcset, <picture><source>, and <td background>", () => {
    const html = [
      `<img srcset="http://insecure.example.com/a.png 1x, //cdn.example.com/from-srcset.webp 2x" alt="Srcset" />`,
      `<picture><source srcset="https://res.cloudinary.com/demo/image/upload/w_300,c_scale/sample.jpg 1x, https://cdn.example.com/fallback.jpg 2x" /><img alt="Picture" /></picture>`,
      `<table><tr><td background="https://cdn.example.com/cell-bg.png">Banner</td></tr></table>`,
    ].join("");
    const prepared = prepareMessage(mailWithHtml(html));
    expect(prepared.formatted?.remoteImages).toBe(3);

    const shownDoc = frameDocument(prepared.formatted!, true);
    expect(shownDoc).toContain(`src="https://cdn.example.com/from-srcset.webp"`);
    expect(shownDoc).toContain(`src="https://res.cloudinary.com/demo/image/upload/w_300,c_scale/sample.jpg"`);
    expect(shownDoc).toContain(`src="https://cdn.example.com/cell-bg.png"`);
    expect(shownDoc).not.toContain("<source");
    expect(shownDoc).not.toContain("background=");
  });

  // spec/app/inbox/message.md, "Story: Stay safe with what a message carries"
  it("resolves cid: inline images via InlineImageMap and blocks unsafe cid: targets", () => {
    const inlineMap: InlineImageMap = new Map([
      ["<Logo@Example.COM>", `data:image/png;base64,${samplePngBase64}`],
      ["remote-cid", "//cdn.example.com/inline.jpg"],
      ["evil-svg", "data:image/svg+xml;base64,PHN2Zy8+"],
      ["evil-js", "javascript:alert(1)"],
    ]);
    const html = [
      `<img src="cid:logo@example.com" alt="Inline logo" />`,
      `<img src="cid:remote-cid" alt="Remote cid" />`,
      `<img src="cid:evil-svg" alt="Bad svg" />`,
      `<img src="cid:evil-js" alt="Bad js" />`,
      `<img src="cid:missing" alt="Missing" />`,
    ].join("");
    const prepared = prepareMessage(mailWithHtml(html), inlineMap);
    expect(prepared.formatted?.remoteImages).toBe(1);

    const hiddenDoc = frameDocument(prepared.formatted!, false);
    expect(hiddenDoc).toContain(`src="data:image/png;base64,${samplePngBase64}"`);
    expect(hiddenDoc).toContain("[Image: Remote cid]");
    expect(hiddenDoc).not.toContain("svg+xml");
    expect(hiddenDoc).not.toContain("javascript:");

    const shownDoc = frameDocument(prepared.formatted!, true);
    expect(shownDoc).toContain(`src="https://cdn.example.com/inline.jpg"`);

    const attachedPrepared = prepareMessage(mailWithHtml(`<img src="cid:logo@example.com" />`, "Plain", { "logo@example.com": `data:image/png;base64,${samplePngBase64}` }));
    expect(frameDocument(attachedPrepared.formatted!, false)).toContain(`src="data:image/png;base64,${samplePngBase64}"`);
  });

  // spec/app/inbox/message.md, "Story: Stay safe with what a message carries"
  it("extracts safe images as a bounded fallback for >512 KB HTML newsletters instead of dropping all images", () => {
    const filler = "<div>" + "a".repeat(520 * 1024) + "</div>";
    const largeHtml = [
      filler,
      `<img src="https://cdn.example.com/pixel.gif" width="1" height="1" />`,
      `<img src="https://cdn.example.com/hidden.png" style="display: none" />`,
      `<img src="https://cdn.example.com/newsletter-hero.jpg" alt="Weekly Hero" />`,
      `<img srcset="//cdn.example.com/card.webp 2x" alt="Card" />`,
      `<img src="javascript:alert(1)" alt="XSS" />`,
      `<script>alert('xss')</script>`,
    ].join("");
    const prepared = prepareMessage(mailWithHtml(largeHtml, "Weekly digest <script>not html</script>"));
    expect(prepared.formatted).toBeDefined();
    expect(prepared.formatted?.remoteImages).toBe(2);

    const hiddenDoc = frameDocument(prepared.formatted!, false);
    expect(hiddenDoc).toContain("Weekly digest &lt;script&gt;not html&lt;/script&gt;");
    expect(hiddenDoc).toContain("[Image: Weekly Hero]");
    expect(hiddenDoc).toContain("[Image: Card]");
    expect(hiddenDoc).not.toContain("pixel.gif");
    expect(hiddenDoc).not.toContain("hidden.png");
    expect(hiddenDoc).not.toContain("<script>");

    const shownDoc = frameDocument(prepared.formatted!, true);
    expect(shownDoc).toContain(`src="https://cdn.example.com/newsletter-hero.jpg"`);
    expect(shownDoc).toContain(`src="https://cdn.example.com/card.webp"`);

    const largeTextOnly = prepareMessage(mailWithHtml(filler, "No images here"));
    expect(largeTextOnly.formatted).toBeUndefined();
  });

  // spec/app/inbox/message.md, "Story: Stay safe with what a message carries"
  it("handles adversarial >512 KB inputs in linear time without ReDoS backtracking", () => {
    const cases = [
      "<td ".repeat(150_000) + ">",
      "<img ".repeat(150_000) + ">",
      `<img ${"a".repeat(600_000)} src="https://cdn.example.com/after-junk.png">`,
    ];
    const start = performance.now();
    const results = cases.map((html) => prepareMessage(mailWithHtml(html, "Adversarial")));
    const elapsedMs = performance.now() - start;

    expect(elapsedMs).toBeLessThan(1_000);
    expect(results[0]?.formatted).toBeUndefined();
    expect(results[1]?.formatted).toBeUndefined();
    expect(results[2]?.formatted?.remoteImages).toBe(1);
    const extracted = results[2]?.formatted;
    expect(extracted).toBeDefined();
    if (extracted) expect(frameDocument(extracted, true)).toContain(`src="https://cdn.example.com/after-junk.png"`);
  });

  // spec/app/inbox/message.md, "Nothing in a message reaches outside but a read, Ask Alpha, or a link or attachment the owner confirmed"
  it("strictly blocks XSS vectors including javascript:, vbscript:, svg+xml, text/html, scripts, and event handlers", () => {
    const xssHtml = [
      `<script>window.pwned = true</script>`,
      `<img src="javascript:alert(1)" onerror="alert(2)" />`,
      `<img src="vbscript:msgbox(1)" onload="alert(3)" />`,
      `<img src="data:image/svg+xml;base64,PHN2ZyBvbmxvYWQ9YWxlcnQoMSk+PC9zdmc+" />`,
      `<img src="data:text/html;base64,PHNjcmlwdD5hbGVydCgxKTwvc2NyaXB0Pg==" />`,
      `<img src="https://user:pass@evil.example.com/secret.png" />`,
      `<img src="http://insecure.example.com/plain.png" />`,
      `<img src="///triple.example.com/x.png" />`,
      `<iframe srcdoc="<script>alert(1)</script>"></iframe>`,
      `<link rel="stylesheet" href="https://evil.example.com/style.css" />`,
      `<p onclick="alert(4)">Safe text</p>`,
    ].join("");
    const prepared = prepareMessage(mailWithHtml(xssHtml));
    expect(prepared.formatted).toBeDefined();
    expect(prepared.formatted?.remoteImages).toBe(0);

    const doc = frameDocument(prepared.formatted!, true);
    expect(doc).toContain("Safe text");
    expect(doc).not.toContain("<script");
    expect(doc).not.toContain("javascript:");
    expect(doc).not.toContain("vbscript:");
    expect(doc).not.toContain("svg+xml");
    expect(doc).not.toContain("data:text/html");
    expect(doc).not.toContain("onerror");
    expect(doc).not.toContain("onload");
    expect(doc).not.toContain("onclick");
    expect(doc).not.toContain("user:pass");
    expect(doc).not.toContain("http://insecure.example.com");
    expect(doc).not.toContain("<iframe");
    expect(doc).not.toContain("<link");
  });
});
