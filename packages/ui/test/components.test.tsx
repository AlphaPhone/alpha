// @vitest-environment happy-dom
import { act, type ReactElement } from "react";
import { createRoot, type Root } from "react-dom/client";
import { Bell, Pencil } from "lucide-react";
import { screen, userEvent } from "storybook/test";
import { afterEach, describe, expect, it, vi } from "vitest";

const mapState = vi.hoisted(() => ({
  markers: [] as { element: HTMLElement; removed: boolean }[],
  easeTo: [] as unknown[],
  fitBounds: [] as unknown[],
  maps: [] as { style: unknown; center?: unknown; zoom?: unknown; bearing?: unknown; pitch?: unknown }[],
  paint: [] as { layer: string; prop: string; value: unknown }[],
  center: { lng: 0, lat: 20 },
  zoom: 14,
  bearing: 0,
  pitch: 0,
  containerHeight: 0,
}));

vi.mock("maplibre-gl", () => {
  class Marker {
    readonly element: HTMLElement;
    removed = false;
    constructor(options?: { element?: HTMLElement }) {
      this.element = options?.element ?? document.createElement("div");
      mapState.markers.push(this);
    }
    getElement() { return this.element; }
    setLngLat() { return this; }
    addTo() { return this; }
    remove() { this.removed = true; }
  }
  class Map {
    private handlers = new globalThis.Map<string, (() => void)[]>();
    private layers = new Set<string>();
    constructor(options?: { style?: unknown; center?: unknown; zoom?: unknown; bearing?: unknown; pitch?: unknown }) {
      mapState.maps.push({
        style: options?.style,
        center: options?.center,
        zoom: options?.zoom,
        bearing: options?.bearing,
        pitch: options?.pitch,
      });
      if (typeof options?.style === "object" && options.style !== null && "layers" in options.style) {
        const layers = (options.style as { layers?: { id?: string }[] }).layers ?? [];
        for (const layer of layers) if (layer.id) this.layers.add(layer.id);
      }
    }
    once(event: string, fn: () => void) { this.on(event, fn); }
    on(event: string, fn: () => void) {
      this.handlers.set(event, [...(this.handlers.get(event) ?? []), fn]);
      if (event === "style.load" || event === "load") fn();
    }
    addSource() {}
    addLayer(layer?: { id?: string }) { if (layer?.id) this.layers.add(layer.id); }
    getLayer(id: string) { return this.layers.has(id) ? { id } : undefined; }
    setPaintProperty(layer: string, prop: string, value: unknown) { mapState.paint.push({ layer, prop, value }); }
    getSource() { return { setData() {} }; }
    easeTo(options?: unknown) { mapState.easeTo.push(options); }
    fitBounds(_bounds: unknown, options?: unknown) { mapState.fitBounds.push(options); }
    getCenter() {
      const point = { lng: mapState.center.lng, lat: mapState.center.lat, wrap() { return point; } };
      return point;
    }
    getZoom() { return mapState.zoom; }
    getBearing() { return mapState.bearing; }
    getPitch() { return mapState.pitch; }
    getBounds() { return { getNorth: () => 1, getSouth: () => 0, getEast: () => 1, getWest: () => 0 }; }
    getCanvas() { return { focus() {} }; }
    getContainer() { return { clientHeight: mapState.containerHeight }; }
    zoomIn() {}
    zoomOut() {}
    remove() {}
  }
  class LngLatBounds {
    extend() { return this; }
  }
  return {
    Map,
    Marker,
    LngLatBounds,
    config: { MAX_PARALLEL_IMAGE_REQUESTS: 16, MAX_PARALLEL_IMAGE_REQUESTS_PER_FRAME: 8 },
    setWorkerUrl() {},
    setWorkerCount() {},
    addProtocol() {},
    removeProtocol() {},
  };
});

import { AssistantChatActions, MessageAttachmentsMenu } from "../src/components/assistant/AssistantChatActions.tsx";
import { AssistantDeviceReceipt } from "../src/components/assistant/AssistantDeviceReceipt.tsx";
import { AssistantGrabber, type AssistantRelease } from "../src/components/assistant/AssistantGrabber.tsx";
import { AssistantMessage } from "../src/components/assistant/AssistantMessage.tsx";
import { replyWords } from "../src/components/assistant/replyMarkdown.ts";
import { AssistantSearchSheet } from "../src/components/assistant/AssistantSearchSheet.tsx";
import { BrowserMenu } from "../src/components/browser/BrowserMenu.tsx";
import { BrowserTabs } from "../src/components/browser/BrowserTabs.tsx";
import { CalendarEventMenu, CalendarEventPage } from "../src/components/calendar/CalendarEventPage.tsx";
import { CalendarChip, CalendarDayChips, CalendarFormPage } from "../src/components/calendar/CalendarForm.tsx";
import { aboveDockFootPadding, dockReserve } from "../src/lib/styles.ts";
import { HomeTileGrid } from "../src/components/home/HomeTileGrid.tsx";
import { InboxAccountList } from "../src/components/inbox/InboxAccountList.tsx";
import { InboxListScreen } from "../src/components/inbox/InboxListScreen.tsx";
import { InboxMessageRow } from "../src/components/inbox/InboxMessageRow.tsx";
import { invertHexColor, MapView } from "../src/components/MapView.tsx";
import { Avatar } from "../src/components/Avatar.tsx";
import { AttachMediaSheet } from "../src/components/messaging/AttachMediaSheet.tsx";
import { AuthStepFrame } from "../src/components/messaging/AuthStepFrame.tsx";
import { ChatComposer } from "../src/components/messaging/ChatComposer.tsx";
import { ChatList } from "../src/components/messaging/ChatList.tsx";
import { ChatTimeline } from "../src/components/messaging/ChatTimeline.tsx";
import { ConversationRow } from "../src/components/messaging/ConversationRow.tsx";
import { formatDateDivider, formatListTime } from "../src/components/messaging/formatTime.ts";
import { MessageItem } from "../src/components/messaging/MessageItem.tsx";
import { PhotosMenu } from "../src/components/photos/PhotosMenu.tsx";
import { Progress } from "../src/components/Progress.tsx";
import { SearchField } from "../src/components/SearchField.tsx";
import { Menu, MenuContent, MenuItem, MenuTrigger } from "../src/components/Menu.tsx";
import { LayerCompanionContext } from "../src/lib/layers.tsx";
import { Sheet, SheetContent } from "../src/components/Sheet.tsx";
import { SettingsNetworkPage } from "../src/components/settings/SettingsNetworkPage.tsx";
import { StartupMark } from "../src/components/startup/StartupMark.tsx";
import { StartupSurface } from "../src/components/startup/StartupSurface.tsx";

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

let host: HTMLDivElement | undefined;
let root: Root | undefined;

function render(element: ReactElement) {
  if (!host) {
    host = document.createElement("div");
    document.body.appendChild(host);
    root = createRoot(host);
  }
  act(() => { root!.render(element); });
  return host;
}

afterEach(() => {
  if (root) {
    act(() => { root!.unmount(); });
    root = undefined;
  }
  host?.remove();
  host = undefined;
  mapState.markers.length = 0;
  mapState.fitBounds.length = 0;
  mapState.maps.length = 0;
  mapState.paint.length = 0;
  mapState.center = { lng: 0, lat: 20 };
  mapState.zoom = 14;
  mapState.bearing = 0;
  mapState.pitch = 0;
  mapState.containerHeight = 0;
  document.documentElement.classList.remove("dark", "light");
  delete document.documentElement.dataset.alphaTheme;
  document.documentElement.style.removeProperty("color-scheme");
});

function pointer(type: string, init: PointerEventInit & { timeStamp?: number }) {
  const event = new PointerEvent(type, { bubbles: true, cancelable: true, isPrimary: true, button: 0, pointerId: 1, ...init });
  if (init.timeStamp !== undefined) Object.defineProperty(event, "timeStamp", { value: init.timeStamp });
  return event;
}

