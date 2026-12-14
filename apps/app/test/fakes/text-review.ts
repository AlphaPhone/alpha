import type { DeviceOperation, JournalEntry } from "@elizaos/agent";
import type { WorkflowDeviceBinding } from "@elizaos/plugin-workflow-client";
import { Schema } from "effect";
import { type Faked, plugin } from "./phone.ts";
import { readJsonBody, type Answering, type Route } from "./routes.ts";

const enrollmentId = "this-phones-enrollment";
const key = "a".repeat(64);
const attemptId = "device-attempt-1";

type Sms = Extract<DeviceOperation, { type: "sms_send" }>;
type ReviewOperation = Extract<DeviceOperation, { type: "contact_create" | "sms_send" | "sms_compose" | "sms_reply_selected" | "sms_latest_sender" | "messages_read_selected" | "messages_read_recent" | "calls_read_recent" | "voicemail_read_selected" | "voicemail_delete_selected" | "files_filter" | "files_open" | "files_move" | "files_share" | "files_trash" | "files_folder_create" | "browser_navigate" | "browser_search" | "browser_tab_new" | "browser_tab_switch" | "browser_tab_close" | "browser_tabs_show" | "browser_find" | "browser_history" | "photos_share" | "photos_album_create" | "camera_capture_photo" | "calendar_availability" | "calendar_read_day" | "calendar_edit_local" | "create_note" | "post_notification" | "speak_text" | "screen_press" | "screen_fill" | "system_volume" | "system_appearance" | "system_text_size"
  | "notes_move" | "notes_folder_create" | "notes_restore"
  | "phone_keypad" | "phone_dial" | "phone_call"
  | "calendar_create_local" | "calendar_read_next" | "calendar_create" | "calendar_read_selected" | "calendar_update" | "calendar_delete" | "calendar_named" | "read_calendar_range"
  | "photos_filter" | "photos_open" | "photo_library_search" | "photo_library_inspect" | "photo_library_select" | "photo_library_review" }>;
interface ReadOrigin { readonly version: 1; readonly requestId: string; readonly conversationId: string; readonly inReplyTo: string }

type Confirmation = Pick<Sms, "recipients" | "body" | "subscriptionId"> & { operationId: string; confirm(): void };

export function textReview(agentId: string, id: string, operation: ReviewOperation, requestMessageId?: string) {
  return {
    agentId,
    proposal: {
      id, digest: "b".repeat(64), state: "pending", expiresAt: new Date(Date.now() + 60_000).toISOString(),
      payload: { installationId: agentId, enrollmentId, operation, requestMessageId },
    },
    cameraLibraryId: false,
    acceptsWorkflowRegistration: false,
    extraCapabilities: [] as string[],
    attemptId,
    workflow: undefined as { binding: WorkflowDeviceBinding; offered(): boolean; answered?(): void } | undefined,
    pendingReads: 0,
    /** While set, each read of the pending proposals waits for it. */
    proposalsGate: undefined as Promise<void> | undefined,
    readOrigin: undefined as ReadOrigin | undefined,
    senderReads: [] as boolean[],
    completions: [] as unknown[],
    completionReply: "The reviewed read answered the original request.",
    journal: new Map<string, JournalEntry>(),
    confirmations: [] as Confirmation[],
    decisions: [] as string[],
    rejections: [] as string[],
    decisionGate: undefined as Promise<void> | undefined,
    claims: [] as string[],
    receipts: [] as unknown[],
    /** Further pending proposals the resident lists after this one, each decided, claimed and answered as this one is. */
    others: [] as { id: string; digest: string; state: string; expiresAt: string; payload: { installationId: string; enrollmentId: string; operation: ReviewOperation | DeviceOperation; requestMessageId?: string } }[],
  };
}

/** One more pending proposal of `review`'s enrollment, listed for review beside it. */
export function alsoPending(review: TextReviewScene, id: string, operation: DeviceOperation, requestMessageId?: string) {
  review.others.push({ id, digest: (review.others.length + 1).toString(16).padStart(64, "c"), state: "pending", expiresAt: review.proposal.expiresAt,
    payload: { installationId: review.agentId, enrollmentId, operation, requestMessageId } });
}

export type TextReviewScene = ReturnType<typeof textReview>;

/**
 * eliza's grounding of the Browser open the owner's whole `message` asked for: bound to that message, to run at once, only on a
 * turn that declared `browser.open-direct.v1`, and otherwise kept for the owner's review (eliza's spec/agent/deviceActions/index.md,
 * "A proposal carries the owner's message only for a live turn that asked for it directly, so otherwise the phone shows its card").
 */
