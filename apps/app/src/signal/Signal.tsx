// spec/app/signal/index.md, "Story: Link and use my Signal account on my phone"; spec/app/signal/index.md, "Story: Shield sensitive Signal setup, companion linking and safety surfaces on the phone"; spec/app/signal/index.md, "Story: Share bounded Signal context with Ask Alpha only on non-sensitive authenticated views"
import type { SignalChat } from "@elizaos/plugin-signal-client";
import type { ManagedRuntime } from "effect";
import { Banner, Button, EmptyState, Screen, Spinner } from "@repo/ui";
import { MessageCircle } from "lucide-react";
import { useCallback, useMemo, useState } from "react";
import { signalShowsChats, signalShowsOnboardingHub } from "../../gen/app__signal.ts";
import { CopyToast, backButton, useCopyToast } from "../messaging/back.tsx";
import { useStore } from "../runtime/ui.tsx";
import {
  SignalDesk,
  type SignalShown,
  isSignalShownSensitive,
  knownSignalChatOf,
} from "./desk.vibe";
import { MigrateAccountFlow, SignalOnboardingScreen } from "./Onboarding.tsx";
import {
  ChatInfoSheet,
  LinkedDevicesSheet,
  NewChatSheet,
  NewGroupSheet,
  SafetyNumberSheet,
  SignalSettingsSheet,
} from "./Sheets.tsx";
import { SignalAlphaPanel } from "./SignalAlphaPanel.tsx";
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
  | "transfer";

