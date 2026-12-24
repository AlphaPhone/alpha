// spec/app/slack/index.md, "Story: Connect a Slack workspace from my phone"; spec/app/telegram/index.md, "Story: Use my Telegram account on my phone"; spec/app/platform/index.md, "Story: Hear what my agent tells me on my phone"
import type {
  SlackAccountView, SlackActivityView, SlackCommandCatalogEntry, SlackConversationView, SlackDraftView, SlackMessageView, SlackSendRequest, SlackUserView,
} from "@elizaos/plugin-slack-client";
import {
  isHttpsUrl,
  type BotCallbackInput,
  type Person,
  type Proposal,
  type RequestWebAppInput,
  type Status,
  type TelegramBotCallbackAnswer,
  type TelegramBotCommand,
  type TelegramChat,
  type TelegramChatPhoto,
  type TelegramMediaData,
  type TelegramMessage,
  type TelegramPeerProfile,
  type TelegramWebApp,
  type UpdateMeProfileInput,
} from "@elizaos/plugin-telegram-client";
import { type Faked, plugin } from "./phone.ts";
import { type Route, readJsonBody } from "./routes.ts";

/** The owner's Slack as the agent's routes hold it: its accounts, conversations, messages, drafts and the changes it numbered. */
export interface SlackScene {
  readonly callbackPath: "/oauth/callback" | "/oauth/standalone";
  unreachable?: boolean;
  signIn: "available" | "unconfigured";
  /** Whether the owner approves Slack's consent, denies it, closes the browser, or leaves it open without answering. */
  consent: "approves" | "leaves" | "denies" | "closes";
  holdConsentCancel?: Promise<void>;
  /** Approve the open browser request after the owner returns to it. */
  resumeConsent: (() => void) | undefined;
  accountReads: number;
  holdActivity?: Promise<void>;
  holdFrontReset?: () => Promise<void>;
  holdConversations?: Map<string, Promise<void>>;
  holdHistory?: Promise<void>;
  holdUsers?: Map<string, Promise<void>>;
  holdApprove?: Promise<void>;
  approvePhase?: "sent" | "not_sent" | "unconfirmed";
  approveCalls: number;
  /** The workspace the next sign-in connects. */
  joins: SlackAccountView;
  accounts: SlackAccountView[];
  readonly conversations: Map<string, SlackConversationView[]>;
  /** Each conversation's messages, newest first, as Slack answers them, under `<account>/<channel>`. */
  readonly messages: Map<string, SlackMessageView[]>;
  readonly users: Map<string, SlackUserView[]>;
  /** Each query the directory was asked, in order. */
  readonly userLookups: string[];
  drafts: SlackDraftView[];
  events: SlackActivityView[];
  sequence: number;
  readonly started: Set<string>;
  readonly marked: string[];
  readonly posted: SlackSendRequest[];
  /** Whether Slack refuses what the owner posts and changes, as in a channel where they may not. */
  refusesPosts?: boolean;
  /** Whether Slack refuses to mark a conversation read, as in a channel the owner has not joined. */
  refusesMarks?: boolean;
  holdPost?: Promise<void>;
  readonly uploadedFiles: Array<{
    readonly accountId: string;
    readonly channelId: string;
    readonly fileName: string;
    readonly mimeType: string;
    readonly base64: string;
    readonly comment?: string | undefined;
    readonly threadTs?: string | undefined;
  }>;
  failUpload?: { readonly status: number; readonly code: string; readonly message?: string | undefined };
  revoked: string[];
  /** What the messages were searched for, in order. */
  readonly searched: string[];
  readonly commands: SlackCommandCatalogEntry[];
  readonly ranCommands: Array<{
    readonly accountId: string;
    readonly channel: string;
    readonly command: string;
    readonly text?: string | undefined;
    readonly threadTs?: string | undefined;
  }>;
}

const DEFAULT_SLACK_COMMANDS: SlackCommandCatalogEntry[] = [
  { name: "me", usage: "/me <action>", description: "Send an action message in this conversation" },
  { name: "shrug", usage: "/shrug <text>", description: "Append a shrug to your message" },
  { name: "topic", usage: "/topic <text>", description: "Set the topic for this conversation" },
  { name: "leave", usage: "/leave", description: "Leave the current channel" },
  { name: "mute", usage: "/mute", description: "Mute notifications for this conversation" },
  { name: "unmute", usage: "/unmute", description: "Unmute notifications for this conversation" },
];

export function slackScene(callbackPath: SlackScene["callbackPath"] = "/oauth/callback"): SlackScene {
  return {
    callbackPath,
    signIn: "available",
    consent: "approves",
    resumeConsent: undefined,
    accountReads: 0,
    approveCalls: 0,
    joins: { accountId: "T1", teamId: "T1", teamName: "Acme", userId: "U1", userName: "owner" },
    accounts: [], conversations: new Map(), messages: new Map(), users: new Map(), drafts: [], events: [], sequence: 0,
    started: new Set(), marked: [], posted: [], uploadedFiles: [], revoked: [], searched: [], userLookups: [],
    commands: DEFAULT_SLACK_COMMANDS.map((entry) => ({ ...entry })),
    ranCommands: [],
  };
}

