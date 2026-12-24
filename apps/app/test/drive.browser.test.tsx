import { afterEach, expect, it } from "vitest";
import { page } from "vitest/browser";
import { defaults } from "../gen/app__home__tiles.effect.vibe";
import { savedKey, written } from "../src/home/saved.vibe";
import { closeAll, coverLifted, only, openOver } from "./alpha.tsx";
import { scene } from "./fakes/scene.ts";
import { fakeWorld } from "./fakes/world.vibe";
import "../src/main.css";

afterEach(closeAll);

function pdfOf(pages: number, width = 306, height = 396): Uint8Array<ArrayBuffer> {
  const kids = Array.from({ length: pages }, (_, at) => `${at + 3} 0 R`).join(" ");
  const objects = [
    "<< /Type /Catalog /Pages 2 0 R >>",
    `<< /Type /Pages /Kids [${kids}] /Count ${pages} >>`,
    ...Array.from({ length: pages }, (_, at) =>
      `<< /Type /Page /Parent 2 0 R /MediaBox [0 0 ${width} ${height}] /Resources << /Font << /F1 ${pages + 3} 0 R >> >> /Contents ${pages + 4 + at} 0 R >>`),
    "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>",
    ...Array.from({ length: pages }, (_, at) => {
      const words = `BT /F1 12 Tf 20 200 Td (Chapter ${at + 1}) Tj ET`;
      return `<< /Length ${words.length} >>\nstream\n${words}\nendstream`;
    }),
  ];
  let file = "%PDF-1.4\n";
  const offsets = objects.map((object, index) => {
    const offset = file.length;
    file += `${index + 1} 0 obj\n${object}\nendobj\n`;
    return `${String(offset).padStart(10, "0")} 00000 n \n`;
  });
  const size = objects.length + 1;
  return new TextEncoder().encode(`${file}xref\n0 ${size}\n0000000000 65535 f \n${offsets.join("")}trailer\n<< /Root 1 0 R /Size ${size} >>\nstartxref\n${file.length}\n%%EOF\n`);
}

function shown(selector: string): HTMLElement {
  const element = document.querySelector<HTMLElement>(`[data-alpha-covers-assistant] ${selector}`);
  if (element === null) throw new Error(`Missing ${selector}`);
  return element;
}

/** Whether `inner` lies whole between the top and the bottom of `outer`. */
function inView(inner: Element, outer: Element): boolean {
  const [at, frame] = [inner.getBoundingClientRect(), outer.getBoundingClientRect()];
  return at.top >= frame.top - 1 && at.bottom <= frame.bottom + 1;
}

