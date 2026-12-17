package ai.alphacompute.alphaphone.signal;

import static org.junit.Assert.*;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class SignalThumbnailTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    private static void varint(ByteArrayOutputStream out, int value) {
        while (value > 127) {
            out.write(128 | (value & 127));
            value >>>= 7;
        }
        out.write(value);
    }

    private static void field(ByteArrayOutputStream out, int field, byte[] bytes) {
        out.write((field << 3) | 2);
        varint(out, bytes.length);
        out.write(bytes, 0, bytes.length);
    }

    private static byte[] record(boolean group, byte[] avatar) {
        var details = new ByteArrayOutputStream();
        if (group) {
            field(details, 1, new byte[32]);
            field(details, 2, "Book club".getBytes(StandardCharsets.UTF_8));
            details.write(5 << 3);
            details.write(1);
        } else {
            field(details, 13, java.nio.ByteBuffer.allocate(16).putLong(42L).putLong(7L).array());
        }
        details.write(10 << 3);
        details.write(group ? 1 : 0);
        var meta = new ByteArrayOutputStream();
        meta.write(2 << 3);
        varint(meta, avatar.length);
        field(details, group ? 4 : 3, meta.toByteArray());
        var framed = new ByteArrayOutputStream();
        varint(framed, details.size());
        framed.write(details.toByteArray(), 0, details.size());
        framed.write(avatar, 0, avatar.length);
        return framed.toByteArray();
    }

    private static byte[] picture(int width) {
        return picture(width, 0xff00aa22);
    }

    private static byte[] picture(int width, int color) {
        Bitmap image = Bitmap.createBitmap(width, 96, Bitmap.Config.ARGB_8888);
        image.eraseColor(color);
        var bytes = new ByteArrayOutputStream();
        assertTrue(image.compress(Bitmap.CompressFormat.JPEG, 90, bytes));
        image.recycle();
        return bytes.toByteArray();
    }

    @Test public void inlineContactAndGroupImagesSurviveEncryptedReadbackOnlyForTheLinkedNativeList() throws Exception {
        var file = temp.getRoot().toPath().resolve("signal.enc");
        var cipher = SignalEncryptedStore.aesGcmCipher(new byte[32]);
        var store = new SignalEncryptedStore(file, cipher);
        var account = new SignalEncryptedStore.AccountState(
            UUID.randomUUID().toString(), null, null, 2, "Fixture", "test", null, 123, 123, "YWJj", null, 1L);
        store.saveAccount(account);
        byte[] image = picture(128);
        var contacts = SignalProtoWire.decodeContactDetailsStream(record(false, image), 2);
        var groups = SignalProtoWire.decodeGroupDetailsStream(record(true, image), 2);
        assertEquals(1, store.upsertSyncedContacts(account, contacts, 2));
        assertEquals(1, store.upsertSyncedGroups(account, groups, 2));
        store = new SignalEncryptedStore(file, cipher);
        var group = store.listChats(2).get(1);
        assertEquals("Book club", group.title());
        assertFalse(group.toJson().has("contactThumbnail"));
        assertFalse(group.toJson().has("nativeContactThumbnail"));
        String id = new UUID(42L, 7L).toString();
        JSONObject contact = new JSONObject().put("chat", "aci:" + id).put("aci", "aci:" + id);
        JSONArray rows = new JSONArray().put(contact).put(group.toJson()).put(new JSONObject().put("id", "missing"));
        byte[] reply = new JSONObject().put("chats", rows).toString().getBytes(StandardCharsets.UTF_8);
        byte[] decorated = store.nativeChatList(account, reply);
        JSONArray shown = new JSONObject(new String(decorated, StandardCharsets.UTF_8)).getJSONArray("chats");
        for (int i = 0; i < 2; ++i) {
            byte[] jpeg = Base64.getDecoder().decode(shown.getJSONObject(i).getString("nativeContactThumbnail"));
            Bitmap decoded = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length);
            assertEquals(64, decoded.getWidth());
            assertEquals(64, decoded.getHeight());
            decoded.recycle();
        }
        assertFalse(shown.getJSONObject(2).has("nativeContactThumbnail"));
        assertFalse(new String(reply, StandardCharsets.UTF_8).contains("Thumbnail"));
        assertNull(store.findChat(id).lastMessage());
        store.recordMessage(id, "direct", id, null, "aci:" + id, "incoming", id, id,
            "inbound", "Hello", 2000L, false);
        var preserved = new JSONObject(new String(store.nativeChatList(account, reply), StandardCharsets.UTF_8));
        assertTrue(preserved.getJSONArray("chats").getJSONObject(0).has("nativeContactThumbnail"));
        contact.put("aci", "aci:" + UUID.randomUUID());
        var conflict = new JSONObject().put("chats", new JSONArray().put(contact)).toString().getBytes(StandardCharsets.UTF_8);
        assertArrayEquals(conflict, store.nativeChatList(account, conflict));
        var next = new SignalEncryptedStore.AccountState(
            UUID.randomUUID().toString(), null, null, 3, "Fixture", "other", null, 234, 234, "YWJj", null, 1L);
        store.saveAccount(next);
        assertArrayEquals(reply, store.nativeChatList(account, reply));
        assertArrayEquals(reply, store.nativeChatList(next, reply));
        assertEquals(0, store.upsertSyncedContacts(account, contacts, 2));
    }

    private static JSONObject nativeRow(SignalEncryptedStore store, SignalEncryptedStore.AccountState account,
                                        JSONObject row) throws Exception {
        byte[] reply = new JSONObject().put("chats", new JSONArray().put(row)).toString().getBytes(StandardCharsets.UTF_8);
        return new JSONObject(new String(store.nativeChatList(account, reply), StandardCharsets.UTF_8))
            .getJSONArray("chats").getJSONObject(0);
    }

    @Test public void splitContactFieldsSurviveBothOrdersWithoutUsingConflictingBindings() throws Exception {
        String id = new UUID(42L, 7L).toString();
        var owner = new SignalEncryptedStore.AccountState(
            UUID.randomUUID().toString(), null, null, 2, "Fixture", "test", null, 123, 123, "YWJj", null, 1L);
        var thumb = SignalProtoWire.decodeContactDetailsStream(record(false, picture(96)), 1).get(0).thumbnail();
        assertNotNull(thumb);
        var listed = new SignalProtoWire.ContactDetails(id, null, "pni:" + id, 0, false, 0, false);
        var named = new SignalProtoWire.ContactDetails("aci:" + id, "+12025550123", "River", 0,
            false, 0, false, false, thumb);
        var other = new SignalProtoWire.ContactDetails(id, "+12025550124", "Someone else", 0, false);
        var different = new SignalProtoWire.ContactDetails(id, null, "Another name", 0, true);
        for (var rows : List.of(List.of(named, listed), List.of(listed, named))) {
            var file = temp.newFolder().toPath().resolve("contacts.enc");
            var cipher = SignalEncryptedStore.aesGcmCipher(new byte[32]);
            var store = new SignalEncryptedStore(file, cipher);
            store.saveAccount(owner);
            assertEquals(0, store.upsertSyncedContacts(owner, List.of(named, listed), 1));
            assertEquals(0, store.upsertSyncedContacts(owner, List.of(named, listed, other), 3));
            assertEquals(1, store.upsertSyncedContacts(owner, rows, 2));
            store = new SignalEncryptedStore(file, cipher);
            assertEquals(1, store.listChats(10).size());
            var chat = store.findChat(id);
            assertEquals("River", chat.title());
            assertEquals("+12025550123", chat.number());
            assertTrue(chat.hasInboxPosition());
            assertEquals(0, chat.inboxPosition());
            var route = new JSONObject().put("chat", id);
            assertEquals(thumb.encoded, nativeRow(store, owner, route).getString("nativeContactThumbnail"));
            var red = SignalThumbnail.decode(picture(96, 0xffaa0022));
            assertNotNull(red);
            var newPhoto = new SignalProtoWire.ContactDetails(id, null, "River", 0, false, 0, false, false, red);
            assertEquals(1, store.upsertSyncedContacts(owner, List.of(named, newPhoto, named), 3));
            assertFalse(nativeRow(store, owner, route).has("nativeContactThumbnail"));
            var phoneOnly = new SignalProtoWire.ContactDetails(null, "+12025550123", "Wrong", 0, false, 0, false);
            assertEquals(1, store.upsertSyncedContacts(owner, List.of(phoneOnly, listed, named), 3));
            assertEquals("River", store.findChat(id).title());
            assertEquals(thumb.encoded, nativeRow(store, owner, route).getString("nativeContactThumbnail"));
            assertEquals(1, store.upsertSyncedContacts(owner, List.of(different, listed, named), 3));
            assertEquals("River", store.findChat(id).title());
            assertTrue(store.findChat(id).blocked());
            assertEquals(1, store.upsertSyncedContacts(owner, List.of(listed), 1));
            assertFalse(nativeRow(store, owner, route).has("nativeContactThumbnail"));
        }
    }

    @Test public void onlyOneCurrentDirectAciMayConfirmAnExistingNativeTitleWithoutAnImage() throws Exception {
        var file = temp.getRoot().toPath().resolve("labels.enc");
        var cipher = SignalEncryptedStore.aesGcmCipher(new byte[32]);
        var store = new SignalEncryptedStore(file, cipher);
        String owner = UUID.randomUUID().toString();
        var account = new SignalEncryptedStore.AccountState(
            owner, null, null, 2, "Fixture", "test", null, 123, 123, "YWJj", null, 1L);
        store.saveAccount(account);
        String peer = "aaaaaaaa-1111-4222-8333-bbbbbbbbbbbb";
        var contact = new SignalProtoWire.ContactDetails(peer, null, "Mina", 0, false, 1, false);
        assertEquals(1, store.upsertSyncedContacts(account, List.of(contact), 1));
        var row = new JSONObject().put("chat", "ACI:" + peer).put("title", "Mina").put("kind", "DirectChat");
        String flag = "nativeUniqueDirectName";
        var confirmed = nativeRow(store, account, row);
        assertTrue(confirmed.getBoolean(flag));
        assertFalse(row.has(flag));
        assertFalse(store.findChat(peer).toJson().has(flag));
        var stale = new SignalEncryptedStore.AccountState(
            owner, null, null, 3, "Fixture", "other", null, 234, 234, "YWJj", null, 1L);
        var retired = nativeRow(store, stale, new JSONObject(confirmed.toString()).put("nativeContactThumbnail", "unused"));
        assertFalse(retired.has(flag));
        assertFalse(retired.has("nativeContactThumbnail"));
        String input = new JSONObject(row.toString()).put(flag, true).toString();
        for (var mismatch : List.of(
            new JSONObject(input).put("title", "Former name"),
            new JSONObject(input).put("aci", UUID.randomUUID().toString()),
            new JSONObject(input).put("chat", "pni:" + peer),
            new JSONObject(input).put("chat", "+14155550101"),
            new JSONObject(input).put("kind", "GroupV2"))) {
            assertFalse(nativeRow(store, account, mismatch).has(flag));
        }
        store.updateChatSettings(peer.toUpperCase(java.util.Locale.ROOT), true, null, null, null, null);
        assertEquals(2, store.listChats(2).size());
        assertFalse(nativeRow(store, account, row).has(flag));
    }

    @Test public void uppercaseDirectPictureRequiresOneUnambiguousThreadAndNeverChangesItsRoute() throws Exception {
        var file = temp.getRoot().toPath().resolve("direct.enc");
        var cipher = SignalEncryptedStore.aesGcmCipher(new byte[32]);
        var store = new SignalEncryptedStore(file, cipher);
        var account = new SignalEncryptedStore.AccountState(
            UUID.randomUUID().toString(), null, null, 2, "Fixture", "test", null, 123, 123, "YWJj", null, 1L);
        store.saveAccount(account);
        String id = new UUID(42L, 7L).toString();
        String uppercaseId = id.toUpperCase(java.util.Locale.ROOT);
        assertNotEquals(id, uppercaseId);
        store.updateChatSettings(uppercaseId, true, null, null, null, null);
        var contacts = SignalProtoWire.decodeContactDetailsStream(record(false, picture(96)), 1);
        assertEquals(1, store.upsertSyncedContacts(account, contacts, 1));
        store = new SignalEncryptedStore(file, cipher);
        assertEquals(uppercaseId, store.listChats(1).get(0).id());
        for (String route : List.of(uppercaseId, id, "aci:" + id, "ACI:" + uppercaseId)) {
            var row = nativeRow(store, account, new JSONObject().put("chat", route).put("aci", "aci:" + id));
            assertEquals(route, row.getString("chat"));
            assertEquals(contacts.get(0).thumbnail().encoded, row.getString("nativeContactThumbnail"));
        }
        for (var invalid : List.of(
            new JSONObject().put("aci", UUID.randomUUID().toString()),
            new JSONObject().put("phone", "+12025550123"),
            new JSONObject().put("kind", "GroupV2"),
            new JSONObject().put("kind", "Direct").put("type", "group"),
            new JSONObject().put("id", "group:fixture"))) {
            invalid.put("chat", "aci:" + id).put("nativeContactThumbnail", "stale");
            assertFalse(nativeRow(store, account, invalid).has("nativeContactThumbnail"));
        }
        var row = new JSONObject().put("chat", "aci:" + id);
        var removed = new SignalProtoWire.ContactDetails(id, null, "Fixture", 0, false, 0, false);
        assertEquals(1, store.upsertSyncedContacts(account, List.of(removed), 1));
        assertFalse(nativeRow(store, account, row).has("nativeContactThumbnail"));
        assertEquals(1, store.upsertSyncedContacts(account, contacts, 1));
        assertTrue(nativeRow(store, account, row).has("nativeContactThumbnail"));
        // A second thread has the same ACI and no image. Even an exact lookup must withhold it.
        store.updateChatSettings(id, true, null, null, null, null);
        assertEquals(2, store.listChats(2).size());
        for (String route : List.of(uppercaseId, id, "aci:" + id)) {
            assertFalse(nativeRow(store, account, new JSONObject().put("chat", route)).has("nativeContactThumbnail"));
        }
    }

    @Test public void invalidAndOversizedInlinePicturesDoNotDropTheNextRecord() throws Exception {
        byte[] valid = record(false, picture(96));
        for (byte[] bad : List.of(new byte[10], new byte[SignalThumbnail.MAX_SOURCE_BYTES + 1], picture(2049))) {
            var stream = new ByteArrayOutputStream();
            stream.write(record(false, bad));
            stream.write(valid);
            var parsed = SignalProtoWire.decodeContactDetailsStream(stream.toByteArray(), 3);
            assertEquals(2, parsed.size());
            assertNull(parsed.get(0).thumbnail());
            assertNotNull(parsed.get(1).thumbnail());
        }
        var unnamed = new SignalEncryptedStore.ChatRecord("group:fixture", "group", "group:fixture", null, null, null, 0, 0);
        assertEquals("Signal Group", unnamed.title());
        assertEquals("group:fixture", unnamed.id());
    }
}
