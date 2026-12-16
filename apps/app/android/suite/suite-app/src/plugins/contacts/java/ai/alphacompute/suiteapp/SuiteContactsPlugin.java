package ai.alphacompute.suiteapp;

import ai.eliza.plugins.contacts.AddressBookPlugin;
import android.Manifest;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.getcapacitor.annotation.Permission;

/** Standalone {@code ElizaContacts} plugin over Android's address book with deferred deletion Undo support. */
@CapacitorPlugin(name = "ElizaContacts", permissions = {
    @Permission(alias = "contacts", strings = { Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS })
})
public final class SuiteContactsPlugin extends AddressBookPlugin {
    @Override protected boolean admitted() {
        return true;
    }

    @Override protected DeletionWindow deletionWindow() {
        if (!SuiteDeletionBridge.available()) return null;
        return (kind, target) -> SuiteDeletionBridge.stage(getContext(), kind, target);
    }
}
