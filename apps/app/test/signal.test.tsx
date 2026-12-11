// @vitest-environment happy-dom
// spec/app/signal/index.md, "Story: Link and use my Signal account on my phone"; spec/app/signal/index.md, "Story: Protect the local Signal bridge and agent send proposals"; spec/app/signal/index.md, "Story: Shield sensitive Signal setup, companion linking and safety surfaces on the phone"; spec/app/signal/index.md, "Story: Share bounded Signal context with Ask Alpha only on non-sensitive authenticated views"
import type {
  Account,
  SignalChat,
  SignalDevice,
  SignalDisappearingTimer,
  SignalMessage,
  SignalPolicy,
  SignalProposal,
  SignalSafetyNumber,
  SignalStatus,
} from "@elizaos/plugin-signal-client";
import { Effect } from "effect";
import { afterEach, describe, expect, it, vi } from "vitest";
import { Machine as Prefs } from "../gen/app__settings__preferences.effect.vibe";
import { Machine as Shell } from "../gen/app__shell.effect.vibe";
import { MessagingBridge, boundedMessagingContext } from "../src/messaging/bridge.vibe";
import { From } from "../src/runtime/index.vibe";
import { SignalDesk } from "../src/signal/desk.vibe";
import { button, choose, closeAll, drawn, fill, later, only, openOver, press, pressOnTop, shownText, underAct, until } from "./alpha.tsx";
import { type Route, answering, readJsonBody } from "./fakes/routes.ts";
import { scene, services } from "./fakes/scene.ts";
import { fakeWorld } from "./fakes/world.vibe";

underAct();
afterEach(closeAll);

interface FakeSignalState {
  served: boolean;
  requireCaptcha: boolean;
  status: SignalStatus;
  chats: SignalChat[];
  readonly messages: Map<string, SignalMessage[]>;
  devices: SignalDevice[];
  readonly safetyNumbers: Map<string, SignalSafetyNumber>;
  policy: SignalPolicy;
  proposal: SignalProposal | undefined;
  readonly searched: string[];
  readonly sent: Array<{ readonly chat: string; readonly text: string; readonly replyTo?: number }>;
  readonly reacted: Array<{ readonly chat: string; readonly message: number; readonly emoji: string }>;
  readonly edited: Array<{ readonly chat: string; readonly message: number; readonly text: string }>;
  readonly deleted: Array<{ readonly chat: string; readonly message: number; readonly forEveryone: boolean }>;
  readonly timers: Array<{ readonly chat: string; readonly seconds: number }>;
  readonly approvedProposals: number[];
  readonly declinedProposals: number[];
  readonly alphaMetadata: Array<Record<string, unknown> | undefined>;
  alphaNextReply: string;
  alphaStageProposal?: SignalProposal;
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
      { aci: "aci:elena", name: "Elena Rostova", role: "member" },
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
      digits60: "123456789012345678901234567890123456789012345678901234567890",
      fingerprint: "fp-elena-v2",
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
    messages,
    devices,
    safetyNumbers,
    policy: {
      mode: "ProposalOnly",
      autoChats: [],
      allowAutoReact: false,
      undoWindowMs: 10000,
    },
    proposal: undefined,
    searched: [],
    sent: [],
    reacted: [],
    edited: [],
    deleted: [],
    timers: [],
    approvedProposals: [],
    declinedProposals: [],
    alphaMetadata: [],
    alphaNextReply: "I drafted a Signal reply for Maya Chen. Review and approve below.",
  };
}

function str(value: unknown, fallback = ""): string {
  return typeof value === "string" ? value : fallback;
}

