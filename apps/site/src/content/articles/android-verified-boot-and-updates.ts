import type { Article } from "../model.ts";

export const article: Article = {
  slug: "android-verified-boot-and-updates",
  title: "Android Verified Boot and OTA Updates for Custom Builds",
  description:
    "How Android Verified Boot, rollback protection, A/B OTA updates, monthly patch levels and GKI keep a custom Android image trustworthy, and what to plan for.",
  heading: "Android Verified Boot and OTA updates: keeping a custom image trustworthy for years",
  lede: "Android Verified Boot proves at every start that a device is running the image you signed, and A/B OTA updates let you replace that image without bricking the fleet. Both only work for as long as someone protects the keys and ships the patches.",
  published: "2026-12-30",
  solution: "custom-android-os",
  sections: [
    {
      heading: "What Android Verified Boot proves",
      body: [
        "Verified Boot exists so that all code a device executes comes from a trusted source, normally the device maker, rather than from an attacker or from corruption. It builds a chain of trust that starts in hardware-protected storage and runs through the bootloader to the boot partition and the other verified partitions such as system and vendor. Each stage checks the next before handing over control [1].",
        "The feature has matured over a decade. Android 4.4 introduced Verified Boot with the dm-verity kernel feature. Android 7.0 began enforcing it strictly, so a compromised device does not boot. Android 8.0 added Android Verified Boot (AVB), also called Verified Boot 2.0, a reference implementation that standardised the partition footer format and added rollback protection [1][2].",
        "For a custom image the important detail is where trust starts. AVB is switched on in the Android build system, which generates and signs the verification metadata, and the bootloader integrates the libavb library and supplies the root of trust [2]. Whoever controls that root key controls what the device will boot.",
      ],
    },
    {
      heading: "Boot states and rollback protection",
      body: [
        "A device is either LOCKED or UNLOCKED. Unlocked means the software's integrity cannot be guaranteed, and the device shows an orange warning at boot [3].",
        "A locked device reports one of two states. Green means it is locked and no user-settable root of trust is in use. Yellow means it is locked but uses a root of trust set by the user, and a warning screen appears on every boot and dismisses itself after ten seconds [3].",
        "This matters when an organisation re-flashes existing hardware with its own image. Locking the bootloader again with your own key gives real verification, but users will see the yellow screen at every boot. Which key the hardware trusts without that warning is a question to settle with the hardware maker before devices are ordered. Note also that locking and unlocking both wipe user data [3], so the state should be settled before deployment.",
        "Verifying a signature is not enough if an attacker can install an older, correctly signed image with a known flaw. Rollback protection closes that gap: a device may only move to newer versions, so an exploit cannot persist by downgrading [1]. The bootloader stores and checks the rollback metadata [2].",
        "The operational consequence is easy to miss. On an A/B device, the rollback metadata is updated only after the new slot has been marked successful. Once it has been updated, the older Android version can no longer boot [3]. Rollback protection therefore limits your own ability to retreat from a bad release, which is an argument for staged rollouts and for testing on real hardware before a fleet-wide push.",
      ],
    },
    {
      heading: "Android OTA updates: A/B and virtual A/B",
      body: [
        "A/B, or seamless, updates keep a working, bootable copy of the system on disk while an over-the-air update is applied. The device has two sets of partitions, slots A and B. The update is written to the unused slot in the background while the user keeps working, and the only downtime is a normal reboot [4].",
        "The safety properties are the reason to insist on it:",
        [
          "If an update fails to apply, the user stays on the old system and the update can be retried [4].",
          "If the new system fails to boot, the bootloader falls back to the previous slot [4].",
          "After the reboot, a dm-verity integrity check runs before the boot is marked successful [4].",
        ],
        "The cost of classic A/B is storage for two full copies. Virtual A/B, which AOSP now describes as Android's main update mechanism, keeps the behaviour while writing the update to a compressed snapshot that is merged into the base partition after a successful boot. It is a GMS requirement for devices launching with Android 11 or higher, and non-A/B updates are deprecated as of Android 15 [5].",
        "One more moving part: since Android 10, Mainline modules let selected system components be updated outside full OS releases, delivered either through Google Play system updates or through a partner-provided OTA mechanism [10]. A build without Google Play has to carry those module updates in its own OTA stream.",
      ],
    },
    {
      heading: "Android security updates: bulletins and patch levels",
      body: [
        "Android Security Bulletins are published on the first Monday of each month. Each bulletin carries two security patch level strings, one ending in 01 and one in 05, for example 2026-12-01 and 2026-12-05 [6]. Record the patch level of every release you ship; it is the first thing an auditor will ask for.",
        "The fixes come from three places: AOSP, the upstream Linux kernel and system-on-chip manufacturers. Chipset fixes are obtained directly from those manufacturers, and platform fixes are merged into AOSP 24 to 48 hours after the quarterly bulletins in March, June, September and December [6].",
        "For an enterprise that owns its image, this sets the minimum rhythm of work. Each month someone must gather the platform, kernel and chipset fixes, merge and test them, sign a release and deliver it. A contract with the chipset or hardware supplier that guarantees access to their fixes is as important as the engineering.",
      ],
    },
    {
      heading: "Treble, GKI and how long a device can be patched",
      body: [
        "Two architectural projects decide how expensive that monthly work is. Project Treble separates the Android framework from the vendor implementation, and AVB was designed to work with it [2]. The Generic Kernel Image (GKI) project does the same for the kernel: a unified core kernel built from the Android common kernel, with chipset and board support moved into loadable vendor modules behind a stable kernel module interface [7].",
        "AOSP's account of life before GKI explains why it matters. Up to half of the kernel code on a device came from outside upstream Linux or the common kernel, which made security patches costly to backport. From Android 12, devices shipping with kernel 5.10 or higher must ship the GKI kernel [7].",
        "The kernel branch also sets a hard end date. Android common kernels have published lifetimes: android14-6.1 is supported until July 2029, and from kernel 6.6 onward branches have a four-year lifetime, so android16-6.12 ends in July 2029 and android17-6.18 in July 2030. After end of life, Google no longer supports the kernel and devices running it are considered vulnerable [8].",
      ],
    },
    {
      heading: "What an organisation must plan for",
      body: [
        "Signing keys. AOSP's default build signs everything with test keys that are public, so anyone could sign a replacement for a system app; released images need release keys only you control. OTA packages are checked against the certificate the system expects and are rejected otherwise. AOSP advises keeping private keys secret, backed up, protected by a strong passphrase and in some cases on an air-gapped machine [9]. Decide who holds the keys, how releases are approved and how the keys are recovered.",
        "Update cadence. Commit to a patch interval in writing, tied to the monthly bulletins [6], and to a staged rollout that respects rollback protection [3].",
        "End of life. Read the support date of the kernel branch your hardware uses before buying [8], and set the retirement date of the fleet to match. A device that can no longer be patched should leave service on a planned date, not after an incident.",
      ],
    },
    {
      heading: "Where Alpha fits",
      body: [
        "Alpha builds phones to order with a tailored Android-based OS and an AI agent that runs on the device. For each deployment the boot, signing and update arrangements are defined with the customer's security team; Alpha does not claim a certification for them, and what hardware a project uses is decided per project. If you are weighing a custom image, bring one daily task to the team and scope a pilot around it.",
      ],
    },
  ],
  sources: [
    {
      title: "Verified Boot",
      publisher: "Android Open Source Project",
      url: "https://source.android.com/docs/security/features/verifiedboot",
    },
    {
      title: "Android Verified Boot",
      publisher: "Android Open Source Project",
      url: "https://source.android.com/docs/security/features/verifiedboot/avb",
    },
    {
      title: "Boot flow",
      publisher: "Android Open Source Project",
      url: "https://source.android.com/docs/security/features/verifiedboot/boot-flow",
    },
    {
      title: "A/B (seamless) system updates",
      publisher: "Android Open Source Project",
      url: "https://source.android.com/docs/core/ota/ab",
    },
    {
      title: "Virtual A/B overview",
      publisher: "Android Open Source Project",
      url: "https://source.android.com/docs/core/ota/virtual_ab",
    },
    {
      title: "Android Security Bulletins",
      publisher: "Android Open Source Project",
      url: "https://source.android.com/docs/security/bulletin/asb-overview",
    },
    {
      title: "Generic Kernel Image (GKI) project",
      publisher: "Android Open Source Project",
      url: "https://source.android.com/docs/core/architecture/kernel/generic-kernel-image",
    },
    {
      title: "Android common kernels",
      publisher: "Android Open Source Project",
      url: "https://source.android.com/docs/core/architecture/kernel/android-common",
    },
    {
      title: "Sign builds for release",
      publisher: "Android Open Source Project",
      url: "https://source.android.com/docs/core/ota/sign_builds",
    },
    {
      title: "Mainline",
      publisher: "Android Open Source Project",
      url: "https://source.android.com/docs/core/ota/modular-system",
    },
  ],
};
