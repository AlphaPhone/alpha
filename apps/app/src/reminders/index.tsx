// spec/app/reminders/index.md, "Back from an open list returns to the overview before leaving Reminders, and leaving the app resets the overview"; spec/app/reminders/editor.md, "Each choice opens from the form as a page of its own, Back returns to the form, and the repeat and alert pages need a date"
import { Effect } from "effect";
import * as RemindersMachine from "../../gen/app__reminders.effect.vibe";
import { area } from "../runtime/ui.tsx";
import { stepping } from "../shell/index.vibe";
import { backFromReminderEditor } from "./editor.vibe";
import { Reminders } from "./Reminders.tsx";

const back = Effect.gen(function* () {
  if (yield* backFromReminderEditor()) return true;
  const reminders = yield* RemindersMachine.Machine;
  const tried: ReadonlyArray<Effect.Effect<unknown, unknown>> = [
    reminders.send({ type: "closeItem" }),
    reminders.send({ type: "setSearchOpen", open: false }),
    reminders.send({ type: "showLists" }),
  ];
  for (const step of tried) {
    if (yield* Effect.match(step, { onFailure: () => false, onSuccess: () => true })) return true;
  }
  return false;
});

/** Reminders area entry point: its desk, editor, and due-time alert machines are resident. */
export default area(stepping("view:Reminders", RemindersMachine.Machine, RemindersMachine.canShowLists), Reminders, { back });
