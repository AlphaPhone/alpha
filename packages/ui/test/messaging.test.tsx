// @vitest-environment happy-dom
// spec/app/telegram/index.md, "Story: Use my Telegram account on my phone"; spec/app/slack/index.md, "Story: See what changed in Slack while it is open"
import { act, type ReactNode } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, describe, expect, it, vi } from "vitest";
import { ChatComposer } from "../src/components/messaging/ChatComposer.tsx";
import { MessageItem } from "../src/components/messaging/MessageItem.tsx";

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const mounted: Array<{ root: Root; host: HTMLElement }> = [];

function render(node: ReactNode): HTMLElement {
  const host = document.createElement("div");
  document.body.appendChild(host);
  const root = createRoot(host);
  act(() => {
    root.render(node);
  });
  mounted.push({ root, host });
  return host;
}

afterEach(() => {
  while (mounted.length > 0) {
    const one = mounted.pop()!;
    act(() => {
      one.root.unmount();
    });
    one.host.remove();
  }
});

function mountComposer(value: string) {
  const onSend = vi.fn();
  const host = render(
    <ChatComposer
      value={value}
      placeholder="Message Ana"
      onValueChange={() => undefined}
      onSend={onSend}
    />,
  );
  return { box: host.querySelector("textarea")!, onSend };
}

describe("messaging UI phase 2 primitives", () => {
  // spec/app/telegram/index.md, "Story: Use my Telegram account on my phone"; spec/app/slack/index.md, "Story: See what changed in Slack while it is open"
  it("renders safe http/https links with trimmed punctuation and rejects unsafe schemes in MessageItem", () => {
    const opened: string[] = [];
    const host = render(
      <MessageItem
        layout="bubble"
        sender="Ana Lima"
        time="14:22"
        highlighted
        onOpenLink={(href) => opened.push(href)}
        body="Read https://en.wikipedia.org/wiki/Alpha_(phone). Also (http://example.org/notes)! Ignore javascript:alert(1) and https://user:secret@example.org/x"
      />,
    );

    const article = host.querySelector("article");
    expect(article?.getAttribute("data-highlighted")).toBe("true");

    const links = Array.from(host.querySelectorAll("a"));
    expect(links.map((el) => ({
      text: el.textContent,
      href: el.getAttribute("href"),
      target: el.getAttribute("target"),
      rel: el.getAttribute("rel"),
    }))).toEqual([
      {
        text: "https://en.wikipedia.org/wiki/Alpha_(phone)",
        href: "https://en.wikipedia.org/wiki/Alpha_(phone)",
        target: "_blank",
        rel: "noopener noreferrer",
      },
      {
        text: "http://example.org/notes",
        href: "http://example.org/notes",
        target: "_blank",
        rel: "noopener noreferrer",
      },
    ]);

    act(() => {
      links[0]?.click();
    });
    expect(opened).toEqual(["https://en.wikipedia.org/wiki/Alpha_(phone)"]);
  });

  // spec/app/telegram/index.md, "Story: Use my Telegram account on my phone"; spec/app/slack/index.md, "Story: See what changed in Slack while it is open"
  it("supports IME-safe Enter and Cmd/Ctrl+Enter submission in ChatComposer while keeping Shift+Enter for newlines", () => {
    const { box, onSend } = mountComposer("Hello world");

    act(() => {
      box.dispatchEvent(new KeyboardEvent("keydown", { key: "Enter", shiftKey: true, bubbles: true, cancelable: true }));
    });
    expect(onSend).toHaveBeenCalledTimes(0);

    act(() => {
      box.dispatchEvent(new KeyboardEvent("keydown", { key: "Enter", isComposing: true, bubbles: true, cancelable: true }));
    });
    expect(onSend).toHaveBeenCalledTimes(0);

    act(() => {
      box.dispatchEvent(new Event("compositionend", { bubbles: true }));
      box.dispatchEvent(new KeyboardEvent("keydown", { key: "Enter", bubbles: true, cancelable: true }));
    });
    expect(onSend).toHaveBeenCalledTimes(0);

    act(() => {
      box.dispatchEvent(new KeyboardEvent("keydown", { key: "Enter", metaKey: true, bubbles: true, cancelable: true }));
      box.dispatchEvent(new KeyboardEvent("keydown", { key: "Enter", ctrlKey: true, bubbles: true, cancelable: true }));
    });
    expect(onSend).toHaveBeenCalledTimes(2);
  });

  // spec/app/telegram/index.md, "Story: Use my Telegram account on my phone"; spec/app/slack/index.md, "Story: See what changed in Slack while it is open"
  it("does not submit empty or whitespace-only drafts on Enter or Cmd/Ctrl+Enter in ChatComposer", () => {
    const { box, onSend } = mountComposer("   ");

    act(() => {
      box.dispatchEvent(new KeyboardEvent("keydown", { key: "Enter", bubbles: true, cancelable: true }));
      box.dispatchEvent(new KeyboardEvent("keydown", { key: "Enter", metaKey: true, bubbles: true, cancelable: true }));
    });
    expect(onSend).toHaveBeenCalledTimes(0);
  });
});
