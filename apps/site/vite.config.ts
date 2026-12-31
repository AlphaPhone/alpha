import { copyFile, mkdir, readFile, writeFile } from "node:fs/promises";
import { dirname, join, resolve } from "node:path";
import { pathToFileURL } from "node:url";
import { build as bundle } from "esbuild";
import { ManagedRuntime } from "effect";
import { createElement } from "react";
import { renderToStaticMarkup, renderToString } from "react-dom/server";
import tokens from "@repo/design-system/tokens.json" with { type: "json" };
import tailwindcss from "@tailwindcss/vite";
import react from "@vitejs/plugin-react";
import vibelang from "vibelang-vite";
import { type Plugin, build, defineConfig } from "vite";
import { sitemapPath } from "./gen/site.ts";
import type { ContentView as Content, NotFound as Missing } from "./src/Content.tsx";
import type { LegalPage as Legal, policyPages as Pages } from "./src/Legal.tsx";
import type { Site } from "./src/Site.tsx";
import type { contentPages as Listed, origin as Origin, structured as Structured } from "./src/content/pages.ts";
import type { demo as Demo } from "./src/demo.vibe";

const symbol = resolve(import.meta.dirname, "../../packages/design-system/brand/symbol.svg");

const enterprise: Plugin = {
  name: "alpha-enterprise",
  transformIndexHtml: {
    order: "pre",
    async handler(html) {
      if (!html.includes("<!--MARK-->")) return html;
      const mark = (await readFile(symbol, "utf8"))
        .replace(/<style>.*?<\/style>/, "")
        .replace('fill="none"', 'fill="currentColor"');
      return html.replaceAll("<!--MARK-->", () => mark);
    },
  },
  configureServer(server) {
    server.middlewares.use((request, _response, next) => {
      if (/^\/(demo|terms|privacy|solutions|articles)(?:\/[a-z0-9-]*)?(?:\?|$)/.test(request.url ?? "")) request.url = "/demo.html";
      next();
    });
  },
};

const stable = { "alpha-home.webp": "src/alpha-home.webp", "alpha-mark.svg": "../../packages/design-system/brand/symbol.svg" };

const head: Plugin = {
  name: "alpha-site-head",
  transformIndexHtml: {
    order: "post",
    handler: (html) => html.includes('name="theme-color"') ? [] : [{ tag: "meta", attrs: { name: "theme-color", content: tokens.color.light.background }, injectTo: "head" }],
  },
};

function withPage(shell: string, html: string): string {
  return shell.replace('<div id="root"></div>', () => `<div id="root">${html}</div>`);
}

interface Head {
  readonly title: string;
  readonly description: string;
  readonly canonical: string;
  readonly type?: "article";
  readonly linked?: readonly object[];
}

const tag = (name: string, attrs: Record<string, string>) => renderToStaticMarkup(createElement(name, attrs));

/** The shell with one page's own title, description, address and structured data, open to search engines. */
function headed(shell: string, { title, description, canonical, type = undefined, linked = [] }: Head): string {
  const data = linked.map((item) => `<script type="application/ld+json">${JSON.stringify(item).replaceAll("<", "\\u003c")}</script>`).join("");
  return shell
    .replace('<meta name="robots" content="noindex" />', "")
    .replace(/<title>[^<]*<\/title>/, () => renderToStaticMarkup(createElement("title", null, title)))
    .replace(/<meta name="description"[^>]*>/, () => tag("meta", { name: "description", content: description }))
    .replace(/<meta property="og:description"[^>]*>/, () => tag("meta", { property: "og:description", content: description }))
    .replace(/<meta property="og:title"[^>]*>/, () => tag("meta", { property: "og:title", content: title }))
    .replace(/<meta property="og:type"[^>]*>/, () => tag("meta", { property: "og:type", content: type ?? "website" }))
    .replace(/<meta property="og:url"[^>]*>/, () => tag("meta", { property: "og:url", content: canonical }))
    .replace(/<link rel="canonical"[^>]*>/, () => tag("link", { rel: "canonical", href: canonical }))
    .replace("</head>", () => `${data}</head>`);
}

/** A page that is read, not run: the shell without the script that draws the walkthrough. */
function still(shell: string): string {
  return shell.replace(/<script type="module"[^>]*><\/script>/g, "").replace(/<link rel="modulepreload"[^>]*>/g, "");
}

