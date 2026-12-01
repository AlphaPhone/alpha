// @vitest-environment happy-dom
import { act, type ReactElement } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, describe, expect, it, vi } from "vitest";
import { AssistantSearchSheet } from "../src/components/assistant/AssistantSearchSheet.tsx";
import { BrowserQuestion } from "../src/components/browser/BrowserQuestion.tsx";
import { BrowserReadAloud } from "../src/components/browser/BrowserReadAloud.tsx";
import { BrowserReview } from "../src/components/browser/BrowserReview.tsx";
import { InboxLinkReview } from "../src/components/inbox/InboxLinkReview.tsx";

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const roots: { root: Root; host: HTMLElement }[] = [];

function render(element: ReactElement) {
  const host = document.createElement("div");
  document.body.append(host);
  const root = createRoot(host);
  act(() => { root.render(element); });
  roots.push({ root, host });
  return host;
}

function unmountAll() {
  for (const item of roots.splice(0)) {
    act(() => { item.root.unmount(); });
    item.host.remove();
  }
}

afterEach(unmountAll);

describe("Safe viewport dialog and search sheet contracts", () => {
  // spec/app/assistant/search.md, "Story: Search my conversations"; spec/app/shell/layers.md, "Story: Keep a sheet or a dialog above the phone"
  it("pads AssistantSearchSheet for the safe top/bottom insets and renders a single header close button", () => {
    const onOpenChange = vi.fn();
    render(
      <AssistantSearchSheet
        open
        onOpenChange={onOpenChange}
        search={{ words: "", hits: [], onWordsChange: vi.fn() }}
      />,
    );

    const dialog = document.querySelector<HTMLElement>('[role="dialog"]');
    expect(dialog).not.toBeNull();
    expect(dialog?.className).toContain("var(--alpha-safe-top)");
    expect(dialog?.className).toContain("var(--alpha-safe-bottom)");
    expect(dialog?.className).toContain("[&>div:first-child>h2]:");
    expect(dialog?.className).not.toContain("[&_h2]:");

    const closeButtons = dialog?.querySelectorAll<HTMLButtonElement>('button[aria-label="Close search"]');
    expect(closeButtons?.length).toBe(1);
    expect(dialog?.firstElementChild?.contains(closeButtons?.[0] ?? null)).toBe(true);

    act(() => { closeButtons?.[0]?.click(); });
    expect(onOpenChange).toHaveBeenCalledWith(false);
  });

  // spec/app/browser/index.md, "Story: Clear all browsing data"; spec/app/inbox/message.md, "Story: Stay safe with what a message carries"; spec/app/shell/layers.md, "Story: Keep a sheet or a dialog above the phone"
  it("clamps Browser and Inbox review dialogs against the safe viewport height", () => {
    const cases: readonly { readonly role: string; readonly element: ReactElement }[] = [
      {
        role: "dialog",
        element: (
          <BrowserQuestion
            source="https://example.com"
            question=""
            excerpt="Selected text"
            ready
            onQuestion={vi.fn()}
            onExcerpt={vi.fn()}
            onConfirm={vi.fn()}
            onCancel={vi.fn()}
          />
        ),
      },
      {
        role: "dialog",
        element: (
          <BrowserReadAloud
            origin="https://example.com"
            excerpt="Selected text"
            pending={false}
            reading={false}
            blocked={false}
            onExcerpt={vi.fn()}
            onRead={vi.fn()}
            onStop={vi.fn()}
            onClose={vi.fn()}
          />
        ),
      },
      {
        role: "alertdialog",
        element: (
          <BrowserReview
            open
            title="Clear browsing data?"
            confirmLabel="Clear"
            onConfirm={vi.fn()}
            onCancel={vi.fn()}
          >
            Removes saved history and cookies.
          </BrowserReview>
        ),
      },
      {
        role: "alertdialog",
        element: (
          <InboxLinkReview
            open
            destination="https://example.com/path"
            onOpen={vi.fn()}
            onClose={vi.fn()}
          />
        ),
      },
    ];

    for (const item of cases) {
      render(item.element);
      const surface = document.querySelector<HTMLElement>(`[role="${item.role}"]`);
      expect(surface).not.toBeNull();
      expect(surface?.className).toContain("var(--alpha-viewport-height,100dvh)");
      expect(surface?.className).toContain("var(--alpha-safe-top,0px)");
      expect(surface?.className).not.toContain("calc(100dvh-");
      unmountAll();
    }
  });
});
