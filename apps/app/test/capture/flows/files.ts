import fs from "node:fs";
import path from "node:path";
import type { Page } from "playwright";
import type { AreaFlows, Capture, Flow, Json } from "../flow.ts";
import { textReview } from "../../fakes/text-review.ts";
import type { Scene } from "../../fakes/scene.ts";

const photo = fs.readFileSync(path.resolve(import.meta.dirname, "../../fakes/img/news.webp")).toString("base64");

const button = (page: Page, name: string | RegExp) => page.getByRole("button", { name, exact: typeof name === "string" }).first();
const tap = (page: Page, name: string | RegExp) => button(page, name).click();
const row = (page: Page, name: string) => page.getByLabel("Listed").getByRole("button", { name, exact: true }).first();
const onTop = (page: Page, name: string) => page.getByRole("dialog").or(page.getByRole("alertdialog")).last().getByRole("button", { name, exact: true }).first().click();

async function menu(page: Page, trigger: string, item: string) {
  await tap(page, trigger);
  await page.getByRole("menuitem", { name: item, exact: true }).first().click();
}

const options = (page: Page, item: string) => menu(page, "Files options", item);
const filter = (page: Page) => page.locator('input[aria-label="Filter"]');

async function filesAt({ page, open }: Capture, ...steps: string[]) {
  await open("Files");
  await tap(page, "Internal storage");
  for (const step of steps) {
    await row(page, step).click();
    await page.getByLabel("Folder path").getByText(step, { exact: true }).waitFor();
  }
}

async function unchoose(page: Page) {
  if (await button(page, "Cancel").isVisible()) await tap(page, "Cancel");
}

async function choose(page: Page, ...names: string[]) {
  if (!(await button(page, "Cancel").isVisible())) await options(page, "Select");
  for (const name of names) await row(page, name).click();
}


/** A document photographed for the scanner: `lines` of text on white paper, as a PNG. */
async function paper(page: Page, lines: readonly string[]): Promise<{ name: string; mimeType: string; buffer: Buffer }> {
  const browser = page.context().browser();
  if (browser === null) throw new Error("the capture has no browser to draw a page in");
  const drawing = await browser.newPage({ viewport: { width: 600, height: 780 } });
  await drawing.setContent(`<body style="margin:0;background:#ddd;display:grid;place-items:center;height:100vh"><div style="background:#fff;width:520px;height:700px;padding:48px;box-sizing:border-box;font:24px Georgia,serif;line-height:1.6;color:#111">${lines.map((line) => `<p style="margin:0 0 18px">${line}</p>`).join("")}</div></body>`);
  const buffer = await drawing.screenshot();
  await drawing.close();
  return { name: `${lines[0]?.slice(0, 12) ?? "page"}.png`, mimeType: "image/png", buffer };
}

/** A picture of nothing: no edge to find and no text to read. */
async function whitePage(page: Page): Promise<{ name: string; mimeType: string; buffer: Buffer }> {
  const browser = page.context().browser();
  if (browser === null) throw new Error("the capture has no browser to draw a page in");
  const drawing = await browser.newPage({ viewport: { width: 600, height: 780 } });
  const buffer = await drawing.screenshot();
  await drawing.close();
  return { name: "white.png", mimeType: "image/png", buffer };
}

/** What eliza's agent says of a request the owner reviews on the phone (agent-host `device-actions/proposal/action.vibe`, `reviewText`). */
const reviewed = "Review this request on your phone before it can run.";

/**
 * The agent's next turn: a Files request `id` of `operation` proposed as eliza grounds it. A filter or an open asked on a turn
 * that may act on Files runs at once, under the agent's own `words`; anything else waits for the owner's review, under
 * eliza's fixed sentence, and names the owner's message only where the turn carried it.
 */
function proposes(world: Scene, id: string, operation: Parameters<typeof textReview>[2], words: string, direct: boolean) {
  const review = world.telephony.textReview ?? textReview(world.notes.owner, id, operation);
  world.telephony.textReview = review;
  review.proposal.id = id;
  review.proposal.state = "pending";
  review.proposal.expiresAt = new Date(Date.now() + 300_000).toISOString();
  review.proposal.payload.operation = operation;
  world.ask.nextReplyChunks = [direct ? words : reviewed];
  world.ask.nextActions = (metadata) => {
    const carried = (metadata as { voiceUi?: { agentActionMode?: string } } | undefined)?.voiceUi?.agentActionMode === "direct-files-v1";
    review.proposal.payload.requestMessageId = carried ? `m${String(world.ask.said.length)}u` : undefined;
    return [{ action: "PROPOSE_DEVICE_ACTION", data: { proposalId: id, state: "pending", executed: false, approvalRequired: !direct, ...(direct ? { awaitingDeviceExecution: true, directRequest: true } : { awaitingUserInput: true }) } }];
  };
}

/** The owner's own switch, Ask before Alpha acts, turned on in Settings. */
async function askFirst({ page, open, press }: Capture) {
  await open("Settings");
  await page.getByRole("button", { name: /^Privacy/ }).first().click();
  await page.getByRole("switch", { name: /^Ask before Alpha acts/ }).first().click();
  await page.waitForTimeout(1500);
  await press("home");
}

/** Ask Alpha's conversation, opened where it is not open already. */
async function converse(page: Page) {
  if (await button(page, "Open conversation").isVisible()) await tap(page, "Open conversation");
  await page.getByLabel("Message Alpha").waitFor();
}

async function say(page: Page, text: string) {
  await page.getByLabel("Message Alpha").fill(text);
  await tap(page, "Send");
}

/** The phone refuses `methods` from now on, and none once called with none. */
const refuse = ({ onPhone }: Capture, ...methods: string[]) => onPhone((world, names) => { world.files.refusing.splice(0, Infinity, ...(names as string[])); }, methods);

/** Every search, change and Trash job from now on waits for `free`. */
const hold = ({ onPhone }: Capture) => onPhone((world) => {
  world.files.hold = new Promise((resolve) => { (globalThis as { freeFiles?: (value: unknown) => void }).freeFiles = resolve; });
});

const free = ({ onPhone }: Capture) => onPhone((world) => {
  world.files.hold = undefined;
  (globalThis as { freeFiles?: (value: unknown) => void }).freeFiles?.(undefined);
});

/** Let the storage reading the page was opened with answer. */
const unblock = ({ onPhone }: Capture) => onPhone((world) => {
  world.files.gate = Promise.resolve();
  (globalThis as { unblockFiles?: (value: unknown) => void }).unblockFiles?.(undefined);
});

/** The native boundary of the page, with what a flow holds back or answers there in place of the fake phone. */
interface Boundary {
  Capacitor: { nativePromise: (plugin: string, method: string, options: { volume?: string } | undefined) => Promise<unknown> };
  captureNative?: { readonly answers: Map<string, unknown>; readonly stalls: Map<string, Promise<unknown>>; readonly resumes: Map<string, (value: unknown) => void> };
}

/** The phone's plugin answers `method` (or `method:volume`) with `answer` from now on, as `FilesPlugin.java` gives it, and as the fake phone again with none. */
async function answers({ onPhone }: Capture, method: string, answer?: Json) {
  await onPhone((_world, given) => {
    const page = globalThis as unknown as Boundary;
    if (page.captureNative === undefined) {
      const { nativePromise } = page.Capacitor;
      const kept: NonNullable<Boundary["captureNative"]> = { answers: new Map(), stalls: new Map(), resumes: new Map() };
      page.captureNative = kept;
      page.Capacitor.nativePromise = async (plugin, name, options) => {
        await kept.stalls.get(name);
        const found = kept.answers.get(`${name}:${options?.volume ?? "primary"}`) ?? kept.answers.get(name);
        return found === undefined ? nativePromise(plugin, name, options) : found;
      };
    }
    const { name, reply } = given as { name: string; reply: unknown };
    if (reply === null) page.captureNative.answers.delete(name);
    else page.captureNative.answers.set(name, reply);
  }, { name: method, reply: answer ?? null });
}

/** Every call of `method` from now on waits for `resume`. */
async function stall(capture: Capture, method: string) {
  await answers(capture, "none");
  await capture.onPhone((_world, name) => {
    const { captureNative } = globalThis as unknown as Boundary;
    captureNative?.stalls.set(name as string, new Promise((resolve) => { captureNative.resumes.set(name as string, resolve); }));
  }, method);
}

const resume = ({ onPhone }: Capture, method: string) => onPhone((_world, name) => {
  const { captureNative } = globalThis as unknown as Boundary;
  captureNative?.stalls.delete(name as string);
  captureNative?.resumes.get(name as string)?.(undefined);
}, method);

/** What `FilesPlugin.storage` answers for anything that went wrong in a call: it never rejects one. */
const failed = { status: "failed", message: "The operation could not be confirmed." };
/** What it answers for a volume that is no longer there. */
const unmounted = { status: "unavailable", message: "This storage is not mounted." };
/** What `FilesPlugin.storageShare` answers where Android's chooser could not open within its five seconds. */
const unshared = { status: "failed", message: "Sharing could not open." };

/** What eliza's `SelectedDocuments.describeSelected` answers where the document's provider cannot be reached: it never rejects. */
const unreachedProvider = { status: "failed", message: "The document provider is unavailable. Try again." };

/** A phone whose owner has not allowed all-files access: `FilesPlugin.storageState` still answers ready, with no volumes, and every other call is denied. */
const withoutAccess: NonNullable<Flow["phone"]> = (world) => {
  world.files.access = "denied";
  const page = globalThis as unknown as { Capacitor: object };
  type Native = (plugin: string, method: string, options: unknown) => Promise<unknown>;
  let native: Native | undefined;
  Object.defineProperty(page.Capacitor, "nativePromise", {
    configurable: true,
    get: () => native && ((plugin: string, method: string, options: unknown) => plugin === "ElizaFiles" && (method === "storageState" || method === "storageRequestAccess") && world.files.access === "denied"
      ? Promise.resolve({ status: "ready", access: "denied", legacy: false, ...(method === "storageState" ? { volumes: [] } : {}) }) : native?.(plugin, method, options)),
    set: (given: Native) => { native = given; },
  });
};

/** A second of a 440 Hz tone, as a WAV file's bytes. */
function tone(): string {
  const rate = 8000;
  const samples = rate;
  const data = Buffer.alloc(44 + samples);
  data.write("RIFF", 0); data.writeUInt32LE(36 + samples, 4); data.write("WAVE", 8); data.write("fmt ", 12);
  data.writeUInt32LE(16, 16); data.writeUInt16LE(1, 20); data.writeUInt16LE(1, 22); data.writeUInt32LE(rate, 24); data.writeUInt32LE(rate, 28);
  data.writeUInt16LE(1, 32); data.writeUInt16LE(8, 34); data.write("data", 36); data.writeUInt32LE(samples, 40);
  for (let at = 0; at < samples; at += 1) data[44 + at] = 128 + Math.round(100 * Math.sin((2 * Math.PI * 440 * at) / rate));
  return data.toString("base64");
}

