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

function waitForScrollEnd(scroller: HTMLElement, runtime: TimelineRuntime, registerCancel: (cancel: (() => void) | undefined) => void): Promise<void> {
  return new Promise((resolve) => {
    let idleFiber: Fiber.Fiber<void, unknown> | undefined;
    let active = true;
    const stopIdle = () => {
      idleFiber?.interruptUnsafe();
      idleFiber = undefined;
    };
    const detach = () => {
      if (!active) return;
      active = false;
      stopIdle();
      scroller.removeEventListener("scrollend", finish);
      scroller.removeEventListener("scroll", onScroll);
      registerCancel(undefined);
    };
    const finish = () => {
      if (!active) return;
      detach();
      resolve();
    };
    const scheduleIdle = () => {
      if (!active) return;
      stopIdle();
      idleFiber = runtime.runFork(Effect.andThen(Effect.sleep(SCROLL_IDLE_DURATION), Effect.sync(finish)));
    };
    const onScroll = () => {
      scheduleIdle();
    };
    registerCancel(detach);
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
  registerCancel: (cancel: (() => void) | undefined) => void,
): Promise<void> {
  const result: unknown = element.scrollIntoView?.(options);
  if (result instanceof Promise) return result.then(() => undefined);
  if (scroller === null || scroller.scrollHeight <= scroller.clientHeight || options.behavior !== "smooth") return Promise.resolve();
  return waitForScrollEnd(scroller, runtime, registerCancel);
}

function scrollToBottomAsync(
  scroller: HTMLElement,
  behavior: ScrollBehavior,
  runtime: TimelineRuntime,
  registerCancel: (cancel: (() => void) | undefined) => void,
): Promise<void> {
  if (typeof scroller.scrollTo === "function") {
    const result: unknown = scroller.scrollTo({ top: scroller.scrollHeight, behavior });
    if (result instanceof Promise) return result.then(() => undefined);
    if (scroller.scrollHeight <= scroller.clientHeight || behavior !== "smooth") {
      scroller.scrollTop = scroller.scrollHeight;
      return Promise.resolve();
    }
    return waitForScrollEnd(scroller, runtime, registerCancel);
  }
  scroller.scrollTop = scroller.scrollHeight;
  return Promise.resolve();
}

/**
 * Jumps to a quoted message in a scrollable timeline, waits for the programmatic scroll to settle, then highlights
 * and focuses the target without triggering a competing scroll. Superseded jumps abort cleanly via a request token.
 * A message just loaded is jumped to at once: `useChatScroll` answers the timeline's growth by pinning it to the
 * bottom, which would cancel a smooth scroll that has not left the bottom yet.
 */
export function useReplyJump(runtime: TimelineRuntime, conversationKey: string) {
  const [seen, setSeen] = useState(conversationKey);
  const [highlightedId, setHighlightedId] = useState<number | undefined>(undefined);
  const [announcement, setAnnouncement] = useState("");
  const scrollerRef = useRef<HTMLElement | null>(null);
  const scrollTokenRef = useRef(0);
  const cancelScrollRef = useRef<(() => void) | undefined>(undefined);
  const highlightFiberRef = useRef<Fiber.Fiber<void, unknown> | undefined>(undefined);

  if (seen !== conversationKey) {
    setSeen(conversationKey);
    setHighlightedId(undefined);
    setAnnouncement("");
  }

  const stopPending = useCallback(() => {
    const cancel = cancelScrollRef.current;
    cancelScrollRef.current = undefined;
    cancel?.();
    highlightFiberRef.current?.interruptUnsafe();
    highlightFiberRef.current = undefined;
  }, []);

  const bindJumpScroller = useCallback((element: HTMLElement | null) => {
    scrollerRef.current = element;
    if (!element) return;
    return () => {
      scrollTokenRef.current += 1;
      stopPending();
      scrollerRef.current = null;
    };
  }, [stopPending]);

  const jumpTo = useCallback((id: number, sender: string, justLoaded = false) => {
    const scroller = scrollerRef.current;
    const target = scroller?.querySelector<HTMLElement>(`[data-message-id="${id}"]`) ?? null;
    if (!target) return;
    const token = ++scrollTokenRef.current;
    stopPending();
    setHighlightedId(undefined);
    const behavior: ScrollBehavior = justLoaded || reducedMotion() ? "auto" : "smooth";
    void scrollIntoViewAsync(target, { behavior, block: "center" }, scroller, runtime, (cancel) => { cancelScrollRef.current = cancel; }).then(() => {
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
  }, [runtime, stopPending]);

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
  const scrollTokenRef = useRef(0);
  const cancelScrollRef = useRef<(() => void) | undefined>(undefined);
  const cssScrollState = supportsScrollState();

  if (seen !== conversationKey) {
    setSeen(conversationKey);
    setAwayFromBottom(false);
  }

  const cancelPendingScroll = useCallback(() => {
    const cancel = cancelScrollRef.current;
    cancelScrollRef.current = undefined;
    cancel?.();
  }, []);

  const bindScroll = useCallback((element: HTMLElement | null) => {
    void conversationKey;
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
    let observedLog: Element | null = null;
    if (typeof ResizeObserver === "function") {
      resize = new ResizeObserver(() => {
        if (nearBottomRef.current) element.scrollTop = element.scrollHeight;
      });
      resize.observe(element);
    }
    let observer: IntersectionObserver | undefined;
    let observedSentinel: Element | null = null;
    if (!cssScrollState && typeof IntersectionObserver === "function") {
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
    }
    const attachTargets = () => {
      const log = element.querySelector('[role="log"]');
      if (log !== observedLog) {
        if (observedLog) resize?.unobserve(observedLog);
        observedLog = log;
        if (log) {
          resize?.observe(log);
          if (nearBottomRef.current) element.scrollTop = element.scrollHeight;
        }
      }
      const sentinel = element.querySelector("[data-alpha-scroll-sentinel]");
      if (sentinel !== observedSentinel) {
        if (observedSentinel) observer?.unobserve(observedSentinel);
        observedSentinel = sentinel;
        if (sentinel) observer?.observe(sentinel);
      }
    };
    attachTargets();
    let mutation: MutationObserver | undefined;
    if (typeof MutationObserver === "function") {
      mutation = new MutationObserver(attachTargets);
      mutation.observe(element, { childList: true, subtree: true });
    }
    return () => {
      scrollTokenRef.current += 1;
      element.removeEventListener("scroll", syncAway);
      mutation?.disconnect();
      resize?.disconnect();
      observer?.disconnect();
      cancelPendingScroll();
      scrollerRef.current = null;
    };
  }, [cancelPendingScroll, conversationKey, cssScrollState]);

  const jumpToBottom = useCallback(() => {
    const scroller = scrollerRef.current;
    if (!scroller) return;
    const token = ++scrollTokenRef.current;
    cancelPendingScroll();
    const behavior: ScrollBehavior = reducedMotion() ? "auto" : "smooth";
    void scrollToBottomAsync(scroller, behavior, runtime, (cancel) => { cancelScrollRef.current = cancel; }).then(() => {
      if (token !== scrollTokenRef.current || !scroller.isConnected) return;
      scroller.scrollTop = scroller.scrollHeight;
      nearBottomRef.current = true;
      setAwayFromBottom(false);
      scroller.focus?.({ preventScroll: true });
    });
  }, [cancelPendingScroll, runtime]);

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
