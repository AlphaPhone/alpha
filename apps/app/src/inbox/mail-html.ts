// spec/app/inbox/message.md, "Story: Read a message"
import type { MailMessage } from "@elizaos/cloud";
import createDOMPurify from "dompurify";
import { type Link, linkOf, linksOf } from "./links.ts";

const purifier = createDOMPurify();
const maxHtmlBytes = 512 * 1024;
const maxFallbackHtmlChars = 2 * 1024 * 1024;
const maxFallbackImages = 16;
const sourceAttribute = "data-alpha-source";
const removedTags = ["form", "input", "button", "textarea", "select", "iframe", "object", "embed", "video", "audio", "source", "link", "meta", "base", "template"];
const removedAttributes = ["src", "srcset", "srcdoc", "href", "action", "formaction", "background", "ping", "target", "autofocus", "tabindex"];
const dataImagePattern = /^data:(image\/(?:png|jpeg|jpg|gif|webp));base64,([a-z0-9+/=\s]+)$/iu;
const trackingStyleDeclPattern = /^(?:display\s*:\s*none|visibility\s*:\s*hidden|(?:width|height)\s*:\s*(?:0|1)(?:\.0+)?\s*(?:px)?)$/iu;

export type InlineImageMap = ReadonlyMap<string, string> | Readonly<Record<string, string>>;

function normalizeContentId(raw: string): string {
  return raw.trim().replace(/^<+|>+$/gu, "").trim().toLowerCase();
}

function buildInlineMap(inlineImages?: InlineImageMap): ReadonlyMap<string, string> | undefined {
  if (!inlineImages) return undefined;
  const entries: ReadonlyArray<readonly [unknown, unknown]> = inlineImages instanceof Map
    ? Array.from(inlineImages.entries())
    : Object.entries(inlineImages);
  if (entries.length === 0) return undefined;
  const normalized = new Map<string, string>();
  for (const [key, value] of entries) {
    if (typeof key !== "string" || typeof value !== "string") continue;
    const id = normalizeContentId(key);
    if (id) normalized.set(id, value);
  }
  return normalized.size > 0 ? normalized : undefined;
}

function inlineImagesOf(message: MailMessage, override?: InlineImageMap): ReadonlyMap<string, string> | undefined {
  if (override !== undefined) return buildInlineMap(override);
  const candidate = (message as MailMessage & { readonly inlineImages?: unknown }).inlineImages;
  if (candidate instanceof Map) return buildInlineMap(candidate as ReadonlyMap<string, string>);
  if (candidate && typeof candidate === "object" && !Array.isArray(candidate)) {
    return buildInlineMap(candidate as Readonly<Record<string, string>>);
  }
  return undefined;
}

function safeImageUrl(url: string): string | undefined {
  const trimmed = url.trim();
  if (!trimmed) return undefined;
  const dataMatch = dataImagePattern.exec(trimmed);
  if (dataMatch) {
    const [, matchedMime, matchedPayload] = dataMatch;
    if (!matchedMime || !matchedPayload) return undefined;
    const rawMime = matchedMime.toLowerCase();
    const mime = rawMime === "image/jpg" ? "image/jpeg" : rawMime;
    const payload = matchedPayload.replace(/\s+/gu, "");
    return payload.length > 0 ? `data:${mime};base64,${payload}` : undefined;
  }
  if (/\s/u.test(trimmed)) return undefined;
  const candidate = trimmed.startsWith("//") && !trimmed.startsWith("///") ? `https:${trimmed}` : trimmed;
  return linkOf(candidate, "").secure ? URL.parse(candidate)?.href : undefined;
}

function imageSource(url: string, inlineImages?: ReadonlyMap<string, string>): string | undefined {
  const trimmed = url.trim();
  if (!trimmed) return undefined;
  if (trimmed.toLowerCase().startsWith("cid:")) {
    if (!inlineImages) return undefined;
    const resolved = inlineImages.get(normalizeContentId(trimmed.slice(4)));
    return resolved ? safeImageUrl(resolved) : undefined;
  }
  return safeImageUrl(trimmed);
}