function sitemap(pages: readonly { readonly url: string; readonly changed?: string }[]): string {
  const entries = pages.map(({ url, changed }) => `  <url>\n    <loc>${url}</loc>${changed === undefined ? "" : `\n    <lastmod>${changed}</lastmod>`}\n  </url>`);
  return `<?xml version="1.0" encoding="UTF-8"?>\n<urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">\n${entries.join("\n")}\n</urlset>\n`;
}

function prerender(): Plugin {
  let root = "";
  let out = "";
  let configFile: string | undefined;
  return {
    name: "alpha-site-prerender",
    apply: (_, { command, isSsrBuild }) => command === "build" && !isSsrBuild,
    configResolved(config) {
      root = config.root;
      out = resolve(config.root, config.build.outDir);
      configFile = config.configFile;
    },
    async closeBundle() {
      const server = join(root, ".cache/prerender");
      await build({ configFile, root, logLevel: "warn", build: { ssr: true, outDir: server, emptyOutDir: true, rolldownOptions: { input: { Site: "src/Site.tsx", Legal: "src/Legal.tsx", Content: "src/Content.tsx", pages: "src/content/pages.ts", demo: "src/demo.vibe" } } } });
      const built = (name: string) => import(pathToFileURL(join(server, `${name}.js`)).href);
      const { Site: drawn } = (await built("Site")) as { Site: typeof Site };
      const { LegalPage, policyPages } = (await built("Legal")) as { LegalPage: typeof Legal; policyPages: typeof Pages };
      const { ContentView, NotFound } = (await built("Content")) as { ContentView: typeof Content; NotFound: typeof Missing };
      const { contentPages, origin, structured } = (await built("pages")) as { contentPages: typeof Listed; origin: typeof Origin; structured: typeof Structured };
      const { demo } = (await built("demo")) as { demo: typeof Demo };
      const runtime = ManagedRuntime.make(demo);
      let page: string;
      try {
        page = renderToString(createElement(drawn, { runtime }));
      } finally {
        await runtime.dispose();
      }
      const index = join(out, "demo.html");
      const shell = await readFile(index, "utf8");
      await writeFile(index, withPage(shell, page));
      await Promise.all(policyPages.map((policy) => {
        const title = policy.document.title;
        const html = renderToString(createElement(LegalPage, { page: policy }));
        return writeFile(join(out, `${policy.path.slice(1)}.html`), withPage(headed(shell, { title, description: title, canonical: origin + policy.path }), html));
      }));
      const read = still(shell);
      await Promise.all(contentPages.map(async (page) => {
        const file = join(out, `${page.path.slice(1)}.html`);
        await mkdir(dirname(file), { recursive: true });
        const head = { title: page.title, description: page.description, canonical: origin + page.path, type: page.kind === "article" ? "article" as const : undefined, linked: structured(page) };
        await writeFile(file, withPage(headed(read, head), renderToStaticMarkup(createElement(ContentView, { page }))));
      }));
      await writeFile(join(out, "404.html"), withPage(read.replace(/<title>[^<]*<\/title>/, "<title>Page not found | Alpha</title>").replace(/\s*<link rel="canonical"[^>]*>/, "").replace(/\s*<meta property="og:url"[^>]*>/, ""), renderToStaticMarkup(createElement(NotFound))));
      await writeFile(join(out, sitemapPath.slice(1)), sitemap([
        { url: `${origin}/` },
        ...policyPages.map(({ path }) => ({ url: origin + path })),
        ...contentPages.map((page) => ({ url: origin + page.path, changed: page.kind === "article" ? page.article.published : undefined })),
      ]));
      await bundle({
        entryPoints: [join(root, "enterprise/delivery/pages-entry.mjs")],
        bundle: true,
        format: "esm",
        platform: "browser",
        minify: true,
        outfile: join(out, "_worker.js"),
      });
      await Promise.all(Object.entries(stable).map(([name, source]) => copyFile(resolve(root, source), join(out, name))));
    },
  };
}

export default defineConfig(({ isSsrBuild }) => ({
  plugins: [vibelang(), react(), tailwindcss(), enterprise, head, prerender()],
  build: isSsrBuild ? {} : { rolldownOptions: { input: ["index.html", "demo.html"] } },
}));
