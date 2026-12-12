// spec/app/notices/collection.md, "The native digest respects the owner's per-app summary choices"

lemma DigestEdit(saved: seq<string>, app: string, allow: bool)
  requires app != ""
  ensures digestExclusionsAfter(saved, app, true, true, true, allow) ==
    (if allow then ProofLib.Filter((set_x: string) => !((set_x in [app])), saved)
     else saved + ProofLib.Filter((set_x: string) => !((set_x in saved)), [app]))
{
}

lemma DigestMember(saved: seq<string>, app: string, allow: bool, item: string)
  requires app != ""
  ensures (item in digestExclusionsAfter(saved, app, true, true, true, allow)) ==
    (if item == app then !allow else item in saved)
{
  DigestEdit(saved, app, allow);
  if allow {
    ProofLib.FilterMember((set_x: string) => !((set_x in [app])), saved, item);
  } else {
    ProofLib.FilterMember((set_x: string) => !((set_x in saved)), [app], item);
  }
}

lemma lawDigestEditsPreserveOtherApps_ensures(saved: seq<string>, app: string, other: string, summariesOn: bool, offered: bool, stored: bool, allow: bool)
  ensures (lawDigestEditsPreserveOtherApps(saved, app, other, summariesOn, offered, stored, allow) == true)
{
  if summariesOn && offered && stored && app != "" {
    DigestMember(saved, app, allow, other);
  }
}

lemma lawDigestChangesNeedAnEditableSavedChoice_ensures(saved: seq<string>, app: string, summariesOn: bool, offered: bool, stored: bool, allow: bool)
  ensures (lawDigestChangesNeedAnEditableSavedChoice(saved, app, summariesOn, offered, stored, allow) == true)
{
  if summariesOn && offered && stored && app != "" {
    DigestMember(saved, app, allow, app);
  }
}