function firstImageFromSrcset(srcset: string, inlineImages?: ReadonlyMap<string, string>): string | undefined {
  const trimmed = srcset.trim();
  if (!trimmed) return undefined;
  const direct = imageSource(trimmed, inlineImages);
  if (direct) return direct;
  for (const part of trimmed.split(/,\s+/u)) {
    const token = (part.trim().split(/\s+/u)[0] ?? "").replace(/,+$/u, "");
    if (!token) continue;
    const resolved = imageSource(token, inlineImages);
    if (resolved) return resolved;
    if (!token.toLowerCase().startsWith("data:") && token.includes(",")) {
      for (const piece of token.split(",")) {
        const pieceResolved = imageSource(piece, inlineImages);
        if (pieceResolved) return pieceResolved;
      }
    }
  }
  return undefined;
}

function resolveImgElementSource(node: Element, inlineImages?: ReadonlyMap<string, string>): string | undefined {
  const fromSrc = imageSource(node.getAttribute("src") ?? "", inlineImages);
  if (fromSrc) return fromSrc;
  const fromSrcset = firstImageFromSrcset(node.getAttribute("srcset") ?? "", inlineImages);
  if (fromSrcset) return fromSrcset;
  if (node.parentElement?.localName === "picture") {
    for (const source of node.parentElement.querySelectorAll(":scope > source")) {
      const candidate = firstImageFromSrcset(source.getAttribute("srcset") ?? "", inlineImages)
        ?? imageSource(source.getAttribute("src") ?? "", inlineImages);
      if (candidate) return candidate;
    }
  }
  return undefined;
}

function isAsciiWhitespace(code: number): boolean {
  return code === 32 || code === 9 || code === 10 || code === 12 || code === 13;
}

function isAttrNameChar(code: number): boolean {
  return (code >= 97 && code <= 122) || (code >= 65 && code <= 90) || (code >= 48 && code <= 57)
    || code === 45 || code === 95 || code === 58 || code === 46;
}

function parseTagAttributes(rawAttrs: string): Record<string, string> {
  const attrs: Record<string, string> = {};
  const len = rawAttrs.length;
  let i = 0;
  while (i < len) {
    while (i < len && isAsciiWhitespace(rawAttrs.charCodeAt(i))) i++;
    if (i >= len) break;
    const nameStart = i;
    while (i < len && isAttrNameChar(rawAttrs.charCodeAt(i))) i++;
    if (i === nameStart) {
      i++;
      continue;
    }
    const name = rawAttrs.slice(nameStart, i).toLowerCase();
    while (i < len && isAsciiWhitespace(rawAttrs.charCodeAt(i))) i++;
    if (i >= len || rawAttrs.charCodeAt(i) !== 61) continue;
    i++;
    while (i < len && isAsciiWhitespace(rawAttrs.charCodeAt(i))) i++;
    if (i >= len) break;
    const quote = rawAttrs.charCodeAt(i);
    let value: string;
    if (quote === 34 || quote === 39) {
      i++;
      const end = rawAttrs.indexOf(quote === 34 ? '"' : "'", i);
      if (end < 0) {
        value = rawAttrs.slice(i);
        i = len;
      } else {
        value = rawAttrs.slice(i, end);
        i = end + 1;
      }
    } else {
      const valStart = i;
      while (i < len) {
        const ch = rawAttrs.charCodeAt(i);
        if (isAsciiWhitespace(ch) || ch === 34 || ch === 39 || ch === 61 || ch === 60 || ch === 62 || ch === 96) break;
        i++;
      }
      value = rawAttrs.slice(valStart, i);
    }
    attrs[name] = value;
  }
  return attrs;
}

function isLikelyTrackingPixel(attrs: Record<string, string>): boolean {
  const width = Number.parseFloat((attrs["width"] ?? "").trim());
  const height = Number.parseFloat((attrs["height"] ?? "").trim());
  if ((!Number.isNaN(width) && width <= 1) || (!Number.isNaN(height) && height <= 1)) return true;
  const style = attrs["style"] ?? "";
  if (!style) return false;
  for (const decl of style.split(";")) {
    if (trackingStyleDeclPattern.test(decl.trim())) return true;
  }
  return false;
}

