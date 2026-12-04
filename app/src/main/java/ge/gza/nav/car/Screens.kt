package ge.gza.nav.car

import android.Manifest
import android.text.SpannableString
import androidx.activity.OnBackPressedCallback
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarColor
import androidx.car.app.model.DistanceSpan
import androidx.car.app.model.DurationSpan
import androidx.car.app.model.ItemList
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.ParkedOnlyOnClickListener
import androidx.car.app.model.Row
import androidx.car.app.model.SearchTemplate
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.MessageInfo
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.navigation.model.RoutePreviewNavigationTemplate
import androidx.car.app.navigation.model.RoutingInfo
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import ge.gza.nav.BuildConfig
import ge.gza.nav.R
import ge.gza.nav.core.Geo
import ge.gza.nav.core.GeoPoint
import ge.gza.nav.core.GeoUri
import ge.gza.nav.core.GeorgianNumbers
import ge.gza.nav.core.Place
import ge.gza.nav.core.Route
import ge.gza.nav.nav.NavigationController
import ge.gza.nav.services
import ge.gza.nav.voice.GeorgianVoice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private fun CarContext.currentPosition(): GeoPoint? =
    services.location.last?.let { GeoPoint(it.latitude, it.longitude) }

/** Map with a search button: the app's start screen. */
class HomeScreen(carContext: CarContext, private val session: GzaSession) : Screen(carContext) {

    override fun onGetTemplate(): Template =
        NavigationTemplate.Builder()
            .setActionStrip(
                ActionStrip.Builder()
                    .addAction(
                        Action.Builder()
                            .setTitle(carContext.getString(R.string.car_search))
                            .setIcon(CarUi.icon(carContext, R.drawable.ic_search))
                            .setOnClickListener { screenManager.push(SearchScreen(carContext, session)) }
                            .build(),
                    )
                    .build(),
            )
            .setMapActionStrip(CarUi.mapActions(carContext, session.renderer))
            .build()
}

/**
 * Address search (Georgian results first) that lists recent destinations until a search is
 * submitted, so a destination can be picked while driving, when the keyboard is locked.
 */
class SearchScreen(
    carContext: CarContext,
    private val session: GzaSession,
    initialQuery: String? = null,
) : Screen(carContext) {

    private val services = carContext.services
    private var query = initialQuery.orEmpty()
    private var results: List<Place>? = null
    private var loading = false
    private var failed = false
    private var job: Job? = null

    init {
        if (query.isNotBlank()) search(query)
    }

    override fun onGetTemplate(): Template {
        val recents = services.recents.list()
        val builder = SearchTemplate.Builder(object : SearchTemplate.SearchCallback {
            override fun onSearchTextChanged(searchText: String) {
                // No search-as-you-type: Nominatim's usage policy forbids autocomplete.
                query = searchText
                if (searchText.isEmpty() && results != null) {
                    results = null
                    failed = false
                    invalidate()
                }
            }

            override fun onSearchSubmitted(searchText: String) = search(searchText)
        })
            .setHeaderAction(Action.BACK)
            .setSearchHint(carContext.getString(R.string.car_search_hint))
            .setShowKeyboardByDefault(results == null && recents.isEmpty())
        if (query.isNotEmpty()) builder.setInitialSearchText(query)
        if (loading) builder.setLoading(true) else builder.setItemList(placeList(results ?: recents))
        return builder.build()
    }

    private fun placeList(places: List<Place>): ItemList {
        val here = carContext.currentPosition()
        val limit = carContext.getCarService(ConstraintManager::class.java)
            .getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_LIST)
        val list = ItemList.Builder()
        places.take(limit).forEach { place ->
            val details = buildList {
                if (here != null) add(GeorgianNumbers.display(Geo.distanceMeters(here, place.location)))
                if (place.name.isNotBlank() && place.address.isNotBlank()) add(place.address)
            }.joinToString(" · ")
            val row = Row.Builder()
                .setTitle(place.name.ifBlank { place.address }.ifBlank { carContext.getString(R.string.destination) })
                .setOnClickListener { screenManager.push(RoutePreviewScreen(carContext, session, place)) }
            if (details.isNotEmpty()) row.addText(details)
            if (results == null) row.setImage(CarUi.icon(carContext, R.drawable.ic_history))
            list.addItem(row.build())
        }
        list.setNoItemsMessage(
            carContext.getString(
                when {
                    failed -> R.string.car_search_error
                    results != null -> R.string.car_no_results
                    else -> R.string.car_no_recent
                },
            ),
        )
        return list.build()
    }

    private fun search(text: String) {
        val q = text.trim()
        if (q.isEmpty()) return
        query = q
        GeoUri.parseCoordinates(q)?.let { point ->
            screenManager.push(RoutePreviewScreen(carContext, session, Place(q, "", point)))
            return
        }
        job?.cancel()
        loading = true
        failed = false
        invalidate()
        job = lifecycleScope.launch {
            results = try {
                services.geocoding.search(q, carContext.currentPosition())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed = true
                emptyList()
            }
            loading = false
            invalidate()
        }
    }
}

