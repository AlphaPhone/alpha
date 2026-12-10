// spec/app/signal/index.md, "Story: Shield sensitive Signal setup, companion linking and safety surfaces on the phone"; spec/app/signal/index.md, "Only a primary authenticated Signal device offers companion device linking on the phone"; spec/app/signal/index.md, "An agent-proposed Signal send dispatches only after the owner explicitly approves a pending proposal"
import type {
  PolicyMode,
  SignalChat,
  SignalDisappearingTimer,
  SignalPolicy,
  SignalProposal,
  SignalSafetyNumber,
} from "@elizaos/plugin-signal-client";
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
} from "@repo/ui";
import {
  Archive,
  ArrowLeftRight,
  Ban,
  BellOff,
  Check,
  ChevronRight,
  Laptop,
  LogOut,
  Pencil,
  Pin,
  ShieldAlert,
  ShieldCheck,
  Sliders,
  Smartphone,
  Sparkles,
  Timer,
  UserPlus,
  Users,
} from "lucide-react";
import { useState } from "react";
import { signalPrimaryCanLinkCompanion } from "../../gen/app__signal.ts";
import {
  SIGNAL_TIMER_OPTIONS,
  SIGNAL_UNDO_WINDOWS_MS,
  formatDisappearingLabel,
  isValidSignalLinkUri,
  proposalActionLabel,
  signalLinkFingerprint,
  splitSafetyDigits,
} from "./helpers.ts";
import type { SignalDesk, SignalShown } from "./desk.vibe";

type RunDesk = (work: (desk: SignalDesk.Shape) => ReturnType<SignalDesk.Shape["look"]>) => void;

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
        <div className="flex items-center justify-between gap-2">
          <span className="inline-flex min-w-0 items-center gap-1.5 text-xs font-semibold text-primary">
            <Sparkles aria-hidden className="size-3.5 shrink-0" />
            <span className="truncate">{`Alpha proposal · ${proposal.title}`}</span>
          </span>
          <span className="shrink-0 rounded-chip bg-background px-2 py-0.5 text-2xs font-semibold text-muted-foreground">
            Pending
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

/** Sheet for starting a new direct Signal conversation, jumping to Note to Self, or creating a group. */
export function NewChatSheet({
  open,
  onOpenChange,
  onOpenGroup,
  onOpenNoteToSelf,
  runDesk,
}: {
  readonly open: boolean;
  readonly onOpenChange: (open: boolean) => void;
  readonly onOpenGroup: () => void;
  readonly onOpenNoteToSelf: () => void;
  readonly runDesk: RunDesk;
}) {
  const [recipient, setRecipient] = useState("");
  const [title, setTitle] = useState("");

  const submit = () => {
    const trimmed = recipient.trim();
    if (trimmed === "") return;
    runDesk((desk) => desk.createChat(trimmed, title.trim() === "" ? undefined : title.trim()));
    setRecipient("");
    setTitle("");
    onOpenChange(false);
  };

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
            <Label htmlFor="signal-new-chat-recipient">Phone number or ACI</Label>
            <Input
              id="signal-new-chat-recipient"
              aria-label="Recipient phone or ACI"
              placeholder="+14155550199 or aci:..."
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
              placeholder="Contact name"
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
              detail="Encrypted scratchpad"
              leading={<Pencil aria-hidden />}
              onClick={() => {
                onOpenChange(false);
                onOpenNoteToSelf();
              }}
            />
          </ListGroup>
        </div>
      </SheetContent>
    </Sheet>
  );
}

