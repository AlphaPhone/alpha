// spec/agent/index.md, "The agent is Alpha, made by Alpha Compute, with a system prompt"
import type { ScreenDescription } from "@elizaos/agent";
import type { AgentRuntimeLike } from "./types.ts";

export interface AlphaAppGuideSection {
  readonly id: string;
  readonly title: string;
  readonly heading: string;
  readonly keywords: readonly string[];
  readonly content: string;
}

export const launcherPanels: ReadonlyMap<string, string> = new Map([["launcher-home-menu", "Home menu"], ["launcher-apps", "Apps list"]]);

export function homeEditTarget(request: string): string | undefined {
  const target = /^(?:put|add|move|remove) (?:my |the )?([\p{L}\p{N} ]{1,100}) (?:on|to|from) (?:my |the )?home(?: screen)?[.!]?$/iu.exec(request)?.[1];
  return target && !/\b(?:and|then|instead|unless|without)\b/iu.test(target) ? target.toLowerCase() : undefined;
}

export function currentHomeInstructions(
  request: string, screen: ScreenDescription, declared: readonly string[] = [],
): string | undefined {
  const target = homeEditTarget(request);
  if (!target || screen.truncated) return undefined;
  const launcher = screen.view === "launcher" && (screen.layer === "launcher-home-menu" || screen.layer === "launcher-apps")
    && launcherPanels.get(screen.layer) === screen.text ? screen.layer : undefined;
  if (!launcher && (screen.view !== "home" || screen.layer !== undefined)) return undefined;
  const tile = /\bhome screen[.!]?$/iu.test(request) || /\btiles?\b/u.test(target)
    || screen.controls.some(({ role, label }) => role === "button" && label.toLowerCase() === target)
    || declared.includes(target);
  return tile ? homeTileInstructions(request, launcher) : undefined;
}

export function homeTileInstructions(request = "", launcher?: "launcher-home-menu" | "launcher-apps" | "launcher"): string {
  const edit = /^(put|add|move|remove) (?:the )?([\p{L}\p{N} ]+?)(?: tile)?(?: to (?:the )?(first|last) (?:spot|place|position))? (?:on|to|from) (?:my |the )?home(?: screen)?[.!]?$/iu.exec(request);
  const verb = edit?.[1]?.toLowerCase();
  const tile = edit && ALPHA_APP_GUIDE_SECTIONS.find((section) => section.title.toLowerCase() === edit[2]?.toLowerCase())?.title;
  const spot = edit?.[3]?.toLowerCase();
  if (launcher) {
    const open = launcher === "launcher-home-menu" ? "Tap Apps list. " : launcher === "launcher" ? "Swipe up from Home for the Apps list. " : "";
    const add = open + "Long press " + (tile ?? "an app") + " and drag it to an empty spot on Home.";
    const move = "On Home, long press " + (tile ?? "the app icon") + " and drag it to the " + (spot ?? "desired") + " spot.";
    const remove = "On Home, long press " + (tile ?? "the app icon") + " and drag it to Remove. The app stays installed.";
    if (verb === "put" || verb === "add") return add;
    if (verb === "move") return move;
    if (verb === "remove") return remove;
    return [add, move, remove].join(" ");
  }
  const add = tile && (verb === "put" || verb === "add") ? "choose " + tile : "add an app";
  const move = tile && verb === "move" ? "the " + tile + " tile onto the " + (spot ?? "desired") + " spot" : "a tile onto another to move it";
  const remove = tile && verb === "remove" ? "Remove " + tile + " to take it off Home" : "its Remove button to take it off Home";
  return "To edit Home, long press an empty spot on Home. Tap Add to Home to " + add + ", drag " + move + ", or tap " + remove + ". Tap Done to finish.";
}

/** Cache-locked minimal Layer-0 domain tool set for fast pre-turn tool retrieval. */
export const ALPHA_FAST_CORE_TOOLS = [
  "DEVICE_CONTROL",
  "VIEWS",
] as const;

