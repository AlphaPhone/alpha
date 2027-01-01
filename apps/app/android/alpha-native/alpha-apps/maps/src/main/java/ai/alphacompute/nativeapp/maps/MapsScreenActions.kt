package ai.alphacompute.nativeapp.maps

import ai.alphacompute.nativeapp.common.screen.DrawnSearchPill
import ai.alphacompute.nativeapp.common.screen.SCREEN_CONTROL_LIMIT
import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenSurface
import ai.alphacompute.nativeapp.common.screen.containsScreenRow
import ai.alphacompute.nativeapp.common.screen.screenRowPositions
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job

internal const val MAPS_SEARCH_LABEL = "Search"

internal sealed interface MapsPlacement {
    data object Canvas : MapsPlacement
    data object ResultsViewport : MapsPlacement
    data object Top : MapsPlacement
    data object Bottom : MapsPlacement

    sealed interface Target : MapsPlacement

    enum class Button(val label: String) : Target {
        OPEN_SEARCH("Search Maps"),
        DISMISS_STATUS("Dismiss"),
        CLOSE_RESULTS("Close results"),
        CLOSE_PLACE("Close place detail"),
        RENAME("Rename"),
        CLOSE_SAVED("Close saved places"),
        CLOSE_DIRECTIONS("Close directions"),
    }

    enum class Resize(val label: String) : Target {
        PEEK("Lower the search"), HALF("Show half the search"), FULL("Raise the search");

        val next get() = entries[(ordinal + 1) % entries.size]
    }

    enum class Category(val label: String, val query: String) : Target {
        COFFEE("Coffee", "coffee"), FOOD("Food", "food"), GAS("Gas", "gas station"),
        PHARMACY("Pharmacy", "pharmacy"), GROCERIES("Groceries", "groceries"), GYM("Gym", "gym"),
    }

    data class Recenter(val canvas: Any, val centered: MapsLocationFix?, val precise: Boolean? = null) : Target
    data class Credits(val plane: Any) : Target
    data class CloseCredits(val panel: MapsCredits) : Target

    enum class Name(val label: String) : Target {
        FIELD("Place name"),
        CANCEL("Cancel"),
    }

    data class Result(val position: Int, val id: String) : Target
    enum class SavedList : MapsPlacement {
        CHIPS, SHEET;

        fun shows(row: Rect, viewport: Rect?, top: Rect?, bottom: Rect?, rowBottom: Float): Boolean {
            if (top == null || bottom == null || viewport?.containsScreenRow(row, rowBottom) != true) return false
            return when (this) {
                CHIPS -> top.containsScreenRow(row, bottom.top)
                SHEET -> row.top >= top.bottom && bottom.containsScreenRow(row, rowBottom)
            }
        }
    }

    data class Saved(val list: SavedList, val position: Int, val id: String) : Target
}

internal class MapsPlacements(private val changed: () -> Unit) {
    private data class Placed(val visit: Any, val coordinates: LayoutCoordinates, val current: () -> Boolean)
    private val placed = mutableMapOf<MapsPlacement, Placed>()
    var drawnName: MapsNameEdit? = null
        private set

    fun nameDrawn(edit: MapsNameEdit, visible: Boolean) {
        if (visible == (drawnName === edit)) return
        drawnName = edit.takeIf { visible }
        changed()
    }

    fun report(key: MapsPlacement, visit: Any, coordinates: LayoutCoordinates?, current: () -> Boolean = { true }) {
        if (coordinates != null) {
            placed[key] = Placed(visit, coordinates, current)
        } else if (placed[key]?.visit === visit) {
            placed.remove(key)
        } else {
            return
        }
        changed()
    }

    fun searchVisible(): Boolean {
        val top = visibleBounds(MapsPlacement.Top) ?: return false
        val bottom = visibleBounds(MapsPlacement.Bottom)
        return bottom == null || bottom.top >= top.bottom
    }

