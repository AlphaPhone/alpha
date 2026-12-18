import { Camera, Image, Paperclip, Plus, Search } from "lucide-react";
import { type ReactNode, type RefCallback, memo, useRef, useState } from "react";
import { cn } from "../../lib/cn.ts";
import { Button } from "../Button.tsx";
import { Menu, MenuContent, MenuItem, MenuTrigger } from "../Menu.tsx";
import { AttachMediaSheet, type AttachMediaSheetProps, type AttachSheetTile } from "../messaging/AttachMediaSheet.tsx";

type ChatActionsPlacement = "bar" | "sheet" | "comms";

export interface AssistantChatActionsProps {
  /** Positions the actions beside the field on the specified composer. */
  placement: ChatActionsPlacement;
  /** Identifies the current trigger for the sheet's return focus. */
  triggerId?: string;
  disabled?: boolean;
  onAttach?: () => void;
  onTakePhoto?: () => void;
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

function useReturnFocus() {
  const triggerRef = useRef<HTMLButtonElement>(null);
  const pointerRef = useRef(false);
  return {
    triggerRef,
    markPointer: () => { pointerRef.current = true; },
    markKeyboard: () => { pointerRef.current = false; },
    closeProps: {
      onEscapeKeyDown: () => { pointerRef.current = false; },
      onCloseAutoFocus: (event: Event) => {
        event.preventDefault();
        triggerRef.current?.focus(pointerRef.current ? { preventScroll: true, focusVisible: false } : { preventScroll: true });
      },
    },
  };
}

function LocalChatActionsSheet(props: ChatActionsSheetProps) {
  const [open, setOpen] = useState(false);
  return <ChatActionsSheet {...props} open={open} setOpen={setOpen} />;
}

/**
 * The + trigger and its Alpha bottom sheet. Opened by a touch or click, it returns focus to + without a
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
  const { triggerRef, markPointer, markKeyboard, closeProps } = useReturnFocus();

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
        data-alpha-suite-control={thin?.trigger?.["data-alpha-suite-control"]}
        id={triggerId}
        variant="ghost"
        size="icon"
        aria-label={label}
        aria-haspopup="menu"
        aria-expanded={open}
        disabled={disabled}
        className="hover:bg-transparent disabled:opacity-40"
        onPointerDown={markPointer}
        onKeyDown={(event) => {
          markKeyboard();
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
        {...closeProps}
      />
    </>
  );
}

/** The available Ask Alpha actions beside a composer: Attach media, Take photo and Search chat, in a compact 1-tap tile grid popover. */
export function AssistantChatActions({ placement, triggerId, disabled, onAttach, onTakePhoto, onSearch }: AssistantChatActionsProps) {
  const [open, setOpen] = useState(false);
  const { triggerRef, markPointer, markKeyboard, closeProps } = useReturnFocus();
  const actions = [
    onAttach && { id: "attach", label: "Attach media", icon: <Paperclip aria-hidden className="size-4.5" />, onSelect: onAttach },
    onTakePhoto && { id: "photo", label: "Take photo", icon: <Camera aria-hidden className="size-4.5" />, onSelect: onTakePhoto },
    onSearch && { id: "search", label: "Search chat", icon: <Search aria-hidden className="size-4.5" />, onSelect: onSearch },
  ].filter((item): item is NonNullable<typeof item> => Boolean(item));
  const hasActions = actions.length > 0;
  const gridCols = actions.length >= 3 ? "grid-cols-3" : actions.length === 2 ? "grid-cols-2" : "grid-cols-1";
  return (
    <Menu open={open} onOpenChange={setOpen} withheld>
      <MenuTrigger asChild>
        <Button
          ref={triggerRef}
          id={triggerId}
          variant="ghost"
          size="icon"
          aria-label="Chat actions"
          disabled={disabled || !hasActions}
          className="hover:bg-transparent disabled:opacity-40"
          onPointerDown={(event) => {
            if (event.button === 0 && !event.ctrlKey) {
              markPointer();
              event.preventDefault();
            }
          }}
          onKeyDown={markKeyboard}
          onClick={(event) => {
            if (event.button !== 0 || event.ctrlKey) return;
            setOpen((shown) => !shown);
          }}
        >
          <Plus aria-hidden />
        </Button>
      </MenuTrigger>
      <MenuContent
        side="top"
        align="start"
        sideOffset={placement === "bar" ? 14 : 10}
        aria-label="Chat actions"
        aria-labelledby={undefined}
        data-alpha-chat-actions-grid=""
        className="w-auto min-w-0 rounded-tile p-2"
        {...closeProps}
      >
        <div className={cn("grid gap-1.5", gridCols)}>
          {actions.map((action) => (
            <MenuItem
              key={action.id}
              onSelect={action.onSelect}
              className="flex min-h-20 min-w-23 flex-col items-center justify-center gap-1.5 rounded-xl border border-border/70 bg-secondary/60 px-2.5 py-2.5 text-center text-xs font-medium text-foreground transition-colors duration-fast ease-standard data-[highlighted]:bg-accent active:bg-accent"
            >
              <span aria-hidden className="flex size-9 items-center justify-center rounded-full bg-background/80 text-primary">
                {action.icon}
              </span>
              <span className="leading-tight whitespace-nowrap">{action.label}</span>
            </MenuItem>
          ))}
        </div>
      </MenuContent>
    </Menu>
  );
}

export interface MessageAttachmentsMenuProps {
  privateSheet?: boolean;
  media?: { camera: () => void; files: () => void };
  thin?: {
    readonly open: boolean;
    readonly onOpen: () => void;
    readonly onClose: () => void;
    readonly trigger: { readonly ref: RefCallback<HTMLButtonElement>; readonly "data-alpha-suite-control": string } | undefined;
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
