import type { ReactNode, RefCallback } from "react";
import { Ellipsis } from "lucide-react";
import { cn, focusRing } from "../../lib/cn.ts";
import { Menu, MenuContent, MenuItem, MenuTrigger, type MenuContentProps, type MenuItemProps } from "../Menu.tsx";

export type WorkflowActionsProps = Pick<MenuContentProps, "align" | "className"> & {
  /** The name of the round button that opens the menu, such as `Workflow actions`. */
  label: string;
  /** The standalone app's screen scope for this menu. */
  thinLayer?: string;
  /** A visible menu with just its public title and no remote controls. */
  descriptionLayer?: string | undefined;
  /** Binds the opener to this menu on an eligible standalone screen. */
  thinTrigger?: RefCallback<HTMLButtonElement>;
  /** The menu's `WorkflowAction`s. */
  children: ReactNode;
};

export type WorkflowActionProps = MenuItemProps & {
  /** A glyph before its words; decorative. */
  icon?: ReactNode;
};

/** A workflow's further actions, behind a round "…" button beside its run button; choosing one closes the menu. */
export function WorkflowActions({ label, align = "start", className, children, thinLayer, thinTrigger, descriptionLayer }: WorkflowActionsProps) {
  return (
    <Menu modal={false}>
      <MenuTrigger asChild>
        <button type="button" aria-label={label} title={label} ref={thinTrigger} data-alpha-suite-control={thinTrigger ? thinLayer : undefined}
          className={cn(focusRing, "grid size-11 place-items-center rounded-full bg-secondary")}>
          <Ellipsis aria-hidden className="size-5.5" />
        </button>
      </MenuTrigger>
      <MenuContent align={align} aria-label={label} className={className} data-alpha-suite-layer={descriptionLayer ?? thinLayer}
        data-alpha-suite-describe={descriptionLayer ? "notice" : undefined}>
        {children}
      </MenuContent>
    </Menu>
  );
}

/** One action in a `WorkflowActions` menu. */
export function WorkflowAction({ icon, children, ...props }: WorkflowActionProps) {
  return (
    <MenuItem {...props}>
      {icon}<span className="min-w-0 wrap-anywhere">{children}</span>
    </MenuItem>
  );
}
