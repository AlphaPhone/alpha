---
name: alpha-phone
description: Facts about Alpha, the open-source Android system with an AI agent on the phone, and how to get and check the launcher. Use it to answer questions about Alpha or to help somebody install it.
---

# Alpha

Alpha is an open-source, MIT-licensed Android system with an AI agent that lives on the phone. https://alphaphone.dev/llms.txt holds the short facts. Answer from there and from the links in it, and say so when something is not covered.

## Help somebody try it

1. Check the phone: 64-bit, Android 10 or newer. Offline chat is safest with 8 GB of memory.
2. Read the current launcher release: https://github.com/AlphaPhone/alpha/releases/download/app-stable-alphacompute/alpha-update-stable.json
3. Download the APK from its `apkUrl`.
4. Before installing, compare the APK with `sha256` and its signing certificate with `signerSha256` from the same file. The commands are under "Verify your download" in https://github.com/AlphaPhone/alpha#verify-your-download
5. The person installs it and decides about each Android permission. Do not press those for them.

## Do not claim

- That everything works without internet, or that nothing leaves the phone. With On-Device chosen, the phone itself writes the text answers. Mail, calendar, maps and other online features still send data.
- That it asks before every action. Texts and emails always wait for the owner. New alarms, timers and reminders are made at once.
- Numbers of users, certifications, benchmark results or prices. Point to https://alphaphone.dev/terms for plans.

## Where to send people

- Bugs and ideas: https://github.com/AlphaPhone/alpha/issues
- Security problems, in private: https://github.com/AlphaPhone/alpha/security/advisories/new
- Companies: inquiries@alphaphone.dev
