// spec/agent/index.md, "Story: Run Alpha's agent on the phone"
import { SignalError } from "./types.ts";

/** Decoded fields of a Signal `ProvisionEnvelope` protobuf carrying an encrypted `ProvisionMessage`. */
export interface DecodedProvisionEnvelope {
  readonly publicKey: Uint8Array;
  readonly body: Uint8Array;
}

/** Decoded fields of a Signal `ProvisionMessage` protobuf payload. */
export interface DecodedProvisionMessage {
  readonly aciIdentityKeyPublic: Uint8Array;
  readonly aciIdentityKeyPrivate: Uint8Array;
  readonly pniIdentityKeyPublic?: Uint8Array;
  readonly pniIdentityKeyPrivate?: Uint8Array;
  readonly number?: string;
  readonly aci: string;
  readonly pni?: string;
  readonly provisioningCode: string;
  readonly userAgent?: string;
  readonly profileKey?: Uint8Array;
}

/** Decoded fields of an incoming Signal service `Envelope` protobuf. */
export interface DecodedSignalEnvelope {
  readonly type: number;
  readonly sourceServiceId?: string;
  readonly sourceDevice: number;
  readonly timestamp: number;
  readonly content?: Uint8Array;
  readonly serverGuid?: string;
}

/** Decoded text payload extracted from a Signal `Content` protobuf. */
export interface DecodedSignalContent {
  readonly dataMessage?: {
    readonly body: string;
    readonly timestamp?: number;
    readonly groupId?: string;
  };
  readonly syncSentMessage?: {
    readonly destinationServiceId?: string;
    readonly destinationE164?: string;
    readonly timestamp?: number;
    readonly body: string;
  };
}

interface ProtoField {
  readonly fieldNumber: number;
  readonly wireType: number;
  readonly value: bigint | Uint8Array;
}

function readVarint(bytes: Uint8Array, offset: number): { readonly value: bigint; readonly next: number } {
  let result = 0n;
  let shift = 0n;
  let cursor = offset;
  while (cursor < bytes.length) {
    const byte = bytes[cursor] ?? 0;
    result |= BigInt(byte & 0x7f) << shift;
    cursor += 1;
    if ((byte & 0x80) === 0) return { value: result, next: cursor };
    shift += 7n;
    if (shift > 63n) throw new SignalError(400, "SIGNAL_MALFORMED_PROTO", "Protobuf varint overflow.");
  }
  throw new SignalError(400, "SIGNAL_MALFORMED_PROTO", "Truncated protobuf varint.");
}

function decodeFields(bytes: Uint8Array): readonly ProtoField[] {
  const fields: ProtoField[] = [];
  let cursor = 0;
  while (cursor < bytes.length) {
    const tag = readVarint(bytes, cursor);
    cursor = tag.next;
    const fieldNumber = Number(tag.value >> 3n);
    const wireType = Number(tag.value & 0x7n);
    if (fieldNumber <= 0) throw new SignalError(400, "SIGNAL_MALFORMED_PROTO", "Invalid protobuf field number.");
    if (wireType === 0) {
      const value = readVarint(bytes, cursor);
      cursor = value.next;
      fields.push({ fieldNumber, wireType, value: value.value });
    } else if (wireType === 1) {
      if (cursor + 8 > bytes.length) throw new SignalError(400, "SIGNAL_MALFORMED_PROTO", "Truncated 64-bit protobuf field.");
      let val = 0n;
      for (let i = 0; i < 8; i += 1) val |= BigInt(bytes[cursor + i] ?? 0) << BigInt(i * 8);
      cursor += 8;
      fields.push({ fieldNumber, wireType, value: val });
    } else if (wireType === 2) {
      const len = readVarint(bytes, cursor);
      const length = Number(len.value);
      cursor = len.next;
      if (!Number.isSafeInteger(length) || length < 0 || cursor + length > bytes.length) {
        throw new SignalError(400, "SIGNAL_MALFORMED_PROTO", "Truncated length-delimited protobuf field.");
      }
      fields.push({ fieldNumber, wireType, value: bytes.slice(cursor, cursor + length) });
      cursor += length;
    } else if (wireType === 5) {
      if (cursor + 4 > bytes.length) throw new SignalError(400, "SIGNAL_MALFORMED_PROTO", "Truncated 32-bit protobuf field.");
      let val = 0n;
      for (let i = 0; i < 4; i += 1) val |= BigInt(bytes[cursor + i] ?? 0) << BigInt(i * 8);
      cursor += 4;
      fields.push({ fieldNumber, wireType, value: val });
    } else {
      throw new SignalError(400, "SIGNAL_MALFORMED_PROTO", `Unsupported protobuf wire type ${wireType}.`);
    }
  }
  return fields;
}

