package ge.gza.nav.car

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import androidx.car.app.CarAppService
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.ScreenManager
import androidx.car.app.Session
import androidx.car.app.SessionInfo
import androidx.car.app.validation.HostValidator
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import ge.gza.nav.R
import ge.gza.nav.core.GeoUri
import ge.gza.nav.core.Place
import ge.gza.nav.location.hasLocationPermission
import ge.gza.nav.map.MapRenderer
import ge.gza.nav.nav.NavigationController
import ge.gza.nav.services

/** Entry point the Android Auto host binds to. */
class GzaCarAppService : CarAppService() {

    override fun createHostValidator(): HostValidator =
        if ((applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
        } else {
            HostValidator.Builder(applicationContext)
                .addAllowedHosts(androidx.car.app.R.array.hosts_allowlist_sample)
                .build()
        }

    override fun onCreateSession(sessionInfo: SessionInfo): Session = GzaSession()

    @Deprecated("Used by hosts below Car API level 6")
    override fun onCreateSession(): Session = GzaSession()
}

/** One connection to a car screen. Owns the map and the active trip. */
class GzaSession : Session() {

    lateinit var renderer: MapRenderer
        private set
    lateinit var navigation: NavigationController
        private set

    override fun onCreateScreen(intent: Intent): Screen {
        val services = carContext.services
        renderer = MapRenderer(carContext, lifecycle, services.tileHttp)
        renderer.setDarkMode(carContext.isDarkMode)
        navigation = NavigationController(carContext, services, renderer, lifecycle)
        services.voice.start()

        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                navigation.carScreenVisible = true
            }

            override fun onStop(owner: LifecycleOwner) {
                navigation.carScreenVisible = false
            }

            override fun onDestroy(owner: LifecycleOwner) {
                services.location.stop()
            }
        })

        val screens = carContext.getCarService(ScreenManager::class.java)
        val home = HomeScreen(carContext, this)
        if (!carContext.hasLocationPermission()) {
            // Home sits underneath; it shows once the permission screen finishes.
            screens.push(home)
            return PermissionScreen(carContext) { services.location.start() }
        }
        services.location.start()
        val target = navigationTarget(intent)
        if (target != null) {
            screens.push(home)
            return target
        }
        return home
    }

    /** "Hey Google, navigate to …" while the app is already running. */
    override fun onNewIntent(intent: Intent) {
        val target = navigationTarget(intent) ?: return
        val screens = carContext.getCarService(ScreenManager::class.java)
        navigation.stop()
        screens.popToRoot()
        screens.push(target)
    }

    override fun onCarConfigurationChanged(newConfiguration: Configuration) {
        renderer.setDarkMode(carContext.isDarkMode)
    }

    private fun navigationTarget(intent: Intent): Screen? {
        if (intent.action != CarContext.ACTION_NAVIGATE) return null
        val target = GeoUri.parse(intent.dataString) ?: return null
        val point = target.point
        return when {
            point != null -> RoutePreviewScreen(
                carContext,
                this,
                Place(target.label ?: target.query ?: carContext.getString(R.string.destination), "", point),
            )
            !target.query.isNullOrBlank() -> SearchScreen(carContext, this, target.query)
            else -> null
        }
    }
}
