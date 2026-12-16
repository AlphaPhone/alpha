// spec/app/shell/index.md, "On the launcher the first page of Settings and of Workflows draws no Back, and Android's Back still leaves it"

/**
 * An app screen starts under the phone's top status bar inset (`--alpha-safe-top`), and on the launcher
 * (`data-alpha-launcher`) at least 44px down when the inset is smaller.
 */
export const launcherTop = "pt-[var(--alpha-safe-top)] in-data-[alpha-launcher]:pt-[max(--spacing(11),var(--alpha-safe-top))]";

/** The shell's own header over an app that draws none: as far down as `launcherTop` puts an app's own, by margin. */
export const launcherHeaderTop = "mt-[var(--alpha-safe-top)] shrink-0 in-data-[alpha-launcher]:mt-[max(--spacing(11),var(--alpha-safe-top))]";

/**
 * The header of an app's first page on the launcher: 56px high, and with no Back its title starts 20px in.
 */
export const launcherFirstHeader = "in-data-[alpha-launcher]:min-h-14 in-data-[alpha-launcher]:ps-5";

/** The header of a page inside an app on the launcher: 56px high. */
export const launcherInnerHeader = "in-data-[alpha-launcher]:min-h-14";