    fun visibleTargets(rowBottom: Float): Map<MapsPlacement.Target, Any> {
        val viewport = visibleBounds(MapsPlacement.ResultsViewport)
        val top = visibleBounds(MapsPlacement.Top)
        val bottom = visibleBounds(MapsPlacement.Bottom)
        return placed.keys.filterIsInstance<MapsPlacement.Target>().filter { target ->
            val item = placed.getValue(target)
            val coordinates = item.coordinates
            if (!coordinates.isAttached || !item.current()) return@filter false
            val bounds = coordinates.boundsInWindow()
            if (bounds.isEmpty || bounds.width + 1 < coordinates.size.width || bounds.height + 1 < coordinates.size.height) return@filter false
            if (target is MapsPlacement.Saved) {
                return@filter target.list.shows(bounds, visibleBounds(target.list), top, bottom, rowBottom)
            }
            if (target == MapsPlacement.Button.DISMISS_STATUS) {
                return@filter top != null && bottom != null && top.containsScreenRow(bounds, minOf(rowBottom, bottom.top))
            }
            (target is MapsPlacement.Name || target is MapsPlacement.CloseCredits ||
                target == MapsPlacement.Button.OPEN_SEARCH || top == null || bounds.top >= top.bottom) &&
                (target !is MapsPlacement.Category && target !is MapsPlacement.Resize &&
                    target !is MapsPlacement.Credits || bounds.bottom <= rowBottom) &&
                (target != MapsPlacement.Button.RENAME || bounds.bottom <= rowBottom) &&
                (target !is MapsPlacement.Recenter || bounds.bottom <= rowBottom &&
                    visibleCenter(visibleBounds(MapsPlacement.Canvas), top, bottom, rowBottom)) &&
                (target !is MapsPlacement.Result || viewport?.containsScreenRow(bounds, rowBottom) == true)
        }.associateWith { placed.getValue(it).visit }
    }

    private fun visibleBounds(key: MapsPlacement): Rect? {
        val coordinates = placed[key]?.coordinates?.takeIf { it.isAttached } ?: return null
        val bounds = coordinates.boundsInWindow()
        if (key == MapsPlacement.Canvas &&
            (bounds.width + 1 < coordinates.size.width || bounds.height + 1 < coordinates.size.height)) return null
        return bounds.takeUnless { it.isEmpty }
    }
}

class MapsScreenFrame internal constructor(
    internal val state: MapsUiState,
    internal val style: MapTileStyle,
    internal val search: DrawnSearchPill<MapsUiState>?,
    internal val targets: Map<MapsPlacement.Target, Any>,
    internal val visit: MapsVisits.Visit?,
    internal val editor: MapsNameEdit?,
    internal val provider: MapsCategoryProvider? = null,
    internal val credits: MapsCredits? = null,
    internal val ordinary: Boolean = true,
)

// spec/app/maps/index.md, ""Use my location" locates once when allowed, asks when it may, and otherwise opens Settings"
internal const val RECENTER_LABEL = "Recenter"
internal const val MAP_DOT_RADIUS = 30f

internal fun visibleCenter(canvas: Rect?, top: Rect?, bottom: Rect?, rowBottom: Float): Boolean =
    canvas != null && top != null && bottom != null && canvas.width >= MAP_DOT_RADIUS * 2 &&
        canvas.center.y - MAP_DOT_RADIUS >= maxOf(canvas.top, top.bottom) &&
        canvas.center.y + MAP_DOT_RADIUS <= minOf(canvas.bottom, bottom.top, rowBottom)

internal class ReviewedRecenter {
    private class Reading(val after: Long, val current: () -> Boolean, val result: CompletableDeferred<MapsUiState?>)
    private var pending: Reading? = null

    suspend fun next(after: Long, current: () -> Boolean): MapsUiState? {
        if (pending != null || !current()) return null
        val request = Reading(after, current, CompletableDeferred(currentCoroutineContext().job))
        pending = request
        return try {
            request.result.await()
        } finally {
            if (pending === request) pending = null
        }
    }

    fun take(captured: Long?, now: Long): CompletableDeferred<MapsUiState?>? {
        val request = pending ?: return null
        if (captured == null || captured <= request.after || captured > now) return null
        pending = null
        if (request.result.isActive && now - request.after <= 3_000_000_000L && runCatching { request.current() }.getOrDefault(false)) return request.result
        request.result.complete(null)
        return null
    }

    fun cancel() {
        val request = pending
        pending = null
        request?.result?.complete(null)
    }
}

