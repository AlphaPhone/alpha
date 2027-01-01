import { ManagedRuntime } from "effect";
import { type ReactNode, StrictMode } from "react";
import { createRoot, hydrateRoot } from "react-dom/client";
import { LegalPage, policyAt } from "./Legal.tsx";
import { Site } from "./Site.tsx";
import { demo } from "./demo.vibe";
import "./main.css";

const root = document.getElementById("root");
if (!root) throw new Error("Missing #root element");

/** The page at this address. A build writes each solution and article as a page of its own with no script, so only the development server draws them here. */
async function drawn(pathname: string): Promise<ReactNode> {
  const policy = policyAt(pathname);
  if (policy) {
    document.title = policy.document.title;
    return <LegalPage page={policy} />;
  }
  if (import.meta.env.DEV) {
    const [{ ContentView }, { contentAt }] = await Promise.all([import("./Content.tsx"), import("./content/pages.ts")]);
    const content = contentAt(pathname);
    if (content) {
      document.title = content.title;
      return <ContentView page={content} />;
    }
  }
  return <Site runtime={ManagedRuntime.make(demo)} />;
}

const page = <StrictMode>{await drawn(window.location.pathname)}</StrictMode>;
if (root.hasChildNodes()) hydrateRoot(root, page);
else createRoot(root).render(page);
