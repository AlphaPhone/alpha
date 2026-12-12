import { cn, focusRing } from "./cn.ts";

/** Leave the last scrolling content clear of Ask Alpha and the bottom system inset. */
export const dockClearance = "pb-[calc(--spacing(6)+max(var(--alpha-dock-overlap,5.75rem),var(--alpha-safe-bottom,env(safe-area-inset-bottom,0px))))] scroll-pb-[calc(--spacing(6)+max(var(--alpha-dock-overlap,5.75rem),var(--alpha-safe-bottom,env(safe-area-inset-bottom,0px))))]";

/** The look of a field a person types or chooses in: filled, as develop's are; a single-line one is 48px, as tall as a `Button`. */
export const field = cn(
  "w-full rounded-lg border border-transparent bg-secondary px-3.5 text-md text-foreground placeholder:text-muted-foreground disabled:cursor-not-allowed disabled:opacity-50 aria-invalid:border-destructive",
);

/** A field typed in: its caret marks focus, so it draws no ring, as develop's fields draw none. */
export const textField = cn(field, "outline-none");

/** A field chosen from: it has no caret, so keyboard focus draws the ring. */
export const choiceField = cn(focusRing, field, "aria-invalid:focus-visible:outline-destructive");

/** The panel of a menu or of a select's list, floating over the page. */
export const floatingPanel = cn("z-dialog rounded-lg border border-border/60 bg-popover p-1 text-base text-popover-foreground shadow-menu outline-none motion-safe:animate-drop dark:border-border dark:shadow-menu-dark");

/** One row of such a panel: 44px, lit under the pointer and the keyboard. */
export const floatingRow = cn(
  "flex min-h-11 cursor-default items-center gap-3 rounded-md px-3.5 text-base outline-none select-none data-disabled:pointer-events-none data-disabled:opacity-50 data-highlighted:bg-accent",
);

/** The dimmed page behind a dialog or a sheet: it dims at once, without a fade, as v119's scrims do (phone.css:1165, automations.css:70, template.html:114). */
export const overlay = cn("fixed inset-0 overflow-hidden overscroll-contain bg-foreground/18 in-data-[alpha-portal-root]:absolute dark:bg-background/55");

/** The panel of a dialog: a card held over the foot of the dimmed page, clear of Ask Alpha, as develop's are. */
export const dialogPanel = cn(
  "fixed inset-x-4 bottom-30 z-dialog mx-auto flex max-h-[min(75dvh,calc(var(--alpha-viewport-height,100dvh)_-_var(--alpha-safe-top,0px)_-_--spacing(34)))] max-w-sm flex-col gap-3 overflow-y-auto overscroll-contain scroll-pb-4 rounded-sheet border border-border/60 bg-popover px-5 pt-5.5 pb-6 text-popover-foreground shadow-md outline-none motion-safe:animate-rise dark:border-border",
  "in-data-[alpha-portal-root]:absolute",
);

/** Dialog placement and height adjustments while the software keyboard covers the page. */
export const dialogKeyboard = cn(
  "in-data-[alpha-covered]:bottom-4 in-data-[alpha-covered]:max-h-[calc(var(--alpha-viewport-height,100dvh)_-_var(--alpha-safe-top,0px)_-_--spacing(8))]",
  "in-data-[alpha-native-keyboard=true]:bottom-4 in-data-[alpha-native-keyboard=true]:max-h-[calc(var(--alpha-viewport-height,100dvh)_-_var(--alpha-safe-top,0px)_-_--spacing(8))]",
);

/**
 * While Ask Alpha is drawn and no keyboard or full-screen panel covers it, a sheet and its dimming stop 108px above the
 * foot, as develop's do, so Ask Alpha shows below them: while the root holds both `data-alpha-assistant-shown`, which Ask
 * Alpha's host marks while it is not hidden, and `data-alpha-detent-drawn`, which `AssistantConversation` marks while its
 * sheet is drawn, and none of `data-alpha-covered`, `data-alpha-native-keyboard=true`, `data-alpha-field-keyboard` or
 * `data-alpha-covers-assistant`.
 */
