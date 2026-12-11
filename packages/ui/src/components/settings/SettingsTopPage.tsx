import type { ReactNode } from "react";
import { Code, Info, Mic, Settings, Shield, UserRound } from "lucide-react";
import { ListGroup } from "../ListGroup.tsx";
import { StatusDot } from "../StatusDot.tsx";
import { SettingsAndroidRow } from "./SettingsAndroidRow.tsx";
import { SettingsNavRow } from "./SettingsNavRow.tsx";
import { SettingsPage } from "./SettingsPage.tsx";
import { type SettingsPageLink, SettingsPageLinks } from "./SettingsPageLinks.tsx";
import { type AndroidTold, type Neighbour, placed, type SettingsAndroidProps, type SettingsPageName, type SettingsPlaceProps } from "./vocabulary.ts";

export type SettingsTopPageProps = SettingsAndroidProps &
  SettingsPlaceProps & {
    /** This is a development build, which has the Developer page. */
    developer?: boolean;
    /** The device can open Android settings. */
    onPhone?: boolean;
    /** Commands in the Settings header. */
    actions?: ReactNode;
    /** The status supplied by the area that owns the account. */
    accountDetail?: ReactNode;
    /** The voice area could not confirm the microphone stopped: the listener is linked from here. */
    micMayBeOn?: boolean;
    /** What Alpha tells about the last start of an Android page. */
    told?: AndroidTold;
    /** Opens a page that hangs from this one. */
    onOpen?: (page: SettingsPageName) => void;
    /** Binds the mounted Privacy row at its focused slot. */
    privacyRef?: (row: number) => SettingsPageLink["thinRef"];
    /** Hands over to the area that owns the account and plan, or the listener. */
    onHandOver?: (neighbour: Neighbour) => void;
    /** The rows other areas own on this page, such as the update rows. */
    children?: ReactNode;
    /** The shell's Back control when it offers one. */
    leading?: ReactNode;
  };

const links: SettingsPageLink[] = [
  { page: "general", title: "General", icon: <Settings />, thinLayer: "settings-general" },
  { page: "privacy", title: "Privacy", icon: <Shield /> },
  { page: "about", title: "About", icon: <Info />, thinLayer: "settings-about" },
];

/**
 * The first page of Settings: the account on its own card, General, Privacy and About, Android's own settings, and in a
 * development build the Developer page. Rows are numbered by slot, so a row keeps its place whether or not the ones
 * above it are shown.
 * @model spec/app/settings/index.md
 */
export function SettingsTopPage({ developer = false, onPhone = true, actions, accountDetail, micMayBeOn = false, told, onOpen, privacyRef, onHandOver, starting, onAndroid, place, onPlace, children, leading }: SettingsTopPageProps) {
  const at = (row: number) => placed({ place, onPlace }, row);
  const android = { starting, onAndroid };
  return (
    <SettingsPage title="Settings" leading={leading} top told={told} actions={actions}>
      {micMayBeOn ? (
        <ListGroup>
          <SettingsNavRow title="Microphone may be on" icon={<Mic />} value={<StatusDot status="error" label="Needs attention" />} onOpen={onHandOver && (() => onHandOver("listener"))} {...at(0)} />
        </ListGroup>
      ) : null}
      <SettingsNavRow
        title="Account"
        data-settings-row="account"
        detail={accountDetail}
        icon={<UserRound />}
        className="min-h-16.5 rounded-group bg-secondary py-3 text-secondary-foreground [&>span>span]:leading-normal"
        onOpen={onHandOver && (() => onHandOver("account-and-plan"))}
        {...at(1)}
      />
      {links.map((link, index) => {
        const row = index + 2;
        const thinRef = link.page === "privacy" ? privacyRef?.(row) : undefined;
        const shown = thinRef ? { ...link, thinLayer: "settings-privacy", thinRef } : link;
        return <ListGroup key={link.page}>
          <SettingsPageLinks links={[shown]} first={row} onOpen={onOpen} place={place} onPlace={onPlace} />
        </ListGroup>;
      })}
      {developer ? <ListGroup><SettingsNavRow title="Developer" icon={<Code />} onOpen={onOpen && (() => onOpen("developer"))} {...at(6)} /></ListGroup> : null}
      {onPhone ? (
        <ListGroup>
          <SettingsAndroidRow target="android-home" title="Android settings" icon={<Settings />} {...android} {...at(7)} />
        </ListGroup>
      ) : null}
      {children}
    </SettingsPage>
  );
}
