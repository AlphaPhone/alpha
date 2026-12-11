// spec/agent/index.md, "Story: Run Alpha's agent on the phone"
import { createCipheriv, createDecipheriv, createHmac, randomBytes, randomInt, randomUUID, timingSafeEqual } from "node:crypto";
import fs from "node:fs";
import path from "node:path";
import {
  SIGNAL_DEFAULT_DEVICE_NAME,
  SIGNAL_MAX_READ_LIMIT,
  type SignalBackend,
  type SignalChat,
  type SignalDisconnectOptions,
  type SignalDisconnectResult,
  SignalError,
  type SignalLimitOptions,
  type SignalLinkStartOptions,
  type SignalLinkStartResult,
  type SignalMessage,
  type SignalMessagesOptions,
  type SignalSearchResult,
  type SignalSendResult,
  type SignalStatus,
  clampLimit,
  requireSendInputs,
} from "./types.ts";
import {
  decodeProvisionEnvelope,
  decodeProvisionMessage,
  decodeSignalContent,
  decodeSignalEnvelope,
  encodeSignalTextContent,
} from "./wire.ts";

/** Structural slice of `@signalapp/libsignal-client@0.109.1` public key. */
export interface LibsignalPublicKey {
  serialize(): Uint8Array;
}

/** Structural slice of `@signalapp/libsignal-client@0.109.1` private key. */
export interface LibsignalPrivateKey {
  serialize(): Uint8Array;
  getPublicKey(): LibsignalPublicKey;
  sign(msg: Uint8Array): Uint8Array;
  agree(otherKey: LibsignalPublicKey): Uint8Array;
}

/** Structural slice of `@signalapp/libsignal-client@0.109.1` ML-KEM key pair. */
export interface LibsignalKemKeyPair {
  getPublicKey(): { serialize(): Uint8Array };
}

/** Structural slice of `@signalapp/libsignal-client@0.109.1` identity key pair. */
export interface LibsignalIdentityKeyPair {
  readonly publicKey: LibsignalPublicKey;
  readonly privateKey: LibsignalPrivateKey;
  serialize(): Uint8Array;
}

/** Structural slice of `@signalapp/libsignal-client@0.109.1` protocol address. */
export interface LibsignalProtocolAddress {
  name(): string;
  deviceId(): number;
}

/** Structural slice of `@signalapp/libsignal-client@0.109.1` session record. */
export interface LibsignalSessionRecord {
  serialize(): Uint8Array;
  remoteRegistrationId?(): number;
  hasCurrentState?(): boolean;
}

/** Structural slice of `@signalapp/libsignal-client@0.109.1` pre-key record. */
export interface LibsignalSerializedRecord {
  serialize(): Uint8Array;
}

/** Structural slice of `@signalapp/libsignal-client@0.109.1` `PreKeyBundle`. */
export interface LibsignalPreKeyBundle {
  deviceId(): number;
  registrationId(): number;
}

/** Structural slice of `@signalapp/libsignal-client@0.109.1` sealed-sender decryption result. */
export interface LibsignalSealedSenderResult {
  message(): Uint8Array;
  senderUuid(): string;
}

/** Structural slice of `@signalapp/libsignal-client@0.109.1` chat server ack handle. */
export interface LibsignalServerAck {
  send(statusCode: number): void;
}

/** Structural slice of `@signalapp/libsignal-client@0.109.1` provisioning WebSocket handle. */
export interface LibsignalProvisioningConnection {
  disconnect(): Promise<void>;
}

/** Structural slice of `@signalapp/libsignal-client@0.109.1` unauthenticated chat WebSocket handle. */
export interface LibsignalUnauthenticatedChat {
  fetch(request: {
    readonly verb: string;
    readonly path: string;
    readonly headers: ReadonlyArray<readonly [string, string]>;
    readonly body?: Uint8Array;
    readonly timeoutMillis?: number;
  }): Promise<{ readonly status: number; readonly body: Uint8Array }>;
  disconnect(): Promise<void>;
}

/** Structural slice of `@signalapp/libsignal-client@0.109.1` authenticated chat WebSocket handle. */
export interface LibsignalAuthenticatedChat {
  disconnect(): Promise<void>;
  sendMessage(request: {
    readonly destination: unknown;
    readonly timestamp: number;
    readonly contents: ReadonlyArray<{ readonly deviceId: number; readonly registrationId: number; readonly contents: unknown }>;
    readonly onlineOnly: boolean;
    readonly urgent: boolean;
  }): Promise<void>;
  getPreKeys?(
    request: { readonly target: unknown; readonly device: "all" | { readonly deviceId: number } },
    options?: { readonly abortSignal?: AbortSignal },
  ): Promise<{
    readonly identityKey: LibsignalPublicKey;
    readonly preKeyBundles: ReadonlyArray<LibsignalPreKeyBundle>;
  }>;
}

/** Structural slice of `@signalapp/libsignal-client@0.109.1` `Net` transport. */
export interface LibsignalNet {
  connectUnauthenticatedChat?(
    listener: { onConnectionInterrupted: (cause: unknown) => void },
    options?: { readonly abortSignal?: AbortSignal },
  ): Promise<LibsignalUnauthenticatedChat>;
  connectProvisioning(
    listener: {
      onReceivedAddress: (address: string, ack: LibsignalServerAck) => void;
      onReceivedEnvelope: (envelope: Uint8Array, ack: LibsignalServerAck) => void;
      onConnectionInterrupted: (cause: unknown) => void;
    },
    options?: { readonly abortSignal?: AbortSignal },
  ): Promise<LibsignalProvisioningConnection>;
  connectAuthenticatedChat(
    username: string,
    password: string,
    receiveStories: boolean,
    listener: {
      onIncomingMessage: (envelope: Uint8Array, timestamp: number, ack: LibsignalServerAck) => void;
      onQueueEmpty: () => void;
      onConnectionInterrupted: (cause: unknown) => void;
    },
    options?: { readonly abortSignal?: AbortSignal },
  ): Promise<LibsignalAuthenticatedChat>;
}

