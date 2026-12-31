// spec/app/contacts/index.md, "Story: Browse my contacts"; spec/app/contacts/index.md, "Story: Give Alpha access to my contacts"; spec/app/contacts/index.md, "Story: Look at one contact"; spec/app/contacts/index.md, "Story: Add or change a contact"; spec/app/contacts/index.md, "Story: Delete a contact"; spec/app/contacts/index.md, "Story: Know what happened to my change"
import { Alert, AppHeader, AssistantChatActions, Avatar, Banner, Button, Chip, EmptyState, Input, ListGroup, ListRow, Spinner, Tabs, TabsContent, Textarea, cn, dockClearance } from "@repo/ui";
import { Effect, Exit, type ManagedRuntime } from "effect";
import { CONTACT_MAX_ADDRESS, CONTACT_MAX_NAME, CONTACT_MAX_NOTES, CONTACT_MAX_NUMBER, type ContactDetail } from "@elizaos/os-bridges";
import { Check, ChevronDown, ChevronLeft, MessageSquare, Minus, Pencil, Plus, Trash2, Users, X, createLucideIcon } from "lucide-react";
import { memo, use, useCallback, useMemo, useRef, type RefCallback } from "react";
import { Machine as ContactsMachine } from "../../gen/app__contacts.effect.vibe";
import { type Contacts as ContactsState, type Part, type Reach, accessNeeded, canLoadMore, canOpenContact, clearFilter, listFailed, listedEmpty, loadMore, maxEach, noMatches, openContact, pending, readable, refresh, refused, shown, uncertain } from "../../gen/app__contacts.ts";
import { useMachine as useContacts } from "../../gen/app__contacts.react.ts";
import type { Machine as PhoneMachine, Tab } from "../../gen/app__phone.effect.vibe";
import { clear } from "../../gen/app__phone.ts";
import { useMachine as usePhone } from "../../gen/app__phone.react.ts";
import type { Machine as VoicemailMachine } from "../../gen/app__phone__voicemail.effect.vibe";
import type { Voicemail } from "../../gen/app__phone__voicemail.ts";
import { useMachine as useVoicemail } from "../../gen/app__phone__voicemail.react.ts";
import { useMachine as useShell } from "../../gen/app__shell.react.ts";
import type { Shell } from "../../gen/app__shell.ts";
import { Machine as ShellMachine } from "../../gen/app__shell.effect.vibe";
import { contactChatActionsId } from "../assistant/contact-chat-id.ts";
import { attachFromContact, searchFromContact } from "../assistant/contact-search.ts";
import { isScreenTargetProtected, reportScreenPress, screenFullyVisible, seeScreen } from "../assistant/screen-dom.ts";
import { type Callers, type Dialer, callerInitials, displayNumber, returnPhoneTab } from "../comms/index.vibe";
import { PhoneTabs, telephonyHeader } from "../comms/ui.tsx";
import { type Book, type Form, Rows, blankForm, reachDirect, reviewedContactNames, saveReviewedContact, sheetOf } from "./contacts.vibe";
import { suiteScreenDestination, suiteScreenReview, suiteScreenRowAt } from "../assistant/suite-web-screen.ts";
import type { Device } from "../platform/index.vibe";
import { CommsBar, type CommsServices, useCommsDock } from "../comms/ui.tsx";
import { emailFieldLabel, emailLabel, emailRemoveLabel, phoneFieldLabel, phoneLabel, phoneRemoveLabel } from "./labels.ts";
import { type Alpha, shallow, useStore } from "../runtime/ui.tsx";
import { StandaloneView } from "../surface.ts";
import { AppBack, useFirstPageBack } from "../shell/ui.tsx";
import { Layers, Over, Under } from "../shell/ui.tsx";

export interface ContactsProps {
  /** Provides Contacts' machine, resident, Phone's, for whether a call may be an emergency call, and what Contacts counts. */
  runtime: ManagedRuntime.ManagedRuntime<ContactsMachine | PhoneMachine | VoicemailMachine | Rows | CommsServices | Device | Callers | Dialer, unknown>;
}

const whole = (state: ContactsState | undefined) => state;
/** Whether two states differ only in the form's counts, which only the Editor shows: typing there draws nothing else again. @throws {never} */
const outsideTheForm = (previous: ContactsState | undefined, next: ContactsState | undefined) =>
  previous === next || previous !== undefined && next !== undefined && shallow({ ...previous, sheet: next.sheet, dirty: next.dirty }, next);
const shellOf = (shell: Shell | undefined) => shell && { fromPhone: shell.trail.at(-2) === "Phone", route: shell.route };
const unheardOf = (voicemail: Voicemail | undefined) => (voicemail?.unheard ?? 0) > 0;
const rowsOf = (book: Book) => book.rows;
const soughtOf = (book: Book) => book.sought;
const cardOf = (book: Book) => book.card;
const staleRecord = (book: Book) => book.problem === "stale" || book.problem === "not-found";
const visitOfList = (state: ContactsState) => JSON.stringify([state.list.ticket, state.chip, state.sought]);
const idleList = (state: ContactsState) => readable(state) && state.form === "Shut"
  && !state.opened && !state.brought && !state.confirming && !pending(state) && !uncertain(state);
const ordinaryList = (state: ContactsState) => idleList(state) && state.list.status === "Loaded";
const unfilteredGrantedList = (state: ContactsState) => idleList(state) && state.access.grant === "Granted"
  && !state.sought && state.chip === "Everyone";
const returnsToKeptList = (state: ContactsState) => readable(state) && shown(state) && state.list.status === "Loaded"
  && state.form === "Shut" && !state.brought && !state.confirming && !pending(state) && !uncertain(state);
const maxContactPosition = 999_999_999;
type ListedContact = Book["rows"][number];

/** What Contacts counts, as the screens read it: told of each change. */
function useBook(runtime: ContactsProps["runtime"]) {
  return useMemo(() => runtime.runSync(Effect.map(Rows, (rows) => rows.book)), [runtime]);
}

const avatarTints = [
  "bg-alpha/15 text-alpha",
  "bg-ok/15 text-ok",
  "bg-warn/15 text-warn",
  "bg-info/15 text-info",
  "bg-call/15 text-call",
  "bg-secondary text-foreground",
] as const;

function contactAvatarTint(seed: string): string {
  let hash = 0;
  for (let index = 0; index < seed.length; index += 1) {
    hash = (hash * 31 + seed.charCodeAt(index)) | 0;
  }
  return avatarTints[Math.abs(hash) % avatarTints.length] ?? avatarTints[0];
}

