import { useCallback } from "react";
import { ArrowLeft, Check, ChevronDown, ChevronRight, FolderPlus, Globe, Link2, Lock, Send, Trash2 } from "lucide-react";
import { cn, focusRing } from "../../lib/cn.ts";
import { Avatar } from "../Avatar.tsx";
import { Switch } from "../Switch.tsx";
import { DriveEmptyView, DriveSubTabs } from "./DriveCollection.tsx";
import { DriveFilePreviewThumb, DriveFileTypeIcon } from "./DriveIcons.tsx";
import type { DriveAccessProposal, DriveCollaborator, DriveFileDetails, DriveFilesSubTab, DriveGeneralAccess, DriveItemSummary, DriveRole } from "./driveTypes.ts";

const ROLE_OPTIONS: readonly { role: Exclude<DriveRole, "owner">; label: string }[] = [
  { role: "viewer", label: "Viewer" },
  { role: "commenter", label: "Commenter" },
  { role: "editor", label: "Editor" },
];

const roleLabel = (role: DriveRole): string => {
  if (role === "editor") return "Editor";
  if (role === "commenter") return "Commenter";
  if (role === "owner") return "Owner";
  return "Viewer";
};

const rolePill = cn(
  focusRing,
  "inline-flex min-h-8 items-center gap-1 rounded-full border border-drive-border bg-drive-surface-low pr-2.5 pl-3 text-fine font-medium whitespace-nowrap text-drive-fg hover:bg-drive-surface",
);

const sheetRow = cn(
  focusRing,
  "flex min-h-12 w-full items-center gap-4 px-5 text-left text-base text-drive-fg hover:bg-drive-surface",
);

/** Active bottom-sheet role or general-access menu on the unified Share screen. */
export type DriveShareMenuState =
  | { kind: "newRole" }
  | { kind: "collabRole"; collaboratorId: string }
  | { kind: "generalAccess" }
  | { kind: "linkRole" }
  | null;

export type DriveShareScreenProps = {
  /** File or folder display name. */
  fileName: string;
  /** True when opened via Manage access rather than Share. */
  focusAccess?: boolean;
  /** Draft email or recipient input text. */
  emailDraft: string;
  /** Selected role for newly invited recipients. */
  inviteRole: Exclude<DriveRole, "owner">;
  /** Whether to notify added people via email. */
  notifyPeople: boolean;
  /** Optional message sent when `notifyPeople` is enabled. */
  messageDraft: string;
  /** Pending access proposals requesting permission on this file. */
  pendingProposals: readonly DriveAccessProposal[];
  /** Current collaborators with access. */
  collaborators: readonly DriveCollaborator[];
  /** General link access state (Restricted vs Anyone with the link). */
  generalAccess: DriveGeneralAccess;
  /** Role granted to anyone with the link when `generalAccess` is `anyone`. */
  linkRole: Exclude<DriveRole, "owner">;
  /** Which M3 role/access sheet menu is currently open. */
  activeMenu: DriveShareMenuState;
  /** Closes the Share screen. */
  onClose: () => void;
  /** Copies the share link. */
  onCopyLink: () => void;
  /** Submits the share invitation (top-bar Send button only). */
  onSubmitInvite: () => void;
  /** Updates the recipient email draft. */
  onEmailDraftChange: (value: string) => void;
  /** Toggles Notify people switch. */
  onToggleNotify: (next: boolean) => void;
  /** Updates the optional notification message. */
  onMessageDraftChange: (value: string) => void;
  /** Opens or closes an M3 role or general access menu sheet. */
  onMenuChange: (menu: DriveShareMenuState) => void;
  /** Selects the role for new invites. */
  onSelectInviteRole: (role: Exclude<DriveRole, "owner">) => void;
  /** Updates or removes an existing collaborator's role. */
  onChangeCollaboratorRole: (collaboratorId: string, role: Exclude<DriveRole, "owner"> | "remove") => void;
  /** Changes general access between Restricted and Anyone with the link. */
  onChangeGeneralAccess: (access: DriveGeneralAccess) => void;
  /** Changes the role for Anyone with the link. */
  onChangeLinkRole: (role: Exclude<DriveRole, "owner">) => void;
  /** Approves or denies a pending access proposal. */
  onResolveProposal: (proposalId: string, decision: "approve" | "deny") => void;
};

