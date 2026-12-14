import js from "@eslint/js"
import react from "@eslint-react/eslint-plugin"
import tailwind from "eslint-plugin-better-tailwindcss"
import boundaries from "eslint-plugin-boundaries"
import reactHooks from "eslint-plugin-react-hooks"
import refresh from "eslint-plugin-react-refresh"
import tseslint from "typescript-eslint"
import vibelang from "vibelang/eslint"
import { STACK_IMPORT_PATTERNS, vibestackConfig } from "./vibestack/eslint.ts"

const monorepo = 'CONTRIBUTING.md, "The monorepo"'
const imports = {
  patterns: [
    ...STACK_IMPORT_PATTERNS,
    { regex: String.raw`^@elizaos/(?!os/(?:android|aosp|browser/(?:runtime|protection|chromium/component))/|core/(?:catalog/[\w-]+|restart-exit-code)\.json$)[^/]+/`, message: "Import an eliza package from its root barrel: only its declared asset exports take a subpath." },
  ],
}
const noNodeInBrowser = [
  { regex: "^@elizaos/(?:os(?:/(?:build|image|browser(?!/address)|app-update|inference|android|aosp))?$|agent-host(?:/|$)|cloud-worker(?:/|$)|core-node(?:/|$)|plugin-workflow-worker(?:/|$))", message: "Browser code may only import browser-safe @elizaos barrels, never Node/host/worker packages." },
  { regex: "^@repo/eliza-harness(?:/|$)", message: "Browser application code must not import @repo/eliza-harness." },
]
const intraAppBarrels = [
  { regex: String.raw`^\.\./runtime/(?!index\.vibe$|ui\.tsx$|store\.ts$)`, message: "Import app runtime through ../runtime/index.vibe, ../runtime/ui.tsx, or ../runtime/store.ts." },
  { regex: String.raw`^\.\./platform/(?!index\.vibe$|homeRecovery\.vibe$)`, message: "Import app platform services through ../platform/index.vibe, or ../platform/homeRecovery.vibe for recovery that must load without the phone layer." },
  { regex: String.raw`^\.\./shell/(?!index\.vibe$|ui\.tsx$|views\.tsx$)`, message: "Import app shell through ../shell/index.vibe or ../shell/ui.tsx." },
  { regex: String.raw`^\.\./notices/(?!index\.vibe$)`, message: "Import app notices through ../notices/index.vibe." },
  { regex: String.raw`^\.\./comms/(?!index\.vibe$|ui\.tsx$)`, message: "Import shared comms through ../comms/index.vibe or ../comms/ui.tsx." },
]
const noPhoneInternals = {
  regex: String.raw`^\.\./phone/(?:back|visit|words|named-review|comms|phone|voicemail|CommsBar|PhoneTabs|CommsTarget|CallStrip)\.`,
  message: "Import shared comms primitives through ../comms/index.vibe or ../comms/ui.tsx.",
}
// AGENTS.md, "Hard rules": an interface keeps its state in the spec's Machine and leaves effects and time to the shell.
// AGENTS.md, "This project": fakes and fixtures live in tests and development only, never in what a build ships.
const noTests = { regex: "(^|/)test/", message: 'An application never imports its tests or their fakes: AGENTS.md, "This project".' }
const noEffects = { paths: [{ name: "react", importNames: ["useEffect", "useLayoutEffect", "useInsertionEffect"], message: 'Send an event to the Machine, or run the effect in the shell: AGENTS.md, "Hard rules".' }], patterns: [...imports.patterns, noTests] }
const dialogs = ["alert", "confirm", "prompt"].map((name) => ({ name, message: "Use Dialog or Alert from @repo/ui." }))
const timers = ["setTimeout", "setInterval", "requestAnimationFrame", "requestIdleCallback"].map((name) => ({ name, message: 'Time belongs to the shell, as an Effect: AGENTS.md, "Hard rules".' }))
/** The same timers reached through the page's own names for the global object. */
const timersOf = ["window", "globalThis", "self"].flatMap((object) => timers.map(({ name, message }) => ({ object, property: name, message })))
// A screen reads no clock: the time of an event is the shell's, and `can` is asked at it (apps/app/src/runtime/react.ts).
const clocks = [
  { selector: "CallExpression[callee.object.name='Date'][callee.property.name='now']", message: 'A screen reads no clock: write `now: untimed`, and show a time the machine holds: AGENTS.md, "This project".' },
  { selector: "NewExpression[callee.name='Date'][arguments.length=0]", message: 'A screen reads no clock: write `now: untimed`, and show a time the machine holds: AGENTS.md, "This project".' },
  { selector: "CallExpression[callee.object.name='performance'][callee.property.name='now']", message: 'A screen reads no clock: write `now: untimed`, and show a time the machine holds: AGENTS.md, "This project".' },
  { selector: "CallExpression[callee.property.name='format'][arguments.length=0]", message: 'A formatter with no date formats the clock, and a screen reads no clock: format a time the machine holds: AGENTS.md, "This project".' },
]
const noReact = { patterns: [...imports.patterns, { regex: "^react(?:-dom)?(?:/|$)", message: `Tool and domain code does not import React: ${monorepo}.` }] }
// What no tsconfig.json includes, so the type-aware rules cannot see it.
const untyped = ["*.{js,ts}", "scripts/**/*.mjs", "apps/app/public/**/*.js", "apps/app/android/suite/**/*.ts", "vibestack/studio/scripts/**", "**/.storybook/**", "packages/design-system/**", "vibestack/design/test/**", "vibestack/stories/test/**"]
// Every React interface: Studio's page is built on the same theme (vibestack/studio/vite.config.ts).
const tsx = ["packages/ui/**/*.{ts,tsx}", "apps/**/*.{ts,tsx}", "vibestack/studio/src/page/**/*.{ts,tsx}"]
const own = ["apps/**", "packages/**"]
const commented = {}
const scheduled = {}

