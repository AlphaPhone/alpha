import { execFileSync, spawnSync } from "node:child_process";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { afterAll, beforeAll, describe, expect, it } from "vitest";
import type { ResolvedOwnerConfig } from "../../config.ts";
import type { Model } from "../../gen.ts";
import { emitRustOwner } from "../../gen/rust.ts";
import { readSpecs, type Spec } from "../../parse.ts";
import type { Step } from "../../simulate.ts";
import { ensureClippyConfDir, replayRustBatch, rustTarget } from "../rust.ts";
import { runCargoCommand } from "../shared.ts";
import {
  compileSpecsWithQuint,
  createTempTracker,
  makeTestMemory,
  makeTestOwnerConfig,
  writeEmittedFiles,
} from "./_helpers.ts";

const temps = createTempTracker();
const makeTempDir = temps.makeTempDir;
const prevCargoTargetDir = process.env.CARGO_TARGET_DIR;
const sharedCargoTargetDir = prevCargoTargetDir || path.join(os.tmpdir(), "vibestack-rust-test-target");

beforeAll(() => {
  fs.mkdirSync(sharedCargoTargetDir, { recursive: true });
  process.env.CARGO_TARGET_DIR = sharedCargoTargetDir;
});

afterAll(() => {
  if (prevCargoTargetDir === undefined) delete process.env.CARGO_TARGET_DIR;
  else process.env.CARGO_TARGET_DIR = prevCargoTargetDir;
  temps.cleanup();
});

function makeRustOwnerConfig(overrides: Partial<ResolvedOwnerConfig> = {}): ResolvedOwnerConfig {
  return makeTestOwnerConfig("rust", "cargo", "cargo", { runtime: "effect", ...overrides });
}

const makeMemory = makeTestMemory;

const initialOrderState = () => ({
  status: { tag: "Draft" },
  tags: [],
  meta: Object.create(null),
  total: "0",
  limit: "1000",
  history: [],
});

async function compileSpecs(specs: Spec[]): Promise<Map<string, Model>> {
  return (await compileSpecsWithQuint(specs, makeTempDir("vs-rust-qnt-"))).models;
}

function writeEmittedCrate(ownerDir: string, files: readonly { path: string; content: string }[]): string {
  const genDir = path.join(ownerDir, "gen");
  writeEmittedFiles(genDir, files);
  return genDir;
}

async function runCargoCmd(args: string[], cwd: string): Promise<string> {
  const res = await runCargoCommand(args, cwd);
  if (!res.ok) throw new Error(`cargo ${args.join(" ")} failed:\n${res.output}`);
  return res.output;
}

const ORDER_SPEC_MD = `# Order Machine

## Types

### Order types

\`\`\`quint
import num.* from "./num"

type Role = Customer | Admin

type Status = Draft | Paid({ amount: U64, note: str }) | Cancelled

type Effect = Notify({ target: str }) | Charge({ amount: U64 })

type Geo = { lat: int, lng: int }

type State = {
  status: Status,
  tags: Set[str],
  meta: str -> int,
  total: I64,
  limit: U64,
  history: List[int]
}

type StepOut = { state: State, out: List[Effect] }
\`\`\`

## Helpers

### Validation and math

\`\`\`quint
pure def validGeo(g: Geo): bool = -90 <= g.lat and g.lat <= 90 and -180 <= g.lng and g.lng <= 180

pure def truncDiv(a: int, b: int): int = if (b == 0) 0 else a / b

pure def truncMod(a: int, b: int): int = if (b == 0) 0 else a % b

pure def isAdmin(r: Role): bool = r == Admin
\`\`\`

## Transitions

### Initial state

\`\`\`quint
pure val initial: State = {
  status: Draft,
  tags: Set(),
  meta: Map(),
  total: 0,
  limit: 1000,
  history: List()
}
\`\`\`

### Pay an order

\`\`\`quint
pure def canPay(s: State, amount: U64, by: Role): bool =
  s.status == Draft and amount > 0 and amount <= s.limit and (by == Customer or by == Admin)

pure def pay(s: State, amount: U64, note: str, key: str, tag: str, by: Role): StepOut = {
  state: {
    ...s,
    status: Paid({ amount: amount, note: note }),
    tags: s.tags.union(Set(tag)),
    meta: s.meta.put(key, 42),
    total: s.total + amount,
    history: s.history.append(1)
  },
  out: List(Charge({ amount: amount }), Notify({ target: note }))
}
\`\`\`

### Cancel an order

\`\`\`quint
pure def canCancel(s: State, by: Role): bool =
  by == Admin and s.status != Cancelled

pure def cancel(s: State, by: Role): State = {
  ...s,
  status: Cancelled
}
\`\`\`

## Invariants

### Always non-negative total

\`\`\`quint
pure def alwaysNonNegative(s: State): bool = s.total >= 0
\`\`\`
`;

const SECRET_OPAQUE_SPEC_MD = `# Secret and Opaque Vault

## Types

### Vault types

\`\`\`quint
type SecretCard = str

type Vault = {
  card: SecretCard,
  score: int,
  last4: str
}
\`\`\`

## Opaque

### External risk scorer

\`\`\`quint
const riskScore: (int) => int
\`\`\`

## Transitions

### Initial vault

\`\`\`quint
pure val initial: Vault = {
  card: "",
  score: 0,
  last4: ""
}
\`\`\`

### Store card

\`\`\`quint
pure def declassifyLast4(c: SecretCard): str = c

pure def canStore(v: Vault, amount: int): bool = amount >= 0

pure def store(v: Vault, card: SecretCard, amount: int): Vault = {
  card: card,
  score: riskScore(amount),
  last4: declassifyLast4(card)
}
\`\`\`

## Invariants

### Always non-negative score

\`\`\`quint
pure def alwaysScoreNonNeg(v: Vault): bool = v.score >= 0
\`\`\`
`;

async function emitOrderFixture(prefix: string, namespace: string) {
  const root = makeTempDir(prefix);
  const specs = readSpecs(root, { "spec/order.md": ORDER_SPEC_MD });
  const orderSpec = specs.find((s) => s.name === "order")!;
  const models = await compileSpecs(specs);
  const owner = makeRustOwnerConfig();
  const emitted = emitRustOwner({ root, ownerDir: root, namespace, owner, specs, models, needed: ["num", "order"] });
  return { root, specs, orderSpec, models, owner, emitted };
}

