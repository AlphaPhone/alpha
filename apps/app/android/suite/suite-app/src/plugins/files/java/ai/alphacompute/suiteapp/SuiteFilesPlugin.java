package ai.alphacompute.suiteapp;

import ai.eliza.plugins.filesystem.FilesPlugin;
import android.Manifest;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.getcapacitor.annotation.Permission;

/** Standalone {@code ElizaFiles} plugin using Alpha's shared trash folder and selected-document registry. */
@CapacitorPlugin(name = "ElizaFiles", permissions = {
    @Permission(alias = "externalStoragePermissions", strings = {
        Manifest.permission.READ_EXTERNAL_STORAGE,
        Manifest.permission.WRITE_EXTERNAL_STORAGE
    })
})
public final class SuiteFilesPlugin extends FilesPlugin {
    @Override protected String trashFolder() {
        return ".Trash-alpha";
    }

    @Override protected SelectionRegistry selections() {
        if (!SuiteSelectionBridge.available()) return null;
        return (uri, flags) -> SuiteSelectionBridge.authorize(getContext(), uri, flags);
    }
}
