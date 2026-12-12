// spec/app/signal/index.md, "Story: Shield sensitive Signal setup, companion linking and safety surfaces on the phone"; spec/app/signal/index.md, "Only a primary authenticated Signal device offers companion device linking on the phone"; spec/app/signal/index.md, "An agent-proposed Signal send dispatches only after the owner explicitly approves a pending proposal"
import type {
  PolicyMode,
  SignalChat,
  SignalDisappearingTimer,
  SignalPolicy,
  SignalPrivacySettings,
  SignalProposal,
  SignalSafetyNumber,
} from "@elizaos/plugin-signal-client";
import type { Effect } from "effect";
import {
  Avatar,
  Banner,
  Button,
  Card,
  ConfirmDialog,
  Input,
  Label,
  ListGroup,
  ListRow,
  Sheet,
  SheetContent,
  Spinner,
  Switch,
  Tabs,
  TabsList,
  TabsTrigger,
  WalletQr,
  cn,
  focusRing,
} from "@repo/ui";
import {
  Archive,
  ArrowLeftRight,
  Ban,
  BellOff,
  Check,
  ChevronRight,
  Copy,
  Laptop,
  Link2,
  LogOut,
  Pencil,
  Pin,
  RefreshCw,
  ShieldAlert,
  ShieldCheck,
  Sliders,
  Smartphone,
  Sparkles,
  Timer,
  Trash2,
  UserPlus,
  Users,
} from "lucide-react";
import { useState } from "react";
import { signalPrimaryCanLinkCompanion } from "../../gen/app__signal.ts";
import {
  SIGNAL_MUTE_OPTIONS,
  SIGNAL_TIMER_OPTIONS,
  SIGNAL_UNDO_WINDOWS_MS,
  formatDisappearingLabel,
  formatMuteLabel,
  isValidSignalLinkUri,
  proposalActionLabel,
  signalLinkFingerprint,
  safetyQrBytes,
  splitSafetyDigits,
} from "./helpers.ts";
import type { SignalDesk, SignalShown } from "./desk.vibe";

type RunDesk = (work: (desk: SignalDesk.Shape) => Effect.Effect<unknown, never, never>) => void;

function SignalErrorBanner({
  error,
  runDesk,
}: {
  readonly error: string | undefined;
  readonly runDesk: RunDesk;
}) {
  if (!error) return null;
  return (
    <Banner
      variant="destructive"
      action={<Button variant="ghost" size="sm" onClick={() => runDesk((desk) => desk.clearError())}>Dismiss</Button>}
    >
      {error}
    </Banner>
  );
}

/** Pending Ask Alpha Signal proposal card shown in Chats List, Thread, and Ask Alpha panel. */
export function SignalProposalCard({
  proposal,
  onApprove,
  onDecline,
  onEdit,
  compact = false,
}: {
  readonly proposal: SignalProposal;
  readonly onApprove: () => void;
  readonly onDecline: () => void;
  readonly onEdit?: (() => void) | undefined;
  readonly compact?: boolean;
}) {
  return (
    <section
      role="group"
      aria-label={`Signal proposal for ${proposal.title}`}
      data-screen-withheld=""
      data-alpha-review={`signal-proposal-${proposal.id}`}
      className={cn(
        "overflow-hidden rounded-tile border border-primary/35 bg-secondary text-foreground",
        compact ? "mt-2" : "mx-3 my-2",
      )}
    >
      <div className="px-4 pt-3 pb-2.5 text-left">
        <div className="flex items-center gap-2">
          <span className="inline-flex min-w-0 items-center gap-1.5 text-xs font-semibold text-primary">
            <Sparkles aria-hidden className="size-3.5 shrink-0" />
            <span className="truncate">{`Alpha · ${proposal.title}`}</span>
          </span>
        </div>
        {proposal.text.trim() !== "" ? (
          <p className="mt-2 mb-0 rounded-sm bg-background px-3 py-2 text-sm leading-details font-medium whitespace-pre-line text-foreground wrap-anywhere ring-1 ring-border ring-inset">
            {proposal.text}
          </p>
        ) : null}
      </div>
      <div className="flex flex-wrap items-center justify-end gap-2 border-t border-border/60 px-4 py-2">
        <Button variant="ghost" size="sm" className="min-h-11" onClick={onDecline}>
          Decline
        </Button>
        {onEdit && (proposal.opKind === "SendText" || proposal.opKind === "ReplyText") ? (
          <Button variant="secondary" size="sm" className="min-h-11" onClick={onEdit}>
            Edit
          </Button>
        ) : null}
        <Button variant="primary" size="sm" className="min-h-11" data-alpha-review-send="" onClick={onApprove}>
          {proposalActionLabel(proposal.opKind)}
        </Button>
      </div>
    </section>
  );
}