function signalFakeRoutes(state: FakeSignalState, now: () => number): Route[] {
  let msgSeq = 500;
  let convSeq = 1;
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
        return Response.json({ ...state.status, now: now() });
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
        if (!token.startsWith("signalcaptcha://")) return refused(400, "SIGNAL_INVALID_CAPTCHA", "Invalid CAPTCHA token");
        state.status = {
          ...state.status,
          now: now(),
          auth: { ...state.status.auth, stage: "RegisterVerify", resendAt: now() + 30_000, trouble: "Fine" },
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
        state.devices = state.devices.filter((d) => d.deviceId !== target);
        state.status = { ...state.status, now: now(), linkedDevices: state.devices, auth: { ...state.status.auth, linkedDevices: Math.max(0, state.devices.length - 1) } };
        return Response.json(state.status);
      }
      if (request.method === "GET" && sub === "chats") {
        const filter = url.searchParams.get("filter") ?? "all";
        const q = (url.searchParams.get("query") ?? "").toLowerCase();
        const list = state.chats.filter((c) => {
          if (filter === "requests") return c.requestState === "PendingRequest";
          if (filter === "archived") return c.archived && c.requestState !== "PendingRequest";
          if (c.requestState === "PendingRequest" || c.archived) return false;
          if (filter === "unread") return c.unread > 0;
          if (filter === "groups") return c.kind === "GroupV2";
          return true;
        }).filter((c) => q === "" || c.title.toLowerCase().includes(q));
        const unread = state.chats.filter((c) => !c.archived && c.requestState === "Accepted").reduce((s, c) => s + c.unread, 0);
        const requests = state.chats.filter((c) => c.requestState === "PendingRequest").length;
        return Response.json({ chats: list, cursor: "", found: list.length, unread, requests, now: now() });
      }
      if (request.method === "GET" && sub === "history") {
        const chat = url.searchParams.get("chat") ?? "";
        const msgs = state.messages.get(chat) ?? [];
        const row = state.chats.find((c) => c.chat === chat);
        return Response.json({ messages: msgs, cursor: "", unread: row?.unread ?? 0, readUpTo: 0 });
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
      if (request.method === "POST" && sub === "send") {
        const chat = String(body.chat);
        const text = String(body.text);
        const msg = makeMsg(++msgSeq, chat, text, { out: true, senderId: "aci:owner", senderName: "You", receiptStatus: "sent" });
        state.sent.push({ chat, text });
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
        return updateMessage(chat, message, (m) => ({ ...m, deletedForEveryone: forEveryone, deletedForMe: !forEveryone }));
      }
      if (request.method === "POST" && sub === "read") {
        const chat = String(body.chat);
        const upTo = Number(body.upTo ?? 0);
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
      const chatMatch = /^chats\/([^/]+)\/(pin|mute|archive|request|disappearing)$/u.exec(sub);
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
          state.chats = state.chats.map((c) => (c.chat === chatId ? { ...c, muted: body.muted === true } : c));
        } else if (action === "archive") {
          state.chats = state.chats.map((c) => (c.chat === chatId ? { ...c, archived: body.archived === true } : c));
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
          return refused(409, "PROPOSAL_STALE", "Proposal revision is stale");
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
        return Response.json({ id, told: "Untold" });
      }
      return refused(404, "SIGNAL_NOT_FOUND", `No route for ${sub}`);
    })();
  };

  return [alphaRoute, signalRoute];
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

async function openSignalApp(
  state: FakeSignalState,
  now: number,
  extraMounts: ReadonlyArray<"assistant" | "assistant/messaging"> = [],
) {
  const world = { ...scene(), phone: false, now };
  const baseServices = services(world);
  const customAgent = answering([
    ...signalFakeRoutes(state, () => world.now),
    (request) => baseServices.agent(request),
  ]);
  const opened = await openOver(
    fakeWorld(world, { agent: customAgent }),
    only("home", "view:Signal", ...extraMounts),
    world,
  );
  await drawn(() => opened.alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "openView", view: "Signal" }))));
  await until(opened.alpha, opened.alpha.runtime, Shell, (shown) => shown.trail.at(-1) === "Signal");
  return { ...opened, world };
}