describe("Mode-1 Rust native emitter & TargetBackend", () => {
  it.concurrent("emits a #![no_std] #![forbid(unsafe_code)] crate passing cargo check, clippy, replay + wire roundtrip, and security/numeric tests", async () => {
    const { root, orderSpec, models, owner, emitted } = await emitOrderFixture("vs-rust-order-", "acme-orders");

    const paths = emitted.files.map((f) => f.path);
    expect(paths).toContain("Cargo.toml");
    expect(paths).toContain("src/lib.rs");
    expect(paths).toContain("src/_machine.rs");
    expect(paths).toContain("src/order.rs");
    expect(paths).toContain("tests/replay.rs");

    const cargoToml = emitted.files.find((f) => f.path === "Cargo.toml")!.content;
    expect(cargoToml).not.toContain("ruint");
    const libRs = emitted.files.find((f) => f.path === "src/lib.rs")!.content;
    expect(libRs).toContain("#![no_std]");
    expect(libRs).toContain("#![forbid(unsafe_code)]");

    const orderHeader = emitted.files.find((f) => f.path === "src/order.rs")!.content;
    expect(orderHeader).toContain("run `vibestack gen`");
    expect(orderHeader).not.toContain("pnpm gen");

    const genDir = writeEmittedCrate(root, emitted.files);
    const manifest = path.join(genDir, "Cargo.toml");

    // 1. Verify pure #![no_std] build without default json feature
    await runCargoCmd(["check", "--manifest-path", manifest, "--no-default-features"], root);

    // 2. Verify full typecheck & clippy (-D unwrap_used -D expect_used -D panic) via rustTarget.typecheck
    const tc = await rustTarget.typecheck({ root, ownerDir: root, dirPrefix: "", owner, memory: makeMemory(root) });
    expect(tc?.ok, tc?.detail).toBe(true);

    // 3. Verify replay + JSON wire roundtrip including adversarial map keys (__proto__, constructor, $x)
    const payMeta = Object.create(null);
    payMeta["__proto__"] = 42;
    const payState = {
      status: { tag: "Paid", amount: "250", note: "receipt-1" },
      tags: ["vip"],
      meta: payMeta,
      total: "250",
      limit: "1000",
      history: [1],
    };
    const cancelState = {
      ...payState,
      status: { tag: "Cancelled" },
    };
    const traces: Step[][] = [[
      { state: initialOrderState() },
      {
        event: {
          type: "pay",
          amount: "250",
          note: "receipt-1",
          key: "__proto__",
          tag: "vip",
          by: "Customer",
          extraIgnoredField: "should-be-stripped",
        } as unknown as Step["event"],
        state: payState,
        out: [
          { tag: "Charge", amount: "250" },
          { tag: "Notify", target: "receipt-1" },
        ],
      },
      {
        event: { type: "cancel", by: "Admin" } as unknown as Step["event"],
        state: cancelState,
        out: [],
      },
    ]];

    const replayRes = await rustTarget.replay!({
      root,
      ownerDir: root,
      owner,
      spec: orderSpec,
      model: models.get("order")!,
      traces,
      wireRoundtrip: true,
      memory: makeMemory(root),
    });
    expect(replayRes.ok, replayRes.detail).toBe(true);

    const extraTest = `
use acme_orders_gen::_conformance::{run_jsonl_v2_io, ConformanceDriver};
use acme_orders_gen::_machine::{
    checked_div_i64, checked_rem_i64, file_debt, file_receipt, CoreError, JsonFileStore, Sender,
};
use acme_orders_gen::order::{
    accept, encode_event_str, encode_state_str, initial, parse_event_str, parse_state_str,
    trunc_div, trunc_mod, Event, Geo, Role, State, ValidGeo,
};
use acme_orders_gen::order_conformance::{
    replay_jsonl_trace, Driver, TypedDriverAdapter, TypedStepResult,
};
use acme_orders_gen::order_machine::{Machine, MachineError, MemoryStore};
use std::collections::BTreeMap;
use std::sync::{Arc, Mutex};

struct OrderTypedDriver {
    machine: Machine,
}

impl Driver for OrderTypedDriver {
    type Error = MachineError;

    fn reset(&mut self) -> Result<State, Self::Error> {
        self.machine = Machine::new();
        self.machine.get()
    }

    fn step(
        &mut self,
        event: Event,
        by: Option<Role>,
    ) -> Result<TypedStepResult<State, Vec<acme_orders_gen::order::Effect>>, Self::Error> {
        let Some(role) = by else {
            return Ok(TypedStepResult::refused(self.machine.get()?, "not_a_sender", "missing sender"));
        };
        let sender = Sender::authenticated(role);
        match self.machine.send_accepted(&event, &sender) {
            Ok((step_out, accepted)) => {
                let receipts: Vec<_> = step_out
                    .out
                    .iter()
                    .cloned()
                    .map(|eff| file_receipt(&accepted, eff).into_filed())
                    .collect();
                let res = TypedStepResult::applied(step_out.state)
                    .with_out(step_out.out)
                    .with_filed_receipts(&receipts)
                    .map_err(|e| MachineError::Serialize(e.to_string()))?;
                Ok(res)
            }
            Err(MachineError::Rejected) => {
                Ok(TypedStepResult::refused(self.machine.get()?, "rejected", "guard false"))
            }
            Err(err) => Err(err),
        }
    }

    fn state(&self) -> Result<State, Self::Error> {
        self.machine.get()
    }
}

#[test]
fn semantics_and_capabilities() -> Result<(), String> {
    assert_eq!(trunc_div(-7, 2), -3);
    assert_eq!(trunc_mod(-7, 2), -1);
    assert_eq!(trunc_div(7, -2), -3);
    assert_eq!(trunc_mod(7, -2), 1);
    assert_eq!(trunc_div(-7, -2), 3);
    assert_eq!(trunc_mod(-7, -2), -1);

    assert_eq!(checked_div_i64(i64::MIN, -1), Err(CoreError::Overflow));
    assert_eq!(checked_rem_i64(i64::MIN, -1), Err(CoreError::Overflow));
    assert_eq!(checked_div_i64(10, 0), Err(CoreError::DivisionByZero));

    let valid_geo = ValidGeo::try_from(Geo { lat: 45, lng: -122 }).map_err(|e| e.to_string())?;
    assert_eq!(valid_geo.as_ref(), &Geo { lat: 45, lng: -122 });
    let geo_json = serde_json::to_string(&valid_geo).map_err(|e| e.to_string())?;
    let geo_rt: ValidGeo = serde_json::from_str(&geo_json).map_err(|e| e.to_string())?;
    assert_eq!(geo_rt, valid_geo);
    assert!(serde_json::from_str::<ValidGeo>(r#"{"lat":95,"lng":0}"#).is_err());
    assert!(ValidGeo::try_from(Geo { lat: 95, lng: 0 }).is_err());

    let s0 = initial();
    let ev = Event::Pay {
        amount: 50,
        note: String::from("ok"),
        key: String::from("constructor"),
        tag: String::from("t1"),
    };
    assert_eq!(ev.event_type(), "pay");
    assert_eq!(encode_event_str(&ev).map(|s| parse_event_str(&s)).map_err(|e| e.to_string())?, Some(ev.clone()));
    let sender = Sender::authenticated(Role::Customer);
    let (step_out, accepted) = accept(&s0, &ev, &sender).map_err(|e| format!("{:?}", e))?;
    assert_eq!(accepted.spec(), "order");
    assert_eq!(accepted.step(), "pay");
    assert_eq!(accepted.event(), &ev);
    assert_eq!(step_out.out.len(), 2);
    let r1 = file_receipt(&accepted, step_out.out[0].clone());
    let r2 = file_receipt(&accepted, step_out.out[1].clone());
    assert!(!r1.is_debt());
    assert_eq!(r1.spec(), "order");
    assert_eq!(r1.step(), Some("pay"));
    assert_eq!(r1.effect(), &step_out.out[0]);
    assert_eq!(r2.effect(), &step_out.out[1]);
    let filed_ok = r1.into_filed();
    assert_eq!(filed_ok.spec, "order");
    assert_eq!(filed_ok.step.as_deref(), Some("pay"));
    assert_eq!(filed_ok.event, ev);
    let debt = file_debt::<acme_orders_gen::order::Spec, _, _>(ev.clone(), step_out.out[0].clone());
    assert!(debt.is_debt());
    let filed_debt = debt.into_filed();
    assert_eq!(filed_debt.spec, "order");
    assert_eq!(filed_debt.step, None);
    assert_eq!(filed_debt.event, ev);

    let ser_err: MachineError = MachineError::Serialize(String::from("boom"));
    assert!(ser_err.to_string().contains("failed to serialize state"));
    let store = MemoryStore::new();
    assert!(store.try_save("k", "v").is_ok());
    assert_eq!(store.try_load("k").ok().flatten().as_deref(), Some("v"));

    let machine = Arc::new(Machine::new());
    let observed = Arc::new(Mutex::new(Vec::<State>::new()));
    let observed_clone = Arc::clone(&observed);
    let sub_id = machine
        .subscribe(move |st| {
            if let Ok(mut guard) = observed_clone.lock() {
                guard.push(st.clone());
            }
        })
        .map_err(|e| e.to_string())?;
    let customer_typed = acme_orders_gen::_machine::TypedSender::<Role, acme_orders_gen::order::role_markers::Customer>::authenticated(Role::Customer);
    let (res_pay, acc_pay) = machine
        .send_pay_accepted(&customer_typed, 25, String::from("sub"), String::from("k1"), String::from("t1"))
        .map_err(|e| e.to_string())?;
    assert_eq!(acc_pay.step(), "pay");
    assert_eq!(res_pay.out.len(), 2);
    assert_eq!(observed.lock().map_err(|_| String::from("poison"))?.len(), 1);
    assert!(machine.unsubscribe(sub_id).map_err(|e| e.to_string())?);
    let (_, acc_cancel) = machine
        .receive_accepted(&serde_json::json!({"type": "cancel"}), &Sender::authenticated(Role::Admin))
        .map_err(|e| e.to_string())?;
    assert_eq!(acc_cancel.step(), "cancel");
    assert_eq!(observed.lock().map_err(|_| String::from("poison"))?.len(), 1);

    let store_dir = std::env::temp_dir().join(format!("vs-order-store-{}", std::process::id()));
    let _ = std::fs::remove_dir_all(&store_dir);
    let file_store = JsonFileStore::new(&store_dir);
    let persisted = Machine::with_store(file_store.clone(), "ord-1");
    let _ = persisted
        .send_pay(&customer_typed, 30, String::from("fs"), String::from("k"), String::from("t"))
        .map_err(|e| e.to_string())?;
    let reopened = Machine::open(file_store, "ord-1").map_err(|e| e.to_string())?;
    assert_eq!(reopened.get().map_err(|e| e.to_string())?.total, 30);
    let _ = std::fs::remove_dir_all(&store_dir);

    let mut typed_driver = OrderTypedDriver { machine: Machine::new() };
    let trace_jsonl = [
        r#"{"op":"init"}"#,
        r#"{"event":{"type":"pay","amount":"50","note":"ok","key":"k","tag":"t1"},"by":"Customer","outcome":"accepted","out":[{"tag":"Charge","amount":"50"},{"tag":"Notify","target":"ok"}]}"#,
        r#"{"event":{"type":"pay","amount":"1","note":"no","key":"k","tag":"t2"},"by":"Admin","outcome":"refused"}"#,
        r#"{"raw":{"type":"nope"},"outcome":"refused"}"#,
    ].join("\\n");
    let steps_run = replay_jsonl_trace(&mut typed_driver, &trace_jsonl)?;
    assert_eq!(steps_run, 3);

    let mut adapter = TypedDriverAdapter::new(OrderTypedDriver { machine: Machine::new() });
    let wire_in = format!(
        "{}\\n{}\\n{}\\n",
        r#"{"op":"init"}"#,
        r#"{"event":{"type":"pay","amount":"40","note":"wire","key":"k","tag":"t1"},"by":"Customer"}"#,
        r#"{"op":"close"}"#,
    );
    let mut wire_out = Vec::<u8>::new();
    run_jsonl_v2_io(&mut adapter, wire_in.as_bytes(), &mut wire_out).map_err(|e| e.to_string())?;
    let out_str = String::from_utf8(wire_out).map_err(|e| e.to_string())?;
    let out_lines: Vec<serde_json::Value> = out_str
        .lines()
        .map(|l| serde_json::from_str(l).map_err(|e| e.to_string()))
        .collect::<Result<_, _>>()?;
    assert_eq!(out_lines.len(), 2);
    assert_eq!(out_lines[1]["outcome"], serde_json::json!("accepted"));
    assert_eq!(out_lines[1]["out"].as_array().map(|a| a.len()), Some(2));
    assert_eq!(out_lines[1]["receipts"].as_array().map(|a| a.len()), Some(2));
    assert_eq!(out_lines[1]["receipts"][0]["spec"], serde_json::json!("order"));
    assert_eq!(out_lines[1]["receipts"][0]["step"], serde_json::json!("pay"));
    assert!(adapter.observe("default").is_some());

    let mut s_map = initial();
    let mut m = BTreeMap::new();
    m.insert(String::from("__proto__"), 1);
    m.insert(String::from("constructor"), 2);
    s_map.meta = m;
    let json = encode_state_str(&s_map).map_err(|e| e.to_string())?;
    assert!(json.contains("\\"__proto__\\":1"));
    assert!(json.contains("\\"constructor\\":2"));
    assert!(!json.contains("$__proto__"));
    let parsed_back = parse_state_str(&json).ok_or_else(|| String::from("roundtrip failed"))?;
    assert_eq!(parsed_back, s_map);

    assert!(parse_state_str(r#"{"status":{"tag":"Draft"},"tags":[],"meta":{},"total":"0","limit":"10","history":[],"extra":1}"#).is_none());
    assert!(parse_event_str(r#"{"type":"cancel","unknownExtra":123}"#).is_some());
    assert!(parse_state_str(r#"{"status":{"tag":"Draft"},"tags":[],"meta":{},"total":"0","limit":"10","history":[9007199254740992]}"#).is_none());
    assert!(parse_state_str(r#"{"status":{"tag":"Draft"},"tags":[],"meta":{},"total":"01","limit":"10","history":[]}"#).is_none());
    assert!(parse_state_str(r#"{"status":{"tag":"Draft"},"tags":[],"meta":{},"total":"-0","limit":"10","history":[]}"#).is_none());
    assert!(parse_state_str(r#"{"status":{"tag":"Draft"},"tags":[],"meta":{},"total":"+1","limit":"10","history":[]}"#).is_none());
    assert!(parse_state_str(r#"{"status":{"tag":"Draft"},"tags":[],"meta":{},"total":"0","limit":10,"history":[]}"#).is_none());
    assert!(parse_state_str(r#"{"status":{"tag":"Draft"},"tags":["a","a"],"meta":{},"total":"0","limit":"10","history":[]}"#).is_none());

    Ok(())
}
`;
    fs.writeFileSync(path.join(genDir, "tests", "semantics.rs"), extraTest, "utf8");
    await runCargoCmd(["test", "--manifest-path", manifest, "--test", "semantics"], root);
    await runCargoCmd(["clippy", "--manifest-path", manifest, "--all-targets", "--features", "proptest", "--", "-D", "warnings"], root);
  }, 150_000);

  it.concurrent("enforces Secret redaction and Opaque trait replay end-to-end", async () => {
    const root = makeTempDir("vs-rust-vault-");
    const specs = readSpecs(root, { "spec/vault.md": SECRET_OPAQUE_SPEC_MD });
    const vaultSpec = specs.find((s) => s.name === "vault")!;
    const models = await compileSpecs(specs);
    const owner = makeRustOwnerConfig();
    const emitted = emitRustOwner({
      root,
      ownerDir: root,
      namespace: "vault",
      owner,
      specs,
      models,
      needed: ["vault"],
    });

    const vaultRs = emitted.files.find((f) => f.path === "src/vault.rs")!.content;
    expect(vaultRs).toContain("pub trait Opaque");
    expect(vaultRs).toContain("<Secret:SecretCard>");
    expect(vaultRs).not.toContain("impl core::fmt::Display for SecretCard");
    expect(vaultRs).not.toContain("serde::Serialize");

    const genDir = writeEmittedCrate(root, emitted.files);
    const tc = await rustTarget.typecheck({ root, ownerDir: root, dirPrefix: "", owner, memory: makeMemory(root) });
    expect(tc?.ok, tc?.detail).toBe(true);

    const traces: Step[][] = [[
      {
        state: { card: "", score: 0, last4: "" },
        tables: {
          riskScore: {
            rows: [[[100], 7]],
            otherwise: 1,
          },
        },
      },
      {
        event: { type: "store", card: "4242-secret", amount: 100 } as unknown as Step["event"],
        state: { card: "4242-secret", score: 7, last4: "4242-secret" },
      },
    ]];

    const replayRes = await rustTarget.replay!({
      root,
      ownerDir: root,
      owner,
      spec: vaultSpec,
      model: models.get("vault")!,
      traces,
      wireRoundtrip: true,
      memory: makeMemory(root),
    });
    expect(replayRes.ok, replayRes.detail).toBe(true);

    const secretTest = `
use std::collections::BTreeSet;
use vault_gen::vault::{parse_state_str, step, Event, Opaque, SecretCard};
use vault_gen::vault_machine::{Machine, MachineError, MemoryStore};

struct FixedRisk;
impl Opaque for FixedRisk {
    fn risk_score(&self, p0: i64) -> i64 { if p0 > 50 { 9 } else { 1 } }
}

#[test]
fn secret_redacts_debug_and_uses_opaque() -> Result<(), String> {
    let s0 = parse_state_str(r#"{"card":"super-secret-pan","score":0,"last4":""}"#)
        .ok_or_else(|| String::from("parse_state failed"))?;
    let dbg = format!("{:?}", s0);
    assert!(dbg.contains("<Secret:SecretCard>"), "expected redacted debug, got {}", dbg);
    assert!(!dbg.contains("super-secret-pan"), "secret leaked into Debug output!");

    let mut card_set = BTreeSet::<SecretCard>::new();
    card_set.insert(s0.card.clone());
    assert_eq!(card_set.len(), 1);

    let err_with_store = Machine::with_store(MemoryStore::new(), "k", FixedRisk);
    assert!(matches!(err_with_store, Err(MachineError::SecretStateNotPersistable)));
    let err_open = Machine::open(MemoryStore::new(), "k", FixedRisk);
    assert!(matches!(err_open, Err(MachineError::SecretStateNotPersistable)));

    let mem_machine = Machine::new(FixedRisk);
    let ev = vault_gen::vault::parse_event_str(r#"{"type":"store","card":"9999","amount":80}"#)
        .ok_or_else(|| String::from("parse_event failed"))?;
    let s1 = step(&s0, &ev, &FixedRisk);
    assert_eq!(s1.score, 9);
    assert_eq!(s1.last4, "9999");
    let s2 = mem_machine.send(&ev).map_err(|e| e.to_string())?;
    assert_eq!(s2.score, 9);
    let _ = Event::Store { card: s1.card.clone(), amount: 1 };
    Ok(())
}
`;
    fs.writeFileSync(path.join(genDir, "tests", "secret_check.rs"), secretTest, "utf8");
    await runCargoCmd(["test", "--manifest-path", path.join(genDir, "Cargo.toml"), "--test", "secret_check", "--test", "properties"], root);
  }, 150_000);

  it.concurrent("supports UniFFI attributes when faces.uniffi is enabled and implements TargetBackend helpers", async () => {
    const root = makeTempDir("vs-rust-uniffi-");
    const specs = readSpecs(root, { "spec/order.md": ORDER_SPEC_MD });
    const models = await compileSpecs(specs);
    const owner = makeRustOwnerConfig({
      faces: { effect: false, store: false, react: false, uniffi: true, hypothesis: false },
    });
    const emitted = emitRustOwner({
      root,
      ownerDir: root,
      namespace: "mobile-core",
      owner,
      specs,
      models,
      needed: ["num", "order"],
    });
    const orderRs = emitted.files.find((f) => f.path === "src/order.rs")!.content;
    const libRs = emitted.files.find((f) => f.path === "src/lib.rs")!.content;
    expect(orderRs).toContain(`#[cfg_attr(feature = "uniffi", derive(uniffi::Record))]`);
    expect(orderRs).toContain(`#[cfg_attr(feature = "uniffi", derive(uniffi::Enum))]`);
    expect(libRs).toContain(`uniffi::setup_scaffolding!();`);

    writeEmittedCrate(root, emitted.files);
    const fp = await rustTarget.fingerprint(root);
    expect(fp.id).toBe("rust");
    expect(fp.version).toContain("rustc");
    expect(rustTarget.isTestFile?.("tests/replay.rs")).toBe(true);
    expect(rustTarget.isTestFile?.("src/lib.rs")).toBe(false);

    const hash1 = rustTarget.inputFingerprint?.(root, "types", "normal");
    expect(hash1).toBeTruthy();
    const stamps = rustTarget.fastStamps?.(root, root) ?? [];
    expect(stamps.length).toBeGreaterThanOrEqual(4);
    expect(stamps.some(([k]) => k === "bin:rustc")).toBe(true);
    expect(stamps.some(([k]) => k === "bin:cargo")).toBe(true);

    fs.writeFileSync(path.join(root, "clippy.toml"), "too-many-lines-threshold = 200\n", "utf8");
    const hash2 = rustTarget.inputFingerprint?.(root, "types", "normal");
    expect(hash2).not.toBe(hash1);
    fs.writeFileSync(path.join(root, "rustfmt.toml"), "max_width = 100\n", "utf8");
    const hash3 = rustTarget.inputFingerprint?.(root, "types", "normal");
    expect(hash3).not.toBe(hash2);
    fs.writeFileSync(path.join(root, "rust-toolchain.toml"), '[toolchain]\nchannel = "stable"\n', "utf8");
    const hash4 = rustTarget.inputFingerprint?.(root, "types", "normal");
    expect(hash4).not.toBe(hash3);
    fs.mkdirSync(path.join(root, ".cargo"), { recursive: true });
    fs.writeFileSync(path.join(root, ".cargo", "config.toml"), "[build]\n", "utf8");
    const hash5 = rustTarget.inputFingerprint?.(root, "types", "normal");
    expect(hash5).not.toBe(hash4);

    const kaniRes = await rustTarget.verify?.({
      root,
      ownerDir: root,
      dirPrefix: "",
      owner: makeRustOwnerConfig({
        stages: { types: "cargo", tests: "cargo", explore: "skip", verify: "kani" },
      }),
      specs,
      models,
      memory: makeMemory(root),
    });
    expect(kaniRes).toBeDefined();
  });

  it.concurrent("emits _conformance, _machine, _kinds, _emulate, properties, CoreError: Error, step_inv, and enforces policy lint + split clippy + replay cache", async () => {
    const root = makeTempDir("vs-rust-parity-");
    fs.mkdirSync(path.join(root, "emulators"), { recursive: true });
    fs.writeFileSync(
      path.join(root, "emulators", "manifest.json"),
      JSON.stringify({
        version: 1,
        entries: [{ service: "leaderboard", kind: "http", provider: "vibestack-custom", baseUrlEnv: "LEADERBOARD_BASE_URL", files: [], status: "verified", contractHash: "abc" }],
      }),
      "utf8",
    );
    const specs = readSpecs(root, { "spec/order.md": ORDER_SPEC_MD });
    const orderSpec = specs.find((s) => s.name === "order")!;
    const models = await compileSpecs(specs);
    const orderModel = models.get("order")!;
    models.set("order", {
      ...orderModel,
      ir: {
        ...orderModel.ir,
        evaluatedInstances: [
          {
            name: "payRoute",
            kind: "endpoint",
            typeName: "Endpoint",
            value: { method: "Post", path: "/api/orders/:id/pay", does: "pay", as: "Customer" },
            doc: "Pay an order route",
          },
          {
            name: "readRoute",
            kind: "endpoint",
            typeName: "Endpoint",
            value: { method: "Get", path: "/api/orders/:id", does: "", as: "" },
          },
        ],
      },
    });
    const owner = makeRustOwnerConfig({
      faces: { effect: false, store: false, react: false, uniffi: false, hypothesis: false, proptest: true },
    });
    const emitted = emitRustOwner({
      root,
      ownerDir: root,
      namespace: "parity-orders",
      owner,
      specs,
      models,
      needed: ["num", "order"],
    });

    const paths = emitted.files.map((f) => f.path);
    expect(paths).toContain("src/_conformance.rs");
    expect(paths).toContain("src/_emulate.rs");
    expect(paths).toContain("src/order_machine.rs");
    expect(paths).toContain("src/order_kinds.rs");
    expect(paths).toContain("tests/properties.rs");

    const machineBase = emitted.files.find((f) => f.path === "src/_machine.rs")!.content;
    expect(machineBase).toContain("impl core::error::Error for CoreError {}");
    const orderRs = emitted.files.find((f) => f.path === "src/order.rs")!.content;
    expect(orderRs).toContain("pub fn step_inv(");
    const kindsRs = emitted.files.find((f) => f.path === "src/order_kinds.rs")!.content;
    expect(kindsRs).toContain("/api/orders/{id}/pay");
    expect(kindsRs).toContain("ALL_ENDPOINTS");
    const emuRs = emitted.files.find((f) => f.path === "src/_emulate.rs")!.content;
    expect(emuRs).toContain("VIBESTACK_EMULATE_LEADERBOARD_URL");
    const propsRs = emitted.files.find((f) => f.path === "tests/properties.rs")!.content;
    expect(propsRs).toContain("PROPTEST_CASES");
    expect(propsRs).toContain("vibestack_proptest_config()");

    const genDir = writeEmittedCrate(root, emitted.files);
    const mem = makeMemory(root);

    const testRes = await rustTarget.runTests!({
      root,
      ownerDir: root,
      dirPrefix: "",
      owner,
      specs,
      mode: "normal",
      fresh: true,
      memory: mem,
    });
    expect(testRes?.ok, testRes?.detail).toBe(true);

    const parityTest = `
use parity_orders_gen::_conformance::{run_jsonl_v2_io, ConformanceDriver, StepResult};
use parity_orders_gen::_emulate::{leaderboard_url, resolve_service_url};
use parity_orders_gen::_machine::{CoreError, TypedSender};
use parity_orders_gen::order::{self, role_markers, Event, Role};
use parity_orders_gen::order_kinds::{assert_all_endpoints_registered, PAY_ROUTE, READ_ROUTE};
use parity_orders_gen::order_machine::{Machine, MemoryStore};
use std::io::Cursor;

struct TestDriver {
    machine: Machine<MemoryStore>,
}

impl ConformanceDriver for TestDriver {
    fn init(&mut self, _keys: Option<&[String]>) -> serde_json::Value {
        self.machine = Machine::new();
        serde_json::to_value(self.machine.get().expect("get")).expect("to_value")
    }
    fn step(&mut self, _key: &str, event: serde_json::Value, by: Option<serde_json::Value>) -> StepResult {
        let role = by.as_ref().and_then(order::parse_sender).expect("sender");
        let sender = parity_orders_gen::_machine::Sender::authenticated(role);
        match self.machine.receive(&event, &sender) {
            Ok(out) => StepResult::applied(serde_json::to_value(&out.state).expect("st")),
            Err(_) => StepResult::refused(serde_json::to_value(self.machine.get().expect("g")).expect("v"), "rejected", "guard"),
        }
    }
}

#[test]
fn parity_runtime_and_conformance() {
    let err: &dyn core::error::Error = &CoreError::Rejected;
    assert!(err.to_string().contains("rejected"));

    let m = Machine::new();
    let customer = TypedSender::<Role, role_markers::Customer>::authenticated(Role::Customer);
    let out = m.send_pay(&customer, 100, String::from("n"), String::from("k"), String::from("t")).expect("pay");
    assert_eq!(out.state.total, 100);
    assert!(order::step_inv(&order::initial(), &out.state));

    assert_eq!(PAY_ROUTE.axum_path, "/api/orders/{id}/pay");
    assert_eq!(READ_ROUTE.axum_path, "/api/orders/{id}");
    assert!(assert_all_endpoints_registered(&["payRoute", "readRoute"]).is_ok());
    assert!(assert_all_endpoints_registered(&["payRoute"]).is_err());

    assert_eq!(leaderboard_url("http://default.local"), "http://default.local");
    assert_eq!(resolve_service_url("leaderboard", "http://fallback"), "http://fallback");

    let input = concat!(
        "{}\\n",
        "{\\"event\\":{\\"type\\":\\"pay\\",\\"amount\\":\\"50\\",\\"note\\":\\"a\\",\\"key\\":\\"k\\",\\"tag\\":\\"t\\"},\\"by\\":\\"Customer\\"}\\n",
        "{\\"raw\\":{\\"type\\":\\"nope\\"},\\"by\\":\\"Customer\\"}\\n",
        "{\\"op\\":\\"close\\"}\\n"
    );
    let mut driver = TestDriver { machine: Machine::new() };
    let mut out_buf = Vec::new();
    run_jsonl_v2_io(&mut driver, Cursor::new(input.as_bytes()), &mut out_buf).expect("run_jsonl_v2");
    let lines: Vec<serde_json::Value> = String::from_utf8(out_buf)
        .expect("utf8")
        .lines()
        .map(|l| serde_json::from_str(l).expect("json"))
        .collect();
    assert_eq!(lines.len(), 3);
    assert!(lines[0].get("state").is_some());
    assert_eq!(lines[1].get("outcome").and_then(|v| v.as_str()), Some("accepted"));
    assert_eq!(lines[2].get("outcome").and_then(|v| v.as_str()), Some("refused"));
    for line in &lines {
        for k in line.as_object().expect("obj").keys() {
            assert!(matches!(k.as_str(), "state" | "out" | "receipts" | "outcome"), "illegal key: {}", k);
        }
    }
    let _ = Event::Cancel;
}
`;
    fs.writeFileSync(path.join(genDir, "tests", "parity.rs"), parityTest, "utf8");
    await runCargoCmd(["test", "--manifest-path", path.join(genDir, "Cargo.toml"), "--test", "parity"], root);

    const traces: Step[][] = [[{ state: initialOrderState() }]];
    const r1 = await rustTarget.replay!({ root, ownerDir: root, owner, spec: orderSpec, model: models.get("order")!, traces, wireRoundtrip: true, memory: mem });
    expect(r1.ok, r1.detail).toBe(true);
    const r2 = await rustTarget.replay!({ root, ownerDir: root, owner, spec: orderSpec, model: models.get("order")!, traces, wireRoundtrip: true, memory: mem });
    expect(r2.ok).toBe(true);
    expect(r2.summary).toContain("cached");

    fs.mkdirSync(path.join(root, "src"), { recursive: true });
    fs.writeFileSync(path.join(root, "src", "lib.rs"), "pub fn bad() { unsafe {} }\n", "utf8");
    const policyFail = await rustTarget.typecheck({ root, ownerDir: root, dirPrefix: "", owner, memory: makeMemory(root) });
    expect(policyFail?.ok).toBe(false);
    expect(policyFail?.detail).toContain("rust/unsafe");
  }, 150_000);

  it.concurrent("enforces single-pass CLIPPY_CONF_DIR, cargo fmt --check, kind-scoped fingerprints, workspace-unified replay, and zero-clone codegen", async () => {
    const { root, orderSpec, models, owner, emitted } = await emitOrderFixture("vs-rust-opt-", "opt-orders");

    const orderRs = emitted.files.find((f) => f.path === "src/order.rs")!.content;
    expect(orderRs).toContain("fn step_unchecked(");
    expect(orderRs).toContain("crate::_machine::wire_de");
    expect(orderRs).not.toContain("input.clone()");
    const machineRs = emitted.files.find((f) => f.path === "src/order_machine.rs")!.content;
    expect(machineRs).toContain("self.events.receiver_count() > 0");
    const replayRs = emitted.files.find((f) => f.path === "tests/replay.rs")!.content;
    expect(replayRs).toContain("core::mem::replace(&mut current");
    expect(replayRs).not.toContain("let mut _before = current.clone();");

    writeEmittedCrate(root, emitted.files);
    fs.mkdirSync(path.join(root, "crates", "app", "src"), { recursive: true });
    fs.mkdirSync(path.join(root, "crates", "app", "tests"), { recursive: true });
    fs.writeFileSync(
      path.join(root, "Cargo.toml"),
      '[workspace]\nmembers = ["gen", "crates/app"]\nresolver = "2"\n',
      "utf8",
    );
    fs.writeFileSync(
      path.join(root, "crates", "app", "Cargo.toml"),
      [
        "[package]",
        'name = "opt-app"',
        'version = "0.1.0"',
        'edition = "2021"',
        "",
        "[dependencies]",
        'opt_orders_gen = { path = "../../gen" }',
        "",
      ].join("\n"),
      "utf8",
    );
    fs.writeFileSync(
      path.join(root, "crates", "app", "src", "lib.rs"),
      "#![forbid(unsafe_code)]\n\npub fn zero_total() -> i64 {\n    opt_orders_gen::order::initial().total\n}\n",
      "utf8",
    );
    fs.writeFileSync(
      path.join(root, "crates", "app", "tests", "smoke.rs"),
      "#[test]\nfn allows_unwrap_in_tests() {\n    let v = opt_app::zero_total().checked_add(0).unwrap();\n    assert_eq!(v, 0);\n}\n",
      "utf8",
    );

    const confDir = ensureClippyConfDir(root, root);
    expect(confDir).toBeDefined();
    const clippyToml = fs.readFileSync(path.join(confDir!, "clippy.toml"), "utf8");
    expect(clippyToml).toContain("allow-unwrap-in-tests = true");
    expect(clippyToml).toContain("allow-expect-in-tests = true");
    expect(clippyToml).toContain("allow-panic-in-tests = true");
    expect(clippyToml).toContain("allow-dbg-in-tests = true");
    expect(clippyToml).toContain("too-many-lines-threshold = 250");

    const tcPass = await rustTarget.typecheck({ root, ownerDir: root, dirPrefix: "", owner, memory: makeMemory(root) });
    expect(tcPass?.ok, tcPass?.detail).toBe(true);

    // Strict Clippy enforces --lib print bans, exit ban, and 250-line function threshold
    fs.writeFileSync(
      path.join(root, "crates", "app", "src", "main.rs"),
      "#![forbid(unsafe_code)]\n\nfn main() {\n    println!(\"cli output allowed\");\n}\n",
      "utf8",
    );
    const tcBinPrintOk = await rustTarget.typecheck({ root, ownerDir: root, dirPrefix: "", owner, memory: makeMemory(root) });
    expect(tcBinPrintOk?.ok, tcBinPrintOk?.detail).toBe(true);

    fs.writeFileSync(
      path.join(root, "crates", "app", "src", "lib.rs"),
      "#![forbid(unsafe_code)]\n\npub fn zero_total() -> i64 {\n    println!(\"leak\");\n    opt_orders_gen::order::initial().total\n}\n",
      "utf8",
    );
    const tcLibPrintFail = await rustTarget.typecheck({ root, ownerDir: root, dirPrefix: "", owner, memory: makeMemory(root) });
    expect(tcLibPrintFail?.ok).toBe(false);
    expect(tcLibPrintFail?.detail).toContain("print_stdout");

    fs.writeFileSync(
      path.join(root, "crates", "app", "src", "lib.rs"),
      "#![forbid(unsafe_code)]\n\npub fn zero_total() -> i64 {\n    opt_orders_gen::order::initial().total\n}\n\npub fn bail() -> ! {\n    std::process::exit(1)\n}\n",
      "utf8",
    );
    const tcExitFail = await rustTarget.typecheck({ root, ownerDir: root, dirPrefix: "", owner, memory: makeMemory(root) });
    expect(tcExitFail?.ok).toBe(false);
    expect(tcExitFail?.detail).toContain("clippy::exit");

    const longBody = Array.from({ length: 260 }, () => "    acc += 1;").join("\n");
    fs.writeFileSync(
      path.join(root, "crates", "app", "src", "lib.rs"),
      `#![forbid(unsafe_code)]\n\npub fn zero_total() -> i64 {\n    let mut acc = opt_orders_gen::order::initial().total;\n${longBody}\n    acc\n}\n`,
      "utf8",
    );
    const tcLongFail = await rustTarget.typecheck({ root, ownerDir: root, dirPrefix: "", owner, memory: makeMemory(root) });
    expect(tcLongFail?.ok).toBe(false);
    expect(tcLongFail?.detail).toContain("too_many_lines");

    fs.rmSync(path.join(root, "crates", "app", "src", "main.rs"));

    // Single-pass clippy still denies unwrap_used in src/ while allowing it in tests/
    fs.writeFileSync(
      path.join(root, "crates", "app", "src", "lib.rs"),
      "#![forbid(unsafe_code)]\n\npub fn zero_total() -> i64 {\n    let t = opt_orders_gen::order::initial().total;\n    t.checked_add(0).unwrap()\n}\n",
      "utf8",
    );
    const tcUnwrapFail = await rustTarget.typecheck({ root, ownerDir: root, dirPrefix: "", owner, memory: makeMemory(root) });
    expect(tcUnwrapFail?.ok).toBe(false);
    expect(tcUnwrapFail?.detail).toContain("unwrap_used");

    // cargo fmt --check catches unformatted user code and can be skipped via stages.lint = "skip"
    fs.writeFileSync(
      path.join(root, "crates", "app", "src", "lib.rs"),
      "#![forbid(unsafe_code)]\npub fn zero_total()->i64{opt_orders_gen::order::initial().total}\n",
      "utf8",
    );
    const tcFmtFail = await rustTarget.typecheck({ root, ownerDir: root, dirPrefix: "", owner, memory: makeMemory(root) });
    expect(tcFmtFail?.ok).toBe(false);
    expect(tcFmtFail?.summary).toContain("cargo fmt");

    const skipLintOwner = makeRustOwnerConfig({
      stages: { ...owner.stages, lint: "skip" } as ResolvedOwnerConfig["stages"],
    });
    const tcSkipFmt = await rustTarget.typecheck({ root, ownerDir: root, dirPrefix: "", owner: skipLintOwner, memory: makeMemory(root) });
    expect(tcSkipFmt?.ok, tcSkipFmt?.detail).toBe(true);

    // Restore formatted code and verify kind-scoped fingerprints
    fs.writeFileSync(
      path.join(root, "crates", "app", "src", "lib.rs"),
      "#![forbid(unsafe_code)]\n\npub fn zero_total() -> i64 {\n    opt_orders_gen::order::initial().total\n}\n",
      "utf8",
    );
    const driverFp1 = rustTarget.inputFingerprint!(root, "driver", "normal");
    const testsFp1 = rustTarget.inputFingerprint!(root, "tests", "normal");
    fs.appendFileSync(path.join(root, "crates", "app", "tests", "smoke.rs"), "// test edit\n");
    const driverFp2 = rustTarget.inputFingerprint!(root, "driver", "normal");
    const testsFp2 = rustTarget.inputFingerprint!(root, "tests", "normal");
    expect(driverFp2).toBe(driverFp1);
    expect(testsFp2).not.toBe(testsFp1);

    // Workspace-unified batched replay
    const traces: Step[][] = [[{ state: initialOrderState() }]];
    const batchOut = await replayRustBatch([
      { root, ownerDir: root, owner, spec: orderSpec, model: models.get("order")!, traces, wireRoundtrip: true, memory: makeMemory(root) },
    ]);
    expect(batchOut).toHaveLength(1);
    expect(batchOut[0]?.ok, batchOut[0]?.detail).toBe(true);
  }, 150_000);
});

