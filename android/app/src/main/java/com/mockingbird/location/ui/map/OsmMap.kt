package com.mockingbird.location.ui.map

import com.mockingbird.location.data.FixState
import com.mockingbird.location.routing.StreetMap
import com.mockingbird.location.routing.StreetAtlas
import org.osmdroid.events.MapListener
import org.osmdroid.events.ScrollEvent
import org.osmdroid.events.ZoomEvent
import android.view.ViewGroup
import androidx.appcompat.content.res.AppCompatResources
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import org.osmdroid.views.CustomZoomButtonsController
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Alignment
import androidx.compose.material3.Text
import androidx.compose.material3.MaterialTheme
import com.mockingbird.location.R
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import com.mockingbird.location.data.GeoPoint
import com.mockingbird.location.map.OfflineMapManager
import org.osmdroid.events.MapEventsReceiver
import org.osmdroid.util.GeoPoint as OsmGeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.MapEventsOverlay
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polygon

internal val LocalStreetAtlas = androidx.compose.runtime.staticCompositionLocalOf<StreetAtlas?> { null }
internal val LocalStreets = androidx.compose.runtime.compositionLocalOf<com.mockingbird.location.routing.StreetMap?> { null }

@Composable
fun OsmMap(
    modifier: Modifier = Modifier,
    center: GeoPoint,
    zoom: Double = 10.5,
    live: GeoPoint? = null,
    indicator: FixState = FixState.REAL,
    markers: List<Pair<String, GeoPoint>> = emptyList(),
    zoneCircles: List<Triple<GeoPoint, Double, Int>> = emptyList(),
    routePoints: List<GeoPoint> = emptyList(),
    routeCues: List<com.mockingbird.location.data.RouteCue> = emptyList(),
    atlas: Boolean = false,
    resetView: (() -> Unit)? = null,
    cameraRevision: Int = 0,
    following: Boolean = false,
    frameArea: Boolean = false,
    allowSearch: Boolean = true,
    onRecenter: (() -> Unit)? = null,
    onMapClick: ((GeoPoint) -> Unit)? = null
) {
    val context = LocalContext.current
    val places = rememberPlaces()
    val imported = LocalStreets.current
    val streetAtlas = LocalStreetAtlas.current
    var showImported by remember(imported) { mutableStateOf(imported?.covers(center) == true) }
    var region by remember(streetAtlas) { mutableStateOf(streetAtlas?.near(center)?.takeIf { zoom >= 11.5 }) }
    var streetZoom by remember { mutableStateOf(zoom >= 10) }
    val selectedRegion = region.takeUnless { showImported }
    val bundled by androidx.compose.runtime.produceState<StreetMap?>(null, selectedRegion, streetAtlas) {
        value = null
        if (selectedRegion != null && streetAtlas != null) {
            // Skip areas the user only pans through.
            kotlinx.coroutines.delay(100)
            try {
                value = streetAtlas.load(selectedRegion)
            } catch (cancel: kotlinx.coroutines.CancellationException) {
                throw cancel
            } catch (error: Exception) {
                android.util.Log.w("OfflineMaps", "Cannot display the bundled detail", error)
            }
        }
    }
    val streets = if (showImported) imported else bundled
    val density = androidx.compose.ui.platform.LocalDensity.current.density
    val labels = remember(density) { WorldLabels(density) }
    var selecting by rememberSaveable { mutableStateOf(false) }
    val latestTap by rememberUpdatedState(onMapClick)
    val revision by OfflineMapManager.revision.collectAsStateWithLifecycle()
    var size by remember { mutableStateOf(IntSize.Zero) }
    var exploring by remember(cameraRevision) { mutableStateOf(false) }
    val explore by rememberUpdatedState { if (following) exploring = true }
    val mapView = remember {
        object : MapView(context) {
            private val threshold = android.view.ViewConfiguration.get(context).scaledTouchSlop
            private var downX = 0f
            private var downY = 0f
            override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
                when (event.actionMasked) {
                    android.view.MotionEvent.ACTION_DOWN -> {
                        downX = event.x
                        downY = event.y
                    }
                    android.view.MotionEvent.ACTION_MOVE -> {
                        if (kotlin.math.abs(event.x - downX) > threshold ||
                            kotlin.math.abs(event.y - downY) > threshold) explore()
                    }
                    android.view.MotionEvent.ACTION_POINTER_DOWN -> explore()
                }
                return super.dispatchTouchEvent(event)
            }
        }.apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            // Compose reparents this AndroidView when docking panels or switching modes.
            // Only permanently detach it when its remembered composition is disposed.
            setDestroyMode(false)
            setMultiTouchControls(true)
            zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
            setVerticalMapRepetitionEnabled(false)
            setHorizontalMapRepetitionEnabled(true)
            minZoomLevel = 1.0
            maxZoomLevel = 19.0
            overlays.add(labels)
            setBackgroundColor(0xFF102C39.toInt())
            overlayManager.tilesOverlay.loadingBackgroundColor = 0xFF1D3027.toInt()
            overlayManager.tilesOverlay.loadingLineColor = 0xFF2A4436.toInt()
            setUseDataConnection(false)
        }
    }

    val streetLayer = remember(mapView, density) { StreetLayer(density, mapView) }
    DisposableEffect(streetLayer) { onDispose { streetLayer.dispose() } }
    DisposableEffect(mapView, streetAtlas, imported) {
        fun updateDetail() {
            val point = mapView.mapCenter
            val location = GeoPoint(point.latitude, point.longitude)
            streetZoom = mapView.zoomLevelDouble >= 10
            showImported = imported?.covers(location) == true
            region = if (mapView.zoomLevelDouble >= 11.5) streetAtlas?.near(location) else null
        }
        val listener = object : MapListener {
            override fun onScroll(event: ScrollEvent?): Boolean { updateDetail(); return false }
            override fun onZoom(event: ZoomEvent?): Boolean { updateDetail(); return false }
        }
        mapView.addMapListener(listener)
        mapView.post { if (mapView.isAttachedToWindow) updateDetail() }
        onDispose { mapView.removeMapListener(listener) }
    }
    DisposableEffect(Unit) {
        mapView.onResume()
        onDispose {
            mapView.onPause()
            mapView.onDetach()
        }
    }

    androidx.compose.runtime.LaunchedEffect(revision) {
        OfflineMapManager.applyOfflineTiles(context, mapView)
        mapView.invalidate()
    }
    val fit = when {
        size == IntSize.Zero || atlas || (following && !frameArea) -> 1.0
        routePoints.isNotEmpty() -> minOf(size.width, size.height) * 0.78 / 256.0
        zoneCircles.isNotEmpty() -> minOf(size.width, size.height) * 0.58 / 256.0
        else -> 1.0
    }
    val showWorld = (!following || frameArea) && zoom <= 2.0 && zoneCircles.any { it.second >= com.mockingbird.location.data.WORLD_RADIUS_METERS }
    val adjustedZoom = if (showWorld && size != IntSize.Zero) {
        kotlin.math.log2(size.width / 256.0).coerceIn(1.0, 19.0)
    } else (zoom + kotlin.math.log2(fit.coerceIn(0.5, 5.0))).coerceIn(1.0, 19.0)
    androidx.compose.runtime.LaunchedEffect(adjustedZoom, cameraRevision) {
        if (!following || !exploring) mapView.controller.setZoom(adjustedZoom)
    }
    androidx.compose.runtime.LaunchedEffect(center.latitude, center.longitude, cameraRevision, size, zoom, showWorld) {
        if (size != IntSize.Zero && (!following || !exploring)) {
            val target = if (showWorld) OsmGeoPoint(0.0, 0.0)
                else OsmGeoPoint(center.latitude.coerceIn(-85.051128, 85.051128), center.longitude)
            mapView.controller.setCenter(target)
        }
    }
    val routeBorder = remember(routePoints, density) {
        if (routePoints.size < 2) null else org.osmdroid.views.overlay.Polyline().apply {
            setPoints(routePoints.map { OsmGeoPoint(it.latitude, it.longitude) })
            outlinePaint.color = 0xFF0C3E38.toInt()
            outlinePaint.strokeWidth = density * 7f
            outlinePaint.strokeJoin = android.graphics.Paint.Join.ROUND
            outlinePaint.strokeCap = android.graphics.Paint.Cap.ROUND
        }
    }
    val route = remember(routePoints, density) {
        if (routePoints.size < 2) null else org.osmdroid.views.overlay.Polyline().apply {
            setPoints(routePoints.map { OsmGeoPoint(it.latitude, it.longitude) })
            outlinePaint.color = 0xFF6BF4C4.toInt()
            outlinePaint.strokeWidth = density * 4f
            outlinePaint.strokeJoin = android.graphics.Paint.Join.ROUND
            outlinePaint.strokeCap = android.graphics.Paint.Cap.ROUND
        }
    }

    val links = remember(routePoints, routeCues) {
        routeCues.filter { it.estimated && it.index in 0 until routePoints.lastIndex }.map { cue ->
            org.osmdroid.views.overlay.Polyline().apply {
                val from = routePoints[cue.index]
                val to = routePoints[cue.index + 1]
                setPoints(listOf(OsmGeoPoint(from.latitude, from.longitude), OsmGeoPoint(to.latitude, to.longitude)))
                outlinePaint.color = 0xFFFF945B.toInt()
                outlinePaint.strokeWidth = density * 4f
            }
        }
    }
    val pins = remember(markers, density) {
        markers.sortedBy { (title, _) -> if (title == "Slow") 0 else if (title == "Stop") 1 else 2 }.map { (text, point) ->
            Marker(mapView).apply {
                position = OsmGeoPoint(point.latitude, point.longitude)
                title = text
                val cue = text == "Slow" || text == "Stop"
                icon = if (cue) android.graphics.drawable.GradientDrawable().apply {
                    shape = if (text == "Stop") android.graphics.drawable.GradientDrawable.RECTANGLE
                        else android.graphics.drawable.GradientDrawable.OVAL
                    if (text == "Stop") cornerRadius = density * 2.5f
                    setColor(if (text == "Stop") 0xFFFF777F.toInt() else 0xFFFFD569.toInt())
                    setStroke((1.5f * density).toInt(), 0xFF122E29.toInt())
                    val diameter = ((if (text == "Stop") 11 else 8) * density).toInt()
                    setSize(diameter, diameter)
                } else AppCompatResources.getDrawable(context, R.drawable.map_pin)?.mutate()?.apply {
                    setTint(when (text) {
                        "End" -> 0xFFEEB176.toInt()
                        "Wander", "Target" -> FixState.SIMULATED.color
                        "Entry" -> FixState.REAL.color
                        else -> 0xFF91C8F7.toInt()
                    })
                }
                setAnchor(Marker.ANCHOR_CENTER, if (cue) Marker.ANCHOR_CENTER else Marker.ANCHOR_BOTTOM)
            }
        }
    }
    val circles = remember(zoneCircles) {
        zoneCircles.map { (point, radius, color) ->
            if (radius >= 100_000.0 || kotlin.math.abs(point.latitude) >= 84.0) {
                LargeAreaOverlay(point, radius, color)
            } else Polygon(mapView).apply {
                points = Polygon.pointsAsCircle(OsmGeoPoint(point.latitude, point.longitude), radius)
                fillPaint.color = color
                outlinePaint.color = color or 0xFF000000.toInt()
                outlinePaint.strokeWidth = 3f
            }
        }
    }
    val dot = remember(indicator, density) {
        Marker(mapView).apply {
            title = indicator.label
            icon = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(indicator.color)
                setStroke((2.5f * density).toInt(), 0xFFF5F7FF.toInt())
                setSize((19 * density).toInt(), (19 * density).toInt())
            }
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
        }
    }
    val taps = remember {
        MapEventsOverlay(object : MapEventsReceiver {
            override fun singleTapConfirmedHelper(p: OsmGeoPoint?): Boolean {
                val handle = latestTap ?: return false
                if (p == null || p.latitude !in -90.0..90.0) return false
                handle(GeoPoint(p.latitude, (p.longitude + 540) % 360 - 180))
                return true
            }

            override fun longPressHelper(p: OsmGeoPoint?): Boolean = false
        })
    }
    // Install the event receiver last so tapping a pin or line also edits the route.
    androidx.compose.runtime.LaunchedEffect(pins, circles, route, links, dot, live != null, onMapClick != null, labels, streetLayer, revision) {
        labels.pins = markers.map { it.second }
        mapView.overlays.clear()
        mapView.overlays.add(streetLayer)
        mapView.overlays.add(labels)
        mapView.overlays.addAll(circles)
        routeBorder?.let { mapView.overlays.add(it) }
        route?.let { mapView.overlays.add(it) }
        mapView.overlays.addAll(links)
        mapView.overlays.addAll(pins)
        if (live != null) mapView.overlays.add(dot)
        if (onMapClick != null) mapView.overlays.add(taps)
        mapView.invalidate()
    }
    Box(modifier.clip(RoundedCornerShape(18.dp))) {
        AndroidView(
            modifier = Modifier.fillMaxSize().onSizeChanged { size = it },
            factory = { mapView },
            update = { map ->
                streetLayer.area = streets
                labels.index = if (streets == null) places else null
                if (live != null) dot.position = OsmGeoPoint(live.latitude, live.longitude)
                map.invalidate()
            }
        )
        val colors = MaterialTheme.colorScheme
        var showSources by rememberSaveable { mutableStateOf(false) }
        val tight = size.height < 210 * density || androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.15f
        Box(Modifier.align(Alignment.BottomStart).padding(6.dp)
            .clip(RoundedCornerShape(8.dp)).background(colors.background.copy(alpha = 0.94f))
            .clickable(onClickLabel = "Map sources") { showSources = true }) {
            Text(when {
                streets == null && streetZoom && !tight -> "Overview · © OpenStreetMap"
                streets == null && streetZoom -> "© OpenStreetMap"
                streets == null -> "Natural Earth · GeoNames"
                tight -> "© OpenStreetMap"
                else -> "© OpenStreetMap contributors"
            }, Modifier.padding(horizontal = 6.dp, vertical = 3.dp), maxLines = 1,
                color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
        }
        if (showSources) AlertDialog(
            onDismissRequest = { showSources = false },
            title = { Text("Map sources") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (streets != null) Text(selectedRegion?.city ?: "Local streets", color = colors.primary)
                    else Text("Overview map. Detailed streets and trails are available in included areas or from a local import.")
                    Text("Street data © OpenStreetMap contributors · ODbL 1.0 · openstreetmap.org/copyright. Built-in extracts from BBBike and Geofabrik.")
                    Text("World map and major roads adapted from Natural Earth (public domain).")
                    Text("Cities and towns adapted from GeoNames · geonames.org · CC BY 4.0 · creativecommons.org/licenses/by/4.0/")
                }
            },
            confirmButton = { TextButton(onClick = { showSources = false }) { Text("Close") } }
        )
        if (!atlas && allowSearch && onMapClick != null) {
            Surface(Modifier.align(Alignment.TopStart).padding(8.dp), shape = RoundedCornerShape(24.dp),
                color = colors.background.copy(alpha = 0.96f), shadowElevation = 2.dp) {
                TextButton(onClick = { selecting = true }) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Search, null)
                        Text("World")
                    }
                }
            }
        }
        if (atlas && onRecenter != null) {
            Surface(Modifier.align(Alignment.TopEnd).padding(8.dp), shape = RoundedCornerShape(28.dp),
                color = colors.background.copy(alpha = 0.96f), shadowElevation = 2.dp) {
                IconButton(onClick = onRecenter) {
                    Icon(Icons.Filled.MyLocation, "Current location", tint = androidx.compose.ui.graphics.Color(indicator.color))
                }
            }
        }
        val horizontal = atlas || size.height in 1 until (166 * density).toInt()
        Surface(Modifier.align(when {
            atlas -> Alignment.BottomEnd
            horizontal -> Alignment.TopEnd
            else -> Alignment.CenterEnd
        }).padding(8.dp), shape = RoundedCornerShape(28.dp),
            color = colors.background.copy(alpha = 0.96f), shadowElevation = 2.dp) {
            val zoomControls: @Composable () -> Unit = {
                if (!atlas && onRecenter != null) IconButton(onClick = onRecenter) {
                    Icon(Icons.Filled.MyLocation, "Current location", tint = androidx.compose.ui.graphics.Color(indicator.color))
                }
                if (resetView != null) IconButton(onClick = resetView) { Icon(Icons.Filled.Public, "Show whole world") }
                IconButton(onClick = { mapView.controller.setZoom((mapView.zoomLevelDouble + 1).coerceAtMost(19.0)) }) {
                    Icon(Icons.Filled.Add, "Zoom in")
                }
                IconButton(onClick = { mapView.controller.setZoom((mapView.zoomLevelDouble - 1).coerceAtLeast(1.0)) }) {
                    Icon(Icons.Filled.Remove, "Zoom out")
                }
            }
            if (horizontal) Row { zoomControls() } else Column { zoomControls() }
        }
    }
    if (selecting && onMapClick != null && !atlas) {
        WorldPicker(onDismiss = { selecting = false }, initial = if (following) null else center, onChoose = {
            selecting = false
            onMapClick(it)
        })
    }
}
