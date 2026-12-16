// spec/app/photos/index.md, "A pending saved copy is checked once instead of forgotten"
import { EditReceipt, type EditOperationId, type PhotosClient } from "@elizaos/os-bridges";
import { Schema } from "effect";
import { pendingCopyCleared, type PendingOutcome } from "../../gen/app__photos.ts";

/** Storage key for the operation id of a pending saved-copy request. */
const PENDING_COPY_KEY = "alpha.photos.pending-copy.v1";
const OPERATION_ID = /^[-\w]{1,200}$/;

/** The stored pending saved-copy operation id, or undefined when none is stored or invalid. @throws {never} */
export function pendingCopyId(): string | undefined {
  try {
    const raw = globalThis.localStorage?.getItem(PENDING_COPY_KEY) ?? null;
    return raw !== null && OPERATION_ID.test(raw) ? raw : undefined;
  } catch {
    return undefined;
  }
}

/** Removes the stored record of `token`, only while it still names that request. @throws {never} */
export function forgetPendingCopy(token: string): void {
  try {
    if (globalThis.localStorage?.getItem(PENDING_COPY_KEY) === token) globalThis.localStorage.removeItem(PENDING_COPY_KEY);
  } catch {
    return;
  }
}

function editOperation(raw: string): EditOperationId | undefined {
  const decoded = Schema.decodeUnknownOption(EditReceipt)({ status: "unknown", operationId: raw });
  return decoded._tag === "Some" ? decoded.value.operationId : undefined;
}

let active: { readonly phone: PhotosClient; readonly token: string; readonly run: Promise<PendingOutcome> } | undefined;

/**
 * Checks a pending saved-copy operation on the phone, never saving again, and clears
 * `alpha.photos.pending-copy.v1` only once the phone settles it.
 */
export function checkPendingCopy(phone: PhotosClient): Promise<PendingOutcome> {
  const token = pendingCopyId();
  if (token === undefined) return Promise.resolve("PendingUnknown");
  const operationId = editOperation(token);
  if (operationId === undefined) return Promise.resolve("PendingUnknown");
  if (active?.phone === phone && active.token === token) return active.run;
  const run = (async (): Promise<PendingOutcome> => {
    let outcome: PendingOutcome = "PendingUnknown";
    try {
      const reply = await phone.editResult(operationId);
      if (reply.status === "saved") outcome = "PendingSaved";
      else if (reply.status !== "unknown" && reply.status !== "incomplete") outcome = "PendingGone";
    } catch {
      outcome = "PendingUnknown";
    }
    if (pendingCopyCleared(true, outcome)) forgetPendingCopy(token);
    return outcome;
  })().finally(() => {
    if (active?.phone === phone && active.token === token) active = undefined;
  });
  active = { phone, token, run };
  return run;
}