/** `AlphaSlackOAuth`: Slack's consent in the phone's browser, which the owner approves, returning the state the agent named and a code. */
export function slackConsent(scene: SlackScene, answer: (state: string) => { state: string; code: string; error: string } = (state) => ({ state, code: "consented", error: "" })): Faked {
  let waiting: { state: string; reject(error: Error): void } | undefined;
  const clear = () => {
    waiting = undefined;
    scene.resumeConsent = undefined;
  };
  return plugin<{ authorize(options: { url: string }): Promise<unknown>; cancel(options: { state: string }): Promise<void> }>(() => ({
    authorize: ({ url }) => {
      const query = new URL(url).searchParams;
      if (query.get("redirect_uri") !== `alphaphone://slack${scene.callbackPath}`) return Promise.reject(new Error("The Slack callback belongs to another app"));
      waiting?.reject(new Error("Slack authorization superseded"));
      clear();
      const state = query.get("state") ?? "";
      if (scene.consent === "closes") return Promise.reject(new Error("Slack authorization closed"));
      if (scene.consent === "denies") return Promise.resolve({ state, code: "", error: "access_denied" });
      if (scene.consent === "leaves") return new Promise((resolve, reject) => {
        const opened = { state, reject };
        waiting = opened;
        scene.resumeConsent = () => {
          if (waiting !== opened) return;
          clear();
          resolve(answer(state));
        };
      });
      return Promise.resolve(answer(state));
    },
    cancel: async ({ state }) => {
      if (waiting?.state !== state) return;
      const canceled = waiting;
      clear();
      canceled.reject(new Error("Slack authorization canceled"));
      const held = scene.holdConsentCancel;
      scene.holdConsentCancel = undefined;
      await held;
    },
  }));
}

/** The newest tap on one of the agent's notices that no app has taken yet, as `AlphaAgentNotices` holds it once eliza verified the tap. */
export interface NoticeTapsScene {
  pending: { token: string; link: string } | undefined;
  taps: number;
  told: () => void;
}

export const noticeTapsScene = (): NoticeTapsScene => ({ pending: undefined, taps: 0, told: () => undefined });

/** `AlphaAgentNotices`: the tap waiting, which the app that opens it takes by its token. */
export function agentNotices(scene: NoticeTapsScene): Faked {
  return (emit) => {
    scene.told = () => emit("noticeOpen", {});
    return {
      pendingTap: () => Promise.resolve(scene.pending ?? {}),
      consumeTap: ({ token }: { token: string }) => {
        const taken = scene.pending?.token === token;
        if (taken) scene.pending = undefined;
        return Promise.resolve({ taken });
      },
    };
  };
}

/** The owner taps the agent's notice that opens `link`, as Android hands it to Alpha after eliza checked the tap. */
export function tapNotice(scene: NoticeTapsScene, link: string) {
  scene.taps += 1;
  scene.pending = { token: `tap-${scene.taps}`, link };
  scene.told();
}

/** Slack's change `kind` in `account`, numbered as the agent numbers it. */
export function slackChanged(scene: SlackScene, change: Omit<SlackActivityView, "sequence">) {
  scene.sequence += 1;
  scene.events.push({ ...change, sequence: scene.sequence });
}

const done = { ok: true };
/** Some of the emoji Telegram takes as a reaction, written as it writes them; it refuses every other one. */
const telegramReactions: ReadonlySet<string> = new Set(["👍", "👎", "\u2764", "🔥", "🥰", "👏", "😁", "🎉", "🤣", "👀"]);

const refused = (status: number, code: string) => Response.json({ error: { code, message: code } }, { status });

/** The 50 `all` the agent answers at `url`'s cursor, and the cursor of those after them. */
function slackPage<T>(url: URL, all: readonly T[]): { readonly rows: readonly T[]; readonly nextCursor?: string } {
  const from = Number(url.searchParams.get("cursor") ?? "0");
  return { rows: all.slice(from, from + 50), ...(from + 50 < all.length ? { nextCursor: String(from + 50) } : {}) };
}

