import { type ComponentProps, type ReactNode, type Ref, useRef } from "react";
import { ChevronLeft, Search, X } from "lucide-react";
import { cn, focusRing } from "../../lib/cn.ts";

export type MapsSearchBarProps = Omit<ComponentProps<"input">, "children" | "dangerouslySetInnerHTML" | "onSubmit"> & {
  /** The standalone control that leaves Maps while browsing the map. */
  leading?: ReactNode;
  /** `search` while browsing the map; `back` once a search or a place is open, which leaves it. */
  lead: "search" | "back";
  /** Presses the leading button. */
  onLead?: () => void;
  /** Standalone destination and the mounted button that opens it. */
  thinLead?: { readonly layer: "maps-search"; readonly ref: Ref<HTMLButtonElement> } | { readonly layer: "maps-browse"; readonly ref?: Ref<HTMLButtonElement> };
  /** Sends what was typed. */
  onSubmit?: () => void;
  /** Clears what was typed; the clear button shows only while it is given. */
  onClear?: () => void;
  /** The mounted Clear search button in the standalone Search view. */
  thinClear?: { readonly layer: "maps-search"; readonly ref: Ref<HTMLButtonElement> };
  /** The way out of Maps placed before the search glyph inside the pill while browsing. */
  back?: ReactNode;
};

/** The search field that floats over the top of the map. */
export function MapsSearchBar({ leading, back, lead, thinLead, onLead, onSubmit, onClear, thinClear, className, ref, ...props }: MapsSearchBarProps) {
  const inputRef = useRef<HTMLInputElement>(null);
  const attach = (node: HTMLInputElement | null) => {
    inputRef.current = node;
    if (typeof ref !== "function") {
      if (ref) ref.current = node;
      return;
    }
    const cleanup = ref(node);
    if (typeof cleanup === "function") return () => {
      inputRef.current = null;
      cleanup();
    };
  };
  const pressLead = () => {
    if (lead === "search") inputRef.current?.focus();
    onLead?.();
  };
  return (
    <form
      role="search"
      data-host-chrome=""
      onSubmit={(event) => { event.preventDefault(); onSubmit?.(); }}
      className={cn("flex h-13 items-center gap-0.5 rounded-full bg-background px-2 text-foreground shadow-float ring-1 ring-border has-[>input:focus-visible]:outline-solid has-[>input:focus-visible]:outline-focus has-[>input:focus-visible]:outline-offset-focus has-[>input:focus-visible]:outline-ring in-data-[alpha-launcher]:h-13.5 in-data-[alpha-launcher]:gap-0 in-data-[alpha-launcher]:px-1.25 dark:shadow-float-dark", className)}
    >
      {leading ? <div className="contents in-data-[alpha-launcher]:hidden [&>button]:size-13">{leading}</div> : back}
      <button type="button" aria-label={lead === "search" ? "Search" : "Back"} data-alpha-suite-control={thinLead?.layer}
        ref={thinLead?.ref}
        onClick={pressLead} className={cn(focusRing, "flex size-13 shrink-0 items-center justify-center rounded-full active:bg-accent in-data-[alpha-launcher]:size-11 [&_svg]:size-5.5")}>
        {lead === "search" ? <Search aria-hidden /> : <ChevronLeft aria-hidden />}
      </button>
      <input
        ref={attach}
        type="search"
        enterKeyHint="search"
        className="h-11 min-w-0 flex-1 bg-transparent px-1 text-body leading-tight outline-none placeholder:text-muted-foreground [&::-webkit-search-cancel-button]:appearance-none"
        {...props}
      />
      {onClear ? (
        <button type="button" aria-label="Clear search" ref={thinClear?.ref} data-alpha-suite-control={thinClear?.layer}
          data-consequence={thinClear === undefined ? undefined : "none"} onClick={onClear}
          className={cn(focusRing, "flex size-11 shrink-0 items-center justify-center rounded-full active:bg-accent")}>
          <X aria-hidden className="size-4.5" />
        </button>
      ) : null}
    </form>
  );
}
