package ge.gza.nav.nav

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.annotation.DrawableRes
import androidx.car.app.notification.CarAppExtender
import androidx.car.app.notification.CarPendingIntent
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import ge.gza.nav.R
import ge.gza.nav.car.GzaCarAppService
import ge.gza.nav.phone.MainActivity

/**
 * Foreground service (type "location") that keeps GPS and guidance running while another
 * app is shown on the car screen or the phone is locked. Its notification carries the next
 * turn; with [CarAppExtender] the car shows new turns as heads-up cards.
 */
class NavigationService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = build(
            this,
            getString(R.string.nav_active),
            "",
            R.drawable.ic_maneuver_straight,
            alert = false,
            showInCar = false,
        )
        try {
            val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
        } catch (e: Exception) {
            // Guidance still works while the app is on screen; only background use is affected.
            Log.w(TAG, "Could not start in the foreground", e)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    companion object {
        private const val TAG = "NavigationService"
        private const val CHANNEL_ID = "navigation"
        private const val NOTIFICATION_ID = 1001

        fun start(context: Context) {
            ensureChannel(context)
            try {
                ContextCompat.startForegroundService(context, Intent(context, NavigationService::class.java))
            } catch (e: Exception) {
                Log.w(TAG, "Foreground service not allowed right now", e)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, NavigationService::class.java))
            NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)
        }

        @SuppressLint("MissingPermission") // checked in canNotify()
        fun update(
            context: Context,
            title: String,
            text: String,
            @DrawableRes icon: Int,
            alert: Boolean,
            showInCar: Boolean,
        ) {
            if (!canNotify(context)) return
            NotificationManagerCompat.from(context)
                .notify(NOTIFICATION_ID, build(context, title, text, icon, alert, showInCar))
        }

        private fun canNotify(context: Context): Boolean =
            Build.VERSION.SDK_INT < 33 ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED

        private fun ensureChannel(context: Context) {
            // Low importance on the phone (the voice already speaks); the car extender raises it.
            NotificationManagerCompat.from(context).createNotificationChannel(
                NotificationChannelCompat.Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_LOW)
                    .setName(context.getString(R.string.nav_channel))
                    .setShowBadge(false)
                    .build(),
            )
        }

        private fun build(
            context: Context,
            title: String,
            text: String,
            @DrawableRes icon: Int,
            alert: Boolean,
            showInCar: Boolean,
        ): Notification {
            val openPhone = PendingIntent.getActivity(
                context,
                0,
                Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val builder = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_nav)
                .setContentTitle(title)
                .setContentText(text)
                .setLargeIcon(badge(context, icon))
                .setColor(BADGE_COLOR)
                .setOngoing(true)
                .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
                .setOnlyAlertOnce(!alert)
                .setContentIntent(openPhone)
            if (showInCar) {
                val openCar = CarPendingIntent.getCarApp(
                    context,
                    1,
                    Intent(Intent.ACTION_VIEW).setComponent(ComponentName(context, GzaCarAppService::class.java)),
                    0,
                )
                builder.extend(
                    CarAppExtender.Builder()
                        .setImportance(
                            if (alert) NotificationManagerCompat.IMPORTANCE_HIGH else NotificationManagerCompat.IMPORTANCE_LOW,
                        )
                        .setContentIntent(openCar)
                        .build(),
                )
            }
            return builder.build()
        }

        private val BADGE_COLOR = 0xFF174EA6.toInt()

        /** White maneuver arrow on a blue disc, readable on light and dark backgrounds. */
        private fun badge(context: Context, @DrawableRes icon: Int): Bitmap {
            val size = 128
            val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            canvas.drawCircle(size / 2f, size / 2f, size / 2f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = BADGE_COLOR })
            ContextCompat.getDrawable(context, icon)?.let {
                it.setBounds(20, 20, size - 20, size - 20)
                it.draw(canvas)
            }
            return bitmap
        }
    }
}