/** Sheet for creating a new Signal Group V2 conversation with members and disappearing timer. */
export function NewGroupSheet({
  open,
  onOpenChange,
  runDesk,
}: {
  readonly open: boolean;
  readonly onOpenChange: (open: boolean) => void;
  readonly runDesk: RunDesk;
}) {
  const [title, setTitle] = useState("");
  const [membersText, setMembersText] = useState("");
  const [timer, setTimer] = useState<SignalDisappearingTimer>(0);
  const [adminOnly, setAdminOnly] = useState(false);

  const members = membersText
    .split(/[\n,]+/u)
    .map((item) => item.trim())
    .filter((item) => item !== "");

  const submit = () => {
    if (title.trim() === "" || members.length === 0) return;
    runDesk((desk) => desk.createGroup({
      title: title.trim(),
      members,
      disappearingSeconds: timer,
      adminOnly,
    }));
    setTitle("");
    setMembersText("");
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
              placeholder="Hardware Pilot"
              value={title}
              onChange={(event) => setTitle(event.target.value)}
            />
          </div>
          <div className="flex flex-col gap-1.5">
            <Label htmlFor="signal-group-members">Members (comma-separated ACIs or phones)</Label>
            <Input
              id="signal-group-members"
              aria-label="Group members"
              placeholder="+14155550101, +14155550102"
              value={membersText}
              onChange={(event) => setMembersText(event.target.value)}
            />
          </div>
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

/** Chat and Group V2 Info sheet with mute/pin/archive/disappearing timer/members/leave/block controls. */
export function ChatInfoSheet({
  open,
  chat,
  actionError,
  onOpenChange,
  onOpenSafety,
  runDesk,
}: {
  readonly open: boolean;
  readonly chat: SignalChat | undefined;
  readonly actionError?: string | undefined;
  readonly onOpenChange: (open: boolean) => void;
  readonly onOpenSafety: () => void;
  readonly runDesk: RunDesk;
}) {
  const [pickingTimer, setPickingTimer] = useState(false);
  const [renameDraft, setRenameDraft] = useState("");
  const [newMember, setNewMember] = useState("");
  const [confirmLeave, setConfirmLeave] = useState(false);

  if (chat === undefined) return null;

  return (
    <>
      <Sheet
        open={open}
        onOpenChange={(next) => {
          if (!next) setPickingTimer(false);
          onOpenChange(next);
        }}
      >
        <SheetContent
          title={pickingTimer ? "Disappearing messages" : chat.kind === "GroupV2" ? "Group info" : "Chat info"}
          closeLabel="Close chat info"
        >
          {pickingTimer ? (
            <div className="flex flex-col gap-3">
              <ListGroup>
                {SIGNAL_TIMER_OPTIONS.map((option) => (
                  <ListRow
                    key={option.seconds}
                    title={option.label}
                    trailing={chat.disappearingSeconds === option.seconds ? <Check aria-hidden className="text-primary" /> : undefined}
                    onClick={() => {
                      runDesk((desk) => desk.setDisappearing(chat.chat, option.seconds));
                      setPickingTimer(false);
                    }}
                  />
                ))}
              </ListGroup>
              <Button variant="secondary" className="min-h-11 w-full" onClick={() => setPickingTimer(false)}>
                Back to info
              </Button>
            </div>
          ) : (
            <div className="flex flex-col gap-4">
              <SignalErrorBanner error={actionError} runDesk={runDesk} />
              <div className="flex flex-col items-center gap-1.5 text-center">
                <Avatar name={chat.title} size="lg" />
                <div className="text-lg font-semibold text-foreground">{chat.title}</div>
                {chat.phone ? <div className="font-mono text-xs text-muted-foreground">{chat.phone}</div> : null}
                <span
                  className={cn(
                    "inline-flex items-center gap-1 rounded-chip bg-secondary px-3 py-1 text-xs font-semibold",
                    chat.safetyState === "Verified"
                      ? "text-ok"
                      : chat.safetyState === "Changed"
                        ? "text-warn"
                        : "text-muted-foreground",
                  )}
                >
                  {chat.safetyState === "Changed" ? (
                    <ShieldAlert aria-hidden className="size-3.5" />
                  ) : (
                    <ShieldCheck aria-hidden className="size-3.5" />
                  )}
                  {chat.safetyState === "Verified"
                    ? "Safety number verified"
                    : chat.safetyState === "Changed"
                      ? "Safety number changed"
                      : "Unverified"}
                </span>
              </div>

              <ListGroup>
                <ListRow
                  title="Mute notifications"
                  leading={<BellOff aria-hidden />}
                  trailing={(
                    <Switch
                      aria-label="Mute notifications"
                      checked={chat.muted}
                      onCheckedChange={(checked) => runDesk((desk) => desk.muteChat(chat.chat, checked))}
                    />
                  )}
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
                  onClick={() => setPickingTimer(true)}
                />
                {chat.kind !== "NoteToSelf" ? (
                  <ListRow
                    title="View safety number"
                    detail="60-digit fingerprint & QR"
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
                <div className="flex flex-col gap-3">
                  {chat.isAdmin ? (
                    <Card className="flex flex-col gap-2.5 p-3.5">
                      <div className="flex gap-2">
                        <Input
                          aria-label="Rename group"
                          placeholder="New group name"
                          value={renameDraft}
                          onChange={(event) => setRenameDraft(event.target.value)}
                        />
                        <Button
                          variant="secondary"
                          className="min-h-11 shrink-0"
                          disabled={renameDraft.trim() === ""}
                          onClick={() => {
                            runDesk((desk) => desk.updateGroup(chat.chat, { title: renameDraft.trim() }));
                            setRenameDraft("");
                          }}
                        >
                          Rename
                        </Button>
                      </div>
                      <div className="flex gap-2">
                        <Input
                          aria-label="Add member"
                          placeholder="Add member phone or ACI"
                          value={newMember}
                          onChange={(event) => setNewMember(event.target.value)}
                        />
                        <Button
                          variant="secondary"
                          className="min-h-11 shrink-0 gap-1"
                          disabled={newMember.trim() === ""}
                          onClick={() => {
                            runDesk((desk) => desk.addGroupMembers(chat.chat, [newMember.trim()]));
                            setNewMember("");
                          }}
                        >
                          <UserPlus aria-hidden className="size-4" />
                          Add
                        </Button>
                      </div>
                    </Card>
                  ) : null}

                  {chat.members && chat.members.length > 0 ? (
                    <ListGroup aria-label="Group members">
                      {chat.members.map((member) => (
                        <ListRow
                          key={member.aci}
                          title={member.name ?? member.phone ?? member.aci}
                          detail={member.role === "admin" ? "Admin" : "Member"}
                          trailing={chat.isAdmin ? (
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
                              ) : null}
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
                      ))}
                    </ListGroup>
                  ) : null}

                  <Button
                    variant="outline"
                    className="min-h-11 w-full text-destructive"
                    onClick={() => setConfirmLeave(true)}
                  >
                    Leave group
                  </Button>
                </div>
              ) : null}

              {chat.kind === "DirectChat" ? (
                <Button
                  variant="outline"
                  className="min-h-11 w-full gap-2 text-destructive"
                  onClick={() => runDesk((desk) => desk.respondRequest(chat.chat, chat.blocked ? "accept" : "block"))}
                >
                  <Ban aria-hidden className="size-4" />
                  {chat.blocked ? "Unblock contact" : "Block contact"}
                </Button>
              ) : null}
            </div>
          )}
        </SheetContent>
      </Sheet>

      <ConfirmDialog
        open={confirmLeave}
        title={`Leave ${chat.title}?`}
        destructive
        confirmLabel="Leave group"
        onCancel={() => setConfirmLeave(false)}
        onConfirm={() => {
          setConfirmLeave(false);
          onOpenChange(false);
          runDesk((desk) => desk.leaveGroup(chat.chat));
        }}
      >
        You will stop receiving messages from this Signal group.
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
          <div className="flex items-center justify-between gap-2">
            <span className="text-sm font-semibold text-foreground">{chat.title}</span>
            <span
              data-signal-safety-status=""
              className={cn(
                "rounded-chip bg-secondary px-2.5 py-1 text-xs font-semibold",
                verified ? "text-ok" : effectiveState === "Changed" ? "text-warn" : "text-muted-foreground",
              )}
            >
              {verified ? "Verified" : effectiveState === "Changed" ? "Changed" : "Unverified"}
            </span>
          </div>

          {loading ? (
            <div className="flex justify-center py-8">
              <Spinner label="Loading safety number" />
            </div>
          ) : safetyNumber ? (
            <>
              <div className="flex justify-center rounded-tile bg-secondary p-4">
                <WalletQr value={safetyNumber.digits60} label={`Safety number QR code for ${chat.title}`} />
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

/** Linked Devices sheet: Primary-only companion linking (`signalPrimaryCanLinkCompanion`), fingerprint review, and unlink dialog. */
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
      setUriError("Enter a valid sgnl://linkdevice?uuid=...&pub_key=... URI.");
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
            <div className="flex items-center gap-2">
              <span
                data-signal-device-mode=""
                className={cn(
                  "rounded-chip px-3 py-1 text-xs font-semibold",
                  canLinkCompanion ? "bg-primary/15 text-primary" : "bg-secondary text-secondary-foreground",
                )}
              >
                {canLinkCompanion ? "Primary device" : "Linked device"}
              </span>
              <span className="text-xs text-muted-foreground">{`${shown.devices.length} active`}</span>
            </div>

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
                  <div className="text-sm font-semibold text-foreground">Review companion key fingerprint</div>
                  <p className="rounded-md bg-secondary px-3 py-2 font-mono text-xs break-all text-foreground">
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
                  <div className="text-sm font-semibold text-foreground">Link new companion device</div>
                  <Input
                    aria-label="Companion device URI"
                    placeholder="sgnl://linkdevice?uuid=...&pub_key=..."
                    className="font-mono"
                    value={uri}
                    onChange={(event) => {
                      setUriError(undefined);
                      setUri(event.target.value);
                    }}
                  />
                  {uriError ? <Banner variant="destructive">{uriError}</Banner> : null}
                  {shown.actionError ? <Banner variant="destructive">{shown.actionError}</Banner> : null}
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

/** Signal Settings sheet: profile, Alpha Agent Controls (Proposal-Only vs Auto-Reply Allowlist), privacy, devices, transfer, sign-out. */
export function SignalSettingsSheet({
  open,
  shown,
  onOpenChange,
  onOpenDevices,
  onOpenTransfer,
  runDesk,
}: {
  readonly open: boolean;
  readonly shown: SignalShown;
  readonly onOpenChange: (open: boolean) => void;
  readonly onOpenDevices: () => void;
  readonly onOpenTransfer: () => void;
  readonly runDesk: RunDesk;
}) {
  const [confirmSignOut, setConfirmSignOut] = useState(false);

  const profile = shown.status?.profile;
  const policy: SignalPolicy = shown.policy ?? {
    mode: "ProposalOnly",
    autoChats: [],
    allowAutoReact: false,
    undoWindowMs: 10000,
  };
  const mode = shown.status?.auth.mode ?? "NoMode";
  const acceptedChats = shown.list.chats.filter((chat) => chat.requestState === "Accepted" && !chat.archived);

  const applyPolicy = (next: SignalPolicy) => {
    runDesk((desk) => desk.updatePolicy(next));
  };

  return (
    <>
      <Sheet open={open} onOpenChange={onOpenChange}>
        <SheetContent title="Signal settings" closeLabel="Close Signal settings">
          <div className="flex flex-col gap-4">
            <SignalErrorBanner error={shown.actionError} runDesk={runDesk} />
            <Card className="flex items-center gap-3 p-4">
              <Avatar name={profile?.displayName ?? "Signal"} size="md" />
              <div className="min-w-0 flex-1">
                <div className="truncate text-base font-semibold text-foreground">
                  {profile?.displayName ?? "Signal account"}
                </div>
                {profile?.phone ? (
                  <div className="truncate font-mono text-xs text-muted-foreground">{profile.phone}</div>
                ) : null}
              </div>
              <span className="rounded-chip bg-secondary px-2.5 py-1 text-xs font-semibold text-secondary-foreground">
                {mode === "PrimaryDevice" ? "Primary" : "Linked"}
              </span>
            </Card>

            <Card data-signal-agent-controls="" className="flex flex-col gap-3 p-4">
              <div className="flex items-center justify-between gap-2">
                <span className="inline-flex items-center gap-1.5 text-sm font-semibold text-foreground">
                  <Sliders aria-hidden className="size-4 text-primary" />
                  Alpha Agent Controls
                </span>
                <span className="rounded-chip bg-primary/15 px-2.5 py-0.5 text-xs font-semibold text-primary">
                  {policy.mode === "ProposalOnly" ? "Proposal-Only" : "Auto-Allowlist"}
                </span>
              </div>
              <Tabs
                value={policy.mode}
                onValueChange={(next) => applyPolicy({ ...policy, mode: next as PolicyMode })}
              >
                <TabsList aria-label="Alpha Agent policy mode">
                  <TabsTrigger value="ProposalOnly">Proposal-Only</TabsTrigger>
                  <TabsTrigger value="AutoReplyAllowlist">Auto-Reply Allowlist</TabsTrigger>
                </TabsList>
              </Tabs>
              {policy.mode === "AutoReplyAllowlist" && acceptedChats.length > 0 ? (
                <ListGroup aria-label="Allowlisted Signal chats">
                  {acceptedChats.slice(0, 6).map((chat) => {
                    const allowed = policy.autoChats.includes(chat.chat);
                    return (
                      <ListRow
                        key={chat.chat}
                        title={chat.title}
                        detail={allowed ? "Same-chat auto-reply allowed" : "Requires owner approval"}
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
            </Card>

            <ListGroup>
              <ListRow
                title="Signal PIN & Registration Lock"
                detail={profile?.regLock ? "Registration Lock active" : "Protected via SVR2"}
                leading={<ShieldCheck aria-hidden />}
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
              Sign out &amp; wipe
            </Button>
          </div>
        </SheetContent>
      </Sheet>

      <ConfirmDialog
        open={confirmSignOut}
        title="Sign out of Signal?"
        destructive
        confirmLabel="Sign out"
        onCancel={() => setConfirmSignOut(false)}
        onConfirm={() => {
          setConfirmSignOut(false);
          onOpenChange(false);
          runDesk((desk) => desk.signOut());
        }}
      >
        Wipes local Signal keys and session state on this device.
      </ConfirmDialog>
    </>
  );
}
