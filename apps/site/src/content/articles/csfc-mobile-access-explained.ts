import type { Article } from "../model.ts";

export const article: Article = {
  slug: "csfc-mobile-access-explained",
  title: "CSfC Mobile Access Explained: Phones for Classified Use",
  description:
    "How NSA's CSfC programme and its Mobile Access Capability Package let commercial phones reach classified networks: two layers, listed components, and limits.",
  heading: "CSfC Mobile Access explained: how a commercial phone reaches a classified network",
  lede: "Commercial Solutions for Classified (CSfC) is the NSA programme that lets layered commercial products protect classified data. Its Mobile Access Capability Package is the design that puts a commercial phone on a classified network through two independent layers of encryption.",
  published: "2026-12-30",
  solution: "secure-phone-for-government",
  sections: [
    {
      heading: "What Commercial Solutions for Classified is",
      body: [
        "CSfC is not a product and not a certificate a phone can earn. The US government's own glossary defines Commercial Solutions for Classified as a strategy and process in which two or more commercial off-the-shelf products are combined into one solution that protects classified information [1].",
        "The programme was designed so that several unclassified commercial products, used together, could stand in for classified, government-accredited Type 1 equipment [4]. NSA's own briefing material describes the aim as a solution that can be fielded in months rather than years [2].",
        "Requirements sit at two levels. Capability Packages set the requirements for the whole system, and NIAP Protection Profiles set them for each component [2]. There are four packages: Multi-Site Connectivity, Campus Wireless LAN, Data at Rest and Mobile Access [3][4].",
      ],
    },
    {
      heading: "The two-layer encryption idea",
      body: [
        "The core principle is that a single commercial product may fail, so no single product is trusted alone. Layered encryption works best when each layer is independent of the other in design, implementation and operation [4]. NSA lists layering and diversity of components among the assurances the programme rests on [2].",
        "CSfC Mobile Access applies that principle to a device in the field. The package describes a general solution that protects classified information as it crosses an untrusted network, including wired networks, domestic cellular networks and trusted wireless networks such as government private cellular and Wi-Fi [3].",
        "The device connects through two nested, independent tunnels. The outer tunnel is IPsec. The inner layer is either IPsec or TLS, depending on the design [3]. Both layers terminate on the end user device, and the device and the network it reaches must operate at the same security level [3].",
        "The independence extends to the keys. The programme's key management annex calls for at least two certificate authorities, on separate machines and networks, to issue the certificates for the two layers, and requires hardware security modules validated to FIPS 140-2 or 140-3 Level 2 or higher for the private keys of online authorities [4].",
      ],
    },
    {
      heading: "The CSfC Components List",
      body: [
        "A Mobile Access solution is assembled from products on the CSfC Components List. NSA's briefing gives the entry conditions: the product must be in NIAP evaluation against a Protection Profile with the CSfC selections, and the vendor must sign a memorandum of agreement with NSA [2].",
        "The CSfC selections matter. Because the solutions protect data up to Secret and Top Secret, some choices that are optional in the base NIAP profile become mandatory for a listed component; vendors must also complete FIPS validation and keep a process for fixing vulnerabilities [5]. Neither the company nor its staff needs a security clearance to be listed [5].",
        "For the phone itself the relevant profile is NIAP's Mobile Device Fundamentals, which covers the hardware platform and its system software and expects VPN clients, management agents and similar parts to be validated separately [6]. The list has categories to match: NSA's briefing shows mobile platforms, IPsec VPN clients and gateways, mobile device management, certificate authorities and voice applications among them [2].",
        "The list changes often; NSA has described updates as roughly weekly [2]. Vendor statements show how specific entries are. Samsung says its Knox File Encryption is listed in the file encryption category [7], and BlackBerry said in February 2025 that its management product was one of three in the mobile device management category [8]. A listing covers that product and version, not the vendor's range.",
      ],
    },
    {
      heading: "What it takes to field a phone for classified access",
      body: [
        "NSA's briefing sets out the registration process in six steps [2]:",
        [
          "NSA publishes the Capability Package",
          "The customer implements a solution to its requirements",
          "The customer tests the solution on site",
          "The customer registers the solution with NSA",
          "NSA acknowledges the registration",
          "The customer's Authorizing Official grants authority to operate",
        ],
        "The decision and the risk stay with the customer. The Authorizing Official reviews the body of evidence, including a compliance matrix, records every deviation and submits it to NSA for approval, and accepts the residual risk [2]. Monitoring and incident reporting continue after deployment [2].",
        "Most programmes use a trusted integrator. NSA vets these firms on business practices, access to secure facilities and clearances, test methods, personnel certifications and understanding of CSfC, and each signs an agreement with NSA [2]. Their work is visible in public material: one integrator describes Android-based solutions registered under the Mobile Access package for Department of Defense Secret and Top Secret mobility systems [9].",
      ],
    },
    {
      heading: "Limits of CSfC mobile access",
      body: [
        "Approval belongs to the composed system, not to a handset. A listed phone on its own is approved for nothing; what NSA recognises is a registered solution built around listed components [5].",
        "Mobile Access protects data in transit. Data stored on the device is a separate problem with its own package, which requires two independent layers of encryption while the device is powered off or unauthenticated [3]. Vendor features have their own scope: Samsung notes that its two-layer file encryption protects only data placed in the work profile [7].",
        "The infrastructure is substantial. Two tunnels mean gateways for each, at least two certificate authorities with hardware security modules, and a monitoring capability [2][4]. This is a programme, not a purchase.",
        "The audience is narrow. CSfC serves customers protecting US national security systems [3], and NSA's briefing ties the purchase of listed components to the national acquisition policy CNSSP 11 [2].",
        "Finally, the documents move. Capability Packages are revised and reissued, and the Components List changes constantly [2]. Anything written about CSfC, this article included, should be checked against the current package and list on NSA's CSfC pages before a design decision is made.",
      ],
    },
    {
      heading: "Where Alpha fits",
      body: [
        "Alpha does not offer a CSfC component or a registered solution, and holds no NIAP validation; a programme that needs classified access should start from NSA's lists and a trusted integrator. Alpha builds custom devices, a tailored Android-based OS and an on-device agent for sensitive unclassified work, with data flows agreed with the customer's security team. If that describes your need, bring us one task.",
      ],
    },
  ],
  sources: [
    {
      title: "Commercial Solutions for Classified (CSfC), CSRC Glossary",
      publisher: "NIST",
      url: "https://csrc.nist.gov/glossary/term/commercial_solutions_for_classified",
    },
    {
      title: "Commercial Solutions for Classified (CSfC): Confidence in Cyberspace, ACSAC 2014 workshop briefing",
      publisher: "National Security Agency, hosted by ACSAC",
      url: "https://www.acsac.org/2014/workshops/law/Watkins_NSA_CSfC_LAW2014.pdf",
    },
    {
      title: "What Is Commercial Solutions for Classified (CSfC)?",
      publisher: "Red River",
      url: "https://redriver.com/wp-content/uploads/2022/02/RRV-11260-CsfC-Whitepaper-2-Page-KK-R2-Digital-1.pdf",
    },
    {
      title: "Thales TCT Commercial Solutions for Classified (CSfC) Capabilities, Solution Brief",
      publisher: "Thales Trusted Cyber Technologies",
      url: "https://www.thalestct.com/wp-content/uploads/2024/05/thales-tct-csfc-sb-5-1-24.pdf",
    },
    {
      title: "How the NSA is improving security for everyone",
      publisher: "Network World",
      url: "https://www.networkworld.com/article/935344/how-the-nsa-is-improving-security-for-everyone.html",
    },
    {
      title: "Protection Profile for Mobile Device Fundamentals, Version 3.3",
      publisher: "National Information Assurance Partnership",
      url: "https://www.commoncriteriaportal.org/files/ppfiles/PP_MDF_V3.3.pdf",
    },
    {
      title: "Samsung Knox Mobile Security White Paper, Revision 1.3",
      publisher: "Samsung",
      url: "https://docs.samsungknox.com/admin/fundamentals/whitepaper/samsung-knox-mobile-security/assets/Knox-security-white-paper-r1.pdf",
    },
    {
      title: "BlackBerry UEM Achieves NSA Commercial Solution for Classified (CSfC) Designation",
      publisher: "BlackBerry",
      url: "https://www.blackberry.com/en/secure-communications/insights/blog/blackberry-uem-achieves-nsa-commercial-solution-classified-designation",
    },
    {
      title: "Tactical Commercial Solutions for Classified (CSfC)",
      publisher: "Booz Allen Hamilton",
      url: "https://www.boozallen.com/content/dam/home/docs/def/tactical-commercial-solutions-for-classified.pdf",
    },
  ],
};
