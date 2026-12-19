import { CalendarGlyph, DriveGlyph } from "@repo/ui";
import { Camera, Clock, Folder, Globe, Hash, Image, ListChecks, type LucideIcon, Mail, MapPin, MessageCircle, MessageSquare, Phone, Send, Settings, StickyNote, UserRound, Wallet, Workflow } from "lucide-react";
import type { ComponentType } from "react";
import type { View } from "../../gen/app__shell.ts";

type ViewIcon = LucideIcon | ComponentType<{ className?: string }>;

export const views = {
  Phone: { label: "Phone", icon: Phone },
  Messages: { label: "Messages", icon: MessageSquare },
  Inbox: { label: "Inbox", icon: Mail },
  Telegram: { label: "Telegram", icon: Send },
  Slack: { label: "Slack", icon: Hash },
  Signal: { label: "Signal", icon: MessageCircle },
  Calendar: { label: "Calendar", icon: CalendarGlyph },
  Clock: { label: "Clock", icon: Clock },
  Reminders: { label: "Reminders", icon: ListChecks },
  Browser: { label: "Browser", icon: Globe },
  Camera: { label: "Camera", icon: Camera },
  Photos: { label: "Photos", icon: Image },
  Maps: { label: "Maps", icon: MapPin },
  Notes: { label: "Notes", icon: StickyNote },
  Contacts: { label: "Contacts", icon: UserRound },
  Files: { label: "Files", icon: Folder },
  Drive: { label: "Drive", icon: DriveGlyph },
  Workflows: { label: "Workflows", icon: Workflow },
  Wallet: { label: "Wallet", icon: Wallet },
  Settings: { label: "Settings", icon: Settings },
} satisfies Record<View, { label: string; icon: ViewIcon }>;

const commsViews = new Set<View>(["Phone", "Messages", "Contacts"]);
const ownHeader = new Set<View>(["Browser", "Calendar", "Camera", "Clock", "Drive", "Inbox", "Photos", "Files", "Maps", "Notes", "Reminders", "Settings", "Workflows", "Telegram", "Slack", "Signal", ...commsViews]);

/** Whether the app shares the conversation stage with Ask Alpha. */
export const isCommsView = (view: View | undefined) => view !== undefined && commsViews.has(view);

/** Whether an area's own chrome includes Back and the view's title or search. */
export const viewHasHeader = (view: View) => ownHeader.has(view);