function formatLargeFallback(html: string, bodyText: string, inlineImages?: ReadonlyMap<string, string>): Formatted | undefined {
  const bounded = html.length > maxFallbackHtmlChars ? html.slice(0, maxFallbackHtmlChars) : html;
  const seen = new Set<string>();
  const extracted: { src: string; alt: string }[] = [];
  const collect = (rawAttrs: string, backgroundOnly: boolean) => {
    if (extracted.length >= maxFallbackImages) return;
    const attrs = parseTagAttributes(rawAttrs);
    if (!backgroundOnly && isLikelyTrackingPixel(attrs)) return;
    const src = backgroundOnly
      ? imageSource(decodeHtmlEntities(attrs["background"] ?? ""), inlineImages)
      : imageSource(decodeHtmlEntities(attrs["src"] ?? ""), inlineImages)
        ?? firstImageFromSrcset(decodeHtmlEntities(attrs["srcset"] ?? ""), inlineImages);
    if (!src || seen.has(src)) return;
    seen.add(src);
    extracted.push({ src, alt: backgroundOnly ? "" : decodeHtmlEntities(attrs["alt"] ?? "").trim() });
  };
  let pos = 0;
  let close = -1;
  while (pos < bounded.length && extracted.length < maxFallbackImages) {
    const open = bounded.indexOf("<", pos);
    if (open < 0) break;
    if (close < open) {
      close = bounded.indexOf(">", open + 1);
      if (close < 0) break;
    }
    const nextOpen = bounded.indexOf("<", open + 1);
    if (nextOpen >= 0 && nextOpen < close) {
      pos = nextOpen;
      continue;
    }
    pos = close + 1;
    let nameEnd = open + 1;
    while (nameEnd < close && ((bounded.charCodeAt(nameEnd) >= 65 && bounded.charCodeAt(nameEnd) <= 90)
      || (bounded.charCodeAt(nameEnd) >= 97 && bounded.charCodeAt(nameEnd) <= 122))) {
      nameEnd++;
    }
    if (nameEnd === open + 1 || nameEnd >= close || !isAsciiWhitespace(bounded.charCodeAt(nameEnd))) continue;
    const tag = bounded.slice(open + 1, nameEnd).toLowerCase();
    if (tag === "img") {
      collect(bounded.slice(nameEnd + 1, close), false);
    } else if (tag === "td" || tag === "th") {
      const rawAttrs = bounded.slice(nameEnd + 1, close);
      if (rawAttrs.toLowerCase().includes("background")) collect(rawAttrs, true);
    }
  }
  if (extracted.length === 0) return undefined;
  const template = document.createElement("template");
  if (bodyText) {
    const paragraph = document.createElement("p");
    paragraph.style.whiteSpace = "pre-wrap";
    paragraph.textContent = bodyText;
    template.content.append(paragraph);
  }
  let remoteImages = 0;
  for (const { src, alt } of extracted) {
    const img = document.createElement("img");
    img.setAttribute("data-alpha-image", src);
    if (alt) img.alt = alt;
    img.style.display = "block";
    img.style.marginTop = "12px";
    if (src.startsWith("https:")) remoteImages++;
    template.content.append(img);
  }
  return { template, remoteImages, inline: new Set<string>() };
}

type Formatted = { template: HTMLTemplateElement; remoteImages: number; inline: ReadonlySet<string> };
type Prepared = { formatted?: Formatted; links: Link[] };
const prepared = new WeakMap<MailMessage, Prepared>();

