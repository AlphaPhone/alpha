import fs from "node:fs";
import path from "node:path";
import { afterAll, describe, expect, it } from "vitest";
import type { ResolvedOwnerConfig } from "../../config.ts";
import { ensureTargetsLoaded, getTarget } from "../index.ts";
import { buildKotlinReplayMain, emitKotlinModule, kotlinTarget } from "../kotlin.ts";
import { collectTargetFastStamps } from "../stamps.ts";
import { emitSwiftModule, extractNativeModuleSpec, serializeExactJson, swiftTarget } from "../swift.ts";
import { readSpecs } from "../../parse.ts";
import {
  compileSpecMarkdown,
  compileSpecsWithQuint,
  createTempTracker,
  makeTestMemory,
  makeTestOwnerConfig,
  writeEmittedFiles,
  writeTestFiles,
} from "./_helpers.ts";

const temps = createTempTracker();
const makeTempDir = temps.makeTempDir;

afterAll(() => temps.cleanup());

/** A stand-in for a tool: a Node script, started through a shell launcher where `sh` runs it and a `.cmd` on Windows. */
function fakeTool(dir: string, name: string, script: string): void {
  const main = path.join(dir, `${name}.mjs`);
  fs.writeFileSync(main, `const args = process.argv.slice(2);\n${script}\n`, "utf8");
  if (process.platform === "win32") {
    fs.writeFileSync(path.join(dir, name.endsWith(".bat") ? name : `${name}.cmd`), `@"${process.execPath}" "${main}" %*\r\n`, "utf8");
  } else {
    fs.writeFileSync(path.join(dir, name), `#!/bin/sh\nexec "${process.execPath}" "${main}" "$@"\n`, { mode: 0o755 });
  }
}

const COUNTER_SPEC_MD = `# Counter

## Types

### Counter types

\`\`\`quint
type Mode = Ready | Frozen

type State = {
  mode: Mode,
  count: int
}
\`\`\`

## Initial state

### Starts ready at zero

\`\`\`quint
pure val initial: State = { mode: Ready, count: 0 }
\`\`\`

## Transitions

### Increment counter

\`\`\`quint
pure def canIncrement(s: State, delta: int): bool =
  s.mode == Ready and delta > 0

pure def increment(s: State, delta: int): State =
  { ...s, count: s.count + delta }
\`\`\`

### Freeze counter

\`\`\`quint
pure def canFreeze(s: State): bool =
  s.mode == Ready

pure def freeze(s: State): State =
  { ...s, mode: Frozen }
\`\`\`

## Rules

### Count never goes negative

\`\`\`quint
pure def alwaysNonNegative(s: State): bool = s.count >= 0
\`\`\`
`;

const TICKET_SPEC_MD = `# Ticket

## Types

### Ticket types

\`\`\`quint
type Status = open_order | closed_order
type State = { label: str, counts: Status -> int }
\`\`\`

## Initial state

### Nothing ordered

\`\`\`quint
pure val initial: State = { label: "none", counts: Map(open_order -> 0) }
\`\`\`

## Transitions

### Relabel

\`\`\`quint
pure def relabel(s: State): State = { ...s, label: "US$state" }
\`\`\`
`;