export const ALPHA_LAYER0_DOMAIN_TOOLS = [
  "CLOCK_ALARM",
  "CLOCK_STOPWATCH",
  "CLOCK_TIMER",
  "CLOCK_WORLD",
  "DECIDE_PENDING_REVIEW",
  "DEVICE_CONTROL",
  "INBOX_COMPOSE_EMAIL",
  "INBOX_READ",
  "MAPS_PLACE",
  "MAPS_SELECT",
  "MAPS_WHERE_AM_I",
  "NOTES_CREATE",
  "NOTES_DELETE",
  "NOTES_GET",
  "NOTES_LIST",
  "NOTES_MOVE",
  "NOTES_RESTORE",
  "NOTES_UPDATE",
  "OWNER_GOALS",
  "OWNER_ROUTINES",
  "PROPOSE_DEVICE_ACTION",
  "REMINDERS_MANAGE",
  "SIGNAL_GET_SAFETY_NUMBER",
  "SIGNAL_LIST_CHATS",
  "SIGNAL_LIST_DEVICES",
  "SIGNAL_READ_MESSAGES",
  "SIGNAL_SEARCH_MESSAGES",
  "SIGNAL_STATUS",
  "SIGNAL_SUMMARIZE_THREAD",
  "VIEWS",
  "WEATHER_LOOKUP",
  "WEB_SEARCH",
  "WORKFLOW",
] as const;

export const ALPHA_MACOS_LAYER0_DOMAIN_TOOLS = [
  "COMPUTER_USE",
  "EDIT",
  "FILE",
  "READ",
  "SHELL",
  "WRITE",
] as const;

export const ALPHA_LAYER0_META_TOOLS = [
  "get_live_context",
  "run_action",
  "tool_search",
] as const;

export const ALPHA_LAYER0_CORE_TOOLS = [
  ...ALPHA_LAYER0_DOMAIN_TOOLS,
  ...ALPHA_LAYER0_META_TOOLS,
].sort((a, b) => (a < b ? -1 : a > b ? 1 : 0));

export const ALPHA_DIRECT_DEVICE_OPS = [
  "screen_press",
  "screen_fill",
  "system_volume",
  "system_appearance",
  "system_text_size",
  "phone_call",
  "phone_dial",
  "phone_keypad",
  "sms_compose",
  "calls_read_recent",
  "messages_read_recent",
  "calendar_read_day",
  "calendar_read_next",
  "calendar_availability",
  "calendar_create_local",
  "calendar_edit_local",
  "calendar_named",
  "contact_create",
  "contact_show",
  "contact_update",
  "contact_delete",
  "notes_folder_create",
  "files_filter",
  "files_open",
  "files_folder_create",
  "camera_capture_photo",
  "photos_filter",
  "photos_open",
  "browser_navigate",
  "browser_search",
  "browser_tab_new",
  "browser_tab_switch",
  "browser_tab_close",
  "browser_tabs_show",
  "browser_history",
  "browser_find"
] as const;

const driveAccountHelp = "In the separate Android Drive app, tap Connect Google or Allow Drive access to open Account settings. Under Google Drive, choose Read only or Read and manage. In the Alpha launcher, tap Open Settings under Connect Google Drive. Under Google, choose Connect Drive for reading or Connect Drive for reading and writing. To let Alpha change files, grant write access and turn on Drive changes. Each agent read or change needs your approval on the phone.";

