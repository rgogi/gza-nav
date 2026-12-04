package ge.gza.nav.phone

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import ge.gza.nav.R
import ge.gza.nav.core.Direction
import ge.gza.nav.core.GeoPoint
import ge.gza.nav.core.GeorgianInstructions
import ge.gza.nav.core.Maneuver
import ge.gza.nav.core.ManeuverKind
import ge.gza.nav.core.RouteStep
import ge.gza.nav.location.hasLocationPermission
import ge.gza.nav.services
import ge.gza.nav.voice.GeorgianVoice

/**
 * Phone screen: grants permissions and checks the Georgian voice before the first drive.
 * Navigation itself runs on the car screen.
 */
class MainActivity : ComponentActivity(), GeorgianVoice.Listener {

    private lateinit var permissionStatus: TextView
    private lateinit var voiceStatus: TextView
    private lateinit var installVoice: Button
    private val voice by lazy { services.voice }

    private val requestPermissions =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refreshPermissions() }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val root = findViewById<View>(R.id.root)
        val pad = resources.getDimensionPixelSize(R.dimen.screen_padding)
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(bars.left + pad, bars.top + pad, bars.right + pad, bars.bottom + pad)
            insets
        }

        permissionStatus = findViewById(R.id.permission_status)
        voiceStatus = findViewById(R.id.voice_status)
        installVoice = findViewById(R.id.install_voice)

        findViewById<Button>(R.id.grant).setOnClickListener {
            val wanted = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
            if (Build.VERSION.SDK_INT >= 33) wanted += Manifest.permission.POST_NOTIFICATIONS
            requestPermissions.launch(wanted.toTypedArray())
        }
        findViewById<Button>(R.id.test_voice).setOnClickListener { voice.speak(samplePrompt()) }
        installVoice.setOnClickListener { openStore(RHVOICE_PACKAGE) }
        findViewById<Button>(R.id.tts_settings).setOnClickListener {
            try {
                startActivity(Intent("com.android.settings.TTS_SETTINGS"))
            } catch (e: ActivityNotFoundException) {
                startActivity(Intent(android.provider.Settings.ACTION_SETTINGS))
            }
        }
    }

    override fun onResume() {
        super.onResume()
        voice.addListener(this)
        // Rescan after returning from the store, in case a Georgian voice was just installed.
        voice.start(forceRescan = voice.status == GeorgianVoice.Status.NO_GEORGIAN)
        refreshPermissions()
    }

    override fun onPause() {
        voice.removeListener(this)
        super.onPause()
    }

    override fun onVoiceStatus(status: GeorgianVoice.Status) = runOnUiThread {
        voiceStatus.text = when (status) {
            GeorgianVoice.Status.LOADING -> getString(R.string.phone_voice_loading)
            GeorgianVoice.Status.READY -> getString(R.string.phone_voice_ready, voice.engineName)
            GeorgianVoice.Status.NO_GEORGIAN -> getString(R.string.phone_voice_missing)
        }
        installVoice.visibility = if (status == GeorgianVoice.Status.NO_GEORGIAN) View.VISIBLE else View.GONE
    }

    private fun refreshPermissions() {
        permissionStatus.setText(
            if (hasLocationPermission()) R.string.phone_permission_ok else R.string.phone_permission_needed,
        )
    }

    private fun samplePrompt(): String = GeorgianInstructions.spokenAhead(
        RouteStep(
            maneuver = Maneuver(ManeuverKind.TURN, Direction.RIGHT, GeoPoint(41.6934, 44.8015)),
            name = "რუსთაველის გამზირი",
        ),
        200.0,
    )

    private fun openStore(packageName: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$packageName")))
        } catch (e: ActivityNotFoundException) {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$packageName")))
        }
    }

    private companion object {
        const val RHVOICE_PACKAGE = "com.github.olga_yakovleva.rhvoice.android"
    }
}
