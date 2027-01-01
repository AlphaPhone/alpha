import type { Article } from "../model.ts";

export const article: Article = {
  slug: "building-a-custom-android-device",
  title: "Custom Android device: how one gets made, concept to pilot",
  description:
    "How a custom Android device is built: OEM, ODM and JDM models, chipset support, FCC and PTCRB or GCF approval, optional Google certification, and the pilot.",
  heading: "How a custom Android device gets made, from concept to pilot",
  lede: "A custom Android device is rarely designed from a blank sheet. Most are built with a design manufacturer on a chipset vendor's platform, then taken through radio authorization, cellular certification and, if Google's apps are wanted, Android compatibility testing.",
  published: "2026-12-30",
  solution: "custom-android-devices",
  sections: [
    {
      heading: "What building a custom Android device involves",
      body: [
        "An organisation that wants a custom Android device, whether a phone, a reinforced handheld or a custom Android tablet, is buying four things at once: an industrial design, an electronics design, a software build and a set of approvals that let the product be sold and connected to a network. Each has its own supplier, schedule and risk.",
        "The work is rarely done by one company. A record 44% of global smartphone shipments in 2024 were outsourced to original design manufacturers, according to Counterpoint Research, which names Longcheer, Huaqin and Wingtech as the leaders that year and notes that the top ten are dominated by China-based companies [2]. A buyer looking for an Android device manufacturer is therefore usually choosing how much of the design to own, not whether to use a partner.",
      ],
    },
    {
      heading: "OEM, ODM and JDM: who owns the design",
      body: [
        "The three common engagement models differ in who designs the product and who owns the result. The terms are used loosely in the trade, so a contract should spell out the split. One widely used set of definitions is this [1]:",
        [
          "OEM: the brand supplies the design and the manufacturer builds to it. The brand owns the design and its intellectual property. Control and differentiation are highest; so are upfront cost and time to market [1].",
          "ODM: the manufacturer designs and builds the product from general requirements, and the buyer applies its brand. The manufacturer usually keeps the design and its IP, and the same base product may be sold to others. Development and tooling costs are lower and the schedule is shorter [1].",
          "JDM: the buyer and the manufacturer share the design work. Ownership is shared or negotiated, which makes early agreement on IP and licensing essential [1].",
        ],
        "An ODM smartphone or tablet is the usual starting point for a first programme because it turns an existing, proven design into a branded product with modest changes. A joint design suits a device that needs something an existing design lacks, such as a different battery, a scanner, extra buttons or a sealed housing, without paying for a ground-up design.",
      ],
    },
    {
      heading: "Reference designs and chipset support",
      body: [
        "The chipset decides more than performance. Android reaches hardware through a hardware abstraction layer, a standard interface that hardware vendors implement so the rest of the system need not know the drivers beneath it, and the kernel is split where possible into hardware-agnostic and vendor-specific modules [3]. In practice the vendor-specific part arrives from the chipset maker as a board support package, and a design manufacturer builds its reference designs on top of it.",
        "Two consequences follow. First, the Android version and the security patches a device can receive depend on what the chipset vendor continues to support, so the choice of platform is also a choice of software lifetime. Second, minimum order quantities and one-off tooling charges are set by the manufacturer and negotiated per programme. They are generally lower when an existing design is reused than when new tooling is cut [1]. Ask for both in writing before comparing quotes, together with the terms for a small pilot batch.",
      ],
    },
    {
      heading: "US approvals: FCC, PTCRB or GCF, and the carrier",
      body: [
        "In the United States, no radio frequency device may be marketed until it has a valid FCC equipment authorization. Marketing in this sense includes selling, leasing, advertising and importing, with narrow exceptions such as trade show display under a required notice [4]. For a device with cellular, Wi-Fi and Bluetooth transmitters the relevant procedure is certification: an authorization granted by the FCC, or issued under its authority by a Telecommunication Certification Body, on the basis of the applicant's representations and test data [5].",
        "Cellular devices also face industry certification. PTCRB certification confirms that a wireless device meets industry standards for performance, interoperability and reliability across operator networks, against requirements set out in its NAPRD03 document, and the programme tells manufacturers to check whether their target operators need additional operator-specific testing [6]. The Global Certification Forum, active since 1999 with more than 300 members drawn from operators, device makers and the test industry, runs the equivalent certification programmes for mobile, IoT and mission-critical devices [7].",
        "Carrier acceptance is the last gate. Verizon, for example, runs an Open Development programme that offers certification for devices, modules and chipsets, and describes PTCRB or GCF certification as a faster route to market [8]. Using a pre-certified cellular module or a design that has already passed these steps removes much of the uncertainty, which is another reason programmes start from an existing platform.",
      ],
    },
    {
      heading: "Optional Google certification: CDD, CTS and GMS",
      body: [
        "Anyone can take the Android Open Source Project source and build a device from it. Compatibility is a separate, optional step: implement Android from AOSP, meet the Compatibility Definition Document, and pass the Compatibility Test Suite. Only a compatible device can go on to seek a licence for Google Mobile Services and use of the Android trademark [9].",
        "Google Mobile Services is the collection of Google apps and APIs, including Google Play, Search and Chrome. It sits outside AOSP and requires a licence from Google [10]. A single-purpose enterprise device that runs the organisation's own apps may not need it. A device whose users expect the Play Store does. The decision should be made at the concept stage, because it constrains how far the system software can be changed.",
      ],
    },
    {
      heading: "A realistic sequence from concept to pilot",
      body: [
        "Programmes differ, but the order of decisions is consistent:",
        [
          "Define the job: who uses the device, where, for which tasks, and what it must connect to.",
          "Choose the engagement model and partner, and settle design ownership, order quantities and tooling in the contract.",
          "Select the chipset platform and reference design, with the vendor's software support period in view.",
          "Decide between an AOSP-only build and Google certification.",
          "Build engineering samples and bring up the software on them.",
          "Run FCC testing and certification, then PTCRB or GCF and any operator testing, on production-representative units.",
          "Produce a pilot batch and put it in the hands of real users before committing to volume.",
        ],
        "The steps overlap, and a failed radio test or a late change to the housing can send a programme back by one or more stages. Leaving room for that is more realistic than a plan in which every step passes first time.",
      ],
    },
    {
      heading: "Where Alpha fits",
      body: [
        "Alpha Enterprise Edition builds secure AI phones to order: custom hardware concepts for a phone, reinforced handheld or tablet, a tailored Android-based OS with a home screen built around each role, an agent that runs on the device, and integrations with the customer's systems. Alpha is open source and holds no certification of its own; the manufacturing partner, the approvals a device needs and whether Google certification is sought are settled for each project. The place to start is one daily task: bring it to the team and scope a pilot around it.",
      ],
    },
  ],
  sources: [
    {
      title: "OEM vs. ODM vs. JDM: Key Manufacturing Models Explained for Scalable Product Development",
      publisher: "Fictiv",
      url: "https://www.fictiv.com/articles/jdm-odm-oem-manufacturing-models",
    },
    {
      title: "Outsourcing to ODM Partners Contributed Record 44% to Global Smartphone Shipments in 2024",
      publisher: "Counterpoint Research",
      url: "https://counterpointresearch.com/en/insights/post-insight-research-notes-blogs-outsourced-portion-of-total-smartphone-shipments-reached-44-in-2024",
    },
    {
      title: "Architecture overview",
      publisher: "Android Open Source Project",
      url: "https://source.android.com/docs/core/architecture",
    },
    {
      title: "47 CFR § 2.803 - Marketing of radio frequency devices prior to equipment authorization",
      publisher: "Legal Information Institute, Cornell Law School",
      url: "https://www.law.cornell.edu/cfr/text/47/2.803",
    },
    {
      title: "47 CFR § 2.907 - Certification",
      publisher: "Legal Information Institute, Cornell Law School",
      url: "https://www.law.cornell.edu/cfr/text/47/2.907",
    },
    {
      title: "Get Certified",
      publisher: "PTCRB",
      url: "https://www.ptcrb.com/certification-program/",
    },
    {
      title: "GCF Homepage",
      publisher: "Global Certification Forum",
      url: "https://www.globalcertificationforum.org/",
    },
    {
      title: "Verizon Open Development",
      publisher: "Verizon",
      url: "https://opendevelopment.verizonwireless.com/",
    },
    {
      title: "Android Compatibility program overview",
      publisher: "Android Open Source Project",
      url: "https://source.android.com/docs/compatibility/overview",
    },
    {
      title: "Google Mobile Services",
      publisher: "Android",
      url: "https://www.android.com/gms/",
    },
  ],
};