type ShareMenuSheetProps = {
  activeMenu: DriveShareMenuState;
  inviteRole: Exclude<DriveRole, "owner">;
  collaborators: readonly DriveCollaborator[];
  generalAccess: DriveGeneralAccess;
  linkRole: Exclude<DriveRole, "owner">;
  onClose: () => void;
  onSelectInviteRole: (role: Exclude<DriveRole, "owner">) => void;
  onChangeCollaboratorRole: (collaboratorId: string, role: Exclude<DriveRole, "owner"> | "remove") => void;
  onChangeGeneralAccess: (access: DriveGeneralAccess) => void;
  onChangeLinkRole: (role: Exclude<DriveRole, "owner">) => void;
};

function DriveShareMenuSheet({
  activeMenu,
  inviteRole,
  collaborators,
  generalAccess,
  linkRole,
  onClose,
  onSelectInviteRole,
  onChangeCollaboratorRole,
  onChangeGeneralAccess,
  onChangeLinkRole,
}: ShareMenuSheetProps) {
  const focusDialog = useCallback((node: HTMLDivElement | null) => {
    node?.focus();
  }, []);

  if (!activeMenu) return null;
  const collaborator = activeMenu.kind === "collabRole"
    ? collaborators.find((entry) => entry.id === activeMenu.collaboratorId)
    : undefined;
  if (activeMenu.kind === "collabRole" && !collaborator) return null;

  const title = activeMenu.kind === "newRole"
    ? "Role"
    : activeMenu.kind === "collabRole"
      ? (collaborator?.name ?? "Role")
      : activeMenu.kind === "generalAccess"
        ? "General access"
        : "Anyone with the link";

  return (
    <div
      role="presentation"
      onClick={onClose}
      onKeyDown={(event) => {
        if (event.key === "Escape") {
          event.stopPropagation();
          onClose();
        }
      }}
      className="absolute inset-0 z-dialog flex flex-col justify-end bg-foreground/35 dark:bg-background/60"
    >
      <div
        ref={focusDialog}
        tabIndex={-1}
        role="dialog"
        aria-modal="true"
        aria-label={title}
        onClick={(event) => event.stopPropagation()}
        className="flex max-h-5/6 flex-col overflow-y-auto rounded-t-panel bg-drive-bg pt-2.5 pb-[max(--spacing(4.5),var(--alpha-safe-bottom))] text-drive-fg shadow-lift outline-none dark:shadow-lift-dark"
      >
        <div aria-hidden className="mx-auto mb-2.5 h-1 w-9 shrink-0 rounded-full bg-drive-border" />
        <h2 className="px-5 pt-1 pb-3 text-center text-md font-semibold">{title}</h2>
        {activeMenu.kind === "newRole" ? ROLE_OPTIONS.map((option) => (
          <button
            key={option.role}
            type="button"
            onClick={() => onSelectInviteRole(option.role)}
            className={cn(sheetRow, inviteRole === option.role && "bg-drive-active-pill/45 font-semibold text-drive-accent")}
          >
            <span className="flex-1">{option.label}</span>
            {inviteRole === option.role ? <Check aria-hidden className="size-4.5" /> : null}
          </button>
        )) : null}
        {activeMenu.kind === "collabRole" && collaborator ? (
          <>
            {ROLE_OPTIONS.map((option) => (
              <button
                key={option.role}
                type="button"
                onClick={() => onChangeCollaboratorRole(collaborator.id, option.role)}
                className={cn(sheetRow, collaborator.role === option.role && "bg-drive-active-pill/45 font-semibold text-drive-accent")}
              >
                <span className="flex-1">{option.label}</span>
                {collaborator.role === option.role ? <Check aria-hidden className="size-4.5" /> : null}
              </button>
            ))}
            <button
              type="button"
              onClick={() => onChangeCollaboratorRole(collaborator.id, "remove")}
              className={cn(sheetRow, "text-drive-danger")}
            >
              <Trash2 aria-hidden className="size-5 shrink-0" />
              <span>Remove access</span>
            </button>
          </>
        ) : null}
        {activeMenu.kind === "generalAccess" ? (
          <>
            <button
              type="button"
              onClick={() => onChangeGeneralAccess("restricted")}
              className={cn(sheetRow, generalAccess === "restricted" && "bg-drive-active-pill/45 font-semibold text-drive-accent")}
            >
              <span className="flex-1">Restricted</span>
              {generalAccess === "restricted" ? <Check aria-hidden className="size-4.5" /> : null}
            </button>
            <button
              type="button"
              onClick={() => onChangeGeneralAccess("anyone")}
              className={cn(sheetRow, generalAccess === "anyone" && "bg-drive-active-pill/45 font-semibold text-drive-accent")}
            >
              <span className="flex-1">Anyone with the link</span>
              {generalAccess === "anyone" ? <Check aria-hidden className="size-4.5" /> : null}
            </button>
          </>
        ) : null}
        {activeMenu.kind === "linkRole" ? ROLE_OPTIONS.map((option) => (
          <button
            key={option.role}
            type="button"
            onClick={() => onChangeLinkRole(option.role)}
            className={cn(sheetRow, linkRole === option.role && "bg-drive-active-pill/45 font-semibold text-drive-accent")}
          >
            <span className="flex-1">{option.label}</span>
            {linkRole === option.role ? <Check aria-hidden className="size-4.5" /> : null}
          </button>
        )) : null}
      </div>
    </div>
  );
}

