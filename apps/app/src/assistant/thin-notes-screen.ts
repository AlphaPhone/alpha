// spec/app/assistant/context.md, "A turn describes the view in front by its labeled controls and visible text, never a sensitive or withheld view, a secret field, the assistant's own chat or a review card"
import { seeScreen } from "./screen-dom.ts";

/** Serves only ordinary, visible Notes list header labels to the packaged native Activity. */
export function exposeThinNotesScreen(node: HTMLElement): () => void {
  const host = node.ownerDocument.defaultView;
  if (!host) return () => {};
  const surface: Window & { alphaReadThinNotesList?: () => readonly string[] | null } = host;
  const read = () => {
    if (!node.isConnected || node.ownerDocument.visibilityState !== "visible") return null;
    const seen = seeScreen(node.ownerDocument);
    const notes = seen?.root?.querySelector("[data-alpha-subview='notes-list']:not([aria-busy='true'])");
    if (!seen || seen.layer !== undefined || seen.heading !== "Notes" || !notes || !node.contains(notes)
      || notes.querySelector("[aria-label='Folder name']") !== null) return null;
    const header = notes.querySelector("header");
    const names = seen.controls.filter(({ control, element, near }) => near && control.role === "button"
      && (control.label === "New note" || control.label === "Notes options") && header?.contains(element))
      .map(({ control }) => control.label);
    return ["Notes", ...new Set(names)];
  };
  surface.alphaReadThinNotesList = read;
  return () => { if (surface.alphaReadThinNotesList === read) delete surface.alphaReadThinNotesList; };
}
