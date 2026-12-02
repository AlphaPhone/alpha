import { Button } from "@repo/ui";
import { Effect, type Fiber } from "effect";
import { ArrowDown } from "lucide-react";
import { type FocusEventHandler, useCallback, useRef, useState } from "react";

const BOTTOM_THRESHOLD_PX = 48;
const SCROLL_IDLE_DURATION = "100 millis";
const HIGHLIGHT_DURATION = "1800 millis";

/** Runtime capability needed to schedule cancellable Effect sleeps without browser timer globals. */
export type TimelineRuntime = {
  readonly runFork: <A, E>(effect: Effect.Effect<A, E, never>) => Fiber.Fiber<A, unknown>;
};

function reducedMotion(): boolean {
  return typeof window !== "undefined" && window.matchMedia?.("(prefers-reduced-motion: reduce)").matches === true;
}

function supportsScrollState(): boolean {
  return typeof CSS !== "undefined"
    && typeof CSS.supports === "function"
    && CSS.supports("container-type", "scroll-state")
    && !CSS.supports("container-type", "invalid");
}

function isNearBottom(scroller: HTMLElement): boolean {
  return scroller.scrollHeight - scroller.scrollTop - scroller.clientHeight <= BOTTOM_THRESHOLD_PX;
}

function waitForScrollEnd(scroller: HTMLElement, runtime: TimelineRuntime, registerFiber: (fiber: Fiber.Fiber<void, unknown> | undefined) => void): Promise<void> {
  return new Promise((resolve) => {
    let idleFiber: Fiber.Fiber<void, unknown> | undefined;
    const stopIdle = () => {
      idleFiber?.interruptUnsafe();
      idleFiber = undefined;
      registerFiber(undefined);
    };
    const finish = () => {
      stopIdle();
      scroller.removeEventListener("scrollend", finish);
      scroller.removeEventListener("scroll", onScroll);
      resolve();
    };
    const scheduleIdle = () => {
      stopIdle();
      idleFiber = runtime.runFork(Effect.andThen(Effect.sleep(SCROLL_IDLE_DURATION), Effect.sync(finish)));
      registerFiber(idleFiber);
    };
    const onScroll = () => {
      scheduleIdle();
    };
    scroller.addEventListener("scrollend", finish, { once: true });
    scroller.addEventListener("scroll", onScroll, { passive: true });
    scheduleIdle();
  });
}

function scrollIntoViewAsync(
  element: HTMLElement,
  options: ScrollIntoViewOptions,
  scroller: HTMLElement | null,
  runtime: TimelineRuntime,
  registerFiber: (fiber: Fiber.Fiber<void, unknown> | undefined) => void,
): Promise<void> {
  const result: unknown = element.scrollIntoView?.(options);
  if (result instanceof Promise) return result.then(() => undefined);
  if (scroller === null || scroller.scrollHeight <= scroller.clientHeight || options.behavior !== "smooth") return Promise.resolve();
  return waitForScrollEnd(scroller, runtime, registerFiber);
}

function scrollToBottomAsync(
  scroller: HTMLElement,
  behavior: ScrollBehavior,
  runtime: TimelineRuntime,
  registerFiber: (fiber: Fiber.Fiber<void, unknown> | undefined) => void,
): Promise<void> {
  if (typeof scroller.scrollTo === "function") {
    const result: unknown = scroller.scrollTo({ top: scroller.scrollHeight, behavior });
    if (result instanceof Promise) return result.then(() => undefined);
    if (scroller.scrollHeight <= scroller.clientHeight || behavior !== "smooth") {
      scroller.scrollTop = scroller.scrollHeight;
      return Promise.resolve();
    }
    return waitForScrollEnd(scroller, runtime, registerFiber);
  }
  scroller.scrollTop = scroller.scrollHeight;
  return Promise.resolve();
}

/**
 * Jumps to a quoted message in a scrollable timeline, waits for the programmatic scroll to settle, then highlights
 * and focuses the target without triggering a competing scroll. Superseded jumps abort cleanly via a request token.
 */
export function useReplyJump(runtime: TimelineRuntime, conversationKey: string) {
  const [seen, setSeen] = useState(conversationKey);
  const [highlightedId, setHighlightedId] = useState<number | undefined>(undefined);
  const [announcement, setAnnouncement] = useState("");
  const scrollerRef = useRef<HTMLElement | null>(null);
  const scrollTokenRef = useRef(0);
  const scrollFiberRef = useRef<Fiber.Fiber<void, unknown> | undefined>(undefined);
  const highlightFiberRef = useRef<Fiber.Fiber<void, unknown> | undefined>(undefined);

  if (seen !== conversationKey) {
    setSeen(conversationKey);
    setHighlightedId(undefined);
    setAnnouncement("");
  }

  const stopFibers = useCallback(() => {
    scrollFiberRef.current?.interruptUnsafe();
    scrollFiberRef.current = undefined;
    highlightFiberRef.current?.interruptUnsafe();
    highlightFiberRef.current = undefined;
  }, []);

  const bindJumpScroller = useCallback((element: HTMLElement | null) => {
    scrollerRef.current = element;
    if (!element) return;
    return () => {
      scrollTokenRef.current += 1;
      stopFibers();
      scrollerRef.current = null;
    };
  }, [stopFibers]);

  const jumpTo = useCallback((id: number, sender: string) => {
    const scroller = scrollerRef.current;
    const target = scroller?.querySelector<HTMLElement>(`[data-message-id="${id}"]`) ?? null;
    if (!target) return;
    const token = ++scrollTokenRef.current;
    stopFibers();
    setHighlightedId(undefined);
    const behavior: ScrollBehavior = reducedMotion() ? "auto" : "smooth";
    void scrollIntoViewAsync(target, { behavior, block: "center" }, scroller, runtime, (fiber) => { scrollFiberRef.current = fiber; }).then(() => {
      if (token !== scrollTokenRef.current || !target.isConnected) return;
      setHighlightedId(id);
      setAnnouncement(`Jumped to message from ${sender}`);
      target.focus?.({ preventScroll: true });
      highlightFiberRef.current = runtime.runFork(
        Effect.andThen(
          Effect.sleep(HIGHLIGHT_DURATION),
          Effect.sync(() => {
            highlightFiberRef.current = undefined;
            setHighlightedId((current) => (current === id ? undefined : current));
          }),
        ),
      );
    });
  }, [runtime, stopFibers]);

  return { highlightedId, announcement, jumpTo, bindJumpScroller };
}

