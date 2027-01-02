import { type ComponentProps, type ReactNode, use, useId } from "react";
import { cn, focusRing } from "../../lib/cn.ts";
import { LayerCompanionContext } from "../../lib/layers.tsx";
import { Banner } from "../Banner.tsx";
import { Button } from "../Button.tsx";
import { Input } from "../Input.tsx";
import { Label } from "../Label.tsx";
import { Sheet, SheetContent, type SheetContentProps } from "../Sheet.tsx";

export const attachSheetTileClass = cn(
  focusRing,
  "flex min-h-20 flex-1 flex-col items-center justify-center gap-1.5 rounded-xl border border-border/70 bg-secondary/60 px-2 py-3 text-sm font-medium text-foreground transition-colors duration-fast ease-standard hover:bg-accent active:bg-accent disabled:pointer-events-none disabled:opacity-50",
);

/** Primary rounded tile inside an Alpha attachment bottom sheet. */
export interface AttachSheetTile {
  readonly id: string;
  readonly label: string;
  readonly icon: ReactNode;
  readonly onSelect: () => void;
  readonly disabled?: boolean;
  readonly active?: boolean;
}

/** Optional reply or thread context banner displayed above the sheet tiles. */
export interface AttachSheetContext {
  readonly label: string;
  readonly excerpt?: string | undefined;
}

/** Staged attachment preview with optional caption and primary send action. */
export interface AttachSheetStaged {
  readonly fileName: string;
  readonly detail: string;
  readonly previewSrc?: string | undefined;
  readonly icon: ReactNode;
  readonly caption: string;
  readonly onCaptionChange: (value: string) => void;
  readonly captionLabel?: string;
  readonly captionPlaceholder?: string;
  readonly captionMaxLength?: number;
  readonly onClear: () => void;
  readonly sending?: boolean;
  readonly submitLabel: string;
  readonly onSubmit: () => void;
}

export interface AttachMediaSheetProps {
  /** Whether the bottom sheet is open. */
  open: boolean;
  /** Called when the sheet opens or closes. */
  onOpenChange: (open: boolean) => void;
  /** Heading and accessible dialog title. */
  title: string;
  /** Optional description rendered below the title. */
  description?: ReactNode;
  /** Accessible label for the close button; defaults to `"Close attachments"`. */
  closeLabel?: string;
  /** Optional reply or thread context strip above the tiles. */
  context?: AttachSheetContext;
  /** Optional destructive error banner inside the sheet. */
  error?: string;
  /** Primary rounded action tiles (such as Photo, File, Camera, or Search chat). */
  tiles: readonly AttachSheetTile[];
  /** Exposes action tiles as `role="menuitem"` inside a `role="menu"` container for menu-triggered sheets. */
  menuRole?: boolean;
  /** Accessible name of the `role="menu"` container when `menuRole` is enabled. */
  menuLabel?: string;
  /** Optional footer hint row below the tiles (such as size limit or secondary file link). */
  footerHint?: ReactNode;
  /** Staged attachment preview state; replaces the tile picker and adds a primary footer submit action. */
  staged?: AttachSheetStaged;
  /** The owner's private actions stay out of Ask Alpha's screen descriptions and controls. */
  screen?: "withheld" | undefined;
  thinClose?: {
    readonly layer: string;
    readonly button: NonNullable<SheetContentProps["closeButtonProps"]>;
    readonly takeOver: () => void;
  } | undefined;
  /** Identifier stored on `data-alpha-attach-sheet` for styling and tests. */
  sheetDataAttr?: string;
  /** Escape key handler forwarded to `SheetContent`. */
  onEscapeKeyDown?: SheetContentProps["onEscapeKeyDown"];
  /** Close autofocus handler forwarded to `SheetContent`. */
  onCloseAutoFocus?: SheetContentProps["onCloseAutoFocus"];
  /** Optional extra elements such as hidden file inputs. */
  children?: ReactNode;
  /** Additional attributes applied to the sheet body container. */
  bodyProps?: Omit<ComponentProps<"div">, "children">;
}

/**
 * Bottom attachment and chat-actions sheet with a rounded tile picker,
 * optional reply/thread context, error banner, and staged media preview.
 */
