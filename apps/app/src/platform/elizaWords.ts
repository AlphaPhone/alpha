// spec/app/voice/index.md, "Only the owner's words interrupt Alpha, thinking or speaking; a sound without words, a voice far from the phone, or Alpha's own voice never does"

/** Every recognizer sound tag, as eliza's `packages/agent/src/voice/heuristics.vibe` reads one: `[…]`, `(…)`, `*…*` and `♪…♪`. */
const annotation = /\[[^\]]*\]|\([^)]*\)|\*[^*]*\*|[♪♫][^♪♫]*[♪♫]?/g

const wordPattern = /[\p{L}\p{N}]+(?:['’-][\p{L}\p{N}]+)*/gu

/** eliza's filler set, the one its `isFillerOnly` uses. */
const fillers: ReadonlySet<string> = new Set(["um", "uh", "uhh", "uhm", "umm", "hmm", "hm", "mm", "mmm", "er", "erm", "ah", "eh"])

/**
 * eliza's `spokenWordsOf` from `@elizaos/agent`, held here until the eliza pin exports it, then imported from there:
 * the lowercased words of `text` with every sound tag taken out. @throws {never}
 */
export function spokenWordsOf(text: string): string[] {
  return text.replace(annotation, " ").toLowerCase().match(wordPattern) ?? []
}

/** eliza's `isFillerWord` from `@elizaos/agent`, held here until the eliza pin exports it: whether `word` is a filler such as um or hmm. @throws {never} */
export function isFillerWord(word: string): boolean {
  return fillers.has(word)
}