/** Sheet for starting a new direct Signal conversation, picking an existing contact, opening Note to Self, or creating a group. */
export function NewChatSheet({
  open,
  contacts,
  onOpenChange,
  onSelectContact,
  onOpenGroup,
  onOpenNoteToSelf,
  runDesk,
}: {
  readonly open: boolean;
  readonly contacts: readonly SignalChat[];
  readonly onOpenChange: (open: boolean) => void;
  readonly onSelectContact: (chat: SignalChat) => void;
  readonly onOpenGroup: () => void;
  readonly onOpenNoteToSelf: () => void;
  readonly runDesk: RunDesk;
}) {
  const [recipient, setRecipient] = useState("");
  const [title, setTitle] = useState("");
  const [joinLinkOpen, setJoinLinkOpen] = useState(false);
  const [inviteLink, setInviteLink] = useState("");

  const submit = () => {
    const trimmed = recipient.trim();
    if (trimmed === "") return;
    runDesk((desk) => desk.createChat(trimmed, title.trim() === "" ? undefined : title.trim()));
    setRecipient("");
    setTitle("");
    onOpenChange(false);
  };

  const submitJoinLink = () => {
    const trimmed = inviteLink.trim();
    if (trimmed === "") return;
    runDesk((desk) => desk.joinGroupByLink(trimmed));
    setInviteLink("");
    setJoinLinkOpen(false);
    onOpenChange(false);
  };

  const query = recipient.trim().toLowerCase();
  const matchingContacts = contacts.filter((chat) =>
    query === ""
    || chat.title.toLowerCase().includes(query)
    || (chat.phone?.toLowerCase().includes(query) ?? false),
  );

  return (
    <Sheet open={open} onOpenChange={onOpenChange}>
      <SheetContent
        title="New message"
        closeLabel="Close new message"
        actions={(
          <Button variant="primary" disabled={recipient.trim() === ""} onClick={submit}>
            Start chat
          </Button>
        )}
      >
        <div className="flex flex-col gap-3">
          <div className="flex flex-col gap-1.5">
            <Label htmlFor="signal-new-chat-recipient">Phone number or username</Label>
            <Input
              id="signal-new-chat-recipient"
              aria-label="Phone number or username"
              placeholder="+1 415 555 0199"
              className="font-mono"
              value={recipient}
              onChange={(event) => setRecipient(event.target.value)}
            />
          </div>
          <div className="flex flex-col gap-1.5">
            <Label htmlFor="signal-new-chat-title">Name (optional)</Label>
            <Input
              id="signal-new-chat-title"
              aria-label="Contact name"
              placeholder="Their name"
              value={title}
              onChange={(event) => setTitle(event.target.value)}
            />
          </div>
          <ListGroup>
            <ListRow
              title="New group"
              leading={<Users aria-hidden />}
              trailing={<ChevronRight aria-hidden />}
              onClick={() => {
                onOpenChange(false);
                onOpenGroup();
              }}
            />
            <ListRow
              title="Note to Self"
              detail="Message yourself"
              leading={<Pencil aria-hidden />}
              onClick={() => {
                onOpenChange(false);
                onOpenNoteToSelf();
              }}
            />
            <ListRow
              title="Join group by link"
              leading={<Link2 aria-hidden />}
              trailing={<ChevronRight aria-hidden />}
              onClick={() => setJoinLinkOpen((prev) => !prev)}
            />
          </ListGroup>
          {joinLinkOpen ? (
            <Card className="flex flex-col gap-2.5 p-3.5">
              <Label htmlFor="signal-join-group-link">Group invite link</Label>
              <div className="flex gap-2">
                <Input
                  id="signal-join-group-link"
                  aria-label="Group invite link"
                  placeholder="https://signal.group/..."
                  className="font-mono"
                  value={inviteLink}
                  onChange={(event) => setInviteLink(event.target.value)}
                />
                <Button
                  variant="primary"
                  className="min-h-11 shrink-0"
                  disabled={inviteLink.trim() === ""}
                  onClick={submitJoinLink}
                >
                  Join
                </Button>
              </div>
            </Card>
          ) : null}
          {matchingContacts.length > 0 ? (
            <ListGroup aria-label="Contacts">
              {matchingContacts.map((contact) => (
                <ListRow
                  key={contact.chat}
                  title={contact.title}
                  detail={contact.phone}
                  leading={<Avatar name={contact.title} size="sm" />}
                  onClick={() => {
                    setRecipient("");
                    setTitle("");
                    onOpenChange(false);
                    onSelectContact(contact);
                  }}
                />
              ))}
            </ListGroup>
          ) : null}
        </div>
      </SheetContent>
    </Sheet>
  );
}

/** Sheet for creating a new Signal Group V2 conversation with a contact picker, custom member entry, and disappearing timer. */
export function NewGroupSheet({
  open,
  contacts,
  onOpenChange,
  runDesk,
}: {
  readonly open: boolean;
  readonly contacts: readonly SignalChat[];
  readonly onOpenChange: (open: boolean) => void;
  readonly runDesk: RunDesk;
}) {
  const [title, setTitle] = useState("");
  const [selectedIds, setSelectedIds] = useState<readonly string[]>([]);
  const [memberInput, setMemberInput] = useState("");
  const [timer, setTimer] = useState<SignalDisappearingTimer>(0);
  const [adminOnly, setAdminOnly] = useState(false);

  const manualMembers = memberInput
    .split(/[\n,]+/u)
    .map((item) => item.trim())
    .filter((item) => item !== "");
  const members = [...new Set([...selectedIds, ...manualMembers])];

  const toggleContact = (id: string) => {
    setSelectedIds((cur) => (cur.includes(id) ? cur.filter((entry) => entry !== id) : [...cur, id]));
  };

  const submit = () => {
    if (title.trim() === "" || members.length === 0) return;
    runDesk((desk) => desk.createGroup({
      title: title.trim(),
      members,
      disappearingSeconds: timer,
      adminOnly,
    }));
    setTitle("");
    setSelectedIds([]);
    setMemberInput("");
    setTimer(0);
    setAdminOnly(false);
    onOpenChange(false);
  };

  return (
    <Sheet open={open} onOpenChange={onOpenChange}>
      <SheetContent
        title="New group"
        closeLabel="Close new group"
        actions={(
          <Button variant="primary" disabled={title.trim() === "" || members.length === 0} onClick={submit}>
            {`Create group (${members.length})`}
          </Button>
        )}
      >
        <div className="flex flex-col gap-3">
          <div className="flex flex-col gap-1.5">
            <Label htmlFor="signal-group-name">Group name</Label>
            <Input
              id="signal-group-name"
              aria-label="Group name"
              placeholder="Group name"
              value={title}
              onChange={(event) => setTitle(event.target.value)}
            />
          </div>
          <div className="flex flex-col gap-1.5">
            <Label htmlFor="signal-group-members">Members</Label>
            <Input
              id="signal-group-members"
              aria-label="Group members"
              placeholder="+1 415 555 0101"
              value={memberInput}
              onChange={(event) => setMemberInput(event.target.value)}
            />
          </div>
          {contacts.length > 0 ? (
            <ListGroup aria-label="Choose group members">
              {contacts.map((contact) => {
                const memberKey = contact.aci ?? contact.phone ?? contact.chat;
                const picked = selectedIds.includes(memberKey);
                return (
                  <ListRow
                    key={contact.chat}
                    title={contact.title}
                    detail={contact.phone}
                    leading={<Avatar name={contact.title} size="sm" />}
                    trailing={picked ? <Check aria-label={`Selected ${contact.title}`} className="size-4 text-primary" /> : undefined}
                    onClick={() => toggleContact(memberKey)}
                  />
                );
              })}
            </ListGroup>
          ) : null}
          <div className="flex flex-wrap gap-2">
            {([
              { seconds: 0 as const, label: "Timer Off" },
              { seconds: 86400 as const, label: "24h" },
              { seconds: 604800 as const, label: "1w" },
            ]).map((option) => (
              <Button
                key={option.seconds}
                variant={timer === option.seconds ? "primary" : "secondary"}
                size="sm"
                className="min-h-11"
                onClick={() => setTimer(option.seconds)}
              >
                {option.label}
              </Button>
            ))}
          </div>
          <ListGroup>
            <ListRow
              title="Only admins can edit group"
              trailing={(
                <Switch
                  aria-label="Only admins can edit group"
                  checked={adminOnly}
                  onCheckedChange={setAdminOnly}
                />
              )}
            />
          </ListGroup>
        </div>
      </SheetContent>
    </Sheet>
  );
}

