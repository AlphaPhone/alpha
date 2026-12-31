import { type ComponentProps, type ReactNode, type RefCallback, useCallback } from "react";
import { cn } from "../../lib/cn.ts";
import { pageMark } from "../../lib/pageMark.ts";
import { Alert } from "../Alert.tsx";
import { AssistantChatHeader, type AssistantChatHeaderProps } from "./AssistantChatHeader.tsx";
import { AssistantComposer, type AssistantComposerProps } from "./AssistantComposer.tsx";
import { type AssistantBarDrag, useAssistantBarDrag } from "./assistant-pull.ts";

export type AssistantConversationProps = Omit<ComponentProps<"section">, "children" | "ref"> & {
  /** Given the section while it is drawn. */
  ref?: RefCallback<HTMLElement>;
  /** The top of the sheet: handle, name, context and the ways to find or start a conversation. */
  header: AssistantChatHeaderProps;
  /** An action for the open context directly below the chat header. */
  contextAction?: ReactNode;
  /** Which files could not be attached or saved with the message. */
  attachmentNotice?: string;
  /** The messages and the turn's state: an `AssistantTranscript` that fills the room above the composer and is visible while the sheet is open. */
  transcript: ReactNode;
  /** The dictation recorder within the open conversation. */
  voicePanel?: ReactNode;
  /** The composer at the foot; its variant follows the detent unless given, as a sheet pulled up from the bar keeps the bar under it. */
  composer: AssistantComposerProps;
  /** How far Ask Alpha is raised: resting on its bar, open as a half-screen sheet, or filling the screen. */
  detent?: "bar" | "sheet" | "full";
  /** Dismisses the open half-sheet when tapping the dimmed backdrop scrim; when omitted, no internal scrim is drawn. */
  onDismiss?: () => void;
  /** A drag anywhere on the resting bar moves Ask Alpha as a drag of its handle does, the sheet following the finger as it rises; left out where it may not be dragged. */
  barDrag?: AssistantBarDrag;
  /**
   * The bar, or the pill, Ask Alpha will rest on, drawn under a sheet that is being pulled down onto it or shrinking onto
   * it after a tap. It takes no input, and its field shows no words, neither a placeholder nor a draft, because the active
   * field stays in the sheet over it.
   */
  underlay?: "bar" | "pill";
};

const scrimClass = "fixed inset-0 z-assistant-sheet bg-foreground/15 transition-opacity duration-fast ease-standard motion-safe:animate-fade motion-reduce:transition-none dark:bg-background/50";
const noop = () => undefined;
const detentDrawn = pageMark("alpha-detent-drawn");

/** The section's ref: it marks the page while the sheet is drawn, for `aboveDock`, and hands the section to the caller's ref. */
function useDrawnRef(ref: RefCallback<HTMLElement> | undefined) {
  return useCallback((node: HTMLElement | null) => {
    const unmark = detentDrawn(node);
    const forget = ref?.(node);
    return () => {
      unmark?.();
      if (forget) forget();
      else ref?.(null);
    };
  }, [ref]);
}

/** While the sheet slides, its header rides the edge over the conversation laid out where it will rest, covering what lies under and above it with the sheet's own color. */
const ridingHeader = "in-data-alpha-sliding:relative in-data-alpha-sliding:z-10 in-data-alpha-sliding:bg-popover in-data-alpha-sliding:before:absolute in-data-alpha-sliding:before:inset-x-0 in-data-alpha-sliding:before:bottom-full in-data-alpha-sliding:before:h-dvh in-data-alpha-sliding:before:bg-popover";

/**
 * Ask Alpha as a resting bar, a half-screen sheet or the full screen: the handle, header, messages and composer.
 * Keeping the composer mounted in one slot across detents preserves focus and the native keyboard session on tap.
 * @model spec/app/assistant/index.md
 */