/** Structural contract matching the top-level exports of `@signalapp/libsignal-client@0.109.1`. */
export interface LibsignalModule {
  readonly PublicKey: { deserialize(buf: Uint8Array): LibsignalPublicKey };
  readonly PrivateKey: {
    generate(): LibsignalPrivateKey;
    deserialize(buf: Uint8Array): LibsignalPrivateKey;
  };
  readonly KEMKeyPair: { generate(): LibsignalKemKeyPair };
  readonly IdentityKeyPair: {
    new (publicKey: LibsignalPublicKey, privateKey: LibsignalPrivateKey): LibsignalIdentityKeyPair;
    deserialize(buf: Uint8Array): LibsignalIdentityKeyPair;
  };
  readonly ProtocolAddress: { readonly new: (name: string, deviceId: number) => LibsignalProtocolAddress };
  readonly Aci: { parseFromServiceIdString(value: string): unknown };
  readonly SessionRecord: { deserialize(buf: Uint8Array): LibsignalSessionRecord };
  readonly PreKeyRecord: { deserialize(buf: Uint8Array): LibsignalSerializedRecord };
  readonly SignedPreKeyRecord: {
    readonly new: (id: number, timestamp: number, pubKey: LibsignalPublicKey, privKey: LibsignalPrivateKey, signature: Uint8Array) => LibsignalSerializedRecord;
    deserialize(buf: Uint8Array): LibsignalSerializedRecord;
  };
  readonly KyberPreKeyRecord: {
    readonly new: (id: number, timestamp: number, keyPair: LibsignalKemKeyPair, signature: Uint8Array) => LibsignalSerializedRecord;
    deserialize(buf: Uint8Array): LibsignalSerializedRecord;
  };
  readonly SignalMessage: { deserialize(buf: Uint8Array): unknown };
  readonly PreKeySignalMessage: { deserialize(buf: Uint8Array): unknown };
  readonly IdentityChange: { readonly NewOrUnchanged: number; readonly ReplacedExisting: number };
  readonly Net: {
    readonly Environment: { readonly Staging: number; readonly Production: number };
    readonly Net: new (options: { readonly env: number; readonly userAgent: string }) => LibsignalNet;
  };
  hkdf(outputLength: number, keyMaterial: Uint8Array, label: Uint8Array, salt: Uint8Array | null): Uint8Array;
  processPreKeyBundle(
    bundle: unknown,
    address: LibsignalProtocolAddress,
    localAddress: LibsignalProtocolAddress,
    sessionStore: unknown,
    identityStore: unknown,
  ): Promise<void>;
  signalEncrypt(
    message: Uint8Array,
    address: LibsignalProtocolAddress,
    localAddress: LibsignalProtocolAddress,
    sessionStore: unknown,
    identityStore: unknown,
  ): Promise<unknown>;
  signalDecrypt(
    message: unknown,
    address: LibsignalProtocolAddress,
    localAddress: LibsignalProtocolAddress,
    sessionStore: unknown,
    identityStore: unknown,
  ): Promise<Uint8Array>;
  signalDecryptPreKey(
    message: unknown,
    address: LibsignalProtocolAddress,
    localAddress: LibsignalProtocolAddress,
    sessionStore: unknown,
    identityStore: unknown,
    preKeyStore: unknown,
    signedPreKeyStore: unknown,
    kyberPreKeyStore: unknown,
  ): Promise<Uint8Array>;
  sealedSenderDecryptMessage(
    message: Uint8Array,
    trustRoot: LibsignalPublicKey,
    timestamp: number,
    localE164: string | null,
    localUuid: string,
    localDeviceId: number,
    sessionStore: unknown,
    identityStore: unknown,
    preKeyStore: unknown,
    signedPreKeyStore: unknown,
    kyberPreKeyStore: unknown,
  ): Promise<LibsignalSealedSenderResult>;
}

interface PersistedAccount {
  readonly aci: string;
  readonly pni: string | null;
  readonly number: string | null;
  readonly deviceId: number;
  readonly deviceName: string;
  readonly registrationId: number;
  readonly pniRegistrationId: number;
  readonly password: string;
  readonly identityKeyPairBase64: string;
  readonly pniIdentityKeyPairBase64: string | null;
  readonly linkedAt: number;
}

interface PersistedSignalState {
  readonly version: 1;
  readonly account: PersistedAccount | null;
  readonly sessions: Record<string, string>;
  readonly peerIdentities: Record<string, string>;
  readonly preKeys: Record<string, string>;
  readonly signedPreKeys: Record<string, string>;
  readonly kyberPreKeys: Record<string, string>;
  readonly chats: Record<string, SignalChat>;
  readonly messagesByChat: Record<string, SignalMessage[]>;
  readonly lastSyncAt: number | null;
}

/** Configuration for the desktop `@signalapp/libsignal-client` Signal backend. */
export interface LibsignalNodeBackendOptions {
  readonly stateDirectory?: string;
  readonly storageKey?: Buffer;
  readonly environment?: "production" | "staging";
  readonly platform?: NodeJS.Platform;
  readonly now?: () => number;
  readonly loadLibsignal?: () => Promise<LibsignalModule>;
}

const LIBSIGNAL_PACKAGE = ["@signalapp", "libsignal-client"].join("/");
const SIGNAL_USER_AGENT = "AlphaPhone/1.0";
const SIGNAL_PROVISION_INFO = Buffer.from("TextSecure Provisioning Message", "utf8");
const SIGNAL_UNIDENTIFIED_SENDER_TRUST_ROOT_PROD = "BXu6QIKVz5MA8gstzfOgUYGydUkspLieRmGnMbIGIC4a";
const SIGNAL_UNIDENTIFIED_SENDER_TRUST_ROOT_STAGING = "Bb16380a7b249f036522e564a84145020030c57f3502233f48c0a6e17e3c865b";
const LINK_TTL_MS = 180_000;
const MAX_MESSAGES_PER_CHAT = 500;
const ENVELOPE_TYPE_CIPHERTEXT = 1;
const ENVELOPE_TYPE_PREKEY_BUNDLE = 3;
const ENVELOPE_TYPE_UNIDENTIFIED_SENDER = 6;

function emptyPersistedState(): PersistedSignalState {
  return {
    version: 1,
    account: null,
    sessions: {},
    peerIdentities: {},
    preKeys: {},
    signedPreKeys: {},
    kyberPreKeys: {},
    chats: {},
    messagesByChat: {},
    lastSyncAt: null,
  };
}

/** Encrypted AES-256-GCM persistence store for Signal keys, sessions, chats, and messages. */
export class SignalEncryptedStore {
  private readonly dir: string | undefined;
  private readonly storePath: string | undefined;
  private readonly keyPath: string | undefined;
  private readonly explicitKey: Buffer | undefined;
  private cachedKey: Buffer | undefined;
  private state: PersistedSignalState;