function format(html: string, links: Link[], bodyText: string, inlineImages?: ReadonlyMap<string, string>): Formatted | undefined {
  if (!purifier.isSupported) return undefined;
  if (new TextEncoder().encode(html).length > maxHtmlBytes) {
    return formatLargeFallback(html, bodyText, inlineImages);
  }
  const template = document.createElement("template");
  template.innerHTML = html;
  const originals: (Link | string)[] = [];
  for (const node of template.content.querySelectorAll(`[${sourceAttribute}]`)) node.removeAttribute(sourceAttribute);
  for (const node of template.content.querySelectorAll("img")) {
    const src = resolveImgElementSource(node, inlineImages);
    if (src) node.setAttribute(sourceAttribute, String(originals.push(src)));
  }
  for (const cell of template.content.querySelectorAll("td[background], th[background]")) {
    const bg = imageSource(cell.getAttribute("background") ?? "", inlineImages);
    if (!bg) continue;
    const img = document.createElement("img");
    img.alt = "";
    img.setAttribute(sourceAttribute, String(originals.push(bg)));
    cell.prepend(img);
  }
  for (const node of template.content.querySelectorAll("a[href]")) {
    const link = linkOf(node.getAttribute("href") ?? "", node.textContent ?? "");
    if (link.secure) node.setAttribute(sourceAttribute, String(originals.push(link)));
  }
  for (const node of template.content.querySelectorAll(removedTags.join(","))) node.remove();
  for (const node of template.content.querySelectorAll(removedAttributes.map((name) => `[${name}]`).join(","))) {
    for (const name of removedAttributes) node.removeAttribute(name);
  }
  const content = purifier.sanitize(template.innerHTML, {
    RETURN_DOM_FRAGMENT: true,
    USE_PROFILES: { html: true },
    ALLOW_DATA_ATTR: false,
    ADD_ATTR: [sourceAttribute],
    FORBID_TAGS: removedTags,
    FORBID_ATTR: removedAttributes,
  });
  let remoteImages = 0;
  const inline = new Set<string>();
  for (const node of content.querySelectorAll(`[${sourceAttribute}]`)) {
    const link = originals[Number(node.getAttribute(sourceAttribute)) - 1];
    node.removeAttribute(sourceAttribute);
    if (typeof link === "string") {
      if (node.localName !== "img") continue;
      node.setAttribute("data-alpha-image", link);
      if (link.startsWith("https:")) remoteImages++;
      continue;
    }
    if (!link || node.localName !== "a") continue;
    const previous = links.findIndex(({ url, label }) => url === link.url && label === link.label);
    if (previous < 0 && links.length >= 100) continue;
    const index = previous < 0 ? links.push(link) : previous + 1;
    node.setAttribute("data-alpha-link", String(index));
    node.setAttribute("role", "link");
    node.setAttribute("tabindex", "0");
    inline.add(link.url);
  }
  template.content.replaceChildren(content);
  return { template, remoteImages, inline };
}

const namedEntities: ReadonlyMap<string, string> = new Map([
  ["amp", "&"],
  ["apos", "'"],
  ["gt", ">"],
  ["lt", "<"],
  ["nbsp", "\u00a0"],
  ["quot", '"'],
]);

/** Decode standard HTML entities in plain-text Gmail snippets in a single pass without parsing HTML. @throws {never} */
export function decodeHtmlEntities(text: string): string {
  if (!text.includes("&")) return text;
  return text.replace(/&(?:#(\d{1,7})|#x([0-9a-f]{1,6})|([a-z]+));/giu, (match, dec?: string, hex?: string, named?: string) => {
    if (dec !== undefined) {
      const code = Number.parseInt(dec, 10);
      return code > 0 && code <= 0x10ffff && (code < 0xd800 || code > 0xdfff) ? String.fromCodePoint(code) : match;
    }
    if (hex !== undefined) {
      const code = Number.parseInt(hex, 16);
      return code > 0 && code <= 0x10ffff && (code < 0xd800 || code > 0xdfff) ? String.fromCodePoint(code) : match;
    }
    return named !== undefined ? (namedEntities.get(named.toLowerCase()) ?? match) : match;
  });
}

