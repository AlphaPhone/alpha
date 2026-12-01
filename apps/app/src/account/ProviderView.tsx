// spec/app/account/provider.md, "Story: See where my requests go"; spec/app/account/provider.md, "Story: Use my own key"; spec/app/account/provider.md, "Story: Choose Cloud or my key"
import { Banner, Button, Card, CardTitle, ConfirmDialog, Input, Label, ListGroup, ListRow, Progress, StatusDot } from "@repo/ui";
import { Cpu, HardDrive } from "lucide-react";
import { useState } from "react";
import { sends, shows, type Offer, type Trouble } from "../../gen/app__account__provider.ts";
import { useMachine as useProvider } from "../../gen/app__account__provider.react.ts";
import { useMachine as useSession } from "../../gen/app__account__session.react.ts";
import { useMachine as useSignIn } from "../../gen/app__account__signIn.react.ts";
import { type LocalLlmModel, nativeReadingAvailable } from "../platform/index.vibe";
import { untimed } from "../runtime/index.vibe";
import {
  type AccountRuntime,
  type LocalLlmController,
  setAccountAiMode,
  setAccountVoiceMode,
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
  const [pendingDeleteId, setPendingDeleteId] = useState<string>();
  const { status: llmStatus, models } = localLlm.catalog;
  const deleteTarget = pendingDeleteId ? models.find((model) => model.id === pendingDeleteId && model.downloaded) : undefined;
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
                      onClick={() => { setPendingDeleteId(model.id); }}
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

      <ConfirmDialog
        open={deleteTarget !== undefined}
        title={deleteTarget ? `Delete ${deleteTarget.name}?` : "Delete model?"}
        confirmLabel="Delete model"
        cancelLabel="Cancel"
        destructive
        loading={deleteTarget !== undefined && localLlm.busyModelId === deleteTarget.id}
        onConfirm={() => {
          const target = deleteTarget;
          setPendingDeleteId(undefined);
          if (target) void localLlm.remove(target.id);
        }}
        onCancel={() => { setPendingDeleteId(undefined); }}
      >
        {deleteTarget
          ? `Removes ${formatGigabytes(deleteTarget.sizeBytes)} from this phone. You can download it again later.`
          : undefined}
      </ConfirmDialog>
    </>
  );
}

function VoiceModeCard({
  runtime,
  voiceMode,
  signedIn,
  canBeginSignIn,
  onBeginSignIn,
}: {
  readonly runtime: AccountRuntime;
  readonly voiceMode: "local" | "cloud";
  readonly signedIn: boolean;
  readonly canBeginSignIn: boolean;
  readonly onBeginSignIn: () => void;
}) {
  const localSpeechReady = nativeReadingAvailable();
  const voiceCloudFallback = voiceMode === "cloud" && !signedIn;
  const voiceDotStatus: "ok" | "warn" = voiceCloudFallback ? "warn" : "ok";
  const voiceDotLabel = voiceMode === "local"
    ? "On-device"
    : voiceCloudFallback
      ? "On-device fallback"
      : "Eliza Cloud";
  return (
    <Card className="space-y-3 p-4" data-alpha-voice-selector="">
      <div className="flex items-center justify-between gap-2">
        <CardTitle>Voice</CardTitle>
        <StatusDot status={voiceDotStatus} label={voiceDotLabel} showLabel />
      </div>
      <div className="flex flex-wrap gap-2">
        <Button
          variant={voiceMode === "local" ? "primary" : "secondary"}
          size="sm"
          aria-pressed={voiceMode === "local"}
          onClick={() => { void setAccountVoiceMode(runtime, "local"); }}
        >
          On-Device (Paradee)
        </Button>
        <Button
          variant={voiceMode === "cloud" ? "primary" : "secondary"}
          size="sm"
          aria-pressed={voiceMode === "cloud"}
          onClick={() => { void setAccountVoiceMode(runtime, "cloud"); }}
        >
          Eliza Cloud
        </Button>
      </div>
      <div className="flex items-center justify-between gap-2 text-caption text-muted-foreground">
        <StatusDot
          status={localSpeechReady ? "ok" : "off"}
          label={localSpeechReady ? "Paradee TTS & STT ready" : "Paradee TTS & STT on phone"}
          showLabel
        />
        {voiceCloudFallback && canBeginSignIn ? (
          <Button size="sm" variant="secondary" onClick={onBeginSignIn}>
            Sign in
          </Button>
        ) : null}
      </div>
    </Card>
  );
}

