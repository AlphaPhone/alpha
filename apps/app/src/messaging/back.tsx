import { Button } from "@repo/ui";
import { ChevronLeft } from "lucide-react";

/** The header's way back in Telegram and Slack, named `label`, drawn only while there is somewhere to go back to. */
export function backButton(onBack: (() => void) | undefined, label = "Back") {
  return onBack ? <Button variant="ghost" size="icon" aria-label={label} onClick={onBack}><ChevronLeft aria-hidden /></Button> : undefined;
}

/** Clear Ask Alpha and the bottom inset while resting in the launcher, collapsing under a keyboard or thin app shell. */
export const messagingComposerClearance =
  "pb-[calc(--spacing(2)+max(var(--alpha-dock-overlap,5.75rem),var(--alpha-safe-bottom,env(safe-area-inset-bottom,0px))))] in-data-[alpha-covered]:pb-2 in-data-[alpha-native-keyboard=true]:pb-2 in-data-[alpha-surface=app]:pb-2";
