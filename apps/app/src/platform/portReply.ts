/** What a listener of an injected port receives: the WebView calls it with a plain object holding the message, not a `MessageEvent`. */
export interface PortMessage { readonly data: unknown }

/** A port the Android shell injects into the page with `addWebMessageListener`: the page posts text and hears each answer as a {@link PortMessage}. */
export interface InjectedPort {
  postMessage(data: string): void
  addEventListener(type: "message", listener: (message: PortMessage) => void): void
  removeEventListener(type: "message", listener: (message: PortMessage) => void): void
}

/**
 * The JSON object an injected port answered `requestId` with, or `undefined` for any other message: one with no text, longer
 * than `limit`, not JSON, or the answer to another request. @throws {never}
 */
export function replyTo(message: unknown, requestId: string, limit = Number.POSITIVE_INFINITY): object | undefined {
  if (typeof message !== "object" || message === null || !("data" in message) || typeof message.data !== "string" || message.data.length > limit) return undefined;
  let reply: unknown;
  try { reply = JSON.parse(message.data); } catch { return undefined; }
  return typeof reply === "object" && reply !== null && "requestId" in reply && reply.requestId === requestId ? reply : undefined;
}
