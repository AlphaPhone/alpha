import type { ComponentProps, ReactNode } from "react";
import { ChevronLeft } from "lucide-react";
import { cn, focusRing } from "../../lib/cn.ts";
import { dockClearance } from "../../lib/styles.ts";

export type NoteViewBackProps = {
  backButtonProps?: Pick<ComponentProps<"button">, "ref"> & {
    readonly "data-alpha-suite-control"?: string;
    readonly "data-screen-press-receipt"?: string;
    readonly "data-screen-withheld"?: string;
  };
};

type NoteViewFrameProps = Omit<ComponentProps<"section">, "title"> & NoteViewBackProps & {
  title: string;
  menu?: ReactNode;
  onBack?: (button: HTMLButtonElement) => void;
  bodyClassName?: string;
};

/** The open note's surface, with Back and its actions above its contents. */
export function noteViewFrame({ title, menu, onBack, backButtonProps, bodyClassName, children, className, ...props }: NoteViewFrameProps) {
  return (
    <section aria-label={title} className={cn("absolute inset-0 z-10 flex flex-col bg-background", className)} {...props}>
      <div className="flex h-13 shrink-0 items-center gap-0.5 px-2">
        <button {...backButtonProps} type="button" aria-label="Back to notes" onClick={(event) => onBack?.(event.currentTarget)}
          className={cn(focusRing, "flex size-13 shrink-0 items-center justify-center rounded-full active:bg-accent")}><ChevronLeft aria-hidden className="size-5.5" /></button>
        <div className="grow" />
        {menu}
      </div>
      <div className={cn(dockClearance, "min-h-0 grow touch-pan-y overflow-y-auto px-6 pt-1", bodyClassName)}>
        {children}
      </div>
    </section>
  );
}
