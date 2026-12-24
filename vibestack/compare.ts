// V1-vs-V2 lockstep equivalence checker: pairs two versions of a state machine,
// runs fast Quint simulation over a product harness to detect behavioral divergence,
// and proves unbounded lockstep equivalence directly via `gen/dafny.ts` + `dafny verify`.
import { execFileSync } from "node:child_process";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import type { Input } from "./action.ts";
import type { Memory } from "./cache.ts";
import type { Model } from "./gen.ts";
import type { Param, Transition } from "./gen/classify.ts";
import { emitDafnyBundle, emitDafnyModule, escapeDafny } from "./gen/dafny.ts";
import type { Json } from "./gen/types.ts";
import { resolveScratchRelPath } from "./mutate.ts";
import { isStd, modules, readSpecs, specFiles, specName } from "./parse.ts";
import { LIB_FILE, prove, type Unit } from "./prove.ts";
import { scanSpec } from "./scan.ts";
import { simulate } from "./simulate.ts";
import { generated, typecheckAll } from "./units.ts";

export interface CompareOptions {
  cwd?: string;
  /** Optional Quint boolean expression over `v1` and `v2`, or path to a file containing one. */
  equiv?: string;
  /** Optional Dafny boolean expression over `v1` and `v2` (defaults to `equiv` when omitted). */
  dafnyEquiv?: string;
  /** Run Quint simulation to find fast divergence counterexamples (default: true). */
  simulate?: boolean;
  /** Run direct Dafny verification for unbounded equivalence proof (default: true). */
  prove?: boolean;
  /** Max simulation traces (default: 2000). */
  samples?: number;
  /** Max steps per trace (default: 20). */
  steps?: number;
}

export interface CompareResult {
  readonly ok: boolean;
  readonly equivalent: boolean;
  readonly paired: readonly string[];
  readonly onlyInA: readonly string[];
  readonly onlyInB: readonly string[];
  readonly simulation?: { readonly ok: boolean; readonly detail: string };
  readonly proof?: {
    readonly ok: boolean;
    readonly total: number;
    readonly unproved: readonly string[];
    readonly errors: readonly string[];
  };
  readonly summary: string;
}

const PRIMITIVE_DAFNY: Record<string, string> = { int: "int", bool: "bool", str: "string" };
const TRIED_QUINT: Record<string, string> = { int: "(-1).to(6)", bool: "Set(true, false)", str: 'Set("", "a", "b")' };

/** A spec to compare, with the directory below the spec root where it sits, which its imports are relative to. */
function loadSpecSource(specRef: string, cwd: string): { text: string; dir?: string; scratchDir: string; label: string } {
  const resolved = path.resolve(cwd, specRef);
  if (fs.existsSync(resolved) && fs.statSync(resolved).isFile()) {
    const text = fs.readFileSync(resolved, "utf8");
    return { text, dir: path.dirname(resolved), scratchDir: path.dirname(resolveScratchRelPath(resolved, cwd, text)), label: specRef };
  }
  const colon = specRef.indexOf(":");
  if (colon > 0 && !path.isAbsolute(specRef)) {
    const text = execFileSync("git", ["show", specRef], { cwd, encoding: "utf8", stdio: ["ignore", "pipe", "pipe"] });
    const localFile = path.resolve(cwd, specRef.slice(colon + 1));
    const localDir = path.dirname(localFile);
    return { text, dir: fs.existsSync(localDir) ? localDir : undefined, scratchDir: path.dirname(resolveScratchRelPath(localFile, cwd, text)), label: specRef };
  }
  throw new Error(`spec not found: ${specRef}`);
}

export function copyLocalImports(
  specText: string,
  srcDir: string | undefined,
  destFileDir: string,
  seen = new Set<string>(),
  specRootBound = destFileDir,
): void {
  if (!srcDir) return;
  const resolvedBound = path.resolve(specRootBound);
  for (const m of specText.matchAll(/\bimport\s+[\w.*]+(?:\s+as\s+\w+)?\s+from\s+"([^"]+)"/g)) {
    const target = m[1];
    if (isStd(target) || target.startsWith("std/")) continue;
    const candidates = target.endsWith(".md") ? [target] : [`${target}.md`, `${target}/index.md`];
    const matchedRel = candidates.find((rel) => {
      const candidate = path.resolve(srcDir, rel);
      return fs.existsSync(candidate) && fs.statSync(candidate).isFile();
    });
    if (!matchedRel) continue;
    const from = path.resolve(srcDir, matchedRel);
    if (seen.has(from)) continue;
    const dest = path.resolve(destFileDir, matchedRel);
    const relFromBound = path.relative(resolvedBound, dest);
    if (relFromBound.startsWith("..") || path.isAbsolute(relFromBound)) continue;
    seen.add(from);
    fs.mkdirSync(path.dirname(dest), { recursive: true });
    const importedText = fs.readFileSync(from, "utf8");
    if (!fs.existsSync(dest)) fs.writeFileSync(dest, importedText);
    copyLocalImports(importedText, path.dirname(from), path.dirname(dest), seen, resolvedBound);
  }
}

