import { Archive, Check, ChevronLeft, Ellipsis, Mail, MailOpen, Plus, RotateCw, Search, Star, Trash2 } from "lucide-react";
import { type ReactNode, type RefCallback, useCallback, useRef } from "react";
import { cn, focusRing } from "../../lib/cn.ts";
import { Button } from "../Button.tsx";
import { Menu, MenuContent, MenuItem, MenuTrigger } from "../Menu.tsx";
import { Screen } from "../Screen.tsx";
import { InboxFolderBar, type InboxFolderBarProps, inboxFolders } from "./InboxFolderBar.tsx";
import { InboxList, type InboxListProps } from "./InboxList.tsx";
import { InboxListState, type InboxListStateKind } from "./InboxListState.tsx";
import { InboxNotice, type InboxNoticeKind } from "./InboxNotice.tsx";
import { InboxSearchBar, type InboxSearchBarProps } from "./InboxSearchBar.tsx";

const actionChip = cn(
  focusRing,
  "min-h-11 shrink-0 rounded-action bg-secondary px-3 text-caption whitespace-nowrap text-secondary-foreground disabled:opacity-50 aria-pressed:bg-foreground aria-pressed:font-semibold aria-pressed:text-background",
);

/** What an empty folder says, as develop's list words it: Starred, All mail and Spam read as a search. */
const emptyIn = {
  incoming: "empty", sent: "emptySent", archived: "emptyArchive", trashed: "emptyTrash", drafts: "emptyDrafts", starred: "noResults", allMail: "noResults", spam: "noResults",
} as const satisfies Record<InboxListScreenProps["folder"], InboxListStateKind>;

export type InboxListScreenProps = Pick<InboxListProps, "rows" | "loading" | "onLoadMore" | "thinLoadMore" | "loadingMore"> &
  Pick<InboxFolderBarProps, "folder" | "unavailable"> &
  Pick<InboxSearchBarProps, "onSearch"> &
  {
    /** Reviews archiving the messages chosen; offered only where the grant allows changing the mailbox. */
    onArchive?: () => void;
    /** Reviews moving the messages chosen to Trash; offered only where the grant allows changing the mailbox. */
    onTrash?: () => void;
    /** Reviews putting the messages chosen back where they were, in Archive or Trash; offered only there. */
    onRestore?: () => void;
    /** The selected account can change tags on the mail it shows. */
    labelChanges?: boolean;
    /** Reviews adding stars, or removing them from the Starred folder. */
    onStar?: () => void;
    /** Reviews marking the chosen messages as read. */
    onMarkRead?: () => void;
    /** Reviews marking the chosen messages as unread. */
    onMarkUnread?: () => void;
    /** Reviews deleting selected local drafts, only in Drafts. */
    onDeleteDrafts?: () => void;
    /** Chooses every message the list shows; offered while some shown are not chosen. */
    onChooseAll?: () => void;
    /** The address of the account whose mail is shown. */
    account?: string;
    /** Returns from Inbox to the apps. */
    onBack?: () => void;
    /** Inbox is the launcher's first page: the open search then draws no Back and its pill runs the full width, as v119 did there. */
    launcher?: boolean;
    /** Whether the list header holds its search field. */
    searching?: boolean;
    /** The search of the list shown; the field shows what is typed over it until it changes. */
    search: string;
    /** Called with the search text as it is typed. */
    onSearchChange: (value: string) => void;
    /** Opens the search field; offered when the folder can be searched. */
    onOpenSearch?: () => void;
    /** Closes the search and returns to the unfiltered folder. */
    onCloseSearch?: () => void;
    thinSearch?: { readonly to: "inbox-search"; readonly navigate: RefCallback<HTMLButtonElement> }
      | { readonly to: "inbox-list"; readonly navigate: RefCallback<HTMLButtonElement>; readonly form: RefCallback<HTMLDivElement>; readonly clear: RefCallback<HTMLButtonElement> };
    /** Called with the folder chosen; offered only where mail can be read. */
    onChooseFolder?: InboxFolderBarProps["onChoose"];
    thinChooseFolder?: InboxFolderBarProps["thinChoose"];
    /** Binds an item in the More folders menu to its mailbox and resulting list. */
    thinMenuChoice?: InboxFolderBarProps["thinMenuChoice"];
    /** What the list is in need of telling: saved, out of date, missing newer mail, or access withdrawn. */
    notice?: InboxNoticeKind;
    /** Does the one thing the notice offers, such as reading the list again. */
    onNoticeAction?: () => void;
    thinRetry?: RefCallback<HTMLButtonElement> | undefined;
    /** Why there is no list to show: shown in its place when there are no rows. */
    state?: InboxListStateKind;
    /** Does what the state asks, such as signing in or connecting Gmail. */
    onStateAction?: () => void;
    /** How many messages are chosen; while selecting, the title counts them. */
    chosen?: number;
    /** Puts the list in selection mode, so each row chooses a message. */
    onStartSelection?: () => void;
    /** Leaves selection mode and clears any choices. */
    onFinishSelection?: () => void;
    /** Clears the choices while staying in selection mode. */
    onClearSelection?: () => void;
    /** Reads the first page again; offered while mail can be read and no read is under way. */
    onRefresh?: () => void;
    /** Binds the real Mail options button and Refresh item on a current standalone folder. */
    thinOptions?: { readonly open: RefCallback<HTMLButtonElement>; readonly refresh: RefCallback<HTMLDivElement> } | undefined;
    /** Starts a new message; offered once an account is chosen. */
    onCompose?: () => void;
    composeLayer?: string;
    /** The accounts mail can be read from; with more than one, each is a chip under the folders that shows its mail. */
    accounts?: { id: string; email: string }[];
    /** Shows the mail of the account chosen among `accounts`. */
    onChooseAccount?: (id: string) => void;
    /** Starts connecting another Google account to Inbox. */
    onAddAccount?: () => void;
    /** Account picker rendered directly in the body before a mailbox is chosen, replacing the list and top account chips. */
    chooser?: ReactNode;
    /** The drafts set aside, each offered as "Open local draft" under the folders, which brings it back as it was left. */
    aside?: { id: string; onOpen?: () => void }[];
  };

