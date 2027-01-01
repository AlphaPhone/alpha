// @vitest-environment happy-dom
// spec/app/signal/index.md, "Story: Link and use my Signal account on my phone"; spec/app/signal/index.md, "Story: Protect the local Signal bridge and agent send proposals"; spec/app/signal/index.md, "Story: Open Signal from its notice"; spec/app/signal/index.md, "Story: Shield sensitive Signal setup, companion linking and safety surfaces on the phone"; spec/app/signal/index.md, "Story: Share bounded Signal context with Ask Alpha only on non-sensitive authenticated views"
import type {
  Account,
  SignalAttachmentData,
  SignalChat,
  SignalDevice,
  SignalDisappearingTimer,
  SignalMessage,
  SignalPinStatus,
  SignalPolicy,
  SignalPrivacySettings,
  SignalProposal,
  SignalSafetyNumber,
  SignalStatus,
} from "@elizaos/plugin-signal-client";
import { Effect } from "effect";
import { afterEach, describe, expect, it, vi } from "vitest";
import { Machine as Conversation } from "../gen/app__assistant.effect.vibe";
import { Machine as Prefs } from "../gen/app__settings__preferences.effect.vibe";
import { Machine as Shell } from "../gen/app__shell.effect.vibe";
import assistant from "../src/assistant/index.tsx";
import { type ScreenOperation, screenAction, screenReadCommand, screenReadReply, screenRunNow, screenShown, screenVisit } from "../src/assistant/screen-control.vibe";
import { MessagingBridge, boundedMessagingContext } from "../src/messaging/bridge.vibe";
import { From } from "../src/runtime/index.vibe";
import { signalAvatarSrc } from "../src/signal/helpers.ts";
import { SignalDesk } from "../src/signal/desk.vibe";
import { SIGNAL_MAX_ATTACHMENT_BYTES } from "../src/signal/helpers.ts";
import { button, choose, closeAll, drawn, fill, goHome, input, later, only, openOver, press, pressOnTop, shownText, underAct, until } from "./alpha.tsx";
import { tapNotice } from "./fakes/messaging.ts";
import { type Route, answering, readJsonBody } from "./fakes/routes.ts";
import { scene, services } from "./fakes/scene.ts";
import { fakeWorld } from "./fakes/world.vibe";

underAct();
afterEach(closeAll);

const SLOP_PATTERN = /\b(?:PQXDH|E\.164|SVR2|SAS|ACI)\b|Verify humanity|Backup payload|Backup MAC|Encrypted scratchpad|Alpha Agent Controls|Proposal-Only|Auto-Reply Allowlist|Sign out & wipe|Summarize, draft, or manage Signal/u;

interface FakeSseChannel {
  readonly push: (payload: unknown) => void;
  readonly close: () => void;
}

interface FakeSignalState {
  served: boolean;
  requireCaptcha: boolean;
  holdSend?: Promise<void>;
  failNextSend: string | undefined;
  failNextUpload: string | undefined;
  failNextProfile: string | undefined;
  failNextPin: string | undefined;
  status: SignalStatus;
  chats: SignalChat[];
  chatsPage2: SignalChat[];
  readonly messages: Map<string, SignalMessage[]>;
  readonly olderMessages: Map<string, SignalMessage[]>;
  readonly attachments: Map<string, SignalAttachmentData>;
  devices: SignalDevice[];
  readonly safetyNumbers: Map<string, SignalSafetyNumber>;
  policy: SignalPolicy;
  privacy: SignalPrivacySettings;
  pinStatus: SignalPinStatus;
  proposal: SignalProposal | undefined;
  readonly searched: string[];
  readonly readMarks: Array<{ readonly chat: string; readonly upTo: number }>;
  readonly sent: Array<{ readonly chat: string; readonly text: string; readonly replyTo?: number; readonly attachmentIds?: readonly string[] }>;
  readonly reacted: Array<{ readonly chat: string; readonly message: number; readonly emoji: string }>;
  readonly edited: Array<{ readonly chat: string; readonly message: number; readonly text: string }>;
  readonly deleted: Array<{ readonly chat: string; readonly message: number; readonly forEveryone: boolean }>;
  readonly timers: Array<{ readonly chat: string; readonly seconds: number }>;
  readonly mutes: Array<{ readonly chat: string; readonly muted: boolean; readonly mutedUntil?: number }>;
  readonly groupUpdates: Array<{ readonly id: string; readonly body: Record<string, unknown> }>;
  readonly inviteLinkUpdates: Array<{ readonly id: string; readonly body: Record<string, unknown> }>;
  readonly joinedLinks: string[];
  readonly blockedChats: Array<{ readonly chat: string; readonly blocked: boolean }>;
  readonly archivePaths: string[];
  readonly clearedChats: string[];
  readonly deletedChats: string[];
  readonly pinnedMessages: Array<{ readonly chat: string; readonly message: number | null }>;
  readonly forwarded: Array<{ readonly fromChat: string; readonly toChat: string; readonly message: number }>;
  readonly profileUpdates: Array<Record<string, unknown>>;
  readonly pinUpdates: Array<Record<string, unknown>>;
  readonly resends: string[];
  canceledOnboarding: number;
  readonly undoneProposals: number[];
  readonly unlinkedDevices: number[];
  readonly approvedProposals: number[];
  readonly declinedProposals: number[];
  readonly alphaMetadata: Array<Record<string, unknown> | undefined>;
  sseConnections: number;
  activeSse: FakeSseChannel | undefined;
  alphaNextReply: string;
  alphaStageProposal?: SignalProposal;
  backend?: string;
  websocketConnected?: boolean;
  statusState?: string;
  chatThumbnails?: Record<string, string>;
  uniqueDirectNames?: Record<string, boolean>;
  syncCalls: number;
  syncStatus?: number;
}

function emptyAuth(patch: Partial<Account> = {}): Account {
  return {
    stage: "ModeChoice",
    mode: "NoMode",
    work: "Idle",
    ticket: 0,
    credentialRev: 0,
    aciSet: false,
    deviceId: 0,
    floodUntil: 0,
    resendAt: 0,
    qrExpiresAt: 0,
    pinTriesLeft: 10,
    transferMethod: "NoTransfer",
    sasPending: false,
    companionReview: { showing: false, revision: 0, shown: 0 },
    companionUri: "",
    companionOp: { id: 0, outcome: "Planned" },
    unlinkReview: { showing: false, revision: 0, shown: 0 },
    unlinkTarget: 0,
    unlinkOp: { id: 0, outcome: "Planned" },
    linkedDevices: 0,
    clock: 0,
    trouble: "Fine",
    ...patch,
  };
}

function makeChat(id: string, title: string, patch: Partial<SignalChat> = {}): SignalChat {
  return {
    chat: id,
    title,
    kind: "DirectChat",
    unread: 0,
    pinned: false,
    muted: false,
    archived: false,
    blocked: false,
    requestState: "Accepted",
    safetyState: "Unverified",
    disappearingSeconds: 0,
    isMember: true,
    isAdmin: false,
    adminOnly: false,
    ...patch,
  };
}

function makeMsg(id: number, chat: string, text: string, patch: Partial<SignalMessage> = {}): SignalMessage {
  return {
    id,
    chat,
    senderId: chat,
    senderName: "Maya Chen",
    timestamp: 1_700_000_000_000 + id * 1000,
    text,
    out: false,
    reactions: [],
    ...patch,
  };
}

function createFakeSignalState(now: number, authenticated = false, mode: "PrimaryDevice" | "LinkedDevice" = "PrimaryDevice"): FakeSignalState {
  const maya = makeChat("aci:maya", "Maya Chen", {
    phone: "+14155550101",
    unread: 2,
    pinned: true,
    safetyState: "Verified",
    lastMessage: makeMsg(2, "aci:maya", "Can we review the thermal logs at 2pm?"),
  });
  const elena = makeChat("aci:elena", "Elena Rostova", {
    phone: "+14155550102",
    safetyState: "Changed",
    lastMessage: makeMsg(10, "aci:elena", "Switched to my new Alpha phone."),
  });
  const pilot = makeChat("group:pilot", "Alpha Hardware Pilot", {
    kind: "GroupV2",
    isAdmin: true,
    memberCount: 3,
    members: [
      { aci: "aci:owner", name: "Alex Rivera", role: "admin" },
      { aci: "aci:maya", name: "Maya Chen", role: "member" },
      { aci: "aci:elena", name: "Elena Rostova", role: "admin" },
    ],
    lastMessage: makeMsg(20, "group:pilot", "PVT units landed."),
  });
  const request = makeChat("aci:samira", "Samira Patel", {
    phone: "+14155550109",
    requestState: "PendingRequest",
    lastMessage: makeMsg(30, "aci:samira", "Hi, connecting from the summit."),
  });
  const note = makeChat("note:self", "Note to Self", {
    kind: "NoteToSelf",
    safetyState: "Verified",
  });

  const devices: SignalDevice[] = mode === "PrimaryDevice"
    ? [
        { deviceId: 1, name: "Alpha Phone", isPrimary: true, createdAt: now - 10_000, lastSeenAt: now },
        { deviceId: 2, name: "MacBook Pro", isPrimary: false, createdAt: now - 5_000, lastSeenAt: now },
      ]
    : [
        { deviceId: 1, name: "Primary iPhone", isPrimary: true, createdAt: now - 10_000, lastSeenAt: now },
        { deviceId: 2, name: "Alpha Phone", isPrimary: false, createdAt: now - 5_000, lastSeenAt: now },
      ];

  const messages = new Map<string, SignalMessage[]>([
    ["aci:maya", [
      makeMsg(2, "aci:maya", "Can we review the thermal logs at 2pm?", { replyTo: 1 }),
      makeMsg(1, "aci:maya", "Morning! Are you around today?"),
    ]],
    ["aci:elena", [makeMsg(10, "aci:elena", "Switched to my new Alpha phone.", { senderName: "Elena Rostova" })]],
    ["group:pilot", [makeMsg(20, "group:pilot", "PVT units landed.", { senderName: "Maya Chen" })]],
    ["aci:samira", [makeMsg(30, "aci:samira", "Hi, connecting from the summit.", { senderName: "Samira Patel" })]],
    ["note:self", []],
  ]);

  const safetyNumbers = new Map<string, SignalSafetyNumber>([
    ["aci:elena", {
      chat: "aci:elena",
      digits60: "272118869461206461925804777114775942157899894487988143090366",
      fingerprint: "CAISIgogdvBHyjr9sTpq6uGmCcW20y7xDJ4gpGvL1qMFTlq+R7IaIgogFKYOs2vlJVXEtpbLzd72ElJGPRDrq6bsn/AeQ0j6wQA=",
      state: "Changed",
    }],
    ["aci:maya", {
      chat: "aci:maya",
      digits60: "987654321098765432109876543210987654321098765432109876543210",
      fingerprint: "fp-maya-v1",
      state: "Verified",
    }],
  ]);

  return {
    served: true,
    requireCaptcha: false,
    failNextSend: undefined,
    failNextUpload: undefined,
    failNextProfile: undefined,
    failNextPin: undefined,
    status: {
      configured: true,
      now,
      auth: authenticated
        ? emptyAuth({ stage: "Authenticated", mode, aciSet: true, deviceId: mode === "PrimaryDevice" ? 1 : 2, credentialRev: 1, linkedDevices: mode === "PrimaryDevice" ? 1 : 0 })
        : emptyAuth(),
      ...(authenticated
        ? {
            profile: {
              aci: "aci:owner",
              phone: "+14155550199",
              displayName: "Alex Rivera",
              deviceId: mode === "PrimaryDevice" ? 1 : 2,
              deviceName: "Alpha Phone",
              mode,
              regLock: true,
            },
            linkedDevices: devices,
          }
        : {}),
    },
    chats: [maya, elena, pilot, request, note],
    chatsPage2: [],
    messages,
    olderMessages: new Map(),
    attachments: new Map(),
    devices,
    safetyNumbers,
    policy: {
      mode: "ProposalOnly",
      autoChats: [],
      allowAutoReact: false,
      undoWindowMs: 10000,
    },
    privacy: {
      readReceipts: true,
      typingIndicators: true,
      linkPreviews: true,
      sealedSender: true,
      defaultDisappearingSeconds: 0,
      phoneNumberSharing: "contacts",
    },
    pinStatus: { pinSet: true, regLock: true },
    proposal: undefined,
    searched: [],
    readMarks: [],
    sent: [],
    reacted: [],
    edited: [],
    deleted: [],
    timers: [],
    mutes: [],
    groupUpdates: [],
    inviteLinkUpdates: [],
    joinedLinks: [],
    blockedChats: [],
    archivePaths: [],
    clearedChats: [],
    deletedChats: [],
    pinnedMessages: [],
    forwarded: [],
    profileUpdates: [],
    pinUpdates: [],
    resends: [],
    canceledOnboarding: 0,
    undoneProposals: [],
    unlinkedDevices: [],
    approvedProposals: [],
    declinedProposals: [],
    alphaMetadata: [],
    sseConnections: 0,
    activeSse: undefined,
    alphaNextReply: "I drafted a Signal reply for Maya Chen. Review and approve below.",
    syncCalls: 0,
  };
}

function str(value: unknown, fallback = ""): string {
  return typeof value === "string" ? value : fallback;
}

