import { useState, type Ref } from "react";
import { Ellipsis, Pin, Share2, Trash2 } from "lucide-react";
import { cn, focusRing } from "../../lib/cn.ts";
import { Menu, MenuContent, MenuItem, MenuTrigger } from "../Menu.tsx";

/** A Notes menu's panel, as develop's: the raised surface, 208px at least, 6px padding, a 16px corner. */
export const noteMenuPanel = "min-w-52 rounded-lg border border-border/60 bg-popover p-1.5 text-popover-foreground shadow-note-menu dark:border-border dark:shadow-note-menu";

/** One row of a Notes menu: 48px, 12px in, a 10px corner, 15px words and 18px icons. */
export const noteMenuItem = "min-h-12 gap-3 rounded-option px-3 text-base [&_svg:not([class*='size-'])]:size-4.5";

export interface NoteMenuProps {
  /** Whether the note is pinned, which makes the pin action Unpin. */
  pinned?: boolean;
  /** Shares the note; offered only with it. */
  onShare?: () => void;
  /** Pins the note, or unpins it; offered only with it. */
  onPin?: () => void;
  /** Moves the note to Recently deleted; offered only with it. */
  onDelete?: () => void;
  /** The size of the More button: 44px in the editor's busy header, whose menu reaches past Done to the screen's edge, 52px elsewhere. */
  size?: "sm" | "md";
  /** Returns focus to More after a destination panel closes. */
  triggerRef?: Ref<HTMLButtonElement>;
  /** Observes the actual owner press before the menu toggles. */
  onTriggerPress?: (button: HTMLButtonElement) => void;
  /** Offers the mounted More control and the fixed menu description. */
  thinLayer?: string | undefined;
}

/** The actions of an open note, behind its More button: Share, Pin or Unpin, and Delete. */
export function NoteMenu({ pinned = false, onShare, onPin, onDelete, size = "md", triggerRef, thinLayer, onTriggerPress }: NoteMenuProps) {
  const [open, setOpen] = useState(false);
  const withheld = thinLayer === undefined ? undefined : "";
  return (
    <Menu open={open} onOpenChange={setOpen}>
      <MenuTrigger ref={triggerRef} aria-label="More" data-alpha-thin-control={thinLayer}
        data-screen-press-receipt={onTriggerPress ? "" : undefined}
        onPointerDown={(event) => { if (event.button === 0 && !event.ctrlKey) event.preventDefault(); }}
        onClick={(event) => {
          if (event.button !== 0 || event.ctrlKey) return;
          onTriggerPress?.(event.currentTarget);
          setOpen((shown) => !shown);
        }}
        className={cn(focusRing, "flex shrink-0 items-center justify-center rounded-full active:bg-accent", size === "sm" ? "size-11" : "size-13")}>
        <Ellipsis aria-hidden className="size-5.5" />
      </MenuTrigger>
      <MenuContent aria-label="Note actions" aria-labelledby={undefined} sideOffset={size === "sm" ? 6 : 2} alignOffset={size === "sm" ? -58 : 2}
        data-alpha-thin-layer={thinLayer} data-alpha-thin-describe={thinLayer === undefined ? undefined : ""}
        className={noteMenuPanel}>
        <MenuItem disabled={!onShare} onSelect={onShare} data-screen-withheld={withheld} className={noteMenuItem}><Share2 aria-hidden className="size-4.5" />Share</MenuItem>
        <MenuItem disabled={!onPin} onSelect={onPin} data-screen-withheld={withheld} className={noteMenuItem}><Pin aria-hidden className="size-4.5" />{pinned ? "Unpin" : "Pin"}</MenuItem>
        <div role="separator" className="my-1 border-t border-border" />
        <MenuItem destructive disabled={!onDelete} onSelect={onDelete} data-screen-withheld={withheld} className={noteMenuItem}><Trash2 aria-hidden className="size-4.5" />Delete</MenuItem>
      </MenuContent>
    </Menu>
  );
}