  constructor(stateDirectory?: string, storageKey?: Buffer) {
    if (storageKey !== undefined && storageKey.length !== 32) {
      throw new SignalError(500, "SIGNAL_INVALID_STORAGE_KEY", "Signal storageKey must be 32 bytes.");
    }
    this.explicitKey = storageKey;
    this.cachedKey = storageKey;
    if (stateDirectory !== undefined && stateDirectory.trim() !== "") {
      this.dir = path.join(stateDirectory, "signal");
      this.storePath = path.join(this.dir, "store.enc.json");
      this.keyPath = path.join(this.dir, "store.key");
    }
    this.state = this.load();
  }

  private resolveKey(createIfMissing: boolean): Buffer | undefined {
    if (this.cachedKey !== undefined) return this.cachedKey;
    if (this.keyPath === undefined || this.dir === undefined) return undefined;
    if (fs.existsSync(this.keyPath)) {
      const hex = fs.readFileSync(this.keyPath, "utf8").trim();
      const decoded = Buffer.from(hex, "hex");
      if (decoded.length !== 32) {
        throw new SignalError(500, "SIGNAL_CORRUPT_STORE_KEY", "Signal store key is corrupt.");
      }
      this.cachedKey = decoded;
      return decoded;
    }
    if (!createIfMissing) return undefined;
    fs.mkdirSync(this.dir, { recursive: true, mode: 0o700 });
    const generated = randomBytes(32);
    const tempPath = `${this.keyPath}.${randomUUID()}.tmp`;
    fs.writeFileSync(tempPath, generated.toString("hex"), { mode: 0o600 });
    fs.renameSync(tempPath, this.keyPath);
    this.cachedKey = generated;
    return generated;
  }

  private load(): PersistedSignalState {
    if (this.storePath === undefined || !fs.existsSync(this.storePath)) {
      return emptyPersistedState();
    }
    const key = this.resolveKey(false);
    if (key === undefined) {
      throw new SignalError(500, "SIGNAL_STORE_KEY_MISSING", "Encrypted Signal store exists without its decryption key.");
    }
    let envelope: { readonly iv?: string; readonly tag?: string; readonly ciphertext?: string };
    try {
      envelope = JSON.parse(fs.readFileSync(this.storePath, "utf8")) as typeof envelope;
    } catch {
      throw new SignalError(500, "SIGNAL_CORRUPT_STORE", "Encrypted Signal store JSON is malformed.");
    }
    if (typeof envelope.iv !== "string" || typeof envelope.tag !== "string" || typeof envelope.ciphertext !== "string") {
      throw new SignalError(500, "SIGNAL_CORRUPT_STORE", "Encrypted Signal store envelope is incomplete.");
    }
    try {
      const decipher = createDecipheriv("aes-256-gcm", key, Buffer.from(envelope.iv, "base64"));
      decipher.setAuthTag(Buffer.from(envelope.tag, "base64"));
      const plain = Buffer.concat([decipher.update(Buffer.from(envelope.ciphertext, "base64")), decipher.final()]).toString("utf8");
      const parsed = JSON.parse(plain) as Partial<PersistedSignalState>;
      return {
        version: 1,
        account: parsed.account ?? null,
        sessions: parsed.sessions ?? {},
        peerIdentities: parsed.peerIdentities ?? {},
        preKeys: parsed.preKeys ?? {},
        signedPreKeys: parsed.signedPreKeys ?? {},
        kyberPreKeys: parsed.kyberPreKeys ?? {},
        chats: parsed.chats ?? {},
        messagesByChat: parsed.messagesByChat ?? {},
        lastSyncAt: typeof parsed.lastSyncAt === "number" ? parsed.lastSyncAt : null,
      };
    } catch {
      throw new SignalError(500, "SIGNAL_STORE_DECRYPT_FAILED", "Encrypted Signal store failed authentication.");
    }
  }

  /** Return the current in-memory state snapshot. */
  current(): PersistedSignalState {
    return this.state;
  }

  /** Atomically encrypt and persist an updated state snapshot to disk. */
  save(next: PersistedSignalState): void {
    this.state = next;
    if (this.storePath === undefined || this.dir === undefined) return;
    fs.mkdirSync(this.dir, { recursive: true, mode: 0o700 });
    const key = this.resolveKey(true);
    if (key === undefined) return;
    const iv = randomBytes(12);
    const cipher = createCipheriv("aes-256-gcm", key, iv);
    const ciphertext = Buffer.concat([cipher.update(JSON.stringify(next), "utf8"), cipher.final()]);
    const tag = cipher.getAuthTag();
    const payload = JSON.stringify({
      version: 1,
      iv: iv.toString("base64"),
      tag: tag.toString("base64"),
      ciphertext: ciphertext.toString("base64"),
    });
    const tempPath = `${this.storePath}.${randomUUID()}.tmp`;
    fs.writeFileSync(tempPath, payload, { mode: 0o600 });
    fs.renameSync(tempPath, this.storePath);
  }

  /** Clear state in memory and optionally delete encrypted files and generated disk key. */
  clear(wipeDisk: boolean): void {
    this.state = emptyPersistedState();
    if (!wipeDisk) return;
    this.cachedKey = this.explicitKey;
    if (this.dir === undefined) return;
    if (this.storePath !== undefined && fs.existsSync(this.storePath)) fs.rmSync(this.storePath, { force: true });
    if (this.keyPath !== undefined && fs.existsSync(this.keyPath)) fs.rmSync(this.keyPath, { force: true });
  }
}

async function defaultLoadLibsignal(): Promise<LibsignalModule> {
  try {
    const loaded: unknown = await import(LIBSIGNAL_PACKAGE);
    return loaded as LibsignalModule;
  } catch (error) {
    const detail = error instanceof Error ? error.message : String(error);
    throw new SignalError(
      503,
      "SIGNAL_LIBSIGNAL_UNAVAILABLE",
      `Signal desktop runtime requires @signalapp/libsignal-client@0.109.1 on macOS/Linux Dev Mode (${detail}).`,
    );
  }
}

function addressKey(address: LibsignalProtocolAddress): string {
  return `${address.name()}.${address.deviceId()}`;
}