function signalFakeRoutes(state: FakeSignalState, now: () => number, enableSse = false): Route[] {
  let msgSeq = 500;
  let attSeq = 1;
  let convSeq = 1;
  const encoder = new TextEncoder();
  const refused = (status: number, code: string, message = code) =>
    Response.json({ error: { code, message } }, { status });

  const markAuthenticated = (mode: "PrimaryDevice" | "LinkedDevice", displayName = "Alex Rivera", deviceName = "Alpha Phone"): SignalStatus => {
    const rev = state.status.auth.credentialRev + 1;
    state.status = {
      configured: true,
      now: now(),
      auth: emptyAuth({
        stage: "Authenticated",
        mode,
        aciSet: true,
        deviceId: mode === "PrimaryDevice" ? 1 : 2,
        credentialRev: rev,
        linkedDevices: mode === "PrimaryDevice" ? Math.max(0, state.devices.length - 1) : 0,
      }),
      profile: {
        aci: "aci:owner",
        phone: "+14155550199",
        displayName,
        deviceId: mode === "PrimaryDevice" ? 1 : 2,
        deviceName,
        mode,
        regLock: true,
      },
      linkedDevices: state.devices,
    };
    return state.status;
  };

  const sseRoute: Route = (request, url) => {
    if (!enableSse || request.method !== "GET" || url.pathname !== "/api/events") return undefined;
    state.sseConnections += 1;
    let ctrl: ReadableStreamDefaultController<Uint8Array> | undefined;
    let closed = false;
    const stream = new ReadableStream<Uint8Array>({
      start(controller) {
        ctrl = controller;
        state.activeSse = {
          push(payload) {
            if (closed || ctrl === undefined) return;
            const frame = JSON.stringify({ stream: "signal:account", payload });
            ctrl.enqueue(encoder.encode(`data: ${frame}\n\n`));
          },
          close() {
            if (closed) return;
            closed = true;
            try {
              ctrl?.close();
            } catch {
              return;
            }
          },
        };
      },
      cancel() {
        closed = true;
      },
    });
    return Promise.resolve(new Response(stream, {
      status: 200,
      headers: { "content-type": "text/event-stream", "cache-control": "no-cache" },
    }));
  };

  const alphaRoute: Route = (request, url) => {
    if (request.method === "POST" && url.pathname === "/api/conversations") {
      const id = `sig-conv-${convSeq++}`;
      const roomId = `sig-room-${convSeq}`;
      return Promise.resolve(Response.json({ conversation: { id, roomId, title: "Signal · Ask Alpha" } }));
    }
    const msgMatch = /^\/api\/conversations\/([^/]+)\/messages(?:\/stream)?$/u.exec(url.pathname);
    if (request.method === "POST" && msgMatch !== null) {
      return (async () => {
        const body = await readJsonBody(request);
        state.alphaMetadata.push(typeof body.metadata === "object" && body.metadata !== null ? body.metadata as Record<string, unknown> : undefined);
        if (state.alphaStageProposal !== undefined) {
          state.proposal = state.alphaStageProposal;
        }
        const reply = { text: state.alphaNextReply, messageId: `alpha-msg-${++msgSeq}`, actionResults: [] };
        if (url.pathname.endsWith("/stream")) {
          const sse = `event: done\ndata: ${JSON.stringify({ reply })}\n\n`;
          return new Response(sse, { status: 200, headers: { "content-type": "text/event-stream" } });
        }
        return Response.json(reply);
      })();
    }
    return undefined;
  };

  const signalRoute: Route = (request, url) => {
    if (!url.pathname.startsWith("/api/signal/account/")) return undefined;
    if (!state.served) return Promise.resolve(refused(404, "NOT_FOUND", "No Signal route"));
    const sub = url.pathname.slice("/api/signal/account/".length);
    return (async () => {
      const body = request.method === "GET" || request.method === "DELETE" ? {} : await readJsonBody(request);
      if (request.method === "GET" && sub === "status") {
        return Response.json({
          ...state.status,
          ...(state.backend !== undefined ? { backend: state.backend } : {}),
          ...(state.websocketConnected !== undefined ? { websocketConnected: state.websocketConnected } : {}),
          ...(state.statusState !== undefined ? { state: state.statusState } : {}),
          now: now(),
        });
      }
      if (request.method === "POST" && sub === "sync") {
        state.syncCalls += 1;
        const code = state.syncStatus ?? 200;
        if (code === 429) {
          return Response.json(
            { ok: false, requested: false, code: "RATE_LIMITED", error: "Wait 15 seconds before requesting another sync.", retryAfterSeconds: 15 },
            { status: 429 },
          );
        }
        return Response.json({ ok: true, requested: true }, { status: code });
      }
      if (request.method === "POST" && sub === "register/start") {
        state.status = {
          ...state.status,
          now: now(),
          auth: {
            ...state.status.auth,
            stage: state.requireCaptcha ? "RegisterCaptcha" : "RegisterVerify",
            mode: "PrimaryDevice",
            resendAt: now() + 30_000,
            trouble: state.requireCaptcha ? "CaptchaRequired" : "Fine",
          },
        };
        return Response.json(state.status);
      }
      if (request.method === "POST" && sub === "register/captcha") {
        const token = str(body.token);
        if (!token.startsWith("signalcaptcha://")) return refused(400, "SIGNAL_INVALID_CAPTCHA", "Invalid CAPTCHA");
        state.status = {
          ...state.status,
          now: now(),
          auth: { ...state.status.auth, stage: "RegisterVerify", resendAt: now() + 30_000, trouble: "Fine" },
        };
        return Response.json(state.status);
      }
      if (request.method === "POST" && sub === "register/resend") {
        state.resends.push(str(body.transport, "Sms"));
        state.status = {
          ...state.status,
          now: now(),
          auth: { ...state.status.auth, resendAt: now() + 30_000, trouble: "Fine" },
        };
        return Response.json(state.status);
      }
      if (request.method === "POST" && sub === "onboarding/cancel") {
        state.canceledOnboarding += 1;
        state.status = {
          ...state.status,
          now: now(),
          qrUri: undefined,
          sasCode: undefined,
          auth: emptyAuth({ stage: "ModeChoice", credentialRev: state.status.auth.credentialRev }),
        };
        return Response.json(state.status);
      }
      if (request.method === "POST" && sub === "register/verify") {
        if (str(body.code) !== "482910") {
          state.status = { ...state.status, now: now(), auth: { ...state.status.auth, trouble: "WrongCode" } };
          return Response.json(state.status);
        }
        state.status = { ...state.status, now: now(), auth: { ...state.status.auth, stage: "RegisterProfilePin", trouble: "Fine" } };
        return Response.json(state.status);
      }
      if (request.method === "POST" && sub === "register/profile-pin") {
        return Response.json(markAuthenticated("PrimaryDevice", str(body.displayName, "Alex Rivera")));
      }
      if (request.method === "POST" && sub === "sign-in/qr") {
        state.status = {
          ...state.status,
          now: now(),
          qrUri: "sgnl://linkdevice?uuid=link-uuid-01&pub_key=pubKeyAlpha0123456789",
          auth: { ...state.status.auth, stage: "LinkSecondaryQr", mode: "LinkedDevice", qrExpiresAt: now() + 300_000, trouble: "Fine" },
        };
        return Response.json(state.status);
      }
      if (request.method === "POST" && sub === "link/confirm") {
        const name = str(body.deviceName, "Alpha Phone");
        state.devices = [
          { deviceId: 1, name: "Primary iPhone", isPrimary: true, createdAt: now() - 10_000, lastSeenAt: now() },
          { deviceId: 2, name, isPrimary: false, createdAt: now(), lastSeenAt: now() },
        ];
        return Response.json(markAuthenticated("LinkedDevice", "Alex Rivera", name));
      }
      if (request.method === "POST" && sub === "migrate/start") {
        const method = str(body.method);
        if (method === "DirectDeviceTransfer") {
          state.status = {
            ...state.status,
            now: now(),
            qrUri: "sgnl://transfer?token=direct-01",
            sasCode: "741 852",
            auth: { ...state.status.auth, stage: "MigrateDeviceTransfer", transferMethod: "DirectDeviceTransfer", sasPending: true, trouble: "Fine" },
          };
          return Response.json(state.status);
        }
        if (method === "EncryptedBackupImport") {
          state.status = {
            ...state.status,
            now: now(),
            auth: { ...state.status.auth, stage: "MigrateBackupImport", transferMethod: "EncryptedBackupImport", trouble: "Fine" },
          };
          return Response.json(state.status);
        }
        state.status = {
          ...state.status,
          now: now(),
          auth: { ...state.status.auth, stage: "MigrateSvrPin", transferMethod: "Svr2PinRecovery", trouble: "Fine" },
        };
        return Response.json(state.status);
      }
      if (request.method === "POST" && sub === "migrate/verify") {
        const method = str(body.method);
        if (method === "Svr2PinRecovery") {
          if (state.status.auth.stage !== "MigrateSvrPin") {
            return refused(409, "SIGNAL_STEP_REFUSED", "Start recovery first");
          }
          if (str(body.pin) !== "1234") {
            const left = Math.max(0, state.status.auth.pinTriesLeft - 1);
            state.status = {
              ...state.status,
              now: now(),
              auth: { ...state.status.auth, stage: "MigrateSvrPin", pinTriesLeft: left, trouble: left === 0 ? "PinLocked" : "PinMismatch" },
            };
            return Response.json(state.status);
          }
          return Response.json(markAuthenticated("PrimaryDevice"));
        }
        if (method === "DirectDeviceTransfer") {
          if (body.matched !== true) {
            state.status = {
              ...state.status,
              now: now(),
              sasCode: undefined,
              auth: { ...state.status.auth, stage: "MigrateDeviceTransfer", sasPending: false, trouble: "TransferSasMismatch" },
            };
            return Response.json(state.status);
          }
          return Response.json(markAuthenticated("PrimaryDevice"));
        }
        if (method === "EncryptedBackupImport") {
          if (state.status.auth.stage !== "MigrateBackupImport") {
            return refused(409, "SIGNAL_STEP_REFUSED", "Start backup import first");
          }
          if (str(body.backupPayload) === "" || str(body.backupMac) === "") {
            return refused(400, "missing_backup_payload_or_mac", "Missing backup payload or MAC");
          }
          return Response.json(markAuthenticated("PrimaryDevice"));
        }
      }
      if (request.method === "POST" && sub === "sign-out") {
        state.status = { configured: true, now: now(), auth: emptyAuth({ stage: "SignedOut", credentialRev: state.status.auth.credentialRev }) };
        return Response.json(state.status);
      }
      if (state.status.auth.stage !== "Authenticated") return refused(401, "SIGNAL_SIGNED_OUT", "Signed out");

      if (request.method === "PATCH" && sub === "profile") {
        if (state.failNextProfile !== undefined) {
          const message = state.failNextProfile;
          state.failNextProfile = undefined;
          return refused(409, "username_taken", message);
        }
        state.profileUpdates.push(body);
        const existing = state.status.profile;
        if (existing === undefined) return refused(409, "NO_PROFILE", "No profile");
        const updated = {
          ...existing,
          ...(typeof body.displayName === "string" ? { displayName: body.displayName } : {}),
          ...(typeof body.about === "string" ? { about: body.about } : {}),
          ...(typeof body.username === "string" ? { username: body.username } : {}),
          ...(typeof body.avatar === "string" ? { avatar: body.avatar } : {}),
        };
        state.status = { ...state.status, now: now(), profile: updated };
        return Response.json(updated);
      }
      if (request.method === "GET" && sub === "privacy") {
        return Response.json(state.privacy);
      }
      if (request.method === "PATCH" && sub === "privacy") {
        state.privacy = {
          readReceipts: typeof body.readReceipts === "boolean" ? body.readReceipts : state.privacy.readReceipts,
          typingIndicators: typeof body.typingIndicators === "boolean" ? body.typingIndicators : state.privacy.typingIndicators,
          linkPreviews: typeof body.linkPreviews === "boolean" ? body.linkPreviews : state.privacy.linkPreviews,
          sealedSender: typeof body.sealedSender === "boolean" ? body.sealedSender : state.privacy.sealedSender,
          defaultDisappearingSeconds: typeof body.defaultDisappearingSeconds === "number"
            ? body.defaultDisappearingSeconds as SignalDisappearingTimer
            : state.privacy.defaultDisappearingSeconds,
          phoneNumberSharing: body.phoneNumberSharing === "everybody" || body.phoneNumberSharing === "contacts" || body.phoneNumberSharing === "nobody"
            ? body.phoneNumberSharing
            : state.privacy.phoneNumberSharing,
        };
        return Response.json(state.privacy);
      }
      if (request.method === "POST" && sub === "pin") {
        if (state.failNextPin !== undefined) {
          const message = state.failNextPin;
          state.failNextPin = undefined;
          return refused(403, "pin_mismatch", message);
        }
        state.pinUpdates.push(body);
        const nextRegLock = typeof body.regLock === "boolean" ? body.regLock : state.pinStatus.regLock;
        state.pinStatus = { pinSet: true, regLock: nextRegLock };
        if (state.status.profile !== undefined) {
          state.status = { ...state.status, profile: { ...state.status.profile, regLock: nextRegLock } };
        }
        return Response.json(state.pinStatus);
      }
      if (request.method === "POST" && sub === "forward") {
        const fromChat = str(body.fromChat);
        const toChat = str(body.toChat);
        const messageId = Number(body.message);
        state.forwarded.push({ fromChat, toChat, message: messageId });
        const source = (state.messages.get(fromChat) ?? []).find((m) => m.id === messageId);
        const msg = makeMsg(++msgSeq, toChat, source?.text ?? "Forwarded text", {
          out: true,
          senderId: "aci:owner",
          senderName: "You",
          forwarded: true,
          receiptStatus: "delivered",
        });
        state.messages.set(toChat, [msg, ...(state.messages.get(toChat) ?? [])]);
        state.chats = state.chats.map((c) => (c.chat === toChat ? { ...c, lastMessage: msg } : c));
        return Response.json({ outcome: "delivered", message: msg });
      }
      if (request.method === "POST" && sub === "groups/join") {
        const inviteLink = str(body.inviteLink);
        state.joinedLinks.push(inviteLink);
        const joined = makeChat("group:joined", "EVT Thermal Sync", {
          kind: "GroupV2",
          isAdmin: false,
          memberCount: 4,
          inviteLink,
          inviteLinkEnabled: true,
        });
        state.chats = [joined, ...state.chats];
        state.messages.set(joined.chat, []);
        return Response.json(joined);
      }

      if (request.method === "GET" && sub === "devices") {
        return Response.json({ devices: state.devices });
      }
      if (request.method === "POST" && sub === "devices/link-companion") {
        const nextId = state.devices.reduce((max, d) => Math.max(max, d.deviceId), 1) + 1;
        state.devices = [...state.devices, { deviceId: nextId, name: "Signal Desktop", isPrimary: false, createdAt: now(), lastSeenAt: now() }];
        state.status = { ...state.status, now: now(), linkedDevices: state.devices, auth: { ...state.status.auth, linkedDevices: state.devices.length - 1 } };
        return Response.json(state.status);
      }
      if (request.method === "POST" && sub === "devices/unlink") {
        const target = Number(body.deviceId);
        state.unlinkedDevices.push(target);
        state.devices = state.devices.filter((d) => d.deviceId !== target);
        state.status = { ...state.status, now: now(), linkedDevices: state.devices, auth: { ...state.status.auth, linkedDevices: Math.max(0, state.devices.length - 1) } };
        return Response.json(state.status);
      }
      if (request.method === "GET" && sub === "chats") {
        const filter = url.searchParams.get("filter") ?? "all";
        const q = (url.searchParams.get("query") ?? "").toLowerCase();
        const cursor = url.searchParams.get("cursor") ?? "";
        const source = cursor === "page-2" ? state.chatsPage2 : state.chats;
        const list = source.filter((c) => {
          if (filter === "requests") return c.requestState === "PendingRequest";
          if (filter === "archived") return c.archived && c.requestState !== "PendingRequest";
          if (c.requestState === "PendingRequest" || c.archived) return false;
          if (filter === "unread") return c.unread > 0;
          if (filter === "groups") return c.kind === "GroupV2";
          return true;
        }).filter((c) => q === "" || c.title.toLowerCase().includes(q));
        const unread = state.chats.filter((c) => !c.archived && c.requestState === "Accepted").reduce((s, c) => s + c.unread, 0);
        const requests = state.chats.filter((c) => c.requestState === "PendingRequest").length;
        const nextCursor = cursor === "" && filter === "all" && q === "" && state.chatsPage2.length > 0 ? "page-2" : "";
        const decorated = list.map((c) => ({
          ...c,
          ...(state.chatThumbnails?.[c.chat] !== undefined ? { nativeContactThumbnail: state.chatThumbnails[c.chat] } : {}),
          ...(state.uniqueDirectNames?.[c.chat] === true ? { nativeUniqueDirectName: true } : {}),
        }));
        return Response.json({ chats: decorated, cursor: nextCursor, found: list.length, unread, requests, now: now() });
      }
      if (request.method === "GET" && sub === "history") {
        const chat = url.searchParams.get("chat") ?? "";
        const cursor = url.searchParams.get("cursor") ?? "";
        const older = state.olderMessages.get(chat) ?? [];
        const msgs = cursor === "older-1" ? older : (state.messages.get(chat) ?? []);
        const row = state.chats.find((c) => c.chat === chat);
        const nextCursor = cursor === "" && older.length > 0 ? "older-1" : "";
        return Response.json({ messages: msgs, cursor: nextCursor, unread: row?.unread ?? 0, readUpTo: 0 });
      }
      if (request.method === "GET" && sub === "search") {
        const q = (url.searchParams.get("query") ?? "").toLowerCase();
        const chat = url.searchParams.get("chat") ?? "";
        state.searched.push(chat ? `${chat}:${q}` : q);
        const pool = chat ? (state.messages.get(chat) ?? []) : [...state.messages.values()].flat();
        return Response.json({
          messages: pool.filter((m) => m.text.toLowerCase().includes(q)),
          chats: state.chats,
          cursor: "",
        });
      }
      if (request.method === "POST" && sub === "attachments") {
        if (state.failNextUpload !== undefined) {
          const msg = state.failNextUpload;
          state.failNextUpload = undefined;
          return refused(400, "UPLOAD_FAILED", msg);
        }
        const id = `att-${attSeq++}`;
        const saved: SignalAttachmentData = {
          id,
          mime: str(body.mime, "image/png") as SignalAttachmentData["mime"],
          base64: str(body.base64),
          ...(typeof body.fileName === "string" ? { fileName: body.fileName } : {}),
        };
        state.attachments.set(id, saved);
        return Response.json(saved);
      }
      const attGetMatch = /^attachments\/([^/]+)$/u.exec(sub);
      if (request.method === "GET" && attGetMatch !== null) {
        const id = decodeURIComponent(attGetMatch[1] ?? "");
        const found = state.attachments.get(id);
        if (found === undefined) return refused(404, "ATTACHMENT_NOT_FOUND", "Attachment not found");
        return Response.json(found);
      }
      if (request.method === "POST" && sub === "send") {
        if (state.holdSend) await state.holdSend;
        if (state.failNextSend !== undefined) {
          const msg = state.failNextSend;
          state.failNextSend = undefined;
          return refused(400, "SEND_REJECTED", msg);
        }
        const chat = String(body.chat);
        const text = String(body.text);
        const attIds = Array.isArray(body.attachmentIds) ? body.attachmentIds.map(String) : undefined;
        const msgAttachments = attIds?.flatMap((id) => {
          const stored = state.attachments.get(id);
          return stored === undefined ? [] : [{
            id: stored.id,
            mime: stored.mime,
            size: Math.max(128, Math.round((stored.base64.length * 3) / 4)),
            ...(stored.fileName ? { fileName: stored.fileName } : {}),
          }];
        });
        const msg = makeMsg(++msgSeq, chat, text, {
          out: true,
          senderId: "aci:owner",
          senderName: "You",
          receiptStatus: "delivered",
          ...(msgAttachments && msgAttachments.length > 0 ? { attachments: msgAttachments } : {}),
        });
        state.sent.push({ chat, text, ...(attIds ? { attachmentIds: attIds } : {}) });
        state.messages.set(chat, [msg, ...(state.messages.get(chat) ?? [])]);
        state.chats = state.chats.map((c) => (c.chat === chat ? { ...c, lastMessage: msg } : c));
        return Response.json({ outcome: "delivered", message: msg });
      }
      if (request.method === "POST" && sub === "reply") {
        const chat = String(body.chat);
        const replyTo = Number(body.replyTo);
        const text = String(body.text);
        const msg = makeMsg(++msgSeq, chat, text, { out: true, senderId: "aci:owner", senderName: "You", replyTo, receiptStatus: "sent" });
        state.sent.push({ chat, text, replyTo });
        state.messages.set(chat, [msg, ...(state.messages.get(chat) ?? [])]);
        return Response.json({ outcome: "delivered", message: msg });
      }
      const updateMessage = (chat: string, message: number, patch: (msg: SignalMessage) => SignalMessage) => {
        const updated = (state.messages.get(chat) ?? []).map((m) => (m.id === message ? patch(m) : m));
        state.messages.set(chat, updated);
        return Response.json({ outcome: "delivered", message: updated.find((m) => m.id === message) });
      };
      if (request.method === "POST" && sub === "react") {
        const chat = String(body.chat);
        const message = Number(body.message);
        const emoji = String(body.emoji);
        state.reacted.push({ chat, message, emoji });
        return updateMessage(chat, message, (m) => ({ ...m, reactions: [...m.reactions, { emoji, count: 1, chosen: true }] }));
      }
      if (request.method === "POST" && sub === "edit") {
        const chat = String(body.chat);
        const message = Number(body.message);
        const text = String(body.text);
        state.edited.push({ chat, message, text });
        return updateMessage(chat, message, (m) => ({ ...m, text, editCount: (m.editCount ?? 0) + 1, editedAt: now() }));
      }
      if (request.method === "POST" && sub === "delete") {
        const chat = String(body.chat);
        const message = Number(body.message);
        const forEveryone = body.forEveryone === true;
        state.deleted.push({ chat, message, forEveryone });
        const updated = (state.messages.get(chat) ?? []).map((m) =>
          m.id === message ? { ...m, deletedForEveryone: forEveryone, deletedForMe: !forEveryone } : m,
        );
        state.messages.set(chat, updated);
        return Response.json({ outcome: "delivered" });
      }
      if (request.method === "POST" && sub === "read") {
        const chat = String(body.chat);
        const upTo = Number(body.upTo ?? 0);
        state.readMarks.push({ chat, upTo });
        state.chats = state.chats.map((c) => (c.chat === chat ? { ...c, unread: 0 } : c));
        return Response.json({ chat, unread: 0, readUpTo: upTo });
      }
      if (request.method === "POST" && sub === "typing") {
        return Response.json({ ok: true });
      }
      if (request.method === "POST" && sub === "front") {
        return Response.json({ chat: str(body.chat) });
      }
      if (request.method === "POST" && sub === "groups") {
        const created = makeChat("group:new", str(body.title, "New Group"), {
          kind: "GroupV2",
          isAdmin: true,
          disappearingSeconds: Number(body.disappearingSeconds ?? 0) as SignalDisappearingTimer,
          memberCount: Array.isArray(body.members) ? body.members.length + 1 : 1,
        });
        state.chats = [created, ...state.chats];
        state.messages.set(created.chat, []);
        return Response.json(created);
      }
      const groupInviteMatch = /^groups\/([^/]+)\/invite-link$/u.exec(sub);
      if (request.method === "POST" && groupInviteMatch !== null) {
        const id = decodeURIComponent(groupInviteMatch[1] ?? "");
        state.inviteLinkUpdates.push({ id, body });
        const enabled = body.enabled === true;
        const requiresApproval = body.requiresApproval === true;
        const link = enabled ? `https://signal.group/#pilot-${state.inviteLinkUpdates.length}` : "";
        state.chats = state.chats.map((c) => (
          c.chat === id
            ? { ...c, inviteLinkEnabled: enabled, inviteLinkRequiresApproval: requiresApproval, inviteLink: enabled ? link : undefined }
            : c
        ));
        return Response.json({ chat: id, enabled, requiresApproval, ...(enabled ? { inviteLink: link } : {}) });
      }
      const groupPatchMatch = /^groups\/([^/]+)$/u.exec(sub);
      if (request.method === "PATCH" && groupPatchMatch !== null) {
        const id = decodeURIComponent(groupPatchMatch[1] ?? "");
        state.groupUpdates.push({ id, body });
        let updatedChat: SignalChat | undefined;
        state.chats = state.chats.map((c) => {
          if (c.chat !== id) return c;
          const nextMembers = (c.members ?? []).map((m) => {
            if (typeof body.promoteAdmin === "string" && m.aci === body.promoteAdmin) return { ...m, role: "admin" as const };
            if (typeof body.demoteAdmin === "string" && m.aci === body.demoteAdmin) return { ...m, role: "member" as const };
            return m;
          });
          updatedChat = {
            ...c,
            ...(typeof body.title === "string" ? { title: body.title } : {}),
            ...(typeof body.description === "string" ? { description: body.description } : {}),
            ...(typeof body.adminOnly === "boolean" ? { adminOnly: body.adminOnly } : {}),
            members: nextMembers,
          };
          return updatedChat;
        });
        return updatedChat ? Response.json(updatedChat) : refused(404, "GROUP_NOT_FOUND", "Group not found");
      }
      const deleteChatMatch = /^chats\/([^/]+)$/u.exec(sub);
      if (request.method === "DELETE" && deleteChatMatch !== null) {
        const chatId = decodeURIComponent(deleteChatMatch[1] ?? "");
        state.deletedChats.push(chatId);
        state.chats = state.chats.filter((c) => c.chat !== chatId);
        state.messages.delete(chatId);
        return Response.json({ outcome: "delivered" });
      }
      const chatMatch = /^chats\/([^/]+)\/(pin|mute|archive|request|disappearing|block|clear|pin-message)$/u.exec(sub);
      if (request.method === "POST" && chatMatch !== null) {
        const chatId = decodeURIComponent(chatMatch[1] ?? "");
        const action = chatMatch[2];
        if (action === "request") {
          const decision = String(body.decision);
          if (decision === "delete") state.chats = state.chats.filter((c) => c.chat !== chatId);
          else state.chats = state.chats.map((c) => (c.chat === chatId ? { ...c, requestState: decision === "accept" ? "Accepted" : "Blocked", blocked: decision === "block" } : c));
        } else if (action === "disappearing") {
          const seconds = Number(body.seconds ?? 0) as SignalDisappearingTimer;
          state.timers.push({ chat: chatId, seconds });
          state.chats = state.chats.map((c) => (c.chat === chatId ? { ...c, disappearingSeconds: seconds } : c));
        } else if (action === "pin") {
          state.chats = state.chats.map((c) => (c.chat === chatId ? { ...c, pinned: body.pinned === true } : c));
        } else if (action === "mute") {
          const muted = body.muted === true;
          const mutedUntil = typeof body.mutedUntil === "number" ? body.mutedUntil : undefined;
          state.mutes.push({ chat: chatId, muted, ...(mutedUntil !== undefined ? { mutedUntil } : {}) });
          state.chats = state.chats.map((c) => (c.chat === chatId ? { ...c, muted, mutedUntil } : c));
        } else if (action === "archive") {
          state.archivePaths.push(url.pathname);
          state.chats = state.chats.map((c) => (c.chat === chatId ? { ...c, archived: body.archived === true } : c));
        } else if (action === "block") {
          const blocked = body.blocked === true;
          state.blockedChats.push({ chat: chatId, blocked });
          state.chats = state.chats.map((c) => (c.chat === chatId ? { ...c, blocked, requestState: blocked ? "Blocked" : "Accepted" } : c));
        } else if (action === "clear") {
          state.clearedChats.push(chatId);
          state.messages.set(chatId, []);
          state.chats = state.chats.map((c) => (c.chat === chatId ? { ...c, lastMessage: undefined, unread: 0 } : c));
        } else if (action === "pin-message") {
          const pinned = body.message === null || body.message === undefined ? null : Number(body.message);
          state.pinnedMessages.push({ chat: chatId, message: pinned });
          state.chats = state.chats.map((c) => (c.chat === chatId ? { ...c, pinnedMessageId: pinned ?? undefined } : c));
        }
        return Response.json({ outcome: "delivered" });
      }
      const safetyMatch = /^safety-number\/([^/]+)(\/verify)?$/u.exec(sub);
      if (safetyMatch !== null) {
        const chatId = decodeURIComponent(safetyMatch[1] ?? "");
        const existing = state.safetyNumbers.get(chatId) ?? {
          chat: chatId,
          digits60: "111112222233333444445555566666777778888899999000001111122222",
          fingerprint: "fp-default",
          state: "Unverified" as const,
        };
        if (request.method === "POST" && safetyMatch[2] === "/verify") {
          const verified: SignalSafetyNumber = { ...existing, state: "Verified", verifiedAt: now() };
          state.safetyNumbers.set(chatId, verified);
          state.chats = state.chats.map((c) => (c.chat === chatId ? { ...c, safetyState: "Verified" } : c));
          return Response.json(verified);
        }
        return Response.json(existing);
      }
      if (request.method === "GET" && sub === "policy") return Response.json(state.policy);
      if (request.method === "PATCH" && sub === "policy") {
        state.policy = {
          mode: body.mode === "AutoReplyAllowlist" ? "AutoReplyAllowlist" : "ProposalOnly",
          autoChats: Array.isArray(body.autoChats) ? body.autoChats.map(String) : [],
          allowAutoReact: body.allowAutoReact === true,
          undoWindowMs: Number(body.undoWindowMs ?? 10000),
        };
        return Response.json(state.policy);
      }
      if (request.method === "GET" && sub === "proposals") {
        return Response.json(state.proposal === undefined ? {} : { pending: state.proposal });
      }
      if (request.method === "POST" && sub === "proposals/approve") {
        const id = Number(body.id);
        const pending = state.proposal;
        if (pending === undefined || pending.id !== id || pending.revision !== Number(body.revision)) {
          return Response.json({ id, told: "Stale" });
        }
        state.approvedProposals.push(id);
        state.proposal = undefined;
        if (pending.chat !== "" && pending.text !== "") {
          const msg = makeMsg(++msgSeq, pending.chat, pending.text, { out: true, senderId: "aci:owner", senderName: "You", receiptStatus: "sent" });
          state.sent.push({ chat: pending.chat, text: pending.text });
          state.messages.set(pending.chat, [msg, ...(state.messages.get(pending.chat) ?? [])]);
        }
        return Response.json({ id, told: "Delivered" });
      }
      if (request.method === "POST" && sub === "proposals/decline") {
        const id = Number(body.id);
        state.declinedProposals.push(id);
        state.proposal = undefined;
        return Response.json({ id, told: "NotDelivered" });
      }
      if (request.method === "POST" && sub === "proposals/undo") {
        const id = Number(body.id);
        state.undoneProposals.push(id);
        return Response.json({ id, told: "Undone" });
      }
      return refused(404, "SIGNAL_NOT_FOUND", `No route for ${sub}`);
    })();
  };

  return [sseRoute, alphaRoute, signalRoute];
}

