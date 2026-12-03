export default {
  extends: ["stylelint-config-standard"],
  // Other checkouts of this repository, then what is generated or outside the workspace; what is left is hand-written, such as apps/app/src/main.css.
  ignoreFiles: [".eliza/**", ".claude/**", ".muse/worktrees/**", ".worktrees/**", "apps/app/android/**", "apps/app/aosp/**", "**/node_modules/**", "**/gen/**", "**/dist/**", "**/dist-suite/**", "**/build/**", "**/.cache/**", "**/.spec-cache/**", "**/generated/**", "**/storybook-static/**", "vibestack/examples/**", "vibestack/fixtures/**", "prototype/**"],
  rules: {
    // A Tailwind v4 entry names what to scan with @source and declares canvas-scoped variants with @custom-variant; Tailwind inlines only an @import written as a string.
    "at-rule-no-unknown": [true, { ignoreAtRules: ["source", "custom-variant"] }],
    "import-notation": "string",
    // @source sits directly under the @import whose classes it completes; @custom-variant pairs sit together.
    "at-rule-empty-line-before": ["always", { except: ["blockless-after-same-name-blockless", "first-nested"], ignore: ["after-comment"], ignoreAtRules: ["source", "custom-variant"] }],
  },
}
