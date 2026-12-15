import type { AreaFlows } from "../flow.ts";

const story = {
  access: 'spec/app/drive/access.md, "Story: Do only what the Google Drive grant allows"',
  browse: 'spec/app/drive/index.md, "Story: Browse my Google Drive"',
  kinds: 'spec/app/drive/access.md, "Story: Distinguish folders, Workspace files, Office files and binary files"',
} as const;

export const drive: AreaFlows = {
  area: "drive",
  flows: [
    {
      id: "signed-out",
      title: "Connect Google Drive from Settings",
      stories: [story.access],
      world(world) {
        world.drive.accounts = [];
      },
      async run({ page, open, shot, world }) {
        await open("Drive");
        const app = page.locator("[data-alpha-drive]");
        await app.getByText("Connect Google Drive", { exact: true }).waitFor();
        await app.getByRole("button", { name: "Open Settings", exact: true }).waitFor();
        await shot("Drive points to Settings without a Google connection");
        if (world.drive.recordedRequests.length || world.drive.connectCapabilities.length) throw new Error("Drive requested files or consent without a connected account");
      },
    },
    {
      id: "read-only",
      title: "Browse shared files, folders and shared drives with read access",
      stories: [story.access, story.browse, story.kinds],
      world(world) {
        world.drive.accounts = [{
          configured: true,
          connected: true,
          reason: "connected",
          identity: { email: "reader@alpha.test", name: "Reader" },
          grantedCapabilities: ["google.basic_identity", "google.drive.read"],
          connectionId: "grant-drive-ro",
        }];
      },
      async run({ page, open, shot, world }) {
        await open("Drive");
        const app = page.locator("[data-alpha-drive]");
        const tabs = app.getByRole("navigation", { name: "Drive tabs" });
        const plan = app.getByText("Q4 Strategy Plan", { exact: true });
        const projects = app.getByText("Projects", { exact: true });
        const myDrive = app.getByRole("tab", { name: "My Drive", selected: true });
        await plan.waitFor();
        await app.getByText("Read-only Google Drive access. Grant write access to upload, edit, or share.", { exact: true }).waitFor();
        await app.getByRole("button", { name: "Allow editing", exact: true }).waitFor();
        await app.getByRole("button", { name: "Create new", exact: true }).waitFor({ state: "hidden" });
        await shot("Suggested files with editing still off");

        await tabs.getByRole("button", { name: "Shared", exact: true }).click();
        await plan.waitFor({ state: "hidden" });
        await app.getByText("Partner Spec", { exact: true }).waitFor();
        await shot("Files shared with me");

        await tabs.getByRole("button", { name: "Files", exact: true }).click();
        await myDrive.waitFor();
        await projects.click();
        const path = app.getByRole("navigation", { name: "Folder path" });
        await path.getByRole("button", { name: "Projects", exact: true }).waitFor();
        await app.getByText("Handbook.pdf", { exact: true }).waitFor();
        await shot("A PDF inside Projects");

        await path.getByRole("button", { name: "My Drive", exact: true }).click();
        await myDrive.waitFor();
        await projects.waitFor();
        await shot("Back at My Drive through the folder path");

        await app.getByRole("tab", { name: "Shared drives" }).click();
        await app.getByText("Engineering Team", { exact: true }).waitFor();
        await shot("Shared drives available to the reader");
        if (world.drive.connectCapabilities.length || world.drive.recordedRequests.some(({ method }) => method !== "GET")) throw new Error("Read-only browsing requested consent or a Drive write");
      },
    },
  ],
};