function createMinimalWorkspace(prefix: string, pkgName: string, libRs: string): string {
  const root = makeTempDir(prefix);
  fs.mkdirSync(path.join(root, "crates", "app", "src"), { recursive: true });
  fs.writeFileSync(path.join(root, "Cargo.toml"), '[workspace]\nmembers = ["crates/app"]\nresolver = "2"\n', "utf8");
  fs.writeFileSync(
    path.join(root, "crates", "app", "Cargo.toml"),
    `[package]\nname = "${pkgName}"\nversion = "0.1.0"\nedition = "2024"\n`,
    "utf8",
  );
  fs.writeFileSync(path.join(root, "crates", "app", "src", "lib.rs"), libRs, "utf8");
  return root;
}

describe("Rust frozen, toolchain parity, Verus workspace, and nextest checks", () => {
  it("emits standalone [workspace], enforces --frozen missing/drifted Cargo.lock, and verifies optional vs required cargo audit/deny", async () => {
    const root = createMinimalWorkspace(
      "vs-rust-ws-sec-",
      "ws-app",
      "#![forbid(unsafe_code)]\n\npub fn answer() -> i32 {\n    42\n}\n",
    );

    const specs = readSpecs(root, { "spec/order.md": ORDER_SPEC_MD });
    const models = await compileSpecs(specs);
    const owner = makeRustOwnerConfig({
      faces: { effect: false, store: false, react: false, uniffi: false, hypothesis: false, proptest: true },
    });

    const emittedStandalone = emitRustOwner({
      root,
      ownerDir: root,
      namespace: "ws-standalone",
      owner,
      specs,
      models,
      needed: ["num", "order"],
    });
    const standaloneCargo = emittedStandalone.files.find((f) => f.path === "Cargo.toml")!.content;
    expect(standaloneCargo).toContain("[workspace]");

    writeEmittedCrate(root, emittedStandalone.files);

    const tcMissingLock = await rustTarget.typecheck({
      root,
      ownerDir: root,
      dirPrefix: "",
      owner,
      memory: makeMemory(root),
      frozen: true,
    });
    expect(tcMissingLock?.ok).toBe(false);
    expect(tcMissingLock?.summary).toContain("Cargo.lock is missing");

    const testMissingLock = await rustTarget.runTests!({
      root,
      ownerDir: root,
      dirPrefix: "",
      owner,
      specs,
      mode: "normal",
      fresh: true,
      frozen: true,
      memory: makeMemory(root),
    });
    expect(testMissingLock?.ok).toBe(false);
    expect(testMissingLock?.summary).toContain("Cargo.lock is missing");

    const testOk = await rustTarget.runTests!({
      root,
      ownerDir: root,
      dirPrefix: "",
      owner,
      specs,
      mode: "normal",
      fresh: true,
      memory: makeMemory(root),
    });
    expect(testOk?.ok, testOk?.detail).toBe(true);

    const withGenRoot = makeTempDir("vs-rust-ws-with-gen-");
    fs.writeFileSync(path.join(withGenRoot, "Cargo.toml"), '[workspace]\nmembers = ["gen", "crates/app"]\n', "utf8");
    const emittedMember = emitRustOwner({
      root: withGenRoot,
      ownerDir: withGenRoot,
      namespace: "ws-member",
      owner,
      specs,
      models,
      needed: ["num", "order"],
    });
    expect(emittedMember.files.find((f) => f.path === "Cargo.toml")!.content).not.toContain("[workspace]");

    const lockPath = path.join(root, "Cargo.lock");
    expect(fs.existsSync(lockPath)).toBe(true);
    const savedLock = fs.readFileSync(lockPath, "utf8");
    const tcFrozenOk = await rustTarget.typecheck({
      root,
      ownerDir: root,
      dirPrefix: "",
      owner,
      memory: makeMemory(root),
      frozen: true,
    });
    expect(tcFrozenOk?.ok, tcFrozenOk?.detail).toBe(true);

    fs.writeFileSync(lockPath, 'version = 4\n', "utf8");
    const tcFrozenDrift = await rustTarget.typecheck({
      root,
      ownerDir: root,
      dirPrefix: "",
      owner,
      memory: makeMemory(root),
      frozen: true,
    });
    expect(tcFrozenDrift?.ok).toBe(false);
    fs.writeFileSync(lockPath, savedLock, "utf8");

    const mockBinDir = makeTempDir("vs-rust-audit-bin-");
    const origPath = process.env.PATH ?? "";
    const fakeAudit = path.join(mockBinDir, "cargo-audit");
    const fakeDeny = path.join(mockBinDir, "cargo-deny");
    try {
      process.env.PATH = `${mockBinDir}${path.delimiter}${origPath}`;

      fs.writeFileSync(
        fakeAudit,
        '#!/bin/sh\nif [ "$2" = "--version" ]; then echo "cargo-audit 0.22.0-mock"; exit 0; fi\necho "Crate: demo\\nID: RUSTSEC-2026-0001\\nerror: 1 vulnerability found!" >&2\nexit 1\n',
        { mode: 0o755 },
      );
      const tcAuditFail = await rustTarget.typecheck({
        root,
        ownerDir: root,
        dirPrefix: "",
        owner,
        memory: makeMemory(root),
      });
      expect(tcAuditFail?.ok).toBe(false);
      expect(tcAuditFail?.summary).toContain("cargo audit");
      expect(tcAuditFail?.detail).toContain("RUSTSEC-2026-0001");

      const skipAuditOwner = makeRustOwnerConfig({
        faces: owner.faces,
        stages: { ...owner.stages, audit: "skip" },
      });
      const tcAuditSkip = await rustTarget.typecheck({
        root,
        ownerDir: root,
        dirPrefix: "",
        owner: skipAuditOwner,
        memory: makeMemory(root),
      });
      expect(tcAuditSkip?.ok, tcAuditSkip?.detail).toBe(true);

      fs.writeFileSync(
        fakeAudit,
        '#!/bin/sh\nif [ "$2" = "--version" ]; then echo "cargo-audit 0.22.1-mock"; exit 0; fi\necho "error: couldn\'t fetch advisory database: network unreachable" >&2\nexit 1\n',
        { mode: 0o755 },
      );
      const tcAuditOffline = await rustTarget.typecheck({
        root,
        ownerDir: root,
        dirPrefix: "",
        owner,
        memory: makeMemory(root),
      });
      expect(tcAuditOffline?.ok, tcAuditOffline?.detail).toBe(true);

      const requiredAuditOwner = makeRustOwnerConfig({
        faces: owner.faces,
        stages: { ...owner.stages, verify: "audit" },
      });
      const verifyAuditOffline = await rustTarget.verify!({
        root,
        ownerDir: root,
        dirPrefix: "",
        owner: requiredAuditOwner,
        specs,
        models,
        memory: makeMemory(root),
      });
      expect(verifyAuditOffline?.ok).toBe(false);
      expect(verifyAuditOffline?.summary).toContain("cargo audit");

      fs.writeFileSync(path.join(root, "deny.toml"), "[advisories]\n", "utf8");
      fs.writeFileSync(
        fakeDeny,
        '#!/bin/sh\nif [ "$2" = "--version" ]; then echo "cargo-deny 0.16.0-mock"; exit 0; fi\necho "error[vulnerability]: RUSTSEC-2026-0002\\nadvisories FAILED" >&2\nexit 1\n',
        { mode: 0o755 },
      );
      const tcDenyFail = await rustTarget.typecheck({
        root,
        ownerDir: root,
        dirPrefix: "",
        owner,
        memory: makeMemory(root),
      });
      expect(tcDenyFail?.ok).toBe(false);
      expect(tcDenyFail?.summary).toContain("cargo deny");
      expect(tcDenyFail?.detail).toContain("RUSTSEC-2026-0002");
    } finally {
      process.env.PATH = origPath;
    }
  }, 90_000);

  it("fails loudly when rustfmt or required deny/audit is missing, verifies Verus workspaces, and runs nextest + doctests + nightly + maxWorkers", async () => {
    const root = createMinimalWorkspace(
      "vs-rust-tools-",
      "ws-tools",
      "#![forbid(unsafe_code)]\n\n/// ```\n/// assert_eq!(ws_tools::val(), 7);\n/// ```\npub fn val() -> i32 {\n    7\n}\n",
    );
    fs.writeFileSync(path.join(root, "Cargo.lock"), "version = 4\n", "utf8");

    const owner = makeRustOwnerConfig({
      faces: { effect: false, store: false, react: false, uniffi: false, hypothesis: false, proptest: false },
    });

    const mockBinDir = makeTempDir("vs-rust-mock-bin-");
    const mockHome = makeTempDir("vs-rust-mock-home-");
    const logFile = path.join(mockBinDir, "invocations.log");
    const origPath = process.env.PATH ?? "";
    const origHome = process.env.HOME;
    const origCargoHome = process.env.CARGO_HOME;
    const origRustupHome = process.env.RUSTUP_HOME;
    const realHome = origHome || os.homedir();
    const realCargo = execFileSync("which", ["cargo"], { encoding: "utf8" }).trim();
    const realRustc = execFileSync("which", ["rustc"], { encoding: "utf8" }).trim();

    try {
      process.env.CARGO_HOME = origCargoHome || path.join(realHome, ".cargo");
      process.env.RUSTUP_HOME = origRustupHome || path.join(realHome, ".rustup");
      process.env.HOME = mockHome;

      fs.symlinkSync(realCargo, path.join(mockBinDir, "cargo"));
      fs.symlinkSync(realRustc, path.join(mockBinDir, "rustc"));
      process.env.PATH = `${mockBinDir}${path.delimiter}/usr/bin${path.delimiter}/bin`;

      const missingFmt = await rustTarget.typecheck({
        root,
        ownerDir: root,
        dirPrefix: "",
        owner,
        memory: makeMemory(root),
      });
      expect(missingFmt?.ok).toBe(false);
      expect(missingFmt?.summary).toContain("rustfmt is not installed");

      fs.writeFileSync(path.join(root, "deny.toml"), "[advisories]\n", "utf8");
      const missingDeny = await rustTarget.typecheck({
        root,
        ownerDir: root,
        dirPrefix: "",
        owner: makeRustOwnerConfig({
          faces: owner.faces,
          stages: { ...owner.stages, format: "skip" },
        }),
        memory: makeMemory(root),
      });
      expect(missingDeny?.ok).toBe(false);
      expect(missingDeny?.summary).toContain("cargo-deny is required");
      fs.rmSync(path.join(root, "deny.toml"));

      const missingRequiredAudit = await rustTarget.verify!({
        root,
        ownerDir: root,
        dirPrefix: "",
        owner: makeRustOwnerConfig({
          faces: owner.faces,
          stages: { ...owner.stages, verify: "audit" },
        }),
        specs: [],
        models: new Map(),
        memory: makeMemory(root),
      });
      expect(missingRequiredAudit?.ok).toBe(false);
      expect(missingRequiredAudit?.summary).toContain("cargo-audit or cargo-deny is required");

      const fakeVerus = path.join(mockBinDir, "verus");
      fs.writeFileSync(
        fakeVerus,
        `#!/bin/sh\nif [ "$1" = "--version" ]; then echo "verus 0.1.0-mock"; exit 0; fi\necho "verus:$*" >> "${logFile}"\nexit 0\n`,
        { mode: 0o755 },
      );
      const verusRes = await rustTarget.verify!({
        root,
        ownerDir: root,
        dirPrefix: "",
        owner: makeRustOwnerConfig({
          faces: owner.faces,
          stages: { ...owner.stages, verify: "verus" },
        }),
        specs: [],
        models: new Map(),
        memory: makeMemory(root),
      });
      expect(verusRes?.ok, verusRes?.detail).toBe(true);
      expect(fs.readFileSync(logFile, "utf8")).toContain(path.join("crates", "app", "src", "lib.rs"));

      fs.rmSync(path.join(mockBinDir, "cargo"));
      fs.writeFileSync(
        path.join(mockBinDir, "cargo"),
        `#!/bin/sh\nif [ "$1" = "--version" ]; then echo "cargo 1.88.0-mock"; exit 0; fi\nif [ "$1" = "nextest" ] && [ "$2" = "--version" ]; then echo "cargo-nextest 0.9.0-mock"; exit 0; fi\necho "cargo:$*|PROPTEST_CASES=$PROPTEST_CASES|VIBESTACK_NIGHTLY=$VIBESTACK_NIGHTLY" >> "${logFile}"\nexit 0\n`,
        { mode: 0o755 },
      );
      fs.writeFileSync(
        path.join(mockBinDir, "cargo-nextest"),
        "#!/bin/sh\necho 'cargo-nextest 0.9.0-mock'\n",
        { mode: 0o755 },
      );
      const nextestRes = await rustTarget.runTests!({
        root,
        ownerDir: root,
        dirPrefix: "",
        owner,
        specs: [],
        mode: "nightly",
        fresh: true,
        maxWorkers: 2,
        memory: makeMemory(root),
      });
      expect(nextestRes?.ok, nextestRes?.detail).toBe(true);
      expect(nextestRes?.summary).toContain("nextest + doctests");
      const logged = fs.readFileSync(logFile, "utf8");
      expect(logged).toContain("cargo:nextest run --no-tests=warn --workspace --build-jobs 2 --test-threads 2|PROPTEST_CASES=512|VIBESTACK_NIGHTLY=1");
      expect(logged).toContain("cargo:test --workspace --doc -j 2 -- --test-threads=2|PROPTEST_CASES=512|VIBESTACK_NIGHTLY=1");
    } finally {
      process.env.PATH = origPath;
      if (origHome === undefined) delete process.env.HOME;
      else process.env.HOME = origHome;
      if (origCargoHome === undefined) delete process.env.CARGO_HOME;
      else process.env.CARGO_HOME = origCargoHome;
      if (origRustupHome === undefined) delete process.env.RUSTUP_HOME;
      else process.env.RUSTUP_HOME = origRustupHome;
    }
  }, 60_000);

  it.concurrent("generates laws proptests, step_inv_with_context checks, non-str Secret tests, public strategies, Kani harnesses, and working EmulateClient", async () => {
    const LAWS_AND_CONTEXT_SPECS: Record<string, string> = {
      "spec/mathlib.md": `# Math Library

## Rules

### Pure math laws and integer secret

\`\`\`quint
type SecretPin = int

pure def addOne(x: int): int = x + 1
pure def lawAddCommutative(a: int, b: int): bool = a + b == b + a
pure def lawZeroIdentity(a: int): bool = a + 0 == a
\`\`\`
`,
      "spec/ledger.md": `# Ledger

## Rules

### Ledger state machine with contextual step invariant and law

\`\`\`quint
type Effect =
  | CreditLog({ delta: int })
  | Noop
type State = { balance: int }
type StepOut = { state: State, out: List[Effect] }

pure val initial: State = { balance: 0 }
pure def alwaysNonNeg(s: State): bool = s.balance >= 0
pure def canDeposit(s: State, amount: int): bool = amount > 0 and amount <= 500
pure def deposit(s: State, amount: int): StepOut =
  { state: { balance: s.balance + amount }, out: List(CreditLog({ delta: amount })) }
pure def stepAudit(before: State, via: str, after: State, out: List[Effect]): bool =
  if (via == "deposit") after.balance > before.balance and out.length() == 1
  else after.balance == before.balance
pure def lawBalanceHelper(x: int): bool = x * 1 == x
\`\`\`
`,
    };

    const root = makeTempDir("vs-rust-parity-full-");
    fs.mkdirSync(path.join(root, "emulators"), { recursive: true });
    fs.writeFileSync(
      path.join(root, "emulators", "manifest.json"),
      JSON.stringify({
        entries: [{ service: "stripe", kind: "http", baseUrlEnv: "STRIPE_URL" }],
      }),
      "utf8",
    );
    const specs = readSpecs(root, LAWS_AND_CONTEXT_SPECS);
    const models = await compileSpecs(specs);
    const owner = makeRustOwnerConfig();
    const emitted = emitRustOwner({
      root,
      ownerDir: root,
      namespace: "parity-full",
      owner,
      specs,
      models,
      needed: ["mathlib", "ledger"],
    });

    const cargoToml = emitted.files.find((f) => f.path === "Cargo.toml")!.content;
    expect(cargoToml).toContain(`proptest = { version = "1", optional = true }`);
    expect(cargoToml).toContain(`proptest = ["std", "json", "dep:proptest"]`);
    expect(cargoToml).toContain(`unexpected_cfgs = { level = "warn", check-cfg = ['cfg(kani)'] }`);

    const ledgerRs = emitted.files.find((f) => f.path === "src/ledger.rs")!.content;
    expect(ledgerRs).toContain("pub const fn event_type(&self) -> &'static str");
    expect(ledgerRs).toContain("#[cfg(kani)]");
    expect(ledgerRs).toContain("mod kani_proofs");
    expect(ledgerRs).toContain("fn proof_initial_satisfies_inv()");
    expect(ledgerRs).toContain("fn proof_deposit_preserves_inv()");
    expect(ledgerRs).toContain("step_inv_with_context");
    expect(ledgerRs).toContain("fn proof_law_balance_helper()");

    const mathRs = emitted.files.find((f) => f.path === "src/mathlib.rs")!.content;
    expect(mathRs).toContain("fn proof_law_add_commutative()");

    const propsRs = emitted.files.find((f) => f.path === "tests/properties.rs")!.content;
    expect(propsRs).toContain("prop_mathlib_law_add_commutative");
    expect(propsRs).toContain("prop_mathlib_secret_secret_pin_redacted");
    expect(propsRs).toContain("prop_ledger_law_balance_helper");
    expect(propsRs).toContain("step_inv_with_context");

    const replayRs = emitted.files.find((f) => f.path === "tests/replay.rs")!.content;
    expect(replayRs).toContain("step_inv_with_context");

    const strategiesRs = emitted.files.find((f) => f.path === "src/ledger_strategies.rs")!.content;
    expect(strategiesRs).toContain("pub fn arb_state()");
    expect(strategiesRs).toContain("pub fn arb_event()");

    const genDir = writeEmittedCrate(root, emitted.files);
    const manifest = path.join(genDir, "Cargo.toml");

    const emulateTest = `
use parity_full_gen::_emulate::{EmulateClient, EmulateError, NAMESPACE_HEADER};
use std::io::{Read, Write};
use std::net::TcpListener;
use std::thread;

#[test]
fn emulate_client_roundtrips_control_endpoints() -> Result<(), String> {
    let listener = TcpListener::bind("127.0.0.1:0").map_err(|e| e.to_string())?;
    let addr = listener.local_addr().map_err(|e| e.to_string())?;
    let server = thread::spawn(move || {
        for _ in 0..4 {
            let Ok((mut stream, _)) = listener.accept() else { break };
            let mut buf = [0u8; 4096];
            let n = stream.read(&mut buf).unwrap_or(0);
            let req = String::from_utf8_lossy(&buf[..n]);
            assert!(req.contains("x-vibestack-namespace: ns-test"));
            if req.starts_with("POST /__control/fault ") {
                let mut raw = b"HTTP/1.1 200 OK\\r\\nTransfer-Encoding: chunked\\r\\n\\r\\n".to_vec();
                let mut part1 = b"{\\"emoji\\":\\"".to_vec();
                part1.extend_from_slice(&[0xF0, 0x9F]);
                let mut part2 = vec![0x9A, 0x80];
                part2.extend_from_slice(b"\\"}");
                raw.extend_from_slice(format!("{:x}\\r\\n", part1.len()).as_bytes());
                raw.extend_from_slice(&part1);
                raw.extend_from_slice(b"\\r\\n");
                raw.extend_from_slice(format!("{:x}\\r\\n", part2.len()).as_bytes());
                raw.extend_from_slice(&part2);
                raw.extend_from_slice(b"\\r\\n0\\r\\n\\r\\n");
                let _ = stream.write_all(&raw);
                let _ = stream.flush();
                continue;
            }
            let resp = if req.starts_with("POST /__control/reset ") {
                "HTTP/1.1 200 OK\\r\\nContent-Type: application/json\\r\\nContent-Length: 11\\r\\n\\r\\n{\\"ok\\":true}"
            } else if req.starts_with("GET /__control/requests ") {
                "HTTP/1.1 200 OK\\r\\nContent-Type: application/json\\r\\nContent-Length: 15\\r\\n\\r\\n{\\"requests\\":[]}"
            } else {
                "HTTP/1.1 500 Internal Server Error\\r\\nContent-Length: 4\\r\\n\\r\\nfail"
            };
            let _ = stream.write_all(resp.as_bytes());
            let _ = stream.flush();
        }
    });

    let client = EmulateClient::with_namespace(format!("http://{}/", addr), "ns-test");
    assert_eq!(client.headers().get(NAMESPACE_HEADER).map(String::as_str), Some("ns-test"));
    let reset_res = client.reset().map_err(|e| e.to_string())?;
    assert_eq!(reset_res, Some(serde_json::json!({"ok": true})));
    let fault_res = client.inject_fault(&serde_json::json!({"status": 503})).map_err(|e| e.to_string())?;
    assert_eq!(fault_res, Some(serde_json::json!({"emoji": "\\u{1F680}"})));
    let reqs_res = client.recorded_requests().map_err(|e| e.to_string())?;
    assert_eq!(reqs_res, Some(serde_json::json!({"requests": []})));
    let err_client = EmulateClient::with_namespace(format!("http://{}", addr), "ns-test");
    let _ = err_client.recorded_requests();
    let bad_url = EmulateClient::new("ftp://localhost:8080").reset();
    assert!(matches!(bad_url, Err(EmulateError::InvalidUrl(_))));
    let crlf_url = EmulateClient::new("http://127.0.0.1:8080/a\\r\\nX-Bad: 1").reset();
    assert!(matches!(crlf_url, Err(EmulateError::InvalidUrl(_))));
    let query_url = EmulateClient::new("http://127.0.0.1:8080?x=1").reset();
    assert!(matches!(query_url, Err(EmulateError::InvalidUrl(_))));
    let at_url = EmulateClient::new("http://user@127.0.0.1:8080").reset();
    assert!(matches!(at_url, Err(EmulateError::InvalidUrl(_))));
    let crlf_ns = EmulateClient::with_namespace(format!("http://{}", addr), "ns\\r\\nX-Injected: 1").reset();
    assert!(matches!(crlf_ns, Err(EmulateError::Protocol(_))));
    server.join().map_err(|_| String::from("server thread panicked"))?;
    Ok(())
}
`;
    fs.writeFileSync(path.join(genDir, "tests", "emulate_client.rs"), emulateTest, "utf8");

    const replayTraces: Step[][] = [[
      { state: { balance: 0 } },
      {
        event: { type: "deposit", amount: 25 } as unknown as Step["event"],
        state: { balance: 25 },
        out: [{ tag: "CreditLog", delta: 25 }],
      },
    ]];
    const ledgerSpec = specs.find((s) => s.name === "ledger")!;
    const replayOk = await rustTarget.replay!({
      root,
      ownerDir: root,
      owner,
      spec: ledgerSpec,
      model: models.get("ledger")!,
      traces: replayTraces,
      wireRoundtrip: true,
      memory: makeMemory(root),
    });
    expect(replayOk.ok, replayOk.detail).toBe(true);

    await runCargoCmd(["test", "--manifest-path", manifest, "--test", "properties", "--test", "emulate_client"], root);
    await runCargoCmd(["check", "--manifest-path", manifest, "--no-default-features"], root);
    await runCargoCmd(["clippy", "--manifest-path", manifest, "--all-targets", "--features", "proptest", "--", "-D", "warnings"], root);
  }, 150_000);

  it("runs vibestack check end-to-end on an opaque Rust spec with via/out step rules, glob workspace members, replay, and proptest", () => {
    const root = makeTempDir("vs-rust-e2e-opaque-step-");
    fs.mkdirSync(path.join(root, "spec"), { recursive: true });
    fs.mkdirSync(path.join(root, "crates", "app", "src"), { recursive: true });
    fs.mkdirSync(path.join(root, "crates", "app", "tests"), { recursive: true });

    fs.writeFileSync(
      path.join(root, "vibestack.json"),
      JSON.stringify({
        defaults: {
          lang: "rust",
          faces: { proptest: true },
        },
        stages: {
          audit: "skip",
          verify: "none",
          explore: "skip",
        },
      }, null, 2),
      "utf8",
    );

    fs.writeFileSync(
      path.join(root, "spec", "index.md"),
      "# Pricer App\n\n- [Pricer](./pricer.md)\n",
      "utf8",
    );

    const pricerFile = "pricer.md";
    const pricerStory = "Story: Quote and charge orders";
    const pricerCitation = `// spec/${pricerFile}, "${pricerStory}"`;
    fs.writeFileSync(
      path.join(root, "spec", pricerFile),
      `# Pricer

## ${pricerStory}

> As a user, I want to charge orders using an external fee schedule and record an audit event.

### Pricer rules with opaque fee and contextual step invariant

\`\`\`quint
type U64 = int

const fee: (int) => U64

type Audit =
  | Charged({ amount: int, total: U64 })

type Pricer = { total: U64 }
type StepOut = { state: Pricer, out: List[Audit] }

pure val initial: Pricer = { total: 0 }
pure val amountValues = Set(0, 10, 20)
pure val feeValues = Set(0, 1, 2)

pure def alwaysNonNeg(s: Pricer): bool = s.total >= 0

pure def canCharge(s: Pricer, amount: int): bool =
  amount > 0 and amount <= 100 and fee(amount) >= 0

pure def charge(s: Pricer, amount: int): StepOut =
  val nextTotal = s.total + amount + fee(amount)
  { state: { total: nextTotal }, out: List(Charged({ amount: amount, total: nextTotal })) }

pure def stepChargeAudit(before: Pricer, via: str, after: Pricer, out: List[Audit]): bool =
  if (via == "charge") after.total > before.total and out.length() == 1
  else after.total == before.total

pure def sometimesCharged(s: Pricer): bool = s.total > 0
\`\`\`

### Arithmetic identity law

\`\`\`quint
pure def lawIdentity(a: int): bool = a + 0 == a
\`\`\`
`,
      "utf8",
    );

    fs.writeFileSync(
      path.join(root, "Cargo.toml"),
      [
        "[workspace]",
        'members = ["gen", "crates/*"]',
        'resolver = "2"',
        "",
        "[workspace.lints.rust]",
        'unsafe_code = "forbid"',
        "",
        "[workspace.lints.clippy]",
        'unwrap_used = "deny"',
        'expect_used = "deny"',
        'panic = "deny"',
        'todo = "deny"',
        'unimplemented = "deny"',
        'dbg_macro = "deny"',
        'exit = "deny"',
        'mem_forget = "deny"',
        'await_holding_lock = "deny"',
        'undocumented_unsafe_blocks = "deny"',
        "",
      ].join("\n"),
      "utf8",
    );

    fs.writeFileSync(
      path.join(root, "crates", "app", "Cargo.toml"),
      [
        "[package]",
        'name = "pricer-app"',
        'version = "0.1.0"',
        'edition = "2024"',
        "",
        "[lints]",
        "workspace = true",
        "",
      ].join("\n"),
      "utf8",
    );

    fs.writeFileSync(
      path.join(root, "crates", "app", "src", "lib.rs"),
      [
        "#![forbid(unsafe_code)]",
        pricerCitation,
        "",
        "pub fn flat_fee(amount: i64) -> i64 {",
        "    if amount > 0 { 2 } else { 0 }",
        "}",
        "",
      ].join("\n"),
      "utf8",
    );

    fs.writeFileSync(
      path.join(root, "crates", "app", "tests", "pricer.rs"),
      [
        pricerCitation,
        "",
        "use pricer_app::flat_fee;",
        "",
        "#[test]",
        "fn flat_fee_is_non_negative() {",
        "    assert_eq!(flat_fee(10), 2);",
        "    assert_eq!(flat_fee(0), 0);",
        "}",
        "",
      ].join("\n"),
      "utf8",
    );

    const specCli = path.resolve(import.meta.dirname, "../../spec.ts");
    const runSpecCli = (args: string[]): string => {
      const res = spawnSync(process.execPath, [specCli, ...args], {
        cwd: root,
        encoding: "utf8",
        env: { ...process.env, CARGO_TARGET_DIR: sharedCargoTargetDir },
      });
      const combined = `${res.stdout ?? ""}${res.stderr ?? ""}`;
      expect(res.status, `vibestack ${args.join(" ")} failed:\n${combined}`).toBe(0);
      return combined;
    };

    const firstOut = runSpecCli(["check", "--only", "model,always,sometimes,replay,types,tests"]);
    expect(firstOut).toContain("generated Rust agrees with Quint");
    expect(firstOut).toContain("Rust tests pass");

    const replayRs = fs.readFileSync(path.join(root, "gen", "tests", "replay.rs"), "utf8");
    expect(replayRs).toContain("step_inv_with_context");
    const propsRs = fs.readFileSync(path.join(root, "gen", "tests", "properties.rs"), "utf8");
    expect(propsRs).toContain("prop_pricer_event_wire_roundtrip");
    expect(propsRs).toContain("prop_pricer_law_identity");
    expect(propsRs).toContain("test_pricer_malformed_wire_rejected");

    const cacheDir = path.join(root, ".spec-cache");
    if (fs.existsSync(cacheDir)) {
      const cacheFiles = fs.readdirSync(cacheDir);
      const simReceipts = cacheFiles.filter((f) => f.startsWith("simulate-"));
      if (simReceipts.length > 0) {
        for (const f of cacheFiles) {
          if (!f.startsWith("simulate-")) fs.rmSync(path.join(cacheDir, f), { recursive: true, force: true });
        }
      }
    }

    const cachedOut = runSpecCli(["check", "--only", "replay"]);
    expect(cachedOut).toContain("generated Rust agrees with Quint");
  }, 240_000);
});
