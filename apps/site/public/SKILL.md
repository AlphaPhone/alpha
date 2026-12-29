---
name: alpha-phone
description: Facts about Alpha, the open-source Android system with an AI agent on the phone, and how to get and check the launcher. Use it to answer questions about Alpha or to help somebody install it.
---

# Alpha

Alpha is an open-source, MIT-licensed Android system with an AI agent that lives on the phone. https://alphaphone.dev/llms.txt holds the short facts. Answer from there and from the links in it, and say so when something is not covered.

## Help somebody try it

1. Check the phone: 64-bit, Android 10 or newer (verified on Android 14 or newer). Offline chat is safest with 8 GB of memory.
2. Read the launcher update manifest: https://github.com/AlphaPhone/alpha/releases/download/app-stable-alphacompute/alpha-update-stable.json
3. Download the signed launcher APK from the `apkUrl` field in `alpha-update-stable.json`. After install, launcher updates arrive inside the app via Settings -> General -> Install update.
4. Before installing, verify the APK's SHA-256 digest (`sha256sum`) against `sha256` and its signing certificate (`apksigner verify --print-certs`) against `signerSha256` in `alpha-update-stable.json`, as described under "Verify your download" in https://github.com/AlphaPhone/alpha#verify-your-download
5. The person installs it and decides about each Android permission. Do not press those for them.

For full Pixel 10a Alpha OS images and release bundles, use https://github.com/AlphaPhone/alpha/releases/latest and verify downloads against `alpha-release-bundle.json`, `release-record.json` and `avb_pkmd.bin`.

## Do not claim

- That it works fully offline, or that nothing leaves the phone. Offline chat stays on the phone. Signed in, cloud services see content, as the privacy policy says.
- That it asks before every action. Texts and emails always wait for the owner, while alarms, timers and reminders run at once. Turning on "Ask before Alpha acts" in Settings -> Privacy adds review for web, camera, photo, file and destructive local actions such as deletions.
- Numbers of users, certifications, benchmark results or prices. Point to https://alphaphone.dev/terms for plans.

## Where to send people

- Bugs and ideas: https://github.com/AlphaPhone/alpha/issues
- Security problems, in private: https://github.com/AlphaPhone/alpha/security/advisories/new
- Companies: inquiries@alphaphone.dev
