import { Layer } from "effect";
import { area, type Resident, type Shown } from "../runtime/ui.tsx";
import { useStandaloneAppSurface } from "../shell/ui.tsx";
import { slackBack } from "./desk.vibe";
import { SlackScreen } from "./Slack.tsx";

function SlackView({ runtime, alpha }: Shown<Resident>) {
  const standalone = useStandaloneAppSurface();
  return <SlackScreen runtime={runtime} onBack={standalone ? undefined : () => { void alpha.back(); }} />;
}

/** Slack at `view:Slack`: the owner's workspaces as the agent holds them, over the Slack desk Alpha keeps from launch. */
export default area(Layer.empty, SlackView, { back: slackBack });
