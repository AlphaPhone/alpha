// spec/app/platform/index.md, "Story: Talk to the resident agent"
import type {
  Agent,
  Component,
  Entity,
  IDatabaseAdapter,
  Log,
  Memory,
  Metadata,
  Participant,
  Relationship,
  Room,
  Task,
  UUID,
  World,
} from "@elizaos/core";
import type {
  NotesInteractResult,
  NotesSnapshot,
  NotesTrashErase,
  NotesTrashRecordingCleanup,
  StickyColor,
  StickyNote,
  TrashedNote,
} from "@elizaos/plugin-notes-client";
import type {
  ClockAlarmRecord,
  ClockSnapshot,
  ClockSound,
  ClockTimerRecord,
  ReminderItemRecord,
  ReminderListColor,
  ReminderListIcon,
  ReminderListRecord,
  RemindersSnapshot,
  WorldCityRecord,
} from "@repo/launcher-records";
import { remembered, supersedes } from "../../gen/kit__merge.ts";
import { completeReminderOccurrence } from "../reminders/store.ts";
import { plugin as capacitorPlugin, isNativePluginAvailable } from "./capacitor.ts";

const STORAGE_PREFIX = "alpha.ios.eliza.v1.";

/** Optional native iOS SQLite key-value store Capacitor bridge (`ElizaNativeStore`). */
export interface ElizaNativeStorePlugin {
  get(options: { readonly key: string }): Promise<{ readonly value: string | null }>;
  set(options: { readonly key: string; readonly value: string }): Promise<{ readonly ok: boolean }>;
  remove(options: { readonly key: string }): Promise<{ readonly ok: boolean }>;
}

/** Result summary returned when hydrating persistent iOS stores from `ElizaNativeStore`. */
export interface NativeStoreHydrationResult {
  readonly available: boolean;
  readonly hydratedKeys: readonly string[];
  readonly migratedKeys: readonly string[];
}

/** Persistent mode selecting either the in-process `@elizaos/core` runtime or a paired remote `apps/agent`. */
export type IosAgentHostMode = "on-device" | "remote";

/** Persisted host pairing configuration for the iOS AlphaPhone agent bridge. */
export interface IosAgentHostConfig {
  readonly mode: IosAgentHostMode;
  readonly remoteUrl: string;
  readonly hasToken: boolean;
}

/** One persisted tool invocation and outcome recorded on an assistant turn for multi-turn planner replay. */
export interface IosStoredToolTraceEntry {
  readonly id: string;
  readonly name: string;
  readonly argumentsJSON: string;
  readonly resultText: string;
  readonly ok: boolean;
}

/** One persisted conversation message row returned by `/api/conversations/:id/messages`. */
export interface IosStoredMessage {
  readonly id: string;
  readonly role: "user" | "assistant";
  readonly text: string;
  readonly timestamp: number;
  readonly clientMessageId?: string;
  readonly toolTrace?: ReadonlyArray<IosStoredToolTraceEntry>;
}

/** One persisted conversation summary returned by `/api/conversations`. */
export interface IosStoredConversation {
  readonly id: string;
  readonly title: string;
  readonly roomId: UUID;
  readonly createdAt: string;
  readonly updatedAt: string;
  readonly messages: IosStoredMessage[];
}

const memoryStorageFallback = new Map<string, string>();

/** Resolve the native iOS `ElizaNativeStore` Capacitor plugin proxy when registered. */
export function resolveDefaultNativeStore(): ElizaNativeStorePlugin | undefined {
  if (!isNativePluginAvailable("ElizaNativeStore")) return undefined;
  return capacitorPlugin<ElizaNativeStorePlugin>("ElizaNativeStore");
}

function tryGetLocalStorageItem(fullKey: string): string | null {
  try {
    const raw = globalThis.localStorage?.getItem(fullKey);
    return typeof raw === "string" ? raw : null;
  } catch {
    return null;
  }
}

function trySetLocalStorageItem(fullKey: string, serialized: string): void {
  try {
    globalThis.localStorage?.setItem(fullKey, serialized);
  } catch {
    return;
  }
}

function parseJsonSafely<T>(raw: string): T | undefined {
  try {
    return JSON.parse(raw) as T;
  } catch {
    return undefined;
  }
}

function readStorageJson<T>(key: string, fallback: T, skipMemoryFallback = false): T {
  const fullKey = `${STORAGE_PREFIX}${key}`;
  const localRaw = tryGetLocalStorageItem(fullKey);
  if (localRaw !== null && localRaw !== "") {
    const parsed = parseJsonSafely<T>(localRaw);
    if (parsed !== undefined) return parsed;
  }
  if (skipMemoryFallback) return fallback;
  const memRaw = memoryStorageFallback.get(fullKey);
  if (!memRaw) return fallback;
  return parseJsonSafely<T>(memRaw) ?? fallback;
}

function writeStorageJson(key: string, value: unknown, nativeStore?: ElizaNativeStorePlugin): void {
  const fullKey = `${STORAGE_PREFIX}${key}`;
  const serialized = JSON.stringify(value);
  if (!nativeStore) {
    memoryStorageFallback.set(fullKey, serialized);
  }
  trySetLocalStorageItem(fullKey, serialized);
  const bridge = nativeStore ?? resolveDefaultNativeStore();
  if (bridge) {
    void bridge.set({ key: fullKey, value: serialized }).catch(() => undefined);
  }
}

async function hydrateStorageKey<T>(
  key: string,
  nativeStore: ElizaNativeStorePlugin | undefined,
  getFallbackPayload: () => unknown,
): Promise<{ readonly value?: T; readonly hydrated: boolean; readonly migrated: boolean }> {
  const bridge = nativeStore ?? resolveDefaultNativeStore();
  if (!bridge) return { hydrated: false, migrated: false };
  const fullKey = `${STORAGE_PREFIX}${key}`;
  const remote = await bridge.get({ key: fullKey }).catch(() => ({ value: null }));
  if (typeof remote.value === "string" && remote.value.trim() !== "") {
    const parsed = parseJsonSafely<T>(remote.value);
    if (parsed !== undefined) {
      if (!nativeStore) {
        memoryStorageFallback.set(fullKey, remote.value);
      }
      trySetLocalStorageItem(fullKey, remote.value);
      return { value: parsed, hydrated: true, migrated: false };
    }
  }
  const localRaw = tryGetLocalStorageItem(fullKey);
  if (localRaw !== null && localRaw.trim() !== "") {
    const saved = await bridge.set({ key: fullKey, value: localRaw }).catch(() => ({ ok: false }));
    return { hydrated: false, migrated: saved.ok };
  }
  const fallbackPayload = getFallbackPayload();
  if (fallbackPayload !== undefined) {
    const serialized = JSON.stringify(fallbackPayload);
    const saved = await bridge.set({ key: fullKey, value: serialized }).catch(() => ({ ok: false }));
    return { hydrated: false, migrated: saved.ok };
  }
  return { hydrated: false, migrated: false };
}