function encodeVarint(value: bigint): number[] {
  if (value < 0n) throw new SignalError(400, "SIGNAL_MALFORMED_PROTO", "Negative varint not supported.");
  const out: number[] = [];
  let remaining = value;
  while (remaining >= 0x80n) {
    out.push(Number((remaining & 0x7fn) | 0x80n));
    remaining >>= 7n;
  }
  out.push(Number(remaining));
  return out;
}

function encodeVarintField(fieldNumber: number, value: number | bigint): number[] {
  return [...encodeVarint(BigInt(fieldNumber) << 3n), ...encodeVarint(BigInt(value))];
}

function encodeBytesField(fieldNumber: number, payload: Uint8Array): number[] {
  return [...encodeVarint((BigInt(fieldNumber) << 3n) | 2n), ...encodeVarint(BigInt(payload.length)), ...payload];
}

function encodeStringField(fieldNumber: number, value: string): number[] {
  return encodeBytesField(fieldNumber, new TextEncoder().encode(value));
}

const utf8Decoder = new TextDecoder("utf-8", { fatal: false });

function bytesOf(field: ProtoField): Uint8Array | undefined {
  return field.value instanceof Uint8Array ? field.value : undefined;
}

function stringOf(field: ProtoField): string | undefined {
  const raw = bytesOf(field);
  return raw === undefined ? undefined : utf8Decoder.decode(raw);
}

function numberOf(field: ProtoField): number | undefined {
  return typeof field.value === "bigint" ? Number(field.value) : undefined;
}

/** Decode a Signal `ProvisionEnvelope` protobuf wrapping an encrypted `ProvisionMessage`. */
export function decodeProvisionEnvelope(bytes: Uint8Array): DecodedProvisionEnvelope {
  let publicKey: Uint8Array | undefined;
  let body: Uint8Array | undefined;
  for (const field of decodeFields(bytes)) {
    if (field.fieldNumber === 1) publicKey = bytesOf(field);
    else if (field.fieldNumber === 2) body = bytesOf(field);
  }
  if (publicKey === undefined || publicKey.length === 0 || body === undefined || body.length === 0) {
    throw new SignalError(400, "SIGNAL_INVALID_PROVISION_ENVELOPE", "ProvisionEnvelope is missing publicKey or body.");
  }
  return { publicKey, body };
}

/** Encode a Signal `ProvisionEnvelope` protobuf. */
export function encodeProvisionEnvelope(input: DecodedProvisionEnvelope): Uint8Array {
  return Uint8Array.from([
    ...encodeBytesField(1, input.publicKey),
    ...encodeBytesField(2, input.body),
  ]);
}

/** Decode a decrypted Signal `ProvisionMessage` protobuf received from the primary device. */
export function decodeProvisionMessage(bytes: Uint8Array): DecodedProvisionMessage {
  let aciIdentityKeyPublic: Uint8Array | undefined;
  let aciIdentityKeyPrivate: Uint8Array | undefined;
  let pniIdentityKeyPublic: Uint8Array | undefined;
  let pniIdentityKeyPrivate: Uint8Array | undefined;
  let number: string | undefined;
  let aci: string | undefined;
  let pni: string | undefined;
  let provisioningCode: string | undefined;
  let userAgent: string | undefined;
  let profileKey: Uint8Array | undefined;

  for (const field of decodeFields(bytes)) {
    if (field.fieldNumber === 1) aciIdentityKeyPublic = bytesOf(field);
    else if (field.fieldNumber === 2) aciIdentityKeyPrivate = bytesOf(field);
    else if (field.fieldNumber === 3) number = stringOf(field);
    else if (field.fieldNumber === 4) provisioningCode = stringOf(field);
    else if (field.fieldNumber === 5) userAgent = stringOf(field);
    else if (field.fieldNumber === 6) profileKey = bytesOf(field);
    else if (field.fieldNumber === 8) aci = stringOf(field);
    else if (field.fieldNumber === 10) pni = stringOf(field);
    else if (field.fieldNumber === 11) pniIdentityKeyPublic = bytesOf(field);
    else if (field.fieldNumber === 12) pniIdentityKeyPrivate = bytesOf(field);
  }
  if (aciIdentityKeyPublic === undefined || aciIdentityKeyPrivate === undefined || aci === undefined || aci.trim() === "" || provisioningCode === undefined || provisioningCode.trim() === "") {
    throw new SignalError(400, "SIGNAL_INVALID_PROVISION_MESSAGE", "ProvisionMessage is missing required identity, ACI, or provisioning code.");
  }
  return {
    aciIdentityKeyPublic,
    aciIdentityKeyPrivate,
    ...(pniIdentityKeyPublic === undefined ? {} : { pniIdentityKeyPublic }),
    ...(pniIdentityKeyPrivate === undefined ? {} : { pniIdentityKeyPrivate }),
    ...(number === undefined || number === "" ? {} : { number }),
    aci: aci.trim(),
    ...(pni === undefined || pni === "" ? {} : { pni: pni.trim() }),
    provisioningCode: provisioningCode.trim(),
    ...(userAgent === undefined ? {} : { userAgent }),
    ...(profileKey === undefined ? {} : { profileKey }),
  };
}

