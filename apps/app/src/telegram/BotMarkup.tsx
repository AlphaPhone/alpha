// spec/app/telegram/index.md, "Story: Use my Telegram account on my phone"
import { Button, Spinner, cn, focusRing } from "@repo/ui";
import { AppWindow, ArrowUpRight, ChevronDown, ChevronUp, CornerUpRight, Keyboard, Terminal, X } from "lucide-react";
import {
  type ActiveBotComposerMarkup,
  type TelegramBotCommand,
  type TelegramInlineButton,
  parseSafeHttpUrl,
  parseSafeHttpsUrl,
} from "./stage3.ts";

/**
 * Interactive Telegram Bot inline keyboard button grid rendered beneath message text/embeds.
 * Supports callback queries with per-button loading spinners, validated external URLs,
 * Mini App buttons, and inline-query switching.
 */
export function BotInlineKeyboard({
  messageId,
  rows,
  pendingButtonKey,
  inverted = false,
  onCallback,
  onOpenWebApp,
  onSwitchInline,
}: {
  messageId: number;
  rows: readonly (readonly TelegramInlineButton[])[];
  pendingButtonKey?: string | undefined;
  inverted?: boolean | undefined;
  onCallback: (messageId: number, data: string, buttonKey: string) => void;
  onOpenWebApp: (title: string, url: string) => void;
  onSwitchInline: (query: string, samePeer: boolean) => void;
}) {
  if (rows.length === 0) return null;
  const buttonSurface = cn(
    focusRing,
    "inline-flex min-h-9 min-w-0 flex-1 items-center justify-center gap-1.5 rounded-lg border px-2.5 py-1.5 text-xs font-medium transition-colors duration-fast ease-standard disabled:pointer-events-none disabled:opacity-60",
    inverted
      ? "border-primary-foreground/30 bg-primary-foreground/15 text-primary-foreground hover:bg-primary-foreground/25 active:bg-primary-foreground/30"
      : "border-border/70 bg-background/90 text-foreground hover:bg-accent active:bg-accent",
  );

  return (
    <div
      role="group"
      aria-label="Bot actions"
      data-alpha-telegram-inline-keyboard=""
      className="mt-1.5 flex w-full flex-col gap-1"
      onClick={(event) => {
        event.stopPropagation();
      }}
    >
      {rows.map((row, rowIndex) => {
        const rowKey = `${messageId}:r${rowIndex}:${row.map((btn) => btn.text).join("|")}`;
        return (
          <div key={rowKey} className="flex w-full items-stretch gap-1">
            {row.map((btn, colIndex) => {
              const btnKey = `${messageId}:${rowIndex}:${colIndex}:${btn.kind}:${btn.text}`;
              if (btn.kind === "url") {
                const safeHref = parseSafeHttpUrl(btn.url);
                if (safeHref === undefined) {
                  return (
                    <span key={btnKey} className={cn(buttonSurface, "opacity-50")}>
                      <span className="truncate">{btn.text}</span>
                    </span>
                  );
                }
                return (
                  <a
                    key={btnKey}
                    href={safeHref}
                    target="_blank"
                    rel="noopener noreferrer"
                    data-telegram-inline-btn="url"
                    onClick={(event) => {
                      event.stopPropagation();
                    }}
                    className={buttonSurface}
                  >
                    <span className="truncate">{btn.text}</span>
                    <ArrowUpRight aria-hidden className="size-3.5 shrink-0 opacity-75" />
                  </a>
                );
              }
              if (btn.kind === "webApp") {
                const safeAppUrl = parseSafeHttpsUrl(btn.url);
                return (
                  <button
                    key={btnKey}
                    type="button"
                    data-telegram-inline-btn="webApp"
                    disabled={safeAppUrl === undefined}
                    onClick={(event) => {
                      event.stopPropagation();
                      if (safeAppUrl !== undefined) onOpenWebApp(btn.text, safeAppUrl);
                    }}
                    className={buttonSurface}
                  >
                    <AppWindow aria-hidden className="size-3.5 shrink-0 text-primary" />
                    <span className="truncate">{btn.text}</span>
                  </button>
                );
              }
              if (btn.kind === "switchInline") {
                return (
                  <button
                    key={btnKey}
                    type="button"
                    data-telegram-inline-btn="switchInline"
                    onClick={(event) => {
                      event.stopPropagation();
                      onSwitchInline(btn.query, btn.samePeer === true);
                    }}
                    className={buttonSurface}
                  >
                    <span className="truncate">{btn.text}</span>
                    <CornerUpRight aria-hidden className="size-3.5 shrink-0 opacity-75" />
                  </button>
                );
              }
              const busy = pendingButtonKey === btnKey;
              return (
                <button
                  key={btnKey}
                  type="button"
                  data-telegram-inline-btn="callback"
                  disabled={pendingButtonKey !== undefined}
                  onClick={(event) => {
                    event.stopPropagation();
                    onCallback(messageId, btn.data, btnKey);
                  }}
                  className={buttonSurface}
                >
                  {busy ? <Spinner size="sm" label={`Running ${btn.text}`} className="size-3.5 shrink-0" /> : null}
                  <span className="truncate">{btn.text}</span>
                </button>
              );
            })}
          </div>
        );
      })}
    </div>
  );
}

