package ai.alphacompute.runtime;

import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

/** Core-proxied {@code ElizaCloudSpeech} Capacitor plugin delegating cloud speech streaming to AlphaCore. */
@CapacitorPlugin(name = "ElizaCloudSpeech")
public final class RemoteCloudSpeechPlugin extends CorePluginProxy {
    @Override protected String corePluginName() { return "ElizaCloudSpeech"; }

    @PluginMethod public void prewarmCloudSpeech(PluginCall call) { forwardToCore(call, "prewarmCloudSpeech"); }
    @PluginMethod public void startCloudSpeech(PluginCall call) { forwardToCore(call, "startCloudSpeech"); }
    @PluginMethod public void stopCloudSpeech(PluginCall call) { forwardToCore(call, "stopCloudSpeech"); }
    @PluginMethod public void cancelCloudSpeech(PluginCall call) { forwardToCore(call, "cancelCloudSpeech"); }
    @PluginMethod public void speakCloudSpeech(PluginCall call) { forwardToCore(call, "speakCloudSpeech"); }
    @PluginMethod public void setCloudSpeechMuted(PluginCall call) { forwardToCore(call, "setCloudSpeechMuted"); }
    @PluginMethod public void setCloudSpeechOutputMuted(PluginCall call) { forwardToCore(call, "setCloudSpeechOutputMuted"); }
    @PluginMethod public void startUnifiedVoice(PluginCall call) { forwardToCore(call, "startUnifiedVoice"); }
    @PluginMethod public void updateUnifiedContext(PluginCall call) { forwardToCore(call, "updateUnifiedContext"); }
    @PluginMethod public void commitUnifiedVoice(PluginCall call) { forwardToCore(call, "commitUnifiedVoice"); }
    @PluginMethod public void cancelUnifiedVoice(PluginCall call) { forwardToCore(call, "cancelUnifiedVoice"); }
    @PluginMethod public void stopUnifiedVoice(PluginCall call) { forwardToCore(call, "stopUnifiedVoice"); }
    @PluginMethod public void setUnifiedVoiceMuted(PluginCall call) { forwardToCore(call, "setUnifiedVoiceMuted"); }
    @PluginMethod public void setUnifiedVoiceOutputMuted(PluginCall call) { forwardToCore(call, "setUnifiedVoiceOutputMuted"); }
    @Override @PluginMethod public void requestPermissions(PluginCall call) { forwardToCore(call, "requestPermissions"); }
}
