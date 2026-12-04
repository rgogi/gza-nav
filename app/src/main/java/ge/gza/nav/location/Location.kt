package ge.gza.nav.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import ge.gza.nav.core.Route
import java.util.concurrent.CopyOnWriteArraySet

fun Context.hasLocationPermission(): Boolean =
    ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

/**
 * Phone GPS via the platform LocationManager (no Play services needed). When the car
 * shares its own GPS with the phone, Android uses it here automatically.
 * Listeners are called on the main thread.
 */
class LocationSource(private val context: Context) {

    fun interface Listener {
        fun onLocation(location: Location)
    }

    private val manager = context.getSystemService(LocationManager::class.java)
    private val listeners = CopyOnWriteArraySet<Listener>()
    private var running = false
    private var lastGpsAt = 0L

    @Volatile
    var last: Location? = null
        private set

    private val platformListener = object : LocationListener {
        override fun onLocationChanged(location: Location) = deliver(location)

        // Implemented explicitly: these were abstract before Android 11.
        override fun onProviderEnabled(provider: String) = Unit
        override fun onProviderDisabled(provider: String) = Unit

        @Deprecated("Deprecated in Android")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
    }

    fun addListener(listener: Listener) {
        listeners += listener
    }

    fun removeListener(listener: Listener) {
        listeners -= listener
    }

    /** Starts updates; returns false without the location permission. */
    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        if (running) return true
        if (!context.hasLocationPermission()) return false
        val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            .filter { runCatching { manager.isProviderEnabled(it) }.getOrDefault(false) }
        last = providers.mapNotNull { runCatching { manager.getLastKnownLocation(it) }.getOrNull() }
            .maxByOrNull { it.elapsedRealtimeNanos }
        for (provider in providers) {
            runCatching {
                manager.requestLocationUpdates(provider, 1_000L, 0f, platformListener, Looper.getMainLooper())
            }
        }
        running = providers.isNotEmpty()
        return running
    }

    fun stop() {
        if (!running) return
        manager.removeUpdates(platformListener)
        running = false
    }

    private fun deliver(location: Location) {
        val now = SystemClock.elapsedRealtime()
        if (location.provider == LocationManager.GPS_PROVIDER) {
            lastGpsAt = now
        } else if (now - lastGpsAt < 5_000) {
            return // a coarse network fix would only make the puck jump while GPS is working
        }
        last = location
        listeners.forEach { it.onLocation(location) }
    }
}

/**
 * Drives along a route at the router's expected speed, one fix per second.
 * Used for Android Auto's "auto drive" test mode and for demos without moving.
 */
class RouteSimulator(private val onLocation: (Location) -> Unit) {
    private val handler = Handler(Looper.getMainLooper())
    private var route: Route? = null
    private var distance = 0.0

    var isRunning = false
        private set

    private val tick = object : Runnable {
        override fun run() {
            if (!isRunning) return
            step()
            if (isRunning) handler.postDelayed(this, 1_000L)
        }
    }

    fun start(route: Route) {
        this.route = route
        distance = 0.0
        if (!isRunning) {
            isRunning = true
            handler.post(tick)
        }
    }

    /** Continues on a recalculated route from its start (the current position). */
    fun switchRoute(route: Route) {
        this.route = route
        distance = 0.0
    }

    fun stop() {
        isRunning = false
        handler.removeCallbacks(tick)
    }

    private fun step() {
        val r = route ?: return
        val (point, bearing) = r.locate(distance)
        val speed = speedAt(r, distance)
        onLocation(
            Location("simulation").apply {
                latitude = point.lat
                longitude = point.lon
                this.bearing = bearing.toFloat()
                this.speed = speed.toFloat()
                accuracy = 5f
                time = System.currentTimeMillis()
                elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
            },
        )
        distance += speed
        if (distance > r.lengthMeters + 30.0) stop()
    }

    private fun speedAt(r: Route, d: Double): Double {
        var i = r.steps.lastIndex
        while (i > 0 && r.stepStartMeters[i] > d) i--
        val s = r.steps[i]
        val v = if (s.durationSeconds > 0) s.distanceMeters / s.durationSeconds else 13.9
        return v.coerceIn(6.0, 30.0)
    }
}