function contactPhotoSrc(record: unknown): string | undefined {
  if (typeof record !== "object" || record === null) return undefined;
  const candidate = record as { readonly avatarUrl?: unknown; readonly photoUri?: unknown; readonly photoThumbnailUri?: unknown };
  for (const raw of [candidate.avatarUrl, candidate.photoUri, candidate.photoThumbnailUri]) {
    if (typeof raw === "string" && raw.trim() !== "") return raw.trim();
  }
  return undefined;
}

/** One contact in the list, drawn again only when what it shows changes. */
const ContactRow = memo(function ContactRow({ id, name, photoSrc, primaryPhone, enabled, open, onQuickReach, position, bind }: {
  id: string;
  name: string;
  photoSrc?: string;
  primaryPhone?: string;
  enabled: boolean;
  open: (id: string, button: HTMLButtonElement, trusted: boolean) => void;
  onQuickReach?: (how: Reach, number: string) => void;
  position?: number;
  bind?: RefCallback<HTMLButtonElement>;
}) {
  const label = position !== undefined && bind !== undefined ? `Open contact in position ${position + 1}` : undefined;
  const tint = contactAvatarTint(name || id);
  const stopBubble = (event: { stopPropagation: () => void }) => event.stopPropagation();
  return (
    <>
      <ListRow
        aria-label={name}
        data-alpha-contacts-row=""
        data-alpha-suite-row={position === undefined ? undefined : ""}
        data-screen-label={label}
        data-alpha-suite-control={label === undefined ? undefined : "contacts-detail"}
        ref={bind}
        title={<span className="block truncate font-semibold">{name}</span>}
        className="min-h-15 gap-3 py-1.5 pr-2 pl-5 [contain-intrinsic-size:auto_3.75rem] [content-visibility:auto]"
        leading={<Avatar name={name} src={photoSrc} className={cn("size-11 text-base font-bold", tint)} />}
        disabled={!enabled}
        onClick={(event) => open(id, event.currentTarget, event.isTrusted)}
      />
      {primaryPhone !== undefined && onQuickReach !== undefined ? (
        <div
          className="flex shrink-0 items-center gap-0.5 pr-3"
          data-alpha-contacts-quick-actions=""
          onPointerDown={stopBubble}
          onClick={stopBubble}
        >
          <Button
            variant="ghost"
            size="icon"
            className="size-9 rounded-full text-muted-foreground hover:text-foreground"
            aria-label={`Call ${name}`}
            onPointerDown={stopBubble}
            onClick={(event) => { event.stopPropagation(); onQuickReach("Call", primaryPhone); }}
          >
            <PhoneGlyph className="size-4.5" aria-hidden />
          </Button>
          <Button
            variant="ghost"
            size="icon"
            className="size-9 rounded-full text-muted-foreground hover:text-foreground"
            aria-label={`Message ${name}`}
            onPointerDown={stopBubble}
            onClick={(event) => { event.stopPropagation(); onQuickReach("Message", primaryPhone); }}
          >
            <MessageSquare className="size-4.5" aria-hidden />
          </Button>
        </div>
      ) : <span aria-hidden />}
    </>
  );
});

function bindListedContactOpen(input: {
  readonly runtime: ContactsProps["runtime"];
  readonly book: ReturnType<typeof useBook>;
  readonly listed: readonly ListedContact[];
  readonly positions: ReadonlyMap<ListedContact, number>;
  readonly route: number | undefined;
  readonly listBodyVisit: string | undefined;
  readonly listSource: { readonly route: number | undefined; readonly listed: readonly ListedContact[]; readonly visit: string };
  readonly listedPressesRef: { readonly current: WeakMap<HTMLButtonElement, () => void> };
  readonly button: HTMLButtonElement | null;
  readonly row: ListedContact;
  readonly position: number;
}) {
  const { runtime, book, listed, positions, route, listBodyVisit, listSource, listedPressesRef, button, row, position } = input;
  if (button === null) return undefined;
  const release = suiteScreenDestination(button, () => {
    const list = button.closest("[data-alpha-suite-layer='contacts-list']");
    const body = button.closest("[data-alpha-contacts-list-body]");
    if (list === null || body === null || route === undefined) return undefined;
    const read = () => runtime.runSync(Effect.flatMap(ContactsMachine, (machine) => machine.get()));
    const before = read();
    const held = book.snapshot();
    const sameList = (latest: ContactsState) => {
      const liveShell = runtime.runSync(Effect.flatMap(ShellMachine, (machine) => machine.get()));
      const kept = book.snapshot();
      return liveShell.route === route && liveShell.trail.at(-1) === "Contacts" && liveShell.trail.at(-2) !== "Phone"
        && latest.list.status === "Loaded" && visitOfList(latest) === listBodyVisit && shallow(latest.access, before.access)
        && kept.rows === held.rows && kept.rows.length === latest.rows && kept.sought === held.sought && kept.next === held.next
        && list.contains(body);
    };
    const current = (latest: ContactsState) => sameList(latest) && ordinaryList(latest) && canOpenContact(latest, row.id)
      && body.getAttribute("data-alpha-contacts-list-body") === listBodyVisit && held.rows === listed
      && positions.get(row) === position && !button.disabled && button.ownerDocument.visibilityState === "visible"
      && !isScreenTargetProtected(button) && suiteScreenRowAt(body, button, position);
    if (!current(before)) return undefined;
    const ticket = openContact(before, row.id).state.card.ticket;
    let accepted = false;
    listedPressesRef.current.set(button, () => {
      void runtime.runPromiseExit(Effect.flatMap(ContactsMachine, (machine) => machine.send({ type: "openContact", contact: row.id }, current)))
        .then((result) => { accepted = Exit.isSuccess(result); });
    });
    return (drawn) => {
      if (!accepted || drawn !== list || drawn.getAttribute("data-alpha-suite-layer") !== "contacts-detail") return false;
      const latest = read();
      const back = drawn.querySelector<HTMLButtonElement>('[data-alpha-contact-detail] button[aria-label="Back to contacts"][data-alpha-suite-control="contacts-list"]');
      return sameList(latest) && returnsToKeptList(latest) && latest.contact === row.id && latest.card.ticket === ticket
        && book.snapshot().card?.id === row.id && back !== null && !back.disabled && !isScreenTargetProtected(back) && screenFullyVisible(back);
    };
  }, listSource, "read");
  return () => { listedPressesRef.current.delete(button); release(); };
}

/**
 * Contacts: the list, one contact as the phone holds it, and the form. Call and Message
 * open Phone or Messages with the number filled in; nothing is dialled or sent here.
 * @model spec/app/contacts/index.md
 */
