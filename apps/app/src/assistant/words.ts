// spec/app/assistant/reply.md, "A recognized tool block outside a fence becomes its card; inside a fence every line stays code"
// spec/app/assistant/reply.md, "The agent's turn tag is never drawn, copied, quoted, emailed or spoken, and a reply still being written holds back what may become one"
import { withoutMapsCards } from "@elizaos/plugin-maps-client";
import { replyWords } from "@repo/ui";

/** A named question in a recorded reply with the answers it offers, each sent as the owner's words. */
export interface ShareChoice {
  readonly id: string;
  readonly options: readonly { readonly value: string; readonly label: string }[];
}

const fence = /^[ \t]{0,3}(`{3,}|~{3,})/;
const shareOpen = /^\s*\[CHOICE(?::([A-Za-z0-9._:-]{1,160}))?[ \t]+id=([A-Za-z0-9._:-]{1,128})(?:[ \t]+allow_custom)?\]\s*$/;
const choiceClose = /^\s*\[\/CHOICE\]\s*$/;
const formOpen = /^\s*\[FORM\]/;
const formClose = /\[\/FORM\]\s*$/;
const cardOpen = /^\s*\[[ \t]*MAPSCARD[ \t]*\][ \t]*$/;
const cardClose = /^\s*\[[ \t]*\/[ \t]*MAPSCARD[ \t]*\][ \t]*$/;
const option = /^([^=\n]{1,500})=([^=\n]{1,80})$/;
const callOpen = /<tool_call>|<function=/;
const callClose = /<\/function>(?:\s*<\/tool_call>)?|<\/tool_call>/;
const strayClose = /^\s*(?:<\/function>|<\/tool_call>)\s*$/;
const partialCall = /<(?:t(?:o(?:o(?:l(?:_(?:c(?:a(?:l(?:l)?)?)?)?)?)?)?)?|f(?:u(?:n(?:c(?:t(?:i(?:o(?:n)?)?)?)?)?)?)?)?$/;
const tag = String.raw`(?:\[(?:answer|promise)\](?!\()|<(?:answer|promise)>)`;
const turnTag = new RegExp(String.raw`[ \t]*${tag}[ \t]*(?=\r?$)|${tag}[ \t]*`, "g");
const turnTagSoFar = /(?:[[<](?:a(?:n(?:s(?:w(?:e(?:r)?)?)?)?)?|p(?:r(?:o(?:m(?:i(?:s(?:e)?)?)?)?)?)?)?|\[(?:answer|promise)\])$/;
const inlineCode = /(`+[^`]*`+|`.*$)/;
const thinkTag = /<\/?think>/i;
const partialThink = /<(?:t(?:h(?:i(?:n(?:k)?)?)?)?|\/(?:t(?:h(?:i(?:n(?:k)?)?)?)?)?)?$/i;
const partialOpener = /^\s*\[(?:M(?:A(?:P(?:S(?:C(?:A(?:R(?:D)?)?)?)?)?)?)?|C(?:H(?:O(?:I(?:C(?:E(?::[^\]\n]*)?)?)?)?)?)?|F(?:O(?:R(?:M)?)?)?)?$/;

function findThinkInLine(line: string, offset: number, inThink: boolean): { readonly index: number; readonly length: number; readonly closing: boolean } | undefined {
  let cursor = 0;
  for (const [at, piece] of line.split(inlineCode).entries()) {
    const pieceEnd = cursor + piece.length;
    if (pieceEnd > offset && (inThink || at % 2 === 0)) {
      const startInPiece = Math.max(0, offset - cursor);
      const slice = piece.slice(startInPiece);
      const found = inThink ? /<\/think>/i.exec(slice) : thinkTag.exec(slice);
      if (found !== null) {
        return {
          index: cursor + startInPiece + found.index,
          length: found[0].length,
          closing: found[0].startsWith("</"),
        };
      }
    }
    cursor = pieceEnd;
  }
  return undefined;
}

function joinAroundTag(before: string, after: string): string {
  if (before === "") return after;
  if (after === "") return before;
  if (/[ \t]$/.test(before) && /^[ \t]/.test(after)) return before + after.replace(/^[ \t]+/, "");
  return before + after;
}

function holdPartialThinkTail(line: string): string {
  const pieces = line.split(inlineCode);
  const lastIndex = pieces.length - 1;
  if (lastIndex < 0 || lastIndex % 2 !== 0) return line;
  const tail = pieces[lastIndex] ?? "";
  const held = tail.replace(partialThink, "");
  if (held === tail) return line;
  pieces[lastIndex] = held;
  return pieces.join("");
}

function stripThinkBlocks(text: string, streaming: boolean): string {
  const rawLines = text.split("\n");
  const out: string[] = [];
  let fenced = false;
  let inThink = false;
  let strippedLeading = false;
  let emittedVisible = false;
  let openBefore = "";
  let unclosedLine = -1;
  let unclosedPrefix = "";

  for (let lineIdx = 0; lineIdx < rawLines.length; lineIdx++) {
    let line = rawLines[lineIdx] ?? "";
    const fenceMark = fence.test(line);
    if (fenceMark) fenced = !fenced;
    if (fenced || (fenceMark && !inThink)) {
      if (inThink) continue;
      emittedVisible = true;
      out.push(line);
      continue;
    }

    let cursor = 0;
    let removedOnLine = false;
    while (cursor <= line.length) {
      const hit = findThinkInLine(line, cursor, inThink);
      if (hit === undefined) break;
      const afterIndex = hit.index + hit.length;
      if (inThink) {
        inThink = false;
        unclosedLine = -1;
        unclosedPrefix = "";
        removedOnLine = true;
        const after = line.slice(afterIndex);
        if (!emittedVisible && openBefore.trim() === "") {
          strippedLeading = true;
          line = after.replace(/^[ \t]+/, "");
          cursor = 0;
        } else {
          line = joinAroundTag(openBefore, after);
          cursor = openBefore.length;
        }
        openBefore = "";
        continue;
      }
      const before = line.slice(0, hit.index);
      const after = line.slice(afterIndex);
      if (hit.closing) {
        removedOnLine = true;
        if (!emittedVisible && before.trim() === "") {
          strippedLeading = true;
          line = after.replace(/^[ \t]+/, "");
          cursor = 0;
        } else {
          if (before.trim() !== "") emittedVisible = true;
          line = joinAroundTag(before, after);
          cursor = before.length;
        }
        continue;
      }
      const sameLineClose = /<\/think>/i.exec(after);
      if (sameLineClose !== null) {
        removedOnLine = true;
        const rest = after.slice(sameLineClose.index + sameLineClose[0].length);
        if (!emittedVisible && before.trim() === "") {
          strippedLeading = true;
          line = rest.replace(/^[ \t]+/, "");
          cursor = 0;
        } else {
          if (before.trim() !== "") emittedVisible = true;
          line = joinAroundTag(before, rest);
          cursor = before.length;
        }
        continue;
      }
      if (before.trim() !== "") emittedVisible = true;
      else if (!emittedVisible) strippedLeading = true;
      inThink = true;
      fenced = fence.test(after);
      openBefore = before;
      unclosedLine = lineIdx;
      unclosedPrefix = joinAroundTag(before, after);
      removedOnLine = true;
      break;
    }

    if (inThink) continue;
    if (!emittedVisible && strippedLeading && line.trim() === "" && (removedOnLine || out.length === 0)) continue;
    if (!emittedVisible && strippedLeading) line = line.replace(/^[ \t]+/, "");
    if (streaming && lineIdx === rawLines.length - 1) line = holdPartialThinkTail(line);
    if (line.trim() !== "") {
      emittedVisible = true;
      strippedLeading = false;
    }
    out.push(line);
  }

  if (inThink) {
    if (streaming) {
      if (openBefore !== "") out.push(openBefore);
    } else {
      out.push(unclosedPrefix, ...rawLines.slice(unclosedLine + 1));
    }
  }
  return out.join("\n");
}

/** Where a written-out tool call opens on a line, in prose only: never inside inline code, as with the turn tag. */
function callIn(line: string): { readonly index: number; readonly length: number } | undefined {
  let offset = 0;
  for (const [at, piece] of line.split(inlineCode).entries()) {
    const found = at % 2 === 0 ? callOpen.exec(piece) : null;
    if (found !== null) return { index: offset + found.index, length: found[0].length };
    offset += piece.length;
  }
  return undefined;
}

interface Blocks {
  readonly words: string;
  readonly choices: readonly ShareChoice[];
}

/**
 * The model's text without eliza's turn tag, exactly `[answer]`, `[promise]`, `<answer>` or `<promise>`, wherever it
 * stands in prose: never inside a code fence or inline code, and never a link's words. While the reply is still
 * `streaming`, an ending that may still become one, or a tag that may still become a link's words, is held back. Never
 * for the owner's own words. @throws {never}
 */
export function withoutTurnTags(text: string, streaming = false): string {
  const withoutThink = stripThinkBlocks(text, streaming);
  let fenced = false;
  return (streaming ? withoutThink.replace(turnTagSoFar, "") : withoutThink).split("\n").map((line) => {
    const fenceMark = fence.test(line);
    if (fenceMark) fenced = !fenced;
    return fenceMark || fenced ? line : line.split(inlineCode).map((piece, at) => (at % 2 === 0 ? piece.replace(turnTag, "") : piece)).join("");
  }).join("\n");
}

/** The lines with one blank line where several follow each other, except inside a code block. @throws {never} */
function withoutBlankRuns(lines: readonly string[]): readonly string[] {
  let fenced = false;
  return lines.filter((line, at) => {
    if (fence.test(line)) fenced = !fenced;
    return fenced || line !== "" || lines[at - 1] !== "";
  });
}

/**
 * A reply read for the owner, without the agent's turn tag: its Maps cards (eliza's recognizer), its named questions,
 * its forms and any tool call the model wrote out as text (`<tool_call>` or `<function=` to its closing tag) taken out of the
 * words, outside a code fence only and never across a fence, with each question's answers kept; the prose left around a
 * tool call is read again as one line, which loses only its own trailing blanks. Any other block reads as text. While the
 * reply is still `streaming`, a block that has not closed, and a last line that may still become one, are held back; in a
 * finished reply an unclosed block stays as text. @throws {never}
 */
export function replyBlocks(text: string, streaming = false): Blocks {
  const lines = withoutMapsCards(withoutTurnTags(text, streaming)).split(/\r?\n/);
  const kept: string[] = [];
  const choices = new Map<string, ShareChoice | null>();
  let fenced = false;
  for (let at = 0; at < lines.length; at++) {
    const line = lines[at] ?? "";
    if (fence.test(line)) {
      fenced = !fenced;
      kept.push(line);
      continue;
    }
    if (fenced) {
      kept.push(line);
      continue;
    }
    const call = callIn(line);
    if (call !== undefined) {
      const before = line.slice(0, call.index);
      let end = at;
      let after: string | undefined;
      for (; end < lines.length && (end === at || !fence.test(lines[end] ?? "")); end++) {
        const from = end === at ? call.index + call.length : 0;
        const rest = (lines[end] ?? "").slice(from);
        const closed = callClose.exec(rest);
        if (closed !== null) {
          after = rest.slice(closed.index + closed[0].length);
          break;
        }
      }
      if (after === undefined) {
        if (!streaming) {
          kept.push(line);
          continue;
        }
        if (before.trim() !== "") kept.push(before.trimEnd());
        break;
      }
      const joined = (/(^|\s)$/.test(before) ? before + after.trimStart() : before + after).trimEnd();
      lines.splice(at, end - at + 1, ...(joined.trim() === "" ? [] : [joined]));
      at--;
      continue;
    }
    if (strayClose.test(line)) continue;
    if (streaming && at === lines.length - 1 && partialCall.test(line)) {
      const head = line.replace(partialCall, "").trimEnd();
      if (head.trim() !== "") kept.push(head);
      break;
    }
    if (streaming && at === lines.length - 1 && partialOpener.test(line)) break;
    const share = shareOpen.exec(line);
    if (share === null && !formOpen.test(line) && !cardOpen.test(line)) {
      kept.push(line);
      continue;
    }
    const closes = share !== null ? choiceClose : formOpen.test(line) ? formClose : cardClose;
    let end = at;
    while (end < lines.length && !fence.test(lines[end] ?? "") && !closes.test(lines[end] ?? "")) end++;
    if (end >= lines.length || fence.test(lines[end] ?? "")) {
      if (streaming && end >= lines.length) break;
      kept.push(line);
      continue;
    }
    if (cardOpen.test(line)) {
      kept.push(...lines.slice(at, end + 1));
      at = end;
      continue;
    }
    if (share !== null) {
      const scope = share[1];
      const rawId = share[2] ?? "";
      const id = scope === "maps-share" ? rawId : (scope ?? "") + "/" + rawId;
      const options = lines.slice(at + 1, end).map((entry) => {
        const found = option.exec(entry.trim());
        return { value: (found?.[1] ?? "").trim(), label: (found?.[2] ?? "").trim() };
      });
      const distinct = (field: "label" | "value") => new Set(options.map((one) => one[field].replace(/\s+/gu, " ").toLowerCase())).size === options.length;
      const allowed = !choices.has(id) && options.length >= 2 && (scope !== "maps-share" || options.length === 2) && options.every((one) => one.value !== "" && one.label !== "")
        && distinct("value") && distinct("label");
      if (scope !== "maps-share" && options.length < 2) kept.push(...lines.slice(at, end + 1));
      choices.set(id, allowed ? { id, options } : null);
    }
    at = end;
  }
  return { words: withoutBlankRuns(kept).join("\n").trim(), choices: streaming ? [] : [...choices.values()].filter((one) => one !== null) };
}

/**
 * A message's words as they are copied, quoted, emailed or, `spoken`, read aloud: an agent reply's plain words, without
 * its cards, share questions, forms and Markdown marks; the owner's own words as written. @throws {never}
 */
export function wordsOf(line: { readonly mine: boolean; readonly text: string }, spoken = false): string {
  return line.mine ? line.text : replyWords(replyBlocks(line.text).words, spoken);
}

/** Whether two browser URLs name the same page, ignoring host case, a leading `www.`, and a root trailing slash. @throws {never} */
export function sameBrowserPage(left: string, right: string): boolean {
  const a = URL.parse(left);
  const b = URL.parse(right);
  if (a === null || b === null) return left.trim() === right.trim();
  const host = (parsed: URL) => parsed.hostname.toLowerCase().replace(/^www\./, "");
  const path = (parsed: URL) => (parsed.pathname === "/" ? "" : parsed.pathname);
  return a.protocol === b.protocol && host(a) === host(b) && a.port === b.port && path(a) === path(b) && a.search === b.search && a.hash === b.hash;
}
