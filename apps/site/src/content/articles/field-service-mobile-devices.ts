import type { Article } from "../model.ts";

export const article: Article = {
  slug: "field-service-mobile-devices",
  title: "Field Service Mobile Devices: What Technicians Need",
  description:
    "What field service mobile devices and a field service mobile app must do: work orders, offline use, routing, parts, proof of work, and how to choose hardware.",
  heading: "Field service mobile devices and apps: what technicians actually need",
  lede: "Field service mobile devices earn their place when a technician can open the job, do it without a signal, record it once and leave. The research points at paperwork and missing information, not hardware, as the main loss.",
  published: "2026-12-30",
  solution: "rugged-field-devices",
  sections: [
    {
      heading: "What the research says about a technician's day",
      body: [
        "Most published data on field service mobile devices and software comes from vendors, and it should be read with that in mind. It is still the best available, and its findings are consistent.",
        "A Salesforce survey of 350 full-time tradespeople and technicians in the United States, run in February and March 2025, found that respondents put administrative work at 30% of their working hours and service delivery at 28%. They estimated more than seven hours a week lost to low-value tasks such as manual data entry and job summaries, and said 47% of appointments do not go to schedule [1].",
        "An earlier Salesforce study, which included 1,792 field-based mobile workers, found that 82% of them struggle to balance speed with quality of service, while 86% of decision makers called field service critical to growing the business [2].",
        "The conclusion for a buyer is plain. The device and its software should be judged by how much recording, searching and re-keying they remove from the visit.",
      ],
    },
    {
      heading: "What a field service mobile app has to do",
      body: [
        "The core functions are stable across products. Microsoft's documentation for the Dynamics 365 Field Service mobile app is a fair inventory: view assigned bookings, get directions to the site, complete service tasks, add notes, track time, perform structured inspections, scan barcodes to find assets, create follow-up work orders and produce a service report [4].",
        "In practice a technician needs:",
        [
          "The work order with asset history, previous notes and the customer's description of the fault",
          "Offline operation, with a clear indication of what has and has not synchronised",
          "Route and schedule, updated as jobs move",
          "Parts: what is on the van, what is reserved for the job, what must be ordered",
          "Capture of photos, readings, barcodes and a customer signature",
          "A report the customer receives before the technician drives away",
        ],
      ],
    },
    {
      heading: "Offline operation is a design decision",
      body: [
        "Basements, plant rooms, rural sites and secure facilities have no dependable signal. Offline support is therefore a requirement, and its details matter more than its presence on a feature list.",
        "In the Microsoft app, an administrator must configure an offline profile that defines which data is downloaded and how often the app checks the server for changes. The first synchronisation can take some time, later synchronisation is automatic when a connection returns, and the app shows the sync status [5]. The documentation also notes that the product's refreshed mobile experience does not currently support working offline [4], which shows why offline behaviour has to be tested and not assumed.",
        "Questions worth asking of any product: how much asset history is held on the device, what happens when two people edit the same record, whether photos queue reliably, and whether the technician can tell at a glance that the day's jobs are loaded before leaving coverage.",
      ],
    },
    {
      heading: "Routing, parts and first-time fix",
      body: [
        "First-time fix rate is the share of jobs completed on the first visit with no return trip, extra parts or outside help. IBM's explainer gives the calculation as first-visit completions divided by total jobs, and names the usual causes of a low rate: parts that are not on the van, skills that do not match the job, and incomplete manuals, service histories or work order notes [3].",
        "All three are information problems that reach the technician through the device. Scheduling tools address the first two before the visit. Microsoft's Resource Scheduling Optimization, for example, assigns many jobs at once by weighing travel time, required skills, territories, promised time windows and priority [6]. The mobile device addresses the third on site, by putting history and documentation in the technician's hand.",
      ],
    },
    {
      heading: "Device choices: consumer phone, rugged handheld, purpose-built",
      body: [
        "There are three broad options, and the right one depends on the environment and the task.",
        "A consumer phone in a case is familiar and easy to replace. The points to check are battery life over a long shift, glove and wet use, scanning speed with the camera, and how long the model will stay on sale and supported.",
        "A rugged handheld or rugged smartphone is built for the conditions. Published specifications show what that means: Zebra lists drops to concrete, a tumble specification, IP65 and IP68 sealing, glove input and a screen that works when wet for its TC53e and TC58e [8], and Samsung publishes drop, temperature and immersion test conditions for the Galaxy XCover7 Pro [9]. Many such devices add a programmable key and a dedicated scanner.",
        "A purpose-built device goes further and fits the hardware and the software to one role. Android supports this directly: its dedicated-device features, which name field service management as an intended use, let an organisation lock a fully managed device to an approved set of apps behind a custom home app [7].",
        "Whichever is chosen, it needs to be managed. NIST SP 800-124 Revision 2 covers the security of both organisation-provided and personally owned mobile devices through deployment, use and disposal [10], and it is a sound basis for the policy behind a field fleet.",
      ],
    },
    {
      heading: "Where an AI assistant can help",
      body: [
        "Technicians are open to it. In the 2025 Salesforce survey, 81% of respondents believed AI agents could help them work more efficiently, and they estimated that agents could take about 35% of their administrative tasks. Over 90% said hands-free technology would improve efficiency, safety and quality [1]. These are expectations reported to a vendor, not measured outcomes.",
        "The credible uses follow from where the time goes:",
        [
          "Drafting the job summary and service report from notes, readings and photos",
          "Answering questions from manuals and the asset's service history",
          "Taking dictation when hands are occupied or gloved",
          "Preparing the parts request or follow-up work order for approval",
        ],
        "Three conditions decide whether this works in the field. The assistant must be useful without a signal, a person must approve anything sent to a customer or written to a system of record, and the organisation must know which content leaves the device.",
      ],
    },
    {
      heading: "Where Alpha fits",
      body: [
        "Alpha builds AI phones and reinforced handhelds to order: a tailored Android-based operating system with a home screen built around the role, an AI agent that runs on the device, and custom integrations with systems such as dispatch and files. The agent, its memory and its database run on the phone, and text and email wait for the owner's approval; model requests and connected services can send relevant content to cloud providers, with the data flows defined per deployment. Alpha is not a field service management suite and does not replace one. A project starts from one daily task, so bring the one that costs your technicians the most time.",
      ],
    },
  ],
  sources: [
    {
      title: "Tradespeople, Techs Waste Nearly a Full Day's Work Weekly on Paperwork, 81% Think AI Agents Can Help",
      publisher: "Salesforce",
      url: "https://www.salesforce.com/news/stories/field-service-agentic-ai-transformation/",
    },
    {
      title: "Nearly 80% of High-Performing Field Service Organizations Use AI — Here's What Else They're Doing Right",
      publisher: "Salesforce",
      url: "https://www.salesforce.com/news/stories/field-service-data-2023/",
    },
    {
      title: "What is first-time fix rate (FTFR)?",
      publisher: "IBM",
      url: "https://www.ibm.com/think/topics/first-time-fix-rate",
    },
    {
      title: "Dynamics 365 Field Service mobile app overview",
      publisher: "Microsoft Learn",
      url: "https://learn.microsoft.com/en-us/dynamics365/field-service/mobile/overview",
    },
    {
      title: "Work offline and update offline data",
      publisher: "Microsoft Learn",
      url: "https://learn.microsoft.com/en-us/dynamics365/field-service/work-offline-mobile-app",
    },
    {
      title: "Overview of Resource Scheduling Optimization for Dynamics 365 Field Service",
      publisher: "Microsoft Learn",
      url: "https://learn.microsoft.com/en-us/dynamics365/field-service/rso-overview",
    },
    {
      title: "Dedicated devices overview",
      publisher: "Android Developers",
      url: "https://developer.android.com/work/dpc/dedicated-devices",
    },
    {
      title: "TC53e, TC53e-RFID and TC58e Mobile Computers Specification Sheet",
      publisher: "Zebra Technologies",
      url: "https://www.zebra.com/us/en/products/spec-sheets/mobile-computers/handheld/tc53e-tc53e-rfid-tc58e.html",
    },
    {
      title: "Galaxy XCover7 Pro (SM-G766BZKDSTS) product page and footnotes",
      publisher: "Samsung Australia",
      url: "https://www.samsung.com/au/business/smartphones/xcover/galaxy-xcover7-pro-sm-g766bzkdsts",
    },
    {
      title: "NIST SP 800-124 Rev. 2, Guidelines for Managing the Security of Mobile Devices in the Enterprise",
      publisher: "NIST",
      url: "https://csrc.nist.gov/pubs/sp/800/124/r2/final",
    },
  ],
};