/**
 * Unified single-screen Google Drive Share & Manage Access screen with M3 role menus, M3 Notify switch,
 * pending access requests, collaborators, general access, and Copy link (zero native selects or checkboxes).
 */
export function DriveShareScreen({
  fileName,
  focusAccess = false,
  emailDraft,
  inviteRole,
  notifyPeople,
  messageDraft,
  pendingProposals,
  collaborators,
  generalAccess,
  linkRole,
  activeMenu,
  onClose,
  onCopyLink,
  onSubmitInvite,
  onEmailDraftChange,
  onToggleNotify,
  onMessageDraftChange,
  onMenuChange,
  onSelectInviteRole,
  onChangeCollaboratorRole,
  onChangeGeneralAccess,
  onChangeLinkRole,
  onResolveProposal,
}: DriveShareScreenProps) {
  return (
    <div data-alpha-covers-assistant="" className="absolute inset-0 z-sheet flex flex-col overflow-hidden bg-drive-bg text-drive-fg">
      <header className="flex min-h-14 shrink-0 items-center gap-1 px-1.5 pt-[max(--spacing(3),var(--alpha-safe-top))] pb-1">
        <button type="button" onClick={onClose} aria-label="Back" className={cn(focusRing, "inline-flex size-11 items-center justify-center rounded-full hover:bg-drive-fg/8")}>
          <ArrowLeft aria-hidden className="size-5.5" />
        </button>
        <h2 className="min-w-0 flex-1 truncate pl-1 font-sans text-date font-medium">
          {focusAccess ? "Manage access" : `Share "${fileName}"`}
        </h2>
        <button type="button" onClick={onCopyLink} aria-label="Copy link" className={cn(focusRing, "inline-flex size-11 items-center justify-center rounded-full hover:bg-drive-fg/8")}>
          <Link2 aria-hidden className="size-5" />
        </button>
        <button type="button" onClick={onSubmitInvite} aria-label="Send" className={cn(focusRing, "inline-flex size-11 items-center justify-center rounded-full text-drive-accent hover:bg-drive-accent/10")}>
          <Send aria-hidden className="size-5" />
        </button>
      </header>

      <div className="min-h-0 flex-1 overflow-y-auto pb-8">
        <div className="flex flex-col gap-3.5 px-4 py-3.5">
          <form
            onSubmit={(event) => {
              event.preventDefault();
              onSubmitInvite();
            }}
            className="flex items-center gap-2"
          >
            <input
              type="email"
              aria-label="Add people or groups"
              placeholder="Add people or groups"
              value={emailDraft}
              onChange={(event) => onEmailDraftChange(event.target.value)}
              className="min-h-11.5 min-w-0 flex-1 rounded-md border border-drive-border bg-transparent px-3.5 text-base text-drive-fg outline-none placeholder:text-drive-muted focus:border-drive-accent"
            />
            <button type="button" onClick={() => onMenuChange({ kind: "newRole" })} className={rolePill}>
              <span>{roleLabel(inviteRole)}</span>
              <ChevronDown aria-hidden className="size-3.5 text-drive-muted" />
            </button>
          </form>

          <div className="flex items-center justify-between">
            <span className="text-sm text-drive-fg">Notify people</span>
            <Switch checked={notifyPeople} onCheckedChange={onToggleNotify} aria-label="Notify people" />
          </div>

          {notifyPeople ? (
            <textarea
              rows={2}
              aria-label="Share message"
              placeholder="Message"
              value={messageDraft}
              onChange={(event) => onMessageDraftChange(event.target.value)}
              className="w-full rounded-md border border-drive-border bg-transparent px-3.5 py-2 text-base text-drive-fg outline-none placeholder:text-drive-muted focus:border-drive-accent"
            />
          ) : null}

          {pendingProposals.length > 0 ? (
            <>
              <div className="my-0.5 h-px bg-drive-border" />
              <div className="text-meta font-semibold text-drive-muted">Pending requests</div>
              {pendingProposals.map((proposal) => (
                <div key={proposal.id} className="flex flex-col gap-2.5 rounded-list-icon border border-drive-border bg-drive-surface-low p-3.5">
                  <div className="flex items-center gap-2.5">
                    <Avatar name={proposal.name} src={proposal.avatarUrl} size="sm" className="bg-drive-accent text-drive-on-accent" />
                    <div className="min-w-0 flex-1">
                      <div className="text-sm text-drive-fg">
                        <strong className="font-semibold">{proposal.name}</strong> requested {roleLabel(proposal.requestedRole)}
                      </div>
                      <div className="truncate text-xs text-drive-muted">{proposal.email}</div>
                    </div>
                  </div>
                  {proposal.message ? <div className="text-meta text-drive-muted">{proposal.message}</div> : null}
                  <div className="flex items-center justify-end gap-2">
                    <button
                      type="button"
                      onClick={() => onResolveProposal(proposal.id, "deny")}
                      className={cn(focusRing, "min-h-9 rounded-full px-3 text-meta font-semibold text-drive-accent hover:bg-drive-accent/10")}
                    >
                      Deny
                    </button>
                    <button
                      type="button"
                      onClick={() => onResolveProposal(proposal.id, "approve")}
                      className={cn(focusRing, "inline-flex min-h-8.5 items-center justify-center rounded-full bg-drive-accent px-4 text-meta font-semibold text-drive-on-accent")}
                    >
                      Approve
                    </button>
                  </div>
                </div>
              ))}
            </>
          ) : null}

          <div className="my-0.5 h-px bg-drive-border" />
          <div className="text-meta font-semibold text-drive-muted">People with access</div>
          {collaborators.map((person) => (
            <div key={person.id} className="flex items-center gap-3 py-1">
              <Avatar name={person.name} src={person.avatarUrl} size="sm" className="bg-drive-accent text-drive-on-accent" />
              <div className="min-w-0 flex-1">
                <div className="truncate text-subject font-medium">{person.name}</div>
                <div className="truncate text-xs text-drive-muted">{person.email}</div>
              </div>
              {person.role === "owner" ? (
                <span className="text-fine text-drive-muted">Owner</span>
              ) : (
                <button type="button" onClick={() => onMenuChange({ kind: "collabRole", collaboratorId: person.id })} className={rolePill}>
                  <span>{roleLabel(person.role)}</span>
                  <ChevronDown aria-hidden className="size-3.5 text-drive-muted" />
                </button>
              )}
            </div>
          ))}

          <div className="my-0.5 h-px bg-drive-border" />
          <div className="text-meta font-semibold text-drive-muted">General access</div>
          <div className="flex items-center gap-3">
            <span className="inline-flex size-11 shrink-0 items-center justify-center rounded-full bg-drive-surface text-drive-fg">
              {generalAccess === "anyone" ? <Globe aria-hidden className="size-5" /> : <Lock aria-hidden className="size-5" />}
            </span>
            <div className="min-w-0 flex-1">
              <button type="button" onClick={() => onMenuChange({ kind: "generalAccess" })} className={rolePill}>
                <span>{generalAccess === "anyone" ? "Anyone with the link" : "Restricted"}</span>
                <ChevronDown aria-hidden className="size-3.5 text-drive-muted" />
              </button>
              <div className="mt-1 text-xs text-drive-muted">
                {generalAccess === "anyone" ? "Anyone on the internet with the link can open" : "Only people with access can open"}
              </div>
            </div>
          </div>
          {generalAccess === "anyone" ? (
            <div className="flex items-center justify-between pl-14">
              <span className="text-snippet text-drive-fg">Link role</span>
              <button type="button" onClick={() => onMenuChange({ kind: "linkRole" })} className={rolePill}>
                <span>{roleLabel(linkRole)}</span>
                <ChevronDown aria-hidden className="size-3.5 text-drive-muted" />
              </button>
            </div>
          ) : null}

          <button
            type="button"
            onClick={onCopyLink}
            className={cn(focusRing, "mt-1 inline-flex min-h-9 items-center justify-center gap-1.5 self-start rounded-full border border-drive-border bg-drive-bg px-4 text-meta font-semibold text-drive-fg hover:bg-drive-surface")}
          >
            <Link2 aria-hidden className="size-3.5" />
            <span>Copy link</span>
          </button>
        </div>
      </div>

      <DriveShareMenuSheet
        activeMenu={activeMenu}
        inviteRole={inviteRole}
        collaborators={collaborators}
        generalAccess={generalAccess}
        linkRole={linkRole}
        onClose={() => onMenuChange(null)}
        onSelectInviteRole={onSelectInviteRole}
        onChangeCollaboratorRole={onChangeCollaboratorRole}
        onChangeGeneralAccess={onChangeGeneralAccess}
        onChangeLinkRole={onChangeLinkRole}
      />
    </div>
  );
}

