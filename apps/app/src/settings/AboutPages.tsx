// spec/app/settings/licences.md, "Story: Read the licences"; spec/app/settings/developer.md, "Story: Read the problem log"
import { ConfirmDialog, SettingsLicenceDetail, SettingsLicencesPage, SettingsProblemLogPage, type SettingsProblemLogPageProps } from "@repo/ui";
import { Effect, type ManagedRuntime } from "effect";
import { useCallback, useDeferredValue, useMemo } from "react";
import * as DeveloperGen from "../../gen/app__settings__developer.ts";
import { useMachine as useDeveloper } from "../../gen/app__settings__developer.react.ts";
import type { Machine as DeveloperMachine } from "../../gen/app__settings__developer.effect.vibe";
import { useMachine as useLicences } from "../../gen/app__settings__licences.react.ts";
import { Machine as LicencesMachine } from "../../gen/app__settings__licences.effect.vibe";
import type { Alpha } from "../runtime/ui.tsx";
import { useStore, useTimed, useTyped } from "../runtime/ui.tsx";
import { From, untimed } from "../runtime/index.vibe";
import type { Time } from "../runtime/index.vibe";
import { type Notice, type Notices, noticesShelf } from "./about.vibe";
import { type Common, useConfirmDialogLayer } from "./Settings.tsx";

export interface AboutProps {
  readonly runtime: ManagedRuntime.ManagedRuntime<LicencesMachine | DeveloperMachine | Notices | Time, unknown>;
  readonly alpha: Alpha;
  readonly common: Common;
}

/** Alpha's own names for the flags the notices carry; a flag it has no name for is shown as written. */
const flags: Record<string, string> = {
  "copyleft-strong": "Copyleft (GPL family)", "network-copyleft": "Network copyleft (AGPL)",
  "copyleft-weak": "Weak copyleft (LGPL, MPL, EPL)", "share-alike-data": "Share-alike data",
  "unknown-licence": "Unknown license", "licence-text-missing-from-package": "No license file in package",
  unverified: "License unverified", "permissive-not-previously-listed": "Permissive, newly listed",
  "non-open-source-terms": "Not open-source terms", "proprietary-licence-held-outside-repo": "Proprietary, license held by owner",
  "proprietary-no-licence-recorded": "Proprietary, no license recorded",
  copyleft: "Copyleft", "weak-copyleft": "Weak copyleft", "share-alike": "Share-alike data", unknown: "Unknown license",
  "no-license-file": "No license file in package", "permissive-new": "Permissive, newly listed", "not-open-source": "Not open-source terms",
  "proprietary-owned": "Proprietary, license held by owner", proprietary: "Proprietary, no license recorded",
};

/** The notices whose name, version and licence, lower-cased once, hold `query`. */
const matching = (notices: readonly { readonly notice: Notice; readonly words: string }[], query: string) => {
  const asked = query.trim().toLowerCase();
  return notices.filter(({ words }) => words.includes(asked)).map(({ notice }) => notice);
};

const licenceItem = (notice: Notice) => ({ name: notice.name, licence: notice.license, version: notice.version, source: notice.source });

