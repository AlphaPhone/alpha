import type { ReactNode } from "react";
import { Battery, Bell, Bluetooth, CardSim, Lock, Phone, Plane, Signal, SlidersHorizontal, Sun, Volume2, Wifi, WifiCog } from "lucide-react";
import { ListGroup } from "../ListGroup.tsx";
import { SettingsAndroidRow } from "./SettingsAndroidRow.tsx";
import { SettingsNavRow } from "./SettingsNavRow.tsx";
import { SettingsPage, type SettingsPageProps } from "./SettingsPage.tsx";
import { SettingsReading } from "./SettingsReading.tsx";
import { SettingsResetNotice, type SettingsResetNoticeProps } from "./SettingsResetNotice.tsx";
import { SettingsResetRow } from "./SettingsResetRow.tsx";
import { SettingsRoleRow, type SettingsRoleRowProps } from "./SettingsRoleRow.tsx";
import { SettingsSetAsHomeRow } from "./SettingsSetAsHomeRow.tsx";
import { type AndroidTold, placed, type Reading, type SettingsAndroidProps, type SettingsPageName, type SettingsPlaceProps } from "./vocabulary.ts";

export type SettingsGeneralPageProps = SettingsAndroidProps &
  SettingsPlaceProps & {
    /** Wi-Fi, as the phone last said. */
    wifi: Reading;
    /** Bluetooth, as the phone last said. */
    bluetooth: Reading;
    /** Mobile data, as the phone last said. */
    mobileData: Reading;
    /** The appearance chosen, beside Display. */
    theme?: "system" | "light" | "dark";
    /** Alpha's alerts, as the phone last said, under Notifications. */
    alerts?: Reading;
    /** The phone runs an Alpha image, which has the Phone page. */
    image?: boolean;
    /** What Alpha tells about the last start of an Android page. */
    told?: AndroidTold;
    /** Goes back to the first page. */
    onBack?: () => void;
    /** Opens a page that hangs from this one. */
    onOpen?: (page: SettingsPageName) => void;
    /** Binds a row to the mounted page it opens and its place on return. */
    generalOpen?: (name: "carrier" | "display" | "phone", row: number) => SettingsPageProps["backRef"];
    /** Alpha runs on the phone itself, so Android settings and Erase all data can be offered here. */
    onPhone?: boolean;
    /** Whether Carrier & SIM setup is shown on this host. */
    showCarrier?: boolean;
    /** The phone's review of a reset is open. */
    reviewing?: boolean;
    /** Asks the phone to review a reset; offered while no reset is pending. */
    onErase?: () => void;
    /** Who holds the Home role, as the phone last said; shown on a phone. */
    home?: SettingsRoleRowProps["word"];
    /** Who holds the Assistant role, as the phone last said; shown on a phone. */
    assistant?: SettingsRoleRowProps["word"];
    /** Android's dialog for the Home role is open. */
    requestingHome?: boolean;
    /** Asks Android to make Alpha the Home app; offered when the phone reported a role Alpha can take and does not hold. */
    onRequestHome?: () => void;
    /** What Alpha said about the last reset attempt. */
    said?: SettingsResetNoticeProps["said"];
    /** Update rows owned by the update area. */
    updates?: ReactNode;
    /** Commands in the General header. */
    actions?: ReactNode;
  };

const themes = { system: "System", light: "Light", dark: "Dark" } as const;

/**
 * General: Carrier & SIM setup, Display and Notifications. On a phone, it also includes radio and device settings,
 * role status, updates and reset. The Phone page appears last on an Alpha image.
 * Rows are numbered by slot, as on the first page.
 * @model spec/app/settings/index.md
 */
