import type { Article } from "../model.ts";

export const article: Article = {
  slug: "white-label-vs-custom-designed-devices",
  title: "White label smartphone vs custom-designed device",
  description:
    "White label smartphone, custom-designed hardware or a customised commercial device: how they compare on cost, lead time, software control and lifecycle.",
  heading: "White label smartphone, custom-designed device or customised commercial phone: how to choose",
  lede: "A white label smartphone is a manufacturer's existing design sold under your brand. It is the quickest and cheapest route to your own device, a custom design gives the most control at the highest cost, and customising a commercial phone sits between them on effort but leaves the hardware and update schedule with its maker.",
  published: "2026-12-30",
  solution: "custom-android-devices",
  sections: [
    {
      heading: "Three routes to a device with your name on it",
      body: [
        "Buyers who search for a white label smartphone or a private label smartphone are usually comparing three different things, and the names hide how different they are.",
        [
          "White label or private label: an original design manufacturer designs and builds the product, and the buyer applies its brand. This is what the trade calls white labelling [1].",
          "Custom-designed: the buyer supplies or co-develops the design. In the pure form the brand owns the design and its intellectual property; in a joint design the work and the ownership are shared by negotiation [1].",
          "Customised commercial device: a phone or tablet from an established brand, configured and branded with the maker's own tools. Samsung's Knox Configure, for example, is a licensed cloud service that lets administrators remotely set up Galaxy phones and tablets with apps, settings and branding such as themes and boot animations, and includes a kiosk mode [3].",
        ],
        "White label is far from a niche practice. Original design manufacturers accounted for a record 44% of global smartphone shipments in 2024, according to Counterpoint Research [2]. Many phones sold under well-known names began as a design house's platform.",
      ],
    },
    {
      heading: "Cost and lead time",
      body: [
        "The trade-off is consistent across published comparisons. A white label mobile phone offers faster time to market and lower development and tooling costs, because the design already exists. The price is limited differentiation and limited control over the design, and the same base product may be sold to competitors [1].",
        "A custom design reverses each point. The buyer gets full control and a product nobody else can sell, and pays for it with higher upfront cost and a slower schedule. A joint design sits between the two, with moderate time to market, but depends on clear agreements about who owns what and can become expensive over time if the manufacturer's contribution is paid for through continuing fees [1].",
        "Customising a commercial device has the lowest hardware cost of entry, since nothing is manufactured to order, but adds licence fees for the configuration service [3]. It suits organisations whose requirement is a locked-down, branded experience on standard hardware.",
      ],
    },
    {
      heading: "Who controls the software",
      body: [
        "Software control follows design ownership. On a customised commercial device the buyer works within the settings the maker exposes: apps, policies, branding and kiosk behaviour [3]. The operating system itself, and when it is updated, remain the maker's.",
        "With a white label device the system software belongs to the design manufacturer. Changes beyond branding and preloaded apps are a commercial negotiation, and the buyer should establish early whether it will receive source code, signed builds, or only finished firmware.",
        "A custom or joint programme can start from the Android Open Source Project, whose source anyone may use. Whether the result then seeks Google's compatibility approval, which is the precondition for licensing Google Mobile Services and the Android trademark, is the buyer's decision [4]. Owning the build means owning its maintenance too: someone must merge security patches and test each release for the life of the fleet.",
      ],
    },
    {
      heading: "Component end-of-life and supply chain",
      body: [
        "Phones are built from parts with short commercial lives, and the chipset is the part that matters most. Chipset vendors publish longevity terms for the platforms they aim at industrial and enterprise products, and the conditions repay careful reading. Qualcomm's Product Longevity Program lists expected availability dates for specific chips, currently ranging from 2028 to 2038, and commits to commercially reasonable efforts to keep them available. It also applies an annual minimum order quantity, reserves the right to require migration to a compatible product, and says software updates, including security maintenance, may be made available for certain products for a fee [5].",
        "The practical point is that a small programme has less leverage over component supply than a large one. Ask any supplier which chipset the device uses, what the vendor's stated availability is, and what happens to open orders if a part is withdrawn.",
        "Provenance matters as much as availability. NIST's guidance on cybersecurity supply chain risk management, SP 800-161 Revision 1, describes the risk that acquired products contain malicious functionality, are counterfeit, or are poorly built, and notes that organisations often lack visibility into how the technology they acquire is developed [10]. A white label device, whose design and firmware come from a third party the buyer did not choose component by component, is where that visibility is hardest to obtain. Government and regulated buyers should expect to ask for a bill of materials, the firmware's origin and the terms of security support.",
      ],
    },
    {
      heading: "Security update commitments",
      body: [
        "The length of security support is now a published, comparable figure for mainstream devices, and it sets the bar a private label product will be judged against. Google states that Pixel 8 and later phones receive seven years of operating system and security updates [7]. Qualcomm said in February 2025 that, working with Google, it would let device makers offer eight consecutive years of Android software and security updates, starting with phones on the Snapdragon 8 Elite platform, while leaving it to each device maker to decide whether a given phone receives them [8].",
        "Regulation is moving the same way. Commission Regulation (EU) 2023/1670, which applies from 20 June 2025, requires that operating system updates a manufacturer provides be made available at no cost for at least five years after a model's end of placement on the market, and that certain spare parts remain available for at least seven years. Its scope excludes smartphones for high security communication, a defined category that includes approval to handle classified information [6].",
        "Google's Android Enterprise Recommended requirements for recent Android versions ask device makers to publish the end date of security support and the update frequency [9]. Whatever the route, a buyer can ask for the same two facts in the contract: the date until which security patches will be delivered, and how often.",
      ],
    },
    {
      heading: "How to choose",
      body: [
        [
          "Choose a customised commercial device when standard hardware meets the need and the requirement is configuration, branding and lockdown.",
          "Choose white label when you need your own product quickly, the hardware need is ordinary, and you can accept the manufacturer's software and update terms.",
          "Choose a custom or joint design when the job needs hardware or system software that no existing product offers, and you can fund the design and its maintenance.",
        ],
        "In every case, settle three things before signing: who owns the design, who can change the software, and until what date the device will receive security updates.",
      ],
    },
    {
      heading: "Where Alpha fits",
      body: [
        "Alpha Enterprise Edition works at the custom end: it builds secure AI phones to order, with custom hardware concepts, a tailored Android-based OS, a home screen built around each role, an on-device agent and integrations with the customer's systems. Alpha's software is open source under the MIT licence, so a customer can inspect and keep the code. Alpha does not sell a white label catalogue or a device management product, and holds no certification; update terms and data flows are agreed per deployment. A project starts from one daily task brought to the team and a pilot built around it.",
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
      title: "Knox Configure",
      publisher: "Samsung Knox Documentation",
      url: "https://docs.samsungknox.com/admin/knox-configure/",
    },
    {
      title: "Android Compatibility program overview",
      publisher: "Android Open Source Project",
      url: "https://source.android.com/docs/compatibility/overview",
    },
    {
      title: "Product Longevity Program for Qualcomm IoT Portfolio",
      publisher: "Qualcomm",
      url: "https://www.qualcomm.com/internet-of-things/products/product-longevity-program",
    },
    {
      title: "Commission Regulation (EU) 2023/1670 of 16 June 2023",
      publisher: "EUR-Lex, Official Journal of the European Union",
      url: "https://eur-lex.europa.eu/eli/reg/2023/1670/oj/eng",
    },
    {
      title: "Learn when you'll get software updates on Google Pixel phones",
      publisher: "Google Pixel Phone Help",
      url: "https://support.google.com/pixelphone/answer/4457705",
    },
    {
      title: "Qualcomm extends support for updates on Android devices with Snapdragon 8 Elite: Here's everything you need to know",
      publisher: "Qualcomm",
      url: "https://www.qualcomm.com/news/onq/2025/02/qualcomm-extends-support-for-updates-on-android-devices-with-snapdragon-8-elite",
    },
    {
      title: "Android Enterprise Recommended Requirements",
      publisher: "Android",
      url: "https://www.android.com/enterprise/recommended/requirements/",
    },
    {
      title: "SP 800-161 Rev. 1, Cybersecurity Supply Chain Risk Management Practices for Systems and Organizations",
      publisher: "NIST",
      url: "https://csrc.nist.gov/pubs/sp/800/161/r1/upd1/final",
    },
  ],
};
