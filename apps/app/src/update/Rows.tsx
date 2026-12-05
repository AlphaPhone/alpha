// spec/app/update/index.md, "Story: Settings rows"; spec/app/update/index.md, "Story: Allow automatic updates"; spec/app/update/index.md, "A version name is shown only when it has 1 to 64 characters, and notes only when they have at most 500"; spec/app/settings/index.md, "Ask Alpha's check for updates opens General with its place on the update rows"
import { ListGroup, ListRow, SettingsFactRow, Spinner } from "@repo/ui";
import type { ManagedRuntime } from "effect";
import { ChevronRight, Download, RotateCw, Shield } from "lucide-react";
import type { Machine as PagesMachine } from "../../gen/app__settings.effect.vibe";
import { type Settings as Pages, row, updatesRow } from "../../gen/app__settings.ts";
import { useMachineSelector as usePagesValue } from "../../gen/app__settings.react.ts";
import type { Machine as UpdatesMachine } from "../../gen/app__update.effect.vibe";
import {
  automaticStatus, checkLabel, checking, downloading, installLabel, installRowShown, noteIsTrouble, noteText, offerName, offerNotes,
} from "../../gen/app__update.ts";
import { useMachine } from "../../gen/app__update.react.ts";
import { useTimed } from "../runtime/ui.tsx";
import type { Time } from "../runtime/index.vibe";

export interface UpdateRowsProps {
  /** Provides the resident updates machine and Settings' pages. */
  runtime: ManagedRuntime.ManagedRuntime<UpdatesMachine | PagesMachine | Time, unknown>;
}

const check = { type: "checkNow" } as const;
const install = { type: "install" } as const;
const allow = { type: "allowAutomatic" } as const;
const placedHere = (pages: Pages | undefined) => pages !== undefined && pages.page === "General" && row(pages, "General") === updatesRow;

/** Brings the update rows to the top of General's list when they are its place. */
function showUpdateRows(group: HTMLElement | null) {
  group?.scrollIntoView?.({ block: "start", container: "nearest" } as ScrollIntoViewOptions);
}

/**
 * Settings' update rows: what the last check or install from here came to, the update offered with its version name
 * and notes, Install update and Check for updates where they can be pressed, and, while Android's permission is
 * missing, the way to Android's setting.
 * @model spec/app/update/index.md
 */
export function UpdateRows({ runtime }: UpdateRowsProps) {
  const { state, can, send } = useTimed(runtime, useMachine);
  const placed = usePagesValue(runtime, placedHere);
  if (!state || state.installed === 0) return null;
  const note = noteText(state);
  const status = automaticStatus(state);
  const name = offerName(state);
  const notes = offerNotes(state);
  const version = state.offer.release.version;
  return (
    <ListGroup aria-label="Updates" ref={placed ? showUpdateRows : undefined}>
      {status !== "" && <SettingsFactRow title="Automatic updates" reading={{ word: "reported", value: status }} />}
      {can(allow) && <ListRow title="Allow automatic updates" leading={<Shield aria-hidden />} trailing={<ChevronRight aria-hidden className="size-4" />} onClick={() => void send(allow)} />}
      <ListRow
        title={checkLabel(state)}
        aria-label={checkLabel(state)}
        leading={<RotateCw aria-hidden />}
        {...(can(check) ? { onClick: () => void send(check) } : {})}
        trailing={checking(state) ? <Spinner size="sm" label="Checking" /> : undefined}
      />
      {note !== "" && <div role="status"><SettingsFactRow title="Update check" reading={{ word: "reported", value: note, ...(noteIsTrouble(state) ? { status: "warn" as const } : {}) }} /></div>}
      {installRowShown(state) && (
        <ListRow
          title={installLabel(state)}
          leading={<Download aria-hidden />}
          className="[&>span:last-child]:min-w-0 [&>span:last-child]:max-w-1/2"
          {...(can(install) ? { onClick: () => void send(install), "aria-label": installLabel(state) } : {})}
          trailing={<><span className="wrap-anywhere text-right">{name === "" ? version : `Version ${name} (${version})`}</span>{downloading(state) && <Spinner size="sm" label="Downloading" />}</>}
        />
      )}
      {installRowShown(state) && notes !== "" && <p className="px-4 pb-2 text-sm whitespace-pre-line text-muted-foreground">{notes}</p>}
    </ListGroup>
  );
}
