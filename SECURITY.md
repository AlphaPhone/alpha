# Security policy

Alpha is a phone operating system and an agent that can read the screen, place calls and send messages for its owner, so we treat security reports as our highest priority. Thank you for helping keep Alpha's users safe.

## Report a vulnerability

**Do not open a public issue, discussion or pull request for a security problem.**

Report it privately through GitHub: open the repository's **Security** tab and choose **Report a vulnerability** ([direct link](https://github.com/AlphaPhone/alpha/security/advisories/new)). Only the Alpha maintainers can see the report.


Please include:

- what is affected: launcher APK, Alpha OS image, OTA update, Alpha Cloud, the agent pack, or the site
- the version: Settings → About shows it, or use the `versionCode` from `alpha-update-stable.json`, or the OS build (for example `alpha.48757063906.1`)
- the mode: **local** (on-device model) or **cloud**, and whether you were signed in
- steps to reproduce, the impact you observed, and a proof of concept if you have one
- whether you have shared the issue with anyone else

## What happens next

| Step | Target |
|---|---|
| We acknowledge your report | within 3 business days |
| We give an initial assessment and severity | within 10 business days |
| We fix critical and high-severity issues | as fast as possible, normally within 30 days |
| We publish a GitHub Security Advisory and credit you (if you want credit) | when the fix ships |

We ask for **90 days** of coordinated disclosure from your report, or less if a fix ships sooner. If a report is being actively exploited, we will move faster and may publish a mitigation before the full fix.

## Scope

In scope:

- **The Alpha launcher APK** (`ai.alphacompute.alphaphone`) and its resident agent, including the approval gates, screen access, voice, and the local inference service in Alpha Core
- **Alpha OS images and OTA updates** for the Pixel 10a: verified boot, update signing, the updater, and the system apps in `apps/app/android`
- **Alpha Cloud** services in `apps/cloud`, and the routes the phone calls
- **The agent pack** and Alpha's product plugin in `apps/agent`
- **The release pipeline**: workflows under `.github/workflows` that build, sign or publish releases
- **The public site** at alphaphone.dev (`apps/site`)

Especially valuable reports:

- **Approval bypass:** the agent performs a change, sends a message, places a call or reads the owner's data without the review the owner chose. Examples: a card approving something other than what it showed, an effect sent twice, an approval surviving an owner change or a protected screen.
- **Prompt injection that leads to an effect:** content on a web page, in mail, a message, a notification or a document that makes the agent act without the owner's approval, or leaks the owner's data.
- **Screen-access leaks:** the agent seeing or sending withheld views, secrets, passwords, one-time codes or obscured fields.
- **Local-mode leaks:** while local mode is selected, any text turn reaching the cloud.
- **Secret leaks:** keys, numbers or addresses the owner writes reaching a cloud model without being swapped.
- **The CLI bridge:** the opt-in Linux CLI bridge being reachable off loopback, without its token, or while turned off.
- **Update integrity:** installing an APK or OS update not signed by Alpha's release key, downgrades, or tampering with `alpha-update-stable.json` or `alpha-os-update.json`.
- **Emergency calls:** any path that lets the agent place or block an emergency call. The agent must never place one.

Out of scope (please report these elsewhere):

- vulnerabilities in **elizaOS** itself: report them to [elizaOS/eliza](https://github.com/elizaOS/eliza/security)
- vulnerabilities in Android, AOSP, Pixel firmware or Google services: report them to the [Google Bug Hunters](https://bughunters.google.com/) (Android and Google Devices program)
- third-party services Alpha connects to (Google, Slack, Telegram, model and speech providers), unless Alpha's own integration causes the issue
- attacks that need an unlocked bootloader, root or a debug build that the owner set up themselves
- social engineering of Alpha staff, physical attacks, and denial of service by traffic volume
- reports from automated scanners with no demonstrated impact

## Supported versions

| Component | Supported |
|---|---|
| Launcher APK | the version in [`alpha-update-stable.json`](https://github.com/AlphaPhone/alpha/releases/download/app-stable-alphacompute/alpha-update-stable.json) and the one before it |
| Alpha OS (Pixel 10a) | the current OS release on the `os-stable` channel. Historical images up to v1532 shipped with automatic OS updates disabled; they are kept for recovery only. |
| Alpha Cloud | the deployed production service |

## Verify what you install

Release APKs are signed with Alpha's single release key. The SHA-256 digest of the signing certificate is published in `alpha-update-stable.json` (`signerSha256`), and every APK's SHA-256 is published beside it. To check a download:

```sh
sha256sum alpha-phone-<version>.apk                      # compare with "sha256"
apksigner verify --print-certs alpha-phone-<version>.apk  # compare the SHA-256 certificate digest with "signerSha256"
```

Pixel 10a releases include `avb_pkmd.bin` (the verified-boot public key), a signed `release-record.json` and `alpha-release-bundle.json`, which lists every file's size, SHA-256 and source commit.

## How Alpha is designed to stay safe

These are the guarantees we specify and test. A way to break any of them is a vulnerability we want to hear about. The full rules, with their formal models, are in [`spec/`](spec/index.md).

- **The agent lives on the phone.** Its memory and database stay on the device. There is no hosted agent. ([spec/agent](spec/agent/index.md))
- **Review before effects.** Only showing something, glancing at the calendar, and opening a web page whose address the owner typed may run without review, and at most four direct runs happen per message. Everything else waits for the owner to approve the card exactly as shown, on a screen that is not protected, and each effect is sent at most once. ([spec/app/approvals](spec/app/approvals/index.md))
- **The agent never places an emergency call.** If it asks for one, the request is refused and the owner is shown how to dial it themselves.
- **Secrets are swapped out.** Keys, numbers and addresses the owner writes reach a cloud model only as stable references, and the secret guard stays on even when the local detector is off.
- **Local mode stays local.** While local mode is selected, a text turn is answered by the on-device model (llama.cpp in signature-verified Alpha Core) or not at all. It never falls through to the cloud. Signed in, other features such as photo descriptions can still use Alpha Cloud, and the app says where each one runs.
- **Google changes are opt-in.** The agent changes Gmail, Calendar or Drive only where the owner consented in Settings.
- **One signer, no downgrades.** Releases come from Alpha's one release key with create-only storage, a version floor that never falls, and OS timestamps that never go backwards.

## Safe harbor

If you make a good-faith effort to follow this policy, we will not pursue or support legal action against you for your research. Good faith means you:

- test only against devices and accounts you own or have permission to use
- avoid privacy violations, data destruction and service disruption
- do not access, change or keep other people's data beyond the minimum needed to show the issue
- give us reasonable time to fix the issue before disclosing it

If you are unsure whether something is allowed, ask us in your private report first.

