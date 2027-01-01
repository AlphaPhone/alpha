// spec/site/index.md, "Story: Find Alpha by the work it is built for"
import { Button, Mark } from "@repo/ui";
import type { ReactNode } from "react";
import { articlesPath, inquiryPath, privacyPath, solutionsPath, termsPath } from "../gen/site.ts";
import { articles } from "./content/articles.ts";
import type { Article, Passage, Section, Solution } from "./content/model.ts";
import { type ContentPage, articlePath, articlesFor, inquiries, solutionOf, solutionPath, source } from "./content/pages.ts";
import { solutions } from "./content/solutions.ts";

const link = "text-primary underline underline-offset-4";
const quiet = "text-muted-foreground hover:text-primary";
const column = "mx-auto w-full px-5 sm:px-8";
const day = new Intl.DateTimeFormat("en", { dateStyle: "long", timeZone: "UTC" });

function cited(text: string): ReactNode[] {
  const fragments: ReactNode[] = [];
  let from = 0;
  for (const match of text.matchAll(/\[(\d+)\]/g)) {
    const [marker, number] = match;
    fragments.push(text.slice(from, match.index), <sup key={match.index}><a className="px-0.5 text-primary" href={`#source-${number}`} aria-label={`Source ${number}`}>{number}</a></sup>);
    from = match.index + marker.length;
  }
  fragments.push(text.slice(from));
  return fragments;
}

function Body({ sections }: { readonly sections: readonly Section[] }) {
  return sections.map(({ heading, body }) => (
    <section className="mt-12 grid gap-4" key={heading}>
      <h2 className="text-2xl font-semibold tracking-tight text-balance">{heading}</h2>
      {body.map((passage: Passage) => typeof passage === "string"
        ? <p className="text-lg leading-relaxed text-pretty" key={passage}>{cited(passage)}</p>
        : <ul className="grid list-disc gap-2 pl-6 text-lg leading-relaxed" key={passage.join()}>{passage.map((item) => <li key={item}>{cited(item)}</li>)}</ul>)}
    </section>
  ));
}

function Lead({ heading, lede, children }: { readonly heading: string; readonly lede: string; readonly children?: ReactNode }) {
  return (
    <>
      <h1 className="text-4xl leading-tight font-semibold tracking-tight text-balance">{heading}</h1>
      {children}
      <p className="mt-6 text-xl leading-relaxed text-pretty text-muted-foreground">{lede}</p>
    </>
  );
}

function Inquiry({ subject }: { readonly subject: string }) {
  return (
    <aside className="mt-16 rounded-panel bg-secondary px-6 py-10 sm:px-10" aria-labelledby="inquiry">
      <h2 id="inquiry" className="text-3xl font-semibold tracking-tight text-balance">What should your device do?</h2>
      <p className="mt-4 text-lg leading-relaxed text-pretty">Bring us one task your team does every day. We’ll map out the software, integrations and hardware for a pilot.</p>
      <div className="mt-8 flex flex-wrap items-center gap-x-6 gap-y-4">
        <Button asChild size="lg"><a href={inquiryPath}>Discuss your project</a></Button>
        <a className={link} href={`mailto:${inquiries}?subject=${encodeURIComponent(subject)}`}>{inquiries}</a>
      </div>
    </aside>
  );
}

function Links({ title, items }: { readonly title: string; readonly items: readonly { readonly path: string; readonly name: string; readonly note?: string }[] }) {
  return items.length === 0 ? null : (
    <nav className="mt-16" aria-label={title}>
      <h2 className="text-2xl font-semibold tracking-tight">{title}</h2>
      <ul className="mt-4 grid gap-4">
        {items.map(({ path, name, note }) => (
          <li key={path}>
            <a className={`text-lg font-medium ${link}`} href={path}>{name}</a>
            {note !== undefined && <p className="mt-1 text-pretty text-muted-foreground">{note}</p>}
          </li>
        ))}
      </ul>
    </nav>
  );
}

const read = (article: Article) => ({ path: articlePath(article), name: article.heading, note: article.description });
const offered = (solution: Solution) => ({ path: solutionPath(solution.slug), name: solution.label, note: solution.description });

function SolutionView({ solution }: { readonly solution: Solution }) {
  return (
    <article>
      <Lead heading={solution.heading} lede={solution.lede} />
      <Body sections={solution.sections} />
      <section className="mt-12 grid gap-6" aria-labelledby="questions">
        <h2 id="questions" className="text-2xl font-semibold tracking-tight">Questions teams ask</h2>
        {solution.questions.map(({ question, answer }) => (
          <div key={question}>
            <h3 className="text-lg font-semibold">{question}</h3>
            <p className="mt-1 text-lg leading-relaxed text-pretty">{answer}</p>
          </div>
        ))}
      </section>
      <Inquiry subject={solution.subject} />
      <Links title="Read more" items={articlesFor(solution).map(read)} />
    </article>
  );
}

