// spec/app/settings/activity.md, "Story: Help the agent recover"; spec/app/assistant/chats.md, "Story: Start a conversation, or fork one"; spec/app/assistant/chats.md, "Story: Find my conversations"; spec/app/assistant/chats.md, "The list of conversations is read whenever it is shown"
import { ListGroup, ListRow, SettingsNavRow } from "@repo/ui";
import { Effect } from "effect";
import { Clock, Plus, RotateCw, Undo2 } from "lucide-react";
import { useMemo, useState } from "react";
import { inFlight } from "../../gen/app__assistant.ts";
import { useMachine as useConversation } from "../../gen/app__assistant.react.ts";
import { making } from "../../gen/app__assistant__chats.ts";
import { useMachine as useChats } from "../../gen/app__assistant__chats.react.ts";
import { useMachine as useComposer } from "../../gen/app__assistant__composer.react.ts";
import { Machine as ShellMachine, canRaise } from "../../gen/app__shell.effect.vibe";
import { type Area, useStore } from "../runtime/ui.tsx";
import { type AssistantProps } from "./Assistant.tsx";
import { freedom, holds } from "./assistant.vibe";
import { chatsRead } from "./views.vibe";
import { useSeen } from "./history.tsx";
import assistant from "./index.tsx";
import { type Seen, Talk } from "./talk.vibe";

const titlesOf = (seen: Seen) => seen.titles;
const replyingOf = (talking: ReturnType<typeof useConversation>["state"]) => talking === undefined ? undefined : inFlight(talking.turn);
/** Whether the composer holds the conversation showing: typing in Ask Alpha over this page draws the list again only when that changes. */
const heldBy = (writing: ReturnType<typeof useComposer>["state"]) => writing === undefined ? undefined : holds(writing);

/**
 * Where Alpha's earlier build kept the conversations: on Agent activity, New starts one and History lists the saved
 * ones, each restored into Ask Alpha with one press. As there, they are not offered while Alpha is answering. Opened
 * as Ask Alpha's chats, the page lists them from the read that view asked for.
 */
function ConversationActions({ runtime }: AssistantProps) {
  const replying = useConversation(runtime, replyingOf).state;
  const chats = useChats(runtime);
  const held = useComposer(runtime, heldBy).state;
  const board = useMemo(() => runtime.runSync(Effect.map(Talk, (talk) => talk.board)), [runtime]);
  const titles = useSeen(board, titlesOf);
  const [listing, setListing] = useState(false);
  const asked = useStore(chatsRead);
  if (replying === undefined || !chats.state || held === undefined) return null;
  const shown = chats.state;
  const free = freedom(replying, held, shown.chosen);
  const start = { type: "start", ...free } as const;
  const busy = making(shown);
  const raise = () => {
    void runtime.runPromiseExit(Effect.gen(function* () {
      const shell = yield* ShellMachine;
      if (canRaise(yield* shell.get(), "Full")) yield* shell.send({ type: "raise", detent: "Full" });
    }));
  };
  const listed = (listing || shown.list.ticket === asked) && shown.list.status !== "Idle";
  if (free.replying && !(listed && shown.list.status === "Failed")) return null;
  return (
    <ListGroup aria-label="Chat history">
      {free.replying ? null : <>
      <ListRow title="New" aria-label="New conversation" leading={<Plus />} disabled={!chats.can(start)} onClick={() => {
        void chats.send(start).then((result) => { if (result._tag === "Success") raise(); });
      }} />
      <SettingsNavRow title="History" aria-label={shown.list.status === "Loading" ? "Loading conversations" : "Load conversations"} icon={<Clock />} disabled={busy} onOpen={() => {
        setListing(true);
        void chats.send({ type: "browse" });
      }} />
      {listed ? shown.ids.map((id) => {
        const title = titles.get(id) ?? "Ask Alpha";
        const choose = { type: "choose", conversation: id, ...free } as const;
        return (
          <ListRow key={id} title={title} aria-label={`Restore conversation: ${title}`} selected={id === shown.chosen} leading={<Undo2 />} disabled={id !== shown.chosen && !chats.can(choose)} onClick={id === shown.chosen ? raise : () => {
            void chats.send(choose).then((result) => { if (result._tag === "Success") raise(); });
          }} />
        );
      }) : null}
      </>}
      {listed && shown.list.status === "Failed" ? (
        <>
          <ListRow title="History" detail="Chats did not load" />
          {free.replying ? null : <ListRow title="Retry" aria-label="Retry saved conversation" leading={<RotateCw />} onClick={() => void chats.send({ type: "browse" })} />}
        </>
      ) : null}
    </ListGroup>
  );
}

/** The owner starts a conversation, or restores a saved one, from the Agent activity page. */
export default {
  open(alpha) {
    return <ConversationActions runtime={assistant.runtime(alpha)} />;
  },
} satisfies Area;