/** The body and one link index shared by its screen, confirmation and open effect. @throws {never} */
export function prepareMessage(message: MailMessage, inlineImages?: InlineImageMap): Prepared {
  if (inlineImages === undefined) {
    const cached = prepared.get(message);
    if (cached) return cached;
  }
  const links = linksOf(message.bodyText);
  const resolvedInline = inlineImagesOf(message, inlineImages);
  const formatted = message.bodyHtmlStatus === "available" && message.bodyHtml && typeof document !== "undefined"
    ? format(message.bodyHtml, links, message.bodyText, resolvedInline)
    : undefined;
  const result = { links, formatted };
  if (inlineImages === undefined) prepared.set(message, result);
  return result;
}

/** A script-free document. Inline destinations are indices into the reviewed links, never navigable anchors. */
export function frameDocument(formatted: Formatted, remote: boolean): string {
  const template = formatted.template.cloneNode(true) as HTMLTemplateElement;
  for (const node of template.content.querySelectorAll("img")) {
    const src = node.getAttribute("data-alpha-image");
    node.removeAttribute("data-alpha-image");
    if (src?.startsWith("data:") || (remote && src?.startsWith("https:"))) {
      node.src = src;
    } else if (src) {
      const label = document.createElement("span");
      label.textContent = node.alt ? `[Image: ${node.alt}]` : "[Image]";
      node.replaceWith(label);
    } else {
      node.remove();
    }
  }
  const policy = `default-src 'none'; style-src 'unsafe-inline'; img-src data:${remote ? " https:" : ""}; form-action 'none'; base-uri 'none'`;
  return `<!doctype html><html><head><meta charset="utf-8"><meta name="referrer" content="no-referrer"><meta http-equiv="Content-Security-Policy" content="${policy}"><meta name="viewport" content="width=device-width,initial-scale=1"><style>html,body{margin:0;padding:0;overflow-wrap:anywhere;font:1rem/1.6 system-ui,sans-serif;color:CanvasText;background:Canvas}html{overflow-x:hidden}img{max-width:100vw;height:auto}a[role=link]{color:LinkText;cursor:pointer;text-decoration:underline}</style></head><body>${template.innerHTML}</body></html>`;
}

/** Fit the whole message to the reader and surface inline links for review. */
export function connectMailFrame(frame: HTMLIFrameElement, open: (link: number) => void): () => void {
  let disconnect = () => {};
  const loaded = () => {
    disconnect();
    const doc = frame.contentDocument;
    const body = doc?.body;
    if (!doc || !body) return;
    let width = 0;
    const fit = () => {
      const available = frame.clientWidth;
      if (!available || frame.contentDocument !== doc) return;
      width = available;
      body.style.zoom = "1";
      body.style.width = "auto";
      const natural = Math.max(available, body.scrollWidth, doc.documentElement.scrollWidth);
      const scale = available / natural;
      if (natural > available) body.style.width = `${natural}px`;
      body.style.zoom = String(scale);
      frame.style.height = `${Math.min(32000, Math.max(120, Math.ceil(Math.max(body.getBoundingClientRect().height, body.scrollHeight * scale))))}px`;
    };
    const follow = (event: MouseEvent | KeyboardEvent) => {
      if ("key" in event && event.key !== "Enter") return;
      const element = event.target as Element | null;
      const anchor = element?.closest?.("a[data-alpha-link]");
      if (!anchor) return;
      event.preventDefault();
      open(Number(anchor.getAttribute("data-alpha-link")));
    };
    const resize = new ResizeObserver(() => { if (width !== frame.clientWidth) fit(); });
    resize.observe(frame);
    doc.addEventListener("load", fit, true);
    doc.addEventListener("click", follow);
    doc.addEventListener("keydown", follow);
    disconnect = () => {
      resize.disconnect();
      doc.removeEventListener("load", fit, true);
      doc.removeEventListener("click", follow);
      doc.removeEventListener("keydown", follow);
    };
    fit();
  };
  frame.addEventListener("load", loaded);
  if (frame.contentDocument?.readyState === "complete") loaded();
  return () => {
    frame.removeEventListener("load", loaded);
    disconnect();
  };
}
