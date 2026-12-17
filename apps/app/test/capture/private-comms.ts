import type { SeenScreen } from "../../src/assistant/screen-dom.ts";
import { type AuditedTarget, type ControlAudit, withheldDialog } from "./flow.ts";

const privateSheet = '[data-alpha-portal-root] [role="dialog"][data-state="open"][data-screen-withheld]';
const attachments = '[data-alpha-attach-sheet="messages"] [role="menu"][aria-label="Message attachments"]';

/** Only the Messages sheet over this task, its own deletion dialog or an explicitly private record. */
export function privateCommsLayer(page: Element, view: ControlAudit["view"]): Element | null {
  if (view === "Messages") {
    const sheet = page.closest('[data-alpha-surface="app"][data-alpha-view="Messages"]')?.querySelector(privateSheet);
    if (sheet?.querySelector(attachments)) return sheet;
    return page.querySelector('[data-alpha-message-delete][role="alertdialog"][data-state="open"][data-screen-withheld]')
      ?? page.querySelector("[data-alpha-messages-conversation][data-screen-withheld]");
  }
  if (view === "Inbox") return page.querySelector('[data-alpha-subview="inbox-composing"][data-screen-withheld="inbox-contacts"]');
  if (view === "Contacts") return page.querySelector('section[aria-label="Contacts"][data-screen-withheld]');
  return null;
}

/** During a deletion or an emergency call, only the matching owner controls may accompany the withheld conversation. */
function messageCompanion(layer: Element, page: Element, outside: readonly HTMLElement[]): boolean {
  const task = page.closest('[data-alpha-surface="app"][data-alpha-view="Messages"]');
  if (!task) return false;
  if (layer.getAttribute("data-screen-withheld") === "pending-message-deletion") {
    const [undo] = outside;
    return outside.length === 1 && !!undo && task.contains(undo) && !undo.matches(":disabled,[aria-disabled=true]")
      && undo.matches("[data-alpha-toast-region][data-screen-withheld] [data-host-chrome] > button")
      && undo.textContent === "Undo" && undo.previousElementSibling?.textContent === "Message deletion queued"
      && !!layer.querySelector("[data-alpha-messages-thread] [data-alpha-message-id]");
  }
  const strip = page.querySelector('[data-alpha-call-strip="stage"][role="region"][aria-label="Ongoing call"][data-screen-withheld]');
  return !!strip && outside.length === 2 && outside.every((button) => strip.contains(button))
    && outside.some((button) => button.matches('button[aria-label^="Return to call, "]'))
    && outside.some((button) => button.matches('button[aria-label="End call"]'))
    && !!layer.querySelector('[data-alpha-sms-actions][role="menu"] [role="menuitem"]');
}

/** Require a live bridge returning no offer, a blank DOM reading and a real owner control in that same layer. */
export function verifiedPrivateComms(layer: Element, page: Element, suite: unknown, seen: SeenScreen | undefined, touched: readonly AuditedTarget[]): boolean {
  if (suite !== null || !seen || seen.text !== "" || seen.controls.length > 0 || seen.heading || seen.tab || seen.layer || seen.partial
    || !layer.hasAttribute("data-screen-withheld") || layer.hasAttribute("data-alpha-suite-layer")
    || !touched.some(({ element }) => layer.contains(element) && !element.closest(":disabled,[aria-disabled=true],[readonly],[aria-readonly=true]"))
    || touched.some(({ element, kind }) => kind !== "protected" || element.hasAttribute("data-alpha-suite-control"))) return false;
  const outside = touched.flatMap(({ element }) => layer.contains(element) ? [] : [element]);
  if (outside.length || layer.getAttribute("data-screen-withheld") === "pending-message-deletion") {
    return seen.root === page && page.contains(layer) && layer.hasAttribute("data-alpha-messages-conversation")
      && messageCompanion(layer, page, outside);
  }
  if (layer.matches(privateSheet)) return layer === privateCommsLayer(page, "Messages") && withheldDialog(seen, touched)
    && layer.querySelectorAll(`${attachments} [role="menuitem"]`).length === 2;
  if (!page.contains(layer)) return false;
  if (layer.hasAttribute("data-alpha-message-delete")) return withheldDialog(seen, touched);
  if (seen.root !== page) return false;
  if (layer === privateCommsLayer(page, "Inbox")) {
    return !!layer.closest('[data-alpha-surface="app"][data-alpha-view="Inbox"]')
      && !!layer.querySelector('button[aria-label="Choose contacts"][aria-expanded="true"]:enabled')
      && !!layer.querySelector('[data-recipient-choices][data-screen-withheld][aria-label="Contact addresses"], [role="status"]:not(:empty)');
  }
  if (layer.hasAttribute("data-alpha-messages-conversation")) {
    return !!layer.querySelector('[data-alpha-sms-actions][role="menu"] [role="menuitem"],'
      + '[data-alpha-message-id][aria-label="Message actions: Open in messaging app"],'
      + 'header button[aria-description="Shows the people in it"]')
      || layer.querySelector('[data-alpha-messages-thread] [role="note"]')?.textContent === "Couldn’t load conversation";
  }
  if (!layer.matches('section[aria-label="Contacts"]')) return false;
  const form = layer.querySelector('form[aria-label="Edit contact"]');
  if (form) return !!form.querySelector('[role="alert"][data-alpha-contact-notice]')
    && !!form.querySelector('button[aria-label="Save"]:disabled') && touched.every(({ element }) => form.contains(element));
  return !!layer.querySelector("[data-alpha-contact-detail]")
    && (!!layer.querySelector('[data-alpha-contact-confirm][role="group"] button[aria-label="Keep"]')
      || layer.querySelector('[role="status"]')?.textContent === "Contact change pending");
}
