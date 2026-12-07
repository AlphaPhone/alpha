// spec/app/slack/index.md, "Story: Connect a Slack workspace from my phone"
import { EmptyState } from "@repo/ui";
import { Hash } from "lucide-react";
import { createRoot } from "react-dom/client";
import "./main.css";

const rootElement = document.getElementById("root");
if (!rootElement) throw new Error("Missing #root element");
createRoot(rootElement).render(
  <main className="mx-auto flex h-dvh max-w-(--breakpoint-md) flex-col items-center justify-center bg-background p-6 text-foreground">
    <EmptyState title="Slack is on your Alpha phone" icon={<Hash />} />
  </main>,
);
