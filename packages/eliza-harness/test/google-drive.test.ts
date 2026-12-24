import { createHash } from "node:crypto";
import { afterAll, beforeAll, beforeEach, describe, expect, it } from "@effect/vitest";
import { createPngFixture } from "vibestack/emulate";
import type { RunningProvider } from "../src/index.ts";
import {
  DRIVE_DOC_MIME,
  DRIVE_FOLDER_MIME,
  DRIVE_SHEET_MIME,
  DRIVE_SHORTCUT_MIME,
  DRIVE_SLIDE_MIME,
  GOOGLE_DRIVE_READONLY_SCOPE,
  GOOGLE_DRIVE_SCOPE,
  qaDriveSeed,
} from "../src/providers/google-drive.ts";
import { type GmailSeed, googleGmailFake, qaGmail, startGoogleProvider } from "../src/providers/google-gmail.ts";

const CLIENT_ID = "qa-google-client";
const CLIENT_SECRET = "qa-google-drive-secret";
const REDIRECT_URI = "https://api.staging.example.com/api/v1/oauth/google/callback";

async function mintToken(
  origin: string,
  scopes: readonly string[],
  options?: { readonly email?: string; readonly includeGrantedScopes?: boolean },
): Promise<{ readonly accessToken: string; readonly refreshToken: string; readonly scope: string }> {
  const verifier = `pkce-verifier-${Math.random().toString(36).slice(2)}-0123456789abcdef`;
  const challenge = createHash("sha256").update(verifier, "ascii").digest("base64url");
  const params = new URLSearchParams({
    client_id: CLIENT_ID,
    redirect_uri: REDIRECT_URI,
    response_type: "code",
    state: "st-drive",
    code_challenge: challenge,
    code_challenge_method: "S256",
    scope: scopes.join(" "),
    access_type: "offline",
    ...(options?.includeGrantedScopes === true ? { include_granted_scopes: "true" } : {}),
  });
  const authz = await fetch(`${origin}/accounts?${params.toString()}`, {
    redirect: "manual",
    headers: options?.email !== undefined ? { "x-qa-google-email": options.email } : {},
  });
  expect(authz.status).toBe(302);
  const location = authz.headers.get("location");
  expect(location).toBeTruthy();
  const code = new URL(location ?? "http://127.0.0.1").searchParams.get("code") ?? "";
  expect(code).not.toBe("");
  const tokenRes = await fetch(`${origin}/token`, {
    method: "POST",
    headers: { "content-type": "application/x-www-form-urlencoded" },
    body: new URLSearchParams({
      grant_type: "authorization_code",
      code,
      client_id: CLIENT_ID,
      client_secret: CLIENT_SECRET,
      redirect_uri: REDIRECT_URI,
      code_verifier: verifier,
    }).toString(),
  });
  expect(tokenRes.status).toBe(200);
  const payload = (await tokenRes.json()) as { access_token: string; refresh_token: string; scope: string };
  return { accessToken: payload.access_token, refreshToken: payload.refresh_token, scope: payload.scope };
}

function authHeader(token: string): Record<string, string> {
  return { authorization: `Bearer ${token}` };
}

async function jsonReq<T>(
  url: string,
  method: string,
  token?: string,
  body?: unknown,
  extraHeaders?: Record<string, string>,
): Promise<{ readonly status: number; readonly headers: Headers; readonly json: T }> {
  const headers: Record<string, string> = {
    ...(body !== undefined ? { "content-type": "application/json" } : {}),
    ...(token !== undefined ? authHeader(token) : {}),
    ...(extraHeaders ?? {}),
  };
  const res = await fetch(url, {
    method,
    headers,
    ...(body !== undefined ? { body: JSON.stringify(body) } : {}),
  });
  const text = await res.text();
  return {
    status: res.status,
    headers: res.headers,
    json: (text === "" ? undefined : JSON.parse(text)) as T,
  };
}

function buildSeed(): GmailSeed {
  const now = Date.now();
  const base = qaGmail(now, "personal@alpha.test");
  return {
    ...base,
    email: "personal@alpha.test",
    subject: "sub-personal",
    name: "Personal Owner",
    drive: qaDriveSeed(now, "personal@alpha.test", "Personal Owner"),
    accounts: {
      work: {
        email: "work@alpha.test",
        subject: "sub-work",
        name: "Work Owner",
        messages: [],
        drive: {
          drives: [],
          files: [
            {
              id: "work-file-1",
              name: "Board Deck Notes.txt",
              mimeType: "text/plain",
              parents: ["root"],
              content: "Strictly work account content",
            },
          ],
        },
      },
    },
  };
}

