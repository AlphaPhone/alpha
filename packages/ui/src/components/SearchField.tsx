import { Search, X } from "lucide-react";
import type { ComponentProps } from "react";
import { cn } from "../lib/cn.ts";
import { Button } from "./Button.tsx";
import { Input, type InputProps } from "./Input.tsx";

export type SearchFieldProps = Omit<InputProps, "type" | "value" | "defaultValue" | "onChange"> & {
  /** What is being looked for; the parent keeps it. */
  value: string;
  /** Called with the text as it is typed, and with "" when it is cleared. */
  onValueChange: (value: string) => void;
  /** Called when the clear button is pressed; overrides the default clear-and-refocus behavior when provided. */
  onClear?: () => void;
  /** The accessible name of the clear button. */
  clearLabel?: string;
  /** Attaches a reference or a screen-action marker to the clear button. */
  clearButtonProps?: Pick<ComponentProps<typeof Button>, "ref"> & {
    "data-alpha-suite-control"?: string; "data-alpha-suite-ready"?: string; "data-consequence"?: "none";
  };
  /** Keeps the clear button while the field is empty, as a list's own search in the header does. */
  keepClear?: boolean;
};

/** A field that finds or filters, on a filled 48px bar: the text between a search icon and a button that clears it. Name it with `aria-label`; `ref` reaches the field, to focus it. */
export function SearchField({ value, onValueChange, onClear, clearLabel = "Clear", clearButtonProps, keepClear = false, disabled, className, ...props }: SearchFieldProps) {
  return (
    <div className={cn("relative flex items-center", className)}>
      <Search aria-hidden className="pointer-events-none absolute left-4 size-4.5 text-muted-foreground" />
      <Input
        type="search"
        enterKeyHint="search"
        value={value}
        disabled={disabled}
        onChange={(event) => onValueChange(event.target.value)}
        className="rounded-panel border-0 pr-12 pl-11 [&::-webkit-search-cancel-button]:appearance-none"
        {...props}
      />
      {value || keepClear ? (
        <Button
          variant="ghost"
          size="icon"
          aria-label={clearLabel}
          disabled={disabled}
          className="absolute right-0.5 size-11 min-w-11 [&_svg:not([class*='size-'])]:size-4.5"
          {...clearButtonProps}
          onClick={(event) => {
            if (onClear) {
              onClear();
              return;
            }
            onValueChange("");
            event.currentTarget.parentElement?.querySelector("input")?.focus();
          }}
        >
          <X aria-hidden />
        </Button>
      ) : null}
    </div>
  );
}