/** The agent's Slack routes over `scene` (eliza's `plugin-slack`, `routes.vibe`). */
export function slackRoutes(scene: SlackScene): Route[] {
  const account = (id: string) => scene.accounts.find((one) => one.accountId === id);
  const key = (accountId: string, channel: string) => `${accountId}/${channel}`;
  return [
    (request, url) => {
      if (!url.pathname.startsWith("/api/slack/")) return undefined;
      if (scene.unreachable) return Promise.reject(new TypeError("agent unreachable"));
      const path = url.pathname.slice("/api/slack/".length).split("/").map(decodeURIComponent);
      const get = request.method === "GET";
      return (async () => {
        const body = get ? {} : await readJsonBody(request);
        if (get && path[0] === "accounts" && path.length === 1) {
          scene.accountReads += 1;
          return Response.json({ accounts: scene.accounts, signIn: scene.signIn });
        }
        if (!get && path.join("/") === "oauth/start") {
          if (body.redirect !== undefined && body.redirect !== "standalone") return refused(409, "SLACK_REDIRECT_UNCONFIGURED");
          const state = `state-${scene.started.size + 1}`;
          const redirect = body.redirect === "standalone" ? "alphaphone://slack/oauth/standalone" : "alphaphone://slack/oauth/callback";
          const query = new URLSearchParams({ client_id: "1.2", user_scope: "chat:write", redirect_uri: redirect, code_challenge: "c", code_challenge_method: "S256", state });
          scene.started.add(state);
          return Response.json({ authorizeUrl: `https://slack.com/oauth/v2/authorize?${query}`, state, expiresAt: 600 });
        }
        if (!get && path.join("/") === "oauth/complete") {
          if (!scene.started.delete(String(body.state)) || body.code === "") return refused(409, "SLACK_SIGN_IN_FAILED");
          scene.accounts = [...scene.accounts.filter((one) => one.accountId !== scene.joins.accountId), scene.joins];
          return Response.json(scene.joins);
        }
        if (get && path[0] === "drafts") return Response.json({ drafts: scene.drafts });
        if (!get && path[0] === "drafts") {
          const draft = scene.drafts.find((one) => one.id === path[1]);
          if (draft === undefined) return refused(404, "SlackDraftRefused");
          if (path[2] === "approve") {
            scene.approveCalls += 1;
            const held = scene.holdApprove;
            if (held !== undefined) {
              delete scene.holdApprove;
              await held;
            }
          }
          const approvePhase = scene.approvePhase ?? "sent";
          const next: SlackDraftView = path[2] === "revise" ? { ...draft, text: String(body.text), revision: draft.revision + 1 }
            : path[2] === "approve" ? (body.revision === draft.revision ? { ...draft, phase: approvePhase, ...(approvePhase === "sent" ? { ts: "1700000999.000100" } : {}) } : draft)
            : { ...draft, phase: "declined" };
          if (path[2] === "approve" && next.phase === "sent") scene.posted.push({ channel: draft.channel, text: draft.text });
          scene.drafts = scene.drafts.map((one) => one.id === draft.id ? next : one);
          return path[2] === "approve" && next === draft ? refused(409, "SlackDraftRefused") : Response.json(next);
        }
        if (path[0] === "front") {
          if (body.accountId === undefined && body.channel === undefined) await scene.holdFrontReset?.();
          return Response.json(done);
        }
        if (path[0] === "activity") {
          const after = Number(url.searchParams.get("after") ?? "0");
          const held = scene.holdActivity;
          if (held !== undefined) {
            delete scene.holdActivity;
            await held;
          }
          return Response.json({ events: scene.events.filter((event) => event.sequence > after), sequence: scene.sequence });
        }
        const owner = account(path[1] ?? "");
        if (path[0] !== "accounts" || owner === undefined) return refused(404, "SlackNoAccount");
        const rest = path.slice(2).join("/");
        const conversations = scene.conversations.get(owner.accountId) ?? [];
        if (!get && rest === "sign-out") {
          scene.accounts = scene.accounts.filter((one) => one.accountId !== owner.accountId);
          scene.revoked.push(owner.accountId);
          return Response.json({ ok: true, revoked: true });
        }
        if (get && rest === "conversations") {
          const held = scene.holdConversations?.get(owner.accountId);
          if (held !== undefined) {
            scene.holdConversations?.delete(owner.accountId);
            await held;
          }
          const section = url.searchParams.get("section") ?? "all";
          const query = (url.searchParams.get("query") ?? "").toLowerCase();
          const listed = conversations.filter((one) => (section === "unread" ? one.unread > 0 : section === "mentions" ? one.mentions > 0 || one.threadReplies > 0
            : section === "channels" ? one.kind === "channel" || one.kind === "private" : section === "direct" ? one.kind === "direct" || one.kind === "group" : true)
            && one.title.toLowerCase().includes(query));
          const { rows, ...next } = slackPage(url, listed);
          return Response.json({ conversations: rows, ...next });
        }
        if (path[2] === "conversations") {
          const channel = path[3] ?? "";
          const found = conversations.find((one) => one.id === channel);
          const messages = scene.messages.get(key(owner.accountId, channel)) ?? [];
          if (found === undefined) return refused(404, "SlackRefused");
          if (path[4] === "history") {
            const held = scene.holdHistory;
            if (held !== undefined) {
              delete scene.holdHistory;
              await held;
            }
            const { rows, ...next } = slackPage(url, messages.filter((one) => one.threadTs === undefined || one.threadTs === one.ts));
            return Response.json({ messages: rows, ...next });
          }
          if (path[4] === "info") return Response.json(found);
          if (path[4] === "replies") {
            const { rows, ...next } = slackPage(url, messages.filter((one) => one.threadTs === url.searchParams.get("thread")).reverse());
            return Response.json({ messages: rows, ...next });
          }
          if (path[4] === "mark") {
            scene.marked.push(`${channel}@${String(body.ts)}`);
            if (scene.refusesMarks) return refused(422, "not_in_channel");
            scene.conversations.set(owner.accountId, conversations.map((one) => one.id === channel ? { ...one, unread: 0, mentions: 0, lastRead: String(body.ts) } : one));
            return Response.json(done);
          }
          if (path[4] === "mute") {
            scene.conversations.set(owner.accountId, conversations.map((one) => one.id === channel ? { ...one, muted: body.muted === true } : one));
            return Response.json(done);
          }
        }
        if (get && rest === "users") {
          const query = (url.searchParams.get("query") ?? "").toLowerCase();
          const held = scene.holdUsers?.get(query);
          if (held !== undefined) {
            scene.holdUsers?.delete(query);
            await held;
          }
          scene.userLookups.push(query);
          return Response.json({ users: (scene.users.get(owner.accountId) ?? []).filter((one) => one.id.toLowerCase() === query || `${one.name} ${one.realName}`.toLowerCase().includes(query)) });
        }
        if (!get && rest === "direct") {
          const person = (scene.users.get(owner.accountId) ?? []).find((one) => one.id === body.user);
          if (person === undefined) return refused(404, "SlackRefused");
          const channel = `D-${person.id}`;
          if (!conversations.some((one) => one.id === channel)) {
            scene.conversations.set(owner.accountId, [...conversations, { id: channel, kind: "direct", name: person.name, title: person.realName, latestTs: "", lastRead: "", counted: true, unread: 0, unreadAtLeast: false, mentions: 0, threadReplies: 0, muted: false }]);
          }
          return Response.json({ channel });
        }
        if (!get && path[2] === "channels" && path[4] === "files" && path.length === 5) {
          if (scene.failUpload !== undefined) {
            const msg = scene.failUpload.message ?? scene.failUpload.code;
            return Response.json(
              { error: msg, code: scene.failUpload.code, message: msg },
              { status: scene.failUpload.status },
            );
          }
          const channelId = path[3] ?? "";
          const fileName = typeof body.fileName === "string" ? body.fileName : "";
          const mimeType = typeof body.mimeType === "string" ? body.mimeType : "";
          const base64 = typeof body.base64 === "string" ? body.base64 : "";
          const comment = typeof body.comment === "string" ? body.comment : typeof body.initialComment === "string" ? body.initialComment : undefined;
          const threadTs = typeof body.threadTs === "string" ? body.threadTs : undefined;
          if (!fileName || !mimeType || !base64) return refused(400, "SLACK_BAD_REQUEST");
          const size = Math.floor((base64.replace(/=+$/u, "").length * 3) / 4);
          if (size <= 0 || size > 4 * 1024 * 1024) return refused(413, "SLACK_FILE_TOO_LARGE");
          const ts = `1700002${String(scene.uploadedFiles.length).padStart(3, "0")}.000100`;
          const fileId = `F${scene.uploadedFiles.length + 1}`;
          scene.uploadedFiles.push({
            accountId: owner.accountId,
            channelId,
            fileName,
            mimeType,
            base64,
            ...(comment === undefined ? {} : { comment }),
            ...(threadTs === undefined ? {} : { threadTs }),
          });
          const text = comment ? `${comment} (${fileName})` : fileName;
          const uploadedMessage: SlackMessageView = {
            ts,
            user: owner.userId,
            userName: owner.userName,
            text,
            replyCount: 0,
            reactions: [],
            edited: false,
            own: true,
            ...(threadTs === undefined ? {} : { threadTs }),
          };
          const shown = scene.messages.get(key(owner.accountId, channelId)) ?? [];
          scene.messages.set(key(owner.accountId, channelId), [
            uploadedMessage,
            ...shown.map((one) => one.ts === threadTs ? { ...one, replyCount: one.replyCount + 1, latestReply: ts } : one),
          ]);
          return Response.json({ ok: true, fileId, fileName, mimeType, size, channelId, ...(threadTs === undefined ? {} : { threadTs }), ts });
        }
        if (!get && rest === "messages") {
          const held = scene.holdPost;
          delete scene.holdPost;
          await held;
          if (scene.refusesPosts) return Response.json({ kind: "not_sent", reason: "restricted_action" });
          const sent = body as unknown as SlackSendRequest;
          const ts = `1700001${String(scene.posted.length).padStart(3, "0")}.000100`;
          scene.posted.push(sent);
          const message: SlackMessageView = { ts, user: owner.userId, userName: owner.userName, text: sent.text, replyCount: 0, reactions: [], edited: false, own: true, ...(sent.threadTs === undefined ? {} : { threadTs: sent.threadTs }) };
          const shown = scene.messages.get(key(owner.accountId, sent.channel)) ?? [];
          scene.messages.set(key(owner.accountId, sent.channel), [message, ...shown.map((one) => one.ts === sent.threadTs ? { ...one, replyCount: one.replyCount + 1, latestReply: ts } : one)]);
          return Response.json({ kind: "sent", ts });
        }
        if (!get && (rest === "messages/edit" || rest === "messages/delete" || rest === "reactions")) {
          if (scene.refusesPosts) return refused(422, "restricted_action");
          if (rest === "reactions" && /\p{Extended_Pictographic}/u.test(String(body.name))) return refused(422, "invalid_name");
          const channel = String(body.channel);
          const shown = scene.messages.get(key(owner.accountId, channel)) ?? [];
          scene.messages.set(key(owner.accountId, channel), rest === "messages/delete" ? shown.filter((one) => one.ts !== body.ts) : shown.map((one) => one.ts !== body.ts ? one
            : rest === "messages/edit" ? { ...one, text: String(body.text), edited: true }
            : { ...one, reactions: body.add === true ? [...one.reactions.filter((r) => r.name !== body.name), { name: String(body.name), count: 1, mine: true }] : one.reactions.filter((r) => r.name !== body.name) }));
          return Response.json(done);
        }
        if (get && rest === "commands") {
          return Response.json({ commands: scene.commands });
        }
        if (!get && rest === "commands") {
          const channel = typeof body.channel === "string" ? body.channel : "";
          const rawCmd = typeof body.command === "string" ? body.command.trim().replace(/^\/+/u, "").toLowerCase() : "";
          const text = typeof body.text === "string" ? body.text.trim() : "";
          const threadTs = typeof body.threadTs === "string" ? body.threadTs : undefined;
          const target = conversations.find((one) => one.id === channel);
          if (target === undefined) return refused(404, "SLACK_NO_CONVERSATION");
          const allowed = scene.commands.some((entry) => entry.name === rawCmd);
          if (!allowed) return Response.json({ error: { code: "SLACK_UNKNOWN_COMMAND", message: `Unknown command /${rawCmd}.` } }, { status: 400 });
          if ((rawCmd === "me" || rawCmd === "shrug" || rawCmd === "topic") && text === "") {
            return Response.json({ error: { code: "SlackBadRequest", message: "Unsupported Slack slash command or missing required arguments." } }, { status: 400 });
          }
          if (rawCmd === "me" && threadTs !== undefined) {
            return Response.json({ error: { code: "SlackBadRequest", message: "Slack /me messages cannot be posted inside a thread." } }, { status: 400 });
          }
          scene.ranCommands.push({
            accountId: owner.accountId,
            channel,
            command: rawCmd,
            ...(text === "" ? {} : { text }),
            ...(threadTs === undefined ? {} : { threadTs }),
          });
          if (rawCmd === "me" || rawCmd === "shrug") {
            const ts = `1700003${String(scene.ranCommands.length).padStart(3, "0")}.000100`;
            const postedText = rawCmd === "shrug" ? `${text} \u00af\\_(\u30c4)_/\u00af` : text;
            const posted: SlackMessageView = {
              ts,
              user: owner.userId,
              userName: owner.userName,
              text: postedText,
              replyCount: 0,
              reactions: [],
              edited: false,
              own: true,
              ...(threadTs === undefined ? {} : { threadTs }),
            };
            const shown = scene.messages.get(key(owner.accountId, channel)) ?? [];
            scene.messages.set(key(owner.accountId, channel), [posted, ...shown]);
            return Response.json({ ok: true, kind: "posted", message: `Ran /${rawCmd}.`, ts });
          }
          if (rawCmd === "topic") {
            scene.conversations.set(owner.accountId, conversations.map((one) => one.id === channel ? { ...one, topic: text } : one));
            return Response.json({ ok: true, kind: "updated", message: "Updated channel topic." });
          }
          if (rawCmd === "mute" || rawCmd === "unmute") {
            const muted = rawCmd === "mute";
            scene.conversations.set(owner.accountId, conversations.map((one) => one.id === channel ? { ...one, muted } : one));
            return Response.json({ ok: true, kind: "muted", message: muted ? "Muted conversation." : "Unmuted conversation." });
          }
          scene.conversations.set(owner.accountId, conversations.filter((one) => one.id !== channel));
          return Response.json({ ok: true, kind: "left", message: "Left channel." });
        }
        if (get && rest === "search") {
          const query = (url.searchParams.get("query") ?? "").toLowerCase();
          scene.searched.push(query);
          const matches = conversations.flatMap((conversation) => (scene.messages.get(key(owner.accountId, conversation.id)) ?? [])
            .filter((one) => one.text.toLowerCase().includes(query))
            .map((one) => ({ channel: conversation.id, channelName: conversation.name, ts: one.ts, user: one.user, userName: one.userName, text: one.text, permalink: "" })));
          return Response.json({ matches, total: matches.length });
        }
        return refused(404, "no such Slack route");
      })();
    },
  ];
}

