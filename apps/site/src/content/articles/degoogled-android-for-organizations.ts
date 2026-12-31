import type { Article } from "../model.ts";

export const article: Article = {
  slug: "degoogled-android-for-organizations",
  title: "Degoogled Phone for Organizations: Android Without Google",
  description:
    "Running a degoogled phone fleet: what Google Mobile Services provides, what breaks on Android without Google, the alternatives, and when it is worth doing.",
  heading: "The degoogled phone in an organisation: what Android without Google gains and loses",
  lede: "A degoogled phone runs the open source Android platform without Google Mobile Services. It gives an organisation control over what the device runs and where its data goes, and it removes push messaging, the Play Store and integrity checks that many apps assume. Whether that trade is worth it depends on which apps the work needs.",
  published: "2026-12-30",
  solution: "open-source-android-phone",
  sections: [
    {
      heading: "What Google Mobile Services provides",
      body: [
        "Android itself is open source. Google Mobile Services (GMS) is not: Google describes it as a collection of its apps and APIs, including Search, Chrome, YouTube, the Play Store, Gmail and Maps, that is separate from the Android Open Source Project and available only under a licence with Google [1].",
        "The apps are the visible part. The part that matters to an IT team is the set of services other apps call:",
        [
          "Push messaging. Firebase Cloud Messaging (FCM) delivers to Android through a transport layer that Google restricts to approved Android devices with Google Play services [4].",
          "Integrity checks. The Play Integrity API tells an app's server whether it is talking to the genuine app, installed by Google Play, on a genuine and certified Android device [5].",
          "Location. The fused location provider, which combines signals such as GPS and Wi-Fi behind one API, is part of Google Play services [6].",
          "App distribution and updates through the Play Store [1].",
        ],
        "The open source platform is explicit about the gap. AOSP is a complete, working mobile platform, but it does not include a full set of end-user apps and does not support apps that need backend services such as cloud messaging [2].",
      ],
    },
    {
      heading: "What breaks on Android without Google",
      body: [
        "Remove GMS and apps fail in predictable ways.",
        "Notifications stop arriving. Firebase's own requirement for FCM clients is a device running Android 7.0 or higher with the Google Play Store app installed [3]. A chat, dispatch or alerting app that relies on FCM will receive nothing in the background until push is replaced.",
        "Some apps refuse to run. Play Integrity's device verdict asks whether the device is certified, and its licensing verdict asks whether the app was installed from Google Play [5]. An operating system that has not licensed GMS cannot satisfy those checks however secure it is. GrapheneOS, a security-focused open source Android distribution, says plainly that apps which block it do so through Play Integrity, and that the cause is that it does not license GMS [8]. GrapheneOS notes that many banking apps depend on Play services [7].",
        "Location-aware apps written against the fused location provider [6] need that API supplied by something else or need rewriting against the platform's own location APIs.",
        "Finally there is no Play Store, so someone else must distribute, verify and update every app.",
        "None of this affects apps you write yourself for the platform alone. The breakage is concentrated in third-party apps built on Google's client libraries.",
      ],
    },
    {
      heading: "The alternatives, from plain AOSP to sandboxed Google Play",
      body: [
        "There are four common approaches, and they differ in how much of Google comes back.",
        "Plain AOSP with your own apps. Nothing from Google on the device. This suits a fleet that runs a small, known set of apps that the organisation builds or commissions, and it is the simplest position to explain to a security reviewer.",
        "Your own push. For messaging without FCM, one open option is UnifiedPush, a decentralised push system in which the app's server sends to a distributor's server, the distributor forwards to an app on the device, and organisations can run their own notification server [10]. An app can also hold its own connection to your server, at some cost in battery.",
        "microG. microG GmsCore is a free software reimplementation of Google's Play services under the Apache 2.0 licence, intended to let apps that call Google's proprietary APIs run on AOSP-based systems. It has a condition a security team should weigh: the operating system must support signature spoofing so that microG can present itself to other apps as the official Play services [9].",
        "Sandboxed Google Play. GrapheneOS takes the opposite approach: it lets the user install the official Google Play releases as ordinary apps inside the standard app sandbox, with no special access or privileges, through a compatibility layer. Play is installed per user or work profile, and only apps in that profile can use it. By default, location requests are routed to GrapheneOS's own reimplementation of the Play geolocation service [7]. This is not a device without Google; it is a device where Google's code runs with the same limits as any other app.",
        "GrapheneOS does not try to spoof certification. It suggests that app developers verify devices with Android's standard hardware attestation API and its published signing keys instead, which does not depend on Play services [7][8]. That only helps where the app's developer agrees to do it.",
      ],
    },
    {
      heading: "What an open source Android phone gives you",
      body: [
        "The gains are real and specific. An organisation that builds from AOSP decides which apps are on the device, which servers the device talks to by default, and when the system changes. For work on a closed network, or under rules that restrict which third parties may process data, that control can be the requirement.",
        "It also shifts responsibility. Without the Play Store, you run app distribution. Without FCM, you run push. Without a licensed manufacturer, you or your supplier run system updates. An open source Android phone is auditable because the source is published; it is only secure if somebody keeps it patched.",
      ],
    },
    {
      heading: "When de-Googling is worth it, and when it is not",
      body: [
        "It is usually worth it when:",
        [
          "The device runs a short list of apps you control, so nothing depends on Google's client libraries.",
          "Policy or the network rules out routine connections to a third party's cloud.",
          "You need to change or inspect the system itself and can fund its maintenance.",
        ],
        "It is usually not worth it when:",
        [
          "Staff need arbitrary Play Store apps, or apps from banks and other providers that enforce Play Integrity [5].",
          "The real concern is a few preinstalled apps. Manufacturers choose which GMS apps to preinstall [1], and device management can restrict the rest.",
          "Nobody is assigned to operate push, app distribution and updates for the life of the fleet.",
        ],
        "A mixed estate is a legitimate answer: standard managed Android phones for general staff, and a degoogled build reserved for the roles whose data or network justifies the extra work.",
        "Before deciding, test the actual app list on a candidate build. An inventory of which apps call FCM, Play Integrity and the fused location provider turns a debate about principle into a list of work items.",
      ],
    },
    {
      heading: "Where Alpha fits",
      body: [
        "Alpha builds phones to order on a tailored Android-based OS with an AI agent that runs on the device; the software is open source under the MIT licence. Alpha does not hold a GMS licence or claim any certification. The agent, its memory and its database run on the phone, while model requests, speech and connected services can send relevant content to cloud providers, so the exact data flows are defined per deployment with the customer's security team. To find out whether a build without Google fits a role, bring one daily task to the team.",
      ],
    },
  ],
  sources: [
    {
      title: "Android – Google Mobile Services",
      publisher: "Google",
      url: "https://www.android.com/gms/",
    },
    {
      title: "Architecture overview",
      publisher: "Android Open Source Project",
      url: "https://source.android.com/docs/core/architecture",
    },
    {
      title: "Get started with Firebase Cloud Messaging in Android apps",
      publisher: "Google, Firebase",
      url: "https://firebase.google.com/docs/cloud-messaging/android/get-started",
    },
    {
      title: "FCM Architectural Overview",
      publisher: "Google, Firebase",
      url: "https://firebase.google.com/docs/cloud-messaging/fcm-architecture",
    },
    {
      title: "Overview of the Play Integrity API",
      publisher: "Android Developers",
      url: "https://developer.android.com/google/play/integrity/overview",
    },
    {
      title: "Fused Location Provider API",
      publisher: "Google for Developers",
      url: "https://developers.google.com/location-context/fused-location-provider",
    },
    {
      title: "Usage guide",
      publisher: "GrapheneOS",
      url: "https://grapheneos.org/usage",
    },
    {
      title: "Attestation compatibility guide",
      publisher: "GrapheneOS",
      url: "https://grapheneos.org/articles/attestation-compatibility-guide",
    },
    {
      title: "microG GmsCore Wiki: Home",
      publisher: "microG Project",
      url: "https://github.com/microg/GmsCore/wiki",
    },
    {
      title: "UnifiedPush",
      publisher: "UnifiedPush",
      url: "https://unifiedpush.org/",
    },
  ],
};
