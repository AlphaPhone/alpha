// spec/app/messages/index.md, "Story: Start a new message"
package ai.alphacompute.suiteapp;

import ai.alphacompute.ipc.AlphaIpcContract;
import ai.alphacompute.runtime.CorePluginProxy;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

@CapacitorPlugin(name = AlphaIpcContract.IMPORTED_MESSAGES_DRAFT_PLUGIN)
public final class RemoteImportedMessagesDraftPlugin extends CorePluginProxy {
    @Override protected String corePluginName() {
        return AlphaIpcContract.IMPORTED_MESSAGES_DRAFT_PLUGIN;
    }

    @PluginMethod public void presence(PluginCall call) {
        forwardToCore(call, AlphaIpcContract.IMPORTED_MESSAGES_DRAFT_PRESENCE);
    }
}
