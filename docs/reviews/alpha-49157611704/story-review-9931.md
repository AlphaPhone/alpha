# Alpha story review at 9931189ffc

**Recommend acceptance.** I found no blocker in the three spec changes from `eb946292b5` through `9931189ffc`. All three change prose only. The existing Quint models cover the underlying transitions. The UI and native client enforce the narrower rules for which actions Ask Alpha can see.

- **Privacy.** The Settings model assigns Permissions, Inbox and Calendar to Privacy. `Settings.tsx` limits these actions to an ordinary standalone visit, checks the destination, and restores the opening row on Back. `SettingsPrivacyPage.tsx` and `ThinNotesObservation.java` expose navigation labels only. The hit-test browser cases cover stale and clipped rows, focus restoration and no sharing or account writes.
- **Maps.** The Maps model allows resizing Search on screen and changes only the sheet. `Maps.tsx` exposes the next resize label for the current standalone search, binds it to the search visit, and checks the settled size. The hit-test cases cover all three sizes and invalidate an earlier offer after a search edit.
- **Workflow details.** The Workflows listing model's `closePlace` retains the owner and filters. `History.tsx` and `Workflows.tsx` limit Back to idle details and check the selected version, live list, snapshots and destination. The browser test covers return to the list and rejection during rename.
- **Heading without controls.** `AlphaOverlayChatClient.java` distinguishes an explicitly empty controls array with a public heading from a missing or stale offer. It rechecks the signed app and current visit before a local control-unavailable reply. The owned-screen readiness test covers reading the heading and refusing the named action locally. This is consistent with the assistant model's restrictions on stale and withheld views.

Source review only. I did not run tests, proofs or acceptance, or edit the repository.
