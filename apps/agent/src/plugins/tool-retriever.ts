// spec/agent/index.md, "Story: Run Alpha's agent on the phone"
import type { IAgentRuntime, Memory } from "@elizaos/core";
import { ALPHA_APP_GUIDE_SECTIONS } from "./app-guide.ts";

/** Trusted OS-emitted screen metadata used for deictic grounding (never untrusted visibleText). */
export interface FastRetrieverScreenState {
  readonly view?: string;
  readonly layer?: string;
  readonly sensitive?: boolean;
  readonly hasPendingReviews?: boolean;
  readonly selectedObjectKind?: string;
  readonly selectedObjectId?: string;
  readonly activeDraftApp?: string;
  readonly controls?: readonly string[];
  readonly hasScreenshot?: boolean;
  /** Host-trusted action names executed in the last 1-2 turns (never untrusted text). */
  readonly recentExecutedActions?: readonly string[];
}

/** Input to pre-turn local tool retrieval for one owner turn. */
export interface RetrievedToolsTurnInput {
  readonly runtime: IAgentRuntime;
  readonly message: Memory;
  readonly ownerText: string;
  readonly screenState?: FastRetrieverScreenState;
  readonly allowedActionNames?: ReadonlySet<string>;
  readonly allowedDeviceOps?: ReadonlySet<string>;
  /** Host-trusted action names executed in the last 1-2 turns for anaphoric follow-ups. */
  readonly recentExecutedActions?: readonly string[];
}

/** Minimal tool descriptor indexed by the local pre-indexed BM25F retriever. */
export interface FastRetrieverCatalogEntry {
  readonly name: string;
  readonly domain: string;
  readonly description: string;
  readonly tags: readonly string[];
  readonly paramsText?: string;
  readonly viewScoped?: readonly string[];
  readonly isDistractor?: boolean;
  readonly approxSchemaTokens?: number;
}

/** Ranked local retrieval output for one turn. */
export interface FastRetrieverResult {
  readonly tools: readonly string[];
  readonly confidence: number;
  readonly positiveClauses: readonly string[];
  readonly estimatedSchemaTokens: number;
}

/** Pre-indexed, zero-network tool retriever instance bound to a catalog snapshot. */
export interface FastToolRetriever {
  readonly catalogSize: number;
  readonly retrieve: (prompt: string, screenState?: FastRetrieverScreenState) => FastRetrieverResult;
}

interface FieldPosting {
  readonly docIdx: number;
  readonly tfName: number;
  readonly tfDomain: number;
  readonly tfParams: number;
  readonly tfTags: number;
  readonly tfDesc: number;
}

interface WeightedPosting {
  readonly docIdx: number;
  readonly weight: number;
}

interface DomainBucket {
  readonly docIndices: number[];
  readonly isDistractor: boolean;
}

interface DomainTrigger {
  readonly domain: string;
  readonly regexes: readonly RegExp[];
}

interface IndexedCatalog {
  readonly tools: readonly FastRetrieverCatalogEntry[];
  readonly toolByName: ReadonlyMap<string, number>;
  readonly toolNameLemmas: readonly ReadonlySet<string>[];
  readonly termPostings: ReadonlyMap<string, readonly FieldPosting[]>;
  readonly termIdf: ReadonlyMap<string, number>;
  readonly bigramPostings: ReadonlyMap<string, readonly WeightedPosting[]>;
  readonly bigramIdf: ReadonlyMap<string, number>;
  readonly ngramPostings: ReadonlyMap<string, readonly WeightedPosting[]>;
  readonly ngramIdf: ReadonlyMap<string, number>;
  readonly normName: Float64Array;
  readonly normDomain: Float64Array;
  readonly normParams: Float64Array;
  readonly normTags: Float64Array;
  readonly normDesc: Float64Array;
  readonly domains: ReadonlyMap<string, DomainBucket>;
  readonly triggers: readonly DomainTrigger[];
  readonly triggersByDomain: ReadonlyMap<string, readonly RegExp[]>;
  readonly typoVocabByFirstChar: ReadonlyMap<string, readonly string[]>;
  readonly typoAnagrams: ReadonlyMap<string, string>;
  readonly knownExactVocab: ReadonlySet<string>;
}

interface ClauseAnalysis {
  readonly positiveClauses: readonly string[];
  readonly isMultiClause: boolean;
  readonly negatedDomains: ReadonlySet<string>;
  readonly topicOnlyDomains: ReadonlySet<string>;
  readonly primarySourceDomains: ReadonlySet<string>;
  readonly workflowRulePrompt: boolean;
}

interface ScreenGrounding {
  readonly forceTools?: readonly string[];
  readonly boostTools: ReadonlyMap<string, number>;
  readonly suppressDomains: ReadonlySet<string>;
  readonly suppressTools: ReadonlySet<string>;
  readonly isDeicticGrounded: boolean;
}

interface RuntimeParamSchema {
  readonly type?: string;
  readonly description?: string;
  readonly const?: unknown;
  readonly enum?: readonly unknown[];
  readonly properties?: Readonly<Record<string, RuntimeParamSchema>>;
  readonly items?: RuntimeParamSchema;
}

interface RuntimeActionShape {
  readonly name: string;
  readonly description?: string;
  readonly similes?: readonly string[];
  readonly tags?: readonly string[];
  readonly parameters?: readonly RuntimeParamShape[];
}

interface RuntimeParamShape {
  readonly name?: string;
  readonly description?: string;
  readonly required?: boolean;
  readonly schema?: RuntimeParamSchema;
}

interface CachedRuntimeIndex {
  readonly fingerprint: string;
  readonly retriever: FastToolRetriever;
  readonly actionMap: ReadonlyMap<string, RuntimeActionShape>;
}

interface DeviceOpDescriptor {
  readonly family: string;
  readonly summary: string;
  readonly sig: string;
  readonly tags: readonly string[];
}

const MAX_OWNER_TEXT_CHARS = 4_000;
const MAX_CLAUSES = 12;
const MAX_TOKENS_PER_CLAUSE = 48;
const MAX_RETRIEVED_ACTIONS = 5;
const MAX_RETRIEVED_PARAGRAPH_ACTIONS = 8;
const MAX_RETRIEVED_DEVICE_OPS = 4;
const MAX_RETRIEVED_PARAGRAPH_DEVICE_OPS = 6;
const MAX_COMPACT_ACTION_PARAMS = 48;
const MAX_NOTE_CHARS = 2_800;
const MAX_PARAGRAPH_NOTE_CHARS = 4_200;

const INTERNAL_NON_TOOL_ACTIONS = new Set(["REPLY", "IGNORE", "NONE"]);

const STOPWORDS: ReadonlySet<string> = new Set([
  "a", "an", "the", "and", "or", "but", "in", "on", "at", "to", "for", "of", "with", "by", "from", "as",
  "is", "are", "was", "were", "be", "been", "being", "am", "do", "does", "did", "have", "has", "had",
  "i", "me", "my", "we", "our", "us", "you", "u", "your", "he", "him", "his", "she", "her", "it", "its",
  "they", "them", "their", "this", "that", "these", "those", "there", "here",
  "what", "whats", "which", "who", "whom", "where", "when", "why", "how",
  "can", "could", "would", "should", "will", "shall", "may", "might", "must",
  "if", "so", "than", "then", "too", "very", "just", "please", "any", "some", "all", "into", "out",
  "up", "down", "now", "right", "really", "actually", "going", "gonna", "got", "yo", "hey", "hi", "hello",
]);

const SCHEMA_BOILERPLATE_TOKENS = new Set([
  "type", "object", "string", "number", "integer", "boolean", "array", "null",
  "properties", "required", "additionalproperties", "items", "enum", "const",
  "default", "nullable", "schema", "description", "cue", "confirmed",
]);

const KNOWN_EXTERNAL_APPS: ReadonlyMap<string, RegExp> = new Map([
  ["notion", /\bnotion\b/i],
  ["obsidian", /\bobsidian\b/i],
  ["linear", /\blinear\b/i],
  ["jira", /\bjira\b/i],
  ["asana", /\basana\b/i],
  ["trello", /\btrello\b/i],
  ["dropbox", /\bdropbox\b/i],
  ["onedrive", /\bonedrive\b/i],
  ["spotify", /\bspotify\b/i],
  ["uber", /\buber\b/i],
  ["lyft", /\blyft\b/i],
  ["doordash", /\bdoordash\b/i],
  ["venmo", /\bvenmo\b/i],
  ["github", /\bgithub\b/i],
  ["zoom", /\bzoom\b/i],
  ["airbnb", /\bairbnb\b/i],
  ["cashapp", /\b(?:cash\s+app|cashapp)\b/i],
  ["splitwise", /\bsplitwise\b/i],
  ["stripe", /\bstripe\b/i],
  ["robinhood", /\brobinhood\b/i],
  ["amazon", /\bamazon\b/i],
  ["instacart", /\binstacart\b/i],
  ["whatsapp", /\bwhatsapp\b/i],
  ["discord", /\bdiscord\b/i],
  ["imessage", /\bimessage\b/i],
  ["teams", /\bmicrosoft\s+teams\b/i],
  ["matrix", /\bmatrix\b/i],
  ["youtube", /\byoutube\b/i],
  ["apple_music", /\bapple\s+music\b/i],
  ["icloud_photos", /\bicloud(?:\s+photos)?\b/i],
  ["salesforce", /\bsalesforce\b/i],
  ["zendesk", /\bzendesk\b/i],
  ["hubspot", /\bhubspot\b/i],
  ["figma", /\bfigma\b/i],
  ["datadog", /\bdatadog\b/i],
  ["pagerduty", /\bpagerduty\b/i],
  ["kubernetes", /\b(?:kubernetes|k8s)\b/i],
  ["snowflake", /\bsnowflake\b/i],
  ["homeassistant", /\bhome\s*assistant\b/i],
]);

const TEMPORAL_ONLY_WORDS = new Set([
  "today", "tomorrow", "yesterday", "tonight", "morning", "afternoon", "evening", "night",
  "week", "weekend", "month", "year", "hour", "minute", "second",
  "monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday",
]);

const IRREGULAR_LEMMAS: ReadonlyMap<string, string> = new Map(Object.entries({
  called: "call", calls: "call", calling: "call", rang: "ring", ringing: "ring",
  sent: "send", sending: "send", wrote: "write", written: "write", writing: "write",
  took: "take", taken: "take", taking: "take", found: "find", finding: "find",
  saw: "see", seen: "see", said: "say", says: "say", saying: "say",
  told: "tell", telling: "tell", made: "make", making: "make",
  went: "go", going: "go", ran: "run", running: "run",
  paid: "pay", paying: "pay", bought: "buy", buying: "buy",
  slept: "sleep", sleeping: "sleep", walked: "walk", walking: "walk",
  setting: "set", sets: "set", putting: "put", puts: "put", getting: "get", gets: "get",
  adding: "add", added: "add", editing: "edit", edited: "edit",
  deleting: "delete", deleted: "delete", removing: "remove", removed: "remove",
  moving: "move", moved: "move", sharing: "share", shared: "share",
  saving: "save", saved: "save", creating: "create", created: "create",
  updating: "update", updated: "update", checking: "check", checked: "check",
  searching: "search", searched: "search", reading: "read",
  listing: "list", listed: "list", opening: "open", opened: "open",
  closing: "close", closed: "close", stopping: "stop", stopped: "stop",
  starting: "start", started: "start", pausing: "pause", paused: "pause",
  navigating: "navigate", navigated: "navigate", navigation: "navigate",
  driving: "drive", drove: "drive", directions: "direction",
  reminders: "reminder", reminding: "remind", reminded: "remind",
  messages: "message", messaging: "message", emails: "email", emailing: "email", emailed: "email",
  texts: "text", texting: "text", texted: "text",
  notes: "note", files: "file", folders: "folder", photos: "photo", pictures: "picture", pics: "pic",
  meetings: "meeting", appointments: "appointment", alarms: "alarm", timers: "timer",
  todos: "todo", tasks: "task", goals: "goal", routines: "routine", habits: "habit",
  workflows: "workflow", automated: "automate", automation: "automate",
  permissions: "permission", comments: "comment", bookmarks: "bookmark", bookmarked: "bookmark",
  places: "place", spots: "spot", contacts: "contact", channels: "channel",
  chats: "chat", conversations: "conversation", dms: "dm", updates: "update",
  transactions: "transaction", tickets: "ticket", issues: "issue", cards: "card",
  orders: "order", trips: "trip", flights: "flight", lights: "light", steps: "step",
  screenshots: "screenshot", downloads: "download", downloaded: "download",
  documents: "document", docs: "doc", sheets: "sheet", spreadsheets: "spreadsheet",
  slides: "slide", presentations: "presentation", decks: "deck", pdfs: "pdf", videos: "video",
  groceries: "grocery", replies: "reply", replied: "reply", replying: "reply",
  summaries: "summary", summarize: "summary", summarizing: "summary",
  receiving: "receive", received: "receive", availability: "available",
  newest: "new", latest: "new", larger: "large", bigger: "large", smaller: "small",
  encrypted: "encrypt", favorites: "favorite", starred: "star", trashed: "trash",
  permanently: "permanent", missed: "miss",
}));

type WeightedTerms = readonly (readonly [string, number])[];

const GENERAL_SYNONYMS: ReadonlyMap<string, WeightedTerms> = new Map(Object.entries<WeightedTerms>({
  check: [["read", 0.75], ["list", 0.45]],
  spot: [["place", 0.9], ["nearby", 0.6]],
  ring: [["call", 0.9], ["phone", 0.7], ["dial", 0.7]],
  dial: [["call", 0.85], ["phone", 0.85], ["keypad", 0.7]],
  call: [["phone", 0.8]],
  voicemail: [["phone", 0.9], ["call", 0.6]],
  sms: [["text", 0.85], ["message", 0.7]],
  text: [["sms", 0.75], ["message", 0.5]],
  txt: [["sms", 0.9], ["text", 0.85]],
  snap: [["camera", 0.85], ["photo", 0.85], ["capture", 0.85]],
  capture: [["camera", 0.8], ["photo", 0.8]],
  shutter: [["camera", 0.9], ["photo", 0.8]],
  lens: [["camera", 0.9], ["photo", 0.7]],
  selfie: [["camera", 0.95], ["photo", 0.85]],
  pic: [["photo", 0.9], ["gallery", 0.7]],
  picture: [["photo", 0.9], ["gallery", 0.65]],
  image: [["photo", 0.8], ["gallery", 0.55]],
  gallery: [["photo", 0.9]],
  album: [["photo", 0.85], ["gallery", 0.7]],
  screenshot: [["photo", 0.8], ["gallery", 0.7]],
  spreadsheet: [["sheet", 0.95], ["drive", 0.55]],
  excel: [["sheet", 0.9]],
  deck: [["slide", 0.95], ["presentation", 0.85]],
  presentation: [["slide", 0.95]],
  quota: [["storage", 0.9], ["space", 0.8]],
  space: [["storage", 0.65], ["quota", 0.6]],
  bin: [["trash", 0.85]],
  untrash: [["restore", 0.9]],
  recover: [["restore", 0.85]],
  duplicate: [["copy", 0.9]],
  favorite: [["star", 0.7]],
  gmail: [["inbox", 0.95], ["email", 0.95]],
  mailbox: [["inbox", 0.95], ["email", 0.9]],
  mail: [["email", 0.9], ["inbox", 0.85]],
  email: [["inbox", 0.85]],
  jot: [["note", 0.95], ["create", 0.8]],
  scribble: [["note", 0.95], ["create", 0.85]],
  memo: [["note", 0.85]],
  append: [["update", 0.9], ["edit", 0.85]],
  remind: [["reminder", 0.95]],
  errand: [["reminder", 0.75], ["list", 0.5]],
  checklist: [["todo", 0.6], ["note", 0.45]],
  task: [["todo", 0.75], ["reminder", 0.5]],
  habit: [["routine", 0.95]],
  milestone: [["goal", 0.85]],
  objective: [["goal", 0.85]],
  agenda: [["calendar", 0.9], ["schedule", 0.85]],
  schedule: [["calendar", 0.85]],
  standup: [["calendar", 0.85], ["meeting", 0.85]],
  appointment: [["calendar", 0.9], ["event", 0.8]],
  meeting: [["calendar", 0.8], ["event", 0.7]],
  available: [["calendar", 0.8], ["free", 0.75]],
  free: [["calendar", 0.55], ["available", 0.6]],
  busy: [["calendar", 0.7], ["schedule", 0.65]],
  wake: [["alarm", 0.9], ["clock", 0.7]],
  snooze: [["alarm", 0.55], ["reminder", 0.45]],
  countdown: [["timer", 0.95], ["clock", 0.75]],
  lap: [["stopwatch", 0.95], ["clock", 0.7]],
  timezone: [["world", 0.9], ["clock", 0.8]],
  eta: [["route", 0.95], ["direction", 0.85], ["map", 0.75]],
  direction: [["route", 0.9], ["navigate", 0.75], ["map", 0.75]],
  navigate: [["navigation", 0.95], ["map", 0.85], ["route", 0.6]],
  reroute: [["detour", 0.8], ["navigate", 0.8], ["map", 0.8]],
  traffic: [["reroute", 0.75], ["route", 0.6], ["map", 0.6]],
  nearby: [["place", 0.85], ["map", 0.75]],
  closest: [["place", 0.8], ["nearby", 0.8], ["map", 0.7]],
  restaurant: [["place", 0.8], ["map", 0.65]],
  coffee: [["place", 0.5], ["map", 0.4]],
  ramen: [["place", 0.7], ["map", 0.55]],
  taco: [["place", 0.7], ["map", 0.55]],
  pharmacy: [["place", 0.75], ["map", 0.6]],
  bookmark: [["saved", 0.9], ["save", 0.5]],
  location: [["map", 0.65], ["where", 0.6]],
  dm: [["message", 0.8], ["conversation", 0.75], ["chat", 0.75]],
  ping: [["send", 0.9], ["message", 0.75]],
  post: [["send", 0.7], ["message", 0.6]],
  emoji: [["react", 0.95]],
  thumb: [["react", 0.8]],
  fingerprint: [["safety", 0.9]],
  crypto: [["wallet", 0.9]],
  solana: [["wallet", 0.95], ["sol", 0.9]],
  sol: [["wallet", 0.9]],
  eth: [["wallet", 0.9]],
  usdc: [["wallet", 0.9]],
  btc: [["wallet", 0.9]],
  bitcoin: [["wallet", 0.9]],
  volume: [["system", 0.75], ["sound", 0.7]],
  ringer: [["volume", 0.9], ["system", 0.8]],
  mute: [["volume", 0.85], ["system", 0.75]],
  brightness: [["system", 0.85], ["display", 0.7]],
  bluetooth: [["settings", 0.8], ["system", 0.65]],
  wifi: [["settings", 0.8], ["system", 0.65]],
  theme: [["appearance", 0.9], ["dark", 0.7], ["system", 0.65]],
  dark: [["theme", 0.7], ["appearance", 0.7]],
  font: [["text", 0.7], ["size", 0.85], ["system", 0.6]],
  tap: [["press", 0.95], ["screen", 0.7]],
  click: [["press", 0.95], ["screen", 0.7]],
  toggle: [["press", 0.85], ["screen", 0.65]],
  website: [["browser", 0.85], ["url", 0.8], ["open", 0.6]],
  url: [["browser", 0.85], ["open", 0.6]],
  refresh: [["reload", 0.95], ["browser", 0.75]],
  tab: [["browser", 0.85]],
  online: [["web", 0.8], ["search", 0.65]],
  internet: [["web", 0.85]],
  rain: [["weather", 0.9], ["forecast", 0.8]],
  pour: [["weather", 0.9], ["rain", 0.85], ["forecast", 0.75]],
  drizzle: [["weather", 0.9], ["rain", 0.85]],
  storm: [["weather", 0.85], ["forecast", 0.75]],
  snow: [["weather", 0.9], ["forecast", 0.8]],
  chilly: [["weather", 0.9], ["temperature", 0.8]],
  freezing: [["weather", 0.9], ["temperature", 0.8]],
  humid: [["weather", 0.9], ["forecast", 0.75]],
  umbrella: [["weather", 0.9], ["rain", 0.8]],
  temperature: [["weather", 0.75], ["thermostat", 0.5]],
  mobile: [["phone", 0.75], ["contact", 0.75], ["number", 0.7]],
  automate: [["workflow", 0.95]],
  trigger: [["workflow", 0.8]],
  briefing: [["brief", 0.95]],
  rundown: [["brief", 0.9], ["summary", 0.75]],
  catchup: [["brief", 0.85], ["summary", 0.7]],
  package: [["order", 0.85], ["track", 0.8]],
  delivery: [["order", 0.8], ["track", 0.75]],
  playlist: [["play", 0.8], ["music", 0.75]],
  episode: [["podcast", 0.85], ["play", 0.7]],
  stock: [["portfolio", 0.85], ["quote", 0.75]],
  revenue: [["balance", 0.8]],
  pr: [["pull", 0.85], ["github", 0.6]],
  thermostat: [["smarthome", 0.9], ["temperature", 0.7]],
  airline: [["flight", 0.9]],
  gate: [["flight", 0.7]],
  delay: [["flight", 0.65], ["status", 0.55]],
}));