describe("Google Drive, Docs, Sheets, and Slides stateful emulator", () => {
  let provider: RunningProvider;
  let origin: string;

  beforeAll(async () => {
    provider = await startGoogleProvider({ seed: buildSeed(), clientSecret: CLIENT_SECRET });
    origin = provider.origin;
  });

  afterAll(async () => {
    await provider.stop();
  });

  beforeEach(async () => {
    await fetch(`${origin}/__control/reset`, { method: "POST" });
    await fetch(`${origin}/__control/fault`, { method: "DELETE" });
  });

  it("enforces PKCE scopes (drive.readonly vs drive), incremental scope merging, and multi-account isolation", async () => {
    const gmailOnly = await mintToken(origin, ["https://www.googleapis.com/auth/gmail.readonly"], { email: "personal@alpha.test" });
    const deniedRead = await jsonReq<{ error: { code: number; errors: { reason: string }[] } }>(
      `${origin}/drive/v3/files`,
      "GET",
      gmailOnly.accessToken,
    );
    expect(deniedRead.status).toBe(403);
    expect(deniedRead.json.error.errors[0]?.reason).toBe("insufficientPermissions");

    const unauth = await fetch(`${origin}/drive/v3/about`);
    expect(unauth.status).toBe(401);

    const readOnly = await mintToken(origin, [GOOGLE_DRIVE_READONLY_SCOPE], { email: "personal@alpha.test" });
    expect(readOnly.scope).toBe(GOOGLE_DRIVE_READONLY_SCOPE);

    const aboutRes = await jsonReq<{ kind: string; canCreateDrives: boolean }>(`${origin}/drive/v3/about`, "GET", readOnly.accessToken);
    expect(aboutRes.status).toBe(200);
    expect(aboutRes.json.kind).toBe("drive#about");
    expect(aboutRes.json.canCreateDrives).toBe(true);

    const dlLro = await jsonReq<{ done: boolean; response: { downloadUri: string } }>(
      `${origin}/drive/v3/files/qa-doc-plan/download?mimeType=application/pdf`,
      "POST",
      readOnly.accessToken,
    );
    expect(dlLro.status).toBe(200);
    expect(dlLro.json.done).toBe(true);

    for (const [method, path, payload] of [
      ["POST", "/drive/v3/files", { name: "Blocked", mimeType: DRIVE_FOLDER_MIME }],
      ["PATCH", "/drive/v3/files/qa-doc-plan", { starred: false }],
      ["DELETE", "/drive/v3/files/qa-text-notes", undefined],
      ["POST", "/drive/v3/files/qa-doc-plan/permissions", { type: "anyone", role: "reader" }],
      ["POST", "/drive/v3/files/qa-doc-plan/accessproposals/qa-proposal-1:resolve", { action: "DENY" }],
      ["POST", "/drive/v3/files/qa-doc-plan/comments", { content: "Blocked" }],
      ["POST", "/v1/documents/qa-doc-plan:batchUpdate", { requests: [] }],
      ["PUT", "/v4/spreadsheets/qa-sheet-budget/values/Summary!A1?valueInputOption=USER_ENTERED", { values: [["X"]] }],
      ["POST", "/v1/presentations/qa-slide-deck:batchUpdate", { requests: [] }],
    ] as const) {
      const blocked = await jsonReq<{ error: { errors: { reason: string }[] } }>(`${origin}${path}`, method, readOnly.accessToken, payload);
      expect(blocked.status).toBe(403);
      expect(blocked.json.error.errors[0]?.reason).toBe("insufficientPermissions");
    }

    const upgraded = await mintToken(origin, [GOOGLE_DRIVE_SCOPE], { email: "personal@alpha.test", includeGrantedScopes: true });
    expect(upgraded.scope.split(" ")).toContain("https://www.googleapis.com/auth/gmail.readonly");
    expect(upgraded.scope.split(" ")).toContain(GOOGLE_DRIVE_SCOPE);

    const workToken = await mintToken(origin, [GOOGLE_DRIVE_SCOPE], { email: "work@alpha.test" });
    const workFiles = await jsonReq<{ files: { id: string }[] }>(`${origin}/drive/v3/files`, "GET", workToken.accessToken);
    expect(workFiles.json.files.map((f) => f.id)).toEqual(["work-file-1"]);
    const crossAccount = await jsonReq(`${origin}/drive/v3/files/qa-doc-plan`, "GET", workToken.accessToken);
    expect(crossAccount.status).toBe(404);
  });

  it("supports Drive v3 about, drives, real q parsing, all orderBy keys, and cursor pagination", async () => {
    const { accessToken } = await mintToken(origin, [GOOGLE_DRIVE_READONLY_SCOPE], { email: "personal@alpha.test" });

    const about = await jsonReq<{
      user: { emailAddress: string };
      storageQuota: { limit: string; usage: string; usageInDrive: string; usageInDriveTrash: string };
      folderColorPalette: string[];
      exportFormats: Record<string, string[]>;
    }>(`${origin}/drive/v3/about`, "GET", accessToken);
    expect(about.status).toBe(200);
    expect(about.json.user.emailAddress).toBe("personal@alpha.test");
    expect(Number(about.json.storageQuota.usage)).toBeGreaterThan(0);
    expect(about.json.folderColorPalette.length).toBe(24);
    expect(about.json.exportFormats[DRIVE_DOC_MIME]).toContain("application/pdf");

    const drives = await jsonReq<{ drives: { id: string; capabilities: { canDeleteChildren: boolean } }[] }>(
      `${origin}/drive/v3/drives`,
      "GET",
      accessToken,
    );
    expect(drives.status).toBe(200);
    expect(drives.json.drives.find((d) => d.id === "qa-shared-eng")?.capabilities.canDeleteChildren).toBe(true);
    expect(drives.json.drives.find((d) => d.id === "qa-shared-policy")?.capabilities.canDeleteChildren).toBe(false);

    const inFolder = await jsonReq<{ files: { id: string }[] }>(
      `${origin}/drive/v3/files?${new URLSearchParams({ q: "'qa-folder-projects' in parents and trashed = false", orderBy: "name asc" })}`,
      "GET",
      accessToken,
    );
    expect(inFolder.json.files.map((f) => f.id)).toEqual(["qa-img-mockup", "qa-doc-plan", "qa-sheet-budget"]);

    const starred = await jsonReq<{ files: { id: string }[] }>(
      `${origin}/drive/v3/files?${new URLSearchParams({ q: "starred = true and trashed = false", orderBy: "folder,name asc" })}`,
      "GET",
      accessToken,
    );
    expect(starred.json.files.map((f) => f.id)).toEqual(["qa-folder-projects", "qa-doc-plan"]);

    const shared = await jsonReq<{ files: { id: string }[] }>(
      `${origin}/drive/v3/files?${new URLSearchParams({ q: "sharedWithMe and trashed = false", orderBy: "sharedWithMeTime desc" })}`,
      "GET",
      accessToken,
    );
    expect(shared.json.files.map((f) => f.id)).toEqual(["qa-shared-roadmap"]);

    const fullTextDoc = await jsonReq<{ files: { id: string }[] }>(
      `${origin}/drive/v3/files?${new URLSearchParams({ q: "fullText contains '4500' and trashed = false" })}`,
      "GET",
      accessToken,
    );
    expect(fullTextDoc.json.files.map((f) => f.id)).toEqual(["qa-sheet-budget"]);

    const ownerFilter = await jsonReq<{ files: { id: string }[] }>(
      `${origin}/drive/v3/files?${new URLSearchParams({ q: "'lena@ruiz.example' in owners and 'me' in writers" })}`,
      "GET",
      accessToken,
    );
    expect(ownerFilter.json.files.map((f) => f.id)).toEqual(["qa-shared-roadmap"]);

    const nameAndMime = await jsonReq<{ files: { id: string }[] }>(
      `${origin}/drive/v3/files?${new URLSearchParams({
        q: `name contains 'contract' and mimeType = 'application/pdf' and modifiedTime > '2020-01-01T00:00:00Z'`,
      })}`,
      "GET",
      accessToken,
    );
    expect(nameAndMime.json.files.map((f) => f.id)).toEqual(["qa-pdf-contract"]);

    const sharedDriveItems = await jsonReq<{ files: { id: string }[] }>(
      `${origin}/drive/v3/files?${new URLSearchParams({
        q: "trashed = false",
        corpora: "drive",
        driveId: "qa-shared-eng",
        supportsAllDrives: "true",
        includeItemsFromAllDrives: "true",
      })}`,
      "GET",
      accessToken,
    );
    expect(sharedDriveItems.json.files.map((f) => f.id)).toEqual(["qa-eng-rfc"]);

    for (const orderBy of [
      "folder,name",
      "folder,modifiedTime desc",
      "modifiedByMeTime desc",
      "viewedByMeTime desc",
      "quotaBytesUsed desc",
    ]) {
      const sorted = await jsonReq<{ files: { id: string; quotaBytesUsed: string }[] }>(
        `${origin}/drive/v3/files?${new URLSearchParams({ q: "trashed = false", orderBy })}`,
        "GET",
        accessToken,
      );
      expect(sorted.status).toBe(200);
      expect(sorted.json.files.length).toBeGreaterThan(3);
      if (orderBy === "quotaBytesUsed desc") {
        expect(sorted.json.files[0]?.id).toBe("qa-video-demo");
      }
    }

    const collected: string[] = [];
    let pageToken: string | undefined;
    do {
      const params = new URLSearchParams({ q: "trashed = false", pageSize: "3", orderBy: "name asc" });
      if (pageToken !== undefined) params.set("pageToken", pageToken);
      const page = await jsonReq<{ files: { id: string }[]; nextPageToken?: string }>(
        `${origin}/drive/v3/files?${params.toString()}`,
        "GET",
        accessToken,
      );
      expect(page.status).toBe(200);
      expect(page.json.files.length).toBeLessThanOrEqual(3);
      collected.push(...page.json.files.map((f) => f.id));
      pageToken = page.json.nextPageToken;
    } while (pageToken !== undefined);
    expect(new Set(collected).size).toBe(collected.length);
    expect(collected.length).toBeGreaterThanOrEqual(9);
  });

  it("streams binary media with HTTP Range 206, enforces acknowledgeAbuse, exports Workspace docs, and supports 10 MiB LRO download fallback", async () => {
    const { accessToken } = await mintToken(origin, [GOOGLE_DRIVE_READONLY_SCOPE], { email: "personal@alpha.test" });

    const range1 = await fetch(`${origin}/drive/v3/files/qa-video-demo?alt=media`, {
      headers: { ...authHeader(accessToken), range: "bytes=0-1023" },
    });
    expect(range1.status).toBe(206);
    expect(range1.headers.get("content-range")).toBe("bytes 0-1023/65536");
    expect(range1.headers.get("accept-ranges")).toBe("bytes");
    const chunk1 = Buffer.from(await range1.arrayBuffer());
    expect(chunk1.length).toBe(1024);
    expect(chunk1[0]).toBe(0);
    expect(chunk1[250]).toBe(250);

    const suffix = await fetch(`${origin}/drive/v3/files/qa-video-demo?alt=media`, {
      headers: { ...authHeader(accessToken), range: "bytes=-16" },
    });
    expect(suffix.status).toBe(206);
    expect(suffix.headers.get("content-range")).toBe("bytes 65520-65535/65536");
    expect((await suffix.arrayBuffer()).byteLength).toBe(16);

    const badRange = await fetch(`${origin}/drive/v3/files/qa-video-demo?alt=media`, {
      headers: { ...authHeader(accessToken), range: "bytes=999999-1000000" },
    });
    expect(badRange.status).toBe(416);

    const blockedAbuse = await fetch(`${origin}/drive/v3/files/qa-abuse-file?alt=media`, { headers: authHeader(accessToken) });
    expect(blockedAbuse.status).toBe(403);
    const abuseBody = (await blockedAbuse.json()) as { error: { errors: { reason: string }[] } };
    expect(abuseBody.error.errors[0]?.reason).toBe("cannotDownloadAbusiveFile");

    const allowedAbuse = await fetch(`${origin}/drive/v3/files/qa-abuse-file?alt=media&acknowledgeAbuse=true`, { headers: authHeader(accessToken) });
    expect(allowedAbuse.status).toBe(200);
    expect(await allowedAbuse.text()).toBe("flagged-payload-bytes");

    const docPdf = await fetch(`${origin}/drive/v3/files/qa-doc-plan/export?mimeType=application/pdf`, { headers: authHeader(accessToken) });
    expect(docPdf.status).toBe(200);
    expect(Buffer.from(await docPdf.arrayBuffer()).toString("ascii").startsWith("%PDF-1.4")).toBe(true);

    const sheetCsv = await fetch(`${origin}/drive/v3/files/qa-sheet-budget/export?mimeType=text/csv`, { headers: authHeader(accessToken) });
    expect(sheetCsv.status).toBe(200);
    const csvText = await sheetCsv.text();
    expect(csvText).toContain("Total,4500");
    expect(csvText).toContain("Average,1500");

    const slideTxt = await fetch(`${origin}/drive/v3/files/qa-slide-deck/export?mimeType=text/plain`, { headers: authHeader(accessToken) });
    expect(slideTxt.status).toBe(200);
    expect(await slideTxt.text()).toContain("Alpha Phone Keynote");

    const tooLarge = await fetch(`${origin}/drive/v3/files/qa-large-doc/export?mimeType=application/pdf`, { headers: authHeader(accessToken) });
    expect(tooLarge.status).toBe(403);
    const largeErr = (await tooLarge.json()) as { error: { errors: { reason: string }[] } };
    expect(largeErr.error.errors[0]?.reason).toBe("exportSizeLimitExceeded");

    const fallbackOp = await jsonReq<{ name: string; done: boolean; response: { downloadUri: string } }>(
      `${origin}/drive/v3/files/qa-large-doc/download?mimeType=application/pdf`,
      "POST",
      accessToken,
    );
    expect(fallbackOp.status).toBe(200);
    expect(fallbackOp.json.done).toBe(true);
    const opPoll = await jsonReq<{ done: boolean }>(`${origin}/drive/v3/${fallbackOp.json.name}`, "GET", accessToken);
    expect(opPoll.status).toBe(200);
    expect(opPoll.json.done).toBe(true);
    const downloadedPdf = await fetch(fallbackOp.json.response.downloadUri);
    expect(downloadedPdf.status).toBe(200);
    expect(Buffer.from(await downloadedPdf.arrayBuffer()).toString("ascii").startsWith("%PDF-1.4")).toBe(true);
  });

  it("handles folder/shortcut creation, multipart & 256 KiB chunked resumable uploads, content PATCH revisions, move/copy/delete, and emptyTrash", async () => {
    const { accessToken } = await mintToken(origin, [GOOGLE_DRIVE_SCOPE], { email: "personal@alpha.test" });

    const folder = await jsonReq<{ id: string; folderColorRgb: string }>(
      `${origin}/drive/v3/files`,
      "POST",
      accessToken,
      { name: "Designs", mimeType: DRIVE_FOLDER_MIME, parents: ["root"], folderColorRgb: "#16a765" },
    );
    expect(folder.status).toBe(200);
    expect(folder.json.folderColorRgb).toBe("#16a765");

    const shortcut = await jsonReq<{ id: string; shortcutDetails: { targetId: string; targetMimeType: string } }>(
      `${origin}/drive/v3/files`,
      "POST",
      accessToken,
      { name: "Plan Shortcut", mimeType: DRIVE_SHORTCUT_MIME, parents: [folder.json.id], shortcutDetails: { targetId: "qa-doc-plan" } },
    );
    expect(shortcut.status).toBe(200);
    expect(shortcut.json.shortcutDetails).toEqual({ targetId: "qa-doc-plan", targetMimeType: DRIVE_DOC_MIME });

    const driveCreatedSheet = await jsonReq<{ id: string }>(`${origin}/drive/v3/files`, "POST", accessToken, { name: "From Drive Sheet", mimeType: DRIVE_SHEET_MIME });
    expect(driveCreatedSheet.status).toBe(200);
    expect((await jsonReq<{ properties: { title: string } }>(`${origin}/v4/spreadsheets/${driveCreatedSheet.json.id}`, "GET", accessToken)).json.properties.title).toBe("From Drive Sheet");

    const driveCreatedSlide = await jsonReq<{ id: string }>(`${origin}/drive/v3/files`, "POST", accessToken, { name: "From Drive Slide", mimeType: DRIVE_SLIDE_MIME });
    expect(driveCreatedSlide.status).toBe(200);
    expect((await jsonReq<{ title: string }>(`${origin}/v1/presentations/${driveCreatedSlide.json.id}`, "GET", accessToken)).json.title).toBe("From Drive Slide");

    const pngBytes = createPngFixture({ width: 16, height: 16, rgba: [234, 67, 53, 255] });
    const boundary = "alpha_multipart_boundary_123";
    const multiBody = Buffer.concat([
      Buffer.from(`--${boundary}\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n${JSON.stringify({ name: "Icon.png", parents: [folder.json.id] })}\r\n--${boundary}\r\nContent-Type: image/png\r\n\r\n`),
      pngBytes,
      Buffer.from(`\r\n--${boundary}--\r\n`),
    ]);
    const multiRes = await fetch(`${origin}/upload/drive/v3/files?uploadType=multipart`, {
      method: "POST",
      headers: { ...authHeader(accessToken), "content-type": `multipart/related; boundary=${boundary}` },
      body: multiBody,
    });
    expect(multiRes.status).toBe(200);
    const multiFile = (await multiRes.json()) as { id: string; size: string; headRevisionId: string };
    expect(Number(multiFile.size)).toBe(pngBytes.length);

    const downloadedPng = await fetch(`${origin}/drive/v3/files/${multiFile.id}?alt=media`, { headers: authHeader(accessToken) });
    expect(Buffer.from(await downloadedPng.arrayBuffer()).equals(pngBytes)).toBe(true);

    const totalLen = 256 * 1024 + 4096;
    const bigPayload = Buffer.alloc(totalLen);
    for (let i = 0; i < totalLen; i += 1) bigPayload[i] = (i * 7) % 256;

    const initRes = await fetch(`${origin}/upload/drive/v3/files?uploadType=resumable`, {
      method: "POST",
      headers: {
        ...authHeader(accessToken),
        "content-type": "application/json",
        "x-upload-content-type": "application/octet-stream",
        "x-upload-content-length": String(totalLen),
      },
      body: JSON.stringify({ name: "LargeAsset.bin", parents: [folder.json.id] }),
    });
    expect(initRes.status).toBe(200);
    const sessionUri = initRes.headers.get("location") ?? "";
    expect(sessionUri).toContain("upload_id=");

    const badAlign = await fetch(sessionUri, {
      method: "PUT",
      headers: { "content-range": `bytes 0-999/${totalLen}` },
      body: bigPayload.subarray(0, 1000),
    });
    expect(badAlign.status).toBe(400);

    const chunk1Res = await fetch(sessionUri, {
      method: "PUT",
      headers: { "content-range": `bytes 0-${256 * 1024 - 1}/${totalLen}` },
      body: bigPayload.subarray(0, 256 * 1024),
    });
    expect(chunk1Res.status).toBe(308);
    expect(chunk1Res.headers.get("range")).toBe(`bytes=0-${256 * 1024 - 1}`);

    const probeRes = await fetch(sessionUri, {
      method: "PUT",
      headers: { "content-range": `bytes */${totalLen}` },
    });
    expect(probeRes.status).toBe(308);
    expect(probeRes.headers.get("range")).toBe(`bytes=0-${256 * 1024 - 1}`);

    const chunk2Res = await fetch(sessionUri, {
      method: "PUT",
      headers: { "content-range": `bytes ${256 * 1024}-${totalLen - 1}/${totalLen}` },
      body: bigPayload.subarray(256 * 1024),
    });
    expect(chunk2Res.status).toBe(200);
    const uploadedBig = (await chunk2Res.json()) as { id: string; size: string; headRevisionId: string };
    expect(Number(uploadedBig.size)).toBe(totalLen);
    const readBig = await fetch(`${origin}/drive/v3/files/${uploadedBig.id}?alt=media`, { headers: authHeader(accessToken) });
    expect(Buffer.from(await readBig.arrayBuffer()).equals(bigPayload)).toBe(true);

    const beforeRev = uploadedBig.headRevisionId;
    const patchedUpload = await fetch(`${origin}/upload/drive/v3/files/${uploadedBig.id}?uploadType=media`, {
      method: "PATCH",
      headers: { ...authHeader(accessToken), "content-type": "text/plain" },
      body: "Updated content v2",
    });
    expect(patchedUpload.status).toBe(200);
    const patchedFile = (await patchedUpload.json()) as { headRevisionId: string };
    expect(patchedFile.headRevisionId).not.toBe(beforeRev);

    const revs = await jsonReq<{ revisions: { id: string }[] }>(`${origin}/drive/v3/files/${uploadedBig.id}/revisions`, "GET", accessToken);
    expect(revs.json.revisions.length).toBe(2);
    const oldRevMedia = await fetch(`${origin}/drive/v3/files/${uploadedBig.id}/revisions/${beforeRev}?alt=media`, { headers: authHeader(accessToken) });
    expect(Buffer.from(await oldRevMedia.arrayBuffer()).equals(bigPayload)).toBe(true);

    const moved = await jsonReq<{ name: string; parents: string[]; starred: boolean; description: string }>(
      `${origin}/drive/v3/files/${uploadedBig.id}?removeParents=${folder.json.id}&addParents=root`,
      "PATCH",
      accessToken,
      { name: "RenamedAsset.txt", starred: true, description: "Moved to root" },
    );
    expect(moved.status).toBe(200);
    expect(moved.json.parents).toEqual(["root"]);
    expect(moved.json.name).toBe("RenamedAsset.txt");
    expect(moved.json.starred).toBe(true);

    const copied = await jsonReq<{ id: string; name: string }>(`${origin}/drive/v3/files/${uploadedBig.id}/copy`, "POST", accessToken, { name: "CopiedAsset.txt" });
    expect(copied.status).toBe(200);
    expect(copied.json.name).toBe("CopiedAsset.txt");

    const delCopy = await fetch(`${origin}/drive/v3/files/${copied.json.id}`, { method: "DELETE", headers: authHeader(accessToken) });
    expect(delCopy.status).toBe(204);

    const policyTrashBlocked = await jsonReq<{ error: { errors: { reason: string }[] } }>(
      `${origin}/drive/v3/files/trash?driveId=qa-shared-policy`,
      "DELETE",
      accessToken,
    );
    expect(policyTrashBlocked.status).toBe(403);
    expect(policyTrashBlocked.json.error.errors[0]?.reason).toBe("insufficientFilePermissions");

    const engTrashOk = await fetch(`${origin}/drive/v3/files/trash?driveId=qa-shared-eng`, { method: "DELETE", headers: authHeader(accessToken) });
    expect(engTrashOk.status).toBe(204);
    expect((await fetch(`${origin}/drive/v3/files/qa-trashed-eng`, { headers: authHeader(accessToken) })).status).toBe(404);
    expect((await fetch(`${origin}/drive/v3/files/qa-trashed-my`, { headers: authHeader(accessToken) })).status).toBe(200);

    const myTrashOk = await fetch(`${origin}/drive/v3/files/trash`, { method: "DELETE", headers: authHeader(accessToken) });
    expect(myTrashOk.status).toBe(204);
    expect((await fetch(`${origin}/drive/v3/files/qa-trashed-my`, { headers: authHeader(accessToken) })).status).toBe(404);
  });

  it("handles permissions, access proposals, comments/replies, and Workspace revisions", async () => {
    const { accessToken } = await mintToken(origin, [GOOGLE_DRIVE_SCOPE], { email: "personal@alpha.test" });

    const createdPerm = await jsonReq<{ id: string; type: string; role: string }>(
      `${origin}/drive/v3/files/qa-doc-plan/permissions?sendNotificationEmail=true`,
      "POST",
      accessToken,
      { type: "anyone", role: "reader", allowFileDiscovery: false },
    );
    expect(createdPerm.status).toBe(200);
    expect(createdPerm.json.id).toBe("anyoneWithLink");

    const updatedPerm = await jsonReq<{ role: string }>(
      `${origin}/drive/v3/files/qa-doc-plan/permissions/${createdPerm.json.id}`,
      "PATCH",
      accessToken,
      { role: "commenter" },
    );
    expect(updatedPerm.status).toBe(200);
    expect(updatedPerm.json.role).toBe("commenter");

    const delPerm = await fetch(`${origin}/drive/v3/files/qa-doc-plan/permissions/${createdPerm.json.id}`, {
      method: "DELETE",
      headers: authHeader(accessToken),
    });
    expect(delPerm.status).toBe(204);

    const proposals = await jsonReq<{ accessProposals: { proposalId: string; requesterEmailAddress: string }[] }>(
      `${origin}/drive/v3/files/qa-doc-plan/accessproposals`,
      "GET",
      accessToken,
    );
    expect(proposals.json.accessProposals.map((p) => p.proposalId)).toEqual(["qa-proposal-1"]);

    const resolved = await jsonReq(
      `${origin}/drive/v3/files/qa-doc-plan/accessproposals/qa-proposal-1:resolve`,
      "POST",
      accessToken,
      { action: "ACCEPT", role: ["writer"] },
    );
    expect(resolved.status).toBe(200);
    const permsAfter = await jsonReq<{ permissions: { emailAddress?: string; role: string }[] }>(
      `${origin}/drive/v3/files/qa-doc-plan/permissions`,
      "GET",
      accessToken,
    );
    expect(permsAfter.json.permissions.some((p) => p.emailAddress === "noah@park.example" && p.role === "writer")).toBe(true);

    const newComment = await jsonReq<{ id: string; content: string; resolved: boolean }>(
      `${origin}/drive/v3/files/qa-doc-plan/comments`,
      "POST",
      accessToken,
      { content: "Check launch checklist section 2" },
    );
    expect(newComment.status).toBe(200);

    const reply = await jsonReq<{ id: string; action: string }>(
      `${origin}/drive/v3/files/qa-doc-plan/comments/${newComment.json.id}/replies`,
      "POST",
      accessToken,
      { content: "Verified and resolved", action: "resolve" },
    );
    expect(reply.status).toBe(200);
    const commentCheck = await jsonReq<{ resolved: boolean; replies: { id: string }[] }>(
      `${origin}/drive/v3/files/qa-doc-plan/comments/${newComment.json.id}`,
      "GET",
      accessToken,
    );
    expect(commentCheck.json.resolved).toBe(true);
    expect(commentCheck.json.replies.map((r) => r.id)).toEqual([reply.json.id]);

    const docRevs = await jsonReq<{ revisions: { id: string; exportLinks?: Record<string, string> }[] }>(
      `${origin}/drive/v3/files/qa-doc-plan/revisions`,
      "GET",
      accessToken,
    );
    expect(docRevs.status).toBe(200);
    expect(docRevs.json.revisions[0]?.exportLinks?.["application/pdf"]).toContain("/export?mimeType=");
  });

  it("supports Docs v1 create, get(includeTabsContent), batchUpdate operations, and requiredRevisionId conflict enforcement", async () => {
    const { accessToken } = await mintToken(origin, [GOOGLE_DRIVE_SCOPE], { email: "personal@alpha.test" });

    const created = await jsonReq<{ documentId: string; revisionId: string }>(
      `${origin}/v1/documents`,
      "POST",
      accessToken,
      { title: "Spec Draft" },
    );
    expect(created.status).toBe(200);
    const docId = created.json.documentId;

    const batch1 = await jsonReq<{
      writeControl: { requiredRevisionId: string };
      replies: Record<string, unknown>[];
    }>(
      `${origin}/v1/documents/${docId}:batchUpdate`,
      "POST",
      accessToken,
      {
        writeControl: { requiredRevisionId: created.json.revisionId },
        requests: [
          { insertText: { location: { index: 1 }, text: "Hello Alpha World" } },
          { updateTextStyle: { range: { startIndex: 1, endIndex: 6 }, textStyle: { bold: true }, fields: "bold" } },
          { updateParagraphStyle: { range: { startIndex: 1, endIndex: 6 }, paragraphStyle: { namedStyleType: "HEADING_1", alignment: "CENTER" }, fields: "namedStyleType,alignment" } },
          { createParagraphBullets: { range: { startIndex: 1, endIndex: 6 }, bulletPreset: "BULLET_CHECKBOX" } },
          { insertTable: { rows: 2, columns: 2, endOfSegmentLocation: {} } },
          { insertPageBreak: { endOfSegmentLocation: {} } },
          { insertInlineImage: { uri: "https://images.example.com/chart.png", endOfSegmentLocation: {} } },
          { replaceAllText: { containsText: { text: "Alpha", matchCase: true }, replaceText: "Eliza" } },
          { insertComment: { content: "Anchored Docs comment", anchor: { range: { startIndex: 1, endIndex: 6 } } } },
        ],
      },
    );
    expect(batch1.status).toBe(200);
    expect(batch1.json.writeControl.requiredRevisionId).not.toBe(created.json.revisionId);
    expect(batch1.json.replies.find((r) => "replaceAllText" in r)).toEqual({ replaceAllText: { occurrencesChanged: 1 } });

    const staleConflict = await jsonReq<{ error: { code: number; status: string } }>(
      `${origin}/v1/documents/${docId}:batchUpdate`,
      "POST",
      accessToken,
      {
        writeControl: { requiredRevisionId: created.json.revisionId },
        requests: [{ insertText: { location: { index: 1 }, text: "Should fail" } }],
      },
    );
    expect(staleConflict.status).toBe(400);
    expect(staleConflict.json.error.status).toBe("FAILED_PRECONDITION");

    const batch2 = await jsonReq<{ writeControl: { requiredRevisionId: string } }>(
      `${origin}/v1/documents/${docId}:batchUpdate`,
      "POST",
      accessToken,
      {
        writeControl: { requiredRevisionId: batch1.json.writeControl.requiredRevisionId },
        requests: [
          { deleteParagraphBullets: { range: { startIndex: 1, endIndex: 6 } } },
          { deleteContentRange: { range: { startIndex: 1, endIndex: 7 } } },
        ],
      },
    );
    expect(batch2.status).toBe(200);

    const fetched = await jsonReq<{
      title: string;
      tabs: { documentTab: { body: { content: Record<string, unknown>[] } } }[];
      inlineObjects: Record<string, unknown>;
    }>(`${origin}/v1/documents/${docId}?includeTabsContent=true`, "GET", accessToken);
    expect(fetched.status).toBe(200);
    expect(fetched.json.tabs.length).toBe(1);
    expect(Object.keys(fetched.json.inlineObjects).length).toBe(1);
    const bodyJson = JSON.stringify(fetched.json.tabs[0]?.documentTab.body.content);
    expect(bodyJson).toContain("Eliza World");
    expect(bodyJson).toContain('"table"');
    expect(bodyJson).toContain('"pageBreak"');

    const comments = await jsonReq<{ comments: { content: string }[] }>(`${origin}/drive/v3/files/${docId}/comments`, "GET", accessToken);
    expect(comments.json.comments.some((c) => c.content === "Anchored Docs comment")).toBe(true);

    const placed = await jsonReq<{ documentId: string }>(`${origin}/v1/documents`, "POST", accessToken, { title: "Placed" });
    const placedUrl = `${origin}/v1/documents/${placed.json.documentId}`;
    const place = (...requests: object[]) => jsonReq(`${placedUrl}:batchUpdate`, "POST", accessToken, { requests });
    expect((await place(
      { insertText: { location: { index: 1 }, text: "Hello" } },
      { insertInlineImage: { location: { index: 5 }, uri: "https://images.example.com/chart.png" } },
      { insertPageBreak: { location: { index: 3 } } },
      { insertTable: { location: { index: 1 }, rows: 1, columns: 1 } },
    )).status).toBe(200);
    expect((await place({ insertPageBreak: { location: { index: 99 } } })).status).toBe(400);
    const placedDoc = await jsonReq<{ body: { content: { table?: object; paragraph?: { elements: { textRun?: { content: string }; pageBreak?: object; inlineObjectElement?: object }[] } }[] } }>(placedUrl, "GET", accessToken);
    expect(placedDoc.json.body.content.slice(1).map((block) => block.table ? "table" : block.paragraph?.elements.map((el) => el.textRun?.content ?? (el.pageBreak ? "break" : "image")))).toEqual([
      ["\n"], "table", ["He", "break", "\n"], ["ll", "image", "o\n"],
    ]);
  });

  it("supports Sheets v4 formulas, values CRUD, and structural/formatting batchUpdate operations", async () => {
    const { accessToken } = await mintToken(origin, [GOOGLE_DRIVE_SCOPE], { email: "personal@alpha.test" });

    const created = await jsonReq<{ spreadsheetId: string }>(
      `${origin}/v4/spreadsheets`,
      "POST",
      accessToken,
      { properties: { title: "Metrics" } },
    );
    expect(created.status).toBe(200);
    const id = created.json.spreadsheetId;

    const putVals = await jsonReq<{ updatedCells: number }>(
      `${origin}/v4/spreadsheets/${id}/values/Sheet1!A1:B4?valueInputOption=USER_ENTERED`,
      "PUT",
      accessToken,
      {
        values: [
          ["Item", "Score"],
          ["Beta", 30],
          ["Alpha", 10],
          ["Gamma", 20],
        ],
      },
    );
    expect(putVals.status).toBe(200);
    expect(putVals.json.updatedCells).toBe(8);

    const appended = await jsonReq<{ updates: { updatedRange: string } }>(
      `${origin}/v4/spreadsheets/${id}/values/Sheet1!A1:B4:append?valueInputOption=USER_ENTERED`,
      "POST",
      accessToken,
      {
        values: [
          ["Total", "=SUM(B2:B4)"],
          ["Avg", "=AVERAGE(B2:B4)"],
          ["DoubleFirst", "=(B2+B3)*2"],
        ],
      },
    );
    expect(appended.status).toBe(200);

    const batchGet = await jsonReq<{ valueRanges: { values: unknown[][] }[] }>(
      `${origin}/v4/spreadsheets/${id}/values:batchGet?ranges=Sheet1!A5:B7&ranges=Sheet1!B5:B7&valueRenderOption=UNFORMATTED_VALUE`,
      "GET",
      accessToken,
    );
    expect(batchGet.status).toBe(200);
    expect(batchGet.json.valueRanges[0]?.values).toEqual([
      ["Total", 60],
      ["Avg", 20],
      ["DoubleFirst", 80],
    ]);

    const formulaView = await jsonReq<{ values: unknown[][] }>(
      `${origin}/v4/spreadsheets/${id}/values/Sheet1!B5:B6?valueRenderOption=FORMULA`,
      "GET",
      accessToken,
    );
    expect(formulaView.json.values).toEqual([["=SUM(B2:B4)"], ["=AVERAGE(B2:B4)"]]);

    const batchRes = await jsonReq<{ replies: Record<string, unknown>[] }>(
      `${origin}/v4/spreadsheets/${id}:batchUpdate`,
      "POST",
      accessToken,
      {
        requests: [
          { updateSheetProperties: { properties: { sheetId: 0, title: "Scores", gridProperties: { frozenRowCount: 1 } }, fields: "title,gridProperties.frozenRowCount" } },
          { sortRange: { range: { sheetId: 0, startRowIndex: 1, endRowIndex: 4, startColumnIndex: 0, endColumnIndex: 2 }, sortSpecs: [{ dimensionIndex: 1, sortOrder: "ASCENDING" }] } },
          { repeatCell: { range: { sheetId: 0, startRowIndex: 0, endRowIndex: 1, startColumnIndex: 0, endColumnIndex: 2 }, cell: { userEnteredFormat: { textFormat: { bold: true } } }, fields: "userEnteredFormat.textFormat.bold" } },
          { updateBorders: { range: { sheetId: 0, startRowIndex: 0, endRowIndex: 1, startColumnIndex: 0, endColumnIndex: 2 }, bottom: { style: "SOLID" } } },
          { mergeCells: { range: { sheetId: 0, startRowIndex: 8, endRowIndex: 9, startColumnIndex: 0, endColumnIndex: 2 }, mergeType: "MERGE_ALL" } },
          { setBasicFilter: { filter: { range: { sheetId: 0, startRowIndex: 0, endRowIndex: 4, startColumnIndex: 0, endColumnIndex: 2 } } } },
          { autoResizeDimensions: { dimensions: { sheetId: 0, dimension: "COLUMNS", startIndex: 0, endIndex: 2 } } },
          { addSheet: { properties: { title: "Scratch" } } },
          { duplicateSheet: { sourceSheetId: 0, newSheetName: "Scores Copy" } },
          { insertDimension: { range: { sheetId: 0, dimension: "ROWS", startIndex: 1, endIndex: 2 } } },
          { deleteDimension: { range: { sheetId: 0, dimension: "ROWS", startIndex: 1, endIndex: 2 } } },
        ],
      },
    );
    expect(batchRes.status).toBe(200);
    const addedSheetId = (batchRes.json.replies[7] as { addSheet: { properties: { sheetId: number } } }).addSheet.properties.sheetId;

    const delSheet = await jsonReq(
      `${origin}/v4/spreadsheets/${id}:batchUpdate`,
      "POST",
      accessToken,
      { requests: [{ deleteSheet: { sheetId: addedSheetId } }] },
    );
    expect(delSheet.status).toBe(200);

    const grid = await jsonReq<{
      sheets: {
        properties: { title: string; gridProperties: { frozenRowCount: number } };
        merges: unknown[];
        basicFilter: unknown;
        data: { rowData: { values: { formattedValue?: string; userEnteredFormat?: { textFormat?: { bold?: boolean } } }[] }[] }[];
      }[];
    }>(`${origin}/v4/spreadsheets/${id}?includeGridData=true&ranges=Scores!A1:B4`, "GET", accessToken);
    expect(grid.status).toBe(200);
    expect(grid.json.sheets.map((s) => s.properties.title)).toEqual(["Scores", "Scores Copy"]);
    expect(grid.json.sheets[0]?.properties.gridProperties.frozenRowCount).toBe(1);
    expect(grid.json.sheets[0]?.merges.length).toBe(1);
    expect(grid.json.sheets[0]?.basicFilter).toBeDefined();
    expect(grid.json.sheets[0]?.data[0]?.rowData[0]?.values[0]?.userEnteredFormat?.textFormat?.bold).toBe(true);
    expect(grid.json.sheets[0]?.data[0]?.rowData[1]?.values[0]?.formattedValue).toBe("Alpha");

    const cleared = await jsonReq(`${origin}/v4/spreadsheets/${id}/values/Scores!A5:B7:clear`, "POST", accessToken);
    expect(cleared.status).toBe(200);
    const afterClear = await jsonReq<{ values: unknown[][] }>(`${origin}/v4/spreadsheets/${id}/values/Scores!A5:B7`, "GET", accessToken);
    expect(afterClear.json.values).toEqual([]);

    const rename = (...more: object[]) => jsonReq(`${origin}/v4/spreadsheets/${id}:batchUpdate`, "POST", accessToken, {
      requests: [{ updateSheetProperties: { properties: { sheetId: 0, title: "50% plan" }, fields: "title" } }, ...more],
    });
    expect((await rename({ addSheet: { properties: { title: "Half" } } }, { deleteSheet: { sheetId: 9999 } })).status).toBe(400);
    const afterRefusal = await jsonReq<{ sheets: { properties: { title: string } }[] }>(`${origin}/v4/spreadsheets/${id}`, "GET", accessToken);
    expect(afterRefusal.json.sheets.map((s) => s.properties.title)).toEqual(["Scores", "Scores Copy"]);

    expect((await rename()).status).toBe(200);
    const percentCell = encodeURIComponent("'50% plan'!A1");
    expect((await jsonReq(`${origin}/v4/spreadsheets/${id}/values/${percentCell}?valueInputOption=RAW`, "PUT", accessToken, { values: [["Half"]] })).status).toBe(200);
    const percentRead = await jsonReq<{ valueRanges: { values: unknown[][] }[] }>(`${origin}/v4/spreadsheets/${id}/values:batchGet?ranges=${percentCell}`, "GET", accessToken);
    expect(percentRead.json.valueRanges[0]?.values).toEqual([["Half"]]);
  });

  it("supports Slides v1 create, thumbnails as real PNGs, speaker notes, batchUpdate operations, and requiredRevisionId conflicts", async () => {
    const { accessToken } = await mintToken(origin, [GOOGLE_DRIVE_SCOPE], { email: "personal@alpha.test" });

    const created = await jsonReq<{
      presentationId: string;
      revisionId: string;
      layouts: { objectId: string; layoutProperties: { displayName: string } }[];
      slides: { objectId: string; slideProperties: { notesPage: { notesProperties: { speakerNotesObjectId: string } } } }[];
    }>(`${origin}/v1/presentations`, "POST", accessToken, { title: "Q4 Review" });
    expect(created.status).toBe(200);
    const presId = created.json.presentationId;
    const firstSlide = created.json.slides[0];
    expect(firstSlide).toBeDefined();
    const firstSlideId = firstSlide?.objectId ?? "";
    const firstNotesId = firstSlide?.slideProperties.notesPage.notesProperties.speakerNotesObjectId ?? "";

    const batch1 = await jsonReq<{
      writeControl: { requiredRevisionId: string };
      replies: Record<string, unknown>[];
    }>(
      `${origin}/v1/presentations/${presId}:batchUpdate`,
      "POST",
      accessToken,
      {
        writeControl: { requiredRevisionId: created.json.revisionId },
        requests: [
          { createSlide: { objectId: "slide-custom", slideLayoutReference: { layoutId: "layout-title-body" } } },
          { createShape: { objectId: "box-1", shapeType: "TEXT_BOX", elementProperties: { pageObjectId: "slide-custom" } } },
          { insertText: { objectId: "box-1", text: "Hello Alpha Slides" } },
          { updateTextStyle: { objectId: "box-1", style: { bold: true }, fields: "bold" } },
          { insertText: { objectId: firstNotesId, text: "Speaker note draft" } },
          { updatePageProperties: { objectId: "slide-custom", pageProperties: { pageBackgroundFill: { solidFill: { color: { rgbColor: { red: 0.1, green: 0.3, blue: 0.9 } } } } }, fields: "pageBackgroundFill.solidFill" } },
          { createImage: { objectId: "img-1", url: "https://images.example.com/slide.png", elementProperties: { pageObjectId: "slide-custom" } } },
          { replaceAllText: { containsText: { text: "Alpha", matchCase: true }, replaceText: "Eliza" } },
          { duplicateObject: { objectId: "slide-custom" } },
          { updateSlidesPosition: { slideObjectIds: ["slide-custom"], insertionIndex: 0 } },
        ],
      },
    );
    expect(batch1.status).toBe(200);
    const dupId = (batch1.json.replies[8] as { duplicateObject: { objectId: string } }).duplicateObject.objectId;

    const stale = await jsonReq<{ error: { status: string } }>(
      `${origin}/v1/presentations/${presId}:batchUpdate`,
      "POST",
      accessToken,
      {
        writeControl: { requiredRevisionId: created.json.revisionId },
        requests: [{ deleteObject: { objectId: dupId } }],
      },
    );
    expect(stale.status).toBe(400);
    expect(stale.json.error.status).toBe("FAILED_PRECONDITION");

    const batch2 = await jsonReq(
      `${origin}/v1/presentations/${presId}:batchUpdate`,
      "POST",
      accessToken,
      {
        writeControl: { requiredRevisionId: batch1.json.writeControl.requiredRevisionId },
        requests: [
          { deleteText: { objectId: firstNotesId, textRange: { type: "FIXED_RANGE", startIndex: 8, endIndex: 13 } } },
          { deleteObject: { objectId: dupId } },
        ],
      },
    );
    expect(batch2.status).toBe(200);

    const fetched = await jsonReq<{
      slides: {
        objectId: string;
        slideProperties: { notesPage: { pageElements: { shape: { text: { textElements: { textRun: { content: string } }[] } } }[] } };
        pageElements: { objectId: string; shape?: { text: { textElements: { textRun: { content: string } }[] } }; image?: { contentUrl: string } }[];
      }[];
    }>(`${origin}/v1/presentations/${presId}`, "GET", accessToken);
    expect(fetched.json.slides.map((s) => s.objectId)).toEqual(["slide-custom", firstSlideId]);
    const box = fetched.json.slides[0]?.pageElements.find((el) => el.objectId === "box-1");
    expect(box?.shape?.text.textElements[0]?.textRun.content).toBe("Hello Eliza Slides");
    expect(fetched.json.slides[0]?.pageElements.some((el) => el.objectId === "img-1" && el.image?.contentUrl === "https://images.example.com/slide.png")).toBe(true);
    expect(fetched.json.slides[1]?.slideProperties.notesPage.pageElements[0]?.shape.text.textElements[0]?.textRun.content).toBe("Speaker draft");

    const thumbMeta = await jsonReq<{ width: number; height: number; contentUrl: string }>(
      `${origin}/v1/presentations/${presId}/pages/slide-custom/thumbnail?thumbnailProperties.thumbnailSize=LARGE`,
      "GET",
      accessToken,
    );
    expect(thumbMeta.status).toBe(200);
    expect(thumbMeta.json.width).toBe(1600);
    expect(thumbMeta.json.height).toBe(900);
    const pngRes = await fetch(thumbMeta.json.contentUrl);
    expect(pngRes.status).toBe(200);
    expect(pngRes.headers.get("content-type")).toBe("image/png");
    const pngBuf = Buffer.from(await pngRes.arrayBuffer());
    expect(pngBuf.subarray(0, 8).equals(Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]))).toBe(true);

    const orderAfter = async (...requests: object[]) => {
      expect((await jsonReq(`${origin}/v1/presentations/${presId}:batchUpdate`, "POST", accessToken, { requests })).status).toBe(200);
      return (await jsonReq<{ slides: { objectId: string }[] }>(`${origin}/v1/presentations/${presId}`, "GET", accessToken)).json.slides.map((s) => s.objectId);
    };
    const moveFirst = (insertionIndex: number) => ({ updateSlidesPosition: { slideObjectIds: ["slide-custom"], insertionIndex } });
    expect(await orderAfter({ createSlide: { objectId: "slide-last" } }, moveFirst(1))).toEqual(["slide-custom", firstSlideId, "slide-last"]);
    expect(await orderAfter(moveFirst(2))).toEqual([firstSlideId, "slide-custom", "slide-last"]);
  });

  it("injects 429, 403, 412, 500, and custom Drive faults via FaultArmory and resets cleanly", async () => {
    const { accessToken } = await mintToken(origin, [GOOGLE_DRIVE_SCOPE], { email: "personal@alpha.test" });

    await jsonReq(`${origin}/__control/fault`, "POST", undefined, {
      rules: [
        { method: "GET", path: "/drive/v3/files", status: 429, retryAfter: 30, remaining: 1 },
        { method: "PATCH", path: "/drive/v3/files/*", status: 412, remaining: 1 },
        { method: "GET", path: "/v1/documents/*", status: 500, remaining: 1 },
        {
          method: "GET",
          path: "/drive/v3/files/*/export",
          status: 403,
          remaining: 1,
          body: {
            error: {
              code: 403,
              message: "This file is too large to be exported.",
              status: "PERMISSION_DENIED",
              errors: [{ domain: "global", reason: "exportSizeLimitExceeded", message: "This file is too large to be exported." }],
            },
          },
        },
      ],
    });

    const f429 = await jsonReq<{ error: { code: number; status: string } }>(`${origin}/drive/v3/files`, "GET", accessToken);
    expect(f429.status).toBe(429);
    expect(f429.headers.get("retry-after")).toBe("30");
    expect(f429.json.error.status).toBe("RESOURCE_EXHAUSTED");
    expect((await jsonReq(`${origin}/drive/v3/files`, "GET", accessToken)).status).toBe(200);

    const f412 = await jsonReq<{ error: { status: string } }>(`${origin}/drive/v3/files/qa-doc-plan`, "PATCH", accessToken, { starred: false });
    expect(f412.status).toBe(412);
    expect(f412.json.error.status).toBe("FAILED_PRECONDITION");

    const f500 = await jsonReq<{ error: { status: string } }>(`${origin}/v1/documents/qa-doc-plan`, "GET", accessToken);
    expect(f500.status).toBe(500);
    expect(f500.json.error.status).toBe("INTERNAL");

    const fExport = await jsonReq<{ error: { errors: { reason: string }[] } }>(
      `${origin}/drive/v3/files/qa-doc-plan/export?mimeType=application/pdf`,
      "GET",
      accessToken,
    );
    expect(fExport.status).toBe(403);
    expect(fExport.json.error.errors[0]?.reason).toBe("exportSizeLimitExceeded");

    const fake = googleGmailFake(buildSeed(), CLIENT_SECRET);
    const armDirect = fake("POST", new URL("http://127.0.0.1/__control/fault"), {}, JSON.stringify({ path: "/drive/v3/*", status: 403, remaining: 1 }));
    expect(armDirect?.status).toBe(200);
    const clearDirect = fake("DELETE", new URL("http://127.0.0.1/__control/fault"), {}, "");
    expect(clearDirect?.status).toBe(200);

    const created = await jsonReq<{ id: string }>(`${origin}/drive/v3/files`, "POST", accessToken, { name: "Temp", mimeType: DRIVE_FOLDER_MIME });
    expect(created.status).toBe(200);
    const stateBefore = await jsonReq<{ state: { accounts: { driveFileCount: number }[] } }>(`${origin}/__control/state`, "GET");
    const countBefore = stateBefore.json.state.accounts[0]?.driveFileCount ?? 0;
    expect(countBefore).toBeGreaterThan(0);
    await fetch(`${origin}/__control/reset`, { method: "POST" });
    const stateAfter = await jsonReq<{ state: { accounts: { driveFileCount: number }[] } }>(`${origin}/__control/state`, "GET");
    expect(stateAfter.json.state.accounts[0]?.driveFileCount).toBe(countBefore - 1);
  });
});