export const files: AreaFlows = {
  area: "files",
  flows: [
    {
      id: "edges",
      title: "Storage that is partly read, gone, or will not open",
      stories: ['spec/app/files/index.md, "Story: Browse my storage"'],
      phone: (world) => {
        world.files.stored.push({ volume: "primary", path: "Download/archive.zip", directory: false, mimeType: "application/zip", size: 100, modified: world.files.now });
        world.files.refusing.push("storageOpen");
      },
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await filesAt(capture, "Download");
        await row(page, "archive.zip").click();
        await page.getByText("Android could not open this file").waitFor();
        await shot("Android could not open the zip");
        await page.getByText("Android could not open this file").waitFor({ state: "detached", timeout: 15_000 });
        await onPhone((world) => { world.files.listMost = 1; });
        await options(page, "Refresh");
        await page.getByText("Only part of this place could be read").waitFor();
        await shot("only part of the folder could be read");
        await onPhone((world) => { world.files.listMost = 5_000; });
        await options(page, "Browse storage");
        await tap(page, "Internal storage");
        await row(page, "Documents").click();
        await row(page, "Old").click();
        await page.getByLabel("Folder path").getByText("Old", { exact: true }).waitFor();
        await onPhone((world) => {
          world.files.stored.splice(world.files.stored.findIndex((one) => one.path === "Documents/Old"), 1);
          world.files.changed();
        });
        await page.getByText("That folder is no longer there").waitFor();
        await shot("the folder showing was removed");
      },
    },
    {
      id: "no-access",
      title: "A phone that has not allowed all-files access: FilesPlugin.storageState answers ready, so Files opens as though it were allowed",
      stories: ['spec/app/files/index.md, "Story: Browse my storage"'],
      phone: withoutAccess,
      async run(capture) {
        const { page, shot } = capture;
        await capture.open("Files");
        await button(page, "Images").waitFor();
        await page.waitForTimeout(1500);
        await shot("without access: Files opens as though allowed, with no volume, no count and no Allow");
        await tap(page, "Images");
        await page.getByText("This place cannot be read now").waitFor();
        await shot("without access: a category cannot be read, and nothing says why");
        await capture.press("back");
        await tap(page, "Trash");
        await page.getByText("The Trash cannot be read now").waitFor();
        await shot("without access: the Trash cannot be read, and nothing says why");
      },
    },
    {
      id: "browse",
      title: "Browse storage: volumes, folders, categories",
      stories: ['spec/app/files/index.md, "Story: Browse my storage"'],
      async run(capture) {
        const { page, shot } = capture;
        await capture.open("Files");
        await button(page, "Internal storage").waitFor();
        await shot("Files at the top: volumes, categories, Trash");
        await tap(page, "Internal storage");
        await row(page, "Documents").waitFor();
        await shot("internal storage listed");
        await tap(page, "Files options");
        await shot("folder options menu");
        await page.keyboard.press("Escape");
        await row(page, "Documents").click();
        await row(page, "notes.txt").waitFor();
        await shot("Documents: a folder and a file");
        await row(page, "Old").click();
        await page.getByLabel("Folder path").getByText("Old", { exact: true }).waitFor();
        await shot("an empty folder");
        await options(page, "Browse storage");
        await tap(page, "Images");
        await shot("the Images category, by folder");
        await tap(page, "Open Download");
        await row(page, "beach.jpg").waitFor();
        await shot("Download from the Images group");
        await options(page, "Grid view");
        await shot("Download as a grid");
        await options(page, "List view");
      },
    },
    {
      id: "arrange",
      title: "Sort, lay out and filter a folder",
      stories: [
        'spec/app/files/index.md, "Story: Arrange and filter what I see"',
        'spec/app/files/search.md, "Story: Filter what I see"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        await filesAt(capture, "Download");
        await options(page, "Name Z–A");
        await shot("sorted Z to A");
        await options(page, "Largest first");
        await tap(page, "Files options");
        await shot("sort menu: largest first checked");
        await page.keyboard.press("Escape");
        await options(page, "Filter files");
        await shot("filter controls");
        await filter(page).fill("lease");
        await tap(page, "Filter");
        await button(page, "Clear the filter").waitFor();
        await shot("filtered by text: one found");
        await filter(page).fill("");
        await page.getByLabel("Kind").getByRole("button", { name: "Images" }).click();
        await tap(page, "Filter");
        await shot("filtered by kind: images");
        await filter(page).fill("nothing like it");
        await tap(page, "Filter");
        await page.getByText("No files match.").waitFor();
        await shot("a filter that matches nothing");
        await tap(page, "Clear the filter");
        await shot("filter cleared");
      },
    },

    {
      id: "preview",
      title: "Look at a text file, a PDF and a picture",
      stories: [
        'spec/app/files/preview.md, "Story: Look at a file"',
        'spec/app/files/recent.md, "Story: Find what I opened lately"',
      ],
      phone: (world) => {
        world.files.texts["Documents/notes.txt"] = "Alpha shoot brief\n1. Voice checklist\n2. Calendar hold\n3. Files\n4. Inbox draft\n5. Text reminder\n6. Alpha Compute site\nBring a charged Pixel, tripod, and notebook.\nA last line that is long enough to wrap across the card on a phone screen, as notes often are.\n";
      },
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await onPhone((world, data) => { world.files.texts["Download/beach.jpg"] = atob(data as string); }, photo);
        await filesAt(capture, "Documents");
        await row(page, "notes.txt").click();
        await page.getByRole("dialog", { name: "Preview" }).waitFor();
        await shot("a text file on paper cards");
        await page.mouse.wheel(0, 600);
        await shot("the text file scrolled to its second card");
        await menu(page, "File actions", "Details");
        await shot("the file's details");
        await tap(page, "Close details");
        await tap(page, "Close");
        await options(page, "Browse storage");
        await shot("Recent lists the file just opened");
        await tap(page, "Internal storage");
        await row(page, "Download").click();
        await row(page, "lease.pdf").click();
        await page.getByText("Page 1 of 3").waitFor();
        await shot("a PDF, page 1 of 3");
        await tap(page, "Next page");
        await page.getByText("Page 2 of 3").waitFor();
        await shot("the PDF turned to page 2");
        await tap(page, "Close");
        await row(page, "beach.jpg").click();
        await page.getByRole("dialog", { name: "Preview" }).waitFor();
        await shot("a picture");
        await tap(page, "Close");
        await options(page, "Browse storage");
        await tap(page, "SD card");
        await row(page, "song.mp3").click();
        await page.getByRole("dialog", { name: "Preview" }).waitFor();
        await shot("a song");
        await tap(page, "Close");
        await capture.press("back");
        await page.getByText("Recent").first().waitFor();
        await shot("Recent with four files");
      },
    },
    {
      id: "preview-actions",
      title: "Act on the file I am looking at",
      stories: ['spec/app/files/preview.md, "Story: Act on the file I am looking at"'],
      phone: (world) => {
        world.files.stored.push({ volume: "primary", path: "Download/code.txt", directory: false, mimeType: "text/plain", size: 30, modified: world.files.now });
        world.files.texts["Download/code.txt"] = "A service API key must stay here";
        const brief = "Shoot brief: bring the tripod, two batteries and the lease for signing.";
        world.files.stored.push({ volume: "primary", path: "Download/brief.txt", directory: false, mimeType: "text/plain", size: brief.length, modified: Date.now() });
        world.files.texts["Download/brief.txt"] = brief;
      },
      async run(capture) {
        const { page, shot, press } = capture;
        await filesAt(capture, "Download");
        await row(page, "lease.pdf").click();
        await page.getByText("Page 1 of 3").waitFor();
        await tap(page, "File actions");
        await shot("the file actions menu");
        await page.keyboard.press("Escape");
        await tap(page, "Rename lease.pdf");
        await page.getByRole("dialog").last().getByLabel("Name").fill("lease 2026.pdf");
        await shot("renaming the file shown");
        await onTop(page, "Rename");
        await page.getByText("lease 2026.pdf").first().waitFor();
        await shot("renamed in the viewer");
        await menu(page, "File actions", "Ask Alpha");
        await page.waitForTimeout(1500);
        await shot("a PDF Alpha could not attach");
        await menu(page, "File actions", "Delete");
        await shot("deleting the file shown");
        await onTop(page, "Delete");
        await shot("deleted: back in the folder");
        await unchoose(page);
        await row(page, "code.txt").click();
        await page.getByRole("dialog", { name: "Preview" }).waitFor();
        await tap(page, "File actions");
        await shot("a file holding a secret: no Ask Alpha");
        await page.keyboard.press("Escape");
        await tap(page, "Close");
        await row(page, "brief.txt").click();
        await page.getByRole("dialog", { name: "Preview" }).waitFor();
        await menu(page, "File actions", "Ask Alpha");
        await page.waitForTimeout(1500);
        await shot("a text file handed to Ask Alpha");
        await press("back");
        await page.waitForTimeout(800);
        await menu(page, "File actions", "Add to folder");
        await shot("Add to folder: the destination sheet");
        await press("back");
        await tap(page, "File actions");
        await shot("back from Add to folder: fewer actions offered");
        await page.keyboard.press("Escape");
        await tap(page, "Close");
        await unchoose(page);
        await row(page, "beach.jpg").click();
        await page.getByRole("dialog", { name: "Preview" }).waitFor();
        await menu(page, "File actions", "Share");
        await shot("a picture handed to Android's share sheet, which Android draws: the viewer stays");
        await menu(page, "File actions", "Use in Messages");
        await page.waitForTimeout(1500);
        await shot("a picture offered to Messages");
      },
    },
    {
      id: "access-lost",
      title: "Get a file back when access was lost",
      stories: [
        'spec/app/files/preview.md, "Story: Get a file back when access was lost"',
        'spec/app/files/recent.md, "Story: Pick a file with the system picker"',
      ],
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await filesAt(capture, "Documents");
        await row(page, "notes.txt").click();
        await page.getByRole("dialog", { name: "Preview" }).waitFor();
        await tap(page, "Close");
        await options(page, "Browse storage");
        await onPhone((world) => { world.files.selections.clear(); });
        await page.getByRole("button", { name: "notes.txt", exact: true }).first().click();
        await button(page, "Select again: notes.txt").waitFor();
        await shot("Recent: access to the file ended");
        await onPhone((world) => {
          world.files.stored.push({ volume: "primary", path: "Download/restored.txt", directory: false, mimeType: "text/plain", size: 12, modified: world.files.now });
          world.files.selectedByPicker = "Download/restored.txt";
        });
        await tap(page, "Select again: notes.txt");
        await page.getByRole("dialog", { name: "Preview" }).waitFor();
        await shot("selected again with the system picker");
        await onPhone((world) => { world.files.pickerRenameNeedsReselection = true; });
        await menu(page, "File actions", "Rename");
        await page.getByRole("dialog").last().getByLabel("Name").fill("reselect.txt");
        await onTop(page, "Rename");
        await button(page, "Select again").waitFor();
        await shot("renamed by its provider: select it again");
        await tap(page, "Close");
        await onPhone((world) => {
          world.files.stored.push({ volume: "primary", path: "Download/picked.txt", directory: false, mimeType: "text/plain", size: 12, modified: world.files.now });
          world.files.selectedByPicker = "Download/picked.txt";
        });
        await menu(page, "Files tools", "Open and remember a file");
        await page.getByRole("dialog", { name: "Preview" }).waitFor();
        await shot("a file opened with the system picker");
        await tap(page, "Close");
        await shot("Recent after picking");
      },
    },
    {
      id: "change",
      title: "Move, copy, rename and make folders",
      stories: [
        'spec/app/files/index.md, "Story: Change my files"',
        'spec/app/files/change.md, "Story: Change my files"',
        'spec/app/files/destination.md, "Story: Choose a destination"',
        'spec/app/files/shared.md, "Story: Name files once, and keep draft revisions aligned"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        await filesAt(capture, "Download");
        await choose(page, "lease.pdf");
        await shot("one file selected: the selection bar");
        await tap(page, "Details");
        await shot("details of the selection");
        await capture.press("back");
        await tap(page, "Move");
        await shot("Move to: the folder showing");
        await onTop(page, "Parent folder");
        await onTop(page, "Parent folder");
        await shot("Move to: the volumes, the card unavailable");
        await onTop(page, "Open Internal storage");
        await onTop(page, "Open Documents");
        await onTop(page, "New folder");
        await page.getByRole("dialog").last().getByLabel("Name").fill("Filed copies");
        await shot("a new folder in the destination");
        await onTop(page, "Create");
        await page.getByLabel("Destination path").getByText("Filed copies").waitFor();
        await shot("Move to: inside the new folder");
        await onTop(page, "Parent folder");
        await onTop(page, "Move here");
        await page.waitForTimeout(800);
        await shot("moved: Download keeps the photo");
        await choose(page, "beach.jpg");
        await tap(page, "Copy");
        await onTop(page, "Copy here");
        await page.getByText("Some names are already there").waitFor();
        await shot("a name clash asks first");
        await tap(page, "Keep both");
        await row(page, "beach (1).jpg").waitFor();
        await shot("kept both copies");
        await choose(page, "beach (1).jpg");
        await tap(page, "Rename");
        await page.getByRole("dialog").last().getByLabel("Name").fill("beach.jpg");
        await shot("a rename to a name already there is refused");
        await page.getByRole("dialog").last().getByLabel("Name").fill("");
        await shot("an empty name: Rename not offered");
        await page.getByRole("dialog").last().getByLabel("Name").fill("dunes.jpg");
        await onTop(page, "Rename");
        await row(page, "dunes.jpg").waitFor();
        await shot("renamed to dunes.jpg");
        await unchoose(page);
        await shot("after the rename: still choosing, nothing chosen");
        await unchoose(page);
        await options(page, "New folder");
        await page.getByRole("dialog").last().getByLabel("Name").fill("Taxes");
        await onTop(page, "Create");
        await row(page, "Taxes").waitFor();
        await choose(page, "beach.jpg", "dunes.jpg", "Taxes");
        await shot("three chosen, a folder among them");
        await tap(page, "Select all");
        await shot("everything chosen");
      },
    },
    {
      id: "share",
      title: "Share what I selected",
      stories: ['spec/app/files/change.md, "Story: Share what I selected"'],
      async run(capture) {
        const { page, shot } = capture;
        await filesAt(capture, "Download");
        await choose(page, "beach.jpg");
        await tap(page, "Share");
        await shot("the share sheet");
        await tap(page, "Share to an app");
        await page.waitForTimeout(800);
        await shot("shared through Android's chooser");
        await tap(page, "Share");
        await onTop(page, "Copy");
        await page.waitForTimeout(800);
        await shot("copied as text");
        await tap(page, "Share");
        await capture.press("back");
        await shot("the sheet closed by Back, the selection kept");
      },
    },
    {
      id: "trash",
      title: "Delete into the Trash, bring back, erase for good",
      stories: [
        'spec/app/files/trash.md, "Story: Delete into the Trash"',
        'spec/app/files/trash.md, "Story: See what is in the Trash"',
        'spec/app/files/trash.md, "Story: Bring something back"',
        'spec/app/files/trash.md, "Story: Erase for good"',
      ],
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await filesAt(capture, "Download");
        await choose(page, "lease.pdf");
        await tap(page, "Delete");
        await shot("delete asks first");
        await onTop(page, "Delete");
        await button(page, "Undo").waitFor();
        await shot("moved to Trash, Undo offered");
        await tap(page, "Undo");
        await shot("Undo pressed: the notice gone");
        await row(page, "lease.pdf").waitFor();
        await unchoose(page);
        await shot("undone: the phone told of it and the file is back by itself");
        await choose(page, "beach.jpg");
        await tap(page, "Delete");
        await onTop(page, "Delete");
        await unchoose(page);
        await options(page, "Browse storage");
        await shot("the Trash counts one");
        await tap(page, "Trash");
        await shot("the Trash with one item");
        await row(page, "beach.jpg").or(button(page, "beach.jpg")).first().click();
        await shot("a Trash item's details");
        await onTop(page, "Restore");
        await shot("restored: the Trash is empty");
        await onPhone((world) => {
          const at = (path: string, volume = "primary") => ({ volume, path, directory: false, mimeType: "text/plain", size: 1, modified: world.files.now });
          world.files.trash.push({ id: "9", was: at("Download/old.txt"), deletedAt: world.files.now }, { id: "10", was: at("Download/a.txt"), deletedAt: world.files.now }, { id: "11", was: at("b.txt", "card"), deletedAt: world.files.now - 20 * 86_400_000 });
        });
        await tap(page, "Refresh");
        await button(page, "old.txt").waitFor();
        await shot("three items in the Trash, days left beside each");
        await tap(page, "old.txt");
        await onTop(page, "Delete now");
        await shot("erase one item: asked first");
        await onTop(page, "Delete");
        await shot("erased for good");
        await tap(page, "Select items");
        await tap(page, "Select a.txt");
        await shot("marking items in the Trash");
        await tap(page, "Restore");
        await page.waitForTimeout(1000);
        await shot("the marked item restored");
        await onPhone((world) => {
          world.files.refusing.push("storageRestore");
          world.files.trash.push({ id: "12", was: { volume: "primary", path: "Download/c.txt", directory: false, mimeType: "text/plain", size: 1, modified: world.files.now }, deletedAt: world.files.now });
        });
        await tap(page, "Refresh");
        await button(page, "c.txt").waitFor();
        await tap(page, "Restore all");
        await page.getByText("The phone did not do all of it").waitFor();
        await shot("restore refused by the phone");
        await onPhone((world) => { world.files.refusing.splice(0); });
        await tap(page, "Empty");
        await shot("Empty Trash asks first");
        await onTop(page, "Empty");
        await page.getByText("Trash is empty").waitFor();
        await shot("the Trash emptied");
      },
    },
    {
      id: "restart",
      title: "Come back after a restart",
      stories: [
        'spec/app/files/index.md, "Story: Come back after a restart"',
        'spec/app/files/change.md, "Story: Come back to my changes after a restart"',
        'spec/app/files/trash.md, "Story: Come back to the Trash after a restart"',
        'spec/app/files/preview.md, "Story: Come back to a preview after a restart"',
      ],
      phone: (world) => {
        for (const name of ["agenda", "budget", "zoning"]) {
          world.files.stored.push({ volume: "primary", path: `Documents/${name}.txt`, directory: false, mimeType: "text/plain", size: 40, modified: world.files.now });
        }
      },
      async run(capture) {
        const { page, shot } = capture;
        await filesAt(capture, "Documents");
        await shot("Documents before it is arranged: a list, A to Z");
        await options(page, "Name Z–A");
        await options(page, "Grid view");
        await shot("sorted Z to A, as a grid");
        await row(page, "notes.txt").click();
        await page.getByRole("dialog", { name: "Preview" }).waitFor();
        await shot("before the restart: a preview over a grid");
        await page.reload();
        await row(page, "notes.txt").waitFor({ timeout: 60_000 });
        await shot("after the restart: the place, the grid and the sort kept, no preview");
        await tap(page, "Files options");
        await shot("after the restart: the menu still has Name Z to A checked");
        await page.keyboard.press("Escape");
        await choose(page, "notes.txt");
        await tap(page, "Share");
        await shot("a share sheet open before the next restart");
        await page.reload();
        await row(page, "notes.txt").waitFor({ timeout: 60_000 });
        await shot("after it: the sheet and the selection gone");
        await capture.press("back");
        await capture.press("back");
        await tap(page, "Trash");
        await shot("the Trash after the restart");
      },
    },

    {
      id: "agent",
      title: "Let the agent read and change my files",
      stories: ['spec/app/files/index.md, "Story: Let the agent read my files"'],
      async run(capture) {
        const { page, shot, world } = capture;
        await filesAt(capture, "Download");
        await tap(page, "Open conversation");
        await page.waitForTimeout(800);
        proposes(world, "asked-filter", { type: "files_filter", kind: "pdf", folder: "Download" }, "I found a Files action.", true);
        await say(page, "only the pdfs from my downloads please");
        await page.getByText("Showing 1 item in Files.").waitFor({ timeout: 30_000 });
        await shot("the agent filtered Files as asked");
        proposes(world, "move-lease", { type: "files_move", paths: ["Download/lease.pdf"], dest: "Documents" }, reviewed, false);
        await say(page, "put the lease in my documents");
        await button(page, "Approve").waitFor({ timeout: 30_000 });
        await shot("a move the agent proposed, waiting for approval");
        await tap(page, "Approve");
        await page.waitForTimeout(2000);
        await shot("approved: the lease moved");
        await tap(page, "Minimize chat");
        await shot("Files after the agent's changes");
      },
    },
    {
      id: "scan",
      title: "Scan a document: pages, edges, text, PDF",
      stories: [
        'spec/app/files/scan.md, "Story: Arrange the pages"',
        'spec/app/files/correction.md, "Story: Correct a page\'s edges"',
        'spec/app/files/scan.md, "Story: Read and correct the text on a page"',
        'spec/app/files/scanText.md, "Story: Use the text on my pages"',
        'spec/app/files/scan.md, "Story: Make the PDF, and keep the photo"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        const first = await paper(page, ["Dinner at Nopa", "Friday, December 4, 2026 at 7:00 PM", "560 Divisadero St, San Francisco", "Book at https://tables.example/nopa"]);
        const second = await paper(page, ["Lease renewal", "The tenant agrees to renew for twelve months.", "Signed on November 20, 2026."]);
        await capture.open("Files");
        await button(page, "Internal storage").waitFor();
        await menu(page, "Files tools", "Scan document");
        const scanner = page.getByRole("dialog", { name: "Scan document" });
        await scanner.waitFor();
        await shot("the scanner with no pages");
        await page.locator('input[aria-label="Add page"]').setInputFiles(first);
        await scanner.getByRole("img", { name: "Document page 1" }).waitFor();
        await page.locator('input[aria-label="Add page"]').setInputFiles(second);
        await scanner.getByRole("img", { name: "Document page 2" }).waitFor();
        await shot("two pages scanned");
        await tap(page, "Move page 1 later");
        await shot("pages swapped");
        await tap(page, "Correct page 2");
        await page.waitForTimeout(800);
        await shot("correcting a page's edges");
        await onTop(page, "Apply");
        await page.waitForTimeout(800);
        await shot("edges corrected");
        await scanner.getByRole("button", { name: "Read text" }).last().click();
        await page.waitForTimeout(8000);
        await shot("text read from the page");
        await scanner.getByText("Review page text").last().click();
        await shot("the page's text to review, line by line");
        const line = scanner.getByLabel("Line 1", { exact: true }).last();
        await line.fill("Dinner at Nopa with Sam");
        await line.press("Tab");
        await shot("a line of the text corrected");
        await tap(page, "Review links");
        await shot("the links found on the page");
        await page.keyboard.press("Escape");
        await tap(page, "Suggest event");
        await page.waitForTimeout(3000);
        await shot("an event suggested from the page");
        await tap(page, "Make note");
        await page.waitForTimeout(800);
        await shot("a note made from the scanned text");
        await page.keyboard.press("Escape");
        await tap(page, "Searchable PDF");
        await page.waitForTimeout(1500);
        await shot("a searchable PDF: its text to review");
        await page.keyboard.press("Escape");
        await page.waitForTimeout(500);
        await tap(page, "Save PDF");
        await page.waitForTimeout(3000);
        await shot("the PDF saved");
      },
    },
    {
      id: "scan-draft",
      title: "Keep the scan as I work, leave and come back",
      stories: [
        'spec/app/files/scan.md, "Story: Keep the scan as I work"',
        'spec/app/files/scanDraft.md, "Story: Keep the scan as I work"',
        'spec/app/files/scan.md, "Story: Leave the scan and come back"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        const sheet = await paper(page, ["Receipt", "Coffee 4.50", "Bagel 3.25", "Total 7.75"]);
        await capture.open("Files");
        await button(page, "Internal storage").waitFor();
        await menu(page, "Files tools", "Scan document");
        const scanner = page.getByRole("dialog", { name: "Scan document" });
        await page.locator('input[aria-label="Add page"]').setInputFiles(sheet);
        await scanner.getByRole("img", { name: "Document page 1" }).waitFor();
        await scanner.getByText("Draft options").click();
        await page.waitForTimeout(800);
        await shot("the scan kept as a draft as I work");
        await tap(page, "Close document");
        await shot("the scan left");
        await menu(page, "Files tools", "Scan document");
        await page.waitForTimeout(1000);
        await shot("coming back: the saved draft offered");
        await scanner.getByRole("button", { name: /Resume draft/ }).first().click();
        await page.waitForTimeout(800);
        await shot("the draft resumed");
        await page.reload();
        await button(page, "Internal storage").waitFor({ timeout: 60_000 });
        await shot("after a restart: Files again, the scan closed");
        await menu(page, "Files tools", "Scan document");
        await page.waitForTimeout(1200);
        await shot("after a restart: the draft still offered");
        await scanner.getByText("Draft options").click();
        await page.getByRole("button", { name: "Delete draft" }).first().click();
        await shot("deleting the draft asks first");
        await onTop(page, "Delete draft");
        await page.waitForTimeout(800);
        await shot("the draft deleted");
      },
    },
    {
      id: "storage-states",
      title: "Storage being read, a folder unreadable (FilesPlugin answers failed), and the Trash counted",
      stories: ['spec/app/files/index.md, "Story: Browse my storage"'],
      phone: (world) => {
        world.files.gate = new Promise((resolve) => { (globalThis as { unblockFiles?: (value: unknown) => void }).unblockFiles = resolve; });
        for (const [at, name] of ["old receipt.txt", "draft.txt"].entries()) {
          world.files.trash.push({ id: String(100 + at), was: { volume: "primary", path: `Download/${name}`, directory: false, mimeType: "text/plain", size: 120, modified: world.files.now }, deletedAt: world.files.now });
        }
      },
      async run(capture) {
        const { page, shot } = capture;
        await capture.open("Files");
        await page.waitForTimeout(1500);
        await shot("reading the storage: the access card shows meanwhile");
        await unblock(capture);
        await button(page, "Internal storage").waitFor();
        await shot("the storage read: the Trash row counts two");
        await stall(capture, "storageList");
        await tap(page, "Internal storage");
        await page.getByText("Loading…").first().waitFor();
        await shot("reading a folder");
        await answers(capture, "storageList", failed);
        await resume(capture, "storageList");
        await page.getByText("This place cannot be read now").waitFor();
        await shot("the folder cannot be read now");
        await answers(capture, "storageList");
      },
    },
    {
      id: "unsupported",
      title: "A phone whose storage Files cannot use",
      stories: ['spec/app/files/index.md, "Story: Browse my storage"'],
      phone: (world) => {
        world.files.access = "unsupported";
      },
      async run({ page, shot, open }) {
        await open("Files");
        await page.getByText("Storage unavailable").waitFor();
        await shot("storage unavailable on this phone");
      },
    },
    {
      id: "from-browser",
      title: "Browser's Downloads open Files at Download",
      stories: ['spec/app/files/index.md, "Story: Browse my storage"'],
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await capture.open("Browser");
        await button(page, "Menu").waitFor();
        await page.waitForTimeout(800);
        await tap(page, "Menu");
        await tap(page, "Downloads");
        await onPhone((world) => { world.browser.showInFiles?.(); });
        await row(page, "lease.pdf").waitFor();
        await shot("Files opened at Download from the Browser");
        await capture.press("back");
        await button(page, "Menu").waitFor();
        await shot("Back: the Browser again");
      },
    },
    {
      id: "filter-follows",
      title: "A filter that follows me, is searching, fails, or stops short on an SD card whose folders are not searched",
      stories: [
        'spec/app/files/index.md, "Story: Arrange and filter what I see"',
        'spec/app/files/search.md, "Story: Filter what I see"',
      ],
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await filesAt(capture, "Download");
        await options(page, "Filter files");
        await filter(page).fill("e");
        await tap(page, "Filter");
        await button(page, "Clear the filter").waitFor();
        await shot("Download filtered: two found");
        await page.getByLabel("Folder path").getByRole("button", { name: "Internal storage" }).click();
        await page.getByRole("group", { name: "Found" }).getByRole("button", { name: "notes.txt" }).waitFor();
        await shot("the filter follows to Internal storage, asked again there");
        await page.getByRole("group", { name: "Found" }).getByRole("button", { name: "notes.txt" }).click();
        await page.getByRole("dialog", { name: "Preview" }).waitFor();
        await shot("a found file opened");
        await tap(page, "Close");
        await hold(capture);
        await options(page, "Filter files");
        await filter(page).fill("lease");
        await tap(page, "Filter");
        await page.getByText("Searching…").waitFor();
        await shot("searching");
        await free(capture);
        await button(page, "lease.pdf").waitFor();
        await answers(capture, "storageQuery", failed);
        await filter(page).fill("beach");
        await tap(page, "Filter");
        await page.getByText("The search could not finish").waitFor();
        await shot("the search could not finish");
        await answers(capture, "storageQuery");
        await onPhone((world) => { world.files.stored.push({ volume: "card", path: "Music", directory: true, mimeType: "", size: 0, modified: world.files.now }); });
        await tap(page, "Clear the filter");
        await capture.press("back");
        await tap(page, "SD card");
        await row(page, "Music").waitFor();
        await options(page, "Filter files");
        await filter(page).fill("lease");
        await tap(page, "Filter");
        await page.getByText("Nothing found in what the phone could search").waitFor();
        await shot("nothing found in what the phone could search");
        await filter(page).fill("song");
        await tap(page, "Filter");
        await page.getByText("Only part of this place could be searched").waitFor();
        await shot("only part of this place could be searched");
      },
    },
    {
      id: "change-outcomes",
      title: "Changes partly done, failed (FilesPlugin answers failed and never rejects), under way, replaced",
      stories: [
        'spec/app/files/index.md, "Story: Change my files"',
        'spec/app/files/change.md, "Story: Change my files"',
        'spec/app/files/destination.md, "Story: Choose a destination"',
      ],
      phone: (world) => {
        for (const name of ["a.txt", "b.txt"]) world.files.stored.push({ volume: "primary", path: `Download/${name}`, directory: false, mimeType: "text/plain", size: 40, modified: world.files.now });
        world.files.stored.push({ volume: "primary", path: "Documents/beach.jpg", directory: false, mimeType: "image/jpeg", size: 900, modified: world.files.now });
      },
      async run(capture) {
        const { page, shot } = capture;
        const intoDocuments = async (confirm: string) => {
          await onTop(page, "Parent folder");
          await onTop(page, "Open Documents");
          await page.getByLabel("Destination path").getByText("Documents").waitFor();
          await onTop(page, confirm);
        };
        await filesAt(capture, "Download");
        await refuse(capture, "storageTransfer:partly");
        await choose(page, "a.txt", "b.txt");
        await tap(page, "Move");
        await intoDocuments("Move here");
        await page.getByText("The phone could not move them").waitFor();
        await shot("a move partly done: one moved, the phone kept the other");
        await refuse(capture);
        await unchoose(page);
        await answers(capture, "storageTransfer", failed);
        await choose(page, "b.txt");
        await tap(page, "Copy");
        await intoDocuments("Copy here");
        await page.getByText("The phone could not copy them").waitFor();
        await shot("a copy the phone failed at is told as refused");
        await answers(capture, "storageTransfer");
        await unchoose(page);
        await hold(capture);
        await choose(page, "beach.jpg");
        await tap(page, "Copy");
        await intoDocuments("Copy here");
        await page.getByText("Some names are already there").waitFor();
        await shot("a copy whose name is taken: Replace offered");
        await tap(page, "Replace");
        await page.waitForTimeout(600);
        await shot("a change under way");
        await free(capture);
        await page.waitForTimeout(1200);
        await shot("replaced in Documents");
        await unchoose(page);
        await stall(capture, "storageList");
        await choose(page, "lease.pdf");
        await tap(page, "Move");
        await page.waitForTimeout(1000);
        await shot("Move to: reading the folder");
        await answers(capture, "storageList", failed);
        await resume(capture, "storageList");
        await page.getByText("This folder cannot be read now").waitFor();
        await shot("Move to: the folder cannot be read now");
        await answers(capture, "storageList");
        await onTop(page, "Cancel");
      },
    },
    {
      id: "share-outcomes",
      title: "Share by email, refused, or sent nothing",
      stories: ['spec/app/files/change.md, "Story: Share what I selected"', 'spec/app/files/index.md, "Story: Change my files"'],
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await capture.open("Inbox");
        await page.waitForTimeout(3000);
        await capture.press("home");
        await filesAt(capture, "Download");
        await choose(page, "lease.pdf");
        await tap(page, "Share");
        await shot("the share sheet with Inbox set up: no Email offered");
        await capture.press("back");
        await unchoose(page);
        await stall(capture, "storageShare");
        await answers(capture, "storageShare", unshared);
        await choose(page, "beach.jpg");
        await tap(page, "Share");
        await tap(page, "Share to an app");
        await page.waitForTimeout(5000);
        await resume(capture, "storageShare");
        await page.getByText("Android could not open sharing").waitFor();
        await shot("Android did not open its chooser in five seconds: told as not opened");
        await answers(capture, "storageShare");
        await tap(page, "Share");
        await onPhone((world) => {
          world.files.stored.splice(world.files.stored.findIndex((one) => one.path === "Download/beach.jpg"), 1);
          world.files.changed();
        });
        await page.getByText("The selection changed, so nothing was shared").waitFor();
        await shot("the selection changed: nothing was shared");
      },
    },
    {
      id: "trash-jobs",
      title: "Deletions waiting, partly done, and unknown as the SD card goes (FilesPlugin answers unavailable); the undo moment passing",
      stories: ['spec/app/files/trash.md, "Story: Delete into the Trash"'],
      phone: (world) => {
        for (const name of ["a.txt", "b.txt", "c.txt"]) world.files.stored.push({ volume: "primary", path: `Download/${name}`, directory: false, mimeType: "text/plain", size: 40, modified: world.files.now });
      },
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await filesAt(capture, "Download");
        await hold(capture);
        await choose(page, "a.txt");
        await tap(page, "Delete");
        await onTop(page, "Delete");
        await page.waitForTimeout(500);
        await shot("a deletion under way");
        await unchoose(page);
        await choose(page, "b.txt");
        await tap(page, "Delete");
        await onTop(page, "Delete");
        await page.waitForTimeout(500);
        await shot("a second deletion waits its turn");
        await free(capture);
        await button(page, "Undo").waitFor();
        await shot("both moved to the Trash, Undo offered");
        await button(page, "Undo").waitFor({ state: "detached", timeout: 15_000 });
        await shot("the moment to undo has passed");
        await unchoose(page);
        await refuse(capture, "storageTrash:partly");
        await choose(page, "c.txt", "beach.jpg");
        await tap(page, "Delete");
        await onTop(page, "Delete");
        await page.waitForTimeout(1200);
        await shot("a deletion partly done: one stays");
        await unchoose(page);
        await refuse(capture);
        await button(page, "Undo").waitFor({ state: "detached", timeout: 15_000 });
        await answers(capture, "storageTrashList:card", unmounted);
        await choose(page, "lease.pdf");
        await tap(page, "Delete");
        await onTop(page, "Delete");
        await page.waitForTimeout(1500);
        await shot("a deletion left unknown: the SD card was pulled out as the Trash was read back, and Files says nothing");
        await answers(capture, "storageTrashList:card");
        await onPhone((world) => { world.files.volumes.splice(1); });
        await unchoose(page);
        await options(page, "Browse storage");
        await tap(page, "Trash");
        await page.waitForTimeout(800);
        await shot("the Trash says Alpha cannot tell how far the phone got");
      },
    },
    {
      id: "trash-states",
      title: "The Trash being read, unreadable, restoring all, erasing the marked",
      stories: [
        'spec/app/files/trash.md, "Story: See what is in the Trash"',
        'spec/app/files/trash.md, "Story: Bring something back"',
        'spec/app/files/trash.md, "Story: Erase for good"',
      ],
      phone: (world) => {
        for (const [at, name] of ["old receipt.txt", "draft.txt", "notes copy.txt"].entries()) {
          world.files.trash.push({ id: String(100 + at), was: { volume: "primary", path: `Download/${name}`, directory: false, mimeType: "text/plain", size: 120, modified: world.files.now }, deletedAt: world.files.now - at * 86_400_000 });
        }
      },
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await capture.open("Files");
        await button(page, "Internal storage").waitFor();
        await hold(capture);
        await tap(page, "Trash");
        await page.getByText("Loading…").first().waitFor();
        await shot("reading the Trash");
        await free(capture);
        await button(page, "draft.txt").waitFor();
        await answers(capture, "storageTrashList", failed);
        await tap(page, "Refresh");
        await page.getByText("The Trash cannot be read now").waitFor();
        await shot("the Trash cannot be read now");
        await answers(capture, "storageTrashList");
        await tap(page, "Refresh");
        await button(page, "draft.txt").waitFor();
        await tap(page, "Select items");
        await tap(page, "Select draft.txt");
        await tap(page, "Select notes copy.txt");
        await tap(page, "Delete forever");
        await shot("erase the two marked: asked first");
        await onTop(page, "Delete");
        await page.waitForTimeout(800);
        await shot("the two marked erased");
        await onPhone((world) => {
          for (const [at, name] of ["map.pdf", "song draft.txt"].entries()) {
            world.files.trash.push({ id: String(200 + at), was: { volume: "primary", path: `Download/${name}`, directory: false, mimeType: "text/plain", size: 80, modified: world.files.now }, deletedAt: world.files.now });
          }
        });
        await tap(page, "Refresh");
        await button(page, "map.pdf").waitFor();
        await tap(page, "Empty");
        await onPhone((world) => {
          world.files.trash.push({ id: "300", was: { volume: "primary", path: "Download/late.txt", directory: false, mimeType: "text/plain", size: 10, modified: world.files.now }, deletedAt: world.files.now });
          world.files.changed();
        });
        await page.waitForTimeout(1500);
        await shot("Empty Trash asked while the Trash changed");
        await capture.press("back");
        await tap(page, "Refresh");
        await button(page, "late.txt").waitFor();
        await hold(capture);
        await tap(page, "Restore all");
        await page.waitForTimeout(600);
        await shot("restoring all: the items on their way back");
        await free(capture);
        await page.getByText("Trash is empty").first().waitFor();
        await shot("all restored: the Trash is empty");
        await answers(capture, "storageState", { status: "ready", access: "denied", legacy: false, volumes: [] });
        await onPhone((world) => { world.files.access = "denied"; });
        await tap(page, "Refresh");
        await page.waitForTimeout(1200);
        await shot("the Trash without access");
      },
    },
    {
      id: "restart-cut-off",
      title: "A restart cuts off a move, an undo and a restore",
      stories: [
        'spec/app/files/index.md, "Story: Come back after a restart"',
        'spec/app/files/change.md, "Story: Come back to my changes after a restart"',
        'spec/app/files/trash.md, "Story: Come back to the Trash after a restart"',
      ],
      phone: (world) => {
        world.files.trash.push({ id: "100", was: { volume: "primary", path: "Download/old receipt.txt", directory: false, mimeType: "text/plain", size: 120, modified: world.files.now }, deletedAt: world.files.now });
      },
      async run(capture) {
        const { page, shot } = capture;
        const restarted = async () => {
          await page.reload();
          await page.getByRole("region", { name: "Files" }).or(page.getByLabel("Files", { exact: true })).first().waitFor({ timeout: 60_000 });
          await page.waitForTimeout(1500);
        };
        await filesAt(capture, "Download");
        await hold(capture);
        await choose(page, "lease.pdf");
        await tap(page, "Move");
        await onTop(page, "Parent folder");
        await onTop(page, "Open Documents");
        await onTop(page, "Move here");
        await page.waitForTimeout(600);
        await shot("before the restart: a move under way");
        await restarted();
        await shot("after the restart: the move cut off, reported unknown");
        await unchoose(page);
        await choose(page, "beach.jpg");
        await tap(page, "Copy");
        await onTop(page, "Copy here");
        await page.getByText("Some names are already there").waitFor();
        await shot("before the restart: a name clash asks");
        await restarted();
        await shot("after the restart: the name clash closed");
        await unchoose(page);
        await choose(page, "beach.jpg");
        await tap(page, "Delete");
        await onTop(page, "Delete");
        await button(page, "Undo").waitFor();
        await shot("before the restart: Undo offered");
        await restarted();
        await shot("after the restart: no Undo");
        await unchoose(page);
        await options(page, "Browse storage");
        await tap(page, "Trash");
        await button(page, "old receipt.txt").waitFor();
        await hold(capture);
        await tap(page, "old receipt.txt");
        await onTop(page, "Restore");
        await page.waitForTimeout(600);
        await shot("before the restart: a restore under way");
        await restarted();
        await tap(page, "Trash");
        await page.waitForTimeout(1000);
        await shot("after the restart: the restore cut off, reported unknown");
      },
    },
    {
      id: "preview-media",
      title: "A picture, a song playing, a locked PDF, a PDF too slow",
      stories: ['spec/app/files/preview.md, "Story: Look at a file"'],
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await onPhone((world, data) => {
          world.files.texts["Download/beach.jpg"] = atob((data as string[])[0] ?? "");
          world.files.texts["song.mp3"] = atob((data as string[])[1] ?? "");
        }, [photo, tone()]);
        await filesAt(capture, "Download");
        await row(page, "beach.jpg").click();
        await page.getByRole("img", { name: "beach.jpg" }).waitFor();
        await page.waitForTimeout(800);
        await shot("a picture");
        await tap(page, "Close");
        await options(page, "Browse storage");
        await tap(page, "SD card");
        await row(page, "song.mp3").click();
        await page.getByRole("dialog", { name: "Preview" }).waitFor();
        await page.waitForTimeout(800);
        await shot("a song, ready to play");
        await tap(page, "Play");
        await page.waitForTimeout(600);
        await shot("the song playing");
        await tap(page, "Pause");
        await page.waitForTimeout(400);
        await shot("the song paused");
        await tap(page, "Close");
        await capture.press("back");
        await refuse(capture, "pdfSelected:locked");
        await tap(page, "Internal storage");
        await row(page, "Download").click();
        await row(page, "lease.pdf").click();
        await page.getByText("This PDF is locked").waitFor();
        await shot("a locked PDF");
        await tap(page, "Close");
        await refuse(capture);
        await hold(capture);
        await row(page, "lease.pdf").click();
        await page.getByText("This PDF took too long to open").waitFor({ timeout: 40_000 });
        await shot("a PDF that took too long to open");
        await free(capture);
        await tap(page, "Close");
        await row(page, "beach.jpg").click();
        await page.getByRole("img", { name: "beach.jpg" }).waitFor();
        await onPhone((world) => {
          const shown = world.files.stored.find((one) => one.path === "Download/beach.jpg");
          if (shown !== undefined) shown.modified = world.files.now + 60_000;
          world.files.changed();
        });
        await page.waitForTimeout(1500);
        await shot("the picture changed while shown");
      },
    },
    {
      id: "recent-more",
      title: "Reopen, forget, and lose a file from Recent",
      stories: ['spec/app/files/recent.md, "Story: Find what I opened lately"'],
      async run(capture) {
        const { page, shot } = capture;
        await filesAt(capture, "Download");
        await row(page, "lease.pdf").click();
        await page.getByText("Page 1 of 3").waitFor();
        await tap(page, "Close");
        await row(page, "beach.jpg").click();
        await page.getByRole("dialog", { name: "Preview" }).waitFor();
        await tap(page, "Close");
        await options(page, "Browse storage");
        await page.getByRole("group", { name: "Recent" }).getByRole("button", { name: "lease.pdf" }).click();
        await page.getByText("Page 1 of 3").waitFor();
        await shot("reopened from Recent");
        await menu(page, "File actions", "Forget");
        await page.waitForTimeout(800);
        await shot("forgotten: Recent without it");
        await tap(page, "Internal storage");
        await row(page, "Download").click();
        await choose(page, "beach.jpg");
        await tap(page, "Delete");
        await onTop(page, "Delete");
        await unchoose(page);
        await options(page, "Browse storage");
        await page.waitForTimeout(800);
        await shot("a file sent to the Trash leaves Recent");
      },
    },
    {
      id: "preview-handoffs",
      title: "Hand the file shown to Inbox, Messages or Android",
      stories: ['spec/app/files/preview.md, "Story: Act on the file I am looking at"'],
      async run(capture) {
        const { page, shot, onPhone } = capture;
        const poster = await paper(page, ["Garage sale", "Saturday 9 to 1", "12 Hill Road"]);
        await onPhone((world, data) => {
          const bytes = atob(data as string);
          world.files.stored.push({ volume: "primary", path: "Download/poster.png", directory: false, mimeType: "image/png", size: bytes.length, modified: world.files.now });
          world.files.texts["Download/poster.png"] = bytes;
        }, poster.buffer.toString("base64"));
        await capture.open("Inbox");
        await page.waitForTimeout(3000);
        await capture.press("home");
        await filesAt(capture, "Download");
        await row(page, "poster.png").click();
        await page.getByRole("img", { name: "poster.png" }).waitFor();
        await tap(page, "File actions");
        await shot("a picture's actions: Email, Messages, Android");
        await page.getByRole("menuitem", { name: "Use in email" }).click();
        await page.waitForTimeout(1500);
        await shot("offered to Inbox for review");
        await capture.press("home");
        await capture.open("Files");
        await row(page, "poster.png").click();
        await page.getByRole("img", { name: "poster.png" }).waitFor();
        await menu(page, "File actions", "Use in Messages");
        await page.waitForTimeout(1500);
        await shot("offered to Messages: choose who gets it");
        await capture.press("home");
        await capture.open("Files");
        await row(page, "poster.png").click();
        await page.getByRole("img", { name: "poster.png" }).waitFor();
        await menu(page, "File actions", "Open in Android");
        await page.waitForTimeout(800);
        await shot("opened in Android's app for it: Files stays as it was");
      },
    },
    {
      id: "agent-more",
      title: "The agent opens what I name, by path or place in the list, and a stale approval",
      stories: [
        'spec/app/files/index.md, "Story: Let the agent read my files"',
        'spec/app/files/search.md, "Story: Filter what I see"',
        'spec/app/files/index.md, "Story: Change my files"',
      ],
      async run(capture) {
        const { page, shot, world } = capture;
        await filesAt(capture, "Download");
        await converse(page);
        await page.waitForTimeout(800);
        proposes(world, "dated-filter", { type: "files_filter", kind: "pdf", folder: "Download", from: new Date(Date.now() - 3 * 86_400_000).toISOString(), to: new Date(Date.now() + 86_400_000).toISOString() }, "I found a Files action.", true);
        await say(page, "pdfs in my downloads from this week");
        await page.getByText(/Showing \d+ items? in Files\./).first().waitFor({ timeout: 30_000 });
        await tap(page, "Minimize chat");
        await page.waitForTimeout(600);
        await shot("filtered by kind and a date range");
        await converse(page);
        proposes(world, "first-shown", { type: "files_open", shown: 1 }, "Opening the first one.", true);
        await say(page, "open the first one");
        await page.getByRole("dialog", { name: "Preview" }).waitFor({ timeout: 30_000 });
        await page.waitForTimeout(800);
        await shot("the first file shown, opened by its place in the list");
        await converse(page);
        proposes(world, "exact-notes", { type: "files_open", path: "Documents/notes.txt" }, "", false);
        await say(page, "open Documents/notes.txt");
        await button(page, "Approve").waitFor({ timeout: 30_000 });
        await shot("with a file open, the exact file asked for waits for my approval");
        await tap(page, "Approve");
        await page.waitForTimeout(2000);
        if (await button(page, "Minimize chat").isVisible()) await tap(page, "Minimize chat");
        await page.waitForTimeout(600);
        await shot("approved: what Files shows after opening the exact file");
        if (await button(page, "Close").isVisible()) await tap(page, "Close");
        if (await button(page, "Clear the filter").isVisible()) await tap(page, "Clear the filter");
        if (await button(page, "Files options").isVisible()) await options(page, "Browse storage");
        await tap(page, "Internal storage");
        await row(page, "Download").click();
        await row(page, "lease.pdf").waitFor();
        await converse(page);
        proposes(world, "move-stale", { type: "files_move", paths: ["Download/lease.pdf"], dest: "Documents" }, reviewed, false);
        await say(page, "put the lease in my documents");
        await button(page, "Approve").waitFor({ timeout: 30_000 });
        await tap(page, "Minimize chat");
        await capture.press("back");
        await row(page, "Documents").click();
        await row(page, "notes.txt").waitFor();
        await converse(page);
        await page.waitForTimeout(800);
        await shot("Files moved on: the move's card");
        if (await button(page, "Approve").isVisible()) {
          await tap(page, "Approve");
          await page.waitForTimeout(2000);
          await shot("approved after Files moved on: refused");
        }
      },
    },
    {
      id: "agent-away",
      title: "The agent asked from Home: a notice to open Files, and Files opened for me",
      stories: [
        'spec/app/files/index.md, "Story: Let the agent read my files"',
        'spec/app/files/index.md, "Story: Change my files"',
      ],
      async run(capture) {
        const { page, shot, world } = capture;
        await capture.home();
        await tap(page, "Open conversation");
        await page.waitForTimeout(800);
        proposes(world, "move-away", { type: "files_move", paths: ["Download/lease.pdf"], dest: "Documents" }, reviewed, false);
        await say(page, "put the lease in my documents");
        await page.getByText("Open Files to review this action.").waitFor({ timeout: 30_000 });
        await shot("a change asked away from Files: open Files to review it");
        await tap(page, "Minimize chat");
        await capture.open("Files");
        await button(page, "Internal storage").waitFor();
        await tap(page, "Open conversation");
        await button(page, "Approve").waitFor({ timeout: 30_000 });
        await shot("in Files, the move's card to approve");
        await tap(page, "Minimize chat");
        await capture.press("home");
        await tap(page, "Open conversation");
        proposes(world, "open-away", { type: "files_open", path: "Documents/notes.txt" }, "Opening your notes in Files.", true);
        await say(page, "open the notes file in my documents");
        await page.getByRole("dialog", { name: "Preview" }).waitFor({ timeout: 30_000 });
        await page.waitForTimeout(1000);
        await shot("Files opened from Home after the reply, the file shown");
      },
    },
    {
      id: "agent-denied",
      title: "The agent asked while Files may not read storage, which FilesPlugin.storageState does not say",
      stories: ['spec/app/files/index.md, "Story: Let the agent read my files"'],
      phone: withoutAccess,
      async run(capture) {
        const { page, shot, world } = capture;
        await capture.open("Files");
        await button(page, "Images").waitFor();
        await converse(page);
        await page.waitForTimeout(800);
        proposes(world, "denied-direct", { type: "files_filter", kind: "pdf", folder: "Download" }, "Filtering your downloads.", true);
        await say(page, "only the pdfs from my downloads");
        await page.getByText("Nothing changed.").first().waitFor({ timeout: 30_000 });
        await shot("without storage access the agent's filter runs at once, with no card, and nothing changed");
        await tap(page, "Minimize chat");
        await capture.press("home");
        await askFirst(capture);
        await capture.open("Files");
        await button(page, "Images").waitFor();
        await converse(page);
        proposes(world, "denied-filter", { type: "files_filter", kind: "pdf", folder: "Download" }, "", false);
        await say(page, "only my pdfs");
        await button(page, "Approve").waitFor({ timeout: 30_000 });
        await shot("with Ask before Alpha acts on: a card to approve, and Files as though allowed behind it");
        await tap(page, "Approve");
        await button(page, "Approve").waitFor({ state: "detached", timeout: 30_000 });
        await page.waitForTimeout(1500);
        await shot("approved without storage access: what the agent is told");
      },
    },
    {
      id: "scan-picker",
      title: "A page picked behind the scan's own picker",
      stories: ['spec/app/files/scan.md, "Story: Leave the scan and come back"'],
      async run(capture) {
        const { page, shot } = capture;
        const scanner = page.getByRole("dialog", { name: "Scan document" });
        const behind = (hidden: boolean) => page.evaluate((now) => {
          Object.defineProperty(document, "visibilityState", { configurable: true, get: () => (now ? "hidden" : "visible") });
          document.dispatchEvent(new Event("visibilitychange"));
        }, hidden);
        await capture.open("Files");
        await button(page, "Internal storage").waitFor();
        await menu(page, "Files tools", "Scan document");
        await scanner.waitFor();
        for (const [at, control] of ["Capture new page", "Add page"].entries()) {
          const picked = page.waitForEvent("filechooser");
          await page.getByLabel(control, { exact: true }).click();
          const picker = await picked;
          await behind(true);
          await page.waitForTimeout(1500);
          await shot(`${control} tapped: its picker is open and Android has put Alpha behind it, the scan stays`);
          await picker.setFiles(await paper(page, [`Sheet ${String(at + 1)}`, "Picked behind the scan's own picker."]));
          await behind(false);
          await scanner.getByRole("img", { name: `Document page ${String(at + 1)}` }).waitFor();
          await page.waitForTimeout(800);
          await shot(`back from the picker of ${control}: page ${String(at + 1)} added to the scan`);
        }
      },
    },
    {
      id: "scan-note",
      title: "A scan kept as a note",
      stories: [
        'spec/app/files/scanText.md, "Story: Use the text on my pages"',
        'spec/app/notes/index.md, "Story: Organise my notes"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        const scanner = page.getByRole("dialog", { name: "Scan document" });
        let asked = 0;
        page.on("request", (request) => {
          if (request.method() === "POST" && request.url().includes("/api/notes/interact")) asked += 1;
        });
        await capture.open("Files");
        await button(page, "Internal storage").waitFor();
        await menu(page, "Files tools", "Scan document");
        await page.locator('input[aria-label="Add page"]').setInputFiles(await paper(page, ["Book club", "Read chapters 4 to 6"]));
        await scanner.getByRole("img", { name: "Document page 1" }).waitFor();
        await scanner.getByRole("button", { name: "Read text" }).first().click();
        await scanner.getByRole("button", { name: "Copy text" }).waitFor({ timeout: 60_000 });
        await tap(page, "Make note");
        await shot("the note to be made from the scan, reviewed");
        await page.getByRole("button", { name: "Save note" }).click();
        await page.waitForTimeout(5000);
        await shot(`Save note: could not be confirmed, though ${String(asked)} requests reached Notes`);
        await tap(page, "Close document");
        await page.waitForTimeout(800);
        await capture.press("home");
        await capture.open("Notes");
        await page.getByRole("button", { name: "Open Groceries" }).first().waitFor({ timeout: 60_000 });
        await shot("Notes after it: no note was kept from the scan");
      },
    },
    {
      id: "scan-more",
      title: "Scan: a camera page kept, a blank page, a page retaken, the PDF saved",
      stories: [
        'spec/app/files/scan.md, "Story: Arrange the pages"',
        'spec/app/files/scan.md, "Story: Read and correct the text on a page"',
        'spec/app/files/scanText.md, "Story: Use the text on my pages"',
        'spec/app/files/scan.md, "Story: Make the PDF, and keep the photo"',
        'spec/app/files/recent.md, "Story: Find what I opened lately"',
      ],
      phone: (world) => {
        world.files.scanSaves = "confirmed";
      },
      async run(capture) {
        const { page, shot } = capture;
        const first = await paper(page, ["Book club", "Read chapters 4 to 6", "See https://club.example/notes"]);
        const second = await paper(page, ["Book club, again", "Bring the second volume."]);
        const blank = await paper(page, []);
        await capture.open("Files");
        await button(page, "Internal storage").waitFor();
        await menu(page, "Files tools", "Scan document");
        const scanner = page.getByRole("dialog", { name: "Scan document" });
        await page.locator('input[aria-label="Capture new page"]').setInputFiles(first);
        await scanner.getByRole("img", { name: "Document page 1" }).waitFor();
        await shot("a page taken with the camera: Keep photo offered");
        await scanner.getByRole("button", { name: "Keep photo" }).click();
        await page.waitForTimeout(1500);
        await shot("Keep photo chosen: the offer goes, nothing is said");
        await page.locator('input[aria-label="Add page"]').setInputFiles(blank);
        await scanner.getByRole("img", { name: "Document page 2" }).waitFor();
        await scanner.getByRole("button", { name: "Read text" }).last().click();
        await page.waitForTimeout(8000);
        await shot("a blank page read");
        await tap(page, "Remove page 2");
        await page.waitForTimeout(500);
        await shot("the blank page removed");
        await page.locator('input[aria-label="Retake page 1"]').setInputFiles(second);
        await page.waitForTimeout(1500);
        await shot("page 1 taken again");
        await page.locator('input[aria-label="Replace page 1"]').setInputFiles(first);
        await page.waitForTimeout(1500);
        await scanner.getByRole("button", { name: "Read text" }).first().click();
        await scanner.getByRole("button", { name: "Copy text" }).waitFor({ timeout: 60_000 });
        await shot("the page's text read");
        await scanner.getByRole("button", { name: "Copy text" }).click();
        await page.waitForTimeout(600);
        await shot("the page's text copied");
        await tap(page, "Make note");
        await page.getByRole("button", { name: "Save note" }).click();
        await page.waitForTimeout(2000);
        await shot("a note made from the scan: saving it could not be confirmed");
        await tap(page, "Save PDF");
        await page.waitForTimeout(4000);
        await shot("the PDF saved: the scanner says nothing of it");
        await tap(page, "Close document");
        await page.waitForTimeout(800);
        await shot("Recent lists the saved PDF first");
        await menu(page, "Files tools", "Scan document");
        await page.locator('input[aria-label="Add page"]').setInputFiles(first);
        await scanner.getByRole("img", { name: "Document page 1" }).waitFor();
        await scanner.getByRole("button", { name: "Read text" }).first().click();
        await tap(page, "Review links");
        await page.getByRole("dialog", { name: "Scanned links" }).getByRole("button", { name: /club\.example/ }).click();
        await page.waitForTimeout(2000);
        await shot("after choosing a scanned link: the scanner stays");
      },
    },
    {
      id: "scan-limit",
      title: "Scan: twenty pages, the most a scan holds",
      stories: ['spec/app/files/scan.md, "Story: Arrange the pages"'],
      async run(capture) {
        const { page, shot } = capture;
        const sheet = await paper(page, ["One page of twenty"]);
        await capture.open("Files");
        await button(page, "Internal storage").waitFor();
        await menu(page, "Files tools", "Scan document");
        const scanner = page.getByRole("dialog", { name: "Scan document" });
        for (let at = 1; at <= 20; at += 1) {
          await page.locator('input[aria-label="Add page"]').setInputFiles(sheet);
          await scanner.getByRole("img", { name: `Document page ${String(at)}` }).waitFor({ timeout: 30_000 });
        }
        await shot("twenty pages: no page can be added");
        await scanner.getByText("20/20 pages").scrollIntoViewIfNeeded();
        await shot("twenty of twenty pages");
      },
    },
    {
      id: "agent-reviewed",
      title: "With Ask before Alpha acts on, the agent opens what I reviewed, is refused, or finds the phone's search full at 500 rows",
      stories: ['spec/app/files/index.md, "Story: Let the agent read my files"'],
      phone: (world) => {
        world.files.stored.push({ volume: "primary", path: "Download/archive.zip", directory: false, mimeType: "application/zip", size: 100, modified: world.files.now });
      },
      async run(capture) {
        const { page, shot, world, onPhone } = capture;
        const asked = async (id: string, operation: Parameters<typeof textReview>[2], said: string) => {
          await converse(page);
          proposes(world, id, operation, "", false);
          await say(page, said);
          await button(page, "Approve").waitFor({ timeout: 30_000 });
        };
        const approve = async () => {
          await tap(page, "Approve");
          await button(page, "Approve").waitFor({ state: "detached", timeout: 20_000 });
          await page.waitForTimeout(1200);
        };
        await askFirst(capture);
        await filesAt(capture, "Download");
        await asked("open-notes", { type: "files_open", path: "Documents/notes.txt" }, "open my notes file");
        await shot("a reviewed path: the card names Documents/notes.txt");
        await approve();
        await page.getByRole("dialog", { name: "Preview" }).waitFor();
        await shot("approved: the file opens and the agent is answered");
        await tap(page, "Minimize chat");
        await page.waitForTimeout(600);
        await shot("the reviewed file in its preview, from another folder");
        await asked("open-lease", { type: "files_open", path: "Download/lease.pdf" }, "now the lease");
        await shot("a second open asked while a file is already open");
        await approve();
        await shot("approved while a file is open: the agent is told nothing changed");
        await tap(page, "Minimize chat");
        await tap(page, "Close");
        await asked("open-old", { type: "files_open", path: "Documents/Old" }, "open the Old folder");
        await approve();
        await shot("a reviewed folder, approved");
        await tap(page, "Minimize chat");
        await page.waitForTimeout(600);
        await shot("the reviewed folder opened at its full path");
        await asked("open-zip", { type: "files_open", path: "Download/archive.zip" }, "open the zip in my downloads");
        await approve();
        await shot("an archive approved: what the agent is told");
        await tap(page, "Minimize chat");
        await page.waitForTimeout(600);
        await shot("an archive in the preview: its contents cannot be shown");
        await tap(page, "Close");
        await options(page, "Browse storage");
        await tap(page, "Internal storage");
        await row(page, "Download").click();
        await row(page, "lease.pdf").waitFor();
        await asked("open-changed", { type: "files_open", path: "Download/lease.pdf" }, "open the lease again");
        await onPhone((world) => {
          const lease = world.files.stored.find((one) => one.path === "Download/lease.pdf");
          if (lease !== undefined) lease.modified = world.files.now + 60_000;
        });
        await approve();
        await shot("the file changed after the card was built: nothing opens");
        await asked("filter-pdfs", { type: "files_filter", kind: "pdf", folder: "Download" }, "only the pdfs please");
        await approve();
        await page.getByText("Showing 1 item in Files.").first().waitFor({ timeout: 30_000 });
        await asked("open-first", { type: "files_open", shown: 1 }, "show me the first one for review");
        await shot("a shown position: the card names the path it is bound to");
        await tap(page, "Decline");
        await page.waitForTimeout(1500);
        proposes(world, "open-ninth", { type: "files_open", shown: 9 }, "", false);
        await say(page, "open the ninth one");
        await page.waitForTimeout(3500);
        await shot("a position that is not shown leaves no card");
        await onPhone((world) => {
          world.files.stored.push({ volume: "primary", path: "Music", directory: true, mimeType: "", size: 0, modified: world.files.now });
          for (let at = 1; at <= 500; at += 1) world.files.stored.push({ volume: "primary", path: `Music/song ${String(at).padStart(3, "0")}.mp3`, directory: false, mimeType: "audio/mpeg", size: 4_000 + at, modified: world.files.now - at * 60_000 });
        });
        await asked("filter-cut", { type: "files_filter", text: "song" }, "which songs are on my phone?");
        await approve();
        await page.getByText(/could not finish this search/).first().waitFor({ timeout: 30_000 });
        await shot("a search the phone could not finish, told as that");
      },
    },
    {
      id: "agent-continues",
      title: "From Home, the agent's Files request ends when I ask something else",
      stories: ['spec/app/files/index.md, "Story: Let the agent read my files"'],
      async run(capture) {
        const { page, shot, world } = capture;
        await capture.home();
        await converse(page);
        proposes(world, "filter-away", { type: "files_filter", kind: "pdf" }, "Filtering your files.", true);
        await say(page, "show me only my pdf files");
        await page.getByText(/Showing \d+ item/).first().waitFor({ timeout: 30_000 });
        await shot("from Home: Files opened once and filtered, with its result told");
        await tap(page, "Minimize chat");
        await page.waitForTimeout(600);
        await shot("the filter the agent set, in Files");
        await capture.press("home");
        await converse(page);
        world.ask.holdDoneAfterReady = page.waitForTimeout(3000);
        proposes(world, "open-left", { type: "files_open", path: "Documents/notes.txt" }, "Opening your notes in Files.", true);
        await say(page, "open the notes in my documents");
        await page.getByText("Opening your notes in Files.").first().waitFor({ timeout: 30_000 });
        await shot("the reply is written, Files not yet opened");
        await tap(page, "Minimize chat");
        await page.waitForTimeout(6000);
        await shot("Ask Alpha closed before the turn finished: Files stays closed");
      },
    },
    {
      id: "agent-browser",
      title: "A browser has no phone storage to offer the agent",
      device: "browser",
      stories: ['spec/app/files/index.md, "Story: Let the agent read my files"', 'spec/app/files/index.md, "Story: Browse my storage"'],
      async run(capture) {
        const { page, shot, world } = capture;
        await capture.open("Files");
        await page.waitForTimeout(1500);
        await shot("Files in a browser");
        await converse(page);
        world.ask.nextReplyChunks = ["I cannot reach files from this browser."];
        await say(page, "only my pdfs");
        await page.getByText("I cannot reach files from this browser.").first().waitFor({ timeout: 30_000 });
        await page.waitForTimeout(2500);
        await shot("a request this device cannot take shows no card");
      },
    },
    {
      id: "agent-changes",
      title: "What the agent changes after I approve it: partly, unknown, refused, gone",
      stories: [
        'spec/app/files/index.md, "Story: Change my files"',
        'spec/app/files/change.md, "Story: Share what I selected"',
        'spec/app/files/trash.md, "Story: Delete into the Trash"',
      ],
      phone: (world) => {
        for (const name of ["a.txt", "b.txt", "c.txt", "d.txt", "e.txt", "f.txt"]) world.files.stored.push({ volume: "primary", path: `Download/${name}`, directory: false, mimeType: "text/plain", size: 40, modified: world.files.now });
      },
      async run(capture) {
        const { page, shot, world, onPhone } = capture;
        const asked = async (id: string, operation: Parameters<typeof textReview>[2], said: string) => {
          await converse(page);
          proposes(world, id, operation, reviewed, false);
          await say(page, said);
          await button(page, "Approve").waitFor({ timeout: 30_000 });
          await page.waitForTimeout(800);
        };
        const approve = async () => {
          await tap(page, "Approve");
          await button(page, "Approve").waitFor({ state: "detached", timeout: 30_000 });
          await page.waitForTimeout(1500);
        };
        await filesAt(capture, "Download");
        await refuse(capture, "storageTransfer:partly");
        await asked("move-two", { type: "files_move", paths: ["Download/a.txt", "Download/b.txt"], dest: "Documents" }, "file a and b in my documents");
        await shot("two files named on one card");
        await approve();
        await shot("partly moved: the agent is told one of two");
        await refuse(capture);
        await hold(capture);
        await asked("move-lost", { type: "files_move", paths: ["Download/c.txt"], dest: "Documents" }, "and c as well");
        await tap(page, "Approve");
        await page.getByText("The result could not be confirmed. Check before trying again.").waitFor({ timeout: 50_000 });
        await shot("the phone has not answered in thirty seconds: the result could not be confirmed");
        await free(capture);
        await page.waitForTimeout(1500);
        await asked("trash-one", { type: "files_trash", paths: ["Download/d.txt"] }, "delete d");
        await shot("a deletion's card");
        await approve();
        await shot("an approved deletion: moved to the Trash");
        await asked("share-one", { type: "files_share", paths: ["Download/lease.pdf"] }, "share the lease");
        await approve();
        await shot("an approved share: choose where in Android");
        await refuse(capture, "storageShare");
        await asked("share-refused", { type: "files_share", paths: ["Download/lease.pdf"] }, "share the lease once more");
        await approve();
        await shot("Android could not open the approved share");
        await refuse(capture);
        await asked("folder-one", { type: "files_folder_create", parent: "Documents", name: "Receipts" }, "make a Receipts folder in my documents");
        await shot("a new folder's card names its exact parent");
        await approve();
        await shot("the new folder made, the folder on screen unchanged");
        await asked("folder-changed", { type: "files_folder_create", parent: "Documents", name: "Bills" }, "and a Bills folder");
        await onPhone((world) => {
          const folder = world.files.stored.find((one) => one.path === "Documents");
          if (folder !== undefined) folder.modified += 60_000;
        });
        await approve();
        await shot("the parent changed after the card was built: not made");
        await asked("trash-declined", { type: "files_trash", paths: ["Download/e.txt"] }, "delete e");
        await tap(page, "Decline");
        await page.waitForTimeout(1500);
        await shot("declined: nothing runs");
        await asked("trash-busy", { type: "files_trash", paths: ["Download/e.txt"] }, "delete e then");
        await tap(page, "Minimize chat");
        await hold(capture);
        await choose(page, "f.txt");
        await tap(page, "Delete");
        await onTop(page, "Delete");
        await page.waitForTimeout(500);
        await converse(page);
        await shot("the Trash is busy while the card waits");
        if (await button(page, "Approve").isVisible()) {
          await tap(page, "Approve");
          await page.waitForTimeout(2000);
        }
        await shot("an approved deletion while the Trash is busy is refused");
        await free(capture);
        await page.waitForTimeout(1500);
        await tap(page, "Minimize chat");
        await page.waitForTimeout(600);
        await shot("Files after it: the owner's own deletion went, the agent's did not");
        await unchoose(page);
        await capture.press("home");
        await converse(page);
        proposes(world, "move-gone", { type: "files_move", paths: ["Download/lease.pdf"], dest: "Documents" }, reviewed, false);
        await say(page, "put the lease in my documents");
        await page.getByText("Open Files to review this action.").waitFor({ timeout: 30_000 });
        if (world.telephony.textReview !== undefined) world.telephony.textReview.proposal.state = "expired";
        await tap(page, "Minimize chat");
        await capture.open("Files");
        await converse(page);
        await page.waitForTimeout(2500);
        await shot("in Files, a request no longer open leaves no card");
      },
    },
    {
      id: "agent-restart",
      title: "A restart under the agent's request",
      stories: ['spec/app/files/index.md, "Story: Come back after a restart"'],
      async run(capture) {
        const { page, shot, world } = capture;
        await filesAt(capture, "Download");
        await converse(page);
        await hold(capture);
        proposes(world, "filter-cut-off", { type: "files_filter", kind: "pdf", folder: "Download" }, "Filtering your downloads.", true);
        await say(page, "only the pdfs from my downloads");
        await page.getByText("Filtering your downloads.").first().waitFor({ timeout: 30_000 });
        await page.waitForTimeout(1500);
        await shot("before the restart: the agent's filter still searching");
        await page.reload();
        await row(page, "lease.pdf").or(button(page, "Open conversation")).first().waitFor({ timeout: 60_000 });
        await page.waitForTimeout(2500);
        await shot("after the restart: Files in its place, no answer from before");
        await converse(page);
        await page.waitForTimeout(1500);
        await shot("after the restart: what the conversation says of the filter");
        proposes(world, "move-cut-off", { type: "files_move", paths: ["Download/lease.pdf"], dest: "Documents" }, reviewed, false);
        if (world.telephony.textReview) world.telephony.textReview.proposal.expiresAt = new Date(Date.now() + 3_600_000).toISOString();
        await say(page, "put the lease in my documents");
        await button(page, "Approve").waitFor({ timeout: 30_000 });
        await shot("before another restart: the agent's move waits on its card, an hour before it expires");
        await page.reload();
        await button(page, "Open conversation").waitFor({ timeout: 60_000 });
        await page.waitForTimeout(2500);
        await converse(page);
        await page.waitForTimeout(2500);
        await shot(`after it: nothing moved, the request is still ${world.telephony.textReview?.proposal.state ?? "gone"}, and its card did not come back`);
        await tap(page, "Minimize chat");
        await page.waitForTimeout(600);
        await shot("Files after it: the lease where it was");
      },
    },
    {
      id: "share-more",
      title: "Sharing Android could not open, hidden, and cut off by a restart",
      stories: [
        'spec/app/files/change.md, "Story: Share what I selected"',
        'spec/app/files/change.md, "Story: Come back to my changes after a restart"',
      ],
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await filesAt(capture, "Download");
        await choose(page, "lease.pdf");
        await refuse(capture, "storageShare");
        await tap(page, "Share");
        await tap(page, "Share to an app");
        await page.getByText("Android could not open sharing").waitFor();
        await shot("Android could not open sharing");
        await refuse(capture);
        await tap(page, "Share");
        await tap(page, "Share to an app");
        await page.waitForTimeout(1000);
        await shot("shared the next time: the sheet gone, the notice gone, the selection kept");
        await tap(page, "Share");
        await onTop(page, "Copy");
        await page.waitForTimeout(800);
        await unchoose(page);
        await options(page, "Filter files");
        await filter(page).click();
        await filter(page).press("ControlOrMeta+V");
        await shot("what Copy put on the clipboard, pasted into the filter");
        await filter(page).fill("");
        await tap(page, "Close filter controls");
        await choose(page, "lease.pdf");
        await tap(page, "Share");
        await shot("the sheet open before Files is hidden");
        await capture.press("home");
        await capture.open("Files");
        await row(page, "lease.pdf").waitFor();
        await shot("Files hidden and back: the sheet and the selection gone");
        await unchoose(page);
        await onPhone((world) => {
          world.settings.refusesCopy = true;
          navigator.clipboard.writeText = () => Promise.reject(new Error("denied"));
        });
        await choose(page, "lease.pdf");
        await tap(page, "Share");
        await onTop(page, "Copy");
        await page.getByText("Could not copy to clipboard").waitFor();
        await shot("the clipboard refused it");
        await unchoose(page);
        await hold(capture);
        await choose(page, "lease.pdf");
        await tap(page, "Share");
        await tap(page, "Share to an app");
        await page.waitForTimeout(800);
        await shot("before the restart: a share Android has not answered");
        await page.reload();
        await row(page, "lease.pdf").waitFor({ timeout: 60_000 });
        await page.waitForTimeout(1500);
        await shot("after the restart: what Files says of the share cut off");
      },
    },
    {
      id: "change-more",
      title: "Changes refused, blocked, undone by what changed, and folders made",
      stories: [
        'spec/app/files/index.md, "Story: Change my files"',
        'spec/app/files/change.md, "Story: Change my files"',
      ],
      phone: (world) => {
        for (const name of ["a.txt", "b.txt", "c.txt"]) world.files.stored.push({ volume: "primary", path: `Download/${name}`, directory: false, mimeType: "text/plain", size: 40, modified: world.files.now });
        world.files.stored.push({ volume: "primary", path: "Documents/beach.jpg", directory: false, mimeType: "image/jpeg", size: 900, modified: world.files.now });
      },
      async run(capture) {
        const { page, shot, onPhone } = capture;
        const toDocuments = async (confirm?: string) => {
          await onTop(page, "Parent folder");
          await onTop(page, "Open Documents");
          await page.getByLabel("Destination path").getByText("Documents").waitFor();
          if (confirm !== undefined) await onTop(page, confirm);
        };
        const changes = (path: string) => onPhone((world, changed) => {
          const found = world.files.stored.find((one) => one.path === changed);
          if (found !== undefined) found.modified += 60_000;
        }, path);
        await filesAt(capture, "Download");
        const box = await row(page, "b.txt").boundingBox();
        if (box === null) throw new Error("b.txt is not drawn");
        await page.mouse.move(box.x + 80, box.y + box.height / 2);
        await page.mouse.down();
        await page.waitForTimeout(800);
        await shot("holding a row for half a second selects it");
        await page.mouse.up();
        await page.waitForTimeout(400);
        await shot("the finger lifted: still selected, not opened");
        await unchoose(page);
        await choose(page, "a.txt");
        await changes("Download/a.txt");
        await tap(page, "Move");
        await toDocuments("Move here");
        await page.getByText("The phone could not move them").waitFor();
        await shot("a move refused: nothing moved");
        await options(page, "Refresh").catch(() => undefined);
        await unchoose(page);
        await refuse(capture, "storageTransfer:partly");
        await choose(page, "a.txt", "b.txt");
        await tap(page, "Move");
        await toDocuments("Move here");
        await page.waitForTimeout(1500);
        await unchoose(page);
        await options(page, "Refresh");
        await page.waitForTimeout(800);
        await shot("a move partly done, read again: one is gone, and the notice reads as a full refusal");
        await refuse(capture);
        await answers(capture, "storageTransfer", failed);
        await choose(page, "c.txt");
        await tap(page, "Move");
        await toDocuments("Move here");
        await page.waitForTimeout(1500);
        await answers(capture, "storageTransfer");
        await unchoose(page);
        await choose(page, "c.txt");
        await tap(page, "Move");
        await toDocuments();
        await shot("an item the phone failed to move: Move here is offered for it again");
        await onTop(page, "Cancel");
        await unchoose(page);
        await hold(capture);
        await choose(page, "beach.jpg");
        await tap(page, "Copy");
        await toDocuments("Copy here");
        await page.getByText("Some names are already there").waitFor();
        await onTop(page, "Back");
        await page.waitForTimeout(500);
        await shot("Back at the name clash: nothing sent");
        await unchoose(page);
        await choose(page, "beach.jpg");
        await tap(page, "Copy");
        await toDocuments("Copy here");
        await page.getByText("Some names are already there").waitFor();
        await tap(page, "Replace");
        await page.waitForTimeout(500);
        await unchoose(page);
        await choose(page, "lease.pdf");
        await shot("while a change is under way, Move, Copy and Rename are not offered");
        await unchoose(page);
        await free(capture);
        await page.waitForTimeout(1500);
        await options(page, "Browse storage");
        await tap(page, "Internal storage");
        await row(page, "Documents").click();
        await row(page, "beach.jpg").waitFor();
        await shot("replaced: Documents holds the copy, 2.9 KB in place of 900 B");
        await options(page, "Browse storage");
        await tap(page, "Trash");
        await button(page, "beach.jpg").waitFor();
        await shot("what it replaced waits in the Trash");
        await capture.press("back");
        await tap(page, "Internal storage");
        await row(page, "Download").click();
        await choose(page, "lease.pdf");
        await tap(page, "Delete");
        await changes("Download/lease.pdf");
        await onPhone((world) => { world.files.changed(); });
        await page.getByText("What is selected changed").waitFor();
        await shot("what was selected changed under the delete confirmation: Delete withdrawn");
        await onTop(page, "Cancel");
        await unchoose(page);
        await choose(page, "lease.pdf");
        await onPhone((world) => { world.files.stored.push({ volume: "primary", path: "Download/taken.pdf", directory: false, mimeType: "application/pdf", size: 1, modified: world.files.now }); });
        await tap(page, "Rename");
        await page.getByRole("dialog").last().getByLabel("Name").fill("taken.pdf");
        await onTop(page, "Rename");
        await page.getByText("The phone could not rename it").waitFor();
        await shot("the phone could not rename it");
        await unchoose(page);
        await answers(capture, "storageRename", failed);
        await choose(page, "beach.jpg");
        await tap(page, "Rename");
        await page.getByRole("dialog").last().getByLabel("Name").fill("shore.jpg");
        await onTop(page, "Rename");
        await page.waitForTimeout(1500);
        await page.getByText("The phone could not rename it").waitFor();
        await shot("a rename the phone failed at is told as refused");
        await answers(capture, "storageRename");
        await unchoose(page);
        await choose(page, "lease.pdf");
        await tap(page, "Move");
        await toDocuments();
        await onTop(page, "New folder");
        await page.getByRole("dialog").last().getByLabel("Name").fill("Leases");
        await answers(capture, "storageCreateFolder", failed);
        await onTop(page, "Create");
        await page.getByText("The phone could not make the folder").last().waitFor();
        await shot("Move to: the phone could not make the folder");
        await answers(capture, "storageCreateFolder");
        await onTop(page, "New folder");
        await page.getByRole("dialog").last().getByLabel("Name").fill("Leases");
        await onPhone((world) => { world.files.stored.push({ volume: "primary", path: "Documents/Leases", directory: true, mimeType: "", size: 0, modified: world.files.now }); });
        await onTop(page, "Create");
        await page.getByLabel("Destination path").getByText("Leases (1)").waitFor();
        await shot("Move to: a name taken meanwhile is made as Leases (1), and entered");
        await onTop(page, "Cancel");
        await unchoose(page);
        await options(page, "New folder");
        await page.getByRole("dialog").last().getByLabel("Name").fill("Trips");
        await answers(capture, "storageCreateFolder", failed);
        await onTop(page, "Create");
        await page.getByText("The phone could not make the folder").waitFor();
        await shot("a new folder the phone failed to make is told as refused");
      },
    },
    {
      id: "new-folders",
      title: "New folder at the top and in Downloads",
      stories: ['spec/app/files/index.md, "Story: Change my files"', 'spec/app/files/change.md, "Story: Change my files"'],
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await capture.open("Files");
        await button(page, "Internal storage").waitFor();
        await menu(page, "Files tools", "New folder");
        await shot("New folder at the top: the main storage opens under the name");
        await page.getByRole("dialog").last().getByLabel("Name").fill("Taxes 2026");
        await onTop(page, "Create");
        await row(page, "Taxes 2026").waitFor();
        await shot("the folder made in Internal storage");
        await capture.press("back");
        await tap(page, "Downloads");
        await options(page, "New folder");
        await page.getByRole("dialog").last().getByLabel("Name").fill("Receipts");
        await onTop(page, "Create");
        await page.waitForTimeout(1200);
        await shot("New folder in Downloads: the category after it");
        await capture.press("back");
        await tap(page, "Internal storage");
        await row(page, "Download").click();
        await row(page, "Receipts").waitFor();
        await shot("the folder made in the Download directory");
        await answers(capture, "storageCreateFolder", failed);
        await options(page, "New folder");
        await page.getByRole("dialog").last().getByLabel("Name").fill("Letters");
        await onTop(page, "Create");
        await page.getByText("The phone could not make the folder").waitFor();
        await shot("the phone could not make the folder");
        await answers(capture, "storageCreateFolder");
        await options(page, "New folder");
        await page.getByRole("dialog").last().getByLabel("Name").fill("Letters");
        await onPhone((world) => { world.files.stored.push({ volume: "primary", path: "Download/Letters", directory: true, mimeType: "", size: 0, modified: world.files.now }); });
        await onTop(page, "Create");
        await row(page, "Letters (1)").waitFor();
        await shot("a name taken meanwhile is made as Letters (1)");
      },
    },
    {
      id: "preview-more",
      title: "A file opening, too large, unshown, or changed while shown",
      stories: ['spec/app/files/preview.md, "Story: Look at a file"'],
      async run(capture) {
        const { page, shot, onPhone } = capture;
        const recording = fs.readFileSync(path.resolve(import.meta.dirname, "../../fakes/img/clip.webm")).toString("base64");
        await onPhone((world, data) => {
          const bytes = atob(data as string);
          world.files.stored.push({ volume: "primary", path: "Download/clip.webm", directory: false, mimeType: "video/webm", size: bytes.length, modified: world.files.now });
          world.files.texts["Download/clip.webm"] = bytes;
          world.files.texts["Documents/notes.txt"] = "Draft of the notes\nCall the plumber";
        }, recording);
        await filesAt(capture, "Download");
        await hold(capture);
        await row(page, "lease.pdf").click();
        await page.getByText("Opening the file").or(page.getByLabel("Opening the file")).first().waitFor();
        await shot("a PDF while it is read");
        await free(capture);
        await page.getByText("Page 1 of 3").waitFor();
        await tap(page, "Next page");
        await page.getByText("Page 2 of 3").waitFor();
        await page.waitForTimeout(500);
        await tap(page, "Next page");
        await page.getByText("Page 3 of 3").waitFor();
        await page.waitForTimeout(800);
        await shot("the PDF at page 3 of 3");
        await onPhone((world) => {
          world.files.pdfPages = 2;
          const lease = world.files.stored.find((one) => one.path === "Download/lease.pdf");
          if (lease !== undefined) lease.modified += 60_000;
          world.files.changed();
        });
        await page.getByText("Page 2 of 2").waitFor();
        await page.waitForTimeout(800);
        await shot("the PDF changed while shown: drawn again at page 2 of 2");
        await onPhone((world) => { world.files.pdfPages = 3; });
        await tap(page, "Close");
        await refuse(capture, "pdfSelected:page");
        await row(page, "lease.pdf").click();
        await page.getByText("Page 1 of 3").waitFor();
        await tap(page, "Next page");
        await page.getByText("This page cannot be shown").waitFor();
        await shot("a page that cannot be drawn");
        await refuse(capture);
        await tap(page, "Close");
        await row(page, "lease.pdf").click();
        await page.getByText("Page 1 of 3").waitFor();
        await page.waitForTimeout(500);
        await hold(capture);
        await tap(page, "Next page");
        await page.waitForTimeout(800);
        await shot("a page being drawn");
        await page.getByText("This page cannot be shown").waitFor({ timeout: 40_000 });
        await shot("a page too slow to draw, given up");
        await free(capture);
        await page.waitForTimeout(800);
        await shot("its late answer shows nothing");
        await tap(page, "Close");
        await row(page, "clip.webm").click();
        await page.getByRole("dialog", { name: "Preview" }).waitFor();
        await page.waitForTimeout(1200);
        await shot("a video, ready to play");
        await tap(page, "Play");
        await page.waitForTimeout(600);
        await shot("the video playing");
        await capture.press("home");
        await capture.open("Files");
        await row(page, "clip.webm").waitFor();
        await page.waitForTimeout(600);
        await shot("Files left and back: the viewer closed");
        await options(page, "Browse storage");
        await tap(page, "Internal storage");
        await row(page, "Documents").click();
        await row(page, "notes.txt").click();
        await page.getByText("Call the plumber").first().waitFor();
        await shot("a text before it changes");
        await onPhone((world) => {
          world.files.texts["Documents/notes.txt"] = "The notes, rewritten\nCall the electrician instead";
          const notes = world.files.stored.find((one) => one.path === "Documents/notes.txt");
          if (notes !== undefined) notes.modified += 60_000;
          world.files.changed();
        });
        await page.getByText("Call the electrician instead").first().waitFor();
        await shot("the text changed while shown: read again");
        await tap(page, "Close");
        await refuse(capture, "readSelected:large");
        await row(page, "notes.txt").click();
        await page.getByText(/This file (is too large to show|cannot be shown here)/).waitFor();
        await shot("a text too large to show: what is said");
        await tap(page, "Close");
        await refuse(capture, "readSelected");
        await row(page, "notes.txt").click();
        await page.getByText("This file cannot be shown here").waitFor();
        await shot("a file that cannot be shown here");
        await refuse(capture);
      },
    },
    {
      id: "preview-refused",
      title: "Handing the file shown on, refused or cut off",
      stories: [
        'spec/app/files/preview.md, "Story: Act on the file I am looking at"',
        'spec/app/files/preview.md, "Story: Come back to a preview after a restart"',
      ],
      phone: (world) => {
        const poster = atob("iVBORw0KGgoAAAANSUhEUgAAADwAAAAoCAIAAAAt2Q6oAAACH0lEQVR42u3OxRHrhgIAwFdOxEy2GJoIfgj0piqj2SJ88swWsD9++vl+BIRExCSkZOQUlFTUNLR09Ay8eDMyMbOwsrFzcHLx45v+WPqX+xEQEhGTkJKRU1BSUdPQ0tEz8OLNyMTMwsrGzsHJxTf9ufSv9yMgJCImISUjp6CkoqahpaNn4MWbkYmZhZWNnYOTi2/6c+nf7kdASERMQkpGTkFJRU1DS0fPwIs3IxMzCysbOwcnF9/059K/34+AkIiYhJSMnIKSipqGlo6egRdvRiZmFlY2dg5OLr7pz6X/uB8BIRExCSkZOQUlFTUNLR09Ay/ejEzMLKxs7BycXHzTn0v/534EhETEJKRk5BSUVNQ0tHT0DLx4MzIxs7CysXNwcvFNfy793/sREBIRk5CSkVNQUlHT0NLRM/DizcjEzMLKxs7BycU3/bn0/+5HQEhETEJKRk5BSUVNQ0tHz8CLNyMTMwsrGzsHJxff9OfS/78fASERMQkpGTkFJRU1DS0dPQMv3oxMzCysbOwcnFx8059L/3k/AkIiYhJSMnIKSipqGlo6egZevBmZmFlY2dg5OLn4pj+X/ut+BIRExCSkZOQUlFTUNLR09Ay8eDMyMbOwsrFzcHLxTX8u/ff9CAiJiElIycgpKKmoaWjp6Bl48WZkYmZhZWPn4OTim/5c+p/7ERASEZOQkpFTUFJR09DS0TPw4s3IxMzCysbOwcnFv2Kcvvqiad4WAAAAAElFTkSuQmCC");
        world.files.texts["Download/poster.png"] = poster;
        world.files.texts["Download/beach.jpg"] = poster;
        world.files.stored.push({ volume: "primary", path: "Download/poster.png", directory: false, mimeType: "image/png", size: poster.length, modified: 1_790_000_000_000 });
        world.files.stored.push({ volume: "primary", path: "Download/report.pdf", directory: false, mimeType: "application/pdf", size: 60_000_000, modified: 1_790_000_000_000 });
      },
      async run(capture) {
        const { page, shot, onPhone } = capture;
        const see = async (name: string) => {
          await row(page, name).click();
          await page.getByRole("dialog", { name: "Preview" }).waitFor();
          await page.waitForTimeout(800);
        };
        await capture.open("Inbox");
        await page.waitForTimeout(3000);
        await capture.press("home");
        await filesAt(capture, "Download");
        await see("poster.png");
        await refuse(capture, "shareSelected");
        await menu(page, "File actions", "Share");
        await page.getByText("Android could not share this file").waitFor();
        await shot("Android could not share the file");
        await refuse(capture, "attachmentSelected");
        await menu(page, "File actions", "Use in email");
        await page.getByText("Alpha could not offer this file to Inbox").waitFor();
        await shot("Inbox was not given the file");
        await menu(page, "File actions", "Use in Messages");
        await page.getByText("Messages could not open this picture").waitFor();
        await shot("Messages could not take the picture");
        await refuse(capture);
        await onPhone((world) => { world.files.selections.clear(); });
        await menu(page, "File actions", "Open in Android");
        await page.getByText("Android could not open this file").waitFor();
        await shot("Android could not open the file");
        await tap(page, "Close");
        await see("beach.jpg");
        await menu(page, "File actions", "Use in email");
        await page.getByText("The selected file changed").waitFor();
        await shot("the file is not the one shown: not offered to Inbox");
        await tap(page, "Close");
        const drawnPage = await paper(page, ["Quarterly report", "Revenue rose in every region.", "The next review is in March."]);
        await page.context().route(/\/_capacitor_file_\/pdf-page-1\.png$/, (route) => route.fulfill({ contentType: "image/png", body: drawnPage.buffer }));
        await answers(capture, "pdfSelected", { status: "rendered", message: "", page: 1, pageCount: 3, imageUri: `${new URL(page.url()).origin}/_capacitor_file_/pdf-page-1.png` });
        await see("report.pdf");
        await page.getByText("Page 1 of 3").waitFor();
        await menu(page, "File actions", "Ask Alpha");
        await page.waitForTimeout(25_000);
        await shot("a PDF over the upload limit: the page shown joins the draft, marked as a preview");
        await answers(capture, "pdfSelected");
        await capture.press("back");
        await page.waitForTimeout(600);
        await onPhone((world) => { world.files.stored.push({ volume: "primary", path: "Download/summary.pdf", directory: false, mimeType: "application/pdf", size: 1, modified: world.files.now }); });
        await tap(page, "Rename report.pdf");
        await page.getByRole("dialog").last().getByLabel("Name").fill("summary.pdf");
        await onTop(page, "Rename");
        await page.getByText("Files could not confirm the action for this file").waitFor({ timeout: 30_000 });
        await shot("a rename Files could not confirm");
        await tap(page, "Close");
        await options(page, "Browse storage");
        await onPhone((world) => {
          world.files.stored.push({ volume: "primary", path: "Download/picked.txt", directory: false, mimeType: "text/plain", size: 12, modified: world.files.now });
          world.files.selectedByPicker = "Download/picked.txt";
        });
        await menu(page, "Files tools", "Open and remember a file");
        await page.getByRole("dialog", { name: "Preview" }).waitFor();
        await page.waitForTimeout(800);
        await shot("a picked document: its name and type only");
        await menu(page, "File actions", "Rename");
        await page.getByRole("dialog").last().getByLabel("Name").fill("chosen.txt");
        await onTop(page, "Rename");
        await page.getByRole("dialog", { name: "Preview" }).getByText("chosen.txt").first().waitFor();
        await page.waitForTimeout(600);
        await shot("renamed through its provider, its access kept");
        await onPhone((world) => { world.files.selections.clear(); });
        await menu(page, "File actions", "Rename");
        await page.getByRole("dialog").last().getByLabel("Name").fill("again.txt");
        await onTop(page, "Rename");
        await page.getByText(/could not confirm the rename/).waitFor();
        await shot("the provider could not confirm the rename");
        await tap(page, "Close");
        await tap(page, "Internal storage");
        await row(page, "Download").click();
        await see("poster.png");
        await hold(capture);
        await menu(page, "File actions", "Use in email");
        await page.waitForTimeout(1200);
        await shot("before the restart: the email handoff still reading the file");
        await page.reload();
        await row(page, "poster.png").waitFor({ timeout: 60_000 });
        await page.waitForTimeout(1200);
        await shot("after the restart: the viewer closed");
        await see("poster.png");
        await shot("the same file again: check Inbox before offering it");
        await tap(page, "File actions");
        await shot("its actions: Email is not offered for it");
      },
    },
    {
      id: "recent-carried",
      title: "Recent carried over from the earlier Alpha, full, and out of reach",
      stories: ['spec/app/files/recent.md, "Story: Find what I opened lately"'],
      phone: (world) => {
        const names = Array.from({ length: 24 }, (_, at) => `Earlier ${String(at + 1).padStart(2, "0")}.txt`);
        for (const [at, name] of names.entries()) {
          world.files.stored.push({ volume: "primary", path: `Documents/${name}`, directory: false, mimeType: "text/plain", size: 20, modified: 1_790_000_000_000 + at });
          world.files.selections.set(`earlier-${String(at)}`, { volume: "primary", path: `Documents/${name}`, canRename: true });
        }
        if (sessionStorage.getItem("capture-earlier") === null) {
          sessionStorage.setItem("capture-earlier", "given");
          localStorage.setItem("alpha.files.recent.v1", JSON.stringify(names.map((name, at) => ({ key: `selected:${String(at)}`, kind: "selected", name, mimeType: "text/plain", openedAt: at + 1, status: "ready", selectionId: `earlier-${String(at)}` }))));
        }
      },
      async run(capture) {
        const { page, shot } = capture;
        const recent = page.getByRole("group", { name: "Recent" });
        await capture.open("Files");
        await recent.getByRole("button", { name: "Earlier 24.txt" }).waitFor();
        await recent.getByRole("button", { name: "Earlier 24.txt" }).scrollIntoViewIfNeeded();
        await shot("the earlier Alpha's Recent carried over, the newest first");
        await recent.getByRole("button", { name: "Earlier 01.txt" }).scrollIntoViewIfNeeded();
        await shot("twenty-four rows, the most the list holds, its oldest at the end");
        await answers(capture, "describeSelected", unreachedProvider);
        await recent.getByRole("button", { name: "Earlier 24.txt" }).click();
        await page.waitForTimeout(1500);
        await shot("a provider that cannot be reached: the row stays as it was");
        await answers(capture, "describeSelected");
        await recent.getByRole("button", { name: "Earlier 12.txt" }).click();
        await page.getByRole("dialog", { name: "Preview" }).waitFor();
        await page.waitForTimeout(600);
        await shot("a carried row reopened");
        await tap(page, "Close");
        await recent.getByRole("button", { name: "Earlier 12.txt" }).scrollIntoViewIfNeeded();
        await shot("the reopened row is first");
        await tap(page, "Internal storage");
        await row(page, "Download").click();
        await row(page, "lease.pdf").click();
        await page.getByText("Page 1 of 3").waitFor();
        await tap(page, "Close");
        await options(page, "Browse storage");
        await recent.getByRole("button").last().scrollIntoViewIfNeeded();
        await shot("a file opened from a full list: the oldest row left it");
        await recent.getByRole("button").first().scrollIntoViewIfNeeded();
        await shot("and it is listed first");
        await tap(page, "Internal storage");
        await row(page, "Download").click();
        await choose(page, "lease.pdf");
        await tap(page, "Move");
        await onTop(page, "Parent folder");
        await onTop(page, "Open Documents");
        await onTop(page, "Move here");
        await page.waitForTimeout(1200);
        await unchoose(page);
        await options(page, "Browse storage");
        await recent.getByRole("button").first().scrollIntoViewIfNeeded();
        await shot("a file Files moved leaves Recent");
        await tap(page, "Internal storage");
        await row(page, "Download").click();
        await row(page, "beach.jpg").click();
        await page.getByRole("dialog", { name: "Preview" }).waitFor();
        await page.reload();
        await row(page, "beach.jpg").waitFor({ timeout: 60_000 });
        await options(page, "Browse storage");
        await recent.getByRole("button").first().scrollIntoViewIfNeeded();
        await shot("after a restart: access to the folder's file ended, select it again");
      },
    },
    {
      id: "trash-more",
      title: "Deletions refused, and what the Trash says of them; a restart under an erase",
      stories: [
        'spec/app/files/trash.md, "Story: Delete into the Trash"',
        'spec/app/files/trash.md, "Story: See what is in the Trash"',
        'spec/app/files/trash.md, "Story: Come back to the Trash after a restart"',
      ],
      phone: (world) => {
        for (const name of ["a.txt", "b.txt", "c.txt"]) world.files.stored.push({ volume: "primary", path: `Download/${name}`, directory: false, mimeType: "text/plain", size: 40, modified: 1_790_000_000_000 });
        const kept = sessionStorage.getItem("capture-files");
        if (kept !== null) {
          const { stored, trash } = JSON.parse(kept) as Pick<typeof world.files, "stored" | "trash">;
          world.files.stored.splice(0, Infinity, ...stored);
          world.files.trash.splice(0, Infinity, ...trash);
        }
        addEventListener("pagehide", () => { sessionStorage.setItem("capture-files", JSON.stringify({ stored: world.files.stored, trash: world.files.trash })); });
      },
      async run(capture) {
        const { page, shot, onPhone } = capture;
        const toTrash = async () => {
          await unchoose(page);
          await options(page, "Browse storage");
          await tap(page, "Trash");
          await page.waitForTimeout(1000);
        };
        const back = async () => {
          await capture.press("back");
          await tap(page, "Internal storage");
          await row(page, "Download").click();
          await row(page, "lease.pdf").waitFor();
        };
        await filesAt(capture, "Download");
        await choose(page, "a.txt");
        await onPhone((world) => {
          const found = world.files.stored.find((one) => one.path === "Download/a.txt");
          if (found !== undefined) found.modified += 60_000;
        });
        await tap(page, "Delete");
        await onTop(page, "Delete");
        await page.waitForTimeout(1500);
        await shot("a deletion refused: what Files says");
        await toTrash();
        await shot("a deletion refused: what the Trash says");
        await back();
        await refuse(capture, "storageTrash:partly");
        await choose(page, "b.txt", "c.txt");
        await tap(page, "Delete");
        await onTop(page, "Delete");
        await button(page, "Undo").waitFor();
        await shot("a deletion partly done: one item told, Undo offered");
        await refuse(capture);
        await toTrash();
        await shot("a deletion partly done: the Trash says the phone did not do all of it");
        await back();
        await hold(capture);
        await choose(page, "c.txt");
        await tap(page, "Delete");
        await onTop(page, "Delete");
        await page.waitForTimeout(400);
        await unchoose(page);
        await choose(page, "beach.jpg");
        await tap(page, "Delete");
        await onTop(page, "Delete");
        await page.waitForTimeout(400);
        await toTrash();
        await shot("a job under way and another waiting: the Trash while it works");
        await free(capture);
        await page.waitForTimeout(2500);
        await shot("both went in");
        await tap(page, "Empty");
        await page.getByText("Empty Trash?").waitFor();
        await shot("before the restart: an erase asked");
        await page.reload();
        await button(page, "Trash").or(page.getByRole("region", { name: "Trash" })).first().waitFor({ timeout: 60_000 });
        await page.waitForTimeout(1500);
        await shot("after the restart: the confirmation closed");
        if (!(await page.getByRole("region", { name: "Trash" }).isVisible())) await tap(page, "Trash");
        await page.waitForTimeout(1200);
        await shot("the Trash after the restart: everything still kept");
        await back();
        await shot("Download after the restart: what went to the Trash is not there");
        await options(page, "Browse storage");
        await tap(page, "Trash");
        await page.waitForTimeout(800);
        await answers(capture, "storageState", { status: "ready", access: "denied", legacy: false, volumes: [] });
        await onPhone((world) => { world.files.access = "denied"; });
        await tap(page, "Refresh");
        await page.waitForTimeout(1500);
        await shot("access taken away while the Trash shows: read as unreadable");
        await capture.press("home");
        await capture.open("Files");
        await page.waitForTimeout(1500);
        await shot("Files reopened without access, its Trash not shown");
      },
    },
    {
      id: "scan-drafts",
      title: "A scan's draft over pages, in conflict, unsaved and unreadable",
      stories: [
        'spec/app/files/scan.md, "Story: Arrange the pages"',
        'spec/app/files/scan.md, "Story: Keep the scan as I work"',
        'spec/app/files/scanDraft.md, "Story: Keep the scan as I work"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        const scanner = page.getByRole("dialog", { name: "Scan document" });
        const add = async (sheet: { name: string; mimeType: string; buffer: Buffer }, count: number) => {
          await page.locator('input[aria-label="Add page"]').setInputFiles(sheet);
          await scanner.getByRole("img", { name: `Document page ${String(count)}` }).waitFor();
          await page.waitForTimeout(800);
        };
        const toTop = async () => {
          await scanner.getByRole("region", { name: "Review details" }).hover();
          await page.mouse.wheel(0, -5000);
          await page.waitForTimeout(600);
        };
        const draft = (change: "another" | "damaged") => page.evaluate((how) => new Promise<void>((resolve, reject) => {
          const opened = indexedDB.open("alpha-scan-pages", 1);
          opened.onerror = () => reject(new Error(opened.error?.message));
          opened.onsuccess = () => {
            const store = opened.result.transaction("scan", "readwrite").objectStore("scan");
            const read = store.get("current");
            read.onsuccess = () => {
              const kept = read.result as { revision: number; pages: unknown[] };
              store.put(how === "damaged" ? { revision: "torn", pages: [] } : { revision: kept.revision + 1, pages: kept.pages.slice(0, 1) }, "current");
              store.transaction.oncomplete = () => { opened.result.close(); resolve(); };
            };
          };
        }), change);
        const first = await paper(page, ["Meeting notes", "Agenda and actions"]);
        const second = await paper(page, ["Second sheet", "Budget and dates"]);
        await capture.open("Files");
        await button(page, "Internal storage").waitFor();
        await menu(page, "Files tools", "Scan document");
        await scanner.waitFor();
        await page.locator('input[aria-label="Add page"]').setInputFiles({ name: "broken.png", mimeType: "image/png", buffer: Buffer.from("not a picture") });
        await page.getByText(/Choose a JPEG, PNG or WebP/).waitFor();
        await shot("a file that is no picture is refused");
        await add(first, 1);
        await add(second, 2);
        await shot("two pages, kept as they are added");
        await tap(page, "Close document");
        await menu(page, "Files tools", "Scan document");
        await page.waitForTimeout(1200);
        await shot("closed and opened again: the pages and the saved draft");
        await scanner.getByRole("button", { name: "Resume draft" }).first().click();
        await scanner.getByRole("img", { name: "Document page 2" }).waitFor();
        await scanner.getByText("Draft options").click();
        await scanner.getByText("Draft options").scrollIntoViewIfNeeded();
        await page.waitForTimeout(400);
        await shot("the draft resumed, and its options over pages");
        if (await button(page, "Load saved draft").isVisible()) {
          await tap(page, "Load saved draft");
          await page.waitForTimeout(500);
          await shot("loading the draft over the pages asks first");
          await toTop();
          await shot("scrolled up to find it: the question above the pages, and Resume draft");
          await scanner.getByRole("button", { name: "Resume draft" }).first().click();
          await page.waitForTimeout(800);
          await shot("the draft loaded over the pages");
        }
        await draft("another");
        await add(first, 3);
        await page.waitForTimeout(800);
        await scanner.getByRole("button", { name: "Read saved draft" }).waitFor();
        await scanner.getByRole("button", { name: "Read saved draft" }).scrollIntoViewIfNeeded();
        await shot("another draft was stored meanwhile: read it, or keep my pages");
        await scanner.getByRole("button", { name: "Read saved draft" }).click();
        await page.waitForTimeout(1000);
        if (!(await button(page, "Load saved draft").isVisible())) await scanner.getByText("Draft options").click();
        await button(page, "Load saved draft").scrollIntoViewIfNeeded();
        await page.waitForTimeout(400);
        await shot("the stored draft read: Draft options may resume it now, still the owner's choice");
        await scanner.getByText("Draft options").click();
        await page.waitForTimeout(300);
        if (!(await button(page, "Load saved draft").isVisible())) await scanner.getByText("Draft options").click();
        if (await button(page, "Load saved draft").isVisible()) {
          await tap(page, "Load saved draft");
          await page.waitForTimeout(500);
          await shot("bringing the stored draft back over the pages asks first");
          await toTop();
          await shot("scrolled up to find it: the question over the changed pages");
          await scanner.getByRole("button", { name: "Resume draft" }).first().click();
          await page.waitForTimeout(800);
          await shot("the stored draft in place of the pages: the conflict over");
        }
        await draft("another");
        await page.locator('input[aria-label="Add page"]').setInputFiles(second);
        await page.waitForTimeout(1500);
        await scanner.getByRole("button", { name: "Keep my pages" }).click();
        await page.waitForTimeout(1200);
        await shot("my pages kept over the stored draft");
        await draft("damaged");
        await page.locator('input[aria-label="Add page"]').setInputFiles(first);
        await page.waitForTimeout(1500);
        await shot("a save that failed: the scanner says nothing of it");
        await button(page, "Close document").click({ force: true });
        await menu(page, "Files tools", "Scan document");
        await page.getByText("The saved draft could not be read.").waitFor();
        await shot("the saved draft could not be read");
        if (!(await button(page, "Delete draft").isVisible())) await scanner.getByText("Draft options").click();
        await page.waitForTimeout(600);
        await scanner.getByRole("region", { name: "Review details" }).hover();
        await page.mouse.wheel(0, 2000);
        await page.waitForTimeout(400);
        await shot("an unreadable draft can only be deleted");
        await button(page, "Delete draft").click();
        await onTop(page, "Delete draft");
        await page.waitForTimeout(1000);
        await shot("the unreadable draft deleted, its pages with it");
        for (let at = 1; at <= 5; at += 1) {
          await page.locator('input[aria-label="Add page"]').setInputFiles({ ...first, buffer: Buffer.concat([first.buffer, Buffer.alloc(15_500_000)]) });
          await page.waitForTimeout(1500);
        }
        await page.getByText("This document exceeds 64 MB.").waitFor({ timeout: 10_000 }).catch(() => undefined);
        await shot("pages past 64 MB are refused");
      },
    },
    {
      id: "scan-over",
      title: "A page that takes a scan past 64 MB",
      stories: ['spec/app/files/scan.md, "Story: Arrange the pages"'],
      async run(capture) {
        const { page, shot } = capture;
        page.setDefaultTimeout(90_000);
        const scanner = page.getByRole("dialog", { name: "Scan document" });
        const sheet = await paper(page, ["Meeting notes", "Agenda and actions"]);
        const heavy = { ...sheet, buffer: Buffer.concat([sheet.buffer, Buffer.alloc(15_500_000)]) };
        await capture.onPhone((phone) => { phone.settings.timeoutScalePercent = 500; });
        await capture.open("Files");
        await button(page, "Internal storage").waitFor();
        await menu(page, "Files tools", "Scan document");
        await scanner.waitFor();
        for (let at = 1; at <= 4; at += 1) {
          await page.locator('input[aria-label="Add page"]').setInputFiles(heavy);
          await scanner.getByRole("img", { name: `Document page ${String(at)}` }).waitFor();
        }
        await page.waitForTimeout(3000);
        await shot("four pages of 15.5 MB each, 62 MB in all");
        await page.locator('input[aria-label="Add page"]').setInputFiles(heavy);
        const said = await page.getByText("This document exceeds 64 MB.").waitFor({ timeout: 60_000 }).then(() => true, () => false);
        await shot(said ? "the fifth page is refused: the document exceeds 64 MB" : "the fifth page is not added, and nothing says why");
      },
    },
    {
      id: "correction-more",
      title: "Correct a page's edges: a corner dragged, crossed, turned, cancelled",
      stories: ['spec/app/files/correction.md, "Story: Correct a page\'s edges"'],
      async run(capture) {
        const { page, shot } = capture;
        const scanner = page.getByRole("dialog", { name: "Scan document" });
        const drag = async (corner: string, dx: number, dy: number) => {
          const box = await page.getByRole("button", { name: `${corner} corner` }).boundingBox();
          if (box === null) throw new Error(`${corner} is not drawn`);
          await page.mouse.move(box.x + box.width / 2, box.y + box.height / 2);
          await page.mouse.down();
          await page.mouse.move(box.x + box.width / 2 + dx, box.y + box.height / 2 + dy, { steps: 6 });
        };
        await capture.open("Files");
        await button(page, "Internal storage").waitFor();
        await menu(page, "Files tools", "Scan document");
        await page.locator('input[aria-label="Add page"]').setInputFiles(await paper(page, ["Corner to corner", "A page to straighten"]));
        await scanner.getByRole("img", { name: "Document page 1" }).waitFor();
        await tap(page, "Correct page 1");
        await page.getByRole("button", { name: "Apply" }).waitFor();
        await page.waitForTimeout(1200);
        await shot("the page's edges found");
        await drag("Top left", 60, 70);
        await shot("a corner being dragged: Apply withheld");
        await page.mouse.up();
        await page.waitForTimeout(800);
        await shot("the outline drawn again for the moved corner");
        await page.getByRole("button", { name: "Top right corner" }).focus();
        for (let step = 0; step < 6; step += 1) await page.keyboard.press("ArrowDown");
        await page.waitForTimeout(600);
        await shot("a corner moved with the arrow keys");
        await drag("Top left", 180, 260);
        await page.mouse.up();
        await page.waitForTimeout(800);
        await shot("corners out of order: the outline could not be drawn");
        if (await button(page, "Try again").isVisible()) {
          await tap(page, "Try again");
          await page.waitForTimeout(800);
          await shot("tried again with the same corners");
        }
        await page.getByRole("button", { name: "Top left corner" }).focus();
        for (let step = 0; step < 70; step += 1) await page.keyboard.press("ArrowLeft");
        for (let step = 0; step < 70; step += 1) await page.keyboard.press("ArrowUp");
        await page.waitForTimeout(800);
        await shot("the corner put back: the outline drawn again");
        await tap(page, /^Rotate/);
        await page.waitForTimeout(800);
        await shot("the page turned a quarter");
        await tap(page, "Cancel correction");
        await page.waitForTimeout(500);
        await shot("cancelled: the page as it was");
        await tap(page, "Correct page 1");
        await page.waitForTimeout(1200);
        await drag("Bottom right", -70, -90);
        await page.mouse.up();
        await page.waitForTimeout(800);
        await tap(page, /^Rotate/);
        await page.waitForTimeout(600);
        await onTop(page, "Apply");
        await page.waitForTimeout(1500);
        await shot("applied: the page corrected as its outline was shown");
        await tap(page, "Correct page 1");
        await page.waitForTimeout(1200);
        await capture.press("home");
        await capture.open("Files");
        await page.waitForTimeout(800);
        await shot("Files left and back: the correction and the scan closed");
      },
    },
    {
      id: "scan-text",
      title: "A page's text: being read, none, unreadable, copied, linked, an event, a note",
      stories: [
        'spec/app/files/scan.md, "Story: Read and correct the text on a page"',
        'spec/app/files/scanText.md, "Story: Use the text on my pages"',
      ],
      async run(capture) {
        const { page, shot, world } = capture;
        const scanner = page.getByRole("dialog", { name: "Scan document" });
        const press = (name: string) => scanner.getByRole("button", { name, exact: true }).last().click();
        const plain = async (lines: readonly string[]) => {
          const sheet = await paper(page, lines);
          return { ...sheet, name: `plain-${String(lines.length)}.png` };
        };
        const white = await whitePage(page);
        const poster = await plain(["Dinner with Sam", "December 4, 2027", "7:00 PM to 9:00 PM", "Location: Nopa", "Menu at https://tables.example/nopa"]);
        const letter = await plain(["Lease renewal", "The tenant agrees to renew the lease."]);
        let reading: Promise<void> | undefined;
        let failing = false;
        await page.context().route(/\/ocr\//, async (route) => {
          if (failing) { await route.abort(); return; }
          await reading;
          await route.continue();
        });
        await capture.open("Files");
        await button(page, "Internal storage").waitFor();
        await menu(page, "Files tools", "Scan document");
        await page.locator('input[aria-label="Add page"]').setInputFiles(letter);
        await scanner.getByRole("img", { name: "Document page 1" }).waitFor();
        failing = true;
        await press("Read text");
        await page.getByText("Text could not be read.").waitFor({ timeout: 70_000 });
        await page.getByText("Text could not be read.").scrollIntoViewIfNeeded();
        await shot("the page's text could not be read");
        failing = false;
        let read = () => {};
        reading = new Promise<void>((resolve) => { read = resolve; });
        await press("Read text");
        await page.waitForTimeout(800);
        await shot("the page's text being read");
        await tap(page, "Remove page 1");
        await page.locator('input[aria-label="Add page"]').setInputFiles(poster);
        await scanner.getByRole("img", { name: "Document page 1" }).waitFor();
        read();
        reading = undefined;
        await page.waitForTimeout(4000);
        await shot("the page removed while it was read: its answer goes to no page");
        await press("Read text");
        await scanner.getByRole("button", { name: "Copy text" }).last().waitFor({ timeout: 70_000 });
        await scanner.getByRole("button", { name: "Copy text" }).last().scrollIntoViewIfNeeded();
        await shot("a poster's text read");
        await press("Suggest event");
        await scanner.getByRole("button", { name: "Review in Calendar" }).waitFor({ timeout: 20_000 });
        await scanner.getByRole("button", { name: "Review in Calendar" }).scrollIntoViewIfNeeded();
        await shot("an event the poster suggests, to review in Calendar");
        await press("Review links");
        await page.getByRole("dialog", { name: "Scanned links" }).waitFor();
        await shot("the links found on the poster");
        const popup = page.waitForEvent("popup", { timeout: 10_000 }).catch(() => undefined);
        await page.getByRole("dialog", { name: "Scanned links" }).getByRole("button", { name: /tables\.example/ }).click();
        await popup;
        await page.waitForTimeout(1200);
        await page.bringToFront();
        await shot("a link chosen: it left for a window outside Alpha, and the scanner says nothing");
        await page.evaluate(() => { window.open = () => null; });
        await press("Review links");
        await page.getByRole("dialog", { name: "Scanned links" }).getByRole("button", { name: /tables\.example/ }).click();
        await page.waitForTimeout(1200);
        await shot("a link the phone would not open: the scanner says nothing");
        await scanner.getByText("Review page text").last().click();
        const line = scanner.getByLabel("Line 1", { exact: true }).last();
        await line.fill("Dinner with Sam and Ana");
        await line.press("Tab");
        await page.waitForTimeout(600);
        await shot("the text corrected: the suggestion for the older words is gone");
        await press("Copy text");
        await page.waitForTimeout(600);
        await shot("the text copied as it is shown, with no word of it");
        await scanner.getByText("Make note").click();
        await shot("the note as it would be saved");
        await tap(page, "Save note");
        await page.waitForTimeout(2500);
        await shot("the note sent: what the scanner says");
        const noted = world.notes.notes.some((note) => note.title.includes("Dinner with Sam"));
        await press("Suggest event");
        await scanner.getByRole("button", { name: "Review in Calendar" }).waitFor({ timeout: 20_000 });
        await press("Review in Calendar");
        await page.waitForTimeout(700);
        await shot("Review in Calendar, Calendar's first opening: what it says");
        await page.waitForTimeout(4000);
        await shot("Review in Calendar, Calendar's first opening: what it shows");
        await capture.press("home");
        await capture.open("Files");
        await menu(page, "Files tools", "Scan document");
        await scanner.getByRole("button", { name: "Resume draft" }).first().click();
        await press("Suggest event");
        await scanner.getByRole("button", { name: "Review in Calendar" }).waitFor({ timeout: 20_000 });
        await press("Review in Calendar");
        await page.waitForTimeout(2500);
        await shot("Review in Calendar again: the event in its form, nothing saved");
        await capture.press("home");
        await capture.open("Notes");
        await page.waitForTimeout(2500);
        await shot(noted ? "Notes: the note is there" : "Notes: the note is not there");
        await capture.press("home");
        await capture.open("Files");
        await menu(page, "Files tools", "Scan document");
        await page.locator('input[aria-label="Add page"]').setInputFiles(letter);
        await page.waitForTimeout(1500);
        await press("Read text");
        await scanner.getByRole("button", { name: "Copy text" }).last().waitFor({ timeout: 70_000 });
        await press("Review links");
        await page.getByText("No links found").waitFor();
        await shot("a page with no links");
        await tap(page, "Close links");
        await press("Suggest event");
        await page.getByText("No date and time found").first().waitFor({ timeout: 20_000 });
        await page.getByText("No date and time found").last().scrollIntoViewIfNeeded();
        await shot("no event found on the page");
        await page.locator('input[aria-label="Add page"]').setInputFiles(white);
        await page.waitForTimeout(1500);
        await press("Read text");
        await page.getByText("No text found").waitFor({ timeout: 70_000 });
        await page.getByText("No text found").scrollIntoViewIfNeeded();
        await shot("a blank page: no text found");
      },
    },
    {
      id: "scan-web",
      title: "In a web browser: a page read, its note saved, its PDF unconfirmed",
      device: "browser",
      stories: [
        'spec/app/files/scan.md, "Story: Read and correct the text on a page"',
        'spec/app/files/scanText.md, "Story: Use the text on my pages"',
        'spec/app/files/scan.md, "Story: Make the PDF, and keep the photo"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        const scanner = page.getByRole("dialog", { name: "Scan document" });
        await capture.open("Files");
        await button(page, "Internal storage").waitFor();
        await menu(page, "Files tools", "Scan document");
        await page.locator('input[aria-label="Capture new page"]').setInputFiles(await paper(page, ["Book club", "Read chapters 4 to 6"]));
        await scanner.getByRole("img", { name: "Document page 1" }).waitFor();
        await scanner.getByRole("button", { name: "Read text" }).first().click();
        await scanner.getByRole("button", { name: "Copy text" }).waitFor({ timeout: 90_000 });
        await page.evaluate(() => { navigator.clipboard.writeText = () => Promise.reject(new Error("denied")); });
        await scanner.getByRole("button", { name: "Copy text" }).click();
        await page.getByText("Could not copy scanned text.").waitFor();
        await shot("the clipboard refused the page's text");
        await scanner.getByText("Make note").click();
        await tap(page, "Save note");
        await page.waitForTimeout(1500);
        await shot("the note sent: what is said");
        await page.waitForTimeout(6000);
        await scanner.getByText("Draft options").scrollIntoViewIfNeeded();
        await shot("after it: Make note is not offered again for this text");
        await scanner.getByRole("button", { name: "Keep photo" }).first().click();
        await page.waitForTimeout(1500);
        await shot("the photo kept in the browser's Photos");
        await tap(page, "Close document");
        await page.waitForTimeout(800);
        await shot("the scan closed");
      },
    },
    {
      id: "scan-saves",
      title: "The PDF being saved, refused, unknown, undrawn; photos kept or refused",
      stories: [
        'spec/app/files/scan.md, "Story: Make the PDF, and keep the photo"',
        'spec/app/files/scan.md, "Story: Leave the scan and come back"',
        'spec/app/files/scan.md, "Story: Keep the scan as I work"',
      ],
      phone: (world) => {
        world.files.scanSaves = "refused";
        world.photos.keepCapture = () => Promise.resolve({ status: "failed" });
      },
      async run(capture) {
        const { page, shot, onPhone } = capture;
        const scanner = page.getByRole("dialog", { name: "Scan document" });
        const saves = (how: "confirmed" | "refused" | "unknown") => onPhone((world, answer) => { world.files.scanSaves = answer as "confirmed"; }, how);
        const scan = () => menu(page, "Files tools", "Scan document");
        const says = async (words: string) => {
          await scanner.getByText(words).waitFor({ timeout: 60_000 });
          await scanner.getByText(words).scrollIntoViewIfNeeded();
        };
        await capture.open("Files");
        await button(page, "Internal storage").waitFor();
        await scan();
        await page.locator('input[aria-label="Capture new page"]').setInputFiles(await paper(page, ["Invoice 12", "Due in thirty days"]));
        await scanner.getByRole("img", { name: "Document page 1" }).waitFor();
        await page.locator('input[aria-label="Capture new page"]').setInputFiles(await paper(page, ["Invoice 13", "Due on receipt"]));
        await scanner.getByRole("img", { name: "Document page 2" }).waitFor();
        await scanner.getByRole("button", { name: "Keep photo" }).first().click();
        await page.waitForTimeout(1200);
        await shot("Photos refused the photo: Keep photo is still offered");
        await onPhone((world) => { world.photos.keepCapture = () => Promise.resolve({ status: "saved", id: "kept-1" as never }); });
        await scanner.getByRole("button", { name: "Keep photo" }).first().click();
        await page.waitForTimeout(1200);
        await shot("the first photo kept, the second still offered");
        await scanner.getByRole("button", { name: "Keep photo" }).last().click();
        await page.waitForTimeout(1200);
        await shot("two photos kept: none offered");
        await page.context().route(/scanPdf\.worker/, (route) => route.abort());
        await tap(page, "Save PDF");
        await says("The PDF could not be prepared.");
        await shot("the PDF could not be prepared");
        await page.context().unroute(/scanPdf\.worker/);
        await tap(page, "Save PDF");
        await says("The PDF was not saved.");
        await shot("Android refused the save: nothing was written, Save PDF again");
        await saves("unknown");
        await hold(capture);
        await tap(page, "Save PDF");
        await page.waitForTimeout(2500);
        await shot("the PDF being saved: the pages cannot change");
        await capture.press("home");
        await capture.open("Files");
        await page.waitForTimeout(1000);
        await shot("Files left while Android saves: the scan is still open behind its picker");
        await free(capture);
        await says("Saving the PDF could not be confirmed.");
        await shot("saving the PDF could not be confirmed: Save PDF withdrawn");
        await tap(page, "Close document");
        await scan();
        await page.waitForTimeout(1200);
        await shot("reopened: the export still unconfirmed, the draft offered");
        await scanner.getByRole("button", { name: "Resume draft" }).first().click();
        await scanner.getByRole("img", { name: "Document page 2" }).waitFor();
        await page.waitForTimeout(600);
        await shot("the same pages again: the export is locked for them");
        await tap(page, "Move page 1 later");
        await page.waitForTimeout(800);
        await saves("confirmed");
        await tap(page, "Save PDF");
        await page.getByText("PDF saved.").first().waitFor({ timeout: 60_000 });
        await shot("other pages: the PDF saved, and said");
        await tap(page, "Close document");
        await page.waitForTimeout(600);
        await shot("the saved PDF listed in Recent");
        await scan();
        await page.waitForTimeout(1200);
        await scanner.getByText("Draft options").scrollIntoViewIfNeeded();
        await scanner.getByText("Draft options").click();
        await page.waitForTimeout(400);
        await scanner.getByRole("button", { name: "Delete draft" }).scrollIntoViewIfNeeded();
        await shot("the draft outlives the export");
      },
    },
    {
      id: "scan-searchable",
      title: "The searchable PDF: read, failed, edited, too much, refused, left while saving",
      stories: ['spec/app/files/scan.md, "Story: Make the PDF, and keep the photo"'],
      phone: (world) => { world.files.scanSaves = "refused"; },
      async run(capture) {
        const { page, shot, onPhone } = capture;
        const scanner = page.getByRole("dialog", { name: "Scan document" });
        const review = page.getByRole("dialog", { name: /Review (searchable PDF|text)/ });
        let failing = true;
        await page.context().route(/\/ocr\//, async (route) => {
          if (!failing) { await route.continue(); return; }
          await page.waitForTimeout(4000);
          await route.abort();
        });
        await capture.open("Files");
        await button(page, "Internal storage").waitFor();
        await menu(page, "Files tools", "Scan document");
        await page.locator('input[aria-label="Add page"]').setInputFiles(await paper(page, ["Minutes", "Approved by all"]));
        await scanner.getByRole("img", { name: "Document page 1" }).waitFor();
        await tap(page, "Searchable PDF");
        await review.waitFor();
        await shot("reading page 1 of 1");
        await review.getByText("Text could not be read.", { exact: false }).waitFor({ timeout: 70_000 });
        await shot("the text could not be read: close and try again");
        await review.getByRole("button", { name: "Cancel searchable PDF" }).click();
        failing = false;
        await tap(page, "Searchable PDF");
        await review.getByLabel("Page 1 line 1").waitFor({ timeout: 70_000 });
        await shot("the text to review before saving");
        await review.getByLabel("Page 1 line 1").fill("会議の議事録");
        await review.getByRole("button", { name: /reviewed searchable PDF/ }).click();
        await page.waitForTimeout(4000);
        await shot("text the PDF cannot carry");
        await review.getByLabel("Page 1 line 1").fill("Minutes of the meeting");
        await review.getByRole("button", { name: /reviewed searchable PDF/ }).click();
        await review.getByText("The PDF was not saved.").waitFor({ timeout: 60_000 });
        await shot("Android refused the save: the review stays");
        await review.getByRole("button", { name: "Keep reviewed text" }).click();
        await page.waitForTimeout(1000);
        await shot("the reviewed text kept with the page");
        await onPhone((world) => { world.files.scanSaves = "unknown"; });
        await hold(capture);
        await tap(page, "Searchable PDF");
        await review.getByLabel("Page 1 line 1").waitFor({ timeout: 70_000 });
        await review.getByRole("button", { name: /reviewed searchable PDF/ }).click();
        await review.getByText("Saving searchable PDF…").waitFor({ timeout: 60_000 });
        await page.waitForTimeout(2500);
        await shot("saving the searchable PDF");
        await capture.press("back");
        await page.waitForTimeout(800);
        await shot("Back while it saves: what the owner is told");
        await free(capture);
        await page.waitForTimeout(1500);
        await shot("the phone's answer came: what the scanner says");
      },
    },
    {
      id: "scan-large",
      title: "A document too large for a PDF",
      stories: ['spec/app/files/scan.md, "Story: Make the PDF, and keep the photo"'],
      async run(capture) {
        const { page, shot } = capture;
        const scanner = page.getByRole("dialog", { name: "Scan document" });
        const review = page.getByRole("dialog", { name: /Review (searchable PDF|text)/ });
        await capture.open("Files");
        await button(page, "Internal storage").waitFor();
        await menu(page, "Files tools", "Scan document");
        await scanner.waitFor();
        await page.waitForTimeout(1000);
        await tap(page, "Close document");
        await page.evaluate(async () => {
          const size = 2000;
          const canvas = new OffscreenCanvas(size, size);
          const context = canvas.getContext("2d");
          if (context === null) throw new Error("no canvas to draw on");
          const image = context.createImageData(size, size);
          const grain = new Uint32Array(image.data.buffer);
          for (let at = 0; at < grain.length; at += 1) grain[at] = (Math.random() * 0xffffff) | 0xff000000;
          context.putImageData(image, 0, 0);
          const blob = await canvas.convertToBlob({ type: "image/jpeg", quality: 0.9 });
          const pages = [1, 2, 3, 4, 5].map((id) => ({ page: { image: id, camera: false, text: id, blank: true, edits: 0, links: 0 }, blob, width: size, height: size, words: { text: "", lines: [], links: [] } }));
          await new Promise<void>((resolve, reject) => {
            const opened = indexedDB.open("alpha-scan-pages", 1);
            opened.onerror = () => reject(new Error(opened.error?.message));
            opened.onsuccess = () => {
              const store = opened.result.transaction("scan", "readwrite").objectStore("scan");
              store.put({ revision: 1, pages }, "current");
              store.transaction.oncomplete = () => { opened.result.close(); resolve(); };
            };
          });
        });
        await menu(page, "Files tools", "Scan document");
        await scanner.getByRole("button", { name: "Resume draft" }).first().click();
        await scanner.getByRole("img", { name: "Document page 5" }).waitFor({ timeout: 60_000 });
        await tap(page, "Searchable PDF");
        await review.getByRole("button", { name: /reviewed searchable PDF/ }).click();
        await page.getByText("This document is too large to save.").first().waitFor({ timeout: 90_000 });
        await shot("the document is too large to save, said in the review");
        await review.getByRole("button", { name: "Cancel searchable PDF" }).click();
        await page.getByText("This document is too large to save.").first().scrollIntoViewIfNeeded();
        await shot("and in the scanner: Save PDF can be tried again");
      },
    },
    {
      id: "scan-restart",
      title: "A restart cuts off the PDF's save",
      stories: ['spec/app/files/scan.md, "Story: Leave the scan and come back"'],
      phone: (world) => {
        world.files.scanSaves = "unknown";
        world.photos.keepCapture = () => new Promise(() => undefined);
      },
      async run(capture) {
        const { page, shot } = capture;
        const scanner = page.getByRole("dialog", { name: "Scan document" });
        await capture.open("Files");
        await button(page, "Internal storage").waitFor();
        await menu(page, "Files tools", "Scan document");
        await page.locator('input[aria-label="Capture new page"]').setInputFiles(await paper(page, ["Permit", "Valid until June"]));
        await scanner.getByRole("img", { name: "Document page 1" }).waitFor();
        await page.waitForTimeout(800);
        await scanner.getByRole("button", { name: "Keep photo" }).click();
        await page.waitForTimeout(800);
        await shot("before the restart: the photo on its way to Photos");
        await hold(capture);
        await tap(page, "Save PDF");
        await page.waitForTimeout(3000);
        await shot("before the restart: the PDF being saved as well");
        await page.reload();
        await button(page, "Internal storage").waitFor({ timeout: 60_000 });
        await page.waitForTimeout(800);
        await shot("after the restart: the scan closed");
        await menu(page, "Files tools", "Scan document");
        await page.waitForTimeout(1500);
        await shot("the scan after the restart: the save cut off, reported unconfirmed");
        if (await scanner.getByRole("button", { name: "Resume draft" }).first().isVisible()) {
          await scanner.getByRole("button", { name: "Resume draft" }).first().click();
          await page.waitForTimeout(1000);
          await shot("the draft resumed: its export stays locked, and its photo is not offered again");
        }
        await capture.press("home");
        await capture.open("Files");
        await page.waitForTimeout(800);
        await shot("Files left and back: the scan closed cleanly");
      },
    },
    {
      id: "agent-ask-first",
      title: "Ask before Alpha acts: a filter or an open asked from Files waits on its card, and a file slow to load",
      stories: ['spec/app/files/index.md, "Story: Let the agent read my files"'],
      async run(capture) {
        const { page, shot, world } = capture;
        const asked = async (id: string, operation: Parameters<typeof textReview>[2], said: string) => {
          await converse(page);
          proposes(world, id, operation, "", false);
          await say(page, said);
          await button(page, "Approve").waitFor({ timeout: 30_000 });
        };
        await askFirst(capture);
        await filesAt(capture, "Documents");
        await asked("ask-filter", { type: "files_filter", kind: "pdf", folder: "Download" }, "only the pdfs from my downloads");
        await shot("a filter asked from Files waits on its card: nothing is filtered");
        await tap(page, "Approve");
        await page.getByText("Showing 1 item in Files.").first().waitFor({ timeout: 30_000 });
        await shot("the filter approved: one item, as the agent is told");
        await tap(page, "Minimize chat");
        await page.waitForTimeout(600);
        await shot("Files went from Documents to the named folder and filtered it");
        await asked("ask-open", { type: "files_open", path: "Download/lease.pdf" }, "open the lease");
        await shot("an open asked from Files waits on its card: nothing is opened");
        await hold(capture);
        await tap(page, "Approve");
        await page.getByText("The result could not be confirmed. Check before trying again.").first().waitFor({ timeout: 40_000 });
        await shot("the file did not load within ten seconds: the result could not be confirmed");
        await tap(page, "Minimize chat");
        await page.waitForTimeout(600);
        await shot("the file still opening in Files");
        await free(capture);
        await page.getByText("Page 1 of 3").waitFor();
      },
    },
    {
      id: "change-cut-off",
      title: "A rename, a new folder and a move a restart cut off are unknown, and the move is not offered again",
      stories: [
        'spec/app/files/index.md, "Story: Change my files"',
        'spec/app/files/change.md, "Story: Change my files"',
        'spec/app/files/change.md, "Story: Come back to my changes after a restart"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        const restarted = async () => {
          await page.waitForTimeout(800);
          await page.reload();
          await row(page, "lease.pdf").waitFor({ timeout: 60_000 });
          await page.waitForTimeout(1000);
        };
        const toDocuments = async () => {
          await tap(page, "Move");
          await onTop(page, "Parent folder");
          await onTop(page, "Open Documents");
          await page.getByLabel("Destination path").getByText("Documents").waitFor();
        };
        await filesAt(capture, "Download");
        await stall(capture, "storageRename");
        await choose(page, "beach.jpg");
        await tap(page, "Rename");
        await page.getByRole("dialog").last().getByLabel("Name").fill("shore.jpg");
        await onTop(page, "Rename");
        await restarted();
        await page.getByText("Alpha cannot tell whether the phone could rename it").waitFor();
        await shot("a restart cut off a rename: Alpha cannot tell");
        await stall(capture, "storageCreateFolder");
        await options(page, "New folder");
        await page.getByRole("dialog").last().getByLabel("Name").fill("Trips");
        await onTop(page, "Create");
        await restarted();
        await page.getByText("Alpha cannot tell whether the phone could make the folder").waitFor();
        await shot("a restart cut off a new folder: Alpha cannot tell");
        await stall(capture, "storageTransfer");
        await choose(page, "lease.pdf");
        await toDocuments();
        await onTop(page, "Move here");
        await restarted();
        await page.getByText("Alpha cannot tell whether the phone could move them").waitFor();
        await shot("a restart cut off a move: Alpha cannot tell");
        await choose(page, "lease.pdf");
        await toDocuments();
        await shot("the item left unknown: Move here is not offered for it again");
        await onTop(page, "Cancel");
      },
    },
    {
      id: "share-hundred",
      title: "More than a hundred files selected, which cannot be shared",
      stories: ['spec/app/files/index.md, "Story: Change my files"'],
      phone: (world) => {
        for (let at = 1; at <= 99; at += 1) world.files.stored.push({ volume: "primary", path: `Download/photo ${String(at).padStart(3, "0")}.jpg`, directory: false, mimeType: "image/jpeg", size: 4_000 + at, modified: world.files.now - at * 60_000 });
      },
      async run(capture) {
        const { page, shot } = capture;
        await filesAt(capture, "Download");
        await choose(page);
        await tap(page, "Select all");
        await page.getByText("101 selected").waitFor();
        await shot("a hundred and one files selected: Share is not offered");
        await row(page, "photo 001.jpg").click();
        await page.getByText("100 selected").waitFor();
        await shot("a hundred files selected: Share is offered");
      },
    },
    {
      id: "trash-folder",
      title: "A deleted folder in the Trash; items held while an erase works; an erase the phone did in part, or not at all",
      stories: ['spec/app/files/trash.md, "Story: See what is in the Trash"', 'spec/app/files/trash.md, "Story: Erase for good"'],
      phone: (world) => {
        for (const [at, name] of ["old receipt.txt", "draft.txt", "notes copy.txt"].entries()) {
          world.files.trash.push({ id: String(100 + at), was: { volume: "primary", path: `Download/${name}`, directory: false, mimeType: "text/plain", size: 120, modified: world.files.now }, deletedAt: world.files.now - at * 86_400_000 });
        }
      },
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await filesAt(capture, "Documents");
        await choose(page, "Old");
        await tap(page, "Delete");
        await onTop(page, "Delete");
        await button(page, "Undo").waitFor();
        await button(page, "Undo").waitFor({ state: "detached", timeout: 15_000 });
        await unchoose(page);
        await options(page, "Browse storage");
        await tap(page, "Trash");
        await button(page, "Old").waitFor();
        await shot("a deleted folder in the Trash: its location, and no size");
        await tap(page, "Old");
        await page.waitForTimeout(400);
        await shot("the deleted folder's details");
        await onTop(page, "Cancel");
        await answers(capture, "storageEmptyTrash", failed);
        await stall(capture, "storageEmptyTrash");
        await tap(page, "draft.txt");
        await onTop(page, "Delete now");
        await onTop(page, "Delete");
        await page.waitForTimeout(800);
        await shot("an erase under way: the items held, none offered meanwhile");
        await resume(capture, "storageEmptyTrash");
        await page.getByText("The phone did not do all of it").waitFor();
        await shot("an erase the phone refused: everything still kept");
        await stall(capture, "storageEmptyTrash");
        await answers(capture, "storageEmptyTrash", { status: "ready", count: 2 });
        await tap(page, "Select items");
        for (const name of ["draft.txt", "notes copy.txt", "old receipt.txt"]) await tap(page, `Select ${name}`);
        await tap(page, "Delete forever");
        await onTop(page, "Delete");
        await page.waitForTimeout(600);
        await onPhone((world) => {
          for (const id of ["101", "102"]) world.files.trash.splice(world.files.trash.findIndex((one) => one.id === id), 1);
        });
        await resume(capture, "storageEmptyTrash");
        await page.getByText("Alpha cannot tell how far the phone got").waitFor();
        await page.waitForTimeout(800);
        await shot("an erase the phone did in part, two of three: Alpha cannot tell how far it got");
        await answers(capture, "storageEmptyTrash");
      },
    },
    {
      id: "trash-undo",
      title: "Undo pressed, and refused by the phone or cut off by a restart",
      stories: ['spec/app/files/trash.md, "Story: Delete into the Trash"', 'spec/app/files/trash.md, "Story: Come back to the Trash after a restart"'],
      phone: (world) => {
        const kept = sessionStorage.getItem("capture-files");
        if (kept !== null) {
          const { stored, trash } = JSON.parse(kept) as Pick<typeof world.files, "stored" | "trash">;
          world.files.stored.splice(0, Infinity, ...stored);
          world.files.trash.splice(0, Infinity, ...trash);
        }
        addEventListener("pagehide", () => { sessionStorage.setItem("capture-files", JSON.stringify({ stored: world.files.stored, trash: world.files.trash })); });
      },
      async run(capture) {
        const { page, shot } = capture;
        const deletes = async (name: string) => {
          await unchoose(page);
          await choose(page, name);
          await tap(page, "Delete");
          await onTop(page, "Delete");
          await button(page, "Undo").waitFor();
          await unchoose(page);
        };
        await filesAt(capture, "Download");
        await answers(capture, "storageRestore", failed);
        await deletes("lease.pdf");
        await tap(page, "Undo");
        await page.waitForTimeout(1500);
        await shot("Undo refused by the phone: the file still gone, and Files says nothing");
        await options(page, "Browse storage");
        await tap(page, "Trash");
        await page.getByText("The phone did not do all of it").waitFor();
        await shot("the Trash says the phone did not do all of it");
        await answers(capture, "storageRestore");
        await capture.press("back");
        await tap(page, "Internal storage");
        await row(page, "Download").click();
        await row(page, "beach.jpg").waitFor();
        await stall(capture, "storageRestore");
        await deletes("beach.jpg");
        await tap(page, "Undo");
        await page.waitForTimeout(800);
        await page.reload();
        await button(page, "Files options").waitFor({ timeout: 60_000 });
        await page.waitForTimeout(1500);
        await shot("a restart cut the Undo off: the file still gone, and Files says nothing");
        await options(page, "Browse storage");
        await tap(page, "Trash");
        await page.getByText("Alpha cannot tell how far the phone got").waitFor();
        await shot("the Trash says Alpha cannot tell how far the phone got with the Undo");
      },
    },
    {
      id: "correction-fails",
      title: "A picture with no edges to find, and a correction the canvas could not encode",
      stories: ['spec/app/files/correction.md, "Story: Correct a page\'s edges"'],
      async run(capture) {
        const { page, shot } = capture;
        const scanner = page.getByRole("dialog", { name: "Scan document" });
        const sheet = await paper(page, ["Corner to corner", "A page to straighten"]);
        const white = await whitePage(page);
        await capture.open("Files");
        await button(page, "Internal storage").waitFor();
        await menu(page, "Files tools", "Scan document");
        await page.locator('input[aria-label="Add page"]').setInputFiles(white);
        await scanner.getByRole("img", { name: "Document page 1" }).waitFor();
        await tap(page, "Correct page 1");
        await page.getByRole("button", { name: "Apply" }).waitFor();
        await page.waitForTimeout(1200);
        await shot("no edges found on the picture: the whole page is outlined");
        await tap(page, "Cancel correction");
        await page.locator('input[aria-label="Add page"]').setInputFiles(sheet);
        await scanner.getByRole("img", { name: "Document page 2" }).waitFor();
        await tap(page, "Correct page 2");
        await page.getByRole("button", { name: "Apply" }).waitFor();
        await page.waitForTimeout(1200);
        await shot("the second page's edges found, to apply");
        await page.evaluate(() => {
          OffscreenCanvas.prototype.convertToBlob = () => Promise.reject(new DOMException("The canvas could not be encoded", "EncodingError"));
          HTMLCanvasElement.prototype.toBlob = (done) => { done(null); };
        });
        await onTop(page, "Apply");
        await page.getByText("The page could not be corrected.").waitFor({ timeout: 30_000 });
        await shot("Apply failed: the page could not be corrected, and it is as it was");
      },
    },
    {
      id: "scan-delete",
      title: "Deleting a draft that another took the place of, or that could not be deleted",
      stories: ['spec/app/files/scanDraft.md, "Story: Keep the scan as I work"'],
      async run(capture) {
        const { page, shot } = capture;
        const scanner = page.getByRole("dialog", { name: "Scan document" });
        const erase = async () => {
          if (!(await button(page, "Delete draft").isVisible())) await scanner.getByText("Draft options").click();
          await button(page, "Delete draft").click();
          await onTop(page, "Delete draft");
          await page.waitForTimeout(1500);
          await scanner.getByText("Draft options").scrollIntoViewIfNeeded();
        };
        await capture.open("Files");
        await button(page, "Internal storage").waitFor();
        await menu(page, "Files tools", "Scan document");
        await page.locator('input[aria-label="Add page"]').setInputFiles(await paper(page, ["Meeting notes", "Agenda and actions"]));
        await scanner.getByRole("img", { name: "Document page 1" }).waitFor();
        await page.waitForTimeout(1200);
        await page.evaluate(() => new Promise<void>((resolve, reject) => {
          const opened = indexedDB.open("alpha-scan-pages", 1);
          opened.onerror = () => reject(new Error(opened.error?.message));
          opened.onsuccess = () => {
            const store = opened.result.transaction("scan", "readwrite").objectStore("scan");
            const read = store.get("current");
            read.onsuccess = () => {
              const kept = read.result as { revision: number; pages: unknown[] };
              store.put({ revision: kept.revision + 1, pages: kept.pages }, "current");
              store.transaction.oncomplete = () => { opened.result.close(); resolve(); };
            };
          };
        }));
        await erase();
        await shot("deleting found another draft stored: that draft remains, the pages are gone, and nothing is said");
        await scanner.getByRole("button", { name: "Resume draft" }).first().click();
        await scanner.getByRole("img", { name: "Document page 1" }).waitFor();
        await page.waitForTimeout(1200);
        await shot("the other draft resumed: its page is back");
        await page.evaluate(() => { IDBObjectStore.prototype.put = function put(this: IDBObjectStore) { this.transaction.abort(); return undefined as never; }; });
        await erase();
        await shot("deleting the draft failed: the pages are gone from the scan, and nothing is said");
        if (!(await button(page, "Delete draft").isVisible())) await scanner.getByText("Draft options").click();
        await button(page, "Delete draft").waitFor();
        await shot("the draft that could not be deleted is still stored: Delete draft offered again, Resume draft not");
      },
    },
    {
      id: "scan-search-saved",
      title: "A searchable PDF of two pages, read in order, reviewed and saved",
      stories: ['spec/app/files/scan.md, "Story: Make the PDF, and keep the photo"'],
      phone: (world) => { world.files.scanSaves = "confirmed"; },
      async run(capture) {
        const { page, shot } = capture;
        const scanner = page.getByRole("dialog", { name: "Scan document" });
        const review = page.getByRole("dialog", { name: /Review (searchable PDF|text)/ });
        await capture.open("Files");
        await button(page, "Internal storage").waitFor();
        await menu(page, "Files tools", "Scan document");
        await page.locator('input[aria-label="Add page"]').setInputFiles(await whitePage(page));
        await scanner.getByRole("img", { name: "Document page 1" }).waitFor();
        await page.locator('input[aria-label="Add page"]').setInputFiles(await paper(page, ["Minutes of the meeting", ...Array.from({ length: 11 }, (_, at) => `Item ${String(at + 1)}: the committee approved the report`)]));
        await scanner.getByRole("img", { name: "Document page 2" }).waitFor();
        await tap(page, "Searchable PDF");
        await review.getByText("Reading page 2 of 2").waitFor({ timeout: 70_000 });
        await shot("reading page 2 of 2");
        await review.getByText("Reading page").waitFor({ state: "detached", timeout: 70_000 });
        await review.getByText("No text").scrollIntoViewIfNeeded();
        await shot("the review of both pages: the first has no text");
        await review.getByRole("button", { name: /reviewed searchable PDF/ }).click();
        await page.getByText("PDF saved.").first().waitFor({ timeout: 60_000 });
        await page.waitForTimeout(400);
        await shot("the searchable PDF saved and said: the review closed");
        await scanner.getByText("Review page text").first().click();
        await scanner.getByText("Review page text").first().scrollIntoViewIfNeeded();
        await page.waitForTimeout(500);
        await shot("the text it read is kept with the page");
      },
    },
  ],
};