/** Generate a standards-compliant UUID string without Node dependencies. */
export function makeUuid(): UUID {
  if (typeof globalThis.crypto?.randomUUID === "function") {
    return globalThis.crypto.randomUUID();
  }
  const hex = Array.from({ length: 32 }, () => Math.floor(Math.random() * 16).toString(16)).join("");
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-4${hex.slice(13, 16)}-8${hex.slice(17, 20)}-${hex.slice(20, 32)}`;
}

/** Read the persisted iOS agent host pairing configuration. */
export function loadIosAgentHostConfig(): IosAgentHostConfig {
  const saved = readStorageJson<Partial<IosAgentHostConfig>>("hostConfig", {});
  const mode: IosAgentHostMode = saved.mode === "remote" && typeof saved.remoteUrl === "string" && saved.remoteUrl.trim() !== ""
    ? "remote"
    : "on-device";
  return {
    mode,
    remoteUrl: typeof saved.remoteUrl === "string" ? saved.remoteUrl.trim() : "",
    hasToken: saved.hasToken === true,
  };
}

/** Persist the iOS agent host pairing configuration. */
export function saveIosAgentHostConfig(config: IosAgentHostConfig): IosAgentHostConfig {
  const normalized: IosAgentHostConfig = {
    mode: config.mode === "remote" && config.remoteUrl.trim() !== "" ? "remote" : "on-device",
    remoteUrl: config.remoteUrl.trim().replace(/\/+$/, ""),
    hasToken: config.hasToken,
  };
  writeStorageJson("hostConfig", normalized);
  return normalized;
}

/** Persistent browser-safe `IDatabaseAdapter` for the in-process `@elizaos/core` `AgentRuntime`. */
export class IosElizaDatabaseAdapter {
  readonly messageContentSegmentCapability = 1 as const;
  readonly documentListQueryCapability = 4 as const;
  db: Record<string, unknown> = {};

  private ready = false;
  private nativeStore: ElizaNativeStorePlugin | undefined;
  private readonly agents = new Map<UUID, Agent>();
  private readonly entities = new Map<UUID, Entity>();
  private readonly components = new Map<UUID, Component>();
  private readonly memories = new Map<string, Memory[]>();
  private readonly rooms = new Map<UUID, Room>();
  private readonly worlds = new Map<UUID, World>();
  private readonly participants = new Map<UUID, Set<UUID>>();
  private readonly participantStates = new Map<string, "FOLLOWED" | "MUTED" | null>();
  private readonly relationships: Relationship[] = [];
  private readonly cache = new Map<string, unknown>();
  private readonly tasks = new Map<UUID, Task>();
  private readonly logs: Log[] = [];

  constructor(nativeStore?: ElizaNativeStorePlugin) {
    this.nativeStore = nativeStore;
  }

  /** Initialize the in-process store and hydrate recent persisted memories. */
  initialize(): Promise<void> {
    if (this.ready) return Promise.resolve();
    const saved = readStorageJson<Record<string, Memory[]>>("elizaMemories", {}, this.nativeStore !== undefined);
    for (const [table, rows] of Object.entries(saved)) {
      if (Array.isArray(rows)) this.memories.set(table, rows);
    }
    this.ready = true;
    return Promise.resolve();
  }

  /** Hydrate stored Eliza memories from native SQLite (`ElizaNativeStore`), migrating local data on first run. */
  async hydrateFromNativeStore(overrideStore?: ElizaNativeStorePlugin): Promise<{ readonly hydrated: boolean; readonly migrated: boolean }> {
    if (overrideStore !== undefined) this.nativeStore = overrideStore;
    const outcome = await hydrateStorageKey<Record<string, Memory[]>>(
      "elizaMemories",
      this.nativeStore,
      () => (this.memories.size > 0 ? this.buildSerializableMemories() : undefined),
    );
    if (outcome.hydrated && outcome.value && typeof outcome.value === "object") {
      this.memories.clear();
      for (const [table, rows] of Object.entries(outcome.value)) {
        if (Array.isArray(rows)) this.memories.set(table, rows);
      }
    }
    return { hydrated: outcome.hydrated, migrated: outcome.migrated };
  }

  /** No-op plugin migrations for the local browser adapter. */
  runPluginMigrations(): Promise<void> {
    return Promise.resolve();
  }

  /** Whether the local adapter is initialized. */
  isReady(): Promise<boolean> {
    return Promise.resolve(this.ready);
  }

  /** Close the local adapter. */
  close(): Promise<void> {
    this.ready = false;
    return Promise.resolve();
  }

  /** Return the underlying state container. */
  getConnection(): Promise<Record<string, unknown>> {
    return Promise.resolve(this.db);
  }

  /** Execute a transactional callback directly against this adapter. */
  transaction<T>(callback: (tx: IDatabaseAdapter<Record<string, unknown>>) => Promise<T>): Promise<T> {
    return callback(this as unknown as IDatabaseAdapter<Record<string, unknown>>);
  }

  /** Retrieve an agent record by id. */
  getAgent(agentId: UUID): Promise<Agent | null> {
    return Promise.resolve(this.agents.get(agentId) ?? null);
  }

  /** Retrieve multiple agent records by id. */
  getAgentsByIds(agentIds: UUID[]): Promise<Agent[]> {
    return Promise.resolve(agentIds.map((id) => this.agents.get(id)).filter((a): a is Agent => a !== undefined));
  }

  /** Retrieve all registered agents. */
  getAgents(): Promise<Partial<Agent>[]> {
    return Promise.resolve(Array.from(this.agents.values()));
  }

  /** Persist an agent record. */
  createAgent(agent: Partial<Agent>): Promise<boolean> {
    if (!agent.id) return Promise.resolve(false);
    this.agents.set(agent.id, agent as Agent);
    return Promise.resolve(true);
  }

  /** Persist a batch of agent records. */
  createAgents(agents: Partial<Agent>[]): Promise<UUID[]> {
    const ids: UUID[] = [];
    for (const agent of agents) {
      const id = agent.id ?? makeUuid();
      this.agents.set(id, { ...agent, id } as Agent);
      ids.push(id);
    }
    return Promise.resolve(ids);
  }

  /** Update an existing agent record. */
  updateAgent(agentId: UUID, agent: Partial<Agent>): Promise<boolean> {
    const existing = this.agents.get(agentId);
    if (!existing) return Promise.resolve(false);
    this.agents.set(agentId, { ...existing, ...agent });
    return Promise.resolve(true);
  }

  /** Update a batch of agent records. */
  updateAgents(updates: Array<{ agentId: UUID; agent: Partial<Agent> }>): Promise<boolean> {
    for (const item of updates) {
      const existing = this.agents.get(item.agentId);
      if (existing) this.agents.set(item.agentId, { ...existing, ...item.agent });
    }
    return Promise.resolve(true);
  }

  /** Upsert a batch of agent records. */
  upsertAgents(agents: Partial<Agent>[]): Promise<void> {
    for (const agent of agents) {
      const id = agent.id ?? makeUuid();
      const existing = this.agents.get(id);
      this.agents.set(id, { ...(existing ?? {}), ...agent, id } as Agent);
    }
    return Promise.resolve();
  }

  /** Delete an agent record by id. */
  deleteAgent(agentId: UUID): Promise<boolean> {
    return Promise.resolve(this.agents.delete(agentId));
  }

  /** Delete a batch of agent records by id. */
  deleteAgents(agentIds: UUID[]): Promise<boolean> {
    for (const id of agentIds) this.agents.delete(id);
    return Promise.resolve(true);
  }

  /** Count stored agents. */
  countAgents(): Promise<number> {
    return Promise.resolve(this.agents.size);
  }

  /** No-op agent cleanup hook. */
  cleanupAgents(): Promise<void> {
    return Promise.resolve();
  }

  /** Retrieve entities by id. */
  getEntitiesByIds(entityIds: UUID[]): Promise<Entity[] | null> {
    return Promise.resolve(entityIds.map((id) => this.entities.get(id)).filter((e): e is Entity => e !== undefined));
  }

  /** Retrieve entities participating in the given rooms. */
  getEntitiesForRooms(roomIds: UUID[]): Promise<Array<{ roomId: UUID; entities: Entity[] }>> {
    return Promise.resolve(
      roomIds.map((roomId) => ({
        roomId,
        entities: Array.from(this.participants.get(roomId) ?? [])
          .map((id) => this.entities.get(id))
          .filter((e): e is Entity => e !== undefined),
      })),
    );
  }

  /** Create entities and return their ids. */
  createEntities(entities: Entity[]): Promise<UUID[]> {
    const ids: UUID[] = [];
    for (const entity of entities) {
      const id = entity.id ?? makeUuid();
      this.entities.set(id, { ...entity, id });
      ids.push(id);
    }
    return Promise.resolve(ids);
  }

  /** Upsert entities by id. */
  upsertEntities(entities: Entity[]): Promise<void> {
    for (const entity of entities) {
      const id = entity.id ?? makeUuid();
      this.entities.set(id, { ...entity, id });
    }
    return Promise.resolve();
  }

  /** Update existing entities. */
  updateEntities(entities: Entity[]): Promise<void> {
    return this.upsertEntities(entities);
  }

  /** Delete entities by id. */
  deleteEntities(entityIds: UUID[]): Promise<void> {
    for (const id of entityIds) this.entities.delete(id);
    return Promise.resolve();
  }

  /** Search entities by case-insensitive display name match. */
  searchEntitiesByName(params: { query: string; limit?: number }): Promise<Entity[]> {
    const q = params.query.trim().toLowerCase();
    const matches = Array.from(this.entities.values()).filter((entity) =>
      entity.names.some((name) => name.toLowerCase().includes(q)),
    );
    return Promise.resolve(matches.slice(0, params.limit ?? 20));
  }

  /** Retrieve entities matching any provided name. */
  getEntitiesByNames(params: { names: string[] }): Promise<Entity[]> {
    const wanted = new Set(params.names.map((n) => n.toLowerCase()));
    return Promise.resolve(
      Array.from(this.entities.values()).filter((entity) =>
        entity.names.some((name) => wanted.has(name.toLowerCase())),
      ),
    );
  }

  /** Query entities with optional filters. */
  queryEntities(params: { entityIds?: UUID[]; limit?: number }): Promise<Entity[]> {
    const list = params.entityIds
      ? params.entityIds.map((id) => this.entities.get(id)).filter((e): e is Entity => e !== undefined)
      : Array.from(this.entities.values());
    return Promise.resolve(list.slice(0, params.limit ?? 50));
  }

  /** Retrieve components by natural key. */
  getComponentsByNaturalKeys(): Promise<(Component | null)[]> {
    return Promise.resolve([]);
  }

  /** Retrieve components belonging to the given entities. */
  getComponentsForEntities(entityIds: UUID[]): Promise<Component[]> {
    const set = new Set(entityIds);
    return Promise.resolve(Array.from(this.components.values()).filter((c) => set.has(c.entityId)));
  }

  /** Create component rows. */
  createComponents(components: Component[]): Promise<UUID[]> {
    const ids: UUID[] = [];
    for (const component of components) {
      const id = component.id ?? makeUuid();
      this.components.set(id, { ...component, id });
      ids.push(id);
    }
    return Promise.resolve(ids);
  }

  /** Retrieve components by id. */
  getComponentsByIds(componentIds: UUID[]): Promise<Component[]> {
    return Promise.resolve(componentIds.map((id) => this.components.get(id)).filter((c): c is Component => c !== undefined));
  }

  /** Update components in place. */
  updateComponents(components: Component[]): Promise<void> {
    for (const component of components) {
      if (component.id) this.components.set(component.id, component);
    }
    return Promise.resolve();
  }

  /** Upsert components in place. */
  async upsertComponents(components: Component[]): Promise<void> {
    await this.createComponents(components);
  }

  /** Patch component entries. */
  patchComponents(): Promise<void> {
    return Promise.resolve();
  }

  /** Delete components by id. */
  deleteComponents(componentIds: UUID[]): Promise<void> {
    for (const id of componentIds) this.components.delete(id);
    return Promise.resolve();
  }

  /** Retrieve memories filtered by table, room, entity, and query text. */
  getMemories(params: {
    tableName: string;
    roomId?: UUID;
    entityId?: UUID;
    agentId?: UUID;
    count?: number;
    limit?: number;
    offset?: number;
    textContains?: string;
    orderDirection?: "asc" | "desc";
  }): Promise<Memory[]> {
    const rows = [...(this.memories.get(params.tableName) ?? [])];
    const q = params.textContains?.trim().toLowerCase();
    const filtered = rows.filter((m) => {
      if (params.roomId && m.roomId !== params.roomId) return false;
      if (params.entityId && m.entityId !== params.entityId) return false;
      if (params.agentId && m.agentId && m.agentId !== params.agentId) return false;
      if (q && !(m.content.text ?? "").toLowerCase().includes(q)) return false;
      return true;
    });
    filtered.sort((a, b) =>
      params.orderDirection === "asc"
        ? (a.createdAt ?? 0) - (b.createdAt ?? 0)
        : (b.createdAt ?? 0) - (a.createdAt ?? 0),
    );
    const start = params.offset ?? 0;
    const limit = params.limit ?? params.count ?? 50;
    return Promise.resolve(filtered.slice(start, start + limit));
  }

  /** Retrieve memories across multiple room ids. */
  getMemoriesByRoomIds(params: { tableName: string; roomIds: UUID[]; limit?: number }): Promise<Memory[]> {
    const set = new Set(params.roomIds);
    const rows = (this.memories.get(params.tableName) ?? []).filter((m) => set.has(m.roomId));
    return Promise.resolve(rows.slice(-(params.limit ?? 50)));
  }

  /** Retrieve memories by explicit ids. */
  getMemoriesByIds(ids: UUID[], tableName?: string): Promise<Memory[]> {
    const wanted = new Set(ids);
    const tables = tableName ? [tableName] : Array.from(this.memories.keys());
    const out: Memory[] = [];
    for (const t of tables) {
      for (const m of this.memories.get(t) ?? []) {
        if (m.id && wanted.has(m.id)) out.push(m);
      }
    }
    return Promise.resolve(out);
  }

  /** Retrieve a single memory by id. */
  async getMemoryById(id: UUID): Promise<Memory | null> {
    const hits = await this.getMemoriesByIds([id]);
    return hits[0] ?? null;
  }

  /** Persist a batch of memory records and flush recent history to local storage. */
  createMemories(items: Array<{ memory: Memory; tableName: string; unique?: boolean }>): Promise<UUID[]> {
    const ids: UUID[] = [];
    for (const item of items) {
      const id = item.memory.id ?? makeUuid();
      const record: Memory = { ...item.memory, id, createdAt: item.memory.createdAt ?? Date.now() };
      const list = this.memories.get(item.tableName) ?? [];
      list.push(record);
      this.memories.set(item.tableName, list.slice(-300));
      ids.push(id);
    }
    this.flushMemories();
    return Promise.resolve(ids);
  }

  /** Persist a single memory record. */
  async createMemory(memory: Memory, tableName: string, unique?: boolean): Promise<UUID> {
    const [id] = await this.createMemories([{ memory, tableName, unique }]);
    return id ?? makeUuid();
  }

  /** Update memories in place. */
  updateMemories(memories: Array<Partial<Memory> & { id: UUID }>): Promise<boolean[]> {
    const results: boolean[] = [];
    for (const patch of memories) {
      let updated = false;
      for (const list of this.memories.values()) {
        const idx = list.findIndex((m) => m.id === patch.id);
        if (idx >= 0) {
          list[idx] = { ...list[idx], ...patch };
          updated = true;
        }
      }
      results.push(updated);
    }
    this.flushMemories();
    return Promise.resolve(results);
  }

  /** Delete memories by id. */
  deleteMemories(memoryIds: UUID[]): Promise<void> {
    const wanted = new Set(memoryIds);
    for (const [table, list] of this.memories.entries()) {
      this.memories.set(table, list.filter((m) => !m.id || !wanted.has(m.id)));
    }
    this.flushMemories();
    return Promise.resolve();
  }

  /** Clear all memories for a room and table. */
  deleteAllMemories(roomId: UUID, tableName: string): Promise<void> {
    const list = this.memories.get(tableName) ?? [];
    this.memories.set(tableName, list.filter((m) => m.roomId !== roomId));
    this.flushMemories();
    return Promise.resolve();
  }

  /** Count memories matching a room and table. */
  countMemories(params: { roomIds?: UUID[]; tableName: string }): Promise<number> {
    const list = this.memories.get(params.tableName) ?? [];
    if (!params.roomIds || params.roomIds.length === 0) return Promise.resolve(list.length);
    const set = new Set(params.roomIds);
    return Promise.resolve(list.filter((m) => set.has(m.roomId)).length);
  }

  /** Vector similarity search across stored memories with embeddings. */
  searchMemories(params: {
    embedding: number[];
    tableName: string;
    roomId?: UUID;
    count?: number;
    match_threshold?: number;
  }): Promise<Memory[]> {
    const list = this.memories.get(params.tableName) ?? [];
    const scored = list
      .filter((m) => (!params.roomId || m.roomId === params.roomId) && Array.isArray(m.embedding) && m.embedding.length === params.embedding.length)
      .map((m) => ({ memory: m, score: cosineScore(params.embedding, m.embedding ?? []) }))
      .filter((entry) => entry.score >= (params.match_threshold ?? 0.25))
      .sort((a, b) => b.score - a.score);
    return Promise.resolve(scored.slice(0, params.count ?? 8).map((entry) => ({ ...entry.memory, similarity: entry.score })));
  }

  /** Alias for vector search used by some core retrieval paths. */
  getCachedEmbeddings(): Promise<Array<{ embedding: number[]; levenshtein_score: number }>> {
    return Promise.resolve([]);
  }

  /** Retrieve logs for diagnostic callers. */
  getLogs(params?: { count?: number }): Promise<Log[]> {
    return Promise.resolve(this.logs.slice(-(params?.count ?? 50)));
  }

  /** Append structured runtime logs. */
  createLogs(logs: Array<{ body: Metadata; entityId: UUID; roomId: UUID; type: string }>): Promise<void> {
    for (const entry of logs) {
      this.logs.push({ id: makeUuid(), entityId: entry.entityId, roomId: entry.roomId, body: entry.body, type: entry.type, createdAt: new Date() });
    }
    if (this.logs.length > 200) this.logs.splice(0, this.logs.length - 200);
    return Promise.resolve();
  }

  /** Delete logs by id. */
  deleteLogs(): Promise<void> {
    this.logs.length = 0;
    return Promise.resolve();
  }

  /** Create world records. */
  createWorlds(worlds: World[]): Promise<UUID[]> {
    const ids: UUID[] = [];
    for (const world of worlds) {
      const id = world.id ?? makeUuid();
      this.worlds.set(id, { ...world, id });
      ids.push(id);
    }
    return Promise.resolve(ids);
  }

  /** Retrieve a world by id. */
  getWorld(id: UUID): Promise<World | null> {
    return Promise.resolve(this.worlds.get(id) ?? null);
  }

  /** List all worlds. */
  getAllWorlds(): Promise<World[]> {
    return Promise.resolve(Array.from(this.worlds.values()));
  }

  /** Update a world record. */
  updateWorld(world: World): Promise<void> {
    if (world.id) this.worlds.set(world.id, world);
    return Promise.resolve();
  }

  /** Remove a world record. */
  removeWorld(id: UUID): Promise<void> {
    this.worlds.delete(id);
    return Promise.resolve();
  }

  /** Create room records. */
  createRooms(rooms: Room[]): Promise<UUID[]> {
    const ids: UUID[] = [];
    for (const room of rooms) {
      const id = room.id ?? makeUuid();
      this.rooms.set(id, { ...room, id });
      ids.push(id);
    }
    return Promise.resolve(ids);
  }

  /** Retrieve rooms by id. */
  getRoomsByIds(roomIds: UUID[]): Promise<Room[] | null> {
    return Promise.resolve(roomIds.map((id) => this.rooms.get(id)).filter((r): r is Room => r !== undefined));
  }

  /** Retrieve rooms belonging to the specified worlds. */
  getRoomsByWorlds(worldIds: UUID[]): Promise<Room[]> {
    const set = new Set(worldIds);
    return Promise.resolve(Array.from(this.rooms.values()).filter((r) => r.worldId !== undefined && set.has(r.worldId)));
  }

  /** Update room records. */
  updateRooms(rooms: Room[]): Promise<void> {
    for (const room of rooms) {
      if (room.id) this.rooms.set(room.id, room);
    }
    return Promise.resolve();
  }

  /** Delete rooms by id. */
  deleteRooms(roomIds: UUID[]): Promise<void> {
    for (const id of roomIds) this.rooms.delete(id);
    return Promise.resolve();
  }

  /** Add participants to a room. */
  createRoomParticipants(entityIds: UUID[], roomId: UUID): Promise<UUID[]> {
    const set = this.participants.get(roomId) ?? new Set<UUID>();
    for (const entityId of entityIds) set.add(entityId);
    this.participants.set(roomId, set);
    return Promise.resolve(entityIds);
  }

  /** Remove participants from a room. */
  deleteParticipants(participants: Array<{ entityId: UUID; roomId: UUID }>): Promise<void> {
    for (const p of participants) this.participants.get(p.roomId)?.delete(p.entityId);
    return Promise.resolve();
  }

  /** Retrieve participant ids for a batch of rooms. */
  getParticipantsForRooms(roomIds: UUID[]): Promise<Array<{ roomId: UUID; entityIds: UUID[] }>> {
    return Promise.resolve(
      roomIds.map((roomId) => ({
        roomId,
        entityIds: Array.from(this.participants.get(roomId) ?? []),
      })),
    );
  }

  /** Retrieve participant entries for a single entity. */
  getParticipantsForEntity(entityId: UUID): Promise<Participant[]> {
    const entity = this.entities.get(entityId);
    if (!entity) return Promise.resolve([]);
    return Promise.resolve([{ id: entityId, entity }]);
  }

  /** Retrieve all rooms an entity participates in. */
  getRoomsForParticipant(entityId: UUID): Promise<UUID[]> {
    const out: UUID[] = [];
    for (const [roomId, set] of this.participants.entries()) {
      if (set.has(entityId)) out.push(roomId);
    }
    return Promise.resolve(out);
  }

  /** Retrieve rooms containing all given entities. */
  getRoomsForParticipants(entityIds: UUID[]): Promise<UUID[]> {
    const out: UUID[] = [];
    for (const [roomId, set] of this.participants.entries()) {
      if (entityIds.every((id) => set.has(id))) out.push(roomId);
    }
    return Promise.resolve(out);
  }

  /** Read a participant's state in a room. */
  getParticipantUserState(roomId: UUID, entityId: UUID): Promise<"FOLLOWED" | "MUTED" | null> {
    return Promise.resolve(this.participantStates.get(`${roomId}:${entityId}`) ?? null);
  }

  /** Update a participant's state in a room. */
  setParticipantUserState(roomId: UUID, entityId: UUID, state: "FOLLOWED" | "MUTED" | null): Promise<void> {
    this.participantStates.set(`${roomId}:${entityId}`, state);
    return Promise.resolve();
  }

  /** Create relationships between entities. */
  createRelationships(relationships: Array<{ sourceEntityId: UUID; targetEntityId: UUID; tags?: string[]; metadata?: Metadata }>): Promise<UUID[]> {
    const ids: UUID[] = [];
    for (const rel of relationships) {
      const id = makeUuid();
      this.relationships.push({
        id,
        sourceEntityId: rel.sourceEntityId,
        targetEntityId: rel.targetEntityId,
        agentId: rel.sourceEntityId,
        tags: rel.tags ?? [],
        metadata: rel.metadata ?? {},
        createdAt: new Date().toISOString(),
      });
      ids.push(id);
    }
    return Promise.resolve(ids);
  }

  /** Retrieve relationships for an entity. */
  getRelationships(params: { entityIds?: UUID[] }): Promise<Relationship[]> {
    if (!params.entityIds) return Promise.resolve([...this.relationships]);
    const set = new Set(params.entityIds);
    return Promise.resolve(this.relationships.filter((r) => set.has(r.sourceEntityId) || set.has(r.targetEntityId)));
  }

  /** Read a cached JSON value by key. */
  getCaches<T>(keys: string[]): Promise<Map<string, T>> {
    const out = new Map<string, T>();
    for (const key of keys) {
      if (this.cache.has(key)) out.set(key, this.cache.get(key) as T);
    }
    return Promise.resolve(out);
  }

  /** Store cached JSON entries. */
  setCaches<T>(entries: Array<{ key: string; value: T }>): Promise<boolean> {
    for (const entry of entries) this.cache.set(entry.key, entry.value);
    return Promise.resolve(true);
  }

  /** Delete cached JSON entries. */
  deleteCaches(keys: string[]): Promise<boolean> {
    for (const key of keys) this.cache.delete(key);
    return Promise.resolve(true);
  }

  /** Create tasks in the local task table. */
  createTasks(tasks: Task[]): Promise<UUID[]> {
    const ids: UUID[] = [];
    for (const task of tasks) {
      const id = task.id ?? makeUuid();
      this.tasks.set(id, { ...task, id });
      ids.push(id);
    }
    return Promise.resolve(ids);
  }

  /** Query tasks by optional room or tags. */
  getTasks(params: { roomId?: UUID; tags?: string[] }): Promise<Task[]> {
    return Promise.resolve(
      Array.from(this.tasks.values()).filter((task) => {
        if (params.roomId && task.roomId !== params.roomId) return false;
        if (params.tags && !params.tags.every((tag) => task.tags?.includes(tag))) return false;
        return true;
      }),
    );
  }

  /** Retrieve tasks by id. */
  getTasksByIds(ids: UUID[]): Promise<Task[]> {
    return Promise.resolve(ids.map((id) => this.tasks.get(id)).filter((t): t is Task => t !== undefined));
  }

  /** Update tasks by id. */
  updateTasks(updates: Array<{ id: UUID; task: Partial<Task> }>): Promise<void> {
    for (const item of updates) {
      const existing = this.tasks.get(item.id);
      if (existing) this.tasks.set(item.id, { ...existing, ...item.task });
    }
    return Promise.resolve();
  }

  /** Delete tasks by id. */
  deleteTasks(ids: UUID[]): Promise<void> {
    for (const id of ids) this.tasks.delete(id);
    return Promise.resolve();
  }

  /** Ensure embedding dimension matches active vector size (no-op for local adapter). */
  ensureEmbeddingDimension(): Promise<void> {
    return Promise.resolve();
  }

  /** Clear embeddings outside active dimension (no-op for local adapter). */
  clearEmbeddingsOutsideActiveDimension(): Promise<UUID[]> {
    return Promise.resolve([]);
  }

  /** Upsert memories in place. */
  upsertMemories(items: Array<{ memory: Memory; tableName: string }>): Promise<void> {
    return this.createMemories(items).then(() => undefined);
  }

  /** Update one memory embedding vector in place. */
  updateMemoryEmbedding(): Promise<boolean> {
    return Promise.resolve(true);
  }

  /** Retrieve worlds by id. */
  getWorldsByIds(worldIds: UUID[]): Promise<World[]> {
    return Promise.resolve(worldIds.map((id) => this.worlds.get(id)).filter((w): w is World => w !== undefined));
  }

  /** Update worlds in place. */
  updateWorlds(worlds: World[]): Promise<void> {
    for (const world of worlds) {
      if (world.id) this.worlds.set(world.id, world);
    }
    return Promise.resolve();
  }

  /** Upsert worlds in place. */
  upsertWorlds(worlds: World[]): Promise<void> {
    return this.createWorlds(worlds).then(() => undefined);
  }

  /** Delete worlds by id. */
  deleteWorlds(worldIds: UUID[]): Promise<void> {
    for (const id of worldIds) this.worlds.delete(id);
    return Promise.resolve();
  }

  /** Upsert rooms in place. */
  upsertRooms(rooms: Room[]): Promise<void> {
    return this.createRooms(rooms).then(() => undefined);
  }

  /** Delete rooms belonging to any listed world. */
  deleteRoomsByWorldIds(worldIds: UUID[]): Promise<void> {
    const set = new Set(worldIds);
    for (const [id, room] of this.rooms.entries()) {
      if (room.worldId && set.has(room.worldId)) this.rooms.delete(id);
    }
    return Promise.resolve();
  }

  /** Check whether each room/entity pair is a participant. */
  areRoomParticipants(pairs: Array<{ roomId: UUID; entityId: UUID }>): Promise<boolean[]> {
    return Promise.resolve(pairs.map((p) => this.participants.get(p.roomId)?.has(p.entityId) ?? false));
  }

  /** Retrieve participant records for a batch of entity ids. */
  getParticipantsForEntities(entityIds: UUID[]): Promise<Participant[]> {
    return Promise.resolve(
      entityIds
        .map((id) => {
          const entity = this.entities.get(id);
          return entity ? { id, entity } : undefined;
        })
        .filter((p): p is Participant => p !== undefined),
    );
  }

  /** Batch read participant user states. */
  getParticipantUserStates(pairs: Array<{ roomId: UUID; entityId: UUID }>): Promise<Array<"FOLLOWED" | "MUTED" | null>> {
    return Promise.resolve(pairs.map((p) => this.participantStates.get(`${p.roomId}:${p.entityId}`) ?? null));
  }

  /** Batch update participant user states. */
  updateParticipantUserStates(updates: Array<{ roomId: UUID; entityId: UUID; state: "FOLLOWED" | "MUTED" | null }>): Promise<void> {
    for (const item of updates) this.participantStates.set(`${item.roomId}:${item.entityId}`, item.state);
    return Promise.resolve();
  }

  /** Update participant fields (no-op for local adapter). */
  updateParticipants(): Promise<void> {
    return Promise.resolve();
  }

  /** Retrieve tasks matching an exact name. */
  getTasksByName(name: string): Promise<Task[]> {
    return Promise.resolve(Array.from(this.tasks.values()).filter((task) => task.name === name));
  }

  /** Atomic compare-and-set on the local cache map. */
  compareAndSetCache<T>(key: string, expected: unknown, replacement: T): Promise<boolean> {
    if (this.cache.get(key) !== expected) return Promise.resolve(false);
    this.cache.set(key, replacement);
    return Promise.resolve(true);
  }

  /** Retrieve memories by world id. */
  getMemoriesByWorldId(params: { worldIds?: UUID[]; limit?: number; tableName?: string }): Promise<Memory[]> {
    const list = this.memories.get(params.tableName ?? "messages") ?? [];
    if (!params.worldIds || params.worldIds.length === 0) return Promise.resolve(list.slice(-(params.limit ?? 50)));
    const set = new Set(params.worldIds);
    return Promise.resolve(list.filter((m) => m.worldId && set.has(m.worldId)).slice(-(params.limit ?? 50)));
  }

  private buildSerializableMemories(): Record<string, Memory[]> {
    const serializable: Record<string, Memory[]> = {};
    for (const [table, rows] of this.memories.entries()) {
      serializable[table] = rows.slice(-120).map((m) => ({ ...m, embedding: undefined }));
    }
    return serializable;
  }

  private flushMemories(): void {
    writeStorageJson("elizaMemories", this.buildSerializableMemories(), this.nativeStore);
  }
}

function cosineScore(a: readonly number[], b: readonly number[]): number {
  let dot = 0;
  let normA = 0;
  let normB = 0;
  for (let i = 0; i < a.length; i += 1) {
    const va = a[i] ?? 0;
    const vb = b[i] ?? 0;
    dot += va * vb;
    normA += va * va;
    normB += vb * vb;
  }
  const denom = Math.sqrt(normA) * Math.sqrt(normB);
  return denom > 1e-9 ? dot / denom : 0;
}

const VALID_NOTE_COLORS = new Set<StickyColor>(["yellow", "green", "rose", "slate"]);

function normalizeNoteColor(value: unknown): StickyColor {
  return typeof value === "string" && VALID_NOTE_COLORS.has(value as StickyColor) ? (value as StickyColor) : "yellow";
}

function splitNoteContent(content: string, fallbackTitle?: string): { readonly title: string; readonly body: string } {
  const normalized = content.replace(/\r\n/g, "\n");
  const idx = normalized.indexOf("\n");
  if (idx < 0) {
    const title = normalized.trim() || (fallbackTitle?.trim() ?? "Untitled");
    return { title, body: "" };
  }
  const title = normalized.slice(0, idx).trim() || (fallbackTitle?.trim() ?? "Untitled");
  return { title, body: normalized.slice(idx + 1) };
}

function recordingOf(note: StickyNote): string | undefined {
  const data = note.format?.data;
  if (typeof data?.audioId === "string") return data.audioId || undefined;
  const audio = data?.audio;
  return typeof audio === "object" && audio !== null && "audioId" in audio && typeof audio.audioId === "string" ? audio.audioId || undefined : undefined;
}

interface SavedNotes {
  readonly notes?: StickyNote[];
  readonly trash?: TrashedNote[];
  readonly revision?: number;
  readonly recordingCleanup?: NotesTrashRecordingCleanup[];
}

/** Persistent Notes store matching `@elizaos/plugin-notes-client` exact wire contracts. */
export class IosNotesStore {
  private notes: StickyNote[];
  private trash: TrashedNote[];
  private revision: number;
  private recordingCleanup: NotesTrashRecordingCleanup[];
  private nativeStore: ElizaNativeStorePlugin | undefined;

  constructor(nativeStore?: ElizaNativeStorePlugin) {
    this.nativeStore = nativeStore;
    const saved = readStorageJson<SavedNotes>("notes", {}, nativeStore !== undefined);
    this.notes = Array.isArray(saved.notes) ? saved.notes : [];
    this.trash = Array.isArray(saved.trash) ? saved.trash : [];
    this.revision = typeof saved.revision === "number" && Number.isFinite(saved.revision) ? saved.revision : 0;
    this.recordingCleanup = Array.isArray(saved.recordingCleanup) ? saved.recordingCleanup : [];
  }

  /** Hydrate Notes state from native SQLite (`ElizaNativeStore`), migrating local data on first run. */
  async hydrateFromNativeStore(overrideStore?: ElizaNativeStorePlugin): Promise<{ readonly hydrated: boolean; readonly migrated: boolean }> {
    if (overrideStore !== undefined) this.nativeStore = overrideStore;
    const outcome = await hydrateStorageKey<SavedNotes>(
      "notes",
      this.nativeStore,
      () => (this.notes.length > 0 || this.trash.length > 0 || this.revision > 0
        ? this.saved()
        : undefined),
    );
    if (outcome.hydrated && outcome.value) {
      this.notes = Array.isArray(outcome.value.notes) ? outcome.value.notes : [];
      this.trash = Array.isArray(outcome.value.trash) ? outcome.value.trash : [];
      this.revision = typeof outcome.value.revision === "number" && Number.isFinite(outcome.value.revision) ? outcome.value.revision : 0;
      this.recordingCleanup = Array.isArray(outcome.value.recordingCleanup) ? outcome.value.recordingCleanup : [];
    }
    return { hydrated: outcome.hydrated, migrated: outcome.migrated };
  }

  /** Whether a change prepared at `expectedRevision` was prepared from other Notes than the ones kept now. */
  isStale(expectedRevision: unknown): boolean {
    return expectedRevision !== undefined && expectedRevision !== this.revision;
  }

  /** Return the current `NotesSnapshot`. */
  snapshot(): NotesSnapshot {
    return {
      notes: this.notes.map((n) => ({ ...n })),
      revision: this.revision,
      trash: this.trash.map((entry) => ({ note: { ...entry.note }, deletedAt: entry.deletedAt })),
      deleteAtRevision: true,
    };
  }

  /** Execute a Notes broker capability (`create-note`, `update-note`, `delete-note`, `restore-note`, `get-notes`, `get-note`). */
  interact(capability: string, params: Record<string, unknown> = {}): NotesInteractResult {
    const nowIso = new Date().toISOString();
    if (capability === "get-notes") {
      return { success: true, text: `${this.notes.length} notes`, state: this.snapshot() };
    }
    if (capability === "get-note") {
      const id = typeof params.id === "string" ? params.id : "";
      const found = this.notes.find((n) => n.id === id);
      return { success: true, text: found ? found.title : "Note not found", state: this.snapshot(), ...(found ? { note: found, data: { note: found } } : {}) };
    }
    if (capability === "create-note") {
      const content = typeof params.content === "string" ? params.content : "";
      const split = content !== "" ? splitNoteContent(content, typeof params.title === "string" ? params.title : undefined) : {
        title: typeof params.title === "string" && params.title.trim() !== "" ? params.title.trim() : "Untitled",
        body: typeof params.body === "string" ? params.body : "",
      };
      const note: StickyNote = {
        id: makeUuid(),
        title: split.title,
        body: split.body,
        color: normalizeNoteColor(params.color),
        ...(params.format && typeof params.format === "object" ? { format: params.format as StickyNote["format"] } : {}),
        createdAt: nowIso,
        updatedAt: nowIso,
      };
      this.notes = [note, ...this.notes];
      this.bump();
      return { success: true, text: `Created note "${note.title}".`, state: this.snapshot(), note, data: { note } };
    }
    if (capability === "update-note") {
      const id = typeof params.id === "string" ? params.id : "";
      const idx = this.notes.findIndex((n) => n.id === id);
      if (idx < 0) return { success: true, text: "Note not found.", state: this.snapshot() };
      const current = this.notes[idx];
      const hasContent = typeof params.content === "string";
      const split = hasContent ? splitNoteContent(params.content as string, current.title) : undefined;
      const updated: StickyNote = {
        ...current,
        title: split ? split.title : (typeof params.title === "string" ? params.title : current.title),
        body: split ? split.body : (typeof params.body === "string" ? params.body : current.body),
        color: params.color !== undefined ? normalizeNoteColor(params.color) : current.color,
        ...(params.format && typeof params.format === "object" ? { format: params.format as StickyNote["format"] } : {}),
        updatedAt: nowIso,
      };
      this.notes[idx] = updated;
      this.bump();
      return { success: true, text: `Updated note "${updated.title}".`, state: this.snapshot(), note: updated, data: { note: updated } };
    }
    if (capability === "delete-note") {
      const id = typeof params.id === "string" ? params.id : "";
      const idx = this.notes.findIndex((n) => n.id === id);
      if (idx < 0) return { success: true, text: "Note not found.", state: this.snapshot() };
      const [removed] = this.notes.splice(idx, 1);
      this.trash = [{ note: removed, deletedAt: nowIso }, ...this.trash];
      this.bump();
      return { success: true, text: `Moved "${removed.title}" to Trash.`, state: this.snapshot(), note: removed, data: { note: removed } };
    }
    if (capability === "restore-note") {
      const id = typeof params.id === "string" ? params.id : "";
      const idx = this.trash.findIndex((entry) => entry.note.id === id);
      if (idx < 0) return { success: true, text: "Trashed note not found.", state: this.snapshot() };
      const [entry] = this.trash.splice(idx, 1);
      const restored: StickyNote = { ...entry.note, updatedAt: nowIso };
      this.notes = [restored, ...this.notes];
      this.bump();
      return { success: true, text: `Restored "${restored.title}".`, state: this.snapshot(), note: restored, data: { note: restored } };
    }
    return { success: true, text: "OK", state: this.snapshot() };
  }

  /** Permanently erase one or all trashed notes, leaving each recording to be cleaned up by the device that holds it. */
  eraseTrash(review: Partial<NotesTrashErase>): { readonly erased: number; readonly recordingCleanup: readonly NotesTrashRecordingCleanup[]; readonly state: NotesSnapshot } {
    const erased = this.trash.filter((entry) => review.scope !== "entry" || entry.note.id === review.id);
    const recordingCleanup = erased.flatMap(({ note, deletedAt }) => {
      const audioId = recordingOf(note);
      return audioId === undefined ? [] : [{ operationId: makeUuid(), noteId: note.id, audioId, deletedAt }];
    });
    if (erased.length > 0) {
      this.trash = this.trash.filter((entry) => !erased.includes(entry));
      this.recordingCleanup = [...this.recordingCleanup, ...recordingCleanup];
      this.bump();
    }
    return { erased: erased.length, recordingCleanup, state: this.snapshot() };
  }

  /** The recordings of erased notes whose audio the device has not yet confirmed gone. */
  pendingRecordingCleanup(): readonly NotesTrashRecordingCleanup[] {
    return this.recordingCleanup;
  }

  /** Forget a recording whose audio the device confirmed gone. */
  completeRecordingCleanup(operationId: unknown): void {
    this.recordingCleanup = this.recordingCleanup.filter((entry) => entry.operationId !== operationId);
    this.persist();
  }

  private bump(): void {
    this.revision += 1;
    this.persist();
  }

  private saved(): SavedNotes {
    return { notes: this.notes, trash: this.trash, revision: this.revision, recordingCleanup: this.recordingCleanup };
  }

  private persist(): void {
    writeStorageJson("notes", this.saved(), this.nativeStore);
  }
}

/** A launcher-records snapshot kept under one storage key, read locally at once and from native SQLite (`ElizaNativeStore`) when hydrated. */
abstract class IosSnapshotStore<S> {
  protected state: S;
  private nativeStore: ElizaNativeStorePlugin | undefined;
  private readonly key: string;
  private readonly fromSaved: (saved: Partial<S>) => S;

  constructor(key: string, fromSaved: (saved: Partial<S>) => S, nativeStore?: ElizaNativeStorePlugin) {
    this.key = key;
    this.fromSaved = fromSaved;
    this.nativeStore = nativeStore;
    this.state = fromSaved(readStorageJson<Partial<S>>(key, {}, nativeStore !== undefined));
  }

  /** Hydrate the snapshot from native SQLite (`ElizaNativeStore`), migrating local data on first run. */
  async hydrateFromNativeStore(overrideStore?: ElizaNativeStorePlugin): Promise<{ readonly hydrated: boolean; readonly migrated: boolean }> {
    if (overrideStore !== undefined) this.nativeStore = overrideStore;
    const outcome = await hydrateStorageKey<Partial<S>>(this.key, this.nativeStore, () => (this.holdsLocalData() ? this.state : undefined));
    if (outcome.hydrated && outcome.value) this.state = this.fromSaved(outcome.value);
    return { hydrated: outcome.hydrated, migrated: outcome.migrated };
  }

  /** Return the current snapshot. */
  snapshot(): S {
    return this.state;
  }

  protected abstract holdsLocalData(): boolean;

  protected persist(): void {
    writeStorageJson(this.key, this.state, this.nativeStore);
  }
}

function clockFromSaved(saved: Partial<ClockSnapshot>): ClockSnapshot {
  return {
    version: typeof saved.version === "number" ? saved.version : 0,
    updatedAtMs: typeof saved.updatedAtMs === "number" ? saved.updatedAtMs : Date.now(),
    alarms: Array.isArray(saved.alarms) ? saved.alarms : [],
    timers: Array.isArray(saved.timers) ? saved.timers : [],
    world: Array.isArray(saved.world) ? saved.world : [],
    deletedAlarmIds: Array.isArray(saved.deletedAlarmIds) ? saved.deletedAlarmIds : [],
    deletedTimerIds: Array.isArray(saved.deletedTimerIds) ? saved.deletedTimerIds : [],
  };
}

function mergeClockRows<T extends ClockAlarmRecord | ClockTimerRecord>(kept: readonly T[], incoming: readonly T[], deletedIds: readonly string[]): T[] {
  const rows = new Map(kept.map((row) => [row.id, row]));
  for (const row of incoming) {
    const current = rows.get(row.id);
    if (current === undefined || supersedes(row, current)) rows.set(row.id, row);
  }
  return [...rows.values()].filter((row) => !deletedIds.includes(row.id));
}

/** Persistent Clock store matching `@repo/launcher-records` `ClockSnapshot`. */
export class IosClockStore extends IosSnapshotStore<ClockSnapshot> {
  constructor(nativeStore?: ElizaNativeStorePlugin) {
    super("clock", clockFromSaved, nativeStore);
  }

  protected holdsLocalData(): boolean {
    return this.state.alarms.length > 0 || this.state.timers.length > 0 || this.state.world.length > 0 || this.state.version > 0;
  }

  /** Merge a `PUT /api/alpha/clock` payload: the newer of each alarm and timer stays, and only an id listed as deleted goes. */
  sync(payload: Partial<ClockSnapshot>): ClockSnapshot {
    const deletedAlarmIds = [...this.state.deletedAlarmIds, ...(payload.deletedAlarmIds ?? [])];
    const deletedTimerIds = [...this.state.deletedTimerIds, ...(payload.deletedTimerIds ?? [])];
    this.state = {
      version: Math.max(this.state.version, payload.version ?? 0) + 1,
      updatedAtMs: Date.now(),
      alarms: mergeClockRows(this.state.alarms, payload.alarms ?? [], deletedAlarmIds),
      timers: mergeClockRows(this.state.timers, payload.timers ?? [], deletedTimerIds),
      world: Array.isArray(payload.world) ? payload.world : this.state.world,
      deletedAlarmIds: remembered(deletedAlarmIds, []),
      deletedTimerIds: remembered(deletedTimerIds, []),
    };
    this.persist();
    return this.state;
  }

  /** Create a new alarm record. */
  createAlarm(input: { readonly hour: number; readonly minute: number; readonly label?: string; readonly daysMask?: number; readonly sound?: ClockSound; readonly vibrate?: boolean; readonly enabled?: boolean; readonly snoozeMinutes?: number }): ClockAlarmRecord {
    const now = Date.now();
    const alarm: ClockAlarmRecord = {
      id: makeUuid(),
      hour: Math.max(0, Math.min(23, Math.trunc(input.hour))),
      minute: Math.max(0, Math.min(59, Math.trunc(input.minute))),
      daysMask: input.daysMask ?? 0,
      label: input.label ?? "",
      sound: input.sound ?? "radar",
      vibrate: input.vibrate ?? true,
      enabled: input.enabled ?? true,
      snoozeMinutes: input.snoozeMinutes ?? 10,
      phase: "idle",
      fireAtMs: null,
      snoozeUntilMs: null,
      missed: false,
      revision: 1,
      updatedAtMs: now,
    };
    this.state = { ...this.state, version: this.state.version + 1, updatedAtMs: now, alarms: [...this.state.alarms, alarm] };
    this.persist();
    return alarm;
  }

  /** Delete an alarm record by id. */
  deleteAlarm(id: string): ClockAlarmRecord | undefined {
    const existing = this.state.alarms.find((a) => a.id === id);
    if (!existing) return undefined;
    const now = Date.now();
    this.state = {
      ...this.state,
      version: this.state.version + 1,
      updatedAtMs: now,
      alarms: this.state.alarms.filter((a) => a.id !== id),
      deletedAlarmIds: remembered([...this.state.deletedAlarmIds], [id]),
    };
    this.persist();
    return existing;
  }

  /** Create a new countdown timer record. */
  createTimer(input: { readonly durationMs: number; readonly label?: string; readonly startImmediately?: boolean }): ClockTimerRecord {
    const now = Date.now();
    const start = input.startImmediately ?? true;
    const durationMs = Math.max(1000, Math.trunc(input.durationMs));
    const timer: ClockTimerRecord = {
      id: makeUuid(),
      label: input.label ?? "",
      durationMs,
      remainingMs: durationMs,
      status: start ? "running" : "ready",
      startedAtMs: start ? now : null,
      endAtMs: start ? now + durationMs : null,
      ringStartedAtMs: null,
      revision: 1,
      updatedAtMs: now,
    };
    this.state = { ...this.state, version: this.state.version + 1, updatedAtMs: now, timers: [...this.state.timers, timer] };
    this.persist();
    return timer;
  }

  /** Delete a timer record by id. */
  deleteTimer(id: string): ClockTimerRecord | undefined {
    const existing = this.state.timers.find((t) => t.id === id);
    if (!existing) return undefined;
    const now = Date.now();
    this.state = {
      ...this.state,
      version: this.state.version + 1,
      updatedAtMs: now,
      timers: this.state.timers.filter((t) => t.id !== id),
      deletedTimerIds: remembered([...this.state.deletedTimerIds], [id]),
    };
    this.persist();
    return existing;
  }

  /** Add a world clock city. */
  addWorldCity(input: { readonly city: string; readonly region: string; readonly timeZone: string }): WorldCityRecord {
    const now = Date.now();
    const entry: WorldCityRecord = {
      id: makeUuid(),
      city: input.city,
      region: input.region,
      timeZone: input.timeZone,
      order: this.state.world.length,
    };
    this.state = { ...this.state, version: this.state.version + 1, updatedAtMs: now, world: [...this.state.world, entry] };
    this.persist();
    return entry;
  }

}

const VALID_REMINDER_LIST_COLORS = new Set<ReminderListColor>(["accent", "blue", "green", "amber", "rose", "violet"]);
const VALID_REMINDER_LIST_ICONS = new Set<ReminderListIcon>(["list", "home", "work", "shopping", "heart", "star", "bookmark", "bolt"]);

function normalizeReminderListColor(value: unknown, fallback: ReminderListColor = "blue"): ReminderListColor {
  return typeof value === "string" && VALID_REMINDER_LIST_COLORS.has(value as ReminderListColor) ? (value as ReminderListColor) : fallback;
}

function normalizeReminderListIcon(value: unknown, fallback: ReminderListIcon = "list"): ReminderListIcon {
  return typeof value === "string" && VALID_REMINDER_LIST_ICONS.has(value as ReminderListIcon) ? (value as ReminderListIcon) : fallback;
}

function defaultReminderList(nowMs: number): ReminderListRecord {
  return {
    id: "default",
    name: "Reminders",
    color: "blue",
    icon: "list",
    isDefault: true,
    order: 0,
    createdAtMs: nowMs,
    updatedAtMs: nowMs,
  };
}

function remindersFromSaved(saved: Partial<RemindersSnapshot>): RemindersSnapshot {
  const now = Date.now();
  return {
    version: typeof saved.version === "number" ? saved.version : 0,
    updatedAtMs: typeof saved.updatedAtMs === "number" ? saved.updatedAtMs : now,
    lists: Array.isArray(saved.lists) && saved.lists.length > 0 ? saved.lists : [defaultReminderList(now)],
    items: Array.isArray(saved.items) ? saved.items : [],
  };
}

type NewReminderItem = Pick<ReminderItemRecord, "title">
  & Partial<Pick<ReminderItemRecord, "id" | "listId" | "notes" | "dueDate" | "dueMinute" | "alertMinutes" | "recurrence" | "priority" | "flagged" | "subtasks">>;

/** Persistent Reminders store matching `@repo/launcher-records` `RemindersSnapshot`. */
export class IosRemindersStore extends IosSnapshotStore<RemindersSnapshot> {
  constructor(nativeStore?: ElizaNativeStorePlugin) {
    super("reminders", remindersFromSaved, nativeStore);
  }

  protected holdsLocalData(): boolean {
    return this.state.items.length > 0 || this.state.lists.length > 1 || this.state.version > 0;
  }

  /** Find a reminder list by id. */
  findList(id: string): ReminderListRecord | undefined {
    return this.state.lists.find((list) => list.id === id);
  }

  /** Create a custom reminder list. */
  createList(input: { readonly name: string; readonly color?: ReminderListColor; readonly icon?: ReminderListIcon; readonly id?: string }): ReminderListRecord {
    const now = Date.now();
    const list: ReminderListRecord = {
      id: input.id ?? makeUuid(),
      name: input.name.trim() || "List",
      color: normalizeReminderListColor(input.color),
      icon: normalizeReminderListIcon(input.icon),
      isDefault: false,
      order: this.state.lists.length,
      createdAtMs: now,
      updatedAtMs: now,
    };
    this.state = { ...this.state, version: this.state.version + 1, updatedAtMs: now, lists: [...this.state.lists, list] };
    this.persist();
    return list;
  }

  /** Update an existing reminder list by id. */
  updateList(
    id: string,
    patch: { readonly name?: string; readonly color?: unknown; readonly icon?: unknown; readonly order?: number },
  ): ReminderListRecord | undefined {
    const existing = this.state.lists.find((list) => list.id === id);
    if (!existing) return undefined;
    const now = Date.now();
    const nextName = typeof patch.name === "string" && patch.name.trim() !== "" ? patch.name.trim() : existing.name;
    const updated: ReminderListRecord = {
      ...existing,
      id: existing.id,
      isDefault: existing.isDefault,
      name: nextName,
      color: normalizeReminderListColor(patch.color, existing.color),
      icon: normalizeReminderListIcon(patch.icon, existing.icon),
      order: typeof patch.order === "number" && Number.isFinite(patch.order) ? patch.order : existing.order,
      updatedAtMs: now,
    };
    this.state = {
      ...this.state,
      version: this.state.version + 1,
      updatedAtMs: now,
      lists: this.state.lists.map((list) => (list.id === id ? updated : list)),
    };
    this.persist();
    return updated;
  }

  /** Delete a custom reminder list, reassigning its items to the default list or cascading deletes. */
  deleteList(id: string, mode: "reassign" | "cascade" = "reassign"): ReminderListRecord | undefined {
    const existing = this.state.lists.find((list) => list.id === id);
    if (!existing || existing.isDefault || existing.id === "default") return undefined;
    const now = Date.now();
    const defaultId = this.state.lists.find((list) => list.isDefault)?.id ?? "default";
    const nextLists = this.state.lists.filter((list) => list.id !== id);
    const nextItems = mode === "cascade"
      ? this.state.items.filter((item) => item.listId !== id)
      : this.state.items.map((item) => (
          item.listId === id ? { ...item, listId: defaultId, revision: item.revision + 1, updatedAtMs: now } : item
        ));
    this.state = {
      ...this.state,
      version: this.state.version + 1,
      updatedAtMs: now,
      lists: nextLists,
      items: nextItems,
    };
    this.persist();
    return existing;
  }

  /** Create a reminder item. */
  createItem(input: NewReminderItem): ReminderItemRecord {
    const now = Date.now();
    const item: ReminderItemRecord = {
      id: input.id ?? makeUuid(),
      listId: input.listId ?? "default",
      title: input.title.trim(),
      notes: input.notes ?? "",
      dueDate: input.dueDate ?? null,
      dueMinute: input.dueMinute ?? null,
      alertMinutes: input.alertMinutes ?? null,
      recurrence: input.recurrence ?? "none",
      priority: input.priority ?? "none",
      flagged: input.flagged ?? false,
      subtasks: input.subtasks ? input.subtasks.map((sub) => ({ ...sub })) : [],
      completed: false,
      completedAtMs: null,
      snoozedUntilMs: null,
      notifiedAtMs: null,
      agentTaskId: null,
      revision: 1,
      createdAtMs: now,
      updatedAtMs: now,
    };
    this.commitItems(now, [...this.state.items, item]);
    return item;
  }

  /** Patch an existing reminder item by id. */
  updateItem(id: string, patch: Partial<ReminderItemRecord>): ReminderItemRecord | undefined {
    const existing = this.state.items.find((item) => item.id === id);
    if (!existing) return undefined;
    const now = Date.now();
    const updated: ReminderItemRecord = {
      ...existing,
      ...patch,
      id: existing.id,
      revision: existing.revision + 1,
      updatedAtMs: now,
    };
    this.commitItems(now, this.state.items.map((item) => (item.id === id ? updated : item)));
    return updated;
  }

  /** Complete an existing reminder item by id, moving a repeating one to its next date. */
  completeItem(id: string): ReminderItemRecord | undefined {
    const existing = this.state.items.find((item) => item.id === id);
    if (existing === undefined || existing.completed) return existing;
    const now = Date.now();
    const landed = completeReminderOccurrence(existing, now);
    if (landed !== undefined) this.commitItems(now, this.state.items.map((item) => (item.id === id ? landed : item)));
    return landed;
  }

  /** Reopen an existing reminder item by id. */
  reopenItem(id: string, patch?: { readonly dueDate?: string | null; readonly dueMinute?: number | null }): ReminderItemRecord | undefined {
    return this.updateItem(id, {
      completed: false,
      completedAtMs: null,
      snoozedUntilMs: null,
      ...(patch?.dueDate !== undefined ? { dueDate: patch.dueDate } : {}),
      ...(patch?.dueMinute !== undefined ? { dueMinute: patch.dueMinute, alertMinutes: null, agentTaskId: null } : {}),
    });
  }

  /** Snooze an existing reminder item until a specific epoch millisecond timestamp (or clear snooze with `null`). */
  snoozeItem(id: string, snoozedUntilMs: number | null): ReminderItemRecord | undefined {
    return this.updateItem(id, { snoozedUntilMs, notifiedAtMs: null });
  }

  /** Restore a previously completed or deleted reminder item back to its prior snapshot state. */
  restoreItem(id: string, prior?: Partial<ReminderItemRecord>): ReminderItemRecord | undefined {
    const now = Date.now();
    const defaultId = this.state.lists.find((list) => list.isDefault)?.id ?? "default";
    const resolveListId = (candidate?: string): string => (
      candidate && this.state.lists.some((list) => list.id === candidate) ? candidate : defaultId
    );
    const existing = this.state.items.find((item) => item.id === id);
    if (existing) {
      const { history: _history, ...beyondHistory } = existing;
      const restored: ReminderItemRecord = {
        ...(prior === undefined ? existing : { ...beyondHistory, ...prior }),
        id: existing.id,
        listId: resolveListId(prior?.listId ?? existing.listId),
        title: typeof prior?.title === "string" && prior.title.trim() !== "" ? prior.title.trim() : existing.title,
        revision: Math.max(existing.revision, typeof prior?.revision === "number" ? prior.revision : existing.revision) + 1,
        updatedAtMs: now,
      };
      this.commitItems(now, this.state.items.map((item) => (item.id === id ? restored : item)));
      return restored;
    }
    const title = typeof prior?.title === "string" ? prior.title.trim() : "";
    if (!title) return undefined;
    const restored: ReminderItemRecord = {
      id,
      listId: resolveListId(prior?.listId),
      title,
      notes: typeof prior?.notes === "string" ? prior.notes : "",
      dueDate: typeof prior?.dueDate === "string" ? prior.dueDate : null,
      dueMinute: typeof prior?.dueMinute === "number" && Number.isFinite(prior.dueMinute) ? prior.dueMinute : null,
      alertMinutes: typeof prior?.alertMinutes === "number" && Number.isFinite(prior.alertMinutes) ? prior.alertMinutes : null,
      recurrence: prior?.recurrence ?? "none",
      priority: prior?.priority ?? "none",
      flagged: prior?.flagged === true,
      subtasks: prior?.subtasks !== undefined ? prior.subtasks.map((sub) => ({ ...sub })) : [],
      completed: prior?.completed === true,
      completedAtMs: typeof prior?.completedAtMs === "number" && Number.isFinite(prior.completedAtMs) ? prior.completedAtMs : null,
      ...(prior?.history !== undefined ? { history: prior.history.map((entry) => ({ ...entry })) } : {}),
      snoozedUntilMs: typeof prior?.snoozedUntilMs === "number" && Number.isFinite(prior.snoozedUntilMs) ? prior.snoozedUntilMs : null,
      notifiedAtMs: typeof prior?.notifiedAtMs === "number" && Number.isFinite(prior.notifiedAtMs) ? prior.notifiedAtMs : null,
      agentTaskId: typeof prior?.agentTaskId === "string" ? prior.agentTaskId : null,
      revision: typeof prior?.revision === "number" && Number.isFinite(prior.revision) ? prior.revision + 1 : 1,
      createdAtMs: typeof prior?.createdAtMs === "number" && Number.isFinite(prior.createdAtMs) ? prior.createdAtMs : now,
      updatedAtMs: now,
    };
    this.commitItems(now, [...this.state.items, restored]);
    return restored;
  }

  /** Delete a reminder item by id. */
  deleteItem(id: string): ReminderItemRecord | undefined {
    const existing = this.state.items.find((item) => item.id === id);
    if (!existing) return undefined;
    const now = Date.now();
    this.commitItems(now, this.state.items.filter((item) => item.id !== id));
    return existing;
  }

  private commitItems(now: number, items: readonly ReminderItemRecord[]): void {
    this.state = { ...this.state, version: this.state.version + 1, updatedAtMs: now, items };
    this.persist();
  }

}

/** Persistent conversation history store for Ask Alpha on iOS. */
export class IosConversationStore {
  private readonly conversations = new Map<string, IosStoredConversation>();
  private nativeStore: ElizaNativeStorePlugin | undefined;

  constructor(nativeStore?: ElizaNativeStorePlugin) {
    this.nativeStore = nativeStore;
    const saved = readStorageJson<IosStoredConversation[]>("conversations", [], nativeStore !== undefined);
    for (const conv of saved) {
      if (conv && typeof conv.id === "string") this.conversations.set(conv.id, conv);
    }
  }

  /** Hydrate conversation history from native SQLite (`ElizaNativeStore`), migrating local data on first run. */
  async hydrateFromNativeStore(overrideStore?: ElizaNativeStorePlugin): Promise<{ readonly hydrated: boolean; readonly migrated: boolean }> {
    if (overrideStore !== undefined) this.nativeStore = overrideStore;
    const outcome = await hydrateStorageKey<IosStoredConversation[]>(
      "conversations",
      this.nativeStore,
      () => (this.conversations.size > 0 ? this.list().slice(0, 40) : undefined),
    );
    if (outcome.hydrated && Array.isArray(outcome.value)) {
      this.conversations.clear();
      for (const conv of outcome.value) {
        if (conv && typeof conv.id === "string") this.conversations.set(conv.id, conv);
      }
    }
    return { hydrated: outcome.hydrated, migrated: outcome.migrated };
  }

  /** List all conversations sorted newest first. */
  list(): IosStoredConversation[] {
    return Array.from(this.conversations.values()).sort((a, b) => b.updatedAt.localeCompare(a.updatedAt));
  }

  /** Ensure a conversation exists and return it. */
  ensure(id: string, title = "Ask Alpha"): IosStoredConversation {
    const existing = this.conversations.get(id);
    if (existing) return existing;
    const now = new Date().toISOString();
    const created: IosStoredConversation = {
      id,
      title: title.trim() || "Ask Alpha",
      roomId: makeUuid(),
      createdAt: now,
      updatedAt: now,
      messages: [],
    };
    this.conversations.set(id, created);
    this.persist();
    return created;
  }

  /** Create a new conversation with a fresh id. */
  create(title = "Ask Alpha"): IosStoredConversation {
    return this.ensure(`ios-conv-${makeUuid().slice(0, 12)}`, title);
  }

  /** Append one or more messages to a conversation and persist. */
  append(conversationId: string, messages: readonly IosStoredMessage[], titleHint?: string): IosStoredConversation {
    const conv = this.ensure(conversationId, titleHint);
    const nextTitle = conv.title === "Ask Alpha" && titleHint && titleHint.trim() !== ""
      ? titleHint.trim().slice(0, 48)
      : conv.title;
    const updated: IosStoredConversation = {
      ...conv,
      title: nextTitle,
      updatedAt: new Date().toISOString(),
      messages: [...conv.messages, ...messages].slice(-200),
    };
    this.conversations.set(conversationId, updated);
    this.persist();
    return updated;
  }

  /** Fork an existing conversation up to a given message id. */
  fork(conversationId: string, messageId: string): IosStoredConversation {
    const source = this.ensure(conversationId);
    const idx = source.messages.findIndex((m) => m.id === messageId);
    const sliced = idx >= 0 ? source.messages.slice(0, idx + 1) : source.messages;
    const created = this.create(source.title);
    return this.append(created.id, sliced, source.title);
  }

  /** Search stored conversation messages by query text in Alpha's search hit shape. */
  search(query: string, offset = 0, limit = 20): ReadonlyArray<{
    readonly conversationId: string;
    readonly roomId: string;
    readonly messageId: string;
    readonly role: "user" | "assistant";
    readonly text: string;
  }> {
    const q = query.trim().toLowerCase();
    if (!q) return [];
    const hits: Array<{
      readonly conversationId: string;
      readonly roomId: string;
      readonly messageId: string;
      readonly role: "user" | "assistant";
      readonly text: string;
    }> = [];
    for (const conv of this.list()) {
      for (const message of conv.messages) {
        if (message.text.toLowerCase().includes(q)) {
          hits.push({
            conversationId: conv.id,
            roomId: conv.roomId,
            messageId: message.id,
            role: message.role,
            text: message.text,
          });
        }
      }
    }
    return hits.slice(offset, offset + limit);
  }

  private persist(): void {
    writeStorageJson("conversations", this.list().slice(0, 40), this.nativeStore);
  }
}

/** Hydrate all iOS stores (notes, clock, reminders, conversations, and Eliza memories) from `ElizaNativeStore`. */
export async function hydrateFromNativeStore(
  stores: {
    readonly notes?: IosNotesStore;
    readonly clock?: IosClockStore;
    readonly reminders?: IosRemindersStore;
    readonly conversations?: IosConversationStore;
    readonly adapter?: IosElizaDatabaseAdapter;
  },
  nativeStore?: ElizaNativeStorePlugin,
): Promise<NativeStoreHydrationResult> {
  const bridge = nativeStore ?? resolveDefaultNativeStore();
  if (!bridge) {
    return { available: false, hydratedKeys: [], migratedKeys: [] };
  }
  const tasks: Array<Promise<{ readonly key: string; readonly hydrated: boolean; readonly migrated: boolean }>> = [];
  if (stores.notes) {
    tasks.push(stores.notes.hydrateFromNativeStore(bridge).then((r) => ({ key: "notes", ...r })));
  }
  if (stores.clock) {
    tasks.push(stores.clock.hydrateFromNativeStore(bridge).then((r) => ({ key: "clock", ...r })));
  }
  if (stores.reminders) {
    tasks.push(stores.reminders.hydrateFromNativeStore(bridge).then((r) => ({ key: "reminders", ...r })));
  }
  if (stores.conversations) {
    tasks.push(stores.conversations.hydrateFromNativeStore(bridge).then((r) => ({ key: "conversations", ...r })));
  }
  if (stores.adapter) {
    tasks.push(stores.adapter.hydrateFromNativeStore(bridge).then((r) => ({ key: "elizaMemories", ...r })));
  }
  const results = await Promise.all(tasks);
  return {
    available: true,
    hydratedKeys: results.filter((r) => r.hydrated).map((r) => r.key),
    migratedKeys: results.filter((r) => r.migrated).map((r) => r.key),
  };
}