function spellInAlias(model: Model, alias: string, t: Json): string {
  return model.ir.types.qType(t).replace(/^M::/g, `${alias}::`).replace(/\bM::/g, `${alias}::`);
}

function dafnyTypeInPrefix(model: Model, prefix: string, t: Json): string {
  const { resolve, typedef, named, setElem, keyOf } = model.ir.types;
  const r = resolve(t);
  if (PRIMITIVE_DAFNY[r.kind]) return PRIMITIVE_DAFNY[r.kind];
  if (t.kind === "const") {
    const d = typedef(t.name);
    return escapeDafny(d.module === model.name ? prefix + d.name : `${d.module}_${d.base}`);
  }
  if (t.kind === "list") return `seq<${dafnyTypeInPrefix(model, prefix, t.elem)}>`;
  if (t.kind === "set") return `seq<${dafnyTypeInPrefix(model, prefix, setElem(t))}>`;
  if (t.kind === "fun") return `map<${dafnyTypeInPrefix(model, prefix, keyOf(t))}, ${dafnyTypeInPrefix(model, prefix, t.res)}>`;
  const d = named(t);
  if (!d) throw new Error(`unsupported type in compare: ${t.kind}`);
  return escapeDafny(d.module === model.name ? prefix + d.name : `${d.module}_${d.base}`);
}

function sameExternalType(modelA: Model, tA: Json, modelB: Model, tB: Json): boolean {
  const dA = tA.kind === "const" ? modelA.ir.types.typedef(tA.name) : modelA.ir.types.named(tA);
  const dB = tB.kind === "const" ? modelB.ir.types.typedef(tB.name) : modelB.ir.types.named(tB);
  return !!dA && !!dB && dA.module !== modelA.name && dB.module !== modelB.name && dA.module === dB.module && (dA.base ?? dA.name) === (dB.base ?? dB.name);
}

