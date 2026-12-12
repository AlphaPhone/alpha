import type { ComponentProps } from "react";
import { cn } from "../../lib/cn.ts";
import type { DriveFileKind } from "./driveTypes.ts";

export type DriveBrandIconProps = Omit<ComponentProps<"svg">, "viewBox" | "children">;

/** Official multicolor Google Drive brand mark rendered strictly with semantic design tokens. */
export function DriveBrandIcon({ className, ...props }: DriveBrandIconProps) {
  return (
    <svg aria-hidden viewBox="0 0 87.3 78" className={cn("size-6 shrink-0", className)} {...props}>
      <path className="fill-drive-brand-blue" d="M6.6 66.85l3.85 6.65c.8 1.4 1.95 2.5 3.3 3.3l13.75-23.8H0c0 1.55.4 3.1 1.2 4.5l5.4 9.35z" />
      <path className="fill-drive-brand-green" d="M43.65 25L29.9 1.2c-1.35.8-2.5 1.9-3.3 3.3L1.2 48.5A9.06 9.06 0 0 0 0 53h27.5L43.65 25z" />
      <path className="fill-drive-brand-red" d="M73.55 76.8c1.35-.8 2.5-1.9 3.3-3.3l1.6-2.75 7.65-13.25c.8-1.4 1.2-2.95 1.2-4.5H59.8l5.85 11.5 7.9 12.3z" />
      <path className="fill-drive-brand-green-dark" d="M43.65 25L57.4 1.2c-1.35-.8-2.9-1.2-4.5-1.2H34.4c-1.6 0-3.15.45-4.5 1.2L43.65 25z" />
      <path className="fill-drive-brand-blue-light" d="M59.8 53H27.5L13.75 76.8c1.35.8 2.9 1.2 4.5 1.2h50.8c1.6 0 3.15-.45 4.5-1.2L59.8 53z" />
      <path className="fill-drive-brand-yellow" d="M73.4 26.5l-12.7-22c-.8-1.4-1.95-2.5-3.3-3.3L43.65 25 59.8 53h27.45c0-1.55-.4-3.1-1.2-4.5l-12.65-22z" />
    </svg>
  );
}

export type DriveFileTypeIconProps = Omit<ComponentProps<"svg">, "viewBox" | "children"> & {
  /** Drive file or container kind. */
  kind: DriveFileKind;
  /** Renders the shared folder silhouette when true on folders. */
  shared?: boolean;
};

