package ai.alphacompute.nativeapp.maps

import ai.alphacompute.nativeapp.common.screen.ScreenControl
import ai.alphacompute.nativeapp.common.screen.ScreenSurface

internal const val MAPS_SEARCH_LABEL = "Search places or coordinates"

class MapsScreenFrame internal constructor(
    internal val state: MapsUiState,
)

internal class MapsScreenFrames {
    private var current: MapsScreenFrame? = null
    private val covers = mutableSetOf<Any>()

    fun coverChanged(token: Any, mounted: Boolean) {
        if (mounted) covers.add(token) else covers.remove(token)
        current = null
    }

    fun capture(state: MapsUiState?): MapsScreenFrame? {
        if (state == null || covers.isNotEmpty()) {
            current = null
        } else if (current?.state !== state) {
            current = MapsScreenFrame(state)
        }
        return current
    }
}

internal fun MapsStore.mapsScreenSurface(frame: MapsScreenFrame): ScreenSurface {
    val state = frame.state
    val controls = buildList {
        if (!state.isNavigating) {
            add(
                ScreenControl.Field(MAPS_SEARCH_LABEL) { value ->
                    updateSearchQuery(value)
                    uiState.value.searchQuery == value
                },
            )
            add(
                ScreenControl.Button("Search") {
                    submitSearch()
                    true
                },
            )
            add(
                ScreenControl.Button("Saved places") {
                    setActiveSheet(MapsSheet.SAVED_PLACES)
                    uiState.value.activeSheet == MapsSheet.SAVED_PLACES
                },
            )
        }
        add(
            ScreenControl.Button("Zoom in") {
                val before = uiState.value.zoom
                zoomBy(1.0)
                uiState.value.zoom >= before
            },
        )
        add(
            ScreenControl.Button("Zoom out") {
                val before = uiState.value.zoom
                zoomBy(-1.0)
                uiState.value.zoom <= before
            },
        )
        if (state.userLocation != null) {
            add(
                ScreenControl.Button("My location") {
                    recenterOnUserLocation()
                },
            )
        }
        if (state.selectedPlace != null && state.activeRoute == null) {
            add(
                ScreenControl.Button("Directions") {
                    requestDirectionsToSelected() != null
                },
            )
            add(
                ScreenControl.Button("Save place") {
                    saveSelectedPlace(SavedPlaceSlot.FAVORITE) != null
                },
            )
        }
        if (state.activeRoute != null && !state.isNavigating) {
            add(
                ScreenControl.Button("Start navigation") {
                    startNavigation()
                    uiState.value.isNavigating
                },
            )
        }
        if (state.isNavigating) {
            add(
                ScreenControl.Button("Next step") {
                    advanceNavigationStep()
                    true
                },
            )
            add(
                ScreenControl.Button("End navigation") {
                    stopNavigation()
                    !uiState.value.isNavigating
                },
            )
        }
    }
    return ScreenSurface(
        view = "maps",
        layer = if (state.isNavigating) "maps-guidance" else "maps-main",
        controls = controls,
    )
}
