// spec/app/shell/layers.md, "Story: Keep a sheet or a dialog above the phone"
import { createContext } from "react";

export const MenuAssistantTarget = createContext<HTMLDivElement | undefined>(undefined);
export const AssistantPlacement = createContext<"dock" | "menu">("dock");