export const ALPHA_APP_GUIDE_SECTIONS: readonly AlphaAppGuideSection[] = [
  {
    "id": "guide.ask_alpha",
    "title": "Ask Alpha",
    "heading": "Ask Alpha",
    "keywords": [
      "voice",
      "talk",
      "microphone",
      "dictate",
      "stop speaking",
      "mute",
      "read aloud",
      "new chat",
      "search chat",
      "attach media",
      "history",
      "agent activity",
      "review card",
      "approve",
      "decline",
      "external app",
      "firefox",
      "undo",
      "delete"
    ],
    "content": "Ask Alpha: Talk (the microphone) starts a voice conversation in which Alpha answers aloud and listens again; there Stop speaking cuts Alpha off, Mute speaker silences it and Stop voice conversation ends it. The microphone beside a message field (Dictate) turns speech into text to review before sending. While Alpha answers, Stop reply, the square button in Send's place, stops it. A tap on one of Alpha's messages shows its actions: Read aloud (the same control, then Stop reading, ends it) and More message actions > New chat from here. + (Chat actions) beside the message field offers Search chat, the way to search old chats by their words, whose hit opens its chat at that message, and Attach media for a photo (or ask while the photo is open in Photos). Settings > About > Agent activity: New starts a new chat; History lists saved chats to browse and a tap restores one into Ask Alpha; it also lists the phone actions Alpha took or proposed, with Decline on one still waiting and Happened or Didn't on one whose outcome Alpha could not see. A review card in Ask Alpha holds its own button (Approve, or Send, Open or Open draft) and Decline, and only the person's tap decides it. To work inside another app such as Firefox, Alpha first asks with Allow Alpha in that app, where the person taps Approve or Dismiss; while Alpha works there, Stop on the External app control banner halts it at once. Right after a deletion, a notice shows Undo for at least ten seconds: tap Undo on it to take the deletion back."
  },
  {
    "id": "guide.android",
    "title": "Android",
    "heading": "Android",
    "keywords": [
      "notifications",
      "pull down",
      "swipe",
      "screenshot",
      "power",
      "volume",
      "flashlight",
      "quick settings",
      "side buttons"
    ],
    "content": "Android: a pull down on an empty spot of Home opens Android's notifications, where a tap opens one and a swipe dismisses it; power and volume-down pressed together take a screenshot; the flashlight is in Android's quick settings; the side buttons change the volume."
  },
  {
    "id": "guide.phone",
    "title": "Phone",
    "heading": "Phone",
    "keywords": [
      "keypad",
      "contacts",
      "recents",
      "voicemail",
      "call",
      "default phone app",
      "block",
      "block number",
      "spam",
      "cannot block"
    ],
    "content": "Phone: Keypad, Contacts, Recents and Voicemail tabs, or ask Alpha to call someone; Set as default phone app in Phone (or Settings > General > Default apps) makes Alpha the phone app. Alpha's Phone and Contacts cannot block a number yet, and you know of no other place on this phone that can: say just that, and send them to no other app, Android setting, menu or Block option for it."
  },
  {
    "id": "guide.contacts",
    "title": "Contacts",
    "heading": "Contacts",
    "keywords": [
      "new contact",
      "delete contact",
      "search contacts",
      "a to z",
      "scroll",
      "address book",
      "phone number"
    ],
    "content": "Contacts: Search contacts, New contact, or open a contact for Delete; ask Alpha to look up or search contacts using CONTACTS_SEARCH."
  },
  {
    "id": "guide.messages",
    "title": "Messages",
    "heading": "Messages",
    "keywords": [
      "sms",
      "text",
      "new message",
      "attachments",
      "media",
      "camera",
      "send",
      "copy",
      "delete message",
      "search messages",
      "conversations",
      "unread",
      "unread filter",
      "filter",
      "all messages"
    ],
    "content": "Messages: Use the All and Unread filter chips above the list (or open views messages-unread / messages-all) to filter to unread conversations or show all; New message; in a conversation, + (Message attachments) > Add media or Camera, then Send; tap or hold a message for Copy, or for Delete and then Delete in Delete message?; Search messages at the top, then type in Search conversations."
  },
  {
    "id": "guide.clock",
    "title": "Clock",
    "heading": "Clock",
    "keywords": [
      "alarms",
      "add alarm",
      "timers",
      "new timer",
      "world",
      "add city",
      "stopwatch",
      "snooze",
      "dismiss",
      "mute",
      "ringing"
    ],
    "content": "Clock: Alarms > Add alarm; Timers > New timer; World > Add city; Stopwatch; a ringing alarm shows a card over whatever is open with Snooze (10 minutes unless the alarm sets its own), Dismiss and a button to mute it; or ask Alpha with a time or a length."
  },
  {
    "id": "guide.reminders",
    "title": "Reminders",
    "heading": "Reminders",
    "keywords": [
      "new reminder",
      "new list",
      "my lists",
      "create list",
      "search reminders",
      "complete",
      "snooze",
      "todo",
      "task"
    ],
    "content": "Reminders: New reminder; New list beside My Lists, then a name and Create list; Search reminders at the top; a due reminder's alert offers Complete and snoozes of 10m, 1h or Tomorrow; or ask Alpha."
  },
  {
    "id": "guide.calendar",
    "title": "Calendar",
    "heading": "Calendar",
    "keywords": [
      "new event",
      "join",
      "video link",
      "meeting",
      "schedule",
      "google calendar",
      "link"
    ],
    "content": "Calendar: New event; open an event and tap Join beside its video link."
  },
  {
    "id": "guide.notes",
    "title": "Notes",
    "heading": "Notes",
    "keywords": [
      "new folder",
      "notes options",
      "select",
      "delete",
      "recently deleted",
      "restore",
      "empty",
      "voice note",
      "record",
      "transcript",
      "pin",
      "share",
      "copy text",
      "save file",
      "link note"
    ],
    "content": "Notes: in Notes, Notes options > New folder, Select (tap each note, then Delete and confirm; they go to Recently deleted) and Recently deleted (restore a note, or erase for good with Empty, which erases them all, or a note's Delete now, which cannot be undone); Record voice note (the microphone), then Stop recording keeps it; open a voice note in Notes and Play recording plays it, and its transcript is shown there (Generate transcript, Review transcript, Add to note, Ask Alpha about this transcript); open a note in Notes, then More > Pin pins it (pinned notes come first), and More > Share offers Share, Copy text and Save file, so a note is saved as a text file with More > Share > Save file (a link note's More > Save as text); a link note's Open button opens its page in Browser."
  },
  {
    "id": "guide.files",
    "title": "Files",
    "heading": "Files",
    "keywords": [
      "scan document",
      "files tools",
      "trash",
      "restore",
      "empty",
      "select",
      "move",
      "move here",
      "downloads",
      "documents"
    ],
    "content": "Files: Files tools > Scan document; Trash, with Restore, or Empty and confirm Empty to erase all for good; in a folder, Files options > Select, the file, Move, the folder and Move here."
  },
  {
    "id": "guide.drive",
    "title": "Drive",
    "heading": "Drive (Google Drive, Docs, Sheets & Slides)",
    "keywords": [
      "google drive",
      "drive",
      "docs",
      "sheets",
      "slides",
      "shared drives",
      "my drive",
      "starred",
      "shared",
      "upload",
      "new folder",
      "share",
      "manage access",
      "trash",
      "empty trash",
      "storage",
      "drive changes"
    ],
    "content": `${driveAccountHelp} In the separate Android app, swipe the row below Search Drive to find Home, Starred, Shared, My Drive, Shared drives, Recent, Trash and Storage. Use New folder in My Drive or a writable folder. Open a file or tap a folder’s Details for available actions such as Preview, Rename, Star, Unstar, Move to trash and Restore. In the Alpha launcher, the Files tab includes My Drive and Shared drives. The drawer includes Offline. New offers Folder, Upload, Google Docs, Google Sheets and Google Slides. More offers Share, Manage access, Add to Starred, Rename, Move, Make a copy, Download and Remove. Trash offers Restore, Delete forever and Empty trash. Permanent deletion requires confirmation.`
  },
  {
    "id": "guide.photos",
    "title": "Photos",
    "heading": "Photos",
    "keywords": [
      "share",
      "delete",
      "edit photo",
      "crop",
      "save copy",
      "albums",
      "new album",
      "recently deleted",
      "delete forever",
      "empty"
    ],
    "content": "Photos: open a photo for Share, Delete and Edit photo > Crop > Save copy; Albums > Photos tools > New album, a name and Save; Albums > Recently deleted recovers a deleted photo, and Select, the photo and Delete forever (or Empty, which erases them all) erases it for good."
  },
  {
    "id": "guide.camera",
    "title": "Camera",
    "heading": "Camera",
    "keywords": [
      "video",
      "start recording",
      "stop recording",
      "photo",
      "capture"
    ],
    "content": "Camera: Video, then Start recording and Stop recording."
  },
  {
    "id": "guide.maps",
    "title": "Maps",
    "heading": "Maps",
    "keywords": [
      "search",
      "place",
      "directions",
      "start",
      "guidance",
      "navigation",
      "star",
      "saved places",
      "remove saved"
    ],
    "content": "Maps: search for a place or tap it on the map, then Directions, and Start begins guidance; the star on a place's card saves it to the saved places along the top of the map, and the filled star removes it."
  },
  {
    "id": "guide.browser",
    "title": "Browser",
    "heading": "Browser",
    "keywords": [
      "bookmark",
      "share",
      "library",
      "history",
      "clear history",
      "time range",
      "reset browser data",
      "private tab",
      "incognito",
      "fill password",
      "passwords"
    ],
    "content": "Browser: Menu > Bookmark; Menu > Share; Menu > Library > History > Clear history with a Time range, or Reset browser data for everything; the tabs' Private opens a New private tab; on a site's sign-in field, Fill password fills a password saved for that exact site. To open or search a website use browser_navigate or browser_search; to inspect links and interact step by step inside Alpha Browser (ai.alphacompute.native.browser) under an owner-approved lease, use DEVICE_CONTROL browser DOM operations (browser_snapshot, browser_click, browser_fill, browser_select, browser_scroll, browser_follow) and pause whenever a handoff asks the owner to sign in, complete MFA or CAPTCHA, upload a file, or approve a payment or submission."
  },
  {
    "id": "guide.inbox",
    "title": "Inbox",
    "heading": "Inbox",
    "keywords": [
      "email",
      "gmail",
      "archive",
      "swipe",
      "undo",
      "restore to inbox",
      "attachment",
      "save to files",
      "connect gmail",
      "mail options"
    ],
    "content": "Inbox: an email's More actions > Archive (or swipe it left), with Undo for a moment after; the Archive folder's Mail options > Select emails, the email and Restore to Inbox puts it back (or Restore on the notice right after archiving); tap an attachment and choose Save to Files."
  },
  {
    "id": "guide.workflows",
    "title": "Workflows",
    "heading": "Workflows",
    "keywords": [
      "add to workflows",
      "steps",
      "add step",
      "when",
      "review workflow",
      "scheduled digest",
      "run missed digest",
      "rename",
      "change",
      "stop run",
      "run history",
      "approve",
      "deny"
    ],
    "content": "Workflows: Add to Workflows makes one (or describe it to Alpha), and Add to Workflows > More options > Steps builds one step by step: a name, Add step for each step, When, then Review workflow; Add to Workflows > Scheduled digest, its schedule, then Run missed digest runs one that was missed; an open workflow's Workflow actions > Change, a new Workflow name and Review renames it; an open workflow's Stop run stops it, and Run history lists past runs; a run waiting for the person has Approve and Deny (or tap its notice)."
  },
  {
    "id": "guide.wallet",
    "title": "Wallet",
    "heading": "Wallet (Alpha's own crypto wallet)",
    "keywords": [
      "crypto",
      "make wallet",
      "no wallet",
      "send",
      "approve",
      "decline",
      "waiting for your decision",
      "turn wallet off",
      "turn on",
      "transfer",
      "seed",
      "recovery"
    ],
    "content": "Wallet (Alpha's own crypto wallet): with no wallet, Make wallet on its No wallet page (signing in to Alpha first when Wallet asks); Send, what to send from, To, the amount, Review and then Approve; a transfer the agent asked for waits at the top under Waiting for your decision, with Decline (×) or Decline in its Review; a wallet turned off shows Wallet off with Turn on, which brings the same wallet back, and Turn wallet off at the bottom of Wallet switches it off."
  },
  {
    "id": "guide.settings_account",
    "title": "Settings > Account",
    "heading": "Settings > Account (Alpha Cloud, Alpha's own account)",
    "keywords": [
      "alpha cloud",
      "sign in",
      "verification code",
      "google",
      "sign out",
      "billing",
      "credits",
      "manage billing",
      "billing portal",
      "top up",
      "subscription",
      "lifetime pro",
      "gift",
      "referral",
      "redeem",
      "voice engine",
      "local voice",
      "cloud voice",
      "language model",
      "own api key",
      "connect google",
      "disconnect"
    ],
    "content": "Settings > Account (Alpha Cloud, Alpha's own account): Sign in with an email or phone number, Send code and the Verification code, or Continue with Google; Sign out, which asks to confirm; Billing shows your plan. Active subscriptions include unlimited cloud usage. A verified alphacompute.ai email automatically receives free lifetime Pro. Accounts that pay by usage can check their balance in Billing. Review available plans there. The app doesn’t offer one-time credit purchases. Subscribers and customers with invoice history can use Manage billing to open the Stripe billing portal after verification. Referral codes are optional; AI > Voice engine chooses Local voice or Cloud voice, and AI > Language Model > Own API Key uses the person's own key; Google has Connect Google, and Disconnect beside the account, then Confirm disconnect."
  },
  {
    "id": "guide.settings_general",
    "title": "Settings > General",
    "heading": "Settings > General",
    "keywords": [
      "display",
      "theme",
      "system",
      "light",
      "dark",
      "dark mode",
      "text size",
      "sound",
      "do not disturb",
      "dnd",
      "ringtone",
      "notifications",
      "other apps",
      "battery",
      "network",
      "wifi",
      "wi-fi",
      "bluetooth",
      "default apps",
      "assistant app",
      "carrier",
      "sim",
      "check for updates",
      "install update",
      "automatic updates",
      "ota"
    ],
    "content": "Settings > General: Display (Theme, whose choices are System, Light and Dark, and Text size); Sound (Do Not Disturb, and Sound settings, which opens Android's sound settings for the ringtone and the notification, system and call volumes); Notifications (Alpha's notifications, and the collection card's Other apps and Choose apps); Battery; Network (Wi-Fi); Bluetooth; Default apps (choose Alpha as the digital assistant app, and the Assistant app row shows which app holds it); Carrier & SIM setup (the phone number and SIM details); Check for updates; Install update once a check offers one; Automatic updates reads Allowed, or Allow automatic updates opens Android's setting, after which Alpha installs its updates on its own while the phone is idle."
  },
  {
    "id": "guide.settings_privacy",
    "title": "Settings > Privacy",
    "heading": "Settings > Privacy",
    "keywords": [
      "permissions",
      "camera",
      "microphone",
      "location",
      "calendar",
      "photos",
      "files",
      "notifications",
      "access setup",
      "password manager",
      "unlock",
      "add password",
      "delete password",
      "autofill",
      "listener",
      "wake word",
      "voice",
      "ask before alpha acts"
    ],
    "content": "Settings > Privacy: Permissions (Camera, Microphone, Location, Calendar, Photos, Files, Notifications); Access setup, where a row's Allow or Settings asks Android; Password manager > Unlock (the phone's screen lock), then Add password, a tap on an entry to change it in Android's own password editor, an entry's options > Delete password, and Use for autofill to make Alpha fill passwords."
  },
  {
    "id": "guide.connect_accounts",
    "title": "Connect Email, Calendar, Drive, Slack, Telegram & Voice",
    "heading": "Account & App Connections",
    "keywords": [
      "connect",
      "email",
      "gmail",
      "google",
      "calendar",
      "drive",
      "google drive",
      "drive changes",
      "slack",
      "telegram",
      "voice",
      "cloud speech",
      "listener",
      "wake word",
      "qr",
      "workspace",
      "setup",
      "permissions",
      "contacts access"
    ],
    "content": `Email (Gmail via Google only): open Inbox (shows Connect Gmail) or Settings > Account > Google > Connect Google (also Settings > Privacy > Inbox > Google & email). Calendar: open Settings > Privacy > Calendar > Google Calendar, or Settings > Account > Google > Connect Google; Android calendar permission is Settings > Privacy > Permissions > Calendar. ${driveAccountHelp} In Android Account settings, Alpha permissions includes Gmail changes, Calendar edits and Drive changes. In the Alpha launcher, use Settings > Account > Google or Settings > Privacy. Slack: open Slack > Connect workspace (or menu > Add workspace), then approve in browser. Telegram: open Telegram > Sign in to Telegram with Phone number or Sign in with QR. Voice: tap the microphone in Ask Alpha; Settings > Privacy > Voice shows speech processing (on this phone, Alpha Cloud, or your own key); first-time cloud speech asks Use cloud speech?; hands-free Listener (wake word) is Alpha phone system image only under Settings > Privacy > Listener. Contacts access: open Contacts (lists people if granted; otherwise Allow or Open Settings). Permissions: Settings > Privacy > Permissions (Camera, Microphone, Location, Calendar, Photos, Files, Notifications) or Settings > Privacy (Access setup, Ask before Alpha acts, Location for Alpha, Browser page for Alpha, Telegram screen, Slack screen).`
  },
  {
    "id": "guide.home_tiles",
    "title": "Edit Home Screen Tiles",
    "heading": "Home Screen Tiles",
    "keywords": [
      "home",
      "tiles",
      "add tile",
      "move tile",
      "remove tile",
      "arrange",
      "home screen",
      "long press",
      "add to home"
    ],
    "content": `Alpha cannot add, move or remove Home tiles. Explain without opening any app or view. On Android Launcher3 the owner uses the Apps list. ${homeTileInstructions("", "launcher")} Alpha Home has an Add to Home button. ${homeTileInstructions()} In Apps, long press an app for Add to Home.`
  }
];