/** v119 45f6bed30 prototype/template.html:874 and prototype.css:13: on the launcher the list header is 56px tall, 20px in from the left with no Back, and its actions are 44px. */
const launcherHeader = cn(
  "in-data-[alpha-launcher]:[&>header]:min-h-14 in-data-[alpha-launcher]:[&>header:not(:has(>button[aria-label^=Back]))]:pl-5",
  "in-data-[alpha-launcher]:[&>header>button[aria-label]:not([aria-label^=Back])]:size-11 in-data-[alpha-launcher]:[&>header>button[aria-label]:not([aria-label^=Back])]:min-w-11",
);

/** v119 45f6bed30 prototype/template.html:887-893: the search header is 56px tall and 16px in on both sides, with a 40px Clear; on the launcher it has no Back and its pill runs the full width. */
const searchHeader = "[&>header]:min-h-14 [&>header]:px-4 [&>header_button[aria-label^=Clear]]:size-10 [&>header_button[aria-label^=Clear]]:min-w-10";

/**
 * The Inbox screen: the folder's messages for one account and search, with its folders, search, what is chosen, the
 * saved-list and access notices, and the way to compose, refresh, choose an account and read further back.
 *
 * @model spec/app/inbox/index.md
 */
export function InboxListScreen({
  account, onBack, launcher = false, folder, unavailable, onChooseFolder, thinChooseFolder, thinMenuChoice, searching = false, search, onSearchChange, onSearch, onOpenSearch, onCloseSearch, thinSearch, thinLoadMore,
  notice, onNoticeAction, thinRetry, state, onStateAction, chosen = 0, onStartSelection, onFinishSelection, onClearSelection,
  onArchive, onTrash, onRestore, labelChanges = false, onStar, onMarkRead, onMarkUnread, onDeleteDrafts, onChooseAll, onRefresh, thinOptions, onCompose, composeLayer, accounts = [], onChooseAccount, onAddAccount, chooser, aside = [], rows, loading, onLoadMore, loadingMore,
}: InboxListScreenProps) {
  const focusSearchAfterCloseRef = useRef(false);
  const opening = thinSearch?.to === "inbox-search" ? thinSearch.navigate : undefined;
  const activeSearch = searching && thinSearch?.to === "inbox-list" ? thinSearch : undefined;
  const attachSearchButton = useCallback((button: HTMLButtonElement | null) => {
    if (button && focusSearchAfterCloseRef.current) {
      focusSearchAfterCloseRef.current = false;
      button.focus();
    }
    return opening?.(button);
  }, [opening]);
  const closeSearch = () => {
    focusSearchAfterCloseRef.current = true;
    onCloseSearch?.();
  };
  const asksSignIn = state === "signedOut" || state === "leaseNeeded";
  const emptyState = state === "empty" ? emptyIn[folder] : asksSignIn && searching ? "searchPrompt" : state;
  const compose = asksSignIn ? undefined : onCompose;
  const hasAccount = account !== undefined;
  const hasOptions = hasAccount || Boolean(onStartSelection || onFinishSelection || onRefresh || loading || onAddAccount);
  const withheldOptions = thinOptions === undefined ? undefined : "";
  const actions = (
    <>
      <Button
        data-story='spec/app/inbox/index.md, "Story: See my mail"' data-quint="openSearch"
        variant="ghost" size="icon" aria-label="Search email" data-alpha-thin-control={opening ? "inbox-search" : undefined}
        disabled={!onOpenSearch} onClick={onOpenSearch} ref={attachSearchButton}><Search aria-hidden className="size-5" /></Button>
      {!asksSignIn ? <Button
        data-story='spec/app/inbox/drafts.md, "Story: Write a message"' data-quint="compose"
        variant="ghost" size="icon" aria-label="Compose" data-alpha-thin-control={compose ? composeLayer : undefined} disabled={!compose} onClick={compose}><Plus aria-hidden className="size-5" /></Button> : null}
      {hasOptions ? (
        <Menu>
          <MenuTrigger asChild><Button variant="ghost" size="icon" aria-label="Mail options" ref={thinOptions?.open}
            data-alpha-thin-control={thinOptions === undefined ? undefined : "inbox-options"}><Ellipsis aria-hidden /></Button></MenuTrigger>
          <MenuContent className="min-w-52" aria-label={thinOptions === undefined ? undefined : "Mail options"}
            data-alpha-thin-layer={thinOptions === undefined ? undefined : "inbox-options"}>
            {onRefresh || loading ? (
              <MenuItem ref={thinOptions?.refresh} data-alpha-thin-control={thinOptions === undefined ? undefined : "inbox-list"}
                disabled={!onRefresh} aria-busy={loading || undefined} onSelect={onRefresh}>
                <RotateCw aria-hidden className={cn("size-5.5", loading && "motion-safe:animate-spin")} />
                Refresh
              </MenuItem>
            ) : null}
            <MenuItem disabled={!onStartSelection && !onFinishSelection} data-screen-withheld={withheldOptions} onSelect={onFinishSelection ?? onStartSelection}><Check aria-hidden className="size-5.5" />{onFinishSelection ? "Finish selection" : folder === "drafts" ? "Select drafts" : "Select emails"}</MenuItem>
            {onAddAccount ? (
              <MenuItem data-screen-withheld={withheldOptions} onSelect={onAddAccount}><Plus aria-hidden className="size-5.5" />Add another Google account</MenuItem>
            ) : null}
            {onFinishSelection ? (
              <>
                <MenuItem disabled={!onChooseAll && !onClearSelection} onSelect={onChooseAll ?? onClearSelection}><Check aria-hidden className="size-5.5" />{onChooseAll || !onClearSelection ? "Select all shown" : "Deselect all"}</MenuItem>
                {folder === "drafts" ? (
                  <MenuItem disabled={!onDeleteDrafts} onSelect={onDeleteDrafts}><Trash2 aria-hidden className="size-5.5" />Delete drafts</MenuItem>
                ) : folder === "archived" || folder === "trashed"
                  ? <MenuItem disabled={!onRestore} onSelect={onRestore}><Archive aria-hidden className="size-5.5" />{folder === "trashed" ? "Restore from Trash" : "Restore to Inbox"}</MenuItem>
                  : <MenuItem disabled={!onArchive} onSelect={onArchive}><Archive aria-hidden className="size-5.5" />Archive</MenuItem>}
                {folder === "trashed" || folder === "drafts" ? null : <MenuItem disabled={!onTrash} onSelect={onTrash}><Trash2 aria-hidden className="size-5.5" />Move to Trash</MenuItem>}
                {labelChanges && folder !== "drafts" ? <>
                  <MenuItem disabled={!onStar} onSelect={onStar}><Star aria-hidden className="size-5.5" />{folder === "starred" ? "Remove stars" : "Star"}</MenuItem>
                  <MenuItem disabled={!onMarkRead} onSelect={onMarkRead}><MailOpen aria-hidden className="size-5.5" />Mark as read</MenuItem>
                  <MenuItem disabled={!onMarkUnread} onSelect={onMarkUnread}><Mail aria-hidden className="size-5.5" />Mark as unread</MenuItem>
                </> : null}
              </>
            ) : null}
          </MenuContent>
        </Menu>
      ) : null}
    </>
  );
  return (
    <Screen
      ref={activeSearch?.form} data-alpha-thin-layer={activeSearch ? "inbox-search" : undefined}
      title={chosen > 0 || onFinishSelection ? `${chosen} selected` : inboxFolders[folder]}
      leading={(searching && !launcher) || (!searching && onBack) ? <Button variant="ghost" size="icon" aria-label={searching ? "Back to inbox" : "Back to apps"}
        data-alpha-thin-control={activeSearch?.to} ref={activeSearch?.navigate} onClick={searching ? closeSearch : onBack}><ChevronLeft aria-hidden className="size-5.5" /></Button> : undefined}
      titleControl={searching ? <InboxSearchBar key={`${account ?? ""}/${folder}`} value={search} onValueChange={onSearchChange} onSearch={onSearch}
        onClose={closeSearch} focusOnOpen thin={activeSearch !== undefined} thinClear={activeSearch?.clear} /> : undefined}
      actions={searching ? undefined : actions}
      className={cn("@container [&_main>div]:gap-0 [&_main>div]:pt-1 in-data-[alpha-wide]:[&>header]:max-w-none", searching ? searchHeader : launcherHeader)}
    >
      {!searching && hasAccount && !asksSignIn ? <InboxFolderBar folder={folder} unavailable={unavailable} onChoose={onChooseFolder} thinChoose={thinChooseFolder} thinMenuChoice={thinMenuChoice} /> : null}
      {!searching && !chooser && (aside.length > 0 || accounts.length > 1) ? (
        <div role="group" aria-label="Mail actions" className="-mx-4 flex touch-pan-x gap-2 overflow-x-auto px-5 pb-2">
          {aside.map(({ id, onOpen }) => (
            <button key={id} type="button" disabled={!onOpen} onClick={onOpen} className={actionChip}>Open local draft</button>
          ))}
          {accounts.length > 1 ? accounts.map(({ id, email }) => (
            <button key={id} type="button" aria-label={email} aria-pressed={email === account} disabled={!onChooseAccount} onClick={() => onChooseAccount?.(id)} className={actionChip}>{email}</button>
          )) : null}
          {accounts.length > 1 && onAddAccount ? (
            <button key="add-account" type="button" onClick={onAddAccount} className={actionChip}>Add another Google account</button>
          ) : null}
        </div>
      ) : null}
      {notice ? <InboxNotice kind={notice} onAction={onNoticeAction} thinRetry={notice === "unreachable" ? thinRetry : undefined} plain /> : null}
      {chooser ? <div className="pt-2">{chooser}</div>
        : rows.length === 0 && loading ? <InboxListState kind="loading" />
        : emptyState && rows.length === 0 ? <InboxListState kind={emptyState} onAction={onStateAction} thinRetry={notice === "unreachable" ? undefined : thinRetry} />
        : <InboxList rows={rows} searching={searching} loading={loading} onLoadMore={onLoadMore} thinLoadMore={thinLoadMore} loadingMore={loadingMore} />}
    </Screen>
  );
}