function GroupInviteLinkControls({
  chat,
  onCopy,
  runDesk,
}: {
  readonly chat: SignalChat;
  readonly onCopy: (text: string, label?: string) => void;
  readonly runDesk: RunDesk;
}) {
  const enabled = chat.inviteLinkEnabled === true;
  const requiresApproval = chat.inviteLinkRequiresApproval === true;
  const link = chat.inviteLink ?? "";

  if (!chat.isAdmin && (!enabled || link === "")) return null;

  return (
    <Card data-signal-group-invite="" className="flex flex-col gap-2.5 p-3.5">
      {chat.isAdmin ? (
        <ListGroup>
          <ListRow
            title="Group link"
            leading={<Link2 aria-hidden />}
            trailing={(
              <Switch
                aria-label="Group link"
                checked={enabled}
                onCheckedChange={(checked) => runDesk((desk) => desk.setGroupInviteLink(chat.chat, { enabled: checked }))}
              />
            )}
          />
          {enabled ? (
            <ListRow
              title="Approve new members"
              trailing={(
                <Switch
                  aria-label="Approve new members"
                  checked={requiresApproval}
                  onCheckedChange={(checked) => runDesk((desk) => desk.setGroupInviteLink(chat.chat, { enabled: true, requiresApproval: checked }))}
                />
              )}
            />
          ) : null}
        </ListGroup>
      ) : null}
      {enabled && link !== "" ? (
        <div className="flex flex-wrap gap-2">
          <Button
            variant="secondary"
            size="sm"
            className="min-h-11 flex-1 gap-1.5"
            onClick={() => onCopy(link, "Group link copied")}
          >
            <Copy aria-hidden className="size-4" />
            Copy link
          </Button>
          {chat.isAdmin ? (
            <Button
              variant="outline"
              size="sm"
              className="min-h-11 flex-1 gap-1.5"
              onClick={() => runDesk((desk) => desk.setGroupInviteLink(chat.chat, { enabled: true, reset: true }))}
            >
              <RefreshCw aria-hidden className="size-4" />
              Reset link
            </Button>
          ) : null}
        </div>
      ) : null}
    </Card>
  );
}

function GroupAdminSection({
  chat,
  ownerAci,
  renameDraft,
  descriptionDraft,
  newMember,
  onRenameDraftChange,
  onDescriptionDraftChange,
  onNewMemberChange,
  onCopy,
  onLeaveRequest,
  runDesk,
}: {
  readonly chat: SignalChat;
  readonly ownerAci: string | undefined;
  readonly renameDraft: string;
  readonly descriptionDraft: string;
  readonly newMember: string;
  readonly onRenameDraftChange: (value: string) => void;
  readonly onDescriptionDraftChange: (value: string) => void;
  readonly onNewMemberChange: (value: string) => void;
  readonly onCopy: (text: string, label?: string) => void;
  readonly onLeaveRequest: () => void;
  readonly runDesk: RunDesk;
}) {
  return (
    <div className="flex flex-col gap-3">
      {chat.description ? (
        <p className="rounded-tile bg-secondary px-3.5 py-2.5 text-sm text-secondary-foreground">
          {chat.description}
        </p>
      ) : null}

      {chat.isAdmin ? (
        <Card className="flex flex-col gap-2.5 p-3.5">
          <div className="flex gap-2">
            <Input
              aria-label="Rename group"
              placeholder="New group name"
              value={renameDraft}
              onChange={(event) => onRenameDraftChange(event.target.value)}
            />
            <Button
              variant="secondary"
              className="min-h-11 shrink-0"
              disabled={renameDraft.trim() === ""}
              onClick={() => {
                runDesk((desk) => desk.updateGroup(chat.chat, { title: renameDraft.trim() }));
                onRenameDraftChange("");
              }}
            >
              Rename
            </Button>
          </div>
          <div className="flex gap-2">
            <Input
              aria-label="Group description"
              placeholder="Add group description"
              value={descriptionDraft}
              onChange={(event) => onDescriptionDraftChange(event.target.value)}
            />
            <Button
              variant="secondary"
              className="min-h-11 shrink-0"
              disabled={descriptionDraft.trim() === (chat.description ?? "")}
              onClick={() => {
                runDesk((desk) => desk.updateGroup(chat.chat, { description: descriptionDraft.trim() }));
              }}
            >
              Save
            </Button>
          </div>
          <div className="flex gap-2">
            <Input
              aria-label="Add member"
              placeholder="Phone number or username"
              value={newMember}
              onChange={(event) => onNewMemberChange(event.target.value)}
            />
            <Button
              variant="secondary"
              className="min-h-11 shrink-0 gap-1"
              disabled={newMember.trim() === ""}
              onClick={() => {
                runDesk((desk) => desk.addGroupMembers(chat.chat, [newMember.trim()]));
                onNewMemberChange("");
              }}
            >
              <UserPlus aria-hidden className="size-4" />
              Add
            </Button>
          </div>
          <ListGroup>
            <ListRow
              title="Only admins can edit group"
              trailing={(
                <Switch
                  aria-label="Only admins can edit group"
                  checked={chat.adminOnly}
                  onCheckedChange={(checked) => runDesk((desk) => desk.updateGroup(chat.chat, { adminOnly: checked }))}
                />
              )}
            />
          </ListGroup>
        </Card>
      ) : null}

      <GroupInviteLinkControls chat={chat} onCopy={onCopy} runDesk={runDesk} />

      {chat.members && chat.members.length > 0 ? (
        <ListGroup aria-label="Group members">
          {chat.members.map((member) => {
            const isSelf = ownerAci !== undefined && member.aci === ownerAci;
            return (
              <ListRow
                key={member.aci}
                title={isSelf ? `${member.name ?? member.phone ?? member.aci} (You)` : (member.name ?? member.phone ?? member.aci)}
                detail={member.role === "admin" ? "Admin" : "Member"}
                trailing={chat.isAdmin && !isSelf ? (
                  <div className="flex items-center gap-1">
                    {member.role !== "admin" ? (
                      <Button
                        variant="ghost"
                        size="sm"
                        className="min-h-11"
                        onClick={() => runDesk((desk) => desk.updateGroup(chat.chat, { promoteAdmin: member.aci }))}
                      >
                        Make admin
                      </Button>
                    ) : (
                      <Button
                        variant="ghost"
                        size="sm"
                        className="min-h-11"
                        onClick={() => runDesk((desk) => desk.updateGroup(chat.chat, { demoteAdmin: member.aci }))}
                      >
                        Remove admin
                      </Button>
                    )}
                    <Button
                      variant="ghost"
                      size="sm"
                      className="min-h-11 text-destructive"
                      onClick={() => runDesk((desk) => desk.removeGroupMember(chat.chat, member.aci))}
                    >
                      Remove
                    </Button>
                  </div>
                ) : undefined}
              />
            );
          })}
        </ListGroup>
      ) : null}

      <Button
        variant="outline"
        className="min-h-11 w-full text-destructive"
        onClick={onLeaveRequest}
      >
        Leave group
      </Button>
    </div>
  );
}