export type DriveDetailsScreenProps = {
  /** Metadata and activity payload for the selected file or folder. */
  details: DriveFileDetails;
  /** Closes the Details & activity screen. */
  onClose: () => void;
  /** Opens Manage access for the file. */
  onManageAccess: () => void;
  /** Updates the editable file description. */
  onDescriptionChange: (description: string) => void;
};

/** Single-page scrolling Details & Activity screen (zero tabs) with preview, collaborators, metadata, editable description, and activity log. */
export function DriveDetailsScreen({ details, onClose, onManageAccess, onDescriptionChange }: DriveDetailsScreenProps) {
  const fields: readonly [string, string][] = [
    ["Type", details.typeLabel],
    ["Size", details.sizeLabel],
    ["Storage used", details.storageUsedLabel],
    ["Location", details.locationLabel],
    ["Owner", details.ownerName],
    ["Modified", details.modifiedLabel],
    ["Opened", details.openedLabel],
    ["Created", details.createdLabel],
  ];

  return (
    <div data-alpha-covers-assistant="" className="absolute inset-0 z-sheet flex flex-col overflow-hidden bg-drive-bg text-drive-fg">
      <header className="flex min-h-14 shrink-0 items-center gap-1 px-1.5 pt-[max(--spacing(3),var(--alpha-safe-top))] pb-1">
        <button type="button" onClick={onClose} aria-label="Back" className={cn(focusRing, "inline-flex size-11 items-center justify-center rounded-full hover:bg-drive-fg/8")}>
          <ArrowLeft aria-hidden className="size-5.5" />
        </button>
        <h2 className="min-w-0 flex-1 truncate pl-1 font-sans text-date font-medium">{details.name}</h2>
      </header>

      <div className="min-h-0 flex-1 overflow-y-auto pb-8">
        <div className="flex flex-col gap-3.5 px-4 py-3.5">
          <div className="h-34 overflow-hidden rounded-lg border border-drive-border">
            <DriveFilePreviewThumb kind={details.kind} name={details.name} thumbnailUrl={details.thumbnailUrl} />
          </div>
          <div>
            <div className="mb-1.5 text-xs text-drive-muted">Who has access</div>
            <div className="flex flex-wrap items-center gap-1.5">
              {details.collaborators.map((person) => (
                <Avatar key={person.id} name={person.name} src={person.avatarUrl} size="sm" className="bg-drive-accent text-drive-on-accent" />
              ))}
              <button
                type="button"
                onClick={onManageAccess}
                className={cn(focusRing, "min-h-9 rounded-full px-3 text-meta font-semibold text-drive-accent hover:bg-drive-accent/10")}
              >
                Manage access
              </button>
            </div>
          </div>

          <div className="my-0.5 h-px bg-drive-border" />
          <div className="text-meta font-semibold text-drive-muted">File details</div>
          <div className="flex flex-col divide-y divide-drive-border/40">
            {fields.map(([label, value]) => (
              <div key={label} className="flex flex-col gap-0.5 py-2">
                <span className="text-xs text-drive-muted">{label}</span>
                <span className="text-subject text-drive-fg">{value}</span>
              </div>
            ))}
            <div className="flex flex-col gap-1 py-2">
              <label htmlFor="drive-details-description" className="text-xs text-drive-muted">
                Description
              </label>
              <input
                id="drive-details-description"
                type="text"
                placeholder="Add a description"
                value={details.description}
                onChange={(event) => onDescriptionChange(event.target.value)}
                className="min-h-9.5 rounded-md border border-drive-border bg-transparent px-3 text-sm text-drive-fg outline-none placeholder:text-drive-muted focus:border-drive-accent"
              />
            </div>
          </div>

          <div className="my-0.5 h-px bg-drive-border" />
          <div className="text-meta font-semibold text-drive-muted">Activity</div>
          {details.activity.length === 0 ? (
            <div className="text-sm text-drive-muted">No recent activity</div>
          ) : (
            <div className="flex flex-col gap-2">
              {details.activity.map((entry) => (
                <div key={entry.id} className="rounded-list-icon border border-drive-border bg-drive-surface-low p-3">
                  <div className="text-sm text-drive-fg">
                    <strong className="font-semibold">{entry.actor}</strong> {entry.text}
                  </div>
                  <div className="text-xs text-drive-muted">{entry.time}</div>
                </div>
              ))}
            </div>
          )}
        </div>
      </div>
    </div>
  );
}

