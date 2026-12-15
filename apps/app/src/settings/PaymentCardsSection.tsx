// spec/app/settings/paymentCards.md, "Story: Manage saved payment cards from Password manager"
import { Banner, Button, ConfirmDialog, ListGroup, ListRow, Menu, MenuContent, MenuItem, MenuTrigger } from "@repo/ui";
import { ChevronRight, CreditCard, Ellipsis, Trash2 } from "lucide-react";
import { useMachine as usePaymentCards } from "../../gen/app__settings__paymentCards.react.ts";
import { useMachine as useFacts } from "../../gen/app__settings__facts.react.ts";
import type { SettingsRuntime } from "./Settings.tsx";

function cardDetail(brand: string, last4: string, expiryMonth: number, expiryYear: number): string {
  const mm = String(expiryMonth).padStart(2, "0");
  const prefix = brand.trim() ? `${brand.trim()} ` : "";
  return `${prefix}•••• ${last4} · Exp ${mm}/${expiryYear}`;
}

export function PaymentCardsSection({ runtime }: { runtime: SettingsRuntime }) {
  const { state, can, send } = usePaymentCards(runtime);
  const vault = useFacts(runtime, (facts) => facts?.vault).state;
  if (!state || !state.unlocked || !state.front || !vault?.front || vault.phase !== "VaultReady") return null;
  const { visit } = state;
  const add = { type: "openNewCard", visit } as const;
  const remove = state.remove;
  const removeTarget = remove.tag === "CardRemovalSelected"
    ? state.rows.find((row) => row.id === remove.id && row.revision === remove.revision)
    : undefined;
  const cancel = { type: "cancelRemoveCard", visit } as const;

  return (
    <>
      {state.notice === "CardFailed" ? <Banner variant="warn">Payment card update unconfirmed</Banner> : null}
      {state.notice === "CardSaved" ? <Banner variant="info">Payment card saved</Banner> : null}
      {state.notice === "CardRemoved" ? <Banner variant="info">Payment card deleted</Banner> : null}
      <div className="flex items-center justify-between gap-2 pt-2">
        <span className="text-sm font-medium text-muted-foreground">Payment cards</span>
        <Button disabled={!can(add)} data-story='spec/app/settings/paymentCards.md, "Story: Manage saved payment cards from Password manager"'
          data-quint="openNewCard" onClick={() => void send(add)}>Add card</Button>
      </div>
      <ListGroup aria-label="Payment cards">
        {state.loading ? <ListRow title="Loading payment cards…" />
          : state.rows.length > 0 ? state.rows.map(({ id, revision, label, brand, last4, expiryMonth, expiryYear }) => {
            const edit = { type: "openEditCard", visit, id, revision } as const;
            const review = { type: "reviewRemoveCard", visit, id, revision } as const;
            return (
              <div key={id} className="grid grid-cols-[minmax(0,1fr)_auto] items-center">
                <ListRow
                  title={label || `${brand || "Card"} •••• ${last4}`}
                  detail={cardDetail(brand, last4, expiryMonth, expiryYear)}
                  leading={<CreditCard />}
                  trailing={<ChevronRight />}
                  disabled={!can(edit)}
                  onClick={() => void send(edit)}
                />
                <Menu withheld>
                  <MenuTrigger asChild>
                    <Button size="icon" variant="ghost" aria-label={`Options for ${label || `card ending in ${last4}`}`}>
                      <Ellipsis aria-hidden />
                    </Button>
                  </MenuTrigger>
                  <MenuContent align="end">
                    <MenuItem disabled={!can(review)} onSelect={() => void send(review)}>
                      <Trash2 aria-hidden />Delete card
                    </MenuItem>
                  </MenuContent>
                </Menu>
              </div>
            );
          }) : <ListRow title="No saved payment cards" detail="Cards added here autofill on verified HTTPS sites and apps" />}
      </ListGroup>
      {removeTarget && (
        <ConfirmDialog
          open
          title={`Delete card “${removeTarget.label || `•••• ${removeTarget.last4}`}”?`}
          destructive withheld
          confirmLabel="Delete"
          onCancel={() => { if (can(cancel)) void send(cancel); }}
          onConfirm={() => {
            const confirm = { type: "confirmRemoveCard", visit, id: removeTarget.id, revision: removeTarget.revision } as const;
            if (can(confirm)) void send(confirm);
          }}
        />
      )}
    </>
  );
}
