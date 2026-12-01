// spec/app/account/provider.md, "Story: See where my requests go"; spec/app/account/provider.md, "Story: Use my own key"; spec/app/account/provider.md, "Story: Choose Cloud or my key"
import { Banner, Button, Card, CardTitle, ConfirmDialog, Input, Label, ListGroup, ListRow, Progress, StatusDot } from "@repo/ui";
import { Cpu, HardDrive } from "lucide-react";
import { useState } from "react";
import { shows, type Offer, type Trouble } from "../../gen/app__account__provider.ts";
import { useMachine as useProvider } from "../../gen/app__account__provider.react.ts";
import {
  iosOnDeviceEngine,
  isIOS,
  loadIosAgentHostConfig,
  loadIosAgentOverview,
  testIosRemoteAgentHost,
  updateIosAgentHostConfig,
  type IosAgentOverview,
  type LocalLlmModel,
} from "../platform/index.vibe";
import { untimed } from "../runtime/index.vibe";
import {
  type AccountRuntime,
  type LocalLlmController,
  setAccountAiMode,
  useAccountShelf,
  useAccountTimed,
  useLocalLlmCatalog,
} from "./useAccount.ts";

const troubleText: Partial<Record<Trouble, string>> = {
  KeyRefused: "API key refused",
  KeyUnchecked: "Couldn’t verify key",
  CheckWithdrawn: "Key check cancelled",
  NotUsed: "Couldn’t save key",
  NotSelected: "Couldn’t switch provider",
  NotRemoved: "Couldn’t remove key",
  Interrupted: "Provider change interrupted",
  Unconfirmed: "Rechecking provider…",
};

function offerDescription(offer: Offer): string {
  const details = shows(offer);
  if (details.recipient === "AlphaCloud") return "Sends requests to Alpha Cloud.";
  if (details.recipient === "Cerebras") return "Sends requests directly to Cerebras with your key.";
  if (details.recipient === "VoiceProvider") return "Sends voice audio with your voice key.";
  return "No AI provider selected.";
}

function formatGigabytes(bytes: number): string {
  if (bytes <= 0) return "0 MB";
  const gb = bytes / (1024 * 1024 * 1024);
  if (gb >= 1) return `${gb.toFixed(2)} GB`;
  return `${Math.round(bytes / (1024 * 1024))} MB`;
}

function fitBadge(model: LocalLlmModel): { readonly status: "ok" | "warn" | "off"; readonly label: string } {
  if (model.active) return { status: "ok", label: "Active" };
  if (model.installPhase === "downloading") return { status: "warn", label: `${model.downloadProgress ?? 0}%` };
  if (model.installPhase === "verifying") return { status: "warn", label: "Verifying" };
  if (model.downloaded) return { status: "ok", label: "Ready" };
  if (model.fit === "insufficient") return { status: "off", label: "Needs more RAM" };
  if (model.fit === "tight") return { status: "warn", label: "Tight RAM" };
  return { status: "ok", label: "Fits" };
}

