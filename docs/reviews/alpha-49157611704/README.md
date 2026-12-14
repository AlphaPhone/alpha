# Alpha review handoff · 14 December 2026

[Validation history](Validation.md) · [Eliza Slack review](eliza45811.md) · [Pixel release review](release3035-os.md) · [Startup and launcher review](release3035-app.md)

This branch keeps the review records and synthetic Slack replay together. It is for reference. Use [#3033](https://github.com/AlphaPhone/alpha/pull/3033) for the active integration. The five branches under `codex/archive-49157611704/` preserve earlier test snapshots. They predate the owner-only workflow history policy. Do not promote those snapshots or reuse their approval files.

## Results

All 30 original PRs, including 17 drafts, landed through [#2988](2988.md). The 11 original jobs keep their historical conclusions. The affected build, app and native suites passed in the later release runs. [#2995](2995.md) passed the regular, Android and 31-job promotion checks before merge. Cloud and launcher publication succeeded. [#2990](2990.md) was merged while checks were still running. It did not publish a launcher.

The review notes below record findings when each revision was examined. The GitHub status column is a snapshot at handoff. The head column identifies the revision visible at that time. Later work can supersede a finding or an earlier result. #3019 was closed as superseded and its source is in #3021. The latest #3033 change records the [verified story results](accept-ef9e.txt). The Notes duplicate, Home edit test and plan-states capture still need a combined rerun. #3041 arrived after the reviews and still needs review.

## Original CI failures

| Job | Recorded failure | Resolution |
| --- | --- | --- |
| [151218762516](https://github.com/AlphaPhone/alpha/actions/runs/49157611704/job/151218762516) | app-test-3 | Updated the SDK pin to include the startup recovery files and version check. |
| [151218762354](https://github.com/AlphaPhone/alpha/actions/runs/49157611704/job/151218762354) | build-and-unit | Split the long reply handler while keeping per-turn streaming state. |
| [150945876645](https://github.com/AlphaPhone/alpha/actions/runs/49070190360/job/150945876645) | app-test-3 | Updated the SDK pin to include the startup recovery files and version check. |
| [151056601616](https://github.com/AlphaPhone/alpha/actions/runs/49106548927/job/151056601616) | app-test-3 | Updated the SDK pin to include the startup recovery files and version check. |
| [151218750944](https://github.com/AlphaPhone/alpha/actions/runs/49157612312/job/151218750944) | build-and-unit | Split the long reply handler while keeping per-turn streaming state. |
| [151218751056](https://github.com/AlphaPhone/alpha/actions/runs/49157612312/job/151218751056) | app-test-3 | Updated the SDK pin to include the startup recovery files and version check. |
| [151133861451](https://github.com/AlphaPhone/alpha/actions/runs/49130893733/job/151133861451) | native-suite | Added the missing Calendar sources to the sparse checkout. |
| [151133698187](https://github.com/AlphaPhone/alpha/actions/runs/49130893742/job/151133698187) | build-and-unit | Corrected the Pixel import and shared repeated test setup. |
| [151133698323](https://github.com/AlphaPhone/alpha/actions/runs/49130893742/job/151133698323) | app-test-3 | Updated the SDK pin to include the startup recovery files and version check. |
| [151165589176](https://github.com/AlphaPhone/alpha/actions/runs/49140913063/job/151165589176) | build-and-unit | The runner disconnected. The replacement job passed. |
| [151165589257](https://github.com/AlphaPhone/alpha/actions/runs/49140913063/job/151165589257) | app-test-3 | Updated the SDK pin to include the startup recovery files and version check. |

## Individual reports

| Review | Pull request | GitHub status | Head |
| --- | --- | --- | --- |
| [#2955](2955.md) | [Restore all 654 AlphaPhone story links after the VibeStack sync](https://github.com/AlphaPhone/alpha/pull/2955) | Merged | `a590afe1c0` |
| [#2957](2957.md) | [Restore Files selection actions and protect the move to Trash](https://github.com/AlphaPhone/alpha/pull/2957) | Merged | `e0428bbb17` |
| [#2958](2958.md) | [Stage the Alpha Phone boot animation in Pixel system images](https://github.com/AlphaPhone/alpha/pull/2958) | Merged | `65d5405ff0` |
| [#2959](2959.md) | [Keep sheets above Ask Alpha and fix filter spacing and chat photo retries](https://github.com/AlphaPhone/alpha/pull/2959) | Merged | `14d5c48b5b` |
| [#2960](2960.md) | [Simplify Clock, Reminders and messaging headers while preserving account access](https://github.com/AlphaPhone/alpha/pull/2960) | Merged | `2adfae5dc5` |
| [#2961](2961.md) | [Keep Talk responsive and retain unconfirmed Ask Alpha turns](https://github.com/AlphaPhone/alpha/pull/2961) | Merged | `8330446cfe` |
| [#2962](2962.md) | [Keep Signal names, supplied photos and conversation updates together](https://github.com/AlphaPhone/alpha/pull/2962) | Merged | `33d9d22a34` |
| [#2963](2963.md) | [Repair Google sign-in for Drive and Inbox and refresh Home widgets](https://github.com/AlphaPhone/alpha/pull/2963) | Merged | `e146d182a7` |
| [#2964](2964.md) | [Confirm Ask Alpha display changes against shared settings](https://github.com/AlphaPhone/alpha/pull/2964) | Merged | `8a6bb30de2` |
| [#2965](2965.md) | [Route Ask Alpha reads and update checks to the requested source](https://github.com/AlphaPhone/alpha/pull/2965) | Merged | `9d055a6130` |
| [#2966](2966.md) | [Keep Browser tabs available past eight and verify approved opens](https://github.com/AlphaPhone/alpha/pull/2966) | Merged | `ad6afae417` |
| [#2967](2967.md) | [Recheck event identity and local times when the Calendar editor appears](https://github.com/AlphaPhone/alpha/pull/2967) | Merged | `b8d1895b55` |
| [#2968](2968.md) | [Return approved device reads to their original Ask Alpha chat](https://github.com/AlphaPhone/alpha/pull/2968) | Merged | `d5fef46d21` |
| [#2969](2969.md) | [Review unsaved contact changes before Ask Alpha discards them](https://github.com/AlphaPhone/alpha/pull/2969) | Merged | `92fb3d9c59` |
| [#2970](2970.md) | [Recover waiting apps after a stalled Alpha connection](https://github.com/AlphaPhone/alpha/pull/2970) | Merged | `f6e39fde01` |
| [#2971](2971.md) | [Keep Maps results compact and show one action per repeated place reply](https://github.com/AlphaPhone/alpha/pull/2971) | Merged | `60ac33a4a4` |
| [#2972](2972.md) | [Show the permitted task actions in Workflows and preserve review](https://github.com/AlphaPhone/alpha/pull/2972) | Merged | `01387fd282` |
| [#2973](2973.md) | [Keep Pixel updater tests on the active Eliza SDK](https://github.com/AlphaPhone/alpha/pull/2973) | Merged | `0f433d6e44` |
| [#2974](2974.md) | [Bind native Browser tab actions to the shared page and owner](https://github.com/AlphaPhone/alpha/pull/2974) | Merged | `68d2c14ccc` |
| [#2975](2975.md) | [Show Android system updates only when Core can open the page](https://github.com/AlphaPhone/alpha/pull/2975) | Merged | `719b03572a` |
| [#2976](2976.md) | [Check native package identities and requested versions before Pixel staging](https://github.com/AlphaPhone/alpha/pull/2976) | Merged | `203422e0d5` |
| [#2977](2977.md) | [Defer preference-driven restarts while an app update is pending](https://github.com/AlphaPhone/alpha/pull/2977) | Merged | `ca4f91a7ed` |
| [#2979](2979.md) | [Check Drive listing and search before and after read-only consent](https://github.com/AlphaPhone/alpha/pull/2979) | Merged | `3900b4fa6b` |
| [#2980](2980.md) | [Verify retained signed suite versions before production Pixel staging](https://github.com/AlphaPhone/alpha/pull/2980) | Merged | `fd206a433c` |
| [#2982](2982.md) | [Keep Ask Alpha streaming callbacks scoped to each reply](https://github.com/AlphaPhone/alpha/pull/2982) | Merged | `85ce2adfd2` |
| [#2983](2983.md) | [feat(agent,cli): add Clef 2 / Jev advisory decision routing benchmark, trajectory audit, and 0.0% forbidden policy filters](https://github.com/AlphaPhone/alpha/pull/2983) | Merged | `20a38a045c` |
| [#2984](2984.md) | [Pin Eliza for Pixel recovery snapshots and OS updater versions](https://github.com/AlphaPhone/alpha/pull/2984) | Merged | `1ad9c9248f` |
| [#2985](2985.md) | [Integrate Alpha phone fixes for release verification](https://github.com/AlphaPhone/alpha/pull/2985) | Merged | `876c7e0150` |
| [#2986](2986.md) | [Let owners review missing phone controls without replacing active sessions](https://github.com/AlphaPhone/alpha/pull/2986) | Merged | `065492140a` |
| [#2987](2987.md) | [refactor(agent,android): trim character prompt, split local-llm, gate pre-model screen controls, and wire fail-closed selectedObject](https://github.com/AlphaPhone/alpha/pull/2987) | Merged | `574ecb68bd` |
| [#2988](2988.md) | [Integrate reviewed Alpha phone changes and restore Pixel, app and routing checks](https://github.com/AlphaPhone/alpha/pull/2988) | Merged | `835efe3501` |
| [#2989](2989.md) | [Keep Slack and referral reads scoped to the owner and stabilize CI regressions](https://github.com/AlphaPhone/alpha/pull/2989) | Merged | `b7c1ef5e91` |
| [#2990](2990.md) | [Pin the merged Eliza image recovery on main and update the bundled notices](https://github.com/AlphaPhone/alpha/pull/2990) | Merged | `e8cce2af6c` |
| [#2991](2991.md) | [Show the exact referral outcome and isolate offline agent journeys](https://github.com/AlphaPhone/alpha/pull/2991) | Merged | `a105da6c08` |
| [#2992](2992.md) | [Restore Paste in the Ask Alpha overlay and verify native app handoffs](https://github.com/AlphaPhone/alpha/pull/2992) | Merged | `a9447a9417` |
| [#2993](2993.md) | [Main](https://github.com/AlphaPhone/alpha/pull/2993) | Merged | `199d5eb69d` |
| [#2994](2994.md) | [Wait for the active account before editing a Calendar event from Home](https://github.com/AlphaPhone/alpha/pull/2994) | Merged | `17f7f3a038` |
| [#2995](2995.md) | [Merge develop into main with the current Eliza recovery and Android build fixes](https://github.com/AlphaPhone/alpha/pull/2995) | Merged | `85b0913e4c` |
| [#2996](2996.md) | [Require a fresh update offer after Core disconnects during an install request](https://github.com/AlphaPhone/alpha/pull/2996) | Merged | `5d8dc9a729` |
| [#2997](2997.md) | [Keep a replacement Android sign-in when the owner confirmed the earlier credential](https://github.com/AlphaPhone/alpha/pull/2997) | Merged | `3df3bad934` |
| [#2998](2998.md) | [Bound interactive Slack searches even when only a time window is given](https://github.com/AlphaPhone/alpha/pull/2998) | Merged | `b4c4b00776` |
| [#2999](2999.md) | [Keep unfinished workflow text tied to its input step](https://github.com/AlphaPhone/alpha/pull/2999) | Merged | `dc2a7f2482` |
| [#3000](3000.md) | [Keep phone lookups scoped and Copy tied to the active chat](https://github.com/AlphaPhone/alpha/pull/3000) | Merged | `1be173b44e` |
| [#3001](3001.md) | [Keep phone lookups scoped and finish Settings sign-out after Classic drains](https://github.com/AlphaPhone/alpha/pull/3001) | Merged | `0b33964c31` |
| [#3002](3002.md) | [Explain what Gmail previews can establish about a reply](https://github.com/AlphaPhone/alpha/pull/3002) | Merged | `1c1c3f1680` |
| [#3003](3003.md) | [Bind Calendar, referral, gift and archive actions to their actual controls](https://github.com/AlphaPhone/alpha/pull/3003) | Merged | `2f5fdd6cf0` |
| [#3004](3004.md) | [Bind Calendar and account actions to the controls that commit them](https://github.com/AlphaPhone/alpha/pull/3004) | Merged | `628f1714f0` |
| [#3005](3005.md) | [Keep Vitest agent imports on one Eliza checkout during SDK updates](https://github.com/AlphaPhone/alpha/pull/3005) | Merged | `c79273607c` |
| [#3006](3006.md) | [Share browser test setup for Files and Workflows to fix promotion CI](https://github.com/AlphaPhone/alpha/pull/3006) | Merged | `40cd8f4302` |
| [#3007](3007.md) | [Match app shard inputs to verification and await Calendar phone events](https://github.com/AlphaPhone/alpha/pull/3007) | Merged | `8d8fee9b13` |
| [#3008](3008.md) | [Withhold restored Browser tabs from Alpha until a fresh navigation](https://github.com/AlphaPhone/alpha/pull/3008) | Merged | `56c3cf8f56` |
| [#3009](3009.md) | [Check the active resident after an unanswered agent request](https://github.com/AlphaPhone/alpha/pull/3009) | Merged | `8ef2c618be` |
| [#3010](3010.md) | [Catch outdated agent bundles before matrix QA starts](https://github.com/AlphaPhone/alpha/pull/3010) | Merged | `e0a874bd92` |
| [#3011](3011.md) | [Match the Reminders search test to the bridge readback deadline](https://github.com/AlphaPhone/alpha/pull/3011) | Merged | `ed1d19e241` |
| [#3012](3012.md) | [Verify Slackbot reads and guide timer requests from Home](https://github.com/AlphaPhone/alpha/pull/3012) | Merged | `cc637902e8` |
| [#3013](3013.md) | [Integrate #3012 and require an incoming Slackbot message before summarizing](https://github.com/AlphaPhone/alpha/pull/3013) | Merged | `e515f3548a` |
| [#3014](3014.md) | [Limit direct Slackbot lookups to the requested conversation](https://github.com/AlphaPhone/alpha/pull/3014) | Merged | `27991ed4a5` |
| [#3015](3015.md) | [Keep Drive actions available and bind each write to one phone approval on the updated Eliza SDK](https://github.com/AlphaPhone/alpha/pull/3015) | Merged | `d0856eb893` |
| [#3016](3016.md) | [Keep Drive actions discoverable and bind revocation to the current role](https://github.com/AlphaPhone/alpha/pull/3016) | Merged | `65ec0b92e0` |
| [#3017](3017.md) | [Keep browser exploration and promotion checks within runner capacity](https://github.com/AlphaPhone/alpha/pull/3017) | Open | `d7094dfbaa` |
| [#3018](3018.md) | [feat(cli): rehearse shared website twins with Alpha's pinned browser engine](https://github.com/AlphaPhone/alpha/pull/3018) | Merged | `e715297db7` |
| [#3019](3019.md) | [Handle expired sign-in codes and show when Alpha Cloud is ready after setup](https://github.com/AlphaPhone/alpha/pull/3019) | Closed | `be88cbc156` |
| [#3020](3020.md) | [Exercise contact privacy on real contact turns and restore the Drive review tests](https://github.com/AlphaPhone/alpha/pull/3020) | Merged | `57fefb75bc` |
| [#3021](3021.md) | [Close abandoned sign-in attempts and verify Cloud readiness during setup](https://github.com/AlphaPhone/alpha/pull/3021) | Merged | `d54796b6dc` |
| [#3022](3022.md) | [Finish second-factor sign-in and recheck pending payments in native setup](https://github.com/AlphaPhone/alpha/pull/3022) | Merged | `feb65b7e07` |
| [#3023](3023.md) | [Return Google verification to Welcome when setup is reopened](https://github.com/AlphaPhone/alpha/pull/3023) | Merged | `bbae1e85ba` |
| [#3024](3024.md) | [Keep Google sign-in closed after leaving Welcome while Core connects](https://github.com/AlphaPhone/alpha/pull/3024) | Merged | `7d7fe15807` |
| [#3025](3025.md) | [Keep timed-out Pixel publication tests from resetting the next test’s GitHub fixture](https://github.com/AlphaPhone/alpha/pull/3025) | Merged | `b72b04ec3a` |
| [#3026](3026.md) | [Restore the last confirmed volume and leave audible streams alone](https://github.com/AlphaPhone/alpha/pull/3026) | Merged | `59bc82767b` |
| [#3027](3027.md) | [Protect workflow reviews while an edit or run is pending](https://github.com/AlphaPhone/alpha/pull/3027) | Open | `266d908373` |
| [#3028](3028.md) | [Show current payment status and block repeat code submissions](https://github.com/AlphaPhone/alpha/pull/3028) | Open | `a3c4996e31` |
| [#3029](3029.md) | [Keep legacy Signal identifiers out of contact names](https://github.com/AlphaPhone/alpha/pull/3029) | Open | `2aec6b44bb` |
| [#3030](3030.md) | [Keep the recovery screen available before the main app loads](https://github.com/AlphaPhone/alpha/pull/3030) | Open | `aa394ea289` |
| [#3031](3031.md) | [Exercise current sign-in, billing and Google consent screens in the app](https://github.com/AlphaPhone/alpha/pull/3031) | Open | `18144453b4` |
| [#3032](3032.md) | [Wait for the selected voice transcript before testing Send](https://github.com/AlphaPhone/alpha/pull/3032) | Open | `175889a37a` |
| [#3033](3033.md) | [Protect workflow reviews, account retries, Signal names and transcript recovery](https://github.com/AlphaPhone/alpha/pull/3033) | Open | `a626c94446` |
| [#3034](3034.md) | [Stop delayed Assistant actions after cancellation or scrolling](https://github.com/AlphaPhone/alpha/pull/3034) | Open | `eea1de67ec` |
| [#3035](3035.md) | [Promote the reviewed launcher and Pixel controller for the private v1508 upgrade](https://github.com/AlphaPhone/alpha/pull/3035) | Open | `bba764c9be` |
| [#3036](3036.md) | [Keep Slack channel unread reports scoped to the returned page](https://github.com/AlphaPhone/alpha/pull/3036) | Open | `b0d9230ad8` |
| [#3037](3037.md) | [Keep reviewed workflow renames recoverable after restart and upgrade](https://github.com/AlphaPhone/alpha/pull/3037) | Open | `cb495e138d` |
| [#3039](3039.md) | [Keep the Notes and Cloud checks consistent across release workers](https://github.com/AlphaPhone/alpha/pull/3039) | Open | `6a78b6821e` |
| [#3040](3040.md) | [Wait for the next live microphone turn in voice follow-ups](https://github.com/AlphaPhone/alpha/pull/3040) | Open | `29ba4e8932` |