function drag(target: HTMLElement, points: readonly [number, number][]) {
  act(() => {
    points.forEach(([clientY, timeStamp], index) => {
      const type = index === 0 ? "pointerdown" : index === points.length - 1 ? "pointerup" : "pointermove";
      target.dispatchEvent(pointer(type, { pointerId: 1, clientY, timeStamp }));
    });
  });
}

const noop = () => undefined;

describe("UI component contracts", () => {
  // spec/app/startup/index.md, "Story: Show the surface that fits"
  it("shows the startup mark instead of a blank screen while presentation is unknown even after connection resolves", () => {
    const container = render(
      <StartupSurface
        presentation="Launcher"
        known={false}
        connection="Connected"
        homeTakesInput={false}
        home={<h1>Home</h1>}
      />,
    );
    expect(container.querySelector('[role="status"][aria-label="Loading Alpha"]')).not.toBeNull();
    expect(container.querySelector("h1")).toBeNull();
  });

  // spec/app/assistant/dock.md, "Story: Drag Ask Alpha where I want it"
  it("does not report a zero-delta or paused release as a flick, and ignores secondary pointers", () => {
    const releases: AssistantRelease[] = [];
    const cancels: number[] = [];
    const container = render(
      <AssistantGrabber
        onRelease={(release) => releases.push(release)}
        onCancel={({ now }) => cancels.push(now)}
      />,
    );
    const button = container.querySelector("button")!;

    drag(button, [[400, 100], [360, 200], [360, 200], [360, 200]]);
    expect(releases).toHaveLength(1);
    expect(releases[0]?.flick).toBe(false);

    releases.length = 0;
    drag(button, [[400, 100], [300, 120], [300, 620]]);
    expect(releases).toHaveLength(1);
    expect(releases[0]?.flick).toBe(false);

    releases.length = 0;
    act(() => {
      button.dispatchEvent(pointer("pointerdown", { pointerId: 1, clientY: 400, timeStamp: 100 }));
      button.dispatchEvent(pointer("pointermove", { pointerId: 1, clientY: 320, timeStamp: 140 }));
      button.dispatchEvent(pointer("pointerdown", { pointerId: 2, isPrimary: false, clientY: 500, timeStamp: 150 }));
      button.dispatchEvent(pointer("pointerup", { pointerId: 2, isPrimary: false, clientY: 500, timeStamp: 160 }));
      button.dispatchEvent(pointer("pointerup", { pointerId: 1, clientY: 310, timeStamp: 180 }));
    });
    expect(cancels).toHaveLength(0);
    expect(releases).toHaveLength(1);
    expect(releases[0]?.y).toBe(310);
  });

  // spec/app/messages/composer.md, "Story: Let Alpha suggest a draft"; spec/app/startup/index.md, "Story: Wait for the agent"
  it("uses text-primary rather than text-alpha for text and marks on themed surfaces", () => {
    const composer = render(
      <ChatComposer
        value=""
        onValueChange={() => undefined}
        stagedDraft={{ text: "See you at 5" }}
      />,
    );
    const label = Array.from(composer.querySelectorAll("span")).find((el) => el.textContent === "Alpha's draft · not sent")?.parentElement;
    expect(label?.className).toContain("text-primary");
    expect(label?.className).not.toContain("text-alpha");

    const mark = render(<StartupMark />);
    const status = mark.querySelector('[role="status"]');
    expect(status?.className).toContain("light");
    expect(status?.className).toContain("text-foreground");
    expect(status?.className).not.toContain("text-alpha");
  });

  // spec/app/files/index.md, "Story: Browse my storage"
  it("normalizes non-positive Progress max without producing NaN scaleX", () => {
    const container = render(<Progress aria-label="Upload" value={50} max={0} />);
    const indicator = container.querySelector('[role="progressbar"] > div') as HTMLElement;
    expect(indicator.style.transform).not.toContain("NaN");
    expect(indicator.style.transform).toBe("scaleX(0.5)");
  });

  // spec/app/maps/index.md, "Story: Look at a place"
  it("updates a MapView marker aria-label when a pin label changes at the same coordinates", () => {
    const at = { lat: 43.7312, lng: 7.4211 };
    const drawMap = (label: string) =>
      render(
        <MapView
          label="Map"
          surface={1}
          style={{ kind: "vector", url: "https://tiles.example/style.json" }}
          camera={{ kind: "keep" }}
          compass={() => false}
          onReady={noop}
          onTrouble={noop}
          onPin={noop}
          onPress={noop}
          onPressMove={noop}
          onPressEnd={noop}
          onSettled={noop}
          pins={[{ key: "1", at, label, chosen: true }]}
        />,
      );
    drawMap("43.7312, 7.4211");
    expect(mapState.markers.filter((m) => !m.removed).at(-1)?.element.getAttribute("aria-label")).toBe("43.7312, 7.4211");

    drawMap("Harbour Cafe");
    expect(mapState.markers.filter((m) => !m.removed).at(-1)?.element.getAttribute("aria-label")).toBe("Harbour Cafe");
  });

  // spec/app/home/index.md, "Story: Edit Home"
  it("does not hijack focus back to a previously moved Home tile after focus leaves", () => {
    let tiles = [
      { id: "mail", label: "Inbox", icon: <Bell /> },
      { id: "notes", label: "Notes", icon: <Pencil /> },
    ];
    const draw = (badge?: string) =>
      render(
        <HomeTileGrid
          tiles={tiles.map((t) => (t.id === "mail" ? { ...t, badge } : t))}
          editing
          onMove={({ id, onto, behind }) => {
            const moved = tiles.find((t) => t.id === id)!;
            const rest = tiles.filter((t) => t.id !== id);
            const at = rest.findIndex((t) => t.id === onto);
            rest.splice(behind ? at + 1 : at, 0, moved);
            tiles = rest;
          }}
        />,
      );

    const container = draw(undefined);
    const mailButton = container.querySelector<HTMLButtonElement>('[data-home-tile="mail"]')!;
    mailButton.focus();
    act(() => {
      mailButton.dispatchEvent(new KeyboardEvent("keydown", { key: "ArrowRight", bubbles: true, cancelable: true }));
    });
    draw(undefined);
    expect(document.activeElement).toBe(container.querySelector('[data-home-tile="mail"]'));

    act(() => { (document.activeElement as HTMLElement).blur(); });
    expect(document.activeElement).toBe(document.body);

    draw("1");
    expect(document.activeElement).toBe(document.body);
  });

  // spec/app/calendar/index.md, "Story: Look at an event"; spec/app/photos/index.md, "Story: Browse the library"
  it("omits the calendar source row when source is absent and dismisses CalendarEventMenu and PhotosMenu on outside click or Escape", async () => {
    const page = render(
      <CalendarEventPage title="Dentist" onBack={() => undefined} when="10:00" day="Tue 17 Nov" />,
    );
    const dots = page.querySelectorAll(".rounded-full.bg-primary");
    expect(dots).toHaveLength(1);

    const menuHost = render(
      <CalendarEventMenu items={[{ label: "Edit", onSelect: () => undefined }]} />,
    );
    const trigger = menuHost.querySelector<HTMLButtonElement>('button[aria-label="Event actions"]')!;
    const eventMenu = () => screen.queryByRole("menu", { name: "Event actions" });
    await act(async () => { await userEvent.click(trigger); });
    expect(eventMenu()).not.toBeNull();
    await act(async () => { await userEvent.keyboard("{Escape}"); });
    expect(eventMenu()).toBeNull();

    await act(async () => { await userEvent.click(trigger); });
    expect(eventMenu()).not.toBeNull();
    await act(async () => { await userEvent.click(document.documentElement); });
    expect(eventMenu()).toBeNull();

    const photosHost = render(
      <PhotosMenu label="Album actions" actions={[{ label: "Rename", icon: Pencil, onSelect: () => undefined }]} />,
    );
    act(() => { photosHost.querySelector<HTMLButtonElement>('button[aria-label="Album actions"]')!.click(); });
    expect(photosHost.querySelector('[role="menu"]')).not.toBeNull();
    act(() => {
      photosHost.querySelector('[role="menu"]')!.dispatchEvent(new KeyboardEvent("keydown", { key: "Escape", bubbles: true }));
    });
    expect(photosHost.querySelector('[role="menu"]')).toBeNull();
  });

  // spec/app/calendar/editor.md, "Story: Write an event"
  it("inverts a foreground CalendarChip dot to bg-background when chosen so it remains visible", () => {
    const container = render(<CalendarChip label="This phone's calendar" chosen dot="foreground" />);
    const dot = container.querySelector("span.rounded-full");
    expect(dot?.className).toContain("bg-background");
    expect(dot?.className).not.toContain("bg-foreground");
  });

  // spec/app/browser/index.md, "Story: Open, pick and close tabs"
  it("gates BrowserMenu and BrowserTabs animations behind motion-safe and dismisses BrowserMenu on Escape", () => {
    const closed = vi.fn();
    const menuHost = render(
      <BrowserMenu items={[{ label: "Reload", icon: <Bell />, onSelect: () => undefined }]} onClose={closed} />,
    );
    const dialog = menuHost.querySelector('[role="dialog"]')!;
    expect(dialog.className).toContain("motion-safe:animate-drop");
    expect(dialog.className).not.toMatch(/(?:^|\s)animate-drop(?:\s|$)/);
    act(() => {
      dialog.dispatchEvent(new KeyboardEvent("keydown", { key: "Escape", bubbles: true }));
    });
    expect(closed).toHaveBeenCalledTimes(1);

    const tabsHost = render(
      <BrowserTabs tabs={[{ id: 1, title: "Alpha", where: "alpha.example", current: true }]} />,
    );
    const panel = tabsHost.firstElementChild!;
    expect(panel.className).toContain("motion-safe:animate-rise");
    expect(panel.className).not.toMatch(/(?:^|\s)animate-rise(?:\s|$)/);
  });

  // spec/app/inbox/index.md, "Story: Choose messages"
  it("resets swipe click suppression after suppressing the trailing click in InboxMessageRow", () => {
    const onOpen = vi.fn();
    const onSwipe = vi.fn();
    const container = render(
      <InboxMessageRow
        sender="Ada"
        subject="Hello"
        snippet="Hi"
        time="10:00"
        onOpen={onOpen}
        onSwipe={onSwipe}
      />,
    );
    const row = container.querySelector("button")!;
    act(() => {
      row.dispatchEvent(pointer("pointerdown", { clientX: 200, clientY: 20 }));
      row.dispatchEvent(pointer("pointerup", { clientX: 100, clientY: 20 }));
    });
    expect(onSwipe).toHaveBeenCalledTimes(1);

    act(() => { row.dispatchEvent(new MouseEvent("click", { bubbles: true, detail: 1 })); });
    expect(onOpen).toHaveBeenCalledTimes(0);

    act(() => { row.dispatchEvent(new MouseEvent("click", { bubbles: true, detail: 1 })); });
    expect(onOpen).toHaveBeenCalledTimes(1);
  });

  // spec/app/settings/network.md, "Story: Join a nearby network"
  it("reconciles selected network and clears passphrase when rescanned networks drop or change security", () => {
    const onJoin = vi.fn();
    const fits = (network: { security: string }, passphrase: string) =>
      network.security === "open" ? passphrase.length === 0 : passphrase.length >= 8;
    const props = {
      online: "offline" as const,
      scan: "found" as const,
      fits,
      onJoin,
      onAndroid: noop,
    };
    const container = render(
      <SettingsNetworkPage {...props} networks={[{ name: "Cafe", security: "wpa2" }]} />,
    );
    const cafeRow = () => Array.from(container.querySelectorAll("button")).find((b) => b.textContent?.includes("Cafe"))!;
    act(() => { cafeRow().click(); });
    const input = container.querySelector<HTMLInputElement>('input[type="password"]')!;
    act(() => {
      Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value")?.set?.call(input, "secret123");
      input.dispatchEvent(new Event("input", { bubbles: true }));
    });
    expect(container.querySelector<HTMLButtonElement>('button[type="submit"]')!.disabled).toBe(false);

    render(<SettingsNetworkPage {...props} networks={[{ name: "Cafe", security: "open" }]} />);
    expect(container.querySelector('input[type="password"]')).toBeNull();
    const joinButton = container.querySelector<HTMLButtonElement>('button[type="submit"]')!;
    expect(joinButton.disabled).toBe(false);

    render(<SettingsNetworkPage {...props} networks={[{ name: "Cafe", security: "wpa2" }]} />);
    expect(container.querySelector<HTMLInputElement>('input[type="password"]')!.value).toBe("");

    render(<SettingsNetworkPage {...props} networks={[{ name: "Other", security: "open" }]} />);
    expect(container.querySelector("form")).toBeNull();

    render(<SettingsNetworkPage {...props} networks={[{ name: "Cafe", security: "wpa2" }]} />);
    expect(container.querySelector("form")).toBeNull();
  });

  // spec/app/assistant/cards.md, "A phone step's result chip stands under the reply that offered it, and a reply that only offered the review gives way to it"
  it("draws a phone step's result chip as one of Alpha's lines, its mark first and the chip filling the row in the column of the reply text", () => {
    const container = render(
      <>
        <AssistantMessage author="alpha" text="The reviewed read answered the original request." />
        <AssistantMessage author="alpha" text=""><AssistantDeviceReceipt text="Latest incoming SMS sender ends in 0132." /></AssistantMessage>
      </>,
    );
    const [reply, receipt] = [...container.querySelectorAll<HTMLElement>("[data-alpha-agent-line]")];
    const chip = container.querySelector<HTMLElement>("[data-alpha-device-receipt]");
    const shape = (line: HTMLElement | undefined) => [line?.className.includes("gap-2.5"), line?.firstElementChild?.matches("[data-alpha-agent-mark][aria-hidden]"), line?.firstElementChild?.className, line?.children.length];
    expect([shape(receipt), chip?.parentElement === receipt, chip?.previousElementSibling === receipt?.firstElementChild, chip?.className.includes("flex-1"), chip?.textContent])
      .toEqual([shape(reply), true, true, true, "Latest incoming SMS sender ends in 0132."]);
    expect(shape(reply).slice(0, 2)).toEqual([true, true]);
  });

  // spec/app/assistant/chats.md, "Story: Reuse words from a message"
  it("keeps message actions open across iOS WebKit null-relatedTarget blur when tapping Read aloud, while closing on external blur", () => {
    const onReadAloud = vi.fn();
    const onCopy = vi.fn();
    const onQuote = vi.fn();
    const container = render(
      <AssistantMessage author="alpha" text="Alpha." onQuote={onQuote} onCopy={onCopy} onReadAloud={onReadAloud} />,
    );
    const messageText = container.querySelector<HTMLElement>("[data-alpha-message-text]");
    expect(messageText?.className.includes("cursor-pointer")).toBe(true);
    act(() => { messageText?.click(); });

    const menu = container.querySelector<HTMLElement>("[role=menu]");
    expect(menu).not.toBeNull();
    const readAloud = [...(menu?.querySelectorAll<HTMLButtonElement>("[role=menuitem]") ?? [])]
      .find((item) => item.getAttribute("aria-label") === "Read aloud");
    expect(readAloud).toBeDefined();

    act(() => {
      const pd = new MouseEvent("mousedown", { bubbles: true, cancelable: true });
      readAloud?.dispatchEvent(pd);
      expect(pd.defaultPrevented).toBe(true);
      const article = container.querySelector("article");
      article?.dispatchEvent(new FocusEvent("blur", { bubbles: false, relatedTarget: null }));
    });
    expect(container.querySelector("[role=menu]")).not.toBeNull();

    act(() => { readAloud?.click(); });
    expect(onReadAloud).toHaveBeenCalledTimes(1);
    expect(container.querySelector("[role=menu]")).not.toBeNull();

    act(() => {
      const outside = document.createElement("button");
      document.body.appendChild(outside);
      const article = container.querySelector("article");
      article?.dispatchEvent(new FocusEvent("focusout", { bubbles: true, relatedTarget: outside }));
      outside.remove();
    });
    expect(container.querySelector("[role=menu]")).toBeNull();
  });

  // spec/app/assistant/reply.md, "Prose is drawn with its Markdown: bold, italics, code, headings, lists and quotes; a link is a link only to an https address, and HTML reads as text"
  it("renders Alpha Markdown safely without HTML injection, holds back unclosed streaming marks, and keeps owner messages literal", () => {
    const opened: string[] = [];
    const reply = [
      "The photo shows a **red circle** and *soft* light using `alpha status`.",
      "",
      "- **Check Alpha Phone** at https://example.com/status",
      "- Read [Example Domain](https://example.com/) or [blocked](javascript:alert(1))",
      "",
      "Keep 2 * 3 = 6 and **unclosed and <script>alert(1)</script> literal.",
    ].join("\n");
    const container = render(
      <>
        <AssistantMessage author="alpha" text={reply} onOpenLink={(href) => { opened.push(href); }} />
        <AssistantMessage author="alpha" text="Checking **Examp" streaming />
        <AssistantMessage author="owner" text="Keep **owner** text literal" />
      </>,
    );
    const [alphaReply, streamingReply, ownerReply] = [...container.querySelectorAll("article")];
    expect([...(alphaReply?.querySelectorAll("strong") ?? [])].map((el) => el.textContent)).toEqual(["red circle", "Check Alpha Phone"]);
    expect([
      alphaReply?.querySelector("em")?.textContent,
      alphaReply?.querySelector("code")?.textContent,
      alphaReply?.querySelectorAll("ul > li").length,
      alphaReply?.querySelector("script"),
      [...(alphaReply?.querySelectorAll("a") ?? [])].map((el) => [el.getAttribute("href"), el.textContent]),
    ]).toEqual([
      "soft",
      "alpha status",
      2,
      null,
      [["https://example.com/status", "https://example.com/status"], ["https://example.com/", "Example Domain"]],
    ]);
    expect(alphaReply?.textContent).toContain("2 * 3 = 6 and **unclosed and <script>alert(1)</script> literal.");
    expect(alphaReply?.textContent).not.toContain("**red circle**");

    act(() => { alphaReply?.querySelectorAll("a")[1]?.click(); });
    expect(opened).toEqual(["https://example.com/"]);

    expect(streamingReply?.textContent).toBe("Checking Examp");
    expect([ownerReply?.querySelector("strong"), ownerReply?.textContent]).toEqual([null, "Keep **owner** text literal"]);

    const steps = "1. Save this:\n\n   ```python\n   def a():\n       pass\n\n\n   def b():\n       pass\n   ```\n\n2. **Run it *now***\n\n***Then:** tell me* **a *b";
    const stepsReply = render(<AssistantMessage author="alpha" text={steps} />).querySelector("article");
    expect([
      [...(stepsReply?.querySelectorAll("pre") ?? [])].map((el) => el.textContent),
      stepsReply?.querySelectorAll("ol > li").length,
      stepsReply?.querySelector("strong > em")?.textContent,
      stepsReply?.querySelector("em > strong")?.textContent,
      replyWords(steps),
    ]).toEqual([
      ["def a():\n    pass\n\n\ndef b():\n    pass"],
      2,
      "now",
      "Then:",
      "1. Save this:\n   def a():\n       pass\n   \n   \n   def b():\n       pass\n2. Run it now\n\nThen: tell me **a *b",
    ]);
  });

  // spec/app/maps/credits.md, "The camera goes to what the owner picked, on every map"
  it("applies clamped asymmetric bottom padding to fitBounds when fitting map points above a bottom sheet", () => {
    mapState.containerHeight = 915;
    const baseProps = {
      label: "Map",
      surface: 1,
      style: { kind: "vector" as const, url: "https://tiles.openfreemap.org/styles/bright" },
      pins: [],
      compass: () => false,
      fitPadding: 48,
      onReady: noop,
      onTrouble: noop,
      onPin: noop,
      onPress: noop,
      onPressMove: noop,
      onPressEnd: noop,
      onSettled: noop,
    };
    render(
      <MapView
        {...baseProps}
        camera={{ kind: "fit", key: "results:1", points: [{ lat: 43.73, lng: 7.42 }], maxZoom: 15, bottom: 534 }}
      />,
    );
    expect(mapState.fitBounds.at(-1)).toMatchObject({ padding: { top: 48, left: 48, right: 48, bottom: 534 }, maxZoom: 15 });

    mapState.containerHeight = 400;
    render(
      <MapView
        {...baseProps}
        camera={{ kind: "fit", key: "results:2", points: [{ lat: 43.73, lng: 7.42 }], maxZoom: 15, bottom: 534 }}
      />,
    );
    expect(mapState.fitBounds.at(-1)).toMatchObject({ padding: { top: 48, left: 48, right: 48, bottom: 232 }, maxZoom: 15 });
  });

  // spec/app/maps/credits.md, "Story: See the map for what I am looking at"
  it("switches vector map styles between light and dark themes while carrying camera state and keeps raster surfaces mounted across theme pack updates", () => {
    const bright = "https://tiles.openfreemap.org/styles/bright";
    const dark = "https://tiles.openfreemap.org/styles/dark";
    const baseProps = {
      label: "Map",
      surface: 1,
      pins: [{ key: "1", at: { lat: 43.73, lng: 7.42 }, label: "Harbour Cafe", chosen: true }],
      here: { lat: 43.731, lng: 7.421 },
      camera: { kind: "keep" as const },
      compass: () => false,
      onReady: noop,
      onTrouble: noop,
      onPin: noop,
      onPress: noop,
      onPressMove: noop,
      onPressEnd: noop,
      onSettled: noop,
    };
    render(<MapView {...baseProps} style={{ kind: "vector", url: bright, darkUrl: dark }} />);
    expect(mapState.maps.at(-1)?.style).toBe(bright);

    mapState.center = { lng: 7.4211, lat: 43.7312 };
    mapState.zoom = 15;
    mapState.bearing = 24;
    mapState.pitch = 10;
    act(() => {
      document.documentElement.classList.add("dark");
      document.documentElement.dataset.alphaTheme = "tokyo-night";
      window.dispatchEvent(new CustomEvent("alpha-theme-change", { detail: { themeId: "tokyo-night", isDark: true } }));
    });
    expect(mapState.maps.at(-1)).toMatchObject({ style: dark, center: [7.4211, 43.7312], zoom: 15, bearing: 24, pitch: 10 });
    expect(mapState.markers.filter((marker) => !marker.removed).map((marker) => marker.element.getAttribute("aria-label"))).toEqual([
      "Harbour Cafe",
      "Your location",
    ]);

    act(() => {
      document.documentElement.classList.remove("dark");
      document.documentElement.classList.add("light");
      delete document.documentElement.dataset.alphaTheme;
      window.dispatchEvent(new CustomEvent("alpha-theme-change", { detail: { themeId: null, isDark: false } }));
    });
    expect(mapState.maps.at(-1)?.style).toBe(bright);

    const beforeRaster = mapState.maps.length;
    const rasterStyle = {
      kind: "raster" as const,
      tileSize: 256 as const,
      minZoom: 0,
      maxZoom: 20,
      coarseMaxZoom: 19,
      coarsestMaxZoom: 18,
      tile: () => Promise.resolve(new Uint8Array()),
    };
    render(<MapView {...baseProps} surface={2} style={rasterStyle} />);
    expect(mapState.maps.length).toBe(beforeRaster + 1);
    const rasterCanvasHost = screen.getByRole("application", { name: "Map" });
    expect(rasterCanvasHost.getAttribute("data-map-theme")).toBe("light");
    expect(rasterCanvasHost.getAttribute("data-map-raster-dark")).toBeNull();
    expect(rasterCanvasHost.className).not.toContain("invert(1)");
    const paintBefore = mapState.paint.length;
    act(() => {
      document.documentElement.classList.remove("light");
      document.documentElement.classList.add("dark");
      document.documentElement.dataset.alphaTheme = "gruvbox";
      window.dispatchEvent(new CustomEvent("alpha-theme-change", { detail: { themeId: "gruvbox", isDark: true } }));
    });
    expect(mapState.maps.length).toBe(beforeRaster + 1);
    expect(rasterCanvasHost.getAttribute("data-map-theme")).toBe("dark");
    expect(rasterCanvasHost.getAttribute("data-map-raster-dark")).toBe("true");
    expect(rasterCanvasHost.className).toContain("[&_.maplibregl-canvas]:[filter:invert(1)_hue-rotate(180deg)_brightness(0.95)_contrast(0.9)]");
    expect(mapState.paint.slice(paintBefore).map((entry) => entry.layer)).toContain("land");
    expect(mapState.paint.slice(paintBefore).map((entry) => entry.layer)).toContain("route-line");
    const hexOf = (r: number, g: number, b: number) =>
      `#${[r, g, b].map((c) => c.toString(16).padStart(2, "0")).join("")}`;
    expect(invertHexColor(hexOf(24, 24, 27))).toBe(hexOf(228, 228, 231));
    expect(invertHexColor(hexOf(250, 250, 250))).toBe(hexOf(5, 5, 5));
    expect(invertHexColor(hexOf(59, 130, 246))).toBe(hexOf(9, 80, 196));
    expect(invertHexColor("transparent")).toBe("transparent");
  });

  // spec/app/maps/credits.md, "The camera goes to what the owner picked, on every map"
  it("mounts directly at a known centre camera without an opening world jump and reacts to colorScheme style mutations", async () => {
    const bright = "https://tiles.openfreemap.org/styles/bright";
    const dark = "https://tiles.openfreemap.org/styles/dark";
    document.documentElement.classList.remove("dark", "light");
    document.documentElement.style.colorScheme = "";
    const easeBefore = mapState.easeTo.length;
    render(
      <MapView
        label="Map"
        surface={3}
        style={{ kind: "vector", url: bright, darkUrl: dark }}
        opening={{ at: { lat: 45, lng: -98 }, zoom: 2 }}
        pins={[]}
        camera={{ kind: "centre", key: "here:1", at: { lat: 37.908, lng: -121.601 }, zoom: 14 }}
        compass={() => false}
        onReady={noop}
        onTrouble={noop}
        onPin={noop}
        onPress={noop}
        onPressMove={noop}
        onPressEnd={noop}
        onSettled={noop}
      />,
    );
    expect(mapState.maps.at(-1)).toMatchObject({ style: bright, center: [-121.601, 37.908], zoom: 14 });
    expect(mapState.easeTo.length).toBe(easeBefore);

    await act(async () => {
      document.documentElement.style.colorScheme = "dark";
      await Promise.resolve();
    });
    expect(mapState.maps.at(-1)?.style).toBe(dark);
    await act(async () => {
      document.documentElement.style.colorScheme = "";
      await Promise.resolve();
    });
  });

  // spec/app/shell/layers.md, "Story: Keep a sheet or a dialog above the phone"
  it("keeps dropdown MenuContent clean without embedding LayerCompanionContext", () => {
    const attach = vi.fn();
    render(
      <LayerCompanionContext value={{ attach, escape: vi.fn() }}>
        <Menu open>
          <MenuTrigger asChild><button type="button" aria-label="Options">Options</button></MenuTrigger>
          <MenuContent>
            <MenuItem>Select</MenuItem>
            <MenuItem>New folder</MenuItem>
          </MenuContent>
        </Menu>
      </LayerCompanionContext>,
    );
    const menu = document.querySelector<HTMLElement>('[role="menu"]');
    expect(menu).not.toBeNull();
    expect(document.querySelector("[data-alpha-menu-dialog]")).toBeNull();
    expect(document.querySelector("[data-alpha-menu-dock]")).toBeNull();
    expect(attach).not.toHaveBeenCalled();
  });

  // spec/app/shell/layers.md, "Story: Keep a sheet or a dialog above the phone"
  it("clamps SheetContent to the viewport height and safe top inset with a single header close button", () => {
    const onOpenChange = vi.fn();
    render(
      <Sheet open onOpenChange={onOpenChange}>
        <SheetContent title="Example sheet" closeLabel="Close Example sheet" actions={<button type="button">Save</button>}>
          <p>Body</p>
        </SheetContent>
      </Sheet>,
    );
    const dialog = document.querySelector<HTMLElement>('[role="dialog"]');
    expect(dialog).not.toBeNull();
    expect(dialog?.className).toContain("max-h-[min(85dvh,calc(var(--alpha-viewport-height,100dvh)_-_var(--alpha-safe-top,0px)_-_--spacing(35)))]");
    expect(dialog?.className).toContain(aboveDockFootPadding);
    const actionsRow = dialog?.querySelector<HTMLButtonElement>("button:not([aria-label])")?.parentElement;
    expect(actionsRow?.className).toContain("border-t");
    const closeButtons = dialog?.querySelectorAll<HTMLButtonElement>('button[aria-label="Close Example sheet"]');
    expect(closeButtons?.length).toBe(1);
    act(() => { closeButtons?.[0]?.click(); });
    expect(onOpenChange).toHaveBeenCalledWith(false);
  });

  // spec/app/calendar/editor.md, "Story: Write an event"; spec/app/shell/keyboard.md, "Ask Alpha's footprint is what it covers now and its bar alone, which is never more; while nothing of Ask Alpha shows, the last footprint stays"
  it("reserves Ask Alpha's resting dock footprint below CalendarFormPage's scroller without covering Ask Alpha and adds scroll padding to CalendarDayChips", () => {
    const container = render(
      <CalendarFormPage onBack={noop}>
        <CalendarDayChips days={[
          { key: 1, top: "Today", date: 2, label: "Today", chosen: true, onPick: noop },
          { key: 2, top: "Thu", date: 3, label: "Tomorrow", chosen: false, onPick: noop },
        ]} />
      </CalendarFormPage>,
    );
    const pageEl = container.querySelector<HTMLElement>('[data-alpha-subview="calendar-form"]');
    const region = container.querySelector<HTMLElement>('[role="region"][aria-label="Event details"]');
    const dayStrip = container.querySelector<HTMLElement>('[aria-label="Today 2"]')?.parentElement;
    expect(pageEl?.hasAttribute("data-alpha-covers-assistant")).toBe(false);
    expect(region?.parentElement?.className).toContain(dockReserve);
    expect(region?.className).toContain(aboveDockFootPadding);
    expect(dayStrip?.className).toContain("scroll-px-5");
  });

  // spec/app/assistant/search.md, "Story: Search my conversations"; spec/app/shell/layers.md, "Story: Keep a sheet or a dialog above the phone"
  it("closes AssistantSearchSheet from its single header close button", () => {
    const onOpenChange = vi.fn();
    render(<AssistantSearchSheet open onOpenChange={onOpenChange} search={{ words: "", hits: [], onWordsChange: vi.fn() }} />);
    const header = document.querySelector<HTMLElement>('[role="dialog"]')?.firstElementChild;
    const closeButtons = header?.querySelectorAll<HTMLButtonElement>('button[aria-label="Close search"]');
    expect(closeButtons?.length).toBe(1);
    act(() => { closeButtons?.[0]?.click(); });
    expect(onOpenChange).toHaveBeenCalledWith(false);
  });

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

  // spec/app/telegram/index.md, "Story: Use my Telegram account on my phone"
  it("renders richBody, afterBody, and belowBubble slots in MessageItem without triggering message actions on interactive children", () => {
    const onReply = vi.fn();
    const onInlineAction = vi.fn();
    const host = render(
      <MessageItem
        layout="bubble"
        sender="Alpha Bot"
        time="14:30"
        body="Plain fallback"
        richBody={<strong>Rich body content</strong>}
        afterBody={<a href="https://docs.alpha.test" target="_blank" rel="noopener noreferrer">Preview Card</a>}
        belowBubble={<button type="button" onClick={onInlineAction}>Inline Button</button>}
        onReply={onReply}
      />,
    );

    expect(host.querySelector("strong")?.textContent).toBe("Rich body content");
    expect(host.querySelector("a")?.getAttribute("href")).toBe("https://docs.alpha.test");
    const inlineBtn = [...host.querySelectorAll("button")].find((one) => one.textContent === "Inline Button")!;
    act(() => {
      inlineBtn.click();
    });
    expect(onInlineAction).toHaveBeenCalledTimes(1);
    expect(host.querySelector('[role="menu"]')).toBeNull();
  });

  // spec/app/telegram/index.md, "Story: Use my Telegram account on my phone"; spec/app/slack/index.md, "Story: See what changed in Slack while it is open"
  it("supports IME-safe Enter and Cmd/Ctrl+Enter submission in ChatComposer while keeping Shift+Enter for newlines", () => {
    const onSend = vi.fn();
    const box = render(<ChatComposer value="Hello world" placeholder="Message Ana" onValueChange={noop} onSend={onSend} />).querySelector("textarea")!;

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
    const onSend = vi.fn();
    const box = render(<ChatComposer value="   " placeholder="Message Ana" onValueChange={noop} onSend={onSend} />).querySelector("textarea")!;

    act(() => {
      box.dispatchEvent(new KeyboardEvent("keydown", { key: "Enter", bubbles: true, cancelable: true }));
      box.dispatchEvent(new KeyboardEvent("keydown", { key: "Enter", metaKey: true, bubbles: true, cancelable: true }));
    });
    expect(onSend).toHaveBeenCalledTimes(0);
  });

  // spec/app/inbox/index.md, "Story: Connect Gmail and keep to its grant"; spec/app/inbox/index.md, "Choosing a folder or a search reads its first page"
  it("hides Compose while signed out or reconnecting while keeping Search and Sign in available", () => {
    const onOpenSearch = vi.fn();
    const onStateAction = vi.fn();
    const onCompose = vi.fn();

    for (const state of ["signedOut", "leaseNeeded"] as const) {
      const container = render(
        <InboxListScreen
          folder="incoming"
          rows={[]}
          search=""
          onSearchChange={noop}
          onOpenSearch={onOpenSearch}
          state={state}
          onStateAction={onStateAction}
        />,
      );
      expect(container.querySelector('button[aria-label="Compose"]')).toBeNull();
      const searchButton = container.querySelector<HTMLButtonElement>('button[aria-label="Search email"]');
      expect(searchButton).not.toBeNull();
      expect(searchButton?.disabled).toBe(false);
      const actionButton = container.querySelector<HTMLButtonElement>(`button[data-focus-key="inbox-${state}"]`);
      expect(actionButton).not.toBeNull();
      act(() => { actionButton?.click(); });
    }
    expect(onStateAction).toHaveBeenCalledTimes(2);

    const signedIn = render(
      <InboxListScreen
        account="owner@gmail.test"
        folder="incoming"
        rows={[]}
        search=""
        onSearchChange={noop}
        onOpenSearch={onOpenSearch}
        onCompose={onCompose}
      />,
    );
    const composeButton = signedIn.querySelector<HTMLButtonElement>('button[aria-label="Compose"]');
    expect(composeButton).not.toBeNull();
    expect(composeButton?.disabled).toBe(false);
    act(() => { composeButton?.click(); });
    expect(onCompose).toHaveBeenCalledTimes(1);
  });

  // spec/app/inbox/index.md, "The owner can be signed out, have no account connected, have several to choose from, lack read access, be asked to reconnect Gmail, and a check can be asked again before the last answers"
  it("highlights the active Google account chip and renders the multi-account chooser inside main without duplicating top account chips", () => {
    const onChooseAccount = vi.fn();
    const onAddAccount = vi.fn();
    const accounts = [
      { id: "1", email: "personal@alpha.test", grant: { read: true, send: true, modify: true } },
      { id: "2", email: "work@alpha.test", grant: { read: true, send: true, modify: true } },
    ];

    const chooserHost = render(
      <InboxListScreen
        folder="incoming"
        rows={[]}
        search=""
        onSearchChange={noop}
        accounts={accounts}
        onChooseAccount={onChooseAccount}
        onAddAccount={onAddAccount}
        chooser={<InboxAccountList surface="card" accounts={accounts} onChoose={onChooseAccount} onAddAccount={onAddAccount} />}
      />,
    );
    expect(chooserHost.querySelector('[role="group"][aria-label="Mail actions"]')).toBeNull();
    const main = chooserHost.querySelector("main");
    expect(main).not.toBeNull();
    expect(main?.textContent).toContain("personal@alpha.test");
    expect(main?.textContent).toContain("Add another Google account");
    const workRow = [...(main?.querySelectorAll<HTMLButtonElement>("button") ?? [])].find((el) => el.textContent?.includes("work@alpha.test"));
    expect(workRow).toBeDefined();
    act(() => { workRow?.click(); });
    expect(onChooseAccount).toHaveBeenCalledWith("2");

    const activeHost = render(
      <InboxListScreen
        account="work@alpha.test"
        folder="incoming"
        rows={[]}
        search=""
        onSearchChange={noop}
        accounts={accounts}
        onChooseAccount={onChooseAccount}
        onAddAccount={onAddAccount}
      />,
    );
    const personalChip = activeHost.querySelector<HTMLButtonElement>('button[aria-label="personal@alpha.test"]');
    const workChip = activeHost.querySelector<HTMLButtonElement>('button[aria-label="work@alpha.test"]');
    expect(personalChip?.getAttribute("aria-pressed")).toBe("false");
    expect(workChip?.getAttribute("aria-pressed")).toBe("true");
    expect(workChip?.className).toContain("aria-pressed:bg-foreground");
    expect(workChip?.className).toContain("aria-pressed:text-background");
  });

  // spec/app/telegram/index.md, "Story: Use my Telegram account on my phone"; spec/app/slack/index.md, "Story: See what changed in Slack while it is open"
  it("uses ChevronLeft for the AuthStepFrame back button", () => {
    const onBack = vi.fn();
    const container = render(<AuthStepFrame platform="Slack" title="Connect Slack" onBack={onBack} />);
    const back = container.querySelector<HTMLButtonElement>('button[aria-label="Back"]');
    expect(back).not.toBeNull();
    expect(back?.querySelector("svg")?.classList.contains("lucide-chevron-left")).toBe(true);
    expect(back?.querySelector("svg")?.classList.contains("lucide-arrow-left")).toBe(false);
    act(() => { back?.click(); });
    expect(onBack).toHaveBeenCalledTimes(1);
  });

  // spec/app/slack/index.md, "Story: See what changed in Slack while it is open"; spec/app/telegram/index.md, "Story: Use my Telegram account on my phone"
  it("strips parenthetical suffixes and leading symbols in Avatar initials while preserving single-symbol fallbacks and rounded shape", () => {
    const container = render(
      <>
        <Avatar name="nubs (you)" />
        <Avatar name="Ana Lima (Admin)" shape="rounded" />
        <Avatar name="#general" />
        <Avatar name="#" />
      </>,
    );
    const avatars = [...container.querySelectorAll<HTMLElement>('[role="img"]')];
    expect(avatars.map((el) => el.textContent)).toEqual(["N", "AL", "G", "#"]);
    expect(avatars[1]?.className).toContain("rounded-md");
  });

  // spec/app/slack/index.md, "Story: See what changed in Slack while it is open"; spec/app/telegram/index.md, "Story: Use my Telegram account on my phone"
  it("formats smart list timestamps and date divider pills across today, yesterday, week, year, and prior years", () => {
    const now = new Date(2026, 11, 3, 14, 30, 0).getTime();
    const today = new Date(2026, 11, 3, 9, 15, 0).getTime();
    const yesterday = new Date(2026, 11, 2, 18, 0, 0).getTime();
    const olderThisYear = new Date(2026, 9, 5, 11, 0, 0).getTime();
    const lastYear = new Date(2025, 10, 14, 11, 0, 0).getTime();

    expect(formatDateDivider(today, now)).toBe("Today");
    expect(formatDateDivider(yesterday, now)).toBe("Yesterday");
    expect(formatDateDivider(olderThisYear, now)).toContain("Oct");
    expect(formatDateDivider(lastYear, now)).toContain("2025");

    expect(formatListTime(today, now)).toMatch(/\d{1,2}:\d{2}/);
    expect(formatListTime(yesterday, now)).not.toMatch(/\d{1,2}:\d{2}/);
    expect(formatListTime(olderThisYear, now)).toContain("Oct");
    expect(formatListTime(lastYear, now)).toContain("25");
  });

  // spec/app/slack/index.md, "Story: See what changed in Slack while it is open"; spec/app/telegram/index.md, "Story: Use my Telegram account on my phone"
  it("renders compact channel rows without visual double hash, date divider pills, zero avatar gutter when showAvatar is false, and floating-dock ChatComposer mark", () => {
    const onReact = vi.fn();
    const onReply = vi.fn();
    const onCopy = vi.fn();
    const onForward = vi.fn();
    const onPin = vi.fn();
    const onAttach = vi.fn();
    const rowHost = render(<ConversationRow title="#design" kind="channel-public" density="compact" unreadCount={2} />);
    const rowBtn = rowHost.querySelector("button")!;
    expect(rowBtn.querySelector(".sr-only")?.textContent).toBe("#design");
    expect(rowBtn.querySelector(".sr-only")?.nextElementSibling?.textContent).toBe("design");
    expect(rowBtn.className).toContain("min-h-12");

    const timelineHost = render(
      <ChatTimeline
        layout="bubble"
        actionPresentation="sheet"
        replyLabel="Reply in thread"
        messages={[
          {
            id: 1,
            sender: "Alex",
            own: false,
            showAvatar: false,
            showSender: false,
            dateLabel: "Yesterday",
            time: "18:00",
            body: "Old message",
            edited: false,
            pinned: true,
            reactions: [{ emoji: "👍", count: 1, reacted: false }],
            canReply: true,
            canCopy: true,
            canForward: true,
            canPin: true,
            canReact: true,
            canEdit: false,
            canRemove: false,
          },
          {
            id: 2,
            sender: "You",
            own: true,
            dateLabel: "Today",
            time: "09:15",
            status: "sent",
            body: "Fresh reply",
            edited: false,
            reactions: [],
            canReply: true,
            canCopy: true,
            canForward: true,
            canPin: true,
            canReact: true,
            canEdit: true,
            canRemove: true,
          },
        ]}
        onReply={onReply}
        onCopy={onCopy}
        onForward={onForward}
        onPin={onPin}
        onReact={onReact}
        onEdit={noop}
        onDelete={noop}
      />,
    );
    const separators = [...timelineHost.querySelectorAll('[role="separator"]')];
    expect(separators.map((el) => el.textContent)).toEqual(["Yesterday", "Today"]);
    const firstArticle = timelineHost.querySelector('[data-message-id="1"]')!;
    expect(firstArticle.querySelector('[role="img"][aria-label="Alex"]')).toBeNull();
    expect(firstArticle.querySelector('[role="img"][aria-label="Pinned"]')).not.toBeNull();
    expect(firstArticle.querySelector('button[aria-label="Add reaction"]')).not.toBeNull();
    act(() => { firstArticle.querySelector<HTMLElement>('[data-alpha-bubble="incoming"]')!.click(); });
    const menuItems = [...document.querySelectorAll<HTMLElement>('[role="menuitem"]')];
    expect(menuItems.some((el) => el.textContent === "Reply in thread")).toBe(true);
    expect(menuItems.some((el) => el.textContent === "Forward")).toBe(true);
    expect(menuItems.some((el) => el.textContent === "Unpin")).toBe(true);
    const copyItem = menuItems.find((el) => el.textContent === "Copy");
    expect(copyItem).toBeDefined();
    act(() => { copyItem!.click(); });
    expect(onCopy).toHaveBeenCalledWith(1);
    act(() => { firstArticle.querySelector<HTMLElement>('[data-alpha-bubble="incoming"]')!.click(); });
    const forwardItem = [...document.querySelectorAll<HTMLElement>('[role="menuitem"]')].find((el) => el.textContent === "Forward");
    act(() => { forwardItem!.click(); });
    expect(onForward).toHaveBeenCalledWith(1);
    act(() => { firstArticle.querySelector<HTMLElement>('[data-alpha-bubble="incoming"]')!.click(); });
    const unpinItem = [...document.querySelectorAll<HTMLElement>('[role="menuitem"]')].find((el) => el.textContent === "Unpin");
    act(() => { unpinItem!.click(); });
    expect(onPin).toHaveBeenCalledWith(1, true);
    const ownBubble = timelineHost.querySelector('[data-message-id="2"] [data-alpha-bubble="own"]')!;
    expect(ownBubble.className).toContain("bg-primary");
    expect(ownBubble.className).toContain("text-primary-foreground");

    const composerHost = render(
      <ChatComposer floatingDock value="" placeholder="Message" onValueChange={noop} onSwapTarget={noop} onAttach={onAttach} attachLabel="Attach media" />,
    );
    expect(document.documentElement.hasAttribute("data-alpha-covers-dock")).toBe(true);
    const attachBtn = composerHost.querySelector<HTMLButtonElement>('button[aria-label="Attach media"]');
    expect(attachBtn).not.toBeNull();
    act(() => { attachBtn!.click(); });
    expect(onAttach).toHaveBeenCalledTimes(1);
    render(<div />);
    expect(document.documentElement.hasAttribute("data-alpha-covers-dock")).toBe(false);
  });

  // spec/app/assistant/chats.md, "The list of conversations is read whenever it is shown"; spec/app/messages/composer.md, "Story: Let Alpha suggest a draft"
  it("renders compact Chat actions popover for Ask Alpha and AttachMediaSheet for Messages and Slack", () => {
    const onAttach = vi.fn();
    const onTakePhoto = vi.fn();
    const onSearch = vi.fn();
    const askHost = render(<AssistantChatActions placement="sheet" onAttach={onAttach} onTakePhoto={onTakePhoto} onSearch={onSearch} />);
    const askTrigger = askHost.querySelector<HTMLButtonElement>('button[aria-label="Chat actions"]')!;
    act(() => {
      askTrigger.dispatchEvent(new KeyboardEvent("keydown", { key: "Enter", bubbles: true }));
    });
    expect(document.querySelector('[data-alpha-attach-sheet="assistant"]')).toBeNull();
    expect(document.querySelector('[role="menu"][aria-label="Chat actions"]')).not.toBeNull();
    const askItems = [...document.querySelectorAll<HTMLElement>('[role="menuitem"]')];
    expect(askItems.map((el) => el.textContent)).toEqual(["Attach media", "Take photo", "Search chat"]);
    act(() => { askItems[1].click(); });
    expect(onTakePhoto).toHaveBeenCalledTimes(1);
    expect(document.querySelector('[role="menu"][aria-label="Chat actions"]')).toBeNull();
    act(() => {
      askTrigger.dispatchEvent(new KeyboardEvent("keydown", { key: "Enter", bubbles: true }));
    });
    const reopenItems = [...document.querySelectorAll<HTMLElement>('[role="menuitem"]')];
    act(() => { reopenItems[0].click(); });
    expect(onAttach).toHaveBeenCalledTimes(1);
    expect(document.querySelector('[role="menu"][aria-label="Chat actions"]')).toBeNull();

    const noPhotoHost = render(<AssistantChatActions placement="sheet" onAttach={onAttach} onSearch={onSearch} />);
    const noPhotoTrigger = noPhotoHost.querySelector<HTMLButtonElement>('button[aria-label="Chat actions"]')!;
    act(() => {
      noPhotoTrigger.dispatchEvent(new KeyboardEvent("keydown", { key: "Enter", bubbles: true }));
    });
    expect([...document.querySelectorAll<HTMLElement>('[role="menuitem"]')].map((el) => el.textContent)).toEqual(["Attach media", "Search chat"]);
    act(() => { document.dispatchEvent(new KeyboardEvent("keydown", { key: "Escape", bubbles: true })); });

    const onCamera = vi.fn();
    const onFiles = vi.fn();
    const msgHost = render(<MessageAttachmentsMenu media={{ camera: onCamera, files: onFiles }} />);
    const msgTrigger = msgHost.querySelector<HTMLButtonElement>('button[aria-label="Message attachments"]')!;
    act(() => { msgTrigger.click(); });
    expect(document.querySelector('[data-alpha-attach-sheet="messages"]')).not.toBeNull();
    const msgItems = [...document.querySelectorAll<HTMLElement>('[role="menuitem"]')];
    expect(msgItems.map((el) => el.textContent)).toEqual(["Add media", "Camera"]);
    act(() => { msgItems[0].click(); });
    expect(onFiles).toHaveBeenCalledTimes(1);
    const emptyMsgHost = render(<MessageAttachmentsMenu />);
    expect(emptyMsgHost.querySelector('button[aria-label="Message attachments"]')).toBeNull();

    const onComposerAttach = vi.fn();
    const composerHost = render(
      <ChatComposer floatingDock value="" placeholder="Message" onValueChange={noop} onSwapTarget={noop} onAttach={onComposerAttach} attachLabel="Attach media" />,
    );
    const attachButton = composerHost.querySelector<HTMLButtonElement>('button[aria-label="Attach media"]')!;
    expect(attachButton).not.toBeNull();
    act(() => { attachButton.click(); });
    expect(onComposerAttach).toHaveBeenCalledTimes(1);

    const onSubmit = vi.fn();
    render(
      <AttachMediaSheet
        open
        onOpenChange={noop}
        title="Send to #design"
        tiles={[]}
        staged={{
          fileName: "spec.pdf",
          detail: "2.1 MB · application/pdf",
          icon: <Bell aria-hidden />,
          caption: "Draft",
          onCaptionChange: noop,
          onClear: noop,
          submitLabel: "Send file",
          onSubmit,
        }}
      />,
    );
    const submitBtn = [...document.querySelectorAll<HTMLButtonElement>("button")].find((btn) => btn.textContent === "Send file");
    expect(submitBtn).toBeDefined();
    act(() => { submitBtn!.click(); });
    expect(onSubmit).toHaveBeenCalledTimes(1);
  });

  // spec/app/telegram/index.md, "Story: Use my Telegram account on my phone"
  it("supports edge-to-edge Telegram chat list rows and broadcast channel cards with photo-only media and keyboard/tap action sheets", () => {
    const onSelect = vi.fn();
    const onForward = vi.fn();
    const onReact = vi.fn();
    const listHost = render(
      <ChatList
        aria-label="Telegram chats"
        dividers
        edgeToEdge
        avatarSize="large"
        entries={[
          { id: "chat:1", title: "Design Systems", kind: "group", muted: true, time: "Thu", preview: "Tightened gutters" },
        ]}
        onSelect={onSelect}
      />,
    );
    const listBtn = listHost.querySelector<HTMLButtonElement>("button");
    expect(listBtn).not.toBeNull();
    expect(listBtn!.querySelector('[role="img"][aria-label="Design Systems"]')).not.toBeNull();
    expect(listBtn!.querySelector('[role="img"][aria-label="Muted"]')).not.toBeNull();
    expect(listBtn!.textContent).toContain("Design Systems");
    expect(listBtn!.textContent).toContain("Tightened gutters");
    act(() => { listBtn!.click(); });
    expect(onSelect).toHaveBeenCalledWith("chat:1");

    const channelHost = render(
      <ChatTimeline
        layout="channel"
        actionPresentation="sheet"
        messages={[
          {
            id: 42,
            sender: "Alpha Releases",
            own: false,
            showAvatar: true,
            showSender: true,
            time: "02:25 PM",
            body: "",
            mediaBleed: true,
            media: <button type="button" aria-label="Open Photo"><img alt="Photo" src="data:image/jpeg;base64,AA==" /></button>,
            edited: false,
            reactions: [],
            canReply: false,
            canCopy: false,
            canForward: true,
            canPin: false,
            canReact: true,
            canEdit: false,
            canRemove: false,
          },
        ]}
        onReply={noop}
        onForward={onForward}
        onReact={onReact}
        onEdit={noop}
        onDelete={noop}
      />,
    );
    const article = channelHost.querySelector<HTMLElement>('[data-message-id="42"]');
    expect(article).not.toBeNull();
    expect(article!.querySelector('[role="img"][aria-label="Alpha Releases"]')).toBeNull();
    expect(article!.querySelector('button[aria-label="Open Photo"]')).not.toBeNull();
    expect(article!.textContent).toContain("02:25 PM");

    const trigger = article!.querySelector<HTMLButtonElement>('button[aria-label="Message actions"]');
    expect(trigger).not.toBeNull();
    expect(trigger!.getAttribute("aria-haspopup")).toBe("dialog");
    expect(trigger!.getAttribute("aria-expanded")).toBe("false");
    act(() => {
      trigger!.dispatchEvent(new KeyboardEvent("keydown", { key: "Enter", bubbles: true, cancelable: true }));
    });
    expect(trigger!.getAttribute("aria-expanded")).toBe("true");
    const fireReaction = document.querySelector<HTMLButtonElement>('[role="menuitem"][aria-label="React with Fire"]');
    expect(fireReaction).not.toBeNull();
    act(() => { fireReaction!.click(); });
    expect(onReact).toHaveBeenCalledWith(42, "\u{1F525}", true);

    const card = article!.querySelector<HTMLElement>('[data-alpha-bubble="incoming"]');
    expect(card).not.toBeNull();
    act(() => { card!.click(); });
    const forwardItem = [...document.querySelectorAll<HTMLElement>('[role="menuitem"]')].find((el) => el.textContent === "Forward");
    expect(forwardItem).toBeDefined();
    act(() => { forwardItem!.click(); });
    expect(onForward).toHaveBeenCalledWith(42);
  });

  it("SearchField invokes onClear instead of refocusing when provided, and preserves default clear otherwise", () => {
    const onValueChange = vi.fn();
    const onClear = vi.fn();
    const container = render(
      <SearchField
        aria-label="Search conversations"
        value=""
        keepClear
        clearLabel="Close search"
        onValueChange={onValueChange}
        onClear={onClear}
      />,
    );
    const closeBtn = container.querySelector<HTMLButtonElement>('button[aria-label="Close search"]');
    expect(closeBtn).not.toBeNull();
    act(() => { closeBtn!.click(); });
    expect(onClear).toHaveBeenCalledTimes(1);
    expect(onValueChange).not.toHaveBeenCalled();

    const defaultChange = vi.fn();
    const fallback = render(
      <SearchField
        aria-label="Search messages"
        value="Maya"
        clearLabel="Clear search"
        onValueChange={defaultChange}
      />,
    );
    const clearBtn = fallback.querySelector<HTMLButtonElement>('button[aria-label="Clear search"]');
    expect(clearBtn).not.toBeNull();
    act(() => { clearBtn!.click(); });
    expect(defaultChange).toHaveBeenCalledWith("");
  });
});
