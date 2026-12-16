import { createLucideIcon } from "lucide-react";

/**
 * The calendar v121 drew for Calendar's tile and Home's agenda card: lucide-react 1.18.0's, whose page starts a step
 * lower than today's lucide calendar, with longer rings and its rule on 10.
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
