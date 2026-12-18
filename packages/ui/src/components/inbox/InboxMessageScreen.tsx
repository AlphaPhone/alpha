import type { ReactNode, Ref, RefCallback } from "react";
import { ChevronLeft, ImageOff } from "lucide-react";
import { Button } from "../Button.tsx";
import { Screen } from "../Screen.tsx";
import { InboxAttachmentRow, type InboxAttachmentRowProps } from "./InboxAttachmentRow.tsx";
import { InboxMessageActions, type InboxMessageActionsProps } from "./InboxMessageActions.tsx";
import { InboxMessageFault, type InboxMessageFaultProps } from "./InboxMessageFault.tsx";
import { InboxMessageHeader, type InboxMessageHeaderProps } from "./InboxMessageHeader.tsx";
import { InboxNotice, type InboxNoticeKind } from "./InboxNotice.tsx";
import { InboxThreadNav, type InboxThreadNavProps } from "./InboxThreadNav.tsx";

export type InboxMessageScreenProps = InboxMessageHeaderProps &
  InboxMessageActionsProps &
  InboxThreadNavProps & {
    /** The subject line, which is the screen's one title. */
    subject: string;
    /** Goes back to the list. */
    onClose: () => void;
    /** The mounted reader retained while a message attachment is open. */
    readerRef?: Ref<HTMLDivElement>;
    /** Grounds this message's real Back button in its retained standalone list. */
    thinBack?: { readonly to: "inbox-list" | "inbox-search"; readonly bind: RefCallback<HTMLButtonElement> };
    /** The body is being read from Gmail: placeholders stand in for it. */
    reading?: boolean;
    /** Why the body could not be read; shown in place of it. */
    fault?: InboxMessageFaultProps["kind"];
    /** Does what the fault allows: try again, reopen, or open in Gmail. */
    onFaultAction?: () => void;
    /** The message is the copy saved on the phone while access is checked: it offers no images, links or attachments. */
    fromPhone?: boolean;
    /** Remote images are hidden. */
    imagesHidden?: boolean;
    /** Number of hidden remote images, shown in the privacy banner when known. */
    hiddenImageCount?: number;
    /** Loads the remote images of this message; offered only on a message loaded from Gmail with images off. */
    onShowImages?: () => void;
    /** Something to tell about marking or acting on the message. */
    notice?: InboxNoticeKind;
    /** Does the one thing the notice offers. */
    onNoticeAction?: () => void;
    /** The attachments, each opened or saved only after its review. */
    attachments?: (InboxAttachmentRowProps & { id: string })[];
    /** The body, rendered by the shell with nothing in it able to run or to fetch on its own. */
    children?: ReactNode;
  };

/**
 * One message with its thread: who it is from, its body or why it could not be read, its attachments, and what can be
 * done with it. Images, links and attachments wait for the owner.
 *
 * @model spec/app/inbox/message.md
 */
export function InboxMessageScreen({
  subject, onClose, readerRef, thinBack, sender, address, to, cc, replyTo, date, fullDate, place, count, threadRows, onOlder, onNewer, reading = false, fault, onFaultAction, fromPhone = false,
  imagesHidden = false, hiddenImageCount, onShowImages, notice, onNoticeAction, attachments = [], children, ...actions
}: InboxMessageScreenProps) {
  const hiddenImagesLabel = hiddenImageCount !== undefined && hiddenImageCount > 0
    ? `${hiddenImageCount} remote ${hiddenImageCount === 1 ? "image" : "images"} hidden`
    : "Remote images hidden";
  const body = reading ? (
    <p role="status" aria-busy="true" className="mt-5.5 text-body text-muted-foreground">Loading…</p>
  ) : fault ? (
    <InboxMessageFault kind={fault} onAction={onFaultAction} />
  ) : (
    <>
      {imagesHidden && onShowImages ? (
        <div role="note" className="mt-4 mb-2 flex items-center gap-3 rounded-xl border border-border bg-secondary/70 px-3.5 py-2.5">
          <ImageOff aria-hidden className="size-4.5 shrink-0 text-muted-foreground" />
          <div className="min-w-0 flex-1">
            <p className="text-sm font-medium text-foreground">{hiddenImagesLabel}</p>
            <p className="text-xs text-muted-foreground">Blocked to protect your privacy.</p>
          </div>
          <Button variant="outline" size="sm" onClick={onShowImages} className="shrink-0 text-primary">
            Show images
          </Button>
        </div>
      ) : null}
      <div className="mt-5.5 text-body [overflow-wrap:anywhere]">{children}</div>
      {attachments.length > 0 ? (
        <div className="mt-5.5 flex flex-col items-start gap-2">{attachments.map(({ id, ...file }) => <InboxAttachmentRow key={id} {...file} />)}</div>
      ) : null}
    </>
  );
  return (
    <Screen
      ref={readerRef}
      data-alpha-suite-layer={thinBack ? "inbox-message" : undefined}
      title={subject}
      titleControl={<span className="flex-1" />}
      leading={<Button ref={thinBack?.bind} variant="ghost" size="icon" aria-label="Back to the list"
        data-alpha-suite-control={thinBack?.to} onClick={onClose}><ChevronLeft /></Button>}
      actions={reading || fault ? null : <InboxMessageActions {...actions} compact />}
      className="motion-safe:animate-rise [&>header]:max-w-none [&_main>div]:gap-0 [&_main>div]:max-w-192"
    >
      {fromPhone ? <p role="status" className="-mt-1 px-2 pb-2 text-xs text-muted-foreground">Saved copy · Links and attachments are off</p> : null}
      <div className="flex flex-col px-2">
        {fromPhone ? null : <InboxThreadNav place={place} count={count} threadRows={threadRows} onOlder={onOlder} onNewer={onNewer} />}
        <InboxMessageHeader sender={sender} address={address} to={to} cc={cc} replyTo={replyTo} date={date} fullDate={fullDate} />
        <p aria-hidden="true" className="mt-5 font-display text-3xl font-light [overflow-wrap:anywhere]">{subject}</p>
        {notice ? <div className="mt-4"><InboxNotice kind={notice} onAction={onNoticeAction} /></div> : null}
        {body}
      </div>
    </Screen>
  );
}
