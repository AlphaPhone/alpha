// spec/site/index.md, "Each solution and each article has its own public address"
import type { Section, Solution } from "./model.ts";

const pilot: Section = {
  heading: "How a project starts",
  body: [
    "Bring one task your team does every day. We map the software, the integrations and the hardware it needs, agree what a pilot must prove, and build that first.",
    [
      "A working session with the people who do the task and the people who secure it",
      "A written map of what the device shows, what it connects to and where data goes",
      "A pilot on real devices, sized to answer the open questions before a fleet is ordered",
    ],
  ],
};

export const solutions: readonly Solution[] = [
  {
    slug: "secure-phone-for-government",
    label: "Government and public sector",
    title: "Secure Phone for Government Teams | Alpha",
    description: "A secure government smartphone built to order: open-source Android OS, an on-device AI agent and data flows your security team defines and can audit.",
    heading: "A secure phone for government work, built around your requirements",
    lede: "Agencies rarely get to choose what a phone does with their data. Alpha builds the device, the Android-based OS and the on-device AI agent to the rules your security team writes, with source code they can read.",
    subject: "Alpha for government",
    sections: [
      {
        heading: "Why a commercial phone is a hard fit",
        body: [
          "A consumer smartphone ships with one vendor's services, update schedule and assistant. An agency can manage it, but cannot change what the system itself does or prove what it sends.",
          "Government teams ask for the opposite: a device whose software they can inspect, whose connections they can list, and whose assistant acts only inside limits they set.",
        ],
      },
      {
        heading: "What we build",
        body: [
          [
            "Alpha OS, an Android-based system whose source is public under the MIT licence, tailored to your mission and stripped of what it does not need",
            "An AI agent that runs on the phone, with its memory and database on the device, and that asks before it sends a message or an email",
            "Permitted services, approval rules and data handling written with your security team and built into the image",
            "Hardware matched to the work: a phone, a reinforced handheld or a tablet",
          ],
        ],
      },
      {
        heading: "What to know before you call",
        body: [
          "Alpha does not hold a government certification or accreditation today. If your programme needs a validated product, an evaluated configuration or an authority to operate, tell us which one at the start: the path, its cost and its timeline become part of the project plan, and we will say plainly when an existing validated device is the better choice.",
          "Model requests, speech and connected services can send relevant content to cloud providers. Which of them are allowed, and whether the text model runs on the device, is decided for your deployment.",
        ],
      },
      pilot,
    ],
    questions: [
      { question: "Is Alpha approved for classified use?", answer: "No. Alpha holds no certification or accreditation today. Programmes that need one should raise it in the first conversation so the evaluation path is planned from the start." },
      { question: "Can our security team audit the software?", answer: "Yes. Alpha is open source under the MIT licence, and a custom build for your agency is delivered with what your team needs to review it." },
      { question: "Does the AI agent send our data to the cloud?", answer: "The agent, its memory and its database run on the phone. Model requests, speech and connected services can send content to cloud providers; your deployment defines which are permitted." },
      { question: "Can it run on hardware we already buy?", answer: "Alpha OS runs today on a Google Pixel reference device. Other hardware is scoped per project." },
    ],
  },
  {
    slug: "secure-enterprise-phone",
    label: "Secure enterprise phones",
    title: "Secure Enterprise Phone, Built for Your Team | Alpha",
    description: "A secure phone for business: a tailored Android OS, an AI agent that asks before it acts, and app access and data flows your company controls.",
    heading: "A secure phone for the business that wants to decide what its phones do",
    lede: "Most secure phone projects add controls on top of a consumer device. Alpha starts one layer down: the operating system, the assistant and the hardware are built for your company, so the limits are part of the phone.",
    subject: "Alpha secure enterprise phone",
    sections: [
      {
        heading: "Security you can state in one page",
        body: [
          "A secure phone is one where you can answer three questions: what software runs on it, what the software may reach, and what leaves the device. On a phone built for you, the answers are design decisions, not settings to chase.",
          [
            "Choose what the agent can see, app by app",
            "Choose when it needs permission: texts and emails always wait for the owner",
            "Review a message before it leaves the phone",
            "Keep the agent's memory and database on the device",
          ],
        ],
      },
      {
        heading: "An AI agent your security team can accept",
        body: [
          "Staff already paste company data into consumer assistants. An agent that lives on a company phone, works across the company's own systems and asks before it acts gives them the help without the leak.",
          "Model requests, speech and connected services can send relevant content to cloud providers. We define the permitted services, approval rules and data handling with your security team, and an on-device model can write text answers where that is required.",
        ],
      },
      {
        heading: "Open source underneath",
        body: [
          "Alpha is published under the MIT licence. Your team can read the code that runs on its phones, and your company is not locked to a vendor's roadmap.",
          "Alpha is a young product without third-party security certifications. We say so early because buyers of secure phones should hear it from the vendor first.",
        ],
      },
      pilot,
    ],
    questions: [
      { question: "What is the most secure phone for a business?", answer: "The one whose software, connections and data flows your team can verify and control. For some companies that is a managed commercial phone; for others it is a device built for them." },
      { question: "Is Alpha an encrypted phone?", answer: "Alpha OS is based on Android and inherits its storage encryption and verified boot design. What matters as much is what the software sends, which is defined for your deployment." },
      { question: "Does Alpha replace our device management?", answer: "Alpha is the device and its operating system, not a management console. How fleets are enrolled and updated is designed with your IT team as part of the project." },
    ],
  },
  {
    slug: "custom-android-os",
    label: "Custom Android OS",
    title: "Custom Android OS Development for Enterprise | Alpha",
    description: "Custom Android OS development on AOSP: a tailored system image, launcher, system apps and an on-device AI agent, built and maintained for your devices.",
    heading: "A custom Android OS, tailored to the job your devices do",
    lede: "Alpha OS is an Android-based operating system we tailor for each customer: the home screen, the built-in apps, the permissions and the AI agent are designed for your roles and shipped as your own system image.",
    subject: "Alpha custom Android OS",
    sections: [
      {
        heading: "What customising Android actually covers",
        body: [
          "Android customisation runs from a launcher app to a full system image. A custom OS matters when the device must behave the same for every worker, start in the work, and do nothing it was not built for.",
          [
            "A home screen built around each role, such as the first job of the day for a field technician",
            "Built-in apps for mail, calendar, maps, files, notes and messaging, with the ones you do not need removed",
            "System-level control of what the agent and each app may access",
            "Your own update channel and release schedule",
          ],
        ],
      },
      {
        heading: "Built on open source",
        body: [
          "Alpha OS is built from the Android Open Source Project and published under the MIT licence. You get a system you can inspect and keep, not a black box.",
          "The full image runs today on a Google Pixel reference device, and the Alpha launcher installs on recent 64-bit Android phones. Other hardware is scoped per project.",
        ],
      },
      {
        heading: "An agent in the system, not an app on top",
        body: [
          "Because the agent is part of the OS, it can work across the built-in apps: read the work order, check the calendar, draft the message to dispatch. It asks before it sends, and your team sets what it can see.",
        ],
      },
      pilot,
    ],
    questions: [
      { question: "What is a custom Android OS?", answer: "A build of Android, usually from the open-source project, in which the launcher, system apps, permissions and update channel are changed for one organisation's devices." },
      { question: "Do you work from AOSP?", answer: "Yes. Alpha OS is built from the Android Open Source Project, and the source is public under the MIT licence." },
      { question: "Can we keep our existing apps?", answer: "Android apps that do not depend on services missing from your build keep working. Which Google services a build includes is one of the first decisions of a project." },
      { question: "Who maintains the OS after launch?", answer: "Updates and security patches are part of the engagement. The cadence and the support period are agreed before the pilot." },
    ],
  },
  {
    slug: "custom-android-devices",
    label: "Custom Android devices",
    title: "Custom Android Devices and Hardware Design | Alpha",
    description: "Custom Android devices designed for a specific job: phones, reinforced handhelds and tablets with a tailored OS and an AI agent that works on the device.",
    heading: "Custom Android devices, designed with the software that runs on them",
    lede: "Off-the-shelf hardware decides too much: the buttons, the battery, the scanner you do not have. Alpha designs the device and its operating system together, so a dedicated key can open the next work order, even with gloves on.",
    subject: "Alpha custom device",
    sections: [
      {
        heading: "Three starting points",
        body: [
          [
            "Phone: a familiar handset with a tailored OS, for teams that move between office and site",
            "Handheld: a reinforced device with dedicated keys, for work done standing, gloved or outdoors",
            "Tablet: a larger screen for plans, checklists and counters, paired with a phone or on its own",
          ],
          "These are concepts we tailor, not a catalogue. Screen, keys, battery, mounts and accessories follow from the task.",
        ],
      },
      {
        heading: "Hardware and software as one design",
        body: [
          "Buying a white-label device and adding an app leaves a seam: the hardware key does nothing useful, the home screen belongs to someone else. When one team owns both, the key, the home screen and the agent all point at the same job.",
        ],
      },
      {
        heading: "What to expect",
        body: [
          "Custom hardware takes longer than custom software and has minimum quantities. Most projects start on existing hardware with a tailored OS, prove the workflow in a pilot, and move to a custom form factor once the numbers justify it.",
          "Radio approval, carrier acceptance and any industry rating you need are planned as part of the hardware programme.",
        ],
      },
      pilot,
    ],
    questions: [
      { question: "Do you sell white-label phones?", answer: "No. Alpha designs devices for a specific job and ships them with a tailored OS, which is a different thing from relabelling a stock handset." },
      { question: "What is the minimum order?", answer: "It depends on how far the design departs from existing hardware. A tailored OS on existing devices has no hardware minimum; a new enclosure does." },
      { question: "Can a pilot use hardware we already own?", answer: "Often, yes. A pilot usually runs on a reference device so that the workflow is proven before hardware is commissioned." },
    ],
  },
  {
    slug: "private-ai-agent",
    label: "Private AI agent",
    title: "Private On-Device AI Agent for Enterprise | Alpha",
    description: "A private AI agent that runs on the phone, works across your systems and asks before it acts. On-device AI for teams that cannot paste work into a chatbot.",
    heading: "A private AI agent that lives on the device and works across your systems",
    lede: "An enterprise AI assistant is only useful if it can see the work and only acceptable if you control what it sees. Alpha's agent runs on the phone, connects to the systems you choose and asks before it sends anything.",
    subject: "Alpha private AI agent",
    sections: [
      {
        heading: "One question, one clear plan",
        body: [
          "Connect dispatch, files and team chat, and a technician can ask for the next stop and get the work order, the entry instructions and the route in one answer.",
          "The agent is part of the phone's operating system, so it works across mail, calendar, maps, files and messages instead of inside one app.",
        ],
      },
      {
        heading: "Where the data goes",
        body: [
          [
            "On the device: the agent runs on the phone, where it keeps its memory and local database. App permissions limit what it can access.",
            "In the cloud: model requests, speech and connected services can send relevant content to cloud providers. The exact flows depend on what you connect.",
            "For your deployment: your security team defines permitted services, approval rules and data handling, and an on-device model can write text answers.",
          ],
        ],
      },
      {
        heading: "It asks first",
        body: [
          "Texts and emails always wait for the owner. A further setting adds a review before web, camera, photo and file actions and before anything destructive. The agent never places emergency calls.",
          "For a team, that means a person reviews the message to dispatch before it leaves the phone.",
        ],
      },
      pilot,
    ],
    questions: [
      { question: "Is the AI fully on-device?", answer: "The agent, its memory and its database run on the phone. Text answers can come from an on-device model or a cloud model, and online features such as mail and maps still send data. Your deployment sets which is used." },
      { question: "Which systems can the agent connect to?", answer: "Integrations are built per customer. Typical ones are dispatch and work-order systems, file storage and team chat." },
      { question: "Can we limit what the agent sees?", answer: "Yes. Access is chosen app by app, and approval rules decide when it must ask." },
    ],
  },
  {
    slug: "enterprise-integrations",
    label: "Custom integrations",
    title: "Custom Enterprise Mobile Integrations | Alpha",
    description: "Custom integrations that connect a company phone and its AI agent to dispatch, files, chat and line-of-business systems, with approvals built in.",
    heading: "Custom integrations that put your systems behind one question",
    lede: "Enterprise mobility projects stall at the point where the phone must talk to the systems the business already runs. Alpha builds those connections into the device and its agent, one workflow at a time.",
    subject: "Alpha custom integrations",
    sections: [
      {
        heading: "From five apps to one answer",
        body: [
          "A worker's morning is spread across a dispatch tool, a shared drive, a chat channel and a map. An integrated device reads all four and answers the question that matters: what is next, and what do I need for it.",
          [
            "Dispatch and work-order systems",
            "File storage and document libraries",
            "Team chat and messaging",
            "Mail, calendar and maps",
            "Your line-of-business systems, scoped per project",
          ],
        ],
      },
      {
        heading: "Writes wait for a person",
        body: [
          "Reading is where an agent saves time; writing is where it creates risk. Messages and emails always wait for the owner's approval, and your team decides which other actions need a review.",
        ],
      },
      {
        heading: "Data handling by design",
        body: [
          "Each integration is specified with your security team: what it reads, what it stores on the device, and what, if anything, it sends to a cloud provider. The agent's memory and database stay on the phone.",
        ],
      },
      pilot,
    ],
    questions: [
      { question: "Do you integrate with our existing device management?", answer: "How devices are enrolled and updated is designed with your IT team for each deployment. Alpha is the device and OS, not a management console." },
      { question: "Is there a catalogue of connectors?", answer: "Mail, calendar, maps and team chat exist today. Line-of-business integrations are built for each customer, starting with the one the pilot needs." },
      { question: "Who owns the integration code?", answer: "Ownership of customer-specific work is agreed in the contract. The Alpha platform itself is open source under the MIT licence." },
    ],
  },
  {
    slug: "rugged-field-devices",
    label: "Field service handhelds",
    title: "Rugged Field Service Devices with an AI Agent | Alpha",
    description: "Rugged handhelds for field service: a reinforced Android device with dedicated keys, a role-based home screen and an AI agent that plans the next job.",
    heading: "Rugged field service devices that start the shift one step ahead",
    lede: "A field technician needs the next job, the way in and the parts list, not a grid of apps. Alpha builds a reinforced handheld, its operating system and an AI agent around that shift.",
    subject: "Alpha field handheld",
    sections: [
      {
        heading: "Built around the first job of the day",
        body: [
          "The home screen shows the first job at a glance, and the agent gives a morning brief. Ask for the next stop and get the work order, the entry instructions and the route in one answer.",
        ],
      },
      {
        heading: "Hardware made to fit the work",
        body: [
          "A dedicated key on a reinforced handheld can open the next work order, even with gloves on. Screen size, battery, keys and mounts follow from where and how the work is done.",
          "The handheld is a hardware concept we tailor per customer. Any drop, ingress or hazardous-area rating your sites require is specified at the start and tested as part of the hardware programme, not assumed.",
        ],
      },
      {
        heading: "Connected to dispatch, with a person in control",
        body: [
          "The device connects to your dispatch system, files and team chat. The technician reviews the message to dispatch before it leaves the phone.",
        ],
      },
      pilot,
    ],
    questions: [
      { question: "Is the handheld rated to MIL-STD-810H or IP68?", answer: "The handheld is designed per customer and carries no rating until it is tested. Tell us the ratings your sites need and they become requirements of the hardware programme." },
      { question: "Does it work with our field service software?", answer: "Integration with your dispatch or field service system is built as part of the project, starting with the workflow the pilot covers." },
      { question: "Can it work without a signal?", answer: "What must work offline is decided during design. The agent runs on the device, and an on-device model can write text answers; online systems need a connection." },
    ],
  },
  {
    slug: "dedicated-android-devices",
    label: "Dedicated devices",
    title: "Dedicated Android Devices Beyond Kiosk Mode | Alpha",
    description: "Dedicated Android devices built for one job: a custom launcher and OS instead of kiosk mode on a consumer phone, with an AI agent for the task.",
    heading: "Dedicated Android devices, when kiosk mode is not enough",
    lede: "Kiosk mode locks a consumer device to an app. A dedicated device built for the job goes further: the home screen is the work, the system has nothing extra in it, and an agent helps with the task.",
    subject: "Alpha dedicated devices",
    sections: [
      {
        heading: "Locking down versus building for",
        body: [
          "Kiosk software hides what a general-purpose phone can do. That is enough for a check-in tablet. It is not enough when the device is a worker's main tool for eight hours and has to show the right thing at the right moment.",
          "Alpha replaces the launcher and tailors the OS, so there is no consumer phone underneath to escape to.",
        ],
      },
      {
        heading: "A home screen per role",
        body: [
          "A site lead, a courier, a store associate, a producer, a stock picker and an IT admin each get a launcher built for their day: the next stop, the pick list, the floor plan, the rollout.",
        ],
      },
      {
        heading: "Shared and single-purpose devices",
        body: [
          "Devices that pass between shifts, sit on a counter or ride in a vehicle are designed for that use: what is kept between users, what is cleared, and what the agent may remember are decisions made in the design.",
        ],
      },
      pilot,
    ],
    questions: [
      { question: "How is this different from Android kiosk mode?", answer: "Kiosk mode pins a stock device to one or a few apps. A dedicated Alpha device has its own launcher and OS image, built around a role." },
      { question: "Do we need a custom OS, or is a custom launcher enough?", answer: "A launcher changes what the worker sees; an OS changes what the device can do. Many pilots start with the launcher on existing phones and move to the full image when control of the system is needed." },
      { question: "Can one device serve several roles?", answer: "Yes. The launcher is designed per role, and the same hardware can carry different roles." },
    ],
  },
  {
    slug: "frontline-worker-devices",
    label: "Frontline teams",
    title: "Frontline Worker Devices for Retail and Logistics | Alpha",
    description: "Frontline worker devices for retail, warehouse and delivery teams: role-based home screens, system integrations and an AI agent on each device.",
    heading: "Frontline worker devices that show each person the next thing to do",
    lede: "Store associates, pickers and couriers work from stock systems, pick lists and routes that change by the minute. Alpha builds the device around that change, so the update arrives where the worker is already looking.",
    subject: "Alpha frontline devices",
    sections: [
      {
        heading: "The moment the plan changes",
        body: [
          [
            "A delivery window moves up: the new stop moves to the courier's home screen, with the gate code just below the map.",
            "The last item is on hold: the associate scans the tag, sees nearby stock and sends a pickup request to the other store.",
            "A rush order comes in: the picker's list puts the next bin first and brings the scanner within reach.",
          ],
          "These are staged examples of what a role-based device does. Yours start from your systems and your floor.",
        ],
      },
      {
        heading: "Phones, handhelds and tablets working together",
        body: [
          "A phone in the hand, a tablet at the counter and a server in the back office can share one view of the work. The device family is designed as a set.",
        ],
      },
      {
        heading: "For the IT team",
        body: [
          "Rollouts, updates and device logs are part of the design. Where logs are kept and what goes to the cloud is decided with your IT and security teams.",
        ],
      },
      pilot,
    ],
    questions: [
      { question: "Does it replace our handheld scanners?", answer: "It can, where a custom handheld with scanning is part of the hardware design, or it can work beside the scanners you already use." },
      { question: "Will it connect to our stock and order systems?", answer: "Integrations are built per customer, starting with the system behind the workflow the pilot covers." },
      { question: "How many devices do we need to start?", answer: "A pilot is sized to answer its questions, often one site or one team." },
    ],
  },
  {
    slug: "healthcare-mobile-devices",
    label: "Healthcare",
    title: "Healthcare Mobile Devices with a Private Agent | Alpha",
    description: "Healthcare mobile devices designed with your compliance team: a tailored Android OS, defined data flows and an on-device AI agent that asks before it sends.",
    heading: "Healthcare mobile devices, designed with your compliance team",
    lede: "A phone used in care carries the most sensitive data an organisation holds. Alpha builds the device, the operating system and the agent around rules your privacy and security officers write.",
    subject: "Alpha for healthcare",
    sections: [
      {
        heading: "Start from the data, not the device",
        body: [
          "No phone is compliant on its own. Compliance comes from how a device is configured, what it connects to, who can use it and what agreements cover the services behind it.",
          "On a device built for you, those are design inputs: which apps exist, what the agent may read, what is stored locally, and which services may receive anything.",
        ],
      },
      {
        heading: "An agent that asks before it sends",
        body: [
          "The agent runs on the phone and keeps its memory and database there. Messages and emails always wait for the person holding the device.",
          "Model requests, speech and connected services can send content to cloud providers. For a healthcare deployment, the permitted services, the agreements they require and the use of an on-device model are settled with your compliance team before any patient data is involved.",
        ],
      },
      {
        heading: "What Alpha does not claim",
        body: [
          "Alpha is not certified for healthcare use and does not offer a business associate agreement as a standard product today. If your project needs one, raise it first: it shapes which services the deployment can use.",
        ],
      },
      pilot,
    ],
    questions: [
      { question: "Is Alpha a HIPAA compliant phone?", answer: "No device is HIPAA compliant by itself. Alpha builds the device and OS to the safeguards your compliance team specifies; the organisation's policies and agreements complete the picture." },
      { question: "Will you sign a business associate agreement?", answer: "Not as a standard product today. It is discussed per project, because it determines which services a deployment may use." },
      { question: "Can clinical staff share devices?", answer: "Shared use is a design input: what is kept between users and what is cleared is decided up front." },
    ],
  },
  {
    slug: "open-source-android-phone",
    label: "Open-source Android",
    title: "Open-Source Android Phone for Organisations | Alpha",
    description: "An open-source Android phone for organisations: MIT-licensed Alpha OS, an on-device AI agent, and a build you can audit, fork and keep.",
    heading: "An open-source Android phone your organisation can audit and keep",
    lede: "Alpha is an open-source, MIT-licensed Android system with an AI agent that lives on the phone. Organisations use the public project as the base for a device of their own.",
    subject: "Alpha open source",
    sections: [
      {
        heading: "Why open source matters to a buyer",
        body: [
          [
            "Audit: your team can read what runs on the device",
            "Control: you can change it, or have it changed, without waiting on a vendor",
            "Continuity: the code stays available whatever happens to the supplier",
          ],
        ],
      },
      {
        heading: "What is public today",
        body: [
          "The source is on GitHub. The Alpha launcher is a free, signed app for 64-bit phones with Android 10 and up, and Alpha OS is a full Android image for a Google Pixel reference device.",
          "The agent, its memory and its database run on the phone. With an account, cloud models answer unless on-device is chosen, and online features send data to the services they use.",
        ],
      },
      {
        heading: "From the public project to your device",
        body: [
          "Enterprise Edition takes the same base and tailors it: your roles, your integrations, your rules for what the agent may see, and hardware that fits the work.",
        ],
      },
      pilot,
    ],
    questions: [
      { question: "Is Alpha a de-Googled phone?", answer: "Alpha OS is built from the Android Open Source Project. Which Google services a deployment includes, if any, is a project decision; signed-in features such as Gmail, Calendar and Maps use Google's services." },
      { question: "What licence is Alpha under?", answer: "The MIT licence." },
      { question: "Can we try it before talking to anyone?", answer: "Yes. The launcher and the Pixel image are published with the source on GitHub." },
    ],
  },
  {
    slug: "device-experience-design",
    label: "Experience design",
    title: "Bespoke Device Experience and Product Design | Alpha",
    description: "Bespoke experience and product design for purpose-built devices: role-based home screens, agent conversations and hardware designed for one use case.",
    heading: "Bespoke experience design for devices that have one job to do well",
    lede: "A general-purpose phone asks every worker to assemble their own tool out of apps. Alpha designs the experience for the use case: what the screen shows first, what the agent offers, and what the hardware puts under the thumb.",
    subject: "Alpha experience design",
    sections: [
      {
        heading: "Design starts with a day, not a feature list",
        body: [
          "We begin with one role and one shift: what the person needs to know at the start, what interrupts them, what they do with gloves on or one hand full. The home screen, the shortcuts and the agent's brief come from that.",
        ],
      },
      {
        heading: "Software, agent and hardware as one product",
        body: [
          [
            "Launcher: a home screen laid out for the role, with the live job, the map or the list in front",
            "Agent: answers that gather the work order, the instructions and the route into one reply",
            "Hardware: a key, a screen size or a mount chosen because the task calls for it",
          ],
        ],
      },
      {
        heading: "What you receive",
        body: [
          "A designed and working device experience, proven in a pilot with the people who will use it, on a system you can inspect and maintain.",
        ],
      },
      pilot,
    ],
    questions: [
      { question: "Do you design for our brand?", answer: "Yes. The device experience is designed for your organisation and can carry its identity." },
      { question: "Is this a design service or a product?", answer: "Both. The design is delivered as working software on Alpha OS and, where the project calls for it, as hardware." },
      { question: "Who do you design with?", answer: "With the people who do the task and the people who secure it. Both are in the first working session." },
    ],
  },
];