const selectTab = (label: string | RegExp) => drawn(() => {
  const tab = [...document.querySelectorAll<HTMLElement>('[role="tab"]')].find((el) => {
    const text = el.textContent?.trim() ?? "";
    return typeof label === "string" ? text === label : label.test(text);
  });
  if (!tab) throw new Error(`no tab ${String(label)}`);
  tab.dispatchEvent(new MouseEvent("mousedown", { bubbles: true, cancelable: true, button: 0 }));
  tab.focus();
  tab.click();
});

const uploadFileToInput = (ariaLabel: string, file: File) => drawn(() => {
  const input = document.querySelector<HTMLInputElement>(`input[type="file"][aria-label="${ariaLabel}"]`);
  if (!input) throw new Error(`no file input ${ariaLabel}`);
  Object.defineProperty(input, "files", { value: [file], configurable: true });
  input.dispatchEvent(new Event("change", { bubbles: true }));
});

const clickMessageBubble = (needle: string) => drawn(() => {
  const bubble = [...document.querySelectorAll<HTMLElement>("[data-message-id]")].find((el) => el.textContent?.includes(needle));
  if (!bubble) throw new Error(`no message bubble containing ${needle}`);
  bubble.click();
});

async function openSignalApp(
  state: FakeSignalState,
  now: number,
  options: {
    readonly extraMounts?: ReadonlyArray<"assistant" | "assistant/messaging">;
    readonly phone?: boolean;
    readonly enableSse?: boolean;
    readonly openImmediately?: boolean;
  } = {},
) {
  const world = { ...scene(), phone: options.phone ?? false, now };
  const baseServices = services(world);
  const customAgent = answering([
    ...signalFakeRoutes(state, () => world.now, options.enableSse ?? false),
    (request) => baseServices.agent(request),
  ]);
  const opened = await openOver(
    fakeWorld(world, { agent: customAgent }),
    only("home", "view:Signal", ...(options.extraMounts ?? [])),
    world,
  );
  if (options.openImmediately !== false) {
    await drawn(() => opened.alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "openView", view: "Signal" }))));
    await until(opened.alpha, opened.alpha.runtime, Shell, (shown) => shown.trail.at(-1) === "Signal");
  }
  return { ...opened, world };
}

