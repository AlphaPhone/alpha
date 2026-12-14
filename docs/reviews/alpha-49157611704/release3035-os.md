# [Alpha #3035](https://github.com/AlphaPhone/alpha/pull/3035) · Pixel release readiness

**Hold promotion until the OS pause is verified.** Reviewed 3ee18dad6e..bba764c9be. The PR requires green hosted checks on the fixed snapshot and green develop. Keep this head separate from newer SDK changes. Main promotion includes automatic production changes beyond the private hardware drill.

## Before merging

Follow docs/development.md:595–622. For each path resolve its numeric ID in AlphaPhone/alpha, record the current state, disable by ID, and verify exact path and state disabled_manually. Leave any already paused workflow paused. Do not disable launcher release, CI or the reusable compute and sign jobs. The values below are proposed final ineligible run numbers from infra/pixel-release/main.tf:65–70, not observed GitHub state.

| Workflow | Last legacy run | First eligible run |
| --- | ---: | ---: |
| release-pixel.yml | 53 | 54 |
| pixel-host.yml | 36 | 37 |
| release-os-ota-signing.yml | 14 | 15 |
| release-os-ota-publish.yml | 9 | 10 |

Operator sequence per workflow, with file set to its basename. Record the IDs and readbacks. If any command fails, keep the OS pause in place and resolve the failure before promotion.

```bash
repo=AlphaPhone/alpha
id=$(gh api "repos/$repo/actions/workflows/$file" --jq '.id')
gh api "repos/$repo/actions/workflows/$id" --jq '[.id,.path,.state]'
gh workflow disable "$id" --repo "$repo"
gh api "repos/$repo/actions/workflows/$id" |
  jq -e --arg file "$file" '.path == (".github/workflows/" + $file) and .state == "disabled_manually"'
gh api --paginate --slurp "repos/$repo/actions/workflows/$id/runs?per_page=100" |
  jq '[.[].workflow_runs[]] | {latest: (map(.run_number) | max), pending: [.[] | select(.status != "completed") | {id,run_number,run_attempt,status}]}'
```

Inspect waiting, queued, running and retry attempts and Pixel guest service-account workers. Cancel outstanding OS work, confirm cleanup and let issued credentials expire. Recheck all four maximum run numbers across all refs after draining. Reruns retain the caller's run number. Any newer run needs a revised reviewed floor before proceeding. Host rises from 31 to 36. The package.json 0.4.7 → 0.4.8 change matches pixel-host.yml:4–17, so merging first could start another host bake and invalidate this floor.

## Identity and restart

Keep the OS pause throughout the change. Use the existing Pixel Terraform backend and review a saved plan (docs/development.md:565–594). The separately administered app release identity must match the plan output legacy_pilot_cutoff.current. Apply only its required condition to that provider and read it back exactly. Apply and verify the Pixel build, host, publication and signer conditions plus the signer binding. Confirm the owner-baked image for ecc265418ba199a34a5996faace2b151abf27ad4, including source disk provenance, exact selfLink and numeric ID against PIXEL_SIGNER_IMAGE and PIXEL_SIGNER_IMAGE_ID in the main-only release environment. A missing enrollment requires a separate owner bake. Neither merging nor a green CI run applies infrastructure. Resume the four paused workflows by ID only when the reviewed controllers are on main and every readback matches. Use fresh runs.

The signer pin in pixel-compute.yml:158 resolves to a local Git commit. Both the signer and snapshot pin Eliza 6286eaff0007673bd19c5d18a800c784917beec2. The retained bridge policy, signing files and Pixel policy inputs agree. The Android concurrency change separates default-branch push retries. The native-suite test tightens fallback permission classification.

## Automatic consequences and private signing

- Main push matches cloud-deploy.yml (staging then production) and site-deploy.yml (production Pages). release.yml reserves a launcher version. Successful main CI and Android trigger cut, prepare, signed delivery and publication of the stable launcher. These remain independent of the OS pause.
- The post-publication queue checks whether apps/app/aosp/pixel10a-enrollment.json ever existed on main, including deleted versions. No history was present on the reviewed snapshot in the non-shallow checkout. Recheck actual main before relying on this hold. With no enrollment history it reports the OS hold. Otherwise it attempts release-pixel and can fail while that workflow is disabled, after the launcher has already published (scripts/ci/app_update_producer.py:501–527).
- The private incremental requires a separate authorized, fresh main dispatch of release-pixel.yml with purpose=release, legacy_ota=original-v1508-v1532, native_ui=false and empty publish_run, delivery_run, os_ci_run, os_ci_attempt and suite_run. The pinned signer requires successful main push CI on that exact SHA. The private lane skips a new full image and public OS publication. The default legacy_ota=none selects the regular path. Verify the alpha-pixel-historical-signing/v1 receipt, original archive generations and digests, incremental and partition evidence, and the full handset source fingerprint before any separately authorized drill.

Static review only. The scoped whitespace check passed. No live workflow states, permissions, worker cleanup, Terraform changes, credentials, hosted results, packages, deployments or physical-device behavior were verified or changed.
