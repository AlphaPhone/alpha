// spec/site/index.md, "Each solution and each article has its own public address"; spec/site/index.md, "The sitemap lists every public page"
import { articlesPath, solutionsPath } from "../../gen/site.ts";
import { articles } from "./articles.ts";
import type { Article, Solution, SolutionSlug } from "./model.ts";
import { solutions } from "./solutions.ts";

export const origin = "https://alphaphone.dev";
export const source = "https://github.com/AlphaPhone/alpha";
export const inquiries = "inquiries@alphaphone.dev";

interface Listed {
  readonly path: string;
  readonly title: string;
  readonly description: string;
}

export type ContentPage = Listed & (
  | { readonly kind: "solutions" }
  | { readonly kind: "solution"; readonly solution: Solution }
  | { readonly kind: "articles" }
  | { readonly kind: "article"; readonly article: Article }
);

export const solutionPath = (slug: SolutionSlug) => `${solutionsPath}/${slug}`;
export const articlePath = (article: Article) => `${articlesPath}/${article.slug}`;

export function solutionOf(article: Article): Solution {
  const found = solutions.find(({ slug }) => slug === article.solution);
  if (!found) throw new Error(`No solution ${article.solution}`);
  return found;
}

export const articlesFor = (solution: Solution) => articles.filter((article) => article.solution === solution.slug);

export const contentPages: readonly ContentPage[] = [
  {
    kind: "solutions",
    path: solutionsPath,
    title: "Solutions: Secure, Custom Android Devices | Alpha",
    description: "Secure phones, custom Android OS, purpose-built devices and private AI agents for enterprise and government teams. Find the Alpha solution for your work.",
  },
  ...solutions.map((solution) => ({ kind: "solution" as const, path: solutionPath(solution.slug), title: solution.title, description: solution.description, solution })),
  {
    kind: "articles",
    path: articlesPath,
    title: "Articles on Secure Mobile, Android and AI | Alpha",
    description: "Researched, cited guides to secure phones, custom Android, purpose-built devices and on-device AI for enterprise and government teams.",
  },
  ...articles.map((article) => ({ kind: "article" as const, path: articlePath(article), title: article.title, description: article.description, article })),
];

export function contentAt(pathname: string): ContentPage | undefined {
  return contentPages.find(({ path }) => path === pathname || `${path}/` === pathname);
}

const publisher = { "@type": "Organization", name: "Alpha", url: `${origin}/`, logo: `${origin}/alpha-mark.svg` };

function trail(page: ContentPage): readonly Listed[] {
  const hub = contentPages.find(({ kind }) => kind === (page.kind === "solution" ? "solutions" : "articles"));
  return page.kind === "solution" || page.kind === "article" ? [...(hub ? [hub] : []), page] : [page];
}

/** What a search engine is told about a page, as schema.org JSON-LD. */
export function structured(page: ContentPage): readonly object[] {
  const url = origin + page.path;
  const crumbs = {
    "@context": "https://schema.org",
    "@type": "BreadcrumbList",
    itemListElement: [{ path: "/", title: "Alpha" }, ...trail(page)].map(({ path, title }, index) => ({ "@type": "ListItem", position: index + 1, name: title, item: origin + path })),
  };
  if (page.kind === "article") {
    const { article } = page;
    return [crumbs, {
      "@context": "https://schema.org",
      "@type": "Article",
      headline: article.heading,
      description: article.description,
      datePublished: article.published,
      dateModified: article.published,
      mainEntityOfPage: url,
      image: `${origin}/og.png`,
      author: publisher,
      publisher,
      citation: article.sources.map(({ title, publisher: by, url: at }) => ({ "@type": "CreativeWork", name: title, publisher: by, url: at })),
    }];
  }
  if (page.kind === "solution") {
    const { solution } = page;
    return [crumbs, {
      "@context": "https://schema.org",
      "@type": "Service",
      name: solution.label,
      description: solution.description,
      url,
      provider: publisher,
      areaServed: "Worldwide",
      audience: { "@type": "BusinessAudience", name: "Enterprise and government teams" },
    }, {
      "@context": "https://schema.org",
      "@type": "FAQPage",
      mainEntity: solution.questions.map(({ question, answer }) => ({ "@type": "Question", name: question, acceptedAnswer: { "@type": "Answer", text: answer } })),
    }];
  }
  return [crumbs, {
    "@context": "https://schema.org",
    "@type": "CollectionPage",
    name: page.title,
    description: page.description,
    url,
    hasPart: (page.kind === "solutions" ? solutions.map(({ slug, label }) => ({ name: label, path: solutionPath(slug) })) : articles.map((article) => ({ name: article.heading, path: articlePath(article) })))
      .map(({ name, path }) => ({ "@type": "WebPage", name, url: origin + path })),
  }];
}
