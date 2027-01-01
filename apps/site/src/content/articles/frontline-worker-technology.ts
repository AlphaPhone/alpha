import type { Article } from "../model.ts";

export const article: Article = {
  slug: "frontline-worker-technology",
  title: "Frontline Worker Technology for Retail and Warehousing",
  description:
    "Frontline worker technology explained: workforce size, what surveys say about tools, shared devices, scanning, push-to-talk and choosing devices per role.",
  heading: "Frontline worker technology: devices for retail, warehousing and logistics",
  lede: "Frontline worker technology works when the device matches the role: a shared handheld that signs a person in and out, scans reliably, carries team voice and shows only the apps the job needs.",
  published: "2026-12-30",
  solution: "frontline-worker-devices",
  sections: [
    {
      heading: "How large the frontline workforce is",
      body: [
        "Frontline, or deskless, workers are the people who work on site and in person: store associates, pickers, drivers, nurses, technicians. Microsoft's 2022 Work Trend Index special report put the group at about 2 billion people, or 80% of the global workforce [1]. Estimates of this kind vary with the definition used, so the figure is best treated as an order of magnitude.",
        "National statistics give a firmer picture of the roles that frontline worker technology has to serve. In the United States in May 2025, the Bureau of Labor Statistics counted 3.9 million retail salespersons, 3.1 million cashiers, 3.0 million hand labourers and freight, stock and material movers, and 2.8 million stockers and order fillers. All four are among the ten largest occupations in the country [2].",
      ],
    },
    {
      heading: "What surveys report about frontline tools",
      body: [
        "Microsoft's report drew on a survey of 9,600 frontline workers and managers in eight countries, run by Edelman Data x Intelligence in late 2021. One third said they lacked the right technology to do their jobs effectively, 55% had needed to learn new digital tools on the fly with no formal training, and 63% said messages from leadership did not reach them. At the same time, 63% were excited about the job opportunities technology creates [1].",
        "Zebra's 18th Annual Global Shopper Study, conducted online by MAVRIX in May and June 2025 with more than 4,200 shoppers, retail associates and decision makers, found that 88% of associates have difficulty getting timely help or information, up from 82% a year earlier. Ninety per cent said the right technology helps them finish tasks faster [3].",
        "Both studies were commissioned by companies that sell to this market. Read with that caution, they agree on the main point: the gap is less about owning a device than about getting the right information and training to the person on the floor.",
      ],
    },
    {
      heading: "Shared devices and sign-in",
      body: [
        "Most frontline worker devices are not issued to one person. They sit in a charging cradle and are picked up at the start of a shift. This shapes everything else.",
        "Android calls these dedicated devices: fully managed devices that serve a specific purpose, with inventory management and transport and logistics among the uses it names [4]. Three platform features matter for a shared fleet:",
        [
          "Lock task mode restricts the device to an allowlisted set of apps and hides notifications and the Home and Overview buttons unless an administrator enables them [6]",
          "Secondary users keep separate apps and data between sessions, which suits a device collected at the start of a shift; ephemeral users are deleted when the session ends [5]",
          "A log-out control, available since Android 9.0, ends the session and returns the device to its primary user [5]",
        ],
        "Management tools build on these. Microsoft's Intune guidance, for instance, distinguishes shared devices with no user association from devices assigned to one person, and describes three common set-ups: device-wide access to several apps, a locked home screen with pinned apps, and a single-app kiosk for a task such as scanning inventory [7].",
        "Multi-user support is optional on Android and manufacturers may cap the number of users, so the sign-in model should be tested on the actual hardware [5]. The practical test is how many seconds pass between lifting the device from the cradle and doing useful work.",
      ],
    },
    {
      heading: "Scanning: warehouse handheld scanner or camera",
      body: [
        "For picking, receiving and stock counts, scanning is the job. A warehouse handheld scanner has a dedicated scan engine and a physical trigger; a phone uses its camera. The difference shows at volume, at distance, on damaged labels and in poor light, and it should be measured with the organisation's own labels.",
        "How scan data reaches the application matters as much as the optics. Zebra's DataWedge is one documented example of the pattern: a service preinstalled on the maker's Android devices that collects data from scanners, imagers, the camera and RFID, and passes it to business apps through Android intents, configured by profile with coding optional [8]. A design of this kind lets an existing app receive scans without being rewritten around one scanner.",
        "A retail associate device usually needs less scanning range and more breadth: price and stock lookup, task lists, and often payment, in a form that fits a pocket.",
      ],
    },
    {
      heading: "Team communications",
      body: [
        "Frontline teams still rely on voice. Push-to-talk over a data network is an alternative to carrying a separate radio, and it has specific requirements.",
        "Microsoft's documentation for the Teams Walkie Talkie app illustrates them. It works over Wi-Fi or cellular data, needs round-trip latency under 300 milliseconds and packet loss under 1%, uses around 20 kilobits a second while audio is flowing, and does not work with no connectivity at all. It also lists rugged Android phones and headsets whose dedicated push-to-talk button works with it, so a person can talk while the phone is locked [9].",
        "The lessons carry over to any product: survey Wi-Fi coverage in stockrooms and yards, choose devices with a programmable key, and decide which channels a role hears so that the device does not become noise.",
      ],
    },
    {
      heading: "Choosing devices per role",
      body: [
        "One device for everyone is rarely right. A short specification per role is more useful than a long one for the fleet.",
        [
          "Store associate: pocketable, shared, pinned apps for lookup, tasks and messaging, light scanning",
          "Picker or receiver: dedicated scan engine and trigger, long battery life or hot-swap, glove use, single-purpose home screen",
          "Driver or yard worker: cellular, navigation, proof of delivery with photo and signature, vehicle mount",
          "Supervisor: a personally assigned device with wider access and reporting",
        ],
        "For each role, write down the three tasks done most often, where they happen, and what the person is wearing and holding. Then check sign-in time, scan performance and battery life against a real shift before buying in volume.",
        "Training belongs in the plan. More than half of the frontline workers Microsoft surveyed had to pick up new tools without it [1].",
      ],
    },
    {
      heading: "Where Alpha fits",
      body: [
        "Alpha builds devices to order for a role: hardware concepts from phone to reinforced handheld, a tailored Android-based operating system whose home screen shows that role's work, an on-device AI agent, and custom integrations with a customer's own systems. Alpha is not a device management product, a scanner maker or a push-to-talk service, and the data flows of each deployment are defined with the customer's security team. Projects begin with one daily task and a pilot, so the place to start is the task your frontline teams repeat most.",
      ],
    },
  ],
  sources: [
    {
      title: "Technology Can Help Unlock a New Future for Frontline Workers (Work Trend Index Special Report)",
      publisher: "Microsoft",
      url: "https://www.microsoft.com/en-us/worklab/work-trend-index/technology-unlocks-a-new-future-for-frontline",
    },
    {
      title: "Employment for the largest occupations, May 2025",
      publisher: "U.S. Bureau of Labor Statistics",
      url: "https://www.bls.gov/oes/2025/may/largest1.htm",
    },
    {
      title: "Zebra Study: 87% of Retailers Believe Gen AI to Have Significant Impact on Loss Prevention",
      publisher: "Zebra Technologies",
      url: "https://www.zebra.com/us/en/about-zebra/newsroom/press-releases/2025/zebra-study-87-of-retailers-believe-gen-ai-to-have-significant-impact-on-loss-prevention.html",
    },
    {
      title: "Dedicated devices overview",
      publisher: "Android Developers",
      url: "https://developer.android.com/work/dpc/dedicated-devices",
    },
    {
      title: "Manage multiple users",
      publisher: "Android Developers",
      url: "https://developer.android.com/work/dpc/dedicated-devices/multiple-users",
    },
    {
      title: "Lock task mode",
      publisher: "Android Developers",
      url: "https://developer.android.com/work/dpc/dedicated-devices/lock-task-mode",
    },
    {
      title: "Get started with Android frontline worker devices - Microsoft Intune",
      publisher: "Microsoft Learn",
      url: "https://learn.microsoft.com/en-us/intune/solutions/frontline-worker/android",
    },
    {
      title: "About DataWedge",
      publisher: "Zebra Technologies",
      url: "https://techdocs.zebra.com/datawedge/latest/guide/about/",
    },
    {
      title: "Manage the Walkie Talkie app in Microsoft Teams",
      publisher: "Microsoft Learn",
      url: "https://learn.microsoft.com/en-us/microsoftteams/walkie-talkie",
    },
  ],
};