export function Contacts({ runtime, alpha }: ContactsProps & { alpha: Alpha }) {
  const contacts = useContacts(runtime, whole, outsideTheForm);
  const phone = usePhone(runtime).state;
  const unheard = useVoicemail(runtime, unheardOf).state;
  const returningRef = useRef<{ tab: Tab } | undefined>(undefined);
  const retryGuardRef = useRef<((latest: ContactsState) => boolean) | undefined>(undefined);
  const moreGuardRef = useRef<((latest: ContactsState) => boolean) | undefined>(undefined);
  const listedPressesRef = useRef(new WeakMap<HTMLButtonElement, () => void>());
  const shell = useShell(runtime, shellOf, shallow).state;
  const firstPageBack = useFirstPageBack(alpha);
  const standalone = use(StandaloneView) === "Contacts";
  const book = useBook(runtime);
  const listed = useStore(book, rowsOf);
  const sought = useStore(book, soughtOf);
  const opened = useStore(book, cardOf);
  const stale = useStore(book, staleRecord);
  const { send } = contacts;
  const open = useCallback((id: string, button: HTMLButtonElement, trusted: boolean) => {
    const prepared = trusted ? undefined : listedPressesRef.current.get(button);
    listedPressesRef.current.delete(button);
    if (prepared !== undefined) { prepared(); return; }
    runtime.runSync(Effect.flatMap(Rows, (rows) => rows.set({ card: undefined })));
    void send({ type: "openContact", contact: id });
  }, [runtime, send]);
  const groups = useMemo(() => {
    const grouped = Object.groupBy(listed, ({ name }) => {
      const letter = name.trim().charAt(0).normalize("NFD").charAt(0).toUpperCase();
      return /^[A-Z]$/.test(letter) ? letter : "#";
    });
    return Object.entries(grouped)
      .sort(([left], [right]) => Number(left === "#") - Number(right === "#") || left.localeCompare(right))
      .map(([letter, rows]) => [letter, rows?.toSorted((left, right) => left.name.localeCompare(right.name))] as const);
  }, [listed]);
  const positions = useMemo(() => new Map<ListedContact, number>(
    groups.flatMap(([, rows]) => rows ?? []).map((row, index) => [row, index]),
  ), [groups]);
  const route = shell?.route;
  const quickReach = useCallback((how: Reach, number: string) => { if (route !== undefined) void runtime.runPromiseExit(reachDirect(how, number, route)); }, [route, runtime]);
  const observedList = contacts.state === undefined ? "" : visitOfList(contacts.state);
  const listSource = useMemo(() => ({ route, listed, visit: observedList }), [route, listed, observedList]);
  if (contacts.cause) return <Alert variant="destructive" className="m-4">Couldn’t open Contacts</Alert>;
  const { state, can } = contacts;
  if (!state || !phone) return <section aria-label="Contacts" aria-busy className="flex min-h-0 flex-1 flex-col">
    <AppHeader title="Contacts" className={telephonyHeader} leading={<AppBack alpha={alpha} firstPage label="Back to apps" />} />
  </section>;
  const query = state.sought ? sought : "";
  const set = (change: Partial<Book>) => runtime.runSync(Effect.flatMap(Rows, (rows) => rows.set(change)));
  const safe = clear(phone);
  const editing = state.form !== "Shut";
  const fromPhone = shell?.fromPhone ?? false;
  const needsAccess = accessNeeded(state);
  const onList = !state.opened && !editing;
  const staleEdit = standalone && state.form === "Changing" && stale;
  const cardVisit = !fromPhone && !staleEdit && readable(state) && shown(state)
    && !state.brought && !state.confirming && !pending(state) && !uncertain(state)
    && opened !== undefined && opened.id === state.contact
    ? JSON.stringify([state.contact, state.card.ticket, opened.version]) : undefined;
  const contactVisit = state.editable && (standalone || opened?.notes !== undefined) ? cardVisit : undefined;
  const listVisit = visitOfList(state);
  const listLoaded = ordinaryList(state) && listed.length === state.rows ? listVisit : undefined;
  const listBodyVisit = standalone && !fromPhone ? listLoaded : undefined;
  const bindListedOpen = (button: HTMLButtonElement | null, row: ListedContact, position: number) =>
    bindListedContactOpen({ runtime, book, listed, positions, route, listBodyVisit, listSource, listedPressesRef, button, row, position });
  const bindListRead = (
    kind: "refresh" | "loadMore",
    guardRef: { current: ((latest: ContactsState) => boolean) | undefined },
    button: HTMLButtonElement | null,
  ) => {
    const paging = kind === "loadMore";
    const eligible = (latest: ContactsState) => unfilteredGrantedList(latest) && (paging ? canLoadMore(latest) : listFailed(latest));
    const visit = standalone && !fromPhone && eligible(state) ? listVisit : undefined;
    if (!button || visit === undefined) return undefined;
    return suiteScreenDestination(button, () => {
      const list = button.closest("[data-alpha-suite-layer='contacts-list']");
      const notice = button.closest("[role='note']");
      if (!list || (!paging && !notice)) return undefined;
      const read = () => runtime.runSync(Effect.flatMap(ContactsMachine, (machine) => machine.get()));
      const before = read();
      const held = book.snapshot();
      const mountedRows = () => Array.from(list.querySelectorAll("[data-alpha-contacts-list-body] [data-alpha-contacts-row]"));
      const original = paging ? mountedRows() : [];
      const current = (latest: ContactsState) => {
        const visible = book.snapshot();
        return eligible(latest) && visitOfList(latest) === visit && shallow(latest.access, before.access)
          && visible.sought === held.sought && visible.rows === held.rows && visible.next === held.next && list.contains(button);
      };
      if (!current(before) || (paging && (held.next === undefined || listBodyVisit !== visit || original.length !== before.rows))) return undefined;
      const expected = visitOfList((paging ? loadMore(before) : refresh(before)).state);
      guardRef.current = current;
      return (drawn) => {
        const after = read();
        const visible = book.snapshot();
        if (drawn !== list || !ordinaryList(after) || visitOfList(after) !== expected
          || !shallow(after.access, before.access) || visible.sought !== held.sought || visible.rows === held.rows || visible.rows.length !== after.rows
          || drawn.querySelector("[data-alpha-contacts-list-body]")?.getAttribute("data-alpha-contacts-list-body") !== expected) return false;
        if (!paging) return notice?.isConnected === false;
        const drawnRows = new Set(mountedRows());
        return visible.next !== held.next && after.rows > before.rows && drawnRows.size === after.rows
          && held.rows.every((row, index) => visible.rows[index]?.id === row.id) && original.every((row) => drawnRows.has(row));
      };
    }, visit, "read");
  };
  const retryEvent = { type: "refresh" } as const;
  const moreEvent = { type: "loadMore" } as const;
  const thinRetry = standalone && !fromPhone && unfilteredGrantedList(state) && listFailed(state);
  const thinMore = standalone && !fromPhone && unfilteredGrantedList(state) && canLoadMore(state);
  const pressRetry = () => {
    const current = retryGuardRef.current;
    retryGuardRef.current = undefined;
    void runtime.runPromiseExit(Effect.flatMap(ContactsMachine, (machine) => machine.send(retryEvent, current)));
  };
  const pressMore = () => {
    const current = moreGuardRef.current;
    moreGuardRef.current = undefined;
    void runtime.runPromiseExit(Effect.flatMap(ContactsMachine, (machine) => machine.send(moreEvent, current)));
  };
  const clearEvent = { type: "clearFilter" } as const;
  const canClear = can(clearEvent);
  const clearVisit = standalone && !fromPhone && listLoaded !== undefined && query !== "" && canClear
    ? visitOfList(clearFilter(state).state) : undefined;
  const clearFilterRef = (button: HTMLButtonElement | null) => {
    if (!button || clearVisit === undefined) return undefined;
    const currentState = () => runtime.runSync(Effect.flatMap(ContactsMachine, (machine) => machine.get()));
    return suiteScreenDestination(button, () => {
      const list = button.closest("[data-alpha-suite-layer='contacts-list']");
      const before = currentState();
      const held = book.snapshot();
      if (!list || !ordinaryList(before) || visitOfList(before) !== listVisit || held.sought !== query || held.rows !== listed
        || list.getAttribute("data-alpha-contacts-list-loaded") !== listVisit) return undefined;
      return (drawn) => {
        const after = currentState();
        const rows = book.snapshot().rows;
        return drawn === list && !button.isConnected && ordinaryList(after) && visitOfList(after) === clearVisit
          && rows !== held.rows && rows.length === after.rows && drawn.getAttribute("data-alpha-contacts-list-loaded") === clearVisit;
      };
    }, listVisit);
  };
  const backVisit = standalone && !editing && cardVisit !== undefined ? listVisit : undefined;
  const launcherCard = !standalone && !fromPhone && !editing && !state.brought;
  const contactLayer = contactVisit === undefined && backVisit === undefined ? undefined : state.form === "Changing" ? "contacts-edit" : "contacts-detail";
  const phoneTabs = !state.opened && fromPhone;
  const back = firstPageBack ? () => void alpha.back() : undefined;
  const select = (tab: string) => {
    if (tab !== "Recents" && tab !== "Keypad" && tab !== "Voicemail") return;
    if (returningRef.current) { returningRef.current.tab = tab; return; }
    const request: { tab: Tab } = { tab };
    returningRef.current = request;
    void runtime.runPromiseExit(returnPhoneTab(() => request.tab)).then(() => { returningRef.current = undefined; });
  };
  const actions = (
    <>
      {can({ type: "compose" }) && <Button variant="ghost" size="icon" aria-label="New contact" data-alpha-suite-control="contacts-new" onClick={() => { set({ form: blankForm, editBase: undefined, problem: undefined }); void send({ type: "compose" }); }}><Plus className="size-5" /></Button>}
      {can({ type: "composeElsewhere" }) && <Button variant="ghost" size="icon" aria-label="New contact" onClick={() => void send({ type: "composeElsewhere" })}><Plus className="size-5" /></Button>}
    </>
  );
  const header = phoneTabs ? (
    <PhoneTabs title="Contacts" contacts voicemail={phone.voicemail} unheard={unheard} onBack={back} backLabel="Back">{actions}</PhoneTabs>
  ) : (
    <AppHeader title="Contacts" className={telephonyHeader} leading={<AppBack alpha={alpha} firstPage label="Back to apps" />}>{actions}</AppHeader>
  );
  const allow = "my-6 min-h-13 rounded-full bg-foreground px-7 text-lg font-semibold text-background hover:bg-foreground/90 active:bg-foreground/80";
  const bar = !editing ? (
    <CommsBar runtime={runtime}
      person={state.opened && opened !== undefined ? { label: opened.displayName, initials: callerInitials(opened.displayName) } : undefined}
      actions={state.opened && shown(state) && route !== undefined ? <AssistantChatActions placement="comms" triggerId={contactChatActionsId(route, state.contact)}
        onAttach={() => attachFromContact(alpha, route, state.contact)} onSearch={() => searchFromContact(alpha, route, state.contact)} /> : undefined} />
  ) : null;
  const notices = <>
      {pending(state) && <p role="status" className="sr-only">Contact change pending</p>}
      {uncertain(state) && <Banner variant="warn" action={can({ type: "refresh" }) && <Button size="sm" variant="outline" onClick={() => void send({ type: "refresh" })}>Refresh</Button>}>Change unconfirmed</Banner>}
      {needsAccess && (
        <EmptyState title="Contacts access" icon={<Users />}>
          {can({ type: "allow" }) ? <Button className={allow} onClick={() => void send({ type: "allow" })}>Allow</Button>
            : can({ type: "openSettings" }) && <Button className={allow} onClick={() => void send({ type: "openSettings" })}>Open Settings</Button>}
        </EmptyState>
      )}
  </>;
  const editor = editing && <Over><Editor runtime={runtime} standalone={standalone} contactVisit={contactLayer === "contacts-edit" ? contactVisit : undefined} /></Over>;
  const content = (
    <section aria-label="Contacts" data-alpha-suite-layer={onList ? needsAccess ? "contacts-access" : "contacts-list" : contactLayer}
      data-screen-withheld={staleEdit || (standalone && !fromPhone && state.opened && !editing && (state.confirming || pending(state))) ? "" : undefined}
      data-alpha-suite-describe={standalone && !fromPhone && onList ? "" : undefined}
      data-alpha-suite-ready={onList ? listVisit : contactLayer && cardVisit}
      data-alpha-contacts-list-loaded={standalone ? listLoaded : undefined} className="flex min-h-0 flex-1 flex-col">
      <Layers>
        <Under covered={state.opened || editing} data-screen-scrollport={listBodyVisit === undefined ? undefined : ""}
          data-alpha-contacts-kept-list={!standalone && !fromPhone && state.list.status === "Loaded" ? listVisit : undefined} className={dockClearance}>
          {!phoneTabs && header}
          {!state.opened && notices}
          {!state.opened && state.sought && query !== "" && (
            <div className="px-4 pb-2">
              <Chip data-screen-label="Current filter" className="min-w-0 [&>button:first-child]:min-w-0" onClear={canClear ? () => void send(clearEvent) : undefined} clearLabel={`Clear filter ${query}`} clearConsequence="none"
                clearButtonProps={clearVisit === undefined ? { "data-screen-label": "Clear filter" } : {
                  ref: clearFilterRef, "data-screen-label": "Clear filter", "data-consequence": "none",
                  "data-alpha-suite-control": "contacts-list", "data-alpha-suite-ready": clearVisit,
                }}>
                <span className="truncate">{query} · <span className="tabular-nums">{state.rows}</span></span>
              </Chip>
            </div>
          )}
          {can(moreEvent) && <div className="flex shrink-0 justify-center">
            <Button variant="secondary" size="icon" aria-label="More contacts" ref={thinMore ? (button) => bindListRead("loadMore", moreGuardRef, button) : undefined}
              data-alpha-suite-control={thinMore ? "contacts-list" : undefined} onClick={pressMore}><ChevronDown className="size-5" /></Button>
          </div>}
          {state.list.status === "Loading" && state.rows === 0 && <div className="flex justify-center py-8"><Spinner label="Reading contacts" /></div>}
          {listFailed(state) && <Banner variant="destructive" action={can(retryEvent) && (
            <Button size="sm" variant="outline" data-alpha-suite-control={thinRetry ? "contacts-list" : undefined}
              ref={thinRetry ? (button) => bindListRead("refresh", retryGuardRef, button) : undefined} onClick={pressRetry}>Retry</Button>
          )}>Couldn’t load contacts</Banner>}
          {(listedEmpty(state) || noMatches(state)) && <EmptyState icon={<Users />} title={noMatches(state) ? "No matches" : "No contacts"}
            data-alpha-contacts-list-body={listBodyVisit} />}
          {state.rows > 0 && (
            <ListGroup aria-label="Contacts" surface="plain" data-alpha-contacts-list-body={listBodyVisit}>
              {groups.map(([letter, rows]) => (
                <div key={letter} className="grid grid-cols-[minmax(0,1fr)_auto] items-center">
                  {state.rows >= 20 && <h2 className="col-span-full px-6 pt-3 pb-0.5 text-caption font-semibold text-muted-foreground">{letter}</h2>}
                  {rows?.map((row) => {
                    const enabled = can({ type: "openContact", contact: row.id });
                    const position = listBodyVisit === undefined ? undefined : positions.get(row);
                    const primaryPhone = row.phones.find((number) => number.trim() !== "");
                    return <ContactRow key={row.id} id={row.id} name={row.name} photoSrc={contactPhotoSrc(row)} primaryPhone={primaryPhone}
                      enabled={enabled} open={open} onQuickReach={route !== undefined && safe ? quickReach : undefined} position={position}
                      bind={enabled && position !== undefined && position < maxContactPosition ? (button) => bindListedOpen(button, row, position) : undefined} />;
                  })}
                </div>
              ))}
            </ListGroup>
          )}
        </Under>
        {state.opened && <Over inert={editing} aria-hidden={editing || undefined}>
          <div className="flex flex-1 flex-col">{notices}<Card runtime={runtime} safe={safe} route={route}
            contactVisit={contactLayer === "contacts-detail" ? contactVisit : undefined} backVisit={backVisit} launcherCard={launcherCard} /></div>
        </Over>}
        {!fromPhone && editor}
      </Layers>
      {!fromPhone && bar}
    </section>
  );
  if (!fromPhone) return content;
  return (
    <Tabs value="Contacts" onValueChange={(value) => void select(value)} className="relative min-h-0 flex-1 gap-0">
      {phoneTabs && <div className="contents" inert={editing} aria-hidden={editing || undefined}>{header}</div>}
      <TabsContent value="Contacts" className="flex min-h-0 flex-1 flex-col overflow-y-auto">{content}</TabsContent>
      {bar}
      {editor}
    </Tabs>
  );
}

