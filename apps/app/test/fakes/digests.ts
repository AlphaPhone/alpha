import type { Scene } from "./scene.ts";
import type { WorkflowsScene } from "./workflows.ts";

type Result = NonNullable<WorkflowsScene["hosted"]>["entries"][number];

/** A digest result the agent kept, `hours` ago. */
export const result = (cursor: number, status: string, output: string, hours: number): Result => {
  const at = new Date(Date.now() - hours * 3_600_000).toISOString();
  return { cursor, runId: `run-${String(cursor)}`, workflowId: "workflow", workflowVersionId: "version", templateVersion: "template",
    scheduledAt: at, startedAt: at, completedAt: at, source: {}, status, output, error: null };
};

export const morning = "Good morning. Today: the 1:1 with Maya at 10:00, the design review at 3:00 PM in Room 4, and dinner with Sam at 7:30. Two reminders are due: call the landlord about the heating, and renew the parking permit before Friday.";

const revision = "d".repeat(64);
export const hour = 3_600_000;

/** A schedule the agent keeps for the morning digest, reading the reviewed phone source. */
export const morningLoop = { id: "monthly-statement", versionId: "monthly-statement-v3", name: "Morning digest", active: true, removed: false,
  spec: { version: 1, template: "morning", sourceId: "phone-day", sourceRevision: revision, timeZone: Intl.DateTimeFormat().resolvedOptions().timeZone, localTime: "07:30", enabled: true } };

/** The phone source the owner reviewed for the agent: Calendar and Reminders, current for five more days. */
export const phoneSource = () => ({ id: "phone-day", revision, kind: "calendar", label: "Calendar and Reminders on this phone",
  observedAt: new Date(Date.now() - hour).toISOString(), expiresAt: new Date(Date.now() + 120 * hour).toISOString(), revoked: false,
  live: { provider: "native", ownerId: "owner-1", agentId: "agent-1", installationId: "install-1", enrollmentId: "enrol-1", sourceId: "phone-day", revision } });

/** The agent keeping the morning schedule, its source and `entries`, the newest a morning it missed two hours ago. */
export const scheduled = (world: Scene) => {
  const missed = { ...result(3, "missed", "The scheduled time was missed. No backlog was executed.", 2), workflowId: morningLoop.id, workflowVersionId: morningLoop.versionId };
  world.workflows.hosted = { entries: [result(1, "finished", morning, 26), missed], reads: 0, acknowledgements: [],
    loops: [structuredClone(morningLoop)], sources: [phoneSource()] };
};
