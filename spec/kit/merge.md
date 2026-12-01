# Merge

Records that the phone and the resident agent both change, such as Clock's
alarms and timers: when both sides hold one, the newer revision wins, and a
deletion is remembered so a record deleted on one side never comes back
from the other.

## Story: Keep one copy of what both sides change

> As the owner, I want an alarm I change on the phone and one I change by
> asking Alpha to end up the same on both, and one I deleted to stay deleted.

### A record with a higher revision, or the same revision changed later or at the same time, replaces the one kept

```quint
type Stamp = { revision: int, updatedAtMs: int }

pure def supersedes(incoming: Stamp, kept: Stamp): bool =
  incoming.revision > kept.revision
    or (incoming.revision == kept.revision and incoming.updatedAtMs >= kept.updatedAtMs)

pure val aValues = Set({ revision: 1, updatedAtMs: 5 }, { revision: 1, updatedAtMs: 9 }, { revision: 2, updatedAtMs: 5 })
pure val bValues = aValues

pure def lawOneOfTwoStampsSupersedes(a: Stamp, b: Stamp): bool = supersedes(a, b) or supersedes(b, a)
```

### Deletions are remembered once each, newest last, and only the newest 128

A side that merges what the other remembers keeps what it remembered first,
adds what is new to it after, and lets the oldest go past 128, so what
every change carries stays small.

```quint
pure val maxTombstones = 128

type Counted = { at: int, ids: List[str] }

pure def remembered(mine: List[str], theirs: List[str]): List[str] =
  val once = mine.concat(theirs).foldl(List(), (acc, id) => if (acc.includes(id)) acc else acc.append(id))
  val drop = once.length() - maxTombstones
  val counted: Counted = { at: 0, ids: List() }
  once.foldl(counted, (acc, id) => { at: acc.at + 1, ids: if (acc.at >= drop) acc.ids.append(id) else acc.ids }).ids

pure val mineValues = Set(List(), List("alarm-1"), List("alarm-1", "timer-2"))
pure val theirsValues = Set(List(), List("alarm-1"), List("alarm-3", "alarm-1"))

pure def lawRememberedIsBoundedAndUnique(mine: List[str], theirs: List[str]): bool =
  val ids = remembered(mine, theirs)
  ids.length() <= maxTombstones and ids.every(id => ids.select(other => other == id).length() == 1)
```