/** The notes glyph of a contact's card, as Alpha's phone draws it. */
const PhoneGlyph = createLucideIcon({ name: "ContactPhone", node: [["path", { key: "phone", d: "M4 4h4l2 5-2 2 5 5 2-2 5 2v4C10 22 2 14 4 4" }]] });
const MailGlyph = createLucideIcon({ name: "ContactMail", node: [["path", { key: "mail", d: "M3 5h18v14H3zM3 5l9 7 9-7" }]] });
const NotesGlyph = createLucideIcon({ name: "NotesGlyph", node: [["path", { key: "page", d: "M4 3h16v18H4zM8 7h8M8 11h8M8 15h5" }]] });

/** One contact as the phone holds it now; compact while Alpha's sheet is open over it. */
function Card({ runtime, safe, route, contactVisit, backVisit, launcherCard }: ContactsProps & {
  safe: boolean; route: number | undefined; contactVisit?: string; backVisit?: string; launcherCard: boolean;
}) {
  const { state, can, send } = useContacts(runtime, whole, outsideTheForm);
  const compact = useCommsDock(runtime).open;
  const book = useBook(runtime);
  const card = useStore(book, cardOf);
  if (!state) return null;
  const close = { type: "closeContact" } as const;
  const launcherBack = launcherCard && route !== undefined && returnsToKeptList(state) && card?.id === state.contact;
  const closeCard = (button: HTMLButtonElement) => {
    if (!launcherBack) { void send(close); return; }
    const page = button.closest("[data-alpha-shell-page]");
    const detail = button.closest('[data-alpha-contacts-card-screen][data-state="open"]');
    const list = page?.querySelector("[data-alpha-contacts-kept-list]");
    if (!page || !detail || !list) { reportScreenPress(button, Promise.resolve(false)); return; }
    const held = book.snapshot();
    const visit = visitOfList(state);
    const inSameList = (latest: ContactsState) => {
      const shell = runtime.runSync(Effect.flatMap(ShellMachine, (machine) => machine.get()));
      const kept = book.snapshot();
      return shell.route === route && shell.trail.at(-1) === "Contacts" && shell.trail.at(-2) !== "Phone"
        && shallow(latest.access, state.access) && latest.rows === state.rows && visitOfList(latest) === visit
        && held.rows === kept.rows && held.rows.length === latest.rows && kept.sought === held.sought && kept.next === held.next
        && page.contains(list) && list.getAttribute("data-alpha-contacts-kept-list") === visit;
    };
    const current = (latest: ContactsState) => returnsToKeptList(latest) && inSameList(latest)
      && latest.contact === state.contact && latest.card.ticket === state.card.ticket && held.card === card && book.snapshot().card === card
      && page.contains(detail) && detail.contains(button);
    const moved = runtime.runPromiseExit(Effect.flatMap(ContactsMachine, (machine) => machine.send(close, current)));
    reportScreenPress(button, moved.then((result) => Exit.isSuccess(result) && (() => {
      const latest = runtime.runSync(Effect.flatMap(ContactsMachine, (machine) => machine.get()));
      const seen = seeScreen(button.ownerDocument);
      return !detail.isConnected && ordinaryList(latest) && inSameList(latest)
        && !list.matches('[inert],[aria-hidden="true"]') && seen?.root === page;
    })));
  };
  const reach = (how: Reach, number: string) => {
    if (route === undefined) return;
    const request = { how, route, contact: state.contact, card: state.card.ticket, number };
    runtime.runSync(Effect.flatMap(Rows, (rows) => rows.set({ reach: request })));
    void send({ type: "reach", how });
  };
  const field = "flex min-h-13.5 items-center gap-4 px-5 py-2";
  const value = "min-w-0 flex-1 text-body leading-detail wrap-anywhere";
  const sub = "shrink-0 text-sm text-muted-foreground";
  const showing = shown(state) && card !== undefined;
  const cardPhoto = contactPhotoSrc(card);
  const cardTint = card ? contactAvatarTint(card.displayName || card.id) : "";
  return (
    <div data-alpha-contact-detail="" data-alpha-contacts-card-screen={launcherCard ? "" : undefined}
      data-state={launcherCard ? launcherBack ? "open" : "closed" : undefined} data-alpha-compact={compact} className="flex flex-1 flex-col">
      <div data-host-chrome="" className="mt-[var(--alpha-safe-top)] flex min-h-11 items-center gap-1 px-2">
        {can({ type: "returnBrought" }) ? <Button variant="ghost" size="icon" aria-label="Back to messages" onClick={() => void send({ type: "returnBrought" })}><ChevronLeft /></Button>
          : can(close) && <Button key={launcherBack ? state.card.ticket : undefined} variant="ghost" size="icon" aria-label="Back to contacts"
            data-alpha-suite-control={backVisit === undefined ? undefined : "contacts-list"} data-alpha-suite-ready={backVisit}
            data-screen-press-receipt={launcherBack ? "" : undefined} onClick={(event) => closeCard(event.currentTarget)}><ChevronLeft /></Button>}
        {compact && showing && <>
          <Avatar name={card.displayName} src={cardPhoto} className={cn("mr-1 size-9 font-display text-sm", cardTint)} />
          <h1 className="min-w-0 flex-1 truncate font-display text-xl font-light">{card.displayName}</h1>
        </>}
        {!(compact && showing) && <span className="flex-1" />}
        {card && can({ type: "amend" }) && <Button variant="ghost" size="icon" aria-label="Edit contact"
          data-alpha-suite-control={contactVisit === undefined ? undefined : "contacts-edit"} data-alpha-suite-ready={contactVisit} onClick={() => {
          runtime.runSync(Effect.flatMap(Rows, (rows) => rows.set({
            editBase: card, problem: undefined,
            form: {
              givenName: card.givenName, familyName: card.familyName,
              phones: card.phoneNumbers.length === 0 ? [""] : card.phoneNumbers.map((one) => one.number),
              emails: card.emailAddresses.length === 0 ? [""] : card.emailAddresses.map((one) => one.address), notes: card.notes ?? "",
            },
          })));
          void send({ type: "amend" });
        }}><Pencil /></Button>}
        {can({ type: "amendElsewhere" }) && <Button variant="ghost" size="icon" aria-label="Edit contact" onClick={() => void send({ type: "amendElsewhere" })}><Pencil /></Button>}
        {can({ type: "askDelete" }) && <Button variant="ghost" size="icon" className="text-hangup" aria-label="Delete contact" onClick={() => void send({ type: "askDelete" })}><Trash2 /></Button>}
      </div>
      {state.confirming && (
        <div role="group" aria-label="Delete contact" data-alpha-contact-confirm="" className="flex shrink-0 gap-2 px-4 pb-2">
          <Button variant="secondary" aria-label="Keep" className="h-11 flex-1 basis-0 px-0" disabled={!can({ type: "keep" })} onClick={() => void send({ type: "keep" })}><X className="size-5" /></Button>
          <Button className="h-11 flex-2 basis-0 bg-hangup text-base text-alpha-foreground hover:bg-hangup/90 active:bg-hangup/80" disabled={!can({ type: "erase", clear: safe })} onClick={() => void send({ type: "erase", clear: safe })}>Delete</Button>
        </div>
      )}
      {state.card.status === "Loading" && <div className="flex justify-center py-8"><Spinner label="Reading contact" /></div>}
      {state.card.status === "Failed" && <Banner variant="destructive">Couldn’t load contact</Banner>}
      {showing && (
        <>
          {!compact && <>
            <Avatar name={card.displayName} src={cardPhoto} className={cn("mt-3 size-28 self-center font-display text-contact-initials font-light", cardTint)} />
            <h1 className="mt-5 px-4 text-center font-display text-contact-name font-light wrap-anywhere">{card.displayName}</h1>
          </>}
          {card.phoneNumbers.length > 0 && <div className={cn("flex", compact ? "flex-wrap justify-start gap-2.5 pr-4 pb-2 pl-15" : "flex-wrap justify-center gap-3.5 px-4 pt-5.5 pb-1")} role="group" aria-label="Contact actions">
            {[...new Set(card.phoneNumbers.map(({ number }) => number))].flatMap((number) => [
              can({ type: "reach", how: "Call" }) && <Button key={`call ${number}`} variant="secondary" size="icon" className={compact ? "size-11" : "size-15"} aria-label={`Call ${number}`} onClick={() => reach("Call", number)}><PhoneGlyph /></Button>,
              can({ type: "reach", how: "Message" }) && <Button key={`message ${number}`} variant="secondary" size="icon" className={compact ? "size-11" : "size-15"} aria-label={`Message ${number}`} onClick={() => reach("Message", number)}><MessageSquare /></Button>,
            ])}
          </div>}
          <div aria-label="Contact details" role="group" className="mx-4 mt-9 rounded-group bg-secondary py-1.5 select-text">
            {card.phoneNumbers.map((phone, at) => (
              // eslint-disable-next-line @eslint-react/no-array-index-key -- The phone can return a duplicated number at distinct positions.
              <div key={`${phone.number}-${at}`} className={field}><PhoneGlyph aria-hidden className="size-5 shrink-0 text-muted-foreground" /><span className={value}>{displayNumber(phone.number)}</span><span className={sub}>{phoneLabel(phone.type)}</span></div>
            ))}
            {card.emailAddresses.map((email, at) => (
              // eslint-disable-next-line @eslint-react/no-array-index-key -- The phone can return a duplicated address at distinct positions.
              <div key={`${email.address}-${at}`} className={field}><MailGlyph aria-hidden className="size-5 shrink-0 text-muted-foreground" /><span className={value}>{email.address}</span><span className={sub}>{emailLabel(email.type)}</span></div>
            ))}
            {card.notes && <div className={field}><NotesGlyph aria-hidden className="size-5 shrink-0 text-muted-foreground" /><span className={cn(value, "whitespace-pre-wrap")}>{card.notes}</span><span className={sub}>Notes</span></div>}
          </div>
        </>
      )}
    </div>
  );
}