internal fun MapsScreenFrame.recenterButton(): MapsPlacement.Recenter? {
    if (!ordinary || visit?.session == null || !state.locationPermissionGranted || !state.emptyMapSearch ||
        search == null || targets.keys.none { it is MapsPlacement.Credits }) return null
    val pane = state.searchPane
    if (pane == null) {
        if (MapsPlacement.Button.OPEN_SEARCH !in targets) return null
    } else if (pane.size != MapsPlacement.Resize.PEEK || MapsPlacement.Resize.HALF !in targets) return null
    return targets.keys.filterIsInstance<MapsPlacement.Recenter>().singleOrNull()?.takeIf { it.precise != null }
}

internal fun MapsScreenFrame.centeredFrom(before: MapsScreenFrame, button: MapsPlacement.Recenter): Boolean {
    val drawn = recenterButton() ?: return false
    return drawn.canvas === button.canvas && drawn.precise == button.precise && drawn.centered != null && drawn.centered === state.userFix &&
        visit === before.visit && style == before.style && state.searchPane === before.state.searchPane &&
        before.search?.let { search?.sameFieldAs(it) } == true && state.cameraFromFix && state.userLocation == state.cameraCenter
}

internal class MapsCredits(val from: MapsScreenFrame, val button: MapsPlacement.Credits)

internal const val MAP_CREDITS = "Map credits"
internal const val CLOSE_MAP_CREDITS = "Close map credits"

// spec/app/maps/index.md, "Saved places open from the map or the search"
internal fun MapsUiState.offersSavedPlace(shown: MapsUiState, entry: SavedPlaceEntry): Boolean =
    !isNavigating && activeSheet == shown.activeSheet && (activeSheet == MapsSheet.NONE || activeSheet == MapsSheet.SAVED_PLACES) &&
        cloudSurface === shown.cloudSurface && searchPane === shown.searchPane && savedPlaces === shown.savedPlaces &&
        savedPlaces.any { it === entry }

// spec/app/maps/index.md, "A saved place is renamed in a name field the owner opens on its card"
internal class MapsNameEdit(
    private val visit: MapsVisits.Visit,
    val place: MapPlace,
    private val saved: SavedPlaceEntry?,
    val text: String = saved?.name ?: place.name,
) {
    fun edited(value: String) = MapsNameEdit(visit, place, saved, value)

    fun matches(current: MapsVisits.Visit, state: MapsUiState): Boolean =
        visit === current && state.mayName(place) && state.savedEntry(place) == saved
}

internal class MapsScreenFrames(private val changed: () -> Unit = {}) {
    private var current: MapsScreenFrame? = null
    var editor by mutableStateOf<MapsNameEdit?>(null)
        private set

    var credits by mutableStateOf<MapsCredits?>(null)
        private set

    // spec/app/maps/credits.md, "The credits panel opens from the badge or the information button of a drawn surface"
    fun openCredits(frame: MapsScreenFrame, button: MapsPlacement.Credits): MapsCredits? {
        if (current !== frame || credits != null || editor != null || button !in frame.targets) return null
        return MapsCredits(frame, button).also {
            credits = it
            changed()
        }
    }

    fun closeCredits(panel: MapsCredits): Boolean {
        if (credits !== panel) return false
        credits = null
        changed()
        return true
    }

    fun openName(visit: MapsVisits.Visit, shown: MapsUiState, live: MapsUiState): MapsNameEdit? {
        val place = shown.selectedPlace ?: return null
        if (editor != null || shown.savedPlaces !== live.savedPlaces || !live.mayName(place)) return null
        return MapsNameEdit(visit, place, live.savedEntry(place)).also {
            editor = it
            changed()
        }
    }

    fun updateName(before: MapsNameEdit, value: String): MapsNameEdit? {
        if (editor !== before) return null
        return before.edited(value).also {
            editor = it
            changed()
        }
    }

    fun dismissName(before: MapsNameEdit): Boolean {
        if (editor !== before) return false
        editor = null
        changed()
        return true
    }

