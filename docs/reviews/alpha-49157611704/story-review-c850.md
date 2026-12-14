# Home and Maps story review at `c85071af18`

**Recommend acceptance.** No blocking discrepancy found in `2942fe33f2..c85071af18`. Reviewed both changed spec files, implementation and test sources. The spec whitespace check passed. No tests, captures or proofs were run for this review.

## Classic Home

`spec/app/home/index.md` adds the empty-home entry point and its exact press confirmation. The additional Quint clause in `lawTheAgentChangesNothingOnHome` follows from the existing owner-only `canBeginEditing` guard. Entering edit mode preserves the saved tiles.

`HomeScreen.tsx` offers Edit Home for an empty, loaded grid with an admitted callback. Tap and hold share the transition in `Home.tsx` and `home.vibe:187–214`, which rechecks the route, layer and frame. Screen controls require an exact current Home label and visit. A receipt checks the same live mount, the old button leaving, the edit bar appearing outside an inert subtree and a still-empty mounted order.

`home.test.tsx:187–238` covers disappearance of the only installed tile, tap, repeated holds, Back, a confirmed control press, adding Notes and restoring the original app in order. The `empty-home` capture tests empty persistence across restart and adding Notes across another restart. `home-prototype.test.ts` exercises removal and recovery. The new receipt test exercises the DOM control directly. Exact spoken-command matching relies on the shared screen-control path.

## Maps

`spec/app/maps/connection.md` corrects three owner-facing strings and rounding. The Quint wait and request rules are unchanged. `maps.vibe` converts retry and reset timestamps to seconds. `Maps.tsx:166–175` rounds held seconds up to minutes or days, and uses the generic retry-later wording for unnamed waits.

`maps.test.tsx:1100–1122,1372–1379` checks all three messages, suppression and expiry. The updated `waitNamed` capture expects 2m for a 120-second response. Its server uses wall time in `test/fakes/serve.ts`. The unit test permits 2m or 3m around its separate simulated clock boundary.
