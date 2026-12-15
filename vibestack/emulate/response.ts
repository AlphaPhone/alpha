export async function readBoundedBytes(res: Response, maxBodyBytes: number): Promise<Uint8Array<ArrayBuffer>> {
  const declaredHeader = res.headers.get("content-length");
  if (declaredHeader !== null && declaredHeader.trim() !== "") {
    const declared = Number(declaredHeader);
    if (Number.isFinite(declared) && declared > maxBodyBytes) {
      void res.body?.cancel().catch(() => undefined);
      throw new Error(`Response body exceeds maximum size (${maxBodyBytes} bytes)`);
    }
  }
  if (!res.body) {
    const bytes = new Uint8Array(await res.arrayBuffer());
    if (bytes.byteLength > maxBodyBytes) {
      throw new Error(`Response body exceeds maximum size (${maxBodyBytes} bytes)`);
    }
    return bytes;
  }
  const reader = res.body.getReader();
  const chunks: Uint8Array[] = [];
  let total = 0;
  try {
    while (true) {
      const { done, value } = await reader.read();
      if (done) break;
      if (!value || value.byteLength === 0) continue;
      total += value.byteLength;
      if (total > maxBodyBytes) {
        await reader.cancel().catch(() => undefined);
        throw new Error(`Response body exceeds maximum size (${maxBodyBytes} bytes)`);
      }
      chunks.push(value);
    }
  } finally {
    reader.releaseLock();
  }
  const bytes = new Uint8Array(total);
  let offset = 0;
  for (const chunk of chunks) {
    bytes.set(chunk, offset);
    offset += chunk.byteLength;
  }
  return bytes;
}
