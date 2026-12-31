import type { Article } from "../model.ts";

export const article: Article = {
  slug: "secure-phone-requirements-for-government",
  title: "Secure Phone for Government: What Agencies Require",
  description:
    "What makes a secure phone for government work: NIAP Common Criteria evaluation, FIPS 140-3 cryptography, DoD annexes and STIGs, and NIST SP 800-124 Rev. 2.",
  heading: "Secure phone requirements for government: what agencies actually check",
  lede: "A secure phone for government work is one that arrives with evidence: an evaluated platform, validated cryptography, a mandated configuration and a managed lifecycle. This is what each of those means and how agencies test for it.",
  published: "2026-12-30",
  solution: "secure-phone-for-government",
  sections: [
    {
      heading: "What secure means to a government buyer",
      body: [
        "A commercial buyer can take a vendor's word that a device is a secure smartphone. A US government buyer usually cannot. The question an agency asks about a secure phone for government use is which independent evaluations the device has passed, against which published requirements, and in which configuration.",
        "Four bodies of evidence come up in almost every federal mobile programme:",
        [
          "A Common Criteria evaluation of the device against the Mobile Device Fundamentals protection profile [2]",
          "FIPS 140-3 validation of the cryptographic modules the device relies on [4]",
          "A mandated configuration, which in the Department of Defense takes the form of an annex and a product-specific STIG [3]",
          "A management programme for the whole fleet, for which NIST SP 800-124 Rev. 2 is the federal guideline [1]",
        ],
        "Each answers a different question. None of them replaces the others.",
      ],
    },
    {
      heading: "Common Criteria and the Mobile Device Fundamentals profile",
      body: [
        "The Protection Profile for Mobile Device Fundamentals is published by the National Information Assurance Partnership. Version 3.3 is dated 12 September 2022 [2]. It treats the device as a hardware platform together with its system software, and names smartphones and tablets as the products that should claim conformance [2].",
        "The profile requires the device to provide cryptographic services, protection of data at rest and key storage, and adds policy enforcement, mandatory access control for applications, anti-exploitation features, user authentication and software integrity protection [2]. Its requirement classes cover audit, cryptography, data protection, authentication, management, self-protection, access and trusted channels [2].",
        "Two details matter to a buyer. First, the profile does not stand alone: wireless LAN must be validated against a separate module, as must Bluetooth where the hardware has it, and components such as a device management agent or VPN client need their own validations [2]. Second, the profile describes four use cases, from an enterprise-owned device for specialised high-security use to a personally owned device with limited enterprise use, and the right selections differ for each [2].",
        "Evaluations are tied to a specific device and operating system release. Apple says it puts iOS through evaluation for each major release and that evaluation applies only to a final public version; its listing shows the iOS 18 certification dated 15 December 2025 while iOS 26 was still under evaluation [6]. Google's listing for Pixel shows the same pattern, with the newest Android release submitted and older ones completed [7]. A buyer should expect the certified version to trail the shipping one.",
      ],
    },
    {
      heading: "FIPS 140-3 validated cryptography",
      body: [
        "FIPS 140-3, Security Requirements for Cryptographic Modules, was published on 22 March 2019 and defines four increasing, qualitative security levels [4]. It applies to federal agencies that use cryptography to protect sensitive information [4].",
        "Validation is done by the Cryptographic Module Validation Program, run jointly by NIST and the Canadian Centre for Cyber Security [5]. The programme's position is blunt: cryptography that has not been validated is treated as providing no protection [5]. It also states that after 21 September 2026 modules validated under the older FIPS 140-2 move to its historical list, where they may support existing systems but not new ones [5].",
        "For a phone, the unit of validation is the module, not the handset. Vendors list several: Apple reports software modules and a hardware module in its secure enclave processor, and Google lists its cryptographic library, kernel module and storage encryption engine separately, some validated and some still in process [6][7]. Samsung cites specific FIPS 140-3 certificate numbers for the modules behind its second layer of file encryption [8]. Ask for the certificate numbers and check their status.",
      ],
    },
    {
      heading: "DoD annexes and STIGs",
      body: [
        "The Department of Defense adds its own layer. The Defense Information Systems Agency publishes a DoD Annex to the Mobile Device Fundamentals profile; the annex for version 3.3 is Version 1, Release 2, dated 16 April 2024 [3]. It lists the profile selections and otherwise optional requirements that a vendor must include to be fully compliant with DoD policy, and warns that a product that does not conform may be judged an unacceptable risk [3].",
        "The annex also states that cryptographic modules supporting the profile's cryptographic requirements must be FIPS 140-2 or 140-3 validated, and that failure to obtain validation could preclude use of the device within DoD [3].",
        "It is candid about the limits of evaluation. A successful Common Criteria evaluation certifies what a device can do, not that it will be operated securely, so a product-specific Security Technical Implementation Guide is prepared alongside the evaluation to fix the configuration [3]. The annex gives examples of mandated values:",
        [
          "A minimum password length of six characters [3]",
          "A screen lock timeout of 15 minutes or less [3]",
          "A limit of ten or fewer failed authentication attempts [3]",
          "Application installs limited to approved sources, with allow lists [3]",
        ],
        "Pre-installed and carrier-installed applications are expected to pass a DoD application vetting process as well [3].",
      ],
    },
    {
      heading: "NIST SP 800-124 Rev. 2: managing the fleet",
      body: [
        "Certified hardware is only the start. NIST SP 800-124 Rev. 2, Guidelines for Managing the Security of Mobile Devices in the Enterprise, was published in May 2023 and covers both organisation-provided and personally owned devices across deployment, use and disposal [1].",
        "Its recommendations are practical: analyse the threats to the devices and the systems they reach; use enterprise mobility management, mobile threat defence and application vetting; pilot a solution before production; fully secure each issued device before it touches organisational data; keep operating systems and apps updated; and monitor continuously [1].",
      ],
    },
    {
      heading: "How agencies evaluate a government smartphone",
      body: [
        "In practice an evaluation team works through a short list of questions.",
        [
          "Is this exact model and OS version listed as evaluated against the Mobile Device Fundamentals profile, with the modules the deployment needs [2][6]",
          "Are the cryptographic modules validated under FIPS 140-3, and are the certificates active rather than historical [5]",
          "For DoD use, does the evaluation include the annex selections, and is there a STIG for this release [3][7]",
          "Which use case applies, and can the management system enforce the configuration that use case needs [1][2]",
          "How long will the vendor supply updates, and how quickly does each new release get re-evaluated [6]",
        ],
        "A device that cannot answer the first two questions is rarely considered, however strong its engineering. A device that answers all five still needs the agency's own risk decision.",
      ],
    },
    {
      heading: "Where Alpha fits",
      body: [
        "Alpha builds secure AI phones to order: custom hardware concepts, a tailored Android-based OS and an agent that runs on the device, with open-source code. Alpha holds none of the evaluations described here, so it is not a substitute for a listed device where policy demands one. Where a team has room to shape its own device and data flows, bring us one daily task and we will scope a pilot with your security team.",
      ],
    },
  ],
  sources: [
    {
      title: "SP 800-124 Rev. 2, Guidelines for Managing the Security of Mobile Devices in the Enterprise",
      publisher: "NIST",
      url: "https://csrc.nist.gov/pubs/sp/800/124/r2/final",
    },
    {
      title: "Protection Profile for Mobile Device Fundamentals, Version 3.3",
      publisher: "National Information Assurance Partnership",
      url: "https://www.commoncriteriaportal.org/files/ppfiles/PP_MDF_V3.3.pdf",
    },
    {
      title: "DOD Annex for Mobile Device Fundamentals Protection Profile v3.3, Version 1, Release 2",
      publisher: "Defense Information Systems Agency",
      url: "https://dl.dod.cyber.mil/wp-content/uploads/stigs/pdf/U_DOD_Annex_for_MDF_PP_V3-3_V1R2.pdf",
    },
    {
      title: "FIPS 140-3, Security Requirements for Cryptographic Modules",
      publisher: "NIST",
      url: "https://csrc.nist.gov/pubs/fips/140-3/final",
    },
    {
      title: "Cryptographic Module Validation Program",
      publisher: "NIST",
      url: "https://csrc.nist.gov/projects/cryptographic-module-validation-program",
    },
    {
      title: "iOS security certifications",
      publisher: "Apple",
      url: "https://support.apple.com/guide/certifications/ios-security-certifications-apc3fa917cb49/web",
    },
    {
      title: "Learn about Pixel security certifications on Android",
      publisher: "Google",
      url: "https://support.google.com/pixelphone/answer/11062200",
    },
    {
      title: "Samsung Knox Mobile Security White Paper, Revision 1.3",
      publisher: "Samsung",
      url: "https://docs.samsungknox.com/admin/fundamentals/whitepaper/samsung-knox-mobile-security/assets/Knox-security-white-paper-r1.pdf",
    },
  ],
};