describe('Signal full UI & shell journeys (spec/app/signal/index.md, "Story: Link and use my Signal account on my phone"; spec/app/signal/index.md, "Story: Protect the local Signal bridge and agent send proposals"; spec/app/signal/index.md, "Story: Shield sensitive Signal setup, companion linking and safety surfaces on the phone"; spec/app/signal/index.md, "Story: Share bounded Signal context with Ask Alpha only on non-sensitive authenticated views")', () => {
  it("handles 404 absence, renders the sensitive onboarding hub, and completes 4-step primary registration with manual CAPTCHA handoff", async () => {
    const state = createFakeSignalState(1_700_000_100_000, false);
    state.served = false;
    state.requireCaptcha = true;
    const { alpha } = await openSignalApp(state, 1_700_000_100_000);
    const bridge = () => alpha.runtime.runSync(MessagingBridge);

    // spec/app/signal/index.md, "Signal says it is not on the phone while the agent answers that it has no Signal, instead of waiting for a link"
    await vi.waitFor(() => expect(shownText()).toContain("Signal is not on this phone yet"));
    expect(boundedMessagingContext(bridge().contextOf("Signal"))).toBeUndefined();

    // spec/app/signal/index.md, "The onboarding hub shows create-account, link-device, and migrate paths whenever Signal is offered and not yet authenticated"
    state.served = true;
    await drawn(() => alpha.runtime.runPromise(Effect.flatMap(SignalDesk, (desk) => desk.look())));
    await vi.waitFor(() => expect(shownText()).toContain("Create new account"));
    expect(shownText()).toContain("Link existing account");
    expect(shownText()).toContain("Transfer or restore account");
    expect(document.querySelector('[data-signal-surface="onboarding"]')?.getAttribute("data-alpha-sensitive")).toBe("true");
    expect(boundedMessagingContext(bridge().contextOf("Signal"))).toBeUndefined();

    await press("Create new account");
    await vi.waitFor(() => expect(document.querySelector('[data-signal-surface="register"]')?.getAttribute("data-alpha-sensitive")).toBe("true"));
    await fill("Phone number", "+14155550199");
    await press("Continue");
    await vi.waitFor(() => expect(shownText()).toContain("Verify humanity"));
    await fill("Signal CAPTCHA token", "signalcaptcha://signal-hcaptcha.test-token");
    await press("Submit CAPTCHA");
    await vi.waitFor(() => expect(shownText()).toContain("Verification code"));
    await fill("Verification code", "482910");
    await press("Verify code");
    await vi.waitFor(() => expect(shownText()).toContain("Profile & PIN"));
    await fill("Display name", "Alex Rivera");
    await fill("Signal PIN", "4829");
    await press("Complete registration");

    // spec/app/signal/index.md, "The chats show only while the agent says the account is linked, and linking shows otherwise"
    await vi.waitFor(() => expect(shownText()).toContain("Maya Chen"));
    expect(document.querySelector('[data-signal-surface="chats"]')).not.toBeNull();
    expect(boundedMessagingContext(bridge().contextOf("Signal"))?.authenticated).toBe(true);
    expect(bridge().snapshot().cards.Signal).toMatchObject({ connected: true, unread: 2 });
  });

  it("links an existing account as a LinkedDevice via QR and hides primary-only companion linking", async () => {
    const state = createFakeSignalState(1_700_000_200_000, false);
    await openSignalApp(state, 1_700_000_200_000);
    await vi.waitFor(() => expect(shownText()).toContain("Link existing account"));

    await press("Link existing account");
    await vi.waitFor(() => expect(document.querySelector('[role="img"][aria-label="Signal device-link QR code"]')).not.toBeNull());
    expect(document.querySelector('[data-signal-surface="link-secondary"]')?.getAttribute("data-alpha-sensitive")).toBe("true");
    expect(document.querySelector("[data-signal-link-uri]")?.textContent).toContain("sgnl://linkdevice?uuid=link-uuid-01");

    const pollLinkNaming = async () => {
      state.status = { ...state.status, auth: { ...state.status.auth, stage: "LinkSecondaryNaming" } };
      await press("Check link status");
      await vi.waitFor(() => expect(shownText()).toContain("Continue to device name"));
    };
    await pollLinkNaming();
    expect(document.querySelector('[role="img"][aria-label="Signal device-link QR code"]')).not.toBeNull();

    await press("Back");
    await vi.waitFor(() => expect(document.querySelector('[data-signal-surface="onboarding"]')).not.toBeNull());
    await press("Link existing account");
    await vi.waitFor(() => expect(document.querySelector('[role="img"][aria-label="Signal device-link QR code"]')).not.toBeNull());

    await pollLinkNaming();
    await press("Continue to device name");
    await vi.waitFor(() => expect(shownText()).toContain("Name this device"));
    await fill("Device name", "Alpha Secondary");
    await press("Finish linking");

    await vi.waitFor(() => expect(shownText()).toContain("Maya Chen"));

    // spec/app/signal/index.md, "Only a primary authenticated Signal device offers companion device linking on the phone"
    await choose("Signal options", "Linked devices");
    await vi.waitFor(() => expect(shownText()).toContain("Linked device"));
    expect(shownText()).toContain("Linking new devices requires your primary Signal phone.");
    expect(document.querySelector("[data-signal-companion-box]")).toBeNull();
  });

  it("supports account migration via SVR2 PIN (with lockout tracking), Direct Device Transfer SAS, and Encrypted Backup", async () => {
    const state = createFakeSignalState(1_700_000_300_000, false);
    state.status = { ...state.status, auth: { ...state.status.auth, pinTriesLeft: 2 } };
    const { alpha } = await openSignalApp(state, 1_700_000_300_000);
    await vi.waitFor(() => expect(shownText()).toContain("Transfer or restore account"));

    await press("Transfer or restore account");
    await vi.waitFor(() => expect(document.querySelector('[data-signal-surface="migrate"]')?.getAttribute("data-alpha-sensitive")).toBe("true"));
    expect(document.querySelector("[data-signal-pin-tries]")?.textContent).toBe("2 attempts left");

    await fill("Recovery Signal PIN", "9999");
    await press("Restore account");
    await vi.waitFor(() => expect(document.querySelector("[data-signal-pin-tries]")?.textContent).toBe("1 attempts left"));
    expect(shownText()).toContain("Signal PIN did not match");

    await selectTab("Transfer");
    await vi.waitFor(() => expect(shownText()).toContain("Start device transfer"));
    await press("Start device transfer");
    await vi.waitFor(() => expect(document.querySelector("[data-signal-sas-code]")?.textContent).toBe("741 852"));

    await press("Cancel");
    await vi.waitFor(() => expect(shownText()).toContain("SAS codes did not match"));
    await selectTab("Backup");
    await vi.waitFor(() => expect(shownText()).toContain("Import backup"));
    await fill("Backup payload", "eyJ2IjoxLCJjaGF0cyI6W119");
    await fill("Backup MAC", "hmac-sha256-valid-tag");
    await fill("Backup passphrase", "12345 67890 12345 67890 12345 67890");
    await press("Import backup");
    await vi.waitFor(() => expect(shownText()).toContain("Maya Chen"));
    expect(boundedMessagingContext(alpha.runtime.runSync(MessagingBridge).contextOf("Signal"))?.authenticated).toBe(true);
  });

  it("filters chats, accepts message requests, debounces search, handles Safety Number Changed shielding, and sends/edits/deletes/sets timer", async () => {
    const state = createFakeSignalState(1_700_000_400_000, true, "PrimaryDevice");
    const { alpha } = await openSignalApp(state, 1_700_000_400_000);
    const bridge = () => alpha.runtime.runSync(MessagingBridge);
    await vi.waitFor(() => expect(shownText()).toContain("Maya Chen"));

    // spec/app/signal/index.md, "A search goes to the agent once typing pauses, and clearing it shows the chats at once"
    await press("Search Signal");
    await fill("Search Signal", "thermal");
    await later(alpha, 150);
    expect(state.searched).toEqual([]);
    await later(alpha, 350);
    await vi.waitFor(() => expect(state.searched).toEqual(["thermal"]));
    await fill("Search Signal", "");
    await vi.waitFor(() => expect(document.querySelector('[aria-label="Messages"]')).toBeNull());

    await selectTab(/^Requests/);
    await vi.waitFor(() => expect(shownText()).toContain("Samira Patel"));
    await press(/Samira Patel/);
    await vi.waitFor(() => expect(document.querySelector("[data-signal-request-banner]")).not.toBeNull());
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
    await pressOnTop("Close safety number");
    await vi.waitFor(() => expect(document.querySelector("[data-signal-safety-banner]")).toBeNull());
    expect(document.querySelector("[data-signal-composer-locked]")).toBeNull();
    expect(boundedMessagingContext(bridge().contextOf("Signal"))?.conversation?.id).toBe("aci:elena");

    await fill("Signal message", "Verified your new safety number!");
    await press("Send");
    await vi.waitFor(() => expect(state.sent.at(-1)).toEqual({ chat: "aci:elena", text: "Verified your new safety number!" }));
    await press("Chat info");
    await vi.waitFor(() => expect(shownText()).toContain("Disappearing messages"));
    await press(/Disappearing messages/);
    await vi.waitFor(() => expect(shownText()).toContain("24 hours"));
    await press("24 hours");
    await vi.waitFor(() => expect(state.timers.at(-1)).toEqual({ chat: "aci:elena", seconds: 86400 }));
  });

  it("links and unlinks companion devices in PrimaryDevice mode, manages Alpha Agent Controls, and syncs Ask Alpha proposals with MessagingDrafts", async () => {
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
    const { alpha } = await openSignalApp(state, 1_700_000_500_000, ["assistant", "assistant/messaging"]);
    const bridge = () => alpha.runtime.runSync(MessagingBridge);
    await vi.waitFor(() => expect(shownText()).toContain("Maya Chen"));

    await choose("Signal options", "Linked devices");
    await vi.waitFor(() => expect(shownText()).toContain("Link new companion device"));
    await fill("Companion device URI", "sgnl://linkdevice?uuid=desk-99&pub_key=pubKeyCompanion99");
    await press("Link device");
    await vi.waitFor(() => expect(document.querySelector('[data-signal-surface="companion-review"]')?.getAttribute("data-alpha-sensitive")).toBe("true"));
    expect(boundedMessagingContext(bridge().contextOf("Signal"))).toBeUndefined();
    await press("Approve link");
    await vi.waitFor(() => expect(shownText()).toContain("Signal Desktop"));
    await pressOnTop("Close linked devices");

    await press("Ask Alpha in Signal");
    await vi.waitFor(() => expect(document.querySelector("[data-signal-alpha-panel]")).not.toBeNull());
    expect(document.querySelector("[data-signal-alpha-context]")?.textContent).toContain("Signal · Chats");
    await fill("Ask Alpha in Signal", "Draft a reply to Maya Chen");
    await press("Send to Alpha");
    await vi.waitFor(() => expect(shownText()).toContain("Sounds good — see you at 2pm with the thermal logs."));
    expect(state.alphaMetadata.at(-1)?.messagingContext).toBeDefined();

    await pressOnTop("Close Ask Alpha");
    await drawn(() => alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "raise", detent: "Sheet" }))));
    await until(alpha, alpha.runtime, Shell, (shellState) => shellState.assistant === "Sheet");
    await vi.waitFor(() => expect(document.querySelector('[data-alpha-review="assistant-signal-proposal-42"]')).not.toBeNull(), { timeout: 5000 });
    const sendBtn = document.querySelector<HTMLButtonElement>('[data-alpha-review="assistant-signal-proposal-42"] [data-alpha-review-send]');
    expect(sendBtn).not.toBeNull();
    await drawn(() => sendBtn?.click());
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
    await drawn(() => alpha.runtime.runPromise(Effect.flatMap(SignalDesk, (desk) => desk.look())));
    await vi.waitFor(() => expect(document.querySelector('[data-alpha-review="assistant-signal-proposal-43"]')).not.toBeNull());
    const timerBtn = document.querySelector<HTMLButtonElement>('[data-alpha-review="assistant-signal-proposal-43"] [data-alpha-review-send]');
    expect(timerBtn?.disabled).toBe(false);
    expect(timerBtn?.textContent).toContain("Apply timer");
    state.proposal = undefined;
    await drawn(() => timerBtn?.click());
    await vi.waitFor(() => expect(shownText()).toContain("Signal did not confirm Alpha's message"));
    await drawn(() => alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "goBack" }))));

    await drawn(() => alpha.runtime.runPromise(Effect.flatMap(Prefs, (prefs) => prefs.send({ type: "setShare", share: "SignalContext", on: false, at: 1_700_000_500_000 }, From.owner))));
    await press("Ask Alpha in Signal");
    await vi.waitFor(() => expect(document.querySelector("[data-signal-alpha-context]")?.textContent).toContain("Private · Withheld"));
    await fill("Ask Alpha in Signal", "Summarize unread");
    await press("Send to Alpha");
    await vi.waitFor(() => expect(state.alphaMetadata.length).toBe(2));
    expect(state.alphaMetadata.at(-1)?.messagingContext).toBeUndefined();
    await pressOnTop("Close Ask Alpha");

    await press("Signal settings");
    await vi.waitFor(() => expect(document.querySelector("[data-signal-agent-controls]")).not.toBeNull());
    await selectTab("Auto-Reply Allowlist");
    await vi.waitFor(() => expect(state.policy.mode).toBe("AutoReplyAllowlist"));
    const undo30 = button("30s");
    expect(undo30).not.toBeUndefined();
    await drawn(() => undo30?.click());
    await vi.waitFor(() => expect(state.policy.undoWindowMs).toBe(30000));

    await press("Sign out & wipe");
    await pressOnTop("Sign out");
    await vi.waitFor(() => expect(shownText()).toContain("Create new account"));
    expect(state.status.auth.stage).toBe("SignedOut");
  });
});
