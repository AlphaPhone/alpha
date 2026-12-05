// spec/app/shell/layers.md, "Story: Keep a sheet or a dialog above the phone"
import { createContext } from "react";

export const LayerAssistantTarget = createContext<HTMLDivElement | undefined>(undefined);
