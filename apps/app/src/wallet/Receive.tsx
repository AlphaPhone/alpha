// spec/app/wallet/index.md, "Receive opens over a wallet that serves and has an account, and closes when it no longer does"; spec/app/wallet/index.md, "Copy puts one of the wallet's own addresses on the clipboard, one copy at a time, and says whether it was copied"
import { Alert, Sheet, SheetContent, WalletAddress, WalletQr } from "@repo/ui";
import { useRef, useState } from "react";
import { bindScreenControlVisit, reportScreenPress, seeScreen, walletReceiveLayer, walletSections, walletSectionsLayer } from "../assistant/screen-dom.ts";
import { thinScreenDestination } from "../assistant/thin-web-screen.ts";
import type { Ledger } from "./machines.ts";

/**
 * Each account's address to be paid at: as a code another phone scans and as text, with the control that copies it.
 * Which address was last copied is the sheet's own; whether the clipboard took it is the wallet's.
 * @model spec/app/wallet/index.md
 */
export function Receive({ ledger, offered }: { ledger: Ledger; offered: boolean }) {
  const { state, can, send } = ledger;
  const [asked, setAsked] = useState("");
  const sheet = useRef<HTMLDivElement>(null);
  const closeButton = useRef<HTMLButtonElement>(null);
  const close = { type: "closeReceive" } as const;
  const returnedToCrypto = (button: HTMLButtonElement) => {
    const panel = sheet.current;
    const sections = walletSections(button.ownerDocument);
    if (!offered || !can(close) || !panel?.contains(button) || sections === null
      || seeScreen(button.ownerDocument)?.root !== panel) return undefined;
    return (anchor: Element) => anchor === sections && !panel.isConnected && sections.getAttribute("data-state") === "open"
      && sections.querySelector('[data-alpha-wallet-tab="CryptoTab"][aria-selected="true"]') !== null;
  };
  const bindClose = (button: HTMLButtonElement | null) => {
    if (button === null) return;
    closeButton.current = button;
    const retireVisit = bindScreenControlVisit(button, state.accounts);
    const retireDestination = thinScreenDestination(button, () => returnedToCrypto(button), state.accounts);
    return () => {
      retireDestination();
      retireVisit();
      if (closeButton.current === button) closeButton.current = null;
    };
  };
  const closeReceive = () => {
    if (!can(close)) return;
    const button = closeButton.current;
    const returned = button === null ? undefined : returnedToCrypto(button);
    const closed = send(close);
    if (button === null || returned === undefined) { void closed; return; }
    reportScreenPress(button, closed.then(() => () => {
      const latest = seeScreen(button.ownerDocument)?.root;
      return latest !== undefined && returned(latest);
    }));
  };
  return (
    <Sheet open onOpenChange={(open) => { if (!open) closeReceive(); }}>
      <SheetContent ref={sheet} title="Receive" closeLabel="Close receive" withAskAlpha={offered}
        data-alpha-thin-layer={offered ? walletReceiveLayer : undefined}
        closeButtonProps={offered ? { ref: bindClose, "data-alpha-thin-control": walletSectionsLayer, "data-screen-press-receipt": "" } : undefined}>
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
