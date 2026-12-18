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
    /** Live 1-line summary under General (such as active theme or text size). */
    generalSummary?: ReactNode;
    /** Live 1-line summary under Privacy (such as review and sharing status). */
    privacySummary?: ReactNode;
    /** Live 1-line summary under About (such as the reported Alpha version). */
    aboutSummary?: ReactNode;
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

/**
 * The first page of Settings: grouped into Account & Agent, General & Privacy, and About & System cards with live
 * status summaries, plus Android's own settings and in a development build the Developer page. Rows are numbered by
 * slot, so a row keeps its place whether or not the ones above it are shown.
 * @model spec/app/settings/index.md
 */
export function SettingsTopPage({ developer = false, onPhone = true, actions, accountDetail, generalSummary, privacySummary, aboutSummary, micMayBeOn = false, told, onOpen, privacyRef, onHandOver, starting, onAndroid, place, onPlace, children, leading }: SettingsTopPageProps) {
  const at = (row: number) => placed({ place, onPlace }, row);
  const android = { starting, onAndroid };
  const privacyThinRef = privacyRef?.(3);
  const generalAndPrivacy: SettingsPageLink[] = [
    { page: "general", title: "General", detail: generalSummary, icon: <Settings />, thinLayer: "settings-general" },
    { page: "privacy", title: "Privacy", detail: privacySummary, icon: <Shield />, ...(privacyThinRef ? { thinLayer: "settings-privacy", thinRef: privacyThinRef } : {}) },
  ];
  const aboutLink: SettingsPageLink = { page: "about", title: "About", detail: aboutSummary, icon: <Info />, thinLayer: "settings-about" };
  return (
    <SettingsPage title="Settings" leading={leading} top told={told} actions={actions}>
      {micMayBeOn ? (
        <ListGroup>
          <SettingsNavRow title="Microphone may be on" icon={<Mic />} value={<StatusDot status="error" label="Needs attention" />} onOpen={onHandOver && (() => onHandOver("listener"))} {...at(0)} />
        </ListGroup>
      ) : null}
      <ListGroup heading="Account & Agent">
        <SettingsNavRow
          title="Account"
          data-settings-row="account"
          detail={accountDetail}
          icon={<UserRound />}
          className="min-h-16.5 py-3 [&>span>span]:leading-normal"
          onOpen={onHandOver && (() => onHandOver("account-and-plan"))}
          {...at(1)}
        />
      </ListGroup>
      <ListGroup heading="General & Privacy">
        <SettingsPageLinks links={generalAndPrivacy} first={2} onOpen={onOpen} place={place} onPlace={onPlace} />
      </ListGroup>
      <ListGroup heading="About & System">
        <SettingsPageLinks links={[aboutLink]} first={4} onOpen={onOpen} place={place} onPlace={onPlace} />
        {developer ? <SettingsNavRow title="Developer" icon={<Code />} onOpen={onOpen && (() => onOpen("developer"))} {...at(6)} /> : null}
        {onPhone ? <SettingsAndroidRow target="android-home" title="Android settings" icon={<Settings />} {...android} {...at(7)} /> : null}
      </ListGroup>
      {children}
    </SettingsPage>
  );
}