/**
 * Collapsible Telegram Bot Reply Keyboard tray (or ForceReply banner) rendered directly above the chat composer.
 */
export function BotReplyKeyboardTray({
  markup,
  collapsed,
  sending,
  onToggleCollapse,
  onDismiss,
  onPressKey,
}: {
  markup: ActiveBotComposerMarkup;
  collapsed: boolean;
  sending: boolean;
  onToggleCollapse: () => void;
  onDismiss: () => void;
  onPressKey: (text: string) => void;
}) {
  if (markup.kind === "forceReply") {
    return (
      <div
        data-alpha-telegram-force-reply=""
        className="mx-auto flex w-full max-w-(--breakpoint-md) shrink-0 items-center justify-between gap-2 border-t border-border/60 bg-secondary/50 px-3 py-1.5 text-xs text-muted-foreground"
      >
        <span className="truncate">
          {markup.placeholder ?? "Bot is waiting for your reply"}
        </span>
        <Button variant="ghost" size="icon" aria-label="Dismiss reply prompt" className="size-7 shrink-0" onClick={onDismiss}>
          <X aria-hidden className="size-3.5" />
        </Button>
      </div>
    );
  }

  return (
    <div
      data-alpha-telegram-reply-keyboard=""
      className="mx-auto flex w-full max-w-(--breakpoint-md) shrink-0 flex-col border-t border-border/60 bg-secondary/45 px-3 py-1.5"
    >
      <div className="flex items-center justify-between gap-2">
        <button
          type="button"
          aria-expanded={!collapsed}
          onClick={onToggleCollapse}
          className={cn(
            focusRing,
            "inline-flex items-center gap-1.5 rounded-md px-1.5 py-1 text-xs font-medium text-muted-foreground transition-colors duration-fast ease-standard hover:text-foreground",
          )}
        >
          <Keyboard aria-hidden className="size-3.5 text-primary" />
          <span>Bot keyboard</span>
          {collapsed ? <ChevronUp aria-hidden className="size-3.5" /> : <ChevronDown aria-hidden className="size-3.5" />}
        </button>
        <Button
          variant="ghost"
          size="icon"
          aria-label="Hide bot keyboard"
          className="size-7 shrink-0 text-muted-foreground hover:text-foreground"
          onClick={onDismiss}
        >
          <X aria-hidden className="size-3.5" />
        </Button>
      </div>
      {!collapsed ? (
        <div role="group" aria-label="Bot reply keyboard" className="mt-1.5 flex max-h-44 flex-col gap-1.5 overflow-y-auto overscroll-contain pb-0.5">
          {keyedReplyRows(markup.messageId, markup.rows).map((row) => (
            <div key={row.key} className="flex items-stretch gap-1.5">
              {row.buttons.map((item) => (
                <button
                  key={item.key}
                  type="button"
                  disabled={sending}
                  onClick={() => onPressKey(item.label)}
                  className={cn(
                    focusRing,
                    "min-h-10 min-w-0 flex-1 truncate rounded-xl border border-border/70 bg-background px-3 py-2 text-sm font-medium text-foreground transition-colors duration-fast ease-standard hover:bg-accent active:bg-accent disabled:opacity-50",
                  )}
                >
                  {item.label}
                </button>
              ))}
            </div>
          ))}
        </div>
      ) : null}
    </div>
  );
}