export function SettingsGeneralPage({ wifi, bluetooth, mobileData, theme, alerts, image = false, told, onBack, onOpen, generalOpen, onPhone = false, showCarrier = true, reviewing, onErase, home, assistant, requestingHome, onRequestHome, said, updates, starting, onAndroid, place, onPlace, actions }: SettingsGeneralPageProps) {
  const at = (row: number) => placed({ place, onPlace }, row);
  const displayRow = 0;
  const displayButton = generalOpen?.("display", displayRow);
  const phoneRow = 4;
  const phoneButton = image ? generalOpen?.("phone", phoneRow) : undefined;
  const carrierRow = 13;
  const carrierButton = onPhone && showCarrier ? generalOpen?.("carrier", carrierRow) : undefined;
  const android = { starting, onAndroid };
  return (
    <SettingsPage title="General" told={told} onBack={onBack} backLabel="Back to Settings" backLayer="settings-top" actions={actions}>
      {said ? <SettingsResetNotice said={said} /> : null}
      {showCarrier ? (
        <ListGroup>
          <SettingsNavRow title="Carrier & SIM setup" data-screen-label="Carrier & SIM setup" detail="IMEI, SIM status and activation" icon={<CardSim />}
            data-story='spec/app/settings/index.md, "Story: Find a setting and come back"' data-quint="open"
            ref={carrierButton} data-alpha-suite-control={carrierButton ? "settings-carrier" : undefined}
            onOpen={onOpen && (() => onOpen("carrier"))} {...at(carrierRow)} />
        </ListGroup>
      ) : null}
      <ListGroup>
        <SettingsNavRow title="Display" icon={<Sun />} ref={displayButton} data-alpha-suite-control={displayButton ? "settings-display" : undefined} data-screen-label="Display"
          value={theme ? <span data-screen-value="" className="mr-1.5">{themes[theme]}</span> : undefined} onOpen={onOpen && (() => onOpen("display"))} {...at(displayRow)} />
        <SettingsNavRow title="Notifications" icon={<Bell />} data-alpha-suite-control="settings-notifications" data-screen-label="Notifications"
          detail={alerts ? <SettingsReading reading={alerts} /> : undefined} onOpen={onOpen && (() => onOpen("notifications"))} {...at(2)} />
        {onPhone ? (
          <>
            <SettingsNavRow title="Sound" icon={<Volume2 />} data-alpha-suite-control="settings-sound" onOpen={onOpen && (() => onOpen("sound"))} {...at(1)} />
            <SettingsNavRow title="Battery" icon={<Battery />} data-alpha-suite-control="settings-battery" onOpen={onOpen && (() => onOpen("battery"))} {...at(3)} />
          </>
        ) : null}
      </ListGroup>
      {onPhone ? <ListGroup>
        <SettingsNavRow title="Network" icon={<WifiCog />} onOpen={onOpen && (() => onOpen("network"))} {...at(12)} />
        <SettingsAndroidRow target="wifi-networks" title="Wi-Fi" icon={<Wifi />} reading={wifi} {...android} {...at(5)} />
        <SettingsAndroidRow target="bluetooth-devices" title="Bluetooth" icon={<Bluetooth />} reading={bluetooth} {...android} {...at(6)} />
        <SettingsAndroidRow target="mobile-networks" title="Mobile data" icon={<Signal />} reading={mobileData} {...android} {...at(7)} />
        <SettingsAndroidRow target="airplane-mode" title="Airplane mode" icon={<Plane />} {...android} {...at(8)} />
      </ListGroup> : null}
      {onPhone ? <ListGroup>
        {home ? <SettingsRoleRow role="home" word={home} /> : null}
        {assistant ? <SettingsRoleRow role="assistant" word={assistant} /> : null}
        {requestingHome || onRequestHome ? <SettingsSetAsHomeRow requesting={requestingHome} onRequest={onRequestHome} {...at(14)} /> : null}
        <SettingsAndroidRow target="default-apps" title="Default apps" aria-label="Default apps in Android" icon={<SlidersHorizontal />} {...android} {...at(10)} />
        <SettingsAndroidRow target="screen-lock" title="Screen lock" icon={<Lock />} {...android} {...at(9)} />
      </ListGroup> : null}
      {updates}
      {onPhone ? (
        <ListGroup>
          <SettingsResetRow reviewing={reviewing} onErase={onErase} {...at(11)} />
        </ListGroup>
      ) : null}
      {image ? (
        <ListGroup>
          <SettingsNavRow title="Phone" icon={<Phone />} ref={phoneButton} data-alpha-suite-control={phoneButton ? "settings-phone" : undefined}
            onOpen={onOpen && (() => onOpen("phone"))} {...at(phoneRow)} />
        </ListGroup>
      ) : null}
    </SettingsPage>
  );
}