export const aboveDock = "in-[html[data-alpha-assistant-shown][data-alpha-detent-drawn]:not([data-alpha-covered]):not([data-alpha-native-keyboard=true]):not([data-alpha-field-keyboard]):not([data-alpha-covers-assistant])]:bottom-27";

/** Compact bottom padding while a surface already sits above Ask Alpha, keeping safe-bottom clearance when flush at the foot. */
export const aboveDockFootPadding = "in-[html[data-alpha-assistant-shown][data-alpha-detent-drawn]:not([data-alpha-covered]):not([data-alpha-native-keyboard=true]):not([data-alpha-field-keyboard]):not([data-alpha-covers-assistant])]:pb-4";

/** Reserve Ask Alpha's resting dock height below a scrolling form viewport so interactive controls never sit behind the floating pill. */
export const dockReserve = cn(
  "mb-[calc(var(--alpha-dock-overlap,0px)+min(var(--alpha-dock-overlap,0px),--spacing(3)))]",
  "in-[html[data-alpha-assistant-shown][data-alpha-detent-drawn]:not([data-alpha-covered]):not([data-alpha-native-keyboard=true]):not([data-alpha-field-keyboard]):not([data-alpha-covers-assistant])]:mb-[calc(var(--alpha-dock-overlap,5.75rem)+min(var(--alpha-dock-overlap,5.75rem),--spacing(3)))]",
  "in-data-[alpha-covered]:mb-0 in-data-[alpha-native-keyboard=true]:mb-0 in-data-[alpha-field-keyboard]:mb-0",
);

/** The panel of a sheet: it rises from the foot of the dimmed page with rounded top corners; add `aboveDock` to stop it above Ask Alpha. */
export const sheetPanel = cn(
  "fixed inset-x-0 bottom-0 z-sheet mx-auto flex max-h-[min(85dvh,calc(var(--alpha-viewport-height,100dvh)_-_var(--alpha-safe-top,0px)_-_--spacing(35)))] max-w-xl flex-col overscroll-contain rounded-t-sheet outline-none motion-safe:animate-rise",
  "in-data-[alpha-portal-root]:absolute",
);

/** Sheet height adjustments while the software keyboard covers the page and the sheet rests flush above it. */
export const sheetKeyboard = cn(
  "in-data-[alpha-covered]:max-h-[calc(var(--alpha-viewport-height,100dvh)_-_var(--alpha-safe-top,0px)_-_--spacing(4))]",
  "in-data-[alpha-native-keyboard=true]:max-h-[calc(var(--alpha-viewport-height,100dvh)_-_var(--alpha-safe-top,0px)_-_--spacing(4))]",
);

/** The grab handle at the top of a sheet, drawn before its content so it adds nothing to the content's layout; decorative. */
export const sheetHandle = cn("before:absolute before:top-3 before:left-1/2 before:h-1 before:w-10 before:-translate-x-1/2 before:rounded-full before:bg-muted-foreground/40");

/** Grip-bearing panels that let the top layer handle a downward drag as Escape. */
export const sheetGesture = {
  "data-alpha-sheet": "",
  "data-story": 'spec/app/shell/gestures.md, "Story: Put a sheet away with a finger"',
  "data-quint": "sheetRelease",
};

/** The heading of a floating surface, a dialog or a sheet: develop's serif display title. */
export const surfaceTitle = cn("font-display text-surface font-light wrap-anywhere");

/** What a floating surface asks or says, under its heading. */
export const surfaceDescription = cn("text-base leading-normal text-muted-foreground");

/** A 44px target around the 24px mark of a checkbox or a radio button. */
export const markTarget = cn(focusRing, "group peer inline-flex size-11 shrink-0 items-center justify-center rounded-full disabled:cursor-not-allowed disabled:opacity-50");

/** The round mark of a radio button: a ring that takes the accent when chosen. A checkbox's mark is square. */
export const radioMark = cn("flex size-6 items-center justify-center rounded-full border-2 border-input bg-background transition-colors duration-fast ease-standard motion-reduce:transition-none group-data-[state=checked]:border-primary");
