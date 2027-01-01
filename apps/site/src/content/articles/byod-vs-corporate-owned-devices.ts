import type { Article } from "../model.ts";

export const article: Article = {
  slug: "byod-vs-corporate-owned-devices",
  title: "BYOD vs Corporate Owned Devices: How to Choose",
  description:
    "BYOD vs corporate owned devices compared: NIST SP 800-124 Rev. 2 deployment models, Android Enterprise work profile vs fully managed, and the real tradeoffs.",
  heading: "BYOD vs corporate-owned devices: deployment models, tradeoffs and when to issue a purpose-built device",
  lede: "BYOD costs less in hardware and more in control. Corporate-owned devices reverse that. The right model follows from the data the device will touch and how much of the phone the organisation needs to manage.",
  published: "2026-12-30",
  solution: "enterprise-integrations",
  sections: [
    {
      heading: "The three deployment models NIST describes",
      body: [
        "The BYOD vs corporate owned devices question is usually framed as two options. NIST frames it as a spectrum. SP 800-124 Rev. 2, its current guideline for managing mobile devices in the enterprise, was published in May 2023 and describes three commonly used models, running from devices issued and fully managed by the organisation to devices owned by individuals with little or no enterprise management [1][2].",
        [
          "Strict enterprise usage. The organisation issues and owns the device, and it is for work only. In US federal use this is often called government-furnished equipment. Staff typically carry a separate personal phone [2].",
          "Corporate-owned, personally enabled (COPE). The organisation owns or leases the device and enforces restrictions, but allows some personal use. The device and the information on it still belong to the enterprise [2].",
          "BYOD and CYOD. Employees use a personally owned device to reach enterprise data and services. In the choose-your-own-device variant, the employee buys from a list the enterprise approves [2].",
        ],
        "NIST's own name for the first model is strict enterprise usage; its example is a device provisioned as fully managed or supervised [2]. That is the model most people mean by fully managed.",
      ],
    },
    {
      heading: "How Android Enterprise maps to the models",
      body: [
        "Android Enterprise, the management framework built into Android, offers four arrangements that line up closely with NIST's spectrum [3][5].",
        [
          "Work profile on a personally owned device. IT manages the apps, data and settings inside the work profile and has no visibility of or access to the personal profile [3]. This is the BYOD case.",
          "Work profile on a company-owned device. IT manages the work profile and can also apply device-wide policies and some restrictions on the personal side, while personal apps, data and usage stay invisible to the organisation [3][4]. This is the COPE case.",
          "Fully managed device. A company-owned, work-only device on which the full range of management policies is available, including device-level policies a work profile cannot use [3].",
          "Dedicated device. A fully managed device that serves one purpose, locked to a single app or an allowlisted set of apps. Typical uses are inventory, field service, logistics, kiosks and check-in [3][6].",
        ],
        "Commercial enterprise mobility solutions, usually sold as enterprise mobility management (EMM), implement these arrangements. Google publishes a feature list that marks each management feature as standard or advanced for each of the four [5].",
      ],
    },
    {
      heading: "Security tradeoffs",
      body: [
        "The main security difference is the baseline. With BYOD and CYOD, NIST notes, the enterprise has little or no knowledge of where the device came from or whether it has been modified. It may be rooted, carry untrusted apps or already be infected [2].",
        "With corporate owned devices, the organisation can weigh the supply chain before purchase and plan hardening before the devices arrive. It can then apply restrictive settings at deployment, such as limiting Wi-Fi and Bluetooth or forcing traffic through a VPN, and can allow only vetted apps from a managed store [2]. In that model, NIST says, the tradeoff between security and usability is entirely at the organisation's discretion [2].",
        "BYOD is not unmanaged. NIST describes using management tools to apply data loss prevention inside enterprise apps, for example disabling copy and paste, alongside mobile threat defence on the device [2]. But a specific concern remains: sensitive information leaking through the device to third-party backends that other apps on it talk to [2].",
        "Wiping differs too. A full-device wipe is typical for an enterprise-owned device; on a personal device, the usual action is an enterprise wipe that removes only what the organisation pushed to it [2].",
      ],
    },
    {
      heading: "Privacy tradeoffs",
      body: [
        "Privacy runs the other way. NIST's BYOD practice guide, SP 1800-22, observes that BYOD gives an employer a degree of access to a personal device, allowing observation and control that would not otherwise exist, and that tools designed for corporate-owned devices fit BYOD poorly [7].",
        "The work profile is the platform's answer. It separates work apps and data from personal ones, and the organisation manages only the work side [3][8]. On a personally owned device the admin has full control of data, apps and security policies within the profile and nothing beyond it [4].",
        "Monitoring should follow the model. NIST notes that a policy suited to enterprise-owned devices in a highly sensitive environment, such as location tracking and geofencing of certain apps, would be unacceptable and probably infeasible on individually owned devices [2]. Whatever the model, users should be told what the policy is; for BYOD, NIST recommends they acknowledge it [2].",
      ],
    },
    {
      heading: "Cost and operations",
      body: [
        "BYOD avoids buying handsets, which is its obvious appeal. The less visible costs sit in operations: a mixed fleet of models and OS versions, devices that cannot run the required management agent, and exceptions. NIST warns that declining individual BYOD devices case by case looks like inconsistent management, which is the argument for publishing an approved list instead [2].",
        "For issued devices, NIST's advice on cost is plain: deploy only to users who need a device for the mission, and choose models with only the necessary capabilities, provided they are current enough to keep receiving OS updates and patches [2]. EMM capability requirements should be defined before the EMM is acquired, and must cover the devices selected [2].",
        "This article does not quote cost figures, because credible ones depend on fleet size, support model and contract terms.",
      ],
    },
    {
      heading: "When a purpose-built corporate device is simpler",
      body: [
        "Some roles do not fit the knowledge-worker pattern at all. A dispatcher, a ward nurse on shift, a field inspector or a warehouse picker uses a device for one job, often shared, often without a personal account on it. For these, a work profile on a personal phone solves a problem the role does not have.",
        "A purpose-built corporate device is the simpler answer when several of these hold:",
        [
          "The device handles data that policy does not allow on personal hardware.",
          "The organisation needs device-level controls that only full management provides [3].",
          "The device is shared between shifts or left unattended, the case dedicated devices are designed for [6].",
          "The work centres on a small set of apps or one workflow, so a general-purpose home screen is overhead.",
          "The supply chain and the software baseline need to be known before issue [2].",
        ],
        "For everyone else, a work profile, on a personal or a company-owned phone, is usually enough, and it is the least intrusive option for the employee.",
      ],
    },
    {
      heading: "Where Alpha fits",
      body: [
        "Alpha builds corporate-owned AI phones to order: a tailored, open-source Android-based system with a home screen built around one role, an agent that runs on the device, and custom integrations with the customer's own systems. Alpha is not a BYOD tool and does not sell an MDM or EMM product, and it claims no Android Enterprise or other certification. If one daily task in your organisation would be better served by a device built for it, bring that task to the team and start with a pilot.",
      ],
    },
  ],
  sources: [
    {
      title: "NIST SP 800-124 Rev. 2, Guidelines for Managing the Security of Mobile Devices in the Enterprise (publication page)",
      publisher: "NIST Computer Security Resource Center",
      url: "https://csrc.nist.gov/pubs/sp/800/124/r2/final",
    },
    {
      title: "NIST SP 800-124 Rev. 2, Guidelines for Managing the Security of Mobile Devices in the Enterprise",
      publisher: "NIST",
      url: "https://nvlpubs.nist.gov/nistpubs/SpecialPublications/NIST.SP.800-124r2.pdf",
    },
    {
      title: "Android Enterprise overview",
      publisher: "Google for Developers",
      url: "https://developers.google.com/android/work/overview",
    },
    {
      title: "Work Profile and its features",
      publisher: "Google, Android Enterprise Help",
      url: "https://support.google.com/work/android/answer/9563584",
    },
    {
      title: "Android Enterprise feature list",
      publisher: "Google for Developers",
      url: "https://developers.google.com/android/work/requirements",
    },
    {
      title: "Dedicated devices overview",
      publisher: "Android Developers",
      url: "https://developer.android.com/work/dpc/dedicated-devices",
    },
    {
      title: "NIST SP 1800-22, Mobile Device Security: Bring Your Own Device (BYOD)",
      publisher: "NIST Computer Security Resource Center",
      url: "https://csrc.nist.gov/pubs/sp/1800/22/final",
    },
    {
      title: "What is an Android Work Profile?",
      publisher: "Google, Android Enterprise Help",
      url: "https://support.google.com/work/android/answer/6191949",
    },
  ],
};
