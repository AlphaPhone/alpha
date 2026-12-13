package ai.alphacompute.nativeapp.maps

import ai.alphacompute.nativeapp.common.screen.DrawnSearchPill
import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenSurface
import ai.alphacompute.nativeapp.common.screen.containsScreenRow
import ai.alphacompute.nativeapp.common.screen.screenRowPositions
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow

internal const val MAPS_SEARCH_LABEL = "Search"

internal sealed interface MapsPlacement {
    data object ResultsViewport : MapsPlacement
    data object Top : MapsPlacement
    data object Bottom : MapsPlacement

    sealed interface Target : MapsPlacement

    enum class Button(val label: String) : Target {
        ZOOM_IN("Zoom in"),
        ZOOM_OUT("Zoom out"),
        STYLE(""),
        CLOSE_RESULTS("Close results"),
        CLOSE_PLACE("Close place detail"),
        CLOSE_SAVED("Close saved places"),
        CLOSE_DIRECTIONS("Close directions"),
    }

    data class Result(val position: Int, val id: String) : Target
}

internal class MapsPlacements(private val changed: () -> Unit) {
    private data class Placed(val visit: Any, val coordinates: LayoutCoordinates, val current: () -> Boolean)
    private val placed = mutableMapOf<MapsPlacement, Placed>()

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
        return placed.keys.filterIsInstance<MapsPlacement.Target>().filter { target ->
            val item = placed.getValue(target)
            val coordinates = item.coordinates
            if (!coordinates.isAttached || !item.current()) return@filter false
            val bounds = coordinates.boundsInWindow()
            !bounds.isEmpty && bounds.width + 1 >= coordinates.size.width && bounds.height + 1 >= coordinates.size.height &&
                (top == null || bounds.top >= top.bottom) &&
                (target !is MapsPlacement.Result || viewport?.containsScreenRow(bounds, rowBottom) == true)
        }.associateWith { placed.getValue(it).visit }
    }

    private fun visibleBounds(key: MapsPlacement): Rect? =
        placed[key]?.coordinates?.takeIf { it.isAttached }?.boundsInWindow()?.takeUnless { it.isEmpty }
}

class MapsScreenFrame internal constructor(
    internal val state: MapsUiState,
    internal val style: MapTileStyle,
    internal val search: DrawnSearchPill<MapsUiState>?,
    internal val targets: Map<MapsPlacement.Target, Any>,
    internal val visit: MapsVisits.Visit?,
)

// spec/app/maps/index.md, "Saved places open from the map or the search"
internal fun MapsUiState.offersSavedPlace(shown: MapsUiState, entry: SavedPlaceEntry): Boolean =
    !isNavigating && activeSheet == shown.activeSheet && (activeSheet == MapsSheet.NONE || activeSheet == MapsSheet.SAVED_PLACES) &&
        savedPlaces === shown.savedPlaces && savedPlaces.any { it === entry }

// spec/app/maps/index.md, "A saved place is renamed in a name field the owner opens on its card"
internal class MapsNameEdit(private val visit: MapsVisits.Visit, val place: MapPlace, private val saved: SavedPlaceEntry?) {
    val initialName = saved?.name ?: place.name

    fun matches(current: MapsVisits.Visit, state: MapsUiState): Boolean =
        visit === current && state.mayName(place) && state.savedEntry(place) == saved
}

internal class MapsScreenFrames {
    private var current: MapsScreenFrame? = null

    fun capture(
        state: MapsUiState?,
        style: MapTileStyle?,
        search: DrawnSearchPill<MapsUiState>?,
        targets: Map<MapsPlacement.Target, Any>,
        visit: MapsVisits.Visit? = null,
        editor: MapsNameEdit? = null,
    ): MapsScreenFrame? {
        current = if (state == null || style == null || editor != null) null else {
            current?.takeIf {
                it.visit === visit && it.state === state && it.style == style && it.search === search && it.targets == targets
            } ?: MapsScreenFrame(state, style, search, targets, visit)
        }
        return current
    }
}

internal fun MapTileStyle.alternate(): MapTileStyle = if (this == MapTileStyle.DARK) MapTileStyle.LIGHT else MapTileStyle.DARK

internal fun MapTileStyle.buttonLabel(): String = if (this == MapTileStyle.DARK) "Dark map" else "Light map"

internal fun MapsUiState.canOfferMapControls(): Boolean =
    !isNavigating && !isSearching && !isLoadingRoute

internal fun MapsStore.mapsScreenSurface(
    frame: MapsScreenFrame,
    confirm: suspend (MapsUiState, (MapsScreenFrame) -> Boolean) -> Boolean?,
): ScreenSurface? {
    val state = frame.state
    if (!state.canOfferMapControls()) return null

    suspend fun confirmChange(matches: (MapsScreenFrame) -> Boolean): Boolean? = confirm(uiState.value, matches)
    fun ordinaryMapRendered(after: MapsScreenFrame) = after.state.activeSheet == MapsSheet.NONE && after.search != null
    val controls = buildList {
        frame.search?.let { search ->
            add(search.fillField(MAPS_SEARCH_LABEL, uiState, ::replaceSearchOnScreen))
            search.clearButton(uiState) { before, _ -> clearSearchOnScreen(before) }?.let(::add)
        }

        when (state.activeSheet) {
            MapsSheet.NONE -> {
                for ((button, delta) in listOf(MapsPlacement.Button.ZOOM_IN to 1.0, MapsPlacement.Button.ZOOM_OUT to -1.0)) {
                    val zoom = MapsProjection.clampZoom(state.zoom + delta)
                    if (button !in frame.targets || zoom == state.zoom) continue
                    add(ScreenControl.Button(button.label) {
                        zoomBy(delta)
                        confirmChange { ordinaryMapRendered(it) && it.state.zoom == zoom && it.state.cameraCenter == state.cameraCenter }
                    })
                }
                if (MapsPlacement.Button.STYLE in frame.targets) {
                    val style = frame.style.alternate()
                    add(ScreenControl.Button(style.buttonLabel()) {
                        setMapStyle(style)
                        confirmChange { ordinaryMapRendered(it) && it.style == style && MapsPlacement.Button.STYLE in it.targets }
                    })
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
            MapsSheet.PLACE_DETAIL -> if (state.selectedPlace != null && MapsPlacement.Button.CLOSE_PLACE in frame.targets) {
                val close = MapsPlacement.Button.CLOSE_PLACE
                add(ScreenControl.Button(close.label) {
                    setActiveSheet(MapsSheet.NONE)
                    confirmChange { ordinaryMapRendered(it) && it.state.selectedPlace == null && it.state.searchQuery == state.searchQuery }
                })
            }
            MapsSheet.SAVED_PLACES -> if (MapsPlacement.Button.CLOSE_SAVED in frame.targets) {
                add(ScreenControl.Button(MapsPlacement.Button.CLOSE_SAVED.label) {
                    setActiveSheet(MapsSheet.NONE)
                    confirmChange { ordinaryMapRendered(it) && it.state.searchQuery == state.searchQuery }
                })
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
        MapsSheet.NONE -> "maps-main"
        MapsSheet.SEARCH_RESULTS -> "maps-results"
        MapsSheet.PLACE_DETAIL -> "maps-place-detail"
        MapsSheet.DIRECTIONS -> "maps-directions"
        MapsSheet.SAVED_PLACES -> "maps-saved"
    }
    return ScreenSurface("maps", layer, controls)
}
