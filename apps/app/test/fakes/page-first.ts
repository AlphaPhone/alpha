/** A header of a native plugin, as Capacitor reads it: the plugin's name and the methods its native side answers. */
interface Header {
  readonly name: string;
  readonly methods: { name: string; rtype?: string }[];
}

/**
 * The plugins eliza's bridges register as `@elizaos/os-bridges` loads, which the fake phone's own modules load before
 * it plugs in. A phone's native side declares its plugins before any page script runs, and Capacitor binds a plugin to
 * the header it finds when the plugin is registered, so the fake phone declares these before anything else loads.
 */
const early: readonly Header[] = ["ElizaSystem", "ElizaSense"].map((name) => ({ name, methods: [] }));

(globalThis as { Capacitor?: { PluginHeaders?: readonly Header[] } }).Capacitor = { PluginHeaders: early };