function tokenize(text: string): string[] {
  return text
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, " ")
    .trim()
    .split(/\s+/)
    .filter((token) => token.length > 1);
}

export function searchAlphaAppGuide(query: string, limit = 3): readonly AlphaAppGuideSection[] {
  const normalized = query.trim().toLowerCase();
  if (normalized === "") return ALPHA_APP_GUIDE_SECTIONS.slice(0, Math.max(1, limit));
  const queryTokens = tokenize(normalized);
  const scored = ALPHA_APP_GUIDE_SECTIONS.map((section) => {
    const titleLower = section.title.toLowerCase();
    const headingLower = section.heading.toLowerCase();
    const contentLower = section.content.toLowerCase();
    const keywordsLower = section.keywords.map((k) => k.toLowerCase());
    let score = 0;
    if (titleLower.includes(normalized) || headingLower.includes(normalized)) score += 12;
    if (contentLower.includes(normalized)) score += 8;
    for (const kw of keywordsLower) {
      if (normalized.includes(kw)) score += 6;
    }
    for (const token of queryTokens) {
      if (titleLower.includes(token)) score += 4;
      if (keywordsLower.some((kw) => kw.includes(token))) score += 3;
      if (contentLower.includes(token)) score += 1.5;
    }
    return { section, score };
  });
  return scored
    .filter((entry) => entry.score > 0)
    .sort((a, b) => b.score - a.score || a.section.id.localeCompare(b.section.id))
    .slice(0, Math.max(1, limit))
    .map((entry) => entry.section);
}