/** Routes to the destination (fastest first) drawn on the map, and a Start button. */
@Suppress("DEPRECATION") // RoutePreviewNavigationTemplate works on every host version.
class RoutePreviewScreen(
    carContext: CarContext,
    private val session: GzaSession,
    private val destination: Place,
) : Screen(carContext) {

    private val services = carContext.services
    private val title = destination.name.ifBlank { carContext.getString(R.string.destination) }
    private var routes: List<Route>? = null
    private var selected = 0
    private var error: String? = null

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                routes?.let { session.renderer.showRoutes(it, selected) }
            }

            override fun onDestroy(owner: LifecycleOwner) {
                session.renderer.clearRoutes()
            }
        })
        load()
    }

    private fun load() {
        error = null
        routes = null
        invalidate()
        lifecycleScope.launch {
            // Wait briefly for a first GPS fix.
            var from = carContext.currentPosition()
            var waited = 0
            while (from == null && waited < 15_000) {
                delay(500)
                waited += 500
                from = carContext.currentPosition()
            }
            if (from == null) {
                error = carContext.getString(R.string.car_waiting_location)
                invalidate()
                return@launch
            }
            try {
                val found = services.routing.route(from, destination.location)
                if (found.isEmpty()) {
                    error = carContext.getString(R.string.car_route_error)
                } else {
                    routes = found
                    selected = 0
                    session.renderer.showRoutes(found, 0)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = carContext.getString(R.string.car_route_error)
            }
            invalidate()
        }
    }

    override fun onGetTemplate(): Template {
        error?.let { message ->
            return MessageTemplate.Builder(message)
                .setTitle(title)
                .setHeaderAction(Action.BACK)
                .addAction(
                    Action.Builder()
                        .setTitle(carContext.getString(R.string.car_retry))
                        .setOnClickListener { load() }
                        .build(),
                )
                .build()
        }

        val builder = RoutePreviewNavigationTemplate.Builder()
            .setTitle(title)
            .setHeaderAction(Action.BACK)
            .setMapActionStrip(CarUi.mapActions(carContext, session.renderer))
        val found = routes ?: return builder.setLoading(true).build()

        val list = ItemList.Builder()
            .setOnSelectedListener { index ->
                selected = index
                session.renderer.selectRoute(index)
            }
            .setSelectedIndex(selected)
        found.forEachIndexed { i, route ->
            // The host replaces the spans with localized duration and distance.
            val rowTitle = SpannableString(" ").apply { setSpan(DurationSpan.create(route.durationSeconds.toLong()), 0, 1, 0) }
            val label = carContext.getString(if (i == 0) R.string.car_route_fastest else R.string.car_route_alternative)
            val text = SpannableString(" · $label").apply {
                setSpan(DistanceSpan.create(CarUi.distance(route.lengthMeters)), 0, 1, 0)
            }
            val row = Row.Builder().setTitle(rowTitle).addText(text)
            if (route.summary.isNotBlank()) row.addText(route.summary)
            list.addItem(row.build())
        }
        builder.setItemList(list.build())
            .setNavigateAction(
                Action.Builder()
                    .setTitle(carContext.getString(R.string.car_start))
                    .setBackgroundColor(CarColor.BLUE)
                    .setOnClickListener { start(simulate = false) }
                    .build(),
            )
        if (BuildConfig.DEBUG) {
            builder.setActionStrip(
                ActionStrip.Builder()
                    .addAction(
                        Action.Builder()
                            .setTitle(carContext.getString(R.string.car_simulate))
                            .setOnClickListener { start(simulate = true) }
                            .build(),
                    )
                    .build(),
            )
        }
        return builder.build()
    }

    private fun start(simulate: Boolean) {
        val route = routes?.getOrNull(selected) ?: return
        session.navigation.start(destination, route, simulate)
        if (services.voice.status == GeorgianVoice.Status.NO_GEORGIAN) {
            CarToast.makeText(carContext, R.string.car_no_voice, CarToast.LENGTH_LONG).show()
        }
        screenManager.push(NavigationScreen(carContext, session))
    }
}