const SHOP_SPECS_MD = {
  "spec/stock.md": `# Stock

## Types

### Stock types

\`\`\`quint
type Item = { id: str, qty: int }
type Kind = Small | Big
\`\`\`

### Items are clamped to the shelf

\`\`\`quint
pure val SHELF = 5
pure def clamp(n: int): int = if (n > SHELF) SHELF else n
\`\`\`
`,
  "spec/cart.md": `# Cart

## Types

### Cart types

\`\`\`quint
import stock.* from "./stock"

type Phase = Empty | Filled({ items: List[Item], n: int })
type State = { phase: Phase, prices: int -> int, seen: Kind -> int }
\`\`\`

## Initial state

### Starts empty

\`\`\`quint
pure val LIMIT = 2
pure val initial: State = { phase: Empty, prices: Map(), seen: Map() }
\`\`\`

## Transitions

### Add an item

\`\`\`quint
pure def withItem(p: Phase, added: Item): Phase = match p {
  | Empty => Filled({ items: List(added), n: 1 })
  | Filled(f) => Filled({ ...f, items: f.items.append(added) })
}

pure def add(s: State, id: str, qty: int): State = {
  phase: withItem(s.phase, { id: id, qty: clamp(qty) }),
  prices: s.prices.put(qty, SHELF),
  seen: s.seen.put(if (qty > LIMIT) Big else Small, qty)
}
\`\`\`

### Keep the large items

\`\`\`quint
pure def largeOf(p: Phase): Phase = match p {
  | Empty => Empty
  | Filled(f) => Filled({ items: f.items.select(i => i.qty > LIMIT), n: f.items.foldl(0, (sum, i) => sum + i.qty) })
}

pure def keepLarge(s: State): State = { ...s, phase: largeOf(s.phase) }
\`\`\`
`,
  "spec/door.md": `# Door

## Types

### Door types

\`\`\`quint
import stock.* from "./stock"

type State = Open | Shut
type Type = Key | Code
type StockItem = { item: Item, how: Type }
\`\`\`

## Initial state

### Starts shut

\`\`\`quint
pure val initial: State = Shut
\`\`\`

## Transitions

### Open the door

\`\`\`quint
pure def keyed(id: str): StockItem = { item: { id: id, qty: 1 }, how: Key }
pure val givenValues = Set(keyed("door"), { ...keyed("door"), how: Code })
pure def open(s: State, given: StockItem): State = if (given == keyed("door")) Open else s
\`\`\`
`,
};

function expectEachInputFingerprinted(target: typeof swiftTarget, ownerDir: string, files: readonly string[]): void {
  const inputs = () => [
    target.inputFingerprint?.(ownerDir, "tests", "normal"),
    JSON.stringify(collectTargetFastStamps(target.id, ownerDir, ownerDir)),
  ];
  for (const file of files) {
    const before = inputs();
    writeTestFiles(ownerDir, { [file]: "changed\n" });
    const after = inputs();
    expect(after.map((value, i) => value === before[i]), file).toEqual([false, false]);
  }
}

function makeSwiftOwner(overrides: Partial<ResolvedOwnerConfig> = {}): ResolvedOwnerConfig {
  return makeTestOwnerConfig("swift", "skip", "custom", {
    area: "ios",
    dir: "ios",
    ...overrides,
  });
}

function makeKotlinOwner(overrides: Partial<ResolvedOwnerConfig> = {}): ResolvedOwnerConfig {
  return makeTestOwnerConfig("kotlin", "skip", "custom", {
    area: "android",
    dir: "android",
    ...overrides,
  });
}

async function expectCustomTestPass(
  target: typeof swiftTarget,
  root: string,
  ownerDir: string,
  dirPrefix: string,
  owner: ResolvedOwnerConfig,
  specs: Parameters<NonNullable<typeof swiftTarget.runTests>>[0]["specs"],
  memory: ReturnType<typeof makeTestMemory>,
) {
  const res = await target.runTests?.({ root, ownerDir, dirPrefix, owner, specs, mode: "normal", fresh: true, memory });
  expect(res?.ok, res?.detail).toBe(true);
  expect(res?.summary).toContain("custom tests pass");
}

