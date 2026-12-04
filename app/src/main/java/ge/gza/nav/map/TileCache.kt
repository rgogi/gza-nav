package ge.gza.nav.map

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.util.LruCache
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Raster map tiles: memory LRU on top of OkHttp's disk cache, which honours the tile
 * server's cache headers (required by the OpenStreetMap tile policy).
 */
class TileCache(
    private val http: OkHttpClient,
    private val urlTemplate: String,
    private val onTileLoaded: () -> Unit,
) {
    data class Key(val z: Int, val x: Int, val y: Int)

    private val memory = object : LruCache<Key, Bitmap>(memoryBudget()) {
        override fun sizeOf(key: Key, value: Bitmap): Int = value.byteCount
    }
    private val inFlight: MutableSet<Key> = ConcurrentHashMap.newKeySet()
    private val failedAt = ConcurrentHashMap<Key, Long>()

    fun get(key: Key): Bitmap? = memory.get(key)

    fun request(key: Key) {
        if (memory.get(key) != null) return
        val failed = failedAt[key]
        if (failed != null && SystemClock.elapsedRealtime() - failed < RETRY_MS) return
        // Skip when the queue is long (fast panning); visible tiles are re-requested next frame.
        if (http.dispatcher.queuedCallsCount() > MAX_QUEUED) return
        if (!inFlight.add(key)) return

        val url = urlTemplate
            .replace("{z}", key.z.toString())
            .replace("{x}", key.x.toString())
            .replace("{y}", key.y.toString())
        http.newCall(Request.Builder().url(url).build()).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                failedAt[key] = SystemClock.elapsedRealtime()
                inFlight.remove(key)
            }

            override fun onResponse(call: Call, response: Response) {
                response.use {
                    val bitmap = if (it.isSuccessful) {
                        it.body?.bytes()?.let { bytes -> BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }
                    } else {
                        null
                    }
                    if (bitmap != null) {
                        memory.put(key, bitmap)
                        failedAt.remove(key)
                    } else {
                        failedAt[key] = SystemClock.elapsedRealtime()
                    }
                }
                inFlight.remove(key)
                onTileLoaded()
            }
        })
    }

    fun clearMemory() = memory.evictAll()

    private companion object {
        const val RETRY_MS = 15_000L
        const val MAX_QUEUED = 48

        fun memoryBudget(): Int =
            (Runtime.getRuntime().maxMemory() / 8).coerceAtMost(64L * 1024 * 1024).toInt()
    }
}
