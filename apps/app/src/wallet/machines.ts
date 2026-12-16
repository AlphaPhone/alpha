import type { RefObject } from "react";
import type { useMachine } from "../../gen/app__wallet.react.ts";
import type { useMachine as usePasses } from "../../gen/app__wallet__passes.react.ts";
import type { useMachine as useTransfer } from "../../gen/app__wallet__transfer.react.ts";
import { bindScreenControlVisit, reportScreenPress, seeScreen, walletSections } from "../assistant/screen-dom.ts";
import { suiteScreenDestination } from "../assistant/suite-web-screen.ts";

/** The wallet machine as a screen holds it, once it has a state. */
export type Ledger = ReturnType<typeof useMachine> & { state: NonNullable<ReturnType<typeof useMachine>["state"]> };

/** The transfer machine as a screen holds it, once it has a state. */
export type Transferring = ReturnType<typeof useTransfer> & { state: NonNullable<ReturnType<typeof useTransfer>["state"]> };

/** The passes machine as a screen holds it, once it has a state. */
export type Passing = ReturnType<typeof usePasses> & { state: NonNullable<ReturnType<typeof usePasses>["state"]> };

export function walletReturnToTab(
  tab: "CryptoTab" | "PassesTab",
  panel: HTMLElement | null,
  button: HTMLButtonElement,
  ready: boolean,
): ((anchor: Element) => boolean) | undefined {
  const sections = walletSections(button.ownerDocument);
  if (!ready || !panel?.contains(button) || sections === null || seeScreen(button.ownerDocument)?.root !== panel) return undefined;
  return (anchor: Element) => anchor === sections && !panel.isConnected && sections.getAttribute("data-state") === "open"
    && sections.querySelector(`[data-alpha-wallet-tab="${tab}"][aria-selected="true"]`) !== null;
}

export function bindWalletSheetClose(
  closeButtonRef: RefObject<HTMLButtonElement | null>,
  button: HTMLButtonElement | null,
  source: object,
  arrival: (button: HTMLButtonElement) => ((anchor: Element) => boolean) | undefined,
): (() => void) | undefined {
  if (button === null) return undefined;
  closeButtonRef.current = button;
  const retireVisit = bindScreenControlVisit(button, source);
  const retireDestination = suiteScreenDestination(button, () => arrival(button), source);
  return () => {
    retireDestination();
    retireVisit();
    if (closeButtonRef.current === button) closeButtonRef.current = null;
  };
}

export function reportWalletScreenPress(
  button: HTMLButtonElement | null,
  arrived: ((anchor: Element) => boolean) | undefined,
  sent: Promise<unknown> | undefined,
): void {
  if (button === null || arrived === undefined || sent === undefined) { void sent; return; }
  reportScreenPress(button, sent.then(() => () => {
    const latest = seeScreen(button.ownerDocument)?.root;
    return latest !== undefined && arrived(latest);
  }));
}

export function closeWalletSheet(
  canClose: boolean,
  closeButtonRef: RefObject<HTMLButtonElement | null>,
  arrival: (button: HTMLButtonElement) => ((anchor: Element) => boolean) | undefined,
  sendClose: () => Promise<unknown>,
): void {
  if (!canClose) return;
  const button = closeButtonRef.current;
  reportWalletScreenPress(button, button === null ? undefined : arrival(button), sendClose());
}