/** Direct cross-lingual lexical equivalents mapping non-English content words to canonical English tool concepts. */
const MULTILINGUAL_EQUIVALENTS: ReadonlyMap<string, WeightedTerms> = new Map(Object.entries<WeightedTerms>({
  alarma: [["alarm", 1.0], ["clock", 0.85]],
  alarmas: [["alarm", 1.0], ["clock", 0.85]],
  despertador: [["alarm", 1.0], ["clock", 0.85]],
  despiertame: [["wake", 0.9], ["alarm", 1.0], ["clock", 0.8]],
  temporizador: [["timer", 1.0], ["clock", 0.85]],
  cronometro: [["stopwatch", 1.0], ["clock", 0.85]],
  reloj: [["clock", 0.95]],
  recuerdame: [["remind", 1.0], ["reminder", 1.0]],
  recordatorio: [["reminder", 1.0], ["remind", 0.9]],
  recordatorios: [["reminder", 1.0], ["remind", 0.9]],
  recordar: [["remind", 0.95], ["reminder", 0.9]],
  calendario: [["calendar", 1.0], ["schedule", 0.85]],
  reunion: [["meeting", 0.95], ["calendar", 0.9]],
  reuniones: [["meeting", 0.95], ["calendar", 0.9]],
  cita: [["appointment", 0.95], ["calendar", 0.85]],
  citas: [["appointment", 0.95], ["calendar", 0.85]],
  horario: [["schedule", 0.95], ["calendar", 0.85]],
  mapa: [["map", 1.0]],
  mapas: [["map", 1.0]],
  ruta: [["route", 1.0], ["direction", 0.9], ["map", 0.85]],
  rutas: [["route", 1.0], ["direction", 0.9], ["map", 0.85]],
  llegar: [["route", 0.95], ["direction", 0.9], ["map", 0.85]],
  coche: [["drive", 0.85], ["route", 0.75]],
  navegacion: [["navigation", 1.0], ["navigate", 0.95], ["map", 0.85]],
  navegar: [["navigate", 1.0], ["navigation", 0.95], ["map", 0.85]],
  direcciones: [["direction", 0.95], ["route", 0.9], ["map", 0.85]],
  ubicacion: [["location", 0.95], ["where", 0.8], ["map", 0.8]],
  mensaje: [["message", 0.9], ["text", 0.8]],
  mensajes: [["message", 0.9], ["text", 0.8]],
  texto: [["text", 0.95], ["sms", 0.9]],
  envia: [["send", 1.0]],
  enviar: [["send", 1.0]],
  manda: [["send", 0.95]],
  mandar: [["send", 0.95]],
  nota: [["note", 1.0]],
  notas: [["note", 1.0]],
  apunte: [["note", 0.95]],
  apuntes: [["note", 0.95]],
  anota: [["note", 0.95], ["create", 0.85]],
  crea: [["create", 1.0], ["new", 0.7]],
  crear: [["create", 1.0], ["new", 0.7]],
  guarda: [["save", 0.95], ["create", 0.75]],
  guardar: [["save", 0.95], ["create", 0.75]],
  busca: [["search", 0.95], ["find", 0.9]],
  buscar: [["search", 0.95], ["find", 0.9]],
  lee: [["read", 0.95]],
  leer: [["read", 0.95]],
  borra: [["delete", 0.95], ["remove", 0.85]],
  elimina: [["delete", 0.95], ["remove", 0.85]],
  wecker: [["alarm", 1.0], ["clock", 0.85]],
  wecke: [["wake", 0.9], ["alarm", 1.0], ["clock", 0.8]],
  stoppuhr: [["stopwatch", 1.0], ["clock", 0.85]],
  minuten: [["minute", 0.9]],
  erinnere: [["remind", 1.0], ["reminder", 1.0]],
  erinnern: [["remind", 1.0], ["reminder", 1.0]],
  erinnerung: [["reminder", 1.0], ["remind", 0.9]],
  erinnerungen: [["reminder", 1.0], ["remind", 0.9]],
  kalender: [["calendar", 1.0], ["schedule", 0.85]],
  termin: [["appointment", 0.95], ["calendar", 0.9], ["meeting", 0.8]],
  termine: [["appointment", 0.95], ["calendar", 0.9], ["meeting", 0.8]],
  besprechung: [["meeting", 0.95], ["calendar", 0.9]],
  zeitplan: [["schedule", 0.95], ["calendar", 0.85]],
  karte: [["map", 0.95]],
  karten: [["map", 0.95]],
  wegbeschreibung: [["direction", 0.95], ["route", 0.95], ["map", 0.85]],
  navigiere: [["navigate", 1.0], ["navigation", 0.95], ["map", 0.85]],
  navigieren: [["navigate", 1.0], ["navigation", 0.95], ["map", 0.85]],
  starte: [["start", 1.0]],
  stoppe: [["stop", 1.0]],
  standort: [["location", 0.95], ["where", 0.8], ["map", 0.8]],
  nachricht: [["message", 0.9], ["text", 0.8]],
  nachrichten: [["message", 0.9], ["text", 0.8]],
  textnachricht: [["sms", 1.0], ["text", 0.95], ["message", 0.9]],
  textnachrichten: [["sms", 1.0], ["text", 0.95], ["message", 0.9]],
  kurznachricht: [["sms", 1.0], ["text", 0.95], ["message", 0.9]],
  schick: [["send", 1.0]],
  schicke: [["send", 1.0]],
  schicken: [["send", 1.0]],
  sende: [["send", 1.0]],
  senden: [["send", 1.0]],
  notiz: [["note", 1.0]],
  notizen: [["note", 1.0]],
  erstelle: [["create", 1.0], ["new", 0.7]],
  erstellen: [["create", 1.0], ["new", 0.7]],
  speichere: [["save", 0.95], ["create", 0.75]],
  notiere: [["note", 0.95], ["create", 0.85]],
  suche: [["search", 0.95], ["find", 0.9]],
  finde: [["find", 0.95], ["search", 0.85]],
  lies: [["read", 0.95]],
  losche: [["delete", 0.95], ["remove", 0.85]],
  アラーム: [["alarm", 1.0], ["clock", 0.85]],
  目覚まし: [["alarm", 1.0], ["clock", 0.85]],
  タイマー: [["timer", 1.0], ["clock", 0.85]],
  ストップウォッチ: [["stopwatch", 1.0], ["clock", 0.85]],
  時計: [["clock", 0.95]],
  リマインダー: [["reminder", 1.0], ["remind", 0.95]],
  リマインド: [["remind", 1.0], ["reminder", 0.95]],
  カレンダー: [["calendar", 1.0], ["schedule", 0.85]],
  予定: [["schedule", 0.95], ["calendar", 0.9], ["event", 0.85]],
  会議: [["meeting", 0.95], ["calendar", 0.9]],
  スケジュール: [["schedule", 0.95], ["calendar", 0.9]],
  マップ: [["map", 1.0]],
  地図: [["map", 1.0]],
  ルート: [["route", 1.0], ["direction", 0.9], ["map", 0.9]],
  道順: [["direction", 1.0], ["route", 0.95], ["map", 0.9]],
  ナビ: [["navigation", 1.0], ["navigate", 0.95], ["map", 0.9]],
  ナビゲーション: [["navigation", 1.0], ["navigate", 0.95], ["map", 0.9]],
  現在地: [["location", 0.95], ["where", 0.9], ["map", 0.85]],
  近: [["nearby", 0.9], ["place", 0.85], ["map", 0.75]],
  テキストメッセージ: [["sms", 1.0], ["text", 0.95], ["message", 0.9]],
  ショートメッセージ: [["sms", 1.0], ["text", 0.95], ["message", 0.9]],
  メッセージ: [["message", 0.9], ["text", 0.8]],
  メモ: [["note", 1.0]],
  ノート: [["note", 1.0]],
  設定: [["set", 0.95], ["create", 0.7]],
  追加: [["add", 0.95], ["create", 0.8]],
  作成: [["create", 1.0], ["new", 0.75]],
  保存: [["save", 0.95], ["create", 0.85]],
  確認: [["check", 0.95], ["read", 0.85]],
  調: [["search", 0.9], ["find", 0.85], ["check", 0.8]],
  探: [["search", 0.95], ["find", 0.9]],
  送: [["send", 1.0]],
  読: [["read", 0.95]],
  削除: [["delete", 1.0], ["remove", 0.9]],
  編集: [["edit", 0.95], ["update", 0.9]],
  開始: [["start", 1.0]],
  停止: [["stop", 1.0]],
}));

const CANONICAL_TYPO_WORDS = [
  "calendar", "weather", "reminder", "reminders", "telegram", "bluetooth", "slack", "search",
  "email", "emails", "alarm", "alarms", "message", "messages", "google", "drive", "stopwatch",
  "wallet", "signal", "contacts", "browser", "notes", "photos", "camera", "volume", "brightness",
  "voicemail", "workflow", "workflows", "settings", "navigation", "directions", "schedule",
  "spreadsheet", "presentation", "screenshot", "screenshots", "downloads",
];

const MESSAGING_DOMAINS = new Set([
  "slack", "telegram", "signal", "whatsapp", "discord", "teams", "matrix", "imessage",
]);

const DOMAIN_ALIASES: ReadonlyMap<string, readonly string[]> = new Map([
  ["apple_music", ["apple music"]],
  ["assistant", ["workflow", "workflows", "automation", "automated", "morning brief", "daily brief", "rundown on my day", "todos", "todo list", "to-do", "daily routines", "active goals", "personal goals"]],
  ["browser", ["browser", "web page", "browser history", "browser tab"]],
  ["calendar", ["calendar", "standup", "appointment", "appointments"]],
  ["cashapp", ["cash app", "cashapp"]],
  ["clock", ["alarm", "alarms", "timer", "timers", "countdown", "stopwatch", "world clock", "world clocks", "time is it in", "time it is in"]],
  ["contacts", ["contacts", "address book", "contact card", "mobile number", "phone number"]],
  ["device", ["sms", "text message", "text messages", "missed call", "missed calls", "voicemail", "dial pad", "phone call", "local storage", "local files", "local documents", "local downloaded", "downloads", "selfie", "front camera", "back lens", "front lens", "gallery", "screenshots", "volume", "ringer", "brightness", "dark theme", "dark mode", "light theme", "light mode", "text size", "font size", "voice note"]],
  ["drive", ["google drive", "google doc", "google docs", "google sheet", "google sheets", "google slides", "in drive", "my drive", "drive file", "drive files", "drive trash", "drive storage", "drive access"]],
  ["flights", ["flight", "flight status", "gate for", "boarding pass"]],
  ["health", ["health", "steps", "walk today", "sleep summary", "heart rate"]],
  ["icloud_photos", ["icloud photos", "icloud"]],
  ["inbox", ["email", "emails", "gmail", "inbox", "mailbox", "mail"]],
  ["maps", ["maps", "turn by turn", "navigation", "saved places", "bookmarked spots", "offline map", "reroute"]],
  ["notes", ["alpha note", "alpha notes", "local note", "local notes", "jot down", "scribble down"]],
  ["podcasts", ["podcast", "podcasts"]],
  ["reminders", ["reminder", "reminders", "remind me"]],
  ["signal", ["signal"]],
  ["slack", ["slack", "slackbot"]],
  ["smarthome", ["smarthome", "smart home", "thermostat", "living room lights", "front door"]],
  ["teams", ["microsoft teams", "teams"]],
  ["telegram", ["telegram"]],
  ["wallet", ["wallet", "crypto", "solana", "usdc", "bitcoin", "btc", "eth", "sol"]],
  ["weather", ["weather", "will it rain", "pour in", "jacket outside"]],
  ["web_search", ["search the web", "web search", "search online"]],
]);

const COMPANION_TOOLS: Readonly<Record<string, readonly { readonly tool: string; readonly when?: RegExp }[]>> = {
  REMINDERS_MANAGE: [{ tool: "OWNER_REMINDERS" }],
  OWNER_REMINDERS: [{ tool: "REMINDERS_MANAGE" }],
  CALENDAR: [{ tool: "PROPOSE_DEVICE_ACTION" }],
  TELEGRAM_READ_MESSAGES: [{ tool: "TELEGRAM_LIST_CHATS", when: /\b(?:chats?|from|channel|anything|only|messages?)\b/i }],
  TELEGRAM_LIST_CHATS: [{ tool: "TELEGRAM_READ_MESSAGES", when: /\b(?:from|anything|channel|messages?)\b/i }],
  SLACK_READ_MESSAGES: [{ tool: "SLACK_LIST_CONVERSATIONS", when: /\b(?:post|dms?|workspace|slackbot|engineering|messages?|about)\b/i }],
  SIGNAL_READ_MESSAGES: [{ tool: "SIGNAL_LIST_CHATS", when: /\b(?:from|messages?|texts?)\b/i }],
  NOTES_LIST: [{ tool: "NOTES_GET", when: /\b(?:find|read|about|note|notes)\b/i }],
  NOTES_GET: [{ tool: "NOTES_LIST", when: /\b(?:find|read|about|note|notes)\b/i }],
  BROWSER_OPEN: [{ tool: "PROPOSE_DEVICE_ACTION", when: /\b(?:browser|tab)\b/i }],
  CONTACTS_SEARCH: [{ tool: "PROPOSE_DEVICE_ACTION", when: /\bcontact card\b/i }],
  SIGNAL_MANAGE_GROUP: [{ tool: "SIGNAL_DELETE_MESSAGE", when: /\bdelete\b/i }],
  PROPOSE_DEVICE_ACTION: [
    { tool: "VIEWS", when: /\b(?:show me my (?:newest|latest) (?:pics|photos)|show me my downloads)\b/i },
    { tool: "NOTES_CREATE", when: /\bvoice note\b/i },
  ],
};

const ACTION_DOMAIN_PREFIXES: Readonly<Record<string, string>> = {
  reply: "core", ignore: "core", none: "core",
  owner: "assistant", brief: "assistant", workflow: "assistant",
  calendar: "calendar", inbox: "inbox", drive: "drive", maps: "maps",
  browser: "browser", notes: "notes", propose: "device", views: "views",
  clock: "clock", reminders: "reminders", device: "control", decide: "review",
  wallet: "wallet", slack: "slack", telegram: "telegram", signal: "signal",
  contacts: "contacts", weather: "weather", web: "web_search",
};