function decryptProvisionEnvelopeWithKey(
  mod: LibsignalModule,
  privateKey: LibsignalPrivateKey,
  envelopeBytes: Uint8Array,
): Uint8Array {
  const { publicKey, body } = decodeProvisionEnvelope(envelopeBytes);
  if (body.length < 1 + 16 + 16 + 32 || body[0] !== 0x01) {
    throw new SignalError(400, "SIGNAL_INVALID_PROVISION_ENVELOPE", "ProvisionEnvelope body version or length is invalid.");
  }
  const sharedSecret = privateKey.agree(mod.PublicKey.deserialize(publicKey));
  const derived = mod.hkdf(64, sharedSecret, SIGNAL_PROVISION_INFO, null);
  const aesKey = Buffer.from(derived.slice(0, 32));
  const macKey = Buffer.from(derived.slice(32, 64));
  const macStart = body.length - 32;
  const expectedMac = createHmac("sha256", macKey).update(body.subarray(0, macStart)).digest();
  const actualMac = Buffer.from(body.subarray(macStart));
  if (!timingSafeEqual(expectedMac, actualMac)) {
    throw new SignalError(400, "SIGNAL_INVALID_PROVISION_MAC", "ProvisionEnvelope HMAC verification failed.");
  }
  const iv = Buffer.from(body.subarray(1, 17));
  const ciphertext = Buffer.from(body.subarray(17, macStart));
  const decipher = createDecipheriv("aes-256-cbc", aesKey, iv);
  return Buffer.concat([decipher.update(ciphertext), decipher.final()]);
}

function generateSignedAndKyberPreKeys(
  mod: LibsignalModule,
  identityPrivateKey: LibsignalPrivateKey,
  signedPreKeyId: number,
  kyberPreKeyId: number,
  timestamp: number,
) {
  const ecPriv = mod.PrivateKey.generate();
  const ecPub = ecPriv.getPublicKey();
  const ecPubBytes = ecPub.serialize();
  const ecSig = identityPrivateKey.sign(ecPubBytes);
  const signedRecord = mod.SignedPreKeyRecord.new(signedPreKeyId, timestamp, ecPub, ecPriv, ecSig);

  const kemPair = mod.KEMKeyPair.generate();
  const kemPubBytes = kemPair.getPublicKey().serialize();
  const kemSig = identityPrivateKey.sign(kemPubBytes);
  const kyberRecord = mod.KyberPreKeyRecord.new(kyberPreKeyId, timestamp, kemPair, kemSig);

  return {
    signedRecord,
    kyberRecord,
    signedWire: {
      keyId: signedPreKeyId,
      publicKey: Buffer.from(ecPubBytes).toString("base64"),
      signature: Buffer.from(ecSig).toString("base64"),
    },
    kyberWire: {
      keyId: kyberPreKeyId,
      publicKey: Buffer.from(kemPubBytes).toString("base64"),
      signature: Buffer.from(kemSig).toString("base64"),
    },
  };
}

/**
 * macOS/Linux Dev Mode Signal backend built on `@signalapp/libsignal-client@0.109.1`.
 * Dynamically imports the native N-API addon only on non-Android hosts so Android's
 * `agent.mjs` bundle never attempts to load desktop N-API binaries.
 */
export class LibsignalNodeBackend implements SignalBackend {
  readonly kind = "libsignal-node" as const;
  private readonly store: SignalEncryptedStore;
  private readonly environment: "production" | "staging";
  private readonly platform: NodeJS.Platform;
  private readonly now: () => number;
  private readonly loadLibsignal: () => Promise<LibsignalModule>;

  private libsignal: LibsignalModule | undefined;
  private net: LibsignalNet | undefined;
  private provisioningConn: LibsignalProvisioningConnection | undefined;
  private chatConn: LibsignalAuthenticatedChat | undefined;
  private provisioningUri: string | null = null;
  private linking = false;
  private websocketConnected = false;
  private lastError: string | null = null;

  constructor(options: LibsignalNodeBackendOptions = {}) {
    this.store = new SignalEncryptedStore(options.stateDirectory, options.storageKey);
    this.environment = options.environment ?? "production";
    this.platform = options.platform ?? process.platform;
    this.now = options.now ?? (() => Date.now());
    this.loadLibsignal = options.loadLibsignal ?? defaultLoadLibsignal;
  }

  private async ensureLibsignal(): Promise<{ readonly mod: LibsignalModule; readonly net: LibsignalNet }> {
    if (this.platform === "android") {
      throw new SignalError(
        503,
        "SIGNAL_ANDROID_USE_BRIDGE",
        "Android hosts must use AlphaSignalBridge (ALPHA_SIGNAL_BRIDGE_URL/TOKEN), never desktop libsignal-client.",
      );
    }
    this.libsignal ??= await this.loadLibsignal();
    if (this.net === undefined) {
      const env = this.environment === "staging"
        ? this.libsignal.Net.Environment.Staging
        : this.libsignal.Net.Environment.Production;
      this.net = new this.libsignal.Net.Net({ env, userAgent: SIGNAL_USER_AGENT });
    }
    return { mod: this.libsignal, net: this.net };
  }

  private trustRootKey(mod: LibsignalModule): LibsignalPublicKey {
    const raw = this.environment === "staging"
      ? Buffer.from(SIGNAL_UNIDENTIFIED_SENDER_TRUST_ROOT_STAGING, "hex")
      : Buffer.from(SIGNAL_UNIDENTIFIED_SENDER_TRUST_ROOT_PROD, "base64");
    return mod.PublicKey.deserialize(raw);
  }

