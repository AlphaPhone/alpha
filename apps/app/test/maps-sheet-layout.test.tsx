// @vitest-environment happy-dom
import { Effect } from "effect";
import { afterEach, describe, expect, it } from "vitest";
import { Machine as MapsMachine } from "../gen/app__maps.effect.vibe";
import { Machine as ShellMachine } from "../gen/app__shell.effect.vibe";
import { Machine as CanvasMachine } from "../gen/app__shell__keyboard.effect.vibe";
import mapsArea from "../src/maps/index.tsx";
import { button, closeAll, drawn, only, open, press, underAct, until } from "./alpha.tsx";
import { scene } from "./fakes/scene.ts";

underAct();
afterEach(closeAll);

describe("Maps floating controls and sheet clearance under IME resize", () => {
  it('hides floating Recenter and credits when a raised search sheet crowds a short keyboard viewport and restores them on tall viewports (spec/app/maps/index.md, "Story: Search for a place"; spec/app/shell/keyboard.md, "Story: Type without the page turning sideways")', async () => {
    const running = await open({ ...scene(), phone: true }, only("home", "view:Maps"));
    const resizeViewport = (height: number) => drawn(() =>
      running.alpha.runtime.runPromise(
        Effect.ignore(Effect.flatMap(CanvasMachine, (canvas) => canvas.send({ type: "resize", width: 412, height, visible: height }))),
      ),
    );
    await drawn(() =>
      running.alpha.runtime.runPromise(
        Effect.ignore(Effect.flatMap(ShellMachine, (shell) => shell.send({ type: "openView", view: "Maps" }))),
      ),
    );
    const runtime = mapsArea.runtime(running.alpha);
    const setSheet = (sheet: "Peek" | "Half") => drawn(() =>
      runtime.runPromise(Effect.ignore(Effect.flatMap(MapsMachine, (m) => m.send({ type: "resize", sheet })))),
    );
    await until(running.alpha, runtime, MapsMachine, (s) => s.link.provider !== 0);

    await resizeViewport(915);
    await press("Search");
    await until(running.alpha, runtime, MapsMachine, (s) => s.searching && s.sheet === "Half");

    const recenterAtRest = button("Recenter");
    expect(recenterAtRest).toBeDefined();
    expect(recenterAtRest?.className).toContain("var(--alpha-safe-top,0px)");
    expect(recenterAtRest?.style.getPropertyValue("--alpha-maps-float-bottom")).toBe("534px");
    expect(document.body.textContent).toContain("OpenFreeMap");

    await resizeViewport(560);
    expect(button("Recenter")).toBeUndefined();
    expect(document.body.textContent).not.toContain("OpenFreeMap");

    await setSheet("Peek");
    await until(running.alpha, runtime, MapsMachine, (s) => s.sheet === "Peek");
    expect(button("Recenter")).toBeDefined();
    expect(document.body.textContent).toContain("OpenFreeMap");

    await setSheet("Half");
    await resizeViewport(915);
    await until(running.alpha, runtime, MapsMachine, (s) => s.sheet === "Half");
    expect(button("Recenter")).toBeDefined();
    expect(document.body.textContent).toContain("OpenFreeMap");
  });
});