describe("Swift and Kotlin TargetBackends", () => {
  it.concurrent("registers swiftTarget and kotlinTarget in the target registry", async () => {
    await ensureTargetsLoaded(["swift", "kotlin"]);
    expect(getTarget("swift")).toBe(swiftTarget);
    expect(getTarget("kotlin")).toBe(kotlinTarget);
    expect(swiftTarget.isTestFile?.("Tests/CounterTests.swift")).toBe(true);
    expect(swiftTarget.isTestFile?.("Sources/Counter.swift")).toBe(false);
    expect(kotlinTarget.isTestFile?.("test/CounterTest.kt")).toBe(true);
    expect(kotlinTarget.isTestFile?.("src/Counter.kt")).toBe(false);
    expectEachInputFingerprinted(kotlinTarget, makeTempDir("vs-kotlin-inputs-"), [
      "src/main/kotlin/A.kt", "src/main/java/A.java", "src/test/resources/x.json", "gradle/libs.versions.toml", "gradle.properties", "gradle/wrapper/gradle-wrapper.properties",
    ]);
    expectEachInputFingerprinted(swiftTarget, makeTempDir("vs-swift-inputs-"), [
      "Sources/A/A.swift", "Sources/CA/a.c", "Sources/CA/include/a.h", "Tests/ATests/Resources/x.json",
    ]);
  });

  it.concurrent("emits idiomatic Swift 6, typechecks with swiftc 6.3.1, replays Quint traces, and runs self-tests + custom testCommand", async () => {
    const { specs, models, model } = await compileSpecMarkdown(makeTempDir, "counter", COUNTER_SPEC_MD, "vs-swift");
    const emittedMod = emitSwiftModule(model.ir);

    expect(emittedMod.bridgePath).toBe("CounterBridge.swift");
    expect(emittedMod.testPath).toBe("Tests/CounterTests.swift");
    expect(emittedMod.bridgeContent).toContain("Codable, Equatable, Hashable, Sendable");
    expect(emittedMod.bridgeContent).toContain("public enum CounterCoreError");
    expect(emittedMod.bridgeContent).toContain("public enum CounterEvent");
    expect(emittedMod.bridgeContent).toContain("public enum CounterSpec");
    expect(emittedMod.bridgeContent).toContain("public static func parseState");
    expect(emittedMod.bridgeContent).toContain("public static func parseEvent");
    expect(emittedMod.bridgeContent).toContain("public protocol CounterBridge: Sendable");
    expect(emittedMod.bridgeContent).toContain("public struct ReferenceCounterBridge: CounterBridge");

    const root = makeTempDir("vs-swift-live-");
    const ownerDir = path.join(root, "ios");
    const owner = makeSwiftOwner();
    const emitted = await swiftTarget.emitOwner({
      root,
      ownerDir,
      namespace: "ios",
      owner,
      specs,
      models,
      needed: ["counter"],
    });
    writeEmittedFiles(path.join(ownerDir, "gen"), emitted.files);

    const mem = makeTestMemory(root);
    const tc1 = await swiftTarget.typecheck({
      root,
      ownerDir,
      dirPrefix: "ios",
      owner,
      memory: mem,
    });
    expect(tc1?.ok, tc1?.detail).toBe(true);

    const tc2 = await swiftTarget.typecheck({
      root,
      ownerDir,
      dirPrefix: "ios",
      owner,
      memory: mem,
    });
    expect(tc2?.ok, tc2?.detail).toBe(true);
    expect(tc2?.summary).toContain("(cached)");

    const counterSpec = specs.find((s) => s.name === "counter")!;
    const validTraces = [[
      { state: { mode: "Ready", count: 0 } },
      { event: { type: "increment", delta: 3 }, state: { mode: "Ready", count: 3 } },
      { event: { type: "freeze" }, state: { mode: "Frozen", count: 3 } },
    ]];

    const replay1 = await swiftTarget.replay?.({
      root,
      ownerDir,
      owner,
      spec: counterSpec,
      model,
      traces: validTraces,
      wireRoundtrip: true,
      memory: mem,
    });
    expect(replay1?.ok, replay1?.detail).toBe(true);
    expect(replay1?.summary).toContain("generated Swift agrees with Quint");

    const replay2 = await swiftTarget.replay?.({
      root,
      ownerDir,
      owner,
      spec: counterSpec,
      model,
      traces: validTraces,
      wireRoundtrip: true,
      memory: mem,
    });
    expect(replay2?.ok, replay2?.detail).toBe(true);
    expect(replay2?.summary).toContain("(cached)");

    const badTraces = [[
      { state: { mode: "Ready", count: 0 } },
      { event: { type: "increment", delta: 3 }, state: { mode: "Ready", count: 99 } },
    ]];
    const badReplay = await swiftTarget.replay?.({
      root,
      ownerDir,
      owner,
      spec: counterSpec,
      model,
      traces: badTraces,
      memory: mem,
    });
    expect(badReplay?.ok).toBe(false);
    expect(badReplay?.detail).toContain("state mismatch");

    const selfTests = await swiftTarget.runTests?.({
      root,
      ownerDir,
      dirPrefix: "ios",
      owner,
      specs,
      mode: "normal",
      fresh: true,
      memory: mem,
    });
    expect(selfTests?.ok, selfTests?.detail).toBe(true);

    await expectCustomTestPass(swiftTarget, root, ownerDir, "ios", makeSwiftOwner({ testCommand: "echo custom-swift-ok" }), specs, mem);

    const fp = await swiftTarget.fingerprint(ownerDir);
    expect(fp.id).toBe("swift");
    expect(fp.version).not.toBe("unknown");
    expect(swiftTarget.fastStamps?.(root, ownerDir).length).toBeGreaterThan(0);
    expect(swiftTarget.inputFingerprint?.(ownerDir, "types", "normal")).toBeTruthy();

    // Standalone user .swift files without Package.swift are also typechecked
    fs.mkdirSync(path.join(ownerDir, "Sources"), { recursive: true });
    fs.writeFileSync(path.join(ownerDir, "Sources", "BadUser.swift"), "let broken: Int = \"not-an-int\"\n", "utf8");
    const badUserTc = await swiftTarget.typecheck({
      root,
      ownerDir,
      dirPrefix: "ios",
      owner,
      memory: makeTestMemory(root),
    });
    expect(badUserTc?.ok).toBe(false);
    fs.rmSync(path.join(ownerDir, "Sources", "BadUser.swift"), { force: true });
  }, 60_000);

  it.concurrent("replays Swift modules that import a spec, share a type name, key maps by int and enum, and hold a tagged or enum state", async () => {
    const root = makeTempDir("vs-swift-shop-");
    const specs = readSpecs(root, SHOP_SPECS_MD);
    const { models } = await compileSpecsWithQuint(specs, makeTempDir("vs-swift-shop-qnt-"));
    const ownerDir = path.join(root, "ios");
    const shop = { root, ownerDir, owner: makeSwiftOwner(), memory: makeTestMemory(root) };
    const emitted = await swiftTarget.emitOwner({ ...shop, namespace: "ios", specs, models, needed: ["cart", "door"] });
    writeEmittedFiles(path.join(ownerDir, "gen"), emitted.files);
    const types = await swiftTarget.typecheck({ ...shop, dirPrefix: "ios" });
    expect(types?.ok, types?.detail).toBe(true);

    const replay = (name: string, trace: { state: unknown; event?: { type: string; [field: string]: unknown } }[]) => swiftTarget.replay?.({
      ...shop, spec: specs.find((s) => s.name === name)!, model: models.get(name)!, traces: [trace], wireRoundtrip: true,
    });
    const cartReplay = await replay("cart", [
      { state: { phase: { tag: "Empty" }, prices: {}, seen: {} } },
      {
        event: { type: "add", id: "a", qty: 9 },
        state: { phase: { tag: "Filled", items: [{ id: "a", qty: 5 }], n: 1 }, prices: { 9: 5 }, seen: { Big: 9 } },
      },
      {
        event: { type: "add", id: "b", qty: 1 },
        state: { phase: { tag: "Filled", items: [{ id: "a", qty: 5 }, { id: "b", qty: 1 }], n: 1 }, prices: { 1: 5, 9: 5 }, seen: { Big: 9, Small: 1 } },
      },
      {
        event: { type: "keepLarge" },
        state: { phase: { tag: "Filled", items: [{ id: "a", qty: 5 }], n: 6 }, prices: { 1: 5, 9: 5 }, seen: { Big: 9, Small: 1 } },
      },
    ]);
    expect(cartReplay?.ok, cartReplay?.detail).toBe(true);
    const open = { type: "open", given: { item: { id: "door", qty: 1 }, how: "Key" } };
    const doorReplay = await replay("door", [{ state: "Shut" }, { event: open, state: "Open" }]);
    expect(doorReplay?.ok, doorReplay?.detail).toBe(true);
    const badDoorReplay = await replay("door", [{ state: "Shut" }, { event: open, state: "Shut" }]);
    expect(badDoorReplay?.ok).toBe(false);
    expect(badDoorReplay?.detail).toContain("state mismatch");
  }, 120_000);

  it.concurrent("validates bounded ints and bigint precision, preserves Kotlin enum wireName and JSON escapes, and emits real Kotlin trace replay", async () => {
    const BOUNDED_ENUM_SPEC = `# Bounded Ledger

## Types

### Ledger types

\`\`\`quint
import num.* from "./num"

type U8 = int
type Status = open_order | closed_order

type State = {
  status: Status,
  level: U8
}
\`\`\`

## Initial state

### Initial

\`\`\`quint
pure val initial: State = { status: open_order, level: 1 }
\`\`\`

## Transitions

### Set level

\`\`\`quint
pure def canBump(s: State, delta: U8): bool =
  s.status == open_order and delta > 0 and s.level + delta <= 255

pure def bump(s: State, delta: U8): State =
  { ...s, level: s.level + delta }
\`\`\`

## Rules

### Level non-negative

\`\`\`quint
pure def alwaysValid(s: State): bool = s.level >= 0
\`\`\`
`;
    const { specs, models, model } = await compileSpecMarkdown(makeTempDir, "ledger", BOUNDED_ENUM_SPEC, "vs-nat-bounds");
    const swiftMod = emitSwiftModule(model.ir);
    const ktMod = emitKotlinModule(model.ir);
    const nativeSpec = extractNativeModuleSpec(model.ir);

    expect(swiftMod.bridgeContent).toContain("Int64(255)");
    expect(ktMod.bridgeContent).toContain('enum class Status(val wireName: String)');
    expect(ktMod.bridgeContent).toContain('OpenOrder("open_order")');
    expect(ktMod.bridgeContent).toContain('it.wireName == _s || it.name == _s');
    expect(ktMod.bridgeContent).toContain("in 0L..255L");
    expect(ktMod.bridgeContent).toContain("'u' -> {");
    expect(ktMod.bridgeContent).toContain("src[pos] == '.'");

    const { model: ticketModel } = await compileSpecMarkdown(makeTempDir, "ticket", TICKET_SPEC_MD, "vs-nat-ticket");
    const ticketKt = emitKotlinModule(ticketModel.ir).bridgeContent;
    expect(ticketKt).toContain('"US\\$state"');
    expect(ticketKt).toContain("_jsonStr(_k.wireName)");

    const { models: shopModels } = await compileSpecsWithQuint(
      readSpecs(makeTempDir("vs-nat-shop-"), SHOP_SPECS_MD),
      makeTempDir("vs-nat-shop-qnt-"),
    );
    const cartKt = emitKotlinModule(shopModels.get("cart")!.ir).bridgeContent;
    expect(cartKt).toContain("val LIMIT: Long = 2L");
    expect(cartKt).toContain("data class StockItem(val id: String, val qty: Long)");
    expect(cartKt).toContain("CartSpec.Phase.Filled(items = listOf(added), n = 1L)");
    expect(cartKt).toContain(".filter({ i: CartSpec.StockItem -> (((i).qty) > (CartSpec.LIMIT)) })");

    const replayMain = buildKotlinReplayMain(nativeSpec);
    expect(replayMain).toContain("LedgerSpec._parseJson(line)");
    expect(replayMain).toContain("LedgerSpec._decodeEventRaw(evObj)");
    expect(replayMain).toContain("LedgerSpec.enabled(current, ev");
    expect(replayMain).toContain("LedgerSpec.step(current, ev");
    expect(replayMain).toContain("LedgerSpec.stepInv(before, current)");
    expect(replayMain).toContain("state mismatch Kotlin=");

    expect(serializeExactJson({ big: 9007199254740993n })).toBe('{"big":9007199254740993}');
    expect(() => serializeExactJson({ huge: 1n << 63n })).toThrow(/overflows signed 64-bit/);

    const root = makeTempDir("vs-swift-bounds-");
    const ownerDir = path.join(root, "ios");
    const owner = makeSwiftOwner();
    const emitted = await swiftTarget.emitOwner({
      root,
      ownerDir,
      namespace: "ios",
      owner,
      specs,
      models,
      needed: ["ledger"],
    });
    writeEmittedFiles(path.join(ownerDir, "gen"), emitted.files);

    const ledgerSpec = specs.find((s) => s.name === "ledger")!;
    const oobReplay = await swiftTarget.replay?.({
      root,
      ownerDir,
      owner,
      spec: ledgerSpec,
      model,
      traces: [[{ state: { status: "open_order", level: 300 } }]],
      memory: makeTestMemory(root),
    });
    expect(oobReplay?.ok).toBe(false);
    expect(oobReplay?.detail).toContain("U8");
  }, 60_000);

  it("emits idiomatic Kotlin, handles missing toolchain gracefully, and supports ./gradlew, kotlinc, and testCommand", async () => {
    const { specs, models, model } = await compileSpecMarkdown(makeTempDir, "counter", COUNTER_SPEC_MD, "vs-kotlin");
    const emittedMod = emitKotlinModule(model.ir);

    expect(emittedMod.bridgePath).toBe("CounterBridge.kt");
    expect(emittedMod.testPath).toBe("test/CounterTest.kt");
    expect(emittedMod.bridgeContent).toContain("package vibestack.gen");
    expect(emittedMod.bridgeContent).toContain("@Serializable");
    expect(emittedMod.bridgeContent).toContain("sealed interface CounterEvent");
    expect(emittedMod.bridgeContent).toContain("data class State(");
    expect(emittedMod.bridgeContent).toContain("sealed class CounterCoreError");
    expect(emittedMod.bridgeContent).toContain("object CounterSpec");
    expect(emittedMod.bridgeContent).toContain("fun parseState(json: String)");
    expect(emittedMod.bridgeContent).toContain("fun parseEvent(json: String)");
    expect(emittedMod.bridgeContent).toContain("interface CounterBridge");
    expect(emittedMod.bridgeContent).toContain("class ReferenceCounterBridge");

    const root = makeTempDir("vs-kotlin-live-");
    const ownerDir = path.join(root, "android");
    const owner = makeKotlinOwner();
    const emitted = await kotlinTarget.emitOwner({
      root,
      ownerDir,
      namespace: "android",
      owner,
      specs,
      models,
      needed: ["counter"],
    });
    writeEmittedFiles(path.join(ownerDir, "gen"), emitted.files);

    const counterSpec = specs.find((s) => s.name === "counter")!;
    const prevPath = process.env.PATH ?? "";
    const prevCi = process.env.CI;
    try {
      // Empty PATH without kotlinc/gradle -> graceful skip locally, fail in CI
      process.env.PATH = "/nonexistent-bin";
      delete process.env.CI;
      const localSkipTc = await kotlinTarget.typecheck({
        root,
        ownerDir,
        dirPrefix: "android",
        owner,
        memory: makeTestMemory(root),
      });
      expect(localSkipTc?.ok).toBe(true);
      expect(localSkipTc?.summary).toContain("skipped");

      const localSkipReplay = await kotlinTarget.replay?.({
        root,
        ownerDir,
        owner,
        spec: counterSpec,
        model,
        traces: [[{ state: { mode: "Ready", count: 0 } }]],
        memory: makeTestMemory(root),
      });
      expect(localSkipReplay?.ok).toBe(true);
      expect(localSkipReplay?.summary).toContain("skipped");

      process.env.CI = "true";
      const ciFailTc = await kotlinTarget.typecheck({
        root,
        ownerDir,
        dirPrefix: "android",
        owner,
        memory: makeTestMemory(root),
      });
      expect(ciFailTc?.ok).toBe(false);
      delete process.env.CI;

      // Executable ./gradlew wrapper in ownerDir
      fs.writeFileSync(path.join(ownerDir, "build.gradle.kts"), "plugins { kotlin(\"jvm\") }\n", "utf8");
      const gradleLog = path.join(root, "gradlew-args.txt");
      fakeTool(ownerDir, process.platform === "win32" ? "gradlew.bat" : "gradlew", [
        'import fs from "node:fs";',
        'if (args[0] === "--version") { console.log("Gradle 8.10"); process.exit(0); }',
        `fs.appendFileSync(${JSON.stringify(gradleLog)}, args.join(" ") + "\\n");`,
      ].join("\n"));

      const mem = makeTestMemory(root);
      const gradleTc = await kotlinTarget.typecheck({
        root,
        ownerDir,
        dirPrefix: "android",
        owner,
        memory: mem,
      });
      expect(gradleTc?.ok, gradleTc?.detail).toBe(true);
      expect(fs.readFileSync(gradleLog, "utf8")).toContain("compileKotlin");

      // Stale JUnit XML files are cleared before running Gradle tests
      const junitDir = path.join(ownerDir, "build", "test-results", "test");
      fs.mkdirSync(junitDir, { recursive: true });
      const staleXml = path.join(junitDir, "TEST-StaleOldTest.xml");
      fs.writeFileSync(staleXml, "<testsuite name=\"Stale\"/>\n", "utf8");

      const gradleTests = await kotlinTarget.runTests?.({
        root,
        ownerDir,
        dirPrefix: "android",
        owner,
        specs,
        mode: "normal",
        fresh: true,
        memory: mem,
      });
      expect(gradleTests?.ok, gradleTests?.detail).toBe(true);
      expect(fs.readFileSync(gradleLog, "utf8")).toContain("test");
      expect(fs.existsSync(staleXml)).toBe(false);

      // Fake kotlinc + java that inspects generated ReplayMain.kt and fails on wrong trace state
      const fakeBin = path.join(root, "fake-kt");
      fs.mkdirSync(fakeBin, { recursive: true });
      const compiledMainCopy = path.join(root, "compiled-replay-main.kt");
      fakeTool(fakeBin, "kotlinc", [
        'import fs from "node:fs";',
        'if (args[0] === "-version") { console.log("kotlinc-jvm 2.1.0"); process.exit(0); }',
        `for (const arg of args) if (arg.endsWith("ReplayMain.kt")) fs.copyFileSync(arg, ${JSON.stringify(compiledMainCopy)});`,
      ].join("\n"));
      fakeTool(fakeBin, "java", [
        'import fs from "node:fs";',
        'if (args[0] === "-version") { console.log("openjdk 21"); process.exit(0); }',
        `const main = fs.readFileSync(${JSON.stringify(compiledMainCopy)}, "utf8");`,
        'if (!main.includes("_parseJson(line)")) { console.error("missing _parseJson"); process.exit(1); }',
        'if (!main.includes("CounterSpec.step(")) { console.error("missing step()"); process.exit(1); }',
        'if (fs.readFileSync(process.env.VIBESTACK_REPLAY_TRACES, "utf8").includes(\'"count":99\')) { console.error("step 1: state mismatch Kotlin=State(mode=Ready, count=3) vs Quint=State(mode=Ready, count=99)"); process.exit(1); }',
      ].join("\n"));
      process.env.PATH = `${fakeBin}${path.delimiter}${prevPath}`;

      const runKtReplay = (expectedCount: number) => {
        const ktTraces = [[
          { state: { mode: "Ready", count: 0 } },
          { event: { type: "increment", delta: 3 }, state: { mode: "Ready", count: expectedCount } },
        ]];
        return kotlinTarget.replay?.({
          root,
          ownerDir,
          owner,
          spec: counterSpec,
          model,
          traces: ktTraces,
          wireRoundtrip: true,
          memory: mem,
        });
      };

      const replayOk = await runKtReplay(3);
      expect(replayOk?.ok, replayOk?.detail).toBe(true);
      expect(replayOk?.summary).toContain("generated Kotlin agrees with Quint");

      const replayBad = await runKtReplay(99);
      expect(replayBad?.ok).toBe(false);
      expect(replayBad?.detail).toContain("state mismatch");

      // User .kt files without Gradle manifest are also compiled via kotlinc
      const standaloneDir = path.join(root, "android-standalone");
      fs.mkdirSync(path.join(standaloneDir, "src"), { recursive: true });
      fs.writeFileSync(path.join(standaloneDir, "src", "User.kt"), "fun hello(): Int = 1\n", "utf8");
      const kotlincLog = path.join(root, "kotlinc-user-args.txt");
      fakeTool(fakeBin, "kotlinc", [
        'import fs from "node:fs";',
        'if (args[0] === "-version") { console.log("kotlinc-jvm 2.1.0"); process.exit(0); }',
        `fs.writeFileSync(${JSON.stringify(kotlincLog)}, args.join(" "));`,
      ].join("\n"));
      const userKtTc = await kotlinTarget.typecheck({
        root,
        ownerDir: standaloneDir,
        dirPrefix: "android-standalone",
        owner: makeKotlinOwner({ dir: "android-standalone" }),
        memory: makeTestMemory(root),
      });
      expect(userKtTc?.ok, userKtTc?.detail).toBe(true);
      expect(fs.readFileSync(kotlincLog, "utf8")).toContain("User.kt");

      await expectCustomTestPass(kotlinTarget, root, ownerDir, "android", makeKotlinOwner({ testCommand: "echo custom-kotlin-ok" }), specs, mem);

      const fp = await kotlinTarget.fingerprint(ownerDir);
      expect(fp.id).toBe("kotlin");
      fakeTool(ownerDir, process.platform === "win32" ? "gradlew.bat" : "gradlew", 'console.log("\\n------------\\nGradle 9.1.0\\n------------\\n");');
      fakeTool(fakeBin, "kotlinc", 'console.error("info: kotlinc-jvm 2.2.20 (JRE 21.0.10+7)");');
      fakeTool(fakeBin, "java", '(args[0] === "--version" ? console.log : console.error)("openjdk 21.0.10 2026-01-20");');
      expect(await kotlinTarget.fingerprint(ownerDir)).toMatchObject({
        version: "info: kotlinc-jvm 2.2.20 (JRE 21.0.10+7)",
        extra: { gradle: "Gradle 9.1.0", kotlinc: "info: kotlinc-jvm 2.2.20 (JRE 21.0.10+7)", java: "openjdk 21.0.10 2026-01-20" },
      });
      for (const [target, launcher] of [[kotlinTarget, "java"], [swiftTarget, "swift"]] as const) {
        const selected = path.join(root, `${launcher}-selected`);
        fakeTool(fakeBin, launcher, `(await import("node:fs")).writeSync(args[0] === "-version" ? 2 : 1, (await import("node:fs")).readFileSync(${JSON.stringify(selected)}));`);
        const toolchains: string[][] = [];
        for (const version of ["21.0.10", "25.0.1"]) {
          fs.writeFileSync(selected, `${launcher} ${version}\n`);
          toolchains.push([JSON.stringify(await target.fingerprint(ownerDir)), JSON.stringify(collectTargetFastStamps(target.id, ownerDir, root))]);
        }
        expect(toolchains[0]!.map((value, i) => value === toolchains[1]![i]), launcher).toEqual([false, false]);
      }
      expect(kotlinTarget.fastStamps?.(root, ownerDir).length).toBeGreaterThan(0);
      expect(kotlinTarget.inputFingerprint?.(ownerDir, "types", "normal")).toBeTruthy();
    } finally {
      process.env.PATH = prevPath;
      if (prevCi !== undefined) process.env.CI = prevCi;
      else delete process.env.CI;
    }
  });
});