  private buildProtocolStores(mod: LibsignalModule, account: PersistedAccount) {
    const identityKeyPair = mod.IdentityKeyPair.deserialize(Buffer.from(account.identityKeyPairBase64, "base64"));
    const sessionStore = {
      saveSession: (address: LibsignalProtocolAddress, record: LibsignalSessionRecord) => {
        const current = this.store.current();
        this.store.save({
          ...current,
          sessions: { ...current.sessions, [addressKey(address)]: Buffer.from(record.serialize()).toString("base64") },
        });
        return Promise.resolve();
      },
      getSession: (address: LibsignalProtocolAddress) => {
        const raw = this.store.current().sessions[addressKey(address)];
        return Promise.resolve(raw === undefined ? null : mod.SessionRecord.deserialize(Buffer.from(raw, "base64")));
      },
      getExistingSessions: (addresses: LibsignalProtocolAddress[]) => {
        const sessions = this.store.current().sessions;
        const found: LibsignalSessionRecord[] = [];
        for (const addr of addresses) {
          const raw = sessions[addressKey(addr)];
          if (raw !== undefined) found.push(mod.SessionRecord.deserialize(Buffer.from(raw, "base64")));
        }
        return Promise.resolve(found);
      },
    };
    const identityStore = {
      getIdentityKey: () => Promise.resolve(identityKeyPair.privateKey),
      getIdentityKeyPair: () => Promise.resolve(identityKeyPair),
      getLocalRegistrationId: () => Promise.resolve(account.registrationId),
      saveIdentity: (address: LibsignalProtocolAddress, key: LibsignalPublicKey) => {
        const encoded = Buffer.from(key.serialize()).toString("base64");
        const current = this.store.current();
        const prior = current.peerIdentities[addressKey(address)];
        this.store.save({
          ...current,
          peerIdentities: { ...current.peerIdentities, [addressKey(address)]: encoded },
        });
        return Promise.resolve(
          prior !== undefined && prior !== encoded
            ? mod.IdentityChange.ReplacedExisting
            : mod.IdentityChange.NewOrUnchanged,
        );
      },
      isTrustedIdentity: (address: LibsignalProtocolAddress, key: LibsignalPublicKey) => {
        const prior = this.store.current().peerIdentities[addressKey(address)];
        return Promise.resolve(prior === undefined || prior === Buffer.from(key.serialize()).toString("base64"));
      },
      getIdentity: (address: LibsignalProtocolAddress) => {
        const raw = this.store.current().peerIdentities[addressKey(address)];
        return Promise.resolve(raw === undefined ? null : mod.PublicKey.deserialize(Buffer.from(raw, "base64")));
      },
      recordReceivedIdentity: () => Promise.resolve(),
    };
    const preKeyStore = {
      savePreKey: (id: number, record: LibsignalSerializedRecord) => {
        const current = this.store.current();
        this.store.save({ ...current, preKeys: { ...current.preKeys, [String(id)]: Buffer.from(record.serialize()).toString("base64") } });
        return Promise.resolve();
      },
      getPreKey: (id: number) => {
        const raw = this.store.current().preKeys[String(id)];
        if (raw === undefined) return Promise.reject(new SignalError(404, "PREKEY_NOT_FOUND", `PreKey ${id} not found.`));
        return Promise.resolve(mod.PreKeyRecord.deserialize(Buffer.from(raw, "base64")));
      },
      removePreKey: (id: number) => {
        const current = this.store.current();
        const next = { ...current.preKeys };
        delete next[String(id)];
        this.store.save({ ...current, preKeys: next });
        return Promise.resolve();
      },
    };
    const signedPreKeyStore = {
      saveSignedPreKey: (id: number, record: LibsignalSerializedRecord) => {
        const current = this.store.current();
        this.store.save({ ...current, signedPreKeys: { ...current.signedPreKeys, [String(id)]: Buffer.from(record.serialize()).toString("base64") } });
        return Promise.resolve();
      },
      getSignedPreKey: (id: number) => {
        const raw = this.store.current().signedPreKeys[String(id)];
        if (raw === undefined) return Promise.reject(new SignalError(404, "SIGNED_PREKEY_NOT_FOUND", `SignedPreKey ${id} not found.`));
        return Promise.resolve(mod.SignedPreKeyRecord.deserialize(Buffer.from(raw, "base64")));
      },
    };
    const kyberPreKeyStore = {
      saveKyberPreKey: (id: number, record: LibsignalSerializedRecord) => {
        const current = this.store.current();
        this.store.save({ ...current, kyberPreKeys: { ...current.kyberPreKeys, [String(id)]: Buffer.from(record.serialize()).toString("base64") } });
        return Promise.resolve();
      },
      getKyberPreKey: (id: number) => {
        const raw = this.store.current().kyberPreKeys[String(id)];
        if (raw === undefined) return Promise.reject(new SignalError(404, "KYBER_PREKEY_NOT_FOUND", `KyberPreKey ${id} not found.`));
        return Promise.resolve(mod.KyberPreKeyRecord.deserialize(Buffer.from(raw, "base64")));
      },
      markKyberPreKeyUsed: () => Promise.resolve(),
    };
    return { sessionStore, identityStore, preKeyStore, signedPreKeyStore, kyberPreKeyStore };
  }

  private recordMessage(chatId: string, chatTitle: string, message: SignalMessage, aci: string | null, number: string | null): void {
    const current = this.store.current();
    const existingChat = current.chats[chatId];
    const priorMessages = current.messagesByChat[chatId] ?? [];
    if (priorMessages.some((entry) => entry.id === message.id)) return;
    const nextMessages = [...priorMessages, message].sort((a, b) => a.timestamp - b.timestamp).slice(-MAX_MESSAGES_PER_CHAT);
    const nextChat: SignalChat = {
      id: chatId,
      type: chatId.startsWith("group:") ? "group" : (existingChat?.type ?? "direct"),
      title: existingChat?.title ?? chatTitle,
      number: existingChat?.number ?? number,
      aci: existingChat?.aci ?? aci,
      lastMessage: message.text,
      lastMessageAt: Math.max(existingChat?.lastMessageAt ?? 0, message.timestamp),
      unreadCount: (existingChat?.unreadCount ?? 0) + (message.direction === "inbound" && !message.read ? 1 : 0),
    };
    this.store.save({
      ...current,
      chats: { ...current.chats, [chatId]: nextChat },
      messagesByChat: { ...current.messagesByChat, [chatId]: nextMessages },
      lastSyncAt: this.now(),
    });
  }

  private async decryptIncomingEnvelope(
    mod: LibsignalModule,
    account: PersistedAccount,
    env: ReturnType<typeof decodeSignalEnvelope>,
    serverTimestamp: number,
  ): Promise<{ readonly senderId: string; readonly plaintext: Uint8Array } | undefined> {
    if (env.content === undefined) return undefined;
    const stores = this.buildProtocolStores(mod, account);
    if (env.type === ENVELOPE_TYPE_UNIDENTIFIED_SENDER) {
      const result = await mod.sealedSenderDecryptMessage(
        env.content,
        this.trustRootKey(mod),
        env.timestamp > 0 ? env.timestamp : serverTimestamp,
        account.number,
        account.aci,
        account.deviceId,
        stores.sessionStore,
        stores.identityStore,
        stores.preKeyStore,
        stores.signedPreKeyStore,
        stores.kyberPreKeyStore,
      );
      return { senderId: result.senderUuid(), plaintext: result.message() };
    }
    if (env.sourceServiceId === undefined) return undefined;
    const remoteAddress = mod.ProtocolAddress.new(env.sourceServiceId, env.sourceDevice);
    const localAddress = mod.ProtocolAddress.new(account.aci, account.deviceId);
    if (env.type === ENVELOPE_TYPE_PREKEY_BUNDLE) {
      const plaintext = await mod.signalDecryptPreKey(
        mod.PreKeySignalMessage.deserialize(env.content),
        remoteAddress,
        localAddress,
        stores.sessionStore,
        stores.identityStore,
        stores.preKeyStore,
        stores.signedPreKeyStore,
        stores.kyberPreKeyStore,
      );
      return { senderId: env.sourceServiceId, plaintext };
    }
    if (env.type === ENVELOPE_TYPE_CIPHERTEXT) {
      const plaintext = await mod.signalDecrypt(
        mod.SignalMessage.deserialize(env.content),
        remoteAddress,
        localAddress,
        stores.sessionStore,
        stores.identityStore,
      );
      return { senderId: env.sourceServiceId, plaintext };
    }
    return undefined;
  }