/** Encode a Signal `ProvisionMessage` protobuf (used for round-trip verification and provisioning tests). */
export function encodeProvisionMessage(input: DecodedProvisionMessage): Uint8Array {
  const out: number[] = [
    ...encodeBytesField(1, input.aciIdentityKeyPublic),
    ...encodeBytesField(2, input.aciIdentityKeyPrivate),
    ...(input.number === undefined ? [] : encodeStringField(3, input.number)),
    ...encodeStringField(4, input.provisioningCode),
    ...(input.userAgent === undefined ? [] : encodeStringField(5, input.userAgent)),
    ...(input.profileKey === undefined ? [] : encodeBytesField(6, input.profileKey)),
    ...encodeStringField(8, input.aci),
    ...(input.pni === undefined ? [] : encodeStringField(10, input.pni)),
    ...(input.pniIdentityKeyPublic === undefined ? [] : encodeBytesField(11, input.pniIdentityKeyPublic)),
    ...(input.pniIdentityKeyPrivate === undefined ? [] : encodeBytesField(12, input.pniIdentityKeyPrivate)),
  ];
  return Uint8Array.from(out);
}

/** Decode an incoming Signal WebSocket `Envelope` protobuf. */
export function decodeSignalEnvelope(bytes: Uint8Array): DecodedSignalEnvelope {
  let type = 0;
  let sourceServiceId: string | undefined;
  let sourceDevice = 1;
  let timestamp = 0;
  let content: Uint8Array | undefined;
  let serverGuid: string | undefined;

  for (const field of decodeFields(bytes)) {
    if (field.fieldNumber === 1) type = numberOf(field) ?? 0;
    else if (field.fieldNumber === 5) timestamp = numberOf(field) ?? 0;
    else if (field.fieldNumber === 7) sourceDevice = numberOf(field) ?? 1;
    else if (field.fieldNumber === 8) content = bytesOf(field);
    else if (field.fieldNumber === 9) serverGuid = stringOf(field);
    else if (field.fieldNumber === 11) sourceServiceId = stringOf(field);
  }
  return {
    type,
    ...(sourceServiceId === undefined ? {} : { sourceServiceId }),
    sourceDevice,
    timestamp,
    ...(content === undefined ? {} : { content }),
    ...(serverGuid === undefined ? {} : { serverGuid }),
  };
}

/** Encode a Signal `Envelope` protobuf. */
export function encodeSignalEnvelope(input: DecodedSignalEnvelope): Uint8Array {
  const out: number[] = [
    ...encodeVarintField(1, input.type),
    ...encodeVarintField(5, input.timestamp),
    ...encodeVarintField(7, input.sourceDevice),
    ...(input.content === undefined ? [] : encodeBytesField(8, input.content)),
    ...(input.serverGuid === undefined ? [] : encodeStringField(9, input.serverGuid)),
    ...(input.sourceServiceId === undefined ? [] : encodeStringField(11, input.sourceServiceId)),
  ];
  return Uint8Array.from(out);
}

