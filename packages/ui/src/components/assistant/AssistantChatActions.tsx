import { Camera, Image, Paperclip, Plus, Search } from "lucide-react";
import { type ReactNode, memo, useRef, useState } from "react";
import { Button } from "../Button.tsx";
import { AttachMediaSheet, type AttachSheetTile } from "../messaging/AttachMediaSheet.tsx";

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
  triggerId,
  disabled,
  tiles,
  footerHint,
}: ChatActionsSheetProps) {
  const [open, setOpen] = useState(false);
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
        ref={triggerRef}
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
    <ChatActionsSheet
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
}

/** The media actions beside a text field, when the current message can use them. Pass a stable `media` object so typing does not draw the sheet trigger again. */
export const MessageAttachmentsMenu = memo(function MessageAttachmentsMenu({ media, privateSheet }: MessageAttachmentsMenuProps) {
  if (!media) return null;
  const tiles: AttachSheetTile[] = [
    { id: "media", label: "Add media", icon: <Image aria-hidden className="size-5 text-primary" />, onSelect: media.files },
    { id: "camera", label: "Camera", icon: <Camera aria-hidden className="size-5 text-primary" />, onSelect: media.camera },
  ];
  return (
    <ChatActionsSheet
      label="Message attachments"
      title="Add to message"
      closeLabel="Close message attachments"
      sheetDataAttr="messages"
      screen={privateSheet ? "withheld" : undefined}
      tiles={tiles}
      footerHint={<span>Up to 5 pictures per MMS message</span>}
    />
  );
});
