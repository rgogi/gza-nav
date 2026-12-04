package ge.gza.nav

import android.app.Application
import android.content.Context
import ge.gza.nav.data.GeocodingService
import ge.gza.nav.data.Http
import ge.gza.nav.data.RecentPlaces
import ge.gza.nav.data.RoutingService
import ge.gza.nav.location.LocationSource
import ge.gza.nav.voice.GeorgianVoice
import okhttp3.Dispatcher
import okhttp3.OkHttpClient

class GzaApp : Application() {
    lateinit var services: Services
        private set

    override fun onCreate() {
        super.onCreate()
        services = Services(this)
    }
}

/** Process-wide singletons shared by the car session and the phone screen. */
class Services(app: Application) {
    val http: OkHttpClient = Http.create(app)

    /** Tiles get their own dispatcher so that map downloads never starve routing requests. */
    val tileHttp: OkHttpClient = http.newBuilder()
        .dispatcher(Dispatcher().apply { maxRequestsPerHost = 2 })
        .build()

    val routing = RoutingService(http, BuildConfig.OSRM_URL)
    val geocoding = GeocodingService(http, BuildConfig.NOMINATIM_URL)
    val recents = RecentPlaces(app)
    val location = LocationSource(app)
    val voice = GeorgianVoice(app)
}

val Context.services: Services
    get() = (applicationContext as GzaApp).services