const problems: Record<NonNullable<Book["problem"]>, string> = {
  "empty-contact": "Add a name, number, or email.",
  "invalid-name": "Invalid name.",
  "invalid-notes": "Invalid notes.",
  "too-many-fields": "Too many numbers or emails.",
  "invalid-number": "Invalid phone number.",
  "invalid-address": "Invalid email address.",
  "invalid-type": "Invalid label.",
  stale: "Contact changed — reopen to edit.",
  "not-found": "Contact removed.",
};

const nameField = "min-h-14 rounded-tile border-0 bg-secondary px-4.5 py-3 text-lg focus-visible:outline-none";
const contactValueLabels = { phones: "Phone", emails: "Email" } as const;
type ContactValueGroup = keyof typeof contactValueLabels;
type ContactValueLabel = (typeof contactValueLabels)[ContactValueGroup];

const slotLabel = (kind: ContactValueLabel, at: number) => at === 0 ? kind : `${kind} ${at + 1}`;

interface ContactValuesProps {
  kind: ContactValueLabel;
  values: readonly string[];
  /** The contact as the phone holds it, whose number or address keeps its type when the form saves it. */
  base: ContactDetail | undefined;
  locked: boolean;
  thinDraft: "new" | "existing" | undefined;
  change: (values: readonly string[]) => void;
}