/** The licences, searched; one opens from the list the search shows, and Back returns to the same search. */
export function Licences({ runtime, common }: AboutProps) {
  const { state, send, can } = useTimed(runtime, useLicences);
  const shelf = useMemo(() => runtime.runSync(noticesShelf), [runtime]);
  const notices = useStore(shelf);
  const searched = useMemo(() => notices.map((notice) => ({ notice, words: `${notice.name} ${notice.version} ${notice.license}`.toLowerCase() })), [notices]);
  const query = state?.query ?? "";
  const listedQuery = useDeferredValue(query);
  const listed = useMemo(() => matching(searched, listedQuery), [searched, listedQuery]);
  const shown = useMemo(() => listedQuery === query ? listed : matching(searched, query), [searched, listedQuery, query, listed]);
  const licences = useMemo(() => listed.map(licenceItem), [listed]);
  const [typed, search] = useTyped(query, (text) => {
    const asked = { type: "search", query: text, shown: matching(searched, text).length } as const;
    return can(asked) ? send(asked) : undefined;
  });
  const onOpen = useCallback((index: number) => {
    const tapped = listed[index];
    void runtime.runPromise(Effect.flatMap(LicencesMachine, (machine) => machine.get())).then((current) => {
      const licence = matching(searched, current.query).indexOf(tapped);
      if (licence >= 0) void send({ type: "openLicence", licence });
    });
  }, [listed, searched, runtime, send]);
  if (!state) return null;
  const open = state.licence >= 0 ? shown[state.licence] : undefined;
  if (open !== undefined) {
    return (
      <SettingsLicenceDetail
        name={open.name}
        licence={open.license}
        version={open.version}
        source={open.source}
        flags={(open.flags ?? []).filter(Boolean).map((flag) => flags[flag] ?? flag)}
        obligations={open.obligations?.filter(({ flag, note }) => flag && note).map(({ note }) => note)}
        text={open.text}
        onBack={() => void send({ type: "closeLicence" })}
      />
    );
  }
  const status = state.load.read.status;
  return (
    <SettingsLicencesPage
      onBack={common.onBack}
      place={common.place}
      onPlace={common.onPlace}
      load={status === "Loaded" ? "loaded" : status === "Failed" ? "failed" : "loading"}
      found={state.found}
      query={typed}
      licences={licences}
      onQuery={search}
      onOpen={onOpen}
    />
  );
}

const logWords: Record<DeveloperGen.LogWord, SettingsProblemLogPageProps["log"]> = { LogWaiting: "waiting", NoProblems: "none", SomeProblems: "some", LogUnavailable: "unavailable" };
const stores: Record<DeveloperGen.Store, SettingsProblemLogPageProps["needs"][number]> = {
  DevicePreferences: "device-preferences", DeviceRoles: "device-roles", NotificationData: "notification-data", AlertSounds: "alert-sounds",
};
const storesNamed = Object.fromEntries(Object.entries(stores).map(([store, name]) => [name, store])) as Record<SettingsProblemLogPageProps["needs"][number], DeveloperGen.Store>;

// spec/app/settings/developer.md, "Clear is offered only for a log with problems, one at a time; once the startup area answers, the log is read again"; spec/app/settings/developer.md, "Saved data that cannot be read is listed, and each such store is handed to its owner to recover"
/** The Problem log: what it holds, Retry when it could not be read, Clear and Export, and each store to recover. */
export function Problems({ runtime, alpha, common }: AboutProps) {
  const { state, can: allows, send: sends } = useTimed(runtime, useDeveloper);
  const can = (event: DeveloperGen.Event) => allows(event, "Owner");
  const send = (event: DeveloperGen.Event) => sends(event, From.owner);
  const { asking, openDialog, closeDialog } = useConfirmDialogLayer(alpha, "settings-clear-log-confirm");
  if (!state) return null;
  const clear = { type: "clearLog", at: untimed } as const;
  const retry = { type: "openLog", at: untimed } as const;
  const startExport = { type: "startExport", at: untimed } as const;
  const word = logWords[DeveloperGen.logWord(state)];
  return (
    <>
    <ConfirmDialog screen="asks"
      open={asking && can(clear)}
      title="Clear the problem log?"
      confirmLabel="Clear log"
      destructive
      onConfirm={() => {
        closeDialog();
        if (can(clear)) void send(clear);
      }}
      onCancel={closeDialog}
    />
    <SettingsProblemLogPage
      onBack={common.onBack}
      log={word}
      problems={state.problems}
      needs={state.needs.map((store) => stores[store])}
      clearing={state.clearing.read.status === "Loading"}
      exporting={state.exporting.read.status === "Loading"}
      onRetry={word === "unavailable" && can(retry) ? () => void send(retry) : undefined}
      onClear={can(clear) ? () => void openDialog() : undefined}
      onExport={can(startExport) ? () => void send(startExport) : undefined}
      onRecover={(store) => {
        const recover = { type: "recoverStore", store: storesNamed[store] } as const;
        if (can(recover)) void send(recover);
      }}
    />
    </>
  );
}
