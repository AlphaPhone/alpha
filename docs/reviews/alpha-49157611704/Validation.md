# Validation history

All 30 reviewed source heads are ancestors of [the merge on develop](https://github.com/AlphaPhone/alpha/commit/8a9ca089a17ea6735199565ad37d34f25ed23a40). GitHub recorded each PR as merged. Four stacked drafts were retargeted to develop before the merge. [The follow-up](https://github.com/AlphaPhone/alpha/pull/2989) merged at [15391bc818](https://github.com/AlphaPhone/alpha/commit/15391bc8186738c090347a884740661d7a8c4d6e) with source isolation, Settings visit checks, loopback provider tests, and fixes to test timing.

The [build and unit job](https://github.com/AlphaPhone/alpha/actions/runs/49187085864/job/151313266073) passed at 48e2e23f18. All six Node and four browser shards also passed at that revision. [App shard 3](https://github.com/AlphaPhone/alpha/actions/runs/49192251515/job/151330111461) and the [native suite](https://github.com/AlphaPhone/alpha/actions/runs/49192251560/job/151330018358) passed at b7c1ef5e91. The merge cancelled the unfinished PR jobs. The [develop run](https://github.com/AlphaPhone/alpha/actions/runs/49195056712) covers the merged revision. The signed ledger in 366da206e4 matches the snapshot at 30c55cf2b5. Later changes require another acceptance run.

The integrated build passed all nine tasks. The previously failing app shard passed 778 cases locally, including 52 image tests. Additional passes include 140 Maps, Photos and preview cases, 21 Chromium dock cases, 65 QA and CI tooling cases, 27 emulator cases, 12 decision-routing tests and eight Slack tests.

Android validation includes 1,929 native app tests, 225 bridge tests, 1,020 Core tests, 181 Settings cases and 43 release and OTA fixture tests. The launcher run recorded 937 passes and 83 variant skips. These runs overlap. A JVM crash required excluding JIT compilation of one Robolectric method on the local Core run. The corrected cancellation checks passed on the launcher and Core.

The 656 stories have trace links. All 90 selected Android test files produced JUnit reports with 563 passes and no skips. The emulator audit covers 22 service groups. None were verified against live providers in this run. The owner control upgrade stays hidden because the candidate Eliza revision has not reached upstream develop. No signed upgrade or physical-device acceptance was performed.

Updated verification after 15391bc818. All nine build tasks passed. JavaScript lint, CSS lint and analysis passed after generating Studio declarations and retrying one stalled Knip parser. There were no duplicate blocks or circular imports. The dependency scanner emitted 28 warnings. The Settings response regression suite passed all 92 account cases.

On b7c1ef5e91, 224 models, 219 simulations, 219 replays and 221 proof groups passed, including 6,395 obligations in the main Maps module. The app and site exploratory runs found no property failure, and 78 prototype links passed. A seven-minute agent test timeout prevented sign-off on that run. The follow-up section records its correction.

All three job types reported in the eleven original failures also passed together at e8cce2af6c8b in [#2990](https://github.com/AlphaPhone/alpha/pull/2990). The [build](https://github.com/AlphaPhone/alpha/actions/runs/49206680758) and the ten app shards passed on the main merge too. Both the [Android build](https://github.com/AlphaPhone/alpha/actions/runs/49206680817) and [resident build](https://github.com/AlphaPhone/alpha/actions/runs/49206680841) passed on main. [Cloud staging and production](https://github.com/AlphaPhone/alpha/actions/runs/49206680770) succeeded.

The new Account and Android host checks on 23e9740b36 passed all 110 cases. The Android clipboard and guard tests passed 156 Core and 121 IPC checks with no skips. The IPC result was reused. Ten targeted prototype checks passed on the later #3004 integration, and QA trace found all 656 stories linked with no trace problems.

Both build checkouts completed all nine tasks on Eliza 6286eaff0007. The 91 focused agent tests passed after the SDK cache fix. The broader app run passed 279 out of 280. After Android Settings reopened Calendar, the phone event had not appeared at the first assertion. The isolated case passed again in 3.2 seconds with unchanged assertions. Two scan stories passed the warm-up for the full QA run at ff92ecef45.

After the Calendar read synchronization in #3007, all 123 Calendar tests passed on Eliza 6286eaff0007. Account, Account Overview and Settings passed 157 cases in the prior broader run. The latest development changes since the pinned QA run affect three specification files. They are recorded separately in the follow-up review.

GitHub attributed [#2990](https://github.com/AlphaPhone/alpha/pull/2990) to lalalune while verification was still running. This task did not issue that merge. The PR never met the requested green check before the merge. On main the runner disconnected, then the [second attempt](https://github.com/AlphaPhone/alpha/actions/runs/49206680758/job/151423643500) was cancelled. The launcher version reservation succeeded, but no signed launcher was published by that workflow.

At [63a5022e7f](https://github.com/AlphaPhone/alpha/commit/63a5022e7fcc617aba8b77b6f839592d77abae76), a parallel effort recorded all 20 remaining reviews on the exact specifications at ff92ecef45. The review check passed for all 224 documents. The release at 8855f0b4e9 has that same spec tree and ledger. I stopped my overlapping acceptance run after verifying this match.

On ff92ecef45, two warm-up stories and 643 of 654 additional stories passed. The 11 outstanding results include a missing Workflows story reference since repaired, a seven-minute device proposal timeout, and browser interaction failures. These are local results. They are separate from the passing ten hosted app shards at 708f9f70c6.

After that release snapshot, all 85 Android Browser tests passed with the owner guard in #3008. The resident transport change in #3009 passed 109 Account tests, six Platform tests, focused lint and app typechecking.

[Draft #3010](https://github.com/AlphaPhone/alpha/pull/3010) also merged. All 24 CLI QA tests passed on its merge commit. [The next direct change](https://github.com/AlphaPhone/alpha/commit/6c0c5a8de9d74db08e53b6b9e87246019b85ff54) qualifies incomplete Slack counts, bounds status snapshots and records imported Workflows drafts.

The first full local recheck after the approval commit exceeded the batch runner’s five-minute process limit in 644 story records. All 644 failures had that timeout note. The rerun grants the runner more startup time without increasing individual test deadlines.

After regenerating the Android host with the pinned SDK, the 85 native Browser checks passed on the #3008 merge and the two Android hosts passed 15 additional checks apiece. All nine build tasks passed for the #3013 integration. Both the app and CLI checks reported in #3012 were run against local fixtures.

Browser story QA passed for “Ask Alpha about the page” on the #3008 merge. This links app behavior to the Android checks. It does not establish live device acceptance.

The [fresh Node job](https://github.com/AlphaPhone/alpha/actions/runs/49240647437/job/151493545582) passed all four offline resident tests with their original deadlines in 135.6 seconds. The Workflows and Slack changes after #3013 have a separate review. Slack now refuses unauthenticated sender labels, and the pinned client omits the two IDs needed to confirm a Slackbot summary.

The rerun on 63a5022e7f with experimental conversation batching recorded 81 passes and 563 failures, with another 12 stories outside that rerun. Vitest did not report execution for 448 and reported no assertions for 105. Seven others timed out, two raised Effect errors and one could not reach local Cloud. This result does not validate the release. The local experiment has been removed from both checkouts.

The [regular build and unit job](https://github.com/AlphaPhone/alpha/actions/runs/49240657650/job/151486330316), [app shard 3](https://github.com/AlphaPhone/alpha/actions/runs/49240657650/job/151486330019) and [native suite](https://github.com/AlphaPhone/alpha/actions/runs/49240657459/job/151486312286) passed together on the release candidate ecc265418b. They cover all job types in the eleven reported failures.

The Workflows story passed across the browser hit tests and app Workflows tests on ecc265418b. [#3014](https://github.com/AlphaPhone/alpha/pull/3014) subsequently merged into develop with the direct Slackbot guard and all 11 local Slack tests passing.

The [fresh check for #2995](https://github.com/AlphaPhone/alpha/actions/runs/49266016891) passed all 31 jobs. Regular and Android CI were green before the merge. [Cloud staging and production](https://github.com/AlphaPhone/alpha/actions/runs/49285930089) passed on the identical merged tree. See the release review for separate launcher and Pixel results.

On the develop line, 24 focused agent tests and 214 Android Settings tests passed on the Drive and sign-in integrations respectively. The additional story review covers the later changes.

On an overloaded Mac the broader story rerun on ecc265418b recorded one pass and 562 failures out of 563 selected stories. Vitest did not execute 450 files or story associations and returned no executed tests for 103 more. Nine records included timeouts and a notification assertion. The separate Mac acceptance attempt on a2d7bacc23 stopped without signing after timeouts and terminated test processes. These incomplete runs are separate from the green hosted release checks.

[Resident Android](https://github.com/AlphaPhone/alpha/actions/runs/49285930094) and [Android foundation](https://github.com/AlphaPhone/alpha/actions/runs/49285929626) passed on 3ee18dad6e. A second [Pixel host attempt](https://github.com/AlphaPhone/alpha/actions/runs/49285929779/attempts/2) passed disk allocation after the earlier quota failure.

The remote acceptance receipt records the passing integrated run on 2649d3b388. The generated lock contains zero unproved items. The Settings test results include all 220 passing tests on the Google reconnect revision. The separate network and Android service fixtures use controlled local responses.

The release QA record covers all 656 stories on 3ee18dad6e. The first remote run passed 520. All 136 Android failures came from an unset SDK path. With the SDK selected, 511 stories had valid cached results and all 145 selected for rerun passed across 239 test files. No physical handset or live Slack account was used.

[The #3021 merge](https://github.com/AlphaPhone/alpha/commit/f479da39d765f56de9d2cee4b4321da4c833eec3) preserved the contributions from the superseded #3019 and the later #3022, #3023, #3024 and #3026. The three Android jobs passed. GitHub cancelled the in-progress PR verifier when I merged and superseded the develop run when a new commit landed.

The second acceptance run passed at 848e583055. That verified tree covers #3021, #3016 and develop through 34d3ef4c25. The [newer integration](https://github.com/AlphaPhone/alpha/pull/3027) also includes the new menu guard. All 135 IPC tests passed on the combined Android sources.

[Main CI](https://github.com/AlphaPhone/alpha/actions/runs/49285929524/attempts/2) and [Pixel host](https://github.com/AlphaPhone/alpha/actions/runs/49285929779/attempts/2) passed on their second attempts. The launcher cut and preparation stages passed. The [#3016 merge](https://github.com/AlphaPhone/alpha/commit/2942fe33f25e1c29ad6264f8ae2cfc3d105b5584) includes #3015 and #3025. Its earlier PR verifier reported only pending reviews. Develop adopted an owner-only workflow history rule after the combined acceptance, so the integration keeps that policy and requests sign-off on the current stories.

The latest [#3033 acceptance](accept-ef9e.txt) passed on ef9e71e86a. I pushed the generated review record as a626c94446. No unproved items were added. At ef9e71e86a typechecking and targeted lint passed, plus 353 node and 15 Workflows browser tests. The plan-states capture still timed out. The earlier hosted failures and the new check requirements are documented under #3033. No new release was merged as part of this handoff.

[Launcher publication](https://github.com/AlphaPhone/alpha/actions/runs/49327278454/job/151807695672) passed on the #2995 release. The Pixel queue and the #3035 controller promotion remain separate. No physical-device test ran as part of this review.
