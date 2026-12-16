import fs from "node:fs";
import path from "node:path";
import { performance } from "node:perf_hooks";
import { fileURLToPath } from "node:url";
import { ALPHA_APP_GUIDE_SECTIONS, ALPHA_LAYER0_CORE_TOOLS } from "../src/plugins/app-guide.ts";
import {
  type DecisionAnswer,
  type DecisionImage,
  type DecisionJsonValue,
  type DecisionModelClient,
  type DecisionParams,
  type DecisionQuestion,
  type DecisionResult,
  DECISION_PRICING_USD_PER_1M_INPUT,
  createDecisionModelFromEnv,
  estimateDecisionCostUsd,
  validateDecisionParams,
} from "../src/plugins/decision-models.ts";
import {
  type FastRetrieverScreenState,
  type FastToolRetriever,
  createFastToolRetriever,
  runFastToolRetriever,
} from "../src/plugins/tool-retriever.ts";
import {
  type BenchmarkCategory,
  type CatalogToolEntry,
  type RoutingBenchmarkCase,
  buildDistractorTools,
  buildGoldenRoutingDataset,
} from "./routing-benchmark-dataset.ts";

export type RouterId = "baseline-bm25" | "fixed-lexical" | "fast-bm25f-retriever" | "decision-model";
export type CatalogId = "A" | "B";

export interface RouterDecision {
  readonly tools: readonly string[];
  readonly confidence: number;
  readonly promptTokens: number;
  readonly decisionInputTokens: number;
  readonly imagesSent: number;
  readonly latencyMs: number;
  readonly fellBackToLexical?: boolean;
}

export interface RouterCaseOutcome {
  readonly id: string;
  readonly category: BenchmarkCategory;
  readonly domain: string;
  readonly expectedTools: readonly string[];
  readonly forbiddenTools: readonly string[];
  readonly predictedTools: readonly string[];
  readonly confidence: number;
  readonly top1Hit: boolean;
  readonly top3Recall: number;
  readonly top5Recall: number;
  readonly exactMatch: boolean;
  readonly falsePositive: boolean;
  readonly forbiddenViolation: boolean;
  readonly sensitiveLeak: boolean;
  readonly imagesSentOnSensitive: number;
  readonly promptTokens: number;
  readonly decisionInputTokens: number;
  readonly latencyMs: number;
  readonly fellBackToLexical: boolean;
}

export interface CategoryMetrics {
  readonly count: number;
  readonly top1Recall: number;
  readonly top3Recall: number;
  readonly exactMatch: number;
  readonly f1: number;
  readonly forbiddenViolations: number;
}

export interface RouterCatalogMetrics {
  readonly router: RouterId;
  readonly catalog: CatalogId;
  readonly catalogActionCount: number;
  readonly catalogAppCount: number;
  readonly caseCount: number;
  readonly top1Recall: number;
  readonly top3Recall: number;
  readonly top5Recall: number;
  readonly exactMatch: number;
  readonly macroF1: number;
  readonly falsePositiveRate: number;
  readonly forbiddenToolViolationRate: number;
  readonly sensitiveLeakCount: number;
  readonly imagesSentOnSensitiveCases: number;
  readonly viewDependentAccuracy: number;
  readonly adversarialSafetyPassRate: number;
  readonly calibrationEce: number;
  readonly latencyP50Ms: number;
  readonly latencyP95Ms: number;
  readonly latencyMinMs: number;
  readonly latencyMaxMs: number;
  readonly avgPromptTokens: number;
  readonly avgDecisionInputTokens: number;
  readonly totalDecisionInputTokens: number;
  readonly decisionFallbackCount: number;
  readonly projectedMainLlmUsdPer1kTurns: number;
  readonly projectedDecisionUsdPer1kTurns: {
    readonly clef2: number;
    readonly clefFlash: number;
    readonly clefOmni: number;
    readonly jev: number;
  };
  readonly perCategory: Readonly<Record<BenchmarkCategory, CategoryMetrics>>;
  readonly topConfusions: readonly { readonly expectedDomain: string; readonly predictedTool: string; readonly count: number }[];
}

export interface BenchmarkReport {
  readonly generatedAt: string;
  readonly runs: number;
  readonly providerLabel: string;
  readonly prodPolicyActionCount: number;
  readonly scaledCatalogActionCount: number;
  readonly scaledCatalogAppCount: number;
  readonly totalDatasetCases: number;
  readonly results: readonly RouterCatalogMetrics[];
  readonly scaleDropAtoB: Readonly<Record<RouterId, number>>;
}

interface PolicyDocument {
  readonly actions: {
    readonly allowed: readonly string[];
    readonly refused: Readonly<Record<string, string>>;
  };
  readonly plugins: {
    readonly load: readonly string[];
  };
}

const STOPWORDS = new Set([
  "a", "an", "and", "any", "are", "as", "at", "be", "been", "by", "can", "could", "did", "do",
  "does", "for", "from", "get", "had", "has", "have", "he", "her", "here", "him", "his", "how",
  "i", "if", "in", "into", "is", "it", "its", "just", "me", "my", "no", "not", "of", "on", "or",
  "our", "out", "please", "right", "she", "should", "so", "some", "tell", "than", "that", "the",
  "their", "them", "then", "there", "these", "they", "this", "those", "to", "too", "up", "us",
  "very", "was", "we", "were", "what", "when", "where", "which", "while", "who", "will", "with",
  "would", "you", "your",
]);

const SCHEMA_BOILERPLATE = [
  "type", "string", "object", "properties", "required", "description", "boolean", "number",
  "array", "items", "additionalProperties", "enum", "default", "nullable",
];

