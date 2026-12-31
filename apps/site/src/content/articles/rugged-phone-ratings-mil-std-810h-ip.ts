import type { Article } from "../model.ts";

export const article: Article = {
  slug: "rugged-phone-ratings-mil-std-810h-ip",
  title: "Rugged Phone Ratings: MIL-STD-810H and IP Codes Explained",
  description:
    "What MIL-STD-810H, IP65, IP67, IP68, IP69K, drop specs and ATEX or IECEx marks mean on a rugged smartphone, and how to read a spec sheet sceptically.",
  heading: "Rugged phone ratings explained: MIL-STD-810H, IP codes, drop specs and hazardous-location marks",
  lede: "A rugged smartphone is described by a handful of ratings that sound alike and mean very different things. MIL-STD-810H is a library of test methods with no certifying body, an IP code is a defined enclosure test, and a hazardous-location mark is a real third-party certification.",
  published: "2026-12-30",
  solution: "rugged-field-devices",
  sections: [
    {
      heading: "Three kinds of claim on one spec sheet",
      body: [
        "Every rugged phone or rugged Android handheld is sold with the same short list of badges: MIL-STD-810H, an IP code, a drop height and sometimes an ATEX or IECEx mark. They are not equivalent. One is a method a maker chooses how to apply, one is a pass or fail test of the enclosure, and one is a certificate issued by an accredited body.",
        "Reading them correctly matters most when the device is being specified for a tender, where a vague phrase copied from a brochure becomes a contractual requirement nobody can verify.",
      ],
    },
    {
      heading: "What MIL-STD-810H is and is not",
      body: [
        "MIL-STD-810 is a US Department of Defense test method standard titled Environmental Engineering Considerations and Laboratory Tests. Revision H is dated 31 January 2019 and Change 1 followed on 18 May 2022; the document is listed as active [1].",
        "The standard says of itself that it does not impose design or test specifications. It describes a tailoring process: work out the environments an item will meet over its service life, then choose and adjust laboratory methods to match [2]. With one exception, the individual methods are not mandatory [3].",
        "That is why \"MIL-STD-810H\" on a commercial phone tells a buyer little by itself. No agency or commercial organisation certifies compliance with it, so a claim can rest on two methods or twenty, run in the maker's own laboratory or an independent one, at limits the maker selected [3].",
        "The methods most relevant to a handheld are these [3]:",
        [
          "516.8 Shock, which contains the transit drop procedure that drop claims usually refer to",
          "514.8 Vibration, for vehicle mounting and transport",
          "501.7 High Temperature, 502.7 Low Temperature and 503.7 Temperature Shock",
          "506.6 Rain, 507.6 Humidity and 512.6 Immersion",
          "509.7 Salt Fog and 510.7 Sand and Dust",
          "500.6 Low Pressure, for altitude and air transport",
        ],
        "A useful claim names the method, the procedure within it and the parameters. Some makers do publish this. Samsung's page for the Galaxy XCover7 Pro, for example, lists a temperature range of -20 to 71 degrees C for up to four hours, 78 drops from 1.5 metres onto steel and a vibration profile, and adds that actual results may vary [6].",
      ],
    },
    {
      heading: "IP65, IP67, IP68 and IP69K",
      body: [
        "IP codes come from IEC 60529, Degrees of protection provided by enclosures. The current consolidated text is edition 2.2 of 2013, and it classifies enclosures of electrical equipment [4]. Unlike MIL-STD-810H, each digit corresponds to a defined test.",
        "The first digit is protection against solids. A 5 means dust may enter but not enough to interfere with operation; a 6 means dust-tight [5]. The second digit is protection against water [5]:",
        [
          "5: water jets from a 6.3 mm nozzle at 12.5 litres a minute for at least three minutes",
          "6: powerful jets at 100 litres a minute",
          "7: immersion for 30 minutes at up to 1 metre",
          "8: continuous immersion under conditions the manufacturer specifies",
          "9: close-range, high-pressure, high-temperature spray",
        ],
        "Two details catch buyers out. First, the water ratings are not cumulative beyond 6: a device that passes immersion has not thereby passed the jet tests, which is why serious handhelds quote a dual rating such as IP65 and IP68 [5]. Zebra's TC53e and TC58e specification sheet does exactly that [7].",
        "Second, IP68 has no fixed depth. The maker states the conditions, so one IP68 is not another. Samsung states 1.5 metres of fresh water for up to 30 minutes for the XCover7 Pro and advises against beach or pool use [6]. That test was in fresh water; salt water, chemicals and detergents are not covered by it.",
        "IP69K is a wash-down rating that originated in the German standard DIN 40050-9 for road vehicles, since superseded by ISO 20653. The test uses water at 80 degrees C and 8 to 10 MPa from 10 to 15 centimetres [5]. It is used where equipment is washed down, as in food processing and vehicle cleaning [5].",
      ],
    },
    {
      heading: "Drop specs, gloves and wet screens",
      body: [
        "A drop figure is only meaningful with its conditions: height, surface, number of drops, temperature, and whether a protective boot was fitted. Zebra quotes 8 feet (2.4 metres) to concrete with the boot for the TC53e and TC58e and a separate tumble specification of 1,000 tumbles from 0.5 metres without it [7]. Samsung quotes 78 drops from 1.5 metres onto steel [6]. These numbers cannot be compared directly, because the surface and the accessories differ.",
        "The tumble specification deserves attention too. It represents repeated small knocks over a working life, which a single drop height does not.",
        "Glove and wet-touch operation are not covered by MIL-STD-810H or the IP code. They are properties of the touch controller and its tuning. The Zebra sheet states support for bare or gloved fingertips and says the screen works when wet [7]. Ask which glove thickness was tested, and try the device with the gloves and the application the team actually uses.",
      ],
    },
    {
      heading: "Hazardous-location ratings: ATEX, IECEx, Class I Division 2",
      body: [
        "Ratings for explosive atmospheres are a different category, because they are certified by third parties and enforced by law.",
        "In the European Union, Directive 2014/34/EU (ATEX), applicable since 20 April 2016, covers equipment intended for potentially explosive atmospheres such as petrochemical plants, mines and flour mills. Only notified bodies can issue certificates of compliance for harmonised products, and voluntary certificates are not recognised as proof [8].",
        "IECEx is the IEC's international system. It does not test products itself: approved certification bodies test against international standards and issue Certificates of Conformity, which are listed in one public online database [9].",
        "In the United States, locations are classified by class and division. Class I covers flammable gases and vapours. Division 1 is where ignitable concentrations exist under normal operating conditions; Division 2 is where they are normally confined or ventilated away and appear only after a fault [10]. The division on the label has to match the classification of the area.",
        "These marks apply to a specific model, often a dedicated variant, with a specific battery and accessories. Ask for the certificate number and look it up.",
      ],
    },
    {
      heading: "How to read a rugged spec sheet sceptically",
      body: [
        [
          "For MIL-STD-810H, ask which methods and procedures were run, at what limits, on how many units, and by which laboratory [3]",
          "For IP68, ask for the depth, duration and liquid, and whether a jet rating is also claimed [5]",
          "For drops, ask for surface, height, count, temperature and whether a boot was fitted [7]",
          "For glove and wet use, test with your own gloves and software",
          "For hazardous areas, ask for the certificate and confirm it covers the exact configuration [9]",
          "Write the conditions, not the badge, into the requirement",
        ],
        "Then check the tests against the job. A device that passed a salt fog method was not thereby tested for the cleaning chemical used on a ward, and a laboratory drop onto steel is not a fall from a cab onto gravel.",
      ],
    },
    {
      heading: "Where Alpha fits",
      body: [
        "Alpha designs phones, reinforced handhelds and tablets to order, with a tailored Android-based operating system and an on-device AI agent built around one role. Alpha does not claim MIL-STD-810H test results, an IP rating or any hazardous-location certification for these concepts; a deployment that needs them should name the methods, limits and test laboratory in its requirements from the start. The useful starting point is one daily task and the conditions it happens in, brought to the team.",
      ],
    },
  ],
  sources: [
    {
      title: "ASSIST-QuickSearch Document Details: MIL-STD-810, Environmental Engineering Considerations and Laboratory Tests",
      publisher: "Defense Logistics Agency",
      url: "https://quicksearch.dla.mil/qsDocDetails.aspx?ident_number=35978",
    },
    {
      title: "MIL-STD-810H, Department of Defense Test Method Standard: Environmental Engineering Considerations and Laboratory Tests (31-JAN-2019)",
      publisher: "EverySpec",
      url: "https://everyspec.com/MIL-STD/MIL-STD-0800-0899/MIL-STD-810H_55998/",
    },
    {
      title: "MIL-STD-810",
      publisher: "Wikipedia",
      url: "https://en.wikipedia.org/wiki/MIL-STD-810",
    },
    {
      title: "IEC 60529:1989+AMD1:1999+AMD2:2013 CSV, Degrees of protection provided by enclosures (IP Code)",
      publisher: "International Electrotechnical Commission",
      url: "https://webstore.iec.ch/en/publication/2452",
    },
    {
      title: "IP code",
      publisher: "Wikipedia",
      url: "https://en.wikipedia.org/wiki/IP_code",
    },
    {
      title: "Galaxy XCover7 Pro (SM-G766BZKDSTS) product page and footnotes",
      publisher: "Samsung Australia",
      url: "https://www.samsung.com/au/business/smartphones/xcover/galaxy-xcover7-pro-sm-g766bzkdsts",
    },
    {
      title: "TC53e, TC53e-RFID and TC58e Mobile Computers Specification Sheet",
      publisher: "Zebra Technologies",
      url: "https://www.zebra.com/us/en/products/spec-sheets/mobile-computers/handheld/tc53e-tc53e-rfid-tc58e.html",
    },
    {
      title: "Equipment for potentially explosive atmospheres (ATEX)",
      publisher: "European Commission",
      url: "https://single-market-economy.ec.europa.eu/sectors/mechanical-engineering/equipment-potentially-explosive-atmospheres-atex_en",
    },
    {
      title: "About us",
      publisher: "IECEx",
      url: "https://www.iecex.com/who-we-are/about-us/",
    },
    {
      title: "1910.399 - Definitions applicable to this subpart",
      publisher: "Occupational Safety and Health Administration",
      url: "https://www.osha.gov/laws-regs/regulations/standardnumber/1910/1910.399",
    },
  ],
};
