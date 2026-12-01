import { Layer } from "effect";
import { area, type Resident, type Shown } from "../runtime/ui.tsx";
import { telegramBack } from "./desk.vibe";
import { TelegramScreen } from "./Telegram.tsx";

function TelegramView({ runtime, alpha }: Shown<Resident>) {
  return <TelegramScreen runtime={runtime} onBack={() => { void alpha.back(); }} />;
}

/** Telegram at `view:Telegram`: the owner's account as the agent holds it, over the Telegram desk Alpha keeps from launch. */
export default area(Layer.empty, TelegramView, { back: telegramBack });
