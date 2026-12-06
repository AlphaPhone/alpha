// spec/app/messages/index.md, "Story: Start a new message"
package ai.alphacompute.thinapp;

import ai.alphacompute.ipc.AlphaIpcContract;
import ai.alphacompute.runtime.CorePluginProxy;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

@CapacitorPlugin(name = AlphaIpcContract.LEGACY_MESSAGES_DRAFT_PLUGIN)
public final class RemoteLegacyMessagesDraftPlugin extends CorePluginProxy {
    @Override protected String corePluginName() {
        return AlphaIpcContract.LEGACY_MESSAGES_DRAFT_PLUGIN;
    }

    @PluginMethod public void presence(PluginCall call) {
        forwardToCore(call, AlphaIpcContract.LEGACY_MESSAGES_DRAFT_PRESENCE);
    }
}
