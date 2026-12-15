import { Camera, Image, Paperclip, Plus, Search } from "lucide-react";
import { type ReactNode, type RefCallback, memo, useRef, useState } from "react";
import { Button } from "../Button.tsx";
import { AttachMediaSheet, type AttachMediaSheetProps, type AttachSheetTile } from "../messaging/AttachMediaSheet.tsx";

type ChatActionsPlacement = "bar" | "sheet" | "comms";

export interface AssistantChatActionsProps {
  /** Positions the actions beside the field on the specified composer. */
  placement: ChatActionsPlacement;
  /** Identifies the current trigger for the sheet's return focus. */
  triggerId?: string;
  disabled?: boolean;
  onAttach?: () => void;
  onSearch?: () => void;
}

interface ChatActionsSheetProps {
  label: string;
  title: string;
  closeLabel: string;
  sheetDataAttr: string;
  screen?: "withheld" | undefined;
  triggerId?: string;
  disabled?: boolean;
  tiles: readonly AttachSheetTile[];
  footerHint?: ReactNode;
}

function LocalChatActionsSheet(props: ChatActionsSheetProps) {
  const [open, setOpen] = useState(false);
  return <ChatActionsSheet {...props} open={open} setOpen={setOpen} />;
}

/**
 * The + trigger and its unified Alpha bottom sheet. Opened by a touch or click, it returns focus to + without a
 * visible ring when closed by selection; opened from the keyboard, or closed by Escape, the focus ring stays visible.
 */
function ChatActionsSheet({
  label,
  title,
  closeLabel,
  sheetDataAttr,
  screen,
  thin,
  open,
  setOpen,
  triggerId,
  disabled,
  tiles,
  footerHint,
}: ChatActionsSheetProps & {
  open: boolean;
  setOpen: (next: boolean) => void;
  thin?: MessageAttachmentsMenuProps["thin"];
}) {
  const triggerRef = useRef<HTMLButtonElement>(null);
  const pointerRef = useRef(false);

  const wrap = (items: readonly AttachSheetTile[]): readonly AttachSheetTile[] =>
    items.map((item) => ({
      ...item,
      onSelect: () => {
        setOpen(false);
        item.onSelect();
      },
    }));

  return (
    <>
      <Button
        ref={thin?.trigger ? (element) => {
          triggerRef.current = element;
          return thin.trigger?.ref(element);
        } : triggerRef}
        data-alpha-thin-control={thin?.trigger?.["data-alpha-thin-control"]}
        id={triggerId}
        variant="ghost"
        size="icon"
        aria-label={label}
        aria-haspopup="menu"
        aria-expanded={open}
        disabled={disabled}
        className="hover:bg-transparent disabled:opacity-40"
        onPointerDown={() => { pointerRef.current = true; }}
        onKeyDown={(event) => {
          pointerRef.current = false;
          if (event.key === "Enter" || event.key === " ") {
            event.preventDefault();
            setOpen(true);
          }
        }}
        onClick={() => { setOpen(true); }}
      >
        <Plus aria-hidden />
      </Button>
      <AttachMediaSheet
        open={open}
        onOpenChange={setOpen}
        title={title}
        closeLabel={closeLabel}
        sheetDataAttr={sheetDataAttr}
        screen={screen}
        thinClose={thin?.close}
        menuRole
        menuLabel={label}
        tiles={wrap(tiles)}
        footerHint={footerHint}
        onEscapeKeyDown={() => { pointerRef.current = false; }}
        onCloseAutoFocus={(event) => {
          event.preventDefault();
          triggerRef.current?.focus(pointerRef.current ? { preventScroll: true, focusVisible: false } : { preventScroll: true });
        }}
      />
    </>
  );
}

/** The available Ask Alpha actions beside a composer, as v119 offered them (45f6bed30 template.html:59-67): Attach media and Search chat. */
export function AssistantChatActions({ triggerId, disabled, onAttach, onSearch }: AssistantChatActionsProps) {
  const tiles: AttachSheetTile[] = [
    ...(onAttach ? [{ id: "attach", label: "Attach media", icon: <Paperclip aria-hidden className="size-5 text-primary" />, onSelect: onAttach }] : []),
    ...(onSearch ? [{ id: "search", label: "Search chat", icon: <Search aria-hidden className="size-5 text-primary" />, onSelect: onSearch }] : []),
  ];
  return (
    <LocalChatActionsSheet
      label="Chat actions"
      title="Ask Alpha"
      closeLabel="Close chat actions"
      sheetDataAttr="assistant"
      screen="withheld"
      triggerId={triggerId}
      disabled={disabled || tiles.length === 0}
      tiles={tiles}
    />
  );
}

export interface MessageAttachmentsMenuProps {
  privateSheet?: boolean;
  media?: { camera: () => void; files: () => void };
  thin?: {
    readonly open: boolean;
    readonly onOpen: () => void;
    readonly onClose: () => void;
    readonly trigger: { readonly ref: RefCallback<HTMLButtonElement>; readonly "data-alpha-thin-control": string } | undefined;
    readonly close: AttachMediaSheetProps["thinClose"];
  } | undefined;
}

/** The media actions beside a text field, when the current message can use them. Pass a stable `media` object so typing does not draw the sheet trigger again. */
export const MessageAttachmentsMenu = memo(function MessageAttachmentsMenu({ media, privateSheet, thin }: MessageAttachmentsMenuProps) {
  if (!media) return null;
  const tiles: AttachSheetTile[] = [
    { id: "media", label: "Add media", icon: <Image aria-hidden className="size-5 text-primary" />, onSelect: media.files },
    { id: "camera", label: "Camera", icon: <Camera aria-hidden className="size-5 text-primary" />, onSelect: media.camera },
  ];
  const sheet: ChatActionsSheetProps = {
    label: "Message attachments", title: "Add to message", closeLabel: "Close message attachments",
    sheetDataAttr: "messages", screen: privateSheet && !thin?.close ? "withheld" : undefined,
    tiles, footerHint: <span>Up to 5 pictures per MMS message</span>,
  };
  return thin
    ? <ChatActionsSheet {...sheet} thin={thin} open={thin.open} setOpen={(next) => next ? thin.onOpen() : thin.onClose()} />
    : <LocalChatActionsSheet {...sheet} />;
});