function buildEquiv(
  lang: "quint" | "dafny",
  aExpr: string,
  bExpr: string,
  modelA: Model,
  tA0: Json,
  modelB: Model,
  tB0: Json,
  depth = 0,
): string {
  const andOp = lang === "quint" ? " and " : " && ";
  const orOp = lang === "quint" ? " or " : " || ";
  const { resolve: resA, fields: fieldsA, tagged: taggedA } = modelA.ir.types;
  const { resolve: resB, fields: fieldsB, tagged: taggedB } = modelB.ir.types;
  const tA = resA(tA0);
  const tB = resB(tB0);
  const equivFields = (recA: Json, recB: Json, readA: (name: string) => string, readB: (name: string) => string): string => {
    if (recA.kind === "rec" && recB.kind === "rec") {
      const fA = fieldsA(recA);
      const fBMap = new Map(fieldsB(recB).map((f) => [f.fieldName as string, f.fieldType]));
      if (fA.length === fBMap.size && fA.every((f) => fBMap.has(f.fieldName))) {
        const parts = fA.map((f) => buildEquiv(lang, readA(f.fieldName), readB(f.fieldName), modelA, f.fieldType, modelB, fBMap.get(f.fieldName)!, depth + 1));
        return parts.length === 1 ? parts[0] : `(${parts.join(andOp)})`;
      }
    }
    throw new Error(`cannot automatically compare state types of V1 and V2; pass --equiv "<predicate over v1 and v2>"`);
  };
  if (sameExternalType(modelA, tA0, modelB, tB0)) return `(${aExpr} == ${bExpr})`;
  if (tA.kind === tB.kind && ["int", "bool", "str"].includes(tA.kind)) return `(${aExpr} == ${bExpr})`;
  if (tA.kind === "set" && tB.kind === "set") {
    if (lang === "quint") return `(${aExpr}.subseteq(${bExpr}) and ${bExpr}.subseteq(${aExpr}))`;
    const elem = `x${depth}_`;
    const elemA = modelA.ir.types.setElem(tA);
    const elemB = modelB.ir.types.setElem(tB);
    const inB = `${convertDafny(elem, modelA, elemA, modelB, elemB, "v2_")} in ${bExpr}`;
    const inA = `${convertDafny(elem, modelB, elemB, modelA, elemA, "v1_")} in ${aExpr}`;
    return `((forall ${elem} :: ${elem} in ${aExpr} ==> ${inB}) && (forall ${elem} :: ${elem} in ${bExpr} ==> ${inA}))`;
  }
  if (tA.kind === "list" && tB.kind === "list") {
    const eA = resA(tA.elem);
    const eB = resB(tB.elem);
    if ((eA.kind === eB.kind && ["int", "bool", "str"].includes(eA.kind)) || sameExternalType(modelA, tA.elem, modelB, tB.elem)) {
      return `(${aExpr} == ${bExpr})`;
    }
    const idx = `i${depth}_`;
    const elemEq = buildEquiv(lang, `${aExpr}[${idx}]`, `${bExpr}[${idx}]`, modelA, tA.elem, modelB, tB.elem, depth + 1);
    if (lang === "quint") {
      return `(${aExpr}.length() == ${bExpr}.length() and ${aExpr}.indices().forall(${idx} => ${elemEq}))`;
    }
    return `(|${aExpr}| == |${bExpr}| && (forall ${idx} :: 0 <= ${idx} < |${aExpr}| ==> ${elemEq}))`;
  }
  if (tA.kind === "fun" && tB.kind === "fun") {
    const kA = resA(tA.arg);
    const kB = resB(tB.arg);
    const vA = resA(tA.res);
    const vB = resB(tB.res);
    if (kA.kind === kB.kind && ["int", "bool", "str"].includes(kA.kind)) {
      if ((vA.kind === vB.kind && ["int", "bool", "str"].includes(vA.kind)) || sameExternalType(modelA, tA.res, modelB, tB.res)) {
        return `(${aExpr} == ${bExpr})`;
      }
      const keyVar = `k${depth}_`;
      if (lang === "quint") {
        const valEq = buildEquiv(lang, `${aExpr}.get(${keyVar})`, `${bExpr}.get(${keyVar})`, modelA, tA.res, modelB, tB.res, depth + 1);
        return `(${aExpr}.keys() == ${bExpr}.keys() and ${aExpr}.keys().forall(${keyVar} => ${valEq}))`;
      }
      const valEq = buildEquiv(lang, `${aExpr}[${keyVar}]`, `${bExpr}[${keyVar}]`, modelA, tA.res, modelB, tB.res, depth + 1);
      return `(${aExpr}.Keys == ${bExpr}.Keys && (forall ${keyVar} :: ${keyVar} in ${aExpr} ==> ${valEq}))`;
    }
  }
  if (tA.kind === "sum" && tB.kind === "sum") {
    const fA = fieldsA(tA);
    const fBMap = new Map(fieldsB(tB).map((f) => [f.fieldName as string, f.fieldType]));
    if (fA.length === fBMap.size && fA.every((f) => fBMap.has(f.fieldName))) {
      if (!taggedA(tA) && !taggedB(tB)) {
        const vA = fA.map((f) => f.fieldName as string);
        if (lang === "quint") {
          return `(${vA.map((v) => `(${aExpr} == V1::${v} and ${bExpr} == V2::${v})`).join(orOp)})`;
        }
        return `(${vA.map((v) => `(${aExpr}.${escapeDafny(v)}? && ${bExpr}.${escapeDafny(v)}?)`).join(orOp)})`;
      }
      if (lang === "quint") {
        const arms = fA.map((f) => {
          const v = f.fieldName as string;
          const pA = resA(f.fieldType);
          const pB = resB(fBMap.get(v)!);
          const isUnitA = pA.kind === "tup" && (!pA.fields?.fields?.length);
          const isUnitB = pB.kind === "tup" && (!pB.fields?.fields?.length);
          if (isUnitA && isUnitB) return `| ${v} => match ${bExpr} { | ${v} => true | _ => false }`;
          const va = `a${depth}_`;
          const vb = `b${depth}_`;
          const bodyEq = buildEquiv(lang, va, vb, modelA, f.fieldType, modelB, fBMap.get(v)!, depth + 1);
          return `| ${v}(${va}) => match ${bExpr} { | ${v}(${vb}) => ${bodyEq} | _ => false }`;
        });
        return `(match ${aExpr} { ${arms.join(" ")} })`;
      }
      const arms = fA.map((f) => {
        const v = escapeDafny(f.fieldName as string);
        const pA = resA(f.fieldType);
        const pB = resB(fBMap.get(f.fieldName)!);
        const isUnitA = pA.kind === "tup" && (!pA.fields?.fields?.length);
        const isUnitB = pB.kind === "tup" && (!pB.fields?.fields?.length);
        if (isUnitA && isUnitB) return `(${aExpr}.${v}? && ${bExpr}.${v}?)`;
        const va = `a${depth}_`;
        const vb = `b${depth}_`;
        const bodyEq = equivFields(pA, pB, (n) => va + n, (n) => vb + n);
        const valueA = `var ${va}: ${dafnyTypeInPrefix(modelA, "v1_", tA0)} := ${aExpr}; var ${v}(${payloadNames(modelA, pA, va)}) := ${va};`;
        const valueB = `var ${vb}: ${dafnyTypeInPrefix(modelB, "v2_", tB0)} := ${bExpr}; var ${v}(${payloadNames(modelB, pB, vb)}) := ${vb};`;
        return `(${aExpr}.${v}? && ${bExpr}.${v}? && (${valueA} ${valueB} ${bodyEq}))`;
      });
      return `(${arms.join(orOp)})`;
    }
  }
  const fld = (n: string) => (lang === "dafny" ? escapeDafny(n) : n);
  return equivFields(tA, tB, (n) => `${aExpr}.${fld(n)}`, (n) => `${bExpr}.${fld(n)}`);
}