export function AttachMediaSheet({
  open,
  onOpenChange,
  title,
  description,
  closeLabel = "Close attachments",
  context,
  error,
  tiles,
  menuRole = false,
  menuLabel,
  footerHint,
  staged,
  screen,
  thinClose,
  sheetDataAttr = "",
  onEscapeKeyDown,
  onCloseAutoFocus,
  children,
  bodyProps,
}: AttachMediaSheetProps) {
  const captionId = useId();
  const captionMaxLength = staged?.captionMaxLength ?? 1024;
  const companion = use(LayerCompanionContext);
  const picking = !staged && !error && !context;
  const withheld = screen === "withheld" || (menuRole && !picking);
  const closing = picking && !withheld ? thinClose : undefined;
  const menuDialog = menuRole && !withheld && !closing && companion !== undefined;
  const itemRole = menuRole ? "menuitem" : undefined;
  const { className: bodyClassName, ...restBodyProps } = bodyProps ?? {};

  const actionsContent = (
    <div
      role={menuRole ? "menu" : undefined}
      data-alpha-menu-actions={menuDialog || (menuRole && closing) ? "" : undefined}
      data-screen-observe-only={menuRole && sheetDataAttr === "messages" ? "" : undefined}
      aria-label={menuRole ? (menuLabel ?? title) : undefined}
      className="flex flex-col gap-2.5"
    >
      {tiles.length > 0 ? (
        <div className="flex items-stretch gap-2">
          {tiles.map((tile) => (
            <button
              key={tile.id}
              type="button"
              role={itemRole}
              disabled={tile.disabled}
              onClick={tile.onSelect}
              className={cn(
                attachSheetTileClass,
                tile.active && "border-destructive/60 bg-destructive/10 text-destructive",
              )}
            >
              {tile.icon}
              <span>{tile.label}</span>
            </button>
          ))}
        </div>
      ) : null}
    </div>
  );

  return (
    <Sheet open={open} onOpenChange={onOpenChange}>
      <SheetContent
        data-screen-withheld={withheld ? "" : undefined}
        data-alpha-menu-dialog={menuDialog ? sheetDataAttr : undefined}
        withAskAlpha={menuDialog}
        data-alpha-suite-layer={closing?.layer}
        closeButtonProps={closing?.button}
        title={title}
        description={description}
        closeLabel={closeLabel}
        className={menuDialog ? undefined : "bottom-0"}
        onEscapeKeyDown={onEscapeKeyDown}
        onCloseAutoFocus={onCloseAutoFocus}
        actions={staged === undefined ? undefined : (
          <Button variant="primary" loading={staged.sending} disabled={staged.sending} onClick={staged.onSubmit}>
            {staged.submitLabel}
          </Button>
        )}
      >
        <div data-alpha-attach-sheet={sheetDataAttr} className={cn("flex flex-col gap-3 pb-1", bodyClassName)}
          data-screen-withheld={closing ? "" : undefined}
          onClickCapture={closing?.takeOver} onChangeCapture={closing?.takeOver} {...restBodyProps}>
          {children}

          {context ? (
            <div className="flex flex-col gap-0.5 rounded-xl border-l-2 border-primary bg-secondary/60 px-3 py-1.5 text-left">
              <span className="truncate text-xs font-semibold text-foreground">{context.label}</span>
              {context.excerpt ? <span className="truncate text-xs text-muted-foreground">{context.excerpt}</span> : null}
            </div>
          ) : null}

          {error ? <Banner variant="destructive">{error}</Banner> : null}

          {staged === undefined ? (
            <div className="flex flex-col gap-3">
              {actionsContent}
              {footerHint ? (
                <div className="flex items-center justify-between gap-2 px-1 text-xs text-muted-foreground">
                  {footerHint}
                </div>
              ) : null}
            </div>
          ) : (
            <div className="flex flex-col gap-3">
              <div className="flex items-center gap-3 rounded-xl border border-border/70 bg-secondary/50 p-2.5">
                {staged.previewSrc ? (
                  <img src={staged.previewSrc} alt={staged.fileName} className="size-14 shrink-0 rounded-lg object-cover" />
                ) : (
                  <span className="flex size-12 shrink-0 items-center justify-center rounded-lg bg-background">
                    {staged.icon}
                  </span>
                )}
                <div className="flex min-w-0 flex-1 flex-col">
                  <span className="truncate text-sm font-medium text-foreground">{staged.fileName}</span>
                  <span className="truncate text-xs text-muted-foreground">{staged.detail}</span>
                </div>
                <Button variant="ghost" size="sm" disabled={staged.sending} onClick={staged.onClear}>
                  Change
                </Button>
              </div>
              <div className="flex flex-col gap-1.5">
                <div className="flex items-baseline justify-between gap-2">
                  <Label htmlFor={captionId}>{staged.captionLabel ?? "Caption"}</Label>
                  <span className="text-xs text-muted-foreground tabular-nums">{`${staged.caption.length}/${captionMaxLength}`}</span>
                </div>
                <Input
                  id={captionId}
                  aria-label={staged.captionLabel ?? "Caption"}
                  maxLength={captionMaxLength}
                  placeholder={staged.captionPlaceholder ?? "Add a caption (optional)"}
                  disabled={staged.sending}
                  value={staged.caption}
                  onChange={(event) => staged.onCaptionChange(event.target.value)}
                />
              </div>
            </div>
          )}
        </div>
      </SheetContent>
    </Sheet>
  );
}
