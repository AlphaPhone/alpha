// spec/agent/index.md, "Story: Run Alpha's agent on the phone"
import type { AgentPlugin } from "@elizaos/agent-host";
import {
  SIGNAL_LIST_CHATS_ACTION,
  SIGNAL_PROVIDER_NAME,
  SIGNAL_READ_MESSAGES_ACTION,
  SIGNAL_SEARCH_MESSAGES_ACTION,
  SIGNAL_SEND_MESSAGE_ACTION,
  signalActions,
  signalProvider,
} from "./actions.ts";
import { AndroidLoopbackSignalBackend, type AndroidLoopbackSignalConfig } from "./android-loopback.ts";
import { SignalCoordinator, type SignalCoordinatorOptions, selectSignalBackend } from "./coordinator.ts";
import {
  LibsignalNodeBackend,
  type LibsignalModule,
  type LibsignalNodeBackendOptions,
  SignalEncryptedStore,
} from "./libsignal-node.ts";
import { SIGNAL_ACCOUNT_ROUTE_ROOT, signalRoutes } from "./routes.ts";
import {
  SIGNAL_DEFAULT_DEVICE_NAME,
  SIGNAL_MAX_ATTACHMENTS_PER_MESSAGE,
  SIGNAL_MAX_MEDIA_BODY_BYTES,
  SIGNAL_MAX_MESSAGE_MEDIA_RAW_BYTES,
  SIGNAL_MAX_MESSAGE_CHARS,
  SIGNAL_MAX_READ_LIMIT,
  type SignalAttachment,
  type SignalAttachmentData,
  type SignalBackend,
  type SignalChat,
  type SignalDisconnectResult,
  SignalError,
  type SignalLinkStartResult,
  type SignalMessage,
  type SignalOutboundAttachment,
  type SignalProposalDecision,
  type SignalSearchResult,
  type SignalSendProposal,
  type SignalSendResult,
  type SignalStatus,
} from "./types.ts";
import {
  type DecodedProvisionEnvelope,
  type DecodedProvisionMessage,
  type DecodedSignalContent,
  type DecodedSignalEnvelope,
  decodeProvisionEnvelope,
  decodeProvisionMessage,
  decodeSignalContent,
  decodeSignalEnvelope,
  encodeProvisionEnvelope,
  encodeProvisionMessage,
  encodeSignalEnvelope,
  encodeSignalTextContent,
  padSignalPlaintext,
  unpadSignalPlaintext,
} from "./wire.ts";

/** Plugin identifier for the first-party Alpha Signal resident agent plugin. */
export const SIGNAL_PLUGIN_NAME = "alpha-signal";

/** Build the first-party Signal AgentPlugin with routes, provider, and approval-gated actions. */
export function createSignalPlugin(options: SignalCoordinatorOptions = {}): {
  readonly plugin: AgentPlugin;
  readonly coordinator: SignalCoordinator;
} {
  const coordinator = new SignalCoordinator(options);
  const plugin: AgentPlugin = {
    name: SIGNAL_PLUGIN_NAME,
    description: "Alpha first-party Signal account routes, provider, and approval-gated read/search/propose-send actions over libsignal 0.109.1.",
    init: (_config, runtime) => {
      const contexts = (runtime as { contexts?: { tryRegister?: (ctx: unknown) => void } } | undefined)?.contexts;
      contexts?.tryRegister?.({
        id: "signal",
        label: "Signal",
        description: "The owner's own linked Signal account: end-to-end encrypted chats, messages, and owner-approved sends.",
        descriptionCompressed: "The owner's Signal.",
        sensitivity: "personal",
        cacheScope: "agent",
      });
      return Promise.resolve();
    },
    actions: [...signalActions(coordinator)],
    providers: [signalProvider(coordinator)],
    routes: [...signalRoutes(coordinator)],
  };
  return { plugin, coordinator };
}

export {
  AndroidLoopbackSignalBackend,
  LibsignalNodeBackend,
  SIGNAL_ACCOUNT_ROUTE_ROOT,
  SIGNAL_DEFAULT_DEVICE_NAME,
  SIGNAL_LIST_CHATS_ACTION,
  SIGNAL_MAX_ATTACHMENTS_PER_MESSAGE,
  SIGNAL_MAX_MEDIA_BODY_BYTES,
  SIGNAL_MAX_MESSAGE_MEDIA_RAW_BYTES,
  SIGNAL_MAX_MESSAGE_CHARS,
  SIGNAL_MAX_READ_LIMIT,
  SIGNAL_PROVIDER_NAME,
  SIGNAL_READ_MESSAGES_ACTION,
  SIGNAL_SEARCH_MESSAGES_ACTION,
  SIGNAL_SEND_MESSAGE_ACTION,
  SignalCoordinator,
  SignalEncryptedStore,
  SignalError,
  decodeProvisionEnvelope,
  decodeProvisionMessage,
  decodeSignalContent,
  decodeSignalEnvelope,
  encodeProvisionEnvelope,
  encodeProvisionMessage,
  encodeSignalEnvelope,
  encodeSignalTextContent,
  padSignalPlaintext,
  selectSignalBackend,
  signalActions,
  signalProvider,
  signalRoutes,
  unpadSignalPlaintext,
};
export type {
  AndroidLoopbackSignalConfig,
  DecodedProvisionEnvelope,
  DecodedProvisionMessage,
  DecodedSignalContent,
  DecodedSignalEnvelope,
  LibsignalModule,
  LibsignalNodeBackendOptions,
  SignalAttachment,
  SignalAttachmentData,
  SignalBackend,
  SignalChat,
  SignalCoordinatorOptions,
  SignalDisconnectResult,
  SignalLinkStartResult,
  SignalMessage,
  SignalOutboundAttachment,
  SignalProposalDecision,
  SignalSearchResult,
  SignalSendProposal,
  SignalSendResult,
  SignalStatus,
};
