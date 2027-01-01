// spec/site/index.md, "Each solution and each article has its own public address"
export const solutionSlugs = [
  "secure-phone-for-government",
  "secure-enterprise-phone",
  "custom-android-os",
  "custom-android-devices",
  "private-ai-agent",
  "enterprise-integrations",
  "rugged-field-devices",
  "dedicated-android-devices",
  "frontline-worker-devices",
  "healthcare-mobile-devices",
  "open-source-android-phone",
  "device-experience-design",
] as const;

export type SolutionSlug = (typeof solutionSlugs)[number];

/** A paragraph, or a list of short items. A paragraph of an article cites a source as `[n]`, counted from 1. */
export type Passage = string | readonly string[];

export interface Section {
  readonly heading: string;
  readonly body: readonly Passage[];
}

export interface Question {
  readonly question: string;
  readonly answer: string;
}

export interface Source {
  readonly title: string;
  readonly publisher: string;
  readonly url: `https://${string}`;
}

interface Page {
  readonly slug: string;
  /** The browser title and search headline, at most 60 characters. */
  readonly title: string;
  /** The search description, at most 160 characters. */
  readonly description: string;
  readonly heading: string;
  readonly lede: string;
  readonly sections: readonly Section[];
}

export interface Solution extends Page {
  readonly slug: SolutionSlug;
  /** The few words that name the solution in a list of links. */
  readonly label: string;
  /** The subject line of an inquiry sent by email from this page. */
  readonly subject: string;
  readonly questions: readonly Question[];
}

export interface Article extends Page {
  /** The day it was published, as YYYY-MM-DD. */
  readonly published: `${number}-${number}-${number}`;
  /** The solution a reader of this article is most likely to need. */
  readonly solution: SolutionSlug;
  readonly sources: readonly [Source, ...Source[]];
}
