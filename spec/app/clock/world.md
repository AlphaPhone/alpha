# World Clock

Pinned world cities, kept unique and ordered, with add, remove, reorder, and
sync with the resident agent.

## Story: Track times around the world

> As the owner, I want to add cities to my World Clock, reorder them, and
> remove them without duplicates.

In standalone Clock, **Add city** opens the picker from the empty World
tab or a tab with pinned cities. Ask Alpha presses once and waits up to
four seconds for that opening's sheet, empty search and city catalog.
A replaced picker, an edited search or a change to the pinned order
cannot confirm the press. Without confirmation the result stays uncertain.
Ask Alpha can press Clear beside a settled city query.
The same open picker shows the empty search and full city catalog again.
The Add city sheet has a Close add city button for returning to World Clock.
In Launcher and the standalone Clock, Ask Alpha can press it on the current
picker after the search settles. An earlier request cannot dismiss a picker
whose search or pinned city order changed while the request was pending.
Closing drops the search and leaves the same World Clock and pinned city order
in view.

### World Clock keeps an ordered list of unique positive city ids up to twenty-four

```quint
type WorldClock = { cities: List[int] }

pure val maxCities = 24
pure val initial: WorldClock = { cities: List() }

pure def uniqueCities(cities: List[int]): bool =
  cities.every(c => cities.select(other => other == c).length() == 1)

pure val cityIdValues = Set(1, 2, 3)
pure val ontoValues = Set(1, 2, 3)
pure val syncedValues = Set(List(), List(1, 2), List(3, 1))
```

### Adding a city appends it once while under the limit

In the renderer, Ask Alpha can press **Add city in result position N**
for a fully visible, enabled city result once the picker shows the search.
The position counts all results, including already pinned cities.
In standalone Clock the offer carries the position and leaves the search
text and city details on the phone. A request expires when its picker,
query, visible row or pinned order changes. Confirmation waits for the
same World Clock to return and show the newly appended city.

```quint
pure val weight_addCity = 4

pure def canAddCity(s: WorldClock, cityId: int): bool =
  cityId > 0 and not(s.cities.includes(cityId)) and s.cities.length() < maxCities

pure def addCity(s: WorldClock, cityId: int): WorldClock =
  { cities: s.cities.append(cityId) }
```

### Removing a city drops it from the list

In the renderer, Ask Alpha can request **Remove** from the current
pinned city's menu.
The standalone menu shows the label without a direct action handle. The
owner's local review names the city. Approval applies once to the same
menu, card and ordered list. Confirmation waits for the same World Clock
to show the remaining cards in order, or the empty state when none remain.

```quint
pure def canRemoveCity(s: WorldClock, cityId: int): bool = s.cities.includes(cityId)

pure def removeCity(s: WorldClock, cityId: int): WorldClock =
  { cities: s.cities.select(c => c != cityId) }
```

### Moving a city places it immediately before or after another pinned city without changing the set of cities

In the renderer, Ask Alpha can open the options of a fully visible
pinned card. Standalone Clock names each opener **City options in
position N** and describes the
open menu without the city name. **Move up** and **Move down** are offered
when the matching neighbor exists. A move expires when the menu visit or
pinned order changes. Confirmation waits for the same World Clock to show
the same city cards in the new order after the menu closes. Launcher
checks that result while the same Ask Alpha turn remains current.

```quint
pure def placedCity(cities: List[int], cityId: int, onto: int, behind: bool): List[int] =
  cities.foldl(List(), (acc, c) => acc.concat(
    if (c == cityId) List()
    else if (c == onto) (if (behind) List(c, cityId) else List(cityId, c))
    else List(c)))

pure def canMoveCity(s: WorldClock, cityId: int, onto: int): bool =
  cityId != onto and s.cities.includes(cityId) and s.cities.includes(onto)

pure def moveCity(s: WorldClock, cityId: int, onto: int, behind: bool): WorldClock =
  { cities: placedCity(s.cities, cityId, onto, behind) }

pure def stepMovePreservesSet(before: WorldClock, via: str, after: WorldClock): bool =
  via == "moveCity" implies (
    after.cities.every(c => before.cities.includes(c))
    and before.cities.every(c => after.cities.includes(c)))
```

### Syncing from the resident agent admits only valid, unique, bounded city lists

Unrelated changes leave the resident city list alone. When replacing
the list the phone supplies the snapshot version it read. If another
write has changed that version, the agent refuses the whole update.
The phone keeps its edits for reconciliation with a fresh snapshot.
A city outside the renderer’s catalog stays with the agent. Sharing a
time zone does not make it the same city. A removal on either side
must survive an unrelated addition on the other.

```quint
pure def canApplySync(s: WorldClock, synced: List[int]): bool =
  synced.length() <= maxCities and synced.every(c => c > 0) and uniqueCities(synced)

pure def applySync(s: WorldClock, synced: List[int]): WorldClock = { cities: synced }
```

### Reopening after a restart keeps the pinned cities as they were

```quint
pure def reopen(s: WorldClock): WorldClock = s
```

### Cities stay positive, unique, and bounded, and multiple cities and reordering are reachable

```quint
pure def alwaysCitiesUnique(s: WorldClock): bool = uniqueCities(s.cities)

pure def alwaysCitiesBounded(s: WorldClock): bool = s.cities.length() <= maxCities

pure def alwaysValidCityIds(s: WorldClock): bool = s.cities.every(c => c > 0)

pure def sometimesMultipleCities(s: WorldClock): bool = s.cities.length() >= 2

pure def sometimesReordered(s: WorldClock): bool = s.cities.length() >= 2 and s.cities.nthOr(0, 0) > s.cities.nthOr(1, 0)
```
