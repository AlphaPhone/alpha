// spec/app/assistant/reply.md, "A failed reply offers the fix the agent named, and a limit reached shows its live wait, never sending the message again"; spec/app/assistant/reply.md, "Each step the agent marked untold draws Alpha's step notice under its reply, live and read again, and a reply with no text that marks one is answered, never declined"; spec/app/assistant/reply.md, "A reply cut off after an action took effect says it was done, or that it needs approval when all it did was ask for approval"
import { AssistantCard } from "@repo/ui";
import { memo } from "react";
import type { CutOff, Failure, Fix } from "../../gen/app__assistant__reply.effect.vibe";
import { offeredFix, showsWait, waitSeconds } from "../../gen/app__assistant__reply.ts";
import {
  type LocalModelReadinessRuntime,
  localModelReadinessCopy,
  useLocalModelReadiness,
} from "./localModelReadiness.ts";

const failures: Record<Failure, string> = {
  CredentialInvalid: "Provider refused key", InsufficientCredits: "The AI provider declined this request.", LimitReached: "Too many requests",
  ProviderIssue: "Provider error", TimedOut: "Reply timed out", MissingCapability: "Not supported yet",
  NoProvider: "No AI provider", OutOfFunds: "Alpha Cloud couldn’t authorize this reply.",
  OtherFailure: "Reply stopped",
};

const cutOffs: Record<CutOff, string | undefined> = {
  NotCutOff: undefined,
  DoneCutOff: "Done · reply cut off",
  NeedsApprovalCutOff: "Needs your approval · reply cut off",
};

function about(waitMs: number): string {
  const seconds = waitSeconds(waitMs);
  if (seconds < 90) return `${seconds} s`;
  const minutes = Math.round(seconds / 60);
  return minutes < 90 ? `${minutes} min` : `${Math.round(minutes / 60)} h`;
}

function actionOf(fix: Fix): "signIn" | "funding" | "retry" | undefined {
  if (fix === "SignInFix") return "signIn";
  if (fix === "FundingFix") return "funding";
  if (fix === "RetryFix") return "retry";
  return undefined;
}

interface ReplyFailureProps {
  kind: Failure;
  fix?: Fix;
  waitMs?: number;
  live?: boolean;
  cutOff?: CutOff;
  runtime?: LocalModelReadinessRuntime;
  onRetry?: () => void;
  onSettings?: (action: "funding" | "signIn") => void;
}

/** The agent's reason a reply stopped and the action available for it. */
export const ReplyFailure = memo(function ReplyFailure({ kind, fix = "NoFix", waitMs = -1, live = false, cutOff = "NotCutOff", runtime, onRetry, onSettings }: ReplyFailureProps) {
  const readiness = useLocalModelReadiness(runtime, live && kind === "ProviderIssue");
  const localCopy = localModelReadinessCopy(readiness);
  const action = actionOf(offeredFix(kind, fix));
  const wait = showsWait(kind, waitMs) ? `Try again in about ${about(waitMs)}` : !live && kind === "LimitReached" ? "Wait a moment, then try again" : undefined;
  const detail = [cutOffs[cutOff], localCopy?.detail ?? wait].filter((part): part is string => part !== undefined).join(". ") || undefined;
  const title = localCopy?.title ?? failures[kind];
  return <AssistantCard
    card={action === undefined
      ? { kind: "plain", text: detail === undefined ? title : `${title}. ${detail}` }
      : { kind: "action", action, title, ...(detail === undefined ? {} : { detail }), ...(action === "funding" ? { label: "Manage plan" } : action === "retry" ? { label: "Try again" } : {}) }}
    onAct={action === "retry" ? onRetry : action !== undefined && onSettings ? () => onSettings(action) : undefined}
  />;
});

const stepNames: Readonly<Partial<Record<string, string>>> = {
  PROPOSE_DEVICE_ACTION: "That device action",
};

/** A step's action as Alpha names it in its notice: `BOOK_TABLE` reads "Book table". */
function stepName(action: string): string {
  const known = stepNames[action];
  if (known !== undefined) return known;
  const words = action.toLowerCase().split("_").filter((word) => word !== "").join(" ");
  return words === "" ? "A step" : `${words.charAt(0).toUpperCase()}${words.slice(1)}`;
}

/** Alpha's notice, in the failed reply's style, for each step of a reply the agent marked untold. */
export const UntoldSteps = memo(function UntoldSteps({ untold }: { untold: readonly string[] }) {
  const steps = untold.map((action, at) => ({ action, earlier: untold.slice(0, at).filter((one) => one === action).length }));
  return steps.map(({ action, earlier }) => <AssistantCard key={`${action} ${earlier}`} card={{ kind: "plain", text: `${stepName(action)} did not complete` }} />);
});