/** Curated on-device GGUF model catalog and download/activation controls. */
function LocalModelsSection({
  runtime,
  localLlm,
}: {
  readonly runtime: AccountRuntime;
  readonly localLlm: LocalLlmController;
}) {
  const { status: llmStatus, models } = localLlm.catalog;
  return (
    <>
      {localLlm.notice ? (
        <Banner
          variant={localLlm.meteredPromptModelId ? "warn" : "info"}
          action={(
            <div className="flex flex-wrap gap-2">
              {localLlm.meteredPromptModelId ? (
                <Button
                  size="sm"
                  variant="secondary"
                  onClick={() => {
                    const target = localLlm.meteredPromptModelId;
                    if (target) void localLlm.download(target, true);
                  }}
                >
                  Download on cellular
                </Button>
              ) : null}
              <Button size="sm" variant="ghost" onClick={localLlm.dismissNotice}>
                Dismiss
              </Button>
            </div>
          )}
        >
          {localLlm.notice}
        </Banner>
      ) : null}

      <ListGroup heading="On-device models">
        {llmStatus.totalRamMb > 0 ? (
          <div className="flex flex-wrap items-center justify-between gap-2 px-4 py-2 text-caption text-muted-foreground">
            <span className="flex items-center gap-1.5">
              <HardDrive aria-hidden className="size-3.5 shrink-0" />
              {(llmStatus.totalRamMb / 1024).toFixed(1)} GB RAM · {(llmStatus.freeDiskMb / 1024).toFixed(1)} GB free
            </span>
            {llmStatus.metered ? <StatusDot status="warn" label="Metered" showLabel /> : null}
          </div>
        ) : null}
        {models.map((model) => {
          const badge = fitBadge(model);
          const busy = localLlm.busyModelId === model.id;
          const downloading = model.installPhase === "downloading" || model.installPhase === "verifying";
          const detailParts = [
            formatGigabytes(model.sizeBytes),
            model.license,
            model.recommended ? "Recommended" : model.role === "embedding" ? "Embeddings" : undefined,
            model.fitReason,
          ].filter(Boolean);
          return (
            <div key={model.id} className="border-t border-border first:border-t-0">
              <ListRow
                title={model.name}
                detail={detailParts.join(" · ")}
                trailing={<StatusDot status={badge.status} label={badge.label} showLabel />}
              />
              {downloading ? (
                <div className="px-4 pb-2">
                  <Progress
                    aria-label={`Downloading ${model.name}`}
                    value={model.installPhase === "verifying" ? null : (model.downloadProgress ?? 0)}
                  />
                </div>
              ) : null}
              {model.lastError ? (
                <p className="px-4 pb-1 text-caption text-status-error">{model.lastError}</p>
              ) : null}
              <div className="flex flex-wrap gap-2 px-4 pb-3">
                {downloading ? (
                  <Button
                    size="sm"
                    variant="secondary"
                    disabled={busy}
                    onClick={() => { void localLlm.cancelDownload(model.id); }}
                  >
                    Cancel download
                  </Button>
                ) : !model.downloaded ? (
                  <Button
                    size="sm"
                    variant={model.recommended ? "primary" : "secondary"}
                    loading={busy}
                    disabled={busy || model.fit === "insufficient"}
                    onClick={() => { void localLlm.download(model.id, false); }}
                  >
                    {model.installPhase === "partial" || model.installPhase === "cancelled" ? "Resume download" : "Download"}
                  </Button>
                ) : (
                  <>
                    {!model.active && model.role === "chat" ? (
                      <Button
                        size="sm"
                        loading={busy}
                        disabled={busy}
                        onClick={() => {
                          void localLlm.activate(model.id).then((ok) => {
                            if (ok) void setAccountAiMode(runtime, "local", model.id);
                          });
                        }}
                      >
                        Activate
                      </Button>
                    ) : null}
                    {model.active ? (
                      <Button
                        size="sm"
                        variant="secondary"
                        loading={busy}
                        disabled={busy}
                        onClick={() => { void localLlm.unload(); }}
                      >
                        Unload
                      </Button>
                    ) : null}
                    <Button
                      size="sm"
                      variant="ghost"
                      disabled={busy}
                      onClick={() => { void localLlm.remove(model.id); }}
                    >
                      Delete
                    </Button>
                  </>
                )}
              </div>
            </div>
          );
        })}
      </ListGroup>
    </>
  );
}

