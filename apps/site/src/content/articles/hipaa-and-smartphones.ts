import type { Article } from "../model.ts";

export const article: Article = {
  slug: "hipaa-and-smartphones",
  title: "HIPAA Compliant Phone: What the Security Rule Requires",
  description:
    "What a HIPAA compliant phone can and cannot mean: the Security Rule safeguards that apply to healthcare smartphones, texting PHI, shared devices, BYOD and BAAs.",
  heading: "HIPAA and smartphones: what \"HIPAA compliant phone\" can and cannot mean",
  lede: "No phone is HIPAA compliant by itself. The HIPAA Security Rule places duties on covered entities and business associates, and a healthcare smartphone is compliant only as part of how one of them assesses risk, configures, manages and uses it.",
  published: "2026-12-30",
  solution: "healthcare-mobile-devices",
  sections: [
    {
      heading: "What \"HIPAA compliant phone\" can mean",
      body: [
        "Buyers search for a HIPAA compliant phone as if compliance were a property of hardware. The Security Rule does not work that way. Its general rule requires covered entities and business associates to protect the confidentiality, integrity and availability of the electronic protected health information (ePHI) they create, receive, maintain or transmit [1]. The obligation sits with the organisation.",
        "The rule is also deliberately flexible. An entity may use any security measures that reasonably and appropriately implement the standards, taking account of its size and capabilities, its technical infrastructure, the cost of measures and the probability and criticality of the risks [1]. Two hospitals can therefore reach different, defensible answers about the same handset.",
        "So the phrase has one honest meaning: a device and software stack that makes it practical for a regulated organisation to meet its safeguards, used under that organisation's policies. A label on a box does not establish it. NIST makes a parallel point about its own guidance, stating that following the publication does not ensure or guarantee compliance with the Security Rule [5].",
      ],
    },
    {
      heading: "Security Rule safeguards that apply to mobile devices",
      body: [
        "The rule sorts its requirements into administrative, physical and technical safeguards. Implementation specifications are either required or addressable. Addressable does not mean optional: the entity must assess whether the measure is reasonable and appropriate, implement it if so, and otherwise document why and adopt an equivalent alternative where reasonable [1].",
        "Administrative safeguards, 45 CFR 164.308, start with a required risk analysis and risk management, and include workforce security, security awareness and training, incident response and reporting, and contingency planning [2]. NIST SP 800-66 Revision 2, published in February 2024, says the scope of the risk assessment should include portable computing devices such as laptops and mobile devices, and notes that mobile devices and their apps may pose a greater risk to ePHI through theft or loss [5].",
        "Physical safeguards, 45 CFR 164.310, cover workstation use and workstation security, and device and media controls. Disposal and media re-use procedures are required; accountability records of hardware movements and a backup before equipment is moved are addressable [3]. NIST's guide treats tablets and smartphones as devices to consider under the workstation standards, and suggests device encryption, strong access controls such as multi-factor authentication, screen lock and mobile device management where a device cannot be physically secured [5].",
        "Technical safeguards, 45 CFR 164.312, are the ones a phone's configuration answers most directly [4]:",
        [
          "Unique user identification (required) and an emergency access procedure (required)",
          "Automatic logoff (addressable)",
          "Encryption and decryption of ePHI at rest (addressable)",
          "Audit controls that record activity in systems containing ePHI",
          "Integrity controls and person or entity authentication",
          "Transmission security, with encryption in transit (addressable)",
        ],
        "An organisation that decides not to encrypt ePHI on a phone that leaves the building therefore needs a documented reason and an equivalent alternative measure [1].",
      ],
    },
    {
      heading: "Texting PHI and clinical messaging",
      body: [
        "Ordinary SMS gives an organisation no unique sign-in, audit record or control over where messages are kept, so it is hard to reconcile with the technical safeguards [4].",
        "For hospitals and critical access hospitals, the Centers for Medicare and Medicaid Services set out its position in memorandum QSO-24-05, posted on 8 February 2024. Texting patient information and patient orders among members of the care team is permissible if done through a HIPAA compliant secure texting platform and in line with the Conditions of Participation. Computerised provider order entry remains the preferred way to enter orders [7].",
        "The memo does not approve any product. A platform is compliant only as the hospital deploys it, with the access control, audit and transmission safeguards above in place [4].",
      ],
    },
    {
      heading: "Shared clinical devices versus BYOD",
      body: [
        "For mobile healthcare devices there are two broad models: devices the organisation owns, often shared across shifts, and personal phones (BYOD).",
        "Shared clinical devices make the physical and device controls simpler: the organisation holds the inventory, sets the configuration, and can wipe and reissue. Their difficulty is identity. A phone handed from one nurse to the next still has to give each person a unique identity and log each session off, or the unique user identification and audit requirements are not met [4].",
        "BYOD moves the difficulty to ownership. NIST's guide asks directly whether some devices are personally owned or owned by another party, whether that ownership precludes any physical security controls, and whether policies address personal use [5]. Disposal and re-use obligations still apply to ePHI on a phone the organisation cannot collect [3].",
        "NIST SP 800-124 Revision 2, the general federal guideline for managing mobile devices, covers both organisation-provided and personally owned devices across deployment, use and disposal, and is a useful companion for either model [6].",
      ],
    },
    {
      heading: "Business associate agreements",
      body: [
        "A business associate is a person or organisation that creates, receives, maintains or transmits PHI on behalf of a covered entity for a regulated function, and a subcontractor that does so for a business associate is treated as one too [8]. Whether a supplier is a business associate turns on whether it handles PHI on the entity's behalf, not on what kind of product it sells.",
        "The Security Rule requires a written contract or other arrangement with each business associate [2]. The contract must, among other things, limit permitted uses and disclosures, require appropriate safeguards and compliance with the security provisions for ePHI, require reporting of unauthorised uses and breaches, bind subcontractors to the same terms, and provide for return or destruction of the information at termination [9].",
        "For a mobile deployment, the question to ask of each messaging service, cloud host, device management provider and AI service is simple: does ePHI reach it? If so, an agreement is needed before the data does.",
      ],
    },
    {
      heading: "Proposed changes to the Security Rule",
      body: [
        "The HHS Office for Civil Rights published a proposed rule to strengthen the Security Rule in January 2025. It has not been finalised. As of mid-2026 the federal regulatory agenda projected final action for July 2027, and the outcome remained uncertain [10]. The current rule applies in the meantime, and buyers planning multi-year device programmes should watch for the final text.",
      ],
    },
    {
      heading: "Where Alpha fits",
      body: [
        "Alpha builds phones, handhelds and tablets to order with a tailored Android-based operating system and an AI agent that runs on the device, where its memory and database are kept. Alpha does not claim HIPAA certification or any other certification, and no device can make an organisation compliant. Model requests, speech and connected services can send content to cloud providers, so whether ePHI is involved and what agreements that requires must be settled with the customer's security and compliance teams for each deployment. A project starts from one clinical or operational task; bring that task to the team.",
      ],
    },
  ],
  sources: [
    {
      title: "45 CFR § 164.306 - Security standards: General rules",
      publisher: "Legal Information Institute, Cornell Law School",
      url: "https://www.law.cornell.edu/cfr/text/45/164.306",
    },
    {
      title: "45 CFR § 164.308 - Administrative safeguards",
      publisher: "Legal Information Institute, Cornell Law School",
      url: "https://www.law.cornell.edu/cfr/text/45/164.308",
    },
    {
      title: "45 CFR § 164.310 - Physical safeguards",
      publisher: "Legal Information Institute, Cornell Law School",
      url: "https://www.law.cornell.edu/cfr/text/45/164.310",
    },
    {
      title: "45 CFR § 164.312 - Technical safeguards",
      publisher: "Legal Information Institute, Cornell Law School",
      url: "https://www.law.cornell.edu/cfr/text/45/164.312",
    },
    {
      title: "NIST SP 800-66 Rev. 2, Implementing the Health Insurance Portability and Accountability Act (HIPAA) Security Rule: A Cybersecurity Resource Guide",
      publisher: "NIST",
      url: "https://nvlpubs.nist.gov/nistpubs/SpecialPublications/NIST.SP.800-66r2.pdf",
    },
    {
      title: "NIST SP 800-124 Rev. 2, Guidelines for Managing the Security of Mobile Devices in the Enterprise",
      publisher: "NIST",
      url: "https://csrc.nist.gov/pubs/sp/800/124/r2/final",
    },
    {
      title: "Texting of Patient Information and Orders for Hospitals and CAHs (QSO-24-05-Hospital/CAH)",
      publisher: "Centers for Medicare & Medicaid Services",
      url: "https://www.cms.gov/medicare/health-safety-standards/quality-safety-oversight-general-information/policy-memos-states/texting-patient-information-and-orders-hospitals-and-cahs",
    },
    {
      title: "45 CFR § 160.103 - Definitions",
      publisher: "Legal Information Institute, Cornell Law School",
      url: "https://www.law.cornell.edu/cfr/text/45/160.103",
    },
    {
      title: "45 CFR § 164.504 - Uses and disclosures: Organizational requirements",
      publisher: "Legal Information Institute, Cornell Law School",
      url: "https://www.law.cornell.edu/cfr/text/45/164.504",
    },
    {
      title: "HIPAA Security Rule Amendments Now Projected for July 2027",
      publisher: "Holland & Knight",
      url: "https://www.hklaw.com/en/insights/publications/2026/07/hipaa-security-rule-amendments-now-projected-for-july-2027",
    },
  ],
};
