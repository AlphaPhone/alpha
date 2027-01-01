import type { Article } from "../model.ts";

export const article: Article = {
  slug: "cmmc-mobile-devices-cui",
  title: "CMMC Mobile Devices: Controlling CUI on Phones",
  description:
    "Which CMMC and NIST SP 800-171 requirements cover CUI on mobile devices, what they mean for BYOD, how they are scored, and when the CMMC rule applies.",
  heading: "CMMC and mobile devices: what contractors must control when CUI reaches a phone",
  lede: "Under CMMC, a phone that handles controlled unclassified information is part of the assessed system. Contractors must authorise its connection, encrypt CUI on it with validated cryptography, and decide deliberately whether personal devices are allowed at all.",
  published: "2026-12-30",
  solution: "secure-phone-for-government",
  sections: [
    {
      heading: "Why phones are in CMMC scope",
      body: [
        "The Cybersecurity Maturity Model Certification programme applies to defence contractors and subcontractors that process, store or transmit Federal Contract Information or CUI on their own information systems [4]. The rule does not carve out phones: CUI on mobile devices is scoped like CUI anywhere else.",
        "At Level 2, an asset that processes, stores or transmits CUI is a CUI Asset and is assessed against every Level 2 requirement [5]. A phone that syncs a mailbox containing CUI meets that definition as surely as a laptop does.",
        "The levels differ in depth. Level 1 uses the 15 basic safeguarding requirements of FAR clause 52.204-21. Level 2 requirements are identical to those in NIST SP 800-171 Revision 2. Level 3 adds 24 selected requirements from NIST SP 800-172 [3].",
      ],
    },
    {
      heading: "The requirements that name mobile devices",
      body: [
        "Five requirements in SP 800-171 Revision 2 bear directly on phones and tablets [1]:",
        [
          "3.1.18: control the connection of mobile devices",
          "3.1.19: encrypt CUI on mobile devices and mobile computing platforms",
          "3.1.20: verify and control or limit connections to and use of external systems",
          "3.1.21: limit use of portable storage devices on external systems",
          "3.13.11: employ FIPS-validated cryptography when used to protect the confidentiality of CUI",
        ],
        "NIST's discussion of 3.1.18 lists what controlling the connection involves: device identification and authentication, configuration management, mandatory protective software, scanning for malicious code and for critical updates, operating system integrity checks and disabling unnecessary hardware [1]. It adds that many other requirements apply to mobile devices too, and points to SP 800-124 for guidance [1].",
        "For 3.1.19, NIST accepts either full-device encryption or container-based encryption, where a container encrypts selected data rather than the whole device [1]. Read with 3.13.11, the encryption protecting CUI must come from a FIPS-validated module, not merely use a strong algorithm [1].",
      ],
    },
    {
      heading: "Revision 2, Revision 3 and which one applies",
      body: [
        "NIST published SP 800-171 Revision 3 in May 2024, superseding Revision 2 [2]. It consolidates the mobile requirements. Requirement 03.01.18 now has three parts: establish usage restrictions, configuration requirements and connection requirements for mobile devices; authorise their connection to the system; and implement full-device or container-based encryption to protect CUI on them [2]. The old 03.01.19 is withdrawn and folded into 03.01.18 [2].",
        "Revision 3 is also firmer on outside equipment. Requirement 03.01.20 prohibits the use of external systems unless they are specifically authorised, and absorbs the portable storage requirement [2].",
        "The CMMC programme rule, however, still defines Level 2 by reference to Revision 2 [3]. The separate DFARS safeguarding clause requires the version of SP 800-171 in effect when the solicitation is issued, or as the contracting officer authorises [10]. A contractor should therefore expect assessment against Revision 2 numbering today, while designing mobile controls that also satisfy the consolidated Revision 3 text.",
      ],
    },
    {
      heading: "How the mobile requirements are scored",
      body: [
        "Level 2 scoring starts from the total number of requirements and subtracts points for each one not met. Requirement 3.1.18 is worth five points and 3.1.19 is worth three [7]. For 3.13.11, three points are lost if encryption is used but is not FIPS-validated, and five if encryption is not used [7].",
        "Those values decide what can be deferred. A plan of action and milestones is allowed only if the score is at least 80 percent of the maximum, and it may not contain any requirement worth more than one point [6]. The single exception is 3.13.11 where encryption is in place but not FIPS-validated [6]. Requirement 3.1.20 can never be placed on a plan [6].",
        "In practice, mobile device connection control and mobile encryption must be met at assessment. Anything that is deferred has to be closed out within 180 days or the conditional status expires [6].",
      ],
    },
    {
      heading: "BYOD and CUI on mobile devices",
      body: [
        "NIST classes personally owned devices as external systems: equipment over which the organisation typically has no direct supervision or authority [1]. That puts bring-your-own-device squarely under 3.1.20, the requirement that cannot be deferred.",
        "A contractor has three workable positions:",
        [
          "Keep CUI off phones entirely. An out-of-scope asset is one that cannot process, store or transmit CUI, and the contractor must be able to justify that claim [5]",
          "Permit personal phones under verified conditions, with CUI confined to an encrypted container the organisation controls [1][2]",
          "Issue organisation-owned devices, authorised and configured as CUI Assets and assessed in full [5]",
        ],
        "The scoping rule offers one narrow route for remote access. An endpoint that hosts a virtual desktop client is out of scope if it is configured so that nothing beyond keyboard, video and mouse signals reaches it [5]. A middle category, Contractor Risk Managed Assets, covers equipment that could handle CUI but is not intended to under documented policy; it must still appear in the inventory and the system security plan [5].",
      ],
    },
    {
      heading: "CMMC rule timeline",
      body: [
        "The acquisition rule that puts CMMC into contracts was published on 10 September 2025 and took effect on 10 November 2025 [8]. The programme rule phases requirements in from that date, each phase starting one year after the last [4]:",
        [
          "Phase 1, from 10 November 2025: Level 1 and Level 2 self-assessments as a condition of award",
          "Phase 2, from 10 November 2026: Level 2 certification assessments by a third-party assessment organisation",
          "Phase 3, from 10 November 2027: Level 3 assessments by the Department's own assessment centre",
          "Phase 4, from 10 November 2028: full implementation in all applicable solicitations and contracts",
        ],
        "Contracting officers may not award to an offeror without a current CMMC status at the required level posted in the Supplier Performance Risk System [8]. The contract clause requires that status to be maintained for the life of the contract, affirmed annually, and flowed down to subcontractors that handle the information [9]. Cyber incidents must still be reported within 72 hours of discovery [10].",
      ],
    },
    {
      heading: "Where Alpha fits",
      body: [
        "Alpha builds custom devices and a tailored Android-based OS with an on-device agent, and defines data flows with each customer's security team. Alpha is not a CMMC assessor and holds no FIPS validation or other certification, so a device from us would need to be brought into your assessed scope like any other. If a single field task is where CUI meets a phone in your organisation, bring us that task.",
      ],
    },
  ],
  sources: [
    {
      title: "SP 800-171 Rev. 2, Protecting Controlled Unclassified Information in Nonfederal Systems and Organizations",
      publisher: "NIST",
      url: "https://nvlpubs.nist.gov/nistpubs/SpecialPublications/NIST.SP.800-171r2.pdf",
    },
    {
      title: "SP 800-171 Rev. 3, Protecting Controlled Unclassified Information in Nonfederal Systems and Organizations",
      publisher: "NIST",
      url: "https://nvlpubs.nist.gov/nistpubs/SpecialPublications/NIST.SP.800-171r3.pdf",
    },
    {
      title: "32 CFR 170.14, CMMC Model",
      publisher: "Legal Information Institute, Cornell Law School",
      url: "https://www.law.cornell.edu/cfr/text/32/170.14",
    },
    {
      title: "32 CFR 170.3, Applicability",
      publisher: "Legal Information Institute, Cornell Law School",
      url: "https://www.law.cornell.edu/cfr/text/32/170.3",
    },
    {
      title: "32 CFR 170.19, CMMC scoping",
      publisher: "Legal Information Institute, Cornell Law School",
      url: "https://www.law.cornell.edu/cfr/text/32/170.19",
    },
    {
      title: "32 CFR 170.21, Plan of Action and Milestones requirements",
      publisher: "Legal Information Institute, Cornell Law School",
      url: "https://www.law.cornell.edu/cfr/text/32/170.21",
    },
    {
      title: "32 CFR 170.24, CMMC Scoring Methodology",
      publisher: "Legal Information Institute, Cornell Law School",
      url: "https://www.law.cornell.edu/cfr/text/32/170.24",
    },
    {
      title: "Defense Federal Acquisition Regulation Supplement: Assessing Contractor Implementation of Cybersecurity Requirements (DFARS Case 2019-D041), final rule",
      publisher: "Federal Register, Department of Defense",
      url: "https://www.govinfo.gov/content/pkg/FR-2025-09-10/html/2025-17359.htm",
    },
    {
      title: "DFARS 252.204-7021, Contractor Compliance With the Cybersecurity Maturity Model Certification Level Requirements",
      publisher: "Acquisition.gov",
      url: "https://www.acquisition.gov/dfars/252.204-7021-contractor-compliance-cybersecurity-maturity-model-certification-level-requirements.",
    },
    {
      title: "DFARS 252.204-7012, Safeguarding Covered Defense Information and Cyber Incident Reporting",
      publisher: "Acquisition.gov",
      url: "https://www.acquisition.gov/dfars/252.204-7012-safeguarding-covered-defense-information-and-cyber-incident-reporting.",
    },
  ],
};
