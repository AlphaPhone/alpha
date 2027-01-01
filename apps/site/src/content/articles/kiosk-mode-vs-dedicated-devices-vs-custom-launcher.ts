import type { Article } from "../model.ts";

export const article: Article = {
  slug: "kiosk-mode-vs-dedicated-devices-vs-custom-launcher",
  title: "Android Kiosk Mode vs Dedicated Devices vs Custom Launcher",
  description:
    "Android kiosk mode, Android Enterprise dedicated devices and a custom launcher or OS image compared: what each controls, when it is enough, and its limits.",
  heading: "Android kiosk mode, dedicated devices or a custom launcher: three ways to lock a device to a job",
  lede: "Android kiosk mode is a system feature called lock task mode, dedicated devices are the Android Enterprise way to manage it across a fleet, and a custom launcher or OS image changes what the device is. They are layers, not rivals, and most deployments need only the first two.",
  published: "2026-12-30",
  solution: "dedicated-android-devices",
  sections: [
    {
      heading: "Three layers, one goal",
      body: [
        "A scanner in a warehouse, a check-in tablet in a clinic and a handheld in a patrol vehicle have the same requirement: the device does one job and cannot be turned into something else. Android offers three levels of control for this, and the terms are often confused.",
        [
          "Lock task mode, the platform feature behind most kiosk software.",
          "Android Enterprise dedicated devices, a fully managed device set up for one purpose and usually administered through an enterprise mobility management (EMM) product.",
          "A custom launcher or a custom OS image, where the home screen or the whole system is built for the role.",
        ],
        "NIST's guidance on enterprise mobile security, SP 800-124 Revision 2, covers centralised device management and gives recommendations for deploying, using and disposing of devices [7]. The question here is how much of the device that management needs to reach.",
      ],
    },
    {
      heading: "Android kiosk mode: lock task mode",
      body: [
        "Lock task mode has been part of Android since version 5.0. When it is active, users typically cannot see notifications, open apps that are not on the allowlist or return to the home screen unless the home screen is itself allowed [1].",
        "By default the status bar is blank, the Home and Overview buttons are hidden, other apps cannot launch new activities and the lock screen is disabled. From Android 9.0 an administrator can switch individual features back on, such as the Home button, notifications, the system information area or the power menu [1].",
        "The key constraint is who may use it. Only apps allowlisted by a device policy controller (DPC) can run in lock task mode [1], and the APIs for dedicated devices require the calling app to be the admin of a fully managed device [2]. An ordinary app cannot lock a phone by itself.",
        "This is the difference from screen pinning, which looks similar. With app pinning the person holding the phone can unpin with a navigation gesture, optionally after entering the PIN [6]. Android's documentation notes that the two are often mixed up, and that a non-allowlisted app calling the lock task API gets screen pinning instead [1]. Pinning is a courtesy feature for lending a phone; it is not kiosk software.",
      ],
    },
    {
      heading: "Android dedicated devices through an EMM",
      body: [
        "Dedicated devices, formerly called corporate-owned single-use or COSU, are fully managed devices that serve a specific purpose. Google's examples are inventory management, field service and logistics for employees, and kiosks, signage and check-in for customers [2].",
        "Management adds what lock task mode alone lacks: enrolment, policy and remote change. A dedicated device is provisioned after a factory reset, typically by scanning a QR code [2]. Around the locked app, the administrator can apply restrictions that Android documents for kiosks, including blocking factory reset, safe boot, mounting external media and adding users [3]. System updates can be frozen for up to 90 days over a critical period [3].",
        "There are three ways to get there: build your own DPC and home app, use Google's Android Management API, or buy a third-party EMM that supports dedicated devices [2]. With the Android Management API, policy is enforced on the device by Google's Android Device Policy app, and the API covers dedicated devices alongside work profiles and fully managed devices [5]. Its kiosk settings are simple: marking one app as the kiosk app makes it launch at boot, full screen and pinned, while a built-in kiosk launcher presents several approved apps from a home screen [4].",
        "In Android Enterprise terms, the management product is where IT tracks inventory, enforces security policy, wipes lost devices and distributes apps [8]. For most organisations, a mainstream Android device enrolled as a dedicated device is the right answer.",
      ],
    },
    {
      heading: "Custom Android launcher and custom OS image",
      body: [
        "A launcher is the home app: the system recognises any app that handles the home intent category as one. On a managed device the administrator can make a custom home app the persistent default so that it starts when the device does, and Android's dedicated-device APIs are typically called from such an app [2][3]. A custom launcher is therefore not an alternative to management. It is the user interface that management locks in place.",
        "What a custom launcher adds is design. Instead of a grid of approved icons, the home screen can be the job itself: the next delivery, the open work order, the patient list. It still runs as an ordinary app within the permissions Android grants to apps.",
        "A custom OS image goes further. Apps built into the image as privileged or device manufacturer apps can use system APIs and, in the manufacturer's case, framework internals; they must be preinstalled and are updated with the system software [9]. That allows changes no EMM policy can express: removing system apps and settings entirely, changing system behaviour, supporting unusual hardware, or shipping a device with no consumer interface at all.",
        "The price is ownership. The organisation, or its supplier, becomes responsible for building, signing and updating the system, which a managed off-the-shelf device leaves to its manufacturer.",
      ],
    },
    {
      heading: "When each is enough",
      body: [
        [
          "One app, attended or public, standard hardware: a dedicated device with a single kiosk app. Lock task mode, kiosk restrictions and an update window cover it [3][4].",
          "A handful of apps for shift workers: a dedicated device with a kiosk launcher or a simple custom home app, plus Android's support for sharing a device between users [2][4].",
          "A role with its own workflow, where the home screen should guide the work: a custom launcher on a managed device.",
          "Requirements below the app layer, such as custom hardware, removed system components or changed system behaviour: a custom OS image, with management still on top.",
        ],
        "Start at the top of that list and move down only when a requirement forces it. Each step adds engineering and maintenance that the previous one did not need.",
      ],
    },
    {
      heading: "Limits to know before you choose",
      body: [
        "Lock task mode is not a complete lockdown on its own. Other apps and services can still draw windows, toasts and overlays in front of the locked app unless the administrator adds a restriction that blocks window creation. Disabling the power menu typically leaves users unable to switch the device off. Starting lock task mode while the device is locked can leave a user unable to unlock it [1]. A device left bootable into safe mode will not launch the kiosk app automatically [3].",
        "Managed kiosks have product limits too. Under the Android Management API a device can have only one kiosk app, and Android Device Policy is the only device policy controller the API works with [4][5]. Confirm that your chosen EMM supports the dedicated-device features you need, and test the whole flow end to end with it, as Android's own guidance recommends [2].",
        "A custom launcher inherits every limit of an app, and a custom image inherits every duty of a device maker. Neither removes the need for enrolment, policy and remote wipe.",
      ],
    },
    {
      heading: "Where Alpha fits",
      body: [
        "Alpha works at the third layer: it builds phones to order with a tailored Android-based OS whose home screen is designed around one role, an AI agent that runs on the device, and integrations with the customer's systems. Alpha is not an MDM or EMM product and does not replace one; how devices are managed is agreed per deployment with the customer's security team. If a standard kiosk is not enough for a role, bring that one daily task to the team and start with a pilot.",
      ],
    },
  ],
  sources: [
    {
      title: "Lock task mode",
      publisher: "Android Developers",
      url: "https://developer.android.com/work/dpc/dedicated-devices/lock-task-mode",
    },
    {
      title: "Dedicated devices overview",
      publisher: "Android Developers",
      url: "https://developer.android.com/work/dpc/dedicated-devices",
    },
    {
      title: "Dedicated devices cookbook",
      publisher: "Android Developers",
      url: "https://developer.android.com/work/dpc/dedicated-devices/cookbook",
    },
    {
      title: "Example policies: dedicated devices",
      publisher: "Google for Developers, Android Management API",
      url: "https://developers.google.com/android/management/policies/dedicated-devices",
    },
    {
      title: "Android Management API",
      publisher: "Google for Developers",
      url: "https://developers.google.com/android/management/introduction",
    },
    {
      title: "Pin & unpin screens",
      publisher: "Google, Android Help",
      url: "https://support.google.com/android/answer/9455138",
    },
    {
      title: "SP 800-124 Rev. 2, Guidelines for Managing the Security of Mobile Devices in the Enterprise",
      publisher: "NIST",
      url: "https://csrc.nist.gov/pubs/sp/800/124/r2/final",
    },
    {
      title: "Get started with Android management",
      publisher: "Google, Android Enterprise Help",
      url: "https://support.google.com/work/android/answer/6174145",
    },
    {
      title: "Architecture overview",
      publisher: "Android Open Source Project",
      url: "https://source.android.com/docs/core/architecture",
    },
  ],
};
