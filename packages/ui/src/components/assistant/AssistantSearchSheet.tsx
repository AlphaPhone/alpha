import { Sheet, SheetContent, type SheetProps } from "../Sheet.tsx";
import { AssistantSearch, type AssistantSearchProps } from "./AssistantSearch.tsx";

export type AssistantSearchSheetProps = Pick<SheetProps, "open" | "onOpenChange"> & {
  /** What the sheet shows. */
  search: AssistantSearchProps;
  /** Restores focus to the chat actions that opened Search. */
  onReturnFocus?: () => void;
};

/**
 * Search across every conversation in a sheet over Ask Alpha; closing it leaves its asking behind.
 * @model spec/app/assistant/search.md
 */
export function AssistantSearchSheet({ open, onOpenChange, search, onReturnFocus }: AssistantSearchSheetProps) {
  return (
    <Sheet open={open} onOpenChange={onOpenChange}>
      <SheetContent
        title="Search chats"
        data-screen-withheld=""
        closeLabel="Close search"
        data-alpha-own-gesture=""
        onCloseAutoFocus={onReturnFocus && ((event) => { event.preventDefault(); onReturnFocus(); })}
        aria-describedby={undefined}
        overlayClassName="bg-transparent dark:bg-transparent"
        className="inset-0 max-h-none max-w-md gap-4 bg-background px-5 pt-[calc(var(--alpha-safe-top)+--spacing(5))] pb-[max(--spacing(5),var(--alpha-safe-bottom))] text-foreground shadow-none before:hidden [&>div:first-child]:min-h-11 [&>div:first-child]:items-center [&>div:first-child>h2]:pt-0 [&>div:first-child>h2]:font-sans [&>div:first-child>h2]:text-panel-title [&>div:first-child>h2]:font-bold"
      >
        <AssistantSearch {...search} />
      </SheetContent>
    </Sheet>
  );
}
