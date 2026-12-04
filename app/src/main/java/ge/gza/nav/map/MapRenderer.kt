package ge.gza.nav.map

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import androidx.car.app.AppManager
import androidx.car.app.CarContext
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import ge.gza.nav.BuildConfig
import ge.gza.nav.core.Geo
import ge.gza.nav.core.GeoPoint
import ge.gza.nav.core.Route
import ge.gza.nav.core.WebMercator
import okhttp3.OkHttpClient
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * Draws the map on the car screen surface: OpenStreetMap raster tiles, routes, the
 * destination and the car. The camera follows the car heading-up while navigating,
 * north-up otherwise, and supports pan and pinch-zoom from the car's touch screen or knob.
 *
 * Every public method may be called from any thread; all state lives on a render thread.
 */
class MapRenderer(
    private val carContext: CarContext,
    lifecycle: Lifecycle,
    http: OkHttpClient,
) : DefaultLifecycleObserver {

    private enum class Mode { FOLLOW, FREE, OVERVIEW }

    private val thread = HandlerThread("gza-map").apply { start() }
    private val handler = Handler(thread.looper)
    private val tiles = TileCache(http, BuildConfig.TILE_URL) { handler.post { requestRender() } }

    // ---- Render-thread state ----
    private var surface: Surface? = null
    private var surfaceW = 0
    private var surfaceH = 0
    private var density = 1f
    private val visible = Rect()
    private val stable = Rect()
    private val fullArea = Rect()
    private var centerX = WebMercator.x(TBILISI.lon)
    private var centerY = WebMercator.y(TBILISI.lat)
    private var zoom = 12.5
    private var rotation = 0.0
    private var mode = Mode.FOLLOW
    private var navigating = false
    private var hasUser = false
    private var userX = 0.0
    private var userY = 0.0
    private var userBearing = Float.NaN
    private var lines: List<DoubleArray> = emptyList()
    private var selected = 0
    private var activeRoute: Route? = null
    private var drivenVertex = 0
    private var hasDestination = false
    private var destX = 0.0
    private var destY = 0.0
    private var overviewBounds: DoubleArray? = null
    private var dark = false
    private var renderQueued = false

    private val tilePaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val linePaint = strokePaint()
    private val casingPaint = strokePaint()
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val outlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val dst = RectF()
    private val src = Rect()

    val surfaceCallback: SurfaceCallback = object : SurfaceCallback {
        override fun onSurfaceAvailable(surfaceContainer: SurfaceContainer) {
            val s = surfaceContainer.surface
            val w = surfaceContainer.width
            val h = surfaceContainer.height
            val dpi = surfaceContainer.dpi
            post {
                surface = s
                surfaceW = w
                surfaceH = h
                density = (dpi / 160f).coerceIn(1f, 2f)
                fullArea.set(0, 0, w, h)
                if (mode == Mode.OVERVIEW) fitOverview()
                requestRender()
            }
        }

        override fun onVisibleAreaChanged(visibleArea: Rect) {
            val r = Rect(visibleArea)
            post {
                visible.set(r)
                if (mode == Mode.OVERVIEW) fitOverview()
                requestRender()
            }
        }

        override fun onStableAreaChanged(stableArea: Rect) {
            val r = Rect(stableArea)
            post {
                stable.set(r)
                requestRender()
            }
        }

        override fun onSurfaceDestroyed(surfaceContainer: SurfaceContainer) {
            // Block until the render thread has let go of the surface the host is destroying.
            val released = CountDownLatch(1)
            handler.post {
                surface = null
                released.countDown()
            }
            released.await(500, TimeUnit.MILLISECONDS)
        }

        override fun onScroll(distanceX: Float, distanceY: Float) = post { pan(distanceX, distanceY) }

        override fun onScale(focusX: Float, focusY: Float, scaleFactor: Float) =
            post { scale(focusX, focusY, scaleFactor) }
    }

    init {
        lifecycle.addObserver(this)
    }

    override fun onCreate(owner: LifecycleOwner) {
        carContext.getCarService(AppManager::class.java).setSurfaceCallback(surfaceCallback)
    }

    override fun onDestroy(owner: LifecycleOwner) {
        handler.post {
            surface = null
            tiles.clearMemory()
        }
        thread.quitSafely()
    }

    // ---- Public API ----

    fun setDarkMode(enabled: Boolean) = post {
        dark = enabled
        tilePaint.colorFilter = if (enabled) DARK_TILES else null
        requestRender()
    }

    fun updateLocation(point: GeoPoint, bearing: Float?) = post {
        val first = !hasUser
        hasUser = true
        userX = WebMercator.x(point.lon)
        userY = WebMercator.y(point.lat)
        if (bearing != null && !bearing.isNaN()) userBearing = bearing
        if (first && !navigating) zoom = max(zoom, 15.0)
        if (mode == Mode.FOLLOW) follow()
        requestRender()
    }

    /** Route preview: draws all [routes] and frames them. */
    fun showRoutes(routes: List<Route>, selectedIndex: Int) = post {
        lines = routes.map { toLine(it) }
        selected = selectedIndex
        activeRoute = null
        drivenVertex = 0
        routes.firstOrNull()?.let { setDestinationOnThread(it.destination) }
        overviewBounds = bounds()
        fitOverview()
        requestRender()
    }

    fun selectRoute(index: Int) = post {
        selected = index
        requestRender()
    }

    fun clearRoutes() = post {
        if (navigating) return@post
        lines = emptyList()
        hasDestination = false
        overviewBounds = null
        if (mode == Mode.OVERVIEW) {
            mode = Mode.FOLLOW
            if (hasUser) follow()
        }
        requestRender()
    }

    fun startNavigation(route: Route) = post {
        navigating = true
        activeRoute = route
        lines = listOf(toLine(route))
        selected = 0
        drivenVertex = 0
        overviewBounds = null
        setDestinationOnThread(route.destination)
        mode = Mode.FOLLOW
        zoom = NAV_ZOOM
        if (hasUser) follow()
        requestRender()
    }

    /** After rerouting. */
    fun updateRoute(route: Route) = post {
        activeRoute = route
        lines = listOf(toLine(route))
        selected = 0
        drivenVertex = 0
        requestRender()
    }

    /** Hides the part of the route already driven. */
    fun setProgress(distanceAlong: Double) = post {
        val r = activeRoute ?: return@post
        drivenVertex = vertexAt(r.cumulativeMeters, distanceAlong)
        requestRender()
    }

    fun stopNavigation() = post {
        navigating = false
        activeRoute = null
        lines = emptyList()
        hasDestination = false
        mode = Mode.FOLLOW
        zoom = min(zoom, BROWSE_ZOOM)
        if (hasUser) follow()
        requestRender()
    }

    fun recenter() = post {
        mode = Mode.FOLLOW
        if (navigating) zoom = NAV_ZOOM
        if (hasUser) follow()
        requestRender()
    }

    fun zoomBy(steps: Double) = post { scale(-1f, -1f, 2.0.pow(steps).toFloat()) }

    // ---- Camera ----

    private fun post(block: () -> Unit) {
        handler.post { block() }
    }

    private fun follow() {
        centerX = userX
        centerY = userY
        val target = if (navigating && !userBearing.isNaN()) userBearing.toDouble() else 0.0
        rotation = (rotation + Geo.angleDiff(rotation, target) * 0.6 + 360.0) % 360.0
    }

    private fun area(): Rect = if (visible.isEmpty) fullArea else visible

    private fun focalX(): Float = area().exactCenterX()

    private fun focalY(): Float {
        val a = area()
        // While navigating, put the car low on the screen so more of the road ahead shows.
        return if (navigating && mode == Mode.FOLLOW) a.top + a.height() * 0.68f else a.exactCenterY()
    }

    private fun worldPx(z: Double): Double = TILE * density * 2.0.pow(z)

    private fun screenToWorld(sx: Float, sy: Float, fx: Float, fy: Float): Pair<Double, Double> {
        val r = Math.toRadians(rotation)
        val c = cos(r)
        val s = sin(r)
        val dx = (sx - fx).toDouble()
        val dy = (sy - fy).toDouble()
        val wp = worldPx(zoom)
        return (centerX + (dx * c - dy * s) / wp) to (centerY + (dx * s + dy * c) / wp)
    }

    /** Leaves follow/overview mode without moving what is on screen. */
    private fun freeCamera() {
        if (mode == Mode.FREE) return
        val oldFx = focalX()
        val oldFy = focalY()
        mode = Mode.FREE
        val (wx, wy) = screenToWorld(focalX(), focalY(), oldFx, oldFy)
        centerX = wx
        centerY = wy
    }

    private fun pan(dx: Float, dy: Float) {
        freeCamera()
        val r = Math.toRadians(rotation)
        val c = cos(r)
        val s = sin(r)
        val wp = worldPx(zoom)
        centerX = (centerX + (dx * c - dy * s) / wp).mod(1.0)
        centerY = (centerY + (dx * s + dy * c) / wp).coerceIn(0.0, 1.0)
        requestRender()
    }

    private fun scale(focusX: Float, focusY: Float, factor: Float) {
        if (factor <= 0f || factor.isNaN()) return
        val newZoom = (zoom + ln(factor.toDouble()) / ln(2.0)).coerceIn(MIN_ZOOM, MAX_ZOOM)
        if (mode == Mode.OVERVIEW) mode = Mode.FREE
        if (mode == Mode.FOLLOW || focusX < 0f || focusY < 0f) {
            zoom = newZoom // about the focal point
        } else {
            val fx = focalX()
            val fy = focalY()
            val (wx, wy) = screenToWorld(focusX, focusY, fx, fy)
            zoom = newZoom
            val r = Math.toRadians(rotation)
            val c = cos(r)
            val s = sin(r)
            val dx = (focusX - fx).toDouble()
            val dy = (focusY - fy).toDouble()
            val wp = worldPx(zoom)
            centerX = wx - (dx * c - dy * s) / wp
            centerY = wy - (dx * s + dy * c) / wp
        }
        requestRender()
    }

    private fun fitOverview() {
        val b = overviewBounds ?: return
        val a = area()
        if (a.width() <= 0 || a.height() <= 0) return
        val pad = 48f * density
        val w = max(1f, a.width() - 2 * pad)
        val h = max(1f, a.height() - 2 * pad)
        val unit = TILE * density
        val spanX = max(b[2] - b[0], 1e-9)
        val spanY = max(b[3] - b[1], 1e-9)
        zoom = min(log2(w / (spanX * unit)), log2(h / (spanY * unit))).coerceIn(MIN_ZOOM, 17.0)
        centerX = (b[0] + b[2]) / 2
        centerY = (b[1] + b[3]) / 2
        rotation = 0.0
        mode = Mode.OVERVIEW
    }

    private fun setDestinationOnThread(p: GeoPoint) {
        hasDestination = true
        destX = WebMercator.x(p.lon)
        destY = WebMercator.y(p.lat)
    }

    private fun toLine(route: Route): DoubleArray {
        val g = route.geometry
        val out = DoubleArray(g.size * 2)
        g.forEachIndexed { i, p ->
            out[2 * i] = WebMercator.x(p.lon)
            out[2 * i + 1] = WebMercator.y(p.lat)
        }
        return out
    }

    private fun bounds(): DoubleArray? {
        var minX = Double.MAX_VALUE
        var minY = Double.MAX_VALUE
        var maxX = -Double.MAX_VALUE
        var maxY = -Double.MAX_VALUE
        fun add(x: Double, y: Double) {
            minX = min(minX, x)
            minY = min(minY, y)
            maxX = max(maxX, x)
            maxY = max(maxY, y)
        }
        lines.forEach { line -> for (i in line.indices step 2) add(line[i], line[i + 1]) }
        if (hasUser) add(userX, userY)
        return if (minX <= maxX) doubleArrayOf(minX, minY, maxX, maxY) else null
    }

    private fun vertexAt(cumulative: DoubleArray, distance: Double): Int {
        var lo = 0
        var hi = cumulative.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (cumulative[mid] <= distance) lo = mid else hi = mid - 1
        }
        return lo
    }

    // ---- Drawing ----

    private fun requestRender() {
        if (renderQueued) return
        renderQueued = true
        handler.post {
            renderQueued = false
            render()
        }
    }

    private fun render() {
        val s = surface ?: return
        if (!s.isValid || surfaceW == 0 || surfaceH == 0) return
        val canvas = try {
            s.lockCanvas(null)
        } catch (e: Exception) {
            Log.w(TAG, "lockCanvas failed", e)
            return
        }
        try {
            draw(canvas)
        } finally {
            runCatching { s.unlockCanvasAndPost(canvas) }
        }
    }

    private fun draw(canvas: Canvas) {
        canvas.drawColor(if (dark) BG_NIGHT else BG_DAY)
        val fx = focalX()
        val fy = focalY()
        val wp = worldPx(zoom)
        canvas.save()
        canvas.rotate((-rotation).toFloat(), fx, fy)
        drawTiles(canvas, fx, fy)
        lines.forEachIndexed { i, line ->
            if (i != selected) drawLine(canvas, line, 0, fx, fy, wp, ALT_COLOR, ALT_CASING, 7f)
        }
        lines.getOrNull(selected)?.let { drawLine(canvas, it, drivenVertex, fx, fy, wp, ROUTE_COLOR, ROUTE_CASING, 9f) }
        if (hasDestination) drawDestination(canvas, fx, fy, wp)
        if (hasUser) drawUser(canvas, fx, fy, wp)
        canvas.restore()
        drawAttribution(canvas)
    }

    private fun drawTiles(canvas: Canvas, fx: Float, fy: Float) {
        val z = floor(zoom).toInt().coerceIn(0, MAX_TILE_ZOOM)
        val n = 1 shl z
        val tileSize = TILE * density * 2.0.pow(zoom - z)
        val worldSize = tileSize * n
        val cx = centerX * worldSize
        val cy = centerY * worldSize

        // Bounding box, in world pixels around the camera, of the rotated screen.
        val r = Math.toRadians(rotation)
        val c = cos(r)
        val s = sin(r)
        var minDx = Double.MAX_VALUE
        var maxDx = -Double.MAX_VALUE
        var minDy = Double.MAX_VALUE
        var maxDy = -Double.MAX_VALUE
        for (corner in 0 until 4) {
            val dx = (if (corner and 1 == 0) 0f else surfaceW.toFloat()) - fx
            val dy = (if (corner and 2 == 0) 0f else surfaceH.toFloat()) - fy
            val wx = dx * c - dy * s
            val wy = dx * s + dy * c
            minDx = min(minDx, wx)
            maxDx = max(maxDx, wx)
            minDy = min(minDy, wy)
            maxDy = max(maxDy, wy)
        }
        val minTx = floor((cx + minDx) / tileSize).toInt()
        val maxTx = floor((cx + maxDx) / tileSize).toInt()
        val minTy = max(0, floor((cy + minDy) / tileSize).toInt())
        val maxTy = min(n - 1, floor((cy + maxDy) / tileSize).toInt())

        val size = tileSize.toFloat()
        for (ty in minTy..maxTy) {
            for (tx in minTx..maxTx) {
                val x = Math.floorMod(tx, n)
                val left = (tx * tileSize - cx + fx).toFloat()
                val top = (ty * tileSize - cy + fy).toFloat()
                dst.set(left, top, left + size + 0.5f, top + size + 0.5f) // overlap hides seams
                val key = TileCache.Key(z, x, ty)
                val bitmap = tiles.get(key)
                if (bitmap != null) {
                    canvas.drawBitmap(bitmap, null, dst, tilePaint)
                } else {
                    tiles.request(key)
                    drawFromParent(canvas, z, x, ty)
                }
            }
        }
    }

    /** While a tile loads, stretch the matching part of a cached lower-zoom tile. */
    private fun drawFromParent(canvas: Canvas, z: Int, x: Int, y: Int) {
        for (dz in 1..min(z, 6)) {
            val parent = tiles.get(TileCache.Key(z - dz, x shr dz, y shr dz)) ?: continue
            val part = parent.width shr dz
            if (part < 1) return
            val mask = (1 shl dz) - 1
            val sx = (x and mask) * part
            val sy = (y and mask) * part
            src.set(sx, sy, sx + part, sy + part)
            canvas.drawBitmap(parent, src, dst, tilePaint)
            return
        }
    }

    private fun drawLine(
        canvas: Canvas,
        line: DoubleArray,
        startVertex: Int,
        fx: Float,
        fy: Float,
        wp: Double,
        color: Int,
        casing: Int,
        widthDp: Float,
    ) {
        val count = line.size / 2
        if (count < 2 || startVertex >= count - 1) return
        path.rewind()
        // Start the remaining route at the car rather than at the vertex behind it.
        val fromCar = startVertex > 0 && hasUser
        var lastX = (((if (fromCar) userX else line[2 * startVertex]) - centerX) * wp + fx).toFloat()
        var lastY = (((if (fromCar) userY else line[2 * startVertex + 1]) - centerY) * wp + fy).toFloat()
        path.moveTo(lastX, lastY)
        for (i in startVertex + 1 until count) {
            val x = ((line[2 * i] - centerX) * wp + fx).toFloat()
            val y = ((line[2 * i + 1] - centerY) * wp + fy).toFloat()
            if (i != count - 1 && abs(x - lastX) + abs(y - lastY) < 2f) continue
            path.lineTo(x, y)
            lastX = x
            lastY = y
        }
        casingPaint.color = casing
        casingPaint.strokeWidth = (widthDp + 4f) * density
        canvas.drawPath(path, casingPaint)
        linePaint.color = color
        linePaint.strokeWidth = widthDp * density
        canvas.drawPath(path, linePaint)
    }

    private fun drawDestination(canvas: Canvas, fx: Float, fy: Float, wp: Double) {
        val x = ((destX - centerX) * wp + fx).toFloat()
        val y = ((destY - centerY) * wp + fy).toFloat()
        val d = density
        fillPaint.color = DEST_COLOR
        canvas.drawCircle(x, y, 11f * d, fillPaint)
        outlinePaint.color = Color.WHITE
        outlinePaint.strokeWidth = 3f * d
        canvas.drawCircle(x, y, 11f * d, outlinePaint)
        fillPaint.color = Color.WHITE
        canvas.drawCircle(x, y, 4f * d, fillPaint)
    }

    private fun drawUser(canvas: Canvas, fx: Float, fy: Float, wp: Double) {
        val x = ((userX - centerX) * wp + fx).toFloat()
        val y = ((userY - centerY) * wp + fy).toFloat()
        val d = density
        outlinePaint.color = Color.WHITE
        outlinePaint.strokeWidth = 3f * d
        fillPaint.color = USER_COLOR
        if (userBearing.isNaN()) {
            canvas.drawCircle(x, y, 9f * d, fillPaint)
            canvas.drawCircle(x, y, 9f * d, outlinePaint)
            return
        }
        canvas.save()
        canvas.rotate(userBearing, x, y) // the canvas is already in map orientation
        path.rewind()
        path.moveTo(x, y - 17f * d)
        path.lineTo(x + 12f * d, y + 13f * d)
        path.lineTo(x, y + 6f * d)
        path.lineTo(x - 12f * d, y + 13f * d)
        path.close()
        canvas.drawPath(path, fillPaint)
        canvas.drawPath(path, outlinePaint)
        canvas.restore()
    }

    /** OpenStreetMap's licence requires visible attribution on the map. */
    private fun drawAttribution(canvas: Canvas) {
        val a = if (stable.isEmpty) area() else stable
        val d = density
        textPaint.textSize = 11f * d
        val text = ATTRIBUTION
        val w = textPaint.measureText(text)
        val left = a.left + 6f * d
        val bottom = a.bottom - 6f * d
        fillPaint.color = if (dark) 0x99000000.toInt() else 0x99FFFFFF.toInt()
        canvas.drawRect(left, bottom - 15f * d, left + w + 8f * d, bottom, fillPaint)
        textPaint.color = if (dark) 0xFFDDDDDD.toInt() else 0xFF333333.toInt()
        canvas.drawText(text, left + 4f * d, bottom - 4f * d, textPaint)
    }

    private fun strokePaint() = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private companion object {
        const val TAG = "MapRenderer"
        const val TILE = 256.0
        const val MIN_ZOOM = 3.0
        const val MAX_ZOOM = 20.0
        const val MAX_TILE_ZOOM = 19
        const val NAV_ZOOM = 16.5
        const val BROWSE_ZOOM = 15.0
        const val ATTRIBUTION = "© OpenStreetMap"
        val TBILISI = GeoPoint(41.7151, 44.8271)

        val BG_DAY = 0xFFF2EFE9.toInt()
        val BG_NIGHT = 0xFF1B1F23.toInt()
        val ROUTE_COLOR = 0xFF1A73E8.toInt()
        val ROUTE_CASING = 0xFF0B47A1.toInt()
        val ALT_COLOR = 0xFFA6B4C8.toInt()
        val ALT_CASING = 0xFF5F6B7A.toInt()
        val USER_COLOR = 0xFF1A73E8.toInt()
        val DEST_COLOR = 0xFFD93025.toInt()

        /** Night map: invert, rotate hue back by 180° (water stays blue), dim. */
        val DARK_TILES = ColorMatrixColorFilter(
            ColorMatrix().apply {
                postConcat(
                    ColorMatrix(
                        floatArrayOf(
                            -1f, 0f, 0f, 0f, 255f,
                            0f, -1f, 0f, 0f, 255f,
                            0f, 0f, -1f, 0f, 255f,
                            0f, 0f, 0f, 1f, 0f,
                        ),
                    ),
                )
                postConcat(hueRotation(180.0))
                postConcat(ColorMatrix().apply { setScale(0.85f, 0.85f, 0.9f, 1f) })
            },
        )

        /** Hue rotation matrix (W3C filter-effects definition). */
        fun hueRotation(degrees: Double): ColorMatrix {
            val r = Math.toRadians(degrees)
            val c = cos(r).toFloat()
            val s = sin(r).toFloat()
            return ColorMatrix(
                floatArrayOf(
                    0.213f + c * 0.787f - s * 0.213f, 0.715f - c * 0.715f - s * 0.715f, 0.072f - c * 0.072f + s * 0.928f, 0f, 0f,
                    0.213f - c * 0.213f + s * 0.143f, 0.715f + c * 0.285f + s * 0.140f, 0.072f - c * 0.072f - s * 0.283f, 0f, 0f,
                    0.213f - c * 0.213f - s * 0.787f, 0.715f - c * 0.715f + s * 0.715f, 0.072f + c * 0.928f + s * 0.072f, 0f, 0f,
                    0f, 0f, 0f, 1f, 0f,
                ),
            )
        }
    }
}