function ChatInfoMutePicker({
  chat,
  now,
  onPick,
  onBack,
}: {
  readonly chat: SignalChat;
  readonly now: number;
  readonly onPick: (muted: boolean, mutedUntil?: number) => void;
  readonly onBack: () => void;
}) {
  return (
    <div className="flex flex-col gap-3">
      <ListGroup aria-label="Mute duration">
        {chat.muted ? (
          <ListRow
            title="Unmute notifications"
            onClick={() => onPick(false)}
          />
        ) : null}
        {SIGNAL_MUTE_OPTIONS.map((option) => (
          <ListRow
            key={option.label}
            title={option.label}
            onClick={() => onPick(true, option.durationMs !== undefined ? now + option.durationMs : undefined)}
          />
        ))}
      </ListGroup>
      <Button variant="secondary" className="min-h-11 w-full" onClick={onBack}>
        Back to info
      </Button>
    </div>
  );
}

/** Chat and Group V2 Info sheet with mute durations, pin, archive, disappearing timer, members, admin controls, invite link, block, clear, and delete. */
export function ChatInfoSheet({
  open,
  chat,
  ownerAci,
  now,
  actionError,
  onOpenChange,
  onOpenSafety,
  onCopy,
  runDesk,
}: {
  readonly open: boolean;
  readonly chat: SignalChat | undefined;
  readonly ownerAci?: string | undefined;
  readonly now: number;
  readonly actionError?: string | undefined;
  readonly onOpenChange: (open: boolean) => void;
  readonly onOpenSafety: () => void;
  readonly onCopy: (text: string, label?: string) => void;
  readonly runDesk: RunDesk;
}) {
  const [subView, setSubView] = useState<"main" | "timer" | "mute">("main");
  const [renameDraft, setRenameDraft] = useState("");
  const [prevChatId, setPrevChatId] = useState<string | undefined>(chat?.chat);
  const [descriptionDraft, setDescriptionDraft] = useState(chat?.description ?? "");
  const [newMember, setNewMember] = useState("");
  const [confirmAction, setConfirmAction] = useState<"none" | "leave" | "clear" | "delete">("none");

  if (chat?.chat !== prevChatId) {
    setPrevChatId(chat?.chat);
    setDescriptionDraft(chat?.description ?? "");
  }

  if (chat === undefined) return null;

  const sheetTitle = subView === "timer"
    ? "Disappearing messages"
    : subView === "mute"
      ? "Mute notifications"
      : chat.kind === "GroupV2"
        ? "Group info"
        : "Chat info";

  return (
    <>
      <Sheet
        open={open}
        onOpenChange={(next) => {
          if (!next) setSubView("main");
          onOpenChange(next);
        }}
      >
        <SheetContent title={sheetTitle} closeLabel="Close chat info">
          {subView === "timer" ? (
            <div className="flex flex-col gap-3">
              <ListGroup data-consequence="outward">
                {SIGNAL_TIMER_OPTIONS.map((option) => (
                  <ListRow
                    key={option.seconds}
                    title={option.label}
                    trailing={chat.disappearingSeconds === option.seconds ? <Check aria-hidden className="text-primary" /> : undefined}
                    onClick={() => {
                      runDesk((desk) => desk.setDisappearing(chat.chat, option.seconds));
                      setSubView("main");
                    }}
                  />
                ))}
              </ListGroup>
              <Button variant="secondary" className="min-h-11 w-full" onClick={() => setSubView("main")}>
                Back to info
              </Button>
            </div>
          ) : subView === "mute" ? (
            <ChatInfoMutePicker
              chat={chat}
              now={now}
              onPick={(muted, mutedUntil) => {
                runDesk((desk) => desk.muteChat(chat.chat, muted, mutedUntil));
                setSubView("main");
              }}
              onBack={() => setSubView("main")}
            />
          ) : (
            <div className="flex flex-col gap-4">
              <SignalErrorBanner error={actionError} runDesk={runDesk} />
              <div className="flex flex-col items-center gap-1.5 text-center">
                <Avatar name={chat.title} size="lg" />
                <div className="text-lg font-semibold text-foreground">{chat.title}</div>
                {chat.phone ? <div className="font-mono text-xs text-muted-foreground">{chat.phone}</div> : null}
                {chat.safetyState === "Verified" || chat.safetyState === "Changed" ? (
                  <span
                    className={cn(
                      "inline-flex items-center gap-1 rounded-chip bg-secondary px-3 py-1 text-xs font-semibold",
                      chat.safetyState === "Verified" ? "text-ok" : "text-warn",
                    )}
                  >
                    {chat.safetyState === "Changed" ? (
                      <ShieldAlert aria-hidden className="size-3.5" />
                    ) : (
                      <ShieldCheck aria-hidden className="size-3.5" />
                    )}
                    {chat.safetyState === "Verified" ? "Verified" : "Safety number changed"}
                  </span>
                ) : null}
              </div>

              <ListGroup>
                <ListRow
                  title="Mute notifications"
                  detail={formatMuteLabel(chat.muted, chat.mutedUntil, now)}
                  leading={<BellOff aria-hidden />}
                  trailing={<ChevronRight aria-hidden />}
                  onClick={() => setSubView("mute")}
                />
                <ListRow
                  title="Pin conversation"
                  leading={<Pin aria-hidden />}
                  trailing={(
                    <Switch
                      aria-label="Pin conversation"
                      checked={chat.pinned}
                      onCheckedChange={(checked) => runDesk((desk) => desk.pinChat(chat.chat, checked))}
                    />
                  )}
                />
                <ListRow
                  title="Disappearing messages"
                  detail={formatDisappearingLabel(chat.disappearingSeconds)}
                  leading={<Timer aria-hidden />}
                  trailing={<ChevronRight aria-hidden />}
                  onClick={() => setSubView("timer")}
                />
                {chat.kind !== "NoteToSelf" ? (
                  <ListRow
                    title="View safety number"
                    leading={<ShieldCheck aria-hidden />}
                    trailing={<ChevronRight aria-hidden />}
                    onClick={() => {
                      onOpenChange(false);
                      onOpenSafety();
                    }}
                  />
                ) : null}
                <ListRow
                  title={chat.archived ? "Unarchive chat" : "Archive chat"}
                  leading={<Archive aria-hidden />}
                  onClick={() => runDesk((desk) => desk.archiveChat(chat.chat, !chat.archived))}
                />
              </ListGroup>

              {chat.kind === "GroupV2" ? (
                <GroupAdminSection
                  chat={chat}
                  ownerAci={ownerAci}
                  renameDraft={renameDraft}
                  descriptionDraft={descriptionDraft}
                  newMember={newMember}
                  onRenameDraftChange={setRenameDraft}
                  onDescriptionDraftChange={setDescriptionDraft}
                  onNewMemberChange={setNewMember}
                  onCopy={onCopy}
                  onLeaveRequest={() => setConfirmAction("leave")}
                  runDesk={runDesk}
                />
              ) : null}

              <div className="flex flex-col gap-2">
                {chat.kind === "DirectChat" ? (
                  <Button
                    variant="outline"
                    className="min-h-11 w-full gap-2 text-destructive"
                    onClick={() => runDesk((desk) => desk.blockChat(chat.chat, !chat.blocked))}
                  >
                    <Ban aria-hidden className="size-4" />
                    {chat.blocked ? "Unblock contact" : "Block contact"}
                  </Button>
                ) : null}
                <Button
                  variant="outline"
                  className="min-h-11 w-full gap-2 text-destructive"
                  onClick={() => setConfirmAction("clear")}
                >
                  <Trash2 aria-hidden className="size-4" />
                  Clear chat
                </Button>
                {chat.kind !== "NoteToSelf" ? (
                  <Button
                    variant="outline"
                    className="min-h-11 w-full gap-2 text-destructive"
                    onClick={() => setConfirmAction("delete")}
                  >
                    <Trash2 aria-hidden className="size-4" />
                    Delete chat
                  </Button>
                ) : null}
              </div>
            </div>
          )}
        </SheetContent>
      </Sheet>

      <ConfirmDialog
        open={confirmAction !== "none"}
        title={
          confirmAction === "leave"
            ? `Leave ${chat.title}?`
            : confirmAction === "clear"
              ? `Clear chat with ${chat.title}?`
              : `Delete chat with ${chat.title}?`
        }
        destructive
        confirmLabel={
          confirmAction === "leave"
            ? "Leave group"
            : confirmAction === "clear"
              ? "Clear chat"
              : "Delete chat"
        }
        onCancel={() => setConfirmAction("none")}
        onConfirm={() => {
          const action = confirmAction;
          setConfirmAction("none");
          if (action === "leave") {
            onOpenChange(false);
            runDesk((desk) => desk.leaveGroup(chat.chat));
          } else if (action === "clear") {
            runDesk((desk) => desk.clearChat(chat.chat));
          } else if (action === "delete") {
            onOpenChange(false);
            runDesk((desk) => desk.deleteChat(chat.chat));
          }
        }}
      >
        {confirmAction === "leave"
          ? "You will stop receiving messages from this Signal group."
          : confirmAction === "clear"
            ? "Clears all messages in this chat on this device."
            : "Deletes this chat and its messages from this device."}
      </ConfirmDialog>
    </>
  );
}

