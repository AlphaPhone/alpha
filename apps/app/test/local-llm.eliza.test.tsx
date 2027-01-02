// @vitest-environment node
// spec/agent/index.md, "Story: Run Alpha's agent on the phone"
import { randomBytes } from "node:crypto";
import fs from "node:fs";
import http from "node:http";
import net, { type AddressInfo } from "node:net";
import path from "node:path";
import { Readable } from "node:stream";
import { capabilitiesHeader, encodeTurnContext, readReplyStream } from "@elizaos/agent";
import { Effect, Schema } from "effect";
import { describe, expect, it, vi } from "vitest";
import { agentCall, agentStream, makeScratch, startOfflineLocalAgent, waitForReady, writeOfflineLaunchDocument } from "./eliza/packed-agent.ts";

describe("Offline zero-sign-in Local LLM resident agent E2E", () => {
  // spec/agent/index.md, "Story: Run Alpha's agent on the phone"
  it("closes a stalled health probe at its deadline and releases the resident on runner loss", async () => {
    const stateDir = makeScratch("alpha-stalled-start-");
    const preload = path.join(stateDir, "silent-health.mjs");
    fs.writeFileSync(preload, String.raw`
      import fs from "node:fs";
      import net from "node:net";
      process.stdin.resume();
      net.createServer((conn) => {
        conn.once("data", () => {
          conn.once("close", () => fs.writeFileSync(new URL("./probe-closed", import.meta.url), "true"));
        });
      }).listen(process.argv.at(-1));
      await new Promise(() => {});
    `);
    const agent = startOfflineLocalAgent(stateDir, writeOfflineLaunchDocument(stateDir, {}), preload);
    await vi.waitFor(() => expect(fs.existsSync(agent.socket)).toBe(true), { timeout: 10_000 });
    await expect(waitForReady(agent, 500)).rejects.toThrow("did not become ready");
    await vi.waitFor(() => expect(fs.existsSync(path.join(stateDir, "probe-closed"))).toBe(true), { timeout: 5_000 });
    agent.disconnectRunner();
    await expect(agent.exited).resolves.toBe(1);
  }, 20_000);

  // spec/agent/index.md, "Story: Run Alpha's agent on the phone"
  it('describes foreground screens offline without asking the model (spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', () => exerciseOfflineAgent("panels"), 420_000);

  // spec/agent/index.md, "Story: Run Alpha's agent on the phone"
  it('boots agent.mjs offline, proposes enrolled screen actions, streams local replies, and dispatches DEVICE_CONTROL (spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', () => exerciseOfflineAgent("actions"), 420_000);

  async function exerciseOfflineAgent(journey: "panels" | "actions") {
    const stateDir = makeScratch("alpha-local-llm-e2e-");
    const preload = path.join(stateDir, "phone-shaped-uuid.mjs");
    fs.writeFileSync(preload, String.raw`
      import crypto from "node:crypto";
      import fs from "node:fs";
      import { syncBuiltinESMExports } from "node:module";
      const originalRandomUUID = crypto.randomUUID;
      let supplied = false;
      crypto.randomUUID = (...args) => {
        const caller = new Error().stack?.split("\n")[2];
        if (supplied || !caller?.includes("at exactScreenTool (")) return originalRandomUUID(...args);
        supplied = true;
        fs.writeFileSync(new URL("./phone-shaped-uuid-used", import.meta.url), "true");
        return "abcdefab-cdef-4abc-a415-5550102ab456";
      };
      syncBuiltinESMExports();
    `);
    const localLlmSocket = path.join(stateDir, "local-llm.sock");
    const observedOps: string[] = [];
    const phone = "+1 415 555 0102";
    const compactPhone = "4155550139";
    const email = "ada@example.com";
    const recipient = "dana@example.org";
    const emptyFileControls = [{ role: "button", label: "Cancel selection" }, { role: "button", label: "Select all" }] as const;
    const singleFileControls = [{ role: "button", label: "Cancel selection" }, { role: "button", label: "Details" }, { role: "button", label: "Select all" }, { role: "button", label: "Rename" }] as const;
    const selectedPhotoControls = [{ role: "button", label: "Cancel selection" }, { role: "button", label: "Add to album" }] as const;
    const alarmSoundControls = [{ role: "option", label: "Pulse" }, { role: "button", label: "Close Alarm sound" }] as const;
    const alarmSnoozeControls = [{ role: "option", label: "20m" }, { role: "button", label: "Close Snooze duration" }] as const;
    const exactScreenRequests = [
      ...["Timer: Off", "Timer: 3s", "Timer: 10s"].map((label) => ({
        text: `Press ${label}`, view: "camera", layer: "camera-photo",
        controls: [
          { role: "button", label: "Video", consequence: "outward" },
          { role: "button", label: "Switch to front camera" }, { role: "button", label: "2x" },
          { role: "option", label: "Flash off" }, { role: "option", label: "Flash auto", value: "selected" },
          { role: "option", label: "Flash on" }, { role: "button", label },
        ],
        operation: { type: "screen_press", label },
      } as const)),
      {
        text: "Press Smart bundles", view: "settings", layer: "settings-os-notifications",
        controls: [{ role: "button", label: "Back" }, { role: "toggle", label: "Smart bundles", value: "on" }],
        operation: { type: "screen_press", label: "Smart bundles" },
      },
      {
        text: "Press Contact", view: "phone", layer: "phone-recents",
        controls: [{ role: "button", label: "Contacts" }, { role: "button", label: "Contact" }],
        operation: { type: "screen_press", label: "Contact" },
      },
      {
        text: "Press Close contact details", view: "phone", layer: "phone-contact-details",
        controls: [{ role: "button", label: "Close contact details" }],
        operation: { type: "screen_press", label: "Close contact details" },
      },
      {
        text: "Press Close attachments", view: "messages", layer: "messages-attachments",
        controls: [{ role: "button", label: "Close attachments" }],
        operation: { type: "screen_press", label: "Close attachments" },
      },
      {
        text: "Press Preview diff for Focus Mode", view: "settings", layer: "settings-os-phone-use",
        controls: [{ role: "button", label: "Back" }, { role: "button", label: "Preview diff for Focus Mode" }],
        operation: { type: "screen_press", label: "Preview diff for Focus Mode" },
      },
      {
        text: "Press Tokyo Night", view: "settings", layer: "settings-os-themes",
        controls: [{ role: "button", label: "Back" }, { role: "option", label: "Tokyo Night" }],
        operation: { type: "screen_press", label: "Tokyo Night" },
      },
      {
        text: "Press Resize directions sheet", view: "maps", layer: "maps-directions",
        controls: [{ role: "button", label: "Resize directions sheet" }, { role: "button", label: "Back to place" }],
        operation: { type: "screen_press", label: "Resize directions sheet" },
      },
      {
        text: "Fill Input from with Step 1", view: "workflows", layer: "workflows-step-draft",
        controls: [{ role: "field", label: "Input from" }, { role: "field", label: "Prefix" }],
        operation: { type: "screen_fill", label: "Input from", value: "Step 1" },
      },
      {
        text: "Press Step 2", view: "workflows", layer: "workflows-step-input-options",
        controls: [{ role: "option", label: "Step 1" }, { role: "option", label: "Step 2" }],
        operation: { type: "screen_press", label: "Step 2" },
      },
      {
        text: "Press Compose text", view: "workflows", layer: "workflows-step-operation-options",
        controls: [{ role: "option", label: "Supplied text" }, { role: "option", label: "Compose text" }],
        operation: { type: "screen_press", label: "Compose text" },
      },
      {
        text: "Press Review workflow", view: "workflows", layer: "workflows-step-draft",
        controls: [{ role: "button", label: "Review workflow" }],
        operation: { type: "screen_press", label: "Review workflow" },
      },
      {
        text: "Press Cancel", view: "workflows", layer: "workflows-save-review",
        controls: [{ role: "button", label: "Cancel" }],
        operation: { type: "screen_press", label: "Cancel" },
      },
      {
        text: "Press Discard", view: "workflows", layer: "workflows-generated-draft",
        controls: [{ role: "button", label: "Discard" }],
        operation: { type: "screen_press", label: "Discard" },
      },
      {
        text: "Press Use draft", view: "workflows", layer: "workflows-generated-draft", ownerApproval: true,
        controls: [{ role: "button", label: "Discard" }, { role: "button", label: "Use draft", consequence: "destructive" }],
        operation: { type: "screen_press", label: "Use draft" },
      },
      {
        text: "Press Cancel", view: "workflows", layer: "workflows-drafting",
        controls: [{ role: "button", label: "Cancel" }],
        operation: { type: "screen_press", label: "Cancel" },
      },
      {
        text: "Press Save workflow", view: "workflows", layer: "workflows-save-review", ownerApproval: true,
        controls: [{ role: "button", label: "Cancel" }, { role: "button", label: "Save workflow", consequence: "outward" }],
        operation: { type: "screen_press", label: "Save workflow" },
      },
      {
        text: "Press Refresh list", view: "workflows", layer: "workflows-filters",
        controls: [{ role: "button", label: "Refresh list" }],
        operation: { type: "screen_press", label: "Refresh list" },
      },
      {
        text: "Press Retry workflows", view: "workflows", layer: "workflows-list",
        controls: [{ role: "button", label: "Retry workflows" }],
        operation: { type: "screen_press", label: "Retry workflows" },
      },
      {
        text: "Press Alternative 1", view: "maps", layer: "maps-directions",
        controls: [{ role: "toggle", label: "Alternative 1" }, { role: "toggle", label: "Alternative 2" }],
        operation: { type: "screen_press", label: "Alternative 1" },
      },
      {
        text: "Press Map credits", view: "maps", layer: "maps-browse",
        controls: [{ role: "button", label: "Map credits" }],
        operation: { type: "screen_press", label: "Map credits" },
      },
      {
        text: "Press Map credits", view: "maps", layer: "maps-credits",
        controls: [{ role: "button", label: "Map credits" }],
        operation: { type: "screen_press", label: "Map credits" },
      },
      {
        text: "Fill Issuer with Fixture Art Gallery", view: "wallet", layer: "wallet-add-pass",
        controls: [{ role: "field", label: "Issuer" }, { role: "field", label: "Subtitle" }],
        operation: { type: "screen_fill", label: "Issuer", value: "Fixture Art Gallery" },
      },
      {
        text: "Fill Subtitle with Synthetic afternoon visit", view: "wallet", layer: "wallet-add-pass",
        controls: [{ role: "field", label: "Subtitle" }],
        operation: { type: "screen_fill", label: "Subtitle", value: "Synthetic afternoon visit" },
      },
      {
        text: "Press Close pass", view: "wallet", layer: "wallet-pass-detail",
        controls: [{ role: "button", label: "Close pass" }],
        operation: { type: "screen_press", label: "Close pass" },
      },
      {
        text: "Press Receive", view: "wallet", layer: "wallet-sections",
        controls: [{ role: "button", label: "Receive" }],
        operation: { type: "screen_press", label: "Receive" },
      },
      {
        text: "Press Close receive", view: "wallet", layer: "wallet-receive",
        controls: [{ role: "button", label: "Close receive" }],
        operation: { type: "screen_press", label: "Close receive" },
      },
      {
        text: "Press Close transfer draft", view: "wallet", layer: "wallet-transfer-draft",
        controls: [{ role: "button", label: "Close transfer draft" }],
        operation: { type: "screen_press", label: "Close transfer draft" },
      },
      {
        text: "Press Retry map", view: "maps", layer: "maps-browse",
        controls: [{ role: "button", label: "Search" }, { role: "button", label: "Retry map" }],
        operation: { type: "screen_press", label: "Retry map" },
      },
      {
        text: "Press Retry", view: "workflows", layer: "workflows-run-details",
        controls: [{ role: "button", label: "Retry" }],
        operation: { type: "screen_press", label: "Retry" },
      },
      {
        text: "Press Close Clock", view: "workflows", layer: "workflows-clock-alarms",
        controls: [{ role: "button", label: "Close Clock" }],
        operation: { type: "screen_press", label: "Close Clock" },
      },
      {
        text: "Press Close", view: "inbox", layer: "inbox-attachment",
        controls: [{ role: "button", label: "Close" }],
        operation: { type: "screen_press", label: "Close" },
      },
      {
        text: "Press Load more", view: "inbox", layer: "inbox-list",
        controls: [{ role: "button", label: "Load more" }],
        operation: { type: "screen_press", label: "Load more" },
      },
      ...["Inbox", "Sent", "Archive"].map((label) => ({
        text: `Press ${label}`, view: "inbox", layer: "inbox-list",
        controls: [{ role: "toggle", label }], operation: { type: "screen_press", label },
      }) as const),
      {
        text: "Press Mail options", view: "inbox", layer: "inbox-list",
        controls: [{ role: "button", label: "Mail options" }], operation: { type: "screen_press", label: "Mail options" },
      },
      {
        text: "Press Refresh", view: "inbox", layer: "inbox-options",
        controls: [{ role: "button", label: "Refresh" }], operation: { type: "screen_press", label: "Refresh" },
      },
      {
        text: "Press Clear search", view: "inbox", layer: "inbox-search",
        controls: [{ role: "button", label: "Back to inbox" }, { role: "field", label: "Search mail" }, { role: "button", label: "Clear search" }],
        operation: { type: "screen_press", label: "Clear search" },
      },
      {
        text: "Press Try again", view: "telegram", layer: "telegram-list-unreachable",
        controls: [{ role: "button", label: "Try again" }], operation: { type: "screen_press", label: "Try again" },
      },
      {
        text: "Press Try again", view: "slack", layer: "slack-list-unreachable",
        controls: [{ role: "button", label: "Try again" }], operation: { type: "screen_press", label: "Try again" },
      },
      {
        text: "Press Reconnect", view: "notes", layer: "notes-list-unavailable",
        controls: [{ role: "button", label: "Reconnect" }], operation: { type: "screen_press", label: "Reconnect" },
      },
      {
        text: "Press Try again", view: "inbox", layer: "inbox-list-unreachable",
        controls: [{ role: "button", label: "Compose" }, { role: "button", label: "Try again" }],
        operation: { type: "screen_press", label: "Try again" },
      },
      {
        text: "Press Vibrate", view: "clock", layer: "clock-alarm-draft",
        controls: [{ role: "toggle", label: "Vibrate" }],
        operation: { type: "screen_press", label: "Vibrate" },
      },
      {
        text: "Press Close Alarm sound", view: "clock", layer: "clock-alarm-sound",
        controls: alarmSoundControls,
        operation: { type: "screen_press", label: "Close Alarm sound" },
      },
      {
        text: "Press Close Snooze duration", view: "clock", layer: "clock-alarm-snooze",
        controls: alarmSnoozeControls,
        operation: { type: "screen_press", label: "Close Snooze duration" },
      },
      {
        text: "Press More contacts", view: "contacts", layer: "contacts-list",
        controls: [{ role: "button", label: "More contacts" }],
        operation: { type: "screen_press", label: "More contacts" },
      },
      {
        text: "Press Retry", view: "contacts", layer: "contacts-list",
        controls: [{ role: "button", label: "Retry" }],
        operation: { type: "screen_press", label: "Retry" },
      },
      {
        text: "Press Retry", view: "calendar", layer: "calendar-day",
        controls: [{ role: "button", label: "Retry" }],
        operation: { type: "screen_press", label: "Retry" },
      },
      {
        text: "Press 10 min", view: "calendar", layer: "calendar-new-event",
        controls: [{ role: "toggle", label: "At start" }, { role: "toggle", label: "10 min" }, { role: "toggle", label: "1 hour" }],
        operation: { type: "screen_press", label: "10 min" },
      },
      {
        text: "Press Cancel selection", view: "files", layer: "files-selection",
        controls: [{ role: "button", label: "Cancel selection" }],
        operation: { type: "screen_press", label: "Cancel selection" },
      },
      {
        text: "Press Cancel", view: "files", layer: "files-copy-to",
        controls: [{ role: "button", label: "Cancel" }],
        operation: { type: "screen_press", label: "Cancel" },
      },
      {
        text: "Press Cancel", view: "files", layer: "files-move-to",
        controls: [{ role: "button", label: "Cancel" }],
        operation: { type: "screen_press", label: "Cancel" },
      },
      {
        text: "Press Refresh", view: "files", layer: "files-options",
        controls: [{ role: "button", label: "Refresh" }],
        operation: { type: "screen_press", label: "Refresh" },
      },
      {
        text: "Press Retry", view: "files", layer: "files-library",
        controls: [{ role: "button", label: "Retry" }],
        operation: { type: "screen_press", label: "Retry" },
      },
      {
        text: "Press Browse storage", view: "files", layer: "files-options",
        controls: [{ role: "button", label: "Browse storage" }],
        operation: { type: "screen_press", label: "Browse storage" },
      },
      {
        text: "Press Select", view: "files", layer: "files-options",
        controls: [{ role: "button", label: "Select" }],
        operation: { type: "screen_press", label: "Select" },
      },
      {
        text: "Press Cancel selection", view: "files", layer: "files-selection-empty",
        controls: emptyFileControls,
        operation: { type: "screen_press", label: "Cancel selection" },
      },
      {
        text: "Press Select all", view: "files", layer: "files-selection-empty",
        controls: emptyFileControls,
        operation: { type: "screen_press", label: "Select all" },
      },
      {
        text: "Press Cancel selection", view: "files", layer: "files-selection-single",
        controls: singleFileControls,
        operation: { type: "screen_press", label: "Cancel selection" },
      },
      {
        text: "Press Rename", view: "files", layer: "files-selection-single",
        controls: singleFileControls,
        operation: { type: "screen_press", label: "Rename" },
      },
      {
        text: "Press Details", view: "files", layer: "files-selection-single",
        controls: singleFileControls,
        operation: { type: "screen_press", label: "Details" },
      },
      {
        text: "Press Close details", view: "files", layer: "files-selection-details",
        controls: [{ role: "button", label: "Close details" }],
        operation: { type: "screen_press", label: "Close details" },
      },
      {
        text: "Press Cancel", view: "files", layer: "files-trash-item",
        controls: [{ role: "button", label: "Cancel" }],
        operation: { type: "screen_press", label: "Cancel" },
      },
      {
        text: "Press Cancel", view: "files", layer: "files-trash-empty-review",
        controls: [{ role: "button", label: "Cancel" }],
        operation: { type: "screen_press", label: "Cancel" },
      },
      {
        text: "Press Cancel", view: "files", layer: "files-trash-delete-review",
        controls: [{ role: "button", label: "Cancel" }],
        operation: { type: "screen_press", label: "Cancel" },
      },
      ...["Fill the Name with Weekend plans", "Fill Name with Weekend plans", "Fill the Name field with Weekend plans"].map((text) => ({
        text, view: "files", layer: "files-destination-folder-draft",
        controls: [{ role: "field", label: "Name" }, { role: "button", label: "Cancel" }],
        operation: { type: "screen_fill", label: "Name", value: "Weekend plans" },
      } as const)),
      {
        text: "Press Cancel", view: "files", layer: "files-destination-folder-draft",
        controls: [{ role: "field", label: "Name" }, { role: "button", label: "Cancel" }],
        operation: { type: "screen_press", label: "Cancel" },
      },
      {
        text: "Press Searchable PDF", view: "files", layer: "files-scan-document",
        controls: [{ role: "button", label: "Searchable PDF" }],
        operation: { type: "screen_press", label: "Searchable PDF" },
      },
      {
        text: "Fill Page 2 line 7 with Corrected text", view: "files", layer: "files-scan-searchable-review",
        controls: [{ role: "button", label: "Cancel searchable PDF" }, { role: "field", label: "Page 2 line 7" }],
        operation: { type: "screen_fill", label: "Page 2 line 7", value: "Corrected text" },
      },
      {
        text: "Press Clear filter", view: "photos", layer: "photos-sections",
        controls: [{ role: "button", label: "Clear filter" }],
        operation: { type: "screen_press", label: "Clear filter" },
      },
      {
        text: "Press Add to album", view: "photos", layer: "photos-selected-items",
        controls: selectedPhotoControls,
        operation: { type: "screen_press", label: "Add to album" },
      },
      {
        text: "Press Cancel selection", view: "photos", layer: "photos-selected-items",
        controls: selectedPhotoControls,
        operation: { type: "screen_press", label: "Cancel selection" },
      },
      {
        text: "Press Cancel", view: "photos", layer: "photos-add-to-album",
        controls: [{ role: "button", label: "Cancel" }],
        operation: { type: "screen_press", label: "Cancel" },
      },
      {
        text: "Press Chat options", view: "telegram", layer: "telegram-chat",
        controls: [{ role: "button", label: "Chat options" }],
        operation: { type: "screen_press", label: "Chat options" },
      },
      {
        text: "Fill Search Slack with fixture roadmap", view: "slack", layer: "slack-sections",
        controls: [{ role: "field", label: "Search Slack" }, { role: "tab", label: "Channels" }],
        operation: { type: "screen_fill", label: "Search Slack", value: "fixture roadmap" },
      },
      {
        text: "Press Clear search", view: "slack", layer: "slack-sections",
        controls: [{ role: "field", label: "Search Slack" }, { role: "button", label: "Clear search" }],
        operation: { type: "screen_press", label: "Clear search" },
      },
      {
        text: "Press Search in chat", view: "telegram", layer: "telegram-chat-options",
        controls: [{ role: "button", label: "Search in chat" }],
        operation: { type: "screen_press", label: "Search in chat" },
      },
      {
        text: "Fill Search in chat with project handoff", view: "telegram", layer: "telegram-chat-search",
        controls: [{ role: "field", label: "Search in chat" }, { role: "button", label: "Close chat search" }],
        operation: { type: "screen_fill", label: "Search in chat", value: "project handoff" },
      },
      {
        text: "Press Clear chat search", view: "telegram", layer: "telegram-chat-search",
        controls: [{ role: "field", label: "Search in chat" }, { role: "button", label: "Clear chat search" }, { role: "button", label: "Close chat search" }],
        operation: { type: "screen_press", label: "Clear chat search" },
      },
      {
        text: "Fill Search Telegram with project handoff", view: "telegram", layer: "telegram-chat-filters",
        controls: [{ role: "field", label: "Search Telegram" }, { role: "tab", label: "Unread" }],
        operation: { type: "screen_fill", label: "Search Telegram", value: "project handoff" },
      },
      {
        text: "Press Clear search", view: "telegram", layer: "telegram-chat-filters",
        controls: [{ role: "field", label: "Search Telegram" }, { role: "button", label: "Clear search" }, { role: "tab", label: "Unread" }],
        operation: { type: "screen_press", label: "Clear search" },
      },
      {
        text: "Press Load more", view: "telegram", layer: "telegram-chat-filters",
        controls: [{ role: "field", label: "Search Telegram" }, { role: "button", label: "Load more" }, { role: "tab", label: "Unread" }],
        operation: { type: "screen_press", label: "Load more" },
      },
      {
        text: "Press New chat", view: "telegram", layer: "telegram-chat-filters",
        controls: [{ role: "button", label: "New chat" }, { role: "field", label: "Search Telegram" }],
        operation: { type: "screen_press", label: "New chat" },
      },
      {
        text: `Fill Username or phone number with ${phone}`, view: "telegram", layer: "telegram-new-chat",
        controls: [{ role: "button", label: "Close new chat" }, { role: "field", label: "Username or phone number" }],
        operation: { type: "screen_fill", label: "Username or phone number", value: phone },
      },
      {
        text: "Press Close new chat", view: "telegram", layer: "telegram-new-chat",
        controls: [{ role: "button", label: "Close new chat" }, { role: "field", label: "Username or phone number" }],
        operation: { type: "screen_press", label: "Close new chat" },
      },
      {
        text: "Press Close profile", view: "telegram", layer: "telegram-profile",
        controls: [{ role: "button", label: "Close profile" }],
        operation: { type: "screen_press", label: "Close profile" },
      },
      {
        text: "Press Close file", view: "telegram", layer: "telegram-file",
        controls: [{ role: "button", label: "Close file" }],
        operation: { type: "screen_press", label: "Close file" },
      },
      {
        text: "Press Close chat search", view: "telegram", layer: "telegram-chat-search",
        controls: [{ role: "field", label: "Search in chat" }, { role: "button", label: "Close chat search" }],
        operation: { type: "screen_press", label: "Close chat search" },
      },
      {
        text: "Press 20m", view: "clock", layer: "Snooze duration",
        controls: [{ role: "option", label: "10m" }, { role: "option", label: "20m" }, { role: "option", label: "30m" }],
        operation: { type: "screen_press", label: "20m" },
      },
      {
        text: "Fill Search your notes with Tokyo + Paris", view: "notes", layer: "notes-list",
        controls: [{ role: "field", label: "Search your notes" }],
        operation: { type: "screen_fill", label: "Search your notes", value: "Tokyo + Paris" },
      },
      {
        text: `Fill Phone with ${phone}`, view: "phone", layer: "phone-new-contact",
        controls: [{ role: "field", label: "Name" }, { role: "field", label: "Phone" }, { role: "button", label: "Cancel" }],
        operation: { type: "screen_fill", label: "Phone", value: phone },
      },
      {
        text: "Press Play video", view: "photos", layer: "photos-clip-viewer",
        controls: [{ role: "button", label: "Play video" }],
        operation: { type: "screen_press", label: "Play video" },
      },
      {
        text: "Press Pause video", view: "photos", layer: "photos-clip-viewer",
        controls: [{ role: "button", label: "Pause video" }],
        operation: { type: "screen_press", label: "Pause video" },
      },
      {
        text: "Press New message", view: "messages", layer: "messages-list",
        controls: [{ role: "button", label: "Search messages" }, { role: "button", label: "New message" }],
        operation: { type: "screen_press", label: "New message" },
      },
      {
        text: `Fill To with ${phone}`, view: "messages", layer: "messages-new",
        controls: [{ role: "button", label: "Back" }, { role: "field", label: "To" }],
        operation: { type: "screen_fill", label: "To", value: phone },
      },
      {
        text: `Fill To with ${compactPhone}`, view: "messages", layer: "messages-new",
        controls: [{ role: "button", label: "Back" }, { role: "field", label: "To" }],
        operation: { type: "screen_fill", label: "To", value: compactPhone },
      },
      {
        text: "Press Back", view: "messages", layer: "messages-new",
        controls: [{ role: "button", label: "Back" }, { role: "field", label: "To" }],
        operation: { type: "screen_press", label: "Back" },
      },
      {
        text: "Press Preview trim", view: "photos", layer: "photos-clip-editor",
        controls: [{ role: "button", label: "Preview trim" }],
        operation: { type: "screen_press", label: "Preview trim" },
      },
      {
        text: "Press Close video editor", view: "photos", layer: "photos-clip-editor",
        controls: [{ role: "button", label: "Close video editor" }],
        operation: { type: "screen_press", label: "Close video editor" },
      },
      {
        text: "Press Pause preview", view: "photos", layer: "photos-clip-editor",
        controls: [{ role: "button", label: "Pause preview" }],
        operation: { type: "screen_press", label: "Pause preview" },
      },
      {
        text: "Press More", view: "notes", layer: "notes-linked-note",
        controls: [{ role: "button", label: "Back to notes" }, { role: "button", label: "More" }],
        operation: { type: "screen_press", label: "More" },
      },
      {
        text: "Press More", view: "notes", layer: "notes-voice-note",
        controls: [{ role: "button", label: "Back to notes" }, { role: "button", label: "More" }],
        operation: { type: "screen_press", label: "More" },
      },
      {
        text: "Press Back to notes", view: "notes", layer: "notes-linked-note",
        controls: [{ role: "button", label: "Back to notes" }],
        operation: { type: "screen_press", label: "Back to notes" },
      },
      {
        text: "Press Back to notes", view: "notes", layer: "notes-voice-note",
        controls: [{ role: "button", label: "Back to notes" }],
        operation: { type: "screen_press", label: "Back to notes" },
      },
      {
        text: "Press Play recording", view: "notes", layer: "notes-voice-note",
        controls: [{ role: "button", label: "Back to notes" }, { role: "button", label: "More" }, { role: "button", label: "Play recording" }],
        operation: { type: "screen_press", label: "Play recording" },
      },
      {
        text: "Press More", view: "notes", layer: "notes-editor",
        controls: [
          { role: "button", label: "Back to notes", consequence: "destructive" },
          { role: "button", label: "More" },
          { role: "field", label: "Title", consequence: "outward" },
          { role: "field", label: "Note", consequence: "outward" },
        ],
        operation: { type: "screen_press", label: "More" },
      },
      {
        text: "Press Select", view: "notes", layer: "notes-options",
        controls: [{ role: "button", label: "Select" }, { role: "button", label: "Recently deleted" }, { role: "button", label: "New folder" }],
        operation: { type: "screen_press", label: "Select" },
      },
      {
        text: "Fill New item with Pick up peaches", view: "notes", layer: "notes-checklist-draft",
        controls: [{ role: "button", label: "More" }, { role: "field", label: "New item" }],
        operation: { type: "screen_fill", label: "New item", value: "Pick up peaches" },
      },
      {
        text: "Press More", view: "notes", layer: "notes-checklist-draft",
        controls: [{ role: "button", label: "More" }, { role: "field", label: "New item" }],
        operation: { type: "screen_press", label: "More" },
      },
      {
        text: "Press Close share", view: "notes", layer: "notes-share",
        controls: [{ role: "button", label: "Close share" }],
        operation: { type: "screen_press", label: "Close share" },
      },
      {
        text: "Press Stop recording playback", view: "notes", layer: "notes-voice-playback",
        controls: [{ role: "button", label: "Stop recording playback" }],
        operation: { type: "screen_press", label: "Stop recording playback" },
      },
      {
        text: "Press Done", view: "notes", layer: "notes-selection-empty",
        controls: [{ role: "button", label: "Done" }],
        operation: { type: "screen_press", label: "Done" },
      },
      {
        text: "Press Done", view: "notes", layer: "notes-selection",
        controls: [{ role: "button", label: "Done" }],
        operation: { type: "screen_press", label: "Done" },
      },
      {
        text: "Press Clear filter", view: "notes", layer: "notes-list",
        controls: [{ role: "button", label: "Notes options" }, { role: "button", label: "Clear filter" }],
        operation: { type: "screen_press", label: "Clear filter" },
      },
      {
        text: `Fill Search your notes with ${email}`, view: "notes", layer: "notes-list",
        controls: [{ role: "field", label: "Search your notes" }],
        operation: { type: "screen_fill", label: "Search your notes", value: email },
      },
      {
        text: `Fill To with ${recipient}`, view: "inbox", layer: "inbox-compose", title: "Compose email", ownerApproval: true,
        controls: [
          { role: "button", label: "Back from draft" }, { role: "field", label: "To", consequence: "outward" },
          { role: "button", label: "Cc and Bcc" }, { role: "field", label: "Subject" }, { role: "field", label: "Message" },
        ],
        operation: { type: "screen_fill", label: "To", value: recipient },
      },
      {
        text: "Type maya@lumen.example into Cc", view: "inbox", layer: "inbox-reply", title: "Reply", ownerApproval: true,
        controls: [
          { role: "field", label: "To", consequence: "outward" }, { role: "button", label: "Cc and Bcc" },
          { role: "field", label: "Cc", consequence: "outward" }, { role: "field", label: "Bcc", consequence: "outward" },
          { role: "field", label: "Subject", consequence: "destructive" }, { role: "field", label: "Message", consequence: "destructive" },
        ],
        operation: { type: "screen_fill", label: "Cc", value: "maya@lumen.example" },
      },
      {
        text: `Fill Bcc with ${recipient}`, view: "inbox", layer: "inbox-reply-all", title: "Reply all", ownerApproval: true,
        controls: [
          { role: "field", label: "To", consequence: "outward" }, { role: "button", label: "Cc and Bcc" },
          { role: "field", label: "Cc", consequence: "outward" }, { role: "field", label: "Bcc", consequence: "outward" },
          { role: "field", label: "Subject", consequence: "destructive" }, { role: "field", label: "Message", consequence: "destructive" },
        ],
        operation: { type: "screen_fill", label: "Bcc", value: recipient },
      },
    ] as const;
    const inferredExactRequests: { readonly text: string; readonly op: string }[] = [];
    const exactModelTraffic: { readonly op: string; readonly roles: readonly string[]; readonly tools: readonly string[]; readonly localReceipt: boolean }[] = [];
    const contactWitnesses: { rules: string; request: string; transcript: string }[] = [];
    const replyRequest = "Name one autumn fruit in a single word.";
    const replyPrompts: string[][] = [];
    let shortAnswer = false;
    const menuQuestion = "What menu is in front of this Files preview";
    const browserMenuQuestion = "What menu is in front of this Browser screen";
    const controlsQuestion = "What controls are visible?";
    const visibleQuestion = "What can you see on this screen?";
    const shortScreenQuestion = "What is on screen?";
    const screenWithoutArticle = "What do you see on screen?";
    const controlsWithoutArticle = "What controls are visible on screen?";
    const inferredScreenAnswers: string[] = [];
    const firefoxToolResult = Schema.fromJsonString(Schema.Struct({ data: Schema.Struct({
      status: Schema.Literal("done"), opId: Schema.Int, postSnapshotId: Schema.Int, pressAccepted: Schema.Literal(true),
    }) }));
    let repeating: (typeof exactScreenRequests)[number] | undefined;
    let toolDispatched = false;
    let firefoxSnapshotId: number | undefined;
    const firefoxPackage = "org.mozilla.firefox";
    const firefoxNode = "w1_n0";
    const firefoxRequest = "Click More information in Firefox.";
    const firefoxToolOffers: boolean[] = [];
    let expectedFirefox: { readonly opId: number; readonly postSnapshotId: number } | undefined;

    let loadedModelId: string | null = null;
    const mockUdsServer = net.createServer((conn) => {
      let buf = "";
      conn.on("error", () => {});
      conn.setEncoding("utf8");
      conn.on("data", (chunk: string) => {
        buf += chunk;
        for (let idx = buf.indexOf("\n"); idx >= 0; idx = buf.indexOf("\n")) {
          const line = buf.slice(0, idx).trim();
          buf = buf.slice(idx + 1);
          if (line === "") continue;
          const req = JSON.parse(line) as {
            id?: string;
            op?: string;
            modelId?: string;
            messages?: {
              role?: string; content?: string; name?: string; toolCallId?: string; tool_call_id?: string;
              tool_calls?: { id?: string; function?: { name?: string } }[];
            }[];
            tools?: { function?: { name?: string } }[];
          };
          const id = req.id ?? "";
          const op = req.op ?? "";
          observedOps.push(op);

          if (op === "status") {
            conn.write(`${JSON.stringify({ id, ok: true, engineAvailable: true, loaded: loadedModelId !== null, loadedModelId })}\n`);
            continue;
          }
          if (op === "load" || op === "unload") {
            loadedModelId = op === "load" ? req.modelId ?? null : null;
            conn.write(`${JSON.stringify({ id, ok: true, modelId: req.modelId, loaded: loadedModelId !== null })}\n`);
            continue;
          }
          if (op === "generate" || op === "generate_stream") {
            const subject = req.messages?.findLast(({ role }) => role === "user")?.content ?? "";
            const screenQuestion = [menuQuestion, browserMenuQuestion, "What menu is open?", controlsQuestion, visibleQuestion,
              shortScreenQuestion, screenWithoutArticle, controlsWithoutArticle].find((question) => subject.startsWith(question));
            if (screenQuestion !== undefined) inferredScreenAnswers.push(screenQuestion);
            const canPropose = req.tools?.some((tool) => tool.function?.name === "PROPOSE_DEVICE_ACTION") === true;
            if (repeating !== undefined) {
              exactModelTraffic.push({
                op,
                roles: (req.messages ?? []).map((message) => message.role ?? ""),
                tools: (req.tools ?? []).map((tool) => tool.function?.name ?? ""),
                localReceipt: (req.messages ?? []).some((message) => (message.toolCallId ?? message.tool_call_id ?? "").startsWith("call_local_screen_")),
              });
            }
            if (repeating !== undefined && (op === "generate_stream" || canPropose)) {
              inferredExactRequests.push({ text: repeating.text, op });
              if (canPropose) {
                conn.write(`${JSON.stringify({
                  id, event: "done", ok: true, text: "",
                  toolCalls: [{ name: "PROPOSE_DEVICE_ACTION", arguments: { cue: "", operation: repeating.operation } }],
                  finishReason: "tool_calls",
                })}\n`);
                continue;
              }
            }
            if (subject.startsWith("What contact formats are")) {
              const messages = req.messages ?? [];
              contactWitnesses.push({
                rules: messages.filter((m) => m.role === "system").map((m) => m.content).join("\n"),
                request: subject,
                transcript: messages.map((m) => m.content).join("\n"),
              });
            }
            const asksForFirefox = subject.startsWith(firefoxRequest);
            const canControl = req.tools?.some((tool) => tool.function?.name === "DEVICE_CONTROL") === true;
            if (asksForFirefox) firefoxToolOffers.push(canControl);
            if (asksForFirefox && canControl && !toolDispatched && firefoxSnapshotId !== undefined) {
              toolDispatched = true;
              const args = { op: { type: "ui_click", snapshotId: firefoxSnapshotId, expectedPackage: firefoxPackage, nodeId: firefoxNode } };
              const gemmaToolRaw = `<|channel>thought\n<|tool_call>call:DEVICE_CONTROL{}<tool_call|><channel|><|tool_call>call:DEVICE_CONTROL${JSON.stringify(args)}<tool_call|><turn|>`;
              if (op === "generate_stream") {
                conn.write(`${JSON.stringify({ id, event: "done", ok: true, text: gemmaToolRaw, finishReason: "stop", usage: { promptTokens: 48, completionTokens: 20, totalTokens: 68 } })}\n`);
              } else {
                conn.write(`${JSON.stringify({ id, ok: true, text: gemmaToolRaw, finishReason: "stop", usage: { promptTokens: 48, completionTokens: 20, totalTokens: 68 } })}\n`);
              }
              continue;
            }
            const callId = req.messages?.findLast((message) => message.role === "assistant"
              && message.tool_calls?.some((call) => call.function?.name === "DEVICE_CONTROL"))?.tool_calls
              ?.find((call) => call.function?.name === "DEVICE_CONTROL")?.id;
            const tool = callId === undefined ? undefined : req.messages?.findLast((message) => message.role === "tool"
              && message.name === "DEVICE_CONTROL" && (message.toolCallId ?? message.tool_call_id) === callId);
            const receipt = Schema.decodeUnknownOption(firefoxToolResult)(tool?.content);
            const completedClick = expectedFirefox !== undefined && receipt._tag === "Some"
              && receipt.value.data.opId === expectedFirefox.opId && receipt.value.data.postSnapshotId === expectedFirefox.postSnapshotId;
            if (shortAnswer && op === "generate_stream") {
              replyPrompts.push((req.messages ?? []).map((message) => message.content ?? ""));
            }
            const replyText = shortAnswer && op === "generate_stream"
              ? (replyPrompts.length === 1 ? "apple" : "[answer] apple")
              : completedClick
              ? "[answer] I clicked More information in Firefox completely offline."
              : "[answer] Hello from on-device Gemma 4 without any cloud sign-in.";
            if (op === "generate_stream") {
              const midpoint = Math.floor(replyText.length / 2);
              conn.write(`${JSON.stringify({ id, event: "delta", text: replyText.slice(0, midpoint) })}\n`);
              conn.write(`${JSON.stringify({ id, event: "delta", text: replyText.slice(midpoint) })}\n`);
              conn.write(`${JSON.stringify({ id, event: "done", ok: true, text: replyText, toolCalls: [], finishReason: "stop", usage: { promptTokens: 32, completionTokens: 14, totalTokens: 46 } })}\n`);
            } else {
              conn.write(`${JSON.stringify({ id, ok: true, text: replyText, toolCalls: [], finishReason: "stop", usage: { promptTokens: 32, completionTokens: 14, totalTokens: 46 } })}\n`);
            }
          }
        }
      });
    });

    await new Promise<void>((resolve) => mockUdsServer.listen(localLlmSocket, resolve));
    const launchFile = writeOfflineLaunchDocument(stateDir, {
      ALPHA_AI_MODE: "local",
      ALPHA_LOCAL_MODEL: "gemma-4-e2b-it-q4",
      ALPHA_LOCAL_LLM_SOCKET: localLlmSocket,
    });
    const agent = startOfflineLocalAgent(stateDir, launchFile, preload);

    try {
      await waitForReady(agent);

      const scope = await agentCall(agent, "GET", "/api/alpha-runtime/scope");
      expect(scope.status).toBe(200);
      expect(scope.body).toMatchObject({ userId: "local", organizationId: "device" });

      const catalog = await agentCall(agent, "GET", "/api/alpha/local-llm/catalog");
      expect(catalog.status).toBe(200);
      const catalogBody = catalog.body as { readonly defaultModelId: string; readonly models: readonly { readonly id: string; readonly license: string }[] };
      expect(catalogBody.defaultModelId).toBe("gemma-4-e2b-it-q4");
      expect(catalogBody.models.some((m) => m.id === "gemma-4-e2b-it-q4" && m.license === "Apache-2.0")).toBe(true);
      expect(catalogBody.models.some((m) => m.id === "qwen3.5-4b-q4" && m.license === "Apache-2.0")).toBe(true);

      const statusBefore = await agentCall(agent, "GET", "/api/alpha/local-llm/status");
      expect(statusBefore.status).toBe(200);
      expect(statusBefore.body).toMatchObject({
        mode: "local",
        activeModelId: "gemma-4-e2b-it-q4",
        transport: "uds",
        engineReady: true,
        localScopeActive: true,
      });

      const activated = await agentCall(agent, "POST", "/api/alpha/local-llm/activate", { modelId: "gemma-4-e2b-it-q4" });
      expect(activated.status).toBe(200);
      expect(activated.body).toMatchObject({ ok: true, activeModelId: "gemma-4-e2b-it-q4", activeStatus: "ready" });
      expect(observedOps).toContain("load");

      const modeRes = await agentCall(agent, "POST", "/api/alpha/local-llm/mode", { mode: "local", modelId: "gemma-4-e2b-it-q4" });
      expect(modeRes.status).toBe(200);
      expect(modeRes.body).toMatchObject({ ok: true, mode: "local", activeModelId: "gemma-4-e2b-it-q4" });

      const deleteModel = async () => {
        const deleted = await agentCall(agent, "POST", "/api/alpha/local-llm/delete", { modelId: "gemma-4-e2b-it-q4" });
        expect(deleted.status).toBe(200);
        expect(deleted.body).toMatchObject({ ok: true, deletedModelId: "gemma-4-e2b-it-q4" });
        expect(observedOps).toContain("unload");
      };

      const created = await agentCall(agent, "POST", "/api/conversations", { title: "Offline Gemma 4" });
      expect(created.status).toBe(201);
      const conversationId = ((created.body as { conversation?: { id?: string } }).conversation?.id) ?? "";
      expect(conversationId).not.toBe("");

      const streamed = await agentStream(agent, `/api/conversations/${conversationId}/messages/stream`, {
        text: "Say hello offline.",
      });
      expect(streamed.status).toBe(200);
      expect(streamed.sseText).toContain("Hello from on-device Gemma 4 without any cloud sign-in.");

      const menuAnswer = await agentStream(agent, `/api/conversations/${conversationId}/messages/stream`, {
        text: menuQuestion,
        metadata: encodeTurnContext({
          observation: { view: "files", revision: 1, sensitive: false },
          screen: { view: "files", layer: "files-preview-options", revision: 1, controls: [], text: "File actions", truncated: false },
        }, { optionalFields: true }),
      });
      expect(menuAnswer.status).toBe(200);
      expect(menuAnswer.sseText).toContain("File actions is open.");
      expect(inferredScreenAnswers).toEqual([]);

      const offered = await agentCall(agent, "GET", "/api/client-devices/capabilities");
      expect(offered.status).toBe(200);
      const { agentId, deviceActions } = Schema.decodeUnknownSync(Schema.Struct({
        agentId: Schema.NonEmptyString,
        deviceActions: Schema.Struct({ capabilities: Schema.Array(Schema.String) }),
      }))(offered.body);
      const capability = "screen.control.v1";
      expect(deviceActions.capabilities).toContain(capability);
      const deviceHeaders = {
        "x-eliza-device-id": agentId, "x-eliza-device-key": randomBytes(32).toString("hex"),
        [capabilitiesHeader]: capability,
      };
      const registration = await agentCall(agent, "POST", "/api/client-devices/register", {
        label: "Test phone", capabilities: [capability],
      }, deviceHeaders);
      expect(registration.status).toBe(200);
      const identity = await agentCall(agent, "GET", "/api/client-devices/context", undefined, deviceHeaders);
      expect(identity.status).toBe(200);
      const { enrollmentId } = Schema.decodeUnknownSync(Schema.Struct({ enrollmentId: Schema.NonEmptyString }))(identity.body);
      const controlsAnswer = await agentStream(agent, `/api/conversations/${conversationId}/messages/stream`, {
        text: controlsQuestion,
        metadata: encodeTurnContext({
          observation: { view: "notes", revision: 2, sensitive: false },
          screen: { view: "notes", layer: "notes-list", revision: 2, controls: [
            { role: "button", label: "New note" }, { role: "field", label: "Search your notes", value: "Private fixture value" },
          ], text: "", truncated: false },
        }, { optionalFields: true }),
      }, deviceHeaders);
      expect(controlsAnswer.status).toBe(200);
      expect(controlsAnswer.sseText).toContain("In Notes, I can see New note and Search your notes.");
      expect(controlsAnswer.sseText).not.toContain("Private fixture value");

      const singleWord = await agentCall(agent, "POST", "/api/conversations", { title: "Brief reply" }, deviceHeaders);
      const briefId = Schema.decodeUnknownSync(Schema.Struct({ conversation: Schema.Struct({ id: Schema.NonEmptyString }) }))(singleWord.body).conversation.id;
      shortAnswer = true;
      const brief = await agentStream(agent, `/api/conversations/${briefId}/messages/stream`, {
        text: replyRequest,
        metadata: encodeTurnContext({
          observation: { view: "settings", revision: 1, sensitive: false },
          screen: { view: "settings", layer: "settings-os-hub", revision: 1, controls: [
            { role: "button", label: "Local AI" }, { role: "button", label: "Voice" },
          ], text: "Settings ".repeat(100), truncated: false },
        }, { optionalFields: true }),
      }, deviceHeaders);
      shortAnswer = false;
      expect(brief.status).toBe(200);
      expect(await readReplyStream(Readable.from([Buffer.from(brief.sseText)]))).toMatchObject({ kind: "Done", text: "apple" });
      expect(replyPrompts).toHaveLength(2);
      for (const [rules, request] of replyPrompts) {
        expect(rules).toContain("[answer]");
        expect(request).not.toContain("Current contact reference kinds:");
        expect(rules).not.toContain(replyRequest);
        expect(request.startsWith(replyRequest)).toBe(true);
      }

      const witness = await agentStream(agent, `/api/conversations/${conversationId}/messages/stream`, {
        text: `What contact formats are ${phone} and ${email}?`,
      }, deviceHeaders);
      expect(witness.status).toBe(200);
      expect(contactWitnesses.length).toBeGreaterThan(0);
      for (const { rules, request, transcript } of contactWitnesses) {
        expect(rules).not.toContain("do not disclose or echo");
        expect(request).toContain("do not disclose or echo");
        expect(request).toContain("keep all existing approval requirements");
        expect(request).toMatch(/What contact formats are __ELIZA_CONTACT_[\da-f]+_\d+__ and __ELIZA_CONTACT_[\da-f]+_\d+__\?/u);
        expect(request).toContain("Current contact reference kinds:");
        expect(request).toContain(": phone");
        expect(request).toContain(": email");
        expect(transcript).not.toContain(phone);
        expect(transcript).not.toContain(email);
      }

      const visibleScreens = [
        { view: "calendar", layer: "calendar-calendars", title: "Calendars", button: "Close calendars",
          reply: "Calendars is open in Calendar. I can see Close calendars." },
        { view: "calendar", layer: "Calendars", title: "Calendars", button: "Close calendars",
          reply: "Calendars is open in Calendar. I can see Close calendars." },
        { view: "calendar", layer: "calendar-event-actions", title: "Event actions", button: "Edit event",
          question: "What menu is open?", reply: "Event actions is open." },
        { view: "calendar", layer: "calendar-event-actions", title: "Private event title", button: "Edit event",
          question: "What menu is open?", reply: "The current view is Calendar. The menu title is unavailable." },
        { view: "calendar", layer: "calendar-event-changed", title: "Event changed",
          reply: "The screen says “Event changed”." },
        { view: "calendar", layer: "calendar-event-changed", title: "Event changed\nPrivate meeting",
          reply: "The current view is Calendar." },
        { view: "wallet", layer: "wallet-add-pass", title: "Add to Passes", button: "Close add pass", field: "Pass title",
          question: screenWithoutArticle,
          reply: "Add to Passes is open in Wallet. I can see Close add pass and Pass title." },
        { view: "wallet", layer: "wallet-add-pass", title: "Add to Passes",
          reply: "Add to Passes is open in Wallet." },
        { view: "wallet", layer: "wallet-add-pass", title: "Private pass title fixture",
          question: controlsWithoutArticle,
          reply: "The current view is Wallet." },
        { view: "wallet", layer: "wallet-pass-detail", title: "Pass details", button: "Close pass",
          reply: "Pass details is open in Wallet. I can see Close pass." },
        { view: "wallet", layer: "wallet-receive", title: "Receive", button: "Close receive",
          reply: "Receive is open in Wallet. I can see Close receive." },
        { view: "wallet", layer: "wallet-transfer-draft", title: "Send", button: "Close transfer draft",
          reply: "Send is open in Wallet. I can see Close transfer draft." },
        { view: "settings", layer: "settings-os-notifications", title: "Notifications", button: "Back",
          options: [{ role: "toggle" as const, label: "Notification summaries", value: "on" },
            { role: "toggle" as const, label: "Smart bundles", value: "off" },
            { role: "option" as const, label: "On-device Gemma only", value: "selected" }],
          reply: "Notifications is open in Settings. I can see Back, Notification summaries (on), Smart bundles (off), and On-device Gemma only (selected)." },
        { view: "settings", layer: "settings-os-themes", title: "Themes & navigation", button: "Back",
          options: [{ role: "option" as const, label: "Material You", value: "selected" }, { role: "option" as const, label: "Tokyo Night" }],
          reply: "Themes & navigation is open in Settings. I can see Back, Material You (selected), and Tokyo Night (not selected)." },
        { view: "settings", layer: "settings-os-themes", title: "Themes & navigation", button: "Back",
          options: [{ role: "option" as const, label: "Stock Android gestures", value: "selected" }],
          reply: "Themes & navigation is open in Settings. I can see Back and Stock Android gestures (selected)." },
        { view: "settings", layer: "settings-os-phone-use", title: "Phone Use", button: "Back",
          options: [{ role: "toggle" as const, disabled: true as const, label: "Accessibility fallback", value: "off" },
            { role: "option" as const, disabled: true as const, label: "Foreground display", value: "selected" }],
          reply: "Phone Use is open in Settings. I can see Back, Accessibility fallback (off, owner control), and Foreground display (selected, owner control)." },
        { view: "settings", layer: "settings-os-focus-preview", title: "Preview: Focus Mode", button: "Cancel",
          reply: "Preview: Focus Mode is open in Settings. I can see Cancel." },
        { view: "settings", layer: "settings-os-recording-preview", title: "Preview: Recording Mode", button: "Cancel",
          reply: "Preview: Recording Mode is open in Settings. I can see Cancel." },
        { view: "settings", layer: "settings-os-sandboxed-play", title: "Sandboxed Play", button: "Back",
          options: [{ role: "button" as const, disabled: true as const, label: "Install Play services" }],
          reply: "Sandboxed Play is open in Settings. I can see Back and Install Play services (owner control)." },
        { view: "settings", layer: "settings-os-sandboxed-play", title: "Sandboxed Play", button: "Back",
          options: [{ role: "button" as const, disabled: true as const, label: "Removing…" }],
          reply: "Sandboxed Play is open in Settings. I can see Back and Removing…" },
        { view: "settings", layer: "settings-os-sandboxed-play", title: "Sandboxed Play", button: "Back",
          options: [{ role: "button" as const, disabled: true as const, label: "Installed in /data/app" },
            { role: "button" as const, disabled: true as const, label: "Remove" }],
          reply: "Sandboxed Play is open in Settings. I can see Back, Installed in /data/app, and Remove (owner control)." },
        { view: "browser", layer: "browser-menu", title: "Browser menu", button: "Close menu",
          reply: "Browser menu is open in Browser. I can see Close menu." },
        { view: "browser", layer: "browser-menu", title: "Browser menu", button: "Close menu", question: browserMenuQuestion,
          reply: "Browser menu is open." },
        { view: "browser", layer: "browser-menu", title: "Private browser title", button: "Close menu", question: browserMenuQuestion,
          reply: "The current view is Browser. The menu title is unavailable." },
        { view: "browser", layer: "browser-address", title: "Edit address", button: "Cancel editing",
          reply: "Edit address is open in Browser. I can see Cancel editing." },
        { view: "browser", layer: "browser-failed", title: "Page unavailable", button: "Edit address",
          reply: "The page didn’t load in Browser. I can see Edit address." },
        { view: "browser", layer: "browser-failed", title: "Private site title", button: "Edit address",
          reply: "In Browser, I can see Edit address." },
        { view: "browser", layer: "browser-loaded-address", title: "Edit address", button: "Cancel editing",
          reply: "Edit address is open in Browser. I can see Cancel editing." },
        { view: "browser", layer: "browser-switcher", title: "Tabs", button: "Back to page",
          reply: "Tabs is open in Browser. I can see Back to page." },
        { view: "browser", layer: "browser-library", title: "Browser library", button: "Retry",
          reply: "Browser library is open in Browser. I can see Retry." },
        { view: "browser", layer: "browser-library", title: "Saved private bookmark title", button: "Retry",
          reply: "In Browser, I can see Retry." },
        { view: "browser", layer: "browser-find", title: "Find in page", button: "Close find in page",
          reply: "Find in page is open in Browser. I can see Close find in page." },
        { view: "browser", layer: "browser-loaded", title: "Find in page",
          reply: "The current view is Browser." },
        { view: "browser", layer: "browser-find", title: "Private browser page title", button: "Close find in page",
          reply: "In Browser, I can see Close find in page." },
        { view: "files", layer: "browser-menu", title: "Browser menu",
          reply: "The current view is Files." },
        { view: "calendar", layer: "calendar-new-event", title: "New event", button: "Back to calendar",
          reply: "New event is open in Calendar. I can see Back to calendar." },
        { view: "calendar", layer: "calendar-new-event", title: "Private draft title", button: "Back to calendar",
          reply: "In Calendar, I can see Back to calendar." },
        { view: "calendar", layer: "calendar-new-event", title: "New event", toggle: "This phone's calendar",
          reply: "New event is open in Calendar. I can see This phone's calendar." },
        { view: "calendar", layer: "calendar-new-event", title: "New event", toggle: "None",
          reply: "New event is open in Calendar. I can see None." },
        { view: "phone", layer: "phone-contact-details", title: "Contact details", button: "Close contact details",
          reply: "Contact details is open in Phone. I can see Close contact details." },
        { view: "phone", layer: "phone-voicemail-playback", title: "Voicemail playback", button: "Pause",
          reply: "Voicemail playback is open in Phone. I can see Pause." },
        { view: "phone", layer: "phone-voicemail-playback", title: "Private caller fixture", button: "Play",
          reply: "In Phone, I can see Play." },
        { view: "files", layer: "files-preview-details", title: "File details", button: "Close details",
          reply: "File details is open in Files. I can see Close details." },
        { view: "files", layer: "files-filter", title: "Filter files", button: "Apply filter",
          reply: "Filter files is open in Files. I can see Apply filter." },
        { view: "files", layer: "files-selection", title: "File selection", button: "Cancel selection",
          reply: "File selection is open in Files. I can see Cancel selection." },
        { view: "files", layer: "files-selection", title: "Private receipts selection", button: "Cancel selection",
          reply: "In Files, I can see Cancel selection." },
        { view: "files", layer: "files-selection-empty", title: "File selection", button: "Cancel selection",
          reply: "File selection is open in Files. I can see Cancel selection." },
        { view: "files", layer: "files-selection-empty", title: "Private folder selection", button: "Cancel selection",
          reply: "In Files, I can see Cancel selection." },
        { view: "files", layer: "files-selection-single", title: "File selection", button: "Cancel selection",
          reply: "File selection is open in Files. I can see Cancel selection." },
        { view: "files", layer: "files-selection-single", title: "Private file name", button: "Cancel selection",
          reply: "In Files, I can see Cancel selection." },
        { view: "files", layer: "files-selection-details", title: "File details", button: "Close details",
          reply: "File details is open in Files. I can see Close details." },
        { view: "files", layer: "files-selection-details", title: "Private file name", button: "Close details",
          reply: "In Files, I can see Close details." },
        { view: "files", layer: "files-trash-item", title: "Trash item", button: "Cancel",
          reply: "Trash item is open in Files. I can see Cancel." },
        { view: "files", layer: "files-trash-item", title: "Private discarded document", button: "Cancel",
          reply: "In Files, I can see Cancel." },
        { view: "files", layer: "files-trash-empty-review", title: "Empty Trash", button: "Cancel",
          reply: "Empty Trash is open in Files. I can see Cancel." },
        { view: "files", layer: "files-trash-delete-review", title: "Delete permanently", button: "Cancel",
          reply: "Delete permanently is open in Files. I can see Cancel." },
        { view: "files", layer: "files-trash-delete-review", title: "Private discarded file", button: "Cancel",
          reply: "In Files, I can see Cancel." },
        { view: "files", layer: "files-destination-folder-draft", title: "New folder", button: "Cancel",
          reply: "New folder is open in Files. I can see Cancel." },
        { view: "files", layer: "files-destination-folder-draft", title: "Private destination path", button: "Cancel",
          reply: "In Files, I can see Cancel." },
        { view: "files", layer: "files-copy-to", title: "Copy to", button: "Cancel",
          reply: "Copy to is open in Files. I can see Cancel." },
        { view: "files", layer: "files-copy-to", title: "Private destination", button: "Cancel",
          reply: "In Files, I can see Cancel." },
        { view: "files", layer: "files-move-to", title: "Move to", button: "Cancel",
          reply: "Move to is open in Files. I can see Cancel." },
        { view: "files", layer: "files-move-to", title: "Private move destination", button: "Cancel",
          reply: "In Files, I can see Cancel." },
        { view: "files", layer: "files-options", title: "Private file name", button: "Scan document",
          reply: "In Files, I can see Scan document." },
        { view: "files", layer: "files-scan-document", title: "Scan document", button: "Close document",
          reply: "Scan document is open in Files. I can see Close document." },
        { view: "files", layer: "files-scan-document", title: "Scan document", button: "Searchable PDF",
          reply: "Scan document is open in Files. I can see Searchable PDF." },
        { view: "files", layer: "files-scan-correction", title: "Correct page edges", button: "Cancel correction",
          reply: "Correct page edges is open in Files. I can see Cancel correction." },
        { view: "files", layer: "files-scan-searchable-review", title: "Review text", button: "Cancel searchable PDF",
          reply: "Review text is open in Files. I can see Cancel searchable PDF." },
        { view: "files", layer: "files-scan-searchable-review", title: "Review text", button: "Cancel searchable PDF", field: "Page 2 line 7",
          reply: "Review text is open in Files. I can see Cancel searchable PDF and Page 2 line 7." },
        { view: "files", layer: "files-scan-searchable-review", title: "Private scan OCR text", button: "Cancel searchable PDF",
          reply: "In Files, I can see Cancel searchable PDF." },
        { view: "inbox", layer: "inbox-message", title: "Message details", button: "Back to the list",
          reply: "Message details is open in Inbox. I can see Back to the list." },
        { view: "inbox", layer: "inbox-folders", title: "Mail folders",
          options: [{ role: "option" as const, label: "Drafts" }, { role: "option" as const, label: "Trash" }],
          reply: "Mail folders is open in Inbox. I can see Drafts and Trash." },
        { view: "inbox", layer: "inbox-folders", title: "Mail folders", options: [{ role: "option" as const, label: "Drafts" }],
          question: "What menu is open?", reply: "Mail folders is open." },
        { view: "inbox", layer: "inbox-folders", title: "Private mailbox", options: [{ role: "option" as const, label: "Drafts" }],
          question: "What menu is open?", reply: "The current view is Inbox. The menu title is unavailable." },
        { view: "inbox", layer: "inbox-copy-saving", title: "Saving to Gmail",
          reply: "The screen says “Saving to Gmail”." },
        { view: "inbox", layer: "inbox-copy-saved", title: "Saved to Gmail",
          reply: "The screen says “Saved to Gmail”." },
        { view: "inbox", layer: "inbox-copy-deleting", title: "Deleting Gmail copy",
          reply: "The screen says “Deleting Gmail copy”." },
        { view: "inbox", layer: "inbox-copy-unknown", title: "Alpha cannot confirm what happened to Gmail's copy",
          reply: "The screen says “Alpha cannot confirm what happened to Gmail's copy”." },
        { view: "inbox", layer: "inbox-copy-saving", title: "Saved to Gmail",
          reply: "The current view is Inbox." },
        { view: "inbox", layer: "inbox-copy-saved", title: "Saved to Gmail", button: "Check Gmail copy",
          reply: "In Inbox, I can see Check Gmail copy." },
        { view: "inbox", layer: "inbox-search", title: "Search mail", button: "Back to inbox", field: "Search mail",
          reply: "Search mail is open in Inbox. I can see Back to inbox and Search mail." },
        { view: "inbox", layer: "inbox-search", title: "Fixture private mail query", field: "Search mail",
          reply: "In Inbox, I can see Search mail." },
        { view: "messages", layer: "messages-new", title: "New message", button: "Back", field: "To",
          reply: "New message is open in Messages. I can see Back and To." },
        { view: "messages", layer: "messages-new", title: "Private recipient title", field: "To",
          reply: "In Messages, I can see To." },
        { view: "messages", layer: "messages-attachments", title: "Attachments", button: "Close attachments",
          reply: "Attachments is open in Messages. I can see Close attachments." },
        { view: "messages", layer: "Attachments", title: "Attachments", button: "Close attachments",
          reply: "Attachments is open in Messages. I can see Close attachments." },
        { view: "messages", layer: "messages-attachments", title: "Add to message", button: "Close message attachments",
          reply: "Add to message is open in Messages. I can see Close message attachments." },
        { view: "messages", layer: "messages-attachments", title: "Add to message\nprivate-file.pdf", button: "Close message attachments",
          reply: "In Messages, I can see Close message attachments." },
        { view: "reminders", layer: "reminders-task-list", title: "List", button: "Back",
          options: [{ role: "button" as const, label: "Select list in position 1", consequence: "destructive" as const }],
          reply: "List is open in Reminders. I can see Back and Select list in position 1." },
        { view: "reminders", layer: "reminders-task-list", title: "Private list name", button: "Back",
          reply: "In Reminders, I can see Back." },
        { view: "messages", layer: "messages-conversation", title: "Conversation", button: "Back",
          reply: "Conversation is open in Messages. I can see Back." },
        { view: "messages", layer: "messages-conversation", title: "Private contact fixture", button: "Back",
          reply: "In Messages, I can see Back." },
        { view: "notes", layer: "notes-folder-rename", title: "Rename folder", button: "Cancel", field: "Folder name",
          reply: "Rename folder is open in Notes. I can see Cancel and Folder name." },
        { view: "notes", layer: "notes-folder-rename", title: "Private original folder", button: "Cancel", field: "Folder name",
          reply: "In Notes, I can see Cancel and Folder name." },
        { view: "notes", layer: "notes-linked-note", title: "Private source title", button: "Back to notes",
          reply: "In Notes, I can see Back to notes." },
        { view: "notes", layer: "notes-voice-note", title: "Private voice note title", button: "Back to notes",
          reply: "In Notes, I can see Back to notes." },
        { view: "notes", layer: "notes-options", title: "Notes options", button: "Rename folder", question: "What menu is open?",
          reply: "Notes options is open." },
        { view: "notes", layer: "notes-editor-actions", title: "Note actions", question: "What menu is open?",
          reply: "Note actions is open." },
        { view: "notes", layer: "notes-editor-actions", title: "Private note title", question: "What menu is open?",
          reply: "The current view is Notes. The menu title is unavailable." },
        { view: "notes", layer: "notes-detail-actions", title: "Note actions", question: "What menu is open?",
          reply: "Note actions is open." },
        { view: "notes", layer: "notes-detail-actions", title: "Private attachment title", question: "What menu is open?",
          reply: "The current view is Notes. The menu title is unavailable." },
        { view: "notes", layer: "notes-checklist-draft", title: "Checklist", field: "New item",
          reply: "Checklist is open in Notes. I can see New item." },
        { view: "notes", layer: "notes-checklist-draft", title: "Private checklist title", field: "New item",
          reply: "In Notes, I can see New item." },
        { view: "notes", layer: "notes-share", title: "Share", button: "Close share",
          question: shortScreenQuestion,
          reply: "Share is open in Notes. I can see Close share." },
        { view: "notes", layer: "notes-share", title: "Private note title", button: "Close share",
          reply: "In Notes, I can see Close share." },
        { view: "notes", layer: "notes-voice-playback", title: "Voice note", button: "Stop recording playback",
          reply: "Voice note is open in Notes. I can see Stop recording playback." },
        { view: "notes", layer: "notes-voice-playback", title: "Private voice note title", button: "Stop recording playback",
          reply: "In Notes, I can see Stop recording playback." },
        { view: "notes", layer: "notes-options", title: "Notes options", button: "Select",
          reply: "Notes options is open in Notes. I can see Select." },
        { view: "notes", layer: "notes-selection-empty", title: "Select notes", button: "Done",
          reply: "Select notes is open in Notes. I can see Done." },
        { view: "notes", layer: "notes-selection-empty", title: "Private earlier selection", button: "Done",
          reply: "In Notes, I can see Done." },
        { view: "notes", layer: "notes-selection", title: "Select notes", button: "Done",
          reply: "Select notes is open in Notes. I can see Done." },
        { view: "notes", layer: "notes-selection", title: "1 selected", button: "Done",
          reply: "In Notes, I can see Done." },
        { view: "notes", layer: "notes-previous-list", title: "Previous notes", button: "Return to Notes",
          reply: "Previous notes is open in Notes. I can see Return to Notes." },
        { view: "notes", layer: "notes-previous-note", title: "Previous note", button: "Back to previous notes",
          reply: "Previous note is open in Notes. I can see Back to previous notes." },
        { view: "notes", layer: "notes-previous-note", title: "Private earlier memo", button: "Back to previous notes",
          reply: "In Notes, I can see Back to previous notes." },
        { view: "notes", layer: "notes-trash", title: "Recently deleted", button: "Back to notes",
          reply: "Recently deleted is open in Notes. I can see Back to notes." },
        { view: "notes", layer: "notes-trash", title: "Private deleted memo", button: "Back to notes",
          reply: "In Notes, I can see Back to notes." },
        { view: "slack", layer: "slack-thread", title: "Thread", button: "Back to channel",
          reply: "Thread is open in Slack. I can see Back to channel." },
        { view: "slack", layer: "slack-thread", title: "Fixture private channel", button: "Back to channel",
          reply: "In Slack, I can see Back to channel." },
        { view: "maps", layer: "maps-credits", title: "Map credits", button: "Map credits",
          reply: "Map credits is open in Maps. I can see Map credits." },
        { view: "maps", layer: "maps-credits", title: "Private provider information", button: "Map credits",
          reply: "In Maps, I can see Map credits." },
        { view: "maps", layer: "maps-search", title: "Map search", button: "Clear search",
          reply: "Map search is open in Maps. I can see Clear search." },
        { view: "maps", layer: "maps-search", title: "Private map query", button: "Clear search",
          reply: "In Maps, I can see Clear search." },
        { view: "maps", layer: "maps-place", title: "Place details", button: "Close place",
          reply: "Place details is open in Maps. I can see Close place." },
        { view: "maps", layer: "maps-share", title: "Share", button: "Close share",
          reply: "Share is open in Maps. I can see Close share." },
        { view: "maps", layer: "maps-share", title: "Private place", button: "Close share",
          reply: "In Maps, I can see Close share." },
        { view: "maps", layer: "maps-place-name", title: "Rename place", button: "Cancel",
          reply: "Rename place is open in Maps. I can see Cancel." },
        { view: "photos", layer: "photos-photo-info", title: "Photo info", button: "Close photo info",
          reply: "Photo info is open in Photos. I can see Close photo info." },
        { view: "photos", layer: "photos-video-viewer", title: "Video viewer", button: "Close video",
          reply: "Video viewer is open in Photos. I can see Close video." },
        { view: "photos", layer: "photos-video-info", title: "Video info", button: "Close video info",
          reply: "Video info is open in Photos. I can see Close video info." },
        { view: "settings", layer: "settings-activity", title: "Agent activity", button: "Back to About",
          reply: "Agent activity is open in Settings. I can see Back to About." },
        { view: "clock", layer: "clock-alarm-edit", title: "Edit alarm", button: "Cancel",
          reply: "Edit alarm is open in Clock. I can see Cancel." },
        { view: "clock", layer: "clock-alarm-draft", title: "New alarm", button: "Cancel",
          reply: "New alarm is open in Clock. I can see Cancel." },
        { view: "clock", layer: "clock-alarm-draft", title: "Private alarm draft label", button: "Cancel",
          reply: "In Clock, I can see Cancel." },
        { view: "clock", layer: "clock-alarm-sound", title: "Alarm sound", options: alarmSoundControls,
          reply: "Alarm sound is open in Clock. I can see Pulse and Close Alarm sound." },
        { view: "clock", layer: "clock-alarm-snooze", title: "Snooze duration", options: alarmSnoozeControls,
          reply: "Snooze duration is open in Clock. I can see 20m and Close Snooze duration." },
        { view: "clock", layer: "clock-alarm-sound", title: "Private alarm draft label", button: "Close Alarm sound",
          reply: "In Clock, I can see Close Alarm sound." },
        { view: "clock", layer: "clock-add-city", title: "Add city", button: "Close add city",
          reply: "Add city is open in Clock. I can see Close add city." },
        { view: "clock", layer: "clock-add-city", title: "Private city query", button: "Close add city",
          reply: "In Clock, I can see Close add city." },
        { view: "workflows", layer: "workflows-run-details", title: "Run details", button: "Done",
          reply: "Run details is open in Workflows. I can see Done." },
        { view: "workflows", layer: "workflows-run-history", title: "Run history",
          reply: "Run history is open in Workflows." },
        { view: "workflows", layer: "workflows-digests", title: "Scheduled digests", button: "Schedule digest",
          reply: "Scheduled digests is open in Workflows. I can see Schedule digest." },
        { view: "workflows", layer: "workflows-digest-draft", title: "Schedule digest", button: "Cancel", field: "Time",
          reply: "Schedule digest is open in Workflows. I can see Cancel and Time." },
        { view: "workflows", layer: "workflows-digest-draft", title: "Private calendar source", button: "Cancel", field: "Time",
          reply: "In Workflows, I can see Cancel and Time." },
        { view: "workflows", layer: "workflows-run-details", title: "Private run title", button: "Done",
          reply: "In Workflows, I can see Done." },
        { view: "workflows", layer: "workflows-list", title: "Run history",
          reply: "The current view is Workflows." },
        { view: "notes", layer: "workflows-run-history", title: "Run history",
          reply: "The current view is Notes." },
        { view: "contacts", layer: "contacts-list", title: "Contacts", button: "Clear filter",
          reply: "Contacts is open. I can see Clear filter." },
        { view: "contacts", layer: "contacts-detail", title: "Contact details", button: "Back to contacts",
          reply: "Contact details is open in Contacts. I can see Back to contacts." },
        { view: "contacts", layer: "contacts-new", title: "New contact", button: "Add phone",
          reply: "New contact is open in Contacts. I can see Add phone." },
        { view: "contacts", layer: "contacts-edit", title: "Edit contact", button: "Cancel",
          reply: "Edit contact is open in Contacts. I can see Cancel." },
        { view: "contacts", layer: "contacts-detail", title: "Fixture private contact", button: "Back to contacts",
          reply: "In Contacts, I can see Back to contacts." },
        { view: "contacts", layer: "contacts-edit", title: "New contact", button: "Cancel",
          reply: "In Contacts, I can see Cancel." },
        { view: "telegram", layer: "telegram-chat-options", title: "Chat options", button: "Search in chat",
          question: "What menu is open?", reply: "Chat options is open." },
        { view: "telegram", layer: "telegram-chat-search", title: "Search in chat", button: "Close chat search",
          reply: "Search in chat is open in Telegram. I can see Close chat search." },
        { view: "telegram", layer: "telegram-chat-search", title: "Private Telegram Query", button: "Close chat search",
          reply: "In Telegram, I can see Close chat search." },
        { view: "telegram", layer: "telegram-new-chat", title: "New chat", button: "Close new chat",
          reply: "New chat is open in Telegram. I can see Close new chat." },
        { view: "telegram", layer: "telegram-new-chat", title: "Fixture private contact", button: "Close new chat",
          reply: "In Telegram, I can see Close new chat." },
        { view: "telegram", layer: "telegram-profile", title: "Profile", button: "Close profile",
          reply: "Profile is open in Telegram. I can see Close profile." },
        { view: "telegram", layer: "telegram-profile", title: "Fixture private contact", button: "Close profile",
          reply: "In Telegram, I can see Close profile." },
        { view: "telegram", layer: "telegram-file", title: "File", button: "Close file",
          reply: "File is open in Telegram. I can see Close file." },
        { view: "telegram", layer: "telegram-file", title: "fixture-private-file.txt", button: "Close file",
          reply: "In Telegram, I can see Close file." },
        { view: "workflows", layer: "workflows-clock-alarms", title: "Clock alarms", button: "Close Clock",
          reply: "Clock alarms is open in Workflows. I can see Close Clock." },
        { view: "workflows", layer: "workflows-actions", title: "Workflow actions", button: "Change",
          question: "What menu is open?", reply: "Workflow actions is open." },
        { view: "workflows", layer: "workflows-actions", title: "Private workflow name", button: "Change",
          question: "What menu is open?", reply: "The current view is Workflows. The menu title is unavailable." },
        { view: "workflows", layer: "workflows-step-input-options", title: "Input from",
          options: [{ role: "option" as const, label: "Step 1" }, { role: "option" as const, label: "Step 2" }],
          reply: "Input from is open in Workflows. I can see Step 1 and Step 2." },
        { view: "workflows", layer: "workflows-step-operation-options", title: "Step",
          options: [{ role: "option" as const, label: "Check for text" }, { role: "option" as const, label: "Compose text" }],
          reply: "Step is open in Workflows. I can see Check for text and Compose text." },
        { view: "workflows", layer: "workflows-save-review", title: "Review workflow", button: "Cancel",
          reply: "Review workflow is open in Workflows. I can see Cancel." },
        { view: "workflows", layer: "workflows-generated-draft", title: "Generated workflow draft", button: "Discard",
          reply: "Generated workflow draft is open in Workflows. I can see Discard." },
        { view: "workflows", layer: "workflows-generated-draft", title: "Private generated suggestion", button: "Discard",
          reply: "In Workflows, I can see Discard." },
        { view: "workflows", layer: "workflows-drafting", title: "Drafting workflow", button: "Cancel",
          reply: "Drafting workflow is open in Workflows. I can see Cancel." },
        { view: "workflows", layer: "workflows-filters", title: "Filter workflows", button: "Refresh list",
          reply: "Filter workflows is open in Workflows. I can see Refresh list." },
        { view: "workflows", layer: "workflows-save-review", title: "Save Private workflow?", button: "Cancel",
          reply: "In Workflows, I can see Cancel." },
        { view: "workflows", layer: "workflows-clock-alarms", title: "Private Clock label", button: "Close Clock",
          reply: "In Workflows, I can see Close Clock." },
        { view: "inbox", layer: "inbox-attachment", title: "Attachment", button: "Close",
          reply: "Attachment is open in Inbox. I can see Close." },
        { view: "inbox", layer: "inbox-attachment", title: "fixture-private-file.txt", button: "Close",
          reply: "In Inbox, I can see Close." },
        { view: "inbox", layer: "inbox-options", title: "Mail options", button: "Refresh",
          reply: "Mail options is open in Inbox. I can see Refresh." },
        { view: "inbox", layer: "inbox-options", title: "Private email subject", button: "Refresh",
          reply: "In Inbox, I can see Refresh." },
        { view: "inbox", layer: "inbox-list-unreachable", title: "Gmail connection error", button: "Try again",
          reply: "Gmail connection error is open in Inbox. I can see Try again." },
        { view: "inbox", layer: "inbox-list-unreachable", title: "Private Gmail account error", button: "Try again",
          reply: "In Inbox, I can see Try again." },
        { view: "slack", layer: "slack-list-unreachable", title: "Slack unreachable", button: "Try again",
          reply: "The screen says “Slack unreachable”. I can see Try again." },
        { view: "slack", layer: "slack-list-unreachable", title: "Private workspace", button: "Try again",
          reply: "In Slack, I can see Try again." },
        { view: "telegram", layer: "telegram-list-unreachable", title: "Telegram unreachable", button: "Try again",
          reply: "The screen says “Telegram unreachable”. I can see Try again." },
        { view: "telegram", layer: "telegram-list-unreachable", title: "Private Telegram error", button: "Try again",
          reply: "In Telegram, I can see Try again." },
        { view: "notes", layer: "notes-list-unavailable", title: "Notes unavailable", button: "Reconnect",
          reply: "The screen says “Notes unavailable”. I can see Reconnect." },
        { view: "notes", layer: "notes-list-unavailable", title: "Notes unavailable",
          reply: "The screen says “Notes unavailable”." },
        { view: "notes", layer: "notes-list-unavailable", title: "Private note",
          reply: "The current view is Notes." },
        { view: "settings", layer: "settings-sound", title: "Sound", button: "Back to General",
          reply: "Sound is open in Settings. I can see Back to General." },
        { view: "settings", layer: "settings-battery", title: "Battery", button: "Back to General",
          reply: "Battery is open in Settings. I can see Back to General." },
        { view: "settings", layer: "settings-notifications", title: "Notifications", button: "Back to General",
          reply: "Notifications is open in Settings. I can see Back to General." },
        { view: "settings", layer: "settings-privacy-notifications", title: "Notifications", button: "Back to Privacy",
          reply: "Notifications is open in Settings. I can see Back to Privacy." },
        { view: "settings", layer: "settings-privacy-notifications", title: "Fixture private channel", button: "Back to Privacy",
          reply: "In Settings, I can see Back to Privacy." },
        { view: "settings", layer: "settings-privacy", title: "Privacy", button: "Permissions",
          reply: "Privacy is open in Settings. I can see Permissions." },
        { view: "settings", layer: "settings-privacy", title: "Fixture private setting", button: "Back to Settings",
          reply: "In Settings, I can see Back to Settings." },
        { view: "settings", layer: "settings-privacy-calendar", title: "Calendar", button: "Back to Privacy",
          reply: "Calendar is open in Settings. I can see Back to Privacy." },
        { view: "settings", layer: "settings-privacy-calendar", title: "Fixture private connection", button: "Back to Privacy",
          reply: "In Settings, I can see Back to Privacy." },
        { view: "settings", layer: "settings-privacy-inbox", title: "Inbox", button: "Back to Privacy",
          reply: "Inbox is open in Settings. I can see Back to Privacy." },
        { view: "settings", layer: "settings-privacy-inbox", title: "Inbox for private-inbox@example.invalid", button: "Back to Privacy",
          reply: "In Settings, I can see Back to Privacy." },
        { view: "settings", layer: "settings-display", title: "Display", button: "Back to General",
          reply: "Display is open in Settings. I can see Back to General." },
        { view: "settings", layer: "settings-display", title: "Fixture private device report", button: "Back to General",
          reply: "In Settings, I can see Back to General." },
        { view: "settings", layer: "settings-network", title: "Network", button: "Back to General",
          reply: "Network is open in Settings. I can see Back to General." },
        { view: "settings", layer: "settings-network", title: "Fixture private Wi-Fi", button: "Back to General",
          reply: "In Settings, I can see Back to General." },
        { view: "settings", layer: "settings-carrier", title: "Carrier & SIM setup", button: "Back to General",
          reply: "Carrier & SIM setup is open in Settings. I can see Back to General." },
        { view: "settings", layer: "settings-carrier", title: "Fixture private carrier", button: "Back to General",
          reply: "In Settings, I can see Back to General." },
        { view: "settings", layer: "settings-notifications", title: "Fixture private channel", button: "Back to General",
          reply: "In Settings, I can see Back to General." },
        { view: "photos", layer: "photos-albums-tools", title: "Photos tools", button: "New album",
          question: "What menu is open?", reply: "Photos tools is open." },
        { view: "photos", layer: "photos-selection-tools", title: "Photos tools", button: "Select",
          question: "What menu is open?", reply: "Photos tools is open." },
        { view: "photos", layer: "photos-selection", title: "Select items", button: "Cancel selection",
          reply: "Select items is open in Photos. I can see Cancel selection." },
        { view: "photos", layer: "photos-selection", title: "Fixture private photo", button: "Cancel selection",
          reply: "In Photos, I can see Cancel selection." },
        { view: "photos", layer: "photos-add-to-album", title: "Add to album", button: "Cancel",
          reply: "Add to album is open in Photos. I can see Cancel." },
        { view: "photos", layer: "photos-add-to-album", title: "Fixture private album name", button: "Cancel",
          reply: "In Photos, I can see Cancel." },
        { view: "photos", layer: "photos-new-album", title: "New album", button: "Cancel",
          reply: "New album is open in Photos. I can see Cancel." },
        { view: "photos", layer: "photos-album-tools", title: "Photos tools", button: "Rename album",
          question: "What menu is open?", reply: "Photos tools is open." },
        { view: "photos", layer: "photos-rename-album", title: "Rename album", button: "Cancel",
          reply: "Rename album is open in Photos. I can see Cancel." },
        { view: "photos", layer: "photos-rename-album", title: "Fixture private album", button: "Cancel",
          reply: "In Photos, I can see Cancel." },
        { view: "photos", layer: "photos-clip-viewer", title: "Video", button: "Play video",
          reply: "Video is open in Photos. I can see Play video." },
        { view: "photos", layer: "photos-clip-viewer", title: "Fixture private video", button: "Pause video",
          reply: "In Photos, I can see Pause video." },
        { view: "photos", layer: "photos-clip-editor", title: "Edit video", button: "Preview trim",
          reply: "Edit video is open in Photos. I can see Preview trim." },
        { view: "photos", layer: "photos-clip-editor", title: "Fixture private video", button: "Pause preview",
          reply: "In Photos, I can see Pause preview." },
        { view: "photos", layer: "photos-crop", title: "Crop photo", button: "Cancel crop",
          reply: "Crop photo is open in Photos. I can see Cancel crop." },
        { view: "photos", layer: "photos-album-grid", title: "Photo album",
          reply: "A photo album is open in Photos." },
      ];
      if (journey === "panels") {
        const openPanelConversation = async (batch: number) => {
          const createdPanel = await agentCall(agent, "POST", "/api/conversations", { title: `Foreground panels ${batch}` }, deviceHeaders);
          expect(createdPanel.status).toBe(201);
          return Schema.decodeUnknownSync(Schema.Struct({
            conversation: Schema.Struct({ id: Schema.NonEmptyString }),
          }))(createdPanel.body).conversation.id;
        };
        let panelsId = await openPanelConversation(0);
        for (const [index, { view, layer, title, button, field, toggle, reply, question, options }] of visibleScreens.entries()) {
          if (index > 0 && index % 25 === 0) panelsId = await openPanelConversation(index / 25);
          const revision = index + 3;
          const answer = await agentStream(agent, `/api/conversations/${panelsId}/messages/stream`, {
            text: question ?? visibleQuestion,
            metadata: encodeTurnContext({
              observation: { view, revision, sensitive: false },
              screen: { view, layer, revision, controls: [
                ...(button === undefined ? [] : [{ role: "button" as const, label: button }]),
                ...(field === undefined ? [] : [{ role: "field" as const, label: field }]),
                ...(toggle === undefined ? [] : [{ role: "toggle" as const, label: toggle }]),
                ...(options ?? []),
              ],
                text: title, truncated: false },
            }, { optionalFields: true }),
          }, deviceHeaders);
          expect(answer.status).toBe(200);
          const result = await readReplyStream(Readable.from([Buffer.from(answer.sseText)]));
          expect(result, `Visible screen ${index} · ${view}/${layer}`).toMatchObject({ kind: "Done", text: reply });
        }
        expect(inferredScreenAnswers).toEqual([]);
        await deleteModel();
        return;
      }

      const requestMessageIds: string[] = [];
      const recipientReviews: { id: string; operation: (typeof exactScreenRequests)[number]["operation"] }[] = [];
      for (const [index, request] of exactScreenRequests.entries()) {
        const revision = index + 1;
        const trafficStart = exactModelTraffic.length;
        repeating = request;
        const answer = await agentStream(agent, `/api/conversations/${conversationId}/messages/stream`, {
          text: request.text,
          metadata: encodeTurnContext({
            observation: { view: request.view, revision, sensitive: false },
            screen: {
              view: request.view, layer: request.layer, revision, truncated: false,
              text: "title" in request ? request.title : "", controls: request.controls,
            },
          }, { optionalFields: true }),
        }, deviceHeaders);
        repeating = undefined;
        expect(answer.status).toBe(200);
        const reply = await readReplyStream(Readable.from([Buffer.from(answer.sseText)]));
        expect(reply.kind).toBe("Done");
        if (reply.kind !== "Done") throw new Error("The exact screen turn did not finish");
        const ownerApproval = "ownerApproval" in request && request.ownerApproval;
        const verb = request.operation.type === "screen_fill" ? "filling" : "pressing";
        const acknowledgement = ownerApproval ? `Review ${verb} “${request.operation.label}” on your phone.` : "I’ve prepared that action.";
        if (reply.text !== acknowledgement) {
          const listed = await agentCall(agent, "GET", "/api/client-devices/proposals", undefined, deviceHeaders);
          const shape = Schema.decodeUnknownOption(Schema.Struct({
            proposals: Schema.Array(Schema.Struct({ id: Schema.String, payload: Schema.Struct({ requestMessageId: Schema.optionalKey(Schema.String) }) })),
          }))(listed.body);
          const action = Schema.decodeUnknownOption(Schema.Struct({ proposalId: Schema.NonEmptyString }))(reply.actionResults?.[0]?.data);
          const hasProposal = shape._tag === "Some" && shape.value.proposals.some(({ id, payload }) =>
            ownerApproval ? action._tag === "Some" && action.value.proposalId === id : payload.requestMessageId === reply.userMessageId);
          expect(reply.text, JSON.stringify({ index, hasProposal, proposalStatus: listed.status,
            traffic: exactModelTraffic.slice(trafficStart), actionResults: (reply.actionResults ?? []).map(({ action }) => action) })).toBe(acknowledgement);
        }
        expect(reply.actionResults).toMatchObject([{
          action: "PROPOSE_DEVICE_ACTION",
          data: ownerApproval ? { approvalRequired: true, awaitingUserInput: true }
            : { proposalId: expect.any(String) as unknown, state: "pending", executed: false, awaitingDeviceExecution: true },
        }]);
        if (ownerApproval) {
          expect(reply.actionResults?.[0]?.data).not.toMatchObject({ awaitingDeviceExecution: true });
          expect(reply.actionResults?.[0]?.data).not.toMatchObject({ executed: true });
          if (request.operation.type === "screen_fill") {
            const data = reply.actionResults?.[0]?.data;
            const { proposalId } = Schema.decodeUnknownSync(Schema.Struct({
              proposalId: Schema.NonEmptyString, state: Schema.Literal("pending"), executed: Schema.Literal(false),
            }))(data);
            expect(data).not.toMatchObject({ directRequest: true });
            expect(answer.sseText).not.toContain(request.operation.value);
            expect(exactModelTraffic.slice(trafficStart)).toEqual([]);
            recipientReviews.push({ id: proposalId, operation: request.operation });
          }
        }
        if (!ownerApproval) requestMessageIds.push(reply.userMessageId);
      }
      expect(fs.existsSync(path.join(stateDir, "phone-shaped-uuid-used"))).toBe(true);
      expect(inferredExactRequests).toEqual([]);
      const listed = await agentCall(agent, "GET", "/api/client-devices/proposals", undefined, deviceHeaders);
      expect(listed.status).toBe(200);
      const { proposals } = Schema.decodeUnknownSync(Schema.Struct({ proposals: Schema.Array(Schema.Unknown) }))(listed.body);
      const directRequests = exactScreenRequests.filter((request) => !("ownerApproval" in request && request.ownerApproval));
      expect(proposals).toHaveLength(exactScreenRequests.length);
      expect(proposals).toEqual(expect.arrayContaining(recipientReviews.map(({ id, operation }) => expect.objectContaining({
        id, state: "pending", digest: expect.any(String) as unknown,
        payload: expect.objectContaining({ operation, installationId: agentId, enrollmentId }) as unknown,
      }) as unknown)) as unknown);
      expect(proposals).toEqual(expect.arrayContaining(directRequests.map(({ operation }, index) => expect.objectContaining({
        state: "pending", id: expect.any(String) as unknown, digest: expect.any(String) as unknown,
        payload: expect.objectContaining({ operation, installationId: agentId, enrollmentId, requestMessageId: requestMessageIds[index] }) as unknown,
      }) as unknown)) as unknown);
      expect(proposals).toEqual(expect.arrayContaining([expect.objectContaining({
        id: expect.any(String) as unknown, digest: expect.any(String) as unknown,
        payload: expect.objectContaining({ operation: { type: "screen_press", label: "Save workflow" }, installationId: agentId, enrollmentId }) as unknown,
      }) as unknown]) as unknown);

      const observeFirefox = (webUri: string, nodes: readonly Record<string, unknown>[]) =>
        agentCall(agent, "POST", "/api/alpha-control/observe", {
          tier: "TierAccessibility",
          capabilities: ["ui.observe.v1", "ui.act.v1"],
          packageName: firefoxPackage,
          activityName: "org.mozilla.fenix.HomeActivity",
          webUri,
          protection: "ScreenClear",
          windowCount: 1,
          nodes,
        });
      const clickableLink = (nodeId: string, text: string) => ({
        nodeId,
        role: "Link",
        text,
        clickable: true,
        editable: false,
        scrollable: false,
        sensitive: false,
        bounds: { left: 24, top: 320, right: 420, bottom: 392 },
      });
      const obs = await observeFirefox("https://example.org", [clickableLink(firefoxNode, "More information")]);
      expect(obs.status).toBe(200);
      firefoxSnapshotId = Schema.decodeUnknownSync(Schema.Struct({ snapshotId: Schema.Number }))(obs.body).snapshotId;

      const lease = await agentCall(agent, "POST", "/api/alpha/control/lease", {
        packageName: firefoxPackage,
        maxOps: 3,
        durationMs: 60_000,
      });
      expect(lease.status).toBe(200);

      let turnFinished = false;
      const controlTurn = agentStream(agent, `/api/conversations/${conversationId}/messages/stream`, {
        text: firefoxRequest,
        metadata: { overlayContext: { packageName: firefoxPackage } },
      });
      void controlTurn.then(() => { turnFinished = true; }, () => { turnFinished = true; });

      let executedOpId = 0;
      const pollDeadline = Date.now() + 30_000;
      while (Date.now() < pollDeadline && !turnFinished) {
        const next = await agentCall(agent, "GET", "/api/alpha-control/next");
        const op = (next.body as { op?: { opId: number; expectedPackage: string; op: unknown } | null }).op;
        if (op !== null && op !== undefined) {
          expect(op).toMatchObject({ expectedPackage: firefoxPackage,
            op: { type: "ui_click", nodeId: firefoxNode, snapshotId: firefoxSnapshotId } });
          executedOpId = op.opId;
          const postObs = await observeFirefox("https://www.iana.org/help/example-domains", []);
          const postSnap = (postObs.body as { snapshotId: number }).snapshotId;
          expectedFirefox = { opId: op.opId, postSnapshotId: postSnap };
          const receipt = await agentCall(agent, "POST", "/api/alpha-control/receipt", {
            opId: op.opId,
            outcome: "done",
            postSnapshotId: postSnap,
            pressAccepted: true,
          });
          expect(receipt.status).toBe(200);
          break;
        }
        await Effect.runPromise(Effect.sleep("50 millis"));
      }
      const controlResult = await controlTurn;
      expect(controlResult.status).toBe(200);
      const controlReply = await readReplyStream(Readable.from([Buffer.from(controlResult.sseText)]));
      expect(executedOpId, JSON.stringify({ firefoxToolOffers, controlReply })).toBeGreaterThan(0);
      expect(controlReply).toMatchObject({ kind: "Done", text: "I clicked More information in Firefox completely offline.",
        actionResults: [{ action: "DEVICE_CONTROL", data: { status: "done", pressAccepted: true, ...expectedFirefox } }] });

      await deleteModel();
    } finally {
      await agent.stop();
      await new Promise<void>((resolve) => mockUdsServer.close(() => resolve()));
    }
  }

  // spec/agent/index.md, "Story: Run Alpha's agent on the phone"
  it("supports loopback OpenAI-compatible local inference URL with Qwen 3.5 SSE streaming", async () => {
    const stateDir = makeScratch("alpha-local-llm-http-e2e-");
    let requestsSeen = 0;

    const loopbackServer = http.createServer((req, res) => {
      if (req.method === "POST" && req.url === "/v1/chat/completions") {
        requestsSeen += 1;
        let body = "";
        req.setEncoding("utf8").on("data", (d: string) => { body += d; }).on("end", () => {
          const parsed = JSON.parse(body) as { stream?: boolean };
          if (parsed.stream) {
            res.writeHead(200, { "content-type": "text/event-stream" });
            res.write(`data: ${JSON.stringify({ choices: [{ delta: { content: "[answer] Loopback " } }] })}\n\n`);
            res.write(`data: ${JSON.stringify({ choices: [{ delta: { content: "Qwen 3.5 local reply." }, finish_reason: "stop" }], usage: { prompt_tokens: 18, completion_tokens: 8, total_tokens: 26 } })}\n\n`);
            res.write("data: [DONE]\n\n");
            res.end();
            return;
          }
          res.writeHead(200, { "content-type": "application/json" });
          res.end(JSON.stringify({
            choices: [{ message: { role: "assistant", content: "[answer] Loopback Qwen 3.5 local reply." }, finish_reason: "stop" }],
            usage: { prompt_tokens: 18, completion_tokens: 8, total_tokens: 26 },
          }));
        });
        return;
      }
      res.writeHead(404).end();
    });

    await new Promise<void>((resolve) => loopbackServer.listen(0, "127.0.0.1", resolve));
    const port = (loopbackServer.address() as AddressInfo).port;
    const launchFile = writeOfflineLaunchDocument(stateDir, {
      ALPHA_AI_MODE: "local",
      ALPHA_LOCAL_MODEL: "qwen3.5-4b-q4",
      ALPHA_LOCAL_LLM_URL: `http://127.0.0.1:${port}`,
    });
    const agent = startOfflineLocalAgent(stateDir, launchFile);

    try {
      await waitForReady(agent);
      const status = await agentCall(agent, "GET", "/api/alpha/local-llm/status");
      expect(status.status).toBe(200);
      expect(status.body).toMatchObject({ mode: "local", activeModelId: "qwen3.5-4b-q4", transport: "loopback-http", engineReady: true });

      const created = await agentCall(agent, "POST", "/api/conversations", { title: "Loopback Qwen 3.5" });
      const conversationId = ((created.body as { conversation?: { id?: string } }).conversation?.id) ?? "";
      const streamed = await agentStream(agent, `/api/conversations/${conversationId}/messages/stream`, { text: "Ping local loopback." });
      expect(streamed.status).toBe(200);
      expect(streamed.sseText).toContain("Loopback Qwen 3.5 local reply.");
      expect(requestsSeen).toBeGreaterThan(0);
    } finally {
      await agent.stop();
      await new Promise<void>((resolve) => loopbackServer.close(() => resolve()));
    }
  }, 420_000);
});