    fun capture(
        state: MapsUiState?,
        style: MapTileStyle?,
        search: DrawnSearchPill<MapsUiState>?,
        targets: Map<MapsPlacement.Target, Any>,
        visit: MapsVisits.Visit? = null,
        drawnName: MapsNameEdit? = null,
        provider: MapsCategoryProvider? = null,
        held: Boolean = false,
    ): MapsScreenFrame? {
        val edit = editor
        val panel = credits
        val controls = when {
            edit != null -> targets.filterKeys { it is MapsPlacement.Name }
            panel != null -> targets.filterKeys { it is MapsPlacement.CloseCredits && it.panel === panel }
            else -> targets.filterKeys { it !is MapsPlacement.CloseCredits }
        }
        val ordinary = !held && state?.isLocatingUser == false
        val categories = provider?.takeIf {
            ordinary && visit?.session != null && it.owner === visit && it.available() && state?.searchPane != null
        }
        val pill = search.takeIf { edit == null }
        current = when {
            state == null || style == null || drawnName !== edit -> null
            panel == null && targets.keys.any { it is MapsPlacement.CloseCredits } -> null
            panel != null && (panel.from.visit !== visit || panel.from.state !== state || panel.from.style != style ||
                panel.button !in targets || controls.isEmpty() || edit != null) -> null
            edit == null && controls.keys.any { it is MapsPlacement.Name } -> null
            edit != null && (visit == null || !edit.matches(visit, state) || !controls.keys.containsAll(MapsPlacement.Name.entries)) -> null
            else -> current?.takeIf {
                it.visit === visit && it.state === state && it.style == style && it.editor === edit && it.search === pill &&
                    it.targets == controls && it.provider === categories && it.credits === panel && it.ordinary == ordinary
            } ?: MapsScreenFrame(state, style, pill, controls, visit, edit, categories, panel, ordinary)
        }
        return current
    }
}

internal fun MapsUiState.canOfferMapControls(): Boolean =
    !isNavigating && !isSearching && !isLoadingRoute

// spec/app/maps/index.md, "The search opens from the map, and a search waits for a provider, which it asks for, and is sent once one works"
internal fun MapsStore.matchesMountedState(expected: MapsUiState, live: MapsUiState, request: Long): Boolean =
    live === expected || expected.isSearching && expected.searchPane != null && live.searchPane === expected.searchPane &&
        live.searchQuery == expected.searchQuery && request == requestId &&
        live.searchSource == MapsDataSource.ALPHA_CLOUD && live.canOfferMapControls() &&
        (live.activeSheet == MapsSheet.NONE || live.activeSheet == MapsSheet.SEARCH_RESULTS)