/** Sensitive 60-digit Safety Number verification sheet (12x5 mono grid + QR + Mark as verified). */
export function SafetyNumberSheet({
  open,
  chat,
  safetyNumber,
  loading,
  onOpenChange,
  onVerify,
}: {
  readonly open: boolean;
  readonly chat: SignalChat | undefined;
  readonly safetyNumber: SignalSafetyNumber | undefined;
  readonly loading: boolean;
  readonly onOpenChange: (open: boolean) => void;
  readonly onVerify: () => void;
}) {
  if (chat === undefined) return null;
  const effectiveState = safetyNumber?.state ?? chat.safetyState;
  const verified = effectiveState === "Verified";
  const payload = safetyNumber?.chat === chat.chat ? safetyQrBytes(safetyNumber) : undefined;
  const groups = safetyNumber ? splitSafetyDigits(safetyNumber.digits60) : [];

  return (
    <Sheet open={open} onOpenChange={onOpenChange}>
      <SheetContent
        title="Safety number"
        closeLabel="Close safety number"
        data-alpha-sensitive="true"
        data-signal-surface="safety-number"
      >
        <div className="flex flex-col gap-4">
          <div className="text-sm font-semibold text-foreground">{chat.title}</div>

          {loading ? (
            <div className="flex justify-center py-8">
              <Spinner label="Loading safety number" />
            </div>
          ) : payload !== undefined ? (
            <>
              <div className="flex justify-center rounded-tile bg-secondary p-4">
                <WalletQr value={payload} label={`Safety number QR code for ${chat.title}`} />
              </div>
              <div
                aria-label="60-digit safety number"
                data-signal-safety-digits=""
                className="grid grid-cols-4 gap-2 rounded-tile bg-secondary p-4 text-center font-mono text-sm font-semibold text-foreground tabular-nums"
              >
                {groups.map((group, index) => (
                  // eslint-disable-next-line @eslint-react/no-array-index-key -- Fixed 12-group safety number grid.
                  <span key={index}>{group}</span>
                ))}
              </div>
              <Button
                variant={verified ? "secondary" : "primary"}
                className="min-h-12 w-full gap-2"
                disabled={verified}
                onClick={onVerify}
              >
                <ShieldCheck aria-hidden className="size-4" />
                {verified ? "Verified" : "Mark as verified"}
              </Button>
            </>
          ) : (
            <Banner variant="warn">Safety number is unavailable for this chat.</Banner>
          )}
        </div>
      </SheetContent>
    </Sheet>
  );
}