function keyedReplyRows(messageId: number, rows: readonly (readonly string[])[]): ReadonlyArray<{
  readonly key: string;
  readonly buttons: ReadonlyArray<{ readonly key: string; readonly label: string }>;
}> {
  const rowCounts = new Map<string, number>();
  return rows.map((row) => {
    const rawRow = row.join("|");
    const rowSeen = (rowCounts.get(rawRow) ?? 0) + 1;
    rowCounts.set(rawRow, rowSeen);
    const rowKey = `rk:${messageId}:${rawRow}:${rowSeen}`;
    const btnCounts = new Map<string, number>();
    const buttons = row.map((label) => {
      const btnSeen = (btnCounts.get(label) ?? 0) + 1;
      btnCounts.set(label, btnSeen);
      return { key: `${rowKey}:${label}:${btnSeen}`, label };
    });
    return { key: rowKey, buttons };
  });
}

/**
 * Popover tray of `/` bot commands shown above the composer when toggled or when typing a `/` prefix.
 */
export function BotCommandMenu({
  commands,
  open,
  filterQuery,
  onSelect,
  onClose,
}: {
  commands: readonly TelegramBotCommand[];
  open: boolean;
  filterQuery: string;
  onSelect: (command: TelegramBotCommand) => void;
  onClose: () => void;
}) {
  if (!open || commands.length === 0) return null;
  const needle = filterQuery.trim().replace(/^\/+/u, "").toLowerCase();
  const matches = needle === ""
    ? commands
    : commands.filter((one) => one.command.toLowerCase().includes(needle) || one.description.toLowerCase().includes(needle));
  if (matches.length === 0) return null;

  return (
    <div
      role="region"
      aria-label="Bot commands"
      data-alpha-telegram-bot-commands=""
      className="mx-auto w-full max-w-(--breakpoint-md) shrink-0 px-3 pb-1"
    >
      <div className="flex max-h-52 flex-col overflow-hidden rounded-xl border border-border/70 bg-popover shadow-md">
        <div className="flex items-center justify-between gap-2 border-b border-border/60 px-3 py-1.5">
          <span className="inline-flex items-center gap-1.5 text-xs font-semibold text-muted-foreground">
            <Terminal aria-hidden className="size-3.5 text-primary" />
            <span>Commands</span>
          </span>
          <Button
            variant="ghost"
            size="icon"
            aria-label="Close commands menu"
            className="size-7 shrink-0"
            onClick={onClose}
          >
            <X aria-hidden className="size-3.5" />
          </Button>
        </div>
        <ul role="menu" aria-label="Bot command list" className="flex flex-col divide-y divide-border/40 overflow-y-auto overscroll-contain">
          {matches.map((item) => (
            <li key={item.command}>
              <button
                type="button"
                role="menuitem"
                onClick={() => onSelect(item)}
                className={cn(
                  focusRing,
                  "flex min-h-11 w-full items-baseline justify-between gap-3 px-3 py-2 text-left transition-colors duration-fast ease-standard hover:bg-accent active:bg-accent",
                )}
              >
                <span className="shrink-0 font-mono text-sm font-semibold text-primary">/{item.command}</span>
                {item.description !== "" ? (
                  <span className="min-w-0 flex-1 truncate text-xs text-muted-foreground">{item.description}</span>
                ) : null}
              </button>
            </li>
          ))}
        </ul>
      </div>
    </div>
  );
}