export function askedPage(review: TextReviewScene, message: string, capabilities: readonly string[]): readonly unknown[] {
  const direct = capabilities.includes("browser.open-direct.v1");
  review.proposal.payload.requestMessageId = direct ? message : undefined;
  return [{ action: "PROPOSE_DEVICE_ACTION", data: direct
    ? { proposalId: review.proposal.id, state: "pending", executed: false, approvalRequired: false, awaitingDeviceExecution: true, directRequest: true }
    : { proposalId: review.proposal.id, state: "pending", executed: false, approvalRequired: true, awaitingUserInput: true } }];
}

/** Simulate native enrollment before handing a real resident turn to the screen-only worker. */
export async function enrollCorePhone(agent: Answering) {
  const base = "http://agent.phone/api/client-devices";
  const offered = await agent(new Request(base + "/capabilities"));
  const { agentId, deviceActions } = Schema.decodeUnknownSync(Schema.Struct({
    agentId: Schema.NonEmptyString,
    deviceActions: Schema.Struct({ capabilities: Schema.Array(Schema.String) }),
  }))(await offered.json());
  const ordinary = ["notes.organize.v1", "system.controls.v1"].filter((name) => deviceActions.capabilities.includes(name));
  if (!offered.ok || !deviceActions.capabilities.includes("screen.control.v1") || ordinary.length === 0) {
    throw new Error("Missing native phone capabilities");
  }
  const registered = await agent(new Request(base + "/register", {
    method: "POST",
    headers: { "content-type": "application/json", "x-eliza-device-id": agentId, "x-eliza-device-key": key,
      "x-eliza-device-capabilities": ordinary.join(",") },
    body: JSON.stringify({ label: "Alpha Phone", capabilities: [...ordinary, "screen.control.v1"] }),
  }));
  if (registered.status !== 200) throw new Error("Native phone enrollment failed");
  await registered.text();
}

export const textReviewEnrollment: Faked = plugin<{
  enrollmentKey(input: { slot: string }): Promise<{ key: string }>;
  authority(): Promise<{ active: boolean }>;
}>(() => ({ enrollmentKey: () => Promise.resolve({ key }), authority: () => Promise.resolve({ active: true }) }));