export type DriveMovePickerProps = {
  /** Picker mode: moving items or adding a shortcut. */
  mode: "move" | "shortcut";
  /** Current folder heading (e.g. "My Drive", "Shared drives", or subfolder name). */
  title: string;
  /** Active root tab when at depth 0. */
  rootTab: DriveFilesSubTab;
  /** True when navigated inside a subfolder (hides root tabs). */
  inSubfolder: boolean;
  /** Child folders selectable in the current location. */
  folders: readonly DriveItemSummary[];
  /** Disables the confirm button when the current container cannot accept items. */
  canConfirm: boolean;
  /** Navigates up one level or cancels at root. */
  onBack: () => void;
  /** Switches between My Drive and Shared drives at root. */
  onSelectRootTab: (tab: DriveFilesSubTab) => void;
  /** Opens a subfolder inside the picker. */
  onEnterFolder: (folder: DriveItemSummary) => void;
  /** Opens the New folder dialog in the current picker location. */
  onCreateFolder?: () => void;
  /** Cancels the move or shortcut operation. */
  onCancel: () => void;
  /** Confirms moving or adding shortcut here. */
  onConfirm: () => void;
};

/** Full-screen Move / Add shortcut folder picker scoped strictly to My Drive and Shared drives. */
export function DriveMovePicker({
  mode,
  title,
  rootTab,
  inSubfolder,
  folders,
  canConfirm,
  onBack,
  onSelectRootTab,
  onEnterFolder,
  onCreateFolder,
  onCancel,
  onConfirm,
}: DriveMovePickerProps) {
  return (
    <div data-alpha-covers-assistant="" className="absolute inset-0 z-sheet flex flex-col overflow-hidden bg-drive-bg text-drive-fg">
      <header className="flex min-h-14 shrink-0 items-center gap-1 px-1.5 pt-[max(--spacing(3),var(--alpha-safe-top))] pb-1">
        <button type="button" onClick={onBack} aria-label="Back" className={cn(focusRing, "inline-flex size-11 items-center justify-center rounded-full hover:bg-drive-fg/8")}>
          <ArrowLeft aria-hidden className="size-5.5" />
        </button>
        <h2 className="min-w-0 flex-1 truncate pl-1 font-sans text-date font-medium">{title}</h2>
        {onCreateFolder ? (
          <button type="button" onClick={onCreateFolder} aria-label="New folder" className={cn(focusRing, "inline-flex size-11 items-center justify-center rounded-full hover:bg-drive-fg/8")}>
            <FolderPlus aria-hidden className="size-5" />
          </button>
        ) : null}
      </header>

      {!inSubfolder ? (
        <DriveSubTabs
          tabs={[
            { id: "myDrive", label: "My Drive" },
            { id: "sharedDrives", label: "Shared drives" },
          ]}
          active={rootTab}
          onSelect={onSelectRootTab}
          ariaLabel="Move destination"
        />
      ) : null}

      <div className="min-h-0 flex-1 overflow-y-auto pb-4">
        {folders.length === 0 ? (
          <DriveEmptyView icon={<DriveFileTypeIcon kind="folder" className="size-10" />} title="No subfolders" />
        ) : (
          folders.map((folder) => (
            <button key={folder.id} type="button" onClick={() => onEnterFolder(folder)} className={sheetRow}>
              <DriveFileTypeIcon kind={folder.kind} shared={folder.shared} className="size-5" />
              <span className="min-w-0 flex-1 truncate">{folder.name}</span>
              <ChevronRight aria-hidden className="size-4 shrink-0 text-drive-muted" />
            </button>
          ))
        )}
      </div>

      <footer className="flex shrink-0 items-center justify-end gap-2 border-t border-drive-border bg-drive-bg px-4 pt-3 pb-[max(--spacing(3.5),var(--alpha-safe-bottom))]">
        <button
          type="button"
          onClick={onCancel}
          className={cn(focusRing, "min-h-9 rounded-full px-3 text-meta font-semibold text-drive-accent hover:bg-drive-accent/10")}
        >
          Cancel
        </button>
        <button
          type="button"
          disabled={!canConfirm}
          onClick={onConfirm}
          className={cn(focusRing, "inline-flex min-h-10 items-center justify-center rounded-full bg-drive-accent px-5 text-sm font-semibold text-drive-on-accent disabled:opacity-45")}
        >
          {mode === "shortcut" ? "Add here" : "Move here"}
        </button>
      </footer>
    </div>
  );
}