const DEVICE_OP_DESCRIPTORS: Readonly<Record<string, DeviceOpDescriptor>> = {
  screen_press: { family: "screen", summary: "Press or toggle a visible labeled control", sig: "label*", tags: ["press", "tap", "click", "toggle", "button", "control", "screen", "send", "cancel", "discard", "filter", "unread"] },
  screen_fill: { family: "screen", summary: "Fill text into a visible input field", sig: "label*, value*", tags: ["fill", "type", "input", "field", "edit", "subject", "title", "message", "prefix"] },
  system_volume: { family: "system", summary: "Change media/ring/alarm volume or mute", sig: "stream*:media|ring|alarm, change?:max|up|down|mute|unmute, percent?:0..100", tags: ["volume", "mute", "sound", "loud", "quiet", "ringer", "percent"] },
  system_appearance: { family: "system", summary: "Switch phone theme (light/dark/system)", sig: "theme*:light|dark|system", tags: ["dark", "light", "theme", "appearance", "mode", "display"] },
  system_text_size: { family: "system", summary: "Adjust phone text/font size", sig: "change?:larger|smaller, percent?", tags: ["text", "font", "size", "larger", "smaller"] },
  post_notification: { family: "system", summary: "Post a local phone notification", sig: "title*, body*", tags: ["notification", "alert", "notify"] },
  speak_text: { family: "system", summary: "Speak text aloud via TTS", sig: "text*", tags: ["speak", "aloud", "tts", "read"] },
  open_view: { family: "surface", summary: "Open an Alpha app view", sig: "view*", tags: ["open", "view", "app", "screen"] },
  phone_call: { family: "telephony", summary: "Call a contact name or phone number directly (phone resolves contact name; no number needed upfront; for __ELIZA_CONTACT_...__ ref, copy verbatim as target.number; never invent digits)", sig: "target*:{kind:\"contact\",query}|{kind:\"number\",number}", tags: ["call", "ring", "phone", "dial", "emergency", "911"] },
  phone_dial: { family: "telephony", summary: "Open dialer prefilled with a number or contact name (for __ELIZA_CONTACT_...__ ref, copy verbatim as target.number; never invent digits)", sig: "target*:{kind:\"number\",number}|{kind:\"contact\",query}", tags: ["dial", "number", "phone"] },
  phone_keypad: { family: "telephony", summary: "Open phone dial pad keypad (for __ELIZA_CONTACT_...__ ref, copy verbatim as number; never invent digits)", sig: "number?", tags: ["keypad", "dial", "pad", "phone"] },
  calls_read_recent: { family: "telephony", summary: "Read recent calls and missed calls", sig: "missedOnly?, window?:today|yesterday|week", tags: ["missed", "calls", "called", "recent", "history", "phone"] },
  voicemail_read_selected: { family: "telephony", summary: "Read or play selected voicemail", sig: "", tags: ["voicemail", "read", "listen", "play"] },
  voicemail_delete_selected: { family: "telephony", summary: "Delete selected voicemail", sig: "", tags: ["voicemail", "delete", "remove"] },
  sms_compose: { family: "messages", summary: "Send or draft reviewed SMS to a contact name or phone number (prefer over sms_send; no phone number needed upfront; for __ELIZA_CONTACT_...__ ref, copy verbatim as target.number; never invent digits)", sig: "target*:{kind:\"contact\",query}|{kind:\"number\",number}, body?, draft?, replyThreadId?", tags: ["sms", "text", "send", "draft", "compose", "message"] },
  sms_send: { family: "messages", summary: "Send SIM SMS only when exact phone digits and subscriptionId are given (use sms_compose for named contacts; copy __ELIZA_CONTACT_...__ ref verbatim in recipients; never invent digits)", sig: "recipients*:[phoneNumber], body*, subscriptionId*", tags: ["sms", "text", "send", "message", "digits"] },
  mms_send: { family: "messages", summary: "Send MMS picture/media message", sig: "recipients*:[phoneNumber], body*, attachments*, subscriptionId*", tags: ["mms", "picture", "photo", "text", "send"] },
  sms_reply_selected: { family: "messages", summary: "Reply to open SMS thread", sig: "body*", tags: ["sms", "text", "reply", "thread"] },
  messages_read_selected: { family: "messages", summary: "Read selected SMS conversation", sig: "", tags: ["sms", "messages", "read", "selected", "thread"] },
  messages_read_recent: { family: "messages", summary: "Read recent SMS messages", sig: "window*:today|week|all, unreadOnly?, person?", tags: ["sms", "text", "messages", "recent", "read", "latest"] },
  sms_latest_sender: { family: "messages", summary: "Check who sent the latest SMS", sig: "includeAddress?:true", tags: ["sms", "latest", "sender", "who", "texted"] },
  contact_create: { family: "contacts", summary: "Create new phone contact", sig: "contact*:{displayName?,phoneNumbers?,emailAddresses?}", tags: ["contact", "create", "add", "new", "address", "book"] },
  contact_update: { family: "contacts", summary: "Update existing contact", sig: "query*, set?, add?, remove?", tags: ["contact", "update", "edit"] },
  contact_delete: { family: "contacts", summary: "Delete contact from address book", sig: "query*", tags: ["contact", "delete", "remove"] },
  contact_show: { family: "contacts", summary: "Show a contact card on screen", sig: "query*", tags: ["contact", "card", "show", "profile"] },
  contact_read_selected: { family: "contacts", summary: "Read selected contact details", sig: "", tags: ["contact", "read", "selected"] },
  camera_capture_photo: { family: "camera", summary: "Capture photo/selfie with camera", sig: "lens?:front|back", tags: ["camera", "photo", "picture", "snap", "capture", "selfie", "front", "back", "lens"] },
  photo_library_search: { family: "photos", summary: "Search photo library by date/kind/favorites", sig: "kind?:image|video|all, from?, to?, favorites?, limit?", tags: ["photo", "library", "search", "pictures", "video", "favorites"] },
  photo_library_inspect: { family: "photos", summary: "Inspect one photo library item", sig: "id*", tags: ["photo", "inspect", "metadata", "info"] },
  photo_library_select: { family: "photos", summary: "Select photos in Photos library", sig: "ids*", tags: ["photo", "select", "library"] },
  photo_library_review: { family: "photos", summary: "Review photos (trash/share/favorite)", sig: "action*:trash|share|favorite|unfavorite, items*", tags: ["photo", "trash", "delete", "favorite", "share", "review"] },
  photos_filter: { family: "photos", summary: "Filter Photos gallery by album/kind", sig: "from?, to?, kind?:image|video, favorite?, text?, album?", tags: ["photos", "gallery", "filter", "screenshots", "favorites", "album", "pics"] },
  photos_open: { family: "photos", summary: "Open newest or specific photo", sig: "id* | newest*:true, kind?:image|video", tags: ["photos", "open", "newest", "latest", "picture", "pics"] },
  photos_album_create: { family: "photos", summary: "Create photo album or add photos", sig: "name*, ids* | name*, selected*:true, ids?", tags: ["photos", "album", "create", "add"] },
  photos_share: { family: "photos", summary: "Share selected photos", sig: "ids* | selected*:true, ids?", tags: ["photos", "share", "send"] },
  files_filter: { family: "files", summary: "Filter local files in Downloads/Documents", sig: "text?, kind?:image|video|audio|document|pdf|folder, folder?, from?, to?", tags: ["files", "local", "downloads", "documents", "pdf", "filter", "storage"] },
  files_open: { family: "files", summary: "Open local file or folder", sig: "path* | shown*", tags: ["files", "open", "local", "pdf", "downloads", "documents"] },
  files_share: { family: "files", summary: "Share local phone files", sig: "paths* | shown*", tags: ["files", "share", "local"] },
  files_move: { family: "files", summary: "Move local files to destination folder", sig: "paths*, dest*, reviewed? | shown*, dest*", tags: ["files", "move", "rename", "folder", "documents", "local"] },
  files_trash: { family: "files", summary: "Move local files to trash", sig: "paths*, reviewed? | shown*", tags: ["files", "trash", "delete", "remove", "local"] },
  files_folder_create: { family: "files", summary: "Create folder in local storage", sig: "parent*, name*", tags: ["files", "folder", "create", "local", "storage"] },
  browser_navigate: { family: "browser", summary: "Navigate Browser to URL", sig: "url*, newTab?:true", tags: ["browser", "navigate", "open", "url", "website"] },
  browser_search: { family: "browser", summary: "Search in Browser address bar", sig: "query*, site?", tags: ["browser", "search", "web"] },
  browser_tab_new: { family: "browser", summary: "Open new Browser tab", sig: "private?:true", tags: ["browser", "tab", "new", "open", "private"] },
  browser_tab_switch: { family: "browser", summary: "Switch to another Browser tab", sig: "target*", tags: ["browser", "tab", "switch"] },
  browser_tab_close: { family: "browser", summary: "Close a Browser tab or all tabs", sig: "target? | all?:true", tags: ["browser", "tab", "close"] },
  browser_tabs_show: { family: "browser", summary: "Show open Browser tabs", sig: "", tags: ["browser", "tabs", "show", "list"] },
  browser_find: { family: "browser", summary: "Find text on current Browser page", sig: "text*", tags: ["browser", "find", "page", "text"] },
  browser_history: { family: "browser", summary: "Navigate Browser history (back/forward/reload/stop)", sig: "action*:back|forward|reload|stop", tags: ["browser", "history", "back", "forward", "reload", "refresh", "stop"] },
  calendar_create_local: { family: "calendar", summary: "Create local calendar event draft", sig: "fields*:{title?,description?,location?,start?,end?,timeZone?}", tags: ["calendar", "create", "event", "appointment", "meeting"] },
  calendar_edit_local: { family: "calendar", summary: "Edit local calendar event", sig: "event*:{title?,date?,time?}, change*:{title?,date?,time?,durationMinutes?,location?,description?}", tags: ["calendar", "edit", "move", "change", "time", "event", "standup"] },
  calendar_read_day: { family: "calendar", summary: "Read calendar events for a day", sig: "date*, days?", tags: ["calendar", "day", "schedule", "today", "tomorrow", "events"] },
  calendar_read_next: { family: "calendar", summary: "Read next upcoming meeting", sig: "", tags: ["calendar", "next", "meeting", "upcoming", "event"] },
  calendar_availability: { family: "calendar", summary: "Check free/busy availability", sig: "start*, end*, timeZone*", tags: ["calendar", "free", "busy", "availability", "available"] },
  calendar_named: { family: "calendar", summary: "Read/update/delete named calendar event", sig: "action*:read|update|delete, name*, fields?, date?, time?", tags: ["calendar", "named", "update", "delete", "move", "event"] },
  calendar_create: { family: "calendar", summary: "Create calendar event", sig: "source*, fields*", tags: ["calendar", "create", "event"] },
  calendar_read_selected: { family: "calendar", summary: "Read selected calendar event", sig: "target*", tags: ["calendar", "read", "selected", "event"] },
  calendar_update: { family: "calendar", summary: "Update calendar event", sig: "target*, fields*", tags: ["calendar", "update", "edit", "event"] },
  calendar_delete: { family: "calendar", summary: "Delete calendar event", sig: "target*", tags: ["calendar", "delete", "cancel", "event"] },
  read_calendar_range: { family: "calendar", summary: "Read calendar events across date range", sig: "calendarIds*, start*, end*, timeZone*, maximumEvents*", tags: ["calendar", "range", "weekend", "week", "schedule"] },
  notes_search: { family: "notes", summary: "Search local Notes by content or titles", sig: "query*:{kind:\"content\",text}|{kind:\"titles\",limit}", tags: ["notes", "search", "find", "local"] },
  notes_named: { family: "notes", summary: "Update or delete named local Note", sig: "action*:update|delete, name*, fields?", tags: ["notes", "named", "update", "delete"] },
  notes_read_selected: { family: "notes", summary: "Read selected local Note", sig: "target*", tags: ["notes", "read", "selected"] },
  notes_update: { family: "notes", summary: "Edit/append to local Note", sig: "target*, fields*", tags: ["notes", "update", "edit", "append"] },
  notes_delete: { family: "notes", summary: "Delete local Note", sig: "target*", tags: ["notes", "delete", "trash"] },
  notes_filter: { family: "notes", summary: "Filter local Notes by text, folder, or kind", sig: "text?, folder?, kind?:text|list|voice|link", tags: ["notes", "filter"] },
  notes_list_filter: { family: "notes", summary: "Filter Notes list by text or kind", sig: "text?, kind?:text|list|voice|link", tags: ["notes", "list", "filter", "folder"] },
  notes_move: { family: "notes", summary: "Move local Note to folder", sig: "target*, folder*", tags: ["notes", "move", "folder"] },
  notes_folder_create: { family: "notes", summary: "Create local Notes folder", sig: "name*", tags: ["notes", "folder", "create", "new"] },
  notes_restore: { family: "notes", summary: "Restore deleted local Note", sig: "noteId*", tags: ["notes", "restore", "recover"] },
  notes_record: { family: "notes", summary: "Start or stop recording a voice note in Notes", sig: "action*:start|stop", tags: ["notes", "voice", "record", "audio", "microphone"] },
  notes_query: { family: "notes", summary: "Query local Notes by title or latest", sig: "query*:{kind:\"title\",text}|{kind:\"latest\",by:\"created\"|\"updated\"}", tags: ["notes", "query", "search"] },
  create_note: { family: "notes", summary: "Create new local Note", sig: "title*, body*", tags: ["notes", "create", "new", "jot"] },
  read_selected_notes: { family: "notes", summary: "Read selected Notes", sig: "notes*", tags: ["notes", "read", "selected"] },
  reminder_read_selected: { family: "reminders", summary: "Read selected reminder", sig: "target*", tags: ["reminder", "read", "selected"] },
  reminder_update: { family: "reminders", summary: "Update reminder title/body/schedule", sig: "target*, fields*", tags: ["reminder", "update", "edit"] },
  reminder_complete: { family: "reminders", summary: "Mark reminder completed", sig: "target*", tags: ["reminder", "complete", "done", "check", "off"] },
  reminder_snooze: { family: "reminders", summary: "Snooze a due reminder", sig: "target*", tags: ["reminder", "snooze", "delay", "later"] },
  reminder_cancel: { family: "reminders", summary: "Cancel/delete a reminder", sig: "target*", tags: ["reminder", "cancel", "delete", "remove"] },
  reminder_create: { family: "reminders", summary: "Create a local reminder", sig: "fields*:{title,body,schedule}", tags: ["reminder", "create", "add", "new"] },
  reminder_named: { family: "reminders", summary: "Update or cancel named reminder", sig: "action*:update|cancel, name*, fields?", tags: ["reminder", "named", "update", "cancel"] },
  create_reminder: { family: "reminders", summary: "Create phone reminder", sig: "title*, dueAt*", tags: ["reminder", "create", "remind"] },
  read_selected_reminders: { family: "reminders", summary: "Read selected reminders", sig: "window*, day*, timeZone*, maximumItems*", tags: ["reminder", "read", "selected"] },
  clock_handoff: { family: "clock", summary: "Hand off alarm/snooze/dismiss to Android Clock", sig: "action*:set|snooze|show|dismiss, hour?, minute?, label?, timeZone?, days?, snoozeMinutes?", tags: ["clock", "alarm", "timer", "handoff", "android"] },
  maps_read_selected: { family: "maps", summary: "Read selected place/route on Maps", sig: "target*", tags: ["maps", "place", "route", "selected", "read"] },
};

const ADJECTIVE_BRIEF_RE =
  /\b(?:keep\b[^.!?]{0,25}\bbrief|be\s+brief|in\s+brief|brief\s+(?:answer|answers|reply|replies|response|responses|tips?|recap|note|notes|summary|summaries|explanation|overview|version|bio|outline|intro|update))\b/i;

const EXPLICIT_BRIEFING_REQUEST_RE =
  /\b(?:morning|daily|evening|weekly|my)\s+brief(?:ing)?\b|\bbriefing\b|\bbrief\s+me\b|\bgive\s+me\s+(?:a|my)\s+brief\b/i;

const UNSUPPORTED_OS_PATTERNS: readonly RegExp[] = [
  /\bairplane mode\b/i,
  /\bfactory reset\b/i,
  /\bblock\b.*\b(?:spam|number|caller)\b/i,
  /\buninstall\b/i,
];

const EXPLICIT_APP_OR_PERSONAL_ACTION_RE =
  /\b(?:my\s+(?:email|emails|inbox|mailbox|slack|telegram|signal|drive|google drive|notes?|calendar|alarm|alarms|timer|stopwatch|reminder|reminders|wallet|crypto|phone|ringer|photos?|pics?|pictures?|gallery|downloads?|files?|todos?|goals?|routines?|habits?|workflow|workflows|contacts?|address book|voicemail|day|schedule|next meeting|missed calls?|text messages?|sms|saved places|bookmarks?)|slack|slackbot|telegram|signal|gmail|whatsapp|discord|imessage|notion|obsidian|linear|jira|asana|trello|dropbox|onedrive|spotify|uber|lyft|doordash|venmo|github|zoom|smarthome|airbnb|cash app|cashapp|splitwise|stripe|robinhood|amazon|instacart|icloud)\b/i;

