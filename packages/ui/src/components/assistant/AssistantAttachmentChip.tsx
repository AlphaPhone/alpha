import { File, FileText, Globe, Image as ImageIcon, Mail, X } from "lucide-react";
import { cn, focusRing } from "../../lib/cn.ts";

export type AssistantAttachment = {
  /** Keeps the attachment in place while others come and go. */
  id: string;
  /** A photo or a file picked by the owner, the mail open in Inbox, a transcript, or a Browser page attached via Ask. */
  kind: "image" | "file" | "mail" | "transcript" | "page";
  /** What the owner calls it: the file name, the mail's subject, the transcript's title, or the page title and host. */
  name: string;
  /** The picture of an image. */
  src?: string;
};

export type AssistantAttachmentChipProps = {
  /** What is attached. */
  attachment: AssistantAttachment;
  /** Takes it off the message about to be sent; the remove control is shown only with it. */
  onRemove?: () => void;
  /** Opens an image over the conversation; an image is pressed only with it. */
  onPreview?: () => void;
};

const icons = { image: ImageIcon, file: File, mail: Mail, transcript: FileText, page: Globe };
const press = cn(focusRing, "relative flex min-h-10.5 min-w-0 items-center gap-1.5 rounded-action px-2.5 py-1 text-left");

/** One attachment: a rounded photo thumbnail tile for images with a picture, or a pill with an icon and name, with controls to preview or remove it. */
export function AssistantAttachmentChip({ attachment, onRemove, onPreview }: AssistantAttachmentChipProps) {
  if (attachment.kind === "image" && attachment.src) {
    const thumb = <img src={attachment.src} alt="" decoding="async" className="size-full object-cover" />;
    return (
      <span className="relative inline-flex size-14 shrink-0">
        <span className="sr-only">{attachment.name}</span>
        {onPreview ? (
          <button
            type="button"
            aria-label={`Preview ${attachment.name}`}
            onClick={onPreview}
            data-story='spec/app/assistant/attachments.md, "Story: See what I sent"'
            data-quint="preview"
            className={cn(focusRing, "relative block size-14 overflow-hidden rounded-action border border-border bg-secondary transition-opacity duration-fast ease-standard motion-reduce:transition-none hover:opacity-90")}
          >
            {thumb}
          </button>
        ) : (
          <span className="block size-14 overflow-hidden rounded-action border border-border bg-secondary">{thumb}</span>
        )}
        {onRemove ? (
          <button
            type="button"
            aria-label={`Remove ${attachment.name}`}
            onClick={onRemove}
            className={cn(focusRing, "absolute -top-1.5 -right-1.5 flex size-6 items-center justify-center rounded-full border border-border bg-background/95 text-foreground shadow-sm transition-colors duration-fast ease-standard motion-reduce:transition-none hover:bg-accent after:absolute after:-inset-2 after:content-['']")}
          >
            <X aria-hidden className="size-3.5" />
          </button>
        ) : null}
      </span>
    );
  }
  const Icon = icons[attachment.kind];
  const face = <Icon aria-hidden className="size-4 shrink-0" />;
  const label = <span className="truncate text-base">{attachment.name}</span>;
  return (
    <span className="inline-flex max-w-full min-w-0 items-center overflow-hidden rounded-action border border-border bg-secondary text-secondary-foreground">
      {onPreview && attachment.kind === "image" ? (
        <button type="button" aria-label={`Preview ${attachment.name}`} onClick={onPreview}
          data-story='spec/app/assistant/attachments.md, "Story: See what I sent"' data-quint="preview"
          className={cn(press, "transition-colors duration-fast ease-standard motion-reduce:transition-none hover:bg-accent")}>{face}{label}</button>
      ) : (
        <span className={cn("flex min-h-10.5 min-w-0 items-center gap-1.5 py-1 pl-2.5", onRemove ? attachment.kind !== "file" && "pr-1" : "pr-2.5")}>{face}{label}</span>
      )}
      {onRemove ? (
        <button type="button" aria-label={`Remove ${attachment.name}`} onClick={onRemove} className={cn(focusRing, "relative flex h-10.5 min-w-11 shrink-0 items-center justify-center transition-colors duration-fast ease-standard motion-reduce:transition-none hover:bg-accent")}>
          <X aria-hidden className="size-4" />
        </button>
      ) : null}
    </span>
  );
}
