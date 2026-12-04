// spec/app/telegram/index.md, "Story: Use my Telegram account on my phone"
import { Banner, Button, Sheet, SheetContent, Spinner, cn, focusRing } from "@repo/ui";
import { ExternalLink, Lock, RotateCw, ShieldAlert } from "lucide-react";
import { useState } from "react";
import { displayHostOf, parseSafeHttpsUrl } from "./stage3.ts";

/** Target state for the sandboxed Telegram Mini App sheet. */
export interface MiniAppSession {
  readonly title: string;
  readonly url?: string | undefined;
  readonly loading?: boolean | undefined;
  readonly error?: string | undefined;
}

/**
 * Sandboxed Telegram Mini App bottom sheet strictly enforcing `https://` URLs only.
 * Any `javascript:`, `data:`, `file:`, `http:`, or malformed URL is refused before an iframe is ever mounted.
 */
export function MiniAppSheet({
  session,
  onClose,
}: {
  session: MiniAppSession | undefined;
  onClose: () => void;
}) {
  const [reloadCount, setReloadCount] = useState(0);
  const [loadedUrl, setLoadedUrl] = useState<string | undefined>(undefined);

  const safeUrl = session?.url === undefined ? undefined : parseSafeHttpsUrl(session.url);
  const unsafeRejected = session !== undefined && !session.loading && session.error === undefined && session.url !== undefined && safeUrl === undefined;
  const host = safeUrl === undefined ? undefined : displayHostOf(safeUrl);
  const frameKey = safeUrl === undefined ? "empty" : `${safeUrl}#${reloadCount}`;
  const frameReady = safeUrl !== undefined && loadedUrl === frameKey;

  return (
    <Sheet
      open={session !== undefined}
      onOpenChange={(open) => {
        if (!open) {
          setLoadedUrl(undefined);
          onClose();
        }
      }}
    >
      <SheetContent
        title={session?.title ?? "Mini App"}
        closeLabel="Close mini app"
        className="bottom-0"
      >
        {session === undefined ? null : (
          <div data-alpha-telegram-miniapp="" className="flex flex-col gap-2.5 pb-1">
            {safeUrl !== undefined ? (
              <div className="flex items-center justify-between gap-2 rounded-xl bg-secondary/70 px-3 py-1.5">
                <span className="inline-flex min-w-0 items-center gap-1.5 font-mono text-xs text-muted-foreground">
                  <Lock aria-hidden className="size-3.5 shrink-0 text-status-ok" />
                  <span className="truncate">{host ?? safeUrl}</span>
                </span>
                <div className="flex shrink-0 items-center gap-1">
                  <Button
                    variant="ghost"
                    size="icon"
                    aria-label="Reload mini app"
                    className="size-8"
                    onClick={() => {
                      setLoadedUrl(undefined);
                      setReloadCount((count) => count + 1);
                    }}
                  >
                    <RotateCw aria-hidden className="size-3.5" />
                  </Button>
                  <a
                    href={safeUrl}
                    target="_blank"
                    rel="noopener noreferrer"
                    aria-label="Open mini app in browser"
                    className={cn(
                      focusRing,
                      "inline-flex size-8 items-center justify-center rounded-full text-muted-foreground transition-colors duration-fast ease-standard hover:bg-accent hover:text-foreground",
                    )}
                  >
                    <ExternalLink aria-hidden className="size-3.5" />
                  </a>
                </div>
              </div>
            ) : null}

            {session.loading ? (
              <div className="flex h-64 flex-col items-center justify-center gap-2 rounded-xl border border-border/60 bg-secondary/40">
                <Spinner label={`Opening ${session.title}`} />
                <span className="text-xs text-muted-foreground">Opening Mini App...</span>
              </div>
            ) : session.error ? (
              <Banner variant="destructive">{session.error}</Banner>
            ) : unsafeRejected ? (
              <div
                role="alert"
                data-alpha-telegram-miniapp-blocked=""
                className="flex flex-col items-center gap-2 rounded-xl border border-destructive/40 bg-destructive/8 px-4 py-6 text-center"
              >
                <ShieldAlert aria-hidden className="size-6 text-destructive" />
                <p className="text-sm font-semibold text-foreground">Blocked unsafe Mini App URL</p>
                <p className="text-xs text-muted-foreground">
                  Only verified https:// links can open inside a Telegram Mini App.
                </p>
              </div>
            ) : safeUrl !== undefined ? (
              <div className="relative h-[68dvh] w-full overflow-hidden rounded-xl border border-border/60 bg-background">
                {!frameReady ? (
                  <div className="pointer-events-none absolute inset-0 flex items-center justify-center bg-secondary/40">
                    <Spinner label={`Loading ${session.title}`} />
                  </div>
                ) : null}
                <iframe
                  key={frameKey}
                  src={safeUrl}
                  title={session.title}
                  sandbox="allow-scripts allow-forms allow-popups"
                  referrerPolicy="no-referrer"
                  allow="clipboard-write"
                  onLoad={() => setLoadedUrl(frameKey)}
                  className="block h-full w-full border-0 bg-background"
                />
              </div>
            ) : null}
          </div>
        )}
      </SheetContent>
    </Sheet>
  );
}