/** Linked Devices sheet: Primary-only companion linking (`signalPrimaryCanLinkCompanion`), verification review, and unlink dialog. */
export function LinkedDevicesSheet({
  open,
  shown,
  onOpenChange,
  onCompanionReviewChange,
  runDesk,
}: {
  readonly open: boolean;
  readonly shown: SignalShown;
  readonly onOpenChange: (open: boolean) => void;
  readonly onCompanionReviewChange: (reviewing: boolean) => void;
  readonly runDesk: RunDesk;
}) {
  const [uri, setUri] = useState("");
  const [reviewingUri, setReviewingUri] = useState<string | undefined>(undefined);
  const [uriError, setUriError] = useState<string | undefined>(undefined);
  const [unlinkTarget, setUnlinkTarget] = useState<{ readonly deviceId: number; readonly name: string } | undefined>(undefined);

  const stage = shown.status?.auth.stage ?? "SignedOut";
  const mode = shown.status?.auth.mode ?? "NoMode";
  const canLinkCompanion = signalPrimaryCanLinkCompanion(stage, mode);

  const closeSheet = (next: boolean) => {
    if (!next) {
      setReviewingUri(undefined);
      setUriError(undefined);
      onCompanionReviewChange(false);
    }
    onOpenChange(next);
  };

  const stageCompanion = () => {
    const trimmed = uri.trim();
    if (!isValidSignalLinkUri(trimmed)) {
      setUriError("Enter a valid device link.");
      return;
    }
    setUriError(undefined);
    setReviewingUri(trimmed);
    onCompanionReviewChange(true);
  };

  return (
    <>
      <Sheet open={open} onOpenChange={closeSheet}>
        <SheetContent
          title="Linked devices"
          closeLabel="Close linked devices"
          data-alpha-sensitive={reviewingUri !== undefined ? "true" : undefined}
        >
          <div className="flex flex-col gap-4">
            <SignalErrorBanner error={shown.actionError} runDesk={runDesk} />

            <ListGroup aria-label="Active Signal devices">
              {shown.devices.map((device) => (
                <ListRow
                  key={device.deviceId}
                  title={device.name}
                  detail={device.isPrimary ? "Primary device" : `Device #${device.deviceId}`}
                  leading={device.isPrimary ? <Smartphone aria-hidden /> : <Laptop aria-hidden />}
                  trailing={!device.isPrimary && canLinkCompanion ? (
                    <Button
                      variant="ghost"
                      size="sm"
                      className="min-h-11 text-destructive"
                      onClick={() => setUnlinkTarget({ deviceId: device.deviceId, name: device.name })}
                    >
                      Unlink
                    </Button>
                  ) : undefined}
                />
              ))}
            </ListGroup>

            {canLinkCompanion ? (
              reviewingUri !== undefined ? (
                <Card
                  data-alpha-sensitive="true"
                  data-signal-surface="companion-review"
                  className="flex flex-col gap-3 border-primary p-4"
                >
                  <div className="text-sm font-semibold text-foreground">Verify device</div>
                  <p className="rounded-md bg-secondary px-3 py-2 text-center font-mono text-xs tracking-caps text-foreground">
                    {signalLinkFingerprint(reviewingUri)}
                  </p>
                  <div className="flex gap-2">
                    <Button
                      variant="secondary"
                      className="min-h-11 flex-1"
                      onClick={() => {
                        setReviewingUri(undefined);
                        onCompanionReviewChange(false);
                      }}
                    >
                      Cancel
                    </Button>
                    <Button
                      variant="primary"
                      className="min-h-11 flex-1"
                      loading={shown.asking}
                      disabled={shown.asking}
                      onClick={() => {
                        const approved = reviewingUri;
                        setReviewingUri(undefined);
                        setUri("");
                        onCompanionReviewChange(false);
                        runDesk((desk) => desk.linkCompanion(approved, true));
                      }}
                    >
                      Approve link
                    </Button>
                  </div>
                </Card>
              ) : (
                <Card data-signal-companion-box="" className="flex flex-col gap-3 p-4">
                  <div className="text-sm font-semibold text-foreground">Link new device</div>
                  <Input
                    aria-label="Device link"
                    placeholder="Paste link code"
                    className="font-mono"
                    value={uri}
                    onChange={(event) => {
                      setUriError(undefined);
                      setUri(event.target.value);
                    }}
                  />
                  {uriError ? <Banner variant="destructive">{uriError}</Banner> : null}
                  <Button
                    variant="primary"
                    className="min-h-11 w-full"
                    disabled={uri.trim() === ""}
                    onClick={stageCompanion}
                  >
                    Link device
                  </Button>
                </Card>
              )
            ) : (
              <Banner variant="info">Linking new devices requires your primary Signal phone.</Banner>
            )}
          </div>
        </SheetContent>
      </Sheet>

      <ConfirmDialog
        open={unlinkTarget !== undefined}
        title={`Unlink ${unlinkTarget?.name ?? "device"}?`}
        destructive
        confirmLabel="Unlink"
        onCancel={() => setUnlinkTarget(undefined)}
        onConfirm={() => {
          if (unlinkTarget === undefined) return;
          const id = unlinkTarget.deviceId;
          setUnlinkTarget(undefined);
          runDesk((desk) => desk.unlinkDevice(id, true));
        }}
      >
        This device will no longer send or receive Signal messages.
      </ConfirmDialog>
    </>
  );
}

