import { createHash } from "node:crypto";
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { boardConfigurationPath, vendorManifestPath, type verifyDeviceSource } from "@elizaos/os";
import { Schema } from "effect";
import release from "../aosp/pixel10a-release.json" with { type: "json" };
import product from "../aosp/pixel10a.json" with { type: "json" };

const asset = (file: string) => fileURLToPath(import.meta.resolve(`@elizaos/os/aosp/${file}`));
const digest = (bytes: Buffer) => createHash("sha256").update(bytes).digest("hex");
const selectedInventory = Schema.decodeUnknownSync(Schema.Struct({
  profiles: Schema.Struct({ pixel10a: Schema.Struct({ sourceInventory: Schema.Struct({ sha256: Schema.String }) }) }),
}));
const cameraInventory = Schema.decodeUnknownSync(Schema.Struct({
  overrides: Schema.Array(Schema.Union([
    Schema.Struct({ path: Schema.String, sizeBytes: Schema.Number, sha256: Schema.String }),
    Schema.Struct({ path: Schema.String, link: Schema.String }),
  ])),
}));
const reviewed = {
  catalog: asset("aosp.lock.json"), catalogSha256: release.sourceLock.catalogSha256, inventorySha256: release.sourceLock.sha256,
  releaseConfig: product.releaseConfig, codename: release.device.codename,
};

export function soongNativePatch() {
  const manifestFile = asset("patches/soong-app-native/manifest.json");
  return { name: "soong-app-native", manifestFile, manifestSha256: digest(readFileSync(manifestFile)),
    patchFile: asset("patches/soong-app-native/soong-app-native.patch") };
}

/** Source changes required in both Pixel image build and signing guests. */
export function pixelImagePatches() {
  const alarm = new URL("../aosp/branding/alarm-volume/", import.meta.url);
  const manifestFile = fileURLToPath(new URL("manifest.json", alarm));
  return [soongNativePatch(), {
    name: "alpha-alarm-volume", manifestFile, manifestSha256: digest(readFileSync(manifestFile)),
    patchFile: fileURLToPath(new URL("alpha-alarm-volume.patch", alarm)),
  }];
}

type SourceInputs = Pick<Parameters<typeof verifyDeviceSource>[0], "sourceRoot" | "patches"> & { readonly factory: string };

/** Regular-file overrides from the exact physical inventory admitted by the source verifier. */
export function pixelCameraOverrides(verifiedDigest: string, file = fileURLToPath(import.meta.resolve(release.sourceLock.file))) {
  const bytes = readFileSync(file);
  if (digest(bytes) !== verifiedDigest) throw new Error("The camera override inventory differs from the verified Pixel source lock");
  return cameraInventory(JSON.parse(bytes.toString("utf8"))).overrides.filter((entry) => "sha256" in entry);
}

/** Binds the SDK profile catalog and its selected physical inventory to Alpha's reviewed product. */
export function pixelSourceRequest({ sourceRoot, factory, patches = pixelImagePatches() }: SourceInputs, review = reviewed) {
  const catalog = readFileSync(review.catalog);
  if (digest(catalog) !== review.catalogSha256 ||
    selectedInventory(JSON.parse(catalog.toString("utf8"))).profiles.pixel10a.sourceInventory.sha256 !== review.inventorySha256) {
    throw new Error("The Pixel SDK catalog or its selected source inventory differs from Alpha's release pin");
  }
  const boardConfiguration = boardConfigurationPath(review.releaseConfig);
  const vendorManifest = vendorManifestPath(review.codename);
  if (boardConfiguration === undefined || vendorManifest === undefined) throw new Error("Invalid Pixel release configuration or codename");
  return { profile: { name: "pixel10a", file: review.catalog, sha256: review.catalogSha256 },
    sourceRoot, factory, boardConfiguration, vendorManifest, patches };
}