/** The names a Dafny pattern binds the fields of a variant's payload to; Dafny inlines that record into the constructor. */
const payloadNames = (model: Model, payload: Json, prefix: string) => model.ir.types.fields(payload).map((f) => prefix + f.fieldName).join(", ");

/** Rebuilds each element of a sequence, and tells the verifier that its members are exactly the images of the original's, which it cannot find through a bare `seq(…)`. */
const MAP_SEQ_DAFNY = [
  `function compare_mapSeq<T, U>(xs: seq<T>, f: T -> U): (ys: seq<U>)`,
  `  ensures |ys| == |xs|`,
  `  ensures forall i :: 0 <= i < |xs| ==> ys[i] == f(xs[i])`,
  `  ensures forall x :: x in xs ==> f(x) in ys`,
  `  ensures forall y :: y in ys ==> exists x :: x in xs && y == f(x)`,
  `{`,
  `  seq(|xs|, i requires 0 <= i < |xs| => f(xs[i]))`,
  `}`,
].join("\n");

/** The value of one version's Dafny type rebuilt as the other version's type of the same shape; `expr` itself where both versions share the type. */
function convertDafny(expr: string, from: Model, fromType: Json, to: Model, toType: Json, toPrefix: string, depth = 0): string {
  if (sameExternalType(from, fromType, to, toType)) return expr;
  const { fields, payload, setElem } = from.ir.types;
  const source = from.ir.types.resolve(fromType);
  const target = to.ir.types.resolve(toType);
  if (source.kind === "list" || source.kind === "set") {
    const item = `e${depth}_`;
    const elemType = source.kind === "set" ? setElem(source) : source.elem;
    const converted = convertDafny(item, from, elemType, to, source.kind === "set" ? to.ir.types.setElem(target) : target.elem, toPrefix, depth + 1);
    const fromPrefix = toPrefix === "v2_" ? "v1_" : "v2_";
    return converted === item ? expr : `compare_mapSeq(${expr}, (${item}: ${dafnyTypeInPrefix(from, fromPrefix, elemType)}) => ${converted})`;
  }
  const convertFields = (rec: Json, targetRec: Json, read: (name: string) => string) => {
    const types = new Map(fields(rec).map((f) => [f.fieldName as string, f.fieldType]));
    return to.ir.types.fields(targetRec).map((f) => convertDafny(read(f.fieldName), from, types.get(f.fieldName)!, to, f.fieldType, toPrefix, depth + 1)).join(", ");
  };
  if (source.kind === "rec") {
    return `${dafnyTypeInPrefix(to, toPrefix, toType)}(${convertFields(source, target, (n) => `${expr}.${escapeDafny(n)}`)})`;
  }
  if (source.kind === "sum") {
    const typeName = dafnyTypeInPrefix(to, toPrefix, toType);
    const targets = new Map(to.ir.types.fields(target).map((f) => [f.fieldName as string, to.ir.types.payload(f)]));
    const arms = fields(source).map((f) => {
      const ctor = escapeDafny(f.fieldName);
      const carried = payload(f);
      if (!carried) return `case ${ctor} => ${typeName}.${ctor}`;
      const prefix = `p${depth}_`;
      return `case ${ctor}(${payloadNames(from, carried, prefix)}) => ${typeName}.${ctor}(${convertFields(carried, targets.get(f.fieldName)!, (n) => prefix + n)})`;
    });
    return `(match ${expr} { ${arms.join(" ")} })`;
  }
  return expr;
}

function paramCompatible(modelA: Model, pA: Param, modelB: Model, pB: Param): boolean {
  return pA.name === pB.name && modelA.ir.types.shape(pA.type) === modelB.ir.types.shape(pB.type);
}