/** The resident lists and settles only this enrolled phone's exact proposal. */
export function textReviewRoute(review: TextReviewScene, subjectUserId: string): Route {
  const { agentId, proposal } = review;
  const operation = proposal.payload.operation;
  const files = ["files.browser.v1", "files.shown-target.v1"];
  const notes = ["notes.organize.v1"];
  const calendar = ["calendar.local-event.v1", "calendar.create.v1", "calendar.next-read.v1", "calendar.named-read.v1", "device.named-target.v1"];
  const photos = ["photos.library.v1", "photos.view.v1"];
  const baseCapabilities = {
    contact_create: ["contacts.draft.v1"],
    sms_send: ["sms.send.v1"],
    sms_compose: ["sms.compose.v1", "sms.compose.v2"],
    sms_reply_selected: ["sms.compose.v1"],
    sms_latest_sender: ["includeAddress" in operation ? "sms.latest-sender.v2" : "sms.latest-sender.v1"],
    messages_read_selected: ["messages.read.v1"],
    messages_read_recent: ["messages.recent-read.v1"],
    calls_read_recent: ["calls.recent-read.v1"],
    voicemail_read_selected: ["voicemail.read.v1"],
    voicemail_delete_selected: ["voicemail.delete.v1"],
    phone_keypad: ["phone.keypad.v1"],
    phone_dial: ["phone.dial.v1"],
    phone_call: ["phone.call.v1"],
    files_filter: files,
    files_open: files,
    files_move: files,
    files_share: files,
    files_trash: files,
    files_folder_create: files,
    browser_navigate: [...files, "browser.open-direct.v1"],
    browser_search: [...files, "browser.search.v1"],
    browser_tab_new: [...files, "browser.tabs.v1"],
    browser_tab_switch: [...files, "browser.tabs.v1"],
    browser_tab_close: [...files, "browser.tabs.v1"],
    browser_tabs_show: [...files, "browser.tabs.show.v1"],
    browser_find: [...files, "browser.find.v1"],
    browser_history: [...files, "browser.history.v1"],
    photos_share: ["photos.library.v1", "photos.view.v1", ...("selected" in operation && operation.selected ? ["photos.view-selected.v1"] : [])],
    photos_album_create: ["photos.library.v1", "photos.view.v1", ...("selected" in operation && operation.selected ? ["photos.view-selected.v1"] : [])],
    camera_capture_photo: ["camera.capture-photo.v1", ...(review.cameraLibraryId ? ["camera.capture-library-id.v1"] : [])],
    calendar_availability: ["calendar.availability-read.v1"],
    calendar_read_day: ["calendar.day-read.v1"],
    calendar_edit_local: ["calendar.edit-draft.v1"],
    calendar_create_local: ["calendar.draft.v1"],
    create_note: files,
    post_notification: files,
    speak_text: files,
    screen_press: ["screen.control.v1"],
    screen_fill: ["screen.control.v1"],
    system_volume: ["system.controls.v1"],
    system_appearance: ["system.controls.v1"],
    system_text_size: ["system.controls.v1"],
    notes_move: notes,
    notes_folder_create: notes,
    notes_restore: notes,
    calendar_read_next: calendar,
    calendar_create: calendar,
    calendar_read_selected: calendar,
    calendar_update: calendar,
    calendar_delete: calendar,
    calendar_named: calendar,
    read_calendar_range: calendar,
    photos_filter: photos,
    photos_open: photos,
    photo_library_search: photos,
    photo_library_inspect: photos,
    photo_library_select: photos,
    photo_library_review: photos,
  }[operation.type];
  const capabilities = [...new Set([...baseCapabilities, ...review.extraCapabilities])];
  const prefix = "/api/client-devices/";
  const reject = (status: number) => Response.json({ error: "review refused" }, { status });
  return (request, url) => {
    const path = url.pathname;
    if (!path.startsWith(prefix)) return undefined;
    const resource = path.slice(prefix.length);
    if (request.method === "GET" && resource === "capabilities") {
      return Response.json({ protocol: 1, agentId, identityId: subjectUserId, deviceActions: { protocol: 1, capabilities } });
    }
    const declared = new Set(request.headers.get("x-eliza-device-capabilities")?.split(",").filter((name) => name !== "") ?? []);
    if (request.headers.get("x-eliza-device-id") !== agentId || request.headers.get("x-eliza-device-key") !== key
      || declared.size !== capabilities.length || capabilities.some((name) => !declared.has(name))) return reject(401);
    if (request.method === "GET" && resource === "context") {
      return Response.json({ agentId, installationId: agentId, enrollmentId, subjectUserId });
    }
    if (request.method === "POST" && resource === "register" && (review.workflow !== undefined || review.acceptsWorkflowRegistration)) {
      return readJsonBody(request).then((body) => typeof body.workflowProtocol === "number" && [1, 2, 3, 5].includes(body.workflowProtocol)
        ? Response.json({ installationId: agentId, enrollmentId }) : reject(409));
    }
    if (request.method === "GET" && resource === "proposals") {
      review.pendingReads += 1;
      const listed = (): Response => {
        if (review.workflow !== undefined && !review.workflow.offered()) return Response.json({ proposals: [] });
        const payload = { ...proposal.payload, ...(review.workflow === undefined ? {} : { workflow: review.workflow.binding }) };
        const execution = ["executing", "reconciliation_required", "done"].includes(proposal.state) ? { attemptId } : undefined;
        const origin = review.readOrigin === undefined ? {} : { readReplyOrigin: review.readOrigin };
        const others = review.others.map((one) => ({ ...one, ...origin, ...(["executing", "reconciliation_required", "done"].includes(one.state) ? { execution: { attemptId } } : {}) }));
        return Response.json({ proposals: [{ ...proposal, payload, execution, ...origin }, ...others] });
      };
      return review.proposalsGate === undefined ? listed() : review.proposalsGate.then(listed);
    }
    const target = request.method === "POST" ? [proposal, ...review.others].find((one) => resource.startsWith(`proposals/${one.id}/`)) : undefined;
    if (target === undefined) return reject(404);
    const step = resource.split("/").at(-1);
    return readJsonBody(request).then(async (body) => {
      if (body.digest !== target.digest) return reject(409);
      if (step === "decision" && target.state === "pending" && body.decision === "approve") {
        review.decisions.push(target.id);
        target.state = "approved";
        return Response.json({ digest: target.digest, proposal: target });
      }
      if (step === "decision" && target.state === "pending" && body.decision === "reject") {
        review.rejections.push(target.id);
        await review.decisionGate;
        target.state = "rejected";
        return Response.json({ digest: target.digest, proposal: target });
      }
      if (step === "claim" && target.state === "approved") {
        review.claims.push(target.id);
        target.state = "executing";
        return Response.json({ digest: target.digest, proposal: { ...target, execution: { attemptId } } });
      }
      if (step === "receipt" && target.state === "executing" && body.attemptId === attemptId) {
        review.receipts.push(body.receipt);
        target.state = typeof body.receipt === "object" && body.receipt !== null && "outcome" in body.receipt && body.receipt.outcome === "unknown"
          ? "reconciliation_required" : "done";
        if (target === proposal) review.workflow?.answered?.();
        return Response.json({ digest: target.digest, proposal: target });
      }
      const origin = review.readOrigin;
      if (step === "read-completion" && target.state === "done" && origin !== undefined && body.version === origin.version
        && body.proposalId === target.id && body.attemptId === attemptId && body.requestId === origin.requestId
        && body.conversationId === origin.conversationId && body.inReplyTo === origin.inReplyTo
        && review.journal.get(target.id)?.acknowledged === true) {
        review.completions.push(body);
        return Response.json({ reply: { ...origin, messageId: `${target.id}-answer`, text: review.completionReply } });
      }
      return reject(409);
    });
  };
}