internal fun MapsStore.mapsScreenSurface(
    frame: MapsScreenFrame,
    screens: MapsScreenFrames,
    startCategory: ((MapsScreenFrame, MapsPlacement.Category) -> Boolean)? = null,
    recenter: (suspend (MapsScreenFrame, MapsPlacement.Recenter) -> Boolean?)? = null,
    confirm: suspend (MapsUiState, (MapsScreenFrame) -> Boolean) -> Boolean?,
): ScreenSurface? {
    val state = frame.state
    if (!state.canOfferMapControls()) return null

    suspend fun confirmChange(matches: (MapsScreenFrame) -> Boolean): Boolean? = confirm(uiState.value, matches)
    val panel = frame.credits
    if (panel != null) {
        return ScreenSurface("maps", "maps-credits", listOf(ScreenControl.Button(CLOSE_MAP_CREDITS) {
            if (uiState.value !== state || !screens.closeCredits(panel)) return@Button false
            confirmChange { after ->
                after.credits == null && after.visit === frame.visit && panel.button in after.targets &&
                    after.style == frame.style && after.search?.let { panel.from.search?.sameFieldAs(it) } == true
            }
        }))
    }
    val editor = frame.editor
    if (editor != null) {
        val field = MapsPlacement.Name.FIELD
        return ScreenSurface("maps", "maps-place-name", listOf(
            ScreenControl.Field(field.label) { value ->
                if (!validPlaceName(value) || uiState.value !== state) return@Field false
                val edited = screens.updateName(editor, value) ?: return@Field false
                confirmChange { it.editor === edited && it.targets[field] === frame.targets[field] }
            },
            ScreenControl.Button(MapsPlacement.Name.CANCEL.label) {
                if (uiState.value !== state || !screens.dismissName(editor)) return@Button false
                confirmChange {
                    it.visit === frame.visit && it.editor == null && it.state.showsPlace(editor.place) &&
                        MapsPlacement.Button.CLOSE_PLACE in it.targets
                }
            },
        ))
    }
    fun ordinaryMapRendered(after: MapsScreenFrame) = after.state.activeSheet == MapsSheet.NONE && after.search != null

    // spec/app/maps/index.md, "Saved places open from the map or the search"
    fun MutableList<ScreenControl>.addSavedPlaces(list: MapsPlacement.SavedList) {
        if (frame.visit == null || !frame.ordinary || !state.savedReadable) return
        val rows = frame.targets.keys.filterIsInstance<MapsPlacement.Saved>()
            .filter { it.list == list && it.position in 1..MAX_SAVED }.sortedBy { it.position }
        for (row in rows) {
            if (size >= SCREEN_CONTROL_LIMIT) break
            val entry = state.savedPlaces.getOrNull(row.position - 1)?.takeIf { it.id == row.id } ?: continue
            add(ScreenControl.Button("Open saved place in position ${row.position}") {
                val live = uiState.value
                if (live !== state || !live.offersSavedPlace(state, entry)) return@Button false
                selectSavedPlace(entry)
                confirmChange { after ->
                    after.visit === frame.visit && after.state.activeSheet == MapsSheet.PLACE_DETAIL &&
                        after.state.selectedPlace?.savedId == entry.id && MapsPlacement.Button.CLOSE_PLACE in after.targets
                }
            })
        }
    }
    val controls = buildList<ScreenControl> {
        frame.search?.let { search ->
            add(search.fillField(MAPS_SEARCH_LABEL, uiState, ::replaceSearchOnScreen))
            search.clearButton(uiState) { before, _ -> clearSearchOnScreen(before) }?.let { clear ->
                val pane = state.searchPane
                if (pane == null) add(clear) else add(ScreenControl.Button(clear.label) {
                    val cleared = clear.press()
                    if (cleared != true) return@Button cleared
                    confirmChange { after ->
                        after.visit === frame.visit && after.state.searchPane === pane && after.state.searchQuery.isEmpty() &&
                            after.search?.sameFieldAs(search) == true && pane.size.next in after.targets
                    }
                })
            }
        }

        val dismiss = MapsPlacement.Button.DISMISS_STATUS
        if (frame.ordinary && frame.visit != null && dismiss in frame.targets && canDismissNotice(state)) {
            add(ScreenControl.Button(dismiss.label) {
                val next = dismissNoticeOnScreen(state) ?: return@Button false
                confirm(next) { after ->
                    after.visit === frame.visit && after.ordinary && after.editor == null && after.credits == null &&
                        after.state === next && dismiss !in after.targets
                }
            })
        }
        when (state.activeSheet) {
            MapsSheet.NONE -> {
                val field = frame.search
                val pane = state.searchPane
                if (field != null && frame.visit != null && frame.ordinary) {
                    fun sameField(after: MapsScreenFrame) =
                        after.visit === frame.visit && after.search?.sameFieldAs(field) == true
                    val info = frame.targets.keys.filterIsInstance<MapsPlacement.Credits>().singleOrNull()
                    if (info != null) add(ScreenControl.Button(MAP_CREDITS) {
                        if (uiState.value !== state) return@Button false
                        val opened = screens.openCredits(frame, info) ?: return@Button false
                        confirmChange { it.credits === opened && sameField(it) }
                    })
                    val button = frame.recenterButton()
                    if (button != null && recenter != null) add(ScreenControl.Button(RECENTER_LABEL) {
                        if (uiState.value !== state) false else recenter(frame, button)
                    })
                    val open = MapsPlacement.Button.OPEN_SEARCH
                    if (state.emptyMapSearch && pane == null && open in frame.targets) {
                        add(ScreenControl.Button(open.label) {
                            val next = openSearchPane(state) ?: return@Button false
                            confirm(next) { sameField(it) && MapsPlacement.Resize.FULL in it.targets }
                        })
                    }
                    if (pane != null && pane.size.next in frame.targets) {
                        val size = pane.size.next
                        add(ScreenControl.Button(size.label) {
                            val next = resizeSearch(state, size) ?: return@Button false
                            confirm(next) { sameField(it) && size.next in it.targets }
                        })
                        val provider = frame.provider
                        if (pane.size != MapsPlacement.Resize.PEEK && startCategory != null && provider != null && state.emptyMapSearch) {
                            for (category in MapsPlacement.Category.entries) {
                                if (category !in frame.targets) continue
                                add(ScreenControl.Button(category.label) {
                                    if (uiState.value !== state || !provider.available() ||
                                        !startCategory(frame, category)
                                    ) return@Button false
                                    confirmChange { after ->
                                        val drawn = after.state
                                        sameField(after) && after.provider === provider && provider.available() &&
                                            drawn.searchPane === pane && drawn.searchQuery == category.query &&
                                            (drawn.isSearching && size in after.targets ||
                                                drawn.searchSource != null && (size in after.targets ||
                                                    MapsPlacement.Button.CLOSE_RESULTS in after.targets))
                                    }
                                })
                            }
                        }
                    }
                    addSavedPlaces(MapsPlacement.SavedList.CHIPS)
                }
            }
            MapsSheet.SEARCH_RESULTS -> {
                val close = MapsPlacement.Button.CLOSE_RESULTS
                if (close in frame.targets) {
                    add(ScreenControl.Button(close.label) {
                        setActiveSheet(MapsSheet.NONE)
                        confirmChange { ordinaryMapRendered(it) && it.state.searchQuery == state.searchQuery }
                    })
                }
                val rows = frame.targets.keys.filterIsInstance<MapsPlacement.Result>()
                    .filter { it.position in screenRowPositions }.sortedBy { it.position }.take(12)
                for (row in rows) {
                    val place = state.searchResults.getOrNull(row.position - 1)?.takeIf { it.id == row.id } ?: continue
                    add(ScreenControl.Button("Open result in position ${row.position}") {
                        selectPlace(place)
                        confirmChange {
                            it.state.activeSheet == MapsSheet.PLACE_DETAIL && it.state.selectedPlace === place &&
                                MapsPlacement.Button.CLOSE_PLACE in it.targets
                        }
                    })
                }
            }
            MapsSheet.PLACE_DETAIL -> if (state.selectedPlace != null) {
                val close = MapsPlacement.Button.CLOSE_PLACE
                if (close in frame.targets) add(ScreenControl.Button(close.label) {
                    setActiveSheet(MapsSheet.NONE)
                    confirmChange { ordinaryMapRendered(it) && it.state.selectedPlace == null && it.state.searchQuery == state.searchQuery }
                })
                val rename = MapsPlacement.Button.RENAME
                if (frame.visit != null && rename in frame.targets && state.mayName(state.selectedPlace)) {
                    add(ScreenControl.Button(rename.label) {
                        val opened = screens.openName(frame.visit, state, uiState.value) ?: return@Button false
                        confirmChange { it.editor === opened }
                    })
                }
            }
            MapsSheet.SAVED_PLACES -> if (MapsPlacement.Button.CLOSE_SAVED in frame.targets) {
                add(ScreenControl.Button(MapsPlacement.Button.CLOSE_SAVED.label) {
                    setActiveSheet(MapsSheet.NONE)
                    confirmChange { ordinaryMapRendered(it) && it.state.searchQuery == state.searchQuery }
                })
                addSavedPlaces(MapsPlacement.SavedList.SHEET)
            }
            MapsSheet.DIRECTIONS -> if (MapsPlacement.Button.CLOSE_DIRECTIONS in frame.targets) {
                add(ScreenControl.Button(MapsPlacement.Button.CLOSE_DIRECTIONS.label) {
                    clearDirections()
                    confirmChange {
                        it.state.activeRoute == null && if (state.selectedPlace == null) ordinaryMapRendered(it)
                        else it.state.activeSheet == MapsSheet.PLACE_DETAIL && it.state.selectedPlace === state.selectedPlace &&
                            MapsPlacement.Button.CLOSE_PLACE in it.targets
                    }
                })
            }
        }
    }
    val layer = when (state.activeSheet) {
        MapsSheet.NONE -> if (state.searchPane == null) "maps-main" else "maps-search"
        MapsSheet.SEARCH_RESULTS -> "maps-results"
        MapsSheet.PLACE_DETAIL -> "maps-place-detail"
        MapsSheet.DIRECTIONS -> "maps-directions"
        MapsSheet.SAVED_PLACES -> "maps-saved"
    }
    return ScreenSurface("maps", layer, controls)
}
