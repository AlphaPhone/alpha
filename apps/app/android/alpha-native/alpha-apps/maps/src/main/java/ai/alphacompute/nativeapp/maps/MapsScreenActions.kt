package ai.alphacompute.nativeapp.maps

import ai.alphacompute.nativeapp.common.screen.DrawnSearchPill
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
        RENAME("Rename"),
        CLOSE_SAVED("Close saved places"),
        CLOSE_DIRECTIONS("Close directions"),
    }

    enum class Name(val label: String) : Target {
        FIELD("Place name"),
        CANCEL("Cancel"),
    }

    data class Result(val position: Int, val id: String) : Target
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
        return placed.keys.filterIsInstance<MapsPlacement.Target>().filter { target ->
            val item = placed.getValue(target)
            val coordinates = item.coordinates
            if (!coordinates.isAttached || !item.current()) return@filter false
            val bounds = coordinates.boundsInWindow()
            !bounds.isEmpty && bounds.width + 1 >= coordinates.size.width && bounds.height + 1 >= coordinates.size.height &&
                (target is MapsPlacement.Name || top == null || bounds.top >= top.bottom) &&
                (target != MapsPlacement.Button.RENAME || bounds.bottom <= rowBottom) &&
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
    internal val editor: MapsNameEdit?,
)

// spec/app/maps/index.md, "Saved places open from the map or the search"
internal fun MapsUiState.offersSavedPlace(shown: MapsUiState, entry: SavedPlaceEntry): Boolean =
    !isNavigating && activeSheet == shown.activeSheet && (activeSheet == MapsSheet.NONE || activeSheet == MapsSheet.SAVED_PLACES) &&
        savedPlaces === shown.savedPlaces && savedPlaces.any { it === entry }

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
    ): MapsScreenFrame? {
        val edit = editor
        val controls = if (edit == null) targets else targets.filterKeys { it is MapsPlacement.Name }
        val pill = search.takeIf { edit == null }
        current = when {
            state == null || style == null || drawnName !== edit -> null
            edit == null && controls.keys.any { it is MapsPlacement.Name } -> null
            edit != null && (visit == null || !edit.matches(visit, state) || !controls.keys.containsAll(MapsPlacement.Name.entries)) -> null
            else -> current?.takeIf {
                it.visit === visit && it.state === state && it.style == style && it.editor === edit && it.search === pill && it.targets == controls
            } ?: MapsScreenFrame(state, style, pill, controls, visit, edit)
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
    screens: MapsScreenFrames,
    confirm: suspend (MapsUiState, (MapsScreenFrame) -> Boolean) -> Boolean?,
): ScreenSurface? {
    val state = frame.state
    if (!state.canOfferMapControls()) return null

    suspend fun confirmChange(matches: (MapsScreenFrame) -> Boolean): Boolean? = confirm(uiState.value, matches)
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