export function AssistantConversation({ header, contextAction, attachmentNotice, transcript, voicePanel, composer, detent = "sheet", onDismiss, barDrag, underlay, className, ref, ...props }: AssistantConversationProps) {
  const resting = detent === "bar";
  const sheet = detent === "sheet";
  const full = detent === "full";
  const dragging = useAssistantBarDrag(barDrag ?? {});
  const sectionRef = useDrawnRef(ref);
  const panel = resting ? undefined : voicePanel;
  return (
    <>
      {underlay ? (
        <div inert aria-hidden data-alpha-underlay="" className="pointer-events-none fixed inset-x-0 bottom-0 z-dock mx-auto max-w-md">
          <AssistantComposer {...composer} value="" placeholder="" fieldRef={undefined} fieldPull={undefined} onFocusField={undefined} voice={undefined} opener={undefined} variant="bar" onOpen={noop} onType={underlay === "pill" ? noop : undefined} />
        </div>
      ) : null}
      {sheet && onDismiss ? (
        <button type="button" aria-hidden tabIndex={-1} data-alpha-assistant-scrim="" onClick={onDismiss} className={cn(scrimClass, "cursor-default")} />
      ) : null}
      <section
        ref={sectionRef}
        aria-label="Ask Alpha"
        data-host-chrome=""
        data-alpha-detent={detent}
        className={cn(
          "relative flex flex-col text-foreground",
          resting ? "z-dock in-data-[alpha-covers-dock]:not-in-data-[alpha-menu-over-chat]:invisible in-data-[alpha-field-keyboard]:not-in-data-[alpha-assistant-in-layer]:not-data-[alpha-typing]:invisible" : "z-assistant-sheet overflow-hidden contain-content bg-popover text-popover-foreground",
          resting && "in-data-[alpha-covered]:data-[alpha-typing]:bg-linear-to-b in-data-[alpha-covered]:data-[alpha-typing]:from-transparent in-data-[alpha-covered]:data-[alpha-typing]:to-background in-data-[alpha-covered]:data-[alpha-typing]:to-70%",
          full
            ? "h-full rounded-none pt-[calc(var(--alpha-safe-top)+--spacing(1))] in-data-[alpha-native]:pt-[calc(var(--alpha-safe-top)+--spacing(4))]"
            : resting ? null : cn("rounded-t-chat border-t border-border/60 pt-2 shadow-sheet dark:border-border", props.style?.height ? "max-h-full" : "min-h-[38dvh] max-h-[60dvh] in-data-[alpha-covered]:min-h-[min(var(--alpha-viewport-height,100dvh),max(20rem,calc(var(--alpha-viewport-height,100dvh)*0.58)))] in-data-[alpha-covered]:max-h-[calc(var(--alpha-viewport-height,100dvh)*0.85)]"),
          sheet && !props.style?.height && "in-data-[alpha-menu-shield]:min-h-0! in-data-[alpha-menu-shield]:h-[max(13rem,45%)]",
          className,
        )}
        {...(barDrag ? { ...dragging, onPointerDownCapture: resting ? dragging.onPointerDownCapture : undefined } : {})}
        {...props}
      >
        <div hidden={resting} className={cn("min-h-0 flex-1 basis-auto flex-col", resting ? "hidden" : "flex", panel ? "overflow-y-auto" : "overflow-hidden")}>
          <AssistantChatHeader {...header} className={cn(ridingHeader, header.className)} expanded={header.expanded ?? full} grabber={full ? undefined : header.grabber} />
          {contextAction}
          {attachmentNotice && <Alert variant="warn" className="mx-3 shrink-0">{attachmentNotice}</Alert>}
          {panel}
          {transcript}
        </div>
        <AssistantComposer {...composer} voice={panel ? undefined : composer.voice} hidden={Boolean(panel) || composer.hidden} variant={composer.variant ?? (resting ? "bar" : "sheet")} />
      </section>
    </>
  );
}