/** Independent Language Model and Voice provider switchers, local GGUF catalog, and API key management UI. */
export function ProviderView({ runtime }: { readonly runtime: AccountRuntime }) {
  const provider = useAccountTimed(runtime, useProvider);
  const session = useAccountTimed(runtime, useSession);
  const signIn = useAccountTimed(runtime, useSignIn);
  const shelf = useAccountShelf(runtime);
  const localLlm = useLocalLlmCatalog(runtime);
  const [keyInput, setKeyInput] = useState("");
  const state = provider.state;
  if (!state) return null;

  const activeSends = sends(state.mode);
  const currentError = troubleText[state.trouble];
  const openTextEvent = { type: "openKeyForm", kind: "TextKey" } as const;
  const openVoiceEvent = { type: "openKeyForm", kind: "VoiceKey" } as const;
  const useCloudEvent = { type: "offer", what: "UseCloud", origin: "ByOwner" } as const;
  const useOwnEvent = { type: "offer", what: "UseText", origin: "ByOwner" } as const;
  const removeTextEvent = { type: "removeKey", kind: "TextKey", busy: false, origin: "ByOwner", now: untimed } as const;
  const removeVoiceEvent = { type: "removeKey", kind: "VoiceKey", busy: false, origin: "ByOwner", now: untimed } as const;
  const beginSignInEvent = { type: "begin", origin: "ByOwner" } as const;

  const signedIn = session.state !== undefined && session.state.account > 0 && session.state.known;
  const aiMode = shelf.aiMode;
  const voiceMode = shelf.voiceMode;

  const llmNeedsSignIn = aiMode === "cloud" && !signedIn;
  const llmDotStatus: "ok" | "warn" = llmNeedsSignIn ? "warn" : "ok";
  const llmDotLabel = aiMode === "local"
    ? "On-device"
    : aiMode === "own-key" || activeSends.recipient === "Cerebras"
      ? "Own key"
      : llmNeedsSignIn
        ? "Sign in needed"
        : "Eliza Cloud";

  return (
    <div className="space-y-3">
      {currentError ? <Banner variant="destructive">{currentError}</Banner> : null}

      <Card className="space-y-3 p-4" data-alpha-llm-selector="">
        <div className="flex items-center justify-between gap-2">
          <CardTitle>Language Model</CardTitle>
          <StatusDot status={llmDotStatus} label={llmDotLabel} showLabel />
        </div>
        {aiMode === "local" ? (
          <p className="flex items-center gap-1.5 text-sm text-muted-foreground">
            <Cpu aria-hidden className="size-4 shrink-0" />
            <span className="truncate">{shelf.localModel}</span>
          </p>
        ) : null}
        <div className="flex flex-wrap gap-2">
          <Button
            variant={aiMode === "local" ? "primary" : "secondary"}
            size="sm"
            aria-pressed={aiMode === "local"}
            onClick={() => {
              void setAccountAiMode(runtime, "local", shelf.localModel).then(() => { localLlm.refresh(); });
            }}
          >
            On-Device (Gemma 4)
          </Button>
          <Button
            variant={aiMode === "cloud" ? "primary" : "secondary"}
            size="sm"
            aria-pressed={aiMode === "cloud"}
            onClick={() => {
              void setAccountAiMode(runtime, "cloud").then(() => { localLlm.refresh(); });
              if (provider.can(useCloudEvent)) void provider.send(useCloudEvent);
            }}
          >
            Eliza Cloud
          </Button>
          <Button
            variant={aiMode === "own-key" ? "primary" : "secondary"}
            size="sm"
            aria-pressed={aiMode === "own-key"}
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
        {llmNeedsSignIn && signIn.can(beginSignInEvent) ? (
          <div className="flex items-center justify-between gap-2 pt-1">
            <span className="text-caption text-muted-foreground">Sign in for Eliza Cloud</span>
            <Button size="sm" variant="secondary" onClick={() => { void signIn.send(beginSignInEvent); }}>
              Sign in
            </Button>
          </div>
        ) : null}
      </Card>

      <VoiceModeCard
        runtime={runtime}
        voiceMode={voiceMode}
        signedIn={signedIn}
        canBeginSignIn={signIn.can(beginSignInEvent)}
        onBeginSignIn={() => { void signIn.send(beginSignInEvent); }}
      />

      <LocalModelsSection runtime={runtime} localLlm={localLlm} />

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
          <form
            noValidate
            className="space-y-3"
            onSubmit={(event) => {
              event.preventDefault();
              if (keyInput.trim() === "" || !provider.can({ type: "enterKey", key: keyInput })) return;
              const value = keyInput;
              setKeyInput("");
              void provider.send({ type: "enterKey", key: value });
            }}
          >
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
                type="submit"
                loading={state.work === "CheckingKey"}
                disabled={keyInput.trim() === "" || !provider.can({ type: "enterKey", key: keyInput })}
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
          </form>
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
