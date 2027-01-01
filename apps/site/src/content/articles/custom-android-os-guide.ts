import type { Article } from "../model.ts";

export const article: Article = {
  slug: "custom-android-os-guide",
  title: "Custom Android OS: AOSP, GMS, CTS and the cost of a fork",
  description:
    "What a custom Android OS is for an organisation: AOSP versus a GMS build, what you can change, the CDD and CTS, licensing, and the cost of keeping a fork.",
  heading: "What a custom Android OS is, and what it costs an organisation to keep one",
  lede: "A custom Android OS is your own build of the Android Open Source Project, changed for your devices and your work. Building it is the short part; the decisions that matter are whether it stays compatible, whether it carries Google's apps, and who patches it every month.",
  published: "2026-12-30",
  solution: "custom-android-os",
  sections: [
    {
      heading: "What a custom Android OS is",
      body: [
        "Android's source code is published through the Android Open Source Project (AOSP). The project states that anyone can use that code for any purpose, and that it can be used to create custom variants of the OS for your own devices [1]. A custom Android OS is exactly that: a build of AOSP that an organisation has changed, signed and installed on hardware it controls.",
        "Hobbyists call the same thing a custom Android ROM. The technology is identical, but the obligations differ. A ROM flashed onto one enthusiast's phone can be abandoned. An image deployed to a workforce is a product that needs a compatibility position, a licence review and a patch schedule that lasts as long as the devices do.",
        "AOSP alone is a complete, working mobile platform, but the project is clear about its limits: it does not include a full set of end-user apps and does not support apps that need backend services such as cloud messaging [2].",
      ],
    },
    {
      heading: "AOSP versus a GMS-licensed build",
      body: [
        "Most commercial Android phones run AOSP plus Google Mobile Services (GMS), the collection of Google apps and APIs that includes Google Search, Chrome, YouTube and the Play Store. Google states that GMS is not part of AOSP and is available only through a licence with Google [7].",
        "The route to that licence runs through compatibility. A device has to be Android-compatible before it is eligible to license the Play Store and GMS and to use the Android trademark [3]. Device makers must also pass a compatibility test and meet Google's requirements [7].",
        "So an organisation has two honest options:",
        [
          "A GMS build: a compatible device from a manufacturer that holds the licence, customised within what compatibility and the licence allow. Users get the Play Store and the apps that expect Google's APIs.",
          "An AOSP-only build: full freedom over the image, no Google apps or services, and the work of replacing whatever your apps expected from them.",
        ],
        "Neither is better in general. The choice follows from which apps the device must run and how much of the system you need to own.",
      ],
    },
    {
      heading: "What Android OS customization can change",
      body: [
        "AOSP documents its software stack as layers, and each layer is open to change in a custom build [2]. From the top down:",
        [
          "Launcher and home screen. The first thing a user sees can be replaced by an app built for one role.",
          "System apps. Privileged apps use system APIs and must be preinstalled; device manufacturer apps can also reach framework internals and are updated only with the system software [2].",
          "Permissions and policy. Because you ship the system image, you decide which preinstalled apps hold privileged access and which defaults apply.",
          "Framework and system services. The Java framework and services such as system_server can be modified, at the price of carrying those changes forward to each new Android release [2].",
          "Hardware abstraction layer. HALs are the standard interface vendors implement, so changes below them do not force changes above [2].",
          "Kernel. Drivers and kernel configuration, within the limits described under maintenance below.",
        ],
        "The practical rule is that cost rises as you go down the list. A launcher or a system app is an app-sized project. A framework change is a patch you must rebase every release. A kernel change ties you to a chipset vendor's code.",
      ],
    },
    {
      heading: "The CDD and CTS: what compatible means",
      body: [
        "Because unconstrained changes produce incompatible devices, AOSP runs the Android Compatibility Program. A compatible device can run third-party apps written with the Android SDK and NDK [3].",
        "Two artefacts define it. The Compatibility Definition Document (CDD) lists the software and hardware requirements for a given Android version; each version has its own, and the newest listed today is the Android 17 CDD [3][4]. The Compatibility Test Suite (CTS) is a free test suite that runs from a desktop machine against an attached device or emulator and checks, among other things, public API signatures, platform APIs, core intents and core permissions [5].",
        "The two are not interchangeable. AOSP describes the CDD as the policy side of compatibility and notes that no test suite, CTS included, can be truly comprehensive [4]. Passing CTS is necessary; meeting the CDD is the actual requirement.",
        "Even an AOSP-only build with no plan to license GMS benefits from running CTS in its build pipeline, which is how AOSP intends it to be used [5]. It is the cheapest way to learn that a framework change has broken an API your apps rely on.",
      ],
    },
    {
      heading: "Licensing: Apache 2.0 and the GPL kernel",
      body: [
        "Most of AOSP is under the Apache License 2.0, which the project names as its preferred licence. The Linux kernel is the main exception: kernel patches are under GPLv2 [6].",
        "AOSP explains the preference directly. Android usually ships as a static system image, and a licence such as LGPL would oblige device makers to allow customer modification, so Apache 2.0 is used for non-kernel software to avoid dictating how others use the code [6]. In practice your changes to the framework and system apps can stay private.",
        "The kernel is different. GPLv2 requires that anyone distributing the program in executable form also provides the corresponding source code, or a written offer for it valid for at least three years [10]. If you hand a device to a customer, a contractor or the public, plan to publish your kernel source.",
        "A custom build also contains code from chipset vendors and other third parties under their own terms. A licence inventory belongs in the project plan, not in the final week.",
      ],
    },
    {
      heading: "The real cost of maintaining a fork",
      body: [
        "The image you ship on day one starts ageing on day two. Three recurring costs decide whether a custom OS stays safe to use.",
        "Monthly security work. Android Security Bulletins are published on the first Monday of each month. Their fixes come from three sources: AOSP, the upstream Linux kernel and system-on-chip manufacturers, and the chipset fixes come directly from those manufacturers [9]. Somebody has to collect all three, merge, test and ship.",
        "Kernel divergence. AOSP's own history of the problem is blunt: before the Generic Kernel Image project, as much as half of the kernel code on a device came from outside upstream Linux or the Android common kernel, which made security patches expensive to backport. Since Android 12, devices shipping with kernel 5.10 or higher must use the GKI kernel, with chipset code moved to loadable vendor modules [8]. The lesson for a fork is to keep kernel changes in modules and out of the core.",
        "Version upgrades. Every Android release brings a new CDD and a new CTS [3]. Each framework change you carry has to be reapplied and retested against them.",
        "The way to keep these costs bounded is to change as little as the job needs, as high in the stack as possible, and to budget the maintenance team before the first build.",
      ],
    },
    {
      heading: "Where Alpha fits",
      body: [
        "Alpha builds phones to order with a tailored Android-based OS, Alpha OS, whose home screen is designed around one role, with an AI agent that runs on the device and integrations with the customer's own systems. The software is open source under the MIT licence. Alpha does not hold or claim a GMS licence or any compatibility certification, and the scope of each build, including its update plan, is agreed with the customer's security team. A project starts small: bring one daily task to the team and pilot it.",
      ],
    },
  ],
  sources: [
    {
      title: "AOSP overview",
      publisher: "Android Open Source Project",
      url: "https://source.android.com/docs/setup/about",
    },
    {
      title: "Architecture overview",
      publisher: "Android Open Source Project",
      url: "https://source.android.com/docs/core/architecture",
    },
    {
      title: "Android Compatibility program overview",
      publisher: "Android Open Source Project",
      url: "https://source.android.com/docs/compatibility/overview",
    },
    {
      title: "Android Compatibility Definition Document",
      publisher: "Android Open Source Project",
      url: "https://source.android.com/docs/compatibility/cdd",
    },
    {
      title: "Compatibility Test Suite (CTS) overview",
      publisher: "Android Open Source Project",
      url: "https://source.android.com/docs/compatibility/cts",
    },
    {
      title: "Contributor license agreements and headers",
      publisher: "Android Open Source Project",
      url: "https://source.android.com/docs/setup/contribute/licenses",
    },
    {
      title: "Android – Google Mobile Services",
      publisher: "Google",
      url: "https://www.android.com/gms/",
    },
    {
      title: "Generic Kernel Image (GKI) project",
      publisher: "Android Open Source Project",
      url: "https://source.android.com/docs/core/architecture/kernel/generic-kernel-image",
    },
    {
      title: "Android Security Bulletins",
      publisher: "Android Open Source Project",
      url: "https://source.android.com/docs/security/bulletin/asb-overview",
    },
    {
      title: "GNU General Public License v2.0 only",
      publisher: "SPDX, The Linux Foundation",
      url: "https://spdx.org/licenses/GPL-2.0-only.html",
    },
  ],
};