function quintSampleFor(model: Model, alias: string, p: Param): string {
  const sample = model.exports.samples.find((s) => s.name === `${p.name}Values`);
  if (sample) return `${alias}::${sample.name}`;
  const t = model.ir.types.resolve(p.type);
  if (t.kind === "sum" && !model.ir.types.tagged(t)) {
    const [owner] = spellInAlias(model, alias, p.type).split("::");
    return `Set(${model.ir.types.fields(t).map((f) => `${owner}::${f.fieldName}`).join(", ")})`;
  }
  return TRIED_QUINT[t.kind] ?? `Set()`;
}

/** A spec whose prose links to nothing: a scratch project holds a spec and its imports, not the specs its prose links to. */
const withoutLinks = (text: string) => scanSpec(text).map((line) => (line.kind === "prose" ? line.text.replaceAll("](", "] (") : line.text)).join("\n");

export async function compileScratchSpecs(scratch: string): Promise<{ specs: ReturnType<typeof readSpecs>; models: Map<string, Model>; memory: Memory }> {
  const memory: Memory = { root: scratch, fresh: true, used: new Set() };
  const specs = readSpecs(scratch, Object.fromEntries(specFiles(scratch).map((file) => [file, withoutLinks(fs.readFileSync(path.join(scratch, file), "utf8"))])));
  const staged = new Map<string, string>();
  const irs = typecheckAll(memory, specs, scratch, staged);
  const models = new Map<string, Model>();
  for (const s of specs) {
    const ir = await irs.get(s.name)!;
    generated(scratch, s, ir, models, staged);
  }
  return { specs, models, memory };
}

function makeArgMapper(
  lang: "quint" | "dafny",
  modelA: Model,
  modelB: Model,
  a: Transition,
  b: Transition,
): (name: string) => string {
  return (name: string) => {
    const pA = a.params.find((p) => p.name === name)!;
    const pB = b.params.find((p) => p.name === name)!;
    if (lang === "dafny") return convertDafny(escapeDafny(name), modelA, pA.type, modelB, pB.type, "v2_");
    const tA = modelA.ir.types.resolve(pA.type);
    const tB = modelB.ir.types.resolve(pB.type);
    if (tA.kind === "sum" && tB.kind === "sum" && !modelA.ir.types.tagged(tA) && !modelB.ir.types.tagged(tB) && !sameExternalType(modelA, pA.type, modelB, pB.type)) {
      const vs = modelA.ir.types.fields(tA).map((f) => f.fieldName as string);
      return `match ${name} { ${vs.map((v) => `| ${v} => V2::${v}`).join(" ")} }`;
    }
    return name;
  };
}

function outputEquivExpr(
  lang: "quint" | "dafny",
  modelA: Model,
  modelB: Model,
  a: Transition,
  b: Transition,
  call1: string,
  call2: string,
): string {
  if (a.emits && b.emits && modelA.output && modelB.output) {
    return buildEquiv(lang, `${call1}.out`, `${call2}.out`, modelA, modelA.output.out, modelB, modelB.output.out);
  }
  return a.emits !== b.emits ? "false" : "true";
}

function buildProductQuintHarness(
  modelA: Model,
  modelB: Model,
  paired: { a: Transition; b: Transition }[],
  customEquiv?: string,
): string {
  const sA = spellInAlias(modelA, "V1", modelA.stateType!);
  const sB = spellInAlias(modelB, "V2", modelB.stateType!);
  const equivBody = customEquiv ?? buildEquiv("quint", "v1", "v2", modelA, modelA.stateType!, modelB, modelB.stateType!);
  const depImports = [...new Set([...modelA.imports, ...modelB.imports])];
  const actions: string[] = [];

  for (const { a, b } of paired) {
    const mapArgB = makeArgMapper("quint", modelA, modelB, a, b);
    const g1 = a.guard ? `V1::${a.guard}(${["v1", ...a.guardParams].join(", ")})` : "true";
    const g2 = b.guard ? `V2::${b.guard}(${["v2", ...b.guardParams.map(mapArgB)].join(", ")})` : "true";
    const call1 = `V1::${a.name}(${["v1", ...a.params.map((p) => p.name)].join(", ")})`;
    const call2 = `V2::${b.name}(${["v2", ...b.params.map((p) => mapArgB(p.name))].join(", ")})`;
    const next1 = a.emits ? `${call1}.state` : call1;
    const next2 = b.emits ? `${call2}.state` : call2;
    const outEq = outputEquivExpr("quint", modelA, modelB, a, b, call1, call2);
    const picks = a.params.map((p) => `nondet ${p.name} = ${quintSampleFor(modelA, "V1", p)}.oneOf() `).join("");
    const guardCond = a.guard || b.guard ? `(${g1}) or (${g2}), ` : "";
    const frame = `all { ${guardCond}v1' = ${next1}, v2' = ${next2}, inLockstep' = (inLockstep and ((${g1}) == (${g2})) and (${outEq})) }`;
    actions.push(`  action ${a.name} = ${picks ? `{ ${picks}${frame} }` : frame}`);
  }

  return [
    `module product_run {`,
    `  import ${modelA.name} as V1 from "./${modelA.name}"`,
    `  import ${modelB.name} as V2 from "./${modelB.name}"`,
    ...depImports.map((d) => `  import ${d} as D_${d} from "./${d}"`),
    `  var v1: ${sA}`,
    `  var v2: ${sB}`,
    `  var inLockstep: bool`,
    `  pure def equivState(a: ${sA}, b: ${sB}): bool = { val v1 = a val v2 = b ${equivBody} }`,
    `  action init = all { v1' = V1::initial, v2' = V2::initial, inLockstep' = true }`,
    ...actions,
    `  action step = any { ${paired.map((p) => p.a.name).join(", ")} }`,
    `  val inv = inLockstep and equivState(v1, v2)`,
    `}`,
    ``,
  ].join("\n");
}