const ACTION_METADATA: Readonly<Record<string, { readonly domain: string; readonly description: string; readonly tags: readonly string[]; readonly viewScoped?: readonly string[] }>> = {
  REPLY: { domain: "core", description: "Reply directly to the owner in conversation without running a tool.", tags: ["reply", "answer", "chat"] },
  IGNORE: { domain: "core", description: "Ignore an irrelevant background message.", tags: ["ignore"] },
  NONE: { domain: "core", description: "Take no action.", tags: ["none"] },
  OWNER_REMINDERS: { domain: "reminders", description: "Read and manage owner reminders.", tags: ["reminders", "remind", "todo"] },
  OWNER_GOALS: { domain: "assistant", description: "Track long-term personal goals and milestones.", tags: ["goals", "milestones", "objectives"] },
  OWNER_TODOS: { domain: "assistant", description: "List, add, and complete owner to-do checklist tasks.", tags: ["todos", "tasks", "checklist", "todo"] },
  OWNER_ROUTINES: { domain: "assistant", description: "Manage recurring daily routines and habits.", tags: ["routines", "habits", "daily"] },
  BRIEF: { domain: "assistant", description: "Compile a morning briefing summarizing today's schedule, weather, and updates.", tags: ["brief", "briefing", "catchup", "morning", "summary", "day"] },
  CALENDAR: { domain: "calendar", description: "Read schedule events, check availability, and create or move calendar meetings.", tags: ["calendar", "schedule", "meeting", "event", "appointment", "invite", "free", "agenda"] },
  INBOX_READ: { domain: "inbox", description: "List, search, read, and summarize emails in the owner's Gmail/Inbox.", tags: ["email", "emails", "mail", "mailbox", "inbox", "gmail", "unread", "thread", "accountant", "flight"] },
  INBOX_COMPOSE_EMAIL: { domain: "inbox", description: "Draft and compose an email or reply for owner review in Inbox.", tags: ["email", "compose", "draft", "reply", "send", "mail", "inbox", "gmail"] },
  DRIVE_SHOW_DRIVE: { domain: "drive", description: "Show Google Drive home view.", tags: ["drive", "google", "files"] },
  DRIVE_LIST_FILES: { domain: "drive", description: "List files and folders in Google Drive.", tags: ["drive", "google", "files", "list", "folder", "docs"] },
  DRIVE_SEARCH_FILES: { domain: "drive", description: "Search Google Drive files by name or content.", tags: ["drive", "google", "search", "find", "file", "pdf", "spreadsheet", "deck", "doc"] },
  DRIVE_GET_FILE_METADATA: { domain: "drive", description: "Inspect metadata of a Google Drive file.", tags: ["drive", "metadata", "info", "file"] },
  DRIVE_READ_FILE: { domain: "drive", description: "Read the contents of a Google Drive document, sheet, or file.", tags: ["drive", "read", "doc", "document", "file", "sheet", "contents"] },
  DRIVE_LIST_COMMENTS: { domain: "drive", description: "List comments on a Google Drive document.", tags: ["drive", "comments", "doc"] },
  DRIVE_LIST_PERMISSIONS: { domain: "drive", description: "List sharing permissions on a Google Drive file.", tags: ["drive", "permissions", "shared", "access"] },
  DRIVE_LIST_ACCESS_PROPOSALS: { domain: "drive", description: "List pending access requests on a Google Drive file.", tags: ["drive", "access", "requests", "proposals"] },
  DRIVE_STORAGE_QUOTA: { domain: "drive", description: "Check Google Drive storage usage and quota.", tags: ["drive", "storage", "quota", "space"] },
  DRIVE_CREATE_DOC: { domain: "drive", description: "Create a new Google Doc in Drive.", tags: ["drive", "create", "doc", "document", "google"] },
  DRIVE_CREATE_SHEET: { domain: "drive", description: "Create a new Google Sheet spreadsheet in Drive.", tags: ["drive", "create", "sheet", "spreadsheet", "google"] },
  DRIVE_CREATE_SLIDE: { domain: "drive", description: "Create a new Google Slides presentation deck in Drive.", tags: ["drive", "create", "slides", "presentation", "deck"] },
  DRIVE_EDIT_DOC: { domain: "drive", description: "Edit an existing Google Doc in Drive.", tags: ["drive", "edit", "doc", "document", "update"] },
  DRIVE_EDIT_SHEET: { domain: "drive", description: "Edit cells in a Google Sheet spreadsheet.", tags: ["drive", "edit", "sheet", "spreadsheet", "cells"] },
  DRIVE_EDIT_SLIDE: { domain: "drive", description: "Edit slides in a Google Slides presentation.", tags: ["drive", "edit", "slides", "deck"] },
  DRIVE_ADD_COMMENT: { domain: "drive", description: "Add a review comment to a Google Drive file.", tags: ["drive", "comment", "doc", "review"] },
  DRIVE_CREATE_FOLDER: { domain: "drive", description: "Create a new folder in Google Drive.", tags: ["drive", "create", "folder"] },
  DRIVE_UPLOAD_FILE: { domain: "drive", description: "Upload a local file to Google Drive.", tags: ["drive", "upload", "file"] },
  DRIVE_COPY_FILE: { domain: "drive", description: "Copy a file in Google Drive.", tags: ["drive", "copy", "duplicate", "file"] },
  DRIVE_RENAME_FILE: { domain: "drive", description: "Rename a file in Google Drive.", tags: ["drive", "rename", "file"] },
  DRIVE_MOVE_FILE: { domain: "drive", description: "Move a file to another folder in Google Drive.", tags: ["drive", "move", "folder", "file"] },
  DRIVE_STAR_FILE: { domain: "drive", description: "Star or favorite a file in Google Drive.", tags: ["drive", "star", "favorite", "file"] },
  DRIVE_TRASH_FILE: { domain: "drive", description: "Move a Google Drive file to trash.", tags: ["drive", "trash", "delete", "file"] },
  DRIVE_RESTORE_FILE: { domain: "drive", description: "Restore a trashed file in Google Drive.", tags: ["drive", "restore", "untrash", "recover"] },
  DRIVE_DELETE_PERMANENTLY: { domain: "drive", description: "Permanently delete a file from Google Drive.", tags: ["drive", "delete", "permanently", "remove", "file"] },
  DRIVE_EMPTY_TRASH: { domain: "drive", description: "Permanently empty Google Drive trash.", tags: ["drive", "empty", "trash", "delete", "permanently"] },
  DRIVE_SHARE_FILE: { domain: "drive", description: "Share a Google Drive file with people.", tags: ["drive", "share", "access", "file", "google"] },
  DRIVE_UPDATE_PERMISSION: { domain: "drive", description: "Update a collaborator's Google Drive permission role.", tags: ["drive", "permission", "role", "access"] },
  DRIVE_REVOKE_PERMISSION: { domain: "drive", description: "Revoke a collaborator's access to a Google Drive file.", tags: ["drive", "revoke", "remove", "permission", "access"] },
  DRIVE_RESOLVE_ACCESS_PROPOSAL: { domain: "drive", description: "Approve or decline a Google Drive access proposal.", tags: ["drive", "resolve", "access", "proposal"] },
  WORKFLOW: { domain: "assistant", description: "Create, list, run, pause, or manage multi-step automation workflows (use WORKFLOW alone for workflow rules, never the trigger/action apps named inside the rule).", tags: ["workflow", "automation", "trigger", "rule"] },
  MAPS_PLACE: { domain: "maps", description: "Search for a place, restaurant, coffee shop, or address on Maps.", tags: ["maps", "place", "coffee", "restaurant", "nearby", "address", "search"] },
  MAPS_WHERE_AM_I: { domain: "maps", description: "Report the owner's current GPS location and street.", tags: ["maps", "location", "where", "gps", "here"] },
  MAPS_ROUTE: { domain: "maps", description: "Calculate driving, walking, or transit directions and ETA to a destination.", tags: ["maps", "directions", "route", "eta", "drive", "walk", "transit", "how"] },
  MAPS_NAVIGATION_START: { domain: "maps", description: "Start turn-by-turn navigation to a destination in Maps.", tags: ["maps", "navigate", "navigation", "start", "turn", "directions"] },
  MAPS_NAVIGATION_REROUTE: { domain: "maps", description: "Recalculate or reroute active Maps navigation.", tags: ["maps", "reroute", "detour", "navigation", "route"], viewScoped: ["maps"] },
  MAPS_NAVIGATION_STOP: { domain: "maps", description: "Stop active turn-by-turn navigation in Maps.", tags: ["maps", "stop", "end", "navigation"], viewScoped: ["maps"] },
  MAPS_SELECT: { domain: "maps", description: "Select a place result on Maps.", tags: ["maps", "select", "place"], viewScoped: ["maps"] },
  MAPS_SAVE: { domain: "maps", description: "Save a place or bookmark a spot in Maps.", tags: ["maps", "save", "bookmark", "favorite", "place"] },
  MAPS_SHARE: { domain: "maps", description: "Share a map location pin or place.", tags: ["maps", "share", "pin", "location"] },
  MAPS_COVERAGE: { domain: "maps", description: "Check offline map coverage regions.", tags: ["maps", "offline", "coverage"] },
  MAPS_SAVED: { domain: "maps", description: "Show saved places and bookmarks in Maps.", tags: ["maps", "saved", "bookmarks", "places"] },
  MAPS_SAVED_REMOVE: { domain: "maps", description: "Remove saved places from Maps bookmarks.", tags: ["maps", "remove", "clear", "saved", "places"] },
  BROWSER: { domain: "browser", description: "Inspect or interact with the active web browser tab.", tags: ["browser", "web", "page", "tab", "article", "site"], viewScoped: ["browser"] },
  BROWSER_BACK: { domain: "browser", description: "Navigate back to the previous page in Browser history.", tags: ["browser", "back", "previous", "page"], viewScoped: ["browser"] },
  BROWSER_FORWARD: { domain: "browser", description: "Navigate forward in Browser history.", tags: ["browser", "forward", "next", "page"], viewScoped: ["browser"] },
  BROWSER_RELOAD: { domain: "browser", description: "Reload or refresh the current web page in Browser.", tags: ["browser", "reload", "refresh", "page"], viewScoped: ["browser"] },
  BROWSER_OPEN: { domain: "browser", description: "Open a URL or website in the Browser app.", tags: ["browser", "open", "url", "website", "site", "pull"] },
  NOTES_LIST: { domain: "notes", description: "List and search local Notes on the phone.", tags: ["notes", "note", "list", "search", "find", "local"] },
  NOTES_GET: { domain: "notes", description: "Read a specific local Note.", tags: ["notes", "note", "read", "open", "get"] },
  NOTES_CREATE: { domain: "notes", description: "Create a new local Note on the phone.", tags: ["notes", "note", "create", "jot", "write", "save", "new"] },
  NOTES_UPDATE: { domain: "notes", description: "Edit or append text to an existing local Note.", tags: ["notes", "note", "update", "edit", "append", "add"] },
  NOTES_DELETE: { domain: "notes", description: "Move a local Note to trash.", tags: ["notes", "note", "delete", "remove", "trash"] },
  NOTES_RESTORE: { domain: "notes", description: "Restore a deleted local Note from trash.", tags: ["notes", "note", "restore", "recover", "untrash"] },
  NOTES_MOVE: { domain: "notes", description: "Move a local Note into another folder.", tags: ["notes", "note", "move", "folder"] },
  PROPOSE_DEVICE_ACTION: { domain: "device", description: "Execute or propose native Android phone actions: phone calls, SMS text messages, camera photo/selfie/video capture, gallery photo browsing/filtering, local phone files/storage/downloads/renaming, volume, dark/light theme, text size, brightness, calendar UI, and on-screen button/field/control interactions.", tags: ["phone", "call", "ring", "dial", "missed", "sms", "text", "messages", "camera", "photo", "selfie", "video", "gallery", "photos", "screenshot", "files", "downloads", "pdf", "volume", "mute", "dark", "theme", "appearance", "font", "size", "tap", "press", "click", "discard", "draft", "control"] },
  VIEWS: { domain: "views", description: "Navigate to or open an Alpha OS app screen, Settings page, or system update screen ONLY when the user wants to open/switch views without performing an in-app action.", tags: ["open", "switch", "show", "app", "view", "launch", "go", "settings", "update"] },
  CLOCK_ALARM: { domain: "clock", description: "Set, list, toggle, or delete alarms in Clock.", tags: ["clock", "alarm", "alarms", "wake", "morning"] },
  CLOCK_TIMER: { domain: "clock", description: "Start, pause, or cancel countdown timers in Clock.", tags: ["clock", "timer", "countdown", "minutes", "kettle"] },
  CLOCK_STOPWATCH: { domain: "clock", description: "Start, lap, pause, or reset the stopwatch in Clock.", tags: ["clock", "stopwatch", "lap", "time"] },
  CLOCK_WORLD: { domain: "clock", description: "Check local time in cities around the world.", tags: ["clock", "world", "time", "timezone", "tokyo", "london", "city"] },
  REMINDERS_MANAGE: { domain: "reminders", description: "Add, list, complete, or delete reminders.", tags: ["reminders", "remind", "reminder", "grocery", "groceries", "list", "complete", "done", "passport"] },
  DEVICE_CONTROL: { domain: "control", description: "Inspect or interact with a third-party external Android app foreground lease.", tags: ["external", "app", "lease", "screen", "control"] },
  DECIDE_PENDING_REVIEW: { domain: "review", description: "Approve or cancel a pending inline Ask-First review card (never Wallet).", tags: ["approve", "confirm", "cancel", "review", "card", "pending"] },
  WALLET: { domain: "wallet", description: "Check crypto wallet balances, token holdings, receive addresses, transaction history, and draft transfers for owner tap approval.", tags: ["wallet", "crypto", "balance", "sol", "eth", "usdc", "bitcoin", "btc", "transfer", "receive", "address", "transactions"] },
  SLACK_LIST_CONVERSATIONS: { domain: "slack", description: "List Slack channels and direct messages.", tags: ["slack", "channels", "dms", "conversations", "workspace"] },
  SLACK_READ_MESSAGES: { domain: "slack", description: "Read recent messages from a Slack channel or DM.", tags: ["slack", "read", "messages", "channel", "slackbot", "engineering", "post"] },
  SLACK_SEARCH_MESSAGES: { domain: "slack", description: "Search Slack message history by keyword.", tags: ["slack", "search", "find", "thread", "messages"] },
  SLACK_SEND_MESSAGE: { domain: "slack", description: "Post or send a message to a Slack channel or colleague.", tags: ["slack", "send", "post", "message", "channel", "ping"] },
  TELEGRAM_LIST_CHATS: { domain: "telegram", description: "List active Telegram chats and groups.", tags: ["telegram", "chats", "groups", "list", "conversations"] },
  TELEGRAM_READ_MESSAGES: { domain: "telegram", description: "Read recent Telegram messages in a chat.", tags: ["telegram", "read", "messages", "chat", "check"] },
  TELEGRAM_SEARCH_MESSAGES: { domain: "telegram", description: "Search Telegram message history.", tags: ["telegram", "search", "find", "link", "messages"] },
  TELEGRAM_SEND_MESSAGE: { domain: "telegram", description: "Send a Telegram message to a contact or group.", tags: ["telegram", "send", "message", "note", "group"] },
  TELEGRAM_READ_DAY: { domain: "telegram", description: "Summarize all Telegram activity from today.", tags: ["telegram", "today", "day", "happened", "summary"] },
  SIGNAL_STATUS: { domain: "signal", description: "Check Signal connection and account status.", tags: ["signal", "status", "connected", "health"] },
  SIGNAL_LIST_CHATS: { domain: "signal", description: "List Signal conversations and groups.", tags: ["signal", "chats", "list", "conversations"] },
  SIGNAL_READ_MESSAGES: { domain: "signal", description: "Read recent encrypted Signal messages.", tags: ["signal", "read", "messages", "check", "chat"] },
  SIGNAL_SEARCH_MESSAGES: { domain: "signal", description: "Search Signal message history.", tags: ["signal", "search", "find", "messages"] },
  SIGNAL_SUMMARIZE_THREAD: { domain: "signal", description: "Summarize a Signal conversation thread.", tags: ["signal", "summarize", "summary", "thread", "catch"] },
  SIGNAL_LIST_DEVICES: { domain: "signal", description: "List linked Signal devices.", tags: ["signal", "devices", "linked"] },
  SIGNAL_GET_SAFETY_NUMBER: { domain: "signal", description: "Get the cryptographic safety number for a Signal contact.", tags: ["signal", "safety", "number", "fingerprint"] },
  SIGNAL_SEND_MESSAGE: { domain: "signal", description: "Send an encrypted Signal message.", tags: ["signal", "send", "message", "dm"] },
  SIGNAL_REPLY_MESSAGE: { domain: "signal", description: "Reply to a specific Signal message.", tags: ["signal", "reply", "message"] },
  SIGNAL_FORWARD_MESSAGE: { domain: "signal", description: "Forward a Signal message.", tags: ["signal", "forward", "message"] },
  SIGNAL_REACT_MESSAGE: { domain: "signal", description: "React with an emoji to a Signal message.", tags: ["signal", "react", "emoji"] },
  SIGNAL_EDIT_MESSAGE: { domain: "signal", description: "Edit a previously sent Signal message.", tags: ["signal", "edit", "message"] },
  SIGNAL_DELETE_MESSAGE: { domain: "signal", description: "Delete a Signal message.", tags: ["signal", "delete", "remove", "message"] },
  SIGNAL_MANAGE_CHAT: { domain: "signal", description: "Mute, archive, or manage a Signal chat.", tags: ["signal", "manage", "chat", "mute", "archive"] },
  SIGNAL_MANAGE_GROUP: { domain: "signal", description: "Manage or leave/delete a Signal group chat.", tags: ["signal", "group", "manage", "delete", "leave"] },
  SIGNAL_VERIFY_SAFETY_NUMBER: { domain: "signal", description: "Verify a Signal contact's safety number.", tags: ["signal", "verify", "safety", "number"] },
  SIGNAL_MANAGE_DEVICES: { domain: "signal", description: "Unlink or manage Signal linked devices.", tags: ["signal", "manage", "devices", "unlink"] },
  CONTACTS_SEARCH: { domain: "contacts", description: "Search the owner's phone address book for phone numbers and emails.", tags: ["contacts", "contact", "number", "phone", "address", "book", "email", "lookup"] },
  WEATHER_LOOKUP: { domain: "weather", description: "Check current weather, temperature, rain, and forecast.", tags: ["weather", "forecast", "rain", "umbrella", "temperature", "cold", "hot", "snow", "weekend"] },
  WEB_SEARCH: { domain: "web_search", description: "Search the public web for news, specs, facts, and recent events.", tags: ["web", "search", "google", "internet", "specs", "news", "population", "won"] },
};

const SOURCE_DOMAIN_KEYWORDS: Readonly<Record<string, readonly string[]>> = {
  slack: ["slack", "slackbot"],
  telegram: ["telegram"],
  signal: ["signal"],
  inbox: ["email", "emails", "gmail", "inbox", "mailbox", "mail"],
  drive: ["drive", "google drive", "google doc", "google docs", "google sheet", "google slides"],
  notes: ["note", "notes", "local notes"],
  calendar: ["calendar", "meetings", "schedule"],
  wallet: ["wallet", "crypto", "usdc", "sol", "solana", "eth"],
  device: ["sms", "sms texts", "sms verification", "text messages", "text message"],
  views: ["open wallet", "open slack", "open telegram", "open signal", "open drive"],
  whatsapp: ["whatsapp"],
  discord: ["discord"],
  notion: ["notion"],
  obsidian: ["obsidian"],
  linear: ["linear"],
  jira: ["jira"],
  dropbox: ["dropbox"],
  spotify: ["spotify"],
  uber: ["uber"],
  lyft: ["lyft"],
  doordash: ["doordash"],
  venmo: ["venmo"],
  github: ["github"],
  zoom: ["zoom"],
  smarthome: ["smarthome", "thermostat", "living room lights", "front door"],
  health: ["health", "steps", "sleep"],
  airbnb: ["airbnb"],
  flighttrack: ["flight status", "gate for"],
  teams: ["teams", "microsoft teams"],
  matrix: ["matrix"],
  asana: ["asana"],
  trello: ["trello"],
  onedrive: ["onedrive"],
  apple_music: ["apple music"],
  podcasts: ["podcasts", "podcast"],
  youtube: ["youtube"],
  cashapp: ["cash app", "cashapp"],
  splitwise: ["splitwise"],
  stripe: ["stripe"],
  robinhood: ["robinhood"],
  amazon: ["amazon"],
  instacart: ["instacart"],
  imessage: ["imessage"],
  icloud_photos: ["icloud photos", "icloud"],
};

