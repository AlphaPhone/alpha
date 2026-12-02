/** A ref callback that marks the page while the element it is given is drawn. */
export type PageMark = (node: Element | null) => (() => void) | undefined;

const held = new Map<string, number>();
const made = new Map<string, PageMark>();

/**
 * A ref that marks the page's root element with `data-<name>` while an element it is given is drawn, so a style that
 * depends on that element reads the root, as Tailwind's `in-data-[<name>]`, rather than searching the page for it with
 * `:has()` at each change of the page. The same function for each name, so the element keeps it across draws.
 */
export function pageMark(name: string): PageMark {
  const known = made.get(name);
  if (known) return known;
  const attribute = `data-${name}`;
  const mark: PageMark = (node) => {
    if (!node) return undefined;
    const root = node.ownerDocument.documentElement;
    held.set(name, (held.get(name) ?? 0) + 1);
    root.setAttribute(attribute, "");
    return () => {
      const left = (held.get(name) ?? 1) - 1;
      held.set(name, left);
      if (left === 0) root.removeAttribute(attribute);
    };
  };
  made.set(name, mark);
  return mark;
}