/** The owner's Telegram as the agent's routes hold it: the sign-in, the chats, their messages and the agent's proposal. */
export interface TelegramScene {
  /** Whether the agent carries eliza's Telegram module and so answers its routes. */
  served: boolean;
  unreachable?: boolean;
  configured: boolean;
  status: Status;
  qrReply?: Promise<Status>;
  /** The code Telegram sends, and the two-step password where the account has one. */
  readonly code: string;
  password: string | undefined;
  me: Person;
  meAbout?: string;
  chats: TelegramChat[];
  chatsPageSize?: number;
  historyPageSize?: number;
  readonly photos: Map<string, TelegramChatPhoto | Promise<TelegramChatPhoto | undefined>>;
  readonly photoReads: string[];
  readonly media: Map<string, TelegramMediaData | Promise<TelegramMediaData | undefined>>;
  readonly mediaReads: string[];
  mediaResponder?: (key: string, attempt: number) => Promise<Response | undefined> | Response | undefined;
  readonly profiles: Map<string, TelegramPeerProfile>;
  readonly profileReads: string[];
  readonly meProfileUpdates: UpdateMeProfileInput[];
  readonly forwarded: Array<{ readonly fromChat: string; readonly toChat: string; readonly messages: readonly number[]; readonly dropAuthor: boolean }>;
  readonly pins: Array<{ readonly chat: string; readonly message: number; readonly unpin: boolean }>;
  readonly sentMedia: Array<{ readonly chat: string; readonly kind: string; readonly mime: string; readonly fileName?: string; readonly caption?: string; readonly replyTo?: number; readonly duration?: number; readonly base64: string }>;
  readonly botCommands: Map<string, readonly TelegramBotCommand[]>;
  readonly botCommandReads: string[];
  readonly botCallbacks: Array<{ readonly chat: string; readonly message: number; readonly data: string }>;
  botCallbackResponder?: (input: BotCallbackInput) => Promise<TelegramBotCallbackAnswer | Response> | TelegramBotCallbackAnswer | Response;
  readonly webAppRequests: Array<RequestWebAppInput>;
  webAppResponder?: (input: RequestWebAppInput) => Promise<TelegramWebApp | Response> | TelegramWebApp | Response;
  /** Each chat's messages, newest first. */
  readonly messages: Map<string, TelegramMessage[]>;
  readonly people: Person[];
  proposal: Proposal | undefined;
  readonly sent: Array<{ readonly chat: string; readonly text: string; readonly key: string }>;
  readonly read: string[];
  /** The chats the phone reported as in front, in order; none is the empty text. */
  readonly fronts: string[];
  /** What the chats and the messages were searched for, in order. */
  readonly searched: string[];
  chatSearch?: (chat: string, query: string) => Promise<void>;
}

