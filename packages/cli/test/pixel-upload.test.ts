import { createHash } from "node:crypto";
import { once } from "node:events";
import { mkdtemp, rm, writeFile } from "node:fs/promises";
import { createServer } from "node:http";
import os from "node:os";
import path from "node:path";
import { buffer } from "node:stream/consumers";
import { describe, expect, it } from "vitest";
import { PIXEL_UPLOAD_CHUNK_BYTES, uploadResumableFile } from "../src/commands/pixel-release.ts";

const bucket = "alpha-aosp-lab-20261024-private-apks";
const uploadSession = `https://storage.googleapis.com/upload/storage/v1/b/${bucket}/o?upload_id=session-1`;

function requestUrl(input: Parameters<typeof fetch>[0]): string {
  return typeof input === "string" ? input : input instanceof URL ? input.href : input.url;
}

async function withTempFile(data: Uint8Array, run: (file: string) => Promise<void>): Promise<void> {
  const dir = await mkdtemp(path.join(os.tmpdir(), "alpha-pixel-upload-"));
  const file = path.join(dir, "artifact.bin");
  try {
    await writeFile(file, data);
    await run(file);
  } finally {
    await rm(dir, { recursive: true, force: true });
  }
}

describe('Chunked GCS resumable upload for Pixel release artifacts (spec/app/image/index.md, "Story: Sign Alpha\'s releases with one key")', () => {
  it("uses a 64 MiB GCS-aligned default chunk size and uploads small files in one PUT", async () => {
    expect(PIXEL_UPLOAD_CHUNK_BYTES).toBe(64 * 1024 * 1024);
    expect(PIXEL_UPLOAD_CHUNK_BYTES % (256 * 1024)).toBe(0);
    const payload = Buffer.from("pixel-receipt");
    const ranges: string[] = [];
    const putBytes: Buffer[] = [];
    const fetchImpl: typeof fetch = (input, init) => {
      const method = init?.method ?? "GET";
      const target = requestUrl(input);
      if (method === "POST") {
        expect(target).toContain("uploadType=resumable");
        expect(target).toContain("ifGenerationMatch=0");
        const headers = new Headers(init?.headers);
        expect(headers.get("authorization")).toBe("Bearer secret-token");
        expect(headers.get("x-upload-content-length")).toBe(String(payload.byteLength));
        return Promise.resolve(new Response(null, { status: 200, headers: { location: uploadSession } }));
      }
      expect(method).toBe("PUT");
      expect(target).toBe(uploadSession);
      const headers = new Headers(init?.headers);
      expect(headers.get("authorization")).toBeNull();
      ranges.push(headers.get("content-range") ?? "");
      putBytes.push(Buffer.from(init?.body as Uint8Array));
      return Promise.resolve(new Response(JSON.stringify({
        bucket,
        name: "pixel-builds/1/1/sign/receipt.json",
        size: String(payload.byteLength),
        generation: "9001",
      }), { status: 200 }));
    };

    await withTempFile(payload, async (file) => {
      const stored = await uploadResumableFile({
        file,
        bucket,
        object: "pixel-builds/1/1/sign/receipt.json",
        authorization: () => Promise.resolve({ Authorization: "Bearer secret-token" }),
        fetchImpl,
      });
      expect(ranges).toEqual([`bytes 0-${payload.byteLength - 1}/${payload.byteLength}`]);
      expect(Buffer.concat(putBytes).equals(payload)).toBe(true);
      expect(stored).toEqual({
        bucket,
        object: "pixel-builds/1/1/sign/receipt.json",
        generation: "9001",
        bytes: payload.byteLength,
        sha256: createHash("sha256").update(payload).digest("hex"),
      });
    });
  });

  it("streams multi-chunk files across 308 Resume Incomplete responses with exact Content-Range headers", async () => {
    const chunkSize = 256 * 1024;
    const total = chunkSize * 2 + 17;
    const payload = Buffer.alloc(total);
    for (let i = 0; i < total; i += 1) payload[i] = (i * 31 + 7) & 0xff;
    const ranges: string[] = [];
    const received: Buffer[] = [];
    const object = "pixel-builds/1/1/sign/signed-target-files.zip";
    let redirect = false;
    let destinationRequests = 0;
    let persisted = 0;
    await using server = createServer(async (req, res) => {
      if (req.url === "/elsewhere") {
        destinationRequests++;
        res.writeHead(400).end();
        return;
      }
      if (req.method === "POST") {
        res.writeHead(200, { Location: uploadSession }).end();
        return;
      }
      const data = await buffer(req);
      ranges.push(String(req.headers["content-range"]));
      if (redirect) {
        res.writeHead(308, { Location: "/elsewhere", Range: `bytes=0-${data.length - 1}` }).end();
        return;
      }
      if (ranges.length === 1) {
        res.writeHead(308).end();
        return;
      }
      const accepted = persisted === chunkSize * 2 ? data.subarray(0, 8) : data;
      received.push(accepted);
      persisted += accepted.length;
      if (persisted < total) {
        res.writeHead(308, { Range: `bytes=0-${persisted - 1}` }).end();
        return;
      }
      res.writeHead(200, { "Content-Type": "application/json" }).end(JSON.stringify({
        bucket, name: object, size: String(persisted), generation: "9002",
      }));
    });
    server.listen(0, "127.0.0.1");
    await once(server, "listening");
    const address = server.address();
    if (!address || typeof address === "string") throw new Error("Expected a TCP port");
    const origin = `http://127.0.0.1:${address.port}`;
    const fetchImpl: typeof fetch = (input, init) => {
      const target = new URL(requestUrl(input));
      return fetch(new URL(target.pathname + target.search, origin), init);
    };

    await withTempFile(payload, async (file) => {
      const options = {
        file, bucket, object, fetchImpl, chunkBytes: chunkSize,
        authorization: () => Promise.resolve({ Authorization: "Bearer secret-token" }),
      };
      const stored = await uploadResumableFile(options);
      expect(ranges).toEqual([
        `bytes 0-${chunkSize - 1}/${total}`,
        `bytes 0-${chunkSize - 1}/${total}`,
        `bytes ${chunkSize}-${chunkSize * 2 - 1}/${total}`,
        `bytes ${chunkSize * 2}-${total - 1}/${total}`,
        `bytes ${chunkSize * 2 + 8}-${total - 1}/${total}`,
      ]);
      expect(Buffer.concat(received).equals(payload)).toBe(true);
      expect(stored.bytes).toBe(total);
      expect(stored.generation).toBe("9002");
      expect(stored.sha256).toBe(createHash("sha256").update(payload).digest("hex"));

      redirect = true;
      const beforeRedirect = ranges.length;
      await expect(uploadResumableFile(options)).rejects.toThrow(/refused redirect \(308\)/);
      expect(ranges).toHaveLength(beforeRedirect + 1);
      expect(destinationRequests).toBe(0);
    });
  });

  it("uploads empty 0-byte files cleanly with Content-Range bytes */0", async () => {
    const ranges: string[] = [];
    const fetchImpl: typeof fetch = (_input, init) => {
      if ((init?.method ?? "GET") === "POST") {
        return Promise.resolve(new Response(null, { status: 200, headers: { location: uploadSession } }));
      }
      const headers = new Headers(init?.headers);
      ranges.push(headers.get("content-range") ?? "");
      expect(headers.get("content-length")).toBe("0");
      return Promise.resolve(new Response(JSON.stringify({
        bucket,
        name: "pixel-builds/1/1/sign/empty.bin",
        size: "0",
        generation: "9003",
      }), { status: 200 }));
    };

    await withTempFile(new Uint8Array(0), async (file) => {
      const stored = await uploadResumableFile({
        file,
        bucket,
        object: "pixel-builds/1/1/sign/empty.bin",
        authorization: () => Promise.resolve({ Authorization: "Bearer secret-token" }),
        fetchImpl,
      });
      expect(ranges).toEqual(["bytes */0"]);
      expect(stored.bytes).toBe(0);
      expect(stored.generation).toBe("9003");
    });
  });

  it("fails closed on non-308 intermediate and non-2xx final responses without leaking auth headers", async () => {
    const chunkSize = 256 * 1024;
    const payload = Buffer.alloc(chunkSize + 10, 0x41);
    const secretToken = "ya29.super-secret-do-not-leak";

    await withTempFile(payload, async (file) => {
      const intermediateFailure: typeof fetch = (_input, init) => {
        if ((init?.method ?? "GET") === "POST") {
          return Promise.resolve(new Response(null, { status: 200, headers: { location: uploadSession } }));
        }
        return Promise.resolve(new Response("Invalid argument: chunk rejected", { status: 400 }));
      };
      let errorText = "";
      try {
        await uploadResumableFile({
          file,
          bucket,
          object: "pixel-builds/1/1/sign/signed-target-files.zip",
          authorization: () => Promise.resolve({ Authorization: `Bearer ${secretToken}` }),
          fetchImpl: intermediateFailure,
          chunkBytes: chunkSize,
        });
      } catch (error) {
        errorText = error instanceof Error ? error.message : String(error);
      }
      expect(errorText).toContain("Private object upload failed (400)");
      expect(errorText).toContain("Invalid argument: chunk rejected");
      expect(errorText).not.toContain(secretToken);

      let putCalls = 0;
      const finalFailure: typeof fetch = (_input, init) => {
        if ((init?.method ?? "GET") === "POST") {
          return Promise.resolve(new Response(null, { status: 200, headers: { location: uploadSession } }));
        }
        putCalls += 1;
        if (putCalls === 1) {
          return Promise.resolve(new Response(null, { status: 308, headers: { range: `bytes=0-${chunkSize - 1}` } }));
        }
        return Promise.resolve(new Response("Backend unavailable", { status: 503 }));
      };
      let finalErrorText = "";
      try {
        await uploadResumableFile({
          file,
          bucket,
          object: "pixel-builds/1/1/sign/signed-target-files.zip",
          authorization: () => Promise.resolve({ Authorization: `Bearer ${secretToken}` }),
          fetchImpl: finalFailure,
          chunkBytes: chunkSize,
          retryDelayMs: 0,
        });
      } catch (error) {
        finalErrorText = error instanceof Error ? error.message : String(error);
      }
      expect(finalErrorText).toContain("Private object upload failed (503)");
      expect(finalErrorText).toContain("Backend unavailable");
      expect(finalErrorText).not.toContain(secretToken);

      await expect(uploadResumableFile({
        file,
        bucket,
        object: "pixel-builds/1/1/sign/signed-target-files.zip",
        authorization: () => Promise.resolve({ Authorization: `Bearer ${secretToken}` }),
        fetchImpl: intermediateFailure,
        chunkBytes: 1024,
      })).rejects.toThrow("positive multiple of 262144 bytes");
    });
  });

  it("resumes after a transient 503 and fails closed if retryable 503s exhaust retries", async () => {
    const chunkSize = 256 * 1024;
    const payload = Buffer.alloc(chunkSize + 10, 0x42);
    const secretToken = "ya29.retry-secret-do-not-leak";
    const object = "pixel-builds/1/1/sign/retry-target-files.zip";

    await withTempFile(payload, async (file) => {
      const resumableFetch = (
        probeHeaders: Record<string, string> | undefined,
        onChunk: () => Response,
      ): typeof fetch => (_input, init) => {
        if ((init?.method ?? "GET") === "POST") {
          return Promise.resolve(new Response(null, { status: 200, headers: { location: uploadSession } }));
        }
        const range = new Headers(init?.headers).get("content-range") ?? "";
        if (range.startsWith("bytes */")) {
          return Promise.resolve(new Response(null, { status: 308, headers: probeHeaders }));
        }
        return Promise.resolve(onChunk());
      };

      const upload = (fetchImpl: typeof fetch) => uploadResumableFile({
        file,
        bucket,
        object,
        authorization: () => Promise.resolve({ Authorization: `Bearer ${secretToken}` }),
        fetchImpl,
        chunkBytes: chunkSize,
        retryDelayMs: 0,
      });

      let transientAttempts = 0;
      const stored = await upload(resumableFetch({ range: `bytes=0-${chunkSize - 1}` }, () => {
        transientAttempts += 1;
        if (transientAttempts === 1) {
          return new Response(null, { status: 308, headers: { range: `bytes=0-${chunkSize - 1}` } });
        }
        if (transientAttempts === 2) {
          return new Response("Transient 503", { status: 503 });
        }
        return new Response(JSON.stringify({
          bucket,
          name: object,
          size: String(payload.byteLength),
          generation: "9004",
        }), { status: 200 });
      }));
      expect(stored.generation).toBe("9004");
      expect(transientAttempts).toBe(3);

      let exhaustedError = "";
      try {
        await upload(resumableFetch(undefined, () => new Response("Persistent 503", { status: 503 })));
      } catch (error) {
        exhaustedError = error instanceof Error ? error.message : String(error);
      }
      expect(exhaustedError).toContain("Private object upload failed (503)");
      expect(exhaustedError).toContain("Persistent 503");
      expect(exhaustedError).not.toContain(secretToken);
    });
  });
});
