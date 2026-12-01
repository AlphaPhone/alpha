import { Button } from "@repo/ui";
import { ArrowLeft } from "lucide-react";

/** The header's way back in Telegram and Slack, named `label`, drawn only while there is somewhere to go back to. */
export function backButton(onBack: (() => void) | undefined, label = "Back") {
  return onBack ? <Button variant="ghost" size="icon" aria-label={label} onClick={onBack}><ArrowLeft /></Button> : undefined;
}