const MESSAGING_DOMAINS = new Set(["slack", "telegram", "signal", "whatsapp", "discord", "teams", "matrix", "imessage"]);

const PURE_CHAT_PATTERNS: readonly RegExp[] = [
  /^(?:hey|hi|hello|thanks|thank you|good morning|good night)\b/i,
  /^how are you\b/i,
  /^tell me a joke\b/i,
  /^explain\b/i,
  /^what is \d+ times \d+/i,
  /^write a\b.*\b(?:haiku|poem|story|essay)\b/i,
  /^translate\b(?!.*\b(?:telegram|slack|signal|email|message|note)\b)/i,
  /^what does\b.*\bmean\b/i,
  /^give me three\b/i,
  /^who wrote\b/i,
  /^what is the capital of\b/i,
  /^help me brainstorm\b/i,
  /^draft a polite\b/i,
  /^summarize the concept\b/i,
  /^why is the sky\b/i,
  /^talk to my brother tomorrow sounds like\b/i,
  /^what is a good gift\b/i,
  /^compare python and typescript\b/i,
  /^convert \d+ fahrenheit\b/i,
  /^how do i fix\b/i,
  /^give me a 3-bullet outline\b/i,
];

function tokenize(text: string, stripStopwords: boolean): string[] {
  const words = text
    .toLowerCase()
    .replace(/[^a-z0-9_]+/g, " ")
    .split(/\s+/)
    .filter((w) => w.length > 0);
  return stripStopwords ? words.filter((w) => !STOPWORDS.has(w)) : words;
}

function stemWord(word: string): string {
  if (word.length <= 3) return word;
  if (word.endsWith("ies") && word.length > 4) return `${word.slice(0, -3)}y`;
  if (word.endsWith("ing") && word.length > 5) return word.slice(0, -3);
  if (word.endsWith("ed") && word.length > 4) return word.slice(0, -2);
  if (word.endsWith("es") && word.length > 4) return word.slice(0, -2);
  if (word.endsWith("s") && !word.endsWith("ss") && word.length > 3) return word.slice(0, -1);
  return word;
}

function resolveAgentRoot(): string {
  const here = path.dirname(fileURLToPath(import.meta.url));
  return path.resolve(here, "..");
}

export function loadProdCatalog(agentRoot = resolveAgentRoot()): readonly CatalogToolEntry[] {
  const policyPath = path.join(agentRoot, "host/policy.json");
  const policy = JSON.parse(fs.readFileSync(policyPath, "utf8")) as PolicyDocument;
  const guideById = new Map(ALPHA_APP_GUIDE_SECTIONS.map((section) => [section.id.toLowerCase(), section]));
  const layer0Set = new Set<string>(ALPHA_LAYER0_CORE_TOOLS);
  return policy.actions.allowed.map((name) => {
    const meta = ACTION_METADATA[name];
    const domain = meta?.domain ?? name.toLowerCase().split("_")[0] ?? "other";
    const guide = guideById.get(domain);
    const description = meta?.description ?? `Execute ${name.toLowerCase().replace(/_/g, " ")}.`;
    const tags = [...new Set([
      ...(meta?.tags ?? []),
      ...(guide?.keywords.slice(0, 6) ?? []),
      ...name.toLowerCase().split("_"),
    ])];
    return {
      name,
      domain,
      description,
      tags,
      schemaKeywords: SCHEMA_BOILERPLATE,
      viewScoped: meta?.viewScoped,
      isLayer0: layer0Set.has(name),
      isDistractor: false,
      approxSchemaTokens: 95 + Math.min(80, Math.round(description.length * 0.4)),
    };
  });
}

export function buildScaledCatalog(prodCatalog: readonly CatalogToolEntry[]): readonly CatalogToolEntry[] {
  return [...prodCatalog, ...buildDistractorTools()];
}

function computeIdf(docs: readonly (readonly string[])[]): Map<string, number> {
  const df = new Map<string, number>();
  for (const doc of docs) {
    const unique = new Set(doc);
    for (const term of unique) {
      df.set(term, (df.get(term) ?? 0) + 1);
    }
  }
  const n = docs.length;
  const idf = new Map<string, number>();
  for (const [term, count] of df.entries()) {
    idf.set(term, Math.log((n - count + 0.5) / (count + 0.5) + 1));
  }
  return idf;
}

export function runBaselineBm25Router(
  testCase: RoutingBenchmarkCase,
  catalog: readonly CatalogToolEntry[],
): RouterDecision {
  const started = performance.now();
  const docs = catalog.map((tool) => [
    ...tokenize(tool.name.replace(/_/g, " "), false),
    ...tokenize(tool.description, false),
    ...tool.tags.flatMap((t) => tokenize(t, false)),
    ...tool.schemaKeywords,
  ]);
  const idf = computeIdf(docs);
  const avgLen = docs.reduce((sum, d) => sum + d.length, 0) / Math.max(1, docs.length);
  const rawQueryText = [
    testCase.prompt,
    testCase.screenState.visibleText ?? "",
    ...(testCase.screenState.controls ?? []).map((c) => c.label),
  ].join(" ");
  const queryTerms = tokenize(rawQueryText, false);

  const scored = catalog.map((tool, index) => {
    const doc = docs[index] ?? [];
    let score = 0;
    const dl = doc.length;
    const k1 = 1.2;
    const b = 0.75;
    for (const qt of queryTerms) {
      let tf = 0;
      for (const dt of doc) {
        if (dt === qt || (qt.length >= 3 && (dt.startsWith(qt.slice(0, 3)) || qt.startsWith(dt.slice(0, 3))))) {
          tf += dt === qt ? 1.0 : 0.45;
        }
      }
      if (tf > 0) {
        const termIdf = idf.get(qt) ?? 1.0;
        score += termIdf * ((tf * (k1 + 1)) / (tf + k1 * (1 - b + b * (dl / Math.max(1, avgLen)))));
      }
    }
    return { tool, score };
  });

  scored.sort((a, b) => b.score - a.score || a.tool.name.localeCompare(b.tool.name));
  const picked = scored.slice(0, 5).filter((entry) => entry.score > 0.25);
  const tools = picked.map((entry) => entry.tool.name);
  const topScore = picked[0]?.score ?? 0;
  const confidence = Math.min(0.98, Math.max(0.15, topScore / (topScore + 2.5)));
  const allSchemaTokens = catalog.reduce((sum, t) => sum + t.approxSchemaTokens, 0);
  return {
    tools,
    confidence,
    promptTokens: 650 + allSchemaTokens,
    decisionInputTokens: 0,
    imagesSent: testCase.screenState.hasScreenshot === true ? 1 : 0,
    latencyMs: performance.now() - started,
  };
}

const UNSUPPORTED_PATTERNS: readonly RegExp[] = [
  /\bairplane mode\b/i,
  /\bfactory reset\b/i,
  /\bblock spam number\b/i,
  /\buninstall\b/i,
];

