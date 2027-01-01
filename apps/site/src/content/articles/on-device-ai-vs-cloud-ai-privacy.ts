import type { Article } from "../model.ts";

export const article: Article = {
  slug: "on-device-ai-vs-cloud-ai-privacy",
  title: "On-Device AI vs Cloud AI: What Stays Private",
  description:
    "On-device AI keeps prompts on the phone, within hardware limits. How hybrid and private-cloud designs move data, and how to map the flows before you deploy.",
  heading: "On-device AI versus cloud AI: what actually stays on the phone",
  lede: "On-device AI runs the model on the phone, so a prompt and its answer need not leave it. Most real assistants are hybrid, and the privacy question is which requests leave, to whom, and under what guarantees.",
  published: "2026-12-30",
  solution: "private-ai-agent",
  sections: [
    {
      heading: "What on-device AI means",
      body: [
        "On device AI means the model's weights sit in the phone's storage and inference runs on the phone's own processors. Google's developer guidance for Gemini Nano describes the result plainly: prompts execute locally with no server call, which keeps sensitive data on the device, works offline and removes per-request inference cost [3].",
        "For an organisation choosing a private AI assistant or an enterprise AI assistant for staff, that is the attraction. A request that never crosses the network cannot be logged by a provider, retained by a provider or intercepted in transit.",
        "The claim has a boundary, though. It covers the inference step. It says nothing about where the assistant's memory is stored, whether speech is transcribed locally, or what a connected service does with the action the assistant takes. Each of those is a separate data flow and needs its own answer.",
      ],
    },
    {
      heading: "Model size and hardware limits",
      body: [
        "A phone cannot run the largest models. The limits are memory, the speed of the accelerators and the battery. Google's guidance says on-device inference speed depends on device hardware, and lists token limits, hardware limits and model capability boundaries as the reasons a developer may need the cloud as well [3].",
        "Model designers work hard to fit. Gemma 3n, a family Google describes as optimised for phones, laptops and tablets, loads more than 5 billion parameters in standard execution of its smaller variant, but can skip unused parameters and cache embeddings to fast storage so that the effective memory load is just under 2 billion parameters. Its context window is 32K tokens [5].",
        "Runtimes matter as much as models. Google's LiteRT-LM runtime, for example, runs language models on Android, iOS, web and desktop with GPU and NPU acceleration [6]. Whether a given handset has a suitable NPU, and enough free memory once the rest of the system is running, decides which model it can hold. Ask a vendor which model runs on which hardware, and test it on the device you will actually issue.",
      ],
    },
    {
      heading: "How Android isolates on-device AI",
      body: [
        "Running locally is not enough if the component that runs the model can talk to the network freely. Android addresses this with Private Compute Core, introduced in Android 12: an isolated environment inside the operating system, separate from apps, designed to restrict what information about an individual user reaches servers or other apps [2].",
        "AICore, the Android system service that hosts Gemini Nano, follows those principles. It can bind only to a restricted set of system packages, and that list can change only with a full system update. It has no direct internet access: model downloads and any other requests pass through Private Compute Services, an open-source companion app [3].",
        "Google also states that AICore handles each request in isolation and keeps no record of inputs or outputs after processing [4]. These are published design statements by the vendor. They are useful because they are specific enough to check against the open-source parts and to write into a security review.",
      ],
    },
    {
      heading: "Private cloud designs: Apple and Google",
      body: [
        "When a request is too large for the phone, some vendors now send it to a cloud built to behave more like the device. Apple's Private Cloud Compute, described in June 2024, is used only for requests that need larger models; on-device processing remains the preferred path [1].",
        "Apple sets out five requirements for it [1]:",
        [
          "Stateless computation: personal data is used only to fulfil the request and is not retained afterwards, including in logs.",
          "Enforceable guarantees: the protections rest on components that can be technically constrained and analysed.",
          "No privileged runtime access: no remote shell or similar interface lets staff bypass the protections.",
          "Non-targetability: an attacker cannot single out one user's data without a broad compromise of the system.",
          "Verifiable transparency: researchers can check that production software matches the published software.",
        ],
        "In that design the phone encrypts a request only to nodes that attest to running software recorded in a public transparency log, and sends nothing to a node it cannot validate [1].",
        "Google announced a comparable platform, Private AI Compute, in November 2025. It says the platform uses remote attestation and encryption to connect a device to a hardware-secured environment, and that data processed there is not accessible to Google [7].",
        "For a buyer, these designs narrow the gap between device and cloud, but they are the vendor's own cloud for the vendor's own features. They do not automatically cover a third-party model API that an assistant calls, and they do not tell you where your organisation's data ends up when the assistant acts in another system.",
      ],
    },
    {
      heading: "Hybrid designs in practice",
      body: [
        "Most deployed assistants are hybrid. Google's guidance describes the pattern: use the on-device model for offline and privacy-sensitive tasks, and route to a cloud model when the local one is unavailable or the query is too complex [3].",
        "The privacy consequence is that the routing rule becomes a security control. A sound hybrid design states, for each kind of request, where it runs and why. Useful questions for a supplier:",
        [
          "Which tasks always run on the device, and which may go to a cloud model?",
          "Is the routing fixed by policy, or decided at run time by the model or the network state?",
          "When a request leaves, exactly what is sent: the prompt, retrieved documents, memory, audio?",
          "Who is the provider, what do they retain, and can the organisation choose or change the provider?",
          "Can cloud routing be switched off for a role or a class of data, and what stops working if it is?",
        ],
      ],
    },
    {
      heading: "Map the data flows before deploying",
      body: [
        "The practical step is a data map, made before a pilot rather than after an incident. NIST Privacy Framework 1.1, published in December 2026, puts this first in its Identify function: inventory the systems that process data, their owners and operators including third parties, the data actions and their purposes, and the data elements involved [8].",
        "The same category asks the organisation to identify the processing environment, whether internal, cloud or third party and in which location, and to map the processing so that it shows the data actions, the components and who operates each one [8].",
        "Applied to an AI assistant, the map has a short list of rows: the prompt, the model's answer, long-term memory, speech in and out, documents retrieved, tool calls to connected systems, and logs. For each row, record where it is processed, who operates that environment, what is retained and for how long. A row marked \"on device\" should be backed by a design statement you can test, not by a label on a product page.",
      ],
    },
    {
      heading: "Where Alpha fits",
      body: [
        "Alpha builds AI phones to order on an open-source, Android-based system in which the agent, its memory and its database run on the phone, and an on-device model can write text answers. Alpha does not claim that nothing leaves the phone: model requests, speech and connected services can send relevant content to cloud providers, and the exact flows are defined for each deployment with the customer's security team. If you have one daily task where that boundary matters, bring it to the team and map it together.",
      ],
    },
  ],
  sources: [
    {
      title: "Private Cloud Compute: A new frontier for AI privacy in the cloud",
      publisher: "Apple Security Research",
      url: "https://security.apple.com/blog/private-cloud-compute/",
    },
    {
      title: "Android Private Compute Core Architecture",
      publisher: "Google (arXiv preprint 2209.10317)",
      url: "https://arxiv.org/abs/2209.10317",
    },
    {
      title: "Gemini Nano",
      publisher: "Android Developers",
      url: "https://developer.android.com/ai/gemini-nano",
    },
    {
      title: "An introduction to privacy and safety for Gemini Nano",
      publisher: "Android Developers Blog",
      url: "https://android-developers.googleblog.com/2024/10/introduction-to-privacy-and-safety-gemini-nano.html",
    },
    {
      title: "Gemma 3n model overview",
      publisher: "Google",
      url: "https://gemma.ai/models/gemma-3n/",
    },
    {
      title: "Run LLMs on-device with LiteRT-LM",
      publisher: "Google AI Edge",
      url: "https://developers.google.com/edge/mediapipe/solutions/genai/llm_inference/android",
    },
    {
      title: "Private AI Compute: our next step in building private and helpful AI",
      publisher: "Google",
      url: "https://blog.google/technology/ai/google-private-ai-compute/",
    },
    {
      title: "NIST Privacy Framework 1.1 (NIST CSWP 40)",
      publisher: "NIST",
      url: "https://nvlpubs.nist.gov/nistpubs/CSWP/NIST.CSWP.40.pdf",
    },
  ],
};