/** Official multicolor Google Workspace and Drive file-type inline SVG icons. */
export function DriveFileTypeIcon({ kind, shared = false, className, ...props }: DriveFileTypeIconProps) {
  const cls = cn("size-6 shrink-0", className);
  if (kind === "folder" || kind === "sharedDrive") {
    const showShared = shared || kind === "sharedDrive";
    return (
      <svg aria-hidden viewBox="0 0 24 24" className={cls} {...props}>
        <path className="fill-drive-folder" d="M3.5 5A1.5 1.5 0 0 0 2 6.5v11A1.5 1.5 0 0 0 3.5 19h17a1.5 1.5 0 0 0 1.5-1.5V9a1.5 1.5 0 0 0-1.5-1.5h-8.1l-2-2A1.5 1.5 0 0 0 9.35 5H3.5z" />
        {showShared ? (
          <>
            <circle cx="15.5" cy="12" r="1.7" className="fill-drive-icon-fg" />
            <path className="fill-drive-icon-fg" d="M12.5 16.8c0-1.5 1.3-2.5 3-2.5s3 1 3 2.5H12.5z" />
          </>
        ) : null}
      </svg>
    );
  }
  if (kind === "gdoc") {
    return (
      <svg aria-hidden viewBox="0 0 24 24" className={cls} {...props}>
        <path className="fill-drive-doc" d="M6 2a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8l-6-6H6z" />
        <path className="fill-drive-doc-fold" d="M14 2v6h6l-6-6z" />
        <rect x="7.5" y="11" width="9" height="1.6" rx="0.8" className="fill-drive-icon-fg" />
        <rect x="7.5" y="14.2" width="9" height="1.6" rx="0.8" className="fill-drive-icon-fg" />
        <rect x="7.5" y="17.4" width="6" height="1.6" rx="0.8" className="fill-drive-icon-fg" />
      </svg>
    );
  }
  if (kind === "gsheet") {
    return (
      <svg aria-hidden viewBox="0 0 24 24" className={cls} {...props}>
        <path className="fill-drive-sheet" d="M6 2a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8l-6-6H6z" />
        <path className="fill-drive-sheet-fold" d="M14 2v6h6l-6-6z" />
        <path fill="none" className="stroke-drive-icon-fg" strokeWidth="1.4" d="M7.5 11.2h9v7.2h-9zM7.5 14.8h9M11.6 11.2v7.2" />
      </svg>
    );
  }
  if (kind === "gslide") {
    return (
      <svg aria-hidden viewBox="0 0 24 24" className={cls} {...props}>
        <path className="fill-drive-slide" d="M6 2a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8l-6-6H6z" />
        <path className="fill-drive-slide-fold" d="M14 2v6h6l-6-6z" />
        <rect x="7.2" y="11.2" width="9.6" height="6.8" rx="1" fill="none" className="stroke-drive-icon-fg" strokeWidth="1.5" />
        <rect x="9.2" y="13.2" width="5.6" height="2.8" rx="0.5" className="fill-drive-icon-fg" />
      </svg>
    );
  }
  if (kind === "gpdf") {
    return (
      <svg aria-hidden viewBox="0 0 24 24" className={cls} {...props}>
        <rect x="3" y="3" width="18" height="18" rx="3" className="fill-drive-brand-red" />
        <text x="12" y="14.8" textAnchor="middle" className="fill-drive-icon-fg font-sans font-bold" fontSize="6.8" letterSpacing="0.2">PDF</text>
      </svg>
    );
  }
  if (kind === "gimage") {
    return (
      <svg aria-hidden viewBox="0 0 24 24" className={cls} {...props}>
        <rect x="3" y="3" width="18" height="18" rx="3" className="fill-drive-brand-red" />
        <circle cx="8.8" cy="8.8" r="1.8" className="fill-drive-icon-fg" />
        <path className="fill-drive-icon-fg" d="M5.5 17.5 10 12.2l3 3.4 2.4-2.6 3.1 4.5H5.5z" />
      </svg>
    );
  }
  if (kind === "gvideo") {
    return (
      <svg aria-hidden viewBox="0 0 24 24" className={cls} {...props}>
        <rect x="3" y="4" width="18" height="16" rx="3" className="fill-drive-brand-red" />
        <polygon points="10,8.5 16.5,12 10,15.5" className="fill-drive-icon-fg" />
      </svg>
    );
  }
  if (kind === "gaudio") {
    return (
      <svg aria-hidden viewBox="0 0 24 24" className={cls} {...props}>
        <rect x="3" y="3" width="18" height="18" rx="3" className="fill-drive-brand-red" />
        <path fill="none" className="stroke-drive-icon-fg" strokeWidth="1.8" strokeLinecap="round" d="M7.5 14v-2a4.5 4.5 0 0 1 9 0v2" />
        <rect x="6.5" y="13" width="2.4" height="4.2" rx="1" className="fill-drive-icon-fg" />
        <rect x="15.1" y="13" width="2.4" height="4.2" rx="1" className="fill-drive-icon-fg" />
      </svg>
    );
  }
  return (
    <svg aria-hidden viewBox="0 0 24 24" className={cls} {...props}>
      <path className="fill-drive-folder" d="M6 2a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8l-6-6H6z" />
      <path className="fill-drive-folder-fold" d="M14 2v6h6l-6-6z" />
      <path fill="none" className="stroke-drive-icon-fg" strokeWidth="1.6" strokeLinecap="round" strokeLinejoin="round" d="m10 12.2-2.2 2.3L10 16.8M14 12.2l2.2 2.3L14 16.8" />
    </svg>
  );
}