function buildProductDafny(
  models: ReadonlyMap<string, Model>,
  modelA: Model,
  modelB: Model,
  paired: { a: Transition; b: Transition }[],
  customDafnyEquiv?: string,
): { dfy: string; prelude: Set<string> } {
  const seenDeps = new Set<string>();
  const sharedDeps: Model[] = [];
  const collectDeps = (m: Model) => {
    for (const d of m.imports) {
      if (seenDeps.has(d)) continue;
      seenDeps.add(d);
      const dm = models.get(d)!;
      collectDeps(dm);
      sharedDeps.push(dm);
    }
  };
  collectDeps(modelA);
  collectDeps(modelB);

  const prelude = new Set(["compare_mapSeq"]);
  for (const h of emitDafnyBundle(sharedDeps, modelA).prelude) prelude.add(h);
  for (const h of emitDafnyBundle(sharedDeps, modelB).prelude) prelude.add(h);

  const ambiguousCtors = new Set([...sharedDeps, modelA, modelB].flatMap(({ ir }) =>
    ir.localTypedefs.filter((d) => d.type.kind === "sum").flatMap((d) => ir.types.fields(d.type).map((f) => escapeDafny(f.fieldName)))));
  const chunks: string[] = [
    ...sharedDeps.map((d) => emitDafnyModule(d.ir, { prefix: `${d.name}_`, includeObligations: false, ambiguousCtors })),
    emitDafnyModule(modelA.ir, { prefix: "v1_", includeObligations: false, ambiguousCtors }),
    emitDafnyModule(modelB.ir, { prefix: "v2_", includeObligations: false, ambiguousCtors }),
    MAP_SEQ_DAFNY,
  ];

  const sA = dafnyTypeInPrefix(modelA, "v1_", modelA.stateType!);
  const sB = dafnyTypeInPrefix(modelB, "v2_", modelB.stateType!);
  const equivExpr = customDafnyEquiv ?? buildEquiv("dafny", "v1", "v2", modelA, modelA.stateType!, modelB, modelB.stateType!);

  const lemmas: string[] = [
    `function compare_equivState(v1: ${sA}, v2: ${sB}): bool\n{\n  ${equivExpr}\n}`,
    `lemma compare_initial_ensures()\n  ensures compare_equivState(v1_initial, v2_initial)\n{\n}`,
  ];

  for (const { a, b } of paired) {
    const paramDecls = [`v1: ${sA}`, `v2: ${sB}`, ...a.params.map((p) => `${escapeDafny(p.name)}: ${dafnyTypeInPrefix(modelA, "v1_", p.type)}`)];
    const mapArgB = makeArgMapper("dafny", modelA, modelB, a, b);
    const g1 = a.guard ? `${escapeDafny(`v1_${a.guard}`)}(${["v1", ...a.guardParams.map(escapeDafny)].join(", ")})` : "true";
    const g2 = b.guard ? `${escapeDafny(`v2_${b.guard}`)}(${["v2", ...b.guardParams.map(mapArgB)].join(", ")})` : "true";
    const call1 = `${escapeDafny(`v1_${a.name}`)}(${["v1", ...a.params.map((p) => escapeDafny(p.name))].join(", ")})`;
    const call2 = `${escapeDafny(`v2_${b.name}`)}(${["v2", ...b.params.map((p) => mapArgB(p.name))].join(", ")})`;
    const next1 = a.emits ? `${call1}.state` : call1;
    const next2 = b.emits ? `${call2}.state` : call2;
    const outEq = outputEquivExpr("dafny", modelA, modelB, a, b, call1, call2);
    const guardPremise = a.guard || b.guard ? ` ==> (${g1} || ${g2})` : "";
    lemmas.push([
      `lemma compare_${escapeDafny(a.name)}_ensures(${paramDecls.join(", ")})`,
      `  requires v1_inv(v1) && v2_inv(v2)`,
      `  ensures (compare_equivState(v1, v2) ==> (${g1} == ${g2}))`,
      `  ensures (compare_equivState(v1, v2)${guardPremise} ==> (compare_equivState(${next1}, ${next2}) && ${outEq}))`,
      `{`,
      `}`,
    ].join("\n"));
  }

  return { dfy: `${chunks.join("\n\n")}\n\n${lemmas.join("\n\n")}\n`, prelude };
}