async function observeSignal(alpha: Awaited<ReturnType<typeof openSignalApp>>["alpha"]) {
  const asking = assistant.runtime(alpha);
  await until(alpha, asking, Conversation, ({ context, observing }) => observing && context.showing.tag === "App" && context.showing.view === "Signal");
  const conversation = await asking.runPromise(Conversation);
  const shown = (words?: string) => {
    const { context, observing } = asking.runSync(conversation.get());
    return screenShown("signal", context.revision, context.sensitive, observing, false, words);
  };
  const perform = async (operation: ScreenOperation, visit: ReturnType<typeof screenVisit>, reviewed = false) => {
    const run = () => asking.runPromise(screenAction(operation, () => Promise.resolve(true), reviewed, visit));
    let receipt: ReturnType<typeof run> | undefined;
    await drawn(() => { receipt = run(); });
    await later(alpha, 150);
    return receipt;
  };
  const capture = (words: string) => screenVisit(shown(words), words);
  return {
    shown,
    capture,
    press: (label: string, visit = capture(`Press ${label}`), reviewed = false) => perform({ type: "screen_press", label }, visit, reviewed),
    fill: (label: string, value: string, visit = capture(`Fill ${label} with ${value}`)) => perform({ type: "screen_fill", label, value }, visit),
  };
}