export type DriveFilePreviewThumbProps = {
  /** Drive file kind for fallback vector preview styling. */
  kind: DriveFileKind;
  /** Accessible name of the file when rendering an image thumbnail. */
  name: string;
  /** Optional real thumbnail image URL returned by Drive API. */
  thumbnailUrl?: string;
  /** Additional classes for the preview wrapper. */
  className?: string;
};

/** 16:10 or square file preview surface showing a real Drive thumbnail or a token-styled vector fallback. */
export function DriveFilePreviewThumb({ kind, name, thumbnailUrl, className }: DriveFilePreviewThumbProps) {
  if (thumbnailUrl) {
    return <img src={thumbnailUrl} alt={name} decoding="async" className={cn("size-full object-cover", className)} />;
  }
  if (kind === "gdoc") {
    return (
      <svg viewBox="0 0 160 100" preserveAspectRatio="xMidYMid slice" aria-hidden className={cn("block size-full", className)}>
        <rect width="160" height="100" className="fill-drive-thumb-doc" />
        <rect x="16" y="14" width="76" height="8" rx="3" className="fill-drive-doc/90" />
        <rect x="16" y="30" width="128" height="5" rx="2" className="fill-drive-muted/50" />
        <rect x="16" y="40" width="118" height="5" rx="2" className="fill-drive-muted/40" />
        <rect x="16" y="50" width="124" height="5" rx="2" className="fill-drive-muted/40" />
        <rect x="16" y="64" width="96" height="5" rx="2" className="fill-drive-muted/35" />
        <rect x="16" y="74" width="110" height="5" rx="2" className="fill-drive-muted/30" />
      </svg>
    );
  }
  if (kind === "gsheet") {
    return (
      <svg viewBox="0 0 160 100" preserveAspectRatio="xMidYMid slice" aria-hidden className={cn("block size-full", className)}>
        <rect width="160" height="100" className="fill-drive-thumb-doc" />
        <rect x="0" y="0" width="160" height="22" className="fill-drive-thumb-sheet-hdr" />
        <line x1="0" y1="22" x2="160" y2="22" className="stroke-drive-sheet" strokeWidth="1.2" />
        <line x1="0" y1="42" x2="160" y2="42" className="stroke-drive-border" />
        <line x1="0" y1="62" x2="160" y2="62" className="stroke-drive-border" />
        <line x1="0" y1="82" x2="160" y2="82" className="stroke-drive-border" />
        <line x1="56" y1="0" x2="56" y2="100" className="stroke-drive-border" />
        <line x1="108" y1="0" x2="108" y2="100" className="stroke-drive-border" />
        <rect x="8" y="8" width="38" height="6" rx="2" className="fill-drive-sheet" />
        <rect x="64" y="8" width="34" height="6" rx="2" className="fill-drive-sheet" />
        <rect x="116" y="8" width="32" height="6" rx="2" className="fill-drive-sheet" />
        <rect x="8" y="29" width="32" height="5" rx="2" className="fill-drive-muted/45" />
        <rect x="74" y="29" width="24" height="5" rx="2" className="fill-drive-muted/55" />
        <rect x="122" y="29" width="26" height="5" rx="2" className="fill-drive-sheet/80" />
      </svg>
    );
  }
  if (kind === "gslide") {
    return (
      <svg viewBox="0 0 160 100" preserveAspectRatio="xMidYMid slice" aria-hidden className={cn("block size-full", className)}>
        <rect width="160" height="100" className="fill-drive-slide-midnight" />
        <rect x="14" y="22" width="84" height="10" rx="3" className="fill-drive-icon-fg" />
        <rect x="14" y="38" width="58" height="5" rx="2" className="fill-drive-theater-accent" />
        <rect x="14" y="54" width="70" height="4" rx="2" className="fill-drive-theater-muted/60" />
        <rect x="14" y="64" width="60" height="4" rx="2" className="fill-drive-theater-muted/50" />
        <circle cx="126" cy="52" r="22" className="fill-drive-slide/22" />
        <circle cx="126" cy="52" r="12" className="fill-drive-slide/75" />
      </svg>
    );
  }
  if (kind === "gpdf") {
    return (
      <svg viewBox="0 0 160 100" preserveAspectRatio="xMidYMid slice" aria-hidden className={cn("block size-full", className)}>
        <rect width="160" height="100" className="fill-drive-thumb-pdf" />
        <rect x="16" y="14" width="128" height="16" rx="3" className="fill-drive-brand-red/18" />
        <rect x="22" y="19" width="62" height="6" rx="2" className="fill-drive-brand-red" />
        <rect x="16" y="38" width="128" height="4" rx="2" className="fill-drive-muted/50" />
        <rect x="16" y="48" width="114" height="4" rx="2" className="fill-drive-muted/40" />
        <rect x="16" y="60" width="56" height="28" rx="4" className="fill-drive-brand-red/16" />
        <rect x="80" y="60" width="64" height="28" rx="4" className="fill-drive-doc/16" />
      </svg>
    );
  }
  if (kind === "gvideo") {
    return (
      <svg viewBox="0 0 160 100" preserveAspectRatio="xMidYMid slice" aria-hidden className={cn("block size-full", className)}>
        <rect width="160" height="100" className="fill-drive-theater-surface" />
        <path d="M0 78 Q42 52 84 68 T160 58 L160 100 L0 100 Z" className="fill-drive-accent/35" />
        <circle cx="80" cy="50" r="20" className="fill-drive-theater-bg/75" />
        <polygon points="74,40 92,50 74,60" className="fill-drive-icon-fg" />
      </svg>
    );
  }
  if (kind === "gaudio") {
    return (
      <svg viewBox="0 0 160 100" preserveAspectRatio="xMidYMid slice" aria-hidden className={cn("block size-full", className)}>
        <rect width="160" height="100" className="fill-drive-thumb-audio" />
        <circle cx="80" cy="50" r="22" className="fill-drive-brand-red/16" />
        <path fill="none" className="stroke-drive-brand-red" strokeWidth="3" strokeLinecap="round" d="M68 54v-5a12 12 0 0 1 24 0v5" />
        <rect x="65" y="51" width="6" height="12" rx="2.5" className="fill-drive-brand-red" />
        <rect x="89" y="51" width="6" height="12" rx="2.5" className="fill-drive-brand-red" />
      </svg>
    );
  }
  if (kind === "gimage") {
    return (
      <svg viewBox="0 0 160 100" preserveAspectRatio="xMidYMid slice" aria-hidden className={cn("block size-full", className)}>
        <rect width="160" height="100" className="fill-drive-slide-midnight" />
        <rect x="44" y="14" width="72" height="72" rx="14" className="fill-drive-theater-pill stroke-drive-theater-muted" strokeWidth="2" />
        <rect x="52" y="22" width="56" height="56" rx="8" className="fill-drive-accent/40" />
        <circle cx="80" cy="50" r="14" className="fill-drive-theater-accent/85" />
      </svg>
    );
  }
  return (
    <svg viewBox="0 0 160 100" preserveAspectRatio="xMidYMid slice" aria-hidden className={cn("block size-full", className)}>
      <rect width="160" height="100" className="fill-drive-theater-surface" />
      <rect x="14" y="16" width="44" height="5" rx="2" className="fill-drive-theater-accent" />
      <rect x="14" y="28" width="98" height="4" rx="2" className="fill-drive-sheet-fold" />
      <rect x="24" y="39" width="84" height="4" rx="2" className="fill-drive-theater-fg/70" />
      <rect x="24" y="50" width="106" height="4" rx="2" className="fill-drive-theater-fg/65" />
      <rect x="14" y="64" width="64" height="4" rx="2" className="fill-drive-slide-fold" />
      <rect x="24" y="75" width="90" height="4" rx="2" className="fill-drive-theater-fg/60" />
    </svg>
  );
}