// The tool reads Quint's JSON and the TypeScript compiler API as `any` at its boundaries; packages and apps stay strict.
const loose = Object.fromEntries(["no-explicit-any", "no-unsafe-argument", "no-unsafe-assignment", "no-unsafe-call", "no-unsafe-member-access", "no-unsafe-return"].map((rule) => [`@typescript-eslint/${rule}`, "off"]))

export default vibestackConfig({
  root: import.meta.dirname,
  design: "packages/design-system",
  uiPackage: "packages/ui",
  tsx,
  own,
  untyped,
  ignores: [
    ".eliza/",
    "apps/app/android/*",
    "!apps/app/android/suite/",
    "apps/app/android/suite/**/build/",
    "apps/app/aosp/",
    "!vibestack/gen/",
    "**/dist-suite/",
    "**/test/fixture/",
    "**/test/fixtures/",
    "vibestack/examples/",
    "vibestack/fixtures/",
    "prototype/",
  ],
  commented,
  scheduled,
  jsdoc: true,
  plugins: {
    js,
    tseslint,
    vibelang,
    react,
    reactHooks,
    tailwind,
  },
  extra: [
    {
      plugins: { boundaries },
      settings: {
        "boundaries/elements": [
          { type: "package", pattern: ["packages/*", "apps/*"], capture: ["name"] },
          { type: "studio", pattern: "vibestack/studio" },
          { type: "tool", pattern: "vibestack" },
          { type: "script", pattern: "scripts", partialMatch: false },
          { type: "root-test", pattern: "test", partialMatch: false },
        ],
      },
      rules: {
        "no-restricted-imports": ["error", imports],
        // A relative path stays inside its package; the tool and Studio, which ships inside it, import each other.
        "boundaries/dependencies": ["error", {
          default: "disallow",
          policies: [
            { from: { element: { type: "package" } }, allow: { to: { element: { type: "package", captured: { name: "{{ from.element.captured.name }}" } } } } },
            { from: { element: { types: ["tool", "studio"] } }, allow: { to: { element: { types: ["tool", "studio"] } } } },
            { from: { element: { type: "root-test" } }, allow: { to: { element: { types: ["script", "root-test"] } } } },
          ],
        }],
        // Nor does it reach a file outside every package and the tool.
        "boundaries/no-unknown-dependencies": "error",
        // Regular expressions here match the tools' column-aligned output, where literal spaces read as the output does.
        "no-regex-spaces": "off",
      },
    },
    { files: ["apps/app/public/voice/**/*.js"], languageOptions: { globals: { AudioWorkletProcessor: "readonly", registerProcessor: "readonly", sampleRate: "readonly" } } },
    { files: ["vibestack/selftest.ts", "vibestack/selftests/*.ts"], rules: { "max-lines-per-function": "off" } },
    {
      files: ["vibestack/**"],
      ignores: ["**/*.tsx"],
      rules: {
        ...loose,
        "@typescript-eslint/no-unnecessary-type-assertion": "off",
        "@typescript-eslint/no-redundant-type-constituents": "off",
        "@typescript-eslint/no-unsafe-enum-comparison": "off",
        "@typescript-eslint/prefer-promise-reject-errors": "off",
        "@typescript-eslint/unbound-method": "off",
        "@typescript-eslint/no-base-to-string": "off",
      },
    },
    {
      files: ["vibestack/**", "**/*.{schema,contract}.ts", "**/test/drivers/**", "**/*.vibe"],
      ignores: ["vibestack/studio/src/page/**"],
      rules: { "no-restricted-imports": ["error", noReact] },
    },
    ...(Array.isArray(refresh.configs.vite) ? refresh.configs.vite : [refresh.configs.vite]).map((entry) => ({
      ...entry,
      files: ["vibestack/studio/src/page/**/*.tsx"],
      ignores: ["**/test/**"],
    })),
    { files: ["apps/**/src/**/*.{ts,tsx}"], rules: { "no-restricted-imports": ["error", noEffects], "no-restricted-globals": ["error", ...timers, ...dialogs], "no-restricted-properties": ["error", ...timersOf] } },
    { files: ["apps/app/src/**/*.{ts,tsx}"], rules: { "no-restricted-imports": ["error", { ...noEffects, patterns: [...noEffects.patterns, ...noNodeInBrowser, ...intraAppBarrels] }] } },
    { files: ["apps/app/src/*/**/*.{ts,tsx}"], ignores: ["apps/app/src/{comms,phone}/**"], rules: { "no-restricted-imports": ["error", { ...noEffects, patterns: [...noEffects.patterns, ...noNodeInBrowser, ...intraAppBarrels, noPhoneInternals] }] } },
    { files: ["apps/**/src/**/*.tsx"], rules: { "no-restricted-syntax": ["error", { selector: "JSXOpeningElement[name.name=/^(input|textarea)$/]", message: "Use Input, Textarea or Checkbox from @repo/ui." }, ...clocks] } },
    { files: ["apps/**/src/**/*.vibe"], rules: { "no-restricted-imports": ["error", { patterns: [...noReact.patterns, noTests] }] } },
    { files: ["apps/app/src/**/*.vibe"], rules: { "no-restricted-imports": ["error", { patterns: [...noReact.patterns, noTests, ...noNodeInBrowser, ...intraAppBarrels] }] } },
    { files: ["apps/app/src/*/**/*.vibe"], ignores: ["apps/app/src/{comms,phone}/**"], rules: { "no-restricted-imports": ["error", { patterns: [...noReact.patterns, noTests, ...noNodeInBrowser, ...intraAppBarrels, noPhoneInternals] }] } },
    { files: ["packages/ui/src/**/*.{ts,tsx}"], rules: { "no-restricted-imports": ["error", { ...noEffects, patterns: [...noEffects.patterns, ...noNodeInBrowser] }], "no-restricted-globals": ["error", ...timers], "no-restricted-properties": ["error", ...timersOf] } },
  ],
})