function ArticleView({ article }: { readonly article: Article }) {
  const solution = solutionOf(article);
  return (
    <article>
      <Lead heading={article.heading} lede={article.lede}>
        <p className="mt-4 text-muted-foreground">Published <time dateTime={article.published}>{day.format(new Date(article.published))}</time></p>
      </Lead>
      <Body sections={article.sections} />
      <Inquiry subject={solution.subject} />
      <Links title="Related" items={[offered(solution), ...articlesFor(solution).filter((other) => other !== article).map(read)]} />
      <section className="mt-16" aria-labelledby="sources">
        <h2 id="sources" className="text-2xl font-semibold tracking-tight">Sources</h2>
        <ol className="mt-4 grid list-decimal gap-2 pl-6 text-muted-foreground">
          {article.sources.map(({ title, publisher, url }, index) => (
            <li id={`source-${index + 1}`} key={url}>
              <a className={`break-words ${link}`} href={url} rel="noopener">{title}</a>, {publisher}
            </li>
          ))}
        </ol>
      </section>
    </article>
  );
}

function Hub({ heading, lede, items }: { readonly heading: string; readonly lede: string; readonly items: Parameters<typeof Links>[0]["items"] }) {
  return (
    <>
      <Lead heading={heading} lede={lede} />
      <ul className="mt-12 grid gap-8">
        {items.map(({ path, name, note }) => (
          <li key={path}>
            <a className="text-2xl font-semibold tracking-tight underline-offset-4 hover:underline" href={path}>{name}</a>
            <p className="mt-2 text-lg text-pretty text-muted-foreground">{note}</p>
          </li>
        ))}
      </ul>
      <Inquiry subject="Alpha Enterprise" />
    </>
  );
}

function Shown({ page }: { readonly page: ContentPage }) {
  switch (page.kind) {
    case "solution": return <SolutionView solution={page.solution} />;
    case "article": return <ArticleView article={page.article} />;
    case "solutions": return <Hub heading="Devices built for the work your team does" lede="Alpha builds secure AI phones to order: custom hardware, a tailored Android OS and an agent that works across your systems. Start from the need closest to yours." items={solutions.map(offered)} />;
    case "articles": return <Hub heading="Guides to secure mobile, custom Android and on-device AI" lede="Researched explainers for the people who choose, secure and build devices for enterprise and government teams. Every claim is cited." items={articles.map(read)} />;
    default: {
      const _exhaustive: never = page;
      return _exhaustive;
    }
  }
}

function Frame({ current, children }: { readonly current?: ContentPage["kind"]; readonly children: ReactNode }) {
  return (
    <div className="flex min-h-svh flex-col">
      <header className={`flex h-18 shrink-0 items-center justify-between gap-4 ${column} max-w-240`}>
        <a href="/" className="flex items-center gap-2.5 text-2xl font-semibold tracking-tight">
          <Mark aria-hidden className="text-alpha" />
          Alpha
        </a>
        <nav className="flex items-center gap-5 font-medium" aria-label="Main">
          <a className={quiet} href={solutionsPath} aria-current={current === "solutions" ? "page" : undefined}>Solutions</a>
          <a className={quiet} href={articlesPath} aria-current={current === "articles" ? "page" : undefined}>Articles</a>
          <Button asChild size="sm"><a href={inquiryPath}>Contact us</a></Button>
        </nav>
      </header>
      <main className={`max-w-180 flex-1 pt-10 pb-20 sm:pt-16 ${column}`}>{children}</main>
      <footer className="border-t border-border py-10">
        <div className={`grid gap-8 ${column} max-w-240 sm:grid-cols-[2fr_1fr]`}>
          <nav aria-label="Solutions">
            <a className="font-semibold" href={solutionsPath}>Solutions</a>
            <ul className="mt-3 grid gap-2 sm:grid-cols-2">
              {solutions.map(({ slug, label }) => <li key={slug}><a className={quiet} href={solutionPath(slug)}>{label}</a></li>)}
            </ul>
          </nav>
          <nav aria-label="Alpha">
            <span className="font-semibold">Alpha</span>
            <ul className="mt-3 grid gap-2">
              <li><a className={quiet} href={articlesPath}>Articles</a></li>
              <li><a className={quiet} href={inquiryPath}>Contact</a></li>
              <li><a className={quiet} href={source}>Source on GitHub</a></li>
              <li><a className={quiet} href={privacyPath}>Privacy</a></li>
              <li><a className={quiet} href={termsPath}>Terms</a></li>
            </ul>
          </nav>
        </div>
      </footer>
    </div>
  );
}

/** A solution, an article or a list of either, with the way to the others and to an inquiry around it. */
export function ContentView({ page }: { readonly page: ContentPage }) {
  return <Frame current={page.kind}><Shown page={page} /></Frame>;
}

/** What an address that names no page shows: the way back to the pages there are. */
export function NotFound() {
  return (
    <Frame>
      <Lead heading="This page does not exist" lede="The address may have changed. The homepage, the solutions and the articles are all still here." />
      <Links title="Go to" items={[{ path: "/", name: "Alpha Enterprise Edition" }, { path: solutionsPath, name: "Solutions" }, { path: articlesPath, name: "Articles" }]} />
    </Frame>
  );
}