describe('Signal full UI & shell journeys (spec/app/signal/index.md, "Story: Link and use my Signal account on my phone"; spec/app/signal/index.md, "Story: Protect the local Signal bridge and agent send proposals"; spec/app/signal/index.md, "Story: Open Signal from its notice"; spec/app/signal/index.md, "Story: Shield sensitive Signal setup, companion linking and safety surfaces on the phone"; spec/app/signal/index.md, "Story: Share bounded Signal context with Ask Alpha only on non-sensitive authenticated views")', () => {
  it("marks only listed, accepted Signal chats through a message belonging to that row", async () => {
    const now = 1_700_000_100_000;
    const state = createFakeSignalState(now, true);
    state.chats.push(
      makeChat("aci:no-preview", "Missing preview", { unread: 1 }),
      makeChat("aci:wrong", "Wrong preview", { unread: 2, lastMessage: makeMsg(9, "aci:other", "Other") }),
      makeChat("aci:archived", "Archived", { unread: 1, archived: true, lastMessage: makeMsg(5, "aci:archived", "Old") }),
      makeChat("aci:pending", "Pending", { unread: 1, requestState: "PendingRequest", lastMessage: makeMsg(6, "aci:pending", "Hello") }),
    );
    await openSignalApp(state, now);
    await vi.waitFor(() => expect(shownText()).toContain("Missing preview"));
    await choose("Signal options", "Mark listed chats read");
    await vi.waitFor(() => expect(state.readMarks).toHaveLength(1));
    await vi.waitFor(() => expect(shownText()).toContain("Couldn't mark some listed chats as read."));
    expect(state.readMarks).toEqual([{ chat: "aci:maya", upTo: 2 }]);
  });

  it("handles 404 absence, renders a jargon-free sensitive onboarding hub, and completes 4-step primary registration", async () => {
    const state = createFakeSignalState(1_700_000_100_000, false);
    state.served = false;
    state.requireCaptcha = true;
    const { alpha } = await openSignalApp(state, 1_700_000_100_000);
    const bridge = () => alpha.runtime.runSync(MessagingBridge);

    // spec/app/signal/index.md, "Signal says it is not on the phone while the agent answers that it has no Signal, instead of waiting for a link"
    await vi.waitFor(() => expect(shownText()).toContain("Signal is not on this phone yet"));
    expect(boundedMessagingContext(bridge().contextOf("Signal"))).toBeUndefined();

    // spec/app/signal/index.md, "The onboarding hub offers linking and shows which setup paths the current provider supports"
    state.served = true;
    await drawn(() => alpha.runtime.runPromise(Effect.flatMap(SignalDesk, (desk) => desk.look())));
    await vi.waitFor(() => expect(shownText()).toContain("Create new account"));
    expect(shownText()).toContain("Link existing account");
    expect(shownText()).toContain("Transfer or restore account");
    expect(shownText()).not.toMatch(SLOP_PATTERN);
    expect(document.querySelector('[data-signal-surface="onboarding"]')?.getAttribute("data-alpha-sensitive")).toBe("true");
    expect(boundedMessagingContext(bridge().contextOf("Signal"))).toBeUndefined();

    await press("Create new account");
    await vi.waitFor(() => expect(document.querySelector('[data-signal-surface="register"]')?.getAttribute("data-alpha-sensitive")).toBe("true"));
    expect(shownText()).not.toMatch(SLOP_PATTERN);
    await fill("Phone number", "+14155550199");
    await press("Continue");
    await vi.waitFor(() => expect(shownText()).toContain("Complete CAPTCHA"));
    expect(shownText()).not.toMatch(SLOP_PATTERN);
    await fill("CAPTCHA link", "signalcaptcha://signal-hcaptcha.test-token");
    await press("Submit CAPTCHA");
    await vi.waitFor(() => expect(shownText()).toContain("Verification code"));
    await fill("Verification code", "482910");
    await press("Verify code");
    await vi.waitFor(() => expect(shownText()).toContain("Profile & PIN"));
    await fill("Display name", "Alex Rivera");
    await fill("Signal PIN", "alpha4829");
    await press("Complete registration");

    // spec/app/signal/index.md, "The chats show only while the agent says the account is linked, and linking shows otherwise"
    await vi.waitFor(() => expect(shownText()).toContain("Maya Chen"));
    expect(shownText()).not.toMatch(SLOP_PATTERN);
    expect(document.querySelector('[data-signal-surface="chats"]')).not.toBeNull();
    expect(boundedMessagingContext(bridge().contextOf("Signal"))?.authenticated).toBe(true);
    expect(bridge().snapshot().cards.Signal).toMatchObject({ connected: true, unread: 2, mentions: 1 });
  });

  it("links an existing account via QR without raw URI dump, auto-advances to naming, and hides primary-only companion linking", async () => {
    const state = createFakeSignalState(1_700_000_200_000, false);
    await openSignalApp(state, 1_700_000_200_000);
    await vi.waitFor(() => expect(shownText()).toContain("Link existing account"));

    await press("Link existing account");
    await vi.waitFor(() => expect(document.querySelector('[role="img"][aria-label="Signal device-link QR code"]')).not.toBeNull());
    expect(document.querySelector('[data-signal-surface="link-secondary"]')?.getAttribute("data-alpha-sensitive")).toBe("true");
    expect(document.querySelector("[data-signal-link-uri]")?.getAttribute("data-signal-link-uri")).toContain("sgnl://linkdevice?uuid=link-uuid-01");
    expect(shownText()).not.toContain("sgnl://linkdevice");
    expect(shownText()).toContain("Copy link");

    state.status = { ...state.status, auth: { ...state.status.auth, stage: "LinkSecondaryNaming" } };
    await press("Check link status");
    await vi.waitFor(() => expect(shownText()).toContain("Name this device"));
    expect(shownText()).not.toContain("Provisioning received");
    await fill("Device name", "Alpha Secondary");
    await press("Finish linking");

    await vi.waitFor(() => expect(shownText()).toContain("Maya Chen"));

    // spec/app/signal/index.md, "Only a primary authenticated Signal device offers companion device linking on the phone"
    await choose("Signal options", "Linked devices");
    await vi.waitFor(() => expect(shownText()).toContain("Linking new devices requires your primary Signal phone."));
    expect(document.querySelector("[data-signal-companion-box]")).toBeNull();
  });

  it("supports account migration via Signal PIN auto-start, Direct Device Transfer, and file-based Encrypted Backup without raw crypto inputs", async () => {
    const state = createFakeSignalState(1_700_000_300_000, false);
    state.status = { ...state.status, auth: { ...state.status.auth, pinTriesLeft: 2 } };
    const { alpha } = await openSignalApp(state, 1_700_000_300_000);
    await vi.waitFor(() => expect(shownText()).toContain("Transfer or restore account"));

    await press("Transfer or restore account");
    await vi.waitFor(() => expect(document.querySelector('[data-signal-surface="migrate"]')?.getAttribute("data-alpha-sensitive")).toBe("true"));
    expect(shownText()).not.toMatch(SLOP_PATTERN);
    expect(document.querySelector("[data-signal-pin-tries]")?.textContent).toBe("2 attempts left");

    await fill("Recovery Signal PIN", "9999");
    await press("Restore account");
    await vi.waitFor(() => expect(document.querySelector("[data-signal-pin-tries]")?.textContent).toBe("1 attempt left"));
    expect(shownText()).toContain("Signal PIN didn't match");

    await selectTab("Transfer");
    await vi.waitFor(() => expect(shownText()).toContain("Start device transfer"));
    await press("Start device transfer");
    await vi.waitFor(() => expect(document.querySelector("[data-signal-sas-code]")?.textContent).toBe("741 852"));
    expect(shownText()).toContain("Verify code");
    expect(shownText()).not.toMatch(SLOP_PATTERN);

    await press("Cancel");
    await vi.waitFor(() => expect(shownText()).toContain("Codes didn't match. Transfer cancelled."));

    await selectTab("Backup");
    await vi.waitFor(() => expect(shownText()).toContain("Choose backup file"));
    expect(shownText()).not.toMatch(SLOP_PATTERN);
    const badFile = new File(["not json"], "broken.backup", { type: "application/json" });
    await uploadFileToInput("Backup file", badFile);
    await vi.waitFor(() => expect(shownText()).toContain("That file isn't a valid Signal backup."));

    const validBackup = new File([JSON.stringify({ payload: "eyJ2IjoxLCJjaGF0cyI6W119", mac: "hmac-sha256-valid-tag" })], "signal.backup", { type: "application/json" });
    await uploadFileToInput("Backup file", validBackup);
    await vi.waitFor(() => expect(shownText()).toContain("signal.backup"));
    await fill("Backup passphrase", "12345 67890 12345 67890 12345 67890");
    await press("Import backup");
    await vi.waitFor(() => expect(shownText()).toContain("Maya Chen"));
    expect(boundedMessagingContext(alpha.runtime.runSync(MessagingBridge).contextOf("Signal"))?.authenticated).toBe(true);
  });

  async function openVoiceThread(state: FakeSignalState, now: number) {
    await openSignalApp(state, now);
    await vi.waitFor(() => expect(shownText()).toContain("Maya Chen"));
    await press(/Maya Chen/);
    await vi.waitFor(() => expect(button("Talk")).toBeDefined());
  }

  it("releases a late Signal microphone grant when Back has already closed that thread", async () => {
    const now = 1_700_000_380_000;
    const state = createFakeSignalState(now, true, "PrimaryDevice");
    await openVoiceThread(state, now);

    const grant = Promise.withResolvers<MediaStream>();
    const getUserMedia = vi.fn(() => grant.promise);
    const stop = vi.fn();
    const opened = vi.fn();
    const original = Object.getOwnPropertyDescriptor(navigator, "mediaDevices");
    Object.defineProperty(navigator, "mediaDevices", { configurable: true, value: { getUserMedia } });
    vi.stubGlobal("MediaRecorder", opened);
    try {
      await press("Talk");
      expect(getUserMedia).toHaveBeenCalledTimes(1);
      expect(button("Send voice")?.disabled).toBe(true);
      await press("Back to chats");
      await vi.waitFor(() => expect(document.querySelector("[data-signal-voice-recording]")).toBeNull());
      await drawn(() => grant.resolve({ getTracks: () => [{ stop }] } as unknown as MediaStream));
      expect(stop).toHaveBeenCalledTimes(1);
      expect(opened).not.toHaveBeenCalled();
      expect(state.sent).toHaveLength(0);
    } finally {
      vi.unstubAllGlobals();
      if (original) Object.defineProperty(navigator, "mediaDevices", original);
      else Reflect.deleteProperty(navigator, "mediaDevices");
    }
  });

  it("keeps newer Signal text while an earlier send finishes and clears the next successful draft", async () => {
    const now = 1_700_000_390_000;
    const state = createFakeSignalState(now, true, "PrimaryDevice");
    const gate = Promise.withResolvers<void>();
    state.holdSend = gate.promise;
    await openVoiceThread(state, now);
    const draft = () => document.querySelector<HTMLTextAreaElement>('textarea[aria-label="Signal message"]')?.value;
    try {
      await fill("Signal message", "First draft");
      await press("Send");
      expect(button("Send")?.getAttribute("aria-busy")).toBe("true");
      await fill("Signal message", "Second draft");
    } finally {
      await drawn(() => gate.resolve());
    }
    await vi.waitFor(() => expect(state.sent.map((item) => item.text)).toEqual(["First draft"]));
    await vi.waitFor(() => expect(button("Send")?.getAttribute("aria-busy")).toBeNull());
    expect(draft()).toBe("Second draft");
    await press("Send");
    await vi.waitFor(() => expect(draft()).toBe(""));
    expect(state.sent.map((item) => item.text)).toEqual(["First draft", "Second draft"]);
  });

  it("rejects a replaced fingerprint before verifying and never unlocks the composer", async () => {
    const now = 1_700_000_390_000;
    const state = createFakeSignalState(now, true, "PrimaryDevice");
    await openSignalApp(state, now);
    await vi.waitFor(() => expect(shownText()).toContain("Elena Rostova"));
    await press(/Elena Rostova/);
    await press("Verify safety number");
    await vi.waitFor(() => expect(document.querySelector("[data-signal-safety-digits]")).not.toBeNull());
    expect(document.querySelector('svg[aria-label="Safety number QR code for Elena Rostova"]')).not.toBeNull();
    const old = state.safetyNumbers.get("aci:elena");
    if (old === undefined) throw new Error("Expected a loaded safety number");
    state.safetyNumbers.set(old.chat, { ...old, fingerprint: "0".repeat(32) });
    await press("Mark as verified");
    await vi.waitFor(() => expect(shownText()).toContain("Safety number is unavailable"));
    expect(state.safetyNumbers.get(old.chat)?.state).toBe("Changed");
    expect(document.querySelector("[data-signal-composer-locked]")).not.toBeNull();
    expect(button("Mark as verified")).toBeUndefined();
  });

  it("withholds posting from a member of an announcement-only group", async () => {
    const now = 1_700_000_392_000;
    const state = createFakeSignalState(now, true, "PrimaryDevice");
    state.chats = state.chats.map((c) => c.chat === "group:pilot" ? { ...c, isAdmin: false, adminOnly: true } : c);
    await openSignalApp(state, now);
    await vi.waitFor(() => expect(shownText()).toContain("Alpha Hardware Pilot"));
    await press(/Alpha Hardware Pilot/);
    await vi.waitFor(() => expect(shownText()).toContain("Only administrators can post here."));
    expect(document.querySelector('textarea[aria-label="Signal message"]')).toBeNull();
  });

  it("protects Signal drafts in Ask Alpha and clears them and the embedded assistant when the serving credential changes", async () => {
    const now = 1_700_000_393_000;
    const state = createFakeSignalState(now, true, "PrimaryDevice");
    const { alpha } = await openSignalApp(state, now, { extraMounts: ["assistant", "assistant/messaging"] });
    await vi.waitFor(() => expect(shownText()).toContain("Maya Chen"));
    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    const ask = await observeSignal(alpha);
    const recipient = "Phone number or username";
    const fillDraft = async (label: string, text: string) => {
      expect(await ask.fill(label, text)).toEqual({ kind: "applied" });
      expect(input(label)?.value).toBe(text);
    };
    const companion = (label: string) => input(label)?.closest('[role="dialog"]')?.querySelector('section[aria-label="Ask Alpha"]');
    expect(await ask.press("New chat")).toEqual({ kind: "applied" });
    await vi.waitFor(() => expect(companion(recipient)).toBeTruthy());
    expect(ask.shown()?.description.layer).toBe("New message");
    expect(JSON.stringify(ask.shown()?.description)).not.toMatch(/Maya Chen|Elena Rostova|1415555010|Note to Self|Start chat/u);
    await fillDraft(recipient, "@sample");
    await fillDraft("Contact name", "Private nickname");
    const closeFirst = ask.capture("Press Close new message");
    await press("Join group by link");
    await fill("Group invite link", "https://signal.group/#private-code");
    expect(JSON.stringify(ask.shown()?.description)).not.toMatch(/@sample|Private nickname|private-code|Group invite link|Start chat/u);
    expect(await ask.press("Close new message", closeFirst)).toMatchObject({ kind: "refused" });
    expect(await ask.press("Start chat")).toMatchObject({ kind: "refused" });
    expect(await ask.press("Join")).toMatchObject({ kind: "refused" });
    expect(state.joinedLinks).toEqual([]);
    expect(await ask.press("New group")).toEqual({ kind: "applied" });
    await vi.waitFor(() => expect(companion("Group name")).toBeTruthy());
    expect(ask.shown()?.description.layer).toBe("New group");
    await fillDraft("Group name", "Private team");
    const stale = ask.capture("Fill Group name with overwritten");
    await fill("Group members", "+14155550999");
    expect(await ask.fill("Group name", "overwritten", stale)).toMatchObject({ kind: "refused" });
    expect(input("Group name")?.value).toBe("Private team");
    await fillDraft("Group members", "+14155550888");
    expect(JSON.stringify(ask.shown()?.description)).not.toMatch(/Private team|Maya Chen|Elena Rostova|14155550|Create group/u);
    expect(await ask.press("Create group (1)")).toMatchObject({ kind: "refused" });
    expect(state.messages.has("group:new")).toBe(false);
    const beforeClose = ask.capture("Fill Group members with @other");
    expect(await ask.press("Close new group")).toEqual({ kind: "applied" });
    await choose("Signal options", "New group");
    expect(await ask.fill("Group members", "@other", beforeClose)).toMatchObject({ kind: "refused" });
    expect(await ask.press("Close new group")).toEqual({ kind: "applied" });
    await press(/Maya Chen/);
    await fill("Signal message", "first account draft");
    const desk = alpha.runtime.runSync(SignalDesk);
    await drawn(() => alpha.runtime.runPromise(desk.askAlpha("First account question")));
    expect(desk.shown.get().alpha.messages.length).toBeGreaterThan(0);
    state.status = { ...state.status, auth: { ...state.status.auth, credentialRev: 2 } };
    await drawn(() => alpha.runtime.runPromise(desk.look()));
    expect(desk.shown.get().alpha.messages).toEqual([]);
    expect(desk.shown.get().alpha.conversationId).toBe("");
    expect(desk.shown.get().alpha.preview).toBe("");
    await vi.waitFor(() => expect(shownText()).toContain("Maya Chen"));
    await press("New chat");
    expect(input(recipient)?.value).toBe("");
    expect(input("Contact name")?.value).toBe("");
    expect(input("Group invite link")).toBeNull();
    expect(await ask.press("Close new message")).toEqual({ kind: "applied" });
    await choose("Signal options", "New group");
    expect(input("Group name")?.value).toBe("");
    expect(input("Group members")?.value).toBe("");
    await press("Close new group");
    await press(/Maya Chen/);
    await vi.waitFor(() => expect(document.querySelector<HTMLTextAreaElement>('textarea[aria-label="Signal message"]')?.value).toBe(""));
  });

  it("handles Home request label, search, requests, Safety Number shielding, send error draft retention, edit, react, message info, delete choices, and disappearing timer", async () => {
    const state = createFakeSignalState(1_700_000_400_000, true, "PrimaryDevice");
    const { alpha } = await openSignalApp(state, 1_700_000_400_000, { openImmediately: false, extraMounts: ["assistant"] });
    const bridge = () => alpha.runtime.runSync(MessagingBridge);

    await vi.waitFor(() => expect(shownText()).toContain("1 request"));
    expect(shownText()).not.toContain("1 @");

    await drawn(() => alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "openView", view: "Signal" }))));
    await until(alpha, alpha.runtime, Shell, (shown) => shown.trail.at(-1) === "Signal");
    await vi.waitFor(() => expect(shownText()).toContain("Maya Chen"));
    expect(shownText()).not.toMatch(SLOP_PATTERN);

    // spec/app/signal/index.md, "A search goes to the agent once typing pauses, and clearing it shows the chats at once"
    await fill("Search Signal", "thermal");
    await later(alpha, 150);
    expect(state.searched).toEqual([]);
    await later(alpha, 350);
    await vi.waitFor(() => expect(state.searched).toEqual(["thermal"]));
    await fill("Search Signal", "");
    await vi.waitFor(() => expect(document.querySelector('[aria-label="Messages"]')).toBeNull());

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    const ask = await observeSignal(alpha);
    for (const label of ["Unread", "Requests"]) {
      const words = `Press the ${label} tab`;
      expect(await ask.press(label, screenVisit(ask.shown(words), words))).toEqual({ kind: "applied" });
      await vi.waitFor(() => expect(ask.shown()?.description.tab).toBe(label));
    }
    await vi.waitFor(() => expect(shownText()).toContain("Samira Patel"));
    await press(/Samira Patel/);
    await vi.waitFor(() => expect(document.querySelector("[data-signal-request-banner]")).not.toBeNull());
    expect(shownText()).toContain("Samira Patel wants to message you.");
    expect(document.querySelector("[data-signal-composer-locked]")).not.toBeNull();
    await press("Accept");
    await vi.waitFor(() => expect(document.querySelector("[data-signal-request-banner]")).toBeNull());
    await press("Back to chats");

    await selectTab("All");
    await vi.waitFor(() => expect(shownText()).toContain("Elena Rostova"));
    await press(/Elena Rostova/);
    await vi.waitFor(() => expect(document.querySelector("[data-signal-safety-banner]")).not.toBeNull());
    expect(document.querySelector("[data-signal-composer-locked]")).not.toBeNull();

    // spec/app/signal/index.md, "Any unauthenticated onboarding, safety-number, companion-linking, or migration surface is marked sensitive and withholds ambient context"
    await press("Verify safety number");
    await vi.waitFor(() => expect(document.querySelector("[data-signal-safety-digits]")).not.toBeNull());
    expect(document.querySelector('[data-signal-surface="safety-number"]')?.getAttribute("data-alpha-sensitive")).toBe("true");
    expect(boundedMessagingContext(bridge().contextOf("Signal"))).toBeUndefined();

    await press("Mark as verified");
    await vi.waitFor(() => expect(button("Verified")?.disabled).toBe(true));
    await pressOnTop("Close safety number");
    await vi.waitFor(() => expect(document.querySelector("[data-signal-safety-banner]")).toBeNull());
    expect(document.querySelector("[data-signal-composer-locked]")).toBeNull();
    expect(boundedMessagingContext(bridge().contextOf("Signal"))?.conversation?.id).toBe("aci:elena");

    state.failNextSend = "Rate limit exceeded";
    await fill("Signal message", "Unsent draft stays intact");
    await press("Send");
    await vi.waitFor(() => expect(button("Dismiss")).toBeDefined());
    const draftBox = document.querySelector<HTMLTextAreaElement>('textarea[aria-label="Signal message"]');
    expect(draftBox?.value).toBe("Unsent draft stays intact");

    await fill("Signal message", "Verified your new safety number!");
    await press("Send");
    await vi.waitFor(() => expect(state.sent.at(-1)).toEqual({ chat: "aci:elena", text: "Verified your new safety number!" }));
    expect(draftBox?.value).toBe("");

    await clickMessageBubble("Verified your new safety number!");
    await vi.waitFor(() => expect(shownText()).toContain("Message info"));
    await press("Message info");
    await vi.waitFor(() => expect(document.querySelector("[data-signal-message-info]")).not.toBeNull());
    expect(shownText()).toContain("Delivered");
    await pressOnTop("Close message info");

    await clickMessageBubble("Verified your new safety number!");
    await vi.waitFor(() => expect(button("More reactions")).toBeDefined());
    await press("More reactions");
    await vi.waitFor(() => expect(document.querySelector("[data-signal-emoji-picker]")).not.toBeNull());
    await press("Pick 🔥");
    await vi.waitFor(() => expect(state.reacted.at(-1)?.emoji).toBe("🔥"));

    await clickMessageBubble("Verified your new safety number!");
    await press("Edit");
    await fill("Signal message", "Verified and edited!");
    await press("Send");
    await vi.waitFor(() => expect(state.edited.at(-1)?.text).toBe("Verified and edited!"));

    await clickMessageBubble("Verified and edited!");
    await press("Delete");
    await vi.waitFor(() => expect(document.querySelector("[data-signal-delete-sheet]")).not.toBeNull());
    expect(shownText()).toContain("Delete for me");
    expect(shownText()).toContain("Delete for everyone");
    await press("Delete for everyone");
    await vi.waitFor(() => expect(state.deleted.at(-1)).toMatchObject({ chat: "aci:elena", forEveryone: true }));
    await vi.waitFor(() => expect(shownText()).toContain("You deleted this message."));

    await press(/Elena Rostova info/);
    await vi.waitFor(() => expect(shownText()).toContain("Disappearing messages"));
    expect(shownText()).not.toContain("60-digit fingerprint");
    await press(/Disappearing messages/);
    await vi.waitFor(() => expect(shownText()).toContain("24 hours"));
    await press("24 hours");
    await vi.waitFor(() => expect(state.timers.at(-1)).toEqual({ chat: "aci:elena", seconds: 86400 }));
  });

  it("handles attachments (4MB guard, upload, inline preview, lightbox, error), pagination, unread divider, and group admin controls", async () => {
    const state = createFakeSignalState(1_700_000_450_000, true, "PrimaryDevice");
    state.chatsPage2 = [makeChat("aci:page2", "Devon Park", { lastMessage: makeMsg(99, "aci:page2", "Page two chat") })];
    state.olderMessages.set("aci:maya", [
      makeMsg(100, "aci:maya", "Earlier message from yesterday", { deletedForEveryone: true }),
    ]);
    await openSignalApp(state, 1_700_000_450_000);
    await vi.waitFor(() => expect(shownText()).toContain("Load more"));
    await press("Load more");
    await vi.waitFor(() => expect(shownText()).toContain("Devon Park"));

    await press(/Maya Chen/);
    await vi.waitFor(() => expect(document.querySelector("[data-signal-unread-divider]")).not.toBeNull());
    expect(shownText()).toContain("2 unread messages");
    expect(shownText()).toContain("Load earlier messages");
    await press("Load earlier messages");
    await vi.waitFor(() => expect(shownText()).toContain("This message was deleted."));

    await press("Attach media");
    await vi.waitFor(() => expect(shownText()).toContain("Photo or video"));
    const huge = new File([new Uint8Array(16)], "huge.png", { type: "image/png" });
    Object.defineProperty(huge, "size", { value: SIGNAL_MAX_ATTACHMENT_BYTES + 1 });
    await uploadFileToInput("Choose Signal attachment", huge);
    await vi.waitFor(() => expect(shownText()).toContain("File is too large (max 4 MB)."));

    const tinyPng = new File([new Uint8Array([137, 80, 78, 71])], "thermal.png", { type: "image/png" });
    await uploadFileToInput("Choose Signal attachment", tinyPng);
    await vi.waitFor(() => expect(shownText()).toContain("thermal.png"));
    await press("Send attachment");
    await vi.waitFor(() => expect(state.sent.at(-1)?.attachmentIds?.length).toBe(1));
    expect(state.sent.at(-1)?.text).toBe("");
    expect(document.querySelector("[data-signal-unread-divider]")).toBeNull();
    await vi.waitFor(() => expect(document.querySelector('img[alt="thermal.png"]')).not.toBeNull());
    await press("View thermal.png");
    await vi.waitFor(() => expect(document.querySelector('[role="dialog"] img[alt="thermal.png"]')).not.toBeNull());
    await pressOnTop("Close");

    await press("Back to chats");
    await press(/Alpha Hardware Pilot/);
    await press(/Alpha Hardware Pilot info/);
    await vi.waitFor(() => expect(shownText()).toContain("Alex Rivera (You)"));
    const removeButtons = [...document.querySelectorAll('[aria-label="Group members"] button')].filter((b) => b.textContent?.trim() === "Remove");
    expect(removeButtons).toHaveLength(2);
    expect(shownText()).toContain("Make admin");
    expect(shownText()).toContain("Remove admin");
    await press("Make admin");
    await vi.waitFor(() => expect(state.groupUpdates.at(-1)?.body).toEqual({ promoteAdmin: "aci:maya" }));
    await press("Remove admin");
    await vi.waitFor(() => expect(state.groupUpdates.at(-1)?.body).toEqual({ demoteAdmin: "aci:elena" }));
    await press("Only admins can edit group");
    await vi.waitFor(() => expect(state.groupUpdates.at(-1)?.body).toEqual({ adminOnly: true }));
  });

  it("deep-links Signal notices to listed chats or the chat list, streams live SSE events, and reconnects after SSE drops", async () => {
    const state = createFakeSignalState(1_700_000_480_000, true, "PrimaryDevice");
    const { alpha, world } = await openSignalApp(state, 1_700_000_480_000, { phone: true, enableSse: true });
    await vi.waitFor(() => expect(state.sseConnections).toBeGreaterThanOrEqual(1));
    await vi.waitFor(() => expect(shownText()).toContain("Maya Chen"));

    await press(/Maya Chen/);
    await vi.waitFor(() => expect(document.querySelector('[data-alpha-signal-conversation="aci:maya"]')).not.toBeNull());

    await drawn(() => state.activeSse?.push({ kind: "typing", chat: "aci:maya", typing: true }));
    await vi.waitFor(() => expect(document.querySelector("[data-signal-typing-bubble]")).not.toBeNull());

    const firstConn = state.sseConnections;
    await drawn(() => state.activeSse?.close());
    await later(alpha, 1_500);
    await vi.waitFor(() => expect(state.sseConnections).toBeGreaterThan(firstConn));

    const inbound = makeMsg(888, "aci:maya", "Live inbound over reconnected SSE!", { timestamp: 1_700_000_999_000 });
    state.messages.set("aci:maya", [inbound, ...(state.messages.get("aci:maya") ?? [])]);
    state.chats = state.chats.map((c) => (c.chat === "aci:maya" ? { ...c, lastMessage: inbound } : c));
    await drawn(() => state.activeSse?.push({ kind: "messages", chat: "aci:maya" }));
    await vi.waitFor(() => expect(shownText()).toContain("Live inbound over reconnected SSE!"));

    // spec/app/signal/index.md, "A Signal notice opens its chat while the account is linked and the list holds the chat; any other opens the chats, above which the agent's proposal waits"
    await goHome(alpha);
    await drawn(() => tapNotice(world.noticeTaps, "alphaphone://signal/chats/aci%3Amaya"));
    await until(alpha, alpha.runtime, Shell, (shellState) => shellState.trail.at(-1) === "Signal");
    await vi.waitFor(() => expect(document.querySelector('[data-alpha-signal-conversation="aci:maya"]')).not.toBeNull());

    state.proposal = {
      id: 77,
      opKind: "SendText",
      chat: "aci:maya",
      title: "Maya Chen",
      targetMsg: 0,
      text: "Proposal from notice tap",
      revision: 1,
      createdAt: 1_700_000_480_000,
    };
    await goHome(alpha);
    await drawn(() => tapNotice(world.noticeTaps, "alphaphone://signal/proposals/77"));
    await until(alpha, alpha.runtime, Shell, (shellState) => shellState.trail.at(-1) === "Signal");
    await vi.waitFor(() => expect(document.querySelector('[data-signal-surface="chats"]')).not.toBeNull());
    expect(shownText()).toContain("Proposal from notice tap");
  });

  it("links and unlinks companion devices, manages Ask Alpha settings without slop, and syncs proposals with MessagingDrafts", async () => {
    const state = createFakeSignalState(1_700_000_500_000, true, "PrimaryDevice");
    state.alphaStageProposal = {
      id: 42,
      opKind: "SendText",
      chat: "aci:maya",
      title: "Maya Chen",
      targetMsg: 0,
      text: "Sounds good — see you at 2pm with the thermal logs.",
      revision: 1,
      createdAt: 1_700_000_500_000,
    };
    const { alpha } = await openSignalApp(state, 1_700_000_500_000, { extraMounts: ["assistant", "assistant/messaging"] });
    const bridge = () => alpha.runtime.runSync(MessagingBridge);
    await vi.waitFor(() => expect(shownText()).toContain("Maya Chen"));

    await choose("Signal options", "Linked devices");
    await vi.waitFor(() => expect(shownText()).toContain("Link new device"));
    expect(shownText()).not.toMatch(SLOP_PATTERN);
    await fill("Device link", "sgnl://linkdevice?uuid=desk-99&pub_key=pubKeyCompanion99");
    await press("Link device");
    await vi.waitFor(() => expect(document.querySelector('[data-signal-surface="companion-review"]')?.getAttribute("data-alpha-sensitive")).toBe("true"));
    expect(shownText()).toContain("Verify device");
    expect(boundedMessagingContext(bridge().contextOf("Signal"))).toBeUndefined();
    await press("Approve link");
    await vi.waitFor(() => expect(shownText()).toContain("Signal Desktop"));

    await press("Unlink");
    await pressOnTop("Unlink");
    await vi.waitFor(() => expect(state.unlinkedDevices.length).toBe(1));
    await pressOnTop("Close linked devices");

    expect(button("Ask Alpha in Signal")).toBeUndefined();
    expect(document.querySelector("[data-signal-alpha-panel]")).toBeNull();
    const desk = alpha.runtime.runSync(SignalDesk);
    await drawn(() => alpha.runtime.runPromise(desk.askAlpha("Draft a reply to Maya Chen")));
    await vi.waitFor(() => expect(shownText()).toContain("Sounds good — see you at 2pm with the thermal logs."));
    expect(state.alphaMetadata.at(-1)?.messagingContext).toBeDefined();

    await press("Edit");
    await vi.waitFor(() => expect(document.querySelector('[data-alpha-signal-conversation="aci:maya"]')).not.toBeNull());
    expect(button("Ask Alpha about this chat")).toBeUndefined();
    expect(state.declinedProposals).toEqual([]);
    await press("Back to chats");

    await drawn(() => alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "raise", detent: "Sheet" }))));
    await until(alpha, alpha.runtime, Shell, (shellState) => shellState.assistant === "Sheet");
    await vi.waitFor(() => expect(document.querySelector('[data-alpha-review="assistant-signal-proposal-42"]')).not.toBeNull(), { timeout: 5000 });
    const sendBtn = document.querySelector<HTMLButtonElement>('[data-alpha-review="assistant-signal-proposal-42"] [data-alpha-review-send]');
    expect(sendBtn?.textContent).toBe("Send");
    expect(sendBtn).not.toBeNull();
    await drawn(() => {
      sendBtn?.click();
      sendBtn?.click();
    });
    await vi.waitFor(() => expect(state.approvedProposals).toEqual([42]));
    expect(document.querySelector('[data-alpha-review="assistant-signal-proposal-42"]')).toBeNull();

    state.proposal = {
      id: 43,
      chat: "aci:maya",
      title: "Maya Chen",
      opKind: "SetTimer",
      targetMsg: 0,
      text: "",
      revision: 1,
      createdAt: 1_700_000_500_000,
    };
    await drawn(() => alpha.runtime.runPromise(Effect.flatMap(SignalDesk, (d) => d.look())));
    await vi.waitFor(() => expect(document.querySelector('[data-alpha-review="assistant-signal-proposal-43"]')).not.toBeNull());
    const timerBtn = document.querySelector<HTMLButtonElement>('[data-alpha-review="assistant-signal-proposal-43"] [data-alpha-review-send]');
    expect(timerBtn?.disabled).toBe(false);
    expect(timerBtn?.textContent).toContain("Apply timer");
    state.proposal = undefined;
    await drawn(() => timerBtn?.click());
    await vi.waitFor(() => expect(shownText()).toContain("Signal couldn't confirm that action."));
    await drawn(() => alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "goBack" }))));

    await drawn(() => alpha.runtime.runPromise(Effect.flatMap(Prefs, (prefs) => prefs.send({ type: "setShare", share: "SignalContext", on: false, at: 1_700_000_500_000 }, From.owner))));
    await vi.waitFor(() => expect(boundedMessagingContext(bridge().contextOf("Signal"))).toBeUndefined());
    expect(bridge().contextOf("Signal")?.recentMessages).toEqual([]);
    await drawn(() => alpha.runtime.runPromise(desk.askAlpha("Summarize unread")));
    await vi.waitFor(() => expect(state.alphaMetadata.length).toBe(2));
    expect(state.alphaMetadata.at(-1)?.messagingContext).toBeUndefined();

    await choose("Signal options", "Settings");
    await vi.waitFor(() => expect(shownText()).toContain("Read receipts"));
    expect(document.querySelector("[data-signal-agent-controls]")).toBeNull();
    expect(shownText()).not.toMatch(SLOP_PATTERN);

    await press("Sign out");
    await pressOnTop("Sign out");
    await vi.waitFor(() => expect(shownText()).toContain("Create new account"));
    expect(state.status.auth.stage).toBe("SignedOut");
  });

  it("supports message actions (pin/unpin, forward), chat info (mute duration, block/unblock, clear, delete), and group description/invite-link/join", async () => {
    const state = createFakeSignalState(1_700_000_600_000, true, "PrimaryDevice");
    await openSignalApp(state, 1_700_000_600_000);
    await vi.waitFor(() => expect(shownText()).toContain("Maya Chen"));

    await press(/Maya Chen/);
    await vi.waitFor(() => expect(shownText()).toContain("Can we review the thermal logs at 2pm?"));

    await clickMessageBubble("thermal logs");
    await vi.waitFor(() => expect(shownText()).toContain("Pin"));
    await press("Pin");
    await vi.waitFor(() => expect(state.pinnedMessages.at(-1)).toEqual({ chat: "aci:maya", message: 2 }));
    await vi.waitFor(() => expect(document.querySelector("[data-signal-pinned-banner]")).not.toBeNull());
    await press("Unpin message");
    await vi.waitFor(() => expect(state.pinnedMessages.at(-1)).toEqual({ chat: "aci:maya", message: null }));
    await vi.waitFor(() => expect(document.querySelector("[data-signal-pinned-banner]")).toBeNull());

    await clickMessageBubble("thermal logs");
    await press("Forward");
    await vi.waitFor(() => expect(document.querySelector("[data-signal-forward-sheet]")).not.toBeNull());
    await press(/Note to Self/);
    await vi.waitFor(() => expect(state.forwarded.at(-1)).toEqual({ fromChat: "aci:maya", toChat: "note:self", message: 2 }));

    await press(/Maya Chen info/);
    await vi.waitFor(() => expect(shownText()).toContain("Mute notifications"));
    await press(/Mute notifications/);
    await vi.waitFor(() => expect(shownText()).toContain("1 hour"));
    await press("1 hour");
    await vi.waitFor(() => expect(state.mutes.at(-1)?.muted).toBe(true));
    expect(state.mutes.at(-1)?.mutedUntil).toBeGreaterThan(1_700_000_600_000);

    await press("Block contact");
    await vi.waitFor(() => expect(state.blockedChats.at(-1)).toEqual({ chat: "aci:maya", blocked: true }));
    await pressOnTop("Close chat info");
    await vi.waitFor(() => expect(shownText()).toContain("Contact blocked"));
    await press("Unblock");
    await vi.waitFor(() => expect(state.blockedChats.at(-1)).toEqual({ chat: "aci:maya", blocked: false }));

    await press(/Maya Chen info/);
    await press("Clear chat");
    await pressOnTop("Clear chat");
    await vi.waitFor(() => expect(state.clearedChats).toContain("aci:maya"));

    await press("Delete chat");
    await pressOnTop("Delete chat");
    await vi.waitFor(() => expect(state.deletedChats).toContain("aci:maya"));
    await vi.waitFor(() => expect(document.querySelector('[data-signal-surface="chats"]')).not.toBeNull());

    await press(/Note to Self/);
    await vi.waitFor(() => expect(document.querySelector("[data-signal-forwarded]")).not.toBeNull());
    await press("Back to chats");

    await press(/Alpha Hardware Pilot/);
    await press(/Alpha Hardware Pilot info/);
    await fill("Group description", "Thermal EVT hardware coordination");
    await press("Save");
    await vi.waitFor(() => expect(state.groupUpdates.at(-1)?.body).toEqual({ description: "Thermal EVT hardware coordination" }));
    await press("Group link");
    await vi.waitFor(() => expect(state.inviteLinkUpdates.at(-1)?.body).toEqual({ enabled: true }));
    await vi.waitFor(() => expect(shownText()).toContain("Reset link"));
    await press("Reset link");
    await vi.waitFor(() => expect(state.inviteLinkUpdates.at(-1)?.body).toEqual({ enabled: true, reset: true }));
    await pressOnTop("Close chat info");
    await press("Back to chats");

    await press("New chat");
    await press("Join group by link");
    await fill("Group invite link", "https://signal.group/#join-evt");
    await press("Join");
    await vi.waitFor(() => expect(state.joinedLinks).toEqual(["https://signal.group/#join-evt"]));
    await vi.waitFor(() => expect(shownText()).toContain("EVT Thermal Sync"));
  });

  it("supports onboarding resend/cancel, profile editing, privacy toggles, Signal PIN & Registration Lock, and auto-send undo", async () => {
    const onboardingState = createFakeSignalState(1_700_000_700_000, false);
    const { alpha: onboardingAlpha } = await openSignalApp(onboardingState, 1_700_000_700_000);
    await vi.waitFor(() => expect(shownText()).toContain("Create new account"));
    await press("Create new account");
    await fill("Phone number", "+14155550199");
    await press("Continue");
    await vi.waitFor(() => expect(shownText()).toContain("Verification code"));
    await later(onboardingAlpha, 31_000);
    await vi.waitFor(() => expect(button("Resend code")?.disabled).toBe(false));
    await press("Resend code");
    await vi.waitFor(() => expect(onboardingState.resends).toEqual(["Sms"]));
    await press("Back");
    await vi.waitFor(() => expect(onboardingState.canceledOnboarding).toBe(1));
    await vi.waitFor(() => expect(shownText()).toContain("Create new account"));
    await closeAll();

    const state = createFakeSignalState(1_700_000_800_000, true, "PrimaryDevice");
    state.policy = { mode: "AutoReplyAllowlist", autoChats: ["aci:maya"], allowAutoReact: false, undoWindowMs: 5_000 };
    const { alpha } = await openSignalApp(state, 1_700_000_800_000, { enableSse: true });
    await vi.waitFor(() => expect(state.sseConnections).toBeGreaterThanOrEqual(1));
    await vi.waitFor(() => expect(shownText()).toContain("Maya Chen"));

    await choose("Signal options", "Settings");
    await vi.waitFor(() => expect(shownText()).toContain("Read receipts"));
    expect(shownText()).not.toMatch(SLOP_PATTERN);

    const privacy = screenVisit(screenShown("signal", 1, false, true, false), "Press Read receipts");
    for (const label of ["Read receipts", "Typing indicators", "Link previews", "Sealed sender", "Nobody"]) {
      expect(screenRunNow({ type: "screen_press", label }, false, privacy)).toBe("ControlNeedsReview");
    }
    await press("Read receipts");
    await vi.waitFor(() => expect(state.privacy.readReceipts).toBe(false));
    await press("Typing indicators");
    await vi.waitFor(() => expect(state.privacy.typingIndicators).toBe(false));
    await press("Link previews");
    await vi.waitFor(() => expect(state.privacy.linkPreviews).toBe(false));
    await press("Sealed sender");
    await vi.waitFor(() => expect(state.privacy.sealedSender).toBe(false));
    await selectTab("Nobody");
    await vi.waitFor(() => expect(state.privacy.phoneNumberSharing).toBe("nobody"));
    await press(/Default disappearing timer/);
    await vi.waitFor(() => expect(shownText()).toContain("24 hours"));
    await press("24 hours");
    await vi.waitFor(() => expect(state.privacy.defaultDisappearingSeconds).toBe(86400));

    state.failNextProfile = "Username is already taken.";
    await press("Edit Signal profile");
    await vi.waitFor(() => expect(document.querySelector("[data-signal-profile-sheet]")).not.toBeNull());
    await fill("Display name", "Alex R.");
    await fill("About", "Hardware lead");
    await fill("Signal username", "@alex.01");
    await press("Save");
    await vi.waitFor(() => expect(shownText()).toContain("Couldn't update profile."));
    expect(shownText()).not.toContain("SIGNAL_REFUSED");
    expect(document.querySelector("[data-signal-profile-sheet]")).not.toBeNull();
    expect(document.querySelector<HTMLInputElement>('input[aria-label="Signal username"]')?.value).toBe("@alex.01");
    await press("Save");
    await vi.waitFor(() => expect(state.profileUpdates.at(-1)).toMatchObject({
      displayName: "Alex R.",
      about: "Hardware lead",
      username: "alex.01",
    }));
    await vi.waitFor(() => expect(document.querySelector("[data-signal-profile-sheet]")).toBeNull());

    state.failNextPin = "Current PIN didn't match.";
    await choose("Signal options", "Settings");
    await vi.waitFor(() => expect(shownText()).toContain("@alex.01"));
    await press(/Signal PIN & Registration Lock/);
    await vi.waitFor(() => expect(document.querySelector('[data-signal-pin-sheet]')?.getAttribute("data-alpha-sensitive")).toBe("true"));
    expect(shownText()).not.toMatch(SLOP_PATTERN);
    await fill("New Signal PIN", "nova9988");
    await press("Registration Lock");
    await press("Save");
    await vi.waitFor(() => expect(shownText()).toContain("Couldn't update Signal PIN."));
    expect(shownText()).not.toContain("SIGNAL_REFUSED");
    expect(document.querySelector("[data-signal-pin-sheet]")).not.toBeNull();
    expect(document.querySelector<HTMLInputElement>('input[aria-label="New Signal PIN"]')?.value).toBe("nova9988");
    await press("Save");
    await vi.waitFor(() => expect(state.pinUpdates.at(-1)).toMatchObject({
      pin: "nova9988",
      regLock: false,
    }));
    await vi.waitFor(() => expect(document.querySelector("[data-signal-pin-sheet]")).toBeNull());

    await later(alpha, 6_000);
    await drawn(() => state.activeSse?.push({ kind: "proposal", decided: { id: 91, told: "Delivered" } }));
    await vi.waitFor(() => expect(document.querySelector("[data-signal-undo-banner]")).not.toBeNull());
    expect(shownText()).toContain("Sent by Alpha");
    await later(alpha, 1_500);
    expect(document.querySelector("[data-signal-undo-banner]")).not.toBeNull();
    await press("Undo");
    await vi.waitFor(() => expect(state.undoneProposals).toEqual([91]));
    await vi.waitFor(() => expect(document.querySelector("[data-signal-undo-banner]")).toBeNull());
  });

  it("orders All chats by pinned then newest message, archives without percent-encoded paths, omits top-bar and overflow Ask Alpha, and explains linked-device history", async () => {
    const now = 1_700_001_000_000;
    const state = createFakeSignalState(now, true, "LinkedDevice");
    state.chats = [
      makeChat("aci:old-unpinned", "Older Direct", {
        pinned: false,
        unread: 1,
        lastMessage: makeMsg(1, "aci:old-unpinned", "Earlier message", { timestamp: now - 60_000 }),
      }),
      makeChat("aci:old-pinned", "Older Pinned", {
        pinned: true,
        lastMessage: makeMsg(2, "aci:old-pinned", "Older pinned", { timestamp: now - 40_000 }),
      }),
      makeChat("aci:empty", "No History Yet", {
        pinned: false,
        lastMessage: undefined,
      }),
      makeChat("aci:new-unpinned", "Newest Direct", {
        pinned: false,
        lastMessage: makeMsg(3, "aci:new-unpinned", "Just sent!", { timestamp: now - 5_000, out: true }),
      }),
      makeChat("aci:new-pinned", "Newest Pinned", {
        pinned: true,
        lastMessage: makeMsg(4, "aci:new-pinned", "Newest pinned", { timestamp: now - 10_000, out: true }),
      }),
    ];

    const { alpha } = await openSignalApp(state, now, { extraMounts: ["assistant"] });
    await vi.waitFor(() => expect(shownText()).toContain("Newest Direct"));

    const rowLabels = Array.from(document.querySelectorAll('main[aria-label="Signal chats"] ul > li > div > button'))
      .map((el) => el.textContent ?? "");
    expect(rowLabels.map((text) => {
      if (text.includes("Newest Pinned")) return "Newest Pinned";
      if (text.includes("Older Pinned")) return "Older Pinned";
      if (text.includes("Newest Direct")) return "Newest Direct";
      if (text.includes("Older Direct")) return "Older Direct";
      if (text.includes("No History Yet")) return "No History Yet";
      return text;
    })).toEqual(["Newest Pinned", "Older Pinned", "Newest Direct", "Older Direct", "No History Yet"]);

    expect(button("Ask Alpha in Signal")).toBeUndefined();
    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    const ask = await observeSignal(alpha);
    const openMenu = (label: string) => drawn(() => button(label)?.dispatchEvent(new KeyboardEvent("keydown", { key: "Enter", bubbles: true })));
    const whichMenu = () => {
      const read = screenReadCommand("Which menu is open?", ask.shown());
      if (!read) throw new Error("Expected a local Signal menu reply");
      return read;
    };
    await openMenu("Signal options");
    const menuItems = Array.from(document.querySelectorAll('[role="menuitem"]')).map((el) => el.textContent?.trim() ?? "");
    expect(menuItems.length).toBeGreaterThan(0);
    expect(menuItems.some((label) => /ask alpha/i.test(label))).toBe(false);
    const options = whichMenu();
    expect(screenReadReply(options, true)).toBe("Signal options is open.");

    // spec/app/signal/index.md, "Marking through the displayed message leaves later arrivals unread"
    const desk = alpha.runtime.runSync(SignalDesk);
    const mark = { type: "screen_press", label: "Mark listed chats read" } as const;
    const review = () => screenVisit(ask.shown(), "Press " + mark.label);
    const marking = review();
    expect(screenRunNow(mark, false, marking)).toBe("ControlNeedsReview");
    const delayed = desk.markListedRead(desk.shown.get().listedRead);
    await drawn(() => alpha.runtime.runPromise(desk.look()));
    expect(screenRunNow(mark, true, marking)).toBe("ControlRunsNow");

    const arrival = makeMsg(5, "aci:old-unpinned", "New since review", { timestamp: now });
    state.chats = state.chats.map((chat) => chat.chat === arrival.chat ? { ...chat, unread: 2, lastMessage: arrival } : chat);
    await drawn(() => alpha.runtime.runPromise(desk.look()));
    await vi.waitFor(() => expect(shownText()).toContain("New since review"));
    expect(screenReadReply(options, true)).toBe("Signal options is open.");
    expect(screenRunNow(mark, true, marking)).toBe("ControlNotRun");
    expect(await ask.press(mark.label, marking, true)).toMatchObject({ kind: "refused" });
    await drawn(() => alpha.runtime.runPromise(delayed));
    expect(state.readMarks).toEqual([]);
    expect(await ask.press(mark.label, review(), true)).toEqual({ kind: "applied" });
    await vi.waitFor(() => expect(state.readMarks).toEqual([{ chat: arrival.chat, upTo: arrival.id }]));

    await openMenu("Actions for Newest Direct");
    expect(screenReadReply(options, true)).not.toContain("Signal options");
    expect(whichMenu().kind).toBe("unavailable");
    const actions = ask.shown()?.description;
    expect(actions?.layer).toBe("Chat actions");
    expect(JSON.stringify(actions)).not.toMatch(/Newest Direct|aci:new-unpinned/u);
    await drawn(() => [...document.querySelectorAll<HTMLElement>('[role="menuitem"]')].find((item) => item.textContent === "Archive")?.click());
    await vi.waitFor(() => expect(state.archivePaths).toEqual(["/api/signal/account/chats/aci:new-unpinned/archive"]));
    expect(shownText()).not.toContain("does not carry that route");
    await vi.waitFor(() => expect(shownText()).not.toContain("Newest Direct"));
    await selectTab("Archived");
    await vi.waitFor(() => expect(shownText()).toContain("Newest Direct"));

    await press(/Newest Direct/);
    await vi.waitFor(() => expect(document.querySelector('[data-alpha-signal-conversation="aci:new-unpinned"]')).not.toBeNull());
    expect(button("Ask Alpha about this chat")).toBeUndefined();
    await press("Back to chats");

    await closeAll();
    const unlinked = createFakeSignalState(now, false, "LinkedDevice");
    unlinked.status = {
      configured: true,
      now,
      qrUri: "sgnl://linkdevice?uuid=link-1&pub_key=pubKey1",
      auth: emptyAuth({ stage: "LinkSecondaryQr", mode: "LinkedDevice", qrExpiresAt: now + 120_000 }),
    };
    await openSignalApp(unlinked, now);
    await vi.waitFor(() => expect(shownText()).toContain("Earlier chat history stays on your primary phone."));
  });

  it("renders native peer thumbnails, sanitizes raw identifiers, supports Sync from phone, auto-loads inline images, distinguishes delivered vs read, and gates android-loopback onboarding", async () => {
    const loopbackState = createFakeSignalState(1_700_000_900_000, false);
    loopbackState.backend = "android-loopback";
    await openSignalApp(loopbackState, 1_700_000_900_000);
    await vi.waitFor(() => expect(shownText()).toContain("Link existing account"));
    expect(button("Create new account")?.disabled).toBe(true);
    expect(button("Transfer or restore account")?.disabled).toBe(true);
    expect(button("Link existing account")?.disabled).toBe(false);

    loopbackState.statusState = "error";
    loopbackState.status = { ...loopbackState.status, error: "Primary device cancelled linking." };
    await press("Link existing account");
    await vi.waitFor(() => expect(document.querySelector("[data-signal-link-error]")).not.toBeNull());
    expect(shownText()).toContain("Linking failed");
    expect(button("New QR")).not.toBeUndefined();
    await closeAll();

    const state = createFakeSignalState(1_700_001_000_000, true, "LinkedDevice");
    state.websocketConnected = false;
    state.chats = [];
    await openSignalApp(state, 1_700_001_000_000);
    await vi.waitFor(() => expect(shownText()).toContain("No conversations yet"));
    expect(shownText()).not.toContain("Reconnecting…");
    expect(document.querySelector('[role="tab"][aria-label*="Requests"]')).toBeNull();

    state.syncStatus = 429;
    await press("Sync from phone");
    await vi.waitFor(() => expect(state.syncCalls).toBe(1));
    await vi.waitFor(() => expect(shownText()).toContain("Wait 15 seconds"));

    const rawUuid = "11111111-2222-4333-8444-555555555555";
    const unnamedChat = makeChat(`aci:${rawUuid}`, `aci:${rawUuid}`, { kind: "DirectChat" });
    const rawGroup = makeChat("group:deadbeef", "group:deadbeef", { kind: "GroupV2" });
    const namedPeer = makeChat("aci:22222222-3333-4444-8555-666666666666", "Maya Chen", {
      kind: "DirectChat",
      aci: "22222222-3333-4444-8555-666666666666",
    });
    state.chats = [namedPeer, unnamedChat, rawGroup];
    state.chatThumbnails = { [namedPeer.chat]: "/9j/4AAQSkZJRgABAQAAAQABAAD/" };
    state.uniqueDirectNames = { [namedPeer.chat]: true };
    state.messages.set(namedPeer.chat, [
      makeMsg(501, namedPeer.chat, "Delivered msg", { out: true, receiptStatus: "delivered" }),
      makeMsg(502, namedPeer.chat, "Read msg", { out: true, receiptStatus: "read" }),
      makeMsg(503, namedPeer.chat, "", {
        out: false,
        senderName: "Maya Chen",
        attachments: [{ id: "img-auto", mime: "image/png", size: 2048, fileName: "board.png" }],
      }),
    ]);
    state.attachments.set("img-auto", { id: "img-auto", mime: "image/png", base64: "iVBORw0KGgo=", fileName: "board.png" });
    state.messages.set(rawGroup.chat, [
      makeMsg(601, rawGroup.chat, "Group hello", {
        out: false,
        senderId: "aci:22222222-3333-4444-8555-666666666666",
        senderName: "aci:22222222-3333-4444-8555-666666666666",
      }),
    ]);
    await closeAll();

    const { alpha: parityAlpha } = await openSignalApp(state, 1_700_001_000_000);
    await vi.waitFor(() => expect(shownText()).toContain("Maya Chen"));
    expect(shownText()).toContain("Signal contact");
    expect(shownText()).toContain("Signal Group");
    expect(shownText()).not.toContain(rawUuid);
    expect(shownText()).not.toContain("group:deadbeef");
    const parityDesk = parityAlpha.runtime.runSync(SignalDesk);
    expect(signalAvatarSrc(parityDesk.shown.get().chatThumbnails[namedPeer.chat])).toBe("data:image/jpeg;base64,/9j/4AAQSkZJRgABAQAAAQABAAD/");
    expect(signalAvatarSrc("data:image/svg+xml;base64,PHN2Zz48L3N2Zz4=")).toBeUndefined();
    expect(signalAvatarSrc("/9j/bad!chars")).toBeUndefined();

    await press(/Maya Chen/);
    await vi.waitFor(() => expect(shownText()).toContain("Delivered msg"));
    expect(document.querySelector('[aria-label="Delivered"]')).not.toBeNull();
    expect(document.querySelector('[aria-label="Read"]')).not.toBeNull();
    await vi.waitFor(() => expect(document.querySelector('img[alt="board.png"]')).not.toBeNull());
    await press("Back to chats");

    await press(/Signal Group/);
    await vi.waitFor(() => expect(shownText()).toContain("Group hello"));
    expect(shownText()).toContain("Maya Chen");
    expect(shownText()).not.toContain("22222222-3333-4444-8555-666666666666");
  });

  it("keeps FAB clearance on chat list, marks thread composer floatingDock, mounts JumpToLatest on scroller, clears removed wire metadata, and masks raw IDs in banners and Home card previews", async () => {
    const now = 1_700_002_000_000;
    const rawRequestUuid = "33333333-4444-4555-8666-777777777777";
    const rawSafetyUuid = "44444444-5555-4666-8777-888888888888";
    const rawUnreadUuid = "55555555-6666-4777-8888-999999999999";
    const state = createFakeSignalState(now, true, "PrimaryDevice");
    const maya = makeChat("aci:maya", "Maya Chen", {
      kind: "DirectChat",
      lastMessage: makeMsg(1, "aci:maya", "Hello there", { timestamp: now - 10_000 }),
    });
    const rawRequest = makeChat(`aci:${rawRequestUuid}`, `aci:${rawRequestUuid}`, {
      kind: "DirectChat",
      requestState: "PendingRequest",
      lastMessage: makeMsg(2, `aci:${rawRequestUuid}`, "Can we talk?", { timestamp: now - 20_000 }),
    });
    const rawSafety = makeChat(`aci:${rawSafetyUuid}`, `aci:${rawSafetyUuid}`, {
      kind: "DirectChat",
      safetyState: "Changed",
      lastMessage: makeMsg(3, `aci:${rawSafetyUuid}`, "New phone", { timestamp: now - 30_000 }),
    });
    const rawUnread = makeChat(`aci:${rawUnreadUuid}`, `aci:${rawUnreadUuid}`, {
      kind: "DirectChat",
      unread: 2,
      lastMessage: makeMsg(4, `aci:${rawUnreadUuid}`, "Unread ping", { timestamp: now - 5_000 }),
    });
    state.chats = [maya, rawRequest, rawSafety, rawUnread];
    state.chatThumbnails = { [maya.chat]: "/9j/4AAQSkZJRgABAQAAAQABAAD/" };
    state.uniqueDirectNames = { [maya.chat]: true };
    state.messages.set(maya.chat, [
      makeMsg(1, maya.chat, "Hello there", { timestamp: now - 10_000 }),
    ]);

    const { alpha } = await openSignalApp(state, now);
    await vi.waitFor(() => expect(shownText()).toContain("Maya Chen"));

    const chatListMain = document.querySelector<HTMLElement>('main[aria-label="Signal chats"]');
    expect(chatListMain?.className).toContain("+5.5rem)]");

    const bridge = alpha.runtime.runSync(MessagingBridge);
    await vi.waitFor(() => expect(bridge.snapshot().cards.Signal?.rows.length).toBe(1));
    expect(bridge.snapshot().cards.Signal?.rows[0]?.title).toBe("Signal contact");
    expect(bridge.snapshot().cards.Signal?.rows[0]?.title).not.toContain(rawUnreadUuid);

    const desk = alpha.runtime.runSync(SignalDesk);
    expect(desk.shown.get().chatThumbnails[maya.chat]).toBe("/9j/4AAQSkZJRgABAQAAAQABAAD/");
    expect(desk.shown.get().uniqueDirectNames[maya.chat]).toBe(true);

    delete state.chatThumbnails[maya.chat];
    delete state.uniqueDirectNames[maya.chat];
    await alpha.runtime.runPromise(desk.look());
    await vi.waitFor(() => expect(desk.shown.get().chatThumbnails[maya.chat]).toBeUndefined());
    expect(desk.shown.get().uniqueDirectNames[maya.chat]).toBeUndefined();

    await press(/Maya Chen/);
    await vi.waitFor(() => expect(shownText()).toContain("Hello there"));
    const composer = document.querySelector<HTMLElement>("[data-alpha-composer]");
    expect(composer).not.toBeNull();
    expect(document.documentElement.hasAttribute("data-alpha-covers-dock")).toBe(true);
    const scroller = document.querySelector<HTMLElement>("[data-alpha-chat-scroller]");
    expect(scroller).not.toBeNull();
    expect(scroller?.querySelector("[data-alpha-jump-latest]")).not.toBeNull();
    await press("Back to chats");

    await selectTab(/^Requests/);
    await vi.waitFor(() => expect(shownText()).toContain("Can we talk?"));
    await press(/Can we talk\?/);
    await vi.waitFor(() => expect(document.querySelector("[data-signal-request-banner]")).not.toBeNull());
    expect(shownText()).toContain("Signal contact wants to message you.");
    expect(shownText()).not.toContain(rawRequestUuid);
    await press("Back to chats");

    await selectTab("All");
    await vi.waitFor(() => expect(shownText()).toContain("New phone"));
    await press(/New phone/);
    await vi.waitFor(() => expect(document.querySelector("[data-signal-safety-banner]")).not.toBeNull());
    expect(shownText()).toContain("Safety number changed with Signal contact.");
    expect(shownText()).not.toContain(rawSafetyUuid);
  });
});