  private async handleIncomingEnvelope(
    mod: LibsignalModule,
    account: PersistedAccount,
    envelopeBytes: Uint8Array,
    serverTimestamp: number,
    ack: LibsignalServerAck,
  ): Promise<void> {
    try {
      const env = decodeSignalEnvelope(envelopeBytes);
      const decrypted = await this.decryptIncomingEnvelope(mod, account, env, serverTimestamp);
      if (decrypted !== undefined) {
        const decoded = decodeSignalContent(decrypted.plaintext);
        if (decoded.dataMessage !== undefined) {
          const chatId = decoded.dataMessage.groupId ?? decrypted.senderId;
          const ts = decoded.dataMessage.timestamp ?? (env.timestamp > 0 ? env.timestamp : serverTimestamp);
          this.recordMessage(
            chatId,
            chatId,
            {
              id: env.serverGuid ?? `${decrypted.senderId}:${ts}`,
              chatId,
              senderId: decrypted.senderId,
              senderName: decrypted.senderId,
              direction: "inbound",
              text: decoded.dataMessage.body,
              timestamp: ts,
              read: false,
            },
            chatId.startsWith("group:") ? null : decrypted.senderId,
            null,
          );
        } else if (decoded.syncSentMessage !== undefined) {
          const dest = decoded.syncSentMessage.destinationServiceId ?? decoded.syncSentMessage.destinationE164 ?? account.aci;
          const ts = decoded.syncSentMessage.timestamp ?? serverTimestamp;
          this.recordMessage(
            dest,
            decoded.syncSentMessage.destinationE164 ?? dest,
            {
              id: env.serverGuid ?? `sync:${dest}:${ts}`,
              chatId: dest,
              senderId: account.aci,
              senderName: account.deviceName,
              direction: "outbound",
              text: decoded.syncSentMessage.body,
              timestamp: ts,
              read: true,
            },
            decoded.syncSentMessage.destinationServiceId ?? null,
            decoded.syncSentMessage.destinationE164 ?? null,
          );
        }
      }
      ack.send(200);
    } catch (error) {
      this.lastError = error instanceof Error ? error.message : "Failed to decrypt incoming Signal envelope.";
      ack.send(200);
    }
  }

  private async ensureChatConnected(signal?: AbortSignal): Promise<{
    readonly mod: LibsignalModule;
    readonly account: PersistedAccount;
    readonly chat: LibsignalAuthenticatedChat;
  }> {
    const account = this.store.current().account;
    if (account === null) {
      throw new SignalError(409, "NOT_LINKED", "Signal is not linked on this device.");
    }
    const { mod, net } = await this.ensureLibsignal();
    if (this.chatConn !== undefined && this.websocketConnected) {
      return { mod, account, chat: this.chatConn };
    }
    const username = account.deviceId === 1 ? account.aci : `${account.aci}.${account.deviceId}`;
    this.chatConn = await net.connectAuthenticatedChat(
      username,
      account.password,
      false,
      {
        onIncomingMessage: (envelope, timestamp, ack) => {
          void this.handleIncomingEnvelope(mod, account, envelope, timestamp, ack);
        },
        onQueueEmpty: () => {
          const current = this.store.current();
          this.store.save({ ...current, lastSyncAt: this.now() });
        },
        onConnectionInterrupted: (cause) => {
          this.websocketConnected = false;
          if (cause !== null && cause !== undefined) {
            this.lastError = cause instanceof Error ? cause.message : "Signal connection interrupted.";
          }
        },
      },
      signal === undefined ? undefined : { abortSignal: signal },
    );
    this.websocketConnected = true;
    this.lastError = null;
    return { mod, account, chat: this.chatConn };
  }

  getStatus(): Promise<SignalStatus> {
    const current = this.store.current();
    const chats = Object.values(current.chats);
    const unreadCount = chats.reduce((sum, chat) => sum + chat.unreadCount, 0);
    const account = current.account;
    const connected = account !== null;
    const state = connected ? "connected" : this.linking ? "linking" : this.lastError !== null ? "error" : "disconnected";
    return Promise.resolve({
      state,
      connected,
      linking: this.linking,
      aci: account?.aci ?? null,
      pni: account?.pni ?? null,
      number: account?.number ?? null,
      deviceId: account?.deviceId ?? null,
      deviceName: account?.deviceName ?? null,
      provisioningUri: this.linking ? this.provisioningUri : null,
      chatCount: chats.length,
      unreadCount,
      websocketConnected: this.websocketConnected,
      lastSyncAt: current.lastSyncAt,
      error: this.lastError,
    });
  }