function resolveEquivPredicate(equiv: string | undefined, cwd: string): string | undefined {
  if (!equiv) return undefined;
  const candidate = path.resolve(cwd, equiv);
  if (fs.existsSync(candidate) && fs.statSync(candidate).isFile()) {
    return fs.readFileSync(candidate, "utf8").trim();
  }
  return equiv.trim();
}

export async function compareSpecs(specAPath: string, specBPath: string, opts: CompareOptions = {}): Promise<CompareResult> {
  const cwd = opts.cwd ?? process.cwd();
  const runSim = opts.simulate ?? true;
  const runProve = opts.prove ?? true;
  const samples = opts.samples ?? 2000;
  const steps = opts.steps ?? 20;

  const srcA = loadSpecSource(specAPath, cwd);
  const srcB = loadSpecSource(specBPath, cwd);
  const customEquiv = resolveEquivPredicate(opts.equiv, cwd);
  const customDafnyEquiv = resolveEquivPredicate(opts.dafnyEquiv, cwd) ?? customEquiv;

  const scratch = fs.mkdtempSync(path.join(os.tmpdir(), "vibestack-compare-"));
  try {
    const specDir = path.join(scratch, "spec");
    fs.mkdirSync(specDir, { recursive: true });
    const place = (src: typeof srcA, file: string) => {
      const dir = path.join(specDir, src.scratchDir);
      fs.mkdirSync(dir, { recursive: true });
      copyLocalImports(src.text, src.dir, dir, undefined, specDir);
      fs.writeFileSync(path.join(dir, file), src.text);
      return specName(path.relative(scratch, path.join(dir, file)));
    };
    const nameA = place(srcA, "v1.md");
    const nameB = place(srcB, "v2.md");

    const { specs, models, memory } = await compileScratchSpecs(scratch);

    const modelA = models.get(nameA)!;
    const modelB = models.get(nameB)!;
    if (!modelA.stateType || !modelB.stateType) {
      throw new Error("both specs passed to compare must define a state machine (`pure val initial`)");
    }

    const bByName = new Map(modelB.transitions.map((t) => [t.name, t]));
    const paired: { a: Transition; b: Transition }[] = [];
    const onlyInA: string[] = [];
    for (const tA of modelA.transitions) {
      const tB = bByName.get(tA.name);
      if (tB && tA.params.length === tB.params.length && tA.params.every((p, i) => paramCompatible(modelA, p, modelB, tB.params[i]))) {
        paired.push({ a: tA, b: tB });
      } else {
        onlyInA.push(tA.name);
      }
    }
    const pairedNames = new Set(paired.map((p) => p.a.name));
    const onlyInB = modelB.transitions.map((t) => t.name).filter((n) => !pairedNames.has(n));
    if (!paired.length) {
      return {
        ok: false,
        equivalent: false,
        paired: [],
        onlyInA,
        onlyInB,
        summary: `no compatible transitions found between ${srcA.label} and ${srcB.label}`,
      };
    }

    let simulation: CompareResult["simulation"];
    if (runSim) {
      const harnessText = buildProductQuintHarness(modelA, modelB, paired, customEquiv);
      const files: Record<string, Input> = {
        ...modules(specs.find((s) => s.name === nameA)!, specs),
        ...modules(specs.find((s) => s.name === nameB)!, specs),
        "product.run.qnt": { text: harnessText, key: harnessText },
      };
      const fakeModel: Model = { ...modelA, name: "product", stateType: undefined, evals: [], opaques: [], output: undefined, refines: undefined };
      const sim = await simulate({ memory, model: fakeModel, files, main: "product.run.qnt" }, "inv", 1, samples, "step", false, steps);
      if (!sim.broken) {
        simulation = { ok: true, detail: `no divergence in ${samples} traces` };
      } else {
        simulation = { ok: false, detail: `lockstep divergence found in simulation` };
      }
    }

    let proof: CompareResult["proof"];
    if (runProve) {
      const { dfy, prelude } = buildProductDafny(models, modelA, modelB, paired, customDafnyEquiv);
      const unit: Unit = {
        unit: "product.ts",
        backend: "direct-dafny",
        dfy,
        importedDfy: "",
        prelude,
        text: "",
        meaning: dfy,
        src: false,
        proofFile: "",
        imports: { text: "", lemmas: [] },
        rests: [],
        externs: [...modelA.opaques.map((o) => `v1_${o.name}`), ...modelB.opaques.map((o) => `v2_${o.name}`)],
        assumed: [],
      };
      const lib = fs.readFileSync(LIB_FILE, "utf8");
      const proved = await prove(memory, unit, { lib, axioms: [] });
      if (typeof proved === "object" && "errors" in proved) {
        const proofOk = proved.errors.length === 0 && proved.unproved.length === 0;
        proof = { ok: proofOk, total: proved.total, unproved: proved.unproved, errors: proved.errors };
      } else {
        proof = { ok: false, total: 0, unproved: [], errors: ["proof was abandoned"] };
      }
    }

    const structurallyEqual = onlyInA.length === 0 && onlyInB.length === 0;
    const simOk = simulation ? simulation.ok : true;
    const proofOk = proof ? proof.ok : true;
    const equivalent = structurallyEqual && simOk && proofOk;
    const summaryParts: string[] = [
      equivalent ? "equivalent" : "diverged",
      `${paired.length} paired transition${paired.length === 1 ? "" : "s"}`,
      ...(onlyInA.length ? [`only in V1: ${onlyInA.join(", ")}`] : []),
      ...(onlyInB.length ? [`only in V2: ${onlyInB.join(", ")}`] : []),
      ...(simulation ? [`sim: ${simulation.ok ? "ok" : "diverged"}`] : []),
      ...(proof ? [`proof: ${proof.ok ? `${proof.total}/${proof.total}` : `${proof.total - proof.unproved.length}/${proof.total}`}`] : []),
    ];

    return {
      ok: equivalent,
      equivalent,
      paired: paired.map((p) => p.a.name),
      onlyInA,
      onlyInB,
      simulation,
      proof,
      summary: summaryParts.join(" · "),
    };
  } finally {
    fs.rmSync(scratch, { recursive: true, force: true });
  }
}