export type AlphaLiveContextRole = "OWNER" | "ADMIN" | "USER" | "MEMBER" | "GUEST";

export interface AlphaLiveContextScope {
  readonly name: string;
  readonly description?: string;
  readonly minRole?: AlphaLiveContextRole;
  readonly ownerExclusive?: boolean;
  readonly read: (runtime: AgentRuntimeLike, message: unknown) => unknown;
}

export interface AlphaPlannerProfile {
  readonly coreTools?: readonly string[];
  readonly directDeviceOps?: readonly string[];
  readonly appGuideSections?: readonly AlphaAppGuideSection[];
  readonly liveContextScopes?: readonly AlphaLiveContextScope[];
  readonly useHostCues?: boolean;
  readonly streamCleanRepliesImmediately?: boolean;
}

interface AgentHostPlannerApi {
  readonly configurePlannerProfile?: (runtime: AgentRuntimeLike, profile: AlphaPlannerProfile) => void;
}

interface PlannerRuntimeLike {
  readonly actions?: readonly { readonly name?: string }[];
  readonly initPromise?: Promise<void>;
}

const MACOS_ACTION_SET: ReadonlySet<string> = new Set(ALPHA_MACOS_LAYER0_DOMAIN_TOOLS);

export function selectAlphaCoreTools(runtime: AgentRuntimeLike | undefined): readonly string[] {
  const registered = (runtime as unknown as PlannerRuntimeLike | undefined)?.actions ?? [];
  const isMacOs = registered.some((action) => typeof action.name === "string" && MACOS_ACTION_SET.has(action.name));
  const combined = isMacOs
    ? [...ALPHA_FAST_CORE_TOOLS, ...ALPHA_MACOS_LAYER0_DOMAIN_TOOLS]
    : [...ALPHA_FAST_CORE_TOOLS];
  return combined.sort((a, b) => (a < b ? -1 : a > b ? 1 : 0));
}

export function configureAlphaPlanner(
  runtime: AgentRuntimeLike | undefined,
  options: {
    readonly liveContextScopes?: readonly AlphaLiveContextScope[];
    readonly hostApi?: AgentHostPlannerApi;
  } = {},
): void {
  if (runtime === undefined) return;
  const configure = options.hostApi?.configurePlannerProfile;
  if (configure === undefined) return;
  configure(runtime, {
    coreTools: selectAlphaCoreTools(runtime),
    directDeviceOps: ALPHA_DIRECT_DEVICE_OPS,
    appGuideSections: ALPHA_APP_GUIDE_SECTIONS,
    liveContextScopes: options.liveContextScopes,
    useHostCues: true,
    streamCleanRepliesImmediately: true,
  });
  void (runtime as unknown as PlannerRuntimeLike).initPromise?.then(() => {
    configure(runtime, { coreTools: selectAlphaCoreTools(runtime) });
  }).catch(() => undefined);
}