/** Apply Signal's standard ISO 7816-4 padded plaintext framing (160-byte bucket alignment). */
export function padSignalPlaintext(plaintext: Uint8Array): Uint8Array {
  const paddedLength = Math.floor((plaintext.length + 1) / 160 + 1) * 160 - 1;
  const padded = new Uint8Array(paddedLength);
  padded.set(plaintext, 0);
  padded[plaintext.length] = 0x80;
  return padded;
}

/** Strip Signal's standard ISO 7816-4 plaintext padding (`0x80` followed by trailing zeroes). */
export function unpadSignalPlaintext(padded: Uint8Array): Uint8Array {
  for (let i = padded.length - 1; i >= 0; i -= 1) {
    const byte = padded[i];
    if (byte === 0x80) return padded.slice(0, i);
    if (byte !== 0x00) break;
  }
  return padded;
}

/** Encode a Signal `Content { dataMessage { body, timestamp } }` payload ready for encryption. */
export function encodeSignalTextContent(body: string, timestamp: number): Uint8Array {
  const dataMessage = Uint8Array.from([
    ...encodeStringField(1, body),
    ...encodeVarintField(7, timestamp),
  ]);
  const content = Uint8Array.from(encodeBytesField(1, dataMessage));
  return padSignalPlaintext(content);
}

function decodeDataMessage(bytes: Uint8Array): { readonly body: string; readonly timestamp?: number; readonly groupId?: string } | undefined {
  let body = "";
  let timestamp: number | undefined;
  let groupId: string | undefined;
  for (const field of decodeFields(bytes)) {
    if (field.fieldNumber === 1) body = stringOf(field) ?? "";
    else if (field.fieldNumber === 7) timestamp = numberOf(field);
    else if (field.fieldNumber === 15) {
      const groupBytes = bytesOf(field);
      if (groupBytes !== undefined) {
        for (const inner of decodeFields(groupBytes)) {
          if (inner.fieldNumber === 1) {
            const masterKey = bytesOf(inner);
            if (masterKey !== undefined) groupId = `group:${Buffer.from(masterKey).toString("base64url")}`;
          }
        }
      }
    }
  }
  if (body === "") return undefined;
  return {
    body,
    ...(timestamp === undefined ? {} : { timestamp }),
    ...(groupId === undefined ? {} : { groupId }),
  };
}

function decodeSyncSent(bytes: Uint8Array): DecodedSignalContent["syncSentMessage"] | undefined {
  let destinationE164: string | undefined;
  let destinationServiceId: string | undefined;
  let timestamp: number | undefined;
  let body = "";
  for (const field of decodeFields(bytes)) {
    if (field.fieldNumber === 1) destinationE164 = stringOf(field);
    else if (field.fieldNumber === 2) timestamp = numberOf(field);
    else if (field.fieldNumber === 3) {
      const messageBytes = bytesOf(field);
      if (messageBytes !== undefined) {
        const parsed = decodeDataMessage(messageBytes);
        if (parsed !== undefined) body = parsed.body;
      }
    } else if (field.fieldNumber === 7) destinationServiceId = stringOf(field);
  }
  if (body === "") return undefined;
  return {
    ...(destinationServiceId === undefined ? {} : { destinationServiceId }),
    ...(destinationE164 === undefined ? {} : { destinationE164 }),
    ...(timestamp === undefined ? {} : { timestamp }),
    body,
  };
}

/** Decode a padded or unpadded decrypted Signal `Content` protobuf. */
export function decodeSignalContent(paddedBytes: Uint8Array): DecodedSignalContent {
  const bytes = unpadSignalPlaintext(paddedBytes);
  let dataMessage: DecodedSignalContent["dataMessage"];
  let syncSentMessage: DecodedSignalContent["syncSentMessage"];

  for (const field of decodeFields(bytes)) {
    if (field.fieldNumber === 1) {
      const raw = bytesOf(field);
      if (raw !== undefined) dataMessage = decodeDataMessage(raw);
    } else if (field.fieldNumber === 2) {
      const raw = bytesOf(field);
      if (raw !== undefined) {
        for (const syncField of decodeFields(raw)) {
          if (syncField.fieldNumber === 1) {
            const sentRaw = bytesOf(syncField);
            if (sentRaw !== undefined) syncSentMessage = decodeSyncSent(sentRaw);
          }
        }
      }
    }
  }
  return {
    ...(dataMessage === undefined ? {} : { dataMessage }),
    ...(syncSentMessage === undefined ? {} : { syncSentMessage }),
  };
}
