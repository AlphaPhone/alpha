// spec/app/telegram/index.md, "Story: Use my Telegram account on my phone"
import { cn, focusRing } from "@repo/ui";
import { ArrowUpRight } from "lucide-react";
import type { TelegramMediaEntry } from "./desk.vibe";
import { type TelegramWebPage, displayHostOf, parseSafeHttpUrl } from "./stage3.ts";

/**
 * Telegram-native link preview embed card rendered inside a message bubble with a left accent bar,
 * site name, title, description excerpt, and optional cached thumbnail.
 */
export function WebPageEmbed({
  webPage,
  thumbnailEntry,
  inverted = false,
}: {
  webPage: TelegramWebPage;
  thumbnailEntry?: TelegramMediaEntry | undefined;
  inverted?: boolean | undefined;
}) {
  const safeUrl = parseSafeHttpUrl(webPage.url);
  if (safeUrl === undefined) return null;
  const header = webPage.siteName ?? displayHostOf(safeUrl) ?? webPage.displayUrl;
  const hasMetadata = Boolean(header || webPage.title || webPage.description || webPage.photo);
  if (!hasMetadata) return null;

  const readyThumb = webPage.photo !== undefined
    && thumbnailEntry !== undefined
    && thumbnailEntry.id === webPage.photo.id
    && thumbnailEntry.status === "ready"
    ? thumbnailEntry.src
    : undefined;

  return (
    <a
      href={safeUrl}
      target="_blank"
      rel="noopener noreferrer"
      data-alpha-telegram-webpage=""
      aria-label={`Open link preview ${webPage.title ?? header ?? safeUrl}`}
      onClick={(event) => {
        event.stopPropagation();
      }}
      className={cn(
        focusRing,
        "mt-1 flex max-w-full min-w-0 items-stretch gap-2.5 overflow-hidden rounded-lg px-2.5 py-2 text-left transition-colors duration-fast ease-standard",
        inverted
          ? "bg-primary-foreground/14 text-primary-foreground hover:bg-primary-foreground/20"
          : "bg-primary/8 text-foreground hover:bg-primary/14",
      )}
    >
      <span
        aria-hidden
        className={cn(
          "w-0.5 shrink-0 rounded-full",
          inverted ? "bg-primary-foreground/85" : "bg-primary",
        )}
      />
      <div className="flex min-w-0 flex-1 flex-col gap-0.5">
        {header ? (
          <span
            className={cn(
              "inline-flex items-center gap-1 truncate text-xs font-semibold",
              inverted ? "text-primary-foreground" : "text-primary",
            )}
          >
            <span className="truncate">{header}</span>
            <ArrowUpRight aria-hidden className="size-3 shrink-0 opacity-80" />
          </span>
        ) : null}
        {webPage.title ? (
          <span className="line-clamp-2 text-sm leading-snug font-semibold">
            {webPage.title}
          </span>
        ) : null}
        {webPage.description ? (
          <span
            className={cn(
              "line-clamp-3 text-xs leading-snug",
              inverted ? "text-primary-foreground/85" : "text-muted-foreground",
            )}
          >
            {webPage.description}
          </span>
        ) : null}
      </div>
      {readyThumb !== undefined ? (
        <img
          src={readyThumb}
          alt={webPage.title ?? header ?? "Link preview"}
          className="size-14 shrink-0 self-center rounded-md bg-muted/40 object-cover"
        />
      ) : null}
    </a>
  );
}
