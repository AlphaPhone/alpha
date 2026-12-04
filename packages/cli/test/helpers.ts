import type { CliIo } from "../src/index.ts";

export function createRecorder(): { readonly io: CliIo; readonly out: () => string; readonly err: () => string } {
  const stdout: string[] = [];
  const stderr: string[] = [];
  return {
    io: {
      writeOut: (text) => {
        stdout.push(text);
      },
      writeErr: (text) => {
        stderr.push(text);
      },
    },
    out: () => stdout.join(""),
    err: () => stderr.join(""),
  };
}

export function parseJson(raw: string): unknown {
  return JSON.parse(raw) as unknown;
}

export function parseJsonObject(raw: string): Record<string, unknown> {
  return JSON.parse(raw) as Record<string, unknown>;
}
