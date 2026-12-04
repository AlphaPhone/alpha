// spec/app/wallet/transfer.md, "The send form opens when nothing else is under way, and closes without asking anything"; spec/app/wallet/index.md, "Receive opens over a wallet that serves and has an account, and closes when it no longer does"; spec/app/wallet/passes.md, "Opening a pass selects it, closes the add sheet, and boosts brightness when the pass has a barcode"
import { Effect } from "effect";
import * as Ledger from "../../gen/app__wallet.effect.vibe";
import * as Passes from "../../gen/app__wallet__passes.effect.vibe";
import * as Sending from "../../gen/app__wallet__transfer.effect.vibe";
import { area } from "../runtime/ui.tsx";
import { together } from "../runtime/index.vibe";
import { Wallet } from "./Wallet.tsx";
import { passes } from "./passes.vibe";
import { transfer } from "./transfer.vibe";
import { wallet } from "./wallet.vibe";

/** Back inside Wallet: open pass sheet or add form closes first, then transfer form/review, then open receive address. */
const back = Effect.gen(function* () {
  const deck = yield* Passes.Machine;
  const sending = yield* Sending.Machine;
  const ledger = yield* Ledger.Machine;
  const tried: ReadonlyArray<Effect.Effect<unknown, unknown>> = [
    deck.send({ type: "closeDetail" }),
    deck.send({ type: "closeAdd" }),
    sending.send({ type: "close" }),
    ledger.send({ type: "closeReceive" }),
  ];
  for (const step of tried) if (yield* Effect.match(step, { onFailure: () => false, onSuccess: () => true })) return true;
  return false;
});

/** Wallet, at its view (areas.ts): crypto wallet, transfer under way, and local passes & cards deck. */
export default area(together(wallet, transfer, passes), Wallet, { back });