function SignalPrivacySection({
  privacy,
  onPickDefaultTimer,
  runDesk,
}: {
  readonly privacy: SignalPrivacySettings;
  readonly onPickDefaultTimer: () => void;
  readonly runDesk: RunDesk;
}) {
  return (
    <ListGroup aria-label="Signal privacy">
      <ListRow
        title="Read receipts"
        trailing={(
          <Switch
            aria-label="Read receipts"
            data-consequence="outward"
            data-screen-viewport-only=""
            checked={privacy.readReceipts}
            onCheckedChange={(checked) => runDesk((desk) => desk.updatePrivacy({ readReceipts: checked }))}
          />
        )}
      />
      <ListRow
        title="Typing indicators"
        trailing={(
          <Switch
            aria-label="Typing indicators"
            data-consequence="outward"
            data-screen-viewport-only=""
            checked={privacy.typingIndicators}
            onCheckedChange={(checked) => runDesk((desk) => desk.updatePrivacy({ typingIndicators: checked }))}
          />
        )}
      />
      <ListRow
        title="Link previews"
        trailing={(
          <Switch
            aria-label="Link previews"
            data-consequence="outward"
            data-screen-viewport-only=""
            checked={privacy.linkPreviews}
            onCheckedChange={(checked) => runDesk((desk) => desk.updatePrivacy({ linkPreviews: checked }))}
          />
        )}
      />
      <ListRow
        title="Sealed sender"
        trailing={(
          <Switch
            aria-label="Sealed sender"
            data-consequence="outward"
            data-screen-viewport-only=""
            checked={privacy.sealedSender}
            onCheckedChange={(checked) => runDesk((desk) => desk.updatePrivacy({ sealedSender: checked }))}
          />
        )}
      />
      <ListRow
        title="Default disappearing timer"
        detail={formatDisappearingLabel(privacy.defaultDisappearingSeconds)}
        leading={<Timer aria-hidden />}
        trailing={<ChevronRight aria-hidden />}
        onClick={onPickDefaultTimer}
      />
      <ListRow
        title="Who can see my number"
        trailing={(
          <Tabs
            value={privacy.phoneNumberSharing}
            onValueChange={(next) => {
              runDesk((desk) => desk.updatePrivacy({
                phoneNumberSharing: next as SignalPrivacySettings["phoneNumberSharing"],
              }));
            }}
          >
            <TabsList aria-label="Phone number sharing" data-consequence="outward">
              <TabsTrigger value="everybody" className="px-2 text-xs">Everyone</TabsTrigger>
              <TabsTrigger value="contacts" className="px-2 text-xs">Contacts</TabsTrigger>
              <TabsTrigger value="nobody" className="px-2 text-xs">Nobody</TabsTrigger>
            </TabsList>
          </Tabs>
        )}
      />
    </ListGroup>
  );
}

