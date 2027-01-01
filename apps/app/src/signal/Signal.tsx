// spec/app/signal/index.md, "Story: Link and use my Signal account on my phone"; spec/app/signal/index.md, "Story: Shield sensitive Signal setup, companion linking and safety surfaces on the phone"; spec/app/signal/index.md, "Story: Share bounded Signal context with Ask Alpha only on non-sensitive authenticated views"
import type { SignalChat } from "@elizaos/plugin-signal-client";
import type { Effect, ManagedRuntime } from "effect";
import { Banner, Button, EmptyState, Screen, Spinner } from "@repo/ui";
import { MessageCircle } from "lucide-react";
import { useCallback, useMemo, useState } from "react";
import { signalShowsChats, signalShowsOnboardingHub } from "../../gen/app__signal.ts";
import { reportScreenPress } from "../assistant/screen-dom.ts";
import { CopyToast, backButton, useCopyToast } from "../messaging/back.tsx";
import { useStore } from "../runtime/ui.tsx";
import { useStandaloneAppSurface } from "../shell/ui.tsx";
import {
  SignalDesk,
  type SignalShown,
  accountSessionKey,
  isSignalShownSensitive,
  knownSignalChatOf,
} from "./desk.vibe";
import { PinLockSheet, ProfileEditSheet } from "./AccountSheets.tsx";
import { MigrateAccountFlow, SignalOnboardingScreen } from "./Onboarding.tsx";
import {
  ChatInfoSheet,
  LinkedDevicesSheet,
  NewChatSheet,
  NewGroupSheet,
  SafetyNumberSheet,
  SignalSettingsSheet,
} from "./Sheets.tsx";
import { SignalChatsView } from "./SignalChatsView.tsx";
import { SignalThreadView } from "./SignalThreadView.tsx";

/** Runtime providing Alpha's resident `SignalDesk`. */
export type SignalRuntime = ManagedRuntime.ManagedRuntime<SignalDesk, unknown>;

export interface SignalScreenProps {
  readonly runtime: SignalRuntime;
  readonly onBack?: (() => void) | undefined;
}

type ActiveSheet =
  | "none"
  | "new-chat"
  | "new-group"
  | "chat-info"
  | "safety-number"
  | "linked-devices"
  | "settings"
  | "profile-edit"
  | "pin-lock"
  | "transfer";

function SignalScreenSheets({
  sheet,
  shown,
  activeChat,
  directContacts,
  onOpenChat,
  onOpenSheet,
  onCloseSheet,
  onCopy,
  runDesk,
  runDeskResult,
}: {
  readonly sheet: ActiveSheet;
  readonly shown: SignalShown;
  readonly activeChat: SignalChat | undefined;
  readonly directContacts: readonly SignalChat[];
  readonly onOpenChat: (chat: SignalChat) => void;
  readonly onOpenSheet: (next: ActiveSheet) => void;
  readonly onCloseSheet: () => void;
  readonly onCopy: (text: string, label?: string) => void;
  readonly runDesk: (work: (target: SignalDesk.Shape) => Effect.Effect<unknown, never, never>) => void;
  readonly runDeskResult: <A>(work: (target: SignalDesk.Shape) => Effect.Effect<A, never, never>) => Promise<A>;
}) {
  const launcherDraft = !useStandaloneAppSurface() && !isSignalShownSensitive(shown) && !shown.unreachable
    && shown.conversation.state.chat === "" && shown.proposal === undefined;
  return (
    <>
      <NewChatSheet
        open={sheet === "new-chat"}
        launcherDraft={launcherDraft}
        contacts={directContacts}
        chatThumbnails={shown.chatThumbnails}
        onOpenChange={(open) => { if (!open) onCloseSheet(); }}
        onSelectContact={onOpenChat}
        onOpenGroup={() => onOpenSheet("new-group")}
        onOpenNoteToSelf={() => {
          const note = shown.allChats.find((c) => c.kind === "NoteToSelf");
          if (note !== undefined) onOpenChat(note);
          else runDesk((target) => target.createChat("note:self", "Note to Self"));
        }}
        runDesk={runDesk}
      />

      <NewGroupSheet
        open={sheet === "new-group"}
        launcherDraft={launcherDraft}
        contacts={directContacts}
        chatThumbnails={shown.chatThumbnails}
        onOpenChange={(open) => { if (!open) onCloseSheet(); }}
        runDesk={runDesk}
      />

      <ChatInfoSheet
        open={sheet === "chat-info"}
        chat={activeChat}
        avatarSrc={activeChat !== undefined ? shown.chatThumbnails[activeChat.chat] : undefined}
        ownerAci={shown.status?.profile?.aci}
        now={shown.now}
        actionError={shown.actionError}
        onOpenChange={(open) => { if (!open) onCloseSheet(); }}
        onOpenSafety={() => onOpenSheet("safety-number")}
        onCopy={onCopy}
        runDesk={runDesk}
      />

      <SafetyNumberSheet
        open={sheet === "safety-number"}
        chat={activeChat}
        safetyNumber={shown.safetyNumber}
        loading={shown.safetyLoading}
        onOpenChange={(open) => { if (!open) onCloseSheet(); }}
        onVerify={() => {
          const displayed = shown.safetyNumber;
          if (activeChat !== undefined && displayed?.chat === activeChat.chat) {
            runDesk((target) => target.verifySafetyNumber(displayed));
          }
        }}
      />

      <LinkedDevicesSheet
        open={sheet === "linked-devices"}
        shown={shown}
        onOpenChange={(open) => { if (!open) onCloseSheet(); }}
        onCompanionReviewChange={(reviewing) => {
          runDesk((target) => target.setSurface({ linkingCompanion: reviewing }));
        }}
        runDesk={runDesk}
      />

      <SignalSettingsSheet
        open={sheet === "settings"}
        shown={shown}
        onOpenChange={(open) => { if (!open) onCloseSheet(); }}
        onOpenProfile={() => onOpenSheet("profile-edit")}
        onOpenPinLock={() => onOpenSheet("pin-lock")}
        onOpenDevices={() => onOpenSheet("linked-devices")}
        onOpenTransfer={() => onOpenSheet("transfer")}
        runDesk={runDesk}
      />

      <ProfileEditSheet
        open={sheet === "profile-edit"}
        profile={shown.status?.profile}
        actionError={shown.actionError}
        onOpenChange={(open) => { if (!open) onCloseSheet(); }}
        runDeskResult={runDeskResult}
      />

      <PinLockSheet
        open={sheet === "pin-lock"}
        regLock={shown.pinStatus?.regLock ?? shown.status?.profile?.regLock ?? false}
        pinSet={shown.pinStatus?.pinSet ?? true}
        actionError={shown.actionError}
        onOpenChange={(open) => { if (!open) onCloseSheet(); }}
        runDeskResult={runDeskResult}
      />
    </>
  );
}

