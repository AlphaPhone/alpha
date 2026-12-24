// spec/app/settings/index.md, "Back shows the parent and forgets the page it closed"; spec/app/settings/licences.md, "Back from a licence returns to the same search"
import { Effect, type Layer } from "effect";
import { useMemo } from "react";
import type { Page } from "../../gen/app__settings.ts";
import * as Licensing from "../../gen/app__settings__licences.effect.vibe";
import * as Pages from "../../gen/app__settings.effect.vibe";
import { mediaReview } from "../assistant/media-review.vibe";
import { type Resident, type Shown, area } from "../runtime/ui.tsx";
import { reviewBack } from "../startup/settingsAccess.vibe";
import { together } from "../runtime/index.vibe";
import { about } from "./about.vibe";
import { calendarAccount } from "./calendar.vibe";
import { activity } from "./activity.vibe";
import { Licences, Problems } from "./AboutPages.tsx";
import { listenerControls } from "./listener.vibe";
import { localPiiControls } from "./localPii.vibe";
import { facts } from "./pages.vibe";
import { paymentCardControls } from "./paymentCards.vibe";
import { phone } from "./phone.vibe";
import { Carrier, Network } from "./PhonePages.tsx";
import { recovery, recoveryBack } from "./recovery.vibe";
import { resetting } from "./reset.vibe";
import { type Drawn, Settings } from "./Settings.tsx";

const machines = together(facts, about, activity, recovery, phone, resetting, mediaReview, calendarAccount, listenerControls, localPiiControls, paymentCardControls);

/** Back inside Settings: an open licence closes to its search; otherwise the page showing closes and its parent shows, until the first page, where Back leaves the app. */
const pageBack = Pages.Machine.use((pages) =>
  Effect.flatMap(pages.get(), ({ page }) => page === "Top" ? Effect.succeed(false)
    : Licensing.Machine.use((licences) =>
      Effect.flatMap(licences.get(), ({ licence }) =>
        page === "Licences" && licence >= 0
          ? Effect.as(Effect.orElseSucceed(licences.send({ type: "closeLicence" }), () => undefined), true)
          : Effect.as(Effect.orElseSucceed(pages.send({ type: "goBack" }), () => undefined), true)))));

const back = Effect.flatMap(reviewBack, (closed) => closed ? Effect.succeed(true)
  : Effect.flatMap(recoveryBack, (closedRecovery) => closedRecovery ? Effect.succeed(true) : pageBack));

type ScreenProps = Shown<Layer.Success<typeof machines> | Resident>;

function buildFurther(runtime: ScreenProps["runtime"], alpha: ScreenProps["alpha"]): Partial<Record<Page, Drawn>> {
  return {
    NetworkPage: ({ common }) => <Network runtime={runtime} common={common} />,
    CarrierPage: ({ common }) => <Carrier runtime={runtime} common={common} />,
    Licences: ({ common }) => <Licences runtime={runtime} alpha={alpha} common={common} />,
    Problems: ({ common }) => <Problems runtime={runtime} alpha={alpha} common={common} />,
  };
}

function Screen({ runtime, alpha }: ScreenProps) {
  const further = useMemo(() => buildFurther(runtime, alpha), [runtime, alpha]);
  return <Settings runtime={runtime} alpha={alpha} further={further} />;
}

/** Settings, at the Settings view: its pages over the resident place and preferences, and the machines only its screen needs. */
export default area(machines, Screen, { back });
