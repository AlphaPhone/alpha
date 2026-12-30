import { type ReactNode, type RefCallback, useCallback, useRef } from "react";
import { Search, X } from "lucide-react";
import { Button } from "../Button.tsx";

export type BrowserAddressBarProps = {
  /** The control that leaves the Browser, shown first. */
  leading?: ReactNode;
  /** What is typed. */
  value: string;
  /** Told each change of what is typed. */
  onValueChange: (value: string) => void;
  /** Opens or searches what is typed. */
  onSubmit: () => void;
  /** Stops editing and uncovers the page. */
  onCancel?: () => void;
  /** Binds the launcher's field and buttons to the address draft they show. */
  draftRef?: RefCallback<HTMLInputElement | HTMLButtonElement>;
  /** The standalone control that returns from this address draft. */
  thinAddress?: { readonly revision: number; readonly clearRef: RefCallback<HTMLButtonElement> } & (
    { readonly returnTo: "browser-blank"; readonly tab: number }
    | { readonly returnTo: "browser-page" | "browser-failed"; readonly visit: string; readonly fieldRef: RefCallback<HTMLInputElement>;
      readonly cancelRef: RefCallback<HTMLButtonElement> });
};

/** The Browser's bar while its address is typed: the field, focused with what it held selected, and a way to stop. */
export function BrowserAddressBar({ leading, value, onValueChange, onSubmit, onCancel, draftRef, thinAddress }: BrowserAddressBarProps) {
  const inputRef = useRef<HTMLInputElement | null>(null);
  const loaded = thinAddress?.returnTo === "browser-blank" ? undefined : thinAddress;
  const fieldRef = draftRef ?? loaded?.fieldRef;
  const attachInput = useCallback((input: HTMLInputElement | null) => {
    inputRef.current = input;
    if (input && input.dataset.focused === undefined) {
      input.dataset.focused = "";
      input.focus({ preventScroll: true });
      input.select();
    }
    const unbind = input === null ? undefined : fieldRef?.(input);
    if (unbind !== undefined) return () => { inputRef.current = null; unbind(); };
  }, [fieldRef]);
  return (
    <header data-host-chrome="" data-alpha-suite-layer={thinAddress?.returnTo === "browser-blank" ? "browser-address" : undefined}
      data-alpha-browser-address-tab={thinAddress?.returnTo === "browser-blank" ? thinAddress.tab : undefined}
      data-alpha-draft-revision={thinAddress?.revision} className="relative z-10 flex h-13 shrink-0 items-center bg-background pr-2 in-data-[alpha-launcher]:mt-11 in-data-[alpha-launcher]:h-14 in-data-[alpha-launcher]:gap-0.5 in-data-[alpha-launcher]:px-1.5">
      <div className="flex shrink-0 in-data-[alpha-launcher]:hidden [&>button]:size-13 [&>button]:rounded-lg">{leading}</div>
      <form role="search" onSubmit={(event) => { event.preventDefault(); onSubmit(); }}
        className="ml-1.5 flex h-11 min-w-0 flex-1 items-center gap-2 rounded-full bg-secondary pr-1.5 pl-3.5 ring-[1.5px] ring-primary ring-inset has-[>input:focus-visible]:outline-solid has-[>input:focus-visible]:outline-focus has-[>input:focus-visible]:outline-offset-focus has-[>input:focus-visible]:outline-ring">
        <Search aria-hidden className="size-4 text-muted-foreground" />
        <input
          ref={attachInput}
          data-alpha-suite-control={thinAddress === undefined ? undefined : ""}
          data-screen-value-withheld=""
          aria-label="Address" placeholder="Search or type address" inputMode="url" enterKeyHint="go" autoCapitalize="none" autoCorrect="off" spellCheck={false} autoComplete="off"
          value={value} onChange={(event) => onValueChange(event.target.value)} onKeyDown={(event) => { if (event.key === "Escape") onCancel?.(); }}
          className="h-10.5 min-w-0 flex-1 border-0 bg-transparent text-base text-foreground outline-none placeholder:text-muted-foreground"
        />
        <Button ref={draftRef ?? thinAddress?.clearRef} variant="ghost" size="icon" aria-label="Clear address"
          data-alpha-suite-control={thinAddress === undefined ? undefined : value === "" ? "" : loaded === undefined ? "browser-address" : "browser-loaded-address"}
          data-alpha-suite-ready={loaded?.visit} data-consequence="none"
          className="h-13 w-11" onClick={() => { onValueChange(""); inputRef.current?.focus(); }}><X aria-hidden className="size-4.5" /></Button>
      </form>
      <Button ref={draftRef ?? loaded?.cancelRef} variant="ghost" size="icon" aria-label="Cancel editing"
        data-alpha-suite-control={thinAddress?.returnTo} data-alpha-suite-ready={loaded?.visit} className="h-13 w-11"
        onClick={onCancel} disabled={onCancel === undefined}><X aria-hidden className="size-5" /></Button>
    </header>
  );
}
