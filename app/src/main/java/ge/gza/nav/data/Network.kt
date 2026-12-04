package ge.gza.nav.data

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import ge.gza.nav.BuildConfig
import ge.gza.nav.core.GeoPoint
import ge.gza.nav.core.NominatimParser
import ge.gza.nav.core.OsrmParser
import ge.gza.nav.core.Place
import ge.gza.nav.core.Route
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Cache
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.roundToInt

object Http {
    /** The OSM usage policies require an identifying User-Agent with contact details. */
    val userAgent = "GzaNav/${BuildConfig.VERSION_NAME} (Android Auto; ${BuildConfig.CONTACT_EMAIL})"

    fun create(context: Context): OkHttpClient = OkHttpClient.Builder()
        .cache(Cache(File(context.cacheDir, "http"), 150L * 1024 * 1024))
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            chain.proceed(
                chain.request().newBuilder()
                    .header("User-Agent", userAgent)
                    .header("Accept-Language", "ka,en;q=0.5")
                    .build(),
            )
        }
        .build()
}

/** Suspends until the response body arrives. Error bodies are returned too (OSRM explains errors in JSON). */
suspend fun OkHttpClient.fetch(url: HttpUrl): String = suspendCancellableCoroutine { cont ->
    val call = newCall(Request.Builder().url(url).build())
    cont.invokeOnCancellation { call.cancel() }
    call.enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (cont.isActive) cont.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            response.use {
                val body = it.body?.string().orEmpty()
                when {
                    !cont.isActive -> Unit
                    !it.isSuccessful && body.isBlank() -> cont.resumeWithException(IOException("HTTP ${it.code}"))
                    else -> cont.resume(body)
                }
            }
        }
    })
}

/** Driving routes from an OSRM server. */
class RoutingService(private val http: OkHttpClient, private val baseUrl: String) {

    suspend fun route(
        from: GeoPoint,
        to: GeoPoint,
        bearing: Double? = null,
        alternatives: Boolean = true,
    ): List<Route> {
        val coordinates = "${from.lon},${from.lat};${to.lon},${to.lat}"
        val url = "${baseUrl.trimEnd('/')}/route/v1/driving/$coordinates".toHttpUrl().newBuilder()
            .addEncodedQueryParameter("overview", "false")
            .addEncodedQueryParameter("steps", "true")
            .addEncodedQueryParameter("geometries", "polyline6")
            .addEncodedQueryParameter("alternatives", alternatives.toString())
            .apply {
                // Prefer leaving in the direction we are already driving (used when rerouting).
                if (bearing != null) addEncodedQueryParameter("bearings", "${bearing.roundToInt().mod(360)},60;")
            }
            .build()
        val body = http.fetch(url)
        return withContext(Dispatchers.Default) { OsrmParser.parse(body) }
    }
}

/**
 * Address search with Nominatim, Georgian names first. Nominatim allows at most one request
 * per second and no search-as-you-type, so requests are spaced and only sent on submit.
 */
class GeocodingService(private val http: OkHttpClient, private val baseUrl: String) {
    private val mutex = Mutex()
    private var lastRequestAt = 0L

    suspend fun search(query: String, near: GeoPoint?): List<Place> {
        val url = "${baseUrl.trimEnd('/')}/search".toHttpUrl().newBuilder()
            .addQueryParameter("q", query)
            .addQueryParameter("format", "jsonv2")
            .addQueryParameter("accept-language", "ka")
            .addQueryParameter("countrycodes", "ge")
            .addQueryParameter("limit", "10")
            .apply {
                if (near != null) {
                    val d = 0.4 // roughly 40 km: ranks nearby results higher without excluding others
                    addQueryParameter("viewbox", "${near.lon - d},${near.lat + d},${near.lon + d},${near.lat - d}")
                }
            }
            .build()
        mutex.withLock {
            val wait = lastRequestAt + 1_100 - SystemClock.elapsedRealtime()
            if (wait > 0) delay(wait)
            lastRequestAt = SystemClock.elapsedRealtime()
        }
        val body = http.fetch(url)
        return withContext(Dispatchers.Default) { NominatimParser.parse(body) }
    }
}

/** The last ten destinations, newest first. */
class RecentPlaces(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("recent_places", Context.MODE_PRIVATE)

    fun list(): List<Place> {
        val raw = prefs.getString(KEY, null) ?: return emptyList()
        return runCatching {
            (Json.parseToJsonElement(raw) as JsonArray).mapNotNull { e ->
                val o = e.jsonObject
                val lat = o["lat"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
                val lon = o["lon"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
                Place(
                    name = o["name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    address = o["address"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    location = GeoPoint(lat, lon),
                )
            }
        }.getOrDefault(emptyList())
    }

    fun add(place: Place) {
        val updated = (listOf(place) + list().filterNot { it.sameAs(place) }).take(MAX)
        val json = buildJsonArray {
            updated.forEach { p ->
                add(
                    buildJsonObject {
                        put("name", p.name)
                        put("address", p.address)
                        put("lat", p.location.lat)
                        put("lon", p.location.lon)
                    },
                )
            }
        }
        prefs.edit().putString(KEY, json.toString()).apply()
    }

    private fun Place.sameAs(other: Place) =
        name == other.name && kotlin.math.abs(location.lat - other.location.lat) < 1e-4 &&
            kotlin.math.abs(location.lon - other.location.lon) < 1e-4

    private companion object {
        const val KEY = "places"
        const val MAX = 10
    }
}