export async function runCompareCommand(args: string[], cwd = process.cwd()): Promise<number> {
  const json = args.includes("--json");
  const noProve = args.includes("--no-prove");
  const noSim = args.includes("--no-sim");
  let equiv: string | undefined;
  let dafnyEquiv: string | undefined;
  let samples: number | undefined;
  let steps: number | undefined;
  const positional: string[] = [];
  for (let i = 0; i < args.length; i++) {
    const arg = args[i];
    if (arg === "--json" || arg === "--no-prove" || arg === "--no-sim") continue;
    if (arg === "--equiv" && i + 1 < args.length) { equiv = args[++i]; continue; }
    if (arg.startsWith("--equiv=")) { equiv = arg.slice("--equiv=".length); continue; }
    if (arg === "--dafny-equiv" && i + 1 < args.length) { dafnyEquiv = args[++i]; continue; }
    if (arg.startsWith("--dafny-equiv=")) { dafnyEquiv = arg.slice("--dafny-equiv=".length); continue; }
    if (arg === "--samples" && i + 1 < args.length) { samples = Number(args[++i]); continue; }
    if (arg.startsWith("--samples=")) { samples = Number(arg.slice("--samples=".length)); continue; }
    if (arg === "--steps" && i + 1 < args.length) { steps = Number(args[++i]); continue; }
    if (arg.startsWith("--steps=")) { steps = Number(arg.slice("--steps=".length)); continue; }
    if (arg.startsWith("-")) throw new Error(`unknown option for compare: ${arg}`);
    positional.push(arg);
  }
  if (positional.length !== 2) {
    throw new Error("usage: vibestack compare <specA> <specB> [--equiv <expr|file>] [--dafny-equiv <expr|file>] [--samples <n>] [--steps <n>] [--no-sim] [--no-prove] [--json]");
  }
  const res = await compareSpecs(positional[0], positional[1], {
    cwd,
    equiv,
    dafnyEquiv,
    samples,
    steps,
    simulate: !noSim,
    prove: !noProve,
  });
  if (json) {
    console.log(JSON.stringify(res, null, 2));
  } else {
    console.log(`${res.equivalent ? "✓" : "✗"} compare: ${res.summary}`);
    if (res.simulation && !res.simulation.ok) console.log(res.simulation.detail);
    if (res.proof && !res.proof.ok) {
      for (const e of res.proof.errors) console.log(`  error: ${e}`);
      for (const u of res.proof.unproved) console.log(`  unproved: ${u}`);
    }
  }
  return res.equivalent ? 0 : 1;
}
