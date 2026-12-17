import { createLucideIcon } from "lucide-react";

/**
 * Calendar outline glyph for Calendar's tile and Home's agenda card, with tall top rings and its rule at y=10.
 */
export const CalendarGlyph = createLucideIcon({
  name: "Calendar",
  node: [
    ["path", { key: "ring-left", d: "M8 2v4" }],
    ["path", { key: "ring-right", d: "M16 2v4" }],
    ["rect", { key: "page", width: "18", height: "18", x: "3", y: "4", rx: "2" }],
    ["path", { key: "rule", d: "M3 10h18" }],
  ],
});

/** Monochrome Lucide-style outline glyph for the Drive Home tile, matching the rest of the launcher icon set. */
export const DriveGlyph = createLucideIcon({
  name: "Drive",
  node: [
    ["path", { key: "outer", d: "M9 4h6l6.5 11-3 5h-13l-3-5Z" }],
    ["path", { key: "right", d: "M9 4l6.5 11" }],
    ["path", { key: "left", d: "M5.5 20 12 9" }],
    ["path", { key: "bottom", d: "M21.5 15h-13" }],
  ],
});
