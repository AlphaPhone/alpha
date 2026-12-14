// spec/app/shell/index.md, "The phone says what it admits, and an app it no longer admits leaves the trail"
type Answer = (image: boolean, contacts: boolean) => void;
const checks = new WeakMap<object, Answer>();

/** Match the displayed screen to the same event that requested the shell's bounded Core read. */
export function onImageCheck(change: Event, answer: Answer): () => void {
  checks.set(change, answer);
  return () => { checks.delete(change); };
}

/** An older answer cannot reopen the screen after a later change. @throws {never} */
export function answerImageCheck(change: unknown, image: boolean, contacts: boolean): void {
  if (change === null || typeof change !== "object") return;
  const answer = checks.get(change);
  checks.delete(change);
  answer?.(image, contacts);
}