/** A phone or email field, with room for the owner to add and remove entries, each named by the type it is saved with. */
function ContactValues({ kind, values, base, locked, thinDraft, change }: ContactValuesProps) {
  const phone = kind === "Phone";
  const defaultType = phone ? "mobile" : "home";
  const slots = values.map((value, index) => {
    const type = (phone ? base?.phoneNumbers.find((one) => one.number === value)?.type
      : base?.emailAddresses.find((one) => one.address === value)?.type) ?? defaultType;
    const label = thinDraft === "new" ? slotLabel(kind, index)
      : phone ? phoneFieldLabel(type, index === 0) : emailFieldLabel(type, index === 0);
    return { value, type, label };
  });
  const firstIsUniqueDefault = thinDraft === "existing" && slots[0]?.type === defaultType && slots.filter(({ label }) => label === kind).length === 1;
  return (
    <>
      {slots.map(({ value, type, label }, at) => {
        const thinField = thinDraft === "new" || at === 0 && firstIsUniqueDefault;
        const remaining = values.filter((_, index) => index !== at);
        return (
          // eslint-disable-next-line @eslint-react/no-array-index-key -- The editor keeps focus on the slot when its value changes.
          <div key={at} data-screen-withheld={thinDraft !== undefined && !thinField ? "" : undefined} className="flex min-h-14 items-center gap-2 rounded-tile bg-secondary pr-1.5 pl-4.5">
            <Input className="h-14.5 border-0 bg-transparent px-0.5 py-px text-lg shadow-none focus-visible:outline-none" type={phone ? "tel" : "email"} autoComplete="off" disabled={locked}
              data-alpha-suite-control={thinField ? "" : undefined} data-screen-value-withheld={thinField ? "" : undefined}
              maxLength={phone ? CONTACT_MAX_NUMBER : CONTACT_MAX_ADDRESS} aria-label={label} placeholder={label} value={value}
              onChange={(event) => change(values.map((one, index) => index === at ? event.target.value : one))} />
            {(value !== "" || values.length > 1) && <Button type="button" size="icon" variant="ghost" disabled={locked} className="text-muted-foreground"
              aria-label={phone ? phoneRemoveLabel(type) : emailRemoveLabel(type)} onClick={() => change(remaining.length === 0 ? [""] : remaining)}><Minus className="size-4.5" /></Button>}
          </div>
        );
      })}
    </>
  );
}