/** Unified iOS ElizaOS Core runtime status, Apple FoundationModels model provider, and remote `apps/agent` pairing controls. */
function IOSOnDeviceIntelligenceSection() {
  const engine = iosOnDeviceEngine();
  const initialHost = loadIosAgentHostConfig();
  const [hostMode, setHostMode] = useState(initialHost.mode);
  const [remoteUrl, setRemoteUrl] = useState(initialHost.remoteUrl);
  const [remoteToken, setRemoteToken] = useState("");
  const [hasSavedToken, setHasSavedToken] = useState(initialHost.hasToken);
  const [overview, setOverview] = useState<IosAgentOverview | undefined>(undefined);
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState<{ readonly variant: "info" | "warn" | "destructive"; readonly text: string } | undefined>(undefined);

  const refreshDiagnostics = async () => {
    setBusy(true);
    try {
      const next = await loadIosAgentOverview();
      setOverview(next);
      setHostMode(next.host.mode);
      setRemoteUrl(next.host.remoteUrl);
      setHasSavedToken(next.host.hasToken);
    } finally {
      setBusy(false);
    }
  };

  const pairRemoteHost = async () => {
    const trimmedUrl = remoteUrl.trim().replace(/\/+$/, "");
    if (!trimmedUrl) {
      setNotice({ variant: "warn", text: "Enter your Alpha Agent URL (for example http://macbook.local:3000 or https://agent.example.com)." });
      return;
    }
    setBusy(true);
    setNotice(undefined);
    try {
      const check = await testIosRemoteAgentHost(trimmedUrl, remoteToken.trim() || undefined);
      if (!check.ok) {
        setNotice({ variant: "destructive", text: check.error ?? `Could not reach ${trimmedUrl} (HTTP ${check.status}).` });
        return;
      }
      const saved = await updateIosAgentHostConfig({
        mode: "remote",
        remoteUrl: trimmedUrl,
        ...(remoteToken.trim() ? { token: remoteToken.trim() } : {}),
      });
      setHostMode(saved.mode);
      setRemoteUrl(saved.remoteUrl);
      setHasSavedToken(saved.hasToken);
      setRemoteToken("");
      setNotice({ variant: "info", text: `Paired with live Alpha Agent (${check.latencyMs} ms). All apps now route to ${saved.remoteUrl}.` });
    } finally {
      setBusy(false);
    }
  };

  const switchToOnDeviceHost = async () => {
    setBusy(true);
    setNotice(undefined);
    try {
      const saved = await updateIosAgentHostConfig({ mode: "on-device", remoteUrl });
      setHostMode(saved.mode);
      setNotice({ variant: "info", text: "Switched back to On-Device ElizaOS Core with Apple FoundationModels." });
    } finally {
      setBusy(false);
    }
  };

  const pluginSummary = overview
    ? `${overview.plugins.length} plugins · ${overview.actions.length} actions · ${overview.providers.length} providers`
    : "alpha-views · alpha-notes · alpha-clock · alpha-reminders · alpha-photo-memory · alpha-safari-copilot";

  return (
    <div className="space-y-3">
      {notice ? <Banner variant={notice.variant}>{notice.text}</Banner> : null}

      <ListGroup heading="Unified ElizaOS Agent (iOS)">
        <ListRow
          title={hostMode === "remote" ? "Paired Alpha Agent (Remote)" : "ElizaOS Core Runtime (On-Device)"}
          detail={hostMode === "remote" ? remoteUrl : pluginSummary}
          trailing={<StatusDot status="ok" label={hostMode === "remote" ? "Paired" : "Active"} showLabel />}
        />
        <ListRow
          title={overview?.modelEngine ?? engine}
          detail="Registered as TEXT_SMALL & TEXT_LARGE inside @elizaos/core + Apple NLEmbedding"
          trailing={<StatusDot status="ok" label="Model Provider" showLabel />}
        />
        <ListRow
          title="Apple Vision Photo Graph & Safari Co-Pilot"
          detail="Native iOS SQLite FTS5 + NLEmbedding vectors + Safari Web Extension"
          trailing={<StatusDot status="ok" label="Active" showLabel />}
        />
        <div className="flex flex-wrap gap-2 px-4 py-2">
          <Button size="sm" variant="secondary" loading={busy} onClick={() => { void refreshDiagnostics(); }}>
            Inspect runtime
          </Button>
          {hostMode === "remote" ? (
            <Button size="sm" variant="ghost" disabled={busy} onClick={() => { void switchToOnDeviceHost(); }}>
              Use On-Device ElizaOS
            </Button>
          ) : null}
        </div>
      </ListGroup>

      <Card className="space-y-3 p-4">
        <div className="flex items-center justify-between gap-2">
          <CardTitle>Pair Full Alpha Agent (Mac / Server / Cloud)</CardTitle>
          <StatusDot status={hostMode === "remote" ? "ok" : "off"} label={hostMode === "remote" ? "Connected" : "Optional"} showLabel />
        </div>
        <p className="text-caption text-muted-foreground">
          Connect your iPhone to a running Node.js Alpha Agent for full AOSP parity (PGlite, Telegram, Slack, Workflows) while keeping Photo Graph, Safari Co-Pilot, and Voice native on-device.
        </p>
        <div className="space-y-2">
          <Label htmlFor="ios-remote-agent-url">Agent URL</Label>
          <Input
            id="ios-remote-agent-url"
            placeholder="http://macbook.local:3000 or https://agent.example.com"
            value={remoteUrl}
            onChange={(event) => setRemoteUrl(event.target.value)}
          />
          <Label htmlFor="ios-remote-agent-token">
            {hasSavedToken ? "Access token (saved in iOS native storage — leave blank to keep)" : "Access token (optional)"}
          </Label>
          <Input
            id="ios-remote-agent-token"
            type="password"
            placeholder="Bearer token"
            value={remoteToken}
            onChange={(event) => setRemoteToken(event.target.value)}
          />
        </div>
        <div className="flex flex-wrap gap-2">
          <Button size="sm" loading={busy} disabled={busy || remoteUrl.trim() === ""} onClick={() => { void pairRemoteHost(); }}>
            Test &amp; Pair Agent
          </Button>
          {hostMode === "remote" ? (
            <Button size="sm" variant="secondary" disabled={busy} onClick={() => { void switchToOnDeviceHost(); }}>
              Disconnect (Stay On-Device)
            </Button>
          ) : null}
        </div>
      </Card>
    </div>
  );
}

