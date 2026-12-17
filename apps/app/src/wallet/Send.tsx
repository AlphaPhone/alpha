// spec/app/wallet/transfer.md, "The send form opens when nothing else is under way, and closes without asking anything"; spec/app/wallet/transfer.md, "The owner asks for a transfer of an amount written exactly in the asset's own units, to a recipient, once"
import { Alert, Button, Input, ListGroup, ListRow, Sheet, SheetContent, WalletAmount } from "@repo/ui";
import { useRef, useState } from "react";
import { walletSectionsLayer, walletTransferDraftLayer } from "../assistant/screen-dom.ts";
import { bindWalletSheetClose, closeWalletSheet, type Ledger, type Transferring, walletReturnToTab } from "./machines.ts";
import { atomicOf, shownUnits } from "@elizaos/plugin-wallet-client";

/** Whether `amount` is more than nothing, written exactly in an asset of `decimals` places. */
const exact = (amount: string, decimals: number) => /[1-9]/.test(atomicOf(amount, decimals) ?? "");

/** The holding's own name among the wallet's holdings, kept whatever order the agent lists them in. */
const keyOf = (holding: { readonly family: string; readonly asset: string }) => `${holding.family} ${holding.asset}`;

/**
 * The send form: one of the holdings an account can send, a recipient and an amount in that asset's own units. What
 * is typed is the form's own until Review asks the agent for the transfer; the agent's review follows.
 * @model spec/app/wallet/transfer.md
 */
export function Send({ ledger, sending, offerClose }: { ledger: Ledger; sending: Transferring; offerClose: boolean }) {
  const { state, can, send } = sending;
  const sendable = ledger.state.held.filter((holding) => ledger.state.accounts.some((account) => account.family === holding.family && account.canSend));
  const [chosen, setChosen] = useState(() => (sendable[0] === undefined ? undefined : keyOf(sendable[0])));
  const [recipient, setRecipient] = useState("");
  const [amount, setAmount] = useState("");
  const sheetRef = useRef<HTMLDivElement>(null);
  const closeButtonRef = useRef<HTMLButtonElement>(null);
  const recipientInputRef = useRef<HTMLInputElement>(null);
  const amountInputRef = useRef<HTMLInputElement>(null);
  const draftRef = useRef({});
  const matched = chosen === undefined ? undefined : sendable.find((holding) => keyOf(holding) === chosen);
  const from = matched ?? sendable[0];
  if (from !== undefined && chosen !== keyOf(from)) setChosen(keyOf(from));
  const close = { type: "close" } as const;
  const ask = {
    type: "ask", family: from?.family ?? "Evm", asset: from?.asset ?? "native", recipient: recipient.trim(), amount: amount.trim(),
    exact: from !== undefined && exact(amount.trim(), from.decimals),
  } as const;
  const offered = offerClose && state.stage === "Writing" && state.said === "Quiet" && recipient === "" && amount === "" && can(close);
  const returnedToCrypto = (button: HTMLButtonElement) => walletReturnToTab(
    "CryptoTab",
    sheetRef.current,
    button,
    offered && can(close) && recipientInputRef.current?.value === "" && amountInputRef.current?.value === "",
  );
  const bindClose = (button: HTMLButtonElement | null) => bindWalletSheetClose(closeButtonRef, button, from ?? draftRef.current, returnedToCrypto);
  return (
    <Sheet open onOpenChange={(open) => { if (!open) closeWalletSheet(can(close), closeButtonRef, returnedToCrypto, () => send(close)); }}>
      <SheetContent
        ref={sheetRef} title="Send" closeLabel="Close transfer draft" withAskAlpha={offered}
        data-alpha-suite-layer={offered ? walletTransferDraftLayer : undefined}
        closeButtonProps={offered ? { ref: bindClose, "data-alpha-suite-control": walletSectionsLayer, "data-screen-press-receipt": "", "data-consequence": "none" } : undefined}
        actions={<Button data-screen-withheld="" loading={state.stage === "Asking"} disabled={state.stage !== "Asking" && !can(ask)} onClick={() => void send(ask)}>Review</Button>}
      >
        <div className="flex flex-col gap-3 pb-2" data-screen-withheld="">
          {state.said === "TurnedDown" && <Alert variant="warn">{state.why === "" ? "Request declined" : state.why}</Alert>}
          <ListGroup surface="plain" aria-label="Send from">
            {sendable.map((holding) => {
              const held = shownUnits(holding.units, holding.decimals);
              const network = ledger.state.accounts.find((account) => account.family === holding.family)?.network ?? "";
              return (
                <ListRow
                  key={keyOf(holding)}
                  selected={holding === from}
                  aria-label={`Send from ${held} ${holding.symbol} on ${network}`}
                  title={<WalletAmount amount={held} symbol={holding.symbol} />}
                  detail={network}
                  onClick={() => setChosen(keyOf(holding))}
                />
              );
            })}
          </ListGroup>
          <Input ref={recipientInputRef} aria-label="Recipient" placeholder="To" autoCapitalize="none" autoCorrect="off" spellCheck={false} value={recipient} onChange={(event) => setRecipient(event.target.value)} />
          <Input
            ref={amountInputRef}
            aria-label="Amount"
            placeholder={from === undefined ? "Amount" : from.symbol}
            inputMode="decimal"
            invalid={amount.trim() !== "" && !ask.exact}
            value={amount}
            onChange={(event) => setAmount(event.target.value)}
          />
        </div>
      </SheetContent>
    </Sheet>
  );
}