/** The form that adds a contact or changes one: a name, several numbers and addresses, and notes where they are available. */
function Editor({ runtime, contactVisit, standalone }: ContactsProps & { contactVisit?: string; standalone: boolean }) {
  const { state, can, send } = useContacts(runtime);
  const phone = usePhone(runtime).state;
  const book = useBook(runtime);
  const { card, form, problem, editBase, refusedWrite, draftRevision } = useStore(book);
  if (!state || !phone) return null;
  const safe = clear(phone);
  const locked = pending(state);
  const canSave = problem !== "stale" && problem !== "not-found" && can({ type: "save", clear: safe });
  const update = (next: Form, part: Part) => {
    const sheet = sheetOf(next);
    const count = part === "Names" ? sheet.names : part === "Phones" ? sheet.phones : part === "Emails" ? sheet.emails : sheet.notes;
    const event = { type: "fill", part, count } as const;
    if (!can(event)) return;
    const before = { form, problem };
    runtime.runSync(Effect.flatMap(Rows, (rows) => rows.set({ form: next, problem: problem === "stale" || problem === "not-found" ? problem : undefined })));
    void send(event).then((outcome) => {
      if (Exit.isFailure(outcome)) runtime.runSync(Effect.flatMap(Rows, (rows) => rows.set(before)));
    });
  };
  const title = state.form === "Changing" ? "Edit contact" : "New contact";
  const newDraft = state.form === "Adding" && !state.brought;
  const blankProposal = state.form === "Proposed" && !state.dirty && !form.givenName && !form.familyName
    && !form.phones.some(Boolean) && !form.emails.some(Boolean) && !form.notes;
  const existingDraft = state.form === "Changing" && contactVisit !== undefined
    && card?.id === state.contact && editBase === card && problem !== "stale" && problem !== "not-found"
    && can({ type: "fill", part: standalone ? "Names" : "Notes", count: 0 });
  const thinIdentity = standalone && existingDraft;
  const thinNewFields = standalone && newDraft && editBase === undefined && readable(state) && state.editable && !locked && !uncertain(state);
  const thinValues = thinNewFields ? "new" : thinIdentity ? "existing" : undefined;
  const thinNotes = existingDraft || thinNewFields;
  const reviewDetail = newDraft ? reviewedContactNames(form) : undefined;
  const addField = (group: ContactValueGroup) => {
    const length = form[group].length;
    if (length >= maxEach) return null;
    const label = contactValueLabels[group];
    const next = { ...form, [group]: [...form[group], ""] };
    const bind = (button: HTMLButtonElement | null) => {
      if (!button || !thinNewFields) return;
      const source = String(draftRevision);
      return suiteScreenDestination(button, () => {
        const editor = button.form;
        const before = book.snapshot();
        if (!editor || before.form !== form || before.draftRevision !== draftRevision || editor.dataset.alphaDraftRevision !== source) return undefined;
        return (anchor) => {
          if (anchor !== editor) return false;
          const after = book.snapshot();
          const field = editor.querySelector<HTMLInputElement>(`input[aria-label="${slotLabel(label, length)}"][data-alpha-suite-control]`);
          return after.form === next && after.draftRevision === draftRevision + 1
            && editor.dataset.alphaDraftRevision === String(after.draftRevision) && field?.value === "" && !field.disabled;
        };
      }, source);
    };
    return <Button type="button" variant="ghost" disabled={locked} data-alpha-suite-control={thinNewFields ? "contacts-new" : undefined}
      ref={thinNewFields ? bind : undefined} className="h-11 flex-[1_1_140px] justify-start rounded-lg p-2 text-sm font-normal text-muted-foreground"
      onClick={() => runtime.runSync(Effect.flatMap(Rows, (rows) => rows.set({ form: next })))}>Add {label.toLowerCase()}</Button>;
  };
  return (
    <div className="flex min-h-0 flex-1 flex-col">
      <form aria-label={title} data-alpha-suite-layer={newDraft ? "contacts-new" : undefined}
        data-alpha-draft-revision={thinValues ? draftRevision : undefined} noValidate className="flex min-h-0 flex-1 flex-col pt-[max(3.25rem,calc(var(--alpha-safe-top)+0.5rem))]" onSubmit={(event) => {
        event.preventDefault();
        if (canSave) void send({ type: "save", clear: safe });
      }}>
        <div data-host-chrome="" className="flex shrink-0 items-center gap-2 px-3 pb-3">
          <Button key={draftRevision} type="button" variant="ghost" size="icon" aria-label="Cancel"
            data-alpha-contact-discard={blankProposal ? undefined : ""} data-consequence={blankProposal ? undefined : "destructive"}
            data-alpha-suite-control={newDraft ? "contacts-list" : existingDraft ? "contacts-detail" : undefined}
            data-alpha-suite-ready={existingDraft ? contactVisit : undefined} disabled={!can({ type: "discard" })}
            onClick={() => void send(can({ type: "returnBrought" }) ? { type: "returnBrought" } : { type: "discard" })}><X /></Button>
          <h1 className="min-w-0 flex-1 truncate font-display text-surface font-light">{title}</h1>
          <Button type="submit" size="sm" aria-label="Save" data-alpha-suite-control={newDraft ? "" : undefined}
            data-consequence="outward" className="mr-1 min-h-10 gap-1.5 px-4" disabled={!canSave} ref={reviewDetail === undefined ? undefined : (element) => {
            if (!element) return;
            return suiteScreenReview(element, form, () => Promise.resolve({
              title: "Save contact",
              detail: reviewDetail,
              perform: (current) => runtime.runPromise(saveReviewedContact(form, current)),
            }));
          }}><Check className="size-4" />Save</Button>
        </div>
        <div data-screen-scrollport="" className={cn("flex min-h-0 flex-1 touch-pan-y flex-col gap-2.5 overflow-y-auto px-4", dockClearance)}>
          {locked && <p role="status" className="sr-only">Contact change pending</p>}
          {refused(state) && state.write.id === refusedWrite && <p role="alert" data-alpha-contact-notice="" className="mx-2 text-sm leading-detail">{problem === undefined ? "Couldn’t save contact" : problems[problem]}</p>}
          <Input className={nameField} aria-label="First name" data-alpha-suite-control={newDraft || thinIdentity ? "" : undefined}
            data-screen-value-withheld={thinIdentity ? "" : undefined} placeholder="First name" autoCapitalize="words" autoComplete="off" maxLength={CONTACT_MAX_NAME} disabled={locked} value={form.givenName} onChange={(event) => update({ ...form, givenName: event.target.value }, "Names")} />
          <Input className={nameField} aria-label="Last name" data-alpha-suite-control={newDraft || thinIdentity ? "" : undefined}
            data-screen-value-withheld={thinIdentity ? "" : undefined} placeholder="Last name" autoCapitalize="words" autoComplete="off" maxLength={CONTACT_MAX_NAME} disabled={locked} value={form.familyName} onChange={(event) => update({ ...form, familyName: event.target.value }, "Names")} />
          <ContactValues kind="Phone" locked={locked} base={editBase} values={form.phones} thinDraft={thinValues} change={(phones) => update({ ...form, phones }, "Phones")} />
          <ContactValues kind="Email" locked={locked} base={editBase} values={form.emails} thinDraft={thinValues} change={(emails) => update({ ...form, emails }, "Emails")} />
          {state.sheet.notable ? <Textarea className="field-sizing-fixed min-h-24 resize-none rounded-tile border-0 bg-secondary px-4.5 py-3.5 text-lg leading-normal focus-visible:outline-none"
            rows={3} autoComplete="off" aria-label="Notes" data-alpha-suite-control={thinNotes ? "" : undefined}
            data-screen-value-withheld={thinNotes ? "" : undefined} placeholder="Notes" maxLength={CONTACT_MAX_NOTES}
            disabled={locked} value={form.notes} onChange={(event) => update({ ...form, notes: event.target.value }, "Notes")} />
            : <p data-alpha-contact-notes-unavailable="" className="rounded-tile bg-secondary px-4.5 py-3.5 text-base leading-normal text-muted-foreground">Notes are read-only here.</p>}
          <div className="flex flex-wrap gap-2.5">
            {addField("phones")}
            {addField("emails")}
          </div>
        </div>
      </form>
      <CommsBar runtime={runtime} person={state.form === "Changing" && editBase !== undefined ? { label: editBase.displayName, initials: callerInitials(editBase.displayName) } : undefined} />
    </div>
  );
}
