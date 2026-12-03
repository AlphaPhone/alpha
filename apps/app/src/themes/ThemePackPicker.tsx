// spec/app/themes/index.md, "Story: Switch curated full-OS theme packs and navigation mode atomically"
import { THEME_PACKS, type ThemePack } from "@repo/design-system";
import { Check } from "lucide-react";
import type { ThemePackId as SpecThemePackId } from "../../gen/app__themes.ts";
import { ID_TO_SPEC_PACK } from "./bridge.ts";

interface ThemePackPickerProps {
  /** Currently active full-OS theme pack. */
  readonly activePack: SpecThemePackId;
  /** Theme pack currently being applied, when an overlay switch is in flight. */
  readonly pendingPack: SpecThemePackId;
  /** Whether an overlay switch is currently running. */
  readonly applying: boolean;
  /** Invoked when the owner selects a different curated theme pack. */
  readonly onSelect: (pack: SpecThemePackId) => void;
}

function ThemeSwatch({ pack }: { readonly pack: ThemePack }) {
  return (
    <span
      aria-hidden
      data-alpha-theme={pack.id}
      className="flex h-12 w-full flex-col justify-between overflow-hidden rounded-lg border border-border bg-background p-2"
    >
      <span className="flex items-center justify-between gap-1.5">
        <span className="h-2 w-10 rounded-full bg-foreground" />
        <span className="size-3 rounded-full bg-primary" />
      </span>
      <span className="flex items-center gap-1.5">
        <span className="h-2.5 flex-1 rounded-sm bg-card" />
        <span className="h-2.5 w-6 rounded-sm bg-secondary" />
      </span>
    </span>
  );
}

/**
 * Curated six-pack OKLCH theme selector rendering each pack's live CSS tokens inside its swatch.
 * @model spec/app/themes/index.md
 */
export function ThemePackPicker({ activePack, pendingPack, applying, onSelect }: ThemePackPickerProps) {
  return (
    <div
      role="radiogroup"
      aria-label="Theme pack"
      aria-busy={applying || undefined}
      className="grid grid-cols-2 gap-3"
    >
      {THEME_PACKS.map((pack) => {
        const specId = ID_TO_SPEC_PACK[pack.id];
        const selected = specId === activePack;
        const pending = applying && specId === pendingPack;
        const disabled = applying || selected;
        return (
          <button
            key={pack.id}
            type="button"
            role="radio"
            aria-checked={selected}
            data-theme-pack-option={pack.id}
            disabled={disabled}
            onClick={() => onSelect(specId)}
            className="flex flex-col gap-2.5 rounded-tile border border-border bg-card p-3 text-left text-card-foreground transition-colors duration-fast ease-standard hover:bg-accent/50 disabled:cursor-default aria-checked:border-primary aria-checked:ring-1 aria-checked:ring-ring"
          >
            <ThemeSwatch pack={pack} />
            <span className="flex items-start justify-between gap-2">
              <span className="flex min-w-0 flex-col">
                <span className="truncate text-sm font-semibold text-foreground">{pack.name}</span>
                <span className="text-xs text-muted-foreground">
                  {pending ? "Applying" : pack.scheme === "dark" ? "Dark" : "Light"}
                </span>
              </span>
              {selected ? (
                <span className="flex size-5 shrink-0 items-center justify-center rounded-full bg-primary text-primary-foreground">
                  <Check aria-hidden className="size-3.5" />
                </span>
              ) : null}
            </span>
          </button>
        );
      })}
    </div>
  );
}
