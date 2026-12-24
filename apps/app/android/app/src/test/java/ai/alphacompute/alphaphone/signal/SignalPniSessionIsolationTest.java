// spec/app/signal/index.md, "Story: Link and use my Signal account on my phone"
package ai.alphacompute.alphaphone.signal;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.signal.libsignal.protocol.IdentityKeyPair;
import org.signal.libsignal.protocol.NoSessionException;
import org.signal.libsignal.protocol.SessionBuilder;
import org.signal.libsignal.protocol.SessionCipher;
import org.signal.libsignal.protocol.SignalProtocolAddress;
import org.signal.libsignal.protocol.ecc.ECKeyPair;
import org.signal.libsignal.protocol.groups.GroupCipher;
import org.signal.libsignal.protocol.groups.GroupSessionBuilder;
import org.signal.libsignal.protocol.kem.KEMKeyPair;
import org.signal.libsignal.protocol.kem.KEMKeyType;
import org.signal.libsignal.protocol.message.CiphertextMessage;
import org.signal.libsignal.protocol.message.PreKeySignalMessage;
import org.signal.libsignal.protocol.message.SignalMessage;
import org.signal.libsignal.protocol.state.IdentityKeyStore;
import org.signal.libsignal.protocol.state.KyberPreKeyRecord;
import org.signal.libsignal.protocol.state.PreKeyBundle;
import org.signal.libsignal.protocol.state.SignalProtocolStore;
import org.signal.libsignal.protocol.state.SignedPreKeyRecord;
import org.signal.libsignal.protocol.state.impl.InMemorySignalProtocolStore;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class SignalPniSessionIsolationTest {
    private static final String OWN_ACI = "11111111-2222-3333-4444-555555555555";
    private static final String OWN_PNI = "PNI:66666666-7777-8888-9999-aaaaaaaaaaaa";
    private static final String BOB_ACI = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee";
    private static final int OWN_DEVICE_ID = 2;
    private static final int OWN_ACI_REG_ID = 1201;
    private static final int OWN_PNI_REG_ID = 1202;

    private Path tempDir;
    private Path storePath;
    private byte[] key32;
    private IdentityKeyPair aciPair;
    private IdentityKeyPair pniPair;
    private SignalEncryptedStore store;

    private final SignalProtocolAddress bobAddress = new SignalProtocolAddress(BOB_ACI, 1);
    private final SignalProtocolAddress ownAciAddress = new SignalProtocolAddress(OWN_ACI, OWN_DEVICE_ID);
    private final SignalProtocolAddress ownPniAddress = new SignalProtocolAddress(OWN_PNI, OWN_DEVICE_ID);

    @Before
    public void setUp() throws Exception {
        tempDir = Files.createTempDirectory("alpha-signal-pni-session-test");
        storePath = tempDir.resolve("store.enc");
        key32 = new byte[32];
        Arrays.fill(key32, (byte) 0x3c);
        aciPair = IdentityKeyPair.generate();
        pniPair = IdentityKeyPair.generate();
        store = new SignalEncryptedStore(storePath, SignalEncryptedStore.aesGcmCipher(key32));
        store.saveAccount(new SignalEncryptedStore.AccountState(
            OWN_ACI,
            OWN_PNI,
            "+14155550142",
            OWN_DEVICE_ID,
            "Alpha Phone",
            "pni-session-test-password",
            null,
            OWN_ACI_REG_ID,
            OWN_PNI_REG_ID,
            Base64.getEncoder().encodeToString(aciPair.serialize()),
            Base64.getEncoder().encodeToString(pniPair.serialize()),
            1_733_600_000_000L
        ));
    }

    @After
    public void tearDown() throws Exception {
        if (tempDir == null) return;
        try (Stream<Path> walk = Files.walk(tempDir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(path -> path.toFile().delete());
        }
    }

    @Test
    public void pniPreKeysStoredThroughSharedStoreDecryptPniAddressedPreKeyMessages() throws Exception {
        PreKeyBundle pniBundle = publishBundle(pniPair, OWN_PNI_REG_ID);
        int lastResortId = pniBundle.getKyberPreKeyId();
        InMemorySignalProtocolStore bob = new InMemorySignalProtocolStore(IdentityKeyPair.generate(), 3301);
        SignalClientEngine.LibSignalClientEngine.establishSession(bob, bobAddress, ownPniAddress, pniBundle);
        CiphertextMessage first = new SessionCipher(bob, bobAddress, ownPniAddress)
            .encrypt(bytes("hello by phone number"));
        assertEquals(CiphertextMessage.PREKEY_TYPE, first.getType());

        SignalProtocolStore pniView = store.pniProtocolStore();
        assertArrayEquals(pniPair.serialize(), pniView.getIdentityKeyPair().serialize());
        assertEquals(OWN_PNI_REG_ID, pniView.getLocalRegistrationId());

        byte[] plaintext = new SessionCipher(pniView, ownPniAddress, bobAddress)
            .decrypt(new PreKeySignalMessage(first.serialize()));

        assertArrayEquals(bytes("hello by phone number"), plaintext);
        assertTrue(store.containsSignedPreKey(pniBundle.getSignedPreKeyId()));
        assertTrue(store.containsKyberPreKey(lastResortId));
    }

    @Test
    public void pniSessionNeverReplacesTheAciSessionUsedForOutgoingReplies() throws Exception {
        InMemorySignalProtocolStore bob = new InMemorySignalProtocolStore(IdentityKeyPair.generate(), 3302);

        SignalClientEngine.LibSignalClientEngine.establishSession(bob, bobAddress, ownAciAddress, publishBundle(aciPair, OWN_ACI_REG_ID));
        CiphertextMessage toAci = new SessionCipher(bob, bobAddress, ownAciAddress).encrypt(bytes("hi ACI"));
        assertArrayEquals(bytes("hi ACI"), new SessionCipher(store, ownAciAddress, bobAddress)
            .decrypt(new PreKeySignalMessage(toAci.serialize())));
        byte[] aciSessionBefore = store.getRawSession(BOB_ACI + ".1");
        assertNotNull(aciSessionBefore);
        assertFalse(store.pniProtocolStore().containsSession(bobAddress));
        assertFalse(store.pniProtocolStore().loadSession(bobAddress).hasSenderChain());
        assertThrows(NoSessionException.class, () -> store.pniProtocolStore().loadExistingSessions(List.of(bobAddress)));

        SignalClientEngine.LibSignalClientEngine.establishSession(bob, bobAddress, ownPniAddress, publishBundle(pniPair, OWN_PNI_REG_ID));
        CiphertextMessage toPni = new SessionCipher(bob, bobAddress, ownPniAddress).encrypt(bytes("hi PNI"));
        SignalProtocolStore pniView = store.pniProtocolStore();
        assertArrayEquals(bytes("hi PNI"), new SessionCipher(pniView, ownPniAddress, bobAddress)
            .decrypt(new PreKeySignalMessage(toPni.serialize())));

        assertArrayEquals(aciSessionBefore, store.getRawSession(BOB_ACI + ".1"));
        assertNotNull(store.getRawSession("pni|" + BOB_ACI + ".1"));
        assertEquals(List.of(1), store.getAllDeviceSessionIds(BOB_ACI));

        pniView.deleteSession(bobAddress);
        assertFalse(pniView.containsSession(bobAddress));
        assertArrayEquals(aciSessionBefore, store.getRawSession(BOB_ACI + ".1"));
        CiphertextMessage reply = new SessionCipher(store, ownAciAddress, bobAddress).encrypt(bytes("reply from ACI"));
        assertArrayEquals(bytes("reply from ACI"), decryptAtBob(bob, ownAciAddress, reply));
    }

    @Test
    public void pniOnlyContactLeavesAciSlotEmptySoOutgoingSendFetchesFreshAciPreKeys() throws Exception {
        InMemorySignalProtocolStore bob = new InMemorySignalProtocolStore(IdentityKeyPair.generate(), 3303);
        SignalClientEngine.LibSignalClientEngine.establishSession(bob, bobAddress, ownPniAddress, publishBundle(pniPair, OWN_PNI_REG_ID));
        CiphertextMessage first = new SessionCipher(bob, bobAddress, ownPniAddress).encrypt(bytes("stranger"));

        SignalProtocolStore pniView = store.pniProtocolStore();
        new SessionCipher(pniView, ownPniAddress, bobAddress).decrypt(new PreKeySignalMessage(first.serialize()));

        assertFalse(store.containsSession(bobAddress));
        assertTrue(store.getAllDeviceSessionIds(BOB_ACI).isEmpty());
        assertNull(store.getRawSession(BOB_ACI + ".1"));
        assertTrue(pniView.containsSession(bobAddress));
    }

    @Test
    public void pniSessionsPersistAcrossReloadAndKeepRatchetingOnPniView() throws Exception {
        InMemorySignalProtocolStore bob = new InMemorySignalProtocolStore(IdentityKeyPair.generate(), 3304);
        SignalClientEngine.LibSignalClientEngine.establishSession(bob, bobAddress, ownPniAddress, publishBundle(pniPair, OWN_PNI_REG_ID));
        CiphertextMessage first = new SessionCipher(bob, bobAddress, ownPniAddress).encrypt(bytes("one"));
        new SessionCipher(store.pniProtocolStore(), ownPniAddress, bobAddress)
            .decrypt(new PreKeySignalMessage(first.serialize()));
        CiphertextMessage pniReply = new SessionCipher(store.pniProtocolStore(), ownPniAddress, bobAddress)
            .encrypt(bytes("two"));
        assertArrayEquals(bytes("two"), decryptAtBob(bob, ownPniAddress, pniReply));

        SignalEncryptedStore reloaded = new SignalEncryptedStore(storePath, SignalEncryptedStore.aesGcmCipher(key32));
        CiphertextMessage followUp = new SessionCipher(bob, bobAddress, ownPniAddress).encrypt(bytes("three"));
        assertEquals(CiphertextMessage.WHISPER_TYPE, followUp.getType());

        byte[] plaintext = new SessionCipher(reloaded.pniProtocolStore(), ownPniAddress, bobAddress)
            .decrypt(new SignalMessage(followUp.serialize()));

        assertArrayEquals(bytes("three"), plaintext);
        assertFalse(reloaded.containsSession(bobAddress));
    }

    @Test
    public void pniViewReadsSharedSessionAndDeletesOnlyItsOwnSlots() throws Exception {
        InMemorySignalProtocolStore bob = new InMemorySignalProtocolStore(IdentityKeyPair.generate(), 3305);
        SignalClientEngine.LibSignalClientEngine.establishSession(bob, bobAddress, ownPniAddress, publishBundle(pniPair, OWN_PNI_REG_ID));
        CiphertextMessage first = new SessionCipher(bob, bobAddress, ownPniAddress).encrypt(bytes("shared-session"));
        new SessionCipher(store.pniProtocolStore(), ownPniAddress, bobAddress)
            .decrypt(new PreKeySignalMessage(first.serialize()));
        byte[] negotiated = store.getRawSession("pni|" + BOB_ACI + ".1");
        store.pniProtocolStore().deleteSession(bobAddress);
        store.putRawSession(BOB_ACI + ".1", negotiated);
        store = new SignalEncryptedStore(storePath, SignalEncryptedStore.aesGcmCipher(key32));
        assertArrayEquals(negotiated, store.getRawSession("pni|" + BOB_ACI + ".1"));
        assertFalse(store.containsSession(bobAddress));
        assertTrue(store.getAllDeviceSessionIds(BOB_ACI).isEmpty());
        SignalProtocolStore pniView = store.pniProtocolStore();
        assertTrue(pniView.containsSession(bobAddress));

        CiphertextMessage pniReply = new SessionCipher(pniView, ownPniAddress, bobAddress).encrypt(bytes("ack"));
        assertArrayEquals(bytes("ack"), decryptAtBob(bob, ownPniAddress, pniReply));
        CiphertextMessage followUp = new SessionCipher(bob, bobAddress, ownPniAddress).encrypt(bytes("after upgrade"));
        assertArrayEquals(bytes("after upgrade"), new SessionCipher(pniView, ownPniAddress, bobAddress)
            .decrypt(new SignalMessage(followUp.serialize())));
        assertNotNull(store.getRawSession("pni|" + BOB_ACI + ".1"));

        store.putRawSession("pni|" + BOB_ACI + ".3", negotiated);
        assertEquals(List.of(3), pniView.getSubDeviceSessions(BOB_ACI));
        assertTrue(store.getAllDeviceSessionIds(BOB_ACI).isEmpty());
        byte[] current = store.getRawSession("pni|" + BOB_ACI + ".1");
        store.putRawSession(BOB_ACI + ".1", negotiated);
        store = new SignalEncryptedStore(storePath, SignalEncryptedStore.aesGcmCipher(key32));
        assertArrayEquals(current, store.getRawSession("pni|" + BOB_ACI + ".1"));
        assertFalse(store.containsSession(bobAddress));
        store.pniProtocolStore().deleteAllSessions(BOB_ACI);

        assertNull(store.getRawSession("pni|" + BOB_ACI + ".1"));
        assertNull(store.getRawSession("pni|" + BOB_ACI + ".3"));
        SignalEncryptedStore reopened = new SignalEncryptedStore(storePath, SignalEncryptedStore.aesGcmCipher(key32));
        assertNull(reopened.getRawSession(BOB_ACI + ".1"));
        assertFalse(reopened.pniProtocolStore().containsSession(bobAddress));
        assertThrows(NoSessionException.class, () -> reopened.pniProtocolStore().loadExistingSessions(List.of(bobAddress)));
    }

    @Test
    public void establishSessionStoresUnderRemoteAddressSoOutgoingEncryptSucceeds() throws Exception {
        IdentityKeyPair bobIdentity = IdentityKeyPair.generate();
        InMemorySignalProtocolStore bob = new InMemorySignalProtocolStore(bobIdentity, 3306);
        long now = System.currentTimeMillis();
        ECKeyPair bobSignedPair = ECKeyPair.generate();
        byte[] bobSignedSig = bobIdentity.getPrivateKey().calculateSignature(bobSignedPair.getPublicKey().serialize());
        SignedPreKeyRecord bobSigned = new SignedPreKeyRecord(11, now, bobSignedPair, bobSignedSig);
        bob.storeSignedPreKey(bobSigned.getId(), bobSigned);
        KEMKeyPair bobKemPair = KEMKeyPair.generate(KEMKeyType.KYBER_1024);
        byte[] bobKemSig = bobIdentity.getPrivateKey().calculateSignature(bobKemPair.getPublicKey().serialize());
        KyberPreKeyRecord bobKyber = new KyberPreKeyRecord(12, now, bobKemPair, bobKemSig);
        bob.storeKyberPreKey(bobKyber.getId(), bobKyber);
        PreKeyBundle bobBundle = new PreKeyBundle(
            3306,
            1,
            PreKeyBundle.NULL_PRE_KEY_ID,
            null,
            bobSigned.getId(),
            bobSignedPair.getPublicKey(),
            bobSignedSig,
            bobIdentity.getPublicKey(),
            bobKyber.getId(),
            bobKemPair.getPublicKey(),
            bobKemSig
        );

        SignalClientEngine.LibSignalClientEngine.establishSession(store, ownAciAddress, bobAddress, bobBundle);

        assertTrue(store.containsSession(bobAddress));
        assertFalse(store.containsSession(ownAciAddress));
        CiphertextMessage outbound = new SessionCipher(store, ownAciAddress, bobAddress)
            .encrypt(bytes("outbound sync or chat message"));
        assertEquals(CiphertextMessage.PREKEY_TYPE, outbound.getType());
        assertArrayEquals(bytes("outbound sync or chat message"), decryptAtBob(bob, ownAciAddress, outbound));
    }

    private IdentityKeyPair reproduceReversedBuilder() throws Exception {
        IdentityKeyPair peer = IdentityKeyPair.generate();
        SignalProtocolAddress peerAddress = new SignalProtocolAddress(BOB_ACI, OWN_DEVICE_ID);
        new SessionBuilder(store, ownAciAddress, peerAddress).process(publishBundle(peer, 3307));
        assertTrue(store.containsSession(ownAciAddress));
        assertEquals(peer.getPublicKey(), store.getIdentity(ownAciAddress));
        return peer;
    }

    @Test
    public void reversedBuilderSelfSlotRepairsFromLocalIdentityOnly() throws Exception {
        IdentityKeyPair peer = reproduceReversedBuilder();
        SignalProtocolAddress primary = new SignalProtocolAddress(OWN_ACI, 1);
        store.saveIdentity(bobAddress, peer.getPublicKey());
        assertFalse(store.isTrustedIdentity(primary, aciPair.getPublicKey(), IdentityKeyStore.Direction.SENDING));

        store = new SignalEncryptedStore(storePath, SignalEncryptedStore.aesGcmCipher(key32));
        assertFalse(store.containsSession(ownAciAddress));
        assertTrue(store.isTrustedIdentity(primary, aciPair.getPublicKey(), IdentityKeyStore.Direction.SENDING));
        assertFalse(store.isTrustedIdentity(primary, peer.getPublicKey(), IdentityKeyStore.Direction.SENDING));
        assertEquals(peer.getPublicKey(), store.getIdentity(bobAddress));
        assertEquals("unverified", store.getSafetyState(OWN_ACI));
        assertFalse(store.containsSession(bobAddress));

        SignalClientEngine.LibSignalClientEngine.establishSession(store, ownAciAddress, primary, publishBundle(aciPair, 3308, 1));
        assertTrue(store.containsSession(primary));
        store = new SignalEncryptedStore(storePath, SignalEncryptedStore.aesGcmCipher(key32));
        assertFalse(store.containsSession(ownAciAddress));
        assertTrue(store.containsSession(primary));
        assertEquals(aciPair.getPublicKey(), store.getIdentity(primary));
        assertEquals(peer.getPublicKey(), store.getIdentity(bobAddress));
    }

    @Test
    public void selfMismatchWithoutSessionEvidenceCannotResetTrust() throws Exception {
        IdentityKeyPair other = IdentityKeyPair.generate();
        store.saveIdentity(ownAciAddress, other.getPublicKey());
        store = new SignalEncryptedStore(storePath, SignalEncryptedStore.aesGcmCipher(key32));
        assertEquals(other.getPublicKey(), store.getIdentity(ownAciAddress));
        assertFalse(store.isTrustedIdentity(ownAciAddress, aciPair.getPublicKey(), IdentityKeyStore.Direction.SENDING));
    }

    @Test
    public void changedKeyIsNeverRepairedEvenIfTheWrongSlotAlsoExists() throws Exception {
        IdentityKeyPair peer = reproduceReversedBuilder();
        store.saveIdentity(ownAciAddress, aciPair.getPublicKey());
        store.saveIdentity(ownAciAddress, peer.getPublicKey());
        store = new SignalEncryptedStore(storePath, SignalEncryptedStore.aesGcmCipher(key32));
        assertTrue(store.containsSession(ownAciAddress));
        assertEquals("changed", store.getSafetyState(OWN_ACI));
        assertEquals(peer.getPublicKey(), store.getIdentity(ownAciAddress));
        assertFalse(store.isTrustedIdentity(ownAciAddress, aciPair.getPublicKey(), IdentityKeyStore.Direction.SENDING));
    }

    @Test
    public void anotherDeviceSessionLeavesAnAmbiguousSelfSlotUntouched() throws Exception {
        IdentityKeyPair peer = reproduceReversedBuilder();
        SignalProtocolAddress primary = new SignalProtocolAddress(OWN_ACI, 1);
        store.storeSession(primary, store.loadSession(ownAciAddress));
        store = new SignalEncryptedStore(storePath, SignalEncryptedStore.aesGcmCipher(key32));
        assertTrue(store.containsSession(ownAciAddress));
        assertTrue(store.containsSession(primary));
        assertEquals(peer.getPublicKey(), store.getIdentity(primary));
        assertFalse(store.isTrustedIdentity(primary, aciPair.getPublicKey(), IdentityKeyStore.Direction.SENDING));
    }

    // spec/app/signal/index.md, "Story: Link and use my Signal account on my phone"
    @Test
    public void aSenderKeyFromAGroupMemberDecryptsTheirNextGroupMessage() throws Exception {
        InMemorySignalProtocolStore bob = new InMemorySignalProtocolStore(IdentityKeyPair.generate(), 3309);
        SignalClientEngine.LibSignalClientEngine.establishSession(bob, bobAddress, ownAciAddress, publishBundle(aciPair, OWN_ACI_REG_ID));
        UUID distribution = UUID.randomUUID();
        byte[] senderKey = new GroupSessionBuilder(bob).create(bobAddress, distribution).serialize();
        ByteArrayOutputStream content = new ByteArrayOutputStream();
        content.write(7 << 3 | 2);
        for (int length = senderKey.length; ; length >>>= 7) {
            content.write(length > 0x7f ? length & 0x7f | 0x80 : length);
            if (length <= 0x7f) break;
        }
        content.write(senderKey);
        byte[] sealed = new SessionCipher(bob, bobAddress, ownAciAddress)
            .encrypt(SignalProtoWire.padMessage(content.toByteArray())).serialize();

        var engine = new SignalClientEngine.LibSignalClientEngine(store, new SignalAttachmentCdnClient.HttpSignalAttachmentCdnClient());
        try {
            var envelope = new SignalProtoWire.Envelope(
                SignalProtoWire.ENVELOPE_TYPE_PREKEY_BUNDLE, BOB_ACI, null, 1, 1000L, sealed, "sender-key", 1000L, OWN_ACI);
            assertTrue(engine.handleIncomingEnvelope(SignalProtoWire.encodeEnvelope(envelope), 1000L));
            byte[] groupMessage = new GroupCipher(bob, bobAddress).encrypt(distribution, bytes("hello group")).serialize();
            assertArrayEquals(bytes("hello group"), new GroupCipher(store, bobAddress).decrypt(groupMessage));
        } finally {
            engine.close();
        }
    }

    private PreKeyBundle publishBundle(IdentityKeyPair identity, int registrationId) throws Exception {
        return publishBundle(identity, registrationId, OWN_DEVICE_ID);
    }

    private PreKeyBundle publishBundle(IdentityKeyPair identity, int registrationId, int deviceId) throws Exception {
        long now = System.currentTimeMillis();
        ECKeyPair signedPair = ECKeyPair.generate();
        byte[] signedSignature = identity.getPrivateKey().calculateSignature(signedPair.getPublicKey().serialize());
        SignedPreKeyRecord signed = new SignedPreKeyRecord(store.allocatePreKeyId(), now, signedPair, signedSignature);
        store.storeSignedPreKey(signed.getId(), signed);
        KEMKeyPair kemPair = KEMKeyPair.generate(KEMKeyType.KYBER_1024);
        byte[] kemSignature = identity.getPrivateKey().calculateSignature(kemPair.getPublicKey().serialize());
        KyberPreKeyRecord lastResort = new KyberPreKeyRecord(store.allocatePreKeyId(), now, kemPair, kemSignature);
        store.storeLastResortKyberPreKey(lastResort.getId(), lastResort);
        return new PreKeyBundle(
            registrationId,
            deviceId,
            PreKeyBundle.NULL_PRE_KEY_ID,
            null,
            signed.getId(),
            signedPair.getPublicKey(),
            signedSignature,
            identity.getPublicKey(),
            lastResort.getId(),
            kemPair.getPublicKey(),
            kemSignature
        );
    }

    private byte[] decryptAtBob(InMemorySignalProtocolStore bob, SignalProtocolAddress from, CiphertextMessage message)
        throws Exception {
        SessionCipher cipher = new SessionCipher(bob, bobAddress, from);
        if (message.getType() == CiphertextMessage.PREKEY_TYPE) {
            return cipher.decrypt(new PreKeySignalMessage(message.serialize()));
        }
        return cipher.decrypt(new SignalMessage(message.serialize()));
    }

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }
}
