import type { ReactNode } from "react";
import { Clock, SlidersHorizontal } from "lucide-react";
import { ListGroup } from "../ListGroup.tsx";
import { Mark } from "../Mark.tsx";
import { SettingsFactRow } from "./SettingsFactRow.tsx";
import { SettingsNavRow } from "./SettingsNavRow.tsx";
import { SettingsPage } from "./SettingsPage.tsx";
import { SettingsReading } from "./SettingsReading.tsx";
import { type AndroidTold, placed, type Reading, type SettingsAndroidProps, type SettingsPageName, type SettingsPlaceProps } from "./vocabulary.ts";

export type SettingsAboutPageProps = SettingsAndroidProps &
  SettingsPlaceProps & {
    /** Alpha's version, as the phone last said. */
    alphaVersion: Reading;
    /** Android's version, as the phone last said. */
    androidVersion: Reading;
    /** Alpha runs on the phone, where it has an agent and an Android Settings page. */
    onPhone?: boolean;
    /** Agent activity can be opened in the standalone Settings view. */
    thinActivity?: boolean;
    /** What Alpha tells about the last start of an Android page. */
    told?: AndroidTold;
    /** Goes back to the first page. */
    onBack?: () => void;
    /** Opens a page that hangs from this one. */
    onOpen?: (page: SettingsPageName) => void;
    /** The rows other areas own on this page, such as the update rows. */
    children?: ReactNode;
  };

/**
 * About as Alpha's earlier build drew it: Alpha's mark, name and version, then on a phone Android's version, Agent
 * activity and the licences.
 * @model spec/app/settings/index.md
 */
export function SettingsAboutPage({ alphaVersion, androidVersion, onPhone = true, thinActivity, told, onBack, onOpen, place, onPlace, children }: SettingsAboutPageProps) {
  const at = (row: number) => placed({ place, onPlace }, row);
  return (
    <SettingsPage title="About" told={told} onBack={onBack} backLabel="Back to Settings" backLayer="settings-top">
      <div className="flex flex-col items-center gap-2.5 px-6 pt-5.5 pb-4.5 text-center">
        <span className="flex size-16 items-center justify-center overflow-hidden rounded-full bg-alpha text-alpha-foreground">
          <Mark aria-hidden className="size-[118%] shrink-0" />
        </span>
        <h2 className="font-display text-title font-light [font-variation-settings:'opsz'_144]">Alpha Phone</h2>
        <p className="text-caption leading-normal text-muted-foreground">
          {alphaVersion.word === "reported" ? (onPhone ? alphaVersion.value : `Version ${alphaVersion.value}`) : !onPhone && alphaVersion.word === "unavailable" ? "Development preview" : <SettingsReading reading={alphaVersion} />}
        </p>
      </div>
      {onPhone && androidVersion.word === "reported" ? (
        <ListGroup>
          <SettingsFactRow title="Android version" reading={androidVersion} />
        </ListGroup>
      ) : null}
      <ListGroup>
        {onPhone ? <SettingsNavRow title="Agent activity" data-alpha-thin-control={thinActivity ? "settings-activity" : undefined}
          icon={<Clock />} onOpen={onOpen && (() => onOpen("activity"))} {...at(0)} /> : null}
        <SettingsNavRow title="Licenses" data-alpha-thin-control="settings-licences" icon={<SlidersHorizontal />} onOpen={onOpen && (() => onOpen("licences"))} {...at(1)} />
      </ListGroup>
      {children}
    </SettingsPage>
  );
}