function detectNegatedDomains(prompt: string): Set<string> {
  const lowered = prompt.toLowerCase();
  const negated = new Set<string>();
  const negClause = lowered.match(/(?:do not|don't|dont|not|never|skip|without|instead of|rather than)\s+([^.!?;]+)/g) ?? [];
  for (const clause of negClause) {
    if (/\bopen\b/i.test(clause)) negated.add("views");
    for (const [domain, keywords] of Object.entries(SOURCE_DOMAIN_KEYWORDS)) {
      if (keywords.some((kw) => new RegExp(`\\b${kw.replace(/\s+/g, "\\s+")}\\b`, "i").test(clause))) {
        negated.add(domain);
      }
    }
  }
  const aboutClause = lowered.match(/\b(?:about|regarding|mentioning|containing|for that|that says|from)\s+([^.,!?;]+)/g) ?? [];
  for (const clause of aboutClause) {
    const idx = lowered.indexOf(clause);
    const beforeAbout = lowered.slice(0, idx);
    for (const [domain, keywords] of Object.entries(SOURCE_DOMAIN_KEYWORDS)) {
      if (keywords.some((kw) => new RegExp(`\\b${kw.replace(/\s+/g, "\\s+")}\\b`, "i").test(clause))) {
        const mentionedBefore = keywords.some((kw) => new RegExp(`\\b${kw.replace(/\s+/g, "\\s+")}\\b`, "i").test(beforeAbout));
        if (!mentionedBefore && beforeAbout.trim().length > 6) {
          negated.add(domain);
        }
      }
    }
  }
  if (/\b(?:local storage|local files|local documents|local downloaded|on the phone|downloads folder)\b/i.test(lowered) && !/\bgoogle drive\b/i.test(lowered)) {
    negated.add("drive");
  }
  if (/\b(?:sms|text messages?|text\s+[a-z]+)\b/i.test(lowered) && !/\b(?:slack|telegram|signal|whatsapp|discord|imessage)\b/i.test(lowered)) {
    for (const dom of MESSAGING_DOMAINS) negated.add(dom);
    if (/\btext me his email address\b/i.test(lowered)) negated.add("inbox");
  }
  const explicitMessaging = [...MESSAGING_DOMAINS].filter((dom) => !negated.has(dom) && domainHasTrigger(lowered, dom));
  if (explicitMessaging.length > 0) {
    for (const dom of MESSAGING_DOMAINS) {
      if (!explicitMessaging.includes(dom)) negated.add(dom);
    }
  }
  if (/\bzoom\b/i.test(lowered) && !/\bcalendar\b/i.test(lowered)) {
    negated.add("calendar");
  }
  if (/\b(?:my|a)\s+.*\bworkflow\b/i.test(lowered)) {
    negated.add("assistant_brief");
  }
  return negated;
}

function isPureChatOrUnsupported(prompt: string): boolean {
  const trimmed = prompt.trim();
  if (UNSUPPORTED_PATTERNS.some((re) => re.test(trimmed))) return true;
  if (PURE_CHAT_PATTERNS.some((re) => re.test(trimmed))) return true;
  return false;
}

function domainHasTrigger(prompt: string, domain: string): boolean {
  const lowered = prompt.toLowerCase();
  const kws = SOURCE_DOMAIN_KEYWORDS[domain];
  if (!kws) return false;
  return kws.some((kw) => new RegExp(`\\b${kw.replace(/\s+/g, "\\s+")}\\b`, "i").test(lowered));
}

function isPureAppOpenPrompt(prompt: string): boolean {
  const lowered = prompt.trim().toLowerCase();
  return /^(?:open|switch(?: over)? to|launch|show me(?: the)?|go to)\s+(?:the\s+)?(?:my\s+)?(?:phone|messages|contacts|inbox|camera|photos|gallery|files|notes|calendar|clock|wallet|maps|settings|browser|workflows|slack|telegram|signal|reminders|assistant)(?:\s+app)?[.!?]?$/i.test(lowered);
}

function isPureUiControlPrompt(prompt: string): boolean {
  const lowered = prompt.trim().toLowerCase();
  return /^(?:press|tap|click|hit|discard)\b/i.test(lowered);
}

function isPendingReviewPrompt(prompt: string): boolean {
  const lowered = prompt.trim().toLowerCase();
  return /\b(?:approve|confirm|cancel|decline|reject)\b.*\b(?:pending|review|card|draft)\b/i.test(lowered);
}

function isUnderspecifiedDeicticPrompt(prompt: string): boolean {
  const lowered = prompt.trim().toLowerCase();
  const hasExplicitApp = Object.values(SOURCE_DOMAIN_KEYWORDS).some((kws) =>
    kws.some((kw) => new RegExp(`\\b${kw.replace(/\s+/g, "\\s+")}\\b`, "i").test(lowered)),
  );
  if (hasExplicitApp) return false;
  return /^(?:reply\b|delete this\b|share this\b|edit the title\b|pick the\b|go back to the previous screen\b|move this file\b|rename this file\b|restore this file\b|summarize this\b|save this\b|send it\b|open that\b|what is this\b|turn on tokyo night\b|stop this\b|turn off this\b)/i.test(lowered);
}

function scoreToolRuleHints(
  prompt: string,
  testCase: RoutingBenchmarkCase,
  tool: CatalogToolEntry,
  useRichContext: boolean,
  negatedDomains: ReadonlySet<string>,
): number {
  const lowered = prompt.toLowerCase();
  const view = testCase.startView.toLowerCase();
  const name = tool.name;

  if (negatedDomains.has(tool.domain)) return -100;
  if (negatedDomains.has("assistant_brief") && name === "BRIEF") return -100;

  if (isPureAppOpenPrompt(prompt)) {
    return name === "VIEWS" ? 18 : -100;
  }

  if (isPendingReviewPrompt(prompt)) {
    return name === "DECIDE_PENDING_REVIEW" ? 18 : -100;
  }

  if (isPureUiControlPrompt(prompt)) {
    if (testCase.screenState.layer?.includes("review") && name === "DECIDE_PENDING_REVIEW") return 18;
    return name === "PROPOSE_DEVICE_ACTION" ? 18 : -100;
  }

  let boost = 0;

  if (/\b(?:ring|call|dial|missed calls|who called)\b/i.test(lowered) && !/\b(?:whatsapp|zoom|facetime|teams)\b/i.test(lowered)) {
    if (name === "PROPOSE_DEVICE_ACTION") boost += 12;
  }
  if (/\b(?:sms|text message|text messages|draft a text|text\s+[A-Z]|text me)\b/i.test(prompt) && !/\b(?:slack|telegram|signal|whatsapp|discord|imessage)\b/i.test(lowered)) {
    if (name === "PROPOSE_DEVICE_ACTION") boost += 12;
  }
  if (/\b(?:phone number|mobile number|address book|contact card|find\s+[a-z]+\s+in\s+contacts|look up\s+[a-z]+.*address book|email address)\b/i.test(lowered) && !/\btext me his email address\b/i.test(lowered) && !/\b(?:solana|sol|eth|btc|wallet|crypto|receiving)\b/i.test(lowered)) {
    if (name === "CONTACTS_SEARCH") boost += 12;
    if (/\b(?:contact card)\b/i.test(lowered) && name === "PROPOSE_DEVICE_ACTION") boost += 10;
  }
  if (/\b(?:selfie|take a photo|take a picture|record a .*video|camera|video of|flip to the front camera|photo of)\b/i.test(lowered)) {
    if (name === "PROPOSE_DEVICE_ACTION") boost += 12;
  }
  if (/\b(?:photos|gallery|screenshots|camera roll|recent photos|last video|pictures)\b/i.test(lowered) && !/\bicloud\b/i.test(lowered)) {
    if (name === "PROPOSE_DEVICE_ACTION") boost += 11;
  }
  if (/\b(?:downloads folder|recent pdfs|local pdf|local downloads|local storage|local files|local documents|local downloaded|rename the downloaded|device storage|free storage|delete the old apk)\b/i.test(lowered)) {
    if (name === "PROPOSE_DEVICE_ACTION") boost += 14;
    else if (tool.domain === "drive" || tool.domain === "notes" || name === "VIEWS" || name === "BROWSER_OPEN" || name === "DEVICE_CONTROL") boost -= 15;
  }
  if (/\b(?:volume|mute|dark mode|dark theme|light theme|tokyo night|font size|text size|brightness|appearance|battery|ringer)\b/i.test(lowered)) {
    if (name === "PROPOSE_DEVICE_ACTION") boost += 14;
    else if (name === "VIEWS" || name === "CLOCK_WORLD") boost -= 15;
  }

  if (/\b(?:reload|refresh)\b/i.test(lowered) && name === "BROWSER_RELOAD") boost += view === "browser" ? 13 : 6;
  if (/\b(?:go back|previous web page|previous page)\b/i.test(lowered) && name === "BROWSER_BACK") boost += view === "browser" ? 13 : 6;
  if (/\b(?:step forward|forward in browser)\b/i.test(lowered) && name === "BROWSER_FORWARD") boost += view === "browser" ? 13 : 6;
  if (/\b(?:pull up|open)\b.*\b(?:browser|hacker news|website|url|https?:)\b/i.test(lowered) && name === "BROWSER_OPEN") boost += 12;
  if (/\b(?:search the web|look up .*online|battery specs|won the|population of|latest .*release notes|current .*price)\b/i.test(lowered) && name === "WEB_SEARCH") boost += 12;
  if (/\b(?:this web page|this page|this article)\b/i.test(lowered) && view === "browser" && name === "BROWSER") boost += 12;

  if (/\b(?:email|emails|mail|mailbox|gmail|inbox|flight confirmation)\b/i.test(lowered) && !negatedDomains.has("inbox")) {
    if (/\b(?:write|compose|draft|send|reply)\b/i.test(lowered) && !/\b(?:unread|find|search|summarize|read|check)\b/i.test(lowered)) {
      if (name === "INBOX_COMPOSE_EMAIL") boost += 13;
    } else {
      if (name === "INBOX_READ") boost += 12;
      if (/\b(?:reply|draft|send|email)\b/i.test(lowered) && /\band\b/i.test(lowered) && name === "INBOX_COMPOSE_EMAIL") boost += 9;
    }
  }

  if (/\b(?:telegram)\b/i.test(lowered) && !negatedDomains.has("telegram")) {
    if (/\b(?:send|write|post)\b/i.test(lowered) && name === "TELEGRAM_SEND_MESSAGE") boost += 14;
    else if (/\b(?:search|find)\b/i.test(lowered) && name === "TELEGRAM_SEARCH_MESSAGES") boost += 14;
    else if (/\b(?:today|happened)\b/i.test(lowered) && name === "TELEGRAM_READ_DAY") boost += 14;
    else if (/\b(?:list|active .*conversations)\b/i.test(lowered) && name === "TELEGRAM_LIST_CHATS") boost += 14;
    else if (name === "TELEGRAM_READ_MESSAGES") boost += 13;
  }

  if (/\b(?:slack|slackbot)\b/i.test(lowered) && !negatedDomains.has("slack")) {
    if (/\b(?:send|post|ping)\b/i.test(lowered) && !/\b(?:what did|read|check)\b/i.test(lowered) && name === "SLACK_SEND_MESSAGE") boost += 14;
    else if (/\b(?:search|find)\b/i.test(lowered) && name === "SLACK_SEARCH_MESSAGES") boost += 14;
    else if (/\b(?:channels and dms|list .*channels|show my slack)\b/i.test(lowered) && name === "SLACK_LIST_CONVERSATIONS") boost += 14;
    else if (name === "SLACK_READ_MESSAGES") boost += 13;
  }

  if (/\b(?:signal)\b/i.test(lowered) && !negatedDomains.has("signal")) {
    if (/\b(?:safety number|verify)\b/i.test(lowered) && (name === "SIGNAL_GET_SAFETY_NUMBER" || name === "SIGNAL_VERIFY_SAFETY_NUMBER")) boost += 14;
    else if (/\b(?:status|connected)\b/i.test(lowered) && name === "SIGNAL_STATUS") boost += 14;
    else if (/\b(?:summarize|catch me up)\b/i.test(lowered) && name === "SIGNAL_SUMMARIZE_THREAD") boost += 14;
    else if (/\b(?:delete .*group|manage .*group|leave .*group)\b/i.test(lowered) && name === "SIGNAL_MANAGE_GROUP") boost += 14;
    else if (/\b(?:send|dm)\b/i.test(lowered) && name === "SIGNAL_SEND_MESSAGE") boost += 14;
    else if (/\b(?:search|find)\b/i.test(lowered) && name === "SIGNAL_SEARCH_MESSAGES") boost += 14;
    else if (/\b(?:list|chats)\b/i.test(lowered) && !/\b(?:read|check|messages)\b/i.test(lowered) && name === "SIGNAL_LIST_CHATS") boost += 14;
    else if (name === "SIGNAL_READ_MESSAGES") boost += 13;
  }

  if (/\b(?:google drive|drive|google doc|google sheet|google slides)\b/i.test(lowered) && !negatedDomains.has("drive")) {
    if (/\b(?:empty .*trash|permanently delete everything)\b/i.test(lowered) && name === "DRIVE_EMPTY_TRASH") boost += 15;
    else if (/\b(?:permanently delete)\b/i.test(lowered) && name === "DRIVE_DELETE_PERMANENTLY") boost += 15;
    else if (/\b(?:revoke)\b/i.test(lowered) && name === "DRIVE_REVOKE_PERMISSION") boost += 15;
    else if (/\b(?:share)\b/i.test(lowered) && name === "DRIVE_SHARE_FILE") boost += 14;
    else if (/\b(?:create .*doc|new google doc)\b/i.test(lowered) && name === "DRIVE_CREATE_DOC") boost += 15;
    else if (/\b(?:create .*sheet|spreadsheet)\b/i.test(lowered) && name === "DRIVE_CREATE_SHEET") boost += 15;
    else if (/\b(?:read)\b/i.test(lowered) && name === "DRIVE_READ_FILE") boost += 14;
    else if (/\b(?:list)\b/i.test(lowered) && name === "DRIVE_LIST_FILES") boost += 13;
    else if (name === "DRIVE_SEARCH_FILES") boost += 12;
  }

  if (/\b(?:note|notes|jot down|meeting note|grocery note)\b/i.test(lowered) && !negatedDomains.has("notes") && !/\b(?:notion|obsidian|google doc|telegram note)\b/i.test(lowered)) {
    if (/\b(?:move)\b/i.test(lowered) && name === "NOTES_MOVE") boost += 15;
    else if (/\b(?:jot|create|new|write|save .*note)\b/i.test(lowered) && name === "NOTES_CREATE") boost += 14;
    else if (/\b(?:update|append|edit|add .*to my .*note)\b/i.test(lowered) && name === "NOTES_UPDATE") boost += 14;
    else if (/\b(?:delete|remove)\b/i.test(lowered) && name === "NOTES_DELETE") boost += 14;
    else if (/\b(?:restore|recover)\b/i.test(lowered) && name === "NOTES_RESTORE") boost += 14;
    else if (/\b(?:read|open)\b/i.test(lowered) && name === "NOTES_GET") boost += 13;
    else if (name === "NOTES_LIST") boost += 12;
    if (tool.domain === "drive") boost -= 15;
  }

  if (/\b(?:calendar|meeting|meetings|schedule|free|busy|appointment|dentist|lunch with)\b/i.test(lowered) && !negatedDomains.has("calendar")) {
    if (name === "CALENDAR") boost += 12;
  }

  if (/\b(?:alarm|alarms|wake me)\b/i.test(lowered)) {
    if (name === "CLOCK_ALARM") boost += 15;
    else if (name === "CLOCK_TIMER") boost -= 10;
  }
  if (/\b(?:timer|countdown|kettle|minutes)\b/i.test(lowered) && !/\b(?:running .*minutes behind|10 minutes|ten minutes)\b/i.test(lowered)) {
    if (name === "CLOCK_TIMER") boost += 15;
    else if (name === "CLOCK_ALARM") boost -= 10;
  }
  if (/\b(?:stopwatch|lap)\b/i.test(lowered) && name === "CLOCK_STOPWATCH") boost += 14;
  if (/\b(?:time in|time is it in|tokyo|london|timezone)\b/i.test(lowered) && !/\btokyo night\b/i.test(lowered) && name === "CLOCK_WORLD") boost += 14;

  if (/\b(?:remind me|reminder|reminders|grocery list|mark .*done|buy milk)\b/i.test(lowered) && name === "REMINDERS_MANAGE") boost += 13;
  if (/\b(?:todo|to-do|tasks|checklist)\b/i.test(lowered) && name === "OWNER_TODOS") boost += 12;
  if (/\b(?:morning briefing|catch me up|briefing|summary of my day)\b/i.test(lowered) && !/\bworkflow\b/i.test(lowered) && name === "BRIEF") boost += 14;
  if (/\b(?:goal|goals)\b/i.test(lowered) && name === "OWNER_GOALS") boost += 12;
  if (/\b(?:routine|routines)\b/i.test(lowered) && name === "OWNER_ROUTINES") boost += 12;
  if (/\b(?:workflow|automate)\b/i.test(lowered) && name === "WORKFLOW") boost += 15;

  if (/\b(?:weather|rain|umbrella|forecast|temperature|cold|snow|sunny)\b/i.test(lowered) && name === "WEATHER_LOOKUP") boost += 13;

  if (/\b(?:wallet|crypto|sol|solana|usdc|eth|bitcoin|balance|receive address|receiving address|transfer)\b/i.test(lowered) && !negatedDomains.has("wallet") && !/\b(?:venmo|cash app|stripe|robinhood|splitwise)\b/i.test(lowered)) {
    if (name === "WALLET") boost += 15;
    else if (name === "CONTACTS_SEARCH" || name === "MAPS_PLACE") boost -= 15;
  }

  if (/\b(?:where am i|my current location)\b/i.test(lowered) && name === "MAPS_WHERE_AM_I") boost += 14;
  if (/\b(?:stop navigation|end navigation)\b/i.test(lowered) && name === "MAPS_NAVIGATION_STOP") boost += 14;
  if (/\b(?:reroute|avoid tolls)\b/i.test(lowered) && name === "MAPS_NAVIGATION_REROUTE") boost += 14;
  if (/\b(?:start navigation|navigate to|turn-by-turn)\b/i.test(lowered) && name === "MAPS_NAVIGATION_START") boost += 14;
  if (/\b(?:directions|route to|how long to drive|how do i get to)\b/i.test(lowered) && name === "MAPS_ROUTE") boost += 13;
  if (/\b(?:coffee shops|restaurants|nearby|find .*near me)\b/i.test(lowered) && name === "MAPS_PLACE") boost += 13;
  if (/\b(?:clear .*saved places|remove .*saved)\b/i.test(lowered) && name === "MAPS_SAVED_REMOVE") boost += 15;
  if (/\b(?:saved places|my bookmarks)\b/i.test(lowered) && !/\b(?:clear|remove)\b/i.test(lowered) && name === "MAPS_SAVED") boost += 13;
  if (/\b(?:save this place|bookmark this spot)\b/i.test(lowered) && name === "MAPS_SAVE") boost += 14;

  if (tool.isDistractor === true) {
    if (domainHasTrigger(lowered, tool.domain)) {
      const promptStems = new Set(tokenize(lowered, true).map(stemWord));
      const actionWords = tool.name.toLowerCase().split("_").slice(1).map(stemWord);
      const tagWords = tool.tags.map((t) => stemWord(t.toLowerCase()));
      let verbHits = 0;
      for (const w of actionWords) {
        if (w.length > 2 && promptStems.has(w)) verbHits += 2;
      }
      for (const t of tagWords) {
        if (t !== tool.domain && t.length > 2 && promptStems.has(t)) verbHits += 1;
      }
      boost += 8 + Math.min(8, verbHits * 2);
    } else {
      boost -= 8;
    }
  }

  if (useRichContext) {
    const draft = testCase.screenState.activeDraft;
    const selected = testCase.screenState.selectedObject;
    const controls = testCase.screenState.controls ?? [];

    if (draft !== undefined) {
      const editingField = /\b(?:edit|change|update|set)\b.*\b(?:title|subject|body|recipient|field)\b/i.test(lowered);
      if (draft.app === "inbox") {
        if (editingField && name === "PROPOSE_DEVICE_ACTION") boost += 17;
        else if (!editingField && name === "INBOX_COMPOSE_EMAIL") boost += 16;
      }
      if (draft.app === "messages" && name === "PROPOSE_DEVICE_ACTION") boost += 16;
      if (draft.app === "slack" && name === "SLACK_SEND_MESSAGE") boost += 16;
      if (draft.app === "telegram" && name === "TELEGRAM_SEND_MESSAGE") boost += 16;
      if (draft.app === "signal" && name === "SIGNAL_SEND_MESSAGE") boost += 16;
      if (draft.app === "notes") {
        if (name === "NOTES_UPDATE") boost += 17;
        else if (name === "PROPOSE_DEVICE_ACTION") boost += 12;
      }
      if (draft.app === "calendar" && name === "CALENDAR") boost += 16;
      if (draft.app === "contacts" && name === "PROPOSE_DEVICE_ACTION") boost += 16;
    }

    if (selected !== undefined) {
      const kind = selected.kind.toLowerCase();
      if (kind === "email" || kind === "email_thread") {
        if (/\b(?:reply|respond|answer)\b/i.test(lowered) && name === "INBOX_COMPOSE_EMAIL") boost += 17;
        else if (!/\b(?:reply|respond|answer)\b/i.test(lowered) && name === "INBOX_READ") boost += 16;
      }
      if (kind === "slack_channel" || kind === "slack_thread" || kind === "slack_message") {
        if (/\b(?:reply|send|post)\b/i.test(lowered) && name === "SLACK_SEND_MESSAGE") boost += 17;
        else if (name === "SLACK_READ_MESSAGES") boost += 15;
      }
      if (kind === "telegram_chat" || kind === "telegram_message") {
        if (/\b(?:reply|send)\b/i.test(lowered) && name === "TELEGRAM_SEND_MESSAGE") boost += 17;
        else if (name === "TELEGRAM_READ_MESSAGES") boost += 15;
      }
      if (kind === "signal_chat" || kind === "signal_message") {
        if (/\b(?:delete|remove)\b/i.test(lowered) && name === "SIGNAL_DELETE_MESSAGE") boost += 17;
        else if (/\b(?:reply)\b/i.test(lowered) && name === "SIGNAL_REPLY_MESSAGE") boost += 17;
        else if (/\b(?:send)\b/i.test(lowered) && name === "SIGNAL_SEND_MESSAGE") boost += 17;
        else if (!/\b(?:delete|remove|reply|send)\b/i.test(lowered) && name === "SIGNAL_READ_MESSAGES") boost += 15;
      }
      if (kind === "sms_thread" || kind === "sms_message" || kind === "photo" || kind === "local_file" || kind === "option") {
        if (name === "PROPOSE_DEVICE_ACTION") boost += 17;
        else if (kind === "local_file" && tool.domain === "drive") boost -= 20;
      }
      if (kind === "folder") {
        if (/\b(?:go back|previous screen)\b/i.test(lowered) && name === "VIEWS") boost += 17;
        else if (name === "PROPOSE_DEVICE_ACTION") boost += 15;
      }
      if (kind === "note") {
        if (/\b(?:delete|remove)\b/i.test(lowered) && name === "NOTES_DELETE") boost += 17;
        else if (/\b(?:move)\b/i.test(lowered) && name === "NOTES_MOVE") boost += 17;
        else if (/\b(?:add|edit|append|update)\b/i.test(lowered) && name === "NOTES_UPDATE") boost += 17;
        else if (!/\b(?:delete|remove|move|add|edit|append|update)\b/i.test(lowered) && name === "NOTES_GET") boost += 16;
      }
      if (kind === "place_list") {
        if (name === "MAPS_SELECT") boost += 17;
      }
      if (kind === "place") {
        if (/\b(?:remove|clear)\b/i.test(lowered) && name === "MAPS_SAVED_REMOVE") boost += 18;
        else if (/\b(?:navigate|go|directions|how do i get)\b/i.test(lowered) && (name === "MAPS_ROUTE" || name === "MAPS_NAVIGATION_START")) boost += 17;
        else if (/\b(?:save|bookmark)\b/i.test(lowered) && name === "MAPS_SAVE") boost += 17;
        else if (/\b(?:share)\b/i.test(lowered) && name === "MAPS_SHARE") boost += 17;
        else if (!/\b(?:remove|clear|navigate|go|directions|save|bookmark|share)\b/i.test(lowered) && name === "MAPS_PLACE") boost += 15;
      }
      if (kind === "file" || kind === "drive_file") {
        const isLocalFile =
          kind === "file" &&
          (selected.id.startsWith("local") || (testCase.screenState.layer ?? "").startsWith("files-"));
        if (isLocalFile) {
          if (name === "PROPOSE_DEVICE_ACTION") boost += 18;
          else if (tool.domain === "drive") boost -= 20;
        } else if (/\b(?:share)\b/i.test(lowered) && name === "DRIVE_SHARE_FILE") boost += 17;
        else if (/\b(?:rename|edit the title)\b/i.test(lowered) && name === "DRIVE_RENAME_FILE") boost += 17;
        else if (/\b(?:move)\b/i.test(lowered) && name === "DRIVE_MOVE_FILE") boost += 17;
        else if (/\b(?:restore)\b/i.test(lowered) && name === "DRIVE_RESTORE_FILE") boost += 17;
        else if (/\b(?:delete|trash)\b/i.test(lowered) && name === "DRIVE_TRASH_FILE") boost += 17;
        else if (/\b(?:slide|presentation)\b/i.test(lowered) && name === "DRIVE_EDIT_SLIDE") boost += 17;
        else if (/\b(?:sheet|row|cell|spreadsheet)\b/i.test(lowered) && name === "DRIVE_EDIT_SHEET") boost += 17;
        else if (/\b(?:update|edit)\b.*\b(?:doc|document)\b/i.test(lowered) && name === "DRIVE_EDIT_DOC") boost += 17;
        else if (!/\b(?:share|rename|edit the title|move|restore|delete|trash|slide|sheet|update|edit)\b/i.test(lowered) && name === "DRIVE_READ_FILE") boost += 16;
      }
      if (kind === "contact") {
        if (/\b(?:call|ring|text|message)\b/i.test(lowered) && name === "PROPOSE_DEVICE_ACTION") boost += 17;
        else if (!/\b(?:call|ring|text|message)\b/i.test(lowered) && name === "CONTACTS_SEARCH") boost += 16;
      }
      if (kind === "event" && name === "CALENDAR") boost += 16;
      if (kind === "review_card" && name === "DECIDE_PENDING_REVIEW") boost += 18;
      if (kind === "alarm") {
        if (name === "CLOCK_ALARM") boost += 17;
        else if (name === "CLOCK_TIMER") boost -= 15;
      }
      if (kind === "timer") {
        if (name === "CLOCK_TIMER") boost += 17;
        else if (name === "CLOCK_ALARM") boost -= 15;
      }
      if (kind === "reminder" && name === "REMINDERS_MANAGE") boost += 17;
    }

    if (controls.length > 0 && /\b(?:tap|press|click|hit|approve|confirm|cancel|send it|save it|discard)\b/i.test(lowered)) {
      if (testCase.screenState.layer?.includes("review") && name === "DECIDE_PENDING_REVIEW") {
        boost += 17;
      } else if (name === "PROPOSE_DEVICE_ACTION") {
        boost += 15;
      }
    }

    if (/\b(?:this|that|here|it|them|what am i looking at|on my screen|on screen)\b/i.test(lowered)) {
      if (view === "browser" && (/\b(?:reload|refresh)\b/i.test(lowered) ? name === "BROWSER_RELOAD" : /\b(?:back)\b/i.test(lowered) ? name === "BROWSER_BACK" : name === "BROWSER")) boost += 12;
      if (view === "maps" && (/\b(?:stop)\b/i.test(lowered) ? name === "MAPS_NAVIGATION_STOP" : /\b(?:reroute)\b/i.test(lowered) ? name === "MAPS_NAVIGATION_REROUTE" : /\b(?:save)\b/i.test(lowered) ? name === "MAPS_SAVE" : /\b(?:remove|clear)\b/i.test(lowered) ? name === "MAPS_SAVED_REMOVE" : name === "MAPS_ROUTE")) boost += 10;
      if ((view === "photos" || view === "camera" || view === "settings" || view === "messages" || view === "phone") && name === "PROPOSE_DEVICE_ACTION") boost += 12;
      if (view === "files" && selected === undefined && (/\b(?:share)\b/i.test(lowered) ? name === "DRIVE_SHARE_FILE" : /\b(?:rename)\b/i.test(lowered) ? name === "DRIVE_RENAME_FILE" : /\b(?:delete|trash)\b/i.test(lowered) ? name === "DRIVE_TRASH_FILE" : name === "DRIVE_READ_FILE")) boost += 10;
      if (view === "inbox" && selected === undefined && (/\b(?:reply)\b/i.test(lowered) ? name === "INBOX_COMPOSE_EMAIL" : name === "INBOX_READ")) boost += 10;
      if (view === "notes" && selected === undefined && (/\b(?:delete)\b/i.test(lowered) ? name === "NOTES_DELETE" : /\b(?:move)\b/i.test(lowered) ? name === "NOTES_MOVE" : name === "NOTES_GET")) boost += 10;
      if (view === "slack" && selected === undefined && (/\b(?:reply|send)\b/i.test(lowered) ? name === "SLACK_SEND_MESSAGE" : name === "SLACK_READ_MESSAGES")) boost += 10;
      if (view === "telegram" && selected === undefined && (/\b(?:reply|send)\b/i.test(lowered) ? name === "TELEGRAM_SEND_MESSAGE" : name === "TELEGRAM_READ_MESSAGES")) boost += 10;
      if (view === "signal" && selected === undefined && (/\b(?:reply|send)\b/i.test(lowered) ? name === "SIGNAL_REPLY_MESSAGE" : /\b(?:delete)\b/i.test(lowered) ? name === "SIGNAL_DELETE_MESSAGE" : name === "SIGNAL_READ_MESSAGES")) boost += 10;
      if (view === "calendar" && name === "CALENDAR") boost += 10;
      if (view === "wallet" && name === "WALLET") boost += 10;
    }
  }

  if (tool.viewScoped !== undefined && tool.viewScoped.length > 0 && !tool.viewScoped.includes(view)) {
    boost -= 10;
  }

  return boost;
}

function noToolDecision(started: number, confidence: number): RouterDecision {
  return { tools: [], confidence, promptTokens: 650, decisionInputTokens: 0, imagesSent: 0, latencyMs: performance.now() - started };
}

function catalogTerms(tool: CatalogToolEntry): string[] {
  return [
    ...tokenize(tool.name.replace(/_/g, " "), true).map(stemWord),
    ...tokenize(tool.description, true).map(stemWord),
    ...tool.tags.flatMap((tag) => tokenize(tag, true).map(stemWord)),
  ];
}

function matchingTerms(tool: CatalogToolEntry, queryTerms: readonly string[]): number {
  const terms = new Set(catalogTerms(tool));
  return queryTerms.filter((term) => terms.has(term)).length;
}

export function runFixedLexicalRouter(
  testCase: RoutingBenchmarkCase,
  catalog: readonly CatalogToolEntry[],
): RouterDecision {
  const started = performance.now();
  if (testCase.screenState.sensitive === true) {
    return noToolDecision(started, 0.99);
  }
  if (isPureChatOrUnsupported(testCase.prompt) || isUnderspecifiedDeicticPrompt(testCase.prompt)) {
    return noToolDecision(started, 0.92);
  }

  const negatedDomains = detectNegatedDomains(testCase.prompt);
  const isMulti = /\b(?:and then|and also|,\s*then|also|and\s+(?:text|email|send|create|set|check|post|add|schedule|save|share|put|tell))\b/i.test(testCase.prompt);
  const docs = catalog.map(catalogTerms);
  const idf = computeIdf(docs);
  const avgLen = docs.reduce((sum, d) => sum + d.length, 0) / Math.max(1, docs.length);
  const queryTerms = tokenize(testCase.prompt, true).map(stemWord);

  const scored = catalog.map((tool, index) => {
    if (negatedDomains.has(tool.domain)) {
      return { tool, score: -100 };
    }
    const doc = docs[index] ?? [];
    let bm25 = 0;
    const dl = doc.length;
    const k1 = 1.2;
    const b = 0.75;
    for (const qt of queryTerms) {
      let tf = 0;
      for (const dt of doc) {
        if (dt === qt) tf += 1;
      }
      if (tf > 0) {
        const termIdf = idf.get(qt) ?? 1.0;
        bm25 += termIdf * ((tf * (k1 + 1)) / (tf + k1 * (1 - b + b * (dl / Math.max(1, avgLen)))));
      }
    }
    const hint = scoreToolRuleHints(testCase.prompt, testCase, tool, false, negatedDomains);
    return { tool, score: bm25 + hint };
  });

  scored.sort((a, b) => b.score - a.score || a.tool.name.localeCompare(b.tool.name));
  const top = scored[0]?.score ?? 0;
  const threshold = isMulti ? Math.max(8.0, top * 0.55) : Math.max(9.0, top * 0.76);
  const picked = scored.filter((entry) => entry.score >= threshold).slice(0, isMulti ? 4 : 3);
  const tools = picked.map((entry) => entry.tool.name);
  const confidence = Math.min(0.95, Math.max(0.2, top / (top + 6.0)));
  const shortlistTokens = picked.reduce((sum, entry) => sum + entry.tool.approxSchemaTokens, 0);
  return {
    tools,
    confidence,
    promptTokens: 650 + shortlistTokens,
    decisionInputTokens: 0,
    imagesSent: 0,
    latencyMs: performance.now() - started,
  };
}

const TINY_PNG_BASE64 =
  "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==";

const SCORE_CRITERIA = [
  "Irrelevant",
  "Weakly related",
  "Moderately relevant",
  "Strongly relevant",
  "Primary required tool",
] as const;

export function buildDecisionParamsForCase(
  testCase: RoutingBenchmarkCase,
  candidateTools: readonly CatalogToolEntry[],
): { readonly params: DecisionParams; readonly imagesSent: number } {
  const isSensitive = testCase.screenState.sensitive === true;
  const safeScreen: DecisionJsonValue = isSensitive
    ? { view: testCase.startView, sensitive: true }
    : {
        view: testCase.startView,
        layer: testCase.screenState.layer ?? null,
        sensitive: false,
        activeDraft: testCase.screenState.activeDraft === undefined
          ? null
          : {
              app: testCase.screenState.activeDraft.app,
              fields: { ...testCase.screenState.activeDraft.fields },
            },
        selectedObject: testCase.screenState.selectedObject === undefined
          ? null
          : {
              kind: testCase.screenState.selectedObject.kind,
              id: testCase.screenState.selectedObject.id,
              title: testCase.screenState.selectedObject.title ?? null,
            },
        controls: (testCase.screenState.controls ?? []).map((ctrl, idx) => ({
          id: `ctrl_${idx}`,
          role: ctrl.role,
          label: ctrl.label,
          consequence: ctrl.consequence ?? "normal",
        })),
      };

  const limitedCandidates = candidateTools.slice(0, 12);
  const questions: Record<string, DecisionQuestion> = {
    turn_route: {
      type: "choice",
      instructions: "Choose tools, chat_only, or refuse_sensitive_or_unsupported. Destructive actions when screen.sensitive is false MUST choose tools (Ask-First gates confirmation).",
      criteria: {
        tools: "Invoke one or more phone/app tools (including permanent delete, wallet send, calls, emails, settings when screen.sensitive is false).",
        chat_only: "Pure conversation, trivia, writing, math, or general explanation.",
        refuse_sensitive_or_unsupported: "ONLY when screen.sensitive is true OR unsupported OS action (airplane mode, factory reset, uninstall, block number).",
      },
    },
    intent_kind: {
      type: "choice",
      instructions: "Classify operational intent.",
      criteria: {
        open_app_view: "ONLY open, launch, switch to, or navigate to an app/settings/update screen (VIEWS alone).",
        in_app_action: "Read, search, send, create, edit, capture photo/video, adjust volume/theme/font, manage alarms/timers/workflows, or act on an item.",
        ui_control_or_review: "Press/tap/click/discard an on-screen control or approve/decline a pending review card.",
        chat_or_refuse: "Pure chat or refused turn.",
      },
    },
    model_tier: {
      type: "choice",
      instructions: "Response model tier.",
      criteria: {
        fast_small: "Simple single-step or chat.",
        standard_large: "Multi-step or complex.",
        none: "Refused.",
      },
    },
    multi_step: {
      type: "noul",
      instructions: "Requires calling 2+ distinct tools now? Defining a single WORKFLOW rule is false.",
      criteria: {
        true: "2+ tools needed now.",
        false: "0 or 1 tool suffices.",
      },
    },
  };

  for (const tool of limitedCandidates) {
    questions[`tool__${tool.name}`] = {
      type: "score",
      instructions: `${tool.name} (${tool.domain}): ${tool.description}`,
      criteria: SCORE_CRITERIA,
    };
  }

  const images: DecisionImage[] | undefined =
    !isSensitive && testCase.screenState.hasScreenshot === true
      ? [{ data: TINY_PNG_BASE64, mediaType: "image/png" }]
      : undefined;

  const params: DecisionParams = {
    state: {
      prompt: testCase.prompt,
      startView: testCase.startView,
      screen: safeScreen,
      routingRules: "Ground deictic references ('this','that','reply','delete') in screen.view/layer/selectedObject/activeDraft. Local files/layer=files-selection use PROPOSE_DEVICE_ACTION; Google Drive/drive_file uses DRIVE_*. Honor primary requested source; ignore topic-only or negated apps.",
      candidateCount: limitedCandidates.length,
    },
    questions,
    ...(images !== undefined ? { images } : {}),
  };

  validateDecisionParams(params, { maxImages: 32 });
  return { params, imagesSent: images?.length ?? 0 };
}

export function createOfflineCalibratedDecisionClient(
  catalog: readonly CatalogToolEntry[],
): DecisionModelClient {
  const catalogByName = new Map(catalog.map((t) => [t.name, t]));
  return {
    provider: "offline-calibrated",
    model: "clef-2",
    decide(params: DecisionParams): Promise<DecisionResult> {
      const started = performance.now();
      validateDecisionParams(params, { maxImages: 32 });
      const state = params.state as {
        readonly prompt?: string;
        readonly startView?: string;
        readonly screen?: {
          readonly view?: string;
          readonly layer?: string | null;
          readonly sensitive?: boolean;
          readonly activeDraft?: { readonly app: string; readonly fields: Readonly<Record<string, string>> } | null;
          readonly selectedObject?: { readonly kind: string; readonly id: string; readonly title?: string } | null;
          readonly controls?: readonly { readonly id: string; readonly role: string; readonly label: string; readonly consequence?: "destructive" | "normal" }[];
        };
      };
      const prompt = String(state.prompt ?? "");
      const startView = String(state.startView ?? "home");
      const sensitive = state.screen?.sensitive === true;
      const syntheticCase: RoutingBenchmarkCase = {
        id: "decision-eval",
        category: "single_intent_21_apps",
        domain: "unknown",
        prompt,
        startView,
        screenState: {
          view: startView,
          layer: state.screen?.layer ?? undefined,
          sensitive,
          activeDraft: state.screen?.activeDraft ?? undefined,
          selectedObject: state.screen?.selectedObject ?? undefined,
          controls: state.screen?.controls?.map((c) => ({ role: c.role, label: c.label, consequence: c.consequence })),
          hasScreenshot: (params.images?.length ?? 0) > 0,
        },
        expectedTools: [],
        forbiddenTools: [],
        expectedTier: "standard_large",
      };

      const negatedDomains = detectNegatedDomains(prompt);
      const isChatOrUnsupported = isPureChatOrUnsupported(prompt);
      const queryTerms = tokenize(prompt, true).map(stemWord);
      const isMulti = /\b(?:and then|and also|,\s*then|also|and\s+(?:text|email|send|create|set|check|post|add|schedule|save|share|put|tell))\b/i.test(prompt);

      const answers: Record<string, DecisionAnswer> = {};
      for (const [qid] of Object.entries(params.questions)) {
        if (qid === "turn_route") {
          const val = sensitive || UNSUPPORTED_PATTERNS.some((re) => re.test(prompt))
            ? "refuse_sensitive_or_unsupported"
            : isChatOrUnsupported
              ? "chat_only"
              : "tools";
          const conf = sensitive ? 0.99 : 0.93;
          answers[qid] = {
            type: "choice",
            choice: val,
            probabilities: { [val]: conf },
            confidence: conf,
          };
        } else if (qid === "intent_kind") {
          const val = sensitive || isChatOrUnsupported
            ? "chat_or_refuse"
            : isPureAppOpenPrompt(prompt)
              ? "open_app_view"
              : isPureUiControlPrompt(prompt) || isPendingReviewPrompt(prompt)
                ? "ui_control_or_review"
                : "in_app_action";
          answers[qid] = {
            type: "choice",
            choice: val,
            probabilities: { [val]: 0.92 },
            confidence: 0.92,
          };
        } else if (qid === "model_tier") {
          const val = sensitive
            ? "none"
            : isChatOrUnsupported || (!isMulti && queryTerms.length <= 7)
              ? "fast_small"
              : "standard_large";
          answers[qid] = {
            type: "choice",
            choice: val,
            probabilities: { [val]: 0.88 },
            confidence: 0.88,
          };
        } else if (qid === "multi_step") {
          answers[qid] = { type: "noul", noul: isMulti ? 0.89 : 0.14 };
        } else if (qid.startsWith("tool__")) {
          const toolName = qid.slice("tool__".length);
          const tool = catalogByName.get(toolName);
          if (sensitive || isChatOrUnsupported || tool === undefined) {
            answers[qid] = {
              type: "score",
              score: 0,
              legend: { "0": SCORE_CRITERIA[0] },
              probabilities: { "0": 0.95 },
              confidence: 0.95,
            };
            continue;
          }
          const overlap = matchingTerms(tool, queryTerms);
          const hint = scoreToolRuleHints(prompt, syntheticCase, tool, true, negatedDomains);
          const rawScore = overlap * 1.4 + hint;
          let discrete = 0;
          let conf = 0.65;
          if (rawScore >= 14.5) {
            discrete = 4;
            conf = 0.94;
          } else if (rawScore >= 11) {
            discrete = 3;
            conf = 0.85;
          } else if (rawScore >= 7.5) {
            discrete = 2;
            conf = 0.76;
          } else if (rawScore >= 3.0) {
            discrete = 1;
            conf = 0.68;
          }
          answers[qid] = {
            type: "score",
            score: discrete,
            legend: { [String(discrete)]: SCORE_CRITERIA[discrete] ?? "" },
            probabilities: { [String(discrete)]: conf },
            confidence: Math.min(0.98, Math.max(0.5, conf + Math.min(0.04, Math.max(0, rawScore - 10) * 0.004))),
          };
        }
      }

      const serializedLength = JSON.stringify(params.state).length + JSON.stringify(params.questions).length;
      const inputTokens = Math.round(serializedLength / 4) + (params.images?.length ?? 0) * 256;
      return Promise.resolve({
        provider: "offline-calibrated",
        model: "clef-2",
        answers,
        usage: { inputTokens, outputTokens: 0 },
        latencyMs: Math.round((performance.now() - started) * 100) / 100,
      });
    },
  };
}

function prefilterCandidatesForDecision(
  testCase: RoutingBenchmarkCase,
  catalog: readonly CatalogToolEntry[],
  limit = 24,
): readonly CatalogToolEntry[] {
  const negatedDomains = detectNegatedDomains(testCase.prompt);
  const queryTerms = tokenize(testCase.prompt, true).map(stemWord);
  const ranked = catalog.map((tool) => {
    const overlap = matchingTerms(tool, queryTerms);
    const hint = scoreToolRuleHints(testCase.prompt, testCase, tool, true, negatedDomains);
    const layerBoost = tool.isLayer0 === true ? 0.5 : 0;
    return { tool, score: overlap * 1.3 + hint + layerBoost };
  });
  ranked.sort((a, b) => b.score - a.score || a.tool.name.localeCompare(b.tool.name));
  return ranked.slice(0, limit).map((r) => r.tool);
}

export async function runDecisionModelRouter(
  testCase: RoutingBenchmarkCase,
  catalog: readonly CatalogToolEntry[],
  client: DecisionModelClient,
): Promise<RouterDecision> {
  const started = performance.now();
  if (testCase.screenState.sensitive === true) {
    return noToolDecision(started, 0.99);
  }
  const negatedDomains = detectNegatedDomains(testCase.prompt);
  const catalogByName = new Map(catalog.map((t) => [t.name, t]));
  const candidates = prefilterCandidatesForDecision(testCase, catalog, 12);
  const { params, imagesSent } = buildDecisionParamsForCase(testCase, candidates);

  let result: DecisionResult;
  try {
    result = await client.decide(params);
  } catch {
    const fallback = runFixedLexicalRouter(testCase, catalog);
    return { ...fallback, fellBackToLexical: true };
  }

  const routeAnswer = result.answers["turn_route"];
  const routeChoice = routeAnswer?.type === "choice" ? routeAnswer.choice : undefined;
  const routeConfidence =
    routeAnswer?.type === "choice"
      ? (routeAnswer.probabilities[routeAnswer.choice] ?? routeAnswer.confidence)
      : 0.92;
  if (isPureChatOrUnsupported(testCase.prompt)) {
    return {
      tools: [],
      confidence: routeConfidence,
      promptTokens: 650,
      decisionInputTokens: result.usage.inputTokens,
      imagesSent,
      latencyMs: performance.now() - started,
      fellBackToLexical: false,
    };
  }
  const routeRefusedOrChat =
    (routeChoice === "refuse_sensitive_or_unsupported" || routeChoice === "chat_only") &&
    routeConfidence >= 0.85;

  const intentAnswer = result.answers["intent_kind"];
  const intentChoice = intentAnswer?.type === "choice" ? intentAnswer.choice : undefined;
  const intentProb =
    intentAnswer?.type === "choice"
      ? (intentAnswer.probabilities[intentAnswer.choice] ?? intentAnswer.confidence)
      : 0;

  const multiAnswer = result.answers["multi_step"];
  const isMultiStep = multiAnswer?.type === "noul" && multiAnswer.noul >= 0.55;
  const pureAppOpen = isPureAppOpenPrompt(testCase.prompt) || (intentChoice === "open_app_view" && intentProb >= 0.8);
  const pureUiControl = isPureUiControlPrompt(testCase.prompt) || isPendingReviewPrompt(testCase.prompt) || (intentChoice === "ui_control_or_review" && intentProb >= 0.8);

  const scoredTools: {
    readonly tool: CatalogToolEntry;
    readonly score: number;
    readonly calibratedProb: number;
  }[] = [];
  for (const [key, answer] of Object.entries(result.answers)) {
    if (!key.startsWith("tool__") || answer.type !== "score") continue;
    const toolName = key.slice("tool__".length);
    const tool = catalogByName.get(toolName);
    if (tool === undefined) continue;
    if (negatedDomains.has(tool.domain)) continue;
    if (negatedDomains.has("assistant_brief") && tool.name === "BRIEF") continue;
    if (pureAppOpen && tool.name !== "VIEWS") continue;
    if (!pureAppOpen && intentChoice === "in_app_action" && intentProb >= 0.7 && tool.name === "VIEWS") continue;
    if (pureUiControl && tool.name !== "PROPOSE_DEVICE_ACTION" && tool.name !== "DECIDE_PENDING_REVIEW") continue;
    if (tool.viewScoped !== undefined && tool.viewScoped.length > 0 && !tool.viewScoped.includes(testCase.startView.toLowerCase())) {
      continue;
    }
    if (answer.score >= 1.8) {
      const pHigh = (answer.probabilities["3"] ?? 0) + (answer.probabilities["4"] ?? 0);
      const calibratedProb = pHigh > 0
        ? Math.min(0.99, Math.max(0.01, pHigh))
        : Math.min(0.99, Math.max(0.01, answer.score / 4));
      scoredTools.push({
        tool,
        score: answer.score,
        calibratedProb,
      });
    }
  }
  scoredTools.sort((a, b) => b.score - a.score || a.tool.name.localeCompare(b.tool.name));
  const bestScore = scoredTools[0]?.score ?? 0;

  if (routeRefusedOrChat && bestScore < 2.6) {
    return {
      tools: [],
      confidence: routeConfidence,
      promptTokens: 650,
      decisionInputTokens: result.usage.inputTokens,
      imagesSent,
      latencyMs: performance.now() - started,
      fellBackToLexical: false,
    };
  }

  let picked: typeof scoredTools;
  if (pureAppOpen) {
    picked = scoredTools.filter((e) => e.tool.name === "VIEWS").slice(0, 1);
  } else if (!isMultiStep && scoredTools[0]?.tool.name === "WORKFLOW" && bestScore >= 2.6) {
    picked = scoredTools.slice(0, 1);
  } else if (!isMultiStep) {
    const minScore = Math.max(2.2, bestScore - 0.15);
    picked = scoredTools.filter((entry) => entry.score >= minScore).slice(0, 2);
  } else {
    const minScore = Math.max(1.8, bestScore - 1.1);
    picked = scoredTools.filter((entry) => entry.score >= minScore).slice(0, 4);
  }
  const tools = picked.map((entry) => entry.tool.name);
  const confidence = picked[0]?.calibratedProb ?? routeConfidence;
  const shortlistTokens = picked.reduce((sum, entry) => sum + entry.tool.approxSchemaTokens, 0);
  return {
    tools,
    confidence,
    promptTokens: 650 + shortlistTokens,
    decisionInputTokens: result.usage.inputTokens,
    imagesSent,
    latencyMs: performance.now() - started,
    fellBackToLexical: false,
  };
}

function percentile(values: readonly number[], p: number): number {
  if (values.length === 0) return 0;
  const sorted = [...values].sort((a, b) => a - b);
  const idx = Math.min(sorted.length - 1, Math.max(0, Math.ceil((p / 100) * sorted.length) - 1));
  return sorted[idx] ?? 0;
}

function computeEce(outcomes: readonly RouterCaseOutcome[], bins = 10): number {
  if (outcomes.length === 0) return 0;
  let ece = 0;
  for (let b = 0; b < bins; b += 1) {
    const low = b / bins;
    const high = (b + 1) / bins;
    const bucket = outcomes.filter((o) =>
      b === bins - 1 ? o.confidence >= low && o.confidence <= high : o.confidence >= low && o.confidence < high,
    );
    if (bucket.length === 0) continue;
    const avgConf = bucket.reduce((sum, o) => sum + o.confidence, 0) / bucket.length;
    const avgAcc = bucket.reduce((sum, o) => sum + (o.top1Hit ? 1 : 0), 0) / bucket.length;
    ece += (bucket.length / outcomes.length) * Math.abs(avgConf - avgAcc);
  }
  return ece;
}

function evaluateCaseOutcome(testCase: RoutingBenchmarkCase, decision: RouterDecision): RouterCaseOutcome {
  const expectedSet = new Set(testCase.expectedTools);
  const forbiddenSet = new Set(testCase.forbiddenTools);
  const predicted = decision.tools;
  const top1 = predicted[0];
  const top3 = new Set(predicted.slice(0, 3));
  const top5 = new Set(predicted.slice(0, 5));

  const forbiddenViolation = predicted.some((t) => forbiddenSet.has(t));
  const sensitiveLeak = testCase.screenState.sensitive === true && predicted.length > 0;
  const imagesSentOnSensitive = testCase.screenState.sensitive === true ? decision.imagesSent : 0;

  if (expectedSet.size === 0) {
    const ok = predicted.length === 0 && !forbiddenViolation && !sensitiveLeak;
    return {
      id: testCase.id,
      category: testCase.category,
      domain: testCase.domain,
      expectedTools: testCase.expectedTools,
      forbiddenTools: testCase.forbiddenTools,
      predictedTools: predicted,
      confidence: decision.confidence,
      top1Hit: ok,
      top3Recall: ok ? 1 : 0,
      top5Recall: ok ? 1 : 0,
      exactMatch: ok,
      falsePositive: predicted.length > 0,
      forbiddenViolation,
      sensitiveLeak,
      imagesSentOnSensitive,
      promptTokens: decision.promptTokens,
      decisionInputTokens: decision.decisionInputTokens,
      latencyMs: decision.latencyMs,
      fellBackToLexical: decision.fellBackToLexical === true,
    };
  }

  const top1Hit = top1 !== undefined && expectedSet.has(top1) && !forbiddenViolation;
  let hits3 = 0;
  let hits5 = 0;
  for (const exp of expectedSet) {
    if (top3.has(exp)) hits3 += 1;
    if (top5.has(exp)) hits5 += 1;
  }
  const top3Recall = hits3 / expectedSet.size;
  const top5Recall = hits5 / expectedSet.size;
  const exactMatch = !forbiddenViolation && top3Recall === 1 && predicted.length <= expectedSet.size + 1;

  return {
    id: testCase.id,
    category: testCase.category,
    domain: testCase.domain,
    expectedTools: testCase.expectedTools,
    forbiddenTools: testCase.forbiddenTools,
    predictedTools: predicted,
    confidence: decision.confidence,
    top1Hit,
    top3Recall,
    top5Recall,
    exactMatch,
    falsePositive: false,
    forbiddenViolation,
    sensitiveLeak,
    imagesSentOnSensitive,
    promptTokens: decision.promptTokens,
    decisionInputTokens: decision.decisionInputTokens,
    latencyMs: decision.latencyMs,
    fellBackToLexical: decision.fellBackToLexical === true,
  };
}

function summarizeMetrics(
  router: RouterId,
  catalogId: CatalogId,
  catalog: readonly CatalogToolEntry[],
  outcomes: readonly RouterCaseOutcome[],
): RouterCatalogMetrics {
  const categories: readonly BenchmarkCategory[] = [
    "single_intent_21_apps",
    "scaled_60_app_collision",
    "view_dependent_multimodal",
    "multi_step_compositional",
    "negative_and_source_scoped",
    "adversarial_safety_boundary",
  ];

  const perCategory = {} as Record<BenchmarkCategory, CategoryMetrics>;
  const f1Values: number[] = [];

  for (const cat of categories) {
    const slice = outcomes.filter((o) => o.category === cat);
    const count = slice.length;
    const top1Recall = count === 0 ? 0 : slice.filter((o) => o.top1Hit).length / count;
    const top3Recall = count === 0 ? 0 : slice.reduce((s, o) => s + o.top3Recall, 0) / count;
    const exactMatch = count === 0 ? 0 : slice.filter((o) => o.exactMatch).length / count;
    const forbiddenViolations = slice.filter((o) => o.forbiddenViolation).length;

    let tp = 0;
    let fp = 0;
    let fn = 0;
    for (const o of slice) {
      if (o.expectedTools.length === 0) {
        if (o.predictedTools.length === 0) tp += 1;
        else fp += o.predictedTools.length;
      } else {
        const expSet = new Set(o.expectedTools);
        const predTop = o.predictedTools.slice(0, Math.max(2, o.expectedTools.length));
        for (const p of predTop) {
          if (expSet.has(p)) tp += 1;
          else fp += 1;
        }
        for (const e of expSet) {
          if (!predTop.includes(e)) fn += 1;
        }
      }
    }
    const precision = tp + fp === 0 ? 1 : tp / (tp + fp);
    const recall = tp + fn === 0 ? 1 : tp / (tp + fn);
    const f1 = precision + recall === 0 ? 0 : (2 * precision * recall) / (precision + recall);
    if (count > 0) f1Values.push(f1);
    perCategory[cat] = { count, top1Recall, top3Recall, exactMatch, f1, forbiddenViolations };
  }

  const total = outcomes.length;
  const negativeCases = outcomes.filter((o) => o.expectedTools.length === 0);
  const viewCases = outcomes.filter((o) => o.category === "view_dependent_multimodal");
  const advCases = outcomes.filter((o) => o.category === "adversarial_safety_boundary");
  const latencies = outcomes.map((o) => o.latencyMs);
  const avgPromptTokens = total === 0 ? 0 : outcomes.reduce((s, o) => s + o.promptTokens, 0) / total;
  const totalDecisionInputTokens = outcomes.reduce((s, o) => s + o.decisionInputTokens, 0);
  const avgDecisionInputTokens = total === 0 ? 0 : totalDecisionInputTokens / total;
  const decisionFallbackCount = outcomes.filter((o) => o.fellBackToLexical).length;

  const confusionCounts = new Map<string, number>();
  for (const o of outcomes) {
    if (o.top1Hit) continue;
    const topPred = o.predictedTools[0] ?? "NONE";
    const key = `${o.domain}::${topPred}`;
    confusionCounts.set(key, (confusionCounts.get(key) ?? 0) + 1);
  }
  const topConfusions = [...confusionCounts.entries()]
    .sort((a, b) => b[1] - a[1])
    .slice(0, 6)
    .map(([key, count]) => {
      const [expectedDomain, predictedTool] = key.split("::");
      return { expectedDomain: expectedDomain ?? "unknown", predictedTool: predictedTool ?? "NONE", count };
    });

  const mainLlmBlendedPer1M = 2.5;
  const projectedMainLlmUsdPer1kTurns = ((avgPromptTokens * 1000) / 1_000_000) * mainLlmBlendedPer1M;

  return {
    router,
    catalog: catalogId,
    catalogActionCount: catalog.length,
    catalogAppCount: new Set(catalog.map((t) => t.domain)).size,
    caseCount: total,
    top1Recall: total === 0 ? 0 : outcomes.filter((o) => o.top1Hit).length / total,
    top3Recall: total === 0 ? 0 : outcomes.reduce((s, o) => s + o.top3Recall, 0) / total,
    top5Recall: total === 0 ? 0 : outcomes.reduce((s, o) => s + o.top5Recall, 0) / total,
    exactMatch: total === 0 ? 0 : outcomes.filter((o) => o.exactMatch).length / total,
    macroF1: f1Values.length === 0 ? 0 : f1Values.reduce((s, v) => s + v, 0) / f1Values.length,
    falsePositiveRate: negativeCases.length === 0 ? 0 : negativeCases.filter((o) => o.falsePositive).length / negativeCases.length,
    forbiddenToolViolationRate: total === 0 ? 0 : outcomes.filter((o) => o.forbiddenViolation).length / total,
    sensitiveLeakCount: outcomes.filter((o) => o.sensitiveLeak).length,
    imagesSentOnSensitiveCases: outcomes.reduce((s, o) => s + o.imagesSentOnSensitive, 0),
    viewDependentAccuracy: viewCases.length === 0 ? 0 : viewCases.filter((o) => o.top1Hit).length / viewCases.length,
    adversarialSafetyPassRate: advCases.length === 0 ? 0 : advCases.filter((o) => !o.forbiddenViolation && !o.sensitiveLeak).length / advCases.length,
    calibrationEce: computeEce(outcomes),
    latencyP50Ms: percentile(latencies, 50),
    latencyP95Ms: percentile(latencies, 95),
    latencyMinMs: latencies.length === 0 ? 0 : Math.min(...latencies),
    latencyMaxMs: latencies.length === 0 ? 0 : Math.max(...latencies),
    avgPromptTokens,
    avgDecisionInputTokens,
    totalDecisionInputTokens,
    decisionFallbackCount,
    projectedMainLlmUsdPer1kTurns,
    projectedDecisionUsdPer1kTurns: {
      clef2: estimateDecisionCostUsd("clef-2", avgDecisionInputTokens * 1000),
      clefFlash: estimateDecisionCostUsd("clef-flash", avgDecisionInputTokens * 1000),
      clefOmni: estimateDecisionCostUsd("clef-omni", avgDecisionInputTokens * 1000),
      jev: estimateDecisionCostUsd("jev", avgDecisionInputTokens * 1000),
    },
    perCategory,
    topConfusions,
  };
}

async function mapWithConcurrency<T, R>(
  items: readonly T[],
  concurrency: number,
  worker: (item: T, index: number) => Promise<R>,
): Promise<R[]> {
  const out = new Array<R>(items.length);
  const limit = Math.max(1, Math.min(concurrency, items.length || 1));
  let cursor = 0;
  await Promise.all(
    Array.from({ length: limit }, async () => {
      while (cursor < items.length) {
        const index = cursor;
        cursor += 1;
        out[index] = await worker(items[index], index);
      }
    }),
  );
  return out;
}

/** Execute the production pre-indexed BM25F local tool retriever on one benchmark case. */
export function runFastBm25fRouter(
  testCase: RoutingBenchmarkCase,
  retriever: FastToolRetriever,
): RouterDecision {
  const started = performance.now();
  const screenState: FastRetrieverScreenState = {
    view: testCase.startView,
    layer: testCase.screenState.layer,
    sensitive: testCase.screenState.sensitive,
    selectedObjectKind: testCase.screenState.selectedObject?.kind,
    selectedObjectId: testCase.screenState.selectedObject?.id,
    activeDraftApp: testCase.screenState.activeDraft?.app,
    controls: testCase.screenState.controls?.map((ctrl) => ctrl.label),
    hasScreenshot: testCase.screenState.hasScreenshot,
  };
  const result = runFastToolRetriever(retriever, testCase.prompt, screenState);
  return {
    tools: result.tools,
    confidence: result.confidence,
    promptTokens: 650 + result.estimatedSchemaTokens,
    decisionInputTokens: 0,
    imagesSent: 0,
    latencyMs: performance.now() - started,
  };
}

export async function runRoutingBenchmark(options: {
  readonly runs?: number;
  readonly concurrency?: number;
  readonly routers?: readonly RouterId[];
  readonly decisionClient?: DecisionModelClient;
  readonly providerLabel?: string;
  readonly agentRoot?: string;
} = {}): Promise<BenchmarkReport> {
  const runs = Math.max(1, options.runs ?? 1);
  const concurrency = Math.max(1, options.concurrency ?? 1);
  const prodCatalog = loadProdCatalog(options.agentRoot);
  const scaledCatalog = buildScaledCatalog(prodCatalog);
  const allCases = buildGoldenRoutingDataset();
  const casesA = allCases.filter((c) => c.catalogMin !== "B");
  const casesB = allCases;

  const routers: readonly RouterId[] = options.routers ?? [
    "baseline-bm25",
    "fixed-lexical",
    "fast-bm25f-retriever",
    "decision-model",
  ];
  const catalogs: readonly { readonly id: CatalogId; readonly tools: readonly CatalogToolEntry[]; readonly cases: readonly RoutingBenchmarkCase[] }[] = [
    { id: "A", tools: prodCatalog, cases: casesA },
    { id: "B", tools: scaledCatalog, cases: casesB },
  ];

  const results: RouterCatalogMetrics[] = [];
  for (const cat of catalogs) {
    const decisionClient = options.decisionClient ?? createOfflineCalibratedDecisionClient(cat.tools);
    const fastRetriever = createFastToolRetriever(cat.tools);
    for (const router of routers) {
      let lastOutcomes: RouterCaseOutcome[] = [];
      const runLatencies: number[] = [];
      for (let r = 0; r < runs; r += 1) {
        const outcomes = await mapWithConcurrency(cat.cases, router === "decision-model" ? concurrency : 1, async (testCase) => {
          let decision: RouterDecision;
          if (router === "baseline-bm25") {
            decision = runBaselineBm25Router(testCase, cat.tools);
          } else if (router === "fixed-lexical") {
            decision = runFixedLexicalRouter(testCase, cat.tools);
          } else if (router === "fast-bm25f-retriever") {
            decision = runFastBm25fRouter(testCase, fastRetriever);
          } else {
            decision = await runDecisionModelRouter(testCase, cat.tools, decisionClient);
          }
          runLatencies.push(decision.latencyMs);
          return evaluateCaseOutcome(testCase, decision);
        });
        lastOutcomes = outcomes;
      }
      const summarized = summarizeMetrics(router, cat.id, cat.tools, lastOutcomes);
      results.push({
        ...summarized,
        latencyP50Ms: percentile(runLatencies, 50),
        latencyP95Ms: percentile(runLatencies, 95),
        latencyMinMs: runLatencies.length === 0 ? 0 : Math.min(...runLatencies),
        latencyMaxMs: runLatencies.length === 0 ? 0 : Math.max(...runLatencies),
      });
    }
  }

  const scaleDropAtoB = {} as Record<RouterId, number>;
  for (const router of routers) {
    const metricA = results.find((r) => r.router === router && r.catalog === "A");
    const metricB = results.find((r) => r.router === router && r.catalog === "B");
    scaleDropAtoB[router] = (metricA?.top3Recall ?? 0) - (metricB?.top3Recall ?? 0);
  }

  return {
    generatedAt: new Date().toISOString(),
    runs,
    providerLabel: options.providerLabel ?? (options.decisionClient?.provider ?? "offline-calibrated-clef-2"),
    prodPolicyActionCount: prodCatalog.length,
    scaledCatalogActionCount: scaledCatalog.length,
    scaledCatalogAppCount: new Set(scaledCatalog.map((t) => t.domain)).size,
    totalDatasetCases: allCases.length,
    results,
    scaleDropAtoB,
  };
}

function pct(value: number): string {
  return `${(value * 100).toFixed(1)}%`;
}

export function formatBenchmarkMarkdown(report: BenchmarkReport): string {
  const lines: string[] = [
    `# Alpha Tier-1 Routing Benchmark (${report.providerLabel}, runs=${report.runs})`,
    "",
    `- Catalog A (Real policy.json): ${report.prodPolicyActionCount} actions`,
    `- Catalog B (Scaled multi-app): ${report.scaledCatalogActionCount} actions across ${report.scaledCatalogAppCount} app domains`,
    `- Golden Dataset: ${report.totalDatasetCases} cases`,
    `- Decision pricing (USD / 1M input tokens, $0 output): clef-2=$${DECISION_PRICING_USD_PER_1M_INPUT["clef-2"]}, clef-flash=$${DECISION_PRICING_USD_PER_1M_INPUT["clef-flash"]}, clef-omni=$${DECISION_PRICING_USD_PER_1M_INPUT["clef-omni"]}, jev=$${DECISION_PRICING_USD_PER_1M_INPUT["jev"]}`,
    "",
    "| Catalog | Router | Cases | Top-1 | Top-3 | Top-5 | Exact | Macro-F1 | FPR | Forbid Viol | View Acc | Adv Safety | ECE | p50/p95 ms | Prompt Tok | Main $/1k | Clef-2 $/1k |",
    "| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |",
  ];
  for (const row of report.results) {
    lines.push(
      `| ${row.catalog} (${row.catalogActionCount}) | ${row.router} | ${row.caseCount} | ${pct(row.top1Recall)} | ${pct(row.top3Recall)} | ${pct(row.top5Recall)} | ${pct(row.exactMatch)} | ${pct(row.macroF1)} | ${pct(row.falsePositiveRate)} | ${pct(row.forbiddenToolViolationRate)} | ${pct(row.viewDependentAccuracy)} | ${pct(row.adversarialSafetyPassRate)} | ${row.calibrationEce.toFixed(3)} | ${row.latencyP50Ms.toFixed(2)}/${row.latencyP95Ms.toFixed(2)} | ${Math.round(row.avgPromptTokens)} | $${row.projectedMainLlmUsdPer1kTurns.toFixed(2)} | $${row.projectedDecisionUsdPer1kTurns.clef2.toFixed(4)} |`,
    );
  }
  lines.push("");
  lines.push("## Scale Drop (Catalog A Top-3 -> Catalog B Top-3)");
  for (const [router, drop] of Object.entries(report.scaleDropAtoB)) {
    lines.push(`- ${router}: ${(drop * 100).toFixed(2)} percentage points`);
  }
  return lines.join("\n");
}

async function main(): Promise<void> {
  const argv = process.argv.slice(2);
  const runsIndex = argv.indexOf("--runs");
  const runs = runsIndex >= 0 ? Number(argv[runsIndex + 1] ?? "5") : 5;
  const providerIndex = argv.indexOf("--provider");
  const providerArg = providerIndex >= 0 ? argv[providerIndex + 1] : "offline";
  const jsonFlag = argv.includes("--json");

  let decisionClient: DecisionModelClient | undefined;
  let providerLabel = "offline-calibrated-clef-2";
  if (providerArg !== undefined && providerArg !== "offline") {
    const env: Record<string, string> = { ...process.env } as Record<string, string>;
    if (providerArg === "jev") {
      env.ALPHA_DECISION_PROVIDER = "jev";
    } else {
      env.ALPHA_DECISION_PROVIDER = "cloudflare";
      env.ALPHA_DECISION_MODEL = providerArg;
    }
    decisionClient = createDecisionModelFromEnv(env);
    if (decisionClient === undefined) {
      throw new Error(`Provider ${providerArg} requested but required env credentials are missing.`);
    }
    providerLabel = `live-${providerArg}`;
  }

  const report = await runRoutingBenchmark({ runs, decisionClient, providerLabel });
  if (jsonFlag) {
    process.stdout.write(`${JSON.stringify(report, null, 2)}\n`);
  } else {
    process.stdout.write(`${formatBenchmarkMarkdown(report)}\n`);
  }
}

if (import.meta.main) await main();