/** Full Signal application screen coordinating onboarding, chats, threads, sheets, and integrated Ask Alpha. */
export function SignalScreen({ runtime, onBack }: SignalScreenProps) {
  const desk = useMemo(() => runtime.runSync(SignalDesk), [runtime]);
  const shown: SignalShown = useStore(desk.shown);
  const { toast, copy } = useCopyToast(runtime);

  const [sheet, setSheet] = useState<ActiveSheet>("none");
  const [alphaOpen, setAlphaOpen] = useState(false);
  const [composerDraft, setComposerDraft] = useState("");

  const runDesk = useCallback(
    (work: (target: SignalDesk.Shape) => ReturnType<SignalDesk.Shape["look"]>) => {
      void runtime.runPromiseExit(work(desk));
    },
    [desk, runtime],
  );

  const stage = shown.status?.auth.stage ?? "SignedOut";
  const httpStatus = shown.absent ? 404 : 200;
  const showsChats = shown.status !== undefined && signalShowsChats(stage);
  const showsOnboarding = shown.status !== undefined && signalShowsOnboardingHub(httpStatus, stage);
  const sensitive = isSignalShownSensitive(shown) || sheet === "safety-number" || sheet === "transfer";

  const activeChatId = shown.conversation.state.chat;
  const activeChat = knownSignalChatOf(shown, activeChatId);

  const openChat = useCallback((chat: SignalChat) => {
    setComposerDraft("");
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
      viewingSafety: next === "safety-number",
      linkingCompanion: false,
      migrating: next === "transfer",
    }));
    if (next === "linked-devices") {
      runDesk((target) => target.loadDevices());
    } else if (next === "settings") {
      runDesk((target) => target.loadPolicy());
      runDesk((target) => target.loadDevices());
    } else if (next === "safety-number" && activeChat !== undefined) {
      runDesk((target) => target.loadSafetyNumber(activeChat.chat));
    }
  }, [activeChat, runDesk]);

  const closeSheet = useCallback(() => {
    setSheet("none");
    runDesk((target) => target.setSurface({
      viewingSafety: false,
      linkingCompanion: false,
      migrating: false,
    }));
  }, [runDesk]);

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
          <p className="text-sm text-muted-foreground">Could not reach the Alpha agent.</p>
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
          <Banner variant="warn">Signal connection interrupted. Showing last synced state.</Banner>
        </div>
      ) : null}

      {activeChat !== undefined ? (
        <SignalThreadView
          runtime={runtime}
          shown={shown}
          chat={activeChat}
          composerDraft={composerDraft}
          onComposerDraftChange={setComposerDraft}
          onCloseChat={() => runDesk((target) => target.chat({ type: "closeChat" }))}
          onOpenInfo={() => openSheet("chat-info")}
          onOpenSafety={() => openSheet("safety-number")}
          onOpenAlpha={() => setAlphaOpen(true)}
          onCopy={copy}
          runDesk={runDesk}
        />
      ) : (
        <SignalChatsView
          shown={shown}
          onBack={onBack}
          onOpenChat={openChat}
          onOpenAlpha={() => setAlphaOpen(true)}
          onOpenNewChat={() => openSheet("new-chat")}
          onOpenNewGroup={() => openSheet("new-group")}
          onOpenLinkedDevices={() => openSheet("linked-devices")}
          onOpenSettings={() => openSheet("settings")}
          onEditProposal={() => {
            const pending = shown.proposal;
            if (pending === undefined) return;
            const targetChat = shown.list.chats.find((c) => c.chat === pending.chat);
            if (targetChat !== undefined) {
              openChat(targetChat);
              setComposerDraft(pending.text);
              runDesk((target) => target.decline());
            }
          }}
          runDesk={runDesk}
        />
      )}

      <NewChatSheet
        open={sheet === "new-chat"}
        onOpenChange={(open) => { if (!open) closeSheet(); }}
        onOpenGroup={() => openSheet("new-group")}
        onOpenNoteToSelf={() => {
          const note = shown.list.chats.find((c) => c.kind === "NoteToSelf");
          if (note !== undefined) openChat(note);
          else runDesk((target) => target.createChat("note:self", "Note to Self"));
        }}
        runDesk={runDesk}
      />

      <NewGroupSheet
        open={sheet === "new-group"}
        onOpenChange={(open) => { if (!open) closeSheet(); }}
        runDesk={runDesk}
      />

      <ChatInfoSheet
        open={sheet === "chat-info"}
        chat={activeChat}
        actionError={shown.actionError}
        onOpenChange={(open) => { if (!open) closeSheet(); }}
        onOpenSafety={() => openSheet("safety-number")}
        runDesk={runDesk}
      />

      <SafetyNumberSheet
        open={sheet === "safety-number"}
        chat={activeChat}
        safetyNumber={shown.safetyNumber}
        loading={shown.safetyLoading}
        onOpenChange={(open) => { if (!open) closeSheet(); }}
        onVerify={() => {
          if (activeChat !== undefined) {
            runDesk((target) => target.verifySafetyNumber(activeChat.chat));
          }
        }}
      />

      <LinkedDevicesSheet
        open={sheet === "linked-devices"}
        shown={shown}
        onOpenChange={(open) => { if (!open) closeSheet(); }}
        onCompanionReviewChange={(reviewing) => {
          runDesk((target) => target.setSurface({ linkingCompanion: reviewing }));
        }}
        runDesk={runDesk}
      />

      <SignalSettingsSheet
        open={sheet === "settings"}
        shown={shown}
        onOpenChange={(open) => { if (!open) closeSheet(); }}
        onOpenDevices={() => openSheet("linked-devices")}
        onOpenTransfer={() => openSheet("transfer")}
        runDesk={runDesk}
      />

      <SignalAlphaPanel
        open={alphaOpen}
        shown={shown}
        activeChat={activeChat}
        onOpenChange={setAlphaOpen}
        onEditProposal={shown.proposal === undefined ? undefined : () => {
          const pending = shown.proposal;
          if (pending === undefined) return;
          setAlphaOpen(false);
          const targetChat = shown.list.chats.find((c) => c.chat === pending.chat);
          if (targetChat !== undefined) openChat(targetChat);
          setComposerDraft(pending.text);
          runDesk((target) => target.decline());
        }}
        runDesk={runDesk}
      />

      <CopyToast message={toast} />
    </div>
  );
}