// spec/app/drive/viewer.md, "Story: View PDF, media, images, text and sandboxed HTML safely"; spec/app/drive/viewer.md, "Story: Edit Docs, Sheets, Slides and Plain Text with conflict safety"
it("Read a PDF, a text file and a sheet from Drive", async () => {
  await page.viewport(390, 844);
  localStorage.setItem(savedKey, written(defaults));
  const world = scene();
  world.drive.accounts = [{
    configured: true, connected: true, reason: "connected", identity: { id: "google-1", email: "owner@alpha.test", name: "Owner" }, linkedAt: "2026-11-01T10:00:00.000Z",
    grantedCapabilities: ["google.basic_identity", "google.drive.read", "google.drive.write"], connectionId: "grant-drive-1",
  }];
  for (const file of world.drive.files) if (file.id === "pdf-handbook") file.parents = ["root"];
  world.drive.files.push(...world.drive.files.filter((file) => file.id === "pdf-handbook").map((file) => ({ ...file, id: "pdf-slides", name: "Slides.pdf" })));
  world.drive.contents.set("pdf-slides", { mimeType: "application/pdf", bytes: pdfOf(12, 1600, 900) });
  const written200 = Array.from({ length: 200 }, (_, at) => at % 50 === 49 ? `Line ${at + 1} budget` : `Line ${at + 1}`).join("\n");
  world.drive.contents.set("pdf-handbook", { mimeType: "application/pdf", bytes: pdfOf(6) });
  world.drive.contents.set("txt-notes", { mimeType: "text/plain", bytes: new TextEncoder().encode(written200) });
  world.drive.sheets.get("sheet-budget")?.tabs[0]?.values.push(...Array.from({ length: 60 }, (_, at) => [`Team ${at + 1}`, "1", "2"]));
  const { alpha } = await openOver(fakeWorld(world), only("home", "view:Drive", "view:Settings"));
  await coverLifted(alpha);
  await page.getByRole("button", { name: "Drive", exact: true }).click();

  // spec/app/drive/viewer.md, "PDF pages render through Read tickets within the page count, with zoom and in-document search"
  await page.getByText("Handbook.pdf").first().click();
  await expect.poll(() => document.querySelectorAll("article").length, { timeout: 15_000 }).toBe(6);
  const sheet = (number: number) => shown(`article:nth-child(${number})`);
  const state = () => ({ on: shown("article[aria-current]").querySelector("img")?.alt, drawn: [...document.querySelectorAll("article")].flatMap((one, at) => one.querySelector("img") ? [at + 1] : []) });
  await expect.poll(state, { timeout: 15_000 }).toEqual({ on: "Handbook.pdf page 1", drawn: [1, 2, 3, 4, 5] });
  const pages = sheet(1).parentElement ?? document.body;
  expect(sheet(1).offsetHeight).toBeCloseTo(sheet(1).offsetWidth * 396 / 306, -1);
  pages.scrollTop = sheet(3).offsetTop;
  await expect.poll(state, { timeout: 15_000 }).toEqual({ on: "Handbook.pdf page 3", drawn: [1, 2, 3, 4, 5] });
  pages.scrollTop = 0;
  await expect.poll(() => state().on).toBe("Handbook.pdf page 1");

  await page.getByRole("button", { name: "Search in PDF" }).click();
  await page.getByRole("searchbox", { name: "Search in PDF" }).fill("Chapter");
  await expect.element(page.getByText("1/6", { exact: true }), { timeout: 15_000 }).toBeVisible();
  await page.getByRole("searchbox", { name: "Search in PDF" }).fill("Handbook");
  await expect.poll(() => page.getByRole("button", { name: "Next match" }).elements().length).toBe(0);
  await page.getByRole("searchbox", { name: "Search in PDF" }).fill("Chapter");
  await page.getByRole("button", { name: "Previous match" }).click();
  await expect.poll(() => [state(), inView(sheet(6), pages)], { timeout: 15_000 }).toEqual([{ on: "Handbook.pdf page 6", drawn: [1, 2, 3, 4, 5, 6] }, true]);
  await page.getByRole("button", { name: "Next match" }).click();
  await expect.poll(() => [state().on, inView(sheet(1), pages)]).toEqual(["Handbook.pdf page 1", true]);
  await page.getByRole("button", { name: "Back", exact: true }).last().click();

  await page.getByText("Slides.pdf").first().click();
  await expect.poll(() => document.querySelectorAll("article").length, { timeout: 15_000 }).toBe(12);
  const deck = sheet(1).parentElement ?? document.body;
  const seen = () => {
    const frame = deck.getBoundingClientRect();
    const undrawn = [...deck.children].flatMap((one, at) => {
      const { top, bottom } = one.getBoundingClientRect();
      return bottom > frame.top && top < frame.bottom && !one.querySelector("img")?.naturalWidth ? [at + 1] : [];
    });
    return { on: state().on, undrawn, whole: inView(shown("article[aria-current]"), deck) };
  };
  const resting = async (number: number) => {
    const settled = { on: `Slides.pdf page ${number}`, undrawn: [], whole: true };
    let looks: ReturnType<typeof seen>[] = [];
    await expect.poll(() => (looks = [...looks.slice(-1), seen()]), { timeout: 15_000 }).toEqual([settled, settled]);
  };
  await resting(1);
  await page.getByRole("button", { name: "Search in PDF" }).click();
  await page.getByRole("searchbox", { name: "Search in PDF" }).fill("Chapter");
  await expect.element(page.getByText("1/12", { exact: true }), { timeout: 15_000 }).toBeVisible();
  for (const [step, number] of [["Previous", 12], ["Previous", 11], ["Previous", 10], ["Previous", 9], ["Previous", 8], ["Previous", 7], ["Previous", 6], ["Previous", 5], ["Previous", 4], ["Previous", 3], ["Previous", 2], ["Next", 3]] as const) {
    await page.getByRole("button", { name: `${step} match` }).click();
    await resting(number);
  }
  deck.scrollTop = deck.scrollHeight;
  await resting(12);
  await page.getByRole("button", { name: "Back", exact: true }).last().click();

  await page.getByText("README.txt").first().click();
  await page.getByRole("button", { name: "Find", exact: true }).click();
  await page.getByRole("searchbox", { name: "Find in file" }).fill("budget");
  for (const line of ["Line 50 budget", "Line 100 budget", "Line 150 budget", "Line 200 budget", "Line 50 budget"]) {
    await expect.poll(() => {
      const found = document.querySelector("mark[aria-current]");
      const scroller = found?.parentElement?.parentElement;
      return [found?.parentElement?.textContent, scroller && inView(found, scroller)];
    }).toEqual([line, true]);
    await page.getByRole("button", { name: "Next match" }).click();
  }
  await page.getByRole("button", { name: "Back", exact: true }).last().click();

  await page.getByText("2026 Budget").first().click();
  await expect.element(page.getByRole("gridcell", { name: "Category" })).toBeVisible();
  const grid = shown("table").parentElement ?? document.body;
  const tops = () => ["Category", "Q1"].map((name) => page.getByRole("gridcell", { name, exact: true }).element().getBoundingClientRect().top).map(Math.floor);
  const [opened] = tops();
  expect(tops()).toEqual([opened, opened]);
  grid.scrollTop = 200;
  await expect.poll(() => [grid.scrollTop > 0, ...tops()]).toEqual([true, opened, opened]);
});
