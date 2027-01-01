import type { Article } from "../model.ts";

export const article: Article = {
  slug: "ai-agent-permissions-and-approvals",
  title: "AI Agent Permissions and Approvals: A Security Guide",
  description:
    "AI agent security for phones that act: prompt injection, excessive agency, least-privilege AI agent permissions, human approval and audit logs, per OWASP, NIST.",
  heading: "AI agent permissions and approvals: governing an agent that can act on a phone",
  lede: "An agent that can send, book, pay or delete needs three controls that do not depend on the model behaving: narrow permissions, a human approval before consequential actions, and a log of what it did.",
  published: "2026-12-30",
  solution: "private-ai-agent",
  sections: [
    {
      heading: "Why an acting agent changes the risk",
      body: [
        "A chatbot that gives a wrong answer wastes time. An agent on a phone that reads messages, opens files and sends email can do damage, because its output is an action. AI agent security is therefore less about what the model says and more about what the surrounding system lets it do.",
        "Two published frameworks give a buyer a shared vocabulary. The OWASP Top 10 for LLM Applications, whose current edition is dated 2025, lists prompt injection as its first risk and excessive agency as its sixth [3]. OWASP followed it in December 2025 with a separate Top 10 for Agentic Applications, aimed at autonomous systems [4]. NIST's AI Risk Management Framework supplies the governance structure around both [6].",
      ],
    },
    {
      heading: "Prompt injection is a design constraint",
      body: [
        "OWASP defines prompt injection as input that alters a model's behaviour or output in unintended ways. The direct form comes from the person typing. The indirect form arrives in content the model reads from outside, such as a web page or a file [1]. On a phone, that outside content includes every incoming email, message, calendar invite and shared document.",
        "NIST's Generative AI Profile describes the same split, and notes that researchers have used indirect injection to steal data and run code remotely [7]. OWASP adds that retrieval and fine-tuning do not fully remove the weakness [1].",
        "The UK's National Cyber Security Centre explains why. SQL injection could be fixed because queries can keep instructions and data apart. A language model has no such separation, so the NCSC describes it as an inherently confusable deputy and warns that the risk may never be fully mitigated [8]. Its advice follows from that: assume the model can be manipulated, and put deterministic safeguards around what it is able to do [8].",
      ],
    },
    {
      heading: "Excessive agency and least-privilege AI agent permissions",
      body: [
        "OWASP's excessive agency entry covers damaging actions taken in response to unexpected, ambiguous or manipulated model output, whatever caused it. It names three root causes [2]:",
        [
          "Excessive functionality: the agent has tools it does not need for its job.",
          "Excessive permissions: a tool can reach more data or systems than the task requires.",
          "Excessive autonomy: high-impact actions proceed without anyone checking them.",
        ],
        "The framing is useful in procurement because each cause maps to a question. What tools does the agent have? What can each tool touch? Which actions wait for a person?",
        "Least privilege is an old idea applied to a new actor. OWASP's mitigations are concrete: keep the set of tools to the minimum, avoid open-ended tools such as a general shell, limit each tool's permissions, and run tools in the context of the specific user so the agent can never do more than that person could [2].",
        "OWASP also asks for complete mediation: authorisation is enforced in the downstream system, not left to the model to decide [2]. The NCSC goes a step further. When a model processes content from an untrusted party, its privileges should drop to those of that party [8].",
        "Android already works this way for apps. Its permission model aims for user control, transparency and data minimisation, and tells developers to request only what a specific action needs, at the moment the user asks for that action [9]. Sensible AI agent permissions follow the same pattern, expressed per role:",
        [
          "A list of what the agent can read: which mailboxes, folders, chats and records.",
          "A separate list of what it can change or send, and through which integration.",
          "Scopes tied to the role's task, so a dispatcher's agent and a clinician's agent differ.",
          "No standing access to anything the task does not use.",
        ],
      ],
    },
    {
      heading: "Human in the loop AI: approval before consequential actions",
      body: [
        "Both OWASP entries name the same control. For prompt injection, it recommends human approval for privileged operations [1]. For excessive agency, it recommends that a user approve high-impact actions before they run [2]. NIST's AI RMF asks, in its Map function, that processes for human oversight be defined, assessed and documented [6].",
        "Human in the loop AI only works if the approval is meaningful. NIST's Generative AI Profile lists human-AI configuration among its twelve risks and names automation bias and over-reliance as failure modes [7]. A person who taps \"approve\" forty times an hour is not a control.",
        "Three design choices keep approvals real. Reserve them for actions that are hard to undo or that speak for the person: sending a message, spending money, deleting data, changing access. Show the exact action, recipient and content, not a summary written by the model. And make the approval a step the system enforces, so no instruction inside a document can skip it.",
      ],
    },
    {
      heading: "Audit logs and monitoring",
      body: [
        "Logging does not prevent a bad action. OWASP is explicit that logging and rate limiting only limit the damage from excessive agency [2]. They are still essential, because they are how an organisation learns that a control failed.",
        "The NCSC recommends logging inputs, outputs, tool calls and API calls, and watching for failed tool calls, which can show an attacker probing [8]. NIST's profile suggests monitoring and documenting cases where a human overrides the system, and treats incident logging and record keeping as groundwork for response [7].",
        "For an agent on a phone, a usable record states what the agent read, what it proposed, who approved or refused it, and what was finally done. Decide before deployment where that record lives, who can read it and how long it is kept, since the log itself contains sensitive content.",
      ],
    },
    {
      heading: "Using the NIST AI RMF to govern it",
      body: [
        "The AI RMF 1.0, published in January 2023, is voluntary and organises work into four functions: Govern, Map, Measure and Manage [6]. Its Generative AI Profile, NIST AI 600-1 of July 2024, is a cross-sector companion that defines twelve risks and suggests actions against them [7]. NIST released a draft update for comment on 9 December 2026, which it titles the SI Risk Management Framework 2.0, with comments due by 8 February 2027; until that is final, 1.0 and the profile are the published versions [5].",
        "In practice the functions become a short checklist: name an owner for the agent's permissions (Govern), list the tools, data and people it touches (Map), test it with adversarial content before release (Measure), and review logs and incidents on a schedule (Manage).",
      ],
    },
    {
      heading: "Where Alpha fits",
      body: [
        "Alpha builds AI phones to order in which the agent runs on the device, text and email always wait for the owner's approval, and each team chooses what the agent can see and when it must ask. Alpha does not claim to have solved prompt injection, and it holds no certification against the frameworks above; the permission and approval rules are set for each deployment with the customer's security team. If there is one task you would trust an agent with only under the right limits, bring that task to the team.",
      ],
    },
  ],
  sources: [
    {
      title: "LLM01:2025 Prompt Injection",
      publisher: "OWASP Gen AI Security Project",
      url: "https://genai.owasp.org/llmrisk/llm01-prompt-injection/",
    },
    {
      title: "LLM06:2025 Excessive Agency",
      publisher: "OWASP Gen AI Security Project",
      url: "https://genai.owasp.org/llmrisk/llm062025-excessive-agency/",
    },
    {
      title: "2025 Top 10 Risk & Mitigations for LLMs and Gen AI Apps",
      publisher: "OWASP Gen AI Security Project",
      url: "https://genai.owasp.org/llm-top-10/",
    },
    {
      title: "OWASP Top 10 for Agentic Applications for 2026",
      publisher: "OWASP Gen AI Security Project",
      url: "https://genai.owasp.org/resource/owasp-top-10-for-agentic-applications-for-2026/",
    },
    {
      title: "SI Risk Management Framework",
      publisher: "NIST",
      url: "https://www.nist.gov/itl/ai-risk-management-framework",
    },
    {
      title: "Artificial Intelligence Risk Management Framework (AI RMF 1.0), NIST AI 100-1",
      publisher: "NIST",
      url: "https://nvlpubs.nist.gov/nistpubs/ai/NIST.AI.100-1.pdf",
    },
    {
      title:
        "Artificial Intelligence Risk Management Framework: Generative Artificial Intelligence Profile, NIST AI 600-1",
      publisher: "NIST",
      url: "https://nvlpubs.nist.gov/nistpubs/ai/NIST.AI.600-1.pdf",
    },
    {
      title: "Prompt injection is not SQL injection (it may be worse)",
      publisher: "UK National Cyber Security Centre",
      url: "https://www.ncsc.gov.uk/blog-post/prompt-injection-is-not-sql-injection",
    },
    {
      title: "Permissions on Android",
      publisher: "Android Developers",
      url: "https://developer.android.com/guide/topics/permissions/overview",
    },
  ],
};