/** Full Signal application screen coordinating onboarding, chats, threads, sheets, and integrated Ask Alpha. */
export function SignalScreen({ runtime, onBack }: SignalScreenProps) {
  const desk = useMemo(() => runtime.runSync(SignalDesk), [runtime]);
  const shown: SignalShown = useStore(desk.shown);
  return <SignalSessionScreen key={accountSessionKey(shown.status)} runtime={runtime} onBack={onBack} desk={desk} shown={shown} />;
}

function SignalSessionScreen({ runtime, onBack, desk, shown }: SignalScreenProps & {
  readonly desk: SignalDesk.Shape;
  readonly shown: SignalShown;
}) {
  const { toast, copy } = useCopyToast(runtime);

  const [sheet, setSheet] = useState<ActiveSheet>("none");
  const [draft, setDraft] = useState({ chat: "", text: "" });

  const runDesk = useCallback(
    (work: (target: SignalDesk.Shape) => Effect.Effect<unknown, never, never>) => {
      void runtime.runPromiseExit(work(desk));
    },
    [desk, runtime],
  );

  const runDeskResult = useCallback(
    <A,>(work: (target: SignalDesk.Shape) => Effect.Effect<A, never, never>): Promise<A> =>
      runtime.runPromise(work(desk)),
    [desk, runtime],
  );

  const stage = shown.status?.auth.stage ?? "SignedOut";
  const httpStatus = shown.absent ? 404 : 200;
  const showsChats = shown.status !== undefined && signalShowsChats(stage);
  const showsOnboarding = shown.status !== undefined && signalShowsOnboardingHub(httpStatus, stage);
  const sensitive = isSignalShownSensitive(shown)
    || sheet === "safety-number"
    || sheet === "pin-lock"
    || sheet === "transfer";

  const activeChatId = shown.conversation.state.chat;
  const activeChat = knownSignalChatOf(shown, activeChatId);
  const directContacts = useMemo(
    () => shown.allChats.filter((chat) => chat.kind === "DirectChat" && !chat.blocked && chat.requestState === "Accepted"),
    [shown.allChats],
  );

  const openChat = useCallback((chat: SignalChat, initialDraft = "") => {
    setDraft({ chat: chat.chat, text: initialDraft });
    runDesk((target) => target.chat({
      type: "openChat",
      opening: {
        chat: chat.chat,
        kind: chat.kind,
        isMember: chat.isMember,
        isAdmin: chat.isAdmin,
        adminOnly: chat.adminOnly,
        requestState: chat.requestState,
        safetyState: chat.safetyState,
        seconds: chat.disappearingSeconds,
        front: true,
      },
    }));
  }, [runDesk]);

  const openSheet = useCallback((next: ActiveSheet) => {
    setSheet(next);
    runDesk((target) => target.setSurface({
      viewingSafety: next === "safety-number" || next === "pin-lock",
      linkingCompanion: false,
      migrating: next === "transfer",
    }));
    if (next === "linked-devices") {
      runDesk((target) => target.loadDevices());
    } else if (next === "settings") {
      runDesk((target) => target.loadPolicy());
      runDesk((target) => target.loadPrivacy());
      runDesk((target) => target.loadDevices());
    } else if (next === "profile-edit" || next === "pin-lock") {
      runDesk((target) => target.clearError());
    } else if (next === "safety-number" && activeChat !== undefined) {
      runDesk((target) => target.clearSafetyNumber());
      runDesk((target) => target.loadSafetyNumber(activeChat.chat));
    }
  }, [activeChat, runDesk]);

  const closeSheet = useCallback(() => {
    setSheet((current) => {
      if (current === "safety-number") {
        runDesk((target) => target.clearSafetyNumber());
      }
      return "none";
    });
    runDesk((target) => target.setSurface({
      viewingSafety: false,
      linkingCompanion: false,
      migrating: false,
    }));
  }, [runDesk]);

  const editPendingProposal = useCallback(() => {
    const pending = shown.proposal;
    if (pending === undefined) return;
    const targetChat = knownSignalChatOf(shown, pending.chat);
    if (targetChat === undefined) return;
    if (activeChat?.chat === targetChat.chat) {
      setDraft({ chat: targetChat.chat, text: pending.text });
    } else {
      openChat(targetChat, pending.text);
    }
  }, [activeChat, openChat, shown]);

  if (shown.status === undefined && !shown.absent && !shown.unreachable) {
    return (
      <Screen as="div" title="Signal" leading={backButton(onBack)} data-alpha-sensitive="true">
        <div className="flex justify-center py-8">
          <Spinner label="Loading Signal" />
        </div>
      </Screen>
    );
  }

  if (shown.absent) {
    return (
      <Screen as="div" title="Signal" leading={backButton(onBack)} data-alpha-sensitive="true">
        <EmptyState title="Signal is not on this phone yet" icon={<MessageCircle />} />
      </Screen>
    );
  }

  if (shown.unreachable && shown.status === undefined) {
    return (
      <Screen as="div" title="Signal" leading={backButton(onBack)} data-alpha-sensitive="true">
        <EmptyState title="Signal unreachable" icon={<MessageCircle />}>
          <p className="text-sm text-muted-foreground">Can&apos;t connect right now.</p>
          <Button variant="secondary" className="mt-2 min-h-11" onClick={() => runDesk((target) => target.look())}>
            Try again
          </Button>
        </EmptyState>
      </Screen>
    );
  }

  if (showsOnboarding || !showsChats) {
    return (
      <>
        <SignalOnboardingScreen
          shown={shown}
          onBack={onBack}
          onCopy={copy}
          runDesk={runDesk}
        />
        <CopyToast message={toast} />
      </>
    );
  }

  if (sheet === "transfer") {
    return (
      <div data-alpha-sensitive="true" className="h-full min-h-0">
        <MigrateAccountFlow
          shown={shown}
          onBackToHub={closeSheet}
          runDesk={runDesk}
        />
        <CopyToast message={toast} />
      </div>
    );
  }

  return (
    <div
      data-alpha-sensitive={sensitive ? "true" : undefined}
      className="h-full min-h-0 bg-background text-foreground"
    >
      {shown.unreachable ? (
        <div className="mx-auto w-full max-w-(--breakpoint-md) px-3 pt-2">
          <Banner variant="warn">Offline · Showing saved messages</Banner>
        </div>
      ) : null}

      {activeChat !== undefined ? (
        <SignalThreadView
          key={activeChat.chat}
          runtime={runtime}
          shown={shown}
          chat={activeChat}
          canLoadOlder={desk.chatCan({ type: "loadOlder" })}
          composerDraft={draft.chat === activeChat.chat ? draft.text : ""}
          onComposerDraftChange={(text) => setDraft({ chat: activeChat.chat, text })}
          onCloseChat={() => runDesk((target) => target.chat({ type: "closeChat" }))}
          onOpenInfo={() => openSheet("chat-info")}
          onOpenSafety={() => openSheet("safety-number")}
          onCopy={copy}
          runDesk={runDesk}
        />
      ) : (
        <SignalChatsView
          shown={shown}
          canLoadMore={desk.listCan({ type: "loadMore" })}
          onMarkListedRead={(item) => {
            const marking = runDeskResult((target) => target.markListedRead(shown.listedRead));
            reportScreenPress(item, marking.then((result) => result === "Retired" ? false : () => result === "Marked" && !item.isConnected));
          }}
          onBack={onBack}
          onOpenChat={(chat) => openChat(chat)}
          onOpenNewChat={() => openSheet("new-chat")}
          onOpenNewGroup={() => openSheet("new-group")}
          onOpenLinkedDevices={() => openSheet("linked-devices")}
          onOpenSettings={() => openSheet("settings")}
          onEditProposal={editPendingProposal}
          runDesk={runDesk}
        />
      )}

      <SignalScreenSheets
        sheet={sheet}
        shown={shown}
        activeChat={activeChat}
        directContacts={directContacts}
        onOpenChat={(chat) => openChat(chat)}
        onOpenSheet={openSheet}
        onCloseSheet={closeSheet}
        onCopy={copy}
        runDesk={runDesk}
        runDeskResult={runDeskResult}
      />

      <CopyToast message={toast} />
    </div>
  );
}