/** Signal Settings sheet: editable profile, Ask Alpha controls, privacy toggles, PIN & Registration Lock, devices, transfer, and sign-out. */
export function SignalSettingsSheet({
  open,
  shown,
  onOpenChange,
  onOpenProfile,
  onOpenPinLock,
  onOpenDevices,
  onOpenTransfer,
  runDesk,
}: {
  readonly open: boolean;
  readonly shown: SignalShown;
  readonly onOpenChange: (open: boolean) => void;
  readonly onOpenProfile: () => void;
  readonly onOpenPinLock: () => void;
  readonly onOpenDevices: () => void;
  readonly onOpenTransfer: () => void;
  readonly runDesk: RunDesk;
}) {
  const [confirmSignOut, setConfirmSignOut] = useState(false);
  const [pickingDefaultTimer, setPickingDefaultTimer] = useState(false);

  const profile = shown.status?.profile;
  const privacy: SignalPrivacySettings = shown.privacy ?? {
    readReceipts: true,
    typingIndicators: true,
    linkPreviews: true,
    sealedSender: true,
    defaultDisappearingSeconds: 0,
    phoneNumberSharing: "contacts",
  };
  const policy: SignalPolicy = shown.policy ?? {
    mode: "ProposalOnly",
    autoChats: [],
    allowAutoReact: false,
    undoWindowMs: 10000,
  };
  const mode = shown.status?.auth.mode ?? "NoMode";
  const isLinkedDevice = mode === "LinkedDevice";
  const signOutLabel = isLinkedDevice ? "Unlink device" : "Sign out";
  const regLockOn = shown.pinStatus?.regLock ?? profile?.regLock ?? false;
  const acceptedChats = shown.allChats.filter((chat) => chat.requestState === "Accepted" && !chat.archived);

  const applyPolicy = (next: SignalPolicy) => {
    runDesk((desk) => desk.updatePolicy(next));
  };

  return (
    <>
      <Sheet
        open={open}
        onOpenChange={(next) => {
          if (!next) setPickingDefaultTimer(false);
          onOpenChange(next);
        }}
      >
        <SheetContent
          title={pickingDefaultTimer ? "Default disappearing timer" : "Signal settings"}
          closeLabel="Close Signal settings"
          withAskAlpha
        >
          {pickingDefaultTimer ? (
            <div className="flex flex-col gap-3">
              <ListGroup data-consequence="outward">
                {SIGNAL_TIMER_OPTIONS.map((option) => (
                  <ListRow
                    key={option.seconds}
                    title={option.label}
                    trailing={privacy.defaultDisappearingSeconds === option.seconds ? <Check aria-hidden className="text-primary" /> : undefined}
                    onClick={() => {
                      runDesk((desk) => desk.updatePrivacy({ defaultDisappearingSeconds: option.seconds }));
                      setPickingDefaultTimer(false);
                    }}
                  />
                ))}
              </ListGroup>
              <Button variant="secondary" className="min-h-11 w-full" onClick={() => setPickingDefaultTimer(false)}>
                Back to settings
              </Button>
            </div>
          ) : (
            <div className="flex flex-col gap-4">
              <SignalErrorBanner error={shown.actionError} runDesk={runDesk} />
              <button
                type="button"
                aria-label="Edit Signal profile"
                onClick={() => {
                  onOpenChange(false);
                  onOpenProfile();
                }}
                className={cn(
                  focusRing,
                  "flex w-full items-center gap-3 rounded-tile border border-border/70 bg-card p-4 text-left transition-colors duration-fast ease-standard hover:bg-accent/50",
                )}
              >
                <Avatar name={profile?.displayName ?? "Signal"} src={profile?.avatar} size="md" />
                <div data-screen-withheld="" className="min-w-0 flex-1">
                  <div className="truncate text-base font-semibold text-foreground">
                    {profile?.displayName ?? "Signal account"}
                  </div>
                  {profile?.username ? (
                    <div className="truncate font-mono text-xs text-primary">{`@${profile.username}`}</div>
                  ) : null}
                  {profile?.about ? (
                    <div className="truncate text-xs text-muted-foreground">{profile.about}</div>
                  ) : null}
                  {profile?.phone ? (
                    <div className="truncate font-mono text-xs text-muted-foreground">{profile.phone}</div>
                  ) : null}
                </div>
                <span className="rounded-chip bg-secondary px-2.5 py-1 text-xs font-semibold text-secondary-foreground">
                  {mode === "PrimaryDevice" ? "Primary" : "Linked"}
                </span>
                <ChevronRight aria-hidden className="size-4 shrink-0 text-muted-foreground" />
              </button>

              <Card data-signal-agent-controls="" data-screen-withheld="" className="flex flex-col gap-3 p-4">
                <div className="flex items-center gap-1.5 text-sm font-semibold text-foreground">
                  <Sliders aria-hidden className="size-4 text-primary" />
                  Ask Alpha
                </div>
                <Tabs
                  value={policy.mode}
                  onValueChange={(next) => applyPolicy({ ...policy, mode: next as PolicyMode })}
                >
                  <TabsList aria-label="Ask Alpha mode">
                    <TabsTrigger value="ProposalOnly">Ask before sending</TabsTrigger>
                    <TabsTrigger value="AutoReplyAllowlist">Auto-reply</TabsTrigger>
                  </TabsList>
                </Tabs>
                {policy.mode === "AutoReplyAllowlist" ? (
                  <>
                    {acceptedChats.length > 0 ? (
                      <ListGroup aria-label="Allowlisted Signal chats">
                        {acceptedChats.map((chat) => {
                          const allowed = policy.autoChats.includes(chat.chat);
                          return (
                            <ListRow
                              key={chat.chat}
                              title={chat.title}
                              detail={allowed ? "Auto-reply" : "Ask first"}
                              trailing={(
                                <Switch
                                  aria-label={`Allow auto-reply in ${chat.title}`}
                                  checked={allowed}
                                  onCheckedChange={(checked) => {
                                    const nextAutoChats = checked
                                      ? [...new Set([...policy.autoChats, chat.chat])]
                                      : policy.autoChats.filter((id) => id !== chat.chat);
                                    applyPolicy({ ...policy, autoChats: nextAutoChats });
                                  }}
                                />
                              )}
                            />
                          );
                        })}
                      </ListGroup>
                    ) : null}
                    <div className="flex items-center justify-between gap-2">
                      <span className="text-xs font-medium text-muted-foreground">Undo window</span>
                      <div className="flex gap-1.5">
                        {SIGNAL_UNDO_WINDOWS_MS.map((option) => (
                          <Button
                            key={option.ms}
                            variant={policy.undoWindowMs === option.ms ? "primary" : "secondary"}
                            size="sm"
                            className="min-h-11 px-3"
                            onClick={() => applyPolicy({ ...policy, undoWindowMs: option.ms })}
                          >
                            {option.label}
                          </Button>
                        ))}
                      </div>
                    </div>
                  </>
                ) : null}
              </Card>

              <SignalPrivacySection
                privacy={privacy}
                onPickDefaultTimer={() => setPickingDefaultTimer(true)}
                runDesk={runDesk}
              />

              <ListGroup>
                <ListRow
                  title="Signal PIN & Registration Lock"
                  detail={regLockOn ? "Registration Lock on" : "PIN set"}
                  leading={<ShieldCheck aria-hidden />}
                  trailing={<ChevronRight aria-hidden />}
                  onClick={() => {
                    onOpenChange(false);
                    onOpenPinLock();
                  }}
                />
                <ListRow
                  title="Linked devices"
                  detail={`${shown.devices.length} active`}
                  leading={<Laptop aria-hidden />}
                  trailing={<ChevronRight aria-hidden />}
                  onClick={() => {
                    onOpenChange(false);
                    onOpenDevices();
                  }}
                />
                <ListRow
                  title="Export or transfer account"
                  leading={<ArrowLeftRight aria-hidden />}
                  trailing={<ChevronRight aria-hidden />}
                  onClick={() => {
                    onOpenChange(false);
                    onOpenTransfer();
                  }}
                />
              </ListGroup>

              <Button
                variant="destructive"
                className="min-h-12 w-full gap-2"
                onClick={() => setConfirmSignOut(true)}
              >
                <LogOut aria-hidden className="size-4" />
                {signOutLabel}
              </Button>
            </div>
          )}
        </SheetContent>
      </Sheet>

      <ConfirmDialog
        open={confirmSignOut}
        title={isLinkedDevice ? "Unlink this device?" : "Sign out of Signal?"}
        destructive
        confirmLabel={signOutLabel}
        onCancel={() => setConfirmSignOut(false)}
        onConfirm={() => {
          setConfirmSignOut(false);
          onOpenChange(false);
          runDesk((desk) => desk.signOut());
        }}
      >
        Clears Signal messages and keys from this device.
      </ConfirmDialog>
    </>
  );
}