  async startLink(options?: SignalLinkStartOptions, signal?: AbortSignal): Promise<SignalLinkStartResult> {
    const { mod, net } = await this.ensureLibsignal();
    if (this.provisioningConn !== undefined) {
      await this.provisioningConn.disconnect().catch(() => undefined);
      this.provisioningConn = undefined;
    }
    const deviceName = (options?.deviceName?.trim() ?? "") || SIGNAL_DEFAULT_DEVICE_NAME;
    const provPrivateKey = mod.PrivateKey.generate();
    const pubKeyBase64 = Buffer.from(provPrivateKey.getPublicKey().serialize()).toString("base64");
    const addressPromise = Promise.withResolvers<string>();
    this.linking = true;
    this.lastError = null;

    this.provisioningConn = await net.connectProvisioning(
      {
        onReceivedAddress: (address, ack) => {
          ack.send(200);
          addressPromise.resolve(address);
        },
        onReceivedEnvelope: (envelope, ack) => {
          void this.completeProvisioning(mod, net, provPrivateKey, deviceName, envelope, ack);
        },
        onConnectionInterrupted: (cause) => {
          if (this.linking) {
            this.linking = false;
            this.provisioningUri = null;
            const message = cause instanceof Error ? cause.message : "Signal provisioning connection interrupted.";
            this.lastError = message;
            addressPromise.reject(new SignalError(502, "PROVISIONING_INTERRUPTED", message));
          }
        },
      },
      signal === undefined ? undefined : { abortSignal: signal },
    );

    const provisioningUuid = await addressPromise.promise;
    const provisioningUri = `sgnl://linkdevice?uuid=${encodeURIComponent(provisioningUuid)}&pub_key=${encodeURIComponent(pubKeyBase64)}`;
    this.provisioningUri = provisioningUri;
    const timeoutMs = options?.timeoutMs !== undefined && options.timeoutMs > 0 ? options.timeoutMs : LINK_TTL_MS;
    return {
      state: "linking",
      provisioningUuid,
      provisioningUri,
      deviceName,
      expiresAt: this.now() + timeoutMs,
    };
  }

  private async completeProvisioning(
    mod: LibsignalModule,
    net: LibsignalNet,
    provPrivateKey: LibsignalPrivateKey,
    deviceName: string,
    envelope: Uint8Array,
    ack: LibsignalServerAck,
  ): Promise<void> {
    try {
      const decrypted = decryptProvisionEnvelopeWithKey(mod, provPrivateKey, envelope);
      const provision = decodeProvisionMessage(decrypted);
      const aciKeyPair = new mod.IdentityKeyPair(
        mod.PublicKey.deserialize(provision.aciIdentityKeyPublic),
        mod.PrivateKey.deserialize(provision.aciIdentityKeyPrivate),
      );
      const pniKeyPair = provision.pniIdentityKeyPublic !== undefined && provision.pniIdentityKeyPrivate !== undefined
        ? new mod.IdentityKeyPair(
            mod.PublicKey.deserialize(provision.pniIdentityKeyPublic),
            mod.PrivateKey.deserialize(provision.pniIdentityKeyPrivate),
          )
        : undefined;
      const nowMs = this.now();
      const registrationId = randomInt(1, 16380);
      const pniRegistrationId = randomInt(1, 16380);
      const password = randomBytes(18).toString("base64url");
      const aciKeys = generateSignedAndKyberPreKeys(mod, aciKeyPair.privateKey, 1, 1, nowMs);
      const pniKeys = pniKeyPair === undefined ? undefined : generateSignedAndKyberPreKeys(mod, pniKeyPair.privateKey, 2, 2, nowMs);

      const currentBeforeLink = this.store.current();
      const nextSignedPreKeys: Record<string, string> = {
        ...currentBeforeLink.signedPreKeys,
        "1": Buffer.from(aciKeys.signedRecord.serialize()).toString("base64"),
        ...(pniKeys === undefined ? {} : { "2": Buffer.from(pniKeys.signedRecord.serialize()).toString("base64") }),
      };
      const nextKyberPreKeys: Record<string, string> = {
        ...currentBeforeLink.kyberPreKeys,
        "1": Buffer.from(aciKeys.kyberRecord.serialize()).toString("base64"),
        ...(pniKeys === undefined ? {} : { "2": Buffer.from(pniKeys.kyberRecord.serialize()).toString("base64") }),
      };
      this.store.save({ ...currentBeforeLink, signedPreKeys: nextSignedPreKeys, kyberPreKeys: nextKyberPreKeys });

      let assignedDeviceId = 2;
      if (net.connectUnauthenticatedChat !== undefined) {
        const unauth = await net.connectUnauthenticatedChat({ onConnectionInterrupted: () => undefined });
        try {
          const authBasic = Buffer.from(`${provision.aci}:${password}`, "utf8").toString("base64");
          const payload = Buffer.from(
            JSON.stringify({
              verificationCode: provision.provisioningCode,
              accountAttributes: {
                signalingKey: null,
                registrationId,
                pniRegistrationId,
                voice: false,
                video: false,
                fetchesMessages: true,
                name: deviceName,
              },
              aciSignedPreKey: aciKeys.signedWire,
              aciPqLastResortPreKey: aciKeys.kyberWire,
              ...(pniKeys === undefined ? {} : {
                pniSignedPreKey: pniKeys.signedWire,
                pniPqLastResortPreKey: pniKeys.kyberWire,
              }),
            }),
            "utf8",
          );
          const response = await unauth.fetch({
            verb: "PUT",
            path: "/v1/devices/link",
            headers: [
              ["Authorization", `Basic ${authBasic}`],
              ["Content-Type", "application/json"],
            ],
            body: payload,
            timeoutMillis: 15_000,
          });
          if (response.status < 200 || response.status >= 300) {
            throw new SignalError(502, "SIGNAL_LINK_REJECTED", `Signal device link failed with HTTP ${response.status}.`);
          }
          if (response.body.length > 0) {
            const parsed = JSON.parse(Buffer.from(response.body).toString("utf8")) as { readonly deviceId?: unknown };
            if (typeof parsed.deviceId === "number" && Number.isInteger(parsed.deviceId) && parsed.deviceId >= 2) {
              assignedDeviceId = parsed.deviceId;
            }
          }
        } finally {
          await unauth.disconnect().catch(() => undefined);
        }
      }

      const account: PersistedAccount = {
        aci: provision.aci,
        pni: provision.pni ?? null,
        number: provision.number ?? null,
        deviceId: assignedDeviceId,
        deviceName,
        registrationId,
        pniRegistrationId,
        password,
        identityKeyPairBase64: Buffer.from(aciKeyPair.serialize()).toString("base64"),
        pniIdentityKeyPairBase64: pniKeyPair === undefined ? null : Buffer.from(pniKeyPair.serialize()).toString("base64"),
        linkedAt: nowMs,
      };
      const currentAfterLink = this.store.current();
      this.store.save({ ...currentAfterLink, account, lastSyncAt: nowMs });
      this.linking = false;
      this.provisioningUri = null;
      this.lastError = null;
      ack.send(200);
      await this.ensureChatConnected();
    } catch (error) {
      this.linking = false;
      this.lastError = error instanceof Error ? error.message : "Signal device linking failed.";
      ack.send(500);
    }
  }

