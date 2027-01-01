import type { Article } from "../model.ts";

export const article: Article = {
  slug: "encrypted-phones-what-encryption-protects",
  title: "Encrypted Phone: What Encryption Does and Doesn't Protect",
  description:
    "What an encrypted phone protects: storage encryption, hardware-backed keys, verified boot, end-to-end messaging. And what it cannot: metadata, backups, malware.",
  heading: "Encrypted phones: what the encryption protects, and what it does not",
  lede: "Every modern Android phone is an encrypted phone: storage encryption has been mandatory since Android 10. The useful questions are which layer is encrypted, where the keys live, and which threats sit outside encryption altogether.",
  published: "2026-12-30",
  solution: "secure-enterprise-phone",
  sections: [
    {
      heading: "What an encrypted phone encrypts at rest",
      body: [
        "The phrase encrypted phone is used for at least three different things: data stored on the handset, messages and calls in transit, and copies held in backups. A product can be strong on one and silent on the others, so a buyer comparing encrypted phones should ask about each layer separately.",
        "It also helps to know the baseline. Android has supported file-based encryption since Android 7.0, and every device launching with Android 10 or later is required to use it [1]. Storage encryption alone does not set a product apart.",
        "File-based encryption lets different files be encrypted with different keys that unlock independently. Android uses AES-256 in XTS mode for file contents [1].",
        "Storage is split in two. Credential encrypted storage is the default location for app data and becomes available only after the user has unlocked the device. Device encrypted storage is available earlier, during Direct Boot, so that alarms and incoming calls work before the first unlock [1].",
        "The credential encrypted keys are derived from material protected by the lock screen credential, through hardware components that rate-limit guesses [1]. The practical meaning: a phone that is powered off, or restarted and not yet unlocked, gives up very little. The same phone, unlocked and in someone else's hand, is protected by nothing that encryption provides.",
      ],
    },
    {
      heading: "Hardware-backed keys and verified boot",
      body: [
        "Encryption is only as good as its key storage. Android's hardware-backed keystore keeps raw key material inside a trusted execution environment in the main chip; the operating system holds encrypted key blobs that it can store but cannot use or reveal [2].",
        "Devices running Android 9 or later can add StrongBox, a keystore implemented in a separate secure element. A StrongBox implementation must have its own CPU, secure storage and a true random-number generator, and it offers stronger isolation and tamper resistance than the trusted execution environment [3].",
        "There is an honest limit in the documentation. If the operating system is compromised, an attacker may be able to use an app's keys on that device, but cannot extract them from it [3]. Hardware-backed keys stop a stolen key from being used elsewhere. They do not stop misuse on a device that is already under an attacker's control.",
        "Key attestation closes part of that gap for an organisation: the device can issue certificates that let a remote party verify that a key exists in secure hardware and how it is configured [2].",
        "Encrypted storage means little if the software reading it has been replaced. Verified Boot builds a chain of trust from a hardware-protected root through the bootloader to the system partitions, with each stage checking the next before running it [4].",
        "It also provides rollback protection, so a device cannot be pushed back to an older release with known flaws, and since Android 7.0 it is strictly enforced, which prevents a compromised device from booting [4]. The two mechanisms are linked: the keystore must be bound to the hardware root of trust and Verified Boot, so that an unauthorised operating system cannot request the storage keys [1].",
      ],
    },
    {
      heading: "End-to-end encrypted messaging",
      body: [
        "Encryption in transit protects against a different adversary: the network. CISA's mobile communications guidance, written after state-affiliated intrusions into commercial telecommunications infrastructure, tells highly targeted individuals to assume that communications between mobile devices and internet services are at risk of interception, and to use only end-to-end encrypted communications [5].",
        "The Signal protocol is the best known design. Its Double Ratchet algorithm gives each message a new key, derived one way so that a later key cannot reveal an earlier one, and mixes in fresh key exchanges so that someone who steals current keys loses access to later messages [6].",
        "End-to-end encryption protects content between the two endpoints. It does not protect the endpoints, and it does not hide that the conversation took place.",
      ],
    },
    {
      heading: "What encryption does not protect",
      body: [
        "Four gaps account for most of the distance between an encrypted phone and a secure one.",
        [
          "An unlocked device. Once the user has unlocked the phone, credential encrypted storage is available to the system and its apps [1]. Lock policy, timeouts and physical custody matter as much as the cipher.",
          "A compromised endpoint. Malware running on the phone reads messages after they are decrypted, and can use the device's keys even though it cannot export them [3].",
          "Metadata. CISA advises checking how a messaging service collects and stores metadata that may be used to trace or identify the user [5]. Who contacted whom, and when, is often outside the encryption.",
          "Backups. A cloud copy may be held under different keys. Under Apple's standard iCloud protection, the keys to device backups are held in Apple's data centres, and a backup includes a copy of the Messages key; end-to-end encrypted backup is an opt-in setting [8]. Google says some Android backup data is end-to-end encrypted with the screen lock, while photos and videos in Google Photos are not [9].",
        ],
        "A provider that holds a key is able to decrypt the copy, which a provider without the key cannot do for anyone. That is why backup settings belong in the same review as the handset.",
      ],
    },
    {
      heading: "The \"untraceable phone\" myth",
      body: [
        "No phone that connects to a mobile network is an untraceable phone. A mobile operator can work out a subscriber's location whenever the phone is switched on and registered with the network, and can be compelled to hand that over [7].",
        "Swapping to a prepaid handset helps less than people assume. The network sees which SIM is used in which device, and analysts can link devices that move together or show the same calling patterns [7]. Encryption changes none of this, because it protects content and the network needs the location to deliver the service.",
        "A vendor that promises an untraceable phone is describing something the technology does not offer. A credible vendor will instead say which identifiers are reduced, which remain, and who can see them.",
      ],
    },
    {
      heading: "How to evaluate an \"encrypted phone\" claim",
      body: [
        "Ask a short set of questions and expect specific answers.",
        [
          "Which layers are encrypted: storage, messages, calls, backups?",
          "Where are the keys held, and is a separate secure element used for the most sensitive ones?",
          "Is Verified Boot enforced, and how long will the device receive security updates? CISA suggests models with at least monthly updates and a five-year commitment [5].",
          "Who else holds a key: the vendor, a cloud provider, an administrator?",
          "What metadata does each service keep, and for how long?",
          "What has been independently evaluated, and against which standard?",
        ],
      ],
    },
    {
      heading: "Where Alpha fits",
      body: [
        "Alpha builds secure AI phones to order on a tailored, open-source Android-based system, so it inherits the platform mechanisms described here and its source can be inspected. Alpha does not claim any certification, does not offer an untraceable phone, and does not claim that nothing leaves the device; the data flows are defined with each customer's security team. If one task in your organisation needs a phone built around it, bring that task to the team.",
      ],
    },
  ],
  sources: [
    {
      title: "File-based encryption",
      publisher: "Android Open Source Project",
      url: "https://source.android.com/docs/security/features/encryption/file-based",
    },
    {
      title: "Hardware-backed Keystore",
      publisher: "Android Open Source Project",
      url: "https://source.android.com/docs/security/features/keystore",
    },
    {
      title: "Android Keystore system",
      publisher: "Android Developers",
      url: "https://developer.android.com/privacy-and-security/keystore",
    },
    {
      title: "Verified Boot",
      publisher: "Android Open Source Project",
      url: "https://source.android.com/docs/security/features/verifiedboot",
    },
    {
      title: "Mobile Communications Best Practice Guidance",
      publisher: "CISA",
      url: "https://www.cisa.gov/sites/default/files/2025-12/guidance-mobile-communications-best-practices_508c.pdf",
    },
    {
      title: "The Double Ratchet Algorithm, Revision 4",
      publisher: "Signal",
      url: "https://signal.org/docs/specifications/doubleratchet/",
    },
    {
      title: "The Problem with Mobile Phones",
      publisher: "Electronic Frontier Foundation, Surveillance Self-Defense",
      url: "https://ssd.eff.org/module/problem-mobile-phones",
    },
    {
      title: "iCloud data security overview",
      publisher: "Apple Support",
      url: "https://support.apple.com/en-us/102651",
    },
    {
      title: "Back up or restore data on your Android device",
      publisher: "Google, Android Help",
      url: "https://support.google.com/android/answer/2819582",
    },
  ],
};
