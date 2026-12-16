// spec/app/wallet/index.md, "Receive opens over a wallet that serves and has an account, and closes when it no longer does"; spec/app/wallet/index.md, "Copy puts one of the wallet's own addresses on the clipboard, one copy at a time, and says whether it was copied"
import { Alert, Sheet, SheetContent, WalletAddress, WalletQr } from "@repo/ui";
import { useRef, useState } from "react";
import { walletReceiveLayer, walletSectionsLayer } from "../assistant/screen-dom.ts";
import { bindWalletSheetClose, closeWalletSheet, type Ledger, walletReturnToTab } from "./machines.ts";

/**
 * Each account's address to be paid at: as a code another phone scans and as text, with the control that copies it.
 * Which address was last copied is the sheet's own; whether the clipboard took it is the wallet's.
 * @model spec/app/wallet/index.md
 */
export function Receive({ ledger, offered }: { ledger: Ledger; offered: boolean }) {
  const { state, can, send } = ledger;
  const [asked, setAsked] = useState("");
  const sheetRef = useRef<HTMLDivElement>(null);
  const closeButtonRef = useRef<HTMLButtonElement>(null);
  const close = { type: "closeReceive" } as const;
  const returnedToCrypto = (button: HTMLButtonElement) => walletReturnToTab("CryptoTab", sheetRef.current, button, offered && can(close));
  const bindClose = (button: HTMLButtonElement | null) => bindWalletSheetClose(closeButtonRef, button, state.accounts, returnedToCrypto);
  return (
    <Sheet open onOpenChange={(open) => { if (!open) closeWalletSheet(can(close), closeButtonRef, returnedToCrypto, () => send(close)); }}>
      <SheetContent ref={sheetRef} title="Receive" closeLabel="Close receive" withAskAlpha={offered}
        data-alpha-suite-layer={offered ? walletReceiveLayer : undefined}
        closeButtonProps={offered ? { ref: bindClose, "data-alpha-suite-control": walletSectionsLayer, "data-screen-press-receipt": "" } : undefined}>
        <div className="flex flex-col gap-6 pb-2" data-screen-withheld="">
          {state.copy.status === "Failed" && <Alert variant="warn">Copy failed</Alert>}
          {state.accounts.map((account) => {
            const copy = { type: "copyAddress", address: account.address } as const;
            const name = account.network === "" ? account.symbol : account.network;
            return (
              <section key={account.family} aria-label={name} className="flex flex-col items-center gap-3">
                <p className="self-start text-sm text-muted-foreground">{name}</p>
                <WalletQr value={account.address} label={`${name} address as a QR code`} />
                <WalletAddress
                  className="self-stretch"
                  address={account.address}
                  name={name}
                  copied={asked === account.address && state.copy.status === "Loaded"}
                  onCopy={can(copy) ? () => { setAsked(account.address); void send(copy); } : undefined}
                />
              </section>
            );
          })}
        </div>
      </SheetContent>
    </Sheet>
  );
}
