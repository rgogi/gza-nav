package ge.gza.nav.nav

import android.location.Location
import android.os.SystemClock
import android.util.Log
import androidx.car.app.CarContext
import androidx.car.app.navigation.NavigationManager
import androidx.car.app.navigation.NavigationManagerCallback
import androidx.car.app.navigation.model.Destination
import androidx.car.app.navigation.model.Trip
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import ge.gza.nav.R
import ge.gza.nav.Services
import ge.gza.nav.car.CarUi
import ge.gza.nav.core.GeoPoint
import ge.gza.nav.core.GeorgianInstructions
import ge.gza.nav.core.GeorgianNumbers
import ge.gza.nav.core.NavEvent
import ge.gza.nav.core.NavigationEngine
import ge.gza.nav.core.Place
import ge.gza.nav.core.Progress
import ge.gza.nav.core.Route
import ge.gza.nav.location.LocationSource
import ge.gza.nav.location.RouteSimulator
import ge.gza.nav.map.MapRenderer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Runs an active trip for one car session: feeds GPS (or the simulator) into the
 * [NavigationEngine], speaks its prompts, recalculates the route after a wrong turn,
 * and keeps the car host informed (trip updates, turn notifications in the background).
 * Main thread only.
 */
class NavigationController(
    private val carContext: CarContext,
    private val services: Services,
    private val renderer: MapRenderer,
    lifecycle: Lifecycle,
) : DefaultLifecycleObserver {

    data class State(
        val destination: Place? = null,
        val route: Route? = null,
        val progress: Progress? = null,
        val rerouting: Boolean = false,
        val arrived: Boolean = false,
    ) {
        val active: Boolean get() = destination != null
    }

    fun interface Listener {
        fun onNavigationState(state: State)
    }

    private val navigationManager: NavigationManager = carContext.getCarService(NavigationManager::class.java)
    private val scope = MainScope()
    private val listeners = CopyOnWriteArraySet<Listener>()
    private val simulator = RouteSimulator { onLocation(it, simulated = true) }
    private val gps = LocationSource.Listener { onLocation(it, simulated = false) }
    private var engine: NavigationEngine? = null
    private var rerouteJob: Job? = null
    private var lastRerouteAt = 0L
    private var lastFix: Location? = null
    private var notifiedStep = -1
    private var autoDrive = false

    var state = State()
        private set

    /** Whether this app is in front on the car screen; when not, turns go out as notifications. */
    var carScreenVisible = true

    val isSimulating: Boolean get() = simulator.isRunning

    init {
        lifecycle.addObserver(this)
        navigationManager.setNavigationManagerCallback(object : NavigationManagerCallback {
            override fun onStopNavigation() = stop()

            // Desktop Head Unit / test hosts: `adb shell dumpsys activity service
            // ge.gza.nav/.car.GzaCarAppService AUTO_DRIVE` drives the current route.
            override fun onAutoDriveEnabled() {
                autoDrive = true
                state.route?.let { if (!simulator.isRunning) simulator.start(it) }
            }
        })
        services.location.addListener(gps)
    }

    override fun onDestroy(owner: LifecycleOwner) {
        stop()
        services.location.removeListener(gps)
        runCatching { navigationManager.clearNavigationManagerCallback() }
        scope.cancel()
    }

    fun addListener(listener: Listener) {
        listeners += listener
    }

    fun removeListener(listener: Listener) {
        listeners -= listener
    }

    fun start(destination: Place, route: Route, simulate: Boolean = false) {
        reset()
        val e = NavigationEngine(route)
        engine = e
        state = State(destination = destination, route = route, progress = e.initialProgress())
        services.recents.add(destination)
        navigationManager.navigationStarted()
        NavigationService.start(carContext)
        renderer.startNavigation(route)
        if (simulate || autoDrive) {
            simulator.start(route)
        } else {
            services.location.last?.let { onLocation(it, simulated = false) }
        }
        publish()
    }

    fun stop() {
        if (!state.active) return
        reset()
        state = State()
        publish()
    }

    fun toggleSimulation() {
        if (simulator.isRunning) {
            simulator.stop()
        } else {
            state.route?.let { simulator.start(it) }
        }
    }

    private fun reset() {
        rerouteJob?.cancel()
        rerouteJob = null
        simulator.stop()
        engine = null
        notifiedStep = -1
        navigationManager.navigationEnded()
        NavigationService.stop(carContext)
        renderer.stopNavigation()
    }

    private fun onLocation(location: Location, simulated: Boolean) {
        if (simulated != simulator.isRunning) return // ignore real GPS while simulating
        lastFix = location
        val point = GeoPoint(location.latitude, location.longitude)
        val bearing = if (location.hasBearing()) location.bearing else null
        val e = engine
        if (e == null || state.arrived) {
            renderer.updateLocation(point, bearing)
            return
        }
        val (progress, events) = e.update(
            position = point,
            gpsSpeedMps = if (location.hasSpeed()) location.speed.toDouble() else null,
            gpsBearing = bearing?.toDouble(),
            accuracyMeters = if (location.hasAccuracy()) location.accuracy.toDouble() else null,
        )
        renderer.updateLocation(progress.location, progress.bearing.toFloat())
        renderer.setProgress(progress.distanceAlong)
        state = state.copy(progress = progress)
        for (event in events) {
            when (event) {
                is NavEvent.Speak -> services.voice.speak(event.text)
                NavEvent.OffRoute -> reroute()
                NavEvent.Arrived -> arrive()
            }
        }
        if (!state.arrived) updateTrip(progress)
        publish()
    }

    private fun updateTrip(p: Progress) {
        val route = state.route ?: return
        val destination = state.destination ?: return
        val next = route.steps.getOrNull(p.nextStepIndex) ?: return
        val trip = Trip.Builder()
            .addStep(CarUi.step(carContext, next), CarUi.estimate(p.distanceToManeuver, p.secondsToManeuver))
            .addDestination(
                Destination.Builder()
                    .setName(destination.name.ifBlank { carContext.getString(R.string.destination) })
                    .apply { if (destination.address.isNotBlank()) setAddress(destination.address) }
                    .build(),
                CarUi.estimate(p.remainingMeters, p.remainingSeconds),
            )
            .apply { route.steps[p.stepIndex].road.takeIf { it.isNotEmpty() }?.let { setCurrentRoad(it) } }
            .build()
        runCatching { navigationManager.updateTrip(trip) }.onFailure { Log.w(TAG, "updateTrip failed", it) }

        val newManeuver = p.nextStepIndex != notifiedStep
        notifiedStep = p.nextStepIndex
        NavigationService.update(
            context = carContext,
            title = GeorgianNumbers.display(p.distanceToManeuver),
            text = GeorgianInstructions.text(next),
            icon = CarUi.maneuverIcon(next.maneuver),
            alert = newManeuver && !carScreenVisible,
            showInCar = !carScreenVisible,
        )
    }

    private fun reroute() {
        val destination = state.destination ?: return
        val fix = lastFix ?: return
        if (rerouteJob?.isActive == true) return // a request or a retry is already pending
        val wait = REROUTE_INTERVAL_MS - (SystemClock.elapsedRealtime() - lastRerouteAt)
        if (wait > 0) {
            scheduleReroute(wait)
            return
        }
        lastRerouteAt = SystemClock.elapsedRealtime()
        services.voice.speak(GeorgianInstructions.REROUTING)
        state = state.copy(rerouting = true)
        publish()

        val from = GeoPoint(fix.latitude, fix.longitude)
        val heading = if (fix.hasBearing() && fix.hasSpeed() && fix.speed > 2f) fix.bearing.toDouble() else null
        rerouteJob = scope.launch {
            val route = try {
                services.routing.route(from, destination.location, heading, alternatives = false).firstOrNull()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Reroute failed", e)
                null
            }
            if (state.destination !== destination) return@launch
            if (route != null) {
                val e = NavigationEngine(route, announceStart = false)
                engine = e
                notifiedStep = -1
                state = state.copy(route = route, progress = e.initialProgress(), rerouting = false)
                renderer.updateRoute(route)
                if (simulator.isRunning) simulator.switchRoute(route)
                publish()
                lastFix?.let { onLocation(it, simulator.isRunning) }
            } else {
                state = state.copy(rerouting = false)
                publish()
                // The engine reports leaving the route only once, so keep trying while off it.
                delay(REROUTE_INTERVAL_MS)
                rerouteJob = null
                if (state.progress?.offRoute == true && !state.arrived) reroute()
            }
        }
    }

    private fun scheduleReroute(delayMs: Long) {
        rerouteJob = scope.launch {
            delay(delayMs)
            rerouteJob = null
            if (state.progress?.offRoute == true && !state.arrived) reroute()
        }
    }

    private fun arrive() {
        state = state.copy(arrived = true)
        simulator.stop()
        rerouteJob?.cancel()
        navigationManager.navigationEnded()
        NavigationService.stop(carContext)
    }

    private fun publish() {
        val s = state
        listeners.forEach { it.onNavigationState(s) }
    }

    private companion object {
        const val TAG = "NavigationController"
        const val REROUTE_INTERVAL_MS = 8_000L
    }
}