/**
 * Keeps a messaging timeline anchored to the newest messages when opened or while near the bottom, and exposes a
 * jump-to-latest action backed by CSS scroll-state queries with an IntersectionObserver fallback for older engines.
 */
export function useChatScroll(runtime: TimelineRuntime, conversationKey: string) {
  const [seen, setSeen] = useState(conversationKey);
  const [awayFromBottom, setAwayFromBottom] = useState(false);
  const scrollerRef = useRef<HTMLElement | null>(null);
  const nearBottomRef = useRef(true);
  const scrollFiberRef = useRef<Fiber.Fiber<void, unknown> | undefined>(undefined);
  const cssScrollState = supportsScrollState();

  if (seen !== conversationKey) {
    setSeen(conversationKey);
    setAwayFromBottom(false);
  }

  const bindScroll = useCallback((element: HTMLElement | null) => {
    scrollerRef.current = element;
    if (!element) return;
    nearBottomRef.current = true;
    element.scrollTop = element.scrollHeight;
    const syncAway = () => {
      const near = isNearBottom(element);
      nearBottomRef.current = near;
      if (!cssScrollState) setAwayFromBottom(!near && element.scrollHeight > element.clientHeight);
    };
    element.addEventListener("scroll", syncAway, { passive: true });
    let resize: ResizeObserver | undefined;
    if (typeof ResizeObserver === "function") {
      resize = new ResizeObserver(() => {
        if (nearBottomRef.current) element.scrollTop = element.scrollHeight;
      });
      resize.observe(element);
      const log = element.querySelector('[role="log"]');
      if (log) resize.observe(log);
    }
    let observer: IntersectionObserver | undefined;
    const sentinel = element.querySelector("[data-alpha-scroll-sentinel]");
    if (!cssScrollState && sentinel && typeof IntersectionObserver === "function") {
      observer = new IntersectionObserver(
        (entries) => {
          const entry = entries.at(-1);
          if (!entry) return;
          const away = !entry.isIntersecting && element.scrollHeight > element.clientHeight;
          nearBottomRef.current = !away;
          setAwayFromBottom(away);
        },
        { root: element, rootMargin: `0px 0px ${BOTTOM_THRESHOLD_PX}px 0px` },
      );
      observer.observe(sentinel);
    }
    return () => {
      element.removeEventListener("scroll", syncAway);
      resize?.disconnect();
      observer?.disconnect();
      scrollFiberRef.current?.interruptUnsafe();
      scrollFiberRef.current = undefined;
      scrollerRef.current = null;
    };
  }, [cssScrollState]);

  const jumpToBottom = useCallback(() => {
    const scroller = scrollerRef.current;
    if (!scroller) return;
    scrollFiberRef.current?.interruptUnsafe();
    const behavior: ScrollBehavior = reducedMotion() ? "auto" : "smooth";
    void scrollToBottomAsync(scroller, behavior, runtime, (fiber) => { scrollFiberRef.current = fiber; }).then(() => {
      if (!scroller.isConnected) return;
      scroller.scrollTop = scroller.scrollHeight;
      nearBottomRef.current = true;
      setAwayFromBottom(false);
      scroller.focus?.({ preventScroll: true });
    });
  }, [runtime]);

  const handleJumpBlur = useCallback<FocusEventHandler<HTMLButtonElement>>((event) => {
    if (event.relatedTarget !== null) return;
    const scroller = scrollerRef.current;
    if (!scroller || !isNearBottom(scroller)) return;
    scroller.focus?.({ preventScroll: true });
  }, []);

  return { awayFromBottom, bindScroll, jumpToBottom, handleJumpBlur };
}

/** Floating sticky jump-to-latest control revealed only when the user scrolls away from the newest messages. */
export function JumpToLatestButton({ onClick, onBlur }: { onClick: () => void; onBlur: FocusEventHandler<HTMLButtonElement> }) {
  return (
    <div className="pointer-events-none sticky bottom-3 z-10 mx-auto -mt-11 flex h-11 w-full max-w-(--breakpoint-md) items-center justify-end px-1">
      <Button
        type="button"
        variant="secondary"
        size="icon"
        aria-label="Jump to latest"
        data-alpha-jump-latest=""
        className="pointer-events-auto size-11 rounded-full border border-border/80 bg-background/95 shadow-md backdrop-blur-xs"
        onClick={onClick}
        onBlur={onBlur}
      >
        <ArrowDown aria-hidden className="size-5" />
      </Button>
    </div>
  );
}
