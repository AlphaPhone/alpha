import type { Article } from "../model.ts";

export const article: Article = {
  slug: "zero-trust-for-mobile-devices",
  title: "Zero trust mobile security: what a phone has to prove",
  description:
    "Zero trust mobile security explained: NIST SP 800-207, CISA's device pillar, Android device attestation, mobile threat defense and what a phone must prove.",
  heading: "Zero trust for mobile devices: what a phone has to be able to prove",
  lede: "Zero trust mobile security means a phone gets access because of what it can prove at the moment it asks: that its hardware and boot chain are intact, its software is patched and it is the device it claims to be. Being on the right network, or having enrolled once, is no longer enough.",
  published: "2026-12-30",
  solution: "secure-enterprise-phone",
  sections: [
    {
      heading: "What zero trust asks of a device",
      body: [
        "Zero trust mobile security starts from NIST SP 800-207, Zero Trust Architecture, published in August 2020 and still the reference definition. It sets out seven tenets. Four bear directly on phones [1]:",
        [
          "Network location alone does not imply trust; a request from inside the enterprise network must meet the same requirements as one from outside.",
          "Access is granted per session, with the least privilege needed for the task.",
          "Access is decided by dynamic policy that includes the observable state of the requesting asset, such as installed software versions and credentials.",
          "The enterprise monitors the integrity and security posture of all owned and associated assets, and no asset is inherently trusted.",
        ],
        "In the architecture's terms, a policy engine decides whether to grant, deny or revoke access, a policy administrator carries out the decision, and a policy enforcement point enables, monitors and terminates the connection between the subject and the resource [1]. The phone's part is to supply evidence the policy engine can rely on. The quality of that evidence is the subject of the rest of this article.",
      ],
    },
    {
      heading: "The CISA device pillar",
      body: [
        "CISA's Zero Trust Maturity Model, version 2.0 of April 2023, organises the work into five pillars: Identity, Devices, Networks, Applications and Workloads, and Data. Each is graded across four stages: Traditional, Initial, Advanced and Optimal. A device, in its definition, is any asset that can connect to a network, including its hardware, software and firmware, and mobile phones are named explicitly [2].",
        "The Devices pillar shows what maturity means for evidence. At the Initial stage an agency receives self-reported device characteristics. At Advanced it has verified insights at initial access and enforces compliance for most devices. At Optimal it continuously verifies those insights and enforces compliance throughout the device's lifetime, and access decisions consider real-time risk analytics from the device [2]. The model also covers supply chain risk management and device threat protection as functions of the same pillar, and warns that devices past end-of-life tend to carry more unmitigated vulnerabilities [2].",
        "The step from self-reported to verified is the important one for phones. A compromised operating system can report anything about itself. Verification needs a source of truth beneath the operating system.",
      ],
    },
    {
      heading: "Device attestation on Android",
      body: [
        "On Android that source is hardware-backed key attestation. The device's secure hardware signs a certificate describing a key and the state of the device that holds it. Google's documentation describes attestation as a cryptographically verifiable statement to off-device parties about the booted state of the device [3].",
        "The attestation record carries the fields a policy engine needs [4]:",
        [
          "The security level of the keystore: software, a trusted execution environment, or a StrongBox secure element.",
          "The root of trust: whether the bootloader is locked and the Verified Boot state, which is Verified, SelfSigned, Unverified or Failed.",
          "The operating system version and the security patch levels of the system, vendor and boot images.",
          "The challenge supplied by the server, which ties the response to one request.",
          "Optionally, from Android 8.0, attested hardware identifiers such as serial number and IMEI.",
        ],
        "These fields rest on Verified Boot, which builds a chain of trust from a hardware root through the bootloader to the system partitions, with each stage checking the next, and enforces rollback protection so that an older, vulnerable build cannot be reinstalled [5].",
        "Two rules decide whether an attestation is worth anything. It must be verified on a separate, trusted server and never on the device itself, and the certificate chain must be checked against its root and against the published revocation list [3]. Google's guidance is that if the chain ends in any other root than Google's, Google makes no claim about the hardware; a maker of a device without Google Play is free to establish its own root and define what its attestations mean [3]. For a purpose-built fleet that is a workable design, provided the organisation's verifier trusts that root deliberately.",
      ],
    },
    {
      heading: "Play Integrity and its limits",
      body: [
        "Google's Play Integrity API is a higher-level alternative to raw attestation. It returns device labels. MEETS_DEVICE_INTEGRITY means a genuine, certified Android device, and on Android 13 and later it rests on hardware-backed proof that the bootloader is locked and the operating system is a certified manufacturer image. MEETS_STRONG_INTEGRITY adds, on Android 13 and later, security updates within the last year for all partitions. MEETS_BASIC_INTEGRITY is weaker and can be returned by an uncertified device with an unlocked bootloader [6].",
        "Two limits matter to an architect. The stronger labels are defined in terms of Google certification, so a device built from open source Android without that certification should be assessed through key attestation and its own root of trust. And the verdict is computed by a Google service, which is a dependency some government and regulated environments will want to weigh.",
        "For managed fleets Google also offers Device Trust from Android Enterprise, through which an approved app can read signals such as management state, screen lock complexity, network state and installed applications on Android 10 or later, on managed and unmanaged devices [8].",
      ],
    },
    {
      heading: "Where mobile threat defense fits",
      body: [
        "Attestation proves the platform booted intact. It does not show what has happened since. Mobile threat defense fills that gap. NIST SP 800-124 Revision 2, the May 2023 guideline for managing mobile device security, describes these systems as designed to detect malicious apps, network-based attacks, phishing, improper configurations and known vulnerabilities in apps or the mobile operating system, typically through an agent on the device that monitors continuously at runtime [7].",
        "The same guidance notes that a mobile threat defense system may be integrated with enterprise mobility management to notify administrators or respond automatically, for example by quarantining an app or a device [7]. In zero trust terms that integration is what turns a detection into a change of posture the policy engine can act on, matching the CISA model's call for threat protection unified with policy enforcement and compliance monitoring [2].",
      ],
    },
    {
      heading: "What a phone should be able to prove",
      body: [
        "Put together, a phone that is a full participant in a zero trust architecture can give verifiable answers to these questions:",
        [
          "Identity: is this the specific enrolled device, shown by a key held in its hardware-backed keystore [3][4]?",
          "Boot integrity: is the bootloader locked and the Verified Boot state Verified [4][5]?",
          "Patch currency: what are the system, vendor and boot patch levels, as attested rather than self-reported [4]?",
          "Freshness: does the evidence answer a challenge issued for this session [1][4]?",
          "Runtime health: has anything been detected on the device since it booted [7]?",
          "Support status: is the device still within its maker's security support period [2]?",
        ],
        "A device that can answer only some of these can still be admitted, with access scaled to the evidence. SP 800-207 anticipates this: assets found to be subverted, vulnerable or unmanaged may be treated differently from those in their most secure state, up to denial of all connections [1].",
      ],
    },
    {
      heading: "Where Alpha fits",
      body: [
        "Alpha Enterprise Edition builds secure AI phones to order on a tailored Android-based OS, with an on-device agent and integrations with a customer's systems. Alpha is not a zero trust product, a device management suite or a mobile threat defense tool, and it holds no security certification; how a deployment's devices attest, which policy engine consumes that evidence and what data leaves the phone are defined per deployment with the customer's security team. Bring one daily task to the team and the access model can be designed around it.",
      ],
    },
  ],
  sources: [
    {
      title: "NIST Special Publication 800-207: Zero Trust Architecture",
      publisher: "NIST",
      url: "https://nvlpubs.nist.gov/nistpubs/SpecialPublications/NIST.SP.800-207.pdf",
    },
    {
      title: "Zero Trust Maturity Model, Version 2.0",
      publisher: "CISA",
      url: "https://www.cisa.gov/sites/default/files/2023-04/zero_trust_maturity_model_v2_508.pdf",
    },
    {
      title: "Verify hardware-backed key pairs with key attestation",
      publisher: "Android Developers",
      url: "https://developer.android.com/privacy-and-security/security-key-attestation",
    },
    {
      title: "Key and ID attestation",
      publisher: "Android Open Source Project",
      url: "https://source.android.com/docs/security/features/keystore/attestation",
    },
    {
      title: "Verified Boot",
      publisher: "Android Open Source Project",
      url: "https://source.android.com/docs/security/features/verifiedboot",
    },
    {
      title: "Integrity verdicts",
      publisher: "Android Developers",
      url: "https://developer.android.com/google/play/integrity/verdicts",
    },
    {
      title: "NIST Special Publication 800-124 Revision 2: Guidelines for Managing the Security of Mobile Devices in the Enterprise",
      publisher: "NIST",
      url: "https://nvlpubs.nist.gov/nistpubs/SpecialPublications/NIST.SP.800-124r2.pdf",
    },
    {
      title: "Device Trust from Android Enterprise - Integration guide",
      publisher: "Google for Developers",
      url: "https://developers.google.com/android/management/device-trust-api",
    },
  ],
};