/** AI execution mode switcher (On-Device / Alpha Cloud / Own Key), local catalog, and API key management UI. */
export function ProviderView({ runtime }: { readonly runtime: AccountRuntime }) {
  const provider = useAccountTimed(runtime, useProvider);
  const shelf = useAccountShelf(runtime);
  const localLlm = useLocalLlmCatalog(runtime);
  const [keyInput, setKeyInput] = useState("");
  const state = provider.state;
  if (!state) return null;

  const currentError = troubleText[state.trouble];
  const openTextEvent = { type: "openKeyForm", kind: "TextKey" } as const;
  const openVoiceEvent = { type: "openKeyForm", kind: "VoiceKey" } as const;
  const useCloudEvent = { type: "offer", what: "UseCloud", origin: "ByOwner" } as const;
  const useOwnEvent = { type: "offer", what: "UseText", origin: "ByOwner" } as const;
  const removeTextEvent = { type: "removeKey", kind: "TextKey", busy: false, origin: "ByOwner", now: untimed } as const;
  const removeVoiceEvent = { type: "removeKey", kind: "VoiceKey", busy: false, origin: "ByOwner", now: untimed } as const;

  const onIOS = isIOS();
  const activeLocalModelLabel = onIOS ? iosOnDeviceEngine() : shelf.localModel;
  const aiMode = shelf.aiMode;
  const activeDotLabel = aiMode === "local"
    ? "On-device"
    : aiMode === "own-key"
      ? "Own key"
      : "Alpha Cloud";

  return (
    <div className="space-y-3">
      {currentError ? <Banner variant="destructive">{currentError}</Banner> : null}

      <Card className="space-y-3 p-4">
        <div className="flex items-center justify-between gap-2">
          <CardTitle>AI Mode</CardTitle>
          <StatusDot status="ok" label={activeDotLabel} showLabel />
        </div>
        {aiMode === "local" ? (
          <p className="flex items-center gap-1.5 text-sm text-muted-foreground">
            <Cpu aria-hidden className="size-4 shrink-0" />
            <span className="truncate">{activeLocalModelLabel}</span>
          </p>
        ) : null}
        <div className="flex flex-wrap gap-2">
          <Button
            variant={aiMode === "local" ? "primary" : "secondary"}
            size="sm"
            onClick={() => {
              void setAccountAiMode(runtime, "local", onIOS ? activeLocalModelLabel : shelf.localModel).then(() => { localLlm.refresh(); });
            }}
          >
            On-Device (No Sign-In)
          </Button>
          <Button
            variant={aiMode === "cloud" ? "primary" : "secondary"}
            size="sm"
            onClick={() => {
              void setAccountAiMode(runtime, "cloud").then(() => { localLlm.refresh(); });
              if (provider.can(useCloudEvent)) void provider.send(useCloudEvent);
            }}
          >
            Alpha Cloud
          </Button>
          <Button
            variant={aiMode === "own-key" ? "primary" : "secondary"}
            size="sm"
            onClick={() => {
              if (state.text) {
                void setAccountAiMode(runtime, "own-key").then(() => { localLlm.refresh(); });
                if (provider.can(useOwnEvent)) void provider.send(useOwnEvent);
              } else if (provider.can(openTextEvent)) {
                setKeyInput("");
                void provider.send(openTextEvent);
              }
            }}
          >
            Own API Key
          </Button>
        </div>
      </Card>

      {onIOS ? <IOSOnDeviceIntelligenceSection /> : <LocalModelsSection runtime={runtime} localLlm={localLlm} />}

      <ListGroup heading="Saved keys">
        <ListRow
          title="Cerebras text key"
          trailing={<StatusDot status={state.text ? "ok" : "off"} label={state.text ? "Saved" : "None"} showLabel />}
        />
        <div className="flex flex-wrap gap-2 px-4 py-2">
          <Button
            variant="secondary"
            size="sm"
            disabled={!provider.can(openTextEvent)}
            onClick={() => { setKeyInput(""); void provider.send(openTextEvent); }}
          >
            {state.text ? "Replace" : "Add key"}
          </Button>
          {state.text ? (
            <Button
              variant="ghost"
              size="sm"
              disabled={!provider.can(removeTextEvent)}
              onClick={() => { void provider.send(removeTextEvent); }}
            >
              Remove
            </Button>
          ) : null}
        </div>

        <ListRow
          title="Voice key"
          trailing={<StatusDot status={state.voice ? "ok" : "off"} label={state.voice ? "Saved" : "None"} showLabel />}
        />
        <div className="flex flex-wrap gap-2 px-4 py-2">
          <Button
            variant="secondary"
            size="sm"
            disabled={!provider.can(openVoiceEvent)}
            onClick={() => { setKeyInput(""); void provider.send(openVoiceEvent); }}
          >
            {state.voice ? "Replace" : "Add key"}
          </Button>
          {state.voice ? (
            <Button
              variant="ghost"
              size="sm"
              disabled={!provider.can(removeVoiceEvent)}
              onClick={() => { void provider.send(removeVoiceEvent); }}
            >
              Remove
            </Button>
          ) : null}
        </div>
      </ListGroup>

      {state.form ? (
        <Card className="space-y-3 p-4">
          <CardTitle>{state.kind === "VoiceKey" ? "Enter voice key" : "Enter Cerebras key"}</CardTitle>
          <div className="space-y-1.5">
            <Label htmlFor="account-provider-key">
              {state.kind === "VoiceKey" ? "Voice API key" : "Cerebras API key"}
            </Label>
            <Input
              id="account-provider-key"
              type="password"
              placeholder={state.kind === "VoiceKey" ? "vk-..." : "csk-..."}
              value={keyInput}
              onChange={(event) => setKeyInput(event.target.value)}
            />
          </div>
          <div className="flex flex-wrap gap-2">
            <Button
              loading={state.work === "CheckingKey"}
              disabled={keyInput.trim() === "" || !provider.can({ type: "enterKey", key: keyInput })}
              onClick={() => {
                const value = keyInput;
                setKeyInput("");
                void provider.send({ type: "enterKey", key: value });
              }}
            >
              Check key
            </Button>
            {state.work === "CheckingKey" ? (
              <Button variant="secondary" onClick={() => { void provider.send({ type: "withdrawKey" }); }}>
                Back
              </Button>
            ) : (
              <Button variant="secondary" onClick={() => { setKeyInput(""); void provider.send({ type: "closeKeyForm" }); }}>
                Cancel
              </Button>
            )}
          </div>
        </Card>
      ) : null}

      {state.work === "Waiting" ? (
        <Banner
          variant="info"
          action={<Button size="sm" variant="secondary" onClick={() => { void provider.send({ type: "stopWaiting" }); }}>Cancel</Button>}
        >
          Applying provider change…
        </Banner>
      ) : null}

      <ConfirmDialog
        open={state.choice.showing}
        title={state.offer === "UseCloud" ? "Switch to Alpha Cloud?" : state.offer === "UseVoice" ? "Save voice key?" : state.offer === "SaveText" ? "Save Cerebras key beside Cloud?" : "Use your Cerebras key?"}
        confirmLabel={state.offer === "UseVoice" ? "Save voice key" : state.offer === "SaveText" ? "Save key" : "Confirm"}
        onConfirm={() => { void provider.send({ type: "choose", busy: false, origin: "ByOwner", now: untimed }); }}
        onCancel={() => { void provider.send({ type: "decline" }); }}
      >
        <div className="space-y-2">
          <p>{offerDescription(state.offer)}</p>
          {provider.can({ type: "saveOnly" }) ? (
            <Button size="sm" variant="secondary" onClick={() => { void provider.send({ type: "saveOnly" }); }}>
              Save without switching from Cloud
            </Button>
          ) : null}
        </div>
      </ConfirmDialog>
    </div>
  );
}
