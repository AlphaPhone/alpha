// spec/app/control/index.md, "The kill-switch and takeover pause halt immediately, and every dispatched effect honors exact live snapshot, reconciliation, takeover, dual-mode, lease, and screen safety"
lemma killSwitch_ensures(c: ControlState, by_: Actor)
  ensures (inv(c) ==> canKillSwitch(c, by_) ==> alwaysNoActionOnProtectedScreen(killSwitch(c, by_).state))
  ensures (inv(c) ==> canKillSwitch(c, by_) ==> alwaysBlockedPackagesProtected(killSwitch(c, by_).state))
  ensures (inv(c) ==> canKillSwitch(c, by_) ==> alwaysNoStaleSnapshotActuation(killSwitch(c, by_).state))
  ensures (inv(c) ==> canKillSwitch(c, by_) ==> alwaysLeaseBounded(killSwitch(c, by_).state))
  ensures (inv(c) ==> canKillSwitch(c, by_) ==> stepKillSwitchHaltsImmediately(c, "killSwitch", killSwitch(c, by_).state, killSwitch(c, by_).out))
{
  if inv(c) && canKillSwitch(c, by_) {
    var m := killSwitch(c, by_);
    assert m.out[0] in m.out;
  }
}

lemma pauseForTakeover_ensures(c: ControlState, reason: TakeoverReason, by_: Actor)
  ensures (inv(c) ==> canPauseForTakeover(c, reason, by_) ==> alwaysNoActionOnProtectedScreen(pauseForTakeover(c, reason, by_).state))
  ensures (inv(c) ==> canPauseForTakeover(c, reason, by_) ==> alwaysBlockedPackagesProtected(pauseForTakeover(c, reason, by_).state))
  ensures (inv(c) ==> canPauseForTakeover(c, reason, by_) ==> alwaysNoStaleSnapshotActuation(pauseForTakeover(c, reason, by_).state))
  ensures (inv(c) ==> canPauseForTakeover(c, reason, by_) ==> alwaysLeaseBounded(pauseForTakeover(c, reason, by_).state))
  ensures (inv(c) ==> canPauseForTakeover(c, reason, by_) ==> stepKillSwitchHaltsImmediately(c, "pauseForTakeover", pauseForTakeover(c, reason, by_).state, pauseForTakeover(c, reason, by_).out))
{
  if inv(c) && canPauseForTakeover(c, reason, by_) {
    var m := pauseForTakeover(c, reason, by_);
    assert m.out[0] in m.out;
  }
}
