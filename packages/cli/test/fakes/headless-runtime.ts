import { readFileSync } from "node:fs";

const inventory = JSON.parse(readFileSync(new URL("../../../../apps/app/aosp/headless-runtime.json", import.meta.url), "utf8")) as Record<string, string>;

export function runtimeEntries(...abis: string[]) {
  return abis.flatMap((abi) => Object.values(inventory).map((name) => `lib/${abi}/${name}`));
}

export function libraryBytes(entry: string) {
  const header = Buffer.alloc(64);
  header.write("\x7fELF\x02\x01\x01", "binary");
  header.writeUInt16LE(3, 16);
  header.writeUInt16LE(entry.includes("/arm64-v8a/") ? 183 : 62, 18);
  return Buffer.concat([header, Buffer.from(entry)]);
}
