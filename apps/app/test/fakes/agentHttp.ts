// spec/app/platform/index.md, "Story: Talk to the resident agent"
import { Effect, Layer } from "effect";
import * as HttpClient from "effect/http/HttpClient";
import type * as HttpClientRequest from "effect/http/HttpClientRequest";
import * as HttpClientResponse from "effect/http/HttpClientResponse";
import { agentAt } from "../../src/platform/agent.vibe";

/** A JSON HTTP response, as the resident agent answers one. @throws {never} */
export function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } });
}

/** The resident agent at `http://agent.test`, answering each request in memory through `answer`. */
export function agentAnswering(answer: (request: HttpClientRequest.HttpClientRequest) => Response) {
  const http = Layer.succeed(HttpClient.HttpClient, HttpClient.make((request) => Effect.sync(() => HttpClientResponse.fromWeb(request, answer(request)))));
  return Layer.provide(agentAt("http://agent.test"), http);
}