  listChats(options?: SignalLimitOptions): Promise<readonly SignalChat[]> {
    const current = this.store.current();
    if (current.account === null) {
      return Promise.reject(new SignalError(409, "NOT_LINKED", "Signal is not linked on this device."));
    }
    const limit = clampLimit(options?.limit, SIGNAL_MAX_READ_LIMIT);
    const sorted = Object.values(current.chats).sort((a, b) => (b.lastMessageAt ?? 0) - (a.lastMessageAt ?? 0));
    return Promise.resolve(sorted.slice(0, limit));
  }

  getMessages(chatId: string, options?: SignalMessagesOptions): Promise<readonly SignalMessage[]> {
    const current = this.store.current();
    if (current.account === null) {
      return Promise.reject(new SignalError(409, "NOT_LINKED", "Signal is not linked on this device."));
    }
    const trimmed = chatId.trim();
    if (trimmed === "") return Promise.reject(new SignalError(400, "INVALID_ARGUMENT", "chatId is required."));
    const limit = clampLimit(options?.limit, SIGNAL_MAX_READ_LIMIT);
    const all = current.messagesByChat[trimmed] ?? [];
    const cutoff = options?.before !== undefined && Number.isFinite(options.before) ? options.before : undefined;
    const filtered = cutoff !== undefined ? all.filter((msg) => msg.timestamp < cutoff) : all;
    return Promise.resolve(filtered.slice(-limit));
  }

  searchMessages(query: string, options?: SignalLimitOptions): Promise<readonly SignalSearchResult[]> {
    const current = this.store.current();
    if (current.account === null) {
      return Promise.reject(new SignalError(409, "NOT_LINKED", "Signal is not linked on this device."));
    }
    const needle = query.trim().toLowerCase();
    if (needle === "") return Promise.reject(new SignalError(400, "INVALID_ARGUMENT", "Search query is required."));
    const limit = clampLimit(options?.limit, 25);
    const hits: SignalSearchResult[] = [];
    for (const [chatId, messages] of Object.entries(current.messagesByChat)) {
      const chatTitle = current.chats[chatId]?.title ?? chatId;
      for (const msg of messages) {
        if (msg.text.toLowerCase().includes(needle)) {
          hits.push({
            chatId,
            chatTitle,
            messageId: msg.id,
            senderId: msg.senderId,
            senderName: msg.senderName,
            text: msg.text,
            timestamp: msg.timestamp,
          });
        }
      }
    }
    hits.sort((a, b) => b.timestamp - a.timestamp);
    return Promise.resolve(hits.slice(0, limit));
  }

  private storedDevicesFor(mod: LibsignalModule, targetAci: string): Array<{ readonly deviceId: number; readonly registrationId: number }> {
    const prefix = `${targetAci}.`;
    const devices: Array<{ readonly deviceId: number; readonly registrationId: number }> = [];
    for (const [key, encoded] of Object.entries(this.store.current().sessions)) {
      if (!key.startsWith(prefix)) continue;
      const devId = Number(key.slice(prefix.length));
      if (!Number.isInteger(devId) || devId < 1 || devId > 127) continue;
      const record = mod.SessionRecord.deserialize(Buffer.from(encoded, "base64"));
      devices.push({ deviceId: devId, registrationId: record.remoteRegistrationId?.() ?? 0 });
    }
    return devices;
  }

  async sendMessage(chatId: string, text: string, signal?: AbortSignal): Promise<SignalSendResult> {
    const { chatId: trimmedChat, text: trimmedText } = requireSendInputs(chatId, text);
    const { mod, account, chat } = await this.ensureChatConnected(signal);
    const knownChat = this.store.current().chats[trimmedChat];
    const targetAci = knownChat?.aci ?? trimmedChat;
    const destination = mod.Aci.parseFromServiceIdString(targetAci);
    const stores = this.buildProtocolStores(mod, account);
    const localAddress = mod.ProtocolAddress.new(account.aci, account.deviceId);
    const timestamp = this.now();
    const padded = encodeSignalTextContent(trimmedText, timestamp);

    let targets = this.storedDevicesFor(mod, targetAci);
    if (targets.length === 0 && chat.getPreKeys !== undefined) {
      const fetched = await chat.getPreKeys(
        { target: destination, device: "all" },
        signal === undefined ? undefined : { abortSignal: signal },
      );
      targets = [];
      for (const bundle of fetched.preKeyBundles) {
        const deviceId = bundle.deviceId();
        const addr = mod.ProtocolAddress.new(targetAci, deviceId);
        await mod.processPreKeyBundle(bundle, addr, localAddress, stores.sessionStore, stores.identityStore);
        targets.push({ deviceId, registrationId: bundle.registrationId() });
      }
    }
    if (targets.length === 0) {
      throw new SignalError(502, "SIGNAL_NO_RECIPIENT_SESSION", `No Signal session or pre-key bundle is available for ${targetAci}.`);
    }
    const contents: Array<{ readonly deviceId: number; readonly registrationId: number; readonly contents: unknown }> = [];
    for (const target of targets) {
      const remoteAddr = mod.ProtocolAddress.new(targetAci, target.deviceId);
      const ciphertext = await mod.signalEncrypt(padded, remoteAddr, localAddress, stores.sessionStore, stores.identityStore);
      contents.push({ deviceId: target.deviceId, registrationId: target.registrationId, contents: ciphertext });
    }
    await chat.sendMessage({ destination, timestamp, contents, onlineOnly: false, urgent: true });
    const message: SignalMessage = {
      id: `out:${timestamp}:${randomUUID().slice(0, 8)}`,
      chatId: trimmedChat,
      senderId: account.aci,
      senderName: account.deviceName,
      direction: "outbound",
      text: trimmedText,
      timestamp,
      read: true,
    };
    this.recordMessage(trimmedChat, knownChat?.title ?? trimmedChat, message, targetAci, knownChat?.number ?? null);
    return { sent: true, message };
  }

  async disconnect(options?: SignalDisconnectOptions): Promise<SignalDisconnectResult> {
    const wipe = options?.wipe !== false;
    await this.dispose();
    this.store.clear(wipe);
    this.lastError = null;
    return { state: "disconnected", wiped: wipe };
  }

  async dispose(): Promise<void> {
    this.linking = false;
    this.provisioningUri = null;
    this.websocketConnected = false;
    if (this.provisioningConn !== undefined) {
      await this.provisioningConn.disconnect().catch(() => undefined);
      this.provisioningConn = undefined;
    }
    if (this.chatConn !== undefined) {
      await this.chatConn.disconnect().catch(() => undefined);
      this.chatConn = undefined;
    }
  }
}