/** Turn-by-turn guidance. */
class NavigationScreen(
    carContext: CarContext,
    private val session: GzaSession,
) : Screen(carContext), NavigationController.Listener {

    private val nav get() = session.navigation
    private val voice = carContext.services.voice

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                nav.addListener(this@NavigationScreen)
                invalidate()
            }

            override fun onStop(owner: LifecycleOwner) {
                nav.removeListener(this@NavigationScreen)
            }
        })
        // Back does nothing while guiding; "დასრულება" ends the trip.
        carContext.onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (!nav.state.active || nav.state.arrived) finishTrip()
            }
        })
    }

    override fun onNavigationState(state: NavigationController.State) {
        if (!state.active) {
            screenManager.popToRoot() // ended by the host, e.g. another app started navigating
        } else {
            invalidate()
        }
    }

    override fun onGetTemplate(): Template {
        val s = nav.state
        val builder = NavigationTemplate.Builder()
            .setBackgroundColor(CarUi.CARD_COLOR)
            .setActionStrip(actions(s))
            .setMapActionStrip(CarUi.mapActions(carContext, session.renderer))

        val route = s.route
        val progress = s.progress
        when {
            s.arrived -> builder.setNavigationInfo(
                MessageInfo.Builder(carContext.getString(R.string.car_arrived))
                    .apply { s.destination?.name?.takeIf { it.isNotBlank() }?.let { setText(it) } }
                    .setImage(CarUi.icon(carContext, R.drawable.ic_maneuver_destination, tinted = false))
                    .build(),
            )
            s.rerouting || route == null || progress == null ->
                builder.setNavigationInfo(RoutingInfo.Builder().setLoading(true).build())
            else -> {
                val next = route.steps.getOrNull(progress.nextStepIndex)
                if (next == null) {
                    builder.setNavigationInfo(RoutingInfo.Builder().setLoading(true).build())
                } else {
                    val info = RoutingInfo.Builder()
                        .setCurrentStep(CarUi.step(carContext, next), CarUi.distance(progress.distanceToManeuver))
                    // Show the following turn too when it comes soon after this one.
                    val afterIndex = progress.nextStepIndex + 1
                    route.steps.getOrNull(afterIndex)?.let { after ->
                        val gap = route.stepStartMeters[afterIndex] - route.stepStartMeters[progress.nextStepIndex]
                        if (gap < 500.0) info.setNextStep(CarUi.step(carContext, after))
                    }
                    builder.setNavigationInfo(info.build())
                    builder.setDestinationTravelEstimate(CarUi.estimate(progress.remainingMeters, progress.remainingSeconds))
                }
            }
        }
        return builder.build()
    }

    private fun actions(s: NavigationController.State): ActionStrip {
        val strip = ActionStrip.Builder()
            .addAction(
                Action.Builder()
                    .setTitle(carContext.getString(if (s.arrived) R.string.car_finish else R.string.car_stop))
                    .setOnClickListener { finishTrip() }
                    .build(),
            )
        if (!s.arrived) {
            strip.addAction(
                Action.Builder()
                    .setIcon(CarUi.icon(carContext, if (voice.muted) R.drawable.ic_volume_off else R.drawable.ic_volume_on))
                    .setOnClickListener {
                        voice.muted = !voice.muted
                        invalidate()
                    }
                    .build(),
            )
            if (BuildConfig.DEBUG) {
                strip.addAction(
                    Action.Builder()
                        .setTitle(carContext.getString(R.string.car_simulate))
                        .setOnClickListener { nav.toggleSimulation() }
                        .build(),
                )
            }
        }
        return strip.build()
    }

    private fun finishTrip() {
        nav.stop()
        screenManager.popToRoot()
    }
}

/** Asks for location on the phone; the dialog can only be answered while parked. */
class PermissionScreen(
    carContext: CarContext,
    private val onGranted: () -> Unit,
) : Screen(carContext) {

    override fun onGetTemplate(): Template =
        MessageTemplate.Builder(carContext.getString(R.string.car_permission_message))
            .setTitle(carContext.getString(R.string.car_permission_title))
            .setHeaderAction(Action.APP_ICON)
            .addAction(
                Action.Builder()
                    .setTitle(carContext.getString(R.string.car_permission_grant))
                    .setBackgroundColor(CarColor.BLUE)
                    .setOnClickListener(
                        ParkedOnlyOnClickListener.create {
                            carContext.requestPermissions(
                                listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
                            ) { granted, _ ->
                                if (granted.isNotEmpty()) {
                                    onGranted()
                                    finish()
                                } else {
                                    CarToast.makeText(carContext, R.string.car_permission_phone, CarToast.LENGTH_LONG).show()
                                }
                            }
                        },
                    )
                    .build(),
            )
            .build()
}