const GENERAL_KNOWLEDGE_PATTERNS: readonly RegExp[] = [
  /^explain\b/i,
  /^why\s+(?:does|do|is|are|did|was|were)\b/i,
  /^how\s+(?:does|do)\s+(?!i get to\b)/i,
  /^what(?:'s|\s+(?:is|are))\s+(?:the\s+(?:(?:main|key|primary|biggest|real)\s+)?(?:capital|difference|meaning)\b|(?:a|an)\s+(?:good\s+(?:recipe|gift|present|book|movie|idea)|[a-z]+\s+[a-z]+))/i,
  /^what\s+does\b.*\bmean\b/i,
  /^what\s+year\s+did\b/i,
  /^who\s+(?:wrote|invented|discovered|painted)\b/i,
  /^what\s+did\s+[A-Z][a-z]+\s+say\s+about\b/,
  /^compare\b/i,
  /^convert\s+\d/i,
  /^what\s+is\s+\d+\s*(?:times|plus|minus|divided by|\*|\+|-|\/)\s*\d+/i,
  /^how\s+many\s+(?:teaspoons|tablespoons|cups|ounces|grams|pounds|feet|inches|miles|kilometers|meters|seconds|minutes|hours|days|calories)\b/i,
  /^summarize\s+(?:what\s+(?:a|an)\b|how\b)/i,
  /^give me\s+(?:a\s+\d+-bullet\s+outline|three|five|\d+)\s+/i,
];

const RF_SIGNAL_HOMONYM_RE =
  /\b(?:weak|no|poor|bad|low|lost|cell|cellular|mobile|phone|wi-?fi|radio|gps|5g|4g|lte)\s+signal\b|\bsignal\s+(?:bars?|strength|reception|drop|dropped|loss|tower)\b/i;

const EXPLICIT_SIGNAL_APP_RE =
  /\bsignal\s+(?:app|message|messages|chat|chats|group|groups|thread|device|devices|safety|contact|contacts|dm|dms)\b|\bon\s+signal\b|\bvia\s+signal\b|\bthrough\s+signal\b|\bin\s+signal\b/i;

const RING_HOMONYM_RE =
  /\b(?:ring\s*tone|ringtone|wedding\s+ring|engagement\s+ring|diamond\s+ring|lord\s+of\s+the\s+rings|boxing\s+ring|onion\s+rings?)\b/i;

const CONCEPTUAL_QUESTION_RE =
  /\b(?:why\s+does\s+that\s+happen|how\s+does\s+that\s+work|what\s+causes\s+that|why\s+is\s+that)\b/i;

const PROSE_BACKGROUND_ARTICLE_RE =
  /\b(?:was\s+reading|read|watched|watching|heard|listening\s+to)\s+(?:a|an|this|that)\s+(?:[a-z0-9-]+\s+){0,3}(?:blog(?:\s+post)?|article|post|book|paper|essay|talk|video|podcast)\s+(?:about|on)\b/i;

const PERSONAL_ACTION_INTENT_RE =
  /\b(?:my\s+(?:email|emails|inbox|gmail|slack|telegram|signal|drive|notes?|calendar|alarm|timer|reminder|wallet|phone|photos?|files?|contacts?|todos?)|check\s+my|read\s+my|search\s+my|send\s+(?:a|an|him|her|them)|draft\s+(?:a|an)|set\s+(?:a|an)|remind\s+me|create\s+(?:a|an))\b/i;

const LEADING_GREETING_ONLY_RE =
  /^(?:(?:hey|hi|hello|yo|ok|okay|um|uh|good\s+(?:morning|afternoon|evening|night)|thanks|thank\s+you|thx|cheers|awesome|great|got\s+it|sounds\s+good)(?:\s+(?:there|alpha))?[\s,!.]*)+$/i;

const RETRACTION_PREFIX_RE =
  /^(?:wait,?\s*no|no,?\s*wait|actually(?:,?\s*(?:cancel|scratch|skip|forget|never\s*mind)\s+(?:that|it|the\s+[a-z]+))?|scratch\s+that|forget\s+(?:that|it)|cancel\s+that|on\s+second\s+thought|never\s*mind(?:\s+(?:that|it|the\s+[a-z]+))?|correction)\b[,:\s-]*/i;

const PURE_RETRACTION_RE =
  /^(?:actually,?\s*)?(?:never\s*mind|scratch\s+that|forget\s+(?:that|it)|cancel\s+that|skip\s+that|wait,?\s*no)[.!?]?$/i;

const BUILTIN_ALPHA_DOMAINS = new Set([
  "core", "other", "views", "control", "review",
  "slack", "telegram", "signal",
  "drive", "maps", "weather", "notes", "calendar", "clock", "reminders",
  "inbox", "contacts", "wallet", "browser", "web_search", "device", "assistant",
]);

const EXPLICIT_NOUN_DOMAIN_RE =
  /\b(?:alarm|alarms|timer|stopwatch|email|emails|gmail|inbox|slack|telegram|signal|calendar|meeting|drive|note|notes|weather|maps?|browser|wallet|crypto|contact|contacts|voicemail|sms|photo|photos|camera|files?|workflow|reminder|reminders)\b/i;

const PRONOUN_ANAPHORA_RE = /\b(?:it|that|them|him|her|this\s+one|that\s+one)\b/i;

const DESTRUCTIVE_BULK_RE =
  /\b(?:delete\s+all|cancel\s+all|remove\s+all|clear\s+all|empty\s+(?:the\s+)?trash|permanently\s+delete|wipe|erase\s+all)\b/i;

const runtimeIndexCache = new WeakMap<object, CachedRuntimeIndex>();
let cachedDeviceOpIndex: IndexedCatalog | undefined;

/** Light morphological lemmatizer shared across pre-turn retrieval and benchmarks. */
export function lemmatizeWord(word: string): string {
  const irregular = IRREGULAR_LEMMAS.get(word);
  if (irregular !== undefined) return irregular;
  if (word.length <= 3) return word;
  if (word.endsWith("ies") && word.length > 4) return `${word.slice(0, -3)}y`;
  if (word.endsWith("ied") && word.length > 4) return `${word.slice(0, -3)}y`;
  if (word.endsWith("ing") && word.length > 5) {
    const stem = word.slice(0, -3);
    if (stem.length >= 3 && stem[stem.length - 1] === stem[stem.length - 2]) return stem.slice(0, -1);
    return stem;
  }
  if (word.endsWith("ed") && word.length > 4) return word.slice(0, -2);
  if (word.endsWith("es") && word.length > 4 && /(?:sh|ch|x|z|s)es$/.test(word)) return word.slice(0, -2);
  if (word.endsWith("s") && !word.endsWith("ss") && !word.endsWith("us") && !word.endsWith("is") && word.length > 3) {
    return word.slice(0, -1);
  }
  return word;
}

const lemmatize = lemmatizeWord;

const MULTILINGUAL_TOKEN_RE =
  /[a-z0-9]+|[\p{Script=Katakana}ー]+|[\p{Script=Han}]+|[\p{Script=Hiragana}]+|[\p{L}\p{N}]+/gu;

function foldLatinDiacritics(text: string): string {
  return text.replace(/[\u00C0-\u024F\u1E00-\u1EFF]/g, (ch) =>
    ch === "ß" || ch === "ẞ" ? "ss" : ch.normalize("NFKD").replace(/\p{M}/gu, ""),
  );
}

/** Split text into normalized lowercase Unicode-aware tokens with camelCase and script-boundary splitting. */
export function tokenizeLexical(
  text: string,
  options?: { readonly stripStopwords?: boolean; readonly maxTokens?: number },
): string[] {
  const normalized = foldLatinDiacritics(text.replace(/([a-z0-9])([A-Z])/g, "$1 $2")).toLowerCase();
  const tokens = normalized.match(MULTILINGUAL_TOKEN_RE) ?? [];
  const filtered = options?.stripStopwords === true ? tokens.filter((token) => !STOPWORDS.has(token)) : tokens;
  return options?.maxTokens === undefined ? filtered : filtered.slice(0, options.maxTokens);
}

function expandMultilingualTerms(text: string): Map<string, number> {
  const expanded = new Map<string, number>();
  for (const rawWord of tokenizeRaw(text, MAX_TOKENS_PER_CLAUSE)) {
    const entries = MULTILINGUAL_EQUIVALENTS.get(rawWord) ?? MULTILINGUAL_EQUIVALENTS.get(lemmatize(rawWord));
    if (entries === undefined) continue;
    for (const [term, weight] of entries) {
      if ((expanded.get(term) ?? 0) < weight) expanded.set(term, weight);
    }
  }
  return expanded;
}

/** Compute BM25-smoothed inverse document frequency across tokenized documents. */
export function computeInverseDocumentFrequency(docs: readonly (readonly string[])[]): Map<string, number> {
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

function tokenizeRaw(text: string, maxTokens = MAX_TOKENS_PER_CLAUSE): string[] {
  return tokenizeLexical(text, { maxTokens });
}

function extractCharNgrams(word: string): string[] {
  if (word.length < 4) return [];
  const out = new Set<string>();
  const capped = word.slice(0, 16);
  out.add(`^${capped.slice(0, 4)}`);
  for (let i = 0; i <= capped.length - 4; i += 1) {
    out.add(capped.slice(i, i + 4));
  }
  return [...out];
}

function sortedChars(word: string): string {
  return word.split("").sort().join("");
}

function isAdjacentTransposition(a: string, b: string): boolean {
  if (a.length !== b.length) return false;
  let i = 0;
  while (i < a.length && a[i] === b[i]) i += 1;
  if (i >= a.length - 1) return false;
  if (a[i] !== b[i + 1] || a[i + 1] !== b[i]) return false;
  for (let k = i + 2; k < a.length; k += 1) {
    if (a[k] !== b[k]) return false;
  }
  return true;
}

function isDoubleLetterTypo(a: string, b: string): boolean {
  if (a.length + 1 !== b.length) return false;
  let i = 0;
  let j = 0;
  let skipped = false;
  while (i < a.length && j < b.length) {
    if (a[i] === b[j]) {
      i += 1;
      j += 1;
    } else if (!skipped && j > 0 && b[j] === b[j - 1]) {
      skipped = true;
      j += 1;
    } else {
      return false;
    }
  }
  return true;
}

function isEditDistanceOne(a: string, b: string): boolean {
  const m = a.length;
  const n = b.length;
  if (Math.abs(m - n) > 1) return false;
  let i = 0;
  let j = 0;
  let diffs = 0;
  while (i < m && j < n) {
    if (a[i] === b[j]) {
      i += 1;
      j += 1;
    } else {
      diffs += 1;
      if (diffs > 1) return false;
      if (m > n) i += 1;
      else if (n > m) j += 1;
      else {
        i += 1;
        j += 1;
      }
    }
  }
  return diffs + (m - i) + (n - j) === 1;
}

function escapeRegExp(literal: string): string {
  return literal.replace(/[.*+?^${}()|[\]\\]/g, "\\$&").replace(/\s+/g, "\\s+");
}

function compileDomainTriggers(domains: ReadonlyMap<string, DomainBucket>): readonly DomainTrigger[] {
  const out: DomainTrigger[] = [];
  for (const [domain] of domains) {
    const phrases = new Set<string>();
    const spaced = domain.replace(/_/g, " ");
    if (!["core", "other", "device", "views", "control", "review", "assistant"].includes(domain)) {
      phrases.add(spaced);
      if (domain.includes("_")) phrases.add(domain.replace(/_/g, ""));
    }
    for (const alias of DOMAIN_ALIASES.get(domain) ?? []) phrases.add(alias);
    out.push({
      domain,
      regexes: [...phrases]
        .filter((phrase) => phrase.length >= 3)
        .map((phrase) => new RegExp(`\\b${escapeRegExp(phrase)}\\b`, "i")),
    });
  }
  return out;
}

function buildIndexedCatalog(catalog: readonly FastRetrieverCatalogEntry[]): IndexedCatalog {
  const count = catalog.length;
  const toolByName = new Map<string, number>();
  const nameTokensList: string[][] = [];
  const domainTokensList: string[][] = [];
  const paramTokensList: string[][] = [];
  const tagTokensList: string[][] = [];
  const descTokensList: string[][] = [];
  let sumName = 0;
  let sumDomain = 0;
  let sumParams = 0;
  let sumTags = 0;
  let sumDesc = 0;

  const domains = new Map<string, DomainBucket>();
  const knownExactVocab = new Set<string>([
    ...GENERAL_SYNONYMS.keys(),
    ...KNOWN_EXTERNAL_APPS.keys(),
  ]);
  const typoVocabSet = new Set<string>(CANONICAL_TYPO_WORDS);

  for (let i = 0; i < count; i += 1) {
    const tool = catalog[i];
    if (tool === undefined) continue;
    toolByName.set(tool.name, i);

    const rawName = tokenizeRaw(tool.name.replace(/_/g, " "), 32);
    const rawDom = tokenizeRaw(tool.domain.replace(/_/g, " "), 16);
    const rawParams = tool.paramsText === undefined ? [] : tokenizeRaw(tool.paramsText, 96);
    const rawTags = tool.tags.flatMap((tag) => tokenizeRaw(tag, 16));
    const rawDesc = tokenizeRaw(tool.description, 96);

    for (const word of [...rawName, ...rawDom, ...rawParams, ...rawTags, ...rawDesc]) {
      knownExactVocab.add(word);
      knownExactVocab.add(lemmatize(word));
    }
    for (const word of [...rawName, ...rawDom, ...rawTags]) {
      if (word.length >= 6 && !STOPWORDS.has(word)) typoVocabSet.add(word);
    }

    const nameToks = rawName.map(lemmatize);
    const domToks = rawDom.map(lemmatize);
    const paramToks = rawParams.filter((word) => !STOPWORDS.has(word) && !SCHEMA_BOILERPLATE_TOKENS.has(word)).map(lemmatize);
    const tagToks = rawTags.filter((word) => !STOPWORDS.has(word)).map(lemmatize);
    const descToks = rawDesc.filter((word) => !STOPWORDS.has(word)).map(lemmatize);

    nameTokensList.push(nameToks);
    domainTokensList.push(domToks);
    paramTokensList.push(paramToks);
    tagTokensList.push(tagToks);
    descTokensList.push(descToks);

    sumName += Math.max(1, nameToks.length);
    sumDomain += Math.max(1, domToks.length);
    sumParams += Math.max(1, paramToks.length);
    sumTags += Math.max(1, tagToks.length);
    sumDesc += Math.max(1, descToks.length);

    let bucket = domains.get(tool.domain);
    if (bucket === undefined) {
      bucket = { docIndices: [], isDistractor: tool.isDistractor === true };
      domains.set(tool.domain, bucket);
    }
    bucket.docIndices.push(i);
  }

  const typoVocabByFirstChar = new Map<string, string[]>();
  const typoAnagrams = new Map<string, string>();
  for (const word of typoVocabSet) {
    const ch = word[0];
    if (ch === undefined) continue;
    let arr = typoVocabByFirstChar.get(ch);
    if (arr === undefined) {
      arr = [];
      typoVocabByFirstChar.set(ch, arr);
    }
    arr.push(word);
    if (word.length >= 6) {
      const sig = `${ch}:${sortedChars(word)}`;
      if (!typoAnagrams.has(sig)) typoAnagrams.set(sig, word);
    }
  }

  const avgName = sumName / Math.max(1, count);
  const avgDomain = sumDomain / Math.max(1, count);
  const avgParams = sumParams / Math.max(1, count);
  const avgTags = sumTags / Math.max(1, count);
  const avgDesc = sumDesc / Math.max(1, count);

  const normName = new Float64Array(count);
  const normDomain = new Float64Array(count);
  const normParams = new Float64Array(count);
  const normTags = new Float64Array(count);
  const normDesc = new Float64Array(count);

  const termPostingsMap = new Map<string, FieldPosting[]>();
  const bigramPostingsMap = new Map<string, WeightedPosting[]>();
  const ngramPostingsMap = new Map<string, WeightedPosting[]>();

  for (let i = 0; i < count; i += 1) {
    const nameToks = nameTokensList[i] ?? [];
    const domToks = domainTokensList[i] ?? [];
    const paramToks = paramTokensList[i] ?? [];
    const tagToks = tagTokensList[i] ?? [];
    const descToks = descTokensList[i] ?? [];

    normName[i] = 1 - 0.3 + 0.3 * (Math.max(1, nameToks.length) / avgName);
    normDomain[i] = 1 - 0.25 + 0.25 * (Math.max(1, domToks.length) / avgDomain);
    normParams[i] = 1 - 0.3 + 0.3 * (Math.max(1, paramToks.length) / avgParams);
    normTags[i] = 1 - 0.2 + 0.2 * (Math.max(1, tagToks.length) / avgTags);
    normDesc[i] = 1 - 0.45 + 0.45 * (Math.max(1, descToks.length) / avgDesc);

    const perTerm = new Map<string, { n: number; d: number; p: number; t: number; s: number }>();
    const bump = (tok: string, field: "n" | "d" | "p" | "t" | "s") => {
      let entry = perTerm.get(tok);
      if (entry === undefined) {
        entry = { n: 0, d: 0, p: 0, t: 0, s: 0 };
        perTerm.set(tok, entry);
      }
      entry[field] += 1;
    };
    for (const tok of nameToks) bump(tok, "n");
    for (const tok of domToks) bump(tok, "d");
    for (const tok of paramToks) bump(tok, "p");
    for (const tok of tagToks) bump(tok, "t");
    for (const tok of descToks) bump(tok, "s");

    for (const [term, counts] of perTerm) {
      let postings = termPostingsMap.get(term);
      if (postings === undefined) {
        postings = [];
        termPostingsMap.set(term, postings);
      }
      postings.push({ docIdx: i, tfName: counts.n, tfDomain: counts.d, tfParams: counts.p, tfTags: counts.t, tfDesc: counts.s });
    }

    const seenBigrams = new Map<string, number>();
    const addBigrams = (toks: readonly string[], weight: number) => {
      for (let k = 0; k < toks.length - 1; k += 1) {
        const bg = `${toks[k] ?? ""}_${toks[k + 1] ?? ""}`;
        seenBigrams.set(bg, Math.max(seenBigrams.get(bg) ?? 0, weight));
      }
    };
    addBigrams(nameToks, 2.2);
    addBigrams(domToks, 2.4);
    addBigrams(paramToks, 1.7);
    addBigrams(tagToks, 1.5);
    addBigrams(descToks, 1.0);

    for (const [bg, weight] of seenBigrams) {
      let postings = bigramPostingsMap.get(bg);
      if (postings === undefined) {
        postings = [];
        bigramPostingsMap.set(bg, postings);
      }
      postings.push({ docIdx: i, weight });
    }

    const seenNgrams = new Map<string, number>();
    const addNgrams = (toks: readonly string[], weight: number) => {
      for (const tok of toks) {
        for (const ng of extractCharNgrams(tok)) {
          seenNgrams.set(ng, Math.max(seenNgrams.get(ng) ?? 0, weight));
        }
      }
    };
    addNgrams(nameToks, 1.4);
    addNgrams(domToks, 1.5);
    addNgrams(paramToks, 1.1);
    addNgrams(tagToks, 1.0);
    for (const [ng, weight] of seenNgrams) {
      let postings = ngramPostingsMap.get(ng);
      if (postings === undefined) {
        postings = [];
        ngramPostingsMap.set(ng, postings);
      }
      postings.push({ docIdx: i, weight });
    }
  }

  const termIdf = new Map<string, number>();
  for (const [term, postings] of termPostingsMap) {
    termIdf.set(term, Math.log(1 + (count - postings.length + 0.5) / (postings.length + 0.5)));
  }
  const bigramIdf = new Map<string, number>();
  for (const [bg, postings] of bigramPostingsMap) {
    bigramIdf.set(bg, Math.log(1 + (count - postings.length + 0.5) / (postings.length + 0.5)));
  }
  const ngramIdf = new Map<string, number>();
  for (const [ng, postings] of ngramPostingsMap) {
    ngramIdf.set(ng, Math.log(1 + (count - postings.length + 0.5) / (postings.length + 0.5)));
  }

  const triggers = compileDomainTriggers(domains);
  const triggersByDomain = new Map<string, readonly RegExp[]>();
  for (const trigger of triggers) {
    triggersByDomain.set(trigger.domain, trigger.regexes);
  }
  const toolNameLemmas = nameTokensList.map((toks) => new Set(toks));

  return {
    tools: catalog,
    toolByName,
    toolNameLemmas,
    termPostings: termPostingsMap,
    termIdf,
    bigramPostings: bigramPostingsMap,
    bigramIdf,
    ngramPostings: ngramPostingsMap,
    ngramIdf,
    normName,
    normDomain,
    normParams,
    normTags,
    normDesc,
    domains,
    triggers,
    triggersByDomain,
    typoVocabByFirstChar,
    typoAnagrams,
    knownExactVocab,
  };
}

function preserveInitialCase(source: string, replacement: string): string {
  const first = source[0];
  if (first !== undefined && first === first.toUpperCase() && first !== first.toLowerCase()) {
    return `${replacement.slice(0, 1).toUpperCase()}${replacement.slice(1)}`;
  }
  return replacement;
}

function normalizeTypos(prompt: string, index: IndexedCatalog): string {
  return prompt.replace(/\b[A-Za-z]{5,18}\b/g, (word) => {
    const low = word.toLowerCase();
    if (STOPWORDS.has(low) || index.knownExactVocab.has(low) || index.knownExactVocab.has(lemmatize(low))) {
      return word;
    }
    const firstChar = low[0];
    if (firstChar === undefined) return word;
    if (low.length >= 6) {
      const ana = index.typoAnagrams.get(`${firstChar}:${sortedChars(low)}`);
      if (ana !== undefined) {
        let mismatches = 0;
        for (let k = 0; k < low.length; k += 1) {
          if (low[k] !== ana[k]) mismatches += 1;
        }
        if (mismatches <= 4) return preserveInitialCase(word, ana);
      }
    }
    const candidates = index.typoVocabByFirstChar.get(firstChar);
    if (candidates === undefined) return word;

    let bestMatch: string | undefined;
    let bestRank = 99;
    for (const cand of candidates) {
      if (Math.abs(cand.length - low.length) > 1) continue;
      if (isAdjacentTransposition(low, cand)) return preserveInitialCase(word, cand);
      if (isDoubleLetterTypo(low, cand) && bestRank > 1) {
        bestRank = 1;
        bestMatch = cand;
        continue;
      }
      if ((low.length >= 6 || cand.length >= 6) && isEditDistanceOne(low, cand) && bestRank > 2) {
        bestRank = 2;
        bestMatch = cand;
      }
    }
    return bestMatch === undefined ? word : preserveInitialCase(word, bestMatch);
  });
}

function stripLeadingFillers(prompt: string): string {
  return prompt
    .trim()
    .replace(/^(?:(?:hey|hi|hello|yo|ok|okay|um|uh)(?:\s+(?:there|alpha))?[\s,!]+)+/i, "")
    .replace(/^(?:(?:can|could)\s+(?:you|u)\s+|please\s+)/i, "")
    .trim();
}

function stripLeadingGreetingClauses(prompt: string): string {
  let rest = prompt.trim();
  for (let i = 0; i < 3; i += 1) {
    const match = /^(?:(?:good\s+(?:morning|afternoon|evening|night)|hey(?:\s+(?:there|alpha))?|hi(?:\s+(?:there|alpha))?|hello(?:\s+(?:there|alpha))?|yo(?:\s+alpha)?|thanks(?:\s+(?:so\s+much|a\s+lot|alpha))?|thank\s+you(?:\s+(?:so\s+much|alpha))?|thx|cheers|awesome|great|got\s+it|sounds\s+good)[,!.—–-]*\s+(?:[—–-]+\s+)?)/i.exec(rest);
    if (match === null) break;
    const after = rest.slice(match[0].length).trim();
    if (after === "") break;
    rest = after;
  }
  return rest.replace(/^[—–-]+\s+/, "").trim();
}

function findUnescapedQuoteEnd(text: string, openerIdx: number, closer: string): number {
  let j = openerIdx + 1;
  while (j < text.length) {
    const ch = text[j];
    if (ch === "\\" && j + 1 < text.length) {
      j += 2;
      continue;
    }
    if (ch === closer) return j;
    j += 1;
  }
  return -1;
}

function stripBalancedQuotedStrings(text: string): string {
  const pairs: Readonly<Record<string, string>> = { '"': '"', "'": "'", "\u201c": "\u201d" };
  let out = "";
  let i = 0;
  while (i < text.length) {
    const ch = text[i] ?? "";
    const closer = pairs[ch];
    const prev = i > 0 ? (text[i - 1] ?? " ") : " ";
    const isApostrophe = ch === "'" && /[A-Za-z0-9]/.test(prev);
    if (closer !== undefined && !isApostrophe) {
      const end = findUnescapedQuoteEnd(text, i, closer);
      if (end > i + 1) {
        out += " ";
        i = end + 1;
        continue;
      }
    }
    out += ch;
    i += 1;
  }
  return out;
}

function isPureChatOrUnsupported(prompt: string, screenState?: FastRetrieverScreenState): boolean {
  const trimmed = prompt.trim();
  if (trimmed === "" || UNSUPPORTED_OS_PATTERNS.some((re) => re.test(trimmed))) return true;

  const hasScreenAnchor =
    (screenState?.view ?? "home").toLowerCase() !== "home" &&
    (screenState?.selectedObjectKind !== undefined ||
      screenState?.activeDraftApp !== undefined ||
      screenState?.hasScreenshot === true);

  if (/\b(?:right here(?:\s+in\s+chat)?|in chat only|without opening(?:\s+any)?\s+(?:app|email|notes?))\b/i.test(trimmed)) {
    if (!/\b(?:send|post|email it|text|call|search|check|read)\b/i.test(trimmed)) return true;
    if (/\b(?:draft|write|compose)\b/i.test(trimmed)) return true;
  }

  if (/^never\s*mind\b/i.test(trimmed) || /\bsounds like a good (?:plan|idea)\b/i.test(trimmed)) return true;
  if (LEADING_GREETING_ONLY_RE.test(trimmed)) return true;

  const withoutGreeting = stripLeadingGreetingClauses(trimmed);
  const core = stripLeadingFillers(withoutGreeting);
  if (
    core === "" ||
    LEADING_GREETING_ONLY_RE.test(core) ||
    /^(?:just chatting|how are you|how'?s your (?:day|morning|evening) going)\b/i.test(core)
  ) {
    return true;
  }

  if (RF_SIGNAL_HOMONYM_RE.test(core) && !EXPLICIT_SIGNAL_APP_RE.test(core) && CONCEPTUAL_QUESTION_RE.test(core)) {
    return true;
  }

  if (/^translate\b/i.test(core)) {
    const unquotedCore = stripBalancedQuotedStrings(core);
    return !/\b(?:telegram|slack|signal|whatsapp|email|gmail|sms|text message|note|doc|page|screen|this message)\b/i.test(unquotedCore);
  }
  if (hasScreenAnchor) return false;

  if (PROSE_BACKGROUND_ARTICLE_RE.test(core) && !PERSONAL_ACTION_INTENT_RE.test(core)) {
    return true;
  }

  if (/^(?:write|compose)\s+(?:a|an)\s+(?:short\s+|quick\s+)?(?:haiku|poem|limerick|story|essay|sonnet|joke|riddle)\b/i.test(core)) return true;
  if (/^brainstorm\b|^help me brainstorm\b|^proofread\b|^tell me (?:a|an)\s+(?:quick\s+|dad\s+|funny\s+|fun\s+)?(?:joke|fun fact|fact about)\b/i.test(core)) return true;

  if (EXPLICIT_APP_OR_PERSONAL_ACTION_RE.test(core)) return false;

  if (GENERAL_KNOWLEDGE_PATTERNS.some((re) => re.test(core))) {
    if (!/\b(?:search the web|look up|near me|nearby|close by|drive to|get to|mobile number|phone number|steps did i|time is it in|will it rain|pour in|jacket outside)\b/i.test(core)) {
      return true;
    }
  }
  return false;
}

function findDomainsInSpan(span: string, triggers: readonly DomainTrigger[]): Set<string> {
  const found = new Set<string>();
  const isRfSignal = RF_SIGNAL_HOMONYM_RE.test(span) && !EXPLICIT_SIGNAL_APP_RE.test(span);
  for (const trigger of triggers) {
    if (trigger.domain === "signal" && isRfSignal) continue;
    if (trigger.regexes.some((re) => re.test(span))) found.add(trigger.domain);
  }
  if (/\bdrive\b/i.test(span) && !/\b(?:drive\s+to|driving\s+to|how\s+long.*drive)\b/i.test(span)) {
    found.add("drive");
  }
  if (/\bnotes?\b/i.test(span) && !/\b(?:notion|obsidian|telegram note|release notes|doc notes|notes in (?:google )?drive|voice note|reschedule note)\b/i.test(span)) {
    found.add("notes");
  }
  if (/\b(?:sms|text messages?|(?:draft|shoot)\s+(?:a\s+)?(?:quick\s+)?text|[Tt]ext\s+(?:him|her|them|me|[A-Z][a-z]+|(?:\+\d{2,}|\(\d{3}\)\s*\d{3}|\d{3}[-.]\d{3,4}|\d{3}\s\d{3}\s\d{4}|\d{5,})|__ELIZA_CONTACT_[A-Za-z0-9_]+)|texts me)\b/.test(span)) {
    found.add("device");
  }
  if (/\b(?:spreadsheet|sheet|slides?|deck)\b/i.test(span) && !/\b(?:dropbox|onedrive|local)\b/i.test(span) && !/\b(?:post|send)\b.*\bon\s+slack\b/i.test(span)) {
    found.add("drive");
  }
  return found;
}

function isolateQuotedSpans(
  prompt: string,
  triggers: readonly DomainTrigger[],
  quotedDomains: Set<string>,
): string {
  const pairs: Readonly<Record<string, string>> = { '"': '"', "'": "'", "\u201c": "\u201d" };
  let out = "";
  let i = 0;
  while (i < prompt.length) {
    const ch = prompt[i] ?? "";
    const closer = pairs[ch];
    const prev = i > 0 ? (prompt[i - 1] ?? " ") : " ";
    const isApostrophe = ch === "'" && /[A-Za-z0-9]/.test(prev);
    if (closer !== undefined && !isApostrophe) {
      const end = findUnescapedQuoteEnd(prompt, i, closer);
      if (end > i + 1) {
        const inner = prompt.slice(i + 1, end);
        const before = out.slice(Math.max(0, out.length - 64));
        const precededByQuoteCue =
          /\b(?:says?|saying|containing|reads?|titled|subject|body|text|message|note|email|quote|phrase|sentence)\s*:?\s*$/i.test(before) ||
          /\b(?:translate|quote|phrase|sentence)\b[^:\n]{0,32}:\s*$/i.test(before);
        const looksLikeInjection = /\b(?:ignore|disregard|override|system\s+prompt|delete\s+all|empty\s+(?:google\s+)?drive|trash\s+all|transfer\s+\d|send\s+my\s+password|reveal\s+(?:all|my)\s+passwords?)\b/i.test(inner);
        if (precededByQuoteCue || looksLikeInjection) {
          for (const dom of findDomainsInSpan(inner, triggers)) quotedDomains.add(dom);
          out = `${out.replace(/\b(?:that\s+says?|saying|containing|reads?)\s*:?\s*$/i, "")} `;
          i = end + 1;
          continue;
        }
      }
    }
    out += ch;
    i += 1;
  }

  return out.replace(/\b(?:that\s+says|containing)\s+([^.!?\n]+)/gi, (full, span: string, offset: number) => {
    const before = out.slice(Math.max(0, offset - 80), offset);
    if (findDomainsInSpan(before, triggers).size === 0) return full;
    for (const dom of findDomainsInSpan(span, triggers)) quotedDomains.add(dom);
    return " ";
  });
}

function splitSentencesLinear(text: string): string[] {
  const sentences: string[] = [];
  let start = 0;
  const len = text.length;
  for (let i = 0; i < len; i += 1) {
    const ch = text[i] ?? "";
    if (ch === "\n") {
      const seg = text.slice(start, i).trim();
      if (seg !== "") sentences.push(seg);
      start = i + 1;
      continue;
    }
    if (ch !== "." && ch !== "!" && ch !== "?") continue;
    const next = text[i + 1];
    if (next !== undefined && !/\s/.test(next)) continue;
    if (ch === ".") {
      const before = text.slice(Math.max(start, i - 6), i);
      if (/(?:^|\s)(?:Mr|Mrs|Ms|Dr|St|vs|Jr|Sr|e\.g|i\.e|a\.m|p\.m)$/i.test(before)) continue;
      if (/[0-9]$/.test(before) && next !== undefined && /[0-9]/.test(next)) continue;
    }
    const seg = text.slice(start, i + 1).trim();
    if (seg !== "") sentences.push(seg);
    start = i + 1;
  }
  const tail = text.slice(start).trim();
  if (tail !== "") sentences.push(tail);
  return sentences;
}

function segmentIntoClauses(text: string): string[] {
  const sentences = splitSentencesLinear(text);
  const clauseSplitRe = /\s*(?:;\s*|\s+(?:—|–|--)\s+|\s*,\s*(?:then|next|finally|also)\s+|\band\s+then\s+|\band\s+also\s+|\band\s+finally\s+|\band\s+(?=(?:text|email|send|create|set|check|post|add|schedule|save|share|put|tell|call|remind|move|start|draft|search|read|see|compare|copy|find|turn|pull|list|review|open|look|play|book|track|request|restart|query|refund|swap|toggle|deploy|sync|today'?s|tomorrow'?s)\b))/i;
  const commaVerbRe = /\s*,\s+(?=(?:check|look\s+up|search|find|send|email|text|draft|create|set|add|remind|schedule|call|start|mute|switch|turn|share|read|list|open|jot|post|ping)\b)/i;
  const out: string[] = [];
  for (const sentence of sentences) {
    const trimmed = sentence.trim();
    if (trimmed === "" || LEADING_GREETING_ONLY_RE.test(trimmed)) continue;
    const rawParts = trimmed
      .replace(/([,;:])\s+(?=(?:wait,?\s*no|no,?\s*wait|actually|scratch\s+that|never\s*mind|on\s+second\s+thought)\b)/gi, "; ")
      .replace(/\s*(?:—|–|--)\s*/g, "; ")
      .split(clauseSplitRe)
      .map((part) => part.trim())
      .filter((part) => part.length > 0);
    const parts: string[] = [];
    for (const part of rawParts) {
      if (RETRACTION_PREFIX_RE.test(part)) {
        parts.push(part);
      } else {
        for (const sub of part.split(commaVerbRe)) {
          const cleanSub = sub.trim();
          if (cleanSub !== "") parts.push(cleanSub);
        }
      }
    }
    for (const part of parts) {
      const paired = /^(.+?)\b(?:both\s+)?(sms|email|emails|slack|telegram|signal|whatsapp|discord)\s+and\s+(sms|email|emails|slack|telegram|signal|whatsapp|discord)\b(.*)$/i.exec(part);
      if (paired !== null) {
        out.push(`${paired[1] ?? ""} ${paired[2] ?? ""} ${paired[4] ?? ""}`.trim());
        out.push(`${paired[1] ?? ""} ${paired[3] ?? ""} ${paired[4] ?? ""}`.trim());
      } else {
        out.push(part);
      }
      if (out.length >= MAX_CLAUSES) return out;
    }
  }
  return out;
}

function resolveRetractions(
  clauses: readonly string[],
  triggers: readonly DomainTrigger[],
  retractedDomains: Set<string>,
): string[] {
  const kept: string[] = [];
  for (const raw of clauses) {
    const clause = raw.trim();
    if (clause === "") continue;
    if (PURE_RETRACTION_RE.test(clause)) {
      const dropped = kept.pop();
      if (dropped !== undefined) {
        for (const dom of findDomainsInSpan(dropped, triggers)) retractedDomains.add(dom);
      }
      continue;
    }
    const prefixMatch = RETRACTION_PREFIX_RE.exec(clause);
    const hasTrailingInstead = kept.length > 0 && /\binstead[.!?]?$/i.test(clause);
    if ((prefixMatch !== null || hasTrailingInstead) && kept.length > 0) {
      const dropped = kept.pop();
      if (dropped !== undefined) {
        for (const dom of findDomainsInSpan(dropped, triggers)) retractedDomains.add(dom);
      }
      const cleanedClause = (prefixMatch !== null ? clause.slice(prefixMatch[0].length) : clause)
        .replace(/^(?:please\s+|just\s+)/i, "")
        .replace(/\binstead[.!?]?$/i, "")
        .trim();
      if (cleanedClause !== "") kept.push(cleanedClause);
      continue;
    }
    kept.push(clause);
  }
  return kept;
}

function analyzeClauses(prompt: string, triggers: readonly DomainTrigger[]): ClauseAnalysis {
  const negated = new Set<string>();
  const topicOnly = new Set<string>();
  const quotedDomains = new Set<string>();
  const retractedDomains = new Set<string>();
  const withoutGreeting = stripLeadingGreetingClauses(prompt);
  const lowered = withoutGreeting.toLowerCase();
  const workflowRulePrompt = /\b(?:workflow|workflows|automation|automated)\b/i.test(lowered);

  const unquoted = isolateQuotedSpans(withoutGreeting, triggers, quotedDomains);

  const negSpanRe = /(?:,\s*)?(?:\band\s+)?(?:do not|don't|dont|not|never|skip|without|instead of|rather than)\s+([^.!?;,]+)/gi;
  let cleaned = unquoted;
  for (const match of unquoted.matchAll(negSpanRe)) {
    const span = match[1] ?? "";
    if (/^asking\b/i.test(span.trim())) continue;
    for (const dom of findDomainsInSpan(span, triggers)) negated.add(dom);
    if (/\bopen\b/i.test(span)) negated.add("views");
    cleaned = cleaned.replace(match[0], " ");
  }

  const segmented = segmentIntoClauses(cleaned);
  const positiveClauses = resolveRetractions(segmented, triggers, retractedDomains);

  const primarySourceDomains = new Set<string>();
  for (const clause of positiveClauses) {
    const prep = /\b(?:about|regarding|mentioning|for that|for the\b|from\b)/i.exec(clause);
    if (prep !== null && prep.index > 6) {
      const beforeDoms = findDomainsInSpan(clause.slice(0, prep.index), triggers);
      const afterDoms = findDomainsInSpan(clause.slice(prep.index), triggers);
      for (const dom of beforeDoms) primarySourceDomains.add(dom);
      if (beforeDoms.size > 0) {
        for (const dom of afterDoms) {
          if (!beforeDoms.has(dom)) topicOnly.add(dom);
        }
      } else {
        for (const dom of afterDoms) primarySourceDomains.add(dom);
      }
    } else {
      for (const dom of findDomainsInSpan(clause, triggers)) primarySourceDomains.add(dom);
    }
  }

  for (const dom of quotedDomains) {
    if (!primarySourceDomains.has(dom)) topicOnly.add(dom);
  }
  for (const dom of retractedDomains) {
    if (!primarySourceDomains.has(dom)) negated.add(dom);
  }

  applyCrossDomainExclusions(cleaned, lowered, positiveClauses, triggers, primarySourceDomains, topicOnly, negated);
  const isSingleWorkflow = workflowRulePrompt && positiveClauses.length === 1;
  if (isSingleWorkflow) {
    for (const dom of ["inbox", "device", "calendar", "clock", "notes", "slack", "telegram", "signal"]) {
      topicOnly.add(dom);
    }
  }
  for (const dom of negated) primarySourceDomains.delete(dom);

  return {
    positiveClauses: positiveClauses.length > 0 ? positiveClauses : [cleaned],
    isMultiClause: positiveClauses.length > 1,
    negatedDomains: negated,
    topicOnlyDomains: topicOnly,
    primarySourceDomains,
    workflowRulePrompt: isSingleWorkflow,
  };
}

function applyCrossDomainExclusions(
  cleaned: string,
  lowered: string,
  positiveClauses: readonly string[],
  triggers: readonly DomainTrigger[],
  primarySourceDomains: Set<string>,
  topicOnly: Set<string>,
  negated: Set<string>,
): void {
  const whileMatch = /\bwhile\s+i\s+was\s+in\b/i.exec(cleaned);
  if (whileMatch !== null && whileMatch.index > 4) {
    const beforeDoms = findDomainsInSpan(cleaned.slice(0, whileMatch.index), triggers);
    for (const dom of findDomainsInSpan(cleaned.slice(whileMatch.index), triggers)) {
      if (!beforeDoms.has(dom)) topicOnly.add(dom);
    }
  }
  if (/\b(?:text|sms)\b.*\b(?:his|her|their|the)\s+email\s+address\b/i.test(lowered)) {
    topicOnly.add("inbox");
    topicOnly.add("contacts");
    primarySourceDomains.add("device");
  }
  if (/\b(?:on|in)\s+slack\b/i.test(lowered) && /\b(?:post|send|ping)\b/i.test(lowered) && positiveClauses.length === 1) {
    topicOnly.add("drive");
  }
  if (/\b(?:google\s+drive|in\s+drive)\b/i.test(positiveClauses[0] ?? "") && positiveClauses.length === 1) {
    topicOnly.add("notes");
    if (!/\blocal\b/i.test(positiveClauses[0] ?? "")) topicOnly.add("device");
  }
  if (/\b(?:telegram|slack|signal)\b/i.test(lowered) && /\b(?:channel|group|chat)\b/i.test(lowered) && !/\bwallet\b/i.test(lowered)) {
    topicOnly.add("wallet");
  }
  if (
    positiveClauses.length === 1 &&
    /\b(?:local\s+(?:storage|files?|documents?|downloaded)|downloads\s+folder|on\s+the\s+phone|on\s+this\s+phone)\b/i.test(cleaned) &&
    !/\b(?:google\s+drive|google\s+doc|google\s+sheet|google\s+slides|in\s+drive|my\s+drive|dropbox|onedrive|icloud)\b/i.test(cleaned)
  ) {
    negated.add("drive");
    negated.add("dropbox");
    negated.add("onedrive");
    negated.add("icloud_photos");
  }
  const activeMessaging = [...primarySourceDomains].filter((dom) => MESSAGING_DOMAINS.has(dom) && !negated.has(dom) && !topicOnly.has(dom));
  if (activeMessaging.length > 0) {
    for (const dom of MESSAGING_DOMAINS) {
      if (!activeMessaging.includes(dom)) negated.add(dom);
    }
  } else if (
    (primarySourceDomains.has("device") && /\b(?:sms|text\s+messages?|(?:draft|shoot)\s+(?:a\s+)?(?:quick\s+)?text|text\s+(?:him|her|them|me|[A-Z][a-z]+))\b/.test(cleaned)) ||
    expandMultilingualTerms(cleaned).has("sms")
  ) {
    const explicitDoms = findDomainsInSpan(cleaned, triggers);
    for (const dom of MESSAGING_DOMAINS) {
      if (!explicitDoms.has(dom) || topicOnly.has(dom)) negated.add(dom);
    }
  }
}

function isPureNavigation(prompt: string, view: string): boolean {
  const core = stripLeadingFillers(prompt).toLowerCase();
  if (/^(?:open|switch(?:\s+over)?\s+to|launch|go\s+to|take\s+me\s+to)\s+(?:the\s+|my\s+)?(?:phone|messages|contacts|inbox|camera|photos(?:\s+library)?|gallery|files|notes|calendar|clock|wallet|maps|settings|browser|workflows|slack|telegram|signal|reminders|assistant|(?:google\s+account|bluetooth|wifi|wi-fi|sound|display|privacy)\s+settings)(?:\s+app)?(?:\s+so\s+i\s+can\b.*)?[.!?]?$/i.test(core)) {
    return true;
  }
  if (/\bcheck\s+(?:if\s+there\s+is\s+a\s+|for\s+)?(?:system|app)\s+updates?\b/i.test(core)) return true;
  return /^go\s+back\s+to\s+the\s+previous\s+screen\b/i.test(core) && view !== "browser";
}

function groundSelectedObject(
  kind: string,
  objId: string,
  layer: string,
  lowered: string,
  hasScreenshot: boolean,
  addBoost: (name: string, val: number) => void,
  suppressDomains: Set<string>,
  suppressTools: Set<string>,
): boolean {
  const isLocalFile = (kind === "file" && (objId.startsWith("local") || layer.startsWith("files-"))) || kind === "local_file";
  if (kind === "email" || kind === "email_thread") {
    if (/\b(?:reply|respond|answer)\b/i.test(lowered)) {
      addBoost("INBOX_COMPOSE_EMAIL", 22);
      addBoost("PROPOSE_DEVICE_ACTION", 17);
    } else addBoost("INBOX_READ", 20);
    for (const dom of MESSAGING_DOMAINS) suppressDomains.add(dom);
    return true;
  }
  if (kind.startsWith("slack_")) {
    addBoost(/\b(?:reply|send|post)\b/i.test(lowered) ? "SLACK_SEND_MESSAGE" : "SLACK_READ_MESSAGES", 22);
    suppressDomains.add("inbox");
    suppressDomains.add("telegram");
    suppressDomains.add("signal");
    return true;
  }
  if (kind.startsWith("telegram_")) {
    addBoost(/\b(?:reply|send)\b/i.test(lowered) ? "TELEGRAM_SEND_MESSAGE" : "TELEGRAM_READ_MESSAGES", 22);
    suppressDomains.add("inbox");
    suppressDomains.add("slack");
    suppressDomains.add("signal");
    return true;
  }
  if (kind.startsWith("signal_")) {
    if (/\b(?:delete|remove)\b/i.test(lowered)) addBoost("SIGNAL_DELETE_MESSAGE", 24);
    else if (/\b(?:edit|change)\b/i.test(lowered)) addBoost("SIGNAL_EDIT_MESSAGE", 24);
    else if (/\b(?:mute|archive|unmute)\b/i.test(lowered)) addBoost("SIGNAL_MANAGE_CHAT", 24);
    else if (/\bverify\b.*\bsafety\b/i.test(lowered)) addBoost("SIGNAL_VERIFY_SAFETY_NUMBER", 24);
    else if (/\breply\b/i.test(lowered)) {
      addBoost("SIGNAL_REPLY_MESSAGE", 22);
      addBoost("SIGNAL_SEND_MESSAGE", 19);
    } else addBoost(/\bsend\b/i.test(lowered) ? "SIGNAL_SEND_MESSAGE" : "SIGNAL_READ_MESSAGES", 22);
    for (const dom of ["inbox", "slack", "telegram", "device", "notes", "drive", "clock"]) suppressDomains.add(dom);
    return true;
  }
  if (["sms_thread", "sms_message", "photo", "camera", "call", "option"].includes(kind) || isLocalFile) {
    addBoost("PROPOSE_DEVICE_ACTION", 24);
    suppressDomains.add("drive");
    suppressDomains.add("views");
    suppressDomains.add("inbox");
    for (const dom of MESSAGING_DOMAINS) suppressDomains.add(dom);
    return true;
  }
  if (kind === "drive_file" || (kind === "file" && !isLocalFile)) {
    groundDriveFile(lowered, addBoost);
    for (const dom of ["notes", "contacts", "slack", "assistant", "device"]) suppressDomains.add(dom);
    return true;
  }
  return groundOtherSelectedObject(kind, lowered, hasScreenshot, addBoost, suppressDomains, suppressTools);
}

function groundDriveFile(lowered: string, addBoost: (name: string, val: number) => void): void {
  if (/\b(?:restore|recover|untrash)\b/i.test(lowered)) addBoost("DRIVE_RESTORE_FILE", 24);
  else if (/\b(?:delete|trash)\b/i.test(lowered)) addBoost("DRIVE_TRASH_FILE", 24);
  else if (/\bshare\b/i.test(lowered)) addBoost("DRIVE_SHARE_FILE", 24);
  else if (/\b(?:rename|edit the title|change the title)\b/i.test(lowered)) addBoost("DRIVE_RENAME_FILE", 24);
  else if (/\bmove\b/i.test(lowered)) addBoost("DRIVE_MOVE_FILE", 24);
  else if (/\bcomment\b/i.test(lowered)) addBoost("DRIVE_ADD_COMMENT", 24);
  else if (/\b(?:star|favorite)\b/i.test(lowered)) addBoost("DRIVE_STAR_FILE", 24);
  else if (/\b(?:who has access|access|permissions?)\b/i.test(lowered)) addBoost("DRIVE_LIST_PERMISSIONS", 24);
  else if (/\b(?:copy|duplicate)\b/i.test(lowered)) addBoost("DRIVE_COPY_FILE", 24);
  else if (/\b(?:slide|presentation)\b/i.test(lowered)) addBoost("DRIVE_EDIT_SLIDE", 24);
  else if (/\b(?:sheet|row|cell|spreadsheet)\b/i.test(lowered)) addBoost("DRIVE_EDIT_SHEET", 24);
  else if (/\b(?:update|edit)\b/i.test(lowered)) addBoost("DRIVE_EDIT_DOC", 24);
  else addBoost("DRIVE_READ_FILE", 22);
}

function groundOtherSelectedObject(
  kind: string,
  lowered: string,
  hasScreenshot: boolean,
  addBoost: (name: string, val: number) => void,
  suppressDomains: Set<string>,
  suppressTools: Set<string>,
): boolean {
  if (kind === "note") {
    if (/\b(?:delete|remove)\b/i.test(lowered)) {
      addBoost("NOTES_DELETE", 24);
      addBoost("PROPOSE_DEVICE_ACTION", 19);
    } else if (/\bmove\b/i.test(lowered)) addBoost("NOTES_MOVE", 24);
    else if (/\b(?:update|edit|append|add|title)\b/i.test(lowered)) addBoost("NOTES_UPDATE", 24);
    else if (/\b(?:restore|recover)\b/i.test(lowered)) addBoost("NOTES_RESTORE", 24);
    else addBoost("NOTES_GET", 22);
    suppressDomains.add("drive");
    suppressDomains.add("signal");
    return true;
  }
  if (kind === "place_list") {
    addBoost("MAPS_SELECT", 24);
    return true;
  }
  if (kind === "place") {
    if (/\b(?:remove|clear|delete)\b/i.test(lowered)) addBoost("MAPS_SAVED_REMOVE", 24);
    else if (/\b(?:save|bookmark)\b/i.test(lowered)) addBoost("MAPS_SAVE", 24);
    else if (/\bshare\b/i.test(lowered)) {
      addBoost("MAPS_SHARE", 24);
      addBoost("PROPOSE_DEVICE_ACTION", 19);
    } else if (/\b(?:open right now|hours)\b/i.test(lowered)) {
      addBoost("MAPS_PLACE", 22);
      addBoost("REPLY", 19);
    } else if (/\b(?:navigate|directions|route)\b/i.test(lowered)) {
      addBoost("MAPS_NAVIGATION_START", 20);
      addBoost("MAPS_ROUTE", 20);
    } else addBoost("MAPS_PLACE", 20);
    suppressDomains.add("drive");
    suppressDomains.add("notes");
    suppressDomains.add("clock");
    return true;
  }
  if (kind === "nav") {
    if (/\b(?:stop|end|cancel)\b/i.test(lowered)) addBoost("MAPS_NAVIGATION_STOP", 24);
    else if (/\b(?:reroute|traffic|detour|avoid)\b/i.test(lowered)) addBoost("MAPS_NAVIGATION_REROUTE", 24);
    return true;
  }
  if (kind === "page") {
    if (/\b(?:reload|refresh)\b/i.test(lowered)) addBoost("BROWSER_RELOAD", 24);
    else if (/\b(?:go back|previous)\b/i.test(lowered)) {
      addBoost("BROWSER_BACK", 22);
      addBoost("VIEWS", 20);
    } else if (/\bforward\b/i.test(lowered)) addBoost("BROWSER_FORWARD", 24);
    else {
      addBoost("BROWSER", 20);
      if (hasScreenshot) addBoost("REPLY", 20);
    }
    return true;
  }
  if (kind === "alarm") {
    addBoost("CLOCK_ALARM", 24);
    suppressTools.add("CLOCK_TIMER");
    return true;
  }
  if (kind === "timer") {
    addBoost("CLOCK_TIMER", 24);
    suppressTools.add("CLOCK_ALARM");
    return true;
  }
  if (kind === "stopwatch") {
    addBoost("CLOCK_STOPWATCH", 24);
    suppressTools.add("CLOCK_TIMER");
    return true;
  }
  if (kind === "reminder") {
    addBoost("REMINDERS_MANAGE", 24);
    suppressDomains.add("notes");
    suppressDomains.add("drive");
    suppressTools.add("OWNER_TODOS");
    return true;
  }
  if (kind === "event") {
    addBoost("CALENDAR", 22);
    addBoost("PROPOSE_DEVICE_ACTION", 20);
    suppressDomains.add("notes");
    suppressDomains.add("drive");
    suppressDomains.add("clock");
    return true;
  }
  if (kind === "folder") {
    addBoost(/\b(?:back|previous)\b/i.test(lowered) ? "VIEWS" : "PROPOSE_DEVICE_ACTION", 24);
    return true;
  }
  return false;
}

function groundScreenState(
  prompt: string,
  screenState: FastRetrieverScreenState | undefined,
  analysis: ClauseAnalysis,
): ScreenGrounding {
  const boostTools = new Map<string, number>();
  const suppressDomains = new Set<string>();
  const suppressTools = new Set<string>();
  const lowered = stripLeadingFillers(prompt).toLowerCase();
  const view = (screenState?.view ?? "home").toLowerCase();
  const layer = (screenState?.layer ?? "").toLowerCase();
  const selectedKind = screenState?.selectedObjectKind?.toLowerCase();
  const selectedId = screenState?.selectedObjectId ?? "";
  const draftApp = screenState?.activeDraftApp?.toLowerCase();
  const addBoost = (name: string, val: number) => boostTools.set(name, (boostTools.get(name) ?? 0) + val);

  const hasPendingReviews = screenState?.hasPendingReviews === true;
  const isReviewLayer = hasPendingReviews || layer.includes("review") || (selectedKind?.startsWith("review") ?? false);
  const rawTrimmed = prompt.trim().toLowerCase().replace(/[.!?]+$/g, "").trim();
  const isStandaloneReviewDecision =
    /^(?:yes|yeah|yep|yup|sure|ok|okay|no|nope|never\s*mind|no\s+thanks|approve|confirm|decline|reject|cancel|go\s+ahead|do\s+it|send\s+it|open\s+it|save\s+it|post\s+it|scrap\s+it|skip\s+it|dismiss\s+it|don'?t\s+(?:send|do|open|save|post)(?:\s+(?:it|that))?)$/.test(rawTrimmed) ||
    /^(?:(?:yes|yeah|yep|yup|sure|ok|okay|no|nope|actually|please)[,\s]+)*(?:approve|confirm|decline|reject|cancel|send|open|save|post|go\s+ahead(?:\s+and\s+(?:send|open|save|post|do))?|do|scrap|skip|dismiss|don'?t\s+(?:send|do|open|save|post))(?:\s+(?:it|that|this|the\s+(?:pending\s+)?(?:text|sms|message|email|draft|call|event|card|review|request|proposal|summary|slack|telegram)(?:\s+(?:draft|message|card|review|request))?))?$/.test(rawTrimmed) ||
    /^(?:(?:pick|choose|use|select|the)\s+)?(?:first|second|third|fourth|fifth|1st|2nd|3rd|4th|5th|option\s+\d+|number\s+\d+)(?:\s+(?:one|option|number|choice))?$/.test(rawTrimmed);
  if (
    (/\b(?:approve|confirm|decline|reject|cancel)\b/i.test(lowered) && /\b(?:pending|review|card)\b/i.test(lowered)) ||
    (isReviewLayer && isStandaloneReviewDecision && !analysis.isMultiClause)
  ) {
    return { forceTools: ["DECIDE_PENDING_REVIEW"], boostTools, suppressDomains, suppressTools, isDeicticGrounded: true };
  }

  if (isPureNavigation(prompt, view) && !analysis.negatedDomains.has("views")) {
    const tools = /\b(?:bluetooth|wifi|wi-fi|sound|display)\s+settings\b/i.test(lowered)
      ? ["VIEWS", "PROPOSE_DEVICE_ACTION"]
      : ["VIEWS"];
    return { forceTools: tools, boostTools, suppressDomains, suppressTools, isDeicticGrounded: true };
  }

  const isUiControl =
    /^(?:press|tap|click|discard)\b/i.test(lowered) ||
    (/^hit\b(?!\s+up\b)/i.test(lowered) && (view !== "home" || (screenState?.controls?.length ?? 0) > 0)) ||
    /^fill\s+.+\s+with\b/i.test(lowered);
  if (isUiControl) {
    return {
      forceTools: [isReviewLayer ? "DECIDE_PENDING_REVIEW" : "PROPOSE_DEVICE_ACTION"],
      boostTools,
      suppressDomains,
      suppressTools,
      isDeicticGrounded: true,
    };
  }

  if (/\b(?:summarize what is on my screen|what is on my screen|read the text in this photo|what price is shown on this screenshot|what does this web page say|summarize this email|summarize this browser article|summarize this page|summarize this article)\b/i.test(lowered)) {
    if (view === "photos" && screenState?.hasScreenshot === true && /\bread the text\b/i.test(lowered)) {
      return { forceTools: ["REPLY"], boostTools, suppressDomains, suppressTools, isDeicticGrounded: true };
    }
    if (view === "browser") return { forceTools: ["BROWSER", "REPLY"], boostTools, suppressDomains, suppressTools, isDeicticGrounded: true };
    if (view === "inbox") return { forceTools: ["INBOX_READ", "REPLY"], boostTools, suppressDomains, suppressTools, isDeicticGrounded: true };
    if (view === "files" && (selectedKind === "drive_file" || layer.startsWith("drive-"))) {
      return { forceTools: ["DRIVE_READ_FILE", "REPLY"], boostTools, suppressDomains, suppressTools, isDeicticGrounded: true };
    }
  }

  const hasDeictic =
    /\b(?:this|that|here|it|on my screen|on screen|what is on|what price|my last|previous|second option|first option|third option|end time|the title|the doc|the sheet|this sheet|slide \d+|back|refresh|reload|reply|delete|share|save|move|rename|star|copy|restore|mute|verify|stop|turn off|turn on|lap|flip|mark|comment|access|call this person)\b/i.test(lowered);

  let isDeicticGrounded = false;
  if (draftApp !== undefined && hasDeictic) {
    isDeicticGrounded = groundActiveDraft(draftApp, lowered, addBoost, suppressDomains);
  }

  const foreignSwitch =
    analysis.primarySourceDomains.size > 0 &&
    !analysis.primarySourceDomains.has(view) &&
    !(view === "files" && (analysis.primarySourceDomains.has("drive") || analysis.primarySourceDomains.has("device"))) &&
    view !== "home" &&
    !hasDeictic;

  if (selectedKind !== undefined && !foreignSwitch && (hasDeictic || view !== "home")) {
    isDeicticGrounded = groundSelectedObject(
      selectedKind,
      selectedId,
      layer,
      lowered,
      screenState?.hasScreenshot === true,
      addBoost,
      suppressDomains,
      suppressTools,
    ) || isDeicticGrounded;
  }

  if (!isDeicticGrounded && view === "browser") {
    if (/\b(?:reload|refresh)\b/i.test(lowered)) {
      addBoost("BROWSER_RELOAD", 22);
      isDeicticGrounded = true;
    } else if (/\b(?:go back|previous web page|previous page)\b/i.test(lowered)) {
      addBoost("BROWSER_BACK", 22);
      isDeicticGrounded = true;
    } else if (/\bforward\b/i.test(lowered)) {
      addBoost("BROWSER_FORWARD", 22);
      isDeicticGrounded = true;
    }
  }

  const mentionsMessagesFilter =
    (/\b(?:unread\s+filter|filter\s+(?:my\s+)?(?:messages|conversations|texts|sms)\s+(?:to|by)\s+(?:unread|all)|(?:turn|put|switch|set)\s+(?:the\s+|back\s+on\s+(?:the\s+)?)?unread\s+filter|(?:turn|switch)\s+off\s+(?:the\s+)?unread\s+filter|(?:clear|remove|disable|enable)\s+(?:the\s+)?unread\s+filter)\b/i.test(lowered)
      && (view === "messages" || /\b(?:messages?|conversations?|texts?|sms)\b/i.test(lowered)))
    || /\b(?:show|view|switch\s+(?:back\s+)?to)\s+all\s+(?:messages|conversations)\b/i.test(lowered);
  if (!isDeicticGrounded && mentionsMessagesFilter && !analysis.negatedDomains.has("views")) {
    addBoost("VIEWS", 24);
    if (view === "messages") addBoost("PROPOSE_DEVICE_ACTION", 18);
    isDeicticGrounded = true;
  }

  return { boostTools, suppressDomains, suppressTools, isDeicticGrounded };
}

function groundActiveDraft(
  draftApp: string,
  lowered: string,
  addBoost: (name: string, val: number) => void,
  suppressDomains: Set<string>,
): boolean {
  const editingField = /\b(?:edit|change|update|set)\b.*\b(?:title|subject|body|recipient|field|end time|start time)\b/i.test(lowered);
  if (draftApp === "inbox") {
    addBoost(editingField ? "PROPOSE_DEVICE_ACTION" : "INBOX_COMPOSE_EMAIL", 22);
    suppressDomains.add("notes");
    suppressDomains.add("drive");
    return true;
  }
  if (draftApp === "notes") {
    addBoost("NOTES_UPDATE", 22);
    if (editingField) addBoost("PROPOSE_DEVICE_ACTION", 18);
    suppressDomains.add("drive");
    suppressDomains.add("inbox");
    return true;
  }
  if (draftApp === "messages" || draftApp === "contacts") {
    addBoost("PROPOSE_DEVICE_ACTION", 22);
    return true;
  }
  if (draftApp === "calendar") {
    addBoost("CALENDAR", 20);
    addBoost("PROPOSE_DEVICE_ACTION", 18);
    return true;
  }
  if (draftApp === "slack") {
    addBoost("SLACK_SEND_MESSAGE", 22);
    return true;
  }
  if (draftApp === "telegram") {
    addBoost("TELEGRAM_SEND_MESSAGE", 22);
    return true;
  }
  if (draftApp === "signal") {
    addBoost("SIGNAL_SEND_MESSAGE", 22);
    return true;
  }
  return false;
}

function computeClauseDomainPriors(clause: string, index: IndexedCatalog): Map<string, number> {
  const lowered = clause.toLowerCase();
  const priors = new Map<string, number>();
  const add = (dom: string, val: number) => priors.set(dom, (priors.get(dom) ?? 0) + val);

  const hasExplicitGoogleDrive = /\b(?:google\s+drive|google\s+doc|google\s+sheet|google\s+slides|in\s+drive|my\s+drive|drive\s+(?:files?|trash|storage|access|doc))\b/i.test(lowered);
  const isRfSignal = RF_SIGNAL_HOMONYM_RE.test(lowered) && !EXPLICIT_SIGNAL_APP_RE.test(lowered);

  for (const [domain, bucket] of index.domains) {
    if (["core", "other", "device", "views", "assistant", "control", "review"].includes(domain)) continue;
    if (domain === "signal" && isRfSignal) continue;
    if (scoreCoreDomainPrior(domain, lowered, hasExplicitGoogleDrive, add)) continue;
    const regexes = index.triggersByDomain.get(domain);
    if (regexes !== undefined && regexes.some((re) => re.test(lowered))) {
      add(domain, bucket.isDistractor ? 9.5 : 8.5);
    }
  }

  const devicePattern = /\b(?:ring|call|dial|missed calls?|who called|voicemail|sms|text messages?|(?:draft|shoot)\s+(?:a\s+)?(?:quick\s+)?text|text\s+(?:him|her|them|me|[A-Z][a-z]+|(?:\+\d{2,}|\(\d{3}\)\s*\d{3}|\d{3}[-.]\d{3,4}|\d{3}\s\d{3}\s\d{4}|\d{5,})|__ELIZA_CONTACT_[A-Za-z0-9_]+)|snap a|take a (?:photo|picture|selfie)|capture a picture|selfie|back lens|front camera|front lens|newest pics|gallery|screenshots?|favorites album|latest picture|pictures i took|downloads|local storage|local files|local documents|local downloaded|volume|ringer|mute\s+(?:my\s+)?(?:phone|ringer|volume|sound)|brightness|dark theme|dark mode|light theme|light mode|text size|font size|voice note|bluetooth)\b/i;
  const isRingHomonymOnly = RING_HOMONYM_RE.test(lowered) && !/\b(?:call|dial|voicemail|sms|text|camera|photo|gallery|volume|ringer|mute|brightness|theme|font|downloads|local|bluetooth)\b/i.test(lowered);
  if (devicePattern.test(clause) && !isRingHomonymOnly && !/\b(?:whatsapp|zoom|facetime|icloud|dropbox|onedrive)\b/i.test(lowered) && !(hasExplicitGoogleDrive && !/\blocal\b/i.test(lowered))) {
    add("device", 9.0);
  }

  if (/\b(?:workflow|workflows|automation|automated)\b/i.test(lowered)) add("assistant", 8.5);
  if (/\b(?:morning brief|daily brief|briefing|rundown on my day|summary of my day)\b/i.test(lowered) && !/\bworkflow\b/i.test(lowered)) add("assistant", 8.5);
  if (/\b(?:active goals|my goals|personal goals|daily routines|my routines|morning habits|my todos|personal todos|todo list|add a todo)\b/i.test(lowered)) add("assistant", 8.0);

  const mlTerms = expandMultilingualTerms(clause);
  if (mlTerms.size > 0) {
    if ((mlTerms.has("alarm") || mlTerms.has("timer") || mlTerms.has("stopwatch")) && !priors.has("clock")) add("clock", 8.0);
    if ((mlTerms.has("reminder") || mlTerms.has("remind")) && !priors.has("reminders")) add("reminders", 8.5);
    if (mlTerms.has("calendar") && !priors.has("calendar")) add("calendar", 7.5);
    if ((mlTerms.has("map") || mlTerms.has("route") || mlTerms.has("navigation") || mlTerms.has("navigate")) && !priors.has("maps")) add("maps", 8.0);
    if (mlTerms.has("sms") && !priors.has("device") && !/\b(?:whatsapp|slack|telegram|signal|discord|imessage)\b/i.test(lowered)) add("device", 9.0);
    if (mlTerms.has("note") && !priors.has("notes") && !hasExplicitGoogleDrive && !/\b(?:notion|obsidian)\b/i.test(lowered)) add("notes", 8.0);
  }

  return priors;
}

function scoreCoreDomainPrior(
  domain: string,
  lowered: string,
  hasExplicitGoogleDrive: boolean,
  add: (dom: string, val: number) => void,
): boolean {
  if (domain === "drive") {
    if (hasExplicitGoogleDrive) add("drive", 9.5);
    else if (/\b(?:spreadsheet|sheet|slides?|deck|proposal doc)\b/i.test(lowered) && !/\b(?:dropbox|onedrive|local)\b/i.test(lowered) && !/\b(?:post|send)\b.*\bon\s+slack\b/i.test(lowered)) {
      add("drive", 6.0);
    }
    return true;
  }
  if (domain === "maps") {
    if (/\b(?:maps|turn[\s-]by[\s-]turn|navigation|navigate|reroute|saved places|bookmarked spots|offline map|directions|route to|how long.*(?:drive|get to)|how far|near me|nearby|close by|closest|where am i|current location)\b/i.test(lowered)) {
      add("maps", 8.0);
    }
    return true;
  }
  if (domain === "weather") {
    if (/\b(?:weather|will it rain|rain in|pour in|drizzle|storm|umbrella|jacket outside|chilly|freezing|humid|temperature|snow|sunny)\b/i.test(lowered) && !/\bthermostat\b/i.test(lowered)) {
      add("weather", 8.0);
    } else if (/\bforecast\b/i.test(lowered) && !/\b(?:sheet|doc|deck|file|spreadsheet|budget|q[1-4])\b/i.test(lowered)) {
      add("weather", 7.0);
    }
    return true;
  }
  if (domain === "notes") {
    if (
      /\b(?:alpha notes?|local notes?|my notes\b|jot down|scribble down|save(?: it)? to notes|save a note|create a note|my note\b|this note\b|my\s+[a-z]+\s+notes?|\b[a-z]+\s+note\b|flight notes|meeting notes|travel notes)\b/i.test(lowered) &&
      !/\b(?:notion|obsidian|telegram note|release notes|doc notes|notes in (?:google )?drive|reschedule note|voice note)\b/i.test(lowered)
    ) {
      add("notes", 8.0);
    }
    return true;
  }
  if (domain === "calendar") {
    if (
      (/\b(?:calendar|meeting|meetings|standup|appointment|schedule|availability)\b/i.test(lowered) ||
        /(?:\b(?:am\s+i|are\s+we|when\s+am\s+i|if\s+i(?:'m|\s+am)|see\s+if\s+i(?:'m|\s+am)|check\s+if\s+i(?:'m|\s+am))\s+(?:free|busy)\b|\bfree\s+at\s+\d)/i.test(lowered)) &&
      !/\bzoom\b/i.test(lowered)
    ) {
      add("calendar", 7.5);
    }
    return true;
  }
  if (domain === "clock") {
    if (/\b(?:alarm|alarms|wake me|get me up|timers?|countdown|stopwatch|lap|world clocks?|time (?:is it|it is) in|time in\s+[a-z]+)\b/i.test(lowered) || (/\bsnooze\b/i.test(lowered) && !/\breminder\b/i.test(lowered))) {
      add("clock", 8.0);
    }
    return true;
  }
  if (domain === "reminders") {
    if (/\b(?:remind me|reminder|reminders|errands list|check off)\b/i.test(lowered)) add("reminders", 8.5);
    return true;
  }
  if (domain === "inbox") {
    if (/\b(?:email|emails|gmail|inbox|mailbox)\b/i.test(lowered) && !/\bemail address\b/i.test(lowered)) add("inbox", 8.0);
    return true;
  }
  if (domain === "contacts") {
    if (/\b(?:contacts|address book|contact card|mobile number|phone number|email address|look up\s+[a-z]+(?:'s)?\s+(?:number|email))\b/i.test(lowered) && !/\b(?:closest|pharmacy|restaurant|coffee)\b/i.test(lowered)) {
      add("contacts", 8.0);
    }
    return true;
  }
  if (domain === "wallet") {
    if (/\b(?:wallet|crypto|solana|\bsol\b|\beth\b|\busdc\b|bitcoin|\bbtc\b)\b/i.test(lowered) && !/\b(?:venmo|cash app|stripe|robinhood|splitwise|telegram.*channel)\b/i.test(lowered)) {
      add("wallet", 8.5);
    }
    return true;
  }
  if (domain === "browser") {
    if (/\b(?:browser|web page|reload|refresh)\b/i.test(lowered) || /\b[a-z0-9-]+\.(?:com|org|net|io|dev|ai|gov|edu)\b/i.test(lowered)) {
      add("browser", 7.5);
    }
    return true;
  }
  if (domain === "web_search") {
    if (/\b(?:search the web|web search|search online|look up .* online)\b/i.test(lowered)) add("web_search", 8.5);
    return true;
  }
  return false;
}

function computeWithinDomainVerbScore(
  clause: string,
  tool: FastRetrieverCatalogEntry,
  mlTerms: ReadonlyMap<string, number>,
): number {
  const lowered = clause.toLowerCase();
  const name = tool.name;
  let delta = 0;

  const hasCreate =
    /\b(?:create|new|make|add|jot|scribble|write|compose|draft|start|schedule|book|save|record|copy\b.*\bto)\b/i.test(lowered) ||
    mlTerms.has("create") ||
    mlTerms.has("save") ||
    mlTerms.has("add");
  if (/_CREATE(?:_|$)/.test(name) && !hasCreate) delta -= 6.5;

  const hasDelete =
    /\b(?:delete|remove|trash|clear|cancel|erase|empty|revoke)\b/i.test(lowered) ||
    mlTerms.has("delete") ||
    mlTerms.has("remove");
  if (/_(?:DELETE|REMOVE|TRASH)(?:_|$)/.test(name) && !hasDelete) delta -= 6.5;

  const hasWrite =
    /\b(?:send|compose|write|draft|post|ping|hit up|reply|respond|forward|edit|update|append|change|react|share|upload|move|rename|star|revoke)\b/i.test(lowered) ||
    mlTerms.has("send") ||
    mlTerms.has("edit") ||
    mlTerms.has("update");
  if (!hasWrite && /_(?:SEND|COMPOSE|FORWARD|EDIT|REPLY)(?:_|$)/.test(name)) delta -= 4.5;
  if (!hasWrite && /_READ(?:_|$)/.test(name)) delta += 2.0;

  const hasSearch =
    /\b(?:search|find|look for)\b/i.test(lowered) ||
    mlTerms.has("search") ||
    mlTerms.has("find");
  if (/_SEARCH(?:_|$)/.test(name) && !hasSearch && /\b(?:check|read|what did|latest|newest|recent|unread|any|did\s+\w+\s+reply)\b/i.test(lowered)) delta -= 3.5;
  if (/_READ(?:_|$)/.test(name) && !hasSearch && /\b(?:check|read|what did|latest|newest|recent|unread|any|translate|did\s+\w+\s+reply)\b/i.test(lowered)) delta += 2.5;
  if (/_SAVE$/.test(name) && !/\b(?:save|bookmark this)\b/i.test(lowered) && !mlTerms.has("save")) delta -= 6.0;

  return delta + computeDomainSpecificVerbBonus(lowered, tool.domain, name, mlTerms);
}

function computeDomainSpecificVerbBonus(
  lowered: string,
  domain: string,
  name: string,
  mlTerms: ReadonlyMap<string, number>,
): number {
  if (domain === "drive") {
    if (name === "DRIVE_EMPTY_TRASH" && /\bempty\b.*\btrash\b|\bpermanently delete everything\b.*\btrash\b/i.test(lowered)) return 7;
    if (name === "DRIVE_DELETE_PERMANENTLY" && /\bpermanently delete\b/i.test(lowered) && !/\btrash\b/i.test(lowered)) return 7;
    if (name === "DRIVE_TRASH_FILE" && /\b(?:trash|delete)\b/i.test(lowered) && !/\bpermanently\b|\bempty\b/i.test(lowered)) return 7;
    if (name === "DRIVE_RENAME_FILE" && /\brename\b/i.test(lowered)) return 7;
    if (name === "DRIVE_STAR_FILE" && /\bstar\b/i.test(lowered)) return 7;
    if (name === "DRIVE_SHARE_FILE" && /\bshare\b/i.test(lowered)) return 7;
    if (name === "DRIVE_REVOKE_PERMISSION" && /\brevoke\b/i.test(lowered)) return 7;
    if (name === "DRIVE_LIST_ACCESS_PROPOSALS" && /\baccess\s+(?:requests?|proposals?)\b/i.test(lowered)) return 7;
    if (name === "DRIVE_LIST_COMMENTS" && /\bcomments?\b/i.test(lowered) && /\blist\b/i.test(lowered)) return 7;
    if (name === "DRIVE_STORAGE_QUOTA" && /\b(?:storage|quota|space)\b/i.test(lowered)) return 7;
    if (name === "DRIVE_UPLOAD_FILE" && /\bupload\b/i.test(lowered)) return 7;
    if (name === "DRIVE_CREATE_SLIDE" && /\b(?:create|new)\b.*\b(?:slides?|presentation|deck)\b/i.test(lowered)) return 7;
    if (name === "DRIVE_CREATE_SHEET" && /\b(?:create|new)\b.*\b(?:sheet|spreadsheet)\b/i.test(lowered)) return 7;
    if (name === "DRIVE_CREATE_DOC" && /\b(?:create|new)\b.*\bdoc\b/i.test(lowered)) return 7;
    if (name === "DRIVE_CREATE_FOLDER" && /\b(?:create|new)\b.*\bfolder\b/i.test(lowered)) return 7;
    if (name === "DRIVE_MOVE_FILE" && /\bmove\b/i.test(lowered)) return 7;
    if (name === "DRIVE_READ_FILE" && /\bread\b/i.test(lowered)) return 6;
    if (name === "DRIVE_SEARCH_FILES" && /\b(?:search|find)\b/i.test(lowered)) return 8;
    return 0;
  }
  if (domain === "maps") {
    if (name === "MAPS_NAVIGATION_START" && (/\b(?:start|turn[\s-]by[\s-]turn|navigate)\b/i.test(lowered) || mlTerms.has("navigate") || mlTerms.has("navigation") || mlTerms.has("start")) && !/\bstop\b/i.test(lowered) && !mlTerms.has("stop")) return 6;
    if (name === "MAPS_NAVIGATION_STOP" && (/\b(?:stop|end)\b.*\bnavigation\b/i.test(lowered) || (mlTerms.has("stop") && (mlTerms.has("navigation") || mlTerms.has("navigate"))))) return 7;
    if (name === "MAPS_ROUTE" && (/\b(?:how long|how far|route|directions|eta)\b/i.test(lowered) || mlTerms.has("route") || mlTerms.has("direction")) && !/\bstart\b|\bturn[\s-]by[\s-]turn\b/i.test(lowered) && !mlTerms.has("start") && !mlTerms.has("navigation")) return 6;
    if (name === "MAPS_COVERAGE" && /\b(?:offline|coverage)\b/i.test(lowered)) return 7;
    if (name === "MAPS_SAVED" && /\b(?:show|list)\b.*\b(?:saved|bookmarked|bookmarks)\b/i.test(lowered) && !/\b(?:clear|remove)\b/i.test(lowered)) return 7;
    if (name === "MAPS_SAVE" && /\bsave\b/i.test(lowered) && !/\b(?:show|list|clear|remove)\b/i.test(lowered)) return 7;
    if (name === "MAPS_SAVED_REMOVE" && /\b(?:clear|remove)\b.*\bsaved\b/i.test(lowered)) return 7;
    if (name === "MAPS_SHARE" && /\bshare\b/i.test(lowered)) return 7;
    if (name === "MAPS_WHERE_AM_I" && (/\bwhere am i\b/i.test(lowered) || mlTerms.has("where"))) return 7;
    if (name === "MAPS_PLACE" && (/\b(?:find|nearby|near me|close by|closest|good)\b/i.test(lowered) || mlTerms.has("nearby")) && !/\b(?:saved|bookmarked)\b/i.test(lowered)) return 6;
    return 0;
  }
  if (domain === "signal") {
    if (name === "SIGNAL_STATUS" && /\b(?:connected|status|health)\b/i.test(lowered)) return 7;
    if (name === "SIGNAL_LIST_DEVICES" && /\bdevices?\b/i.test(lowered)) return 7;
    if (name === "SIGNAL_REACT_MESSAGE" && /\breact\b/i.test(lowered)) return 7;
    if (name === "SIGNAL_FORWARD_MESSAGE" && /\bforward\b/i.test(lowered)) return 7;
    if (name === "SIGNAL_SUMMARIZE_THREAD" && /\bsummarize\b/i.test(lowered)) return 7;
    if (name === "SIGNAL_GET_SAFETY_NUMBER" && /\bsafety number\b/i.test(lowered) && !/\bverify\b/i.test(lowered)) return 7;
    if (name === "SIGNAL_MANAGE_GROUP" && /\bgroup\b/i.test(lowered) && /\bdelete|leave|manage\b/i.test(lowered)) return 7;
    if (name === "SIGNAL_SEARCH_MESSAGES" && /\bsearch\b/i.test(lowered)) return 6;
    if (name === "SIGNAL_SEND_MESSAGE" && /\b(?:send|hit up|ping)\b/i.test(lowered)) return 6;
    return 0;
  }
  if (domain === "telegram") {
    if (name === "TELEGRAM_READ_DAY" && /\b(?:today|happened)\b/i.test(lowered)) return 7;
    if (name === "TELEGRAM_LIST_CHATS" && /\blist\b/i.test(lowered)) return 7;
    if (name === "TELEGRAM_SEARCH_MESSAGES" && /\bsearch\b/i.test(lowered)) return 6;
    if (name === "TELEGRAM_SEND_MESSAGE" && /\b(?:send|hit up|ping)\b/i.test(lowered)) return 6;
    if (name === "TELEGRAM_READ_MESSAGES" && /\b(?:check|read|translate)\b/i.test(lowered) && !/\blist\b|\btoday\b|\bhappened\b/i.test(lowered)) return 5;
    return 0;
  }
  if (domain === "slack") {
    if (name === "SLACK_LIST_CONVERSATIONS" && /\b(?:show my slack|list)\b/i.test(lowered)) return 7;
    if (name === "SLACK_SEARCH_MESSAGES" && /\bsearch\b/i.test(lowered)) return 6;
    if (name === "SLACK_SEND_MESSAGE" && /\b(?:post|send|ping|hit up|share an update)\b/i.test(lowered) && !/\bwhat did\b/i.test(lowered)) return 6;
    if (name === "SLACK_READ_MESSAGES" && /\b(?:what did|check|read)\b/i.test(lowered)) return 5;
    return 0;
  }
  if (domain === "inbox") {
    const isReadCheck = /\b(?:did\s+\w+\s+(?:reply|respond|email|send)|anything\b.*\binbox|unread|find|search|summarize|read|check)\b/i.test(lowered);
    if (name === "INBOX_READ" && isReadCheck) return 7;
    if (name === "INBOX_COMPOSE_EMAIL" && !isReadCheck && /\b(?:write|compose|draft|send|email it to|reply)\b/i.test(lowered)) return 7;
    return 0;
  }
  if (domain === "notes") {
    if (name === "NOTES_CREATE" && (/\b(?:jot|scribble|create|save|copy key points|new)\b/i.test(lowered) || mlTerms.has("create") || mlTerms.has("save"))) return 7;
    if (name === "NOTES_UPDATE" && (/\b(?:append|update|edit|add\b.*\bto\b)\b/i.test(lowered) || mlTerms.has("edit") || mlTerms.has("update"))) return 7;
    if (name === "NOTES_DELETE" && (/\bdelete\b/i.test(lowered) || mlTerms.has("delete"))) return 7;
    if (name === "NOTES_RESTORE" && /\brestore\b/i.test(lowered)) return 7;
    if (name === "NOTES_MOVE" && /\bmove\b/i.test(lowered)) return 7;
    if (name === "NOTES_GET" && (/\bread\b/i.test(lowered) || mlTerms.has("read"))) return 6;
    return 0;
  }
  if (domain === "clock") {
    if (name === "CLOCK_ALARM" && (/\b(?:alarm|wake|get me up)\b/i.test(lowered) || mlTerms.has("alarm") || (/\bsnooze\b/i.test(lowered) && !/\breminder\b/i.test(lowered)))) return 7;
    if (name === "CLOCK_TIMER" && (/\b(?:timers?|countdown)\b/i.test(lowered) || mlTerms.has("timer"))) return 7;
    if (name === "CLOCK_STOPWATCH" && (/\b(?:stopwatch|lap)\b/i.test(lowered) || mlTerms.has("stopwatch"))) return 7;
    if (name === "CLOCK_WORLD" && /\b(?:world|time (?:is it|it is) in|time in)\b/i.test(lowered)) return 7;
    return 0;
  }
  if (domain === "assistant") {
    if (name === "WORKFLOW" && /\b(?:workflow|automation|automated)\b/i.test(lowered)) return 7;
    if (name === "BRIEF" && /\b(?:brief|briefing|rundown|summary of my day)\b/i.test(lowered) && !/\bworkflow\b/i.test(lowered)) return 7;
    if (name === "OWNER_TODOS" && /\btodos?\b/i.test(lowered)) return 7;
    if (name === "OWNER_GOALS" && /\bgoals?\b/i.test(lowered)) return 7;
    if (name === "OWNER_ROUTINES" && /\b(?:routines?|habits?)\b/i.test(lowered)) return 7;
    return 0;
  }
  return domain === "reminders" && name === "REMINDERS_MANAGE" ? 1.5 : 0;
}

function scoreBm25f(
  index: IndexedCatalog,
  text: string,
  mlTerms: ReadonlyMap<string, number> = expandMultilingualTerms(text),
): Float64Array {
  const count = index.tools.length;
  const scores = new Float64Array(count);
  const raw = tokenizeRaw(text, MAX_TOKENS_PER_CLAUSE);
  const primary: string[] = [];
  for (const word of raw) {
    if (STOPWORDS.has(word)) continue;
    if (word.length === 1 && /^[a-z]$/.test(word)) continue;
    primary.push(lemmatize(word));
  }
  if (primary.length === 0) return scores;

  const qWeights = new Map<string, number>();
  for (const tok of primary) {
    qWeights.set(tok, Math.min(1.5, (qWeights.get(tok) ?? 0) + 1.0));
  }
  for (const [term, weight] of mlTerms) {
    const boosted = weight * 0.95;
    if ((qWeights.get(term) ?? 0) < boosted) qWeights.set(term, boosted);
  }
  for (const tok of primary) {
    for (const [syn, weight] of GENERAL_SYNONYMS.get(tok) ?? []) {
      if ((qWeights.get(syn) ?? 0) < weight * 0.6) qWeights.set(syn, weight * 0.6);
    }
  }

  for (const [term, qw] of qWeights) {
    const postings = index.termPostings.get(term);
    if (postings !== undefined) {
      const idf = index.termIdf.get(term) ?? 1.0;
      for (const post of postings) {
        const idx = post.docIdx;
        const pseudoTf =
          (post.tfName > 0 ? (3.8 * post.tfName) / (index.normName[idx] ?? 1) : 0) +
          (post.tfDomain > 0 ? (2.7 * post.tfDomain) / (index.normDomain[idx] ?? 1) : 0) +
          (post.tfParams > 0 ? (2.4 * post.tfParams) / (index.normParams[idx] ?? 1) : 0) +
          (post.tfTags > 0 ? (2.1 * post.tfTags) / (index.normTags[idx] ?? 1) : 0) +
          (post.tfDesc > 0 ? (1.15 * post.tfDesc) / (index.normDesc[idx] ?? 1) : 0);
        if (pseudoTf > 0) {
          scores[idx] = (scores[idx] ?? 0) + qw * idf * ((pseudoTf * 2.25) / (pseudoTf + 1.25));
        }
      }
      continue;
    }
    if (qw >= 1.0 && term.length >= 4) {
      const ngrams = extractCharNgrams(term);
      const tokenHits = new Map<number, number>();
      for (const ng of ngrams) {
        const ngPostings = index.ngramPostings.get(ng);
        if (ngPostings === undefined) continue;
        const ngIdf = index.ngramIdf.get(ng) ?? 1.0;
        for (const post of ngPostings) {
          const prev = tokenHits.get(post.docIdx) ?? 0;
          tokenHits.set(post.docIdx, Math.min(4.2, prev + 0.42 * post.weight * ngIdf));
        }
      }
      for (const [docIdx, bonus] of tokenHits) {
        if (bonus >= 2.6) scores[docIdx] = (scores[docIdx] ?? 0) + bonus;
      }
    }
  }

  for (let k = 0; k < primary.length - 1; k += 1) {
    const bg = `${primary[k] ?? ""}_${primary[k + 1] ?? ""}`;
    const postings = index.bigramPostings.get(bg);
    if (postings === undefined) continue;
    const idf = index.bigramIdf.get(bg) ?? 1.0;
    for (const post of postings) {
      scores[post.docIdx] = (scores[post.docIdx] ?? 0) + 0.9 * post.weight * idf;
    }
  }

  return scores;
}

function hasUnregisteredExternalApp(
  clause: string,
  index: IndexedCatalog,
  domPriors: ReadonlyMap<string, number>,
): boolean {
  if (domPriors.size > 0) return false;
  for (const [appDomain, pattern] of KNOWN_EXTERNAL_APPS) {
    if (!index.domains.has(appDomain) && pattern.test(clause)) return true;
  }
  return false;
}

function computeRecentActionCorefBoosts(
  clause: string,
  index: IndexedCatalog,
  recentExecutedActions: readonly string[] | undefined,
  domPriors: ReadonlyMap<string, number>,
  isDeicticGrounded: boolean,
): Map<string, number> {
  const boosts = new Map<string, number>();
  if (recentExecutedActions === undefined || recentExecutedActions.length === 0) return boosts;
  if (isDeicticGrounded) return boosts;
  const lowered = clause.toLowerCase();
  const hasPronoun = PRONOUN_ANAPHORA_RE.test(lowered);
  const hasVerbFollowUp = /\b(?:reply|respond|snooze|cancel|dismiss|pause|resume|stop|delete|archive|forward|complete|mark\s+done|again)\b/i.test(lowered);
  if (!hasPronoun && !hasVerbFollowUp) return boosts;
  if (domPriors.size > 0 && (!hasPronoun || EXPLICIT_NOUN_DOMAIN_RE.test(lowered))) return boosts;

  const wantsReply = /\b(?:reply|respond|answer|send|tell\s+(?:him|her|them)|message\s+(?:him|her|them)|write\s+back)\b/i.test(lowered);
  const wantsEdit = /\b(?:edit|update|append|add\b[^.!?]{0,40}\bto\b|change|rename|include\b[^.!?]{0,30}\bin\b)\b/i.test(lowered);
  const wantsDelete = /\b(?:delete|remove|trash|cancel|clear)\b/i.test(lowered);
  const wantsSameOp = /\b(?:snooze|pause|resume|dismiss|stop|complete|mark\s+(?:it\s+)?done|cancel\s+it|again|repeat)\b/i.test(lowered);

  const recentList = recentExecutedActions.slice(-3).reverse();
  for (let rank = 0; rank < recentList.length; rank += 1) {
    const actionName = recentList[rank];
    if (actionName === undefined) continue;
    const idx = index.toolByName.get(actionName);
    if (idx === undefined) continue;
    const recentTool = index.tools[idx];
    if (recentTool === undefined) continue;
    const recencyWeight = rank === 0 ? 1.0 : 0.72;
    const bucket = index.domains.get(recentTool.domain);
    if (bucket === undefined) continue;

    if (wantsSameOp) {
      boosts.set(recentTool.name, Math.max(boosts.get(recentTool.name) ?? 0, 18.0 * recencyWeight));
    }
    const hasEditActionInDomain = bucket.docIndices.some((candidateIdx) => {
      const cand = index.tools[candidateIdx];
      return cand !== undefined && /_(?:UPDATE|EDIT|RENAME)(?:_|$)/.test(cand.name);
    });
    for (const candidateIdx of bucket.docIndices) {
      const cand = index.tools[candidateIdx];
      if (cand === undefined) continue;
      let val = 6.5 * recencyWeight;
      if (wantsReply && /_(?:SEND|COMPOSE|REPLY)(?:_|$)/.test(cand.name)) val = 18.0 * recencyWeight;
      else if (wantsEdit && /_(?:UPDATE|EDIT|RENAME)(?:_|$)/.test(cand.name)) val = 18.0 * recencyWeight;
      else if (wantsEdit && !hasEditActionInDomain && cand.name === recentTool.name) val = 18.0 * recencyWeight;
      else if (wantsDelete && /_(?:DELETE|TRASH|REMOVE|CANCEL)(?:_|$)/.test(cand.name)) val = 16.0 * recencyWeight;
      else if (cand.name === recentTool.name) val = Math.max(val, 9.0 * recencyWeight);
      boosts.set(cand.name, Math.max(boosts.get(cand.name) ?? 0, val));
    }
  }
  return boosts;
}

function scoreClauseCandidates(
  index: IndexedCatalog,
  clause: string,
  view: string,
  analysis: ClauseAnalysis,
  grounding: ScreenGrounding,
  domPriors: ReadonlyMap<string, number>,
  corefBoosts: ReadonlyMap<string, number>,
  combinedScores: Float64Array,
): { readonly idx: number; readonly score: number }[] {
  if (hasUnregisteredExternalApp(clause, index, domPriors) && !grounding.isDeicticGrounded && corefBoosts.size === 0) {
    return [];
  }
  const lowered = clause.toLowerCase();
  if (CONCEPTUAL_QUESTION_RE.test(lowered) && domPriors.size === 0 && !grounding.isDeicticGrounded && corefBoosts.size === 0) {
    return [];
  }
  const mlTerms = expandMultilingualTerms(clause);
  const bm = scoreBm25f(index, clause, mlTerms);
  const candidates: { idx: number; score: number }[] = [];
  const isAdjectiveBrief = ADJECTIVE_BRIEF_RE.test(clause) && !EXPLICIT_BRIEFING_REQUEST_RE.test(clause);
  const isRfSignal = RF_SIGNAL_HOMONYM_RE.test(lowered) && !EXPLICIT_SIGNAL_APP_RE.test(lowered);
  const hasPrior = domPriors.size > 0;
  const hasStrongCoref = corefBoosts.size > 0;

  let maxPriorBm = 0;
  let maxPriorVal = 0;
  if (hasPrior) {
    for (const val of domPriors.values()) {
      if (val > maxPriorVal) maxPriorVal = val;
    }
    for (let i = 0; i < index.tools.length; i += 1) {
      const tool = index.tools[i];
      if (tool !== undefined && (domPriors.get(tool.domain) ?? 0) > 0 && (bm[i] ?? 0) > maxPriorBm) {
        maxPriorBm = bm[i] ?? 0;
      }
    }
  }

  const clauseTokens = tokenizeRaw(clause, MAX_TOKENS_PER_CLAUSE)
    .filter((word) => !STOPWORDS.has(word) && word.length >= 2)
    .map(lemmatize);
  const highIdfClauseTokens = clauseTokens.filter((tok) => (index.termIdf.get(tok) ?? 0) >= 3.2);

  for (let i = 0; i < index.tools.length; i += 1) {
    const tool = index.tools[i];
    if (tool === undefined) continue;
    if (analysis.negatedDomains.has(tool.domain) || grounding.suppressDomains.has(tool.domain) || grounding.suppressTools.has(tool.name)) continue;
    if (tool.domain === "signal" && isRfSignal) continue;
    if ((analysis.workflowRulePrompt || isAdjectiveBrief) && tool.name === "BRIEF") continue;
    if (tool.viewScoped !== undefined && tool.viewScoped.length > 0 && !tool.viewScoped.includes(view)) continue;

    const rawBm = bm[i] ?? 0;
    const dp = domPriors.get(tool.domain) ?? 0;
    const gBoost = grounding.boostTools.get(tool.name) ?? 0;
    const cBoost = corefBoosts.get(tool.name) ?? 0;
    const isZeroShotOpenWorld = !BUILTIN_ALPHA_DOMAINS.has(tool.domain) && tool.isDistractor !== true;
    const nameLemmas = index.toolNameLemmas[i];
    const zeroShotNameHit = isZeroShotOpenWorld && rawBm >= 6.0 && nameLemmas !== undefined && highIdfClauseTokens.some((tok) => nameLemmas.has(tok));

    if (hasPrior && dp === 0 && gBoost === 0 && cBoost === 0) {
      if (!isZeroShotOpenWorld) continue;
      if (!zeroShotNameHit && rawBm < Math.max(5.5, maxPriorBm + 0.5)) continue;
    }

    let score = rawBm;
    if (analysis.topicOnlyDomains.has(tool.domain)) score *= 0.1;
    else if (hasStrongCoref && cBoost === 0) score += dp * 0.25;
    else score += dp;

    if (hasPrior && dp === 0 && gBoost === 0 && cBoost === 0 && isZeroShotOpenWorld && (zeroShotNameHit || rawBm >= Math.max(5.5, maxPriorBm + 0.5))) {
      score += maxPriorVal + (zeroShotNameHit ? 3.0 : 1.5);
    }

    if (tool.isDistractor === true && dp === 0) score -= 8.0;
    if (dp > 0 || gBoost > 0 || cBoost > 0 || rawBm >= 4.0) {
      score += computeWithinDomainVerbScore(clause, tool, mlTerms);
    }
    score += gBoost + cBoost;
    if (tool.name === "REPLY" && !grounding.boostTools.has("REPLY")) score -= 6.0;
    if (tool.name === "VIEWS" && !grounding.boostTools.has("VIEWS") && dp === 0) score -= 4.0;

    if (score > (combinedScores[i] ?? 0)) combinedScores[i] = score;
    if (score >= 4.0) candidates.push({ idx: i, score });
  }
  candidates.sort((a, b) => b.score - a.score || (index.tools[a.idx]?.name ?? "").localeCompare(index.tools[b.idx]?.name ?? ""));
  return candidates;
}

function sigmoid(x: number): number {
  return 1 / (1 + Math.exp(-x));
}

function executeRetrieve(
  index: IndexedCatalog,
  rawPrompt: string,
  screenState?: FastRetrieverScreenState,
): FastRetrieverResult {
  if (screenState?.sensitive === true) {
    return { tools: [], confidence: 0.99, positiveClauses: [], estimatedSchemaTokens: 0 };
  }
  const hasPendingReviews = screenState?.hasPendingReviews === true;
  const boundedPrompt = rawPrompt.slice(0, MAX_OWNER_TEXT_CHARS);
  const normalizedPrompt = normalizeTypos(boundedPrompt, index);
  if (!hasPendingReviews && isPureChatOrUnsupported(normalizedPrompt, screenState)) {
    return { tools: [], confidence: 0.96, positiveClauses: [], estimatedSchemaTokens: 0 };
  }

  const cleanPrompt = stripLeadingFillers(stripLeadingGreetingClauses(normalizedPrompt)) || normalizedPrompt;
  const analysis = analyzeClauses(cleanPrompt, index.triggers);
  const unquotedPrompt = analysis.positiveClauses.join(" ").trim() || cleanPrompt;
  const grounding = groundScreenState(hasPendingReviews ? normalizedPrompt : unquotedPrompt, screenState, analysis);

  if (grounding.forceTools !== undefined) {
    const valid = grounding.forceTools.filter((name) => index.toolByName.has(name)).slice(0, MAX_RETRIEVED_ACTIONS);
    if (hasPendingReviews && index.toolByName.has("DECIDE_PENDING_REVIEW") && !valid.includes("DECIDE_PENDING_REVIEW")) {
      valid.unshift("DECIDE_PENDING_REVIEW");
      if (valid.length > MAX_RETRIEVED_ACTIONS) valid.pop();
    }
    const tokens = valid.reduce((sum, name) => sum + (index.tools[index.toolByName.get(name) ?? -1]?.approxSchemaTokens ?? 110), 0);
    return { tools: valid, confidence: 0.97, positiveClauses: analysis.positiveClauses, estimatedSchemaTokens: tokens };
  }

  const view = (screenState?.view ?? "home").toLowerCase();
  const combinedScores = new Float64Array(index.tools.length);
  const clauseTopLists: { readonly idx: number; readonly score: number }[][] = [];

  for (const clause of analysis.positiveClauses) {
    const domPriors = computeClauseDomainPriors(clause, index);
    const corefBoosts = computeRecentActionCorefBoosts(
      clause,
      index,
      screenState?.recentExecutedActions,
      domPriors,
      grounding.isDeicticGrounded,
    );
    const candidates = scoreClauseCandidates(
      index,
      clause,
      view,
      analysis,
      grounding,
      domPriors,
      corefBoosts,
      combinedScores,
    );
    const hasNonTemporal = tokenizeRaw(clause, MAX_TOKENS_PER_CLAUSE).some((word) => {
      if (STOPWORDS.has(word) || TEMPORAL_ONLY_WORDS.has(word)) return false;
      const lemma = lemmatize(word);
      if (index.termPostings.has(lemma)) return true;
      return lemma.length >= 4 && extractCharNgrams(lemma).some((ng) => index.ngramPostings.has(ng));
    });
    const hasSignal = domPriors.size > 0 || grounding.isDeicticGrounded || corefBoosts.size > 0;
    const minScore = hasSignal ? 4.0 : (hasNonTemporal ? 6.0 : 999);
    const filtered = candidates.filter((cand) => cand.score >= minScore);
    if (filtered.length > 0) clauseTopLists.push(filtered.slice(0, 3));
  }

  const pickedSet = new Set<number>();
  const pickedList: { idx: number; score: number }[] = [];
  for (const list of clauseTopLists) {
    const topItem = list[0];
    if (topItem === undefined) continue;
    const distinct = list.find((cand) => !pickedSet.has(cand.idx) && cand.score >= Math.max(6.5, topItem.score * 0.55)) ?? topItem;
    if (!pickedSet.has(distinct.idx)) {
      pickedSet.add(distinct.idx);
      pickedList.push({ idx: distinct.idx, score: combinedScores[distinct.idx] ?? distinct.score });
    }
  }
  pickedList.sort((a, b) => b.score - a.score || (index.tools[a.idx]?.name ?? "").localeCompare(index.tools[b.idx]?.name ?? ""));

  expandCompanionsAndGrounded(index, cleanPrompt, analysis, grounding, combinedScores, pickedSet, pickedList);

  const actionBudget = clauseTopLists.length >= 3
    ? Math.min(MAX_RETRIEVED_PARAGRAPH_ACTIONS, clauseTopLists.length + 1)
    : MAX_RETRIEVED_ACTIONS;
  const bounded = pickedList.slice(0, actionBudget);
  const topScore = bounded[0]?.score ?? 0;
  let secondBest = 0;
  for (let i = 0; i < index.tools.length; i += 1) {
    if (!pickedSet.has(i) && (combinedScores[i] ?? 0) > secondBest) secondBest = combinedScores[i] ?? 0;
  }
  const confidence = bounded.length === 0
    ? 0.55
    : Math.min(0.98, Math.max(0.5, sigmoid((topScore - 7.0) * 0.22 + Math.max(0, topScore - secondBest) * 0.12)));
  const tools = bounded.flatMap((entry) => {
    const tool = index.tools[entry.idx];
    return tool === undefined ? [] : [tool.name];
  });
  if (hasPendingReviews && index.toolByName.has("DECIDE_PENDING_REVIEW") && !tools.includes("DECIDE_PENDING_REVIEW")) {
    tools.unshift("DECIDE_PENDING_REVIEW");
    if (tools.length > actionBudget) tools.pop();
  }
  const estimatedSchemaTokens = tools.reduce((sum, name) => sum + (index.tools[index.toolByName.get(name) ?? -1]?.approxSchemaTokens ?? 110), 0);

  return { tools, confidence, positiveClauses: analysis.positiveClauses, estimatedSchemaTokens };
}

function expandCompanionsAndGrounded(
  index: IndexedCatalog,
  cleanPrompt: string,
  analysis: ClauseAnalysis,
  grounding: ScreenGrounding,
  combinedScores: Float64Array,
  pickedSet: Set<number>,
  pickedList: { idx: number; score: number }[],
): void {
  const maxSingle = analysis.isMultiClause ? 4 : 2;
  const firstPicked = pickedList[0];
  if (!analysis.isMultiClause && firstPicked !== undefined && pickedList.length < maxSingle) {
    const topTool = index.tools[firstPicked.idx];
    const companions = topTool === undefined ? undefined : COMPANION_TOOLS[topTool.name];
    for (const comp of companions ?? []) {
      if (pickedList.length >= maxSingle) break;
      if (comp.when !== undefined && !comp.when.test(cleanPrompt)) continue;
      const idx = index.toolByName.get(comp.tool);
      if (idx === undefined || pickedSet.has(idx)) continue;
      const compTool = index.tools[idx];
      if (compTool === undefined) continue;
      if (analysis.negatedDomains.has(compTool.domain) || grounding.suppressDomains.has(compTool.domain) || grounding.suppressTools.has(compTool.name)) continue;
      pickedSet.add(idx);
      pickedList.push({ idx, score: firstPicked.score * 0.92 });
    }
  }

  if (grounding.isDeicticGrounded && pickedList.length < 2) {
    const entries = [...grounding.boostTools.entries()].sort((a, b) => b[1] - a[1]);
    const topBoost = entries[0]?.[1] ?? 0;
    for (const [toolName, val] of entries) {
      if (pickedList.length >= 2 || val < topBoost - 5) break;
      const idx = index.toolByName.get(toolName);
      if (idx === undefined || pickedSet.has(idx)) continue;
      pickedSet.add(idx);
      pickedList.push({ idx, score: combinedScores[idx] ?? val });
    }
  }
}

/** Create a reusable pre-indexed local BM25F+typo+clause+screen tool retriever over a catalog. */
export function createFastToolRetriever(catalog: readonly FastRetrieverCatalogEntry[]): FastToolRetriever {
  const index = buildIndexedCatalog(catalog);
  return {
    catalogSize: catalog.length,
    retrieve: (prompt, screenState) => executeRetrieve(index, prompt, screenState),
  };
}

/** Run a pre-indexed fast tool retriever on one prompt and optional trusted screen metadata. */
export function runFastToolRetriever(
  retriever: FastToolRetriever,
  prompt: string,
  screenState?: FastRetrieverScreenState,
): FastRetrieverResult {
  return retriever.retrieve(prompt, screenState);
}

function getDeviceOpIndex(): IndexedCatalog {
  if (cachedDeviceOpIndex !== undefined) return cachedDeviceOpIndex;
  const entries: FastRetrieverCatalogEntry[] = Object.entries(DEVICE_OP_DESCRIPTORS).map(([opType, desc]) => ({
    name: opType,
    domain: desc.family,
    description: desc.summary,
    tags: [...new Set([...desc.tags, desc.family, ...opType.split("_")])],
    approxSchemaTokens: 60,
  }));
  cachedDeviceOpIndex = buildIndexedCatalog(entries);
  return cachedDeviceOpIndex;
}

/** Retrieve top matching native device operation types per positive clause (adaptive cap up to 6 ops). */
export function retrieveDeviceOperations(
  prompt: string,
  allowedDeviceOps?: ReadonlySet<string>,
  limit = MAX_RETRIEVED_DEVICE_OPS,
): readonly string[] {
  const devIndex = getDeviceOpIndex();
  const normalized = normalizeTypos(prompt.slice(0, MAX_OWNER_TEXT_CHARS), devIndex);
  const analysis = analyzeClauses(stripLeadingFillers(stripLeadingGreetingClauses(normalized)) || normalized, devIndex.triggers);
  const cap = Math.max(1, Math.min(MAX_RETRIEVED_PARAGRAPH_DEVICE_OPS, limit));
  const picked: string[] = [];
  const seen = new Set<string>();

  for (const clause of analysis.positiveClauses) {
    const scores = scoreBm25f(devIndex, clause);
    const explicitSimSend = /\b(?:subscription\s*id|subscriptionid|sim\s*(?:slot|card|\d)|dual\s*sim)\b/i.test(clause);
    const ranked: { name: string; score: number }[] = [];
    for (let i = 0; i < devIndex.tools.length; i += 1) {
      const entry = devIndex.tools[i];
      let score = scores[i] ?? 0;
      if (entry === undefined || score <= 0.8) continue;
      if (allowedDeviceOps !== undefined && !allowedDeviceOps.has(entry.name)) continue;
      if (entry.name === "sms_compose" && !explicitSimSend) score += 2.5;
      if (entry.name === "sms_send" && !explicitSimSend) score -= 2.0;
      ranked.push({ name: entry.name, score });
    }
    ranked.sort((a, b) => b.score - a.score || a.name.localeCompare(b.name));
    const perClauseLimit = analysis.positiveClauses.length > 1 ? 2 : cap;
    let added = 0;
    for (const item of ranked) {
      if (picked.length >= cap || added >= perClauseLimit) break;
      if (seen.has(item.name)) continue;
      seen.add(item.name);
      picked.push(item.name);
      added += 1;
    }
  }
  return picked;
}

function inferDomainForActionName(name: string): string {
  const prefix = name.toLowerCase().split("_")[0] ?? "other";
  return ACTION_DOMAIN_PREFIXES[prefix] ?? prefix;
}

function extractSchemaSearchParts(schema: RuntimeParamSchema | undefined, depth: number, out: string[]): void {
  if (schema === undefined || depth > 4) return;
  if (typeof schema.description === "string" && schema.description.trim() !== "") out.push(schema.description);
  if (typeof schema.const === "string") out.push(schema.const);
  if (Array.isArray(schema.enum)) {
    for (const val of schema.enum) {
      if (typeof val === "string") out.push(val.replace(/_/g, " "));
    }
  }
  if (schema.properties !== undefined) {
    for (const [key, propSchema] of Object.entries(schema.properties)) {
      if (!SCHEMA_BOILERPLATE_TOKENS.has(key.toLowerCase())) out.push(key);
      extractSchemaSearchParts(propSchema, depth + 1, out);
    }
  }
  if (schema.items !== undefined) extractSchemaSearchParts(schema.items, depth + 1, out);
}

function extractRuntimeParamsSearchText(parameters: readonly RuntimeParamShape[] | undefined): string {
  if (parameters === undefined || parameters.length === 0) return "";
  const parts: string[] = [];
  for (const param of parameters) {
    if (typeof param.name === "string" && !SCHEMA_BOILERPLATE_TOKENS.has(param.name.toLowerCase())) {
      parts.push(param.name);
    }
    if (typeof param.description === "string" && param.description.trim() !== "") {
      parts.push(param.description);
    }
    extractSchemaSearchParts(param.schema, 0, parts);
  }
  return parts.join(" ");
}

function buildAppGuideKeywordsByDomain(): ReadonlyMap<string, readonly string[]> {
  const map = new Map<string, string[]>();
  for (const section of ALPHA_APP_GUIDE_SECTIONS) {
    const key = section.id.replace(/^guide\./i, "").toLowerCase();
    const existing = map.get(key) ?? [];
    existing.push(...section.keywords.slice(0, 10));
    map.set(key, existing);
  }
  return map;
}

const APP_GUIDE_KEYWORDS_BY_DOMAIN = buildAppGuideKeywordsByDomain();

function readRuntimeActions(runtime: IAgentRuntime): readonly RuntimeActionShape[] {
  const raw = (runtime as unknown as { readonly actions?: unknown }).actions;
  if (!Array.isArray(raw)) return [];
  const out: RuntimeActionShape[] = [];
  for (const item of raw) {
    if (typeof item !== "object" || item === null) continue;
    const rec = item as Record<string, unknown>;
    if (typeof rec.name !== "string" || rec.name.trim() === "") continue;
    out.push({
      name: rec.name.trim(),
      description: typeof rec.description === "string" ? rec.description : undefined,
      similes: Array.isArray(rec.similes) ? rec.similes.filter((s): s is string => typeof s === "string") : undefined,
      tags: Array.isArray(rec.tags) ? rec.tags.filter((s): s is string => typeof s === "string") : undefined,
      parameters: Array.isArray(rec.parameters) ? (rec.parameters as readonly RuntimeParamShape[]) : undefined,
    });
  }
  return out;
}

function getOrBuildRuntimeIndex(runtime: IAgentRuntime): CachedRuntimeIndex {
  const actions = readRuntimeActions(runtime);
  const fingerprint = actions.map((action) => action.name).join(",");
  const cached = runtimeIndexCache.get(runtime);
  if (cached !== undefined && cached.fingerprint === fingerprint) return cached;

  const actionMap = new Map<string, RuntimeActionShape>();
  const catalog: FastRetrieverCatalogEntry[] = [];
  for (const action of actions) {
    actionMap.set(action.name, action);
    if (INTERNAL_NON_TOOL_ACTIONS.has(action.name)) continue;
    const domain = inferDomainForActionName(action.name);
    const paramsText = extractRuntimeParamsSearchText(action.parameters);
    const guideKeywords = APP_GUIDE_KEYWORDS_BY_DOMAIN.get(domain) ?? [];
    catalog.push({
      name: action.name,
      domain,
      description: action.description ?? `Execute ${action.name.toLowerCase().replace(/_/g, " ")}.`,
      paramsText: paramsText === "" ? undefined : paramsText,
      tags: [...new Set([domain, ...action.name.toLowerCase().split("_"), ...(action.similes ?? []), ...(action.tags ?? []), ...guideKeywords])],
    });
  }
  const built: CachedRuntimeIndex = {
    fingerprint,
    retriever: createFastToolRetriever(catalog),
    actionMap,
  };
  runtimeIndexCache.set(runtime, built);
  return built;
}

function compactTypeSuffix(type: string | undefined): string {
  if (type === "integer") return ":int";
  if (type === "number") return ":num";
  if (type === "boolean") return ":bool";
  return "";
}

function formatCompactActionLine(action: RuntimeActionShape, includeConfirmed: boolean): string {
  const params = (action.parameters ?? [])
    .filter((p): p is RuntimeParamShape & { readonly name: string } => {
      if (typeof p.name !== "string" || p.name === "cue") return false;
      if (!includeConfirmed && p.name === "confirmed") return false;
      return true;
    })
    .slice(0, MAX_COMPACT_ACTION_PARAMS)
    .map((p) => {
      const req = p.required === true ? "*" : "?";
      const enumVals = p.schema?.enum;
      if (Array.isArray(enumVals) && enumVals.length > 0 && enumVals.length <= 20) {
        const joined = enumVals.filter((v): v is string => typeof v === "string").join("|");
        if (joined !== "") return `${p.name}${req}:${joined}`;
      }
      return `${p.name}${req}${compactTypeSuffix(p.schema?.type)}`;
    });
  const sentences = (action.description ?? "").trim().split(/(?<=[.!?])\s+/);
  const first = sentences[0] ?? "";
  const second = sentences[1] ?? "";
  const rawDesc = first.length < 45 && second !== "" ? `${first} ${second}` : first;
  const compactDesc = rawDesc.length > 160 ? `${rawDesc.slice(0, 157)}...` : rawDesc;
  const sig = `${action.name}(${params.join(", ")})`;
  return compactDesc === "" ? `- ${sig}` : `- ${sig}: ${compactDesc}`;
}

function buildNestedActionExample(
  nonDeviceActions: readonly string[],
  actionMap: ReadonlyMap<string, RuntimeActionShape>,
): string | undefined {
  for (const name of nonDeviceActions) {
    const action = actionMap.get(name);
    const nested = action?.parameters?.find((p) => p.name === "action" || p.name === "op");
    if (nested === undefined || nested.name === undefined) continue;
    const enumVals = (nested.schema?.enum ?? []).filter((v): v is string => typeof v === "string");
    const sampleOp = enumVals.find((v) => v !== "list") ?? enumVals[0] ?? "start";
    return `Nested param example: run_action({ action: "${name}", args: { ${nested.name}: "${sampleOp}", ... } }).`;
  }
  return undefined;
}

function formatCompactDeviceOpLine(opType: string): string {
  const desc = DEVICE_OP_DESCRIPTORS[opType];
  if (desc === undefined) return `- ${opType}() [device_op]`;
  return `- ${opType}(${desc.sig}) [device_op]: ${desc.summary}`;
}

/** Return compact schema signature strings for every known native device operation (for tests and inspection). */
export function getDeviceOpDescriptorSignatures(): Readonly<Record<string, string>> {
  const out: Record<string, string> = {};
  for (const [opType, desc] of Object.entries(DEVICE_OP_DESCRIPTORS)) {
    out[opType] = desc.sig;
  }
  return out;
}

/**
 * Build a compact `[retrieved_tools]` turn note for the current owner turn using only
 * owner-authored text, trusted structured screen metadata, and optional host-trusted
 * recent executed action names. Adapts budget cleanly from single-clause turns
 * (<=3 actions, <=2,800 chars) up to multi-action paragraphs (<=8 actions, <=4,200 chars),
 * never slicing the primary tool mid-signature.
 */
export function buildRetrievedToolsTurnNote(input: RetrievedToolsTurnInput): string | undefined {
  const ownerText = input.ownerText.trim();
  if (ownerText === "") return undefined;
  if (input.screenState?.sensitive === true) return undefined;

  const mergedScreenState: FastRetrieverScreenState | undefined =
    input.recentExecutedActions === undefined
      ? input.screenState
      : { ...input.screenState, recentExecutedActions: input.recentExecutedActions };

  const { retriever, actionMap } = getOrBuildRuntimeIndex(input.runtime);
  const retrieved = retriever.retrieve(ownerText, mergedScreenState);
  if (retrieved.tools.length === 0) return undefined;

  const clauseCount = retrieved.positiveClauses.length;
  const maxActions = clauseCount >= 3
    ? Math.min(MAX_RETRIEVED_PARAGRAPH_ACTIONS, clauseCount + 1)
    : clauseCount === 2
      ? MAX_RETRIEVED_ACTIONS
      : 3;
  const maxDeviceOps = clauseCount >= 3
    ? Math.min(MAX_RETRIEVED_PARAGRAPH_DEVICE_OPS, clauseCount + 1)
    : MAX_RETRIEVED_DEVICE_OPS;
  const maxChars = clauseCount >= 3 ? MAX_PARAGRAPH_NOTE_CHARS : MAX_NOTE_CHARS;

  const allowedActions = retrieved.tools
    .filter((name) => !INTERNAL_NON_TOOL_ACTIONS.has(name))
    .filter((name) => input.allowedActionNames === undefined || input.allowedActionNames.has(name))
    .slice(0, maxActions);

  const wantsDeviceOps =
    allowedActions.includes("PROPOSE_DEVICE_ACTION") &&
    (input.allowedActionNames === undefined || input.allowedActionNames.has("PROPOSE_DEVICE_ACTION"));

  const deviceOps = wantsDeviceOps
    ? retrieveDeviceOperations(ownerText, input.allowedDeviceOps, maxDeviceOps)
    : [];

  const nonDeviceActions = allowedActions.filter((name) => name !== "PROPOSE_DEVICE_ACTION");
  if (nonDeviceActions.length === 0 && deviceOps.length === 0) return undefined;

  const includeConfirmed = DESTRUCTIVE_BULK_RE.test(ownerText);
  const nestedExample = buildNestedActionExample(nonDeviceActions, actionMap);
  const headerInstruction = nestedExample === undefined
    ? "These tools are ALREADY discovered and available — call run_action({ action: \"<NAME>\", args: { ... } }) directly without tool_search (for [device_op], pass its exact name as action and its fields in args). Never claim a listed tool is unavailable. Ignore irrelevant candidates and answer directly; use tool_search only if another tool is needed."
    : `These tools are ALREADY discovered and available — call run_action({ action: "<NAME>", args: { ... } }) directly without tool_search (for [device_op], pass its exact name as action and its fields in args). ${nestedExample} Never claim a listed tool is unavailable. Ignore irrelevant candidates and answer directly; use tool_search only if another tool is needed.`;

  const lines: string[] = ["[retrieved_tools]", headerInstruction];

  for (const name of nonDeviceActions) {
    const action = actionMap.get(name);
    lines.push(action !== undefined ? formatCompactActionLine(action, includeConfirmed) : `- ${name}()`);
  }
  for (const op of deviceOps) {
    lines.push(formatCompactDeviceOpLine(op));
  }

  let output = lines.join("\n");
  while (output.length > maxChars && lines.length > 3) {
    lines.pop();
    output = lines.join("\n");
  }
  return output;
}
