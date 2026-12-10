// spec/agent/index.md, "Story: Run Alpha's agent on the phone"
import http from "node:http";
import type { AddressInfo } from "node:net";

/** Shared minimal fault shapes handled identically by loopback weather emulators. */
export type CommonLoopbackFault =
  | { readonly kind: "status"; readonly status: number }
  | { readonly kind: "body"; readonly body: string }
  | { readonly kind: "drop" };

/** Send a JSON HTTP response from a loopback emulator. */
export function answerJson(response: http.ServerResponse, status: number, body: string): void {
  response.writeHead(status, { "content-type": "application/json" }).end(body);
}

/** Apply `drop`, `status`, or `body` fault injection when present; returns true if the request was handled. */
export function applyCommonLoopbackFault(
  request: http.IncomingMessage,
  response: http.ServerResponse,
  fault: { readonly kind: string; readonly status?: number; readonly body?: string } | undefined,
  statusErrorBody: string,
): boolean {
  if (fault?.kind === "drop") {
    request.socket.destroy();
    return true;
  }
  if (fault?.kind === "status" && fault.status !== undefined) {
    answerJson(response, fault.status, statusErrorBody);
    return true;
  }
  if (fault?.kind === "body" && fault.body !== undefined) {
    answerJson(response, 200, fault.body);
    return true;
  }
  return false;
}

/** Listen on an ephemeral 127.0.0.1 port and expose a clean shutdown handle. */
export async function startLoopbackHttpServer(
  handler: http.RequestListener,
): Promise<{ readonly base: string; readonly stop: (this: void) => Promise<void> }> {
  const server = http.createServer(handler);
  await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", resolve));
  const { port } = server.address() as AddressInfo;
  return {
    base: `http://127.0.0.1:${port}`,
    stop: () =>
      new Promise<void>((resolve) => {
        server.closeAllConnections();
        server.close(() => resolve());
      }),
  };
}