const auth = (stage: Status["auth"]["stage"], credentialRev = 0): Status["auth"] => ({
  stage, work: "Idle", ticket: 0, account: stage === "Authenticated" ? 1 : 0, credentialRev, floodUntil: 0, resendAt: 0, qrExpiresAt: 0, clock: 0, trouble: "Fine",
});

export function telegramScene(): TelegramScene {
  return {
    served: true, configured: true, status: { configured: true, auth: auth("SignedOut"), now: 1 }, code: "12345", password: undefined,
    me: { id: 7, firstName: "Owner" }, chats: [], photos: new Map(), photoReads: [], media: new Map(), mediaReads: [],
    profiles: new Map(), profileReads: [], meProfileUpdates: [], forwarded: [], pins: [], sentMedia: [],
    botCommands: new Map(), botCommandReads: [], botCallbacks: [], webAppRequests: [],
    messages: new Map(), people: [], proposal: undefined, sent: [], read: [], fronts: [], searched: [],
  };
}

export function signInTelegram(scene: TelegramScene) {
  scene.status = { ...scene.status, auth: auth("Authenticated", 1), user: scene.me };
}

/** The agent's Telegram account routes over `scene` (eliza's `plugin-telegram`, `account/routes.vibe`), at the clock `now`. */
export function telegramRoutes(scene: TelegramScene, now: () => number): Route[] {
  const at = (stage: Status["auth"]["stage"], patch: Partial<Status> = {}): Status => {
    const signedIn = stage === "Authenticated";
    scene.status = {
      configured: scene.configured, now: now(),
      auth: { ...auth(stage, signedIn ? Math.max(1, scene.status.auth.credentialRev) : scene.status.auth.credentialRev) },
      ...(signedIn ? { user: scene.me } : {}), ...patch,
    };
    return scene.status;
  };
  const page = (chats: readonly TelegramChat[]) => ({
    chats, folders: [], cursor: "", found: chats.length, unread: scene.chats.reduce((sum, one) => sum + one.unread, 0), mentions: scene.chats.reduce((sum, one) => sum + one.mentions, 0), now: now(),
  });
  const changed = (message: TelegramMessage | undefined) => message === undefined ? Response.json({ outcome: "not-delivered", reason: "TELEGRAM_NOT_FOUND" }) : Response.json({ outcome: "delivered", message });
  return [
    (request, url) => {
      if (!url.pathname.startsWith("/api/telegram/account/")) return undefined;
      if (scene.unreachable) return Promise.reject(new TypeError("agent unreachable"));
      if (!scene.served) return Promise.resolve(Response.json({ error: { code: "NOT_FOUND", message: "No such route" } }, { status: 404 }));
      const path = url.pathname.slice("/api/telegram/account/".length);
      return (async () => {
        const body = request.method === "GET" ? {} : await readJsonBody(request);
        const signedIn = scene.status.auth.stage === "Authenticated";
        switch (path) {
          case "status": return Response.json({ ...scene.status, configured: scene.configured, now: now() });
          case "sign-in/phone": return Response.json(at("CodePending", { code: { delivery: "app", length: scene.code.length, phone: String(body.phone) } }));
          case "sign-in/resend": return Response.json(at("CodePending"));
          case "sign-in/code": return Response.json(body.code !== scene.code ? { ...at("CodePending"), auth: { ...scene.status.auth, trouble: "WrongCode" } }
            : scene.password === undefined ? at("Authenticated") : at("TwoFactorRequired", { passwordHint: "pet" }));
          case "sign-in/password": return Response.json(body.password === scene.password ? at("Authenticated") : { ...at("TwoFactorRequired"), auth: { ...scene.status.auth, trouble: "WrongPassword" } });
          case "sign-in/qr": {
            const reply = scene.qrReply;
            const pending = auth("QrPending", scene.status.auth.credentialRev);
            if (reply === undefined) return Response.json(at("QrPending", { auth: { ...pending, qrExpiresAt: now() + 30_000 }, qrUrl: "tg://login?token=fake" }));
            at("QrPending", { auth: { ...pending, work: "PollingQr" } });
            scene.status = await reply;
            return Response.json(scene.status);
          }
          case "sign-in/back": return Response.json(at("PhoneEntry"));
          case "sign-out": return Response.json(at("SignedOut"));
        }
        if (!signedIn) return Response.json({ error: { code: "TELEGRAM_SIGNED_OUT", message: "Signed out" } }, { status: 401 });
        const chat = typeof body.chat === "string" ? body.chat : url.searchParams.get("chat") ?? "";
        const shown = scene.messages.get(chat) ?? [];
        switch (path) {
          case "photo": {
            const key = `${chat}@${url.searchParams.get("revision") ?? ""}`;
            scene.photoReads.push(key);
            const photo = await scene.photos.get(key);
            return Response.json(photo === undefined ? {} : { photo });
          }
          case "media": {
            const key = `${chat}:${url.searchParams.get("message") ?? ""}@${url.searchParams.get("id") ?? ""}`;
            scene.mediaReads.push(key);
            const attempt = scene.mediaReads.filter((seen) => seen === key).length;
            const custom = await scene.mediaResponder?.(key, attempt);
            if (custom !== undefined) return custom;
            const media = await scene.media.get(key);
            return Response.json(media === undefined ? {} : { media });
          }
          case "chats": {
            const filter = url.searchParams.get("filter") ?? "all";
            const query = (url.searchParams.get("query") ?? "").toLowerCase();
            const filtered = scene.chats.filter((one) => (filter === "unread" ? one.unread > 0 : filter === "archived" ? one.archived : !one.archived) && one.title.toLowerCase().includes(query));
            const size = scene.chatsPageSize;
            if (size === undefined || size <= 0) return Response.json(page(filtered));
            const rawOffset = Number(url.searchParams.get("cursor") ?? "0");
            const offset = Number.isInteger(rawOffset) && rawOffset >= 0 ? rawOffset : 0;
            const slice = filtered.slice(offset, offset + size);
            const nextCursor = offset + size < filtered.length ? String(offset + size) : "";
            return Response.json({ ...page(slice), cursor: nextCursor });
          }
          case "history": {
            const offset = Number(url.searchParams.get("cursor") ?? "0");
            const end = offset + (scene.historyPageSize ?? shown.length);
            return Response.json({ messages: shown.slice(offset, end), cursor: end < shown.length ? String(end) : "", unread: scene.chats.find((one) => one.chat === chat)?.unread ?? 0, readUpTo: 0 });
          }
          case "search": {
            const query = (url.searchParams.get("query") ?? "").toLowerCase();
            scene.searched.push(query);
            if (chat !== "") await scene.chatSearch?.(chat, query);
            const pool = chat === "" ? [...scene.messages.values()].flat() : shown;
            return Response.json({ messages: pool.filter((one) => one.text.toLowerCase().includes(query)), chats: scene.chats, cursor: "" });
          }
          case "resolve": {
            const name = (url.searchParams.get("name") ?? "").replace(/^@/, "");
            const person = scene.people.find((one) => one.username === name);
            return person === undefined ? Response.json({ error: { code: "TELEGRAM_NOT_FOUND", message: "No one" } }, { status: 404 }) : Response.json(person);
          }
          case "send": {
            const message: TelegramMessage = { id: 1000 + scene.sent.length, chat, date: Math.trunc(now() / 1000), text: String(body.text), out: true, mentioned: false, reactions: [], ...(body.replyTo === undefined ? {} : { replyTo: Number(body.replyTo) }) };
            scene.sent.push({ chat, text: message.text, key: String(body.key) });
            scene.messages.set(chat, [message, ...shown]);
            return changed(message);
          }
          case "send-media": {
            const kind = String(body.kind) as "photo" | "file" | "voice";
            const mime = String(body.mime);
            const fileName = typeof body.fileName === "string" ? body.fileName : undefined;
            const caption = typeof body.caption === "string" ? body.caption : "";
            const replyTo = typeof body.replyTo === "number" ? body.replyTo : undefined;
            const duration = typeof body.duration === "number" ? body.duration : undefined;
            const base64 = typeof body.base64 === "string" ? body.base64 : "";
            const id = 3000 + scene.sentMedia.length;
            const mediaId = String(9000 + scene.sentMedia.length);
            scene.sentMedia.push({
              chat, kind, mime, base64,
              ...(fileName === undefined ? {} : { fileName }),
              ...(caption === "" ? {} : { caption }),
              ...(replyTo === undefined ? {} : { replyTo }),
              ...(duration === undefined ? {} : { duration }),
            });
            const message: TelegramMessage = {
              id, chat, date: Math.trunc(now() / 1000), text: caption, out: true, mentioned: false, reactions: [],
              ...(replyTo === undefined ? {} : { replyTo }),
              media: {
                kind: kind === "photo" ? "photo" : "document",
                id: mediaId,
                mime,
                ...(fileName === undefined ? {} : { name: fileName }),
              },
            };
            scene.messages.set(chat, [message, ...shown]);
            scene.media.set(`${chat}:${id}@${mediaId}`, {
              mime: (kind === "photo" ? mime : (mime === "application/pdf" || mime === "text/plain" || mime === "text/csv" || mime === "application/json" ? mime : "text/plain")) as TelegramMediaData["mime"],
              base64,
              ...(fileName === undefined ? {} : { name: fileName }),
            });
            return changed(message);
          }
          case "forward": {
            const fromChat = typeof body.fromChat === "string" ? body.fromChat : "";
            const toChat = typeof body.toChat === "string" ? body.toChat : "";
            const ids = (body.messages as number[] | undefined) ?? [];
            const dropAuthor = body.dropAuthor === true;
            const target = scene.chats.find((one) => one.chat === toChat);
            if (target !== undefined && !target.canPost) {
              return Response.json({ outcome: "not-delivered", messages: [], reason: "TELEGRAM_READ_ONLY_CHAT" });
            }
            const sourceMessages = scene.messages.get(fromChat) ?? [];
            const copied = ids.map((sourceId, index): TelegramMessage => {
              const original = sourceMessages.find((one) => one.id === sourceId);
              return {
                id: 4000 + scene.forwarded.length * 10 + index,
                chat: toChat,
                date: Math.trunc(now() / 1000),
                text: original?.text ?? "",
                out: true,
                mentioned: false,
                reactions: [],
                ...(original?.media === undefined ? {} : { media: original.media }),
              };
            });
            scene.forwarded.push({ fromChat, toChat, messages: ids, dropAuthor });
            scene.messages.set(toChat, [...copied, ...(scene.messages.get(toChat) ?? [])]);
            return Response.json({ outcome: "delivered", messages: copied });
          }
          case "pin": {
            const messageId = Number(body.message ?? 0);
            const unpin = body.unpin === true;
            scene.pins.push({ chat, message: messageId, unpin });
            return Response.json({ outcome: "delivered", chat, message: messageId, pinned: !unpin });
          }
          case "bot-callback": {
            const messageId = Number(body.message ?? 0);
            const data = typeof body.data === "string" ? body.data : "";
            if (chat === "" || !Number.isInteger(messageId) || messageId <= 0 || data === "") {
              return Response.json({ error: { code: "TELEGRAM_INVALID_REQUEST", message: "Invalid bot callback" } }, { status: 400 });
            }
            const input: BotCallbackInput = { chat, message: messageId, data };
            scene.botCallbacks.push(input);
            if (scene.botCallbackResponder !== undefined) {
              const replied = await scene.botCallbackResponder(input);
              return replied instanceof Response ? replied : Response.json(replied);
            }
            return Response.json({ alert: false } satisfies TelegramBotCallbackAnswer);
          }
          case "bot-commands": {
            if (chat === "") {
              return Response.json({ error: { code: "TELEGRAM_INVALID_REQUEST", message: "Invalid chat" } }, { status: 400 });
            }
            scene.botCommandReads.push(chat);
            return Response.json({ commands: [...(scene.botCommands.get(chat) ?? [])] });
          }
          case "web-app": {
            const bot = typeof body.bot === "string" ? body.bot : (chat.startsWith("user:") ? chat : undefined);
            const requestedUrl = typeof body.url === "string" ? body.url : undefined;
            const simple = body.simple === true;
            if (chat === "" || bot === undefined || !bot.startsWith("user:")) {
              return Response.json({ error: { code: "TELEGRAM_INVALID_REQUEST", message: "Invalid web app bot" } }, { status: 400 });
            }
            if (requestedUrl !== undefined && !isHttpsUrl(requestedUrl)) {
              return Response.json({ error: { code: "TELEGRAM_INVALID_REQUEST", message: "Mini App URL must use https" } }, { status: 400 });
            }
            if (simple && requestedUrl === undefined) {
              return Response.json({ error: { code: "TELEGRAM_INVALID_REQUEST", message: "Simple Mini App requires an https URL" } }, { status: 400 });
            }
            const input: RequestWebAppInput = {
              chat,
              ...(typeof body.bot === "string" ? { bot: body.bot } : {}),
              ...(requestedUrl === undefined ? {} : { url: requestedUrl }),
              ...(simple ? { simple: true } : {}),
            };
            scene.webAppRequests.push(input);
            if (scene.webAppResponder !== undefined) {
              const replied = await scene.webAppResponder(input);
              return replied instanceof Response ? replied : Response.json(replied);
            }
            return Response.json({ url: requestedUrl ?? "https://mini.example.test/launch" } satisfies TelegramWebApp);
          }
          case "profile": {
            const offset = Number(url.searchParams.get("offset") ?? "0");
            const limit = Number(url.searchParams.get("limit") ?? "50");
            scene.profileReads.push(`${chat}@${offset}:${limit}`);
            const preset = scene.profiles.get(chat);
            if (preset !== undefined) {
              const allMembers = preset.members;
              if (allMembers === undefined) return Response.json(preset);
              const slice = allMembers.slice(offset, offset + limit);
              const nextOffset = offset + slice.length < allMembers.length ? offset + slice.length : undefined;
              return Response.json({
                ...preset,
                members: slice,
                membersOffset: offset,
                ...(nextOffset === undefined ? {} : { nextMembersOffset: nextOffset }),
              });
            }
            if (chat === `user:${scene.me.id}`) {
              const title = [scene.me.firstName, scene.me.lastName].filter(Boolean).join(" ").trim() || "Owner";
              return Response.json({
                chat, kind: "DirectMessage", title,
                firstName: scene.me.firstName,
                ...(scene.me.lastName === undefined ? {} : { lastName: scene.me.lastName }),
                ...(scene.me.username === undefined ? {} : { username: scene.me.username }),
                ...(scene.me.photoVersion === undefined ? {} : { photoVersion: scene.me.photoVersion }),
                ...(scene.meAbout === undefined ? {} : { about: scene.meAbout }),
              } satisfies TelegramPeerProfile);
            }
            const listedChat = scene.chats.find((one) => one.chat === chat);
            return Response.json({
              chat,
              kind: listedChat?.kind ?? "DirectMessage",
              title: listedChat?.title ?? chat,
              ...(listedChat?.username === undefined ? {} : { username: listedChat.username }),
              ...(listedChat?.photoVersion === undefined ? {} : { photoVersion: listedChat.photoVersion }),
            } satisfies TelegramPeerProfile);
          }
          case "me/profile": {
            const update = body as unknown as UpdateMeProfileInput;
            scene.meProfileUpdates.push(update);
            const nextPhotoVersion = update.clearPhoto === true
              ? undefined
              : update.photo !== undefined
                ? String(700 + scene.meProfileUpdates.length)
                : scene.me.photoVersion;
            scene.me = {
              id: scene.me.id,
              firstName: update.firstName ?? scene.me.firstName,
              ...(update.lastName !== undefined ? (update.lastName === "" ? {} : { lastName: update.lastName }) : scene.me.lastName === undefined ? {} : { lastName: scene.me.lastName }),
              ...(scene.me.username === undefined ? {} : { username: scene.me.username }),
              ...(scene.me.phone === undefined ? {} : { phone: scene.me.phone }),
              ...(nextPhotoVersion === undefined ? {} : { photoVersion: nextPhotoVersion }),
            };
            if (update.about !== undefined) scene.meAbout = update.about;
            if (update.photo !== undefined && nextPhotoVersion !== undefined) {
              scene.photos.set(`user:${scene.me.id}@${nextPhotoVersion}`, { mime: "image/jpeg", base64: update.photo.base64 });
            }
            scene.status = { ...scene.status, user: scene.me };
            return Response.json({
              user: scene.me,
              ...(scene.meAbout === undefined ? {} : { about: scene.meAbout }),
            });
          }
          case "edit": case "react": {
            if (path === "react" && body.emoji !== "" && !telegramReactions.has(String(body.emoji))) return Response.json({ outcome: "not-delivered", reason: "REACTION_INVALID" });
            const found = shown.find((one) => one.id === body.message);
            const next = found === undefined ? undefined : path === "edit" ? { ...found, text: String(body.text), editDate: 1 } : { ...found, reactions: body.emoji === "" ? [] : [{ emoji: String(body.emoji), count: 1, chosen: true }] };
            if (next !== undefined) scene.messages.set(chat, shown.map((one) => one.id === next.id ? next : one));
            return changed(next);
          }
          case "delete": {
            const ids = (body.messages as number[] | undefined) ?? [];
            scene.messages.set(chat, shown.filter((one) => !ids.includes(one.id)));
            return Response.json({ outcome: "delivered" });
          }
          case "read":
            scene.read.push(`${chat}@${String(body.upTo)}`);
            scene.chats = scene.chats.map((one) => one.chat === chat ? { ...one, unread: 0, mentions: 0 } : one);
            return Response.json({ chat, unread: 0, readUpTo: Number(body.upTo) });
          case "mute": {
            const muteUntil = body.muted === true ? 2_147_483_647 : 0;
            scene.chats = scene.chats.map((one) => one.chat === chat ? { ...one, muteUntil } : one);
            return Response.json({ outcome: "delivered", chat, muteUntil });
          }
          case "front":
            scene.fronts.push(chat);
            return Response.json({ chat });
          case "proposals": return Response.json(scene.proposal === undefined ? {} : { pending: scene.proposal });
          case "proposals/approve": case "proposals/decline": {
            const proposal = scene.proposal;
            if (proposal === undefined || proposal.id !== body.id) return Response.json({ error: { code: "TELEGRAM_STALE", message: "Stale" } }, { status: 409 });
            scene.proposal = undefined;
            if (path === "proposals/decline") return Response.json({ id: proposal.id, told: "NotDelivered" });
            const message: TelegramMessage = { id: 2000 + scene.sent.length, chat: proposal.chat, date: Math.trunc(now() / 1000), text: proposal.text, out: true, mentioned: false, reactions: [] };
            scene.sent.push({ chat: proposal.chat, text: proposal.text, key: `proposal:${proposal.id}:${proposal.revision}` });
            scene.messages.set(proposal.chat, [message, ...(scene.messages.get(proposal.chat) ?? [])]);
            return Response.json({ id: proposal.id, told: "Delivered" });
          }
        }
        return Response.json({ error: { code: "TELEGRAM_NO_ROUTE", message: path } }, { status: 404 });
      })();
    },
  ];
}
